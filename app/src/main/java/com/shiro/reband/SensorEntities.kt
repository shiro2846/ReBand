package com.shiro.reband

import androidx.room.Entity
import androidx.room.Index
import androidx.room.PrimaryKey

@Entity(tableName = "heart_rate_records")
data class HeartRateRecord(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val timestamp: Long,
    val bpm: Int,
    val quality: Int,
    val deviceKey: String? = null
)

@Entity(tableName = "accel_records")
data class AccelRecord(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val timestamp: Long,
    val x: Float,
    val y: Float,
    val z: Float
)

@Entity(tableName = "gyro_records")
data class GyroRecord(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val timestamp: Long,
    val x: Float,
    val y: Float,
    val z: Float
)

@Entity(tableName = "step_records", indices = [
    Index(value = ["archiveKey"], unique = true),
    Index(value = ["deviceKey", "timestamp"])
])
data class StepRecord(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val timestamp: Long,
    val totalSteps: Long,
    val archiveKey: String? = null,
    val deviceKey: String? = null,
    val lifetimeSteps: Long? = null
)

@Entity(tableName = "skin_temp_records")
data class SkinTempRecord(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val timestamp: Long,
    val tempCelsius: Float
)

@Entity(tableName = "battery_records")
data class BatteryRecord(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val timestamp: Long,
    val percent: Int
)
