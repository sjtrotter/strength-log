package cloud.trotter.log.strength.diag

import cloud.trotter.log.strength.domain.diag.DiagLog
import android.content.Context
import android.os.SystemClock
import android.util.Log
import cloud.trotter.log.strength.di.ApplicationScope
import cloud.trotter.log.strength.transfer.backup.BackupError
import cloud.trotter.log.strength.transfer.csv.CsvImportError
import dagger.hilt.android.qualifiers.ApplicationContext
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.time.OffsetDateTime
import java.time.format.DateTimeFormatter
import java.time.format.DateTimeParseException
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.coroutines.cancellation.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.launch
import kotlinx.coroutines.isActive
import kotlinx.coroutines.selects.select

@Singleton
class FileDiagLog @Inject constructor(
    @ApplicationContext private val context: Context,
    @ApplicationScope scope: CoroutineScope,
) : DiagLog {
    private sealed interface Write {
        data class Line(val text: String) : Write
        data class Export(val header: String, val result: CompletableDeferred<File>) : Write
    }

    private val sequence = AtomicLong()
    private val dropped = AtomicLong()
    private val totalDropped = AtomicLong()
    val droppedLineCount: Long get() = totalDropped.get()
    private data class ErrorRate(val at: Long, var repeats: Long = 0)
    private val errorRates = mutableMapOf<Pair<String, String>, ErrorRate>()
    private val warned = AtomicBoolean()
    private val lock = Any()
    private val directory = File(context.noBackupFilesDir, "diag")
    private val current = File(directory, "current.log")
    private val previous = File(directory, "previous.log")
    private var stream: FileOutputStream? = null
    private val lines = Channel<String>(QUEUE_CAPACITY, BufferOverflow.DROP_OLDEST) { recordDrop() }
    private val exports = Channel<Write.Export>(Channel.UNLIMITED) {
        it.result.completeExceptionally(IOException("Diagnostic writer stopped"))
    }

    init {
        scope.launch {
            try {
                while (isActive) {
                    val write = select<Write> {
                        exports.onReceive { it }
                        lines.onReceive { Write.Line(it) }
                    }
                    synchronized(lock) {
                        runCatching { writeDrops() }.onFailure { diskFailure() }
                        when (write) {
                            is Write.Line -> runCatching { append(write.text) }.onFailure { diskFailure() }
                            is Write.Export -> {
                                // The bounded snapshot includes every earlier line still in the queue.
                                // Exports use a separate mailbox so requesting one cannot evict a line.
                                repeat(QUEUE_CAPACITY) {
                                    val text = lines.tryReceive().getOrNull() ?: return@repeat
                                    runCatching { append(text) }.onFailure { diskFailure() }
                                }
                                runCatching { copyExport(write.header) }
                                    .onSuccess { write.result.complete(it) }
                                    .onFailure { diskFailure(); write.result.completeExceptionally(it) }
                            }
                        }
                    }
                }
            } finally {
                lines.cancel()
                exports.cancel()
                synchronized(lock) { runCatching { stream?.close() }; stream = null }
            }
        }
    }

    override fun log(kind: String, vararg fields: Pair<String, Any?>) {
        runCatching {
            enqueue(line(kind, fields.toList()))
        }
    }

    override fun error(where: String, error: Throwable) {
        if (error is CancellationException) return
        runCatching {
            synchronized(errorRates) {
                val key = where to error.javaClass.name
                val now = SystemClock.elapsedRealtime()
                val rate = errorRates[key]
                if (rate != null && now - rate.at < 60_000) {
                    rate.repeats++
                    return
                }
                val fields = mutableListOf<Pair<String, Any?>>("where" to where,
                    "class" to DiagText(error.javaClass.name))
                diagnosticMessage(error)?.let { fields += "msg" to DiagText(it) }
                error.cause?.let { cause ->
                    fields += "causes" to DiagText(generateSequence(cause) { it.cause }
                        .take(3).joinToString("|") { it.javaClass.name })
                }
                fields += "frames" to DiagText(frames(error, 3))
                if (rate != null && rate.repeats > 0) fields += "repeats" to rate.repeats
                enqueue(line("error", fields))
                errorRates[key] = ErrorRate(now)
            }
        }
    }

    private fun enqueue(text: String) {
        runCatching { Log.i(TAG, text) }
        if (lines.trySend(text).isFailure) recordDrop()
    }

    private fun recordDrop() {
        dropped.incrementAndGet()
        totalDropped.incrementAndGet()
    }

    suspend fun export(header: String = ""): File {
        val result = CompletableDeferred<File>()
        exports.send(Write.Export(header, result))
        return result.await()
    }

    internal fun crash(thread: Thread, error: Throwable) {
        runCatching {
            synchronized(lock) {
                var cause: Throwable? = error
                repeat(3) { index ->
                    val failure = cause ?: return@repeat
                    val fields = mutableListOf<Pair<String, Any?>>("thread" to thread.name,
                        "class" to DiagText(failure.javaClass.name), "cause" to index)
                    if (index == 0) diagnosticMessage(failure)?.let { fields += "msg" to DiagText(it) }
                    fields += "frames" to DiagText(frames(failure, 12))
                    val text = line("crash", fields)
                    runCatching { Log.i(TAG, text) }
                    runCatching { append(text) }.onFailure { diskFailure() }
                    cause = failure.cause
                }
            }
        }
    }

    private fun line(kind: String, fields: List<Pair<String, Any?>>): String = buildString {
        append(OffsetDateTime.now().format(TIMESTAMP))
        append(" up=").append(SystemClock.elapsedRealtime())
        append(" seq=").append(sequence.incrementAndGet()).append(' ').append(kind.replace('\n', '_').replace('\r', '_').take(64))
        fields.forEach { (key, value) -> append(' ').append(token(key)).append('=').append(formatValue(value)) }
    }.take(MAX_LINE)

    private fun formatValue(value: Any?): String = when (value) {
        null -> "none"
        is DiagText -> value.text
        is String -> token(value)
        is Enum<*> -> token(value.name)
        is Boolean, is Byte, is Short, is Int, is Long, is Float, is Double -> value.toString()
        else -> "unsupported"
    }

    private fun token(value: String): String = value.take(64).map { if (it.isWhitespace()) '_' else it }.joinToString("")

    private fun writeDrops() {
        val count = dropped.get()
        if (count == 0L) return
        val text = line("dropped", listOf("n" to count))
        Log.i(TAG, text)
        append(text)
        dropped.addAndGet(-count)
    }

    private fun append(line: String) {
        val bytes = (line + "\n").toByteArray(Charsets.UTF_8)
        directory.mkdirs()
        if (current.length() + bytes.size > MAX_BYTES) {
            stream?.close()
            stream = null
            if (previous.exists() && !previous.delete()) throw IOException("Diagnostic rotation delete failed")
            if (!current.renameTo(previous)) throw IOException("Diagnostic rotation rename failed")
        }
        val output = stream ?: FileOutputStream(current, true).also { stream = it }
        output.write(bytes)
    }

    private fun copyExport(header: String): File {
        val file = File(context.cacheDir, "diag-shares/exercise-log-diagnostics.txt")
        file.parentFile?.mkdirs()
        FileOutputStream(file).use { output ->
            if (header.isNotEmpty()) output.write((header.trimEnd() + "\n").toByteArray(Charsets.UTF_8))
            listOf(previous, current).filter { it.exists() }.forEach { source ->
                source.inputStream().use { it.copyTo(output) }
            }
        }
        return file
    }

    private fun diskFailure() {
        runCatching { stream?.close() }
        stream = null
        if (warned.compareAndSet(false, true)) runCatching { Log.w(TAG, "Diagnostic file unavailable") }
    }

    private companion object {
        const val TAG = "exlog"
        const val QUEUE_CAPACITY = 256
        const val MAX_LINE = 1024
        const val MAX_BYTES = 1024 * 1024
        val TIMESTAMP: DateTimeFormatter = DateTimeFormatter.ofPattern("yyyy-MM-dd'T'HH:mm:ss.SSSxxx")
    }
}

internal class DiagText(val text: String)

internal fun sanitizeDiagnosticText(value: String): String =
    value.take(200).map { if (it.isWhitespace()) '_' else it }.joinToString("")

internal fun diagnosticMessage(error: Throwable): String? {
    if (error is IOException || error is IllegalArgumentException || error is SecurityException ||
        error is DateTimeParseException || error is CsvImportError || error is BackupError) return null
    if (generateSequence<Class<*>>(error.javaClass) { it.superclass }
            .any { it.name == "kotlinx.serialization.SerializationException" }) return null
    return error.message?.let(::sanitizeDiagnosticText)
}

private fun frames(error: Throwable, count: Int): String = error.stackTrace.take(count).joinToString("|") {
    "${it.className}.${it.methodName}:${it.lineNumber}"
}.map { if (it.isWhitespace()) '_' else it }.joinToString("")
