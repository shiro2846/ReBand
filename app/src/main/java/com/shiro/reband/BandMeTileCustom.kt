package com.shiro.reband

import java.nio.ByteBuffer
import java.nio.ByteOrder

/**
 * Protocol & helpers for Band 2 custom Me Tile firmware hooks (firmware >= 2.0.5202.2).
 *
 * Cargo Facility 0xFE:
 *   - 0xFE01 (Write): Custom_SetMeTileConfig — 16-byte inline args written to SRAM 0x2002FF00
 *   - 0xFE81 (Read) : Custom_GetMeTileConfig — 16-byte response read from SRAM 0x2002FF00
 *
 * 16-byte MeTileConfig struct (little-endian):
 *   +0x00 uint32 magic        = 0x4D455443 ('METC'); 0 = inactive / stock defaults
 *   +0x04 uint8  flags        = bit0: pos, bit1: font, bit2: color, bit3: split, bit4: hide
 *   +0x05 uint8  font_slot    = 6 (Stock/Large 85pt), 4 (Medium 67pt), 3 (Small 47pt)
 *   +0x06 int16  pos_x        = clock/metric row X (stock = 15)
 *   +0x08 int16  pos_y        = clock/metric row Y (stock = 0)
 *   +0x0A uint16 clock_color  = RGB565 clock ink color (stock = 0xFFFF)
 *   +0x0C int16  metric_x     = split metric X
 *   +0x0E int16  metric_y     = split metric row Y
 */
object BandMeTileCustom {

    const val FACILITY_CUSTOM = 0xFE
    const val CODE_METILE_CFG = 1
    const val CODE_WRITE_ANIM_FRAME = 2
    const val CODE_SET_ANIM_CFG = 3
    const val CODE_AUTOSLEEP = 6
    const val MAGIC_METC = 0x4D455443
    const val MAGIC_MANI = 0x4D414E49
    const val AUTOSLEEP_MAGIC = 0x504C5341 // 'ASLP' little-endian
    const val CONFIG_SIZE = 16
    const val MAX_ANIM_FRAMES = 8
    const val MIN_ANIM_INTERVAL = 15

    const val FLAG_POS = 1 shl 0
    const val FLAG_FONT = 1 shl 1
    const val FLAG_COLOR = 1 shl 2
    const val FLAG_SPLIT_METRIC = 1 shl 3
    const val FLAG_HIDE_METRIC = 1 shl 4

    const val STOCK_POS_X = 15
    const val STOCK_POS_Y = 0
    const val DEFAULT_METRIC_X = 215
    const val DEFAULT_METRIC_Y = 0
    const val STOCK_FONT_SLOT = 6
    const val STOCK_COLOR_RGB565 = 0xFFFF

    enum class FontSizePreset(
        val label: String,
        val fontSlot: Int,
        val nominalPt: Int,
        val isCustomFont: Boolean
    ) {
        STOCK("Stock", 6, 85, false),
        LARGE("Large", 6, 85, true),
        MEDIUM("Medium", 4, 67, true),
        SMALL("Small", 3, 47, true);

        companion object {
            fun fromConfig(customFont: Boolean, slot: Int): FontSizePreset {
                if (!customFont) return STOCK
                return when (slot) {
                    3 -> SMALL
                    4 -> MEDIUM
                    else -> LARGE
                }
            }
        }
    }

    data class MeTileCustomConfig(
        val active: Boolean = true,
        val customPos: Boolean = false,
        val customFont: Boolean = false,
        val customColor: Boolean = false,
        val splitMetric: Boolean = false,
        val hideMetric: Boolean = false,
        val fontSlot: Int = STOCK_FONT_SLOT,
        val posX: Int = STOCK_POS_X,
        val posY: Int = STOCK_POS_Y,
        val clockColorRgb565: Int = STOCK_COLOR_RGB565,
        val metricX: Int = DEFAULT_METRIC_X,
        val metricY: Int = DEFAULT_METRIC_Y
    ) {
        fun flagsByte(): Int {
            var f = 0
            if (customPos) f = f or FLAG_POS
            if (customFont) f = f or FLAG_FONT
            if (customColor) f = f or FLAG_COLOR
            if (splitMetric) f = f or FLAG_SPLIT_METRIC
            if (hideMetric) f = f or FLAG_HIDE_METRIC
            return f
        }

        fun toPayloadBytes(): ByteArray {
            val buf = ByteBuffer.allocate(CONFIG_SIZE).order(ByteOrder.LITTLE_ENDIAN)
            buf.putInt(if (active) MAGIC_METC else 0)
            buf.put(flagsByte().toByte())
            buf.put((fontSlot and 0xFF).toByte())
            buf.putShort(posX.coerceIn(-320, 320).toShort())
            buf.putShort(posY.coerceIn(-128, 128).toShort())
            buf.putShort((clockColorRgb565 and 0xFFFF).toShort())
            buf.putShort(metricX.coerceIn(-320, 320).toShort())
            buf.putShort(metricY.coerceIn(-128, 128).toShort())
            return buf.array()
        }
    }

    fun unpackConfig(bytes: ByteArray): MeTileCustomConfig? {
        if (bytes.size < CONFIG_SIZE) return null
        val buf = ByteBuffer.wrap(bytes, 0, CONFIG_SIZE).order(ByteOrder.LITTLE_ENDIAN)
        val magic = buf.int
        // Inactive SRAM may be all zeros or contain stale fields.
        if (magic != MAGIC_METC) return MeTileCustomConfig(active = false)
        val flags = buf.get().toInt() and 0xFF
        val fontSlot = buf.get().toInt() and 0xFF
        val posX = buf.short.toInt()
        val posY = buf.short.toInt()
        val clockColor = buf.short.toInt() and 0xFFFF
        val metricX = buf.short.toInt()
        val metricY = buf.short.toInt()
        return MeTileCustomConfig(
            active = magic == MAGIC_METC,
            customPos = (flags and FLAG_POS) != 0,
            customFont = (flags and FLAG_FONT) != 0,
            customColor = (flags and FLAG_COLOR) != 0,
            splitMetric = (flags and FLAG_SPLIT_METRIC) != 0,
            hideMetric = (flags and FLAG_HIDE_METRIC) != 0,
            fontSlot = fontSlot,
            posX = posX,
            posY = posY,
            clockColorRgb565 = clockColor,
            metricX = metricX,
            metricY = metricY
        )
    }

    private fun buildRawCargoPacket(
        facility: Int,
        code: Int,
        transferless: Boolean,
        dataLength: Int,
        arguments: ByteArray
    ): ByteArray {
        val encodedCode = (code and 0x7F) or ((if (transferless) 1 else 0) shl 7)
        val result = ByteArray(8 + arguments.size)
        val magic = CommandPacketHeader.MAGIC.toInt()
        result[0] = (magic and 0xFF).toByte()
        result[1] = ((magic shr 8) and 0xFF).toByte()
        result[2] = encodedCode.toByte()
        result[3] = (facility and 0xFF).toByte()
        result[4] = (dataLength and 0xFF).toByte()
        result[5] = ((dataLength shr 8) and 0xFF).toByte()
        result[6] = ((dataLength shr 16) and 0xFF).toByte()
        result[7] = ((dataLength shr 24) and 0xFF).toByte()
        arguments.copyInto(result, 8)
        return result
    }

    fun buildSetConfigPacket(config: MeTileCustomConfig): ByteArray =
        buildRawCargoPacket(
            facility = FACILITY_CUSTOM,
            code = CODE_METILE_CFG,
            transferless = false,
            dataLength = 0,
            arguments = config.toPayloadBytes()
        )

    /** Builds the 16-byte packet for Custom_SetAnimConfig (0xFE03). */
    fun buildSetAnimConfigPacket(
        active: Boolean,
        frameCount: Int,
        intervalTicks: Int = 25
    ): ByteArray {
        val args = ByteBuffer.allocate(8).order(ByteOrder.LITTLE_ENDIAN)
        args.putInt(if (active) MAGIC_MANI else 0)
        args.put(frameCount.coerceIn(0, MAX_ANIM_FRAMES).toByte())
        args.put(0.toByte())
        args.putShort(intervalTicks.coerceAtLeast(MIN_ANIM_INTERVAL).toShort())
        return buildRawCargoPacket(
            facility = FACILITY_CUSTOM,
            code = CODE_SET_ANIM_CFG,
            transferless = false,
            dataLength = 0,
            arguments = args.array()
        )
    }

    /**
     * Returns true iff [firmwareVersion] represents custom Band 2 firmware >= 2.0.5202.7
     * (with safe PSRAM animated wallpaper support).
     */
    fun supportsAnimatedMeTile(firmwareVersion: String?): Boolean {
        if (firmwareVersion.isNullOrBlank()) return false
        val quad = parseVersionQuad(firmwareVersion) ?: return false
        return compareVersionQuads(quad, intArrayOf(2, 0, 5202, 7)) >= 0
    }

    /**
     * Returns true iff [firmwareVersion] represents custom Band 2 firmware >= 2.0.5202.2.
     * Stock firmware (e.g. "2.0.5202.0" or "2.0.5202.0 26 R") and 2.0.5202.1 return false.
     */
    fun supportsCustomMeTile(firmwareVersion: String?): Boolean {
        if (firmwareVersion.isNullOrBlank()) return false
        val quad = parseVersionQuad(firmwareVersion) ?: return false
        return compareVersionQuads(quad, intArrayOf(2, 0, 5202, 2)) >= 0
    }

    fun supportsSplitMetric(version: String?): Boolean =
        version?.let(::parseVersionQuad)?.let { compareVersionQuads(it, intArrayOf(2, 0, 5202, 13)) >= 0 } == true

    fun supportsMetricTranslation(version: String?): Boolean =
        version?.let(::parseVersionQuad)?.let { compareVersionQuads(it, intArrayOf(2, 0, 5202, 15)) >= 0 } == true

    fun supportsOnWristAutoSleep(version: String?): Boolean =
        version?.let(::parseVersionQuad)?.let { compareVersionQuads(it, intArrayOf(2, 0, 5202, 18)) >= 0 } == true

    data class AutoSleepStatus(
        val configured: Boolean,
        val enabled: Boolean,
        val allowDaytime: Boolean,
        val startEpochs: Int,
        val stopEpochs: Int,
        val autoOwned: Boolean,
        val asleepStreak: Int,
        val awakeStreak: Int,
        val isSleeping: Boolean,
        val offWrist: Boolean,
        val lastClass: Int,
        val autoStarts: Int,
        val autoStops: Int
    )

    fun buildSetAutoSleepPacket(
        enabled: Boolean,
        allowDaytime: Boolean = false,
        startEpochs: Int = 30,
        stopEpochs: Int = 10,
        action: Int = 0
    ): ByteArray {
        val flags = (if (enabled) 1 else 0) or (if (allowDaytime) 2 else 0)
        val magic = if (enabled || action != 0) AUTOSLEEP_MAGIC else 0
        val args = ByteBuffer.allocate(CONFIG_SIZE).order(ByteOrder.LITTLE_ENDIAN)
            .putInt(magic)
            .put(flags.toByte())
            .put(startEpochs.coerceIn(1, 255).toByte())
            .put(stopEpochs.coerceIn(1, 255).toByte())
            .put(0.toByte())
            .put(action.toByte())
            .put(0.toByte())
            .put(0.toByte())
            .put(0.toByte())
            .putShort(0)
            .putShort(0)
            .array()
        return ByteBuffer.allocate(8 + CONFIG_SIZE).order(ByteOrder.LITTLE_ENDIAN)
            .putShort(0x2EF9.toShort())
            .putShort(0xFE06.toShort())
            .putInt(0)
            .put(args)
            .array()
    }

    fun unpackAutoSleepStatus(bytes: ByteArray): AutoSleepStatus? {
        if (bytes.size < CONFIG_SIZE) return null
        val buf = ByteBuffer.wrap(bytes, 0, CONFIG_SIZE).order(ByteOrder.LITTLE_ENDIAN)
        val magic = buf.int
        val flags = buf.get().toInt() and 0xFF
        val startEp = buf.get().toInt() and 0xFF
        val stopEp = buf.get().toInt() and 0xFF
        val autoOwned = (buf.get().toInt() and 0xFF) != 0
        buf.get() // pending_action
        val asleepStreak = buf.get().toInt() and 0xFF
        val awakeStreak = buf.get().toInt() and 0xFF
        val lastEp = buf.get().toInt() and 0xFF
        val autoStarts = buf.short.toInt() and 0xFFFF
        val autoStops = buf.short.toInt() and 0xFFFF
        val configured = magic == AUTOSLEEP_MAGIC
        return AutoSleepStatus(
            configured = configured,
            enabled = configured && (flags and 1) != 0,
            allowDaytime = (flags and 2) != 0,
            startEpochs = if (startEp == 0) 30 else startEp,
            stopEpochs = if (stopEp == 0) 10 else stopEp,
            autoOwned = autoOwned,
            asleepStreak = asleepStreak,
            awakeStreak = awakeStreak,
            isSleeping = (lastEp and 0x40) != 0,
            offWrist = (lastEp and 0x80) != 0,
            lastClass = lastEp and 0x0F,
            autoStarts = autoStarts,
            autoStops = autoStops
        )
    }

    fun parseVersionQuad(version: String): IntArray? {
        val token = version.trim().split(Regex("\\s+")).firstOrNull() ?: return null
        val parts = token.split(".")
        if (parts.size < 4) return null
        val nums = IntArray(4)
        for (i in 0 until 4) {
            nums[i] = parts[i].toIntOrNull() ?: return null
        }
        // MicrosoftBand2BleClient formats App version as "major.minor.revision.build" (e.g. "2.0.7.5202")
        // whereas standard Band quads are "major.minor.build.revision" (e.g. "2.0.5202.7").
        // Normalize both into [major, minor, build, revision].
        if (nums[2] < 1000 && nums[3] >= 1000) {
            val rev = nums[2]
            nums[2] = nums[3]
            nums[3] = rev
        }
        return nums
    }

    fun compareVersionQuads(a: IntArray, b: IntArray): Int {
        for (i in 0 until 4) {
            if (a[i] != b[i]) return a[i].compareTo(b[i])
        }
        return 0
    }

    /** Converts 24/32-bit ARGB color to 16-bit RGB565. */
    fun argbToRgb565(argb: Int): Int {
        val r = (argb shr 16) and 0xFF
        val g = (argb shr 8) and 0xFF
        val b = argb and 0xFF
        return ((r shr 3) shl 11) or ((g shr 2) shl 5) or (b shr 3)
    }

    /** Converts 16-bit RGB565 to opaque 32-bit ARGB (0xFFRRGGBB). */
    fun rgb565ToArgb(rgb565: Int): Int {
        val r5 = (rgb565 shr 11) and 0x1F
        val g6 = (rgb565 shr 5) and 0x3F
        val b5 = rgb565 and 0x1F
        val r = (r5 shl 3) or (r5 shr 2)
        val g = (g6 shl 2) or (g6 shr 4)
        val b = (b5 shl 3) or (b5 shr 2)
        return (0xFF shl 24) or (r shl 16) or (g shl 8) or b
    }

    /** Parses "#RRGGBB" or "RRGGBB" into opaque 32-bit ARGB, or null if invalid. */
    fun parseHexColor(hex: String): Int? {
        val clean = hex.trim().removePrefix("#")
        if (clean.length != 6) return null
        val rgb = clean.toIntOrNull(16) ?: return null
        return (0xFF shl 24) or (rgb and 0xFFFFFF)
    }

    /** Formats a 32-bit ARGB color as "#RRGGBB" uppercase. */
    fun formatHexColor(argb: Int): String =
        "#%06X".format(argb and 0xFFFFFF)
}
