@file:Suppress("DEPRECATION")

package com.shiro.reband

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Movie
import android.graphics.Paint
import android.graphics.PorterDuff
import android.net.Uri
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.roundToInt
import kotlin.math.sqrt

/** Bounded, uncropped frames. The crop editor and uploader use the very same samples. */
internal class MeTileAnimation(val frames: List<Bitmap>, val ticks: Int) {
    companion object {
        private const val MAX_BYTES = 16 * 1024 * 1024
        private const val MAX_PIXELS = 4096 * 2160
        private const val PREVIEW_PIXELS = 6 * 1024 * 1024 // 24 MiB total for ARGB bitmaps

        /** Sniff the file, since the system picker can return a generic image MIME type. */
        fun load(context: Context, uri: Uri, firmware: String): MeTileAnimation? {
            val input = requireNotNull(context.contentResolver.openInputStream(uri)).buffered()
            return input.use {
                it.mark(32)
                val header = ByteArray(21)
                var size = 0
                while (size < header.size) {
                    val n = it.read(header, size, header.size - size)
                    if (n <= 0) return null
                    size += n
                }
                val gif = header.tag(0) == "GIF8"
                val webp = header.tag(0) == "RIFF" && header.tag(8) == "WEBP" &&
                    header.tag(12) == "VP8X" && header[20].toInt() and 2 != 0
                if (!gif && !webp) return null
                it.reset()
                val output = java.io.ByteArrayOutputStream()
                val buf = ByteArray(16384)
                while (true) {
                    val n = it.read(buf)
                    if (n < 0) break
                    require(output.size() + n <= MAX_BYTES) { "Choose an animation under 16 MB." }
                    output.write(buf, 0, n)
                }
                val bytes = output.toByteArray()
                if (gif) decodeGif(bytes, firmware) else decodeWebP(bytes, firmware)
            }
        }

        private fun ByteArray.tag(at: Int) = String(this, at, 4, Charsets.US_ASCII)
        private fun ByteArray.uint(at: Int, len: Int = 3): Int {
            var result = 0
            for (i in 0 until len) result = result or ((this[at + i].toInt() and 255) shl (8 * i))
            return result
        }

        private fun checkSize(w: Int, h: Int) {
            require(w > 0 && h > 0 && w.toLong() * h <= MAX_PIXELS) { "Choose a smaller animation." }
        }

        private fun sample(
            w: Int, h: Int, duration: Int, firmware: String, draw: (Int, Canvas) -> Unit
        ): MeTileAnimation? {
            checkSize(w, h)
            val timing = BandMeTileAnimCodec.timing(duration, firmware)
            val scale = minOf(1.0, sqrt(PREVIEW_PIXELS.toDouble() / timing.count / w / h))
            val width = (w * scale).roundToInt().coerceAtLeast(1)
            val height = (h * scale).roundToInt().coerceAtLeast(1)
            val frames = List(timing.count) { i ->
                val bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
                val canvas = Canvas(bitmap)
                canvas.drawColor(Color.BLACK)
                canvas.scale(width.toFloat() / w, height.toFloat() / h)
                // Sample inside each interval so exact GIF frame boundaries never repeat the previous frame.
                val timestamp = ((i + 0.5) * duration / timing.count).toInt().coerceAtMost(duration - 1)
                draw(timestamp, canvas)
                bitmap
            }
            if (frames.all { it.sameAs(frames.first()) }) return null
            return MeTileAnimation(frames, timing.ticks)
        }

        private fun decodeGif(bytes: ByteArray, firmware: String): MeTileAnimation? {
            checkSize(bytes.uint(6, 2), bytes.uint(8, 2))
            val movie = Movie.decodeByteArray(bytes, 0, bytes.size) ?: return null
            if (movie.duration() <= 0) return null
            return sample(movie.width(), movie.height(), movie.duration(), firmware) { ms, canvas ->
                movie.setTime(ms)
                movie.draw(canvas, 0f, 0f)
            }
        }

        // AnimatedImageDrawable advances on wall time. Composite WebP subframes in file
        // order instead, so decoding speed and UI scheduling cannot change the loop.
        private fun decodeWebP(bytes: ByteArray, firmware: String): MeTileAnimation? {
            val w = bytes.uint(24) + 1
            val h = bytes.uint(27) + 1
            checkSize(w, h)
            data class Frame(val at: Int, val length: Int, val end: Int)
            val parts = mutableListOf<Frame>()
            var duration = 0
            var pos = 12
            while (pos <= bytes.size - 8) {
                val length = bytes.uint(pos + 4, 4)
                require(length in 0..(bytes.size - pos - 8))
                if (bytes.tag(pos) == "ANMF") {
                    require(length >= 24 && parts.size < 1200)
                    duration = Math.addExact(duration, bytes.uint(pos + 20).coerceAtLeast(10))
                    parts += Frame(pos + 8, length, duration)
                }
                pos += 8 + length + length % 2
            }
            if (parts.size < 2) return null
            val surface = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
            val composite = Canvas(surface)
            val paint = Paint(Paint.FILTER_BITMAP_FLAG)
            var index = -1
            var dispose: android.graphics.Rect? = null
            return sample(w, h, duration, firmware) { ms, canvas ->
                while (index < 0 || parts[index].end <= ms) {
                    val frame = parts[++index]
                    val p = frame.at
                    val x = bytes.uint(p) * 2
                    val y = bytes.uint(p + 3) * 2
                    val fw = bytes.uint(p + 6) + 1
                    val fh = bytes.uint(p + 9) + 1
                    require(x + fw <= w && y + fh <= h)
                    val flags = bytes[p + 15].toInt()
                    val rect = android.graphics.Rect(x, y, x + fw, y + fh)
                    // Wrap a single ANMF payload as a static WebP for Android's image decoder.
                    val payload = frame.length - 16
                    val data = ByteBuffer.allocate(30 + payload).order(ByteOrder.LITTLE_ENDIAN)
                    data.put("RIFF".toByteArray()).putInt(data.capacity() - 8)
                    data.put("WEBPVP8X".toByteArray()).putInt(10).putInt(16)
                    data.put(bytes, p + 6, 6).put(bytes, p + 16, payload)
                    val opts = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                    BitmapFactory.decodeByteArray(data.array(), 0, data.capacity(), opts)
                    require(opts.outWidth == fw && opts.outHeight == fh)
                    val patch = requireNotNull(BitmapFactory.decodeByteArray(data.array(), 0, data.capacity()))
                    fun clear(area: android.graphics.Rect) {
                        composite.save()
                        composite.clipRect(area)
                        composite.drawColor(0, PorterDuff.Mode.CLEAR)
                        composite.restore()
                    }
                    dispose?.let { clear(it) }
                    if (flags and 2 != 0) clear(rect)
                    composite.drawBitmap(patch, x.toFloat(), y.toFloat(), null)
                    patch.recycle()
                    dispose = if (flags and 1 != 0) rect else null
                }
                canvas.drawBitmap(surface, 0f, 0f, paint)
            }
        }
    }
}
