package cloud.trotter.log.strength.sync

import cloud.trotter.log.strength.domain.sync.WatchConsoleOutcome
import cloud.trotter.log.strength.domain.sync.ConsoleDelta
import cloud.trotter.log.strength.domain.sync.SyncCodec
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.longPreferencesKey
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map

/**
 * The phone side's small, durable sync bookkeeping, kept out of the app's main
 * [cloud.trotter.log.strength.data.prefs.SettingsStore] (this is transport
 * state, not user preference). Its own Preferences DataStore file, a process
 * singleton like every other store (a second handle on one file throws).
 *
 * Holds:
 *  - the monotonic snapshot revision, persisted so a phone-app restart resumes
 *    counting up instead of resetting to 0 — a regressed revision would make a
 *    live watch treat a genuinely newer snapshot as stale;
 *  - the [epoch][cloud.trotter.log.strength.domain.sync.WatchSnapshot.epoch] that
 *    revision belongs to, minted the first time this store is asked for a stamp. The
 *    pairing is the whole point: the only thing that can restart the counter is this
 *    file going away (app data cleared, app reinstalled), and that takes the epoch
 *    with it — so a restarted count always arrives under a new epoch, and the watch
 *    can tell "1 because we started over" from "1, which is older than the 500 I
 *    hold";
 *  - the per-row applied-edit markers ([AppliedEditMarkers]) that dedupe replayed
 *    watch deltas;
 *  - the recent processed wrist cardio stamps ([CardioAckLog]), so out-of-order
 *    delivery cannot acknowledge a session the phone never received;
 *  - the recent processed wrist set-edit and swap stamps ([EditAckLog]),
 *    recorded after commit or permanent refusal.
 */
class WearSyncStore(
    private val dataStore: DataStore<Preferences>,
    private val nowMillis: () -> Long = System::currentTimeMillis,
    private val entropy: () -> Long = { java.security.SecureRandom().nextLong() },
) : AppliedEditMarkers, WatchContinuitySource, ConsoleAckLog, EditAckLog {

    /**
     * Atomically increments the revision and returns it with its epoch. One
     * [DataStore.edit] for both, so concurrent publishes can neither hand out the same
     * number nor publish a revision from one generation under another's epoch.
     */
    suspend fun nextStamp(): SnapshotStamp {
        var stamp = SnapshotStamp(epoch = 0L, revision = 0L)
        dataStore.edit { prefs ->
            // Millis alone could collide across a same-instant wipe-and-recreate
            // (or read 0 from a broken clock); ten entropy bits under a
            // second-granularity timestamp keep epochs unique while the cold
            // cache's (epoch, revision) ordering stays wall-clock honest.
            val epoch = prefs[EPOCH] ?: mintEpoch().also { prefs[EPOCH] = it }
            val revision = (prefs[REVISION] ?: 0L) + 1
            prefs[REVISION] = revision
            stamp = SnapshotStamp(epoch = epoch, revision = revision)
        }
        return stamp
    }

    suspend fun snapshotRevision(): Long = dataStore.data.first()[REVISION] ?: 0L

    private fun mintEpoch(): Long {
        val seconds = (nowMillis() / 1000L).coerceAtLeast(1L)
        val salt = entropy() and 0x3FF
        return (seconds shl 10) or salt
    }

    override suspend fun lastApplied(rowKey: String): Long =
        dataStore.data.first()[appliedKey(rowKey)] ?: 0L

    override suspend fun markApplied(rowKey: String, editedAtMillis: Long) {
        dataStore.edit { it[appliedKey(rowKey)] = editedAtMillis }
    }

    override fun lastAppliedFlow(rowKey: String): Flow<Long> =
        dataStore.data.map { it[appliedKey(rowKey)] ?: 0L }.distinctUntilChanged()

    override suspend fun record(stamp: Long) {
        dataStore.edit { prefs ->
            val recent = (cardioAckedStamps(prefs).filterNot { it == stamp } + stamp).takeLast(32)
            prefs[CARDIO_ACKED_STAMPS] = recent.joinToString(",")
            val marker = appliedKey(CardioDeltaApplier.MARKER_KEY)
            if (stamp > (prefs[marker] ?: 0L)) prefs[marker] = stamp
        }
    }

    override suspend fun claim(delta: ConsoleDelta, allowNew: Boolean): Boolean {
        var owned = false
        dataStore.edit { prefs ->
            val claims = SyncCodec.decodeConsoleQueue(prefs[CONSOLE_CLAIMS].orEmpty())
            val previous = claims.firstOrNull { it.dayId == delta.dayId && it.startedAt == delta.startedAt }
            owned = previous == delta
            if (!owned && allowNew) {
                prefs[CONSOLE_CLAIMS] = SyncCodec.encodeConsoleQueue(
                    claims.filterNot { it.dayId == delta.dayId && it.startedAt == delta.startedAt } + delta)
                owned = true
            }
        }
        return owned
    }

    override suspend fun outcome(stamp: Long): String? =
        SyncCodec.decodeConsoleOutcomes(dataStore.data.first()[CONSOLE_OUTCOMES].orEmpty())
            .firstOrNull { it.stamp == stamp }?.outcome

    override suspend fun record(stamp: Long, outcome: String) {
        require(outcome in listOf("ACCEPTED", "DUPLICATE", "REJECTED"))
        dataStore.edit { prefs ->
            val known = SyncCodec.decodeConsoleOutcomes(prefs[CONSOLE_OUTCOMES].orEmpty())
            val recorded = known.firstOrNull { it.stamp == stamp }
            if (known.takeLast(32).any { it.stamp == stamp }) {
                if (known.size > 256) prefs[CONSOLE_OUTCOMES] = SyncCodec.encodeConsoleOutcomes(known.takeLast(256))
                return@edit
            }
            // Retained terminal words never change, including outside the published window.
            // A late retry brings its original receipt back into that window.
            val outcomes = known.filterNot { it.stamp == stamp } + (recorded ?: WatchConsoleOutcome(stamp, outcome))
            prefs[CONSOLE_OUTCOMES] = SyncCodec.encodeConsoleOutcomes(outcomes.takeLast(256))
            prefs[CARDIO_ACKED_STAMPS] = (cardioAckedStamps(prefs).filterNot { it == stamp } + stamp).takeLast(32).joinToString(",")
            val marker = appliedKey(CardioDeltaApplier.MARKER_KEY)
            if (stamp > (prefs[marker] ?: 0L)) prefs[marker] = stamp
            prefs[CONSOLE_CLAIMS] = SyncCodec.encodeConsoleQueue(
                SyncCodec.decodeConsoleQueue(prefs[CONSOLE_CLAIMS].orEmpty()).filterNot { it.stamp == stamp })
        }
    }

    override val acksFlow: Flow<CardioAcks> = dataStore.data.map { prefs ->
        CardioAcks(prefs[appliedKey(CardioDeltaApplier.MARKER_KEY)] ?: 0L, cardioAckedStamps(prefs),
            SyncCodec.decodeConsoleOutcomes(prefs[CONSOLE_OUTCOMES].orEmpty()).takeLast(32))
    }.distinctUntilChanged()

    /** A missing or unreadable list stands in as the highest processed stamp alone:
     *  an empty list beside a non-zero max would send a new watch back to the max
     *  rule, which retires a lost earlier stamp. */
    private fun cardioAckedStamps(prefs: Preferences): List<Long> {
        val highest = prefs[appliedKey(CardioDeltaApplier.MARKER_KEY)] ?: 0L
        val fallback = if (highest > 0L) listOf(highest) else emptyList()
        val stored = prefs[CARDIO_ACKED_STAMPS] ?: return fallback
        return stored.split(',').map { it.toLongOrNull() ?: return fallback }
    }

    override suspend fun recordProcessedEdit(stamp: Long) {
        dataStore.edit { prefs ->
            // A known stamp keeps its place: moving it would change the published list on every
            // replay, and each new snapshot would trigger another resend.
            val known = processedEditStamps(prefs)
            if (stamp in known) return@edit
            prefs[PROCESSED_EDIT_STAMPS] = (known + stamp).takeLast(32).joinToString(",")
        }
    }

    override val processedEditsFlow: Flow<List<Long>> = dataStore.data.map { prefs ->
        processedEditStamps(prefs)
    }.distinctUntilChanged()

    private fun processedEditStamps(prefs: Preferences): List<Long> {
        val stored = prefs[PROCESSED_EDIT_STAMPS] ?: return emptyList()
        return stored.split(',').map { it.toLongOrNull() ?: return emptyList() }
    }

    override val continuityFlow: Flow<WatchContinuity> = dataStore.data.map { prefs ->
        WatchContinuity(
            lastContactMillis = prefs[LAST_CONTACT] ?: 0L,
            syncingChanges = prefs[SYNCING_CHANGES] ?: 0,
        )
    }.distinctUntilChanged()

    override val remoteTickFlow: Flow<RemoteTick?> = dataStore.data.map { prefs ->
        val dayId = prefs[REMOTE_TICK_DAY] ?: return@map null
        RemoteTick(
            dayId = dayId,
            programExerciseId = prefs[REMOTE_TICK_EXERCISE] ?: return@map null,
            setIndex = prefs[REMOTE_TICK_INDEX] ?: return@map null,
            eventId = prefs[REMOTE_TICK_EVENT] ?: return@map null,
        )
    }.distinctUntilChanged()

    suspend fun beginIncomingChange() {
        dataStore.edit { prefs ->
            prefs[LAST_CONTACT] = nowMillis()
            prefs[SYNCING_CHANGES] = (prefs[SYNCING_CHANGES] ?: 0) + 1
        }
    }

    suspend fun finishIncomingChange(remoteTick: RemoteTick?) {
        dataStore.edit { prefs ->
            prefs[LAST_CONTACT] = nowMillis()
            prefs[SYNCING_CHANGES] = ((prefs[SYNCING_CHANGES] ?: 1) - 1).coerceAtLeast(0)
            remoteTick?.let {
                prefs[REMOTE_TICK_DAY] = it.dayId
                prefs[REMOTE_TICK_EXERCISE] = it.programExerciseId
                prefs[REMOTE_TICK_INDEX] = it.setIndex
                prefs[REMOTE_TICK_EVENT] = (prefs[REMOTE_TICK_EVENT] ?: 0L) + 1
            }
        }
    }

    private fun appliedKey(rowKey: String) = longPreferencesKey("$APPLIED_PREFIX$rowKey")

    private companion object {
        val REVISION = longPreferencesKey("snapshot_revision")
        val EPOCH = longPreferencesKey("snapshot_epoch")
        const val APPLIED_PREFIX = "applied:"
        val PROCESSED_EDIT_STAMPS = stringPreferencesKey("processed_edit_stamps")
        val CONSOLE_OUTCOMES = stringPreferencesKey("console_outcomes")
        val CONSOLE_CLAIMS = stringPreferencesKey("console_claims")
        val CARDIO_ACKED_STAMPS = stringPreferencesKey("cardio_acked_stamps")
        val LAST_CONTACT = longPreferencesKey("last_watch_contact")
        val SYNCING_CHANGES = intPreferencesKey("syncing_changes")
        val REMOTE_TICK_DAY = stringPreferencesKey("remote_tick_day")
        val REMOTE_TICK_EXERCISE = longPreferencesKey("remote_tick_exercise")
        val REMOTE_TICK_INDEX = intPreferencesKey("remote_tick_index")
        val REMOTE_TICK_EVENT = longPreferencesKey("remote_tick_event")
    }
}

/** One publish's place in the sequence: which generation, and where in it. */
data class SnapshotStamp(val epoch: Long, val revision: Long)
data class WatchContinuity(val lastContactMillis: Long = 0L, val syncingChanges: Int = 0)
data class RemoteTick(val dayId: String, val programExerciseId: Long, val setIndex: Int, val eventId: Long = 0L)

interface WatchContinuitySource {
    val continuityFlow: Flow<WatchContinuity>
    val remoteTickFlow: Flow<RemoteTick?>

    object None : WatchContinuitySource {
        override val continuityFlow = kotlinx.coroutines.flow.flowOf(WatchContinuity())
        override val remoteTickFlow = kotlinx.coroutines.flow.flowOf<RemoteTick?>(null)
    }
}
