package com.shiro.reband

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class BandSensorToolsTest {

    @Test
    fun skinTempDeviationClassification() {
        assertTrue(BandHealthEngine.describeSkinTempDeviation(0.1).startsWith("Normal"))
        assertTrue(BandHealthEngine.describeSkinTempDeviation(0.6).startsWith("Slightly warm"))
        assertTrue(BandHealthEngine.describeSkinTempDeviation(1.2).startsWith("Elevated"))
        assertTrue(BandHealthEngine.describeSkinTempDeviation(-1.3).startsWith("Cooler"))
    }

    @Test
    fun stressSnapshotCombinesGsrAndHr() {
        val (calmScore, calmLabel) = BandHealthEngine.computeStressSnapshot(resistanceKohm = 650, hrBpm = 58)
        assertEquals("Calm", calmLabel)
        assertTrue("Expected < 35, got $calmScore", calmScore < 35)

        val (highScore, highLabel) = BandHealthEngine.computeStressSnapshot(resistanceKohm = 80, hrBpm = 104)
        assertEquals("High", highLabel)
        assertTrue("Expected >= 80, got $highScore", highScore >= 80)
    }

    @Test
    fun sunscreenReminderUsesElapsedTimeAndCapsAtTwoHours() {
        assertEquals(90, BandHealthEngine.reapplyInMinutes(30, 120))
        assertEquals(120, BandHealthEngine.reapplyInMinutes(0, 200))
        assertEquals(0, BandHealthEngine.reapplyInMinutes(90, 60))
        assertEquals(5, BandHealthEngine.reapplyInMinutes(10, 15))
    }

    @Test
    fun onlyEnvoyHasBarometer() {
        assertEquals(listOf(BandClass.ENVOY), BandClass.entries.filter { it.hasBarometer })
    }

    @Test
    fun calmComparisonRequiresFreshContactAndPairedPulse() {
        val samples = listOf(GsrReading(125, 1000), GsrReading(500, 46000))
        val pulse = listOf(HeartRateReading(110, 0, 2000))
        assertEquals(28 to 70, BandHealthEngine.calmScores(1000, samples, pulse))
        assertEquals(10 to 80, BandHealthEngine.calmScores(1000, samples, pulse + HeartRateReading(58, 0, 47000)))
        assertNull(BandHealthEngine.calmScores(1001, samples, pulse))
        assertNull(BandHealthEngine.calmScores(1000, samples.take(1), pulse))
    }

    @Test
    fun alertsIgnoreOldSamplesShortIntervalsAndRepeatDrops() {
        val now = 20_000_000L
        val latest = BarometerSampleEntry(now, 1000.0)
        fun alert(age: Long, change: Double, last: Long = 0) = BandHealthEngine.shouldAlertPressure(
            listOf(latest, BarometerSampleEntry(now - age, 1000.0 + change)), last)
        assertTrue(alert(900_000, 3.0))
        assertTrue(!alert(900_000, 2.9))
        assertTrue(!alert(5000, 4.0))
        assertTrue(!alert(10_800_001, 5.0))
        assertTrue(!alert(900_000, 5.0, now - 300_000))
        assertNull(BandHealthEngine.analyzeBarometerTrend(listOf(now to 1000.0, 1L to 1004.0)))
    }

    @Test
    fun barometerTrendAndRelativeAltitude() {
        val now = 1_700_000_000_000L
        val fallingFast = BandHealthEngine.analyzeBarometerTrend(
            listOf(now to 1005.0, now - 7_200_000L to 1009.5)
        )
        assertNotNull(fallingFast)
        assertEquals("Falling fast", fallingFast!!.label)
        assertEquals(-4.5, fallingFast.deltaHpa, 1e-6)

        // ~12 hPa drop ≈ +100 m elevation gain near sea level
        val climbMeters = BandHealthEngine.computeRelativeAltitudeMeters(1001.25, 1013.25)
        assertTrue("Expected ~100 m climb, got $climbMeters", climbMeters in 90.0..112.0)
    }
}
