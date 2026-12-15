package com.shiro.reband

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.Transaction
import kotlinx.coroutines.flow.Flow

@Dao
interface WorkoutDao {
    @Insert(onConflict = OnConflictStrategy.REPLACE)
    fun insertWorkoutSession(session: BandWorkoutSessionEntity): Long

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    fun insertWorkoutSessions(sessions: List<BandWorkoutSessionEntity>)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    fun insertTrackpoints(trackpoints: List<WorkoutTrackpointEntity>)

    @Query("SELECT * FROM band_workout_sessions WHERE deviceKey = :deviceKey ORDER BY startTime DESC")
    fun getWorkouts(deviceKey: String): List<BandWorkoutSessionEntity>

    @Query("SELECT * FROM band_workout_sessions ORDER BY startTime DESC")
    fun getAllWorkouts(): List<BandWorkoutSessionEntity>

    @Query("SELECT * FROM band_workout_sessions WHERE deviceKey = :deviceKey ORDER BY startTime DESC")
    fun getWorkoutsFlow(deviceKey: String): Flow<List<BandWorkoutSessionEntity>>

    @Query("SELECT * FROM band_workout_sessions WHERE deviceKey = :deviceKey ORDER BY startTime DESC LIMIT 1")
    fun getLatestWorkout(deviceKey: String): BandWorkoutSessionEntity?

    @Query("SELECT * FROM band_workout_trackpoints WHERE sessionId = :sessionId ORDER BY timestamp ASC")
    fun getTrackpointsForSession(sessionId: String): List<WorkoutTrackpointEntity>

    @Query("DELETE FROM band_workout_sessions WHERE sessionId = :sessionId")
    fun deleteWorkoutSession(sessionId: String)

    @Query("""
        DELETE FROM band_workout_sessions
        WHERE sessionId = :sessionId AND endTime = startTime + 60000 AND durationSeconds = 60
              AND distanceMeters = 0 AND caloriesBurned = 0 AND maxSpeedMps = 0 AND elevationGainMeters = 0
    """)
    fun deleteLegacyUnfinishedWorkout(sessionId: String): Int

    @Query("DELETE FROM band_workout_trackpoints WHERE sessionId = :sessionId")
    fun deleteTrackpointsForSession(sessionId: String)

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    fun rememberDeletedWorkout(workout: DeletedWorkout)

    @Query("SELECT sessionId FROM deleted_workouts")
    fun getDeletedWorkoutIds(): List<String>

    @Transaction
    fun deleteImportedWorkout(sessionId: String) {
        rememberDeletedWorkout(DeletedWorkout(sessionId))
        deleteWorkoutSession(sessionId)
        deleteTrackpointsForSession(sessionId)
    }

    @Transaction
    fun replayWorkouts(
        sessions: List<BandWorkoutSessionEntity>,
        trackpoints: Map<String, @JvmSuppressWildcards List<WorkoutTrackpointEntity>>,
        summaryAliases: Map<String, String> = emptyMap(),
        unconfirmedIds: Set<String> = emptySet()
    ) {
        val deleted = getDeletedWorkoutIds().toMutableSet()
        for ((alias, canonical) in summaryAliases) {
            if (alias in deleted && deleted.add(canonical)) deleteImportedWorkout(canonical)
            deleteWorkoutSession(alias)
            deleteTrackpointsForSession(alias)
        }
        for (id in unconfirmedIds) {
            if (deleteLegacyUnfinishedWorkout(id) > 0) deleteTrackpointsForSession(id)
        }
        val kept = sessions.filter { it.sessionId !in deleted }
        insertWorkoutSessions(kept)
        for (session in kept) {
            val points = trackpoints[session.sessionId] ?: continue
            deleteTrackpointsForSession(session.sessionId)
            insertTrackpoints(points)
        }
    }

    @Query("SELECT COUNT(*) FROM band_workout_sessions WHERE deviceKey = :deviceKey")
    fun getWorkoutCount(deviceKey: String): Int
}
