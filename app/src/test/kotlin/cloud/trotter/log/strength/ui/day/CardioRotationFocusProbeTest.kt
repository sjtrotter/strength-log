package cloud.trotter.log.strength.ui.day

import android.view.View
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.isFocused
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.test.platform.app.InstrumentationRegistry
import cloud.trotter.log.strength.ui.theme.AppTheme
import org.junit.Assert.assertFalse
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** Probe: does the running cardio distance field take focus when Android hands the window focus back after a rotation? */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w891dp-h411dp-land")
class CardioRotationFocusProbeTest {
    @get:Rule val rule = createComposeRule()

    private fun focusedTags(): List<String> = rule.onAllNodes(isFocused(), useUnmergedTree = true).fetchSemanticsNodes()
        .map { it.config.getOrNull(SemanticsProperties.TestTag) ?: it.config.getOrNull(SemanticsProperties.EditableText)?.let { t -> "edit:$t" } ?: "node#${it.id}" }

    private fun probe(touchMode: Boolean) {
        if (touchMode) InstrumentationRegistry.getInstrumentation().setInTouchMode(true)
        lateinit var view: View
        rule.setContent { view = LocalView.current; AppTheme { WorkoutSetHost(workoutSetCardioRunningFixture()) } }
        rule.waitForIdle()
        val before = focusedTags()
        rule.runOnUiThread { view.requestFocus() }
        rule.waitForIdle()
        val after = focusedTags()
        println("[PROBE-rot] touchMode=$touchMode isInTouchMode=${view.isInTouchMode} before=$before after=$after")
        assertFalse("distance field took focus with no touch: $after", "workout-cardio-distance" in after)
    }

    @Test fun windowFocusReturnInTouchMode() = probe(touchMode = true)
    @Test fun windowFocusReturnDefaultMode() = probe(touchMode = false)
}
