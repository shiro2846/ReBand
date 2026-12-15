package com.shiro.reband

import androidx.health.connect.client.records.ExerciseSessionRecord
import androidx.health.connect.client.records.SleepSessionRecord
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.Instant

class HealthConnectSyncManagerTest {

    @Test
    fun testMapWorkoutTypeToExerciseType() {
        assertEquals(ExerciseSessionRecord.EXERCISE_TYPE_RUNNING, HealthConnectSyncManager.mapWorkoutTypeToExerciseType("Run"))
        assertEquals(ExerciseSessionRecord.EXERCISE_TYPE_RUNNING_TREADMILL, HealthConnectSyncManager.mapWorkoutTypeToExerciseType("Treadmill Run"))
        assertEquals(ExerciseSessionRecord.EXERCISE_TYPE_BIKING, HealthConnectSyncManager.mapWorkoutTypeToExerciseType("Bike"))
        assertEquals(ExerciseSessionRecord.EXERCISE_TYPE_WALKING, HealthConnectSyncManager.mapWorkoutTypeToExerciseType("Walk"))
        assertEquals(ExerciseSessionRecord.EXERCISE_TYPE_GOLF, HealthConnectSyncManager.mapWorkoutTypeToExerciseType("Golf"))
        assertEquals(ExerciseSessionRecord.EXERCISE_TYPE_STRENGTH_TRAINING, HealthConnectSyncManager.mapWorkoutTypeToExerciseType("Guided Workout"))
        assertEquals(ExerciseSessionRecord.EXERCISE_TYPE_OTHER_WORKOUT, HealthConnectSyncManager.mapWorkoutTypeToExerciseType("Exercise"))
    }

    @Test
    fun testBuildSleepStagesMergesContiguousRunsAndClamps() {
        val start = 1_700_000_000_000L
        val end = start + 60 * 60 * 1000L // 1 hour
        val samples = listOf(
            // Out-of-bounds sample ignored
            BandSleepSampleEntity("dev1", start - 60_000L, 60, "AWAKE"),
            // 0..20 min LIGHT
            BandSleepSampleEntity("dev1", start, 58, "LIGHT"),
            BandSleepSampleEntity("dev1", start + 10 * 60_000L, 56, "LIGHT"),
            // 20..45 min DEEP
            BandSleepSampleEntity("dev1", start + 20 * 60_000L, 52, "DEEP"),
            BandSleepSampleEntity("dev1", start + 35 * 60_000L, 51, "DEEP"),
            // 45..60 min AWAKE
            BandSleepSampleEntity("dev1", start + 45 * 60_000L, 64, "AWAKE"),
            // Null stage ignored
            BandSleepSampleEntity("dev1", start + 50 * 60_000L, 65, null)
        )

        val stages = HealthConnectSyncManager.buildSleepStages(start, end, samples)
        assertEquals(3, stages.size)

        assertEquals(SleepSessionRecord.STAGE_TYPE_LIGHT, stages[0].stage)
        assertEquals(Instant.ofEpochMilli(start), stages[0].startTime)
        assertEquals(Instant.ofEpochMilli(start + 20 * 60_000L), stages[0].endTime)

        assertEquals(SleepSessionRecord.STAGE_TYPE_DEEP, stages[1].stage)
        assertEquals(Instant.ofEpochMilli(start + 20 * 60_000L), stages[1].startTime)
        assertEquals(Instant.ofEpochMilli(start + 45 * 60_000L), stages[1].endTime)

        assertEquals(SleepSessionRecord.STAGE_TYPE_AWAKE, stages[2].stage)
        assertEquals(Instant.ofEpochMilli(start + 45 * 60_000L), stages[2].startTime)
        assertEquals(Instant.ofEpochMilli(end), stages[2].endTime)
    }

    @Test
    fun testBuildHeartRateRecordsBucketsAndFiltersInvalidBpm() {
        val base = 1_700_000_100_000L // aligned inside a 15-min bucket
        val bucket1 = (base / (15 * 60 * 1000L)) * (15 * 60 * 1000L)
        val bucket2 = bucket1 + 15 * 60 * 1000L
        val rows = listOf(
            HeartRateRecord(timestamp = bucket1 + 1_000L, bpm = 0, quality = 0),    // invalid
            HeartRateRecord(timestamp = bucket1 + 2_000L, bpm = 300, quality = 1),  // invalid
            HeartRateRecord(timestamp = bucket1 + 10_000L, bpm = 68, quality = 1),
            HeartRateRecord(timestamp = bucket1 + 10_000L, bpm = 68, quality = 1),  // duplicate ts
            HeartRateRecord(timestamp = bucket1 + 40_000L, bpm = 72, quality = 1),
            HeartRateRecord(timestamp = bucket2 + 5_000L, bpm = 85, quality = 1)
        )

        val hcRecords = HealthConnectSyncManager.buildHeartRateRecords(rows)
        assertEquals(2, hcRecords.size)
        assertEquals(2, hcRecords[0].samples.size)
        assertEquals(1, hcRecords[1].samples.size)
        assertTrue(hcRecords[0].metadata.clientRecordId!!.startsWith("reband:hr:"))
        assertEquals(85L, hcRecords[1].samples[0].beatsPerMinute)
    }

    @Test
    fun testSyncResultSummaryText() {
        assertEquals("Up to date (no new records)", HealthConnectSyncManager.SyncResult().toSummaryText())
        assertEquals("No permissions", HealthConnectSyncManager.SyncResult(error = "No permissions").toSummaryText())
        val summary = HealthConnectSyncManager.SyncResult(
            stepsDays = 5,
            sleepSessions = 3,
            workouts = 2,
            heartRateBuckets = 10,
            restingHrDays = 4,
            weightEntries = 1
        ).toSummaryText()
        assertEquals("Synced 5 steps, 3 sleep, 2 workouts, 14 HR, 1 weight", summary)
    }
}
