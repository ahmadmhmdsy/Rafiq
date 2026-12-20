package app.rafiq.data.push

import app.rafiq.core.contracts.AgentApi
import app.rafiq.core.contracts.Event
import app.rafiq.core.contracts.PushPayload
import app.rafiq.data.RafiqLog
import app.rafiq.data.SyncRepository

/**
 * Handles a push wake-up: catches up on server events and turns the relevant ones into
 * notifications. With a [SyncRepository] it starts at the persisted last applied seq (not the
 * pushed seq), pages until the pushed seq is covered and applies the events before notifying, so
 * events missed while the app was not running are never skipped. Split from [PushFetchWorker] so
 * it can be unit-tested without WorkManager.
 */
class PushCatchUp(
    private val agentApi: AgentApi,
    private val notifier: RafiqNotifier,
    private val log: RafiqLog = RafiqLog(),
    private val syncRepository: SyncRepository? = null,
) {
    suspend fun handle(payload: PushPayload): List<Int> {
        val events = if (syncRepository != null) {
            fetchFromPersistedSeq(payload)
        } else {
            // Legacy/unit-test path without a local database: fetch the event the push names.
            agentApi.eventsSince(seq = (payload.seq - 1L).coerceAtLeast(0L), limit = PUSH_FETCH_LIMIT)
        }
        if (events.isEmpty()) {
            log.info(TAG, "Push wake seq=" + payload.seq + " kind=" + payload.kind + ": nothing new")
            return emptyList()
        }
        val posted = notifier.notifyForEvents(events)
        log.info(
            TAG,
            "Push wake seq=" + payload.seq + " kind=" + payload.kind +
                ": fetched " + events.size + " event(s), posted " + posted.size + " notification(s)",
        )
        return posted
    }

    private suspend fun fetchFromPersistedSeq(payload: PushPayload): List<Event> {
        val repo = syncRepository ?: return emptyList()
        val persisted = repo.awaitLastAppliedSeq()
        if (payload.seq > 0L && persisted >= payload.seq) {
            log.info(TAG, "Push wake seq=" + payload.seq + " already applied (lastSeq=$persisted)")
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
        val events = fetched
            .filter { payload.seq <= 0L || it.seq <= payload.seq }
            .distinctBy { it.seq }
            .sortedBy { it.seq }
        if (events.isEmpty()) return emptyList()
        repo.apply(events)
        return events
    }

    companion object {
        const val TAG = "PushCatchUp"
        const val PUSH_FETCH_LIMIT = 50
        const val MAX_CATCH_UP_PAGES = 20
    }
}
