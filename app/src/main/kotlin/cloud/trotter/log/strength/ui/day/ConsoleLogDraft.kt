package cloud.trotter.log.strength.ui.day

import android.os.Parcelable
import cloud.trotter.log.strength.data.serialization.CardioBlockJson
import cloud.trotter.log.strength.domain.cardio.MachineEstimate
import cloud.trotter.log.strength.domain.model.*
import cloud.trotter.log.strength.domain.progression.CardioEffort
import cloud.trotter.log.strength.domain.cardio.ConsoleEntry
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

internal fun machineRounds(block: CardioBlock) = cloud.trotter.log.strength.domain.cardio.machineRounds(block)
internal fun consoleRounds(block: CardioBlock) = cloud.trotter.log.strength.domain.cardio.consoleRounds(block)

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
    val outcome = ConsoleEntry.of(block, ConsoleEntry.Values(
        time, draft.rounds, draft.setChecks, draft.setTimes.map(::seconds), draft.setDistances.map(::metres),
        if (block.sets.singleOrNull()?.end is Measure.Distance) seconds(draft.atGoalText) else metres(draft.atGoalText),
        draft.atGoalEdited, metres(draft.distanceText), draft.distanceEdited,
        draft.stepsText.toIntOrNull()?.takeIf { it in 1..100_000 }, draft.stepsEdited,
        numbers, custom, CardioEffort.entries.firstOrNull { it.name == draft.effort },
    ), history)
    val single = block.sets.singleOrNull()
    val planned = (single?.end as? Measure.Time)?.seconds ?: 0
    val stepsEstimate = outcome.steps
    val stepsText = if (draft.stepsEdited) draft.stepsText else stepsEstimate?.value?.toString().orEmpty()
    val steps = outcome.console.steps
    val totalEstimate = outcome.total
    val goalEstimate = outcome.atGoal
    val distanceText = if (draft.distanceEdited) draft.distanceText else totalEstimate?.value?.let(unit::inputText).orEmpty()
    val goalText = if (draft.atGoalEdited) draft.atGoalText else goalEstimate?.value?.let(unit::inputText).orEmpty()
    val total = if (stairs) null else if (draft.distanceEdited) metres(distanceText) else totalEstimate?.value
    val goal = if (stairs) null else if (draft.atGoalEdited) metres(goalText) else goalEstimate?.value
    val results = outcome.results
    val showTotal = single == null && results.any { it.status != CardioSetStatus.SKIPPED && it.metres == null }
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
    return ConsoleLogState(draft, results, outcome.console, totalEstimate, goalEstimate, distanceText, goalText, outcome.floor,
        fieldsValid && outcome.complete && !outcome.overDistance, outcome.overDistance, outcome.historyCount, stepsText, stepsEstimate)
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
