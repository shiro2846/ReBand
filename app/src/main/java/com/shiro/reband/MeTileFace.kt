package com.shiro.reband

import android.graphics.Paint
import android.graphics.Rect
import android.graphics.Typeface
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.input.pointer.pointerInput
import com.shiro.reband.BandMeTileCustom.MeTileCustomConfig
import kotlin.math.roundToInt

/** Both Appearance previews use the same Band-pixel space, independent of phone font scaling. */
@Composable
internal fun MeTileFace(
    config: MeTileCustomConfig,
    time: String,
    weekday: String,
    day: String,
    modifier: Modifier,
    onMove: ((MeTileCustomConfig) -> Unit)? = null
) {
    val face = MeTileLayout.face(config, time)
    val paint = remember { Paint(Paint.ANTI_ALIAS_FLAG) }
    val light = remember { Typeface.create("sans-serif-light", Typeface.NORMAL) }
    val bounds = remember { Rect() }
    val current by rememberUpdatedState(config)
    val move by rememberUpdatedState(onMove)
    val gesture = if (onMove == null) Modifier else Modifier.pointerInput(time, config.splitMetric, config.hideMetric) {
        var metric = false
        var x = 0f
        var y = 0f
        var sx = 1f
        var sy = 1f
        detectDragGestures(
            onDragStart = { point ->
                sx = MeTileLayout.WIDTH.toFloat() / size.width.coerceAtLeast(1)
                sy = MeTileLayout.HEIGHT.toFloat() / size.height.coerceAtLeast(1)
                val positions = MeTileLayout.face(current, time)
                metric = current.splitMetric && positions.metric?.contains(point.x * sx, point.y * sy) == true
                val target = if (metric) positions.metric!! else positions.clock
                x = target.x.toFloat()
                y = target.y.toFloat()
            }
        ) { change, delta ->
            change.consume()
            x += delta.x * sx
            y += delta.y * sy
            val next = MeTileLayout.move(current, time, metric, x.roundToInt(), y.roundToInt())
            val nx = if (metric) next.metricX else next.posX
            val ny = if (metric) next.metricY else next.posY
            if (nx != x.roundToInt()) x = nx.toFloat()
            if (ny != y.roundToInt()) y = ny.toFloat()
            move?.invoke(next)
        }
    }
    Canvas(modifier.then(gesture)) {
        drawIntoCanvas {
            val canvas = it.nativeCanvas
            canvas.save()
            canvas.scale(size.width / MeTileLayout.WIDTH, size.height / MeTileLayout.HEIGHT)
            val clock = face.clock
            paint.typeface = light
            paint.color = if (config.active && config.customColor)
                BandMeTileCustom.rgb565ToArgb(config.clockColorRgb565) else android.graphics.Color.WHITE
            paint.textSize = face.fontSize.toFloat()
            paint.getTextBounds(time, 0, time.length, bounds)
            canvas.save()
            canvas.translate(clock.x.toFloat(), clock.baseline.toFloat())
            canvas.scale(clock.width / bounds.width().coerceAtLeast(1).toFloat(),
                (clock.baseline - clock.top) / (-bounds.top).coerceAtLeast(1).toFloat())
            canvas.drawText(time, -bounds.left.toFloat(), 0f, paint)
            canvas.restore()
            face.metric?.let { metric ->
                paint.typeface = Typeface.DEFAULT
                paint.color = android.graphics.Color.WHITE
                paint.textSize = 25f
                canvas.drawText(weekday, metric.x.toFloat(), (metric.y + MeTileLayout.LABEL_BASELINE).toFloat(), paint)
                canvas.drawText(day.padStart(2, '0'), metric.x.toFloat(), metric.baseline.toFloat(), paint)
            }
            canvas.restore()
        }
    }
}
