package cloud.trotter.log.strength.transfer.csv

import cloud.trotter.log.strength.domain.model.MovementPattern
import cloud.trotter.log.strength.domain.model.CardioSetResult

/**
 * Pure preview/confirm model for a CSV history import (PLAN.md A2: "unmatched
 * names ... preview/confirm ... never silent guessing"). Built by
 * [HistoryCsvReader.preview] and consumed by [CsvHistoryImporter.commit] —
 * nothing is written to the device between the two; the caller renders this,
 * lets the user edit each [UnmatchedExerciseName.suggestedPattern], and only
 * then calls commit.
 *
 * [sessions] already groups strength rows into workouts (by Date + Workout
 * Name, PLAN.md A2). Each [PreviewSet.exerciseId] is filled in when its
 * [PreviewSet.exerciseName] matched the catalog or an existing custom
 * exercise (case/whitespace-insensitive exact match); it is `null` exactly
 * when that name also appears in [unmatchedNames], which lists each *distinct*
 * unmatched name once with an editable pattern suggestion.
 */
data class CsvImportPreview(
    val sessions: List<PreviewSession>,
    val unmatchedNames: List<UnmatchedExerciseName>,
    val cardioSessions: List<PreviewCardioSession> = emptyList(),
    val cardioColumns: CardioImportColumns = CardioImportColumns(),
) {
    val isFullyMatched: Boolean get() = unmatchedNames.isEmpty()
}

/** Header presence, so duplicate detection compares only the facts this file carries. */
data class CardioImportColumns(
    val distanceAtGoal: Boolean = true,
    val timeAtGoal: Boolean = true,
    val readingSource: Boolean = true,
    val console: Boolean = true,
)

/** One workout grouped from CSV rows sharing the same (Date, Workout Name). */
data class PreviewSession(
    val dayTitle: String,
    val completedAt: Long,
    val sets: List<PreviewSet>,
)

data class PreviewCardioSession(
    val dayId: String?,
    val mode: String,
    val hard: Boolean,
    val label: String,
    val startedAt: Long,
    val completedAt: Long,
    val seconds: Int,
    val stepsCompleted: Int,
    val activity: String? = null,
    val sets: List<CardioSetResult> = emptyList(),
    val consoleJson: String? = null,
)

/** One CSV row, resolved as far as it can be without user input. [seconds] is a
 *  TIMED hold/carry read from the Strong `Seconds` column; 0 for weight/reps sets. */
data class PreviewSet(
    val exerciseName: String,
    val exerciseId: String?,
    val setIndex: Int,
    val weightLb: Double,
    val reps: Int,
    val seconds: Int = 0,
    val rir: Int? = null,
)

/** A CSV exercise name with no catalog/custom match, and a best-effort
 *  pattern guess ([PatternGuesser]) the user can accept or change before a
 *  custom exercise is created for it. */
data class UnmatchedExerciseName(
    val name: String,
    val suggestedPattern: MovementPattern,
)
