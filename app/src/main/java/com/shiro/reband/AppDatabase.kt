package com.shiro.reband

import android.content.Context
import androidx.room.Database
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase

@Database(
    entities = [
        SleepEpoch::class,
        RetiredSleepExport::class,
        HeartRateRecord::class,
        AccelRecord::class,
        GyroRecord::class,
        StepRecord::class,
        SkinTempRecord::class,
        BatteryRecord::class,
        BandTileEntity::class,
        TileSyncJournalEntity::class,
        SleepLogArchiveEntity::class,
        ArchiveReplayRevision::class,
        BandSleepSessionEntity::class,
        BandSleepSampleEntity::class,
        BandRawObservationEntity::class,
        SleepSummaryEvidenceEntity::class,
        BandWorkoutSessionEntity::class,
        WorkoutTrackpointEntity::class,
        DeletedWorkout::class,
        DailySummaryEntity::class,
        WeightEntryEntity::class
    ],
    version = 17,
    exportSchema = false
)
abstract class AppDatabase : RoomDatabase() {

    abstract fun sleepDao(): SleepDao
    abstract fun sensorDao(): SensorDataDao
    abstract fun bandTileDao(): BandTileDao
    abstract fun workoutDao(): WorkoutDao
    abstract fun dailySummaryDao(): DailySummaryDao
    abstract fun weightDao(): WeightDao

    companion object {
        val MIGRATION_5_6 = object : Migration(5, 6) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL(
                    """CREATE TABLE IF NOT EXISTS `sleep_log_archive` (
                        `deviceKey` TEXT NOT NULL,
                        `startSeq` INTEGER NOT NULL,
                        `endSeq` INTEGER NOT NULL,
                        `byteCount` INTEGER NOT NULL,
                        `fileName` TEXT NOT NULL,
                        `sha256` TEXT NOT NULL,
                        `importedAt` INTEGER NOT NULL,
                        PRIMARY KEY(`deviceKey`, `startSeq`, `endSeq`)
                    )""".trimIndent()
                )
                db.execSQL(
                    "CREATE INDEX IF NOT EXISTS `index_sleep_log_archive_deviceKey_importedAt` " +
                            "ON `sleep_log_archive` (`deviceKey`, `importedAt`)"
                )
            }
        }

        val MIGRATION_6_7 = object : Migration(6, 7) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL(
                    """CREATE TABLE IF NOT EXISTS `band_sleep_sessions` (
                        `deviceKey` TEXT NOT NULL,
                        `startTime` INTEGER NOT NULL,
                        `endTime` INTEGER NOT NULL,
                        `durationSeconds` INTEGER NOT NULL,
                        `timesWokeUp` INTEGER NOT NULL,
                        `timeAwakeSeconds` INTEGER NOT NULL,
                        `timeAsleepSeconds` INTEGER NOT NULL,
                        `caloriesBurned` INTEGER NOT NULL,
                        `restingHeartRate` INTEGER NOT NULL,
                        `timeToFallAsleepSeconds` INTEGER NOT NULL,
                        `feeling` TEXT NOT NULL,
                        `importedAt` INTEGER NOT NULL,
                        PRIMARY KEY(`deviceKey`, `startTime`)
                    )""".trimIndent()
                )
                db.execSQL(
                    "CREATE INDEX IF NOT EXISTS `index_band_sleep_sessions_deviceKey_startTime` " +
                            "ON `band_sleep_sessions` (`deviceKey`, `startTime`)"
                )
            }
        }

        val MIGRATION_7_8 = object : Migration(7, 8) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL(
                    """CREATE TABLE IF NOT EXISTS `band_workout_sessions` (
                        `sessionId` TEXT NOT NULL,
                        `deviceKey` TEXT NOT NULL,
                        `workoutType` TEXT NOT NULL,
                        `startTime` INTEGER NOT NULL,
                        `endTime` INTEGER NOT NULL,
                        `durationSeconds` INTEGER NOT NULL,
                        `distanceMeters` REAL NOT NULL,
                        `caloriesBurned` INTEGER NOT NULL,
                        `avgHeartRate` INTEGER NOT NULL,
                        `maxHeartRate` INTEGER NOT NULL,
                        `avgSpeedMps` REAL NOT NULL,
                        `maxSpeedMps` REAL NOT NULL,
                        `elevationGainMeters` REAL NOT NULL,
                        `hasGps` INTEGER NOT NULL,
                        `feeling` TEXT NOT NULL,
                        `trackpointCount` INTEGER NOT NULL,
                        `importedAt` INTEGER NOT NULL,
                        PRIMARY KEY(`sessionId`)
                    )""".trimIndent()
                )
                db.execSQL(
                    "CREATE INDEX IF NOT EXISTS `index_band_workout_sessions_deviceKey_startTime` " +
                            "ON `band_workout_sessions` (`deviceKey`, `startTime`)"
                )
                db.execSQL(
                    "CREATE INDEX IF NOT EXISTS `index_band_workout_sessions_startTime` " +
                            "ON `band_workout_sessions` (`startTime`)"
                )
                db.execSQL(
                    """CREATE TABLE IF NOT EXISTS `band_workout_trackpoints` (
                        `id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL,
                        `sessionId` TEXT NOT NULL,
                        `timestamp` INTEGER NOT NULL,
                        `latitude` REAL,
                        `longitude` REAL,
                        `altitudeMeters` REAL,
                        `heartRateBpm` INTEGER,
                        `speedMps` REAL,
                        `cadence` INTEGER,
                        `skinTempCelsius` REAL,
                        `gsrOhms` INTEGER
                    )""".trimIndent()
                )
                db.execSQL(
                    "CREATE INDEX IF NOT EXISTS `index_band_workout_trackpoints_sessionId_timestamp` " +
                            "ON `band_workout_trackpoints` (`sessionId`, `timestamp`)"
                )
                db.execSQL(
                    "CREATE INDEX IF NOT EXISTS `index_band_workout_trackpoints_timestamp` " +
                            "ON `band_workout_trackpoints` (`timestamp`)"
                )
            }
        }

        val MIGRATION_8_9 = object : Migration(8, 9) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE `band_sleep_sessions` ADD COLUMN `restfulSleepSeconds` INTEGER NOT NULL DEFAULT 0")
                db.execSQL("ALTER TABLE `band_sleep_sessions` ADD COLUMN `restlessSleepSeconds` INTEGER NOT NULL DEFAULT 0")
                db.execSQL("ALTER TABLE `band_sleep_sessions` ADD COLUMN `lowestHeartRate` INTEGER NOT NULL DEFAULT 0")
                db.execSQL("ALTER TABLE `band_sleep_sessions` ADD COLUMN `peakHeartRate` INTEGER NOT NULL DEFAULT 0")
                db.execSQL("ALTER TABLE `band_sleep_sessions` ADD COLUMN `isAutoDetected` INTEGER NOT NULL DEFAULT 0")
            }
        }

        val MIGRATION_9_10 = object : Migration(9, 10) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE `band_sleep_sessions` ADD COLUMN `nativeEfficiency` INTEGER")
                db.execSQL("ALTER TABLE `band_sleep_sessions` ADD COLUMN `summarySource` TEXT NOT NULL DEFAULT 'LEGACY_UNVERIFIED'")
                // These fields were previously synthesized from totals, not measured by the Band.
                db.execSQL("UPDATE `band_sleep_sessions` SET `restfulSleepSeconds` = 0, `restlessSleepSeconds` = 0, `lowestHeartRate` = 0, `peakHeartRate` = 0")
                db.execSQL(
                    """CREATE TABLE IF NOT EXISTS `band_sleep_samples` (
                        `deviceKey` TEXT NOT NULL,
                        `timestamp` INTEGER NOT NULL,
                        `heartRateBpm` INTEGER,
                        `stage` TEXT,
                        `source` TEXT NOT NULL,
                        PRIMARY KEY(`deviceKey`, `timestamp`, `source`)
                    )""".trimIndent()
                )
            }
        }

        val MIGRATION_10_11 = object : Migration(10, 11) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL(
                    """CREATE TABLE IF NOT EXISTS `band_raw_observations` (
                        `deviceKey` TEXT NOT NULL,
                        `sequenceId` INTEGER NOT NULL,
                        `streamTag` INTEGER NOT NULL,
                        `sampleIndexInSequence` INTEGER NOT NULL,
                        `timestamp` INTEGER NOT NULL,
                        `heartRateBpm` INTEGER,
                        `hrAccuracy` INTEGER,
                        `stepCount` INTEGER,
                        `stepDelta` INTEGER,
                        `skinTempCelsius` REAL,
                        `gsrOhms` INTEGER,
                        `sleepType` INTEGER,
                        `segmentType` INTEGER,
                        `markerAction` INTEGER,
                        `markerActivity` INTEGER,
                        `rawPayloadHex` TEXT,
                        PRIMARY KEY(`deviceKey`, `sequenceId`, `streamTag`, `sampleIndexInSequence`)
                    )""".trimIndent()
                )
                db.execSQL(
                    "CREATE INDEX IF NOT EXISTS `index_band_raw_observations_deviceKey_timestamp` " +
                            "ON `band_raw_observations` (`deviceKey`, `timestamp`)"
                )
                db.execSQL(
                    "CREATE INDEX IF NOT EXISTS `index_band_raw_observations_timestamp` " +
                            "ON `band_raw_observations` (`timestamp`)"
                )
            }
        }

        val MIGRATION_11_12 = object : Migration(11, 12) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("""CREATE TABLE IF NOT EXISTS `sleep_summary_evidence` (
                    `deviceKey` TEXT NOT NULL,
                    `payloadSha256` TEXT NOT NULL,
                    `sessionStartTime` INTEGER NOT NULL,
                    `sessionEndTime` INTEGER NOT NULL,
                    `summaryFingerprint` TEXT NOT NULL,
                    `payloadHex` TEXT NOT NULL,
                    `recordVersion` INTEGER NOT NULL,
                    `decoderVersion` TEXT NOT NULL,
                    `streamOffset` INTEGER NOT NULL,
                    `sourceLocationsJson` TEXT NOT NULL,
                    PRIMARY KEY(`deviceKey`, `payloadSha256`)
                )""".trimIndent())
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_sleep_summary_evidence_deviceKey_sessionStartTime` ON `sleep_summary_evidence` (`deviceKey`, `sessionStartTime`)")
            }
        }

        val MIGRATION_12_13 = object : Migration(12, 13) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE step_records ADD COLUMN archiveKey TEXT")
                db.execSQL("CREATE UNIQUE INDEX index_step_records_archiveKey ON step_records (archiveKey)")
                db.execSQL("CREATE TABLE deleted_workouts (sessionId TEXT NOT NULL PRIMARY KEY)")
            }
        }

        val MIGRATION_13_14 = object : Migration(13, 14) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE step_records ADD COLUMN deviceKey TEXT")
                db.execSQL("ALTER TABLE step_records ADD COLUMN lifetimeSteps INTEGER")
                db.execSQL("CREATE INDEX index_step_records_deviceKey_timestamp ON step_records (deviceKey, timestamp)")
                db.execSQL("CREATE TABLE archive_replay_revisions (deviceKey TEXT NOT NULL PRIMARY KEY, revision TEXT NOT NULL)")
            }
        }

        val MIGRATION_14_15 = object : Migration(14, 15) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL(
                    """CREATE TABLE IF NOT EXISTS `daily_summaries` (
                        `deviceKey` TEXT NOT NULL,
                        `epochDay` INTEGER NOT NULL,
                        `totalSteps` INTEGER NOT NULL,
                        `workoutCount` INTEGER NOT NULL,
                        `workoutDistanceMeters` REAL NOT NULL,
                        `workoutDurationSeconds` INTEGER NOT NULL,
                        `workoutCalories` INTEGER NOT NULL,
                        `workoutElevationGainMeters` REAL NOT NULL,
                        `sleepDurationSeconds` INTEGER NOT NULL,
                        `sleepAsleepSeconds` INTEGER NOT NULL,
                        `sleepEfficiency` INTEGER NOT NULL,
                        `sleepScore` INTEGER NOT NULL,
                        `sleepCalories` INTEGER NOT NULL,
                        `restingHeartRate` INTEGER NOT NULL,
                        `minHeartRate` INTEGER NOT NULL,
                        `updatedAt` INTEGER NOT NULL,
                        PRIMARY KEY(`deviceKey`, `epochDay`)
                    )""".trimIndent()
                )
                db.execSQL(
                    "CREATE INDEX IF NOT EXISTS `index_daily_summaries_deviceKey_epochDay` " +
                        "ON `daily_summaries` (`deviceKey`, `epochDay`)"
                )
            }
        }

        val MIGRATION_15_16 = object : Migration(15, 16) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL(
                    """CREATE TABLE IF NOT EXISTS `weight_entries` (
                        `id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL,
                        `timestamp` INTEGER NOT NULL,
                        `weightKg` REAL NOT NULL,
                        `note` TEXT NOT NULL
                    )""".trimIndent()
                )
                db.execSQL(
                    "CREATE INDEX IF NOT EXISTS `index_weight_entries_timestamp` " +
                        "ON `weight_entries` (`timestamp`)"
                )
            }
        }

        val MIGRATION_16_17 = object : Migration(16, 17) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE heart_rate_records ADD COLUMN deviceKey TEXT")
                db.execSQL("""UPDATE step_records SET deviceKey = substr(archiveKey, 1, instr(archiveKey, ':') - 1)
                    WHERE deviceKey IS NULL AND instr(archiveKey, ':') > 1""")
                db.execSQL("""CREATE TABLE retired_sleep_exports (deviceKey TEXT NOT NULL,
                    startTime INTEGER NOT NULL, PRIMARY KEY(deviceKey, startTime))""")
                db.execSQL("""INSERT INTO retired_sleep_exports SELECT a.deviceKey, a.startTime FROM band_sleep_sessions a
                    WHERE a.summarySource='AUTO_DETECTED_LOG' AND EXISTS (
                        SELECT 1 FROM band_sleep_sessions b WHERE a.deviceKey=b.deviceKey
                        AND b.summarySource IN ('FIRMWARE_SUMMARY','ARCHIVE_SUMMARY_V7')
                        AND a.startTime < b.endTime AND b.startTime < a.endTime)""")
                db.execSQL("""DELETE FROM band_sleep_sessions WHERE EXISTS (
                    SELECT 1 FROM retired_sleep_exports r WHERE r.deviceKey=band_sleep_sessions.deviceKey
                    AND r.startTime=band_sleep_sessions.startTime)""")
            }
        }

        internal fun openNamed(context: Context, name: String): AppDatabase = Room.databaseBuilder(
                    context.applicationContext,
                    AppDatabase::class.java,
                    name
                )
                    .addMigrations(MIGRATION_5_6, MIGRATION_6_7, MIGRATION_7_8, MIGRATION_8_9, MIGRATION_9_10, MIGRATION_10_11, MIGRATION_11_12, MIGRATION_12_13, MIGRATION_13_14, MIGRATION_14_15, MIGRATION_15_16, MIGRATION_16_17)
                    .build()

        @Volatile
        private var INSTANCE: AppDatabase? = null

        fun getDatabase(context: Context): AppDatabase {
            return INSTANCE ?: synchronized(this) {
                INSTANCE?.let { return it }
                val instance = openNamed(context, "band_sleep_database")
                INSTANCE = instance
                instance
            }
        }
    }
}
