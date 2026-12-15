package com.shiro.reband

import android.content.Context
import android.content.SharedPreferences
import android.util.Log
import androidx.health.connect.client.HealthConnectClient
import androidx.health.connect.client.permission.HealthPermission
import androidx.health.connect.client.records.DistanceRecord
import androidx.health.connect.client.records.ExerciseSessionRecord
import androidx.health.connect.client.records.HeartRateRecord as HcHeartRateRecord
import androidx.health.connect.client.records.Record
import androidx.health.connect.client.records.RestingHeartRateRecord
import androidx.health.connect.client.records.SleepSessionRecord
import androidx.health.connect.client.records.StepsRecord
import androidx.health.connect.client.records.TotalCaloriesBurnedRecord
import androidx.health.connect.client.records.WeightRecord
import androidx.health.connect.client.records.metadata.Device
import androidx.health.connect.client.records.metadata.Metadata
import androidx.health.connect.client.units.Energy
import androidx.health.connect.client.units.Length
import androidx.health.connect.client.units.Mass
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.ZoneOffset
import java.util.Locale
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong

/**
 * Syncs Microsoft Band health data (steps, heart rate, resting HR, sleep sessions & stages,
 * workouts + distance/calories, and weight check-ins) to Android Health Connect.
 *
 * Uses deterministic clientRecordIds so repeated syncs upsert cleanly without duplicates.
 * On Android 14+, Health Connect is built into AOSP (local on-device, no Google Play Services required).
 */
object HealthConnectSyncManager {

    private const val TAG = "HealthConnectSync"
    const val PREFS_NAME = "health_connect_prefs"
    const val PREF_ENABLED = "hc_sync_enabled"
    const val PREF_LAST_SYNC_MS = "hc_last_sync_ms"
    const val PREF_LAST_SYNC_SUMMARY = "hc_last_sync_summary"

    private const val AUTO_SYNC_DEBOUNCE_MS = 10 * 60 * 1000L // 10 minutes
    private const val INSERT_BATCH_SIZE = 100
    private const val HR_BUCKET_MS = 15 * 60 * 1000L // 15-minute buckets

    private val syncInProgress = AtomicBoolean(false)
    private val lastAutoSyncAttemptMs = AtomicLong(0L)

    enum class Availability {
        AVAILABLE,
        UPDATE_REQUIRED,
        UNAVAILABLE
    }

    data class SyncResult(
        val stepsDays: Int = 0,
        val heartRateBuckets: Int = 0,
        val restingHrDays: Int = 0,
        val sleepSessions: Int = 0,
        val workouts: Int = 0,
        val weightEntries: Int = 0,
        val error: String? = null
    ) {
        val totalRecords: Int
            get() = stepsDays + heartRateBuckets + restingHrDays + sleepSessions + workouts + weightEntries

        fun toSummaryText(): String {
            if (error != null) return error
            if (totalRecords == 0) return "Up to date (no new records)"
            val parts = buildList {
                if (stepsDays > 0) add("$stepsDays steps")
                if (sleepSessions > 0) add("$sleepSessions sleep")
                if (workouts > 0) add("$workouts workouts")
                if (heartRateBuckets > 0 || restingHrDays > 0) add("${heartRateBuckets + restingHrDays} HR")
                if (weightEntries > 0) add("$weightEntries weight")
            }
            return "Synced ${parts.joinToString(", ")}"
        }
    }

    val REQUIRED_PERMISSIONS: Set<String> = setOf(
        HealthPermission.getWritePermission(StepsRecord::class),
        HealthPermission.getWritePermission(HcHeartRateRecord::class),
        HealthPermission.getWritePermission(RestingHeartRateRecord::class),
        HealthPermission.getWritePermission(SleepSessionRecord::class),
        HealthPermission.getWritePermission(ExerciseSessionRecord::class),
        HealthPermission.getWritePermission(DistanceRecord::class),
        HealthPermission.getWritePermission(TotalCaloriesBurnedRecord::class),
        HealthPermission.getWritePermission(WeightRecord::class)
    )

    private val bandDevice = Device(
        manufacturer = "Microsoft",
        model = "Band",
        type = Device.TYPE_WATCH
    )

    fun getPrefs(context: Context): SharedPreferences =
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    fun isEnabled(context: Context): Boolean =
        getPrefs(context).getBoolean(PREF_ENABLED, false)

    fun setEnabled(context: Context, enabled: Boolean) {
        getPrefs(context).edit().putBoolean(PREF_ENABLED, enabled).apply()
    }

    fun getLastSyncSummary(context: Context): String =
        getPrefs(context).getString(PREF_LAST_SYNC_SUMMARY, "") ?: ""

    fun getLastSyncMs(context: Context): Long =
        getPrefs(context).getLong(PREF_LAST_SYNC_MS, 0L)

    fun getAvailability(context: Context): Availability {
        return try {
            when (HealthConnectClient.getSdkStatus(context)) {
                HealthConnectClient.SDK_AVAILABLE -> Availability.AVAILABLE
                HealthConnectClient.SDK_UNAVAILABLE_PROVIDER_UPDATE_REQUIRED -> Availability.UPDATE_REQUIRED
                else -> Availability.UNAVAILABLE
            }
        } catch (e: Throwable) {
            Log.w(TAG, "Health Connect SDK status check failed: ${e.message}")
            Availability.UNAVAILABLE
        }
    }

    suspend fun getGrantedPermissions(context: Context): Set<String> {
        if (getAvailability(context) != Availability.AVAILABLE) return emptySet()
        return runCatching {
            HealthConnectClient.getOrCreate(context).permissionController.getGrantedPermissions()
        }.getOrDefault(emptySet())
    }

    suspend fun hasAllPermissions(context: Context): Boolean {
        val granted = getGrantedPermissions(context)
        return granted.containsAll(REQUIRED_PERMISSIONS)
    }

    /**
     * Triggers a background sync if enabled, available, and not recently synced.
     */
    suspend fun maybeAutoSync(context: Context, force: Boolean = false) {
        if (!isEnabled(context)) return
        if (getAvailability(context) != Availability.AVAILABLE) return
        val now = System.currentTimeMillis()
        val prev = lastAutoSyncAttemptMs.get()
        if (!force && now - prev < AUTO_SYNC_DEBOUNCE_MS) return
        if (!lastAutoSyncAttemptMs.compareAndSet(prev, now)) return

        val result = syncNow(context, lookbackDays = 14)
        Log.i(TAG, "Auto-sync completed: ${result.toSummaryText()}")
    }

    /**
     * Syncs the last [lookbackDays] of Band data from Room into Android Health Connect.
     */
    suspend fun syncNow(context: Context, lookbackDays: Int = 30): SyncResult = withContext(Dispatchers.IO) {
        if (getAvailability(context) != Availability.AVAILABLE) {
            return@withContext SyncResult(error = "Health Connect is not available on this device.")
        }
        if (!syncInProgress.compareAndSet(false, true)) {
            return@withContext SyncResult(error = "Sync already in progress.")
        }

        try {
            val client = HealthConnectClient.getOrCreate(context)
            val granted = client.permissionController.getGrantedPermissions()
            if (granted.intersect(REQUIRED_PERMISSIONS).isEmpty()) {
                return@withContext SyncResult(error = "Grant Health Connect permissions first.")
            }

            val db = AppDatabase.getDatabase(context)
            val zone = ZoneId.systemDefault()
            val nowMs = System.currentTimeMillis()
            val sinceMs = nowMs - lookbackDays * 24L * 60L * 60L * 1000L
            val sinceEpochDay = LocalDate.now(zone).minusDays(lookbackDays.toLong()).toEpochDay()

            val recordsToInsert = mutableListOf<Record>()
            var stepsDays = 0
            var restingHrDays = 0
            var hrBuckets = 0
            var sleepCount = 0
            var workoutCount = 0
            var weightCount = 0

            val canWriteSteps = HealthPermission.getWritePermission(StepsRecord::class) in granted
            val canWriteRestingHr = HealthPermission.getWritePermission(RestingHeartRateRecord::class) in granted
            val canWriteHr = HealthPermission.getWritePermission(HcHeartRateRecord::class) in granted
            val canWriteSleep = HealthPermission.getWritePermission(SleepSessionRecord::class) in granted
            val canWriteExercise = HealthPermission.getWritePermission(ExerciseSessionRecord::class) in granted
            val canWriteDistance = HealthPermission.getWritePermission(DistanceRecord::class) in granted
            val canWriteCalories = HealthPermission.getWritePermission(TotalCaloriesBurnedRecord::class) in granted
            val canWriteWeight = HealthPermission.getWritePermission(WeightRecord::class) in granted

            // 1. Daily Steps + Resting HR from DailySummaryEntity
            if (canWriteSteps || canWriteRestingHr) {
                val summaries = db.dailySummaryDao().getAllSummariesSince(sinceEpochDay).filter { it.deviceKey != "default" }
                for (summary in summaries) {
                    val date = LocalDate.ofEpochDay(summary.epochDay)
                    val startInstant = date.atStartOfDay(zone).toInstant()
                    val endInstant = minOf(
                        date.plusDays(1).atStartOfDay(zone).toInstant().minusMillis(1),
                        Instant.ofEpochMilli(nowMs)
                    )
                    if (!endInstant.isAfter(startInstant)) continue
                    val startOffset = zone.rules.getOffset(startInstant)
                    val endOffset = zone.rules.getOffset(endInstant)
                    val version = maxOf(1L, summary.updatedAt)

                    if (canWriteSteps && summary.totalSteps > 0L) {
                        recordsToInsert.add(
                            StepsRecord(
                                startTime = startInstant,
                                startZoneOffset = startOffset,
                                endTime = endInstant,
                                endZoneOffset = endOffset,
                                count = summary.totalSteps.coerceAtMost(200_000L),
                                metadata = Metadata.autoRecorded(
                                    device = bandDevice,
                                    clientRecordId = "reband:steps:${summary.deviceKey}:${summary.epochDay}",
                                    clientRecordVersion = version
                                )
                            )
                        )
                        stepsDays++
                    }

                    if (canWriteRestingHr && summary.restingHeartRate in 30..200) {
                        val noonInstant = date.atTime(12, 0).atZone(zone).toInstant()
                        val sampleInstant = minOf(noonInstant, Instant.ofEpochMilli(nowMs))
                        recordsToInsert.add(
                            RestingHeartRateRecord(
                                time = sampleInstant,
                                zoneOffset = zone.rules.getOffset(sampleInstant),
                                beatsPerMinute = summary.restingHeartRate.toLong(),
                                metadata = Metadata.autoRecorded(
                                    device = bandDevice,
                                    clientRecordId = "reband:rhr:${summary.deviceKey}:${summary.epochDay}",
                                    clientRecordVersion = version
                                )
                            )
                        )
                        restingHrDays++
                    }
                }
            }

            // 2. Heart Rate time-series buckets (15-min intervals)
            if (canWriteHr) {
                val hrRows = db.sensorDao().getHeartRatesBetween(sinceMs, nowMs)
                val buckets = buildHeartRateRecords(hrRows, zone, bandDevice)
                recordsToInsert.addAll(buckets)
                hrBuckets = buckets.size
            }

            // 3. Sleep Sessions + Stages
            if (canWriteSleep) {
                val retired = db.sleepDao().retiredExports()
                for (batch in retired.chunked(INSERT_BATCH_SIZE)) {
                    client.deleteRecords(SleepSessionRecord::class, emptyList(),
                        batch.map { "reband:sleep:${it.deviceKey}:${it.startTime}" })
                    db.sleepDao().clearRetiredExports(batch)
                }
                val sessions = db.sleepDao().getAllSleepSessions()
                    .filter { it.endTime >= sinceMs && it.endTime > it.startTime }
                for (session in sessions) {
                    val startInstant = Instant.ofEpochMilli(session.startTime)
                    val endInstant = Instant.ofEpochMilli(session.endTime)
                    val samples = db.sleepDao().getSamplesForSession(
                        session.deviceKey,
                        session.startTime,
                        session.endTime
                    )
                    val stages = buildSleepStages(session.startTime, session.endTime, samples)
                    recordsToInsert.add(
                        SleepSessionRecord(
                            startTime = startInstant,
                            startZoneOffset = zone.rules.getOffset(startInstant),
                            endTime = endInstant,
                            endZoneOffset = zone.rules.getOffset(endInstant),
                            title = if (session.isAutoDetected) "Microsoft Band Sleep (Auto)" else "Microsoft Band Sleep",
                            stages = stages,
                            metadata = Metadata.autoRecorded(
                                device = bandDevice,
                                clientRecordId = "reband:sleep:${session.deviceKey}:${session.startTime}",
                                clientRecordVersion = maxOf(1L, session.importedAt)
                            )
                        )
                    )
                    sleepCount++
                }
            }

            // 4. Workouts (ExerciseSession + Distance + Calories)
            if (canWriteExercise || canWriteDistance || canWriteCalories) {
                val workouts = db.workoutDao().getAllWorkouts()
                    .filter { it.endTime >= sinceMs && it.endTime > it.startTime }
                for (workout in workouts) {
                    val startInstant = Instant.ofEpochMilli(workout.startTime)
                    val endInstant = Instant.ofEpochMilli(workout.endTime)
                    val startOffset = zone.rules.getOffset(startInstant)
                    val endOffset = zone.rules.getOffset(endInstant)
                    val version = maxOf(1L, workout.importedAt)

                    if (canWriteExercise) {
                        recordsToInsert.add(
                            ExerciseSessionRecord(
                                startTime = startInstant,
                                startZoneOffset = startOffset,
                                endTime = endInstant,
                                endZoneOffset = endOffset,
                                exerciseType = mapWorkoutTypeToExerciseType(workout.workoutType),
                                title = "Band ${workout.workoutType}",
                                metadata = Metadata.autoRecorded(
                                    device = bandDevice,
                                    clientRecordId = "reband:workout:${workout.sessionId}",
                                    clientRecordVersion = version
                                )
                            )
                        )
                        workoutCount++
                    }

                    if (canWriteDistance && workout.distanceMeters > 0.0) {
                        recordsToInsert.add(
                            DistanceRecord(
                                startTime = startInstant,
                                startZoneOffset = startOffset,
                                endTime = endInstant,
                                endZoneOffset = endOffset,
                                distance = Length.meters(workout.distanceMeters),
                                metadata = Metadata.autoRecorded(
                                    device = bandDevice,
                                    clientRecordId = "reband:workout-dist:${workout.sessionId}",
                                    clientRecordVersion = version
                                )
                            )
                        )
                    }

                    if (canWriteCalories && workout.caloriesBurned > 0) {
                        recordsToInsert.add(
                            TotalCaloriesBurnedRecord(
                                startTime = startInstant,
                                startZoneOffset = startOffset,
                                endTime = endInstant,
                                endZoneOffset = endOffset,
                                energy = Energy.kilocalories(workout.caloriesBurned.toDouble()),
                                metadata = Metadata.autoRecorded(
                                    device = bandDevice,
                                    clientRecordId = "reband:workout-cal:${workout.sessionId}",
                                    clientRecordVersion = version
                                )
                            )
                        )
                    }
                }
            }

            // 5. Weight Check-ins
            if (canWriteWeight) {
                val weights = db.weightDao().getAllSync()
                    .filter { it.timestamp >= sinceMs && it.weightKg in 10.0..400.0 }
                for (entry in weights) {
                    val instant = Instant.ofEpochMilli(entry.timestamp)
                    recordsToInsert.add(
                        WeightRecord(
                            time = instant,
                            zoneOffset = zone.rules.getOffset(instant),
                            weight = Mass.kilograms(entry.weightKg),
                            metadata = Metadata.manualEntry(
                                clientRecordId = "reband:weight:${entry.id}:${entry.timestamp}",
                                clientRecordVersion = 1L
                            )
                        )
                    )
                    weightCount++
                }
            }

            // Insert in batches so Health Connect IPC stays fast and reliable
            for (batch in recordsToInsert.chunked(INSERT_BATCH_SIZE)) {
                client.insertRecords(batch)
            }

            val result = SyncResult(
                stepsDays = stepsDays,
                heartRateBuckets = hrBuckets,
                restingHrDays = restingHrDays,
                sleepSessions = sleepCount,
                workouts = workoutCount,
                weightEntries = weightCount
            )
            getPrefs(context).edit()
                .putLong(PREF_LAST_SYNC_MS, nowMs)
                .putString(PREF_LAST_SYNC_SUMMARY, result.toSummaryText())
                .apply()
            result
        } catch (e: Exception) {
            Log.e(TAG, "Health Connect sync failed: ${e.message}", e)
            val err = "Sync failed: ${e.message?.take(80) ?: "Unknown error"}"
            getPrefs(context).edit().putString(PREF_LAST_SYNC_SUMMARY, err).apply()
            SyncResult(error = err)
        } finally {
            syncInProgress.set(false)
        }
    }

    /**
     * Maps ReBand workout type names to Health Connect ExerciseSessionRecord exercise types.
     */
    internal fun mapWorkoutTypeToExerciseType(workoutType: String): Int {
        val norm = workoutType.trim().lowercase(Locale.US)
        return when {
            norm.contains("treadmill") -> ExerciseSessionRecord.EXERCISE_TYPE_RUNNING_TREADMILL
            norm.contains("run") -> ExerciseSessionRecord.EXERCISE_TYPE_RUNNING
            norm.contains("bike") || norm.contains("cycl") -> ExerciseSessionRecord.EXERCISE_TYPE_BIKING
            norm.contains("walk") -> ExerciseSessionRecord.EXERCISE_TYPE_WALKING
            norm.contains("hike") -> ExerciseSessionRecord.EXERCISE_TYPE_HIKING
            norm.contains("golf") -> ExerciseSessionRecord.EXERCISE_TYPE_GOLF
            norm.contains("swim") -> ExerciseSessionRecord.EXERCISE_TYPE_SWIMMING_POOL
            norm.contains("yoga") -> ExerciseSessionRecord.EXERCISE_TYPE_YOGA
            norm.contains("guided") || norm.contains("strength") -> ExerciseSessionRecord.EXERCISE_TYPE_STRENGTH_TRAINING
            else -> ExerciseSessionRecord.EXERCISE_TYPE_OTHER_WORKOUT
        }
    }

    /**
     * Converts Band sleep stage samples into contiguous, clamped Health Connect SleepSessionRecord stages.
     */
    internal fun buildSleepStages(
        sessionStartMs: Long,
        sessionEndMs: Long,
        samples: List<BandSleepSampleEntity>
    ): List<SleepSessionRecord.Stage> {
        if (sessionEndMs <= sessionStartMs) return emptyList()
        val sorted = samples
            .filter { it.stage != null && it.timestamp in sessionStartMs until sessionEndMs }
            .sortedBy { it.timestamp }
        if (sorted.isEmpty()) return emptyList()

        val stages = mutableListOf<SleepSessionRecord.Stage>()
        var runStart = sorted.first().timestamp
        var runStage = mapSleepStage(sorted.first().stage!!)

        for (i in 1 until sorted.size) {
            val sample = sorted[i]
            val mapped = mapSleepStage(sample.stage!!)
            if (mapped != runStage) {
                if (sample.timestamp > runStart) {
                    stages.add(
                        SleepSessionRecord.Stage(
                            startTime = Instant.ofEpochMilli(runStart),
                            endTime = Instant.ofEpochMilli(sample.timestamp),
                            stage = runStage
                        )
                    )
                }
                runStart = sample.timestamp
                runStage = mapped
            }
        }
        if (sessionEndMs > runStart) {
            stages.add(
                SleepSessionRecord.Stage(
                    startTime = Instant.ofEpochMilli(runStart),
                    endTime = Instant.ofEpochMilli(sessionEndMs),
                    stage = runStage
                )
            )
        }
        return stages
    }

    private fun mapSleepStage(stage: String): Int = when (stage.uppercase(Locale.US)) {
        "AWAKE" -> SleepSessionRecord.STAGE_TYPE_AWAKE
        "LIGHT" -> SleepSessionRecord.STAGE_TYPE_LIGHT
        "DEEP" -> SleepSessionRecord.STAGE_TYPE_DEEP
        "ASLEEP" -> SleepSessionRecord.STAGE_TYPE_SLEEPING
        else -> SleepSessionRecord.STAGE_TYPE_UNKNOWN
    }

    /**
     * Groups raw heart-rate records into 15-minute Health Connect HeartRateRecord buckets.
     */
    internal fun buildHeartRateRecords(
        records: List<HeartRateRecord>,
        zone: ZoneId = ZoneOffset.UTC,
        device: Device = bandDevice
    ): List<HcHeartRateRecord> {
        val valid = records.filter { it.bpm in 25..240 }.sortedBy { it.timestamp }
        if (valid.isEmpty()) return emptyList()

        val grouped = valid.groupBy { it.timestamp / HR_BUCKET_MS }
        return grouped.entries.sortedBy { it.key }.mapNotNull { (bucketIndex, rows) ->
            val samples = rows.distinctBy { it.timestamp }.map {
                HcHeartRateRecord.Sample(
                    time = Instant.ofEpochMilli(it.timestamp),
                    beatsPerMinute = it.bpm.toLong()
                )
            }
            if (samples.isEmpty()) return@mapNotNull null
            val startInstant = samples.first().time
            val endInstant = if (samples.last().time.isAfter(startInstant)) {
                samples.last().time
            } else {
                startInstant.plusSeconds(1)
            }
            HcHeartRateRecord(
                startTime = startInstant,
                startZoneOffset = zone.rules.getOffset(startInstant),
                endTime = endInstant,
                endZoneOffset = zone.rules.getOffset(endInstant),
                samples = samples,
                metadata = Metadata.autoRecorded(
                    device = device,
                    clientRecordId = "reband:hr:$bucketIndex",
                    clientRecordVersion = samples.size.toLong()
                )
            )
        }
    }
}
