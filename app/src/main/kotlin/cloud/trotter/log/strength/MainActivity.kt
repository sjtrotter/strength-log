package cloud.trotter.log.strength

import android.content.Intent
import android.os.SystemClock
import cloud.trotter.log.strength.diag.DiagLog
import cloud.trotter.log.strength.diag.LocalDiagLog
import cloud.trotter.log.strength.diag.startActivity
import android.os.Bundle
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.core.splashscreen.SplashScreen.Companion.installSplashScreen
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.compose.runtime.getValue
import androidx.compose.runtime.CompositionLocalProvider
import dagger.hilt.android.AndroidEntryPoint
import cloud.trotter.log.strength.data.TrackerRepository
import cloud.trotter.log.strength.data.prefs.SettingsStore
import cloud.trotter.log.strength.ui.AppNavHost
import cloud.trotter.log.strength.ui.theme.AppTheme
import cloud.trotter.log.strength.ui.components.LocalDistanceUnit
import cloud.trotter.log.strength.rest.PhoneRestController
import cloud.trotter.log.strength.rest.PhoneRestRuntime
import cloud.trotter.log.strength.domain.units.DistanceUnit
import javax.inject.Inject
import kotlinx.coroutines.launch

/**
 * Single-activity Compose host. The nav graph lives in [AppNavHost].
 * The system-qualified splash draws the first frame; DataStore's explicit theme
 * preference intentionally overrides that system choice only after composition.
 */
@AndroidEntryPoint
class MainActivity : ComponentActivity() {

    @Inject var diagLog: DiagLog = DiagLog.None
    private var lastTouch: Long? = null
    private var touchCount = 0
    private var lastWindowKeepOn: Boolean? = null

    @Inject
    lateinit var settings: SettingsStore

    @Inject lateinit var tracker: TrackerRepository

    @Inject lateinit var phoneRestRuntime: PhoneRestRuntime
    @Inject lateinit var phoneRest: PhoneRestController

    override fun onCreate(savedInstanceState: Bundle?) {
        installSplashScreen()
        super.onCreate(savedInstanceState)
        diagLog.log("lifecycle", "event" to "create", "restored" to (savedInstanceState != null))
        enableEdgeToEdge()
        setContent {
            val themePreference by settings.themePreferenceFlow.collectAsStateWithLifecycle(
                initialValue = cloud.trotter.log.strength.domain.theme.ThemePreference.SYSTEM,
            )
            val distanceUnit by settings.distanceUnitFlow.collectAsStateWithLifecycle(initialValue = DistanceUnit.MI)
            AppTheme(preference = themePreference) {
                CompositionLocalProvider(LocalDistanceUnit provides distanceUnit, LocalDiagLog provides diagLog) { AppNavHost() }
            }
        }

        // The window holds the workout leg: a per-screen effect drops the wake
        // on navigation (#138). DayScreen's view holds the timer leg; Android ORs the two.
        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) {
                keepScreenOnWindowFlow(settings.keepScreenOnFlow, tracker.openRunFlow).collect { on ->
                    if (lastWindowKeepOn != on) {
                        lastWindowKeepOn = on
                        diagLog.log("keep_screen_on", "window" to on)
                    }
                    if (on) {
                        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
                    } else {
                        window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
                    }
                }
            }
        }
    }

    override fun onStop() {
        diagLog.log("lifecycle", "event" to "stop", "changing_config" to isChangingConfigurations)
        super.onStop()
        if (!isChangingConfigurations) {
            lifecycleScope.launch {
                phoneRest.locked { phoneRestRuntime.setForeground(false, current()) }
            }
        }
    }

    override fun onStart() {
        super.onStart()
        diagLog.log("lifecycle", "event" to "start")
        lifecycleScope.launch {
            phoneRest.locked {
                val rest = current()
                phoneRestRuntime.setForeground(true, rest)
                rest?.let(phoneRestRuntime::arm)
            }
        }
    }

    override fun onResume() {
        super.onResume()
        diagLog.log("lifecycle", "event" to "resume")
    }

    override fun onPause() {
        diagLog.log("lifecycle", "event" to "pause")
        super.onPause()
    }

    override fun onDestroy() {
        diagLog.log("lifecycle", "event" to "destroy", "changing_config" to isChangingConfigurations)
        super.onDestroy()
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        diagLog.log("window_focus", "has" to hasFocus)
    }

    @androidx.annotation.RequiresApi(29)
    override fun onTopResumedActivityChanged(isTopResumedActivity: Boolean) {
        super.onTopResumedActivityChanged(isTopResumedActivity)
        diagLog.log("top_resumed", "is" to isTopResumedActivity)
    }

    override fun onUserLeaveHint() {
        diagLog.log("user_leave")
        super.onUserLeaveHint()
    }

    override fun onNewIntent(intent: Intent) {
        diagLog.log("new_intent", "action" to intent.action)
        super.onNewIntent(intent)
    }

    override fun onUserInteraction() {
        super.onUserInteraction()
        touchCount++
        val now = SystemClock.elapsedRealtime()
        if (lastTouch?.let { now - it >= 1000 } != false) {
            diagLog.log("touch", "n" to touchCount)
            touchCount = 0
            lastTouch = now
        }
    }

    @Suppress("DEPRECATION", "OVERRIDE_DEPRECATION")
    override fun startActivityForResult(intent: Intent, requestCode: Int, options: Bundle?) {
        diagLog.startActivity(intent, requestCode)
        try {
            super.startActivityForResult(intent, requestCode, options)
        } catch (error: Throwable) {
            diagLog.log("start_activity_failed", "class" to error.javaClass.name)
            throw error
        }
    }
}
