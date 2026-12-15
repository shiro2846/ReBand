package com.shiro.reband

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.Transaction
import kotlinx.coroutines.flow.Flow

@Dao
interface SensorDataDao {

    // ── Heart Rate ─────────────────────────────────────────────────────

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    fun insertHeartRate(record: HeartRateRecord)

    @Query("SELECT * FROM heart_rate_records ORDER BY timestamp DESC LIMIT :limit")
    fun getRecentHeartRates(limit: Int = 60): List<HeartRateRecord>

    @Query("SELECT * FROM heart_rate_records WHERE timestamp BETWEEN :start AND :end ORDER BY timestamp ASC")
    fun getHeartRatesBetween(start: Long, end: Long): List<HeartRateRecord>

    @Query("SELECT * FROM heart_rate_records ORDER BY timestamp DESC LIMIT 120")
    fun getRecentHeartRatesFlow(): Flow<List<HeartRateRecord>>

    @Query("SELECT * FROM heart_rate_records WHERE bpm > 0 ORDER BY timestamp DESC LIMIT 1")
    fun getLatestHeartRate(): HeartRateRecord?

    // ── Accelerometer ──────────────────────────────────────────────────

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    fun insertAccel(record: AccelRecord)

    @Query("SELECT * FROM accel_records ORDER BY timestamp DESC LIMIT :limit")
    fun getRecentAccel(limit: Int = 60): List<AccelRecord>

    @Query("SELECT * FROM accel_records WHERE timestamp BETWEEN :start AND :end ORDER BY timestamp ASC")
    fun getAccelBetween(start: Long, end: Long): List<AccelRecord>

    // ── Gyroscope ──────────────────────────────────────────────────────

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    fun insertGyro(record: GyroRecord)

    @Query("SELECT * FROM gyro_records ORDER BY timestamp DESC LIMIT :limit")
    fun getRecentGyro(limit: Int = 60): List<GyroRecord>

    // ── Steps ──────────────────────────────────────────────────────────

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    fun insertStep(record: StepRecord)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    fun insertSteps(records: List<StepRecord>)

    @Query("SELECT * FROM step_records ORDER BY timestamp DESC LIMIT :limit")
    fun getRecentSteps(limit: Int = 60): List<StepRecord>

    @Query("""
        SELECT * FROM step_records
        WHERE deviceKey = :deviceKey AND archiveKey IS NULL AND timestamp BETWEEN :start AND :now
        ORDER BY timestamp DESC, id DESC LIMIT 1
    """)
    fun getLatestLiveSteps(deviceKey: String, start: Long, now: Long): StepRecord?

    @Query("SELECT * FROM step_records WHERE timestamp BETWEEN :start AND :end ORDER BY timestamp ASC")
    fun getStepsBetween(start: Long, end: Long): List<StepRecord>

    // ── Skin Temperature ───────────────────────────────────────────────

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    fun insertSkinTemp(record: SkinTempRecord)

    @Query("""SELECT MIN(id) AS id, MAX(timestamp) AS timestamp, AVG(tempCelsius) AS tempCelsius
        FROM skin_temp_records WHERE timestamp BETWEEN :start AND :end AND tempCelsius BETWEEN 20 AND 45
        GROUP BY date(timestamp / 1000, 'unixepoch', 'localtime') ORDER BY MAX(timestamp) DESC""")
    fun dailySkinTemperatures(start: Long, end: Long): List<SkinTempRecord>

    @Query("SELECT * FROM skin_temp_records ORDER BY timestamp DESC LIMIT :limit")
    fun getRecentSkinTemp(limit: Int = 60): List<SkinTempRecord>

    @Query("SELECT * FROM skin_temp_records WHERE tempCelsius BETWEEN 20 AND 45 ORDER BY timestamp DESC LIMIT 1")
    fun getLatestSkinTemp(): SkinTempRecord?

    // ── Battery ────────────────────────────────────────────────────────

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    fun insertBattery(record: BatteryRecord)

    @Query("SELECT * FROM battery_records ORDER BY timestamp DESC LIMIT :limit")
    fun getRecentBattery(limit: Int = 60): List<BatteryRecord>

    // ── Counts & Metrics ────────────────────────────────────────────────

    @Query("SELECT COUNT(*) FROM heart_rate_records")
    fun getHeartRateCount(): Long

    @Query("SELECT COUNT(*) FROM accel_records")
    fun getAccelCount(): Long

    @Query("SELECT COUNT(*) FROM gyro_records")
    fun getGyroCount(): Long

    @Query("SELECT COUNT(*) FROM step_records")
    fun getStepCount(): Long

    @Query("SELECT COUNT(*) FROM skin_temp_records")
    fun getSkinTempCount(): Long

    @Query("SELECT COUNT(*) FROM battery_records")
    fun getBatteryCount(): Long

    // ── Cleanup ────────────────────────────────────────────────────────

    @Query("DELETE FROM heart_rate_records")
    fun nukeHeartRates()

    @Query("DELETE FROM accel_records")
    fun nukeAccel()

    @Query("DELETE FROM gyro_records")
    fun nukeGyro()

    @Query("DELETE FROM step_records")
    fun nukeSteps()

    @Query("DELETE FROM skin_temp_records")
    fun nukeSkinTemp()

    @Query("DELETE FROM battery_records")
    fun nukeBattery()

    @Query("DELETE FROM heart_rate_records WHERE timestamp < :cutoffMillis")
    fun deleteHeartRatesOlderThan(cutoffMillis: Long)

    @Query("DELETE FROM accel_records WHERE timestamp < :cutoffMillis")
    fun deleteAccelOlderThan(cutoffMillis: Long)

    @Query("DELETE FROM gyro_records WHERE timestamp < :cutoffMillis")
    fun deleteGyroOlderThan(cutoffMillis: Long)

    @Query("DELETE FROM step_records WHERE archiveKey IS NULL AND timestamp < :cutoffMillis")
    fun deleteLiveStepsOlderThan(cutoffMillis: Long)

    @Query("DELETE FROM skin_temp_records WHERE timestamp < :cutoffMillis")
    fun deleteSkinTempOlderThan(cutoffMillis: Long)

    @Query("DELETE FROM battery_records WHERE timestamp < :cutoffMillis")
    fun deleteBatteryOlderThan(cutoffMillis: Long)

    @Transaction
    fun pruneLiveTelemetryOlderThan(cutoffMillis: Long) {
        deleteHeartRatesOlderThan(cutoffMillis)
        deleteAccelOlderThan(cutoffMillis)
        deleteGyroOlderThan(cutoffMillis)
        deleteLiveStepsOlderThan(cutoffMillis)
        deleteSkinTempOlderThan(cutoffMillis)
        deleteBatteryOlderThan(cutoffMillis)
    }

    @Transaction
    fun clearAllData() {
        nukeHeartRates()
        nukeAccel()
        nukeGyro()
        nukeSteps()
        nukeSkinTemp()
        nukeBattery()
    }
}

