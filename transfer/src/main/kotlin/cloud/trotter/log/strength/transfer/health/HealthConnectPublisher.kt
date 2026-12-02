package cloud.trotter.log.strength.transfer.health

import cloud.trotter.log.strength.domain.diag.DiagLog
import androidx.health.connect.client.HealthConnectClient
import androidx.health.connect.client.records.Record
import androidx.health.connect.client.records.ActiveCaloriesBurnedRecord
import androidx.health.connect.client.records.ExerciseSessionRecord
import cloud.trotter.log.strength.data.HistoryRepository
import java.time.ZoneId
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/**
 * Writes completed sessions to Health Connect (docs/briefs/m4-transfer.md,
 * "#17 Health Connect"). [publish] — the D7 completion trigger — is silent on
 * every failure path so the feature degrades invisibly (A3): if the provider
 * is absent, the write permission was never granted, the session has no sets,
 * or the insert itself throws, it returns without surfacing anything.
 * [publishAll] runs the same per-session path but reports whether every
 * session made it, because its caller has to decide whether the one-shot
 * backfill may be marked done.
 *
 * The pure session → record mapping is [SessionRecordMapper] (exercise) and
 * [CaloriesRecordMapper] (calories); this class only adds the availability
 * check, the permission gates, and the swallow-and-log. The calorie record
 * rides alongside the exercise record in the same [insertRecords][
 * androidx.health.connect.client.HealthConnectClient.insertRecords] call when
 * both its own permission is granted and [CaloriesRecordMapper] doesn't
 * refuse the session (no real start, an insane duration, or no recorded
 * bodyweight) — the exercise record is written either way.
 *
 * A backfill inserts one session per call rather than batching the whole
 * history into one request: the records are then identical to what live
 * publishing writes, and one unmappable session can't take the rest of the
 * history down with it.
 */
class HealthConnectPublisher(
    private val clientProvider: HealthConnectClientProvider,
    private val repository: HistoryRepository,
    private val zone: ZoneId = ZoneId.systemDefault(),
    private val diag: DiagLog = DiagLog.None,
) : SessionPublisher {

    private val cardioPublicationMutex = Mutex()

    override suspend fun publish(sessionId: Long) {
        publishAll(listOf(sessionId))
    }

    override suspend fun replace(sessionId: Long) {
        withExerciseClient { client, granted ->
            deleteRecords(client, sessionId, granted)
            publishSession(client, sessionId, HealthConnectPermissions.WRITE_CALORIES in granted)
        }
    }

    override suspend fun delete(sessionId: Long) {
        withExerciseClient { client, granted -> deleteRecords(client, sessionId, granted) }
    }

    override suspend fun publishCardio(cardioSessionId: Long): Boolean =
        publishAllCardio(listOf(cardioSessionId))

    override suspend fun replaceCardio(cardioSessionId: Long) {
        cardioPublicationMutex.withLock {
            withExerciseClient { client ->
                try {
                    val session = repository.cardioSession(cardioSessionId) ?: return@withExerciseClient true
                    val record = CardioRecordMapper.toExerciseSession(session, zone)
                    client.deleteRecords(
                        ExerciseSessionRecord::class,
                        recordIdsList = emptyList(),
                        clientRecordIdsList = listOf(CardioRecordMapper.clientRecordId(cardioSessionId)),
                    )
                    if (record != null) client.insertRecords(listOf(record))
                    true
                } catch (t: Throwable) {
                    diag.error("health.replace_cardio", t)
                    false
                }
            }
        }
    }

    override suspend fun publishAllCardio(cardioSessionIds: List<Long>): Boolean = cardioPublicationMutex.withLock {
        withExerciseClient { client ->
            var allPublished = true
            for (id in cardioSessionIds) {
                try {
                    repository.cardioSession(id)?.let { session ->
                        CardioRecordMapper.toExerciseSession(session, zone)?.let { client.insertRecords(listOf(it)) }
                    }
                } catch (t: Throwable) {
                    diag.error("health.publish_cardio", t)
                    allPublished = false
                }
            }
            allPublished
        }.also { diag.log("hc_publish_cardio", "count" to cardioSessionIds.size, "outcome" to it) }
    }

    override suspend fun publishAll(sessionIds: List<Long>): Boolean {
        return withExerciseClient { client, granted ->
            val withCalories = HealthConnectPermissions.WRITE_CALORIES in granted
            var allPublished = true
            for (sessionId in sessionIds) {
                if (!publishSession(client, sessionId, withCalories)) allPublished = false
            }
            allPublished
        }.also { diag.log("hc_publish_all", "count" to sessionIds.size, "outcome" to it) }
    }

    private suspend fun withExerciseClient(block: suspend (HealthConnectClient, Set<String>) -> Boolean): Boolean {
        val client = try {
            clientProvider.get()
        } catch (t: Throwable) {
            diag.error("health.client", t)
            null
        } ?: run {
            diag.log("hc_write", "gate" to "unavailable")
            return false
        }

        // Read the grant on every publish: it is per-package and the user can
        // revoke it in the Health Connect app at any time.
        val granted = try {
            client.permissionController.getGrantedPermissions()
        } catch (t: Throwable) {
            diag.error("health.permissions", t)
            diag.log("hc_write", "gate" to "no_permission")
            return false
        }
        if (HealthConnectPermissions.WRITE_EXERCISE !in granted) {
            diag.log("hc_write", "gate" to "no_permission")
            return false
        }
        diag.log("hc_write", "gate" to "ok")
        return block(client, granted)
    }

    private suspend fun withExerciseClient(block: suspend (HealthConnectClient) -> Boolean): Boolean =
        withExerciseClient { client, _ -> block(client) }

    private suspend fun deleteRecords(
        client: HealthConnectClient,
        sessionId: Long,
        granted: Set<String>,
    ): Boolean = try {
        client.deleteRecords(
            ExerciseSessionRecord::class,
            recordIdsList = emptyList(),
            clientRecordIdsList = listOf(SessionRecordMapper.clientRecordId(sessionId)),
        )
        if (HealthConnectPermissions.WRITE_CALORIES in granted) {
            client.deleteRecords(
                ActiveCaloriesBurnedRecord::class,
                recordIdsList = emptyList(),
                clientRecordIdsList = listOf(CaloriesRecordMapper.clientRecordId(sessionId)),
            )
        }
        diag.log("hc_write", "session" to sessionId, "event" to "delete", "outcome" to "ok")
        true
    } catch (t: Throwable) {
        diag.error("health.delete", t)
        diag.log("hc_write", "session" to sessionId, "event" to "delete", "outcome" to "failed")
        false
    }

    /**
     * True when [sessionId] was written **or** had nothing to write — a session
     * that no longer exists, or one with nothing checked off, represents no
     * performed work and must never land in the user's shared health record as
     * an all-zero entry. Only a provider refusal returns false, so a history
     * containing such a session can still complete a backfill.
     */
    private suspend fun publishSession(
        client: HealthConnectClient,
        sessionId: Long,
        withCalories: Boolean,
    ): Boolean = try {
        val session = repository.session(sessionId)
        val sets = if (session == null) emptyList() else repository.sessionSets(sessionId)
        if (session != null && sets.any { it.done }) {
            val records = mutableListOf<Record>(SessionRecordMapper.toExerciseSession(session, sets, zone))
            if (withCalories) {
                CaloriesRecordMapper.toActiveCalories(session, zone)?.let { records += it }
            }
            client.insertRecords(records)
        }
        diag.log("hc_write", "session" to sessionId, "outcome" to if (session != null && sets.any { it.done }) "written" else "empty")
        true
    } catch (t: Throwable) {
        // Degrade invisibly (A3): a workout the user already completed and
        // saved locally must never fail because of an optional export.
        diag.error("health.publish", t)
        diag.log("hc_write", "session" to sessionId, "outcome" to "failed")
        false
    }
}
