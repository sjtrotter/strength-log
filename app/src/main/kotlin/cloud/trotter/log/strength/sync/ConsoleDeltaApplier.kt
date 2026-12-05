package cloud.trotter.log.strength.sync

import cloud.trotter.log.strength.data.TrackerRepository
import cloud.trotter.log.strength.data.db.entity.CardioSessionEntity
import cloud.trotter.log.strength.data.serialization.ConsoleReadoutJson
import cloud.trotter.log.strength.domain.cardio.ManualCardio
import cloud.trotter.log.strength.domain.diag.DiagLog
import cloud.trotter.log.strength.domain.model.*
import cloud.trotter.log.strength.domain.progression.CardioEffort
import cloud.trotter.log.strength.domain.progression.FinishedRule
import cloud.trotter.log.strength.domain.sync.ConsoleDelta
import cloud.trotter.log.strength.transfer.health.SessionPublisher
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.sync.withLock

/** Validates frozen readings without re-estimating them; permanent refusals are acknowledged. */
class ConsoleDeltaApplier(
    private val repo: TrackerRepository,
    private val ackLog: ConsoleAckLog,
    private val publisher: SessionPublisher,
    private val diag: DiagLog = DiagLog.None,
) {
    enum class Outcome { ACCEPTED, DUPLICATE, REJECTED }
    private enum class Reason { INSERTED, RECOVERED, RUN, VISIT, RECORDED, SESSION, BLOCK, SETS, READOUT }
    private class Invalid(val reason: Reason) : IllegalArgumentException(reason.name)
    private data class Entry(val session: CardioSessionEntity, val sets: List<CardioSetResult>)

    suspend fun apply(delta: ConsoleDelta): Outcome = CardioDeltaLock.mutex.withLock {
        ackLog.outcome(delta.stamp)?.let { recorded ->
            ackLog.record(delta.stamp, recorded)
            return@withLock report(Outcome.valueOf(recorded), Reason.RECORDED)
        }
        val entry = try {
            validate(delta)
        } catch (e: IllegalArgumentException) {
            diag.error("wear.console_validate", e)
            val reason = (e as? Invalid)?.reason ?: Reason.BLOCK
            ackLog.record(delta.stamp, Outcome.REJECTED.name)
            return@withLock report(Outcome.REJECTED, reason)
        } catch (e: IllegalStateException) {
            diag.error("wear.console_validate", e)
            ackLog.record(delta.stamp, Outcome.REJECTED.name)
            return@withLock report(Outcome.REJECTED, Reason.BLOCK)
        }
        val existing = repo.history.cardioSessionsFlow.first().firstOrNull {
            it.dayId == delta.dayId && it.startedAt == delta.startedAt
        }
        // The claim survives a death after Room commits but before the outcome is written.
        // A phone entry, or a different stamp, cannot acquire an already-present run.
        val owned = ackLog.claim(delta, allowNew = existing == null)
        val result = repo.logCardioSessionWithResult(entry.session, entry.sets, finishDay = delta.finishesDay)
        val recovered = result.existingRun && owned && repo.history.cardioSession(result.id)?.let { stored ->
            stored.copy(id = 0, planName = null, increaseApplied = false, progressionUndoJson = null) == entry.session &&
                repo.history.cardioSetsFor(result.id) == entry.sets.map {
                    if (it.readingSource != null) it else FinishedRule.atEnd(it)
                }
        } == true
        val (outcome, reason) = when {
            result.alreadyLogged -> Outcome.DUPLICATE to Reason.VISIT
            recovered -> Outcome.ACCEPTED to Reason.RECOVERED
            result.existingRun -> Outcome.DUPLICATE to Reason.RUN
            else -> Outcome.ACCEPTED to Reason.INSERTED
        }
        ackLog.record(delta.stamp, outcome.name)
        report(outcome, reason)
        if (outcome == Outcome.ACCEPTED) {
            try {
                publisher.publishCardio(result.id)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                diag.error("wear.console_publish", e)
            }
        }
        outcome
    }

    private fun report(outcome: Outcome, reason: Reason): Outcome {
        diag.log("console_log", "source" to "watch", "outcome" to outcome.name, "reason" to reason.name)
        return outcome
    }

    private fun validate(delta: ConsoleDelta): Entry {
        fun check(valid: Boolean, reason: Reason) { if (!valid) throw Invalid(reason) }
        check(delta.schemaVersion == 1 && delta.dayId.isNotBlank() && delta.label.isNotBlank() &&
            delta.label.length <= TrackerRepository.CARDIO_LABEL_MAX_LENGTH && delta.stamp > 0 &&
            delta.startedAt >= 0 && delta.completedAt > delta.startedAt && delta.seconds >= 1 &&
            delta.stepsCompleted >= 0 && CardioEffort.entries.any { it.name == delta.effort }, Reason.SESSION)
        val block = delta.block.toDomain()
        check(block.activity.isMachine, Reason.BLOCK)
        check(delta.sets.size == block.sets.size && delta.sets.map { it.spec } == delta.block.sets, Reason.SETS)
        val sets = delta.sets.map { it.toDomain() }
        check(sets.all { set ->
            val metres = set.metres
            val metresAtEnd = set.metresAtEnd
            val secondsAtEnd = set.secondsAtEnd
            set.elapsedSeconds >= 0 &&
                (metres == null || metres in 1..200_000 &&
                    set.distanceSource in listOf(DistanceSource.MANUAL, DistanceSource.ESTIMATED)) &&
                (metresAtEnd == null || metres == null || metresAtEnd <= metres) &&
                (secondsAtEnd == null || secondsAtEnd <= set.elapsedSeconds) &&
                (set.readingSource == null || set.readingSource in listOf(ReadingSource.TYPED, ReadingSource.ESTIMATED)) &&
                (set.status != CardioSetStatus.SKIPPED || set.elapsedSeconds == 0 && set.metres == null &&
                    set.metresAtEnd == null && set.secondsAtEnd == null && set.readingSource == null) &&
                set.allows(block.activity)
        }, Reason.SETS)
        check(delta.seconds.toLong() >= sets.filter { it.status == CardioSetStatus.FINISHED }.sumOf { it.elapsedSeconds.toLong() }, Reason.SESSION)
        val console = delta.console.toDomain().copy(planned = true)
        check(console.allows(block.activity), Reason.READOUT)
        try {
            console.validate(sets)
        } catch (e: IllegalArgumentException) {
            diag.error("wear.console_readout", e)
            throw Invalid(Reason.READOUT)
        }
        val summary = ManualCardio.summary(block.activity, delta.seconds)
        return Entry(CardioSessionEntity(dayId = delta.dayId, mode = summary.mode.name,
            hard = delta.hard, label = delta.label, startedAt = delta.startedAt, completedAt = delta.completedAt,
            seconds = delta.seconds, stepsCompleted = delta.stepsCompleted, planId = delta.planId,
            activity = block.activity.name, effort = delta.effort, consoleJson = ConsoleReadoutJson.encode(console)), sets)
    }
}
