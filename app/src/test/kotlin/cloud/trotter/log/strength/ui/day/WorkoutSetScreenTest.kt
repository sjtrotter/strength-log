package cloud.trotter.log.strength.ui.day

import cloud.trotter.log.strength.data.SpacingReason
import cloud.trotter.log.strength.domain.progression.SprintDose

import cloud.trotter.log.strength.ui.components.LocalDistanceUnit
import android.accessibilityservice.AccessibilityServiceInfo
import android.content.Context
import android.view.View
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityManager
import androidx.activity.ComponentDialog
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertContentDescriptionEquals
import androidx.compose.ui.test.assertHasClickAction
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertWidthIsAtLeast
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertIsNotSelected
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isDialog
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onAllNodes
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.click
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextReplacement
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.test.core.app.ApplicationProvider
import cloud.trotter.log.strength.data.RunSetCounts
import cloud.trotter.log.strength.data.catalog.ExerciseCatalog
import cloud.trotter.log.strength.data.db.entity.Slot
import cloud.trotter.log.strength.data.serialization.CardioBlockJson
import cloud.trotter.log.strength.domain.library.TrackingType
import cloud.trotter.log.strength.domain.model.CardioActivity
import cloud.trotter.log.strength.domain.model.CardioBlock
import cloud.trotter.log.strength.domain.model.CardioRole
import cloud.trotter.log.strength.domain.model.CardioSetSpec
import cloud.trotter.log.strength.domain.model.DistanceSource
import cloud.trotter.log.strength.domain.model.LoggedSet
import cloud.trotter.log.strength.domain.model.Measure
import cloud.trotter.log.strength.domain.model.SetKind
import cloud.trotter.log.strength.domain.model.SideResult
import cloud.trotter.log.strength.domain.model.Sides
import cloud.trotter.log.strength.domain.standards.SetFormatter
import cloud.trotter.log.strength.domain.progression.Effort
import cloud.trotter.log.strength.domain.units.WeightUnit
import cloud.trotter.log.strength.domain.units.DistanceUnit
import cloud.trotter.log.strength.ui.theme.AppTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadows.ShadowDialog

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w411dp-h891dp")
class WorkoutSetScreenTest {
    @Test fun `recovery before timed work says the next interval starts on its own`() {
        val initial = workoutSetCardioRunningFixture()
        val current = requireNotNull(initial.cardio)
        val original = requireNotNull(current.run)
        val recovery = CardioSetSpec(CardioRole.RECOVERY, Measure.Time(90))
        val timed = CardioSetSpec(CardioRole.WORK, Measure.Time(60))
        val block = CardioBlock(CardioActivity.ROAD_RUN, listOf(recovery, timed))
        var state by mutableStateOf(initial.copy(cardio = current.copy(block = block,
            run = original.copy(blockJson = CardioBlockJson.encode(block), results = emptyList()), stepSecondsLeft = 40)))
        rule.setContent { AppTheme { WorkoutSetHost(state) } }
        rule.onNodeWithText("The next interval starts on its own.").assertIsDisplayed()
        rule.runOnIdle {
            val distance = block.copy(sets = listOf(recovery, timed.copy(end = Measure.Distance(400))))
            state = state.copy(cardio = current.copy(block = distance,
                run = original.copy(blockJson = CardioBlockJson.encode(distance), results = emptyList()), stepSecondsLeft = 40))
        }
        rule.onNodeWithText("The next interval starts on its own.").assertDoesNotExist()
    }

    @Test fun `a sprint rep offers the beep timer typed time and start protocols`() {
        val base = sprintRepFixture()
        val run = requireNotNull(base.cardio?.run)
        val arms = mutableListOf<CardioSetAction>()
        val entries = mutableListOf<CardioSetAction>()
        val reached = mutableListOf<CardioSetAction>()
        val stops = mutableListOf<CardioSetAction>()
        val protocols = mutableListOf<String>()
        show(base, workoutActions().copy(onArmSprintTimer = { arms += it }, onOpenSprintTime = { entries += it },
            onReachCardioTarget = { reached += it }, onStopCardio = { stops += it }, onSprintProtocol = { protocols += it }))
        rule.onNodeWithTag("workout-hero").assert(hasText("60 m"))
        rule.onNodeWithText("to 60 m").assertDoesNotExist()
        rule.onNodeWithTag("workout-action-filled").assert(hasText("Start on the beep"))
        rule.onNodeWithText("Stop").assertDoesNotExist()
        rule.onNodeWithText("Elapsed").assertDoesNotExist()
        rule.onNodeWithText("Start on the beep").assertIsDisplayed().performClick()
        rule.onNodeWithText("Reached 60 m").performScrollTo().performClick()
        rule.onNodeWithText("Enter time").performScrollTo().performClick()
        rule.onNodeWithText("End rep").performScrollTo().performClick()
        rule.onNodeWithText("Standing").performScrollTo().performClick()
        assertEquals(listOf(run.action()), arms)
        assertEquals(listOf(run.action()), entries)
        assertEquals(listOf(run.action()), reached)
        assertEquals(listOf(run.action()), stops)
        assertEquals(listOf("STANDING"), protocols)
    }

    @Test fun `a forty yard sprint shows the target only while the hero shows the timer`() {
        val state = mutableStateOf(sprintRepFixture(metres = 37))
        rule.setContent { AppTheme {
            CompositionLocalProvider(LocalSprintElapsedMillis provides { 10_000L }) { WorkoutSetHost(state.value) }
        } }
        rule.onNodeWithTag("workout-hero").assert(hasText("40 yd"))
        rule.onNodeWithText("to 40 yd").assertDoesNotExist()
        rule.runOnIdle { state.value = sprintRepFixture(5_480L, metres = 37) }
        rule.onNodeWithText("4.52").assertExists()
        rule.onNodeWithText("to 40 yd").performScrollTo().assertIsDisplayed()
    }

    @Test fun `an armed sprint rep shows a countdown and Stop`() {
        rule.setContent { AppTheme {
            CompositionLocalProvider(LocalSprintElapsedMillis provides { 10_000L }) {
                WorkoutSetHost(sprintRepFixture(13_000L))
            }
        } }
        rule.onNodeWithText("Beep in 3").assertExists()
        rule.onNodeWithText("Stop").assertExists()
        // PR 7f: armed controls also assert that End rep is absent.
        rule.onNodeWithText("End rep").assertDoesNotExist()
    }

    @Test fun `the armed countdown never outlives the beep`() {
        rule.mainClock.autoAdvance = false
        val beep = 100L
        rule.setContent { AppTheme {
            CompositionLocalProvider(LocalSprintElapsedMillis provides { rule.mainClock.currentTime }) {
                WorkoutSetHost(sprintRepFixture(beep))
            }
        } }
        rule.onNodeWithText("Beep in 1").assertExists()
        rule.mainClock.advanceTimeBy(beep - rule.mainClock.currentTime, ignoreFrameDuration = true)
        rule.mainClock.advanceTimeByFrame()
        rule.onNodeWithText("Beep in 1").assertDoesNotExist()
        rule.onNode(SemanticsMatcher("running hundredths") {
            it.config.getOrNull(SemanticsProperties.Text)?.any { text -> text.text.matches(Regex("0\\.\\d{2}")) } == true
        }).assertExists()
        rule.onNodeWithText("Stop").assertExists()
        rule.onNodeWithText("End rep").assertDoesNotExist()
    }

    @Test fun `a running sprint rep shows hundredths and Stop`() {
        rule.setContent { AppTheme {
            CompositionLocalProvider(LocalSprintElapsedMillis provides { 10_000L }) {
                WorkoutSetHost(sprintRepFixture(5_480L))
            }
        } }
        rule.onNodeWithText("4.52").assertExists()
        rule.onNodeWithText("to 60 m").performScrollTo().assertIsDisplayed()
        rule.onNodeWithText("Stop").assertExists()
        rule.onNodeWithText("Start on the beep").assertDoesNotExist()
    }

    @Test fun `sprint recovery shows the previous rep time and phone note`() {
        show(sprintRepFixture(recovery = true))
        rule.onNodeWithText("4.52 (Phone-timed)").performScrollTo().assertIsDisplayed()
        rule.onNodeWithText("Approximate beep-to-tap time; compare only with your phone-timed runs using the same setup.")
            .performScrollTo().assertIsDisplayed()
        rule.onNodeWithText("Start on the beep").assertDoesNotExist()
    }

    @Test @Config(fontScale = 2f)
    fun largeFontSprintTimerControls() {
        val state = mutableStateOf(sprintRepFixture())
        rule.setContent { AppTheme {
            CompositionLocalProvider(LocalSprintElapsedMillis provides { 10_000L }) { WorkoutSetHost(state.value) }
        } }
        rule.onNodeWithText("Start on the beep").assertIsDisplayed().assertHeightIsAtLeast(56.dp)
        rule.runOnIdle { state.value = sprintRepFixture(15_000L) }
        rule.onNodeWithText("Stop").assertIsDisplayed().assertHeightIsAtLeast(56.dp)
    }

    @Test fun markersStayInTheirCompactCardsBeforeAndAfterStart() {
        val base = workoutSetSupersetFixture()
        var state by mutableStateOf(base.copy(beforeStart = true,
            exercises = base.exercises.map { it.copy(marker = LiftMarker.ESTIMATE, partnerMarker = LiftMarker.LIGHTER_TODAY) }))
        rule.setContent { AppTheme { WorkoutSetHost(state) } }
        val cards = rule.onAllNodesWithTag("workout-set-card")
        for ((index, marker) in listOf("Estimate", "Lighter today").withIndex()) {
            val bounds = rule.onNodeWithText(marker).assertIsDisplayed().fetchSemanticsNode().boundsInRoot
            val card = cards[index].fetchSemanticsNode().boundsInRoot
            assertTrue(card.contains(bounds.topLeft) && card.contains(bounds.bottomRight))
        }
        rule.runOnIdle { state = state.copy(beforeStart = false,
            workout = state.workout?.copy(focus = WorkoutFocus(1L, Slot.SS, 1))) }
        for ((index, marker) in listOf("Estimate", "Lighter today").withIndex()) {
            val bounds = rule.onNodeWithText(marker).assertIsDisplayed().fetchSemanticsNode().boundsInRoot
            val card = cards[index].fetchSemanticsNode().boundsInRoot
            assertTrue(card.contains(bounds.topLeft) && card.contains(bounds.bottomRight))
        }
    }

    @Test fun markersFollowTheSingleLiftBeforeAndAfterStart() {
        val base = workoutSetSingleFixture()
        var state by mutableStateOf(base.copy(beforeStart = true,
            exercises = base.exercises.map { it.copy(marker = LiftMarker.AFTER_BREAK) }))
        rule.setContent { AppTheme { WorkoutSetHost(state) } }
        rule.onNodeWithText("After a break").assertIsDisplayed()
        rule.runOnIdle { state = state.copy(beforeStart = false) }
        rule.onNodeWithText("After a break").assertIsDisplayed()
    }

    @Test fun loggedWorkingSetOffersFourUnselectedEffortWords() {
        var picked: List<Any?>? = null
        show(workoutSetLoggedFixture(), workoutActions().copy(
            onSetEffort = { id, slot, index, effort -> picked = listOf(id, slot, index, effort) },
        ))
        rule.onNodeWithText("Effort").assertIsDisplayed()
        for ((effort, word) in Effort.entries.zip(listOf("Easy", "Good", "Hard", "Max"))) {
            rule.onNodeWithTag("workout-effort-${effort.name}").assert(hasText(word)).assertIsNotSelected()
        }
        rule.onNodeWithTag("workout-effort-EASY").performClick()
        rule.runOnIdle { assertEquals(listOf(1L, Slot.MAIN, 1, Effort.EASY), picked) }
    }

    @Test fun selectedEffortCanBeCleared() {
        var picked: List<Any?>? = null
        show(workoutSetLoggedFixture(rir = 4), workoutActions().copy(
            onSetEffort = { id, slot, index, effort -> picked = listOf(id, slot, index, effort) },
        ))
        rule.onNodeWithTag("workout-effort-EASY").assertIsSelected().performClick()
        rule.runOnIdle { assertEquals(listOf(1L, Slot.MAIN, 1, null), picked) }
    }

    @Test
    @Config(qualifiers = "w360dp-h720dp-xxhdpi")
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    fun loggedEffortWordsFitAtFontScaleTwoWithPinnedAction() {
        rule.setContent {
            val density = LocalDensity.current
            CompositionLocalProvider(LocalDensity provides Density(density.density, 2f)) {
                AppTheme { WorkoutSetHost(workoutSetLoggedFixture()) }
            }
        }
        val actionBounds = rule.onNodeWithTag("workout-action-tonal").assertIsDisplayed()
            .assertHeightIsAtLeast(64.dp).fetchSemanticsNode().boundsInRoot
        rule.onNodeWithTag("workout-effort-row").performScrollTo().assertIsDisplayed()
        val labelBounds = rule.onNodeWithText("Effort").assertIsDisplayed().fetchSemanticsNode().boundsInRoot
        for ((effort, word) in Effort.entries.zip(listOf("Easy", "Good", "Hard", "Max"))) {
            rule.onNodeWithTag("workout-effort-${effort.name}").assertIsDisplayed().assertIsNotSelected()
            val results = mutableListOf<TextLayoutResult>()
            val bounds = rule.onNodeWithText(word, useUnmergedTree = true).assertIsDisplayed()
                .performSemanticsAction(SemanticsActions.GetTextLayoutResult) { it(results) }
                .fetchSemanticsNode().boundsInRoot
            val layout = results.single()
            assertEquals(word, layout.layoutInput.text.text)
            layout.assertFitsOneLine(word, bounds)
            assertTrue("$word must show its full line height", bounds.height + 1f >= layout.getLineBottom(0) - layout.getLineTop(0))
            assertTrue("$word must show its full text bounds", bounds.height + 1f >= layout.size.height)
            assertTrue(labelBounds.bottom <= bounds.top)
            val cardBounds = rule.onNodeWithTag("workout-set-card").fetchSemanticsNode().boundsInRoot
            assertTrue(bounds.bottom <= cardBounds.bottom)
        }
        val firstRow = rule.onNodeWithTag("workout-effort-EASY").fetchSemanticsNode().boundsInRoot
        val secondRow = rule.onNodeWithTag("workout-effort-HARD").fetchSemanticsNode().boundsInRoot
        assertTrue(secondRow.top >= firstRow.bottom)
        rule.onNodeWithTag("workout-next-card").performScrollTo().assertIsDisplayed()
        rule.onNodeWithText("Next: Set 3 of 6").assertIsDisplayed()
        rule.onNodeWithText("190 lb × 5").assertIsDisplayed()
        assertEquals(actionBounds, rule.onNodeWithTag("workout-action-tonal").assertIsDisplayed().fetchSemanticsNode().boundsInRoot)
    }

    @Test fun effortIsAbsentForRampUndoneAndTimedUndoOffers() {
        val base = workoutSetLoggedFixture()
        val card = base.exercises.single()
        val variants = listOf(
            card.copy(rows = card.rows.map { it.copy(kind = SetKind.RAMP) }),
            card.copy(rows = card.rows.map { it.copy(done = false) }),
            card.copy(tracking = TrackingType.TIMED),
        )
        var state by mutableStateOf(base)
        rule.setContent { AppTheme { WorkoutSetHost(state) } }
        for (variant in variants) {
            val row = variant.rows[1]
            rule.runOnIdle {
                state = base.copy(exercises = listOf(variant), workout = base.workout?.copy(
                    review = base.workout.review?.copy(effortSlots = if (row.done && showsEffort(row.kind, variant.tracking)) listOf(Slot.MAIN) else emptyList(),
                        unrated = emptyList())))
            }
            for (effort in Effort.entries) rule.onNodeWithTag("workout-effort-${effort.name}").assertDoesNotExist()
        }
    }

    @Test
    @Config(qualifiers = "w360dp-h720dp-xxhdpi")
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    fun loggedCardShowsCheckEffortAndNextSet() {
        show(workoutSetLoggedFixture())
        rule.onNodeWithTag("workout-set-card").assertExists()
        rule.onNodeWithTag("workout-set-done", useUnmergedTree = true).assertExists()
        rule.onNodeWithTag("workout-hero", useUnmergedTree = true).assert(hasText("185", substring = true))
        for (effort in Effort.entries) rule.onNodeWithTag("workout-effort-${effort.name}").assertIsNotSelected()
        rule.onNodeWithTag("workout-next-card").assertExists()
        rule.onNodeWithText("Next: Set 3 of 6").assertIsDisplayed()
        rule.onNodeWithText("190 lb × 5").assertIsDisplayed()
        rule.onNodeWithText("Log 190 lb × 5").assertDoesNotExist()
        rule.onNodeWithContentDescription("One fewer rep").assertDoesNotExist()
    }

    @Test fun gatedEndRestIsDisabledAndTapOutlinesTheRow() {
        var continues = 0
        show(workoutSetLoggedFixture(), workoutActions().copy(onContinueWorkout = { continues++ }))
        rule.onNodeWithText("End rest").assertIsNotEnabled().assert(
            SemanticsMatcher.expectValue(SemanticsProperties.StateDescription, "Mark effort first"))
        rule.onNodeWithTag("workout-effort-row").assertExists()
        rule.onNodeWithTag("workout-effort-row-highlighted").assertDoesNotExist()
        rule.onNodeWithText("End rest").performTouchInput { click() }
        rule.onNodeWithTag("workout-effort-row-highlighted").assertExists()
        rule.onNodeWithText("Mark effort first").assertDoesNotExist()
        rule.runOnIdle { assertEquals(0, continues) }
    }

    @Test fun ratedEndRestEndsRestOnce() {
        var continues = 0
        show(workoutSetLoggedFixture(rir = 2), workoutActions().copy(onContinueWorkout = { continues++ }))
        rule.onNodeWithTag("workout-effort-GOOD").assertIsSelected()
        val action = rule.onNodeWithTag("workout-action-tonal").assert(hasText("End rest")).assertIsEnabled()
        action.performTouchInput { click() }
        action.performTouchInput { click() }
        rule.onNodeWithTag("workout-effort-row-highlighted").assertDoesNotExist()
        rule.runOnIdle { assertEquals(1, continues) }
    }

    @Test fun gatedReviewOmitsTheRunningTimerBlockedReason() {
        show(workoutSetLoggedFixture().copy(timedRep = workoutSetTimedRepRunningFixture().timedRep))
        rule.onNodeWithText("End rest").assertIsNotEnabled()
        rule.onNodeWithTag("workout-effort-row").assertExists()
        rule.onNodeWithText("Stop the timer to continue.").assertDoesNotExist()
    }

    @Test fun restOverReadsNextSetFilled() {
        show(workoutSetLoggedFixture(rir = 2, resting = false))
        rule.onNodeWithTag("workout-action-filled").assert(hasText("Next set")).assertIsEnabled()
        rule.onNodeWithTag("workout-rest").assertDoesNotExist()
    }

    @Test fun restOffNextSetWaitsForEffort() {
        show(workoutSetLoggedFixture(resting = false))
        rule.onNodeWithText("Next set").assertIsNotEnabled()
    }

    @Test fun nextCardNamesTheNextLift() {
        show(workoutSetNextLiftFixture())
        rule.onNodeWithText("Next: Romanian Deadlift").assertIsDisplayed()
        rule.onNodeWithText("205 lb × 6").assertIsDisplayed()
    }

    @Test fun lastSetFinishWaitsForEffort() {
        var state by mutableStateOf(workoutSetLastSetFixture())
        var finishes = 0
        rule.setContent { AppTheme { WorkoutSetHost(state, workoutActions().copy(onDone = { finishes++ })) } }
        rule.onNodeWithText("Finish day A").assertIsNotEnabled()
        rule.runOnIdle { state = workoutSetLastSetFixture(rir = 2) }
        rule.onNodeWithText("Finish day A").assertIsEnabled().performClick()
        rule.runOnIdle { assertEquals(1, finishes) }
    }

    @Test fun supersetReviewOutlinesOnlyTheUnratedLift() {
        var state by mutableStateOf(workoutSetSupersetLoggedFixture(mainRir = 2, partnerRir = null))
        rule.setContent { AppTheme { WorkoutSetHost(state) } }
        rule.onNodeWithText("Next: Round 3 of 3").assertIsDisplayed()
        rule.onNodeWithTag("workout-action-gate").performTouchInput { click() }
        rule.onNodeWithTag("workout-effort-ss-row-highlighted").assertExists()
        rule.onNodeWithTag("workout-effort-row-highlighted").assertDoesNotExist()
        rule.runOnIdle { state = workoutSetSupersetLoggedFixture(mainRir = 2, partnerRir = 1) }
        rule.onNodeWithTag("workout-effort-ss-row-highlighted").assertDoesNotExist()
        rule.onNodeWithTag("workout-action-tonal").assertIsEnabled()
    }

    @Test fun movedOnSetShowsInSnackbarWithUndo() {
        var state by mutableStateOf(workoutSetMovedOnFixture())
        var undos = 0
        rule.setContent { AppTheme { WorkoutSetHost(state, workoutActions().copy(onUndoLastLog = { undos++ })) } }
        rule.onNodeWithText("✓ Set 2 · 185 × 5 · Good").assertIsDisplayed()
        rule.onNodeWithText("Undo").performClick()
        rule.runOnIdle { assertEquals(1, undos); state = workoutSetLoggedFixture(rir = 2) }
        rule.onNodeWithText("✓ Set 2 · 185 × 5 · Good").assertDoesNotExist()
        rule.onNodeWithText("Undo").assertDoesNotExist()
    }

    @Test fun snackbarTimeoutDismissesWithItsStamp() {
        var stamp: Long? = null
        show(workoutSetMovedOnFixture(), workoutActions().copy(onDismissLogUndo = { stamp = it }))
        rule.onNodeWithText("✓ Set 2 · 185 × 5 · Good").assertIsDisplayed()
        rule.mainClock.advanceTimeBy(11_000L)
        rule.runOnIdle { assertEquals(100_000L, stamp) }
    }

    @Test fun cardioRepeatHasNoChipAndStartedRunsHideOffers() {
        val base = workoutSetCardioFixture()
        var state by mutableStateOf(base.copy(cardio = base.cardio!!.copy(nextTime = CardioNextTime.Repeat)))
        rule.setContent { AppTheme { WorkoutSetHost(state) } }
        rule.onNodeWithText("Repeat").assertIsDisplayed()
        rule.onNodeWithTag("cardio-next-time-offer").assertDoesNotExist()
        rule.runOnIdle {
            val running = workoutSetCardioRunningFixture()
            val cardio = requireNotNull(running.cardio)
            val block = requireNotNull(cardio.block)
            state = running.copy(cardio = cardio.copy(
                nextTime = CardioNextTime.Offer(block, block, false, CardioIncrease.Time(60))))
        }
        rule.onNodeWithText("Repeat").assertDoesNotExist()
        rule.onNodeWithTag("cardio-next-time-offer").assertDoesNotExist()
    }

    @Test
    @Config(fontScale = 2f)
    fun largeFontLadderChipRenders() {
        val base = workoutSetCardioFixture()
        val opening = cloud.trotter.log.strength.domain.progression.RunWalkLadder.block(1, CardioActivity.ROAD_RUN)
        val offered = cloud.trotter.log.strength.domain.progression.RunWalkLadder.block(2, CardioActivity.ROAD_RUN)
        show(base.copy(cardio = base.cardio!!.copy(block = opening,
            nextTime = CardioNextTime.Offer(offered, opening, false, CardioIncrease.Level(2), 1))))
        rule.onNodeWithText("Level 2").assertIsDisplayed()
        rule.onNodeWithTag("cardio-next-time-offer").assertHeightIsAtLeast(48.dp)
    }

    @Test fun `run chips name levels completion rounds and the alternate kind`() {
        val block = requireNotNull(workoutSetCardioFixture().cardio?.block)
        val offer = mutableStateOf(CardioNextTime.Offer(block, block, false, CardioIncrease.Level(2), 1))
        rule.setContent { AppTheme { CardioNextTimeChip(offer.value, {}) } }
        rule.onNodeWithText("Level 2").assertIsDisplayed()
        rule.runOnIdle { offer.value = offer.value.copy(change = CardioIncrease.LadderDone) }
        rule.onNodeWithText("Ladder done").assertIsDisplayed()
        rule.runOnIdle { offer.value = offer.value.copy(change = CardioIncrease.Rounds(1)) }
        rule.onNodeWithText("+1 round").assertIsDisplayed()
        rule.runOnIdle { offer.value = offer.value.copy(change = CardioIncrease.Rounds(2)) }
        rule.onNodeWithText("+2 rounds").assertIsDisplayed()
        rule.runOnIdle { offer.value = offer.value.copy(kind = cloud.trotter.log.strength.domain.progression.RunSession.VO2MAX) }
        rule.onNodeWithText("Intervals").assertIsDisplayed()
    }

    @Test fun cardioOfferChipAppliesAndSelectedChipRestoresOpening() {
        val opening = CardioBlock(CardioActivity.ROAD_RUN, listOf(CardioSetSpec(CardioRole.WORK, Measure.Time(1200))))
        val offered = opening.copy(sets = listOf(CardioSetSpec(CardioRole.WORK, Measure.Time(1260))))
        val offer = CardioNextTime.Offer(offered, opening, false, CardioIncrease.Time(60))
        val base = workoutSetCardioFixture()
        var state by mutableStateOf(base.copy(cardio = base.cardio!!.copy(block = opening, nextTime = offer)))
        var applied: CardioBlock? = null
        rule.setContent { AppTheme { WorkoutSetHost(state, workoutActions().copy(onApplyCardioNextTime = {
            applied = it
            state = state.copy(cardio = state.cardio!!.copy(block = it, nextTime = offer.copy(applied = it == offered)))
        })) } }
        rule.onNodeWithTag("cardio-next-time-offer").assertIsNotSelected()
        rule.onNodeWithText("+1:00").performClick()
        rule.runOnIdle { assertEquals(offered, applied) }
        rule.onNodeWithTag("cardio-next-time-offer").assertIsSelected().performClick()
        rule.runOnIdle { assertEquals(opening, applied) }
    }

    @Test fun cardioDistanceOfferUsesMiles() {
        val opening = CardioBlock(CardioActivity.ROAD_RUN, listOf(CardioSetSpec(CardioRole.WORK, Measure.Distance(4828))))
        val offered = opening.copy(sets = listOf(CardioSetSpec(CardioRole.WORK, Measure.Distance(5069))))
        val base = workoutSetCardioFixture()
        rule.setContent { CompositionLocalProvider(LocalDistanceUnit provides DistanceUnit.MI) { AppTheme {
            WorkoutSetHost(base.copy(cardio = base.cardio!!.copy(block = opening,
                nextTime = CardioNextTime.Offer(offered, opening, false, CardioIncrease.Distance(241)))))
        } } }
        rule.onNodeWithText("+0.15 mi").assertIsDisplayed()
    }

    @Test fun cardioPaceOfferShowsSecondsFaster() {
        val opening = CardioBlock(CardioActivity.ROAD_RUN, listOf(CardioSetSpec(CardioRole.WORK, Measure.Distance(1600), Measure.Time(480))))
        val offered = opening.copy(sets = listOf(CardioSetSpec(CardioRole.WORK, Measure.Distance(1600), Measure.Time(475))))
        val base = workoutSetCardioFixture()
        show(base.copy(cardio = base.cardio!!.copy(block = opening,
            nextTime = CardioNextTime.Offer(offered, opening, false, CardioIncrease.Faster(5)))))
        rule.onNodeWithText("5 s faster").assertIsDisplayed()
    }
    @get:Rule val rule = createComposeRule()

    @Test fun liftNoteOpensTheExistingSheetAndSavesToItsExercise() {
        val base = workoutSetSingleFixture()
        val state = base.copy(exercises = base.exercises.map { it.copy(note = "Seat 4") })
        var saved: Pair<Long, String>? = null
        rule.setContent { AppTheme { WorkoutSetHost(state, workoutActions().copy(
            onSetExerciseNote = { id, text -> saved = id to text },
        )) } }
        rule.onNodeWithText("Seat 4").assertIsDisplayed().performClick()
        rule.onNodeWithText("Note").performTextReplacement("Seat 5")
        rule.onNodeWithText("Save note").performClick()
        rule.runOnIdle { assertEquals(1L to "Seat 5", saved) }
    }

    @Test
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    fun liftNoteIsOneEllipsizedLineAtFontScaleTwoAndDisappearsWhenCleared() {
        val base = workoutSetSingleFixture()
        val note = "Seat 4, handles at shoulder height, feet on the lower platform"
        var state by mutableStateOf(base.copy(exercises = base.exercises.map { it.copy(note = note) }))
        rule.setContent {
            val density = LocalDensity.current
            CompositionLocalProvider(LocalDensity provides Density(density.density, 2f)) {
                AppTheme { WorkoutSetHost(state) }
            }
        }
        val results = mutableListOf<TextLayoutResult>()
        rule.onNodeWithText(note).assertIsDisplayed()
            .performSemanticsAction(SemanticsActions.GetTextLayoutResult) { it(results) }
        assertEquals(1, results.single().lineCount)
        assertTrue(results.single().isLineEllipsized(0))
        rule.runOnIdle { state = base }
        rule.onNodeWithText(note).assertDoesNotExist()
        rule.onNodeWithText("Note").assertDoesNotExist()
    }

    @Test fun supersetPartnerShowsTheSlotsLiftNote() {
        val base = workoutSetSupersetFixture()
        val state = base.copy(exercises = base.exercises.map { it.copy(note = "Seat 4") },
            workout = base.workout?.copy(focus = WorkoutFocus(1L, Slot.SS, 1)))
        rule.setContent { AppTheme { WorkoutSetHost(state) } }
        rule.onNodeWithText("Seat 4").assertIsDisplayed().performClick()
        rule.onNodeWithText("6 / 120").assertExists()
    }

    @Test fun plateLineFollowsTheShownRampRatherThanTheFirstUndoneSet() {
        val base = workoutSetSingleFixture()
        val weights = listOf(130.0, 165.0, 190.0, 210.0)
        val card = base.exercises.single().copy(rows = weights.mapIndexed { index, weight ->
            SetRowState(index, "R${index + 1}", false, weight, 5, false, kind = SetKind.RAMP, rampIndex = index + 1)
        })
        var state by mutableStateOf(base.copy(exercises = listOf(card),
            workout = base.workout?.copy(focus = WorkoutFocus(1L, Slot.MAIN, 1))))
        rule.setContent { AppTheme { WorkoutSetHost(state) } }
        rule.onNodeWithText("45 + 10 + 5 lb a side").assertIsDisplayed()
        rule.onNodeWithText("25 + 10 + 5 + 2.5 lb a side").assertDoesNotExist()
        rule.runOnIdle { state = state.copy(workout = state.workout?.copy(focus = WorkoutFocus(1L, Slot.MAIN, 3))) }
        rule.onNodeWithText("45 + 25 + 10 + 2.5 lb a side").assertIsDisplayed()
    }

    @Test fun plateMeasurementsUseTheUnitAndKeepTheEmptyBar() {
        val base = workoutSetSingleFixture()
        var state by mutableStateOf(base.copy(exercises = base.exercises.map {
            it.copy(rows = listOf(SetRowState(0, "1", false, 135.0, 5, false)))
        }, workout = base.workout?.copy(focus = WorkoutFocus(1L, Slot.MAIN, 0))))
        rule.setContent { AppTheme { WorkoutSetHost(state) } }
        rule.onNodeWithText("45 lb a side").assertIsDisplayed()
        rule.onNodeWithText("Log 135 lb × 5").assertIsEnabled()
        rule.runOnIdle { state = state.copy(exercises = state.exercises.map { card ->
            card.copy(rows = card.rows.map { it.copy(weightDisplay = 45.0) })
        }) }
        rule.onNodeWithText("Empty bar").assertIsDisplayed()
        rule.runOnIdle { state = state.copy(unit = WeightUnit.KG, exercises = state.exercises.map { card ->
            card.copy(rows = card.rows.map { it.copy(weightDisplay = 102.5, reps = 12) })
        }) }
        rule.onNodeWithText("25 + 15 + 1.25 kg a side").assertIsDisplayed()
        rule.onNodeWithText("Log 102.5 kg × 12").assertIsEnabled()
        rule.runOnIdle { state = state.copy(exercises = state.exercises.map { it.copy(tracking = TrackingType.TIMED) }) }
        rule.onNodeWithText("25 + 15 + 1.25 kg a side").assertDoesNotExist()
    }

    @Test
    @Config(qualifiers = "w320dp-h891dp")
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    fun longestLogLabelFitsAtFontScaleTwoWithoutEllipsis() {
        val base = workoutSetSingleFixture()
        val state = base.copy(unit = WeightUnit.KG, exercises = base.exercises.map { card ->
            card.copy(rows = card.rows.map { it.copy(weightDisplay = 102.5, reps = 12) })
        })
        rule.setContent {
            val density = LocalDensity.current
            CompositionLocalProvider(LocalDensity provides Density(density.density, 2f)) {
                AppTheme { WorkoutSetHost(state) }
            }
        }
        val label = "Log 102.5 kg × 12"
        val results = mutableListOf<TextLayoutResult>()
        rule.onNodeWithText(label).assertIsDisplayed()
            .performSemanticsAction(SemanticsActions.GetTextLayoutResult) { it(results) }
        val layout = results.single()
        assertEquals(label, layout.layoutInput.text.text)
        assertFalse(layout.hasVisualOverflow)
        repeat(layout.lineCount) { assertFalse(layout.isLineEllipsized(it)) }
        rule.onNodeWithTag("workout-action-filled").assertHeightIsAtLeast(64.dp)
    }

    @Test
    @Config(qualifiers = "w320dp-h891dp")
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    fun longNextLabelWrapsFullyAtFontScaleTwo() {
        val base = workoutSetSingleFixture()
        val completed = base.exercises.single().copy(allDone = true, rows = base.exercises.single().rows.map { it.copy(done = true) })
        val nextTitle = "Single-Arm Dumbbell Bulgarian Split Squat"
        val state = base.copy(
            exercises = listOf(completed, base.exercises.single().copy(programExerciseId = 2L, title = nextTitle)),
            workout = base.workout?.copy(shown = WorkoutSelection.Shown.Group("exercise:1", true), focus = null, completedView = true),
        )
        rule.setContent {
            val density = LocalDensity.current
            CompositionLocalProvider(LocalDensity provides Density(density.density, 2f)) {
                AppTheme { WorkoutSetHost(state) }
            }
        }
        val label = "Next: $nextTitle"
        val results = mutableListOf<TextLayoutResult>()
        rule.onNodeWithText(label).assertIsDisplayed()
            .performSemanticsAction(SemanticsActions.GetTextLayoutResult) { it(results) }
        val layout = results.single()
        assertEquals(label, layout.layoutInput.text.text)
        assertFalse(layout.hasVisualOverflow)
        repeat(layout.lineCount) { assertFalse(layout.isLineEllipsized(it)) }
        rule.onNodeWithTag("workout-action-filled").assertHeightIsAtLeast(64.dp)
    }

    @Test fun repDecrementHasAccessibleTargetUpdatesLabelAndAllowsImmediateLog() {
        var state by mutableStateOf(workoutSetSingleFixture())
        val decrements = mutableListOf<Triple<Long, String, Int>>()
        var logs = 0
        rule.setContent { AppTheme { WorkoutSetHost(state, workoutActions().copy(
            onDecrementFocusedReps = { id, slot, index ->
                decrements += Triple(id, slot, index)
                state = state.copy(exercises = state.exercises.map { card ->
                    card.copy(rows = card.rows.map { row -> if (row.index == 2) row.copy(reps = row.reps - 1) else row })
                })
            },
            onLogFocusedSet = { logs++ },
        )) } }
        rule.mainClock.autoAdvance = false
        rule.onNodeWithContentDescription("One fewer rep")
            .assertIsDisplayed().assertIsEnabled().assertHasClickAction()
            .assertWidthIsAtLeast(48.dp).assertHeightIsAtLeast(48.dp).performClick()
        // The Log label crossfades; let it settle before reading it.
        rule.mainClock.advanceTimeBy(1_000L)
        rule.onNodeWithText("Log 190 lb × 4").assertExists()
        rule.onNodeWithTag("workout-action-filled").performClick()
        rule.onNodeWithTag("workout-action-filled").performClick()
        rule.runOnIdle {
            assertEquals(listOf(Triple(1L, Slot.MAIN, 2)), decrements)
            assertEquals(1, logs)
        }
    }

    @Test fun repDecrementIsDisabledAtOneRepOrFewer() {
        val base = workoutSetSingleFixture()
        var state by mutableStateOf(base.copy(exercises = base.exercises.map { card ->
            card.copy(rows = card.rows.map { it.copy(reps = 1) })
        }))
        rule.setContent { AppTheme { WorkoutSetHost(state) } }
        rule.onNodeWithContentDescription("One fewer rep").assertIsNotEnabled()
        rule.runOnIdle { state = state.copy(exercises = state.exercises.map { card ->
            card.copy(rows = card.rows.map { it.copy(reps = 0) })
        }) }
        rule.onNodeWithContentDescription("One fewer rep").assertIsNotEnabled()
    }

    @Test fun repDecrementUsesPartnerTrackingAndPendingReps() {
        val base = workoutSetSupersetFixture()
        var state by mutableStateOf(base.copy(exercises = base.exercises.map { card -> card.copy(rows = card.rows.map {
            it.copy(partner = it.partner?.copy(reps = 1))
        }) }))
        val decrements = mutableListOf<Triple<Long, String, Int>>()
        rule.setContent { AppTheme { WorkoutSetHost(state, workoutActions().copy(
            onDecrementFocusedReps = { id, slot, index -> decrements += Triple(id, slot, index) },
        )) } }
        rule.onNodeWithTag("workout-minus-ss").assertIsNotEnabled()
        rule.onNodeWithTag("workout-minus-main").performClick()
        rule.runOnIdle { state = state.copy(exercises = state.exercises.map { card ->
            card.copy(partnerTracking = TrackingType.REPS, rows = card.rows.map {
                it.copy(partner = it.partner?.copy(reps = 2))
            })
        }) }
        rule.onNodeWithTag("workout-minus-ss").assertIsEnabled().performClick()
        rule.runOnIdle {
            assertEquals(listOf(Triple(1L, Slot.MAIN, 1), Triple(1L, Slot.SS, 1)), decrements)
            state = state.copy(exercises = state.exercises.map { it.copy(partnerTracking = TrackingType.TIMED) })
        }
        rule.onNodeWithTag("workout-minus-ss").assertIsNotEnabled()
    }

    @Test fun repDecrementIsAbsentForHoldsTimersCardioAndCompletedViews() {
        val base = workoutSetSingleFixture()
        val hold = base.copy(exercises = base.exercises.map { card ->
            card.copy(tracking = TrackingType.TIMED, rows = card.rows.map { it.copy(seconds = 45) })
        })
        val completed = base.exercises.single().copy(allDone = true, rows = base.exercises.single().rows.map { it.copy(done = true) })
        val next = base.copy(exercises = listOf(completed, completed.copy(programExerciseId = 2L,
            allDone = false, rows = completed.rows.map { it.copy(done = false) })),
            workout = base.workout?.copy(shown = WorkoutSelection.Shown.Group("exercise:1", true), focus = null, completedView = true))
        var state by mutableStateOf(hold)
        rule.setContent { AppTheme { WorkoutSetHost(state) } }
        val excluded = listOf(hold, workoutSetTimedRepFixture(), workoutSetTimedRepRunningFixture(),
            workoutSetTimedRepRunningFixture(awaiting = true), workoutSetCardioFixture(), workoutSetCardioRunningFixture(),
            next, base.copy(exercises = listOf(completed),
                workout = WorkoutState(WorkoutSelection.Shown.AllLogged, null, false, null, 0L)))
        excluded.forEach { excludedState ->
            rule.runOnIdle { state = excludedState }
            rule.onNodeWithContentDescription("One fewer rep").assertDoesNotExist()
        }
    }

    @Test fun singleLiftShowsSetAndPlatesAndGuardsDoubleTaps() {
        var logs = 0
        show(workoutSetSingleFixture(), workoutActions().copy(onLogFocusedSet = { logs++ }))
        rule.onNodeWithText("Barbell Back Squat").assertIsDisplayed()
        rule.onNodeWithText("Set 3 of 6 (R3)").assertIsDisplayed()
        rule.onNodeWithText("45 + 25 + 2.5 lb a side").assertIsDisplayed()
        rule.mainClock.autoAdvance = false
        val log = rule.onNodeWithText("Log 190 lb × 5").assertIsEnabled()
        log.performClick()
        log.performClick()
        rule.runOnIdle { assertEquals(1, logs) }
        // Each injected click also advances the test clock, so stay clear of the 600 ms edge.
        rule.mainClock.advanceTimeBy(300)
        log.performClick()
        rule.runOnIdle { assertEquals(1, logs) }
        rule.mainClock.advanceTimeBy(700)
        log.performClick()
        rule.runOnIdle { assertEquals(2, logs) }
    }

    @Test fun roundSnackbarShowsBothSummariesWithoutEffort() {
        val base = workoutSetSupersetFixture()
        val main = LoggedSet(80.0, 10, SetKind.WORK, done = true, rir = 2, completedAtMillis = 100L)
        val ss = LoggedSet(120.0, 10, SetKind.WORK, done = true, rir = 1, completedAtMillis = 100L)
        val offer = UndoOffer(1L, Slot.MAIN, 1, "DB Bench Press", main, TrackingType.WEIGHTED, WeightUnit.LB, ss)
        show(base.copy(workout = base.workout?.copy(undo = offer)))
        val summaries = listOf(main, ss).map {
            SetFormatter.summary(TrackingType.WEIGHTED, it.weightLb, it.reps, it.seconds, WeightUnit.LB, spaced = true).trim()
        }
        rule.onNodeWithText("✓ Round 2 · ${summaries[0]} · ${summaries[1]}").assertIsDisplayed()
        rule.onNodeWithText("Undo").assertIsDisplayed().assertIsEnabled()
    }

    @Test fun `round snackbar shows and speaks MAIN sides when either slot logs last`() {
        val base = workoutSetSupersetFixture()
        val main = LoggedSet(80.0, 8, SetKind.WORK, done = true, completedAtMillis = 100L,
            sides = Sides(SideResult(80.0, 10, 0), SideResult(80.0, 8, 0)))
        val ss = LoggedSet(120.0, 10, SetKind.WORK, done = true, completedAtMillis = 100L)
        val offer = UndoOffer(1L, Slot.MAIN, 1, "DB Bench Press", main, TrackingType.WEIGHTED, WeightUnit.LB, ss)
        var current by mutableStateOf(base.copy(workout = base.workout?.copy(undo = offer)))
        rule.setContent { AppTheme { WorkoutSetHost(current, workoutActions()) } }
        fun assertRound() {
            rule.onNodeWithText("✓ Round 2 · 80 lb × L 10 · R 8 · 120 × 10").assertIsDisplayed()
            rule.onNodeWithContentDescription("✓ Round 2 · left 80 pounds for 10 reps, right 80 pounds for 8 reps · 120 × 10").assertExists()
            rule.onNodeWithText("Undo").assertIsDisplayed().assertIsEnabled()
        }
        assertRound()
        rule.runOnIdle { current = base.copy(workout = base.workout?.copy(
            undo = offer.copy(slot = Slot.SS, set = ss, partnerSet = main))) }
        assertRound()
    }

    @Test fun `round snackbar shows and speaks sides in both halves`() {
        val base = workoutSetSupersetFixture()
        val main = LoggedSet(80.0, 8, SetKind.WORK, done = true, completedAtMillis = 100L,
            sides = Sides(SideResult(80.0, 10, 0), SideResult(80.0, 8, 0)))
        val ss = LoggedSet(120.0, 9, SetKind.WORK, done = true, completedAtMillis = 100L,
            sides = Sides(SideResult(120.0, 9, 0), SideResult(120.0, 10, 0)))
        val offer = UndoOffer(1L, Slot.MAIN, 1, "DB Bench Press", main, TrackingType.WEIGHTED, WeightUnit.LB, ss)
        show(base.copy(workout = base.workout?.copy(undo = offer)))
        rule.onNodeWithText("✓ Round 2 · 80 lb × L 10 · R 8 · 120 lb × L 9 · R 10").assertIsDisplayed()
        rule.onNodeWithContentDescription("✓ Round 2 · left 80 pounds for 10 reps, right 80 pounds for 8 reps · left 120 pounds for 9 reps, right 120 pounds for 10 reps").assertExists()
    }

    @Test fun supersetReadyShowsBothCardsAndOneRoundButton() {
        show(workoutSetSupersetFixture())
        rule.onNodeWithText("Superset, round 2 of 3").assertIsDisplayed()
        val cards = rule.onAllNodesWithTag("workout-set-card").assertCountEquals(2)
        val main = rule.onNodeWithText("DB Bench Press").assertIsDisplayed().fetchSemanticsNode().boundsInRoot
        val ss = rule.onNodeWithText("Seated Cable Row").assertIsDisplayed().fetchSemanticsNode().boundsInRoot
        assertTrue(main.top < ss.top)
        assertTrue(cards[0].fetchSemanticsNode().boundsInRoot.bottom <= cards[1].fetchSemanticsNode().boundsInRoot.top)
        for (tag in listOf("workout-minus-main", "workout-minus-ss")) {
            rule.onNodeWithTag(tag).assertIsDisplayed().assertIsEnabled()
                .assertContentDescriptionEquals("One fewer rep").assertWidthIsAtLeast(48.dp).assertHeightIsAtLeast(48.dp)
        }
        rule.onNodeWithText("Log round 2").assertIsDisplayed().assertIsEnabled()
        rule.onNodeWithTag("workout-all-sets-main").assertIsDisplayed().assertHeightIsAtLeast(48.dp)
        rule.onNodeWithTag("workout-all-sets-ss").assertIsDisplayed().assertHeightIsAtLeast(48.dp)
        rule.onNodeWithTag("workout-partner-card").assertDoesNotExist()
        rule.onNodeWithText("Then rest").assertDoesNotExist()
    }

    @Test fun supersetHeroesOpenTheEditorAndEachAllSetsOpensItsOwnSlot() {
        val opened = mutableListOf<Pair<Long, String>>()
        val edited = mutableListOf<Pair<Long, Int>>()
        show(workoutSetSupersetFixture(), workoutActions().copy(
            onOpenLiftSheet = { id, slot -> opened += id to slot },
            onOpenSetEditor = { id, index -> edited += id to index },
        ))
        val heroes = rule.onAllNodesWithContentDescription("Edit set 2")
        heroes.assertCountEquals(2)
        heroes[0].performClick()
        heroes[1].performClick()
        for ((tag, title) in listOf("workout-all-sets-main" to "DB Bench Press", "workout-all-sets-ss" to "Seated Cable Row")) {
            rule.onNodeWithTag(tag).assertContentDescriptionEquals("All sets, $title")
                .assert(hasAnyAncestor(hasTestTag("workout-set-card"))).performClick()
        }
        rule.runOnIdle {
            assertEquals(listOf(1L to Slot.MAIN, 1L to Slot.SS), opened)
            assertEquals(listOf(1L to 1, 1L to 1), edited)
        }
    }

    @Test fun supersetPartnerOfferStaysInItsCardAndAppliesAndUndoesItsOwnWeight() {
        val base = workoutSetSupersetFixture()
        val offer = NextTime.Offer("+5 lb", false, 125.0, 120.0)
        var state by mutableStateOf(base.copy(
            exercises = base.exercises.map { card -> card.copy(
                nextTime = NextTime.Repeat, partnerNextTime = offer,
                rows = card.rows.map { it.copy(done = true, partner = it.partner?.copy(done = false)) },
            ) },
            workout = base.workout?.copy(focus = WorkoutFocus(1L, Slot.SS, 0)),
        ))
        var written: List<Any>? = null
        var edited: Pair<Long, Int>? = null
        rule.setContent { AppTheme { WorkoutSetHost(state, workoutActions().copy(
            onNextTime = { id, slot, weight -> written = listOf(id, slot, weight) },
            onOpenSetEditor = { id, index -> edited = id to index },
        )) } }
        val chip = rule.onNodeWithTag("next-time-offer-${Slot.SS}")
        val chipBounds = chip.assertIsDisplayed().assertIsNotSelected().fetchSemanticsNode().boundsInRoot
        val hero = rule.onAllNodesWithTag("workout-hero", useUnmergedTree = true)[1].assertIsDisplayed()
            .fetchSemanticsNode().boundsInRoot
        assertTrue(hero.top <= chipBounds.top)
        rule.onNodeWithTag("next-time-offer-${Slot.MAIN}").assertDoesNotExist()
        rule.onAllNodesWithContentDescription("Edit set 1")[1].performClick()
        rule.runOnIdle { assertEquals(1L to 0, edited) }
        chip.performClick()
        rule.runOnIdle {
            assertEquals(listOf(1L, Slot.SS, 125.0), written)
            state = state.copy(exercises = state.exercises.map { it.copy(partnerNextTime = offer.copy(applied = true)) })
        }
        chip.assertIsSelected().performClick()
        rule.runOnIdle { assertEquals(listOf(1L, Slot.SS, 120.0), written) }
    }

    @Test fun supersetReadyShowsDoneMainWithCheckAndNoMinus() {
        val base = workoutSetSupersetFixture()
        show(base.copy(exercises = base.exercises.map { card -> card.copy(rows = card.rows.map {
            if (it.index == 1) it.copy(done = true) else it
        }) }, workout = base.workout?.copy(focus = WorkoutFocus(1L, Slot.SS, 1))))
        rule.onAllNodesWithTag("workout-set-card").assertCountEquals(2)
        rule.onNodeWithText("80 lb × 10").assertIsDisplayed()
        rule.onNodeWithText("120 lb × 10").assertIsDisplayed()
        rule.onNodeWithTag("workout-set-done", useUnmergedTree = true).assertExists()
        rule.onNodeWithTag("workout-minus-main").assertDoesNotExist()
        rule.onNodeWithTag("workout-minus-ss").assertIsEnabled()
        rule.onNodeWithText("Log round 2").assertIsEnabled()
        rule.onNodeWithText("Then rest").assertDoesNotExist()
    }

    @Test fun supersetHalfCompletionKeepsBothCardsInOrder() {
        var state by mutableStateOf(workoutSetSupersetFixture())
        rule.setContent { AppTheme { WorkoutSetHost(state) } }
        val before = rule.onAllNodesWithTag("workout-set-card")[0].fetchSemanticsNode().boundsInRoot
        rule.runOnIdle {
            state = state.copy(exercises = state.exercises.map { card -> card.copy(rows = card.rows.map {
                if (it.index == 1) it.copy(done = true) else it
            }) }, workout = state.workout?.copy(focus = WorkoutFocus(1L, Slot.SS, 1)))
        }
        rule.mainClock.advanceTimeBy(1_000)
        val cards = rule.onAllNodesWithTag("workout-set-card").assertCountEquals(2)
        assertEquals(before.top, cards[0].fetchSemanticsNode().boundsInRoot.top, 0f)
        rule.onNodeWithText("DB Bench Press").assertIsDisplayed()
        rule.onNodeWithText("Seated Cable Row").assertIsDisplayed()
        rule.onNodeWithTag("workout-superset-content")
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.LiveRegion, LiveRegionMode.Polite))
    }

    @Test fun supersetTalkBackTraversesContentThenBandAndLog() {
        var state by mutableStateOf(workoutSetSupersetFixture().copy(rest = workoutRest()))
        rule.setContent { AppTheme { WorkoutSetHost(state) } }
        val content = rule.onNodeWithTag("workout-superset-content").fetchSemanticsNode()
        val actions = rule.onNodeWithTag("workout-superset-actions").fetchSemanticsNode()
        assertTrue(content.config[SemanticsProperties.IsTraversalGroup])
        assertTrue(actions.config[SemanticsProperties.IsTraversalGroup])
        assertTrue(content.config[SemanticsProperties.TraversalIndex] < actions.config[SemanticsProperties.TraversalIndex])
        fun assertOrder(parent: SemanticsNode, vararg nodes: SemanticsNode) {
            fun ids(node: SemanticsNode): List<Int> = listOf(node.id) + node.children.flatMap { ids(it) }
            val expected = nodes.map { it.id }
            assertEquals(expected, ids(parent).filter { it in expected })
        }
        val cards = rule.onAllNodesWithTag("workout-set-card")
        assertOrder(content,
            rule.onNodeWithText("Superset, round 2 of 3").fetchSemanticsNode(),
            cards[0].fetchSemanticsNode(), cards[1].fetchSemanticsNode(),
        )
        assertOrder(actions,
            rule.onNodeWithTag("workout-rest").fetchSemanticsNode(),
            rule.onNode(hasClickAction() and hasAnyAncestor(hasTestTag("workout-rest"))).fetchSemanticsNode(),
            rule.onNodeWithTag("workout-action-tonal").fetchSemanticsNode(),
        )
        rule.runOnIdle { state = state.copy(rest = null) }
        rule.onNodeWithText("Log round 2").assertIsDisplayed()
        val readyActions = rule.onNodeWithTag("workout-superset-actions").fetchSemanticsNode()
        assertOrder(readyActions, rule.onNodeWithTag("workout-action-filled").fetchSemanticsNode())
    }

    @Test fun partnerLoggedFirstShowsRecordedValuesAndMainCanCompleteRound() {
        val base = workoutSetSupersetFixture()
        show(base.copy(exercises = base.exercises.map { card -> card.copy(rows = card.rows.map {
            if (it.index == 1) it.copy(partner = PartnerRowState(115.0, 9, done = true)) else it
        }) }))
        rule.onNodeWithText("115 lb × 9").assertIsDisplayed()
        rule.onNodeWithTag("workout-minus-ss").assertDoesNotExist()
        rule.onNodeWithTag("workout-minus-main").assertIsEnabled()
        rule.onNodeWithTag("workout-set-done", useUnmergedTree = true).assertExists()
        rule.onNodeWithText("Log round 2").assertIsEnabled()
    }



    @Test fun supersetRestShowsNextRoundMainAndNextPartner() {
        val base = workoutSetSupersetFixture()
        show(base.copy(exercises = base.exercises.map { card -> card.copy(rows = card.rows.map {
            if (it.index < 2) it.copy(done = true, partner = it.partner?.copy(done = true)) else it
        }) }, workout = base.workout?.copy(focus = WorkoutFocus(1L, Slot.MAIN, 2)), rest = workoutRest()))
        rule.onNodeWithText("Superset, round 3 of 3").assertIsDisplayed()
        rule.onNodeWithText("DB Bench Press").assertIsDisplayed()
        rule.onNodeWithText("80 lb × 10").assertIsDisplayed()
        rule.onNodeWithText("120 lb × 10").assertIsDisplayed()
        rule.onNodeWithTag("workout-action-tonal").assertIsDisplayed()
        rule.onNodeWithText("Then rest").assertDoesNotExist()
    }

    @Test fun repsOnlyPartnerUsesItsOwnTracking() {
        val state = workoutSetSupersetFixture()
        val card = state.exercises.single().copy(
            partnerTitle = "Pull-Up", partnerTracking = TrackingType.REPS,
            rows = state.exercises.single().rows.map { it.copy(partner = PartnerRowState(0.0, 12)) },
        )
        show(state.copy(exercises = listOf(card)))
        rule.onNodeWithText("Pull-Up").assertIsDisplayed()
        rule.onNodeWithText("12 reps").assertIsDisplayed()
    }

    @Test fun timedPartnerUsesItsOwnTracking() {
        val state = workoutSetSupersetFixture()
        val card = state.exercises.single().copy(
            partnerTitle = "Plank", partnerTracking = TrackingType.TIMED,
            rows = state.exercises.single().rows.map { it.copy(partner = PartnerRowState(0.0, 0, seconds = 45)) },
        )
        show(state.copy(exercises = listOf(card)))
        rule.onNodeWithText("Plank").assertIsDisplayed()
        rule.onNodeWithText("45 s").assertIsDisplayed()
        rule.onNodeWithTag("workout-minus-ss").assertIsNotEnabled()
    }

    @Test fun completedSupersetShowsBothSummariesAndSelectsNext() {
        val base = workoutSetSupersetFixture()
        val completed = base.exercises.single().copy(allDone = true, rows = base.exercises.single().rows.map {
            it.copy(done = true, partner = it.partner?.copy(done = true))
        })
        var next = 0
        show(base.copy(exercises = listOf(completed, workoutSetSingleFixture().exercises.single().copy(
            programExerciseId = 2L, title = "Barbell Row",
        )), workout = base.workout?.copy(shown = WorkoutSelection.Shown.Group("exercise:1", true),
            focus = null, completedView = true)), workoutActions().copy(onNextWorkoutLift = { next++ }))
        rule.onNodeWithText("Done, 3 of 3 rounds").assertIsDisplayed()
        rule.onNodeWithText("DB Bench Press").assertIsDisplayed()
        rule.onNodeWithText("Seated Cable Row").assertIsDisplayed()
        rule.onNodeWithText("80×10, 80×10, 80×10").assertIsDisplayed()
        rule.onNodeWithText("120×10, 120×10, 120×10").assertIsDisplayed()
        rule.onNodeWithTag("workout-hero").assertDoesNotExist()
        rule.onNodeWithTag("workout-partner-card").assertDoesNotExist()
        rule.onNodeWithText("Then rest").assertDoesNotExist()
        rule.onNodeWithText("Next: Barbell Row").performClick()
        rule.runOnIdle { assertEquals(1, next) }
    }

    @Test fun allLoggedSupersetHasNoPartnerCard() {
        val base = workoutSetSupersetFixture()
        show(base.copy(workout = WorkoutState(WorkoutSelection.Shown.AllLogged, null, false, null, 0L)))
        rule.onNodeWithText("All 6 sets logged").assertIsDisplayed()
        rule.onNodeWithTag("workout-partner-card").assertDoesNotExist()
        rule.onNodeWithText("Then rest").assertDoesNotExist()
    }

    @Test fun swappedPartnerShowsItsOwnNumbersInCompactCard() {
        val base = workoutSetSupersetFixture()
        show(base.copy(exercises = base.exercises.map { card -> card.copy(
            partnerTitle = "Barbell Bench Press", partnerExerciseId = "bb_bench",
            rows = card.rows.map { it.copy(partner = it.partner?.copy(weightDisplay = 190.0)) },
        ) }))
        rule.onNodeWithText("Barbell Bench Press").assertIsDisplayed()
        rule.onNodeWithText("190 lb × 10").assertIsDisplayed()
        val plates = rule.onNodeWithText("45 + 25 + 2.5 lb a side").assertIsDisplayed().fetchSemanticsNode().boundsInRoot
        val card = rule.onAllNodesWithTag("workout-set-card")[1].fetchSemanticsNode().boundsInRoot
        assertTrue(card.contains(plates.topLeft) && card.contains(plates.bottomRight))
    }

    @Test fun loadedHoldPartnerShowsCompactSecondsAndDisablesMinus() {
        val state = workoutSetSupersetFixture()
        val card = state.exercises.single().copy(
            partnerTitle = "Weighted Plank", partnerTracking = TrackingType.TIMED,
            rows = state.exercises.single().rows.map { it.copy(partner = PartnerRowState(25.0, 0, seconds = 45)) },
        )
        show(state.copy(exercises = listOf(card)))
        rule.onNodeWithText("Weighted Plank").assertIsDisplayed()
        rule.onNodeWithText("45 s").assertIsDisplayed()
        val weight = rule.onNodeWithText("at 25 lb").assertIsDisplayed().fetchSemanticsNode().boundsInRoot
        val partner = rule.onAllNodesWithTag("workout-set-card")[1].fetchSemanticsNode().boundsInRoot
        assertTrue(partner.contains(weight.topLeft) && partner.contains(weight.bottomRight))
        rule.onNodeWithTag("workout-minus-ss").assertIsNotEnabled()
    }

    @Test fun missingPartnerHasNoEmptyCard() {
        val state = workoutSetSupersetFixture()
        val card = state.exercises.single().copy(rows = state.exercises.single().rows.map { it.copy(partner = null) })
        show(state.copy(exercises = listOf(card)))
        rule.onAllNodesWithTag("workout-set-card").assertCountEquals(1)
        rule.onNodeWithTag("workout-minus-ss").assertDoesNotExist()
    }

    @Test fun authoredDetailReplacesPlates() {
        val state = workoutSetSingleFixture()
        val card = state.exercises.single().copy(headerTarget = HeaderTarget.Prescribed("3 × 12", eachSide = true, resistance = "Red band"))
        show(state.copy(exercises = listOf(card)))
        rule.onNodeWithText("Each side, Red band").assertIsDisplayed()
        rule.onNodeWithText("45 + 25 + 2.5 lb a side").assertDoesNotExist()
    }

    @Test fun compactAuthoredDetailStaysInMainCard() {
        val base = workoutSetSupersetFixture()
        show(base.copy(exercises = base.exercises.map { it.copy(
            headerTarget = HeaderTarget.Prescribed("3 × 12", eachSide = true, resistance = "Red band"),
        ) }))
        val detail = rule.onNodeWithText("Each side, Red band").assertIsDisplayed().fetchSemanticsNode().boundsInRoot
        val cards = rule.onAllNodesWithTag("workout-set-card").assertCountEquals(2)
        val main = cards[0].fetchSemanticsNode().boundsInRoot
        val ss = cards[1].fetchSemanticsNode().boundsInRoot
        assertTrue(main.contains(detail.topLeft) && main.contains(detail.bottomRight))
        assertTrue(detail.bottom <= ss.top)
    }

    @Test fun restWithoutReviewReadsEndRestAndNeverLogs() {
        var adjustment = 0
        var continues = 0
        var logs = 0
        show(workoutSetSingleFixture().copy(rest = workoutRest()), workoutActions().copy(
            onAdjustRest = { adjustment = it }, onContinueWorkout = { continues++ }, onLogFocusedSet = { logs++ },
        ))
        rule.onNodeWithText("Rest").assertIsDisplayed()
        rule.onNodeWithText("+15 s").performClick()
        rule.onNodeWithText("Skip rest").assertDoesNotExist()
        rule.onNodeWithText("Undo").assertDoesNotExist()
        rule.onNodeWithTag("workout-action-tonal").assert(hasText("End rest")).assertIsEnabled().performClick()
        rule.runOnIdle {
            assertEquals(15, adjustment)
            assertEquals(1, continues)
            assertEquals(0, logs)
        }
    }

    @Test fun undoForAnotherLiftCarriesItsCatalogShortName() {
        val state = workoutSetSingleFixture()
        val offer = undo().copy(programExerciseId = 9L, set = LoggedSet(175.0, 8, SetKind.BACKOFF))
        show(state.copy(exercises = state.exercises + state.exercises.single().copy(programExerciseId = 9L),
            workout = state.workout?.copy(undo = offer)))
        rule.onNodeWithText("✓ Squat set 2 · 175 × 8").assertIsDisplayed()
    }

    @Test fun completedViewShowsSummaryAndSelectsNextWithoutLogging() {
        val state = workoutSetSingleFixture()
        val completed = state.exercises.single().copy(
            allDone = true, rows = state.exercises.single().rows.map { it.copy(done = true) },
            summaryLine = "130×5, 165×5, 190×5, 210×3, 235×5, 175×8",
        )
        var nexts = 0
        var logs = 0
        show(state.copy(
            exercises = listOf(completed, completed.copy(programExerciseId = 2L, title = "Barbell Bench Press", allDone = false, rows = completed.rows.map { it.copy(done = false) })),
            workout = state.workout?.copy(shown = WorkoutSelection.Shown.Group("exercise:1", true), focus = null, completedView = true),
        ), workoutActions().copy(onNextWorkoutLift = { nexts++ }, onLogFocusedSet = { logs++ }))
        rule.onNodeWithText("Done, 6 of 6").assertIsDisplayed()
        rule.onNodeWithText(completed.summaryLine).assertIsDisplayed()
        rule.onNodeWithText("Next: Barbell Bench Press").performClick()
        rule.runOnIdle { assertEquals(1, nexts); assertEquals(0, logs) }
    }

    @Test fun allLoggedFinishStaysEnabledButDropsEarlyAndRepeatedTaps() {
        rule.mainClock.autoAdvance = false
        val state = workoutSetSingleFixture()
        val completed = state.exercises.single().copy(allDone = true, rows = state.exercises.single().rows.map { it.copy(done = true) })
        var finishes = 0
        rule.setContent { AppTheme {
            WorkoutSetHost(
                state.copy(exercises = listOf(completed), workout = WorkoutState(WorkoutSelection.Shown.AllLogged, null, false, null, 0L)),
                workoutActions().copy(onDone = { finishes++ }), DayEditUiState(), workoutEditActions(),
                nowMillis = { rule.mainClock.currentTime },
            )
        } }
        rule.onNodeWithText("All 6 sets logged").assertIsDisplayed()
        rule.onNodeWithText("Finish").assertDoesNotExist()
        val finish = rule.onNodeWithText("Finish day A").assertIsEnabled()
        finish.performClick()
        rule.runOnIdle { assertEquals(0, finishes) }
        // An early tap must not restart either the three-second guard or the 600 ms tap guard.
        rule.mainClock.advanceTimeBy(2_900L - rule.mainClock.currentTime, ignoreFrameDuration = true)
        finish.assertIsEnabled().performClick()
        rule.runOnIdle { assertEquals(0, finishes) }
        rule.mainClock.advanceTimeBy(3_000L - rule.mainClock.currentTime, ignoreFrameDuration = true)
        finish.assertIsEnabled().performClick()
        finish.assertIsEnabled().performClick()
        rule.runOnIdle { assertEquals(1, finishes) }
        rule.mainClock.advanceTimeBy(700L)
        finish.performClick()
        rule.runOnIdle { assertEquals(2, finishes) }
    }

    @Test fun loadedHoldShowsSecondsAndLoadAndStarts() {
        val state = workoutSetSingleFixture()
        val card = state.exercises.single().copy(
            title = "Weighted Plank", tracking = TrackingType.TIMED, timedShowsWeight = true,
            rows = listOf(SetRowState(0, "1", false, 25.0, 0, false, seconds = 45)),
        )
        show(state.copy(exercises = listOf(card), workout = state.workout?.copy(focus = WorkoutFocus(1L, Slot.MAIN, 0))))
        rule.onNodeWithText("45 s").assertIsDisplayed()
        rule.onNodeWithText("at 25 lb").assertIsDisplayed()
        // #628: a hold starts its timer instead of logging the target
        rule.onNodeWithText("Start").assertIsEnabled()
    }

    @Test
    @Config(qualifiers = "w320dp-h891dp")
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    fun supersetLogStaysReachableAtLargeFont() {
        assertSupersetFitsAtLargeFont(workoutSetSupersetFixture())
    }

    @Test
    @Config(qualifiers = "w320dp-h891dp")
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    fun supersetSecondHalfLogStaysReachableAtLargeFontWithUndo() {
        val base = workoutSetSupersetFixture()
        val ss = base.copy(exercises = base.exercises.map { card -> card.copy(rows = card.rows.map {
            if (it.index == 1) it.copy(done = true) else it
        }) }, workout = base.workout?.copy(focus = WorkoutFocus(1L, Slot.SS, 1),
            undo = undo().copy(title = "DB Bench Press", set = LoggedSet(80.0, 10, SetKind.WORK))))

        assertSupersetFitsAtLargeFont(ss)
        rule.onNodeWithTag("workout-rest").assertDoesNotExist()
        rule.onNodeWithText("✓ DB Bench Press set 2 · 80 × 10").assertIsDisplayed()
        rule.onNodeWithText("Undo").assertIsDisplayed().assertIsEnabled()
    }

    private fun assertSupersetFitsAtLargeFont(state: DayUiState) {
        rule.setContent {
            val density = LocalDensity.current
            CompositionLocalProvider(LocalDensity provides Density(density.density, 2f)) {
                AppTheme { WorkoutSetHost(state, workoutActions(), DayEditUiState(), workoutEditActions()) }
            }
        }
        val action = rule.onNodeWithText("Log round 2").assertIsDisplayed().assertIsEnabled()
        rule.onNodeWithTag("workout-action-filled").assertHeightIsAtLeast(64.dp)
        val results = mutableListOf<TextLayoutResult>()
        val bounds = action.performSemanticsAction(SemanticsActions.GetTextLayoutResult) { it(results) }
            .fetchSemanticsNode().boundsInRoot
        results.single().assertFitsOneLine("Log round 2", bounds)
        for (title in listOf("DB Bench Press", "Seated Cable Row")) {
            rule.onNodeWithText(title).performScrollTo().assertIsDisplayed()
        }
        rule.onNodeWithText("Log round 2").assertIsDisplayed().assertIsEnabled()
    }

    @Test fun liftAndHeroUseExistingSheetCallbacks() {
        var sets: Long? = null
        var editor: Pair<Long, Int>? = null
        show(workoutSetSingleFixture(), workoutActions().copy(onOpenLiftSheet = { id, _ -> sets = id }, onOpenSetEditor = { id, index -> editor = id to index }))
        rule.onNodeWithText("All sets").performClick()
        rule.onNodeWithContentDescription("Edit set 3").performClick()
        rule.runOnIdle { assertEquals(1L, sets); assertEquals(1L to 2, editor) }
    }

    @Test fun partialFinishReusesExistingConfirmation() {
        var finishes = 0
        show(workoutSetSingleFixture(), workoutActions().copy(onDone = { finishes++ }))
        rule.onNodeWithText("Finish").performClick()
        rule.onNodeWithText("Finish with 2 of 6 sets?").assertIsDisplayed()
        rule.onNodeWithText("Keep going").performClick()
        rule.runOnIdle { assertEquals(0, finishes) }
    }

    @Test fun retiredWorkDoesNotTurnOpenReplacementSetsIntoAPartnerPrompt() {
        val base = workoutSetSingleFixture()
        val card = base.exercises.single().copy(rows = base.exercises.single().rows.take(3).map {
            it.copy(done = it.index == 0)
        })
        var state by mutableStateOf(base.copy(exercises = listOf(card)))
        rule.setContent { AppTheme { WorkoutSetHost(state) } }

        for (retiredCount in listOf(2, 3)) {
            rule.runOnIdle {
                state = state.copy(runOpen = true,
                    runSetCounts = RunSetCounts(retiredCount + 1, 3, 2),
                    retiredTracks = listOf(RetiredTrackLine("DB Bench Press", retiredCount)))
            }
            rule.onNodeWithText("Finish").performClick()
            rule.onNodeWithText("Finish with ${retiredCount + 1} of 3 sets?").assertIsDisplayed()
            rule.onNodeWithText("Finish with partner sets open?").assertDoesNotExist()
            rule.onNodeWithText("Keep going").performClick()
        }
    }

    @Test fun retiredWorkDoesNotRequireConfirmationWhenActiveSetsAreDone() {
        val base = workoutSetSingleFixture()
        val card = base.exercises.single().copy(allDone = true, rows = base.exercises.single().rows.take(3).map {
            it.copy(done = true)
        })
        var finishes = 0
        show(base.copy(exercises = listOf(card), runOpen = true,
            runSetCounts = RunSetCounts(5, 3, 0), retiredTracks = listOf(RetiredTrackLine("DB Bench Press", 2))),
            workoutActions().copy(onDone = { finishes++ }))

        rule.onNodeWithTag("workout-finish").performClick()
        rule.onNodeWithText("Finish with partner sets open?").assertDoesNotExist()
        rule.runOnIdle { assertEquals(1, finishes) }
    }

    @Test fun finishConfirmationSurvivesSwitchToTimedRepSlot() {
        var state by mutableStateOf(workoutSetSingleFixture())
        rule.setContent { AppTheme { WorkoutSetHost(state) } }
        rule.onNodeWithText("Finish").performClick()
        rule.onNodeWithText("Finish with 2 of 6 sets?").assertIsDisplayed()
        rule.runOnIdle {
            state = state.copy(exercises = state.exercises.map { it.copy(timedRepDurationSeconds = 40) })
        }
        rule.onNodeWithTag("workout-action-filled").assertExists()
        rule.onNodeWithText("Finish with 2 of 6 sets?").assertIsDisplayed()
        rule.onNodeWithText("Keep going").performClick()
    }

    @Test fun editorRemovalShowsSnackbarUndoUnderSetScreen() {
        var state by mutableStateOf(workoutSetSingleFixture())
        var removed by mutableStateOf(emptyList<RemovedSet>())
        var undos = 0
        val actions = workoutActions().copy(
            onOpenSetEditor = { id, index -> state = state.copy(openSheet = OpenSheet("A", OpenSheet.Kind.EDITOR, id, index)) },
            onCloseSetEditor = { state = state.copy(openSheet = null) },
            onRemoveSet = { id, index, _ ->
                removed = listOf(RemovedSet(id, index, "A", "run", LoggedSet(190.0, 5, SetKind.RAMP)))
                state = state.copy(exercises = state.exercises.map { card -> card.copy(rows = card.rows.filter { it.index != index }) })
            },
        )
        rule.setContent { AppTheme { WorkoutSetHost(state, actions, removedSets = removed, onUndoRemoveSet = { undos++ }) } }
        rule.onNodeWithContentDescription("Edit set 3").performClick()
        rule.onNodeWithContentDescription("Set menu").performClick()
        rule.onNodeWithText("Remove set").performClick()
        rule.onNodeWithText("Set removed").assertIsDisplayed()
        rule.onNodeWithText("Undo").assertIsDisplayed().performClick()
        rule.runOnIdle { assertEquals(1, undos) }
    }

    @Test fun duplicateTitlesStillResolvePartnerValuesAndUndoById() {
        val base = workoutSetSupersetFixture()
        val catalog = ExerciseCatalog(listOf(ExerciseCatalog.CODE_ONLY.get("bb_bench").copy(
            id = "custom_duplicate", shortName = "Wrong", equipment = emptyList(),
        )))
        val card = base.exercises.single().copy(exerciseId = "bb_bench", title = "Barbell Bench Press", partnerTitle = "Barbell Bench Press",
            partnerExerciseId = "bb_bench", rows = base.exercises.single().rows.map {
                it.copy(done = true, partner = it.partner?.copy(weightDisplay = 190.0))
            })
        val offer = undo().copy(slot = Slot.MAIN, title = "Barbell Bench Press")
        rule.setContent { AppTheme { WorkoutSetHost(base.copy(exercises = listOf(card),
            workout = base.workout?.copy(focus = WorkoutFocus(1L, Slot.SS, 1), undo = offer)),
            dayEditState = DayEditUiState(catalog = catalog)) } }
        rule.onNodeWithText("190 lb × 10").assertIsDisplayed()
        rule.onNodeWithText("✓ Bench Press set 2 · 165 × 5").assertIsDisplayed()
    }

    @Test fun restStartAnnouncesExactMinutesAndSeconds() {
        var state by mutableStateOf(workoutSetSingleFixture())
        rule.setContent { AppTheme { WorkoutSetHost(state) } }
        rule.onNodeWithTag("workout-rest-announcement", useUnmergedTree = true).assertDoesNotExist()
        listOf(
            90 to "Rest 1 minute 30 seconds",
            60 to "Rest 1 minute",
            150 to "Rest 2 minutes 30 seconds",
        ).forEach { (seconds, announcement) ->
            rule.runOnIdle {
                val rest = workoutRest()
                state = state.copy(rest = rest.copy(
                    rest = rest.rest.copy(deadlineEpochMillis = seconds * 1_000L, totalSeconds = seconds),
                    remainingSeconds = seconds,
                ))
            }
            rule.onNodeWithTag("workout-rest-announcement", useUnmergedTree = true)
                .assertContentDescriptionEquals(announcement)
                .assert(SemanticsMatcher.expectValue(SemanticsProperties.LiveRegion, LiveRegionMode.Polite))
            rule.onNodeWithTag("workout-rest").assertIsDisplayed().assertContentDescriptionEquals(announcement)
        }
    }

    @Test fun restDescriptionTracksSecondsWhileLiveRegionChangesAtMinuteBoundaries() {
        var state by mutableStateOf(workoutSetSingleFixture().copy(rest = workoutRest()))
        rule.setContent { AppTheme { WorkoutSetHost(state) } }
        fun description() = rule.onNodeWithTag("workout-rest").fetchSemanticsNode().config[SemanticsProperties.ContentDescription]
        fun announced() = rule.onNodeWithTag("workout-rest-announcement", useUnmergedTree = true)
            .fetchSemanticsNode().config[SemanticsProperties.ContentDescription]
        fun announcementText() = rule.onNodeWithTag("workout-rest-announcement", useUnmergedTree = true)
            .fetchSemanticsNode().config[SemanticsProperties.Text]
        var node: SemanticsNode? = rule.onNodeWithTag("workout-rest").fetchSemanticsNode()
        while (node != null) {
            assertFalse(node.config.contains(SemanticsProperties.LiveRegion))
            node = node.parent
        }
        rule.onNodeWithTag("workout-rest-announcement", useUnmergedTree = true)
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.LiveRegion, LiveRegionMode.Polite))
        assertEquals(listOf("Rest 1 minute 30 seconds"), description())
        assertEquals(listOf("Rest 1 minute 30 seconds"), announced())
        val startText = announcementText()
        listOf(
            Triple(89, "Rest 1 minute 29 seconds", "Rest 1 minute 30 seconds"),
            Triple(61, "Rest 1 minute 1 second", "Rest 1 minute 30 seconds"),
            Triple(60, "Rest 1 minute", "Rest 1 minute"),
            Triple(59, "Rest 59 seconds", "Rest 1 minute"),
            Triple(45, "Rest 45 seconds", "Rest 1 minute"),
        ).forEach { (seconds, expected, minuteAnnouncement) ->
            rule.runOnIdle { state = state.copy(rest = state.rest?.copy(remainingSeconds = seconds)) }
            assertEquals(listOf(expected), description())
            assertEquals(listOf(minuteAnnouncement), announced())
            assertEquals(startText, announcementText())
        }
        rule.runOnIdle {
            val rest = requireNotNull(state.rest)
            state = state.copy(rest = rest.copy(
                rest = rest.rest.copy(deadlineEpochMillis = rest.rest.deadlineEpochMillis + 15_000, totalSeconds = 60),
                remainingSeconds = 60,
            ))
        }
        assertEquals(listOf("Rest 1 minute"), description())
        assertEquals(listOf("Rest 1 minute"), announced())
    }

    @Test
    @Suppress("DEPRECATION")
    fun consecutiveEqualDurationRestsDeliverSeparateStartAnnouncements() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val accessibility = shadowOf(context.getSystemService(AccessibilityManager::class.java))
        accessibility.setEnabledAccessibilityServiceList(listOf(AccessibilityServiceInfo().apply {
            feedbackType = AccessibilityServiceInfo.FEEDBACK_SPOKEN
        }))
        accessibility.setEnabled(true)
        var state by mutableStateOf(workoutSetSingleFixture())
        rule.setContent { AppTheme { WorkoutSetHost(state) } }
        fun deliveredAnnouncements() = rule.runOnIdle {
            accessibility.sentAccessibilityEvents
                .filter { it.eventType == AccessibilityEvent.TYPE_ANNOUNCEMENT }
                .flatMap { event -> event.text.map { it.toString() } }
        }

        rule.runOnIdle { state = state.copy(rest = workoutRest()) }
        assertEquals(listOf("Rest 1 minute 30 seconds"), deliveredAnnouncements())
        listOf(89, 61, 60, 59, 45).forEach { seconds ->
            rule.runOnIdle { state = state.copy(rest = state.rest?.copy(remainingSeconds = seconds)) }
            assertEquals(listOf("Rest 1 minute 30 seconds"), deliveredAnnouncements())
        }
        rule.runOnIdle {
            val rest = workoutRest()
            state = state.copy(rest = rest.copy(rest = rest.rest.copy(
                deadlineEpochMillis = rest.rest.deadlineEpochMillis + 45_000L,
                nextSetLabel = "Ramp set 3",
            )))
        }
        rule.onNodeWithTag("workout-rest").assertIsDisplayed()
            .assertContentDescriptionEquals("Rest 1 minute 30 seconds")
        assertEquals(listOf("Rest 1 minute 30 seconds", "Rest 1 minute 30 seconds"), deliveredAnnouncements())
    }

    @Test
    @Config(qualifiers = "w320dp-h891dp")
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    fun heroFitsOneLineAtLargeFontWithOfferBelow() {
        val base = workoutSetSingleFixture()
        val state = base.copy(exercises = base.exercises.map { card -> card.copy(
            nextTime = NextTime.Offer("+5 lb", false, 1240.0, 1235.0),
            rows = card.rows.map { it.copy(weightDisplay = 1235.0, reps = 12, done = false) },
        ) })
        rule.setContent {
            val density = LocalDensity.current
            CompositionLocalProvider(LocalDensity provides Density(density.density, 2f)) {
                AppTheme { WorkoutSetHost(state) }
            }
        }
        val results = mutableListOf<TextLayoutResult>()
        val hero = rule.onNodeWithTag("workout-hero", useUnmergedTree = true).assertIsDisplayed()
            .performSemanticsAction(SemanticsActions.GetTextLayoutResult) { it(results) }
            .fetchSemanticsNode().boundsInRoot
        val chip = rule.onNodeWithTag("next-time-offer-${Slot.MAIN}").assertIsDisplayed()
            .fetchSemanticsNode().boundsInRoot
        assertTrue(chip.top >= hero.bottom)
        assertEquals("1235 lb × 12", results.single().layoutInput.text.text)
        assertEquals(1, results.single().lineCount)
        assertFalse(results.single().hasVisualOverflow)
    }

    @Test fun timedRepReadyShowsClockAimAndStartsItsOwnSet() {
        var started: Pair<Long, Int>? = null
        var edited: Pair<Long, Int>? = null
        show(workoutSetTimedRepFixture(), workoutActions().copy(
            onStartTimedRep = { id, index -> started = id to index },
            onOpenSetEditor = { id, index -> edited = id to index },
        ))
        rule.onNodeWithText("0:40").assertIsDisplayed()
        rule.onNodeWithText("20 reps in 0:40").assertIsDisplayed()
        rule.onNodeWithText("Remaining").assertIsDisplayed()
        rule.onNodeWithText("Set 1 of 2").assertIsDisplayed()
        rule.onNodeWithContentDescription("Edit set 1").performClick()
        rule.onNodeWithText("Start").performClick()
        rule.runOnIdle { assertEquals(1L to 0, started); assertEquals(1L to 0, edited) }
    }

    @Test fun timedRepRunningShowsClockAndTonalCancel() {
        var stops = 0
        show(workoutSetTimedRepRunningFixture(), workoutActions().copy(onStopTimedRep = { stops++ }))
        rule.onNodeWithText("0:27").assertIsDisplayed()
        rule.onNodeWithContentDescription("Edit set 1").assertDoesNotExist()
        rule.onNodeWithTag("workout-action-tonal").performClick()
        rule.onNodeWithText("Cancel").assertIsDisplayed()
        rule.runOnIdle { assertEquals(1, stops) }
    }

    @Test fun timedRepStartThenImmediateCancelIsGuarded() {
        var state by mutableStateOf(workoutSetTimedRepFixture())
        var starts = 0
        var stops = 0
        rule.setContent { AppTheme { WorkoutSetHost(state, workoutActions().copy(
            onStartTimedRep = { _, _ -> starts++; state = workoutSetTimedRepRunningFixture() },
            onStopTimedRep = { stops++ },
        )) } }
        rule.mainClock.autoAdvance = false
        rule.onNodeWithText("Start").performClick()
        rule.mainClock.advanceTimeBy(180)
        rule.onNodeWithText("Cancel").performClick()
        rule.runOnIdle { assertEquals(1, starts); assertEquals(0, stops) }
    }

    @Test fun dismissedCountCanBeRequestedAgain() {
        var requests = 0
        show(workoutSetTimedRepRunningFixture(awaiting = true), workoutActions().copy(onRequestTimedRepCount = { requests++ }))
        rule.onNodeWithText("Time’s up").assertIsDisplayed()
        rule.onNodeWithTag("workout-action-filled").assertIsDisplayed()
        rule.onNodeWithText("Enter reps").performClick()
        rule.runOnIdle { assertEquals(1, requests) }
    }

    @Test fun timedRepOnSecondSetKeepsItsRowAfterEarlierSetUnticked() {
        val afterUntick = workoutSetTimedRepRunningFixture(index = 1)
        var state by mutableStateOf(afterUntick.copy(
            exercises = afterUntick.exercises.map { card -> card.copy(rows = card.rows.map {
                it.copy(done = it.index == 0)
            }) }, workout = afterUntick.workout?.copy(focus = WorkoutFocus(1L, Slot.MAIN, 1)),
        ))
        rule.setContent { AppTheme { WorkoutSetHost(state) } }
        rule.onNodeWithText("Set 2 of 2").assertIsDisplayed()
        rule.runOnIdle { state = afterUntick }
        rule.onNodeWithText("Set 2 of 2").assertIsDisplayed()
        rule.onNodeWithText("0:27").assertIsDisplayed()
        rule.onNodeWithText("Cancel").assertIsDisplayed()
    }

    @Test fun supersetPartnerMinusUsesTheTimedRepRoundAfterEarlierSetUnticked() {
        val base = workoutSetTimedRepRunningFixture(index = 1)
        val card = base.exercises.single().copy(isSuperset = true, partnerTitle = "Seated Cable Row",
            partnerExerciseId = "cable_row", partnerTracking = TrackingType.WEIGHTED,
            rows = base.exercises.single().rows.map {
                it.copy(partner = PartnerRowState(120.0, 10, done = it.index == 0))
            })
        var decremented: Triple<Long, String, Int>? = null
        show(base.copy(exercises = listOf(card)), workoutActions().copy(
            onDecrementFocusedReps = { id, slot, index -> decremented = Triple(id, slot, index) },
        ))
        rule.onNodeWithText("Superset, round 2 of 2").assertIsDisplayed()
        rule.onNodeWithTag("workout-minus-main").assertIsNotEnabled()
        rule.onNodeWithTag("workout-minus-ss").assertIsEnabled().performClick()
        rule.runOnIdle { assertEquals(Triple(1L, Slot.SS, 1), decremented) }
    }

    @Test fun supersetTimedRepMainShowsClockAndPartner() {
        val base = workoutSetTimedRepFixture()
        val card = base.exercises.single().copy(isSuperset = true, partnerTitle = "Seated Cable Row",
            partnerExerciseId = "cable_row", partnerTracking = TrackingType.WEIGHTED,
            rows = base.exercises.single().rows.map { it.copy(partner = PartnerRowState(120.0, 10)) })
        var state by mutableStateOf(base.copy(exercises = listOf(card)))
        rule.setContent { AppTheme { WorkoutSetHost(state) } }
        rule.onNodeWithText("0:40").assertIsDisplayed()
        rule.onNodeWithText("20 reps in 0:40").assertIsDisplayed()
        rule.onAllNodesWithTag("workout-set-card").assertCountEquals(2)
        rule.onNodeWithTag("workout-minus-main").assertIsNotEnabled()
        rule.onNodeWithText("Start").assertIsEnabled()
        rule.runOnIdle {
            state = state.copy(exercises = listOf(card.copy(rows = card.rows.map {
                if (it.index == 0) it.copy(done = true, reps = 18) else it
            })), workout = state.workout?.copy(focus = WorkoutFocus(1L, Slot.SS, 0)))
        }
        rule.onNodeWithText("Start").assertDoesNotExist()
        rule.onNodeWithText("Log round 1").assertIsEnabled()
        rule.onNodeWithTag("workout-minus-main").assertDoesNotExist()
        rule.onNodeWithTag("workout-minus-ss").assertIsEnabled()
    }

    @Test fun cardioReadyShowsActivityPositionTargetAndAllSets() {
        var starts = 0
        var sheets = 0
        show(workoutSetCardioFixture(), workoutActions().copy(onStartCardio = { starts++ }, onOpenCardioSets = { sheets++ }))
        rule.onNodeWithText("Road run").assertIsDisplayed()
        rule.onNodeWithText("Work, set 1 of 1").assertIsDisplayed()
        rule.onNodeWithText("0:00").assertIsDisplayed()
        rule.onNodeWithText("Elapsed").assertIsDisplayed()
        rule.onNodeWithText("Aim 5:00").assertIsDisplayed()
        rule.onNodeWithTag("workout-cardio-distance").assertDoesNotExist()
        rule.onNodeWithText("All sets").performClick()
        rule.onNodeWithText("Start").performClick()
        rule.runOnIdle { assertEquals(1, starts); assertEquals(1, sheets) }
    }

    @Test fun loneTimedRunShowsElapsedAndStopWithDistanceEnteredAfterStopping() {
        val state = workoutSetCardioRunningFixture()
        var stopped: CardioSetAction? = null
        show(state, workoutActions().copy(onStopCardio = { stopped = it }))
        rule.onNodeWithText("4:00").assertIsDisplayed()
        rule.onNodeWithText("Elapsed").assertIsDisplayed()
        rule.onNodeWithText("Aim 5:00").assertIsDisplayed()
        rule.onNodeWithTag("workout-cardio-distance").assertDoesNotExist()
        rule.onNodeWithText("Stop").performClick()
        rule.runOnIdle { assertEquals(state.cardio?.run?.action(), stopped) }
    }

    @Test fun `machine steady card has no text field and no Start`() {
        show(workoutMachineFixture())
        rule.onNodeWithText("25:00").assertIsDisplayed()
        rule.onNodeWithText("Easy effort: full sentences").assertIsDisplayed()
        rule.onNodeWithText("Log treadmill run").assertIsEnabled()
        rule.onNodeWithText("Start").assertDoesNotExist()
        rule.onAllNodes(androidx.compose.ui.test.hasSetTextAction()).assertCountEquals(0)
    }

    @Test fun `ladder card lists ten rounds`() {
        show(workoutMachineFixture(intervals = true))
        rule.onNodeWithText("Run 1:00, walk 1:30 · 10 rounds · 25:00").assertIsDisplayed()
        rule.onNodeWithText("10").assertIsDisplayed()
        rule.onNodeWithText("22:30").assertIsDisplayed()
        rule.onNodeWithText("23:30").assertIsDisplayed()
        rule.onNodeWithText("Done at 25:00").assertIsDisplayed()
        rule.onNodeWithText("Start").assertDoesNotExist()
        rule.onAllNodes(androidx.compose.ui.test.hasSetTextAction()).assertCountEquals(0)
    }

    @Test fun roadDistanceBeforeStartShowsMilesInTheHero() {
        val base = workoutSetCardioFixture()
        val block = CardioBlock(CardioActivity.ROAD_RUN, listOf(CardioSetSpec(CardioRole.WORK, Measure.Distance(1609))))
        show(base.copy(cardio = base.cardio!!.copy(block = block, distanceUnit = DistanceUnit.MI)))
        rule.onNodeWithText("1 mi").assertIsDisplayed()
    }

    @Test fun trackDistanceBeforeStartKeepsMetresInTheHero() {
        val base = workoutSetCardioFixture()
        val block = CardioBlock(CardioActivity.TRACK_RUN, listOf(CardioSetSpec(CardioRole.WORK, Measure.Distance(400))))
        show(base.copy(cardio = base.cardio!!.copy(block = block, distanceUnit = DistanceUnit.MI)))
        rule.onNodeWithText("400 m").assertIsDisplayed()
    }

    @Test fun runningScreenHasNoEditableDistanceWhateverTheUnit() {
        val base = workoutSetCardioRunningFixture()
        show(base.copy(cardio = base.cardio!!.copy(distanceUnit = DistanceUnit.KM)))
        rule.onNodeWithText("Distance (km)").assertDoesNotExist()
    }

    @Test fun intervalTimeShowsCountdownAndRemaining() {
        show(workoutSetCardioRecoveryFixture())
        rule.onNodeWithText("0:42").assertIsDisplayed()
        rule.onNodeWithText("Remaining").assertIsDisplayed()
        rule.onNodeWithTag("workout-cardio-distance").assertDoesNotExist()
    }

    @Test fun cardioDistanceShowsElapsedAimReachedAndOutlinedStopWithSharedGuard() {
        val state = workoutSetCardioDistanceFixture()
        var reached: CardioSetAction? = null
        var stopped: CardioSetAction? = null
        show(state, workoutActions().copy(onReachCardioTarget = { reached = it }, onStopCardio = { stopped = it }))
        rule.onNodeWithText("0:27").assertIsDisplayed()
        rule.onNodeWithText("Elapsed").assertIsDisplayed()
        rule.onNodeWithText("Aim 1:45").assertIsDisplayed()
        rule.onNodeWithText("to 0.25 mi").assertIsDisplayed()
        rule.mainClock.autoAdvance = false
        rule.onNodeWithText("Reached 0.25 mi").performClick()
        rule.onNodeWithText("Stop").assertHasClickAction().performClick()
        rule.runOnIdle { assertEquals(state.cardio?.run?.action(), reached); assertEquals(null, stopped) }
        rule.mainClock.advanceTimeBy(700)
        rule.onNodeWithText("Stop").performClick()
        rule.runOnIdle { assertEquals(state.cardio?.run?.action(), stopped) }
    }

    @Test fun automaticRecoverySwitchGuardsStopForSixHundredMilliseconds() {
        val recovery = workoutSetCardioRecoveryFixture()
        val cardio = requireNotNull(recovery.cardio)
        val run = requireNotNull(cardio.run)
        var state by mutableStateOf(recovery.copy(cardio = cardio.copy(run = run.copy(results = emptyList()))))
        val stops = mutableListOf<CardioSetAction>()
        rule.setContent { AppTheme { WorkoutSetHost(state, workoutActions().copy(onStopCardio = { stops += it })) } }
        rule.mainClock.autoAdvance = false
        rule.runOnIdle { state = recovery }
        rule.mainClock.advanceTimeByFrame()
        rule.onNodeWithText("Stop").performClick()
        rule.runOnIdle { assertTrue(stops.isEmpty()) }
        rule.mainClock.advanceTimeBy(700)
        rule.onNodeWithText("Recovery, set 2 of 2").assertIsDisplayed()
        rule.onNodeWithText("Stop").performClick()
        rule.runOnIdle { assertEquals(listOf(run.action()), stops) }
    }

    @Test fun cardioDoneShowsSummaryAndNextWhenAnotherLiftRemains() {
        val done = workoutSetCardioDoneFixture()
        var nexts = 0
        show(done.copy(exercises = workoutSetSingleFixture().exercises), workoutActions().copy(onNextWorkoutLift = { nexts++ }))
        rule.onNodeWithText("Done").assertIsDisplayed()
        rule.onNodeWithText("Logged 5:00").assertIsDisplayed()
        rule.onNodeWithText("1 finished · 0 shortened · 0 skipped").assertIsDisplayed()
        rule.onNodeWithText("Next: Barbell Back Squat").performClick()
        rule.runOnIdle { assertEquals(1, nexts) }
    }

    @Test fun completedTrackSummaryKeepsMetersAfterPlanChangesToRoadRun() {
        val base = workoutSetCardioDoneFixture()
        val cardio = requireNotNull(base.cardio)
        val results = cardio.loggedSets.map { it.copy(metres = 400, distanceSource = DistanceSource.MANUAL) }
        show(base.copy(cardio = cardio.copy(run = null, loggedSets = results, loggedSeconds = 100,
            loggedActivity = CardioActivity.TRACK_RUN)))

        rule.onNodeWithText("Track run").assertIsDisplayed()
        rule.onNodeWithText("Distance 400 m").assertIsDisplayed()
        rule.onNodeWithText("Distance 0.25 mi").assertDoesNotExist()
    }

    @Test fun cardioDoneWithNothingLeftOffersFinish() {
        show(workoutSetCardioDoneFixture())
        rule.onNodeWithText("Done").assertIsDisplayed()
        rule.onNodeWithText("Logged 5:00").assertIsDisplayed()
        rule.onNodeWithText("Finish day A").assertIsEnabled()
        rule.onNodeWithText("Finish").assertDoesNotExist()
    }

    @Test fun cardioOnlyDoneHasSummaryAndNoActionOrAllZeroLabel() {
        show(workoutSetCardioDoneFixture().copy(exercises = emptyList()))
        rule.onNodeWithText("Road run").assertIsDisplayed()
        rule.onNodeWithText("Done").assertIsDisplayed()
        rule.onNodeWithText("All 0 sets logged").assertDoesNotExist()
        rule.onNodeWithTag("workout-action-filled").assertDoesNotExist()
        rule.onNodeWithTag("workout-action-tonal").assertDoesNotExist()
    }

    @Test fun cardioOnlyAllLoggedWithoutSetHistoryShowsDoneSummaryAndNoAction() {
        val base = workoutSetCardioFixture()
        show(base.copy(exercises = emptyList(),
            cardio = requireNotNull(base.cardio).copy(loggedSeconds = 240, loggedSets = emptyList(), run = null),
            workout = WorkoutState(WorkoutSelection.Shown.AllLogged, null, false, null, null)))
        rule.onNodeWithText("Road run").assertIsDisplayed()
        rule.onNodeWithText("Done").assertIsDisplayed()
        rule.onNodeWithText("Logged 4:00").assertIsDisplayed()
        rule.onNodeWithText("5:00").assertDoesNotExist()
        rule.onNodeWithText("All 0 sets logged").assertDoesNotExist()
        rule.onNodeWithTag("workout-action-filled").assertDoesNotExist()
        rule.onNodeWithTag("workout-action-tonal").assertDoesNotExist()
    }

    @Test fun cardioSaveFailureBandStaysOnEveryGroupAndRetries() {
        val running = workoutSetCardioRunningFixture()
        val cardio = requireNotNull(running.cardio)
        var state by mutableStateOf(running.copy(cardio = cardio.copy(run = cardio.run?.copy(saveFailed = true))))
        var retries = 0
        rule.setContent { AppTheme { WorkoutSetHost(state, workoutActions().copy(onRetryCardioSave = { retries++ })) } }
        rule.onNodeWithText("Cardio not saved").assertIsDisplayed()
        rule.onNodeWithText("Try again").performClick()
        rule.runOnIdle { state = state.copy(workout = workoutSetSingleFixture().workout) }
        rule.onNodeWithTag("workout-cardio-failed").assertIsDisplayed()
        rule.runOnIdle { assertEquals(1, retries) }
        rule.runOnIdle { state = state.copy(cardio = cardio.copy(run = null,
            distanceRuns = listOf(requireNotNull(cardio.run).copy(sessionId = 42L, saveFailed = true)))) }
        rule.onNodeWithTag("workout-cardio-failed").assertIsDisplayed()
    }

    @Test fun completedCardioWithSaveFailureShowsRetainedTimeWithoutSuccessCopy() {
        val state = workoutSetCardioDoneFixture()
        val running = workoutSetCardioRunningFixture().cardio!!.run!!
        val run = running.copy(results = listOf(SavedCardioResult("FINISHED", 300)), wallStart = null, saveFailed = true)
        var retries = 0
        show(state.copy(cardio = state.cardio!!.copy(run = run)), workoutActions().copy(onRetryCardioSave = { retries++ }))
        rule.onNodeWithText("Cardio not saved").assertIsDisplayed()
        rule.onNodeWithText("Recorded time: 5:00").assertIsDisplayed()
        rule.onNodeWithText("Done").assertDoesNotExist()
        rule.onNodeWithText("Logged 5:00").assertDoesNotExist()
        rule.onNodeWithText("Try again").performClick()
        rule.runOnIdle { assertEquals(1, retries) }
    }

    @Test fun cardioStartExplainsTheOtherRunningTimer() {
        show(workoutSetCardioBlockedByTimedRepFixture())
        rule.onNodeWithText("Start").assertIsNotEnabled()
        rule.onNodeWithText("Stop the timer to continue.").assertIsDisplayed()
    }

    @Test fun finishBeforeAnyLoggedSetExplainsItsRequirement() {
        val state = workoutSetSingleFixture()
        show(state.copy(exercises = state.exercises.map { card -> card.copy(rows = card.rows.map { it.copy(done = false) }) }))
        rule.onNodeWithText("Finish").assertIsNotEnabled()
        rule.onNodeWithText("Log a set to finish this workout.").assertIsDisplayed()
    }

    @Test
    @Config(qualifiers = "w360dp-h891dp")
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    fun finishReasonWrapsBelowTheToolbarAtFontScaleTwo() {
        val base = workoutSetSingleFixture()
        val state = base.copy(exercises = base.exercises.map { card ->
            card.copy(rows = card.rows.map { it.copy(done = false) })
        })
        rule.setContent {
            val density = LocalDensity.current
            CompositionLocalProvider(LocalDensity provides Density(density.density, 2f)) {
                AppTheme { WorkoutSetHost(state) }
            }
        }
        val title = rule.onNodeWithText("Day A").assertIsDisplayed()
        val finish = rule.onNodeWithTag("workout-finish").assertIsDisplayed().assertIsNotEnabled()
        val reason = rule.onNodeWithText("Log a set to finish this workout.").assertIsDisplayed()
        val reasonBounds = reason.fetchSemanticsNode().boundsInRoot
        assertTrue(reasonBounds.top >= title.fetchSemanticsNode().boundsInRoot.bottom)
        assertTrue(reasonBounds.top >= finish.fetchSemanticsNode().boundsInRoot.bottom)
        val layouts = mutableListOf<TextLayoutResult>()
        reason.performSemanticsAction(SemanticsActions.GetTextLayoutResult) { it(layouts) }
        val layout = layouts.single()
        assertTrue(layout.layoutInput.softWrap)
        assertTrue(layout.lineCount > 1)
        assertFalse(layout.hasVisualOverflow)
    }

    @Test fun clockChipReturnsToTimedRepAndReportsPendingCount() {
        val timed = workoutSetTimedRepRunningFixture()
        val event = requireNotNull(timed.timedRep)
        val base = workoutSetSingleFixture()
        var state by mutableStateOf(base.copy(exercises = base.exercises + timed.exercises.single().copy(programExerciseId = 2L),
            timedRep = event.copy(event = event.event.copy(programExerciseId = 2L))))
        val selected = mutableListOf<String>()
        rule.setContent { AppTheme { WorkoutSetHost(state, workoutActions().copy(onSelectWorkoutLift = { selected += it })) } }
        rule.onNodeWithText("Push-Up 0:27").performClick()
        rule.runOnIdle { state = state.copy(timedRep = state.timedRep?.let {
            it.copy(event = it.event.copy(awaitingCount = true, sheetDismissed = true), remainingSeconds = 0)
        }) }
        rule.onNodeWithText("Push-Up, enter reps").performClick()
        rule.runOnIdle { assertEquals(listOf("exercise:2", "exercise:2"), selected)
            state = state.copy(workout = state.workout?.copy(shown = WorkoutSelection.Shown.Group("exercise:2", false))) }
        rule.onNodeWithTag("workout-clock-chip").assertDoesNotExist()
    }

    @Test fun cardioClockChipRemainsAvailableOnShownTimedRepGroupWithPendingCount() {
        val timed = workoutSetTimedRepRunningFixture(awaiting = true)
        val state = timed.copy(cardio = runningCardioFixture(), cardioRunning = true)
        var selected: String? = null
        show(state, workoutActions().copy(onSelectWorkoutLift = { selected = it }))
        rule.onNodeWithText("Road run 4:00").performClick()
        rule.runOnIdle { assertEquals("cardio", selected) }
    }

    @Test fun cardioClockChipReturnsToCardioAndHidesOnItsOwnGroup() {
        val base = workoutSetCardioRunningFixture()
        var state by mutableStateOf(base.copy(workout = workoutSetSingleFixture().workout))
        var selected: String? = null
        rule.setContent { AppTheme { WorkoutSetHost(state, workoutActions().copy(onSelectWorkoutLift = { selected = it })) } }
        rule.onNodeWithText("Road run 4:00").performClick()
        rule.runOnIdle { assertEquals("cardio", selected)
            state = workoutSetCardioDistanceFixture().copy(workout = workoutSetSingleFixture().workout) }
        rule.onNodeWithText("Road run 0:27").assertIsDisplayed()
        rule.runOnIdle { state = base }
        rule.onNodeWithTag("workout-clock-chip").assertDoesNotExist()
    }

    @Test fun emptyDayOffersEditDay() {
        var editing = false
        rule.setContent { AppTheme { WorkoutSetHost(workoutSetEmptyFixture(),
            dayEditActions = workoutEditActions().copy(onEditorOpen = { editing = it })) } }
        rule.onNodeWithText("No lifts in day A yet").assertIsDisplayed()
        rule.onNodeWithText("Edit day").performClick()
        rule.onNodeWithTag("workout-action-filled").assertDoesNotExist()
        rule.runOnIdle { assertTrue(editing) }
    }

    @Test fun finishWithOnlyCardioLeftConfirmsWithoutTheActivity() {
        var finishes = 0
        show(workoutSetCardioFixture(), workoutActions().copy(onDone = { finishes++ }))
        rule.onNodeWithText("Finish").performClick()
        rule.onNodeWithText("Finish without Road run?").assertIsDisplayed()
        rule.onNode(hasText("Finish") and hasAnyAncestor(isDialog())).performClick()
        rule.runOnIdle { assertEquals(1, finishes) }
    }

    @Test fun finishWithStartedCardioConfirmsSavingTheActivity() {
        var finishes = 0
        show(workoutSetCardioRunningFixture(), workoutActions().copy(onDone = { finishes++ }))
        rule.onNodeWithText("Finish").performClick()
        rule.onNodeWithText("Finish and save Road run?").assertIsDisplayed()
        rule.onNodeWithText("Finish without Road run?").assertDoesNotExist()
        rule.runOnIdle { assertEquals(0, finishes) }
        rule.onNode(hasText("Finish") and hasAnyAncestor(isDialog())).performClick()
        rule.runOnIdle { assertEquals(1, finishes) }
    }

    @Test fun retiredWorkKeepsCardioFinishPromptsWhenLiveLiftsAreDone() {
        var state by mutableStateOf(workoutSetCardioFixture())
        var finishes = 0
        rule.setContent { AppTheme { WorkoutSetHost(state, workoutActions().copy(onDone = { finishes++ })) } }

        for ((fixture, prompt) in listOf(
            workoutSetCardioFixture() to "Finish without Road run?",
            workoutSetCardioRunningFixture() to "Finish and save Road run?",
        )) {
            rule.runOnIdle {
                state = fixture.copy(runOpen = true, runSetCounts = RunSetCounts(8, 6, 0),
                    retiredTracks = listOf(RetiredTrackLine("DB Bench Press", 2)))
            }
            rule.onNodeWithText("Finish").performClick()
            rule.onNodeWithText(prompt).assertIsDisplayed()
            rule.onNodeWithText("Finish with partner sets open?").assertDoesNotExist()
            rule.onNodeWithText("Finish with 8 of 6 sets?").assertDoesNotExist()
            rule.onNodeWithText("Keep going").performClick()
        }
        rule.runOnIdle { assertEquals(0, finishes) }
    }

    @Test fun openPartnerSetsKeepTheirPromptWithCardioRunning() {
        val base = workoutSetSupersetFixture()
        val card = base.exercises.single().copy(rows = base.exercises.single().rows.map {
            it.copy(done = true, partner = it.partner?.copy(done = it.index < 2))
        })
        show(base.copy(exercises = listOf(card), runOpen = true, runSetCounts = RunSetCounts(6, 6, 1),
            retiredTracks = listOf(RetiredTrackLine("DB Bench Press", 1)),
            cardio = runningCardioFixture(), cardioRunning = true, executionBusy = true))

        rule.onNodeWithText("Finish").performClick()
        rule.onNodeWithText("Finish with partner sets open?").assertIsDisplayed()
        rule.onNodeWithText("Finish and save Road run?").assertDoesNotExist()
        rule.onNodeWithText("Finish with 6 of 6 sets?").assertDoesNotExist()
    }

    @Test fun cardioSheetShowsStatusesAndUnsavedDistanceIdentity() {
        val base = workoutSetCardioFixture()
        val block = CardioBlock(CardioActivity.ROAD_RUN, List(4) { CardioSetSpec(CardioRole.WORK, Measure.Time(300)) })
        val json = CardioBlockJson.encode(block)
        val run = CardioRun(1L, "Plan", "A", 0, json, json, false, null,
            results = listOf(SavedCardioResult("FINISHED", 300), SavedCardioResult("SHORTENED", 240, 350), SavedCardioResult("SKIPPED", 0)))
        val entry = run.copy(drafts = listOf(CardioDistanceDraft(1, true, dismissed = true)))
        var requested: CardioSetAction? = null
        var closes = 0
        show(base.copy(cardio = base.cardio?.copy(block = block, run = run, distanceRuns = listOf(entry)),
            openSheet = OpenSheet("A", OpenSheet.Kind.CARDIO_SETS, 0L, 0)), workoutActions().copy(
                onCloseAllSets = { closes++ }, onRequestCardioDistance = { requested = it }))
        for (status in listOf("Finished", "Shortened, 0.22 mi", "Skipped", "Now")) {
            rule.onNodeWithText(status).assertIsDisplayed()
        }
        rule.onNodeWithText("Road run · Set 2").assertIsDisplayed()
        rule.onNodeWithText("Enter distance").performClick()
        rule.runOnIdle { assertEquals(1, closes); assertEquals(entry.action(1), requested) }
    }

    @Test fun cardioSheetSkipAddAndEndUseExistingActionsAndConfirmation() {
        var state by mutableStateOf(workoutSetCardioFixture().copy(openSheet = OpenSheet("A", OpenSheet.Kind.CARDIO_SETS, 0L, 0)))
        var skips: CardioSetAction? = null
        var adds = 0
        var ends = 0
        rule.setContent { AppTheme { WorkoutSetHost(state, workoutActions().copy(
            onCloseAllSets = { state = state.copy(openSheet = null) }, onSkipCardioSet = { skips = it },
            onAddCardioSet = { adds++ }, onEndCardioBlock = { ends++ },
        )) } }
        rule.onNodeWithContentDescription("More").performClick()
        rule.onNodeWithText("Add set").performClick()
        rule.onNodeWithContentDescription("More").performClick()
        rule.onNodeWithText("Skip set").performClick()
        rule.runOnIdle {
            assertEquals(1, adds); assertEquals(CardioSetAction("A", null, 0), skips)
            state = state.copy(openSheet = OpenSheet("A", OpenSheet.Kind.CARDIO_SETS, 0L, 0))
        }
        rule.onNodeWithContentDescription("More").performClick()
        rule.onNodeWithText("End cardio").performClick()
        rule.onNodeWithText("End cardio?").assertIsDisplayed()
        rule.onNodeWithText("End and log").performClick()
        rule.runOnIdle { assertEquals(1, ends) }
    }

    @Test fun setScreenKeepsScreenOnForTimedRepAndCardioAndClearsOnDisposal() {
        var state by mutableStateOf(workoutSetTimedRepFixture())
        var visible by mutableStateOf(true)
        var view: View? = null
        rule.setContent {
            val current = LocalView.current
            SideEffect { view = current }
            if (visible) AppTheme { WorkoutSetHost(state) }
        }
        rule.runOnIdle { assertFalse(requireNotNull(view).keepScreenOn); state = workoutSetTimedRepRunningFixture() }
        rule.onNodeWithText("Cancel").assertIsDisplayed()
        rule.runOnIdle { assertTrue(requireNotNull(view).keepScreenOn); state = workoutSetTimedRepRunningFixture(awaiting = true) }
        rule.runOnIdle { assertFalse(requireNotNull(view).keepScreenOn); state = workoutSetCardioRunningFixture() }
        rule.onNodeWithTag("workout-action-tonal").assertIsDisplayed()
        rule.runOnIdle { assertTrue(requireNotNull(view).keepScreenOn); visible = false }
        rule.runOnIdle { assertFalse(requireNotNull(view).keepScreenOn) }
    }

    @Test fun runningClockDigitsStayOutsideLiveRegions() {
        var state by mutableStateOf(workoutSetTimedRepRunningFixture())
        rule.setContent { AppTheme { WorkoutSetHost(state) } }
        fun assertClockOutsideLiveRegion() {
            var node: SemanticsNode? = rule.onNodeWithTag("workout-hero", useUnmergedTree = true).fetchSemanticsNode()
            while (node != null) {
                assertFalse(node.config.contains(SemanticsProperties.LiveRegion))
                node = node.parent
            }
        }
        assertClockOutsideLiveRegion()
        rule.runOnIdle { state = workoutSetCardioRunningFixture() }
        assertClockOutsideLiveRegion()
        rule.onNodeWithContentDescription("Work, set 1 of 1")
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.LiveRegion, LiveRegionMode.Polite))
        rule.runOnIdle { state = workoutSetCardioRecoveryFixture() }
        assertClockOutsideLiveRegion()
    }

    private fun show(state: DayUiState, actions: DayActions = workoutActions()) {
        rule.setContent { AppTheme { WorkoutSetHost(state, actions, DayEditUiState(), workoutEditActions()) } }
    }

    private fun undo() = UndoOffer(1L, Slot.MAIN, 1, "Barbell Back Squat", LoggedSet(165.0, 5, SetKind.RAMP), TrackingType.WEIGHTED, WeightUnit.LB)
    @Test fun `beforeStartShowsStartTodayOnlyAndEditPlan`() {
        var starts = 0
        var edits = 0
        var state by mutableStateOf(workoutSetSingleFixture().copy(beforeStart = true, planId = 1L))
        rule.setContent { AppTheme { WorkoutSetHost(state, workoutActions().copy(
            onStart = { starts++ }, onEditPlan = { edits++ },
        )) } }
        rule.onNodeWithTag("workout-start").assertIsDisplayed().performClick()
        rule.onNodeWithText("Start").assertIsDisplayed()
        rule.onNodeWithTag("workout-finish").assertDoesNotExist()
        rule.onNodeWithText("Today only").assertIsDisplayed()
        rule.onNodeWithText("Edit plan").assertIsDisplayed().performClick()
        assertEquals(1, starts)
        assertEquals(1, edits)
        rule.runOnIdle { state = state.copy(planId = null) }
        rule.onNodeWithText("Edit plan").assertDoesNotExist()
    }

    @Test fun `theReadySheetStartsOrDismisses`() {
        var starts = 0
        var dismisses = 0
        var visible by mutableStateOf(true)
        var generation by mutableStateOf(0)
        val state = workoutSetSingleFixture().copy(beforeStart = true, startSheet = true)
        rule.setContent { AppTheme {
            androidx.compose.runtime.key(generation) {
                WorkoutSetHost(state.copy(startSheet = visible), workoutActions().copy(
                    onConfirmStart = { starts++; visible = false },
                    onDismissStart = { dismisses++; visible = false },
                ))
            }
        } }
        rule.onNodeWithText("Start day A?").assertIsDisplayed()
        rule.onNodeWithText("Logging a set starts the workout.").assertIsDisplayed()
        rule.onNode(hasText("Start") and !hasTestTag("workout-start")).performClick()
        assertEquals(1, starts)
        assertEquals(0, dismisses)
        rule.runOnIdle { generation++; visible = true }
        rule.onNodeWithText("Not yet").performClick()
        assertEquals(1, starts)
        assertEquals(1, dismisses)
        rule.runOnIdle { generation++; visible = true }
        rule.onNodeWithText("Start day A?").assertIsDisplayed()
        rule.runOnIdle { (ShadowDialog.getLatestDialog() as ComponentDialog).onBackPressedDispatcher.onBackPressed() }
        rule.waitForIdle()
        assertEquals(1, starts)
        assertEquals(2, dismisses)
    }

    @Test fun `shortened allowance precedes the Start note`() {
        rule.setContent { AppTheme { WorkoutSetHost(sprintStartFixture(SprintDose.SHORTENED)) } }
        rule.onNodeWithText(shortenedSprint).performScrollTo().assertIsDisplayed()
        rule.onNodeWithText("Your last sprint session was yesterday.").performScrollTo().assertIsDisplayed()
        val allowance = rule.onNodeWithText(shortenedSprint).fetchSemanticsNode().positionInRoot.y
        val note = rule.onNodeWithText("Your last sprint session was yesterday.").fetchSemanticsNode().positionInRoot.y
        assertTrue(allowance < note)
        rule.onNodeWithText(startingSprint).performScrollTo().assertIsDisplayed()
    }

    @Test fun `a substitute shows allowance without a Start note`() {
        rule.setContent { AppTheme { WorkoutSetHost(sprintStartFixture(SprintDose.SUBSTITUTE)) } }
        rule.onNodeWithText(substituteSprint).performScrollTo().assertIsDisplayed()
        rule.onNodeWithText("Your last sprint session was yesterday.").assertDoesNotExist()
        rule.onNodeWithText(startingSprint).assertDoesNotExist()
    }

    @Test fun `the careful Start note includes nine tenths effort`() {
        rule.setContent { AppTheme { WorkoutSetHost(sprintStartFixture(reason = SpacingReason.FORTY_OR_OLDER, nineTenths = true)) } }
        rule.onNodeWithText("Since you're 40 or older, sprint days work best three days apart. You can train a different day from your plan instead.")
            .performScrollTo().assertIsDisplayed()
        rule.onNodeWithText("Run these reps at about nine-tenths effort.").performScrollTo().assertIsDisplayed()
    }

    @Test fun `the Start note follows gaps zero one and three`() {
        val state = mutableStateOf(sprintStartFixture(gap = 0))
        rule.setContent { AppTheme { WorkoutSetHost(state.value) } }
        rule.onNodeWithText("You already sprinted today.").performScrollTo().assertIsDisplayed()
        rule.runOnIdle { state.value = sprintStartFixture(gap = 1) }
        rule.onNodeWithText("Your last sprint session was yesterday.").performScrollTo().assertIsDisplayed()
        rule.runOnIdle { state.value = sprintStartFixture(gap = 2) }
        rule.onNodeWithText("Your last sprint session was 2 days ago.").performScrollTo().assertIsDisplayed()
        rule.runOnIdle { state.value = sprintStartFixture(gap = 3) }
        rule.onNodeWithText("Your last sprint session was 3 days ago.").assertDoesNotExist()
        rule.runOnIdle { state.value = sprintStartFixture(gap = 1, spacing = 2, reason = SpacingReason.FOR_NOW) }
        rule.onNodeWithText("For now, sprint days work best two days apart. You can train a different day from your plan instead.")
            .performScrollTo().assertIsDisplayed()
    }

    @Test fun `tempo has no Start note or allowance`() {
        rule.setContent { AppTheme { WorkoutSetHost(sprintStartFixture(SprintDose.TEMPO)) } }
        rule.onNodeWithText("Your last sprint session was yesterday.").assertDoesNotExist()
        rule.onNodeWithText(startingSprint).assertDoesNotExist()
        rule.onNodeWithText(substituteSprint).assertDoesNotExist()
    }

    @Test @Config(fontScale = 2f)
    fun largeFontSprintStartNoteAndAllowance() {
        rule.setContent { AppTheme { WorkoutSetHost(sprintStartFixture(SprintDose.SHORTENED)) } }
        rule.onNodeWithText(shortenedSprint).performScrollTo().assertIsDisplayed()
        rule.onNodeWithText("Your last sprint session was yesterday.").performScrollTo().assertIsDisplayed()
        rule.onNodeWithText(startingSprint).performScrollTo().assertIsDisplayed()
    }

    private val shortenedSprint = "You've done more sprint sessions in the last 7 days than this plan has, so today is shortened to 4 reps."
    private val substituteSprint = "You've done more sprint sessions in the last 7 days than this plan has. Today is an easy tempo session instead."
    private val startingSprint = "While you're starting out, sprint days work best three days apart. You can train a different day from your plan instead."

}
