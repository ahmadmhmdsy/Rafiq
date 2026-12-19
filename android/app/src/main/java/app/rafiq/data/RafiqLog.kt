package app.rafiq.data

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.time.Instant
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter

class RafiqLog(private val capacity: Int = MAX_LINES) {

    private val lock = Any()
    private val buffer = ArrayDeque<String>(capacity)

    private val _lines = MutableStateFlow<List<String>>(emptyList())
    val lines: StateFlow<List<String>> = _lines.asStateFlow()

    fun info(tag: String, message: String) {
        append("I", tag, message)
    }

    fun warn(tag: String, message: String) {
        append("W", tag, message)
    }

    fun error(tag: String, message: String, throwable: Throwable? = null) {
        val suffix = throwable?.let { " (${it::class.simpleName}: ${it.message ?: ""})" } ?: ""
        append("E", tag, "$message$suffix")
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

    private fun append(level: String, tag: String, rawMessage: String) {
        val ts = TIME_FORMATTER.format(Instant.now())
        val sanitized = redactSecrets(rawMessage)
        val entry = "$ts $level/$tag: $sanitized"
        synchronized(lock) {
            if (buffer.size >= capacity) {
                buffer.removeFirst()
            }
            buffer.addLast(entry)
            _lines.value = buffer.toList()
        }
    }

    companion object {
        const val MAX_LINES = 500
        const val DIAGNOSTICS_LIMIT = 300

        private val TIME_FORMATTER = DateTimeFormatter.ofPattern("HH:mm:ss.SSS")
            .withZone(ZoneOffset.UTC)

        private val BEARER_REGEX = Regex("(?i)(bearer\\s+)[A-Za-z0-9._~+/=-]+")
        private val TOKEN_PAIR_REGEX = Regex(
            "(?i)\\b(token|pairing_code|pair_code|secret|auth|p256dh)\\s*([=:])\\s*([^\\s,;\"']+)",
        )
        private val PAIRING_CODE_PARAM_REGEX = Regex("([?&]c=)[^&\\s]+")

        fun redactSecrets(input: String): String = input
            .replace(BEARER_REGEX, "$1[REDACTED]")
            .replace(TOKEN_PAIR_REGEX, "$1$2[REDACTED]")
            .replace(PAIRING_CODE_PARAM_REGEX, "$1[REDACTED]")
    }
}
