package cloud.trotter.log.strength.ui.day

import android.os.Parcelable
import cloud.trotter.log.strength.data.serialization.CardioBlockJson
import cloud.trotter.log.strength.domain.cardio.MachineEstimate
import cloud.trotter.log.strength.domain.model.*
import cloud.trotter.log.strength.domain.progression.FinishedRule
import cloud.trotter.log.strength.domain.units.DistanceUnit
import kotlinx.parcelize.Parcelize

@Parcelize
data class NumberDraft(val key: String, val text: String) : Parcelable
@Parcelize
data class CustomDraft(val name: String, val text: String) : Parcelable

/** Separate from every previously shipped Parcelable. Estimates are derived, never saved here. */
@Parcelize
data class ConsoleLogDraft(
    val planId: Long, val dayId: String, val blockJson: String,
    val secondsText: String, val rounds: Int?, val setChecks: List<Boolean>,
    val setTimes: List<String>, val setDistances: List<String>,
    val atGoalText: String = "", val atGoalEdited: Boolean = false,
    val distanceText: String = "", val distanceEdited: Boolean = false,
    val stepsText: String = "", val stepsEdited: Boolean = false,
    val numbers: List<NumberDraft> = emptyList(), val custom: List<CustomDraft> = emptyList(),
    val effort: String? = null, val note: String = "", val committing: Boolean = false,
    val startedAt: Long? = null, val completedAt: Long? = null, val sessionId: Long? = null,
    val unitName: String = DistanceUnit.MI.name,
    val timeEdited: Boolean = false,
) : Parcelable {
    val block: CardioBlock get() = requireNotNull(CardioBlockJson.decode(blockJson))
    val unit: DistanceUnit get() = DistanceUnit.forActivity(DistanceUnit.valueOf(unitName), block.activity)

    companion object {
        fun create(planId: Long, dayId: String, block: CardioBlock, unit: DistanceUnit,
                   previous: ConsoleReadout? = null): ConsoleLogDraft {
            val rounds = consoleRounds(block)
            val shown = previous?.numbers?.keys?.toList()?.takeIf { it.isNotEmpty() } ?: machineStarters(block.activity)
            return ConsoleLogDraft(planId, dayId, CardioBlockJson.encode(block),
                if (block.sets.size > 1 || block.openEnded) formatCardioTime(block.sets.sumOf {
                    (it.end as? Measure.Time)?.seconds ?: (it.aim as? Measure.Time)?.seconds ?: 0
                }) else "",
                rounds?.count, block.sets.map { true }, block.sets.map { "" }, block.sets.map { "" },
                distanceText = (block.sets.singleOrNull()?.end as? Measure.Distance)?.metres
                    ?.let(DistanceUnit.forActivity(unit, block.activity)::inputText).orEmpty(),
                distanceEdited = block.sets.singleOrNull()?.end is Measure.Distance,
                numbers = shown.map { NumberDraft(it.name, if (it == MachineNumber.LEVEL) previous?.numbers?.get(it)?.let(::numberText).orEmpty() else "") },
                unitName = unit.name)
        }
    }
}

internal fun machineStarters(activity: CardioActivity): List<MachineNumber> = MachineNumber.starters(activity)

internal fun numberText(value: Double): String = cloud.trotter.log.strength.domain.units.WeightStepper.format(value)

internal data class MachineRounds(val first: Int, val count: Int, val work: Int, val recovery: Int)

/** Only a repeated timed WORK/RECOVERY pair has a clock schedule. */
internal fun machineRounds(block: CardioBlock): MachineRounds? {
    val sets = block.sets
    if (sets.size < 2 || sets.any { it.end !is Measure.Time }) return null
    val first = if (sets.first().role == CardioRole.WARMUP) 1 else 0
    val last = sets.size - if (sets.last().role == CardioRole.COOLDOWN) 1 else 0
    val body = sets.subList(first, last)
    if (body.size < 2 || body.size % 2 != 0) return null
    val pair = body.take(2)
    if (pair[0].role != CardioRole.WORK || pair[1].role != CardioRole.RECOVERY ||
        body.chunked(2).any { it != pair }) return null
    return MachineRounds(first, body.size / 2, (pair[0].end as Measure.Time).seconds, (pair[1].end as Measure.Time).seconds)
}

/** Aims need individual readings in the sheet, even when the card can show a rounds schedule. */
internal fun consoleRounds(block: CardioBlock): MachineRounds? = machineRounds(block)?.takeIf { block.sets.all { it.aim == null } }

data class ConsoleLogState(
    val draft: ConsoleLogDraft, val results: List<CardioSetResult>, val console: ConsoleReadout?,
    val total: MachineEstimate.Estimate?, val atGoal: MachineEstimate.Estimate?,
    val distanceText: String, val atGoalText: String, val floor: Int, val valid: Boolean,
    val overDistance: Boolean, val historyCount: Int,
    val stepsText: String = "", val stepsEstimate: MachineEstimate.Estimate? = null,
) {
    val showTotal: Boolean get() = draft.block.activity != CardioActivity.STAIR_CLIMBER &&
        (draft.block.sets.size == 1 || results.any { it.status != CardioSetStatus.SKIPPED && it.metres == null })
}

internal fun consoleLogState(draft: ConsoleLogDraft, history: List<MachineEstimate.Past> = emptyList()): ConsoleLogState {
    val block = draft.block
    val unit = draft.unit
    val stairs = block.activity == CardioActivity.STAIR_CLIMBER
    fun metres(text: String): Int? = text.toDoubleOrNull()?.takeIf { it.isFinite() && it > 0 && it <= unit.fromMetres(200_000) }
        ?.let(unit::toMetres)?.takeIf { it in 1..200_000 }
    fun seconds(text: String): Int? = parseSheetDuration(text)?.toInt()?.takeIf { it in 1..86_400 }
    val time = seconds(draft.secondsText)
    val numbers = draft.numbers.mapNotNull { row ->
        val key = MachineNumber.entries.firstOrNull { it.name == row.key } ?: return@mapNotNull null
        val value = when (key) {
            MachineNumber.SPEED -> row.text.toDoubleOrNull()?.div(unit.fromMetres(1))
            MachineNumber.SPLIT -> seconds(row.text)?.toDouble()
            else -> row.text.toDoubleOrNull()
        }
        value?.takeIf { it.isFinite() && it in key.bounds }?.let { key to it }
    }.toMap()
    val custom = draft.custom.mapNotNull { row -> row.text.toDoubleOrNull()?.takeIf { it.isFinite() && kotlin.math.abs(it) <= 1_000_000 }
        ?.takeIf { row.name == row.name.trim() && row.name.length in 1..24 }?.let { CustomNumber(row.name, it) } }
    val single = block.sets.singleOrNull()
    val planned = (single?.end as? Measure.Time)?.seconds ?: 0
    val input = MachineEstimate.Input(block.activity, planned, time, true, numbers[MachineNumber.SPEED],
        numbers[MachineNumber.SPLIT]?.toInt(), numbers[MachineNumber.STEP_RATE], numbers[MachineNumber.LEVEL],
        metres(draft.atGoalText).takeIf { draft.atGoalEdited && (time ?: 0) > planned },
        metres(draft.distanceText).takeIf { draft.distanceEdited }, history)
    val stepsEstimate = if (stairs && !draft.stepsEdited) MachineEstimate.total(input.copy(steady = single != null,
        plannedSeconds = if (single != null) planned else block.sets.sumOf { (it.end as Measure.Time).seconds }, atGoal = null, total = null)) else null
    val stepsText = if (draft.stepsEdited) draft.stepsText else stepsEstimate?.value?.toString().orEmpty()
    val steps = stepsText.toIntOrNull()?.takeIf { it in 1..100_000 }
    val totalEstimate = if (!stairs && single?.end is Measure.Time && !draft.distanceEdited) MachineEstimate.total(input) else null
    val goalEstimate = if (!stairs && single?.end is Measure.Time && !draft.atGoalEdited && (time ?: 0) > planned) MachineEstimate.atGoal(input) else null
    val distanceText = if (draft.distanceEdited) draft.distanceText else totalEstimate?.value?.let(unit::inputText).orEmpty()
    val goalText = if (draft.atGoalEdited) draft.atGoalText else goalEstimate?.value?.let(unit::inputText).orEmpty()
    // Keep canonical estimates: display precision must never round the clamp away.
    val total = if (stairs) null else if (draft.distanceEdited) metres(distanceText) else totalEstimate?.value
    val goal = if (stairs) null else if (draft.atGoalEdited) metres(goalText) else goalEstimate?.value
    val over = single?.end is Measure.Time && (time ?: 0) > planned && goal != null && total != null && goal > total
    val rounds = consoleRounds(block)
    fun checked(index: Int): Boolean = if (rounds == null) draft.setChecks.getOrElse(index) { false } else when {
        index < rounds.first -> true
        index < rounds.first + rounds.count * 2 -> (index - rounds.first) / 2 < (draft.rounds ?: 0)
        else -> draft.rounds == rounds.count
    }
    val results = block.sets.mapIndexed { index, spec ->
        if (single != null) {
            val elapsed = time ?: 0
            val source = total?.let { if (totalEstimate != null) DistanceSource.ESTIMATED else DistanceSource.MANUAL }
            when (val end = spec.end) {
                is Measure.Time -> {
                    val atEnd = if (elapsed == end.seconds) total else goal.takeIf { elapsed > end.seconds }
                    CardioSetResult(spec, CardioSetStatus.FINISHED, elapsed, total, source,
                        atEnd, end.seconds.takeIf { elapsed >= it }, atEnd?.let {
                            if ((elapsed == end.seconds && totalEstimate != null) || (elapsed > end.seconds && goalEstimate != null)) ReadingSource.ESTIMATED else ReadingSource.TYPED
                        })
                }
                is Measure.Distance -> {
                    val finished = (total ?: 0) >= end.metres
                    val atTime = if (total == end.metres) time else seconds(draft.atGoalText).takeIf { finished }
                    CardioSetResult(spec, if (finished) CardioSetStatus.FINISHED else CardioSetStatus.SHORTENED,
                        elapsed, total, source, end.metres.takeIf { finished }, atTime, atTime?.let { ReadingSource.TYPED })
                }
            }
        } else if (!checked(index)) CardioSetResult(spec, CardioSetStatus.SKIPPED, 0)
        else when (val end = spec.end) {
            is Measure.Time -> {
                val distance = metres(draft.setDistances.getOrElse(index) { "" })
                FinishedRule.atEnd(CardioSetResult(spec, CardioSetStatus.FINISHED, end.seconds, distance,
                    distance?.let { DistanceSource.MANUAL })).let { it.copy(readingSource = distance?.let { ReadingSource.TYPED }) }
            }
            is Measure.Distance -> {
                val elapsed = seconds(draft.setTimes.getOrElse(index) { "" }) ?: 0
                CardioSetResult(spec, CardioSetStatus.FINISHED, elapsed, end.metres, DistanceSource.MANUAL,
                    end.metres, elapsed, ReadingSource.TYPED)
            }
        }
    }
    val floor = if (single == null) results.sumOf { it.elapsedSeconds } else 1
    val showTotal = single == null && results.any { it.status != CardioSetStatus.SKIPPED && it.metres == null }
    val console = ConsoleReadout(planned = true, totalMetres = total.takeIf { showTotal }, steps = steps.takeIf { stairs },
        stepsEstimated = stairs && stepsEstimate != null, numbers = numbers, custom = custom)
    val singleEnd = single?.end
    val fieldsValid = (!stairs || stepsText.isBlank() || steps != null) && draft.numbers.all { it.text.isBlank() || numbers.containsKey(MachineNumber.valueOf(it.key)) } &&
        draft.custom.count { it.text.isNotBlank() } == custom.size &&
        (single == null && !showTotal || distanceText.isBlank() || total != null) &&
        (single?.end !is Measure.Time || (time ?: 0) <= planned || goalText.isBlank() || goal != null) &&
        (single?.end !is Measure.Distance || total != null) &&
        (singleEnd !is Measure.Distance || (total ?: 0) <= singleEnd.metres || draft.atGoalText.isBlank() ||
            seconds(draft.atGoalText)?.let { it <= (time ?: 0) } == true) &&
        results.indices.all { index ->
            val row = results[index]
            row.status == CardioSetStatus.SKIPPED || single != null || when (row.spec.end) {
                is Measure.Distance -> row.elapsedSeconds > 0
                is Measure.Time -> draft.setDistances[index].isBlank() || row.metres != null
            }
        }
    return ConsoleLogState(draft, results, console, totalEstimate, goalEstimate, distanceText, goalText, floor,
        fieldsValid && !over && time != null && time >= floor && draft.effort in listOf("EASY", "GOOD", "HARD") &&
            (rounds == null || draft.rounds != null && draft.rounds in 0..rounds.count), over, MachineEstimate.historyCount(input), stepsText, stepsEstimate)
}

/** Number fields used by past entry and History have a separate saved-state value. */
@Parcelize
data class ConsoleNumbersDraft(val numbers: List<NumberDraft>, val custom: List<CustomDraft>, val unitName: String) : Parcelable {
    fun readout(activity: CardioActivity): ConsoleReadout? {
        val block = CardioBlock(activity, listOf(CardioSetSpec(CardioRole.WORK, Measure.Time(60))))
        val state = consoleLogState(ConsoleLogDraft.create(0, "", block, DistanceUnit.valueOf(unitName))
            .copy(numbers = numbers, custom = custom, effort = "EASY"))
        return state.console?.copy(planned = false).takeIf { state.valid }
    }
    companion object {
        fun create(activity: CardioActivity, unit: DistanceUnit, console: ConsoleReadout? = null): ConsoleNumbersDraft {
            val displayUnit = DistanceUnit.forActivity(unit, activity)
            val keys = console?.numbers?.keys?.toList() ?: machineStarters(activity)
            return ConsoleNumbersDraft(keys.map { key ->
                val value = console?.numbers?.get(key)
                NumberDraft(key.name, value?.let { when (key) {
                    MachineNumber.SPEED -> numberText(it * displayUnit.fromMetres(1))
                    MachineNumber.SPLIT -> formatCardioTime(it.toInt())
                    else -> numberText(it)
                } }.orEmpty())
            }, console?.custom?.map { CustomDraft(it.name, numberText(it.value)) }.orEmpty(), unit.name)
        }
    }
}

@Parcelize
data class MachineBlockDraft(val planId: Long, val dayId: String, val sourceBlockJson: String, val blockJson: String) : Parcelable

@Parcelize
data class ConsoleStepsDraft(val text: String = "", val estimated: Boolean = false) : Parcelable {
    val steps: Int? get() = text.toIntOrNull()?.takeIf { it in 1..100_000 }
    val valid: Boolean get() = text.isBlank() || steps != null
    fun apply(console: ConsoleReadout): ConsoleReadout = console.copy(steps = steps, stepsEstimated = estimated && steps != null)

    companion object {
        fun from(console: ConsoleReadout?): ConsoleStepsDraft =
            ConsoleStepsDraft(console?.steps?.toString().orEmpty(), console?.stepsEstimated == true)
    }
}
