package cloud.trotter.log.strength.domain.cardio

import cloud.trotter.log.strength.domain.model.CardioActivity
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class MachineEstimateTest {
    private fun input() = MachineEstimate.Input(CardioActivity.TREADMILL_RUN, 1500, 1500, true,
        null, null, null, null, null, null, emptyList())
    private fun past(level: Double? = 8.0, seconds: Int = 1500, value: Int) = MachineEstimate.Past(level, seconds, value)
    private fun check(value: Int, source: MachineEstimate.Source, actual: MachineEstimate.Estimate?) =
        assertEquals(MachineEstimate.Estimate(value, source), actual)

    @Test fun `pinned rates readings precedence and clamps`() {
        val rate = input().copy(speedMetresPerHour = 9656.064)
        check(4020, MachineEstimate.Source.RATE, MachineEstimate.total(rate))
        check(4020, MachineEstimate.Source.RATE, MachineEstimate.atGoal(rate.copy(seconds = null)))
        check(4620, MachineEstimate.Source.RATE, MachineEstimate.total(input().copy(
            activity = CardioActivity.ROWER, seconds = 1200, splitSecondsPer500 = 130)))
        check(3650, MachineEstimate.Source.READING, MachineEstimate.total(input().copy(seconds = 1620, atGoal = 3379)))
        check(3380, MachineEstimate.Source.READING, MachineEstimate.atGoal(input().copy(seconds = 1620, total = 3650)))
        check(3460, MachineEstimate.Source.READING, MachineEstimate.total(rate.copy(seconds = 1620, atGoal = 3200)))
        check(1006, MachineEstimate.Source.READING, MachineEstimate.atGoal(input().copy(seconds = 1501, total = 1006)))
        check(1004, MachineEstimate.Source.READING, MachineEstimate.total(input().copy(seconds = 1501, atGoal = 1004)))
        check(1000, MachineEstimate.Source.READING, MachineEstimate.atGoal(input().copy(seconds = 1510, total = 1007)))
        check(4020, MachineEstimate.Source.RATE, MachineEstimate.total(rate.copy(history = listOf(past(value = 3000)))))
    }

    @Test fun `pinned history mean and newest three`() {
        val history = listOf(past(value = 1000), past(value = 2000), past(value = 3300), past(value = 3400), past(value = 3500))
        check(4080, MachineEstimate.Source.HISTORY,
            MachineEstimate.total(input().copy(plannedSeconds = 1800, seconds = 1800, level = 8.0, history = history.takeLast(3))))
        check(4080, MachineEstimate.Source.HISTORY,
            MachineEstimate.total(input().copy(plannedSeconds = 1800, seconds = 1800, level = 8.0, history = history)))
    }

    @Test fun `pinned level interpolation nearest level and refusal`() {
        val history = listOf(past(6.0, value = 3000), past(10.0, value = 3600))
        val base = input().copy(history = history)
        check(3300, MachineEstimate.Source.HISTORY, MachineEstimate.total(base.copy(level = 8.0)))
        check(3600, MachineEstimate.Source.HISTORY, MachineEstimate.total(base.copy(level = 11.0)))
        assertNull(MachineEstimate.total(base.copy(level = 12.0)))
        // Each bracketing level takes its own newest three before interpolation.
        val many = listOf(past(6.0, value = 1500), past(10.0, value = 6000)) +
            List(3) { past(6.0, value = 3000) } + List(3) { past(10.0, value = 3600) }
        check(3300, MachineEstimate.Source.HISTORY, MachineEstimate.total(base.copy(level = 8.0, history = many)))
    }

    @Test fun `pinned no level short history intervals and rounding floor`() {
        check(3000, MachineEstimate.Source.HISTORY, MachineEstimate.total(input().copy(history =
            listOf(past(null, value = 3000), past(8.0, value = 6000)))))
        check(4500, MachineEstimate.Source.HISTORY, MachineEstimate.total(input().copy(history =
            listOf(past(6.0, value = 3000), past(8.0, value = 6000)))))
        assertNull(MachineEstimate.total(input().copy(history = listOf(past(seconds = 480, value = 1000)))))
        assertNull(MachineEstimate.total(input().copy(steady = false, history = listOf(past(value = 3000)))))
        assertNull(MachineEstimate.total(input().copy(steady = false, atGoal = 3200)))
        check(4020, MachineEstimate.Source.RATE,
            MachineEstimate.total(input().copy(steady = false, speedMetresPerHour = 9656.064)))
        assertNull(MachineEstimate.total(input().copy(seconds = 4, speedMetresPerHour = 3600.0)))
    }

    @Test fun `rate and reading work without comparable history`() {
        check(4020, MachineEstimate.Source.RATE, MachineEstimate.total(input().copy(speedMetresPerHour = 9656.064, level = 99.0)))
        check(3200, MachineEstimate.Source.READING, MachineEstimate.total(input().copy(atGoal = 3200, level = 99.0)))
        assertNull(MachineEstimate.total(input().copy(seconds = null, speedMetresPerHour = 9656.064)))
        for (rate in listOf(0.0, -1.0, Double.NaN, Double.POSITIVE_INFINITY)) {
            assertNull(MachineEstimate.total(input().copy(speedMetresPerHour = rate)))
        }
        assertNull(MachineEstimate.total(input().copy(seconds = 86400, speedMetresPerHour = 40000.0)))
        check(200000, MachineEstimate.Source.RATE,
            MachineEstimate.total(input().copy(seconds = 2000, speedMetresPerHour = 360000.0)))
    }
    @Test fun `stair step rate`() {
        val stairs = input().copy(activity = CardioActivity.STAIR_CLIMBER, plannedSeconds = 1200, seconds = 1200,
            stepRatePerMinute = 60.0)
        check(1200, MachineEstimate.Source.RATE, MachineEstimate.total(stairs))
        check(1200, MachineEstimate.Source.RATE, MachineEstimate.total(stairs.copy(steady = false)))
        check(100000, MachineEstimate.Source.RATE, MachineEstimate.total(stairs.copy(seconds = 20000, stepRatePerMinute = 300.0)))
        assertNull(MachineEstimate.total(stairs.copy(seconds = 20002, stepRatePerMinute = 300.0)))
    }

    @Test fun `stair history`() {
        val stairs = input().copy(activity = CardioActivity.STAIR_CLIMBER, plannedSeconds = 1800, seconds = 1800,
            level = 8.0, history = listOf(past(seconds = 1200, value = 1100), past(seconds = 1200, value = 1200), past(seconds = 1200, value = 1300)))
        check(1800, MachineEstimate.Source.HISTORY, MachineEstimate.total(stairs))
        assertNull(MachineEstimate.total(stairs.copy(steady = false)))
    }

}
