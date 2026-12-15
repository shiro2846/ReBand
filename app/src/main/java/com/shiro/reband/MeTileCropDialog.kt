package com.shiro.reband

import android.graphics.Bitmap
import android.graphics.Matrix
import android.graphics.Paint
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.detectTransformGestures
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import kotlin.math.roundToInt
import kotlin.math.max
import kotlin.math.min

internal data class MeTileCrop(
    val scale: Float, val x: Float, val y: Float, val width: Float, val height: Float
) {
    fun render(frame: Bitmap, band: BandClass = BandClass.ENVOY) =
        BandMeTile.cropToWallpaper(frame, scale, x, y, width, height, band.meTileWidth, band.meTileHeight)
}

/**
 * Interactive Dialog for selecting, panning, and zooming the portion of an image
 * to crop to the Microsoft Band 2 lockscreen wallpaper dimensions (310 × 128, 2.42:1 ratio).
 */
@Composable
internal fun MeTileCropDialog(
    sourceBitmap: Bitmap,
    bandClass: BandClass = BandClass.ENVOY,
    onCropApplied: (Bitmap) -> Unit,
    onDismiss: () -> Unit,
    animation: MeTileAnimation? = null,
    onAnimationApplied: ((MeTileCrop, Int) -> Unit)? = null,
    canUpload: Boolean = true,
    busy: Boolean = false,
    status: String = "",
    overlay: (@Composable () -> Unit)? = null
) {
    var paused by remember(animation) { mutableStateOf(false) }
    var speed by remember(animation) { mutableIntStateOf(0) }
    var frameIndex by remember(animation) { mutableIntStateOf(0) }
    val ticks = ((animation?.ticks ?: 1) * (1f + speed * .5f)).roundToInt().coerceAtMost(65535)
    LaunchedEffect(animation, ticks, paused, busy) {
        if (animation == null || paused || busy) return@LaunchedEffect
        val step = ticks * BandMeTileAnimCodec.ESTIMATED_TICK_MS.toLong()
        val start = android.os.SystemClock.uptimeMillis()
        val first = frameIndex
        while (true) {
            kotlinx.coroutines.delay(step)
            val elapsed = android.os.SystemClock.uptimeMillis() - start
            frameIndex = ((first + elapsed / step) % animation.frames.size).toInt()
        }
    }
    var userZoom by remember { mutableFloatStateOf(1.0f) }
    var panOffset by remember { mutableStateOf(Offset.Zero) }

    // Dimensions of the preview box measured via layout onSizeChanged (avoiding draw-phase writes)
    var boxWidth by remember { mutableFloatStateOf(0f) }
    var boxHeight by remember { mutableFloatStateOf(0f) }

    val imgW = sourceBitmap.width.toFloat()
    val imgH = sourceBitmap.height.toFloat()

    val density = LocalDensity.current
    val padPx = with(density) { 12.dp.toPx() }

    val availW = (boxWidth - padPx * 2).coerceAtLeast(1f)
    val availH = (boxHeight - padPx * 2).coerceAtLeast(1f)
    val targetWidth = bandClass.meTileWidth
    val targetHeight = bandClass.meTileHeight
    val targetRatio = targetWidth.toFloat() / targetHeight.toFloat()

    val (vpW, vpH) = if (availW / availH > targetRatio) {
        Pair(availH * targetRatio, availH)
    } else {
        Pair(availW, availW / targetRatio)
    }

    val coverScale = max(vpW / imgW, vpH / imgH)
    val containScale = min(vpW / imgW, vpH / imgH)
    val minZoom = (containScale / coverScale).coerceAtMost(1.0f).coerceAtLeast(0.1f)
    val maxZoom = 4.0f

    Dialog(
        onDismissRequest = { if (!busy) onDismiss() },
        properties = DialogProperties(usePlatformDefaultWidth = false)
    ) {
        Surface(
            modifier = Modifier
                .fillMaxWidth(0.95f)
                .wrapContentHeight()
                .padding(vertical = 16.dp),
            shape = RoundedCornerShape(16.dp),
            color = MaterialTheme.colorScheme.surface,
            tonalElevation = 8.dp
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState())
                    .padding(16.dp)
            ) {
                // Header
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Icon(
                            Icons.Default.Crop,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.primary,
                            modifier = Modifier.size(24.dp)
                        )
                        Spacer(modifier = Modifier.width(8.dp))
                        Column {
                            Text(
                                if (animation == null) "Crop Wallpaper" else "Crop animation",
                                style = MaterialTheme.typography.titleMedium,
                                fontWeight = FontWeight.Bold
                            )
                            val modelName = if (bandClass == BandClass.CARGO) "Band 1" else "Band 2"
                            Text(
                                "$modelName Screen • $targetWidth × $targetHeight (${"%.2f".format(targetRatio)} : 1)",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }
                    IconButton(onClick = onDismiss, enabled = !busy) {
                        Icon(Icons.Default.Close, contentDescription = "Close")
                    }
                }

                Spacer(modifier = Modifier.height(10.dp))

                // Interactive Crop Viewport Canvas
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(230.dp)
                        .clip(RoundedCornerShape(10.dp))
                        .background(Color(0xFF0F0F14))
                        .onSizeChanged { size ->
                            boxWidth = size.width.toFloat()
                            boxHeight = size.height.toFloat()
                        }
                ) {
                    Canvas(
                        modifier = Modifier
                            .fillMaxSize()
                            .pointerInput(sourceBitmap, boxWidth, boxHeight) {
                                detectTransformGestures { _, pan, gestureZoom, _ ->
                                    if (vpW > 0f && vpH > 0f) {
                                        userZoom = (userZoom * gestureZoom).coerceIn(minZoom, maxZoom)
                                        val curScale = coverScale * userZoom

                                        val scaledW = imgW * curScale
                                        val scaledH = imgH * curScale
                                        val maxX = max(0f, (scaledW - vpW) / 2f)
                                        val maxY = max(0f, (scaledH - vpH) / 2f)

                                        panOffset = Offset(
                                            x = (panOffset.x + pan.x).coerceIn(-maxX, maxX),
                                            y = (panOffset.y + pan.y).coerceIn(-maxY, maxY)
                                        )
                                    }
                                }
                            }
                    ) {
                        val boxW = size.width
                        val boxH = size.height

                        val vpLeft = (boxW - vpW) / 2f
                        val vpTop = (boxH - vpH) / 2f
                        val vpRight = vpLeft + vpW
                        val vpBottom = vpTop + vpH

                        val curScale = coverScale * userZoom

                        val scaledW = imgW * curScale
                        val scaledH = imgH * curScale
                        val maxX = max(0f, (scaledW - vpW) / 2f)
                        val maxY = max(0f, (scaledH - vpH) / 2f)

                        val clampedX = panOffset.x.coerceIn(-maxX, maxX)
                        val clampedY = panOffset.y.coerceIn(-maxY, maxY)

                        val imgLeft = (boxW / 2f + clampedX) - (scaledW / 2f)
                        val imgTop = (boxH / 2f + clampedY) - (scaledH / 2f)

                        // 1. Draw source image
                        drawIntoCanvas { canvas ->
                            val matrix = Matrix().apply {
                                postScale(curScale, curScale)
                                postTranslate(imgLeft, imgTop)
                            }
                            val paint = Paint(Paint.FILTER_BITMAP_FLAG or Paint.ANTI_ALIAS_FLAG)
                            canvas.nativeCanvas.drawBitmap(animation?.frames?.get(frameIndex) ?: sourceBitmap, matrix, paint)
                        }

                        // 2. Dim outer mask (Scrim)
                        val scrimColor = Color(0xD8000000)
                        // Top
                        drawRect(scrimColor, topLeft = Offset(0f, 0f), size = Size(boxW, vpTop))
                        // Bottom
                        drawRect(scrimColor, topLeft = Offset(0f, vpBottom), size = Size(boxW, boxH - vpBottom))
                        // Left
                        drawRect(scrimColor, topLeft = Offset(0f, vpTop), size = Size(vpLeft, vpH))
                        // Right
                        drawRect(scrimColor, topLeft = Offset(vpRight, vpTop), size = Size(boxW - vpRight, vpH))

                        // 3. Rule of Thirds Grid lines inside viewport
                        val gridColor = Color.White.copy(alpha = 0.28f)
                        val stroke1dp = with(density) { 1.dp.toPx() }
                        // Vertical grid lines
                        drawLine(gridColor, Offset(vpLeft + vpW / 3f, vpTop), Offset(vpLeft + vpW / 3f, vpBottom), stroke1dp)
                        drawLine(gridColor, Offset(vpLeft + 2f * vpW / 3f, vpTop), Offset(vpLeft + 2f * vpW / 3f, vpBottom), stroke1dp)
                        // Horizontal grid lines
                        drawLine(gridColor, Offset(vpLeft, vpTop + vpH / 3f), Offset(vpRight, vpTop + vpH / 3f), stroke1dp)
                        drawLine(gridColor, Offset(vpLeft, vpTop + 2f * vpH / 3f), Offset(vpRight, vpTop + 2f * vpH / 3f), stroke1dp)

                        // 4. Viewport Border
                        val borderColor = Color(0xFF00E5FF)
                        drawRect(
                            color = borderColor.copy(alpha = 0.85f),
                            topLeft = Offset(vpLeft, vpTop),
                            size = Size(vpW, vpH),
                            style = Stroke(width = with(density) { 2.dp.toPx() })
                        )

                        // 5. Corner Bracket Guides
                        val cornerLen = with(density) { 16.dp.toPx() }
                        val cornerStroke = with(density) { 3.5.dp.toPx() }
                        val cornerColor = Color.White

                        // Top-Left
                        drawLine(cornerColor, Offset(vpLeft, vpTop), Offset(vpLeft + cornerLen, vpTop), cornerStroke)
                        drawLine(cornerColor, Offset(vpLeft, vpTop), Offset(vpLeft, vpTop + cornerLen), cornerStroke)
                        // Top-Right
                        drawLine(cornerColor, Offset(vpRight, vpTop), Offset(vpRight - cornerLen, vpTop), cornerStroke)
                        drawLine(cornerColor, Offset(vpRight, vpTop), Offset(vpRight, vpTop + cornerLen), cornerStroke)
                        // Bottom-Left
                        drawLine(cornerColor, Offset(vpLeft, vpBottom), Offset(vpLeft + cornerLen, vpBottom), cornerStroke)
                        drawLine(cornerColor, Offset(vpLeft, vpBottom), Offset(vpLeft, vpBottom - cornerLen), cornerStroke)
                        // Bottom-Right
                        drawLine(cornerColor, Offset(vpRight, vpBottom), Offset(vpRight - cornerLen, vpBottom), cornerStroke)
                        drawLine(cornerColor, Offset(vpRight, vpBottom), Offset(vpRight, vpBottom - cornerLen), cornerStroke)
                    }

                    if (overlay != null && boxWidth > 0f) {
                        Box(Modifier.align(Alignment.Center).requiredSize(
                            with(density) { vpW.toDp() }, with(density) { vpH.toDp() }
                        ).clip(androidx.compose.ui.graphics.RectangleShape)) { overlay() }
                    }

                    // Helper badge overlay at top right of viewport
                    Surface(
                        modifier = Modifier
                            .align(Alignment.TopEnd)
                            .padding(8.dp),
                        color = Color.Black.copy(alpha = 0.65f),
                        shape = RoundedCornerShape(4.dp)
                    ) {
                        Text(
                            "${sourceBitmap.width}×${sourceBitmap.height} → $targetWidth×$targetHeight",
                            modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp),
                            style = MaterialTheme.typography.labelSmall,
                            color = Color.White.copy(alpha = 0.85f)
                        )
                    }
                }

                Spacer(modifier = Modifier.height(10.dp))

                // Zoom control slider
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Icon(
                        Icons.Default.ZoomOut,
                        contentDescription = "Zoom Out",
                        modifier = Modifier.size(18.dp),
                        tint = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    Slider(
                        value = userZoom.coerceIn(minZoom, maxZoom),
                        onValueChange = { newZoom ->
                            userZoom = newZoom
                            if (vpW > 0f && vpH > 0f) {
                                val curScale = coverScale * userZoom
                                val maxX = max(0f, (imgW * curScale - vpW) / 2f)
                                val maxY = max(0f, (imgH * curScale - vpH) / 2f)
                                panOffset = Offset(
                                    x = panOffset.x.coerceIn(-maxX, maxX),
                                    y = panOffset.y.coerceIn(-maxY, maxY)
                                )
                            }
                        },
                        valueRange = minZoom..maxZoom,
                        modifier = Modifier
                            .weight(1f)
                            .padding(horizontal = 8.dp)
                    )
                    Icon(
                        Icons.Default.ZoomIn,
                        contentDescription = "Zoom In",
                        modifier = Modifier.size(18.dp),
                        tint = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    Spacer(modifier = Modifier.width(6.dp))
                    Text(
                        "${(userZoom * 100).toInt()}%",
                        style = MaterialTheme.typography.labelMedium,
                        fontWeight = FontWeight.Bold,
                        color = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.width(42.dp)
                    )
                }

                // Alignment & Fit Presets
                Row(
                    modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    SuggestionChip(
                        onClick = {
                            userZoom = 1.0f
                            panOffset = Offset.Zero
                        },
                        label = { Text("Fill") }
                    )
                    SuggestionChip(
                        onClick = {
                            panOffset = Offset.Zero
                        },
                        label = { Text("Center") }
                    )
                    if (imgH > imgW) {
                        // Portrait orientation
                        SuggestionChip(
                            onClick = {
                                if (vpH > 0f) {
                                    val curScale = coverScale * userZoom
                                    val maxY = max(0f, (imgH * curScale - vpH) / 2f)
                                    panOffset = Offset(panOffset.x, maxY)
                                }
                            },
                            label = { Text("Top") }
                        )
                        SuggestionChip(
                            onClick = {
                                if (vpH > 0f) {
                                    val curScale = coverScale * userZoom
                                    val maxY = max(0f, (imgH * curScale - vpH) / 2f)
                                    panOffset = Offset(panOffset.x, -maxY)
                                }
                            },
                            label = { Text("Bottom") }
                        )
                    } else {
                        // Landscape orientation
                        SuggestionChip(
                            onClick = {
                                if (vpW > 0f) {
                                    val curScale = coverScale * userZoom
                                    val maxX = max(0f, (imgW * curScale - vpW) / 2f)
                                    panOffset = Offset(maxX, panOffset.y)
                                }
                            },
                            label = { Text("Left") }
                        )
                        SuggestionChip(
                            onClick = {
                                if (vpW > 0f) {
                                    val curScale = coverScale * userZoom
                                    val maxX = max(0f, (imgW * curScale - vpW) / 2f)
                                    panOffset = Offset(-maxX, panOffset.y)
                                }
                            },
                            label = { Text("Right") }
                        )
                    }
                    SuggestionChip(
                        onClick = {
                            userZoom = minZoom
                            panOffset = Offset.Zero
                        },
                        label = { Text("Fit All") }
                    )
                }

                Spacer(modifier = Modifier.height(14.dp))

                if (animation != null) {
                    Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        IconButton(onClick = { paused = !paused }, enabled = !busy) {
                            Icon(if (paused) Icons.Default.PlayArrow else Icons.Default.Pause,
                                if (paused) "Play preview" else "Pause preview")
                        }
                        listOf("Smooth", "Relaxed", "Slow").forEachIndexed { index, name ->
                            FilterChip(selected = speed == index, onClick = { speed = index },
                                enabled = !busy, label = { Text(name) })
                        }
                    }
                    Text(status.ifBlank { "Drag or pinch to frame the loop. Clock and metrics are preview only." },
                        style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    if (busy) LinearProgressIndicator(Modifier.fillMaxWidth().padding(top = 6.dp))
                    Spacer(Modifier.height(10.dp))
                }

                // Bottom Action Buttons
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    OutlinedButton(
                        onClick = onDismiss,
                        enabled = !busy,
                        modifier = Modifier.weight(1f)
                    ) {
                        Text("Cancel")
                    }

                    Button(
                        onClick = {
                            val crop = MeTileCrop(coverScale * userZoom, panOffset.x, panOffset.y, vpW, vpH)
                            if (animation == null) onCropApplied(crop.render(sourceBitmap, bandClass))
                            else onAnimationApplied?.invoke(crop, ticks)
                        },
                        enabled = boxWidth > 0f && boxHeight > 0f && !busy && canUpload,
                        modifier = Modifier.weight(1.3f)
                    ) {
                        Icon(Icons.Default.Check, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(modifier = Modifier.width(6.dp))
                        Text(if (animation == null) "Apply Crop" else "Apply to Band")
                    }
                }
            }
        }
    }
}
