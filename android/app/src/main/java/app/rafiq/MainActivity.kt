package app.rafiq

import android.content.Intent
import android.os.Bundle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.appcompat.app.AppCompatActivity
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import app.rafiq.data.push.AlertTarget
import app.rafiq.ui.RafiqApp

class MainActivity : AppCompatActivity() {
    private var openTarget by mutableStateOf<AlertTarget?>(null)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        // A rebuilt screen (turned phone, new language) still holds the tap that was handled before.
        if (savedInstanceState == null) openTarget = AlertTarget.from(intent)
        val appContainer = (application as RafiqApplication).container
        setContent {
            RafiqApp(
                container = appContainer,
                openTarget = openTarget,
                onOpenTargetHandled = { openTarget = null },
            )
        }
    }

    override fun onStart() {
        super.onStart()
        // Re-apply localized channel names after a live language switch; Application.onCreate only
        // sees the process-start locale. Idempotent: IDs and importance are unchanged.
        (application as RafiqApplication).container.rafiqNotifier.ensureChannels(this)
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        AlertTarget.from(intent)?.let { openTarget = it }
    }
}
