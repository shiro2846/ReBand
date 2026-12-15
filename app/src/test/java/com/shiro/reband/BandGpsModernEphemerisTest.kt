package com.shiro.reband

import org.junit.Assert.*
import org.junit.Test
import java.nio.ByteBuffer
import java.nio.ByteOrder

class BandGpsModernEphemerisTest {

    private val sampleRinex2 = """
        |     2.11           N: GPS NAV DATA                         RINEX VERSION / TYPE
        |                                                            END OF HEADER
        | 1 26 12  8 16  0  0.0-1.123456789012D-04-2.345678901234D-12 0.000000000000D+00
        |    1.240000000000D+02 1.562500000000D+01 4.123456789012D-09 1.234567890123D+00
        |    8.123456789012D-07 2.358095021918D-03 9.123456789012D-06 5.153726831436D+03
        |    2.304000000000D+05-4.123456789012D-08 2.123456789012D+00-3.123456789012D-08
        |    9.612345678901D-01 2.105000000000D+02 5.123456789012D-01-8.123456789012D-09
        |    1.123456789012D-10 1.000000000000D+00 2.448000000000D+03 0.000000000000D+00
        |    2.000000000000D+00 0.000000000000D+00-5.123456789012D-09 1.240000000000D+02
        |    2.304000000000D+05 4.000000000000D+00 0.000000000000D+00 0.000000000000D+00
    """.trimMargin().toByteArray(Charsets.US_ASCII)

    @Test
    fun rinexUpload_failsOnStockFirmwareWithHelpfulMessage() {
        val stockRes = BandGpsEphemerisManager.validateEphemerisPayload(sampleRinex2, "2.0.5202.0")
        assertTrue(stockRes.isFailure)
        assertTrue(stockRes.exceptionOrNull()?.message?.contains("packedephemeris.ee") == true)

        val swappedStockRes = BandGpsEphemerisManager.validateEphemerisPayload(sampleRinex2, "2.0.0.5202")
        assertTrue(swappedStockRes.isFailure)
        assertTrue(swappedStockRes.exceptionOrNull()?.message?.contains("custom firmware") == true)
    }

    @Test
    fun rinexUpload_succeedsOnCustomFirmwareAndBuildsValidOephSlot3() {
        // Sample record is week 2448, Toe 230400s -> check at that exact epoch (not expired)
        val epochMs = BandGpsModernEphemeris.gpsWeekTowToUtcMillis(2448, 230400.0)
        val customRes = BandGpsModernEphemeris.convertRinexToOephSlot3(sampleRinex2, nowMillis = epochMs)
        assertTrue("Expected success at valid epoch: ${customRes.exceptionOrNull()}", customRes.isSuccess)
        val oeph = customRes.getOrThrow()

        // 0x190 header + 1 SV * 91 bytes = 491 bytes
        assertEquals(0x190 + 91, oeph.size)
        // Magic "OEPH"
        assertEquals('O'.code.toByte(), oeph[0])
        assertEquals('E'.code.toByte(), oeph[1])
        assertEquals('P'.code.toByte(), oeph[2])
        assertEquals('H'.code.toByte(), oeph[3])
        // sv_count = 1
        val svCount = ByteBuffer.wrap(oeph, 4, 2).order(ByteOrder.LITTLE_ENDIAN).short.toInt()
        assertEquals(1, svCount)
        // Validity FILETIMEs at 0x180..0x18F reflect real Toe +/- 2h (4h span)
        val validity = BandGpsEphemerisManager.parseValidityDates(oeph.copyOfRange(0x180, 0x190))
        assertNotNull(validity)
        assertEquals(4L * 3_600_000L, validity!!.validUntilMillis - validity.validFromMillis)
        // Expired RINEX is rejected when nowMillis is 1 day after Toe
        val expiredRes = BandGpsModernEphemeris.convertRinexToOephSlot3(sampleRinex2, nowMillis = epochMs + 86_400_000L)
        assertTrue("Expected expired RINEX to be rejected", expiredRes.isFailure)
        // MID 149 (0x95) payload starts at 0x190
        assertEquals(0x95.toByte(), oeph[0x190])
        // Subframe 1 D[0] = PRN 1 (big-endian uint16)
        assertEquals(0x00.toByte(), oeph[0x191])
        assertEquals(0x01.toByte(), oeph[0x192])
    }

    @Test
    fun standardEe_stillWorksAndDoesNotDoubleWrap() {
        val rawEe = ByteArray(512)
        rawEe[0] = 0x11
        rawEe[1] = 0x11
        rawEe[2] = 0x17
        val stockRes = BandGpsEphemerisManager.validateEphemerisPayload(rawEe, "2.0.5202.0")
        val customRes = BandGpsEphemerisManager.validateEphemerisPayload(rawEe, "2.0.5202.14")
        assertTrue(stockRes.isSuccess)
        assertTrue(customRes.isSuccess)
        val wrapped = stockRes.getOrThrow()
        assertEquals(0x190 + rawEe.size, wrapped.size)
        // Feeding already-wrapped bytes again must NOT double-wrap!
        val reWrapped = BandGpsEphemerisManager.wrapIfRawSirfEe(wrapped)
        assertEquals(wrapped.size, reWrapped.size)
    }

    @Test
    fun unixZCompressedRinex_decompressesAndConvertsToOeph() {
        val zFile = java.io.File("docs/gps-ephemeris-archive/2026-12-08/2044Z/auto3420.26n.Z")
        if (!zFile.exists()) return
        val zBytes = zFile.readBytes()
        assertTrue("Expected .Z file to be detected as RINEX", BandGpsModernEphemeris.isRinexBroadcastNav(zBytes))
        val res = BandGpsModernEphemeris.convertRinexToOephSlot3(zBytes, allowExpired = true)
        assertTrue("Expected conversion success: ${res.exceptionOrNull()}", res.isSuccess)
        val oeph = res.getOrThrow()
        assertEquals('O'.code.toByte(), oeph[0])
        assertEquals('E'.code.toByte(), oeph[1])
        assertEquals('P'.code.toByte(), oeph[2])
        assertEquals('H'.code.toByte(), oeph[3])
        val svCount = ByteBuffer.wrap(oeph, 4, 2).order(ByteOrder.LITTLE_ENDIAN).short.toInt()
        assertTrue("Expected >= 20 healthy GPS SVs, got $svCount", svCount >= 20)
        assertEquals(0x190 + svCount * 91, oeph.size)
    }
}
