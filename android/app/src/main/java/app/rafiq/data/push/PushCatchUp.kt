package app.rafiq.data.push

import app.rafiq.core.contracts.AgentApi
import app.rafiq.core.contracts.Event
import app.rafiq.core.contracts.PushPayload
import app.rafiq.data.RafiqLog
import app.rafiq.data.SyncRepository
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/**
 * Handles a push wake-up: catches up on server events and turns the relevant ones into
 * notifications. With a [SyncRepository] it starts at the persisted last applied seq (not the
 * pushed seq), pages until the pushed seq is covered and applies the events before notifying, so
 * events missed while the app was not running are never skipped. Split from [PushFetchWorker] so
 * it can be unit-tested without WorkManager.
 *
 * A process-wide [mutex] (owned by the app container) wraps fetch -> apply -> notify so a burst
 * of push wakes is serialized: the second worker waits for the first to apply the events and
 * then finds nothing new. With a repository notifications are posted only from the repository's
 * onEventsApplied callback, never from a second direct path in this class.
 */
class PushCatchUp(
    private val agentApi: AgentApi,
    private val notifier: RafiqNotifier,
    private val log: RafiqLog = RafiqLog(),
    private val syncRepository: SyncRepository? = null,
    private val mutex: Mutex = Mutex(),
) {
    suspend fun handle(payload: PushPayload): List<Int> = mutex.withLock {
        val approvalRef = payload.approvalId ?: "-"
        log.info(
            TAG,
            "push_catch_up_start seq=" + payload.seq + " kind=" + payload.kind +
                " approval_id=" + approvalRef,
        )
        val events = if (syncRepository != null) {
            fetchFromPersistedSeq(payload)
        } else {
            // Legacy/unit-test path without a local database: fetch the event the push names.
            agentApi.eventsSince(seq = (payload.seq - 1L).coerceAtLeast(0L), limit = PUSH_FETCH_LIMIT)
        }
        if (syncRepository != null && events.isNotEmpty() && events.last().seq <= syncRepository.awaitLastAppliedSeq()) {
            // Restored server: the repository would skip these as already seen, so alert directly.
            // The next sync in the app notices the restore and reloads everything.
            val posted = notifier.notifyForBackgroundEvents(events)
            log.warn(TAG, "push_after_server_restore seq=" + payload.seq + " posted=" + posted.size)
            return@withLock posted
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
            return@withLock emptyList()
        }

        if (syncRepository != null) {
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
            // Notifications are posted from SyncRepository.onEventsApplied only.
            emptyList()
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
            posted
        }
    }

    private suspend fun fetchFromPersistedSeq(payload: PushPayload): List<Event> {
        val repo = syncRepository ?: return emptyList()
        val persisted = repo.awaitLastAppliedSeq()
        if (payload.seq > 0L && persisted >= payload.seq) {
            if (!repo.hasPushedEvent(payload)) {
                return agentApi.eventsSince(seq = payload.seq - 1L, limit = 1).filter { it.seq == payload.seq }
            }
            log.info(TAG, "Push wake seq=" + payload.seq + " already applied (lastSeq=" + persisted + ")")
            return emptyList()
        }

        var since = persisted
        val fetched = mutableListOf<Event>()
        var pages = 0
        while (pages < MAX_CATCH_UP_PAGES) {
            val page = agentApi.eventsSince(seq = since, limit = PUSH_FETCH_LIMIT)
            if (page.isEmpty()) break
            pages++
            fetched += page
            val last = page.last().seq
            if (last >= payload.seq || page.size < PUSH_FETCH_LIMIT || last <= since) break
            since = last
        }
        return fetched
            .filter { payload.seq <= 0L || it.seq <= payload.seq }
            .distinctBy { it.seq }
            .sortedBy { it.seq }
    }

    companion object {
        const val TAG = "PushCatchUp"
        const val PUSH_FETCH_LIMIT = 50
        const val MAX_CATCH_UP_PAGES = 20
    }
}
