package cloud.trotter.log.strength.wear.ui.console

import cloud.trotter.log.strength.domain.model.sessionMetres
import cloud.trotter.log.strength.domain.sync.ConsoleDelta
import cloud.trotter.log.strength.domain.sync.SyncCodec
import cloud.trotter.log.strength.domain.sync.WatchSnapshot
import java.time.Instant
import java.time.ZoneId

/** Receipt outlives rotation of the suggested day until its outcome has been displayed. */
data class ConsoleReceipt(val delta: ConsoleDelta, val unit: String, val outcome: String? = null, val seen: Boolean = false) {
    val metres: Int? get() = sessionMetres(delta.sets.map { it.toDomain() }, delta.console.toDomain())
    fun encode(): String = encodeConsoleState {
        writeInt(1); writeUTF(SyncCodec.encodeConsoleQueue(listOf(delta))); writeUTF(unit)
        writeUTF(outcome.orEmpty()); writeBoolean(seen)
    }
    fun isCurrentVisit(nowMillis: Long): Boolean {
        val zone = ZoneId.systemDefault()
        return Instant.ofEpochMilli(delta.completedAt).atZone(zone).toLocalDate() ==
            Instant.ofEpochMilli(nowMillis).atZone(zone).toLocalDate()
    }
    // Unanswered saves expire with the visit; unseen outcomes get a foreground turn even after midnight.
    fun shouldRetain(nowMillis: Long): Boolean = isCurrentVisit(nowMillis) || (outcome != null && !seen)

    /** Durable reconciliation; an unanswered receipt can wait behind another visit's face. */
    fun reconcile(snapshot: WatchSnapshot, nowMillis: Long = System.currentTimeMillis()): ConsoleReceipt? {
        val reconciled = copy(outcome = snapshot.consoleOutcomes.lastOrNull { it.stamp == delta.stamp }?.outcome ?: outcome)
        if (!reconciled.shouldRetain(nowMillis)) return null
        if (reconciled.outcome == null && delta.stamp !in snapshot.cardioAckedStamps) return reconciled
        if (snapshot.planId != delta.planId) return null
        if (seen && snapshot.suggestedDayId != delta.dayId) return null
        if (reconciled.outcome == null && snapshot.day.dayId != delta.dayId) return null
        return reconciled
    }

    fun visibleAgainst(snapshot: WatchSnapshot, nowMillis: Long = System.currentTimeMillis()): ConsoleReceipt? =
        reconcile(snapshot, nowMillis)?.takeIf {
            snapshot.planId == delta.planId && (it.outcome != null || snapshot.day.dayId == delta.dayId)
        }
    companion object {
        fun decode(text: String): ConsoleReceipt = decodeConsoleState(text) {
            require(readInt() == 1)
            ConsoleReceipt(SyncCodec.decodeConsoleQueue(readUTF()).single(), readUTF(), readUTF().ifEmpty { null }, readBoolean())
        }
    }
}

data class ConsoleLocalState(val draft: ConsoleDraft? = null, val receipt: ConsoleReceipt? = null)
