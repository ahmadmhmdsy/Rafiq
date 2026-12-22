package app.rafiq.data.net

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import app.rafiq.RafiqApplication
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

/**
 * Restores Stay connected after a phone restart or an app update. Without it alerts would
 * silently stop until the app is opened again.
 */
class ConnectionBootReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action !in ACTIONS) return
        val container = (context.applicationContext as RafiqApplication).container
        val pending = goAsync()
        CoroutineScope(Dispatchers.Main.immediate).launch {
            try {
                withTimeoutOrNull(LOAD_TIMEOUT_MS) { container.stayConnectedController.startAfterBoot() }
            } finally {
                pending?.finish()
            }
        }
    }

    companion object {
        private const val LOAD_TIMEOUT_MS = 8_000L
        val ACTIONS = setOf(Intent.ACTION_BOOT_COMPLETED, Intent.ACTION_MY_PACKAGE_REPLACED)
    }
}
