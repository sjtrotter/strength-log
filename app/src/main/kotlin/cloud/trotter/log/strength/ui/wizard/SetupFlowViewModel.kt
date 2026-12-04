package cloud.trotter.log.strength.ui.wizard

import cloud.trotter.log.strength.domain.diag.DiagLog
import android.content.Context
import android.net.Uri
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import cloud.trotter.log.strength.R
import cloud.trotter.log.strength.data.PlanRepository
import cloud.trotter.log.strength.data.prefs.RestoreInterruption
import cloud.trotter.log.strength.data.prefs.SettingsStore
import cloud.trotter.log.strength.data.serialization.setupAnswers
import cloud.trotter.log.strength.di.ApplicationScope
import cloud.trotter.log.strength.domain.model.CardioActivity
import cloud.trotter.log.strength.domain.planner.SprintEvent
import cloud.trotter.log.strength.domain.units.DistanceUnit
import cloud.trotter.log.strength.domain.planner.BothAnswers
import cloud.trotter.log.strength.domain.planner.PlanBranch
import cloud.trotter.log.strength.domain.planner.RunEvent
import cloud.trotter.log.strength.domain.planner.RunExperience
import cloud.trotter.log.strength.domain.planner.RunGoal
import cloud.trotter.log.strength.domain.model.Equipment
import cloud.trotter.log.strength.domain.planner.EquipmentPreset
import cloud.trotter.log.strength.domain.planner.LiftExperience
import cloud.trotter.log.strength.domain.planner.Planner
import cloud.trotter.log.strength.domain.planner.SetupAnswers
import cloud.trotter.log.strength.domain.progression.Effort
import cloud.trotter.log.strength.domain.progression.LiftGoal
import cloud.trotter.log.strength.domain.standards.TestPick
import cloud.trotter.log.strength.domain.standards.TestFormat
import cloud.trotter.log.strength.data.serialization.PlanGoalJson
import cloud.trotter.log.strength.data.serialization.TestGoalJson
import cloud.trotter.log.strength.domain.model.PlanGoal
import cloud.trotter.log.strength.data.serialization.planSettings
import cloud.trotter.log.strength.domain.units.WeightUnit
import cloud.trotter.log.strength.transfer.backup.BackupError
import cloud.trotter.log.strength.transfer.backup.BackupService
import cloud.trotter.log.strength.ui.backup.TransferErrorMessages
import cloud.trotter.log.strength.ui.text.UiText
import dagger.hilt.android.lifecycle.HiltViewModel
import dagger.hilt.android.qualifiers.ApplicationContext
import java.io.IOException
import javax.inject.Inject
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

/** Keeps every setup answer and the current step in one saved JSON draft.
 *  Start reuses a matching plan under the restore lock and marks setup complete last. */
@HiltViewModel
class SetupFlowViewModel @Inject constructor(
    private val repo: PlanRepository,
    private val savedState: SavedStateHandle,
    @ApplicationContext private val context: Context,
    private val backupService: BackupService,
    @ApplicationScope private val appScope: CoroutineScope,
    private val deviceWeightUnitProvider: DeviceWeightUnitProvider,
    private val settings: SettingsStore,
    private val diag: DiagLog = DiagLog.None,
) : ViewModel() {
    private object Keys {
        const val DRAFT = "setup_draft"
        const val INITIALIZED = "setup_initialized"
        /** Latched at entry: later runs already hold plans and history, so Backup owns their destructive import
         *  behind its overwrite confirmation. Re-reading completion would also hide restore after a failed Start. */
        const val FIRST_RUN = "setup_first_run"
        const val CREATED_PLAN_ID = "setup_created_plan_id"
        const val CREATED_PLAN_UNIT = "setup_created_plan_unit"
    }

    private val initialized = savedState.getStateFlow(Keys.INITIALIZED, false)
    private val firstRun = savedState.getStateFlow(Keys.FIRST_RUN, false)
    private val draftFlow = savedState.getStateFlow<String?>(Keys.DRAFT, null).map { SetupDraftJson.decode(it) ?: SetupDraft() }
    private val previewTick = MutableStateFlow(0)
    private val preview = MutableStateFlow<PlanPreviewUi>(PlanPreviewUi.Loading)
    private var previewAnswers: SetupAnswers? = null
    private val restore = MutableStateFlow(SetupRestoreState())
    private data class FinishProgress(val inFlight: Boolean = false, val error: UiText? = null)
    private val finish = MutableStateFlow(FinishProgress())
    private val complete = MutableStateFlow(false)

    private fun current(): SetupDraft = SetupDraftJson.decode(savedState[Keys.DRAFT]) ?: SetupDraft()
    private fun blocked(): Boolean = !initialized.value || restore.value.inFlight || finish.value.inFlight

    private fun forgetCreatedPlan() {
        savedState.remove<Long>(Keys.CREATED_PLAN_ID)
        savedState.remove<String>(Keys.CREATED_PLAN_UNIT)
    }

    // Read the handle synchronously: combined UI flows can lag two mutations made in the same frame.
    private fun update(transform: (SetupDraft) -> SetupDraft) {
        if (blocked()) return
        val before = current()
        val changed = transform(before)
        val contextChanged = changed.runGoal != before.runGoal || changed.runEvent != before.runEvent ||
            changed.test != before.test || changed.activity != before.activity
        val after = if (contextChanged && changed.goalSeconds != null &&
            changed.goalSeconds < SetupFlowStateBuilder.goalTimeFloor(changed)) {
            changed.copy(goalSeconds = INVALID_GOAL_TIME)
        } else changed
        if (after == before) return
        if (SetupFlowStateBuilder.currentStep(after) != SetupStep.PLAN ||
            SetupFlowStateBuilder.answers(after) != SetupFlowStateBuilder.answers(before)) {
            previewAnswers = null
            preview.value = PlanPreviewUi.Loading
        }
        val from = SetupFlowStateBuilder.currentStep(before)
        val to = SetupFlowStateBuilder.currentStep(after)
        if (from != to) diag.log("setup", "step" to "${from.name}->${to.name}")
        savedState[Keys.DRAFT] = SetupDraftJson.encode(after)
        previewTick.value += 1
    }

    val uiState: StateFlow<SetupFlowUiState> = combine(listOf<Flow<Any?>>(
        draftFlow, initialized, firstRun, preview, restore, finish, complete,
    )) {
        val draft = current()
        val plan = preview.value.let {
            if (it is PlanPreviewUi.Ready && previewAnswers != SetupFlowStateBuilder.answers(draft)) PlanPreviewUi.Loading else it
        }
        SetupFlowStateBuilder.build(draft, initialized.value, firstRun.value, plan,
            restore.value.copy(offered = firstRun.value), finish.value.inFlight, finish.value.error, complete.value)
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), SetupFlowUiState())

    init {
        if (!initialized.value || SetupDraftJson.decode(savedState[Keys.DRAFT]) == null) {
            savedState[Keys.INITIALIZED] = false
            viewModelScope.launch {
                val isFirstRun = !settings.wizardCompleteFlow.first()
                val draft = if (isFirstRun) SetupDraft(unit = deviceWeightUnitProvider.defaultUnit()) else prefill()
                savedState[Keys.FIRST_RUN] = isFirstRun
                savedState[Keys.DRAFT] = SetupDraftJson.encode(draft)
                savedState[Keys.INITIALIZED] = true
            }
        }
        viewModelScope.launch {
            combine(draftFlow, previewTick, initialized) { draft, tick, ready ->
                (if (ready && SetupFlowStateBuilder.currentStep(draft) == SetupStep.PLAN) SetupFlowStateBuilder.answers(draft) else null) to tick
            }.distinctUntilChanged().collectLatest { (answers, _) ->
                previewAnswers = null
                preview.value = PlanPreviewUi.Loading
                if (answers != null) {
                    try {
                        val floor = Planner.sprintLowerMainMissing(answers)
                        val result = if (floor != null) PlanPreviewUi.NeedsLowerMain(floor)
                            else SetupFlowStateBuilder.planPreview(repo.previewPlan(answers), answers)
                        previewAnswers = answers
                        preview.value = if (result is PlanPreviewUi.Ready) result.copy(name = planName(answers)) else result
                        logPreview(answers, when (result) {
                            is PlanPreviewUi.Ready -> "Ready"
                            is PlanPreviewUi.NeedsLowerMain -> "NeedsLowerMain"
                            else -> "Failed"
                        })
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        diag.error("setup.preview", e)
                        logPreview(answers, "Failed", e)
                        preview.value = PlanPreviewUi.Failed
                    }
                }
            }
        }
    }

    private fun logPreview(answers: SetupAnswers, outcome: String, error: Exception? = null) {
        diag.log("setup_preview", "branch" to answers.branch, "goal" to if (answers.branch == PlanBranch.RUN) answers.run.goal else answers.goal,
            "days" to answers.days, "minutes" to answers.minutes, "equipment_n" to answers.equipment.size,
            "experience" to answers.experience, "test" to (answers.tests.isNotEmpty() || answers.lifts.isNotEmpty() || answers.run.goal == RunGoal.FITNESS_TEST),
            "outcome" to outcome, "error" to error?.javaClass?.simpleName)
    }

    private suspend fun prefill(): SetupDraft {
        val unit = settings.unitFlow.first()
        val plan = repo.selectedPlanFlow.first() ?: return SetupDraft(unit = unit)
        val answers = plan.setupAnswers(unit) ?: return SetupDraft(unit = unit)
        val run = if (answers.run.goal == RunGoal.FITNESS_TEST) when (val goal = PlanGoalJson.decode(plan.goalJson)) {
            is PlanGoal.Timed -> answers.run.copy(goalSeconds = goal.underSeconds, dateEpochDay = goal.byEpochDay)
            is PlanGoal.Shuttle -> answers.run.copy(testScore = goal.targetShuttles, dateEpochDay = goal.byEpochDay)
            else -> answers.run
        } else answers.run
        val testGoal = TestGoalJson.decode(plan.testGoalJson)
        val live = answers.copy(run = run, tests = answers.tests.map { answer ->
            testGoal?.events?.firstOrNull { it.ref == answer.goal.ref }?.let { answer.copy(goal = it) } ?: answer
        }, testDateEpochDay = if (testGoal != null) testGoal.byEpochDay else answers.testDateEpochDay)
        return SetupFlowStateBuilder.draftFrom(live, plan.recipeJson, plan.planSettings, unit)
    }

    fun onNext() {
        if (blocked()) return
        val draft = current()
        if (!SetupFlowStateBuilder.canAdvance(draft)) return
        val step = SetupFlowStateBuilder.currentStep(draft)
        if (step == SetupStep.PLAN) start() else update {
            val steps = SetupFlowStateBuilder.steps(it)
            it.copy(step = steps[steps.indexOf(SetupFlowStateBuilder.currentStep(it)) + 1])
        }
    }

    fun onBack() = update {
        val steps = SetupFlowStateBuilder.steps(it)
        it.copy(step = steps[(steps.indexOf(SetupFlowStateBuilder.currentStep(it)) - 1).coerceAtLeast(0)])
    }
    fun reviewAnswers() = update {
        it.copy(step = if (it.fitnessTest == true) SetupStep.TEST else if (it.isSprint && SetupStep.LIFTS in SetupFlowStateBuilder.steps(it)) SetupStep.LIFTS else SetupStep.EQUIPMENT)
    }
    fun setBranch(value: PlanBranch) = update { if (value == it.branch && it.fitnessTest != true) it else it.copy(branch = value, step = SetupStep.GOAL,
        fitnessTest = false, tests = emptyList(), testDate = null, testRun = false, testLifts = emptyList(),
        runGoal = if (it.runGoal == RunGoal.FITNESS_TEST) RunGoal.CARDIO_FITNESS else it.runGoal) }
    fun chooseFitnessTest() = update { it.chooseFitnessTest() }
    fun pickTest(value: TestPick) = update { it.pick(value) }
    fun removeTestPick(id: String) = update { it.removeTestPick(id) }
    fun setTestFormat(id: String, format: TestFormat) = update { it.testFormat(id, format) }
    fun setTestEdition(id: String, edition: String?) = update { it.testEdition(id, edition) }
    fun setLiftReps(id: String, value: Int) = update { draft -> draft.copy(testLifts = draft.testLifts.map {
        if (it.exerciseId == id) it.copy(reps = value.coerceAtLeast(0)) else it
    }) }
    fun setLiftGoal(id: String, value: Double?) = update { draft -> draft.copy(testLifts = draft.testLifts.map {
        if (it.exerciseId == id) it.copy(goalLb = value) else it
    }) }
    fun setCardioFirst(value: Boolean) = update { it.copy(cardioFirst = value) }
    fun setRunGoal(value: RunGoal) = update {
        it.copy(runGoal = value, sprintCardio = false, goalSeconds = if ((it.runGoal == RunGoal.FITNESS_TEST) !=
            (value == RunGoal.FITNESS_TEST)) null else it.goalSeconds)
    }
    fun setSprintEvent(value: SprintEvent) = update { it.copy(sprintEvent = value, sprintCardio = it.branch == PlanBranch.BOTH) }
    fun setSprintedRecently(value: Boolean) = update { it.copy(sprintedRecently = value) }
    fun setHamstringStrain(value: Boolean) = update { it.copy(hamstringStrain = value) }
    fun setFortyOrOlder(value: Boolean) = update { it.copy(fortyOrOlder = value) }
    fun setRunExperience(value: RunExperience) = update { it.copy(runExperience = value) }
    fun setRunningInjury(value: Boolean) = update { it.copy(runningInjury = value) }
    fun setRunEvent(value: RunEvent) = update { it.copy(runEvent = value) }
    fun setEventDate(value: Long?) = update { it.copy(eventDate = value) }
    fun setGoalSeconds(value: Int?) = update { it.copy(goalSeconds = value) }
    fun setTestScore(value: Int?) = update { it.copy(testScore = value) }
    fun setRecent(metres: Int?, seconds: Int?) = update { it.copy(recentMetres = metres, recentSeconds = seconds) }
    fun setLongestByDistance(value: Boolean) = update { it.copy(longestByDistance = value && it.activity != CardioActivity.STAIR_CLIMBER) }
    fun setLongest(value: Int?) = update {
        if (it.longestByDistance) it.copy(longestMetres = value) else it.copy(longestSeconds = value)
    }
    fun setActivity(value: CardioActivity) = update {
        if (value == CardioActivity.STAIR_CLIMBER) it.copy(activity = value, longestByDistance = false, longestMetres = null)
        else it.copy(activity = value)
    }
    fun setMarathonBest(value: Int?) = update { it.copy(marathonBestSeconds = value) }
    fun setTogether(value: BothAnswers.Together) = update { it.copy(together = value) }
    fun setStrengthBlocks(value: Int) = update { it.copy(strengthBlocks = value.coerceIn(0, 2)) }
    fun setSubGoal(value: LiftGoal) = update { it.copy(goal = value) }
    fun setDays(value: Int) = update { it.copy(days = value.coerceIn(1, 6)) }
    fun setMinutes(value: Int) = update { if (value in SetupFlowStateBuilder.minutesOptions) it.copy(minutes = value) else it }
    fun choosePreset(value: EquipmentPreset) = update { it.copy(equipment = value.equipment, mains = null) }
    fun chooseExactly() = update { it.copy(chooseExactly = true) }
    fun toggleEquipment(value: Equipment) = update {
        it.copy(equipment = if (value in it.equipment) it.equipment - value else it.equipment + value, mains = null)
    }
    fun setUnit(value: WeightUnit) = update { it.copy(unit = value) }
    fun setStepOption(row: StepRow, index: Int) = update {
        if (index !in SetupFlowStateBuilder.stepOptionsLb(row, it.unit).indices) it else when (row) {
            StepRow.BAR -> it.copy(barStep = index)
            StepRow.DUMBBELL -> it.copy(dumbbellStep = index)
            StepRow.STACK -> it.copy(stackStep = index)
        }
    }
    fun setExperience(value: LiftExperience) = update { it.copy(experience = value) }
    fun setOlderAdult(value: Boolean) = update { it.copy(olderAdult = value) }
    fun setMain(row: Int, id: String) = update {
        val choices = SetupFlowStateBuilder.mainChoices(it).getOrNull(row).orEmpty()
        if (id !in choices) it else it.copy(mains = SetupFlowStateBuilder.currentMains(it).filterNot(choices::contains) + id)
    }
    fun setRecentWeight(id: String, lb: Double?) = update {
        it.copy(recent = it.recent + (id to (it.recent[id] ?: RecentDraft()).copy(weightLb = lb?.takeIf { value -> value.isFinite() && value > 0 })))
    }
    fun setRecentReps(id: String, reps: Int?) = update {
        it.copy(recent = it.recent + (id to (it.recent[id] ?: RecentDraft()).copy(reps = reps)))
    }
    fun setRecentEffort(id: String, effort: Effort) = update {
        it.copy(recent = it.recent + (id to (it.recent[id] ?: RecentDraft()).copy(effort = effort)))
    }
    fun setTestRequired(id: String, value: Int?) = update {
        it.copy(tests = it.tests.map { test -> if (test.eventId == id) test.copy(required = value) else test })
    }
    fun setTestLast(id: String, value: Int?) = update {
        it.copy(tests = it.tests.map { test -> if (test.eventId == id) test.copy(lastResult = value) else test })
    }
    fun setTestWindow(id: String, value: Int?) = update {
        it.copy(tests = it.tests.map { test -> if (test.eventId == id) test.copy(windowSeconds = value) else test })
    }
    fun setTestDate(value: Long?) = update { it.copy(testDate = value, eventDate = if (it.fitnessTest == true) value else it.eventDate) }
    fun setBalanceDays(value: Boolean) = update { it.copy(balanceDays = value) }
    fun dropLift(id: String) = update {
        val mains = SetupFlowStateBuilder.currentMains(it)
        if (mains.size < 2 || id !in mains || it.testLifts.any { lift -> lift.exerciseId == id } ||
            Planner.sprintLowerMainMissing(SetupFlowStateBuilder.answers(it.copy(mains = mains - id))) != null) it
        else it.copy(mains = mains - id)
    }
    fun longerSessions() = update {
        it.copy(minutes = if (it.isSprint) Planner.fullDoseMinutes(SetupFlowStateBuilder.answers(it)) ?: 90
            else SetupFlowStateBuilder.minutesOptions.firstOrNull { minutes -> minutes > it.minutes } ?: it.minutes)
    }
    fun retryPreview() {
        if (blocked()) return
        previewAnswers = null
        preview.value = PlanPreviewUi.Loading
        previewTick.value += 1
    }

    /** Completion is last: a backup taken between writes must stay in setup, never open Today without its plan. */
    private fun start() {
        val draft = current()
        val answers = SetupFlowStateBuilder.answers(draft)
        val goals = draft.testLifts.mapNotNull { lift -> lift.goalLb?.let { lift.exerciseId to it } }.toMap()
        if (blocked() || complete.value || SetupFlowStateBuilder.currentStep(draft) != SetupStep.PLAN ||
            preview.value !is PlanPreviewUi.Ready || previewAnswers != answers) return
        finish.value = FinishProgress(inFlight = true)
        viewModelScope.launch {
            var reused = false
            var alreadyComplete = false
            try {
                backupService.withRestoreLock {
                    if (firstRun.value && settings.wizardCompleteFlow.first()) {
                        alreadyComplete = true
                        return@withRestoreLock
                    }
                    val remembered = savedState.get<Long>(Keys.CREATED_PLAN_ID)
                    val rememberedPlan = repo.plansFlow.first().firstOrNull { it.id == remembered }
                    // The decoder takes its unit from the caller; plan settings store only steps in lb.
                    val matches = rememberedPlan != null && rememberedPlan.setupAnswers(answers.unit) == answers && rememberedPlan.planSettings.goalsLb == goals &&
                        savedState.get<String>(Keys.CREATED_PLAN_UNIT) == answers.unit.name
                    val id = if (rememberedPlan != null && matches &&
                        repo.planHasDays(rememberedPlan.id)) {
                        reused = true
                        rememberedPlan.id
                    } else {
                        repo.createPlannedPlan(planName(answers), answers, goals).also {
                            savedState[Keys.CREATED_PLAN_UNIT] = answers.unit.name
                            savedState[Keys.CREATED_PLAN_ID] = it
                        }
                    }
                    repo.publishPlannedPlan(id)
                    settings.setUnit(draft.unit)
                    settings.setWizardComplete(true)
                }
                complete.value = true
                diag.log("setup_finish", if (alreadyComplete) "already_complete" to true else "reused" to reused, "outcome" to "ok")
            } catch (e: RestoreInterruption) {
                diag.error("setup.finish", e)
                diag.log("setup_finish", "reused" to reused, "outcome" to e.javaClass.simpleName)
                finish.value = finish.value.copy(error = TransferErrorMessages.of(e))
            } catch (e: IOException) {
                diag.error("setup.finish", e)
                diag.log("setup_finish", "reused" to reused, "outcome" to e.javaClass.simpleName)
                finish.value = finish.value.copy(error = UiText.FileAccessFailure(e.message))
            } finally {
                finish.value = finish.value.copy(inFlight = false)
            }
        }
    }

    internal fun planName(answers: SetupAnswers): String {
        val sprintPlan = answers.branch == PlanBranch.SPRINT || answers.branch == PlanBranch.BOTH && answers.both.sprint
        val distance = SprintEvent.label(answers.sprint.event.metres, DistanceUnit.M)
        val label = when {
            answers.branch == PlanBranch.SPRINT -> distance
            sprintPlan -> context.getString(R.string.setup_flow_sprint_label, distance)
            answers.branch == PlanBranch.LIFT -> context.getString(if (current().fitnessTest == true) R.string.setup_flow_run_test else subGoalLabel(answers.goal))
            else -> context.getString(runGoalLabel(answers.run.goal))
        }
        return context.resources.getQuantityString(when (answers.branch) {
            PlanBranch.SPRINT -> R.plurals.setup_flow_plan_name_sprint
            PlanBranch.BOTH -> R.plurals.setup_flow_plan_name_both
            else -> R.plurals.setup_flow_plan_name
        }, answers.days, label, answers.days)
    }

    /** No confirmation on first run: there is nothing to overwrite, and validation precedes all writes.
     *  A mid-first-run backup keeps setup open and re-seeds from the restored device at Goal. */
    fun restoreFromBackup(uri: Uri) {
        if (blocked() || !firstRun.value || complete.value) return
        restore.value = SetupRestoreState(inFlight = true)
        viewModelScope.launch {
            try {
                // CleanupPending means the restore landed; only bookkeeping is outstanding.
                var note: UiText? = null
                try {
                    // App-scoped: navigation may destroy this ViewModel between the import's two halves.
                    appScope.async(Dispatchers.IO) {
                        context.contentResolver.openInputStream(uri)?.use { backupService.importFrom(it) }
                            ?: throw IOException("no input stream for $uri")
                    }.await()
                } catch (e: RestoreInterruption.CleanupPending) {
                    diag.error("setup.restore", e)
                    note = TransferErrorMessages.of(e)
                }
                // Discard the retry id only once Room has been replaced.
                forgetCreatedPlan()
                if (settings.wizardCompleteFlow.first()) {
                    // Cleanup is retried by startup reconciliation after leaving setup.
                    complete.value = true
                } else {
                    savedState[Keys.DRAFT] = SetupDraftJson.encode(prefill())
                }
                restore.value = SetupRestoreState(error = note)
            } catch (e: BackupError) {
                diag.error("setup.restore", e)
                restore.value = SetupRestoreState(error = TransferErrorMessages.of(e))
            } catch (e: RestoreInterruption) {
                diag.error("setup.restore", e)
                when (e) {
                    is RestoreInterruption.SettingsPending, is RestoreInterruption.CleanupPending -> forgetCreatedPlan()
                    is RestoreInterruption.NotStarted -> Unit
                }
                restore.value = SetupRestoreState(error = TransferErrorMessages.of(e))
            } catch (e: IOException) {
                diag.error("setup.restore", e)
                restore.value = SetupRestoreState(error = UiText.FileAccessFailure(e.message))
            } catch (e: SecurityException) {
                diag.error("setup.restore", e)
                // SAF grants can expire or be revoked after picking the file.
                restore.value = SetupRestoreState(error = UiText.FilePermissionLost)
            }
        }
    }
}
