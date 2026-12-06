package cloud.trotter.log.strength.wear.ui.console

import androidx.compose.foundation.layout.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.res.stringResource
import android.view.HapticFeedbackConstants
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.semantics.progressBarRangeInfo
import androidx.compose.ui.semantics.setProgress
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextAlign
import androidx.wear.compose.material3.*
import cloud.trotter.log.strength.domain.cardio.ConsolePickers
import cloud.trotter.log.strength.domain.model.MachineNumber
import cloud.trotter.log.strength.domain.units.DistanceUnit
import cloud.trotter.log.strength.domain.units.WeightStepper
import cloud.trotter.log.strength.wear.ui.DialCopy
import cloud.trotter.log.strength.wear.ui.rememberCrownModifier
import cloud.trotter.log.strength.wear.R
import cloud.trotter.log.strength.wear.theme.WearConsoleChoiceTheme
import kotlin.math.abs
import kotlin.math.roundToInt

/** Every combination is a prefix of a canonical option, including the upper-bound fraction. */
internal data class ConsolePickerSpec(
    val ticks: List<Int>, val divisors: List<Int>, val initial: Int, val nullable: Boolean,
    val scale: Double = 1.0, val separator: String = "", val suffix: String = "",
) {
    fun digits(tick: Int): List<Int> = divisors.mapIndexed { index, divisor ->
        tick / divisor % if (index == 0) Int.MAX_VALUE else divisors[index - 1] / divisor
    }
    fun options(column: Int, prefix: List<Int>): List<Int> = ticks.asSequence().map(::digits)
        .filter { it.take(column) == prefix }.map { it[column] }.distinct().toList()
    fun display(tick: Int): Double = tick / scale
}

internal fun consolePickerSpec(draft: ConsoleDraft, key: String): ConsolePickerSpec {
    val outcome = draft.outcome()
    fun spec(values: List<Int>, divisors: List<Int>, current: Int?, nullable: Boolean = true,
             scale: Double = 1.0, separator: String = "", suffix: String = ""): ConsolePickerSpec {
        val seed = current ?: values[values.size / 2]
        return ConsolePickerSpec(values, divisors, values.minBy { abs(it - seed) }, nullable, scale, separator, suffix)
    }
    return when (key) {
        TIME -> spec((0..(180 * 60 + 59)).toList(), listOf(60, 1), draft.seconds, false, separator = ":")
        DISTANCE, AT_GOAL -> {
            val current = if (key == DISTANCE) {
                if (draft.distanceEdited) draft.distance else outcome.total?.value
            } else if (draft.atGoalEdited) draft.atGoal else outcome.atGoal?.value
            val metres = draft.unit == DistanceUnit.M
            val scale = if (metres) 0.1 else 100.0
            val ticks = ConsolePickers.distanceOptions(draft.unit).map { (it * scale).roundToInt() }
            // Keep 00..99 at zero whole units too, so changing the whole column
            // preserves the fraction's index. Done rejects the otherwise invalid 0.00.
            spec(if (metres) ticks else listOf(0) + ticks, listOf(100, 1),
                current?.let { (draft.unit.fromMetres(it) * scale).roundToInt() }, scale = scale,
                separator = if (metres) "" else ".", suffix = if (metres) "0 m" else draft.unit.symbol)
        }
        STEPS -> spec(ConsolePickers.stepsOptions().map { it / 10 }, listOf(100, 10, 1),
            outcome.console.steps?.div(10), scale = 0.1, suffix = "0")
        else -> {
            val number = MachineNumber.valueOf(key)
            val values = ConsolePickers.options(number, draft.unit)
            val scale = when (number) { MachineNumber.SPEED -> 10.0; MachineNumber.INCLINE -> 2.0; else -> 1.0 }
            val current = draft.numbers[number]?.let { if (number == MachineNumber.SPEED) it * draft.unit.fromMetres(1) else it }
            val divisors = when (number) { MachineNumber.SPLIT -> listOf(60, 1); MachineNumber.FLOORS -> listOf(1000, 100, 10, 1); else -> listOf(1) }
            spec(values.map { (it * scale).roundToInt() }, divisors, current?.let { (it * scale).roundToInt() }, scale = scale,
                separator = if (number == MachineNumber.SPLIT) ":" else "")
        }
    }
}

internal fun ConsoleDraft.picked(key: String, value: Double?): ConsoleDraft = when (key) {
    TIME -> copy(seconds = requireNotNull(value).roundToInt())
    ROUNDS -> copy(rounds = requireNotNull(value).roundToInt().coerceIn(0, requireNotNull(roundCount)))
    DISTANCE -> copy(distance = value?.let(unit::toMetres), distanceEdited = true)
    AT_GOAL -> copy(atGoal = value?.let(unit::toMetres), atGoalEdited = true)
    STEPS -> copy(steps = value?.roundToInt(), stepsEdited = true)
    else -> pickNumber(MachineNumber.valueOf(key), value)
}

internal class ConsolePickerState(
    val spec: ConsolePickerSpec,
    val states: List<PickerState>,
    val columns: List<List<Int>>,
    val value: Double?,
)

@Composable
internal fun rememberConsolePickerState(draft: ConsoleDraft, field: String): ConsolePickerState {
    val spec = remember(draft, field) { consolePickerSpec(draft, field) }
    val states = mutableListOf<PickerState>()
    val columns = mutableListOf<List<Int>>()
    val prefix = mutableListOf<Int>()
    var blank = false
    spec.divisors.indices.forEach { column ->
        val options = spec.options(column, prefix)
        columns += options
        val offset = if (column == 0 && spec.nullable) 1 else 0
        val initial = options.indexOf(spec.digits(spec.initial)[column]).coerceAtLeast(0) + offset
        val state = rememberPickerState(initialNumberOfOptions = options.size + offset, initiallySelectedIndex = initial, shouldRepeatOptions = false)
        SideEffect { state.numberOfOptions = options.size + offset }
        states += state
        val index = (state.selectedOptionIndex - offset).coerceIn(options.indices)
        prefix += options[index]
        if (column == 0 && offset == 1 && state.selectedOptionIndex == 0) blank = true
    }
    val tick = prefix.zip(spec.divisors).sumOf { (digit, divisor) -> digit * divisor }
    val value = if (blank) null else spec.display(tick)
    return ConsolePickerState(spec, states, columns, value)
}

@Composable
internal fun ConsoleEditor(
    draft: ConsoleDraft, field: String, copy: DialCopy,
    pickerState: ConsolePickerState? = null, onDone: (ConsoleDraft) -> Unit,
) {
    val row = consoleRows(draft, copy).firstOrNull { it.key == field }
    val title = row?.label ?: copy.logOnPhone
    if (row == null || field == ADD) {
        ConsoleEditorFrame(title, copy, onDone = { onDone(draft) }) { ConsoleText(copy.logOnPhone) }
        return
    }
    if (field == ROUNDS) {
        RoundsStepper(draft, copy, onDone)
        return
    }
    val state = pickerState ?: rememberConsolePickerState(draft, field)
    val spec = state.spec
    val states = state.states
    val columns = state.columns
    val value = state.value
    var selectedColumn by rememberSaveable(field) { mutableIntStateOf(0) }
    val valid = value == null || (field != DISTANCE && field != AT_GOAL) || draft.unit.toMetres(value) != null
    ConsoleEditorFrame(title, copy, doneEnabled = valid, onDone = { onDone(draft.picked(field, value)) }) {
        val width = LocalConfiguration.current.screenWidthDp.dp * 0.76f
        val height = LocalConfiguration.current.screenHeightDp.dp * 0.43f
        val measurer = rememberTextMeasurer()
        val density = androidx.compose.ui.platform.LocalDensity.current
        val separatorPx = if (spec.separator.isEmpty()) 0 else measurer.measure(spec.separator, MaterialTheme.typography.bodyMedium).size.width
        val suffixPx = if (spec.suffix.isEmpty()) 0 else measurer.measure(spec.suffix, MaterialTheme.typography.bodyMedium).size.width
        val separatorWidth = with(density) { separatorPx.toDp() }
        val suffixWidth = with(density) { suffixPx.toDp() }
        // Divide whole pixels so rounding each column cannot make the row wider than its group.
        val columnWidth = with(density) { ((width.roundToPx() - separatorPx * (states.size - 1) - suffixPx) / states.size).toDp() }
        PickerGroup(selectedPickerState = states[selectedColumn], autoCenter = false,
            modifier = Modifier.width(width).height(height).testTag("console-picker-group")) {
            states.forEachIndexed { column, state ->
                if (column > 0 && spec.separator.isNotEmpty()) Text(spec.separator,
                    style = MaterialTheme.typography.bodyMedium, modifier = Modifier.width(separatorWidth), maxLines = 1)
                val offset = if (column == 0 && spec.nullable) 1 else 0
                PickerGroupItem(pickerState = state, selected = selectedColumn == column,
                    onSelected = { selectedColumn = column },
                    contentDescription = { "$title ${column + 1}" },
                    modifier = Modifier.width(columnWidth).fillMaxHeight().testTag("console-picker-$column"),
                    option = { index, _ ->
                        val text = if (index < offset) NONE else {
                            val digit = columns[column][(index - offset).coerceIn(columns[column].indices)]
                            if (spec.divisors.size == 1) WeightStepper.format(digit / spec.scale)
                            else if (column > 0 && spec.divisors[column - 1] / spec.divisors[column] == 100) "%02d".format(digit)
                            else if (spec.separator == ":" && column > 0) "%02d".format(digit) else digit.toString()
                        }
                        Text(text, style = MaterialTheme.typography.numeralSmall, maxLines = 1,
                            modifier = Modifier.testTag(if (index == state.selectedOptionIndex) "console-selected-numeral-$column" else "console-numeral-$column-$index"))
                    })
            }
            if (spec.suffix.isNotEmpty()) Text(spec.suffix, style = MaterialTheme.typography.bodyMedium,
                modifier = Modifier.width(suffixWidth), maxLines = 1)
        }
    }
}

/** M3's full-screen vertical Stepper cannot share a small face with a clock, title and Done. */
@Composable
internal fun RoundsStepper(draft: ConsoleDraft, copy: DialCopy, onDone: (ConsoleDraft) -> Unit) {
    val count = requireNotNull(draft.roundCount)
    var value by rememberSaveable { mutableIntStateOf(draft.rounds ?: count) }
    val fewerRounds = stringResource(R.string.console_fewer_rounds)
    val moreRounds = stringResource(R.string.console_more_rounds)
    val view = LocalView.current
    val valueStyle = MaterialTheme.typography.numeralMedium.let { style ->
        if (LocalConfiguration.current.screenWidthDp <= 192) style.copy(fontSize = 20.sp, lineHeight = 20.sp) else style
    }
    fun changeValue(next: Int) {
        val bounded = next.coerceIn(0, count)
        repeat(abs(bounded - value)) { view.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK) }
        value = bounded
    }
    ConsoleEditorFrame(copy.rounds, copy, onDone = { onDone(draft.copy(rounds = value)) }) {
        val crown = rememberCrownModifier(true) { detents ->
            changeValue(value + detents)
        }
        WearConsoleChoiceTheme { Row(
            modifier = Modifier.fillMaxWidth().padding(horizontal = 8.dp).then(crown).semantics {
                progressBarRangeInfo = ProgressBarRangeInfo(value.toFloat(), 0f..count.toFloat(), count - 1)
                setProgress { picked -> changeValue(picked.roundToInt()); true }
            }.testTag("console-rounds-stepper"),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            FilledTonalIconButton(onClick = { changeValue(value - 1) }, enabled = value > 0,
                modifier = Modifier.size(48.dp).semantics { contentDescription = fewerRounds }) { Text("−") }
            Text(copy.ofRounds(value, count), style = valueStyle,
                maxLines = 1, textAlign = TextAlign.Center,
                modifier = Modifier.weight(1f).testTag("console-rounds-value"))
            FilledTonalIconButton(onClick = { changeValue(value + 1) }, enabled = value < count,
                modifier = Modifier.size(48.dp).semantics { contentDescription = moreRounds }) { Text("+") }
        } }
    }
}

@Composable
private fun ConsoleEditorFrame(title: String, copy: DialCopy, doneEnabled: Boolean = true, onDone: () -> Unit, content: @Composable () -> Unit) {
    val clockHeight = with(LocalDensity.current) { TimeTextDefaults.timeTextStyle().fontSize.toDp() }
    val clockClearance = TimeTextDefaults.ContentPadding.calculateTopPadding() + clockHeight + 8.dp
    // The scaffold's edge slot sizes its button from a list's last-item offset. Editors
    // do not scroll: measure Done normally, then give the controls the remaining space.
    ScreenScaffold(contentPadding = consolePadding()) { padding ->
        Column(Modifier.fillMaxSize().padding(top = maxOf(padding.calculateTopPadding(), clockClearance))
            .testTag("console-editor"), horizontalAlignment = Alignment.CenterHorizontally) {
            Box(Modifier.fillMaxWidth().testTag("console-first"), contentAlignment = Alignment.Center) {
                Text(title, style = MaterialTheme.typography.titleSmall, maxLines = 1,
                    modifier = Modifier.widthIn(max = LocalConfiguration.current.screenWidthDp.dp * 0.76f).semantics { heading() })
            }
            Box(Modifier.weight(1f).fillMaxWidth(), contentAlignment = Alignment.Center) { content() }
            Spacer(Modifier.height(4.dp))
            EdgeButton(onClick = onDone, enabled = doneEnabled, buttonSize = EdgeButtonSize.ExtraSmall,
                modifier = Modifier.testTag("console-done")) { ConsoleText(copy.editorDone) }
        }
    }
}
