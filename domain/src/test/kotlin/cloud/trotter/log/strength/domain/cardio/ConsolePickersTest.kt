package cloud.trotter.log.strength.domain.cardio

import cloud.trotter.log.strength.domain.model.MachineNumber
import cloud.trotter.log.strength.domain.units.DistanceUnit
import kotlin.test.*

class ConsolePickersTest {
    @Test fun `every option is within canonical bounds after unit conversion`() {
        for (unit in DistanceUnit.entries) for (number in MachineNumber.entries) {
            val options = ConsolePickers.options(number, unit)
            assertTrue(options.isNotEmpty(), "$number $unit")
            assertEquals(options.distinct().sorted(), options)
            val factor = if (number == MachineNumber.SPEED) unit.fromMetres(1) else 1.0
            assertTrue(options.all { it / factor in number.bounds }, "$number $unit")
        }
    }
    @Test fun `speed maxima and minimum step rate follow the model`() {
        assertEquals(24.8, ConsolePickers.options(MachineNumber.SPEED, DistanceUnit.MI).last())
        assertEquals(40.0, ConsolePickers.options(MachineNumber.SPEED, DistanceUnit.KM).last())
        assertEquals(0.1, ConsolePickers.options(MachineNumber.SPEED, DistanceUnit.MI).first())
        assertEquals(1.0, ConsolePickers.options(MachineNumber.STEP_RATE, DistanceUnit.MI).first())
        assertEquals(-10.0, ConsolePickers.options(MachineNumber.INCLINE, DistanceUnit.MI).first())
        assertEquals(5.0, ConsolePickers.options(MachineNumber.WATTS, DistanceUnit.KM)[1])
    }
    @Test fun `distance and step ticks remain bounded in canonical units`() {
        for (unit in DistanceUnit.entries) {
            val options = ConsolePickers.distanceOptions(unit)
            assertTrue(options.all { unit.toMetres(it)?.let { metres -> metres in 1..200_000 } == true })
            assertEquals(if (unit == DistanceUnit.M) 10.0 else 0.01, options.first())
        }
        assertEquals(10, ConsolePickers.stepsOptions().first())
        assertEquals(100_000, ConsolePickers.stepsOptions().last())
    }
}
