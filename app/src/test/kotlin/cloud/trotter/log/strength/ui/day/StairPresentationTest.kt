package cloud.trotter.log.strength.ui.day

import androidx.compose.foundation.layout.Column
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createComposeRule
import cloud.trotter.log.strength.domain.model.*
import cloud.trotter.log.strength.ui.day.receipt.ReceiptCardioDistance
import cloud.trotter.log.strength.ui.theme.AppTheme
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class StairPresentationTest {
    @get:Rule val rule = createComposeRule()

    @Test fun `card History and receipt show steps and mark estimates without distance or pace`() {
        var estimated by mutableStateOf(false)
        val sets = listOf(CardioSetResult(CardioSetSpec(CardioRole.WORK, Measure.Time(1200)), CardioSetStatus.FINISHED, 1200))
        rule.setContent { AppTheme { Column {
            val console = ConsoleReadout(steps = 1200, stepsEstimated = estimated)
            CardioSummary(sets, 1200, CardioActivity.STAIR_CLIMBER, console = console)
            ReceiptCardioDistance(sets, console, CardioActivity.STAIR_CLIMBER)
            Text(machineLastTimeText(MachineLastTime(1200, null, estimated, 8.0, steps = 1200), CardioActivity.STAIR_CLIMBER))
        } } }
        rule.onAllNodesWithText("1,200 steps").assertCountEquals(2)
        rule.onNodeWithText("Last time: level 8 · 20:00 · 1,200 steps").assertExists()
        rule.onAllNodesWithText("Distance", substring = true).assertCountEquals(0)
        rule.onAllNodesWithText("Pace", substring = true).assertCountEquals(0)
        rule.runOnIdle { estimated = true }
        rule.onAllNodesWithText("about 1,200 steps").assertCountEquals(2)
        rule.onAllNodesWithContentDescription("estimated", substring = true).assertCountEquals(2)
        rule.onNodeWithText("Last time: level 8 · 20:00 · about 1,200 steps").assertExists()
    }
    @Test fun `receipt set rows never say distance not logged for stairs`() {
        val row = cloud.trotter.log.strength.ui.day.receipt.CardioReceiptRow(CardioRole.WORK, 1, 1200, null,
            listOf(cloud.trotter.log.strength.ui.day.receipt.CardioInterval(CardioSetStatus.FINISHED, 1200, null)), emptyList(), null)
        rule.setContent { AppTheme {
            cloud.trotter.log.strength.ui.day.receipt.CardioReceiptRowItem(row, 0, "stairs", { 0f },
                cloud.trotter.log.strength.domain.units.DistanceUnit.MI, activity = CardioActivity.STAIR_CLIMBER)
        } }
        rule.onNodeWithText("Distance not entered", useUnmergedTree = true).assertDoesNotExist()
        rule.onAllNodesWithText("20:00", substring = true, useUnmergedTree = true).assertCountEquals(2)
    }

}
