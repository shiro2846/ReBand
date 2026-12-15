package com.shiro.reband

import androidx.room.Dao
import androidx.room.Entity
import androidx.room.Index
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query

@Entity(
    tableName = "daily_summaries",
    primaryKeys = ["deviceKey", "epochDay"],
    indices = [Index(value = ["deviceKey", "epochDay"])]
)
data class DailySummaryEntity(
    val deviceKey: String,
    val epochDay: Long,
    val totalSteps: Long = 0L,
    val workoutCount: Int = 0,
    val workoutDistanceMeters: Double = 0.0,
    val workoutDurationSeconds: Int = 0,
    val workoutCalories: Int = 0,
    val workoutElevationGainMeters: Double = 0.0,
    val sleepDurationSeconds: Int = 0,
    val sleepAsleepSeconds: Int = 0,
    val sleepEfficiency: Int = 0,
    val sleepScore: Int = -1,
    val sleepCalories: Int = 0,
    val restingHeartRate: Int = 0,
    val minHeartRate: Int = 0,
    val updatedAt: Long = 0L
)

@Dao
interface DailySummaryDao {
    @Insert(onConflict = OnConflictStrategy.REPLACE)
    fun insertOrUpdateAll(summaries: List<DailySummaryEntity>)

    @Query("SELECT * FROM daily_summaries WHERE deviceKey = :deviceKey AND epochDay BETWEEN :startEpochDay AND :endEpochDay ORDER BY epochDay ASC")
    fun getSummariesBetween(deviceKey: String, startEpochDay: Long, endEpochDay: Long): List<DailySummaryEntity>

    @Query("SELECT * FROM daily_summaries WHERE deviceKey = :deviceKey ORDER BY epochDay ASC")
    fun getAllSummaries(deviceKey: String): List<DailySummaryEntity>

    @Query("SELECT * FROM daily_summaries WHERE epochDay >= :sinceEpochDay ORDER BY epochDay ASC")
    fun getAllSummariesSince(sinceEpochDay: Long): List<DailySummaryEntity>

    @Query("SELECT COUNT(*) FROM daily_summaries WHERE deviceKey = :deviceKey")
    fun getSummaryCount(deviceKey: String): Int

    @Query("DELETE FROM daily_summaries WHERE deviceKey = :deviceKey")
    fun deleteForDevice(deviceKey: String)
}
