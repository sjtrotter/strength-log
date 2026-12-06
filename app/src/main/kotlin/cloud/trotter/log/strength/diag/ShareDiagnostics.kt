package cloud.trotter.log.strength.diag

import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import java.io.IOException
import kotlinx.coroutines.launch

@Composable
internal fun rememberShareDiagnostics(): () -> Unit {
    val diagnostics: DiagnosticsViewModel = hiltViewModel()
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var sharingDiagnostics by remember { mutableStateOf(false) }
    return remember(context, diagnostics, scope) {
        {
            if (!sharingDiagnostics) {
                sharingDiagnostics = true
                scope.launch {
                    try {
                        context.startActivity(diagnostics.shareIntent())
                    } catch (_: IOException) {
                        // A full or unavailable cache cannot produce a shareable file.
                    } finally {
                        sharingDiagnostics = false
                    }
                }
            }
        }
    }
}
