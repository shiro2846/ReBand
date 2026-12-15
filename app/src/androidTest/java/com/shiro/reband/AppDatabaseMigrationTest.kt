package com.shiro.reband

import android.content.Context
import androidx.room.Database
import androidx.room.Entity
import androidx.room.PrimaryKey
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.sqlite.db.SupportSQLiteDatabase
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith

@Entity(tableName = "heart_rate_records")
data class LegacyHeartRateRecord(@PrimaryKey(autoGenerate = true) val id: Long, val timestamp: Long, val bpm: Int, val quality: Int)

@Entity(tableName = "step_records")
data class LegacyStepRecord(@PrimaryKey(autoGenerate = true) val id: Long, val timestamp: Long, val totalSteps: Long)

@Database(
    entities = [
        SleepEpoch::class,
        LegacyHeartRateRecord::class,
        AccelRecord::class,
        GyroRecord::class,
        LegacyStepRecord::class,
        SkinTempRecord::class,
        BatteryRecord::class,
        BandTileEntity::class,
        TileSyncJournalEntity::class
    ],
    version = 5,
    exportSchema = false
)
abstract class LegacyVersionFiveDatabase : RoomDatabase()

@RunWith(AndroidJUnit4::class)
class AppDatabaseMigrationTest {
    @Test
    fun migrationPreservesExistingSensorTileAndSleepRows() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val databaseName = "sleep-migration-test.db"
        context.deleteDatabase(databaseName)

        val legacy = Room.databaseBuilder(context, LegacyVersionFiveDatabase::class.java, databaseName)
            .allowMainThreadQueries()
            .build()
        legacy.openHelper.writableDatabase.apply {
            execSQL("INSERT INTO heart_rate_records (timestamp, bpm, quality) VALUES (100, 72, 1)")
            execSQL("INSERT INTO accel_records (timestamp, x, y, z) VALUES (101, 0.1, 0.2, 0.3)")
            execSQL("INSERT INTO gyro_records (timestamp, x, y, z) VALUES (102, 0.4, 0.5, 0.6)")
            execSQL("INSERT INTO step_records (timestamp, totalSteps) VALUES (103, 123)")
            execSQL("INSERT INTO skin_temp_records (timestamp, tempCelsius) VALUES (104, 32.5)")
            execSQL("INSERT INTO battery_records (timestamp, percent) VALUES (105, 80)")
            execSQL("INSERT INTO sleep_epochs (timestamp, averageHeartRate, movementScore) VALUES (200, 60, 0.25)")
            execSQL("INSERT INTO band_tiles (deviceAddress, tileUuid, name, orderIndex, isEnabled, isBuiltIn, themeColor, settingsMask, rawDescriptor, rawIcons, recordType, updatedAt) VALUES ('device', 'uuid', 'Golf', 0, 1, 1, 0, 3, NULL, NULL, 'DESIRED', 300)")
            execSQL("INSERT INTO tile_sync_journal (deviceAddress, state, lastError, updatedAt) VALUES ('device', 'IDLE', NULL, 400)")
        }
        legacy.close()

        val upgraded = Room.databaseBuilder(context, AppDatabase::class.java, databaseName)
            .addMigrations(
                AppDatabase.MIGRATION_5_6, AppDatabase.MIGRATION_6_7,
                AppDatabase.MIGRATION_7_8, AppDatabase.MIGRATION_8_9,
                AppDatabase.MIGRATION_9_10, AppDatabase.MIGRATION_10_11, AppDatabase.MIGRATION_11_12, AppDatabase.MIGRATION_12_13, AppDatabase.MIGRATION_13_14, AppDatabase.MIGRATION_14_15, AppDatabase.MIGRATION_15_16, AppDatabase.MIGRATION_16_17
            )
            .allowMainThreadQueries()
            .build()
        val database = upgraded.openHelper.readableDatabase
        assertEquals(1, count(database, "heart_rate_records"))
        assertEquals(1, count(database, "accel_records"))
        assertEquals(1, count(database, "gyro_records"))
        assertEquals(1, count(database, "step_records"))
        assertNull(upgraded.sensorDao().getLatestLiveSteps("band", 0, 200))
        assertEquals(0, count(database, "archive_replay_revisions"))
        assertEquals(1, count(database, "skin_temp_records"))
        assertEquals(1, count(database, "battery_records"))
        assertEquals(1, count(database, "sleep_epochs"))
        assertEquals(1, count(database, "band_tiles"))
        assertEquals(1, count(database, "tile_sync_journal"))
        assertEquals(0, count(database, "sleep_log_archive"))
        assertEquals(0, count(database, "band_raw_observations"))
        upgraded.close()
        context.deleteDatabase(databaseName)
    }

    @Test
    fun migrationFromNineClearsFabricatedMetricsAndPreservesStoredSummaries() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val databaseName = "sleep-migration-nine-test.db"
        context.deleteDatabase(databaseName)
        val legacy = Room.databaseBuilder(context, LegacyVersionFiveDatabase::class.java, databaseName)
            .allowMainThreadQueries().build()
        legacy.openHelper.writableDatabase.apply {
            AppDatabase.MIGRATION_5_6.migrate(this)
            AppDatabase.MIGRATION_6_7.migrate(this)
            AppDatabase.MIGRATION_7_8.migrate(this)
            AppDatabase.MIGRATION_8_9.migrate(this)
            execSQL("INSERT INTO heart_rate_records (timestamp, bpm, quality) VALUES (100, 72, 1)")
            execSQL("INSERT INTO sleep_log_archive VALUES ('band', 1, 2, 54, 'raw.bin', 'hash', 400)")
            execSQL("""INSERT INTO band_sleep_sessions
                (deviceKey,startTime,endTime,durationSeconds,timesWokeUp,timeAwakeSeconds,
                 timeAsleepSeconds,caloriesBurned,restingHeartRate,timeToFallAsleepSeconds,
                 feeling,importedAt,restfulSleepSeconds,restlessSleepSeconds,lowestHeartRate,
                 peakHeartRate,isAutoDetected)
                VALUES ('band',1000000,29800000,28800,2,2880,25920,400,58,600,'Unknown',400,
                        4665,21255,54,82,0)""")
            version = 9
        }
        legacy.close()
        val upgraded = Room.databaseBuilder(context, AppDatabase::class.java, databaseName)
            .addMigrations(AppDatabase.MIGRATION_9_10, AppDatabase.MIGRATION_10_11, AppDatabase.MIGRATION_11_12, AppDatabase.MIGRATION_12_13, AppDatabase.MIGRATION_13_14, AppDatabase.MIGRATION_14_15, AppDatabase.MIGRATION_15_16, AppDatabase.MIGRATION_16_17).allowMainThreadQueries().build()
        try {
            val database = upgraded.openHelper.readableDatabase
            assertEquals(1, count(database, "heart_rate_records"))
            assertEquals(1, count(database, "sleep_log_archive"))
            val session = requireNotNull(upgraded.sleepDao().getLatestSleepSession("band"))
            assertEquals(25920L, session.timeAsleepSeconds)
            assertEquals(58L, session.restingHeartRate)
            assertEquals(0L, session.restfulSleepSeconds)
            assertEquals(0L, session.restlessSleepSeconds)
            assertEquals(0, session.lowestHeartRate)
            assertEquals(0, session.peakHeartRate)
            assertEquals(null, session.nativeEfficiency)
            assertEquals("LEGACY_UNVERIFIED", session.summarySource)
            assertEquals(0, count(database, "band_sleep_samples"))
            assertEquals(0, count(database, "band_raw_observations"))
        } finally {
            upgraded.close()
            context.deleteDatabase(databaseName)
        }
    }

    @Test
    fun migrationFromTenToElevenCreatesBandRawObservationsTable() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val databaseName = "sleep-migration-ten-to-eleven-test.db"
        context.deleteDatabase(databaseName)
        val legacy = Room.databaseBuilder(context, LegacyVersionFiveDatabase::class.java, databaseName)
            .allowMainThreadQueries().build()
        legacy.openHelper.writableDatabase.apply {
            AppDatabase.MIGRATION_5_6.migrate(this)
            AppDatabase.MIGRATION_6_7.migrate(this)
            AppDatabase.MIGRATION_7_8.migrate(this)
            AppDatabase.MIGRATION_8_9.migrate(this)
            AppDatabase.MIGRATION_9_10.migrate(this)
            version = 10
        }
        legacy.close()

        val upgraded = Room.databaseBuilder(context, AppDatabase::class.java, databaseName)
            .addMigrations(AppDatabase.MIGRATION_10_11, AppDatabase.MIGRATION_11_12, AppDatabase.MIGRATION_12_13, AppDatabase.MIGRATION_13_14, AppDatabase.MIGRATION_14_15, AppDatabase.MIGRATION_15_16, AppDatabase.MIGRATION_16_17)
            .allowMainThreadQueries().build()
        try {
            val database = upgraded.openHelper.readableDatabase
            assertEquals(0, count(database, "band_raw_observations"))
            val dao = upgraded.sleepDao()
            dao.insertRawObservations(
                listOf(
                    BandRawObservationEntity(
                        deviceKey = "band",
                        sequenceId = 1L,
                        streamTag = 0x80,
                        sampleIndexInSequence = 0,
                        timestamp = 1000L,
                        heartRateBpm = 60,
                        hrAccuracy = 9
                    )
                )
            )
            assertEquals(1, count(database, "band_raw_observations"))
            val obs = dao.getRawObservationsForSession("band", 500L, 1500L)
            assertEquals(1, obs.size)
            assertEquals(60, obs.first().heartRateBpm)
        } finally {
            upgraded.close()
            context.deleteDatabase(databaseName)
        }
    }

    @Test
    fun sampleQueriesIsolateDeviceAndUseExclusiveEndWithIdempotentWrites() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val database = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java)
            .allowMainThreadQueries().build()
        try {
            val dao = database.sleepDao()
            val samples = listOf(
                BandSleepSampleEntity("band", 200, 60),
                BandSleepSampleEntity("band", 100, 59, "ASLEEP"),
                BandSleepSampleEntity("band", 300, 61),
                BandSleepSampleEntity("other", 150, 70),
                BandSleepSampleEntity("band", 100, stage = "ASLEEP", source = "LOGGER")
            )
            dao.insertSamples(samples)
            dao.insertSamples(samples)
            val result = dao.getSamplesForSession("band", 100, 300)
            assertEquals(listOf(100L, 100L, 200L), result.map { it.timestamp })
            assertEquals(setOf("LIVE_BAND", "LOGGER"), result.take(2).map { it.source }.toSet())
            assertEquals(null, result.last().stage)
            assertEquals(emptyList<BandSleepSampleEntity>(), dao.getSamplesForSession("band", 300, 300))
        } finally {
            database.close()
        }
    }

    @Test
    fun migrationFromElevenPreservesSummariesAndArchivesAndAddsEvidence() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val name = "sleep-migration-eleven-test.db"
        context.deleteDatabase(name)
        val legacy = Room.databaseBuilder(context, LegacyVersionFiveDatabase::class.java, name)
            .allowMainThreadQueries().build()
        legacy.openHelper.writableDatabase.apply {
            AppDatabase.MIGRATION_5_6.migrate(this)
            AppDatabase.MIGRATION_6_7.migrate(this)
            AppDatabase.MIGRATION_7_8.migrate(this)
            AppDatabase.MIGRATION_8_9.migrate(this)
            AppDatabase.MIGRATION_9_10.migrate(this)
            AppDatabase.MIGRATION_10_11.migrate(this)
            execSQL("INSERT INTO heart_rate_records (timestamp,bpm,quality) VALUES (100,72,1)")
            execSQL("INSERT INTO sleep_log_archive VALUES ('band',1,2,54,'raw.bin','hash',400)")
            execSQL("""INSERT INTO band_sleep_sessions
                (deviceKey,startTime,endTime,durationSeconds,timesWokeUp,timeAwakeSeconds,
                 timeAsleepSeconds,caloriesBurned,restingHeartRate,timeToFallAsleepSeconds,
                 feeling,importedAt,nativeEfficiency,summarySource)
                VALUES ('band',1000000,29800000,28800,2,2880,25920,400,58,600,'Content',400,90,'FIRMWARE_SUMMARY')""")
            version = 11
        }
        legacy.close()
        val upgraded = Room.databaseBuilder(context, AppDatabase::class.java, name)
            .addMigrations(AppDatabase.MIGRATION_11_12, AppDatabase.MIGRATION_12_13, AppDatabase.MIGRATION_13_14, AppDatabase.MIGRATION_14_15, AppDatabase.MIGRATION_15_16, AppDatabase.MIGRATION_16_17).allowMainThreadQueries().build()
        try {
            assertEquals(1, count(upgraded.openHelper.readableDatabase,"heart_rate_records"))
            assertEquals(1, count(upgraded.openHelper.readableDatabase,"sleep_log_archive"))
            assertEquals(0, count(upgraded.openHelper.readableDatabase,"sleep_summary_evidence"))
            val session = requireNotNull(upgraded.sleepDao().getSleepSession("band",1000000))
            assertEquals(25920L, session.timeAsleepSeconds)
            assertEquals(90, session.nativeEfficiency)
            assertEquals("FIRMWARE_SUMMARY", session.summarySource)
            assertEquals(400L, session.importedAt)
        } finally { upgraded.close(); context.deleteDatabase(name) }
    }

    private fun count(database: SupportSQLiteDatabase, table: String): Int =
        database.query("SELECT COUNT(*) FROM `$table`").use { cursor ->
            check(cursor.moveToFirst())
            cursor.getInt(0)
        }

    @Test
    fun dailyStepsIgnoreOtherBandsArchiveAndPriorDays() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val db = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java).allowMainThreadQueries().build()
        try {
            val sensors = db.sensorDao()
            sensors.insertSteps(listOf(
                StepRecord(timestamp = 100, totalSteps = 42, deviceKey = "band", lifetimeSteps = 1100),
                StepRecord(timestamp = 200, totalSteps = 0, deviceKey = "band", lifetimeSteps = 1100),
                StepRecord(timestamp = 230, totalSteps = 2200, deviceKey = "band", archiveKey = "raw"),
                StepRecord(timestamp = 250, totalSteps = 17, deviceKey = "other", lifetimeSteps = 3100),
                StepRecord(timestamp = 270, totalSteps = 99)
            ))
            assertEquals(0L, sensors.getLatestLiveSteps("band", 150, 300)?.totalSteps)
            assertEquals(1100L, sensors.getLatestLiveSteps("band", 150, 300)?.lifetimeSteps)
            assertEquals(17L, sensors.getLatestLiveSteps("other", 150, 300)?.totalSteps)
            assertNull(sensors.getLatestLiveSteps("band", 201, 300))
        } finally {
            db.close()
        }
    }

    @Test
    fun replayRemovesLegacyDuplicatesAndFabricatedRowsButKeepsDeletions() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val db = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java).allowMainThreadQueries().build()
        try {
            val workouts = db.workoutDao()
            val ride = BandWorkoutSessionEntity("band_100", "band", "Biking", 100, 120100, 120)
            val alias = ride.copy(sessionId = "band_600", startTime = 600, workoutType = "Running")
            val unfinished = ride.copy(sessionId = "band_700", startTime = 700, endTime = 60700, durationSeconds = 60)
            val valid = ride.copy(sessionId = "band_800", startTime = 800, endTime = 60800, durationSeconds = 60,
                caloriesBurned = 20)
            workouts.insertWorkoutSessions(listOf(alias, unfinished, valid))
            workouts.deleteImportedWorkout(alias.sessionId)
            workouts.replayWorkouts(listOf(ride), emptyMap(), mapOf(alias.sessionId to ride.sessionId),
                setOf(unfinished.sessionId, valid.sessionId))
            workouts.replayWorkouts(listOf(ride), emptyMap())
            assertEquals(listOf(valid.sessionId), workouts.getWorkouts("band").map { it.sessionId })
        } finally {
            db.close()
        }
    }

    @Test
    fun replayBackfillsOlderStepsAndDoesNotRestoreDeletedWorkouts() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val db = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java).allowMainThreadQueries().build()
        try {
            val sensors = db.sensorDao()
            sensors.insertStep(StepRecord(timestamp = 200, totalSteps = 3))
            val archived = StepRecord(timestamp = 100, totalSteps = 90, archiveKey = "band:range:offset")
            repeat(2) { sensors.insertSteps(listOf(archived)) }
            assertEquals(listOf(100L, 200L), sensors.getStepsBetween(0, 300).map { it.timestamp })

            val workouts = db.workoutDao()
            val session = BandWorkoutSessionEntity("band_100", "band", "Running", 100, 200, 1)
            val points = mapOf(session.sessionId to listOf(WorkoutTrackpointEntity(sessionId = session.sessionId, timestamp = 150)))
            workouts.replayWorkouts(listOf(session), points)
            assertEquals(1, workouts.getTrackpointsForSession(session.sessionId).size)
            workouts.deleteImportedWorkout(session.sessionId)
            workouts.replayWorkouts(listOf(session), points)
            assertEquals(0, workouts.getWorkoutCount("band"))
            assertEquals(0, workouts.getTrackpointsForSession(session.sessionId).size)
        } finally {
            db.close()
        }
    }
}
