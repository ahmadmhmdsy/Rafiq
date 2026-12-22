package app.rafiq

import android.content.Intent
import android.os.Bundle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.appcompat.app.AppCompatActivity
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import app.rafiq.data.push.RafiqNotifier
import app.rafiq.ui.RafiqApp

class MainActivity : AppCompatActivity() {
    private var openDestination by mutableStateOf<String?>(null)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        openDestination = intent?.getStringExtra(RafiqNotifier.EXTRA_OPEN_DESTINATION)
        val appContainer = (application as RafiqApplication).container
        setContent {
            RafiqApp(
                container = appContainer,
                openDestination = openDestination,
                onOpenDestinationHandled = { openDestination = null },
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
        intent.getStringExtra(RafiqNotifier.EXTRA_OPEN_DESTINATION)?.let { destination ->
            openDestination = destination
        }
    }
}
