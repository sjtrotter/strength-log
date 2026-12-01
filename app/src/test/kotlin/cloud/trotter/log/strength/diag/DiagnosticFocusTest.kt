package cloud.trotter.log.strength.diag

import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusManager
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import cloud.trotter.log.strength.ui.day.NumericSetField
import cloud.trotter.log.strength.ui.theme.AppTheme
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w411dp-h891dp")
class DiagnosticFocusTest {
    @get:Rule val rule = createComposeRule()

    @Test fun numericInputLogsFocusChangesWithoutRecompositionNoise() {
        val log = RecordingDiagLog()
        var value by mutableStateOf(1.0)
        lateinit var focusManager: FocusManager
        rule.setContent {
            focusManager = LocalFocusManager.current
            CompositionLocalProvider(LocalDiagLog provides log) {
                AppTheme {
                    NumericSetField(
                        identity = "distance", value = value, label = "Distance", field = "distance",
                        partnerName = null, modifier = Modifier.fillMaxWidth(), minimum = 0.0,
                        step = { 1.0 }, onChange = { value = it },
                        inputModifier = Modifier.cardioDistanceFocus(),
                    )
                }
            }
        }
        rule.onNodeWithText("Distance").performClick()
        rule.runOnIdle { value = 2.0 }
        rule.onNodeWithText("Distance").performClick()
        rule.runOnIdle { assertEquals(listOf(true), log.events.map { it.fields["has"] }) }
        rule.runOnIdle { focusManager.clearFocus() }
        rule.runOnIdle {
            assertEquals(listOf(true, false), log.events.map { it.fields["has"] })
            assertEquals(setOf("cardio_distance"), log.events.map { it.fields["field"] }.toSet())
        }
    }
}
