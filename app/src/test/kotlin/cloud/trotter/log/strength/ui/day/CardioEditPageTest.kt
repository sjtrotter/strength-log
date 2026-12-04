package cloud.trotter.log.strength.ui.day

import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.onAllNodesWithText
import cloud.trotter.log.strength.domain.model.CardioSetResult
import cloud.trotter.log.strength.domain.model.CardioSetStatus
import cloud.trotter.log.strength.domain.model.DistanceSource
import cloud.trotter.log.strength.domain.model.ReadingSource
import cloud.trotter.log.strength.data.CardioEdit
import cloud.trotter.log.strength.ui.log.CardioEditGps
import cloud.trotter.log.strength.ui.components.LocalDistanceUnit
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsSelected
import cloud.trotter.log.strength.domain.progression.CardioMeasures
import cloud.trotter.log.strength.domain.model.CardioBlock
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextReplacement
import cloud.trotter.log.strength.domain.model.CardioActivity
import cloud.trotter.log.strength.domain.model.CardioRole
import cloud.trotter.log.strength.domain.model.CardioSetSpec
import cloud.trotter.log.strength.domain.model.Measure
import cloud.trotter.log.strength.domain.units.DistanceUnit
import cloud.trotter.log.strength.ui.theme.AppTheme
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w411dp-h891dp")
class CardioEditPageTest {

    @Test fun cardioNextTimeWritesChoicesAndIncreaseWithoutADraft() {
        val block = CardioBlock(CardioActivity.ROAD_RUN, listOf(CardioSetSpec(CardioRole.WORK, Measure.Time(1200))))
        val state = mutableStateOf(DayEditUiState(cardioBlock = block, cardioMeasures = CardioMeasures.available(block)))
        var percent: Int? = null
        rule.setContent { AppTheme {
            CardioNextTimePage(state.value, DayEditActions({ _, _ -> }, {}, {}, { _, _ -> }, {}, {},
                onCardioKeepToPlanChange = { state.value = state.value.copy(cardioProgress = state.value.cardioProgress.copy(keepToPlan = it)) },
                onCardioProgressByChange = { state.value = state.value.copy(cardioProgress = state.value.cardioProgress.copy(measure = it)) },
                onCardioIncreaseChange = { percent = it }), {})
        } }
        rule.onNodeWithText("Progress").assertIsSelected()
        rule.onNodeWithText("Time").assertIsSelected()
        rule.onNodeWithText("Pace").assertIsNotEnabled()
        rule.onNodeWithText("Distance").assertIsNotEnabled()
        rule.onNodeWithText("Increase by (%)").performScrollTo().performTextReplacement("7")
        rule.runOnIdle { assertEquals(7, percent) }
        rule.onNodeWithText("Plan").performClick()
        rule.onNodeWithText("Progress by").assertDoesNotExist()
        rule.onNodeWithText("Increase by (%)").assertDoesNotExist()
        rule.onNodeWithText("Progress").performClick()
        rule.onNodeWithText("Progress by").assertExists()
    }
    @get:Rule val rule = createComposeRule()

    @Test
    fun distanceEndWithTimeAimAndHardSavesTheDisplayedSpec() {
        val draft = mutableStateOf(CardioSetDraft())
        var saved: CardioSetSpec? = null
        rule.setContent { AppTheme {
            CardioSetPage(draft.value, DistanceUnit.M, { draft.value = it }, { saved = draft.value.spec() }, {})
        } }
        rule.onNodeWithText("Distance").performClick()
        rule.onNodeWithText("400").assertExists()
        rule.onNodeWithContentDescription("Aim").performScrollTo().performClick()
        rule.onNodeWithText("Duration").performScrollTo().performTextReplacement("1:45")
        rule.onNodeWithContentDescription("Hard").performScrollTo().performClick()
        rule.onNodeWithText("Save").performClick()
        assertEquals(CardioSetSpec(CardioRole.WORK, Measure.Distance(400), Measure.Time(105), hard = true), saved)
    }

    @Test
    fun durationShowsMinutesAndSecondsAndStepsByThirtySeconds() {
        val draft = mutableStateOf(CardioSetDraft(seconds = 1500))
        rule.setContent { AppTheme { CardioSetPage(draft.value, DistanceUnit.M, { draft.value = it }, {}, {}) } }
        rule.onNodeWithText("25:00").performScrollTo().assertExists()
        rule.onNodeWithContentDescription("Increase duration").performScrollTo().performClick()
        rule.onNodeWithText("25:30").assertExists()
        rule.runOnIdle { assertEquals(1530, draft.value.seconds) }
    }

    @Test fun milesInTheSetEditorConvertToCanonicalMetres() {
        val draft = mutableStateOf(CardioSetDraft(endIsTime = false, metres = 4989))
        rule.setContent { AppTheme { CardioSetPage(draft.value, DistanceUnit.MI, { draft.value = it }, {}, {}) } }
        rule.onNodeWithText("Distance (mi)").assertExists()
        rule.onNodeWithText("3.1").assertExists()
        rule.onNodeWithContentDescription("Increase distance").performClick()
        rule.runOnIdle { assertEquals(5069, draft.value.metres) }
        rule.onNodeWithText("Distance (mi)").performTextReplacement("2.5")
        rule.runOnIdle { assertEquals(4023, draft.value.metres) }
    }

    @Test fun kilometersInTheSetEditorConvertToCanonicalMetres() {
        val draft = mutableStateOf(CardioSetDraft(endIsTime = false, metres = 5000))
        rule.setContent { AppTheme { CardioSetPage(draft.value, DistanceUnit.KM, { draft.value = it }, {}, {}) } }
        rule.onNodeWithText("Distance (km)").performTextReplacement("5.25")
        rule.runOnIdle { assertEquals(5250, draft.value.metres) }
    }

    @Test
    fun activityDropdownAndLegacyTemplatesUpdateTheBlockDraft() {
        val draft = mutableStateOf(CardioBlockDraft.new(1, "A"))
        rule.setContent { AppTheme {
            CardioBlockPage(draft.value, { draft.value = it }, {}, {})
        } }
        rule.onNodeWithText("Road run").performClick()
        rule.onNodeWithText("Trail run").performClick()
        rule.onNodeWithText("Tempo 20:00").performScrollTo().performClick()
        rule.runOnIdle {
            assertEquals(CardioActivity.TRAIL_RUN, draft.value.activity)
            assertEquals(Measure.Time(1200), draft.value.block().sets.single().end)
        }
        rule.onNodeWithText("Intervals 5 × 2:00").performScrollTo().performClick()
        rule.runOnIdle { assertEquals(11, draft.value.sets.size) }
    }

    @Test fun `estimated distance is marked and the mark clears on edit`() {
        val now = 1800000000000L
        val row = CardioSetResult(CardioSetSpec(CardioRole.WORK, Measure.Time(1500)), CardioSetStatus.FINISHED,
            1620, 3650, DistanceSource.ESTIMATED, 3380, 1500, ReadingSource.ESTIMATED)
        val draft = mutableStateOf(CardioEntryDraft(CardioActivity.TREADMILL_RUN, now - 2000000, 1620, "3650"))
        val distanceEdited = mutableStateOf(false)
        rule.setContent { CompositionLocalProvider(LocalDistanceUnit provides DistanceUnit.M) { AppTheme {
            CardioEntrySheet(draft.value, "Edit cardio", { now }, { draft.value = it }, {}, {},
                startEditable = false, gps = CardioEditGps(row, prescribed = true, distanceEdited = distanceEdited.value),
                onDistanceEdited = { distanceEdited.value = true })
        } } }
        rule.onAllNodesWithText("Estimated").assertCountEquals(2)
        rule.onNodeWithText("Distance (m)").performScrollTo()
        rule.onNodeWithText("Distance (m)").performTextReplacement("4000")
        rule.onAllNodesWithText("Estimated").assertCountEquals(1)
        rule.onNodeWithText("Distance at 25:00").performScrollTo()
        rule.onNodeWithText("Distance at 25:00").assertTextContains("3700")
        rule.onNodeWithText("Distance (m)").performScrollTo()
        rule.onNodeWithText("Distance (m)").performTextReplacement("3650")
        rule.onAllNodesWithText("Estimated").assertCountEquals(1)
    }

    @Test fun `at the prescribed time final distance saves as the at goal reading`() {
        val now = 1800000000000L
        val row = CardioSetResult(CardioSetSpec(CardioRole.WORK, Measure.Time(1500)), CardioSetStatus.FINISHED,
            1500, 3650, DistanceSource.ESTIMATED, 3650, 1500, ReadingSource.ESTIMATED)
        val draft = mutableStateOf(CardioEntryDraft(CardioActivity.TREADMILL_RUN, now - 2000000, 1500, "3650"))
        val distanceEdited = mutableStateOf(false)
        var saved: CardioSetResult? = null
        rule.setContent { CompositionLocalProvider(LocalDistanceUnit provides DistanceUnit.M) { AppTheme {
            CardioEntrySheet(draft.value, "Edit cardio", { now }, { draft.value = it }, {
                saved = CardioEdit.apply(row, draft.value.seconds, draft.value.metres, null,
                    prescribed = true, distanceEdited = distanceEdited.value)
            }, {}, startEditable = false,
                gps = CardioEditGps(row, prescribed = true, distanceEdited = distanceEdited.value),
                onDistanceEdited = { distanceEdited.value = true })
        } } }
        rule.onNodeWithText("Distance at 25:00").assertDoesNotExist()
        rule.onNodeWithText("Distance (m)").performScrollTo()
        rule.onNodeWithText("Distance (m)").performTextReplacement("4000")
        rule.onNodeWithText("Distance at 25:00").assertDoesNotExist()
        rule.onNodeWithText("Save").performClick()
        rule.runOnIdle {
            assertEquals(row.copy(metres = 4000, distanceSource = DistanceSource.MANUAL,
                metresAtEnd = 4000, readingSource = ReadingSource.TYPED), saved)
        }
    }

    @Test fun `an invalid at goal draft stops blocking Save when duration reaches the plan`() {
        val now = 1800000000000L
        val row = CardioSetResult(CardioSetSpec(CardioRole.WORK, Measure.Time(1500)), CardioSetStatus.FINISHED,
            1620, 3650, DistanceSource.ESTIMATED, 3380, 1500, ReadingSource.ESTIMATED)
        val draft = mutableStateOf(CardioEntryDraft(CardioActivity.TREADMILL_RUN, now - 2000000, 1620, "3650"))
        val reading = mutableStateOf<CardioReadingInput?>(null)
        rule.setContent { CompositionLocalProvider(LocalDistanceUnit provides DistanceUnit.M) { AppTheme {
            CardioEntrySheet(draft.value, "Edit cardio", { now }, { draft.value = it }, {}, {},
                startEditable = false, gps = CardioEditGps(row, prescribed = true), reading = reading.value,
                onReadingChange = { reading.value = CardioReadingInput("cardio:1", 0, it, DistanceUnit.M) })
        } } }
        rule.onNodeWithText("Distance at 25:00").performScrollTo()
        rule.onNodeWithText("Distance at 25:00").performTextReplacement("0")
        rule.onNodeWithText("Save").assertIsNotEnabled()
        rule.onNodeWithText("Duration").performScrollTo()
        rule.onNodeWithText("Duration").performTextReplacement("25:00")
        rule.onNodeWithText("Distance at 25:00").assertDoesNotExist()
        rule.onNodeWithText("Save").assertIsEnabled()
        rule.runOnIdle { assertEquals("0", reading.value?.text) }
    }

    @Test fun `a non prescribed estimated row hides the reading at its previewed end`() {
        val now = 1800000000000L
        val row = CardioSetResult(CardioSetSpec(CardioRole.WORK, Measure.Time(1620)), CardioSetStatus.FINISHED,
            1620, 3650, DistanceSource.ESTIMATED, 3650, 1620, ReadingSource.ESTIMATED)
        val draft = mutableStateOf(CardioEntryDraft(CardioActivity.TREADMILL_RUN, now - 2000000, 1620, "3650"))
        rule.setContent { CompositionLocalProvider(LocalDistanceUnit provides DistanceUnit.M) { AppTheme {
            CardioEntrySheet(draft.value, "Edit cardio", { now }, { draft.value = it }, {}, {},
                startEditable = false, gps = CardioEditGps(row),
                reading = CardioReadingInput("cardio:1", 0, "0", DistanceUnit.M))
        } } }
        rule.onNodeWithText("Distance at 27:00").assertDoesNotExist()
        rule.onNodeWithText("Duration").performScrollTo()
        rule.onNodeWithText("Duration").performTextReplacement("25:00")
        rule.onNodeWithText("Distance at 27:00").assertDoesNotExist()
        rule.onNodeWithText("Distance at 25:00").assertDoesNotExist()
        rule.onNodeWithText("Save").assertIsEnabled()
    }

}
