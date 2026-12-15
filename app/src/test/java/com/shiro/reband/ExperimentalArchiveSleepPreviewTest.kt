package com.shiro.reband

import org.junit.Assert.*
import org.junit.Test

class ExperimentalArchiveSleepPreviewTest {
    @Test fun denseArchiveSamplesProduceOnlyTheSupportedPartialPreview() {
        val samples = (0..47).map { index ->
            BandSleepSampleEntity("band", session.startTime + index * 15_000L, 57 + index % 5, source = "LOG_ARCHIVE_CANDIDATE")
        }
        val preview = estimateExperimentalArchiveStagePreview(session, samples)
        assertEquals(48, preview.sampleCount)
        assertEquals(705_000L, preview.coveredDurationMillis)
        assertEquals(2, preview.coveragePercent)
        assertTrue(preview.intervals.isNotEmpty())
        assertTrue(preview.intervals.all { it.startTime >= session.startTime && it.endTime < session.endTime })
        assertTrue(recordedHeartRateSamples(session, samples).isEmpty())
        assertEquals(0, computeSleepDataCoverage(session, samples).recordedStageCoveragePercent)
    }

    private val session = BandSleepSessionEntity(
        deviceKey = "band", startTime = 10_000, endTime = 28_810_000,
        durationSeconds = 28_800, timesWokeUp = 1, timeAwakeSeconds = 1_800,
        timeAsleepSeconds = 27_000, caloriesBurned = 0, restingHeartRate = 58,
        timeToFallAsleepSeconds = 0, feeling = "UNKNOWN", summarySource = "FIRMWARE_SUMMARY"
    )
    private fun candidates() = (0..12).map { index ->
        BandSleepSampleEntity(deviceKey = "band", timestamp = session.startTime + index * 60_000L,
            heartRateBpm = 58, source = "LOG_ARCHIVE_CANDIDATE")
    }

    @Test fun previewUsesCandidatesWithoutChangingVerifiedAssessment() {
        val samples = candidates()
        val before = computeSleepDataCoverage(session, samples)
        val preview = estimateExperimentalArchiveStagePreview(session, samples)
        assertEquals(13, preview.sampleCount)
        assertTrue(preview.intervals.isNotEmpty())
        assertTrue(preview.intervals.all { it.modelVersion == "ESTIMATED_UNVERIFIED_ARCHIVE_HR_V1" })
        assertEquals(720_000L, preview.coveredDurationMillis)
        assertEquals(2, preview.coveragePercent)
        assertTrue(recordedHeartRateSamples(session, samples).isEmpty())
        assertTrue(recordedStageIntervals(session, samples).isEmpty())
        assertTrue(estimateLocalStageIntervalsFromHeartRate(session, samples).isEmpty())
        assertEquals(before, computeSleepDataCoverage(session, samples))
        assertNull(reconcileSleepStagesWithSummary(session, samples, true).restfulSleepSeconds)
    }

    @Test fun previewRequiresTwelveDistinctEligibleObservations() {
        val invalid = candidates().map { it.copy(deviceKey = "other") } +
            candidates().map { it.copy(timestamp = session.endTime) } +
            candidates().map { it.copy(heartRateBpm = 0) } +
            candidates().map { it.copy(heartRateBpm = 256) } +
            candidates().map { it.copy(source = "LIVE_BAND") }
        val eleven = candidates().take(11)
        val preview = estimateExperimentalArchiveStagePreview(session, eleven + eleven + invalid)
        assertEquals(11, preview.sampleCount)
        assertTrue(preview.intervals.isEmpty())
        assertTrue(estimateExperimentalArchiveStagePreview(session, emptyList()).intervals.isEmpty())
        assertTrue(estimateExperimentalArchiveStagePreview(session.copy(summarySource = "LEGACY_UNVERIFIED"), candidates()).intervals.isEmpty())
    }

    @Test fun previewSortsDeduplicatesAndLeavesGapsAndBoundariesEmpty() {
        val samples = candidates().mapIndexed { index, sample ->
            if (index >= 6) sample.copy(timestamp = sample.timestamp + 600_000L) else sample
        }
        val preview = estimateExperimentalArchiveStagePreview(session, samples.reversed() + samples)
        assertEquals(13, preview.sampleCount)
        assertEquals(660_000L, preview.coveredDurationMillis)
        assertEquals(samples.first().timestamp, preview.intervals.first().startTime)
        assertEquals(samples.last().timestamp, preview.intervals.last().endTime)
        assertFalse(preview.intervals.any { it.startTime < samples[6].timestamp && it.endTime > samples[5].timestamp })
        assertTrue(preview.coveredDurationMillis < session.timeAsleepSeconds * 1000)
    }
}
