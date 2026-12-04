package cloud.trotter.log.strength.transfer.csv

import cloud.trotter.log.strength.data.SessionHistorySnapshot
import cloud.trotter.log.strength.data.catalog.ExerciseCatalog
import cloud.trotter.log.strength.data.db.entity.CardioSessionEntity
import cloud.trotter.log.strength.data.serialization.ConsoleReadoutJson
import cloud.trotter.log.strength.domain.model.ConsoleReadout
import cloud.trotter.log.strength.domain.model.CustomNumber
import cloud.trotter.log.strength.domain.model.ReadingSource
import cloud.trotter.log.strength.domain.units.WeightUnit
import cloud.trotter.log.strength.domain.cardio.CardioBlocks
import cloud.trotter.log.strength.domain.model.CardioActivity
import cloud.trotter.log.strength.domain.model.CardioRole
import cloud.trotter.log.strength.domain.model.CardioSetResult
import cloud.trotter.log.strength.domain.model.CardioSetSpec
import cloud.trotter.log.strength.domain.model.CardioSetStatus
import cloud.trotter.log.strength.domain.model.CardioSuggestion
import cloud.trotter.log.strength.domain.model.DistanceSource
import cloud.trotter.log.strength.domain.model.Measure
import cloud.trotter.log.strength.domain.model.PlanGoal
import cloud.trotter.log.strength.domain.records.GoalProgress
import java.time.ZoneOffset
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNull
import kotlin.test.assertTrue

class CardioCsvTest {
    @Test
    fun `cardio rows leave RIR blank`() {
        val sets = mixedSets()
        val withSets = setSession(sets)
        val summary = cardio("Easy Zone 2").copy(id = 2)
        val csv = HistoryCsvWriter.export(
            emptyList(), emptyList(), WeightUnit.LB, ZoneOffset.UTC, listOf(withSets, summary),
            mapOf(withSets.id to sets),
        )
        val rows = Csv.parse(csv).drop(1)

        assertEquals(4, rows.size)
        assertTrue(rows.all { cell(it, "RIR").isEmpty() })
        val withRir = rows.indices.fold(csv) { text, index -> changeCell(text, index + 1, "RIR", "x") }
        assertEquals(preview(csv), preview(withRir))
    }

    @Test
    fun `cardio round-trip routes before exercise matching`() {
        val source = cardio("Easy Zone 2")
        val csv = HistoryCsvWriter.export(
            emptyList(), emptyList(), WeightUnit.LB, ZoneOffset.UTC, listOf(source),
        )
        val row = Csv.parse(csv)[1]
        assertEquals(CARDIO_MARKER, row[HISTORY_CSV_HEADER.indexOf("Set Type")])
        assertEquals("", row[HISTORY_CSV_HEADER.indexOf("Workout Notes")])

        val preview = HistoryCsvReader.preview(csv, ExerciseCatalog(emptyList()), ZoneOffset.UTC)
        assertTrue(preview.sessions.isEmpty())
        assertTrue(preview.unmatchedNames.isEmpty())
        assertEquals("Easy Zone 2", preview.cardioSessions.single().label)
        assertEquals(90, preview.cardioSessions.single().seconds)
    }

    @Test
    fun `summary rows import twenty second and zero second sessions`() {
        listOf(20, 0).forEach { seconds ->
            val source = cardio("Short run").copy(seconds = seconds, completedAt = 1_000 + seconds * 1_000L)
            val csv = HistoryCsvWriter.export(emptyList(), emptyList(), WeightUnit.LB, ZoneOffset.UTC, listOf(source))
            assertEquals(seconds.toString(), cell(Csv.parse(csv)[1], "Seconds"))

            val imported = CsvHistoryImporter.commit(preview(csv), emptyMap()).cardioSessions.single()

            assertEquals(seconds, imported.session.seconds)
            assertEquals(source.completedAt - maxOf(seconds * 1_000L, 1L), imported.session.startedAt)
            assertTrue(imported.session.startedAt < imported.session.completedAt)
            assertTrue(imported.sets.isEmpty())
        }
    }

    @Test
    fun `summary rows still reject negative and over day seconds`() {
        val csv = HistoryCsvWriter.export(emptyList(), emptyList(), WeightUnit.LB, ZoneOffset.UTC, listOf(cardio("Run")))
        listOf("-1", "86401").forEach { seconds ->
            assertFailsWith<CsvImportError.MalformedRow> { preview(changeCell(csv, 1, "Seconds", seconds)) }
        }
    }

    @Test
    fun `legacy sixteen column rows still reject twenty second sessions`() {
        val csv = "Date,Workout Name,Duration,Exercise Name,Set Order,Set Type,Weight,Weight Unit,Reps," +
            "Distance,Distance Unit,Seconds,Notes,Workout Notes,RPE,Plan\r\n" +
            "2026-08-10 10:00:00,A,0:00:20,Legacy,,cardio,,,,,true,20,TREADMILL,,0,Old plan\r\n"
        assertFailsWith<CsvImportError.MalformedRow> { preview(csv) }
    }

    @Test
    fun `cardio-only csv needs no strength columns or weight unit resolution`() {
        val rows = Csv.parse(HistoryCsvWriter.export(
            emptyList(), emptyList(), WeightUnit.LB, ZoneOffset.UTC, listOf(cardio("Tempo")),
        ))
        val omitted = setOf("Weight", "Weight Unit", "Reps")
        val keep = rows.first().indices.filter { rows.first()[it] !in omitted }
        val csv = rows.joinToString("\r\n", postfix = "\r\n") { row -> Csv.writeRow(keep.map { row[it] }) }

        assertEquals("Tempo", HistoryCsvReader.preview(csv, ExerciseCatalog(emptyList()), ZoneOffset.UTC)
            .cardioSessions.single().label)
    }

    @Test
    fun `foreign set types and workout notes cardio text stay strength`() {
        val header = HISTORY_CSV_HEADER
        fun strengthCsv(setType: String, workoutNotes: String = "") = Csv.writeRow(header) + "\r\n" +
            Csv.writeRow(header.map { column -> when (column) {
                "Date" -> "2026-08-10 10:00:00"
                "Workout Name" -> "Day A"
                "Exercise Name" -> "Barbell Back Squat"
                "Set Type" -> setType
                "Weight" -> "225"
                "Weight Unit" -> "lb"
                "Reps" -> "5"
                "Workout Notes" -> workoutNotes
                else -> ""
            } }) + "\r\n"

        listOf("Warm Up", "Failure", "normal", "Cardio", " cardio ").forEach { foreignType ->
            val preview = HistoryCsvReader.preview(strengthCsv(foreignType), ExerciseCatalog(emptyList()), ZoneOffset.UTC)
            assertTrue(preview.cardioSessions.isEmpty(), foreignType)
            assertEquals(1, preview.sessions.size)
        }
        assertEquals(1, HistoryCsvReader.preview(
            strengthCsv("Warm Up", workoutNotes = "cardio"), ExerciseCatalog(emptyList()), ZoneOffset.UTC,
        ).sessions.size)
    }

    @Test
    fun `cardio routing is header-driven after reordering`() {
        val rows = Csv.parse(HistoryCsvWriter.export(
            emptyList(), emptyList(), WeightUnit.LB, ZoneOffset.UTC, listOf(cardio("Intervals")),
        ))
        val order = rows.first().indices.reversed()
        val csv = rows.joinToString("\r\n", postfix = "\r\n") { row -> Csv.writeRow(order.map { row[it] }) }
        assertEquals("Intervals", HistoryCsvReader.preview(csv, ExerciseCatalog(emptyList()), ZoneOffset.UTC)
            .cardioSessions.single().label)
    }

    @Test
    fun `formula and apostrophe cardio labels cross only the csv neutralization boundary`() {
        listOf("=1+1", "'=Already literal").forEach { label ->
            val csv = HistoryCsvWriter.export(
                emptyList(), emptyList(), WeightUnit.LB, ZoneOffset.UTC, listOf(cardio(label)),
            )
            val encodedLabel = Csv.parse(csv)[1][3]
            assertTrue(encodedLabel.startsWith("'"))
            assertEquals(
                label,
                HistoryCsvReader.preview(csv, ExerciseCatalog(emptyList()), ZoneOffset.UTC)
                    .cardioSessions.single().label,
            )
        }
    }

    @Test
    fun `re-importing an export skips cardio already present despite millisecond drift`() {
        val held = cardio("Easy Zone 2").copy(completedAt = 91_437, startedAt = 1_437)
        val csv = HistoryCsvWriter.export(
            emptyList(), emptyList(), WeightUnit.LB, ZoneOffset.UTC, listOf(held),
        )
        val preview = HistoryCsvReader.preview(csv, ExerciseCatalog(emptyList()), ZoneOffset.UTC)
        val existing = SessionHistorySnapshot(
            WeightUnit.LB, emptyList(), emptyList(), cardioSessions = listOf(held),
        )

        assertTrue(CsvHistoryImporter.commit(preview, emptyMap(), existing).cardioSessions.isEmpty())
        assertEquals(
            1,
            CsvHistoryImporter.commit(preview, emptyMap(), existingHistory = null).cardioSessions.size,
        )
    }

    @Test
    fun `hard fiveK exports eleven set rows in position order`() {
        val block = CardioBlocks.fromLegacy(CardioSuggestion("Intervals", "hard", hard = true), true, CardioActivity.ROAD_RUN)
        val sets = block.sets.map { spec ->
            CardioSetResult(spec, CardioSetStatus.FINISHED, (spec.end as Measure.Time).seconds)
        }
        val rows = Csv.parse(exportSets(sets)).drop(1)
        assertEquals(11, rows.size)
        rows.forEachIndexed { index, row ->
            assertEquals(36, row.size) // Console and at-goal readings follow the original columns.
            assertEquals("cardio", cell(row, "Set Type"))
            assertEquals((index + 1).toString(), cell(row, "Set Order"))
            assertEquals(if (index == 0) "5:00" else "2:00", cell(row, "Target"))
            assertEquals((sets[index].spec.role == CardioRole.WORK).toString(), cell(row, "Hard"))
            assertEquals(sets[index].spec.role.name, cell(row, "Role"))
            assertEquals("0:25:00", cell(row, "Duration"))
            listOf("Weight", "Weight Unit", "Reps", "Distance", "Distance Unit", "Notes", "Workout Notes",
                "RPE", "Steps Completed", "Cardio Mode").forEach { column -> assertEquals("", cell(row, column), column) }
        }
    }

    @Test
    fun `distance result and unknown shortened distance export separately from targets`() {
        val rows = Csv.parse(exportSets(mixedSets())).drop(1)
        val distance = rows[0]
        assertEquals("400", cell(distance, "Distance"))
        assertEquals("m", cell(distance, "Distance Unit"))
        assertEquals("400 m", cell(distance, "Target"))
        assertEquals("1:45", cell(distance, "Aim"))
        assertEquals("MANUAL", cell(distance, "Distance Source"))
        assertEquals("FINISHED", cell(distance, "Status"))
        assertEquals("SHORTENED", cell(rows[1], "Status"))
        listOf("Distance", "Distance Unit", "Distance Source").forEach { column -> assertEquals("", cell(rows[1], column)) }
    }

    @Test
    fun `set round trip preserves every fact and reimport adds nothing`() {
        val sets = mixedSets()
        val source = setSession(sets).copy(planId = 7, planName = "=Run", completedAt = 91_437)
        val csv = HistoryCsvWriter.export(emptyList(), emptyList(), WeightUnit.LB, ZoneOffset.UTC,
            listOf(source), mapOf(source.id to sets))
        val preview = preview(csv)
        assertTrue(preview.sessions.isEmpty())
        assertTrue(preview.unmatchedNames.isEmpty())
        val parsed = preview.cardioSessions.single()
        assertEquals(sets, parsed.sets)
        assertEquals("ROAD_RUN", parsed.activity)
        assertEquals(145, parsed.seconds)
        assertEquals("OUTDOOR_RUN", parsed.mode)
        assertTrue(parsed.hard)
        assertEquals(1, parsed.stepsCompleted)
        assertEquals(parsed.completedAt - 145_000, parsed.startedAt)
        val imported = CsvHistoryImporter.commit(preview, emptyMap()).cardioSessions.single()
        assertEquals(sets, imported.sets)
        assertEquals(parsed.activity, imported.session.activity)
        assertEquals(parsed.seconds, imported.session.seconds)
        assertEquals(parsed.mode, imported.session.mode)
        assertEquals(parsed.hard, imported.session.hard)
        assertEquals(parsed.stepsCompleted, imported.session.stepsCompleted)
        assertNull(imported.session.planId)
        assertNull(imported.session.planName)
        val existing = SessionHistorySnapshot(WeightUnit.LB, emptyList(), emptyList(),
            listOf(source), mapOf(source.id to sets))
        assertTrue(CsvHistoryImporter.commit(preview, emptyMap(), existing).cardioSessions.isEmpty())
        val committed = imported.session.copy(id = 42)
        val committedHistory = existing.copy(cardioSessions = listOf(committed), cardioSets = mapOf(42L to imported.sets))
        assertTrue(CsvHistoryImporter.commit(preview, emptyMap(), committedHistory).cardioSessions.isEmpty())
    }

    @Test
    fun `fingerprint distinguishes activity and every ordered set fact`() {
        val sets = mixedSets()
        val source = setSession(sets)
        val parsed = preview(exportSets(sets))
        val existing = SessionHistorySnapshot(WeightUnit.LB, emptyList(), emptyList(),
            listOf(source), mapOf(source.id to sets))
        val variants = listOf(
            existing.copy(cardioSessions = listOf(source.copy(activity = "TRAIL_RUN"))),
            existing.copy(cardioSets = mapOf(source.id to sets.reversed())),
        ) + listOf(
            sets[0].copy(spec = sets[0].spec.copy(role = CardioRole.RECOVERY)),
            sets[0].copy(spec = sets[0].spec.copy(end = Measure.Distance(500))),
            sets[0].copy(spec = sets[0].spec.copy(aim = Measure.Time(110))),
            sets[0].copy(spec = sets[0].spec.copy(hard = false)),
            sets[0].copy(status = CardioSetStatus.SHORTENED),
            sets[0].copy(elapsedSeconds = 99),
            sets[0].copy(metres = 399),
            sets[0].copy(distanceSource = DistanceSource.GPS),
        ).map { changed -> existing.copy(cardioSets = mapOf(source.id to listOf(changed, sets[1], sets[2]))) }
        variants.forEach { history -> assertEquals(1, CsvHistoryImporter.commit(parsed, emptyMap(), history).cardioSessions.size) }
    }

    @Test
    fun `legacy summary round trips through new columns and ignores old overloaded cells`() {
        val source = cardio("Legacy").copy(mode = "TREADMILL", hard = true, stepsCompleted = 7, activity = "TREADMILL_RUN")
        val csv = HistoryCsvWriter.export(emptyList(), emptyList(), WeightUnit.LB, ZoneOffset.UTC, listOf(source))
        val row = Csv.parse(csv)[1]
        listOf("Set Order", "Distance", "Distance Unit", "Notes", "RPE", "Role", "Target", "Aim", "Status",
            "Distance Source").forEach { column -> assertEquals("", cell(row, column), column) }
        assertEquals("true", cell(row, "Hard"))
        assertEquals("7", cell(row, "Steps Completed"))
        assertEquals("TREADMILL", cell(row, "Cardio Mode"))
        val altered = changeCell(changeCell(changeCell(csv, 1, "Notes", "ignored"), 1, "RPE", "bad"),
            1, "Distance Unit", "bad")
        val imported = CsvHistoryImporter.commit(preview(altered), emptyMap()).cardioSessions.single()
        assertEquals(source.copy(id = 0), imported.session)
        assertTrue(imported.sets.isEmpty())
    }

    @Test
    fun `sets without a known activity export and import as the summary row`() {
        listOf(null, "SWIM").forEach { activity ->
            val sets = setSession(mixedSets())
            val source = sets.copy(activity = activity, startedAt = sets.completedAt - sets.seconds * 1_000L)
            val csv = HistoryCsvWriter.export(emptyList(), emptyList(), WeightUnit.LB, ZoneOffset.UTC,
                listOf(source), mapOf(source.id to mixedSets()))
            val rows = Csv.parse(csv).drop(1).filter { row -> row.any { it.isNotBlank() } }
            assertEquals(1, rows.size, activity.toString())
            assertEquals("", cell(rows.single(), "Role"))
            val imported = CsvHistoryImporter.commit(preview(csv), emptyMap()).cardioSessions.single()
            assertEquals(source.copy(id = 0), imported.session)
            assertTrue(imported.sets.isEmpty())
            val stored = SessionHistorySnapshot(WeightUnit.LB, emptyList(), emptyList(),
                cardioSessions = listOf(source), cardioSets = mapOf(source.id to mixedSets()))
            assertTrue(CsvHistoryImporter.commit(preview(csv), emptyMap(), stored).cardioSessions.isEmpty())
        }
    }

    @Test
    fun `a previous version summary of a session stored with sets is already present`() {
        val sets = setSession(mixedSets())
        val stored = sets.copy(completedAt = 1_786_356_000_000, startedAt = 1_786_356_000_000 - sets.seconds * 1_000L)
        val csv = "Date,Workout Name,Duration,Exercise Name,Set Order,Set Type,Weight,Weight Unit,Reps," +
            "Distance,Distance Unit,Seconds,Notes,Workout Notes,RPE,Plan\r\n" +
            "2026-08-10 10:00:00,A,0:02:25,Sets,,cardio,,,,,${stored.hard},${stored.seconds}," +
            "${stored.mode},,${stored.stepsCompleted},\r\n"
        val history = SessionHistorySnapshot(WeightUnit.LB, emptyList(), emptyList(),
            cardioSessions = listOf(stored), cardioSets = mapOf(stored.id to mixedSets()))
        assertTrue(CsvHistoryImporter.commit(preview(csv), emptyMap(), history).cardioSessions.isEmpty())
    }

    @Test
    fun `a set session and a distinct summary in one file both import in either order`() {
        val set = CardioSetResult(CardioSetSpec(CardioRole.WORK, Measure.Time(90)), CardioSetStatus.FINISHED, 90)
        // Export orders same-second sessions by id, so the ids pick the row order.
        listOf(1L to 2L, 2L to 1L).forEach { (setsId, summaryId) ->
            val withSets = cardio("Run").copy(id = setsId, activity = "ROAD_RUN")
            val summary = cardio("Run").copy(id = summaryId, activity = "TRAIL_RUN")
            val csv = HistoryCsvWriter.export(emptyList(), emptyList(), WeightUnit.LB, ZoneOffset.UTC,
                listOf(withSets, summary), mapOf(setsId to listOf(set)))
            val imported = CsvHistoryImporter.commit(preview(csv), emptyMap()).cardioSessions
            assertEquals(setOf("ROAD_RUN", "TRAIL_RUN"), imported.map { it.session.activity }.toSet())
        }
    }

    @Test
    fun `summary activity and mode cells cross the formula neutralization boundary`() {
        val source = cardio("Odd").copy(activity = "=1+1", mode = "+SUM(A1)")
        val csv = HistoryCsvWriter.export(emptyList(), emptyList(), WeightUnit.LB, ZoneOffset.UTC, listOf(source))
        val row = Csv.parse(csv)[1]
        assertEquals("'=1+1", cell(row, "Activity"))
        assertEquals("'+SUM(A1)", cell(row, "Cardio Mode"))
        val imported = CsvHistoryImporter.commit(preview(csv), emptyMap()).cardioSessions.single().session
        assertEquals("=1+1", imported.activity)
        assertEquals("+SUM(A1)", imported.mode)
    }

    @Test
    fun `literal sixteen column previous export retains legacy interpretation`() {
        val csv = "Date,Workout Name,Duration,Exercise Name,Set Order,Set Type,Weight,Weight Unit,Reps," +
            "Distance,Distance Unit,Seconds,Notes,Workout Notes,RPE,Plan\r\n" +
            "2026-08-10 10:00:00,A,0:01:30,Legacy,,cardio,,,,,true,90,TREADMILL,,7,Old plan\r\n"
        val parsed = preview(csv).cardioSessions.single()
        assertEquals("A", parsed.dayId)
        assertEquals("Legacy", parsed.label)
        assertEquals("TREADMILL", parsed.mode)
        assertTrue(parsed.hard)
        assertEquals(7, parsed.stepsCompleted)
        assertEquals(90, parsed.seconds)
        assertEquals(parsed.completedAt - 90_000, parsed.startedAt)
        assertNull(parsed.activity)
        assertTrue(parsed.sets.isEmpty())
    }

    @Test
    fun `order one splits adjacent sessions with the same label date and plan`() {
        val sets = mixedSets()
        val first = setSession(sets)
        val secondSets = sets.take(1)
        val second = first.copy(id = 2, seconds = 100)
        val csv = HistoryCsvWriter.export(emptyList(), emptyList(), WeightUnit.LB, ZoneOffset.UTC,
            listOf(first, second), mapOf(first.id to sets, second.id to secondSets))
        val sessions = preview(csv).cardioSessions
        assertEquals(2, sessions.size)
        assertEquals(sets, sessions[0].sets)
        assertEquals(secondSets, sessions[1].sets)
    }

    @Test
    fun `gaps changed session cells activity and duration reject the offending row`() {
        val csv = exportSets(mixedSets())
        listOf("Set Order" to "3", "Date" to "2026-08-10 10:00:00", "Workout Name" to "B",
            "Exercise Name" to "Other", "Plan" to "Other", "Activity" to "TRAIL_RUN", "Duration" to "0:09:00")
            .forEach { (column, value) ->
                val error = assertFailsWith<CsvImportError.MalformedRow> { preview(changeCell(csv, 2, column, value)) }
                assertEquals(3, error.line, column)
            }
        assertEquals(2, assertFailsWith<CsvImportError.MalformedRow> {
            preview(changeCell(csv, 1, "Set Order", "2"))
        }.line)
    }

    @Test
    fun `invalid enums measures hard seconds and measured distance are malformed rows`() {
        val csv = exportSets(mixedSets())
        listOf("Role" to "UNKNOWN", "Role" to "work", "Status" to "unknown", "Distance Source" to "manual",
            "Activity" to "", "Activity" to "road_run", "Target" to "", "Target" to "0:00",
            "Target" to "200001 m", "Aim" to "500 m", "Hard" to "TRUE", "Seconds" to "-1",
            "Seconds" to "86401", "Distance" to "1.5", "Distance" to "-1", "Distance Unit" to "km",
            "Distance Source" to "", "Distance" to "", "Aim" to "999999999999999999999:00")
            .forEach { (column, value) ->
                val error = assertFailsWith<CsvImportError.MalformedRow>("$column=$value") {
                    preview(changeCell(csv, 1, column, value))
                }
                assertEquals(2, error.line)
            }
        val error = assertFailsWith<CsvImportError.MalformedRow> { preview(changeCell(csv, 1, "Aim", "500 m")) }
        assertEquals("aim must be a different kind of measure from end", error.detail)
    }

    @Test
    fun `set sessions allow zero and short elapsed totals but reject totals beyond a day`() {
        val spec = CardioSetSpec(CardioRole.WORK, Measure.Time(60))
        listOf(0, 30, 86_400).forEach { seconds ->
            val sets = listOf(CardioSetResult(spec, CardioSetStatus.SHORTENED, seconds))
            val parsed = preview(exportSets(sets)).cardioSessions.single()
            assertEquals(seconds, parsed.seconds)
            assertTrue(parsed.startedAt < parsed.completedAt)
        }
        val longerSets = listOf(CardioSetResult(spec, CardioSetStatus.FINISHED, 120))
        for (duration in listOf(0, 30)) {
            val parsed = preview(exportSets(longerSets, seconds = duration)).cardioSessions.single()
            assertEquals(duration, parsed.seconds)
            assertEquals(longerSets, parsed.sets)
        }
        val sets = listOf(CardioSetResult(spec, CardioSetStatus.FINISHED, 86_400),
            CardioSetResult(spec, CardioSetStatus.FINISHED, 1))
        // A valid Duration must not hide a malformed sum of set times.
        assertEquals(3, assertFailsWith<CsvImportError.MalformedRow> { preview(exportSets(sets, seconds = 60)) }.line)
    }

    @Test
    fun `measure cells format minutes hours and metres with one parser`() {
        listOf(Measure.Time(1500) to "25:00", Measure.Time(3600) to "1:00:00",
            Measure.Time(3900) to "1:05:00", Measure.Distance(400) to "400 m").forEach { (measure, text) ->
            assertEquals(text, formatCardioMeasure(measure))
            assertEquals(measure, parseCardioMeasure(text))
        }
    }

    private fun cell(row: List<String>, column: String): String = row[HISTORY_CSV_HEADER.indexOf(column)]

    private fun changeCell(csv: String, rowIndex: Int, column: String, value: String): String =
        Csv.parse(csv).mapIndexed { index, row ->
            if (index == rowIndex) row.toMutableList().apply { this[HISTORY_CSV_HEADER.indexOf(column)] = value } else row
        }.joinToString("\r\n", postfix = "\r\n", transform = Csv::writeRow)

    private fun preview(csv: String): CsvImportPreview =
        HistoryCsvReader.preview(csv, ExerciseCatalog(emptyList()), ZoneOffset.UTC)

    private fun mixedSets(): List<CardioSetResult> = listOf(
        CardioSetResult(CardioSetSpec(CardioRole.WORK, Measure.Distance(400), Measure.Time(105), hard = true),
            CardioSetStatus.FINISHED, 100, 400, DistanceSource.MANUAL),
        CardioSetResult(CardioSetSpec(CardioRole.COOLDOWN, Measure.Time(60), hard = true), CardioSetStatus.SHORTENED, 45),
        CardioSetResult(CardioSetSpec(CardioRole.RECOVERY, Measure.Time(60)), CardioSetStatus.SKIPPED, 0),
    )

    private fun setSession(sets: List<CardioSetResult>): CardioSessionEntity = cardio("Sets").copy(
        activity = "ROAD_RUN", seconds = sets.sumOf { it.elapsedSeconds },
        hard = sets.any { it.spec.role == CardioRole.WORK && it.spec.hard },
        stepsCompleted = sets.count { it.status == CardioSetStatus.FINISHED },
    )

    private fun exportSets(sets: List<CardioSetResult>, seconds: Int = sets.sumOf { it.elapsedSeconds }): String {
        val session = setSession(sets).copy(seconds = seconds)
        return HistoryCsvWriter.export(emptyList(), emptyList(), WeightUnit.LB, ZoneOffset.UTC,
            listOf(session), mapOf(session.id to sets))
    }

    private fun cardio(label: String) = CardioSessionEntity(
        id = 1, dayId = "A", mode = "OUTDOOR_RUN", hard = false, label = label,
        startedAt = 1_000, completedAt = 91_000, seconds = 90, stepsCompleted = 1,
    )

    @Test fun `readings and console JSON round trip with punctuation in a custom name`() {
        val json = ConsoleReadoutJson.encode(ConsoleReadout(planned = true, custom = listOf(CustomNumber("a;=\"b,c", 1.25))))
        for (source in ReadingSource.entries) {
            val set = CardioSetResult(CardioSetSpec(CardioRole.WORK, Measure.Time(1500)), CardioSetStatus.FINISHED,
                1620, 3650, if (source == ReadingSource.ESTIMATED) DistanceSource.ESTIMATED else DistanceSource.MANUAL,
                3380, 1500, source)
            val session = setSession(listOf(set)).copy(consoleJson = json)
            val csv = HistoryCsvWriter.export(emptyList(), emptyList(), WeightUnit.LB, ZoneOffset.UTC,
                listOf(session), mapOf(session.id to listOf(set)))
            val cells = Csv.parse(csv)[1]
            assertEquals("3380", cell(cells, "Distance At Goal"))
            assertEquals("25:00", cell(cells, "Time At Goal"))
            assertEquals(source.name, cell(cells, "Reading Source"))
            assertEquals(json, cell(cells, "Console"))
            val imported = CsvHistoryImporter.commit(preview(csv), emptyMap()).cardioSessions.single()
            assertEquals(listOf(set), imported.sets)
            assertEquals(json, imported.session.consoleJson)
            // Header order is irrelevant even for the new columns.
            val rows = Csv.parse(csv)
            val reordered = rows.joinToString("\r\n") { Csv.writeRow(it.reversed()) }
            assertEquals(imported, CsvHistoryImporter.commit(preview(reordered), emptyMap()).cardioSessions.single())
        }
    }

    @Test fun `25 30 session over 25 minutes of sets returns with twenty FINISHED sets`() {
        val sets = List(20) { index -> CardioSetResult(CardioSetSpec(
            if (index % 2 == 0) CardioRole.WORK else CardioRole.RECOVERY,
            Measure.Time(if (index % 2 == 0) 60 else 90)), CardioSetStatus.FINISHED,
            if (index % 2 == 0) 60 else 90, secondsAtEnd = if (index % 2 == 0) 60 else 90) }
        val json = ConsoleReadoutJson.encode(ConsoleReadout(planned = true, totalMetres = 3379))
        val session = setSession(sets).copy(activity = "TREADMILL_RUN", mode = "TREADMILL", seconds = 1530,
            consoleJson = json)
        val csv = HistoryCsvWriter.export(emptyList(), emptyList(), WeightUnit.LB, ZoneOffset.UTC,
            listOf(session), mapOf(session.id to sets))
        val imported = CsvHistoryImporter.commit(preview(csv), emptyMap()).cardioSessions.single()
        assertEquals(1530, imported.session.seconds)
        assertEquals(imported.session.completedAt - 1530000, imported.session.startedAt)
        assertEquals(20, imported.session.stepsCompleted)
        assertEquals(sets, imported.sets)
        assertEquals(json, imported.session.consoleJson)
        val withoutDuration = (1..20).fold(csv) { text, row -> changeCell(text, row, "Duration", "") }
        assertEquals(1500, preview(withoutDuration).cardioSessions.single().seconds)
    }

    @Test fun `differing imports kept for session duration readings sources and console`() {
        val set = CardioSetResult(CardioSetSpec(CardioRole.WORK, Measure.Time(90)), CardioSetStatus.FINISHED,
            100, 200, DistanceSource.MANUAL, 180, 90, ReadingSource.TYPED)
        val session = setSession(listOf(set)).copy(consoleJson = ConsoleReadoutJson.encode(ConsoleReadout(planned = true)))
        val csv = HistoryCsvWriter.export(emptyList(), emptyList(), WeightUnit.LB, ZoneOffset.UTC,
            listOf(session), mapOf(session.id to listOf(set)))
        val existing = SessionHistorySnapshot(WeightUnit.LB, emptyList(), emptyList(),
            listOf(session), mapOf(session.id to listOf(set)))
        assertTrue(CsvHistoryImporter.commit(preview(csv), emptyMap(), existing).cardioSessions.isEmpty())
        val variants = listOf("Duration" to "0:01:41", "Distance At Goal" to "179", "Time At Goal" to "1:29",
            "Reading Source" to "GPS", "Console" to ConsoleReadoutJson.encode(ConsoleReadout()))
        for ((column, value) in variants) {
            assertEquals(1, CsvHistoryImporter.commit(preview(changeCell(csv, 1, column, value)), emptyMap(), existing).cardioSessions.size, column)
        }
    }

    @Test fun `pre 676 header reimports exact finishes and GPS sessions without duplicates`() {
        val spec = CardioSetSpec(CardioRole.WORK, Measure.Time(90))
        val sets = listOf(
            CardioSetResult(spec, CardioSetStatus.FINISHED, 90, 200, DistanceSource.MANUAL,
                secondsAtEnd = 90),
            CardioSetResult(spec, CardioSetStatus.FINISHED, 100, 220, DistanceSource.GPS,
                200, 90, ReadingSource.GPS),
        )
        val sessions = sets.mapIndexed { index, set -> setSession(listOf(set)).copy(id = index + 1L,
            consoleJson = ConsoleReadoutJson.encode(ConsoleReadout(planned = true))) }
        val bySession = sessions.zip(sets).associate { (session, set) -> session.id to listOf(set) }
        val csv = HistoryCsvWriter.export(emptyList(), emptyList(), WeightUnit.LB, ZoneOffset.UTC, sessions, bySession)
        val oldCsv = Csv.parse(csv).joinToString("\r\n") { Csv.writeRow(it.take(32)) }
        assertEquals(HISTORY_CSV_HEADER.take(32), Csv.parse(oldCsv).first())
        val existing = SessionHistorySnapshot(WeightUnit.LB, emptyList(), emptyList(), sessions, bySession)
        val imported = CsvHistoryImporter.commit(preview(oldCsv), emptyMap(), existing)
        assertTrue(imported.sessions.isEmpty())
        assertTrue(imported.cardioSessions.isEmpty())
    }

    @Test fun `imported estimated readings and fallback totals leave timed goals unmet`() {
        val goal = PlanGoal.Timed(CardioActivity.ROWER, 2000, 480)
        val set = CardioSetResult(CardioSetSpec(CardioRole.WORK, Measure.Time(470)), CardioSetStatus.FINISHED,
            475, 2100, DistanceSource.ESTIMATED, 2050, 470, ReadingSource.ESTIMATED)
        val fallback = set.copy(metresAtEnd = null, secondsAtEnd = null, readingSource = null)
        val typed = set.copy(readingSource = ReadingSource.TYPED)
        for (result in listOf(set, fallback, typed)) {
            val session = setSession(listOf(result)).copy(activity = goal.activity.name, mode = "ROWER")
            val csv = HistoryCsvWriter.export(emptyList(), emptyList(), WeightUnit.LB, ZoneOffset.UTC,
                listOf(session), mapOf(session.id to listOf(result)))
            val imported = CsvHistoryImporter.commit(preview(csv), emptyMap()).cardioSessions.single()
            val best = GoalProgress.bestTimed(goal, listOf(goal.activity to imported.sets))
            assertEquals(result == typed, GoalProgress.met(goal, best))
            assertEquals(if (result == typed) 470 else null, best)
        }
    }

    @Test fun `partial reading headers compare only their present columns including blanks`() {
        val set = CardioSetResult(CardioSetSpec(CardioRole.WORK, Measure.Time(90)), CardioSetStatus.FINISHED,
            100, 220, DistanceSource.GPS, 200, 90, ReadingSource.GPS)
        val session = setSession(listOf(set))
        val existing = SessionHistorySnapshot(WeightUnit.LB, emptyList(), emptyList(),
            listOf(session), mapOf(session.id to listOf(set)))
        val csv = exportSets(listOf(set))
        for ((column, value) in listOf("Distance At Goal" to "199", "Time At Goal" to "1:29",
            "Reading Source" to "", "Console" to ConsoleReadoutJson.encode(ConsoleReadout()))) {
            val rows = Csv.parse(csv)
            val keep = rows.first().indices.filter { it < 32 || rows.first()[it] == column }
            fun partial(text: String) = Csv.parse(text).joinToString("\r\n") { row -> Csv.writeRow(keep.map { row[it] }) }
            assertTrue(CsvHistoryImporter.commit(preview(partial(csv)), emptyMap(), existing).cardioSessions.isEmpty(), column)
            val changed = partial(changeCell(csv, 1, column, value))
            assertEquals(1, CsvHistoryImporter.commit(preview(changed), emptyMap(), existing).cardioSessions.size, column)
        }
    }

    @Test fun `invalid console and a total with complete set distances are malformed rows`() {
        val csv = exportSets(mixedSets())
        assertFailsWith<CsvImportError.MalformedRow> { preview(changeCell(csv, 1, "Console", "{}")) }
        val allDistances = listOf(mixedSets().first())
        val invalid = changeCell(exportSets(allDistances), 1, "Console", """{"v":1,"totalMetres":500}""")
        assertFailsWith<CsvImportError.MalformedRow> { preview(invalid) }
    }

    @Test fun `stairs round trip steps and provenance without distance`() {
        for (estimated in listOf(false, true)) {
            val sets = listOf(CardioSetResult(CardioSetSpec(CardioRole.WORK, Measure.Time(1200)),
                CardioSetStatus.FINISHED, 1200, secondsAtEnd = 1200))
            val console = ConsoleReadoutJson.encode(ConsoleReadout(planned = true, steps = 1200, stepsEstimated = estimated))
            val session = setSession(sets).copy(activity = CardioActivity.STAIR_CLIMBER.name, mode = "LOW_IMPACT", consoleJson = console)
            val csv = HistoryCsvWriter.export(emptyList(), emptyList(), WeightUnit.LB, ZoneOffset.UTC, listOf(session), mapOf(session.id to sets))
            val row = Csv.parse(csv)[1]
            assertEquals("", cell(row, "Distance"))
            assertEquals("", cell(row, "Distance At Goal"))
            val imported = CsvHistoryImporter.commit(preview(csv), emptyMap()).cardioSessions.single()
            assertEquals(CardioActivity.STAIR_CLIMBER.name, imported.session.activity)
            assertEquals(console, imported.session.consoleJson)
            assertEquals(sets, imported.sets)
        }
    }

    @Test fun `importer rejects a stair row with distance ends aims or readings`() {
        val timed = CardioSetSpec(CardioRole.WORK, Measure.Time(1200))
        val validCsv = changeCell(exportSets(listOf(CardioSetResult(timed, CardioSetStatus.FINISHED, 1200))), 1, "Activity", "STAIR_CLIMBER")
        assertEquals("STAIR_CLIMBER", preview(validCsv).cardioSessions.single().activity)
        val rows = listOf(
            CardioSetResult(timed, CardioSetStatus.FINISHED, 1200, 1000, DistanceSource.MANUAL),
            CardioSetResult(timed.copy(end = Measure.Distance(1000)), CardioSetStatus.FINISHED, 1200),
            CardioSetResult(timed.copy(aim = Measure.Distance(1000)), CardioSetStatus.FINISHED, 1200),
            CardioSetResult(timed, CardioSetStatus.FINISHED, 1200, metresAtEnd = 1000, readingSource = ReadingSource.TYPED))
        for (row in rows) {
            val csv = changeCell(exportSets(listOf(row)), 1, "Activity", "STAIR_CLIMBER")
            assertFailsWith<CsvImportError.MalformedRow> { preview(csv) }
        }
        val csv = changeCell(exportSets(listOf(CardioSetResult(timed, CardioSetStatus.FINISHED, 1200))), 1, "Activity", "STAIR_CLIMBER")
        assertFailsWith<CsvImportError.MalformedRow> {
            preview(changeCell(csv, 1, "Console", ConsoleReadoutJson.encode(ConsoleReadout(totalMetres = 1000))))
        }
    }

    @Test fun `blank role summary rejects stair console distance as a malformed row`() {
        val source = cardio("Stairs").copy(activity = "STAIR_CLIMBER", mode = "LOW_IMPACT",
            consoleJson = ConsoleReadoutJson.encode(ConsoleReadout(steps = 1200)))
        val csv = HistoryCsvWriter.export(emptyList(), emptyList(), WeightUnit.LB, ZoneOffset.UTC, listOf(source))
        assertEquals("", cell(Csv.parse(csv)[1], "Role"))
        assertEquals(source.consoleJson, preview(csv).cardioSessions.single().consoleJson)
        val error = assertFailsWith<CsvImportError.MalformedRow> {
            preview(changeCell(csv, 1, "Console", """{"v":1,"totalMetres":1000}"""))
        }
        assertEquals(2, error.line)
        assertTrue(error.detail.contains("incompatible activity and console"))
    }

}
