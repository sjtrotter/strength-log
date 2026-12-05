package cloud.trotter.log.strength.domain.sync

/**
 * The Wearable Data Layer paths both sides address (m5-wear.md wire protocol).
 * Pure strings in `:domain` so the phone publisher/listener and the watch client
 * can't drift apart — a typo'd path silently drops every message, and this is the
 * one place the literals live. The manifest listener filter is scoped to
 * [PREFIX], so only these paths can wake the phone service.
 */
object WearSyncPaths {

    const val PREFIX = "/strengthlog"

    /** DataClient: the single always-current snapshot item (phone -> watch). */
    const val SNAPSHOT = "$PREFIX/snapshot"

    /** MessageClient: one set-edit delta (watch -> phone). */
    const val SET_EDIT = "$PREFIX/set-edit"

    /** MessageClient: one exercise-swap request (watch -> phone). Its own path so an
     *  older phone, which filters on the path it knows, drops it silently rather than
     *  failing to decode it as a [SetEditDelta] on every re-send. */
    const val EXERCISE_SWAP = "$PREFIX/exercise-swap"

    /** MessageClient: one frozen console entry (watch -> phone). */
    const val CONSOLE = "$PREFIX/console"

    /** MessageClient: one completed cardio session (watch -> phone). */
    const val CARDIO = "$PREFIX/cardio"

    /** Reserved for step 6; this phone has no handler. */
    const val RUN_FINISH = "$PREFIX/run-finish"
}
