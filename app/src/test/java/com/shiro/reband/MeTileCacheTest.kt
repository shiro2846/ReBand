package com.shiro.reband

import com.shiro.reband.BandMeTileCustom.MeTileCustomConfig
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class MeTileCacheTest {
    @get:Rule val files = TemporaryFolder()

    private val config = MeTileCustomConfig(
        customPos = true, customFont = true, customColor = true,
        splitMetric = true, fontSlot = 3, posX = 8, posY = -65,
        clockColorRgb565 = 0x07ff, metricX = 225, metricY = -45
    )
    private val frame = ByteArray(BandClass.ENVOY.meTileByteCount) { (it * 71).toByte() }
    private val stock = MeTileCustomConfig(active = false)
    private fun cache(address: String? = "AA:BB") = MeTileCache(files.root, address)

    @Test fun coldStartRestoresExactPixelsAndLayoutPerDevice() {
        cache().writeWallpaper(frame)
        cache().writeLayout(config)
        val reopened = cache("aa:bb")
        assertArrayEquals(frame, reopened.readWallpaper())
        assertEquals(config, reopened.readLayout())
        assertNull(cache("AA:CC").readLayout())
        assertNull(cache("AA:CC").readWallpaper())
        assertNull(cache(null).readLayout())
    }

    @Test fun resetAndClearAreIndependent() {
        cache().writeLayout(config)
        cache().writeWallpaper(frame)
        cache().writeLayout(stock)
        assertNull(cache().readLayout())
        assertArrayEquals(frame, cache().readWallpaper())
        val hidden = config.copy(hideMetric = true)
        cache().writeLayout(hidden)
        cache().writeWallpaper(null)
        assertEquals(hidden, cache().readLayout())
        assertNull(cache().readWallpaper())
    }

    @Test fun bandOneAndReplacementPersist() {
        cache().writeWallpaper(frame)
        val smaller = frame.copyOf(BandClass.CARGO.meTileByteCount)
        cache().writeWallpaper(smaller)
        assertArrayEquals(smaller, cache().readWallpaper())
    }

    @Test fun damagedDataIsIgnoredWithoutLosingOtherSettings() {
        cache().writeLayout(config)
        cache().writeWallpaper(frame)
        val image = files.root.walk().single { it.extension == "rgb565" }
        val bytes = image.readBytes()
        bytes[20] = bytes[20].inc()
        image.writeBytes(bytes)
        assertNull(cache().readWallpaper())
        assertEquals(config, cache().readLayout())
        files.root.walk().single { it.extension == "layout" }.writeBytes(byteArrayOf(1))
        assertNull(cache().readLayout())
        cache().writeWallpaper(frame)
        assertArrayEquals(frame, cache().readWallpaper())
    }

    @Test fun reconnectPreservesDraftButManualSyncCanReplaceIt() {
        assertTrue(MeTileCache.preferLocal(config, stock, explicit = false))
        assertTrue(MeTileCache.preferLocal(config, config.copy(posX = 50), explicit = false))
        assertFalse(MeTileCache.preferLocal(config, stock, explicit = true))
        assertFalse(MeTileCache.preferLocal(stock, config, explicit = false))
        assertFalse(MeTileCache.preferLocal(config, config, explicit = false))
    }
}
