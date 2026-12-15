package com.shiro.reband

import java.time.Instant
import java.time.ZoneId
import kotlin.math.roundToInt

/**
 * Offline Auto-Sleep Detector for Microsoft Band 2 (works on 100% stock AND custom firmware).
 *
 * Scans the Band's 24/7 background circular EFlash sensor log (synced via [SleepLogImporter])
 * to detect un-tagged sleep sessions — even if the phone was dead or out of Bluetooth range
 * all night. Sessions overlapping an existing manual firmware/archive sleep summary are skipped.
 */
object AutoSleepSessionDetector {

    const val AUTO_DETECTED_SLEEP_SOURCE = "AUTO_DETECTED_LOG"

    private const val BUCKET_MS = 5L * 60_000L          // 5-minute buckets
    private const val MAX_GAP_BUCKETS = 4               // up to 20 min gap (10-min background HR cadence)
    private const val MAX_MID_WAKE_BUCKETS = 3          // up to 15 min brief wake inside sleep
    private const val MIN_SLEEP_DURATION_MS = 90L * 60_000L   // 90 min minimum
    private const val MAX_SLEEP_DURATION_MS = 14L * 3_600_000L // 14 h cap
    private const val DAYTIME_MIN_DURATION_MS = 3L * 3_600_000L // 3 h min if starting 7 AM - 8 PM
    private const val QUIET_STEP_THRESHOLD = 4          // <= 4 steps per 5-min bucket
    private const val MIN_WORN_OBSERVATIONS = 2         // prevents nightstand false positives

    private data class Bucket(
        val index: Long,
        val startMs: Long,
        val steps: Int,
        val avgHr: Double?,
        val minTempC: Double?,
        val hasWornSignal: Boolean
    )

    fun detectSessions(
        deviceKey: String,
        observations: List<BandRawObservationEntity>,
        stepRecords: List<StepRecord> = emptyList(),
        existingSessions: List<BandSleepSessionEntity> = emptyList(),
        zone: ZoneId = ZoneId.systemDefault()
    ): List<BandSleepSessionEntity> {
        if (observations.isEmpty()) return emptyList()

        val sortedObs = observations.filter { it.timestamp > 0L }.sortedBy { it.timestamp }
        if (sortedObs.isEmpty()) return emptyList()

        // 1. Estimate resting HR baseline (25th percentile of valid HR readings)
        val validHrs = sortedObs.mapNotNull { it.heartRateBpm }.filter { it in 35..140 }.sorted()
        val restingBaseline = if (validHrs.size >= 4) {
            validHrs[(validHrs.size * 0.25).toInt()].toDouble()
        } else {
            65.0
        }

        // 2. Aggregate observations + step records into 5-minute buckets
        val stepsByBucket = mutableMapOf<Long, Int>()
        var prevStepCount: Long? = null
        for (obs in sortedObs) {
            val b = obs.timestamp / BUCKET_MS
            val delta = when {
                obs.stepDelta != null && obs.stepDelta >= 0 -> obs.stepDelta
                obs.stepCount != null -> {
                    val d = prevStepCount?.let { prev ->
                        if (obs.stepCount >= prev) (obs.stepCount - prev).coerceAtMost(500L).toInt() else 0
                    } ?: 0
                    prevStepCount = obs.stepCount
                    d
                }
                else -> 0
            }
            if (delta > 0) stepsByBucket[b] = (stepsByBucket[b] ?: 0) + delta
        }
        val sortedSteps = stepRecords.filter { it.timestamp > 0L }.sortedBy { it.timestamp }
        for (i in 1 until sortedSteps.size) {
            val prev = sortedSteps[i - 1]
            val cur = sortedSteps[i]
            if (cur.timestamp - prev.timestamp in 1..(20L * 60_000L) && cur.totalSteps >= prev.totalSteps) {
                val d = (cur.totalSteps - prev.totalSteps).coerceAtMost(500L).toInt()
                val b = cur.timestamp / BUCKET_MS
                stepsByBucket[b] = maxOf(stepsByBucket[b] ?: 0, d)
            }
        }

        val obsByBucket = sortedObs.groupBy { it.timestamp / BUCKET_MS }
        val allBucketIndices = (obsByBucket.keys + stepsByBucket.keys).sorted()
        if (allBucketIndices.size < 4) return emptyList()

        val buckets = allBucketIndices.map { idx ->
            val list = obsByBucket[idx].orEmpty()
            val hrs = list.mapNotNull { it.heartRateBpm }.filter { it in 35..140 }
            val temps = list.mapNotNull { it.skinTempCelsius }.filter { it in 15.0..42.0 }
            val hasGsr = list.any { (it.gsrOhms ?: 0L) > 0L }
            val minTemp = temps.minOrNull()
            val hasWorn = hrs.isNotEmpty() || (minTemp != null && minTemp >= 27.0) || hasGsr
            Bucket(
                index = idx,
                startMs = idx * BUCKET_MS,
                steps = stepsByBucket[idx] ?: 0,
                avgHr = if (hrs.isNotEmpty()) hrs.average() else null,
                minTempC = minTemp,
                hasWornSignal = hasWorn
            )
        }

        fun isQuiet(b: Bucket): Boolean {
            if (b.steps > QUIET_STEP_THRESHOLD) return false
            if (b.minTempC != null && b.minTempC < 26.5) return false // explicitly off-wrist
            if (b.avgHr != null && b.avgHr > restingBaseline + 16.0) return false
            return true
        }

        // 3. Extract contiguous quiet windows (bridging short gaps & brief mid-sleep awakenings)
        val rawWindows = mutableListOf<Pair<Int, Int>>() // inclusive bucket indices into `buckets`
        var winStart = -1
        var lastQuiet = -1
        var wakeRun = 0

        for (i in buckets.indices) {
            val cur = buckets[i]
            val gapTooLarge = lastQuiet >= 0 && (cur.index - buckets[lastQuiet].index) > MAX_GAP_BUCKETS
            if (gapTooLarge && winStart >= 0) {
                rawWindows.add(winStart to lastQuiet)
                winStart = -1
                lastQuiet = -1
                wakeRun = 0
            }

            if (isQuiet(cur)) {
                if (winStart < 0) winStart = i
                lastQuiet = i
                wakeRun = 0
            } else if (winStart >= 0) {
                // Off-wrist immediately closes the window
                val offWrist = cur.minTempC != null && cur.minTempC < 26.5
                wakeRun++
                if (offWrist || wakeRun > MAX_MID_WAKE_BUCKETS) {
                    rawWindows.add(winStart to lastQuiet)
                    winStart = -1
                    lastQuiet = -1
                    wakeRun = 0
                }
            }
        }
        if (winStart >= 0 && lastQuiet >= winStart) {
            rawWindows.add(winStart to lastQuiet)
        }

        // 4. Filter candidate windows and score them via SleepAnalysisEngine
        val authoritativeExisting = existingSessions.filter {
            it.summarySource in setOf("FIRMWARE_SUMMARY", ARCHIVE_SLEEP_SUMMARY_SOURCE)
        }

        val detected = mutableListOf<BandSleepSessionEntity>()
        for ((sIdx, eIdx) in rawWindows) {
            val startMs = buckets[sIdx].startMs
            val endMs = buckets[eIdx].startMs + BUCKET_MS
            val durationMs = endMs - startMs
            if (durationMs < MIN_SLEEP_DURATION_MS || durationMs > MAX_SLEEP_DURATION_MS) continue

            val startHour = Instant.ofEpochMilli(startMs).atZone(zone).hour
            val isNocturnalStart = startHour >= 20 || startHour <= 6
            if (!isNocturnalStart && durationMs < DAYTIME_MIN_DURATION_MS) continue

            val wornCount = (sIdx..eIdx).count { buckets[it].hasWornSignal }
            if (wornCount < MIN_WORN_OBSERVATIONS) continue

            // Never overlap an existing manual/firmware sleep session
            val overlapsManual = authoritativeExisting.any { ex ->
                ex.startTime < endMs && startMs < ex.endTime
            }
            if (overlapsManual) continue

            val windowObs = sortedObs.filter { it.timestamp in startMs..endMs }
            val session = buildAutoDetectedSession(deviceKey, startMs, endMs, windowObs)
            detected.add(session)
        }
        return detected
    }

    private fun buildAutoDetectedSession(
        deviceKey: String,
        startMs: Long,
        endMs: Long,
        windowObs: List<BandRawObservationEntity>
    ): BandSleepSessionEntity {
        val durationSeconds = ((endMs - startMs) / 1000L).coerceAtLeast(60L)
        val hrs = windowObs.mapNotNull { it.heartRateBpm }.filter { it in 35..140 }
        val restingHr = if (hrs.isNotEmpty()) hrs.sorted()[(hrs.size * 0.2).toInt()].toLong() else 0L
        val lowestHr = hrs.minOrNull() ?: 0
        val peakHr = hrs.maxOrNull() ?: 0

        val provisional = BandSleepSessionEntity(
            deviceKey = deviceKey,
            startTime = startMs,
            endTime = endMs,
            durationSeconds = durationSeconds,
            timesWokeUp = 0L,
            timeAwakeSeconds = 0L,
            timeAsleepSeconds = durationSeconds,
            caloriesBurned = 0L,
            restingHeartRate = restingHr,
            timeToFallAsleepSeconds = 0L,
            feeling = "UNKNOWN",
            lowestHeartRate = lowestHr,
            peakHeartRate = peakHr,
            isAutoDetected = true,
            summarySource = AUTO_DETECTED_SLEEP_SOURCE
        )
        val epochs = SleepAnalysisEngine.buildTimeline(
            session = provisional,
            rawObservations = windowObs,
            sleepSamples = emptyList(),
            allowArchiveCandidates = true
        )
        val stages = SleepAnalysisEngine.classifyStages(epochs, provisional)

        var awakeSec = 0L
        var restfulSec = 0L
        var restlessSec = 0L
        var wakeCount = 0L
        var prevAwake = false
        var firstSleepMs: Long? = null

        for (block in stages) {
            val blockSec = ((block.endTime - block.startTime) / 1000L).coerceAtLeast(0L)
            when (block.stage) {
                "AWAKE" -> {
                    awakeSec += blockSec
                    if (!prevAwake && firstSleepMs != null) wakeCount++
                    prevAwake = true
                }
                "DEEP", "REM" -> {
                    if (firstSleepMs == null) firstSleepMs = block.startTime
                    restfulSec += blockSec
                    prevAwake = false
                }
                else -> {
                    if (firstSleepMs == null) firstSleepMs = block.startTime
                    restlessSec += blockSec
                    prevAwake = false
                }
            }
        }

        val asleepSec = (restfulSec + restlessSec).coerceIn(0L, durationSeconds)
        val clampedAwakeSec = (durationSeconds - asleepSec).coerceAtLeast(0L)
        val fallAsleepSec = firstSleepMs?.let { ((it - startMs) / 1000L).coerceIn(0L, durationSeconds) } ?: 0L
        val efficiency = ((asleepSec * 100.0) / durationSeconds).roundToInt().coerceIn(0, 100)

        return provisional.copy(
            timesWokeUp = wakeCount,
            timeAwakeSeconds = clampedAwakeSec,
            timeAsleepSeconds = asleepSec,
            timeToFallAsleepSeconds = fallAsleepSec,
            restfulSleepSeconds = restfulSec,
            restlessSleepSeconds = restlessSec,
            nativeEfficiency = efficiency
        )
    }
}
