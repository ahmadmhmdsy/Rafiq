package app.rafiq.ui.components

import android.Manifest
import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.core.app.ActivityCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import app.rafiq.data.RafiqLog
import app.rafiq.data.push.NotificationPermission

private const val TAG = "NotificationPermission"

enum class NotificationPermissionUiState {
    /** Both the permission and app notifications are enabled. */
    GRANTED,

    /** Android can still show the runtime permission dialog from the app. */
    CAN_ASK,

    /** Only the system notification settings screen can re-enable notifications. */
    NEEDS_SETTINGS,
}

internal fun notificationPermissionUiState(
    context: Context,
    activity: Activity?,
    wasAsked: Boolean,
): NotificationPermissionUiState {
    if (android.os.Build.VERSION.SDK_INT >= 33 && !NotificationPermission.isPermissionGranted(context)) {
        if (!wasAsked) return NotificationPermissionUiState.CAN_ASK
        val canExplain = activity != null &&
            ActivityCompat.shouldShowRequestPermissionRationale(activity, Manifest.permission.POST_NOTIFICATIONS)
        return if (canExplain) NotificationPermissionUiState.CAN_ASK else NotificationPermissionUiState.NEEDS_SETTINGS
    }
    if (!NotificationPermission.areNotificationsEnabled(context)) {
        return NotificationPermissionUiState.NEEDS_SETTINGS
    }
    return NotificationPermissionUiState.GRANTED
}

/**
 * Holds the notification-permission UI state and the one-shot "asked after pairing" flow. Re-reads
 * the real OS state on ON_RESUME so returning from system settings updates the caller immediately.
 */
class NotificationPermissionController internal constructor(
    private val context: Context,
    private val activity: Activity?,
    private val log: RafiqLog,
    private val launchRequest: (() -> Unit)?,
) {
    var state: NotificationPermissionUiState by mutableStateOf(computeState())
        private set

    private fun computeState(): NotificationPermissionUiState =
        notificationPermissionUiState(context, activity, NotificationPermission.wasAsked(context))

    fun refresh() {
        state = computeState()
    }

    /** User-initiated action from Settings: ask if Android still allows a dialog, else open settings. */
    fun request() {
        refresh()
        when (state) {
            NotificationPermissionUiState.GRANTED -> Unit
            NotificationPermissionUiState.CAN_ASK -> {
                NotificationPermission.markAsked(context)
                log.info(TAG, "notification_permission_requested source=settings")
                if (launchRequest != null) {
                    launchRequest.invoke()
                } else {
                    refresh()
                }
            }
            NotificationPermissionUiState.NEEDS_SETTINGS -> openSettings()
        }
    }

    /** Automatic prompt after pairing: at most once, never on cold start before pairing. */
    fun requestAfterPairing() {
        if (NotificationPermission.wasAsked(context)) {
            refresh()
            return
        }
        refresh()
        when (state) {
            NotificationPermissionUiState.CAN_ASK -> {
                NotificationPermission.markAsked(context)
                log.info(TAG, "notification_permission_requested source=after_pairing")
                if (launchRequest != null) launchRequest.invoke() else refresh()
            }
            NotificationPermissionUiState.NEEDS_SETTINGS -> {
                // Nothing left for Android to ask; the Settings card offers the settings path.
                NotificationPermission.markAsked(context)
            }
            NotificationPermissionUiState.GRANTED -> Unit
        }
    }

    fun onRequestResult(granted: Boolean) {
        log.info(TAG, "notification_permission_result granted=" + granted)
        refresh()
    }

    fun openSettings() {
        log.info(TAG, "notification_permission_open_settings")
        NotificationPermission.openSystemSettings(context)
    }
}

private tailrec fun Context.findActivity(): Activity? = when (this) {
    is Activity -> this
    is ContextWrapper -> baseContext.findActivity()
    else -> null
}

@Composable
fun rememberNotificationPermissionController(log: RafiqLog): NotificationPermissionController {
    val context = LocalContext.current
    val activity = remember(context) { context.findActivity() }
    val holder = remember { arrayOfNulls<NotificationPermissionController>(1) }
    val launcher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission(),
    ) { granted ->
        holder[0]?.onRequestResult(granted)
    }
    val controller = remember(context, activity, log) {
        NotificationPermissionController(
            context = context,
            activity = activity,
            log = log,
            launchRequest = { launcher.launch(Manifest.permission.POST_NOTIFICATIONS) },
        ).also { holder[0] = it }
    }
    val lifecycleOwner = LocalLifecycleOwner.current
    DisposableEffect(lifecycleOwner, controller) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) {
                controller.refresh()
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }
    return controller
}

/** Requests notification permission once after the first paired screen appears. */
@Composable
fun NotificationPermissionEffect(
    enabled: Boolean,
    controller: NotificationPermissionController,
    log: RafiqLog,
) {
    LaunchedEffect(enabled) {
        if (enabled) {
            controller.requestAfterPairing()
        }
    }
}
