package cloud.trotter.log.strength.transfer.backup

import cloud.trotter.log.strength.data.v1RecipeJson
import cloud.trotter.log.strength.data.serialization.V1Recipe
import cloud.trotter.log.strength.data.LifterProfile
import cloud.trotter.log.strength.domain.theme.KeepScreenOn
import cloud.trotter.log.strength.data.FullSnapshot
import cloud.trotter.log.strength.data.catalog.ExerciseCatalog
import cloud.trotter.log.strength.data.db.entity.CardioSessionEntity
import cloud.trotter.log.strength.data.db.entity.CustomExerciseEntity
import cloud.trotter.log.strength.data.db.entity.ExerciseLogEntity
import cloud.trotter.log.strength.data.db.entity.PlanOrigin
import cloud.trotter.log.strength.data.db.entity.PlanEntity
import cloud.trotter.log.strength.data.db.entity.ProgramDayEntity
import cloud.trotter.log.strength.data.db.entity.ProgramExerciseEntity
import cloud.trotter.log.strength.data.db.entity.SessionSetEntity
import cloud.trotter.log.strength.data.db.entity.WorkoutSessionEntity
import cloud.trotter.log.strength.data.serialization.PrescriptionJson
import cloud.trotter.log.strength.domain.model.PrescribedTarget
import cloud.trotter.log.strength.domain.model.Prescription
import cloud.trotter.log.strength.data.serialization.TestEventJson
import cloud.trotter.log.strength.domain.standards.TestEvents
import cloud.trotter.log.strength.domain.standards.RestCategory
import cloud.trotter.log.strength.domain.standards.RestPolicy
import cloud.trotter.log.strength.domain.standards.RestSettings
import cloud.trotter.log.strength.domain.units.WeightUnit
import cloud.trotter.log.strength.domain.theme.ThemePreference
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * Pure-JVM tests for the A2 backup core: deterministic encoding, versioned
 * decode dispatch, and the defensive validation that must reject a bad file
 * before it can ever reach the database. The repository-level round-trip and
 * "DB untouched after a failed import" guarantees live in the instrumented
 * [BackupRoundTripTest] / [ImportRejectionTest].
 */
class BackupCodecTest {

    private val codec = BackupCodec()

    private fun settings(suggestedDay: String? = "A") = SettingsBackup(
        bodyweightLb = 235,
        age = 40,
        level = "INTERMEDIATE",
        emphasis = "BALANCED",
        cardioMode = "OUTDOOR_RUN",
        cardioPlacement = "FINISHERS",
        fiveKGoal = true,
        daysPerWeek = 4,
        split = "FULL_BODY",
        anchorScheme = "PROTOTYPE",
        deadliftVariant = "TRAP_BAR",
        equipment = listOf("BARBELL", "DUMBBELL"),
        weightUnit = "LB",
        wizardComplete = true,
        suggestedDay = suggestedDay,
    )

    private val custom = CustomExerciseBackup(
        id = ExerciseCatalog.CUSTOM_ID_PREFIX + "abc123",
        name = "Cable Hack Squat",
        pattern = "SQUAT_BILATERAL",
        equipmentCsv = "MACHINE,CABLE",
        perHand = false,
        goalStartLb = 80.0,
    )

    private fun document(
        settings: SettingsBackup = settings(),
        customExercises: List<CustomExerciseBackup> = listOf(custom),
        program: List<ProgramDayBackup> = listOf(
            ProgramDayBackup(
                dayId = "A",
                title = "Day A",
                emphasisLine = "Squat-focused",
                cardioJson = null,
                exercises = listOf(
                    ProgramExerciseBackup(1, "bb_back_squat", isMain = true, targetSets = 4, supersetExerciseId = null, note = ""),
                    // A slot that supersets and references the backup's own custom exercise.
                    ProgramExerciseBackup(2, custom.id, isMain = false, targetSets = 3, supersetExerciseId = "bb_bench", note = "note"),
                ),
            ),
        ),
        liveLogs: List<LiveLogBackup> = listOf(
            LiveLogBackup(null, "A", 1, "main", """[{"weightLb":235.0,"reps":5,"kind":"TOP","done":true}]""", "2026-07-06", 1_000L),
        ),
        sessions: List<SessionBackup> = listOf(
            SessionBackup(
                id = 7, dayId = "A", dayTitle = "Day A", startedAt = null, completedAt = 5_000L, bodyweightLb = 235,
                sets = listOf(SessionSetBackup(11, "bb_back_squat", "Barbell Back Squat", "main", 0, "TOP", 235.0, 5, true)),
            ),
        ),
        cardioSessions: List<CardioSessionBackup> = emptyList(),
    ) = BackupDocument(
        schemaVersion = 7,
        settings = settings,
        customExercises = customExercises,
        program = program,
        liveLogs = liveLogs,
        sessions = sessions,
        cardioSessions = cardioSessions,
    )

    @Test fun `case 59 a v35 era derived test result round trips at the current schema`() {
        val event = TestEvents.get("pullup:REPS_CONTINUOUS")
        val result = TestResultBackup(71, 1000, planId = 1, dayId = "A", runId = "run", programExerciseId = 7,
            setIndex = 0, exerciseId = "pullup", eventId = event.id, eventVersion = 1,
            windowSeconds = null, count = 14, stop = "STOPPED", rulesJson = TestEventJson.encode(event))
        val source = BackupDocument(settings = SettingsBackup(200, 40, weightUnit = "LB", wizardComplete = true),
            plans = listOf(PlanBackup(1, "Test", "AUTHORED", 1000)), testResults = listOf(result))
        val decoded = codec.decode(codec.encode(source))
        assertEquals(CURRENT_SCHEMA_VERSION, decoded.schemaVersion)
        assertEquals(listOf(result), decoded.testResults)
        assertEquals(event.id, decoded.toSnapshot().testResults.single().eventId)
        assertEquals(14, decoded.toSnapshot().testResults.single().count)
    }

    @Test
    fun `v15 round trip preserves membership including all plans paused`() {
        val base = restSnapshot(RestSettings())
        for (membership in listOf(listOf(true, false), listOf(false, false))) {
            val plans = listOf(
                base.plans.single().copy(onToday = membership[0]),
                base.plans.single().copy(id = 2, position = 1, name = "Other", onToday = membership[1]),
            )
            val snapshot = base.copy(plans = plans)
            val encoded = codec.encode(snapshot.toDocument().withoutV16Fields().copy(schemaVersion = 15))
            val decoded = codec.decode(encoded)
            assertEquals(15, decoded.schemaVersion)
            assertTrue(encoded.contains("\"onToday\":false"))
            assertEquals(plans, decoded.toSnapshot().plans)
        }
    }

    @Test
    fun `v14 derives only preferred fallback membership and ignores future fields`() {
        val base = restSnapshot(RestSettings()).toDocument().withoutV16Fields()
        val plans = listOf(
            base.plans.single().copy(id = 3, archived = true, days = emptyList(), suggestedDay = null, onToday = true),
            base.plans.single().copy(id = 1, onToday = false),
            base.plans.single().copy(id = 2, days = emptyList(), suggestedDay = null, onToday = true),
        )
        for ((stored, expected) in listOf(2L to 2L, 99L to 1L, 3L to 1L)) {
            val old = base.copy(schemaVersion = 14, plans = plans, settings = base.settings.copy(selectedPlanId = stored))
            val encoded = codec.encode(old).replace("\"onToday\":true", "\"onToday\":\"future\"")
                .replace("\"onToday\":false", "\"onToday\":{}")
            val snapshot = codec.decode(encoded).toSnapshot()
            assertEquals(expected, snapshot.selectedPlanId)
            assertEquals(listOf(expected), snapshot.plans.filter { it.onToday }.map { it.id })
        }
    }

    @Test
    fun `v15 normalizes stale preference without changing paused membership`() {
        val base = restSnapshot(RestSettings()).toDocument().withoutV16Fields().copy(schemaVersion = 15)
        val plans = listOf(
            base.plans.single().copy(id = 1, onToday = false),
            base.plans.single().copy(id = 2, archived = true, days = emptyList(), suggestedDay = null, onToday = false),
        )
        for (stored in listOf(99L, 2L)) {
            val doc = base.copy(plans = plans, settings = base.settings.copy(selectedPlanId = stored))
            val snapshot = codec.decode(codec.encode(doc)).toSnapshot()
            assertEquals(1L, snapshot.selectedPlanId)
            assertTrue(snapshot.plans.none { it.onToday })
        }
    }

    @Test
    fun `encode is deterministic`() {
        val doc = document()
        assertEquals(codec.encode(doc), codec.encode(doc))
    }

    @Test
    fun `encode then decode round-trips the document`() {
        val doc = document()
        assertEquals(doc, codec.decode(codec.encode(doc)))
    }

    @Test
    fun `authored plan with a recipe round-trips`() {
        val recipe = v1RecipeJson()
        val base = restSnapshot(RestSettings())
        val snapshot = base.copy(plans = base.plans.map {
            it.copy(origin = PlanOrigin.AUTHORED.name, recipeJson = recipe)
        })
        val doc = snapshot.toDocument()
        assertEquals(doc, codec.decode(codec.encode(doc)))
        val restored = codec.decode(codec.encode(doc)).toSnapshot()
        assertEquals(snapshot.plans, restored.plans)
        assertEquals(snapshot.exercises, restored.exercises)
    }

    @Test
    fun `unknown plan origin is rejected`() {
        val doc = restSnapshot(RestSettings()).toDocument()
        val unknown = doc.copy(plans = doc.plans.map { it.copy(origin = "UNKNOWN") })
        val error = assertFailsWith<BackupError.Inconsistent> { codec.decode(codec.encode(unknown)) }
        assertTrue("unknown plan origin 'UNKNOWN'" in error.message.orEmpty())
    }

    @Test
    fun `standalone cardio program days round-trip`() {
        val cardioDay = ProgramDayBackup(
            dayId = "C1",
            title = "Cardio + Core",
            emphasisLine = "20–30 min conversational",
            cardioJson = """{"label":"Easy Zone 2","detail":"25 min","hard":false}""",
            kind = "CARDIO",
        )
        // Alongside the strength days: a backup whose only day is cardio has no
        // day for the rotation pointer to name, and the codec rightly refuses it.
        val decoded = codec.decode(codec.encode(document(program = document().program + cardioDay)))
        assertEquals(cardioDay, decoded.program.last())
    }

    @Test
    fun `cardio sessions round-trip`() {
        val cardio = CardioSessionBackup(
            id = 3, dayId = "A", mode = "OUTDOOR_RUN", hard = false,
            label = "Easy Zone 2", startedAt = 1_000, completedAt = 91_000,
            seconds = 90, stepsCompleted = 1,
        )
        val doc = document(cardioSessions = listOf(cardio))
        assertEquals(listOf(cardio), codec.decode(codec.encode(doc)).cardioSessions)
    }

    @Test
    fun `session plan identity survives a full export-import cycle`() {
        val session = WorkoutSessionEntity(
            id = 7, dayId = "A", dayTitle = "Day A", startedAt = null, completedAt = 5_000L,
            bodyweightLb = 235.0, planId = 2, planName = "Test prep",
        )
        val cardioSession = CardioSessionEntity(
            id = 3, dayId = "A", mode = "OUTDOOR_RUN", hard = false,
            label = "Easy Zone 2", startedAt = 1_000, completedAt = 91_000,
            seconds = 90, stepsCompleted = 1, planId = 2, planName = "Test prep",
        )
        val snapshot = restSnapshot(RestSettings()).copy(
            sessions = listOf(session),
            cardioSessions = listOf(cardioSession),
        )

        val decoded = codec.decode(codec.encode(snapshot.toDocument()))
        val restored = decoded.toSnapshot()

        assertEquals(CURRENT_SCHEMA_VERSION, decoded.schemaVersion)
        assertEquals(2L, decoded.sessions.single().planId)
        assertEquals("Test prep", decoded.sessions.single().planName)
        assertEquals(2L, decoded.cardioSessions.single().planId)
        assertEquals("Test prep", decoded.cardioSessions.single().planName)
        assertEquals(listOf(session), restored.sessions)
        assertEquals(listOf(cardioSession), restored.cardioSessions)
    }

    @Test
    fun `v5 through v7 sessions without plan fields decode as null`() {
        (5..7).forEach { version ->
            val legacy = codec.encode(document(cardioSessions = listOf(cardio())).copy(schemaVersion = version))
                .replace(",\"planId\":null", "")
                .replace(",\"planName\":null", "")

            val decoded = codec.decode(legacy)

            assertNull(decoded.sessions.single().planId, "v$version")
            assertNull(decoded.sessions.single().planName, "v$version")
            assertNull(decoded.cardioSessions.single().planId, "v$version")
            assertNull(decoded.cardioSessions.single().planName, "v$version")
        }
    }

    @Test
    fun `legacy v5 decodes with empty cardio sessions`() {
        val legacy = codec.encode(document().copy(schemaVersion = 5))
            .replace(",\"cardioSessions\":[]", "")
        assertTrue(codec.decode(legacy).cardioSessions.isEmpty())
    }

    @Test
    fun `invalid cardio entry rejects the whole file`() {
        val invalid = CardioSessionBackup(
            id = 3, mode = "FUTURE_MODE", hard = false, label = " ",
            startedAt = 2_000, completedAt = 1_000, seconds = 59, stepsCompleted = 0,
        )
        assertFailsWith<BackupError.Inconsistent> {
            codec.decode(codec.encode(document(cardioSessions = listOf(invalid))))
        }
    }

    @Test
    fun `cardio duration bounds pin negative zero short and maximum seconds independently`() {
        fun decode(seconds: Int) = codec.decode(codec.encode(document(cardioSessions = listOf(
            cardio(seconds = seconds, startedAt = 1_000, completedAt = 2_000),
        ))))
        assertFailsWith<BackupError.Inconsistent> { decode(-1) }
        assertEquals(0, decode(0).cardioSessions.single().seconds)
        assertEquals(20, decode(20).cardioSessions.single().seconds)
        assertEquals(59, decode(59).cardioSessions.single().seconds)
        assertEquals(60, decode(60).cardioSessions.single().seconds)
        assertEquals(86_400, decode(86_400).cardioSessions.single().seconds)
        assertFailsWith<BackupError.Inconsistent> { decode(86_401) }
    }

    @Test
    fun `cardio rejects equal and reversed timestamps independently`() {
        assertFailsWith<BackupError.Inconsistent> { decodeCardio(cardio(startedAt = 2_000, completedAt = 2_000)) }
        assertFailsWith<BackupError.Inconsistent> { decodeCardio(cardio(startedAt = 3_000, completedAt = 2_000)) }
    }

    @Test
    fun `cardio label bounds pin blank 80 and 81 characters independently`() {
        assertFailsWith<BackupError.Inconsistent> { decodeCardio(cardio(label = " ")) }
        assertEquals(80, decodeCardio(cardio(label = "x".repeat(80))).cardioSessions.single().label.length)
        assertFailsWith<BackupError.Inconsistent> { decodeCardio(cardio(label = "x".repeat(81))) }
    }

    @Test
    fun `cardio rejects negative steps and duplicate ids independently`() {
        assertFailsWith<BackupError.Inconsistent> { decodeCardio(cardio(stepsCompleted = -1)) }
        val duplicate = cardio(id = 9)
        assertFailsWith<BackupError.Inconsistent> {
            codec.decode(codec.encode(document(cardioSessions = listOf(duplicate, duplicate.copy(label = "Tempo")))))
        }
    }

    @Test
    fun `unknown cardio mode is accepted by the backup codec`() {
        assertEquals("FUTURE_MODE", decodeCardio(cardio(mode = "FUTURE_MODE")).cardioSessions.single().mode)
    }

    @Test
    fun `v1 through v4 absence of cardio sessions defaults independently`() {
        (1..4).forEach { version ->
            val legacy = codec.encode(document().copy(schemaVersion = version))
                .replace(",\"cardioSessions\":[]", "")
            assertTrue(codec.decode(legacy).cardioSessions.isEmpty(), "v$version")
        }
    }

    private fun cardio(
        id: Long = 3,
        mode: String = "OUTDOOR_RUN",
        label: String = "Easy Zone 2",
        startedAt: Long = 1_000,
        completedAt: Long = 61_000,
        seconds: Int = 60,
        stepsCompleted: Int = 1,
    ) = CardioSessionBackup(
        id = id, dayId = "A", mode = mode, hard = false, label = label,
        startedAt = startedAt, completedAt = completedAt, seconds = seconds, stepsCompleted = stepsCompleted,
    )

    private fun decodeCardio(cardio: CardioSessionBackup): BackupDocument =
        codec.decode(codec.encode(document(cardioSessions = listOf(cardio))))

    @Test
    fun `a valid backup referencing its own custom exercise passes validation`() {
        // The superset partner (custom.id) resolves only via the backup's own
        // customExercises, proving they join the resolvable set.
        val decoded = codec.decode(codec.encode(document()))
        assertTrue(decoded.customExercises.any { it.id == custom.id })
    }

    @Test
    fun `an unknown schema version is rejected loudly`() {
        val text = codec.encode(document())
            .replaceFirst("\"schemaVersion\":7", "\"schemaVersion\":999")
        val e = assertFailsWith<BackupError.UnsupportedSchemaVersion> { codec.decode(text) }
        assertEquals(999, e.found)
        assertEquals(CURRENT_SCHEMA_VERSION, e.supported)
    }

    @Test
    fun `corrupt JSON is rejected as malformed`() {
        assertFailsWith<BackupError.Malformed> { codec.decode("{ not json at all") }
    }

    @Test
    fun `truncated JSON is rejected as malformed`() {
        val text = codec.encode(document())
        assertFailsWith<BackupError.Malformed> { codec.decode(text.substring(0, text.length / 2)) }
    }

    @Test
    fun `a document missing schemaVersion is malformed`() {
        assertFailsWith<BackupError.Malformed> { codec.decode("""{"settings":{}}""") }
    }

    @Test
    fun `a non-object top level is malformed`() {
        assertFailsWith<BackupError.Malformed> { codec.decode("[1,2,3]") }
    }

    @Test
    fun `an oversized file is rejected before parsing`() {
        val tiny = BackupCodec(maxBytes = 64)
        val text = codec.encode(document())
        assertTrue(text.length > 64)
        val e = assertFailsWith<BackupError.TooLarge> { tiny.decode(text) }
        assertEquals(64, e.maxBytes)
    }

    @Test
    fun `a dangling program exercise id is rejected`() {
        val doc = document(
            program = listOf(
                ProgramDayBackup(
                    dayId = "A", title = "Day A", emphasisLine = "",
                    exercises = listOf(ProgramExerciseBackup(1, "not_a_real_exercise", isMain = false, targetSets = 3, supersetExerciseId = null, note = "")),
                ),
            ),
            liveLogs = emptyList(),
            sessions = emptyList(),
            customExercises = emptyList(),
        )
        val e = assertFailsWith<BackupError.DanglingExerciseReference> { codec.decode(codec.encode(doc)) }
        assertEquals("not_a_real_exercise", e.exerciseId)
    }

    @Test
    fun `a dangling superset id is rejected`() {
        val doc = document(
            program = listOf(
                ProgramDayBackup(
                    dayId = "A", title = "Day A", emphasisLine = "",
                    exercises = listOf(ProgramExerciseBackup(1, "bb_back_squat", isMain = true, targetSets = 3, supersetExerciseId = "ghost", note = "")),
                ),
            ),
            liveLogs = emptyList(),
            sessions = emptyList(),
            customExercises = emptyList(),
        )
        val e = assertFailsWith<BackupError.DanglingExerciseReference> { codec.decode(codec.encode(doc)) }
        assertEquals("ghost", e.exerciseId)
    }

    @Test
    fun `a custom exercise without the custom prefix is rejected`() {
        val doc = document(customExercises = listOf(custom.copy(id = "abc123")))
        assertFailsWith<BackupError.InvalidCustomExercise> { codec.decode(codec.encode(doc)) }
    }

    @Test
    fun `a custom exercise with an unknown pattern is rejected`() {
        val doc = document(customExercises = listOf(custom.copy(pattern = "NOT_A_PATTERN")))
        assertFailsWith<BackupError.InvalidCustomExercise> { codec.decode(codec.encode(doc)) }
    }

    @Test
    fun `a suggestedDay that is not a program day is rejected`() {
        val doc = document(settings = settings(suggestedDay = "Z"))
        assertFailsWith<BackupError.Inconsistent> { codec.decode(codec.encode(doc)) }
    }

    @Test
    fun `an out-of-range daysPerWeek is rejected`() {
        val doc = document(settings = settings().copy(daysPerWeek = 9))
        assertFailsWith<BackupError.Inconsistent> { codec.decode(codec.encode(doc)) }
    }

    @Test
    fun `a live log pointing at a non-existent slot is rejected`() {
        val doc = document(liveLogs = listOf(LiveLogBackup(null, "A", 999, "main", "[]", "2026-07-06", 0L)))
        assertFailsWith<BackupError.Inconsistent> { codec.decode(codec.encode(doc)) }
    }

    @Test
    fun `a session set may reference an unresolvable exercise id`() {
        // History denormalizes the name, so a since-deleted exercise id is valid.
        val doc = document(
            sessions = listOf(
                SessionBackup(
                    id = 1, dayId = "A", dayTitle = "Day A", completedAt = 1L, bodyweightLb = 235,
                    sets = listOf(SessionSetBackup(1, "custom_deleted", "Deleted Move", "main", 0, "WORK", 100.0, 8, true)),
                ),
            ),
        )
        // Must not throw despite 'custom_deleted' resolving to nothing.
        assertEquals(doc, codec.decode(codec.encode(doc)))
    }

    // --- embedded payloads (the strings Room stores and decodes on every read) --

    @Test
    fun `a live log with unparseable setsJson is rejected`() {
        val doc = document(liveLogs = listOf(LiveLogBackup(null, "A", 1, "main", "garbage", "2026-07-06", 0L)))
        assertFailsWith<BackupError.InvalidPayload> { codec.decode(codec.encode(doc)) }
    }

    @Test
    fun `a live log with an unknown SetKind is rejected`() {
        val doc = document(
            liveLogs = listOf(
                LiveLogBackup(null, "A", 1, "main", """[{"weightLb":100.0,"reps":5,"kind":"BOGUS","done":false}]""", "2026-07-06", 0L),
            ),
        )
        assertFailsWith<BackupError.InvalidPayload> { codec.decode(codec.encode(doc)) }
    }

    @Test
    fun `a day with unparseable cardioJson is rejected`() {
        val doc = document(
            program = listOf(
                ProgramDayBackup(
                    dayId = "A", title = "Day A", emphasisLine = "", cardioJson = "{ not cardio",
                    exercises = listOf(ProgramExerciseBackup(1, "bb_back_squat", isMain = true, targetSets = 4, supersetExerciseId = null, note = "")),
                ),
            ),
        )
        assertFailsWith<BackupError.InvalidPayload> { codec.decode(codec.encode(doc)) }
    }

    // --- duplicate primary keys (would otherwise abort the restore transaction
    // --- with a raw SQLite error instead of a typed one) ------------------------

    @Test
    fun `duplicate program exercise ids are rejected`() {
        val doc = document(
            program = listOf(
                ProgramDayBackup(
                    dayId = "A", title = "Day A", emphasisLine = "",
                    exercises = listOf(
                        ProgramExerciseBackup(1, "bb_back_squat", isMain = true, targetSets = 4, supersetExerciseId = null, note = ""),
                        ProgramExerciseBackup(1, "bb_bench", isMain = false, targetSets = 3, supersetExerciseId = null, note = ""),
                    ),
                ),
            ),
            liveLogs = emptyList(),
            sessions = emptyList(),
        )
        assertFailsWith<BackupError.Inconsistent> { codec.decode(codec.encode(doc)) }
    }

    @Test
    fun `duplicate session ids are rejected`() {
        val session = SessionBackup(id = 7, dayId = "A", dayTitle = "Day A", completedAt = 1L, bodyweightLb = 235)
        val doc = document(sessions = listOf(session, session.copy(completedAt = 2L)))
        assertFailsWith<BackupError.Inconsistent> { codec.decode(codec.encode(doc)) }
    }

    @Test
    fun `duplicate session set ids are rejected`() {
        val set = SessionSetBackup(11, "bb_back_squat", "Barbell Back Squat", "main", 0, "TOP", 235.0, 5, true)
        val doc = document(
            sessions = listOf(
                SessionBackup(
                    id = 7, dayId = "A", dayTitle = "Day A", completedAt = 1L, bodyweightLb = 235,
                    sets = listOf(set, set.copy(setIndex = 1)),
                ),
            ),
        )
        assertFailsWith<BackupError.Inconsistent> { codec.decode(codec.encode(doc)) }
    }

    @Test
    fun `duplicate live log keys are rejected`() {
        val log = LiveLogBackup(null, "A", 1, "main", "[]", "2026-07-06", 0L)
        val doc = document(liveLogs = listOf(log, log.copy(updatedAt = 1L)))
        assertFailsWith<BackupError.Inconsistent> { codec.decode(codec.encode(doc)) }
    }

    // --- numeric and slot sanity -------------------------------------------------

    @Test
    fun `impossible numeric values are rejected`() {
        val goodSet = SessionSetBackup(11, "bb_back_squat", "Barbell Back Squat", "main", 0, "TOP", 235.0, 5, true)
        val goodSession = SessionBackup(id = 7, dayId = "A", dayTitle = "Day A", completedAt = 1L, bodyweightLb = 235, sets = listOf(goodSet))
        val badDocs = listOf(
            document(settings = settings().copy(bodyweightLb = 0)),
            document(settings = settings().copy(age = -1)),
            document(
                program = listOf(
                    ProgramDayBackup(
                        dayId = "A", title = "Day A", emphasisLine = "",
                        exercises = listOf(ProgramExerciseBackup(1, "bb_back_squat", isMain = true, targetSets = 0, supersetExerciseId = null, note = "")),
                    ),
                ),
                liveLogs = emptyList(),
            ),
            document(sessions = listOf(goodSession.copy(bodyweightLb = -5))),
            // 0 is not "unknown" at v5 — unknown is null, and 0 is impossible.
            document(sessions = listOf(goodSession.copy(bodyweightLb = 0))),
            document(sessions = listOf(goodSession.copy(sets = listOf(goodSet.copy(weightLb = -1.0))))),
            document(sessions = listOf(goodSession.copy(sets = listOf(goodSet.copy(reps = -1))))),
            document(sessions = listOf(goodSession.copy(sets = listOf(goodSet.copy(setIndex = -1))))),
        )
        badDocs.forEach { doc ->
            assertFailsWith<BackupError.Inconsistent> { codec.decode(codec.encode(doc)) }
        }
    }

    @Test
    fun `an unknown slot kind is rejected`() {
        val badLog = document(liveLogs = listOf(LiveLogBackup(null, "A", 1, "sideways", "[]", "2026-07-06", 0L)))
        assertFailsWith<BackupError.Inconsistent> { codec.decode(codec.encode(badLog)) }

        val badSet = document(
            sessions = listOf(
                SessionBackup(
                    id = 7, dayId = "A", dayTitle = "Day A", completedAt = 1L, bodyweightLb = 235,
                    sets = listOf(SessionSetBackup(11, "bb_back_squat", "Squat", "sideways", 0, "TOP", 235.0, 5, true)),
                ),
            ),
        )
        assertFailsWith<BackupError.Inconsistent> { codec.decode(codec.encode(badSet)) }
    }

    @Test
    fun `a session with no recorded bodyweight survives a full round trip`() {
        // CSV-imported history has no bodyweight, and a backup carrying that
        // absence must encode, decode and validate cleanly.
        val doc = document(
            sessions = listOf(
                SessionBackup(
                    id = 7, dayId = "A", dayTitle = "Day A", completedAt = 1L, bodyweightLb = null,
                    sets = listOf(SessionSetBackup(11, "bb_back_squat", "Squat", "main", 0, "TOP", 235.0, 5, true)),
                ),
            ),
        )
        assertEquals(doc, codec.decode(codec.encode(doc)))
        assertNull(codec.decode(codec.encode(doc)).toSnapshot().sessions.single().bodyweightLb)
    }

    @Test
    fun `a session set with an unknown kind is rejected`() {
        val doc = document(
            sessions = listOf(
                SessionBackup(
                    id = 7, dayId = "A", dayTitle = "Day A", completedAt = 1L, bodyweightLb = 235,
                    sets = listOf(SessionSetBackup(11, "bb_back_squat", "Squat", "main", 0, "BOGUS", 235.0, 5, true)),
                ),
            ),
        )
        assertFailsWith<BackupError.Inconsistent> { codec.decode(codec.encode(doc)) }
    }

    // --- full-cycle determinism ----------------------------------------------------

    @Test
    fun `export import export is byte-identical`() {
        val snapshot = FullSnapshot(
            profile = LifterProfile(235.0, 40),
            legacyRecipe = V1Recipe(),
            unit = WeightUnit.KG,
            wizardComplete = true,
            suggestedDay = "A",
            plans = listOf(PlanEntity(1, "My plan", "GENERATED", 0, 1_000)),
            restSettings = RestSettings(enabled = false, overrides = mapOf(RestCategory.TOP to 210)),
            customExercises = listOf(
                CustomExerciseEntity(custom.id, custom.name, custom.pattern, custom.equipmentCsv, custom.perHand, custom.goalStartLb),
            ),
            days = listOf(
                ProgramDayEntity(PlanEntity.LEGACY_ID, "A", 0, "Day A", "Squat-focused", null),
                ProgramDayEntity(PlanEntity.LEGACY_ID, "B", 1, "Day B", "Bench-focused", """{"label":"Zone 2","detail":"20-30 min","hard":false}"""),
            ),
            exercises = listOf(
                ProgramExerciseEntity(1, PlanEntity.LEGACY_ID, "A", 0, "bb_back_squat", "RAMP_TOP_BACKOFF", 4, null, "belt"),
                ProgramExerciseEntity(2, PlanEntity.LEGACY_ID, "A", 1, custom.id, "STRAIGHT", 3, "bb_bench", ""),
                ProgramExerciseEntity(3, PlanEntity.LEGACY_ID, "B", 0, "bb_bench", "RAMP_TOP_BACKOFF", 4, null, ""),
            ),
            logs = listOf(
                ExerciseLogEntity(PlanEntity.LEGACY_ID, "A", 1, "main", """[{"weightLb":235.0,"reps":5,"kind":"TOP","done":true}]""", 1_000L),
            ),
            sessions = listOf(WorkoutSessionEntity(7, "A", "Day A", null, 5_000L, 210.0)),
            sessionSets = listOf(SessionSetEntity(11, 7, "bb_back_squat", "Barbell Back Squat", "main", 0, "TOP", 235.0, 5, true)),
        )
        val first = codec.encode(snapshot.toDocument())
        val second = codec.encode(codec.decode(first).toSnapshot().toDocument())
        assertEquals(first, second)
    }

    @Test
    fun `per-set timing survives a full export-import cycle`() {
        val stamped = SessionSetEntity(
            11, 7, "bb_back_squat", "Barbell Back Squat", "main", 0, "TOP", 235.0, 5, true,
            seconds = 0, startedAtMillis = 1_700_000_000_000L, completedAtMillis = 1_700_000_045_000L,
        )
        val snapshot = FullSnapshot(
            profile = LifterProfile(235.0, 40),
            legacyRecipe = V1Recipe(),
            unit = WeightUnit.LB,
            wizardComplete = true,
            suggestedDay = "A",
            plans = listOf(PlanEntity(1, "My plan", "GENERATED", 0, 1_000)),
            restSettings = RestSettings(),
            customExercises = emptyList(),
            days = listOf(ProgramDayEntity(PlanEntity.LEGACY_ID, "A", 0, "Day A", "Squat-focused", null)),
            exercises = listOf(ProgramExerciseEntity(1, PlanEntity.LEGACY_ID, "A", 0, "bb_back_squat", "RAMP_TOP_BACKOFF", 4, null, "")),
            logs = emptyList(),
            sessions = listOf(WorkoutSessionEntity(7, "A", "Day A", null, 5_000L, 210.0)),
            sessionSets = listOf(stamped),
        )

        val restored = codec.decode(codec.encode(snapshot.toDocument())).toSnapshot()

        assertEquals(listOf(stamped), restored.sessionSets)
    }

    // --- rest-timer prefs (schema v3) ---------------------------------------

    private fun restSnapshot(restSettings: RestSettings) = FullSnapshot(
        profile = LifterProfile(235.0, 40),
        legacyRecipe = V1Recipe(),
        unit = WeightUnit.LB,
        wizardComplete = true,
        suggestedDay = "A",
        plans = listOf(PlanEntity(1, "My plan", "GENERATED", 0, 1_000)),
        restSettings = restSettings,
        customExercises = emptyList(),
        days = listOf(ProgramDayEntity(PlanEntity.LEGACY_ID, "A", 0, "Day A", "Squat-focused", null)),
        exercises = listOf(ProgramExerciseEntity(1, PlanEntity.LEGACY_ID, "A", 0, "bb_back_squat", "RAMP_TOP_BACKOFF", 4, null, "")),
        logs = emptyList(),
        sessions = emptyList(),
        sessionSets = emptyList(),
    )

    @Test
    fun `the rest-timer prefs survive a full export-import cycle`() {
        val tuned = RestSettings(
            enabled = false,
            overrides = mapOf(
                RestCategory.RAMP to 45,
                RestCategory.TOP to 240,
                RestCategory.BACKOFF to 105,
                RestCategory.WORK to 75,
                RestCategory.LIGHT to 0,
            ),
        )

        val restored = codec.decode(codec.encode(restSnapshot(tuned).toDocument())).toSnapshot()

        assertEquals(tuned, restored.restSettings)
    }

    @Test
    fun `an unpinned rest bucket round-trips as absent, not as today's default`() {
        // The absence is the setting: RestPolicy supplies the number, so a
        // restored device keeps following defaults shipped in a later update.
        val partly = RestSettings(enabled = true, overrides = mapOf(RestCategory.TOP to 210))

        val restored = codec.decode(codec.encode(restSnapshot(partly).toDocument())).toSnapshot()

        assertEquals(partly, restored.restSettings)
        assertEquals(setOf(RestCategory.TOP), restored.restSettings.overrides.keys)
    }

    @Test
    fun `all keep-screen modes round-trip at the current schema with a legacy boolean projection`() {
        for (mode in KeepScreenOn.entries) {
            val snapshot = restSnapshot(RestSettings()).copy(keepScreenOn = mode)
            val document = codec.decode(codec.encode(snapshot.toDocument()))
            assertEquals(CURRENT_SCHEMA_VERSION, document.schemaVersion)
            assertEquals(mode.name, document.settings.keepScreen)
            assertEquals(mode == KeepScreenOn.DURING_WORKOUTS, document.settings.keepScreenOn)
            assertEquals(mode, document.toSnapshot().keepScreenOn)
        }
    }

    @Test
    fun `one-shot workout helpers survive a full export-import cycle`() {
        val seen = restSnapshot(RestSettings()).copy(
            topSetHelperSeen = true,
            supersetHelperSeen = true,
        )

        val restored = codec.decode(codec.encode(seen.toDocument())).toSnapshot()

        assertTrue(restored.topSetHelperSeen)
        assertTrue(restored.supersetHelperSeen)
    }

    @Test
    fun `theme preference survives a full export-import cycle`() {
        val light = restSnapshot(RestSettings()).copy(themePreference = ThemePreference.LIGHT)

        val restored = codec.decode(codec.encode(light.toDocument())).toSnapshot()

        assertEquals(ThemePreference.LIGHT, restored.themePreference)
    }

    @Test
    fun `a backup without theme defaults to system without a schema bump`() {
        val encoded = codec.encode(restSnapshot(RestSettings()).toDocument())
        val oldShape = encoded.replace(Regex(",?\"theme\":\"SYSTEM\""), "")

        assertEquals(ThemePreference.SYSTEM, codec.decode(oldShape).toSnapshot().themePreference)
    }

    @Test
    fun `an out-of-range rest override is rejected`() {
        val doc = document(settings = settings().copy(restTopSeconds = RestPolicy.MAX_REST_SECONDS + 1))
        assertFailsWith<BackupError.Inconsistent> { codec.decode(codec.encode(doc)) }

        val negative = document(settings = settings().copy(restLightSeconds = -1))
        assertFailsWith<BackupError.Inconsistent> { codec.decode(codec.encode(negative)) }
    }

    @Test
    fun `v14 round trip carries next time choices and Room notes without legacy settings notes`() {
        val prescription = PrescriptionJson.encode(Prescription(PrescribedTarget.Reps(12)))
        val base = restSnapshot(RestSettings())
        val slot = base.exercises.single()
        val snapshot = base.copy(
            exercises = listOf(
                slot.copy(keepToPlan = true),
                slot.copy(id = 2, position = 1, prescriptionJson = prescription, keepToPlan = false),
            ),
            sessions = listOf(WorkoutSessionEntity(7, "A", "Day A", null, 5_000, 210.0, note = "Felt smooth")),
        )
        val encoded = codec.encode(snapshot.toDocument().withoutV16Fields().copy(schemaVersion = 14))
        val decoded = codec.decode(encoded)
        val restored = decoded.toSnapshot()

        assertEquals(14, decoded.schemaVersion)
        assertEquals(listOf(true, false), decoded.plans.single().days.single().exercises.map { it.keepToPlan })
        assertFalse(encoded.contains("sessionNotes"))
        assertEquals(snapshot.exercises, restored.exercises)
        assertEquals(snapshot.sessions, restored.sessions)
    }

    @Test
    fun `v13 restores legacy notes by backup session id and derives prescribed keep choice`() {
        val prescription = PrescriptionJson.encode(Prescription(PrescribedTarget.Reps(12)))
        val base = restSnapshot(RestSettings()).toDocument().withoutV16Fields()
        val plan = base.plans.single()
        val day = plan.days.single()
        val document = base.copy(
            schemaVersion = 13,
            settings = base.settings.copy(sessionNotes = mapOf(7L to "  ${"x".repeat(130)}  ", 8L to "Legacy", 999L to "Orphan")),
            plans = listOf(plan.copy(days = listOf(day.copy(exercises = listOf(
                day.exercises.single().copy(prescriptionJson = prescription, keepToPlan = null),
                day.exercises.single().copy(id = 2, keepToPlan = null),
            ))))),
            sessions = listOf(
                SessionBackup(7, "A", "Day A", completedAt = 5_000, bodyweightLb = 210),
                SessionBackup(8, "A", "Day A", completedAt = 6_000, bodyweightLb = 210, note = "  Own note  "),
            ),
        )
        val encoded = codec.encode(document).replace(",\"keepToPlan\":null", "")
        val restored = codec.decode(encoded).toSnapshot()

        assertEquals(listOf(true, false), restored.exercises.map { it.keepToPlan })
        assertEquals(listOf(7L, 8L), restored.sessions.map { it.id })
        assertEquals(listOf("x".repeat(120), "Legacy"), restored.sessions.map { it.note })
    }

    @Test
    fun `v13 ignores next time choices and session notes`() {
        val base = restSnapshot(RestSettings()).toDocument().withoutV16Fields()
        val plan = base.plans.single()
        val day = plan.days.single()
        val prescription = PrescriptionJson.encode(Prescription(PrescribedTarget.Reps(12)))
        val document = base.copy(
            schemaVersion = 13,
            settings = base.settings.copy(sessionNotes = mapOf(7L to "Legacy")),
            plans = listOf(plan.copy(days = listOf(day.copy(exercises = listOf(
                day.exercises.single().copy(prescriptionJson = prescription, keepToPlan = false),
            ))))),
            sessions = listOf(SessionBackup(7, "A", "Day A", completedAt = 5_000, note = "placeholder")),
        )
        val encoded = codec.encode(document)
        val mistyped = encoded.replace("\"keepToPlan\":false", "\"keepToPlan\":\"unknown\"")
            .replace("\"note\":\"placeholder\"", "\"note\":false")
        for (text in listOf(encoded, mistyped)) {
            val restored = codec.decode(text).toSnapshot()
            assertTrue(restored.exercises.single().keepToPlan)
            assertEquals("Legacy", restored.sessions.single().note)
        }
    }
}
