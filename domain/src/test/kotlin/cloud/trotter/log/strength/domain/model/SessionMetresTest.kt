package cloud.trotter.log.strength.domain.model

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class SessionMetresTest {
    private val set = CardioSetResult(CardioSetSpec(CardioRole.WORK, Measure.Time(60)),
        CardioSetStatus.FINISHED, 60, 100, DistanceSource.MANUAL)

    @Test fun `complete set distances win`() {
        assertEquals(200, sessionMetres(listOf(set, set), ConsoleReadout(totalMetres = 500)))
        assertEquals(100, sessionMetres(listOf(set, set.copy(status = CardioSetStatus.SKIPPED)), null))
        assertFalse(sessionDistanceEstimated(listOf(set), null))
        assertTrue(sessionDistanceEstimated(listOf(set.copy(distanceSource = DistanceSource.ESTIMATED)), null))
    }
    @Test fun `console total used only when a performed set lacks one`() {
        val incomplete = listOf(set, set.copy(metres = null, distanceSource = null))
        assertEquals(500, sessionMetres(incomplete, ConsoleReadout(totalMetres = 500)))
        assertNull(sessionMetres(incomplete, null))
        assertNull(sessionMetres(emptyList(), null))
        assertFalse(sessionDistanceEstimated(incomplete, ConsoleReadout(totalMetres = 500)))
    }
}
