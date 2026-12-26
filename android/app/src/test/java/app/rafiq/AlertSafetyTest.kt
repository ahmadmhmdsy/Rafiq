package app.rafiq

import android.Manifest
import android.app.Application
import android.app.KeyguardManager
import android.app.Notification
import android.app.NotificationManager
import androidx.fragment.app.FragmentActivity
import androidx.test.core.app.ApplicationProvider
import androidx.work.ListenableWorker
import app.rafiq.core.contracts.ApiException
import app.rafiq.core.contracts.EventKinds
import app.rafiq.core.contracts.PushPayload
import app.rafiq.data.RafiqLog
import app.rafiq.data.fake.FakeAgentApi
import app.rafiq.data.fake.FakeBackendState
import app.rafiq.data.push.PushCatchUp
import app.rafiq.data.push.PushCatchUpResult
import app.rafiq.data.push.PushFetchWorker
import app.rafiq.data.push.RafiqNotifier
import app.rafiq.domain.AppSettings
import app.rafiq.ui.components.BiometricDeviceLockAuthenticator
import app.rafiq.ui.components.DeviceAuthResult
import app.rafiq.ui.components.deviceHasScreenLock
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeoutOrNull
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.io.IOException

/** Missed-push alerts, lock-screen privacy and the approve-time device lock check. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class AlertSafetyTest {

    private lateinit var context: Application
    private lateinit var manager: NotificationManager
    private lateinit var notifier: RafiqNotifier
    private val log = RafiqLog()
    private val payload = PushPayload(
        seq = 9,
        kind = EventKinds.APPROVAL_REQUESTED,
        approvalId = "appr_9",
    )

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        shadowOf(context).grantPermissions(Manifest.permission.POST_NOTIFICATIONS)
        manager = context.getSystemService(NotificationManager::class.java)
        manager.cancelAll()
        notifier = RafiqNotifier(context, log)
        notifier.ensureChannels()
    }

    @After
    fun tearDown() = manager.cancelAll()

    private fun missedAlert(): Notification? =
        shadowOf(manager).getNotification(RafiqNotifier.MISSED_ALERT_ID)

    private suspend fun fetch(attempt: Int, error: Throwable?): ListenableWorker.Result =
        PushFetchWorker.run(
            payload = payload,
            attempt = attempt,
            log = log,
            catchUp = { if (error != null) throw error else PushCatchUpResult() },
            onMissed = { notifier.postMissedAlert(it.kind) },
        )

    @Test
    fun `failed catch-up retries silently and alerts only when it gives up`() = runBlocking {
        for (attempt in 0 until PushFetchWorker.MAX_ATTEMPTS) {
            assertEquals(ListenableWorker.Result.retry(), fetch(attempt, IOException("down")))
            assertNull(missedAlert())
        }
        assertEquals(
            ListenableWorker.Result.success(),
            fetch(PushFetchWorker.MAX_ATTEMPTS, IOException("down")),
        )
        val alert = missedAlert()
        assertNotNull(alert)
        assertEquals("RafiqSham needs you", alert!!.extras.getString(Notification.EXTRA_TITLE))
        assertEquals(RafiqNotifier.CHANNEL_APPROVALS, alert.channelId)
        assertNotNull(alert.contentIntent)
    }

    @Test
    fun `server errors and unexpected failures also alert`() = runBlocking {
        fetch(PushFetchWorker.MAX_ATTEMPTS, ApiException("internal", "boom", 503))
        assertNotNull(missedAlert())

        manager.cancelAll()
        assertEquals(
            ListenableWorker.Result.success(),
            fetch(attempt = 0, error = IllegalStateException("bug")),
        )
        assertNotNull(missedAlert())
    }

    @Test
    fun `success and a revoked session do not alert`() = runBlocking {
        fetch(attempt = PushFetchWorker.MAX_ATTEMPTS, error = null)
        fetch(PushFetchWorker.MAX_ATTEMPTS, ApiException("unauthorized", "revoked", 401))
        assertNull(missedAlert())
    }

    @Test
    fun `reaching the server clears the missed alert`() = runBlocking {
        notifier.postMissedAlert(EventKinds.TASK_UPDATED)
        assertEquals(RafiqNotifier.CHANNEL_TASKS, missedAlert()!!.channelId)

        val api = FakeAgentApi(FakeBackendState(), Dispatchers.Unconfined, RafiqLog())
        PushCatchUp(api, notifier, log).handle(payload.copy(seq = Long.MAX_VALUE))

        assertNull(missedAlert())
    }

    @Test
    fun `alerts are private and their lock screen version shows no details`() {
        val secret = "Run rm in secret-project"
        notifier.postApprovalGone(notificationId = 5, title = secret)
        val posted = shadowOf(manager).getNotification(5)

        assertEquals(Notification.VISIBILITY_PRIVATE, posted.visibility)
        assertEquals(secret, posted.extras.getString(Notification.EXTRA_TITLE))
        val public = posted.publicVersion
        assertNotNull(public)
        assertEquals("RafiqSham", public.extras.getString(Notification.EXTRA_TITLE))
        assertFalse(public.extras.getString(Notification.EXTRA_TEXT)!!.contains("secret"))
        assertTrue(public.actions.isNullOrEmpty())
    }

    @Test
    fun `confirm before approve is on by default`() {
        assertTrue(AppSettings().confirmBeforeApprove)
    }

    @Test
    fun `phone without a screen lock can approve but a secured phone fails closed`() = runBlocking {
        val activity = Robolectric.buildActivity(FragmentActivity::class.java).setup().get()
        assertEquals(
            DeviceAuthResult.Authenticated,
            BiometricDeviceLockAuthenticator { false }.authenticate(activity, "t", "s"),
        )
        // Secured: nobody answers the unlock prompt here, so it must never count as approved.
        val unanswered = withTimeoutOrNull(300) {
            BiometricDeviceLockAuthenticator { true }.authenticate(activity, "t", "s")
        }
        assertNotEquals(DeviceAuthResult.Authenticated, unanswered)
        assertTrue(
            BiometricDeviceLockAuthenticator { false }
                .authenticate(null, "t", "s") is DeviceAuthResult.Error,
        )
    }

    @Test
    fun `screen lock lookup follows the keyguard`() {
        val keyguard = shadowOf(context.getSystemService(KeyguardManager::class.java))
        keyguard.setIsDeviceSecure(true)
        assertTrue(deviceHasScreenLock(context))
        keyguard.setIsDeviceSecure(false)
        assertFalse(deviceHasScreenLock(context))
    }
}
