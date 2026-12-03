package cloud.trotter.log.strength.diag

import android.app.Application
import android.content.Context
import android.content.Intent
import android.net.Uri
import cloud.trotter.log.strength.BuildConfig
import androidx.core.content.FileProvider
import androidx.test.core.app.ApplicationProvider
import java.io.File
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
// FileProvider caches roots per SDK sandbox; the card-share provider test uses 35.
@Config(sdk = [34], application = Application::class)
class DiagnosticShareTest {
    @Test fun exportedFileResolvesWithAReadGrantAndLiveLogsAreNotExposed() = runTest {
        val context = ApplicationProvider.getApplicationContext<Context>()
        File(context.noBackupFilesDir, "diag").deleteRecursively()
        val log = FileDiagLog(context, backgroundScope)
        log.log("shared_event")
        val file = log.export()
        val chooser = diagnosticShareIntent(context, file)
        assertEquals(Intent.ACTION_CHOOSER, chooser.action)
        assertEquals("Diagnostic log", chooser.getStringExtra(Intent.EXTRA_TITLE))
        assertTrue(chooser.flags and Intent.FLAG_GRANT_READ_URI_PERMISSION != 0)
        assertFalse(chooser.flags and Intent.FLAG_GRANT_WRITE_URI_PERMISSION != 0)
        val send = requireNotNull(chooser.getParcelableExtra(Intent.EXTRA_INTENT, Intent::class.java))
        assertEquals(Intent.ACTION_SEND, send.action)
        assertEquals("text/plain", send.type)
        assertEquals(listOf("support@trotter.cloud"), send.getStringArrayExtra(Intent.EXTRA_EMAIL)?.toList())
        assertEquals("exercise.log ${BuildConfig.VERSION_NAME} problem report", send.getStringExtra(Intent.EXTRA_SUBJECT))
        assertEquals(
            "What happened?\n\nWhat were you doing or trying to do?\n\nWhat did you expect instead?\n\nRoughly when?\n",
            send.getStringExtra(Intent.EXTRA_TEXT),
        )
        assertTrue(send.flags and Intent.FLAG_GRANT_READ_URI_PERMISSION != 0)
        assertFalse(send.flags and Intent.FLAG_GRANT_WRITE_URI_PERMISSION != 0)
        val uri = requireNotNull(send.getParcelableExtra(Intent.EXTRA_STREAM, Uri::class.java))
        assertEquals(uri, send.clipData?.getItemAt(0)?.uri)
        assertEquals("content", uri.scheme)
        context.contentResolver.openInputStream(uri).use { input ->
            assertNotNull(input)
            assertEquals(file.readText(), requireNotNull(input).bufferedReader().readText())
        }
        assertThrows(IllegalArgumentException::class.java) {
            FileProvider.getUriForFile(context, "${context.packageName}.fileprovider",
                File(context.noBackupFilesDir, "diag/current.log"))
        }
    }
}
