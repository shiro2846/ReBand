package com.shiro.reband

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate
import java.time.ZoneId

class BandTrendsEngineTest {

    private val utc = ZoneId.of("UTC")

    private fun epochMillis(year: Int, month: Int, day: Int, hour: Int = 12, minute: Int = 0): Long =
        LocalDate.of(year, month, day).atTime(hour, minute).atZone(utc).toInstant().toEpochMilli()

    @Test
    fun durableMergePreservesPrunedStepsAndHeartRate() {
        val day = LocalDate.of(2026, 11, 1).toEpochDay()
        val existing = mapOf(
            day to DailySummaryEntity(
                deviceKey = "band1",
                epochDay = day,
                totalSteps = 9400L,
                restingHeartRate = 58,
                minHeartRate = 52
            )
        )
        // Rebuilding after raw step_records and heart_rate_records were pruned for that day
        val built = BandTrendsEngine.buildDailySummaries(
            deviceKey = "band1",
            existingByDay = existing,
            sleepSessions = emptyList(),
            workouts = emptyList(),
            stepRecords = emptyList(),
            heartRates = emptyList(),
            zoneId = utc,
            nowMillis = epochMillis(2026, 12, 5)
        )
        val row = built.single { it.epochDay == day }
        assertEquals(9400L, row.totalSteps)
        assertEquals(58, row.restingHeartRate)
        assertEquals(52, row.minHeartRate)
    }

    @Test
    fun sleepAttributesToWakeDateAndCombinesNapsWithPrimarySessionMetrics() {
        val monNightStart = epochMillis(2026, 12, 1, 23, 30)
        val tueWakeEnd = epochMillis(2026, 12, 2, 7, 0) // 7.5h = 27000s
        val tueNapStart = epochMillis(2026, 12, 2, 14, 0)
        val tueNapEnd = epochMillis(2026, 12, 2, 14, 45) // 45m = 2700s

        val mainSleep = BandSleepSessionEntity(
            deviceKey = "band1",
            startTime = monNightStart,
            endTime = tueWakeEnd,
            durationSeconds = 27_000,
            timesWokeUp = 1,
            timeAwakeSeconds = 1_500,
            timeAsleepSeconds = 25_500,
            caloriesBurned = 480,
            restingHeartRate = 56,
            timeToFallAsleepSeconds = 600,
            feeling = "Rested"
        )
        val nap = BandSleepSessionEntity(
            deviceKey = "band1",
            startTime = tueNapStart,
            endTime = tueNapEnd,
            durationSeconds = 2_700,
            timesWokeUp = 0,
            timeAwakeSeconds = 300,
            timeAsleepSeconds = 2_400,
            caloriesBurned = 50,
            restingHeartRate = 64,
            timeToFallAsleepSeconds = 180,
            feeling = "Normal"
        )

        val built = BandTrendsEngine.buildDailySummaries(
            deviceKey = "band1",
            existingByDay = emptyMap(),
            sleepSessions = listOf(mainSleep, nap),
            workouts = emptyList(),
            stepRecords = emptyList(),
            heartRates = emptyList(),
            zoneId = utc,
            nowMillis = epochMillis(2026, 12, 5)
        )
        val tueDay = LocalDate.of(2026, 12, 2).toEpochDay()
        assertEquals(1, built.size)
        val row = built.single()
        assertEquals(tueDay, row.epochDay)
        assertEquals(29_700, row.sleepDurationSeconds)
        assertEquals(27_900, row.sleepAsleepSeconds)
        assertEquals(530, row.sleepCalories)
        // Primary (longest) session wins for resting HR
        assertEquals(56, row.restingHeartRate)
    }

    @Test
    fun restingHrFallsBackToTenthPercentileLockedHeartRate() {
        val dayMs = epochMillis(2026, 12, 3, 10, 0)
        val hrs = listOf(52, 55, 58, 60, 62, 65, 70, 75, 80, 85).mapIndexed { i, bpm ->
            HeartRateRecord(timestamp = dayMs + i * 60_000L, bpm = bpm, quality = 0)
        } + HeartRateRecord(timestamp = dayMs + 999_000L, bpm = 40, quality = 1) // unlocked ignored

        val built = BandTrendsEngine.buildDailySummaries(
            deviceKey = "band1",
            existingByDay = emptyMap(),
            sleepSessions = emptyList(),
            workouts = emptyList(),
            stepRecords = emptyList(),
            heartRates = hrs,
            zoneId = utc,
            nowMillis = epochMillis(2026, 12, 5)
        )
        val row = built.single()
        assertEquals(55, row.restingHeartRate)
        assertEquals(52, row.minHeartRate)
    }

    @Test
    fun bucketsSummariesIntoSevenDayThirtyDayAndTwelveMonthWindows() {
        val today = LocalDate.of(2026, 12, 5).toEpochDay()
        val summaries = (0..40).map { offset ->
            DailySummaryEntity(
                deviceKey = "band1",
                epochDay = today - offset,
                totalSteps = 5000L + offset * 100L,
                restingHeartRate = 60
            )
        }
        assertEquals(7, BandTrendsEngine.bucketSummaries(summaries, TrendsTimeframe.WEEK_7D, today).size)
        assertEquals(30, BandTrendsEngine.bucketSummaries(summaries, TrendsTimeframe.MONTH_30D, today).size)
        assertEquals(12, BandTrendsEngine.bucketSummaries(summaries, TrendsTimeframe.YEAR_12M, today).size)
    }

    @Test
    fun fastestRunPaceExcludesBikeRidesAndSubOneKmRuns() {
        val today = LocalDate.of(2026, 12, 5).toEpochDay()
        val workouts = listOf(
            BandWorkoutSessionEntity("w1", "band1", "Bike", epochMillis(2026, 12, 1), epochMillis(2026, 12, 1, 13), 3600, distanceMeters = 30_000.0),
            BandWorkoutSessionEntity("w2", "band1", "Run", epochMillis(2026, 12, 2), epochMillis(2026, 12, 2, 12, 3), 180, distanceMeters = 800.0),
            BandWorkoutSessionEntity("w3", "band1", "Run", epochMillis(2026, 12, 3), epochMillis(2026, 12, 3, 12, 25), 1500, distanceMeters = 5_000.0) // 5:00/km
        )
        val report = BandTrendsEngine.buildReport(
            allSummaries = emptyList(),
            allWorkouts = workouts,
            timeframe = TrendsTimeframe.WEEK_7D,
            userSettings = BandUserSettings(distanceMetric = true),
            todayEpochDay = today,
            zoneId = utc
        )
        val pacePr = report.personalRecords.first { it.label == "Fastest Run Pace" }
        assertEquals("5:00 /km", pacePr.valueText)
    }

    @Test
    fun vo2MaxUsesMaxHrOrBirthdayAndReturnsNullWithoutRestingHr() {
        val today = LocalDate.of(2026, 12, 5).toEpochDay()
        val emptyReport = BandTrendsEngine.buildReport(
            allSummaries = emptyList(),
            allWorkouts = emptyList(),
            timeframe = TrendsTimeframe.WEEK_7D,
            userSettings = BandUserSettings(maxHr = 190, birthdayTicks = 0L),
            todayEpochDay = today,
            zoneId = utc
        )
        assertNull(emptyReport.estimates.estimatedVo2Max)

        val withHr = listOf(
            DailySummaryEntity("band1", today, restingHeartRate = 60, sleepAsleepSeconds = 28_800, sleepScore = 88)
        )
        val report = BandTrendsEngine.buildReport(
            allSummaries = withHr,
            allWorkouts = emptyList(),
            timeframe = TrendsTimeframe.WEEK_7D,
            userSettings = BandUserSettings(maxHr = 190, birthdayTicks = 0L),
            todayEpochDay = today,
            zoneId = utc
        )
        // 15.3 * (190 / 60) = 48.45 -> 48
        assertEquals(48, report.estimates.estimatedVo2Max)
        assertNotNull(report.estimates.readinessScore)
        assertTrue(report.estimates.readinessScore!! in 0..100)
    }

    @Test
    fun computesCurrentAndLongestStepGoalStreaks() {
        val today = LocalDate.of(2026, 12, 5).toEpochDay()
        val summaries = listOf(
            // Older 3-day streak
            DailySummaryEntity("band1", today - 10, totalSteps = 10_000),
            DailySummaryEntity("band1", today - 9, totalSteps = 10_500),
            DailySummaryEntity("band1", today - 8, totalSteps = 11_000),
            DailySummaryEntity("band1", today - 7, totalSteps = 2_000),
            // Current 2-day streak (yesterday + today)
            DailySummaryEntity("band1", today - 1, totalSteps = 10_200),
            DailySummaryEntity("band1", today, totalSteps = 10_100)
        )
        val report = BandTrendsEngine.buildReport(
            allSummaries = summaries,
            allWorkouts = emptyList(),
            timeframe = TrendsTimeframe.WEEK_7D,
            userSettings = BandUserSettings(stepGoal = 10_000),
            todayEpochDay = today,
            zoneId = utc
        )
        assertEquals(2, report.currentStepStreak)
        assertEquals(3, report.longestStepStreak)
        assertTrue(report.insights.isNotEmpty())
    }
}
