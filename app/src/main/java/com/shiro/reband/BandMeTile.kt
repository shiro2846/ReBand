package com.shiro.reband

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.ColorSpace
import android.graphics.ImageDecoder
import android.graphics.LinearGradient
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RadialGradient
import android.graphics.Shader
import android.media.ExifInterface
import android.net.Uri
import android.os.Build
import android.util.Size
import java.io.File
import java.io.IOException

/**
 * Microsoft Band 2 — Me-Tile Wallpaper Processing & Command Generation
 * ======================================================================
 * Ported from official decompiled assemblies:
 *   - Microsoft.Band.Bgr565Pbgra32ConversionStream.cs
 *   - Microsoft.Band.BandClient.cs (SetMeTileImageInternal, ClearMeTileImageInternal)
 *   - Microsoft.Band.DeviceCommands.cs (CargoFireballUIWriteMeTileImageWithID, CargoFireballUIClearMeTileImage)
 *
 * Screen Resolutions:
 *   - Microsoft Band 2 (Envoy): 310 x 128 (79,360 bytes at 16bpp)
 *   - Microsoft Band 1 (Cargo): 310 x 102 (63,240 bytes at 16bpp)
 *
 * Pixel Format:
 *   16-bit BGR565 in Little-Endian byte order:
 *     - Bits 0..4:   Blue  (5 bits, 0..31)
 *     - Bits 5..10:  Green (6 bits, 0..63)
 *     - Bits 11..15: Red   (5 bits, 0..31)
 */
object BandMeTile {

    const val BAND2_ME_TILE_WIDTH = 310
    const val BAND2_ME_TILE_HEIGHT = 128
    const val BAND2_ME_TILE_BYTE_COUNT = BAND2_ME_TILE_WIDTH * BAND2_ME_TILE_HEIGHT * 2 // 79,360 bytes

    const val BAND1_ME_TILE_WIDTH = 310
    const val BAND1_ME_TILE_HEIGHT = 102
    const val BAND1_ME_TILE_BYTE_COUNT = BAND1_ME_TILE_WIDTH * BAND1_ME_TILE_HEIGHT * 2 // 63,240 bytes

    /**
     * Converts an Android [Bitmap] into 16-bit Little-Endian BGR565 raw bytes
     * scaled to the specified width and height (defaults to Microsoft Band 2 dimensions).
     */
    fun bitmapToBgr565(
        bitmap: Bitmap,
        targetWidth: Int = BAND2_ME_TILE_WIDTH,
        targetHeight: Int = BAND2_ME_TILE_HEIGHT
    ): ByteArray {
        val scaled = if (bitmap.width != targetWidth || bitmap.height != targetHeight) {
            Bitmap.createScaledBitmap(bitmap, targetWidth, targetHeight, true)
        } else {
            bitmap
        }

        val pixels = IntArray(targetWidth * targetHeight)
        scaled.getPixels(pixels, 0, targetWidth, 0, 0, targetWidth, targetHeight)

        val bgrBytes = ByteArray(targetWidth * targetHeight * 2)
        var byteIdx = 0

        for (p in pixels) {
            val r = (p shr 16) and 0xFF
            val g = (p shr 8) and 0xFF
            val b = p and 0xFF

            val r5 = r shr 3
            val g6 = g shr 2
            val b5 = b shr 3

            // 16-bit BGR565: [r: 5 bits][g: 6 bits][b: 5 bits]
            val bgr16 = (r5 shl 11) or (g6 shl 5) or b5

            // Little-Endian
            bgrBytes[byteIdx++] = (bgr16 and 0xFF).toByte()
            bgrBytes[byteIdx++] = ((bgr16 shr 8) and 0xFF).toByte()
        }

        return bgrBytes
    }

    fun bitmapToBgr565(
        bitmap: Bitmap,
        bandClass: BandClass
    ): ByteArray = bitmapToBgr565(bitmap, bandClass.meTileWidth, bandClass.meTileHeight)

    /**
     * Builds the complete packet sequence (CommandPacket + Data payload)
     * for FireballUI_WriteMeTileImageWithID (Facility 0xC3, Code 17).
     *
     * @param imageBytes 16-bit BGR565 image bytes (63,240 bytes for Band 1, 79,360 bytes for Band 2)
     * @param imageId Custom identifier (0xFFFFFFFF / -1 for default)
     */
    fun buildWriteMeTilePacket(
        imageBytes: ByteArray,
        imageId: Int = -1
    ): ByteArray {
        val resolvedId = if (imageId == -1) {
            (System.currentTimeMillis() and 0x7FFFFFFF).toInt().coerceAtLeast(1)
        } else {
            imageId
        }
        val cmd = CommandPacket(
            facility = Facility.ModuleFireballUI,
            code = 17,
            transferless = false,
            dataLength = imageBytes.size,
            arguments = int32le(resolvedId)
        )
        return cmd.toBytes() + imageBytes
    }

    /**
     * Builds the CommandPacket to clear the Me-Tile custom wallpaper
     * and reset to the default theme (Facility 0xC3, Code 6).
     */
    fun buildClearMeTilePacket(): ByteArray {
        val cmd = CommandPacket(
            facility = Facility.ModuleFireballUI,
            code = 6,
            transferless = false,
            dataLength = 0,
            arguments = ByteArray(0)
        )
        return cmd.toBytes()
    }

    /**
     * Extracts the exact region from [source] given interactive pan/zoom parameters
     * for any target resolution (e.g. 310×102 for Band 1, 310×128 for Band 2).
     */
    fun cropToWallpaper(
        source: Bitmap,
        scale: Float,
        offsetX: Float,
        offsetY: Float,
        viewportWidth: Float,
        viewportHeight: Float,
        targetWidth: Int = BAND2_ME_TILE_WIDTH,
        targetHeight: Int = BAND2_ME_TILE_HEIGHT
    ): Bitmap {
        val result = Bitmap.createBitmap(
            targetWidth,
            targetHeight,
            Bitmap.Config.ARGB_8888
        )
        val canvas = Canvas(result)
        canvas.drawColor(Color.BLACK)

        val safeVpW = if (viewportWidth > 0f) viewportWidth else targetWidth.toFloat()
        val safeVpH = if (viewportHeight > 0f) viewportHeight else targetHeight.toFloat()

        val targetFactor = targetWidth.toFloat() / safeVpW
        val finalScale = scale * targetFactor
        val scaledW = source.width * finalScale
        val scaledH = source.height * finalScale

        // Safely clamp offsets to prevent black voids if unconstrained offsets are passed
        val maxX = kotlin.math.max(0f, (scaledW - targetWidth) / 2f)
        val maxY = kotlin.math.max(0f, (scaledH - targetHeight) / 2f)
        val clampedOffsetX = (offsetX * targetFactor).coerceIn(-maxX, maxX)
        val clampedOffsetY = (offsetY * targetFactor).coerceIn(-maxY, maxY)

        // Center of the source in target coordinates
        val finalTx = (targetWidth / 2f) + clampedOffsetX - (scaledW / 2f)
        val finalTy = (targetHeight / 2f) + clampedOffsetY - (scaledH / 2f)

        val matrix = Matrix().apply {
            postScale(finalScale, finalScale)
            postTranslate(finalTx, finalTy)
        }
        val paint = Paint(Paint.FILTER_BITMAP_FLAG or Paint.ANTI_ALIAS_FLAG)
        canvas.drawBitmap(source, matrix, paint)
        return result
    }

    /**
     * Backward-compatible helper extracting 310×128 region for Microsoft Band 2.
     */
    fun cropToBand2Wallpaper(
        source: Bitmap,
        scale: Float,
        offsetX: Float,
        offsetY: Float,
        viewportWidth: Float,
        viewportHeight: Float
    ): Bitmap = cropToWallpaper(
        source, scale, offsetX, offsetY, viewportWidth, viewportHeight,
        BAND2_ME_TILE_WIDTH, BAND2_ME_TILE_HEIGHT
    )

    /**
     * Center-crops [source] directly to the specified target dimensions maintaining aspect ratio.
     */
    fun centerCropToWallpaper(
        source: Bitmap,
        targetW: Int = BAND2_ME_TILE_WIDTH,
        targetH: Int = BAND2_ME_TILE_HEIGHT
    ): Bitmap {
        val srcRatio = source.width.toFloat() / source.height
        val targetRatio = targetW.toFloat() / targetH

        val (cropW, cropH) = if (srcRatio > targetRatio) {
            val w = (source.height * targetRatio).toInt().coerceIn(1, source.width)
            Pair(w, source.height)
        } else {
            val h = (source.width / targetRatio).toInt().coerceIn(1, source.height)
            Pair(source.width, h)
        }

        val cropX = ((source.width - cropW) / 2).coerceAtLeast(0)
        val cropY = ((source.height - cropH) / 2).coerceAtLeast(0)

        val cropped = Bitmap.createBitmap(source, cropX, cropY, cropW, cropH)
        return if (cropW != targetW || cropH != targetH) {
            Bitmap.createScaledBitmap(cropped, targetW, targetH, true)
        } else {
            cropped
        }
    }

    /**
     * Center-crops [source] directly to 310×128 maintaining original aspect ratio.
     */
    fun centerCropToBand2(source: Bitmap): Bitmap =
        centerCropToWallpaper(source, BAND2_ME_TILE_WIDTH, BAND2_ME_TILE_HEIGHT)

    /**
     * Decodes a single wallpaper frame using the phone's available image codecs.
     *
     * The cache file gives the platform decoder and the legacy fallback seekable access
     * without reopening the content URI.
     */
    fun loadSafeScaledBitmap(context: Context, uri: Uri, maxDimension: Int = 2048): Bitmap {
        require(maxDimension > 0)
        val resolver = context.contentResolver
        val tempFile = File.createTempFile("metile_crop_", ".tmp", context.cacheDir)
        try {
            val streamCopied = resolver.openInputStream(uri)?.use { input ->
                tempFile.outputStream().use { output ->
                    input.copyTo(output)
                }
                true
            } ?: false

            if (!streamCopied || tempFile.length() == 0L) {
                throw IOException("Unable to read image bytes from URI: $uri")
            }

            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                try {
                    return ImageDecoder.decodeBitmap(ImageDecoder.createSource(tempFile)) { decoder, info, _ ->
                        decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
                        decoder.setTargetColorSpace(ColorSpace.get(ColorSpace.Named.SRGB))
                        val size = boundedImageSize(info.size.width, info.size.height, maxDimension)
                        if (size != info.size) decoder.setTargetSize(size.width, size.height)
                    }
                } catch (_: ImageDecoder.DecodeException) {
                    // Let the legacy path try images its decoder can still read.
                }
            }

            // Step 1: Query image dimensions
            val options = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeFile(tempFile.absolutePath, options)

            val width = options.outWidth
            val height = options.outHeight
            if (width <= 0 || height <= 0) {
                throw IOException("Invalid image dimensions (${width}x${height}) for URI: $uri")
            }

            // Step 2: Compute downsampling power-of-2 factor
            var inSampleSize = 1
            if (width > maxDimension || height > maxDimension) {
                val halfHeight = height / 2
                val halfWidth = width / 2
                while ((halfHeight / inSampleSize) >= maxDimension || (halfWidth / inSampleSize) >= maxDimension) {
                    inSampleSize *= 2
                }
            }

            // Step 3: Decode bitmap
            val decodeOptions = BitmapFactory.Options().apply {
                this.inSampleSize = inSampleSize
                inPreferredConfig = Bitmap.Config.ARGB_8888
            }
            val decoded = BitmapFactory.decodeFile(tempFile.absolutePath, decodeOptions)
                ?: throw IOException("Failed to decode image bitmap from: $uri")

            // Step 4: Handle EXIF orientation
            val rotationDegrees = try {
                val exif = ExifInterface(tempFile.absolutePath)
                val orientation = exif.getAttributeInt(
                    ExifInterface.TAG_ORIENTATION,
                    ExifInterface.ORIENTATION_NORMAL
                )
                when (orientation) {
                    ExifInterface.ORIENTATION_ROTATE_90 -> 90
                    ExifInterface.ORIENTATION_ROTATE_180 -> 180
                    ExifInterface.ORIENTATION_ROTATE_270 -> 270
                    else -> 0
                }
            } catch (_: Exception) {
                0
            }

            val oriented = if (rotationDegrees != 0) {
                val m = Matrix().apply { postRotate(rotationDegrees.toFloat()) }
                val rotated = Bitmap.createBitmap(decoded, 0, 0, decoded.width, decoded.height, m, true)
                if (rotated !== decoded) decoded.recycle()
                rotated
            } else {
                decoded
            }
            val size = boundedImageSize(oriented.width, oriented.height, maxDimension)
            if (oriented.width == size.width && oriented.height == size.height) return oriented
            val scaled = Bitmap.createScaledBitmap(oriented, size.width, size.height, true)
            if (scaled !== oriented) oriented.recycle()
            return scaled
        } finally {
            try {
                if (tempFile.exists()) {
                    tempFile.delete()
                }
            } catch (_: Exception) {
            }
        }
    }

    private fun boundedImageSize(width: Int, height: Int, maxDimension: Int): Size {
        val longestSide = maxOf(width, height)
        if (longestSide <= maxDimension) return Size(width, height)
        return Size(
            (width.toLong() * maxDimension / longestSide).toInt().coerceAtLeast(1),
            (height.toLong() * maxDimension / longestSide).toInt().coerceAtLeast(1)
        )
    }

    fun getPresetDrawableId(presetIndex: Int): Int {
        return when (presetIndex % 4) {
            0 -> R.drawable.wallpaper_preset_1
            1 -> R.drawable.wallpaper_preset_2
            2 -> R.drawable.wallpaper_preset_3
            else -> R.drawable.wallpaper_preset_4
        }
    }

    /**
     * Loads the high-resolution open source preset photo from resources
     * ready for interactive 310×128 pan/zoom cropping and flashing.
     */
    fun createSampleWallpaper(context: Context, presetIndex: Int): Bitmap {
        val resId = getPresetDrawableId(presetIndex)
        val opts = BitmapFactory.Options().apply {
            inPreferredConfig = Bitmap.Config.ARGB_8888
        }
        return BitmapFactory.decodeResource(context.resources, resId, opts)
            ?: createSampleWallpaper(presetIndex)
    }

    /**
     * Generates a rich, high-resolution sample image (e.g. 930×384)
     * so users can test the crop workflow immediately without external image files.
     */
    fun createSampleWallpaper(presetIndex: Int): Bitmap {
        val w = 930
        val h = 384
        val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bmp)
        val paint = Paint(Paint.ANTI_ALIAS_FLAG)

        when (presetIndex % 4) {
            0 -> {
                // Synthwave / Cyber Grid
                val grad = LinearGradient(0f, 0f, 0f, h.toFloat(),
                    intArrayOf(Color.rgb(10, 5, 30), Color.rgb(40, 10, 70), Color.rgb(120, 20, 90)),
                    null, Shader.TileMode.CLAMP)
                paint.shader = grad
                canvas.drawRect(0f, 0f, w.toFloat(), h.toFloat(), paint)
                paint.shader = null

                // Neon Sun
                paint.color = Color.rgb(255, 110, 50)
                canvas.drawCircle(w / 2f, h * 0.55f, 75f, paint)

                // Grid lines
                paint.color = Color.argb(120, 0, 230, 255)
                paint.strokeWidth = 2f
                val horizonY = h * 0.65f
                for (x in -w..(w * 2) step 40) {
                    canvas.drawLine(w / 2f, horizonY, x.toFloat(), h.toFloat(), paint)
                }
                for (y in horizonY.toInt()..h step 20) {
                    canvas.drawLine(0f, y.toFloat(), w.toFloat(), y.toFloat(), paint)
                }
            }
            1 -> {
                // Sunset Dunes
                val grad = LinearGradient(0f, 0f, 0f, h.toFloat(),
                    intArrayOf(Color.rgb(255, 94, 98), Color.rgb(255, 153, 102), Color.rgb(60, 20, 60)),
                    null, Shader.TileMode.CLAMP)
                paint.shader = grad
                canvas.drawRect(0f, 0f, w.toFloat(), h.toFloat(), paint)
                paint.shader = null

                // Sun
                paint.color = Color.rgb(255, 230, 150)
                canvas.drawCircle(w * 0.68f, h * 0.38f, 50f, paint)

                // Dune 1
                paint.color = Color.rgb(140, 40, 75)
                val path1 = Path().apply {
                    moveTo(0f, h.toFloat())
                    lineTo(0f, h * 0.65f)
                    quadTo(w * 0.3f, h * 0.45f, w * 0.65f, h * 0.75f)
                    quadTo(w * 0.85f, h * 0.85f, w.toFloat(), h * 0.6f)
                    lineTo(w.toFloat(), h.toFloat())
                    close()
                }
                canvas.drawPath(path1, paint)

                // Dune 2 (front)
                paint.color = Color.rgb(45, 15, 40)
                val path2 = Path().apply {
                    moveTo(0f, h.toFloat())
                    lineTo(0f, h * 0.82f)
                    quadTo(w * 0.4f, h * 0.62f, w.toFloat(), h * 0.88f)
                    lineTo(w.toFloat(), h.toFloat())
                    close()
                }
                canvas.drawPath(path2, paint)
            }
            2 -> {
                // Deep Space Cosmic Nebula
                paint.color = Color.rgb(8, 8, 18)
                canvas.drawRect(0f, 0f, w.toFloat(), h.toFloat(), paint)

                // Nebula glow
                val radGrad = RadialGradient(w * 0.45f, h * 0.45f, 260f,
                    intArrayOf(Color.argb(160, 150, 40, 255), Color.argb(120, 0, 180, 255), Color.TRANSPARENT),
                    null, Shader.TileMode.CLAMP)
                paint.shader = radGrad
                canvas.drawCircle(w * 0.45f, h * 0.45f, 260f, paint)
                paint.shader = null

                // Stars
                val rnd = java.util.Random(42)
                paint.color = Color.WHITE
                for (i in 0 until 180) {
                    val sx = rnd.nextFloat() * w
                    val sy = rnd.nextFloat() * h
                    val sr = rnd.nextFloat() * 2.5f + 0.5f
                    paint.alpha = rnd.nextInt(180) + 75
                    canvas.drawCircle(sx, sy, sr, paint)
                }
            }
            else -> {
                // Abstract Geometric Facets
                val grad = LinearGradient(0f, 0f, w.toFloat(), h.toFloat(),
                    intArrayOf(Color.rgb(18, 30, 49), Color.rgb(32, 58, 67), Color.rgb(15, 32, 39)),
                    null, Shader.TileMode.CLAMP)
                paint.shader = grad
                canvas.drawRect(0f, 0f, w.toFloat(), h.toFloat(), paint)
                paint.shader = null

                paint.color = Color.argb(80, 0, 230, 180)
                val p = Path().apply {
                    moveTo(w * 0.15f, 0f)
                    lineTo(w * 0.5f, h.toFloat())
                    lineTo(w * 0.35f, h.toFloat())
                    lineTo(0f, h * 0.3f)
                    close()
                }
                canvas.drawPath(p, paint)

                paint.color = Color.argb(90, 0, 150, 255)
                val p2 = Path().apply {
                    moveTo(w * 0.45f, 0f)
                    lineTo(w * 0.85f, h.toFloat())
                    lineTo(w * 0.7f, h.toFloat())
                    lineTo(w * 0.3f, 0f)
                    close()
                }
                canvas.drawPath(p2, paint)
            }
        }

        return bmp
    }
}
