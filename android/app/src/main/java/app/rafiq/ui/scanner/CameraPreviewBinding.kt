package app.rafiq.ui.scanner

import app.rafiq.data.RafiqLog
import com.google.common.util.concurrent.ListenableFuture
import java.util.concurrent.Executor

/**
 * Binds a camera provider once its future completes, unless the preview was already disposed.
 *
 * Extracted from the Compose camera preview so disposal races can be exercised with a fake
 * provider future: after [dispose] the listener must never invoke [onBind], and the disposal
 * path logs `camera_bind_after_dispose_skipped` instead.
 */
class CameraPreviewBinding<T : Any>(
    private val providerFuture: ListenableFuture<T>,
    private val mainExecutor: Executor,
    private val log: RafiqLog,
    private val tag: String = "QrScanner",
    private val onBind: (T) -> Unit,
    private val onError: () -> Unit,
) {
    @Volatile
    private var disposed = false

    private val listener = Runnable {
        if (disposed) {
            log.info(tag, "camera_bind_after_dispose_skipped")
            return@Runnable
        }
        try {
            val provider = providerFuture.get()
            if (disposed) {
                log.info(tag, "camera_bind_after_dispose_skipped")
                return@Runnable
            }
            onBind(provider)
        } catch (ce: java.util.concurrent.CancellationException) {
            if (disposed) {
                log.info(tag, "camera_bind_after_dispose_skipped")
            } else {
                log.error(tag, "camera_bind_failed error=" + (ce.cause ?: ce)::class.simpleName, ce)
                reportError()
            }
        } catch (t: Throwable) {
            if (disposed) {
                log.info(tag, "camera_bind_after_dispose_skipped")
            } else {
                log.error(tag, "camera_bind_failed error=" + (t.cause ?: t)::class.simpleName, t)
                reportError()
            }
        }
    }

    fun start() {
        if (disposed) {
            log.info(tag, "camera_bind_after_dispose_skipped")
            return
        }
        try {
            providerFuture.addListener(listener, mainExecutor)
        } catch (t: Throwable) {
            if (!disposed) {
                log.error(tag, "camera_bind_failed error=" + t::class.simpleName, t)
                reportError()
            }
        }
    }

    fun dispose(onUnbind: () -> Unit = {}) {
        disposed = true
        try {
            onUnbind()
        } catch (_: Throwable) {
            // Provider already released or not bound yet.
        }
    }

    fun isDisposed(): Boolean = disposed

    private fun reportError() {
        try {
            mainExecutor.execute { onError() }
        } catch (_: Throwable) {
            // Main executor unavailable (shutdown) - nothing else to do.
        }
    }
}
