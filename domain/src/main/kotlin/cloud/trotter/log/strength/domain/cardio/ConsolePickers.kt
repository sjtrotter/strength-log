package cloud.trotter.log.strength.domain.cardio

import cloud.trotter.log.strength.domain.model.MachineNumber
import cloud.trotter.log.strength.domain.units.DistanceUnit
import kotlin.math.ceil
import kotlin.math.floor

/** Nonblank display values; the editor adds its separate blank position. */
object ConsolePickers {
    fun options(number: MachineNumber, unit: DistanceUnit): List<Double> {
        val factor = if (number == MachineNumber.SPEED) unit.fromMetres(1) else 1.0
        val step = when (number) {
            MachineNumber.SPEED -> 0.1
            MachineNumber.INCLINE -> 0.5
            MachineNumber.WATTS -> 5.0
            else -> 1.0
        }
        val first = ceil(number.bounds.start * factor / step).toInt()
        val last = floor(number.bounds.endInclusive * factor / step).toInt()
        return (first..last).map { index ->
            // Integer ticks avoid accumulating rounding error during crown input.
            when (step) { 0.1 -> index / 10.0; 0.5 -> index / 2.0; else -> index * step }
        }.filter { it / factor in number.bounds }
    }

    fun distanceOptions(unit: DistanceUnit): List<Double> {
        val step = if (unit == DistanceUnit.M) 10.0 else 0.01
        val last = floor(unit.fromMetres(200_000) / step).toInt()
        return (1..last).map { if (unit == DistanceUnit.M) it * 10.0 else it / 100.0 }
            .filter { value -> unit.toMetres(value) != null }
    }

    fun stepsOptions(): List<Int> = (10..100_000 step 10).toList()
}
