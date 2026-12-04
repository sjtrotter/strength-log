package cloud.trotter.log.strength.ui.day

import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import cloud.trotter.log.strength.domain.model.CardioActivity
import cloud.trotter.log.strength.domain.model.CardioRole
import cloud.trotter.log.strength.domain.model.CardioSetResult
import cloud.trotter.log.strength.domain.model.CardioSetSpec
import cloud.trotter.log.strength.domain.model.CardioSetStatus
import cloud.trotter.log.strength.domain.model.DistanceSource
import cloud.trotter.log.strength.domain.model.Measure
import cloud.trotter.log.strength.domain.units.DistanceUnit
import cloud.trotter.log.strength.ui.components.LocalDistanceUnit
import cloud.trotter.log.strength.ui.theme.AppTheme
import cloud.trotter.log.strength.data.db.entity.CardioSessionEntity
import java.time.Instant
import java.time.ZoneId
import java.time.ZoneOffset
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.Rule
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class CardioPresentationTest {
    @get:Rule val rule = createComposeRule()

    @Test fun `summary hides pace when session console supplies total distance`() {
        val work = CardioSetResult(CardioSetSpec(CardioRole.WORK, Measure.Time(600)),
            CardioSetStatus.FINISHED, 600, 2000, DistanceSource.MANUAL)
        val recovery = CardioSetResult(CardioSetSpec(CardioRole.RECOVERY, Measure.Time(120)), CardioSetStatus.FINISHED, 120)
        rule.setContent { AppTheme {
            CardioSummary(listOf(work, recovery), 720, CardioActivity.TREADMILL_RUN,
                console = cloud.trotter.log.strength.domain.model.ConsoleReadout(totalMetres = 3000))
        } }
        rule.onAllNodesWithText("Pace", substring = true).assertCountEquals(0)
    }

    @Test fun `last time shows level time typed distance and estimated variant`() {
        val last = mutableStateOf(MachineLastTime(1500, 3862, false, 8.0))
        rule.setContent { CompositionLocalProvider(LocalDistanceUnit provides DistanceUnit.MI) { AppTheme {
            androidx.compose.material3.Text(machineLastTimeText(last.value, CardioActivity.ELLIPTICAL))
        } } }
        rule.onAllNodesWithText("Last time: level 8 · 25:00 · 2.4 mi").assertCountEquals(1)
        rule.runOnIdle { last.value = last.value.copy(estimated = true) }
        rule.onAllNodesWithText("Last time: level 8 · 25:00 · about 2.40 mi").assertCountEquals(1)
        rule.runOnIdle { last.value = MachineLastTime(1200, null, false, null) }
        rule.onAllNodesWithText("Last time: 20:00").assertCountEquals(1)
    }

    @Test fun `summary hides pace for any performed estimated distance and restores it for typed sets`() {
        val typed = CardioSetResult(CardioSetSpec(CardioRole.WORK, Measure.Time(600)),
            CardioSetStatus.FINISHED, 600, 2000, DistanceSource.MANUAL)
        val estimated = typed.copy(spec = typed.spec.copy(role = CardioRole.WARMUP),
            distanceSource = DistanceSource.ESTIMATED)
        val sets = mutableStateOf(listOf(typed, estimated))
        rule.setContent { CompositionLocalProvider(LocalDistanceUnit provides DistanceUnit.KM) { AppTheme {
            CardioSummary(sets.value, 1200, CardioActivity.TREADMILL_RUN)
        } } }
        rule.onAllNodesWithText("Pace", substring = true).assertCountEquals(0)
        rule.runOnIdle { sets.value = listOf(typed, estimated.copy(status = CardioSetStatus.SKIPPED)) }
        rule.onAllNodesWithText("Pace", substring = true).assertCountEquals(1)
        rule.runOnIdle { sets.value = listOf(typed, estimated.copy(distanceSource = DistanceSource.MANUAL)) }
        rule.onAllNodesWithText("Pace", substring = true).assertCountEquals(1)
    }

    @Test fun `logged cardio uses the supplied civil day across midnight`() {
        val completedAt = Instant.parse("2026-11-19T23:00:00Z").toEpochMilli()
        val now = Instant.parse("2026-11-20T01:00:00Z").toEpochMilli()
        val session = CardioSessionEntity(
            dayId = "A", planId = 1L, mode = "OUTDOOR_RUN", hard = false, label = "Run",
            startedAt = completedAt - 600_000L, completedAt = completedAt, seconds = 600, stepsCompleted = 1,
        )
        val sessions = listOf(session)
        assertEquals(session, sessions.loggedToday(1L, "A", now, ZoneId.of("America/Los_Angeles")))
        assertNull(sessions.loggedToday(1L, "A", now, ZoneOffset.UTC))
    }
}
