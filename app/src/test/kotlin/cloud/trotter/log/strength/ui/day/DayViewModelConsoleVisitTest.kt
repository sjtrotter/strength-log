package cloud.trotter.log.strength.ui.day

import android.content.Context
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.viewModelScope
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import cloud.trotter.log.strength.data.TrackerRepository
import cloud.trotter.log.strength.data.db.StrengthDatabase
import cloud.trotter.log.strength.data.db.entity.CardioSessionEntity
import cloud.trotter.log.strength.data.prefs.SettingsStore
import cloud.trotter.log.strength.data.serialization.ConsoleReadoutJson
import cloud.trotter.log.strength.domain.model.*
import cloud.trotter.log.strength.diag.RecordingDiagLog
import cloud.trotter.log.strength.rest.NoOpRestRuntime
import cloud.trotter.log.strength.rest.PhoneRestController
import cloud.trotter.log.strength.transfer.health.SessionPublisher
import cloud.trotter.log.strength.ui.log.share.ShareCardService
import java.io.File
import java.time.Clock
import java.time.Instant
import java.time.ZoneId
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.*
import org.junit.*
import org.junit.Assert.*
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class DayViewModelConsoleVisitTest {
    private val dispatcher = StandardTestDispatcher()
    private val now = 1_800_000_000_000L
    private lateinit var db: StrengthDatabase
    private lateinit var repo: TrackerRepository
    private lateinit var settings: SettingsStore
    private lateinit var scope: CoroutineScope
    private val diagnostics = RecordingDiagLog()
    private var vm: DayViewModel? = null
    private val block = CardioBlock(CardioActivity.TREADMILL_RUN, listOf(CardioSetSpec(CardioRole.WORK, Measure.Time(60))))

    @Before fun setUp() {
        Dispatchers.setMain(dispatcher)
        val context = ApplicationProvider.getApplicationContext<Context>()
        db = Room.inMemoryDatabaseBuilder(context, StrengthDatabase::class.java).allowMainThreadQueries()
            .setQueryCoroutineContext(dispatcher).build()
        scope = CoroutineScope(dispatcher + Job())
        settings = SettingsStore(PreferenceDataStoreFactory.create(scope = scope) { File.createTempFile("console-visit", ".preferences_pb") })
        repo = TrackerRepository(db, db.programDao(), db.sessionDao(), db.customExerciseDao(), settings)
    }
    @After fun tearDown() { vm?.viewModelScope?.cancel(); scope.cancel(); db.close(); Dispatchers.resetMain() }

    @Test fun `sheet left open when watch finishes day closes with one visit event`() = runTest(dispatcher) {
        watchCollision(finishDay = true)
    }

    @Test fun `save time visit guard closes sheet even when watch does not finish day`() = runTest(dispatcher) {
        watchCollision(finishDay = false)
    }

    private suspend fun TestScope.watchCollision(finishDay: Boolean) {
        repo.replaceProgram(Program(listOf("A", "B").map {
            ProgramDay(it, "Machine $it", "", emptyList(), cardioBlock = block)
        }))
        val plan = requireNotNull(repo.plans.selectedPlanIdFlow.first())
        val context = ApplicationProvider.getApplicationContext<Context>()
        val viewModel = DayViewModel(repo, SessionPublisher.NoOp, ShareCardService(context, repo.history, settings = settings),
            SavedStateHandle(), FixedCardioClock(now), InertCardioAlarm, PhoneRestController(settings, NoOpRestRuntime),
            clock = Clock.fixed(Instant.ofEpochMilli(now), ZoneId.systemDefault()), settings = settings,
            plans = repo.plans, catalog = repo.catalog, historyRepository = repo.history, diagLog = diagnostics)
        vm = viewModel
        backgroundScope.launch { viewModel.uiState.collect {} }
        runCurrent()
        viewModel.openConsoleLog()
        runCurrent()
        viewModel.changeConsoleLog(requireNotNull(viewModel.consoleDraft.value).copy(effort = "GOOD"))
        // This writer has a distinct startedAt so visit arbitration, rather than run retry, decides.
        val console = ConsoleReadoutJson.encode(ConsoleReadout(planned = true))
        val id = repo.logCardioSession(CardioSessionEntity(dayId = "A", mode = "TREADMILL", hard = false,
            label = "Treadmill run", startedAt = now - 180_000, completedAt = now - 120_000,
            seconds = 60, stepsCompleted = 1, planId = plan, activity = "TREADMILL_RUN", effort = "EASY", consoleJson = console),
            listOf(CardioSetResult(block.sets.single(), CardioSetStatus.FINISHED, 60, secondsAtEnd = 60)), finishDay = finishDay)
        runCurrent()
        if (!finishDay) {
            // No rotation has closed the sheet: Save itself must arbitrate this visit.
            assertTrue(viewModel.consoleOpen.value)
            assertNotNull(viewModel.consoleDraft.value)
        }
        viewModel.saveConsoleLog()
        runCurrent()
        assertEquals(listOf(id), repo.history.cardioSessionsFlow.first().map { it.id })
        assertFalse(viewModel.consoleCollision.value)
        val collisions = mutableListOf<Unit>()
        val collector = backgroundScope.launch { viewModel.consoleVisitCollisions.collect { collisions += it } }
        runCurrent()
        assertEquals(1, collisions.size)
        collector.cancelAndJoin()
        backgroundScope.launch { viewModel.consoleVisitCollisions.collect { collisions += it } }
        runCurrent()
        assertEquals(1, collisions.size)
        assertEquals(mapOf("outcome" to "already_logged"), diagnostics.events.single { it.kind == "console_log" }.fields)
        assertFalse(viewModel.consoleOpen.value)
        assertNull(viewModel.consoleDraft.value)
        assertEquals(if (finishDay) "B" else "A", db.planDao().plan(plan)?.suggestedDayId)
    }
}
