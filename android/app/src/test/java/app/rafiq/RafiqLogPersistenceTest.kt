package app.rafiq

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import app.rafiq.data.RafiqLog
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowLog

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class RafiqLogPersistenceTest {

    private lateinit var context: Context

    private val logsDir: File
        get() = File(context.filesDir, RafiqLog.LOG_DIR)
    private val logFile: File
        get() = File(logsDir, RafiqLog.LOG_FILE_NAME)
    private val backupFile: File
        get() = File(logsDir, RafiqLog.BACKUP_FILE_NAME)

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        logsDir.deleteRecursively()
        ShadowLog.clear()
    }

    @Test
    fun `error writes redacted stack trace to memory file and logcat`() {
        val log = RafiqLog(context)
        val secretMessage = "failed Bearer super-secret-token rfq_abcdefgh12345678"
        val throwable = IllegalStateException("token=abc123 rfq_abcdefgh12345678")

        log.error("Persist", secretMessage, throwable)
        waitUntil { readFile(logFile).contains("IllegalStateException") }

        val fileText = readFile(logFile)
        assertTrue(fileText.contains("E/Persist: failed"))
        assertTrue(fileText.contains("IllegalStateException"))
        assertTrue(fileText.contains("RafiqLogPersistenceTest"))
        assertTrue(fileText.contains("[REDACTED]"))
        assertFalse(fileText.contains("super-secret-token"))
        assertFalse(fileText.contains("rfq_abcdefgh12345678"))
        assertFalse(fileText.contains("token=abc123"))

        val memory = log.lastLines()
        assertTrue(memory.any { it.contains("E/Persist") && it.contains("IllegalStateException") })
        assertTrue(memory.any { it.contains("RafiqLogPersistenceTest") })
        assertTrue("stack trace should be bounded", memory.size <= RafiqLog.MAX_STACK_TRACE_LINES)

        val logcat = ShadowLog.getLogsForTag("Rafiq/Persist").joinToString("\n") { it.msg }
        assertTrue(logcat.contains("IllegalStateException"))
        assertTrue(logcat.contains("RafiqLogPersistenceTest"))
        assertTrue(logcat.contains("[REDACTED]"))
        assertFalse(logcat.contains("super-secret-token"))
        assertFalse(logcat.contains("rfq_abcdefgh12345678"))
        assertFalse(logcat.contains("token=abc123"))
    }

    @Test
    fun `a new log instance reads back earlier lines with secrets redacted`() {
        val first = RafiqLog(context)
        first.info("Persist", "first-line Bearer xyz-secret")
        first.info("Persist", "second-line rfq_abcdefgh12345678")
        waitUntil { readFile(logFile).contains("second-line") }

        val second = RafiqLog(context)
        val lines = second.lastLines()
        assertTrue(lines.any { it.contains("first-line") })
        assertTrue(lines.any { it.contains("second-line") })
        val joined = lines.joinToString("\n")
        assertFalse(joined.contains("xyz-secret"))
        assertFalse(joined.contains("rfq_abcdefgh12345678"))
        assertTrue(joined.contains("[REDACTED]"))
    }

    @Test
    fun `diagnostics after restart keep only the most recent 300 lines`() {
        val first = RafiqLog(context)
        for (i in 1..350) {
            first.info("Persist", "persisted-line-$i")
        }
        waitUntil(timeoutMs = 15_000) { readFile(logFile).contains("persisted-line-350") }

        val second = RafiqLog(context)
        val diagnostics = second.lastLines(RafiqLog.DIAGNOSTICS_LIMIT)
        assertEquals(RafiqLog.DIAGNOSTICS_LIMIT, diagnostics.size)
        assertTrue(diagnostics.first().contains("persisted-line-51"))
        assertTrue(diagnostics.last().contains("persisted-line-350"))
    }

    @Test
    fun `log file rotates to one backup once it would exceed one megabyte`() {
        val log = RafiqLog(context)
        for (i in 1..12) {
            log.info("Rotate", "rotate-$i " + "x".repeat(100_000))
        }
        waitUntil(timeoutMs = 15_000) { readFile(logFile).contains("rotate-12 ") }

        assertTrue("backup should exist after rotation", backupFile.isFile)
        assertTrue(backupFile.length() > 0)
        assertTrue(logFile.length() <= RafiqLog.MAX_FILE_BYTES)
        assertTrue(backupFile.length() <= RafiqLog.MAX_FILE_BYTES)
        assertTrue(readFile(backupFile).contains("rotate-1 "))
        assertTrue(readFile(logFile).contains("rotate-12 "))
    }

    @Test
    fun `a blocked log directory never crashes logging`() {
        logsDir.writeText("blocker")
        try {
            val log = RafiqLog(context)
            log.info("Persist", "still-works")
            log.warn("Persist", "still-works-warning")
            assertTrue(log.lastLines().any { it.contains("still-works") })
            assertTrue(log.lastLines().any { it.contains("still-works-warning") })
            // Give the writer thread time to hit and swallow the failed open before cleanup.
            Thread.sleep(250)
        } finally {
            logsDir.delete()
        }
    }

    private fun readFile(file: File): String = try {
        if (file.isFile) file.readText() else ""
    } catch (_: Throwable) {
        ""
    }

    private fun waitUntil(timeoutMs: Long = 5_000, condition: () -> Boolean) {
        val deadline = System.currentTimeMillis() + timeoutMs
        while (System.currentTimeMillis() < deadline) {
            if (condition()) return
            Thread.sleep(20)
        }
        assertTrue("condition not met within ${timeoutMs}ms", condition())
    }
}
