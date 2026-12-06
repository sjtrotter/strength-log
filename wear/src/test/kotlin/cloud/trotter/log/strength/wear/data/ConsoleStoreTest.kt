package cloud.trotter.log.strength.wear.data

import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.*
import cloud.trotter.log.strength.domain.sync.WatchConsoleOutcome
import cloud.trotter.log.strength.wear.ui.console.*
import java.io.File
import java.time.Instant
import java.time.ZoneId
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.*
import kotlinx.coroutines.test.runTest
import kotlin.test.*

class ConsoleStoreTest {
    private var nowMillis = 1_800_000_000_000L
    private val scope = CoroutineScope(Dispatchers.IO + SupervisorJob())
    private val stateFile = File.createTempFile("console-store", ".preferences_pb").also { it.delete() }
    private val disk = PreferenceDataStoreFactory.create(scope = scope) { stateFile }
    private val restoredScope = CoroutineScope(Dispatchers.IO + SupervisorJob())
    private suspend fun restoredStore(): PendingEditStore {
        scope.coroutineContext.job.cancelAndJoin()
        return PendingEditStore(PreferenceDataStoreFactory.create(scope = restoredScope) { stateFile }) { nowMillis }
    }
    private var edits = 0
    private var failBeforeEdit = false
    private val controlled = object : DataStore<Preferences> {
        override val data = disk.data
        override suspend fun updateData(transform: suspend (t: Preferences) -> Preferences): Preferences {
            edits++
            if (failBeforeEdit) throw CancellationException("process died before commit")
            return disk.updateData(transform)
        }
    }
    private val store = PendingEditStore(controlled) { nowMillis }
    @AfterTest fun close() { scope.cancel(); restoredScope.cancel() }

    @Test fun `Save writes queue clears draft and writes receipt in exactly one edit`() = runTest {
        val draft = savableConsoleDraft()
        store.writeConsoleDraft(draft)
        val before = edits
        val delta = draft.delta(1_800_000_000_000)
        val receipt = store.saveConsole(delta)
        assertEquals(before + 1, edits)
        val state = store.consoleStateFlow().first()
        assertNull(state.draft)
        assertEquals(receipt, state.receipt)
        assertEquals(listOf(delta), store.allConsole())
        assertEquals(1, store.countFlow().first())
        val restored = restoredStore()
        assertNull(restored.consoleStateFlow().first().draft)
        assertEquals(listOf(delta), restored.allConsole())
        // Even a stale Activity replay cannot stamp another session after death.
        assertEquals(receipt, restored.saveConsole(delta.copy(stamp = delta.stamp + 1)))
        assertEquals(listOf(delta), restored.allConsole())
        restored.writeConsoleDraft(draft)
        assertNull(restored.consoleStateFlow().first().draft)
    }
    @Test fun `death before the edit retains the draft and queues nothing`() = runTest {
        val draft = savableConsoleDraft()
        store.writeConsoleDraft(draft)
        failBeforeEdit = true
        assertFailsWith<CancellationException> { store.saveConsole(draft.delta(1_800_000_000_000)) }
        val restored = restoredStore()
        assertEquals(draft, restored.consoleStateFlow().first().draft)
        assertTrue(restored.allConsole().isEmpty())
        assertNull(restored.consoleStateFlow().first().receipt)
    }
    @Test fun `draft drops on plan or day change while receipt waits for a displayed outcome`() = runTest {
        val snapshot = consoleSnapshot()
        store.writeConsoleDraft(savableConsoleDraft())
        store.reconcileAgainst(snapshot.copy(planId = 2))
        assertNull(store.consoleStateFlow().first().draft)
        store.writeConsoleDraft(savableConsoleDraft())
        store.reconcileAgainst(snapshot.copy(day = snapshot.day.copy(dayId = "B")))
        assertNull(store.consoleStateFlow().first().draft)
        store.writeConsoleDraft(savableConsoleDraft())
        val delta = consoleDelta()
        store.saveConsole(delta)
        val next = snapshot.copy(suggestedDayId = "B", day = snapshot.day.copy(dayId = "B"), consoleOutcomes = listOf(WatchConsoleOutcome(delta.stamp, "ACCEPTED")))
        store.reconcileAgainst(next)
        assertTrue(store.allConsole().isEmpty())
        assertEquals("ACCEPTED", store.consoleStateFlow().first().receipt!!.outcome)
        assertFalse(store.consoleStateFlow().first().receipt!!.seen)
        store.reconcileAgainst(next.copy(consoleOutcomes = emptyList()))
        assertNotNull(store.consoleStateFlow().first().receipt)
        store.markConsoleOutcomeSeen(delta.stamp, next)
        assertNull(store.consoleStateFlow().first().receipt)
    }

    @Test fun `both unseen phone outcomes survive a snapshot whose day already moved`() = runTest {
        listOf("ACCEPTED", "DUPLICATE").forEach { outcome ->
            val delta = savableConsoleDraft().delta(nowMillis)
            store.writeConsoleDraft(savableConsoleDraft())
            store.saveConsole(delta)
            val snapshot = consoleSnapshot().let { it.copy(suggestedDayId = "B", day = it.day.copy(dayId = "B"),
                consoleOutcomes = listOf(WatchConsoleOutcome(delta.stamp, outcome))) }
            store.reconcileAgainst(snapshot)
            val receipt = assertNotNull(store.consoleStateFlow().first().receipt)
            assertEquals(outcome, receipt.outcome)
            assertFalse(receipt.seen)
            repeat(3) { store.reconcileAgainst(snapshot.copy(consoleOutcomes = emptyList())) }
            assertEquals(receipt, store.consoleStateFlow().first().receipt)
            store.markConsoleOutcomeSeen(delta.stamp, snapshot)
            assertNull(store.consoleStateFlow().first().receipt)
            nowMillis++
        }
    }

    @Test fun `displayed receipt expires next local day even when the plan suggests A again`() = runTest {
        val draft = savableConsoleDraft()
        store.writeConsoleDraft(draft)
        val receipt = store.saveConsole(draft.delta(nowMillis))
        val snapshot = consoleSnapshot().copy(consoleOutcomes = listOf(WatchConsoleOutcome(receipt.delta.stamp, "ACCEPTED")))
        store.reconcileAgainst(snapshot)
        store.markConsoleOutcomeSeen(receipt.delta.stamp, snapshot)
        assertTrue(assertNotNull(store.consoleStateFlow().first().receipt).seen)
        nowMillis = Instant.ofEpochMilli(nowMillis).atZone(ZoneId.systemDefault()).plusDays(1).toInstant().toEpochMilli()
        // The UI must unblock immediately, before another snapshot or disk write.
        assertNull(store.consoleStateFlow().first().receipt?.reconcile(snapshot, nowMillis))
        store.writeConsoleDraft(draft)
        assertEquals(draft, store.consoleStateFlow().first().draft)
        val next = store.saveConsole(draft.delta(nowMillis))
        assertEquals(nowMillis, next.delta.completedAt)
        assertEquals(listOf(next.delta), store.allConsole())
    }

    @Test fun `unanswered receipt stays within its visit while the outbound delta stays queued`() = runTest {
        val draft = savableConsoleDraft()
        store.writeConsoleDraft(draft)
        val receipt = store.saveConsole(draft.delta(nowMillis))
        assertNotNull(receipt.reconcile(consoleSnapshot(), nowMillis))
        val moved = consoleSnapshot().let { it.copy(suggestedDayId = "B", day = it.day.copy(dayId = "B")) }
        assertNull(receipt.reconcile(moved, nowMillis))
        nowMillis = Instant.ofEpochMilli(nowMillis).atZone(ZoneId.systemDefault()).plusDays(1).toInstant().toEpochMilli()
        assertNull(receipt.reconcile(consoleSnapshot(), nowMillis))
        store.reconcileAgainst(consoleSnapshot())
        assertNull(store.consoleStateFlow().first().receipt)
        assertEquals(listOf(receipt.delta), store.allConsole())
        store.writeConsoleDraft(draft)
        assertEquals(draft, store.consoleStateFlow().first().draft)
    }
}
