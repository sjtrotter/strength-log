package cloud.trotter.log.strength.ui.day

import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextReplacement
import cloud.trotter.log.strength.domain.model.CardioActivity
import cloud.trotter.log.strength.domain.units.DistanceUnit
import cloud.trotter.log.strength.ui.components.LocalDistanceUnit
import cloud.trotter.log.strength.ui.theme.AppTheme
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.After
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w411dp-h891dp")
class CardioEntrySheetTest {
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

    private fun endError(end: Long): String = "Ends at " + Instant.ofEpochMilli(end).atZone(ZoneId.systemDefault())
        .format(DateTimeFormatter.ofPattern("HH:mm", Locale.US)) + ", after now"

    @Test fun `console fields on a machine past session require RPE and save numbers`() {
        val now = 1_800_000_000_000L
        var numbers by mutableStateOf(ConsoleNumbersDraft.create(CardioActivity.TREADMILL_RUN, DistanceUnit.MI))
        var effort by mutableStateOf<cloud.trotter.log.strength.domain.progression.CardioEffort?>(null)
        val draft = CardioEntryDraft(CardioActivity.TREADMILL_RUN, now - 1_500_000, 1500)
        rule.setContent { AppTheme {
            CardioEntrySheet(draft, "Log past session", { now }, {}, {}, {},
                consoleNumbers = numbers, onConsoleNumbers = { numbers = it }, effort = effort, onEffort = { effort = it })
        } }
        rule.onNodeWithText("Speed (mph)").performScrollTo().performTextReplacement("6.0")
        rule.onNodeWithText("Incline (%)").performScrollTo().performTextReplacement("1")
        rule.onNodeWithText("Save").assertIsNotEnabled()
        rule.onNodeWithText("Easy").performClick()
        rule.onNodeWithText("Save").assertIsEnabled()
        rule.runOnIdle {
            assertEquals(1.0, numbers.readout(draft.activity)?.numbers?.get(cloud.trotter.log.strength.domain.model.MachineNumber.INCLINE))
            assertEquals(false, numbers.readout(draft.activity)?.planned)
        }
    }

    @Test @Config(qualifiers = "w360dp-h720dp")
    fun `ends after now shows under the start time without scrolling`() {
        val noon = LocalDate.of(2026, 11, 9).atTime(12, 0).atZone(ZoneId.systemDefault()).toInstant().toEpochMilli()
        var draft by mutableStateOf(CardioEntryDraft(CardioActivity.ROAD_RUN, noon - 25 * 60_000L, 2872))
        rule.setContent { AppTheme {
            CardioEntrySheet(draft, "Log past session", { noon }, { draft = it }, {}, {})
        } }
        rule.runOnIdle { draft = draft.copy(note = "A".repeat(69)) }
        rule.onNodeWithText("Ends at 12:22, after now").assertIsDisplayed()
        rule.onNodeWithText("Save").assertIsNotEnabled()
    }

    @Test fun `save failure shows in the footer`() {
        val draft = CardioEntryDraft(CardioActivity.ROAD_RUN, now - 2_472_000, 2412, note = "A".repeat(69))
        rule.setContent { AppTheme {
            CardioEntrySheet(draft, "Log past session", { now }, {}, {}, {}, saveFailed = true)
        } }
        rule.onNodeWithText("Couldn't save the session.").assertIsDisplayed()
    }

    private val now = 1_800_000_000_000L

    @Test fun `log past session is offered before the run starts`() {
        var state by mutableStateOf(workoutSetCardioFixture())
        var opened = 0
        rule.setContent { AppTheme {
            WorkoutSetHost(state, workoutActions().copy(onOpenPastCardio = { opened++ }))
        } }
        rule.onNodeWithText("Log past session").performClick()
        rule.runOnIdle { assertEquals(1, opened); state = workoutSetCardioRunningFixture() }
        rule.onNodeWithText("Log past session").assertDoesNotExist()
        rule.runOnIdle { state = workoutSetCardioBlockedByTimedRepFixture() }
        rule.onNodeWithText("Log past session").assertDoesNotExist()
        rule.runOnIdle { state = workoutSetCardioDoneFixture() }
        rule.onNodeWithText("Log past session").assertDoesNotExist()
    }

    @Test fun `the cardio utilities offer the entry only before a run starts`() {
        var cardio by mutableStateOf(cardioFixture())
        var opened = 0
        rule.setContent { AppTheme {
            WorkoutCardioSheet(cardio, "A", workoutActions().copy(onOpenPastCardio = { opened++ }), {})
        } }
        rule.onNodeWithContentDescription("More").performClick()
        rule.onNodeWithText("Log past session").performClick()
        rule.runOnIdle { assertEquals(1, opened); cardio = runningCardioFixture() }
        rule.onNodeWithContentDescription("More").performClick()
        rule.onNodeWithText("Log past session").assertDoesNotExist()
    }

    @Test fun `an awaiting timed rep count hides both past session entry points`() {
        val base = workoutSetCardioBlockedByTimedRepFixture()
        var state by mutableStateOf(base.copy(executionBusy = false, timedRep = base.timedRep?.let {
            it.copy(event = it.event.copy(awaitingCount = true, sheetDismissed = true), remainingSeconds = 0)
        }))
        val actions = workoutActions().copy(onOpenCardioSets = {
            state = state.copy(openSheet = OpenSheet("A", OpenSheet.Kind.CARDIO_SETS, 0, 0))
        })
        rule.setContent { AppTheme { WorkoutSetHost(state, actions) } }
        rule.onNodeWithText("Log past session").assertDoesNotExist()
        rule.onNodeWithText("All sets").performClick()
        rule.onNodeWithContentDescription("More").performClick()
        rule.onNodeWithText("Log past session").assertDoesNotExist()
        rule.runOnIdle { state = state.copy(timedRep = null, openSheet = null) }
        rule.onNodeWithText("Log past session").assertExists()
    }

    @Test fun `the entry sheet saves only a valid draft`() {
        var draft by mutableStateOf(CardioEntryDraft(CardioActivity.ROAD_RUN, now - 2_472_000, 0))
        var saved = 0
        rule.setContent { AppTheme {
            CardioEntrySheet(draft, "Log past session", { now }, { draft = it }, { saved++ }, {})
        } }
        rule.onNodeWithText("Distance (mi)").assertExists()
        rule.onNodeWithText("Save").assertIsNotEnabled()
        rule.onNodeWithText("Duration").performScrollTo().performTextReplacement("40:12")
        rule.onNodeWithText("Save").assertIsEnabled()
        rule.onNodeWithText("Duration").performTextReplacement("0:00")
        rule.onNodeWithText("Save").assertIsNotEnabled()
        rule.onNodeWithText("Duration").performTextReplacement("40:12")
        rule.runOnIdle { draft = draft.copy(startedAt = now) }
        rule.onNodeWithText("Save").assertIsNotEnabled()
        // #536: the end-time reason is supporting text beside Start time, visible without scrolling.
        rule.onNodeWithText(endError(now + 2_412_000)).assertIsDisplayed()
        rule.runOnIdle { draft = draft.copy(startedAt = now - 2_472_000) }
        rule.onNodeWithText("Save").assertIsEnabled().performClick()
        rule.runOnIdle { assertEquals(1, saved); assertEquals(2412, draft.seconds) }
    }

    @Test fun `a past road run accepts kilometers and saves meters`() {
        assertDistanceEntry(DistanceUnit.KM, "7.1", 7100)
    }

    @Test fun `a past road run accepts miles and saves meters`() {
        assertDistanceEntry(DistanceUnit.MI, "4.4", 7081)
    }

    private fun assertDistanceEntry(unit: DistanceUnit, text: String, meters: Int) {
        var draft by mutableStateOf(CardioEntryDraft(CardioActivity.ROAD_RUN, now - 2_472_000, 2412))
        var saved: CardioEntryDraft? = null
        rule.setContent { CompositionLocalProvider(LocalDistanceUnit provides unit) { AppTheme {
            CardioEntrySheet(draft, "Log past session", { now }, { draft = it }, { saved = draft }, {})
        } } }
        val field = rule.onNodeWithText("Distance (${unit.symbol})")
        field.performScrollTo().performTextReplacement(text.substringBefore('.') + ".")
        field.assertTextContains(text.substringBefore('.') + ".")
        field.performTextReplacement(text)
        field.assertTextContains(text)
        rule.onNodeWithText("Save").assertIsEnabled().performClick()
        rule.runOnIdle {
            assertEquals(meters.toString(), saved?.metresText)
            assertEquals(meters, saved?.metres)
        }
    }

    @Test fun `distance limits use meters and blank distance stays optional`() {
        var draft by mutableStateOf(CardioEntryDraft(CardioActivity.ROAD_RUN, now - 2_472_000, 2412))
        rule.setContent { CompositionLocalProvider(LocalDistanceUnit provides DistanceUnit.KM) { AppTheme {
            CardioEntrySheet(draft, "Log past session", { now }, { draft = it }, {}, {})
        } } }
        val field = rule.onNodeWithText("Distance (km)").performScrollTo()
        listOf("0", "-1", ".", "NaN", "Infinity", "200.01").forEach { text ->
            field.performTextReplacement(text)
            field.assertTextContains(text)
            rule.onNodeWithText("Save").assertIsNotEnabled()
        }
        field.performTextReplacement("200")
        rule.onNodeWithText("Save").assertIsEnabled()
        rule.runOnIdle { assertEquals(200000, draft.metres) }
        field.performTextReplacement("")
        rule.onNodeWithText("Save").assertIsEnabled()
        rule.runOnIdle { assertEquals("", draft.metresText) }
    }

    @Test fun `activity changes display the same meters in the activity unit`() {
        var draft by mutableStateOf(CardioEntryDraft(CardioActivity.ROAD_RUN, now - 2_472_000, 2412, "7100"))
        rule.setContent { CompositionLocalProvider(LocalDistanceUnit provides DistanceUnit.KM) { AppTheme {
            CardioEntrySheet(draft, "Log past session", { now }, { draft = it }, {}, {})
        } } }
        rule.onNodeWithText("Distance (km)").performScrollTo().assertTextContains("7.1")
        rule.onNodeWithContentDescription("Increase distance").performClick()
        rule.onNodeWithText("Distance (km)").assertTextContains("7.15")
        rule.runOnIdle { assertEquals(7150, draft.metres) }
        rule.onNodeWithText("Activity").performScrollTo().performClick()
        rule.onNodeWithText("Track run").performScrollTo().performClick()
        rule.onNodeWithText("Distance (m)").performScrollTo().assertTextContains("7150")
        rule.onNodeWithContentDescription("Increase distance").performClick()
        rule.runOnIdle { assertEquals(7151, draft.metres) }
        rule.onNodeWithText("Distance (m)").performTextReplacement("7.1")
        rule.onNodeWithText("Save").assertIsNotEnabled()
        rule.onNodeWithText("Distance (m)").performTextReplacement("7100")
        rule.onNodeWithText("Activity").performScrollTo().performClick()
        rule.onNodeWithText("Rower").performScrollTo().performClick()
        rule.onNodeWithText("Distance (m)").performScrollTo().assertTextContains("7100")
        rule.onNodeWithText("Activity").performScrollTo().performClick()
        rule.onNodeWithText("Road run").performScrollTo().performClick()
        rule.onNodeWithText("Distance (km)").performScrollTo().assertTextContains("7.1")
        rule.runOnIdle { assertEquals(7100, draft.metres) }
    }

    @Test fun `a save failure stays visible with measures locked`() {
        val draft = CardioEntryDraft(CardioActivity.OUTDOOR_RIDE, now - 1_800_000, 1800, measuresEditable = false)
        rule.setContent { AppTheme {
            CardioEntrySheet(draft, "Log past session", { now }, {}, {}, {}, saveFailed = true)
        } }
        rule.onNodeWithText("Duration").assertDoesNotExist()
        rule.onNodeWithText("Distance (mi)").assertDoesNotExist()
        // #536: save failures moved to the pinned footer and need no scroll.
        rule.onNodeWithText("Couldn't save the session.").assertIsDisplayed()
    }

    @Test fun `locked measures use elapsed completion for Save and Ends after now`() {
        val draft = CardioEntryDraft(CardioActivity.ROAD_RUN, now - 1_800_000, 1800, measuresEditable = false)
        var wallClock by mutableStateOf(now)
        rule.setContent { AppTheme {
            CardioEntrySheet(draft, "Edit session", { wallClock }, {}, {}, {},
                startEditable = false, completedAt = now + 1_800_000)
        } }
        rule.onNodeWithText("Duration").assertDoesNotExist()
        rule.onNodeWithText("Save").assertIsNotEnabled()
        // #536: locked History starts show the formatted elapsed end beside Start time.
        rule.onNodeWithText(endError(now + 1_800_000)).assertIsDisplayed()
        rule.runOnIdle { wallClock += 1_800_000 }
        rule.onNodeWithText("Save").assertIsEnabled()
        // #536: the formatted end-time reason clears when completion is no longer in the future.
        rule.onNodeWithText(endError(now + 1_800_000)).assertDoesNotExist()
    }

    @Test fun `a start time collision keeps the entry editable`() {
        val draft = CardioEntryDraft(CardioActivity.ROAD_RUN, now - 2_472_000, 2412, "7100", "Easy")
        rule.setContent { AppTheme {
            DayScreen(workoutSetCardioFixture(), workoutActions(), DayEditUiState(), workoutEditActions(),
                pastCardio = draft, pastCardioSaveFailed = true, pastCardioCollision = true, nowMillis = { now })
        } }
        // #536: collisions moved to the pinned footer and need no scroll.
        rule.onNodeWithText("Start time collision").assertIsDisplayed()
        rule.onNodeWithText("Couldn't save the session.").assertDoesNotExist()
        rule.onNodeWithText("Start time").performScrollTo().assertIsEnabled()
        rule.onNodeWithText("Save").assertIsEnabled()
    }

    @Test fun `saving disables entry fields and duplicate saves until a failure allows editing`() {
        val draft = CardioEntryDraft(CardioActivity.ROAD_RUN, now - 2_472_000, 2412, "7100", "Easy")
        var saving by mutableStateOf(false)
        rule.setContent { AppTheme {
            DayScreen(workoutSetCardioFixture(), workoutActions().copy(onSavePastCardio = { saving = true }),
                DayEditUiState(), workoutEditActions(), pastCardio = draft, pastCardioSaving = saving,
                pastCardioSaveFailed = !saving, nowMillis = { now })
        } }
        rule.onNodeWithText("Save").performClick().assertIsNotEnabled()
        listOf("Activity", "Date", "Start time", "Duration", "Distance (mi)", "Note").forEach {
            rule.onNodeWithText(it).performScrollTo().assertIsNotEnabled()
        }
        listOf("Increase duration", "Decrease duration", "Increase distance", "Decrease distance").forEach {
            rule.onNodeWithContentDescription(it).assertIsNotEnabled()
        }
        rule.onNodeWithText("Cancel").assertDoesNotExist()
        rule.runOnIdle { saving = false }
        rule.onNodeWithText("Note").performScrollTo().assertIsEnabled()
        // #536: save failures moved to the pinned footer and need no scroll.
        rule.onNodeWithText("Couldn't save the session.").assertIsDisplayed()
        rule.onNodeWithText("Save").assertIsEnabled()
    }
    @Test fun `stairs past session and History entry show steps in place of distance`() {
        var steps by mutableStateOf(ConsoleStepsDraft("1200", estimated = true))
        val draft = CardioEntryDraft(CardioActivity.STAIR_CLIMBER, now - 1_500_000, 1500)
        rule.setContent { AppTheme {
            CardioEntrySheet(draft, "Edit cardio session", { now }, {}, {}, {}, startEditable = false,
                consoleSteps = steps, onConsoleSteps = { steps = it })
        } }
        rule.onNodeWithText("Distance (mi)").assertDoesNotExist()
        rule.onNodeWithText("Steps").performScrollTo().performTextReplacement("1300")
        rule.runOnIdle { assertEquals(ConsoleStepsDraft("1300"), steps) }
        rule.onNodeWithText("Estimated").assertDoesNotExist()
        rule.onNodeWithText("Save").assertIsEnabled()
    }

}
