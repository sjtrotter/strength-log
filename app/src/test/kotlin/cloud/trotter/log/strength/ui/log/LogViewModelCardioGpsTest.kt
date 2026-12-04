package cloud.trotter.log.strength.ui.log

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
import cloud.trotter.log.strength.domain.model.CardioActivity
import cloud.trotter.log.strength.domain.model.CardioRole
import cloud.trotter.log.strength.domain.model.CardioSetResult
import cloud.trotter.log.strength.domain.model.CardioSetSpec
import cloud.trotter.log.strength.domain.model.CardioSetStatus
import cloud.trotter.log.strength.domain.model.ConsoleReadout
import cloud.trotter.log.strength.domain.model.DistanceSource
import cloud.trotter.log.strength.domain.model.Measure
import cloud.trotter.log.strength.domain.model.ReadingSource
import cloud.trotter.log.strength.domain.units.DistanceUnit
import cloud.trotter.log.strength.time.CivilTime
import cloud.trotter.log.strength.time.CivilTimeSource
import cloud.trotter.log.strength.transfer.health.HealthConnectReader
import cloud.trotter.log.strength.transfer.health.SessionPublisher
import cloud.trotter.log.strength.ui.day.CardioEntryDraft
import cloud.trotter.log.strength.ui.log.share.ShareCardService
import java.io.File
import java.time.Instant
import java.time.ZoneOffset
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class LogViewModelCardioGpsTest {
    private val dispatcher = StandardTestDispatcher()
    private lateinit var db: StrengthDatabase
    private lateinit var settings: SettingsStore
    private lateinit var repo: TrackerRepository
    private lateinit var storeScope: CoroutineScope
    private val vms = mutableListOf<LogViewModel>()
    private val now = 1_800_000_000_000L

    @Before fun setUp() {
        Dispatchers.setMain(dispatcher)
        val context = ApplicationProvider.getApplicationContext<Context>()
        db = Room.inMemoryDatabaseBuilder(context, StrengthDatabase::class.java)
            .allowMainThreadQueries().setQueryCoroutineContext(dispatcher).build()
        storeScope = CoroutineScope(dispatcher + Job())
        settings = SettingsStore(PreferenceDataStoreFactory.create(scope = storeScope) {
            File.createTempFile("log-gps-vm", ".preferences_pb")
        })
        repo = TrackerRepository(db, db.programDao(), db.sessionDao(), db.customExerciseDao(), settings)
    }

    @After fun tearDown() {
        vms.forEach { it.viewModelScope.cancel() }
        db.close()
        storeScope.cancel()
        Dispatchers.resetMain()
    }

    private fun vm(handle: SavedStateHandle): LogViewModel {
        val civil = object : CivilTimeSource {
            override val civilTime = flowOf(CivilTime.now(Instant.ofEpochMilli(now), ZoneOffset.UTC))
            override fun refresh() = Unit
        }
        return LogViewModel(repo.history, HealthConnectReader(), SessionPublisher.NoOp,
            ShareCardService(ApplicationProvider.getApplicationContext(), repo.history, settings = settings),
            handle, civil, settings, repo.plans, repo.catalog, repo).also { vms += it }
    }

    private suspend fun seed(exact: Boolean = false): Long {
        val seconds = if (exact) 300 else 1900
        val row = CardioSetResult(CardioSetSpec(CardioRole.WORK, Measure.Time(if (exact) 300 else 1800)),
            CardioSetStatus.FINISHED, seconds, if (exact) 888 else 5700, DistanceSource.GPS,
            if (exact) null else 5400, if (exact) 300 else 1800, if (exact) null else ReadingSource.GPS)
        return repo.logCardioSession(CardioSessionEntity(dayId = "A", mode = "OUTDOOR_RUN", hard = false,
            label = "Run", startedAt = now - 2_000_000, completedAt = now - 2_000_000 + seconds * 1000L,
            seconds = seconds, stepsCompleted = 1, activity = CardioActivity.ROAD_RUN.name), listOf(row))
    }

    private val estimated = CardioSetResult(CardioSetSpec(CardioRole.WORK, Measure.Time(1500)),
        CardioSetStatus.FINISHED, 1620, 3650, DistanceSource.ESTIMATED, 3380, 1500, ReadingSource.ESTIMATED)

    private suspend fun seedEstimated(row: CardioSetResult, prescribed: Boolean): Long =
        repo.logCardioSession(CardioSessionEntity(dayId = "A", mode = "TREADMILL", hard = false,
            label = "Run", startedAt = now - 2_000_000, completedAt = now - 2_000_000 + row.elapsedSeconds * 1000L,
            seconds = row.elapsedSeconds, stepsCompleted = 1, activity = CardioActivity.TREADMILL_RUN.name,
            consoleJson = ConsoleReadoutJson.encode(ConsoleReadout(planned = prescribed))), listOf(row))

    @Test fun `editing 27 minutes to the 25 minute plan ignores an invalid hidden reading and saves equality`() = runTest(dispatcher) {
        val id = seedEstimated(estimated, prescribed = true)
        val handle = SavedStateHandle()
        val vm = vm(handle)
        vm.editCardio(id)
        runCurrent()
        vm.changeCardioEditReading("0")
        vm.changeCardioEdit(requireNotNull(handle.get<CardioEntryDraft>("log_cardio_edit_draft")).copy(seconds = 1500))
        runCurrent()
        vm.saveCardioEdit()
        runCurrent()

        assertEquals(estimated.copy(elapsedSeconds = 1500, metresAtEnd = 3650), repo.history.cardioSetsFor(id).single())
        val session = requireNotNull(repo.history.cardioSession(id))
        assertEquals(1500, session.seconds)
        assertEquals(session.startedAt + 1_500_000L, session.completedAt)
        assertNull(handle.get<CardioEntryDraft>("log_cardio_edit_draft"))
    }

    @Test fun `a non prescribed estimated row ignores a hidden reading at its previewed end`() = runTest(dispatcher) {
        val row = estimated.copy(spec = estimated.spec.copy(end = Measure.Time(1620)),
            metresAtEnd = 3650, secondsAtEnd = 1620)
        val id = seedEstimated(row, prescribed = false)
        val handle = SavedStateHandle()
        val vm = vm(handle)
        vm.editCardio(id)
        runCurrent()
        vm.changeCardioEditReading("0")
        vm.changeCardioEdit(requireNotNull(handle.get<CardioEntryDraft>("log_cardio_edit_draft")).copy(seconds = 1500))
        runCurrent()
        vm.saveCardioEdit()
        runCurrent()

        assertEquals(row.copy(spec = row.spec.copy(end = Measure.Time(1500)), elapsedSeconds = 1500,
            secondsAtEnd = 1500), repo.history.cardioSetsFor(id).single())
        assertEquals(1500, repo.history.cardioSession(id)?.seconds)
        assertNull(handle.get<CardioEntryDraft>("log_cardio_edit_draft"))
    }

    @Test fun `History can replace a GPS reading while keeping its GPS total`() = runTest(dispatcher) {
        settings.setDistanceUnit(DistanceUnit.MI)
        val id = seed()
        val vm = vm(SavedStateHandle())
        vm.editCardio(id)
        runCurrent()
        assertEquals(5400, vm.cardioEditGps.value?.reading)
        vm.changeCardioEditReading("3.30")
        runCurrent()
        vm.saveCardioEdit()
        runCurrent()
        val row = repo.history.cardioSetsFor(id).single()
        assertEquals(5311, row.metresAtEnd)
        assertEquals(ReadingSource.TYPED, row.readingSource)
        assertEquals(5700, row.metres)
        assertEquals(DistanceSource.GPS, row.distanceSource)
    }

    @Test fun `a seconds only exact GPS edit keeps its reading unknown`() = runTest(dispatcher) {
        val id = seed(exact = true)
        val handle = SavedStateHandle()
        val vm = vm(handle)
        vm.editCardio(id)
        runCurrent()
        vm.changeCardioEdit(requireNotNull(handle.get<CardioEntryDraft>("log_cardio_edit_draft")).copy(seconds = 301))
        vm.saveCardioEdit()
        runCurrent()
        val row = repo.history.cardioSetsFor(id).single()
        assertEquals(Measure.Time(301), row.spec.end)
        assertEquals(888, row.metres)
        assertEquals(DistanceSource.GPS, row.distanceSource)
        assertNull(row.metresAtEnd)
    }

    private suspend fun seedMachine(
        rows: List<CardioSetResult>,
        console: ConsoleReadout = ConsoleReadout(planned = true),
        activity: CardioActivity = CardioActivity.ROWER,
    ): Long = repo.logCardioSession(CardioSessionEntity(dayId = "A", mode = "LOW_IMPACT", hard = false,
        label = "Machine", startedAt = now - 2_000_000, completedAt = now - 100_000,
        seconds = rows.sumOf { it.elapsedSeconds }, stepsCompleted = rows.size,
        activity = activity.name, consoleJson = ConsoleReadoutJson.encode(console)), rows)

    @Test fun `multi set History checks every set and console and reports a failed save without losing the note`() = runTest(dispatcher) {
        val timed = CardioSetResult(CardioSetSpec(CardioRole.WORK, Measure.Time(300)), CardioSetStatus.FINISHED, 300)
        val incompatible = listOf(
            List(3) { timed } + timed.copy(spec = timed.spec.copy(end = Measure.Distance(500))) to ConsoleReadout(planned = true),
            List(3) { timed } + timed.copy(metres = 500, distanceSource = DistanceSource.MANUAL) to ConsoleReadout(planned = true),
            List(3) { timed } + timed.copy(metresAtEnd = 500, readingSource = ReadingSource.TYPED) to ConsoleReadout(planned = true),
            List(4) { timed } to ConsoleReadout(planned = true, totalMetres = 1000),
        )
        for ((rows, console) in incompatible) {
            val id = seedMachine(rows, console)
            val stored = repo.history.cardioSetsFor(id)
            val handle = SavedStateHandle()
            val vm = vm(handle)
            val collection = backgroundScope.launch(dispatcher) { vm.uiState.collect {} }
            vm.editCardio(id)
            runCurrent()
            assertFalse(vm.uiState.value.cardioEdit!!.measuresEditable)
            assertFalse(CardioActivity.STAIR_CLIMBER in vm.uiState.value.cardioEditAllowedActivities)
            val draft = requireNotNull(handle.get<CardioEntryDraft>("log_cardio_edit_draft"))
            vm.changeCardioEdit(draft.copy(activity = CardioActivity.STAIR_CLIMBER, note = "Keep my note"))
            vm.saveCardioEdit()
            runCurrent()
            assertTrue(vm.uiState.value.cardioEditSaveFailed)
            assertFalse(vm.uiState.value.cardioEditSaving)
            assertEquals("Keep my note", handle.get<CardioEntryDraft>("log_cardio_edit_draft")?.note)
            assertEquals(CardioActivity.ROWER.name, repo.history.cardioSession(id)?.activity)
            assertEquals(stored, repo.history.cardioSetsFor(id))

            vm.changeCardioEdit(draft.copy(note = "Keep my note"))
            vm.saveCardioEdit()
            runCurrent()
            assertFalse(vm.uiState.value.cardioEditSaveFailed)
            assertNull(handle.get<CardioEntryDraft>("log_cardio_edit_draft"))
            assertEquals("Keep my note", repo.history.cardioSession(id)?.note)
            assertEquals(stored, repo.history.cardioSetsFor(id))
            collection.cancel()
        }
    }

    @Test fun `switching compatible timed sets to stairs clears a typed reading and saves`() = runTest(dispatcher) {
        val row = CardioSetResult(CardioSetSpec(CardioRole.WORK, Measure.Time(300)), CardioSetStatus.FINISHED, 300)
        val id = seedMachine(List(4) { row })
        val handle = SavedStateHandle()
        val vm = vm(handle)
        val collection = backgroundScope.launch(dispatcher) { vm.uiState.collect {} }
        vm.editCardio(id)
        runCurrent()
        assertTrue(CardioActivity.STAIR_CLIMBER in vm.uiState.value.cardioEditAllowedActivities)
        vm.changeCardioEditReading("12")
        assertEquals("12", vm.cardioEditReading.value?.text)
        vm.changeCardioEdit(requireNotNull(handle.get<CardioEntryDraft>("log_cardio_edit_draft"))
            .copy(activity = CardioActivity.STAIR_CLIMBER, note = "Stairs"))
        assertNull(vm.cardioEditReading.value)
        vm.saveCardioEdit()
        runCurrent()
        assertNull(handle.get<CardioEntryDraft>("log_cardio_edit_draft"))
        assertEquals(CardioActivity.STAIR_CLIMBER.name, repo.history.cardioSession(id)?.activity)
        assertEquals("Stairs", repo.history.cardioSession(id)?.note)
        collection.cancel()
    }

    @Test fun `History removes stair steps and their estimate when switching to another machine or outdoors`() = runTest(dispatcher) {
        val row = CardioSetResult(CardioSetSpec(CardioRole.WORK, Measure.Time(300)), CardioSetStatus.FINISHED, 300)
        for (activity in listOf(CardioActivity.ROWER, CardioActivity.ROAD_RUN)) {
            val id = seedMachine(listOf(row), ConsoleReadout(planned = true, steps = 1200, stepsEstimated = true),
                CardioActivity.STAIR_CLIMBER)
            val handle = SavedStateHandle()
            val vm = vm(handle)
            vm.editCardio(id)
            runCurrent()
            vm.changeCardioEdit(requireNotNull(handle.get<CardioEntryDraft>("log_cardio_edit_draft")).copy(activity = activity))
            vm.saveCardioEdit()
            runCurrent()
            assertNull(handle.get<CardioEntryDraft>("log_cardio_edit_draft"))
            val session = requireNotNull(repo.history.cardioSession(id))
            assertEquals(activity.name, session.activity)
            val console = ConsoleReadoutJson.decode(requireNotNull(session.consoleJson))
            assertNull(console.steps)
            assertFalse(console.stepsEstimated)
            assertTrue(console.planned)
        }
    }

}
