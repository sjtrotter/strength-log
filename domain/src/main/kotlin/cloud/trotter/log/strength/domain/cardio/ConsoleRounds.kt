package cloud.trotter.log.strength.domain.cardio

import cloud.trotter.log.strength.domain.model.*

data class MachineRounds(val first: Int, val count: Int, val work: Int, val recovery: Int)

/** Only a repeated timed WORK/RECOVERY pair has a clock schedule. */
fun machineRounds(block: CardioBlock): MachineRounds? {
    val sets = block.sets
    if (sets.size < 2 || sets.any { it.end !is Measure.Time }) return null
    val first = if (sets.first().role == CardioRole.WARMUP) 1 else 0
    val last = sets.size - if (sets.last().role == CardioRole.COOLDOWN) 1 else 0
    val body = sets.subList(first, last)
    if (body.size < 2 || body.size % 2 != 0) return null
    val pair = body.take(2)
    if (pair[0].role != CardioRole.WORK || pair[1].role != CardioRole.RECOVERY ||
        body.chunked(2).any { it != pair }) return null
    return MachineRounds(first, body.size / 2, (pair[0].end as Measure.Time).seconds, (pair[1].end as Measure.Time).seconds)
}

/** Aims need individual readings in the sheet, even when the card can show a rounds schedule. */
fun consoleRounds(block: CardioBlock): MachineRounds? = machineRounds(block)?.takeIf { block.sets.all { it.aim == null } }

