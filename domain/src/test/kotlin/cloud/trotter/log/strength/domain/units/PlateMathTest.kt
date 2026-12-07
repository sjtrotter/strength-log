package cloud.trotter.log.strength.domain.units

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class PlateMathTest {

    @Test
    fun `bar weight is 45 lb or 20 kg`() {
        assertEquals(45.0, PlateMath.barWeight(WeightUnit.LB))
        assertEquals(20.0, PlateMath.barWeight(WeightUnit.KG))
    }

    @Test
    fun `pound loads use the expected plates on each side`() {
        val cases = listOf(
            235.0 to listOf(45.0, 45.0, 5.0),
            245.0 to listOf(45.0, 45.0, 10.0),
            130.0 to listOf(25.0, 10.0, 5.0, 2.5),
            165.0 to listOf(45.0, 10.0, 5.0),
            190.0 to listOf(45.0, 25.0, 2.5),
            210.0 to listOf(45.0, 25.0, 10.0, 2.5),
            135.0 to listOf(45.0),
        )
        for ((weight, plates) in cases) {
            assertEquals(plates, PlateMath.perSide(weight, WeightUnit.LB), "$weight lb")
        }
    }

    @Test
    fun `lb 45 is the empty bar`() {
        assertEquals(emptyList(), PlateMath.perSide(45.0, WeightUnit.LB))
    }

    @Test
    fun `lb 40 is below the bar and returns null`() {
        assertNull(PlateMath.perSide(40.0, WeightUnit.LB))
    }

    @Test
    fun `lb 137 leaves an uncoverable remainder and returns null`() {
        assertNull(PlateMath.perSide(137.0, WeightUnit.LB))
    }

    @Test
    fun `kg 60 loads a single 20 a side`() {
        assertEquals(listOf(20.0), PlateMath.perSide(60.0, WeightUnit.KG))
    }

    @Test
    fun `kg 20 is the empty bar`() {
        assertEquals(emptyList(), PlateMath.perSide(20.0, WeightUnit.KG))
    }

    @Test
    fun `kg 102point5 loads 25 15 1point25 a side`() {
        assertEquals(listOf(25.0, 15.0, 1.25), PlateMath.perSide(102.5, WeightUnit.KG))
    }

    @Test
    fun `kg 19 is below the bar and returns null`() {
        assertNull(PlateMath.perSide(19.0, WeightUnit.KG))
    }
}
