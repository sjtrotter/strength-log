package cloud.trotter.log.strength.domain.cardio

import cloud.trotter.log.strength.domain.model.CardioActivity
import cloud.trotter.log.strength.domain.model.CardioBlock
import cloud.trotter.log.strength.domain.model.CardioMode
import cloud.trotter.log.strength.domain.model.CardioRole
import cloud.trotter.log.strength.domain.model.CardioSetResult
import cloud.trotter.log.strength.domain.model.CardioSetSpec
import cloud.trotter.log.strength.domain.model.CardioSetStatus
import cloud.trotter.log.strength.domain.model.DistanceSource
import cloud.trotter.log.strength.domain.model.GpsSet
import cloud.trotter.log.strength.domain.model.Measure
import cloud.trotter.log.strength.domain.progression.FinishedRule
import java.util.Locale

data class Clocks(val wallMillis: Long, val elapsedMillis: Long, val bootCount: Int?)

data class BootAnchor(val wallMillis: Long, val elapsedMillis: Long?, val bootCount: Int?) {
    fun elapsedSince(now: Clocks): Long =
        (if (usesElapsedClock(now)) {
            now.elapsedMillis - requireNotNull(elapsedMillis)
        } else now.wallMillis - wallMillis).coerceAtLeast(0L)

    fun deadlineElapsedMillis(durationMillis: Long, now: Clocks, clampAfterReboot: Boolean = false): Long =
        if (usesElapsedClock(now)) {
            requireNotNull(elapsedMillis) + durationMillis
        } else if (clampAfterReboot) {
            now.elapsedMillis + (durationMillis - elapsedSince(now)).coerceAtLeast(0L)
        } else now.elapsedMillis + wallMillis + durationMillis - now.wallMillis

    fun rebase(now: Clocks): BootAnchor =
        BootAnchor(wallMillis, deadlineElapsedMillis(0L, now), now.bootCount)

    private fun usesElapsedClock(now: Clocks): Boolean =
        bootCount != null && bootCount == now.bootCount && elapsedMillis != null
}

data class CardioSummary(
    val mode: CardioMode,
    val hard: Boolean,
    val label: String,
    val seconds: Int,
    val stepsCompleted: Int,
)

fun cardioActivityLabel(activity: CardioActivity): String =
    activity.name.lowercase(Locale.ROOT).replace('_', ' ').replaceFirstChar { it.titlecase() }

data class CardioExecution(
    val block: CardioBlock,
    val results: List<CardioSetResult> = emptyList(),
    val startedAt: Long? = null,
    val anchor: BootAnchor? = null,
    val completedAt: Long? = null,
    val distanceEntries: List<Int> = emptyList(),
    /** The phone opts in while the watch retains deadline execution. */
    val allowOpenEnded: Boolean = false,
    val measured: Map<Int, GpsSet> = emptyMap(),
) {
    val position: Int get() = results.size
    val complete: Boolean get() = position == block.sets.size
    val running: Boolean get() = anchor != null

    fun elapsedMillis(now: Clocks): Long = anchor?.elapsedSince(now) ?: 0L

    fun elapsedSeconds(now: Clocks): Int =
        (elapsedMillis(now) / 1_000L).coerceAtMost(Int.MAX_VALUE.toLong()).toInt()

    fun measure(meter: SetMeter, now: Clocks): GpsSet? {
        if (!running || complete) return null
        return meter.measure(block.sets[position], requireNotNull(anchor).deadlineElapsedMillis(0L, now), now.elapsedMillis)
    }

    fun start(now: Clocks): CardioExecution = copy(
        startedAt = startedAt ?: now.wallMillis,
        anchor = BootAnchor(now.wallMillis, now.elapsedMillis, now.bootCount),
    )

    fun finishStep(
        status: CardioSetStatus,
        seconds: Int,
        now: Clocks,
        metres: Int? = null,
        requestDistance: Boolean = true,
        autoStart: Boolean = false,
        gps: GpsSet? = null,
    ): CardioExecution {
        val spec = block.sets[position]
        val result = FinishedRule.measured(
            CardioSetResult(spec, status, seconds, metres, metres?.let { DistanceSource.MANUAL }), gps)
        val needsEntry = when {
            result.distanceSource == DistanceSource.GPS -> FinishedRule.awaitsReading(result)
            gps != null && !gps.complete && metres == null && status != CardioSetStatus.SKIPPED -> true
            else -> requestDistance && (status == CardioSetStatus.SHORTENED ||
                (status == CardioSetStatus.FINISHED && spec.end is Measure.Time &&
                    (spec.aim is Measure.Distance || (allowOpenEnded && block.openEnded))))
        }
        val nextResults = results + result
        val next = copy(
            results = nextResults,
            anchor = null,
            distanceEntries = if (needsEntry) distanceEntries + position else distanceEntries,
            completedAt = if (nextResults.size == block.sets.size) now.wallMillis else null,
            measured = if (gps != null) measured + (position to gps) else measured,
        )
        return if (autoStart && !next.complete && startsOnItsOwn(spec, block.sets[next.position])
        ) next.copy(anchor = BootAnchor(now.wallMillis, now.elapsedMillis, now.bootCount)) else next
    }

    /** Expired automatic sets keep their exact deadlines. A time-ended work set after a recovery
     *  is automatic too (#536), but only while it could still be running: work that would already be over is never
     *  invented. GPS reconciliation allows its fix-settle wait before that cutoff.
     *  Distance never finishes by inference, and work that waits for Start never starts by inference. */
    fun reconcile(now: Clocks, meter: SetMeter? = null, waitForFix: Boolean = true): CardioExecution {
        val settleAllowance = if (meter != null && waitForFix) DistanceTrack.FRESH_MILLIS else 0L
        var run = this
        while (run.running && !run.complete) {
            if (run.allowOpenEnded && run.block.openEnded) break
            val seconds = (run.block.sets[run.position].end as? Measure.Time)?.seconds ?: break
            if (run.elapsedMillis(now) < seconds * 1_000L) break
            val active = requireNotNull(run.anchor)
            val boundary = Clocks(active.wallMillis + seconds * 1_000L,
                requireNotNull(active.elapsedMillis) + seconds * 1_000L, active.bootCount)
            if (meter != null && waitForFix && !meter.settled(boundary.elapsedMillis, now.elapsedMillis)) break
            run = run.finishStep(CardioSetStatus.FINISHED, seconds, boundary, autoStart = true,
                gps = meter?.measure(run.block.sets[run.position], requireNotNull(active.elapsedMillis), boundary.elapsedMillis))
            val next = run.block.sets.getOrNull(run.position)
            val nextEnd = next?.end
            if (run.running && next?.role == CardioRole.WORK && nextEnd is Measure.Time &&
                run.elapsedMillis(now) >= nextEnd.seconds * 1_000L + settleAllowance) {
                return run.copy(anchor = null)
            }
        }
        return run
    }

    fun reachTarget(now: Clocks, meter: SetMeter? = null): CardioExecution {
        val target = block.sets.getOrNull(position)?.end as? Measure.Distance ?: return this
        if (!running) return this
        val gps = meter?.let { measure(it, now) }?.takeIf { FinishedRule.gpsPassed(target, it) }
        return finishStep(CardioSetStatus.FINISHED, elapsedSeconds(now), now,
            metres = if (gps == null) target.metres else null, gps = gps, autoStart = true)
    }

    /** Retire execution from a release that timed machines, without reconciling or starting another set. */
    fun retireMachine(now: Clocks): CardioExecution {
        var next = this
        if (next.running && !next.complete) {
            val end = next.block.sets[next.position].end as? Measure.Time
            val elapsed = next.elapsedSeconds(now)
            val reached = end != null && elapsed >= end.seconds
            next = next.finishStep(if (reached) CardioSetStatus.FINISHED else CardioSetStatus.SHORTENED,
                if (reached) requireNotNull(end).seconds else elapsed, now, requestDistance = false)
        }
        while (!next.complete) next = next.finishStep(CardioSetStatus.SKIPPED, 0, now, requestDistance = false)
        return next.copy(anchor = null, distanceEntries = emptyList())
    }

    fun enterDistance(position: Int, metres: Int?): CardioExecution = copy(
        results = results.mapIndexed { index, result ->
            if (index == position) result.copy(metres = metres, distanceSource = metres?.let { DistanceSource.MANUAL })
            else result
        },
        distanceEntries = distanceEntries.filterNot { it == position },
    )

    fun summary(): CardioSummary = CardioSummary(
        mode = CardioBlocks.legacyModeOf(block.activity),
        hard = block.sets.any { it.role == CardioRole.WORK && it.hard },
        label = cardioActivityLabel(block.activity),
        seconds = results.sumOf { it.elapsedSeconds },
        stepsCompleted = results.count { it.status == CardioSetStatus.FINISHED },
    )
}

/** Recovery and cool-down start on their own, as does timed work after recovery. Distance work waits for
 *  the runner's start line, including sprint reps. */
fun startsOnItsOwn(finished: CardioSetSpec, next: CardioSetSpec): Boolean =
    next.role == CardioRole.RECOVERY || next.role == CardioRole.COOLDOWN ||
        (next.role == CardioRole.WORK && next.end is Measure.Time && finished.role == CardioRole.RECOVERY)
