package app.rafiq.data.pairing

import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import app.rafiq.core.contracts.PairingScanner
import app.rafiq.ui.scanner.QrScanResultBus
import app.rafiq.ui.scanner.QrScannerActivity
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

/**
 * Real [PairingScanner]: reports whether the device has a camera and opens [QrScannerActivity],
 * waiting for the decoded text (or null when the user cancels / time runs out).
 */
class CameraPairingScanner(
    context: Context,
    private val timeoutMs: Long = SCAN_TIMEOUT_MS,
) : PairingScanner {
    private val appContext = context.applicationContext

    override val available: Boolean
        get() = appContext.packageManager.hasSystemFeature(PackageManager.FEATURE_CAMERA_ANY)

    override suspend fun scan(): String? {
        if (!available) return null
        val deferred = withContext(Dispatchers.Main.immediate) {
            val pending = QrScanResultBus.begin()
            try {
                val intent = Intent(appContext, QrScannerActivity::class.java).apply {
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
                }
                appContext.startActivity(intent)
                pending
            } catch (_: Throwable) {
                QrScanResultBus.cancelIfPending(pending)
                null
            }
        } ?: return null
        val result = withTimeoutOrNull(timeoutMs) { deferred.await() }
        if (result == null) {
            // Timed out or cancelled: clear only this scan's pending slot so a late deliver
            // cannot leak into the next scan, and so a superseded scan never cancels a newer one.
            QrScanResultBus.cancelIfPending(deferred)
        }
        return result
    }

    companion object {
        const val SCAN_TIMEOUT_MS = 90_000L
    }
}
