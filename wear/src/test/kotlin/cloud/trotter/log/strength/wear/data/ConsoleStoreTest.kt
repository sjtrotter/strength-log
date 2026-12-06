package cloud.trotter.log.strength.wear.data

import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.*
import cloud.trotter.log.strength.domain.sync.WatchConsoleOutcome
import cloud.trotter.log.strength.wear.ui.DialFace
import cloud.trotter.log.strength.wear.ui.DialInputs
import cloud.trotter.log.strength.wear.ui.DialTap
import cloud.trotter.log.strength.wear.ui.SetPhase
import cloud.trotter.log.strength.wear.ui.dialUiState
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

    @Test fun `day B before its outcome retains the receipt across death then displays Logged 25 minutes`() = runTest {
        val draft = savableConsoleDraft()
        store.writeConsoleDraft(draft)
        val saved = store.saveConsole(draft.delta(nowMillis))
        val moved = consoleSnapshot().let { it.copy(suggestedDayId = "B", day = it.day.copy(dayId = "B"),
            cardioBlock = null, consoleHints = null) }
        store.reconcileAgainst(moved)
        assertEquals(saved, store.consoleStateFlow().first().receipt)
        assertEquals(listOf(saved.delta), store.allConsole())
        assertNull(saved.visibleAgainst(moved, nowMillis))

        val restored = restoredStore()
        val waiting = assertNotNull(restored.consoleStateFlow().first().receipt)
        assertEquals(saved, waiting)
        assertNull(waiting.visibleAgainst(moved, nowMillis))
        val accepted = moved.copy(consoleOutcomes = listOf(WatchConsoleOutcome(saved.delta.stamp, "ACCEPTED")))
        restored.reconcileAgainst(accepted)
        assertTrue(restored.allConsole().isEmpty())
        val receipt = assertNotNull(restored.consoleStateFlow().first().receipt?.visibleAgainst(accepted, nowMillis))
        val face = dialUiState(DialInputs(accepted, 0, SetPhase.READY, DialFace.OVERVIEW, 0, null, consoleReceipt = receipt))
        assertEquals("Logged 25:00", face.disc.lines.flatMap { it.spans }.joinToString("") { it.text })
        assertEquals(DialTap.NONE, face.tap)
        restored.markConsoleOutcomeSeen(saved.delta.stamp, accepted)
        assertNull(restored.consoleStateFlow().first().receipt)
    }

    @Test fun `an explicit processed stamp settles an unanswered receipt outside its visit`() = runTest {
        val draft = savableConsoleDraft()
        store.writeConsoleDraft(draft)
        val saved = store.saveConsole(draft.delta(nowMillis))
        val moved = consoleSnapshot().let { it.copy(suggestedDayId = "B", day = it.day.copy(dayId = "B")) }
        store.reconcileAgainst(moved.copy(cardioAckedStamps = listOf(saved.delta.stamp + 1)))
        assertEquals(saved, store.consoleStateFlow().first().receipt)
        assertEquals(listOf(saved.delta), store.allConsole())
        store.reconcileAgainst(moved.copy(cardioAckedStamps = listOf(saved.delta.stamp)))
        assertNull(store.consoleStateFlow().first().receipt)
        assertTrue(store.allConsole().isEmpty())
    }

    @Test fun `an unseen outcome saved before midnight survives restore and draft writes until acknowledged`() = runTest {
        val zone = ZoneId.systemDefault()
        nowMillis = Instant.ofEpochMilli(nowMillis).atZone(zone).toLocalDate().atTime(23, 59, 59)
            .atZone(zone).toInstant().toEpochMilli()
        val draft = savableConsoleDraft()
        store.writeConsoleDraft(draft)
        val saved = store.saveConsole(draft.delta(nowMillis))
        val snapshot = consoleSnapshot().copy(consoleOutcomes = listOf(WatchConsoleOutcome(saved.delta.stamp, "ACCEPTED")))
        store.reconcileAgainst(snapshot)
        val unseen = assertNotNull(store.consoleStateFlow().first().receipt)
        nowMillis += 2_000
        assertNotNull(unseen.visibleAgainst(snapshot, nowMillis))
        val restored = restoredStore()
        restored.reconcileAgainst(snapshot)
        restored.writeConsoleDraft(draft)
        assertNull(restored.consoleStateFlow().first().draft)
        assertEquals(unseen, restored.consoleStateFlow().first().receipt)
        assertEquals(unseen, restored.saveConsole(draft.delta(nowMillis)))
        restored.markConsoleOutcomeSeen(saved.delta.stamp, snapshot)
        assertNull(restored.consoleStateFlow().first().receipt)
        restored.writeConsoleDraft(draft)
        assertEquals(draft, restored.consoleStateFlow().first().draft)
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
        assertEquals(receipt, receipt.visibleAgainst(consoleSnapshot(), nowMillis))
        val moved = consoleSnapshot().let { it.copy(suggestedDayId = "B", day = it.day.copy(dayId = "B")) }
        store.reconcileAgainst(moved)
        assertEquals(receipt, store.consoleStateFlow().first().receipt)
        assertNull(receipt.visibleAgainst(moved, nowMillis))
        val foreign = moved.copy(planId = 2)
        store.reconcileAgainst(foreign)
        assertEquals(receipt, store.consoleStateFlow().first().receipt)
        assertNull(receipt.visibleAgainst(foreign, nowMillis))
        nowMillis = Instant.ofEpochMilli(nowMillis).atZone(ZoneId.systemDefault()).plusDays(1).toInstant().toEpochMilli()
        assertNull(receipt.reconcile(consoleSnapshot(), nowMillis))
        store.reconcileAgainst(consoleSnapshot())
        assertNull(store.consoleStateFlow().first().receipt)
        assertEquals(listOf(receipt.delta), store.allConsole())
        store.writeConsoleDraft(draft)
        assertEquals(draft, store.consoleStateFlow().first().draft)
    }
}
