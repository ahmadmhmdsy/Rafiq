package app.rafiq

import android.Manifest
import android.app.Application
import android.app.NotificationManager
import androidx.room.Room
import androidx.sqlite.db.SupportSQLiteDatabase
import androidx.sqlite.db.SupportSQLiteOpenHelper
import androidx.sqlite.db.framework.FrameworkSQLiteOpenHelperFactory
import androidx.test.core.app.ApplicationProvider
import androidx.work.WorkInfo
import androidx.work.WorkManager
import androidx.work.testing.WorkManagerTestInitHelper
import app.rafiq.core.contracts.AgentApi
import app.rafiq.core.contracts.NewTaskRequest
import app.rafiq.core.contracts.PushMode
import app.rafiq.core.contracts.Session
import app.rafiq.core.contracts.SessionStore
import app.rafiq.core.contracts.Task
import app.rafiq.data.RafiqLog
import app.rafiq.data.SyncRepository
import app.rafiq.data.fake.FakeAgentApi
import app.rafiq.data.fake.FakeBackendState
import app.rafiq.data.fake.FakeEventStream
import app.rafiq.data.local.AssistantMessageEntity
import app.rafiq.data.local.AssistantMessageRole
import app.rafiq.data.local.RafiqDatabase
import app.rafiq.data.local.ScheduledTaskEntity
import app.rafiq.data.local.ScheduledTaskStatus
import app.rafiq.data.push.RafiqNotifier
import app.rafiq.data.schedule.ScheduledTaskRunner
import app.rafiq.data.schedule.WorkManagerTaskScheduler
import app.rafiq.domain.AppLanguage
import app.rafiq.domain.AppSettings
import app.rafiq.domain.SessionMonitor
import app.rafiq.domain.SettingsRepository
import app.rafiq.domain.ThemePreset
import app.rafiq.ui.screens.SettingsViewModel
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowLooper
import org.xmlpull.v1.XmlPullParser
import java.io.File

/** Forgetting a server leaves nothing on the phone that could reach the next one. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class ForgetServerCleanupTest {

    private lateinit var app: Application

    private val firstServer = Session("http://127.0.0.1:7432", "srv_1", "home-box", "dev_1", "tok_1")
    private val secondServer = Session("http://127.0.0.1:7433", "srv_2", "work-box", "dev_2", "tok_2")

    @Before
    fun setUp() {
        app = ApplicationProvider.getApplicationContext()
        File(app.filesDir, RafiqLog.LOG_DIR).deleteRecursively()
    }

    @Test
    fun `after forgetting a server and pairing another nothing fires and nothing is left`() {
        WorkManagerTestInitHelper.initializeTestWorkManager(app)
        shadowOf(app).grantPermissions(Manifest.permission.POST_NOTIFICATIONS)
        val notificationManager = app.getSystemService(NotificationManager::class.java)
        val database = Room.inMemoryDatabaseBuilder(app, RafiqDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        val backend = FakeBackendState()
        val started = mutableListOf<NewTaskRequest>()
        val fake = FakeAgentApi(backend, Dispatchers.Unconfined)
        val api = object : AgentApi by fake {
            override suspend fun revokeDevice(id: String) = Unit
            override suspend fun startTask(request: NewTaskRequest): Task {
                started.add(request)
                return fake.startTask(request)
            }
        }
        val sessions = SessionMonitor(MemorySessionStore(firstServer))
        runBlocking { sessions.load() }
        val settings = MemorySettings()
        val log = RafiqLog(app)
        val notifier = RafiqNotifier(app, log).also { it.ensureChannels(app) }
        val sync = SyncRepository(
            database = database,
            settingsRepository = settings,
            agentApi = api,
            eventStream = FakeEventStream(backend, Dispatchers.Unconfined),
            ioDispatcher = Dispatchers.Unconfined,
        )
        val scheduler = WorkManagerTaskScheduler(
            context = app,
            dao = database.scheduledTaskDao(),
            currentServerId = { sessions.session.value?.serverId },
        )
        try {
            val scheduled = runBlocking {
                database.assistantMessageDao().upsert(
                    AssistantMessageEntity(
                        id = "m1",
                        role = AssistantMessageRole.USER,
                        text = "private question",
                        createdAtEpochMs = 1L,
                    ),
                )
                scheduler.schedule("Nightly", "Run it", "dsh", "rafiq", System.currentTimeMillis() + 3_600_000L)
            }
            assertEquals("srv_1", scheduled.serverId)
            log.info("Test", "talked to home-box")
            assertTrue(notifier.postScheduledTaskProblem("sched_old", "Old task", "Not started."))
            assertEquals(1, notificationManager.activeNotifications.size)
            assertEquals(listOf(WorkInfo.State.ENQUEUED), workStates())

            val viewModel = SettingsViewModel(
                settingsRepository = settings,
                sessionMonitor = sessions,
                syncRepository = sync,
                agentApi = api,
                cancelNotifications = { notifier.cancelAll() },
                clearScheduledTasks = { scheduler.clearAll() },
                clearAssistantMessages = { database.assistantMessageDao().clear() },
                log = log,
            )
            var forgotten = false
            viewModel.forgetServer { forgotten = true }
            waitUntil { forgotten }

            assertEquals(listOf(WorkInfo.State.CANCELLED), workStates())
            assertTrue(runBlocking { scheduler.listAll() }.isEmpty())
            assertTrue(runBlocking { database.assistantMessageDao().getAll() }.isEmpty())
            assertEquals(0, notificationManager.activeNotifications.size)
            assertFalse(log.lastLines().any { it.contains("home-box") })
            assertFalse(log.lastLines().any { it.contains("forget_cleanup_step_failed") })
            assertFalse(logFiles().any { it.readText().contains("home-box") })

            // Pair another server, then let the old job run anyway.
            runBlocking {
                sessions.save(secondServer)
                val outcome = ScheduledTaskRunner(
                    dao = database.scheduledTaskDao(),
                    currentServerId = { sessions.session.value?.serverId },
                    agentApi = api,
                    text = { app.getString(it) },
                    alert = { _, _ -> error("Nothing is left to report") },
                ).run(scheduled.id)
                assertEquals(ScheduledTaskRunner.Outcome.DONE, outcome)
            }
            assertTrue(started.isEmpty())
        } finally {
            sync.stop()
            database.close()
            notificationManager.cancelAll()
        }
    }

    @Test
    fun `deleting the log removes both files and old lines never come back`() {
        val dir = File(app.filesDir, RafiqLog.LOG_DIR).apply { mkdirs() }
        File(dir, RafiqLog.LOG_FILE_NAME).writeText("old line one\n")
        File(dir, RafiqLog.BACKUP_FILE_NAME).writeText("old line two\n")
        val log = RafiqLog(app)

        runBlocking { log.deleteAll() }
        // The app itself also logs to this folder in the background, so look at what is in it.
        assertFalse(logFiles().any { it.readText().contains("old line") })
        assertFalse(File(dir, RafiqLog.BACKUP_FILE_NAME).exists())
        assertTrue(log.lastLines().isEmpty())

        log.info("Test", "new line")
        waitUntil { logFiles().any { it.readText().contains("new line") } }
        assertFalse(log.lastLines().any { it.contains("old line") })
        assertFalse(logFiles().any { it.readText().contains("old line") })
    }

    @Test
    fun `a task can't be scheduled without a paired server`() {
        val database = Room.inMemoryDatabaseBuilder(app, RafiqDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        val scheduler = WorkManagerTaskScheduler(app, database.scheduledTaskDao(), currentServerId = { null })
        try {
            val failure = runCatching {
                runBlocking { scheduler.schedule("Nightly", "Run it", "dsh", "rafiq", 0L) }
            }.exceptionOrNull()
            assertTrue("was $failure", failure is IllegalStateException)
            assertTrue(runBlocking { scheduler.listAll() }.isEmpty())
        } finally {
            database.close()
        }
    }

    @Test
    fun `updating keeps scheduled tasks and ties them to the server paired at that moment`() {
        val row = migrateOneScheduledTask(pairedServerId = "srv_1")

        assertEquals("Nightly", row.title)
        assertEquals("Run it", row.prompt)
        assertEquals(1_234L, row.runAtEpochMs)
        assertEquals("work-1", row.workManagerId)
        assertEquals(ScheduledTaskStatus.SCHEDULED, row.status)
        assertEquals("srv_1", row.serverId)
        assertNull(row.firstAttemptAtEpochMs)
        assertNull(row.uncertainSinceEpochMs)
    }

    @Test
    fun `updating without a paired server keeps the task but ties it to none`() {
        val row = migrateOneScheduledTask(pairedServerId = null)

        assertEquals("Nightly", row.title)
        assertEquals(ScheduledTaskStatus.SCHEDULED, row.status)
        assertNull(row.serverId)
    }

    @Test
    fun `the saved schema file matches the database`() {
        val database = Room.inMemoryDatabaseBuilder(app, RafiqDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        try {
            val db = database.openHelper.writableDatabase
            val actual = db.query("SELECT identity_hash FROM room_master_table").use {
                assertTrue(it.moveToFirst())
                it.getString(0)
            }
            assertEquals(actual, schema(db.version)["identityHash"]!!.jsonPrimitive.content)
        } finally {
            database.close()
        }
    }

    @Test
    fun `logs keys and data stay out of backups and transfers`() {
        assertEquals(EXCLUDED, exclusions(R.xml.backup_rules)["full-backup-content"])
        val rules = exclusions(R.xml.data_extraction_rules)
        assertEquals(EXCLUDED, rules["cloud-backup"])
        assertEquals(EXCLUDED, rules["device-transfer"])
    }

    /** Builds a real version 3 database from its saved schema, then opens it with today's code. */
    private fun migrateOneScheduledTask(pairedServerId: String?): ScheduledTaskEntity {
        val name = "migration_3_4_${System.nanoTime()}.db"
        val helper = FrameworkSQLiteOpenHelperFactory().create(
            SupportSQLiteOpenHelper.Configuration.builder(app)
                .name(name)
                .callback(object : SupportSQLiteOpenHelper.Callback(3) {
                    override fun onCreate(db: SupportSQLiteDatabase) = createVersion3(db)
                    override fun onUpgrade(db: SupportSQLiteDatabase, oldVersion: Int, newVersion: Int) = Unit
                })
                .build(),
        )
        helper.writableDatabase.execSQL(
            "INSERT INTO scheduled_tasks (id, title, prompt, agent, repo, runAtEpochMs, workManagerId, " +
                "status, createdAtEpochMs) " +
                "VALUES ('sched_1', 'Nightly', 'Run it', 'dsh', 'rafiq', 1234, 'work-1', 'scheduled', 1)",
        )
        helper.close()

        // Room checks every table against the entities here and throws if the migration is wrong.
        val database = Room.databaseBuilder(app, RafiqDatabase::class.java, name)
            .allowMainThreadQueries()
            .addMigrations(RafiqDatabase.migration3To4 { pairedServerId })
            .build()
        return try {
            runBlocking { database.scheduledTaskDao().getAll() }.single()
        } finally {
            database.close()
            app.deleteDatabase(name)
        }
    }

    private fun createVersion3(db: SupportSQLiteDatabase) {
        val schema = schema(3)
        for (entity in schema["entities"]!!.jsonArray.map { it.jsonObject }) {
            val table = entity["tableName"]!!.jsonPrimitive.content
            val indices = entity["indices"]?.jsonArray.orEmpty().map { it.jsonObject }
            for (source in listOf(entity) + indices) {
                db.execSQL(source["createSql"]!!.jsonPrimitive.content.replace("\${TABLE_NAME}", table))
            }
        }
        schema["setupQueries"]!!.jsonArray.forEach { db.execSQL(it.jsonPrimitive.content) }
    }

    private fun schema(version: Int): JsonObject =
        Json.parseToJsonElement(File("schemas/${RafiqDatabase::class.java.name}/$version.json").readText())
            .jsonObject["database"]!!.jsonObject

    private fun exclusions(resId: Int): Map<String, Set<String>> {
        val result = mutableMapOf<String, MutableSet<String>>()
        var section = ""
        app.resources.getXml(resId).use { parser ->
            while (parser.next() != XmlPullParser.END_DOCUMENT) {
                if (parser.eventType != XmlPullParser.START_TAG) continue
                if (parser.name == "exclude") {
                    result.getOrPut(section) { mutableSetOf() }
                        .add(parser.getAttributeValue(null, "domain") + ":" + parser.getAttributeValue(null, "path"))
                } else {
                    section = parser.name
                }
            }
        }
        return result
    }

    private fun workStates(): List<WorkInfo.State> = WorkManager.getInstance(app)
        .getWorkInfosByTag(WorkManagerTaskScheduler.WORK_TAG).get().map { it.state }

    private fun logFiles(): List<File> =
        File(app.filesDir, RafiqLog.LOG_DIR).listFiles().orEmpty().filter { it.isFile }

    private fun waitUntil(condition: () -> Boolean) {
        val deadline = System.currentTimeMillis() + 5_000L
        while (System.currentTimeMillis() < deadline) {
            ShadowLooper.idleMainLooper()
            if (condition()) return
            Thread.sleep(10)
        }
        assertTrue("Timed out", condition())
    }

    private class MemorySessionStore(private var current: Session?) : SessionStore {
        override suspend fun load(): Session? = current
        override suspend fun save(session: Session) {
            current = session
        }
        override suspend fun clear() {
            current = null
        }
    }

    private class MemorySettings : SettingsRepository {
        private val flow = MutableStateFlow(AppSettings())
        override val settings: Flow<AppSettings> = flow
        override suspend fun getLastSeq(): Long = flow.value.lastSeq
        override suspend fun setLastSeq(seq: Long) = flow.update { it.copy(lastSeq = seq) }
        override suspend fun setThemePreset(preset: ThemePreset) = flow.update { it.copy(themePreset = preset) }
        override suspend fun syncLanguageFromSystem(language: AppLanguage) =
            flow.update { it.copy(language = language) }
        override suspend fun setPushMode(mode: PushMode) = flow.update { it.copy(pushMode = mode) }
        override suspend fun setUseFakeServer(enabled: Boolean) = flow.update { it.copy(useFakeServer = enabled) }
        override suspend fun setConfirmBeforeApprove(confirm: Boolean) =
            flow.update { it.copy(confirmBeforeApprove = confirm) }
    }

    private companion object {
        val EXCLUDED = setOf("sharedpref:.", "file:datastore", "database:.", "file:logs")
    }
}
