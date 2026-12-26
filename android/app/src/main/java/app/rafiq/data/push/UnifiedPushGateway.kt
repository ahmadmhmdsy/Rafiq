package app.rafiq.data.push

import android.content.Context
import android.content.pm.PackageManager
import org.unifiedpush.android.connector.UnifiedPush

/**
 * Thin seam over the UnifiedPush connector so [UnifiedPushPushController] can be unit-tested
 * without a real distributor installed.
 */
interface UnifiedPushGateway {
    fun ackDistributor(context: Context): String?
    fun savedDistributor(context: Context): String?

    /** Installed services. Holds RafiqSham's own package when built-in Google push can work. */
    fun distributors(context: Context): List<String>
    fun saveDistributor(context: Context, distributor: String)
    fun distributorLabel(context: Context, distributor: String): String
    fun tryUseCurrentOrDefaultDistributor(context: Context, callback: (Boolean) -> Unit)
    fun register(context: Context, instance: String, messageForDistributor: String?, vapid: String?)
    fun unregister(context: Context, instance: String)
}

class AndroidUnifiedPushGateway : UnifiedPushGateway {
    override fun ackDistributor(context: Context): String? = UnifiedPush.getAckDistributor(context)

    override fun savedDistributor(context: Context): String? = UnifiedPush.getSavedDistributor(context)

    override fun distributors(context: Context): List<String> = UnifiedPush.getDistributors(context)

    override fun saveDistributor(context: Context, distributor: String) {
        UnifiedPush.saveDistributor(context, distributor)
    }

    override fun distributorLabel(context: Context, distributor: String): String = try {
        val packages = context.packageManager
        packages.getApplicationLabel(packages.getApplicationInfo(distributor, 0)).toString()
    } catch (_: PackageManager.NameNotFoundException) {
        distributor
    }

    // The Activity overload shows the distributor picker; RafiqSham also needs the Context overload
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
