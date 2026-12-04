package cloud.trotter.log.strength.ui.day

import cloud.trotter.log.strength.domain.cardio.MachineEstimate
import cloud.trotter.log.strength.domain.model.*
import cloud.trotter.log.strength.domain.units.DistanceUnit
import org.junit.Assert.*
import org.junit.Test

class ConsoleLogDraftTest {
    private val timed = CardioBlock(CardioActivity.TREADMILL_RUN, listOf(CardioSetSpec(CardioRole.WORK, Measure.Time(1500))))
    private fun draft(block: CardioBlock = timed, unit: DistanceUnit = DistanceUnit.M) =
        ConsoleLogDraft.create(1, "A", block, unit).copy(effort = "EASY")
    private val ladder = CardioBlock(CardioActivity.TREADMILL_RUN, List(10) {
        listOf(CardioSetSpec(CardioRole.WORK, Measure.Time(60)), CardioSetSpec(CardioRole.RECOVERY, Measure.Time(90)))
    }.flatten())

    @Test fun `empty last time numbers show the activity starters`() {
        val previous = ConsoleReadout(planned = true)
        val draft = ConsoleLogDraft.create(1, "A", timed, DistanceUnit.M, previous)
        assertEquals(machineStarters(timed.activity).map { it.name }, draft.numbers.map { it.key })
        assertTrue(draft.numbers.all { it.text.isEmpty() })
    }

    @Test fun `aims keep the card schedule but use individual readings in the sheet`() {
        val aimed = ladder.copy(sets = ladder.sets.map { if (it.role == CardioRole.WORK) it.copy(aim = Measure.Distance(200)) else it })
        assertEquals(10, machineRounds(aimed)?.count)
        assertNull(consoleRounds(aimed))
        val state = consoleLogState(draft(aimed))
        assertNull(state.draft.rounds)
        assertTrue(state.results.all { it.secondsAtEnd != null })
        assertTrue(state.results.all { it.metresAtEnd == null })
    }

    @Test fun `exact goal stores final provenance on the reading`() {
        val typed = consoleLogState(draft().copy(distanceText = "5000", distanceEdited = true))
        assertTrue(typed.valid)
        assertEquals(5000, typed.results.single().metresAtEnd)
        assertEquals(ReadingSource.TYPED, typed.results.single().readingSource)
        assertEquals(1500, typed.results.single().secondsAtEnd)
        assertTrue(requireNotNull(typed.console).planned)
        val estimate = consoleLogState(draft().copy(numbers = listOf(NumberDraft("SPEED", "6000"))))
        assertEquals(DistanceSource.ESTIMATED, estimate.results.single().distanceSource)
        assertEquals(ReadingSource.ESTIMATED, estimate.results.single().readingSource)
    }

    @Test fun `short steady set keeps its prescribed end and no reached reading`() {
        val state = consoleLogState(draft().copy(secondsText = "10:00", distanceText = "1000", distanceEdited = true))
        assertTrue(state.valid)
        assertEquals(timed.sets.single(), state.results.single().spec)
        assertEquals(CardioSetStatus.FINISHED, state.results.single().status)
        assertNull(state.results.single().secondsAtEnd)
    }

    @Test fun `typed final pulls unedited at-goal down with the 1006 metre clamp`() {
        val block = timed
        val state = consoleLogState(draft(block).copy(secondsText = "25:01", distanceText = "1006", distanceEdited = true))
        assertTrue(state.valid)
        assertEquals(1006, state.results.single().metresAtEnd)
        assertEquals(ReadingSource.ESTIMATED, state.results.single().readingSource)
    }

    @Test fun `typed at-goal above typed final prevents commit`() {
        assertFalse(consoleLogState(draft().copy(secondsText = "27:00", distanceText = "1000", distanceEdited = true,
            atGoalText = "1100", atGoalEdited = true)).valid)
    }

    @Test fun `editing and clearing a suggestion never suggests it again`() {
        val base = draft().copy(numbers = listOf(NumberDraft("SPEED", "6000")))
        assertNotNull(consoleLogState(base).total)
        val edited = consoleLogState(base.copy(distanceEdited = true, distanceText = "2600"))
        assertNull(edited.total)
        assertEquals(DistanceSource.MANUAL, edited.results.single().distanceSource)
        val cleared = consoleLogState(base.copy(distanceEdited = true, distanceText = ""))
        assertEquals("", cleared.distanceText)
        assertNull(cleared.results.single().metres)
    }

    @Test fun `all rounds preserve planned seconds and put overrun on session only`() {
        val state = consoleLogState(draft(ladder).copy(secondsText = "25:30", distanceText = "3000", distanceEdited = true))
        assertTrue(state.valid)
        assertEquals(List(10) { listOf(60, 90) }.flatten(), state.results.map { it.elapsedSeconds })
        assertTrue(state.results.all { it.status == CardioSetStatus.FINISHED })
        assertEquals(3000, state.console?.totalMetres)
    }

    @Test fun `nine rounds skip a whole pair and floor is 22 30`() {
        val state = consoleLogState(draft(ladder).copy(rounds = 9, secondsText = "22:29"))
        assertEquals(1350, state.floor)
        assertFalse(state.valid)
        assertEquals(18, state.results.count { it.status == CardioSetStatus.FINISHED })
        assertEquals(2, state.results.count { it.status == CardioSetStatus.SKIPPED })
        assertTrue(consoleLogState(state.draft.copy(secondsText = "22:30")).valid)
    }

    @Test fun `zero complete rounds preserves typed session time without inventing set work`() {
        val state = consoleLogState(draft(ladder).copy(rounds = 0, secondsText = "1:00"))
        assertTrue(state.valid)
        assertEquals(0, state.floor)
        assertTrue(state.results.all { it.status == CardioSetStatus.SKIPPED && it.elapsedSeconds == 0 })
    }

    @Test fun `four 500 metre sets with 1 50 aims done in 1 40 have floor 6 40`() {
        val block = CardioBlock(CardioActivity.ROWER, List(4) { CardioSetSpec(CardioRole.WORK, Measure.Distance(500), Measure.Time(110)) })
        val draft = draft(block).copy(secondsText = "6:40", setTimes = List(4) { "1:40" }, distanceText = "invalid hidden total", distanceEdited = true)
        val state = consoleLogState(draft)
        assertEquals(400, state.floor)
        assertTrue(state.valid)
        assertFalse(state.showTotal)
        assertNull(state.console?.totalMetres)
        assertEquals(2000, sessionMetres(state.results, state.console))
        assertFalse(consoleLogState(draft.copy(secondsText = "6:39")).valid)
    }

    @Test fun `mixed block floor sums prescribed timed seconds and typed distance seconds`() {
        val block = CardioBlock(CardioActivity.ROWER, listOf(CardioSetSpec(CardioRole.WORK, Measure.Distance(500), Measure.Time(110)),
            CardioSetSpec(CardioRole.RECOVERY, Measure.Time(120)), CardioSetSpec(CardioRole.WORK, Measure.Time(60), Measure.Distance(250))))
        val state = consoleLogState(draft(block).copy(secondsText = "4:40", setTimes = listOf("1:40", "", ""), setDistances = listOf("", "", "260")))
        assertEquals(280, state.floor)
        assertTrue(state.valid)
        assertTrue(state.showTotal)
        assertEquals(listOf(100, 120, 60), state.results.map { it.elapsedSeconds })
        assertEquals(260, state.results.last().metresAtEnd)
        assertFalse(consoleLogState(state.draft.copy(secondsText = "4:39")).valid)
    }

    @Test fun `distance ended set needs a time unless unchecked`() {
        val block = CardioBlock(CardioActivity.ROWER, listOf(CardioSetSpec(CardioRole.WORK, Measure.Distance(500)), CardioSetSpec(CardioRole.RECOVERY, Measure.Time(120))))
        val draft = draft(block).copy(secondsText = "2:00")
        assertFalse(consoleLogState(draft).valid)
        val skipped = consoleLogState(draft.copy(setChecks = listOf(false, true)))
        assertTrue(skipped.valid)
        assertEquals(CardioSetStatus.SKIPPED, skipped.results.first().status)
    }

    @Test fun `interval rate never estimates total distance`() {
        val state = consoleLogState(draft(ladder).copy(numbers = listOf(NumberDraft("SPEED", "6000"))))
        assertNull(state.total)
        assertNull(state.console?.totalMetres)
    }

    @Test fun `RPE is required and known numbers respect canonical bounds`() {
        assertFalse(consoleLogState(draft().copy(effort = null)).valid)
        assertFalse(consoleLogState(draft().copy(numbers = listOf(NumberDraft("HEART_RATE", "300")))).valid)
        val state = consoleLogState(draft(unit = DistanceUnit.MI).copy(numbers = listOf(NumberDraft("SPEED", "6"))))
        assertTrue(state.valid)
        assertEquals(9656.064, requireNotNull(state.console).numbers[MachineNumber.SPEED]!!, 0.01)
    }

    @Test fun `history level and rate and reading use estimator precedence`() {
        val history = listOf(MachineEstimate.Past(8.0, 1500, 3000))
        val base = draft().copy(numbers = listOf(NumberDraft("LEVEL", "8")))
        assertEquals(MachineEstimate.Source.HISTORY, consoleLogState(base, history).total?.source)
        val rate = base.copy(numbers = base.numbers + NumberDraft("SPEED", "6000"))
        assertEquals(MachineEstimate.Source.RATE, consoleLogState(rate, history).total?.source)
        val reading = rate.copy(secondsText = "27:00", atGoalText = "4000", atGoalEdited = true)
        assertEquals(MachineEstimate.Source.READING, consoleLogState(reading, history).total?.source)
    }
    @Test fun `stairs estimate steps from history and never populate distance`() {
        val stairs = timed.copy(activity = CardioActivity.STAIR_CLIMBER)
        val base = draft(stairs).copy(numbers = listOf(NumberDraft("LEVEL", "8")))
        val history = listOf(MachineEstimate.Past(8.0, 1500, 1200))
        val state = consoleLogState(base, history)
        assertTrue(state.valid)
        assertEquals("1200", state.stepsText)
        assertEquals(1200, state.console?.steps)
        assertTrue(requireNotNull(state.console).stepsEstimated)
        assertNull(state.results.single().metres)
        assertNull(state.results.single().metresAtEnd)
        assertNull(state.console?.totalMetres)
        val cleared = consoleLogState(base.copy(stepsEdited = true), history)
        assertNull(cleared.console?.steps)
        assertFalse(requireNotNull(cleared.console).stepsEstimated)
        assertFalse(consoleLogState(base.copy(stepsText = "100001", stepsEdited = true)).valid)
        assertFalse(consoleLogState(base.copy(effort = null), history).valid)
    }

}
