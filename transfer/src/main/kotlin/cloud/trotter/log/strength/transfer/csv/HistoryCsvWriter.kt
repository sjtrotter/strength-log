package cloud.trotter.log.strength.transfer.csv

import cloud.trotter.log.strength.data.mapping.sides
import cloud.trotter.log.strength.domain.model.SideResult
import cloud.trotter.log.strength.domain.model.LoggedSet
import cloud.trotter.log.strength.domain.model.SetKind
import cloud.trotter.log.strength.domain.library.TrackingType
import cloud.trotter.log.strength.domain.standards.SetFormatter
import cloud.trotter.log.strength.data.db.entity.SessionSetEntity
import cloud.trotter.log.strength.data.db.entity.WorkoutSessionEntity
import cloud.trotter.log.strength.data.db.entity.CardioSessionEntity
import cloud.trotter.log.strength.domain.units.WeightUnit
import cloud.trotter.log.strength.domain.model.CardioActivity
import cloud.trotter.log.strength.domain.model.CardioSetResult
import cloud.trotter.log.strength.transfer.SessionDurationBounds
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import cloud.trotter.log.strength.domain.model.Measure

/**
 * Renders session history as Strong-compatible CSV (PLAN.md A2/A5): one row
 * per performed set for strength, one row per cardio set, or one summary for
 * cardio without sets, using [HISTORY_CSV_HEADER]'s column layout. Pure and
 * Android-free — [cloud.trotter.log.strength.transfer.csv.CsvHistoryService]
 * supplies the data from
 * [cloud.trotter.log.strength.data.HistoryRepository.exportSessionHistory].
 *
 * Strength Duration is `H:MM:SS` of `completedAt - startedAt` (Strong's own
 * on-disk format) when the session carries a real start stamp (session-start
 * capture), and empty otherwise — never a synthesized estimate. Strength import
 * ([CsvHistoryImporter]) never reads this column back: a CSV round-trip has no
 * reliable start-time semantics (a foreign file's Duration column format isn't
 * ours to trust), so re-deriving `startedAt` from it would be a guess dressed
 * up as recorded data.
 */
object HistoryCsvWriter {

    private val DATE_FORMAT: DateTimeFormatter = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss")

    /**
     * [sessions] and [sessionSets] come straight off `ORDER BY id` queries
     * (`:data`'s deterministic read surface); this function re-sorts sessions
     * by (completedAt, id) and, within a session, keeps sets in `id` order —
     * `:data` always inserts a session's sets in exercise-position-then-
     * setIndex order (one contiguous batch per completed day, per slot, in
     * `setIndex` order), so ascending id already *is* that order. Two exports
     * of the same state are therefore byte-identical. [cardioSets] lists already
     * follow stored position order and are written in that order.
     */
    fun export(
        sessions: List<WorkoutSessionEntity>,
        sessionSets: List<SessionSetEntity>,
        unit: WeightUnit,
        zone: ZoneId = ZoneId.systemDefault(),
        cardioSessions: List<CardioSessionEntity> = emptyList(),
        cardioSets: Map<Long, List<CardioSetResult>> = emptyMap(),
    ): String {
        val setsBySession = sessionSets.groupBy { it.sessionId }
        val rows = mutableListOf<List<String>>()
        rows.add(HISTORY_CSV_HEADER)
        val history = sessions.map { HistoryRow.Strength(it) } + cardioSessions.map { HistoryRow.Cardio(it) }
        for (item in history.sortedWith(compareBy({ it.completedAt }, { it.id }, { it is HistoryRow.Cardio }))) {
            when (item) {
                is HistoryRow.Strength -> writeStrengthRows(rows, item.session, setsBySession, unit, zone)
                is HistoryRow.Cardio -> writeCardioRows(rows, item.session, cardioSets[item.id].orEmpty(), zone)
            }
        }
        return rows.joinToString("\r\n", postfix = "\r\n") { Csv.writeRow(it) }
    }

    private sealed interface HistoryRow {
        val completedAt: Long
        val id: Long
        data class Strength(val session: WorkoutSessionEntity) : HistoryRow {
            override val completedAt = session.completedAt
            override val id = session.id
        }
        data class Cardio(val session: CardioSessionEntity) : HistoryRow {
            override val completedAt = session.completedAt
            override val id = session.id
        }
    }

    private fun writeStrengthRows(
        rows: MutableList<List<String>>,
        session: WorkoutSessionEntity,
        setsBySession: Map<Long, List<SessionSetEntity>>,
        unit: WeightUnit,
        zone: ZoneId,
    ) {
            val date = DATE_FORMAT.format(Instant.ofEpochMilli(session.completedAt).atZone(zone))
            val duration = durationField(session)
            val sets = setsBySession[session.id].orEmpty().filter { it.done }.sortedBy { it.id }
            for (set in sets) {
                // A set's tracking type is read off its own values (the same
                // fallback history rendering uses, so no catalog lookup is needed
                // and a deleted/custom exercise still exports correctly): a hold
                // has seconds, a pure-reps set has reps but no load, everything
                // else is weight×reps. TIMED writes Seconds with a blank Reps;
                // REPS writes Reps with a blank Weight; WEIGHTED is unchanged.
                val tracking = SetFormatter.trackingOfSet(LoggedSet(set.weightLb, set.reps, SetKind.WORK,
                    set.done, set.seconds, sides = set.sides()))
                val isTimed = tracking == TrackingType.TIMED
                val isReps = tracking == TrackingType.REPS
                // A REPS set has no load; a TIMED hold with no added load has no
                // load either. Every other set writes its weight.
                val weightCell =
                    if (isReps || isTimed && set.weightLb == 0.0) "" else formatWeight(unit.fromLb(set.weightLb))
                val sides = set.sides()
                fun sideCells(side: SideResult?): List<String> = listOf(
                    if (side == null || weightCell.isEmpty()) "" else formatWeight(unit.fromLb(side.weightLb)),
                    if (side == null || isTimed) "" else side.reps.toString(),
                    if (side == null || !isTimed) "" else side.seconds.toString(),
                )
                rows.add(
                    listOf(
                        date,
                        Csv.neutralizeFormula(session.dayTitle),
                        duration,
                        Csv.neutralizeFormula(set.exerciseName),
                        (set.setIndex + 1).toString(),
                        "", // Set Type — reserved for the exact cardio discriminator
                        weightCell,
                        unit.name.lowercase(),
                        if (isTimed) "" else set.reps.toString(),
                        "", // Distance — not tracked
                        "", // Distance Unit — not tracked
                        if (isTimed) set.seconds.toString() else "", // Seconds
                        "", // Notes — not tracked
                        "", // Workout Notes — not tracked
                        "", // RPE — not tracked
                        Csv.neutralizeFormula(session.planName.orEmpty()),
                    ) + List(9) { "" } + set.rir?.toString().orEmpty() + sideCells(sides?.left) + sideCells(sides?.right) + List(4) { "" },
                )
            }
    }

    private fun writeCardioRows(
        rows: MutableList<List<String>>,
        session: CardioSessionEntity,
        sets: List<CardioSetResult>,
        zone: ZoneId,
    ) {
        val date = DATE_FORMAT.format(Instant.ofEpochMilli(session.completedAt).atZone(zone))
        fun row(position: Int?, set: CardioSetResult?): List<String> = listOf(
            date,
            Csv.neutralizeFormula(session.dayId.orEmpty()),
            formatDuration(session.seconds),
            Csv.neutralizeFormula(session.label),
            position?.let { (it + 1).toString() }.orEmpty(),
            CARDIO_MARKER,
            "",
            "",
            "",
            set?.metres?.toString().orEmpty(),
            if (set?.metres != null) "m" else "",
            (set?.elapsedSeconds ?: session.seconds).toString(),
            "",
            "",
            "",
            Csv.neutralizeFormula(session.planName.orEmpty()),
            Csv.neutralizeFormula(session.activity.orEmpty()),
            set?.spec?.role?.name.orEmpty(),
            set?.spec?.end?.let(::formatCardioMeasure).orEmpty(),
            set?.spec?.aim?.let(::formatCardioMeasure).orEmpty(),
            (set?.spec?.hard ?: session.hard).toString(),
            set?.status?.name.orEmpty(),
            set?.distanceSource?.name.orEmpty(),
            if (set == null) session.stepsCompleted.toString() else "",
            if (set == null) Csv.neutralizeFormula(session.mode) else "",
            "",
            "", "", "", "", "", "",
            set?.metresAtEnd?.toString().orEmpty(),
            set?.secondsAtEnd?.let { formatCardioMeasure(Measure.Time(it)) }.orEmpty(),
            set?.readingSource?.name.orEmpty(),
            session.consoleJson.orEmpty(),
        )
        // Set rows only import with a known activity; anything else keeps its summary row.
        if (sets.isEmpty() || CardioActivity.entries.none { it.name == session.activity }) {
            rows.add(row(null, null))
        } else {
            sets.forEachIndexed { position, set -> rows.add(row(position, set)) }
        }
    }

    /** Whole numbers print without a trailing ".0" (Strong's own convention);
     *  fractional display weights (kg conversions) keep their precision. */
    private fun formatWeight(value: Double): String =
        if (value == Math.floor(value) && !value.isInfinite()) value.toLong().toString() else value.toString()

    /** `H:MM:SS` of the session's real wall-clock duration, or `""` when there
     *  is no [WorkoutSessionEntity.startedAt] to measure from (see class doc).
     *  A span outside a sane session length — negative (a corrupt stamp), or
     *  past [SessionDurationBounds.MAX_MILLIS] (a stale stamp that outlived its
     *  calendar day or a crash) — prints empty rather than a garbage duration
     *  like `27:00:00`. The same ceiling the calorie estimate refuses, so CSV
     *  and Health Connect agree on what a real session looks like. */
    private fun durationField(session: WorkoutSessionEntity): String {
        val startedAt = session.startedAt ?: return ""
        val durationMillis = session.completedAt - startedAt
        if (durationMillis < 0 || durationMillis > SessionDurationBounds.MAX_MILLIS) return ""
        val totalSeconds = durationMillis / 1000
        val hours = totalSeconds / 3600
        val minutes = (totalSeconds % 3600) / 60
        val seconds = totalSeconds % 60
        return "%d:%02d:%02d".format(hours, minutes, seconds)
    }

    private fun formatDuration(totalSeconds: Int): String =
        "%d:%02d:%02d".format(totalSeconds / 3600, totalSeconds % 3600 / 60, totalSeconds % 60)
}
