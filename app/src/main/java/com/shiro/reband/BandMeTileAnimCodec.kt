package com.shiro.reband

import android.graphics.Bitmap
import kotlin.math.roundToInt
import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder

/**
 * B2AN (Band 2 Animated) Codec — 256-color RGB565 Palette + RLE + Skip-Unchanged Delta.
 *
 * Matches the Thumb-2 decoder in custom firmware >= 2.0.5202.12 (hook_metile_timer):
 *   Header (528 bytes):
 *     +0x000 uint32_le magic          = 0x4E413242 ("B2AN")
 *     +0x004 uint16_le frame_count    = 2..60
 *     +0x006 uint16_le interval_ticks = >= 6 (.16 supports 2)
 *     +0x008 uint16_le cur_frame      = frame_count - 1
 *     +0x00A uint16_le reserved       = 0
 *     +0x00C uint32_le total_bytes
 *     +0x010 uint16_le palette[256]   (512 bytes RGB565)
 *   Offset table (+0x210):
 *     uint32_le frame_offset[frame_count]
 *   Opcode stream per frame (decoded into 310x128 RGB565 framebuffer 0xA217B370):
 *     0x00       : End of Frame
 *     0x01..0x7F : Skip N unchanged pixels
 *     0x80..0xBF : RLE repeat ((op & 0x3F) + 1) of pal[next_byte]
 *     0xC0..0xFF : Literal run ((op & 0x3F) + 1) of palette indices
 */
object BandMeTileAnimCodec {

    const val B2AN_MAGIC = 0x4E413242 // "B2AN" LE
    const val FRAME_IDX_B2AN_STREAM = 0xFF
    const val MAX_B2AN_FRAMES = 60
    const val MIN_B2AN_INTERVAL = 6
    const val MAX_B2AN_BYTES = 0x150000 // 1,376,256 bytes (PSRAM 0xA2280000..0xA23CFFFF)
    const val PIXEL_COUNT = BandMeTile.BAND2_ME_TILE_WIDTH * BandMeTile.BAND2_ME_TILE_HEIGHT // 39,680

    fun supportsB2an(firmwareVersion: String?): Boolean {
        if (firmwareVersion.isNullOrBlank()) return false
        val quad = BandMeTileCustom.parseVersionQuad(firmwareVersion) ?: return false
        return BandMeTileCustom.compareVersionQuads(quad, intArrayOf(2, 0, 5202, 12)) >= 0
    }

    // Approximate preview cadence only. The device schedules in UI events, not milliseconds.
    const val ESTIMATED_TICK_MS = 30

    fun minimumTicks(version: String?): Int {
        val quad = version?.let(BandMeTileCustom::parseVersionQuad)
        return when {
            quad != null && quad[0] == 2 && quad[1] == 0 && quad[2] == 5202 && quad[3] >= 16 -> 2
            supportsB2an(version) -> MIN_B2AN_INTERVAL
            else -> BandMeTileCustom.MIN_ANIM_INTERVAL
        }
    }

    data class Timing(val count: Int, val ticks: Int) {
        val delayMs get() = ticks * ESTIMATED_TICK_MS
    }

    fun timing(durationMs: Int, version: String?): Timing {
        require(durationMs > 0)
        val minTicks = minimumTicks(version)
        val limit = if (supportsB2an(version)) MAX_B2AN_FRAMES else BandMeTileCustom.MAX_ANIM_FRAMES
        val totalTicks = durationMs.toDouble() / ESTIMATED_TICK_MS
        val count = (totalTicks / minTicks).roundToInt().coerceIn(2, limit)
        return Timing(count, (totalTicks / count).roundToInt().coerceIn(minTicks, 65535))
    }

    /** Builds a 256-color RGB565 global palette using 5-5-5 histogram popularity + uniform coverage. */
    private fun buildGlobalPalette(framesRgb565: List<ShortArray>): ShortArray {
        val hist = IntArray(32768) // 5-5-5 RGB buckets
        for (frame in framesRgb565) {
            var i = 0
            while (i < frame.size) {
                val c = frame[i].toInt() and 0xFFFF
                val r5 = (c ushr 11) and 0x1F
                val g5 = (c ushr 6) and 0x1F
                val b5 = c and 0x1F
                hist[(r5 shl 10) or (g5 shl 5) or b5]++
                i++ // Include one-pixel details even when they only occur in odd columns.
            }
        }
        // Collect non-zero buckets in a single pass and sort once by count descending (O(k log k))
        val nonZero = ArrayList<Int>(4096)
        for (b in 0 until 32768) {
            if (hist[b] > 0) nonZero.add(b)
        }
        nonZero.sortByDescending { hist[it] }
        val limit = minOf(256, nonZero.size)
        val palette = ShortArray(256)
        for (i in 0 until limit) {
            val b = nonZero[i]
            val r5 = (b ushr 10) and 0x1F
            val g5 = (b ushr 5) and 0x1F
            val g6 = (g5 shl 1) or (g5 ushr 4)
            val b5 = b and 0x1F
            palette[i] = ((r5 shl 11) or (g6 shl 5) or b5).toShort()
        }
        return palette
    }

    /** Quantizes all frames to 8-bit palette indices using a fast cached 5-5-5 lookup table. */
    private fun quantizeFrames(framesRgb565: List<ShortArray>, palette: ShortArray): List<ByteArray> {
        val lut = IntArray(32768) { -1 }
        val palR = IntArray(256)
        val palG = IntArray(256)
        val palB = IntArray(256)
        for (i in 0 until 256) {
            val c = palette[i].toInt() and 0xFFFF
            palR[i] = (c ushr 11) and 0x1F
            palG[i] = (c ushr 6) and 0x1F
            palB[i] = c and 0x1F
        }

        fun nearest(r5: Int, g5: Int, b5: Int): Int {
            val key = (r5 shl 10) or (g5 shl 5) or b5
            val cached = lut[key]
            if (cached >= 0) return cached
            var bestI = 0
            var bestD = Int.MAX_VALUE
            for (i in 0 until 256) {
                val dr = r5 - palR[i]
                val dg = g5 - palG[i]
                val db = b5 - palB[i]
                val d = dr * dr + dg * dg * 2 + db * db
                if (d < bestD) {
                    bestD = d
                    bestI = i
                    if (d == 0) break
                }
            }
            lut[key] = bestI
            return bestI
        }

        return framesRgb565.map { frame ->
            val out = ByteArray(frame.size)
            for (i in frame.indices) {
                val c = frame[i].toInt() and 0xFFFF
                out[i] = nearest((c ushr 11) and 0x1F, (c ushr 6) and 0x1F, c and 0x1F).toByte()
            }
            out
        }
    }

    private fun encodeFrameStream(cur: ByteArray, prev: ByteArray?): ByteArray {
        val out = ByteArrayOutputStream(cur.size / 4)
        var i = 0
        val n = cur.size
        while (i < n) {
            // 1. Skip unchanged pixels (delta frame only)
            if (prev != null && cur[i] == prev[i]) {
                var run = 0
                while (i + run < n && run < 127 && cur[i + run] == prev[i + run]) {
                    run++
                }
                out.write(run) // 0x01..0x7F
                i += run
                continue
            }
            // 2. RLE repeat run (length >= 3)
            val v = cur[i]
            var rep = 1
            while (i + rep < n && rep < 64 && cur[i + rep] == v) {
                rep++
            }
            if (rep >= 3) {
                out.write(0x80 or (rep - 1))
                out.write(v.toInt() and 0xFF)
                i += rep
                continue
            }
            // 3. Literal run until next skip (>=2) or next RLE (>=3)
            val litStart = i
            var litLen = 0
            while (i + litLen < n && litLen < 64) {
                val pos = i + litLen
                if (prev != null && pos + 1 < n && cur[pos] == prev[pos] && cur[pos + 1] == prev[pos + 1]) {
                    break
                }
                if (pos + 2 < n && cur[pos] == cur[pos + 1] && cur[pos] == cur[pos + 2]) {
                    break
                }
                litLen++
            }
            if (litLen == 0) litLen = 1
            out.write(0xC0 or (litLen - 1))
            out.write(cur, litStart, litLen)
            i += litLen
        }
        out.write(0x00) // EOF
        return out.toByteArray()
    }

    /** Encodes a list of 310x128 RGB565 frames into a single B2AN binary blob. */
    fun encodeB2anFromRgb565(
        framesRgb565: List<ShortArray>,
        intervalTicks: Int = 10,
        minTicks: Int = MIN_B2AN_INTERVAL
    ): ByteArray {
        require(framesRgb565.size in 2..MAX_B2AN_FRAMES) {
            "B2AN requires 2..$MAX_B2AN_FRAMES frames (got ${framesRgb565.size})"
        }
        require(framesRgb565.all { it.size == PIXEL_COUNT })
        val palette = buildGlobalPalette(framesRgb565)
        val indexed = quantizeFrames(framesRgb565, palette)

        // If the PSRAM budget is exceeded, resample the whole loop, retaining its
        // duration. Rebuild deltas against the frames that will actually be shown.
        var count = indexed.size
        val ticks = intervalTicks.coerceIn(minTicks, 65535)
        while (true) {
            val frames = List(count) { indexed[it * indexed.size / count] }
            val streams = frames.mapIndexed { i, frame -> encodeFrameStream(frame, frames.getOrNull(i - 1)) }
            val size = 0x210 + 4 * count + streams.sumOf { it.size }
            if (size <= MAX_B2AN_BYTES) {
                val interval = (ticks.toDouble() * indexed.size / count).roundToInt().coerceAtMost(65535)
                return pack(palette, streams, size, interval)
            }
            check(count > 2)
            count = (count * MAX_B2AN_BYTES / size).coerceIn(2, count - 1)
        }
    }

    private fun pack(palette: ShortArray, streams: List<ByteArray>, cursor: Int, ticks: Int): ByteArray {
        val out = ByteArray(cursor)
        val bb = ByteBuffer.wrap(out).order(ByteOrder.LITTLE_ENDIAN)
        bb.putInt(B2AN_MAGIC)
        bb.putShort(streams.size.toShort())
        bb.putShort(ticks.toShort())
        bb.putShort(streams.lastIndex.toShort()) // timer increments BEFORE decoding the first keyframe
        bb.putShort(0) // reserved
        bb.putInt(cursor) // total_bytes
        for (c in palette) bb.putShort(c)
        var offset = 0x210 + 4 * streams.size
        for (stream in streams) {
            bb.putInt(offset)
            stream.copyInto(out, offset)
            offset += stream.size
        }
        return out
    }

    /** Converts Bitmaps (310x128) to B2AN binary blob. */
    fun encodeBitmapsToB2an(frames: List<Bitmap>, intervalTicks: Int, firmware: String): ByteArray {
        val rgb565Frames = frames.map { bmp ->
            val raw = BandMeTile.bitmapToBgr565(
                bmp,
                BandMeTile.BAND2_ME_TILE_WIDTH,
                BandMeTile.BAND2_ME_TILE_HEIGHT
            )
            val s = ShortArray(PIXEL_COUNT)
            ByteBuffer.wrap(raw).order(ByteOrder.LITTLE_ENDIAN).asShortBuffer().get(s)
            s
        }
        return encodeB2anFromRgb565(rgb565Frames, intervalTicks, minimumTicks(firmware))
    }

    /** Use the actual fitted stream for both the upload and activation commands. */
    fun header(blob: ByteArray): Timing {
        require(blob.size in 0x210..MAX_B2AN_BYTES)
        val bb = ByteBuffer.wrap(blob).order(ByteOrder.LITTLE_ENDIAN)
        require(bb.int == B2AN_MAGIC && bb.getInt(12) == blob.size)
        val count = bb.short.toInt() and 0xffff
        val ticks = bb.short.toInt() and 0xffff
        require(count in 2..MAX_B2AN_FRAMES && ticks >= 2 && blob.size > 0x210 + 4 * count)
        return Timing(count, ticks)
    }

    /** Reference decoder matching the Band 2 Thumb-2 decoder bit-for-bit (for unit testing). */
    fun decodeFrameInto(b2an: ByteArray, frameIndex: Int, framebuffer: ShortArray) {
        val bb = ByteBuffer.wrap(b2an).order(ByteOrder.LITTLE_ENDIAN)
        require(bb.int == B2AN_MAGIC) { "Invalid B2AN magic" }
        val count = bb.short.toInt() and 0xFFFF
        require(frameIndex in 0 until count) { "frameIndex out of bounds" }
        val palette = ShortArray(256)
        bb.position(0x10)
        for (i in 0 until 256) palette[i] = bb.short
        bb.position(0x210 + frameIndex * 4)
        var src = bb.int
        var dst = 0
        while (src < b2an.size && dst < framebuffer.size) {
            val op = b2an[src++].toInt() and 0xFF
            when {
                op == 0 -> break
                op < 0x80 -> dst += op
                op < 0xC0 -> {
                    val run = (op and 0x3F) + 1
                    val col = palette[b2an[src++].toInt() and 0xFF]
                    for (k in 0 until run) {
                        if (dst >= framebuffer.size) break
                        framebuffer[dst++] = col
                    }
                }
                else -> {
                    val run = (op and 0x3F) + 1
                    for (k in 0 until run) {
                        if (dst >= framebuffer.size) break
                        framebuffer[dst++] = palette[b2an[src++].toInt() and 0xFF]
                    }
                }
            }
        }
    }

}
