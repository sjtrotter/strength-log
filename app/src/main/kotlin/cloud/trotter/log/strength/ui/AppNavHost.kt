package cloud.trotter.log.strength.ui

import cloud.trotter.log.strength.diag.LocalDiagLog
import cloud.trotter.log.strength.diag.DiagnosticsViewModel
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.isImeVisible
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.rememberCoroutineScope
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.launch
import java.io.IOException
import androidx.activity.compose.LocalActivity
import androidx.core.app.ActivityCompat
import cloud.trotter.log.strength.run.LocationAnswer
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.produceState
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import android.Manifest
import android.os.Build
import android.content.pm.PackageManager
import androidx.core.content.ContextCompat
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import androidx.navigation.NavType
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.currentBackStackEntryAsState
import androidx.navigation.compose.rememberNavController
import androidx.navigation.navArgument
import dagger.hilt.android.lifecycle.HiltViewModel
import cloud.trotter.log.strength.R
import cloud.trotter.log.strength.data.prefs.SettingsStore
import cloud.trotter.log.strength.domain.model.MovementPattern
import cloud.trotter.log.strength.ui.backup.BackupActions
import cloud.trotter.log.strength.ui.backup.BackupScreen
import cloud.trotter.log.strength.ui.backup.BackupViewModel
import cloud.trotter.log.strength.ui.components.LoadingState
import cloud.trotter.log.strength.ui.components.backGesturePreview
import cloud.trotter.log.strength.ui.components.rememberBackGestureProgress
import cloud.trotter.log.strength.ui.customexercise.CustomExerciseActions
import cloud.trotter.log.strength.ui.customexercise.CustomExerciseScreen
import cloud.trotter.log.strength.ui.customexercise.CustomExerciseViewModel
import cloud.trotter.log.strength.ui.preview.PreviewActions
import cloud.trotter.log.strength.ui.preview.PreviewScreen
import cloud.trotter.log.strength.ui.preview.PreviewViewModel
import cloud.trotter.log.strength.ui.day.WorkoutConflictDialog
import cloud.trotter.log.strength.ui.day.DayActions
import cloud.trotter.log.strength.ui.day.DayEditActions
import cloud.trotter.log.strength.ui.day.DayScreen
import cloud.trotter.log.strength.ui.day.LocalSprintElapsedMillis
import cloud.trotter.log.strength.ui.day.DaySelection
import cloud.trotter.log.strength.ui.day.DayViewModel
import cloud.trotter.log.strength.ui.licenses.LicenseEntry
import cloud.trotter.log.strength.ui.licenses.LicensesScreen
import cloud.trotter.log.strength.ui.log.LogActions
import cloud.trotter.log.strength.ui.log.LogScreen
import cloud.trotter.log.strength.ui.log.LogViewModel
import cloud.trotter.log.strength.ui.navigation.AppNavigationBar
import cloud.trotter.log.strength.ui.navigation.TopLevelDestination
import cloud.trotter.log.strength.ui.navigation.finishWorkout
import cloud.trotter.log.strength.ui.navigation.legacyPlanDestination
import cloud.trotter.log.strength.ui.navigation.navigateToTopLevel
import cloud.trotter.log.strength.ui.plan.PlanActions
import cloud.trotter.log.strength.ui.plan.PlanScreen
import cloud.trotter.log.strength.ui.plan.PlansActions
import cloud.trotter.log.strength.ui.plan.PlansScreen
import cloud.trotter.log.strength.ui.plan.PlansViewModel
import cloud.trotter.log.strength.ui.plan.PlanViewModel
import cloud.trotter.log.strength.ui.setup.SetupActions
import cloud.trotter.log.strength.ui.you.YouActions
import cloud.trotter.log.strength.ui.you.YouScreen
import cloud.trotter.log.strength.ui.you.YouViewModel
import cloud.trotter.log.strength.ui.setup.SetupScreen
import cloud.trotter.log.strength.ui.setup.SetupViewModel
import cloud.trotter.log.strength.ui.today.TodayActions
import cloud.trotter.log.strength.ui.today.TodayScreen
import cloud.trotter.log.strength.ui.today.TodayViewModel
import cloud.trotter.log.strength.ui.wizard.SetupFlowActions
import cloud.trotter.log.strength.ui.wizard.SetupFlowScreen
import cloud.trotter.log.strength.ui.wizard.SetupFlowViewModel
import java.time.LocalDate
import javax.inject.Inject
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.take
import kotlinx.coroutines.withContext

/**
 * Single-activity nav graph (spec §8.1, brief D1): setup at `wizard` (first run / new plan),
 * `today` (overview), `plans` (plans list), `plan/{planId}` (one plan's days),
 * `preview/{planId}/{dayId}` (day preview), and `day` / `dayplan` (workout).
 * The plan-scoped workout's `/edit` route opens its editor once. `setup` is
 * the gear, `customExercise` creates exercises, and `log` shows history.
 * Today, Log, and Plans share the navigation bar; all other destinations hide it.
 * The legacy plain `plan` destination redirects restored back stacks to Plans.
 */
object Routes {
    const val TODAY = "today"
    const val DAY = "day"
    const val DAY_ID_ARG = "dayId"
    const val DAY_PLAN_ID_ARG = "dayPlanId"
    // Kept byte-for-byte: a back stack saved by an older version names this
    // destination by its route, and restoring it after an update must still
    // find it. A day that carries its plan uses DAY_IN_PLAN instead.
    const val DAY_WITH_ID = "$DAY/{$DAY_ID_ARG}"
    const val DAY_IN_PLAN = "dayplan/{$DAY_PLAN_ID_ARG}/{$DAY_ID_ARG}"
    const val DAY_EDITOR_ARG = "openEditor"
    const val DAY_EDIT_IN_PLAN = "dayplan/{$DAY_PLAN_ID_ARG}/{$DAY_ID_ARG}/edit"
    fun day(dayId: String, planId: Long? = null, openEditor: Boolean = false) =
        if (planId == null) "$DAY/$dayId" else "dayplan/$planId/$dayId" + if (openEditor) "/edit" else ""
    // Back stacks saved by older releases still name this route.
    const val WIZARD = "wizard"
    const val YOU = "you"
    const val SETUP = "setup"
    const val SETUP_REST = "setup?rest=true"
    const val LOG = "log"
    const val PLAN = "plan" // Compatibility for back stacks saved before the Plans tab.
    const val PLAN_ID_ARG = "planId"
    const val PLAN_IN_PLANS = "plan/{$PLAN_ID_ARG}"
    const val PREVIEW = "preview/{$PLAN_ID_ARG}/{$DAY_ID_ARG}"
    fun plan(planId: Long) = "plan/$planId"
    fun preview(selection: DaySelection) = "preview/${requireNotNull(selection.planId)}/${selection.dayId}"
    const val PLANS = "plans"
    const val BACKUP = "backup"
    const val LICENSES = "licenses"

    const val CUSTOM_EXERCISE = "customExercise"
    const val CUSTOM_EXERCISE_PATTERN_ARG = "pattern"
    const val CUSTOM_EXERCISE_ROUTE = "$CUSTOM_EXERCISE?$CUSTOM_EXERCISE_PATTERN_ARG={$CUSTOM_EXERCISE_PATTERN_ARG}"

    /**
     * Public entry point for custom exercise creation (D1: a route, not a
     * sheet, since it's reachable from two places). [pattern] pre-selects the
     * form's movement pattern for the day edit picker's "＋ Create exercise"
     * context; Setup calls this with `null`.
     */
    fun customExercise(pattern: MovementPattern? = null): String =
        if (pattern == null) CUSTOM_EXERCISE else "$CUSTOM_EXERCISE?$CUSTOM_EXERCISE_PATTERN_ARG=${pattern.name}"
}

/**
 * Resolves whether the app opens on [Routes.WIZARD] or [Routes.TODAY] from
 * [SettingsStore.wizardCompleteFlow] (D1). `null` means "not resolved
 * yet" — [AppNavHost] draws
 * [cloud.trotter.log.strength.ui.components.LoadingState] until then, so
 * the graph is never built with the wrong start destination and then
 * re-navigated (no flicker-navigation after compose).
 *
 * Every way into the app — launcher, a day-specific launcher alias, the
 * home-screen widget's tap target — is a plain ACTION_MAIN launch of
 * [cloud.trotter.log.strength.MainActivity] with no route extra, so they all
 * land wherever this resolves. After setup, that landing is Today: orientation
 * first, the editor a tap away.
 *
 * [take] latches the *first* resolved value: this is only the initial
 * screen, and after that explicit navigation drives every transition. Without
 * the latch, first-run Start flipping wizardComplete false→true would
 * rebuild the NavHost with a new start destination (resetting the back stack)
 * at the same instant [SetupFlowRoute] explicitly navigates away — the
 * double-navigation D1 warns against.
 */
@HiltViewModel
class StartDestinationViewModel @Inject constructor(settings: SettingsStore) : ViewModel() {
    val startDestination: StateFlow<String?> = settings.wizardCompleteFlow
        .map { complete -> if (complete) Routes.TODAY else Routes.WIZARD }
        .take(1)
        .stateIn(viewModelScope, SharingStarted.Eagerly, null)
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun ImeDiagnostics() {
    val diagLog = LocalDiagLog.current
    val imeVisible = WindowInsets.isImeVisible
    val latestIme = androidx.compose.runtime.rememberUpdatedState(imeVisible)
    LaunchedEffect(diagLog) {
        snapshotFlow { latestIme.value }.distinctUntilChanged().collect {
            diagLog.log("ime", "visible" to it)
        }
    }
}

/**
 * Hosts the app graph and its three top-level bar destinations; the workout
 * and every other destination hide the bar.
 */
@Composable
fun AppNavHost(startViewModel: StartDestinationViewModel = hiltViewModel()) {
    val diagLog = LocalDiagLog.current
    ImeDiagnostics()
    val destination by startViewModel.startDestination.collectAsStateWithLifecycle()
    val start = destination
    if (start == null) {
        // Fast destination reads stay blank for the shared reveal delay.
        Surface(modifier = Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
            LoadingState(
                stringResource(R.string.screen_loading),
                Modifier.windowInsetsPadding(WindowInsets.safeDrawing),
            )
        }
        return
    }

    val navController = rememberNavController()
    val currentBackStackEntry by navController.currentBackStackEntryAsState()
    val currentRoute = currentBackStackEntry?.destination?.route
    LaunchedEffect(currentRoute) {
        currentRoute?.let { diagLog.log("screen", "route" to it) }
    }
    Scaffold(
        contentWindowInsets = WindowInsets(0),
        bottomBar = {
            if (TopLevelDestination.showsBarOn(currentRoute)) {
                AppNavigationBar(navController)
            }
        },
    ) { innerPadding ->
        NavHost(
            navController = navController,
            startDestination = start,
            modifier = Modifier.padding(innerPadding).consumeWindowInsets(innerPadding),
            enterTransition = { routeEnterTransition },
            exitTransition = { routeExitTransition },
            popEnterTransition = { routePopEnterTransition },
            popExitTransition = { routePopExitTransition },
        ) {
        composable(Routes.TODAY) {
            TodayRoute(
                // launchSingleTop: a double-tap on START is one workout, not two
                // stacked copies of it to back out of.
                onStart = { navController.navigate(Routes.day(it.dayId, it.planId)) { launchSingleTop = true } },
                onOpenCardio = { navController.navigate(Routes.day(it.dayId, it.planId)) },
                onOpenPreview = { navController.navigate(Routes.preview(it)) },
                onOpenSettings = { navController.navigate(Routes.SETUP) },
                onOpenPlans = { navController.navigateToTopLevel(TopLevelDestination.PLANS) },
                onSetUpProgram = { navController.navigate(Routes.WIZARD) },
            )
        }
        // Pushed from Today, never the start destination, so leaving an idle
        // workout screen is a plain pop to Today.
        composable(
            route = Routes.DAY,
            enterTransition = { dayFadeThroughEnterTransition },
            exitTransition = { dayFadeThroughExitTransition },
            popEnterTransition = { dayFadeThroughEnterTransition },
            popExitTransition = { dayFadeThroughExitTransition },
        ) {
            DayRoute(
                onCreateExercise = { pattern -> navController.navigate(Routes.customExercise(pattern)) },
                onSetUpProgram = { navController.navigate(Routes.WIZARD) },
                onFinishSession = { navController.finishWorkout() },
                onEditPlan = { navController.navigate(Routes.day(it.dayId, it.planId, openEditor = true)) },
                onBack = { navController.popBackStack() },
            )
        }
        listOf(
            Routes.DAY_WITH_ID to listOf(navArgument(Routes.DAY_ID_ARG) { type = NavType.StringType }),
            Routes.DAY_EDIT_IN_PLAN to listOf(
                navArgument(Routes.DAY_PLAN_ID_ARG) { type = NavType.StringType },
                navArgument(Routes.DAY_ID_ARG) { type = NavType.StringType },
                navArgument(Routes.DAY_EDITOR_ARG) { type = NavType.BoolType; defaultValue = true },
            ),
            Routes.DAY_IN_PLAN to listOf(
                navArgument(Routes.DAY_PLAN_ID_ARG) { type = NavType.StringType },
                navArgument(Routes.DAY_ID_ARG) { type = NavType.StringType },
            ),
        ).forEach { (route, arguments) ->
            composable(route = route, arguments = arguments) {
                DayRoute(
                    onCreateExercise = { pattern -> navController.navigate(Routes.customExercise(pattern)) },
                    onSetUpProgram = { navController.navigate(Routes.WIZARD) },
                    onFinishSession = { navController.finishWorkout() },
                    onEditPlan = { navController.navigate(Routes.day(it.dayId, it.planId, openEditor = true)) },
                    onBack = { navController.popBackStack() },
                )
            }
        }
        composable(Routes.WIZARD) {
            SetupFlowRoute(
                onFinished = {
                    // Clear both first-run and new-plan setup stacks. The new
                    // plan is selected, and Today shows its next day.
                    navController.navigate(Routes.TODAY) {
                        popUpTo(0) { inclusive = true }
                    }
                },
                onExit = { navController.popBackStack() },
            )
        }
        composable(
            route = Routes.CUSTOM_EXERCISE_ROUTE,
            arguments = listOf(
                navArgument(Routes.CUSTOM_EXERCISE_PATTERN_ARG) {
                    type = NavType.StringType
                    nullable = true
                    defaultValue = null
                },
            ),
        ) {
            CustomExerciseRoute(onDone = { navController.popBackStack() })
        }
        composable(
            route = "${Routes.SETUP}?rest={rest}",
            arguments = listOf(navArgument("rest") { type = NavType.BoolType; defaultValue = false }),
        ) { entry ->
            SetupRoute(
                openRestTimer = entry.arguments?.getBoolean("rest") == true,
                onBack = { navController.popBackStack() },
                onCreateCustomExercise = { navController.navigate(Routes.customExercise(null)) },
                onOpenBackup = { navController.navigate(Routes.BACKUP) },
                onOpenLicenses = { navController.navigate(Routes.LICENSES) },
            )
        }
        // The empty journal's START leaves nothing behind it: popping LOG before
        // pushing DAY means backing out of the workout lands on Today, not on
        // the empty list the lifter just left.
        composable(Routes.LOG) {
            LogRoute(
                onStartSession = {
                    navController.navigate(Routes.DAY) { popUpTo(Routes.TODAY) }
                },
                onSetUpProgram = { navController.navigate(Routes.WIZARD) },
                onOpenBackup = { navController.navigate(Routes.BACKUP) },
            )
        }
        legacyPlanDestination(navController)
        composable(Routes.PLAN_IN_PLANS, arguments = listOf(
            navArgument(Routes.PLAN_ID_ARG) { type = NavType.StringType },
        )) {
            PlanRoute(
                onOpenDay = { navController.navigate(Routes.preview(it)) },
                onOpenPlans = { navController.popBackStack() },
                onSetUpProgram = { navController.navigate(Routes.WIZARD) },
            )
        }
        composable(Routes.PREVIEW, arguments = listOf(
            navArgument(Routes.PLAN_ID_ARG) { type = NavType.StringType },
            navArgument(Routes.DAY_ID_ARG) { type = NavType.StringType },
        )) {
            PreviewRoute(
                onBack = { navController.popBackStack() },
                onOpenDay = { selection, edit -> navController.navigate(Routes.day(selection.dayId, selection.planId, edit)) { launchSingleTop = true } },
            )
        }
        composable(Routes.YOU) { YouRoute(onBack = { navController.popBackStack() }) }
        composable(Routes.PLANS) {
            PlansRoute(
                onOpenYou = { navController.navigate(Routes.YOU) },
                onOpenPlan = { navController.navigate(Routes.plan(it)) },
                onOpenSettings = { navController.navigate(Routes.SETUP) },
                onNewPlan = { navController.navigate(Routes.WIZARD) },
            )
        }
        composable(Routes.BACKUP) { BackupRoute(onBack = { navController.popBackStack() }) }
        composable(Routes.LICENSES) { LicensesRoute(onBack = { navController.popBackStack() }) }
        }
    }
}

/**
 * Home overview: resume the open run, preview any day, or explicitly start
 * the display plan. Shared Start handling resolves conflicts before navigation.
 */
@Composable
internal fun TodayRoute(
    onStart: (DaySelection) -> Unit,
    onOpenCardio: (DaySelection) -> Unit,
    onOpenPreview: (DaySelection) -> Unit,
    onOpenSettings: () -> Unit,
    onSetUpProgram: () -> Unit,
    onOpenPlans: () -> Unit,
    viewModel: TodayViewModel = hiltViewModel(),
) {
    val state by viewModel.uiState.collectAsStateWithLifecycle()
    val start = viewModel.workoutStart
    val conflict by start.conflict.collectAsStateWithLifecycle()
    LaunchedEffect(start) { start.navigation.collect { onStart(it) } }
    TodayScreen(state, TodayActions(
        onStart = start::start, onResume = onStart, onStartLighter = start::startLighter,
        onOpenCardio = onOpenCardio, onOpenPreview = onOpenPreview,
        onRestTaken = viewModel::takeRest, onSkipRest = onOpenPreview,
        onOpenSettings = onOpenSettings, onSetUpProgram = onSetUpProgram,
        onOpenPlans = onOpenPlans, onToggleOtherDays = viewModel::toggleOtherDays,
    ))
    WorkoutConflictDialog(conflict, start::dismiss, start::resume, start::confirmDiscard, start::discardAndStart)
}

@Composable
internal fun PreviewRoute(
    onBack: () -> Unit,
    onOpenDay: (DaySelection, Boolean) -> Unit,
    viewModel: PreviewViewModel = hiltViewModel(),
) {
    val state by viewModel.uiState.collectAsStateWithLifecycle()
    val start = viewModel.workoutStart
    val conflict by start.conflict.collectAsStateWithLifecycle()
    LaunchedEffect(start) { start.navigation.collect { onOpenDay(it, false) } }
    PreviewScreen(state, PreviewActions(onBack, { onOpenDay(viewModel.selection, true) }, viewModel::start,
        onNextTime = viewModel::setWorkingWeight,
        onCardioNextTime = viewModel::applyCardioNextTime))
    WorkoutConflictDialog(conflict, start::dismiss, start::resume, start::confirmDiscard, start::discardAndStart)
}

@Composable
private fun PlansRoute(
    onOpenYou: () -> Unit,
    onOpenPlan: (Long) -> Unit,
    onOpenSettings: () -> Unit,
    onNewPlan: () -> Unit,
    viewModel: PlansViewModel = hiltViewModel(),
) {
    val state by viewModel.uiState.collectAsStateWithLifecycle()
    LaunchedEffect(viewModel) { viewModel.createdPlan.collect { onOpenPlan(it) } }
    PlansScreen(
        state,
        PlansActions(
            onOpenYou = onOpenYou,
            onOpenPlan = onOpenPlan, onOpenSettings = onOpenSettings,
            onNewPlan = onNewPlan,
            onSelect = viewModel::select,
            onMenu = viewModel::openMenu,
            onRename = viewModel::rename,
            onRenameDraft = viewModel::setRenameDraft,
            onSaveRename = viewModel::saveRename,
            onDismissRename = viewModel::dismissRename,
            onDuplicate = viewModel::duplicate,
            onArchive = viewModel::archive,
            onRestore = viewModel::restore,
            onUseAlongside = viewModel::useAlongside,
            onPause = viewModel::pause,
            onUseOnly = viewModel::useOnly,
            onShowNewPlan = viewModel::showNewPlan,
            onStartEmpty = viewModel::startEmpty,
            onNewPlanName = viewModel::setNewPlanName,
            onCreateEmpty = viewModel::createEmpty,
            onDismissNewPlan = viewModel::dismissNewPlan,
        ),
    )
}

@Composable
private fun PlanRoute(
    onOpenDay: (DaySelection) -> Unit,
    onOpenPlans: () -> Unit,
    onSetUpProgram: () -> Unit,
    viewModel: PlanViewModel = hiltViewModel(),
) {
    val state by viewModel.uiState.collectAsStateWithLifecycle()
    PlanScreen(
        state = state,
        actions = PlanActions(
            onOpenDay = onOpenDay,
            onOpenPlans = onOpenPlans,
            onSetUpProgram = onSetUpProgram,
            onAutoApplyChange = viewModel::setAutoApply,
            onDefaultsForChange = viewModel::setDefaultsFor,
            onLightWeekChange = viewModel::setLightWeek,
            onRunCapChange = viewModel::setRunCap,
            onOfferStrengthChange = viewModel::setOfferStrengthIncreases,
            onOfferCardioChange = viewModel::setOfferCardioIncreases,
            onAddDay = viewModel::addDay,
            onAddRest = viewModel::addRest,
            onMoveDay = viewModel::moveDay,
            onDayMenu = viewModel::openDayMenu,
            onRenameDay = viewModel::renameDay,
            onRemoveDay = viewModel::removeDay,
            onDayTitleDraft = viewModel::setDayTitleDraft,
            onSaveDayDialog = viewModel::saveDayDialog,
            onDismissDayDialog = viewModel::dismissDayDialog,
            onOpenCardioGoal = viewModel::openGoal,
            onCardioGoalDraft = viewModel::changeGoalDraft,
            onOpenTestGoal = viewModel::openTestGoal,
            onTestGoalDraft = viewModel::changeTestGoalDraft,
            onSaveTestGoal = viewModel::saveTestGoal,
            onRemoveTestGoal = viewModel::removeTestGoal,
            onDismissTestGoal = viewModel::dismissTestGoal,
            onSprintGoalDraft = viewModel::changeSprintGoalDraft,
            onSaveSprintGoal = viewModel::saveSprintGoal,
            onRemoveGoal = viewModel::removeGoal,
            onOpenShuttleEntry = viewModel::openShuttleEntry,
            onShuttleEntry = viewModel::changeShuttleEntry,
            onSaveShuttleEntry = viewModel::saveShuttleEntry,
            onDismissShuttleEntry = viewModel::dismissShuttleEntry,
            onOpenGoal = viewModel::openGoal,
            onGoalDraft = viewModel::setGoalDraft,
            onSaveGoal = viewModel::saveGoal,
            onRemoveLiftGoal = viewModel::removeLiftGoal,
            onDismissGoal = viewModel::dismissGoal,
        ),
    )
}

@Composable
internal fun DayRoute(
    onCreateExercise: (MovementPattern) -> Unit,
    onSetUpProgram: () -> Unit,
    onFinishSession: () -> Unit,
    onBack: () -> Unit = onFinishSession,
    viewModel: DayViewModel = hiltViewModel(),
    onEditPlan: (DaySelection) -> Unit = {},
) {
    val state by viewModel.uiState.collectAsStateWithLifecycle()
    val dayEditState by viewModel.dayEditState.collectAsStateWithLifecycle()
    val receipt by viewModel.finisher.receipt.collectAsStateWithLifecycle()
    val receiptSides by viewModel.finisher.receiptSides.collectAsStateWithLifecycle()
    val receiptBackoffLabels by viewModel.finisher.backoffLabels.collectAsStateWithLifecycle()
    val receiptSetCounts by viewModel.finisher.receiptSetCounts.collectAsStateWithLifecycle()
    val receiptProgress by viewModel.finisher.progressState.collectAsStateWithLifecycle()
    val receiptMutation by viewModel.finisher.mutation.collectAsStateWithLifecycle()
    val pastConsoleSteps by viewModel.pastConsoleSteps.collectAsStateWithLifecycle()
    val pastConsoleNumbers by viewModel.pastConsoleNumbers.collectAsStateWithLifecycle()
    val pastCardioEffort by viewModel.pastCardioEffort.collectAsStateWithLifecycle()
    val finish by viewModel.finisher.attempt.collectAsStateWithLifecycle()
    val noteSave by viewModel.finisher.noteSave.collectAsStateWithLifecycle()
    val removedSets by viewModel.removedSets.collectAsStateWithLifecycle()
    val consoleState by viewModel.consoleState.collectAsStateWithLifecycle()
    val consoleOpen by viewModel.consoleOpen.collectAsStateWithLifecycle()
    val consoleSaving by viewModel.consoleSaving.collectAsStateWithLifecycle()
    val consoleFailed by viewModel.consoleFailed.collectAsStateWithLifecycle()
    val consoleCollision by viewModel.consoleCollision.collectAsStateWithLifecycle()
    val pastCardio by viewModel.pastCardio.collectAsStateWithLifecycle()
    val sprintTimeDraft by viewModel.sprintTimeDraft.collectAsStateWithLifecycle()
    val pastCardioSaveFailed by viewModel.pastCardioSaveFailed.collectAsStateWithLifecycle()
    val pastCardioSaving by viewModel.pastCardioSaving.collectAsStateWithLifecycle()
    val pastCardioCollision by viewModel.pastCardioCollision.collectAsStateWithLifecycle()
    // The receipt's SHARE, launched exactly the way the Log screen's is
    // (session-share brief §3): the ViewModel only ever builds the Intent, and
    // this is the call site that hands it to the chooser.
    val context = LocalContext.current
    val pendingShare by viewModel.finisher.pendingShare.collectAsStateWithLifecycle()
    val gpsNotice by viewModel.gpsNotice.collectAsStateWithLifecycle()
    val diagLog = LocalDiagLog.current
    val locationActivity = LocalActivity.current
    val askedRun = state.cardio?.run?.runId
    var locationLaunched by rememberSaveable(askedRun) { mutableStateOf(false) }
    val locationPermission = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { grants ->
        viewModel.answerLocation(LocationAnswer.from(grants, locationActivity?.let {
            ActivityCompat.shouldShowRequestPermissionRationale(it, Manifest.permission.ACCESS_FINE_LOCATION)
        } == true))
    }
    LaunchedEffect(askedRun, state.cardio?.gpsAsk) {
        if (state.cardio?.gpsAsk == true && !locationLaunched) {
            locationLaunched = true
            val permissions = arrayOf(Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION)
            diagLog.log("permission_request", "perms" to permissions.joinToString(","))
            locationPermission.launch(permissions)
        }
    }
    val notificationAsked by viewModel.notificationPermissionAsked.collectAsStateWithLifecycle()
    val notificationPermission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { }
    LaunchedEffect(state.rest, notificationAsked) {
        if (state.rest != null && !notificationAsked && Build.VERSION.SDK_INT >= 33 &&
            ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) {
            viewModel.markNotificationPermissionAsked()
            diagLog.log("permission_request", "perms" to Manifest.permission.POST_NOTIFICATIONS)
            notificationPermission.launch(Manifest.permission.POST_NOTIFICATIONS)
        }
    }
    LaunchedEffect(pendingShare) {
        pendingShare?.let { intent ->
            context.startActivity(intent)
            viewModel.finisher.shareHandled()
        }
    }
    val start = viewModel.workoutStart
    val conflict by start.conflict.collectAsStateWithLifecycle()
    WorkoutConflictDialog(conflict, start::dismiss, start::resume, start::confirmDiscard, start::discardAndStart)
    val actions = DayActions(
        onStart = viewModel::startWorkout,
        onEditPlan = {
            val planId = state.planId
            val dayId = state.viewDayId
            if (planId != null && dayId != null) onEditPlan(DaySelection(planId, dayId))
        },
        onConfirmStart = viewModel::confirmStart,
        onDismissStart = viewModel::dismissStart,
        onWeightChange = viewModel::changeWeight,
        onNextTime = viewModel::setWorkingWeight,
        onApplyCardioNextTime = viewModel::applyCardioNextTime,
        onRepsChange = viewModel::changeReps,
        onSecondsChange = viewModel::changeSeconds,
        onEachSide = viewModel::setEachSide,
        onSideChange = viewModel::changeSide,
        onToggleDone = viewModel::toggleDone,
        onAddSet = viewModel::addSet,
        onRemoveSet = viewModel::removeSet,
        onLogFocusedSet = viewModel::logFocusedSet,
        onDecrementFocusedReps = viewModel::decrementFocusedReps,
        onUndoLastLog = viewModel::undoLastLog,
        onSetEffort = viewModel::setEffort,
        onSetRepsLeft = viewModel::setRepsLeft,
        onSelectWorkoutLift = viewModel::selectWorkoutLift,
        onNextWorkoutLift = viewModel::nextWorkoutLift,
        onOpenSetEditor = viewModel::openSetEditor,
        onCloseSetEditor = viewModel::closeSheet,
        onOpenLiftSheet = viewModel::openLiftSheet,
        onOpenDaySheet = viewModel::openDaySheet,
        onSkipLift = viewModel::skipLift,
        onRestoreSkipped = viewModel::restoreSkipped,
        onSkipNowSet = viewModel::skipNowSet,
        onOpenSwapSheet = viewModel::openSwapSheet,
        onUndoWorkoutSwap = viewModel::undoWorkoutSwap,
        onDismissSwapUndo = viewModel::dismissSwapUndo,
        onConfirmPlanSwap = viewModel.editor::confirmPlanSwap,
        onDismissPlanSwap = viewModel.editor::dismissPlanSwap,
        onCloseAllSets = viewModel::closeSheet,
        onDiscardWorkout = viewModel::discardWorkout,
        onDropDraftWorkout = viewModel::dropDraftWorkout,
        onClearTodayChecks = viewModel::clearTodayChecks,
        onDone = viewModel::completeDay,
        onAnswerLocation = viewModel::answerLocation,
        onGpsNoticeShown = viewModel::gpsNoticeShown,
        onStartCardio = viewModel::requestCardioStart,
        onToggleRoutineMove = viewModel::toggleRoutineMove,
        onStartRoutineTimer = viewModel::startRoutineTimer,
        onStopRoutineTimer = viewModel::stopRoutineTimer,
        onCloseRoutine = viewModel::closeRoutine,
        onStartCardioAfterWarmUp = viewModel::startCardioAfterWarmUp,
        onStopCardio = viewModel::stopCardio,
        onReachCardioTarget = viewModel::reachCardioTarget,
        onArmSprintTimer = viewModel::armSprintTimer,
        onStopSprintTimer = viewModel::stopSprintTimer,
        onOpenSprintTime = viewModel::openSprintTime,
        onSprintProtocol = viewModel::setSprintProtocol,
        onSprintTimeDraft = viewModel::changeSprintTimeDraft,
        onSaveSprintTime = viewModel::saveSprintTimeDraft,
        onDismissSprintTime = viewModel::dismissSprintTime,
        onSkipCardioSet = viewModel::skipCardioSet,
        onEndCardioBlock = viewModel::endCardioBlock,
        onAddCardioSet = viewModel::addCardioSet,
        onSwapCardio = viewModel::swapCardio,
        onOpenPastCardio = viewModel::openPastCardio,
        onPastCardioChange = viewModel::changePastCardio,
        onSavePastCardio = viewModel::savePastCardio,
        onDismissPastCardio = viewModel::dismissPastCardio,
        onOpenCardioSets = viewModel::openCardioSets,
        onOpenCardioDistance = viewModel::openCardioDistance,
        onRequestCardioDistance = viewModel::requestCardioDistance,
        onCardioDistanceChange = viewModel::changeCardioDistance,
        onCardioReadingChange = viewModel::changeCardioReading,
        onSaveCardioDistance = viewModel::saveCardioDistance,
        onRetryCardioSave = viewModel::retryCardioSave,
        onCardioScreenLive = viewModel::setCardioScreenLive,
        onStartTimedRep = viewModel::startTimedRep,
        onStopTimedRep = viewModel::stopTimedRep,
        onStartHold = viewModel::startHold,
        onStartHoldPastTarget = viewModel::startHoldPastTarget,
        onStopHold = viewModel::stopHold,
        onRequestTimedRepCount = viewModel::requestTimedRepCount,
        onOpenTimedRepCount = viewModel::openTimedRepCount,
        onTimedRepDraftChange = viewModel::changeTimedRepDraft,
        onLogTimedRepCount = viewModel::logTimedRepCount,
        onAdjustRest = viewModel::adjustRest,
        onContinueWorkout = viewModel::continueWorkout,
        onDismissLogUndo = viewModel::dismissLogUndo,
        onCreateExercise = onCreateExercise,
        onSetUpProgram = onSetUpProgram,
        onSetExerciseNote = viewModel::setExerciseNote,
        onSetSessionNote = viewModel.finisher::setNote,
    )
    val dayEditActions = DayEditActions(
        onSwap = viewModel.editor::swapDaySlot,
        onWorkoutSwapHalf = { position, id, slot -> viewModel.swapWorkoutSlot(position, id, slot) },
        onMessageShown = viewModel::dismissSwapMessage,
        onAdd = viewModel.editor::addDaySlot,
        onRemove = viewModel.editor::removeDaySlot,
        onSetSuperset = viewModel.editor::setDaySlotSuperset,
        onRemoveSuperset = viewModel.editor::removeDaySlotSuperset,
        onSetKeepToPlan = viewModel.editor::setDaySlotKeepToPlan,
        onNextTimeChange = viewModel.editor::setNextTime,
        onEditRule = viewModel.editor::editRule,
        onOpenOptions = viewModel.editor::openOptions,
        onCardioKeepToPlanChange = viewModel.editor::setCardioKeepToPlan,
        onCardioProgressByChange = viewModel.editor::setCardioProgressBy,
        onCardioIncreaseChange = viewModel.editor::setCardioIncrease,
        onStructureChange = viewModel.editor::setDaySlotStructure,
        onResetSlotToPlan = viewModel.editor::resetDaySlotToPlan,
        onResetToTemplate = viewModel.editor::resetDayToTemplate,
        onMove = viewModel.editor::moveDaySlot,
        onOpenPrescription = viewModel.editor::openPrescription,
        onOpenStraightSets = viewModel.editor::openStraightSets,
        onPrescriptionDraft = viewModel.editor::changePrescriptionDraft,
        onSavePrescription = viewModel.editor::savePrescription,
        onDiscardPrescription = viewModel.editor::discardPrescription,
        onEditorOpen = viewModel.editor::setDayEditorOpen,
        onOpenCardio = viewModel.editor::openCardioBlock,
        onCardioDraft = viewModel.editor::changeCardioDraft,
        onSaveCardio = viewModel.editor::saveCardioBlock,
        onBackCardio = viewModel.editor::backCardioBlock,
        onRemoveCardio = viewModel.editor::removeCardioBlock,
    )
    CompositionLocalProvider(LocalSprintElapsedMillis provides viewModel.elapsedClock) {
        DayScreen(
            state = state,
            actions = actions,
            dayEditState = dayEditState,
            dayEditActions = dayEditActions,
            receipt = receipt,
            receiptSetCounts = receiptSetCounts,
            receiptBackoffLabels = receiptBackoffLabels,
            receiptSides = receiptSides,
            receiptProgress = receiptProgress, receiptMutation = receiptMutation,
            onReceiptMutationHandled = viewModel.finisher::mutationHandled,
            onUndoChanges = viewModel.finisher::undoChanges, onRoughDay = viewModel.finisher::setRoughDay,
            onCardioEffort = viewModel.finisher::setCardioEffort,
            onAcceptReplan = viewModel.finisher::acceptReplan,
            pastConsoleSteps = pastConsoleSteps, onPastConsoleSteps = viewModel::changePastConsoleSteps,
            pastConsoleNumbers = pastConsoleNumbers, onPastConsoleNumbers = viewModel::changePastConsoleNumbers,
            pastCardioEffort = pastCardioEffort, onPastCardioEffort = viewModel::setPastCardioEffort,
            finish = finish,
            noteSave = noteSave,
            onRetryFinish = viewModel.finisher::retry,
            onBackToWorkout = viewModel.finisher::backToWorkout,
            onNoteSaveHandled = viewModel.finisher::noteSaveHandled,
            onShareSession = viewModel.finisher::share,
            onFinishSession = {
                if (viewModel.finisher.dismissReceipt()) onFinishSession()
            },
            onBack = onBack,
            nowMillis = viewModel.nowMillis,
            removedSets = removedSets,
            consoleState = consoleState, consoleOpen = consoleOpen, consoleSaving = consoleSaving,
            consoleFailed = consoleFailed, consoleCollision = consoleCollision,
            consoleVisitCollisions = viewModel.consoleVisitCollisions,
            onConsoleChange = viewModel::changeConsoleLog, onConsoleSave = viewModel::saveConsoleLog, onConsoleDismiss = viewModel::dismissConsoleLog,
            pastCardio = pastCardio,
            sprintTimeDraft = sprintTimeDraft,
            pastCardioSaveFailed = pastCardioSaveFailed,
            pastCardioSaving = pastCardioSaving,
            pastCardioCollision = pastCardioCollision,
            gpsNotice = gpsNotice,
            onUndoRemoveSet = viewModel::undoRemoveSet,
        )
    }
}

@Composable
private fun YouRoute(onBack: () -> Unit, viewModel: YouViewModel = hiltViewModel()) {
    val state by viewModel.uiState.collectAsStateWithLifecycle()
    YouScreen(state, YouActions(
        onBodyweightChange = viewModel::setBodyweight,
        onAgeChange = viewModel::setAge,
        onBack = onBack,
    ))
}

@Composable
private fun SetupRoute(
    openRestTimer: Boolean = false,
    onBack: () -> Unit,
    onCreateCustomExercise: () -> Unit,
    onOpenBackup: () -> Unit,
    onOpenLicenses: () -> Unit,
    viewModel: SetupViewModel = hiltViewModel(),
    diagnostics: DiagnosticsViewModel = hiltViewModel(),
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var sharingDiagnostics by remember { mutableStateOf(false) }
    val state by viewModel.uiState.collectAsStateWithLifecycle()
    SetupScreen(
        state = state,
        openRestTimer = openRestTimer,
        actions = SetupActions(
            onUnitToggle = viewModel::setUnit,
            onDistanceUnitChange = viewModel::setDistanceUnit,
            onEffortScaleChange = viewModel::setEffortScale,
            onGpsDistanceChange = viewModel::setGpsDistance,
            onSaveRouteChange = viewModel::setSaveRoute,
            onRefreshLocationAccess = viewModel::refreshLocationAccess,
            onThemePreferenceChange = viewModel::setThemePreference,
            onRestTimerEnabledChange = viewModel::setRestTimerEnabled,
            onPhoneRestTimerEnabledChange = viewModel::setPhoneRestTimerEnabled,
            onKeepScreenOnChange = viewModel::setKeepScreenOn,
            onWarmUpChange = viewModel::setWarmUpEnabled,
            onCoolDownChange = viewModel::setCoolDownEnabled,
            onRestOverrideChange = viewModel::setRestOverride,
            onRestOverridesReset = viewModel::clearRestOverrides,
            onCreateCustomExercise = onCreateCustomExercise,
            onOpenBackup = onOpenBackup,
            onOpenLicenses = onOpenLicenses,
            onShareDiagnostics = {
                if (!sharingDiagnostics) {
                    sharingDiagnostics = true
                    scope.launch {
                        try {
                            context.startActivity(diagnostics.shareIntent())
                        } catch (_: IOException) {
                            // A full or unavailable cache cannot produce a shareable file.
                        } finally {
                            sharingDiagnostics = false
                        }
                    }
                }
            },
            onBack = onBack,
        ),
    )
}

/**
 * Owns the SAF launchers (brief D9: `:transfer` stays Uri-free, so the Uri
 * itself only ever exists here and in [BackupViewModel]). Each launcher hands
 * its result `Uri` straight to the matching view-model call; a `null` result
 * (the user backed out of the picker) is a no-op, not an error.
 */
@Composable
private fun BackupRoute(onBack: () -> Unit, viewModel: BackupViewModel = hiltViewModel()) {
    val state by viewModel.uiState.collectAsStateWithLifecycle()
    val today = remember { LocalDate.now().toString() }

    val exportBackupLauncher = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/json")) { uri ->
        uri?.let(viewModel::exportBackup)
    }
    val importBackupLauncher = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        uri?.let(viewModel::beginImportBackup)
    }
    val exportCsvLauncher = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("text/csv")) { uri ->
        uri?.let(viewModel::exportCsv)
    }
    val importCsvLauncher = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        uri?.let(viewModel::beginImportCsv)
    }
    val automaticBackupFolderLauncher = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri ->
        uri?.let(viewModel::enableAutomaticBackup)
    }

    BackupScreen(
        state = state,
        actions = BackupActions(
            onAutomaticBackupChange = { enabled ->
                if (enabled) automaticBackupFolderLauncher.launch(null) else viewModel.disableAutomaticBackup()
            },
            onExportBackupClick = { exportBackupLauncher.launch("exercise-log-backup-$today.json") },
            onImportBackupClick = { importBackupLauncher.launch(arrayOf("application/json")) },
            onExportCsvClick = { exportCsvLauncher.launch("exercise-log-history-$today.csv") },
            onImportCsvClick = { importCsvLauncher.launch(arrayOf("text/csv", "text/comma-separated-values", "text/plain")) },
            onConfirmRestore = viewModel::confirmRestore,
            onCancelRestore = viewModel::cancelRestore,
            onUnmatchedPatternChange = viewModel::setUnmatchedPattern,
            onConfirmCsvImport = viewModel::confirmCsvImport,
            onCancelCsvImport = viewModel::cancelCsvImport,
            onDismissMessage = viewModel::dismissMessage,
            onBack = onBack,
        ),
    )
}

/**
 * Static OSS-licenses screen. No view-model: the two license texts ship as APK
 * assets (`app/src/main/assets/licenses/`) rather than live repo-only. They
 * load once per visit off the main thread; there's no state to survive process
 * death because there's nothing to edit.
 */
@Composable
private fun LicensesRoute(onBack: () -> Unit) {
    val context = LocalContext.current
    val entries by produceState<List<LicenseEntry>?>(initialValue = null, context) {
        value = withContext(Dispatchers.IO) {
            listOf(
                LicenseEntry(
                    "Barlow Condensed — SIL Open Font License 1.1",
                    context.assets.open("licenses/barlow-condensed-OFL.txt").bufferedReader().use { it.readText() },
                ),
                LicenseEntry(
                    "Third-party libraries — Apache License 2.0",
                    context.assets.open("licenses/apache-2.0-notices.txt").bufferedReader().use { it.readText() },
                ),
            )
        }
    }
    entries?.let { LicensesScreen(entries = it, onBack = onBack) }
}

/**
 * Owns the Health Connect permission launcher. The request contract and the
 * permission set come from [LogViewModel] (which delegates to the reader), so
 * `:app` drives the lazy, user-initiated request without importing any
 * androidx.health type. On any result — granted or denied — the ViewModel
 * re-reads Health Connect; a denial simply leaves the section empty (A3).
 */
@Composable
private fun LogRoute(
    onStartSession: () -> Unit,
    onSetUpProgram: () -> Unit,
    onOpenBackup: () -> Unit,
    viewModel: LogViewModel = hiltViewModel(),
) {
    val state by viewModel.uiState.collectAsStateWithLifecycle()
    // Two facts this screen can't observe change while it is away: the Health
    // Connect grant, which lives in another app and can be granted, revoked or
    // reset there, and the device's civil day, which turns on its own.
    // Re-reading both on every resume — rather than once when the ViewModel
    // was built — is what makes the section's status and the journal's "today"
    // honest on the next visit.
    LifecycleResumeEffect(Unit) {
        viewModel.onResumed()
        onPauseOrDispose {}
    }
    val permissionLauncher = rememberLauncherForActivityResult(remember { viewModel.permissionContract() }) {
        viewModel.refreshHealth()
    }
    // The SHARE tap's payoff (session-share brief §3): LogViewModel only ever
    // builds the Intent, never launches it — this is the one call site that
    // hands a rendered share card to the system chooser, and it fires exactly
    // once per render (shareHandled clears pendingShare right after).
    val context = LocalContext.current
    val pendingShare by viewModel.pendingShare.collectAsStateWithLifecycle()
    LaunchedEffect(pendingShare) {
        pendingShare?.let { intent ->
            context.startActivity(intent)
            viewModel.shareHandled()
        }
    }
    val cardioEditSteps by viewModel.cardioEditSteps.collectAsStateWithLifecycle()
    val cardioEditNumbers by viewModel.cardioEditNumbers.collectAsStateWithLifecycle()
    val cardioEditGps by viewModel.cardioEditGps.collectAsStateWithLifecycle()
    val cardioEditReading by viewModel.cardioEditReading.collectAsStateWithLifecycle()
    LogScreen(
        cardioEditSteps = cardioEditSteps, onCardioEditSteps = viewModel::changeCardioEditSteps,
        cardioEditNumbers = cardioEditNumbers, onCardioEditNumbers = viewModel::changeCardioEditNumbers,
        cardioEditGps = cardioEditGps, cardioEditReading = cardioEditReading,
        state = state,
        actions = LogActions(
            onToggleExpanded = viewModel::toggleExpanded,
            onPageCalendar = viewModel::pageCalendar,
            onConnectHealth = { permissionLauncher.launch(viewModel.requestedPermissions) },
            onPublishPastWorkouts = viewModel::publishPastWorkouts,
            onApplyBodyweight = viewModel::applyBodyweightPrompt,
            onDismissBodyweight = viewModel::dismissBodyweightPrompt,
            onShare = viewModel::shareSession,
            onToggleEdit = viewModel::toggleEdit,
            onWeightChange = viewModel::updateSessionSetWeight,
            onRepsChange = viewModel::updateSessionSetReps,
            onSecondsChange = viewModel::updateSessionSetSeconds,
            onDoneChange = viewModel::updateSessionSetDone,
            onDeleteSession = viewModel::deleteSession,
            onUndoDeleteSession = viewModel::undoDeleteSession,
            onEditCardio = viewModel::editCardio,
            onCardioEditChange = viewModel::changeCardioEdit,
            onCardioEditReadingChange = viewModel::changeCardioEditReading,
            onCardioEditDistanceTyped = viewModel::markCardioEditDistanceTyped,
            onSaveCardioEdit = viewModel::saveCardioEdit,
            onDismissCardioEdit = viewModel::dismissCardioEdit,
            onSetSessionNote = viewModel::setSessionNote,
            onStartSession = onStartSession,
            onSetUpProgram = onSetUpProgram,
            onOpenBackup = onOpenBackup,
        ),
    )
}

@Composable
private fun SetupFlowRoute(onFinished: () -> Unit, onExit: () -> Unit, viewModel: SetupFlowViewModel = hiltViewModel()) {
    val state by viewModel.uiState.collectAsStateWithLifecycle()
    // A first-run restore leaves setup the same way finishing it does: the
    // ViewModel flips isComplete once the import lands on a backup that was
    // itself past setup. A backup taken mid-first-run leaves it false and
    // we stay here, now showing the restored answers.
    LaunchedEffect(state.isComplete) {
        if (state.isComplete) onFinished()
    }
    // Same picker and mime type the Backup screen uses; a null Uri (the user
    // backed out) is a silent no-op, not an error.
    val restoreLauncher = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        uri?.let(viewModel::restoreFromBackup)
    }
    // System back steps setup backward, and the current step recedes under
    // the gesture. On the first step the handler is disabled precisely so the
    // system runs its own back-to-home preview (exiting a fresh install is fine
    // — the draft is in SavedStateHandle either way).
    val backProgress = rememberBackGestureProgress(enabled = state.initialized && !state.isFirstStep && !state.restore.inFlight && !state.finishInFlight) {
        viewModel.onBack()
    }
    // Registered after the gesture handler so it takes priority while enabled.
    // Back on the first step means leaving the app, and a restore in flight is
    // writing two stores that share no transaction — it stays put.
    BackHandler(enabled = state.restore.inFlight || state.finishInFlight) {}
    Box(Modifier.backGesturePreview { backProgress.value }) {
        SetupFlowScreen(
            state = state,
            actions = SetupFlowActions(
                onBranch = viewModel::setBranch,
                onCardioFirst = viewModel::setCardioFirst,
                onRunGoal = viewModel::setRunGoal,
                onSprintEvent = viewModel::setSprintEvent,
                onSprintedRecently = viewModel::setSprintedRecently,
                onHamstringStrain = viewModel::setHamstringStrain,
                onFortyOrOlder = viewModel::setFortyOrOlder,
                onFitnessTest = { viewModel.chooseFitnessTest() },
                onTestPick = { viewModel.pickTest(it) },
                onTestRemove = { viewModel.removeTestPick(it) },
                onTestFormat = { id, format -> viewModel.setTestFormat(id, format) },
                onTestEdition = { id, edition -> viewModel.setTestEdition(id, edition) },
                onLiftReps = { id, reps -> viewModel.setLiftReps(id, reps) },
                onLiftGoal = { id, goal -> viewModel.setLiftGoal(id, goal) },
                onTestRequired = viewModel::setTestRequired,
                onTestLast = viewModel::setTestLast,
                onTestWindow = viewModel::setTestWindow,
                onTestDate = viewModel::setTestDate,
                onRunExperience = viewModel::setRunExperience,
                onRunningInjury = viewModel::setRunningInjury,
                onRunEvent = viewModel::setRunEvent,
                onEventDate = viewModel::setEventDate,
                onGoalSeconds = viewModel::setGoalSeconds,
                onTestScore = viewModel::setTestScore,
                onRecent = viewModel::setRecent,
                onLongestByDistance = viewModel::setLongestByDistance,
                onLongest = viewModel::setLongest,
                onActivity = viewModel::setActivity,
                onMarathonBest = viewModel::setMarathonBest,
                onTogether = viewModel::setTogether,
                onStrengthBlocks = viewModel::setStrengthBlocks,
                onNext = viewModel::onNext,
                onBack = viewModel::onBack,
                onExit = onExit,
                onSubGoal = viewModel::setSubGoal,
                onDays = viewModel::setDays,
                onMinutes = viewModel::setMinutes,
                onPreset = viewModel::choosePreset,
                onChooseExactly = viewModel::chooseExactly,
                onToggleEquipment = viewModel::toggleEquipment,
                onUnit = viewModel::setUnit,
                onStepOption = viewModel::setStepOption,
                onExperience = viewModel::setExperience,
                onOlderAdult = viewModel::setOlderAdult,
                onMain = viewModel::setMain,
                onRecentWeight = viewModel::setRecentWeight,
                onRecentReps = viewModel::setRecentReps,
                onRecentEffort = viewModel::setRecentEffort,
                onBalanceDays = viewModel::setBalanceDays,
                onDropLift = viewModel::dropLift,
                onLongerSessions = viewModel::longerSessions,
                onRetryPreview = viewModel::retryPreview,
                onReviewAnswers = viewModel::reviewAnswers,
                onRestoreFromBackup = { restoreLauncher.launch(arrayOf("application/json")) },
            ),
        )
    }
}

/**
 * On save, returns to the caller (the picker or Setup) with the new exercise already visible there: it's in
 * [cloud.trotter.log.strength.data.catalog.ExerciseCatalog] the moment [CustomExerciseViewModel.save] returns, and
 * [cloud.trotter.log.strength.data.CatalogRepository.catalogFlow] is live, so the picker only needs to observe it.
 * System back before saving cancels the same way.
 */
@Composable
private fun CustomExerciseRoute(onDone: () -> Unit, viewModel: CustomExerciseViewModel = hiltViewModel()) {
    val state by viewModel.uiState.collectAsStateWithLifecycle()
    LaunchedEffect(state.saved) {
        if (state.saved) onDone()
    }
    CustomExerciseScreen(
        state = state,
        actions = CustomExerciseActions(
            onNameChange = viewModel::setName,
            onPatternChange = viewModel::setPattern,
            onEquipmentToggle = viewModel::toggleEquipment,
            onPerHandChange = viewModel::setPerHand,
            onTrackingChange = viewModel::setTracking,
            onWeightChange = viewModel::setWeightDisplay,
            onTargetRepsChange = viewModel::setTargetReps,
            onTargetSecondsChange = viewModel::setTargetSeconds,
            onAddedWeightChange = viewModel::setAddedWeightDisplay,
            onSave = viewModel::save,
            onCancel = onDone,
        ),
    )
}
