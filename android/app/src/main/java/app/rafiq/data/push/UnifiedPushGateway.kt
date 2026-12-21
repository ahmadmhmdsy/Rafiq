package app.rafiq.data.push

import android.content.Context
import org.unifiedpush.android.connector.UnifiedPush

/**
 * Thin seam over the UnifiedPush connector so [UnifiedPushPushController] can be unit-tested
 * without a real distributor installed.
 */
interface UnifiedPushGateway {
    fun ackDistributor(context: Context): String?
    fun tryUseCurrentOrDefaultDistributor(context: Context, callback: (Boolean) -> Unit)
    fun register(context: Context, instance: String, messageForDistributor: String?, vapid: String?)
    fun unregister(context: Context, instance: String)
}

class AndroidUnifiedPushGateway : UnifiedPushGateway {
    override fun ackDistributor(context: Context): String? = UnifiedPush.getAckDistributor(context)

    // The Activity overload shows the distributor picker; Rafiq also needs the Context overload
    // when no Activity is resumed (bootstrap / background service), so keep this one call.
    @Suppress("DEPRECATION")
    override fun tryUseCurrentOrDefaultDistributor(context: Context, callback: (Boolean) -> Unit) {
        UnifiedPush.tryUseCurrentOrDefaultDistributor(context, callback)
    }

    override fun register(context: Context, instance: String, messageForDistributor: String?, vapid: String?) {
        UnifiedPush.register(context, instance, messageForDistributor, vapid)
    }

    override fun unregister(context: Context, instance: String) {
        UnifiedPush.unregister(context, instance)
    }
}
