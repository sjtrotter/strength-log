package cloud.trotter.log.strength.ui.day

import androidx.compose.runtime.*
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import cloud.trotter.log.strength.domain.model.*
import cloud.trotter.log.strength.domain.units.DistanceUnit
import cloud.trotter.log.strength.ui.theme.AppTheme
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

    @Test fun `visit collision dismisses the phone sheet and shows Already logged`() {
        var collided by mutableStateOf(false)
        val block = CardioBlock(CardioActivity.TREADMILL_RUN, listOf(CardioSetSpec(CardioRole.WORK, Measure.Time(60))))
        val console = consoleLogState(ConsoleLogDraft.create(1, "A", block, DistanceUnit.MI).copy(effort = "GOOD"))
        rule.setContent { AppTheme {
            DayScreen(workoutSetSingleFixture(), workoutActions(), DayEditUiState(), workoutEditActions(),
                consoleState = console.takeUnless { collided }, consoleOpen = !collided, consoleCollision = collided)
        } }
        rule.onNodeWithText("Save").assertIsDisplayed()
        rule.runOnIdle { collided = true }
        rule.onNodeWithText("Save").assertDoesNotExist()
        rule.onNodeWithText("Already logged").assertIsDisplayed()
    }
}
