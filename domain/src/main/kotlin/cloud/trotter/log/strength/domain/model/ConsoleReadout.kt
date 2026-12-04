package cloud.trotter.log.strength.domain.model

/** Canonical units: SPEED meters/hour, SPLIT seconds/500 m, INCLINE percent, STEP_RATE steps/minute.
 *  Stored by name; append new constants. */
enum class MachineNumber(val bounds: ClosedFloatingPointRange<Double>) {
    LEVEL(0.0..100.0), INCLINE(-10.0..40.0), SPEED(1.0..40_000.0), WATTS(0.0..3_000.0),
    CADENCE(0.0..300.0), HEART_RATE(20.0..250.0), SPLIT(60.0..600.0), STEP_RATE(1.0..300.0), FLOORS(0.0..10_000.0);

    companion object {
        fun starters(activity: CardioActivity): List<MachineNumber> = known(activity).take(when {
            activity == CardioActivity.ELLIPTICAL || activity == CardioActivity.STAIR_CLIMBER -> 1
            activity.isMachine -> 2
            else -> 0
        })

        /** Starter fields first, followed by the remaining applicable numbers. */
        fun known(activity: CardioActivity): List<MachineNumber> = when (activity) {
            CardioActivity.TREADMILL_RUN, CardioActivity.TREADMILL_WALK -> listOf(SPEED, INCLINE, HEART_RATE)
            CardioActivity.STATIONARY_BIKE -> listOf(LEVEL, CADENCE, SPEED, WATTS, HEART_RATE)
            CardioActivity.ELLIPTICAL -> listOf(LEVEL, INCLINE, CADENCE, WATTS, HEART_RATE)
            CardioActivity.ROWER -> listOf(SPLIT, CADENCE, LEVEL, WATTS, HEART_RATE)
            CardioActivity.STAIR_CLIMBER -> listOf(LEVEL, STEP_RATE, FLOORS, HEART_RATE)
            else -> emptyList()
        }
    }
}

data class CustomNumber(val name: String, val value: Double) {
    init {
        require(name == name.trim() && name.length in 1..24)
        require(value.isFinite() && kotlin.math.abs(value) <= 1_000_000)
    }
}

/** Present even when empty on console sessions. [planned] protects the day's prescription during edits.
 *  A console total fills incomplete set distances; it is never added to them. */
data class ConsoleReadout(
    val planned: Boolean = false,
    val totalMetres: Int? = null,
    val steps: Int? = null,
    val stepsEstimated: Boolean = false,
    val numbers: Map<MachineNumber, Double> = emptyMap(),
    val custom: List<CustomNumber> = emptyList(),
) {
    init {
        require(totalMetres == null || totalMetres in 1..200_000)
        require(steps == null || steps in 1..100_000)
        require(!stepsEstimated || steps != null)
        require(numbers.all { (key, value) -> value.isFinite() && value in key.bounds })
    }

    fun allows(activity: CardioActivity): Boolean = activity != CardioActivity.STAIR_CLIMBER || totalMetres == null

    fun validate(sets: List<CardioSetResult>) {
        val performed = sets.filter { it.status != CardioSetStatus.SKIPPED }
        require(totalMetres == null || performed.any { it.metres == null }) {
            "console total requires a performed set without distance"
        }
    }
}

val CardioActivity.isMachine: Boolean get() = when (this) {
    CardioActivity.TREADMILL_RUN, CardioActivity.TREADMILL_WALK, CardioActivity.STATIONARY_BIKE,
    CardioActivity.ELLIPTICAL, CardioActivity.ROWER, CardioActivity.STAIR_CLIMBER -> true
    else -> false
}

fun CardioSetResult.estimatedDistance(): Boolean = distanceSource == DistanceSource.ESTIMATED
fun CardioSetResult.estimatedReading(): Boolean = readingSource == ReadingSource.ESTIMATED

/** Complete performed-set distances win; otherwise only the console total is used. */
fun sessionMetres(sets: List<CardioSetResult>, console: ConsoleReadout?): Int? {
    val performed = sets.filter { it.status != CardioSetStatus.SKIPPED }
    return if (performed.isNotEmpty() && performed.all { it.metres != null }) {
        performed.sumOf { requireNotNull(it.metres).toLong() }.takeIf { it <= Int.MAX_VALUE }?.toInt()
    } else console?.totalMetres
}

fun sessionDistanceEstimated(sets: List<CardioSetResult>, console: ConsoleReadout?): Boolean {
    val performed = sets.filter { it.status != CardioSetStatus.SKIPPED }
    return sessionMetres(sets, console) != null && performed.isNotEmpty() &&
        performed.all { it.metres != null } && performed.any { it.estimatedDistance() }
}
