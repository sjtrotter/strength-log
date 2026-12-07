package cloud.trotter.log.strength.ui.day

import cloud.trotter.log.strength.data.writeTestRows
import android.content.Context
import android.view.View
import androidx.activity.OnBackPressedDispatcher
import androidx.activity.compose.LocalOnBackPressedDispatcherOwner
import androidx.compose.material3.Text
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.navigation.NavType
import androidx.navigation.NavHostController
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.rememberNavController
import androidx.navigation.navArgument
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import cloud.trotter.log.strength.rest.PhoneRestController
import cloud.trotter.log.strength.rest.NoOpRestRuntime
import cloud.trotter.log.strength.data.TrackerRepository
import cloud.trotter.log.strength.data.storeTestRows
import cloud.trotter.log.strength.data.db.StrengthDatabase
import cloud.trotter.log.strength.data.db.entity.Slot
import cloud.trotter.log.strength.data.prefs.SettingsStore
import cloud.trotter.log.strength.domain.model.CardioActivity
import cloud.trotter.log.strength.domain.model.CardioBlock
import cloud.trotter.log.strength.domain.model.CardioRole
import cloud.trotter.log.strength.domain.model.CardioSetSpec
import cloud.trotter.log.strength.domain.model.Measure
import cloud.trotter.log.strength.domain.model.LoggedSet
import cloud.trotter.log.strength.domain.model.PrescribedTarget
import cloud.trotter.log.strength.domain.model.Prescription
import cloud.trotter.log.strength.domain.model.Program
import cloud.trotter.log.strength.domain.model.ProgramDay
import cloud.trotter.log.strength.domain.model.ProgramDayKind
import cloud.trotter.log.strength.domain.model.ProgramExercise
import cloud.trotter.log.strength.domain.model.SetKind
import cloud.trotter.log.strength.transfer.health.SessionPublisher
import cloud.trotter.log.strength.ui.DayRoute
import cloud.trotter.log.strength.ui.Routes
import cloud.trotter.log.strength.ui.log.share.ShareCardService
import cloud.trotter.log.strength.ui.theme.AppTheme
import cloud.trotter.log.strength.ui.today.TodayActions
import cloud.trotter.log.strength.ui.today.TodayScreen
import cloud.trotter.log.strength.ui.today.TodayViewModel
import cloud.trotter.log.strength.time.CivilTime
import cloud.trotter.log.strength.time.CivilTimeSource
import java.io.File
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w411dp-h891dp")
class DayRouteNavigationTest {
    @get:Rule val rule = createComposeRule()

    private val storageDispatcher = StandardTestDispatcher()
    private lateinit var db: StrengthDatabase
    private lateinit var settings: SettingsStore
    private lateinit var repo: TrackerRepository
    private lateinit var storeScope: CoroutineScope
    private lateinit var viewModel: DayViewModel
    private lateinit var todayViewModel: TodayViewModel
    private lateinit var navController: NavHostController
    private lateinit var backDispatcher: OnBackPressedDispatcher
    private lateinit var view: View
    private val alarm = RecordingAlarm()

    @Before
    fun setUp() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        db = Room.inMemoryDatabaseBuilder(context, StrengthDatabase::class.java)
            .allowMainThreadQueries()
            .setQueryCoroutineContext(storageDispatcher)
            .build()
        storeScope = CoroutineScope(storageDispatcher + Job())
        val dataStore = PreferenceDataStoreFactory.create(scope = storeScope) {
            File.createTempFile("day-route", ".preferences_pb")
        }
        settings = SettingsStore(dataStore)
        repo = TrackerRepository(db, db.programDao(), db.sessionDao(), db.customExerciseDao(), settings)
    }

    @After
    fun tearDown() {
        if (::viewModel.isInitialized) viewModel.viewModelScope.cancel()
        if (::todayViewModel.isInitialized) todayViewModel.viewModelScope.cancel()
        storeScope.cancel()
        storageDispatcher.scheduler.runCurrent()
        db.close()
    }

    @Test
    fun systemBackPopsDuringCardio() = assertBackPops(timedReps = false, systemBack = true)

    @Test
    fun topBarBackPopsDuringCardio() = assertBackPops(timedReps = false, systemBack = false)

    @Test
    fun systemBackPopsDuringCardioIntervals() =
        assertBackPops(timedReps = false, systemBack = true, intervals = true)

    @Test
    fun topBarBackPopsDuringCardioIntervals() =
        assertBackPops(timedReps = false, systemBack = false, intervals = true)

    @Test
    fun systemBackPopsDuringTimedReps() = assertBackPops(timedReps = true, systemBack = true)

    @Test
    fun topBarBackPopsDuringTimedReps() = assertBackPops(timedReps = true, systemBack = false)

    @Test
    fun todayCardioLinkOpensItsPlanWhileAnotherPlanIsSelected() {
        var displayedPlan = 0L
        runTest(storageDispatcher) {
            repo.replaceProgram(Program(listOf(
                ProgramDay("A", "Strength", "", listOf(ProgramExercise("bb_back_squat"))),
                ProgramDay("C1", "Cardio", "", emptyList(), kind = ProgramDayKind.CARDIO,
                    cardioBlock = CardioBlock(CardioActivity.TRACK_RUN, listOf(
                        CardioSetSpec(CardioRole.WORK, Measure.Time(120)),
                    ))),
            )))
            val planId = requireNotNull(repo.plans.selectedPlanIdFlow.first())
            val slot = repo.plans.slotsFor(planId, "A").first().single().programExerciseId
            val planned = listOf(LoggedSet(100.0, 5, SetKind.WORK))
            db.storeTestRows("A", slot, Slot.MAIN, planned)
            val runId = requireNotNull(repo.dayTracksFlow(planId, "A").first().runId)
            repo.writeTestRows(runId, "A", slot, Slot.MAIN, planned.map { it.copy(done = true) })
            val otherPlan = repo.plans.duplicatePlan(planId, "Other")
            repo.plans.selectPlan(otherPlan)
            assertEquals(otherPlan, repo.plans.selectedPlanIdFlow.first())
            displayedPlan = planId
        }
        rule.runOnUiThread {
            todayViewModel = TodayViewModel(repo, object : CivilTimeSource {
                override val civilTime = flowOf(CivilTime.now())
                override fun refresh() = Unit
            }, SavedStateHandle(), phoneRest = PhoneRestController(settings, NoOpRestRuntime),
                plans = repo.plans,
                historyRepository = repo.history,
            )
        }
        rule.setContent { AppTheme {
            navController = rememberNavController()
            NavHost(navController, startDestination = Routes.TODAY) {
                composable(Routes.TODAY) {
                    val state by todayViewModel.uiState.collectAsStateWithLifecycle()
                    TodayScreen(state, TodayActions(
                        onStart = { navController.navigate(Routes.day(it.dayId, it.planId)) },
                        onOpenCardio = { navController.navigate(Routes.day(it.dayId, it.planId)) },
                        onOpenSettings = {}, onSetUpProgram = {},
                        onToggleOtherDays = todayViewModel::toggleOtherDays,
                    ))
                }
                listOf(Routes.DAY_WITH_ID, Routes.DAY_IN_PLAN).forEach { route ->
                    composable(route, arguments = listOf(
                        navArgument(Routes.DAY_ID_ARG) { type = NavType.StringType },
                        navArgument(Routes.DAY_PLAN_ID_ARG) {
                            type = NavType.StringType
                            nullable = true
                            defaultValue = null
                        },
                    )) { entry ->
                        val context = ApplicationProvider.getApplicationContext<Context>()
                        viewModel = remember(entry) {
                            DayViewModel(repo, SessionPublisher.NoOp, ShareCardService(context, repo.history, settings = settings),
                                SavedStateHandle(mapOf(
                                    Routes.DAY_ID_ARG to entry.arguments?.getString(Routes.DAY_ID_ARG),
                                    Routes.DAY_PLAN_ID_ARG to entry.arguments?.getString(Routes.DAY_PLAN_ID_ARG),
                                )), FixedClock, alarm, PhoneRestController(settings, NoOpRestRuntime), settings = settings,
                                plans = repo.plans,
                                catalog = repo.catalog,
                                historyRepository = repo.history,
                            )
                        }
                        DayRoute(
                            onCreateExercise = {}, onSetUpProgram = {},
                            onFinishSession = { navController.popBackStack() },
                            viewModel = viewModel,
                        )
                    }
                }
            }
        } }
        awaitState {
            rule.runOnIdle { todayViewModel.uiState.value.otherDays.any { it.planId == displayedPlan && it.dayId == "C1" } }
        }
        rule.runOnIdle { assertEquals(displayedPlan, todayViewModel.uiState.value.resume?.planId) }

        rule.onNodeWithText("Other days").performClick()
        rule.onNodeWithText("My plan · Day C1").performClick()
        awaitState {
            rule.runOnIdle { ::viewModel.isInitialized && !viewModel.uiState.value.loading }
        }

        rule.runOnIdle {
            assertEquals(displayedPlan.toString(), navController.currentBackStackEntry?.arguments?.getString(Routes.DAY_PLAN_ID_ARG))
            assertEquals(displayedPlan, viewModel.uiState.value.planId)
            assertEquals("C1", viewModel.uiState.value.viewDayId)
            assertNotNull(viewModel.uiState.value.cardio?.block)
            assertFalse(viewModel.uiState.value.isProgramDay)
        }
    }

    private fun assertBackPops(timedReps: Boolean, systemBack: Boolean, intervals: Boolean = false) {
        runTest(storageDispatcher) {
            repo.replaceProgram(Program(listOf(ProgramDay(
                "A", "Workout", "",
                exercises = if (timedReps) listOf(ProgramExercise(
                    "pushup", targetSets = 2, prescription = Prescription(PrescribedTarget.RepsInTime(120, 40)),
                )) else emptyList(),
                cardioBlock = if (timedReps) null else CardioBlock(CardioActivity.TRACK_RUN, buildList {
                    add(CardioSetSpec(CardioRole.WORK, Measure.Time(120)))
                    if (intervals) add(CardioSetSpec(CardioRole.RECOVERY, Measure.Time(120)))
                }),
            ))))
        }
        rule.runOnUiThread {
            val context = ApplicationProvider.getApplicationContext<Context>()
            viewModel = DayViewModel(
                repo, SessionPublisher.NoOp, ShareCardService(context, repo.history, settings = settings), SavedStateHandle(),
                FixedClock, alarm, PhoneRestController(settings, NoOpRestRuntime),
                settings = settings,
                plans = repo.plans,
                catalog = repo.catalog,
                historyRepository = repo.history,
            )
        }
        rule.setContent {
            AppTheme {
                navController = rememberNavController()
                backDispatcher = requireNotNull(LocalOnBackPressedDispatcherOwner.current).onBackPressedDispatcher
                NavHost(navController, startDestination = Routes.TODAY) {
                    composable(Routes.TODAY) { Text("Today") }
                    composable(Routes.DAY) {
                        view = LocalView.current
                        DayRoute(
                            onCreateExercise = {}, onSetUpProgram = {},
                            onFinishSession = { navController.popBackStack() },
                            viewModel = viewModel,
                        )
                    }
                }
            }
        }
        rule.runOnIdle { navController.navigate(Routes.DAY) }
        awaitState {
            rule.runOnIdle {
                val state = viewModel.uiState.value
                !state.loading && if (timedReps) state.exercises.firstOrNull()?.rows?.isNotEmpty() == true
                else state.cardio?.block != null
            }
        }
        if (timedReps) {
            rule.runOnIdle { viewModel.startWorkout() }
            awaitState { rule.runOnIdle { viewModel.uiState.value.runOpen } }
        }
        rule.runOnIdle {
            if (timedReps) {
                val card = viewModel.uiState.value.exercises.single()
                viewModel.startTimedRep(card.programExerciseId, card.focusIndex)
            } else viewModel.startCardio()
        }
        awaitState {
            rule.runOnIdle {
                val state = viewModel.uiState.value
                if (timedReps) state.timedRepRunning else state.cardio?.run?.running == true
            }
        }
        rule.runOnIdle {
            assertTrue(viewModel.executionActive)
            assertNull(viewModel.finisher.receipt.value)
            assertNull(viewModel.uiState.value.openSheet)
            assertTrue(view.keepScreenOn)
            if (timedReps || intervals) assertNotNull(alarm.deadline)
            else assertNull(alarm.deadline)
        }

        val deadlineBeforeBack = rule.runOnIdle { alarm.deadline }
        if (systemBack) rule.runOnUiThread { backDispatcher.onBackPressed() }
        else rule.onNodeWithContentDescription("Back").performClick()
        rule.waitForIdle()

        rule.runOnIdle {
            assertEquals(Routes.TODAY, navController.currentDestination?.route)
            assertFalse(view.keepScreenOn)
            assertEquals(deadlineBeforeBack, alarm.deadline)
        }
    }

    private fun awaitState(condition: () -> Boolean) {
        rule.mainClock.advanceTimeUntil(5_000) {
            storageDispatcher.scheduler.runCurrent()
            condition()
        }
    }

    private object FixedClock : CardioClock {
        override fun wallMillis() = 1_800_000_000_000L
        override fun elapsedRealtimeMillis() = 9_000_000L
        override fun bootCount() = 7
    }

    private class RecordingAlarm : CardioAlarm {
        var deadline: Long? = null
        override fun arm(deadlineElapsedMillis: Long, identity: String, onBoundary: () -> Unit) {
            deadline = deadlineElapsedMillis
        }
        override fun cancel() { deadline = null }
        override fun buzz() = Unit
    }
}
