package app.rafiq.data.push

import android.content.Context
import androidx.work.BackoffPolicy
import androidx.work.CoroutineWorker
import androidx.work.ExistingWorkPolicy
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import androidx.work.workDataOf
import app.rafiq.RafiqApplication
import app.rafiq.core.contracts.ApiException
import app.rafiq.core.contracts.PushPayload
import app.rafiq.data.RafiqLog
import kotlinx.coroutines.CancellationException
import java.io.IOException
import java.util.concurrent.TimeUnit

/**
 * Runs after a UnifiedPush message wakes the app: catches up on events from the pushed seq and
 * posts notifications. WorkManager keeps it alive if the process is killed right after the push.
 */
class PushFetchWorker(
    appContext: Context,
    params: WorkerParameters,
) : CoroutineWorker(appContext, params) {

    override suspend fun doWork(): Result {
        val app = applicationContext as? RafiqApplication ?: return Result.success()
        val container = app.container
        val log = container.rafiqLog
        val raw = inputData.getString(KEY_PAYLOAD)
        if (raw == null) {
            log.info(TAG, "push_fetch_worker_outcome result=skipped_no_payload")
            return Result.success()
        }
        val payload = PushPayloadCodec.decode(raw)
        if (payload == null) {
            log.info(TAG, "push_fetch_worker_outcome result=skipped_bad_payload")
            return Result.success()
        }
        val ref = " seq=" + payload.seq + " kind=" + payload.kind +
            " approval_id=" + (payload.approvalId ?: "-")
        log.info(
            TAG,
            "push_fetch_worker_start" + ref + " attempt=" + runAttemptCount,
        )
        if (container.sessionStore.load() == null) {
            log.info(TAG, "push_fetch_worker_outcome" + ref + " result=skipped_no_session")
            return Result.success()
        }
        return run(
            payload = payload,
            attempt = runAttemptCount,
            log = log,
            catchUp = { container.pushCatchUp.handle(it) },
            onMissed = { container.rafiqNotifier.postMissedAlert(it.kind, it.approvalId) },
        )
    }

    companion object {
        private const val TAG = "PushFetchWorker"
        const val KEY_PAYLOAD = "payload"
        internal const val MAX_ATTEMPTS = 2

        /**
         * Runs one catch-up attempt; one that ran out of time is retried like a failed one. When it
         * is out of attempts, or fails in a way a retry will not fix, [onMissed] tells the user
         * something is waiting instead of dropping the push.
         */
        internal suspend fun run(
            payload: PushPayload,
            attempt: Int,
            log: RafiqLog,
            catchUp: suspend (PushPayload) -> PushCatchUpResult,
            onMissed: (PushPayload) -> Unit,
        ): Result {
            val ref = " seq=" + payload.seq + " kind=" + payload.kind +
                " approval_id=" + (payload.approvalId ?: "-")
            return try {
                if (catchUp(payload).finished) {
                    log.info(TAG, "push_fetch_worker_outcome" + ref + " result=success")
                    Result.success()
                } else {
                    val result = retryOrGiveUp(payload, attempt, onMissed)
                    log.info(
                        TAG,
                        "push_fetch_worker_outcome" + ref + " result_code=unfinished" +
                            " result=" + if (attempt < MAX_ATTEMPTS) "retry" else "give_up",
                    )
                    result
                }
            } catch (ce: CancellationException) {
                throw ce
            } catch (e: ApiException) {
                log.warn(
                    TAG,
                    "Push catch-up failed: " + e.code + " (" + e.httpStatus + ")",
                )
                val ignored = e.httpStatus == 401 || e.httpStatus == 403
                val result = if (ignored) Result.success() else retryOrGiveUp(payload, attempt, onMissed)
                log.info(
                    TAG,
                    "push_fetch_worker_outcome" + ref + " result_code=http_" + e.httpStatus +
                        " result=" + if (ignored) "success_ignored" else if (attempt < MAX_ATTEMPTS) "retry" else "give_up",
                )
                result
            } catch (io: IOException) {
                log.warn(
                    TAG,
                    "Push catch-up IO failure: " + (io.message ?: io::class.simpleName),
                )
                val result = retryOrGiveUp(payload, attempt, onMissed)
                log.info(
                    TAG,
                    "push_fetch_worker_outcome" + ref + " result_code=io_failure" +
                        " result=" + if (attempt < MAX_ATTEMPTS) "retry" else "give_up",
                )
                result
            } catch (t: Throwable) {
                log.error(TAG, "Push catch-up unexpected failure", t)
                onMissed(payload)
                log.info(TAG, "push_fetch_worker_outcome" + ref + " result_code=error result=success")
                Result.success()
            }
        }

        private fun retryOrGiveUp(
            payload: PushPayload,
            attempt: Int,
            onMissed: (PushPayload) -> Unit,
        ): Result {
            if (attempt < MAX_ATTEMPTS) return Result.retry()
            onMissed(payload)
            return Result.success()
        }

        fun enqueue(context: Context, rawPayload: String, seq: Long) {
            val request = OneTimeWorkRequestBuilder<PushFetchWorker>()
                .setInputData(workDataOf(KEY_PAYLOAD to rawPayload))
                .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, 15, TimeUnit.SECONDS)
                .build()
            WorkManager.getInstance(context.applicationContext).enqueueUniqueWork(
                "rafiq-push-" + seq,
                ExistingWorkPolicy.KEEP,
                request,
            )
        }
    }
}
