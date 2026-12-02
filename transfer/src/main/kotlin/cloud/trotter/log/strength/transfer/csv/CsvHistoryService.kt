package cloud.trotter.log.strength.transfer.csv

import cloud.trotter.log.strength.domain.diag.DiagLog
import kotlinx.coroutines.CancellationException
import cloud.trotter.log.strength.data.HistoryRepository
import cloud.trotter.log.strength.data.CatalogRepository
import cloud.trotter.log.strength.domain.model.MovementPattern
import java.io.InputStream
import java.io.OutputStream
import kotlinx.coroutines.flow.first

/**
 * The CSV history export/import, wired to the data layer — the CSV
 * counterpart of [cloud.trotter.log.strength.transfer.backup.BackupService].
 * The public surface is Uri-free (streams and strings only, D9); `:app`
 * supplies the share-sheet/SAF plumbing.
 *
 * Import is two calls by design: [preview] never touches the database — it
 * only builds the read-only preview/confirm model — and [commit] writes only
 * after the caller has let the user review and, if needed,
 * correct each unmatched exercise name's pattern (PLAN.md A2).
 */
class CsvHistoryService(
    private val repository: HistoryRepository,
    private val catalog: CatalogRepository,
    private val diag: DiagLog = DiagLog.None,
) {

    suspend fun exportTo(out: OutputStream) = transfer("csv_export") {
        val history = repository.exportSessionHistory()
        val csv = HistoryCsvWriter.export(
            history.sessions, history.sessionSets, history.unit, cardioSessions = history.cardioSessions,
            cardioSets = history.cardioSets,
        )
        out.write(csv.toByteArray(Charsets.UTF_8))
        out.flush()
        diag.log("csv_export", "outcome" to "ok", "rows" to (history.sessionSets.size + history.cardioSets.values.sumOf { it.size }),
            "sessions" to (history.sessions.size + history.cardioSessions.size))
    }

    /** Parses and validates [input] end-to-end and returns the preview/confirm
     *  model. Throws a typed [CsvImportError] on any problem; nothing is
     *  written to the device by this call. */
    suspend fun preview(input: InputStream): CsvImportPreview = transfer("csv_preview") {
        val text = HistoryCsvReader.readCapped(input)
        val catalog = this.catalog.catalogFlow.first()
        HistoryCsvReader.preview(text, catalog).also { logPreview("csv_preview", it) }
    }

    /**
     * Commits a [preview] the caller has reviewed: creates a custom exercise
     * for each unmatched name using [approvedPatterns], then appends every
     * session not already present with the same title, second-precision completion
     * time, and ordered CSV-normalized sets in one `:data` staging transaction
     * ([HistoryRepository.importSessionHistory]). Two truly identical sessions
     * completed within one second collide; that is an acceptable interchange
     * limitation because CSV stores no finer completion time or set identity.
     * Throws [CsvImportError.MissingApproval] — writing nothing — if
     * [approvedPatterns] doesn't cover every unmatched name.
     */
    suspend fun commit(preview: CsvImportPreview, approvedPatterns: Map<String, MovementPattern> = emptyMap()) = transfer("csv_commit", preview) {
        val plan = CsvHistoryImporter.commit(preview, approvedPatterns, repository.exportSessionHistory())
        repository.importSessionHistory(plan.sessions, plan.newCustomExercises, plan.cardioSessions)
        logPreview("csv_commit", preview)
    }
    private fun logPreview(kind: String, preview: CsvImportPreview) {
        diag.log(kind, "outcome" to "ok", "rows" to (preview.sessions.sumOf { it.sets.size } + preview.cardioSessions.sumOf { it.sets.size }),
            "sessions" to (preview.sessions.size + preview.cardioSessions.size), "unmatched" to preview.unmatchedNames.size)
    }

    private suspend fun <T> transfer(kind: String, preview: CsvImportPreview? = null, block: suspend () -> T): T = try {
        block()
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        diag.log(kind, "outcome" to "failed", "error" to e.javaClass.simpleName,
            "line" to (e as? CsvImportError.MalformedRow)?.line,
            "unmatched" to preview?.unmatchedNames?.size, "sessions" to preview?.let { it.sessions.size + it.cardioSessions.size },
            "rows" to preview?.let { it.sessions.sumOf { session -> session.sets.size } + it.cardioSessions.sumOf { session -> session.sets.size } })
        throw e
    }
}
