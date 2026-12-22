package app.rafiq.data.net

import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import app.rafiq.data.RafiqLog
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/** Process-wide network presence signal used by the event stream and later the background service. */
interface NetworkMonitor {
    val isOnline: StateFlow<Boolean>
}

/**
 * Reports whether any active network can carry IP traffic. Uses NET_CAPABILITY_INTERNET rather
 * than VALIDATED so a local LAN server (no public internet) is not treated as offline.
 */
class AndroidNetworkMonitor(
    context: Context,
    private val log: RafiqLog = RafiqLog(),
    private val onlineProvider: (() -> Boolean)? = null,
) : NetworkMonitor {
    private val connectivityManager: ConnectivityManager? =
        context.applicationContext.getSystemService(ConnectivityManager::class.java)

    // Start optimistic (online) so startup never flashes the offline shell before the first
    // real connectivity check; refreshNow right below flips to offline only if truly offline.
    private val _isOnline = MutableStateFlow(true)
    override val isOnline: StateFlow<Boolean> = _isOnline.asStateFlow()

    private val callback = object : ConnectivityManager.NetworkCallback() {
        override fun onAvailable(network: Network) = applyOnline(true)
        override fun onLost(network: Network) = applyOnline(false)
        override fun onCapabilitiesChanged(network: Network, networkCapabilities: NetworkCapabilities) =
            applyOnline(networkCapabilities.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET))
        override fun onUnavailable() = applyOnline(false)
    }

    init {
        val cm = connectivityManager
        if (cm == null) {
            log.warn(TAG, "network_callback_unavailable")
        } else {
            try {
                cm.registerDefaultNetworkCallback(callback)
            } catch (t: Throwable) {
                log.warn(TAG, "network_callback_register_failed error=" + t::class.simpleName)
            }
        }
        refreshNow()
    }

    private fun currentOnline(): Boolean = onlineProvider?.invoke() ?: computeOnline()

    internal fun refreshNow() {
        applyOnline(currentOnline())
    }

    @Synchronized
    private fun applyOnline(online: Boolean) {
        val previous = _isOnline.value
        if (online == previous) return
        _isOnline.value = online
        if (online) {
            log.info(TAG, "network_available")
        } else {
            log.warn(TAG, "network_lost")
        }
    }

    private fun computeOnline(): Boolean {
        val cm = connectivityManager ?: return true
        val networks = try {
            cm.allNetworks
        } catch (_: Throwable) {
            return true
        }
        return networks.any { network ->
            cm.getNetworkCapabilities(network)
                ?.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET) == true
        }
    }

    private companion object {
        const val TAG = "NetworkMonitor"
    }
}
