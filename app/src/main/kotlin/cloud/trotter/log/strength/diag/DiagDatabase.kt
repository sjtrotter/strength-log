package cloud.trotter.log.strength.diag

import cloud.trotter.log.strength.data.db.StrengthDatabase
import cloud.trotter.log.strength.domain.diag.DiagLog
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

@Singleton
class DiagDatabase @Inject constructor(private val db: StrengthDatabase) {
    private val lock = Any()
    private var tableNames: List<String>? = null

    suspend fun tables(): List<String> {
        synchronized(lock) { tableNames?.let { return it } }
        return withContext(Dispatchers.IO) {
            synchronized(lock) {
                tableNames ?: db.openHelper.readableDatabase.query(
                    "SELECT name FROM sqlite_master WHERE type='table' ORDER BY name",
                ).use { cursor ->
                    buildList {
                        while (cursor.moveToNext()) {
                            val name = cursor.getString(0)
                            if (!name.startsWith("sqlite_") && name != "android_metadata" && name != "room_master_table") {
                                add(name)
                            }
                        }
                    }
                }.also { tableNames = it }
            }
        }
    }

    /** Room coalesces invalidations: these lines describe changed tables, not individual commits. */
    suspend fun observeWrites(diag: DiagLog) {
        db.invalidationTracker.createFlow(*tables().toTypedArray(), emitInitialState = false).collect { changed ->
            diag.log("db_write", "tables" to DiagText(changed.sorted().joinToString(",")))
        }
    }

    suspend fun rowCount(table: String): Long = withContext(Dispatchers.IO) {
        require(table in tables())
        val quoted = table.replace("\"", "\"\"")
        db.openHelper.readableDatabase.query("SELECT COUNT(*) FROM \"$quoted\"").use {
            check(it.moveToFirst())
            it.getLong(0)
        }
    }

    suspend fun version(): Int = withContext(Dispatchers.IO) { db.openHelper.readableDatabase.version }
}
