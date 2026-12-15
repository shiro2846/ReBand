package com.shiro.reband

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class BandActivityMetricsTest {

    @Test
    fun testRunMetricsEncodeDecodeBand2AndBand1() {
        val envoyBytes = BandActivityMetricsCodec.encodeRunMetrics(BandRunDisplayMetric.DEFAULT_BAND2, BandClass.ENVOY)
        assertEquals(14, envoyBytes.size)
        assertEquals(BandRunDisplayMetric.DEFAULT_BAND2, BandActivityMetricsCodec.decodeRunMetrics(envoyBytes, BandClass.ENVOY))

        val cargoBytes = BandActivityMetricsCodec.encodeRunMetrics(BandRunDisplayMetric.DEFAULT_BAND1, BandClass.CARGO)
        assertEquals(10, cargoBytes.size)
        assertEquals(BandRunDisplayMetric.DEFAULT_BAND1, BandActivityMetricsCodec.decodeRunMetrics(cargoBytes, BandClass.CARGO))
    }

    @Test
    fun testBikeMetricsEncodeDecodeAndDuplicateGuard() {
        val envoyBytes = BandActivityMetricsCodec.encodeBikeMetrics(BandBikeDisplayMetric.DEFAULT_BAND2, BandClass.ENVOY)
        assertEquals(14, envoyBytes.size)
        assertEquals(BandBikeDisplayMetric.DEFAULT_BAND2, BandActivityMetricsCodec.decodeBikeMetrics(envoyBytes, BandClass.ENVOY))

        val cargoBytes = BandActivityMetricsCodec.encodeBikeMetrics(BandBikeDisplayMetric.DEFAULT_BAND1, BandClass.CARGO)
        assertEquals(12, cargoBytes.size)
        assertEquals(BandBikeDisplayMetric.DEFAULT_BAND1, BandActivityMetricsCodec.decodeBikeMetrics(cargoBytes, BandClass.CARGO))

        assertThrows(IllegalArgumentException::class.java) {
            BandActivityMetricsCodec.encodeBikeMetrics(
                listOf(
                    BandBikeDisplayMetric.DURATION,
                    BandBikeDisplayMetric.DURATION,
                    BandBikeDisplayMetric.SPEED,
                    BandBikeDisplayMetric.DISTANCE,
                    BandBikeDisplayMetric.CALORIES,
                    BandBikeDisplayMetric.HEART_RATE,
                    BandBikeDisplayMetric.NONE
                ),
                BandClass.ENVOY
            )
        }
    }

    @Test
    fun testBikeSplitMultiplierEncodeDecode() {
        val raw = BandActivityMetricsCodec.encodeBikeSplitMultiplier(10)
        assertEquals(4, raw.size)
        assertEquals(10, BandActivityMetricsCodec.decodeBikeSplitMultiplier(raw))
    }

    @Test
    fun testVo2MaxEstimateForRunAndNonRun() {
        val run = BandWorkoutSessionEntity(
            sessionId = "run-1",
            deviceKey = "dev1",
            workoutType = "Run",
            startTime = 1_700_000_000_000L,
            endTime = 1_700_000_000_000L + 1800_000L, // 30 min
            durationSeconds = 1800L,
            distanceMeters = 5000.0, // 6:00/km
            caloriesBurned = 320,
            avgHeartRate = 155,
            maxHeartRate = 172
        )
        val est = estimateWorkoutVo2Max(run, ageYears = 30, restingHr = 60)
        assertNotNull(est)
        assertTrue("Expected VO2 Max in 35..65, got ${est!!.vo2Max}", est.vo2Max in 35..65)

        val bike = run.copy(sessionId = "bike-1", workoutType = "Bike")
        assertNull(estimateWorkoutVo2Max(bike))
    }
}
