package cloud.trotter.log.strength.domain.sync

import cloud.trotter.log.strength.domain.model.ConsoleReadout
import cloud.trotter.log.strength.domain.model.MachineNumber
import kotlinx.serialization.Serializable

@Serializable data class WatchPast(val level: Double? = null, val seconds: Int, val value: Int)
@Serializable data class WatchConsoleHints(
    val distanceUnit: String,
    val history: List<WatchPast> = emptyList(),
    val lastNumbers: List<String> = emptyList(),
    val lastLevel: Double? = null,
    val finishesDay: Boolean = false,
)
@Serializable data class WatchConsoleOutcome(val stamp: Long, val outcome: String)
@Serializable data class WatchNumber(val key: String, val value: Double)
@Serializable data class WatchConsoleReadout(
    val totalMetres: Int? = null, val steps: Int? = null, val stepsEstimated: Boolean = false,
    val numbers: List<WatchNumber> = emptyList(),
) {
    fun toDomain(): ConsoleReadout {
        require(numbers.map { it.key }.distinct().size == numbers.size)
        return ConsoleReadout(totalMetres = totalMetres, steps = steps, stepsEstimated = stepsEstimated,
            numbers = numbers.associate { MachineNumber.valueOf(it.key) to it.value })
    }
}
fun ConsoleReadout.toWatch(): WatchConsoleReadout = WatchConsoleReadout(totalMetres, steps, stepsEstimated,
    numbers.map { (key, value) -> WatchNumber(key.name, value) })

/** Frozen at Save, including timestamps; retries send the same bytes. */
@Serializable data class ConsoleDelta(
    val schemaVersion: Int = 1,
    val stamp: Long,
    val planId: Long?, val dayId: String,
    val block: WatchCardioBlock,
    val startedAt: Long, val completedAt: Long, val seconds: Int,
    val hard: Boolean, val label: String, val stepsCompleted: Int,
    val sets: List<WatchCardioSetResult>,
    val effort: String,
    val console: WatchConsoleReadout,
    val finishesDay: Boolean,
)
