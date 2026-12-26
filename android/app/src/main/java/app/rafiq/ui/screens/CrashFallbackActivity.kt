package app.rafiq.ui.screens

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.os.Bundle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.appcompat.app.AppCompatActivity
import androidx.compose.material3.SnackbarHostState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.res.stringResource
import app.rafiq.MainActivity
import app.rafiq.R
import app.rafiq.ui.theme.RafiqTheme
import kotlinx.coroutines.launch

class CrashFallbackActivity : AppCompatActivity() {

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        val details = intent?.getStringExtra(EXTRA_ERROR_DETAILS).orEmpty()

        setContent {
            RafiqTheme {
                val snackbarHostState = remember { SnackbarHostState() }
                val scope = rememberCoroutineScope()
                val copiedMsg = stringResource(R.string.error_screen_copied)

                FriendlyErrorScreen(
                    details = details,
                    snackbarHostState = snackbarHostState,
                    onRestart = {
                        val restartIntent = Intent(this, MainActivity::class.java).apply {
                            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK)
                        }
                        startActivity(restartIntent)
                        finish()
                    },
                    onCopyDetails = {
                        val clipboard = getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
                        clipboard?.setPrimaryClip(ClipData.newPlainText("RafiqSham Error", details))
                        scope.launch { snackbarHostState.showSnackbar(copiedMsg) }
                    },
                )
            }
        }
    }

    companion object {
        const val EXTRA_ERROR_DETAILS = "extra_error_details"
    }
}
