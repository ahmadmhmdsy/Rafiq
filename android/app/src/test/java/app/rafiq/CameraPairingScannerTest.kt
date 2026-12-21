package app.rafiq

import android.app.Application
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import androidx.test.core.app.ApplicationProvider
import app.rafiq.data.pairing.CameraPairingScanner
import app.rafiq.ui.scanner.QrScanResultBus
import app.rafiq.ui.scanner.QrScannerActivity
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowLooper

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class CameraPairingScannerTest {

    private lateinit var app: Application

    @Before
    fun setUp() {
        app = ApplicationProvider.getApplicationContext()
        QrScanResultBus.reset()
        shadowOf(app.packageManager).setSystemFeature(PackageManager.FEATURE_CAMERA_ANY, true)
        while (shadowOf(app).nextStartedActivity != null) {
            // Drain any intents left by an earlier test.
        }
    }

    @After
    fun tearDown() {
        QrScanResultBus.reset()
    }

    @Test
    fun `reports unavailable without a camera and does not start the scanner`() = runBlocking {
        shadowOf(app.packageManager).setSystemFeature(PackageManager.FEATURE_CAMERA_ANY, false)
        val scanner = CameraPairingScanner(app)

        assertFalse(scanner.available)
        assertNull(scanner.scan())
        assertFalse(QrScanResultBus.hasPending())
        assertNull(shadowOf(app).nextStartedActivity)
    }

    @Test
    fun `opens QrScannerActivity and returns the scanned link`() = runBlocking {
        val scanner = CameraPairingScanner(app)
        assertTrue(scanner.available)

        val result = async(Dispatchers.Default) { scanner.scan() }
        awaitPending()
        val started = shadowOf(app).nextStartedActivity
        assertNotNull(started)
        assertEquals(QrScannerActivity::class.java.name, started.component?.className)
        assertTrue((started.flags and Intent.FLAG_ACTIVITY_NEW_TASK) != 0)

        QrScanResultBus.deliver("rafiq://pair?v=1&u=https%3A%2F%2Fhome.example&c=TESTCODE&s=srv_1")

        assertEquals(
            "rafiq://pair?v=1&u=https%3A%2F%2Fhome.example&c=TESTCODE&s=srv_1",
            result.await(),
        )
        assertFalse(QrScanResultBus.hasPending())
    }

    @Test
    fun `returns null when the scan is cancelled`() = runBlocking {
        val scanner = CameraPairingScanner(app)
        val result = async(Dispatchers.Default) { scanner.scan() }
        awaitPending()
        shadowOf(app).nextStartedActivity

        QrScanResultBus.cancel()

        assertNull(result.await())
        assertFalse(QrScanResultBus.hasPending())
    }

    @Test
    fun `returns null and clears pending state when the scan times out`() = runBlocking {
        val scanner = CameraPairingScanner(app, timeoutMs = 60L)
        val result = async(Dispatchers.Default) { scanner.scan() }
        awaitPending()
        shadowOf(app).nextStartedActivity

        assertNull(result.await())
        assertFalse(QrScanResultBus.hasPending())
    }

    @Test
    fun `single flight keeps the newest scan active and resolves the previous with null`() = runBlocking {
        val scanner = CameraPairingScanner(app, timeoutMs = 5_000L)
        val first = async(Dispatchers.Default) { scanner.scan() }
        awaitPending()
        val second = async(Dispatchers.Default) { scanner.scan() }
        // The second scan only begins once the main looper runs its start; wait for that and for
        // the superseded first scan to resolve before blocking on it.
        awaitCondition { first.isCompleted && QrScanResultBus.hasPending() }

        assertNull(first.await())
        QrScanResultBus.deliver("second-link")
        assertEquals("second-link", second.await())
    }

    @Test
    fun `result bus delivers only once and has no pending result after reset`() = runBlocking {
        val deferred = QrScanResultBus.begin()
        assertTrue(QrScanResultBus.hasPending())
        QrScanResultBus.deliver("first")
        QrScanResultBus.deliver("late")
        assertEquals("first", deferred.await())
        assertFalse(QrScanResultBus.hasPending())
        assertNull(QrScanResultBus.awaitResult())

        QrScanResultBus.begin()
        QrScanResultBus.reset()
        assertFalse(QrScanResultBus.hasPending())
    }

    private suspend fun awaitPending() = awaitCondition { QrScanResultBus.hasPending() }

    private suspend fun awaitCondition(condition: () -> Boolean) {
        withTimeout(5_000L) {
            while (!condition()) {
                ShadowLooper.idleMainLooper()
                delay(5)
            }
        }
    }
}
