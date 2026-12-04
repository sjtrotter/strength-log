package cloud.trotter.log.strength.ui.log

import cloud.trotter.log.strength.domain.model.allows
import cloud.trotter.log.strength.ui.day.ConsoleStepsDraft
import cloud.trotter.log.strength.ui.day.ConsoleNumbersDraft
import cloud.trotter.log.strength.domain.model.isMachine

import cloud.trotter.log.strength.domain.model.estimatedReading
import cloud.trotter.log.strength.data.serialization.ConsoleReadoutJson
import cloud.trotter.log.strength.domain.diag.DiagLog
import android.content.Intent
import androidx.activity.result.contract.ActivityResultContract
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import cloud.trotter.log.strength.data.CatalogRepository
import cloud.trotter.log.strength.data.HistoryRepository
import cloud.trotter.log.strength.data.serialization.SetupRecipeJson
import cloud.trotter.log.strength.data.serialization.PlanSettings
import cloud.trotter.log.strength.data.serialization.planSettings
import cloud.trotter.log.strength.data.PlanRepository
import cloud.trotter.log.strength.data.TodayTarget
import cloud.trotter.log.strength.data.TrackerRepository
import cloud.trotter.log.strength.data.catalog.ExerciseCatalog
import cloud.trotter.log.strength.data.db.dao.SessionSummaryRow
import cloud.trotter.log.strength.data.db.dao.SessionTonnageRow
import cloud.trotter.log.strength.data.db.dao.TopSetRow
import cloud.trotter.log.strength.data.db.entity.SessionSetEntity
import cloud.trotter.log.strength.data.prefs.SettingsStore
import cloud.trotter.log.strength.data.serialization.SessionPlanJson
import cloud.trotter.log.strength.domain.model.CardioActivity
import cloud.trotter.log.strength.domain.model.Program
import cloud.trotter.log.strength.domain.units.WeightStepper
import cloud.trotter.log.strength.domain.units.Bodyweight
import cloud.trotter.log.strength.domain.units.WeightUnit
import cloud.trotter.log.strength.time.CivilTimeSource
import cloud.trotter.log.strength.transfer.health.BodyweightPrompt
import cloud.trotter.log.strength.transfer.health.ExternalSessionFormatter
import cloud.trotter.log.strength.transfer.health.ExternalSessionRow
import cloud.trotter.log.strength.transfer.health.HealthConnectReader
import cloud.trotter.log.strength.transfer.health.SessionPublisher
import cloud.trotter.log.strength.data.CardioEdit
import cloud.trotter.log.strength.domain.model.CardioSetResult
import cloud.trotter.log.strength.domain.model.CardioSetStatus
import cloud.trotter.log.strength.domain.model.DistanceSource
import cloud.trotter.log.strength.domain.model.ReadingSource
import cloud.trotter.log.strength.domain.model.Measure
import cloud.trotter.log.strength.domain.progression.FinishedRule
import cloud.trotter.log.strength.domain.units.DistanceUnit
import cloud.trotter.log.strength.ui.day.CardioReadingEntry
import cloud.trotter.log.strength.ui.day.CardioReadingInput
import cloud.trotter.log.strength.ui.day.formatCardioTime
import cloud.trotter.log.strength.ui.day.CardioEntryDraft
import cloud.trotter.log.strength.ui.log.share.ShareCardService
import dagger.hilt.android.lifecycle.HiltViewModel
import javax.inject.Inject
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import cloud.trotter.log.strength.data.db.entity.CardioSessionEntity

data class CardioEditGps(val row: CardioSetResult, val prescribed: Boolean = false, val distanceEdited: Boolean = false) {
    val metres: Int? get() = row.metres.takeIf { row.distanceSource == DistanceSource.GPS }
    val reading: Int? get() = storedReading.takeIf { row.readingSource == ReadingSource.GPS }
    private val storedReading: Int? get() = when (row.spec.end) {
        is Measure.Time -> row.metresAtEnd
        is Measure.Distance -> row.secondsAtEnd
    }
    val readingShown: Boolean get() = FinishedRule.awaitsReading(row) || when (val end = row.spec.end) {
        is Measure.Time -> row.status == CardioSetStatus.FINISHED && row.elapsedSeconds >= end.seconds
        is Measure.Distance -> (row.metres ?: 0) >= end.metres
    }
    fun preview(seconds: Int, metres: Int?): CardioEditGps? {
        val edited = CardioEdit.apply(row, seconds, metres, null, prescribed = prescribed, distanceEdited = distanceEdited) ?: return null
        return if (prescribed || row.estimatedReading()) copy(row = edited) else this
    }
    /** At equality, prescribed and estimated readings come from the totals, so a separate draft does not apply. */
    fun readingApplies(seconds: Int, metres: Int?): Boolean {
        val preview = preview(seconds, metres) ?: this
        return preview.readingShown && !((prescribed || row.estimatedReading()) &&
            (preview.row.spec.end as? Measure.Time)?.seconds == seconds)
    }

    fun readingText(unit: DistanceUnit): String = storedReading?.let {
        if (row.spec.end is Measure.Time) unit.inputText(it) else formatCardioTime(it)
    }.orEmpty()
}

/**
 * The Log screen ViewModel (PLAN.md A1; Health Connect read path; journal
 * sections per docs/briefs/journal.md). An editable, reverse-chronological
 * view of the user's own session history, led by the three derived journal
 * sections, plus a Health Connect section that lists other apps' strength
 * sessions (marked external) and surfaces the bodyweight-GOAL prompt.
 *
 * Own-history: a session's sets are fetched lazily on expand and cached in
 * [expandedSets]. Which session is expanded, which month the calendar is
 * showing, and whether the bodyweight prompt was dismissed live in
 * [SavedStateHandle] (PLAN.md A6: ephemeral UI state survives rotation/process
 * death).
 *
 * The journal sections cost two aggregate queries for the whole screen
 * ([HistoryRepository.topSetHistoryFlow], [HistoryRepository.sessionTonnageFlow])
 * plus the session list the screen already streams — never one query per card.
 * All of their shaping is [JournalBuilder]'s.
 *
 * The Health Connect reads are entirely degrade-safe: with no provider [healthData]
 * stays empty and the section hides itself, so the Log screen is fully functional
 * without Health Connect (A3). What the section does *not* hide is the connection
 * itself: [onResumed] re-reads the workout-write grant every time the screen
 * resumes, so a permission that was never given — or was revoked in the Health
 * Connect app — reads as "not connected" on the next visit instead of looking
 * exactly like a working export.
 *
 * "Today" comes from [CivilTimeSource], not from a `Clock` read when some other
 * flow happens to emit — see [journal].
 */
@OptIn(ExperimentalCoroutinesApi::class)
@HiltViewModel
class LogViewModel @Inject constructor(
    private val repo: HistoryRepository,
    private val healthReader: HealthConnectReader,
    private val sessionPublisher: SessionPublisher,
    private val shareCardService: ShareCardService,
    private val savedState: SavedStateHandle,
    private val civilTimeSource: CivilTimeSource,
    private val settings: SettingsStore,
    private val plans: PlanRepository,
    private val catalog: CatalogRepository,
    tracker: TrackerRepository,
    private val diag: DiagLog = DiagLog.None,
) : ViewModel() {

    private val expandedSessionId: StateFlow<Long?> = savedState.getStateFlow(KEY_EXPANDED, null)
    private val expandedSets = MutableStateFlow<Map<Long, List<SessionSetEntity>>>(emptyMap())
    private val editingSessionId: StateFlow<Long?> = savedState.getStateFlow(KEY_EDITING, null)
    private val pendingDeletion = MutableStateFlow<PendingDeletion?>(null)
    private var deletionExpiry: Job? = null
    private val cardioEditId: StateFlow<Long?> = savedState.getStateFlow(KEY_CARDIO_EDIT, null)
    private val cardioEditDraft: StateFlow<CardioEntryDraft?> = savedState.getStateFlow(KEY_CARDIO_EDIT_DRAFT, null)
    private val distanceUnit = settings.distanceUnitFlow.stateIn(viewModelScope, SharingStarted.Eagerly, DistanceUnit.MI)
    private val savedCardioEditSteps = savedState.getStateFlow<ConsoleStepsDraft?>(KEY_CARDIO_EDIT_STEPS, null)
    val cardioEditSteps: StateFlow<ConsoleStepsDraft?> = combine(savedCardioEditSteps, cardioEditId, repo.cardioSessionsFlow) { draft, id, sessions ->
        draft ?: sessions.firstOrNull { it.id == id }?.let { ConsoleStepsDraft.from(it.consoleJson?.let(ConsoleReadoutJson::decode)) }
    }.stateIn(viewModelScope, SharingStarted.Eagerly, null)
    private val savedCardioEditNumbers = savedState.getStateFlow<ConsoleNumbersDraft?>(KEY_CARDIO_EDIT_NUMBERS, null)
    val cardioEditNumbers: StateFlow<ConsoleNumbersDraft?> = combine(savedCardioEditNumbers, cardioEditId, repo.cardioSessionsFlow) { draft, id, sessions ->
        draft ?: sessions.firstOrNull { it.id == id }?.let { session ->
            CardioActivity.entries.firstOrNull { it.name == session.activity }?.let { activity ->
                ConsoleNumbersDraft.create(activity, distanceUnit.value, session.consoleJson?.let(ConsoleReadoutJson::decode))
            }
        }
    }.stateIn(viewModelScope, SharingStarted.Eagerly, null)
    val cardioEditReading: StateFlow<CardioReadingInput?> = savedState.getStateFlow(KEY_CARDIO_EDIT_READING, null)
    private val cardioEditDistanceTyped: StateFlow<Boolean> = savedState.getStateFlow(KEY_CARDIO_EDIT_DISTANCE_TYPED, false)
    val cardioEditGps: StateFlow<CardioEditGps?> = combine(cardioEditId, repo.cardioSetResultsFlow, repo.cardioSessionsFlow,
        cardioEditDistanceTyped) { id, sets, sessions, distanceEdited ->
        sets[id]?.singleOrNull()?.let { row -> CardioEditGps(row,
            sessions.firstOrNull { it.id == id }?.consoleJson?.let(ConsoleReadoutJson::decode)?.planned == true, distanceEdited = distanceEdited) }
    }.stateIn(viewModelScope, SharingStarted.Eagerly, null)
    private val cardioEditSaving = MutableStateFlow(false)
    private val cardioEditSaveFailed = MutableStateFlow(false)
    private val editMutex = Mutex()
    private val bodyweightDismissed: StateFlow<Boolean> = savedState.getStateFlow(KEY_BW_DISMISSED, false)
    private val healthData = MutableStateFlow(HealthData())

    /** True for the length of one backfill run — a bare field on purpose: it is
     *  the spinner on a button, not user data, and a process death during the
     *  run simply leaves the (unset) one-shot flag offering it again. */
    private val backfillRunning = MutableStateFlow(false)

    /**
     * The share card's ACTION_SEND intent, ready for the UI to launch — a bare
     * field, deliberately not [SavedStateHandle] (same reasoning as
     * [cloud.trotter.log.strength.ui.day.DayViewModel]'s cascade
     * ceremony): a rendered [Intent] can't cross process death anyway, and
     * losing it there loses nothing the user typed — a re-tap of SHARE
     * regenerates the same card. Set only by [shareSession]; cleared by
     * [shareHandled] once the UI has launched it, so a rotation never
     * re-fires the chooser.
     */
    private val _pendingShare = MutableStateFlow<Intent?>(null)
    val pendingShare: StateFlow<Intent?> = _pendingShare.asStateFlow()

    /** Months back from the current one, never positive (journal §1.3). */
    private val calendarOffset: StateFlow<Int> = savedState.getStateFlow(KEY_MONTH_OFFSET, 0)

    private val sessionHistory = combine(
        repo.sessionSummariesFlow, repo.sessionNotesFlow, catalog.catalogFlow,
    ) { summaries, notes, exercises ->
        SessionHistory(summaries, notes, exercises)
    }

    private val ownSessions = combine(
        sessionHistory,
        settings.unitFlow,
        expandedSessionId,
        expandedSets,
        editingSessionId,
    ) { history, unit, expandedId, setsCache, editingId ->
        history.summaries.map { summary ->
            buildItem(summary, unit, expandedId, setsCache[summary.session.id], editingId,
                history.notes[summary.session.id].orEmpty(), history.exercises)
        }
    }

    private val historyItems = combine(
        ownSessions, repo.cardioSessionsFlow, pendingDeletion, repo.cardioSetResultsFlow,
    ) { strength, cardio, deleted, sets ->
        val items = LogScreenBuilder.interleave(strength, cardio.map {
            LogScreenBuilder.cardioItem(it, sets[it.id].orEmpty())
        }).toMutableList()
        deleted?.let { pending ->
            items.add(pending.index.coerceIn(0, items.size), pending.item.copy(undoPending = true, editing = false))
        }
        items
    }

    private val cardioEditor = combine(cardioEditId, cardioEditDraft, repo.cardioSessionsFlow, repo.cardioSetResultsFlow) { id, draft, sessions, sets ->
        val session = sessions.firstOrNull { it.id == id }
        val entry = if (session != null) draft?.copy(startedAt = session.startedAt) else null
        val console = session?.consoleJson?.let(ConsoleReadoutJson::decode)
        val allowed = CardioActivity.entries.filter { activity ->
            sets[id].orEmpty().all { it.allows(activity) } && console?.allows(activity) != false
        }.toSet()
        Triple(entry, if (entry?.measuresEditable == false) session?.completedAt else entry?.completedAt, allowed)
    }

    private val mainLifts = combine(
        plans.programFlow, catalog.catalogFlow, plans.selectedPlanFlow,
    ) { program, catalog, plan ->
        val planSettings = plan?.planSettings ?: PlanSettings()
        JournalBuilder.mainLifts(program, catalog, planSettings.goalsLb, planSettings.legacyMains) to
            plan?.recipeJson?.let(SetupRecipeJson::lifts)
                .orEmpty().associate { it.exerciseId to it.reps }
    }

    private val journalHistory = combine(
        repo.topSetHistoryFlow,
        repo.sessionTonnageFlow,
        repo.sessionSummariesFlow,
        settings.unitFlow,
        repo.cardioSessionsFlow,
        ::JournalHistory,
    ).combine(combine(repo.cardioSetResultsFlow, repo.liftSetsFlow, ::Pair)) { history, (sets, lifts) ->
        Triple(history, sets, lifts)
    }

    /**
     * The journal sections all hang off *today* — the today marker, the
     * month grid, the twelve-week window — so the civil day is an upstream flow
     * like any other. When the day turns under a parked screen, or the device
     * changes zone, this re-emits and the sections are rebuilt in the new day
     * and the new zone; a `Clock` read inside the lambda could only ever be as
     * fresh as the last database change.
     */
    private val journal = combine(
        journalHistory,
        mainLifts,
        calendarOffset,
        civilTimeSource.civilTime,
        repo.testResultsFlow,
    ) { (history, sets, lifts), (mains, testReps), offset, now, results ->
        JournalUiState(
            trajectories = JournalBuilder.trajectories(mains, history.topSets, history.unit, now.zone, testReps, lifts),
            volume = JournalBuilder.volume(history.tonnage, history.unit, now.date, now.zone),
            calendar = JournalBuilder.calendar(history.sessions, offset, now.date, now.zone, history.cardio),
            weeklyDistance = JournalBuilder.weeklyDistance(history.cardio, sets, now.date, now.zone),
            cardioTrends = JournalBuilder.cardioTrends(history.cardio, sets, now.zone),
            testTrends = JournalBuilder.testTrends(results, now.zone),
        )
    }

    private val healthUi = combine(
        healthData,
        settings.lifterProfileFlow,
        settings.unitFlow,
        bodyweightDismissed,
    ) { health, profile, unit, dismissed -> buildHealthUi(health, profile.bodyweightLb, unit, dismissed) }

    private val nextDay = tracker.todayTargetFlow.flatMapLatest { target ->
        if (target is TodayTarget.Day) plans.programFor(target.plan.id).map { it.dayToShow(target.dayId)?.id }
        else flowOf(null)
    }.distinctUntilChanged()
    private val programState = combine(plans.programFlow, nextDay) { program, dayId ->
        (program.days.isNotEmpty() || dayId != null) to dayId
    }

    private val backfillState = combine(settings.healthBackfillDoneFlow, backfillRunning, ::BackfillState)

    val uiState: StateFlow<LogUiState> = combine(
        historyItems,
        journal,
        healthUi,
        programState,
        backfillState,
    ) { sessions, journalState, health, program, backfill ->
        LogUiState(
            sessions = sessions,
            journal = journalState,
            // The offer counts the sessions this screen is already showing, so it
            // needs no query of its own and can't disagree with the list.
            health = health.copy(backfill = backfillOffer(health.publishing, backfill, sessions.size)),
            hasProgram = program.first,
            nextDayId = program.second,
        )
    }.combine(combine(cardioEditor, cardioEditSaving, cardioEditSaveFailed, ::Triple)) { state, (editor, saving, failed) ->
        state.copy(cardioEdit = editor.first, cardioEditCompletedAt = editor.second, cardioEditSaving = saving,
            cardioEditAllowedActivities = editor.third, cardioEditSaveFailed = failed)
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(STOP_TIMEOUT_MS), LogUiState())

    init {
        // No onResumed() here: the route drives it on every resume, so the grant
        // is read when the screen is actually in front rather than once when this
        // ViewModel happened to be constructed.
        //
        // expandedSessionId survives process death via SavedStateHandle, but
        // expandedSets is an in-memory cache and doesn't — without this, a
        // restored VM shows the row expanded with no content until the user
        // collapses and re-expands it. Fetch through the same path as a tap.
        expandedSessionId.value?.let(::fetchExpandedSets)
    }

    /** Expanding a session that isn't cached yet fetches its sets once; expanding
     *  an already-expanded session collapses it instead (accordion, one at a time). */
    fun toggleExpanded(sessionId: Long) {
        val next = if (expandedSessionId.value == sessionId) null else sessionId
        savedState[KEY_EXPANDED] = next
        if (next != null) fetchExpandedSets(next)
    }

    fun toggleEdit(sessionId: Long) {
        savedState[KEY_EDITING] = if (editingSessionId.value == sessionId) null else sessionId
        if (expandedSets.value[sessionId] == null) fetchExpandedSets(sessionId)
    }

    fun updateSessionSet(sessionId: Long, setId: Long, transform: (SessionSetEntity) -> SessionSetEntity) {
        viewModelScope.launch {
            val changed = editMutex.withLock {
                val current = expandedSets.value[sessionId]?.firstOrNull { it.id == setId } ?: return@withLock false
                val updated = repo.updateSessionSet(transform(current))
                expandedSets.update { cache ->
                    cache + (sessionId to cache.getValue(sessionId).map { if (it.id == setId) updated else it })
                }
                true
            }
            if (changed) sessionPublisher.replace(sessionId)
        }
    }

    fun updateSessionSetWeight(sessionId: Long, setId: Long, displayWeight: Double) {
        viewModelScope.launch {
            val unit = settings.unitFlow.first()
            updateSessionSet(sessionId, setId) { it.copy(weightLb = unit.toLb(displayWeight)) }
        }
    }

    fun updateSessionSetReps(sessionId: Long, setId: Long, reps: Int) =
        updateSessionSet(sessionId, setId) { it.copy(reps = reps) }

    fun updateSessionSetSeconds(sessionId: Long, setId: Long, seconds: Int) =
        updateSessionSet(sessionId, setId) { it.copy(seconds = seconds) }

    fun updateSessionSetDone(sessionId: Long, setId: Long, done: Boolean) =
        updateSessionSet(sessionId, setId) { it.copy(done = done) }

    fun setSessionNote(sessionId: Long, text: String) {
        viewModelScope.launch { repo.setSessionNote(sessionId, text) }
    }

    fun editCardio(cardioId: Long) {
        if (cardioEditSaving.value) return
        viewModelScope.launch {
            val session = repo.cardioSession(cardioId) ?: return@launch
            val results = repo.cardioSetsFor(cardioId)
            if (cardioEditSaving.value) return@launch
            cardioEditSaveFailed.value = false
            savedState[KEY_CARDIO_EDIT_DRAFT] = CardioEntryDraft(
                activity = CardioActivity.entries.firstOrNull { it.name == session.activity } ?: CardioActivity.ROAD_RUN,
                startedAt = session.startedAt,
                seconds = session.seconds,
                metresText = results.singleOrNull()?.metres?.toString().orEmpty(),
                note = session.note,
                measuresEditable = results.size == 1,
            )
            val activity = CardioActivity.entries.firstOrNull { it.name == session.activity } ?: CardioActivity.ROAD_RUN
            savedState[KEY_CARDIO_EDIT_NUMBERS] = ConsoleNumbersDraft.create(activity, distanceUnit.value,
                session.consoleJson?.let(ConsoleReadoutJson::decode))
            savedState[KEY_CARDIO_EDIT_STEPS] = ConsoleStepsDraft.from(session.consoleJson?.let(ConsoleReadoutJson::decode))
            savedState[KEY_CARDIO_EDIT_DISTANCE_TYPED] = false
            savedState[KEY_CARDIO_EDIT_READING] = null
            savedState[KEY_CARDIO_EDIT] = cardioId
        }
    }

    fun markCardioEditDistanceTyped() {
        if (!cardioEditSaving.value && cardioEditId.value != null) savedState[KEY_CARDIO_EDIT_DISTANCE_TYPED] = true
    }

    fun changeCardioEditSteps(draft: ConsoleStepsDraft) {
        if (!cardioEditSaving.value && cardioEditDraft.value != null) savedState[KEY_CARDIO_EDIT_STEPS] = draft
    }

    fun changeCardioEditNumbers(draft: ConsoleNumbersDraft) {
        if (!cardioEditSaving.value && cardioEditDraft.value != null) savedState[KEY_CARDIO_EDIT_NUMBERS] = draft
    }

    fun changeCardioEdit(draft: CardioEntryDraft) {
        if (cardioEditSaving.value) return
        val current = cardioEditDraft.value ?: return
        if (current.activity != draft.activity) {
            savedState[KEY_CARDIO_EDIT_STEPS] = ConsoleStepsDraft()
            savedState[KEY_CARDIO_EDIT_NUMBERS] = ConsoleNumbersDraft.create(draft.activity, distanceUnit.value)
            if (draft.activity == CardioActivity.STAIR_CLIMBER) savedState[KEY_CARDIO_EDIT_READING] = null
        }
        savedState[KEY_CARDIO_EDIT_DRAFT] = draft.copy(startedAt = current.startedAt, measuresEditable = current.measuresEditable)
    }

    fun dismissCardioEdit() {
        if (cardioEditSaving.value) return
        savedState[KEY_CARDIO_EDIT] = null
        savedState[KEY_CARDIO_EDIT_DRAFT] = null
        savedState[KEY_CARDIO_EDIT_STEPS] = null
        savedState[KEY_CARDIO_EDIT_NUMBERS] = null
        savedState[KEY_CARDIO_EDIT_DISTANCE_TYPED] = false
        savedState[KEY_CARDIO_EDIT_READING] = null
    }

    private fun dismissCardioEdit(id: Long, draft: CardioEntryDraft) {
        if (cardioEditId.value != id || cardioEditDraft.value !== draft) return
        savedState[KEY_CARDIO_EDIT] = null
        savedState[KEY_CARDIO_EDIT_DRAFT] = null
        savedState[KEY_CARDIO_EDIT_STEPS] = null
        savedState[KEY_CARDIO_EDIT_NUMBERS] = null
        savedState[KEY_CARDIO_EDIT_DISTANCE_TYPED] = false
        savedState[KEY_CARDIO_EDIT_READING] = null
    }

    fun changeCardioEditReading(text: String) {
        if (cardioEditSaving.value) return
        val id = cardioEditId.value ?: return
        val draft = cardioEditDraft.value ?: return
        val unit = DistanceUnit.forActivity(distanceUnit.value, draft.activity)
        savedState[KEY_CARDIO_EDIT_READING] = CardioReadingInput("cardio:$id", 0, text, unit)
    }

    fun saveCardioEdit() {
        if (cardioEditSaving.value) return
        val id = cardioEditId.value ?: return
        val draft = cardioEditDraft.value ?: return
        cardioEditSaveFailed.value = false
        cardioEditSaving.value = true
        viewModelScope.launch {
            try {
                val now = civilTimeSource.civilTime.first().instant.toEpochMilli()
                val session = requireNotNull(repo.cardioSession(id))
                val entry = draft.copy(startedAt = session.startedAt)
                val completedAt = if (entry.measuresEditable) entry.completedAt else session.completedAt
                require(entry.valid(now, completedAt))
                val rows = repo.cardioSetsFor(id)
                require(rows.all { it.allows(draft.activity) } &&
                    session.consoleJson?.let { ConsoleReadoutJson.decode(it).allows(draft.activity) } != false) {
                    "incompatible activity and cardio session"
                }
                val row = rows.singleOrNull()
                val prescribed = session.consoleJson?.let(ConsoleReadoutJson::decode)?.planned == true
                val readingApplies = entry.measuresEditable && row?.let {
                    CardioEditGps(it, prescribed, cardioEditDistanceTyped.value)
                        .readingApplies(entry.seconds, entry.metres)
                } == true
                val unit = DistanceUnit.forActivity(distanceUnit.value, draft.activity)
                val input = cardioEditReading.value?.takeIf {
                    readingApplies && it.runId == "cardio:$id" && (it.unit == unit || row?.spec?.end is Measure.Distance)
                }
                val value = if (row == null || input == null || input.text.isBlank() || (!row.estimatedReading() && input.text == CardioEditGps(row).readingText(input.unit))) null
                    else CardioReadingEntry.value(row.spec.end, input.text, input.unit)
                require(input == null || input.text.isBlank() || row == null ||
                    (!row.estimatedReading() && input.text == CardioEditGps(row).readingText(input.unit)) || value != null)
                require(row == null || !entry.measuresEditable || CardioEdit.apply(row, entry.seconds, entry.metres, value, prescribed = prescribed,
                    distanceEdited = cardioEditDistanceTyped.value) != null)
                val steps = cardioEditSteps.value ?: ConsoleStepsDraft.from(session.consoleJson?.let(ConsoleReadoutJson::decode))
                require(draft.activity != CardioActivity.STAIR_CLIMBER || steps.valid)
                val console = if (draft.activity.isMachine) requireNotNull((cardioEditNumbers.value ?: ConsoleNumbersDraft.create(draft.activity, distanceUnit.value,
                    session.consoleJson?.let(ConsoleReadoutJson::decode))).readout(draft.activity))
                    .let { if (draft.activity == CardioActivity.STAIR_CLIMBER) steps.apply(it) else it } else null
                repo.updateCardioSession(
                    id, draft.activity,
                    draft.seconds.takeIf { draft.measuresEditable },
                    draft.metres.takeIf { draft.measuresEditable }, draft.note, readingAtEnd = value,
                    distanceEdited = cardioEditDistanceTyped.value, console = console,
                )
                dismissCardioEdit(id, draft)
                viewModelScope.launch { sessionPublisher.replaceCardio(id) }
            } catch (error: CancellationException) {
                throw error
            } catch (error: Exception) {
                diag.error("history.cardio_edit", error)
                cardioEditSaveFailed.value = true
            } finally {
                cardioEditSaving.value = false
            }
        }
    }

    fun deleteSession(sessionId: Long) {
        viewModelScope.launch {
            val currentItems = uiState.value.sessions
            val index = currentItems.indexOfFirst { it.sessionId == sessionId }
            val item = currentItems.getOrNull(index) ?: return@launch
            val deleted = repo.deleteSession(sessionId) ?: return@launch
            savedState[KEY_EDITING] = null
            savedState[KEY_EXPANDED] = null
            expandedSets.update { it - sessionId }
            pendingDeletion.value = PendingDeletion(item, deleted, index)
            sessionPublisher.delete(sessionId)
            deletionExpiry?.cancel()
            deletionExpiry = launch {
                delay(UNDO_WINDOW_MS)
                pendingDeletion.value = null
            }
        }
    }

    fun undoDeleteSession() {
        val pending = pendingDeletion.value ?: return
        pendingDeletion.value = null
        deletionExpiry?.cancel()
        viewModelScope.launch {
            repo.restoreSession(pending.deleted)
            sessionPublisher.publish(pending.deleted.session.id)
        }
    }

    /**
     * The SHARE tap (docs/briefs/session-share.md §1/§4) — the only path
     * that ever produces a share intent. Rendering runs off the main thread
     * inside [ShareCardService]; once it's back, [pendingShare] carries the
     * built intent for the UI to launch.
     */
    fun shareSession(sessionId: Long) {
        viewModelScope.launch {
            shareCardService.buildShareIntent(sessionId)?.let { _pendingShare.value = it }
        }
    }

    /** Called once the UI has launched [pendingShare], so it doesn't fire again. */
    fun shareHandled() {
        _pendingShare.value = null
    }

    private fun fetchExpandedSets(sessionId: Long) {
        if (sessionId in expandedSets.value) return
        viewModelScope.launch {
            val sets = repo.sessionSets(sessionId)
            expandedSets.update { it + (sessionId to sets) }
        }
    }

    /** Pages the calendar by [delta] months, clamped at the current month —
     *  there is nothing to show ahead of today (journal §1.3). */
    fun pageCalendar(delta: Int) {
        savedState[KEY_MONTH_OFFSET] = (calendarOffset.value + delta).coerceAtMost(0)
    }

    /** The Health Connect permission-request contract for the screen's launcher:
     *  permissions are requested lazily, from this entry point, only when the
     *  user taps Connect. */
    fun permissionContract(): ActivityResultContract<Set<String>, Set<String>> =
        healthReader.permissionRequestContract()

    val requestedPermissions: Set<String> get() = healthReader.requestedPermissions

    /**
     * Everything this screen re-reads when it comes back in front. Both facts
     * can have changed while it was away without anything this ViewModel
     * observes having emitted: the Health Connect grant lives in another app,
     * and the civil day belongs to the device.
     *
     * Leaving the screen for longer than [STOP_TIMEOUT_MS] restarts civil-time
     * collection on its own; the Health Connect grant is only re-read here.
     * This hook closes the shorter gap, where the user glances away and comes
     * straight back.
     */
    fun onResumed() {
        refreshHealth()
        civilTimeSource.refresh()
    }

    /** Re-reads Health Connect — on every resume of the Log screen and after a
     *  permission result. The grant is queried, never cached: that is what makes a
     *  permission revoked elsewhere show up here next visit. The reader is already
     *  degrade-safe; this extra guard means even an unexpected provider failure
     *  can only leave the section empty, never crash the Log screen (A3). */
    fun refreshHealth() {
        viewModelScope.launch {
            healthData.value = runCatching {
                if (!healthReader.isAvailable()) {
                    HealthData(available = false)
                } else {
                    HealthData(
                        available = true,
                        publishing = healthReader.publishesWorkouts(),
                        externalSessions = ExternalSessionFormatter.format(healthReader.externalWorkouts()),
                        latestWeightLb = healthReader.latestBodyweightLb(),
                    )
                }
            }.onFailure { diag.error("health.refresh", it) }.getOrDefault(HealthData())
        }
    }

    /**
     * The backfill tap: publishes every logged session, then marks the one-shot
     * flag — but only if the publisher reports that all of them landed. A
     * partial failure leaves the flag unset, so the offer is still standing on
     * the next visit rather than claiming a success that didn't happen.
     */
    fun publishPastWorkouts() {
        if (backfillRunning.value) return
        backfillRunning.value = true
        viewModelScope.launch {
            try {
                val sessionIds = repo.sessionSummariesFlow.first().map { it.session.id }
                val cardioIds = repo.cardioSessionsFlow.first().map { it.id }
                val strengthPublished = sessionPublisher.publishAll(sessionIds)
                val cardioPublished = sessionPublisher.publishAllCardio(cardioIds)
                if (strengthPublished && cardioPublished) settings.setHealthBackfillDone()
            } finally {
                backfillRunning.value = false
            }
        }
    }

    /** Applies the Health Connect bodyweight only on the user's explicit choice. */
    fun applyBodyweightPrompt() {
        viewModelScope.launch {
            val bodyweight = settings.lifterProfileFlow.first().bodyweightLb ?: return@launch
            val data = BodyweightPrompt.evaluate(healthData.value.latestWeightLb, bodyweight) ?: return@launch
            settings.updateLifterProfile { it.copy(bodyweightLb = BodyweightPrompt.appliedBodyweightLb(data)) }
            savedState[KEY_BW_DISMISSED] = true
        }
    }

    fun dismissBodyweightPrompt() {
        savedState[KEY_BW_DISMISSED] = true
    }

    private fun buildHealthUi(
        data: HealthData,
        configBodyweightLb: Double?,
        unit: WeightUnit,
        dismissed: Boolean,
    ): HealthSectionUi {
        val promptData = if (dismissed || configBodyweightLb == null) {
            null
        } else {
            BodyweightPrompt.evaluate(data.latestWeightLb, configBodyweightLb)
        }
        return HealthSectionUi(
            available = data.available,
            publishing = data.publishing,
            externalSessions = data.externalSessions,
            bodyweightPrompt = promptData?.let {
                BodyweightPromptUi(
                    currentDisplay = WeightStepper.format(Bodyweight.display(it.currentConfigLb, unit)),
                    healthConnectDisplay = WeightStepper.format(Bodyweight.display(it.healthConnectLb, unit)),
                )
            },
        )
    }

    private fun buildItem(
        summary: SessionSummaryRow,
        unit: WeightUnit,
        expandedId: Long?,
        cachedSets: List<SessionSetEntity>?,
        editingId: Long?,
        note: String,
        exercises: ExerciseCatalog,
    ): SessionListItem {
        val session = summary.session
        val expanded = session.id == expandedId
        return SessionListItem(
            sessionId = session.id,
            dateDisplay = LogScreenBuilder.dateDisplay(session.completedAt),
            dayLetter = session.dayId,
            dayIndex = Program.accentIndex(session.dayId),
            dayTitle = session.dayTitle,
            setCount = summary.setCount,
            bodyweightDisplay = LogScreenBuilder.bodyweightDisplay(session.bodyweightLb, unit),
            expanded = expanded,
            exerciseGroups = if (expanded && cachedSets != null) {
                LogScreenBuilder.groupByExercise(cachedSets, unit)
            } else {
                null
            },
            completedAt = session.completedAt,
            editing = session.id == editingId,
            note = note,
            unit = unit,
            planName = session.planName,
            planId = session.planId,
            liftNotes = if (expanded) {
                session.plannedJson?.let { json ->
                    runCatching { SessionPlanJson.decode(json) }.getOrNull()
                }.orEmpty().filter { !it.retired && !it.note.isNullOrBlank() }.map { track ->
                    SessionLiftNote(exercises.find(track.exerciseId)?.name ?: track.exerciseId, track.note.orEmpty())
                }.distinct()
            } else {
                emptyList()
            },
        )
    }

    /**
     * The one-shot backfill offer, or null when there is nothing to offer: no
     * export is happening ([publishing] false — a backfill would write nothing
     * and then wrongly mark itself done), the backfill has already run, or there
     * is no history yet.
     *
     * The gap this contract accepts: "done" is one flag, not per-session publish
     * state, so a session completed *after* a successful backfill while the grant
     * happened to be off is never offered again. Closing it would mean tracking a
     * published/unpublished bit per session, or re-offering after every workout —
     * both worse than the miss, since the grant being off is itself visible on
     * this screen.
     */
    private fun backfillOffer(publishing: Boolean, state: BackfillState, sessionCount: Int): BackfillOfferUi? {
        if (!publishing || state.done || sessionCount == 0) return null
        return BackfillOfferUi(
            label = LogScreenBuilder.backfillLabel(sessionCount, state.running),
            enabled = !state.running,
        )
    }

    /** The two facts the backfill offer turns on: whether it has ever completed,
     *  and whether it is running right now. */
    private data class BackfillState(val done: Boolean, val running: Boolean)

    private data class SessionHistory(
        val summaries: List<SessionSummaryRow>,
        val notes: Map<Long, String>,
        val exercises: ExerciseCatalog,
    )

    /** The three history reads the journal sections share, kept together so the
     *  section builders run off one combine rather than one per card. */
    private data class JournalHistory(
        val topSets: List<TopSetRow>,
        val tonnage: List<SessionTonnageRow>,
        val sessions: List<SessionSummaryRow>,
        val unit: WeightUnit,
        val cardio: List<CardioSessionEntity>,
    )

    /** The raw Health Connect read snapshot, before display formatting. */
    private data class HealthData(
        val available: Boolean = false,
        val publishing: Boolean = false,
        val externalSessions: List<ExternalSessionRow> = emptyList(),
        val latestWeightLb: Double? = null,
    )

    private data class PendingDeletion(
        val item: SessionListItem,
        val deleted: HistoryRepository.DeletedSession,
        val index: Int,
    )

    private companion object {
        const val KEY_EXPANDED = "log_expanded_session"
        const val KEY_BW_DISMISSED = "log_bodyweight_dismissed"
        const val KEY_MONTH_OFFSET = "log_calendar_month_offset"
        const val KEY_EDITING = "log_editing_session"
        const val KEY_CARDIO_EDIT_STEPS = "log_cardio_edit_steps"
        const val KEY_CARDIO_EDIT_NUMBERS = "log_cardio_edit_numbers"
        const val KEY_CARDIO_EDIT = "log_cardio_edit_id"
        const val KEY_CARDIO_EDIT_READING = "log_cardio_edit_reading"
        const val KEY_CARDIO_EDIT_DRAFT = "log_cardio_edit_draft"
        const val KEY_CARDIO_EDIT_DISTANCE_TYPED = "log_cardio_edit_distance_typed"
        const val STOP_TIMEOUT_MS = 5_000L
        const val UNDO_WINDOW_MS = 5_000L
    }
}
