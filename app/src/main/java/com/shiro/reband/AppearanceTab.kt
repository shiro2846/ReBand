@file:Suppress("FunctionName")

package com.shiro.reband

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.shiro.reband.ui.theme.*

// Curated Microsoft Band Theme Preset Model
data class BandThemePreset(
    val name: String,
    val colors: ThemeColors,
    val description: String = "",
    val bandClass: BandClass? = null
) {
    val highlightColor: Color
        get() = Color(colors.highlight or 0xFF000000.toInt())
    val baseColor: Color
        get() = Color(colors.base or 0xFF000000.toInt())
    val lowlightColor: Color
        get() = Color(colors.lowlight or 0xFF000000.toInt())
    val secondaryTextColor: Color
        get() = Color(colors.secondaryText or 0xFF000000.toInt())
    val isOledDark: Boolean
        get() = (colors.base and 0xFFFFFF) <= 0x151515
}

// 18 Official Microsoft Band 2 (Envoy) Neon Themes - extracted from Microsoft.Health.App.Core.dll
val OfficialBand2NeonThemes = listOf(
    BandThemePreset("Cargo", ThemeColors(0x7842CF, 0xA869F9, 0x6638B0, 0x904BF2, 0x8A5FCE, 0x432474), "Signature Purple", BandClass.ENVOY),
    BandThemePreset("Electric", ThemeColors(0x00B9F2, 0x5AE0FF, 0x009DCE, 0x009DCE, 0x0DD1FF, 0x004A64), "Electric Cyan", BandClass.ENVOY),
    BandThemePreset("Cyber", ThemeColors(0x39BF6F, 0x1CF77F, 0x31A35E, 0x19CE78, 0x37E27C, 0x186637), "Cyber Green", BandClass.ENVOY),
    BandThemePreset("Tang", ThemeColors(0xF16422, 0xFF6C45, 0xD65421, 0xCC4B19, 0xED763B, 0x873312), "Tang Orange", BandClass.ENVOY),
    BandThemePreset("Tangerine", ThemeColors(0xF79B16, 0xFFBC00, 0xED8E1D, 0xEA9823, 0xF8A52E, 0xAD691F), "Tangerine Gold", BandClass.ENVOY),
    BandThemePreset("Coral", ThemeColors(0xE74856, 0xFF5252, 0xC53D49, 0xE74856, 0xFF5267, 0x993344), "Coral Red", BandClass.ENVOY),
    BandThemePreset("Berry", ThemeColors(0x771E7C, 0xE845FF, 0x5B1860, 0xAE3CC6, 0x8B2593, 0x771E7C), "Berry Magenta", BandClass.ENVOY),
    BandThemePreset("Lime", ThemeColors(0xA3CE19, 0xB8FF1D, 0x99B71C, 0x8AAC0D, 0xBFE51F, 0x54680A), "Neon Lime", BandClass.ENVOY),
    BandThemePreset("Kale", ThemeColors(0x037C7C, 0x48FFDC, 0x057070, 0x0DBAB1, 0x1D8989, 0x036861), "Kale Teal", BandClass.ENVOY),
    BandThemePreset("KoolAid", ThemeColors(0xD10D7D, 0xFF43B6, 0xB20B6A, 0xD61D91, 0xD83190, 0x891054), "KoolAid Pink", BandClass.ENVOY),
    BandThemePreset("Skyline", ThemeColors(0x005776, 0x09B9D6, 0x004A64, 0x0498BA, 0x1A6884, 0x005776), "Skyline Blue", BandClass.ENVOY),
    BandThemePreset("Storm", ThemeColors(0x151515, 0x5AE0FF, 0x111111, 0x009DCE, 0x252525, 0x004A64), "OLED Storm", BandClass.ENVOY),
    BandThemePreset("DJ", ThemeColors(0x151515, 0x1CF77F, 0x111111, 0x19CE78, 0x252525, 0x186637), "OLED DJ Green", BandClass.ENVOY),
    BandThemePreset("Pizza", ThemeColors(0x151515, 0xFF5252, 0x111111, 0xE74856, 0x252525, 0x993344), "OLED Pizza Red", BandClass.ENVOY),
    BandThemePreset("California", ThemeColors(0x151515, 0xB8FF1D, 0x111111, 0xBAAC0D, 0x252525, 0x54680A), "OLED California", BandClass.ENVOY),
    BandThemePreset("KillaBee", ThemeColors(0x151515, 0xFFBC00, 0x111111, 0xEA9823, 0x252525, 0xAD691F), "OLED KillaBee", BandClass.ENVOY),
    BandThemePreset("Lasertag", ThemeColors(0x151515, 0xFF43B6, 0x111111, 0xD61D91, 0x252525, 0x891054), "OLED Lasertag", BandClass.ENVOY),
    BandThemePreset("Tuxedo", ThemeColors(0x151515, 0xF2F2F2, 0x111111, 0x7A7C7C, 0x252525, 0x333333), "OLED Tuxedo", BandClass.ENVOY)
)

// 13 Official Microsoft Band 1 (Cargo) Themes - extracted from Microsoft.Health.App.Core.dll
val OfficialBand1ClassicThemes = listOf(
    BandThemePreset("Violet", ThemeColors(0x7842CF, 0x8B61F2, 0x693FBC, 0xA7A7AA, 0x885AF9, 0x482D8C), "Classic Violet", BandClass.CARGO),
    BandThemePreset("Coral", ThemeColors(0xD94C66, 0xEA5475, 0xC64763, 0x959B9D, 0xF74D7A, 0x993344), "Classic Coral", BandClass.CARGO),
    BandThemePreset("Cyber", ThemeColors(0x39BF6F, 0x41CE7A, 0x35AA65, 0x989996, 0x37E27C, 0x31774F), "Classic Cyber", BandClass.CARGO),
    BandThemePreset("Joule", ThemeColors(0xFFAF00, 0xFFAF00, 0xF99A03, 0x9B9A98, 0xFFBC00, 0xA36800), "Classic Joule", BandClass.CARGO),
    BandThemePreset("Orchid", ThemeColors(0x9787AF, 0xAC9FC1, 0x7E768E, 0x969699, 0xB7A5D3, 0x686172), "Classic Orchid", BandClass.CARGO),
    BandThemePreset("Electric", ThemeColors(0x00B9F2, 0x5AE0FF, 0x00B2DB, 0x9E9B9D, 0x0DD1FF, 0x036A75), "Classic Electric", BandClass.CARGO),
    BandThemePreset("Flame", ThemeColors(0xF0530E, 0xFC663D, 0xDD440E, 0x9E9B9D, 0xFF6F48, 0x7F1F1B), "Classic Flame", BandClass.CARGO),
    BandThemePreset("Fuchsia", ThemeColors(0xD936D9, 0xF42EFF, 0xC234C6, 0x9E9B9D, 0xF04BF9, 0x7B0F84), "Classic Fuchsia", BandClass.CARGO),
    BandThemePreset("Lime", ThemeColors(0x99C814, 0xB1DB16, 0x79A82F, 0x9E9B9D, 0x97DB40, 0x51631A), "Classic Lime", BandClass.CARGO),
    BandThemePreset("Storm", ThemeColors(0x151515, 0x3BDAFF, 0x111111, 0x7A7C7C, 0x303030, 0x0086A5), "Classic Storm", BandClass.CARGO),
    BandThemePreset("Tuxedo", ThemeColors(0x151515, 0xB7B7B7, 0x111111, 0x7A7C7C, 0x303030, 0x454545), "Classic Tuxedo", BandClass.CARGO),
    BandThemePreset("Penguin", ThemeColors(0x151515, 0xFFAF00, 0x111111, 0x7A7C7C, 0x303030, 0xA36800), "Classic Penguin", BandClass.CARGO),
    BandThemePreset("Cornflower", ThemeColors(0x3366CC, 0x3A78DD, 0x3165BA, 0xA7A8AA, 0x3A78DD, 0x18467C), "Classic Cornflower", BandClass.CARGO)
)

fun createThemeForAccent(accent: Color): ThemeColors {
    val r = (accent.red * 255).toInt().coerceIn(0, 255)
    val g = (accent.green * 255).toInt().coerceIn(0, 255)
    val b = (accent.blue * 255).toInt().coerceIn(0, 255)
    val rgb = ((r shl 16) or (g shl 8) or b) and 0x00FFFFFF

    // Derive harmonized colors using Band AMOLED-tuned scaling (all clean 24-bit RGB)
    val base = ((r * 6 / 10 shl 16) or (g * 6 / 10 shl 8) or (b * 6 / 10)) and 0x00FFFFFF
    val lowlight = ((r * 5 / 10 shl 16) or (g * 5 / 10 shl 8) or (b * 5 / 10)) and 0x00FFFFFF
    val secText = ((minOf(255, (r * 7 / 10) + 40) shl 16) or
            (minOf(255, (g * 7 / 10) + 40) shl 8) or
            minOf(255, (b * 7 / 10) + 40)) and 0x00FFFFFF
    val highContrast = ((minOf(255, (r * 12 / 10)) shl 16) or
            (minOf(255, (g * 12 / 10)) shl 8) or
            minOf(255, (b * 12 / 10))) and 0x00FFFFFF
    val muted = ((r * 3 / 10 shl 16) or (g * 3 / 10 shl 8) or (b * 3 / 10)) and 0x00FFFFFF

    return ThemeColors(
        base = base,
        highlight = rgb,
        lowlight = lowlight,
        secondaryText = secText,
        highContrast = highContrast,
        muted = muted
    )
}

@Composable
fun AppearanceTab(viewModel: BandViewModel) {
    val context = LocalContext.current
    val isConnected by viewModel.isConnected.collectAsState()
    val wallpaperBitmap by viewModel.wallpaperBitmap.collectAsState()
    val isFlashingWallpaper by viewModel.isFlashingWallpaper.collectAsState()
    val isFlashingTheme by viewModel.isFlashingTheme.collectAsState()
    val showCropDialog by viewModel.showCropDialog.collectAsState()
    val pendingCropBitmap by viewModel.pendingCropBitmap.collectAsState()
    val bandClass by viewModel.bandClass.collectAsState()
    val userSettings by viewModel.userSettings.collectAsState()
    val deviceInfo by viewModel.deviceInfo.collectAsState()
    // A recreated Activity can bind after the service has already delivered onDeviceInfo.
    val firmware = deviceInfo?.firmwareVersion?.takeIf { it.isNotBlank() }
        ?: if (isConnected) viewModel.getBleService()?.getBleClient()?.firmwareVersion else null
    val supportsCustomMeTile = remember(firmware, bandClass) {
        bandClass != BandClass.CARGO && BandMeTileCustom.supportsCustomMeTile(firmware)
    }
    val supportsAnimatedMeTile = remember(firmware, bandClass) {
        bandClass != BandClass.CARGO && BandMeTileCustom.supportsAnimatedMeTile(firmware)
    }

    val bandConfig by viewModel.customMeTileConfig.collectAsState()
    val meTileReady by viewModel.meTileReady.collectAsState()
    val address by viewModel.currentDeviceAddress.collectAsState()
    LaunchedEffect(isConnected, address, firmware, meTileReady) {
        if (isConnected && supportsCustomMeTile && meTileReady) viewModel.refreshCustomMeTileConfig()
    }

    var selectedSubTab by remember { mutableIntStateOf(0) }
    val availableThemes = remember(bandClass) {
        if (bandClass == BandClass.CARGO) OfficialBand1ClassicThemes else OfficialBand2NeonThemes
    }
    var selectedTheme by remember(bandClass) { mutableStateOf(availableThemes.first()) }

    val animation by viewModel.animationDraft.collectAsState()
    val animBusy by viewModel.isUploadingAnimWallpaper.collectAsState()
    val animStatus by viewModel.animUploadStatus.collectAsState()
    val photoPickerLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.PickVisualMedia()
    ) { uri ->
        if (uri != null) viewModel.chooseWallpaper(uri, firmware)
    }

    // Interactive Crop Dialog
    if (showCropDialog && pendingCropBitmap != null) {
        MeTileCropDialog(
            sourceBitmap = pendingCropBitmap!!,
            bandClass = bandClass,
            onCropApplied = { cropped -> viewModel.applyCrop(cropped) },
            onDismiss = { viewModel.cancelCrop() }
        )
    }

    // Live Band Me Tile preview clock (ticks once per minute, respects 12h/24h setting)
    var previewNow by remember { mutableStateOf(java.time.ZonedDateTime.now()) }
    LaunchedEffect(Unit) {
        while (true) {
            previewNow = java.time.ZonedDateTime.now()
            val delayMs = ((60 - previewNow.second).coerceAtLeast(1)) * 1000L
            kotlinx.coroutines.delay(delayMs)
        }
    }
    val previewTimeText = remember(previewNow, userSettings.use24HourClock) {
        val pattern = if (userSettings.use24HourClock) "HH:mm" else "h:mm a"
        previewNow.format(java.time.format.DateTimeFormatter.ofPattern(pattern, java.util.Locale.US))
    }
    val previewWeekdayText = remember(previewNow) {
        previewNow.format(java.time.format.DateTimeFormatter.ofPattern("EEE", java.util.Locale.getDefault()))
    }
    val previewDayText = remember(previewNow) {
        previewNow.format(java.time.format.DateTimeFormatter.ofPattern("d", java.util.Locale.US))
    }

    animation?.let { clip ->
        MeTileCropDialog(
            sourceBitmap = clip.frames.first(),
            animation = clip,
            onCropApplied = { viewModel.applyCrop(it) },
            onDismiss = { viewModel.dismissAnimation() },
            onAnimationApplied = { crop, ticks -> viewModel.applyAnimation(clip, crop, ticks) },
            canUpload = isConnected && !isFlashingWallpaper && supportsAnimatedMeTile,
            busy = animBusy,
            status = if (isConnected) animStatus else "Reconnect the Band to apply.",
            overlay = { MeTileFace(bandConfig, previewTimeText, previewWeekdayText, previewDayText, Modifier.fillMaxSize()) }
        )
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(Color.Transparent)
    ) {
        // ─── MICROSOFT FLUENT PIVOT SELECTOR (Matches SleepTab Night/Week) ───
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 2.dp),
            horizontalArrangement = Arrangement.spacedBy(20.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            FluentPivotTab("Wallpaper & color", selected = selectedSubTab == 0) { selectedSubTab = 0 }
            FluentPivotTab("Apps & tiles", selected = selectedSubTab == 1) { selectedSubTab = 1 }
        }

        if (selectedSubTab == 0) {
            // ─── ME-TILE & THEME CUSTOMIZER ────────────────────────────────────
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .verticalScroll(rememberScrollState())
                    .padding(start = 16.dp, end = 16.dp, top = 10.dp, bottom = 124.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                // 1. Curved Band 2 Display Mockup Preview
                FluentCard(
                    modifier = Modifier.fillMaxWidth(),
                    shape = RoundedCornerShape(12.dp)
                ) {
                    Column(
                        modifier = Modifier.padding(16.dp),
                        horizontalAlignment = Alignment.CenterHorizontally
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text(
                                text = "Me Tile preview",
                                style = MaterialTheme.typography.titleSmall,
                                fontWeight = FontWeight.SemiBold,
                                color = EnvoyTextPrimary
                            )
                            val modelPreviewLabel = if (bandClass == BandClass.CARGO) "Band 1 · 310×102" else "Band 2 · 310×128"
                            FluentStatusBadge(text = modelPreviewLabel, accent = EnvoyPrimaryLight)
                        }

                        Spacer(modifier = Modifier.height(14.dp))

                        // IRL-accurate Microsoft Band Hardware Bezel + Me Tile AMOLED Screen
                        val screenRatio = if (bandClass == BandClass.CARGO) 310f / 102f else 310f / 128f
                        val bezelCorner = if (bandClass == BandClass.CARGO) 6.dp else 10.dp

                        Box(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(bezelCorner))
                                .background(Color(0xFF13151A))
                                .border(1.dp, Color(0xFF343A46), RoundedCornerShape(bezelCorner))
                                .padding(horizontal = 6.dp, vertical = 5.dp)
                        ) {
                            BoxWithConstraints(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .aspectRatio(screenRatio)
                                    .clip(RoundedCornerShape(2.dp))
                                    .background(Color.Black)
                            ) {
                                val tileWidth = maxWidth
                                val tileHeight = maxHeight
                                val bmp = wallpaperBitmap

                                if (bmp != null) {
                                    Image(
                                        bitmap = bmp.asImageBitmap(),
                                        contentDescription = "Wallpaper",
                                        modifier = Modifier.fillMaxSize(),
                                        contentScale = ContentScale.FillBounds
                                    )
                                } else {
                                    // Authentic Microsoft Band layered chevron wallpaper in selected theme colors
                                    val base = selectedTheme.baseColor
                                    val low = selectedTheme.lowlightColor
                                    val high = Color(selectedTheme.colors.highContrast or 0xFF000000.toInt())
                                    val hi = selectedTheme.highlightColor
                                    val muted = Color(selectedTheme.colors.muted or 0xFF000000.toInt())
                                    val isDark = selectedTheme.isOledDark

                                    Canvas(modifier = Modifier.fillMaxSize()) {
                                        val w = size.width
                                        val h = size.height
                                        val midY = h * 0.50f
                                        val slant = h * 0.38f

                                        val bandColors = if (isDark) {
                                            listOf(
                                                Color(0xFF0E0E10),
                                                Color(0xFF161619),
                                                Color(0xFF1E1E22),
                                                lerp(Color(0xFF232328), muted, 0.35f),
                                                lerp(Color(0xFF2A2A30), hi, 0.20f),
                                                lerp(Color(0xFF303038), hi, 0.34f)
                                            )
                                        } else {
                                            listOf(
                                                lerp(low, muted, 0.25f),
                                                base,
                                                lerp(base, high, 0.35f),
                                                lerp(base, high, 0.65f),
                                                high,
                                                lerp(high, hi, 0.55f)
                                            )
                                        }

                                        // Base fill (leftmost band)
                                        drawRect(color = bandColors[0])

                                        // Progressive left-pointing '<' chevron layers sweeping left -> right
                                        val cutFractions = floatArrayOf(0.24f, 0.48f, 0.63f, 0.78f, 0.94f)
                                        cutFractions.forEachIndexed { idx, frac ->
                                            val xEdge = w * frac
                                            val path = Path().apply {
                                                moveTo(xEdge, 0f)
                                                lineTo(w, 0f)
                                                lineTo(w, h)
                                                lineTo(xEdge, h)
                                                lineTo(xEdge - slant, midY)
                                                close()
                                            }
                                            drawPath(path = path, color = bandColors[idx + 1])
                                        }

                                        // Subtle lower-right geometric highlight facet like Band's default chevron artwork
                                        val facetPath = Path().apply {
                                            moveTo(w, h * 0.44f)
                                            lineTo(w, h)
                                            lineTo(w * 0.87f, h)
                                            close()
                                        }
                                        drawPath(
                                            path = facetPath,
                                            color = if (isDark) hi.copy(alpha = 0.14f) else Color.Black.copy(alpha = 0.10f)
                                        )
                                    }
                                }

                                if (supportsCustomMeTile || (deviceInfo == null && bandConfig.active)) {
                                    MeTileFace(bandConfig, previewTimeText, previewWeekdayText, previewDayText,
                                        Modifier.fillMaxSize())
                                } else {
                                    // IRL Microsoft Band Me Tile Clock & Stacked Date (bottom-left)
                                    val clockFontSp = (tileHeight.value * 0.43f).coerceIn(22f, 52f).sp
                                    val dateFontSp = (tileHeight.value * 0.205f).coerceIn(11f, 24f).sp
                                    val textShadow = if (bmp != null) {
                                        androidx.compose.ui.graphics.Shadow(
                                            color = Color.Black.copy(alpha = 0.70f),
                                            offset = Offset(1.5f, 1.5f),
                                            blurRadius = 4f
                                        )
                                    } else {
                                        androidx.compose.ui.graphics.Shadow(
                                            color = Color.Black.copy(alpha = 0.22f),
                                            offset = Offset(0.5f, 1f),
                                            blurRadius = 2f
                                        )
                                    }

                                    Row(
                                        modifier = Modifier
                                            .align(Alignment.BottomStart)
                                            .padding(
                                                start = tileWidth * 0.065f,
                                                bottom = tileHeight * 0.085f,
                                                end = tileWidth * 0.04f
                                            ),
                                        verticalAlignment = Alignment.Bottom
                                    ) {
                                        Text(
                                            text = previewTimeText,
                                            color = Color.White,
                                            maxLines = 1,
                                            style = TextStyle(
                                                fontSize = clockFontSp,
                                                lineHeight = clockFontSp,
                                                fontWeight = FontWeight.Light,
                                                letterSpacing = (-0.5).sp,
                                                shadow = textShadow
                                            )
                                        )
                                        Spacer(modifier = Modifier.width(tileWidth * 0.055f))
                                        Column(
                                            modifier = Modifier.padding(bottom = tileHeight * 0.03f),
                                            verticalArrangement = Arrangement.spacedBy(tileHeight * 0.03f)
                                        ) {
                                            Text(
                                                text = previewWeekdayText,
                                                color = Color.White,
                                                maxLines = 1,
                                                style = TextStyle(
                                                    fontSize = dateFontSp,
                                                    lineHeight = dateFontSp,
                                                    fontWeight = FontWeight.Light,
                                                    shadow = textShadow
                                                )
                                            )
                                            Text(
                                                text = previewDayText,
                                                color = Color.White,
                                                maxLines = 1,
                                                style = TextStyle(
                                                    fontSize = dateFontSp,
                                                    lineHeight = dateFontSp,
                                                    fontWeight = FontWeight.Light,
                                                    shadow = textShadow
                                                )
                                            )
                                        }
                                    }
                                }
                            }
                        }

                        Spacer(modifier = Modifier.height(10.dp))

                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text(
                                text = wallpaperBitmap?.let { "Wallpaper preview · ${it.width}×${it.height}" } ?: "Wallpaper preview",
                                style = MaterialTheme.typography.bodySmall,
                                color = if (wallpaperBitmap != null) EnvoyConnected else EnvoyTextSecondary
                            )
                            if (wallpaperBitmap != null && pendingCropBitmap != null) {
                                TextButton(
                                    onClick = {
                                        pendingCropBitmap?.let { viewModel.prepareCrop(it) }
                                    },
                                    contentPadding = PaddingValues(horizontal = 8.dp, vertical = 2.dp)
                                ) {
                                    Icon(FluentIcons.Crop, contentDescription = null, modifier = Modifier.size(14.dp))
                                    Spacer(modifier = Modifier.width(4.dp))
                                    Text("Adjust Crop", fontSize = 12.sp)
                                }
                            }
                        }
                    }
                }

                // 2. Wallpaper Selection & Upload
                FluentCard(
                    modifier = Modifier.fillMaxWidth(),
                    shape = RoundedCornerShape(12.dp)
                ) {
                    Column(modifier = Modifier.padding(16.dp)) {
                        Text(
                            text = "Wallpaper",
                            style = MaterialTheme.typography.titleSmall,
                            fontWeight = FontWeight.SemiBold,
                            color = EnvoyTextPrimary
                        )
                        val targetModelName = if (bandClass == BandClass.CARGO) "Band 1" else "Band 2"
                        Text(
                            text = "Upload a photo or choose a preset lock screen background for your $targetModelName",
                            style = MaterialTheme.typography.bodySmall,
                            color = EnvoyTextSecondary
                        )

                        Spacer(modifier = Modifier.height(12.dp))

                        // Sample Presets
                        Text(
                            text = "Sample presets",
                            style = MaterialTheme.typography.labelSmall,
                            color = EnvoyTextSecondary,
                            fontWeight = FontWeight.SemiBold
                        )
                        Spacer(modifier = Modifier.height(6.dp))
                        LazyRow(
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            val presetNames = listOf("Soft Waves", "City Lights", "Neon Shapes", "Cozy Cat")
                            val presetAuthors = listOf("Mahmoud Ramadan", "Mack Kamp", "Oleg Gamulinskii", "Fatih Turan")
                            val presetResIds = listOf(
                                R.drawable.wallpaper_preset_1,
                                R.drawable.wallpaper_preset_2,
                                R.drawable.wallpaper_preset_3,
                                R.drawable.wallpaper_preset_4
                            )
                            items(4) { index ->
                                Surface(
                                    shape = RoundedCornerShape(8.dp),
                                    color = EnvoySurfaceElevated,
                                    border = androidx.compose.foundation.BorderStroke(1.dp, EnvoyBorderSubtle),
                                    modifier = Modifier
                                        .width(118.dp)
                                        .clickable {
                                            val bmp = BandMeTile.createSampleWallpaper(context, index)
                                            viewModel.prepareCrop(bmp)
                                        }
                                ) {
                                    Column(
                                        modifier = Modifier.padding(6.dp),
                                        horizontalAlignment = Alignment.CenterHorizontally
                                    ) {
                                        Image(
                                            painter = androidx.compose.ui.res.painterResource(id = presetResIds[index]),
                                            contentDescription = presetNames[index],
                                            contentScale = ContentScale.Crop,
                                            modifier = Modifier
                                                .fillMaxWidth()
                                                .height(48.dp)
                                                .clip(RoundedCornerShape(6.dp))
                                        )
                                        Spacer(modifier = Modifier.height(4.dp))
                                        Text(
                                            text = presetNames[index],
                                            style = MaterialTheme.typography.labelSmall,
                                            fontSize = 11.sp,
                                            fontWeight = FontWeight.SemiBold,
                                            color = EnvoyTextPrimary,
                                            maxLines = 1
                                        )
                                        Text(
                                            text = presetAuthors[index],
                                            style = MaterialTheme.typography.labelSmall,
                                            fontSize = 9.sp,
                                            color = EnvoyTextSecondary,
                                            maxLines = 1
                                        )
                                    }
                                }
                            }
                        }

                        Spacer(modifier = Modifier.height(14.dp))

                        // Both still and animated images enter the same crop workflow.
                        if (supportsAnimatedMeTile) {
                            Text("Choose a photo, GIF or animated WebP. Preview and crop before applying.",
                                style = MaterialTheme.typography.bodySmall, color = EnvoyTextSecondary)
                            Spacer(Modifier.height(8.dp))
                        }
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            OutlinedButton(
                                onClick = {
                                    photoPickerLauncher.launch(
                                        PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly)
                                    )
                                },
                                enabled = !animBusy && !isFlashingWallpaper,
                                modifier = Modifier.weight(1f),
                                shape = RoundedCornerShape(8.dp)
                            ) {
                                Icon(FluentIcons.AddPhotoAlternate, contentDescription = null, modifier = Modifier.size(16.dp))
                                Spacer(modifier = Modifier.width(4.dp))
                                Text(if (supportsAnimatedMeTile) "Choose image" else "Choose Photo", maxLines = 1, fontSize = 12.sp)
                            }

                            Button(
                                onClick = {
                                    wallpaperBitmap?.let { viewModel.setMeTileImage(it) }
                                },
                                enabled = wallpaperBitmap != null && !isFlashingWallpaper && !animBusy && isConnected,
                                modifier = Modifier.weight(1f),
                                shape = RoundedCornerShape(8.dp)
                            ) {
                                if (isFlashingWallpaper) {
                                    CircularProgressIndicator(
                                        modifier = Modifier.size(14.dp),
                                        strokeWidth = 2.dp,
                                        color = Color.White
                                    )
                                    Spacer(modifier = Modifier.width(4.dp))
                                    Text("Flashing...", fontSize = 12.sp)
                                } else {
                                    Icon(FluentIcons.CloudUpload, contentDescription = null, modifier = Modifier.size(16.dp))
                                    Spacer(modifier = Modifier.width(4.dp))
                                    Text("Apply wallpaper", fontSize = 12.sp)
                                }
                            }
                        }

                        if (animStatus.isNotEmpty()) {
                            Spacer(Modifier.height(8.dp))
                            Text(animStatus, style = MaterialTheme.typography.bodySmall)
                        }
                        if (supportsAnimatedMeTile) {
                            TextButton(onClick = { viewModel.stopAnimatedMeTile() },
                                enabled = isConnected && !animBusy && !isFlashingWallpaper,
                                modifier = Modifier.fillMaxWidth()) { Text("Stop animation") }
                        }
                        if (!isConnected) {
                            Spacer(modifier = Modifier.height(6.dp))
                            Text(
                                text = "Connect your Band to apply wallpaper changes.",
                                style = MaterialTheme.typography.labelSmall,
                                color = EnvoyTextMuted
                            )
                        }
                        if (wallpaperBitmap != null) {
                            Spacer(modifier = Modifier.height(8.dp))
                            TextButton(
                                onClick = {
                                    viewModel.clearMeTileImage()
                                },
                                enabled = !isFlashingWallpaper && !animBusy && isConnected,
                                modifier = Modifier.fillMaxWidth()
                            ) {
                                Icon(Icons.Default.Clear, contentDescription = null, modifier = Modifier.size(14.dp), tint = Color(0xFFE74856))
                                Spacer(modifier = Modifier.width(4.dp))
                                Text("Clear Wallpaper (Revert to Theme)", color = Color(0xFFE74856), fontSize = 12.sp)
                            }
                        }
                    }
                }

                // 2b. Custom Me Tile (ONLY visible on custom firmware >= 2.0.5202.2)
                if (supportsCustomMeTile && meTileReady) {
                    MeTileCustomizerCard(
                        viewModel = viewModel,
                        wallpaperBitmap = wallpaperBitmap,
                        time = previewTimeText,
                        weekday = previewWeekdayText,
                        day = previewDayText,
                        firmware = firmware,
                        isConnected = isConnected
                    )
                }

                // 3. Band Theme & Accent Colors (Official Microsoft Health Palettes)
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
                            Column {
                                Text(
                                    text = "Band theme",
                                    style = MaterialTheme.typography.titleSmall,
                                    fontWeight = FontWeight.SemiBold,
                                    color = EnvoyTextPrimary
                                )
                                Text(
                                    text = "${selectedTheme.name} • #${String.format("%06X", selectedTheme.colors.highlight and 0xFFFFFF)}",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = selectedTheme.highlightColor,
                                    fontWeight = FontWeight.SemiBold
                                )
                            }
                            Button(
                                onClick = {
                                    viewModel.setBandTheme(selectedTheme.colors)
                                },
                                enabled = !isFlashingTheme && isConnected,
                                shape = RoundedCornerShape(8.dp),
                                contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp)
                            ) {
                                if (isFlashingTheme) {
                                    CircularProgressIndicator(
                                        modifier = Modifier.size(12.dp),
                                        strokeWidth = 2.dp,
                                        color = Color.White
                                    )
                                    Spacer(modifier = Modifier.width(4.dp))
                                }
                                Text("Apply theme", fontSize = 12.sp)
                            }
                        }

                        Spacer(modifier = Modifier.height(4.dp))
                        Text(
                            text = "Microsoft Health theme palettes tuned for the Band ${if (bandClass == BandClass.CARGO) "1" else "2"} display",
                            style = MaterialTheme.typography.bodySmall,
                            color = EnvoyTextSecondary
                        )

                        Spacer(modifier = Modifier.height(12.dp))

                        // Scrollable Theme Swatches + Custom Accent Picker
                        var showCustomThemePicker by remember { mutableStateOf(false) }
                        var customThemeHex by remember {
                            mutableStateOf("#%06X".format(selectedTheme.colors.highlight and 0xFFFFFF))
                        }
                        var customThemeHexError by remember { mutableStateOf(false) }

                        LazyRow(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(10.dp)
                        ) {
                            items(availableThemes) { preset ->
                                val isSelected = selectedTheme.name == preset.name
                                Surface(
                                    shape = RoundedCornerShape(10.dp),
                                    color = if (isSelected) EnvoySurfaceElevated else Color.Transparent,
                                    border = androidx.compose.foundation.BorderStroke(
                                        width = if (isSelected) 2.dp else 1.dp,
                                        color = if (isSelected) preset.highlightColor else EnvoyBorderSubtle
                                    ),
                                    modifier = Modifier.clickable {
                                        selectedTheme = preset
                                        showCustomThemePicker = false
                                    }
                                ) {
                                    Column(
                                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 8.dp),
                                        horizontalAlignment = Alignment.CenterHorizontally
                                    ) {
                                        Box(
                                            modifier = Modifier
                                                .size(34.dp)
                                                .clip(CircleShape)
                                                .background(preset.baseColor)
                                                .border(2.dp, preset.highlightColor, CircleShape),
                                            contentAlignment = Alignment.Center
                                        ) {
                                            Box(
                                                modifier = Modifier
                                                    .size(14.dp)
                                                    .clip(CircleShape)
                                                    .background(preset.highlightColor)
                                            )
                                            if (isSelected) {
                                                Icon(
                                                    imageVector = FluentIcons.Check,
                                                    contentDescription = "Selected",
                                                    tint = if (preset.isOledDark) Color.White else Color.Black,
                                                    modifier = Modifier.size(14.dp)
                                                )
                                            }
                                        }
                                        Spacer(modifier = Modifier.height(6.dp))
                                        Text(
                                            text = preset.name,
                                            style = MaterialTheme.typography.labelSmall,
                                            fontSize = 11.sp,
                                            fontWeight = if (isSelected) FontWeight.Bold else FontWeight.Medium,
                                            color = if (isSelected) EnvoyTextPrimary else EnvoyTextSecondary
                                        )
                                    }
                                }
                            }
                            item {
                                val isCustomSelected = selectedTheme.name == "Custom"
                                Surface(
                                    shape = RoundedCornerShape(10.dp),
                                    color = if (isCustomSelected || showCustomThemePicker) EnvoySurfaceElevated else Color.Transparent,
                                    border = androidx.compose.foundation.BorderStroke(
                                        width = if (isCustomSelected || showCustomThemePicker) 2.dp else 1.dp,
                                        color = if (isCustomSelected) selectedTheme.highlightColor else EnvoyBorderSubtle
                                    ),
                                    modifier = Modifier.clickable { showCustomThemePicker = !showCustomThemePicker }
                                ) {
                                    Column(
                                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 8.dp),
                                        horizontalAlignment = Alignment.CenterHorizontally
                                    ) {
                                        Box(
                                            modifier = Modifier
                                                .size(34.dp)
                                                .clip(CircleShape)
                                                .background(
                                                    Brush.sweepGradient(
                                                        listOf(Color(0xFFFF5252), Color(0xFFFFBC00), Color(0xFF1CF77F), Color(0xFF00B9F2), Color(0xFFA869F9), Color(0xFFFF5252))
                                                    )
                                                )
                                                .border(2.dp, EnvoyBorderSubtle, CircleShape),
                                            contentAlignment = Alignment.Center
                                        ) {
                                            Icon(
                                                imageVector = FluentIcons.Palette,
                                                contentDescription = "Custom color",
                                                tint = Color.White,
                                                modifier = Modifier.size(16.dp)
                                            )
                                        }
                                        Spacer(modifier = Modifier.height(6.dp))
                                        Text(
                                            text = "Custom",
                                            style = MaterialTheme.typography.labelSmall,
                                            fontSize = 11.sp,
                                            fontWeight = if (isCustomSelected) FontWeight.Bold else FontWeight.Medium,
                                            color = if (isCustomSelected) EnvoyTextPrimary else EnvoyTextSecondary
                                        )
                                    }
                                }
                            }
                        }

                        if (showCustomThemePicker) {
                            Spacer(modifier = Modifier.height(12.dp))
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(10.dp)
                            ) {
                                Box(
                                    modifier = Modifier
                                        .size(36.dp)
                                        .clip(RoundedCornerShape(8.dp))
                                        .background(selectedTheme.highlightColor)
                                        .border(1.dp, EnvoyBorderSubtle, RoundedCornerShape(8.dp))
                                )
                                OutlinedTextField(
                                    value = customThemeHex,
                                    onValueChange = { raw ->
                                        val cleaned = raw.uppercase().take(7)
                                        customThemeHex = cleaned
                                        val parsed = BandMeTileCustom.parseHexColor(cleaned)
                                        if (parsed != null) {
                                            customThemeHexError = false
                                            selectedTheme = BandThemePreset(
                                                name = "Custom",
                                                colors = createThemeForAccent(Color(parsed)),
                                                description = "Custom Accent"
                                            )
                                        } else {
                                            customThemeHexError = true
                                        }
                                    },
                                    label = { Text("Accent Hex (#RRGGBB)", fontSize = 11.sp) },
                                    isError = customThemeHexError,
                                    singleLine = true,
                                    modifier = Modifier.weight(1f)
                                )
                            }
                        }

                        if (!isConnected) {
                            Spacer(modifier = Modifier.height(8.dp))
                            Text(
                                text = "Connect your Band to apply theme changes.",
                                style = MaterialTheme.typography.labelSmall,
                                color = EnvoyTextMuted
                            )
                        }
                    }
                }
            }
        } else {
            // ─── BAND APPS & TILES MANAGER (EMBEDDED TILESTAB) ─────────────────
            TilesTab(viewModel = viewModel)
        }
    }
}
