package cloud.trotter.log.strength.data.prefs

import cloud.trotter.log.strength.domain.theme.KeepScreenOn
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.longPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.core.stringSetPreferencesKey
import cloud.trotter.log.strength.data.LifterProfile
import cloud.trotter.log.strength.data.serialization.V1Recipe
import cloud.trotter.log.strength.data.serialization.V1Anchors
import cloud.trotter.log.strength.data.serialization.V1Deadlift
import cloud.trotter.log.strength.data.serialization.V1Split
import cloud.trotter.log.strength.domain.model.CardioMode
import cloud.trotter.log.strength.domain.model.Equipment
import cloud.trotter.log.strength.domain.standards.RestCategory
import cloud.trotter.log.strength.domain.standards.RestPolicy
import cloud.trotter.log.strength.domain.standards.RestSettings
import cloud.trotter.log.strength.domain.standards.PhoneRest
import cloud.trotter.log.strength.domain.progression.EffortScale
import cloud.trotter.log.strength.domain.theme.ThemePreference
import cloud.trotter.log.strength.domain.units.WeightUnit
import cloud.trotter.log.strength.domain.units.DistanceUnit
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.flow
import kotlinx.serialization.builtins.MapSerializer
import kotlinx.serialization.builtins.serializer
import kotlinx.serialization.json.Json

/**
 * Global app preferences, plus legacy plan settings retained until the one-shot
 * plan-settings fixup moves them to Room. Bodyweight and age share one source of truth through [lifterProfileFlow].
 *
 * Profile numbers stay null when absent; other unknown or missing preferences use their defaults.
 */
class SettingsStore(private val dataStore: DataStore<Preferences>) {

    private object Keys {
        val BODYWEIGHT = intPreferencesKey("bodyweight")
        val BODYWEIGHT_TENTHS_LB = longPreferencesKey("bodyweight_tenths_lb")
        val AGE = intPreferencesKey("age")
        /** Retired in 6c; removed on every profile write. */
        val LEVEL = stringPreferencesKey("level")
        // Pre-plan storage, read only by the plan-settings fixup.
        val EMPHASIS = stringPreferencesKey("emphasis")

        val CARDIO_MODE = stringPreferencesKey("cardio_mode")
        val CARDIO_PLACEMENT = stringPreferencesKey("cardio_placement")
        val FIVE_K = booleanPreferencesKey("five_k")

        val DAYS_PER_WEEK = intPreferencesKey("days_per_week")
        val SPLIT = stringPreferencesKey("split")
        val ANCHOR_SCHEME = stringPreferencesKey("anchor_scheme")
        val DEADLIFT_VARIANT = stringPreferencesKey("deadlift_variant")
        val EQUIPMENT = stringSetPreferencesKey("equipment")

        val SUGGESTED_DAY = stringPreferencesKey("suggested_day")
        val ON_TODAY_FIXUP_DONE = booleanPreferencesKey("on_today_fixup_done")
        val PLAN_SETTINGS_FIXUP_DONE = booleanPreferencesKey("plan_settings_fixup_done")
        val SELECTED_PLAN_ID = longPreferencesKey("selected_plan_id")
        val WIZARD_COMPLETE = booleanPreferencesKey("wizard_complete")
        val WEIGHT_UNIT = stringPreferencesKey("weight_unit")
        val DISTANCE_UNIT = stringPreferencesKey("distance_unit")
        val GPS_DISTANCE = booleanPreferencesKey("gps_distance")
        val WARM_UP = booleanPreferencesKey("warm_up")
        val COOL_DOWN = booleanPreferencesKey("cool_down")
        val WARM_UP_CLOSED_RUN = stringPreferencesKey("warm_up_closed_run")
        val COOL_DOWN_CLOSED_RUN = stringPreferencesKey("cool_down_closed_run")
        val SAVE_ROUTE = booleanPreferencesKey("save_route")
        val SESSION_STARTED_AT = longPreferencesKey("session_started_at")
        val SESSION_STARTED_DATE = stringPreferencesKey("session_started_date")
        val SESSION_STARTED_PLAN_ID = longPreferencesKey("session_started_plan_id")

        /** Set once the one-shot reps→seconds fixup for entries reclassified TIMED
         *  has run. Its presence is what makes the fixup one-shot — it never runs
         *  a second time. */
        val LEGACY_TIMED_FIXUP_DONE = booleanPreferencesKey("legacy_timed_fixup_done")

        /** Rest-timer prefs. The master gate defaults ON when absent;
         *  each per-category override is absent-means-default (RestPolicy
         *  owns the numbers, so we never pre-write a default and can't drift
         *  from it). Carried by backup schema v3 and later, absences and all
         *  (see [restore]). */
        val REST_TIMER_ENABLED = booleanPreferencesKey("rest_timer_enabled")
        val REST_RAMP_SECONDS = intPreferencesKey("rest_ramp_seconds")
        val REST_TOP_SECONDS = intPreferencesKey("rest_top_seconds")
        val REST_BACKOFF_SECONDS = intPreferencesKey("rest_backoff_seconds")
        val REST_WORK_SECONDS = intPreferencesKey("rest_work_seconds")
        val REST_LIGHT_SECONDS = intPreferencesKey("rest_light_seconds")
        val PHONE_REST_TIMER_ENABLED = booleanPreferencesKey("phone_rest_timer_enabled")
        val WORKOUT_RECORD = stringPreferencesKey("workout_record")
        val PHONE_REST_DEADLINE = longPreferencesKey("phone_rest_deadline")
        val PHONE_REST_TOTAL = intPreferencesKey("phone_rest_total")
        val PHONE_REST_NEXT = stringPreferencesKey("phone_rest_next")
        val PHONE_REST_NOTIFICATION_ASKED = booleanPreferencesKey("phone_rest_notification_asked")

        /** Set once the one-shot Health Connect backfill has published the
         *  history that predates the grant. Its presence is what makes the offer
         *  one-shot — it never shows again. */
        val HEALTH_BACKFILL_DONE = booleanPreferencesKey("health_backfill_done")

        /** Legacy boolean fallback through [KeepScreenOn.fromLegacy] when KEEP_SCREEN is absent or unknown. */
        val KEEP_SCREEN_ON = booleanPreferencesKey("keep_screen_on")
        /** A [KeepScreenOn] name; absent or unknown names fall back to KEEP_SCREEN_ON. */
        val KEEP_SCREEN = stringPreferencesKey("keep_screen")

        val TOP_SET_HELPER_SEEN = booleanPreferencesKey("top_set_helper_seen")
        val SUPERSET_HELPER_SEEN = booleanPreferencesKey("superset_helper_seen")

        val SESSION_NOTES = stringPreferencesKey("session_notes")

        // Device-local SAF automation state. These keys are not part of the
        // versioned backup document: a persisted grant belongs to this
        // Android install and cannot be restored on another device.
        val AUTO_BACKUP_ENABLED = booleanPreferencesKey("auto_backup_enabled")
        val AUTO_BACKUP_TREE_URI = stringPreferencesKey("auto_backup_tree_uri")
        val AUTO_BACKUP_FOLDER_NAME = stringPreferencesKey("auto_backup_folder_name")
        val AUTO_BACKUP_CADENCE_HOURS = intPreferencesKey("auto_backup_cadence_hours")
        val AUTO_BACKUP_LAST_SUCCESS_AT = longPreferencesKey("auto_backup_last_success_at")
        val AUTO_BACKUP_LAST_ATTEMPT_FAILED = booleanPreferencesKey("auto_backup_last_attempt_failed")
        val AUTO_BACKUP_PERMISSION_LOST = booleanPreferencesKey("auto_backup_permission_lost")

        val THEME = stringPreferencesKey("theme")
        val EFFORT_SCALE = stringPreferencesKey("effort_scale")
    }

    private companion object {
        val LOGGED_KEYS: Map<Preferences.Key<*>, Set<String>?> = mapOf(
            Keys.WEIGHT_UNIT to WeightUnit.entries.map { it.name }.toSet(),
            Keys.DISTANCE_UNIT to DistanceUnit.entries.map { it.name }.toSet(),
            Keys.THEME to ThemePreference.entries.map { it.name }.toSet(),
            Keys.KEEP_SCREEN to KeepScreenOn.entries.map { it.name }.toSet(),
            Keys.EFFORT_SCALE to EffortScale.entries.map { it.name }.toSet(),
            Keys.WIZARD_COMPLETE to null, Keys.GPS_DISTANCE to null,
            Keys.WARM_UP to null, Keys.COOL_DOWN to null, Keys.SAVE_ROUTE to null,
            Keys.REST_TIMER_ENABLED to null, Keys.REST_RAMP_SECONDS to null,
            Keys.REST_TOP_SECONDS to null, Keys.REST_BACKOFF_SECONDS to null,
            Keys.REST_WORK_SECONDS to null, Keys.REST_LIGHT_SECONDS to null,
            Keys.KEEP_SCREEN_ON to null, Keys.TOP_SET_HELPER_SEEN to null,
            Keys.SUPERSET_HELPER_SEEN to null, Keys.AUTO_BACKUP_ENABLED to null,
            Keys.AUTO_BACKUP_CADENCE_HOURS to null,
            Keys.BODYWEIGHT to null, Keys.BODYWEIGHT_TENTHS_LB to null,
        )

        val legacyPlanKeys: List<Preferences.Key<*>> = listOf(
            Keys.EMPHASIS, Keys.CARDIO_MODE, Keys.CARDIO_PLACEMENT, Keys.FIVE_K,
            Keys.DAYS_PER_WEEK, Keys.SPLIT, Keys.ANCHOR_SCHEME, Keys.DEADLIFT_VARIANT,
            Keys.EQUIPMENT, Keys.SUGGESTED_DAY,
        )
    }

    fun loggedChanges(): Flow<List<Pair<String, Any>>> = flow {
        var previous: Map<String, Any>? = null
        dataStore.data.collect { prefs ->
            val values = prefs.asMap()
            val current = LOGGED_KEYS.map { (key, enumNames) ->
                val value = values[key]
                key.name to when {
                    enumNames != null -> (value as? String)?.takeIf { it in enumNames } ?: "unset"
                    value is Boolean -> value
                    value is Number -> value
                    else -> "unset"
                }
            }.toMap()
            val before = previous
            previous = current
            if (before != null) {
                val changes = current.filter { (key, value) -> before[key] != value }.toList()
                if (changes.isNotEmpty()) emit(changes)
            }
        }
    }

    /** Maps each overridable rest category to its DataStore key (SSOT for the
     *  key↔category pairing used by both the read flow and the setter). */
    private val restOverrideKeys: Map<RestCategory, Preferences.Key<Int>> = mapOf(
        RestCategory.RAMP to Keys.REST_RAMP_SECONDS,
        RestCategory.TOP to Keys.REST_TOP_SECONDS,
        RestCategory.BACKOFF to Keys.REST_BACKOFF_SECONDS,
        RestCategory.WORK to Keys.REST_WORK_SECONDS,
        RestCategory.LIGHT to Keys.REST_LIGHT_SECONDS,
    )

    // --- reads ---------------------------------------------------------------

    val lifterProfileFlow: Flow<LifterProfile> = dataStore.data.map { it.readProfile() }

    val legacyRecipeFlow: Flow<V1Recipe?> = dataStore.data.map { prefs ->
        if (legacyPlanKeys.none { it in prefs }) return@map null
        V1Recipe(equipment = prefs.readEquipment(),
            cardioMode = prefs.enum(Keys.CARDIO_MODE, CardioMode.OUTDOOR_RUN),
            fiveKGoal = prefs[Keys.FIVE_K] ?: true,
            daysPerWeek = (prefs[Keys.DAYS_PER_WEEK] ?: 4).coerceIn(2, 6),
            split = prefs.enum(Keys.SPLIT, V1Split.FULL_BODY),
            anchorScheme = prefs.enum(Keys.ANCHOR_SCHEME, V1Anchors.PROTOTYPE),
            deadliftVariant = prefs.enum(Keys.DEADLIFT_VARIANT, V1Deadlift.TRAP_BAR))
    }

    val legacySuggestedDayFlow: Flow<String?> = dataStore.data.map { it[Keys.SUGGESTED_DAY] }

    val onTodayFixupDoneFlow: Flow<Boolean> =
        dataStore.data.map { it[Keys.ON_TODAY_FIXUP_DONE] ?: false }

    val planSettingsFixupDoneFlow: Flow<Boolean> =
        dataStore.data.map { it[Keys.PLAN_SETTINGS_FIXUP_DONE] ?: false }

    val selectedPlanIdFlow: Flow<Long?> = dataStore.data.map { it[Keys.SELECTED_PLAN_ID] }

    val wizardCompleteFlow: Flow<Boolean> =
        dataStore.data.map { it[Keys.WIZARD_COMPLETE] ?: false }

    val unitFlow: Flow<WeightUnit> =
        dataStore.data.map { it.enum(Keys.WEIGHT_UNIT, WeightUnit.LB) }

    val storedDistanceUnitFlow: Flow<DistanceUnit?> = dataStore.data.map { it.readDistanceUnit() }

    val distanceUnitFlow: Flow<DistanceUnit> = dataStore.data.map { prefs ->
        prefs.readDistanceUnit() ?: DistanceUnit.suggestedFor(prefs.enum(Keys.WEIGHT_UNIT, WeightUnit.LB))
    }

    /** True means use GPS on outdoor activities, asking when needed; a decline writes false.
     *  Device-local, paired with location permission, and not backed up. */
    val gpsDistanceFlow: Flow<Boolean> = dataStore.data.map { it[Keys.GPS_DISTANCE] ?: true }

    val routinePrefsFlow: Flow<RoutinePrefs> = dataStore.data.map { prefs ->
        RoutinePrefs(prefs[Keys.WARM_UP] ?: true, prefs[Keys.COOL_DOWN] ?: true,
            prefs[Keys.WARM_UP_CLOSED_RUN], prefs[Keys.COOL_DOWN_CLOSED_RUN])
    }

    val saveRouteFlow: Flow<Boolean> = dataStore.data.map { it[Keys.SAVE_ROUTE] ?: false }

    /** Whether the one-shot reps→seconds fixup for reclassified-TIMED live
     *  logs has already run. */
    val legacyTimedFixupDoneFlow: Flow<Boolean> =
        dataStore.data.map { it[Keys.LEGACY_TIMED_FIXUP_DONE] ?: false }

    /** The rest-timer prefs: the master gate (default ON) plus only the override
     *  keys the user has actually set. An absent override key is omitted from the
     *  map — [RestPolicy] supplies its default — so a fresh install with no keys
     *  yields `RestSettings(enabled = true, overrides = emptyMap())`. */
    val restSettingsFlow: Flow<RestSettings> = dataStore.data.map { prefs ->
        val overrides = restOverrideKeys.mapNotNull { (category, key) ->
            prefs[key]?.let { category to it }
        }.toMap()
        RestSettings(
            enabled = prefs[Keys.REST_TIMER_ENABLED] ?: true,
            overrides = overrides,
        )
    }

    val phoneRestTimerEnabledFlow: Flow<Boolean> = dataStore.data.map { it[Keys.PHONE_REST_TIMER_ENABLED] ?: true }
    val phoneRestFlow: Flow<PhoneRest?> = dataStore.data.map { prefs ->
        val deadline = prefs[Keys.PHONE_REST_DEADLINE] ?: return@map null
        PhoneRest(deadline, prefs[Keys.PHONE_REST_TOTAL] ?: 0, prefs[Keys.PHONE_REST_NEXT].orEmpty())
    }
    val workoutRecordFlow: Flow<WorkoutRecord?> = dataStore.data.map { prefs ->
        prefs[Keys.WORKOUT_RECORD]?.let { encoded ->
            runCatching { WorkoutRecordJson.decodeFromString<WorkoutRecord>(encoded) }.getOrNull()
        }
    }
    val phoneRestNotificationAskedFlow: Flow<Boolean> =
        dataStore.data.map { it[Keys.PHONE_REST_NOTIFICATION_ASKED] ?: false }

    /** Collected by MainActivity for the window's workout leg and DayViewModel for the timer leg. */
    val keepScreenOnFlow: Flow<KeepScreenOn> = dataStore.data.map { prefs ->
        prefs.enum(Keys.KEEP_SCREEN, KeepScreenOn.fromLegacy(prefs[Keys.KEEP_SCREEN_ON] ?: false))
    }

    val topSetHelperSeenFlow: Flow<Boolean> =
        dataStore.data.map { it[Keys.TOP_SET_HELPER_SEEN] ?: false }

    val supersetHelperSeenFlow: Flow<Boolean> =
        dataStore.data.map { it[Keys.SUPERSET_HELPER_SEEN] ?: false }

    val legacySessionNotesFlow: Flow<Map<Long, String>> =
        dataStore.data.map { decodeSessionNotes(it[Keys.SESSION_NOTES]) }

    suspend fun setEffortScale(scale: EffortScale) { dataStore.edit { it[Keys.EFFORT_SCALE] = scale.name } }

    val effortScaleFlow: Flow<EffortScale> =
        dataStore.data.map { it.enum(Keys.EFFORT_SCALE, EffortScale.WORDS) }

    val themePreferenceFlow: Flow<ThemePreference> =
        dataStore.data.map { it.enum(Keys.THEME, ThemePreference.SYSTEM) }

    /** Whether the one-shot Health Connect backfill has already run. Not
     *  carried by the backup: [restore] clears it, so restored history — which
     *  this device has never published — gets offered again. */
    val healthBackfillDoneFlow: Flow<Boolean> =
        dataStore.data.map { it[Keys.HEALTH_BACKFILL_DONE] ?: false }

    val autoBackupSettingsFlow: Flow<AutoBackupSettings> = dataStore.data.map { prefs ->
        AutoBackupSettings(
            enabled = prefs[Keys.AUTO_BACKUP_ENABLED] ?: false,
            treeUri = prefs[Keys.AUTO_BACKUP_TREE_URI],
            folderName = prefs[Keys.AUTO_BACKUP_FOLDER_NAME],
            cadenceHours = prefs[Keys.AUTO_BACKUP_CADENCE_HOURS] ?: AUTO_BACKUP_DAILY_HOURS,
            lastSuccessAtMillis = prefs[Keys.AUTO_BACKUP_LAST_SUCCESS_AT],
            lastAttemptFailed = prefs[Keys.AUTO_BACKUP_LAST_ATTEMPT_FAILED] ?: false,
            permissionLost = prefs[Keys.AUTO_BACKUP_PERMISSION_LOST] ?: false,
        )
    }

    // --- writes --------------------------------------------------------------

    suspend fun setLifterProfile(profile: LifterProfile) {
        dataStore.edit { it.writeProfile(profile) }
    }

    suspend fun updateLifterProfile(transform: (LifterProfile) -> LifterProfile) = dataStore.edit { prefs ->
        prefs.writeProfile(transform(prefs.readProfile()))
    }

    suspend fun setOnTodayFixupDone() {
        dataStore.edit { it[Keys.ON_TODAY_FIXUP_DONE] = true }
    }

    suspend fun setPlanSettingsFixupDone() {
        dataStore.edit { it[Keys.PLAN_SETTINGS_FIXUP_DONE] = true }
    }

    suspend fun removeLegacyPlanKeys() = dataStore.edit { prefs ->
        legacyPlanKeys.forEach { prefs.remove(it) }
        prefs[Keys.PLAN_SETTINGS_FIXUP_DONE] = true
    }

    /** Marks the one-shot legacy-TIMED fixup as done so it never runs again. */
    suspend fun setLegacyTimedFixupDone() {
        dataStore.edit { it[Keys.LEGACY_TIMED_FIXUP_DONE] = true }
    }

    /** Marks the one-shot Health Connect backfill as done so the offer never
     *  returns. Written only after a backfill that published every session. */
    suspend fun setHealthBackfillDone() {
        dataStore.edit { it[Keys.HEALTH_BACKFILL_DONE] = true }
    }

    suspend fun enableAutoBackup(treeUri: String, folderName: String) = dataStore.edit { prefs ->
        prefs[Keys.AUTO_BACKUP_TREE_URI] = treeUri
        prefs[Keys.AUTO_BACKUP_FOLDER_NAME] = folderName
        prefs[Keys.AUTO_BACKUP_CADENCE_HOURS] = AUTO_BACKUP_DAILY_HOURS
        prefs[Keys.AUTO_BACKUP_ENABLED] = true
        prefs[Keys.AUTO_BACKUP_LAST_ATTEMPT_FAILED] = false
        prefs[Keys.AUTO_BACKUP_PERMISSION_LOST] = false
    }

    suspend fun disableAutoBackup() = dataStore.edit { prefs ->
        prefs.remove(Keys.AUTO_BACKUP_ENABLED)
        prefs.remove(Keys.AUTO_BACKUP_TREE_URI)
        prefs.remove(Keys.AUTO_BACKUP_FOLDER_NAME)
        prefs.remove(Keys.AUTO_BACKUP_CADENCE_HOURS)
        prefs.remove(Keys.AUTO_BACKUP_LAST_SUCCESS_AT)
        prefs.remove(Keys.AUTO_BACKUP_LAST_ATTEMPT_FAILED)
        prefs.remove(Keys.AUTO_BACKUP_PERMISSION_LOST)
    }

    suspend fun recordAutoBackupSuccess(atMillis: Long) = dataStore.edit { prefs ->
        prefs[Keys.AUTO_BACKUP_LAST_SUCCESS_AT] = atMillis
        prefs[Keys.AUTO_BACKUP_LAST_ATTEMPT_FAILED] = false
    }

    suspend fun recordAutoBackupFailure() = dataStore.edit { prefs ->
        prefs[Keys.AUTO_BACKUP_LAST_ATTEMPT_FAILED] = true
    }

    suspend fun markAutoBackupPermissionLost() {
        dataStore.edit { prefs ->
            prefs.remove(Keys.AUTO_BACKUP_ENABLED)
            prefs.remove(Keys.AUTO_BACKUP_TREE_URI)
            prefs.remove(Keys.AUTO_BACKUP_CADENCE_HOURS)
            prefs[Keys.AUTO_BACKUP_LAST_ATTEMPT_FAILED] = true
            prefs[Keys.AUTO_BACKUP_PERMISSION_LOST] = true
        }
    }

    /** Flips the master rest-timer gate. */
    suspend fun setRestTimerEnabled(enabled: Boolean) {
        dataStore.edit { it[Keys.REST_TIMER_ENABLED] = enabled }
    }

    suspend fun setPhoneRestTimerEnabled(enabled: Boolean) {
        dataStore.edit {
            it[Keys.PHONE_REST_TIMER_ENABLED] = enabled
            if (!enabled) clearPhoneRest(it)
        }
    }

    suspend fun setPhoneRest(rest: PhoneRest?) {
        dataStore.edit { prefs ->
            if (rest == null) clearPhoneRest(prefs) else {
                prefs[Keys.PHONE_REST_DEADLINE] = rest.deadlineEpochMillis
                prefs[Keys.PHONE_REST_TOTAL] = rest.totalSeconds
                prefs[Keys.PHONE_REST_NEXT] = rest.nextSetLabel
            }
        }
    }

    suspend fun setWorkoutRecord(record: WorkoutRecord?) {
        dataStore.edit { prefs ->
            if (record == null) prefs.remove(Keys.WORKOUT_RECORD)
            else prefs[Keys.WORKOUT_RECORD] = WorkoutRecordJson.encodeToString(WorkoutRecord.serializer(), record)
        }
    }

    suspend fun markPhoneRestNotificationAsked() {
        dataStore.edit { it[Keys.PHONE_REST_NOTIFICATION_ASKED] = true }
    }

    private fun clearPhoneRest(prefs: androidx.datastore.preferences.core.MutablePreferences) {
        prefs.remove(Keys.PHONE_REST_DEADLINE)
        prefs.remove(Keys.PHONE_REST_TOTAL)
        prefs.remove(Keys.PHONE_REST_NEXT)
    }

    /** Writes one per-category rest override, clamped to [RestPolicy]'s bounds so
     *  a stored value can never exceed what the resolver accepts. Writing a value
     *  equal to the default is fine — it just freezes that bucket at that number,
     *  which is what "I set it" means. */
    suspend fun setRestOverride(category: RestCategory, seconds: Int) {
        dataStore.edit { it[restOverrideKeys.getValue(category)] = seconds.coerceIn(0, RestPolicy.MAX_REST_SECONDS) }
    }

    /** The RESET affordance: removes the five override keys so every bucket reverts
     *  to its [RestPolicy] default. Leaves the master gate untouched. */
    suspend fun clearRestOverrides() {
        dataStore.edit { prefs -> restOverrideKeys.values.forEach { prefs.remove(it) } }
    }

    suspend fun setSelectedPlanId(id: Long) {
        dataStore.edit { it[Keys.SELECTED_PLAN_ID] = id }
    }

    suspend fun setWizardComplete(complete: Boolean) {
        dataStore.edit { it[Keys.WIZARD_COMPLETE] = complete }
    }

    suspend fun setUnit(unit: WeightUnit) {
        dataStore.edit { it[Keys.WEIGHT_UNIT] = unit.name }
    }

    /** Writes the keep-screen choice from Settings, replacing the legacy boolean. */
    suspend fun setKeepScreenOn(choice: KeepScreenOn) {
        dataStore.edit {
            it[Keys.KEEP_SCREEN] = choice.name
            it.remove(Keys.KEEP_SCREEN_ON)
        }
    }

    suspend fun markTopSetHelperSeen() {
        dataStore.edit { it[Keys.TOP_SET_HELPER_SEEN] = true }
    }

    suspend fun markSupersetHelperSeen() {
        dataStore.edit { it[Keys.SUPERSET_HELPER_SEEN] = true }
    }

    suspend fun removeLegacySessionNotes() {
        dataStore.edit { it.remove(Keys.SESSION_NOTES) }
    }

    suspend fun setDistanceUnit(unit: DistanceUnit) {
        require(unit != DistanceUnit.M)
        dataStore.edit { it[Keys.DISTANCE_UNIT] = unit.name }
    }

    suspend fun setWarmUpEnabled(on: Boolean) { dataStore.edit { it[Keys.WARM_UP] = on } }
    suspend fun setCoolDownEnabled(on: Boolean) { dataStore.edit { it[Keys.COOL_DOWN] = on } }
    suspend fun closeWarmUp(runId: String) { dataStore.edit { it[Keys.WARM_UP_CLOSED_RUN] = runId } }
    suspend fun closeCoolDown(runId: String) { dataStore.edit { it[Keys.COOL_DOWN_CLOSED_RUN] = runId } }

    suspend fun setSaveRoute(on: Boolean) {
        dataStore.edit { it[Keys.SAVE_ROUTE] = on }
    }

    suspend fun setGpsDistance(on: Boolean) {
        dataStore.edit { it[Keys.GPS_DISTANCE] = on }
    }

    suspend fun setThemePreference(theme: ThemePreference) {
        dataStore.edit { it[Keys.THEME] = theme.name }
    }

    suspend fun takeLegacySessionStart(): SessionStartStamp? {
        var stamp: SessionStartStamp? = null
        dataStore.edit { prefs ->
            val startedAt = prefs[Keys.SESSION_STARTED_AT]
            val date = prefs[Keys.SESSION_STARTED_DATE]
            if (startedAt != null && date != null) {
                stamp = SessionStartStamp(startedAt, date, prefs[Keys.SESSION_STARTED_PLAN_ID])
            }
            prefs.remove(Keys.SESSION_STARTED_AT)
            prefs.remove(Keys.SESSION_STARTED_DATE)
            prefs.remove(Keys.SESSION_STARTED_PLAN_ID)
        }
        return stamp
    }

    /**
     * Replaces every preference in one atomic [edit] (backup restore, A2). The
     * leading [clear] drops any key not overwritten below, so a restore can't
     * leave a stale value behind; because these inputs together own every
     * key this store defines, nothing is orphaned. A single edit means a crash
     * mid-restore leaves either the whole old preference set or the whole new one
     * — never a mix.
     *
     * The warm-up and cool-down switches and closed-run markers are not carried; a restore turns both switches back on.
     *
     * Device-local automatic-backup keys are captured and restored around the
     * clear: their SAF grant cannot be transferred in a backup document, but a
     * data restore on this device must not silently turn its schedule off.
     *
     * [restSettings] only writes the override keys the backup actually carries
     * (schema v3): a bucket the user never pinned stays absent here too, so a
     * restored device keeps following [RestPolicy]'s defaults rather than being
     * frozen at whatever they were the day the backup was written.
     *
     * Clears the plan-settings fixup flag along with all other restorable keys.
     */
    suspend fun restore(
        profile: LifterProfile,
        unit: WeightUnit,
        wizardComplete: Boolean,
        selectedPlanId: Long? = null,
        restSettings: RestSettings,
        keepScreenOn: KeepScreenOn,
        topSetHelperSeen: Boolean = false,
        supersetHelperSeen: Boolean = false,
        themePreference: ThemePreference = ThemePreference.SYSTEM,
        distanceUnit: DistanceUnit? = null,
        onTodayFixupDone: Boolean = false,
        effortScale: EffortScale = EffortScale.WORDS,
    ) = dataStore.edit { prefs ->
        // SAF grants and their schedule are properties of this installation,
        // not user data contained in the imported document. Keep them across a
        // full restore while still clearing all restorable preferences.
        val autoEnabled = prefs[Keys.AUTO_BACKUP_ENABLED]
        val autoTreeUri = prefs[Keys.AUTO_BACKUP_TREE_URI]
        val autoFolderName = prefs[Keys.AUTO_BACKUP_FOLDER_NAME]
        val autoCadence = prefs[Keys.AUTO_BACKUP_CADENCE_HOURS]
        val autoLastSuccess = prefs[Keys.AUTO_BACKUP_LAST_SUCCESS_AT]
        val autoFailed = prefs[Keys.AUTO_BACKUP_LAST_ATTEMPT_FAILED]
        val autoPermissionLost = prefs[Keys.AUTO_BACKUP_PERMISSION_LOST]
        prefs.clear()
        prefs.writeProfile(profile)
        prefs[Keys.WEIGHT_UNIT] = unit.name
        prefs[Keys.WIZARD_COMPLETE] = wizardComplete
        if (selectedPlanId != null) prefs[Keys.SELECTED_PLAN_ID] = selectedPlanId
        prefs[Keys.REST_TIMER_ENABLED] = restSettings.enabled
        restSettings.overrides.forEach { (category, seconds) ->
            prefs[restOverrideKeys.getValue(category)] = seconds.coerceIn(0, RestPolicy.MAX_REST_SECONDS)
        }
        prefs[Keys.KEEP_SCREEN] = keepScreenOn.name
        prefs[Keys.TOP_SET_HELPER_SEEN] = topSetHelperSeen
        prefs[Keys.SUPERSET_HELPER_SEEN] = supersetHelperSeen
        autoEnabled?.let { prefs[Keys.AUTO_BACKUP_ENABLED] = it }
        autoTreeUri?.let { prefs[Keys.AUTO_BACKUP_TREE_URI] = it }
        autoFolderName?.let { prefs[Keys.AUTO_BACKUP_FOLDER_NAME] = it }
        autoCadence?.let { prefs[Keys.AUTO_BACKUP_CADENCE_HOURS] = it }
        autoLastSuccess?.let { prefs[Keys.AUTO_BACKUP_LAST_SUCCESS_AT] = it }
        autoFailed?.let { prefs[Keys.AUTO_BACKUP_LAST_ATTEMPT_FAILED] = it }
        autoPermissionLost?.let { prefs[Keys.AUTO_BACKUP_PERMISSION_LOST] = it }
        prefs[Keys.THEME] = themePreference.name
        prefs[Keys.EFFORT_SCALE] = effortScale.name
        if (distanceUnit != null) prefs[Keys.DISTANCE_UNIT] = distanceUnit.name
        if (onTodayFixupDone) prefs[Keys.ON_TODAY_FIXUP_DONE] = true
    }

    private fun decodeSessionNotes(value: String?): Map<Long, String> =
        value?.let { runCatching { SessionNotesJson.decodeFromString(SessionNotesSerializer, it) }.getOrDefault(emptyMap()) }
            ?: emptyMap()

    // --- read/write helpers --------------------------------------------------

    private fun Preferences.readDistanceUnit(): DistanceUnit? =
        DistanceUnit.entries.firstOrNull { it != DistanceUnit.M && it.name == this[Keys.DISTANCE_UNIT] }

    private fun Preferences.readProfile(): LifterProfile = LifterProfile(
        bodyweightLb = this[Keys.BODYWEIGHT_TENTHS_LB]?.div(10.0) ?: this[Keys.BODYWEIGHT]?.toDouble(),
        age = this[Keys.AGE],
    )

    private fun androidx.datastore.preferences.core.MutablePreferences.writeProfile(profile: LifterProfile) {
        if (profile.bodyweightLb == null) remove(Keys.BODYWEIGHT_TENTHS_LB)
        else this[Keys.BODYWEIGHT_TENTHS_LB] = Math.round(profile.bodyweightLb * 10.0)
        remove(Keys.BODYWEIGHT)
        if (profile.age == null) remove(Keys.AGE) else this[Keys.AGE] = profile.age
        remove(Keys.LEVEL)
    }

    private fun Preferences.readEquipment(): Set<Equipment> =
        this[Keys.EQUIPMENT]
            ?.mapNotNull { name -> Equipment.entries.firstOrNull { it.name == name } }
            ?.toSet()
            ?: Equipment.entries.toSet()

    private inline fun <reified E : Enum<E>> Preferences.enum(
        key: Preferences.Key<String>,
        default: E,
    ): E {
        val name = this[key] ?: return default
        return enumValues<E>().firstOrNull { it.name == name } ?: default
    }
}

private val WorkoutRecordJson = Json { ignoreUnknownKeys = true }

private val SessionNotesJson = Json { ignoreUnknownKeys = true }
private val SessionNotesSerializer = MapSerializer(Long.serializer(), String.serializer())

data class SessionStartStamp(val startedAtMillis: Long, val date: String, val planId: Long?)

const val AUTO_BACKUP_DAILY_HOURS = 24

data class AutoBackupSettings(
    val enabled: Boolean = false,
    val treeUri: String? = null,
    val folderName: String? = null,
    val cadenceHours: Int = AUTO_BACKUP_DAILY_HOURS,
    val lastSuccessAtMillis: Long? = null,
    val lastAttemptFailed: Boolean = false,
    val permissionLost: Boolean = false,
)
