package app.rafiq.ui.scanner

import kotlinx.coroutines.CompletableDeferred

/**
 * Process-wide bridge between [CameraPairingScanner] and [QrScannerActivity]. The scanner
 * begins a scan and awaits the result; the Activity delivers the first decoded QR text (or
 * null on cancel / camera denial / back).
 */
object QrScanResultBus {
    private val lock = Any()
    private var pending: CompletableDeferred<String?>? = null

    /** Starts a new scan, resolving any previous uncompleted scan with null. */
    fun begin(): CompletableDeferred<String?> = synchronized(lock) {
        pending?.complete(null)
        val deferred = CompletableDeferred<String?>()
        pending = deferred
        deferred
    }

    /** Delivers the scan result and clears the pending scan. */
    fun deliver(result: String?) {
        val deferred = synchronized(lock) {
            val current = pending
            pending = null
            current
        }
        deferred?.complete(result)
    }

    fun cancel() = deliver(null)

    /**
     * Clears and completes [deferred] only when it is still the current pending scan. A scan
     * that was superseded by a newer begin() must not cancel the newer scan when it finishes.
     */
    fun cancelIfPending(deferred: CompletableDeferred<String?>) {
        val wasPending = synchronized(lock) {
            if (pending === deferred) {
                pending = null
                true
            } else {
                false
            }
        }
        if (wasPending) {
            deferred.complete(null)
        }
    }

    /** True while a scan is waiting for its result (used by tests and diagnostics). */
    fun hasPending(): Boolean = synchronized(lock) { pending != null }

    /** Suspends until the current scan delivers a result; returns null when none is pending. */
    suspend fun awaitResult(): String? {
        val deferred = synchronized(lock) { pending } ?: return null
        return deferred.await()
    }

    /** Test hook: forget any pending scan. */
    fun reset() {
        synchronized(lock) {
            pending = null
        }
    }
}
