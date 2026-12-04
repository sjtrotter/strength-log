package cloud.trotter.log.strength.transfer.backup

import cloud.trotter.log.strength.domain.model.CardioRole
import cloud.trotter.log.strength.domain.model.CardioSetSpec
import cloud.trotter.log.strength.domain.model.ConsoleReadout
import cloud.trotter.log.strength.domain.model.CustomNumber
import cloud.trotter.log.strength.domain.model.MachineNumber
import cloud.trotter.log.strength.domain.model.Measure
import cloud.trotter.log.strength.data.serialization.CardioBlockJson
import cloud.trotter.log.strength.data.serialization.ConsoleReadoutJson
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNull

class BackupV36Test {
    private val codec = BackupCodec()
    private val json = ConsoleReadoutJson.encode(ConsoleReadout(planned = true,
        numbers = mapOf(MachineNumber.LEVEL to 8.0), custom = listOf(CustomNumber("a;=\"b,c", 2.5))))
    private fun document(console: String? = json) = BackupDocument(
        schemaVersion = 36,
        settings = SettingsBackup(200, 40, "INTERMEDIATE", weightUnit = "LB", wizardComplete = true),
        cardioSessions = listOf(CardioSessionBackup(12, "A", "TREADMILL", false, "Run", 1000, 1621000, 1620, 1,
            activity = "TREADMILL_RUN", console = console, sets = listOf(CardioSetResultBackup(13,
                CardioBlockJson.encodeSet(CardioSetSpec(CardioRole.WORK, Measure.Time(1500))), "FINISHED", 1620,
                metres = 3650, distanceSource = "ESTIMATED", metresAtEnd = 3380, secondsAtEnd = 1500,
                readingSource = "ESTIMATED")))))

    @Test fun `v36 round trip is byte identical and snapshot keeps console and sources`() {
        val document = document()
        val encoded = codec.encode(document)
        val decoded = codec.decode(encoded)
        assertEquals(36, decoded.schemaVersion)
        assertEquals(document, decoded)
        assertEquals(encoded, codec.encode(decoded))
        val snapshot = decoded.toSnapshot()
        assertEquals(json, snapshot.cardioSessions.single().consoleJson)
        assertEquals("ESTIMATED", snapshot.cardioSetResults.single().distanceSource)
        assertEquals("ESTIMATED", snapshot.cardioSetResults.single().readingSource)
        assertEquals(json, snapshot.toDocument().cardioSessions.single().console)
        assertEquals(decoded.cardioSessions, snapshot.toDocument().cardioSessions)
    }

    @Test fun `console is absent when null and old sessions retain null`() {
        val source = document(null).let { it.copy(cardioSessions = it.cardioSessions.map { session ->
            session.copy(sets = session.sets.map { set -> set.copy(distanceSource = "MANUAL", readingSource = "TYPED") })
        }) }
        assertFalse("\"console\"" in codec.encode(source))
        val old = codec.decode(codec.encode(source.copy(schemaVersion = 35)))
        assertNull(old.toSnapshot().cardioSessions.single().consoleJson)
    }

    @Test fun `v35 cannot claim console or estimated sources`() {
        for (version in listOf(27, 34, 35)) {
            assertFailsWith<BackupError.Inconsistent> { codec.decode(codec.encode(document().copy(schemaVersion = version))) }
        }
        assertFailsWith<BackupError.UnsupportedSchemaVersion> {
            codec.decode(codec.encode(document().copy(schemaVersion = CURRENT_SCHEMA_VERSION + 1)))
        }
    }

    @Test fun `invalid console bounds and complete set console totals are refused`() {
        assertFailsWith<BackupError.InvalidPayload> { codec.decode(codec.encode(document("""{"v":1,"totalMetres":0}"""))) }
        assertFailsWith<BackupError.InvalidPayload> { codec.decode(codec.encode(document("""{"v":1,"totalMetres":4000}"""))) }
    }
}
