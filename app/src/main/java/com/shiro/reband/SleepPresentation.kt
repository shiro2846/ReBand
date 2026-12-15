package com.shiro.reband

import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.DayOfWeek
import java.time.format.TextStyle
import java.time.temporal.ChronoUnit
import java.time.temporal.TemporalAdjusters
import java.util.Locale
import kotlin.math.roundToInt
import kotlin.math.sqrt

/** Classic presentation keeps original metrics, with explicitly labelled local chart fallbacks. */
enum class SleepAssessmentMode(val title: String, val subtitle: String) {
    CLASSIC(
        title = "Simple",
        subtitle = "Clean sleep summary & metrics; local charts labelled separately"
    ),
    ENHANCED(
        title = "Detailed",
        subtitle = "Local score breakdown, personal baselines & provenance"
    )
}

/** Component breakdown for [estimatedSleepScore]. */
data class SleepScoreBreakdown(
    val totalScore: Int,
    val durationPoints: Int,
    val maxDurationPoints: Int = 45,
    val efficiencyPoints: Int,
    val maxEfficiencyPoints: Int = 35,
    val wakeupPoints: Int,
    val maxWakeupPoints: Int = 20,
    val asleepSeconds: Long
) {
    val ratingLabel: String
        get() = when {
            totalScore >= 85 && asleepSeconds >= 25_200L -> "Optimal"
            totalScore >= 70 -> "Good"
            totalScore >= 55 -> "Fair"
            else -> "Restless"
        }
}

/**
 * Local estimate, not the original Microsoft/cloud score or a clinical assessment.
 * Up to 45 points for recorded sleep duration (linear to 8 hours), 35 for efficiency,
 * and 20 for uninterrupted sleep (minus 3 per wakeup, minimum zero). Fractions floor.
 */
fun estimatedSleepScore(asleepSec: Long, durationSec: Long, efficiency: Int, awakenings: Long): Int? =
    estimatedSleepScoreBreakdown(asleepSec, durationSec, efficiency, awakenings)?.totalScore

fun estimatedSleepScoreBreakdown(
    asleepSec: Long,
    durationSec: Long,
    efficiency: Int,
    awakenings: Long
): SleepScoreBreakdown? {
    if (durationSec <= 0 || asleepSec !in 0..durationSec || efficiency !in 0..100 || awakenings < 0) return null
    val durationPoints = (asleepSec.coerceAtMost(28_800L) * 45 / 28_800L).toInt()
    val efficiencyPoints = efficiency * 35 / 100
    val wakeupPoints = (20 - awakenings.coerceAtMost(7L) * 3).coerceAtLeast(0L).toInt()
    return SleepScoreBreakdown(
        totalScore = durationPoints + efficiencyPoints + wakeupPoints,
        durationPoints = durationPoints,
        efficiencyPoints = efficiencyPoints,
        wakeupPoints = wakeupPoints,
        asleepSeconds = asleepSec
    )
}

/** Maps the stored firmware feeling enum name or code to a user-readable label. */
fun sleepFeelingLabel(rawFeeling: String?): String {
    val normalized = rawFeeling?.trim()?.uppercase() ?: return "Not recorded"
    return when (normalized) {
        "", "0", "NONE", "NOT_SET", "NOTSET", "UNKNOWN" -> "Not recorded"
        "1", "HAPPY" -> "Happy (1)"
        "2", "CONTENT" -> "Content (2)"
        "3", "BAD" -> "Bad (3)"
        "4", "INJURED" -> "Injured (4)"
        else -> rawFeeling.replace('_', ' ').lowercase().replaceFirstChar { it.uppercase() }
    }
}

/** Clarifies whether sleep efficiency came directly from offset 34 of the v7 firmware summary. */
fun sleepEfficiencyProvenanceLabel(session: BandSleepSessionEntity): String =
    if (session.nativeEfficiency in 0..100) {
        "Band native firmware efficiency (${session.nativeEfficiency}%)"
    } else {
        "Derived ratio (asleep / total duration)"
    }

fun isVerifiedSleepSession(session: BandSleepSessionEntity): Boolean = with(session) {
    summarySource in setOf("FIRMWARE_SUMMARY", "ARCHIVE_SUMMARY_V7", AutoSleepSessionDetector.AUTO_DETECTED_SLEEP_SOURCE) &&
            startTime > 0 && endTime > startTime &&
            durationSeconds > 0 && timeAsleepSeconds in 0..durationSeconds &&
            timeAwakeSeconds in 0..(durationSeconds - timeAsleepSeconds) && timeToFallAsleepSeconds in 0..durationSeconds && timesWokeUp >= 0
}

fun sleepSummarySourceLabel(session: BandSleepSessionEntity): String = when (session.summarySource) {
    "ARCHIVE_SUMMARY_V7" -> "Recovered from Band archive"
    AutoSleepSessionDetector.AUTO_DETECTED_SLEEP_SOURCE -> "Auto-detected from Band log"
    else -> "Band firmware summary"
}

fun recentSleepSessions(
    sessions: List<BandSleepSessionEntity>,
    today: LocalDate = LocalDate.now(),
    zone: ZoneId = ZoneId.systemDefault()
): List<BandSleepSessionEntity> = sessions.filter { session ->
    val date = Instant.ofEpochMilli(session.endTime).atZone(zone).toLocalDate()
    isVerifiedSleepSession(session) && !date.isBefore(today.minusDays(6)) && !date.isAfter(today)
}.sortedByDescending { it.startTime }

private val RECORDED_SAMPLE_SOURCES = setOf("LIVE_BAND", "LOG_ARCHIVE")

private fun sessionSamples(session: BandSleepSessionEntity, samples: List<BandSleepSampleEntity>) = samples
    .filter { it.deviceKey == session.deviceKey && it.timestamp >= session.startTime && it.timestamp < session.endTime }
    .sortedBy { it.timestamp }

fun recordedHeartRateSamples(
    session: BandSleepSessionEntity,
    samples: List<BandSleepSampleEntity>
): List<BandSleepSampleEntity> {
    val samplePoints = sessionSamples(session, samples)
        .filter { it.source in RECORDED_SAMPLE_SOURCES }
        .filter { (it.heartRateBpm ?: 0) in 1..255 }

    return samplePoints.distinctBy { it.timestamp }
}

/**
 * Filters heart rate samples to physiological range (30..220 bpm) and removes isolated
 * single-sample optical spikes that jump >25 bpm from both immediate neighbors within 3 minutes.
 */
fun filterOutlierHeartRateSamples(
    samples: List<BandSleepSampleEntity>,
    maxSpikeDeltaBpm: Int = 25,
    neighborWindowMs: Long = 180_000L
): List<BandSleepSampleEntity> {
    val valid = samples
        .filter { (it.heartRateBpm ?: 0) in 30..220 }
        .distinctBy { it.timestamp }
        .sortedBy { it.timestamp }
    if (valid.size < 3) return valid

    return valid.filterIndexed { index, curr ->
        if (index == 0 || index == valid.lastIndex) return@filterIndexed true
        val prev = valid[index - 1]
        val next = valid[index + 1]
        val dtPrev = curr.timestamp - prev.timestamp
        val dtNext = next.timestamp - curr.timestamp
        if (dtPrev > neighborWindowMs || dtNext > neighborWindowMs) return@filterIndexed true
        val currBpm = curr.heartRateBpm!!
        val prevBpm = prev.heartRateBpm!!
        val nextBpm = next.heartRateBpm!!
        val isIsolatedSpike = kotlin.math.abs(currBpm - prevBpm) > maxSpikeDeltaBpm &&
            kotlin.math.abs(currBpm - nextBpm) > maxSpikeDeltaBpm &&
            kotlin.math.abs(prevBpm - nextBpm) <= maxSpikeDeltaBpm
        !isIsolatedSpike
    }
}

/** Preserve missing intervals instead of drawing a continuous curve across long gaps. */
fun heartRateSegments(
    samples: List<BandSleepSampleEntity>,
    maxGapMillis: Long = 300_000L
): List<List<BandSleepSampleEntity>> {
    val valid = filterOutlierHeartRateSamples(samples)

    val segments = mutableListOf<MutableList<BandSleepSampleEntity>>()
    for (sample in valid) {
        val current = segments.lastOrNull()
        if (current == null || sample.timestamp - current.last().timestamp > maxGapMillis) {
            segments += mutableListOf(sample)
        } else {
            current += sample
        }
    }
    return segments
}

fun recordedHeartRateSegments(
    session: BandSleepSessionEntity,
    samples: List<BandSleepSampleEntity>
): List<List<BandSleepSampleEntity>> =
    heartRateSegments(recordedHeartRateSamples(session, samples))

/**
 * Bins heart rate samples into 60-second median buckets to eliminate sensor jitter
 * and vertical scatter, while preserving signal gaps longer than [maxGapMillis].
 */
fun smoothHeartRateSamples(
    samples: List<BandSleepSampleEntity>,
    bucketDurationMs: Long = 60_000L,
    maxGapMillis: Long = 300_000L
): List<List<BandSleepSampleEntity>> {
    val valid = filterOutlierHeartRateSamples(samples)
    if (valid.isEmpty()) return emptyList()

    // 1. Group into time buckets of bucketDurationMs and compute median BPM
    val buckets = valid.groupBy { it.timestamp / bucketDurationMs }
    val binnedSamples = buckets.map { (bucketIndex, bucketSamples) ->
        val sortedBpms = bucketSamples.mapNotNull { it.heartRateBpm }.sorted()
        val medianBpm = sortedBpms[sortedBpms.size / 2]
        val avgTime = (bucketIndex * bucketDurationMs) + (bucketDurationMs / 2)
        BandSleepSampleEntity(
            deviceKey = bucketSamples.first().deviceKey,
            timestamp = avgTime,
            heartRateBpm = medianBpm,
            source = bucketSamples.first().source
        )
    }.sortedBy { it.timestamp }

    // 2. Segment by maxGapMillis so missing data periods are not bridged
    val segments = mutableListOf<MutableList<BandSleepSampleEntity>>()
    for (sample in binnedSamples) {
        val current = segments.lastOrNull()
        if (current == null || sample.timestamp - current.last().timestamp > maxGapMillis) {
            segments += mutableListOf(sample)
        } else {
            current += sample
        }
    }
    return segments
}

/** Hourly timeline tick for charting sleep hypnograms and heart rate curves. */
data class SleepTimeTick(
    val timestamp: Long,
    val isMidnight: Boolean,
    val hour: Int
)

/**
 * Computes top-of-the-hour timestamps between session startTime and endTime.
 * Emphasizes midnight (00:00) crossings as circadian landmarks.
 */
fun computeSleepTimeTicks(
    startTime: Long,
    endTime: Long,
    zone: ZoneId = ZoneId.systemDefault()
): List<SleepTimeTick> {
    if (endTime <= startTime) return emptyList()

    val ticks = mutableListOf<SleepTimeTick>()
    val startZoned = Instant.ofEpochMilli(startTime).atZone(zone)

    var current = startZoned.truncatedTo(ChronoUnit.HOURS)
    if (current.toInstant().toEpochMilli() <= startTime) {
        current = current.plusHours(1)
    }

    while (current.toInstant().toEpochMilli() < endTime) {
        val t = current.toInstant().toEpochMilli()
        ticks += SleepTimeTick(
            timestamp = t,
            isMidnight = current.hour == 0,
            hour = current.hour
        )
        current = current.plusHours(1)
    }

    return ticks
}

data class RecordedSleepStageInterval(val stage: String, val startTime: Long, val endTime: Long)

fun hasKnownRecordedStages(intervals: List<RecordedSleepStageInterval>): Boolean =
    intervals.any { it.stage in setOf("AWAKE", "LIGHT", "DEEP") }

/** Chart-only presentation; an estimated interval must never be persisted as a recorded stage. */
data class ClassicSleepHypnogram(
    val intervals: List<RecordedSleepStageInterval>,
    val isEstimated: Boolean
)

fun classicSleepHypnogram(
    session: BandSleepSessionEntity,
    rawObservations: List<BandRawObservationEntity>,
    samples: List<BandSleepSampleEntity>
): ClassicSleepHypnogram {
    val recorded = recordedStageIntervals(session, samples)
    if (hasKnownRecordedStages(recorded)) {
        return ClassicSleepHypnogram(recorded, isEstimated = false)
    }
    val raw = rawObservations.filter {
        it.deviceKey == session.deviceKey && it.timestamp >= session.startTime && it.timestamp < session.endTime
    }
    // Candidates are a chart-only fallback and cannot override recorded cardiac input.
    val useCandidates = recordedHeartRateSamples(session, samples).isEmpty()
    val timeline = SleepAnalysisEngine.buildTimeline(session, raw, sessionSamples(session, samples), allowArchiveCandidates = useCandidates)
    val rawEstimated = SleepAnalysisEngine.classifyStages(timeline, session)
        .filter { it.stage in setOf("AWAKE", "LIGHT", "REM", "DEEP") }
        .map { block ->
            val classicStage = if (block.stage == "REM") "LIGHT" else block.stage
            RecordedSleepStageInterval(classicStage, block.startTime, block.endTime)
        }
    val merged = mutableListOf<RecordedSleepStageInterval>()
    for (interval in rawEstimated) {
        val prev = merged.lastOrNull()
        if (prev != null && prev.stage == interval.stage && interval.startTime - prev.endTime <= 5_000L) {
            merged[merged.lastIndex] = prev.copy(endTime = maxOf(prev.endTime, interval.endTime))
        } else {
            merged += interval
        }
    }
    return ClassicSleepHypnogram(merged, isEstimated = merged.isNotEmpty())
}

/**
 * Only explicit stage observations; never infer stages from HR/movement or bridge a >5m gap.
 * An observation lasts until the next observation, at most five minutes. The final sample
 * has no recorded ending, so it does not create an interval.
 */
fun recordedStageIntervals(
    session: BandSleepSessionEntity,
    samples: List<BandSleepSampleEntity>
): List<RecordedSleepStageInterval> =
    sessionSamples(session, samples)
        .filter { it.source in RECORDED_SAMPLE_SOURCES }
        .groupBy { it.timestamp }.values.map { atTime ->
            atTime.firstOrNull { it.stage in setOf("DEEP", "LIGHT", "AWAKE", "UNKNOWN") } ?: atTime.first()
        }.zipWithNext().mapNotNull { (current, next) ->
            val stage = current.stage?.takeIf { it in setOf("DEEP", "LIGHT", "AWAKE", "UNKNOWN") }
            if (stage == null || next.timestamp - current.timestamp !in 1..300_000L) null
            else RecordedSleepStageInterval(stage, current.timestamp, next.timestamp)
        }

/**
 * Provenance-isolated stage interval used only in Enhanced mode when recorded HR samples
 * are available across the session window. Never overwrites recorded stages.
 */
data class EstimatedSleepStageInterval(
    val stage: String,
    val startTime: Long,
    val endTime: Long,
    val modelVersion: String = "ESTIMATED_LOCAL_HR_V1"
)

/**
 * Experimental, unvalidated heuristic using actual overnight HR samples.
 * These thresholds do not reproduce Microsoft's cloud classifier or establish stage accuracy.
 * Generates intervals ONLY when actual overnight HR samples
 * exist inside [session.startTime, session.endTime). Returns an empty list when only the 54-byte
 * firmware summary is available (never fabricates stages from aggregate totals).
 */
fun estimateLocalStageIntervalsFromHeartRate(
    session: BandSleepSessionEntity,
    samples: List<BandSleepSampleEntity>
): List<EstimatedSleepStageInterval> {
    if (!isVerifiedSleepSession(session)) return emptyList()
    return estimateStageIntervals(session, recordedHeartRateSamples(session, samples), "ESTIMATED_LOCAL_HR_V1")
}

private fun estimateStageIntervals(
    session: BandSleepSessionEntity,
    hrSamples: List<BandSleepSampleEntity>,
    modelVersion: String
): List<EstimatedSleepStageInterval> {
    if (hrSamples.size < 12) return emptyList()

    val baselineHr = if (session.restingHeartRate in 35..120) {
        session.restingHeartRate.toDouble()
    } else {
        val sorted = hrSamples.mapNotNull { it.heartRateBpm }.sorted()
        sorted[(sorted.size * 0.2).toInt().coerceIn(0, sorted.lastIndex)].toDouble()
    }

    val rawIntervals = hrSamples.zipWithNext().mapNotNull { (current, next) ->
        val dt = next.timestamp - current.timestamp
        if (dt !in 1..300_000L) return@mapNotNull null
        val bpm = current.heartRateBpm ?: return@mapNotNull null
        val nextBpm = next.heartRateBpm ?: bpm
        val meanBpm = (bpm + nextBpm) / 2.0
        val deltaBpm = kotlin.math.abs(nextBpm - bpm)

        val stage = when {
            current.timestamp < session.fallAsleepTime -> "AWAKE"
            meanBpm >= baselineHr + 12.0 || deltaBpm >= 10 -> "AWAKE"
            meanBpm <= baselineHr + 2.0 && deltaBpm <= 3 -> "DEEP"
            else -> "LIGHT"
        }
        EstimatedSleepStageInterval(stage = stage, startTime = current.timestamp, endTime = next.timestamp, modelVersion = modelVersion)
    }

    if (rawIntervals.isEmpty()) return emptyList()
    // Merge adjacent contiguous intervals with the same stage and modelVersion
    val merged = mutableListOf<EstimatedSleepStageInterval>()
    for (interval in rawIntervals) {
        val prev = merged.lastOrNull()
        if (prev != null && prev.stage == interval.stage && prev.endTime == interval.startTime) {
            merged[merged.lastIndex] = prev.copy(endTime = interval.endTime)
        } else {
            merged += interval
        }
    }
    return merged
}

/**
 * Smooths dense or jittery sleep stage blocks for visual presentation on the hypnogram canvas.
 * Merges adjacent identical stages and filters transient sub-2-minute flip-flops
 * between identical stages (e.g. brief optical noise spikes), preserving genuine
 * wake-up events (>= 45 seconds) and total covered span.
 */
fun smoothStageBlocksForDisplay(
    blocks: List<SleepStageBlock>,
    minFlipFlopDurationMs: Long = 120_000L
): List<SleepStageBlock> {
    if (blocks.size <= 1) return blocks

    // 1. Initial pass: merge consecutive identical stages (allowing <= 2s boundary jitter)
    val merged = mutableListOf<SleepStageBlock>()
    for (b in blocks) {
        val last = merged.lastOrNull()
        if (last != null && last.stage == b.stage && (b.startTime - last.endTime) <= 2_000L) {
            merged[merged.lastIndex] = last.copy(
                endTime = maxOf(last.endTime, b.endTime),
                durationMinutes = ((maxOf(last.endTime, b.endTime) - last.startTime) / 60_000.0).coerceAtLeast(0.1)
            )
        } else {
            merged.add(b)
        }
    }

    if (merged.size <= 2) return merged

    // 2. Filter transient stage flip-flops between identical surrounding stages
    val smoothed = mutableListOf<SleepStageBlock>()
    var i = 0
    while (i < merged.size) {
        val curr = merged[i]
        val prev = smoothed.lastOrNull()
        val next = merged.getOrNull(i + 1)
        val dur = curr.endTime - curr.startTime

        if (prev != null && next != null &&
            prev.stage == next.stage &&
            curr.stage != prev.stage &&
            (curr.stage != "AWAKE" || dur < 45_000L) &&
            dur < minFlipFlopDurationMs
        ) {
            smoothed[smoothed.lastIndex] = prev.copy(
                endTime = next.endTime,
                durationMinutes = ((next.endTime - prev.startTime) / 60_000.0).coerceAtLeast(0.1)
            )
            i += 2
        } else if (prev != null && prev.stage == curr.stage && prev.endTime == curr.startTime) {
            smoothed[smoothed.lastIndex] = prev.copy(
                endTime = curr.endTime,
                durationMinutes = ((curr.endTime - prev.startTime) / 60_000.0).coerceAtLeast(0.1)
            )
            i++
        } else {
            smoothed.add(curr)
            i++
        }
    }

    return smoothed
}

/** Data quality and provenance summary for a sleep session. */
data class SleepDataCoverage(
    val summarySource: String,
    val hasNativeEfficiency: Boolean,
    val liveHrSampleCount: Int,
    val archivedHrSampleCount: Int,
    val totalHrSampleCount: Int,
    val hrTimelineCoveragePercent: Int,
    val minHeartRateBpm: Int?,
    val maxHeartRateBpm: Int?,
    val avgHeartRateBpm: Int?,
    val nocturnalHrDipPercent: Int?,
    val recordedStageCoveragePercent: Int,
    val estimatedStageCoveragePercent: Int,
    val candidateArchiveHrSampleCount: Int = 0
)

fun computeSleepDataCoverage(
    session: BandSleepSessionEntity,
    samples: List<BandSleepSampleEntity>,
    rawObservations: List<BandRawObservationEntity> = emptyList()
): SleepDataCoverage {
    val inWindow = sessionSamples(session, samples)
    val liveHrCount = inWindow.count { it.source == "LIVE_BAND" && it.heartRateBpm in 1..255 }
    val archiveHrCount = inWindow.count { it.source == "LOG_ARCHIVE" && it.heartRateBpm in 1..255 }

    val rawHrCandidates = rawObservations.filter {
        it.deviceKey == session.deviceKey && it.streamTag == 0x80 &&
            it.timestamp in session.startTime until session.endTime
    }
    val candidateHrCount = if (rawHrCandidates.isNotEmpty()) {
        rawHrCandidates.count {
            (it.hrAccuracy ?: 0) >= SensorLogParser.LOCKED_HR_RAW_QUALITY_THRESHOLD &&
                (it.heartRateBpm ?: 0) in 1..255
        }
    } else {
        inWindow.count { it.source == "LOG_ARCHIVE_CANDIDATE" && it.heartRateBpm in 1..255 }
    }

    val deduplicatedHr = recordedHeartRateSamples(session, samples)
    val hrValues = deduplicatedHr.mapNotNull { it.heartRateBpm }

    val sessionSpanMs = (session.endTime - session.startTime).coerceAtLeast(1L)
    val hrCoveredMs = deduplicatedHr.zipWithNext().sumOf { (a, b) ->
        val gap = b.timestamp - a.timestamp
        if (gap in 1..300_000L) gap else 0L
    }
    val hrCoveragePct = ((hrCoveredMs * 100L) / sessionSpanMs).toInt().coerceIn(0, 100)

    val recordedStages = recordedStageIntervals(session, samples)
    val recordedStageMs = recordedStages.filter { it.stage != "UNKNOWN" }
        .sumOf { (it.endTime - it.startTime).coerceAtLeast(0L) }
    val recordedStagePct = ((recordedStageMs * 100L) / sessionSpanMs).toInt().coerceIn(0, 100)

    val estimatedStagePct = if (!hasKnownRecordedStages(recordedStages)) {
        val hasVerifiedInputs = deduplicatedHr.isNotEmpty()
        val timeline = if (hasVerifiedInputs) {
            SleepAnalysisEngine.buildTimeline(session, rawObservations, samples, allowArchiveCandidates = false)
        } else {
            emptyList()
        }
        val classifiedBlocks = if (timeline.isNotEmpty()) {
            SleepAnalysisEngine.classifyStages(timeline, session)
        } else {
            emptyList()
        }
        if (classifiedBlocks.isNotEmpty()) {
            val estimatedStageMs = classifiedBlocks.filter { it.stage != "UNKNOWN" }
                .sumOf { (it.endTime - it.startTime).coerceAtLeast(0L) }
            ((estimatedStageMs * 100L) / sessionSpanMs).toInt().coerceIn(0, 100)
        } else {
            val legacyEstimatedStages = estimateLocalStageIntervalsFromHeartRate(session, samples)
            val legacyEstimatedStageMs = legacyEstimatedStages.sumOf { (it.endTime - it.startTime).coerceAtLeast(0L) }
            ((legacyEstimatedStageMs * 100L) / sessionSpanMs).toInt().coerceIn(0, 100)
        }
    } else {
        0
    }

    val minHr = hrValues.minOrNull()
    val maxHr = hrValues.maxOrNull()
    val avgHr = if (hrValues.isNotEmpty()) hrValues.average().roundToInt() else null
    val hrDipPct = if (minHr != null && session.restingHeartRate > 0) {
        (((session.restingHeartRate - minHr).toDouble() / session.restingHeartRate.toDouble()) * 100.0).roundToInt()
    } else {
        null
    }

    return SleepDataCoverage(
        summarySource = session.summarySource,
        hasNativeEfficiency = session.nativeEfficiency in 0..100,
        liveHrSampleCount = liveHrCount,
        archivedHrSampleCount = archiveHrCount,
        totalHrSampleCount = deduplicatedHr.size,
        hrTimelineCoveragePercent = hrCoveragePct,
        minHeartRateBpm = minHr,
        maxHeartRateBpm = maxHr,
        avgHeartRateBpm = avgHr,
        nocturnalHrDipPercent = hrDipPct,
        recordedStageCoveragePercent = recordedStagePct,
        estimatedStageCoveragePercent = estimatedStagePct,
        candidateArchiveHrSampleCount = candidateHrCount
    )
}

/** Multi-night rolling baseline comparison for Enhanced mode. */
data class SleepPersonalBaseline(
    val sessionCount: Int,
    val avgAsleepSeconds: Long,
    val asleepDeltaSeconds: Long,
    val avgEfficiencyPercent: Int,
    val efficiencyDeltaPercent: Int,
    val avgRestingHrBpm: Int?,
    val restingHrDeltaBpm: Int?,
    val avgScore: Int?,
    val scoreDelta: Int?,
    val wakeTimeConsistencyMinutes: Int?
)

fun computeSleepPersonalBaseline(
    selected: BandSleepSessionEntity,
    recentVerifiedSessions: List<BandSleepSessionEntity>,
    zone: ZoneId = ZoneId.systemDefault()
): SleepPersonalBaseline? {
    val pool = recentVerifiedSessions.filter {
        isVerifiedSleepSession(it) && it.deviceKey == selected.deviceKey &&
            it.startTime < selected.startTime && it.endTime <= selected.startTime
    }
    if (pool.isEmpty()) return null

    val avgAsleep = pool.map { it.timeAsleepSeconds }.average().toLong()
    val avgEff = pool.map { it.sleepEfficiency }.average().roundToInt()

    val validHrSessions = pool.filter { it.restingHeartRate > 0 }
    val avgRhr = if (validHrSessions.isNotEmpty()) {
        validHrSessions.map { it.restingHeartRate }.average().roundToInt()
    } else null
    val rhrDelta = if (avgRhr != null && selected.restingHeartRate > 0) {
        selected.restingHeartRate.toInt() - avgRhr
    } else null

    val scores = pool.mapNotNull {
        estimatedSleepScore(it.timeAsleepSeconds, it.durationSeconds, it.sleepEfficiency, it.timesWokeUp)
    }
    val avgScore = if (scores.isNotEmpty()) scores.average().roundToInt() else null
    val selectedScore = estimatedSleepScore(
        selected.timeAsleepSeconds,
        selected.durationSeconds,
        selected.sleepEfficiency,
        selected.timesWokeUp
    )
    val scoreDelta = if (avgScore != null && selectedScore != null) selectedScore - avgScore else null

    val wakeConsistencyMin = if (pool.size >= 2) {
        val wakeMinutesOfDay = pool.map { session ->
            val zdt = Instant.ofEpochMilli(session.endTime).atZone(zone)
            zdt.hour * 60 + zdt.minute
        }
        // Circular clock arithmetic: 23:55 and 00:05 are ten minutes apart.
        val angleScale = 2.0 * kotlin.math.PI / 1440.0
        val meanSin = wakeMinutesOfDay.map { kotlin.math.sin(it * angleScale) }.average()
        val meanCos = wakeMinutesOfDay.map { kotlin.math.cos(it * angleScale) }.average()
        if (kotlin.math.hypot(meanSin, meanCos) < 1e-9) null else {
            val mean = kotlin.math.atan2(meanSin, meanCos) / angleScale
            val variance = wakeMinutesOfDay.map {
                val difference = (it - mean + 2160.0) % 1440.0 - 720.0
                difference * difference
            }.average()
            sqrt(variance).roundToInt()
        }
    } else null

    return SleepPersonalBaseline(
        sessionCount = pool.size,
        avgAsleepSeconds = avgAsleep,
        asleepDeltaSeconds = selected.timeAsleepSeconds - avgAsleep,
        avgEfficiencyPercent = avgEff,
        efficiencyDeltaPercent = selected.sleepEfficiency - avgEff,
        avgRestingHrBpm = avgRhr,
        restingHrDeltaBpm = rhrDelta,
        avgScore = avgScore,
        scoreDelta = scoreDelta,
        wakeTimeConsistencyMinutes = wakeConsistencyMin
    )
}

/**
 * Nocturnal peripheral skin temperature metrics derived from Band raw sensor tag 0x42.
 * Raw values from firmware represent hundredths of a degree Celsius (0.01 °C).
 */
data class NocturnalSkinTemperature(
    val avgTempCelsius: Double,
    val minTempCelsius: Double,
    val maxTempCelsius: Double,
    val deltaFromOnset: Double?,
    val sampleCount: Int
) {
    val avgTempFahrenheit: Double get() = avgTempCelsius * 9.0 / 5.0 + 32.0
    val minTempFahrenheit: Double get() = minTempCelsius * 9.0 / 5.0 + 32.0
    val maxTempFahrenheit: Double get() = maxTempCelsius * 9.0 / 5.0 + 32.0
}

/**
 * Extracts and aggregates nocturnal skin temperature (tag 0x42) within the session window.
 * Filters out readings outside physiological bounds (15.0°C - 45.0°C).
 */
fun computeNocturnalSkinTemperature(
    session: BandSleepSessionEntity,
    rawObservations: List<BandRawObservationEntity>
): NocturnalSkinTemperature? {
    val temps = rawObservations
        .filter {
            it.deviceKey == session.deviceKey &&
                it.streamTag == 0x42 &&
                it.timestamp in session.startTime until session.endTime &&
                it.skinTempCelsius != null &&
                it.skinTempCelsius in 15.0..45.0
        }
        .sortedBy { it.timestamp }

    if (temps.isEmpty()) return null

    val values = temps.mapNotNull { it.skinTempCelsius }
    val avgTemp = values.average()
    val minTemp = values.minOrNull() ?: avgTemp
    val maxTemp = values.maxOrNull() ?: avgTemp

    // Distal vasodilation delta: compare first 30m around sleep onset with the remainder of the session
    val onsetWindowEnd = (session.startTime + 1800_000L).coerceAtMost(session.endTime)
    val onsetSamples = temps.filter { it.timestamp <= onsetWindowEnd }.mapNotNull { it.skinTempCelsius }
    val laterSamples = temps.filter { it.timestamp > onsetWindowEnd }.mapNotNull { it.skinTempCelsius }

    val delta = if (onsetSamples.isNotEmpty() && laterSamples.isNotEmpty()) {
        laterSamples.average() - onsetSamples.average()
    } else null

    return NocturnalSkinTemperature(
        avgTempCelsius = avgTemp,
        minTempCelsius = minTemp,
        maxTempCelsius = maxTemp,
        deltaFromOnset = delta,
        sampleCount = temps.size
    )
}

/**
 * Stage totals describe the plotted intervals only. Missing observations are not allocated
 * across the firmware's entire asleep duration. The local restoration heuristic is available
 * only when Enhanced estimates are requested; it is not the original cloud result.
 */
data class ReconciledSleepStageSummary(
    val intervals: List<RecordedSleepStageInterval>,
    val restfulSleepSeconds: Long?,
    val lightSleepSeconds: Long?,
    val awakeSeconds: Long,
    val isEstimated: Boolean,
    val restorationLabel: String
)

/** Same product heuristic as the score; partial stage previews cannot change this rating. */
fun computeLocalRestorationMessage(session: BandSleepSessionEntity): String {
    if (!isVerifiedSleepSession(session)) return "Not Available"
    return estimatedSleepScoreBreakdown(
        session.timeAsleepSeconds, session.durationSeconds, session.sleepEfficiency, session.timesWokeUp
    )?.ratingLabel ?: "Not Available"
}

fun reconcileSleepStagesWithSummary(
    session: BandSleepSessionEntity,
    samples: List<BandSleepSampleEntity>,
    allowLocalEstimation: Boolean
): ReconciledSleepStageSummary {
    val recorded = recordedStageIntervals(session, samples)
    if (recorded.isNotEmpty()) {
        val deepSec = recorded.filter { it.stage == "DEEP" }.sumOf { (it.endTime - it.startTime) / 1000L }
        val lightSec = recorded.filter { it.stage == "LIGHT" }.sumOf { (it.endTime - it.startTime) / 1000L }
        return ReconciledSleepStageSummary(
            intervals = recorded,
            restfulSleepSeconds = deepSec.takeIf { deepSec + lightSec > 0 },
            lightSleepSeconds = lightSec.takeIf { deepSec + lightSec > 0 },
            awakeSeconds = session.timeAwakeSeconds,
            isEstimated = false,
            restorationLabel = if (allowLocalEstimation) computeLocalRestorationMessage(session) else "Not Available"
        )
    }

    if (!allowLocalEstimation) {
        return ReconciledSleepStageSummary(
            intervals = emptyList(),
            restfulSleepSeconds = null,
            lightSleepSeconds = null,
            awakeSeconds = session.timeAwakeSeconds,
            isEstimated = false,
            restorationLabel = "Not Available"
        )
    }

    val estimated = estimateLocalStageIntervalsFromHeartRate(session, samples)
        .map { RecordedSleepStageInterval(it.stage, it.startTime, it.endTime) }

    if (estimated.isEmpty()) {
        return ReconciledSleepStageSummary(
            intervals = emptyList(),
            restfulSleepSeconds = null,
            lightSleepSeconds = null,
            awakeSeconds = session.timeAwakeSeconds,
            isEstimated = false,
            restorationLabel = computeLocalRestorationMessage(session)
        )
    }

    val rawDeepSec = estimated.filter { it.stage == "DEEP" }.sumOf { (it.endTime - it.startTime) / 1000L }
    val rawLightSec = estimated.filter { it.stage == "LIGHT" }.sumOf { (it.endTime - it.startTime) / 1000L }

    return ReconciledSleepStageSummary(
        intervals = estimated,
        restfulSleepSeconds = rawDeepSec.takeIf { rawDeepSec + rawLightSec > 0 },
        lightSleepSeconds = rawLightSec.takeIf { rawDeepSec + rawLightSec > 0 },
        awakeSeconds = session.timeAwakeSeconds,
        isEstimated = true,
        restorationLabel = computeLocalRestorationMessage(session)
    )
}

/** Separate opt-in experiment; never part of recorded coverage or summary reconciliation. */
data class ExperimentalArchiveSleepPreview(
    val intervals: List<EstimatedSleepStageInterval>,
    val sampleCount: Int,
    val coveredDurationMillis: Long,
    val coveragePercent: Int
)

/**
 * Re-times raw HR observations by spreading each source-sequence's samples
 * evenly across that sequence's observed temporal span. The current parser
 * assigns one timestamp per counter tick, collapsing many observations onto
 * one millisecond; this distributes them within the span they were already
 * observed to occupy.
 *
 * NOT a fix for counter semantics. The 0xA4-tag cadence remains unresolved
 * and is future work pending a controlled .bin capture analysis. Samples
 * remain tagged LOG_ARCHIVE_CANDIDATE so this path can never be promoted to
 * verified assessment inputs.
 */
internal fun retimeRawHrObservations(
    session: BandSleepSessionEntity,
    rawObservations: List<BandRawObservationEntity>
): List<BandSleepSampleEntity> {
    val inSession = rawObservations
        .filter {
            it.deviceKey == session.deviceKey &&
            it.streamTag == 0x80 &&
            it.timestamp in session.startTime until session.endTime &&
            (it.hrAccuracy ?: 0) >= SensorLogParser.LOCKED_HR_RAW_QUALITY_THRESHOLD &&
            (it.heartRateBpm ?: 0) in 1..255
        }
        .sortedWith(compareBy({ it.sequenceId }, { it.sampleIndexInSequence }))

    if (inSession.isEmpty()) return emptyList()

    val bySequence = inSession.groupBy { it.sequenceId }
    val out = mutableListOf<BandSleepSampleEntity>()
    var lastTime = Long.MIN_VALUE

    for ((_, seqObs) in bySequence) {
        if (seqObs.size == 1) {
            val t = seqObs[0].timestamp.coerceAtLeast(lastTime + 1L)
                .coerceIn(session.startTime, session.endTime - 1L)
            out += BandSleepSampleEntity(
                deviceKey = session.deviceKey,
                timestamp = t,
                heartRateBpm = seqObs[0].heartRateBpm,
                source = "LOG_ARCHIVE_CANDIDATE"
            )
            lastTime = t
            continue
        }
        val seqStart = seqObs.first().timestamp
        val seqEnd = seqObs.last().timestamp
        val span = (seqEnd - seqStart).coerceAtLeast(seqObs.size.toLong())
        seqObs.forEachIndexed { idx, obs ->
            val fraction = idx.toDouble() / (seqObs.size - 1).toDouble()
            val raw = seqStart + (span * fraction).toLong()
            val t = raw.coerceAtLeast(lastTime + 1L)
                .coerceIn(session.startTime, session.endTime - 1L)
            out += BandSleepSampleEntity(
                deviceKey = session.deviceKey,
                timestamp = t,
                heartRateBpm = obs.heartRateBpm,
                source = "LOG_ARCHIVE_CANDIDATE"
            )
            lastTime = t
        }
    }
    return out.sortedBy { it.timestamp }
}

fun experimentalArchiveHeartRateSamples(
    session: BandSleepSessionEntity,
    samples: List<BandSleepSampleEntity>,
    rawObservations: List<BandRawObservationEntity> = emptyList()
): List<BandSleepSampleEntity> {
    val retimed = retimeRawHrObservations(session, rawObservations)
    return retimed.ifEmpty {
        sessionSamples(session, samples)
            .filter { it.source == "LOG_ARCHIVE_CANDIDATE" && it.heartRateBpm in 1..255 }
            .distinctBy { it.timestamp }
    }
}

fun estimateExperimentalArchiveStagePreview(
    session: BandSleepSessionEntity,
    samples: List<BandSleepSampleEntity>,
    rawObservations: List<BandRawObservationEntity> = emptyList()
): ExperimentalArchiveSleepPreview {
    val candidates = experimentalArchiveHeartRateSamples(session, samples, rawObservations)

    val intervals = if (isVerifiedSleepSession(session)) {
        estimateStageIntervals(session, candidates, "ESTIMATED_UNVERIFIED_ARCHIVE_HR_V1")
    } else emptyList()
    val coveredMs = intervals.sumOf { it.endTime - it.startTime }
    val spanMs = (session.endTime - session.startTime).coerceAtLeast(1L)
    return ExperimentalArchiveSleepPreview(
        intervals, candidates.size, coveredMs,
        (coveredMs * 100L / spanMs).toInt().coerceIn(0, 100)
    )
}

/**
 * Represents a single day in the 7-day rolling calendar bar.
 */
data class SleepCalendarDay(
    val date: LocalDate,
    val dayOfWeekShort: String,
    val dayOfMonth: Int,
    val session: BandSleepSessionEntity?,
    val isSelected: Boolean,
    val score: Int?
)

/**
 * Computes a 7-day calendar window (Sunday through Saturday) containing [selectedDate],
 * associating each day with any verified sleep session ending on that day.
 */
fun computeSleepCalendarWeek(
    selectedDate: LocalDate,
    sessions: List<BandSleepSessionEntity>,
    zone: ZoneId = ZoneId.systemDefault()
): List<SleepCalendarDay> {
    val sunday = selectedDate.with(TemporalAdjusters.previousOrSame(DayOfWeek.SUNDAY))
    val sessionsByDate = sessions
        .filter { isVerifiedSleepSession(it) }
        .groupBy { Instant.ofEpochMilli(it.endTime).atZone(zone).toLocalDate() }

    return (0..6).map { dayOffset ->
        val date = sunday.plusDays(dayOffset.toLong())
        val daySessions = sessionsByDate[date] ?: emptyList()
        val session = daySessions.maxByOrNull { it.timeAsleepSeconds }
        val score = session?.let {
            estimatedSleepScore(it.timeAsleepSeconds, it.durationSeconds, it.sleepEfficiency, it.timesWokeUp)
        }
        val dayOfWeekShort = date.dayOfWeek.getDisplayName(TextStyle.SHORT, Locale.getDefault())
        SleepCalendarDay(
            date = date,
            dayOfWeekShort = dayOfWeekShort,
            dayOfMonth = date.dayOfMonth,
            session = session,
            isSelected = date == selectedDate,
            score = score
        )
    }
}

data class SleepConsistencySummary(
    val sessionCount: Int,
    val avgBedtimeMinuteOfDay: Int,
    val avgWakeMinuteOfDay: Int,
    val bedtimeStdMinutes: Int,
    val consistencyScore: Int,
    val sleepDebtMinutes: Int
)

/**
 * Computes bedtime/wake schedule consistency and cumulative sleep debt across recent nights.
 */
fun computeSleepConsistency(
    sessions: List<BandSleepSessionEntity>,
    sleepGoalMinutes: Int = BandUserSettings.DEFAULT_SLEEP_GOAL_MINUTES,
    zone: ZoneId = ZoneId.systemDefault()
): SleepConsistencySummary? {
    val valid = sessions.filter(::isVerifiedSleepSession).sortedByDescending { it.startTime }.take(7)
    if (valid.isEmpty()) return null

    // Shift bedtime around midnight so 23:30 = -30 and 00:30 = +30
    val bedtimeOffsets = valid.map { s ->
        val z = Instant.ofEpochMilli(s.startTime).atZone(zone)
        val min = z.hour * 60 + z.minute
        if (min >= 12 * 60) min - 24 * 60 else min
    }
    val wakeMins = valid.map { s ->
        val z = Instant.ofEpochMilli(s.endTime).atZone(zone)
        z.hour * 60 + z.minute
    }
    val avgBed = bedtimeOffsets.average()
    val avgWake = wakeMins.average()
    val stdBed = if (bedtimeOffsets.size >= 2) {
        sqrt(bedtimeOffsets.map { (it - avgBed) * (it - avgBed) }.average()).roundToInt()
    } else 0
    val consistencyScore = (100 - stdBed).coerceIn(20, 100)
    val debtMinutes = valid.sumOf { (sleepGoalMinutes - (it.timeAsleepSeconds / 60L)).toInt() }.coerceAtLeast(0)
    val normalizedAvgBed = ((avgBed.roundToInt() % (24 * 60)) + (24 * 60)) % (24 * 60)

    return SleepConsistencySummary(
        sessionCount = valid.size,
        avgBedtimeMinuteOfDay = normalizedAvgBed,
        avgWakeMinuteOfDay = avgWake.roundToInt(),
        bedtimeStdMinutes = stdBed,
        consistencyScore = consistencyScore,
        sleepDebtMinutes = debtMinutes
    )
}

