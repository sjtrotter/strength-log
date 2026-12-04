package cloud.trotter.log.strength.data

import cloud.trotter.log.strength.domain.model.CardioRole
import cloud.trotter.log.strength.domain.model.CardioSetResult
import cloud.trotter.log.strength.domain.model.CardioSetSpec
import cloud.trotter.log.strength.domain.model.CardioSetStatus
import cloud.trotter.log.strength.domain.model.ConsoleReadout
import cloud.trotter.log.strength.domain.model.CustomNumber
import cloud.trotter.log.strength.domain.model.DistanceSource
import cloud.trotter.log.strength.domain.model.MachineNumber
import cloud.trotter.log.strength.domain.model.Measure

import cloud.trotter.log.strength.data.serialization.ConsoleReadoutJson
import org.junit.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith

class ConsoleReadoutTest {
    @Test fun `known number bounds are inclusive and finite`() {
        val bounds = listOf(0.0 to 100.0, -10.0 to 40.0, 1.0 to 40000.0, 0.0 to 3000.0,
            0.0 to 300.0, 20.0 to 250.0, 60.0 to 600.0, 1.0 to 300.0, 0.0 to 10000.0)
        MachineNumber.entries.zip(bounds).forEach { (number, range) ->
            for (value in listOf(range.first, range.second)) ConsoleReadout(numbers = mapOf(number to value))
            for (value in listOf(range.first - 0.01, range.second + 0.01, Double.NaN, Double.POSITIVE_INFINITY)) {
                assertFailsWith<IllegalArgumentException> { ConsoleReadout(numbers = mapOf(number to value)) }
            }
        }
        for (value in listOf(0, 100001)) assertFailsWith<IllegalArgumentException> { ConsoleReadout(steps = value) }
        for (value in listOf(0, 200001)) assertFailsWith<IllegalArgumentException> { ConsoleReadout(totalMetres = value) }
        ConsoleReadout(steps = 1, totalMetres = 1)
        ConsoleReadout(steps = 100000, totalMetres = 200000)
        assertFailsWith<IllegalArgumentException> { ConsoleReadout(stepsEstimated = true) }
    }

    @Test fun `custom number bounds and trimmed names`() {
        CustomNumber("x".repeat(24), -1000000.0)
        CustomNumber("x", 1000000.0)
        for (name in listOf("", " x", "x ", "x".repeat(25))) {
            assertFailsWith<IllegalArgumentException> { CustomNumber(name, 1.0) }
        }
        for (value in listOf(Double.NaN, Double.NEGATIVE_INFINITY, 1000001.0, -1000001.0)) {
            assertFailsWith<IllegalArgumentException> { CustomNumber("x", value) }
        }
    }

    @Test fun `codec round trip preserves console facts and escaping`() {
        val console = ConsoleReadout(true, 3500, 1200, true,
            MachineNumber.entries.associateWith { it.bounds.start }, listOf(CustomNumber("a;=\"b,c", 42.5)))
        val json = ConsoleReadoutJson.encode(console)
        assertEquals(console, ConsoleReadoutJson.decode(json))
        assertEquals(json, ConsoleReadoutJson.encode(ConsoleReadoutJson.decode(json)))
        assertEquals("{\"v\":1}", ConsoleReadoutJson.encode(ConsoleReadout()))
    }

    @Test fun `unknown keys and unknown number names are ignored`() {
        assertEquals(ConsoleReadout(numbers = mapOf(MachineNumber.LEVEL to 8.0)), ConsoleReadoutJson.decode(
            """{"v":1,"future":{"anything":true},"numbers":{"LEVEL":8,"FUTURE":{"text":"ignored"}}}"""))
        assertFailsWith<IllegalArgumentException> { ConsoleReadoutJson.decode("""{"v":1,"numbers":{"LEVEL":101}}""") }
        assertFailsWith<IllegalArgumentException> { ConsoleReadoutJson.decode("""{"v":2}""") }
    }

    @Test fun `totalMetres refused when every performed set has a distance`() {
        val set = CardioSetResult(CardioSetSpec(CardioRole.WORK, Measure.Time(60)),
            CardioSetStatus.FINISHED, 60, 100, DistanceSource.MANUAL)
        val console = ConsoleReadout(totalMetres = 500)
        assertFailsWith<IllegalArgumentException> { console.validate(listOf(set)) }
        assertFailsWith<IllegalArgumentException> { console.validate(listOf(set, set.copy(status = CardioSetStatus.SKIPPED))) }
        console.validate(listOf(set, set.copy(metres = null, distanceSource = null)))
        ConsoleReadout(planned = true).validate(listOf(set))
    }
}
