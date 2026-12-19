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
        val raw = inputData.getString(KEY_PAYLOAD) ?: return Result.success()
        val payload = PushPayloadCodec.decode(raw) ?: return Result.success()
        val app = applicationContext as? RafiqApplication ?: return Result.success()
        val container = app.container
        if (container.sessionStore.load() == null) return Result.success()
        return try {
            container.pushCatchUp.handle(payload)
            Result.success()
        } catch (ce: CancellationException) {
            throw ce
        } catch (e: ApiException) {
            container.rafiqLog.warn(
                TAG,
                "Push catch-up failed: " + e.code + " (" + e.httpStatus + ")",
            )
            if (e.httpStatus == 401 || e.httpStatus == 403) Result.success() else retryOrGiveUp()
        } catch (io: IOException) {
            container.rafiqLog.warn(
                TAG,
                "Push catch-up IO failure: " + (io.message ?: io::class.simpleName),
            )
            retryOrGiveUp()
        } catch (t: Throwable) {
            container.rafiqLog.error(TAG, "Push catch-up unexpected failure", t)
            Result.success()
        }
    }

    private fun retryOrGiveUp(): Result =
        if (runAttemptCount < MAX_ATTEMPTS) Result.retry() else Result.success()

    companion object {
        private const val TAG = "PushFetchWorker"
        const val KEY_PAYLOAD = "payload"
        private const val MAX_ATTEMPTS = 2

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
