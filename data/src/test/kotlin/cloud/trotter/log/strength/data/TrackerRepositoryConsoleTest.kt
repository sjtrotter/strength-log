package cloud.trotter.log.strength.data

import android.content.Context
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import cloud.trotter.log.strength.data.db.StrengthDatabase
import cloud.trotter.log.strength.data.db.entity.CardioSessionEntity
import cloud.trotter.log.strength.data.prefs.SettingsStore
import cloud.trotter.log.strength.data.serialization.ConsoleReadoutJson
import cloud.trotter.log.strength.domain.model.*
import cloud.trotter.log.strength.domain.diag.DiagLog
import java.io.File
import java.time.Clock
import java.time.Instant
import java.time.ZoneId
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
class TrackerRepositoryConsoleTest {
    private lateinit var db: StrengthDatabase
    private lateinit var repo: TrackerRepository
    private lateinit var scope: CoroutineScope
    private val errors = mutableListOf<Pair<String, Boolean>>()
    private val zone = ZoneId.of("America/Chicago")
    private val spec = CardioSetSpec(CardioRole.WORK, Measure.Time(60))
    private val sets = listOf(CardioSetResult(spec, CardioSetStatus.FINISHED, 60, secondsAtEnd = 60))
    private fun time(local: String) = java.time.LocalDateTime.parse(local).atZone(zone).toInstant().toEpochMilli()
    private fun session(plan: Long, completed: Long) = CardioSessionEntity(dayId = "A", mode = "TREADMILL",
        hard = false, label = "Treadmill run", startedAt = completed - 60_000, completedAt = completed,
        seconds = 60, stepsCompleted = 1, planId = plan, activity = "TREADMILL_RUN", effort = "GOOD",
        consoleJson = ConsoleReadoutJson.encode(ConsoleReadout(planned = true)))

    @Before fun setUp() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        db = Room.inMemoryDatabaseBuilder(context, StrengthDatabase::class.java).allowMainThreadQueries().build()
        scope = CoroutineScope(Dispatchers.IO + Job())
        val settings = SettingsStore(PreferenceDataStoreFactory.create(scope = scope) {
            File.createTempFile("console-repo", ".preferences_pb")
        })
        repo = TrackerRepository(db, db.programDao(), db.sessionDao(), db.customExerciseDao(), settings,
            clock = Clock.fixed(Instant.parse("2026-12-05T18:00:00Z"), zone),
            diag = object : DiagLog {
                override fun log(kind: String, vararg fields: Pair<String, Any?>) = Unit
                override fun error(where: String, error: Throwable) { errors += where to db.inTransaction() }
            })
    }
    @After fun tearDown() { scope.cancel(); db.close() }
    private suspend fun plan(): Long {
        repo.replaceProgram(Program(listOf("A", "B").map {
            ProgramDay(it, "Machine $it", "", emptyList(), cardioBlock = CardioBlock(CardioActivity.TREADMILL_RUN, listOf(spec)))
        }))
        return requireNotNull(repo.plans.selectedPlanIdFlow.first())
    }

    @Test fun `one visit inserts once and retry identity precedes the visit guard`() = runTest {
        val plan = plan()
        val first = session(plan, time("2026-12-04T12:00:00"))
        val inserted = repo.logCardioSessionWithResult(first, sets, finishDay = true)
        assertFalse(inserted.alreadyLogged)
        val second = repo.logCardioSessionWithResult(session(plan, first.completedAt + 120_000), sets, finishDay = true)
        assertTrue(second.alreadyLogged)
        assertEquals(inserted.id, second.id)
        val retry = repo.logCardioSessionWithResult(first, sets, finishDay = true)
        assertEquals(inserted.id, retry.id)
        assertTrue(retry.existingRun)
        assertFalse(retry.alreadyLogged)
        assertEquals(1, repo.history.cardioSessionsFlow.first().size)
        assertEquals("B", db.planDao().plan(plan)?.suggestedDayId)
    }

    @Test fun `late delivery uses completion local date even when the entry starts before midnight`() = runTest {
        val plan = plan()
        val before = session(plan, time("2026-12-03T23:59:30"))
        val after = session(plan, time("2026-12-04T00:00:30"))
        assertFalse(repo.logCardioSessionWithResult(before, sets).alreadyLogged)
        assertFalse(repo.logCardioSessionWithResult(after, sets).alreadyLogged)
        assertTrue(repo.logCardioSessionWithResult(session(plan, time("2026-12-04T23:00:00")), sets).alreadyLogged)
        assertEquals(2, repo.history.cardioSessionsFlow.first().size)
    }

    @Test fun `non-console session on the same visit does not block a planned console entry`() = runTest {
        val plan = plan()
        val first = session(plan, time("2026-12-04T12:00:00")).copy(consoleJson = null)
        val existing = repo.logCardioSession(first, sets)
        val inserted = repo.logCardioSessionWithResult(session(plan, first.completedAt + 120_000), sets)
        assertFalse(inserted.alreadyLogged)
        assertFalse(inserted.existingRun)
        assertNotEquals(existing, inserted.id)
        assertEquals(setOf(existing, inserted.id), repo.history.cardioSessionsFlow.first().map { it.id }.toSet())
    }

    @Test fun `unplanned console readout on the same visit does not block a planned console entry`() = runTest {
        val plan = plan()
        val first = session(plan, time("2026-12-04T12:00:00"))
            .copy(consoleJson = ConsoleReadoutJson.encode(ConsoleReadout(planned = false)))
        val existing = repo.logCardioSession(first, sets)
        val inserted = repo.logCardioSessionWithResult(session(plan, first.completedAt + 120_000), sets)
        assertFalse(inserted.alreadyLogged)
        assertFalse(inserted.existingRun)
        assertNotEquals(existing, inserted.id)
        assertEquals(setOf(existing, inserted.id), repo.history.cardioSessionsFlow.first().map { it.id }.toSet())
    }

    @Test fun `different days and plans do not collide`() = runTest {
        val firstPlan = plan()
        val base = session(firstPlan, time("2026-12-04T12:00:00"))
        repo.logCardioSession(base, sets)
        val otherPlan = repo.plans.duplicatePlan(firstPlan, "Other")
        assertFalse(repo.logCardioSessionWithResult(base.copy(planId = otherPlan, startedAt = base.startedAt + 1), sets).alreadyLogged)
        assertFalse(repo.logCardioSessionWithResult(base.copy(dayId = "B", startedAt = base.startedAt + 2), sets).alreadyLogged)
        assertEquals(3, repo.history.cardioSessionsFlow.first().size)
    }

    @Test fun `malformed visit readout falls back and reports its decode failure after commit`() = runTest {
        val plan = plan()
        val first = session(plan, time("2026-12-04T12:00:00"))
        val id = db.cardioSessionDao().insert(first.copy(consoleJson = "broken"))
        val inserted = repo.logCardioSessionWithResult(session(plan, first.completedAt + 120_000), sets)
        assertFalse(inserted.alreadyLogged)
        assertNotEquals(id, inserted.id)
        assertEquals(2, repo.history.cardioSessionsFlow.first().size)
        assertEquals(listOf("cardio.console_visit_decode" to false), errors)
    }

}
