package app.rafiq.data.push

import android.content.Context
import app.rafiq.RafiqApplication
import app.rafiq.data.RafiqLog
import org.unifiedpush.android.connector.FailedReason
import org.unifiedpush.android.connector.PushService
import org.unifiedpush.android.connector.data.PushEndpoint
import org.unifiedpush.android.connector.data.PushMessage

/**
 * UnifiedPush entry point, declared in AndroidManifest.xml with the connector's PUSH_EVENT
 * action. The connector handles Web Push decryption and calls these methods.
 */
class RafiqPushService : PushService() {

    private val container get() = (application as RafiqApplication).container

    override fun onNewEndpoint(endpoint: PushEndpoint, instance: String) {
        container.rafiqLog.info(TAG, "New UnifiedPush endpoint (instance=" + instance + ")")
        container.pushEndpointHandler.onEndpoint(endpoint)
    }

    override fun onMessage(message: PushMessage, instance: String) {
        if (!message.decrypted) {
            container.rafiqLog.warn(TAG, "Ignoring encrypted push message (instance=" + instance + ")")
            return
        }
        handlePushPayload(applicationContext, container.rafiqLog, message.content.toString(Charsets.UTF_8))
    }

    override fun onRegistrationFailed(reason: FailedReason, instance: String) {
        container.rafiqLog.warn(
            TAG,
            "UnifiedPush registration failed: " + reason + " (instance=" + instance + ")",
        )
        container.pushEndpointHandler.onRegistrationFailed(reason)
    }

    override fun onUnregistered(instance: String) {
        container.rafiqLog.info(TAG, "UnifiedPush unregistered (instance=" + instance + ")")
        container.pushEndpointHandler.onUnregistered()
    }

    companion object {
        private const val TAG = "RafiqPushService"

        /**
         * One path for every push: a delivered one and a simulated one from the debug build.
         * Returns the event number, or null when the payload is malformed and was ignored.
         */
        fun handlePushPayload(context: Context, log: RafiqLog, raw: String): Long? {
            val payload = PushPayloadCodec.decode(raw)
            if (payload == null) {
                log.warn(TAG, "Ignoring malformed push payload")
                return null
            }
            log.info(TAG, "Push received: seq=" + payload.seq + " kind=" + payload.kind)
            PushFetchWorker.enqueue(context, raw, payload.seq)
            return payload.seq
        }
    }
}
