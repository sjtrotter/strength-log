package cloud.trotter.log.strength.data

import cloud.trotter.log.strength.domain.cardio.MachineEstimate
import cloud.trotter.log.strength.domain.model.CardioActivity
import cloud.trotter.log.strength.domain.model.ReadingSource
import cloud.trotter.log.strength.domain.model.estimatedReading
import cloud.trotter.log.strength.domain.model.estimatedDistance
import cloud.trotter.log.strength.domain.cardio.ManualCardio
import cloud.trotter.log.strength.domain.model.CardioSetResult
import cloud.trotter.log.strength.domain.model.DistanceSource
import cloud.trotter.log.strength.domain.model.Measure
import cloud.trotter.log.strength.domain.progression.FinishedRule

/** Shared validation for a single-set History edit and its save. */
object CardioEdit {
    fun apply(previous: CardioSetResult, seconds: Int, metres: Int?, readingAtEnd: Int?, prescribed: Boolean = false, distanceEdited: Boolean = false): CardioSetResult? {
        if (seconds !in 1..ManualCardio.MAX_SECONDS ||
            (metres != null && metres !in 1..ManualCardio.MAX_METRES)) return null
        val edited = previous.copy(
            spec = if (!prescribed && (previous.spec.end as? Measure.Time)?.seconds == previous.elapsedSeconds) {
                previous.spec.copy(end = Measure.Time(seconds))
            } else previous.spec,
            elapsedSeconds = seconds,
            metres = metres,
            distanceSource = when {
                metres == null -> null
                distanceEdited && previous.estimatedDistance() -> DistanceSource.MANUAL
                metres == previous.metres -> previous.distanceSource
                else -> DistanceSource.MANUAL
            },
        )
        val end = edited.spec.end as? Measure.Time
        if (end != null && (prescribed || previous.estimatedReading())) {
            val cleared = edited.copy(metresAtEnd = null, secondsAtEnd = null, readingSource = null)
            if (seconds < end.seconds) return cleared
            if (seconds == end.seconds) return cleared.copy(metresAtEnd = metres, secondsAtEnd = end.seconds,
                readingSource = metres?.let { when (edited.distanceSource) {
                    DistanceSource.ESTIMATED -> ReadingSource.ESTIMATED
                    DistanceSource.GPS -> ReadingSource.GPS
                    else -> ReadingSource.TYPED
                } })
            if (readingAtEnd != null) return FinishedRule.typed(cleared, readingAtEnd)
            if (previous.estimatedReading()) {
                val estimate = MachineEstimate.atGoal(MachineEstimate.Input(
                    CardioActivity.TREADMILL_RUN, end.seconds, seconds, true,
                    null, null, null, null, null, metres, emptyList(),
                ))
                return cleared.copy(metresAtEnd = estimate?.value, secondsAtEnd = end.seconds,
                    readingSource = estimate?.let { ReadingSource.ESTIMATED })
            }
        }
        if (readingAtEnd != null) return FinishedRule.typed(edited, readingAtEnd)
        val result = FinishedRule.afterEdit(previous, edited)
        return if (result.distanceSource == DistanceSource.GPS && previous.readingSource == null) {
            result.copy(metresAtEnd = null)
        } else result
    }
}
