package cloud.trotter.log.strength.wear.ui.console

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.progressSemantics
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.wear.compose.foundation.lazy.TransformingLazyColumn
import androidx.wear.compose.foundation.lazy.rememberTransformingLazyColumnState
import androidx.wear.compose.material3.*
import androidx.wear.compose.material3.lazy.rememberTransformationSpec
import androidx.wear.compose.material3.lazy.transformedHeight
import cloud.trotter.log.strength.domain.cardio.cardioActivityLabel
import cloud.trotter.log.strength.domain.progression.CardioEffort
import cloud.trotter.log.strength.domain.model.MachineNumber
import cloud.trotter.log.strength.wear.theme.accentBright
import cloud.trotter.log.strength.wear.theme.WearConsoleChoiceTheme
import cloud.trotter.log.strength.wear.theme.consoleValueStyle
import cloud.trotter.log.strength.wear.ui.DialCopy

/** Percentage margins, with the supported M3 top/bottom defaults. No Horologist. */
@Composable
internal fun consolePadding(): PaddingValues {
    val defaults = ScreenScaffoldDefaults.contentPadding
    val horizontal = LocalConfiguration.current.screenWidthDp.dp * 0.052f
    return PaddingValues(horizontal, defaults.calculateTopPadding(), horizontal, defaults.calculateBottomPadding())
}

@Composable
internal fun ConsoleText(text: String, modifier: Modifier = Modifier) {
    Text(text, modifier, maxLines = 1, overflow = TextOverflow.Ellipsis)
}

@Composable
internal fun ConsoleScreen(
    draft: ConsoleDraft, dayIndex: Int, copy: DialCopy, saving: Boolean,
    onEdit: (String) -> Unit, onDraft: (ConsoleDraft) -> Unit, onSave: () -> Unit,
) {
    val state = rememberTransformingLazyColumnState()
    val transformation = rememberTransformationSpec()
    ScreenScaffold(
        scrollState = state, contentPadding = consolePadding(),
        edgeButton = {
            EdgeButton(onClick = onSave, enabled = draft.canSave && !saving, buttonSize = EdgeButtonSize.Small,
                modifier = Modifier.testTag("console-save").semantics {
                    if (saving) contentDescription = copy.saving
                }) {
                if (saving) {
                    CircularProgressIndicator(
                        modifier = Modifier.size(24.dp).testTag("console-saving").progressSemantics(),
                    )
                } else {
                    ConsoleText(copy.save)
                }
            }
        },
    ) { padding ->
        TransformingLazyColumn(state = state, contentPadding = padding, modifier = Modifier.fillMaxSize().testTag("console-list")) {
            item(key = "title") {
                ListHeader(modifier = Modifier.transformedHeight(this, transformation).testTag("console-first"),
                    transformation = SurfaceTransformation(transformation)) {
                    Text(cardioActivityLabel(draft.block.toDomain().activity), color = accentBright(dayIndex), maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
            }
            consoleRows(draft, copy).forEach { row ->
                item(key = row.key) {
                    Button(onClick = { onEdit(row.key) }, enabled = !saving,
                        colors = ButtonDefaults.filledTonalButtonColors(),
                        modifier = Modifier.fillMaxWidth().transformedHeight(this, transformation).testTag("console-row-${row.key}"),
                        transformation = SurfaceTransformation(transformation),
                        label = {
                            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                                ConsoleText(row.label, Modifier.weight(1f))
                                Text(row.value, style = consoleValueStyle,
                                    maxLines = 1, overflow = TextOverflow.Ellipsis)
                            }
                        },
                        secondaryLabel = row.secondary?.let { secondary ->
                            { Text(secondary, color = if (row.error) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant,
                                maxLines = Int.MAX_VALUE, overflow = TextOverflow.Clip, modifier = Modifier.testTag(if (row.error) "console-error-${row.key}" else "console-estimate-${row.key}")) }
                        },
                    )
                }
            }
            item(key = "rpe") {
                ListHeader(modifier = Modifier.transformedHeight(this, transformation), transformation = SurfaceTransformation(transformation)) { ConsoleText(copy.rpe) }
            }
            CardioEffort.entries.forEachIndexed { index, effort ->
                item(key = effort.name) {
                    WearConsoleChoiceTheme { RadioButton(selected = draft.effort == effort, onSelect = { onDraft(draft.copy(effort = effort)) }, enabled = !saving,
                        modifier = Modifier.fillMaxWidth().transformedHeight(this, transformation).testTag("console-effort-${effort.name}"),
                        transformation = SurfaceTransformation(transformation),
                        label = { Text(copy.effortLines[index], maxLines = Int.MAX_VALUE, overflow = TextOverflow.Clip) }) }
                }
            }
        }
    }
}

@Composable
internal fun AddNumberScreen(draft: ConsoleDraft, copy: DialCopy, onAdd: (MachineNumber) -> Unit) {
    val state = rememberTransformingLazyColumnState()
    val transformation = rememberTransformationSpec()
    ScreenScaffold(scrollState = state, contentPadding = consolePadding()) { padding ->
        TransformingLazyColumn(state = state, contentPadding = padding, modifier = Modifier.fillMaxSize().testTag("console-add-list")) {
            item {
                ListHeader(modifier = Modifier.transformedHeight(this, transformation), transformation = SurfaceTransformation(transformation)) { ConsoleText(copy.addNumber) }
            }
            draft.remaining.forEach { number ->
                item(key = number.name) {
                    Button(onClick = { onAdd(number) }, colors = ButtonDefaults.filledTonalButtonColors(),
                        modifier = Modifier.fillMaxWidth().transformedHeight(this, transformation).testTag("console-add-${number.name}"),
                        transformation = SurfaceTransformation(transformation),
                        label = { ConsoleText(copy.numberLabel(number, draft.unit.symbol)) })
                }
            }
        }
    }
}
