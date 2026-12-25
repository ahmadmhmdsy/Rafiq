package app.rafiq.data.schedule

import androidx.annotation.StringRes
import app.rafiq.R
import app.rafiq.core.contracts.AgentApi
import app.rafiq.core.contracts.ApiException
import app.rafiq.core.contracts.NewTaskRequest
import app.rafiq.core.contracts.Task
import app.rafiq.data.RafiqLog
import app.rafiq.data.local.ScheduledTaskDao
import app.rafiq.data.local.ScheduledTaskEntity
import app.rafiq.data.local.ScheduledTaskStatus
import kotlinx.coroutines.CancellationException
import java.io.IOException
import java.net.ConnectException
import java.net.NoRouteToHostException
import java.net.UnknownHostException
import java.time.Instant

/**
 * Starts one scheduled task on the server it was scheduled for. Network trouble is retried for
 * about an hour; every other end that isn't a start tells the user through [alert].
 */
class ScheduledTaskRunner(
    private val dao: ScheduledTaskDao,
    private val currentServerId: suspend () -> String?,
    private val agentApi: AgentApi,
    private val text: (Int) -> String,
    private val alert: (scheduled: ScheduledTaskEntity, message: String) -> Unit,
    private val onStarted: suspend () -> Unit = {},
    private val log: RafiqLog = RafiqLog(),
    private val nowMs: () -> Long = { System.currentTimeMillis() },
) {
    enum class Outcome { DONE, RETRY, FAILED }

    suspend fun run(scheduleId: String): Outcome {
        val saved = dao.getById(scheduleId) ?: return Outcome.DONE
        if (saved.status != ScheduledTaskStatus.SCHEDULED && saved.status != ScheduledTaskStatus.RUNNING) {
            return Outcome.DONE
        }
        if (saved.serverId == null || saved.serverId != currentServerId()) {
            log.warn(TAG, "scheduled_task_refused id=$scheduleId reason=other_server")
            return fail(saved, R.string.scheduled_problem_other_server)
        }

        val now = nowMs()
        // Still RUNNING here means the app was killed during the last try, with no known outcome.
        val uncertainSince = saved.uncertainSinceEpochMs
            ?: saved.runAtEpochMs.takeIf { saved.status == ScheduledTaskStatus.RUNNING }
        // Saved before anything is sent, so a kill halfway is not mistaken for a first try.
        val current = saved.copy(
            status = ScheduledTaskStatus.RUNNING,
            errorMessage = null,
            firstAttemptAtEpochMs = saved.firstAttemptAtEpochMs ?: now,
            uncertainSinceEpochMs = uncertainSince ?: now,
        )
        if (!save(current)) return Outcome.DONE

        var sending = false
        var openSince = uncertainSince
        return try {
            val found = uncertainSince?.let { findEarlierStart(current, it) }.orEmpty()
            when {
                found.size > 1 -> fail(current, R.string.scheduled_problem_unsure)
                found.size == 1 -> {
                    log.info(TAG, "scheduled_task_found id=$scheduleId task_id=${found.single().id}")
                    complete(current, found.single(), text(R.string.scheduled_problem_found))
                }
                else -> {
                    // The server answered and has no earlier try, so that question is settled.
                    openSince = null
                    sending = true
                    complete(current, agentApi.startTask(current.toRequest()), note = null)
                }
            }
        } catch (ce: CancellationException) {
            throw ce
        } catch (e: Exception) {
            val code = (e as? ApiException)?.let { "http_${it.httpStatus}" } ?: e::class.simpleName
            log.warn(TAG, "scheduled_task_start_failed id=$scheduleId error=$code")
            if (!canRetry(e)) {
                return fail(current, R.string.scheduled_problem_refused, e.message?.take(MAX_ERROR_CHARS))
            }
            val reached = sending && mayHaveReachedServer(e)
            retryOrGiveUp(current.copy(uncertainSinceEpochMs = openSince ?: now.takeIf { reached }))
        }
    }

    private suspend fun retryOrGiveUp(scheduled: ScheduledTaskEntity): Outcome {
        val triedForMs = nowMs() - (scheduled.firstAttemptAtEpochMs ?: nowMs())
        if (triedForMs >= RETRY_WINDOW_MS) {
            val unsure = scheduled.uncertainSinceEpochMs != null
            return fail(
                scheduled,
                if (unsure) R.string.scheduled_problem_unsure else R.string.scheduled_problem_unreachable,
            )
        }
        val waiting = scheduled.copy(
            status = ScheduledTaskStatus.SCHEDULED,
            errorMessage = text(R.string.scheduled_problem_retrying),
        )
        return if (save(waiting)) Outcome.RETRY else Outcome.DONE
    }

    /**
     * Tasks on the server that look like an earlier try of [scheduled]. The server has no id for a
     * try, so this goes by title, agent, project and time, leaving out tasks that belong to
     * another scheduled task.
     */
    private suspend fun findEarlierStart(scheduled: ScheduledTaskEntity, sinceMs: Long): List<Task> {
        // The server names an untitled task after the start of its prompt.
        val title = scheduled.title.trim().ifEmpty { scheduled.prompt.trim().take(SERVER_TITLE_CHARS) }
        val taken = dao.getAll().filter { it.id != scheduled.id }.mapNotNull { it.createdTaskId }.toSet()
        return agentApi.tasks().filter { task ->
            val createdMs = runCatching { Instant.parse(task.createdAt).toEpochMilli() }.getOrNull()
            task.title.trim() == title &&
                task.agent == scheduled.agent &&
                (task.repo == null || task.repo == scheduled.repo) &&
                task.id !in taken &&
                (createdMs == null || createdMs >= sinceMs - CLOCK_DIFFERENCE_MS)
        }
    }

    private suspend fun complete(scheduled: ScheduledTaskEntity, task: Task, note: String?): Outcome {
        save(
            scheduled.copy(
                status = ScheduledTaskStatus.COMPLETED,
                createdTaskId = task.id,
                errorMessage = note,
            ),
        )
        try {
            onStarted()
        } catch (ce: CancellationException) {
            throw ce
        } catch (e: Exception) {
            // The task did start; the next sync shows it.
            log.warn(TAG, "scheduled_task_refresh_failed error=${e::class.simpleName}")
        }
        return Outcome.DONE
    }

    private suspend fun fail(
        scheduled: ScheduledTaskEntity,
        @StringRes messageRes: Int,
        detail: String? = null,
    ): Outcome {
        val message = text(messageRes)
        val failed = scheduled.copy(
            status = ScheduledTaskStatus.FAILED,
            errorMessage = detail?.takeIf { it.isNotBlank() } ?: message,
        )
        // Nothing to report once the user cancelled it or forgot the server.
        if (save(failed)) alert(failed, message)
        return Outcome.FAILED
    }

    private suspend fun save(row: ScheduledTaskEntity): Boolean = dao.updateActive(
        id = row.id,
        status = row.status,
        createdTaskId = row.createdTaskId,
        errorMessage = row.errorMessage,
        firstAttemptAtEpochMs = row.firstAttemptAtEpochMs,
        uncertainSinceEpochMs = row.uncertainSinceEpochMs,
    ) > 0

    private fun ScheduledTaskEntity.toRequest() =
        NewTaskRequest(title = title, prompt = prompt, agent = agent, repo = repo)

    /** A 2xx here is an answer that could not be read, so the task probably did start. */
    private fun canRetry(e: Exception): Boolean = when (e) {
        is IOException -> true
        is ApiException -> e.httpStatus == 408 || e.httpStatus == 429 || e.httpStatus >= 500 ||
            e.httpStatus in 200..299
        else -> false
    }

    private fun mayHaveReachedServer(e: Exception): Boolean = when (e) {
        is ConnectException, is UnknownHostException, is NoRouteToHostException -> false
        is ApiException -> e.httpStatus != 429
        else -> true
    }

    companion object {
        private const val TAG = "ScheduledTaskRunner"
        const val RETRY_WINDOW_MS = 60 * 60 * 1000L

        /** How far the phone's clock may be ahead of the server's. */
        const val CLOCK_DIFFERENCE_MS = 10 * 60 * 1000L
        private const val SERVER_TITLE_CHARS = 80
        private const val MAX_ERROR_CHARS = 200
    }
}
