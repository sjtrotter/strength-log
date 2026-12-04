package cloud.trotter.log.strength.ui.day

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
class SwapSheetTest {
    @get:Rule val rule = createComposeRule()

    @Test fun `stair chip disabled with a distance set`() {
        val block = CardioBlock(CardioActivity.ROWER, listOf(CardioSetSpec(CardioRole.WORK, Measure.Distance(500))))
        rule.setContent { AppTheme { CardioSwapSheet(block.activity, { _, _ -> }, {}, block) } }
        rule.onNodeWithText("Rower").performClick()
        rule.onNodeWithText("Stair climber").assertIsNotEnabled()
        rule.onNodeWithText("Stair climber takes timed sets").assertExists()
    }
}
