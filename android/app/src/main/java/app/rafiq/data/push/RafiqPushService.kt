package app.rafiq.data.push

import app.rafiq.RafiqApplication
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
        val raw = message.content.toString(Charsets.UTF_8)
        val payload = PushPayloadCodec.decode(raw)
        if (payload == null) {
            container.rafiqLog.warn(TAG, "Ignoring malformed push payload (instance=" + instance + ")")
            return
        }
        container.rafiqLog.info(TAG, "Push received: seq=" + payload.seq + " kind=" + payload.kind)
        PushFetchWorker.enqueue(applicationContext, raw, payload.seq)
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
    }
}
