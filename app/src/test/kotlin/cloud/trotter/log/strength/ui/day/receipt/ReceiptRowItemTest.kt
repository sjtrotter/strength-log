package cloud.trotter.log.strength.ui.day.receipt

import cloud.trotter.log.strength.domain.model.CardioActivity
import cloud.trotter.log.strength.domain.model.CardioRole
import cloud.trotter.log.strength.domain.model.CardioSetResult
import cloud.trotter.log.strength.domain.model.CardioSetSpec
import cloud.trotter.log.strength.domain.model.CardioSetStatus
import cloud.trotter.log.strength.domain.model.DistanceSource
import cloud.trotter.log.strength.domain.model.Measure
import cloud.trotter.log.strength.domain.model.ReadingSource
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.assertCountEquals
import cloud.trotter.log.strength.domain.units.DistanceUnit
import cloud.trotter.log.strength.ui.components.LocalDistanceUnit
import cloud.trotter.log.strength.ui.theme.AppTheme
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w411dp-h891dp")
class ReceiptRowItemTest {
    @get:Rule val rule = createComposeRule()

    @Test fun `typed console total keeps the pace from typed work sets`() {
        val result = CardioSetResult(CardioSetSpec(CardioRole.WORK, Measure.Time(600)),
            CardioSetStatus.FINISHED, 600, 2000, DistanceSource.MANUAL)
        val recovery = CardioSetResult(CardioSetSpec(CardioRole.RECOVERY, Measure.Time(120)), CardioSetStatus.FINISHED, 120)
        val row = ReceiptBuilder.cardio(CardioActivity.TREADMILL_RUN, listOf(result, recovery), emptyMap()).first()
        rule.setContent { AppTheme {
            CardioReceiptRowItem(row, 0, "console", { 0f }, DistanceUnit.KM, sets = listOf(result),
                activity = CardioActivity.TREADMILL_RUN, console = cloud.trotter.log.strength.domain.model.ConsoleReadout(totalMetres = 3000))
        } }
        rule.onAllNodesWithText("Pace", substring = true, useUnmergedTree = true).assertCountEquals(1)
    }

    @Test fun `estimated row shows about and no pace`() {
        val result = CardioSetResult(CardioSetSpec(CardioRole.WORK, Measure.Time(1500)),
            CardioSetStatus.FINISHED, 1500, 4345, DistanceSource.ESTIMATED, 4345, 1500, ReadingSource.ESTIMATED)
        val row = ReceiptBuilder.cardio(CardioActivity.TREADMILL_RUN, listOf(result), emptyMap()).single()
        rule.setContent { CompositionLocalProvider(LocalDistanceUnit provides DistanceUnit.MI) { AppTheme {
            CardioReceiptRowItem(row, 0, "estimate", { 0f }, DistanceUnit.MI,
                sets = listOf(result), activity = CardioActivity.TREADMILL_RUN)
        } } }
        rule.onNodeWithText("about 2.70 mi", useUnmergedTree = true).assertExists()
        rule.onAllNodesWithText("Pace", substring = true, useUnmergedTree = true).assertCountEquals(0)
        rule.onNode(hasContentDescription("Estimated", substring = true)).assertExists()
    }

    @Test fun `mixed intervals hide pace until every performed distance is typed`() {
        val typed = CardioSetResult(CardioSetSpec(CardioRole.WORK, Measure.Time(600)),
            CardioSetStatus.FINISHED, 600, 2000, DistanceSource.MANUAL)
        val sets = mutableStateOf(listOf(typed, typed.copy(distanceSource = DistanceSource.ESTIMATED)))
        rule.setContent { CompositionLocalProvider(LocalDistanceUnit provides DistanceUnit.KM) { AppTheme {
            val row = ReceiptBuilder.cardio(CardioActivity.TREADMILL_RUN, sets.value, emptyMap()).single()
            CardioReceiptRowItem(row, 0, "mixed", { 0f }, DistanceUnit.KM,
                sets = sets.value, activity = CardioActivity.TREADMILL_RUN)
        } } }
        rule.onAllNodesWithText("Pace", substring = true, useUnmergedTree = true).assertCountEquals(0)
        rule.runOnIdle { sets.value = listOf(typed, typed) }
        rule.onAllNodesWithText("Pace", substring = true, useUnmergedTree = true).assertCountEquals(1)
    }

    @Test fun `an estimated distance elsewhere in the session hides a typed rows pace`() {
        val result = CardioSetResult(CardioSetSpec(CardioRole.WORK, Measure.Time(600)),
            CardioSetStatus.FINISHED, 600, 2000, DistanceSource.MANUAL)
        val row = ReceiptBuilder.cardio(CardioActivity.TREADMILL_RUN, listOf(result), emptyMap()).single()
        rule.setContent { AppTheme {
            CardioReceiptRowItem(row, 0, "typed", { 0f }, DistanceUnit.KM,
                sets = listOf(result), activity = CardioActivity.TREADMILL_RUN, distanceEstimated = true)
        } }
        rule.onAllNodesWithText("Pace", substring = true, useUnmergedTree = true).assertCountEquals(0)
    }
}
