package cloud.trotter.log.strength.data

import android.content.Context
import androidx.room.Room
import androidx.sqlite.db.SupportSQLiteDatabase
import androidx.sqlite.db.SupportSQLiteOpenHelper
import androidx.sqlite.db.framework.FrameworkSQLiteOpenHelperFactory
import androidx.test.core.app.ApplicationProvider
import cloud.trotter.log.strength.data.db.MIGRATION_1_2
import cloud.trotter.log.strength.data.db.MIGRATION_2_3
import cloud.trotter.log.strength.data.db.MIGRATION_3_4
import cloud.trotter.log.strength.data.db.MIGRATION_4_5
import cloud.trotter.log.strength.data.db.MIGRATION_5_6
import cloud.trotter.log.strength.data.db.MIGRATION_6_7
import cloud.trotter.log.strength.data.db.MIGRATION_7_8
import cloud.trotter.log.strength.data.db.MIGRATION_8_9
import cloud.trotter.log.strength.data.db.MIGRATION_9_10
import cloud.trotter.log.strength.data.db.MIGRATION_10_11
import cloud.trotter.log.strength.data.db.MIGRATION_11_12
import cloud.trotter.log.strength.data.db.MIGRATION_12_13
import cloud.trotter.log.strength.data.db.MIGRATION_13_14
import cloud.trotter.log.strength.data.db.MIGRATION_14_15
import cloud.trotter.log.strength.data.db.MIGRATION_15_16
import cloud.trotter.log.strength.data.db.MIGRATION_16_17
import cloud.trotter.log.strength.data.db.MIGRATION_17_18
import cloud.trotter.log.strength.data.db.MIGRATION_18_19
import cloud.trotter.log.strength.data.db.MIGRATION_19_20
import cloud.trotter.log.strength.data.db.MIGRATION_20_21
import cloud.trotter.log.strength.data.db.MIGRATION_21_22
import cloud.trotter.log.strength.data.db.MIGRATION_22_23
import cloud.trotter.log.strength.data.db.MIGRATION_23_24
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
import cloud.trotter.log.strength.data.db.StrengthDatabase
import cloud.trotter.log.strength.data.db.entity.WorkoutSessionEntity
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * The v3→v4 nullable-bodyweight migration. It rebuilds `workout_session` (SQLite
 * can't relax NOT NULL in place), so this opens a hand-built v3 DB holding both
 * kinds of row — a real session and a CSV-imported one written with the
 * fabricated `bodyweightLb = 0` — runs the migration, and asserts the 0 became
 * NULL while the real number and every other column survived. It then writes a
 * fresh session to prove the rebuilt table still autoincrements past the ids it
 * inherited.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class Migration3To4Test {

    private val context = ApplicationProvider.getApplicationContext<Context>()
    private val dbName = "migration-3-to-4-test.db"

    @After
    fun cleanup() {
        context.deleteDatabase(dbName)
    }

    @Test
    fun `the migration keeps recorded bodyweights and turns the imported zeroes into unknown`() = runTest {
        context.deleteDatabase(dbName)
        createV3DatabaseWithRows()

        val db = Room.databaseBuilder(context, StrengthDatabase::class.java, dbName)
            .addMigrations(
                MIGRATION_1_2, MIGRATION_2_3, MIGRATION_3_4, MIGRATION_4_5,
                MIGRATION_5_6, MIGRATION_6_7, MIGRATION_7_8, MIGRATION_8_9, MIGRATION_9_10, MIGRATION_10_11, MIGRATION_11_12, MIGRATION_12_13,
            )
            .addMigrations(MIGRATION_13_14, MIGRATION_14_15, MIGRATION_15_16, MIGRATION_16_17, MIGRATION_17_18, MIGRATION_18_19, MIGRATION_19_20, MIGRATION_20_21, MIGRATION_21_22, MIGRATION_22_23, MIGRATION_23_24, MIGRATION_24_25, MIGRATION_25_26, MIGRATION_26_27, MIGRATION_27_28, MIGRATION_28_29, MIGRATION_29_30, MIGRATION_30_31, MIGRATION_31_32, MIGRATION_32_33, MIGRATION_33_34, MIGRATION_34_35).allowMainThreadQueries()
            .build()
        try {
            val sessions = db.sessionDao().allSessions()
            assertEquals(2, sessions.size)

            val logged = sessions.first { it.id == 1L }
            assertEquals(235.0, logged.bodyweightLb ?: Double.NaN, 0.0)
            assertEquals("A", logged.dayId)
            assertEquals("Day A", logged.dayTitle)
            assertEquals(900L, logged.startedAt)
            assertEquals(1000L, logged.completedAt)

            // The only way a session ever held 0: a CSV import, which has no
            // bodyweight column. That is "unknown", not "weighed nothing".
            val imported = sessions.first { it.id == 2L }
            assertNull(imported.bodyweightLb)
            assertEquals("csv:Day A", imported.dayId)
            assertNull(imported.startedAt)

            // Sets key on session ids, so the rebuild must not disturb them.
            assertEquals(1, db.sessionDao().setsForSession(1L).size)
            assertEquals(1, db.sessionDao().setsForSession(2L).size)

            // The rebuilt table still autoincrements, so a new session can't collide
            // with an id a live log or an existing set already points at.
            val newId = db.sessionDao().insertSession(
                WorkoutSessionEntity(
                    id = 0,
                    dayId = "B",
                    dayTitle = "Day B",
                    startedAt = null,
                    completedAt = 5000L,
                    bodyweightLb = null,
                ),
            )
            assertTrue("new session id $newId must exceed the migrated ids", newId > 2L)
            assertNull(db.sessionDao().sessionById(newId)!!.bodyweightLb)
        } finally {
            db.close()
        }
    }

    @Test
    fun `the migration carries the autoincrement high-water mark past deleted ids`() = runTest {
        context.deleteDatabase(dbName)
        // AUTOINCREMENT promises an issued id is never reused, even after its
        // row is deleted; the rebuild must inherit that promise, not restart
        // at the highest surviving row.
        createV3DatabaseWithRows { db ->
            db.execSQL(
                "INSERT INTO workout_session (id, dayId, dayTitle, startedAt, completedAt, bodyweightLb) " +
                    "VALUES (100, 'C', 'Day C', NULL, 3000, 200)",
            )
            db.execSQL("DELETE FROM workout_session WHERE id = 100")
        }

        val db = Room.databaseBuilder(context, StrengthDatabase::class.java, dbName)
            .addMigrations(
                MIGRATION_1_2, MIGRATION_2_3, MIGRATION_3_4, MIGRATION_4_5,
                MIGRATION_5_6, MIGRATION_6_7, MIGRATION_7_8, MIGRATION_8_9, MIGRATION_9_10, MIGRATION_10_11, MIGRATION_11_12, MIGRATION_12_13,
            )
            .addMigrations(MIGRATION_13_14, MIGRATION_14_15, MIGRATION_15_16, MIGRATION_16_17, MIGRATION_17_18, MIGRATION_18_19, MIGRATION_19_20, MIGRATION_20_21, MIGRATION_21_22, MIGRATION_22_23, MIGRATION_23_24, MIGRATION_24_25, MIGRATION_25_26, MIGRATION_26_27, MIGRATION_27_28, MIGRATION_28_29, MIGRATION_29_30, MIGRATION_30_31, MIGRATION_31_32, MIGRATION_32_33, MIGRATION_33_34, MIGRATION_34_35).allowMainThreadQueries()
            .build()
        try {
            val newId = db.sessionDao().insertSession(
                WorkoutSessionEntity(
                    id = 0,
                    dayId = "B",
                    dayTitle = "Day B",
                    startedAt = null,
                    completedAt = 5000L,
                    bodyweightLb = null,
                ),
            )
            assertTrue("id $newId reuses a previously issued id", newId > 100L)
        } finally {
            db.close()
        }
    }

    /** Builds the DB at schema v3 (no Room), with one logged session and one
     *  CSV-imported session carrying a fabricated zero bodyweight. */
    private fun createV3DatabaseWithRows(extraRows: (SupportSQLiteDatabase) -> Unit = {}) {
        val callback = object : SupportSQLiteOpenHelper.Callback(3) {
            override fun onCreate(db: SupportSQLiteDatabase) {
                V3_STATEMENTS.forEach(db::execSQL)
                db.execSQL(
                    "INSERT INTO workout_session (id, dayId, dayTitle, startedAt, completedAt, bodyweightLb) " +
                        "VALUES (1, 'A', 'Day A', 900, 1000, 235)",
                )
                db.execSQL(
                    "INSERT INTO workout_session (id, dayId, dayTitle, startedAt, completedAt, bodyweightLb) " +
                        "VALUES (2, 'csv:Day A', 'Day A', NULL, 2000, 0)",
                )
                db.execSQL(
                    "INSERT INTO session_set (id, sessionId, exerciseId, exerciseName, slot, setIndex, kind, weightLb, reps, done, seconds, startedAtMillis, completedAtMillis) " +
                        "VALUES (1, 1, 'bb_back_squat', 'Barbell Back Squat', 'main', 0, 'TOP', 235.0, 5, 1, 0, NULL, NULL)",
                )
                db.execSQL(
                    "INSERT INTO session_set (id, sessionId, exerciseId, exerciseName, slot, setIndex, kind, weightLb, reps, done, seconds, startedAtMillis, completedAtMillis) " +
                        "VALUES (2, 2, 'bb_back_squat', 'Barbell Back Squat', 'main', 0, 'WORK', 225.0, 5, 1, 0, NULL, NULL)",
                )
                extraRows(db)
            }

            override fun onUpgrade(db: SupportSQLiteDatabase, oldVersion: Int, newVersion: Int) = Unit
        }
        val config = SupportSQLiteOpenHelper.Configuration.builder(context)
            .name(dbName)
            .callback(callback)
            .build()
        val helper = FrameworkSQLiteOpenHelperFactory().create(config)
        helper.writableDatabase.close() // triggers onCreate at user_version 3
        helper.close()
    }

    private companion object {
        /** The committed v3 schema (schemas/…/3.json), table names substituted. */
        val V3_STATEMENTS = listOf(
            "CREATE TABLE IF NOT EXISTS `program_day` (`dayId` TEXT NOT NULL, `position` INTEGER NOT NULL, `title` TEXT NOT NULL, `emphasisLine` TEXT NOT NULL, `cardioJson` TEXT, PRIMARY KEY(`dayId`))",
            "CREATE TABLE IF NOT EXISTS `program_exercise` (`id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, `dayId` TEXT NOT NULL, `position` INTEGER NOT NULL, `exerciseId` TEXT NOT NULL, `isMain` INTEGER NOT NULL, `targetSets` INTEGER NOT NULL, `repSchemeLabel` TEXT NOT NULL, `hasWarmupHint` INTEGER NOT NULL, `supersetExerciseId` TEXT, `note` TEXT NOT NULL)",
            "CREATE INDEX IF NOT EXISTS `index_program_exercise_dayId` ON `program_exercise` (`dayId`)",
            "CREATE TABLE IF NOT EXISTS `exercise_log` (`dayId` TEXT NOT NULL, `programExerciseId` INTEGER NOT NULL, `slot` TEXT NOT NULL, `setsJson` TEXT NOT NULL, `checkDate` TEXT NOT NULL, `updatedAt` INTEGER NOT NULL, PRIMARY KEY(`dayId`, `programExerciseId`, `slot`))",
            "CREATE INDEX IF NOT EXISTS `index_exercise_log_dayId` ON `exercise_log` (`dayId`)",
            "CREATE TABLE IF NOT EXISTS `workout_session` (`id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, `dayId` TEXT NOT NULL, `dayTitle` TEXT NOT NULL, `startedAt` INTEGER, `completedAt` INTEGER NOT NULL, `bodyweightLb` INTEGER NOT NULL)",
            "CREATE TABLE IF NOT EXISTS `session_set` (`id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, `sessionId` INTEGER NOT NULL, `exerciseId` TEXT NOT NULL, `exerciseName` TEXT NOT NULL, `slot` TEXT NOT NULL, `setIndex` INTEGER NOT NULL, `kind` TEXT NOT NULL, `weightLb` REAL NOT NULL, `reps` INTEGER NOT NULL, `done` INTEGER NOT NULL, `seconds` INTEGER NOT NULL, `startedAtMillis` INTEGER, `completedAtMillis` INTEGER)",
            "CREATE INDEX IF NOT EXISTS `index_session_set_sessionId` ON `session_set` (`sessionId`)",
            "CREATE TABLE IF NOT EXISTS `custom_exercise` (`id` TEXT NOT NULL, `name` TEXT NOT NULL, `pattern` TEXT NOT NULL, `equipmentCsv` TEXT NOT NULL, `perHand` INTEGER NOT NULL, `goalStartLb` REAL NOT NULL, `tracking` TEXT NOT NULL, `targetReps` INTEGER, `targetSeconds` INTEGER, PRIMARY KEY(`id`))",
            "CREATE TABLE IF NOT EXISTS room_master_table (id INTEGER PRIMARY KEY, identity_hash TEXT)",
            "INSERT OR REPLACE INTO room_master_table (id, identity_hash) VALUES(42, 'd89d0d7906e92bb92eafc0045850000c')",
        )
    }
}
