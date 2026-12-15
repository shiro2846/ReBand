package com.shiro.reband

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.UUID

class WebTileManagerTest {

    @Test
    fun normalizeAlphaPixelsPreservesTransparentIconsAndConvertsOpaqueLogos() {
        // 1. Already transparent icon: alpha is preserved verbatim
        val transparent = intArrayOf(
            0x00FFFFFF, 0x80FFFFFF.toInt(),
            0xFF112233.toInt(), 0x00000000
        )
        val outTransparent = WebTileIconCodec.normalizeAlphaPixels(transparent, 2, 2)
        assertEquals(0x00, (outTransparent[0] ushr 24) and 0xFF)
        assertEquals(0x80, (outTransparent[1] ushr 24) and 0xFF)
        assertEquals(0xFF, (outTransparent[2] ushr 24) and 0xFF)
        assertEquals(0x00, (outTransparent[3] ushr 24) and 0xFF)

        // 2. Opaque dark icon on white background (3x3): white corners -> alpha 0, black center -> alpha 255
        val opaqueDarkOnWhite = IntArray(9) { 0xFFFFFFFF.toInt() }
        opaqueDarkOnWhite[4] = 0xFF000000.toInt()
        val outDark = WebTileIconCodec.normalizeAlphaPixels(opaqueDarkOnWhite, 3, 3)
        assertEquals(0, (outDark[0] ushr 24) and 0xFF)
        assertEquals(255, (outDark[4] ushr 24) and 0xFF)

        // 3. Opaque white icon on black background (3x3): black corners -> alpha 0, white center -> alpha 255
        val opaqueLightOnBlack = IntArray(9) { 0xFF000000.toInt() }
        opaqueLightOnBlack[4] = 0xFFFFFFFF.toInt()
        val outLight = WebTileIconCodec.normalizeAlphaPixels(opaqueLightOnBlack, 3, 3)
        assertEquals(0, (outLight[0] ushr 24) and 0xFF)
        assertEquals(255, (outLight[4] ushr 24) and 0xFF)
    }

    @Test
    fun settingsMaskSetsCustomColorBitOnlyWhenThemePresent() {
        val defaultMask = WebTileManager.settingsMaskFor(hasCustomTheme = false)
        assertTrue((defaultMask and BandTileInstaller.TileSettings.ENABLE_NOTIFICATION) != 0)
        assertTrue((defaultMask and BandTileInstaller.TileSettings.ENABLE_BADGING) != 0)
        assertEquals(0, defaultMask and BandTileInstaller.TileSettings.USE_CUSTOM_COLOR_FOR_TILE)

        val themedMask = WebTileManager.settingsMaskFor(hasCustomTheme = true)
        assertTrue((themedMask and BandTileInstaller.TileSettings.USE_CUSTOM_COLOR_FOR_TILE) != 0)
    }

    @Test
    fun isRefreshDueRespectsIntervalAndMinimumFifteenMinuteClamp() {
        val base = 1_700_000_000_000L
        val meta = WebTileMeta(tileId = UUID.randomUUID(), enabled = true, lastSyncMillis = base)

        // 10-minute manifest value must still clamp to 15 minutes
        assertFalse(WebTileManager.isRefreshDue(meta, refreshIntervalMinutes = 10, nowMillis = base + 14 * 60_000L))
        assertTrue(WebTileManager.isRefreshDue(meta, refreshIntervalMinutes = 10, nowMillis = base + 15 * 60_000L))

        // Disabled tile is never due
        val disabled = meta.copy(enabled = false)
        assertFalse(WebTileManager.isRefreshDue(disabled, refreshIntervalMinutes = 15, nowMillis = base + 120 * 60_000L))
    }

    @Test
    fun buildLayoutSlotPlanMapsMultipleLayoutsAndRejectsOverFive() {
        val manifest = WebTileManifest(
            name = "Multi",
            pages = listOf(
                WebTilePage("MSBand_ScrollingText"),
                WebTilePage("MSBand_SingleMetric"),
                WebTilePage("MSBand_ScrollingText")
            )
        )
        val ordered = WebTileManager.orderedUniqueLayouts(manifest)
        assertEquals(listOf(WebTileLayout.SCROLLING_TEXT, WebTileLayout.SINGLE_METRIC), ordered)

        val tooMany = WebTileManifest(
            name = "TooMany",
            pages = WebTileLayout.entries.map { WebTilePage(it.manifestName) }
        )
        assertThrows(IllegalArgumentException::class.java) {
            WebTileManager.orderedUniqueLayouts(tooMany)
        }
    }

    @Test
    fun pagePushOrderReversesPagesSoPageZeroIsSentLastForBandLifo() {
        val p0 = byteArrayOf(0)
        val p1 = byteArrayOf(1)
        val p2 = byteArrayOf(2)
        val ordered = WebTileManager.orderPagePacketsForBandLifo(listOf(p0, p1, p2))
        assertEquals(listOf(2.toByte(), 1.toByte(), 0.toByte()), ordered.map { it[0] })
    }

    @Test
    fun targetPageIconDimensionMatchesReferencingLayoutSlotSize() {
        val smallIconManifest = WebTileManifest(
            name = "Small",
            icons = mapOf("smallIcon" to "icons/s.png"),
            pages = listOf(
                WebTilePage(
                    layout = "MSBand_MetricsWithIcons",
                    iconBindings = listOf(WebTileIconBinding(11, listOf(WebTileIconCondition("true", "smallIcon"))))
                )
            )
        )
        assertEquals(20, WebTileIconCodec.targetPageIconSize(smallIconManifest, "smallIcon", BandClass.ENVOY))

        val largeIconManifest = WebTileManifest(
            name = "Large",
            icons = mapOf("bigIcon" to "icons/b.png"),
            pages = listOf(
                WebTilePage(
                    layout = "MSBand_SingleMetricWithSecondary",
                    iconBindings = listOf(WebTileIconBinding(21, listOf(WebTileIconCondition("true", "bigIcon"))))
                )
            )
        )
        assertEquals(46, WebTileIconCodec.targetPageIconSize(largeIconManifest, "bigIcon", BandClass.ENVOY))
    }

    @Test
    fun prepareDescriptorsForBandPreservesUpdatedSettingsMaskOnReenabledWebTile() {
        val tileId = UUID.randomUUID()
        val oldDescriptor = BandTileInstaller.buildTileData(
            tileId = tileId,
            name = "Old Name",
            order = 0,
            settingsMask = BandTileInstaller.TileSettings.ENABLE_NOTIFICATION
        )
        val newMask = WebTileManager.settingsMaskFor(hasCustomTheme = true)
        val item = BandTileItem(
            deviceAddress = "AA:BB:CC:DD:EE:FF",
            tileId = tileId,
            name = "New Name",
            orderIndex = 0,
            isEnabled = true,
            isBuiltIn = false,
            themeColor = 0,
            settingsMask = newMask,
            rawDescriptor = oldDescriptor,
            rawIcons = ByteArray(10) { 1 }
        )
        val prepared = BandTileStripManager.prepareDescriptorsForBand(
            activeTiles = listOf(item),
            newlyAddedDynamicTileIds = setOf(tileId)
        )
        val parsed = BandTileInstaller.parseTileDescriptor(prepared.single())!!
        assertEquals(newMask, parsed.settingsMask)
    }

    @Test
    fun opaqueNonSquareSourceNormalizedBeforeLetterboxingDoesNotTurnIntoWhiteBlock() {
        // 4x2 opaque white image with dark center pixel (no alpha in source)
        val src = IntArray(8) { 0xFFFFFFFF.toInt() }
        src[1] = 0xFF000000.toInt()
        val out = WebTileIconCodec.normalizeAndFitPixels(src, srcW = 4, srcH = 2, dstW = 4, dstH = 4)
        // Top letterbox row (y=0) must be transparent
        assertEquals(0, (out[0] ushr 24) and 0xFF)
        // White area of source image (y=1, x=0) must ALSO be transparent (not 255!)
        assertEquals(0, (out[4] ushr 24) and 0xFF)
        // Dark logo pixel (y=1, x=1) must be opaque white mask (alpha 255)
        assertEquals(255, (out[5] ushr 24) and 0xFF)
    }
}
