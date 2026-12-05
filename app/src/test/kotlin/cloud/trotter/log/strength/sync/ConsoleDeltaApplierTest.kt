package cloud.trotter.log.strength.sync

import android.content.Context
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import cloud.trotter.log.strength.data.TrackerRepository
import cloud.trotter.log.strength.data.db.StrengthDatabase
import cloud.trotter.log.strength.data.db.entity.CardioSessionEntity
import cloud.trotter.log.strength.data.prefs.SettingsStore
import cloud.trotter.log.strength.data.serialization.ConsoleReadoutJson
import cloud.trotter.log.strength.diag.RecordingDiagLog
import cloud.trotter.log.strength.domain.model.*
import cloud.trotter.log.strength.domain.progression.CardioEffort
import cloud.trotter.log.strength.domain.sync.*
import cloud.trotter.log.strength.transfer.health.SessionPublisher
import java.io.File
import java.io.IOException
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import org.junit.*
import org.junit.Assert.*
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class ConsoleDeltaApplierTest {
    private lateinit var db: StrengthDatabase
    private lateinit var repo: TrackerRepository
    private lateinit var scope: CoroutineScope
    private lateinit var storeFile: File
    private lateinit var store: WearSyncStore
    private lateinit var dataStore: androidx.datastore.core.DataStore<androidx.datastore.preferences.core.Preferences>
    private val diagnostics = RecordingDiagLog()
    private val published = mutableListOf<Long>()
    private val publisher = object : SessionPublisher by SessionPublisher.NoOp {
        override suspend fun publishCardio(cardioSessionId: Long): Boolean { published += cardioSessionId; return true }
    }
    private val spec = WatchCardioSetSpec("WORK", "TIME", 60)
    private fun delta(stamp: Long = 61_000, start: Long = 1000) = ConsoleDelta(stamp = stamp, planId = null, dayId = "A",
        block = WatchCardioBlock("TREADMILL_RUN", listOf(spec)), startedAt = start, completedAt = start + 60_000,
        seconds = 60, hard = false, label = "Treadmill run", stepsCompleted = 1,
        sets = listOf(WatchCardioSetResult(spec, "FINISHED", 60, 100, "MANUAL", 100, 60, "TYPED")),
        effort = "GOOD", console = WatchConsoleReadout(numbers = listOf(WatchNumber("SPEED", 6000.0))), finishesDay = false)
    private fun applier(log: ConsoleAckLog = store) = ConsoleDeltaApplier(repo, log, publisher, diagnostics)

    @Before fun setUp() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        db = Room.inMemoryDatabaseBuilder(context, StrengthDatabase::class.java).allowMainThreadQueries().build()
        storeFile = File.createTempFile("console-applier", ".preferences_pb")
        openStore()
    }
    private fun openStore() {
        scope = CoroutineScope(Dispatchers.IO + Job())
        dataStore = PreferenceDataStoreFactory.create(scope = scope) { storeFile }
        store = WearSyncStore(dataStore)
        repo = TrackerRepository(db, db.programDao(), db.sessionDao(), db.customExerciseDao(), SettingsStore(dataStore))
    }
    @After fun tearDown() { scope.cancel(); db.close() }

    private suspend fun plan(): Long {
        repo.replaceProgram(Program(listOf("A", "B", "C").map {
            ProgramDay(it, "Machine $it", "", emptyList(), cardioBlock = delta().block.toDomain())
        }))
        return requireNotNull(repo.plans.selectedPlanIdFlow.first())
    }

    @Test fun `accepted delta stores effort planned readings and one diagnostic after commit`() = runTest {
        val event = delta()
        assertEquals(ConsoleDeltaApplier.Outcome.ACCEPTED, applier().apply(event))
        val session = repo.history.cardioSessionsFlow.first().single()
        assertEquals("GOOD", session.effort)
        assertTrue(ConsoleReadoutJson.decode(requireNotNull(session.consoleJson)).planned)
        assertEquals(event.sets.map { it.toDomain() }, repo.history.cardioSetsFor(session.id))
        assertEquals(listOf(session.id), published)
        assertEquals(listOf(WatchConsoleOutcome(event.stamp, "ACCEPTED")), store.acksFlow.first().consoleOutcomes)
        val log = diagnostics.events.single { it.kind == "console_log" }
        assertEquals(mapOf("source" to "watch", "outcome" to "ACCEPTED", "reason" to "INSERTED"), log.fields)
    }

    @Test fun `identical bytes twice insert publish and advance once without overwriting acceptance`() = runTest {
        val plan = plan()
        val bytes = SyncCodec.encodeConsole(delta().copy(planId = plan, finishesDay = true))
        val applier = applier()
        assertEquals(ConsoleDeltaApplier.Outcome.ACCEPTED, applier.apply(SyncCodec.decodeConsole(bytes)))
        db.planDao().updateSuggestedDay(plan, "C")
        assertEquals(ConsoleDeltaApplier.Outcome.ACCEPTED, applier.apply(SyncCodec.decodeConsole(bytes)))
        assertEquals(1, repo.history.cardioSessionsFlow.first().size)
        assertEquals("C", db.planDao().plan(plan)?.suggestedDayId)
        assertEquals(1, published.size)
        assertEquals(listOf(WatchConsoleOutcome(61_000, "ACCEPTED")), store.acksFlow.first().consoleOutcomes)
        assertEquals(2, diagnostics.events.count { it.kind == "console_log" })
    }

    @Test fun `competing stamp for the same startedAt is duplicate with its own outcome`() = runTest {
        applier().apply(delta())
        assertEquals(ConsoleDeltaApplier.Outcome.DUPLICATE, applier().apply(delta(stamp = 61_001)))
        assertEquals(listOf("ACCEPTED", "DUPLICATE"), store.acksFlow.first().consoleOutcomes.map { it.outcome })
        assertEquals(1, repo.history.cardioSessionsFlow.first().size)
    }

    @Test fun `phone visit wins even when the watch has a different startedAt`() = runTest {
        val plan = plan()
        val phone = delta().copy(planId = plan)
        repo.logCardioSession(CardioSessionEntity(dayId = "A", mode = "TREADMILL", hard = false, label = phone.label,
            startedAt = phone.startedAt, completedAt = phone.completedAt, seconds = 60, stepsCompleted = 1,
            planId = plan, activity = "TREADMILL_RUN", effort = "EASY",
            consoleJson = ConsoleReadoutJson.encode(ConsoleReadout(planned = true))), phone.sets.map { it.toDomain() }, finishDay = true)
        assertEquals(ConsoleDeltaApplier.Outcome.DUPLICATE,
            applier().apply(delta(stamp = 181_000, start = 121_000).copy(planId = plan, finishesDay = true)))
        assertEquals(1, repo.history.cardioSessionsFlow.first().size)
        assertEquals("B", db.planDao().plan(plan)?.suggestedDayId)
        assertTrue(published.isEmpty())
    }

    @Test fun `crash between Room commit and outcome recovers identical entry as accepted`() = runTest {
        val plan = plan()
        val event = delta().copy(planId = plan, finishesDay = true)
        val crash = object : ConsoleAckLog by store {
            override suspend fun record(stamp: Long, outcome: String) { throw IOException("simulated death") }
        }
        try { applier(crash).apply(event); fail("expected simulated death") } catch (_: IOException) { }
        assertEquals(1, repo.history.cardioSessionsFlow.first().size)
        assertTrue(store.acksFlow.first().consoleOutcomes.isEmpty())
        assertEquals("B", db.planDao().plan(plan)?.suggestedDayId)
        db.planDao().updateSuggestedDay(plan, "C")
        // Reopen the preferences file with a fresh scope, as after process death.
        scope.coroutineContext.job.cancelAndJoin()
        openStore()
        assertEquals(ConsoleDeltaApplier.Outcome.ACCEPTED, applier().apply(SyncCodec.decodeConsole(SyncCodec.encodeConsole(event))))
        assertEquals(listOf(WatchConsoleOutcome(event.stamp, "ACCEPTED")), store.acksFlow.first().consoleOutcomes)
        assertEquals("RECOVERED", diagnostics.events.last { it.kind == "console_log" }.fields["reason"])
        assertEquals(1, repo.history.cardioSessionsFlow.first().size)
        assertEquals("C", db.planDao().plan(plan)?.suggestedDayId)
        assertEquals(1, published.size)
    }

    @Test fun `crash recovery accepts original delta after effort is edited in History`() = runTest {
        val event = delta()
        val crash = object : ConsoleAckLog by store {
            override suspend fun record(stamp: Long, outcome: String) { throw IOException("simulated death") }
        }
        try { applier(crash).apply(event); fail("expected simulated death") } catch (_: IOException) { }
        val id = repo.history.cardioSessionsFlow.first().single().id
        assertNull(store.outcome(event.stamp))
        scope.coroutineContext.job.cancelAndJoin()
        openStore()
        repo.setCardioEffort(id, CardioEffort.HARD)
        assertEquals("HARD", repo.history.cardioSession(id)?.effort)

        assertEquals(ConsoleDeltaApplier.Outcome.ACCEPTED,
            applier().apply(SyncCodec.decodeConsole(SyncCodec.encodeConsole(event))))
        assertEquals("ACCEPTED", store.outcome(event.stamp))
        assertEquals("RECOVERED", diagnostics.events.last { it.kind == "console_log" }.fields["reason"])
        assertEquals(listOf(id), repo.history.cardioSessionsFlow.first().map { it.id })
        assertEquals("HARD", repo.history.cardioSession(id)?.effort)
        assertEquals(listOf(id), published)
    }

    @Test fun `pending claim refuses a changed payload even if it matches edited History`() = runTest {
        val event = delta()
        val crash = object : ConsoleAckLog by store {
            override suspend fun record(stamp: Long, outcome: String) { throw IOException("simulated death") }
        }
        try { applier(crash).apply(event); fail("expected simulated death") } catch (_: IOException) { }
        val id = repo.history.cardioSessionsFlow.first().single().id
        repo.setCardioEffort(id, CardioEffort.HARD)
        assertEquals(ConsoleDeltaApplier.Outcome.DUPLICATE, applier().apply(event.copy(effort = "HARD")))
        assertTrue(published.isEmpty())
    }

    private suspend fun rejected(event: ConsoleDelta) {
        assertEquals(ConsoleDeltaApplier.Outcome.REJECTED, applier().apply(event))
        assertTrue(repo.history.cardioSessionsFlow.first().isEmpty())
        assertEquals(WatchConsoleOutcome(event.stamp, "REJECTED"), store.acksFlow.first().consoleOutcomes.last())
        assertTrue(event.stamp in store.acksFlow.first().recent)
        assertTrue(published.isEmpty())
        assertEquals(1, diagnostics.events.count { it.kind == "error" })
        assertEquals(1, diagnostics.events.count { it.kind == "console_log" })
    }
    @Test fun `unknown set enum is rejected under SETS`() = runTest {
        rejected(delta().let { it.copy(sets = it.sets.map { set -> set.copy(status = "UNKNOWN") }) })
        assertEquals("SETS", diagnostics.events.single { it.kind == "console_log" }.fields["reason"])
    }
    @Test fun `unknown prescription enum is rejected under SETS`() = runTest {
        val unknown = spec.copy(role = "UNKNOWN")
        rejected(delta().let { it.copy(block = it.block.copy(sets = listOf(unknown)),
            sets = it.sets.map { set -> set.copy(spec = unknown) }) })
        assertEquals("SETS", diagnostics.events.single { it.kind == "console_log" }.fields["reason"])
    }
    @Test fun `unknown console number enum is rejected under READOUT`() = runTest {
        rejected(delta().copy(console = WatchConsoleReadout(numbers = listOf(WatchNumber("UNKNOWN", 1.0)))))
        assertEquals("READOUT", diagnostics.events.single { it.kind == "console_log" }.fields["reason"])
    }
    @Test fun `missing effort is rejected`() = runTest { rejected(delta().copy(effort = "")) }
    @Test fun `GPS distance source is rejected`() = runTest {
        rejected(delta().let { it.copy(sets = it.sets.map { set -> set.copy(distanceSource = "GPS") }) })
    }
    @Test fun `mismatched set prescription is rejected`() = runTest {
        rejected(delta().let { it.copy(sets = it.sets.map { set -> set.copy(spec = spec.copy(endValue = 120)) }) })
    }
    @Test fun `reading after elapsed is rejected`() = runTest {
        rejected(delta().let { it.copy(sets = it.sets.map { set -> set.copy(secondsAtEnd = 61) }) })
    }
    @Test fun `stair payload with a measured set distance is rejected instead of retrying repository failure`() = runTest {
        rejected(delta().copy(block = WatchCardioBlock("STAIR_CLIMBER", listOf(spec))))
    }
    @Test fun `console distance refused by repository complete set distances is rejected`() = runTest {
        rejected(delta().copy(console = WatchConsoleReadout(totalMetres = 100)))
    }
    @Test fun `stair console total is rejected at the activity boundary`() = runTest {
        rejected(delta().copy(block = WatchCardioBlock("STAIR_CLIMBER", listOf(spec)),
            sets = listOf(WatchCardioSetResult(spec, "FINISHED", 60)), console = WatchConsoleReadout(totalMetres = 100)))
    }
    @Test fun `recorded rejected outcome survives a different payload with the same stamp`() = runTest {
        rejected(delta().copy(effort = ""))
        assertEquals(ConsoleDeltaApplier.Outcome.REJECTED, applier().apply(delta()))
        assertTrue(repo.history.cardioSessionsFlow.first().isEmpty())
        store.record(delta().stamp, "ACCEPTED")
        assertEquals("REJECTED", store.acksFlow.first().consoleOutcomes.single().outcome)
    }
    @Test fun `outcomes retain processing order and last 32 without overwriting known outcomes`() = runTest {
        for (stamp in 40L downTo 1L) store.record(stamp, "REJECTED")
        store.record(10, "ACCEPTED")
        val state = store.acksFlow.first()
        assertEquals((32L downTo 1L).toList(), state.consoleOutcomes.map { it.stamp })
        assertTrue(state.consoleOutcomes.all { it.outcome == "REJECTED" })
        assertEquals(40L, state.highest)
        assertEquals(state.consoleOutcomes.map { it.stamp }, state.recent)
    }
    @Test fun `transient storage failure records no outcome and identical retry can commit`() = runTest {
        val broken = object : ConsoleAckLog by store {
            override suspend fun claim(delta: ConsoleDelta, allowNew: Boolean): Boolean { throw IOException("storage unavailable") }
        }
        try { applier(broken).apply(delta()); fail("expected storage failure") } catch (_: IOException) { }
        assertTrue(store.acksFlow.first().consoleOutcomes.isEmpty())
        assertTrue(repo.history.cardioSessionsFlow.first().isEmpty())
        assertEquals(ConsoleDeltaApplier.Outcome.ACCEPTED, applier().apply(delta()))
    }

    @Test fun `estimated source flags are preserved without deriving estimates from current history`() = runTest {
        val event = delta().copy(sets = listOf(WatchCardioSetResult(spec, "FINISHED", 60, 17, "ESTIMATED", 17, 60, "ESTIMATED")))
        assertEquals(ConsoleDeltaApplier.Outcome.ACCEPTED, applier().apply(event))
        val session = repo.history.cardioSessionsFlow.first().single()
        assertEquals(event.sets.map { it.toDomain() }, repo.history.cardioSetsFor(session.id))
    }

    @Test fun `same run from phone is duplicate even when every payload field matches`() = runTest {
        val event = delta()
        repo.logCardioSession(CardioSessionEntity(dayId = "A", mode = "TREADMILL", hard = false, label = event.label,
            startedAt = event.startedAt, completedAt = event.completedAt, seconds = 60, stepsCompleted = 1,
            activity = "TREADMILL_RUN", effort = "GOOD", consoleJson = ConsoleReadoutJson.encode(event.console.toDomain().copy(planned = true))),
            event.sets.map { it.toDomain() })
        assertEquals(ConsoleDeltaApplier.Outcome.DUPLICATE, applier().apply(event))
        assertTrue(published.isEmpty())
    }

    @Test fun `late retry keeps original accepted outcome after it leaves the snapshot window`() = runTest {
        val event = delta()
        assertEquals(ConsoleDeltaApplier.Outcome.ACCEPTED, applier().apply(event))
        for (stamp in 70_000L..70_040L) store.record(stamp, "REJECTED")
        assertFalse(store.acksFlow.first().consoleOutcomes.any { it.stamp == event.stamp })
        assertEquals(ConsoleDeltaApplier.Outcome.ACCEPTED, applier().apply(event))
        store.record(event.stamp, "DUPLICATE")
        assertEquals(WatchConsoleOutcome(event.stamp, "ACCEPTED"), store.acksFlow.first().consoleOutcomes.last())
        assertEquals(32, store.acksFlow.first().consoleOutcomes.size)
        assertEquals(event.stamp, store.acksFlow.first().recent.last())
        assertEquals(1, published.size)
        assertEquals(1, repo.history.cardioSessionsFlow.first().size)
    }

}
