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
import app.rafiq.core.contracts.PushMode
import app.rafiq.core.contracts.PushRegistration
import kotlinx.coroutines.CancellationException
import java.io.IOException
import java.util.concurrent.TimeUnit

/**
 * Sends a UnifiedPush endpoint (received while the app process was started by the distributor)
 * to the server. Enqueued by [RafiqPushService] through [UnifiedPushPushController] so the server
 * call survives the push service returning.
 */
class PushRegisterWorker(
    appContext: Context,
    params: WorkerParameters,
) : CoroutineWorker(appContext, params) {

    override suspend fun doWork(): Result {
        val endpoint = inputData.getString(KEY_ENDPOINT) ?: return Result.success()
        val app = applicationContext as? RafiqApplication ?: return Result.success()
        val container = app.container
        val session = container.sessionStore.load() ?: return Result.success()
        // The endpoint may be bound to the VAPID key of a server this device has since left
        // (re-pair/forget). Never PUT a stale endpoint to the current server.
        val stored = container.pushEndpointStore.load()
        if (stored == null || stored.endpoint != endpoint || stored.serverId != session.serverId) {
            container.rafiqLog.info(TAG, "Skipping stale push endpoint registration")
            return Result.success()
        }
        val registration = PushRegistration(
            mode = PushMode.NTFY,
            endpoint = endpoint,
            p256dh = inputData.getString(KEY_P256DH),
            auth = inputData.getString(KEY_AUTH),
        )
        return try {
            container.httpAgentApi.registerPush(registration)
            container.rafiqLog.info(TAG, "UnifiedPush endpoint registered with server")
            Result.success()
        } catch (ce: CancellationException) {
            throw ce
        } catch (e: ApiException) {
            container.rafiqLog.warn(TAG, "Endpoint registration failed: " + e.code + " (" + e.httpStatus + ")")
            if (e.httpStatus in 400..499) Result.success() else retryOrGiveUp()
        } catch (io: IOException) {
            container.rafiqLog.warn(
                TAG,
                "Endpoint registration IO failure: " + (io.message ?: io::class.simpleName),
            )
            retryOrGiveUp()
        } catch (t: Throwable) {
            container.rafiqLog.error(TAG, "Endpoint registration unexpected failure", t)
            Result.success()
        }
    }

    private fun retryOrGiveUp(): Result =
        if (runAttemptCount < MAX_ATTEMPTS) Result.retry() else Result.success()

    companion object {
        private const val TAG = "PushRegister"
        const val KEY_ENDPOINT = "endpoint"
        const val KEY_P256DH = "p256dh"
        const val KEY_AUTH = "auth"
        private const val MAX_ATTEMPTS = 2

        fun enqueue(context: Context, stored: StoredPushEndpoint) {
            val request = OneTimeWorkRequestBuilder<PushRegisterWorker>()
                .setInputData(
                    workDataOf(
                        KEY_ENDPOINT to stored.endpoint,
                        KEY_P256DH to stored.p256dh,
                        KEY_AUTH to stored.auth,
                    ),
                )
                .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, 15, TimeUnit.SECONDS)
                .build()
            WorkManager.getInstance(context.applicationContext).enqueueUniqueWork(
                "rafiq-push-register",
                ExistingWorkPolicy.REPLACE,
                request,
            )
        }
    }
}
