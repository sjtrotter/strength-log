package cloud.trotter.log.strength.diag

import android.app.ActivityManager
import android.app.ApplicationExitInfo
import android.content.Context
import androidx.annotation.RequiresApi
import java.io.File
import java.io.Reader

internal fun <T> newExitRecords(records: List<T>, storedAt: Long, timestamp: (T) -> Long): List<T> =
    records.filter { timestamp(it) > storedAt }.sortedBy(timestamp)

internal fun mainThreadFrames(reader: Reader): List<String> {
    val frames = mutableListOf<String>()
    var inMain = false
    var bytes = 0
    for (line in reader.buffered().lineSequence()) {
        if (!inMain) {
            if (!line.startsWith("\"main\"")) continue
            inMain = true
        }
        if (line.isBlank()) break
        bytes += line.toByteArray(Charsets.UTF_8).size + 1
        if (bytes > 4096) break
        val frame = line.trim()
        if (frame.startsWith("at ")) frames += frame
        else nativeFrame(frame)?.let { frames += it }
        if (frames.size == 40) break
    }
    return frames
}

// Native trace lines contain library paths; retain only the frame number, address and symbol.
private fun nativeFrame(line: String): String? {
    val match = nativeFramePrefix.find(line) ?: return null
    val symbol = line.substringBefore(" (BuildId:").substringAfter(" (", "").removeSuffix(")")
        .takeIf { it.isNotEmpty() && '/' !in it && '\\' !in it }
    return "native:${match.groupValues[1]}:pc=${match.groupValues[2]}" + (symbol?.let { ":$it" } ?: "")
}

private val nativeFramePrefix = Regex("""^native:\s+(#\d+)\s+pc\s+([0-9a-fA-F]+)\s+""")

@RequiresApi(30)
internal fun FileDiagLog.recordLastExits(context: Context) {
    runCatching {
        val marker = File(context.noBackupFilesDir, "diag/last_exit_at")
        val stored = runCatching { marker.readText().trim().toLong() }.getOrDefault(0L)
        val records = context.getSystemService(ActivityManager::class.java)
            .getHistoricalProcessExitReasons(context.packageName, 0, 5)
        val fresh = newExitRecords(records, stored) { it.timestamp }
        fresh.forEach { exit ->
            val reason = ApplicationExitInfo::class.java.fields.firstOrNull {
                it.name.startsWith("REASON_") && it.getInt(null) == exit.reason
            }?.name ?: "REASON_UNKNOWN"
            val fields = mutableListOf<Pair<String, Any?>>("reason" to reason, "status" to exit.status,
                "importance" to exit.importance, "at" to exit.timestamp)
            exit.description?.let { fields += "description" to DiagText(sanitizeDiagnosticText(it)) }
            log("last_exit", *fields.toTypedArray())
            if (exit.reason == ApplicationExitInfo.REASON_ANR) runCatching {
                exit.traceInputStream?.bufferedReader()?.use { reader ->
                    mainThreadFrames(reader).forEachIndexed { index, frame ->
                        log("anr_frame", "n" to (index + 1), "at" to DiagText(sanitizeDiagnosticText(frame)))
                    }
                }
            }
        }
        fresh.lastOrNull()?.let {
            marker.parentFile?.mkdirs()
            marker.writeText(it.timestamp.toString())
        }
    }
}
