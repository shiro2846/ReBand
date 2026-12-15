package com.shiro.reband

import android.content.Context
import java.io.ByteArrayOutputStream
import java.net.HttpURLConnection
import java.net.URL
import java.nio.ByteBuffer
import java.nio.ByteOrder

enum class GpsEphemerisState(val label: String) {
    VALID("Valid"),
    EXPIRING_SOON("Expiring soon"),
    EXPIRED("Expired"),
    UNKNOWN("Unknown")
}

data class GpsEphemerisValidity(
    val validFromMillis: Long,
    val validUntilMillis: Long
) {
    fun stateAt(nowMillis: Long = System.currentTimeMillis()): GpsEphemerisState = when {
        validUntilMillis <= 0L -> GpsEphemerisState.UNKNOWN
        nowMillis >= validUntilMillis -> GpsEphemerisState.EXPIRED
        (validUntilMillis - nowMillis) < 24L * 3_600_000L -> GpsEphemerisState.EXPIRING_SOON
        else -> GpsEphemerisState.VALID
    }
}

data class GpsEphemerisSettings(
    val sourceUrl: String = "",
    val lastSyncedMillis: Long = 0L,
    val lastSourceLabel: String = "",
    val lastValidUntilMillis: Long = 0L,
    val autoSyncEnabled: Boolean = false,
    val useCustomUrl: Boolean = false,
    val autoSyncIntervalHours: Int = 4
)

object BandGpsEphemerisPreferences {
    private const val PREFS_NAME = "band_gps_ephemeris_prefs"
    private const val KEY_URL = "ephemeris_url"
    private const val KEY_LAST_SYNCED = "last_synced_ms"
    private const val KEY_LAST_SOURCE = "last_source"
    private const val KEY_VALID_UNTIL = "valid_until_ms"
    private const val KEY_AUTO_SYNC = "auto_sync_enabled"
    private const val KEY_USE_CUSTOM_URL = "use_custom_url"
    private const val KEY_AUTO_INTERVAL_H = "auto_sync_interval_hours"

    fun load(context: Context): GpsEphemerisSettings {
        val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        return GpsEphemerisSettings(
            sourceUrl = prefs.getString(KEY_URL, "") ?: "",
            lastSyncedMillis = prefs.getLong(KEY_LAST_SYNCED, 0L),
            lastSourceLabel = prefs.getString(KEY_LAST_SOURCE, "") ?: "",
            lastValidUntilMillis = prefs.getLong(KEY_VALID_UNTIL, 0L),
            autoSyncEnabled = prefs.getBoolean(KEY_AUTO_SYNC, false),
            useCustomUrl = prefs.getBoolean(KEY_USE_CUSTOM_URL, false),
            autoSyncIntervalHours = prefs.getInt(KEY_AUTO_INTERVAL_H, 4).coerceIn(1, 48)
        )
    }

    fun save(context: Context, settings: GpsEphemerisSettings) {
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE).edit().apply {
            putString(KEY_URL, settings.sourceUrl.trim())
            putLong(KEY_LAST_SYNCED, settings.lastSyncedMillis)
            putString(KEY_LAST_SOURCE, settings.lastSourceLabel)
            putLong(KEY_VALID_UNTIL, settings.lastValidUntilMillis)
            putBoolean(KEY_AUTO_SYNC, settings.autoSyncEnabled)
            putBoolean(KEY_USE_CUSTOM_URL, settings.useCustomUrl)
            putInt(KEY_AUTO_INTERVAL_H, settings.autoSyncIntervalHours.coerceIn(1, 48))
            apply()
        }
    }
}

object BandGpsEphemerisManager {

    private const val MIN_PAYLOAD_BYTES = 128
    private const val MAX_PAYLOAD_BYTES = 256 * 1024 // 256 KB safety cap for binary .ee
    private const val MAX_RINEX_BYTES = 2 * 1024 * 1024 // 2 MB cap for raw/gzipped RINEX text
    private const val CONNECT_TIMEOUT_MS = 10_000
    private const val READ_TIMEOUT_MS = 15_000

    /**
     * Parses the 16-byte response from Gps_GetEphemerisValidityDates (Facility 0x7E, Code 13):
     * two 64-bit Little-Endian Windows FILETIME ticks (validFrom, validUntil).
     */
    fun parseValidityDates(raw: ByteArray?): GpsEphemerisValidity? {
        if (raw == null || raw.size < 16) return null
        val bb = ByteBuffer.wrap(raw, 0, 16).order(ByteOrder.LITTLE_ENDIAN)
        val startTicks = bb.long
        val endTicks = bb.long
        if (startTicks <= 0L || endTicks <= 0L || endTicks < startTicks) return null
        val fromMs = BandTimeUtil.fromFileTimeTicks(startTicks)
        val untilMs = BandTimeUtil.fromFileTimeTicks(endTicks)
        if (untilMs <= 0L) return null
        return GpsEphemerisValidity(validFromMillis = fromMs, validUntilMillis = untilMs)
    }

    fun validateEphemerisPayload(
        bytes: ByteArray,
        firmwareVersion: String? = null
    ): Result<ByteArray> {
        if (bytes.size < MIN_PAYLOAD_BYTES) {
            return Result.failure(IllegalArgumentException("Ephemeris file is too small (${bytes.size} bytes)"))
        }
        // Check if input is a modern RINEX broadcast nav file (.26n / .rnx / .gz)
        if (BandGpsModernEphemeris.isRinexBroadcastNav(bytes)) {
            if (!BandGpsModernEphemeris.supportsModernEphemeris(firmwareVersion)) {
                return Result.failure(IllegalStateException(BandGpsModernEphemeris.STOCK_FIRMWARE_ERROR))
            }
            return BandGpsModernEphemeris.convertRinexToOephSlot3(bytes)
        }
        if (bytes.size > MAX_PAYLOAD_BYTES) {
            return Result.failure(IllegalArgumentException("Ephemeris file exceeds 256 KB limit (${bytes.size} bytes)"))
        }
        val head = bytes.copyOfRange(0, minOf(64, bytes.size)).toString(Charsets.UTF_8).trimStart()
        if (head.startsWith("<!DOCTYPE", ignoreCase = true) ||
            head.startsWith("<html", ignoreCase = true) ||
            head.startsWith("{")
        ) {
            return Result.failure(IllegalArgumentException("File looks like HTML/JSON rather than binary GPS ephemeris"))
        }
        val extracted = extractSirfEeFromCabIfNeeded(bytes).getOrElse { err ->
            return Result.failure(err)
        }
        return Result.success(wrapIfRawSirfEe(extracted))
    }

    /**
     * If [bytes] is a Microsoft Cabinet (.cab, magic "MSCF"), extracts the `packedephemeris.ee`
     * (or `.ee`) entry from Folder 0 (supports uncompressed type 0 and MSZIP type 1).
     */
    fun extractSirfEeFromCabIfNeeded(bytes: ByteArray): Result<ByteArray> {
        if (bytes.size < 44 ||
            bytes[0] != 'M'.code.toByte() ||
            bytes[1] != 'S'.code.toByte() ||
            bytes[2] != 'C'.code.toByte() ||
            bytes[3] != 'F'.code.toByte()
        ) {
            return Result.success(bytes)
        }
        return runCatching {
            val hdr = ByteBuffer.wrap(bytes, 0, 36).order(ByteOrder.LITTLE_ENDIAN)
            val coffFiles = hdr.getInt(16)
            val cFolders = hdr.getShort(26).toInt() and 0xFFFF
            val cFiles = hdr.getShort(28).toInt() and 0xFFFF
            val flags = hdr.getShort(30).toInt() and 0xFFFF
            require(cFolders >= 1 && cFiles >= 1) { "Empty CAB archive" }

            // Skip optional header reserve fields if flags bit 2 (0x0004) is set
            var folderOff = 36
            if ((flags and 0x0004) != 0) {
                val cbCFHeader = ByteBuffer.wrap(bytes, 36, 2).order(ByteOrder.LITTLE_ENDIAN).short.toInt() and 0xFFFF
                folderOff += 4 + cbCFHeader
            }

            // Read Folder 0
            val fld = ByteBuffer.wrap(bytes, folderOff, 8).order(ByteOrder.LITTLE_ENDIAN)
            val coffCabStart = fld.int
            val cCFData = fld.short.toInt() and 0xFFFF
            val typeCompress = fld.short.toInt() and 0xFFFF
            require(typeCompress == 0 || typeCompress == 1) {
                "Unsupported CAB compression type $typeCompress (expected NONE or MSZIP)"
            }

            // Locate packedephemeris.ee (or first .ee entry) in CFFILE table
            var targetOffset = -1
            var targetSize = -1
            var foff = coffFiles
            for (i in 0 until cFiles) {
                if (foff + 16 > bytes.size) break
                val fbuf = ByteBuffer.wrap(bytes, foff, 16).order(ByteOrder.LITTLE_ENDIAN)
                val cbFile = fbuf.int
                val uoffFolderStart = fbuf.int
                val iFolder = fbuf.short.toInt() and 0xFFFF
                var nameEnd = foff + 16
                while (nameEnd < bytes.size && bytes[nameEnd] != 0.toByte()) nameEnd++
                val name = bytes.copyOfRange(foff + 16, nameEnd).toString(Charsets.US_ASCII)
                foff = nameEnd + 1
                if (iFolder == 0 && (name.equals("packedephemeris.ee", ignoreCase = true) ||
                        (targetOffset < 0 && name.endsWith(".ee", ignoreCase = true)))
                ) {
                    targetOffset = uoffFolderStart
                    targetSize = cbFile
                    if (name.equals("packedephemeris.ee", ignoreCase = true)) break
                }
            }
            require(targetOffset >= 0 && targetSize > 0) {
                "No .ee ephemeris file found inside CAB archive"
            }

            // Reassemble Folder 0 CFDATA blocks
            val folderOut = ByteArrayOutputStream(targetOffset + targetSize)
            var doff = coffCabStart
            val inflater = if (typeCompress == 1) java.util.zip.Inflater(true) else null
            try {
                for (i in 0 until cCFData) {
                    if (doff + 8 > bytes.size) break
                    val dbuf = ByteBuffer.wrap(bytes, doff, 8).order(ByteOrder.LITTLE_ENDIAN)
                    dbuf.int // csum
                    val cbData = dbuf.short.toInt() and 0xFFFF
                    val cbUncomp = dbuf.short.toInt() and 0xFFFF
                    val dataStart = doff + 8
                    require(dataStart + cbData <= bytes.size) { "Truncated CAB data block" }
                    if (typeCompress == 0) {
                        folderOut.write(bytes, dataStart, cbData)
                    } else {
                        // MSZIP block starts with 'CK' (0x43 0x4B)
                        val skip = if (cbData >= 2 && bytes[dataStart] == 'C'.code.toByte() && bytes[dataStart + 1] == 'K'.code.toByte()) 2 else 0
                        inflater!!.reset()
                        inflater.setInput(bytes, dataStart + skip, cbData - skip)
                        val outBuf = ByteArray(cbUncomp)
                        val n = inflater.inflate(outBuf)
                        folderOut.write(outBuf, 0, n)
                    }
                    doff = dataStart + cbData
                    if (folderOut.size() >= targetOffset + targetSize) break
                }
            } finally {
                inflater?.end()
            }
            val allFolderBytes = folderOut.toByteArray()
            require(targetOffset + targetSize <= allFolderBytes.size) {
                "CAB ephemeris entry truncated (${allFolderBytes.size} < ${targetOffset + targetSize})"
            }
            allFolderBytes.copyOfRange(targetOffset, targetOffset + targetSize)
        }
    }

    /**
     * Detects a raw SiRF InstantFix SGEE file (packedephemeris.ee, starting with 0x11 0x11)
     * and wraps it into the exact 400-byte (0x190) Microsoft Band 2 File ID 4 layout
     * verified from Band 2 firmware (0x105438..0x1056f8):
     *   [0x000..0x17F]  first 384 bytes of packedephemeris.ee (sent via MID 0xE8 Sub-ID 0x1E)
     *   [0x180..0x187]  int64_le validFrom (Windows FILETIME ticks)
     *   [0x188..0x18F]  int64_le validUntil (Windows FILETIME ticks, +7 days)
     *   [0x190..]       full raw packedephemeris.ee bytes (chunks read from 0x190 + chunk_offset)
     */
    fun wrapIfRawSirfEe(bytes: ByteArray, fallbackNowMillis: Long = System.currentTimeMillis()): ByteArray {
        if (bytes.size < 384) return bytes
        val isRawSirfSgee = bytes[0] == 0x11.toByte() && bytes[1] == 0x11.toByte()
        if (!isRawSirfSgee) return bytes
        // Guard against double-wrapping an already 0x190-wrapped Band 2 file (header copy repeats at 0x190)
        if (bytes.size > 0x310 &&
            bytes.copyOfRange(0, 0x180).contentEquals(bytes.copyOfRange(0x190, 0x310))
        ) {
            return bytes
        }

        val year = ((bytes[6].toInt() and 0xFF) shl 8) or (bytes[7].toInt() and 0xFF)
        val month = bytes[8].toInt() and 0xFF
        val day = bytes[9].toInt() and 0xFF

        val validFromMillis = if (year in 2000..2100 && month in 1..12 && day in 1..31) {
            java.util.Calendar.getInstance(java.util.TimeZone.getTimeZone("UTC")).apply {
                clear()
                set(year, month - 1, day, 0, 0, 0)
            }.timeInMillis
        } else {
            fallbackNowMillis
        }
        val validUntilMillis = validFromMillis + (7L * 24L * 3_600_000L)

        val headerSize = 0x190 // 400 bytes (0x180 SGEE header copy + 16-byte FILETIME validity)
        val wrapped = ByteArray(headerSize + bytes.size)
        // [0x000..0x17F]: First 384 bytes of packedephemeris.ee for MID 0xE8 Sub-ID 0x1E
        bytes.copyInto(wrapped, destinationOffset = 0, startIndex = 0, endIndex = 0x180)
        // [0x180..0x18F]: validFrom & validUntil FILETIME ticks
        val validityHdr = ByteBuffer.wrap(wrapped, 0x180, 16).order(ByteOrder.LITTLE_ENDIAN)
        validityHdr.putLong(BandTimeUtil.toFileTimeTicks(validFromMillis))
        validityHdr.putLong(BandTimeUtil.toFileTimeTicks(validUntilMillis))
        // [0x190..]: Full packedephemeris.ee payload (Band seeks to 0x190 + chunk_offset)
        bytes.copyInto(wrapped, destinationOffset = headerSize)
        return wrapped
    }

    fun fetchFromUrl(url: String, firmwareVersion: String? = null): Result<ByteArray> = runCatching {
        val trimmed = url.trim()
        require(trimmed.startsWith("https://", ignoreCase = true) || trimmed.startsWith("http://", ignoreCase = true)) {
            "Ephemeris URL must start with https:// or http://"
        }
        val conn = (URL(trimmed).openConnection() as HttpURLConnection).apply {
            connectTimeout = CONNECT_TIMEOUT_MS
            readTimeout = READ_TIMEOUT_MS
            instanceFollowRedirects = true
            requestMethod = "GET"
            setRequestProperty("User-Agent", "ReBand-AGPS/1.0")
        }
        try {
            val code = conn.responseCode
            if (code !in 200..299) {
                throw IllegalStateException("HTTP $code ${conn.responseMessage.orEmpty()}".trim())
            }
            val bos = ByteArrayOutputStream()
            conn.inputStream.use { input ->
                val buf = ByteArray(8192)
                while (true) {
                    val read = input.read(buf)
                    if (read <= 0) break
                    if (bos.size() + read > MAX_RINEX_BYTES) {
                        throw IllegalStateException("Ephemeris download exceeded 2 MB limit")
                    }
                    bos.write(buf, 0, read)
                }
            }
            validateEphemerisPayload(bos.toByteArray(), firmwareVersion).getOrThrow()
        } finally {
            conn.disconnect()
        }
    }

    /**
     * Builds UCSD Garner SOPAC broadcast RINEX URLs for today UTC and yesterday UTC:
     * `https://garner.ucsd.edu/pub/rinex/{YYYY}/{DDD}/auto{DDD}0.{YY}n.Z`
     */
    fun buildGarnerRinexUrls(
        nowUtc: java.time.ZonedDateTime = java.time.ZonedDateTime.now(java.time.ZoneOffset.UTC)
    ): List<String> = listOf(nowUtc, nowUtc.minusDays(1)).map { dt ->
        val year = dt.year
        val yy = year % 100
        val ddd = "%03d".format(java.util.Locale.US, dt.dayOfYear)
        val yyStr = "%02d".format(java.util.Locale.US, yy)
        "https://garner.ucsd.edu/pub/rinex/$year/$ddd/auto${ddd}0.${yyStr}n.Z"
    }

    /**
     * Fetches a working GPS ephemeris payload for [firmwareVersion]:
     * - Custom firmware (>= 2.0.5202.10) with `useCustomUrl == false`: fetches latest RINEX from
     *   UCSD Garner (`garner.ucsd.edu/pub/rinex/...`, trying today UTC then yesterday UTC).
     * - Stock firmware (< 2.0.5202.10) or `useCustomUrl == true`: fetches from `settings.sourceUrl`.
     */
    fun fetchAutoEphemeris(
        settings: GpsEphemerisSettings,
        firmwareVersion: String?,
        nowUtc: java.time.ZonedDateTime = java.time.ZonedDateTime.now(java.time.ZoneOffset.UTC)
    ): Result<Pair<ByteArray, String>> {
        val supportsModern = BandGpsModernEphemeris.supportsModernEphemeris(firmwareVersion)
        if (supportsModern && !settings.useCustomUrl) {
            var lastErr: Throwable? = null
            for (url in buildGarnerRinexUrls(nowUtc)) {
                val res = fetchFromUrl(url, firmwareVersion)
                if (res.isSuccess) {
                    val fileName = url.substringAfterLast('/')
                    return Result.success(res.getOrThrow() to "UCSD Garner ($fileName)")
                }
                lastErr = res.exceptionOrNull()
            }
            return Result.failure(lastErr ?: IllegalStateException("Could not download RINEX from UCSD Garner"))
        }
        val customUrl = settings.sourceUrl.trim()
        if (customUrl.isBlank()) {
            val msg = if (supportsModern) {
                "Enter a custom GPS ephemeris URL or switch to UCSD Garner Auto."
            } else {
                "Stock firmware requires a user-provided .ee URL in GPS Ephemeris settings."
            }
            return Result.failure(IllegalStateException(msg))
        }
        return fetchFromUrl(customUrl, firmwareVersion).map { bytes ->
            bytes to "Custom URL (${bytes.size / 1024} KB)"
        }
    }
}
