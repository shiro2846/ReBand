package com.shiro.reband

import org.junit.Assert.*
import org.junit.Test

class ClassicSleepHypnogramTest {
    private val session = BandSleepSessionEntity(
        deviceKey = "band", startTime = 1_700_000_000_000L,
        endTime = 1_700_000_300_000L, durationSeconds = 300,
        timesWokeUp = 1, timeAwakeSeconds = 30, timeAsleepSeconds = 270,
        caloriesBurned = 25, restingHeartRate = 55,
        timeToFallAsleepSeconds = 0, feeling = "Content",
        summarySource = "FIRMWARE_SUMMARY"
    )

    private fun observations() = (0..9).map { index ->
        BandRawObservationEntity(
            "band", 1, 0x80, index, session.startTime + index * 30_000 + 5_000,
            heartRateBpm = 55, hrAccuracy = 9
        )
    }

    @Test fun classicChartRestoresLabelledEstimatesWithoutPromotingArchiveCandidates() {
        val result = classicSleepHypnogram(session, observations(), emptyList())
        assertTrue(result.isEstimated)
        assertFalse(result.intervals.isEmpty())
        assertEquals(0, computeSleepDataCoverage(session, emptyList(), observations()).totalHrSampleCount)
        assertEquals(0, computeSleepDataCoverage(session, emptyList(), observations()).estimatedStageCoveragePercent)
        assertTrue(SleepAnalysisEngine.buildTimeline(session, observations(), emptyList()).all { !it.isCoverageSufficient })
    }

    @Test fun classicCandidateChartLeavesPoorQualityPeriodsBlank() {
        val raw = observations().mapIndexed { index, observation ->
            observation.copy(hrAccuracy = if (index < 4) 9 else 0)
        }
        val result = classicSleepHypnogram(session, raw, emptyList())
        assertTrue(result.isEstimated)
        assertFalse(result.intervals.isEmpty())
        assertTrue(result.intervals.all { it.endTime <= session.startTime + 120_000 })
    }

    @Test fun classicCanPreviewCandidateSamplesWhenRawInputIsUnavailable() {
        val candidates = observations().map {
            BandSleepSampleEntity(it.deviceKey, it.timestamp, heartRateBpm = it.heartRateBpm, source = "LOG_ARCHIVE_CANDIDATE")
        }
        val result = classicSleepHypnogram(session, emptyList(), candidates)
        assertTrue(result.isEstimated)
        assertFalse(result.intervals.isEmpty())
        assertTrue(recordedHeartRateSamples(session, candidates).isEmpty())
    }

    @Test fun classicCanDisplayLocallyEstimatedStagesFromRecordedHeartRate() {
        val recordedHr = observations().map {
            BandSleepSampleEntity(it.deviceKey, it.timestamp, heartRateBpm = it.heartRateBpm, source = "LIVE_BAND")
        }
        val result = classicSleepHypnogram(session, observations(), recordedHr)
        assertTrue(result.isEstimated)
        assertFalse(result.intervals.isEmpty())
        assertTrue(result.intervals.all {
            it.stage in setOf("AWAKE", "LIGHT", "DEEP") &&
                it.startTime >= session.startTime && it.endTime <= session.endTime
        })
    }

    @Test fun candidateNoiseCannotSuppressAChartSupportedByRecordedHeartRate() {
        val recordedHr = observations().map {
            BandSleepSampleEntity(it.deviceKey, it.timestamp, heartRateBpm = 55, source = "LIVE_BAND")
        }
        val noise = observations().map { it.copy(heartRateBpm = 180, hrAccuracy = 0) }
        val result = classicSleepHypnogram(session, noise, recordedHr)
        assertTrue(result.isEstimated)
        assertFalse(result.intervals.isEmpty())
        assertTrue(result.intervals.all { it.stage == "DEEP" })
    }

    @Test fun recordedStagesTakePrecedenceOverLocalEstimates() {
        val recorded = listOf(
            BandSleepSampleEntity("band", session.startTime, stage = "LIGHT"),
            BandSleepSampleEntity("band", session.startTime + 60_000, stage = "DEEP")
        )
        val result = classicSleepHypnogram(session, observations(), recorded)
        assertFalse(result.isEstimated)
        assertEquals(recordedStageIntervals(session, recorded), result.intervals)
    }

    @Test fun summaryAloneDoesNotProduceStages() {
        assertTrue(classicSleepHypnogram(session, emptyList(), emptyList()).intervals.isEmpty())
    }

    @Test fun anotherBandOrNightCannotSupplyTheClassicChart() {
        val unrelated = observations().map { it.copy(deviceKey = "other") } +
            observations().map { it.copy(timestamp = it.timestamp - 86_400_000) }
        assertTrue(classicSleepHypnogram(session, unrelated, emptyList()).intervals.isEmpty())
    }

    @Test fun explicitArchiveExperimentLeavesPoorQualityWindowsUnknown() {
        val raw = observations().mapIndexed { index, observation ->
            observation.copy(hrAccuracy = if (index < 4) 9 else 0)
        }
        val timeline = SleepAnalysisEngine.buildTimeline(session, raw, emptyList(), allowArchiveCandidates = true)
        val supported = SleepAnalysisEngine.classifyStages(timeline, session).filter { it.stage != "UNKNOWN" }
        assertFalse(supported.isEmpty())
        assertTrue(supported.sumOf { it.endTime - it.startTime } < session.endTime - session.startTime)
        assertTrue(supported.all { it.endTime <= session.startTime + 120_000 })
        assertTrue(supported.all { it.modelVersion.contains("UNVERIFIED_ARCHIVE") })
    }
}
