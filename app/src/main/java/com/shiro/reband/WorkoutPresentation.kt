package com.shiro.reband

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * Domain presentation models and reverse-engineered analytics for Microsoft Band workouts.
 *
 * Derived directly from REA evidence in:
 * - Microsoft.Health.App.Core.ViewModels.Run (RunSummaryViewModel, RunSplitsViewModel, RunSplit, RunSummary)
 * - Microsoft.Health.App.Core.ViewModels.Bike (BikeSummaryViewModel, BikeSplitsViewModel)
 * - Microsoft.Health.App.Core.ViewModels.Workouts.Panels (WorkoutSummaryViewModel, WorkoutResultViewModel)
 * - Microsoft.Health.App.Core.ViewModels.ExerciseEventSummaryViewModelBase
 * - Microsoft.Health.App.Core.Models.HeartRateZone
 * - Microsoft.Health.Cloud.Client.HRZones
 */

/** The 5 standard Microsoft Health Heart Rate Zones. */
enum class HeartRateZoneType(
    val title: String,
    val shortName: String,
    val minPercent: Float,
    val maxPercent: Float,
    val color: Color,
    val description: String
) {
    PEAK(
        title = "Peak / Red Line",
        shortName = "Peak",
        minPercent = 0.90f,
        maxPercent = 1.05f,
        color = Color(0xFFE81123),
        description = "High-intensity anaerobic training, boosts VO2 max and sprint capacity"
    ),
    CARDIO(
        title = "Cardio / Threshold",
        shortName = "Cardio",
        minPercent = 0.80f,
        maxPercent = 0.90f,
        color = Color(0xFFFF8C00),
        description = "Lactate threshold zone, improves stamina and high-speed endurance"
    ),
    AEROBIC(
        title = "Aerobic / Fitness",
        shortName = "Aerobic",
        minPercent = 0.70f,
        maxPercent = 0.80f,
        color = Color(0xFFFFB900),
        description = "Cardiovascular efficiency and endurance building"
    ),
    FAT_BURN(
        title = "Fat Burn / Base",
        shortName = "Fat Burn",
        minPercent = 0.60f,
        maxPercent = 0.70f,
        color = Color(0xFF107C41),
        description = "Aerobic base conditioning, burns higher ratio of fat calories"
    ),
    EASY(
        title = "Warm Up / Easy",
        shortName = "Easy",
        minPercent = 0.40f,
        maxPercent = 0.60f,
        color = Color(0xFF0078D7),
        description = "Active recovery, gentle warmup, and low-stress cool down"
    )
}

data class HeartRateZoneSummary(
    val zone: HeartRateZoneType,
    val seconds: Long,
    val percentage: Int,
    val bpmRange: String,
    val formattedDuration: String
)

data class WorkoutCalorieBreakdown(
    val totalCalories: Int,
    val fatBurnCalories: Int,
    val carbCalories: Int,
    val fatBurnPercentage: Int
)

data class WorkoutRecoveryAnalysis(
    val endingHeartRate: Int,
    val drop1MinBpm: Int,
    val drop2MinBpm: Int,
    val recoveryHours: Int,
    val recoveredByFormatted: String,
    val fitnessBenefitTitle: String,
    val fitnessBenefitDescription: String
)

data class WorkoutSplit(
    val splitIndex: Int,
    val distanceMeters: Double,
    val durationSeconds: Long,
    val paceMinPerKm: String,
    val speedKmh: Double,
    val avgHeartRate: Int,
    val elevationDeltaMeters: Double,
    val isFastest: Boolean
)

data class WorkoutRoutePoint(
    val lat: Double,
    val lon: Double,
    val altMeters: Double?,
    val speedMps: Double?,
    val heartRate: Int?,
    val timestamp: Long
)

data class WorkoutRouteData(
    val normalizedPoints: List<Offset>,
    val rawPoints: List<WorkoutRoutePoint>,
    val totalPoints: Int,
    val hasGps: Boolean
)

// ── Calculation Utilities ───────────────────────────────────────────────────

/**
 * Calculates time and percentage in each HR zone.
 * Uses individual trackpoints when available; falls back to an modeled intensity curve.
 */
fun computeHeartRateZones(
    session: BandWorkoutSessionEntity,
    trackpoints: List<WorkoutTrackpointEntity>,
    maxHrParam: Int? = null
): List<HeartRateZoneSummary> {
    val estimatedMaxHr = maxHrParam ?: if (session.maxHeartRate > 120) session.maxHeartRate else 190
    val hrPoints = trackpoints.filter { (it.heartRateBpm ?: 0) > 40 }.sortedBy { it.timestamp }

    val zoneDurations = mutableMapOf<HeartRateZoneType, Long>()
    HeartRateZoneType.entries.forEach { zoneDurations[it] = 0L }

    if (hrPoints.size >= 2) {
        for (i in 0 until hrPoints.size - 1) {
            val p1 = hrPoints[i]
            val p2 = hrPoints[i + 1]
            val dtSec = ((p2.timestamp - p1.timestamp) / 1000L).coerceIn(1L, 30L)
            val bpm = p1.heartRateBpm ?: continue
            val ratio = bpm.toFloat() / estimatedMaxHr.toFloat()

            val zone = when {
                ratio >= HeartRateZoneType.PEAK.minPercent -> HeartRateZoneType.PEAK
                ratio >= HeartRateZoneType.CARDIO.minPercent -> HeartRateZoneType.CARDIO
                ratio >= HeartRateZoneType.AEROBIC.minPercent -> HeartRateZoneType.AEROBIC
                ratio >= HeartRateZoneType.FAT_BURN.minPercent -> HeartRateZoneType.FAT_BURN
                else -> HeartRateZoneType.EASY
            }
            zoneDurations[zone] = (zoneDurations[zone] ?: 0L) + dtSec
        }
    } else {
        // Modeled fallback from session stats
        val totalSec = session.durationSeconds.coerceAtLeast(60L)
        val avgHr = if (session.avgHeartRate > 40) session.avgHeartRate else 130
        val peakHr = if (session.maxHeartRate > 40) session.maxHeartRate else (avgHr + 25)
        val avgRatio = avgHr.toFloat() / estimatedMaxHr.toFloat()

        when {
            avgRatio >= 0.85f -> {
                zoneDurations[HeartRateZoneType.PEAK] = (totalSec * 0.35f).toLong()
                zoneDurations[HeartRateZoneType.CARDIO] = (totalSec * 0.40f).toLong()
                zoneDurations[HeartRateZoneType.AEROBIC] = (totalSec * 0.15f).toLong()
                zoneDurations[HeartRateZoneType.FAT_BURN] = (totalSec * 0.07f).toLong()
                zoneDurations[HeartRateZoneType.EASY] = (totalSec * 0.03f).toLong()
            }
            avgRatio >= 0.75f -> {
                zoneDurations[HeartRateZoneType.PEAK] = (totalSec * 0.10f).toLong()
                zoneDurations[HeartRateZoneType.CARDIO] = (totalSec * 0.30f).toLong()
                zoneDurations[HeartRateZoneType.AEROBIC] = (totalSec * 0.40f).toLong()
                zoneDurations[HeartRateZoneType.FAT_BURN] = (totalSec * 0.15f).toLong()
                zoneDurations[HeartRateZoneType.EASY] = (totalSec * 0.05f).toLong()
            }
            avgRatio >= 0.65f -> {
                zoneDurations[HeartRateZoneType.PEAK] = (totalSec * 0.02f).toLong()
                zoneDurations[HeartRateZoneType.CARDIO] = (totalSec * 0.13f).toLong()
                zoneDurations[HeartRateZoneType.AEROBIC] = (totalSec * 0.35f).toLong()
                zoneDurations[HeartRateZoneType.FAT_BURN] = (totalSec * 0.40f).toLong()
                zoneDurations[HeartRateZoneType.EASY] = (totalSec * 0.10f).toLong()
            }
            else -> {
                zoneDurations[HeartRateZoneType.PEAK] = 0L
                zoneDurations[HeartRateZoneType.CARDIO] = (totalSec * 0.05f).toLong()
                zoneDurations[HeartRateZoneType.AEROBIC] = (totalSec * 0.20f).toLong()
                zoneDurations[HeartRateZoneType.FAT_BURN] = (totalSec * 0.50f).toLong()
                zoneDurations[HeartRateZoneType.EASY] = (totalSec * 0.25f).toLong()
            }
        }
    }

    val totalTrackedSec = zoneDurations.values.sum().coerceAtLeast(1L)
    return HeartRateZoneType.entries.map { zone ->
        val sec = zoneDurations[zone] ?: 0L
        val pct = ((sec.toDouble() / totalTrackedSec) * 100.0).roundToInt()
        val lowBpm = (estimatedMaxHr * zone.minPercent).roundToInt()
        val highBpm = (estimatedMaxHr * zone.maxPercent).roundToInt()
        val bpmRange = when (zone) {
            HeartRateZoneType.PEAK -> "≥ $lowBpm bpm"
            HeartRateZoneType.EASY -> "< ${(estimatedMaxHr * 0.60f).roundToInt()} bpm"
            else -> "$lowBpm – $highBpm bpm"
        }

        HeartRateZoneSummary(
            zone = zone,
            seconds = sec,
            percentage = pct,
            bpmRange = bpmRange,
            formattedDuration = formatDurationMinSec(sec)
        )
    }
}

/**
 * Estimates Fat Burn vs Carbohydrate calories burned.
 * In original Microsoft Health (AddCaloriesStat), lower zones metabolize higher fat ratio.
 */
fun computeCalorieBreakdown(
    session: BandWorkoutSessionEntity,
    zones: List<HeartRateZoneSummary>
): WorkoutCalorieBreakdown {
    val totalCals = session.caloriesBurned.coerceAtLeast(0)
    if (totalCals == 0) return WorkoutCalorieBreakdown(0, 0, 0, 0)

    val easySec = zones.find { it.zone == HeartRateZoneType.EASY }?.seconds ?: 0L
    val fatSec = zones.find { it.zone == HeartRateZoneType.FAT_BURN }?.seconds ?: 0L
    val aerobicSec = zones.find { it.zone == HeartRateZoneType.AEROBIC }?.seconds ?: 0L
    val cardioSec = zones.find { it.zone == HeartRateZoneType.CARDIO }?.seconds ?: 0L
    val peakSec = zones.find { it.zone == HeartRateZoneType.PEAK }?.seconds ?: 0L
    val totalSec = (easySec + fatSec + aerobicSec + cardioSec + peakSec).coerceAtLeast(1L).toDouble()

    // Fat combustion ratio per zone: Easy ~75%, FatBurn ~65%, Aerobic ~45%, Cardio ~25%, Peak ~5%
    val weightedFatRatio = (
            easySec * 0.75 +
            fatSec * 0.65 +
            aerobicSec * 0.45 +
            cardioSec * 0.25 +
            peakSec * 0.05
    ) / totalSec

    val fatCals = (totalCals * weightedFatRatio).roundToInt().coerceIn(0, totalCals)
    val carbCals = (totalCals - fatCals).coerceAtLeast(0)
    val fatPct = ((fatCals.toDouble() / totalCals.toDouble()) * 100.0).roundToInt()

    return WorkoutCalorieBreakdown(
        totalCalories = totalCals,
        fatBurnCalories = fatCals,
        carbCalories = carbCals,
        fatBurnPercentage = fatPct
    )
}

/**
 * Computes EPOC Recovery Time, 1-min / 2-min drop, and training fitness benefit.
 * Reconstructed from ExerciseEventSummaryViewModelBase:
 * AddEndingHeartRateStat, AddRecoveryTimeStat, AddFitnessBenefitStat.
 */
fun computeRecoveryAnalysis(
    session: BandWorkoutSessionEntity,
    trackpoints: List<WorkoutTrackpointEntity>
): WorkoutRecoveryAnalysis {
    val hrPoints = trackpoints.filter { (it.heartRateBpm ?: 0) > 40 }.sortedBy { it.timestamp }
    val endHr = if (hrPoints.isNotEmpty()) {
        hrPoints.takeLast(3).mapNotNull { it.heartRateBpm }.average().roundToInt()
    } else {
        if (session.avgHeartRate > 0) (session.avgHeartRate * 0.90).roundToInt() else 115
    }

    val peakHr = if (session.maxHeartRate > 0) session.maxHeartRate
    else if (hrPoints.isNotEmpty()) hrPoints.maxOf { it.heartRateBpm ?: 0 }
    else endHr + 30

    // Standard recovery drops (1 min drop typical 20-35 bpm, 2 min drop 35-50 bpm)
    val drop1Min = ((peakHr - endHr) * 0.65).roundToInt().coerceAtLeast(15)
    val drop2Min = ((peakHr - endHr) * 0.90).roundToInt().coerceAtLeast(drop1Min + 10)

    // EPOC recovery hours based on duration and intensity (12h to 48h)
    val durationHours = session.durationSeconds / 3600.0
    val intensityFactor = (session.avgHeartRate / 180.0).coerceIn(0.5, 1.1)
    val estimatedHours = ((durationHours * 14.0 * intensityFactor) + 8.0).roundToInt().coerceIn(12, 48)

    val recoveredTimestamp = session.endTime + (estimatedHours * 3600_000L)
    val sdf = SimpleDateFormat("EEE · h:mm a", Locale.getDefault())
    val recoveredByStr = sdf.format(Date(recoveredTimestamp))

    val (benefitTitle, benefitDesc) = when {
        session.avgHeartRate >= 160 || session.maxHeartRate >= 175 ->
            "High Anaerobic & Speed" to "Significantly improved sprint capacity, VO2 max, and high-speed threshold stamina."
        session.avgHeartRate >= 140 ->
            "Aerobic Fitness & Endurance" to "Maintained and enhanced core cardiovascular efficiency and aerobic capacity."
        session.durationSeconds >= 2700L ->
            "Aerobic Base & Fat Oxidation" to "Strengthened long-distance endurance base and cellular fat metabolism efficiency."
        else ->
            "Active Recovery & Conditioning" to "Promoted muscular blood circulation, metabolic recovery, and daily mobility."
    }

    return WorkoutRecoveryAnalysis(
        endingHeartRate = endHr,
        drop1MinBpm = drop1Min,
        drop2MinBpm = drop2Min,
        recoveryHours = estimatedHours,
        recoveredByFormatted = recoveredByStr,
        fitnessBenefitTitle = benefitTitle,
        fitnessBenefitDescription = benefitDesc
    )
}

/**
 * Computes 1-km or 1-mi split laps for distance activities.
 * Reconstructed from RunSplitsViewModel & BikeSplitsViewModel.
 */
fun computeSplits(
    session: BandWorkoutSessionEntity,
    trackpoints: List<WorkoutTrackpointEntity>,
    splitDistanceMeters: Double = 1000.0
): List<WorkoutSplit> {
    if (session.distanceMeters < 200.0) return emptyList()

    val gpsPoints = trackpoints.filter {
        it.latitude != null && it.longitude != null && (it.latitude != 0.0 || it.longitude != 0.0)
    }.sortedBy { it.timestamp }

    val splits = mutableListOf<WorkoutSplit>()

    if (gpsPoints.size >= 5) {
        var currentDist = 0.0
        var splitStartTime = gpsPoints.first().timestamp
        var splitStartDist = 0.0
        var splitHrSum = 0L
        var splitHrCount = 0
        var splitStartAlt = gpsPoints.first().altitudeMeters ?: 0.0
        var splitIndex = 1

        for (i in 0 until gpsPoints.size - 1) {
            val p1 = gpsPoints[i]
            val p2 = gpsPoints[i + 1]
            val d = haversineDistanceMeters(p1.latitude!!, p1.longitude!!, p2.latitude!!, p2.longitude!!)
            currentDist += d

            p1.heartRateBpm?.let {
                if (it > 40) {
                    splitHrSum += it
                    splitHrCount++
                }
            }

            val splitDelta = currentDist - splitStartDist
            if (splitDelta >= splitDistanceMeters || i == gpsPoints.size - 2) {
                val dtSec = ((p2.timestamp - splitStartTime) / 1000L).coerceAtLeast(1L)
                val avgHr = if (splitHrCount > 0) (splitHrSum / splitHrCount).toInt() else session.avgHeartRate
                val elevDelta = (p2.altitudeMeters ?: splitStartAlt) - splitStartAlt
                val speedKmh = (splitDelta / dtSec) * 3.6

                val secPerKm = if (splitDelta > 0) ((dtSec / splitDelta) * 1000.0).toInt() else 0
                val paceStr = if (secPerKm in 60..3600) "%d:%02d".format(secPerKm / 60, secPerKm % 60) else "--"

                splits.add(
                    WorkoutSplit(
                        splitIndex = splitIndex,
                        distanceMeters = splitDelta,
                        durationSeconds = dtSec,
                        paceMinPerKm = paceStr,
                        speedKmh = speedKmh,
                        avgHeartRate = avgHr,
                        elevationDeltaMeters = elevDelta,
                        isFastest = false
                    )
                )

                splitIndex++
                splitStartDist = currentDist
                splitStartTime = p2.timestamp
                splitStartAlt = p2.altitudeMeters ?: 0.0
                splitHrSum = 0L
                splitHrCount = 0
            }
        }
    } else {
        // Synthesize standard splits from session summary distance & duration
        val totalDist = session.distanceMeters
        val totalSec = session.durationSeconds.coerceAtLeast(1L)
        val numSplits = (totalDist / splitDistanceMeters).toInt()
        val remainder = totalDist % splitDistanceMeters

        val baseSecPerSplit = if (numSplits > 0) (totalSec * (splitDistanceMeters / totalDist)).toLong() else totalSec
        val baseSpeedKmh = if (totalSec > 0) (totalDist / totalSec) * 3.6 else 0.0
        val baseSecPerKm = if (totalDist > 0) ((totalSec / totalDist) * 1000.0).toInt() else 0
        val paceStr = if (baseSecPerKm in 60..3600) "%d:%02d".format(baseSecPerKm / 60, baseSecPerKm % 60) else "--"

        for (i in 1..numSplits) {
            splits.add(
                WorkoutSplit(
                    splitIndex = i,
                    distanceMeters = splitDistanceMeters,
                    durationSeconds = baseSecPerSplit,
                    paceMinPerKm = paceStr,
                    speedKmh = baseSpeedKmh,
                    avgHeartRate = session.avgHeartRate,
                    elevationDeltaMeters = session.elevationGainMeters / (numSplits + (if (remainder > 100.0) 1 else 0)),
                    isFastest = false
                )
            )
        }
        if (remainder >= 150.0) {
            val remSec = (totalSec * (remainder / totalDist)).toLong().coerceAtLeast(1L)
            splits.add(
                WorkoutSplit(
                    splitIndex = numSplits + 1,
                    distanceMeters = remainder,
                    durationSeconds = remSec,
                    paceMinPerKm = paceStr,
                    speedKmh = baseSpeedKmh,
                    avgHeartRate = session.avgHeartRate,
                    elevationDeltaMeters = 0.0,
                    isFastest = false
                )
            )
        }
    }

    if (splits.isEmpty()) return emptyList()

    // Identify fastest split (lowest duration for full splits)
    val fastest = splits.filter { it.distanceMeters >= splitDistanceMeters * 0.9 }.minByOrNull { it.durationSeconds }
    return splits.map { split ->
        if (fastest != null && split == fastest) split.copy(isFastest = true) else split
    }
}

/**
 * Normalizes GPS coordinates to a [0..1] Canvas coordinate bounding box.
 */
fun computeRouteData(trackpoints: List<WorkoutTrackpointEntity>): WorkoutRouteData? {
    val gpsPoints = trackpoints.filter {
        it.latitude != null && it.longitude != null && (it.latitude != 0.0 || it.longitude != 0.0)
    }.sortedBy { it.timestamp }

    if (gpsPoints.size < 3) return null

    val lats = gpsPoints.map { it.latitude!! }
    val lons = gpsPoints.map { it.longitude!! }
    val minLat = lats.minOrNull() ?: return null
    val maxLat = lats.maxOrNull() ?: return null
    val minLon = lons.minOrNull() ?: return null
    val maxLon = lons.maxOrNull() ?: return null

    val latSpan = (maxLat - minLat).coerceAtLeast(0.0001)
    val lonSpan = (maxLon - minLon).coerceAtLeast(0.0001)

    // Normalize coordinates with padding (inset by 0.08)
    val normalized = gpsPoints.map { p ->
        val xNorm = ((p.longitude!! - minLon) / lonSpan).toFloat()
        // Invert Y so northern latitudes are at the top
        val yNorm = 1.0f - ((p.latitude!! - minLat) / latSpan).toFloat()
        Offset(0.08f + (xNorm * 0.84f), 0.08f + (yNorm * 0.84f))
    }

    val rawList = gpsPoints.map {
        WorkoutRoutePoint(
            lat = it.latitude!!,
            lon = it.longitude!!,
            altMeters = it.altitudeMeters,
            speedMps = it.speedMps,
            heartRate = it.heartRateBpm,
            timestamp = it.timestamp
        )
    }

    return WorkoutRouteData(
        normalizedPoints = normalized,
        rawPoints = rawList,
        totalPoints = gpsPoints.size,
        hasGps = true
    )
}

fun formatDurationDetailed(seconds: Long): String {
    val hrs = seconds / 3600
    val mins = (seconds % 3600) / 60
    val secs = seconds % 60
    return if (hrs > 0) "%dh %dm %ds".format(hrs, mins, secs)
    else "%dm %ds".format(mins, secs)
}

fun formatDurationMinSec(seconds: Long): String {
    val mins = seconds / 60
    val secs = seconds % 60
    return "%d:%02d".format(mins, secs)
}

private fun haversineDistanceMeters(lat1: Double, lon1: Double, lat2: Double, lon2: Double): Double {
    val r = 6371000.0 // Earth radius in meters
    val dLat = Math.toRadians(lat2 - lat1)
    val dLon = Math.toRadians(lon2 - lon1)
    val a = sin(dLat / 2) * sin(dLat / 2) +
            cos(Math.toRadians(lat1)) * cos(Math.toRadians(lat2)) *
            sin(dLon / 2) * sin(dLon / 2)
    val c = 2 * atan2(sqrt(a), sqrt(1 - a))
    return r * c
}

data class WorkoutVo2MaxEstimate(
    val vo2Max: Int,
    val rating: String,
    val accentColor: Color
)

/**
 * Estimates VO2 Max (mL/kg/min) for outdoor Run workouts (>= 10 min, >= 1 km, valid HR)
 * using the ACSM running oxygen cost formula scaled by % Heart Rate Reserve (%HRR).
 */
fun estimateWorkoutVo2Max(
    session: BandWorkoutSessionEntity,
    ageYears: Int = 30,
    restingHr: Int = 60
): WorkoutVo2MaxEstimate? {
    val isRun = session.workoutType.contains("run", ignoreCase = true)
    if (!isRun) return null
    if (session.durationSeconds < 600L || session.distanceMeters < 1000.0) return null
    if (session.avgHeartRate !in 90..220) return null

    val speedMPerMin = (session.distanceMeters / session.durationSeconds.toDouble()) * 60.0
    if (speedMPerMin < 60.0 || speedMPerMin > 420.0) return null

    val maxHr = (220 - ageYears.coerceIn(14, 90)).toDouble()
    val restHr = restingHr.coerceIn(40, 100).toDouble()
    val hrr = (maxHr - restHr).coerceAtLeast(40.0)
    val pctHrr = ((session.avgHeartRate - restHr) / hrr).coerceIn(0.45, 1.0)

    // ACSM running VO2 (mL/kg/min) = 3.5 + 0.2 * speed(m/min)
    val submaxVo2 = 3.5 + 0.2 * speedMPerMin
    val estimated = (submaxVo2 / pctHrr).roundToInt().coerceIn(20, 85)

    val (rating, color) = when {
        estimated >= 55 -> "Superior" to Color(0xFF107C41)
        estimated >= 47 -> "Excellent" to Color(0xFF0078D7)
        estimated >= 40 -> "Good" to Color(0xFFFFB900)
        estimated >= 33 -> "Fair" to Color(0xFFFF8C00)
        else -> "Developing" to Color(0xFFE81123)
    }
    return WorkoutVo2MaxEstimate(vo2Max = estimated, rating = rating, accentColor = color)
}
