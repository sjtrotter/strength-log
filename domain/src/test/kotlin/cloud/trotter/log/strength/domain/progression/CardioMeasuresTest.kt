package cloud.trotter.log.strength.domain.progression

import cloud.trotter.log.strength.domain.model.CardioActivity
import cloud.trotter.log.strength.domain.model.CardioBlock
import cloud.trotter.log.strength.domain.model.CardioRole
import cloud.trotter.log.strength.domain.model.CardioSetResult
import cloud.trotter.log.strength.domain.model.CardioSetSpec
import cloud.trotter.log.strength.domain.model.CardioSetStatus
import cloud.trotter.log.strength.domain.model.DistanceSource
import cloud.trotter.log.strength.domain.model.Measure
import cloud.trotter.log.strength.domain.model.ReadingSource

import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class CardioMeasuresTest {
    @Test fun `distance aim needs a typed reading`() {
        val spec = CardioSetSpec(CardioRole.WORK, Measure.Time(1500), Measure.Distance(3000))
        val block = CardioBlock(CardioActivity.TREADMILL_RUN, listOf(spec))
        val row = CardioSetResult(spec, CardioSetStatus.FINISHED, 1620, 3650, DistanceSource.MANUAL,
            3380, 1500, ReadingSource.ESTIMATED)
        assertFalse(CardioMeasures.fullSuccess(block, listOf(row)))
        assertTrue(CardioMeasures.fullSuccess(block, listOf(row.copy(readingSource = ReadingSource.TYPED))))
        assertTrue(CardioMeasures.fullSuccess(block.copy(sets = listOf(spec.copy(aim = null))),
            listOf(row.copy(spec = spec.copy(aim = null)))))
    }
}
