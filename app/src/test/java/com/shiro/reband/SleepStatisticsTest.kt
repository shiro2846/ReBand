package com.shiro.reband

import org.junit.Assert.*
import org.junit.Test
import java.nio.ByteBuffer
import java.nio.ByteOrder

class SleepStatisticsTest {
    @Test fun commandRejectsAnUndecodableSummaryInsteadOfReportingNoSession() {
        assertThrows(IllegalArgumentException::class.java) {
            BandCommands.PersistedStatisticsGetSleep.responseParser(payload(asleep = 30_000))
        }
        assertThrows(IllegalArgumentException::class.java) {
            BandCommands.PersistedStatisticsGetSleep.responseParser(ByteArray(53))
        }
        assertNull(BandCommands.PersistedStatisticsGetSleep.responseParser(ByteArray(54)))
    }
    @Test fun completedSessionUsesMillisecondsAndEndTimeNotQueryTimestamp() {
        val end = 1_700_028_800_123L
        val durationMillis = 28_800_456
        val first = syntheticSleepSummaryPayload(end = end, durationMillis = durationMillis)
        val second = first.copyOf().also {
            ByteBuffer.wrap(it).order(ByteOrder.LITTLE_ENDIAN).putLong(BandTimeUtil.toFileTimeTicks(end + 120_000))
        }
        val stats = requireNotNull(parseSleepStatistics(first))
        assertEquals(end, stats.endTime)
        assertEquals(end - durationMillis, stats.timestamp)
        assertEquals(durationMillis / 1000L, stats.durationSeconds)
        assertEquals(25_920L, stats.timeAsleepSeconds)
        assertEquals(2_880L, stats.timeAwakeSeconds)
        assertEquals(600L, stats.timeToFallAsleepSeconds)
        assertEquals(2L, stats.timesWokeUp)
        assertEquals(83, stats.sleepEfficiency)
        assertEquals(58L, stats.restingHeartRate)
        assertEquals(stats, parseSleepStatistics(second))
    }

    @Test fun parsesFirmwareFieldsWithoutInventingStagesOrHeartRateExtrema() {
        val stats = requireNotNull(parseSleepStatistics(payload()))
        assertTrue(stats.hasData)
        assertEquals(1_700_000_000_000L, stats.timestamp)
        assertEquals(1_700_028_800_000L, stats.endTime)
        assertEquals(83, stats.sleepEfficiency)
        assertEquals(0L, stats.restfulSleepSeconds)
        assertEquals(0L, stats.restlessSleepSeconds)
        assertEquals(0, stats.lowestHeartRate)
        assertEquals(0, stats.peakHeartRate)
    }

    @Test fun persistenceKeepsFirmwareEfficiencyAndDoesNotInventMissingMetrics() {
        val entity = BandSleepSessionEntity.from("band", requireNotNull(parseSleepStatistics(payload())))
        assertEquals(83, entity.sleepEfficiency)
        assertEquals(83, entity.nativeEfficiency)
        assertEquals("FIRMWARE_SUMMARY", entity.summarySource)
        assertEquals(0L, entity.restfulSleepSeconds)
        assertEquals(0L, entity.restlessSleepSeconds)
        assertEquals(0, entity.lowestHeartRate)
        assertEquals(0, entity.peakHeartRate)
    }

    @Test fun firmwareZeroEfficiencyIsPreserved() {
        val stats = requireNotNull(parseSleepStatistics(payload(efficiency = 0)))
        assertEquals(0, stats.sleepEfficiency)
        assertEquals(0, BandSleepSessionEntity.from("band", stats).sleepEfficiency)
    }

    @Test fun invalidEfficiencyFallsBackToClampedRatio() {
        val stats = requireNotNull(parseSleepStatistics(payload(efficiency = 101)))
        assertNull(stats.nativeEfficiency)
        assertEquals(90, stats.sleepEfficiency)
        assertEquals(90, BandSleepSessionEntity.from("band", stats).sleepEfficiency)
        assertEquals(100, stats.copy(timeAsleepSeconds = Long.MAX_VALUE, nativeEfficiency = -1).sleepEfficiency)
        assertEquals(0, stats.copy(timeAsleepSeconds = -1, nativeEfficiency = -1).sleepEfficiency)
    }

    @Test fun rejectsAbsentOrInconsistentCompletedSessions() {
        assertNull(parseSleepStatistics(ByteArray(53)))
        assertNull(parseSleepStatistics(ByteArray(54)))
        assertNull(parseSleepStatistics(payload(end = 0)))
        assertNull(parseSleepStatistics(payload(end = 1L)))
        assertNull(parseSleepStatistics(payload(asleep = 30_000)))
        assertNull(parseSleepStatistics(payload(duration = 0)))
        assertNull(parseSleepStatistics(payload(end = 1_000L)))
    }

    @Test fun positiveTimestampAloneDoesNotMakeSummaryValid() {
        val stats = requireNotNull(parseSleepStatistics(payload()))
        assertFalse(stats.copy(endTime = 0).hasData)
        assertFalse(stats.copy(endTime = stats.timestamp).hasData)
        assertFalse(stats.copy(timeAwakeSeconds = 30_000).hasData)
        assertFalse(stats.copy(timeToFallAsleepSeconds = 30_000).hasData)
    }

    private fun payload(efficiency: Int = 83, end: Long = 1_700_028_800_000L, duration: Int = 28_800, asleep: Int = 25_920) =
        syntheticSleepSummaryPayload(efficiency, end, duration * 1000, asleep)
}

internal fun syntheticSleepSummaryPayload(
    efficiency: Int = 83,
    end: Long = 1_700_028_800_000L,
    durationMillis: Int = 28_800_000,
    asleep: Int = 25_920,
    feeling: Int = 0
): ByteArray = ByteBuffer.allocate(54).order(ByteOrder.LITTLE_ENDIAN).apply {
    putLong(BandTimeUtil.toFileTimeTicks(end + 60_000))
    putShort(7)
    putInt(durationMillis)
    putInt(2)
    putInt(2_880_000)
    putInt(asleep * 1000)
    putInt(400)
    putInt(58)
    putInt(efficiency)
    putLong(if (end == 0L) 0 else BandTimeUtil.toFileTimeTicks(end))
    putInt(600_000)
    putInt(feeling)
}.array()
