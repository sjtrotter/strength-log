package cloud.trotter.log.strength.wear.ui.console

import cloud.trotter.log.strength.domain.model.CardioActivity
import cloud.trotter.log.strength.domain.model.MachineNumber
import cloud.trotter.log.strength.domain.units.WeightStepper
import cloud.trotter.log.strength.wear.ui.DialCopy
import java.util.Locale

internal const val TIME = "time"
internal const val ROUNDS = "rounds"
internal const val AT_GOAL = "atGoal"
internal const val DISTANCE = "distance"
internal const val STEPS = "steps"
internal const val ADD = "add"
internal const val LIST = "list"
internal const val DIAL = "dial"
internal const val NONE = "—"

internal data class ConsoleRow(val key: String, val label: String, val value: String, val secondary: String? = null, val error: Boolean = false)
internal fun consoleClock(seconds: Int): String = String.format(Locale.US, "%d:%02d", seconds / 60, seconds % 60)
internal fun ConsoleDraft.distanceText(metres: Int?): String = metres?.let {
    if (unit == cloud.trotter.log.strength.domain.units.DistanceUnit.M) String.format(Locale.US, "%,d m", it)
    else String.format(Locale.US, "%.2f %s", unit.fromMetres(it), unit.symbol)
} ?: NONE

internal fun consoleRows(draft: ConsoleDraft, copy: DialCopy): List<ConsoleRow> = buildList {
    val outcome = draft.outcome()
    val floorError = draft.seconds < outcome.floor
    val time = ConsoleRow(TIME, copy.time, consoleClock(draft.seconds),
        if (floorError) copy.atLeast(consoleClock(outcome.floor)) else null, floorError)
    // A repeated pair is counted before its total time, as in the reviewed interval frame.
    if (draft.roundCount != null) add(ConsoleRow(ROUNDS, copy.rounds, copy.ofRounds(draft.rounds ?: 0, requireNotNull(draft.roundCount))))
    add(time)
    val stairs = draft.block.toDomain().activity == CardioActivity.STAIR_CLIMBER
    if (!stairs && draft.block.sets.size == 1 && draft.seconds > draft.planned) {
        add(ConsoleRow(AT_GOAL, copy.atPlan(consoleClock(draft.planned)),
            draft.distanceText(if (draft.atGoalEdited) draft.atGoal else outcome.atGoal?.value),
            copy.estimated.takeIf { outcome.atGoal != null && !draft.atGoalEdited }))
    }
    if (stairs) {
        add(ConsoleRow(STEPS, copy.steps, outcome.console.steps?.let { String.format(Locale.US, "%,d", it) } ?: NONE,
            copy.estimated.takeIf { outcome.steps != null && !draft.stepsEdited }))
    } else {
        add(ConsoleRow(DISTANCE, copy.distance, draft.distanceText(if (draft.distanceEdited) draft.distance else outcome.total?.value),
            if (outcome.overDistance) copy.overDistance else copy.estimated.takeIf { outcome.total != null && !draft.distanceEdited },
            outcome.overDistance))
    }
    draft.shown.forEach { number ->
        val value = draft.numbers[number]?.let { if (number == MachineNumber.SPEED) it * draft.unit.fromMetres(1) else it }
        add(ConsoleRow(number.name, copy.numberLabel(number, draft.unit.symbol),
            value?.let { if (number == MachineNumber.SPLIT) consoleClock(it.toInt()) else WeightStepper.format(it) } ?: NONE))
    }
    if (draft.remaining.isNotEmpty()) add(ConsoleRow(ADD, copy.addNumber, ""))
}
