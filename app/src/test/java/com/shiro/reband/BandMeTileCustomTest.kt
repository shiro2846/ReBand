package com.shiro.reband

import org.junit.Assert.*
import org.junit.Test

class BandMeTileCustomTest {

    @Test
    fun splitPlacement_usesBandAnchorsAndKeepsClockIndependent() {
        val initial = BandMeTileCustom.MeTileCustomConfig(
            customPos = true, posX = 8, splitMetric = true, metricX = 225,
            customFont = true, fontSlot = 3, customColor = true, clockColorRgb565 = 0x07ff
        )
        val face = MeTileLayout.face(initial, "20:30")
        assertEquals(8, face.clock.x)
        assertEquals(110, face.clock.baseline)
        assertEquals(76, face.clock.top)
        assertEquals(108, face.clock.width)
        assertFalse(face.overlaps)
        assertTrue(MeTileLayout.face(initial.copy(metricX = 40), "20:30").overlaps)
        assertEquals(225, face.metric!!.x)
        assertEquals(56, face.metric.top)
        val raised = MeTileLayout.move(initial, "20:30", true, 225, -36)
        val moved = MeTileLayout.move(raised, "20:30", false, 14, -24)
        val read = BandMeTileCustom.unpackConfig(moved.toPayloadBytes())!!
        assertEquals(moved, read)
        val final = MeTileLayout.face(read, "20:30")
        assertEquals(86, final.clock.baseline)
        assertEquals(74, final.metric!!.baseline)
        assertEquals(225, final.metric.x)
        assertTrue(final.metric.contains(230f, 40f))
        assertFalse(final.metric.contains(14f, 70f))
        assertNull(MeTileLayout.face(read.copy(hideMetric = true), "20:30").metric)
    }

    @Test
    fun linkedRow_movesTogetherAndStaysInsidePreview() {
        val stock = BandMeTileCustom.MeTileCustomConfig()
        val twelveHour = MeTileLayout.face(stock, "10:30 AM")
        assertTrue(twelveHour.metric!!.x + twelveHour.metric.width <= MeTileLayout.WIDTH)
        val moved = MeTileLayout.move(stock, "20:30", false, 500, -500)
        val face = MeTileLayout.face(moved, "20:30")
        assertEquals(0, face.clock.top)
        assertEquals(face.clock.baseline, face.metric!!.baseline)
        assertEquals(MeTileLayout.WIDTH, face.metric.x + face.metric.width)
        val split = MeTileLayout.move(moved.copy(splitMetric = true), "20:30", true, -50, 300)
        assertEquals(0, split.metricX)
        assertTrue(split.metricY + MeTileLayout.BASELINE < MeTileLayout.HEIGHT)
    }

    @Test
    fun inactiveMemoryAndVersionGates() {
        assertEquals(BandMeTileCustom.MeTileCustomConfig(active = false),
            BandMeTileCustom.unpackConfig(ByteArray(16) { -1 }))
        assertFalse(BandMeTileCustom.supportsSplitMetric("2.0.12.5202"))
        assertTrue(BandMeTileCustom.supportsSplitMetric("2.0.5202.13"))
        assertFalse(BandMeTileCustom.supportsMetricTranslation("2.0.14.5202"))
        assertTrue(BandMeTileCustom.supportsMetricTranslation("2.0.15.5202 26 R"))
    }

    @Test
    fun firmwareVersionGate_hidesOnStockAndShowsOnCustom() {
        assertFalse(BandMeTileCustom.supportsCustomMeTile(null))
        assertFalse(BandMeTileCustom.supportsCustomMeTile(""))
        assertFalse(BandMeTileCustom.supportsCustomMeTile("2.0.5202.0"))
        assertFalse(BandMeTileCustom.supportsCustomMeTile("2.0.0.5202"))
        assertFalse(BandMeTileCustom.supportsCustomMeTile("2.0.5202.0 26 R"))
        assertFalse(BandMeTileCustom.supportsCustomMeTile("2.0.5202.1"))
        assertFalse(BandMeTileCustom.supportsCustomMeTile("2.0.1.5202"))
        assertFalse(BandMeTileCustom.supportsCustomMeTile("1.0.3518.0"))

        assertTrue(BandMeTileCustom.supportsCustomMeTile("2.0.5202.2"))
        assertTrue(BandMeTileCustom.supportsCustomMeTile("2.0.2.5202"))
        assertTrue(BandMeTileCustom.supportsCustomMeTile("2.0.7.5202"))
        assertTrue(BandMeTileCustom.supportsCustomMeTile("2.0.5202.2 26 R"))
        assertTrue(BandMeTileCustom.supportsCustomMeTile("2.0.5202.3"))
        assertTrue(BandMeTileCustom.supportsCustomMeTile("2.0.5203.0"))

        assertFalse(BandMeTileCustom.supportsAnimatedMeTile("2.0.0.5202"))
        assertFalse(BandMeTileCustom.supportsAnimatedMeTile("2.0.6.5202"))
        assertTrue(BandMeTileCustom.supportsAnimatedMeTile("2.0.7.5202"))
    }

    @Test
    fun configPackAndUnpack_roundTripsExactBytes() {
        val cfg = BandMeTileCustom.MeTileCustomConfig(
            active = true,
            customPos = true,
            customFont = true,
            customColor = true,
            splitMetric = true,
            fontSlot = 4,
            posX = 19,
            posY = -4,
            clockColorRgb565 = 0x07FF,
            metricX = 225,
            metricY = -6
        )
        val payload = cfg.toPayloadBytes()
        assertEquals(16, payload.size)

        val decoded = BandMeTileCustom.unpackConfig(payload)
        assertNotNull(decoded)
        assertEquals(cfg, decoded)

        val pkt = BandMeTileCustom.buildSetConfigPacket(cfg)
        assertEquals(24, pkt.size)
        assertEquals(0xF9.toByte(), pkt[0])
        assertEquals(0x2E.toByte(), pkt[1])
        assertEquals(0x01.toByte(), pkt[2]) // code=1, transferless=false
        assertEquals(0xFE.toByte(), pkt[3]) // facility=0xFE
    }

    @Test
    fun colorConversions_workForStandardAndHex() {
        assertEquals(0x07FF, BandMeTileCustom.argbToRgb565(0xFF00FFFF.toInt()))
        assertEquals(0xF800, BandMeTileCustom.argbToRgb565(0xFFFF0000.toInt()))
        assertEquals(0xFFFF, BandMeTileCustom.argbToRgb565(0xFFFFFFFF.toInt()))

        assertEquals(0xFF00FFFF.toInt(), BandMeTileCustom.parseHexColor("#00FFFF"))
        assertEquals(0xFF00FFFF.toInt(), BandMeTileCustom.parseHexColor("00ffff"))
        assertNull(BandMeTileCustom.parseHexColor("#12345"))
        assertNull(BandMeTileCustom.parseHexColor("ZZZZZZ"))
        assertEquals("#00FFFF", BandMeTileCustom.formatHexColor(0xFF00FFFF.toInt()))
    }

    @Test
    fun animatedWallpaperGateAndPackets_workCorrectly() {
        assertFalse(BandMeTileCustom.supportsAnimatedMeTile("2.0.5202.0"))
        assertFalse(BandMeTileCustom.supportsAnimatedMeTile("2.0.5202.6"))
        assertTrue(BandMeTileCustom.supportsAnimatedMeTile("2.0.5202.7"))
        assertTrue(BandMeTileCustom.supportsAnimatedMeTile("2.0.5203.0"))

        val cfg = BandMeTileCustom.buildSetAnimConfigPacket(active = true, frameCount = 4, intervalTicks = 10)
        assertEquals(16, cfg.size)
        assertEquals(0x03.toByte(), cfg[2]) // code=3
        assertEquals(0xFE.toByte(), cfg[3]) // facility=0xFE
        // intervalTicks clamped to MIN_ANIM_INTERVAL (15)
        assertEquals(15.toByte(), cfg[14])
    }

    @Test
    fun b2anCodec_compressesAndRoundTripsExactPixels() {
        assertFalse(BandMeTileAnimCodec.supportsB2an("2.0.11.5202"))
        assertTrue(BandMeTileAnimCodec.supportsB2an("2.0.12.5202"))
        assertTrue(BandMeTileAnimCodec.supportsB2an("2.0.5202.12"))

        // Build 4 synthetic 310x128 frames with solid background + moving cyan block
        val n = BandMeTileAnimCodec.PIXEL_COUNT
        val bg = 0x001F.toShort() // blue
        val fg = 0x07E0.toShort() // green (exact 5-5-5 -> 5-6-5 round-trip)
        val frames = (0 until 4).map { f ->
            ShortArray(n) { idx ->
                val x = idx % 310
                val y = idx / 310
                if (x in (f * 30)..(f * 30 + 40) && y in 20..80) fg else bg
            }
        }

        val blob = BandMeTileAnimCodec.encodeB2anFromRgb565(frames, intervalTicks = 8)
        // Raw 4 frames = 317,440 bytes; B2AN should be < 5,000 bytes!
        assertTrue("Expected high compression, got ${blob.size} bytes", blob.size < 5000)

        // Decode sequentially into a framebuffer and verify every pixel matches!
        val fb = ShortArray(n)
        for (f in frames.indices) {
            BandMeTileAnimCodec.decodeFrameInto(blob, f, fb)
            assertArrayEquals("Frame $f mismatch", frames[f], fb)
        }
    }
}
