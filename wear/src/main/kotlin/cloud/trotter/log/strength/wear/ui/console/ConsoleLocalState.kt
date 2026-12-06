package cloud.trotter.log.strength.wear.ui.console

import cloud.trotter.log.strength.domain.model.sessionMetres
import cloud.trotter.log.strength.domain.sync.ConsoleDelta
import cloud.trotter.log.strength.domain.sync.SyncCodec
import cloud.trotter.log.strength.domain.sync.WatchSnapshot

/** Receipt outlives rotation of the suggested day until its outcome has been displayed. */
data class ConsoleReceipt(val delta: ConsoleDelta, val unit: String, val outcome: String? = null, val seen: Boolean = false) {
    val metres: Int? get() = sessionMetres(delta.sets.map { it.toDomain() }, delta.console.toDomain())
    fun encode(): String = encodeConsoleState {
        writeInt(1); writeUTF(SyncCodec.encodeConsoleQueue(listOf(delta))); writeUTF(unit)
        writeUTF(outcome.orEmpty()); writeBoolean(seen)
    }
    fun reconcile(snapshot: WatchSnapshot): ConsoleReceipt? {
        if (snapshot.planId != delta.planId) return null
        if (seen && snapshot.suggestedDayId != delta.dayId) return null
        return copy(outcome = snapshot.consoleOutcomes.lastOrNull { it.stamp == delta.stamp }?.outcome ?: outcome)
    }
    companion object {
        fun decode(text: String): ConsoleReceipt = decodeConsoleState(text) {
            require(readInt() == 1)
            ConsoleReceipt(SyncCodec.decodeConsoleQueue(readUTF()).single(), readUTF(), readUTF().ifEmpty { null }, readBoolean())
        }
    }
}

data class ConsoleLocalState(val draft: ConsoleDraft? = null, val receipt: ConsoleReceipt? = null)
