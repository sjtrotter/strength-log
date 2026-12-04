package cloud.trotter.log.strength.transfer.backup

import cloud.trotter.log.strength.data.serialization.CardioBlockJson
import cloud.trotter.log.strength.data.serialization.ConsoleReadoutJson
import cloud.trotter.log.strength.domain.model.CardioActivity
import cloud.trotter.log.strength.domain.model.CardioBlock
import cloud.trotter.log.strength.domain.model.CardioRole
import cloud.trotter.log.strength.domain.model.CardioSetSpec
import cloud.trotter.log.strength.domain.model.ConsoleReadout
import cloud.trotter.log.strength.domain.model.Measure
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

class BackupV37Test {
    private val codec = BackupCodec()
    private fun stairs() = BackupDocument(
        settings = SettingsBackup(200, 40, "INTERMEDIATE", weightUnit = "LB", wizardComplete = true),
        cardioSessions = listOf(CardioSessionBackup(12, "A", "LOW_IMPACT", false, "Stairs", 1000, 1621000, 1620, 1,
            activity = "STAIR_CLIMBER", console = ConsoleReadoutJson.encode(
                ConsoleReadout(planned = true, steps = 1200, stepsEstimated = true)), sets = listOf(CardioSetResultBackup(13,
                CardioBlockJson.encodeSet(CardioSetSpec(CardioRole.WORK, Measure.Time(1500))), "FINISHED", 1620,
                secondsAtEnd = 1500)))))

    @Test fun `stairs steps round trip byte identically in v37`() {
        val source = stairs()
        val encoded = codec.encode(source)
        assertEquals(37, codec.decode(encoded).schemaVersion)
        assertEquals(source, codec.decode(encoded))
        assertEquals(encoded, codec.encode(codec.decode(encoded)))
        assertEquals(source.cardioSessions, codec.decode(encoded).toSnapshot().toDocument().cardioSessions)
    }

    @Test fun `backup rejects stair distance ends aims and readings`() {
        val source = stairs()
        assertEquals(source, codec.decode(codec.encode(source)))
        val session = source.cardioSessions.single()
        val set = session.sets.single()
        val invalid = listOf(
            set.copy(metres = 1200, distanceSource = "MANUAL"),
            set.copy(metresAtEnd = 1000, readingSource = "TYPED"),
            set.copy(specJson = CardioBlockJson.encodeSet(CardioSetSpec(CardioRole.WORK, Measure.Distance(1200)))),
            set.copy(specJson = CardioBlockJson.encodeSet(CardioSetSpec(CardioRole.WORK, Measure.Time(1500), Measure.Distance(1200)))))
        for (row in invalid) assertFailsWith<BackupError.InvalidPayload> {
            codec.decode(codec.encode(source.copy(cardioSessions = listOf(session.copy(sets = listOf(row))))))
        }
        assertFailsWith<BackupError.InvalidPayload> {
            codec.decode(codec.encode(source.copy(cardioSessions = listOf(session.copy(
                console = ConsoleReadoutJson.encode(ConsoleReadout(totalMetres = 1200)))))))
        }
    }

    @Test fun `older documents reject stair sessions blocks and goals at the v37 gate`() {
        val block = CardioBlockJson.encode(CardioBlock(CardioActivity.STAIR_CLIMBER,
            listOf(CardioSetSpec(CardioRole.WORK, Measure.Time(1200)))))
        val base = stairs().copy(cardioSessions = emptyList())
        val day = ProgramDayBackup("A", "Stairs", "", cardioBlockJson = block)
        val plan = PlanBackup(1, "Stairs", "AUTHORED", 1000, days = listOf(day))
        val goal = """{"type":"timed","activity":"STAIR_CLIMBER","metres":1000,"underSeconds":600}"""
        val workingDay = day.copy(cardioBlockJson = block.replace("STAIR_CLIMBER", "ROWER"), cardioWorkingJson = block)
        val documents = listOf(
            stairs(),
            base.copy(plans = listOf(plan)),
            base.copy(plans = listOf(plan.copy(days = listOf(workingDay)))),
            base.copy(program = listOf(day)),
            base.copy(plans = listOf(plan.copy(days = emptyList(), goalJson = goal))),
        )
        val current = base.copy(plans = listOf(plan.copy(days = listOf(day.copy(cardioWorkingJson = block)))))
        val encoded = codec.encode(current)
        assertEquals(current, codec.decode(encoded))
        assertEquals(encoded, codec.encode(codec.decode(encoded)))
        assertEquals(current.plans.single().days.single().cardioBlockJson,
            codec.decode(encoded).toSnapshot().toDocument().plans.single().days.single().cardioBlockJson)
        for (version in listOf(1, 11, 25, 31, 35, 36)) for (source in documents) {
            val error = assertFailsWith<BackupError.Inconsistent> {
                codec.decode(codec.encode(source.copy(schemaVersion = version)))
            }
            assertTrue(error.message.orEmpty().contains("requires schema v37"))
        }
        val error = assertFailsWith<BackupError.Inconsistent> {
            codec.decode(codec.encode(documents.last()))
        }
        assertTrue(error.message.orEmpty().contains("invalid goalJson"))
    }
}
