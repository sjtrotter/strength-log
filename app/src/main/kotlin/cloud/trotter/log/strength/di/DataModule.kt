package cloud.trotter.log.strength.di

import cloud.trotter.log.strength.domain.diag.DiagLog
import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.datastore.preferences.preferencesDataStoreFile
import dagger.Module
import dagger.Provides
import dagger.hilt.InstallIn
import dagger.hilt.android.qualifiers.ApplicationContext
import dagger.hilt.components.SingletonComponent
import cloud.trotter.log.strength.data.BackupRepository
import cloud.trotter.log.strength.data.HistoryRepository
import cloud.trotter.log.strength.data.CatalogRepository
import cloud.trotter.log.strength.data.PlanRepository
import cloud.trotter.log.strength.data.TrackerRepository
import cloud.trotter.log.strength.data.db.StrengthDatabase
import cloud.trotter.log.strength.data.prefs.CardioRunPrefs
import cloud.trotter.log.strength.data.prefs.RestoreJournal
import cloud.trotter.log.strength.data.prefs.SettingsStore
import cloud.trotter.log.strength.rest.PhoneRestRuntime
import cloud.trotter.log.strength.rest.RestRuntime
import cloud.trotter.log.strength.ui.day.CardioRunStore
import cloud.trotter.log.strength.ui.day.PrefsCardioRunStore
import java.time.Clock
import javax.inject.Qualifier
import javax.inject.Singleton

@Qualifier
@Retention(AnnotationRetention.BINARY)
annotation class CardioRunData

/**
 * The data layer's object graph — the one place the Room DB and Preferences
 * DataStore are constructed. Both must be process singletons: a second DataStore
 * on the same file throws, and a second DB handle wastes a connection pool.
 */
@Module
@InstallIn(SingletonComponent::class)
object DataModule {
    @Provides @Singleton fun restRuntime(runtime: PhoneRestRuntime): RestRuntime = runtime

    private const val SETTINGS_FILE = "strength_settings"

    /** The restore journal's own file. Separate from [SETTINGS_FILE] on purpose —
     *  see [RestoreJournal]: a restore clears the settings store wholesale, so a
     *  marker kept there would be erased by the write it guards. */
    private const val RESTORE_JOURNAL_FILE = "restore_journal"
    private const val CARDIO_RUNS_FILE = "cardio_runs"

    @Provides
    @Singleton
    fun database(@ApplicationContext context: Context): StrengthDatabase =
        StrengthDatabase.build(context)

    @Provides
    @Singleton
    fun settingsStore(@ApplicationContext context: Context): SettingsStore =
        SettingsStore(
            PreferenceDataStoreFactory.create(
                produceFile = { context.preferencesDataStoreFile(SETTINGS_FILE) },
            ),
        )

    @Provides
    @Singleton
    @CardioRunData
    fun cardioRunData(@ApplicationContext context: Context): DataStore<Preferences> =
        PreferenceDataStoreFactory.create(
            produceFile = { context.preferencesDataStoreFile(CARDIO_RUNS_FILE) },
        )

    @Provides
    @Singleton
    fun cardioRunPrefs(@CardioRunData dataStore: DataStore<Preferences>, diag: DiagLog): CardioRunPrefs = CardioRunPrefs(dataStore, diag)

    @Provides
    fun cardioRunStore(store: PrefsCardioRunStore): CardioRunStore = store

    @Provides
    @Singleton
    fun restoreJournal(
        @ApplicationContext context: Context,
        settings: SettingsStore,
        cardioRunPrefs: CardioRunPrefs,
    ): RestoreJournal =
        RestoreJournal(
            PreferenceDataStoreFactory.create(
                produceFile = { context.preferencesDataStoreFile(RESTORE_JOURNAL_FILE) },
            ),
            settings,
            cardioRunPrefs,
        )

    @Provides
    @Singleton
    fun planRepository(db: StrengthDatabase, settings: SettingsStore, clock: Clock, diag: DiagLog): PlanRepository =
        PlanRepository(db, settings, clock, diag = diag)

    @Provides
    @Singleton
    fun catalogRepository(db: StrengthDatabase): CatalogRepository = CatalogRepository(db.customExerciseDao())

    @Provides
    @Singleton
    fun historyRepository(db: StrengthDatabase, settings: SettingsStore, plans: PlanRepository): HistoryRepository =
        HistoryRepository(db, settings, plans)

    @Provides
    @Singleton
    fun backupRepository(
        db: StrengthDatabase,
        settings: SettingsStore,
        plans: PlanRepository,
        history: HistoryRepository,
        clock: Clock,
        cardioRunPrefs: CardioRunPrefs,
    ): BackupRepository = BackupRepository(db, settings, plans, history, clock, cardioRunPrefs = cardioRunPrefs)

    @Provides
    @Singleton
    fun trackerRepository(
        db: StrengthDatabase,
        settings: SettingsStore,
        clock: Clock,
        plans: PlanRepository,
        catalog: CatalogRepository,
        history: HistoryRepository,
        diag: DiagLog,
    ): TrackerRepository =
        TrackerRepository(
            db = db,
            programDao = db.programDao(),
            sessionDao = db.sessionDao(),
            customExerciseDao = db.customExerciseDao(),
            settings = settings,
            clock = clock,
            plans = plans,
            catalog = catalog,
            history = history,
            diag = diag,
        )
}
