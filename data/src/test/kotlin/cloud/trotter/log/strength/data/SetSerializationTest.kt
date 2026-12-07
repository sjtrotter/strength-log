package cloud.trotter.log.strength.data

import cloud.trotter.log.strength.data.serialization.CardioDto
import cloud.trotter.log.strength.data.serialization.SetJson
import cloud.trotter.log.strength.domain.model.CardioSuggestion
import cloud.trotter.log.strength.domain.model.LoggedSet
import cloud.trotter.log.strength.domain.model.Sides
import cloud.trotter.log.strength.domain.model.SideResult
import cloud.trotter.log.strength.domain.model.SetKind
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** Round-trip tests for everything `:data` stores in a text column (spec §11.3). */
class SetSerializationTest {

    /** Null run metadata must preserve the legacy encoding byte for byte. */
    @Test
    fun `a legacy work row encodes byte identically`() {
        assertEquals(
            """[{"weightLb":100.0,"reps":5,"kind":"WORK","done":false}]""",
            SetJson.encodeSets(listOf(LoggedSet(100.0, 5, SetKind.WORK))),
        )
        val legacy = """[{"weightLb":100.0,"reps":5,"kind":"WORK","done":false}]"""
        assertNull(SetJson.decodeSets(legacy).single().rir)
    }

    /** [F] */
    @Test
    fun `run row identity and watch stamp round trip`() {
        val sets = listOf(LoggedSet(100.0, 5, SetKind.WORK, plannedIndex = 2, watchEditedAt = 123))
        assertEquals(sets, SetJson.decodeSets(SetJson.encodeSets(sets)))
    }

    @Test
    fun `set rows preserve every mapped field and legacy shape`() {
        val cases = listOf(
            "a seeded main-lift sequence round-trips exactly" to listOf(
                LoggedSet(130.0, 5, SetKind.RAMP),
                LoggedSet(165.0, 5, SetKind.RAMP),
                LoggedSet(190.0, 5, SetKind.RAMP),
                LoggedSet(210.0, 3, SetKind.RAMP),
                LoggedSet(235.0, 5, SetKind.TOP, done = true),
                LoggedSet(175.0, 8, SetKind.BACKOFF),
            ),
            "every SetKind and both done states survive" to SetKind.entries.mapIndexed { i, kind ->
                LoggedSet(weightLb = 12.5 * (i + 1), reps = i + 1, kind = kind, done = i % 2 == 0)
            },
            "fractional and zero weights survive" to listOf(
                LoggedSet(0.0, 12, SetKind.WORK),      // bodyweight
                LoggedSet(12.5, 15, SetKind.WORK),     // light isolation half-step
                LoggedSet(2.5, 20, SetKind.EXTRA, done = true),
            ),
            "timed and reps sets round-trip with their seconds" to listOf(
                LoggedSet(0.0, 0, SetKind.WORK, done = true, seconds = 45), // plank hold
                LoggedSet(25.0, 0, SetKind.WORK, seconds = 60),             // weighted plank
                LoggedSet(0.0, 12, SetKind.WORK),                          // bodyweight reps, seconds 0
            ),
            "per-set timing round-trips through the live log column" to listOf(
                LoggedSet(235.0, 5, SetKind.TOP, done = true, startedAtMillis = 1_700_000_000_000L, completedAtMillis = 1_700_000_045_000L),
                LoggedSet(175.0, 8, SetKind.BACKOFF), // phone-ticked: no observed timing
            ),
            "empty list" to emptyList(),
            "every mapped field" to listOf(LoggedSet(
                100.0, 5, SetKind.WORK, done = true, seconds = 45,
                startedAtMillis = 1_700_000_000_000L, completedAtMillis = 1_700_000_045_000L,
                plannedIndex = 2, watchEditedAt = 123, rir = 1,
                sides = Sides(SideResult(100.0, 5, 45), SideResult(105.0, 6, 50)),
            )),
            "reported rir" to listOf(LoggedSet(100.0, 5, SetKind.WORK, rir = 1)),
        )
        for ((name, sets) in cases) {
            assertEquals(sets, SetJson.decodeSets(SetJson.encodeSets(sets)), name)
        }
    }

    @Test
    fun `a pre-tracking-types row with no seconds key decodes to zero`() {
        // Old on-disk shape: no `seconds` field. It must read back as a weight×reps set.
        val legacy = """[{"weightLb":225.0,"reps":5,"kind":"TOP","done":false}]"""
        assertEquals(listOf(LoggedSet(225.0, 5, SetKind.TOP, seconds = 0)), SetJson.decodeSets(legacy))
    }

    @Test
    fun `a weighted set omits the defaulted seconds key so old builds are unaffected`() {
        // encodeDefaults is off for SetJson, so seconds 0 is not written — a
        // pre-tracking-types build reading this row sees exactly its old fields.
        val json = SetJson.encodeSets(listOf(LoggedSet(225.0, 5, SetKind.TOP, done = true)))
        assertTrue("seconds" !in json)
    }

    @Test
    fun `a row with no timing keys decodes as not observed, never as zero`() {
        val legacy = """[{"weightLb":225.0,"reps":5,"kind":"TOP","done":true}]"""
        val decoded = SetJson.decodeSets(legacy).single()
        assertNull(decoded.startedAtMillis)
        assertNull(decoded.completedAtMillis)
    }

    @Test
    fun `an unstamped set omits the timing keys so old builds are unaffected`() {
        val json = SetJson.encodeSets(listOf(LoggedSet(225.0, 5, SetKind.TOP, done = true)))
        assertTrue("startedAtMillis" !in json)
        assertTrue("completedAtMillis" !in json)
    }

    @Test
    fun `an unknown field written by a newer build is ignored on read`() {
        val forward = """[{"weightLb":100.0,"reps":5,"kind":"TOP","done":true,"rpe":8.5}]"""
        val decoded = SetJson.decodeSets(forward)
        assertEquals(listOf(LoggedSet(100.0, 5, SetKind.TOP, done = true)), decoded)
    }

    @Test
    fun `cardio suggestion round-trips through the cardioJson column`() {
        val hard = CardioSuggestion("Intervals", "5 min easy, then 4-6 x 2 min hard / 2 min easy", hard = true)
        assertEquals(hard, CardioDto.decode(CardioDto.encode(hard)))

        val easy = CardioSuggestion("Zone 2", "20-30 min conversational", hard = false)
        assertEquals(easy, CardioDto.decode(CardioDto.encode(easy)))

        // A day with no finisher stores and reads back as null.
        assertEquals(null, CardioDto.decode(CardioDto.encode(null)))
    }
}
