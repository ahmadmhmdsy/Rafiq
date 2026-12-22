package app.rafiq.debug

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import app.rafiq.RafiqApplication
import app.rafiq.data.push.RafiqPushService
import org.unifiedpush.android.connector.data.PushEndpoint

/**
 * Debug builds only: feeds a push payload or endpoint into the same code a real push uses, so the
 * push path can be tested without a push service. Only adb can send it (see the debug manifest).
 */
class DebugPushReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val container = (context.applicationContext as RafiqApplication).container
        when (intent.action) {
            ACTION_SIMULATE_PUSH -> {
                val raw = intent.getStringExtra(EXTRA_PAYLOAD).orEmpty()
                val seq = RafiqPushService.handlePushPayload(context.applicationContext, container.rafiqLog, raw)
                if (seq != null) container.rafiqLog.info(TAG, "debug_push_simulated seq=$seq")
            }
            ACTION_SIMULATE_ENDPOINT -> {
                val url = intent.getStringExtra(EXTRA_ENDPOINT)?.takeIf(String::isNotBlank) ?: return
                container.pushEndpointHandler.onEndpoint(PushEndpoint(url, null, false))
                container.rafiqLog.info(TAG, "debug_endpoint_simulated")
            }
        }
    }

    companion object {
        private const val TAG = "DebugPush"
        const val ACTION_SIMULATE_PUSH = "app.rafiq.debug.SIMULATE_PUSH"
        const val ACTION_SIMULATE_ENDPOINT = "app.rafiq.debug.SIMULATE_ENDPOINT"
        const val EXTRA_PAYLOAD = "payload"
        const val EXTRA_ENDPOINT = "endpoint"
    }
}
