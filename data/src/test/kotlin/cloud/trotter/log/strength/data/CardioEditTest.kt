package cloud.trotter.log.strength.data

import cloud.trotter.log.strength.domain.model.CardioRole
import cloud.trotter.log.strength.domain.model.CardioSetResult
import cloud.trotter.log.strength.domain.model.CardioSetSpec
import cloud.trotter.log.strength.domain.model.CardioSetStatus
import cloud.trotter.log.strength.domain.model.DistanceSource
import cloud.trotter.log.strength.domain.model.Measure
import cloud.trotter.log.strength.domain.model.ReadingSource
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class CardioEditTest {
    private val row = CardioSetResult(CardioSetSpec(CardioRole.WORK, Measure.Time(1800)),
        CardioSetStatus.FINISHED, 1900, 5700, DistanceSource.GPS, 5400, 1800, ReadingSource.GPS)
    private val exact = CardioSetResult(CardioSetSpec(CardioRole.WORK, Measure.Time(300)),
        CardioSetStatus.FINISHED, 300, 888, DistanceSource.GPS, secondsAtEnd = 300)

    @Test fun `a seconds only edit keeps GPS total and reading`() {
        assertEquals(row.copy(elapsedSeconds = 1950), CardioEdit.apply(row, 1950, 5700, null))
    }

    @Test fun `a distance edit becomes manual and keeps the GPS reading`() {
        assertEquals(row.copy(metres = 5600, distanceSource = DistanceSource.MANUAL), CardioEdit.apply(row, 1900, 5600, null))
    }

    @Test fun `a supplied reading replaces GPS with typed`() {
        assertEquals(row.copy(metresAtEnd = 5300, readingSource = ReadingSource.TYPED), CardioEdit.apply(row, 1900, 5700, 5300))
    }

    @Test fun `a reading above the total is invalid`() {
        assertNull(CardioEdit.apply(row, 1900, 5700, 5800))
    }

    @Test fun `unchanged totals keep their source and supplied reading`() {
        assertEquals(row, CardioEdit.apply(row, 1900, 5700, null))
        for (source in DistanceSource.entries) {
            val previous = row.copy(distanceSource = source)
            assertEquals(previous.copy(elapsedSeconds = 1950), CardioEdit.apply(previous, 1950, 5700, null))
        }
    }

    @Test fun `an exact GPS finish edited to a new duration keeps its reading unknown`() {
        assertEquals(exact.copy(spec = exact.spec.copy(end = Measure.Time(301)), elapsedSeconds = 301, secondsAtEnd = 301),
            CardioEdit.apply(exact, 301, 888, null))
    }

    @Test fun `an exact GPS finish accepts a typed reading`() {
        assertEquals(exact.copy(metresAtEnd = 805, readingSource = ReadingSource.TYPED), CardioEdit.apply(exact, 300, 888, 805))
    }

    @Test fun `prescribed row keeps its end whatever its readings`() {
        val blank = exact.copy(metres = null, distanceSource = null, metresAtEnd = null, readingSource = null)
        val edited = requireNotNull(CardioEdit.apply(blank, 320, null, null, prescribed = true))
        assertEquals(Measure.Time(300), edited.spec.end)
        assertEquals(300, edited.secondsAtEnd)
    }

    @Test fun `hand-logged row still moves its end`() {
        val edited = requireNotNull(CardioEdit.apply(exact, 320, 888, null, prescribed = false))
        assertEquals(Measure.Time(320), edited.spec.end)
    }

    private val estimated = CardioSetResult(CardioSetSpec(CardioRole.WORK, Measure.Time(1500)),
        CardioSetStatus.FINISHED, 1620, 3650, DistanceSource.ESTIMATED, 3380, 1500, ReadingSource.ESTIMATED)

    @Test fun `estimated reading follows an edited total`() {
        val result = requireNotNull(CardioEdit.apply(estimated, 1620, 4000, null, prescribed = true))
        assertEquals(3700, result.metresAtEnd)
        assertEquals(ReadingSource.ESTIMATED, result.readingSource)
        assertEquals(DistanceSource.MANUAL, result.distanceSource)
        val typed = requireNotNull(CardioEdit.apply(estimated, 1620, 4000, 3500, prescribed = true))
        assertEquals(3500, typed.metresAtEnd)
        assertEquals(ReadingSource.TYPED, typed.readingSource)
        val cleared = requireNotNull(CardioEdit.apply(estimated, 1620, null, null, prescribed = true))
        assertNull(cleared.metresAtEnd)
        assertNull(cleared.readingSource)
        assertNull(cleared.distanceSource)
    }

    @Test fun `equal plan`() {
        val result = requireNotNull(CardioEdit.apply(estimated, 1500, 3400, null, prescribed = true))
        assertEquals(Measure.Time(1500), result.spec.end)
        assertEquals(3400, result.metresAtEnd)
        assertEquals(1500, result.secondsAtEnd)
        assertEquals(ReadingSource.TYPED, result.readingSource)
        val kept = requireNotNull(CardioEdit.apply(estimated, 1500, 3650, null, prescribed = true))
        assertEquals(3650, kept.metresAtEnd)
        assertEquals(ReadingSource.ESTIMATED, kept.readingSource)
    }

    @Test fun `below plan`() {
        val result = requireNotNull(CardioEdit.apply(estimated, 1499, 3400, null, prescribed = true))
        assertEquals(Measure.Time(1500), result.spec.end)
        assertNull(result.metresAtEnd)
        assertNull(result.secondsAtEnd)
        assertNull(result.readingSource)
        val typed = estimated.copy(distanceSource = DistanceSource.MANUAL, readingSource = ReadingSource.TYPED)
        assertNull(CardioEdit.apply(typed, 1499, 3400, null, prescribed = true)?.metresAtEnd)
    }

    @Test fun `above plan`() {
        val result = requireNotNull(CardioEdit.apply(estimated, 1501, 1006, null, prescribed = true))
        assertEquals(Measure.Time(1500), result.spec.end)
        assertEquals(1006, result.metresAtEnd)
        assertEquals(1500, result.secondsAtEnd)
        assertEquals(ReadingSource.ESTIMATED, result.readingSource)
        assertEquals(1000, CardioEdit.apply(estimated, 1510, 1007, null, prescribed = true)?.metresAtEnd)
    }


    @Test fun `confirming an unchanged estimate makes its total manual`() {
        val result = requireNotNull(CardioEdit.apply(estimated, 1620, 3650, null,
            prescribed = true, distanceEdited = true))
        assertEquals(DistanceSource.MANUAL, result.distanceSource)
        assertEquals(3380, result.metresAtEnd)
        assertEquals(ReadingSource.ESTIMATED, result.readingSource)
    }
}
