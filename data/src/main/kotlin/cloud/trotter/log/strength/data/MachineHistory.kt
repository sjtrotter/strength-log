package cloud.trotter.log.strength.data

import cloud.trotter.log.strength.data.db.entity.CardioSessionEntity
import cloud.trotter.log.strength.data.serialization.ConsoleReadoutJson
import cloud.trotter.log.strength.domain.cardio.MachineEstimate
import cloud.trotter.log.strength.domain.model.*

/** Same-activity typed steady samples, newest last: all recent rows, otherwise the newest ten. */
fun machineHistory(
    activity: CardioActivity,
    sessions: List<CardioSessionEntity>,
    sets: Map<Long, List<CardioSetResult>>,
    nowMillis: Long,
): List<MachineEstimate.Past> =
        sessions.filter { it.activity == activity.name }
            .sortedWith(compareBy<CardioSessionEntity> { it.completedAt }.thenBy { it.id }).mapNotNull { session ->
                val row = sets[session.id].orEmpty().singleOrNull()?.takeIf {
                    it.spec.role == CardioRole.WORK && it.status == CardioSetStatus.FINISHED &&
                        it.spec.end is Measure.Time && (activity == CardioActivity.STAIR_CLIMBER ||
                        it.distanceSource == DistanceSource.MANUAL)
                } ?: return@mapNotNull null
                val console = session.consoleJson?.let(ConsoleReadoutJson::decode)
                val value = if (activity == CardioActivity.STAIR_CLIMBER) console?.takeUnless { it.stepsEstimated }?.steps
                    else row.metres
                value?.takeIf { it > 0 } ?: return@mapNotNull null
                session.completedAt to MachineEstimate.Past(console?.numbers?.get(MachineNumber.LEVEL), session.seconds, value)
            }.let { rows ->
                rows.filter { it.first >= nowMillis - 30L * 86_400_000L }.ifEmpty { rows.takeLast(10) }
            }.map { it.second }
