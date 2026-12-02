package cloud.trotter.log.strength.diag

import android.app.Application
import android.content.Context
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.viewModelScope
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import cloud.trotter.log.strength.data.BackupRepository
import cloud.trotter.log.strength.data.ExerciseSwapResult
import cloud.trotter.log.strength.data.PlanRepository
import cloud.trotter.log.strength.data.RunWriteResult
import cloud.trotter.log.strength.data.TrackEdit
import cloud.trotter.log.strength.data.TrackerRepository
import cloud.trotter.log.strength.data.db.StrengthDatabase
import cloud.trotter.log.strength.data.db.entity.CustomExerciseEntity
import cloud.trotter.log.strength.data.db.entity.Slot
import cloud.trotter.log.strength.data.prefs.CardioRunPrefs
import cloud.trotter.log.strength.data.prefs.RestoreJournal
import cloud.trotter.log.strength.data.prefs.SettingsStore
import cloud.trotter.log.strength.data.serialization.SetJson
import cloud.trotter.log.strength.domain.diag.DiagLog
import cloud.trotter.log.strength.domain.model.MovementPattern
import cloud.trotter.log.strength.domain.model.PrescribedTarget
import cloud.trotter.log.strength.domain.model.Prescription
import cloud.trotter.log.strength.domain.model.ProgramExercise
import cloud.trotter.log.strength.domain.planner.SetupAnswers
import cloud.trotter.log.strength.domain.progression.LiftGoal
import cloud.trotter.log.strength.domain.standards.PhoneRest
import cloud.trotter.log.strength.domain.units.WeightUnit
import cloud.trotter.log.strength.rest.NoOpRestRuntime
import cloud.trotter.log.strength.rest.PhoneRestController
import cloud.trotter.log.strength.sync.WearSyncStore
import cloud.trotter.log.strength.time.CivilTime
import cloud.trotter.log.strength.time.CivilTimeSource
import cloud.trotter.log.strength.transfer.backup.BackupError
import cloud.trotter.log.strength.transfer.backup.BackupService
import cloud.trotter.log.strength.transfer.csv.CsvHistoryService
import cloud.trotter.log.strength.transfer.csv.CsvImportError
import cloud.trotter.log.strength.transfer.health.ExternalWorkout
import cloud.trotter.log.strength.transfer.health.HealthConnectReader
import cloud.trotter.log.strength.transfer.health.SessionPublisher
import cloud.trotter.log.strength.ui.log.LogViewModel
import cloud.trotter.log.strength.ui.log.share.ShareCardService
import cloud.trotter.log.strength.ui.wizard.DeviceWeightUnitProvider
import cloud.trotter.log.strength.ui.wizard.PlanPreviewUi
import cloud.trotter.log.strength.ui.wizard.SetupDraft
import cloud.trotter.log.strength.ui.wizard.SetupDraftJson
import cloud.trotter.log.strength.ui.wizard.SetupFlowViewModel
import cloud.trotter.log.strength.ui.wizard.SetupStep
import java.io.ByteArrayOutputStream
import java.time.Instant
import java.time.ZoneOffset
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
class FeatureDiagnosticsTest {
    @get:Rule val files = TemporaryFolder()
    private val dispatcher = StandardTestDispatcher()
    private lateinit var context: Context
    private lateinit var db: StrengthDatabase
    private lateinit var storeScope: CoroutineScope
    private lateinit var settings: SettingsStore
    private lateinit var cardioPrefs: CardioRunPrefs
    private lateinit var journal: RestoreJournal

    @Before fun setUp() {
        Dispatchers.setMain(dispatcher)
        context = ApplicationProvider.getApplicationContext()
        java.io.File(context.noBackupFilesDir, "diag").deleteRecursively()
        db = Room.inMemoryDatabaseBuilder(context, StrengthDatabase::class.java)
            .allowMainThreadQueries().setQueryCoroutineContext(dispatcher).build()
        storeScope = CoroutineScope(dispatcher + Job())
        settings = SettingsStore(PreferenceDataStoreFactory.create(scope = storeScope) {
            files.newFile("settings.preferences_pb")
        })
        cardioPrefs = CardioRunPrefs(PreferenceDataStoreFactory.create(scope = storeScope) {
            files.newFile("cardio.preferences_pb")
        })
        journal = RestoreJournal(PreferenceDataStoreFactory.create(scope = storeScope) {
            files.newFile("journal.preferences_pb")
        }, settings, cardioPrefs)
    }

    @After fun tearDown() {
        storeScope.cancel()
        db.close()
        Dispatchers.resetMain()
    }

    private fun repository(diag: DiagLog): TrackerRepository = TrackerRepository(
        db, db.programDao(), db.sessionDao(), db.customExerciseDao(), settings,
        plans = PlanRepository(db, settings, diag = diag), diag = diag,
    )

    private suspend fun seed(repo: TrackerRepository): Pair<Long, String> {
        settings.setPlanSettingsFixupDone()
        settings.setOnTodayFixupDone()
        val id = repo.plans.createPlannedPlan("sentinel-plan", SetupAnswers(goal = LiftGoal.STRENGTH))
        repo.plans.publishPlannedPlan(id)
        repo.renameDay(id, "A", "sentinel-day")
        repo.ensureSeeded(id, "A")
        return id to requireNotNull(db.programDao().day(id, "A")).nextRunId
    }

    @Test fun exportedReportOmitsSentinelsAcrossFeatureDecisionsAndFailures() = runTest(dispatcher) {
        val log = FileDiagLog(context, backgroundScope)
        val afterCommit = object : DiagLog {
            override fun log(kind: String, vararg fields: Pair<String, Any?>) {
                assertFalse("Diagnostic emitted during Room transaction: $kind", db.inTransaction())
                log.log(kind, *fields)
            }
            override fun error(where: String, error: Throwable) {
                assertFalse(db.inTransaction())
                log.error(where, error)
            }
        }
        val repo = repository(afterCommit)
        val (planId, runId) = seed(repo)
        val customId = "custom_00000000-0000-4000-8000-000000000001"
        db.customExerciseDao().upsert(CustomExerciseEntity(customId, "sentinel-custom", MovementPattern.SQUAT_BILATERAL.name, "BARBELL", false, 50.0))
        repo.addExercise("A", ProgramExercise(customId, note = "sentinel-exercise-note",
            prescription = Prescription(PrescribedTarget.LoadReps(50.0, 5))), planId)
        val slots = db.programDao().exercisesForDay(planId, "A")
        val main = slots.first()
        val other = slots.first { it.id != main.id && it.exerciseId != customId }
        val custom = slots.single { it.exerciseId == customId }
        repo.setExerciseNote(main.id, "sentinel-exercise-note")
        assertTrue(repo.applyToRun(runId, planId, "A", listOf(
            TrackEdit(main.id, Slot.MAIN) { rows -> rows.map { it.copy(done = true, rir = 2) } },
            TrackEdit(custom.id, Slot.MAIN) { rows -> rows.map { it.copy(done = true) } },
        ), source = "phone") is RunWriteResult.InRun)
        val replacement = if (other.exerciseId == "bb_bench") "bb_back_squat" else "bb_bench"
        assertEquals(ExerciseSwapResult.CHANGED,
            repo.applyExerciseSwap(planId, "A", other.id, replacement, runId, allowChange = true))
        assertTrue(repo.skipLift(planId, "A", other.id, Slot.MAIN, replacement, other.supersetExerciseId) is RunWriteResult.InRun)
        val finished = requireNotNull(repo.finishRunCapturing(runId))
        repo.history.setSessionNote(finished.sessionId, "sentinel-session-note")
        settings.enableAutoBackup("content://sentinel-tree/private", "sentinel-folder")
        val rest = PhoneRestController(settings, NoOpRestRuntime, log)
        rest.locked { start(PhoneRest(60_000, 60, "sentinel-next-set")) }
        rest.skip()

        val backup = BackupService(BackupRepository(db, settings, repo.plans, repo.history,
            cardioRunPrefs = cardioPrefs), journal, diag = log)
        val handle = SavedStateHandle(mapOf(
            "setup_initialized" to true, "setup_first_run" to false,
            "setup_draft" to SetupDraftJson.encode(SetupDraft(step = SetupStep.PLAN)),
        ))
        val setup = SetupFlowViewModel(repo.plans, handle, context, backup, backgroundScope,
            DeviceWeightUnitProvider { WeightUnit.LB }, settings, log)
        val setupCollection = setup.viewModelScope.launch { setup.uiState.collect {} }
        try {
            advanceUntilIdle()
            assertTrue(setup.uiState.value.plan is PlanPreviewUi.Ready)
            setup.onNext()
            advanceUntilIdle()
            assertTrue(settings.wizardCompleteFlow.first())
        } finally {
            setupCollection.cancel()
            setup.viewModelScope.cancel()
        }

        val document = backup.export()
        assertTrue(document.contains("sentinel-session-note"))
        backup.import(document)
        settings.enableAutoBackup("content://sentinel-tree/private", "sentinel-folder")
        expectFailure<BackupError>(log) { backup.import("{\"sentinel-backup-payload\":") }
        val csv = CsvHistoryService(repo.history, repo.catalog, log)
        val text = "Date,Workout Name,Exercise Name,Weight,Weight Unit,Reps\n" +
            "2026-07-01 08:00:00,sentinel-workout,sentinel-csv-exercise,100,lb,8\n"
        val preview = csv.preview(text.byteInputStream())
        assertEquals(1, preview.unmatchedNames.size)
        expectFailure<CsvImportError.MissingApproval>(log) { csv.commit(preview) }
        csv.commit(preview, mapOf("sentinel-csv-exercise" to MovementPattern.SQUAT_BILATERAL))
        expectFailure<CsvImportError.MalformedRow>(log) {
            csv.preview(text.replace(",100,lb,", ",sentinel-malformed-cell,lb,").byteInputStream())
        }
        csv.exportTo(ByteArrayOutputStream())

        val health = object : HealthConnectReader() {
            override fun isAvailable() = true
            override fun availabilityForReport() = true
            override suspend fun grantedPermissionCountForReport() = 1
            override suspend fun externalWorkouts() = listOf(ExternalWorkout(
                "sentinel-external-title", 1_000, 61_000, "sentinel.external.package",
            ))
        }
        val civilTime = object : CivilTimeSource {
            override val civilTime = flowOf(CivilTime.now(Instant.parse("2026-12-02T12:00:00Z"), ZoneOffset.UTC))
            override fun refresh() = Unit
        }
        val history = LogViewModel(repo.history, health, SessionPublisher.NoOp,
            ShareCardService(context, repo.history, settings), SavedStateHandle(), civilTime,
            settings, repo.plans, repo.catalog, repo, log)
        try {
            history.refreshHealth()
            advanceUntilIdle()
            val snapshot = DiagSnapshot(context, settings, repo.plans, db, DiagDatabase(db), health,
                WearSyncStore(DiagPreferences(), entropy = { 0L }), log)
            val exported = log.export(snapshot.header()).readText()
            assertTrue(exported.startsWith("# snapshot\n"))
            assertFalse(exported.contains("sentinel"))
            assertFalse(exported.contains("content://"))
            listOf("set_write", "swap", "skip", "run_finish", "progression", "setup_preview", "setup_finish",
                "backup_export", "backup_import", "csv_preview", "csv_commit").forEach { kind ->
                assertTrue("Missing $kind", exported.lineSequence().any { " $kind " in it })
            }
            assertTrue(exported.contains("source=phone"))
            assertTrue(exported.contains("ex=$customId"))
            assertTrue(exported.contains("error=MalformedRow line=2"))
            assertTrue(exported.contains("error=MissingApproval"))
        } finally {
            history.viewModelScope.cancel()
        }
    }

    @Test fun failedFinishEmitsNoDecisionsAndRetryEmitsOnlyAfterCommit() = runTest(dispatcher) {
        val emitted = mutableListOf<String>()
        val repo = repository(DiagLog { kind, _ ->
            assertFalse(db.inTransaction())
            emitted += kind
        })
        val (planId, runId) = seed(repo)
        val slot = db.programDao().exercisesForDay(planId, "A").first()
        repo.applyToRun(runId, planId, "A", listOf(
            TrackEdit(slot.id, Slot.MAIN) { rows -> rows.map { it.copy(done = true) } },
        ))
        emitted.clear()
        db.openHelper.writableDatabase.execSQL(
            "CREATE TRIGGER refuse_finish BEFORE DELETE ON workout_run BEGIN SELECT RAISE(ABORT, 'finish refused'); END",
        )
        try {
            repo.finishRunCapturing(runId)
            throw AssertionError("Expected Finish to roll back")
        } catch (_: android.database.sqlite.SQLiteException) {
            assertTrue(emitted.isEmpty())
            assertNull(repo.sessionByRunId(runId))
            assertEquals(runId, db.runDao().openRun()?.id)
        }
        db.openHelper.writableDatabase.execSQL("DROP TRIGGER refuse_finish")
        assertNotNull(repo.finishRunCapturing(runId))
        assertTrue("run_finish" in emitted)
        assertTrue("progression" in emitted)
    }

    @Test fun nestedSwapWaitsForTheOuterTransactionToCommit() = runTest(dispatcher) {
        val recording = RecordingDiagLog()
        val repo = repository(object : DiagLog {
            override fun log(kind: String, vararg fields: Pair<String, Any?>) {
                assertFalse(db.inTransaction())
                recording.log(kind, *fields)
            }
        })
        val (planId, _) = seed(repo)
        val slot = db.programDao().exercisesForDay(planId, "A").first()
        val partner = if (slot.exerciseId == "bb_bench") "bb_back_squat" else "bb_bench"
        repo.setSupersetPartner("A", slot.id, partner)
        repo.startRun(planId, "A")
        recording.events.clear()
        db.openHelper.writableDatabase.execSQL(
            "CREATE TRIGGER refuse_drop BEFORE UPDATE ON run_track WHEN NEW.slot = '${Slot.MAIN}' AND NEW.dropped = 1 " +
                "BEGIN SELECT RAISE(ABORT, 'drop refused'); END",
        )
        try {
            repo.dropSupersetHalf(planId, "A", slot.id, Slot.SS, slot.exerciseId, partner)
            throw AssertionError("Expected the outer drop transaction to roll back")
        } catch (_: android.database.sqlite.SQLiteException) {
            assertTrue(recording.events.isEmpty())
        }
        db.openHelper.writableDatabase.execSQL("DROP TRIGGER refuse_drop")
        assertTrue(repo.dropSupersetHalf(planId, "A", slot.id, Slot.SS, slot.exerciseId, partner) is RunWriteResult.InRun)
        assertEquals(1, recording.events.count { it.kind == "swap_in_run" })
        assertEquals(1, recording.events.count { it.kind == "drop_superset_half" })
    }

    @Test fun setWritesIncludeOnlyChangedAndRemovedSets() = runTest(dispatcher) {
        val recording = RecordingDiagLog()
        val repo = repository(recording)
        val (planId, runId) = seed(repo)
        repo.startRun(planId, "A")
        val slot = db.programDao().exercisesForDay(planId, "A").first()
        val original = SetJson.decodeSets(db.runDao().tracks(runId).first {
            it.programExerciseId == slot.id && it.slot == Slot.MAIN
        }.setsJson)
        recording.events.clear()
        repo.applyToRun(runId, planId, "A", listOf(
            TrackEdit(slot.id, Slot.MAIN) { rows -> rows.mapIndexed { index, row ->
                if (index == 0) row.copy(reps = row.reps + 1) else row
            } },
        ), source = "watch")
        val changed = recording.events.single { it.kind == "set_write" }.fields
        assertEquals(0, changed["idx"])
        assertEquals(original.first().reps + 1, changed["reps"])
        assertEquals(original.first().weightLb, changed["w_lb"])
        assertEquals("watch", changed["source"])
        recording.events.clear()
        repo.applyToRun(runId, planId, "A", listOf(TrackEdit(slot.id, Slot.MAIN) { it }))
        assertTrue(recording.events.isEmpty())
        repo.applyToRun(runId, planId, "A", listOf(TrackEdit(slot.id, Slot.MAIN) { it.dropLast(1) }))
        val removed = recording.events.single { it.kind == "set_write" }.fields
        assertEquals(true, removed["removed"])
        assertEquals(original.lastIndex, removed["idx"])
    }

    private suspend inline fun <reified T : Exception> expectFailure(log: DiagLog, block: () -> Unit) {
        try {
            block()
            throw AssertionError("Expected ${T::class.java.simpleName}")
        } catch (e: Exception) {
            assertTrue("Unexpected ${e.javaClass.simpleName}", e is T)
            log.error("report.transfer", e)
        }
    }
}
