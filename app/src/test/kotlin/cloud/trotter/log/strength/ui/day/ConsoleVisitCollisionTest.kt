package cloud.trotter.log.strength.ui.day

import androidx.compose.runtime.*
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import cloud.trotter.log.strength.domain.model.*
import cloud.trotter.log.strength.domain.units.DistanceUnit
import cloud.trotter.log.strength.ui.theme.AppTheme
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.receiveAsFlow
import org.junit.*
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w411dp-h891dp")
class ConsoleVisitCollisionTest {
    @get:Rule val rule = createComposeRule()
    private var originalWindowSize: String? = null
    @Before fun useRequestedWindowSize() {
        originalWindowSize = System.getProperty("robolectric.windowManager.useRequestedSize")
        System.setProperty("robolectric.windowManager.useRequestedSize", "true")
    }
    @After fun restoreWindowSize() {
        val previous = originalWindowSize
        if (previous == null) System.clearProperty("robolectric.windowManager.useRequestedSize")
        else System.setProperty("robolectric.windowManager.useRequestedSize", previous)
    }

    private val block = CardioBlock(CardioActivity.TREADMILL_RUN, listOf(CardioSetSpec(CardioRole.WORK, Measure.Time(60))))
    private val console = consoleLogState(ConsoleLogDraft.create(1, "A", block, DistanceUnit.MI).copy(effort = "GOOD"))

    @Test fun `dismissing a start time collision never shows Already logged`() {
        var open by mutableStateOf(true)
        rule.setContent { AppTheme {
            DayScreen(workoutSetSingleFixture(), workoutActions(), DayEditUiState(), workoutEditActions(),
                consoleState = console, consoleOpen = open, consoleCollision = true,
                consoleFailed = true, onConsoleDismiss = { open = false })
        } }
        rule.onNodeWithText("Save").assertIsDisplayed()
        rule.onNodeWithText("Cancel").performClick()
        rule.onNodeWithText("Save").assertDoesNotExist()
        rule.onNodeWithText("Already logged").assertDoesNotExist()
    }

    @Test fun `visit collision shows Already logged once across recomposition and screen recreation`() {
        var collided by mutableStateOf(false)
        var screenKey by mutableStateOf(0)
        val events = Channel<Unit>(Channel.BUFFERED)
        val collisions = events.receiveAsFlow()
        rule.setContent { AppTheme {
            key(screenKey) {
                DayScreen(workoutSetSingleFixture(), workoutActions(), DayEditUiState(), workoutEditActions(),
                    consoleState = console.takeUnless { collided }, consoleOpen = !collided,
                    consoleVisitCollisions = collisions)
            }
        } }
        rule.onNodeWithText("Save").assertIsDisplayed()
        rule.runOnIdle { collided = true; events.trySend(Unit).getOrThrow() }
        rule.onNodeWithText("Save").assertDoesNotExist()
        rule.onNodeWithText("Already logged").assertIsDisplayed()
        // Recreate the screen while the first snackbar is showing, as on rotation or return.
        rule.runOnIdle { screenKey++ }
        rule.onNodeWithText("Already logged").assertDoesNotExist()
        rule.runOnIdle { screenKey++ }
        rule.onNodeWithText("Already logged").assertDoesNotExist()
    }
}
