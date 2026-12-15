package com.shiro.reband

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class BandHealthEngineTest {

    @Test
    fun bmiAndCategoryComputeAccurately() {
        val bmi = BandHealthEngine.computeBmi(weightKg = 70.0, heightCm = 175)
        assertEquals(22.86, bmi, 0.05)
        assertEquals("Healthy", BandHealthEngine.bmiCategory(bmi))
        assertEquals("Underweight", BandHealthEngine.bmiCategory(17.2))
        assertEquals("Overweight", BandHealthEngine.bmiCategory(27.5))
        assertEquals("Obese", BandHealthEngine.bmiCategory(32.0))
    }

    @Test
    fun summarizeWeightComputesDeltaAndGoalDistance() {
        val entries = listOf(
            WeightEntryEntity(id = 2, timestamp = 2000L, weightKg = 74.5),
            WeightEntryEntity(id = 1, timestamp = 1000L, weightKg = 75.5)
        )
        val summary = BandHealthEngine.summarizeWeight(
            entriesDesc = entries,
            profileWeightKg = 76.0,
            heightCm = 180,
            targetWeightKg = 72.0
        )
        assertEquals(74.5, summary.currentKg, 0.01)
        assertEquals(-1.0, summary.deltaKg ?: 0.0, 0.01)
        assertEquals(2.5, summary.toGoalKg ?: 0.0, 0.01)
    }

    @Test
    fun skinTempBaselineComputesAverageAndDelta() {
        val records = listOf(
            SkinTempRecord(timestamp = 1L, tempCelsius = 33.0f),
            SkinTempRecord(timestamp = 2L, tempCelsius = 33.4f),
            SkinTempRecord(timestamp = 3L, tempCelsius = 33.2f)
        )
        val baseline = BandHealthEngine.computeSkinTempBaseline(33.7, records)
        assertNotNull(baseline)
        assertEquals(33.2, baseline!!.baselineCelsius, 0.01)
        assertEquals(0.5, baseline.deltaCelsius, 0.01)
        assertNull(BandHealthEngine.computeSkinTempBaseline(33.7, records.take(1)))
    }

    @Test
    fun uvAndGsrGuidanceReturnHumanReadableAdvice() {
        assertEquals("High", BandHealthEngine.describeUvExposure(3).title)
        assertTrue(BandHealthEngine.describeUvExposure(4).advice.contains("shade"))
        assertEquals("Calm", BandHealthEngine.describeGsrState(620L).stateLabel)
        assertEquals("Balanced", BandHealthEngine.describeGsrState(300L).stateLabel)
        assertEquals("Elevated", BandHealthEngine.describeGsrState(90L).stateLabel)
    }
}
