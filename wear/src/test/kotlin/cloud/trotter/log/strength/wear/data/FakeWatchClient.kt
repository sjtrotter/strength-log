package cloud.trotter.log.strength.wear.data

import cloud.trotter.log.strength.domain.sync.ExerciseSwapDelta
import cloud.trotter.log.strength.domain.sync.CardioDelta
import cloud.trotter.log.strength.domain.sync.SetEditDelta
import cloud.trotter.log.strength.domain.sync.WatchAlternate
import cloud.trotter.log.strength.domain.sync.WatchDay
import cloud.trotter.log.strength.domain.sync.WatchExercise
import cloud.trotter.log.strength.domain.sync.WatchSet
import cloud.trotter.log.strength.domain.sync.WatchSnapshot
import cloud.trotter.log.strength.domain.sync.applyDelta
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.update

/**
 * Standalone stand-in for the real Data Layer client. It seeds one canned day
 * with the pinned squat ramp (spec §11.2 case 16) plus a superset pair, and
 * applies edits in memory the same shape the phone will: a delta touches one
 * round of one track, a `done` on the "main" track also flips the aligned
 * "ss" round (one-tick-per-round, spec §8.2), and every applied edit bumps
 * `revision` so the screens' reconcile-on-next-snapshot logic has something
 * real to reconcile against even with no phone attached.
 */
class FakeWatchClient(initial: WatchSnapshot = CANNED) : WatchTrackerClient {

    private val state = MutableStateFlow(initial)
    private val console = MutableStateFlow(cloud.trotter.log.strength.wear.ui.console.ConsoleLocalState())
    override fun consoleStateFlow() = console
    override fun writeConsoleDraft(draft: cloud.trotter.log.strength.wear.ui.console.ConsoleDraft) {
        console.value = console.value.copy(draft = draft)
    }
    override fun markConsoleOutcomeSeen(stamp: Long) {
        console.update { local -> local.copy(receipt = local.receipt?.let { if (it.delta.stamp == stamp) it.copy(seen = true) else it }) }
    }
    override fun sendConsole(delta: cloud.trotter.log.strength.domain.sync.ConsoleDelta, onQueued: (Long) -> Unit, onFailure: () -> Unit) {
        val unit = console.value.draft?.hints?.distanceUnit ?: "mi"
        console.value = cloud.trotter.log.strength.wear.ui.console.ConsoleLocalState(
            receipt = cloud.trotter.log.strength.wear.ui.console.ConsoleReceipt(delta, unit))
        onQueued(delta.stamp)
    }

    override fun snapshotFlow(): StateFlow<WatchSnapshot> = state

    // Standalone/preview stand-in has no real transport to queue against, so
    // there is never anything pending — the real count comes from
    // DataLayerWatchClient's PendingEditStore.
    override fun pendingCountFlow(): Flow<Int> = flowOf(0)

    /** Nothing is ever in flight here: [sendEdit] stands in for the phone's ack too. */
    override fun pendingExercisesFlow(): Flow<Set<Long>> = flowOf(emptySet())

    /** Nothing is ever in flight here: [sendSwap] stands in for the phone's ack too. */
    override fun pendingSwapsFlow(): Flow<Set<Long>> = flowOf(emptySet())

    override fun sendEdit(delta: SetEditDelta) {
        // NOTE ON THE REVISION BUMP — read alongside DataLayerWatchClient.sendEdit's
        // invariant. There, the optimistic *echo* must NOT bump `revision`, or the
        // watch would flash "updated from phone" on the lifter's own edit. Here
        // there is no phone, so this single step deliberately stands in for BOTH
        // the echo AND the phone's confirming snapshot — hence it bumps revision
        // (giving the reconcile-on-next-snapshot logic a real revision to settle
        // against). Consequence: a standalone preview may briefly show the pill on
        // a self-edit; that's fine because this fake never ships. Do not "align"
        // this with the real client by moving the bump onto the real echo.
        state.update { snapshot ->
            applyDelta(snapshot, delta).copy(revision = snapshot.revision + 1)
        }
    }

    override fun sendSwap(swap: ExerciseSwapDelta) {
        // As with sendEdit, the bump stands in for the phone's confirming snapshot.
        state.update { snapshot ->
            applyDelta(snapshot, swap).copy(revision = snapshot.revision + 1)
        }
    }

    override fun sendCardio(delta: CardioDelta, onQueued: (Long) -> Unit, onFailure: () -> Unit) {
        onQueued(delta.stamp)
        state.update { snapshot ->
            snapshot.copy(
                revision = snapshot.revision + 1,
                cardioAckStamp = maxOf(snapshot.cardioAckStamp, delta.stamp),
                cardioAckedStamps = (snapshot.cardioAckedStamps.filterNot { it == delta.stamp } + delta.stamp).takeLast(32),
                cardio = snapshot.cardio?.copy(
                    loggedStartedAt = delta.startedAt,
                    loggedSeconds = delta.seconds,
                ),
            )
        }
    }

    private companion object {
        /** Squat's pinned seeded ramp (spec §11.2 case 16): R130/R165/R190/R210/TOP235/B175. */
        val SQUAT = WatchExercise(
            programExerciseId = 1L,
            slot = "main",
            name = "Barbell Back Squat",
            goal = 235.0,
            perHand = false,
            supersetPartnerName = null,
            sets = listOf(
                WatchSet(130.0, 5, "RAMP", done = false),
                WatchSet(165.0, 5, "RAMP", done = false),
                WatchSet(190.0, 5, "RAMP", done = false),
                WatchSet(210.0, 3, "RAMP", done = false),
                WatchSet(235.0, 5, "TOP", done = false),
                WatchSet(175.0, 8, "BACKOFF", done = false),
            ),
            ssSets = emptyList(),
            alternates = listOf(
                WatchAlternate("front_squat", "Front Squat"),
                WatchAlternate("goblet_squat", "Goblet Squat"),
            ),
            exerciseId = "bb_back_squat",
        )

        /** A superset pair, to exercise the sub-row / one-tick-per-round layout. */
        val INCLINE_PRESS = WatchExercise(
            programExerciseId = 2L,
            slot = "main",
            name = "Incline DB Press",
            goal = 75.0,
            perHand = true,
            supersetPartnerName = "Rope Pushdown",
            sets = listOf(
                WatchSet(75.0, 8, "WORK", done = false),
                WatchSet(75.0, 8, "WORK", done = false),
                WatchSet(75.0, 8, "WORK", done = false),
            ),
            ssSets = listOf(
                WatchSet(50.0, 12, "WORK", done = false),
                WatchSet(50.0, 12, "WORK", done = false),
                WatchSet(50.0, 12, "WORK", done = false),
            ),
            alternates = listOf(WatchAlternate("db_bench", "DB Bench")),
            exerciseId = "incline_db_press",
        )

        val CANNED = WatchSnapshot(
            revision = 1L,
            suggestedDayId = "A",
            day = WatchDay(
                dayId = "A",
                title = "Day A — Squat Focus",
                accentIndex = 0,
                exercises = listOf(SQUAT, INCLINE_PRESS),
                emphasisLine = "lower · squat focus",
            ),
            unit = "lb",
        )
    }
}
