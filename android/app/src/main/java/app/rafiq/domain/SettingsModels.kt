package app.rafiq.domain

import app.rafiq.core.contracts.PushMode
import kotlinx.coroutines.flow.Flow

enum class ThemePreset(val key: String) {
    NIGHT_DESK("night"),
    DAY_DESK("day"),
    SYSTEM_DYNAMIC("dynamic"),
    ;

    companion object {
        fun fromKey(raw: String?): ThemePreset =
            when (raw?.lowercase()) {
                "night", "night_desk" -> NIGHT_DESK
                "day", "day_desk" -> DAY_DESK
                "dynamic", "system_dynamic" -> SYSTEM_DYNAMIC
                else -> NIGHT_DESK
            }
    }
}

enum class AppLanguage(val key: String, val tag: String?) {
    SYSTEM("system", null),
    ENGLISH("en", "en"),
    ARABIC("ar", "ar"),
    ;

    companion object {
        fun fromKey(raw: String?): AppLanguage =
            when (raw?.lowercase()) {
                "en", "english" -> ENGLISH
                "ar", "arabic" -> ARABIC
                "system", null -> SYSTEM
                else -> SYSTEM
            }

        fun fromTag(tag: String?): AppLanguage =
            when {
                tag.isNullOrBlank() -> SYSTEM
                tag.startsWith("ar", ignoreCase = true) -> ARABIC
                tag.startsWith("en", ignoreCase = true) -> ENGLISH
                else -> SYSTEM
            }
    }
}

data class AppSettings(
    val lastSeq: Long = 0L,
    val themePreset: ThemePreset = ThemePreset.NIGHT_DESK,
    val language: AppLanguage = AppLanguage.SYSTEM,
    val pushMode: PushMode = PushMode.NONE,
    val useFakeServer: Boolean = true,
    val confirmBeforeApprove: Boolean = true,
    val reducedMotion: Boolean = false,
    val keepConnectedInBackground: Boolean = false,
    val batteryHintShown: Boolean = false,
)

interface SettingsRepository {
    val settings: Flow<AppSettings>
    suspend fun getLastSeq(): Long
    suspend fun setLastSeq(seq: Long)
    suspend fun setThemePreset(preset: ThemePreset)
    suspend fun syncLanguageFromSystem(language: AppLanguage)
    suspend fun setPushMode(mode: PushMode)

    /** False until a notification mode was ever saved, so a default may still be applied. */
    suspend fun hasPushModeChoice(): Boolean = true
    suspend fun setUseFakeServer(enabled: Boolean)
    suspend fun setConfirmBeforeApprove(confirm: Boolean)
    suspend fun setReducedMotion(enabled: Boolean) {}
    suspend fun setKeepConnectedInBackground(enabled: Boolean) {}
    suspend fun setBatteryHintShown(shown: Boolean) {}
}
