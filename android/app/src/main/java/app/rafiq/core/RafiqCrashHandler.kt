package app.rafiq.core

import android.content.Context
import android.content.Intent
import android.os.Process
import app.rafiq.ui.screens.CrashFallbackActivity
import kotlin.system.exitProcess

/**
 * Catches unexpected uncaught exceptions and routes the user to [CrashFallbackActivity]
 * instead of showing the system crash dialog. Guards against rapid crash loops.
 */
class RafiqCrashHandler(
    private val appContext: Context,
    private val defaultHandler: Thread.UncaughtExceptionHandler?,
) : Thread.UncaughtExceptionHandler {

    override fun uncaughtException(thread: Thread, throwable: Throwable) {
        val now = System.currentTimeMillis()
        val prefs = appContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        val lastCrashMs = prefs.getLong(KEY_LAST_CRASH_MS, 0L)

        // Prevent infinite restart/fallback loops if the fallback screen itself fails.
        if (now - lastCrashMs < CRASH_LOOP_WINDOW_MS) {
            defaultHandler?.uncaughtException(thread, throwable)
            return
        }

        prefs.edit().putLong(KEY_LAST_CRASH_MS, now).apply()

        val summary = formatSanitizedSummary(throwable)
        val launched = runCatching {
            val intent = Intent(appContext, CrashFallbackActivity::class.java).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK)
                putExtra(CrashFallbackActivity.EXTRA_ERROR_DETAILS, summary)
            }
            appContext.startActivity(intent)
        }.isSuccess

        if (!launched) {
            defaultHandler?.uncaughtException(thread, throwable)
            return
        }

        Process.killProcess(Process.myPid())
        exitProcess(10)
    }

    companion object {
        private const val PREFS_NAME = "rafiq_crash_guard"
        private const val KEY_LAST_CRASH_MS = "last_crash_ms"
        private const val CRASH_LOOP_WINDOW_MS = 3_000L
        private const val MAX_STACK_CHARS = 1_500

        private val TOKEN_REGEX = Regex(
            pattern = """(Bearer\s+|token["'=:\s]+)[A-Za-z0-9._\-+/=]+""",
            option = RegexOption.IGNORE_CASE,
        )

        fun formatSanitizedSummary(throwable: Throwable): String {
            val raw = throwable.stackTraceToString()
            val sanitized = TOKEN_REGEX.replace(raw) { match ->
                "${match.groupValues[1]}[redacted]"
            }
            return if (sanitized.length > MAX_STACK_CHARS) {
                sanitized.take(MAX_STACK_CHARS) + "\n…"
            } else {
                sanitized
            }
        }

        fun install(context: Context) {
            val appContext = context.applicationContext
            val existing = Thread.getDefaultUncaughtExceptionHandler()
            if (existing is RafiqCrashHandler) return
            Thread.setDefaultUncaughtExceptionHandler(RafiqCrashHandler(appContext, existing))
        }
    }
}
