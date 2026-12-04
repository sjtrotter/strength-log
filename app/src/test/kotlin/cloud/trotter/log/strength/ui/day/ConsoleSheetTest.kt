package cloud.trotter.log.strength.ui.day

import androidx.compose.runtime.*
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createComposeRule
import cloud.trotter.log.strength.domain.model.*
import cloud.trotter.log.strength.domain.units.DistanceUnit
import cloud.trotter.log.strength.ui.theme.AppTheme
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w411dp-h891dp")
class ConsoleSheetTest {
    @get:Rule val rule = createComposeRule()
    private val block = CardioBlock(CardioActivity.TREADMILL_RUN, listOf(CardioSetSpec(CardioRole.WORK, Measure.Time(1500))))
    private var current by mutableStateOf(ConsoleLogDraft.create(1, "A", block, DistanceUnit.MI))
    private var open by mutableStateOf(true)
    private var saved = 0
    private fun show(draft: ConsoleLogDraft = current) {
        current = draft
        rule.setContent { AppTheme { if (open) ConsoleSheet(consoleLogState(current), { current = it }, { saved++ }, { open = false }) } }
    }
    private fun input(tag: String) = rule.onNode(hasSetTextAction() and hasAnyAncestor(hasTestTag(tag)))

    @Test fun `first time has one blank optional distance and Save needs RPE`() {
        show()
        rule.onNodeWithTag("console-distance").assertExists()
        rule.onNodeWithTag("console-at-goal").assertDoesNotExist()
        input("console-distance").assert(SemanticsMatcher.expectValue(androidx.compose.ui.semantics.SemanticsProperties.EditableText,
            androidx.compose.ui.text.AnnotatedString("")))
        rule.onNodeWithText("Save").assertIsNotEnabled()
        rule.onNodeWithTag("console-effort-EASY").performClick()
        rule.onNodeWithText("Save").assertIsEnabled()
    }

    @Test fun `estimate is prefilled and marked for TalkBack then editing clears it`() {
        show(current.copy(numbers = listOf(NumberDraft("SPEED", "6.0")), effort = "EASY"))
        input("console-distance").assertTextContains("2.5")
        rule.onNodeWithContentDescription("Estimated from 6.0 mph").assertExists()
        input("console-distance").performTextReplacement("2.7")
        rule.onNodeWithContentDescription("Estimated from 6.0 mph").assertDoesNotExist()
        rule.runOnIdle { assertTrue(current.distanceEdited); assertNull(consoleLogState(current).total) }
    }

    @Test fun `time past goal reveals reading and typed inconsistency disables Save`() {
        show(current.copy(effort = "EASY", distanceText = "2.5", distanceEdited = true))
        input("console-time").performTextReplacement("27:00")
        rule.onNodeWithTag("console-at-goal").assertExists()
        input("console-at-goal").performTextReplacement("2.6")
        rule.onNodeWithText("Save").assertIsNotEnabled()
        rule.runOnIdle { assertTrue(consoleLogState(current).overDistance) }
    }

    @Test fun `typed final pulls the unedited reading down and clamps at 1006 metres`() {
        show(ConsoleLogDraft.create(1, "A", block, DistanceUnit.M).copy(effort = "EASY", secondsText = "25:01"))
        input("console-distance").performTextReplacement("1006")
        input("console-at-goal").assertTextContains("1006")
        rule.onNodeWithText("Save").assertIsEnabled()
        rule.runOnIdle { assertEquals(1006, consoleLogState(current).results.single().metresAtEnd) }
    }

    @Test fun `Cancel keeps the edited draft`() {
        show()
        input("console-distance").performTextReplacement("2.7")
        rule.onNodeWithText("Cancel").performClick()
        rule.runOnIdle { open = true }
        input("console-distance").assertTextContains("2.7")
        rule.runOnIdle { assertEquals(0, saved) }
    }

    @Test fun `rounds stepper sets whole rounds and a time below their sum disables Save`() {
        val ladder = block.copy(sets = List(10) { listOf(CardioSetSpec(CardioRole.WORK, Measure.Time(60)), CardioSetSpec(CardioRole.RECOVERY, Measure.Time(90))) }.flatten())
        show(ConsoleLogDraft.create(1, "A", ladder, DistanceUnit.MI).copy(effort = "EASY"))
        rule.onNodeWithContentDescription("Decrease rounds completed").performClick()
        input("console-time").assertTextContains("22:30")
        input("console-time").performTextReplacement("22:29")
        rule.onNodeWithText("At least 22:30 for 9 rounds").assertExists()
        rule.onNodeWithText("Save").assertIsNotEnabled()
        rule.onNodeWithContentDescription("Increase rounds completed").performClick()
        input("console-time").assertTextContains("22:29")
        rule.onNodeWithText("At least 25:00 for 10 rounds").assertExists()
        rule.onNodeWithText("Save").assertIsNotEnabled()
    }

    @Test fun `set checkbox preserves edited Time and shows the sets floor`() {
        val fallback = block.copy(sets = listOf(CardioSetSpec(CardioRole.WORK, Measure.Time(60)),
            CardioSetSpec(CardioRole.WORK, Measure.Time(90))))
        show(ConsoleLogDraft.create(1, "A", fallback, DistanceUnit.MI).copy(effort = "EASY"))
        input("console-time").performTextReplacement("3:00")
        rule.onNodeWithContentDescription("Set 1 completed").performClick()
        input("console-time").assertTextContains("3:00")
        input("console-time").performTextReplacement("1:00")
        rule.onNodeWithContentDescription("Set 1 completed").performClick()
        input("console-time").assertTextContains("1:00")
        rule.onNodeWithText("At least 2:30 for 2 sets").assertExists()
        rule.onNodeWithText("Save").assertIsNotEnabled()
    }

    @Test fun `set time preserves edited Time even when its sum exceeds the total`() {
        val distance = block.copy(activity = CardioActivity.ROWER,
            sets = List(2) { CardioSetSpec(CardioRole.WORK, Measure.Distance(500), Measure.Time(110)) })
        show(ConsoleLogDraft.create(1, "A", distance, DistanceUnit.M).copy(
            effort = "EASY", setTimes = listOf("1:40", "1:40"), secondsText = "3:20"))
        input("console-time").performScrollTo().performTextReplacement("3:30")
        input("console-set-time-0").performScrollTo().performTextReplacement("2:00")
        input("console-time").performScrollTo().assertTextContains("3:30")
        rule.onNodeWithText("At least 3:40 for 2 sets").assertExists()
        rule.onNodeWithText("Save").assertIsNotEnabled()
    }

    @Test fun `distance sets require times and hide total once each set has distance`() {
        val distance = block.copy(activity = CardioActivity.ROWER, sets = List(4) { CardioSetSpec(CardioRole.WORK, Measure.Distance(500), Measure.Time(110)) })
        show(ConsoleLogDraft.create(1, "A", distance, DistanceUnit.M).copy(effort = "EASY"))
        rule.onNodeWithText("Save").assertIsNotEnabled()
        rule.onNodeWithTag("console-distance").assertDoesNotExist()
        rule.runOnIdle { current = current.copy(setTimes = List(4) { "1:40" }, secondsText = "6:40") }
        rule.onNodeWithText("Save").assertIsEnabled()
        input("console-time").performScrollTo().performTextReplacement("6:39")
        rule.onNodeWithText("At least 6:40 for 4 sets").assertExists()
        rule.onNodeWithText("Save").assertIsNotEnabled()
    }
    @Test fun `stairs show steps no distance and editing clears estimate`() {
        val stairs = block.copy(activity = CardioActivity.STAIR_CLIMBER)
        show(ConsoleLogDraft.create(1, "A", stairs, DistanceUnit.MI).copy(secondsText = "27:00", effort = "EASY",
            numbers = listOf(NumberDraft("LEVEL", "8"), NumberDraft("STEP_RATE", "60"))))
        rule.onNodeWithTag("console-distance").assertDoesNotExist()
        rule.onNodeWithTag("console-at-goal").assertDoesNotExist()
        input("console-steps").assertTextContains("1620")
        rule.onNodeWithContentDescription("Estimated from 60 steps/min").assertExists()
        input("console-steps").performTextReplacement("1600")
        rule.onNodeWithContentDescription("Estimated from 60 steps/min").assertDoesNotExist()
        rule.runOnIdle {
            assertEquals(1600, consoleLogState(current).console?.steps)
            assertFalse(requireNotNull(consoleLogState(current).console).stepsEstimated)
            assertNull(consoleLogState(current).results.single().metres)
        }
        rule.onNodeWithText("Save").assertIsEnabled()
    }

}
