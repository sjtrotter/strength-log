package cloud.trotter.log.strength.diag

import cloud.trotter.log.strength.domain.diag.DiagLog
import android.content.ClipData
import android.content.Context
import android.content.Intent
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.core.content.FileProvider
import cloud.trotter.log.strength.BuildConfig
import cloud.trotter.log.strength.R
import java.io.File

val LocalDiagLog = staticCompositionLocalOf<DiagLog> { DiagLog.None }

internal fun diagnosticShareIntent(context: Context, file: File): Intent {
    val uri = FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", file)
    val title = context.getString(R.string.diagnostics_share_title)
    val send = Intent(Intent.ACTION_SEND).apply {
        type = "text/plain"
        putExtra(Intent.EXTRA_EMAIL, arrayOf(context.getString(R.string.support_email)))
        putExtra(Intent.EXTRA_SUBJECT, context.getString(R.string.diagnostics_share_subject, BuildConfig.VERSION_NAME))
        putExtra(Intent.EXTRA_TEXT, context.getString(R.string.diagnostics_share_prompt))
        putExtra(Intent.EXTRA_STREAM, uri)
        clipData = ClipData.newUri(context.contentResolver, title, uri)
        addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
    }
    return Intent.createChooser(send, title)
}

internal fun DiagLog.startActivity(intent: Intent, requestCode: Int) {
    runCatching {
        @Suppress("DEPRECATION")
        val inner = if (intent.action == Intent.ACTION_CHOOSER) {
            (intent.getParcelableExtra<Intent>(Intent.EXTRA_INTENT))?.action
        } else null
        log("start_activity", "action" to intent.action, "scheme" to intent.scheme,
            "package" to intent.`package`, "component" to intent.component?.flattenToShortString(),
            "request" to requestCode, "inner" to inner)
    }
}
