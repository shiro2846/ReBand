package com.shiro.reband

import android.graphics.Bitmap
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlin.math.roundToInt

/**
 * Custom Me Tile UI card — ONLY shown when the connected Band 2 is running
 * custom firmware >= 2.0.5202.2 (checked via [BandMeTileCustom.supportsCustomMeTile]).
 */
@Composable
fun MeTileCustomizerCard(
    viewModel: BandViewModel,
    wallpaperBitmap: Bitmap?,
    isConnected: Boolean,
    time: String,
    weekday: String,
    day: String,
    firmware: String?
) {
    val status by viewModel.customMeTileStatus.collectAsState()
    val syncId by viewModel.meTileSyncId.collectAsState()
    // Editing updates the preview cache. Only a reload should reset the editor controls.
    val savedConfig = remember(syncId) { viewModel.customMeTileConfig.value }
    val supportsSplit = BandMeTileCustom.supportsSplitMetric(firmware)
    val translated = BandMeTileCustom.supportsMetricTranslation(firmware)
    val isApplying by viewModel.isApplyingCustomMeTile.collectAsState()
    var draft by remember(savedConfig, syncId) {
        mutableStateOf(savedConfig.copy(active = true,
            splitMetric = supportsSplit && savedConfig.splitMetric,
            hideMetric = supportsSplit && savedConfig.hideMetric))
    }
    val selectedPreset = BandMeTileCustom.FontSizePreset.fromConfig(draft.customFont, draft.fontSlot)
    var customColorEnabled by remember(savedConfig, syncId) { mutableStateOf(savedConfig.customColor) }

    val initialArgb = BandMeTileCustom.rgb565ToArgb(savedConfig.clockColorRgb565)
    var red by remember(initialArgb, syncId) { mutableStateOf(((initialArgb shr 16) and 0xFF).toFloat()) }
    var green by remember(initialArgb, syncId) { mutableStateOf(((initialArgb shr 8) and 0xFF).toFloat()) }
    var blue by remember(initialArgb, syncId) { mutableStateOf((initialArgb and 0xFF).toFloat()) }
    var hexInput by remember(initialArgb, syncId) { mutableStateOf(BandMeTileCustom.formatHexColor(initialArgb)) }
    var hexError by remember(syncId) { mutableStateOf(false) }

    val currentArgb = (0xFF shl 24) or
            (red.roundToInt().coerceIn(0, 255) shl 16) or
            (green.roundToInt().coerceIn(0, 255) shl 8) or
            blue.roundToInt().coerceIn(0, 255)
    val currentColor = Color(currentArgb)
    val currentRgb565 = BandMeTileCustom.argbToRgb565(currentArgb)

    val preview = draft.copy(customColor = customColorEnabled, clockColorRgb565 = currentRgb565)
    LaunchedEffect(syncId, preview, hexError) {
        if (!hexError) viewModel.rememberMeTileDraft(preview, syncId)
    }
    val face = MeTileLayout.face(preview, time)
    val independent = draft.splitMetric && !draft.hideMetric

    val quickSwatches = listOf(
        0xFFFFFFFF.toInt(), // White
        0xFF00FFFF.toInt(), // Cyan
        0xFF39FF14.toInt(), // Neon Green
        0xFFFFD700.toInt(), // Gold
        0xFFFF6B35.toInt(), // Coral
        0xFFFF33AA.toInt(), // Magenta
        0xFF4DA6FF.toInt(), // Sky Blue
        0xFFFF2222.toInt()  // Red
    )

    FluentCard(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(12.dp)
    ) {
        Column(modifier = Modifier.padding(16.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        "Custom Me Tile",
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.SemiBold
                    )
                    Text(
                        "Applied layouts restore after a Band restart. Edits stay on this phone until applied.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                TextButton(
                    onClick = { viewModel.refreshCustomMeTileConfig(explicit = true) },
                    enabled = isConnected && !isApplying
                ) {
                    Text("Sync", fontSize = 12.sp)
                }
            }

            Spacer(modifier = Modifier.height(12.dp))

            // Interactive 310x128 Me Tile Preview (drag clock & metric independently)
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .aspectRatio(310f / 128f)
                    .clip(RoundedCornerShape(8.dp))
                    .background(Color(0xFF10141C))
                    .border(1.dp, MaterialTheme.colorScheme.outlineVariant, RoundedCornerShape(8.dp))
            ) {
                if (wallpaperBitmap != null) {
                    Image(
                        bitmap = wallpaperBitmap.asImageBitmap(),
                        contentDescription = "Me Tile Wallpaper Preview",
                        contentScale = ContentScale.FillBounds,
                        modifier = Modifier.fillMaxSize()
                    )
                }
                MeTileFace(preview, time, weekday, day, Modifier.fillMaxSize(),
                    onMove = if (isApplying) null else { next -> draft = next })
            }
            if (status.isNotEmpty()) {
                Text(status, style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            if (wallpaperBitmap == null) {
                Text("Sync to load the Band’s saved wallpaper.", style = MaterialTheme.typography.bodySmall)
            }
            if (face.overlaps) {
                Text("Clock and metric may overlap.", style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.error)
            }
            if (!translated) {
                Text("Firmware 2.0.5202.15 adds vertical text movement and fixes split placement.",
                    style = MaterialTheme.typography.bodySmall)
            }
            if (supportsSplit) {
                Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
                    Text("Split clock and metric", modifier = Modifier.weight(1f))
                    Switch(checked = draft.splitMetric, enabled = !draft.hideMetric && !isApplying,
                        onCheckedChange = { split ->
                            val next = if (split && draft.metricX == 0 && draft.metricY == 0 && face.clock.x < 64) {
                                // Pre-split firmware stored zeros in the last four bytes.
                                draft.copy(splitMetric = true, metricX = BandMeTileCustom.DEFAULT_METRIC_X)
                            } else draft.copy(splitMetric = split)
                            draft = if (split) next else MeTileLayout.move(next, time, false, face.clock.x, face.clock.y)
                        })
                }
                Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
                    Text("Hide metric", modifier = Modifier.weight(1f))
                    Switch(checked = draft.hideMetric, enabled = !isApplying,
                        onCheckedChange = { hide ->
                            val next = draft.copy(hideMetric = hide)
                            draft = if (hide || draft.splitMetric) next
                                else MeTileLayout.move(next, time, false, face.clock.x, face.clock.y)
                        })
                }
            }
            PositionControls(if (independent || draft.hideMetric) "Clock" else "Row", face.clock, !isApplying) { x, y ->
                draft = MeTileLayout.move(draft, time, false, x, y)
            }
            if (independent && face.metric != null) {
                PositionControls("Metric", face.metric, !isApplying) { x, y ->
                    draft = MeTileLayout.move(draft, time, true, x, y)
                }
            }
            Text("X starts at the left edge. Y moves the baseline from 110 px. Negative values move up.",
                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            Spacer(modifier = Modifier.height(12.dp))

            // 1. Quick Font Size Presets
            Text(
                "Clock Size",
                style = MaterialTheme.typography.labelMedium,
                fontWeight = FontWeight.Medium
            )
            Spacer(modifier = Modifier.height(6.dp))
            FluentSegmentedRow(
                options = BandMeTileCustom.FontSizePreset.entries,
                selected = selectedPreset,
                labelOf = { it.label },
                onSelect = { preset ->
                    if (!isApplying) {
                        val next = draft.copy(customFont = preset.isCustomFont, fontSlot = preset.fontSlot)
                        draft = MeTileLayout.move(next, time, false, face.clock.x, face.clock.y)
                    }
                }
            )

            Spacer(modifier = Modifier.height(12.dp))

            // 2. Clock Color Picker + Hex Input
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    "Clock Color",
                    style = MaterialTheme.typography.labelMedium,
                    fontWeight = FontWeight.Medium
                )
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        if (customColorEnabled) "Custom" else "Stock",
                        fontSize = 12.sp,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    Spacer(modifier = Modifier.width(6.dp))
                    Switch(
                        checked = customColorEnabled,
                        onCheckedChange = { customColorEnabled = it }
                    )
                }
            }

            if (customColorEnabled) {
                Spacer(modifier = Modifier.height(8.dp))
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    quickSwatches.forEach { swatchArgb ->
                        val isMatch = BandMeTileCustom.argbToRgb565(swatchArgb) == currentRgb565
                        Box(
                            modifier = Modifier
                                .size(26.dp)
                                .clip(CircleShape)
                                .background(Color(swatchArgb))
                                .border(
                                    width = if (isMatch) 2.5.dp else 1.dp,
                                    color = if (isMatch) MaterialTheme.colorScheme.primary else Color.Gray,
                                    shape = CircleShape
                                )
                                .clickable {
                                    red = ((swatchArgb shr 16) and 0xFF).toFloat()
                                    green = ((swatchArgb shr 8) and 0xFF).toFloat()
                                    blue = (swatchArgb and 0xFF).toFloat()
                                    hexInput = BandMeTileCustom.formatHexColor(swatchArgb)
                                    hexError = false
                                }
                        )
                    }
                }

                Spacer(modifier = Modifier.height(10.dp))

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    Box(
                        modifier = Modifier
                            .size(36.dp)
                            .clip(RoundedCornerShape(8.dp))
                            .background(currentColor)
                            .border(1.dp, MaterialTheme.colorScheme.outline, RoundedCornerShape(8.dp))
                    )
                    OutlinedTextField(
                        value = hexInput,
                        onValueChange = { text ->
                            hexInput = text.uppercase().take(7)
                            val parsed = BandMeTileCustom.parseHexColor(hexInput)
                            if (parsed != null) {
                                red = ((parsed shr 16) and 0xFF).toFloat()
                                green = ((parsed shr 8) and 0xFF).toFloat()
                                blue = (parsed and 0xFF).toFloat()
                                hexError = false
                            } else {
                                hexError = true
                            }
                        },
                        label = { Text("Hex (#RRGGBB)", fontSize = 11.sp) },
                        isError = hexError,
                        singleLine = true,
                        modifier = Modifier.weight(1f)
                    )
                    Text(
                        "0x%04X".format(currentRgb565),
                        fontSize = 11.sp,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }

                Spacer(modifier = Modifier.height(6.dp))
                Slider(
                    value = red,
                    onValueChange = {
                        red = it
                        val c = (0xFF shl 24) or (it.roundToInt() shl 16) or (green.roundToInt() shl 8) or blue.roundToInt()
                        hexInput = BandMeTileCustom.formatHexColor(c)
                        hexError = false
                    },
                    valueRange = 0f..255f,
                    colors = SliderDefaults.colors(thumbColor = Color.Red, activeTrackColor = Color.Red)
                )
                Slider(
                    value = green,
                    onValueChange = {
                        green = it
                        val c = (0xFF shl 24) or (red.roundToInt() shl 16) or (it.roundToInt() shl 8) or blue.roundToInt()
                        hexInput = BandMeTileCustom.formatHexColor(c)
                        hexError = false
                    },
                    valueRange = 0f..255f,
                    colors = SliderDefaults.colors(thumbColor = Color(0xFF00C853), activeTrackColor = Color(0xFF00C853))
                )
                Slider(
                    value = blue,
                    onValueChange = {
                        blue = it
                        val c = (0xFF shl 24) or (red.roundToInt() shl 16) or (green.roundToInt() shl 8) or it.roundToInt()
                        hexInput = BandMeTileCustom.formatHexColor(c)
                        hexError = false
                    },
                    valueRange = 0f..255f,
                    colors = SliderDefaults.colors(thumbColor = Color(0xFF2979FF), activeTrackColor = Color(0xFF2979FF))
                )
            }

            Spacer(modifier = Modifier.height(10.dp))

            // 3. Apply & Reset buttons
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                OutlinedButton(
                    onClick = {
                        viewModel.resetCustomMeTileConfig()
                    },
                    enabled = isConnected && !isApplying,
                    modifier = Modifier.weight(1f),
                    shape = RoundedCornerShape(8.dp)
                ) {
                    Text("Reset Stock", fontSize = 12.sp)
                }

                Button(
                    onClick = {
                        viewModel.applyCustomMeTileConfig(preview)
                    },
                    enabled = isConnected && !isApplying && !hexError,
                    modifier = Modifier.weight(1f),
                    shape = RoundedCornerShape(8.dp)
                ) {
                    if (isApplying) {
                        CircularProgressIndicator(
                            modifier = Modifier.size(14.dp),
                            strokeWidth = 2.dp,
                            color = Color.White
                        )
                        Spacer(modifier = Modifier.width(6.dp))
                        Text("Working…", fontSize = 12.sp)
                    } else {
                        Text("Apply to Band", fontSize = 12.sp)
                    }
                }
            }
        }
    }
}

@Composable
private fun PositionControls(
    label: String,
    position: MeTileLayout.Placement,
    enabled: Boolean,
    move: (Int, Int) -> Unit
) {
    Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
        Text(label, style = MaterialTheme.typography.labelMedium, modifier = Modifier.weight(1f))
        for (horizontal in listOf(true, false)) {
            fun nudge(delta: Int) {
                if (horizontal) move(position.x + delta, position.y)
                else move(position.x, position.y + delta)
            }
            TextButton(onClick = { nudge(-1) }, enabled = enabled,
                modifier = Modifier.width(36.dp), contentPadding = PaddingValues(0.dp)) { Text("−") }
            Text(if (horizontal) "X ${position.x}" else "Y ${position.y}", style = MaterialTheme.typography.labelMedium)
            TextButton(onClick = { nudge(1) }, enabled = enabled,
                modifier = Modifier.width(36.dp), contentPadding = PaddingValues(0.dp)) { Text("+") }
        }
    }
}
