package cloud.trotter.log.strength.diag

import android.app.Activity
import android.app.Application
import android.os.Build
import android.os.Bundle
import cloud.trotter.log.strength.data.prefs.SettingsStore
import cloud.trotter.log.strength.domain.diag.DiagLog
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch

@Singleton
class DiagHooks @Inject constructor(
    private val diag: FileDiagLog,
    private val database: DiagDatabase,
    private val settings: SettingsStore,
) {
    private var started = false

    fun start(application: Application, scope: CoroutineScope) {
        if (started) return
        started = true
        application.registerActivityLifecycleCallbacks(DiagLifecycleCallbacks(diag))
        scope.launch(Dispatchers.IO) {
            runCatching { database.observeWrites(diag) }.onFailure { diag.error("diag.database", it) }
        }
        scope.launch(Dispatchers.IO) {
            runCatching { settings.loggedChanges().collect { logSettingsChanges(diag, it) } }
                .onFailure { diag.error("diag.settings", it) }
        }
        if (Build.VERSION.SDK_INT >= 30) scope.launch(Dispatchers.IO) { diag.recordLastExits(application) }
    }
}

internal fun logSettingsChanges(diag: DiagLog, changes: List<Pair<String, Any>>) {
    if (changes.size > 10) diag.log("settings_replaced", "n" to changes.size)
    else changes.forEach { (key, value) -> diag.log("setting", "key" to key, "value" to value) }
}

internal class DiagLifecycleCallbacks(private val diag: DiagLog) : Application.ActivityLifecycleCallbacks {
    private fun log(activity: Activity, event: String, vararg fields: Pair<String, Any?>) {
        diag.log("lifecycle", "activity" to activity.javaClass.simpleName, "event" to event, *fields)
    }

    override fun onActivityCreated(activity: Activity, savedInstanceState: Bundle?) =
        log(activity, "created", "restored" to (savedInstanceState != null))
    override fun onActivityStarted(activity: Activity) = log(activity, "started")
    override fun onActivityResumed(activity: Activity) = log(activity, "resumed")
    override fun onActivityPaused(activity: Activity) = log(activity, "paused")
    override fun onActivityStopped(activity: Activity) = log(activity, "stopped")
    override fun onActivityDestroyed(activity: Activity) =
        log(activity, "destroyed", "changing_config" to activity.isChangingConfigurations)
    override fun onActivitySaveInstanceState(activity: Activity, outState: Bundle) = Unit
}
