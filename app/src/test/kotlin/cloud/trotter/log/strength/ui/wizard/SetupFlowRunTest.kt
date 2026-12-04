package cloud.trotter.log.strength.ui.wizard

import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createComposeRule
import cloud.trotter.log.strength.domain.model.*
import cloud.trotter.log.strength.ui.theme.AppTheme
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w411dp-h891dp")
class SetupFlowRunTest {
    @get:Rule val rule = createComposeRule()

    @Test fun `stair chip hides distance even for a restored distance selection`() {
        val draft = SetupFlowFixtures.run.copy(activity = CardioActivity.STAIR_CLIMBER,
            longestByDistance = true, longestMetres = 5000, longestSeconds = 1200)
        rule.setContent { AppTheme { androidx.compose.foundation.layout.Column {
            WhereStep(SetupFlowFixtures.state(draft), SetupFlowActions())
        } } }
        rule.onNodeWithText("Stair climber").assertIsSelected()
        rule.onNodeWithText("Distance").assertDoesNotExist()
        rule.onNodeWithText("Minutes").assertExists()
    }
}
