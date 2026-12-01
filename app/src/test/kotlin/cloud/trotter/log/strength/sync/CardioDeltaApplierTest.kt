package cloud.trotter.log.strength.sync

import android.content.Context
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import cloud.trotter.log.strength.data.TrackerRepository
import cloud.trotter.log.strength.data.db.StrengthDatabase
import cloud.trotter.log.strength.data.db.entity.CardioSessionEntity
import cloud.trotter.log.strength.data.prefs.SettingsStore
import cloud.trotter.log.strength.domain.model.CardioSetResult
import cloud.trotter.log.strength.domain.model.CardioActivity
import cloud.trotter.log.strength.domain.model.Program
import cloud.trotter.log.strength.domain.model.ProgramDay
import cloud.trotter.log.strength.domain.model.ProgramExercise
import cloud.trotter.log.strength.domain.progression.FinishedRule
import cloud.trotter.log.strength.domain.sync.CardioDelta
import cloud.trotter.log.strength.domain.sync.WatchCardioBlock
import cloud.trotter.log.strength.domain.sync.WatchCardioSetResult
import cloud.trotter.log.strength.domain.sync.WatchCardioSetSpec
import cloud.trotter.log.strength.transfer.health.SessionPublisher
import java.io.File
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class CardioDeltaApplierTest {
    private lateinit var db: StrengthDatabase
    private lateinit var repo: TrackerRepository
    private lateinit var scope: CoroutineScope
    private lateinit var syncStore: WearSyncStore
    private val recordedStamps = mutableListOf<Long>()
    private val ackLog = object : CardioAckLog {
        override val acksFlow = flowOf(CardioAcks())
        override suspend fun record(stamp: Long) { recordedStamps += stamp }
    }
    private val publisher = object : SessionPublisher {
        var cardioPublishes = 0
        override suspend fun publish(sessionId: Long) = Unit
        override suspend fun publishAll(sessionIds: List<Long>) = true
        override suspend fun publishCardio(cardioSessionId: Long): Boolean { cardioPublishes++; return true }
    }

    @Before fun setUp() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        db = Room.inMemoryDatabaseBuilder(context, StrengthDatabase::class.java).allowMainThreadQueries().build()
        scope = CoroutineScope(Dispatchers.IO + Job())
        val dataStore = PreferenceDataStoreFactory.create(scope = scope) { File.createTempFile("cardio-applier", ".preferences_pb") }
        syncStore = WearSyncStore(dataStore)
        repo = TrackerRepository(db, db.programDao(), db.sessionDao(), db.customExerciseDao(), SettingsStore(dataStore))
    }

    @After fun tearDown() { scope.cancel(); db.close() }

    private fun delta(stamp: Long = 10L, startedAt: Long = 1_000L) = CardioDelta(
        dayId = "A", mode = "OUTDOOR_RUN", hard = false, label = "Easy Zone 2",
        startedAt = startedAt, completedAt = startedAt + 60_000L,
        seconds = 60, stepsCompleted = 0, stamp = stamp,
    )

    @Test fun `structured run logs activity and sets and advances its originating plan once`() = runTest {
        val planId = repo.plans.createAuthoredPlan("Running", "Run")
        repo.plans.publishCreatedAuthoredPlan(planId)
        val spec = WatchCardioSetSpec("WORK", "TIME", 60)
        val block = WatchCardioBlock("TRACK_RUN", listOf(spec)).toDomain()
        repo.replaceProgram(Program(listOf("A", "B", "C").map {
            ProgramDay(it, "Run $it", "", emptyList(), cardioBlock = block)
        }))
        val other = repo.plans.createAuthoredPlan("Other", "Other day")
        repo.plans.publishCreatedAuthoredPlan(other)
        val result = WatchCardioSetResult(spec, "FINISHED", 60, 200, "MANUAL")
        val event = delta().copy(planId = planId, activity = "TRACK_RUN", sets = listOf(result), stepsCompleted = 1, finishesDay = true)
        val applier = CardioDeltaApplier(repo, ackLog, publisher, historyRepository = repo.history)
        assertEquals(CardioDeltaApplier.Outcome.APPLIED, applier.apply(event))
        val session = repo.history.cardioSessionsFlow.first().single()
        assertEquals("TRACK_RUN", session.activity)
        assertEquals(planId, session.planId)
        assertEquals(listOf(FinishedRule.atEnd(result.toDomain())), repo.history.cardioSetsFor(session.id))
        assertEquals("B", db.planDao().plan(planId)?.suggestedDayId)
        assertEquals("A", db.planDao().plan(other)?.suggestedDayId)
        // Change the rotation before replay: a duplicate must not reset it to B.
        db.planDao().updateSuggestedDay(planId, "C")
        assertEquals(CardioDeltaApplier.Outcome.DUPLICATE, applier.apply(event.copy(stamp = 99L)))
        assertEquals("C", db.planDao().plan(planId)?.suggestedDayId)
        assertEquals(1, repo.history.cardioSessionsFlow.first().size)
        assertEquals(1, publisher.cardioPublishes)
        assertEquals(listOf(10L, 99L), recordedStamps)
    }

    @Test fun `a watch-run 15 minute set arrives with its 15 minute reading`() = runTest {
        val planId = repo.plans.createAuthoredPlan("Running", "Run")
        repo.plans.publishCreatedAuthoredPlan(planId)
        val timed = WatchCardioSetSpec("WORK", "TIME", 900)
        val distance = WatchCardioSetSpec("WORK", "DISTANCE", 2414)
        val block = WatchCardioBlock("ROAD_RUN", listOf(timed, distance)).toDomain()
        repo.replaceProgram(Program(listOf("A", "B", "C").map {
            ProgramDay(it, "Run $it", "", emptyList(), cardioBlock = block)
        }))
        val event = delta().copy(
            planId = planId, activity = "ROAD_RUN", seconds = 1650,
            completedAt = 1_651_000, stepsCompleted = 2,
            sets = listOf(
                WatchCardioSetResult(timed, "FINISHED", 900, 3470, "MANUAL"),
                WatchCardioSetResult(distance, "FINISHED", 750, 2414, "MANUAL"),
            ),
        )
        val applier = CardioDeltaApplier(repo, ackLog, publisher, historyRepository = repo.history)
        assertEquals(CardioDeltaApplier.Outcome.APPLIED, applier.apply(event))
        val session = repo.history.cardioSessionsFlow.first().single()
        val rows = repo.history.cardioSetsFor(session.id)
        assertEquals(listOf(3470 to 900, 2414 to 750), rows.map { it.metresAtEnd to it.secondsAtEnd })
        val bests = repo.history.cardioBestsFor(CardioActivity.ROAD_RUN)
        assertEquals(rows.toSet(), bests.values.toSet())
        assertEquals(setOf(3470, 750), bests.values.map(FinishedRule::reading).toSet())
    }

    @Test fun `old watch retains summary logging without set rows or rotation`() = runTest {
        val planId = repo.plans.createAuthoredPlan("Running", "Run")
        repo.plans.publishCreatedAuthoredPlan(planId)
        val block = WatchCardioBlock("TRACK_RUN", listOf(WatchCardioSetSpec("WORK", "TIME", 60))).toDomain()
        repo.replaceProgram(Program(listOf("A", "B").map {
            ProgramDay(it, "Run $it", "", emptyList(), cardioBlock = block)
        }))
        val applier = CardioDeltaApplier(repo, ackLog, publisher, historyRepository = repo.history)
        assertEquals(CardioDeltaApplier.Outcome.APPLIED, applier.apply(delta()))
        assertEquals(listOf(10L), recordedStamps)
        val session = repo.history.cardioSessionsFlow.first().single()
        assertEquals(null, session.activity)
        assertEquals(emptyList<CardioSetResult>(), repo.history.cardioSetsFor(session.id))
        assertEquals(60, session.seconds)
        assertEquals("A", db.planDao().plan(planId)?.suggestedDayId)
    }

    @Test fun `start eligibility survives edits from cardio-only to mixed and from mixed to cardio-only`() = runTest {
        val planId = repo.plans.createAuthoredPlan("Running", "Run")
        repo.plans.publishCreatedAuthoredPlan(planId)
        val spec = WatchCardioSetSpec("WORK", "TIME", 60)
        val block = WatchCardioBlock("TRACK_RUN", listOf(spec)).toDomain()
        val cardioOnly = Program(listOf("A", "B").map {
            ProgramDay(it, "Run $it", "", emptyList(), cardioBlock = block)
        })
        val mixed = Program(cardioOnly.days.map {
            it.copy(exercises = listOf(ProgramExercise("bb_back_squat")))
        })
        val applier = CardioDeltaApplier(repo, ackLog, publisher, historyRepository = repo.history)
        listOf(true to mixed, false to cardioOnly).forEachIndexed { index, (eligibleAtStart, edited) ->
            repo.replaceProgram(edited)
            db.planDao().updateSuggestedDay(planId, "A")
            val event = delta(stamp = 10L + index, startedAt = 1_000L + index * 100_000L).copy(
                planId = planId, activity = "TRACK_RUN", finishesDay = eligibleAtStart,
                sets = listOf(WatchCardioSetResult(spec, "FINISHED", 60)),
            )
            assertEquals(CardioDeltaApplier.Outcome.APPLIED, applier.apply(event))
            assertEquals(if (eligibleAtStart) "B" else "A", db.planDao().plan(planId)?.suggestedDayId)
        }
        assertEquals(2, repo.history.cardioSessionsFlow.first().size)
    }

    @Test fun `structured old-watch completion without eligibility logs sets without finishing the day`() = runTest {
        val planId = repo.plans.createAuthoredPlan("Running", "Run")
        repo.plans.publishCreatedAuthoredPlan(planId)
        val spec = WatchCardioSetSpec("WORK", "TIME", 60)
        val block = WatchCardioBlock("TRACK_RUN", listOf(spec)).toDomain()
        repo.replaceProgram(Program(listOf("A", "B").map {
            ProgramDay(it, "Run $it", "", emptyList(), cardioBlock = block)
        }))
        val result = WatchCardioSetResult(spec, "FINISHED", 60)
        val event = delta().copy(planId = planId, sets = listOf(result))
        assertEquals(CardioDeltaApplier.Outcome.APPLIED, CardioDeltaApplier(repo, ackLog, publisher, historyRepository = repo.history).apply(event))
        val session = repo.history.cardioSessionsFlow.first().single()
        assertEquals(listOf(FinishedRule.atEnd(result.toDomain())), repo.history.cardioSetsFor(session.id))
        assertEquals("A", db.planDao().plan(planId)?.suggestedDayId)
    }

    @Test fun `offline A delivered after phone finishes B logs without rewinding C`() = runTest {
        val planId = repo.plans.createAuthoredPlan("Running", "Run")
        repo.plans.publishCreatedAuthoredPlan(planId)
        val spec = WatchCardioSetSpec("WORK", "TIME", 60)
        val block = WatchCardioBlock("TRACK_RUN", listOf(spec)).toDomain()
        repo.replaceProgram(Program(listOf("A", "B", "C").map {
            ProgramDay(it, "Run $it", "", emptyList(), cardioBlock = block)
        }))
        val result = WatchCardioSetResult(spec, "FINISHED", 60)
        val offline = delta().copy(planId = planId, activity = "TRACK_RUN", finishesDay = true, sets = listOf(result))
        // The phone has moved on to B while A's watch completion is offline.
        db.planDao().updateSuggestedDay(planId, "B")
        repo.logCardioSession(CardioSessionEntity(dayId = "B", mode = "OUTDOOR_RUN", hard = false,
            label = "Phone B", startedAt = 100_000, completedAt = 160_000, seconds = 60,
            stepsCompleted = 1, planId = planId, activity = "TRACK_RUN"),
            listOf(result.toDomain()), finishDay = true)
        assertEquals("C", db.planDao().plan(planId)?.suggestedDayId)
        assertEquals(CardioDeltaApplier.Outcome.APPLIED, CardioDeltaApplier(repo, ackLog, publisher, historyRepository = repo.history).apply(offline))
        assertEquals("C", db.planDao().plan(planId)?.suggestedDayId)
        val loggedA = repo.history.cardioSessionsFlow.first().single { it.dayId == "A" }
        assertEquals(offline.startedAt, loggedA.startedAt)
        assertEquals(listOf(FinishedRule.atEnd(result.toDomain())), repo.history.cardioSetsFor(loggedA.id))
        assertEquals(1, publisher.cardioPublishes)
    }

    @Test fun `optional activity can be absent when a sender supplies sets`() = runTest {
        val result = WatchCardioSetResult(WatchCardioSetSpec("WORK", "TIME", 60), "FINISHED", 60)
        val event = delta().copy(sets = listOf(result))
        assertEquals(CardioDeltaApplier.Outcome.APPLIED, CardioDeltaApplier(repo, ackLog, publisher, historyRepository = repo.history).apply(event))
        val session = repo.history.cardioSessionsFlow.first().single()
        assertEquals(null, session.activity)
        assertEquals(listOf(FinishedRule.atEnd(result.toDomain())), repo.history.cardioSetsFor(session.id))
    }

    @Test fun `invalid structured prescriptions are acknowledged without partial logging`() = runTest {
        val invalid = WatchCardioSetSpec("WORK", "TIME", 0)
        val event = delta().copy(activity = "TRACK_RUN", sets = listOf(
            WatchCardioSetResult(invalid, "FINISHED", 60),
        ))
        assertEquals(CardioDeltaApplier.Outcome.INVALID, CardioDeltaApplier(repo, ackLog, publisher, historyRepository = repo.history).apply(event))
        assertEquals(emptyList<CardioSessionEntity>(), repo.history.cardioSessionsFlow.first())
        assertEquals(listOf(event.stamp), recordedStamps)
    }

    @Test fun `a replayed delta inserts and publishes once but still acks`() = runTest {
        val applier = CardioDeltaApplier(repo, ackLog, publisher, historyRepository = repo.history)
        assertEquals(CardioDeltaApplier.Outcome.APPLIED, applier.apply(delta()))
        assertEquals(CardioDeltaApplier.Outcome.DUPLICATE, applier.apply(delta()))
        assertEquals(1, repo.history.cardioSessionsFlow.first().size)
        assertEquals(1, publisher.cardioPublishes)
        assertEquals(listOf(10L, 10L), recordedStamps)
    }

    @Test fun `same content under a new stamp dedupes but advances the ack`() = runTest {
        val applier = CardioDeltaApplier(repo, ackLog, publisher, historyRepository = repo.history)
        applier.apply(delta(stamp = 10L))
        assertEquals(CardioDeltaApplier.Outcome.DUPLICATE, applier.apply(delta(stamp = 11L)))
        assertEquals(1, repo.history.cardioSessionsFlow.first().size)
        assertEquals(1, publisher.cardioPublishes)
        assertEquals(listOf(10L, 11L), recordedStamps)
    }

    @Test fun `a watch retry after an edit with an already evicted acknowledgment stays deduplicated`() = runTest {
        val planId = repo.plans.createAuthoredPlan("Running", "Run")
        repo.plans.publishCreatedAuthoredPlan(planId)
        val spec = WatchCardioSetSpec("WORK", "TIME", 60)
        val block = WatchCardioBlock("TRACK_RUN", listOf(spec)).toDomain()
        repo.replaceProgram(Program(listOf("A", "B").map {
            ProgramDay(it, "Run $it", "", emptyList(), cardioBlock = block)
        }))
        val event = delta().copy(planId = planId, activity = "TRACK_RUN", finishesDay = true,
            sets = listOf(WatchCardioSetResult(spec, "FINISHED", 60)))
        val applier = CardioDeltaApplier(repo, syncStore, publisher, repo.history)
        assertEquals(CardioDeltaApplier.Outcome.APPLIED, applier.apply(event))
        val session = repo.history.cardioSessionsFlow.first().single()
        for (stamp in 11L..50L) syncStore.record(stamp)
        assertFalse(event.stamp in syncStore.acksFlow.first().recent)
        repo.history.updateCardioSession(session.id, CardioActivity.ROWER, 120, 500, "Edited")
        assertEquals(session.startedAt, repo.history.cardioSession(session.id)!!.startedAt)
        val history = repo.history.cardioSessionsFlow.first()
        val sets = db.cardioSetResultDao().all()
        db.planDao().updateSuggestedDay(planId, "A")
        val resumed = CardioDeltaApplier(repo, syncStore, publisher, repo.history)
        assertEquals(CardioDeltaApplier.Outcome.DUPLICATE, resumed.apply(event))
        assertEquals(CardioDeltaApplier.Outcome.DUPLICATE, resumed.apply(event.copy(stamp = 51L)))
        assertEquals(1, repo.history.cardioSessionsFlow.first().size)
        assertEquals(history, repo.history.cardioSessionsFlow.first())
        assertEquals(sets, db.cardioSetResultDao().all())
        assertEquals("A", db.planDao().plan(planId)?.suggestedDayId)
        assertEquals(1, publisher.cardioPublishes)
        assertEquals(51L, syncStore.acksFlow.first().recent.last())
    }

    @Test fun `an older stamp arriving late still inserts its session`() = runTest {
        val applier = CardioDeltaApplier(repo, ackLog, publisher, historyRepository = repo.history)
        assertEquals(CardioDeltaApplier.Outcome.APPLIED, applier.apply(delta(stamp = 101L, startedAt = 5_000L)))
        assertEquals(
            CardioDeltaApplier.Outcome.APPLIED,
            applier.apply(delta(stamp = 100L, startedAt = 1_000L)),
        )
        assertEquals(2, repo.history.cardioSessionsFlow.first().size)
        assertEquals(listOf(101L, 100L), recordedStamps)
    }

    @Test fun `an invalid delta is acked and dropped, never replayed forever`() = runTest {
        val applier = CardioDeltaApplier(repo, ackLog, publisher, historyRepository = repo.history)
        assertEquals(
            CardioDeltaApplier.Outcome.INVALID,
            applier.apply(delta(stamp = 12L).copy(mode = "FUTURE_MODE")),
        )
        assertEquals(0, repo.history.cardioSessionsFlow.first().size)
        assertEquals(listOf(12L), recordedStamps)
    }

    @Test fun `explicit-plan cardio stays with its plan and old-watch cardio has no plan or rotation`() = runTest {
        repo.replaceProgram(Program(listOf("A", "B").map { ProgramDay(it, "Test $it", "", emptyList()) }))
        val planP = repo.plans.selectedPlanIdFlow.first()!!
        repo.plans.renamePlan(planP, "Strength")
        val planQ = repo.plans.duplicatePlan(planP, "Running")
        repo.plans.selectPlan(planQ)
        val applier = CardioDeltaApplier(repo, ackLog, publisher, historyRepository = repo.history)

        assertEquals(CardioDeltaApplier.Outcome.APPLIED, applier.apply(delta().copy(planId = planP)))
        val planned = repo.history.cardioSessionsFlow.first().single()
        assertEquals(planP, planned.planId)
        assertEquals("Strength", planned.planName)
        val rotations = db.planDao().allPlans().associate { it.id to it.suggestedDayId }
        assertEquals(CardioDeltaApplier.Outcome.APPLIED,
            applier.apply(delta(stamp = 11L, startedAt = 100_000L).copy(finishesDay = true)))
        val legacy = repo.history.cardioSessionsFlow.first().first { it.startedAt == 100_000L }
        assertEquals(null, legacy.planId)
        assertEquals(null, legacy.planName)
        assertEquals(rotations, db.planDao().allPlans().associate { it.id to it.suggestedDayId })
        // Plan identity does not change content identity, even across selection.
        assertEquals(CardioDeltaApplier.Outcome.DUPLICATE, applier.apply(delta(stamp = 12L).copy(planId = planQ)))
        assertEquals(2, repo.history.cardioSessionsFlow.first().size)
        assertEquals(listOf(10L, 11L, 12L), recordedStamps)
    }
}
