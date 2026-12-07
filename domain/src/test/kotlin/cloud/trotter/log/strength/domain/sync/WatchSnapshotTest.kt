package cloud.trotter.log.strength.domain.sync

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class WatchSnapshotTest {

    private val sample = WatchSnapshot(
        revision = 7L,
        suggestedDayId = "A",
        day = WatchDay(
            dayId = "A",
            title = "Day A — Squat Focus",
            accentIndex = 0,
            exercises = listOf(
                WatchExercise(
                    programExerciseId = 1L,
                    slot = "main",
                    name = "Barbell Back Squat",
                    goal = 235.0,
                    perHand = false,
                    supersetPartnerName = null,
                    sets = listOf(
                        WatchSet(130.0, 5, "RAMP", done = true),
                        WatchSet(235.0, 5, "TOP", done = false),
                    ),
                    ssSets = emptyList(),
                ),
                WatchExercise(
                    programExerciseId = 2L,
                    slot = "main",
                    name = "Incline DB Press",
                    goal = 75.0,
                    perHand = true,
                    supersetPartnerName = "Rope Pushdown",
                    sets = listOf(WatchSet(75.0, 8, "WORK", done = false)),
                    ssSets = listOf(WatchSet(50.0, 12, "WORK", done = false)),
                ),
            ),
        ),
        unit = "lb",
    )

    @Test
    fun `authored timed and cycle snapshots round-trip their original fields`() {
        val authored = sample.copy(day = sample.day.copy(exercises = listOf(
            sample.day.exercises.first().copy(
                goal = 0.0, goalLabel = "2:00 · aim 40", tracking = "reps",
                targetDetail = "Each side · Red band", repWindowSeconds = 120, repAim = 40, prescribed = true,
            ),
        )))
        val timed = WatchSnapshot(
            revision = 9L, suggestedDayId = "A", unit = "lb",
            day = WatchDay("A", "Core", 0, listOf(
                WatchExercise(
                    programExerciseId = 3L, slot = "main", name = "Weighted Plank", goal = 25.0,
                    perHand = false, supersetPartnerName = null,
                    sets = listOf(WatchSet(25.0, 0, "WORK", done = false, seconds = 45)),
                    ssSets = emptyList(), goalLabel = "45s +25", tracking = "timed",
                ),
            )),
        )
        val withCycle = sample.copy(cycle = listOf(
            WatchCycleDay("A", "Day A — Squat Focus", listOf(WatchCycleExercise("Squat", 6))),
            WatchCycleDay("B", "Day B — Hinge", listOf(WatchCycleExercise("Deadlift", 4))),
        ))
        val cases = listOf<Pair<WatchSnapshot, (WatchSnapshot) -> Unit>>(
            authored to { decoded ->
                val exercise = decoded.day.exercises.single()
                assertEquals(120, exercise.repWindowSeconds)
                assertEquals(40, exercise.repAim)
            },
            timed to { decoded ->
                val exercise = decoded.day.exercises.single()
                assertEquals("timed", exercise.tracking)
                assertEquals(45, exercise.sets.single().seconds)
                assertEquals("45s +25", exercise.goalLabel)
            },
            withCycle to { decoded ->
                assertEquals(listOf("A", "B"), decoded.cycle.map { it.dayId })
                assertEquals(6, decoded.cycle.first().exercises.single().setCount)
            },
        )
        for ((source, assertFields) in cases) {
            val decoded = SyncCodec.decodeSnapshot(SyncCodec.encodeSnapshot(source))
            assertEquals(source, decoded)
            assertEquals(1, decoded.schemaVersion)
            assertFields(decoded)
        }
    }

    @Test
    fun `released snapshots decode with all additive defaults`() {
        val payloads = listOf(
            """{"schemaVersion":1,"revision":2,"suggestedDayId":"A","unit":"lb","day":{"dayId":"A","title":"A","accentIndex":0,"exercises":[]}}""",
            """
                {"schemaVersion":1,"revision":2,"suggestedDayId":"A","unit":"lb",
                 "day":{"dayId":"A","title":"A","accentIndex":0,"exercises":[
                   {"programExerciseId":1,"slot":"main","name":"Squat","goal":235.0,"perHand":false,
                    "supersetPartnerName":null,
                    "sets":[{"weightLb":235.0,"reps":5,"kind":"TOP","done":false,"seconds":0}],"ssSets":[]}
                 ]}}
            """.trimIndent(),
            """
                {"schemaVersion":1,"revision":2,"suggestedDayId":"A","unit":"lb",
                 "day":{"dayId":"A","title":"A","accentIndex":0,"exercises":[
                   {"programExerciseId":1,"slot":"main","name":"Squat","goal":235.0,"perHand":false,
                    "supersetPartnerName":null,
                    "sets":[{"weightLb":235.0,"reps":5,"kind":"TOP","done":false}],"ssSets":[]}
                 ]}}
            """.trimIndent(),
        )
        for (wire in payloads) {
            val decoded = SyncCodec.decodeSnapshot(wire.encodeToByteArray())
            assertEquals(1, decoded.schemaVersion)
            assertNull(decoded.processedEditStamps)
            assertNull(decoded.runId)
            assertEquals(0L, decoded.epoch)
            assertEquals(emptyList(), decoded.cycle)
            assertEquals("", decoded.day.emphasisLine)
            for (exercise in decoded.day.exercises) {
                assertEquals("weighted", exercise.tracking)
                assertEquals("weighted", exercise.ssTracking)
                assertEquals("", exercise.goalLabel)
                assertEquals("", exercise.targetDetail)
                assertEquals(0, exercise.repWindowSeconds)
                assertNull(exercise.repAim)
                assertFalse(exercise.prescribed)
                for (set in exercise.sets) {
                    assertEquals(0, set.seconds)
                    assertEquals(0, set.restAfterSeconds)
                }
            }
        }
    }

    @Test
    fun `a null processed edit list preserves the exact previous snapshot encoding`() {
        val snapshot = WatchSnapshot(
            revision = 2, suggestedDayId = "A", day = WatchDay("A", "A", 0, emptyList()),
            unit = "lb", planId = 7, runId = "r-a", processedEditStamps = null,
        )
        val oldWire = """{"revision":2,"suggestedDayId":"A","day":{"dayId":"A","title":"A","accentIndex":0,"exercises":[]},"unit":"lb","planId":7,"runId":"r-a"}"""
        assertEquals(oldWire, SyncCodec.encodeSnapshot(snapshot).decodeToString())
    }

    @Test
    fun `processed edit stamps round-trip in processing order without a schema bump`() {
        val snapshot = sample.copy(processedEditStamps = listOf(101L, 100L))
        val decoded = SyncCodec.decodeSnapshot(SyncCodec.encodeSnapshot(snapshot))
        assertEquals(snapshot, decoded)
        assertEquals(1, decoded.schemaVersion)
        val empty = sample.copy(processedEditStamps = emptyList())
        assertEquals(empty, SyncCodec.decodeSnapshot(SyncCodec.encodeSnapshot(empty)))
    }

    @Test
    fun `cardio acknowledgement list settles only processed stamps despite a higher max`() {
        val snapshot = sample.copy(cardioAckStamp = 101L, cardioAckedStamps = listOf(101L))
        assertFalse(snapshot.acknowledgesCardio(100L))
        assertTrue(snapshot.acknowledgesCardio(101L))
        assertFalse(snapshot.acknowledgesCardio(102L))
        assertTrue(snapshot.copy(cardioAckedStamps = listOf(100L, 101L)).acknowledgesCardio(100L))
    }

    @Test
    fun `empty cardio acknowledgement list preserves the legacy max rule`() {
        val snapshot = sample.copy(cardioAckStamp = 101L)
        assertTrue(snapshot.acknowledgesCardio(100L))
        assertTrue(snapshot.acknowledgesCardio(101L))
        assertFalse(snapshot.acknowledgesCardio(102L))
    }

    @Test
    fun `old JSON without cardio acknowledgement list decodes empty and uses max`() {
        val oldWire = """
            {"schemaVersion":1,"revision":2,"suggestedDayId":"A","unit":"lb","cardioAckStamp":101,
             "day":{"dayId":"A","title":"A","accentIndex":0,"exercises":[]}}
        """.trimIndent()
        val decoded = SyncCodec.decodeSnapshot(oldWire.encodeToByteArray())
        assertEquals(emptyList(), decoded.cardioAckedStamps)
        assertTrue(decoded.acknowledgesCardio(100L))
        assertEquals(1, decoded.schemaVersion)
    }

    @Test
    fun `cardio acknowledgement stamps round-trip in processing order`() {
        val snapshot = sample.copy(cardioAckStamp = 101L, cardioAckedStamps = listOf(101L, 100L))
        assertEquals(snapshot, SyncCodec.decodeSnapshot(SyncCodec.encodeSnapshot(snapshot)))
    }

}
