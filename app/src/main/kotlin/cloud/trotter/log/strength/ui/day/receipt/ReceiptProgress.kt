package cloud.trotter.log.strength.ui.day.receipt

import cloud.trotter.log.strength.data.serialization.RunResult
import cloud.trotter.log.strength.data.serialization.runResult
import cloud.trotter.log.strength.data.serialization.SetupRecipeJson
import cloud.trotter.log.strength.domain.planner.RunPhase
import cloud.trotter.log.strength.ui.day.NextTimeGate
import cloud.trotter.log.strength.data.serialization.planSettings
import cloud.trotter.log.strength.domain.progression.SprintDose
import cloud.trotter.log.strength.domain.progression.CardioChange
import cloud.trotter.log.strength.data.CardioJudge
import android.os.Parcelable
import cloud.trotter.log.strength.data.DayTracks
import cloud.trotter.log.strength.data.HistoryRepository
import cloud.trotter.log.strength.data.resolvedActivity
import cloud.trotter.log.strength.data.ProgramSlot
import cloud.trotter.log.strength.data.TrackerRepository
import cloud.trotter.log.strength.data.db.entity.CardioSessionEntity
import cloud.trotter.log.strength.data.db.entity.PlanEntity
import cloud.trotter.log.strength.data.db.entity.Slot
import cloud.trotter.log.strength.domain.records.CardioBests
import cloud.trotter.log.strength.domain.model.Program
import cloud.trotter.log.strength.domain.model.CardioSetResult
import cloud.trotter.log.strength.domain.model.CardioBlock
import cloud.trotter.log.strength.domain.progression.CardioEffort
import cloud.trotter.log.strength.ui.day.CardioNextTime
import cloud.trotter.log.strength.ui.day.DayScreenBuilder
import java.time.Instant
import java.time.ZoneId
import kotlinx.parcelize.Parcelize
import cloud.trotter.log.strength.data.serialization.ConsoleReadoutJson
import cloud.trotter.log.strength.domain.model.ConsoleReadout

@Parcelize
data class ReceiptProgress(val sessionId: Long?, val cardioSessionId: Long?, val planId: Long?, val dayId: String,
                           val slots: List<ReceiptSlotRef>) : Parcelable

@Parcelize
data class ReceiptSlotRef(val groupIndex: Int, val rowIndex: Int, val programExerciseId: Long, val slot: String) : Parcelable

data class ReceiptLiftProgress(val ref: ReceiptSlotRef, val name: String, val line: ReceiptLiftLine,
                               val whyLine: ReceiptLiftLine?, val followers: List<ReceiptFollower> = emptyList())

data class ReceiptFollower(val dayId: String, val weightLb: Double, val delta: Double?)

data class ReceiptReplan(val phase: RunPhase?, val offered: Boolean)

/** The last comparable session's reading for one receipt cardio row (#531). Not saved; rebuilt from history. */
data class CardioLastTime(val previousSeconds: Int?, val previousMetres: Int?, val improved: Boolean)

data class ReceiptProgressState(
    val lifts: List<ReceiptLiftProgress> = emptyList(),
    val undoVisible: Boolean = false,
    val rough: Boolean = false,
    val roughEnabled: Boolean = false,
    val lightWeekNext: Boolean = false,
    val lightRemaining: Int = 0,
    val lightEnded: Boolean = false,
    val roughStartedLight: Boolean = false,
    val cardioSessionId: Long? = null,
    val cardioEffort: CardioEffort? = null,
    val cardioNext: CardioNextTime? = null,
    val cardioStored: CardioBlock? = null,
    val cardioCapped: Boolean = false,
    val cardioSets: List<List<CardioSetResult>> = emptyList(),
    val run: RunResult? = null,
    val runLadder: Boolean = false,
    val replan: ReceiptReplan? = null,
    val cardioLastTimes: List<CardioLastTime?> = emptyList(),
    val console: ConsoleReadout? = null,
    val cardioResults: List<CardioSetResult> = emptyList(),
) {
    val whyVisible: Boolean get() = lifts.isNotEmpty() || lightRemaining > 0 || lightEnded || cardioNext is CardioNextTime.Offer ||
        run?.let { it.credit || it.hold != null || it.change != CardioChange.Repeat || it.introLeft != null ||
            (it.dose != null && it.dose != SprintDose.NORMAL) } == true
}

sealed interface ReceiptMutation {
    data object UndoneLadderKept : ReceiptMutation
    data object ReplanRunOpen : ReceiptMutation
    data object ReplanGone : ReceiptMutation
    data object UndoneReplanKept : ReceiptMutation
    data object ReplanFailed : ReceiptMutation
    data object Undone : ReceiptMutation
    data class DayOpen(val dayId: String) : ReceiptMutation
    data object Failed : ReceiptMutation
    data class RoughDayOpen(val dayId: String) : ReceiptMutation
    data object RoughDayFailed : ReceiptMutation
    data object EffortFailed : ReceiptMutation
}

internal object ReceiptProgressBuilder {
    suspend fun build(identity: ReceiptProgress, receipt: WorkoutReceipt?, tracks: DayTracks, slots: List<ProgramSlot>,
                      plan: PlanEntity?, history: HistoryRepository, repo: TrackerRepository,
                      cardio: List<CardioSessionEntity>, sets: Map<Long, List<CardioSetResult>>, program: Program): ReceiptProgressState {
        if (receipt == null) return ReceiptProgressState()
        val date = Instant.ofEpochMilli(receipt.completedAt).atZone(ZoneId.systemDefault()).toLocalDate()
        val entry = identity.cardioSessionId?.let { id -> cardio.firstOrNull { it.id == id } }
            ?: cardio.filter { plan != null && it.planId == plan.id && it.dayId == identity.dayId &&
                Instant.ofEpochMilli(it.completedAt).atZone(ZoneId.systemDefault()).toLocalDate() == date }
                .maxWithOrNull(compareBy({ it.completedAt }, { it.id }))
        val results = entry?.id?.let { history.cardioSetsFor(it) }.orEmpty()
        val cardioSets = ReceiptBuilder.cardioGroups(results).map { it.sets }
        val console = entry?.consoleJson?.let(ConsoleReadoutJson::decode)
        val activity = entry?.resolvedActivity()
        val cardioLastTimes = if (entry != null && activity != null) {
            val previous = cardio.filter { session ->
                session.resolvedActivity() == activity && (session.completedAt < entry.completedAt ||
                    session.completedAt == entry.completedAt && session.id < entry.id)
            }.sortedWith(compareBy({ it.completedAt }, { it.id }))
            val latest = CardioBests.latest(activity, previous.map { sets[it.id].orEmpty() })
            ReceiptBuilder.cardioLastTimes(activity, results, latest)
        } else emptyList<CardioLastTime?>()
        if (plan == null) return ReceiptProgressState(cardioSets = cardioSets, cardioLastTimes = cardioLastTimes, console = console, cardioResults = results)
        val undo = repo.finishUndoState(identity.sessionId, identity.cardioSessionId)
        val sessions = history.slotSessionsById(plan.id, identity.dayId)
        val followed = identity.sessionId?.let { repo.followedWrites(it) }.orEmpty()
        val lifts = identity.slots.mapNotNull { ref ->
            val slot = slots.firstOrNull { it.programExerciseId == ref.programExerciseId } ?: return@mapNotNull null
            val row = receipt.groups.getOrNull(ref.groupIndex)?.rows?.getOrNull(ref.rowIndex) ?: return@mapNotNull null
            if (row.shape == ReceiptRow.Shape.SKIPPED) return@mapNotNull null
            val rule = (if (ref.slot == Slot.SS) slot.exercise.superset?.rule else slot.exercise.rule) ?: return@mapNotNull null
            val rows = tracks.tracks.firstOrNull { it.programExerciseId == ref.programExerciseId && it.slot == ref.slot }?.sets.orEmpty()
            val session = sessions[ref.programExerciseId to ref.slot] ?: return@mapNotNull null
            val line = ReceiptLines.strength(rows, session, slot.exercise.keepToPlan,
                rule, receipt.unit, NextTimeGate.strength(plan, rule.nextTime))
                ?: return@mapNotNull null
            ReceiptLiftProgress(ref, row.name, line, ReceiptLines.whyLine(rows, session, rule, receipt.unit),
                followers = if (ref.slot == Slot.MAIN) followed[ref.programExerciseId].orEmpty().map {
                    ReceiptFollower(it.dayId, it.toLb, it.fromLb?.let { from ->
                        DayScreenBuilder.offerDelta(it.toLb, from, receipt.unit)
                    }?.takeIf { delta -> delta != 0.0 })
                } else emptyList())
        }
        val day = program.days.firstOrNull { it.id == identity.dayId }
        val run = entry?.runResult()
        val next = if (identity.cardioSessionId != null && day != null) {
            // Receipts retain applied changes and unchanged values when Ask offers are hidden.
            DayScreenBuilder.cardioNextTime(day, plan.copy(offerCardioIncreases = true), cardio, sets,
                readOnly = true)?.takeIf {
                run != null || it !is CardioNextTime.Offer || it.applied || NextTimeGate.cardio(plan)
            }
        } else null
        val capped = if (run != null) (run.change as? CardioChange.Increase)?.capped == true
        else if (entry != null && day != null && day.cardioRule == null && identity.cardioSessionId != null) {
            (CardioJudge.judge(day, entry, cardio, sets, plan.planSettings.runCap)?.outcome?.change
                as? CardioChange.Increase)?.capped == true
        } else false
        val counter = undo.roughLight ?: undo.strengthPlan ?: undo.cardioPlan
        val lightNext = counter != null && counter.beforeRemaining == 0 && counter.afterRemaining > 0 &&
            plan.lightCycleRemaining == counter.afterRemaining && plan.cyclesCompleted == counter.afterCycles
        return ReceiptProgressState(lifts, undo.restorable && !undo.rough, undo.rough, undo.hasStrengthRecord,
            lightNext, plan.lightCycleRemaining, counter?.beforeRemaining?.let { it > 0 && counter.afterRemaining == 0 } == true,
            undo.roughLight != null, entry?.id, CardioEffort.entries.firstOrNull { it.name == entry?.effort },
            next, day?.cardioToRun.takeIf { identity.cardioSessionId != null && (day?.cardioRule == null || run != null) }, capped,
            cardioSets, run, day?.cardioRule?.ladderLevel != null || run?.from != null,
            counter?.replan?.let { ReceiptReplan(SetupRecipeJson.phase(it.recipeAfter), offered = false) }
                ?: counter?.replanOffer?.let { ReceiptReplan(it.phase?.let(RunPhase::valueOf), offered = true) },
            cardioLastTimes = cardioLastTimes, console = console, cardioResults = results)
    }
}
