package app.rafiq

import android.Manifest
import android.app.Application
import android.app.NotificationManager
import android.content.Intent
import android.os.Looper
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.lifecycle.ProcessLifecycleOwner
import androidx.test.core.app.ApplicationProvider
import app.rafiq.core.contracts.Approval
import app.rafiq.core.contracts.ApprovalKind
import app.rafiq.core.contracts.ApprovalState
import app.rafiq.core.contracts.Event
import app.rafiq.core.contracts.EventKinds
import app.rafiq.core.contracts.Session
import app.rafiq.core.contracts.SessionStore
import app.rafiq.core.contracts.Task
import app.rafiq.core.contracts.TaskState
import app.rafiq.data.local.RafiqJson
import app.rafiq.data.local.toEntity
import app.rafiq.data.push.AlertPlace
import app.rafiq.data.push.AlertTarget
import app.rafiq.data.push.RafiqNotifier
import app.rafiq.data.push.findPlace
import app.rafiq.domain.SessionMonitor
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.encodeToJsonElement
import kotlinx.serialization.json.put
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.android.controller.ActivityController
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowLooper
import java.time.Duration
import java.time.Instant

/** Tapping an alert, in the real main screen: from a closed app, in an open one, and with bad ids. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36], qualifiers = "w411dp-h891dp-mdpi")
class AlertTapTest {

    @get:Rule
    val compose = createEmptyComposeRule()

    private lateinit var app: RafiqApplication
    private lateinit var manager: NotificationManager
    private var activity: ActivityController<MainActivity>? = null

    private val now: Instant = Instant.now()
    private val task = Task(
        id = "tsk_01J00000000000000000000001",
        title = "Fix login",
        state = TaskState.NEEDS_YOU,
        agent = "dsh",
        branch = "b",
        createdAt = now.minusSeconds(600).toString(),
        updatedAt = now.toString(),
        needsYouReason = "approval",
    )
    private val approval = Approval(
        id = "apr_01J00000000000000000000001",
        taskId = task.id,
        agent = "dsh",
        title = "Run the tests",
        kind = ApprovalKind.EXECUTE,
        rawInput = "npm test",
        state = ApprovalState.PENDING,
        createdAt = now.toString(),
        expiresAt = now.plusSeconds(1_800).toString(),
    )

    @Before
    fun setUp() {
        app = ApplicationProvider.getApplicationContext<Application>() as RafiqApplication
        shadowOf(app).grantPermissions(Manifest.permission.POST_NOTIFICATIONS)
        manager = app.getSystemService(NotificationManager::class.java)
        // Makes sure that this test's app, not an earlier test's, hears its screen open and close.
        val owner = ProcessLifecycleOwner.get()
        owner.javaClass.declaredMethods.first { it.name.startsWith("attach") && it.parameterCount == 1 }
            .invoke(owner, app)
        // The real store needs the phone's own key store, which a test on a computer doesn't have.
        SessionMonitor::class.java.getDeclaredField("delegate").apply {
            isAccessible = true
            set(app.container.sessionMonitor, PairedStore)
        }
        runBlocking {
            app.container.settingsRepository.setUseFakeServer(true)
            app.container.settingsRepository.setLastSeq(0L)
            app.container.database.taskDao().upsert(task.toEntity(lastEventSeq = FIRST_SEQ))
            app.container.database.approvalDao().upsert(approval.toEntity())
            // The approval sits in the middle, so its card shows only when the page scrolls to it.
            app.container.database.eventDao().insertAll(
                (0L until 40L).map { i ->
                    if (i == 20L) requested(FIRST_SEQ + i).toEntity() else report(FIRST_SEQ + i).toEntity()
                },
            )
        }
    }

    @After
    fun tearDown() {
        activity?.let { runCatching { it.pause().stop().destroy() } }
        ShadowLooper.idleMainLooper()
        manager.cancelAll()
    }

    @Test
    fun `a tap on an approval opens its task at that card from a closed app`() {
        start(tapOf { notifyForEvents(listOf(requested(1))) })

        await("timeline_approval_${approval.id}")
        compose.onNodeWithTag("task_detail_screen").assertIsDisplayed()
        compose.onNodeWithTag("timeline_approval_${approval.id}").assertIsDisplayed()
    }

    @Test
    fun `a tap on a task alert opens the task in an app that is already open`() {
        start(Intent(app, MainActivity::class.java))
        await("tasks_list")
        val failed = task.copy(state = TaskState.FAILED, needsYouReason = null)

        activity!!.newIntent(tapOf { notifyForEvents(listOf(updated(2, failed))) })

        await("task_detail_screen")
    }

    @Test
    fun `a forged id opens Home`() {
        val tap = tapOf { notifyForEvents(listOf(requested(1))) }
        start(Intent(tap).putExtra(RafiqNotifier.EXTRA_APPROVAL_ID, "apr_../../x"))

        await("tasks_list")
        ShadowLooper.idleMainLooper()
        compose.onNodeWithTag("task_detail_screen").assertDoesNotExist()
    }

    @Test
    fun `open the app and close it and the approval alert is back`() {
        val id = RafiqNotifier.approvalNotificationId(approval.id)
        runBlocking { app.container.rafiqNotifier.notifyForEvents(listOf(requested(1))) }

        start(Intent(app, MainActivity::class.java))
        await("tasks_list")
        settle()
        assertNotNull("opening the app is not a decision", shadowOf(manager).getNotification(id))

        // What a tap on the alert does.
        manager.cancel(id)
        activity!!.pause().stop()
        waitUntil { shadowOf(manager).getNotification(id) != null }
    }

    @Test
    fun `only ids in the server's form are accepted`() {
        fun tap(task: String?, approval: String?) = AlertTarget.from(
            Intent().putExtra(RafiqNotifier.EXTRA_OPEN_DESTINATION, RafiqNotifier.DESTINATION_APPROVALS).apply {
                task?.let { putExtra(RafiqNotifier.EXTRA_TASK_ID, it) }
                approval?.let { putExtra(RafiqNotifier.EXTRA_APPROVAL_ID, it) }
            },
        )
        assertEquals(AlertTarget("approvals", task.id, approval.id), tap(task.id, approval.id))
        assertEquals(AlertTarget("approvals"), tap(null, null))
        for (bad in listOf("", "tsk_1", approval.id, task.id + "0", task.id.lowercase(), task.id + "\n")) {
            assertEquals(bad, AlertTarget.Home, tap(bad, approval.id))
        }
        assertEquals(AlertTarget.Home, tap(task.id, task.id))
        assertNull(AlertTarget.from(Intent()))
        val fromRecents = tapOf { notifyForEvents(listOf(requested(1))) }
            .addFlags(Intent.FLAG_ACTIVITY_LAUNCHED_FROM_HISTORY)
        assertNull(AlertTarget.from(fromRecents))
    }

    @Test
    fun `the phone's own record of an approval decides its task`() = runBlocking {
        val target = AlertTarget("approvals", "tsk_wrong", "apr_1")
        assertEquals(AlertPlace.TaskPage("tsk_right", "apr_1"), target.findPlace({ "tsk_right" }, { true }))
        assertEquals(AlertPlace.TaskPage("tsk_wrong", "apr_1"), target.findPlace({ null }, { true }))
        assertEquals(AlertPlace.Tab("approvals"), target.findPlace({ null }, { false }))
        assertEquals(AlertPlace.Tab("chat"), AlertTarget("chat").findPlace({ null }, { true }))
    }

    /** Posts an alert and returns what Android would send to the app when it is tapped. */
    private fun tapOf(post: suspend RafiqNotifier.() -> List<Int>): Intent {
        val id = runBlocking { app.container.rafiqNotifier.post() }.single()
        return Intent(shadowOf(shadowOf(manager).getNotification(id).contentIntent).savedIntent)
    }

    private fun start(intent: Intent) {
        activity = Robolectric.buildActivity(MainActivity::class.java, intent).setup()
    }

    private fun await(tag: String) = waitUntil {
        compose.onAllNodes(hasTestTag(tag)).fetchSemanticsNodes().isNotEmpty()
    }

    private fun waitUntil(condition: () -> Boolean) = compose.waitUntil(timeoutMillis = 15_000L) {
        // Closing the app counts only after Android's short grace time.
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(100))
        condition()
    }

    /** Gives the work that runs beside the screen a moment to finish. */
    private fun settle() = repeat(10) {
        Thread.sleep(50)
        ShadowLooper.idleMainLooper()
    }

    private fun event(seq: Long, kind: String, key: String, data: JsonElement) = Event(
        seq = seq,
        id = "evt_$seq",
        ts = now.toString(),
        kind = kind,
        taskId = task.id,
        data = buildJsonObject { put(key, data) },
    )

    private fun requested(seq: Long) =
        event(seq, EventKinds.APPROVAL_REQUESTED, "approval", RafiqJson.encodeToJsonElement(approval))

    private fun updated(seq: Long, task: Task) =
        event(seq, EventKinds.TASK_UPDATED, "task", RafiqJson.encodeToJsonElement(task))

    private fun report(seq: Long) =
        event(seq, EventKinds.TASK_REPORT, "markdown", RafiqJson.encodeToJsonElement("Report $seq\n\nOne more line."))

    private object PairedStore : SessionStore {
        private var session: Session? = Session(
            baseUrl = "https://rafiq.home.arpa",
            serverId = "srv_fake",
            serverName = "home",
            deviceId = "dev_1",
            token = "tok_test",
        )

        override suspend fun load(): Session? = session
        override suspend fun save(session: Session) {
            this.session = session
        }

        override suspend fun clear() {
            session = null
        }
    }

    private companion object {
        const val FIRST_SEQ = 900_000L
    }
}
