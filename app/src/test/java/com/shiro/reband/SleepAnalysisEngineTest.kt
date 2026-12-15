package com.shiro.reband

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SleepAnalysisEngineTest {

    private val testSession = BandSleepSessionEntity(
        deviceKey = "test_band",
        startTime = 1_700_000_000_000L,
        endTime = 1_700_000_300_000L, // 300 seconds = 10 epochs of 30s
        durationSeconds = 300,
        timesWokeUp = 0,
        timeAwakeSeconds = 30,
        timeAsleepSeconds = 270,
        caloriesBurned = 25,
        restingHeartRate = 56,
        timeToFallAsleepSeconds = 30, // First 30s epoch is sleep latency (awake)
        feeling = "Normal",
        summarySource = "FIRMWARE_SUMMARY"
    )

    @Test
    fun buildTimelineDividesSessionIntoAccurateThirtySecondEpochs() {
        // Construct raw observations spanning multiple 30s windows
        val observations = listOf(
            // Epoch 0 (0..30s): 2 HR samples (58, 62 bpm, accuracy 9), 10 steps (awake latency)
            BandRawObservationEntity("test_band", 1, 0x80, 0, testSession.startTime + 5_000L, heartRateBpm = 58, hrAccuracy = 9),
            BandRawObservationEntity("test_band", 1, 0x80, 1, testSession.startTime + 20_000L, heartRateBpm = 62, hrAccuracy = 9),
            BandRawObservationEntity("test_band", 1, 0x82, 0, testSession.startTime + 15_000L, stepCount = 100, stepDelta = 10),

            // Epoch 1 (30..60s): Deep sleep criteria (55 bpm, low variance, 0 steps)
            BandRawObservationEntity("test_band", 1, 0x80, 2, testSession.startTime + 35_000L, heartRateBpm = 55, hrAccuracy = 9),
            BandRawObservationEntity("test_band", 1, 0x80, 3, testSession.startTime + 50_000L, heartRateBpm = 55, hrAccuracy = 9),

            // Epoch 2 (60..90s): Optical noise / low quality (accuracy 3 < 6)
            BandRawObservationEntity("test_band", 1, 0x80, 4, testSession.startTime + 75_000L, heartRateBpm = 80, hrAccuracy = 3)
            // Epochs 3..9 have no observations (sensor gap)
        )

        val timeline = SleepAnalysisEngine.buildTimeline(testSession, observations, emptyList(), allowArchiveCandidates = true)

        assertEquals(10, timeline.size)

        // Verify Epoch 0
        val epoch0 = timeline[0]
        assertEquals(0, epoch0.epochIndex)
        assertEquals(testSession.startTime, epoch0.startTime)
        assertEquals(testSession.startTime + 30_000L, epoch0.endTime)
        assertEquals(2, epoch0.hrCount)
        assertEquals(60.0, epoch0.hrMean ?: 0.0, 0.01)
        assertEquals(58, epoch0.hrMin)
        assertEquals(62, epoch0.hrMax)
        assertEquals(1.0, epoch0.hrQualityRatio ?: 0.0, 0.01)
        assertNull(epoch0.hrvRmssd) // True beat-to-beat RMSSD is unavailable without raw beat intervals
        assertNotNull(epoch0.hrSampleVariabilityBpm) // Sample HR variation proxy is computed
        assertEquals(2.0, epoch0.hrSampleVariabilityBpm ?: 0.0, 0.01)
        assertEquals(10, epoch0.motionDeltaSteps)
        assertTrue(epoch0.hasHr)
        assertTrue(epoch0.hasMotion)
        assertTrue(epoch0.isCoverageSufficient)
        assertNull(epoch0.missingReason)

        // Verify Epoch 1
        val epoch1 = timeline[1]
        assertEquals(1, epoch1.epochIndex)
        assertEquals(2, epoch1.hrCount)
        assertEquals(55.0, epoch1.hrMean ?: 0.0, 0.01)
        assertEquals(0, epoch1.motionDeltaSteps)
        assertTrue(epoch1.hasHr)
        assertTrue(epoch1.isCoverageSufficient)

        // Verify Epoch 2: Low quality marks coverage insufficient and rejects noise BPM from valid averages
        val epoch2 = timeline[2]
        assertEquals(0, epoch2.hrCount)
        assertEquals(0.0, epoch2.hrQualityRatio ?: 1.0, 0.01) // accuracy was 3 < 6
        assertFalse(epoch2.hasHr)
        assertFalse(epoch2.isCoverageSufficient)
        assertEquals("Optical noise · Insufficient signal quality", epoch2.missingReason)

        // Verify Epoch 3: No signal
        val epoch3 = timeline[3]
        assertEquals(0, epoch3.hrCount)
        assertFalse(epoch3.hasHr)
        assertFalse(epoch3.isCoverageSufficient)
        assertEquals("Sensor gap · No cardiac observation in 30s window", epoch3.missingReason)
    }

    @Test
    fun classifyStagesAppliesContextAwareCardiacAndActigraphyModel() {
        val sessionStart = 1_700_000_000_000L
        val sessionEnd = sessionStart + (10 * 30_000L) // 10 epochs
        val session = testSession.copy(startTime = sessionStart, endTime = sessionEnd, timeToFallAsleepSeconds = 30)

        val observations = mutableListOf<BandRawObservationEntity>()

        // Epoch 0: Fall asleep latency -> AWAKE
        observations += BandRawObservationEntity("test_band", 1, 0x80, 0, sessionStart + 10_000L, heartRateBpm = 60, hrAccuracy = 9)

        // Epochs 1..3: Deep sleep (resting HR is 56, observed 55 bpm, 0 steps, stillness)
        for (i in 1..3) {
            observations += BandRawObservationEntity("test_band", 1, 0x80, i, sessionStart + (i * 30_000L) + 15_000L, heartRateBpm = 55, hrAccuracy = 9)
        }

        // Epoch 4: Actigraphy motion -> AWAKE
        observations += BandRawObservationEntity("test_band", 1, 0x80, 4, sessionStart + (4 * 30_000L) + 10_000L, heartRateBpm = 68, hrAccuracy = 9)
        observations += BandRawObservationEntity("test_band", 1, 0x82, 0, sessionStart + (4 * 30_000L) + 12_000L, stepCount = 50, stepDelta = 15)

        // Epochs 5..6: Light sleep (intermediate HR ~ 60 bpm, stillness)
        for (i in 5..6) {
            observations += BandRawObservationEntity("test_band", 1, 0x80, i, sessionStart + (i * 30_000L) + 15_000L, heartRateBpm = 60, hrAccuracy = 9)
        }

        // Epochs 7..9: Missing sensor signal -> UNKNOWN
        // (no observations added)

        val timeline = SleepAnalysisEngine.buildTimeline(session, observations, emptyList(), allowArchiveCandidates = true)
        val blocks = SleepAnalysisEngine.classifyStages(timeline, session)

        // Block 0 should be AWAKE (fall asleep latency)
        assertEquals("AWAKE", blocks[0].stage)
        assertEquals(sessionStart, blocks[0].startTime)

        // Block 1 should be DEEP
        val deepBlock = blocks.find { it.stage == "DEEP" }
        assertNotNull("Deep sleep block must be classified", deepBlock)
        assertEquals(55, deepBlock!!.avgHeartRate)
        assertEquals(0, deepBlock.totalMotionSteps)

        // Awakening block on motion
        val wakeBlock = blocks.find { it.totalMotionSteps > 0 }
        assertNotNull("Motion awakening block must be identified", wakeBlock)
        assertEquals("AWAKE", wakeBlock!!.stage)

        // Unknown block for unsupported trailing interval
        val unknownBlock = blocks.last()
        assertEquals("UNKNOWN", unknownBlock.stage)
        assertNotNull(unknownBlock.unknownReason)
    }

    @Test
    fun distinctRawObservationsDoNotOverwriteEachOtherOnIntraSequenceTimestamps() {
        val stream = java.io.ByteArrayOutputStream()
        val t0 = 1_700_000_000_000L
        val tIntra = 1_700_000_030_000L

        // Sequence start
        stream.write(0x00); stream.write(8)
        stream.write(java.nio.ByteBuffer.allocate(8).order(java.nio.ByteOrder.LITTLE_ENDIAN).putLong(BandTimeUtil.toFileTimeTicks(t0)).array())

        // 3 HR samples before intra-sequence timestamp
        stream.write(0x80); stream.write(2); stream.write(byteArrayOf(60, 9))
        stream.write(0x80); stream.write(2); stream.write(byteArrayOf(62, 9))
        stream.write(0x80); stream.write(2); stream.write(byteArrayOf(64, 9))

        // Intra-sequence Timestamp (must NOT split sequence or reset sampleIndex)
        stream.write(0x00); stream.write(8)
        stream.write(java.nio.ByteBuffer.allocate(8).order(java.nio.ByteOrder.LITTLE_ENDIAN).putLong(BandTimeUtil.toFileTimeTicks(tIntra)).array())

        // 3 HR samples after intra-sequence timestamp
        stream.write(0x80); stream.write(2); stream.write(byteArrayOf(66, 9))
        stream.write(0x80); stream.write(2); stream.write(byteArrayOf(68, 9))
        stream.write(0x80); stream.write(2); stream.write(byteArrayOf(70, 9))

        // End sequence with ID 77
        stream.write(0x0F); stream.write(4)
        stream.write(java.nio.ByteBuffer.allocate(4).order(java.nio.ByteOrder.LITTLE_ENDIAN).putInt(77).array())

        val result = SensorLogParser.parse(stream.toByteArray(), "band")
        val rawObs = result.rawObservations.filter { it.streamTag == 0x80 }

        // Must preserve all 6 samples
        assertEquals(6, rawObs.size)
        // All share the sequence ID
        assertTrue(rawObs.all { it.sequenceId == 77L })
        // Strictly monotonic sample indices: 0..5 (no duplicate primary keys!)
        val indices = rawObs.map { it.sampleIndexInSequence }
        assertEquals(listOf(0, 1, 2, 3, 4, 5), indices)
    }

    @Test
    fun rejectedHrReadingsDoNotAffectValidNeighboringWindowsInRollingAverages() {
        val sessionStart = 1_700_000_000_000L
        val sessionEnd = sessionStart + (5 * 30_000L)
        val session = testSession.copy(startTime = sessionStart, endTime = sessionEnd, restingHeartRate = 56, timeToFallAsleepSeconds = 0)

        val observations = listOf(
            // Epoch 0: Deep sleep (55 bpm, locked accuracy 9, 0 motion)
            BandRawObservationEntity("test_band", 1, 0x80, 0, sessionStart + 10_000L, heartRateBpm = 55, hrAccuracy = 9),
            // Epoch 1: Optical noise / poor quality spike (140 bpm, low accuracy 2 < 6) -> REJECTED
            BandRawObservationEntity("test_band", 1, 0x80, 1, sessionStart + 40_000L, heartRateBpm = 140, hrAccuracy = 2),
            // Epoch 2: Deep sleep (55 bpm, locked accuracy 9, 0 motion)
            BandRawObservationEntity("test_band", 1, 0x80, 2, sessionStart + 70_000L, heartRateBpm = 55, hrAccuracy = 9),
            // Epoch 3: Deep sleep (55 bpm, locked accuracy 9, 0 motion)
            BandRawObservationEntity("test_band", 1, 0x80, 3, sessionStart + 100_000L, heartRateBpm = 55, hrAccuracy = 9),
            // Epoch 4: Deep sleep (55 bpm, locked accuracy 9, 0 motion)
            BandRawObservationEntity("test_band", 1, 0x80, 4, sessionStart + 130_000L, heartRateBpm = 55, hrAccuracy = 9)
        )

        val timeline = SleepAnalysisEngine.buildTimeline(session, observations, emptyList(), allowArchiveCandidates = true)
        val blocks = SleepAnalysisEngine.classifyStages(timeline, session)

        // Epoch 0 must NOT be manufactured into AWAKE by the neighboring rejected 140 bpm reading
        val firstBlock = blocks.first()
        assertEquals("DEEP", firstBlock.stage)

        // The optical noise epoch itself must be UNKNOWN
        val unknownBlock = blocks.find { it.stage == "UNKNOWN" }
        assertNotNull(unknownBlock)
        assertEquals("Optical noise · Insufficient signal quality", unknownBlock!!.unknownReason)

        // Subsequent valid epochs must remain DEEP
        val lastBlock = blocks.last()
        assertEquals("DEEP", lastBlock.stage)
    }

    @Test
    fun candidateObservationsExcludedFromStageEstimatesUnlessExplicitlyAllowed() {
        val sessionStart = 1_700_000_000_000L
        val sessionEnd = sessionStart + (2 * 30_000L)
        val session = testSession.copy(startTime = sessionStart, endTime = sessionEnd)

        val candidateSamples = listOf(
            BandSleepSampleEntity("test_band", sessionStart + 10_000L, heartRateBpm = 60, source = "LOG_ARCHIVE_CANDIDATE")
        )

        // By default, candidates must be excluded
        val timelineDefault = SleepAnalysisEngine.buildTimeline(session, emptyList(), candidateSamples, allowArchiveCandidates = false)
        assertFalse(timelineDefault[0].hasHr)
        assertNull(timelineDefault[0].hrMean)
        assertFalse(timelineDefault[0].isCoverageSufficient)

        // When explicitly allowed (opt-in preview mode), candidate does not receive 1.0 verified quality
        val timelineOptIn = SleepAnalysisEngine.buildTimeline(session, emptyList(), candidateSamples, allowArchiveCandidates = true)
        assertEquals(60.0, timelineOptIn[0].hrMean ?: 0.0, 0.01)
        assertNull(timelineOptIn[0].hrQualityRatio) // Must not be 1.0
        assertTrue(timelineOptIn[0].hasHr)
        assertTrue(timelineOptIn[0].isCoverageSufficient)
        assertTrue(SleepAnalysisEngine.classifyStages(timelineOptIn, session).any { it.stage != "UNKNOWN" })
        assertTrue(SleepAnalysisEngine.classifyStages(timelineOptIn, session).all { it.modelVersion.contains("UNVERIFIED_ARCHIVE") })
    }

    @Test
    fun unvalidatedMarkersCannotOverrideQuietCardiacObservations() {
        val sessionStart = 1_700_000_000_000L
        val sessionEnd = sessionStart + (3 * 30_000L) // 3 epochs
        val session = testSession.copy(startTime = sessionStart, endTime = sessionEnd, restingHeartRate = 56, timeToFallAsleepSeconds = 0)

        val observations = listOf(
            // Epoch 0: Deep
            BandRawObservationEntity("test_band", 1, 0x80, 0, sessionStart + 10_000L, heartRateBpm = 55, hrAccuracy = 9),
            // Epoch 1: Unvalidated D0 record, 0 steps counted, low HR
            BandRawObservationEntity("test_band", 1, 0x80, 1, sessionStart + 40_000L, heartRateBpm = 55, hrAccuracy = 9),
            BandRawObservationEntity("test_band", 1, 0xD0, 2, sessionStart + 45_000L, markerAction = 1, markerActivity = 0),
            // Epoch 2: Deep
            BandRawObservationEntity("test_band", 1, 0x80, 3, sessionStart + 70_000L, heartRateBpm = 55, hrAccuracy = 9)
        )

        val timeline = SleepAnalysisEngine.buildTimeline(session, observations, emptyList(), allowArchiveCandidates = true)
        assertFalse("D0 semantics and timing are unvalidated", timeline[1].isAwakeMarker)

        val blocks = SleepAnalysisEngine.classifyStages(timeline, session)

        // An unvalidated D0 record cannot force a wake interval.
        assertEquals(listOf("DEEP"), blocks.map { it.stage })
    }

    @Test
    fun rawObservationsNeverContributeToRecordedCoverage() {
        val sessionStart = 1_700_000_000_000L
        val sessionEnd = sessionStart + (10 * 30_000L) // 300 seconds
        val session = testSession.copy(startTime = sessionStart, endTime = sessionEnd, restingHeartRate = 56, timeToFallAsleepSeconds = 0)

        val observations = (0 until 10).map { i ->
            BandRawObservationEntity("test_band", 1, 0x80, i, sessionStart + (i * 30_000L) + 15_000L, heartRateBpm = 55, hrAccuracy = 9)
        }

        // Without rawObservations, coverage was 0%
        val coverageWithoutRaw = computeSleepDataCoverage(session, emptyList())
        assertEquals(0, coverageWithoutRaw.estimatedStageCoveragePercent)

        // Raw observations remain candidates, even when the quality byte is high.
        val coverageWithRaw = computeSleepDataCoverage(session, emptyList(), observations)
        assertEquals(0, coverageWithRaw.estimatedStageCoveragePercent)
        assertEquals(0, coverageWithRaw.totalHrSampleCount)
        assertNull(coverageWithRaw.minHeartRateBpm)
    }

    @Test fun rawCandidatesRequireOptInAndCannotSupplyWakeMarkers() {
        val raw = listOf(
            BandRawObservationEntity("test_band", 1, 0x80, 0, testSession.startTime + 40_000, heartRateBpm = 55, hrAccuracy = 9),
            BandRawObservationEntity("test_band", 1, 0x99, 1, testSession.startTime + 40_001, sleepType = 0),
            BandRawObservationEntity("test_band", 1, 0xD0, 2, testSession.startTime + 40_002, markerAction = 4, markerActivity = 21)
        )
        val default = SleepAnalysisEngine.buildTimeline(testSession, raw, emptyList())
        assertTrue(default.all { it.hrCount == 0 && !it.isCoverageSufficient && !it.isAwakeMarker })
        val experimental = SleepAnalysisEngine.buildTimeline(testSession, raw, emptyList(), allowArchiveCandidates = true)
        assertTrue(experimental.none { it.isAwakeMarker })
        assertTrue(SleepAnalysisEngine.classifyStages(experimental, testSession).all { it.modelVersion.contains("UNVERIFIED_ARCHIVE") })
        assertTrue(experimental.all { it.hrvRmssd == null })
        assertTrue(retimeRawHrObservations(testSession.copy(deviceKey = "other"), raw).isEmpty())
    }

    @Test
    fun chooseAdaptiveEpochSizeScalesCorrectlyWithSampleDensity() {
        assertEquals(30_000L, SleepAnalysisEngine.chooseAdaptiveEpochSize(emptyList()))
        assertEquals(30_000L, SleepAnalysisEngine.chooseAdaptiveEpochSize(listOf(1000L)))

        // Dense 1-second samples: intervals < 15s filtered -> defaults to 30s
        val denseSamples = (0..50).map { it * 1000L }
        assertEquals(30_000L, SleepAnalysisEngine.chooseAdaptiveEpochSize(denseSamples))

        // 30-second intervals -> 30s
        val thirtySecSamples = (0..20).map { it * 30_000L }
        assertEquals(30_000L, SleepAnalysisEngine.chooseAdaptiveEpochSize(thirtySecSamples))

        // 50-second intervals -> 60s
        val fiftySecSamples = (0..20).map { it * 50_000L }
        assertEquals(60_000L, SleepAnalysisEngine.chooseAdaptiveEpochSize(fiftySecSamples))

        // 100-second intervals -> 120s
        val hundredSecSamples = (0..20).map { it * 100_000L }
        assertEquals(120_000L, SleepAnalysisEngine.chooseAdaptiveEpochSize(hundredSecSamples))

        // 300-second (5 min) intervals -> 300s
        val fiveMinSamples = (0..20).map { it * 300_000L }
        assertEquals(300_000L, SleepAnalysisEngine.chooseAdaptiveEpochSize(fiveMinSamples))
    }

    @Test
    fun adaptiveEpochSizingGrowsEpochForSparseArchiveSession() {
        val sessionStart = 1_700_000_000_000L
        val sessionEnd = sessionStart + (6 * 3600 * 1000L) // 6 hours
        val session = testSession.copy(startTime = sessionStart, endTime = sessionEnd, restingHeartRate = 56, timeToFallAsleepSeconds = 0)

        // Sparse archive session: 1 observation cluster every 5 minutes across 6 hours
        val observations = (0 until 72).map { i ->
            BandRawObservationEntity("test_band", i.toLong(), 0x80, 0, sessionStart + (i * 300_000L) + 10_000L, heartRateBpm = 55, hrAccuracy = 9)
        }

        // Auto-adaptive sizing should pick 5-minute epochs (300_000 ms)
        val timeline = SleepAnalysisEngine.buildTimeline(session, observations, emptyList(), allowArchiveCandidates = true)
        assertEquals(72, timeline.size)
        assertEquals(300_000L, timeline.first().durationMs)

        val blocks = SleepAnalysisEngine.classifyStages(timeline, session)
        val deepBlock = blocks.find { it.stage == "DEEP" }
        assertNotNull("Deep sleep should be classified across the sparse session", deepBlock)

        // Experimental adaptive windows must not become recorded/default coverage.
        val coverage = computeSleepDataCoverage(session, emptyList(), observations)
        assertEquals(0, coverage.estimatedStageCoveragePercent)
    }

    @Test
    fun retimeRawHrObservationsSpreadsSequencesAcrossObservedSpan() {
        val sessionStart = 1_700_000_000_000L
        val sessionEnd = sessionStart + (3600 * 1000L)
        val session = testSession.copy(startTime = sessionStart, endTime = sessionEnd)

        val rawObs = listOf(
            BandRawObservationEntity("test_band", 1L, 0x80, 0, sessionStart + 10_000L, heartRateBpm = 60, hrAccuracy = 9),
            BandRawObservationEntity("test_band", 1L, 0x80, 1, sessionStart + 20_000L, heartRateBpm = 62, hrAccuracy = 9),
            BandRawObservationEntity("test_band", 1L, 0x80, 2, sessionStart + 30_000L, heartRateBpm = 64, hrAccuracy = 9),
            // Unlocked noise should be filtered
            BandRawObservationEntity("test_band", 1L, 0x80, 3, sessionStart + 35_000L, heartRateBpm = 100, hrAccuracy = 2)
        )

        val retimed = retimeRawHrObservations(session, rawObs)
        assertEquals(3, retimed.size)
        assertTrue(retimed.all { it.source == "LOG_ARCHIVE_CANDIDATE" })
        assertEquals(sessionStart + 10_000L, retimed[0].timestamp)
        assertEquals(sessionStart + 20_000L, retimed[1].timestamp)
        assertEquals(sessionStart + 30_000L, retimed[2].timestamp)

        val preview = estimateExperimentalArchiveStagePreview(session, emptyList(), rawObs)
        assertEquals(3, preview.sampleCount)
    }

    @Test
    fun band2AccuracyFiveIsAcceptedWhileZeroIsRejected() {
        val sessionStart = 1_700_000_000_000L
        val sessionEnd = sessionStart + (3 * 30_000L)
        val session = testSession.copy(startTime = sessionStart, endTime = sessionEnd, restingHeartRate = 60, timeToFallAsleepSeconds = 0)

        val observations = listOf(
            BandRawObservationEntity("test_band", 1L, 0x80, 0, sessionStart + 10_000L, heartRateBpm = 58, hrAccuracy = 5),
            BandRawObservationEntity("test_band", 1L, 0x80, 1, sessionStart + 40_000L, heartRateBpm = 60, hrAccuracy = 5),
            BandRawObservationEntity("test_band", 1L, 0x80, 2, sessionStart + 70_000L, heartRateBpm = 135, hrAccuracy = 0)
        )

        val timeline = SleepAnalysisEngine.buildTimeline(session, observations, emptyList(), allowArchiveCandidates = true)
        assertEquals(3, timeline.size)
        assertTrue(timeline[0].isCoverageSufficient)
        assertTrue(timeline[1].isCoverageSufficient)
        assertFalse(timeline[2].isCoverageSufficient)
    }

    @Test
    fun sensorLogParserSpansSequenceToNextStartDespiteInternalTimestamp3Heartbeat() {
        // Sequence 1 starts at t0, has an internal Timestamp3 (0x0D) heartbeat at t0+600s,
        // and 4 HR records (0x80). Sequence 2 starts at t0+960s.
        // HR records must span t0..t0+960s, not be compressed into t0..t0+600s.
        val t0 = 1_700_000_000_000L
        val tMid = t0 + 600_000L
        val tNext = t0 + 960_000L
        fun toFileTime(ms: Long): Long = (ms * 10_000L) + 116_444_736_000_000_000L

        val out = java.io.ByteArrayOutputStream()
        fun writeU64(v: Long) {
            val bb = java.nio.ByteBuffer.allocate(8).order(java.nio.ByteOrder.LITTLE_ENDIAN).putLong(v)
            out.write(bb.array())
        }
        fun writeU32(v: Int) {
            val bb = java.nio.ByteBuffer.allocate(4).order(java.nio.ByteOrder.LITTLE_ENDIAN).putInt(v)
            out.write(bb.array())
        }

        // Seq 1: Timestamp (0x00) at t0
        out.write(0x00); out.write(8); writeU64(toFileTime(t0))
        // 2 HR records before internal heartbeat
        out.write(0x80); out.write(2); out.write(65); out.write(10)
        out.write(0x80); out.write(2); out.write(66); out.write(10)
        // Internal Timestamp3 (0x0D) at tMid
        out.write(0x0D); out.write(9); out.write(0); writeU64(toFileTime(tMid))
        // 2 HR records after internal heartbeat
        out.write(0x80); out.write(2); out.write(67); out.write(10)
        out.write(0x80); out.write(2); out.write(68); out.write(10)
        // SequenceId (0x0F) = 1
        out.write(0x0F); out.write(4); writeU32(1)

        // Seq 2: Timestamp (0x00) at tNext, 1 HR record, SequenceId = 2
        out.write(0x00); out.write(8); writeU64(toFileTime(tNext))
        out.write(0x80); out.write(2); out.write(70); out.write(10)
        out.write(0x0F); out.write(4); writeU32(2)

        val parsed = SensorLogParser.parse(out.toByteArray(), "test_band")
        val seq1Hrs = parsed.rawObservations.filter { it.sequenceId == 1L && it.streamTag == 0x80 }
        assertEquals(4, seq1Hrs.size)
        // Last HR in seq 1 should be at t0 + 3 * 960_000 / 4 = t0 + 720_000 (> tMid = t0 + 600_000)
        assertTrue(
            "Expected last HR in sequence 1 (${seq1Hrs.last().timestamp}) to extend past internal heartbeat ($tMid)",
            seq1Hrs.last().timestamp > tMid
        )
    }
}
