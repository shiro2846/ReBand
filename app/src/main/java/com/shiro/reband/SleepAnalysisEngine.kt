package com.shiro.reband

import kotlin.math.pow
import kotlin.math.roundToInt
import kotlin.math.sqrt

/**
 * Represents a single 30-second physiological analysis window (epoch)
 * combining cardiac signals, actigraphy movement, signal quality, and HRV.
 */
data class SleepAnalysisEpoch(
    val epochIndex: Int,
    val startTime: Long,
    val endTime: Long,
    val hrMean: Double?,
    val hrMin: Int?,
    val hrMax: Int?,
    val hrCount: Int,
    val hrQualityMean: Double?,
    val hrQualityRatio: Double?, // Ratio of samples with accuracy >= LOCKED_HR_RAW_QUALITY_THRESHOLD
    val hrvRmssd: Double?, // True beat-to-beat RMSSD (ms), null if beat intervals are unavailable
    val hrSampleVariabilityBpm: Double?, // Sample-to-sample HR variation proxy (bpm)
    val motionDeltaSteps: Int,
    val skinTempMean: Double?,
    val gsrMean: Long?,
    val isAwakeMarker: Boolean,
    val hasHr: Boolean,
    val hasMotion: Boolean,
    val hasTemp: Boolean,
    val hasGsr: Boolean,
    val isCoverageSufficient: Boolean,
    val missingReason: String? = null,
    val usesArchiveCandidates: Boolean = false
) {
    val durationMs: Long get() = (endTime - startTime).coerceAtLeast(0L)
    val durationSeconds: Long get() = durationMs / 1000L
}

/**
 * A contiguous block of classified sleep stage for hypnogram rendering.
 */
data class SleepStageBlock(
    val stage: String, // "AWAKE", "LIGHT", "DEEP", "UNKNOWN"
    val startTime: Long,
    val endTime: Long,
    val durationMinutes: Double,
    val avgHeartRate: Int?,
    val minHeartRate: Int?,
    val maxHeartRate: Int?,
    val avgHrvRmssd: Double?,
    val sampleHrVariabilityBpm: Double? = null,
    val totalMotionSteps: Int,
    val avgQualityScore: Double?,
    val modelVersion: String,
    val unknownReason: String? = null,
    val epochCount: Int = 1
)

/**
 * Pipeline for windowed multi-signal sleep analysis and hypnogram staging.
 */
object SleepAnalysisEngine {
    const val BASE_EPOCH_MS = 30_000L // Classifier baseline for threshold scaling
    const val EPOCH_DURATION_MS = BASE_EPOCH_MS // Retained name; callers may override
    const val MODEL_VERSION = "ESTIMATED_WINDOWED_CARDIAC_ACTIGRAPHY_V2"
    private const val QUALITY_LOCK_THRESHOLD = SensorLogParser.LOCKED_HR_RAW_QUALITY_THRESHOLD

    /**
     * Chooses an epoch size that best suits the observed sample density.
     *
     * Dense data (median interval < 15 s) keeps the 30 s baseline so the classifier
     * thresholds remain unchanged. Sparse data grows the epoch up to 5 min so each
     * epoch is likely to contain at least one observation, rather than leaving most
     * epochs empty (which produces the "3% coverage" artifact on a night with
     * only ~53 timestamp clusters).
     */
    fun chooseAdaptiveEpochSize(timestamps: List<Long>): Long {
        if (timestamps.size < 2) return BASE_EPOCH_MS
        val sorted = timestamps.distinct().sorted()
        if (sorted.size < 2) return BASE_EPOCH_MS
        val intervals = sorted.zipWithNext { a, b -> b - a }
            .filter { it >= 15_000L }
            .sorted()
        if (intervals.isEmpty()) return BASE_EPOCH_MS
        val median = intervals[intervals.size / 2]
        return when {
            median <= BASE_EPOCH_MS -> BASE_EPOCH_MS // 30 s
            median <= 60_000L -> 60_000L // 1 m
            median <= 120_000L -> 120_000L // 2 m
            median <= 300_000L -> 300_000L // 5 m
            else -> 600_000L // 10 m for sparse background Band 2 HR
        }
    }

    /**
     * Step 2: Build a timeline of analysis windows from raw observations and sleep samples.
     * Supports automatic density-based adaptive epoch sizing (30s up to 5min).
     */
    fun buildTimeline(
        session: BandSleepSessionEntity,
        rawObservations: List<BandRawObservationEntity>,
        sleepSamples: List<BandSleepSampleEntity>,
        allowArchiveCandidates: Boolean = false,
        epochDurationMs: Long = 0L // 0 = auto from data density
    ): List<SleepAnalysisEpoch> {
        val sessionStart = session.startTime
        val sessionEnd = session.endTime
        if (sessionEnd <= sessionStart) return emptyList()

        // Filter observations and samples strictly to this session's device and time window
        val scopedRaw = rawObservations.filter {
            allowArchiveCandidates &&
            it.deviceKey == session.deviceKey && it.timestamp in sessionStart until sessionEnd
        }
        val scopedSamples = sleepSamples.filter {
            it.deviceKey == session.deviceKey && it.timestamp in sessionStart until sessionEnd &&
                (it.source in setOf("LIVE_BAND", "LOG_ARCHIVE") ||
                    (allowArchiveCandidates && it.source == "LOG_ARCHIVE_CANDIDATE"))
        }
        val usesCandidates = scopedRaw.isNotEmpty() || scopedSamples.any { it.source == "LOG_ARCHIVE_CANDIDATE" }

        val effectiveEpochMs = if (epochDurationMs > 0L) {
            epochDurationMs
        } else {
            val inWindow = scopedRaw.filter { it.streamTag == 0x80 }
                .map { it.timestamp } + scopedSamples.map { it.timestamp }
            chooseAdaptiveEpochSize(inWindow)
        }

        val rawEpochCount = ((sessionEnd - sessionStart + effectiveEpochMs - 1) / effectiveEpochMs).toInt().coerceAtLeast(1)
        val remainderMs = (sessionEnd - sessionStart) % effectiveEpochMs
        val epochCount = if (rawEpochCount > 1 && remainderMs in 1L until 5_000L) rawEpochCount - 1 else rawEpochCount

        // Index raw observations by time
        val rawByEpoch = scopedRaw.groupBy { obs ->
            ((obs.timestamp - sessionStart) / effectiveEpochMs).toInt().coerceAtMost(epochCount - 1)
        }

        // Index sleep samples by time (for backwards compatibility or live BLE capture)
        val samplesByEpoch = scopedSamples.groupBy { s ->
            ((s.timestamp - sessionStart) / effectiveEpochMs).toInt().coerceAtMost(epochCount - 1)
        }

        val timeline = ArrayList<SleepAnalysisEpoch>(epochCount)

        for (i in 0 until epochCount) {
            val epochStart = sessionStart + i * effectiveEpochMs
            val epochEnd = if (i == epochCount - 1) sessionEnd else minOf(sessionStart + (i + 1) * effectiveEpochMs, sessionEnd)

            val rawInEpoch = rawByEpoch[i].orEmpty()
            val samplesInEpoch = samplesByEpoch[i].orEmpty()

            // 1. Cardiac observations (prefer rawObservations with accuracy, fallback to sleepSamples)
            val hrRaw = rawInEpoch.filter { it.streamTag == 0x80 && (it.heartRateBpm ?: 0) in 30..220 }
            val lockedHrRaw = hrRaw.filter { (it.hrAccuracy ?: 0) >= QUALITY_LOCK_THRESHOLD }
            val bpms: List<Int>
            val qualities: List<Int>
            val hrQualityRatio: Double?

            if (hrRaw.isNotEmpty()) {
                // Provisional optical filter for the explicitly enabled archive experiment.
                qualities = hrRaw.mapNotNull { it.hrAccuracy }
                bpms = lockedHrRaw.mapNotNull { it.heartRateBpm }
                hrQualityRatio = if (qualities.isNotEmpty()) {
                    qualities.count { it >= QUALITY_LOCK_THRESHOLD }.toDouble() / qualities.size.toDouble()
                } else null
            } else {
                // Eligible recorded samples, plus candidates only in the explicit experiment.
                val eligibleSamples = samplesInEpoch.filter {
                    (allowArchiveCandidates || it.source != "LOG_ARCHIVE_CANDIDATE") &&
                    (it.heartRateBpm ?: 0) in 30..220
                }
                bpms = eligibleSamples.mapNotNull { it.heartRateBpm }
                qualities = emptyList()
                hrQualityRatio = when {
                    eligibleSamples.isEmpty() -> null
                    eligibleSamples.all { it.source == "LOG_ARCHIVE_CANDIDATE" } -> null
                    else -> 1.0 // Verified BLE / validated archive samples
                }
            }

            val hrCount = bpms.size
            val hrMean = if (hrCount > 0) bpms.average() else null
            val hrMin = bpms.minOrNull()
            val hrMax = bpms.maxOrNull()

            val hrQualityMean = if (qualities.isNotEmpty()) qualities.average() else null

            // True beat-to-beat HRV (RMSSD) requires millisecond RR intervals, which logger tag 0x80 does not report.
            // Reciprocal BPM conversions cannot reconstruct intervening beats; keep hrvRmssd null.
            val hrvRmssd: Double? = null

            // Sample-to-sample HR variability proxy (bpm standard deviation within epoch)
            val hrSampleVariabilityBpm: Double? = if (bpms.size >= 2) {
                val mean = bpms.average()
                sqrt(bpms.map { (it - mean).pow(2.0) }.average())
            } else {
                null
            }

            // 2. Actigraphy / Movement (tag 0x82 stepDelta)
            val stepDeltas = rawInEpoch.filter { it.streamTag == 0x82 }.mapNotNull { it.stepDelta }
            val motionDelta = stepDeltas.sum()
            val hasMotion = stepDeltas.isNotEmpty() || motionDelta > 0

            // 3. Skin Temperature (tag 0x42)
            val temps = rawInEpoch.filter { it.streamTag == 0x42 }.mapNotNull { it.skinTempCelsius }
            val tempMean = if (temps.isNotEmpty()) temps.average() else null

            // 4. Galvanic Skin Response / Sensor (tag 0x68)
            val gsrs = rawInEpoch.filter { it.streamTag == 0x68 }.mapNotNull { it.gsrOhms }
            val gsrMean = if (gsrs.isNotEmpty()) (gsrs.average()).toLong() else null

            // Logger marker semantics and timestamps have not been validated.
            val isAwakeMarker = false

            // Explicit signal validity flags
            val hasCandidateSampleHr = allowArchiveCandidates && hrRaw.isEmpty() &&
                samplesInEpoch.any { it.source == "LOG_ARCHIVE_CANDIDATE" && (it.heartRateBpm ?: 0) in 1..255 }
            val hasHr = hrCount > 0 && ((hrQualityRatio ?: 0.0) >= 0.5 || hasCandidateSampleHr)
            val hasTemp = tempMean != null
            val hasGsr = gsrMean != null

            val isCoverageSufficient = hasHr || motionDelta > 0
            val missingReason = when {
                isCoverageSufficient -> null
                hrCount == 0 && hrRaw.isNotEmpty() -> "Optical noise · Insufficient signal quality"
                hrCount == 0 -> {
                    if (effectiveEpochMs == BASE_EPOCH_MS) "Sensor gap · No cardiac observation in 30s window"
                    else "Sensor gap · No cardiac observation in ${effectiveEpochMs / 60_000L}m window"
                }
                (hrQualityRatio ?: 0.0) < 0.5 -> "Optical noise · Insufficient signal quality"
                else -> "Unrecorded interval"
            }

            timeline.add(
                SleepAnalysisEpoch(
                    epochIndex = i,
                    startTime = epochStart,
                    endTime = epochEnd,
                    hrMean = hrMean,
                    hrMin = hrMin,
                    hrMax = hrMax,
                    hrCount = hrCount,
                    hrQualityMean = hrQualityMean,
                    hrQualityRatio = hrQualityRatio,
                    hrvRmssd = hrvRmssd,
                    hrSampleVariabilityBpm = hrSampleVariabilityBpm,
                    motionDeltaSteps = motionDelta,
                    skinTempMean = tempMean,
                    gsrMean = gsrMean,
                    isAwakeMarker = isAwakeMarker,
                    hasHr = hasHr,
                    hasMotion = hasMotion,
                    hasTemp = hasTemp,
                    hasGsr = hasGsr,
                    isCoverageSufficient = isCoverageSufficient,
                    missingReason = missingReason,
                    usesArchiveCandidates = usesCandidates
                )
            )
        }

        return timeline
    }

    /**
     * Step 3: Replace simple BPM thresholds with context-aware cardiac + actigraphy classification.
     * Evaluates local changes over time (5-minute rolling trends, nocturnal baseline, motion, autonomic stability).
     */
    fun classifyStages(
        timeline: List<SleepAnalysisEpoch>,
        session: BandSleepSessionEntity
    ): List<SleepStageBlock> {
        if (timeline.isEmpty()) return emptyList()

        // 1. Establish robust resting HR baseline
        val baselineHr: Double = if (session.restingHeartRate in 35..120) {
            session.restingHeartRate.toDouble()
        } else {
            val validHrs = timeline.filter { it.isCoverageSufficient && it.hasHr }.mapNotNull { it.hrMean }.sorted()
            if (validHrs.isNotEmpty()) {
                validHrs[(validHrs.size * 0.2).toInt().coerceIn(0, validHrs.lastIndex)]
            } else {
                60.0
            }
        }

        val fallAsleepTime = if (session.fallAsleepTime > session.startTime) {
            session.fallAsleepTime
        } else {
            session.startTime + (session.timeToFallAsleepSeconds * 1000L).coerceAtLeast(0L)
        }

        val epochStages = Array(timeline.size) { "UNKNOWN" }
        val epochReasons = arrayOfNulls<String>(timeline.size)

        // 2. Rolling window features (local 2-minute stability radius = 5 epochs centered)
        val stabilityRadius = 2
        for (i in timeline.indices) {
            val epoch = timeline[i]

            if (!epoch.isCoverageSufficient) {
                epochStages[i] = "UNKNOWN"
                epochReasons[i] = epoch.missingReason ?: "Insufficient sensor signal"
                continue
            }

            val windowStart = (i - stabilityRadius).coerceAtLeast(0)
            val windowEnd = (i + stabilityRadius).coerceAtMost(timeline.lastIndex)
            val windowEpochs = timeline.subList(windowStart, windowEnd + 1)

            // Rejected poor-quality epochs must NOT be included in rolling averages
            val validWindowEpochs = windowEpochs.filter { it.isCoverageSufficient && it.hasHr && it.hrMean != null }
            val windowHrs = validWindowEpochs.mapNotNull { it.hrMean }
            val rollingHrMean = if (windowHrs.isNotEmpty()) windowHrs.average() else epoch.hrMean
            val rollingHrStd = if (windowHrs.size >= 2) {
                val mean = windowHrs.average()
                sqrt(windowHrs.map { (it - mean).pow(2.0) }.average())
            } else {
                0.0
            }
            // Normalize motion to a 30-second-equivalent so thresholds stay calibrated across epoch sizes
            val epochMs = (epoch.endTime - epoch.startTime).coerceAtLeast(1L)
            val motionPer30s = epoch.motionDeltaSteps.toDouble() * BASE_EPOCH_MS / epochMs

            val prevMotion = timeline.getOrNull(i - 1)?.motionDeltaSteps ?: 0
            val nextMotion = timeline.getOrNull(i + 1)?.motionDeltaSteps ?: 0
            val actigraphyScore = epoch.motionDeltaSteps.toDouble() + 0.25 * (prevMotion + nextMotion)
            val actigraphyPer30s = actigraphyScore * BASE_EPOCH_MS / epochMs

            // Staging criteria
            val currentHr = epoch.hrMean ?: rollingHrMean ?: baselineHr
            val isBeforeSleepOnset = epoch.startTime < fallAsleepTime

            val isRemAutonomic = !isBeforeSleepOnset &&
                    motionPer30s < 2.0 &&
                    actigraphyPer30s < 3.0 &&
                    currentHr in (baselineHr + 1.5)..(baselineHr + 9.5) &&
                    (rollingHrStd >= 2.8 || (epoch.hrSampleVariabilityBpm ?: 0.0) >= 2.5)

            val stage = when {
                isBeforeSleepOnset -> "AWAKE"
                epoch.isAwakeMarker || motionPer30s >= 8.0 || actigraphyPer30s >= 8.0 -> "AWAKE"
                currentHr >= baselineHr + 10.0 || (rollingHrMean != null && rollingHrMean >= baselineHr + 8.0) -> "AWAKE"
                // Deep sleep: cardiac parasympathetic stability (HR at/below baseline, minimal variation, stillness)
                currentHr <= baselineHr + 2.5 && motionPer30s == 0.0 && rollingHrStd <= 3.5 -> "DEEP"
                // REM-like sleep: stillness paired with elevated cardiac variability
                isRemAutonomic -> "REM"
                else -> "LIGHT"
            }

            epochStages[i] = stage
        }

        // 3. Physiological continuity filter: 3-epoch majority filter to prevent artificial rapid toggling
        for (i in 1 until (timeline.size - 1)) {
            val prev = epochStages[i - 1]
            val curr = epochStages[i]
            val next = epochStages[i + 1]
            if (curr != "UNKNOWN" && prev != "UNKNOWN" && prev == next && curr != prev) {
                val epochMs = (timeline[i].endTime - timeline[i].startTime).coerceAtLeast(1L)
                val motionPer30s = timeline[i].motionDeltaSteps.toDouble() * BASE_EPOCH_MS / epochMs
                val hasExplicitWake = timeline[i].isAwakeMarker ||
                        timeline[i].startTime < fallAsleepTime ||
                        motionPer30s >= 5.0
                // Explicit wake markers must survive smoothing
                if (!hasExplicitWake && timeline[i].motionDeltaSteps == 0) {
                    epochStages[i] = prev
                }
            }
        }

        // 4. Merge contiguous epochs into stepped blocks
        val blocks = mutableListOf<SleepStageBlock>()
        var blockStart = timeline[0].startTime
        var blockStage = epochStages[0]
        var blockReason = epochReasons[0]
        var blockEpochs = mutableListOf(timeline[0])

        for (i in 1 until timeline.size) {
            val stage = epochStages[i]
            val reason = epochReasons[i]
            val epoch = timeline[i]

            if (stage == blockStage && (stage != "UNKNOWN" || reason == blockReason)) {
                blockEpochs.add(epoch)
            } else {
                blocks.add(createBlock(blockStage, blockStart, epoch.startTime, blockEpochs, blockReason))
                blockStart = epoch.startTime
                blockStage = stage
                blockReason = reason
                blockEpochs = mutableListOf(epoch)
            }
        }

        if (blockEpochs.isNotEmpty()) {
            blocks.add(createBlock(blockStage, blockStart, timeline.last().endTime, blockEpochs, blockReason))
        }

        return blocks
    }

    private fun createBlock(
        stage: String,
        startTime: Long,
        endTime: Long,
        epochs: List<SleepAnalysisEpoch>,
        unknownReason: String?
    ): SleepStageBlock {
        val durationMin = ((endTime - startTime) / 60_000.0).coerceAtLeast(0.5)
        val hrs = epochs.mapNotNull { it.hrMean }
        val mins = epochs.mapNotNull { it.hrMin }
        val maxs = epochs.mapNotNull { it.hrMax }
        val rmssds = epochs.mapNotNull { it.hrvRmssd }
        val sampleVarProxies = epochs.mapNotNull { it.hrSampleVariabilityBpm }
        val qualities = epochs.mapNotNull { it.hrQualityMean }
        val totalMotion = epochs.sumOf { it.motionDeltaSteps }

        return SleepStageBlock(
            stage = stage,
            startTime = startTime,
            endTime = endTime,
            durationMinutes = durationMin,
            avgHeartRate = if (hrs.isNotEmpty()) hrs.average().roundToInt() else null,
            minHeartRate = mins.minOrNull(),
            maxHeartRate = maxs.maxOrNull(),
            avgHrvRmssd = if (rmssds.isNotEmpty()) rmssds.average() else null,
            sampleHrVariabilityBpm = if (sampleVarProxies.isNotEmpty()) sampleVarProxies.average() else null,
            totalMotionSteps = totalMotion,
            avgQualityScore = if (qualities.isNotEmpty()) qualities.average() else null,
            modelVersion = if (epochs.any { it.usesArchiveCandidates }) "ESTIMATED_UNVERIFIED_ARCHIVE_WINDOWED_V1" else MODEL_VERSION,
            unknownReason = unknownReason,
            epochCount = epochs.size
        )
    }
}
