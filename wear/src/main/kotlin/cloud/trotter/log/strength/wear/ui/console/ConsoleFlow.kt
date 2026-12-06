package cloud.trotter.log.strength.wear.ui.console

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.ui.Modifier
import androidx.wear.compose.foundation.BasicSwipeToDismissBox
import androidx.wear.compose.material3.AppScaffold
import cloud.trotter.log.strength.wear.theme.Background
import cloud.trotter.log.strength.wear.theme.WearConsoleTheme
import cloud.trotter.log.strength.wear.ui.DialCopy

@Composable
internal fun ConsoleFlow(
    draft: ConsoleDraft, screen: String, dayIndex: Int, copy: DialCopy, saving: Boolean,
    onScreen: (String) -> Unit, onDraft: (ConsoleDraft) -> Unit, onSave: () -> Unit,
) {
    val screens = rememberSaveableStateHolder()
    // A dismissed editor may be restored only while its opening value still matches.
    // This key is also stable when an open editor is restored after process death.
    val stateKey = when (screen) {
        LIST, ADD -> screen
        else -> "$screen:${draft.hints.distanceUnit}:${consoleRows(draft, copy).firstOrNull { it.key == screen }?.value}"
    }
    fun back() { if (!saving) onScreen(if (screen == LIST) DIAL else LIST) }
    BackHandler(onBack = ::back)
    WearConsoleTheme(dayIndex) {
        AppScaffold {
            BasicSwipeToDismissBox(onDismissed = ::back, userSwipeEnabled = !saving) { background ->
                if (background) Box(Modifier.fillMaxSize().background(Background)) else screens.SaveableStateProvider(stateKey) {
                    when (screen) {
                        LIST -> ConsoleScreen(draft, dayIndex, copy, saving, onScreen, onDraft, onSave)
                        ADD -> AddNumberScreen(draft, copy) { number ->
                            onDraft(draft.add(number)); onScreen(number.name)
                        }
                        else -> ConsoleEditor(draft, screen, copy) { changed -> onDraft(changed); onScreen(LIST) }
                    }
                }
            }
        }
    }
}
