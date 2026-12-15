package com.shiro.reband

import java.io.ByteArrayInputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.zip.GZIPInputStream
import kotlin.math.pow
import kotlin.math.roundToLong

/**
 * Modern GPS Broadcast Ephemeris (RINEX 2.11 / 3.x) -> Band 2 Custom Firmware 'OEPH' Slot 3 Converter.
 *
 * Supported on custom firmware >= 2.0.5202.10 (hook_sgee_header at 0x0010A6B8):
 *   [0x000..0x003] "OEPH" magic (4F 45 50 48)
 *   [0x004..0x005] uint16_le sv_count (1..32)
 *   [0x006..0x17F] zero-padded
 *   [0x180..0x187] int64_le validFrom (Windows FILETIME)
 *   [0x188..0x18F] int64_le validUntil (Windows FILETIME, +4h broadcast fit window)
 *   [0x190..]      sv_count x 91-byte SiRF OSP MID 149 (0x95) payloads
 *
 * Stock firmware (<= 2.0.5202.0) does not understand 'OEPH' and must use standard packedephemeris.ee.
 */
object BandGpsModernEphemeris {

    private const val GPS_PI = 3.1415926535898
    private const val OEPH_MAGIC = 0x4850454F // "OEPH" LE
    private const val WRAPPER_HEADER_SIZE = 0x190
    const val MID149_PAYLOAD_SIZE = 91

    const val STOCK_FIRMWARE_ERROR =
        "Modern RINEX ephemeris requires custom firmware 2.0.5202.10+. " +
            "On stock firmware, please provide a standard packedephemeris.ee file or URL instead."

    data class RinexGpsRecord(
        val prn: Int,
        val week: Int,
        val iode: Int,
        val ura: Int,
        val health: Int,
        val af0: Double,
        val af1: Double,
        val af2: Double,
        val crs: Double,
        val deltaN: Double,
        val m0: Double,
        val cuc: Double,
        val e: Double,
        val cus: Double,
        val sqrtA: Double,
        val toe: Double,
        val cic: Double,
        val omega0: Double,
        val cis: Double,
        val i0: Double,
        val crc: Double,
        val omega: Double,
        val omegaDot: Double,
        val idot: Double,
        val tgd: Double,
        val toc: Double
    )

    fun supportsModernEphemeris(firmwareVersion: String?): Boolean {
        if (firmwareVersion.isNullOrBlank()) return false
        val quad = BandMeTileCustom.parseVersionQuad(firmwareVersion) ?: return false
        return BandMeTileCustom.compareVersionQuads(quad, intArrayOf(2, 0, 5202, 10)) >= 0
    }

    fun decompressIfGzip(bytes: ByteArray): ByteArray {
        if (bytes.size >= 2 && bytes[0] == 0x1F.toByte() && bytes[1] == 0x8B.toByte()) {
            return GZIPInputStream(ByteArrayInputStream(bytes)).use { it.readBytes() }
        }
        if (bytes.size >= 3 && bytes[0] == 0x1F.toByte() && bytes[1] == 0x9D.toByte()) {
            return decompressUnixZ(bytes)
        }
        return bytes
    }

    /**
     * Pure-Kotlin Unix `compress` (.Z, magic 1F 9D) LZW decompressor for NOAA/IGS RINEX .26n.Z files.
     */
    fun decompressUnixZ(data: ByteArray): ByteArray {
        require(data.size >= 3 && data[0] == 0x1F.toByte() && data[1] == 0x9D.toByte()) {
            "Not a Unix .Z file"
        }
        val flags = data[2].toInt() and 0xFF
        val maxBits = flags and 0x1F
        val blockMode = (flags and 0x80) != 0
        require(maxBits in 9..16) { "Unsupported .Z maxBits=$maxBits" }

        val clearCode = 256
        val maxTableSize = 1 shl maxBits
        val prefix = IntArray(maxTableSize)
        val suffix = ByteArray(maxTableSize)
        val stack = ByteArray(maxTableSize)
        for (i in 0 until 256) suffix[i] = i.toByte()

        val out = java.io.ByteArrayOutputStream()
        var nBits = 9
        var maxCode = (1 shl nBits) - 1
        var nextCode = if (blockMode) 257 else 256

        var bitPos = 24 // start after 3-byte header
        val totalBits = data.size * 8
        var codesInGroup = 0

        fun readCode(): Int {
            if (bitPos + nBits > totalBits) return -1
            var code = 0
            var shift = 0
            var rem = nBits
            while (rem > 0) {
                val byteIdx = bitPos ushr 3
                val bitOff = bitPos and 7
                val take = minOf(rem, 8 - bitOff)
                val mask = (1 shl take) - 1
                val chunk = ((data[byteIdx].toInt() and 0xFF) ushr bitOff) and mask
                code = code or (chunk shl shift)
                bitPos += take
                shift += take
                rem -= take
            }
            codesInGroup++
            return code
        }

        fun alignGroup() {
            // Unix compress aligns bit stream to nBits*8 bit boundaries on bit-width increase / clear
            val remCodes = codesInGroup and 7
            if (remCodes != 0) {
                bitPos += (8 - remCodes) * nBits
            }
            codesInGroup = 0
        }

        var oldCode = readCode()
        if (oldCode < 0) return ByteArray(0)
        var finChar = oldCode
        out.write(finChar)

        while (true) {
            var code = readCode()
            if (code < 0) break
            if (blockMode && code == clearCode) {
                alignGroup()
                nBits = 9
                maxCode = (1 shl nBits) - 1
                nextCode = 257
                oldCode = readCode()
                if (oldCode < 0) break
                finChar = oldCode
                out.write(finChar)
                continue
            }
            val inCode = code
            var sp = 0
            if (code >= nextCode) {
                stack[sp++] = finChar.toByte()
                code = oldCode
            }
            while (code >= 256) {
                stack[sp++] = suffix[code]
                code = prefix[code]
            }
            finChar = suffix[code].toInt() and 0xFF
            stack[sp++] = finChar.toByte()
            while (sp > 0) {
                out.write(stack[--sp].toInt() and 0xFF)
            }
            if (nextCode < maxTableSize) {
                prefix[nextCode] = oldCode
                suffix[nextCode] = finChar.toByte()
                nextCode++
                if (nextCode > maxCode && nBits < maxBits) {
                    alignGroup()
                    nBits++
                    maxCode = (1 shl nBits) - 1
                }
            }
            oldCode = inCode
        }
        return out.toByteArray()
    }

    fun isRinexBroadcastNav(bytes: ByteArray): Boolean {
        val raw = runCatching { decompressIfGzip(bytes) }.getOrDefault(bytes)
        if (raw.size < 80) return false
        val headerSample = raw.copyOfRange(0, minOf(512, raw.size)).toString(Charsets.US_ASCII)
        return headerSample.contains("RINEX VERSION / TYPE", ignoreCase = true) &&
            (headerSample.contains("NAV", ignoreCase = true) || headerSample.contains("N:", ignoreCase = true))
    }

    fun parseRinexRecords(rawBytes: ByteArray): List<RinexGpsRecord> {
        val text = decompressIfGzip(rawBytes).toString(Charsets.US_ASCII)
        val lines = text.lines()
        val headerEnd = lines.indexOfFirst { it.contains("END OF HEADER", ignoreCase = true) }
        if (headerEnd < 0) return emptyList()

        val versionLine = lines.firstOrNull { it.contains("RINEX VERSION / TYPE", ignoreCase = true) } ?: ""
        val isRinex3 = versionLine.trimStart().startsWith("3") || versionLine.trimStart().startsWith("4")

        fun parseDbl(line: String, start: Int, end: Int): Double {
            if (start >= line.length) return 0.0
            val slice = line.substring(start, minOf(end, line.length)).trim()
            if (slice.isEmpty()) return 0.0
            return slice.replace('D', 'E').replace('d', 'e').toDoubleOrNull() ?: 0.0
        }

        val latestByPrn = linkedMapOf<Int, RinexGpsRecord>()
        var idx = headerEnd + 1
        while (idx + 7 < lines.size) {
            val l0 = lines[idx]
            if (l0.length < 23) {
                idx++
                continue
            }

            val prn: Int
            val colOffset: Int
            if (isRinex3) {
                if (!l0.startsWith("G")) {
                    // Skip non-GPS constellation records (GLONASS/SBAS have 4 lines, Galileo/BeiDou 8)
                    idx += if (l0.startsWith("R") || l0.startsWith("S")) 4 else 8
                    continue
                }
                prn = l0.substring(1, 3).trim().toIntOrNull() ?: run { idx++; continue }
                colOffset = 1 // RINEX 3 shifts epoch/clock fields right by 1 char vs RINEX 2
            } else {
                prn = l0.substring(0, 2).trim().toIntOrNull() ?: run { idx++; continue }
                colOffset = 0
            }

            if (prn !in 1..32) {
                idx += 8
                continue
            }

            val b0 = 22 + colOffset
            val bN = 3 + colOffset
            val l1 = lines[idx + 1]
            val l2 = lines[idx + 2]
            val l3 = lines[idx + 3]
            val l4 = lines[idx + 4]
            val l5 = lines[idx + 5]
            val l6 = lines[idx + 6]

            val toe = parseDbl(l3, bN, bN + 19)
            val health = parseDbl(l6, bN + 19, bN + 38).toInt()
            val rec = RinexGpsRecord(
                prn = prn,
                week = parseDbl(l5, bN + 38, bN + 57).toInt(),
                iode = parseDbl(l1, bN, bN + 19).toInt() and 0xFF,
                ura = 0,
                health = health,
                af0 = parseDbl(l0, b0, b0 + 19),
                af1 = parseDbl(l0, b0 + 19, b0 + 38),
                af2 = parseDbl(l0, b0 + 38, b0 + 57),
                crs = parseDbl(l1, bN + 19, bN + 38),
                deltaN = parseDbl(l1, bN + 38, bN + 57),
                m0 = parseDbl(l1, bN + 57, bN + 76),
                cuc = parseDbl(l2, bN, bN + 19),
                e = parseDbl(l2, bN + 19, bN + 38),
                cus = parseDbl(l2, bN + 38, bN + 57),
                sqrtA = parseDbl(l2, bN + 57, bN + 76),
                toe = toe,
                cic = parseDbl(l3, bN + 19, bN + 38),
                omega0 = parseDbl(l3, bN + 38, bN + 57),
                cis = parseDbl(l3, bN + 57, bN + 76),
                i0 = parseDbl(l4, bN, bN + 19),
                crc = parseDbl(l4, bN + 19, bN + 38),
                omega = parseDbl(l4, bN + 38, bN + 57),
                omegaDot = parseDbl(l4, bN + 57, bN + 76),
                idot = parseDbl(l5, bN, bN + 19),
                tgd = parseDbl(l6, bN + 38, bN + 57),
                toc = toe
            )
            if (health == 0 && rec.sqrtA > 1000.0) {
                val prev = latestByPrn[prn]
                if (prev == null || rec.week > prev.week || (rec.week == prev.week && rec.toe >= prev.toe)) {
                    latestByPrn[prn] = rec
                }
            }
            idx += 8
        }
        return latestByPrn.values.sortedBy { it.prn }
    }

    /**
     * Encodes a single GPS broadcast ephemeris record into the 91-byte SiRF OSP MID 149 (0x95) payload
     * verified on Band 2 hardware (SiRFstarIV GSD4e).
     */
    fun encodeMid149(rec: RinexGpsRecord): ByteArray {
        fun q(valD: Double, scalePow2: Int, bits: Int, signed: Boolean): Long {
            val scaled = (valD * 2.0.pow(-scalePow2)).roundToLong()
            val mask = (1L shl bits) - 1L
            return if (signed) {
                val lo = -(1L shl (bits - 1))
                val hi = (1L shl (bits - 1)) - 1L
                scaled.coerceIn(lo, hi) and mask
            } else {
                scaled.coerceIn(0L, mask) and mask
            }
        }

        fun packSubframe(prn: Int, sfId: Int, words: LongArray): IntArray {
            // Pack eight 24-bit words (192 bits) into 12 uint16s (D[3..14])
            val bytes24 = ByteArray(24)
            for (i in 0 until 8) {
                val w = words[i] and 0xFFFFFFL
                bytes24[i * 3] = ((w shr 16) and 0xFF).toByte()
                bytes24[i * 3 + 1] = ((w shr 8) and 0xFF).toByte()
                bytes24[i * 3 + 2] = (w and 0xFF).toByte()
            }
            val d = IntArray(15)
            d[0] = prn and 0xFF
            d[1] = 0
            d[2] = (sfId shl 2) and 0xFFFF
            for (i in 0 until 12) {
                d[3 + i] = ((bytes24[i * 2].toInt() and 0xFF) shl 8) or (bytes24[i * 2 + 1].toInt() and 0xFF)
            }
            return d
        }

        val week10 = (rec.week and 0x3FF).toLong()
        val iode = (rec.iode and 0xFF).toLong()
        val iodc = iode

        val sf1Words = longArrayOf(
            (week10 shl 14) or (1L shl 12) or ((rec.ura.toLong() and 0xFL) shl 8) or ((iodc shr 8) and 0x3L),
            0L,
            0L,
            0L,
            q(rec.tgd, -31, 8, true),
            ((iodc and 0xFFL) shl 16) or q(rec.toc, 4, 16, false),
            (q(rec.af2, -55, 8, true) shl 16) or q(rec.af1, -43, 16, true),
            q(rec.af0, -31, 22, true) shl 2
        )

        val m0 = q(rec.m0 / GPS_PI, -31, 32, true)
        val ecc = q(rec.e, -33, 32, false)
        val sqa = q(rec.sqrtA, -19, 32, false)
        val sf2Words = longArrayOf(
            (iode shl 16) or q(rec.crs, -5, 16, true),
            (q(rec.deltaN / GPS_PI, -43, 16, true) shl 8) or ((m0 shr 24) and 0xFFL),
            m0 and 0xFFFFFFL,
            (q(rec.cuc, -29, 16, true) shl 8) or ((ecc shr 24) and 0xFFL),
            ecc and 0xFFFFFFL,
            (q(rec.cus, -29, 16, true) shl 8) or ((sqa shr 24) and 0xFFL),
            sqa and 0xFFFFFFL,
            q(rec.toe, 4, 16, false) shl 8
        )

        val om0 = q(rec.omega0 / GPS_PI, -31, 32, true)
        val i0 = q(rec.i0 / GPS_PI, -31, 32, true)
        val om = q(rec.omega / GPS_PI, -31, 32, true)
        val sf3Words = longArrayOf(
            (q(rec.cic, -29, 16, true) shl 8) or ((om0 shr 24) and 0xFFL),
            om0 and 0xFFFFFFL,
            (q(rec.cis, -29, 16, true) shl 8) or ((i0 shr 24) and 0xFFL),
            i0 and 0xFFFFFFL,
            (q(rec.crc, -5, 16, true) shl 8) or ((om shr 24) and 0xFFL),
            om and 0xFFFFFFL,
            q(rec.omegaDot / GPS_PI, -43, 24, true),
            (iode shl 16) or (q(rec.idot / GPS_PI, -43, 14, true) shl 2)
        )

        val sf1 = packSubframe(rec.prn, 1, sf1Words)
        val sf2 = packSubframe(rec.prn, 2, sf2Words)
        val sf3 = packSubframe(rec.prn, 3, sf3Words)

        val out = ByteBuffer.allocate(MID149_PAYLOAD_SIZE).order(ByteOrder.BIG_ENDIAN)
        out.put(0x95.toByte())
        for (v in sf1) out.putShort(v.toShort())
        for (v in sf2) out.putShort(v.toShort())
        for (v in sf3) out.putShort(v.toShort())
        return out.array()
    }

    /** Converts GPS (week, seconds-of-week) to UTC epoch milliseconds (GPS epoch 1980-01-06 minus 18s leap). */
    fun gpsWeekTowToUtcMillis(week: Int, towSeconds: Double, leapSeconds: Int = 18): Long {
        val gpsEpochUtcMs = 315_964_800_000L // 1980-01-06T00:00:00Z
        val weekMs = week.toLong() * 7L * 86_400_000L
        val towMs = (towSeconds * 1000.0).roundToLong()
        return gpsEpochUtcMs + weekMs + towMs - (leapSeconds.toLong() * 1000L)
    }

    /**
     * Converts a RINEX 2.11 / 3.x GPS broadcast nav file into a Band 2 custom-firmware Slot 3 'OEPH' container.
     * Uses the real satellite Toe epoch for validity (Toe - 2h .. Toe + 2h) and rejects expired files unless [allowExpired].
     */
    fun convertRinexToOephSlot3(
        rinexBytes: ByteArray,
        nowMillis: Long = System.currentTimeMillis(),
        allowExpired: Boolean = false
    ): Result<ByteArray> = runCatching {
        val records = parseRinexRecords(rinexBytes).take(32)
        require(records.isNotEmpty()) { "No valid healthy GPS satellite records found in RINEX file" }

        val latestEpochMs = records.maxOf { gpsWeekTowToUtcMillis(it.week, it.toe) }
        val validFromMs = latestEpochMs - (2L * 3_600_000L)
        val validUntilMs = latestEpochMs + (2L * 3_600_000L)
        if (!allowExpired && validUntilMs < nowMillis) {
            throw IllegalStateException(
                "RINEX broadcast ephemeris is already expired (valid until ${java.util.Date(validUntilMs)}). Please use a current RINEX file."
            )
        }

        val totalSize = WRAPPER_HEADER_SIZE + records.size * MID149_PAYLOAD_SIZE
        val out = ByteArray(totalSize)
        val hdr = ByteBuffer.wrap(out, 0, 8).order(ByteOrder.LITTLE_ENDIAN)
        hdr.putInt(OEPH_MAGIC)
        hdr.putShort(records.size.toShort())

        val validity = ByteBuffer.wrap(out, 0x180, 16).order(ByteOrder.LITTLE_ENDIAN)
        validity.putLong(BandTimeUtil.toFileTimeTicks(validFromMs))
        validity.putLong(BandTimeUtil.toFileTimeTicks(validUntilMs))

        var offset = WRAPPER_HEADER_SIZE
        for (rec in records) {
            val mid149 = encodeMid149(rec)
            mid149.copyInto(out, offset)
            offset += MID149_PAYLOAD_SIZE
        }
        out
    }
}
