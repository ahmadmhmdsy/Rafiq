package app.rafiq

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import app.rafiq.core.contracts.AgentApi
import app.rafiq.core.contracts.ApiException
import app.rafiq.core.contracts.NewTaskRequest
import app.rafiq.core.contracts.Task
import app.rafiq.core.contracts.TaskState
import app.rafiq.data.fake.FakeAgentApi
import app.rafiq.data.fake.FakeBackendState
import app.rafiq.data.local.RafiqDatabase
import app.rafiq.data.local.ScheduledTaskEntity
import app.rafiq.data.local.ScheduledTaskStatus
import app.rafiq.data.schedule.ScheduledTaskRunner
import app.rafiq.data.schedule.ScheduledTaskRunner.Outcome
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.IOException
import java.net.ConnectException
import java.net.SocketTimeoutException
import java.time.Instant

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class ScheduledTaskRunnerTest {

    private lateinit var context: Context
    private lateinit var database: RafiqDatabase
    private lateinit var api: ScriptedApi
    private var pairedServerId: String? = "srv_1"
    private var now = START_MS
    private val alerts = mutableListOf<String>()

    private val dao get() = database.scheduledTaskDao()

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        database = Room.inMemoryDatabaseBuilder(context, RafiqDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        api = ScriptedApi(FakeAgentApi(FakeBackendState(), Dispatchers.Unconfined))
    }

    @After
    fun tearDown() = database.close()

    private fun runner() = ScheduledTaskRunner(
        dao = dao,
        currentServerId = { pairedServerId },
        agentApi = api,
        text = { context.getString(it) },
        alert = { _, message -> alerts.add(message) },
        nowMs = { now },
    )

    private fun run(): Outcome = runBlocking { runner().run(ID) }

    private fun row(): ScheduledTaskEntity? = runBlocking { dao.getById(ID) }

    private fun seed(serverId: String? = "srv_1", status: String = ScheduledTaskStatus.SCHEDULED) = runBlocking {
        dao.upsert(
            ScheduledTaskEntity(
                id = ID,
                title = "Nightly tests",
                prompt = "Run the tests",
                agent = "dsh",
                repo = "rafiq",
                runAtEpochMs = START_MS,
                status = status,
                createdAtEpochMs = START_MS - 1_000L,
                serverId = serverId,
            ),
        )
    }

    private fun serverTask(id: String, createdMs: Long = START_MS + 1_000L, title: String = "Nightly tests") = Task(
        id = id,
        title = title,
        state = TaskState.WORKING,
        agent = "dsh",
        repo = "rafiq",
        createdAt = Instant.ofEpochMilli(createdMs).toString(),
        updatedAt = Instant.ofEpochMilli(createdMs).toString(),
    )

    @Test
    fun `a task never runs on another server and says so`() {
        seed(serverId = "srv_1")
        pairedServerId = "srv_2"

        assertEquals(Outcome.FAILED, run())

        assertTrue(api.started.isEmpty())
        assertEquals(ScheduledTaskStatus.FAILED, row()!!.status)
        assertEquals(listOf(context.getString(R.string.scheduled_problem_other_server)), alerts)
    }

    @Test
    fun `a task with no known server never runs, even while unpaired`() {
        seed(serverId = null)
        pairedServerId = null

        assertEquals(Outcome.FAILED, run())

        assertTrue(api.started.isEmpty())
        assertEquals(1, alerts.size)
    }

    @Test
    fun `a task runs on its own server`() {
        seed()
        api.onStart = { serverTask("tsk_new") }

        assertEquals(Outcome.DONE, run())

        assertEquals(listOf("Nightly tests"), api.started.map { it.title })
        assertEquals(ScheduledTaskStatus.COMPLETED, row()!!.status)
        assertEquals("tsk_new", row()!!.createdTaskId)
        assertNull(row()!!.errorMessage)
        assertTrue(alerts.isEmpty())
        assertEquals("A first try must not search for earlier ones", 0, api.listCalls)
    }

    @Test
    fun `network failure is retried for an hour and then alerts once`() {
        seed()
        api.onStart = { throw ConnectException("refused") }

        assertEquals(Outcome.RETRY, run())
        assertEquals(ScheduledTaskStatus.SCHEDULED, row()!!.status)
        assertEquals(context.getString(R.string.scheduled_problem_retrying), row()!!.errorMessage)

        now += 59 * 60_000L
        assertEquals(Outcome.RETRY, run())
        assertTrue("No alert while it is still trying", alerts.isEmpty())

        now += 60_000L
        assertEquals(Outcome.FAILED, run())
        assertEquals(ScheduledTaskStatus.FAILED, row()!!.status)
        assertEquals(listOf(context.getString(R.string.scheduled_problem_unreachable)), alerts)
        assertEquals("Nothing was ever sent, so there is nothing to look for", 0, api.listCalls)

        assertEquals(Outcome.DONE, run())
        assertEquals(3, api.started.size)
        assertEquals(1, alerts.size)
    }

    @Test
    fun `a retry that gets through starts the task without an alert`() {
        seed()
        api.onStart = { throw ApiException("server_error", "down", 503) }
        assertEquals(Outcome.RETRY, run())

        api.onStart = { serverTask("tsk_new") }
        now += 30_000L
        assertEquals(Outcome.DONE, run())

        assertEquals("tsk_new", row()!!.createdTaskId)
        assertNull(row()!!.errorMessage)
        assertTrue(alerts.isEmpty())
    }

    @Test
    fun `after a timeout the task already on the server is used instead of starting twice`() {
        seed()
        api.onStart = { throw SocketTimeoutException("timeout") }
        assertEquals(Outcome.RETRY, run())

        api.serverTasks = listOf(
            serverTask("tsk_other", title = "Something else"),
            serverTask("tsk_yesterday", createdMs = START_MS - 24 * 60 * 60_000L),
            serverTask("tsk_first_try"),
        )
        now += 30_000L
        assertEquals(Outcome.DONE, run())

        assertEquals(1, api.started.size)
        assertEquals(ScheduledTaskStatus.COMPLETED, row()!!.status)
        assertEquals("tsk_first_try", row()!!.createdTaskId)
        assertEquals(context.getString(R.string.scheduled_problem_found), row()!!.errorMessage)
    }

    @Test
    fun `two possible matches after a timeout stop the task and say it is unsure`() {
        seed()
        api.onStart = { throw SocketTimeoutException("timeout") }
        assertEquals(Outcome.RETRY, run())

        api.serverTasks = listOf(serverTask("tsk_a"), serverTask("tsk_b"))
        now += 30_000L
        assertEquals(Outcome.FAILED, run())

        assertEquals(1, api.started.size)
        assertEquals(listOf(context.getString(R.string.scheduled_problem_unsure)), alerts)
    }

    @Test
    fun `a timeout followed by an hour without the server says it is unsure`() {
        seed()
        api.onStart = { throw SocketTimeoutException("timeout") }
        assertEquals(Outcome.RETRY, run())

        api.onList = { throw ConnectException("refused") }
        now += 60 * 60_000L
        assertEquals(Outcome.FAILED, run())

        assertEquals("It must not start again before it could check", 1, api.started.size)
        assertEquals(listOf(context.getString(R.string.scheduled_problem_unsure)), alerts)
    }

    @Test
    fun `a try cut off by the app being killed is checked before starting again`() {
        seed()
        api.onStart = { throw CancellationException("worker stopped") }
        try {
            run()
        } catch (_: CancellationException) {
            // The system stops the worker the same way.
        }
        assertEquals(ScheduledTaskStatus.RUNNING, row()!!.status)

        api.serverTasks = listOf(serverTask("tsk_first_try"))
        assertEquals(Outcome.DONE, run())

        assertEquals(1, api.started.size)
        assertEquals("tsk_first_try", row()!!.createdTaskId)
    }

    @Test
    fun `a refusal by the server alerts at once and is not retried`() {
        seed()
        api.onStart = { throw ApiException("invalid_request", "Unknown agent 'dsh'.", 422) }

        assertEquals(Outcome.FAILED, run())

        assertEquals("Unknown agent 'dsh'.", row()!!.errorMessage)
        assertEquals(listOf(context.getString(R.string.scheduled_problem_refused)), alerts)
    }

    @Test
    fun `forgetting the server during a try leaves no row and no alert behind`() {
        seed()
        api.onStart = {
            dao.clear()
            throw IOException("connection closed")
        }

        assertEquals(Outcome.DONE, run())

        assertNull(row())
        assertTrue(alerts.isEmpty())
    }

    private class ScriptedApi(fake: AgentApi) : AgentApi by fake {
        val started = mutableListOf<NewTaskRequest>()
        var onStart: suspend (NewTaskRequest) -> Task = { error("This test must script startTask") }
        var serverTasks: List<Task> = emptyList()
        var onList: suspend () -> List<Task> = { serverTasks }
        var listCalls = 0

        override suspend fun startTask(request: NewTaskRequest): Task {
            started.add(request)
            return onStart(request)
        }

        override suspend fun tasks(state: TaskState?): List<Task> {
            listCalls += 1
            return onList()
        }
    }

    private companion object {
        const val ID = "sched_1"
        const val START_MS = 1_797_000_000_000L
    }
}
