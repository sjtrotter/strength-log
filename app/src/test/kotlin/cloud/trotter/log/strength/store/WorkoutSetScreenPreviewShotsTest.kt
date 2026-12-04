package cloud.trotter.log.strength.store

import cloud.trotter.log.strength.ui.day.workoutMachineFixture
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.assertCountEquals

import androidx.compose.ui.unit.Density
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isRoot
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.click
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.onAllNodes
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onLast
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.unit.dp
import cloud.trotter.log.strength.data.db.entity.Slot
import cloud.trotter.log.strength.ui.day.assertFitsOneLine
import cloud.trotter.log.strength.ui.day.workoutSetTimedRepFixture
import cloud.trotter.log.strength.ui.day.workoutSetTimedRepRunningFixture
import cloud.trotter.log.strength.ui.day.workoutSetCardioFixture
import cloud.trotter.log.strength.ui.day.workoutSetCardioRunningFixture
import cloud.trotter.log.strength.ui.day.workoutSetCardioDistanceFixture
import cloud.trotter.log.strength.ui.day.workoutSetCardioRecoveryFixture
import cloud.trotter.log.strength.ui.day.workoutSetCardioDoneFixture
import cloud.trotter.log.strength.ui.day.workoutSetEmptyFixture
import cloud.trotter.log.strength.ui.day.DayEditUiState
import cloud.trotter.log.strength.ui.day.WorkoutSwapUndo
import cloud.trotter.log.strength.domain.theme.ThemePreference
import cloud.trotter.log.strength.ui.day.OpenSheet
import cloud.trotter.log.strength.ui.day.workoutLiftSheetFixture
import cloud.trotter.log.strength.ui.day.workoutDaySheetFixture
import cloud.trotter.log.strength.ui.day.BenchmarkUi
import cloud.trotter.log.strength.ui.day.HeaderTarget
import cloud.trotter.log.strength.ui.day.HoldEvent
import cloud.trotter.log.strength.ui.day.HoldState
import cloud.trotter.log.strength.ui.day.LiftMarker
import cloud.trotter.log.strength.ui.day.TimedRepEvent
import cloud.trotter.log.strength.ui.day.TimedRepState
import cloud.trotter.log.strength.domain.library.TrackingType
import cloud.trotter.log.strength.domain.model.SetKind
import cloud.trotter.log.strength.domain.standards.TestEvents
import cloud.trotter.log.strength.ui.day.DayUiState
import cloud.trotter.log.strength.ui.day.WorkoutSelection
import cloud.trotter.log.strength.ui.day.WorkoutSetHost
import cloud.trotter.log.strength.ui.day.WorkoutFocus
import cloud.trotter.log.strength.ui.day.WorkoutState
import cloud.trotter.log.strength.ui.day.workoutRest
import cloud.trotter.log.strength.ui.day.workoutSetLoggedFixture
import cloud.trotter.log.strength.ui.day.workoutSetMovedOnFixture
import cloud.trotter.log.strength.ui.day.workoutSetNextLiftFixture
import cloud.trotter.log.strength.ui.day.workoutSetLastSetFixture
import cloud.trotter.log.strength.ui.day.workoutSetSupersetLoggedFixture
import cloud.trotter.log.strength.ui.day.workoutSetSingleFixture
import cloud.trotter.log.strength.ui.day.workoutSetEachSideFixture
import cloud.trotter.log.strength.ui.day.workoutSetSupersetFixture
import cloud.trotter.log.strength.ui.theme.AppTheme
import com.github.takahirom.roborazzi.captureRoboImage
import java.io.File
import java.util.Locale
import java.util.TimeZone
import org.junit.After
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w360dp-h720dp-xxhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class WorkoutSetScreenPreviewShotsTest {
    @get:Rule val rule = createComposeRule()
    private lateinit var originalLocale: Locale
    private lateinit var originalTimeZone: TimeZone

    @Before fun fixLocaleAndTimeZone() {
        originalLocale = Locale.getDefault()
        originalTimeZone = TimeZone.getDefault()
        Locale.setDefault(Locale.US)
        TimeZone.setDefault(TimeZone.getTimeZone("UTC"))
    }

    @After fun restoreLocaleAndTimeZone() {
        Locale.setDefault(originalLocale)
        TimeZone.setDefault(originalTimeZone)
    }

    @Test @Config(qualifiers = "w800dp-h360dp-xxhdpi")
    fun `landscape steady machine card has no editable field`() {
        render("machine-steady-landscape.png", workoutMachineFixture())
        rule.onAllNodes(hasSetTextAction()).assertCountEquals(0)
        rule.onNodeWithText("Start").assertDoesNotExist()
        rule.onNodeWithText("Log treadmill run").assertIsDisplayed()
    }

    @Test @Config(qualifiers = "w800dp-h360dp-xxhdpi")
    fun `landscape interval machine card has no editable field`() {
        render("machine-interval-landscape.png", workoutMachineFixture(intervals = true))
        rule.onAllNodes(hasSetTextAction()).assertCountEquals(0)
        rule.onNodeWithText("Start").assertDoesNotExist()
        rule.onNodeWithText("Log treadmill run").assertIsDisplayed()
        rule.onNodeWithText("1").assertIsDisplayed()
        rule.onNodeWithText("5").assertIsDisplayed()
    }

    @Test fun set() = render("01-set.png", workoutSetSingleFixture())

    @Test fun supersetReady() = render("02-superset-ready.png", workoutSetSupersetFixture())

    @Test fun rest() = render("04-rest.png", workoutSetSingleFixture().copy(
        rest = workoutRest().copy(remainingSeconds = 64, remainingFraction = 64f / 90f),
    ))

    @Test fun completed() {
        val state = workoutSetSingleFixture()
        val card = state.exercises.single()
        render("05-completed.png", state.copy(
            exercises = listOf(card.copy(allDone = true, rows = card.rows.map { it.copy(done = true) },
                summaryLine = "130×5, 165×5, 190×5, 210×3, 235×5, 175×8"),
                card.copy(programExerciseId = 2L, position = 1, exerciseId = "bb_bench", title = "Barbell Bench Press")),
            workout = state.workout?.copy(shown = WorkoutSelection.Shown.Group("exercise:1", true), focus = null, completedView = true),
        ))
    }

    @Test fun allLogged() {
        val state = workoutSetSingleFixture()
        render("06-all-logged.png", state.copy(
            exercises = state.exercises.map { card -> card.copy(allDone = true, rows = card.rows.map { it.copy(done = true) }) },
            workout = WorkoutState(WorkoutSelection.Shown.AllLogged, null, false, null, 0L),
        ))
    }

    @Test fun supersetLight() = render("07-superset-light.png", workoutSetSupersetFixture(), ThemePreference.LIGHT)

    @Test fun supersetCompleted() {
        val state = workoutSetSupersetFixture()
        val card = state.exercises.single()
        render("09-superset-completed.png", state.copy(
            exercises = listOf(card.copy(allDone = true, rows = card.rows.map { row ->
                row.copy(done = true, partner = row.partner?.copy(done = true))
            }), workoutSetSingleFixture().exercises.single().copy(
                programExerciseId = 2L, position = 1, exerciseId = "bb_row", title = "Barbell Row",
            )),
            workout = state.workout?.copy(shown = WorkoutSelection.Shown.Group("exercise:1", true),
                focus = null, completedView = true),
        ))
    }

    @Test fun supersetLargeFont() = render("10-superset-large-font.png", workoutSetSupersetFixture(), fontScale = 2f)

    @Test fun liftSheet() {
        val state = workoutLiftSheetFixture()
        render("11-lift-sheet.png", state.copy(openSheet = OpenSheet("A", OpenSheet.Kind.LIFT, 1L, 0)))
    }

    @Test fun liftSheetPartner() {
        val state = workoutSetSupersetFixture()
        render("12-lift-sheet-partner.png", state.copy(
            openSheet = OpenSheet("A", OpenSheet.Kind.LIFT, 1L, 0, slot = Slot.SS)))
    }

    @Test fun daySheet() {
        val state = workoutDaySheetFixture()
        render("13-day-sheet.png", state.copy(openSheet = OpenSheet("A", OpenSheet.Kind.DAY, 0L, 0)))
    }

    @Test fun liftSheetSkip() {
        val base = workoutSetSupersetFixture()
        val state = base.copy(exercises = base.exercises.map { card -> card.copy(
            isSuperset = false, partnerExerciseId = null, partnerTitle = null, partnerTracking = null,
            rows = card.rows.map { it.copy(partner = null) },
        ) })
        render("14-lift-sheet-skip.png", state.copy(
            openSheet = OpenSheet("A", OpenSheet.Kind.LIFT, 1L, 0)))
    }

    @Test fun daySheetSkipped() {
        val state = workoutDaySheetFixture()
        val skipped = state.exercises.first()
        render("16-day-sheet-skipped.png", state.copy(
            exercises = state.exercises.filterNot { it.programExerciseId == skipped.programExerciseId },
            skippedLifts = listOf(cloud.trotter.log.strength.ui.day.SkippedLift(skipped.programExerciseId, skipped.position, skipped.title)),
            openSheet = OpenSheet("A", OpenSheet.Kind.DAY, 0L, 0)))
    }

    @Test fun afterDrop() {
        val state = workoutSetSupersetFixture()
        val card = state.exercises.single()
        render("15-after-drop.png", state.copy(runOpen = true, runId = "drop-preview",
            exercises = listOf(card.copy(isSuperset = false, partnerExerciseId = null, partnerTitle = null,
                partnerTracking = null, rows = card.rows.map { it.copy(partner = null) })),
            swapUndo = WorkoutSwapUndo("A", "drop-preview", 1L, Slot.MAIN, "cable_row", "db_bench",
                card.partnerTitle.orEmpty(), skippedSlot = Slot.SS)))
    }

    @Test fun timedRepReady() = render("17-timed-rep-ready.png", workoutSetTimedRepFixture())

    @Test fun timedRepRunning() = render("18-timed-rep-running.png", workoutSetTimedRepRunningFixture())

    @Test fun cardioReady() = render("19-cardio-ready.png", workoutSetCardioFixture())

    @Test fun cardioRunningTime() = render("20-cardio-running-time.png", workoutSetCardioRunningFixture())

    @Test fun cardioRunningDistance() = render("21-cardio-running-distance.png", workoutSetCardioDistanceFixture())

    @Test fun cardioRecovery() = render("22-cardio-recovery.png", workoutSetCardioRecoveryFixture())

    @Test fun cardioDone() = render("23-cardio-done.png", workoutSetCardioDoneFixture())

    @Test fun cardioSheet() = render("24-cardio-sheet.png", workoutSetCardioRecoveryFixture().let {
        it.copy(openSheet = OpenSheet("A", OpenSheet.Kind.CARDIO_SETS, 0L, 0))
    })

    @Test fun clockChip() = render("25-clock-chip.png", workoutSetCardioRunningFixture().let {
        it.copy(workout = workoutSetSingleFixture().workout)
    })

    @Test fun cardioSaveFailed() = render("26-cardio-save-failed.png", workoutSetCardioDoneFixture().let { done ->
        val running = requireNotNull(workoutSetCardioRunningFixture().cardio?.run)
        done.copy(cardio = done.cardio?.copy(loggedSeconds = null, loggedSets = emptyList(),
            run = running.copy(wallStart = null, results = listOf(
                cloud.trotter.log.strength.ui.day.SavedCardioResult("FINISHED", 300)), saveFailed = true)),
            workout = done.workout?.copy(shown = WorkoutSelection.Shown.Group("cardio", false), completedView = false))
    })

    @Test fun emptyDay() = render("27-empty-day.png", workoutSetEmptyFixture())

    @Test fun cardioRunningLight() = render("28-cardio-running-light.png", workoutSetCardioRunningFixture(), ThemePreference.LIGHT)

    @Test fun timedRepLargeFont() = render("29-timed-rep-large-font.png", workoutSetTimedRepFixture(), fontScale = 2f)

    @Test fun logged() = render("31-logged.png", workoutSetLoggedFixture(), verify = ::assertNextSetVisibleDuringRest)

    @Test fun tappedEarly() = render("32-tapped-early.png", workoutSetLoggedFixture(), act = {
        rule.onNodeWithTag("workout-action-gate").performTouchInput { click() }
    }, verify = ::assertNextSetVisibleDuringRest)

    @Test fun rated() = render("33-rated.png", workoutSetLoggedFixture(rir = 2), verify = ::assertNextSetVisibleDuringRest)

    @Test fun restOver() = render("34-rest-over.png", workoutSetLoggedFixture(rir = 2, resting = false))

    @Test fun movedOn() = render("35-moved-on.png", workoutSetMovedOnFixture())

    @Test fun nextLift() = render("36-next-lift.png", workoutSetNextLiftFixture())

    @Test fun supersetOneRated() = render("37-superset-one-rated.png", workoutSetSupersetLoggedFixture(2, null))

    @Test fun supersetBothRated() = render("38-superset-both-rated.png", workoutSetSupersetLoggedFixture(2, 1))

    @Test fun loggedLargeFont() = render("39-logged-large-font.png", workoutSetLoggedFixture(), fontScale = 2f)

    @Test fun loggedLight() = render("40-logged-light.png", workoutSetLoggedFixture(), ThemePreference.LIGHT,
        verify = ::assertNextSetVisibleDuringRest)

    @Test fun restOffLogged() = render("41-rest-off-logged.png", workoutSetLoggedFixture(resting = false))

    @Test fun lastSet() = render("42-last-set.png", workoutSetLastSetFixture())

    @Test fun eachSideReady() = eachSideReady("p90-each-side-ready.png", 1f)

    @Test fun eachSideReadyLargeFont() = eachSideReady("p90-each-side-ready-2x.png", 2f)

    @Test @Config(qualifiers = "w360dp-h640dp-xxhdpi")
    fun eachSideReadyShort() = eachSideReady("p91-each-side-ready-short.png", 1f)

    @Test @Config(qualifiers = "w360dp-h640dp-xxhdpi")
    fun eachSideReadyShortLargeFont() = eachSideReady("p91-each-side-ready-short-2x.png", 2f)

    @Test fun eachSideHero() = eachSideHero("p92-each-side-hero.png", 1f)

    @Test fun eachSideHeroLargeFont() = eachSideHero("p92-each-side-hero-2x.png", 2f)

    private fun benchmarkStart(name: String, scale: Float) = render(
        name, benchmarkWindowPreviewState(), fontScale = scale, verify = {
            rule.onNodeWithText("Benchmark").assertIsDisplayed()
            rule.onNodeWithTag("workout-action-filled").assertIsDisplayed().assert(hasText("Start"))
            rule.onNodeWithText("20 reps in 2:00").assertDoesNotExist()
        },
    )

    @Test @Config(qualifiers = "w360dp-h1200dp-xxhdpi")
    fun benchmarkStart() = benchmarkStart("p103-benchmark-start.png", 1f)
    @Test @Config(qualifiers = "w360dp-h1600dp-xxhdpi")
    fun benchmarkStartLargeFont() = benchmarkStart("p104-benchmark-start-2x.png", 2f)

    private fun benchmarkHold(name: String, scale: Float) {
        val base = benchmarkWindowPreviewState()
        val event = TestEvents.get("aft_plank")
        val card = base.exercises.single().copy(title = "Plank", exerciseId = event.exerciseId,
            tracking = TrackingType.TIMED, timedRepDurationSeconds = null,
            headerTarget = HeaderTarget.Prescribed("3 × 3:40"),
            benchmark = BenchmarkUi(event.name, null, event.ceilingSeconds),
            rows = base.exercises.single().rows.map { it.copy(seconds = 220) })
        render(name, base.copy(exercises = listOf(card), executionBusy = true, hold = HoldState(
            HoldEvent("A", 1L, "plank", 0, 220, 1, 1_000L, 1_000L, 1_000L, 1), 192,
        )), fontScale = scale, verify = {
            rule.onNodeWithText("Ceiling 3:40").assertIsDisplayed()
            rule.onNodeWithText("Target 3:40").assertDoesNotExist()
            rule.onNodeWithText("Past target").assertDoesNotExist()
        })
    }

    @Test @Config(qualifiers = "w360dp-h1200dp-xxhdpi")
    fun benchmarkHold() = benchmarkHold("p105-benchmark-hold-ceiling.png", 1f)
    @Test @Config(qualifiers = "w360dp-h1600dp-xxhdpi")
    fun benchmarkHoldLargeFont() = benchmarkHold("p106-benchmark-hold-ceiling-2x.png", 2f)

    private fun benchmarkWindow(name: String, scale: Float) {
        val base = benchmarkWindowPreviewState()
        render(name, base.copy(executionBusy = true, timedRep = TimedRepState(
            TimedRepEvent("A", 1L, "hand_release_pushup", 0, 120, 1_000L, 1_000L, 1), 72,
        )), fontScale = scale, verify = {
            rule.onNodeWithText("1:12").assertIsDisplayed()
            rule.onNodeWithText("20 reps in 2:00").assertDoesNotExist()
        })
    }

    @Test @Config(qualifiers = "w360dp-h1200dp-xxhdpi")
    fun benchmarkWindow() = benchmarkWindow("p107-benchmark-window-running.png", 1f)
    @Test @Config(qualifiers = "w360dp-h1600dp-xxhdpi")
    fun benchmarkWindowLargeFont() = benchmarkWindow("p108-benchmark-window-running-2x.png", 2f)

    private fun eachSideReady(name: String, scale: Float) = render(
        name, workoutSetEachSideFixture(), fontScale = scale, verify = {
            rule.onNodeWithTag("workout-left-and-right").assertExists()
            rule.onNodeWithTag("workout-action-filled").assertIsDisplayed().assert(hasText("Log 10 reps"))
        },
    )

    private fun eachSideHero(name: String, scale: Float) = render(
        name, workoutSetEachSideFixture(split = true), fontScale = scale, verify = {
            rule.onNodeWithText("L 10 · R 8 reps").assertIsDisplayed()
            rule.onNodeWithTag("workout-action-filled").assertIsDisplayed().assert(hasText("Log L 10 · R 8 reps"))
        },
    )

    private fun assertNextSetVisibleDuringRest() {
        val restBounds = rule.onNodeWithTag("workout-rest").assertIsDisplayed().fetchSemanticsNode().boundsInRoot
        for (text in listOf("Next: Set 3 of 6", "190 lb × 5")) {
            val results = mutableListOf<TextLayoutResult>()
            val bounds = rule.onNodeWithText(text, useUnmergedTree = true).assertIsDisplayed()
                .performSemanticsAction(SemanticsActions.GetTextLayoutResult) { it(results) }
                .fetchSemanticsNode().boundsInRoot
            results.single().assertFitsOneLine(text, bounds)
            assertTrue("$text must be fully visible during rest", bounds.height + 1f >= results.single().size.height)
            assertTrue(bounds.bottom <= restBounds.top)
        }
        rule.onNodeWithTag("workout-action-tonal").assertIsDisplayed().assertHeightIsAtLeast(64.dp)
        rule.onNodeWithText("End rest").assertIsDisplayed()
    }

    private fun render(
        name: String, state: DayUiState, theme: ThemePreference = ThemePreference.DARK, fontScale: Float? = null,
        dayEditState: DayEditUiState = DayEditUiState(), act: () -> Unit = {}, verify: () -> Unit = {},
    ) {
        rule.setContent {
            val density = LocalDensity.current
            CompositionLocalProvider(LocalDensity provides Density(density.density, fontScale ?: density.fontScale)) {
                AppTheme(preference = theme) {
                    WorkoutSetHost(state, dayEditState = dayEditState, nowMillis = { rule.mainClock.currentTime })
                }
            }
        }
        act()
        rule.mainClock.advanceTimeBy(4_000)
        rule.waitForIdle()
        verify()
        val root = rule.onAllNodes(isRoot()).onLast()
        root.assertExists()
        if (System.getProperty("roborazzi.test.record") == "true") {
            val file = File(System.getProperty("previewShots.dir"), name)
            file.parentFile.mkdirs()
            root.captureRoboImage(file)
        }
    }
}

internal fun benchmarkWindowPreviewState(): DayUiState {
    val base = workoutSetTimedRepFixture()
    val event = TestEvents.get("aft_hrp")
    val card = base.exercises.single().copy(
        title = "Hand-Release Push-Up", exerciseId = event.exerciseId,
        headerTarget = HeaderTarget.Prescribed("2:00"), timedRepDurationSeconds = 120, timedRepAim = null,
        marker = LiftMarker.BENCHMARK, benchmark = BenchmarkUi(event.name, 120, null),
        workingHeading = event.name, focusIndex = 0,
        rows = base.exercises.single().rows.take(1).map { it.copy(reps = 0, kind = SetKind.WORK) },
    )
    return base.copy(runOpen = true, runId = "benchmark-preview", exercises = listOf(card),
        workout = base.workout?.copy(focus = WorkoutFocus(1L, Slot.MAIN, 0)))
}
