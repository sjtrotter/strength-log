package cloud.trotter.log.strength.data

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import cloud.trotter.log.strength.data.db.StrengthDatabase
import cloud.trotter.log.strength.data.db.MIGRATION_24_25
import cloud.trotter.log.strength.data.db.MIGRATION_25_26
import cloud.trotter.log.strength.data.db.MIGRATION_26_27
import cloud.trotter.log.strength.data.db.MIGRATION_27_28
import cloud.trotter.log.strength.data.db.MIGRATION_28_29
import cloud.trotter.log.strength.data.db.MIGRATION_29_30
import cloud.trotter.log.strength.data.db.MIGRATION_30_31
import cloud.trotter.log.strength.data.db.MIGRATION_31_32
import cloud.trotter.log.strength.data.db.MIGRATION_32_33
import cloud.trotter.log.strength.data.db.MIGRATION_33_34
import cloud.trotter.log.strength.data.db.MIGRATION_34_35
import cloud.trotter.log.strength.data.serialization.ConsoleReadoutJson
import cloud.trotter.log.strength.domain.model.ConsoleReadout
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import kotlin.test.assertEquals
import kotlin.test.assertNull

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class Migration34To35Test {
    private val context = ApplicationProvider.getApplicationContext<Context>()
    private val name = "migration-34-to-35-test.db"
    @After fun cleanup() { context.deleteDatabase(name) }

    @Test fun `34 to 35 preserves old rows and console survives two opens`() = runTest {
        val helper = V24Fixture.create(context, name, version = 34) { sql ->
            V24Fixture.populate(sql)
            listOf(MIGRATION_24_25, MIGRATION_25_26, MIGRATION_26_27, MIGRATION_27_28, MIGRATION_28_29,
                MIGRATION_29_30, MIGRATION_30_31, MIGRATION_31_32, MIGRATION_32_33, MIGRATION_33_34).forEach { it.migrate(sql) }
        }
        val before = V24Fixture.tables.associateWith { V24Fixture.rows(helper.writableDatabase, it) }
        val sequence = V24Fixture.rows(helper.writableDatabase, "sqlite_sequence")
        helper.close()
        val json = ConsoleReadoutJson.encode(ConsoleReadout(planned = true))
        repeat(2) { reopen ->
            val db = Room.databaseBuilder(context, StrengthDatabase::class.java, name)
                .addMigrations(MIGRATION_34_35).allowMainThreadQueries().build()
            try {
                val sql = db.openHelper.writableDatabase
                before.forEach { (table, rows) ->
                    val expected = if (table == "cardio_session") rows.map { it + listOf(if (reopen == 0) null else json) } else rows
                    assertEquals(expected, V24Fixture.rows(sql, table), table)
                }
                assertEquals(sequence, V24Fixture.rows(sql, "sqlite_sequence"))
                val row = db.cardioSessionDao().all().single()
                if (reopen == 0) {
                    assertNull(row.consoleJson)
                    db.cardioSessionDao().update(row.copy(consoleJson = json))
                } else assertEquals(json, row.consoleJson)
            } finally { db.close() }
        }
    }
}
