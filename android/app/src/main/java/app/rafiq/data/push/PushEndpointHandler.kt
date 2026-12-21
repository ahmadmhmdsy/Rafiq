package app.rafiq.data.push

import org.unifiedpush.android.connector.FailedReason
import org.unifiedpush.android.connector.data.PushEndpoint

/** Events delivered by the UnifiedPush distributor through [RafiqPushService]. */
interface PushEndpointHandler {
    fun onEndpoint(endpoint: PushEndpoint)
    fun onRegistrationFailed(reason: FailedReason)
    fun onUnregistered()
}
