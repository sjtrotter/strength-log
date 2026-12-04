package cloud.trotter.log.strength.ui.plan

import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import cloud.trotter.log.strength.ui.theme.AppTheme
import org.junit.After
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w411dp-h891dp")
class PlanCardioGoalStairsTest {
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

    @Test fun `distance goal picker explains why stairs is disabled`() {
        rule.setContent { AppTheme {
            PlanCardioGoalEditor(PlanGoalDraft(), exists = false,
                actions = PlanActions(onOpenDay = {}, onOpenPlans = {}, onSetUpProgram = {}))
        } }
        rule.onNodeWithText("Road run").performClick()
        rule.onNodeWithText("Stair climber").performScrollTo().assertIsNotEnabled()
        rule.onNodeWithText("Stair climber takes timed sets").assertExists()
    }
}
