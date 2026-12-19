package app.rafiq.data.push

import app.rafiq.core.contracts.AgentApi
import app.rafiq.core.contracts.PushPayload
import app.rafiq.data.RafiqLog

/**
 * Handles a push wake-up: fetch every event from the pushed seq onwards and turn the relevant
 * ones into notifications. Split from [PushFetchWorker] so it can be unit-tested without
 * WorkManager.
 */
class PushCatchUp(
    private val agentApi: AgentApi,
    private val notifier: RafiqNotifier,
    private val log: RafiqLog = RafiqLog(),
) {
    suspend fun handle(payload: PushPayload): List<Int> {
        val since = (payload.seq - 1L).coerceAtLeast(0L)
        val events = agentApi.eventsSince(seq = since, limit = PUSH_FETCH_LIMIT)
        val posted = notifier.notifyForEvents(events)
        log.info(
            TAG,
            "Push wake seq=" + payload.seq + " kind=" + payload.kind +
                ": fetched " + events.size + " event(s), posted " + posted.size + " notification(s)",
        )
        return posted
    }

    companion object {
        const val TAG = "PushCatchUp"
        const val PUSH_FETCH_LIMIT = 50
    }
}
