package cloud.trotter.log.strength.ui.log

import cloud.trotter.log.strength.data.mapping.sides
import cloud.trotter.log.strength.data.db.entity.SessionSetEntity
import cloud.trotter.log.strength.data.db.entity.CardioSessionEntity
import cloud.trotter.log.strength.data.decodedCardioMode
import cloud.trotter.log.strength.domain.model.CardioMode
import cloud.trotter.log.strength.domain.model.Program
import cloud.trotter.log.strength.domain.model.SetKind
import cloud.trotter.log.strength.domain.model.LoggedSet
import cloud.trotter.log.strength.domain.model.CardioActivity
import cloud.trotter.log.strength.domain.standards.SetFormatter
import cloud.trotter.log.strength.domain.units.ClockText
import cloud.trotter.log.strength.domain.units.Bodyweight
import cloud.trotter.log.strength.domain.units.WeightStepper
import cloud.trotter.log.strength.domain.units.WeightUnit
import cloud.trotter.log.strength.ui.day.DayScreenBuilder
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale
import cloud.trotter.log.strength.ui.text.UiText
import cloud.trotter.log.strength.data.serialization.ConsoleReadoutJson
import cloud.trotter.log.strength.domain.model.CardioSetResult

/**
 * The pure History Log decision logic: list-row and expanded-session
 * formatting. Kept Android-free (java.time is plain JDK) so the whole contract
 * is unit-testable on the JVM, mirroring [DayScreenBuilder] — this screen
 * deliberately reuses [DayScreenBuilder.kindLabelsForKinds] rather than
 * re-deriving the R1/TOP/B/O labeling rule (SSOT).
 */
object LogScreenBuilder {

    private val DATE_FORMAT = DateTimeFormatter.ofPattern("MMM d, yyyy", Locale.US)

    /** "Jul 6, 2026" from a session's epoch-millis completion time, device-local. */
    fun dateDisplay(completedAtMillis: Long, zone: ZoneId = ZoneId.systemDefault()): String =
        DATE_FORMAT.format(Instant.ofEpochMilli(completedAtMillis).atZone(zone))

    /**
     * The backfill offer's line: "Publish 12 past workouts" over the history
     * Health Connect has never seen, or "Publishing…" while the run is in
     * flight. [sessionCount] is the history the Log screen is showing, so the
     * number the user reads is the number of sessions they can see.
     */
    fun backfillLabel(sessionCount: Int, running: Boolean): UiText.LogBackfill = UiText.LogBackfill(running, sessionCount)

    /** Bodyweight display in [unit], matching the day screen's own convention, or
     *  null for a session that recorded none (imported history): the row drops
     *  the line rather than printing a placeholder. */
    fun bodyweightDisplay(bodyweightLb: Double?, unit: WeightUnit): String? =
        bodyweightLb?.let { WeightStepper.format(Bodyweight.display(it, unit)) }

    fun cardioModeDisplay(session: CardioSessionEntity): String = when (session.decodedCardioMode()) {
        CardioMode.OUTDOOR_RUN -> "OUTDOOR RUN"
        CardioMode.TREADMILL -> "TREADMILL"
        CardioMode.LOW_IMPACT -> "LOW IMPACT"
        CardioMode.NONE -> "NONE"
        null -> session.mode.replace('_', ' ')
    }

    fun interleave(
        strength: List<SessionListItem>,
        cardio: List<SessionListItem>,
    ): List<SessionListItem> = (strength + cardio).sortedByDescending { it.completedAt }

    fun cardioItem(
        session: CardioSessionEntity,
        sets: List<CardioSetResult> = emptyList(),
    ): SessionListItem {
        val duration = ClockText.minutesSeconds(session.seconds)
        return SessionListItem(
            sessionId = session.id,
            dateDisplay = dateDisplay(session.completedAt),
            dayLetter = session.dayId.orEmpty(),
            dayIndex = Program.accentIndex(session.dayId.orEmpty()),
            dayTitle = session.label,
            setCount = 0,
            bodyweightDisplay = null,
            expanded = false,
            completedAt = session.completedAt,
            cardioId = session.id,
            cardioSummary = cardioModeDisplay(session),
            cardioSemantics = session.label,
            cardioDuration = duration,
            cardioSets = sets,
            console = session.consoleJson?.let(ConsoleReadoutJson::decode),
            note = session.note,
            activity = CardioActivity.entries.firstOrNull { it.name == session.activity },
            cardioSeconds = if (sets.isEmpty()) 0 else session.seconds,
            planName = session.planName,
            planId = session.planId,
        )
    }

    /**
     * Groups a session's flat [sets] by exercise id, preserving first-appearance
     * order. A superset's partner has its own `exerciseId`/name, so it lands in
     * its own group — this is "grouped by exercise", not by program slot.
     *
     * Each row formats by its logged VALUE ([SetFormatter.trackingOfSet]),
     * not by looking the exercise back up in the catalog: a `session_set` row
     * can predate a reclassification (the legacy reps→seconds fixup only
     * touches live `exercise_log` rows, never history), so a legacy plank
     * logged as reps must still read as reps, never a manufactured "0s".
     */
    fun groupByExercise(sets: List<SessionSetEntity>, unit: WeightUnit): List<SessionExerciseGroup> {
        val byExercise = LinkedHashMap<String, MutableList<SessionSetEntity>>()
        for (set in sets) byExercise.getOrPut(set.exerciseId) { mutableListOf() }.add(set)

        return byExercise.values.map { group ->
            val kinds = group.map { runCatching { SetKind.valueOf(it.kind) }.getOrDefault(SetKind.WORK) }
            val labels = DayScreenBuilder.kindLabelsForKinds(kinds)
            SessionExerciseGroup(
                exerciseName = group.first().exerciseName,
                sets = group.mapIndexed { i, s ->
                    val set = LoggedSet(s.weightLb, s.reps, SetKind.WORK, s.done, s.seconds, sides = s.sides())
                    SessionSetSummary(
                        kindLabel = labels[i],
                        weightRepsDisplay = SetFormatter.summary(set, unit),
                        id = s.id,
                        weightLb = s.weightLb,
                        reps = s.reps,
                        seconds = s.seconds,
                        done = s.done,
                        tracking = SetFormatter.trackingOfSet(set),
                        sides = set.sides,
                    )
                },
            )
        }
    }
}
