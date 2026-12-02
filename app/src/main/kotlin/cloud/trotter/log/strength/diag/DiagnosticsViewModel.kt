package cloud.trotter.log.strength.diag

import android.content.Context
import android.content.Intent
import androidx.lifecycle.ViewModel
import dagger.hilt.android.lifecycle.HiltViewModel
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject

@HiltViewModel
class DiagnosticsViewModel @Inject constructor(
    private val files: FileDiagLog,
    private val snapshot: DiagSnapshot,
    @ApplicationContext private val context: Context,
) : ViewModel() {
    suspend fun shareIntent(): Intent = diagnosticShareIntent(context, files.export(snapshot.header()))
}
