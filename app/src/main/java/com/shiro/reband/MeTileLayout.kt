package com.shiro.reband

import com.shiro.reband.BandMeTileCustom.MeTileCustomConfig
import kotlin.math.roundToInt

/** Device pixels. The wire Y values move a row, not the top of a glyph. */
internal object MeTileLayout {
    const val WIDTH = 310
    const val HEIGHT = 128
    const val BASELINE = 110
    const val LABEL_BASELINE = 80
    const val METRIC_TOP = 56
    const val METRIC_WIDTH = 64 // room for a typical five-digit reading
    const val GAP = 10

    data class Placement(val x: Int, val y: Int, val width: Int, val top: Int) {
        val baseline get() = y + BASELINE
        fun contains(px: Float, py: Float) =
            px >= x - 4 && px <= x + width + 4 && py >= top - 5 && py <= baseline + 5
    }

    data class Face(val clock: Placement, val metric: Placement?, val fontSize: Int) {
        val overlaps get() = metric != null &&
            clock.x < metric.x + metric.width && metric.x < clock.x + clock.width &&
            clock.top < metric.baseline && metric.top < clock.baseline
    }

    fun face(config: MeTileCustomConfig, time: String): Face {
        val c = if (config.active) config else MeTileCustomConfig()
        val font = BandMeTileCustom.FontSizePreset.fromConfig(c.customFont, c.fontSlot).nominalPt
        val x = if (c.customPos) c.posX else BandMeTileCustom.STOCK_POS_X
        val y = if (c.customPos) c.posY else BandMeTileCustom.STOCK_POS_Y
        // Photo reference: "20:30" in slot 3 occupies roughly 108 x 34 Band pixels.
        // Reserve enough space for the metric when the phone includes an AM/PM suffix.
        val advance = time.sumOf { if (it == ':' || it == ' ') 18 else 53 }
        val linked = !c.splitMetric && !c.hideMetric
        val maxWidth = WIDTH - BandMeTileCustom.STOCK_POS_X - if (linked) GAP + METRIC_WIDTH else 0
        val width = (font * advance / 100f).roundToInt().coerceAtMost(maxWidth)
        val clock = Placement(x, y, width, y + BASELINE - (font * .72f).roundToInt())
        val mx = if (c.splitMetric) c.metricX else x + clock.width + GAP
        val my = if (c.splitMetric) c.metricY else y
        val metric = if (c.hideMetric) null else Placement(mx, my, METRIC_WIDTH, my + METRIC_TOP)
        return Face(clock, metric, font)
    }

    fun move(c: MeTileCustomConfig, time: String, metric: Boolean, x: Int, y: Int): MeTileCustomConfig {
        val face = face(c, time)
        if (metric && c.splitMetric && !c.hideMetric) {
            return c.copy(metricX = x.coerceIn(0, WIDTH - METRIC_WIDTH),
                metricY = y.coerceIn(-METRIC_TOP, HEIGHT - BASELINE - 2))
        }
        val linked = !c.splitMetric && !c.hideMetric
        val extent = face.clock.width + if (linked) GAP + METRIC_WIDTH else 0
        val clockTop = face.clock.top - face.clock.y
        val top = if (linked) minOf(clockTop, METRIC_TOP) else clockTop
        return c.copy(customPos = true, posX = x.coerceIn(0, (WIDTH - extent).coerceAtLeast(0)),
            posY = y.coerceIn(-top, HEIGHT - BASELINE - 2))
    }
}
