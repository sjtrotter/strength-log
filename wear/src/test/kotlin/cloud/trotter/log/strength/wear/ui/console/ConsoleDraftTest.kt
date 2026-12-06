package cloud.trotter.log.strength.wear.ui.console

import androidx.compose.runtime.saveable.SaverScope
import cloud.trotter.log.strength.domain.cardio.ConsoleEntry
import cloud.trotter.log.strength.domain.cardio.MachineEstimate
import cloud.trotter.log.strength.domain.model.*
import cloud.trotter.log.strength.domain.progression.CardioEffort
import cloud.trotter.log.strength.domain.sync.*
import cloud.trotter.log.strength.domain.units.DistanceUnit
import kotlin.test.*

class ConsoleDraftTest {
    @Test fun `values and results use the shared mapping and survive the delta wire`() {
        val draft = savableConsoleDraft().copy(seconds = 1800, atGoal = 4000, atGoalEdited = true)
        val shared = ConsoleEntry.of(draft.block.toDomain(), draft.values(), draft.hints.history.map { MachineEstimate.Past(it.level, it.seconds, it.value) })
        assertEquals(shared, draft.outcome())
        val delta = SyncCodec.decodeConsole(SyncCodec.encodeConsole(draft.delta(2_000_000)))
        assertEquals(shared.results, delta.sets.map { it.toDomain() })
        assertEquals(shared.console.copy(planned = false), delta.console.toDomain())
        assertEquals(200_000L, delta.startedAt)
        assertEquals(2_000_000L, delta.stamp)
        assertEquals("GOOD", delta.effort)
        assertTrue(delta.finishesDay)
    }
    @Test fun `live estimates change until confirmed and blank stores no value`() {
        val draft = consoleDraft()
        assertEquals(4000, draft.outcome().total?.value)
        assertEquals(4800, draft.copy(seconds = 1800).outcome().total?.value)
        val picked = draft.picked(DISTANCE, 2.5)
        assertTrue(picked.distanceEdited)
        assertNull(picked.outcome().total)
        assertEquals(4023, picked.distance)
        val blank = picked.picked(DISTANCE, null)
        assertNull(blank.distance)
        assertNull(blank.outcome().total)
        assertNull(blank.outcome().results.single().metres)
        assertNull(draft.picked(MachineNumber.SPEED.name, null).numbers[MachineNumber.SPEED])
    }
    @Test fun `completed rounds floor disables Save and efforts are required`() {
        val draft = consoleDraft(intervals = true)
        assertFalse(draft.canSave)
        val ready = draft.copy(effort = CardioEffort.EASY)
        assertEquals(1500, ready.outcome().floor)
        assertTrue(ready.canSave)
        assertFalse(ready.copy(seconds = 1499).canSave)
        assertFalse(ready.copy(rounds = -1).canSave)
        assertFalse(ready.copy(rounds = 11).canSave)
        assertEquals(0, ready.picked(ROUNDS, -20.0).rounds)
        assertEquals(10, ready.picked(ROUNDS, 40.0).rounds)
        assertNull(ready.outcome().total)
    }
    @Test fun `only Level is prefilled and last keys replace the starters`() {
        val snapshot = consoleSnapshot("STATIONARY_BIKE").let { it.copy(consoleHints = it.consoleHints!!.copy(lastNumbers = listOf("LEVEL", "WATTS", "HEART_RATE"))) }
        val draft = assertNotNull(ConsoleDraft.create(snapshot))
        assertEquals(listOf(MachineNumber.LEVEL, MachineNumber.WATTS, MachineNumber.HEART_RATE), draft.shown)
        assertEquals(mapOf(MachineNumber.LEVEL to 8.0), draft.numbers)
        assertEquals(listOf(MachineNumber.SPEED, MachineNumber.INCLINE), consoleDraft().shown)
        assertTrue(consoleDraft().numbers.isEmpty())
    }
    @Test fun `at-goal above the final distance blocks Save`() {
        val draft = savableConsoleDraft().copy(seconds = 1800, atGoal = 4500, atGoalEdited = true, distance = 4000, distanceEdited = true)
        assertTrue(draft.outcome().overDistance)
        assertFalse(draft.canSave)
        assertTrue(draft.copy(distance = 4800).canSave)
    }
    @Test fun `saver round trip retains blanks edits hints and effort`() {
        val original = consoleDraft("STATIONARY_BIKE").add(MachineNumber.WATTS).pickNumber(MachineNumber.WATTS, 125.0)
            .copy(distanceEdited = true, effort = CardioEffort.HARD)
        val scope = object : SaverScope { override fun canBeSaved(value: Any) = true }
        val saved = with(ConsoleDraft.saver) { assertNotNull(scope.save(original)) }
        assertEquals(original, ConsoleDraft.saver.restore(saved))
        assertEquals(original.outcome(), ConsoleDraft.decode(saved).outcome())
    }
    @Test fun `aims and distance ends stay phone only`() {
        val snap = consoleSnapshot()
        val block = requireNotNull(snap.cardioBlock)
        val spec = block.sets.single()
        assertNull(ConsoleDraft.create(snap.copy(consoleHints = null)))
        assertNull(ConsoleDraft.create(snap.copy(cardioBlock = block.copy(sets = listOf(spec.copy(aimKind = "DISTANCE", aimValue = 1000))))))
        assertNull(ConsoleDraft.create(snap.copy(cardioBlock = block.copy(sets = listOf(spec.copy(endKind = "DISTANCE", endValue = 1000))))))
    }
    @Test fun `distance split and count column combinations are canonical including their upper edge`() {
        listOf("TREADMILL_RUN", "ROWER", "STAIR_CLIMBER").forEach { activity ->
            val draft = consoleDraft(activity)
            val field = if (activity == "STAIR_CLIMBER") STEPS else DISTANCE
            val spec = consolePickerSpec(draft, field)
            (spec.ticks.filter { it > 0 }.take(2) + spec.ticks.takeLast(2)).forEach { tick ->
                val digits = spec.digits(tick)
                assertEquals(tick, digits.zip(spec.divisors).sumOf { (digit, divisor) -> digit * divisor })
                val value = spec.display(tick)
                val result = draft.picked(field, value)
                if (field == STEPS) assertTrue(result.steps!! in 1..100_000) else assertTrue(result.distance!! in 1..200_000)
            }
        }
        val rower = consoleDraft("ROWER")
        val split = consolePickerSpec(rower, "SPLIT")
        assertEquals(listOf(0), split.options(1, listOf(10)))
        assertEquals(listOf(0), consolePickerSpec(consoleDraft().copy(hints = consoleDraft().hints.copy(distanceUnit = "km")), DISTANCE).options(1, listOf(200)))
    }
    @Test fun `distance hundredths retain their indexes between zero and one whole unit`() {
        val spec = consolePickerSpec(consoleDraft(), DISTANCE)
        assertEquals((0..99).toList(), spec.options(1, listOf(0)))
        assertEquals(spec.options(1, listOf(0)), spec.options(1, listOf(1)))
        assertNull(consoleDraft().picked(DISTANCE, 0.0).distance)
    }
    @Test fun `an unknown distance symbol falls back to metres`() {
        val original = consoleDraft()
        val draft = original.copy(hints = original.hints.copy(distanceUnit = "future-unit"))
        assertEquals(DistanceUnit.M, draft.unit)
        assertEquals("4,000 m", draft.distanceText(4000))
        assertTrue(consolePickerSpec(draft, DISTANCE).ticks.isNotEmpty())
    }
}
