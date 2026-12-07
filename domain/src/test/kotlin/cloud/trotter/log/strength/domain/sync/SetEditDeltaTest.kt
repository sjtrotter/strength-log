package cloud.trotter.log.strength.domain.sync

import kotlinx.serialization.json.Json
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class SetEditDeltaTest {

    @Test
    fun `an old delta without a seconds key decodes to null (backward compatible)`() {
        val lenient = Json { ignoreUnknownKeys = true }
        val oldWire = """{"schemaVersion":1,"dayId":"A","programExerciseId":1,"slot":"main",
            "setIndex":0,"reps":8,"editedAtMillis":5}""".trimIndent()
        val decoded = lenient.decodeFromString(SetEditDelta.serializer(), oldWire)
        assertNull(decoded.seconds)
        assertEquals(8, decoded.reps)
    }

}
