package cloud.trotter.log.strength.data.db

import android.content.ContentValues
import android.database.Cursor
import android.database.sqlite.SQLiteDatabase
import cloud.trotter.log.strength.data.db.entity.ProgramDayEntity
import cloud.trotter.log.strength.data.db.entity.ProgramExerciseEntity
import cloud.trotter.log.strength.data.run.LegacyLiveLogSplit
import cloud.trotter.log.strength.data.run.LegacyLog
import cloud.trotter.log.strength.data.run.SplitInput
import cloud.trotter.log.strength.data.serialization.SetJson
import cloud.trotter.log.strength.domain.library.ExerciseLibrary
import cloud.trotter.log.strength.domain.model.SetStructure
import java.time.LocalDate
import java.util.UUID
import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase

/**
 * v1 → v2 (tracking types): purely additive columns for the new REPS/TIMED
 * exercise tracking. Every column carries a DEFAULT so existing rows keep their
 * exact meaning — a pre-v2 `session_set` reads back as weight×reps with
 * `seconds = 0`, and a pre-v2 `custom_exercise` stays WEIGHTED. No row is
 * rewritten or dropped, so there is nothing to lose.
 *
 * The reinterpretation of *legacy live logs* for entries that were reclassified
 * to TIMED (reps→seconds) is NOT done here: it is a one-shot, DataStore-flagged
 * data fixup (see `LegacyTimedFixup`), not a schema change, so it can be
 * reasoned about and tested on its own and never runs twice.
 */
val MIGRATION_1_2 = object : Migration(1, 2) {
    override fun migrate(db: SupportSQLiteDatabase) {
        db.execSQL("ALTER TABLE session_set ADD COLUMN seconds INTEGER NOT NULL DEFAULT 0")
        db.execSQL("ALTER TABLE custom_exercise ADD COLUMN tracking TEXT NOT NULL DEFAULT 'WEIGHTED'")
        db.execSQL("ALTER TABLE custom_exercise ADD COLUMN targetReps INTEGER")
        db.execSQL("ALTER TABLE custom_exercise ADD COLUMN targetSeconds INTEGER")
    }
}

/**
 * v2 → v3 (per-set timing): two nullable columns on archived sets holding the
 * wall-clock millis the watch observed for a set's start and its tick. Nullable
 * with no DEFAULT — every already-archived set genuinely has no observed timing,
 * and NULL ("not observed") must stay distinguishable from 0 ("started at the
 * epoch"), which any downstream active-time math would swallow. The live log needs
 * no migration: it is JSON in `exercise_log.setsJson` and the two `SetDto` fields
 * default to null there.
 */
val MIGRATION_2_3 = object : Migration(2, 3) {
    override fun migrate(db: SupportSQLiteDatabase) {
        db.execSQL("ALTER TABLE session_set ADD COLUMN startedAtMillis INTEGER")
        db.execSQL("ALTER TABLE session_set ADD COLUMN completedAtMillis INTEGER")
    }
}

/**
 * v3 → v4 (unknown bodyweight): `workout_session.bodyweightLb` becomes
 * nullable. SQLite can't relax NOT NULL in place, so the table is rebuilt and
 * copied — it carries no index and nothing references it by foreign key, so the
 * rebuild is a straight copy.
 *
 * The copy also rewrites `0` to NULL. A session written by the app always
 * recorded the configured (positive) bodyweight; a 0 identifies a legacy CSV
 * import, which has no bodyweight column. Those rows are exactly the unknown
 * ones, and leaving them at 0 would keep poisoning the calorie estimate and
 * every full backup.
 */
val MIGRATION_3_4 = object : Migration(3, 4) {
    override fun migrate(db: SupportSQLiteDatabase) {
        db.execSQL(
            "CREATE TABLE IF NOT EXISTS `workout_session_new` (" +
                "`id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, `dayId` TEXT NOT NULL, " +
                "`dayTitle` TEXT NOT NULL, `startedAt` INTEGER, `completedAt` INTEGER NOT NULL, " +
                "`bodyweightLb` INTEGER)",
        )
        db.execSQL(
            "INSERT INTO `workout_session_new` (id, dayId, dayTitle, startedAt, completedAt, bodyweightLb) " +
                "SELECT id, dayId, dayTitle, startedAt, completedAt, NULLIF(bodyweightLb, 0) FROM `workout_session`",
        )
        // The copy seeds the new table's sqlite_sequence with the highest
        // SURVIVING id, but AUTOINCREMENT promises no reuse of any id ever
        // issued — carry the source table's high-water mark forward when
        // it's higher (sessions may have been deleted above the
        // survivors).
        db.execSQL(
            "INSERT INTO sqlite_sequence(name, seq) " +
                "SELECT 'workout_session_new', old.seq FROM sqlite_sequence AS old " +
                "WHERE old.name = 'workout_session' " +
                "AND NOT EXISTS (SELECT 1 FROM sqlite_sequence WHERE name = 'workout_session_new')",
        )
        db.execSQL(
            "UPDATE sqlite_sequence SET seq = " +
                "(SELECT old.seq FROM sqlite_sequence AS old WHERE old.name = 'workout_session') " +
                "WHERE name = 'workout_session_new' " +
                "AND seq < (SELECT old.seq FROM sqlite_sequence AS old WHERE old.name = 'workout_session')",
        )
        db.execSQL("DROP TABLE `workout_session`")
        db.execSQL("ALTER TABLE `workout_session_new` RENAME TO `workout_session`")
    }
}

/**
 * v4 → v5 (restore commit marker): one new single-row table, purely additive.
 * No existing table is touched, and an empty `restore_marker` is exactly what
 * "no restore is outstanding" means, so a device arriving here has nothing to
 * backfill.
 *
 * The table exists so a full restore's destructive transaction can record
 * *itself* — the one fact Room and DataStore can agree on afterwards; see
 * [cloud.trotter.log.strength.data.db.entity.RestoreMarkerEntity]. It is
 * absent from the full backup: it is recovery bookkeeping about this device
 * mid-restore, not something a user owns.
 */
val MIGRATION_4_5 = object : Migration(4, 5) {
    override fun migrate(db: SupportSQLiteDatabase) {
        db.execSQL(
            "CREATE TABLE IF NOT EXISTS `restore_marker` (" +
                "`id` INTEGER NOT NULL, `nonce` TEXT NOT NULL, PRIMARY KEY(`id`))",
        )
    }
}

/** v5 → v6 (cardio history): additive append-only cardio sessions. */
val MIGRATION_5_6 = object : Migration(5, 6) {
    override fun migrate(db: SupportSQLiteDatabase) {
        db.execSQL(
            "CREATE TABLE IF NOT EXISTS `cardio_session` (" +
                "`id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, `dayId` TEXT, " +
                "`mode` TEXT NOT NULL, `hard` INTEGER NOT NULL, `label` TEXT NOT NULL, " +
                "`startedAt` INTEGER NOT NULL, `completedAt` INTEGER NOT NULL, " +
                "`seconds` INTEGER NOT NULL, `stepsCompleted` INTEGER NOT NULL)",
        )
    }
}

/** v6 -> v7: classify program days; every existing day is a strength day. */
val MIGRATION_6_7 = object : Migration(6, 7) {
    override fun migrate(db: SupportSQLiteDatabase) {
        db.execSQL("ALTER TABLE program_day ADD COLUMN kind TEXT NOT NULL DEFAULT 'STRENGTH'")
    }
}

/** v7 → v8 (saved plans): the existing program becomes plan 1. */
val MIGRATION_7_8 = object : Migration(7, 8) {
    override fun migrate(db: SupportSQLiteDatabase) {
        db.execSQL(
            "CREATE TABLE IF NOT EXISTS `plan` (" +
                "`id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, `name` TEXT NOT NULL, " +
                "`origin` TEXT NOT NULL, `position` INTEGER NOT NULL, `createdAt` INTEGER NOT NULL, " +
                "`archived` INTEGER NOT NULL)",
        )
        db.execSQL(
            "INSERT INTO `plan` (id, name, origin, position, createdAt, archived) " +
                "SELECT 1, 'My plan', 'GENERATED', 0, ?, 0 " +
                "WHERE EXISTS (SELECT 1 FROM `program_day` LIMIT 1)",
            arrayOf(System.currentTimeMillis()),
        )

        db.execSQL(
            "CREATE TABLE IF NOT EXISTS `program_day_new` (" +
                "`planId` INTEGER NOT NULL, `dayId` TEXT NOT NULL, `position` INTEGER NOT NULL, " +
                "`title` TEXT NOT NULL, `emphasisLine` TEXT NOT NULL, `cardioJson` TEXT, " +
                "`kind` TEXT NOT NULL, PRIMARY KEY(`planId`, `dayId`))",
        )
        db.execSQL(
            "INSERT INTO `program_day_new` (planId, dayId, position, title, emphasisLine, cardioJson, kind) " +
                "SELECT 1, dayId, position, title, emphasisLine, cardioJson, kind FROM `program_day`",
        )
        db.execSQL("DROP TABLE `program_day`")
        db.execSQL("ALTER TABLE `program_day_new` RENAME TO `program_day`")
        db.execSQL("CREATE INDEX IF NOT EXISTS `index_program_day_planId` ON `program_day` (`planId`)")

        db.execSQL(
            "CREATE TABLE IF NOT EXISTS `program_exercise_new` (" +
                "`id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, `planId` INTEGER NOT NULL, " +
                "`dayId` TEXT NOT NULL, `position` INTEGER NOT NULL, `exerciseId` TEXT NOT NULL, " +
                "`isMain` INTEGER NOT NULL, `targetSets` INTEGER NOT NULL, " +
                "`repSchemeLabel` TEXT NOT NULL, `hasWarmupHint` INTEGER NOT NULL, " +
                "`supersetExerciseId` TEXT, `note` TEXT NOT NULL)",
        )
        db.execSQL(
            "INSERT INTO `program_exercise_new` (id, planId, dayId, position, exerciseId, isMain, " +
                "targetSets, repSchemeLabel, hasWarmupHint, supersetExerciseId, note) " +
                "SELECT id, 1, dayId, position, exerciseId, isMain, targetSets, repSchemeLabel, " +
                "hasWarmupHint, supersetExerciseId, note FROM `program_exercise`",
        )
        // Keep AUTOINCREMENT's old high-water mark even when its highest issued
        // exercise row had already been deleted before this migration.
        db.execSQL(
            "INSERT INTO sqlite_sequence(name, seq) " +
                "SELECT 'program_exercise_new', old.seq FROM sqlite_sequence AS old " +
                "WHERE old.name = 'program_exercise' " +
                "AND NOT EXISTS (SELECT 1 FROM sqlite_sequence WHERE name = 'program_exercise_new')",
        )
        db.execSQL(
            "UPDATE sqlite_sequence SET seq = " +
                "(SELECT old.seq FROM sqlite_sequence AS old WHERE old.name = 'program_exercise') " +
                "WHERE name = 'program_exercise_new' " +
                "AND seq < (SELECT old.seq FROM sqlite_sequence AS old WHERE old.name = 'program_exercise')",
        )
        db.execSQL("DROP INDEX IF EXISTS `index_program_exercise_dayId`")
        db.execSQL("DROP TABLE `program_exercise`")
        db.execSQL("ALTER TABLE `program_exercise_new` RENAME TO `program_exercise`")
        db.execSQL(
            "CREATE INDEX IF NOT EXISTS `index_program_exercise_planId_dayId` " +
                "ON `program_exercise` (`planId`, `dayId`)",
        )

        db.execSQL(
            "CREATE TABLE IF NOT EXISTS `exercise_log_new` (" +
                "`planId` INTEGER NOT NULL, `dayId` TEXT NOT NULL, `programExerciseId` INTEGER NOT NULL, " +
                "`slot` TEXT NOT NULL, `setsJson` TEXT NOT NULL, `checkDate` TEXT NOT NULL, " +
                "`updatedAt` INTEGER NOT NULL, " +
                "PRIMARY KEY(`planId`, `dayId`, `programExerciseId`, `slot`))",
        )
        db.execSQL(
            "INSERT INTO `exercise_log_new` (planId, dayId, programExerciseId, slot, setsJson, checkDate, updatedAt) " +
                "SELECT 1, dayId, programExerciseId, slot, setsJson, checkDate, updatedAt FROM `exercise_log`",
        )
        db.execSQL("DROP INDEX IF EXISTS `index_exercise_log_dayId`")
        db.execSQL("DROP TABLE `exercise_log`")
        db.execSQL("ALTER TABLE `exercise_log_new` RENAME TO `exercise_log`")
        db.execSQL(
            "CREATE INDEX IF NOT EXISTS `index_exercise_log_planId_dayId` " +
                "ON `exercise_log` (`planId`, `dayId`)",
        )

        db.execSQL("ALTER TABLE `workout_session` ADD COLUMN `planId` INTEGER")
        db.execSQL("ALTER TABLE `workout_session` ADD COLUMN `planName` TEXT")
        db.execSQL("ALTER TABLE `cardio_session` ADD COLUMN `planId` INTEGER")
        db.execSQL("ALTER TABLE `cardio_session` ADD COLUMN `planName` TEXT")
    }
}

/** v8 → v9: plan-owned generator inputs and rotation position. */
val MIGRATION_8_9 = object : Migration(8, 9) {
    override fun migrate(db: SupportSQLiteDatabase) {
        db.execSQL("ALTER TABLE plan ADD COLUMN recipeJson TEXT")
        db.execSQL("ALTER TABLE plan ADD COLUMN suggestedDayId TEXT")
    }
}

/** Authored targets are absent on all existing, generated slots. */
val MIGRATION_9_10 = object : Migration(9, 10) {
    override fun migrate(db: SupportSQLiteDatabase) {
        db.execSQL("ALTER TABLE program_exercise ADD COLUMN prescriptionJson TEXT")
    }
}

/** v10 → v11: authored cardio blocks; legacy suggestions remain unchanged. */
val MIGRATION_10_11 = object : Migration(10, 11) {
    override fun migrate(db: SupportSQLiteDatabase) {
        db.execSQL("ALTER TABLE program_day ADD COLUMN cardioBlockJson TEXT")
    }
}

/** v11 → v12: per-set cardio history; legacy sessions remain summaries. */
val MIGRATION_11_12 = object : Migration(11, 12) {
    override fun migrate(db: SupportSQLiteDatabase) {
        db.execSQL("ALTER TABLE cardio_session ADD COLUMN activity TEXT")
        db.execSQL(
            "CREATE TABLE IF NOT EXISTS `cardio_set_result` (" +
                "`id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, `cardioSessionId` INTEGER NOT NULL, " +
                "`position` INTEGER NOT NULL, `specJson` TEXT NOT NULL, `status` TEXT NOT NULL, " +
                "`elapsedSeconds` INTEGER NOT NULL, `metres` INTEGER, `distanceSource` TEXT)",
        )
        db.execSQL(
            "CREATE INDEX IF NOT EXISTS `index_cardio_set_result_cardioSessionId` " +
                "ON `cardio_set_result` (`cardioSessionId`)",
        )
    }
}

/** v12 → v13: workout runs. Additive; existing rows keep their meaning, and each day gets its run identity. */
val MIGRATION_12_13 = object : Migration(12, 13) {
    override fun migrate(db: SupportSQLiteDatabase) {
        db.execSQL("ALTER TABLE program_day ADD COLUMN nextRunId TEXT NOT NULL DEFAULT ''")
        db.execSQL("ALTER TABLE program_day ADD COLUMN closedAt INTEGER")
        db.execSQL("ALTER TABLE workout_session ADD COLUMN runId TEXT")
        db.execSQL("ALTER TABLE workout_session ADD COLUMN plannedJson TEXT")
        db.execSQL("CREATE UNIQUE INDEX IF NOT EXISTS `index_workout_session_runId` ON `workout_session` (`runId`)")
        db.execSQL("ALTER TABLE session_set ADD COLUMN trackPosition INTEGER")
        db.execSQL("ALTER TABLE session_set ADD COLUMN plannedIndex INTEGER")
        db.execSQL(
            "CREATE TABLE IF NOT EXISTS `workout_run` (`id` TEXT NOT NULL, `planId` INTEGER, `dayId` TEXT, " +
                "`dayTitle` TEXT NOT NULL, `planName` TEXT, `startedAt` INTEGER NOT NULL, PRIMARY KEY(`id`))",
        )
        db.execSQL(
            "CREATE TABLE IF NOT EXISTS `run_track` (`id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, " +
                "`runId` TEXT NOT NULL, `position` INTEGER NOT NULL, `programExerciseId` INTEGER, " +
                "`slot` TEXT NOT NULL, `exerciseId` TEXT NOT NULL, `retired` INTEGER NOT NULL DEFAULT 0, " +
                "`plannedJson` TEXT NOT NULL, `setsJson` TEXT NOT NULL, `updatedAt` INTEGER NOT NULL)",
        )
        db.execSQL("CREATE INDEX IF NOT EXISTS `index_run_track_runId` ON `run_track` (`runId`)")
        db.execSQL(
            "CREATE UNIQUE INDEX IF NOT EXISTS `index_run_track_runId_programExerciseId_slot_exerciseId` " +
                "ON `run_track` (`runId`, `programExerciseId`, `slot`, `exerciseId`)",
        )
        db.query("SELECT planId, dayId FROM program_day").use { cursor ->
            while (cursor.moveToNext()) {
                db.execSQL(
                    "UPDATE program_day SET nextRunId = ? WHERE planId = ? AND dayId = ?",
                    arrayOf(java.util.UUID.randomUUID().toString(), cursor.getLong(0), cursor.getString(1)),
                )
            }
        }
    }
}

/** v13 → v14: today's in-progress day becomes the open run; other unfinished days with ticks today are archived; working values lose their results and their date. */
fun migration13To14(today: () -> LocalDate, now: () -> Long, mint: () -> String): Migration = object : Migration(13, 14) {
    override fun migrate(db: SupportSQLiteDatabase) {
        fun <T> read(sql: String, row: (Cursor) -> T): List<T> = db.query(sql).use { cursor ->
            buildList { while (cursor.moveToNext()) add(row(cursor)) }
        }
        val logs = read("SELECT * FROM exercise_log") { c ->
            LegacyLog(c.long("planId"), c.string("dayId"), c.long("programExerciseId"), c.string("slot"),
                SetJson.decodeSets(c.string("setsJson")), c.string("checkDate"), c.long("updatedAt"))
        }
        val slots = read("SELECT * FROM program_exercise") { c ->
            ProgramExerciseEntity(c.long("id"), c.long("planId"), c.string("dayId"), c.int("position"),
                c.string("exerciseId"), SetStructure.fromLegacy(c.int("isMain") != 0).name, c.int("targetSets"),
                c.nullableString("supersetExerciseId"), c.string("note"),
                c.nullableString("prescriptionJson"))
        }
        val days = read("SELECT * FROM program_day") { c ->
            ProgramDayEntity(c.long("planId"), c.string("dayId"), c.int("position"), c.string("title"),
                c.string("emphasisLine"), c.nullableString("cardioJson"), c.string("kind"),
                c.nullableString("cardioBlockJson"), c.string("nextRunId"), c.nullableLong("closedAt"))
        }
        val plans = read("SELECT id, name FROM plan") { it.long("id") to it.string("name") }.toMap()
        val custom = read("SELECT id, name FROM custom_exercise") { it.string("id") to it.string("name") }.toMap()
        val open = db.query("SELECT planId, dayId FROM workout_run LIMIT 1").use {
            if (it.moveToFirst()) it.nullableLong("planId") to it.nullableString("dayId") else null
        }
        val result = LegacyLiveLogSplit.split(SplitInput(logs, slots, days, plans,
            { ExerciseLibrary.find(it)?.name ?: custom[it] ?: it }, today().toString(), now(), open, mint))
        db.execSQL(
            "CREATE TABLE IF NOT EXISTS `exercise_log_new` (" +
                "`planId` INTEGER NOT NULL, `dayId` TEXT NOT NULL, `programExerciseId` INTEGER NOT NULL, " +
                "`slot` TEXT NOT NULL, `setsJson` TEXT NOT NULL, `updatedAt` INTEGER NOT NULL, " +
                "PRIMARY KEY(`planId`, `dayId`, `programExerciseId`, `slot`))",
        )
        result.logs.forEach { log ->
            db.execSQL("INSERT INTO exercise_log_new VALUES (?, ?, ?, ?, ?, ?)",
                arrayOf<Any?>(log.planId, log.dayId, log.programExerciseId, log.slot, log.setsJson, log.updatedAt))
        }
        db.execSQL("DROP TABLE exercise_log")
        db.execSQL("ALTER TABLE exercise_log_new RENAME TO exercise_log")
        db.execSQL("CREATE INDEX IF NOT EXISTS `index_exercise_log_planId_dayId` ON `exercise_log` (`planId`, `dayId`)")
        result.run?.let { run ->
            db.execSQL("INSERT INTO workout_run (id, planId, dayId, dayTitle, planName, startedAt) VALUES (?, ?, ?, ?, ?, ?)",
                arrayOf<Any?>(run.id, run.planId, run.dayId, run.dayTitle, run.planName, run.startedAt))
        }
        result.tracks.forEach { track ->
            db.execSQL("INSERT INTO run_track (runId, position, programExerciseId, slot, exerciseId, retired, plannedJson, setsJson, updatedAt) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?)",
                arrayOf<Any?>(track.runId, track.position, track.programExerciseId, track.slot, track.exerciseId,
                    if (track.retired) 1 else 0, track.plannedJson, track.setsJson, track.updatedAt))
        }
        result.archived.forEach { archived ->
            val session = archived.session
            val values = ContentValues().apply {
                put("dayId", session.dayId)
                put("dayTitle", session.dayTitle)
                put("startedAt", session.startedAt)
                put("completedAt", session.completedAt)
                putNull("bodyweightLb")
                put("planId", session.planId)
                put("planName", session.planName)
                putNull("runId")
                putNull("plannedJson")
            }
            val id = db.insert("workout_session", SQLiteDatabase.CONFLICT_ABORT, values)
            archived.sets.forEach { set ->
                db.insert("session_set", SQLiteDatabase.CONFLICT_ABORT, ContentValues().apply {
                    put("sessionId", id)
                    put("exerciseId", set.exerciseId)
                    put("exerciseName", set.exerciseName)
                    put("slot", set.slot)
                    put("setIndex", set.setIndex)
                    put("kind", set.kind)
                    put("weightLb", set.weightLb)
                    put("reps", set.reps)
                    put("done", if (set.done) 1 else 0)
                    put("seconds", set.seconds)
                    put("startedAtMillis", set.startedAtMillis)
                    put("completedAtMillis", set.completedAtMillis)
                    putNull("trackPosition")
                    putNull("plannedIndex")
                })
            }
        }
        result.closes.forEach { close ->
            db.execSQL("UPDATE program_day SET nextRunId = ?, closedAt = ? WHERE planId = ? AND dayId = ?",
                arrayOf<Any?>(close.nextRunId, close.closedAt, close.planId, close.dayId))
        }
    }
}

val MIGRATION_13_14 = migration13To14({ LocalDate.now() }, System::currentTimeMillis) { UUID.randomUUID().toString() }

val MIGRATION_14_15 = object : Migration(14, 15) {
    override fun migrate(db: SupportSQLiteDatabase) {
        db.execSQL("ALTER TABLE program_exercise ADD COLUMN keepToPlan INTEGER NOT NULL DEFAULT 0")
        db.execSQL("UPDATE program_exercise SET keepToPlan = 1 WHERE prescriptionJson IS NOT NULL")
        db.execSQL("ALTER TABLE workout_session ADD COLUMN note TEXT NOT NULL DEFAULT ''")
    }
}

val MIGRATION_15_16 = object : Migration(15, 16) {
    override fun migrate(db: SupportSQLiteDatabase) {
        db.execSQL("ALTER TABLE plan ADD COLUMN onToday INTEGER NOT NULL DEFAULT 0")
    }
}

val MIGRATION_16_17 = object : Migration(16, 17) {
    override fun migrate(db: SupportSQLiteDatabase) {
        db.execSQL("ALTER TABLE run_track ADD COLUMN dropped INTEGER NOT NULL DEFAULT 0")
    }
}

val MIGRATION_17_18 = object : Migration(17, 18) {
    override fun migrate(db: SupportSQLiteDatabase) {
        db.execSQL(
            "CREATE TABLE IF NOT EXISTS `program_exercise_new` (" +
                "`id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, `planId` INTEGER NOT NULL, " +
                "`dayId` TEXT NOT NULL, `position` INTEGER NOT NULL, `exerciseId` TEXT NOT NULL, " +
                "`structure` TEXT NOT NULL, `targetSets` INTEGER NOT NULL, " +
                "`supersetExerciseId` TEXT, `note` TEXT NOT NULL, `prescriptionJson` TEXT, " +
                "`keepToPlan` INTEGER NOT NULL)",
        )
        db.execSQL(
            "INSERT INTO `program_exercise_new` (id, planId, dayId, position, exerciseId, structure, " +
                "targetSets, supersetExerciseId, note, prescriptionJson, keepToPlan) " +
                "SELECT id, planId, dayId, position, exerciseId, " +
                "CASE isMain WHEN 1 THEN 'RAMP_TOP_BACKOFF' ELSE 'STRAIGHT' END, " +
                "targetSets, supersetExerciseId, note, prescriptionJson, keepToPlan FROM `program_exercise`",
        )
        // Deleted slots can leave the AUTOINCREMENT high-water mark above every surviving id.
        db.execSQL(
            "INSERT INTO sqlite_sequence(name, seq) " +
                "SELECT 'program_exercise_new', old.seq FROM sqlite_sequence AS old " +
                "WHERE old.name = 'program_exercise' " +
                "AND NOT EXISTS (SELECT 1 FROM sqlite_sequence WHERE name = 'program_exercise_new')",
        )
        db.execSQL(
            "UPDATE sqlite_sequence SET seq = " +
                "(SELECT old.seq FROM sqlite_sequence AS old WHERE old.name = 'program_exercise') " +
                "WHERE name = 'program_exercise_new' " +
                "AND seq < (SELECT old.seq FROM sqlite_sequence AS old WHERE old.name = 'program_exercise')",
        )
        db.execSQL(
            "DELETE FROM sqlite_sequence WHERE name = 'program_exercise_new' " +
                "AND NOT EXISTS (SELECT 1 FROM sqlite_sequence WHERE name = 'program_exercise')",
        )
        db.execSQL("DROP TABLE `program_exercise`")
        db.execSQL("ALTER TABLE `program_exercise_new` RENAME TO `program_exercise`")
        db.execSQL(
            "CREATE INDEX IF NOT EXISTS `index_program_exercise_planId_dayId` " +
                "ON `program_exercise` (`planId`, `dayId`)",
        )
    }
}

val MIGRATION_18_19 = object : Migration(18, 19) {
    override fun migrate(db: SupportSQLiteDatabase) {
        db.execSQL(
            "CREATE TABLE `workout_session_new` (" +
                "`id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, `dayId` TEXT NOT NULL, " +
                "`dayTitle` TEXT NOT NULL, `startedAt` INTEGER, `completedAt` INTEGER NOT NULL, " +
                "`bodyweightLb` REAL, `planId` INTEGER, `planName` TEXT, `runId` TEXT, " +
                "`plannedJson` TEXT, `note` TEXT NOT NULL)",
        )
        db.execSQL("INSERT INTO `workout_session_new` SELECT * FROM `workout_session`")
        // Deleted sessions can leave the sequence above every surviving id.
        db.execSQL(
            "INSERT INTO sqlite_sequence(name, seq) " +
                "SELECT 'workout_session_new', old.seq FROM sqlite_sequence AS old " +
                "WHERE old.name = 'workout_session' " +
                "AND NOT EXISTS (SELECT 1 FROM sqlite_sequence WHERE name = 'workout_session_new')",
        )
        db.execSQL(
            "UPDATE sqlite_sequence SET seq = " +
                "(SELECT old.seq FROM sqlite_sequence AS old WHERE old.name = 'workout_session') " +
                "WHERE name = 'workout_session_new' " +
                "AND seq < (SELECT old.seq FROM sqlite_sequence AS old WHERE old.name = 'workout_session')",
        )
        db.execSQL(
            "DELETE FROM sqlite_sequence WHERE name = 'workout_session_new' " +
                "AND NOT EXISTS (SELECT 1 FROM sqlite_sequence WHERE name = 'workout_session')",
        )
        db.execSQL("DROP TABLE `workout_session`")
        db.execSQL("ALTER TABLE `workout_session_new` RENAME TO `workout_session`")
        db.execSQL("CREATE UNIQUE INDEX `index_workout_session_runId` ON `workout_session` (`runId`)")
    }
}

val MIGRATION_19_20 = object : Migration(19, 20) {
    override fun migrate(db: SupportSQLiteDatabase) {
        db.execSQL("ALTER TABLE program_exercise ADD COLUMN parkedLogsJson TEXT")
    }
}

val MIGRATION_20_21 = object : Migration(20, 21) {
    override fun migrate(db: SupportSQLiteDatabase) {
        db.execSQL("ALTER TABLE plan ADD COLUMN offerStrengthIncreases INTEGER NOT NULL DEFAULT 1")
        db.execSQL("ALTER TABLE plan ADD COLUMN offerCardioIncreases INTEGER NOT NULL DEFAULT 0")
        db.execSQL("ALTER TABLE program_day ADD COLUMN cardioWorkingJson TEXT")
        db.execSQL("ALTER TABLE program_day ADD COLUMN cardioKeepToPlan INTEGER NOT NULL DEFAULT 0")
        db.execSQL("ALTER TABLE program_day ADD COLUMN cardioProgressBy TEXT")
        db.execSQL("ALTER TABLE program_day ADD COLUMN cardioIncreasePercent INTEGER")
    }
}

val MIGRATION_21_22 = object : Migration(21, 22) {
    override fun migrate(db: SupportSQLiteDatabase) {
        db.execSQL("ALTER TABLE cardio_session ADD COLUMN note TEXT NOT NULL DEFAULT ''")
    }
}

val MIGRATION_22_23 = object : Migration(22, 23) {
    override fun migrate(db: SupportSQLiteDatabase) {
        db.execSQL("ALTER TABLE plan ADD COLUMN goalJson TEXT")
    }
}

val MIGRATION_23_24 = object : Migration(23, 24) {
    override fun migrate(db: SupportSQLiteDatabase) {
        db.execSQL("ALTER TABLE program_exercise ADD COLUMN noteUpdatedAt INTEGER DEFAULT NULL")
        db.execSQL("ALTER TABLE run_track ADD COLUMN note TEXT NOT NULL DEFAULT ''")
    }
}

/** v24 → v25 (wizard rebuild, design §4.1): additive columns only. Plan conversion is not here: it needs the exercise
 *  catalog and runs after the database opens ([PlanRepository.convertPlans]). */
val MIGRATION_24_25 = object : Migration(24, 25) {
    override fun migrate(db: SupportSQLiteDatabase) {
        db.execSQL("ALTER TABLE program_exercise ADD COLUMN ruleJson TEXT")
        db.execSQL("ALTER TABLE program_day ADD COLUMN cardioRuleJson TEXT")
        db.execSQL("ALTER TABLE session_set ADD COLUMN rir INTEGER")
        db.execSQL("ALTER TABLE cardio_session ADD COLUMN effort TEXT")
        db.execSQL("ALTER TABLE cardio_set_result ADD COLUMN metresAtEnd INTEGER")
        db.execSQL("ALTER TABLE cardio_set_result ADD COLUMN secondsAtEnd INTEGER")
        db.execSQL("ALTER TABLE cardio_set_result ADD COLUMN centis INTEGER")
        db.execSQL("ALTER TABLE cardio_set_result ADD COLUMN timingMethod TEXT")
        db.execSQL("ALTER TABLE cardio_set_result ADD COLUMN startProtocol TEXT")
        db.execSQL("ALTER TABLE plan ADD COLUMN settingsJson TEXT")
        db.execSQL("ALTER TABLE plan ADD COLUMN autoApply INTEGER NOT NULL DEFAULT 0")
        db.execSQL("ALTER TABLE plan ADD COLUMN lightCycleRemaining INTEGER NOT NULL DEFAULT 0")
        db.execSQL("ALTER TABLE plan ADD COLUMN deloadEveryCycles INTEGER")
        db.execSQL("ALTER TABLE plan ADD COLUMN cyclesCompleted INTEGER NOT NULL DEFAULT 0")
        db.execSQL("ALTER TABLE workout_session ADD COLUMN roughDay INTEGER NOT NULL DEFAULT 0")
        db.execSQL("ALTER TABLE workout_session ADD COLUMN progressionUndoJson TEXT")
    }
}

/** v25 → v26: a run track records how it opened (design §3.2 atStart). */
val MIGRATION_25_26 = object : Migration(25, 26) {
    override fun migrate(db: SupportSQLiteDatabase) {
        db.execSQL("ALTER TABLE run_track ADD COLUMN openingJson TEXT")
    }
}

/** v26 → v27: a superset partner keeps its own rule (design §3.2). */
val MIGRATION_26_27 = object : Migration(26, 27) {
    override fun migrate(db: SupportSQLiteDatabase) {
        db.execSQL("ALTER TABLE program_exercise ADD COLUMN partnerRuleJson TEXT")
    }
}

/** v27 → v28: a run row can be today's draft before Start. */
val MIGRATION_27_28 = object : Migration(27, 28) {
    override fun migrate(db: SupportSQLiteDatabase) {
        db.execSQL("ALTER TABLE workout_run ADD COLUMN draft INTEGER NOT NULL DEFAULT 0")
    }
}

/** v28 → v29: a session keeps whether its judgment wrote a cardio increase. */
val MIGRATION_28_29 = object : Migration(28, 29) {
    override fun migrate(db: SupportSQLiteDatabase) {
        db.execSQL("ALTER TABLE cardio_session ADD COLUMN increaseApplied INTEGER NOT NULL DEFAULT 0")
    }
}

/** v29 → v30: supplied readings carry their source through edits to the totals. */
val MIGRATION_29_30 = object : Migration(29, 30) {
    override fun migrate(db: SupportSQLiteDatabase) {
        db.execSQL("ALTER TABLE cardio_set_result ADD COLUMN readingSource TEXT DEFAULT NULL")
    }
}

private fun Cursor.string(name: String): String = getString(getColumnIndexOrThrow(name))
private fun Cursor.long(name: String): Long = getLong(getColumnIndexOrThrow(name))
private fun Cursor.int(name: String): Int = getInt(getColumnIndexOrThrow(name))
private fun Cursor.nullableString(name: String): String? = getColumnIndexOrThrow(name).let { if (isNull(it)) null else getString(it) }
private fun Cursor.nullableLong(name: String): Long? = getColumnIndexOrThrow(name).let { if (isNull(it)) null else getLong(it) }

/** v30 → v31: a cardio session can keep its route when the user turns on Save route. */
val MIGRATION_30_31 = object : Migration(30, 31) {
    override fun migrate(db: SupportSQLiteDatabase) {
        db.execSQL("CREATE TABLE IF NOT EXISTS `cardio_route` (`cardioSessionId` INTEGER NOT NULL, `pointsJson` TEXT NOT NULL, PRIMARY KEY(`cardioSessionId`))")
    }
}

val MIGRATION_31_32 = object : Migration(31, 32) {
    override fun migrate(db: SupportSQLiteDatabase) {
        db.execSQL("ALTER TABLE cardio_session ADD COLUMN progressionUndoJson TEXT")
    }
}

/** v32 → v33: archived sets keep both sides; older rows stay side unknown (#644). */
val MIGRATION_32_33 = object : Migration(32, 33) {
    override fun migrate(db: SupportSQLiteDatabase) {
        db.execSQL("ALTER TABLE session_set ADD COLUMN leftWeightLb REAL")
        db.execSQL("ALTER TABLE session_set ADD COLUMN leftReps INTEGER")
        db.execSQL("ALTER TABLE session_set ADD COLUMN leftSeconds INTEGER")
        db.execSQL("ALTER TABLE session_set ADD COLUMN rightWeightLb REAL")
        db.execSQL("ALTER TABLE session_set ADD COLUMN rightReps INTEGER")
        db.execSQL("ALTER TABLE session_set ADD COLUMN rightSeconds INTEGER")
    }
}

/** v33 → v34: a fitness-test goal beside the cardio goal, and results with their rules (#646). */
val MIGRATION_33_34 = object : Migration(33, 34) {
    override fun migrate(db: SupportSQLiteDatabase) {
        db.execSQL("ALTER TABLE plan ADD COLUMN testGoalJson TEXT")
        db.execSQL("CREATE TABLE IF NOT EXISTS `test_result` (`id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, `completedAt` INTEGER NOT NULL, `planId` INTEGER, `dayId` TEXT, `runId` TEXT, `programExerciseId` INTEGER, `setIndex` INTEGER, `exerciseId` TEXT NOT NULL, `eventId` TEXT NOT NULL, `eventVersion` INTEGER NOT NULL, `windowSeconds` INTEGER, `count` INTEGER, `seconds` INTEGER, `stop` TEXT NOT NULL, `rulesJson` TEXT NOT NULL)")
        db.execSQL("CREATE INDEX IF NOT EXISTS `index_test_result_eventId_eventVersion` ON `test_result` (`eventId`, `eventVersion`)")
    }
}

/** v34 → v35: console readouts; distance provenance stays in the existing text columns (#676). */
val MIGRATION_34_35 = object : Migration(34, 35) {
    override fun migrate(db: SupportSQLiteDatabase) {
        db.execSQL("ALTER TABLE cardio_session ADD COLUMN consoleJson TEXT")
    }
}
