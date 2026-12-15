package com.shiro.reband

import androidx.room.Entity
import androidx.room.PrimaryKey

@Entity(tableName = "sleep_epochs")
data class SleepEpoch(
    @PrimaryKey val timestamp: Long, // The exact minute this epoch represents
    val averageHeartRate: Int,       // The mean BPM over this 60 seconds
    val movementScore: Float         // The aggregated accelerometer variance
)