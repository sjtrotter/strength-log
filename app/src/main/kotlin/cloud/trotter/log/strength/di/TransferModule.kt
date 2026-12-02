package cloud.trotter.log.strength.di

import cloud.trotter.log.strength.domain.diag.DiagLog
import dagger.Module
import dagger.Provides
import dagger.hilt.InstallIn
import dagger.hilt.components.SingletonComponent
import cloud.trotter.log.strength.data.HistoryRepository
import cloud.trotter.log.strength.data.CatalogRepository
import cloud.trotter.log.strength.data.BackupRepository
import cloud.trotter.log.strength.data.prefs.RestoreJournal
import cloud.trotter.log.strength.transfer.backup.BackupService
import cloud.trotter.log.strength.transfer.csv.CsvHistoryService
import javax.inject.Singleton

/**
 * The `:transfer` object graph (brief D5): both A2 export/import cores are
 * plain constructors over [BackupRepository] and [HistoryRepository], so all this module does is
 * hand Hilt the wiring. `:transfer` itself stays framework-free — no Hilt
 * inside that module.
 */
@Module
@InstallIn(SingletonComponent::class)
object TransferModule {

    @Provides
    @Singleton
    fun backupService(repository: BackupRepository, journal: RestoreJournal, diag: DiagLog): BackupService =
        BackupService(repository, journal, diag = diag)

    @Provides
    @Singleton
    fun csvHistoryService(repository: HistoryRepository, catalog: CatalogRepository, diag: DiagLog): CsvHistoryService =
        CsvHistoryService(repository, catalog = catalog, diag = diag)
}
