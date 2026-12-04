package cloud.trotter.log.strength.ui.day

import cloud.trotter.log.strength.data.serialization.ConsoleReadoutJson
import cloud.trotter.log.strength.domain.model.*
import cloud.trotter.log.strength.domain.progression.CardioEffort
import android.content.Context
import android.os.Parcel
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.viewModelScope
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import cloud.trotter.log.strength.data.TrackerRepository
import cloud.trotter.log.strength.data.db.StrengthDatabase
import cloud.trotter.log.strength.data.db.dao.ProgramDao
import cloud.trotter.log.strength.data.db.dao.SessionDao
import cloud.trotter.log.strength.data.prefs.SettingsStore
import cloud.trotter.log.strength.diag.RecordingDiagLog
import cloud.trotter.log.strength.domain.model.CardioActivity
import cloud.trotter.log.strength.domain.model.CardioBlock
import cloud.trotter.log.strength.domain.model.CardioRole
import cloud.trotter.log.strength.domain.model.CardioSetSpec
import cloud.trotter.log.strength.domain.model.CardioSetStatus
import cloud.trotter.log.strength.domain.model.DistanceSource
import cloud.trotter.log.strength.domain.model.Measure
import cloud.trotter.log.strength.domain.model.NOTE_MAX_LENGTH
import cloud.trotter.log.strength.domain.model.Program
import cloud.trotter.log.strength.domain.model.ProgramDay
import cloud.trotter.log.strength.domain.model.ProgramExercise
import cloud.trotter.log.strength.domain.units.DistanceUnit
import cloud.trotter.log.strength.rest.NoOpRestRuntime
import cloud.trotter.log.strength.rest.PhoneRestController
import cloud.trotter.log.strength.transfer.health.SessionPublisher
import cloud.trotter.log.strength.ui.log.JournalBuilder
import cloud.trotter.log.strength.ui.log.LogScreenBuilder
import cloud.trotter.log.strength.ui.log.share.ShareCardService
import java.io.File
import java.time.Clock
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.onStart
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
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
class DayViewModelConsoleLogTest {
    private val dispatcher = StandardTestDispatcher()
    private val zone = ZoneId.systemDefault()
    private val now = java.time.LocalDate.of(2026, 11, 6).atTime(12, 0).atZone(zone).toInstant().toEpochMilli()
    private lateinit var db: StrengthDatabase
    private lateinit var settings: SettingsStore
    private lateinit var repo: TrackerRepository
    private lateinit var share: ShareCardService
    private lateinit var storeScope: CoroutineScope
    private val vms = mutableListOf<DayViewModel>()
    private val published = mutableListOf<Long>()
    private val diagnostics = RecordingDiagLog()
    private var failReceiptRead = false
    private var beforeReceiptRead: (suspend () -> Unit)? = null
    private var beforeProgramRead: (suspend () -> Unit)? = null
    private val publisher = object : SessionPublisher by SessionPublisher.NoOp {
        override suspend fun publishCardio(cardioSessionId: Long): Boolean { published += cardioSessionId; return true }
    }
    private val block = CardioBlock(CardioActivity.TREADMILL_RUN,
        listOf(CardioSetSpec(CardioRole.WORK, Measure.Time(1500))))

    @Before fun setUp() {
        Dispatchers.setMain(dispatcher)
        val context = ApplicationProvider.getApplicationContext<Context>()
        db = Room.inMemoryDatabaseBuilder(context, StrengthDatabase::class.java)
            .allowMainThreadQueries().setQueryCoroutineContext(dispatcher).build()
        storeScope = CoroutineScope(dispatcher + Job())
        settings = SettingsStore(PreferenceDataStoreFactory.create(scope = storeScope) {
            File.createTempFile("manual-cardio-vm", ".preferences_pb")
        })
        repo = TrackerRepository(db, object : ProgramDao by db.programDao() {
            override fun observeDays(planId: Long) = db.programDao().observeDays(planId).onStart {
                beforeProgramRead?.also { beforeProgramRead = null }?.invoke()
            }
        }, object : SessionDao by db.sessionDao() {
            override fun observeSessions() = db.sessionDao().observeSessions().onStart {
                beforeReceiptRead?.also { beforeReceiptRead = null }?.invoke()
                check(!failReceiptRead)
            }
        }, db.customExerciseDao(), settings)
        share = ShareCardService(context, repo.history, settings = settings)
    }

    @After fun tearDown() {
        vms.forEach { it.viewModelScope.cancel() }
        db.close()
        storeScope.cancel()
        Dispatchers.resetMain()
    }

    private suspend fun prepare(mixed: Boolean = false): Long {
        val plan = repo.plans.createAuthoredPlan("Running plan", "Running")
        repo.plans.publishCreatedAuthoredPlan(plan)
        repo.replaceProgram(Program(listOf(
            ProgramDay("A", "Running", "", if (mixed) listOf(ProgramExercise("bb_back_squat")) else emptyList(), cardioBlock = block),
            ProgramDay("B", "Lifting", "", listOf(ProgramExercise("bb_bench"))),
        )))
        return plan
    }

    private fun TestScope.readyVm(handle: SavedStateHandle = SavedStateHandle()): DayViewModel {
        val vm = DayViewModel(repo, publisher, share, handle, FixedCardioClock(now), InertCardioAlarm,
            PhoneRestController(settings, NoOpRestRuntime), clock = Clock.fixed(Instant.ofEpochMilli(now), zone),
            settings = settings, plans = repo.plans, catalog = repo.catalog, historyRepository = repo.history,
            diagLog = diagnostics)
        vms += vm
        backgroundScope.launch { vm.uiState.collect {} }
        runCurrent()
        return vm
    }

    private fun TestScope.open(vm: DayViewModel): ConsoleLogDraft {
        vm.requestCardioStart()
        runCurrent()
        assertNull(vm.uiState.value.warmUp)
        assertNull(vm.uiState.value.cardio?.run)
        return requireNotNull(vm.consoleDraft.value)
    }

    @Test fun `one session with planned console row and effort finishes cardio day and advances rotation`() = runTest(dispatcher) {
        prepare()
        val vm = readyVm()
        val draft = open(vm)
        vm.changeConsoleLog(draft.copy(secondsText = "27:00", distanceText = "2.7", distanceEdited = true,
            atGoalText = "2.5", atGoalEdited = true, effort = "EASY", note = " done "))
        vm.saveConsoleLog()
        runCurrent()
        val session = repo.history.cardioSessionsFlow.first().single()
        assertEquals(1620, session.seconds)
        assertEquals(now - 1620_000L, session.startedAt)
        assertEquals(now, session.completedAt)
        assertEquals("EASY", session.effort)
        assertEquals("done", session.note)
        assertTrue(ConsoleReadoutJson.decode(requireNotNull(session.consoleJson)).planned)
        val row = repo.history.cardioSetsFor(session.id).single()
        assertEquals(block.sets.single(), row.spec)
        assertEquals(1500, row.secondsAtEnd)
        assertEquals(DistanceSource.MANUAL, row.distanceSource)
        assertEquals(ReadingSource.TYPED, row.readingSource)
        assertEquals("B", repo.plans.plansFlow.first().single().suggestedDayId)
        assertNull(vm.consoleDraft.value)
        assertNotNull(vm.finisher.receipt.value)
        assertEquals(listOf(session.id), published)
        val event = diagnostics.events.single { it.kind == "console_log" }
        assertEquals(setOf("activity", "block_kind", "rounds", "distance_estimated"), event.fields.keys)
    }

    @Test fun `consoleJson is present even with no console numbers or distance`() = runTest(dispatcher) {
        prepare()
        val vm = readyVm()
        vm.changeConsoleLog(open(vm).copy(effort = "GOOD"))
        vm.saveConsoleLog()
        runCurrent()
        val session = repo.history.cardioSessionsFlow.first().single()
        assertEquals(cloud.trotter.log.strength.domain.model.ConsoleReadout(planned = true), ConsoleReadoutJson.decode(requireNotNull(session.consoleJson)))
    }

    @Test fun `process death mid sheet restores draft and Cancel keeps it`() = runTest(dispatcher) {
        prepare()
        val handle = SavedStateHandle()
        val first = readyVm(handle)
        val draft = open(first).copy(secondsText = "26:30", effort = "HARD", note = "remember", distanceEdited = true)
        first.changeConsoleLog(draft)
        first.dismissConsoleLog()
        first.viewModelScope.cancel()
        val parcel = Parcel.obtain()
        val restoredHandle = try {
            parcel.writeBundle(handle.savedStateProvider().saveState())
            parcel.setDataPosition(0)
            SavedStateHandle.createHandle(parcel.readBundle(ConsoleLogDraft::class.java.classLoader), null)
        } finally { parcel.recycle() }
        val restored = readyVm(restoredHandle)
        assertEquals(draft, restored.consoleDraft.value)
        assertFalse(restored.consoleOpen.value)
        restored.openConsoleLog()
        runCurrent()
        assertEquals(draft, restored.consoleDraft.value)
        assertTrue(restored.consoleOpen.value)
    }

    @Test fun `process death after Save with committing reruns and inserts once`() = runTest(dispatcher) {
        prepare()
        val first = readyVm()
        val draft = open(first).copy(effort = "EASY", committing = true, completedAt = now, startedAt = now - 1500_000L)
        val state = consoleLogState(draft)
        val summary = cloud.trotter.log.strength.domain.cardio.ManualCardio.summary(block.activity, 1500)
        val id = repo.logCardioSession(cloud.trotter.log.strength.data.db.entity.CardioSessionEntity(
            dayId = "A", mode = summary.mode.name, hard = false, label = activityLabel(block.activity),
            startedAt = requireNotNull(draft.startedAt), completedAt = now, seconds = 1500, stepsCompleted = 1,
            planId = draft.planId, activity = block.activity.name, effort = "EASY",
            consoleJson = ConsoleReadoutJson.encode(requireNotNull(state.console))), state.results, finishDay = true)
        first.viewModelScope.cancel()
        val restored = readyVm(SavedStateHandle(mapOf(DayViewModel.KEY_CONSOLE_LOG to draft)))
        runCurrent()
        assertEquals(listOf(id), repo.history.cardioSessionsFlow.first().map { it.id })
        assertNull(restored.consoleDraft.value)
        assertFalse(restored.consoleCollision.value)
    }

    @Test fun `acknowledgment mismatch keeps values and allows editing and saving with fresh stamps`() = runTest(dispatcher) {
        val plan = prepare()
        val vm = readyVm()
        val draft = open(vm).copy(effort = "EASY")
        repo.logCardioSession(cloud.trotter.log.strength.data.db.entity.CardioSessionEntity(
            dayId = "A", mode = "TREADMILL", hard = false, label = "Other", startedAt = now - 1500_000L,
            completedAt = now, seconds = 1500, stepsCompleted = 1, planId = plan, activity = block.activity.name),
            listOf(cloud.trotter.log.strength.domain.cardio.ManualCardio.result(1500, null)), finishDay = false)
        vm.changeConsoleLog(draft)
        vm.saveConsoleLog()
        runCurrent()
        assertTrue(vm.consoleCollision.value)
        assertTrue(vm.consoleFailed.value)
        val recovered = requireNotNull(vm.consoleDraft.value)
        assertFalse(recovered.committing)
        assertNull(recovered.startedAt)
        assertNull(recovered.completedAt)
        assertEquals(draft, recovered)
        assertEquals(1, repo.history.cardioSessionsFlow.first().size)
        assertTrue(diagnostics.events.none { it.kind == "console_log" })
        vm.dismissConsoleLog()
        vm.openConsoleLog()
        runCurrent()
        vm.changeConsoleLog(requireNotNull(vm.consoleDraft.value).copy(secondsText = "26:00", note = "recovered"))
        vm.saveConsoleLog()
        runCurrent()
        assertNull(vm.consoleDraft.value)
        assertFalse(vm.consoleCollision.value)
        val saved = repo.history.cardioSessionsFlow.first().single { it.note == "recovered" }
        assertEquals(now - 1560_000L, saved.startedAt)
        assertEquals(1560, saved.seconds)
    }

    @Test fun `history from same activity supplies estimate and rate and reading take precedence`() = runTest(dispatcher) {
        val plan = prepare()
        val summary = cloud.trotter.log.strength.domain.cardio.ManualCardio.summary(block.activity, 1500)
        repo.logCardioSession(cloud.trotter.log.strength.data.db.entity.CardioSessionEntity(dayId = null,
            mode = summary.mode.name, hard = false, label = summary.label, startedAt = now - 86_400_000L,
            completedAt = now - 84_900_000L, seconds = 1500, stepsCompleted = 1, planId = plan, activity = block.activity.name),
            listOf(cloud.trotter.log.strength.domain.cardio.ManualCardio.result(1500, 3000)), finishDay = false)
        val vm = readyVm()
        val draft = open(vm)
        assertEquals(cloud.trotter.log.strength.domain.cardio.MachineEstimate.Source.HISTORY, vm.consoleState.value?.total?.source)
        vm.changeConsoleLog(draft.copy(numbers = listOf(NumberDraft("SPEED", "6"))))
        runCurrent()
        assertEquals(cloud.trotter.log.strength.domain.cardio.MachineEstimate.Source.RATE, vm.consoleState.value?.total?.source)
        vm.changeConsoleLog(requireNotNull(vm.consoleDraft.value).copy(secondsText = "27:00", atGoalText = "2.5", atGoalEdited = true))
        runCurrent()
        assertEquals(cloud.trotter.log.strength.domain.cardio.MachineEstimate.Source.READING, vm.consoleState.value?.total?.source)
    }
    @Test fun `console Save keeps an open strength workout until Finish`() = runTest(dispatcher) {
        val plan = prepare(mixed = true)
        repo.startRun(plan, "A")
        val vm = readyVm()
        val warmUp = requireNotNull(vm.uiState.value.warmUp)
        assertEquals(vm.uiState.value.runId, warmUp.runId)
        assertFalse(warmUp.startsCardio)
        vm.closeRoutine(RoutineKind.WARM_UP)
        runCurrent()
        vm.changeConsoleLog(open(vm).copy(effort = "GOOD"))
        vm.saveConsoleLog()
        runCurrent()
        assertNull(vm.finisher.receipt.value)
        assertNotNull(repo.openRunFlow.first())
        assertTrue(vm.uiState.value.canFinish)
        vm.completeDay()
        runCurrent()
        assertNotNull(vm.finisher.receipt.value)
    }

    @Test fun `selecting a Cancel kept drafts own day keeps its values and another day clears it`() = runTest(dispatcher) {
        val plan = prepare()
        val handle = SavedStateHandle(mapOf(DayViewModel.KEY_VIEW_SELECTION to DaySelection(plan, "B")))
        val vm = readyVm(handle)
        val draft = ConsoleLogDraft.create(plan, "A", block, DistanceUnit.MI).copy(note = "keep", secondsText = "26:00")
        // Restore the kept draft and select its day before the old day flow catches up.
        handle[DayViewModel.KEY_CONSOLE_LOG] = draft
        vm.selectDay(DaySelection(plan, "A"))
        runCurrent()
        assertEquals(draft, vm.consoleDraft.value)
        assertFalse(vm.consoleOpen.value)
        vm.selectDay(DaySelection(plan, "B"))
        runCurrent()
        assertNull(vm.consoleDraft.value)
    }

    @Test fun `missing day after stamping fails and keeps stable stamps for retry`() = runTest(dispatcher) {
        prepare()
        val vm = readyVm()
        val draft = open(vm).copy(effort = "GOOD", note = "keep")
        vm.changeConsoleLog(draft)
        beforeProgramRead = {
            assertTrue(requireNotNull(vm.consoleDraft.value).committing)
            repo.replaceProgram(Program(listOf(ProgramDay("B", "Lifting", "", listOf(ProgramExercise("bb_bench"))))))
        }
        vm.saveConsoleLog()
        runCurrent()
        assertTrue(vm.consoleFailed.value)
        assertFalse(vm.consoleSaving.value)
        assertTrue(vm.consoleOpen.value)
        val stamped = draft.copy(committing = true, startedAt = now - 1500_000L, completedAt = now)
        assertEquals(stamped, vm.consoleDraft.value)
        vm.changeConsoleLog(stamped.copy(note = "editable"))
        assertEquals(stamped, vm.consoleDraft.value)
        assertTrue(repo.history.cardioSessionsFlow.first().isEmpty())
    }

    @Test fun `restoring an invalid committing draft keeps stable stamps`() = runTest(dispatcher) {
        val plan = prepare()
        val draft = ConsoleLogDraft.create(plan, "A", block, DistanceUnit.MI)
            .copy(committing = true, startedAt = now - 1500_000L, completedAt = now)
        val vm = readyVm(SavedStateHandle(mapOf(DayViewModel.KEY_CONSOLE_LOG to draft)))
        assertTrue(vm.consoleFailed.value)
        assertTrue(vm.consoleOpen.value)
        assertEquals(draft, vm.consoleDraft.value)
        assertTrue(repo.history.cardioSessionsFlow.first().isEmpty())
    }

    @Test fun `restoring a committing draft with a missing day keeps stable stamps`() = runTest(dispatcher) {
        val plan = prepare()
        val draft = ConsoleLogDraft.create(plan, "removed", block, DistanceUnit.MI)
            .copy(effort = "GOOD", committing = true, startedAt = now - 1500_000L, completedAt = now)
        val vm = readyVm(SavedStateHandle(mapOf(DayViewModel.KEY_CONSOLE_LOG to draft)))
        assertTrue(vm.consoleFailed.value)
        assertTrue(vm.consoleOpen.value)
        assertEquals(draft, vm.consoleDraft.value)
        assertTrue(repo.history.cardioSessionsFlow.first().isEmpty())
    }

    @Test fun `restoring a committing draft during another execution keeps stable stamps`() = runTest(dispatcher) {
        val plan = prepare()
        val road = block.copy(activity = CardioActivity.ROAD_RUN)
        repo.replaceProgram(Program(listOf(ProgramDay("A", "Running", "", emptyList(), cardioBlock = road))))
        val handle = SavedStateHandle()
        val first = readyVm(handle)
        first.startCardio()
        runCurrent()
        assertTrue(first.executionActive)
        first.viewModelScope.cancel()
        val draft = ConsoleLogDraft.create(plan, "A", block, DistanceUnit.MI)
            .copy(effort = "GOOD", committing = true, startedAt = now - 1500_000L, completedAt = now)
        handle[DayViewModel.KEY_CONSOLE_LOG] = draft
        val restored = readyVm(handle)
        assertTrue(restored.executionActive)
        assertTrue(restored.consoleFailed.value)
        assertTrue(restored.consoleOpen.value)
        assertEquals(draft, restored.consoleDraft.value)
        assertTrue(repo.history.cardioSessionsFlow.first().isEmpty())
    }

    private suspend fun seedEstimate(plan: Long, daysAgo: Int, level: Double, metres: Int,
                                     role: CardioRole = CardioRole.WORK) {
        val completed = now - daysAgo * 86_400_000L
        repo.logCardioSession(cloud.trotter.log.strength.data.db.entity.CardioSessionEntity(dayId = null,
            mode = "TREADMILL", hard = false, label = "Treadmill run", startedAt = completed - 1500_000L,
            completedAt = completed, seconds = 1500, stepsCompleted = 1, planId = plan, activity = block.activity.name,
            consoleJson = ConsoleReadoutJson.encode(ConsoleReadout(numbers = mapOf(MachineNumber.LEVEL to level)))),
            listOf(cloud.trotter.log.strength.domain.cardio.ManualCardio.result(1500, metres).let {
                it.copy(spec = it.spec.copy(role = role))
            }), finishDay = false)
    }

    @Test fun `old exact level does not override recent neighboring levels and non WORK sets are excluded`() = runTest(dispatcher) {
        val plan = prepare()
        seedEstimate(plan, 60, 8.0, 9000)
        seedEstimate(plan, 2, 6.0, 3000)
        seedEstimate(plan, 1, 10.0, 3600)
        seedEstimate(plan, 0, 8.0, 8000, role = CardioRole.WARMUP)
        val vm = readyVm()
        vm.changeConsoleLog(open(vm).copy(numbers = listOf(NumberDraft("LEVEL", "8"))))
        runCurrent()
        assertEquals(3300, vm.consoleState.value?.total?.value)
        assertEquals(2, vm.consoleState.value?.historyCount)
    }

    @Test fun `without recent history only the newest ten sessions participate in level selection`() = runTest(dispatcher) {
        val plan = prepare()
        seedEstimate(plan, 80, 8.0, 9000)
        repeat(10) { seedEstimate(plan, 60 - it, 7.0, 3000) }
        val vm = readyVm()
        vm.changeConsoleLog(open(vm).copy(numbers = listOf(NumberDraft("LEVEL", "8"))))
        runCurrent()
        assertEquals(3000, vm.consoleState.value?.total?.value)
        assertEquals(3, vm.consoleState.value?.historyCount)
    }

    private suspend fun prepareLadder(level: Int = 1): Long {
        val plan = prepare()
        val block = cloud.trotter.log.strength.domain.progression.RunWalkLadder.block(level, CardioActivity.TREADMILL_RUN)
        repo.replaceProgram(Program(listOf(
            ProgramDay("A", "Running", "", emptyList(), cardioBlock = block,
                cardioRule = cloud.trotter.log.strength.domain.progression.CardioRule(ladderLevel = level)),
            ProgramDay("B", "Lifting", "", listOf(ProgramExercise("bb_bench"))),
        )))
        return plan
    }

    @Test fun `ladder 10 of 10 plus Easy earns a credit on the first judgment`() = runTest(dispatcher) {
        val plan = prepareLadder()
        val vm = readyVm()
        vm.changeConsoleLog(open(vm).copy(effort = "EASY", secondsText = "25:30"))
        vm.saveConsoleLog()
        runCurrent()
        val rule = cloud.trotter.log.strength.data.serialization.CardioRuleJson.decode(db.programDao().day(plan, "A")!!.cardioRuleJson)
        assertEquals(1, rule?.credits)
        assertEquals(1, rule?.ladderLevel)
        val session = repo.history.cardioSessionsFlow.first().single()
        assertEquals(1530, session.seconds)
        assertEquals(20, session.stepsCompleted)
        assertTrue(repo.history.cardioSetsFor(session.id).all { it.status == CardioSetStatus.FINISHED })
    }

    @Test fun `ladder 9 of 10 repeats with a whole uncompleted round`() = runTest(dispatcher) {
        val plan = prepareLadder()
        val vm = readyVm()
        vm.changeConsoleLog(open(vm).copy(effort = "EASY", rounds = 9, secondsText = "22:30"))
        vm.saveConsoleLog()
        runCurrent()
        val rule = cloud.trotter.log.strength.data.serialization.CardioRuleJson.decode(db.programDao().day(plan, "A")!!.cardioRuleJson)
        assertEquals(0, rule?.credits)
        assertEquals(1, rule?.ladderLevel)
        val session = repo.history.cardioSessionsFlow.first().single()
        assertEquals(18, session.stepsCompleted)
        assertEquals(2, repo.history.cardioSetsFor(session.id).count { it.status == CardioSetStatus.SKIPPED })
    }

    @Test fun `ladder Hard drops a level at commit`() = runTest(dispatcher) {
        val plan = prepareLadder(level = 2)
        val vm = readyVm()
        vm.changeConsoleLog(open(vm).copy(effort = "HARD"))
        vm.saveConsoleLog()
        runCurrent()
        val rule = cloud.trotter.log.strength.data.serialization.CardioRuleJson.decode(db.programDao().day(plan, "A")!!.cardioRuleJson)
        assertEquals(1, rule?.ladderLevel)
        assertEquals(0, rule?.credits)
    }

    @Test fun `machine past session saves console numbers with planned false and required effort`() = runTest(dispatcher) {
        prepare()
        val vm = readyVm()
        vm.openPastCardio()
        runCurrent()
        vm.savePastCardio()
        runCurrent()
        assertTrue(repo.history.cardioSessionsFlow.first().isEmpty())
        val numbers = requireNotNull(vm.pastConsoleNumbers.value)
        vm.changePastConsoleNumbers(numbers.copy(numbers = listOf(NumberDraft("INCLINE", "1")), custom = listOf(CustomDraft("Calories", "120"))))
        vm.setPastCardioEffort(CardioEffort.GOOD)
        vm.savePastCardio()
        runCurrent()
        val session = repo.history.cardioSessionsFlow.first().single()
        val console = ConsoleReadoutJson.decode(requireNotNull(session.consoleJson))
        assertFalse(console.planned)
        assertEquals(1.0, console.numbers[MachineNumber.INCLINE])
        assertEquals(listOf(CustomNumber("Calories", 120.0)), console.custom)
        assertEquals("GOOD", session.effort)
    }

    @Test fun `stairs commit estimated steps and never start a timer`() = runTest(dispatcher) {
        prepare()
        val stairs = block.copy(activity = CardioActivity.STAIR_CLIMBER)
        repo.replaceProgram(Program(listOf(ProgramDay("A", "Stairs", "", emptyList(), cardioBlock = stairs))))
        val vm = readyVm()
        vm.changeConsoleLog(open(vm).copy(effort = "GOOD", numbers = listOf(NumberDraft("STEP_RATE", "60"))))
        vm.saveConsoleLog()
        runCurrent()
        val session = repo.history.cardioSessionsFlow.first().single()
        assertEquals("STAIR_CLIMBER", session.activity)
        val console = ConsoleReadoutJson.decode(requireNotNull(session.consoleJson))
        assertEquals(1500, console.steps)
        assertTrue(console.stepsEstimated)
        assertTrue(console.planned)
        assertNull(console.totalMetres)
        assertNull(repo.history.cardioSetsFor(session.id).single().metres)
        assertFalse(vm.executionActive)
        assertNotNull(vm.finisher.receipt.value)
    }

    @Test fun `stairs past session restores steps under its own key and requires effort`() = runTest(dispatcher) {
        prepare()
        repo.replaceProgram(Program(listOf(ProgramDay("A", "Stairs", "", emptyList(),
            cardioBlock = block.copy(activity = CardioActivity.STAIR_CLIMBER)))))
        val handle = SavedStateHandle()
        val first = readyVm(handle)
        first.openPastCardio()
        runCurrent()
        first.changePastConsoleSteps(ConsoleStepsDraft("1200"))
        first.viewModelScope.cancel()
        val parcel = Parcel.obtain()
        val restoredHandle = try {
            parcel.writeBundle(handle.savedStateProvider().saveState())
            parcel.setDataPosition(0)
            SavedStateHandle.createHandle(parcel.readBundle(ConsoleStepsDraft::class.java.classLoader), null)
        } finally { parcel.recycle() }
        val vm = readyVm(restoredHandle)
        assertEquals(ConsoleStepsDraft("1200"), vm.pastConsoleSteps.value)
        vm.savePastCardio()
        runCurrent()
        assertTrue(repo.history.cardioSessionsFlow.first().isEmpty())
        vm.setPastCardioEffort(CardioEffort.GOOD)
        vm.savePastCardio()
        runCurrent()
        val session = repo.history.cardioSessionsFlow.first().single()
        assertEquals(ConsoleReadout(steps = 1200), ConsoleReadoutJson.decode(requireNotNull(session.consoleJson)))
        assertNull(repo.history.cardioSetsFor(session.id).single().metres)
    }

}
