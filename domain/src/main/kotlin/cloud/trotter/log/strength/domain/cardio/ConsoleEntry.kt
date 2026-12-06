package cloud.trotter.log.strength.domain.cardio

import cloud.trotter.log.strength.domain.model.*
import cloud.trotter.log.strength.domain.progression.CardioEffort
import cloud.trotter.log.strength.domain.progression.FinishedRule

/** Maps parsed console values to results. Text parsing belongs to the input adapter. */
object ConsoleEntry {
    data class Values(
        val seconds: Int?, val rounds: Int?, val setChecks: List<Boolean>, val setSeconds: List<Int?>,
        val setMetres: List<Int?>, val atGoal: Int?, val atGoalEdited: Boolean, val total: Int?,
        val totalEdited: Boolean, val steps: Int?, val stepsEdited: Boolean,
        val numbers: Map<MachineNumber, Double>, val custom: List<CustomNumber>, val effort: CardioEffort?,
    )
    data class Outcome(
        val results: List<CardioSetResult>, val console: ConsoleReadout, val total: MachineEstimate.Estimate?,
        val atGoal: MachineEstimate.Estimate?, val steps: MachineEstimate.Estimate?, val floor: Int,
        val overDistance: Boolean, val complete: Boolean, val historyCount: Int,
    )

    fun of(block: CardioBlock, values: Values, history: List<MachineEstimate.Past>): Outcome {
        val time = values.seconds
        val stairs = block.activity == CardioActivity.STAIR_CLIMBER
        val numbers = values.numbers
        val custom = values.custom
        val single = block.sets.singleOrNull()
        val planned = (single?.end as? Measure.Time)?.seconds ?: 0
        val input = MachineEstimate.Input(block.activity, planned, time, true, numbers[MachineNumber.SPEED],
            numbers[MachineNumber.SPLIT]?.toInt(), numbers[MachineNumber.STEP_RATE], numbers[MachineNumber.LEVEL],
            values.atGoal.takeIf { values.atGoalEdited && (time ?: 0) > planned },
            values.total.takeIf { values.totalEdited }, history)
        val stepsEstimate = if (stairs && !values.stepsEdited) MachineEstimate.total(input.copy(steady = single != null,
            plannedSeconds = if (single != null) planned else block.sets.sumOf { (it.end as Measure.Time).seconds }, atGoal = null, total = null)) else null
        val steps = if (values.stepsEdited) values.steps else stepsEstimate?.value
        val totalEstimate = if (!stairs && single?.end is Measure.Time && !values.totalEdited) MachineEstimate.total(input) else null
        val goalEstimate = if (!stairs && single?.end is Measure.Time && !values.atGoalEdited && (time ?: 0) > planned) MachineEstimate.atGoal(input) else null
        // Keep canonical estimates: display precision must never round the clamp away.
        val total = if (stairs) null else if (values.totalEdited) values.total else totalEstimate?.value
        val goal = if (stairs) null else if (values.atGoalEdited) values.atGoal else goalEstimate?.value
        val over = single?.end is Measure.Time && (time ?: 0) > planned && goal != null && total != null && goal > total
        val rounds = consoleRounds(block)
        fun checked(index: Int): Boolean = if (rounds == null) values.setChecks.getOrElse(index) { false } else when {
            index < rounds.first -> true
            index < rounds.first + rounds.count * 2 -> (index - rounds.first) / 2 < (values.rounds ?: 0)
            else -> values.rounds == rounds.count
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
                        val atTime = if (total == end.metres) time else values.atGoal.takeIf { finished }
                        CardioSetResult(spec, if (finished) CardioSetStatus.FINISHED else CardioSetStatus.SHORTENED,
                            elapsed, total, source, end.metres.takeIf { finished }, atTime, atTime?.let { ReadingSource.TYPED })
                    }
                }
            } else if (!checked(index)) CardioSetResult(spec, CardioSetStatus.SKIPPED, 0)
            else when (val end = spec.end) {
                is Measure.Time -> {
                    val distance = values.setMetres.getOrNull(index)
                    FinishedRule.atEnd(CardioSetResult(spec, CardioSetStatus.FINISHED, end.seconds, distance,
                        distance?.let { DistanceSource.MANUAL })).let { it.copy(readingSource = distance?.let { ReadingSource.TYPED }) }
                }
                is Measure.Distance -> {
                    val elapsed = values.setSeconds.getOrNull(index) ?: 0
                    CardioSetResult(spec, CardioSetStatus.FINISHED, elapsed, end.metres, DistanceSource.MANUAL,
                        end.metres, elapsed, ReadingSource.TYPED)
                }
            }
        }
        val floor = if (single == null) results.sumOf { it.elapsedSeconds } else 1
        val showTotal = single == null && results.any { it.status != CardioSetStatus.SKIPPED && it.metres == null }
        val console = ConsoleReadout(planned = true, totalMetres = total.takeIf { showTotal }, steps = steps.takeIf { stairs },
            stepsEstimated = stairs && stepsEstimate != null, numbers = numbers, custom = custom)
        return Outcome(results, console, totalEstimate, goalEstimate, stepsEstimate, floor, over,
            time != null && time in 1..86_400 && time >= floor && values.effort != null &&
                (rounds == null || values.rounds != null && values.rounds in 0..rounds.count),
            MachineEstimate.historyCount(input))
    }
}
