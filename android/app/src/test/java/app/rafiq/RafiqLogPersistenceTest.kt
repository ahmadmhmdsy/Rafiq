package app.rafiq

import android.content.Context
import android.content.ContextWrapper
import androidx.test.core.app.ApplicationProvider
import app.rafiq.data.RafiqLog
import java.io.File
import java.time.Instant
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference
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

        val logcat = ShadowLog.getLogsForTag("RafiqSham/Persist").joinToString("\n") { it.msg }
        assertTrue(logcat.contains("IllegalStateException"))
        assertTrue(logcat.contains("RafiqLogPersistenceTest"))
        assertTrue(logcat.contains("[REDACTED]"))
        assertFalse(logcat.contains("super-secret-token"))
        assertFalse(logcat.contains("rfq_abcdefgh12345678"))
        assertFalse(logcat.contains("token=abc123"))
    }

    @Test
    fun `file and diagnostics lines include an ISO date and time`() {
        val log = RafiqLog(context)
        val before = Instant.now().minusSeconds(2)
        log.info("Persist", "iso-line")
        waitUntil { readFile(logFile).contains("iso-line") }

        val fileLine = readFile(logFile).lineSequence().first { it.contains("iso-line") }
        val memoryLine = log.lastLines().first { it.contains("iso-line") }
        val diagnosticsLine = log.lastLines(RafiqLog.DIAGNOSTICS_LIMIT).first { it.contains("iso-line") }
        val isoDateTime = Regex("^\\d{4}-\\d{2}-\\d{2}T\\d{2}:\\d{2}:\\d{2}\\.\\d{3}Z ")
        assertTrue("file line should start with ISO date/time: $fileLine", isoDateTime.containsMatchIn(fileLine))
        assertTrue("memory line should start with ISO date/time: $memoryLine", isoDateTime.containsMatchIn(memoryLine))
        assertEquals(memoryLine, diagnosticsLine)
        assertTrue(fileLine.endsWith(" I/Persist: iso-line"))
        val timestamp = Instant.parse(fileLine.substringBefore(' '))
        assertFalse(timestamp.isBefore(before))
        assertTrue(timestamp.isBefore(Instant.now().plusSeconds(2)))
    }

    @Test
    fun `a new log instance reads back earlier lines with secrets redacted`() {
        val first = RafiqLog(context)
        first.info("Persist", "first-line Bearer xyz-secret")
        first.info("Persist", "second-line rfq_abcdefgh12345678")
        waitUntil { readFile(logFile).contains("second-line") }

        val second = RafiqLog(context)
        waitUntil {
            val lines = second.lastLines()
            lines.any { it.contains("first-line") } && lines.any { it.contains("second-line") }
        }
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
        waitUntil { second.lastLines(RafiqLog.DIAGNOSTICS_LIMIT).size == RafiqLog.DIAGNOSTICS_LIMIT }
        val diagnostics = second.lastLines(RafiqLog.DIAGNOSTICS_LIMIT)
        assertEquals(RafiqLog.DIAGNOSTICS_LIMIT, diagnostics.size)
        assertTrue(diagnostics.first().contains("persisted-line-51"))
        assertTrue(diagnostics.last().contains("persisted-line-350"))
    }

    @Test
    fun `existing log loads on the writer thread and keeps lines logged while loading`() {
        logsDir.mkdirs()
        logFile.writeText("2026-12-20T23:59:58.000Z I/Persist: loaded-before-start\n")
        val loadStarted = CountDownLatch(1)
        val releaseLoad = CountDownLatch(1)
        val firstTouch = AtomicBoolean(true)
        val loadThread = AtomicReference<String>()
        val touchedBy = CopyOnWriteArrayList<String>()
        val wrapped = object : ContextWrapper(context) {
            override fun getApplicationContext(): Context = this

            override fun getFilesDir(): File {
                if (firstTouch.compareAndSet(true, false)) {
                    loadThread.set(Thread.currentThread().name)
                    loadStarted.countDown()
                    releaseLoad.await(5, TimeUnit.SECONDS)
                }
                touchedBy.add(Thread.currentThread().name)
                return super.getFilesDir()
            }
        }

        val log = RafiqLog(wrapped)
        assertTrue("constructor must not wait for the log file", loadStarted.await(5, TimeUnit.SECONDS))
        assertEquals("rafiq-log-writer", loadThread.get())
        log.info("Persist", "fresh-while-loading")
        releaseLoad.countDown()
        waitUntil {
            val lines = log.lastLines()
            lines.any { it.contains("loaded-before-start") } &&
                lines.any { it.contains("fresh-while-loading") }
        }
        assertTrue(touchedBy.none { it == Thread.currentThread().name })
        assertTrue(log.lastLines().any { it.contains("loaded-before-start") })
        assertTrue(log.lastLines().any { it.contains("fresh-while-loading") })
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
        // The app's own log starts in the background and may create the folder again after setUp.
        waitUntil {
            logsDir.deleteRecursively()
            runCatching { logsDir.writeText("blocker") }.isSuccess
        }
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
