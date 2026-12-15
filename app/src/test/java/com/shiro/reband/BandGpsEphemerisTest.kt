package com.shiro.reband

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class BandGpsEphemerisTest {

    @Test
    fun parses16ByteFileTimeValidityDatesAndComputesStatus() {
        val now = 1_765_000_000_000L
        val validStart = now - 86_400_000L
        val validEnd = now + 5L * 86_400_000L
        val raw = int64le(BandTimeUtil.toFileTimeTicks(validStart)) +
            int64le(BandTimeUtil.toFileTimeTicks(validEnd))

        val parsed = BandGpsEphemerisManager.parseValidityDates(raw)
        assertNotNull(parsed)
        assertEquals(GpsEphemerisState.VALID, parsed!!.stateAt(now))

        // Expiring soon (< 24h)
        assertEquals(GpsEphemerisState.EXPIRING_SOON, parsed.stateAt(validEnd - 6L * 3_600_000L))

        // Expired
        assertEquals(GpsEphemerisState.EXPIRED, parsed.stateAt(validEnd + 1_000L))

        // All-zero raw bytes -> missing/null
        assertNull(BandGpsEphemerisManager.parseValidityDates(ByteArray(16)))
        assertNull(BandGpsEphemerisManager.parseValidityDates(ByteArray(8)))
    }

    @Test
    fun validatesBinaryEphemerisPayloadAndRejectsHtmlOrOversized() {
        assertFalse(BandGpsEphemerisManager.validateEphemerisPayload(ByteArray(10)).isSuccess)
        assertFalse(BandGpsEphemerisManager.validateEphemerisPayload("<!DOCTYPE html><html>404</html>".toByteArray()).isSuccess)
        assertFalse(BandGpsEphemerisManager.validateEphemerisPayload(ByteArray(300 * 1024) { 1 }).isSuccess)

        val validBinary = ByteArray(4096) { (it % 251).toByte() }
        assertTrue(BandGpsEphemerisManager.validateEphemerisPayload(validBinary).isSuccess)
    }

    @Test
    fun extractsPackedEphemerisFromUncompressedCabAndWrapsForBand2() {
        val eePayload = ByteArray(512) { ((it * 7) and 0xFF).toByte() }
        eePayload[0] = 0x11
        eePayload[1] = 0x11
        eePayload[6] = 0x07 // 2026
        eePayload[7] = 0xEA.toByte()
        eePayload[8] = 12   // Dec
        eePayload[9] = 5    // 05

        // Build minimal uncompressed MSCF CAB with 1 folder, 1 file ("packedephemeris.ee"), 1 CFDATA block
        val nameBytes = "packedephemeris.ee\u0000".toByteArray(Charsets.US_ASCII)
        val coffFiles = 36 + 8
        val coffCabStart = coffFiles + 16 + nameBytes.size
        val cabSize = coffCabStart + 8 + eePayload.size
        val cab = ByteArray(cabSize)
        val bb = java.nio.ByteBuffer.wrap(cab).order(java.nio.ByteOrder.LITTLE_ENDIAN)
        bb.put("MSCF".toByteArray(Charsets.US_ASCII))
        bb.putInt(0)
        bb.putInt(cabSize)
        bb.putInt(0)
        bb.putInt(coffFiles)
        bb.putInt(0)
        bb.put(3) // verMin
        bb.put(1) // verMaj
        bb.putShort(1) // cFolders
        bb.putShort(1) // cFiles
        bb.putShort(0) // flags
        bb.putShort(0) // setID
        bb.putShort(0) // iCabinet
        // CFFOLDER 0
        bb.putInt(coffCabStart)
        bb.putShort(1) // cCFData
        bb.putShort(0) // typeCompress = NONE
        // CFFILE 0
        bb.putInt(eePayload.size)
        bb.putInt(0) // uoffFolderStart
        bb.putShort(0) // iFolder
        bb.putShort(0) // date
        bb.putShort(0) // time
        bb.putShort(0) // attribs
        bb.put(nameBytes)
        // CFDATA 0
        bb.putInt(0) // csum
        bb.putShort(eePayload.size.toShort())
        bb.putShort(eePayload.size.toShort())
        bb.put(eePayload)

        val result = BandGpsEphemerisManager.validateEphemerisPayload(cab).getOrThrow()
        assertEquals(0x190 + eePayload.size, result.size)
        // [0x000..0x17F] matches eePayload[0..383]
        assertTrue(result.copyOfRange(0, 0x180).contentEquals(eePayload.copyOfRange(0, 0x180)))
        // [0x180..0x18F] parses as valid Dec 2026 FILETIME range
        val validity = BandGpsEphemerisManager.parseValidityDates(result.copyOfRange(0x180, 0x190))
        assertNotNull(validity)
        // [0x190..] matches full eePayload
        assertTrue(result.copyOfRange(0x190, result.size).contentEquals(eePayload))
    }

    @Test
    fun buildGarnerRinexUrlsFormatsTodayAndYesterdayUtc() {
        val dt = java.time.ZonedDateTime.of(2026, 12, 14, 18, 0, 0, 0, java.time.ZoneOffset.UTC)
        val urls = BandGpsEphemerisManager.buildGarnerRinexUrls(dt)
        assertEquals(
            listOf(
                "https://garner.ucsd.edu/pub/rinex/2026/348/auto3480.26n.Z",
                "https://garner.ucsd.edu/pub/rinex/2026/347/auto3470.26n.Z"
            ),
            urls
        )
    }

    @Test
    fun fetchAutoEphemerisOnStockFirmwareRequiresCustomUrl() {
        val res = BandGpsEphemerisManager.fetchAutoEphemeris(
            settings = GpsEphemerisSettings(sourceUrl = "", useCustomUrl = false),
            firmwareVersion = "2.0.5202.0"
        )
        assertTrue(res.isFailure)
        assertTrue(res.exceptionOrNull()!!.message!!.contains("Stock firmware requires"))
    }

    @Test
    fun backgroundPollIntervalDefaultsAndParsesIds() {
        assertEquals(BackgroundPollInterval.EVERY_2_MIN, BackgroundPollInterval.fromId(null))
        assertEquals(BackgroundPollInterval.OFF, BackgroundPollInterval.fromId("off"))
        assertEquals(BackgroundPollInterval.EVERY_15_MIN, BackgroundPollInterval.fromId("15m"))
    }

    @Test
    fun onWristAutoSleepVersionGateAndPacketRoundTrip() {
        assertEquals(false, BandMeTileCustom.supportsOnWristAutoSleep("2.0.5202.0"))
        assertEquals(false, BandMeTileCustom.supportsOnWristAutoSleep("2.0.5202.17"))
        assertEquals(true, BandMeTileCustom.supportsOnWristAutoSleep("2.0.5202.18"))
        val pkt = BandMeTileCustom.buildSetAutoSleepPacket(
            enabled = true,
            allowDaytime = true,
            startEpochs = 20,
            stopEpochs = 6,
            action = 0
        )
        assertEquals(24, pkt.size)
        val status = BandMeTileCustom.unpackAutoSleepStatus(pkt.copyOfRange(8, 24))
        assertNotNull(status)
        assertEquals(true, status!!.enabled)
        assertEquals(true, status.allowDaytime)
        assertEquals(20, status.startEpochs)
        assertEquals(6, status.stopEpochs)
    }
}
