package app.rafiq.data.local

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.longPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import app.rafiq.BuildConfig
import app.rafiq.core.contracts.PushMode
import app.rafiq.domain.AppLanguage
import app.rafiq.domain.AppSettings
import app.rafiq.domain.SettingsRepository
import app.rafiq.domain.ThemePreset
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.withContext

private val Context.settingsDataStore: DataStore<Preferences> by preferencesDataStore(
    name = "rafiq_settings",
)

class DataStoreSettingsRepository(
    context: Context,
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
    private val dataStore: DataStore<Preferences> = context.applicationContext.settingsDataStore,
) : SettingsRepository {

    object Keys {
        val LAST_SEQ = longPreferencesKey("lastSeq")
        val THEME = stringPreferencesKey("theme")
        val LANGUAGE = stringPreferencesKey("language")
        val PUSH_MODE = stringPreferencesKey("pushMode")
        val USE_FAKE_SERVER = booleanPreferencesKey("useFakeServer")
        val CONFIRM_BEFORE_APPROVE = booleanPreferencesKey("confirmBeforeApprove")
        val REDUCED_MOTION = booleanPreferencesKey("reducedMotion")
        val KEEP_CONNECTED = booleanPreferencesKey("keepConnectedInBackground")
        val BATTERY_HINT_SHOWN = booleanPreferencesKey("batteryHintShown")
    }

    override val settings: Flow<AppSettings> = dataStore.data
        .map { prefs ->
            AppSettings(
                lastSeq = prefs[Keys.LAST_SEQ] ?: 0L,
                themePreset = ThemePreset.fromKey(prefs[Keys.THEME]),
                language = AppLanguage.fromKey(prefs[Keys.LANGUAGE]),
                pushMode = pushModeFromKey(prefs[Keys.PUSH_MODE]),
                useFakeServer = if (BuildConfig.DEBUG) {
                    prefs[Keys.USE_FAKE_SERVER] ?: true
                } else {
                    false
                },
                confirmBeforeApprove = prefs[Keys.CONFIRM_BEFORE_APPROVE] ?: true,
                reducedMotion = prefs[Keys.REDUCED_MOTION] ?: false,
                keepConnectedInBackground = prefs[Keys.KEEP_CONNECTED] ?: false,
                batteryHintShown = prefs[Keys.BATTERY_HINT_SHOWN] ?: false,
            )
        }
        .flowOn(ioDispatcher)

    override suspend fun getLastSeq(): Long = withContext(ioDispatcher) {
        dataStore.data.first()[Keys.LAST_SEQ] ?: 0L
    }

    override suspend fun setLastSeq(seq: Long) {
        withContext(ioDispatcher) {
            dataStore.edit { prefs ->
                prefs[Keys.LAST_SEQ] = seq
            }
        }
    }

    override suspend fun setThemePreset(preset: ThemePreset) {
        withContext(ioDispatcher) {
            dataStore.edit { prefs ->
                prefs[Keys.THEME] = preset.key
            }
        }
    }

    override suspend fun syncLanguageFromSystem(language: AppLanguage) {
        withContext(ioDispatcher) {
            dataStore.edit { prefs ->
                prefs[Keys.LANGUAGE] = language.key
            }
        }
    }

    override suspend fun setPushMode(mode: PushMode) {
        withContext(ioDispatcher) {
            dataStore.edit { prefs ->
                prefs[Keys.PUSH_MODE] = mode.toKey()
            }
        }
    }

    override suspend fun hasPushModeChoice(): Boolean = withContext(ioDispatcher) {
        dataStore.data.first()[Keys.PUSH_MODE] != null
    }

    override suspend fun setUseFakeServer(enabled: Boolean) {
        withContext(ioDispatcher) {
            dataStore.edit { prefs ->
                prefs[Keys.USE_FAKE_SERVER] = if (BuildConfig.DEBUG) enabled else false
            }
        }
    }

    override suspend fun setConfirmBeforeApprove(confirm: Boolean) {
        withContext(ioDispatcher) {
            dataStore.edit { prefs ->
                prefs[Keys.CONFIRM_BEFORE_APPROVE] = confirm
            }
        }
    }

    override suspend fun setReducedMotion(enabled: Boolean) {
        withContext(ioDispatcher) {
            dataStore.edit { prefs ->
                prefs[Keys.REDUCED_MOTION] = enabled
            }
        }
    }

    override suspend fun setKeepConnectedInBackground(enabled: Boolean) {
        withContext(ioDispatcher) {
            dataStore.edit { prefs ->
                prefs[Keys.KEEP_CONNECTED] = enabled
            }
        }
    }

    override suspend fun setBatteryHintShown(shown: Boolean) {
        withContext(ioDispatcher) {
            dataStore.edit { prefs ->
                prefs[Keys.BATTERY_HINT_SHOWN] = shown
            }
        }
    }

    private fun PushMode.toKey(): String = when (this) {
        PushMode.NONE -> "none"
        PushMode.NTFY -> "ntfy"
        PushMode.TELEGRAM -> "telegram"
    }

    private fun pushModeFromKey(raw: String?): PushMode = when (raw?.lowercase()) {
        "ntfy" -> PushMode.NTFY
        "telegram" -> PushMode.TELEGRAM
        else -> PushMode.NONE
    }
}
