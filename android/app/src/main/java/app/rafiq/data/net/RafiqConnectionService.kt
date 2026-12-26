package app.rafiq.data.net

import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import app.rafiq.RafiqApplication
import app.rafiq.core.contracts.ConnState
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.launch

/** What the permanent notification says about the connection. */
sealed interface ConnectionStatus {
    data class Connected(val serverName: String) : ConnectionStatus
    data object Reconnecting : ConnectionStatus
    data class Retrying(val seconds: Long) : ConnectionStatus
    data object WaitingForNetwork : ConnectionStatus

    companion object {
        fun from(state: ConnState, retryDelayMs: Long?, serverName: String?): ConnectionStatus = when {
            state == ConnState.CONNECTED -> Connected(serverName?.takeIf(String::isNotBlank) ?: "RafiqSham")
            state == ConnState.DISCONNECTED && retryDelayMs != null ->
                Retrying(((retryDelayMs + 999L) / 1000L).coerceAtLeast(1L))
            state == ConnState.DISCONNECTED -> WaitingForNetwork
            else -> Reconnecting
        }
    }
}

/**
 * Keeps the app process alive with a permanent notification, so the shared EventStream keeps
 * delivering approval requests without any push service. [StayConnectedController] decides when
 * it runs.
 */
class RafiqConnectionService : Service() {

    private val container get() = (application as RafiqApplication).container
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var statusJob: Job? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_TURN_OFF) {
            container.rafiqLog.info(TAG, "Stop tapped on the connection notification")
            // Turning the setting off makes the controller stop this service.
            scope.launch {
                container.settingsRepository.setKeepConnectedInBackground(false)
                if (!container.stayConnectedController.state.value.serviceRunning) stopSelf(startId)
            }
            return START_NOT_STICKY
        }
        try {
            ServiceCompat.startForeground(
                this,
                NOTIFICATION_ID,
                container.rafiqNotifier.connectionNotification(currentStatus(), turnOffIntent(this)),
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
                    ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE
                } else {
                    0
                },
            )
        } catch (e: Exception) {
            container.stayConnectedController.onStartRefused(e)
            stopSelf()
            return START_NOT_STICKY
        }
        container.stayConnectedController.onServiceStarted()
        watchStatus()
        return START_STICKY
    }

    private fun watchStatus() {
        if (statusJob != null) return
        statusJob = scope.launch {
            combine(
                container.eventStream.state,
                container.streamRetryDelayMs,
                container.sessionMonitor.session,
            ) { state, retryDelayMs, session ->
                ConnectionStatus.from(state, retryDelayMs, session?.serverName)
            }.distinctUntilChanged().collectLatest { status ->
                getSystemService(NotificationManager::class.java)?.notify(
                    NOTIFICATION_ID,
                    container.rafiqNotifier.connectionNotification(status, turnOffIntent(this@RafiqConnectionService)),
                )
            }
        }
    }

    private fun currentStatus(): ConnectionStatus {
        val state = container.eventStream.state.value
        // Right after a start the first connection is still on its way, so do not say "offline".
        return if (state == ConnState.DISCONNECTED) {
            ConnectionStatus.Reconnecting
        } else {
            ConnectionStatus.from(state, null, container.sessionMonitor.session.value?.serverName)
        }
    }

    override fun onDestroy() {
        scope.cancel()
        container.stayConnectedController.onServiceDestroyed()
        super.onDestroy()
    }

    companion object {
        private const val TAG = "RafiqConnection"
        const val ACTION_TURN_OFF = "app.rafiq.action.TURN_OFF_STAY_CONNECTED"

        /** Negative, so it can never equal an approval or event notification id. */
        const val NOTIFICATION_ID = -2

        fun turnOffIntent(context: Context): PendingIntent = PendingIntent.getService(
            context,
            NOTIFICATION_ID,
            Intent(context, RafiqConnectionService::class.java).setAction(ACTION_TURN_OFF),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )

        fun launcher(context: Context): ConnectionServiceLauncher = object : ConnectionServiceLauncher {
            private val intent = Intent(context, RafiqConnectionService::class.java)
            override fun start() = ContextCompat.startForegroundService(context, intent)
            override fun stop() {
                context.stopService(intent)
            }
        }
    }
}
