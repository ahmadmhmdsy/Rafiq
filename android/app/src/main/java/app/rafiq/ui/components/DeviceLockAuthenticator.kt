package app.rafiq.ui.components

import android.app.KeyguardManager
import android.content.Context
import android.content.ContextWrapper
import android.os.Build
import androidx.biometric.BiometricManager
import androidx.biometric.BiometricPrompt
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.core.content.ContextCompat
import androidx.fragment.app.FragmentActivity
import app.rafiq.R
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlin.coroutines.resume

sealed interface DeviceAuthResult {
    data object Authenticated : DeviceAuthResult
    data object Cancelled : DeviceAuthResult
    data class Error(val error: UiError) : DeviceAuthResult
}

interface DeviceLockAuthenticator {
    suspend fun authenticate(
        activity: FragmentActivity?,
        title: String,
        subtitle: String,
    ): DeviceAuthResult
}

/**
 * [isDeviceSecure] is false only when the phone has no PIN, pattern or password at all. There is
 * then nothing to verify, so the check passes; on a secured phone every failure stays an error.
 */
class BiometricDeviceLockAuthenticator(
    private val isDeviceSecure: (Context) -> Boolean = ::deviceHasScreenLock,
) : DeviceLockAuthenticator {
    override suspend fun authenticate(
        activity: FragmentActivity?,
        title: String,
        subtitle: String,
    ): DeviceAuthResult {
        if (activity == null) {
            return DeviceAuthResult.Error(UiError(R.string.error_device_lock))
        }

        if (!isDeviceSecure(activity)) return DeviceAuthResult.Authenticated

        val authenticators = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            BiometricManager.Authenticators.BIOMETRIC_STRONG or
                BiometricManager.Authenticators.DEVICE_CREDENTIAL
        } else {
            BiometricManager.Authenticators.BIOMETRIC_WEAK or
                BiometricManager.Authenticators.DEVICE_CREDENTIAL
        }

        val biometricManager = BiometricManager.from(activity)
        val canAuthenticate = biometricManager.canAuthenticate(authenticators)
        if (canAuthenticate != BiometricManager.BIOMETRIC_SUCCESS) {
            return DeviceAuthResult.Error(UiError(R.string.approval_auth_unavailable))
        }

        return suspendCancellableCoroutine { continuation ->
            val executor = ContextCompat.getMainExecutor(activity)
            val prompt = BiometricPrompt(
                activity,
                executor,
                object : BiometricPrompt.AuthenticationCallback() {
                    override fun onAuthenticationSucceeded(
                        result: BiometricPrompt.AuthenticationResult,
                    ) {
                        if (continuation.isActive) {
                            continuation.resume(DeviceAuthResult.Authenticated)
                        }
                    }

                    override fun onAuthenticationError(errorCode: Int, errString: CharSequence) {
                        if (!continuation.isActive) return
                        when (errorCode) {
                            BiometricPrompt.ERROR_USER_CANCELED,
                            BiometricPrompt.ERROR_NEGATIVE_BUTTON,
                            BiometricPrompt.ERROR_CANCELED,
                            -> continuation.resume(DeviceAuthResult.Cancelled)

                            BiometricPrompt.ERROR_NO_DEVICE_CREDENTIAL,
                            BiometricPrompt.ERROR_NO_BIOMETRICS,
                            BiometricPrompt.ERROR_HW_NOT_PRESENT,
                            BiometricPrompt.ERROR_HW_UNAVAILABLE,
                            -> continuation.resume(
                                DeviceAuthResult.Error(UiError(R.string.approval_auth_unavailable)),
                            )

                            else -> continuation.resume(
                                DeviceAuthResult.Error(
                                    if (errString.isBlank()) {
                                        UiError(R.string.approval_auth_unavailable)
                                    } else {
                                        // Android's own words, already in the phone's language.
                                        UiError(messageRes = null, detail = errString.toString())
                                    },
                                ),
                            )
                        }
                    }
                },
            )

            val promptInfo = BiometricPrompt.PromptInfo.Builder()
                .setTitle(title)
                .setSubtitle(subtitle)
                .setAllowedAuthenticators(authenticators)
                .build()

            continuation.invokeOnCancellation {
                runCatching { prompt.cancelAuthentication() }
            }

            prompt.authenticate(promptInfo)
        }
    }
}

/** Assumes a lock exists when the system cannot say, so an error never skips the check. */
internal fun deviceHasScreenLock(context: Context): Boolean = try {
    context.getSystemService(KeyguardManager::class.java)?.isDeviceSecure ?: true
} catch (_: RuntimeException) {
    true
}

tailrec fun Context.findFragmentActivity(): FragmentActivity? = when (this) {
    is FragmentActivity -> this
    is ContextWrapper -> baseContext.findFragmentActivity()
    else -> null
}

val LocalDeviceLockAuthenticator = staticCompositionLocalOf<DeviceLockAuthenticator> {
    BiometricDeviceLockAuthenticator()
}
