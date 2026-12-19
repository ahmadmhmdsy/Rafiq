package app.rafiq.data.local

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import app.rafiq.core.contracts.Session
import app.rafiq.core.contracts.SessionStore
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

private val Context.sessionDataStore: DataStore<Preferences> by preferencesDataStore(
    name = "rafiq_session",
)

class KeystoreSessionStore(
    context: Context,
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
    private val dataStore: DataStore<Preferences> = context.applicationContext.sessionDataStore,
    private val keyProvider: () -> SecretKey = { getOrCreateAndroidKeystoreKey(KEY_ALIAS) },
) : SessionStore {

    @Serializable
    private data class StoredSession(
        val baseUrl: String,
        val serverId: String,
        val serverName: String,
        val deviceId: String,
        val token: String,
    )

    override suspend fun load(): Session? = withContext(ioDispatcher) {
        val prefs = dataStore.data.first()
        val encoded = prefs[KEY_CIPHERTEXT] ?: return@withContext null
        val ivEncoded = prefs[KEY_IV] ?: return@withContext null
        runCatching {
            val cipher = Cipher.getInstance(TRANSFORMATION)
            val iv = Base64.decode(ivEncoded, Base64.NO_WRAP)
            cipher.init(Cipher.DECRYPT_MODE, keyProvider(), GCMParameterSpec(GCM_TAG_BITS, iv))
            val plaintext = cipher.doFinal(Base64.decode(encoded, Base64.NO_WRAP))
            val stored = RafiqJson.decodeFromString<StoredSession>(plaintext.decodeToString())
            Session(
                baseUrl = stored.baseUrl,
                serverId = stored.serverId,
                serverName = stored.serverName,
                deviceId = stored.deviceId,
                token = stored.token,
            )
        }.getOrNull()
    }

    override suspend fun save(session: Session) {
        withContext(ioDispatcher) {
            val stored = StoredSession(
                baseUrl = session.baseUrl,
                serverId = session.serverId,
                serverName = session.serverName,
                deviceId = session.deviceId,
                token = session.token,
            )
            val jsonBytes = RafiqJson.encodeToString(stored).encodeToByteArray()
            val cipher = Cipher.getInstance(TRANSFORMATION)
            cipher.init(Cipher.ENCRYPT_MODE, keyProvider())
            val encrypted = cipher.doFinal(jsonBytes)
            dataStore.edit { prefs ->
                prefs[KEY_CIPHERTEXT] = Base64.encodeToString(encrypted, Base64.NO_WRAP)
                prefs[KEY_IV] = Base64.encodeToString(cipher.iv, Base64.NO_WRAP)
            }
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

    companion object {
        const val ANDROID_KEYSTORE = "AndroidKeyStore"
        const val KEY_ALIAS = "rafiq_session"
        const val TRANSFORMATION = "AES/GCM/NoPadding"
        const val GCM_TAG_BITS = 128
        val KEY_CIPHERTEXT = stringPreferencesKey("session_ciphertext")
        val KEY_IV = stringPreferencesKey("session_iv")

        fun getOrCreateAndroidKeystoreKey(alias: String = KEY_ALIAS): SecretKey {
            val keyStore = KeyStore.getInstance(ANDROID_KEYSTORE).apply { load(null) }
            val existing = keyStore.getKey(alias, null) as? SecretKey
            if (existing != null) return existing

            val generator = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, ANDROID_KEYSTORE)
            val spec = KeyGenParameterSpec.Builder(
                alias,
                KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT,
            )
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .setKeySize(256)
                .build()
            generator.init(spec)
            return generator.generateKey()
        }
    }
}
