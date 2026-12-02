package cloud.trotter.log.strength.diag

import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.emptyPreferences
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import cloud.trotter.log.strength.data.prefs.SettingsStore
import cloud.trotter.log.strength.domain.units.WeightUnit
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class DiagSettingsTest {
    @Test fun firstSnapshotAndPrivatePreferencesAreSkippedAndAllowedChangesLog() = runTest {
        val preferences = DiagPreferences()
        val settings = SettingsStore(preferences)
        settings.setUnit(WeightUnit.LB)
        val log = RecordingDiagLog()
        backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) {
            settings.loggedChanges().collect { logSettingsChanges(log, it) }
        }
        assertTrue(log.events.isEmpty())
        preferences.edit { it[stringPreferencesKey("session_notes")] = "sentinel-note" }
        assertTrue(log.events.isEmpty())
        settings.setUnit(WeightUnit.KG)
        assertEquals(RecordingDiagLog.Event("setting", mapOf("key" to "weight_unit", "value" to "KG")),
            log.events.single())
        preferences.edit { it[stringPreferencesKey("weight_unit")] = "sentinel-invalid-enum" }
        assertEquals("unset", log.events.last().fields["value"])
        assertFalse(log.events.toString().contains("sentinel"))
    }

    @Test fun moreThanTenChangesProduceOneReplacementLine() = runTest {
        val preferences = DiagPreferences()
        val settings = SettingsStore(preferences)
        val log = RecordingDiagLog()
        backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) {
            settings.loggedChanges().collect { logSettingsChanges(log, it) }
        }
        preferences.edit { prefs ->
            listOf("wizard_complete", "gps_distance", "warm_up", "cool_down", "save_route",
                "rest_timer_enabled", "keep_screen_on", "top_set_helper_seen", "superset_helper_seen",
                "auto_backup_enabled").forEach { prefs[booleanPreferencesKey(it)] = true }
            prefs[intPreferencesKey("rest_ramp_seconds")] = 90
        }
        assertEquals(RecordingDiagLog.Event("settings_replaced", mapOf("n" to 11)), log.events.single())
    }

    @Test fun privateAndTransportKeysNeverProduceChanges() = runTest {
        val preferences = DiagPreferences()
        val settings = SettingsStore(preferences)
        val changes = mutableListOf<List<Pair<String, Any>>>()
        backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) {
            settings.loggedChanges().collect { changes += it }
        }
        preferences.edit { prefs ->
            listOf("session_notes", "workout_record", "auto_backup_tree_uri", "auto_backup_folder_name",
                "phone_rest_next", "session_started_date", "suggested_day", "warm_up_closed_run",
                "cool_down_closed_run").forEach { prefs[stringPreferencesKey(it)] = "sentinel-$it" }
            listOf("age", "phone_rest_total").forEach { prefs[intPreferencesKey(it)] = 42 }
            prefs[booleanPreferencesKey("phone_rest_timer_enabled")] = false
        }
        assertTrue(changes.isEmpty())
    }
}

internal class DiagPreferences : DataStore<Preferences> {
    private val preferences = MutableStateFlow(emptyPreferences())
    override val data = preferences
    override suspend fun updateData(transform: suspend (Preferences) -> Preferences): Preferences =
        transform(preferences.value).also { preferences.value = it }
}
