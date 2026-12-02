package cloud.trotter.log.strength.diag

import android.app.ActivityManager
import android.app.AlarmManager
import android.app.usage.UsageStatsManager
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import android.os.PowerManager
import androidx.core.app.NotificationManagerCompat
import cloud.trotter.log.strength.BuildConfig
import cloud.trotter.log.strength.data.PlanRepository
import cloud.trotter.log.strength.data.db.StrengthDatabase
import cloud.trotter.log.strength.data.db.entity.PlanOrigin
import cloud.trotter.log.strength.data.prefs.SettingsStore
import cloud.trotter.log.strength.data.serialization.PlanGoalJson
import cloud.trotter.log.strength.data.serialization.SetupRecipeJson
import cloud.trotter.log.strength.data.serialization.planSettings
import cloud.trotter.log.strength.domain.model.PlanGoal
import cloud.trotter.log.strength.domain.progression.Progression
import cloud.trotter.log.strength.sync.WearSyncStore
import cloud.trotter.log.strength.transfer.health.HealthConnectReader
import com.google.android.gms.wearable.Wearable
import dagger.hilt.android.qualifiers.ApplicationContext
import java.time.ZoneId
import javax.inject.Inject
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.tasks.await
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

class DiagSnapshot @Inject constructor(
    @ApplicationContext private val context: Context,
    private val settings: SettingsStore,
    private val plans: PlanRepository,
    private val db: StrengthDatabase,
    private val database: DiagDatabase,
    private val health: HealthConnectReader,
    private val wear: WearSyncStore,
    private val log: FileDiagLog,
) {
    suspend fun header(): String = withContext(Dispatchers.IO) {
        val header = SnapshotHeader()
        header.field("app_version_name") { BuildConfig.VERSION_NAME }
        header.field("app_version_code") { BuildConfig.VERSION_CODE }
        header.field("manufacturer") { Build.MANUFACTURER }
        header.field("model") { Build.MODEL }
        header.field("android_sdk") { Build.VERSION.SDK_INT }
        header.field("android_release") { Build.VERSION.RELEASE }
        header.field("locale") { context.resources.configuration.locales[0].toLanguageTag() }
        header.field("font_scale") { context.resources.configuration.fontScale }
        header.field("screen_width_dp") { context.resources.configuration.screenWidthDp }
        header.field("time_zone") { ZoneId.systemDefault().id }
        header.field("weight_unit") { settings.unitFlow.first() }
        header.field("distance_unit") { settings.distanceUnitFlow.first() }
        header.field("wizard_complete") { settings.wizardCompleteFlow.first() }
        header.field("plan_origin") { selectedPlan()?.origin?.let(PlanOrigin::valueOf) }
        header.field("plan_goal_kind") {
            selectedPlan()?.let { plan ->
                when (PlanGoalJson.decode(plan.goalJson)) {
                    is PlanGoal.Timed -> "timed"
                    is PlanGoal.Shuttle -> "shuttle"
                    is PlanGoal.Sprint -> "sprint"
                    null -> if (plan.testGoalJson != null) "test" else plan.planSettings.defaultsFor.name
                }
            }
        }
        header.field("plan_day_count") {
            plans.selectedPlanIdFlow.first()?.let { db.programDao().daysForPlan(it).size }
        }
        header.field("plan_older_adult") {
            selectedPlan()?.let { plan ->
                plan.recipeJson?.let(SetupRecipeJson::olderAdult)
                    ?: (settings.lifterProfileFlow.first().age?.let { it >= Progression.OLDER_ADULT_AGE } == true)
            }
        }
        header.field("auto_backup_enabled") { settings.autoBackupSettingsFlow.first().enabled }
        header.field("auto_backup_last_success_at") { settings.autoBackupSettingsFlow.first().lastSuccessAtMillis }
        header.field("auto_backup_failed") { settings.autoBackupSettingsFlow.first().lastAttemptFailed }
        header.field("auto_backup_permission_lost") { settings.autoBackupSettingsFlow.first().permissionLost }
        val tables = runCatching { withTimeoutOrNull(2_000) { database.tables() } }.getOrNull()
        if (tables == null) header.field("db_rows") { error("Unavailable tables") }
        else tables.forEach { table -> header.field("db_rows.$table") { database.rowCount(table) } }
        header.field("db_version") { database.version() }
        val permissions = runCatching {
            withTimeoutOrNull(2_000) {
                @Suppress("DEPRECATION")
                context.packageManager.getPackageInfo(context.packageName, PackageManager.GET_PERMISSIONS)
                    .requestedPermissions.orEmpty().sorted()
            }
        }.getOrNull()
        if (permissions == null) header.field("permissions") { error("Unavailable permissions") }
        else permissions.forEach { permission ->
            header.field("permission.$permission") {
                context.checkSelfPermission(permission) == PackageManager.PERMISSION_GRANTED
            }
        }
        header.field("notifications_enabled") { NotificationManagerCompat.from(context).areNotificationsEnabled() }
        if (Build.VERSION.SDK_INT >= 31) header.field("can_schedule_exact_alarms") {
            context.getSystemService(AlarmManager::class.java).canScheduleExactAlarms()
        }
        header.field("ignoring_battery_optimizations") {
            context.getSystemService(PowerManager::class.java).isIgnoringBatteryOptimizations(context.packageName)
        }
        if (Build.VERSION.SDK_INT >= 28) {
            header.field("background_restricted") {
                context.getSystemService(ActivityManager::class.java).isBackgroundRestricted
            }
            header.field("standby_bucket") { context.getSystemService(UsageStatsManager::class.java).appStandbyBucket }
        }
        header.field("health_connect_available") { health.availabilityForReport() }
        header.field("health_connect_granted_permission_count") { health.grantedPermissionCountForReport() }
        header.field("wear_connected_node_count") { Wearable.getNodeClient(context).connectedNodes.await().size }
        header.field("wear_last_processed_edit") { wear.processedEditsFlow.first().maxOrNull() ?: 0L }
        header.field("wear_snapshot_revision") { wear.snapshotRevision() }
        header.field("dropped_lines") { log.droppedLineCount }
        header.render()
    }

    private suspend fun selectedPlan() = plans.selectedPlanIdFlow.first()?.let { db.planDao().plan(it) }
}

internal class SnapshotHeader {
    private val fields = mutableListOf<Pair<String, String>>()

    suspend fun field(key: String, read: suspend () -> Any?) {
        val value = runCatching {
            withTimeoutOrNull(2_000) {
                when (val raw = read()) {
                    null -> "none"
                    is String -> sanitizeDiagnosticText(raw)
                    is Enum<*> -> raw.name
                    is Boolean, is Byte, is Short, is Int, is Long, is Float, is Double -> raw.toString()
                    else -> "unavailable"
                }
            }
        }.getOrNull() ?: "unavailable"
        fields += key to value
    }

    fun render(): String = "# snapshot\n" + fields.joinToString("\n", postfix = "\n") { (key, value) -> "$key=$value" }
}
