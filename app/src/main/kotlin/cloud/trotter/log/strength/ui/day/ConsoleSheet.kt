package cloud.trotter.log.strength.ui.day

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import cloud.trotter.log.strength.R
import cloud.trotter.log.strength.domain.cardio.MachineEstimate
import cloud.trotter.log.strength.domain.model.*
import cloud.trotter.log.strength.domain.progression.CardioEffort
import cloud.trotter.log.strength.domain.units.DistanceUnit
import cloud.trotter.log.strength.ui.components.AppModalBottomSheet
import cloud.trotter.log.strength.ui.components.SheetCommitButton

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun ConsoleSheet(state: ConsoleLogState, onChange: (ConsoleLogDraft) -> Unit,
                          onSave: () -> Unit, onDismiss: () -> Unit,
                          saving: Boolean = false, saveFailed: Boolean = false, collision: Boolean = false) {
    val draft = state.draft
    val block = draft.block
    val single = block.sets.singleOrNull()
    val rounds = consoleRounds(block)
    val unit = draft.unit
    val seconds = parseSheetDuration(draft.secondsText)?.toInt() ?: 0
    val currentSaving by rememberUpdatedState(saving)
    AppModalBottomSheet(onDismissRequest = { if (!saving) onDismiss() },
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true, confirmValueChange = { !currentSaving }),
        title = { Text(cardioActivityName(block.activity), style = MaterialTheme.typography.titleLarge) },
        footer = {
            if (saveFailed) Text(stringResource(if (collision) R.string.cardio_entry_collision else R.string.cardio_entry_save_failed), color = MaterialTheme.colorScheme.error)
            CardioEffortRow(draft.effort?.let(CardioEffort::valueOf), { if (!saving) onChange(draft.copy(effort = it?.name)) }, "console-effort", console = true)
            val dayIndex = Program.accentIndex(draft.dayId)
            SheetCommitButton(stringResource(R.string.plans_save), onSave, enabled = !saving && state.valid,
                colors = ButtonDefaults.buttonColors(containerColor = cloud.trotter.log.strength.ui.theme.dayAccent(dayIndex),
                    contentColor = cloud.trotter.log.strength.ui.theme.onDayAccent(dayIndex)),
                cancelLabel = if (saving) null else stringResource(R.string.day_cancel_button), onCancel = onDismiss)
        }, body = {
            if (rounds != null) {
                val label = stringResource(R.string.machine_rounds_completed)
                NumericSetField(identity = "console-rounds", value = (draft.rounds ?: 0).toDouble(), label = label, field = label,
                    partnerName = null, minimum = 0.0, maximum = rounds.count.toDouble(), step = { 1.0 },
                    modifier = Modifier.fillMaxWidth().testTag("console-rounds"), enabled = !saving,
                    suffix = stringResource(R.string.machine_of_rounds, rounds.count), onChange = { count ->
                        val next = draft.copy(rounds = count.toInt())
                        val floor = consoleLogState(next).floor
                        onChange(if (next.timeEdited) next else next.copy(secondsText = formatCardioTime(floor)))
                    })
            }
            if (single == null && rounds == null) block.sets.forEachIndexed { index, spec ->
                Row(Modifier.fillMaxWidth(), verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
                    Text(stringResource(R.string.console_set, index + 1, measureText(spec.end, block.activity)),
                        style = MaterialTheme.typography.titleMedium, modifier = Modifier.weight(1f))
                    val distance = spec.end is Measure.Distance
                    if (distance) Text(stringResource(R.string.console_not_done))
                    val checkLabel = stringResource(if (distance) R.string.console_set_not_done else R.string.console_set_completed, index + 1)
                    Checkbox(modifier = Modifier.semantics { contentDescription = checkLabel }, checked = if (distance) !draft.setChecks[index] else draft.setChecks[index], enabled = !saving, onCheckedChange = { checked ->
                        val next = draft.copy(setChecks = draft.setChecks.mapIndexed { i, old -> if (i == index) (if (distance) !checked else checked) else old })
                        onChange(if (next.timeEdited) next else next.copy(secondsText = formatCardioTime(consoleLogState(next).floor)))
                    })
                }
                spec.aim?.let { Text(stringResource(R.string.workout_cardio_aim, measureText(it, block.activity))) }
                if (draft.setChecks[index]) when (spec.end) {
                    is Measure.Distance -> ConsoleNumeric("console-set-time-$index", draft.setTimes[index], stringResource(R.string.console_time),
                        saving, duration = true, onChange = { value ->
                            val next = draft.copy(setTimes = draft.setTimes.mapIndexed { i, old -> if (i == index) value else old })
                            onChange(if (next.timeEdited) next else next.copy(secondsText = formatCardioTime(consoleLogState(next).floor)))
                        })
                    is Measure.Time -> if (spec.aim is Measure.Distance) ConsoleNumeric("console-set-distance-$index", draft.setDistances[index],
                        stringResource(R.string.cardio_distance_label, unit.symbol), saving, unit = unit,
                        onChange = { value -> onChange(draft.copy(setDistances = draft.setDistances.mapIndexed { i, old -> if (i == index) value else old })) })
                }
            }
            ConsoleNumeric("console-time", draft.secondsText, stringResource(R.string.console_time), saving, duration = true,
                onChange = { onChange(draft.copy(secondsText = it, timeEdited = true)) })
            if (single == null && seconds < state.floor) {
                val count = if (rounds != null) draft.rounds ?: 0 else state.results.count { it.status == CardioSetStatus.FINISHED }
                Text(pluralStringResource(if (rounds != null) R.plurals.machine_time_floor else R.plurals.machine_set_time_floor,
                    count, formatCardioTime(state.floor), count), color = MaterialTheme.colorScheme.error)
            }
            val end = single?.end
            if (block.activity != CardioActivity.STAIR_CLIMBER && end is Measure.Time && seconds > end.seconds) {
                val label = stringResource(R.string.console_distance_at, formatCardioTime(end.seconds), unit.symbol) +
                    single.aim?.let { " · " + stringResource(R.string.workout_cardio_aim, measureText(it, block.activity)) }.orEmpty()
                ConsoleNumeric("console-at-goal", state.atGoalText, label, saving, unit = unit,
                    onChange = { onChange(draft.copy(atGoalText = it, atGoalEdited = true)) })
                EstimateLine(state.atGoal, state)
            }
            if (block.activity == CardioActivity.STAIR_CLIMBER) {
                ConsoleStepsField(ConsoleStepsDraft(state.stepsText, state.stepsEstimate != null), saving) {
                    onChange(draft.copy(stepsText = it.text, stepsEdited = true))
                }
                EstimateLine(state.stepsEstimate, state)
            } else if (state.showTotal) {
                ConsoleNumeric("console-distance", state.distanceText, stringResource(R.string.cardio_distance_label, unit.symbol), saving, unit = unit,
                    onChange = { onChange(draft.copy(distanceText = it, distanceEdited = true)) })
                EstimateLine(state.total, state)
            }
            if (end is Measure.Distance && (state.results.single().metres ?: 0) > end.metres) {
                ConsoleNumeric("console-at-goal", draft.atGoalText, stringResource(R.string.cardio_reading_time_at, measureText(end, block.activity)),
                    saving, duration = true, onChange = { onChange(draft.copy(atGoalText = it, atGoalEdited = true)) })
            }
            if (state.overDistance) Text(stringResource(R.string.cardio_reading_over_distance), color = MaterialTheme.colorScheme.error)
            ConsoleNumberFields(block.activity, unit, draft.numbers, draft.custom,
                { numbers, custom -> onChange(draft.copy(numbers = numbers, custom = custom)) }, enabled = !saving)
            OutlinedTextField(value = draft.note, onValueChange = { onChange(draft.copy(note = it.take(NOTE_MAX_LENGTH))) },
                enabled = !saving, label = { Text(stringResource(R.string.sheet_note_label)) }, modifier = Modifier.fillMaxWidth())
        })
}

@Composable
internal fun ConsoleNumeric(identity: String, text: String, label: String, saving: Boolean,
                            duration: Boolean = false, unit: DistanceUnit? = null, onChange: (String) -> Unit) {
    NumericSetField(identity = identity, value = if (duration) parseSheetDuration(text) ?: 0.0 else text.toDoubleOrNull() ?: 0.0,
        label = label, field = label, partnerName = null, modifier = Modifier.fillMaxWidth().testTag(identity), minimum = 0.0,
        maximum = if (duration) 86_400.0 else unit?.fromMetres(200_000) ?: 1_000_000.0,
        decimal = !duration && unit != DistanceUnit.M, duration = duration, enabled = !saving,
        step = { if (duration) 30.0 else if (unit == DistanceUnit.M) 1.0 else 0.05 },
        round = { if (duration) kotlin.math.round(it) else numberText(it).toDouble() },
        onChange = { onChange(if (duration) formatCardioTime(it.toInt()) else numberText(it)) }, textOverride = text, onTextChange = onChange)
}

@Composable
private fun EstimateLine(estimate: MachineEstimate.Estimate?, state: ConsoleLogState) {
    val draft = state.draft
    val text = when (estimate?.source) {
        MachineEstimate.Source.READING -> if (estimate == state.atGoal) stringResource(R.string.console_estimated_from_total, state.distanceText, draft.unit.symbol)
            else stringResource(R.string.console_estimated_from_reading, state.atGoalText, draft.unit.symbol,
                formatCardioTime((draft.block.sets.single().end as Measure.Time).seconds))
        MachineEstimate.Source.RATE -> if (draft.block.activity == CardioActivity.STAIR_CLIMBER) {
            stringResource(R.string.console_estimated_from_step_rate, draft.numbers.firstOrNull { it.key == MachineNumber.STEP_RATE.name }?.text.orEmpty())
        } else if (draft.block.activity == CardioActivity.ROWER) {
            stringResource(R.string.console_estimated_from_split, draft.numbers.firstOrNull { it.key == MachineNumber.SPLIT.name }?.text.orEmpty())
        } else stringResource(R.string.console_estimated_from_speed,
            draft.numbers.firstOrNull { it.key == MachineNumber.SPEED.name }?.text.orEmpty(),
            stringResource(if (draft.unit == DistanceUnit.MI) R.string.gps_speed_mph else R.string.gps_speed_kmh))
        MachineEstimate.Source.HISTORY -> pluralStringResource(R.plurals.console_estimated_from_history, state.historyCount, state.historyCount)
        null -> stringResource(R.string.console_optional)
    }
    Text(text, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = Modifier.semantics { if (estimate != null) contentDescription = text })
}

@Composable
internal fun machineNumberLabel(key: MachineNumber, activity: CardioActivity, unit: DistanceUnit): String = stringResource(when (key) {
    MachineNumber.LEVEL -> if (activity == CardioActivity.ROWER) R.string.console_damper else R.string.console_level
    MachineNumber.INCLINE -> R.string.console_incline
    MachineNumber.SPEED -> if (unit == DistanceUnit.MI) R.string.console_speed_mph else R.string.console_speed_kmh
    MachineNumber.WATTS -> R.string.console_watts
    MachineNumber.CADENCE -> when (activity) { CardioActivity.ROWER -> R.string.console_stroke_rate; CardioActivity.ELLIPTICAL -> R.string.console_stride_rate; else -> R.string.console_cadence }
    MachineNumber.HEART_RATE -> R.string.console_heart_rate
    MachineNumber.SPLIT -> R.string.console_split
    MachineNumber.STEP_RATE -> R.string.console_step_rate
    MachineNumber.FLOORS -> R.string.console_floors
})

@Composable
internal fun ConsoleNumberFields(activity: CardioActivity, unit: DistanceUnit, numbers: List<NumberDraft>, custom: List<CustomDraft>,
                                 onChange: (List<NumberDraft>, List<CustomDraft>) -> Unit, enabled: Boolean = true) {
    var menu by remember { mutableStateOf(false) }
    var naming by rememberSaveable { mutableStateOf(false) }
    var name by rememberSaveable { mutableStateOf("") }
    numbers.forEachIndexed { index, row ->
        val key = MachineNumber.valueOf(row.key)
        OutlinedTextField(value = row.text, onValueChange = { text -> onChange(numbers.mapIndexed { i, old -> if (index == i) old.copy(text = text) else old }, custom) },
            label = { Text(machineNumberLabel(key, activity, unit)) }, singleLine = true, enabled = enabled,
            isError = row.text.isNotBlank() && !consoleNumbersValid(activity, unit, listOf(row), emptyList()),
            keyboardOptions = KeyboardOptions(keyboardType = if (key == MachineNumber.SPLIT) KeyboardType.Ascii else KeyboardType.Decimal),
            modifier = Modifier.fillMaxWidth().testTag("console-number-${row.key}"))
    }
    custom.forEachIndexed { index, row ->
        OutlinedTextField(value = row.text, onValueChange = { text -> onChange(numbers, custom.mapIndexed { i, old -> if (index == i) old.copy(text = text) else old }) },
            label = { Text(row.name) }, singleLine = true, enabled = enabled, keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal), modifier = Modifier.fillMaxWidth())
    }
    Box {
        TextButton(onClick = { menu = true }, enabled = enabled) { Text(stringResource(R.string.console_add_number)) }
        DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
            MachineNumber.known(activity).filter { key -> numbers.none { it.key == key.name } }.forEach { key ->
                DropdownMenuItem(text = { Text(machineNumberLabel(key, activity, unit)) }, onClick = { onChange(numbers + NumberDraft(key.name, ""), custom); menu = false })
            }
            DropdownMenuItem(text = { Text(stringResource(R.string.console_custom_number)) }, onClick = { menu = false; naming = true })
        }
    }
    if (naming) cloud.trotter.log.strength.ui.components.AppAlertDialog(onDismissRequest = { naming = false },
        title = { Text(stringResource(R.string.console_custom_number)) },
        text = { OutlinedTextField(value = name, onValueChange = { name = it.take(24) }, singleLine = true, label = { Text(stringResource(R.string.console_number_name)) }) },
        confirmButton = { TextButton(enabled = name.trim().isNotEmpty(), onClick = { onChange(numbers, custom + CustomDraft(name.trim(), "")); name = ""; naming = false }) { Text(stringResource(R.string.console_add_number)) } },
        dismissButton = { TextButton(onClick = { naming = false }) { Text(stringResource(R.string.day_cancel_button)) } })
}

internal fun consoleNumbersValid(activity: CardioActivity, unit: DistanceUnit, numbers: List<NumberDraft>, custom: List<CustomDraft>): Boolean {
    val block = CardioBlock(activity, listOf(CardioSetSpec(CardioRole.WORK, Measure.Time(60))))
    val state = consoleLogState(ConsoleLogDraft.create(0, "", block, unit).copy(numbers = numbers, custom = custom, effort = "EASY"))
    return state.valid
}

@Composable
internal fun ConsoleNumberLines(console: ConsoleReadout?, activity: CardioActivity?) {
    if (console == null || activity == null) return
    val unit = cloud.trotter.log.strength.ui.components.distanceUnitFor(activity)
    val values = console.numbers.map { (key, value) ->
        val text = numberText(value)
        when (key) {
            MachineNumber.LEVEL -> stringResource(R.string.console_level_value, text)
            MachineNumber.INCLINE -> stringResource(R.string.console_incline_value, text)
            MachineNumber.SPEED -> stringResource(R.string.gps_speed_value, numberText(value * unit.fromMetres(1)),
                stringResource(if (unit == DistanceUnit.MI) R.string.gps_speed_mph else R.string.gps_speed_kmh))
            MachineNumber.SPLIT -> stringResource(R.string.console_split_value, formatCardioTime(value.toInt()))
            MachineNumber.WATTS -> stringResource(R.string.console_watts_value, text)
            MachineNumber.CADENCE -> stringResource(when (activity) {
                CardioActivity.ROWER -> R.string.console_stroke_value
                CardioActivity.ELLIPTICAL -> R.string.console_stride_value
                else -> R.string.console_cadence_value
            }, text)
            MachineNumber.HEART_RATE -> stringResource(R.string.console_heart_rate_value, text)
            MachineNumber.STEP_RATE -> stringResource(R.string.console_step_rate_value, text)
            MachineNumber.FLOORS -> stringResource(R.string.console_floors_value, text)
        }
    } + console.custom.map { it.name + " " + numberText(it.value) }
    if (values.isNotEmpty()) Text(values.joinToString(" · "), style = MaterialTheme.typography.bodyMedium,
        color = MaterialTheme.colorScheme.onSurfaceVariant)
}

@Composable
internal fun ConsoleStepsField(draft: ConsoleStepsDraft, saving: Boolean, onChange: (ConsoleStepsDraft) -> Unit) {
    val label = stringResource(R.string.cardio_steps)
    NumericSetField(identity = "console-steps", value = draft.steps?.toDouble() ?: 0.0,
        label = label, field = label, partnerName = null, modifier = Modifier.fillMaxWidth().testTag("console-steps"),
        minimum = 0.0, maximum = 100_000.0, step = { 10.0 }, enabled = !saving,
        onChange = { onChange(ConsoleStepsDraft(it.toInt().takeIf { count -> count > 0 }?.toString().orEmpty())) },
        textOverride = draft.text, onTextChange = { onChange(ConsoleStepsDraft(it)) }, isError = !draft.valid)
}

@Composable
internal fun stepsText(steps: Int, estimated: Boolean): String {
    val value = stringResource(R.string.cardio_steps_value, String.format(java.util.Locale.US, "%,d", steps))
    return if (estimated) stringResource(R.string.cardio_distance_about, value) else value
}

@Composable
internal fun ConsoleStepsLine(console: ConsoleReadout?) {
    val steps = console?.steps ?: return
    val line = stepsText(steps, console.stepsEstimated)
    val spoken = if (console.stepsEstimated) stringResource(R.string.cardio_distance_estimated, line) else line
    Text(line, style = MaterialTheme.typography.bodyMedium, modifier = Modifier.semantics { contentDescription = spoken })
}
