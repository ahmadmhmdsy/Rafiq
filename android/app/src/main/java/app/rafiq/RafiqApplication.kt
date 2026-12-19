package app.rafiq

import android.app.Activity
import android.app.Application
import android.os.Bundle
import android.os.StrictMode
import androidx.lifecycle.ProcessLifecycleOwner
import app.rafiq.core.RafiqCrashHandler
import app.rafiq.di.AppContainer
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import java.lang.ref.WeakReference

class RafiqApplication : Application() {
    lateinit var container: AppContainer
        private set

    private var resumedActivity: WeakReference<Activity>? = null

    /** Foreground Activity, used by UnifiedPush distributor selection (needs an Activity). */
    val currentActivity: Activity?
        get() = resumedActivity?.get()

    private val appScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    override fun onCreate() {
        super.onCreate()
        if (BuildConfig.DEBUG) {
            enableStrictMode()
        }
        RafiqCrashHandler.install(this)
        container = AppContainer(this)
        container.rafiqNotifier.ensureChannels()
        ProcessLifecycleOwner.get().lifecycle.addObserver(container.streamLifecycleCoordinator)
        registerActivityLifecycleCallbacks(
            object : ActivityLifecycleCallbacks {
                override fun onActivityCreated(activity: Activity, savedInstanceState: Bundle?) = Unit
                override fun onActivityStarted(activity: Activity) = Unit

                override fun onActivityResumed(activity: Activity) {
                    resumedActivity = WeakReference(activity)
                }

                override fun onActivityPaused(activity: Activity) = Unit
                override fun onActivityStopped(activity: Activity) = Unit
                override fun onActivitySaveInstanceState(activity: Activity, outState: Bundle) = Unit

                override fun onActivityDestroyed(activity: Activity) {
                    if (resumedActivity?.get() === activity) {
                        resumedActivity = null
                    }
                }
            },
        )
        // Restore the saved notification mode for a paired device (also re-registers a stored
        // UnifiedPush endpoint with the server after a re-pair / app data restore).
        appScope.launch {
            runCatching { container.sessionMonitor.load() }
            container.sessionMonitor.session.collect { session ->
                if (session != null) {
                    runCatching { container.unifiedPushPushController.bootstrap() }
                }
            }
        }
    }

    private fun enableStrictMode() {
        StrictMode.setThreadPolicy(
            StrictMode.ThreadPolicy.Builder()
                .detectAll()
                .penaltyLog()
                .build(),
        )
        StrictMode.setVmPolicy(
            StrictMode.VmPolicy.Builder()
                .detectLeakedClosableObjects()
                .detectLeakedSqlLiteObjects()
                .detectActivityLeaks()
                .penaltyLog()
                .build(),
        )
    }
}
