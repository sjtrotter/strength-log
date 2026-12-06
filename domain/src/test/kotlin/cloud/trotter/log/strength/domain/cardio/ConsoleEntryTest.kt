package cloud.trotter.log.strength.domain.cardio

import cloud.trotter.log.strength.domain.model.*
import cloud.trotter.log.strength.domain.progression.CardioEffort
import cloud.trotter.log.strength.domain.progression.RunWalkLadder
import kotlin.test.*

class ConsoleEntryTest {
    private val steady = CardioBlock(CardioActivity.TREADMILL_RUN,
        listOf(CardioSetSpec(CardioRole.WORK, Measure.Time(1500))))
    private fun values(seconds: Int? = 1500) = ConsoleEntry.Values(seconds, null, listOf(true), listOf(null),
        listOf(null), null, false, null, false, null, false, emptyMap(), emptyList(), CardioEffort.EASY)

    @Test fun `steady at plan stores the estimate and its reading provenance`() {
        val result = ConsoleEntry.of(steady, values().copy(numbers = mapOf(MachineNumber.SPEED to 6000.0)), emptyList())
        assertTrue(result.complete)
        assertEquals(2500, result.results.single().metres)
        assertEquals(2500, result.results.single().metresAtEnd)
        assertEquals(1500, result.results.single().secondsAtEnd)
        assertEquals(DistanceSource.ESTIMATED, result.results.single().distanceSource)
        assertEquals(ReadingSource.ESTIMATED, result.results.single().readingSource)
        assertTrue(result.console.planned)
        assertNull(result.console.totalMetres)
        assertFalse(ConsoleEntry.of(steady, values().copy(effort = null), emptyList()).complete)
    }

    @Test fun `over plan clamps unedited readings in both directions without display rounding`() {
        val final = ConsoleEntry.of(steady, values(1501).copy(total = 1006, totalEdited = true), emptyList())
        assertEquals(1006, final.results.single().metresAtEnd)
        assertEquals(ReadingSource.ESTIMATED, final.results.single().readingSource)
        val goal = ConsoleEntry.of(steady, values(1501).copy(atGoal = 1004, atGoalEdited = true), emptyList())
        assertEquals(1004, goal.results.single().metres)
        val over = ConsoleEntry.of(steady, values(1620).copy(atGoal = 1100, atGoalEdited = true,
            total = 1000, totalEdited = true), emptyList())
        assertTrue(over.overDistance)
        assertFalse(final.overDistance)
    }

    @Test fun `rounds floor uses completed sets and intervals never estimate distance`() {
        val ladder = RunWalkLadder.block(1, CardioActivity.TREADMILL_RUN)
        val input = values(1349).copy(rounds = 9, numbers = mapOf(MachineNumber.SPEED to 6000.0))
        val result = ConsoleEntry.of(ladder, input, listOf(MachineEstimate.Past(null, 1500, 3000)))
        assertEquals(1350, result.floor)
        assertFalse(result.complete)
        assertEquals(18, result.results.count { it.status == CardioSetStatus.FINISHED })
        assertEquals(2, result.results.count { it.status == CardioSetStatus.SKIPPED })
        assertNull(result.total)
        assertNull(result.console.totalMetres)
        assertTrue(ConsoleEntry.of(ladder, input.copy(seconds = 1350), emptyList()).complete)
        for (rounds in listOf(-1, 11)) assertFalse(ConsoleEntry.of(ladder, input.copy(rounds = rounds), emptyList()).complete)
    }

    @Test fun `stairs estimates steps and stores a cleared field as absent`() {
        val stairs = steady.copy(activity = CardioActivity.STAIR_CLIMBER)
        val input = values().copy(numbers = mapOf(MachineNumber.STEP_RATE to 60.0))
        val result = ConsoleEntry.of(stairs, input, emptyList())
        assertEquals(1500, result.console.steps)
        assertTrue(result.console.stepsEstimated)
        assertNull(result.results.single().metres)
        assertNull(result.console.totalMetres)
        val cleared = ConsoleEntry.of(stairs, input.copy(stepsEdited = true), emptyList())
        assertNull(cleared.console.steps)
        assertFalse(cleared.console.stepsEstimated)
    }

    @Test fun `distance ended sets floor uses typed seconds and preserves the prescription`() {
        val block = CardioBlock(CardioActivity.ROWER, List(4) {
            CardioSetSpec(CardioRole.WORK, Measure.Distance(500), Measure.Time(110))
        })
        val input = values(400).copy(setChecks = List(4) { true }, setSeconds = List(4) { 100 })
        val result = ConsoleEntry.of(block, input, emptyList())
        assertEquals(400, result.floor)
        assertEquals(block.sets, result.results.map { it.spec })
        assertTrue(result.complete)
        assertFalse(ConsoleEntry.of(block, input.copy(seconds = 399), emptyList()).complete)
    }
}
