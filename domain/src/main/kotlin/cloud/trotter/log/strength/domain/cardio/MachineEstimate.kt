package cloud.trotter.log.strength.domain.cardio

import cloud.trotter.log.strength.domain.model.CardioActivity
import kotlin.math.roundToInt

/** Estimates are suggestions, never measurements or inputs to records and trends. */
object MachineEstimate {
    enum class Source { READING, RATE, HISTORY }
    data class Estimate(val value: Int, val source: Source)
    /** The caller supplies only same-activity steady sessions with typed totals, newest last. */
    data class Past(val level: Double?, val seconds: Int, val value: Int)
    data class Input(
        val activity: CardioActivity,
        val plannedSeconds: Int,
        val seconds: Int?,
        val steady: Boolean,
        val speedMetresPerHour: Double?,
        val splitSecondsPer500: Int?,
        val stepRatePerMinute: Double?,
        val level: Double?,
        val atGoal: Int?,
        val total: Int?,
        val history: List<Past>,
    )

    fun atGoal(input: Input): Estimate? = estimate(input, atGoal = true)
    fun total(input: Input): Estimate? = estimate(input, atGoal = false)

    /** Scale a steady session's total back to its planned time, keeping the total as an upper bound. */
    fun scaleTotal(plannedSeconds: Int, seconds: Int, total: Int?): Estimate? {
        if (plannedSeconds <= 0 || seconds <= 0 || total == null) return null
        return scaled(total.toDouble() / seconds, plannedSeconds, Source.READING, maximum = total)
    }

    private fun estimate(input: Input, atGoal: Boolean): Estimate? {
        if (input.plannedSeconds <= 0) return null
        val seconds = if (atGoal) input.plannedSeconds else input.seconds ?: return null
        if (seconds <= 0) return null
        val rate = when (input.activity) {
            CardioActivity.TREADMILL_RUN, CardioActivity.TREADMILL_WALK, CardioActivity.STATIONARY_BIKE ->
                input.speedMetresPerHour?.div(3600)
            CardioActivity.ROWER -> input.splitSecondsPer500?.let { 500.0 / it }
            CardioActivity.STAIR_CLIMBER -> input.stepRatePerMinute?.div(60)
            else -> null
        }
        // An interval's single reading cannot describe its changing rates.
        if (!input.steady && rate == null) return null
        val readingRate = if (input.steady) {
            if (atGoal) input.total?.let { total -> input.seconds?.takeIf { it > 0 }?.let { total.toDouble() / it } }
            else input.atGoal?.toDouble()?.div(input.plannedSeconds)
        } else null
        val (selectedRate, source) = when {
            readingRate != null -> readingRate to Source.READING
            rate != null -> rate to Source.RATE
            input.steady -> (historyRate(input)?.rate ?: return null) to Source.HISTORY
            else -> return null
        }
        return scaled(selectedRate, seconds, source,
            minimum = input.atGoal.takeUnless { atGoal }, maximum = input.total.takeIf { atGoal },
            limit = if (input.activity == CardioActivity.STAIR_CLIMBER) 100_000 else 200_000)
    }

    private fun scaled(rate: Double, seconds: Int, source: Source, minimum: Int? = null, maximum: Int? = null, limit: Int = 200_000): Estimate? {
        if (!rate.isFinite() || rate <= 0) return null
        val raw = rate * seconds
        if (!raw.isFinite() || raw > limit + 5) return null
        val rounded = (raw / 10).roundToInt() * 10
        if (rounded !in 1..limit) return null
        val clamped = maximum?.let { minOf(rounded, it) } ?: minimum?.let { maxOf(rounded, it) } ?: rounded
        return clamped.takeIf { it in 1..limit }?.let { Estimate(it, source) }
    }

    /** Count for the source line, from the same sample selection as the estimate. */
    fun historyCount(input: Input): Int = historyRate(input)?.count ?: 0

    private data class HistoryRate(val rate: Double, val count: Int)

    private fun historyRate(input: Input): HistoryRate? {
        val past = input.history.filter { it.seconds > 0 && it.seconds * 3L >= input.plannedSeconds && it.value > 0 }
        fun mean(rows: List<Past>): HistoryRate? = rows.takeLast(3).takeIf { it.isNotEmpty() }
            ?.let { selected -> HistoryRate(selected.map { it.value.toDouble() / it.seconds }.average(), selected.size) }
        val level = input.level ?: return mean(past.filter { it.level == null }.ifEmpty { past })
        if (!level.isFinite()) return null
        mean(past.filter { it.level == level })?.let { return it }
        val below = past.mapNotNull { it.level }.filter { it < level }.maxOrNull()
        val above = past.mapNotNull { it.level }.filter { it > level }.minOrNull()
        if (below != null && above != null) {
            val low = mean(past.filter { it.level == below }) ?: return null
            val high = mean(past.filter { it.level == above }) ?: return null
            return HistoryRate(low.rate + (high.rate - low.rate) * (level - below) / (above - below), low.count + high.count)
        }
        val nearest = below ?: above ?: return null
        return if (kotlin.math.abs(nearest - level) <= 1.0) mean(past.filter { it.level == nearest }) else null
    }
}
