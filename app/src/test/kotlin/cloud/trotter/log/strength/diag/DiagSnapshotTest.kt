package cloud.trotter.log.strength.diag

import android.app.Application
import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import cloud.trotter.log.strength.data.PlanRepository
import cloud.trotter.log.strength.data.db.StrengthDatabase
import cloud.trotter.log.strength.data.db.entity.PlanEntity
import cloud.trotter.log.strength.data.prefs.SettingsStore
import cloud.trotter.log.strength.sync.WearSyncStore
import cloud.trotter.log.strength.transfer.health.HealthConnectReader
import java.io.File
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.delay
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
class DiagSnapshotTest {
    @Test fun failedFieldsAndTimeoutsRenderUnavailableAndExportStillSucceeds() = runTest {
        val context = ApplicationProvider.getApplicationContext<Context>()
        File(context.noBackupFilesDir, "diag").deleteRecursively()
        val header = SnapshotHeader()
        header.field("failed") { error("sentinel-failure-message") }
        header.field("timeout") { delay(2_001); true }
        header.field("next") { 42 }
        header.field("entity") { object { override fun toString(): String = error("sentinel-entity") } }
        val files = FileDiagLog(context, backgroundScope)
        files.log("event")
        val text = files.export(header.render()).readText()
        assertTrue(text.startsWith("# snapshot\nfailed=unavailable\ntimeout=unavailable\nnext=42\nentity=unavailable\n"))
        assertTrue(text.contains(" event"))
        assertFalse(text.contains("sentinel"))
    }

    @Test fun snapshotReadsTypedFieldsAndOmitsNamesFoldersAndUris() = runTest {
        val context = ApplicationProvider.getApplicationContext<Context>()
        File(context.noBackupFilesDir, "diag").deleteRecursively()
        val db = Room.inMemoryDatabaseBuilder(context, StrengthDatabase::class.java).allowMainThreadQueries().build()
        try {
            val settings = SettingsStore(DiagPreferences())
            val id = db.planDao().insertPlan(PlanEntity(0, "sentinel-plan-name", "AUTHORED", 0, 0))
            settings.setSelectedPlanId(id)
            settings.setWizardComplete(true)
            settings.enableAutoBackup("content://sentinel-uri/private", "sentinel-folder-name")
            settings.recordAutoBackupSuccess(1234)
            val health = object : HealthConnectReader() {
                override fun availabilityForReport(): Boolean = error("sentinel-provider-message")
                override suspend fun grantedPermissionCountForReport(): Int = 2
            }
            val wear = WearSyncStore(DiagPreferences(), entropy = { 0L })
            wear.recordProcessedEdit(44)
            wear.recordProcessedEdit(33)
            wear.nextStamp()
            val files = FileDiagLog(context, backgroundScope)
            val snapshot = DiagSnapshot(context, settings, PlanRepository(db, settings), db,
                DiagDatabase(db), health, wear, files)
            val text = files.export(snapshot.header()).readText()
            val fields = text.lineSequence().filter { '=' in it }.associate {
                it.substringBefore('=') to it.substringAfter('=')
            }
            assertEquals("AUTHORED", fields["plan_origin"])
            assertEquals("STRENGTH", fields["plan_goal_kind"])
            assertEquals("0", fields["plan_day_count"])
            assertEquals("true", fields["wizard_complete"])
            assertEquals("true", fields["auto_backup_enabled"])
            assertEquals("1234", fields["auto_backup_last_success_at"])
            assertEquals("1", fields["db_rows.plan"])
            assertEquals("unavailable", fields["health_connect_available"])
            assertEquals("2", fields["health_connect_granted_permission_count"])
            assertEquals("33", fields["wear_last_processed_edit"])
            assertEquals("1", fields["wear_snapshot_revision"])
            assertEquals("0", fields["dropped_lines"])
            assertTrue(fields.keys.any { it.startsWith("permission.android.permission.") })
            assertFalse(text.contains("sentinel"))
            assertFalse(text.contains("content://"))
        } finally {
            db.close()
        }
    }
}
