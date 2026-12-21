package app.rafiq

import app.rafiq.data.RafiqLog
import app.rafiq.ui.scanner.CameraPreviewBinding
import com.google.common.util.concurrent.ListenableFuture
import java.util.concurrent.ExecutionException
import java.util.concurrent.Executor
import java.util.concurrent.TimeUnit
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class CameraPreviewBindingTest {

    @Test
    fun `dispose before the provider future completes never binds and logs the skip`() {
        val future = FakeListenableFuture<FakeProvider>()
        val provider = FakeProvider()
        val log = RafiqLog()
        var errors = 0
        var unbound = 0
        val binding = CameraPreviewBinding(
            providerFuture = future,
            mainExecutor = Executor { it.run() },
            log = log,
            tag = "TestScanner",
            onBind = { it.bindToLifecycle() },
            onError = { errors += 1 },
        )

        binding.start()
        binding.dispose { unbound += 1 }
        future.complete(provider)

        assertEquals("bindToLifecycle must not run after dispose", 0, provider.bindCount)
        assertEquals(0, errors)
        assertEquals(1, unbound)
        assertTrue(binding.isDisposed())
        assertTrue(log.lastLines().any { it.contains("camera_bind_after_dispose_skipped") })
        assertFalse(log.lastLines().any { it.contains("camera_bind_failed") })
    }

    @Test
    fun `bind still runs when the future completes before dispose`() {
        val future = FakeListenableFuture<FakeProvider>()
        val provider = FakeProvider()
        val log = RafiqLog()
        var errors = 0
        val binding = CameraPreviewBinding(
            providerFuture = future,
            mainExecutor = Executor { it.run() },
            log = log,
            tag = "TestScanner",
            onBind = { it.bindToLifecycle() },
            onError = { errors += 1 },
        )

        binding.start()
        future.complete(provider)

        assertEquals(1, provider.bindCount)
        assertEquals(0, errors)
        assertFalse(log.lastLines().any { it.contains("camera_bind_after_dispose_skipped") })

        binding.dispose()
        assertTrue(binding.isDisposed())
        assertEquals(1, provider.bindCount)
    }

    @Test
    fun `provider failure reports an error and logs without leaking the exception message`() {
        val future = FakeListenableFuture<FakeProvider>()
        val log = RafiqLog()
        var errors = 0
        val binding = CameraPreviewBinding(
            providerFuture = future,
            mainExecutor = Executor { it.run() },
            log = log,
            tag = "TestScanner",
            onBind = { },
            onError = { errors += 1 },
        )

        binding.start()
        future.fail(IllegalStateException("SECRET_CAMERA_FAILURE"))

        assertEquals(1, errors)
        val lines = log.lastLines()
        assertTrue(lines.any { it.contains("camera_bind_failed") && it.contains("IllegalStateException") })
        assertTrue(
            "stack trace frames from the bind failure should be kept",
            lines.any { it.contains("CameraPreviewBinding.kt") },
        )
        assertFalse(lines.any { it.contains("SECRET_CAMERA_FAILURE") })
    }

    private class FakeProvider {
        var bindCount = 0

        fun bindToLifecycle() {
            bindCount += 1
        }
    }

    private class FakeListenableFuture<T> : ListenableFuture<T> {
        private val lock = Any()
        private var done = false
        private var cancelled = false
        private var value: T? = null
        private var failure: Throwable? = null
        private val listeners = mutableListOf<Pair<Runnable, Executor>>()

        override fun addListener(listener: Runnable, executor: Executor) {
            val alreadyDone = synchronized(lock) {
                if (done) {
                    true
                } else {
                    listeners.add(listener to executor)
                    false
                }
            }
            if (alreadyDone) executor.execute(listener)
        }

        override fun cancel(mayInterruptIfRunning: Boolean): Boolean = synchronized(lock) {
            if (done) {
                false
            } else {
                done = true
                cancelled = true
                listeners.clear()
                true
            }
        }

        override fun isCancelled(): Boolean = synchronized(lock) { cancelled }

        override fun isDone(): Boolean = synchronized(lock) { done }

        override fun get(): T {
            var failure: Throwable? = null
            var value: T? = null
            synchronized(lock) {
                if (!done) throw IllegalStateException("future not complete")
                failure = this.failure
                value = this.value
            }
            if (failure != null) throw ExecutionException(failure)
            @Suppress("UNCHECKED_CAST")
            return value as T
        }

        override fun get(timeout: Long, unit: TimeUnit): T = get()

        fun complete(result: T) {
            val pending = synchronized(lock) {
                done = true
                value = result
                listeners.toList().also { listeners.clear() }
            }
            pending.forEach { (listener, executor) -> executor.execute(listener) }
        }

        fun fail(error: Throwable) {
            val pending = synchronized(lock) {
                done = true
                failure = error
                listeners.toList().also { listeners.clear() }
            }
            pending.forEach { (listener, executor) -> executor.execute(listener) }
        }
    }
}
