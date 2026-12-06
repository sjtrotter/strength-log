package cloud.trotter.log.strength.sync

import kotlinx.coroutines.flow.Flow
import cloud.trotter.log.strength.domain.sync.ConsoleDelta
import cloud.trotter.log.strength.domain.sync.WatchConsoleOutcome

/** Durable processed wrist cardio stamps, including duplicate and invalid outcomes. */
interface CardioAckLog {
    suspend fun record(stamp: Long)

    /** Both acknowledgements, read from one stored state. */
    val acksFlow: Flow<CardioAcks>
}

/** The highest processed stamp (for older watches) and the most recent processed
 *  stamps, newest last, at most 32. One value so a new highest stamp never
 *  publishes beside a list that does not yet hold it. */
data class CardioAcks(
    val highest: Long = 0L, val recent: List<Long> = emptyList(),
    val consoleOutcomes: List<WatchConsoleOutcome> = emptyList(),
)

/** Console receipts share the cardio ack state, with a write-ahead identity for crash recovery. */
interface ConsoleAckLog : CardioAckLog {
    suspend fun outcome(stamp: Long): String?

    suspend fun record(stamp: Long, outcome: String)

    /** True only for the identical entry that claimed a previously absent run. */
    suspend fun claim(delta: ConsoleDelta, allowNew: Boolean): Boolean
}
