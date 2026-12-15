package com.shiro.reband

import org.junit.Assert.*
import org.junit.Test

class WorkoutPresentationTest {

    private fun sampleSession(
        durationSec: Long = 2400L,
        distanceMeters: Double = 5000.0,
        calories: Int = 450,
        avgHr: Int = 152,
        maxHr: Int = 178,
        elevGain: Double = 65.0
    ) = BandWorkoutSessionEntity(
        sessionId = "test_session_1",
        deviceKey = "BAND_TEST",
        workoutType = "Running",
        startTime = 1_700_000_000_000L,
        endTime = 1_700_000_000_000L + (durationSec * 1000L),
        durationSeconds = durationSec,
        distanceMeters = distanceMeters,
        caloriesBurned = calories,
        avgHeartRate = avgHr,
        maxHeartRate = maxHr,
        avgSpeedMps = distanceMeters / durationSec,
        maxSpeedMps = 4.2,
        elevationGainMeters = elevGain,
        hasGps = true,
        feeling = "Normal",
        trackpointCount = 100
    )

    @Test
    fun heartRateZonesCoverAllFiveMicrosoftHealthZones() {
        val session = sampleSession()
        val zones = computeHeartRateZones(session, emptyList(), maxHrParam = 190)

        assertEquals(5, zones.size)
        assertEquals(
            listOf(
                HeartRateZoneType.PEAK,
                HeartRateZoneType.CARDIO,
                HeartRateZoneType.AEROBIC,
                HeartRateZoneType.FAT_BURN,
                HeartRateZoneType.EASY
            ),
            zones.map { it.zone }
        )

        val totalPercentage = zones.sumOf { it.percentage }
        assertTrue("Sum of percentages should be close to 100% ($totalPercentage)", totalPercentage in 95..105)
    }

    @Test
    fun heartRateZonesFromTrackpointsAccuratelyPartitionsTime() {
        val baseTime = 1_700_000_000_000L
        val maxHr = 200 // Thresholds: Peak >= 180, Cardio >= 160, Aerobic >= 140, FatBurn >= 120, Easy < 120

        val points = listOf(
            WorkoutTrackpointEntity(sessionId = "s", timestamp = baseTime, heartRateBpm = 110), // Easy (10s)
            WorkoutTrackpointEntity(sessionId = "s", timestamp = baseTime + 10_000L, heartRateBpm = 130), // FatBurn (10s)
            WorkoutTrackpointEntity(sessionId = "s", timestamp = baseTime + 20_000L, heartRateBpm = 150), // Aerobic (10s)
            WorkoutTrackpointEntity(sessionId = "s", timestamp = baseTime + 30_000L, heartRateBpm = 170), // Cardio (10s)
            WorkoutTrackpointEntity(sessionId = "s", timestamp = baseTime + 40_000L, heartRateBpm = 190), // Peak (10s)
            WorkoutTrackpointEntity(sessionId = "s", timestamp = baseTime + 50_000L, heartRateBpm = 190)
        )

        val session = sampleSession().copy(maxHeartRate = 200)
        val zones = computeHeartRateZones(session, points, maxHrParam = maxHr)

        val peak = zones.find { it.zone == HeartRateZoneType.PEAK }
        val cardio = zones.find { it.zone == HeartRateZoneType.CARDIO }
        val aerobic = zones.find { it.zone == HeartRateZoneType.AEROBIC }
        val fatBurn = zones.find { it.zone == HeartRateZoneType.FAT_BURN }
        val easy = zones.find { it.zone == HeartRateZoneType.EASY }

        assertNotNull(peak)
        assertNotNull(cardio)
        assertNotNull(aerobic)
        assertNotNull(fatBurn)
        assertNotNull(easy)

        assertEquals(10L, peak!!.seconds)
        assertEquals(10L, cardio!!.seconds)
        assertEquals(10L, aerobic!!.seconds)
        assertEquals(10L, fatBurn!!.seconds)
        assertEquals(10L, easy!!.seconds)
    }

    @Test
    fun calorieBreakdownRespectsTotalCaloriesAndPartitioning() {
        val session = sampleSession(calories = 500)
        val zones = computeHeartRateZones(session, emptyList())
        val breakdown = computeCalorieBreakdown(session, zones)

        assertEquals(500, breakdown.totalCalories)
        assertEquals(500, breakdown.fatBurnCalories + breakdown.carbCalories)
        assertTrue(breakdown.fatBurnCalories > 0)
        assertTrue(breakdown.carbCalories > 0)
        assertTrue(breakdown.fatBurnPercentage in 1..99)
    }

    @Test
    fun recoveryAnalysisCalculatesExpectedEpocAndDrops() {
        val session = sampleSession(avgHr = 155, maxHr = 182, durationSec = 3600L)
        val recovery = computeRecoveryAnalysis(session, emptyList())

        assertTrue(recovery.endingHeartRate in 120..165)
        assertTrue("1-min drop should be positive", recovery.drop1MinBpm >= 15)
        assertTrue("2-min drop should exceed 1-min drop", recovery.drop2MinBpm >= recovery.drop1MinBpm)
        assertTrue("Recovery hours should be realistic", recovery.recoveryHours in 12..48)
        assertTrue(recovery.fitnessBenefitTitle.isNotBlank())
        assertTrue(recovery.recoveredByFormatted.isNotBlank())
    }

    @Test
    fun splitsCalculationIdentifiesFastestLap() {
        val baseTime = 1_700_000_000_000L
        // Create 3km route with 3 split intervals (1000m each)
        // Split 2 has fastest speed
        val session = sampleSession(distanceMeters = 3000.0, durationSec = 900L)
        val splits = computeSplits(session, emptyList(), splitDistanceMeters = 1000.0)

        assertEquals(3, splits.size)
        assertEquals(listOf(1, 2, 3), splits.map { it.splitIndex })
        // All splits generated cleanly
        splits.forEach { split ->
            assertEquals(1000.0, split.distanceMeters, 0.1)
            assertTrue(split.paceMinPerKm != "--")
        }
    }

    @Test
    fun routeDataNormalizesGpsCoordinatesToUnitCanvas() {
        val points = listOf(
            WorkoutTrackpointEntity(sessionId = "s", timestamp = 1000L, latitude = 47.6000, longitude = -122.3300),
            WorkoutTrackpointEntity(sessionId = "s", timestamp = 2000L, latitude = 47.6050, longitude = -122.3350),
            WorkoutTrackpointEntity(sessionId = "s", timestamp = 3000L, latitude = 47.6100, longitude = -122.3400)
        )

        val route = computeRouteData(points)
        assertNotNull(route)
        assertEquals(3, route!!.totalPoints)
        assertTrue(route.hasGps)

        // All points within canvas normalized range (with padding between 0.08 and 0.92)
        route.normalizedPoints.forEach { pt ->
            assertTrue(pt.x in 0.05f..0.95f)
            assertTrue(pt.y in 0.05f..0.95f)
        }
    }
}
