package cloud.trotter.log.strength.data

import cloud.trotter.log.strength.data.serialization.PlanSettings
import cloud.trotter.log.strength.data.serialization.PlanSettingsJson
import cloud.trotter.log.strength.domain.model.Equipment
import cloud.trotter.log.strength.domain.planner.EquipmentPreset
import cloud.trotter.log.strength.domain.progression.LiftGoal
import cloud.trotter.log.strength.domain.progression.LoadSteps
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import org.junit.Test

class PlanSettingsJsonTest {
    @Test fun `defaults and unknown keys use the default settings`() {
        assertEquals(PlanSettings(), PlanSettingsJson.decode("{}"))
        assertEquals(PlanSettings(), PlanSettingsJson.decode("""{"futureSetting":["BARBELL"]}"""))
        assertNull(PlanSettingsJson.decode(null))
        assertNull(PlanSettingsJson.decode("junk"))
    }

    @Test fun `absent equipment stays null alongside known and unknown keys`() {
        assertEquals(PlanSettings(defaultsFor = LiftGoal.MUSCLE), PlanSettingsJson.decode(
            """{"defaultsFor":"MUSCLE","futureSetting":["BARBELL"]}""",
        ))
    }

    @Test fun `known equipment decodes alongside unknown keys`() {
        assertEquals(PlanSettings(equipment = setOf(Equipment.BARBELL)), PlanSettingsJson.decode(
            """{"equipment":["BARBELL"],"futureSetting":true}""",
        ))
    }

    @Test fun `released settings without runCap default on and false round trips`() {
        assertEquals(true, PlanSettingsJson.decode("""{"defaultsFor":"STRENGTH"}""")!!.runCap)
        val settings = PlanSettings(runCap = false)
        assertEquals(settings, PlanSettingsJson.decode(PlanSettingsJson.encode(settings)))
    }

    @Test fun `names and step bounds reject invalid values and accept edges`() {
        val invalid = listOf("""{"defaultsFor":"POWER"}""", """{"defaultsFor":""}""") +
            listOf("0", "-0.1", "100.1", "1e999").flatMap { value ->
                listOf("barLb", "dumbbellLb", "stackLb").map { field ->
                    """{"loadSteps":{"barLb":1.0,"dumbbellLb":1.0,"stackLb":1.0}}"""
                        .replace("\"$field\":1.0", "\"$field\":$value")
                }
            }
        for (json in invalid) {
            assertNull(PlanSettingsJson.decode(json))
            assertFailsWith<IllegalArgumentException> { PlanSettingsJson.validate(json) }
        }
        for (step in listOf(Double.MIN_VALUE, 100.0)) {
            val settings = PlanSettings(loadSteps = LoadSteps(step, step, step))
            assertEquals(settings, PlanSettingsJson.decode(PlanSettingsJson.encode(settings)))
        }
        assertFailsWith<IllegalArgumentException> {
            PlanSettingsJson.encode(PlanSettings(loadSteps = LoadSteps(Double.NaN, 1.0, 1.0)))
        }
    }

    @Test fun `equipment and goals round trip`() {
        val settings = PlanSettings(LiftGoal.MUSCLE, LoadSteps(2.5, 5.0, 10.0),
            equipment = EquipmentPreset.DUMBBELLS.equipment, goalsLb = mapOf("bb_bench" to 225.0))
        assertEquals(settings, PlanSettingsJson.decode(PlanSettingsJson.encode(settings)))
        val withoutFacts = PlanSettings(LiftGoal.MUSCLE, LoadSteps(2.5, 5.0, 10.0))
        assertEquals(withoutFacts, PlanSettingsJson.decode(PlanSettingsJson.encode(withoutFacts)))
        val old = assertNotNull(PlanSettingsJson.decode("""{"defaultsFor":"STRENGTH"}"""))
        assertNull(old.equipment)
        assertTrue(old.goalsLb.isEmpty())
    }

    @Test fun `reads drop what validation rejects`() {
        val json = """{"equipment":["DUMBBELL","HOVERBOARD"],"goalsLb":{"bb_bench":0}}"""
        val settings = assertNotNull(PlanSettingsJson.decode(json))
        assertEquals(setOf(Equipment.DUMBBELL), settings.equipment)
        assertTrue(settings.goalsLb.isEmpty())
        assertFailsWith<IllegalArgumentException> { PlanSettingsJson.validate(json) }
        for (goals in listOf("\"\":200", "\"bb_bench\":-1", "\"bb_bench\":2000.1")) {
            val payload = "{\"goalsLb\":{$goals}}"
            assertTrue(assertNotNull(PlanSettingsJson.decode(payload)).goalsLb.isEmpty())
            assertFailsWith<IllegalArgumentException> { PlanSettingsJson.validate(payload) }
        }
    }

    @Test fun `hasPlanFacts`() {
        assertTrue(PlanSettingsJson.hasPlanFacts("""{"equipment":[]}"""))
        assertTrue(PlanSettingsJson.hasPlanFacts("""{"goalsLb":{"bb_bench":225}}"""))
        assertFalse(PlanSettingsJson.hasPlanFacts("""{"defaultsFor":"STRENGTH"}"""))
        assertFalse(PlanSettingsJson.hasPlanFacts("not json"))
    }

    @Test fun `legacy mains round trip`() {
        val settings = PlanSettings(equipment = setOf(Equipment.DUMBBELL),
            legacyMains = setOf("goblet_squat", "db_bench"))
        val json = PlanSettingsJson.encode(settings)
        assertEquals(settings, PlanSettingsJson.decode(json))
        assertTrue(json.contains("\"legacyMains\":[\"db_bench\",\"goblet_squat\"]"))
        assertTrue(assertNotNull(PlanSettingsJson.decode("{}")).legacyMains.isEmpty())
        assertFalse(PlanSettingsJson.encode(PlanSettings()).contains("legacyMains"))
    }

    @Test fun `blank legacy mains are dropped on read and rejected strictly`() {
        val json = """{"legacyMains":["", "x"]}"""
        assertEquals(setOf("x"), assertNotNull(PlanSettingsJson.decode(json)).legacyMains)
        assertFailsWith<IllegalArgumentException> { PlanSettingsJson.validate(json) }
    }

    @Test fun `hasLegacyMains`() {
        assertTrue(PlanSettingsJson.hasLegacyMains("""{"legacyMains":["x"]}"""))
        assertFalse(PlanSettingsJson.hasLegacyMains("""{"legacyMains":[]}"""))
        assertFalse(PlanSettingsJson.hasLegacyMains("""{"defaultsFor":"STRENGTH"}"""))
        assertFalse(PlanSettingsJson.hasLegacyMains("not json"))
    }
}
