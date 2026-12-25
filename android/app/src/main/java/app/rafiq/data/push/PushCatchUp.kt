package app.rafiq.data.push

import app.rafiq.core.contracts.AgentApi
import app.rafiq.core.contracts.ApiException
import app.rafiq.core.contracts.Event
import app.rafiq.core.contracts.PushPayload
import app.rafiq.data.RafiqLog
import app.rafiq.data.SyncRepository
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.io.IOException

/**
 * What one catch-up did. [finished] is false when time ran out before the pushed event was read;
 * the events read so far are applied, so a retry continues from there.
 */
data class PushCatchUpResult(
    val posted: List<Int> = emptyList(),
    val finished: Boolean = true,
)

/**
 * Handles a push wake-up: catches up on server events and turns the relevant ones into
 * notifications. With a [SyncRepository] it starts at the persisted last applied seq (not the
 * pushed seq), pages until the pushed seq is covered and applies the events before notifying, so
 * events missed while the app was not running are never skipped. Split from [PushFetchWorker] so
 * it can be unit-tested without WorkManager.
 *
 * A process-wide [mutex] (owned by the app container) wraps fetch -> apply -> notify so a burst
 * of push wakes is serialized: the second worker waits for the first to apply the events and
 * then finds nothing new.
 *
 * With a repository, notifications come from its onEventsApplied callback. The one exception is
 * the approval a push names: it is fetched directly, before waiting for the mutex, so neither a
 * long log nor another catch-up can delay it. The notifier keeps the log from showing it again.
 */
class PushCatchUp(
    private val agentApi: AgentApi,
    private val notifier: RafiqNotifier,
    private val log: RafiqLog = RafiqLog(),
    private val syncRepository: SyncRepository? = null,
    private val mutex: Mutex = Mutex(),
) {
    suspend fun handle(payload: PushPayload): PushCatchUpResult {
        val direct = listOfNotNull(postPushedApproval(payload))
        val result = mutex.withLock { catchUp(payload) }
        return result.copy(posted = direct + result.posted)
    }

    /** Shows the approval named by the push without reading the log. Failing here is not fatal. */
    private suspend fun postPushedApproval(payload: PushPayload): Int? {
        val approvalId = payload.approvalId ?: return null
        // Already applied means the log's own path has handled this approval.
        if (syncRepository?.hasPushedEvent(payload) == true) return null
        val pending = try {
            withTimeoutOrNull(FETCH_TIME_LIMIT_MS) { agentApi.approvals(pendingOnly = true) }
        } catch (e: ApiException) {
            log.warn(TAG, "push_direct_approval_failed approval_id=" + approvalId + " code=http_" + e.httpStatus)
            null
        } catch (e: IOException) {
            log.warn(
                TAG,
                "push_direct_approval_failed approval_id=" + approvalId + " error=" + e::class.simpleName,
            )
            null
        }
        val approval = pending?.firstOrNull { it.id == approvalId } ?: return null
        return notifier.notifyForPendingApproval(approval)
    }

    private suspend fun catchUp(payload: PushPayload): PushCatchUpResult {
        val approvalRef = payload.approvalId ?: "-"
        log.info(
            TAG,
            "push_catch_up_start seq=" + payload.seq + " kind=" + payload.kind +
                " approval_id=" + approvalRef,
        )
        val (events, finished) = if (syncRepository != null) {
            fetchFromPersistedSeq(payload)
        } else {
            // Legacy/unit-test path without a local database: fetch the event the push names.
            Fetched(agentApi.eventsSince(seq = (payload.seq - 1L).coerceAtLeast(0L), limit = PUSH_FETCH_LIMIT))
        }
        if (syncRepository != null && events.isNotEmpty() && events.last().seq <= syncRepository.awaitLastAppliedSeq()) {
            // Restored server: the repository would skip these as already seen, so alert directly.
            // The next sync in the app notices the restore and reloads everything.
            val posted = notifier.notifyForBackgroundEvents(events)
            log.warn(TAG, "push_after_server_restore seq=" + payload.seq + " posted=" + posted.size)
            return PushCatchUpResult(posted)
        }
        if (syncRepository != null && !finished) {
            // The pushed event is still unread, so an earlier "could not load" alert stays.
            val applied = withContext(KeepMissedAlert) { syncRepository.apply(events) }
            log.warn(
                TAG,
                "push_catch_up_outcome seq=" + payload.seq + " kind=" + payload.kind +
                    " approval_id=" + approvalRef + " fetched=" + events.size +
                    " applied=" + applied.size + " posted=callback result=unfinished",
            )
            return PushCatchUpResult(finished = false)
        }
        // Reaching the server clears an earlier "could not load" alert, even with nothing new.
        notifier.cancelMissedAlert()
        if (events.isEmpty()) {
            log.info(TAG, "Push wake seq=" + payload.seq + " kind=" + payload.kind + ": nothing new")
            log.info(
                TAG,
                "push_catch_up_outcome seq=" + payload.seq + " kind=" + payload.kind +
                    " approval_id=" + approvalRef + " fetched=0 applied=0 posted=0 result=nothing_new",
            )
            return PushCatchUpResult()
        }

        return if (syncRepository != null) {
            // Applying invokes onEventsApplied, which posts notifications for background events.
            val applied = syncRepository.apply(events)
            log.info(
                TAG,
                "Push wake seq=" + payload.seq + " kind=" + payload.kind +
                    ": fetched " + events.size + " event(s), applied " + applied.size + " event(s)",
            )
            log.info(
                TAG,
                "push_catch_up_outcome seq=" + payload.seq + " kind=" + payload.kind +
                    " approval_id=" + approvalRef + " fetched=" + events.size +
                    " applied=" + applied.size + " posted=callback result=ok",
            )
            // Notifications for these events are posted from SyncRepository.onEventsApplied only.
            PushCatchUpResult()
        } else {
            val posted = notifier.notifyForBackgroundEvents(events)
            log.info(
                TAG,
                "Push wake seq=" + payload.seq + " kind=" + payload.kind +
                    ": fetched " + events.size + " event(s), posted " + posted.size + " notification(s)",
            )
            log.info(
                TAG,
                "push_catch_up_outcome seq=" + payload.seq + " kind=" + payload.kind +
                    " approval_id=" + approvalRef + " fetched=" + events.size +
                    " applied=" + events.size + " posted=" + posted.size + " result=ok",
            )
            PushCatchUpResult(posted)
        }
    }

    private data class Fetched(val events: List<Event>, val finished: Boolean = true)

    private suspend fun fetchFromPersistedSeq(payload: PushPayload): Fetched {
        val repo = syncRepository ?: return Fetched(emptyList())
        val persisted = repo.awaitLastAppliedSeq()
        if (payload.seq > 0L && persisted >= payload.seq) {
            if (!repo.hasPushedEvent(payload)) {
                return Fetched(
                    agentApi.eventsSince(seq = payload.seq - 1L, limit = 1).filter { it.seq == payload.seq },
                )
            }
            log.info(TAG, "Push wake seq=" + payload.seq + " already applied (lastSeq=" + persisted + ")")
            return Fetched(emptyList())
        }

        var since = persisted
        val fetched = mutableListOf<Event>()
        // Only fetching is timed: what was read is always applied in full. An empty page is the end
        // of the server's log, so there is nothing left to retry for.
        val finished = withTimeoutOrNull(FETCH_TIME_LIMIT_MS) {
            while (true) {
                val page = agentApi.eventsSince(seq = since, limit = PUSH_FETCH_LIMIT)
                val last = page.lastOrNull()?.seq ?: break
                fetched += page
                if (last >= payload.seq || last <= since) break
                since = last
            }
            true
        } ?: false
        val events = fetched
            .filter { payload.seq <= 0L || it.seq <= payload.seq }
            .distinctBy { it.seq }
            .sortedBy { it.seq }
        return Fetched(events, finished)
    }

    companion object {
        const val TAG = "PushCatchUp"

        /** The most events the server returns per request. */
        const val PUSH_FETCH_LIMIT = 500
        const val FETCH_TIME_LIMIT_MS = 20_000L
    }
}
