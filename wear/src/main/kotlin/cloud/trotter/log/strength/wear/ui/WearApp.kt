package cloud.trotter.log.strength.wear.ui

import cloud.trotter.log.strength.wear.ui.console.*
import cloud.trotter.log.strength.domain.sync.ConsoleDelta
import androidx.compose.runtime.saveable.Saver
import android.Manifest
import android.content.Intent
import android.net.Uri
import android.os.SystemClock
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.mapSaver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.changedToDownIgnoreConsumed
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.rotary.onPreRotaryScrollEvent
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.res.stringResource
import androidx.core.content.ContextCompat
import androidx.wear.compose.foundation.BasicSwipeToDismissBox
import androidx.wear.remote.interactions.RemoteActivityHelper
import cloud.trotter.log.strength.domain.sync.ExerciseSwapDelta
import cloud.trotter.log.strength.domain.sync.SyncCodec
import cloud.trotter.log.strength.domain.sync.CardioDelta
import cloud.trotter.log.strength.domain.cardio.CardioIntervals
import cloud.trotter.log.strength.domain.sync.SetEditDelta
import cloud.trotter.log.strength.domain.sync.WatchAlternate
import cloud.trotter.log.strength.domain.sync.WatchSnapshot
import cloud.trotter.log.strength.wear.OngoingWorkoutChip
import cloud.trotter.log.strength.wear.R
import cloud.trotter.log.strength.wear.data.WatchTrackerClient
import cloud.trotter.log.strength.wear.data.CompanionDetector
import cloud.trotter.log.strength.wear.theme.Background
import cloud.trotter.log.strength.wear.theme.WearTrackerTheme
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/** No rest, and no rest just ended — the sentinel for both saveable ints. */
private const val NO_REST = -1

/** The crown hasn't picked an exercise; the dial follows the day's own order. */
private const val NO_SELECTION = -1

/** How often a live screen re-reads the clock: fine enough for a draining arc,
 *  coarse enough to be free. The lifting elapsed timer only needs seconds. */
private const val LIVE_TICK_MILLIS = 200L
private const val LIFTING_TICK_MILLIS = 1_000L

/** Room for the goal buzz to be heard before the auto-tick follows it. */
private const val GOAL_BUZZ_SETTLE_MILLIS = 250L

/** The screens with a clock on them — the only ones that need a repaint ticker. */
private val LIVE_SCREENS = setOf(
    DialScreen.LIFTING, DialScreen.TIMED_HOLD, DialScreen.REST,
    DialScreen.CARDIO_EXECUTING, DialScreen.CARDIO_OVERRUN, DialScreen.TIMED_REP_RUNNING,
)

/**
 * Root composable: swaps in [AmbientDial] while the system reports ambient mode,
 * and otherwise shows the workout dial or its machine console form.
 *
 * Execution stays on the dial's two faces. Machine console entry is a form reached
 * from the machine face; platform dismiss returns through its editors and list,
 * keeping the draft. The root retains both kinds of state through ambient.
 */
@Composable
fun WearApp(
    client: WatchTrackerClient,
    companionDetector: CompanionDetector,
    isAmbient: Boolean,
    ambientTick: Int = 0,
    burnInProtectionRequired: Boolean = false,
    deviceHasLowBitAmbient: Boolean = false,
    onDismiss: () -> Unit = {},
) {
    val snapshot by client.snapshotFlow().collectAsState(initial = null)
    val pendingCount by client.pendingCountFlow().collectAsState(initial = 0)
    val pendingExercises by client.pendingExercisesFlow().collectAsState(initial = emptySet())
    val pendingSwaps by client.pendingSwapsFlow().collectAsState(initial = emptySet())
    val consoleLocal by client.consoleStateFlow().collectAsState(initial = null)
    val consoleScreens = rememberSaveableStateHolder()
    var consoleNavigationId by rememberSaveable { mutableLongStateOf(0L) }
    var consoleScreen by rememberSaveable { mutableStateOf(DIAL) }
    var consoleDraft by rememberSaveable(stateSaver = Saver<ConsoleDraft?, String>(
        save = { it?.encode() }, restore = { ConsoleDraft.decode(it) },
    )) { mutableStateOf<ConsoleDraft?>(null) }
    var consoleRestored by remember(client) { mutableStateOf(false) }
    var consoleAttempt by rememberSaveable { mutableStateOf<String?>(null) }
    var consoleSaveFailed by rememberSaveable { mutableStateOf(false) }
    var consoleSaving by remember { mutableStateOf(false) }
    val consoleLifecycle by androidx.lifecycle.compose.LocalLifecycleOwner.current.lifecycle.currentStateFlow.collectAsState()
    var consoleNow by remember { mutableLongStateOf(System.currentTimeMillis()) }
    LaunchedEffect(consoleLifecycle, isAmbient) {
        if (!isAmbient && consoleLifecycle.isAtLeast(androidx.lifecycle.Lifecycle.State.RESUMED)) {
            // Recheck the visit date on return and across midnight while the app stays open.
            while (true) {
                consoleNow = System.currentTimeMillis()
                val now = java.time.Instant.ofEpochMilli(consoleNow).atZone(java.time.ZoneId.systemDefault())
                val midnight = now.toLocalDate().plusDays(1).atStartOfDay(now.zone).toInstant().toEpochMilli()
                delay((midnight - consoleNow).coerceAtLeast(1L))
            }
        }
    }
    val consoleReceipt = consoleLocal?.receipt?.let { receipt -> snapshot?.let { receipt.visibleAgainst(it, consoleNow) } }
    LaunchedEffect(consoleLocal, snapshot?.planId, snapshot?.day?.dayId) {
        val local = consoleLocal ?: return@LaunchedEffect
        val snap = snapshot ?: return@LaunchedEffect
        if (!consoleRestored) {
            // Store wins over a saved bundle, including death immediately after enqueue.
            consoleDraft = local.draft?.takeIf { it.belongsTo(snap) }
            consoleRestored = true
            val attempt = consoleAttempt?.let { SyncCodec.decodeConsoleQueue(it).single() }
            if (consoleDraft == null || (attempt != null && (attempt.planId != snap.planId || attempt.dayId != snap.day.dayId))) {
                consoleAttempt = null
                consoleSaveFailed = false
            }
        }
        if (consoleReceipt != null && consoleReceipt.delta.planId == consoleDraft?.planId && consoleReceipt.delta.dayId == consoleDraft?.dayId) {
            consoleDraft = null
            consoleScreen = DIAL
            consoleAttempt = null
            consoleSaving = false
        }
        if (consoleDraft?.belongsTo(snap) == false) {
            consoleDraft = null
            consoleScreen = DIAL
            consoleAttempt = null
            consoleSaveFailed = false
            consoleSaving = false
        }
        if (consoleDraft == null) consoleScreen = DIAL
    }
    fun changeConsoleDraft(draft: ConsoleDraft) {
        if (draft != consoleDraft) {
            consoleAttempt = null
            consoleSaveFailed = false
        }
        consoleDraft = draft
        client.writeConsoleDraft(draft)
    }
    fun saveConsole() {
        if (consoleSaving) return
        val draft = consoleDraft ?: return
        if (!draft.canSave) return
        val frozen = consoleAttempt ?: SyncCodec.encodeConsoleQueue(listOf(draft.delta(System.currentTimeMillis()))).also { consoleAttempt = it }
        consoleSaving = true
        consoleSaveFailed = false
        client.sendConsole(SyncCodec.decodeConsoleQueue(frozen).single(), onQueued = {
            if (consoleAttempt == frozen) {
                consoleDraft = null
                consoleScreen = DIAL
                consoleAttempt = null
                consoleSaving = false
            }
        }, onFailure = {
            if (consoleAttempt == frozen) {
                consoleSaving = false
                consoleSaveFailed = true
                consoleScreen = DIAL
            }
        })
    }
    fun openConsole() {
        val snap = snapshot ?: return
        if (!consoleRestored || consoleReceipt != null) return
        if (consoleSaveFailed && consoleAttempt != null) { saveConsole(); return }
        val draft = consoleDraft ?: ConsoleDraft.create(snap)?.also { consoleNavigationId++ } ?: return
        changeConsoleDraft(draft)
        consoleScreen = LIST
    }
    LaunchedEffect(consoleReceipt?.delta?.stamp, consoleReceipt?.outcome, consoleReceipt?.seen, isAmbient, consoleScreen, consoleLifecycle) {
        val receipt = consoleReceipt ?: return@LaunchedEffect
        if (!isAmbient && consoleScreen == DIAL && receipt.outcome != null && !receipt.seen &&
            consoleLifecycle.isAtLeast(androidx.lifecycle.Lifecycle.State.RESUMED)) {
            delay(4_000)
            // Ambient/background transitions cancel the foreground dwell.
            client.markConsoleOutcomeSeen(receipt.delta.stamp)
        }
    }
    val receiptAwaitingInput = !isAmbient && consoleScreen == DIAL && consoleReceipt?.outcome != null &&
        consoleReceipt.seen == false && consoleLifecycle.isAtLeast(androidx.lifecycle.Lifecycle.State.RESUMED)
    val acknowledgeReceipt by rememberUpdatedState {
        if (receiptAwaitingInput) consoleReceipt?.let { client.markConsoleOutcomeSeen(it.delta.stamp) }
    }
    val receiptCrown = rememberCrownModifier(receiptAwaitingInput) { acknowledgeReceipt() }
    val dayId = snapshot?.day?.dayId
    var localSessionStartedAtMillis by rememberSaveable(snapshot?.planId, dayId, snapshot?.runId) { mutableLongStateOf(0L) }
    val context = LocalContext.current
    // The exact-alarm listener lives at the root so it outlives the ambient swap.
    val restController = remember(context) { restTimerController(context.applicationContext) }
    val rootScope = rememberCoroutineScope()
    // Cardio anchors are ROOT state: ambient removes WorkoutDial from the
    // composition, and a running block must survive that swap.
    val cardioDayId = snapshot?.day?.dayId
    var cardioStartedAtWall by rememberSaveable(cardioDayId) { mutableLongStateOf(0L) }
    var cardioStartedAtElapsed by rememberSaveable(cardioDayId) { mutableLongStateOf(0L) }
    var cardioStartedAtBoot by rememberSaveable(cardioDayId) { mutableIntStateOf(0) }
    var cardioPlanId by rememberSaveable(cardioDayId) { mutableStateOf<Long?>(null) }
    var retiredCardioJson by rememberSaveable { mutableStateOf<String?>(null) }
    val machineCardio = snapshot?.machineCardio == true
    LaunchedEffect(machineCardio, cardioStartedAtElapsed, retiredCardioJson) {
        if (machineCardio && cardioStartedAtElapsed > 0L && retiredCardioJson == null) {
            restController.disarm()
            val suggestion = snapshot?.cardio
            val mode = suggestion?.mode
            if (suggestion != null && mode != null && cardioDayId != null) {
                val anchors = CardioAnchors(cardioStartedAtWall, cardioStartedAtElapsed, cardioStartedAtBoot, cardioPlanId)
                val wall = System.currentTimeMillis()
                val progress = cardioProgress(CardioIntervals.plan(suggestion, suggestion.fiveK ?: false), anchors,
                    SystemClock.elapsedRealtime(), wall, android.provider.Settings.Global.getInt(context.contentResolver, android.provider.Settings.Global.BOOT_COUNT, 0))
                buildCardioDelta(cardioDayId, mode, suggestion.hard, suggestion.label, anchors, progress, wall,
                    retiredMachine = true)?.let { retiredCardioJson = SyncCodec.encodeCardioQueue(listOf(it)) }
            } else {
                cardioStartedAtElapsed = 0L
                cardioStartedAtWall = 0L
                cardioStartedAtBoot = 0
                cardioPlanId = null
            }
        }
    }
    LaunchedEffect(retiredCardioJson) {
        val json = retiredCardioJson ?: return@LaunchedEffect
        val delta = SyncCodec.decodeCardioQueue(json).single()
        queueRetiredCardio(delta, client::sendCardio)
        if (cardioStartedAtWall == delta.startedAt && cardioPlanId == delta.planId) {
            cardioStartedAtElapsed = 0L
            cardioStartedAtWall = 0L
            cardioStartedAtBoot = 0
            cardioPlanId = null
        }
        retiredCardioJson = null
    }
    val cardioAnchors = cardioStartedAtElapsed.takeIf { it > 0L && !machineCardio && retiredCardioJson == null }?.let {
        CardioAnchors(cardioStartedAtWall, it, cardioStartedAtBoot, cardioPlanId)
    }
    var savedCardioSets by rememberSaveable(stateSaver = cardioSetStateSaver) {
        mutableStateOf<CardioSetState?>(null)
    }
    // Reconciliation retains started work from another plan/day, so its frozen
    // cardio face and execution ownership outlive the phone's selection changes.
    val cardioSets = snapshot?.let {
        savedCardioSets?.reconcile(it, System.currentTimeMillis(), SystemClock.elapsedRealtime(),
            android.provider.Settings.Global.getInt(context.contentResolver, android.provider.Settings.Global.BOOT_COUNT, 0))
    }
    LaunchedEffect(snapshot, cardioSets) {
        if (savedCardioSets?.machine == true) restController.disarm()
        if (snapshot != null && savedCardioSets != cardioSets) savedCardioSets = cardioSets
    }
    var savedTimedRep by rememberSaveable(stateSaver = timedRepStateSaver) {
        mutableStateOf<TimedRepState?>(null)
    }
    // Do not discard a restored attempt while the initial snapshot is loading.
    val timedRep = snapshot?.let { savedTimedRep?.reconcile(it)?.takeIf { cardioAnchors == null && cardioSets?.ownsExecution != true } }
    LaunchedEffect(snapshot, timedRep) {
        if (snapshot != null && savedTimedRep != timedRep) savedTimedRep = timedRep
    }
    val rootView = LocalView.current
    fun bootCountNow(): Int = android.provider.Settings.Global.getInt(
        context.contentResolver, android.provider.Settings.Global.BOOT_COUNT, 0,
    )

    fun startCardio() {
        if (machineCardio || retiredCardioJson != null || timedRep != null || cardioSets?.ownsExecution == true) return
        cardioPlanId = snapshot?.planId
        cardioStartedAtWall = System.currentTimeMillis()
        cardioStartedAtElapsed = SystemClock.elapsedRealtime()
        cardioStartedAtBoot = bootCountNow()
        restController.disarm()
        DialHaptics.perform(rootView, DialHaptics.Cue.START)
    }

    fun stopCardio() {
        val suggestion = snapshot?.cardio
        val anchors = cardioAnchors
        val dayId = cardioDayId
        if (suggestion != null && anchors != null && dayId != null) {
            val progress = cardioProgress(
                CardioIntervals.plan(suggestion, suggestion.fiveK ?: false), anchors,
                SystemClock.elapsedRealtime(), System.currentTimeMillis(), bootCountNow(),
            )
            // A null mode can only mean a phone downgrade mid-run: discard rather
            // than log a guessed mode or leave the hold dead.
            suggestion.mode?.let { mode ->
                buildCardioDelta(
                    dayId, mode, suggestion.hard, suggestion.label, anchors, progress,
                    System.currentTimeMillis(),
                )?.let(client::sendCardio)
            }
        }
        cardioPlanId = null
        cardioStartedAtWall = 0L
        cardioStartedAtElapsed = 0L
        cardioStartedAtBoot = 0
        restController.disarm()
        DialHaptics.perform(rootView, DialHaptics.Cue.CONFIRM_TICK)
    }

    fun localCardioSets(): CardioSetState? {
        if (timedRep != null || cardioAnchors != null) return null
        cardioSets?.let { return it }
        val snap = snapshot ?: return null
        return newCardioSetState(snap, timedRep = null, legacyCardioRunning = false)
    }

    fun tapCardioSet() {
        val run = localCardioSets() ?: return
        val next = run.tap(System.currentTimeMillis(), SystemClock.elapsedRealtime(), bootCountNow(),
            finishesDay = snapshot?.day?.exercises?.isEmpty() == true)
        if (cardioSets == null || next.active != run.active) restController.disarm()
        savedCardioSets = next
    }

    fun holdCardioSet(hold: DialHold) {
        val run = localCardioSets() ?: return
        val pressed = hold.cardioSetAttempt ?: return
        if (pressed.planId != run.planId || pressed.dayId != run.dayId || pressed.block != run.block ||
            pressed.position != run.position || pressed.active != run.active) return
        if (hold.action == DialHoldAction.STOP_CARDIO_SET) restController.disarm()
        savedCardioSets = when (hold.action) {
            DialHoldAction.STOP_CARDIO_SET -> run.stop(System.currentTimeMillis(), SystemClock.elapsedRealtime(), bootCountNow())
            DialHoldAction.CARDIO_SET_OPTIONS -> run.openOptions()
            else -> run
        }
    }

    LaunchedEffect(cardioSets?.peekIndex) {
        if (cardioSets?.peekIndex != null) {
            delay(PeekScrub.IDLE_TIMEOUT_MILLIS)
            savedCardioSets = savedCardioSets?.copy(peekIndex = null)
        }
    }

    // Uses the existing single exact-alarm adapter above the ambient swap. Restored
    // past boundaries are reconciled before arming, without replaying their buzzes.
    LaunchedEffect(cardioSets?.active, cardioSets?.position) {
        val run = cardioSets ?: return@LaunchedEffect
        if (run.active == null) return@LaunchedEffect
        val wall = System.currentTimeMillis()
        val elapsed = SystemClock.elapsedRealtime()
        val resumed = run.resume(wall, elapsed, bootCountNow())
        if (resumed != run) {
            savedCardioSets = resumed
            return@LaunchedEffect
        }
        val deadline = run.deadline(elapsed, wall, bootCountNow()) ?: return@LaunchedEffect
        try {
            val spec = run.block.sets[run.position]
            restController.arm(deadline, spec.endValue, ambientLabel = cardioActivityLabel(run.block.activity)) {
                val current = savedCardioSets
                if (current != null && current.active == run.active && current.position == run.position) {
                    savedCardioSets = current.resume(System.currentTimeMillis(), SystemClock.elapsedRealtime(), bootCountNow())
                }
            }
            while (!RestTimer.isExpired(deadline, SystemClock.elapsedRealtime())) delay(LIVE_TICK_MILLIS)
            restController.completeIfExpired()
            val current = savedCardioSets
            if (current != null && current.active == run.active && current.position == run.position) {
                savedCardioSets = current.resume(System.currentTimeMillis(), SystemClock.elapsedRealtime(), bootCountNow())
            }
        } finally {
            restController.disarm()
        }
    }

    val cardioDelta = cardioSets?.takeIf { it.queuedStamp == null }?.delta()
    LaunchedEffect(cardioDelta, cardioSets?.saveFailed) {
        val delta = cardioDelta ?: return@LaunchedEffect
        if (cardioSets.saveFailed) return@LaunchedEffect
        client.sendCardio(delta, onQueued = { stamp ->
            val current = savedCardioSets
            if (current != null && current.planId == delta.planId && current.dayId == delta.dayId && current.startedAt == delta.startedAt) {
                savedCardioSets = current.copy(queuedStamp = stamp, saveFailed = false)
            }
        }, onFailure = {
            val current = savedCardioSets
            if (current != null && current.planId == delta.planId && current.dayId == delta.dayId && current.startedAt == delta.startedAt) {
                savedCardioSets = current.copy(saveFailed = true)
            }
        })
    }

    // Boundary buzzes are armed at the ROOT so ambient keeps them, and the
    // finally-disarm covers every vanish path — day change, dismiss, restore
    // past the end — not just the explicit stop.
    val cardioPlanRoot = snapshot?.takeUnless { it.machineCardio }?.cardio?.let { CardioIntervals.plan(it, it.fiveK ?: false) }
    LaunchedEffect(snapshot?.planId, cardioAnchors, cardioPlanRoot) {
        if (cardioAnchors == null || cardioPlanRoot == null) return@LaunchedEffect
        try {
            while (true) {
                val progress = cardioProgress(
                    cardioPlanRoot, cardioAnchors,
                    SystemClock.elapsedRealtime(), System.currentTimeMillis(), bootCountNow(),
                )
                val deadline = progress.nextBoundaryElapsedMillis ?: break
                val step = cardioPlanRoot.steps.getOrNull(progress.stepIndex)
                restController.arm(deadline, step?.seconds ?: 0, ambientLabel = step?.label)
                delay((deadline - SystemClock.elapsedRealtime()).coerceAtLeast(LIVE_TICK_MILLIS))
            }
            restController.disarm()
        } finally {
            restController.disarm()
        }
    }

    // Like cardio, the one end alarm belongs above the ambient/interactive swap.
    // An expired restore advances silently; only a timer armed in this process buzzes.
    LaunchedEffect(timedRep) {
        val attempt = timedRep ?: return@LaunchedEffect
        if (attempt.phase != TimedRepPhase.RUNNING) return@LaunchedEffect
        val installed = snapshot ?: return@LaunchedEffect
        val resumed = attempt.resume(
            snap = installed,
            nowElapsedMillis = SystemClock.elapsedRealtime(),
            nowWallMillis = System.currentTimeMillis(),
            nowBootCount = bootCountNow(),
        )
        if (resumed != attempt) {
            savedTimedRep = resumed
            return@LaunchedEffect
        }
        val deadline = attempt.deadline(SystemClock.elapsedRealtime(), System.currentTimeMillis(), bootCountNow())
        try {
            val label = installed.day.exercises.find {
                it.programExerciseId == attempt.owner.programExerciseId
            }?.name
            restController.arm(deadline, attempt.totalSeconds, ambientLabel = label) {
                if (savedTimedRep == attempt) savedTimedRep = attempt.timeUp()
            }
            // The deadline can pass between resume and arm; arm deliberately
            // ignores an expired boundary, so finish that restore silently too.
            if (restController.activeRest == null) {
                if (savedTimedRep == attempt) savedTimedRep = attempt.timeUp()
                return@LaunchedEffect
            }
            while (!RestTimer.isExpired(deadline, SystemClock.elapsedRealtime())) {
                delay((deadline - SystemClock.elapsedRealtime()).coerceAtLeast(1L))
            }
            restController.completeIfExpired()
        } finally {
            restController.disarm()
        }
    }

    val loadingMachine = remember(companionDetector, rootScope) {
        LoadingDialStateMachine(companionDetector, rootScope)
    }
    val loadingState by loadingMachine.state.collectAsState()
    val remoteActivity = remember(context) {
        RemoteActivityHelper(context.applicationContext, ContextCompat.getMainExecutor(context))
    }
    LaunchedEffect(Unit) { loadingMachine.start() }
    LaunchedEffect(snapshot) {
        if (snapshot != null) loadingMachine.snapshotArrived()
    }
    DisposableEffect(restController) {
        onDispose(restController::close)
    }
    // A plan switch or rollover invalidates a fired hold as well as an armed one.
    // The retained tick closure must only apply to the workout it came from.
    DisposableEffect(snapshot?.planId, dayId, restController) {
        onDispose(restController::disarm)
    }
    LaunchedEffect(snapshot?.epoch, snapshot?.revision) {
        // The dial's retained lambda is current through its last composition. If a
        // phone update lands while ambient has removed it, cancel the settle rather
        // than applying that closure to a snapshot it has never observed.
        restController.invalidateFiring()
    }
    // Runs on every screen (loading/ambient/interactive) so the chip reconciles
    // even when the app relaunches straight into ambient — see OngoingSessionChip.
    OngoingSessionChip(snapshot, localSessionStartedAtMillis)

    WearTrackerTheme {
        Box(Modifier.fillMaxSize().background(Background)
            .onPreRotaryScrollEvent { acknowledgeReceipt(); false }
            .then(receiptCrown)
            .pointerInput(Unit) {
                awaitPointerEventScope {
                    while (true) {
                        val event = awaitPointerEvent(PointerEventPass.Initial)
                        if (event.changes.any { it.changedToDownIgnoreConsumed() }) acknowledgeReceipt()
                    }
                }
            }) {
            val snap = snapshot
            when {
                // Ambient outranks loading: a relaunch straight into ambient must
                // not show LoadingDial's animated accent sweep.
                isAmbient && snap == null -> AmbientLoadingDial(
                    ambientTick = ambientTick,
                    burnInProtectionRequired = burnInProtectionRequired,
                    deviceHasLowBitAmbient = deviceHasLowBitAmbient,
                )
                snap == null -> {
                    val loadingCopy = rememberLoadingDialCopy()
                    LoadingDial(
                        state = loadingState,
                        copy = loadingCopy,
                        onAction = {
                            if (loadingState == LoadingDialState.INSTALL_NEEDED) {
                                val send = remoteActivity.startRemoteActivity(
                                    Intent(Intent.ACTION_VIEW)
                                        .setData(Uri.parse(PHONE_PLAY_LISTING))
                                        .addCategory(Intent.CATEGORY_BROWSABLE),
                                )
                                // A hand-off that can't be delivered must not leave the
                                // dial silently claiming an install is on its way.
                                send.addListener({
                                    val failed = runCatching { send.get() }.isFailure
                                    if (failed) loadingMachine.remoteLaunchFailed()
                                }, ContextCompat.getMainExecutor(context))
                            } else {
                                loadingMachine.retry()
                            }
                        },
                    )
                }
                isAmbient -> AmbientDial(
                    snapshot = snap,
                    ambientTick = ambientTick,
                    rest = restController.activeRest,
                    burnInProtectionRequired = burnInProtectionRequired,
                    deviceHasLowBitAmbient = deviceHasLowBitAmbient,
                )
                consoleScreen != DIAL && consoleDraft != null && consoleRestored -> consoleScreens.SaveableStateProvider(consoleNavigationId) { ConsoleFlow(
                    draft = requireNotNull(consoleDraft), screen = consoleScreen, dayIndex = snap.day.accentIndex,
                    copy = rememberDialCopy(), saving = consoleSaving, onScreen = { consoleScreen = it },
                    onDraft = ::changeConsoleDraft, onSave = ::saveConsole,
                ) }
                else -> WorkoutDial(
                    snap = snap,
                    consoleDraft = consoleDraft,
                    consoleReceipt = consoleReceipt,
                    consoleSaveFailed = consoleSaveFailed,
                    onOpenConsole = ::openConsole,
                    cardioAnchors = cardioAnchors,
                    cardioSets = cardioSets,
                    onCardioSetTap = ::tapCardioSet,
                    onCardioSetDismiss = { savedCardioSets = null },
                    onCardioSetHold = ::holdCardioSet,
                    onCardioSetTurn = { detents ->
                        val run = localCardioSets()
                        val next = run?.turn(detents)
                        savedCardioSets = next
                        if (run == null || next == null) 0 else next.crownPosition() - run.crownPosition()
                    },
                    timedRep = timedRep,
                    onTimedRepChanged = { savedTimedRep = it },
                    bootCount = bootCountNow(),
                    onStartCardio = ::startCardio,
                    onStopCardio = ::stopCardio,
                    pendingCount = pendingCount,
                    pendingExercises = pendingExercises,
                    pendingSwaps = pendingSwaps,
                    restController = restController,
                    scheduleTimedHoldTick = { firing, tick ->
                        rootScope.launch {
                            // Let the long goal buzz land before tick's confirm haptic.
                            delay(GOAL_BUZZ_SETTLE_MILLIS)
                            if (firing.isCurrent()) tick()
                        }
                    },
                    // Straight through, no composition scope in the middle: the client
                    // owns the coroutine, on a scope that outlives this Activity. A
                    // tick the lifter already felt must not be abortable by the
                    // Activity going away mid-enqueue.
                    sendEdit = client::sendEdit,
                    sendSwap = client::sendSwap,
                    sendCardio = client::sendCardio,
                    onSessionStarted = { localSessionStartedAtMillis = it },
                    onDismiss = onDismiss,
                )
            }
        }
    }
}

@Composable
private fun rememberLoadingDialCopy() = LoadingDialCopy(
    phoneAppNeeded = stringResource(R.string.dial_phone_app_needed),
    openPhoneApp = stringResource(R.string.dial_open_phone_app),
    installPhone = stringResource(R.string.dial_install_phone),
    installAction = stringResource(R.string.dial_install_phone_action),
    phoneUnreachable = stringResource(R.string.dial_phone_unreachable),
    syncError = stringResource(R.string.dial_sync_error),
    retry = stringResource(R.string.dial_retry),
    retryAction = stringResource(R.string.dial_retry_action),
)

private const val PHONE_PLAY_LISTING =
    "https://play.google.com/store/apps/details?id=cloud.trotter.log.strength"

/**
 * The workout, as local state over the snapshot. Which exercise and which round
 * the lifter is on are *derived* (the client echoes a tick optimistically, so the
 * ring moves the moment it is tapped); only what the phone cannot know is held
 * here — has this set been started, is a rest running, when did the session begin,
 * which exercise did the crown pick, and which rounds this watch ticked, in order.
 *
 * All of it is [rememberSaveable] and deadline-anchored, so a process death
 * mid-set or mid-rest restores to exactly the same dial (write-on-mutation) — the
 * face included, seeded from what the day itself implies ([impliedFace]) on a cold
 * launch. The deliberate exceptions are the two glances: the crown's peek at
 * another round, and the overview's preview of another day. Neither is a place the
 * watch should ever restore into.
 */
@Composable
private fun WorkoutDial(
    snap: WatchSnapshot,
    consoleDraft: ConsoleDraft?,
    consoleReceipt: ConsoleReceipt?,
    consoleSaveFailed: Boolean,
    onOpenConsole: () -> Unit,
    cardioAnchors: CardioAnchors?,
    cardioSets: CardioSetState?,
    onCardioSetTap: () -> Unit,
    onCardioSetDismiss: () -> Unit,
    onCardioSetHold: (DialHold) -> Unit,
    onCardioSetTurn: (Int) -> Int,
    timedRep: TimedRepState?,
    onTimedRepChanged: (TimedRepState?) -> Unit,
    bootCount: Int,
    onStartCardio: () -> Unit,
    onStopCardio: () -> Unit,
    pendingCount: Int,
    pendingExercises: Set<Long>,
    pendingSwaps: Set<Long>,
    restController: RestTimerController,
    scheduleTimedHoldTick: (RestTimerController.Firing, () -> Unit) -> Unit,
    sendEdit: (SetEditDelta) -> Unit,
    sendSwap: (ExerciseSwapDelta) -> Unit,
    sendCardio: (CardioDelta) -> Unit,
    onSessionStarted: (Long) -> Unit,
    onDismiss: () -> Unit,
) {
    val view = LocalView.current
    val dayId = snap.day.dayId
    val saved = rememberSaveable(snap.planId, dayId, snap.runId, saver = workoutDialStateSaver(snap.planId, dayId, snap.runId)) {
        WorkoutDialState(snap.planId, dayId, snap.runId, impliedFace(snap))
    }
    var face by saved::face
    var lifting by saved::lifting
    var startedAtWallMillis by saved::startedAtWallMillis
    var startedAtElapsedMillis by saved::startedAtElapsedMillis
    var restDeadlineMillis by saved::restDeadlineMillis
    var restTotalSeconds by saved::restTotalSeconds
    var restBetweenExercises by saved::restBetweenExercises
    var restedSeconds by saved::restedSeconds
    var sessionStartedAtMillis by saved::sessionStartedAtMillis
    var sessionEndedAtMillis by saved::sessionEndedAtMillis
    var selectedExercise by saved::selectedExercise
    var tickMemory by saved::tickMemory
    var peek by remember(snap.planId, dayId, snap.runId) { mutableStateOf<PeekState?>(null) }
    var browseDay by remember(snap.planId, dayId, snap.runId) { mutableStateOf<Int?>(null) }
    var nowElapsedMillis by remember { mutableLongStateOf(SystemClock.elapsedRealtime()) }

    val exerciseIndex = timedRep?.owner?.programExerciseId?.let { id ->
        snap.day.exercises.indexOfFirst { it.programExerciseId == id }.takeIf { it >= 0 }
    } ?: ExerciseSelection.resolve(snap, selectedExercise.takeIf { it >= 0 })
    val exercise = snap.day.exercises.getOrNull(exerciseIndex)
    val roundIndex = exercise?.let(::currentRoundIndex) ?: 0
    val holdGoal = exercise?.let { holdGoalSeconds(it, roundIndex) } ?: 0

    // A swap being considered is a glance like the peek — never restored through a
    // process death, and keyed on the lift as well as the day so that leaving the
    // lift forgets the half-made decision rather than carrying it onto the next one.
    var swapPreview by remember(snap.planId, dayId, snap.runId, exerciseIndex) { mutableStateOf<SwapPreview?>(null) }

    fun startRest(seconds: Int, betweenExercises: Boolean) {
        restTotalSeconds = seconds
        restBetweenExercises = betweenExercises
        restDeadlineMillis = RestTimer.deadlineFrom(SystemClock.elapsedRealtime(), seconds)
    }

    fun clearRest() {
        restDeadlineMillis = 0L
        restTotalSeconds = 0
        restBetweenExercises = false
    }

    fun startSet() {
        if (exercise?.repWindowSeconds?.let { it > 0 } == true) {
            val attempt = startTimedRep(
                snap, exerciseIndex, cardioAnchors != null || cardioSets?.ownsExecution == true, timedRep,
                System.currentTimeMillis(), SystemClock.elapsedRealtime(), bootCount,
            ) ?: return
            clearRest()
            lifting = false
            startedAtWallMillis = 0L
            startedAtElapsedMillis = 0L
            restedSeconds = NO_REST
            nowElapsedMillis = SystemClock.elapsedRealtime()
            onTimedRepChanged(attempt)
            if (sessionStartedAtMillis == 0L) {
                sessionStartedAtMillis = attempt.startedAtWallMillis
                onSessionStarted(attempt.startedAtWallMillis)
            }
            DialHaptics.perform(view, DialHaptics.Cue.START)
            return
        }
        if (cardioAnchors != null || cardioSets?.ownsExecution == true || timedRep != null) return
        lifting = true
        restedSeconds = NO_REST
        val wallNow = System.currentTimeMillis()
        startedAtWallMillis = wallNow
        startedAtElapsedMillis = SystemClock.elapsedRealtime()
        if (sessionStartedAtMillis == 0L) {
            sessionStartedAtMillis = wallNow
            onSessionStarted(wallNow)
        }
        nowElapsedMillis = SystemClock.elapsedRealtime()
        DialHaptics.perform(view, DialHaptics.Cue.START)
    }

    fun startCardio() {
        face = DialFace.WORKOUT
        nowElapsedMillis = SystemClock.elapsedRealtime()
        onStartCardio()
    }

    fun stopCardio() {
        onStopCardio()
    }

    fun tick() {
        val ex = exercise ?: return
        val set = ex.sets.getOrNull(roundIndex) ?: return
        if (set.done) return
        val completedAtMillis = System.currentTimeMillis()
        // A timed hold's goal buzz belongs to the set that is ending; never let it
        // land during the rest that follows.
        restController.disarm()
        val timedDelta = timedRep?.let { buildTimedRepDelta(it, snap, completedAtMillis) }
        if (timedRep != null && timedDelta == null) return
        val delta = timedDelta ?: buildTickDelta(
            dayId = dayId,
            programExerciseId = ex.programExerciseId,
            setIndex = roundIndex,
            startedAtMillis = startedAtWallMillis,
            completedAtMillis = completedAtMillis,
            snapshot = snap,
            holdElapsedMillis = if (holdGoal > 0 && startedAtElapsedMillis > 0L) {
                SystemClock.elapsedRealtime() - startedAtElapsedMillis
            } else null,
        )
        if (delta.seconds == 0 && holdGoal > 0) {
            lifting = false
            startedAtWallMillis = 0L
            startedAtElapsedMillis = 0L
            return
        }
        sendEdit(delta)
        DialHaptics.perform(view, DialHaptics.Cue.CONFIRM_TICK)
        // Remembered on the wrist only — the wire never echoes the stamps back, so
        // this is the peek's only source for TOOK (§6) and the undo's only source of
        // chronology. Recorded even when no start was seen: a set the watch didn't
        // time still happened, and the undo has to be able to reach it.
        val tickStartedAt = timedRep?.startedAtWallMillis ?: startedAtWallMillis
        tickMemory = tickMemory.record(
            programExerciseId = ex.programExerciseId,
            roundIndex = roundIndex,
            durationSeconds = if (tickStartedAt > 0L) {
                ((completedAtMillis - tickStartedAt) / 1000L).toInt()
            } else {
                0
            },
        )
        onTimedRepChanged(null)
        lifting = false
        startedAtWallMillis = 0L
        startedAtElapsedMillis = 0L
        restedSeconds = NO_REST
        if (sessionStartedAtMillis == 0L) sessionStartedAtMillis = completedAtMillis
        sessionEndedAtMillis = completedAtMillis

        // Post-tick flags for this exercise (optimistic: the tick just marked this
        // round done) and for the day, so the advance decision matches what the
        // snapshot is about to say.
        val postTickFlags = ex.sets.mapIndexed { i, s -> i == roundIndex || s.done }
        val othersDone = snap.day.exercises.all { other ->
            other.programExerciseId == ex.programExerciseId || other.sets.all { it.done }
        }
        val advance = decideStreamAdvance(postTickFlags, postTickFlags.all { it } && othersDone)
        if (advance == StreamAdvance.DayDone && snap.cardio?.loggedStartedAt == null) {
            // The optional finisher is offered from the overview after the last lift.
            face = DialFace.OVERVIEW
        }
        when {
            RestTimer.shouldRest(advance, set.restAfterSeconds) ->
                startRest(seconds = set.restAfterSeconds, betweenExercises = false)
            RestTimer.shouldRestAfterExercise(advance, set.restAfterSeconds) ->
                startRest(seconds = set.restAfterSeconds, betweenExercises = true)
        }
    }

    /**
     * The deliberate way back out of a tick (§6): send the untick, forget the time
     * it claimed, and put the dial back on the round it just reopened. Whatever the
     * tick set in motion goes with it — the rest it started was rest between two
     * sets, one of which no longer exists.
     *
     * [target] is the day's most recent tick and so need not be a round of the lift
     * on screen, which is the whole point: the sets that are hardest to take back
     * are the ones whose tick moved the dial away from them. Pointing the crown's
     * own selection at the target is what walks the dial back — the derived rule
     * would go to the *first* lift with work left, which after undoing a set the
     * lifter deliberately skipped ahead to is not where they are looking.
     */
    fun undo(target: UndoTarget) {
        val ex = snap.day.exercises.getOrNull(target.exerciseIndex) ?: return
        restController.disarm()
        clearRest()
        restedSeconds = NO_REST
        lifting = false
        startedAtWallMillis = 0L
        startedAtElapsedMillis = 0L
        sendEdit(
            buildUndoDelta(
                dayId = dayId,
                programExerciseId = ex.programExerciseId,
                setIndex = target.roundIndex,
                editedAtMillis = System.currentTimeMillis(),
                snapshot = snap,
            ),
        )
        tickMemory = tickMemory.forget(ex.programExerciseId, target.roundIndex)
        selectedExercise = target.exerciseIndex
        DialHaptics.perform(view, DialHaptics.Cue.UNDO)
    }

    /**
     * Sends the swap and lets the phone answer. The optimistic half is the client's
     * (the name changes at once); everything the *phone* is about to clear is dropped
     * here: this watch's recollection of ticks against the slot, because the phone's
     * §8.3 swap clears the slot's log and a memory of work that no longer exists is a
     * memory the undo must not be offered.
     *
     * The dial only reaches this on a lift with nothing logged, so there is normally
     * nothing to forget — the call is here for the one case there can be: a round
     * this watch ticked and the phone later untook.
     */
    fun confirmSwap(alternate: WatchAlternate) {
        val ex = exercise ?: return
        swapPreview = null
        sendSwap(
            buildSwapDelta(
                snapshot = snap,
                programExerciseId = ex.programExerciseId,
                alternate = alternate,
                editedAtMillis = System.currentTimeMillis(),
            ),
        )
        tickMemory = tickMemory.forgetExercise(ex.programExerciseId)
        DialHaptics.perform(view, DialHaptics.Cue.CONFIRM_TICK)
    }

    val inputs = DialInputs(
        snapshot = snap,
        consoleDraft = consoleDraft,
        consoleReceipt = consoleReceipt,
        consoleSaveFailed = consoleSaveFailed,
        exerciseIndex = exerciseIndex,
        phase = if (lifting) SetPhase.LIFTING else SetPhase.READY,
        face = face,
        pendingCount = pendingCount,
        rest = if (restDeadlineMillis > 0L) {
            RestState(restDeadlineMillis, restTotalSeconds, restBetweenExercises)
        } else {
            null
        },
        restedSeconds = restedSeconds.takeIf { it != NO_REST },
        liftingElapsedMillis = if (lifting) {
            (nowElapsedMillis - startedAtElapsedMillis).coerceAtLeast(0L)
        } else {
            0L
        },
        nowElapsedMillis = nowElapsedMillis,
        nowWallMillis = System.currentTimeMillis(),
        session = SessionStamps(sessionStartedAtMillis, sessionEndedAtMillis),
        browseDayIndex = browseDay,
        peekRoundIndex = peek?.roundIndex,
        swapAlternateIndex = swapPreview?.alternateIndex,
        pendingSwapExerciseIds = pendingSwaps,
        tickMemory = tickMemory,
        cardioAnchors = cardioAnchors,
        cardioSets = cardioSets,
        bootCount = bootCount,
        timedRep = timedRep,
        timedRepDeadlineMillis = timedRep?.deadline(nowElapsedMillis, System.currentTimeMillis(), bootCount) ?: 0L,
    )
    val copy = rememberDialCopy()
    val state = dialUiState(inputs, copy)

    // Repaint ticker: only while something on screen is counting.
    LaunchedEffect(state.screen) {
        if (state.screen !in LIVE_SCREENS) return@LaunchedEffect
        val cadence = if (state.screen == DialScreen.LIFTING) LIFTING_TICK_MILLIS else LIVE_TICK_MILLIS
        while (true) {
            nowElapsedMillis = SystemClock.elapsedRealtime()
            delay(cadence)
        }
    }

    // The crown's choice is *forgotten*, not merely ignored, once the day stops
    // honouring it — but only once nothing of ours is still in flight against that
    // lift ([ExerciseSelection.shouldForget]). Both keys matter: a snapshot can carry
    // a newer revision and still predate our undo, and the queue draining is the
    // other moment the answer can change.
    LaunchedEffect(snap.revision, pendingExercises) {
        if (ExerciseSelection.shouldForget(snap, selectedExercise.takeIf { it >= 0 }, pendingExercises)) {
            selectedExercise = NO_SELECTION
        }
    }

    // The rest. The controller owns the single buzz; this effect only re-segments
    // the dial afterwards.
    // Keyed on the deadline so it re-arms from the restored value after process
    // death — and if that value is already past, clears the stale rest at once.
    // A peek ends when the crown stops turning: a rotary crown has no release
    // event, so the brief's "↺ RELEASE TO RETURN" is read as stopping. The effect
    // re-arms on every turn, so this delay is the idle timeout itself.
    LaunchedEffect(peek) {
        val current = peek ?: return@LaunchedEffect
        delay(PeekScrub.IDLE_TIMEOUT_MILLIS)
        if (PeekScrub.expired(current, SystemClock.elapsedRealtime())) peek = null
    }

    // A swap under consideration puts the lift back the same way, on its own longer
    // clock — see SwapPicker. Nothing else cancels it; the tap is the only commit.
    LaunchedEffect(swapPreview) {
        val current = swapPreview ?: return@LaunchedEffect
        delay(SwapPicker.IDLE_TIMEOUT_MILLIS)
        if (SwapPicker.expired(current, SystemClock.elapsedRealtime())) swapPreview = null
    }

    LaunchedEffect(restDeadlineMillis, timedRep?.owner, cardioAnchors, cardioSets?.ownsExecution) {
        if (restDeadlineMillis <= 0L || timedRep != null || cardioAnchors != null || cardioSets?.ownsExecution == true) return@LaunchedEffect
        restController.arm(restDeadlineMillis, restTotalSeconds)
        while (!RestTimer.isExpired(restDeadlineMillis, SystemClock.elapsedRealtime())) {
            delay(LIVE_TICK_MILLIS)
        }
        // A rest between exercises hands straight over to the next exercise's Ready;
        // a rest between sets earns the "✓ RESTED" badge and the halo bloom (§5.5).
        restedSeconds = if (restBetweenExercises) NO_REST else restTotalSeconds
        clearRest()
        nowElapsedMillis = SystemClock.elapsedRealtime()
    }

    // A timed hold buzzes once at its goal and ticks itself (§5.6). Same controller,
    // so it is the same single-buzz guarantee, and a manual tick cancels it.
    val latestTick by rememberUpdatedState({ tick() })
    LaunchedEffect(lifting, startedAtElapsedMillis, holdGoal, timedRep?.owner, cardioAnchors, cardioSets?.ownsExecution) {
        if (timedRep != null || cardioAnchors != null || cardioSets?.ownsExecution == true || !lifting || holdGoal <= 0 || startedAtElapsedMillis <= 0L) return@LaunchedEffect
        val goalDeadline = RestTimer.deadlineFrom(startedAtElapsedMillis, holdGoal)
        restController.arm(goalDeadline, holdGoal) { firing ->
            scheduleTimedHoldTick(firing, latestTick)
        }
        while (!RestTimer.isExpired(goalDeadline, SystemClock.elapsedRealtime())) {
            delay(LIVE_TICK_MILLIS)
        }
    }


    // The crown reads the screen it's on: exercises on the overview, rounds in a
    // session, nothing where there is nothing to look through (§6).
    fun changeRepCount(detents: Int): Int {
        val attempt = timedRep ?: return 0
        val next = attempt.turn(detents)
        onTimedRepChanged(next)
        return next.count - attempt.count
    }

    val crown = rememberCrownModifier(enabled = state.crown != DialCrown.NONE) { detents ->
        var moved = 0
        when (state.crown) {
            DialCrown.SELECT_EXERCISE -> {
                val next = ExerciseSelection.move(exerciseIndex, detents, snap.day.exercises.size)
                moved = next - exerciseIndex
                selectedExercise = next
            }
            DialCrown.PEEK -> {
                val from = peek?.roundIndex ?: roundIndex
                val next = PeekScrub.turn(
                    current = peek,
                    currentRoundIndex = roundIndex,
                    detents = detents,
                    roundCount = exercise?.sets?.size ?: 0,
                    nowElapsedMillis = SystemClock.elapsedRealtime(),
                )
                moved = (next?.roundIndex ?: from) - from
                peek = next
            }
            DialCrown.SELECT_ALTERNATE -> {
                val from = swapPreview?.alternateIndex ?: -1
                val next = SwapPicker.turn(
                    current = swapPreview,
                    detents = detents,
                    alternateCount = exercise?.alternates?.size ?: 0,
                    nowElapsedMillis = SystemClock.elapsedRealtime(),
                )
                moved = (next?.alternateIndex ?: -1) - from
                swapPreview = next
            }
            DialCrown.REP_COUNT -> {
                moved = changeRepCount(detents)
            }
            DialCrown.CARDIO_SET -> moved = onCardioSetTurn(detents)
            DialCrown.NONE -> Unit
        }
        repeat(kotlin.math.abs(moved)) {
            DialHaptics.perform(view, DialHaptics.Cue.ROTARY_DETENT)
        }
        if (moved != detents) DialHaptics.perform(view, DialHaptics.Cue.BOUNDARY)
    }

    // Leftward is contextual and only where nothing is under way (v3 §3); rightward
    // is the platform's, below.
    val swipeLeft = crown.swipeLeft(enabled = state.swipe != DialSwipe.NONE) {
        when (state.swipe) {
            DialSwipe.NEXT_EXERCISE -> selectedExercise = ExerciseSelection.next(
                fromIndex = exerciseIndex,
                hasWorkLeft = snap.day.exercises.map { ex -> ex.sets.any { !it.done } },
            )
            DialSwipe.BROWSE_DAY -> browseDay = CycleBrowse.next(browseDay, snap)
            DialSwipe.NONE -> Unit
        }
    }

    fun returnToOverview() {
        face = DialFace.OVERVIEW
    }

    // Two-level dismiss: out of the workout face to the overview, then out of the
    // app. DONE is terminal — a swipe or back there means the same thing its tap
    // does, so both are handed back to the system.
    val backToOverview = systemBackTarget(face, state.screen) != null
    BackHandler(enabled = backToOverview, onBack = ::returnToOverview)
    BasicSwipeToDismissBox(
        onDismissed = ::returnToOverview,
        // Off on the overview: the gesture then belongs to the system, which is
        // how the second level (out of the app) stays the platform's own.
        userSwipeEnabled = backToOverview,
    ) { isBackground ->
        // What the swipe pulls the face off is the dial's own near-black, not a
        // second live dial: the overview arrives when the gesture lands, and a
        // whole dial composed underneath a rest would repaint five times a second
        // for something nobody sees.
        if (isBackground) {
            Box(Modifier.fillMaxSize().background(Background))
            return@BasicSwipeToDismissBox
        }
        Dial(
            state = state,
            onRepCountChange = { changeRepCount(it) },
            onCardioSetTurn = { onCardioSetTurn(it) },
            modifier = Modifier.fillMaxSize().background(Background).then(swipeLeft),
            onTap = {
                when (state.tap) {
                    DialTap.OPEN_CONSOLE -> onOpenConsole()
                    DialTap.OPEN_WORKOUT -> face = DialFace.WORKOUT
                    DialTap.START_SET -> startSet()
                    DialTap.TICK -> tick()
                    DialTap.SKIP_REST -> {
                        // Skipping is silent by design: cancel the pending buzz, drop
                        // straight to the next set. No "rested" badge — nothing rested.
                        restController.disarm()
                        clearRest()
                        restedSeconds = NO_REST
                    }
                    // Resolved, not indexed raw: the prescription can shrink under a
                    // live preview, and the confirm must act on the alternate the
                    // disc is naming (SwapPicker.resolve) rather than silently do
                    // nothing because the old index fell off the end.
                    DialTap.CONFIRM_SWAP -> exercise?.let { ex ->
                        SwapPicker.resolve(swapPreview?.alternateIndex, ex.alternates.size)
                            ?.let { confirmSwap(ex.alternates[it]) }
                    }
                    DialTap.DISMISS -> if (cardioSets?.complete == true) {
                        onCardioSetDismiss()
                        face = DialFace.OVERVIEW
                    } else onDismiss()
                    DialTap.START_CARDIO -> startCardio()
                    DialTap.CARDIO_SET -> onCardioSetTap()
                    DialTap.NONE -> Unit
                }
            },
            onHoldComplete = { hold ->
                when (hold.action) {
                    DialHoldAction.UNDO -> hold.target?.let(::undo)
                    DialHoldAction.STOP_CARDIO -> stopCardio()
                    DialHoldAction.STOP_CARDIO_SET, DialHoldAction.CARDIO_SET_OPTIONS -> onCardioSetHold(hold)
                    DialHoldAction.STOP_TIMED_REP -> {
                        val attempt = timedRep
                        if (attempt != null && attempt.matchesRunningAttempt(hold.timedRepAttempt) &&
                            attempt.reconcile(snap) != null && !RestTimer.isExpired(
                                attempt.deadline(SystemClock.elapsedRealtime(), System.currentTimeMillis(), bootCount),
                                SystemClock.elapsedRealtime(),
                            )) {
                            restController.disarm()
                            onTimedRepChanged(null)
                            face = DialFace.WORKOUT
                            DialHaptics.perform(view, DialHaptics.Cue.START)
                        }
                    }
                }
            },
        )
    }
}

/** Local dial state and its owner travel together through process death. */
internal class WorkoutDialState(val planId: Long?, val dayId: String, val runId: String?, face: DialFace) {
    var face by mutableStateOf(face)
    var lifting by mutableStateOf(false)
    var startedAtWallMillis by mutableLongStateOf(0L)
    var startedAtElapsedMillis by mutableLongStateOf(0L)
    var restDeadlineMillis by mutableLongStateOf(0L)
    var restTotalSeconds by mutableIntStateOf(0)
    var restBetweenExercises by mutableStateOf(false)
    var restedSeconds by mutableIntStateOf(NO_REST)
    var sessionStartedAtMillis by mutableLongStateOf(0L)
    var sessionEndedAtMillis by mutableLongStateOf(0L)
    var selectedExercise by mutableIntStateOf(NO_SELECTION)
    var tickMemory by mutableStateOf(TickMemory.EMPTY)
}

// rememberSaveable inputs reset a live plan/day/run switch, but do not validate a
// restored bundle. The first available snapshot must own the saved state too.
internal fun workoutDialStateSaver(planId: Long?, dayId: String, runId: String?) = mapSaver(
    save = { state: WorkoutDialState ->
        mapOf(
            "planId" to state.planId,
            "dayId" to state.dayId,
            "runId" to state.runId,
            "face" to state.face.name,
            "lifting" to state.lifting,
            "startedAtWallMillis" to state.startedAtWallMillis,
            "startedAtElapsedMillis" to state.startedAtElapsedMillis,
            "restDeadlineMillis" to state.restDeadlineMillis,
            "restTotalSeconds" to state.restTotalSeconds,
            "restBetweenExercises" to state.restBetweenExercises,
            "restedSeconds" to state.restedSeconds,
            "sessionStartedAtMillis" to state.sessionStartedAtMillis,
            "sessionEndedAtMillis" to state.sessionEndedAtMillis,
            "selectedExercise" to state.selectedExercise,
            "tickMemory" to state.tickMemory.encode(),
        )
    },
    restore = { saved ->
        if (saved["planId"] != planId || saved["dayId"] != dayId || saved["runId"] != runId) {
            null
        } else {
            WorkoutDialState(planId, dayId, runId, DialFace.valueOf(saved["face"] as String)).apply {
                lifting = saved["lifting"] as Boolean
                startedAtWallMillis = saved["startedAtWallMillis"] as Long
                startedAtElapsedMillis = saved["startedAtElapsedMillis"] as Long
                restDeadlineMillis = saved["restDeadlineMillis"] as Long
                restTotalSeconds = saved["restTotalSeconds"] as Int
                restBetweenExercises = saved["restBetweenExercises"] as Boolean
                restedSeconds = saved["restedSeconds"] as Int
                sessionStartedAtMillis = saved["sessionStartedAtMillis"] as Long
                sessionEndedAtMillis = saved["sessionEndedAtMillis"] as Long
                selectedExercise = saved["selectedExercise"] as Int
                tickMemory = TickMemory.decode(saved["tickMemory"] as String)
            }
        }
    },
)

/**
 * Drives the OngoingActivity re-entry chip from reconciled snapshot and local
 * session state (redesign §1.4 / R6).
 *
 * [isSessionUnderway] posts immediately when the first set starts, before its
 * tick reaches the snapshot. Its snapshot half still **reconciles on launch**:
 * first composition (snapshot still loading ⇒ inactive) cancels any chip a
 * killed process left behind, and a finished day flips it back to `clear()`.
 *
 * [POST_NOTIFICATIONS][Manifest.permission.POST_NOTIFICATIONS] is requested
 * **contextually** — once, the moment a session first becomes active (API 33+
 * only). Denial is graceful: [OngoingWorkoutChip.show] no-ops without the grant,
 * we never re-ask, and logging is entirely unaffected (re-entry falls back to
 * the launcher).
 */
@Composable
private fun OngoingSessionChip(snapshot: WatchSnapshot?, localSessionStartedAtMillis: Long) {
    val context = LocalContext.current
    val chip = remember(context) { OngoingWorkoutChip(context) }
    val sessionActive = isSessionUnderway(snapshot, localSessionStartedAtMillis > 0L)

    var hasPermission by remember {
        mutableStateOf(OngoingWorkoutChip.hasPostNotificationsPermission(context))
    }
    val permissionLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission(),
    ) { granted -> hasPermission = granted }
    // Once per install-session, not per day: a denial must stay denied across
    // DONE/undo and day turnover, or the prompt re-fires on every reactivation.
    var permissionRequested by rememberSaveable { mutableStateOf(false) }

    LaunchedEffect(sessionActive) {
        if (sessionActive && !hasPermission && !permissionRequested &&
            OngoingWorkoutChip.needsRuntimePermission()
        ) {
            permissionRequested = true
            permissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
        }
    }

    LaunchedEffect(sessionActive, hasPermission) {
        if (sessionActive) chip.show(localSessionStartedAtMillis) else chip.clear()
    }
}

/** The dial recomposes every rest-tick second; copy changes only with the
 *  configuration, so the lambda bag is rebuilt on that key alone. Templates
 *  resolve through [stringResource], the configuration-aware read lint asks for. */
@Composable
internal fun rememberDialCopy(): DialCopy {
    val continueText = stringResource(R.string.dial_continue)
    val start = stringResource(R.string.dial_start)
    val day = stringResource(R.string.dial_day)
    val setOf = stringResource(R.string.dial_set_of)
    val exerciseKind = stringResource(R.string.dial_exercise_kind)
    val waitingOnPhone = stringResource(R.string.dial_waiting_on_phone)
    val swapping = stringResource(R.string.dial_swapping)
    val useThis = stringResource(R.string.dial_use_this)
    val alternateOf = stringResource(R.string.dial_alternate_of)
    val tapToLog = stringResource(R.string.dial_tap_to_log)
    val goal = stringResource(R.string.dial_goal)
    val rest = stringResource(R.string.dial_rest)
    val tapToSkip = stringResource(R.string.dial_tap_to_skip)
    val next = stringResource(R.string.dial_next)
    val rested = stringResource(R.string.dial_rested)
    val done = stringResource(R.string.dial_done)
    val minutes = stringResource(R.string.dial_minutes)
    val volume = stringResource(R.string.dial_volume)
    val sets = stringResource(R.string.dial_sets)
    val undo = stringResource(R.string.dial_undo)
    val set = stringResource(R.string.dial_set)
    val took = stringResource(R.string.dial_took)
    val thenPartner = stringResource(R.string.dial_then_partner)
    val releaseToReturn = stringResource(R.string.dial_release_to_return)
    val queued = stringResource(R.string.dial_queued)
    val nothingOnToday = stringResource(R.string.nothing_on_today)
    val noExercisesYet = stringResource(R.string.dial_no_exercises_yet)
    val rampLabel = stringResource(R.string.dial_ramp_label)
    val topLabel = stringResource(R.string.dial_top_label)
    val backoffLabel = stringResource(R.string.dial_backoff_label)
    val cardio = stringResource(R.string.dial_cardio)
    val logOnPhone = stringResource(R.string.dial_log_on_phone)
    val cardioStart = stringResource(R.string.dial_cardio_start)
    val cardioHoldToStop = stringResource(R.string.dial_cardio_hold_to_stop)
    val cardioStop = stringResource(R.string.dial_cardio_stop)
    val timedRepStop = stringResource(R.string.dial_timed_rep_stop)
    val timesUp = stringResource(R.string.dial_times_up)
    val repAim = stringResource(R.string.dial_rep_aim)
    val configuration = LocalConfiguration.current
    return remember(configuration) {
        DialCopy(
            continueText = continueText,
            start = start,
            day = { day.format(it) },
            setOf = { current, total -> setOf.format(current, total) },
            exerciseKind = { exercise, kind -> exerciseKind.format(exercise, kind) },
            waitingOnPhone = waitingOnPhone,
            swapping = swapping,
            useThis = useThis,
            alternateOf = { current, total -> alternateOf.format(current, total) },
            tapToLog = tapToLog,
            goal = { goal.format(it) },
            rest = rest,
            tapToSkip = tapToSkip,
            next = { next.format(it) },
            rested = { rested.format(it) },
            done = done,
            minutes = { minutes.format(it) },
            volume = { value, unit -> volume.format(value, unit) },
            sets = { sets.format(it) },
            undo = undo,
            set = { set.format(it) },
            took = { took.format(it) },
            thenPartner = { name, summary -> thenPartner.format(name, summary) },
            releaseToReturn = releaseToReturn,
            queued = { queued.format(it) },
            nothingOnToday = nothingOnToday,
            noExercisesYet = noExercisesYet,
            rampLabel = { rampLabel.format(it) },
            topLabel = topLabel,
            backoffLabel = backoffLabel,
            cardio = cardio,
            cardioStart = cardioStart, logOnPhone = logOnPhone,
            cardioHoldToStop = cardioHoldToStop,
            cardioStop = cardioStop,
            timedRepStop = timedRepStop,
            timesUp = timesUp,
            repAim = { repAim.format(it) },
        )
    }.withConsoleCopy()
}
