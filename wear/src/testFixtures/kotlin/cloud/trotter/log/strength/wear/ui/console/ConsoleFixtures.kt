package cloud.trotter.log.strength.wear.ui.console

import cloud.trotter.log.strength.domain.sync.*
import cloud.trotter.log.strength.domain.progression.CardioEffort

internal fun consoleSnapshot(activity: String = "TREADMILL_RUN", intervals: Boolean = false): WatchSnapshot {
    val sets = if (intervals) listOf(WatchCardioSetSpec("WARMUP", "TIME", 300)) +
        List(10) { listOf(WatchCardioSetSpec("WORK", "TIME", 60), WatchCardioSetSpec("RECOVERY", "TIME", 30)) }.flatten() +
        WatchCardioSetSpec("COOLDOWN", "TIME", 300)
    else listOf(WatchCardioSetSpec("WORK", "TIME", 1500))
    return WatchSnapshot(revision = 1, suggestedDayId = "A", day = WatchDay("A", "Machines", 0, emptyList()),
        unit = "lb", planId = 1, cardioBlock = WatchCardioBlock(activity, sets),
        consoleHints = WatchConsoleHints(if (activity == "ROWER") "m" else "mi",
            history = listOf(WatchPast(8.0, 1500, if (activity == "STAIR_CLIMBER") 1200 else 4000)), lastLevel = 8.0, finishesDay = true))
}
internal fun consoleDraft(activity: String = "TREADMILL_RUN", intervals: Boolean = false) =
    requireNotNull(ConsoleDraft.create(consoleSnapshot(activity, intervals)))
internal fun savableConsoleDraft() = consoleDraft().copy(effort = CardioEffort.GOOD)
internal fun consoleDelta() = savableConsoleDraft().delta(1_800_000_000_000L)
