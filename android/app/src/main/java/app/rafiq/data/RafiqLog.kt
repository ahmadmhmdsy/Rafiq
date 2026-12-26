package app.rafiq.data

import android.content.Context
import android.util.Log
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.io.File
import java.io.IOException
import java.time.Instant
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import java.util.concurrent.Callable
import java.util.concurrent.Executors
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * In-memory diagnostics log mirrored to logcat and a rotating file on disk.
 *
 * The in-memory ring buffer is the source for the diagnostics screen; when a [Context] is
 * supplied each entry is also written to `filesDir/logs/rafiq.log` off the main thread and
 * emitted to logcat under `RafiqSham/<tag>`. Every line starts with an ISO-8601 UTC date/time.
 * Every write is redacted first; existing file lines are loaded on the writer thread so app
 * startup never blocks on disk. File failures are swallowed so logging can never take down
 * the app.
 */
class RafiqLog(
    context: Context? = null,
    private val capacity: Int = MAX_LINES,
) {
    constructor(capacity: Int) : this(null, capacity)

    private val lock = Any()
    private val buffer = ArrayDeque<String>(capacity.coerceAtLeast(1))
    private val appContext: Context? = context?.applicationContext
    private val writer = if (appContext != null) {
        Executors.newSingleThreadExecutor { runnable ->
            Thread(runnable, "rafiq-log-writer").apply { isDaemon = true }
        }
    } else {
        null
    }

    /** Set by [deleteAll], so a file load that is still queued can't bring old lines back. */
    private var existingLinesDropped = false

    private val _lines = MutableStateFlow<List<String>>(emptyList())
    val lines: StateFlow<List<String>> = _lines.asStateFlow()

    init {
        if (appContext != null) {
            enqueueLoadExistingLines(appContext)
        }
    }

    fun info(tag: String, message: String) {
        appendEntries("I", tag, listOf(message))
    }

    fun warn(tag: String, message: String) {
        appendEntries("W", tag, listOf(message))
    }

    fun error(tag: String, message: String, throwable: Throwable? = null) {
        // Only the throwable type and stack frames are logged: exception messages can carry
        // tokens or user data and are never written to memory, logcat or the log file.
        val suffix = throwable?.let { " (${it::class.simpleName})" } ?: ""
        val entries = mutableListOf<String>()
        entries.add(message + suffix)
        if (throwable != null) {
            val stackLines = try {
                val frames = mutableListOf<String>()
                val seen = HashSet<Throwable>()
                var current: Throwable? = throwable
                while (current != null && seen.add(current) && frames.size < MAX_STACK_TRACE_LINES - 1) {
                    for (frame in current.stackTrace) {
                        if (frames.size >= MAX_STACK_TRACE_LINES - 1) break
                        frames.add("\tat $frame")
                    }
                    current = current.cause
                }
                frames
            } catch (_: Throwable) {
                emptyList()
            }
            entries.addAll(stackLines)
        }
        appendEntries("E", tag, entries)
    }

    fun lastLines(limit: Int = DIAGNOSTICS_LIMIT): List<String> = synchronized(lock) {
        if (buffer.size <= limit) buffer.toList() else buffer.toList().takeLast(limit)
    }

    fun clear() {
        synchronized(lock) {
            buffer.clear()
            _lines.value = emptyList()
        }
    }

    /** Clears the log in memory and deletes both log files. Returns once the files are gone. */
    suspend fun deleteAll() {
        synchronized(lock) {
            existingLinesDropped = true
            buffer.clear()
            _lines.value = emptyList()
        }
        val executor = writer ?: return
        val context = appContext ?: return
        withContext(Dispatchers.IO) {
            // On the writer thread, so lines queued before this call can't recreate the file.
            executor.submit(
                Callable {
                    val file = logFile(context)
                    for (target in listOf(file, File(file.parentFile, BACKUP_FILE_NAME))) {
                        if (target.exists() && !target.delete()) {
                            throw IOException("Could not delete a log file")
                        }
                    }
                },
            ).get()
        }
    }

    private fun appendEntries(level: String, tag: String, rawLines: List<String>) {
        // One log entry per physical line keeps file, logcat and diagnostics lines aligned.
        val flattened = rawLines.flatMap { it.lineSequence().toList() }
        if (flattened.isEmpty()) return
        val ts = TIME_FORMATTER.format(Instant.now())
        val entries = flattened.map { raw ->
            val sanitized = redactSecrets(raw)
            "$ts $level/$tag: $sanitized"
        }
        synchronized(lock) {
            for (entry in entries) {
                while (buffer.size >= capacity.coerceAtLeast(1)) {
                    buffer.removeFirst()
                }
                buffer.addLast(entry)
            }
            _lines.value = buffer.toList()
        }
        for (entry in entries) {
            logToLogcat(level, tag, entry)
        }
        enqueueFileWrite(entries.joinToString(separator = "\n", postfix = "\n"))
    }

    private fun logToLogcat(level: String, tag: String, entry: String) {
        val logTag = "RafiqSham/$tag"
        try {
            when (level) {
                "E" -> Log.e(logTag, entry)
                "W" -> Log.w(logTag, entry)
                else -> Log.i(logTag, entry)
            }
        } catch (_: Throwable) {
            // Logcat can be unavailable in some test/JVM environments; never fail a log call.
        }
    }

    private fun enqueueLoadExistingLines(context: Context) {
        val executor = writer ?: return
        try {
            executor.execute { loadExistingLines(context) }
        } catch (_: Throwable) {
            // Executor rejected (shutdown); in-memory logging still works.
        }
    }

    private fun loadExistingLines(context: Context) {
        try {
            val file = logFile(context)
            if (!file.isFile) return
            val lines = file.readLines(Charsets.UTF_8)
                .filter { it.isNotBlank() }
                .map { redactSecrets(it) }
                .takeLast(capacity.coerceAtLeast(1))
            if (lines.isEmpty()) return
            synchronized(lock) {
                if (existingLinesDropped) return
                // The writer runs the load before any queued write, but entries can still be
                // logged in memory while the file is being read; keep those newer lines.
                val merged = (lines + buffer.toList()).takeLast(capacity.coerceAtLeast(1))
                buffer.clear()
                merged.forEach { buffer.addLast(it) }
                _lines.value = buffer.toList()
            }
        } catch (_: Throwable) {
            // A corrupt or unreadable file must not stop logging in this process.
        }
    }

    private fun enqueueFileWrite(text: String) {
        val executor = writer ?: return
        val context = appContext ?: return
        try {
            executor.execute {
                try {
                    appendToFile(context, text)
                } catch (_: Throwable) {
                    // Disk full / permission revoked: keep the in-memory log and continue.
                }
            }
        } catch (_: Throwable) {
            // Executor rejected (shutdown); never crash the caller.
        }
    }

    private fun appendToFile(context: Context, text: String) {
        val file = logFile(context)
        val dir = file.parentFile
        if (dir != null && !dir.exists()) {
            dir.mkdirs()
        }
        val bytes = text.toByteArray(Charsets.UTF_8)
        if (file.exists() && file.length() + bytes.size > MAX_FILE_BYTES) {
            val backup = File(file.parentFile, BACKUP_FILE_NAME)
            if (backup.exists()) backup.delete()
            if (!file.renameTo(backup)) {
                // Rotation failed; try copying then truncating so recent lines still land.
                backup.writeBytes(file.readBytes())
                file.writeBytes(ByteArray(0))
            }
        }
        file.appendBytes(bytes)
    }

    private fun logFile(context: Context): File =
        File(File(context.filesDir, LOG_DIR), LOG_FILE_NAME)

    companion object {
        const val MAX_LINES = 500
        const val DIAGNOSTICS_LIMIT = 300
        const val MAX_STACK_TRACE_LINES = 40
        const val MAX_FILE_BYTES = 1_048_576L
        const val LOG_DIR = "logs"
        const val LOG_FILE_NAME = "rafiq.log"
        const val BACKUP_FILE_NAME = "rafiq.log.1"

        private val TIME_FORMATTER = DateTimeFormatter.ofPattern("yyyy-MM-dd'T'HH:mm:ss.SSS'Z'")
            .withZone(ZoneOffset.UTC)

        private val BEARER_REGEX = Regex("(?i)(bearer\\s+)[A-Za-z0-9._~+/=-]+")
        private val RFQ_TOKEN_REGEX = Regex("\\brfq_[A-Za-z0-9_-]+")
        private val TOKEN_PAIR_REGEX = Regex(
            "(?i)\\b(token|pairing_code|pair_code|secret|auth|p256dh|api[_-]?key)\\s*([=:])\\s*([^\\s,;\"']+)",
        )
        private val PAIRING_CODE_PARAM_REGEX = Regex("([?&]c=)[^&\\s]+")

        fun redactSecrets(input: String): String = input
            .replace(BEARER_REGEX, "$1[REDACTED]")
            .replace(RFQ_TOKEN_REGEX, "[REDACTED]")
            .replace(TOKEN_PAIR_REGEX, "$1$2[REDACTED]")
            .replace(PAIRING_CODE_PARAM_REGEX, "$1[REDACTED]")
    }
}
