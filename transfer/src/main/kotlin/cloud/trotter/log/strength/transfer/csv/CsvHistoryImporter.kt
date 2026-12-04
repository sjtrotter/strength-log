package cloud.trotter.log.strength.transfer.csv

import cloud.trotter.log.strength.data.ImportedSession
import cloud.trotter.log.strength.data.ImportedCardioSession
import cloud.trotter.log.strength.data.SessionHistorySnapshot
import cloud.trotter.log.strength.data.catalog.ExerciseCatalog
import cloud.trotter.log.strength.data.db.entity.CustomExerciseEntity
import cloud.trotter.log.strength.data.db.entity.CardioSessionEntity
import cloud.trotter.log.strength.data.db.entity.SessionSetEntity
import cloud.trotter.log.strength.data.db.entity.Slot
import cloud.trotter.log.strength.data.db.entity.WorkoutSessionEntity
import cloud.trotter.log.strength.domain.model.CardioSetResult
import cloud.trotter.log.strength.domain.model.MovementPattern
import cloud.trotter.log.strength.domain.model.SetKind
import java.util.UUID

/**
 * Turns a confirmed [CsvImportPreview] into the entities
 * [cloud.trotter.log.strength.data.HistoryRepository.importSessionHistory]
 * writes. Pure: no repository, no suspend — [CsvHistoryService] calls this
 * and then hands the result to the repository in one transaction.
 */
object CsvHistoryImporter {

    /** What [commit] built: the sessions ready to append, and any brand-new
     *  custom exercises they need created alongside them. */
    data class CommitPlan(
        val sessions: List<ImportedSession>,
        val newCustomExercises: List<CustomExerciseEntity>,
        val cardioSessions: List<ImportedCardioSession> = emptyList(),
    )

    /**
     * Resolves every [CsvImportPreview.unmatchedNames] entry via
     * [approvedPatterns] (keyed by [UnmatchedExerciseName.name], matched the
     * same case/whitespace-insensitive way the preview matched the catalog),
     * creates one custom exercise per approved name, and builds the session
     * rows to append. Throws [CsvImportError.MissingApproval] — committing
     * nothing — if any unmatched name has no entry in [approvedPatterns].
     */
    fun commit(
        preview: CsvImportPreview,
        approvedPatterns: Map<String, MovementPattern>,
        existingHistory: SessionHistorySnapshot? = null,
    ): CommitPlan {
        val approvedByNormalizedName = approvedPatterns.mapKeys { normalizeExerciseName(it.key) }
        val missing = preview.unmatchedNames
            .filter { normalizeExerciseName(it.name) !in approvedByNormalizedName }
            .map { it.name }
        if (missing.isNotEmpty()) throw CsvImportError.MissingApproval(missing)

        val newCustomExercises = preview.unmatchedNames.map { unmatched ->
            newCustomExercise(unmatched.name, approvedByNormalizedName.getValue(normalizeExerciseName(unmatched.name)))
        }
        val customIdByNormalizedName = newCustomExercises.associate { normalizeExerciseName(it.name) to it.id }

        val sessions = preview.sessions.map { session ->
            ImportedSession(
                session = WorkoutSessionEntity(
                    id = 0,
                    // No CSV row carries a program day id — this is a synthetic
                    // marker, never resolved against the live program.
                    dayId = "csv:${session.dayTitle}",
                    dayTitle = session.dayTitle,
                    // The Duration column is never read back into startedAt: this
                    // app's own export writes it (HistoryCsvWriter), but a foreign
                    // Strong/Hevy file's Duration has no verified format or
                    // semantics — treating it as a real start stamp would let
                    // untrusted input feed the HC-calories guard a fabricated
                    // window. An imported session simply has no recorded start.
                    startedAt = null,
                    completedAt = session.completedAt,
                    // CSV carries no bodyweight column, and today's configured
                    // bodyweight isn't what the lifter weighed back then.
                    bodyweightLb = null,
                ),
                sets = session.sets.map { set ->
                    val exerciseId = set.exerciseId
                        ?: customIdByNormalizedName.getValue(normalizeExerciseName(set.exerciseName))
                    SessionSetEntity(
                        id = 0,
                        sessionId = 0, // stamped by HistoryRepository.importSessionHistory
                        exerciseId = exerciseId,
                        exerciseName = set.exerciseName,
                        slot = Slot.MAIN,
                        setIndex = set.setIndex,
                        // CSV has no per-set kind (ramp/top/backoff); imported
                        // sets are logged, completed performance, so WORK is the
                        // default.
                        kind = SetKind.WORK.name,
                        weightLb = set.weightLb,
                        reps = set.reps,
                        done = true,
                        seconds = set.seconds,
                        rir = set.rir,
                    )
                },
            )
        }
        val seen = existingHistory?.let { history ->
            val setsBySession = history.sessionSets.groupBy { it.sessionId }
            history.sessions.mapTo(mutableSetOf()) { session ->
                normalizedSessionFingerprint(
                    session,
                    setsBySession[session.id].orEmpty().filter { it.done }.sortedBy { it.id },
                )
            }
        } ?: mutableSetOf()
        val newSessions = sessions.filter { seen.add(normalizedSessionFingerprint(it.session, it.sets)) }
        val seenCardioSets = mutableSetOf<List<Any?>>()
        val seenCardioSummaries = mutableSetOf<List<Any?>>()
        existingHistory?.cardioSessions?.forEach { session ->
            seenCardioSets += cardioSetsFingerprint(session, existingHistory.cardioSets[session.id].orEmpty(), preview.cardioColumns)
            seenCardioSummaries += cardioSummaryFingerprint(session)
        }
        val cardioSessions = preview.cardioSessions
            .map {
                ImportedCardioSession(
                    session = CardioSessionEntity(
                        dayId = it.dayId, mode = it.mode, hard = it.hard, label = it.label,
                        startedAt = it.startedAt, completedAt = it.completedAt, seconds = it.seconds,
                        stepsCompleted = it.stepsCompleted, activity = it.activity, consoleJson = it.consoleJson,
                    ),
                    sets = it.sets,
                )
            }
            .filter {
                // Within one file a summary only collides with another summary; stored history
                // contributes both forms because a stored set session may come back as a summary.
                if (it.sets.isEmpty()) {
                    seenCardioSummaries.add(cardioSummaryFingerprint(it.session))
                } else {
                    seenCardioSets.add(cardioSetsFingerprint(it.session, it.sets, preview.cardioColumns))
                }
            }
        return CommitPlan(newSessions, newCustomExercises, cardioSessions)
    }

    /**
     * Cardio normalized to what a summary row preserves: no id, no startedAt
     * (the reader derives it from completedAt − seconds), null dayId collapsed
     * to empty, and completion time at second precision. A summary row carries
     * no sets and, from older exports, no activity, so it matches on these alone.
     */
    private fun cardioSummaryFingerprint(session: CardioSessionEntity): List<Any?> = listOf(
        session.dayId.orEmpty(), session.mode, session.hard, session.label,
        session.completedAt / 1000, session.seconds, session.stepsCompleted,
    )

    /** Set rows preserve activity and ordered set facts; absent columns cannot distinguish rows. */
    private fun cardioSetsFingerprint(session: CardioSessionEntity, sets: List<CardioSetResult>, columns: CardioImportColumns): List<Any?> =
        cardioSummaryFingerprint(session) + listOf(
            session.activity, session.consoleJson.takeIf { columns.console },
            sets.map { set ->
                listOf(set.spec.role, set.spec.end, set.spec.aim, set.spec.hard, set.status,
                    set.elapsedSeconds, set.metres, set.distanceSource,
                    set.metresAtEnd.takeIf { columns.distanceAtGoal }, set.secondsAtEnd.takeIf { columns.timeAtGoal },
                    set.readingSource.takeIf { columns.readingSource })
            },
        )

    /**
     * Normalizes both native and imported history to exactly what CSV preserves:
     * title, whole-second completion time, and ordered performed exercise/value
     * tuples. Existing history supplies only done sets in id order, matching the
     * writer. Row ids and native-only set metadata are absent. Consequently, two
     * truly identical sessions completed within one second collide; that is an
     * acceptable limitation of the interchange format's second precision.
     */
    private fun normalizedSessionFingerprint(
        session: WorkoutSessionEntity,
        sets: List<SessionSetEntity>,
    ) = SessionFingerprint(
        dayTitle = session.dayTitle,
        completedAtSeconds = session.completedAt / 1_000,
        sets = sets.map { it.normalizedSetFingerprint() },
    )

    private fun SessionSetEntity.normalizedSetFingerprint() = SetFingerprint(
        exerciseName = exerciseName,
        weightLb = weightLb,
        reps = reps,
        seconds = seconds,
    )

    private data class SessionFingerprint(
        val dayTitle: String,
        val completedAtSeconds: Long,
        val sets: List<SetFingerprint>,
    )

    private data class SetFingerprint(
        val exerciseName: String,
        val weightLb: Double,
        val reps: Int,
        val seconds: Int,
    )

    private fun newCustomExercise(name: String, pattern: MovementPattern) = CustomExerciseEntity(
        id = ExerciseCatalog.CUSTOM_ID_PREFIX + UUID.randomUUID().toString().replace("-", ""),
        name = name,
        pattern = pattern.name,
        equipmentCsv = "",
        perHand = false,
        goalStartLb = 0.0,
    )
}
