package app.rafiq.data.ai

import android.content.Context
import android.util.Base64
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import app.rafiq.data.local.KeystoreSessionStore
import app.rafiq.data.local.RafiqJson
import app.rafiq.domain.ai.AiProviderConfig
import app.rafiq.domain.ai.AiProviderStore
import app.rafiq.domain.ai.ChatMode
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.withContext
import javax.crypto.Cipher
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

private val Context.aiProviderDataStore: DataStore<Preferences> by preferencesDataStore(
    name = "rafiq_ai_provider",
)

class KeystoreAiProviderStore(
    context: Context,
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
    private val dataStore: DataStore<Preferences> = context.applicationContext.aiProviderDataStore,
    private val keyProvider: () -> SecretKey = {
        KeystoreSessionStore.getOrCreateAndroidKeystoreKey(KEY_ALIAS)
    },
) : AiProviderStore {

    override val configFlow: Flow<AiProviderConfig?> = dataStore.data
        .map { prefs -> decrypt(prefs) }
        .flowOn(ioDispatcher)

    override suspend fun load(): AiProviderConfig? = withContext(ioDispatcher) {
        decrypt(dataStore.data.first())
    }

    override suspend fun save(config: AiProviderConfig) {
        withContext(ioDispatcher) {
            val jsonBytes = RafiqJson.encodeToString(config).encodeToByteArray()
            val cipher = Cipher.getInstance(TRANSFORMATION)
            cipher.init(Cipher.ENCRYPT_MODE, keyProvider())
            val encrypted = cipher.doFinal(jsonBytes)
            dataStore.edit { prefs ->
                prefs[KEY_CIPHERTEXT] = Base64.encodeToString(encrypted, Base64.NO_WRAP)
                prefs[KEY_IV] = Base64.encodeToString(cipher.iv, Base64.NO_WRAP)
            }
        }
    }

    override suspend fun setDefaultChatMode(mode: ChatMode) {
        withContext(ioDispatcher) {
            val existing = decrypt(dataStore.data.first()) ?: return@withContext
            save(existing.copy(defaultChatMode = mode))
        }
    }

    override suspend fun clear() {
        withContext(ioDispatcher) {
            dataStore.edit { prefs ->
                prefs.remove(KEY_CIPHERTEXT)
                prefs.remove(KEY_IV)
            }
        }
    }

    private fun decrypt(prefs: Preferences): AiProviderConfig? {
        val encoded = prefs[KEY_CIPHERTEXT] ?: return null
        val ivEncoded = prefs[KEY_IV] ?: return null
        return runCatching {
            val cipher = Cipher.getInstance(TRANSFORMATION)
            val iv = Base64.decode(ivEncoded, Base64.NO_WRAP)
            cipher.init(Cipher.DECRYPT_MODE, keyProvider(), GCMParameterSpec(GCM_TAG_BITS, iv))
            val plaintext = cipher.doFinal(Base64.decode(encoded, Base64.NO_WRAP))
            decodeSaved(plaintext.decodeToString())
        }.getOrNull()
    }

    companion object {
        const val KEY_ALIAS = "rafiq_ai_provider"

        internal fun decodeSaved(json: String): AiProviderConfig {
            val config = RafiqJson.decodeFromString<AiProviderConfig>(json)
            return if (config.model.isBlank()) {
                config.copy(model = AiProviderConfig.MODEL_LEFT_OUT_BY_0_9_0)
            } else {
                config
            }
        }

        private const val TRANSFORMATION = "AES/GCM/NoPadding"
        private const val GCM_TAG_BITS = 128
        val KEY_CIPHERTEXT = stringPreferencesKey("ai_provider_ciphertext")
        val KEY_IV = stringPreferencesKey("ai_provider_iv")
    }
}
