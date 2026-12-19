package app.rafiq

import android.content.Context
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.test.core.app.ApplicationProvider
import app.rafiq.core.contracts.Session
import app.rafiq.data.local.KeystoreSessionStore
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class KeystoreSessionStoreTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    private fun generateTestAesKey(): SecretKey {
        val generator = KeyGenerator.getInstance("AES")
        generator.init(256)
        return generator.generateKey()
    }

    @Test
    fun `uses rafiq_session keystore alias and encrypts token at rest`() = runTest {
        assertEquals("rafiq_session", KeystoreSessionStore.KEY_ALIAS)

        val context = ApplicationProvider.getApplicationContext<Context>()
        val storeFile = File(tempFolder.root, "rafiq_session.preferences_pb")
        val dataStore = PreferenceDataStoreFactory.create(
            produceFile = { storeFile },
        )
        val key = generateTestAesKey()
        val store = KeystoreSessionStore(
            context = context,
            ioDispatcher = Dispatchers.Unconfined,
            dataStore = dataStore,
            keyProvider = { key },
        )

        assertNull(store.load())

        val secretToken = "tok_very_secret_abc123"
        val session = Session(
            baseUrl = "https://rafiq.home.arpa",
            serverId = "srv_fake",
            serverName = "home-workstation",
            deviceId = "dev_pixel9",
            token = secretToken,
        )
        store.save(session)

        val rawPersistedText = storeFile.readBytes().toString(Charsets.ISO_8859_1)
        assertFalse(rawPersistedText.contains(secretToken))
        assertFalse(rawPersistedText.contains("rafiq.home.arpa"))

        assertEquals(session, store.load())

        store.clear()
        assertNull(store.load())
    }
}
