package app.rafiq.ui.components

import android.os.Build
import android.view.HapticFeedbackConstants
import android.view.View
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.platform.LocalView

interface RafiqHaptics {
    fun confirm()
    fun reject()
}

val LocalRafiqHaptics = staticCompositionLocalOf<RafiqHaptics?> { null }

@Composable
fun rememberRafiqHaptics(): RafiqHaptics {
    val override = LocalRafiqHaptics.current
    val view = LocalView.current
    return remember(override, view) {
        override ?: object : RafiqHaptics {
            override fun confirm() {
                view.performConfirmHaptic()
            }

            override fun reject() {
                view.performRejectHaptic()
            }
        }
    }
}

fun View.performConfirmHaptic() {
    val constant = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
        HapticFeedbackConstants.CONFIRM
    } else {
        HapticFeedbackConstants.VIRTUAL_KEY
    }
    performHapticFeedback(constant)
}

fun View.performRejectHaptic() {
    val constant = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
        HapticFeedbackConstants.REJECT
    } else {
        HapticFeedbackConstants.LONG_PRESS
    }
    performHapticFeedback(constant)
}
