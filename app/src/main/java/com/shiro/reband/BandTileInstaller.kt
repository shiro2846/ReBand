package com.shiro.reband

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.util.Log
import androidx.annotation.RawRes
import java.io.InputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap

/**
 * Microsoft Band 2 — Custom Tile Creator & Installer
 * ====================================================
 * Reverse-engineered from official C# assemblies:
 *   - Microsoft.Band.Tiles.TileData.cs (88-byte descriptor)
 *   - Microsoft.Band.BandIconRleCodec.cs (4-bit alpha RLE codec)
 *   - Microsoft.Band.BandClient.cs (DynamicAppRegisterApp, DynamicPageLayoutSet, InstalledAppListSet)
 *   - Microsoft.Band.DeviceCommands.cs
 *
 * Tile Architecture:
 *   1. Icon Registration: Band tile icon RLE-compressed and sent via DynamicAppRegisterApp (0xD3, 0)
 *   2. Layout Installation: Binary .lblob sent via DynamicPageLayoutSet (0xD5, 0)
 *   3. Strip Configuration: 88-byte TileData descriptor sent via InstalledAppListSet (0xD4, 1)
 */
object BandTileInstaller {

    private var appContext: Context? = null

    fun init(context: Context) {
        appContext = context.applicationContext
    }

    const val TILE_DATA_SIZE = 88
    const val TILE_ICON_SIZE_BAND1 = 46
    const val TILE_ICON_SIZE_BAND2 = 48
    const val TILE_ICON_SIZE = 48
    const val SMALL_ICON_SIZE = 24
    const val MAX_PAGE_LAYOUT_SIZE = 768

    /**
     * Fixed on-wire slot size for a single RLE-encoded tile icon.
     *
     * The official SDK obtains each encoded icon from `BufferServer.GetBuffer(1024)`, whose
     * returned `PooledBuffer.Length` is the *requested allocation size* (1024), not the encoded
     * length — `BufferPool.GetBuffer(size)` constructs `PooledBuffer(this, byte[BufferSize], size)`.
     * `RegisterTileIcons` therefore computes `dataSize = 20 + 1024 * iconCount` and writes
     * `Write(pooledBuffer.Buffer, 0, pooledBuffer.Length)` — a full 1024 bytes per icon.
     * `GetTilesHelper` mirrors this on the read side with `ReadExact(buffer.Buffer, 0, buffer.Length)`.
     *
     * Every icon must be zero-padded to this slot size; sending variable-length icons makes the
     * firmware read subsequent icons from the wrong offsets.
     */
    const val ICON_SLOT_SIZE = 1024

    // Official Microsoft Band Starbucks Tile & Page GUIDs
    val STARBUCKS_TILE_ID: UUID = UUID.fromString("64a29f65-70bb-4f32-99a2-0f250a05d427")
    val STARBUCKS_PAGE_ID: UUID = UUID.fromString("5fe2048d-7336-684f-901d-dda85118c509")

    // Dedicated ReBand Loyalty Cards custom tile GUID (separate from Starbucks, holds up to 8 cards)
    val LOYALTY_CARDS_TILE_ID: UUID = UUID.fromString("a1b2c3d4-7f10-4b22-9e11-101a17ca2d01")

    // Dedicated Music Controller Tile & Page GUIDs
    val MUSIC_TILE_ID: UUID = UUID.fromString("22e2c56a-e64e-4e6f-8700-1ea1a3003001")
    val MUSIC_PAGE_ID: UUID = UUID.fromString("22e2c56a-e64e-4e6f-8700-1ea1a3003002")
    val MUSIC_VOLUME_PAGE_ID: UUID = UUID.fromString("22e2c56a-e64e-4e6f-8700-1ea1a3003003")

    val STOCK_ICON_ASSETS: Map<UUID, String> = mapOf(
        STARBUCKS_TILE_ID to "stock_icons/starbuckstile.png",
        MUSIC_TILE_ID to "stock_icons/musictile.png",
        BuiltInTile.Starbucks.uuid to "stock_icons/starbuckstile.png",
        BuiltInTile.Cortana.uuid to "stock_icons/cortanatile.png",
        BuiltInTile.Mail.uuid to "stock_icons/mailtile.png",
        BuiltInTile.Weather.uuid to "stock_icons/weathertile.png",
        BuiltInTile.Finance.uuid to "stock_icons/financetile.png",
        BuiltInTile.Facebook.uuid to "stock_icons/facebooktile.png",
        BuiltInTile.FacebookMessenger.uuid to "stock_icons/facebookmessengertile.png",
        BuiltInTile.Twitter.uuid to "stock_icons/twittertile.png",
        BuiltInTile.Feed.uuid to "stock_icons/feedtile.png",
        BuiltInTile.Workouts.uuid to "stock_icons/workoutstile.png",
        BuiltInTile.Lync.uuid to "stock_icons/lynctile.png",
        BuiltInTile.Whatsapp.uuid to "stock_icons/whatsapptile.png",
        BuiltInTile.Golf.uuid to "stock_icons/golftile.png",
        BuiltInTile.Hike.uuid to "stock_icons/hiketile.png",
        BuiltInTile.GuidedWorkout.uuid to "stock_icons/guidedworkouttile.png",
        BuiltInTile.Bike.uuid to "stock_icons/biketile.png",
        BuiltInTile.Exercise.uuid to "stock_icons/exercisetile.png",
        BuiltInTile.Run.uuid to "stock_icons/runtile.png",
        BuiltInTile.Sleep.uuid to "stock_icons/sleeptile.png",
        BuiltInTile.Alarm.uuid to "stock_icons/alarmtile.png",
        BuiltInTile.Calls.uuid to "stock_icons/callstile.png",
        BuiltInTile.Messages.uuid to "stock_icons/messagestyle.png",
        BuiltInTile.Calendar.uuid to "stock_icons/calendartile.png",
        BuiltInTile.UV.uuid to "stock_icons/uvtile.png"
    )

    private val stockIconRleCache = ConcurrentHashMap<String, ByteArray>()
    private val stockIconRlePairCache = ConcurrentHashMap<String, List<ByteArray>>()

    /**
     * Retrieves and RLE-encodes the stock icon for a built-in Strapp from assets.
     * Caches encoded bytes so encoding is only performed once.
     * Supports generation-specific icon sizes (46px on Band 1 / CARGO, 48px on Band 2 / ENVOY).
     */
    fun getStockTileIconRle(
        tileId: UUID,
        context: Context? = null,
        targetSize: Int = TILE_ICON_SIZE_BAND2
    ): ByteArray? {
        val cacheKey = "${tileId}_$targetSize"
        val cached = stockIconRleCache[cacheKey]
        if (cached != null) return cached

        return getStockTileIconRles(tileId, context, targetSize)?.firstOrNull()
    }

    /** Returns the main (48x48 on Band 2, 46x46 on Band 1) and small 24x24 RLE icons used by the official tile manager. */
    fun getStockTileIconRles(
        tileId: UUID,
        context: Context? = null,
        targetSize: Int = TILE_ICON_SIZE_BAND2
    ): List<ByteArray>? {
        val cacheKey = "${tileId}_$targetSize"
        stockIconRlePairCache[cacheKey]?.let { return it.map { icon -> icon.copyOf() } }
        if (tileId == LOYALTY_CARDS_TILE_ID) {
            return runCatching {
                val mainBmp = createLoyaltyCardsIconBitmap(targetSize)
                val smallBmp = createLoyaltyCardsIconBitmap(SMALL_ICON_SIZE)
                val main = encodeIconRle(BandIcon.fromBitmap(mainBmp, targetSize, targetSize))
                val small = encodeIconRle(BandIcon.fromBitmap(smallBmp, SMALL_ICON_SIZE, SMALL_ICON_SIZE))
                val pair = listOf(main, small)
                stockIconRleCache[cacheKey] = main
                stockIconRlePairCache[cacheKey] = pair
                pair.map { icon -> icon.copyOf() }
            }.getOrNull()
        }
        val ctx = context ?: appContext ?: return null
        val assetPath = STOCK_ICON_ASSETS[tileId] ?: return null
        return try {
            ctx.assets.open(assetPath).use { stream ->
                val bitmap = BitmapFactory.decodeStream(stream) ?: return null
                val main = encodeIconRle(BandIcon.fromBitmap(bitmap, targetSize, targetSize))
                val smallBitmap = Bitmap.createScaledBitmap(bitmap, SMALL_ICON_SIZE, SMALL_ICON_SIZE, true)
                val small = encodeIconRle(BandIcon.fromBitmap(smallBitmap, SMALL_ICON_SIZE, SMALL_ICON_SIZE))
                val pair = listOf(main, small)
                stockIconRleCache[cacheKey] = main
                stockIconRlePairCache[cacheKey] = pair
                Log.d(
                    "BandTileInstaller",
                    "Loaded stock icons for $tileId ($assetPath, size=${targetSize}): main=${main.size}B small=${small.size}B"
                )
                pair.map { icon -> icon.copyOf() }
            }
        } catch (e: Exception) {
            Log.e("BandTileInstaller", "Failed to load/encode stock icon for $tileId ($assetPath): ${e.message}")
            null
        }
    }

    /**
     * Reads all ordered .lblob page layouts for known stock Strapps.
     * Index in the returned list corresponds directly to the Band's layoutIndex (0, 1, ...).
     */
    fun getStockPageLayouts(
        tileId: UUID,
        bandClass: BandClass = BandClass.ENVOY,
        context: Context? = null
    ): List<ByteArray> {
        val ctx = context ?: appContext ?: return emptyList()
        val resIds = when (tileId) {
            STARBUCKS_TILE_ID, BuiltInTile.Starbucks.uuid -> listOf(
                if (bandClass == BandClass.CARGO) R.raw.starbucks_card_barcode_layout_cargo
                else R.raw.starbucks_card_barcode_layout_envoy
            )
            LOYALTY_CARDS_TILE_ID -> {
                val basePdf417 = ctx.resources.openRawResource(
                    if (bandClass == BandClass.CARGO) R.raw.starbucks_card_barcode_layout_cargo
                    else R.raw.starbucks_card_barcode_layout_envoy
                ).use { it.readBytes() }
                val code39Layout = convertPdf417LayoutBlobToCode39(basePdf417)
                return listOf(basePdf417, code39Layout)
            }
            BuiltInTile.Weather.uuid -> listOf(
                R.raw.last_updated_0,
                if (bandClass == BandClass.CARGO) R.raw.weather_1_cargo else R.raw.weather_1_envoy
            )
            BuiltInTile.Finance.uuid -> listOf(
                R.raw.last_updated_0,
                if (bandClass == BandClass.CARGO) R.raw.finance_down_1_cargo else R.raw.finance_down_1_envoy,
                if (bandClass == BandClass.CARGO) R.raw.finance_up_2_cargo else R.raw.finance_up_2_envoy
            )
            MUSIC_TILE_ID -> {
                return if (bandClass == BandClass.CARGO) {
                    listOf(BandMediaManager.buildMusicPageLayoutBlob(isEnvoy = false))
                } else {
                    listOf(
                        BandMediaManager.buildMusicPlaybackLayoutBlob(),
                        BandMediaManager.buildMusicVolumeLayoutBlob()
                    )
                }
            }
            else -> emptyList()
        }
        return resIds.mapNotNull { resId ->
            try {
                readRawLayoutBlob(ctx, resId)
            } catch (e: Exception) {
                Log.w("BandTileInstaller", "Failed to read layout $resId for $tileId: ${e.message}")
                null
            }
        }
    }

    /**
     * Reads the default .lblob layout for known stock Strapps.
     */
    fun getStockPageLayout(tileId: UUID, context: Context? = null): ByteArray? =
        getStockPageLayouts(tileId, BandClass.ENVOY, context).firstOrNull()

    private val WEATHER_ICON_ASSETS = listOf(
        "stock_icons/weather/0_clearday.png",
        "stock_icons/weather/1_clearnight.png",
        "stock_icons/weather/2_cloudy.png",
        "stock_icons/weather/3_rain.png",
        "stock_icons/weather/4_lightning.png",
        "stock_icons/weather/5_rainsnow.png",
        "stock_icons/weather/6_snow.png",
        "stock_icons/weather/7_fog.png",
        "stock_icons/weather/8_smoke.png",
        "stock_icons/weather/9_squall.png"
    )

    /**
     * Loads and RLE-encodes the 10 official Microsoft Band weather condition icons (indices 0..9).
     */
    fun loadWeatherConditionIconsRle(context: Context? = null): List<ByteArray> {
        val ctx = context ?: appContext ?: return emptyList()
        return WEATHER_ICON_ASSETS.mapNotNull { assetPath ->
            try {
                ctx.assets.open(assetPath).use { stream ->
                    val bmp = BitmapFactory.decodeStream(stream) ?: return@use null
                    encodeIconRle(BandIcon.fromBitmap(bmp, bmp.width.coerceAtMost(48), bmp.height.coerceAtMost(48)))
                }
            } catch (e: Exception) {
                Log.w("BandTileInstaller", "Failed to load weather icon $assetPath: ${e.message}")
                null
            }
        }
    }

    enum class BarcodeType(val typeId: Short) {
        Code39(3201),
        Pdf417(3202)
    }

    sealed class PageElement {
        abstract fun serialize(): ByteArray

        data class Barcode(
            val elementId: Short,
            val barcodeType: BarcodeType,
            val code: String
        ) : PageElement() {
            override fun serialize(): ByteArray {
                val codeBytes = code.toByteArray(Charsets.UTF_16LE)
                val bb = ByteBuffer.allocate(6 + codeBytes.size).order(ByteOrder.LITTLE_ENDIAN)
                bb.putShort(barcodeType.typeId)
                bb.putShort(elementId)
                bb.putShort(code.length.toShort())
                bb.put(codeBytes)
                return bb.array()
            }
        }

        data class Text(
            val elementId: Short,
            val text: String
        ) : PageElement() {
            override fun serialize(): ByteArray {
                val textBytes = text.toByteArray(Charsets.UTF_16LE)
                val bb = ByteBuffer.allocate(6 + textBytes.size).order(ByteOrder.LITTLE_ENDIAN)
                bb.putShort(3001.toShort()) // PageElementType.Text (3001)
                bb.putShort(elementId)
                bb.putShort(text.length.toShort())
                bb.put(textBytes)
                return bb.array()
            }
        }

        data class WrappedText(
            val elementId: Short,
            val text: String
        ) : PageElement() {
            override fun serialize(): ByteArray {
                val textBytes = text.toByteArray(Charsets.UTF_16LE)
                val bb = ByteBuffer.allocate(6 + textBytes.size).order(ByteOrder.LITTLE_ENDIAN)
                bb.putShort(3002.toShort()) // PageElementType.WrappedText (3002)
                bb.putShort(elementId)
                bb.putShort(text.length.toShort())
                bb.put(textBytes)
                return bb.array()
            }
        }

        data class Icon(
            val elementId: Short,
            val iconIndex: Short
        ) : PageElement() {
            override fun serialize(): ByteArray {
                val bb = ByteBuffer.allocate(6).order(ByteOrder.LITTLE_ENDIAN)
                bb.putShort(3101.toShort()) // PageElementType.Icon (3101)
                bb.putShort(elementId)
                bb.putShort(iconIndex)
                return bb.array()
            }
        }

        data class TextButton(
            val elementId: Short,
            val text: String
        ) : PageElement() {
            override fun serialize(): ByteArray {
                val textBytes = text.toByteArray(Charsets.UTF_16LE)
                val bb = ByteBuffer.allocate(6 + textBytes.size).order(ByteOrder.LITTLE_ENDIAN)
                bb.putShort(3303.toShort()) // PageElementType.InteractiveButtonWithText (3303)
                bb.putShort(elementId)
                bb.putShort(text.length.toShort())
                bb.put(textBytes)
                return bb.array()
            }
        }

        /**
         * Official Band 2 IconButton data element (StrappIconButton.java, 30 bytes total):
         *   [2B type=3304][2B elemId][2B iconIdx][2B pressedIconIdx]
         *   [2B SetColors=13001][2B elemId][2B colorCount=4]
         *   [4B bgColor][4B pressedBgColor][4B iconColor][4B pressedIconColor]
         */
        data class IconButton(
            val elementId: Short,
            val iconIndex: Short,
            val pressedIconIndex: Short = iconIndex,
            val backgroundColor: Int = 0xFF202020.toInt(),
            val pressedBackgroundColor: Int = 0xFF3A3A3A.toInt(),
            val iconColor: Int = 0xFFFFFFFF.toInt(),
            val pressedIconColor: Int = 0xFFCCCCCC.toInt()
        ) : PageElement() {
            override fun serialize(): ByteArray {
                val bb = ByteBuffer.allocate(30).order(ByteOrder.LITTLE_ENDIAN)
                bb.putShort(3304.toShort()) // PageElementType.InteractiveButtonWithIcon (3304)
                bb.putShort(elementId)
                bb.putShort(iconIndex)
                bb.putShort(pressedIconIndex)
                bb.putShort(13001.toShort()) // PageElementType.SetColors (13001)
                bb.putShort(elementId)
                bb.putShort(4.toShort()) // 4 ARGB colors
                bb.putInt(backgroundColor)
                bb.putInt(pressedBackgroundColor)
                bb.putInt(iconColor)
                bb.putInt(pressedIconColor)
                return bb.array()
            }
        }
    }

    /**
     * Tile settings mask from official SDK Microsoft.Band.Tiles.TileSettings (microsoft.band.dll).
     *
     * Note: While AdminTileSettings in Microsoft.Band.Admin.dll only covers 0x00..0x04,
     * the official public TileSettings enum in Microsoft.Band.Tiles defines the full set
     * including EnableAutoUpdate (0x08), ScreenTimeout30Seconds (0x10), and ScreenTimeoutDisabled (0x20).
     */
    object TileSettings {
        const val NONE = 0x0000
        const val ENABLE_NOTIFICATION = 0x0001
        const val ENABLE_BADGING = 0x0002
        const val USE_CUSTOM_COLOR_FOR_TILE = 0x0004
        const val ENABLE_AUTO_UPDATE = 0x0008
        const val SCREEN_TIMEOUT_30_SECONDS = 0x0010
        const val SCREEN_TIMEOUT_DISABLED = 0x0020
    }

    /**
     * Encapsulates a Band 4-bit alpha icon (2 pixels per byte).
     */
    data class BandIcon(
        val width: Int,
        val height: Int,
        val iconData: ByteArray
    ) {
        override fun equals(other: Any?): Boolean {
            if (this === other) return true
            if (other !is BandIcon) return false
            if (width != other.width) return false
            if (height != other.height) return false
            return iconData.contentEquals(other.iconData)
        }

        override fun hashCode(): Int {
            var result = width
            result = 31 * result + height
            result = 31 * result + iconData.contentHashCode()
            return result
        }

        companion object {
            /**
             * Converts an Android [Bitmap] to a [BandIcon] by extracting alpha channels
             * and packing into 4-bit values (high nibble = even pixel, low nibble = odd pixel).
             * Preserves native pixel dimensions if <= 48x48 to prevent resampling artifacts.
             */
            fun fromBitmap(bitmap: Bitmap?, targetWidth: Int = 0, targetHeight: Int = 0): BandIcon {
                requireNotNull(bitmap) { "Icon bitmap is null — decodeResource failed" }
                val (w, h) = if (targetWidth > 0 && targetHeight > 0) {
                    targetWidth to targetHeight
                } else if (bitmap.width <= 48 && bitmap.height <= 48) {
                    bitmap.width to bitmap.height
                } else {
                    TILE_ICON_SIZE to TILE_ICON_SIZE
                }

                val scaled = if (bitmap.width != w || bitmap.height != h) {
                    Bitmap.createScaledBitmap(bitmap, w, h, true)
                } else {
                    bitmap
                }

                val totalPixels = w * h
                val pixels = IntArray(totalPixels)
                scaled.getPixels(pixels, 0, w, 0, 0, w, h)

                val dataSize = (totalPixels + 1) / 2
                val iconData = ByteArray(dataSize)

                for (i in 0 until totalPixels) {
                    val p = pixels[i]
                    val alpha8 = (p shr 24) and 0xFF
                    val alpha4 = (alpha8 shr 4) and 0x0F

                    val byteIndex = i / 2
                    if (i % 2 == 0) {
                        iconData[byteIndex] = (alpha4 shl 4).toByte()
                    } else {
                        iconData[byteIndex] = (iconData[byteIndex].toInt() or alpha4).toByte()
                    }
                }

                return BandIcon(w, h, iconData)
            }
        }
    }

    /**
     * Attempts to encode an icon into Run-Length Encoded bytes matching
     * Microsoft.Band.BandIconRleCodec.EncodeTileIconRle.
     * Returns null if the encoded length exceeds the 1024-byte hardware limit.
     */
    private fun tryEncodeRle(width: Int, height: Int, alphas: IntArray): ByteArray? {
        val rleArray = ByteArray(1024)
        var pixelIdx = 0
        var rleIndex = 6

        // Big-Endian Width & Height
        rleArray[0] = ((width shr 8) and 0xFF).toByte()
        rleArray[1] = (width and 0xFF).toByte()
        rleArray[2] = ((height shr 8) and 0xFF).toByte()
        rleArray[3] = (height and 0xFF).toByte()

        for (y in 0 until height) {
            var currentAlpha = alphas[pixelIdx++]
            var runLength = 1

            for (x in 1 until width) {
                val nextAlpha = alphas[pixelIdx++]
                if (currentAlpha != nextAlpha) {
                    if (runLength > 0) {
                        if (rleIndex >= 1024) return null
                        rleArray[rleIndex++] = ((runLength shl 4) or (currentAlpha and 0x0F)).toByte()
                    }
                    currentAlpha = nextAlpha
                    runLength = 0
                }
                runLength++

                // Max run length is 15 (4 bits)
                if (runLength == 15) {
                    if (rleIndex >= 1024) return null
                    rleArray[rleIndex++] = ((runLength shl 4) or (currentAlpha and 0x0F)).toByte()
                    runLength = 0
                }
            }

            if (runLength > 0) {
                if (rleIndex >= 1024) return null
                rleArray[rleIndex++] = ((runLength shl 4) or (currentAlpha and 0x0F)).toByte()
            }
        }

        // Header bytes 4-5: Total RLE packet length (Big-Endian)
        rleArray[4] = ((rleIndex shr 8) and 0xFF).toByte()
        rleArray[5] = (rleIndex and 0xFF).toByte()

        // Returns the encoded blob truncated to its real length (bytes 4..5 of the header carry
        // that length). Callers that place icons on the wire must pad each blob to ICON_SLOT_SIZE,
        // because the official SDK writes the full 1024-byte pooled buffer per icon.
        return rleArray.copyOf(rleIndex)
    }

    /**
     * Zero-pads an RLE-encoded icon blob to the fixed [ICON_SLOT_SIZE] wire slot.
     * Blobs already at slot size are returned unchanged.
     */
    fun padIconToSlot(rleIcon: ByteArray): ByteArray {
        require(rleIcon.size in 6..ICON_SLOT_SIZE) {
            "Encoded tile icon must be between 6 and $ICON_SLOT_SIZE bytes (got ${rleIcon.size})"
        }
        return if (rleIcon.size == ICON_SLOT_SIZE) rleIcon else rleIcon.copyOf(ICON_SLOT_SIZE)
    }

    /**
     * Ports Microsoft.Band.BandIconRleCodec.EncodeTileIconRle.
     * Compresses 4-bit alpha icon into Run-Length Encoded bytes.
     *
     * Features adaptive multi-pass compression:
     * - Pass 0: Exact lossless 4-bit alpha encoding
     * - Pass 1: Anti-aliasing boundary clamp (<= 1 -> 0, >= 14 -> 15)
     * - Pass 2: 8-level alpha quantization (eliminates sub-pixel gradient jitter)
     * - Pass 3: 4-level alpha quantization
     * - Pass 4: Binary alpha fallback (guaranteed to fit under 1024 bytes)
     */
    fun encodeIconRle(icon: BandIcon): ByteArray {
        val totalPixels = icon.width * icon.height
        val rawAlphas = IntArray(totalPixels)
        for (i in 0 until totalPixels) {
            val b = icon.iconData[i / 2].toInt()
            rawAlphas[i] = if (i % 2 == 0) ((b shr 4) and 0x0F) else (b and 0x0F)
        }

        // Pass 0: Lossless raw encoding
        var encoded = tryEncodeRle(icon.width, icon.height, rawAlphas)
        if (encoded != null) return encoded

        // Pass 1: Clamp anti-aliased edge noise
        val p1 = IntArray(totalPixels) { idx ->
            val a = rawAlphas[idx]
            if (a <= 1) 0 else if (a >= 14) 15 else a
        }
        encoded = tryEncodeRle(icon.width, icon.height, p1)
        if (encoded != null) return encoded

        // Pass 2: 8-level quantization
        val p2 = IntArray(totalPixels) { idx ->
            val a = p1[idx]
            if (a == 0 || a == 15) a else (a and 0x0E)
        }
        encoded = tryEncodeRle(icon.width, icon.height, p2)
        if (encoded != null) return encoded

        // Pass 3: 4-level quantization
        val p3 = IntArray(totalPixels) { idx ->
            val a = rawAlphas[idx]
            if (a < 3) 0 else if (a < 8) 5 else if (a < 13) 10 else 15
        }
        encoded = tryEncodeRle(icon.width, icon.height, p3)
        if (encoded != null) return encoded

        // Pass 4: Binarize
        val p4 = IntArray(totalPixels) { idx ->
            if (rawAlphas[idx] < 8) 0 else 15
        }
        encoded = tryEncodeRle(icon.width, icon.height, p4)
        if (encoded != null) return encoded

        throw IllegalStateException("Icon RLE encoding exceeded 1024 bytes even after binarization")
    }

    /**
     * Serializes an 88-byte TileData descriptor matching Microsoft.Band.Tiles.TileData.
     */
    fun buildTileData(
        tileId: UUID,
        name: String,
        order: Int = 0,
        themeColor: Int = 0, // 0 for default band theme
        settingsMask: Int = TileSettings.ENABLE_NOTIFICATION or TileSettings.ENABLE_BADGING,
        ownerId: UUID = UUID(0L, 0L) // Built-in tiles use Guid.Empty (all zeros)
    ): ByteArray {
        val result = ByteArray(TILE_DATA_SIZE)
        var offset = 0

        // 1. AppID (16B Little-Endian GUID)
        tileId.uuidToBytes().copyInto(result, offset)
        offset += 16

        // 2. StartStripOrder (4B LE uint32)
        int32le(order).copyInto(result, offset)
        offset += 4

        // 3. ThemeColor (4B LE uint32)
        int32le(themeColor).copyInto(result, offset)
        offset += 4

        // 4. FriendlyNameLength (2B LE uint16, chars count)
        val nameTruncated = name.take(21)
        int16le(nameTruncated.length).copyInto(result, offset)
        offset += 2

        // 5. SettingsMask (2B LE uint16)
        int16le(settingsMask).copyInto(result, offset)
        offset += 2

        // 6. NameAndOwnerId (60 bytes)
        val nameAndOwner = ByteArray(60)
        val nameBytes = nameTruncated.toByteArray(Charsets.UTF_16LE)
        nameBytes.copyInto(nameAndOwner, 0)
        // Owner GUID at last 16 bytes (offset 44..59) only if not Guid.Empty
        if (ownerId != UUID(0L, 0L)) {
            ownerId.uuidToBytes().copyInto(nameAndOwner, 44)
        }

        nameAndOwner.copyInto(result, offset)
        return result
    }

    /**
     * Serializes an 88-byte default TileData descriptor for a known firmware ROM tile.
     */
    fun buildStockTileDescriptor(
        stock: BuiltInTile,
        order: Int = 0,
        themeColor: Int = 0
    ): ByteArray {
        val settings = when (stock) {
            BuiltInTile.Starbucks -> 0x000B
            BuiltInTile.Messages, BuiltInTile.Mail, BuiltInTile.Calls,
            BuiltInTile.Cortana, BuiltInTile.Feed, BuiltInTile.Facebook,
            BuiltInTile.FacebookMessenger, BuiltInTile.Twitter,
            BuiltInTile.Lync, BuiltInTile.Whatsapp, BuiltInTile.UV -> 0x0003
            BuiltInTile.Weather, BuiltInTile.Finance, BuiltInTile.GuidedWorkout -> 0x0000
            else -> 0x0001
        }
        return buildTileData(
            tileId = stock.uuid,
            name = stock.stockName,
            order = order,
            themeColor = themeColor,
            settingsMask = settings,
            ownerId = if (stock.isKnownNativeTile) UUID(0L, 0L) else BandAppId.APP_ID
        )
    }

    const val MAX_ALLOCATED_TILES_BAND1 = 15
    const val MAX_ALLOCATED_TILES_BAND2 = 20
    const val MAX_ALLOCATED_TILES = 20
    const val INSTALLED_TILES_NO_IMAGES_PAYLOAD_SIZE_BAND1 =
        4 + MAX_ALLOCATED_TILES_BAND1 * TILE_DATA_SIZE // 1324 bytes (4 + 15 * 88)
    const val INSTALLED_TILES_NO_IMAGES_PAYLOAD_SIZE_BAND2 =
        4 + MAX_ALLOCATED_TILES_BAND2 * TILE_DATA_SIZE // 1764 bytes (4 + 20 * 88)
    const val INSTALLED_TILES_NO_IMAGES_PAYLOAD_SIZE = INSTALLED_TILES_NO_IMAGES_PAYLOAD_SIZE_BAND2

    /**
     * Builds the packet for InstalledAppList_StartStripSyncStart (Facility 0xD4, Code 2).
     * Locks firmware UI and enters tile synchronization mode.
     */
    fun buildSyncStartPacket(): ByteArray {
        val cmd = CommandPacket(
            facility = Facility.ModuleInstalledAppList,
            code = 2,
            transferless = false,
            dataLength = 0,
            arguments = ByteArray(0)
        )
        return cmd.toBytes()
    }

    /**
     * Builds the packet for InstalledAppList_StartStripSyncEnd (Facility 0xD4, Code 3).
     * Exits tile synchronization mode and commits UI updates to screen.
     */
    fun buildSyncEndPacket(): ByteArray {
        val cmd = CommandPacket(
            facility = Facility.ModuleInstalledAppList,
            code = 3,
            transferless = false,
            dataLength = 0,
            arguments = ByteArray(0)
        )
        return cmd.toBytes()
    }

    /**
     * Builds the packet for DynamicApp_RegisterApp (Facility 0xD3, Code 0)
     * Registers the icon(s) for the tile on the Band.
     *
     * Wire layout mirrors `BandClient.RegisterTileIcons`:
     *   [16B tileId] [4B iconCount] [iconCount * 1024B fixed icon slots]
     * so `dataLength == 20 + 1024 * iconCount`.
     */
    fun buildRegisterAppPacket(
        tileId: UUID,
        rleIcons: List<ByteArray>
    ): ByteArray {
        val tileIdBytes = tileId.uuidToBytes()
        val countBytes = int32le(rleIcons.size)
        var allIcons = ByteArray(0)
        for (icon in rleIcons) {
            allIcons += padIconToSlot(icon)
        }

        val payload = tileIdBytes + countBytes + allIcons
        val cmd = CommandPacket(
            facility = Facility.ModuleFireballAppsManagement,
            code = 0,
            transferless = false,
            dataLength = payload.size,
            arguments = ByteArray(0)
        )
        return cmd.toBytes() + payload
    }

    /** Builds a registration payload from the tile's ordered main, badge, and optional icons. */
    fun buildDynamicAppRegistrationPayload(tileId: UUID, iconRles: List<ByteArray>): ByteArray {
        require(iconRles.isNotEmpty()) { "At least one icon is required to register a dynamic tile" }
        require(iconRles.size <= 15) { "A dynamic tile cannot register more than 15 icons" }
        val iconSlots = iconRles.fold(ByteArray(0)) { all, icon -> all + padIconToSlot(icon) }
        return tileId.uuidToBytes() + int32le(iconRles.size) + iconSlots
    }

    /**
     * Builds the registration payload for default/stock tiles that have no dynamic icon slots
     * (numIcons = 0). Wire layout matching Microsoft Health DeviceServiceProvider.registerDefaultApp:
     *   [16B tileId] [4B iconCount = 0] (20 bytes total).
     */
    fun buildRegisterDefaultAppPayload(tileId: UUID): ByteArray {
        return tileId.uuidToBytes() + int32le(0)
    }

    /** Returns only the icon indexes enabled by the descriptor and backed by registered slots. */
    fun dynamicAppIconIndexes(
        iconCount: Int,
        settingsMask: Int,
        supportsNotificationIndex: Boolean
    ): List<Pair<Int, Int>> {
        require(iconCount in 1..15) { "Dynamic tile icon count must be in 1..15 (got $iconCount)" }
        return buildList {
            add(CODE_DYNAMIC_APP_SET_TILE_INDEX to 0)
            val secondaryIconIndex = if (iconCount > 1) 1 else 0
            if (settingsMask and TileSettings.ENABLE_BADGING != 0) {
                add(CODE_DYNAMIC_APP_SET_BADGE_INDEX to secondaryIconIndex)
            }
            if (supportsNotificationIndex && settingsMask and TileSettings.ENABLE_NOTIFICATION != 0) {
                add(CODE_DYNAMIC_APP_SET_NOTIFICATION_INDEX to secondaryIconIndex)
            }
        }
    }

    /** Extracts the encoded RLE bytes from a 1024-byte icon slot or an already-trimmed RLE blob. */
    fun extractIconRle(iconSlot: ByteArray): ByteArray? {
        if (iconSlot.size < 6) return null
        val encodedLength = ((iconSlot[4].toInt() and 0xFF) shl 8) or (iconSlot[5].toInt() and 0xFF)
        if (encodedLength !in 6..ICON_SLOT_SIZE || encodedLength > iconSlot.size) return null
        return iconSlot.copyOfRange(0, encodedLength)
    }

    // Dynamic Strapp icon index command codes (Facility 0xD3: ModuleFireballAppsManagement)
    // Hardware codenames: Band 1 = Cargo, Band 2 = Envoy.
    // Envoy (Band 2) supports and requires notification dialog icon indexing (Code 11).
    const val CODE_DYNAMIC_APP_SET_TILE_INDEX = 3         // CargoDynamicAppSetAppTileIndex (Main start strip icon)
    const val CODE_DYNAMIC_APP_SET_BADGE_INDEX = 5        // CargoDynamicAppSetAppBadgeTileIndex (Badge/counter icon)
    const val CODE_DYNAMIC_APP_SET_NOTIFICATION_INDEX =
        11 // CargoDynamicAppSetAppNotificationTileIndex (Dialog icon on Envoy / Band 2)

    /**
     * Builds the packet to set a tile icon index on the Band.
     * Codes from official SDK:
     *   - 3: CargoDynamicAppSetAppTileIndex (Main tile icon on start strip)
     *   - 5: CargoDynamicAppSetAppBadgeTileIndex (Badge/counter small icon)
     *   - 11: CargoDynamicAppSetAppNotificationTileIndex (Notification dialog icon on Envoy / Band 2)
     */
    fun buildSetTileIconIndexPacket(
        tileId: UUID,
        commandCode: Int,
        iconIndex: Int
    ): ByteArray {
        val payload = tileId.uuidToBytes() + int32le(iconIndex)
        val cmd = CommandPacket(
            facility = Facility.ModuleFireballAppsManagement,
            code = commandCode,
            transferless = false,
            dataLength = payload.size, // 20 bytes
            arguments = ByteArray(0)
        )
        return cmd.toBytes() + payload
    }

    /**
     * Builds the packet for DynamicApp_RemoveApp (Facility 0xD3, Code 1).
     * Unregisters the custom tile icons and metadata from the Band.
     */
    fun buildRemoveAppPacket(tileId: UUID): ByteArray {
        val payload = tileId.uuidToBytes()
        val cmd = CommandPacket(
            facility = Facility.ModuleFireballAppsManagement,
            code = 1,
            transferless = false,
            dataLength = payload.size, // 16 bytes
            arguments = ByteArray(0)
        )
        return cmd.toBytes() + payload
    }

    /**
     * Builds the packet for DynamicPageLayout_Set (Facility 0xD5, Code 0)
     * Uploads a precompiled .lblob binary layout to the Band for the tile.
     */
    fun buildSetPageLayoutPacket(
        tileId: UUID,
        layoutIndex: Int,
        layoutBlob: ByteArray
    ): ByteArray {
        require(layoutIndex in 0..4) { "Band tile layout index must be between 0 and 4" }
        require(layoutBlob.size <= MAX_PAGE_LAYOUT_SIZE) {
            "Band tile page layout blob is too large: ${layoutBlob.size} > $MAX_PAGE_LAYOUT_SIZE bytes"
        }
        val tileIdBytes = tileId.uuidToBytes()
        val indexBytes = int32le(layoutIndex)
        val blobLenBytes = int32le(layoutBlob.size)

        val payload = tileIdBytes + indexBytes + blobLenBytes + layoutBlob
        val cmd = CommandPacket(
            facility = Facility.ModuleFireballPageManagement,
            code = 0,
            transferless = false,
            dataLength = payload.size,
            arguments = ByteArray(0)
        )
        return cmd.toBytes() + payload
    }

    /**
     * Builds DynamicPageLayout_Remove (Facility 0xD5, Code 1).
     * Removes one previously uploaded layout slot for a dynamic tile.
     */
    fun buildRemovePageLayoutPacket(
        tileId: UUID,
        layoutIndex: Int
    ): ByteArray {
        val payload = tileId.uuidToBytes() + int32le(layoutIndex)
        val cmd = CommandPacket(
            facility = Facility.ModuleFireballPageManagement,
            code = 1,
            transferless = false,
            dataLength = payload.size,
            arguments = ByteArray(0)
        )
        return cmd.toBytes() + payload
    }

    /**
     * Builds the data stage bytes (int32 count + 88-byte descriptors) for InstalledAppList_Set.
     * Sequentially indexes the StartStripOrder of each tile descriptor at offset 16.
     */
    fun buildSetInstalledAppListDataStage(
        tiles: List<ByteArray>
    ): ByteArray {
        val count = tiles.size
        var dataPayload = int32le(count)
        for ((idx, tile) in tiles.withIndex()) {
            require(tile.size == TILE_DATA_SIZE) {
                "InstalledAppList_Set tile descriptor $idx must be exactly $TILE_DATA_SIZE bytes (got ${tile.size})"
            }
            val tileCopy = tile.clone()
            int32le(idx).copyInto(tileCopy, 16)
            dataPayload += tileCopy
        }
        return dataPayload
    }

    /**
     * Builds the packet for InstalledAppList_Set (Facility 0xD4, Code 1).
     * Updates the installed tile strip list on the Band.
     * Sequentially indexes the StartStripOrder of each tile descriptor.
     */
    fun buildSetInstalledAppListPacket(
        tiles: List<ByteArray>
    ): ByteArray {
        val dataPayload = buildSetInstalledAppListDataStage(tiles)
        val cmd = CommandPacket(
            facility = Facility.ModuleInstalledAppList,
            code = 1,
            transferless = false,
            dataLength = dataPayload.size,
            arguments = int32le(tiles.size)
        )
        return cmd.toBytes() + dataPayload
    }

    /**
     * Builds the packet for InstalledAppList_Get (Facility 0xD4, Code 0).
     * Fetches current installed strip tiles INCLUDING 1024-byte icons.
     */
    fun buildGetInstalledAppListPacket(capacity: Int): ByteArray {
        val payloadSize = capacity * 1024 + 4 + capacity * TILE_DATA_SIZE
        val cmd = CommandPacket(
            facility = Facility.ModuleInstalledAppList,
            code = 0,
            transferless = true,
            dataLength = payloadSize,
            arguments = ByteArray(0)
        )
        return cmd.toBytes()
    }

    /**
     * Builds the packet for InstalledAppList_GetNoImages (Facility 0xD4, Code 18).
     * Fetches current installed strip tiles (without 1024-byte icons) to preserve existing tiles.
     */
    fun buildGetInstalledAppListNoImagesPacket(capacity: Int): ByteArray {
        val payloadSize = 4 + capacity * TILE_DATA_SIZE
        val cmd = CommandPacket(
            facility = Facility.ModuleInstalledAppList,
            code = 18,
            transferless = true,
            dataLength = payloadSize,
            arguments = ByteArray(0)
        )
        return cmd.toBytes()
    }

    /**
     * Builds the packet for InstalledAppList_GetDefaultsNoImages (Facility 0xD4, Code 19).
     * The official SDK uses the same allocated-capacity-sized response buffer as code 18.
     */
    fun buildGetDefaultAppListNoImagesPacket(capacity: Int): ByteArray {
        val payloadSize = 4 + capacity * TILE_DATA_SIZE
        val cmd = CommandPacket(
            facility = Facility.ModuleInstalledAppList,
            code = 19,
            transferless = true,
            dataLength = payloadSize,
            arguments = ByteArray(0)
        )
        return cmd.toBytes()
    }


    /**
     * Parses the response from InstalledAppList_Get (Facility 0xD4, Code 0).
     * Format:
     * - capacity * 1024 bytes (1024-byte icon block for each allocated slot)
     * - 4 bytes (UInt32 count)
     * - capacity * 88 bytes (88-byte TileData for each allocated slot)
     *
     * Returns a list of Pairs, where the first element is the 88-byte descriptor
     * and the second element is the 1024-byte icon payload.
     */
    fun parseInstalledTilesWithIcons(raw: ByteArray, capacity: Int): List<Pair<ByteArray, ByteArray>> {
        val expectedSize = capacity * 1024 + 4 + capacity * TILE_DATA_SIZE
        if (raw.size < expectedSize) {
            return emptyList()
        }

        val result = mutableListOf<Pair<ByteArray, ByteArray>>()
        val iconsOffset = 0
        val descriptorsOffset = capacity * 1024 + 4

        // 4 bytes at (capacity * 1024) are the Little-Endian UInt32 count of active/installed tiles
        val count = (raw[capacity * 1024].toInt() and 0xFF) or
                ((raw[capacity * 1024 + 1].toInt() and 0xFF) shl 8) or
                ((raw[capacity * 1024 + 2].toInt() and 0xFF) shl 16) or
                ((raw[capacity * 1024 + 3].toInt() and 0xFF) shl 24)
        val validCount = count.coerceAtLeast(0).coerceAtMost(capacity)

        for (i in 0 until validCount) {
            val iconBlock = raw.copyOfRange(iconsOffset + i * 1024, iconsOffset + (i + 1) * 1024)
            val descBlock = raw.copyOfRange(descriptorsOffset + i * TILE_DATA_SIZE, descriptorsOffset + (i + 1) * TILE_DATA_SIZE)
            
            // Only add if it's a valid tile (AppID is not all zeros or firmware dummy deadbea7)
            val uuid = descBlock.copyOfRange(0, 16).bytesToUuid()
            if (uuid != UUID(0L, 0L) && !uuid.toString().startsWith("deadbea7", ignoreCase = true)) {
                result.add(Pair(descBlock, iconBlock))
            }
        }
        return result
    }

    /**
     * Parses the response from InstalledAppList_GetNoImages into 88-byte TileData chunks.
     */
    fun parseInstalledTiles(raw: ByteArray): List<ByteArray> {
        if (raw.size < 4) return emptyList()
        val count = (raw[0].toInt() and 0xFF) or
                ((raw[1].toInt() and 0xFF) shl 8) or
                ((raw[2].toInt() and 0xFF) shl 16) or
                ((raw[3].toInt() and 0xFF) shl 24)
        val capacityFromPayload = (raw.size - 4) / TILE_DATA_SIZE
        val validCount = count.coerceAtLeast(0).coerceAtMost(capacityFromPayload).coerceAtMost(MAX_ALLOCATED_TILES)
        val tiles = mutableListOf<ByteArray>()
        for (i in 0 until validCount) {
            val offset = 4 + i * TILE_DATA_SIZE
            val desc = raw.copyOfRange(offset, offset + TILE_DATA_SIZE)
            val uuid = desc.copyOfRange(0, 16).bytesToUuid()
            if (uuid != UUID(0L, 0L) && !uuid.toString().startsWith("deadbea7", ignoreCase = true)) {
                tiles.add(desc)
            }
        }
        return tiles
    }

    /**
     * Parsed information from an 88-byte TileData descriptor.
     */
    data class ParsedTileInfo(
        val tileId: UUID,
        val order: Int,
        val themeColor: Int,
        val friendlyNameLength: Int,
        val settingsMask: Int,
        val name: String,
        val ownerId: UUID,
        val rawDescriptor: ByteArray? = null,
        val rawIcons: ByteArray? = null
    ) {
        override fun equals(other: Any?): Boolean {
            if (this === other) return true
            if (other !is ParsedTileInfo) return false
            return tileId == other.tileId &&
                    order == other.order &&
                    themeColor == other.themeColor &&
                    friendlyNameLength == other.friendlyNameLength &&
                    settingsMask == other.settingsMask &&
                    name == other.name &&
                    ownerId == other.ownerId
        }

        override fun hashCode(): Int {
            var result = tileId.hashCode()
            result = 31 * result + order
            result = 31 * result + themeColor
            result = 31 * result + name.hashCode()
            return result
        }
    }

    /**
     * Parses an 88-byte TileData byte array into a [ParsedTileInfo].
     */
    fun parseTileDescriptor(tileData: ByteArray, rawIcons: ByteArray? = null): ParsedTileInfo? {
        if (tileData.size < TILE_DATA_SIZE) return null
        val tileId = tileData.copyOfRange(0, 16).bytesToUuid()
        if (tileId == UUID(0L, 0L) || tileId.toString().startsWith("deadbea7", ignoreCase = true)) {
            return null
        }
        val order = (tileData[16].toInt() and 0xFF) or
                ((tileData[17].toInt() and 0xFF) shl 8) or
                ((tileData[18].toInt() and 0xFF) shl 16) or
                ((tileData[19].toInt() and 0xFF) shl 24)
        val themeColor = (tileData[20].toInt() and 0xFF) or
                ((tileData[21].toInt() and 0xFF) shl 8) or
                ((tileData[22].toInt() and 0xFF) shl 16) or
                ((tileData[23].toInt() and 0xFF) shl 24)
        val nameLen = (tileData[24].toInt() and 0xFF) or
                ((tileData[25].toInt() and 0xFF) shl 8)
        val settings = (tileData[26].toInt() and 0xFF) or
                ((tileData[27].toInt() and 0xFF) shl 8)

        val nameBytesLen = (nameLen * 2).coerceIn(0, 60)
        val name = try {
            String(tileData, 28, nameBytesLen, Charsets.UTF_16LE).trimEnd('\u0000')
        } catch (_: Exception) {
            ""
        }

        if (name.equals("Bad Data.", ignoreCase = true)) return null

        val resolvedName = if (name.isNotBlank() && !name.equals("(DEFAULT NAME)", ignoreCase = true)) {
            name
        } else {
            BuiltInTile.fromUuid(tileId)?.displayName ?: "Custom Tile"
        }
        val ownerId = tileData.copyOfRange(28 + 44, 28 + 60).bytesToUuid()
        return ParsedTileInfo(
            tileId = tileId,
            order = order,
            themeColor = themeColor,
            friendlyNameLength = nameLen,
            settingsMask = settings,
            name = resolvedName,
            ownerId = ownerId,
            rawDescriptor = tileData.copyOf(TILE_DATA_SIZE),
            rawIcons = rawIcons
        )
    }

    /**
     * Helper to read a raw .lblob layout resource.
     */
    fun readRawLayoutBlob(context: Context, @RawRes resId: Int): ByteArray {
        val input: InputStream = context.resources.openRawResource(resId)
        return input.use { it.readBytes() }
    }

    /**
     * Builds the packet to update page elements for a tile via
     * Facility.ModuleNotification (0xCC), Code 0, MessageType 101 (NotificationID.GenericUpdate).
     */
    fun buildSetPagesPacket(
        tileId: UUID,
        pageId: UUID,
        layoutIndex: Int,
        elements: List<PageElement>
    ): ByteArray {
        var elementsPayload = ByteArray(0)
        for (elem in elements) {
            elementsPayload += elem.serialize()
        }

        val header = ByteBuffer.allocate(40).order(ByteOrder.LITTLE_ENDIAN).apply {
            putShort(101.toShort())                  // GenericUpdate (101)
            put(tileId.uuidToBytes())                 // Tile GUID (16 bytes)
            putShort(elementsPayload.size.toShort()) // lengthAndValidate (2 bytes)
            putShort(layoutIndex.toShort())           // Page Layout Index (2 bytes)
            put(pageId.uuidToBytes())                 // Page GUID (16 bytes)
            put(0.toByte())                           // Reserved (1 byte)
            put(0.toByte())                           // Reserved (1 byte)
        }.array()

        val payload = header + elementsPayload
        val cmd = CommandPacket(
            facility = Facility.ModuleNotification,
            code = 0,
            transferless = false,
            dataLength = payload.size,
            arguments = ByteArray(0)
        )
        return cmd.toBytes() + payload
    }

    /**
     * Builds the official Starbucks Card Barcode page update packet.
     * Elements:
     *   - ID 11: BarcodePdf417 (the raw 16-digit card number)
     *   - ID 21: TextBlock (formatted as "XXXX XXXX XXXX XXXX")
     */
    fun buildStarbucksCardPagePacket(
        cardNumber: String,
        tileId: UUID = STARBUCKS_TILE_ID,
        pageId: UUID = STARBUCKS_PAGE_ID
    ): ByteArray {
        val cleanNumber = cardNumber.filter { it.isDigit() || it.isLetter() }
        val formatted = if (cleanNumber.length == 16) {
            "${cleanNumber.substring(0, 4)} ${cleanNumber.substring(4, 8)} ${
                cleanNumber.substring(
                    8,
                    12
                )
            } ${cleanNumber.substring(12, 16)}"
        } else {
            cleanNumber.chunked(4).joinToString(" ")
        }

        val elements = listOf(
            PageElement.Barcode(
                elementId = 11,
                barcodeType = BarcodeType.Pdf417,
                code = cleanNumber
            ),
            PageElement.Text(
                elementId = 21,
                text = formatted
            )
        )

        return buildSetPagesPacket(
            tileId = tileId,
            pageId = pageId,
            layoutIndex = 0, // starbucks_card_barcode_layout_envoy
            elements = elements
        )
    }

    /**
     * Converts a stock Band PDF417 barcode layout blob (element type 3202) into an identical
     * Code 39 barcode layout blob (element type 3201) for the Loyalty Cards tile.
     */
    internal fun convertPdf417LayoutBlobToCode39(pdf417Blob: ByteArray): ByteArray {
        val out = pdf417Blob.copyOf()
        // 3202 = 0x0C82 (LE: 0x82, 0x0C) -> 3201 = 0x0C81 (LE: 0x81, 0x0C)
        for (i in 0 until out.size - 3) {
            if ((out[i].toInt() and 0xFF) == 0x82 && (out[i + 1].toInt() and 0xFF) == 0x0C &&
                (out[i + 2].toInt() and 0xFF) == 11 && (out[i + 3].toInt() and 0xFF) == 0
            ) {
                out[i] = 0x81.toByte()
                break
            }
        }
        return out
    }

    /**
     * Builds a Loyalty Card barcode page update packet for the dedicated Loyalty Cards tile.
     * Layout 0 = PDF417, Layout 1 = Code 39.
     *   - ID 11: Barcode (Code39 or Pdf417)
     *   - ID 21: Card label & number
     */
    fun buildLoyaltyCardPagePacket(
        cardName: String,
        barcodeValue: String,
        barcodeType: BarcodeType,
        pageId: UUID,
        tileId: UUID = LOYALTY_CARDS_TILE_ID
    ): ByteArray {
        val cleanCode = if (barcodeType == BarcodeType.Code39) {
            barcodeValue.uppercase().filter { it in "0123456789ABCDEFGHIJKLMNOPQRSTUVWXYZ-. $/+%" }
        } else {
            barcodeValue.trim()
        }
        val label = if (cardName.isNotBlank()) "${cardName.take(18)} · ${cleanCode.takeLast(6)}" else cleanCode.take(24)
        val layoutIndex = if (barcodeType == BarcodeType.Code39) 1 else 0
        val elements = listOf(
            PageElement.Barcode(elementId = 11, barcodeType = barcodeType, code = cleanCode),
            PageElement.Text(elementId = 21, text = label)
        )
        return buildSetPagesPacket(
            tileId = tileId,
            pageId = pageId,
            layoutIndex = layoutIndex,
            elements = elements
        )
    }

    /**
     * Generates a crisp monochrome barcode-card icon bitmap for the dedicated Loyalty Cards tile.
     */
    private fun createLoyaltyCardsIconBitmap(size: Int): Bitmap {
        val bmp = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888)
        val canvas = android.graphics.Canvas(bmp)
        val strokePaint = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG).apply {
            color = android.graphics.Color.WHITE
            style = android.graphics.Paint.Style.STROKE
            strokeWidth = (size * 0.07f).coerceAtLeast(1.5f)
        }
        val fillPaint = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG).apply {
            color = android.graphics.Color.WHITE
            style = android.graphics.Paint.Style.FILL
        }
        val padX = size * 0.10f
        val padY = size * 0.20f
        val rect = android.graphics.RectF(padX, padY, size - padX, size - padY)
        canvas.drawRoundRect(rect, size * 0.10f, size * 0.10f, strokePaint)

        // Vertical barcode bars inside the card frame
        val barTop = size * 0.32f
        val barBottom = size * 0.68f
        val bars = listOf(0.20f to 0.06f, 0.30f to 0.04f, 0.38f to 0.08f, 0.50f to 0.04f, 0.58f to 0.07f, 0.70f to 0.05f, 0.78f to 0.04f)
        for ((xFrac, wFrac) in bars) {
            val left = size * xFrac
            val right = left + (size * wFrac).coerceAtLeast(1f)
            canvas.drawRect(left, barTop, right, barBottom, fillPaint)
        }
        return bmp
    }

    /**
     * Builds a Finance / Stock quote page packet using Microsoft's official Finance layouts:
     *   - Layout 1 (finance_down_1): negative change
     *   - Layout 2 (finance_up_2): positive or flat change
     *   - Elements: 11 = Ticker, 12 = Price, 13 = Change %, 21 = Arrow icon, 22 = Change value
     */
    fun buildFinanceStockPagePacket(
        symbol: String,
        priceText: String,
        changePercentText: String,
        changeValueText: String,
        isUp: Boolean,
        pageId: UUID,
        tileId: UUID = BuiltInTile.Finance.uuid
    ): ByteArray {
        val elements = listOf(
            PageElement.Text(elementId = 11, text = symbol.uppercase().take(12)),
            PageElement.Text(elementId = 12, text = priceText.take(16)),
            PageElement.Text(elementId = 13, text = changePercentText.take(16)),
            PageElement.Icon(elementId = 21, iconIndex = if (isUp) 1 else 0),
            PageElement.Text(elementId = 22, text = changeValueText.take(24))
        )
        return buildSetPagesPacket(
            tileId = tileId,
            pageId = pageId,
            layoutIndex = if (isUp) 2 else 1,
            elements = elements
        )
    }

    fun buildFinanceLastUpdatedPagePacket(
        timeText: String,
        dateText: String,
        pageId: UUID = UUID.fromString("5992928a-bd79-4bb5-9678-000000000000"),
        tileId: UUID = BuiltInTile.Finance.uuid
    ): ByteArray {
        val elements = listOf(
            PageElement.Text(elementId = 11, text = "Stocks Updated"),
            PageElement.Text(elementId = 21, text = timeText.take(20)),
            PageElement.Text(elementId = 31, text = dateText.take(20))
        )
        return buildSetPagesPacket(
            tileId = tileId,
            pageId = pageId,
            layoutIndex = 0,
            elements = elements
        )
    }

    /**
     * Builds the Music Controller page update packet.
     * Elements:
     *   - 11: Track Title (Text)
     *   - 12: Track Artist (Text)
     *   - 21: Prev Button (TextButton: "|<")
     *   - 22: Play/Pause Button (TextButton: ">" or "||")
     *   - 23: Next Button (TextButton: ">|")
     *   - 24: Vol- Button (TextButton: "-")
     *   - 25: Vol+ Button (TextButton: "+")
     */
    fun buildMusicPagePacket(
        title: String,
        artist: String,
        isPlaying: Boolean,
        tileId: UUID = MUSIC_TILE_ID,
        pageId: UUID = MUSIC_PAGE_ID
    ): ByteArray {
        val cleanTitle = if (title.isBlank()) "No Media Playing" else title
        val cleanArtist = if (artist.isBlank()) "Idle" else artist
        val playPauseSymbol = if (isPlaying) "||" else ">"

        val elements = listOf(
            PageElement.Text(
                elementId = 11,
                text = cleanTitle
            ),
            PageElement.Text(
                elementId = 12,
                text = cleanArtist
            ),
            PageElement.TextButton(
                elementId = 21,
                text = "|<"
            ),
            PageElement.TextButton(
                elementId = 22,
                text = playPauseSymbol
            ),
            PageElement.TextButton(
                elementId = 23,
                text = ">|"
            ),
            PageElement.TextButton(
                elementId = 24,
                text = "-"
            ),
            PageElement.TextButton(
                elementId = 25,
                text = "+"
            )
        )

        return buildSetPagesPacket(
            tileId = tileId,
            pageId = pageId,
            layoutIndex = 0,
            elements = elements
        )
    }

    /**
     * Band 2 (Envoy) official-style Music Player — Page 1 (Playback):
     *   - 11: Track Title (white, Medium font)
     *   - 12: Artist (Band Secondary Text, Small font)
     *   - 21: Previous IconButton (slot 4)
     *   - 22: Play/Pause IconButton (slot 3 when playing, slot 2 when paused; accent highlight)
     *   - 23: Next IconButton (slot 5)
     */
    fun buildMusicPlaybackPagePacket(
        title: String,
        artist: String,
        isPlaying: Boolean,
        tileId: UUID = MUSIC_TILE_ID,
        pageId: UUID = MUSIC_PAGE_ID
    ): ByteArray {
        val cleanTitle = if (title.isBlank()) "No Media Playing" else title
        val cleanArtist = if (artist.isBlank()) "Tap Play to start" else artist
        val playPauseIcon = if (isPlaying) BandMediaManager.ICON_PAUSE else BandMediaManager.ICON_PLAY
        val playPauseBg = if (isPlaying) 0xFF0078D7.toInt() else 0xFF282828.toInt()
        val playPausePressedBg = if (isPlaying) 0xFF005A9E.toInt() else 0xFF444444.toInt()

        val elements = listOf(
            PageElement.Text(BandMediaManager.ELEMENT_TITLE, cleanTitle),
            PageElement.Text(BandMediaManager.ELEMENT_ARTIST, cleanArtist),
            PageElement.IconButton(
                elementId = BandMediaManager.ELEMENT_PREV,
                iconIndex = BandMediaManager.ICON_PREV,
                backgroundColor = 0xFF1F1F1F.toInt(),
                pressedBackgroundColor = 0xFF3A3A3A.toInt()
            ),
            PageElement.IconButton(
                elementId = BandMediaManager.ELEMENT_PLAY_PAUSE,
                iconIndex = playPauseIcon,
                backgroundColor = playPauseBg,
                pressedBackgroundColor = playPausePressedBg
            ),
            PageElement.IconButton(
                elementId = BandMediaManager.ELEMENT_NEXT,
                iconIndex = BandMediaManager.ICON_NEXT,
                backgroundColor = 0xFF1F1F1F.toInt(),
                pressedBackgroundColor = 0xFF3A3A3A.toInt()
            )
        )
        return buildSetPagesPacket(
            tileId = tileId,
            pageId = pageId,
            layoutIndex = 0,
            elements = elements
        )
    }

    /**
     * Band 2 (Envoy) official-style Music Player — Page 2 (Volume, swipe left):
     *   - 31: Header ("VOLUME  67%" or "MUTED")
     *   - 32: Live volume meter bar
     *   - 24: Volume Down IconButton (slot 6)
     *   - 26: Mute Toggle IconButton (slot 8)
     *   - 25: Volume Up IconButton (slot 7)
     */
    fun buildMusicVolumePagePacket(
        volumePercent: Int,
        isMuted: Boolean,
        tileId: UUID = MUSIC_TILE_ID,
        pageId: UUID = MUSIC_VOLUME_PAGE_ID
    ): ByteArray {
        val pct = volumePercent.coerceIn(0, 100)
        val header = if (isMuted || pct == 0) "MUTED" else "VOLUME  $pct%"
        val filledBars = ((pct / 100.0) * 15).toInt().coerceIn(0, 15)
        val meter = "|".repeat(if (isMuted) 0 else filledBars) + ".".repeat(15 - if (isMuted) 0 else filledBars)

        val elements = listOf(
            PageElement.Text(BandMediaManager.ELEMENT_VOL_HEADER, header),
            PageElement.Text(BandMediaManager.ELEMENT_VOL_METER, meter),
            PageElement.IconButton(
                elementId = BandMediaManager.ELEMENT_VOL_DOWN,
                iconIndex = BandMediaManager.ICON_VOL_DOWN,
                backgroundColor = 0xFF1F1F1F.toInt(),
                pressedBackgroundColor = 0xFF3A3A3A.toInt()
            ),
            PageElement.IconButton(
                elementId = BandMediaManager.ELEMENT_MUTE,
                iconIndex = BandMediaManager.ICON_MUTE,
                backgroundColor = if (isMuted) 0xFFC42B1C.toInt() else 0xFF1F1F1F.toInt(),
                pressedBackgroundColor = if (isMuted) 0xFF991F14.toInt() else 0xFF3A3A3A.toInt()
            ),
            PageElement.IconButton(
                elementId = BandMediaManager.ELEMENT_VOL_UP,
                iconIndex = BandMediaManager.ICON_VOL_UP,
                backgroundColor = 0xFF1F1F1F.toInt(),
                pressedBackgroundColor = 0xFF3A3A3A.toInt()
            )
        )
        return buildSetPagesPacket(
            tileId = tileId,
            pageId = pageId,
            layoutIndex = 1,
            elements = elements
        )
    }

    enum class TileEventType {
        Opened,
        ButtonPressed,
        Closed
    }

    /**
     * Represents a real-time event received from the Band wrist interface
     * via Push Packet Type 204 (StrappEvent).
     */
    data class BandTileEvent(
        val eventType: TileEventType,
        val tileId: UUID,
        val pageId: UUID,
        val elementId: Int,
        val tileName: String,
        val timestamp: Long = System.currentTimeMillis()
    )

    /**
     * Parses a Type 204 PushServicePacketType.StrappEvent payload matching CargoTileEvent.java:
     *   - 4B LE int: context (0 = Opened, 1 = ButtonPressed, 2 = Closed)
     *   - 16B LE GUID: Tile ID
     *   - 16B LE GUID: Page ID
     *   - 2B LE ushort: Element ID (Button ID)
     *   - 44B UTF-16LE: Tile Name (up to 22 chars)
     *   - 16B: App Hash (optional)
     *   - 8B: Timestamp / padding (optional)
     */
    fun parseTileEvent(buffer: ByteBuffer, timestamp: Long = System.currentTimeMillis()): BandTileEvent? {
        if (buffer.remaining() < 78) return null
        val originalOrder = buffer.order()
        buffer.order(ByteOrder.LITTLE_ENDIAN)
        return try {
            val contextValue = buffer.int
            val eventType = when (contextValue) {
                0 -> TileEventType.Opened
                1 -> TileEventType.ButtonPressed
                2 -> TileEventType.Closed
                else -> return null
            }
            val tileIdBytes = ByteArray(16)
            buffer.get(tileIdBytes)
            val tileId = tileIdBytes.bytesToUuid()

            val pageIdBytes = ByteArray(16)
            buffer.get(pageIdBytes)
            val pageId = pageIdBytes.bytesToUuid()

            val elementId = buffer.short.toInt() and 0xFFFF

            val nameBytesLen = if (buffer.remaining() >= 44) 44 else buffer.remaining()
            val nameBytes = ByteArray(nameBytesLen)
            buffer.get(nameBytes)
            val tileName = String(nameBytes, Charsets.UTF_16LE).trimEnd('\u0000', ' ')

            if (buffer.remaining() >= 16) {
                val hashArray = ByteArray(16)
                buffer.get(hashArray)
            }
            if (buffer.remaining() >= 8) {
                buffer.long
            }

            BandTileEvent(
                eventType = eventType,
                tileId = tileId,
                pageId = pageId,
                elementId = elementId,
                tileName = tileName,
                timestamp = timestamp
            )
        } catch (e: Exception) {
            Log.w("BandTileInstaller", "Error parsing tile event: ${e.message}")
            null
        } finally {
            buffer.order(originalOrder)
        }
    }

    fun parseTileEvent(data: ByteArray, offset: Int = 0, length: Int = data.size - offset): BandTileEvent? {
        if (offset < 0 || length < 78 || offset + length > data.size) return null
        val buf = ByteBuffer.wrap(data, offset, length).order(ByteOrder.LITTLE_ENDIAN)
        return parseTileEvent(buf)
    }
}
