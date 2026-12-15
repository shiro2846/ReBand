package com.shiro.reband

import androidx.room.Entity
import androidx.room.Index
import androidx.room.PrimaryKey

@Entity(
    tableName = "band_workout_sessions",
    primaryKeys = ["sessionId"],
    indices = [
        Index(value = ["deviceKey", "startTime"]),
        Index(value = ["startTime"])
    ]
)
data class BandWorkoutSessionEntity(
    val sessionId: String,
    val deviceKey: String,
    val workoutType: String,
    val startTime: Long,                 // Epoch millis
    val endTime: Long,                   // Epoch millis
    val durationSeconds: Long,
    val distanceMeters: Double = 0.0,
    val caloriesBurned: Int = 0,
    val avgHeartRate: Int = 0,
    val maxHeartRate: Int = 0,
    val avgSpeedMps: Double = 0.0,
    val maxSpeedMps: Double = 0.0,
    val elevationGainMeters: Double = 0.0,
    val hasGps: Boolean = false,
    val feeling: String = "Normal",
    val trackpointCount: Int = 0,
    val importedAt: Long = System.currentTimeMillis()
) {
    val durationMinutes: Long get() = durationSeconds / 60
    val distanceKm: Double get() = distanceMeters / 1000.0
    val distanceMiles: Double get() = distanceMeters / 1609.344
    val avgPaceMinPerKm: String
        get() {
            if (avgSpeedMps <= 0.0) return "--"
            val secPerKm = (1000.0 / avgSpeedMps).toInt()
            val min = secPerKm / 60
            val sec = secPerKm % 60
            return "%d:%02d".format(min, sec)
        }
}

@Entity(
    tableName = "band_workout_trackpoints",
    indices = [
        Index(value = ["sessionId", "timestamp"]),
        Index(value = ["timestamp"])
    ]
)
data class WorkoutTrackpointEntity(
    @PrimaryKey(autoGenerate = true)
    val id: Long = 0,
    val sessionId: String,
    val timestamp: Long,                 // Epoch millis
    val latitude: Double? = null,
    val longitude: Double? = null,
    val altitudeMeters: Double? = null,
    val heartRateBpm: Int? = null,
    val speedMps: Double? = null,
    val cadence: Int? = null,
    val skinTempCelsius: Double? = null,
    val gsrOhms: Long? = null
)

data class BandRunStatistics(
    val timestamp: Long,
    val version: Int,
    val durationSeconds: Long,
    val distanceMeters: Double,
    val avgPaceSecondsPerMeter: Double,
    val bestSplitSeconds: Long,
    val calories: Long,
    val avgHeartrate: Long,
    val maxHeartrate: Long,
    val endTime: Long,
    val feeling: FeelingType
) {
    val distanceKm: Double get() = distanceMeters / 1000.0
    val distanceMiles: Double get() = distanceMeters / 1609.344
    val durationMinutes: Long get() = durationSeconds / 60
}

data class BandWorkoutStatistics(
    val timestamp: Long,
    val version: Int,
    val durationSeconds: Long,
    val calories: Long,
    val avgHeartrate: Long,
    val maxHeartrate: Long,
    val endTime: Long,
    val feeling: FeelingType
) {
    val durationMinutes: Long get() = durationSeconds / 60
}

@Entity(tableName = "deleted_workouts")
data class DeletedWorkout(@PrimaryKey val sessionId: String)
