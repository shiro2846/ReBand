package com.shiro.reband

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.nio.ByteBuffer
import java.nio.ByteOrder

class SensorLogArchiveDiagnosticsTest {
    private val session = BandSleepSessionEntity(
        deviceKey = "band", startTime = 1_700_000_000_000L, endTime = 1_700_000_100_000L,
        durationSeconds = 100, timesWokeUp = 0, timeAwakeSeconds = 10, timeAsleepSeconds = 90,
        caloriesBurned = 10, restingHeartRate = 60, timeToFallAsleepSeconds = 5,
        feeling = "Normal", summarySource = "FIRMWARE_SUMMARY")

    @Test
    fun archiveBoundsMustEncloseEntireSession() {
        fun bounds(start: Long?, end: Long?) = SensorLogParser.ArchiveCoverageReport(
            start, end, null, null, emptyMap(), 0, emptyList())
        assertFalse(bounds(session.startTime + 1, session.endTime).coversSession(session))
        assertFalse(bounds(session.startTime, session.endTime - 1).coversSession(session))
        assertFalse(bounds(session.startTime + 20_000, session.startTime + 20_000).coversSession(session))
        assertFalse(bounds(null, session.endTime).coversSession(session))
        assertTrue(bounds(session.startTime, session.endTime).coversSession(session))
        assertTrue(bounds(session.startTime - 1, session.endTime + 1).coversSession(session))
    }

    @Test
    fun tentativeArchiveHeartRateNeverMasqueradesAsVerifiedRecordedObservation() {
        // Synthetic candidate fixture tests provenance only, not the historical binary contract.
        val timestamp = ByteBuffer.allocate(8).order(ByteOrder.LITTLE_ENDIAN)
            .putLong(133_444_736_000_000_000L).array()
        val raw = byteArrayOf(0, 8) + timestamp + byteArrayOf(0x80.toByte(), 2, 60, 6)

        val result = SensorLogParser.parse(raw, "band")

        assertEquals(1, result.sleepSamples.size)
        assertEquals("LOG_ARCHIVE_CANDIDATE", result.sleepSamples.single().source)
        assertEquals(60, result.sleepSamples.single().heartRateBpm)
        assertEquals(1_700_000_000_000L, result.sleepSamples.single().timestamp)
        assertEquals(null, result.sleepSamples.single().stage)
    }

    @Test
    fun cadenceSpacingRecoversExactTimestampsForMultiSampleSequences() {
        val stream = java.io.ByteArrayOutputStream()
        val t1 = 1_700_000_000_000L
        val t2 = 1_700_000_060_000L // 60 seconds later

        // Sequence 1: 3 HR samples over 60 seconds -> 0s, 20s, 40s
        stream.write(0x00); stream.write(8)
        stream.write(ByteBuffer.allocate(8).order(ByteOrder.LITTLE_ENDIAN).putLong(BandTimeUtil.toFileTimeTicks(t1)).array())

        stream.write(0x80); stream.write(2); stream.write(byteArrayOf(60, 8))
        stream.write(0x80); stream.write(2); stream.write(byteArrayOf(64, 9))
        stream.write(0x80); stream.write(2); stream.write(byteArrayOf(68, 7))

        stream.write(0x0F); stream.write(4)
        stream.write(ByteBuffer.allocate(4).order(ByteOrder.LITTLE_ENDIAN).putInt(42).array())

        // Sequence 2: 1 HR sample
        stream.write(0x00); stream.write(8)
        stream.write(ByteBuffer.allocate(8).order(ByteOrder.LITTLE_ENDIAN).putLong(BandTimeUtil.toFileTimeTicks(t2)).array())

        stream.write(0x80); stream.write(2); stream.write(byteArrayOf(70, 8))

        stream.write(0x0F); stream.write(4)
        stream.write(ByteBuffer.allocate(4).order(ByteOrder.LITTLE_ENDIAN).putInt(43).array())

        val result = SensorLogParser.parse(stream.toByteArray(), "test_device")

        // Crucial test: none of the intra-sequence samples were dropped!
        assertEquals(4, result.sleepSamples.size)
        assertEquals(t1, result.sleepSamples[0].timestamp)
        assertEquals(60, result.sleepSamples[0].heartRateBpm)

        assertEquals(t1 + 20_000L, result.sleepSamples[1].timestamp)
        assertEquals(64, result.sleepSamples[1].heartRateBpm)

        assertEquals(t1 + 40_000L, result.sleepSamples[2].timestamp)
        assertEquals(68, result.sleepSamples[2].heartRateBpm)

        assertEquals(t2, result.sleepSamples[3].timestamp)
        assertEquals(70, result.sleepSamples[3].heartRateBpm)

        // Raw observations table preservation
        assertEquals(4, result.rawObservations.size)
        assertEquals(42L, result.rawObservations[0].sequenceId)
        assertEquals(0, result.rawObservations[0].sampleIndexInSequence)
        assertEquals(42L, result.rawObservations[1].sequenceId)
        assertEquals(1, result.rawObservations[1].sampleIndexInSequence)
        assertEquals(42L, result.rawObservations[2].sequenceId)
        assertEquals(2, result.rawObservations[2].sampleIndexInSequence)
        assertEquals(43L, result.rawObservations[3].sequenceId)
        assertEquals(0, result.rawObservations[3].sampleIndexInSequence)
    }

    @Test
    fun multiStreamObservationsPreserveAttributesWithoutDropping() {
        val stream = java.io.ByteArrayOutputStream()
        val t = 1_700_000_000_000L

        // Sequence header
        stream.write(0x00); stream.write(8)
        stream.write(ByteBuffer.allocate(8).order(ByteOrder.LITTLE_ENDIAN).putLong(BandTimeUtil.toFileTimeTicks(t)).array())

        // HR (0x80)
        stream.write(0x80); stream.write(2); stream.write(byteArrayOf(62, 9))

        // Steps (0x82): Two snapshots -> verify delta calculation
        stream.write(0x82); stream.write(4)
        stream.write(ByteBuffer.allocate(4).order(ByteOrder.LITTLE_ENDIAN).putInt(1050).array())
        stream.write(0x82); stream.write(4)
        stream.write(ByteBuffer.allocate(4).order(ByteOrder.LITTLE_ENDIAN).putInt(1075).array())

        // Skin Temp (0x42): 3450 raw -> 34.5 degC
        stream.write(0x42); stream.write(2)
        stream.write(ByteBuffer.allocate(2).order(ByteOrder.LITTLE_ENDIAN).putShort(3450.toShort()).array())

        // Sensor / GSR (0x68): val1=0, gsr=250000 ohms
        val gsrBuf = ByteBuffer.allocate(8).order(ByteOrder.LITTLE_ENDIAN).putInt(0).putInt(250000).array()
        stream.write(0x68); stream.write(8); stream.write(gsrBuf)

        // Sleep (0x99): sleepType=1, segmentType=2
        val sleepBuf = ByteBuffer.allocate(4).order(ByteOrder.LITTLE_ENDIAN).putShort(1.toShort()).putShort(2.toShort()).array()
        stream.write(0x99); stream.write(4); stream.write(sleepBuf)

        // WorkoutMarker (0xD0): Action=1 (Start), Activity=21 (Sleeping)
        stream.write(0xD0); stream.write(2); stream.write(byteArrayOf(1, 21))

        // SequenceId (0x0F): 99
        stream.write(0x0F); stream.write(4)
        stream.write(ByteBuffer.allocate(4).order(ByteOrder.LITTLE_ENDIAN).putInt(99).array())

        val result = SensorLogParser.parse(stream.toByteArray(), "test_device")

        assertEquals(7, result.rawObservations.size)

        val hrObs = result.rawObservations.first { it.streamTag == 0x80 }
        assertEquals(62, hrObs.heartRateBpm)
        assertEquals(9, hrObs.hrAccuracy)

        val stepObs = result.rawObservations.filter { it.streamTag == 0x82 }
        assertEquals(2, stepObs.size)
        assertEquals(1050L, stepObs[0].stepCount)
        assertEquals(0, stepObs[0].stepDelta)
        assertEquals(1075L, stepObs[1].stepCount)
        assertEquals(25, stepObs[1].stepDelta)

        val tempObs = result.rawObservations.first { it.streamTag == 0x42 }
        assertEquals(34.5, tempObs.skinTempCelsius ?: 0.0, 0.01)

        val gsrObs = result.rawObservations.first { it.streamTag == 0x68 }
        assertEquals(250000L, gsrObs.gsrOhms)

        val sleepObs = result.rawObservations.first { it.streamTag == 0x99 }
        assertEquals(1, sleepObs.sleepType)
        assertEquals(2, sleepObs.segmentType)

        val markerObs = result.rawObservations.first { it.streamTag == 0xD0 }
        assertEquals(1, markerObs.markerAction)
        assertEquals(21, markerObs.markerActivity)
    }
}
