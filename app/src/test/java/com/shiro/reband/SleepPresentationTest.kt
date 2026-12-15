package com.shiro.reband

import org.junit.Assert.*
import org.junit.Test
import java.time.LocalDate
import java.time.ZoneId

class SleepPresentationTest {
    @Test fun feelingCodesPreserveTheOriginalFirmwareEnumMeaning() {
        assertEquals("Happy (1)", sleepFeelingLabel("1"))
        assertEquals("Content (2)", sleepFeelingLabel("Content"))
        assertEquals("Bad (3)", sleepFeelingLabel("3"))
        assertEquals("Injured (4)", sleepFeelingLabel("4"))
    }
    @Test fun heartRateChartSegmentsDoNotBridgeMissingData() {
        val groups = recordedHeartRateSegments(session(), listOf(
            sample(10_000, 55), sample(70_000, 58), sample(900_000, 59)
        ))
        assertEquals(listOf(2, 1), groups.map { it.size })
    }
    @Test fun heartRateSegmentsGroupsCandidateSamplesWithoutRequiringRecordedSource() {
        val candidates = listOf(
            sample(10_000, 55).copy(source = "LOG_ARCHIVE_CANDIDATE"),
            sample(70_000, 58).copy(source = "LOG_ARCHIVE_CANDIDATE"),
            sample(900_000, 59).copy(source = "LOG_ARCHIVE_CANDIDATE")
        )
        val groups = heartRateSegments(candidates)
        assertEquals(listOf(2, 1), groups.map { it.size })
    }
    @Test fun personalBaselineExcludesThisSessionOtherBandsAndLaterNights() {
        val selected = session().copy(startTime = 200_000_000, endTime = 228_800_000)
        val earlier = selected.copy(startTime = 100_000_000, endTime = 128_800_000, timeAsleepSeconds = 20_000)
        assertNull(computeSleepPersonalBaseline(selected, listOf(selected)))
        val baseline = requireNotNull(computeSleepPersonalBaseline(selected, listOf(
            selected, earlier, earlier.copy(deviceKey = "other", timeAsleepSeconds = 1),
            selected.copy(startTime = 300_000_000, endTime = 328_800_000, timeAsleepSeconds = 1)
        )))
        assertEquals(1, baseline.sessionCount)
        assertEquals(20_000L, baseline.avgAsleepSeconds)
    }

    @Test fun wakeConsistencyHandlesTimesAcrossMidnight() {
        val zone = ZoneId.of("UTC")
        fun night(day: Int, hour: Int, minute: Int) = session().copy(
            startTime = LocalDate.of(2026, 10, day).atStartOfDay(zone).toInstant().toEpochMilli(),
            endTime = LocalDate.of(2026, 10, day).atTime(hour, minute).atZone(zone).toInstant().toEpochMilli()
        )
        val selected = night(22, 8, 0)
        val baseline = requireNotNull(computeSleepPersonalBaseline(selected,
            listOf(night(20, 23, 55), night(21, 0, 5)), zone))
        assertEquals(5, baseline.wakeTimeConsistencyMinutes)
    }
    @Test fun tentativeArchiveDecodingCannotBecomeRecordedHeartRateOrStages() {
        val candidate = sample(10_000, 58, "DEEP").copy(source = "LOG_ARCHIVE_CANDIDATE")
        assertTrue(recordedHeartRateSamples(session(), listOf(candidate)).isEmpty())
        assertTrue(recordedStageIntervals(session(), listOf(candidate, candidate.copy(timestamp = 70_000))).isEmpty())
    }

    @Test fun partialStageEstimatesAreNotExpandedToFillAnEntireNight() {
        val session = session()
        val sparse = (0..12).map { sample(session.startTime + it * 60_000L, 58) }
        val result = reconcileSleepStagesWithSummary(session, sparse, allowLocalEstimation = true)
        val asleepFromIntervals = result.intervals.filter { it.stage in setOf("DEEP", "LIGHT") }
            .sumOf { (it.endTime - it.startTime) / 1000L }
        assertTrue(result.isEstimated)
        assertTrue(asleepFromIntervals > 0 && asleepFromIntervals < session.timeAsleepSeconds)
        assertEquals(asleepFromIntervals, result.restfulSleepSeconds!! + result.lightSleepSeconds!!)
    }

    @Test fun unknownOnlyStageObservationsDoNotMeanZeroDeepAndLightSleep() {
        val result = reconcileSleepStagesWithSummary(session(), listOf(
            sample(10_000, null, "UNKNOWN"), sample(70_000, null, "UNKNOWN")
        ), allowLocalEstimation = false)
        assertNull(result.restfulSleepSeconds)
        assertNull(result.lightSleepSeconds)
        assertEquals("Not Available", result.restorationLabel)
    }

    @Test fun classicSummaryDoesNotExposeTheLocalRestorationHeuristic() {
        val result = reconcileSleepStagesWithSummary(session(), listOf(
            sample(10_000, null, "DEEP"), sample(70_000, null, "LIGHT")
        ), allowLocalEstimation = false)
        assertEquals("Not Available", result.restorationLabel)
    }

    @Test fun missingOrImpossibleSummaryCannotReceiveAnEstimatedScore() {
        assertNull(estimatedSleepScore(0, 0, 0, 0))
        assertNull(estimatedSleepScore(29_000, 28_800, 90, 1))
        assertNull(estimatedSleepScore(20_000, 28_800, 101, 1))
        assertNull(estimatedSleepScore(20_000, 28_800, 80, -1))
    }

    @Test fun scoreUsesDurationEfficiencyAndWakeupsWithoutAnArtificialFloor() {
        assertEquals(100, estimatedSleepScore(28_800, 28_800, 100, 0))
        assertEquals(90, estimatedSleepScore(28_800, 32_000, 90, 2))
        assertEquals(0, estimatedSleepScore(0, 28_800, 0, 100))
        assertEquals(36, estimatedSleepScore(7_200, 28_800, 25, 1))
    }

    @Test fun scoreRatingAndRestorationLabelsAreHarmonizedAcrossDurations() {
        // 8 hours, 100% eff -> Optimal in both score rating and restoration
        val optimal8h = estimatedSleepScoreBreakdown(28_800, 28_800, 100, 0)
        assertNotNull(optimal8h)
        assertEquals(100, optimal8h!!.totalScore)
        assertEquals("Optimal", optimal8h.ratingLabel)

        // 6 hours, 100% eff, 0 wakeups -> Good in score rating (requires >=7h for Optimal) matching restoration
        val good6h = estimatedSleepScoreBreakdown(21_600, 21_600, 100, 0)
        assertNotNull(good6h)
        assertEquals(88, good6h!!.totalScore)
        assertEquals("Good", good6h.ratingLabel)

        // 5 hours, 80% eff, 2 wakeups -> Good
        val good5h = estimatedSleepScoreBreakdown(18_000, 22_500, 80, 2)
        assertNotNull(good5h)
        assertEquals(70, good5h!!.totalScore)
        assertEquals("Good", good5h.ratingLabel)

        // 4 hours, 70% eff, 3 wakeups -> Fair
        val fair4h = estimatedSleepScoreBreakdown(14_400, 20_571, 70, 3)
        assertNotNull(fair4h)
        assertEquals(57, fair4h!!.totalScore)
        assertEquals("Fair", fair4h.ratingLabel)

        // 2 hours -> Restless
        val restless2h = estimatedSleepScoreBreakdown(7_200, 14_400, 50, 5)
        assertNotNull(restless2h)
        assertEquals(33, restless2h!!.totalScore)
        assertEquals("Restless", restless2h.ratingLabel)
    }

    @Test fun optimalRatingRequiresSevenFullHoursBeforeRoundingPoints() {
        assertEquals("Good", estimatedSleepScoreBreakdown(25_199, 28_800, 100, 0)!!.ratingLabel)
        assertEquals("Optimal", estimatedSleepScoreBreakdown(25_200, 28_800, 100, 0)!!.ratingLabel)
    }

    @Test fun restorationAndScoreAgreeWhenFrequentWakeupsReduceTheRating() {
        val interrupted = session().copy(
            durationSeconds = 34_000, timeAsleepSeconds = 28_800,
            timeAwakeSeconds = 5_200, nativeEfficiency = 85, timesWokeUp = 7
        )
        assertEquals(74, estimatedSleepScore(28_800, 34_000, 85, 7))
        assertEquals("Good", computeLocalRestorationMessage(interrupted))
    }

    @Test fun heartRateUsesOnlyRecordedSessionSamplesFromTheSameDevice() {
        val session = session()
        val samples = listOf(
            sample(10_000, null, "LIGHT").copy(source = "DECODED"),
            sample(10_000, 55), sample(15_000, 0), sample(20_000, 73),
            sample(25_000, 64).copy(deviceKey = "other"), sample(5_000, 88),
            sample(40_000_000, 100), sample(30_000, null), sample(session.endTime, 99)
        )
        assertEquals(listOf(55, 73), recordedHeartRateSamples(session, samples).map { it.heartRateBpm })
        assertTrue(recordedHeartRateSamples(session, emptyList()).isEmpty())
    }

    @Test fun heartRateCardAndCoverageExcludeEvenHighQualityRawCandidates() {
        val session = session().copy(deviceKey = "test_device", startTime = 100_000, endTime = 200_000)
        val rawObs = listOf(
            // High optical quality still does not validate decoding or timing
            BandRawObservationEntity("test_device", 1, 0x80, 0, 110_000, heartRateBpm = 56, hrAccuracy = 9),
            BandRawObservationEntity("test_device", 1, 0x80, 1, 150_000, heartRateBpm = 64, hrAccuracy = 8),
            // Unlocked noise (accuracy 4 < 6) - rejected
            BandRawObservationEntity("test_device", 1, 0x80, 2, 160_000, heartRateBpm = 95, hrAccuracy = 4),
            // Out of window - rejected
            BandRawObservationEntity("test_device", 1, 0x80, 3, 250_000, heartRateBpm = 70, hrAccuracy = 10),
            // Other device - rejected
            BandRawObservationEntity("other_device", 1, 0x80, 4, 120_000, heartRateBpm = 80, hrAccuracy = 10)
        )

        val hrSeries = recordedHeartRateSamples(session, emptyList())
        val coverage = computeSleepDataCoverage(session, emptyList(), rawObs)

        assertTrue(hrSeries.isEmpty())
        assertEquals(hrSeries.size, coverage.totalHrSampleCount)
        assertNull(coverage.minHeartRateBpm)
        assertNull(coverage.maxHeartRateBpm)
        assertNull(coverage.avgHeartRateBpm)
    }

    @Test fun stagesNeedExplicitRecordsAndDoNotBridgeGapsOrInferRem() {
        val session = session()
        val samples = listOf(
            sample(10_000, 58, "DEEP"), sample(70_000, 60, "LIGHT"),
            sample(130_000, 61, null), sample(190_000, 58, "ASLEEP"),
            sample(250_000, 58, "AWAKE"), sample(1_000_000, 58, "DEEP")
        )
        val stages = recordedStageIntervals(session, samples)
        assertEquals(listOf("DEEP", "LIGHT"), stages.map { it.stage })
        assertEquals(listOf(70_000L, 130_000L), stages.map { it.endTime })
        assertTrue(recordedStageIntervals(session, listOf(sample(20_000, 65))).isEmpty())
    }

    @Test fun weekUsesLocalCalendarDatesAndNeverAddsMissingNightsOrLegacyRows() {
        val zone = ZoneId.of("America/Chicago")
        val today = LocalDate.of(2026, 10, 21)
        fun on(date: LocalDate) = session().copy(
            startTime = date.atStartOfDay(zone).toInstant().toEpochMilli(),
            endTime = date.atTime(8, 0).atZone(zone).toInstant().toEpochMilli()
        )
        val old = on(today.minusDays(7))
        val firstDay = on(today.minusDays(6))
        val latest = on(today)
        val legacy = on(today.minusDays(1)).copy(summarySource = "LEGACY_UNVERIFIED")
        val future = on(today.plusDays(1))
        assertEquals(listOf(latest, firstDay), recentSleepSessions(listOf(old, firstDay, latest, legacy, future), today, zone))
        assertTrue(recentSleepSessions(emptyList(), today, zone).isEmpty())
    }

    @Test
    fun summaryProducesExpectedScoreBreakdownAndProvenanceLabels() {
        val session = BandSleepSessionEntity(
            deviceKey = "synthetic-band",
            startTime = 1_700_000_000_123L,
            endTime = 1_700_021_100_579L,
            durationSeconds = 21_100L,
            timesWokeUp = 5L,
            timeAwakeSeconds = 1_800L,
            timeAsleepSeconds = 19_300L,
            caloriesBurned = 500L,
            restingHeartRate = 58L,
            timeToFallAsleepSeconds = 525L,
            feeling = "2",
            nativeEfficiency = 94,
            summarySource = "FIRMWARE_SUMMARY"
        )

        val breakdown = estimatedSleepScoreBreakdown(
            session.timeAsleepSeconds,
            session.durationSeconds,
            session.sleepEfficiency,
            session.timesWokeUp
        )
        requireNotNull(breakdown)
        assertEquals(30, breakdown.durationPoints)
        assertEquals(32, breakdown.efficiencyPoints)
        assertEquals(5, breakdown.wakeupPoints)
        assertEquals(67, breakdown.totalScore)

        assertEquals("Content (2)", sleepFeelingLabel(session.feeling))
        assertEquals("Band native firmware efficiency (94%)", sleepEfficiencyProvenanceLabel(session))
        assertEquals(1_700_000_000_123L + 525_000L, session.fallAsleepTime)
    }

    @Test
    fun summaryOnlySessionDoesNotFabricateEstimatedStages() {
        val session = BandSleepSessionEntity(
            deviceKey = "synthetic-band",
            startTime = 1_700_000_000_123L,
            endTime = 1_700_021_100_579L,
            durationSeconds = 21_100L,
            timesWokeUp = 5L,
            timeAwakeSeconds = 1_800L,
            timeAsleepSeconds = 19_300L,
            caloriesBurned = 500L,
            restingHeartRate = 58L,
            timeToFallAsleepSeconds = 525L,
            feeling = "2",
            nativeEfficiency = 94,
            summarySource = "FIRMWARE_SUMMARY"
        )

        val estimated = estimateLocalStageIntervalsFromHeartRate(session, emptyList())
        assertTrue(estimated.isEmpty())

        val coverage = computeSleepDataCoverage(session, emptyList())
        assertEquals(0, coverage.totalHrSampleCount)
        assertEquals(0, coverage.recordedStageCoveragePercent)
        assertEquals(0, coverage.estimatedStageCoveragePercent)
    }

    @Test
    fun localRestorationUsesTheScorePolicyWithoutPartialStageRatios() {
        val screenshotSession = BandSleepSessionEntity(
            deviceKey = "dev_screenshot",
            startTime = 1730594640000L,
            endTime = 1730620860000L,
            durationSeconds = 26_160L, // 7h 16m
            timesWokeUp = 8L,
            timeAwakeSeconds = 8_880L,
            timeAsleepSeconds = 17_280L, // 4h 48m
            caloriesBurned = 594L,
            restingHeartRate = 45L,
            timeToFallAsleepSeconds = 420L, // 7m
            feeling = "0",
            nativeEfficiency = 68,
            summarySource = "FIRMWARE_SUMMARY"
        )
        // Product-defined example; this does not establish the original cloud formula.
        val msg = computeLocalRestorationMessage(screenshotSession)
        assertEquals("Restless", msg)

        // 8h, 90% efficiency and two wakeups produce 90 points.
        val optimalSession = screenshotSession.copy(
            durationSeconds = 32_000L,
            timeAwakeSeconds = 3_200L,
            timeAsleepSeconds = 28_800L, // 8h
            nativeEfficiency = 90,
            timesWokeUp = 2
        )
        assertEquals("Optimal", computeLocalRestorationMessage(optimalSession))

        // Unverified session -> Not Available
        val unverifiedSession = screenshotSession.copy(summarySource = "LEGACY_UNVERIFIED")
        assertEquals("Not Available", computeLocalRestorationMessage(unverifiedSession))
    }

    @Test
    fun reconcileSleepStagesWithSummaryMaintainsTotalAsleepSecondsIntegrity() {
        val session = BandSleepSessionEntity(
            deviceKey = "band",
            startTime = 100_000L,
            endTime = 18_000_000L,
            durationSeconds = 17_900L,
            timesWokeUp = 2L,
            timeAwakeSeconds = 700L,
            timeAsleepSeconds = 17_200L,
            caloriesBurned = 400L,
            restingHeartRate = 50L,
            timeToFallAsleepSeconds = 300L,
            feeling = "0",
            nativeEfficiency = 96,
            summarySource = "FIRMWARE_SUMMARY"
        )

        // Generate synthetic HR samples covering the session
        val hrSamples = (100_000L until 18_000_000L step 60_000L).map { t ->
            BandSleepSampleEntity(
                deviceKey = "band",
                timestamp = t,
                heartRateBpm = if (t % 180_000L == 0L) 50 else 58,
                source = "LOG_ARCHIVE"
            )
        }

        val result = reconcileSleepStagesWithSummary(session, hrSamples, allowLocalEstimation = true)
        assertTrue(result.isEstimated)
        assertTrue(result.intervals.isNotEmpty())
        assertNotNull(result.restfulSleepSeconds)
        assertNotNull(result.lightSleepSeconds)
        // Totals describe the plotted observations, not a forced full-night allocation.
        val observedAsleep = result.intervals.filter { it.stage in setOf("DEEP", "LIGHT") }
            .sumOf { (it.endTime - it.startTime) / 1000L }
        assertEquals(observedAsleep, result.restfulSleepSeconds!! + result.lightSleepSeconds!!)
    }

    @Test fun archiveSummaryHasDistinctDisplaySourceAndStillRequiresValidCounters() {
        val archive = session().copy(summarySource = "ARCHIVE_SUMMARY_V7")
        assertTrue(isVerifiedSleepSession(archive))
        assertEquals("Recovered from Band archive", sleepSummarySourceLabel(archive))
        assertEquals("Band firmware summary", sleepSummarySourceLabel(session()))
        assertFalse(isVerifiedSleepSession(archive.copy(timeAsleepSeconds = archive.durationSeconds + 1)))
        assertFalse(isVerifiedSleepSession(archive.copy(timeAwakeSeconds = archive.durationSeconds)))
    }

    @Test fun recordedSamplesRemainAvailableAlongsideUnverifiedSources() {
        val inputs = listOf(sample(10_000, 55).copy(source = "LIVE_BAND"),
            sample(70_000, 58).copy(source = "LOG_ARCHIVE"),
            sample(130_000, 200).copy(source = "UNKNOWN_SOURCE"))
        assertEquals(listOf(55, 58), recordedHeartRateSamples(session(), inputs).map { it.heartRateBpm })
        val timeline = SleepAnalysisEngine.buildTimeline(session(), emptyList(), inputs)
        assertEquals(2, timeline.sumOf { it.hrCount })
        assertTrue(timeline.none { it.usesArchiveCandidates })
    }

    @Test fun rawAndProjectedCandidateHeartRateAreCountedOnce() {
        val raw = BandRawObservationEntity("band", 1, 0x80, 0, 10_000, heartRateBpm = 58, hrAccuracy = 9)
        val projected = sample(10_000, 58).copy(source = "LOG_ARCHIVE_CANDIDATE")
        assertEquals(1, computeSleepDataCoverage(session(), listOf(projected), listOf(raw)).candidateArchiveHrSampleCount)
        assertEquals(1, computeSleepDataCoverage(session(), listOf(projected)).candidateArchiveHrSampleCount)
    }

    @Test fun unknownOnlyRecordedStagesDoNotBlockExperimentalFallback() {
        val unknown = listOf(RecordedSleepStageInterval("UNKNOWN", 10_000, 70_000))
        assertFalse(hasKnownRecordedStages(unknown))
        assertFalse(hasKnownRecordedStages(emptyList()))
        assertTrue(hasKnownRecordedStages(unknown + RecordedSleepStageInterval("LIGHT", 70_000, 130_000)))
    }

    @Test fun nocturnalSkinTemperatureComputesCorrectMetricsAndOnsetDelta() {
        val s = session().copy(startTime = 1_000_000L, endTime = 29_800_000L)
        // 2 samples in the first 30 mins (onset window <= 1_000_000 + 1_800_000 = 2_800_000L)
        val obs1 = BandRawObservationEntity("band", 1, 0x42, 0, 1_100_000L, skinTempCelsius = 31.0)
        val obs2 = BandRawObservationEntity("band", 1, 0x42, 1, 1_500_000L, skinTempCelsius = 31.4)
        // 2 samples later in the night
        val obs3 = BandRawObservationEntity("band", 1, 0x42, 2, 5_000_000L, skinTempCelsius = 32.2)
        val obs4 = BandRawObservationEntity("band", 1, 0x42, 3, 10_000_000L, skinTempCelsius = 32.6)
        // Outside session window (ignored)
        val obsOutside = BandRawObservationEntity("band", 1, 0x42, 4, 35_000_000L, skinTempCelsius = 35.0)
        // Different deviceKey (ignored)
        val obsOther = BandRawObservationEntity("other", 1, 0x42, 0, 2_000_000L, skinTempCelsius = 25.0)

        val result = requireNotNull(computeNocturnalSkinTemperature(s, listOf(obs1, obs2, obs3, obs4, obsOutside, obsOther)))
        assertEquals(4, result.sampleCount)
        assertEquals(31.8, result.avgTempCelsius, 0.01)
        assertEquals(31.0, result.minTempCelsius, 0.01)
        assertEquals(32.6, result.maxTempCelsius, 0.01)
        // Onset avg = (31.0 + 31.4) / 2 = 31.2; later avg = (32.2 + 32.6) / 2 = 32.4; delta = 32.4 - 31.2 = +1.2
        assertEquals(1.2, result.deltaFromOnset!!, 0.01)
        // Fahrenheit conversion: 31.8 * 9/5 + 32 = 89.24
        assertEquals(89.24, result.avgTempFahrenheit, 0.01)
    }

    @Test fun nocturnalSkinTemperatureReturnsNullWhenNoValidReadings() {
        val s = session()
        assertNull(computeNocturnalSkinTemperature(s, emptyList()))
        // Tag 0x80 (HR) should not count as skin temp
        val hrOnly = listOf(BandRawObservationEntity("band", 1, 0x80, 0, 10_000L, heartRateBpm = 60))
        assertNull(computeNocturnalSkinTemperature(s, hrOnly))
        // Extreme non-physiological temperatures should be filtered out
        val extreme = listOf(BandRawObservationEntity("band", 1, 0x42, 0, 10_000L, skinTempCelsius = 5.0))
        assertNull(computeNocturnalSkinTemperature(s, extreme))
    }

    @Test fun computeSleepTimeTicksIdentifiesHourlyTicksAndMidnightCrossing() {
        val zone = ZoneId.of("UTC")
        // Start: 2026-10-30 22:30:00 UTC
        val start = LocalDate.of(2026, 10, 30).atTime(22, 30).atZone(zone).toInstant().toEpochMilli()
        // End: 2026-10-31 06:15:00 UTC
        val end = LocalDate.of(2026, 10, 31).atTime(6, 15).atZone(zone).toInstant().toEpochMilli()

        val ticks = computeSleepTimeTicks(start, end, zone)
        // Expected hours: 23, 0, 1, 2, 3, 4, 5, 6 (8 ticks)
        assertEquals(8, ticks.size)
        assertEquals(listOf(23, 0, 1, 2, 3, 4, 5, 6), ticks.map { it.hour })
        // Exactly one midnight tick at hour 0
        val midnightTicks = ticks.filter { it.isMidnight }
        assertEquals(1, midnightTicks.size)
        assertEquals(0, midnightTicks.first().hour)
    }

    @Test fun computeSleepTimeTicksHandlesDaytimeNapWithoutMidnight() {
        val zone = ZoneId.of("UTC")
        val start = LocalDate.of(2026, 10, 30).atTime(13, 10).atZone(zone).toInstant().toEpochMilli()
        val end = LocalDate.of(2026, 10, 30).atTime(15, 50).atZone(zone).toInstant().toEpochMilli()

        val ticks = computeSleepTimeTicks(start, end, zone)
        assertEquals(listOf(14, 15), ticks.map { it.hour })
        assertTrue(ticks.none { it.isMidnight })
    }

    @Test fun computeSleepTimeTicksReturnsEmptyForInvertedOrZeroSpan() {
        assertTrue(computeSleepTimeTicks(10_000L, 10_000L).isEmpty())
        assertTrue(computeSleepTimeTicks(10_000L, 5_000L).isEmpty())
    }

    @Test fun computeSleepCalendarWeekGeneratesSevenDaysStartingOnSunday() {
        val zone = ZoneId.of("UTC")
        val wednesday = LocalDate.of(2026, 10, 21) // Oct 21, 2026 is Wednesday
        val days = computeSleepCalendarWeek(wednesday, emptyList(), zone)

        assertEquals(7, days.size)
        // Starts on Sunday Oct 18, ends on Saturday Oct 24
        assertEquals(LocalDate.of(2026, 10, 18), days.first().date)
        assertEquals(LocalDate.of(2026, 10, 24), days.last().date)
        // Wednesday is selected
        val selected = days.filter { it.isSelected }
        assertEquals(1, selected.size)
        assertEquals(wednesday, selected.first().date)
    }

    @Test fun computeSleepCalendarWeekAssociatesSessionsAndCalculatesScore() {
        val zone = ZoneId.of("UTC")
        val wednesday = LocalDate.of(2026, 10, 21)
        val endEpoch = wednesday.atTime(7, 30).atZone(zone).toInstant().toEpochMilli()
        val startEpoch = wednesday.minusDays(1).atTime(23, 0).atZone(zone).toInstant().toEpochMilli()

        val s = session().copy(
            startTime = startEpoch,
            endTime = endEpoch,
            timeAsleepSeconds = 28_800,
            durationSeconds = 30_600,
            timesWokeUp = 1
        )

        val days = computeSleepCalendarWeek(wednesday, listOf(s), zone)
        val wedDay = days.first { it.date == wednesday }
        assertNotNull(wedDay.session)
        assertEquals(s.startTime, wedDay.session!!.startTime)
        assertNotNull(wedDay.score)
        assertTrue(wedDay.score!! in 85..100)

        // Other days have no session
        val otherDays = days.filter { it.date != wednesday }
        assertTrue(otherDays.all { it.session == null && it.score == null })
    }

    @Test fun smoothStageBlocksForDisplayMergesConsecutiveIdenticalStages() {
        val blocks = listOf(
            testBlock("LIGHT", 1000L, 2000L),
            testBlock("LIGHT", 2000L, 3000L),
            testBlock("DEEP", 3000L, 6000L)
        )
        val smoothed = smoothStageBlocksForDisplay(blocks)
        assertEquals(2, smoothed.size)
        assertEquals("LIGHT", smoothed[0].stage)
        assertEquals(1000L, smoothed[0].startTime)
        assertEquals(3000L, smoothed[0].endTime)
        assertEquals("DEEP", smoothed[1].stage)
        assertEquals(3000L, smoothed[1].startTime)
        assertEquals(6000L, smoothed[1].endTime)
    }

    @Test fun smoothStageBlocksForDisplayFiltersTransientFlipFlop() {
        val blocks = listOf(
            testBlock("LIGHT", 0L, 600_000L),
            testBlock("DEEP", 600_000L, 660_000L), // 1 min spike
            testBlock("LIGHT", 660_000L, 1_200_000L)
        )
        val smoothed = smoothStageBlocksForDisplay(blocks, minFlipFlopDurationMs = 120_000L)
        assertEquals(1, smoothed.size)
        assertEquals("LIGHT", smoothed[0].stage)
        assertEquals(0L, smoothed[0].startTime)
        assertEquals(1_200_000L, smoothed[0].endTime)
    }

    @Test fun smoothStageBlocksForDisplayPreservesRealAwakeAndSustainedStages() {
        val blocks = listOf(
            testBlock("LIGHT", 0L, 600_000L),
            testBlock("AWAKE", 600_000L, 660_000L), // 1 min real wake
            testBlock("LIGHT", 660_000L, 1_200_000L),
            testBlock("DEEP", 1_200_000L, 1_500_000L) // 5 min sustained deep
        )
        val smoothed = smoothStageBlocksForDisplay(blocks, minFlipFlopDurationMs = 120_000L)
        assertEquals(4, smoothed.size)
        assertEquals(listOf("LIGHT", "AWAKE", "LIGHT", "DEEP"), smoothed.map { it.stage })
    }

    private fun testBlock(stage: String, start: Long, end: Long) = SleepStageBlock(
        stage = stage,
        startTime = start,
        endTime = end,
        durationMinutes = (end - start) / 60_000.0,
        avgHeartRate = null,
        minHeartRate = null,
        maxHeartRate = null,
        avgHrvRmssd = null,
        totalMotionSteps = 0,
        avgQualityScore = null,
        modelVersion = "TEST"
    )

    private fun session() = BandSleepSessionEntity(
        deviceKey = "band", startTime = 10_000, endTime = 28_810_000,
        durationSeconds = 28_800, timesWokeUp = 1, timeAwakeSeconds = 1_800,
        timeAsleepSeconds = 27_000, caloriesBurned = 0, restingHeartRate = 58,
        timeToFallAsleepSeconds = 0, feeling = "UNKNOWN", summarySource = "FIRMWARE_SUMMARY"
    )

    private fun sample(time: Long, hr: Int?, stage: String? = null) =
        BandSleepSampleEntity(deviceKey = "band", timestamp = time, heartRateBpm = hr, stage = stage)
}
