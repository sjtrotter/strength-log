package cloud.trotter.log.strength.ui.day

import cloud.trotter.log.strength.domain.cardio.MachineRounds
import androidx.compose.foundation.layout.*
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import cloud.trotter.log.strength.R
import cloud.trotter.log.strength.domain.model.*
import cloud.trotter.log.strength.ui.components.distanceUnitFor
import cloud.trotter.log.strength.ui.theme.DisplayXl

data class MachineLastTime(val seconds: Int, val metres: Int?, val estimated: Boolean, val level: Double?, val steps: Int? = null)

@Composable
internal fun MachinePrescription(block: CardioBlock, lastTime: MachineLastTime?, nextTime: CardioNextTime?, onNextTime: (CardioBlock) -> Unit,
                                 header: (@Composable () -> Unit)? = null) {
    val rounds = machineRounds(block)
    val landscape = LocalConfiguration.current.screenWidthDp > LocalConfiguration.current.screenHeightDp
    val treadmill = block.activity == CardioActivity.TREADMILL_RUN || block.activity == CardioActivity.TREADMILL_WALK
    val work = stringResource(if (treadmill) R.string.machine_run else R.string.machine_hard)
    val recovery = stringResource(if (treadmill) R.string.machine_walk else R.string.machine_easy)
    val effort = stringResource(if (block.sets.any { it.hard }) R.string.machine_effort_hard else R.string.machine_effort_easy)
    if (landscape && rounds != null) {
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            Column(Modifier.weight(0.3f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                header?.invoke()
                Text(stringResource(R.string.machine_schedule_pair, work, formatCardioTime(rounds.work), recovery.lowercase(),
                    formatCardioTime(rounds.recovery)), style = MaterialTheme.typography.titleMedium, maxLines = 1)
                Text(pluralStringResource(R.plurals.machine_rounds_total, rounds.count, rounds.count, block.plannedTimeDetail()), style = MaterialTheme.typography.titleMedium)
                Text(effort, style = MaterialTheme.typography.titleMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                MachineAfter(block.activity, lastTime, nextTime, onNextTime)
            }
            Column(Modifier.weight(0.7f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                MachineSchedule(block, rounds, work, recovery, landscape = true)
            }
        }
    } else Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        header?.invoke()
        val single = block.sets.singleOrNull()
        if (single != null) {
            Text(measureText(single.end, block.activity), style = if (landscape) MaterialTheme.typography.headlineLarge else DisplayXl)
            single.aim?.let { Text(stringResource(R.string.workout_cardio_aim, measureText(it, block.activity)), style = MaterialTheme.typography.titleLarge) }
        } else if (rounds != null) {
            Text(pluralStringResource(R.plurals.machine_schedule_rounds, rounds.count, work, formatCardioTime(rounds.work), recovery.lowercase(),
                formatCardioTime(rounds.recovery), rounds.count, block.plannedTimeDetail()), style = MaterialTheme.typography.titleLarge)
        }
        Text(effort, style = MaterialTheme.typography.titleLarge, color = MaterialTheme.colorScheme.onSurfaceVariant)
        if (rounds != null) MachineSchedule(block, rounds, work, recovery, landscape = false)
        else if (single == null) MachineSetList(block)
        MachineAfter(block.activity, lastTime, nextTime, onNextTime)
    }
}

@Composable
private fun MachineSchedule(block: CardioBlock, rounds: MachineRounds, work: String, recovery: String, landscape: Boolean) {
    block.sets[rounds.first].aim?.let { Text(stringResource(R.string.machine_schedule_aim, work, measureText(it, block.activity))) }
    block.sets[rounds.first + 1].aim?.let { Text(stringResource(R.string.machine_schedule_aim, recovery, measureText(it, block.activity))) }
    val warmup = block.sets.take(rounds.first).sumOf { (it.end as Measure.Time).seconds }
    if (warmup > 0) {
        Text(stringResource(R.string.machine_warmup, formatCardioTime(warmup)))
        block.sets.first().aim?.let { Text(stringResource(R.string.machine_schedule_aim, roleName(CardioRole.WARMUP), measureText(it, block.activity))) }
    }
    BoxWithConstraints(Modifier.fillMaxWidth()) {
        val groups = if (rounds.count > 1 && maxWidth >= 300.dp * LocalDensity.current.fontScale && (rounds.count <= 10 || landscape)) 2 else 1
        val rows = (rounds.count + groups - 1) / groups
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(16.dp)) {
            repeat(groups) { group ->
                Column(Modifier.weight(1f)) {
                    ScheduleRow(stringResource(R.string.machine_round), stringResource(R.string.machine_at, work), stringResource(R.string.machine_at, recovery))
                    for (index in group * rows until minOf((group + 1) * rows, rounds.count)) {
                        val start = warmup + index * (rounds.work + rounds.recovery)
                        ScheduleRow((index + 1).toString(), formatCardioTime(start), formatCardioTime(start + rounds.work))
                    }
                }
            }
        }
    }
    val bodyEnd = warmup + rounds.count * (rounds.work + rounds.recovery)
    val cooldown = block.sets.drop(rounds.first + rounds.count * 2).sumOf { (it.end as Measure.Time).seconds }
    if (cooldown > 0) {
        Text(stringResource(R.string.machine_cooldown, formatCardioTime(bodyEnd), formatCardioTime(bodyEnd + cooldown)))
        block.sets.last().aim?.let { Text(stringResource(R.string.machine_schedule_aim, roleName(CardioRole.COOLDOWN), measureText(it, block.activity))) }
    }
    Text(stringResource(R.string.machine_schedule_done, formatCardioTime(bodyEnd + cooldown)), style = MaterialTheme.typography.titleMedium)
}

@Composable
private fun MachineSetList(block: CardioBlock) {
    var clock = 0
    val timed = block.sets.all { it.end is Measure.Time }
    var number = 0
    block.sets.forEachIndexed { index, spec ->
        val previous = block.sets.getOrNull(index - 1)
        if (!timed && spec.role == CardioRole.RECOVERY && spec.end is Measure.Time && previous?.end is Measure.Distance) return@forEachIndexed
        number++
        val rest = block.sets.getOrNull(index + 1)?.takeIf { spec.end is Measure.Distance && it.role == CardioRole.RECOVERY }?.end as? Measure.Time
        val suffix = rest?.let { " · " + stringResource(R.string.machine_then_rest, formatCardioTime(it.seconds)) }.orEmpty()
        val prefix = if (timed) formatCardioTime(clock) + " " + roleName(spec.role) else stringResource(R.string.console_set_number, number)
        val aim = spec.aim?.let { " · " + stringResource(R.string.workout_cardio_aim, measureText(it, block.activity)) }.orEmpty()
        Text("$prefix · ${measureText(spec.end, block.activity)}$aim$suffix", style = MaterialTheme.typography.titleMedium,
            modifier = Modifier.heightIn(min = 24.dp))
        clock += (spec.end as? Measure.Time)?.seconds ?: 0
    }
}

@Composable
private fun MachineAfter(activity: CardioActivity, lastTime: MachineLastTime?, nextTime: CardioNextTime?, onNextTime: (CardioBlock) -> Unit) {
    if (lastTime != null) {
        val text = machineLastTimeText(lastTime, activity)
        val spoken = if (lastTime.estimated) stringResource(R.string.cardio_distance_estimated, text) else text
        Text(text, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.semantics { contentDescription = spoken })
    }
    when (nextTime) {
        is CardioNextTime.Offer -> CardioNextTimeChip(nextTime, onNextTime)
        CardioNextTime.Repeat -> Text(stringResource(R.string.next_time_repeat))
        null -> Unit
    }
}

@Composable
private fun ScheduleRow(round: String, work: String, recovery: String) {
    val style = MaterialTheme.typography.titleMedium.copy(fontFeatureSettings = "tnum")
    Row(Modifier.fillMaxWidth().heightIn(min = 24.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(round, style = style, modifier = Modifier.weight(0.7f))
        Text(work, style = style, modifier = Modifier.weight(1f))
        Text(recovery, style = style, modifier = Modifier.weight(1f))
    }
}

@Composable
internal fun machineLastTimeText(last: MachineLastTime, activity: CardioActivity): String {
    val parts = listOfNotNull(last.level?.let { stringResource(R.string.machine_level, numberText(it)) }, formatCardioTime(last.seconds),
        last.steps?.let { stepsText(it, last.estimated) },
        last.metres?.let { if (last.estimated) stringResource(R.string.cardio_distance_about, estimatedDistanceText(it, distanceUnitFor(activity)))
        else distanceUnitFor(activity).format(it) })
    return stringResource(R.string.machine_last_time, parts.joinToString(" · "))
}
