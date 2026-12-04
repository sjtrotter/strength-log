package cloud.trotter.log.strength.data.db

import android.content.Context
import androidx.room.Database
import androidx.room.Room
import androidx.room.RoomDatabase
import cloud.trotter.log.strength.data.db.dao.CustomExerciseDao
import cloud.trotter.log.strength.data.db.dao.CardioRouteDao
import cloud.trotter.log.strength.data.db.dao.CardioSessionDao
import cloud.trotter.log.strength.data.db.dao.CardioSetResultDao
import cloud.trotter.log.strength.data.db.dao.PlanDao
import cloud.trotter.log.strength.data.db.dao.ProgramDao
import cloud.trotter.log.strength.data.db.dao.RestoreMarkerDao
import cloud.trotter.log.strength.data.db.dao.RunDao
import cloud.trotter.log.strength.data.db.dao.SessionDao
import cloud.trotter.log.strength.data.db.dao.TestResultDao
import cloud.trotter.log.strength.data.db.entity.CustomExerciseEntity
import cloud.trotter.log.strength.data.db.entity.CardioRouteEntity
import cloud.trotter.log.strength.data.db.entity.CardioSessionEntity
import cloud.trotter.log.strength.data.db.entity.CardioSetResultEntity
import cloud.trotter.log.strength.data.db.entity.ExerciseLogEntity
import cloud.trotter.log.strength.data.db.entity.PlanEntity
import cloud.trotter.log.strength.data.db.entity.ProgramDayEntity
import cloud.trotter.log.strength.data.db.entity.ProgramExerciseEntity
import cloud.trotter.log.strength.data.db.entity.RestoreMarkerEntity
import cloud.trotter.log.strength.data.db.entity.RunTrackEntity
import cloud.trotter.log.strength.data.db.entity.SessionSetEntity
import cloud.trotter.log.strength.data.db.entity.TestResultEntity
import cloud.trotter.log.strength.data.db.entity.WorkoutRunEntity
import cloud.trotter.log.strength.data.db.entity.WorkoutSessionEntity

@Database(
    entities = [
        ProgramDayEntity::class,
        ProgramExerciseEntity::class,
        ExerciseLogEntity::class,
        WorkoutSessionEntity::class,
        SessionSetEntity::class,
        CustomExerciseEntity::class,
        RestoreMarkerEntity::class,
        CardioSessionEntity::class,
        CardioRouteEntity::class,
        CardioSetResultEntity::class,
        PlanEntity::class,
        WorkoutRunEntity::class,
        RunTrackEntity::class,
        TestResultEntity::class,
    ],
    version = 35,
    exportSchema = true,
)
abstract class StrengthDatabase : RoomDatabase() {
    /** Open workout persistence. */
    abstract fun runDao(): RunDao

    abstract fun programDao(): ProgramDao
    abstract fun sessionDao(): SessionDao
    abstract fun customExerciseDao(): CustomExerciseDao
    abstract fun restoreMarkerDao(): RestoreMarkerDao
    abstract fun cardioSetResultDao(): CardioSetResultDao
    abstract fun cardioSessionDao(): CardioSessionDao
    abstract fun cardioRouteDao(): CardioRouteDao
    abstract fun planDao(): PlanDao
    abstract fun testResultDao(): TestResultDao

    companion object {
        private const val NAME = "strength.db"

        /**
         * Builds the app database. WAL is Room's default on API 16+ but we set it
         * explicitly to document the choice: it lets reads run concurrently with
         * the immediate per-mutation commits the persistence hardening requires
         * (PLAN.md A6).
         */
        fun build(context: Context): StrengthDatabase =
            Room.databaseBuilder(context.applicationContext, StrengthDatabase::class.java, NAME)
                .setJournalMode(JournalMode.WRITE_AHEAD_LOGGING)
                .addMigrations(
                    MIGRATION_1_2,
                    MIGRATION_2_3,
                    MIGRATION_3_4,
                    MIGRATION_4_5,
                    MIGRATION_5_6,
                    MIGRATION_6_7,
                    MIGRATION_7_8,
                    MIGRATION_8_9,
                    MIGRATION_9_10,
                    MIGRATION_10_11,
                    MIGRATION_11_12,
                    MIGRATION_12_13,
                    MIGRATION_13_14,
                    MIGRATION_14_15,
                    MIGRATION_15_16,
                    MIGRATION_16_17,
                    MIGRATION_17_18,
                    MIGRATION_18_19,
                    MIGRATION_19_20,
                    MIGRATION_20_21,
                    MIGRATION_21_22,
                    MIGRATION_22_23,
                    MIGRATION_23_24,
                    MIGRATION_24_25,
                    MIGRATION_25_26,
                    MIGRATION_26_27,
                    MIGRATION_27_28,
                    MIGRATION_28_29,
                    MIGRATION_29_30,
                    MIGRATION_30_31,
                    MIGRATION_31_32,
                    MIGRATION_32_33,
                    MIGRATION_33_34,
                    MIGRATION_34_35,
                )
                .build()
    }
}
