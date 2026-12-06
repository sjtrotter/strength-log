package cloud.trotter.log.strength.ui.day

import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.unit.dp
import cloud.trotter.log.strength.data.db.entity.Slot
import cloud.trotter.log.strength.ui.theme.AppTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w411dp-h891dp")
class DaySheetTest {
    @get:Rule val rule = createComposeRule()

    @Test fun reportProblemBeforeStartWithoutChanges() {
        val base = workoutDaySheetFixture()
        val state = base.copy(beforeStart = true, runOpen = false,
            exercises = base.exercises.map { card -> card.copy(rows = card.rows.map { row ->
                row.copy(done = false, partner = row.partner?.copy(done = false))
            }) })
        assertMenuAndReport(state, listOf("Edit day", "Report a problem"))
    }

    @Test fun reportProblemBeforeStartWithDraftChanges() {
        val base = workoutDaySheetFixture()
        val state = base.copy(beforeStart = true,
            exercises = base.exercises.map { card -> card.copy(rows = card.rows.map { row ->
                row.copy(done = false, partner = row.partner?.copy(done = false))
            }) })
        assertMenuAndReport(state, listOf("Edit day", "Drop today's changes", "Report a problem"))
    }

    @Test fun reportProblemWhileRunning() {
        assertMenuAndReport(workoutDaySheetFixture(),
            listOf("Edit day", "Clear today's checks", "Discard workout", "Report a problem"))
    }

    @Test fun reportProblemWhenAllSetsAreLogged() {
        assertMenuAndReport(workoutSetLastSetFixture().copy(runOpen = true),
            listOf("Edit day", "Clear today's checks", "Discard workout", "Report a problem"))
    }

    private fun assertMenuAndReport(state: DayUiState, expectedItems: List<String>) {
        var reports = 0
        var dismissals = 0
        var otherActions = 0
        rule.setContent { AppTheme {
            DaySheet(state, workoutActions(),
                onEditDay = { otherActions++ },
                onClearChecks = { otherActions++ },
                onDismiss = { dismissals++ },
                onDiscardWorkout = { otherActions++ },
                onReportProblem = {
                    assertEquals(1, dismissals)
                    reports++
                })
        } }
        rule.onNodeWithContentDescription("More").performClick()
        val menuLabels = listOf("Edit day", "Clear today's checks", "Discard workout", "Drop today's changes", "Report a problem")
        menuLabels.forEach { label ->
            rule.onAllNodesWithText(label).assertCountEquals(if (label in expectedItems) 1 else 0)
        }
        val itemTops = expectedItems.map { label ->
            rule.onNodeWithText(label).assertIsDisplayed().fetchSemanticsNode().boundsInRoot.top
        }
        assertTrue(itemTops.zipWithNext().all { (first, second) -> first < second })
        rule.onNodeWithText("Report a problem").performClick()
        rule.onNodeWithText("Report a problem").assertDoesNotExist()
        rule.runOnIdle {
            assertEquals(1, reports)
            assertEquals(1, dismissals)
            assertEquals(0, otherActions)
        }
    }

    @Test fun pairBenchAndCardioRowsSelectAndDismiss() {
        var selected: String? = null
        var dismissals = 0
        rule.setContent { AppTheme {
            DaySheet(workoutDaySheetFixture(), workoutActions().copy(onSelectWorkoutLift = { selected = it }),
                {}, {}, { dismissals++ })
        } }
        rule.onNodeWithText("Day A").assertIsDisplayed()
        rule.onNodeWithText("Squat focus, 3 of 21 sets").assertIsDisplayed()
        rule.onNodeWithText("Superset").assertIsDisplayed()
        rule.onNodeWithText("DB Bench Press + Seated Cable Row").assertIsDisplayed()
        rule.onNodeWithText("Round 2 of 3, now").assertIsDisplayed()
        rule.onAllNodesWithText("6 sets").assertCountEquals(2)
        rule.onNodeWithText("Zone 2").assertIsDisplayed()
        rule.onNodeWithText("Barbell Bench Press").performClick()
        rule.runOnIdle {
            assertEquals("exercise:2", selected)
            assertEquals(1, dismissals)
        }
        rule.onNodeWithText("Zone 2").performClick()
        rule.runOnIdle { assertEquals("cardio", selected) }
        rule.onNodeWithText("Keep screen on").assertDoesNotExist()
    }

    @Test fun finishedLiftShowsDoneAndDayActionsCloseTheSheet() {
        val base = workoutDaySheetFixture()
        val state = base.copy(exercises = base.exercises.map {
            if (it.programExerciseId == 2L) it.copy(allDone = true, rows = it.rows.map { row -> row.copy(done = true) }) else it
        })
        var edits = 0
        var clears = 0
        var dismissals = 0
        var discards = 0
        rule.setContent { AppTheme {
            DaySheet(state, workoutActions(), { edits++ }, { clears++ }, { dismissals++ }, { discards++ })
        } }
        rule.onNodeWithText("Done").assertIsDisplayed()
        rule.onNodeWithContentDescription("More").performClick()
        rule.onNodeWithText("Edit day").performClick()
        rule.onNodeWithContentDescription("More").performClick()
        rule.onNodeWithText("Clear today's checks").performClick()
        rule.onNodeWithContentDescription("More").performClick()
        rule.onNodeWithText("Discard workout").performClick()
        rule.runOnIdle {
            assertEquals(1, edits)
            assertEquals(1, clears)
            assertEquals(3, dismissals)
            assertEquals(1, discards)
        }
    }

    @Test fun selectedPlainLiftShowsProgress() {
        val base = workoutLiftSheetFixture()
        rule.setContent { AppTheme { DaySheet(base, workoutActions(), {}, {}, {}) } }
        rule.onNodeWithText("2 of 6, now").assertIsDisplayed()
    }

    @Test fun skippedLiftKeepsItsPositionAndBringBackUsesItsSlot() {
        val base = workoutDaySheetFixture()
        val skipped = base.exercises[1]
        var restored: Pair<Long, String>? = null
        val state = base.copy(exercises = base.exercises.filterNot { it.programExerciseId == skipped.programExerciseId },
            skippedLifts = listOf(SkippedLift(skipped.programExerciseId, skipped.position, skipped.title)))
        rule.setContent { AppTheme {
            DaySheet(state, workoutActions().copy(onRestoreSkipped = { id, half -> restored = id to half }), {}, {}, {})
        } }
        rule.onNodeWithText("Skipped").assertIsDisplayed()
        val before = rule.onNodeWithText("Barbell Back Squat").fetchSemanticsNode().boundsInRoot.top
        val middle = rule.onNodeWithText("Barbell Bench Press").fetchSemanticsNode().boundsInRoot.top
        val after = rule.onNodeWithText("DB Bench Press + Seated Cable Row").fetchSemanticsNode().boundsInRoot.top
        rule.runOnIdle { assertTrue(before < middle && middle < after) }
        rule.onNodeWithText("Bring back").assertHeightIsAtLeast(48.dp).performClick()
        rule.runOnIdle { assertEquals(skipped.programExerciseId to Slot.MAIN, restored) }
    }

}
