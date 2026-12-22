package app.rafiq

import android.Manifest
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import androidx.test.core.app.ApplicationProvider
import androidx.work.WorkInfo
import androidx.work.WorkManager
import androidx.work.WorkQuery
import androidx.work.testing.WorkManagerTestInitHelper
import app.rafiq.debug.DebugPushReceiver
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class DebugPushReceiverTest {
    private lateinit var context: Context
    private val log get() = (context as RafiqApplication).container.rafiqLog

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        WorkManagerTestInitHelper.initializeTestWorkManager(context)
        log.clear()
    }

    private fun send(payload: String?) = DebugPushReceiver().onReceive(
        context,
        Intent(DebugPushReceiver.ACTION_SIMULATE_PUSH).putExtra(DebugPushReceiver.EXTRA_PAYLOAD, payload),
    )

    private fun workCount() = WorkManager.getInstance(context)
        .getWorkInfos(WorkQuery.fromStates(WorkInfo.State.entries)).get().size

    @Test
    fun `a simulated push goes through the real push handler`() {
        send("""{"v":1,"seq":12,"kind":"approval.requested"}""")

        assertTrue(log.lastLines().any { it.contains("Push received: seq=12 kind=approval.requested") })
        assertTrue(log.lastLines().any { it.contains("debug_push_simulated seq=12") })
        assertEquals(1, workCount())
    }

    @Test
    fun `a malformed or missing payload is ignored`() {
        send("not json")
        send(null)

        assertEquals(2, log.lastLines().count { it.contains("Ignoring malformed push payload") })
        assertFalse(log.lastLines().any { it.contains("debug_push_simulated") })
        assertEquals(0, workCount())
    }

    @Test
    fun `only adb may send simulated pushes`() {
        val info = context.packageManager.getReceiverInfo(ComponentName(context, DebugPushReceiver::class.java), 0)
        assertEquals(Manifest.permission.DUMP, info.permission)
    }
}
