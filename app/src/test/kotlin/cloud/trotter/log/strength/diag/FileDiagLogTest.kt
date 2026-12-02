package cloud.trotter.log.strength.diag

import android.app.Application
import android.content.Context
import android.content.ContextWrapper
import android.content.Intent
import android.net.Uri
import androidx.test.core.app.ApplicationProvider
import cloud.trotter.log.strength.transfer.csv.CsvImportError
import cloud.trotter.log.strength.transfer.backup.BackupError
import java.io.IOException
import java.io.File
import java.time.Duration
import java.time.format.DateTimeParseException
import kotlin.coroutines.cancellation.CancellationException
import kotlinx.serialization.SerializationException
import org.robolectric.shadows.ShadowSystemClock
import java.time.OffsetDateTime
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowLog

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
class FileDiagLogTest {
    private val context: Context get() = ApplicationProvider.getApplicationContext()
    private val directory: File get() = File(context.noBackupFilesDir, "diag")

    @Before fun clearFiles() {
        directory.deleteRecursively()
        File(context.cacheDir, "diag-shares").deleteRecursively()
        ShadowLog.clear()
    }

    @Test fun lineFormatAndLogcatMatch() = runTest {
        val log = FileDiagLog(context, backgroundScope)
        log.log("event", "number" to 42, "flag" to true, "role" to Thread.State.RUNNABLE)
        val line = log.export().readLines().single()
        val timestamp = line.substringBefore(' ')
        assertNotNull(OffsetDateTime.parse(timestamp))
        assertTrue(timestamp.matches(Regex(".*\\.\\d{3}[+-]\\d{2}:\\d{2}")))
        assertTrue(line.matches(Regex(".+ up=\\d+ seq=1 event number=42 flag=true role=RUNNABLE")))
        assertEquals(line, ShadowLog.getLogsForTag("exlog").single().msg)
    }

    @Test fun stringsAreSanitizedAndBothLimitsAreApplied() = runTest {
        val log = FileDiagLog(context, backgroundScope)
        log.log("sanitize", "value" to "a b\nc\rd\te", "long" to "x".repeat(100))
        log.log("limit", *Array(30) { "field$it" to "y".repeat(100) })
        val lines = log.export().readLines()
        assertTrue(lines[0].endsWith("value=a_b_c_d_e long=${"x".repeat(64)}"))
        assertEquals(1024, lines[1].length)
        assertEquals(2, lines.size)
    }

    @Test fun unknownValuesNeverCallToString() = runTest {
        val log = FileDiagLog(context, backgroundScope)
        log.log("event", "value" to object {
            override fun toString(): String = error("Private note")
        })
        assertTrue(log.export().readText().contains("value=unsupported"))
    }

    @Test fun rotationCapsBothFilesAndExportCopiesPreviousThenCurrent() = runTest {
        val log = FileDiagLog(context, backgroundScope)
        val fields = Array(18) { "field$it" to "x".repeat(64) }
        repeat(23) { batch ->
            repeat(100) { log.log("event", "id" to (batch * 100 + it), *fields) }
            log.export()
        }
        val previous = File(directory, "previous.log")
        val current = File(directory, "current.log")
        assertTrue(previous.length() > 256 * 1024)
        assertTrue(previous.length() <= 1048576)
        assertTrue(current.length() in 1..1048576)
        assertTrue(previous.length() + current.length() <= 2097152)
        val exported = log.export().readLines()
        assertEquals(previous.readLines() + current.readLines(), exported)
        val ids = exported.map { Regex(" id=(\\d+)").find(it)!!.groupValues[1].toInt() }
        assertEquals(ids.sorted(), ids)
        assertEquals(2299, ids.last())
    }

    @Test fun exportIncludesEveryEarlierLineAndOverwritesTheShare() = runTest {
        val log = FileDiagLog(context, backgroundScope)
        repeat(100) { log.log("event", "id" to it) }
        val file = log.export()
        assertEquals(100, file.readLines().size)
        log.log("last")
        assertEquals(file, log.export())
        assertEquals(101, file.readLines().size)
        assertTrue(file.readLines().last().endsWith(" last"))
    }

    @Test fun exportingAFullQueueDoesNotEvictALine() = runTest {
        val log = FileDiagLog(context, backgroundScope)
        repeat(256) { log.log("event", "id" to it) }
        val lines = log.export().readLines()
        assertEquals(256, lines.size)
        assertFalse(lines.any { " dropped " in it })
    }

    @Test fun concurrentLoggingBelowCapacityLosesNothing() = runTest {
        val log = FileDiagLog(context, backgroundScope)
        coroutineScope {
            repeat(200) { id -> launch(Dispatchers.Default) { log.log("event", "id" to id) } }
        }
        val lines = log.export().readLines()
        assertEquals(200, lines.size)
        assertEquals((0 until 200).toSet(), lines.map { it.substringAfter(" id=").toInt() }.toSet())
    }

    @Test fun overflowReportsTheDroppedCount() = runTest {
        val log = FileDiagLog(context, backgroundScope)
        repeat(300) { log.log("event", "id" to it) }
        val exported = async { log.export() }
        runCurrent()
        val lines = exported.await().readLines()
        val drops = lines.single { " dropped n=" in it }.substringAfter(" n=").toInt()
        assertEquals(300, drops + lines.count { " event id=" in it })
        assertTrue(drops > 0)
    }

    @Test fun anUnwritableDirectoryNeverThrowsToTheCaller() = runTest {
        val blocked = File(context.cacheDir, "blocked-diag").apply { writeText(""); setReadOnly() }
        val wrapper = object : ContextWrapper(context) {
            override fun getNoBackupFilesDir(): File = blocked
        }
        val log = FileDiagLog(wrapper, backgroundScope)
        repeat(3) { log.log("event") }
        runCurrent()
        assertEquals(1, ShadowLog.getLogsForTag("exlog").count { it.type == android.util.Log.WARN })
        assertTrue(log.export().readText().isEmpty())
        blocked.setWritable(true)
        blocked.delete()
    }

    @Test fun aReadOnlyDirectoryNeverThrowsToTheCaller() = runTest {
        val readOnly = File(context.cacheDir, "readonly-diag").apply { mkdirs(); setReadOnly() }
        try {
            org.junit.Assume.assumeFalse("Filesystem ignores read-only permissions", readOnly.canWrite())
            val wrapper = object : ContextWrapper(context) {
                override fun getNoBackupFilesDir(): File = readOnly
            }
            val log = FileDiagLog(wrapper, backgroundScope)
            log.log("event")
            runCurrent()
            assertEquals(1, ShadowLog.getLogsForTag("exlog").count { it.type == android.util.Log.WARN })
            assertTrue(log.export().readText().isEmpty())
        } finally {
            readOnly.setWritable(true)
            readOnly.deleteRecursively()
        }
    }

    @Test fun crashRecordsFramesAndCausesWithoutMessagesAndAlwaysDelegates() = runTest {
        val log = FileDiagLog(context, backgroundScope)
        val secret = "My private workout note"
        val error = IOException(secret, IllegalArgumentException(secret, RuntimeException(secret)))
        error.stackTrace = Array(14) { StackTraceElement("Example$it", "run", "Example.kt", it + 10) }
        var delegated: Throwable? = null
        val handler = DiagCrashHandler(log) { _, failure -> delegated = failure }
        handler.uncaughtException(Thread.currentThread(), error)
        assertEquals(error, delegated)
        val text = log.export().readText()
        assertEquals(3, text.lineSequence().count { " crash " in it })
        assertTrue(text.contains("class=java.io.IOException"))
        assertTrue(text.contains("frames=Example0.run:10|Example1.run:11"))
        assertTrue(text.contains("Example11.run:21"))
        assertFalse(text.contains("Example12"))
        assertFalse(text.contains(secret))
        assertTrue(text.contains("class=java.lang.IllegalArgumentException"))
        assertTrue(text.contains("class=java.lang.RuntimeException"))
    }

    @Test fun crashIncludesOnlyTheTopLevelAllowedMessageCutTo200() = runTest {
        val log = FileDiagLog(context, backgroundScope)
        val error = IllegalStateException("allowed message\n" + "x".repeat(250), RuntimeException("cause-sentinel"))
        DiagCrashHandler(log, null).uncaughtException(Thread.currentThread(), error)
        val text = log.export().readText()
        val msg = text.lineSequence().first().substringAfter(" msg=").substringBefore(' ')
        assertEquals(("allowed_message_" + "x".repeat(250)).take(200), msg)
        assertFalse(text.contains("cause-sentinel"))
    }

    @Test fun errorRecordsClassMessageCausesAndThreeFrames() = runTest {
        val log = FileDiagLog(context, backgroundScope)
        val error = IllegalStateException("allowed message\n" + "x".repeat(250),
            IOException("/sentinel/path", SecurityException("cause-sentinel", RuntimeException("hidden",
                Error("fourth-cause")))))
        error.stackTrace = Array(5) { StackTraceElement("Example$it", "run", "Example.kt", it + 10) }
        log.error("example.read", error)
        val line = log.export().readLines().single()
        assertTrue(line.contains(" error where=example.read class=java.lang.IllegalStateException"))
        assertEquals(("allowed_message_" + "x".repeat(250)).take(200),
            line.substringAfter(" msg=").substringBefore(' '))
        assertTrue(line.contains("causes=java.io.IOException|java.lang.SecurityException|java.lang.RuntimeException"))
        assertTrue(line.endsWith("frames=Example0.run:10|Example1.run:11|Example2.run:12"))
        listOf("sentinel", "hidden", "fourth-cause", "Example3", "java.lang.Error").forEach {
            assertFalse(line.contains(it))
        }
        assertTrue(line.length <= 1024)
    }

    @Test fun errorOmitsMessagesForEveryDenylistedHierarchy() = runTest {
        val log = FileDiagLog(context, backgroundScope)
        val failures = listOf(
            object : IOException("/sentinel/private/file") {},
            NumberFormatException("sentinel-number"),
            object : SecurityException("sentinel-security") {},
            DateTimeParseException("sentinel-date", "sentinel-input", 0),
            object : SerializationException("sentinel-json") {},
            CsvImportError.MissingApproval(listOf("sentinel-exercise-name")),
            BackupError.InvalidCustomExercise("sentinel-backup-name"),
        )
        failures.forEachIndexed { index, error -> log.error("denied.$index", error) }
        val lines = log.export().readLines()
        assertEquals(failures.size, lines.size)
        lines.forEach { line ->
            assertFalse(line.contains(" msg="))
            assertFalse(line.contains(" causes="))
            assertFalse(line.contains("sentinel"))
        }
    }

    @Test fun cancellationAndSubclassesWriteNothing() = runTest {
        val log = FileDiagLog(context, backgroundScope)
        log.error("cancel", CancellationException("sentinel-cancel"))
        log.error("cancel", object : CancellationException("sentinel-subclass") {})
        assertTrue(log.export().readText().isEmpty())
        assertTrue(ShadowLog.getLogsForTag("exlog").isEmpty())
    }

    @Test fun errorsAreRateLimitedPerWhereAndClassAndReportRepeats() = runTest {
        val log = FileDiagLog(context, backgroundScope)
        log.error("one", IllegalStateException("first"))
        repeat(3) { log.error("one", IllegalStateException("suppressed")) }
        log.error("two", IllegalStateException("other-where"))
        log.error("one", RuntimeException("other-class"))
        ShadowSystemClock.advanceBy(Duration.ofMillis(59_999))
        log.error("one", IllegalStateException("suppressed"))
        assertEquals(3, log.export().readLines().size)
        ShadowSystemClock.advanceBy(Duration.ofMillis(1))
        log.error("one", IllegalStateException("next"))
        val lines = log.export().readLines()
        assertEquals(4, lines.size)
        assertTrue(lines.last().contains("msg=next"))
        assertTrue(lines.last().endsWith("repeats=4"))
        assertFalse(lines.any { "suppressed" in it })
        ShadowSystemClock.advanceBy(Duration.ofSeconds(60))
        log.error("one", IllegalStateException("reset"))
        assertFalse(log.export().readLines().last().contains("repeats="))
    }

    @Test fun exportPrependsSnapshotAndDroppedCountSurvivesAFlush() = runTest {
        val log = FileDiagLog(context, backgroundScope)
        repeat(300) { log.log("event", "id" to it) }
        val header = "# snapshot\nfield=unavailable\n"
        val text = log.export(header).readText()
        assertTrue(text.startsWith(header))
        assertTrue(text.contains(" event id="))
        val dropped = log.droppedLineCount
        assertTrue(dropped > 0)
        log.export()
        assertEquals(dropped, log.droppedLineCount)
    }

    @Test fun crashStillDelegatesWhenDiskFails() = runTest {
        directory.writeText("blocked")
        val log = FileDiagLog(context, backgroundScope)
        var called = false
        DiagCrashHandler(log) { _, _ -> called = true }.uncaughtException(Thread.currentThread(), Error("secret"))
        assertTrue(called)
    }

    @Test fun chooserExtrasAndUriContentAreAbsent() = runTest {
        val log = FileDiagLog(context, backgroundScope)
        val secret = "Private workout note"
        val inner = Intent(Intent.ACTION_VIEW, Uri.parse("https://private.example/secret?q=$secret"))
            .putExtra("note", secret)
        log.startActivity(Intent.createChooser(inner, secret).putExtra("note", secret), 17)
        val text = log.export().readText()
        assertTrue(text.contains("action=android.intent.action.CHOOSER"))
        assertTrue(text.contains("inner=android.intent.action.VIEW"))
        assertFalse(text.contains(secret))
        assertFalse(text.contains("private.example"))
        assertFalse(text.contains("secret"))
    }
}
