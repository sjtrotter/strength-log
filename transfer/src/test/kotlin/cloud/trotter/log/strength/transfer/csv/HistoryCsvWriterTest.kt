package cloud.trotter.log.strength.transfer.csv

import cloud.trotter.log.strength.data.db.entity.SessionSetEntity
import cloud.trotter.log.strength.data.db.entity.CardioSessionEntity
import cloud.trotter.log.strength.data.db.entity.Slot
import cloud.trotter.log.strength.data.db.entity.WorkoutSessionEntity
import cloud.trotter.log.strength.data.mapping.withSides
import cloud.trotter.log.strength.domain.model.SideResult
import cloud.trotter.log.strength.domain.model.Sides
import cloud.trotter.log.strength.domain.model.SetKind
import cloud.trotter.log.strength.domain.units.WeightUnit
import java.time.ZoneId
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class HistoryCsvWriterTest {

    private val zone = ZoneId.of("UTC")

    private fun set(sessionId: Long, id: Long, exerciseName: String, setIndex: Int, weightLb: Double, reps: Int) =
        SessionSetEntity(
            id = id,
            sessionId = sessionId,
            exerciseId = "bb_back_squat",
            exerciseName = exerciseName,
            slot = Slot.MAIN,
            setIndex = setIndex,
            kind = SetKind.TOP.name,
            weightLb = weightLb,
            reps = reps,
            done = true,
        )

    @Test
    fun `only performed sets export with their original Set Order`() {
        val session = WorkoutSessionEntity(1, "A", "Day A", null, 1_720_000_000_000L, 235.0)
        val sets = listOf(
            set(1, 3, "Barbell Back Squat", 2, 235.0, 3),
            set(1, 2, "Barbell Back Squat", 1, 230.0, 4).copy(done = false),
            set(1, 1, "Barbell Back Squat", 0, 225.0, 5),
        )

        val rows = Csv.parse(HistoryCsvWriter.export(listOf(session), sets, WeightUnit.LB, zone)).drop(1)

        assertEquals(2, rows.size)
        assertEquals(listOf("1", "3"), rows.map { it[HISTORY_CSV_HEADER.indexOf("Set Order")] })
        assertEquals(listOf("225", "235"), rows.map { it[HISTORY_CSV_HEADER.indexOf("Weight")] })
    }

    @Test
    fun `a session with no performed sets writes no rows`() {
        val session = WorkoutSessionEntity(1, "A", "Day A", null, 1_720_000_000_000L, 235.0)
        val sets = listOf(set(1, 1, "Barbell Back Squat", 0, 225.0, 5).copy(done = false))

        val rows = Csv.parse(HistoryCsvWriter.export(listOf(session), sets, WeightUnit.LB, zone))

        assertEquals(listOf(HISTORY_CSV_HEADER), rows)
    }

    @Test
    fun `header matches Strong's column layout`() {
        val csv = HistoryCsvWriter.export(emptyList(), emptyList(), WeightUnit.LB, zone)
        val header = Csv.parse(csv).first()
        assertEquals(HISTORY_CSV_HEADER, header)
        assertEquals("Plan", header[15])
        // #644: six side columns follow RIR.
        assertEquals(listOf("Activity", "Role", "Target", "Aim", "Hard", "Status", "Distance Source",
            "Steps Completed", "Cardio Mode", "RIR", "Left Weight", "Left Reps", "Left Seconds",
            "Right Weight", "Right Reps", "Right Seconds", "Distance At Goal", "Time At Goal", "Reading Source", "Console"), header.drop(16))
    }

    @Test
    fun `the first twenty five columns keep their order`() {
        assertEquals(
            listOf(
                "Date", "Workout Name", "Duration", "Exercise Name", "Set Order", "Set Type",
                "Weight", "Weight Unit", "Reps", "Distance", "Distance Unit", "Seconds",
                "Notes", "Workout Notes", "RPE", "Plan", "Activity", "Role", "Target", "Aim",
                "Hard", "Status", "Distance Source", "Steps Completed", "Cardio Mode",
            ),
            HISTORY_CSV_HEADER.take(25),
        )
        assertEquals("RIR", HISTORY_CSV_HEADER[25]) // #644: RIR keeps its position before the side columns.
    }

    @Test
    fun `strength rows keep the copied plan name in column sixteen`() {
        val session = WorkoutSessionEntity(1, "A", "Day A", null, 1_720_000_000_000L, 235.0, planId = 2, planName = "Test prep")
        val sets = listOf(set(1, 1, "Barbell Back Squat", 0, 225.0, 5))
        val row = Csv.parse(HistoryCsvWriter.export(listOf(session), sets, WeightUnit.LB, zone))[1]

        assertEquals(HISTORY_CSV_HEADER.size, row.size)
        assertEquals("Test prep", row[HISTORY_CSV_HEADER.indexOf("Plan")])
    }

    @Test
    fun `strength plan names are formula-neutralized`() {
        val session = WorkoutSessionEntity(1, "A", "Day A", null, 1_720_000_000_000L, 235.0, planName = "=SUM(A1)")
        val sets = listOf(set(1, 1, "Barbell Back Squat", 0, 225.0, 5))
        val row = Csv.parse(HistoryCsvWriter.export(listOf(session), sets, WeightUnit.LB, zone))[1]

        assertEquals("'=SUM(A1)", row[HISTORY_CSV_HEADER.indexOf("Plan")])
    }

    @Test
    fun `cardio rows append and neutralize their copied plan name`() {
        val session = CardioSessionEntity(
            id = 1, dayId = "A", mode = "TREADMILL", hard = false, label = "Easy",
            startedAt = 1_000, completedAt = 61_000, seconds = 60, stepsCompleted = 1,
            planId = 2, planName = "Test prep",
        )
        for ((name, expected) in listOf("Test prep" to "Test prep", "=SUM(A1)" to "'=SUM(A1)", null to "")) {
            val row = Csv.parse(HistoryCsvWriter.export(
                emptyList(), emptyList(), WeightUnit.LB, zone, listOf(session.copy(planName = name)),
            ))[1]

            assertEquals(HISTORY_CSV_HEADER.size, row.size)
            assertEquals(expected, row[HISTORY_CSV_HEADER.indexOf("Plan")])
        }
    }

    @Test
    fun `one row per set with Strong's column values`() {
        val session = WorkoutSessionEntity(1, "A", "Day A", null, 1_720_000_000_000L, 235.0)
        val sets = listOf(set(1, 1, "Barbell Back Squat", 0, 225.0, 5))

        val csv = HistoryCsvWriter.export(listOf(session), sets, WeightUnit.LB, zone)
        val rows = Csv.parse(csv)

        assertEquals(2, rows.size) // header + one set
        val row = rows[1]
        assertEquals("Day A", row[1])
        assertEquals("", row[2]) // Duration
        assertEquals("Barbell Back Squat", row[3])
        assertEquals("1", row[4]) // Set Order is 1-based
        assertEquals("", row[HISTORY_CSV_HEADER.indexOf("Set Type")])
        assertEquals("225", row[HISTORY_CSV_HEADER.indexOf("Weight")])
        assertEquals("lb", row[HISTORY_CSV_HEADER.indexOf("Weight Unit")])
        assertEquals("5", row[HISTORY_CSV_HEADER.indexOf("Reps")])
        assertEquals("", row[HISTORY_CSV_HEADER.indexOf("Distance")])
        assertEquals("", row[HISTORY_CSV_HEADER.indexOf("Notes")])
        assertEquals("", row[HISTORY_CSV_HEADER.indexOf("RPE")])
    }

    @Test
    fun `weight is converted to the display unit and unit column reflects it`() {
        val session = WorkoutSessionEntity(1, "A", "Day A", null, 1_720_000_000_000L, 235.0)
        val sets = listOf(set(1, 1, "Barbell Back Squat", 0, 220.462262, 5)) // ~100 kg

        val csv = HistoryCsvWriter.export(listOf(session), sets, WeightUnit.KG, zone)
        val row = Csv.parse(csv)[1]

        assertEquals("kg", row[HISTORY_CSV_HEADER.indexOf("Weight Unit")])
        assertEquals(100.0, row[HISTORY_CSV_HEADER.indexOf("Weight")].toDouble(), 0.001)
    }

    @Test
    fun `Duration is H-MM-SS of the session's real start when one was recorded`() {
        val startedAt = 1_720_000_000_000L
        val completedAt = startedAt + 3_665_000L // 1h 1m 5s
        val session = WorkoutSessionEntity(1, "A", "Day A", startedAt, completedAt, 235.0)
        val sets = listOf(set(1, 1, "Barbell Back Squat", 0, 225.0, 5))

        val row = Csv.parse(HistoryCsvWriter.export(listOf(session), sets, WeightUnit.LB, zone))[1]

        assertEquals("1:01:05", row[2])
    }

    @Test
    fun `Duration is empty when the session carries no recorded start`() {
        val session = WorkoutSessionEntity(1, "A", "Day A", null, 1_720_000_000_000L, 235.0)
        val sets = listOf(set(1, 1, "Barbell Back Squat", 0, 225.0, 5))

        val row = Csv.parse(HistoryCsvWriter.export(listOf(session), sets, WeightUnit.LB, zone))[1]

        assertEquals("", row[2])
    }

    @Test
    fun `Duration is empty when the span exceeds a sane session (stale stamp)`() {
        val startedAt = 1_720_000_000_000L
        val completedAt = startedAt + 7L * 60 * 60_000L // 7 hours — past the 6h ceiling
        val session = WorkoutSessionEntity(1, "A", "Day A", startedAt, completedAt, 235.0)
        val sets = listOf(set(1, 1, "Barbell Back Squat", 0, 225.0, 5))

        val row = Csv.parse(HistoryCsvWriter.export(listOf(session), sets, WeightUnit.LB, zone))[1]

        assertEquals("", row[2])
    }

    @Test
    fun `sessions are ordered by completedAt then id, sets by id within a session`() {
        val earlier = WorkoutSessionEntity(2, "A", "Second Inserted But Earlier", null, 1_000L, 235.0)
        val later = WorkoutSessionEntity(1, "A", "First Inserted But Later", null, 2_000L, 235.0)
        val sets = listOf(
            set(1, 20, "Second", 0, 100.0, 5),
            set(1, 10, "First", 0, 100.0, 5),
            set(2, 1, "Only", 0, 100.0, 5),
        )

        val csv = HistoryCsvWriter.export(listOf(later, earlier), sets, WeightUnit.LB, zone)
        val rows = Csv.parse(csv).drop(1)

        assertEquals(listOf("Second Inserted But Earlier", "First Inserted But Later", "First Inserted But Later"), rows.map { it[1] })
        assertEquals(listOf("Only", "First", "Second"), rows.map { it[3] })
    }

    @Test
    fun `strength and cardio rows are globally interleaved by completion time`() {
        val strength = WorkoutSessionEntity(2, "A", "Strength", null, 2_000L, 235.0)
        val cardio = CardioSessionEntity(
            id = 1, dayId = "A", mode = "TREADMILL", hard = false, label = "Earlier cardio",
            startedAt = -59_000, completedAt = 1_000, seconds = 60, stepsCompleted = 1,
        )
        val rows = Csv.parse(HistoryCsvWriter.export(
            listOf(strength), listOf(set(2, 1, "Squat", 0, 100.0, 5)), WeightUnit.LB, zone, listOf(cardio),
        )).drop(1)

        assertEquals(listOf("Earlier cardio", "Squat"), rows.map { it[HISTORY_CSV_HEADER.indexOf("Exercise Name")] })
    }

    @Test
    fun `exporting the same state twice is byte-identical`() {
        val session = WorkoutSessionEntity(1, "A", "Day, \"A\"", null, 1_720_000_000_000L, 235.0)
        val sets = listOf(set(1, 1, "Barbell Back Squat", 0, 225.0, 5))
        val first = HistoryCsvWriter.export(listOf(session), sets, WeightUnit.LB, zone)
        val second = HistoryCsvWriter.export(listOf(session), sets, WeightUnit.LB, zone)
        assertEquals(first, second)
        assertTrue(first.contains("\"Day, \"\"A\"\"\""), "workout name with comma/quote must be quoted")
    }

    @Test
    fun `free-text names are formula-neutralized before CSV quoting`() {
        val dangerous = listOf("=SUM(A1:A2)", "+cmd", "-2+3", "@name", "  \t=SUM(A1:A2)", "\u0001@name", "＝式", "＋式", "－式", "＠式")

        dangerous.forEachIndexed { index, name ->
            val session = WorkoutSessionEntity(index + 1L, "A", name, null, 1_720_000_000_000L + index, 235.0)
            val sets = listOf(set(index + 1L, index + 1L, name, 0, 225.0, 5))
            val row = Csv.parse(HistoryCsvWriter.export(listOf(session), sets, WeightUnit.LB, zone))[1]

            assertEquals("'$name", row[1])
            assertEquals("'$name", row[3])
            assertEquals("225", row[HISTORY_CSV_HEADER.indexOf("Weight")])
            assertEquals("5", row[HISTORY_CSV_HEADER.indexOf("Reps")])
        }
    }

    @Test
    fun `neutralization composes with quotes commas and newlines`() {
        val name = "\t=SUM(\"A,1\")\r\nnext"
        val session = WorkoutSessionEntity(1, "A", name, null, 1_720_000_000_000L, 235.0)
        val sets = listOf(set(1, 1, name, 0, 225.0, 5))

        val row = Csv.parse(HistoryCsvWriter.export(listOf(session), sets, WeightUnit.LB, zone))[1]

        assertEquals("'$name", row[1])
        assertEquals("'$name", row[3])
    }

    @Test
    fun `clean Strong-compatible names are unchanged`() {
        val session = WorkoutSessionEntity(1, "A", "Day A", null, 1_720_000_000_000L, 235.0)
        val sets = listOf(set(1, 1, "Barbell Back Squat", 0, 225.0, 5))
        val row = Csv.parse(HistoryCsvWriter.export(listOf(session), sets, WeightUnit.LB, zone))[1]

        assertEquals("Day A", row[1])
        assertEquals("Barbell Back Squat", row[3])
    }

    @Test fun `each side columns follow RIR`() {
        val names = listOf("Left Weight", "Left Reps", "Left Seconds", "Right Weight", "Right Reps", "Right Seconds")
        assertEquals(names, HISTORY_CSV_HEADER.subList(26, 32))
        assertEquals(listOf("Distance At Goal", "Time At Goal", "Reading Source", "Console"), HISTORY_CSV_HEADER.drop(32))
        val session = WorkoutSessionEntity(1, "A", "Day A", null, 1_720_000_000_000L, 180.0)
        val hold = set(1, 1, "Side Plank", 0, 0.0, 0).copy(seconds = 40)
            .withSides(Sides(SideResult(0.0, 0, 40), SideResult(0.0, 0, 52)))
        val weighted = set(1, 2, "Row", 1, 25.0, 8)
            .withSides(Sides(SideResult(25.0, 10, 0), SideResult(25.0, 8, 0)))
        val plain = set(1, 3, "Row", 2, 25.0, 8)
        val cardio = CardioSessionEntity(1, "A", "TREADMILL", false, "Easy", 1000, 61000, 60, 1)
        val rows = Csv.parse(HistoryCsvWriter.export(listOf(session), listOf(hold, weighted, plain), WeightUnit.LB, zone,
            cardioSessions = listOf(cardio)))
        rows.forEach { assertEquals(HISTORY_CSV_HEADER.size, it.size) }
        rows.drop(1).forEach { assertEquals(List(4) { "" }, it.drop(32)) }
        val strength = rows.drop(1).filter { it[5] != "cardio" }
        assertEquals(listOf("", "", "40", "", "", "52"), strength[0].subList(26, 32))
        assertEquals(listOf("25", "10", "", "25", "8", ""), strength[1].subList(26, 32))
        assertEquals(List(6) { "" }, strength[2].subList(26, 32))
        assertEquals(List(6) { "" }, rows.single { it[5] == "cardio" }.subList(26, 32))
    }
    @Test fun `a hold with a side at zero exports as a hold`() {
        val session = WorkoutSessionEntity(1, "A", "Day A", null, 1000, 180.0)
        val hold = set(1, 1, "Side Plank", 0, 0.0, 0)
            .withSides(Sides(SideResult(0.0, 0, 18), SideResult(0.0, 0, 0)))
        val row = Csv.parse(HistoryCsvWriter.export(listOf(session), listOf(hold), WeightUnit.LB, zone))[1]
        fun cell(name: String) = row[HISTORY_CSV_HEADER.indexOf(name)]
        assertEquals("0", cell("Seconds"))
        assertEquals("", cell("Reps"))
        assertEquals("", cell("Weight"))
        assertEquals("18", cell("Left Seconds"))
        assertEquals("0", cell("Right Seconds"))
        assertEquals("", cell("Left Reps"))
        assertEquals("", cell("Right Reps"))
    }

}
