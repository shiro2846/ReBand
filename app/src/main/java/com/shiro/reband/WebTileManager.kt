package com.shiro.reband

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Paint
import android.os.Handler
import android.os.Looper
import android.util.Log
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.UUID
import java.util.concurrent.Executors

object WebTileIconCodec {

    /**
     * Normalizes ARGB pixels into crisp white-with-alpha monochrome Band icon pixels.
     * - If the image already contains transparent pixels (alpha < 245), preserves its alpha mask.
     * - If the image is fully opaque (e.g., black icon on white background or white on black),
     *   detects background polarity from corner pixels and converts luminance distance to alpha.
     */
    fun normalizeAlphaPixels(argb: IntArray, width: Int, height: Int): IntArray {
        if (argb.isEmpty() || width <= 0 || height <= 0) return argb
        val out = IntArray(argb.size)
        val hasTransparency = argb.any { ((it ushr 24) and 0xFF) < 245 }
        if (hasTransparency) {
            for (i in argb.indices) {
                val a = (argb[i] ushr 24) and 0xFF
                out[i] = (a shl 24) or 0x00FFFFFF
            }
            return out
        }

        val corners = listOf(
            0,
            (width - 1).coerceAtLeast(0),
            ((height - 1) * width).coerceAtLeast(0),
            (argb.size - 1).coerceAtLeast(0)
        )
        val avgCornerLum = corners.map { luminance(argb[it]) }.average()
        val lightBackground = avgCornerLum >= 128.0

        for (i in argb.indices) {
            val lum = luminance(argb[i])
            val alpha = if (lightBackground) (255 - lum) else lum
            out[i] = (alpha.coerceIn(0, 255) shl 24) or 0x00FFFFFF
        }
        return out
    }

    private fun luminance(color: Int): Int {
        val r = (color shr 16) and 0xFF
        val g = (color shr 8) and 0xFF
        val b = color and 0xFF
        return ((r * 299 + g * 587 + b * 114) / 1000).coerceIn(0, 255)
    }

    /**
     * Pure-pixel equivalent of [fitAndNormalizeBitmap]: normalizes source opacity FIRST
     * (so opaque non-square logos convert luminance to alpha before transparent letterbox
     * padding is added), then aspect-fits centered into a transparent dstW x dstH buffer.
     */
    fun normalizeAndFitPixels(
        srcArgb: IntArray,
        srcW: Int,
        srcH: Int,
        dstW: Int,
        dstH: Int
    ): IntArray {
        if (srcArgb.isEmpty() || srcW <= 0 || srcH <= 0 || dstW <= 0 || dstH <= 0) {
            return IntArray(dstW.coerceAtLeast(0) * dstH.coerceAtLeast(0))
        }
        val normalizedSrc = normalizeAlphaPixels(srcArgb, srcW, srcH)
        val out = IntArray(dstW * dstH) // all 0x00000000 transparent
        val scale = minOf(dstW.toFloat() / srcW, dstH.toFloat() / srcH)
        val drawW = (srcW * scale).toInt().coerceAtLeast(1)
        val drawH = (srcH * scale).toInt().coerceAtLeast(1)
        val offsetX = (dstW - drawW) / 2
        val offsetY = (dstH - drawH) / 2
        for (dy in 0 until drawH) {
            val sy = ((dy.toFloat() / drawH) * srcH).toInt().coerceIn(0, srcH - 1)
            val dstRow = (offsetY + dy) * dstW
            val srcRow = sy * srcW
            for (dx in 0 until drawW) {
                val sx = ((dx.toFloat() / drawW) * srcW).toInt().coerceIn(0, srcW - 1)
                out[dstRow + offsetX + dx] = normalizedSrc[srcRow + sx]
            }
        }
        return out
    }

    fun normalizeBitmapToPngBytes(bitmap: Bitmap, targetSize: Int = 48): ByteArray {
        val normalized = fitAndNormalizeBitmap(bitmap, targetSize, targetSize)
        val bos = ByteArrayOutputStream()
        normalized.compress(Bitmap.CompressFormat.PNG, 100, bos)
        return bos.toByteArray()
    }

    fun fitAndNormalizeBitmap(bitmap: Bitmap, targetWidth: Int, targetHeight: Int): Bitmap {
        // Normalize source pixels BEFORE letterboxing so opaque non-square images are not
        // misclassified as already transparent due to letterbox border pixels.
        val srcW = bitmap.width.coerceAtLeast(1)
        val srcH = bitmap.height.coerceAtLeast(1)
        val srcPixels = IntArray(srcW * srcH)
        bitmap.getPixels(srcPixels, 0, srcW, 0, 0, srcW, srcH)
        val normalizedSrcPixels = normalizeAlphaPixels(srcPixels, srcW, srcH)
        val normalizedSrcBmp = Bitmap.createBitmap(srcW, srcH, Bitmap.Config.ARGB_8888)
        normalizedSrcBmp.setPixels(normalizedSrcPixels, 0, srcW, 0, 0, srcW, srcH)

        val out = Bitmap.createBitmap(targetWidth, targetHeight, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(out)
        val scale = minOf(targetWidth.toFloat() / srcW, targetHeight.toFloat() / srcH)
        val drawW = (srcW * scale).toInt().coerceAtLeast(1)
        val drawH = (srcH * scale).toInt().coerceAtLeast(1)
        val left = (targetWidth - drawW) / 2f
        val top = (targetHeight - drawH) / 2f
        val dst = android.graphics.RectF(left, top, left + drawW, top + drawH)
        val paint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
        canvas.drawBitmap(normalizedSrcBmp, null, dst, paint)
        return out
    }

    /**
     * Resolves the Band firmware target icon size (px) for a page icon alias based on the
     * referencing layout element(s): 20x20 for small icon slots (MetricsWithIcons,
     * SingleMetricWithIcon) and 46x46 for large icon slots (SingleMetricWithSecondary).
     */
    fun targetPageIconSize(manifest: WebTileManifest, alias: String, bandClass: BandClass): Int {
        var sawSmall = false
        var sawLarge = false
        for (page in manifest.pages) {
            val layout = WebTileLayout.fromManifestName(page.layout) ?: continue
            for (ib in page.iconBindings) {
                if (ib.conditions.any { it.icon == alias }) {
                    when (layout) {
                        WebTileLayout.SINGLE_METRIC_WITH_SECONDARY -> sawLarge = true
                        WebTileLayout.METRICS_WITH_ICONS,
                        WebTileLayout.SINGLE_METRIC_WITH_ICON -> sawSmall = true
                        else -> Unit
                    }
                }
            }
        }
        return when {
            sawLarge -> 46
            sawSmall -> 20
            else -> bandClass.tileIconPreferredSize
        }
    }

    fun encodeBitmapToRle(bitmap: Bitmap, targetWidth: Int, targetHeight: Int): ByteArray {
        val normalized = fitAndNormalizeBitmap(bitmap, targetWidth, targetHeight)
        val bandIcon = BandTileInstaller.BandIcon.fromBitmap(normalized, targetWidth, targetHeight)
        return BandTileInstaller.encodeIconRle(bandIcon)
    }

    fun decodePngBytes(bytes: ByteArray?): Bitmap? {
        if (bytes == null || bytes.isEmpty()) return null
        val opts = BitmapFactory.Options().apply { inScaled = false }
        return try {
            BitmapFactory.decodeByteArray(bytes, 0, bytes.size, opts)
        } catch (_: Exception) {
            null
        }
    }

    fun buildTileIconBundle(
        storage: WebTileStorage,
        record: WebTileRecord,
        bandClass: BandClass,
        fallbackBitmap: () -> Bitmap
    ): Pair<List<ByteArray>, Map<String, Int>> {
        val mainSize = bandClass.tileIconPreferredSize
        val mainBmp = record.manifest.primaryTileIconPath()
            ?.let { storage.readAsset(record.meta.tileId, it) }
            ?.let(::decodePngBytes)
            ?: fallbackBitmap()
        val badgeBmp = record.manifest.primaryBadgeIconPath()
            ?.let { storage.readAsset(record.meta.tileId, it) }
            ?.let(::decodePngBytes)
            ?: mainBmp

        val rles = mutableListOf<ByteArray>()
        rles.add(encodeBitmapToRle(mainBmp, mainSize, mainSize))
        rles.add(encodeBitmapToRle(badgeBmp, BandTileInstaller.SMALL_ICON_SIZE, BandTileInstaller.SMALL_ICON_SIZE))

        val aliasToSlot = LinkedHashMap<String, Int>()
        for ((alias, path) in record.manifest.icons.entries.take(WebTileManifest.MAX_PAGE_ICONS)) {
            val pageBmp = storage.readAsset(record.meta.tileId, path)?.let(::decodePngBytes) ?: mainBmp
            val targetPx = targetPageIconSize(record.manifest, alias, bandClass)
            val encodePx = if (pageBmp.width == pageBmp.height && pageBmp.width in 1..targetPx) {
                pageBmp.width
            } else {
                targetPx
            }
            val slot = rles.size
            if (slot >= 15) break
            rles.add(encodeBitmapToRle(pageBmp, encodePx, encodePx))
            aliasToSlot[alias] = slot
        }

        return rles to aliasToSlot
    }
}

data class WebTileInstallPlan(
    val tileId: UUID,
    val name: String,
    val iconRles: List<ByteArray>,
    val layoutBlobs: List<ByteArray>,
    val customTheme: ThemeColors?,
    val settingsMask: Int,
    val iconAliasToSlot: Map<String, Int>
)

/**
 * Coordinates Web Tile storage, icon/layout compilation, Band installation, Start Strip
 * reconciliation, and periodic background HTTP polling while the Band is connected.
 */
class WebTileManager(
    private val context: Context,
    val storage: WebTileStorage = WebTileStorage(File(context.filesDir, "webtiles"))
) {
    private val mainHandler = Handler(Looper.getMainLooper())
    private val syncExecutor = Executors.newSingleThreadExecutor { r ->
        Thread(r, "BandWebTileSync").apply { isDaemon = true }
    }

    @Volatile
    private var lastInstalledIdsOnBand: Set<UUID> = emptySet()

    private val _webTiles = MutableStateFlow<List<WebTileSummary>>(emptyList())
    val webTiles: StateFlow<List<WebTileSummary>> = _webTiles.asStateFlow()

    init {
        reloadList(emptySet())
    }

    fun reloadList(installedTileIdsOnCurrentBand: Set<UUID> = lastInstalledIdsOnBand) {
        lastInstalledIdsOnBand = installedTileIdsOnCurrentBand
        val records = storage.listAll()
        _webTiles.value = records.map { rec ->
            val layouts = rec.manifest.resolvedLayouts().distinct()
            val layoutSummary = when (layouts.size) {
                0 -> "No layout"
                1 -> layouts.first().displayTitle
                else -> "${layouts.size} layouts"
            }
            WebTileSummary(
                tileId = rec.meta.tileId,
                name = rec.manifest.name,
                description = rec.manifest.description,
                layoutSummary = layoutSummary,
                resourceCount = rec.manifest.resources.size,
                pageTemplateCount = rec.manifest.pages.size,
                refreshIntervalMinutes = rec.manifest.clampedRefreshMinutes(),
                enabled = rec.meta.enabled,
                installedOnCurrentBand = rec.meta.tileId in installedTileIdsOnCurrentBand,
                lastSyncMillis = rec.meta.lastSyncMillis,
                lastSyncSuccess = rec.meta.lastSyncSuccess,
                lastError = rec.meta.lastError,
                lastPageCount = rec.meta.lastPageCount,
                accentColorRgb = rec.manifest.tileTheme?.toBandThemeColors()?.base
            )
        }
    }

    fun hasSavedWebTile(tileId: UUID): Boolean = storage.load(tileId) != null

    fun buildInstallPlan(record: WebTileRecord, bandClass: BandClass): WebTileInstallPlan {
        val layouts = orderedUniqueLayouts(record.manifest)
        val layoutBlobs = layouts.map { layout ->
            BandTileInstaller.readRawLayoutBlob(context, layout.rawResFor(bandClass))
        }
        val (iconRles, aliasToSlot) = WebTileIconCodec.buildTileIconBundle(
            storage = storage,
            record = record,
            bandClass = bandClass,
            fallbackBitmap = { defaultFallbackIconBitmap() }
        )
        val customTheme = record.manifest.tileTheme?.toBandThemeColors()
        val settingsMask = settingsMaskFor(hasCustomTheme = customTheme != null)
        return WebTileInstallPlan(
            tileId = record.meta.tileId,
            name = record.manifest.name.take(21),
            iconRles = iconRles,
            layoutBlobs = layoutBlobs,
            customTheme = customTheme,
            settingsMask = settingsMask,
            iconAliasToSlot = aliasToSlot
        )
    }

    fun installToBand(
        client: Band2BleClient,
        tileId: UUID,
        bandClass: BandClass,
        order: Int = 99,
        onComplete: (Boolean, String) -> Unit
    ) {
        syncExecutor.execute {
            val record = storage.load(tileId)
            if (record == null) {
                mainHandler.post { onComplete(false, "Saved Web Tile not found") }
                return@execute
            }
            val plan = try {
                buildInstallPlan(record, bandClass)
            } catch (e: Exception) {
                mainHandler.post { onComplete(false, "Failed to prepare Web Tile: ${e.message}") }
                return@execute
            }

            client.installWebTile(
                tileId = plan.tileId,
                name = plan.name,
                iconRles = plan.iconRles,
                layoutBlobs = plan.layoutBlobs,
                settingsMask = plan.settingsMask,
                customTheme = plan.customTheme,
                order = order
            ) { result ->
                when (result) {
                    is CommandResult.Success -> {
                        lastInstalledIdsOnBand = lastInstalledIdsOnBand + tileId
                        reloadList(lastInstalledIdsOnBand)
                        refreshTileNow(
                            client = client,
                            tileId = tileId,
                            bandClass = bandClass,
                            forcePagePush = true
                        ) { refreshOk, refreshMsg ->
                            val msg = if (refreshOk) {
                                "Installed \"${plan.name}\" & synced ($refreshMsg)"
                            } else {
                                "Installed \"${plan.name}\" (initial fetch: $refreshMsg)"
                            }
                            onComplete(true, msg)
                        }
                    }
                    is CommandResult.Failure -> {
                        onComplete(false, result.error)
                    }
                    else -> {
                        onComplete(false, "Unexpected Band response")
                    }
                }
            }
        }
    }

    fun refreshTileNow(
        client: Band2BleClient,
        tileId: UUID,
        bandClass: BandClass,
        forcePagePush: Boolean = true,
        onComplete: ((Boolean, String) -> Unit)? = null
    ) {
        syncExecutor.execute {
            val (ok, msg) = refreshTileBlocking(client, tileId, bandClass, forcePagePush)
            reloadList(lastInstalledIdsOnBand)
            if (onComplete != null) {
                mainHandler.post { onComplete(ok, msg) }
            }
        }
    }

    fun syncDueTiles(
        client: Band2BleClient,
        installedTileIds: Set<UUID>,
        bandClass: BandClass
    ) {
        if (!client.isReadyForTileOperations()) return
        lastInstalledIdsOnBand = installedTileIds
        syncExecutor.execute {
            val now = System.currentTimeMillis()
            val records = storage.listAll()
            var anyUpdated = false
            for (rec in records) {
                if (!client.isReadyForTileOperations()) break
                if (rec.meta.tileId !in installedTileIds) continue
                if (!isRefreshDue(rec.meta, rec.manifest.clampedRefreshMinutes(), now)) continue
                refreshTileBlocking(client, rec.meta.tileId, bandClass, forcePagePush = false)
                anyUpdated = true
            }
            if (anyUpdated) {
                reloadList(installedTileIds)
            }
        }
    }

    /**
     * Called after Start Strip "Apply to Band" re-enables one or more saved Web Tiles so
     * their multi-layout .lblob slots, custom theme colors, and live pages are restored cleanly.
     */
    fun syncPostStripReenable(
        client: Band2BleClient,
        reenabledIds: Set<UUID>,
        bandClass: BandClass
    ) {
        if (reenabledIds.isEmpty()) return
        syncExecutor.execute {
            try {
                Thread.sleep(1200)
            } catch (_: InterruptedException) {
                return@execute
            }
            for (tileId in reenabledIds) {
                val rec = storage.load(tileId) ?: continue
                if (!client.isReadyForTileOperations()) break
                try {
                    val plan = buildInstallPlan(rec, bandClass)
                    val uploadRes = client.uploadWebTileLayoutsAndThemeSync(
                        tileId = plan.tileId,
                        layoutBlobs = plan.layoutBlobs,
                        customTheme = plan.customTheme
                    )
                    if (uploadRes is CommandResult.Failure) {
                        Log.w(TAG, "Post-strip layout/theme restore failed for $tileId: ${uploadRes.error}")
                        storage.saveMeta(
                            rec.meta.copy(
                                lastSyncSuccess = false,
                                lastError = "Layout upload failed: ${uploadRes.error}"
                            )
                        )
                        continue
                    }
                    refreshTileBlocking(client, tileId, bandClass, forcePagePush = true)
                } catch (e: Exception) {
                    Log.w(TAG, "Post-strip restore failed for Web Tile $tileId: ${e.message}")
                }
            }
            reloadList(lastInstalledIdsOnBand + reenabledIds)
        }
    }

    private fun refreshTileBlocking(
        client: Band2BleClient,
        tileId: UUID,
        bandClass: BandClass,
        forcePagePush: Boolean
    ): Pair<Boolean, String> {
        val record = storage.load(tileId) ?: return false to "Tile not found"
        val now = System.currentTimeMillis()
        return try {
            val fetchedBodies = record.manifest.resources.mapIndexed { idx, res ->
                WebTileEngine.fetchResource(res.url, record.meta.resourceAuth[idx])
            }
            val (_, aliasToSlot) = WebTileIconCodec.buildTileIconBundle(
                storage = storage,
                record = record,
                bandClass = bandClass,
                fallbackBitmap = { defaultFallbackIconBitmap() }
            )
            val render = WebTileEngine.renderManifest(
                manifest = record.manifest,
                fetchedBodies = fetchedBodies,
                tileId = tileId,
                iconAliasToSlot = aliasToSlot,
                previousFingerprints = record.meta.lastNotifiedFingerprints,
                baselineSeeded = record.meta.notificationsBaselineSeeded
            )

            val shouldPushPages = forcePagePush || render.contentHash != record.meta.lastContentHash
            if (shouldPushPages && render.pages.isNotEmpty()) {
                val rawPackets = render.pages.map { page ->
                    BandTileInstaller.buildSetPagesPacket(
                        tileId = tileId,
                        pageId = page.pageId,
                        layoutIndex = page.layoutIndex,
                        elements = page.elements
                    )
                }
                val orderedPackets = orderPagePacketsForBandLifo(rawPackets)
                val pushRes = client.pushWebTilePagesSync(
                    tileId = tileId,
                    pagePackets = orderedPackets,
                    clearFirst = true
                )
                if (pushRes is CommandResult.Failure) {
                    throw IllegalStateException(pushRes.error)
                }
            }

            // Deliver newly triggered notifications on both Band 1 (GenericDialog 100) and Band 2 (pbType 104)
            for (alert in render.newlyTriggeredNotifications) {
                client.sendTileDialog(tileId, alert.title.ifBlank { record.manifest.name }, alert.body)
            }

            val updatedMeta = record.meta.copy(
                lastSyncMillis = now,
                lastSyncSuccess = true,
                lastError = null,
                lastContentHash = render.contentHash,
                lastPageCount = render.pages.size,
                notificationsBaselineSeeded = render.seededBaseline,
                lastNotifiedFingerprints = render.updatedFingerprints
            )
            storage.saveMeta(updatedMeta)
            true to "${render.pages.size} page(s)"
        } catch (e: Exception) {
            Log.w(TAG, "Web Tile sync failed for ${record.manifest.name}: ${e.message}")
            val errMsg = e.message ?: "Sync error"
            storage.saveMeta(
                record.meta.copy(
                    lastSyncMillis = now,
                    lastSyncSuccess = false,
                    lastError = errMsg
                )
            )
            false to errMsg
        }
    }

    private fun defaultFallbackIconBitmap(): Bitmap {
        val opts = BitmapFactory.Options().apply { inScaled = false }
        return BitmapFactory.decodeResource(context.resources, R.drawable.weatherclearday_envoy, opts)
            ?: Bitmap.createBitmap(48, 48, Bitmap.Config.ARGB_8888)
    }

    companion object {
        private const val TAG = "WebTileManager"

        @Volatile
        private var sharedInstance: WebTileManager? = null

        fun getInstance(context: Context): WebTileManager {
            return sharedInstance ?: synchronized(this) {
                sharedInstance ?: WebTileManager(context.applicationContext).also { sharedInstance = it }
            }
        }

        fun settingsMaskFor(hasCustomTheme: Boolean): Int {
            var mask = BandTileInstaller.TileSettings.ENABLE_NOTIFICATION or
                BandTileInstaller.TileSettings.ENABLE_BADGING or
                BandTileInstaller.TileSettings.ENABLE_AUTO_UPDATE
            if (hasCustomTheme) {
                mask = mask or BandTileInstaller.TileSettings.USE_CUSTOM_COLOR_FOR_TILE
            }
            return mask
        }

        fun isRefreshDue(meta: WebTileMeta, refreshIntervalMinutes: Int, nowMillis: Long): Boolean {
            if (!meta.enabled) return false
            val intervalMs = refreshIntervalMinutes
                .coerceIn(WebTileManifest.MIN_REFRESH_MINUTES, WebTileManifest.MAX_REFRESH_MINUTES) * 60_000L
            return (nowMillis - meta.lastSyncMillis) >= intervalMs
        }

        fun orderedUniqueLayouts(manifest: WebTileManifest): List<WebTileLayout> {
            val resolved = manifest.pages.mapNotNull { WebTileLayout.fromManifestName(it.layout) }
            val assigned = WebTileLayout.assignLayoutSlots(resolved)
            return assigned.entries.sortedBy { it.value }.map { it.key }
        }

        /**
         * Band firmware inserts SetPages packets at the front (LIFO). Send pages in reverse order
         * so index 0 (newest feed item / Page 1) is sent last and appears first when opening the tile.
         */
        fun orderPagePacketsForBandLifo(pagePackets: List<ByteArray>): List<ByteArray> =
            pagePackets.asReversed()
    }
}
