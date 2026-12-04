package cloud.trotter.log.strength.domain.model

import cloud.trotter.log.strength.domain.cardio.CardioBlocks
import cloud.trotter.log.strength.domain.cardio.CardioPace
import cloud.trotter.log.strength.domain.units.DistanceUnit
import kotlin.test.*

class CardioBlockTest {
    @Test fun `stair block refuses distance ends and aims`() {
        val timed = CardioSetSpec(CardioRole.WORK, Measure.Time(1200))
        val stairs = CardioBlock(CardioActivity.STAIR_CLIMBER, listOf(timed))
        assertTrue(stairs.allows(CardioActivity.STAIR_CLIMBER))
        assertTrue(stairs.activity.isMachine)
        assertEquals(CardioFamily.STAIRS, CardioFamily.of(stairs.activity))
        assertNull(CardioPace.per(stairs.activity, DistanceUnit.MI))
        for (spec in listOf(timed.copy(aim = Measure.Distance(500)), timed.copy(end = Measure.Distance(500)))) {
            assertFalse(CardioBlock(CardioActivity.ROWER, listOf(spec)).allows(CardioActivity.STAIR_CLIMBER))
            assertFailsWith<IllegalArgumentException> { CardioBlock(CardioActivity.STAIR_CLIMBER, listOf(spec)) }
        }
        val result = CardioSetResult(timed, CardioSetStatus.FINISHED, 1200, 500, DistanceSource.MANUAL)
        assertFalse(result.allows(CardioActivity.STAIR_CLIMBER))
        assertFalse(result.copy(metres = null, distanceSource = null, metresAtEnd = 500).allows(CardioActivity.STAIR_CLIMBER))
        assertTrue(result.copy(metres = null, distanceSource = null).allows(CardioActivity.STAIR_CLIMBER))
    }

    @Test fun `legacy conversion never creates stairs`() {
        assertFailsWith<IllegalArgumentException> {
            CardioBlocks.fromLegacy(CardioSuggestion("", "", false), false, CardioActivity.STAIR_CLIMBER)
        }
    }
}
