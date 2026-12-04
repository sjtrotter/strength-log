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
class DayEditorTest {
    @get:Rule val rule = createComposeRule()

    @Test fun `stair chip disabled with a distance set`() {
        val block = CardioBlock(CardioActivity.ROWER, listOf(CardioSetSpec(CardioRole.WORK, Measure.Distance(500))))
        val draft = CardioBlockDraft.from(1, "A", block)
        rule.setContent { AppTheme { CardioBlockPage(draft, {}, {}, {}) } }
        rule.onNodeWithText("Rower").performClick()
        rule.onNodeWithText("Stair climber").assertIsNotEnabled()
        rule.onNodeWithText("Stair climber takes timed sets").assertExists()
    }

    @Test fun `editor shows no Aim for stairs and only a Time end`() {
        rule.setContent { AppTheme { CardioSetPage(CardioSetDraft(),
            cloud.trotter.log.strength.domain.units.DistanceUnit.MI, {}, {}, {}, CardioActivity.STAIR_CLIMBER) } }
        rule.onNodeWithText("Aim").assertDoesNotExist()
        rule.onNodeWithText("Distance").assertDoesNotExist()
        rule.onNodeWithText("Time").assertIsSelected()
    }
}
