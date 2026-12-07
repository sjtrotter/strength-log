package cloud.trotter.log.strength.wear.ui

import cloud.trotter.log.strength.wear.OngoingWorkoutChip
import cloud.trotter.log.strength.domain.sync.WatchDay
import cloud.trotter.log.strength.domain.sync.WatchExercise
import cloud.trotter.log.strength.domain.sync.WatchSet
import cloud.trotter.log.strength.domain.sync.WatchSnapshot
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * The OngoingActivity chip's lifecycle, pulled out pure (redesign §1.4 / R6):
 * post while a day is in progress, clear (and reconcile away a stale chip) the
 * instant it is finished, not-yet-started, empty, or absent.
 */
class SessionChipTest {

    @Test
    fun `ongoing stopwatch converts wall start to elapsed realtime`() {
        assertEquals(
            40_000L,
            OngoingWorkoutChip.elapsedRealtimeAnchor(
                sessionStartedAtWallMillis = 1_000_000L,
                wallNowMillis = 1_060_000L,
                elapsedNowMillis = 100_000L,
            ),
        )
    }

    @Test
    fun `no known start means no stopwatch, never an invented one`() {
        // Unknown start (process restored into an active session).
        assertNull(OngoingWorkoutChip.elapsedRealtimeAnchor(0L, 1_060_000L, 100_000L))
        // Start in the wall clock's future (clock stepped backward past it).
        assertNull(OngoingWorkoutChip.elapsedRealtimeAnchor(2_000_000L, 1_060_000L, 100_000L))
        // Session older than this boot (reboot mid-session).
        assertNull(OngoingWorkoutChip.elapsedRealtimeAnchor(1_000_000L, 1_060_000L, 30_000L))
    }

    private fun set(done: Boolean) = WatchSet(weightLb = 100.0, reps = 5, kind = "WORK", done = done)

    private fun exercise(id: Long, doneFlags: List<Boolean>) = WatchExercise(
        programExerciseId = id,
        slot = "main",
        name = "Ex$id",
        goal = 100.0,
        perHand = false,
        supersetPartnerName = null,
        sets = doneFlags.map { set(it) },
        ssSets = emptyList(),
    )

    private fun snapshot(exercises: List<WatchExercise>) = WatchSnapshot(
        revision = 1L,
        suggestedDayId = "A",
        day = WatchDay("A", "Day", accentIndex = 0, exercises = exercises),
        unit = "lb",
    )

    @Test
    fun `snapshot activity follows completion and remaining work`() {
        val cases = listOf(
            Triple("loading", null, false),
            Triple("empty day", snapshot(emptyList()), false),
            Triple("not started", snapshot(listOf(exercise(1, listOf(false, false)))), false),
            Triple("partly done", snapshot(listOf(exercise(1, listOf(true, false)))), true),
            Triple("second exercise not started", snapshot(listOf(exercise(1, listOf(true, true)), exercise(2, listOf(false)))), true),
            Triple("day complete", snapshot(listOf(exercise(1, listOf(true, true)), exercise(2, listOf(true)))), false),
            Triple("no rounds", snapshot(listOf(exercise(1, emptyList()))), false),
        )
        for ((name, source, expected) in cases) {
            assertEquals(expected, isSessionActive(source), name)
        }
    }

    @Test
    fun `underway combines the local start with snapshot clearing rules`() {
        val cases = listOf(
            Triple(snapshot(listOf(exercise(1, listOf(false, false)))), true, true),
            Triple(snapshot(listOf(exercise(1, listOf(false, false)))), false, false),
            Triple(snapshot(listOf(exercise(1, listOf(true, true)))), true, false),
            Triple(snapshot(emptyList()), true, false),
            Triple(snapshot(listOf(exercise(1, listOf(true, false)))), false, true),
            Triple(null, true, false),
            Triple(snapshot(listOf(exercise(1, emptyList()))), true, false),
        )
        for ((source, localStarted, expected) in cases) {
            assertEquals(expected, isSessionUnderway(source, localSessionStarted = localStarted),
                "snapshot=$source localStarted=$localStarted")
        }
    }

    @Test
    fun `day turnover clears the local start before the new day begins`() {
        val oldDay = snapshot(listOf(exercise(1, listOf(false))))
        val newDay = snapshot(listOf(exercise(2, listOf(false))))

        assertTrue(isSessionUnderway(oldDay, localSessionStarted = true))
        assertFalse(isSessionUnderway(newDay, localSessionStarted = false))
    }
}
