package com.shiro.reband

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.nio.ByteBuffer
import java.nio.ByteOrder

class SleepRawLogBoundaryTest {
    private val end = 1_700_028_800_123L
    private val summaryPayload = syntheticSleepSummaryPayload(efficiency = 89, end = end, feeling = 2)

    @Test fun archiveSummaryRequiresExactlyTheKnownPayloadLength() {
        for (payload in listOf(summaryPayload.copyOf(53), summaryPayload + byteArrayOf(0))) {
            val result = SensorLogParser.parse(byteArrayOf(0xD5.toByte(), payload.size.toByte()) + payload, "band")
            assertTrue("Only the exact v7 layout may become a session", result.sleepSessions.isEmpty())
            assertEquals(1, result.candidateSleepRecords.size)
        }
    }

    @Test fun conflictingRecordsRemainAvailableForSourceAwarePersistence() {
        val changed = summaryPayload.copyOf().also { it[34] = 80 }
        val bytes = byteArrayOf(0xD5.toByte(), 54) + summaryPayload + byteArrayOf(0xD5.toByte(), 54) + changed
        val result = SensorLogParser.parse(bytes, "band")
        assertEquals(listOf(89, 80), result.sleepSessions.map { it.nativeEfficiency })
    }
    @Test
    fun rawTagDoesNotMasqueradeAsValidatedPersistedSleepSummary() {
        // Unverified version-1 synthetic payload must not create a fabricated sleep session
        val payload = ByteBuffer.allocate(54).order(ByteOrder.LITTLE_ENDIAN).apply {
            putLong(134_370_720_000_000_000L)
            putShort(1)
            putInt(28_800)
            putInt(2)
            putInt(1_800)
            putInt(27_000)
            putInt(350)
            putInt(58)
            putInt(94)
            putLong(134_371_008_000_000_000L)
            putInt(600)
            putInt(0)
        }.array()
        val result = SensorLogParser.parse(byteArrayOf(0xD5.toByte(), 54) + payload, "band")

        assertTrue("an unvalidated raw tag must not create a fabricated sleep session", result.sleepSessions.isEmpty())
    }

    @Test
    fun verifiedV7RawSleepSummaryDecodesSuccessfully() {
        val result = SensorLogParser.parse(byteArrayOf(0xD5.toByte(), 54) + summaryPayload, "band")

        val session = result.sleepSessions.single()
        assertEquals(end - 28_800_000L, session.startTime)
        assertEquals(end, session.endTime)
        assertEquals(28_800L, session.durationSeconds)
        assertEquals(25_920L, session.timeAsleepSeconds)
        assertEquals(2_880L, session.timeAwakeSeconds)
        assertEquals(2L, session.timesWokeUp)
        assertEquals(58L, session.restingHeartRate)
        assertEquals(89, session.nativeEfficiency)
        assertEquals("Content", session.feeling)
        assertEquals("ARCHIVE_SUMMARY_V7", session.summarySource)
        assertTrue(isVerifiedSleepSession(session))
    }

}
