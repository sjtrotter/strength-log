package cloud.trotter.log.strength.domain

import cloud.trotter.log.strength.domain.library.ExerciseEntry
import cloud.trotter.log.strength.domain.library.GoalSource
import cloud.trotter.log.strength.domain.library.TrackingType
import cloud.trotter.log.strength.domain.library.tracking
import cloud.trotter.log.strength.domain.model.Equipment
import cloud.trotter.log.strength.domain.model.MovementPattern.CORE_ANTI_EXT
import kotlin.test.Test
import kotlin.test.assertEquals

class TrackingTypeTest {

    private fun entry(goal: GoalSource, perHand: Boolean = false) =
        ExerciseEntry("fix", "Fixture", CORE_ANTI_EXT, listOf(Equipment.BODYWEIGHT), perHand, goal, 1)

    @Test
    fun `tracking derivation is exhaustive over every GoalSource variant`() {
        assertEquals(TrackingType.WEIGHTED, entry(GoalSource.Weighted).tracking)
        assertEquals(TrackingType.REPS, entry(GoalSource.Reps(6)).tracking)
        assertEquals(TrackingType.TIMED, entry(GoalSource.Time(45)).tracking)
        assertEquals(TrackingType.TIMED, entry(GoalSource.Time(45, 25.0)).tracking)
    }

}
