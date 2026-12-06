package cloud.trotter.log.strength.wear.ui.console

import androidx.compose.runtime.saveable.Saver
import cloud.trotter.log.strength.domain.cardio.cardioActivityLabel
import cloud.trotter.log.strength.domain.cardio.ConsoleEntry
import cloud.trotter.log.strength.domain.cardio.MachineEstimate
import cloud.trotter.log.strength.domain.cardio.consoleRounds
import cloud.trotter.log.strength.domain.model.*
import cloud.trotter.log.strength.domain.progression.CardioEffort
import cloud.trotter.log.strength.domain.sync.*
import cloud.trotter.log.strength.domain.units.DistanceUnit
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import java.util.Base64

/** New, versioned state; no shipped watch saved-state shape is extended. Canonical units only. */
data class ConsoleDraft(
    val planId: Long?, val dayId: String, val block: WatchCardioBlock, val hints: WatchConsoleHints,
    val seconds: Int, val rounds: Int?, val atGoal: Int? = null, val atGoalEdited: Boolean = false,
    val distance: Int? = null, val distanceEdited: Boolean = false,
    val steps: Int? = null, val stepsEdited: Boolean = false,
    val shown: List<MachineNumber>, val numbers: Map<MachineNumber, Double>, val effort: CardioEffort? = null,
) {
    val unit: DistanceUnit get() = DistanceUnit.entries.firstOrNull { it.symbol == hints.distanceUnit } ?: DistanceUnit.M
    val planned: Int get() = block.sets.sumOf { it.endValue }
    val roundCount: Int? get() = consoleRounds(block.toDomain())?.count
    val remaining: List<MachineNumber> get() = MachineNumber.known(block.toDomain().activity) - shown.toSet()
    fun belongsTo(snapshot: WatchSnapshot): Boolean = planId == snapshot.planId && dayId == snapshot.day.dayId
    fun values() = ConsoleEntry.Values(seconds, rounds, block.sets.map { true }, block.sets.map { null },
        block.sets.map { null }, atGoal, atGoalEdited, distance, distanceEdited, steps, stepsEdited,
        numbers, emptyList(), effort)
    fun outcome(): ConsoleEntry.Outcome = ConsoleEntry.of(block.toDomain(), values(),
        hints.history.map { MachineEstimate.Past(it.level, it.seconds, it.value) })
    val canSave: Boolean get() = outcome().let { it.complete && !it.overDistance }
    fun add(number: MachineNumber): ConsoleDraft = if (number in remaining) copy(shown = shown + number) else this
    fun pickNumber(number: MachineNumber, displayValue: Double?): ConsoleDraft {
        require(number in shown)
        val value = if (number == MachineNumber.SPEED) displayValue?.div(unit.fromMetres(1)) else displayValue
        require(value == null || value in number.bounds)
        return copy(numbers = numbers - number + if (value == null) emptyMap() else mapOf(number to value))
    }
    fun delta(completedAt: Long): ConsoleDelta {
        require(canSave)
        val outcome = outcome()
        return ConsoleDelta(stamp = completedAt, planId = planId, dayId = dayId, block = block,
            startedAt = completedAt - seconds * 1_000L, completedAt = completedAt, seconds = seconds,
            hard = block.sets.any { it.hard }, label = cardioActivityLabel(block.toDomain().activity),
            stepsCompleted = outcome.results.count { it.status != CardioSetStatus.SKIPPED },
            sets = outcome.results.map { result -> WatchCardioSetResult(result.spec.toWatch(), result.status.name,
                result.elapsedSeconds, result.metres, result.distanceSource?.name, result.metresAtEnd,
                result.secondsAtEnd, result.readingSource?.name) }, effort = requireNotNull(effort).name,
            console = outcome.console.toWatch(), finishesDay = hints.finishesDay)
    }

    fun encode(): String = encodeConsoleState {
        writeInt(1)
        writeBoolean(planId != null); planId?.let(::writeLong)
        writeUTF(dayId); writeUTF(SyncCodec.encodeCardioBlock(block)); writeUTF(hints.distanceUnit)
        writeInt(hints.history.size); hints.history.forEach { past ->
            writeBoolean(past.level != null); past.level?.let(::writeDouble); writeInt(past.seconds); writeInt(past.value)
        }
        writeInt(hints.lastNumbers.size); hints.lastNumbers.forEach(::writeUTF)
        writeBoolean(hints.lastLevel != null); hints.lastLevel?.let(::writeDouble); writeBoolean(hints.finishesDay)
        writeInt(seconds); writeNullableInt(rounds); writeNullableInt(atGoal); writeBoolean(atGoalEdited)
        writeNullableInt(distance); writeBoolean(distanceEdited); writeNullableInt(steps); writeBoolean(stepsEdited)
        writeInt(shown.size); shown.forEach { writeUTF(it.name) }
        writeInt(numbers.size); numbers.forEach { (key, value) -> writeUTF(key.name); writeDouble(value) }
        writeUTF(effort?.name.orEmpty())
    }

    companion object {
        fun create(snapshot: WatchSnapshot): ConsoleDraft? {
            val hints = snapshot.consoleHints ?: return null
            val block = snapshot.cardioBlock ?: return null
            val domain = block.toDomain()
            if (!domain.activity.isMachine || domain.sets.any { it.aim != null || it.end !is Measure.Time } ||
                (domain.sets.size != 1 && consoleRounds(domain) == null)) return null
            val known = MachineNumber.known(domain.activity)
            val shown = hints.lastNumbers.mapNotNull { name -> known.firstOrNull { it.name == name } }
                .distinct().ifEmpty { MachineNumber.starters(domain.activity) }
            val level = hints.lastLevel?.takeIf { MachineNumber.LEVEL in shown && it in MachineNumber.LEVEL.bounds }
            return ConsoleDraft(snapshot.planId, snapshot.day.dayId, block, hints, block.sets.sumOf { it.endValue },
                consoleRounds(domain)?.count, shown = shown, numbers = level?.let { mapOf(MachineNumber.LEVEL to it) }.orEmpty())
        }
        fun decode(text: String): ConsoleDraft = decodeConsoleState(text) {
            require(readInt() == 1)
            val plan = if (readBoolean()) readLong() else null
            val day = readUTF(); val block = SyncCodec.decodeCardioBlock(readUTF()); val unit = readUTF()
            val history = List(readInt()) { WatchPast(if (readBoolean()) readDouble() else null, readInt(), readInt()) }
            val last = List(readInt()) { readUTF() }
            val level = if (readBoolean()) readDouble() else null
            val hints = WatchConsoleHints(unit, history, last, level, readBoolean())
            val seconds = readInt(); val rounds = readNullableInt(); val goal = readNullableInt(); val goalEdited = readBoolean()
            val distance = readNullableInt(); val distanceEdited = readBoolean(); val steps = readNullableInt(); val stepsEdited = readBoolean()
            val shown = List(readInt()) { MachineNumber.valueOf(readUTF()) }
            val numbers = List(readInt()) { MachineNumber.valueOf(readUTF()) to readDouble() }.toMap()
            val effort = readUTF().takeIf { it.isNotEmpty() }?.let(CardioEffort::valueOf)
            ConsoleDraft(plan, day, block, hints, seconds, rounds, goal, goalEdited, distance, distanceEdited, steps, stepsEdited, shown, numbers, effort)
        }
        val saver = Saver<ConsoleDraft, String>(save = { it.encode() }, restore = { decode(it) })
    }
}

internal fun encodeConsoleState(write: DataOutputStream.() -> Unit): String {
    val bytes = ByteArrayOutputStream()
    DataOutputStream(bytes).use(write)
    return Base64.getEncoder().encodeToString(bytes.toByteArray())
}
internal fun <T> decodeConsoleState(text: String, read: DataInputStream.() -> T): T =
    DataInputStream(ByteArrayInputStream(Base64.getDecoder().decode(text))).use(read)
private fun DataOutputStream.writeNullableInt(value: Int?) { writeBoolean(value != null); value?.let(::writeInt) }
private fun DataInputStream.readNullableInt(): Int? = if (readBoolean()) readInt() else null
