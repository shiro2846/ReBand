@file:Suppress("FunctionName")

package com.shiro.reband

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowLeft
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import kotlinx.coroutines.launch
import java.util.UUID

private val DEFAULT_BAND_ACCENT = Color(0xFFA869F9)
private val BAND_RAIL_COLOR = Color(0xFF4A4A4A)
private val BAND_SECONDARY_TEXT = Color(0xFFAAAAAA)

private data class BundledIconOption(
    val alias: String,
    val label: String,
    val drawableRes: Int
)

private val BUNDLED_WEB_TILE_ICONS = listOf(
    BundledIconOption("weather", "Weather", R.drawable.weatherclearday_envoy),
    BundledIconOption("mail", "Mail", R.drawable.mailtile_envoy),
    BundledIconOption("stocks", "Stocks", R.drawable.stockstile_envoy),
    BundledIconOption("twitter", "News / Social", R.drawable.twittertile_envoy),
    BundledIconOption("music", "Music", R.drawable.musictile_envoy),
    BundledIconOption("cortana", "Assistant", R.drawable.cortanatile_envoy),
    BundledIconOption("starbucks", "Coffee", R.drawable.starbuckstile_envoy)
)

private fun loadBundledIconPngBytes(context: Context, drawableRes: Int, size: Int = 48): ByteArray? {
    val opts = BitmapFactory.Options().apply { inScaled = false }
    val bmp = BitmapFactory.decodeResource(context.resources, drawableRes, opts) ?: return null
    return WebTileIconCodec.normalizeBitmapToPngBytes(bmp, targetSize = size)
}

private fun loadUriIconPngBytes(context: Context, uri: Uri, size: Int = 48): ByteArray? {
    val bmp = context.contentResolver.openInputStream(uri)?.use { stream ->
        BitmapFactory.decodeStream(stream)
    } ?: return null
    return WebTileIconCodec.normalizeBitmapToPngBytes(bmp, targetSize = size)
}

// ─── AUTHENTIC BAND 2 SCREEN PREVIEW CARD ───────────────────────────────────

@Composable
fun BandWebTilePreviewCard(
    layout: WebTileLayout,
    texts: Map<Int, String>,
    iconBitmaps: Map<Int, Bitmap?> = emptyMap(),
    accentColor: Color = DEFAULT_BAND_ACCENT,
    selectedElementId: Int? = null,
    onSelectElement: ((Int) -> Unit)? = null,
    compact: Boolean = false,
    modifier: Modifier = Modifier
) {
    val headerFontSize = if (compact) 11.sp else 17.sp
    val bodyFontSize = if (compact) 10.sp else 16.sp
    val secondaryFontSize = if (compact) 9.sp else 14.sp
    val metricFontSize = if (compact) 20.sp else 36.sp
    val smallIconDp = if (compact) 11.dp else 18.dp
    val largeIconDp = if (compact) 22.dp else 40.dp
    val railWidth = if (compact) 20.dp else 36.dp

    @Composable
    fun SlotBox(
        elementId: Int,
        slotModifier: Modifier = Modifier,
        content: @Composable BoxScope.() -> Unit
    ) {
        val isSelected = selectedElementId == elementId
        val interactive = onSelectElement != null
        val borderColor = when {
            isSelected -> accentColor
            interactive -> Color.White.copy(alpha = 0.28f)
            else -> Color.Transparent
        }
        val bgColor = when {
            isSelected -> accentColor.copy(alpha = 0.22f)
            interactive -> Color.White.copy(alpha = 0.09f)
            else -> Color.Transparent
        }
        Box(
            modifier = slotModifier
                .clip(RoundedCornerShape(3.dp))
                .background(bgColor)
                .then(
                    if (interactive) {
                        Modifier
                            .border(if (isSelected) 1.5.dp else 1.dp, borderColor, RoundedCornerShape(3.dp))
                            .clickable { onSelectElement?.invoke(elementId) }
                    } else {
                        Modifier
                    }
                )
                .padding(horizontal = if (interactive) 4.dp else 0.dp, vertical = if (interactive) 2.dp else 0.dp),
            content = content
        )
    }

    @Composable
    fun PreviewIcon(elementId: Int, size: androidx.compose.ui.unit.Dp, tint: Color) {
        val bmp = iconBitmaps[elementId]
        SlotBox(elementId = elementId) {
            if (bmp != null) {
                Image(
                    bitmap = bmp.asImageBitmap(),
                    contentDescription = null,
                    colorFilter = ColorFilter.tint(tint),
                    modifier = Modifier.size(size)
                )
            } else {
                Box(
                    modifier = Modifier
                        .size(size)
                        .background(Color(0xFFBDBDBD), RoundedCornerShape(2.dp))
                )
            }
        }
    }

    fun textFor(elementId: Int): String {
        val v = texts[elementId]
        if (!v.isNullOrBlank()) return v
        return layout.slotForElementId(elementId)?.placeholder.orEmpty()
    }

    Row(
        modifier = modifier
            .fillMaxWidth()
            .aspectRatio(2.55f)
            .clip(RoundedCornerShape(4.dp))
            .background(Color.Black)
    ) {
        // Left back-button rail (classic Microsoft Band UI)
        Box(
            modifier = Modifier
                .width(railWidth)
                .fillMaxHeight()
                .background(BAND_RAIL_COLOR),
            contentAlignment = Alignment.TopCenter
        ) {
            Box(
                modifier = Modifier
                    .padding(top = if (compact) 7.dp else 14.dp)
                    .size(if (compact) 12.dp else 22.dp)
                    .border(1.2.dp, Color.White, CircleShape),
                contentAlignment = Alignment.Center
            ) {
                Icon(
                    imageVector = Icons.AutoMirrored.Filled.ArrowBack,
                    contentDescription = null,
                    tint = Color.White,
                    modifier = Modifier.size(if (compact) 8.dp else 14.dp)
                )
            }
        }

        // Band AMOLED content area
        Box(
            modifier = Modifier
                .weight(1f)
                .fillMaxHeight()
                .padding(horizontal = if (compact) 6.dp else 12.dp, vertical = if (compact) 5.dp else 10.dp)
        ) {
            when (layout) {
                WebTileLayout.SCROLLING_TEXT -> {
                    Row(modifier = Modifier.fillMaxSize()) {
                        Box(
                            modifier = Modifier
                                .width(2.dp)
                                .fillMaxHeight(0.65f)
                                .background(accentColor)
                        )
                        Spacer(modifier = Modifier.width(if (compact) 4.dp else 8.dp))
                        Column(
                            modifier = Modifier.weight(1f),
                            verticalArrangement = Arrangement.spacedBy(if (compact) 1.dp else 3.dp)
                        ) {
                            SlotBox(1, Modifier.fillMaxWidth()) {
                                Text(
                                    text = textFor(1),
                                    color = accentColor,
                                    fontSize = headerFontSize,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                            }
                            SlotBox(2, Modifier.fillMaxWidth()) {
                                Text(
                                    text = textFor(2),
                                    color = Color.White,
                                    fontSize = bodyFontSize,
                                    lineHeight = bodyFontSize * 1.15f,
                                    maxLines = if (compact) 2 else 3,
                                    overflow = TextOverflow.Ellipsis
                                )
                            }
                            if (!compact || !texts[3].isNullOrBlank()) {
                                SlotBox(3, Modifier.fillMaxWidth()) {
                                    Text(
                                        text = textFor(3),
                                        color = BAND_SECONDARY_TEXT,
                                        fontSize = secondaryFontSize,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                }
                            }
                        }
                    }
                }

                WebTileLayout.NO_SCROLLING_TEXT -> {
                    Column(
                        modifier = Modifier.fillMaxSize(),
                        verticalArrangement = Arrangement.SpaceEvenly
                    ) {
                        SlotBox(1, Modifier.fillMaxWidth()) {
                            Text(
                                text = textFor(1),
                                color = accentColor,
                                fontSize = headerFontSize,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                        SlotBox(2, Modifier.fillMaxWidth()) {
                            Text(
                                text = textFor(2),
                                color = Color.White,
                                fontSize = bodyFontSize,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                        SlotBox(3, Modifier.fillMaxWidth()) {
                            Text(
                                text = textFor(3),
                                color = BAND_SECONDARY_TEXT,
                                fontSize = secondaryFontSize,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                    }
                }

                WebTileLayout.SINGLE_METRIC -> {
                    Column(
                        modifier = Modifier.fillMaxSize(),
                        verticalArrangement = Arrangement.SpaceBetween
                    ) {
                        SlotBox(1, Modifier.fillMaxWidth()) {
                            Text(
                                text = textFor(1),
                                color = accentColor,
                                fontSize = headerFontSize,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                        SlotBox(2, Modifier.fillMaxWidth()) {
                            Text(
                                text = textFor(2),
                                color = Color.White,
                                fontSize = metricFontSize,
                                fontWeight = FontWeight.Light,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                    }
                }

                WebTileLayout.METRICS_WITH_ICONS -> {
                    Column(
                        modifier = Modifier.fillMaxSize(),
                        verticalArrangement = Arrangement.SpaceEvenly
                    ) {
                        listOf(11 to 12, 21 to 22, 31 to 32).forEach { (iconId, textId) ->
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(if (compact) 4.dp else 8.dp),
                                modifier = Modifier.fillMaxWidth()
                            ) {
                                PreviewIcon(iconId, smallIconDp, accentColor)
                                SlotBox(textId, Modifier.weight(1f)) {
                                    Text(
                                        text = textFor(textId),
                                        color = Color.White,
                                        fontSize = bodyFontSize,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                }
                            }
                        }
                    }
                }

                WebTileLayout.SINGLE_METRIC_WITH_ICON -> {
                    Column(
                        modifier = Modifier.fillMaxSize(),
                        verticalArrangement = Arrangement.SpaceBetween
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(if (compact) 4.dp else 8.dp),
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            PreviewIcon(11, smallIconDp, accentColor)
                            SlotBox(12, Modifier.weight(1f)) {
                                Text(
                                    text = textFor(12),
                                    color = accentColor,
                                    fontSize = headerFontSize,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                            }
                        }
                        SlotBox(21, Modifier.fillMaxWidth()) {
                            Text(
                                text = textFor(21),
                                color = Color.White,
                                fontSize = metricFontSize,
                                fontWeight = FontWeight.Light,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                    }
                }

                WebTileLayout.SINGLE_METRIC_WITH_SECONDARY -> {
                    Column(
                        modifier = Modifier.fillMaxSize(),
                        verticalArrangement = Arrangement.SpaceBetween
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(4.dp),
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            SlotBox(11) {
                                Text(
                                    text = textFor(11),
                                    color = accentColor,
                                    fontSize = headerFontSize,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                            }
                            Text(text = "|", color = BAND_SECONDARY_TEXT, fontSize = secondaryFontSize)
                            SlotBox(12, Modifier.weight(1f)) {
                                Text(
                                    text = textFor(12),
                                    color = BAND_SECONDARY_TEXT,
                                    fontSize = secondaryFontSize,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                            }
                        }
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(if (compact) 5.dp else 10.dp),
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            PreviewIcon(21, largeIconDp, Color.White)
                            SlotBox(22, Modifier.weight(1f)) {
                                Text(
                                    text = textFor(22),
                                    color = Color.White,
                                    fontSize = metricFontSize,
                                    fontWeight = FontWeight.Light,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}

// ─── DRAFT MODELS FOR MULTI-SOURCE / MULTI-PAGE WIZARD ──────────────────────

private data class DraftResourceState(
    val url: String = "",
    val style: WebTileResourceStyle = WebTileResourceStyle.SIMPLE,
    val content: Map<String, String> = emptyMap(),
    val auth: WebTileResourceAuth = WebTileResourceAuth(),
    val fetchResult: WebTileFetchResult? = null,
    val fetchError: String? = null,
    val isFetching: Boolean = false
)

private data class DraftPageState(
    val layout: WebTileLayout = WebTileLayout.NO_SCROLLING_TEXT,
    val condition: String = "true",
    val textBindings: Map<Int, String> = emptyMap(),
    val iconBindings: Map<Int, List<WebTileIconCondition>> = emptyMap()
)

// ─── 4-STEP (+ READY) WEB TILE BUILDER WIZARD DIALOG ────────────────────────

@Composable
fun WebTileBuilderDialog(
    initialRecord: WebTileRecord? = null,
    initialImport: WebTileImportResult? = null,
    storage: WebTileStorage,
    isBandConnected: Boolean,
    onDismiss: () -> Unit,
    onFetchResource: suspend (String, WebTileResourceStyle, WebTileResourceAuth) -> Result<WebTileFetchResult>,
    onSaveAndInstall: (
        manifest: WebTileManifest,
        resourceAuth: Map<Int, WebTileResourceAuth>,
        iconFiles: Map<String, ByteArray>,
        existingTileId: UUID?,
        installNow: Boolean,
        onSaved: (UUID) -> Unit
    ) -> Unit,
    onExportZip: (UUID) -> Unit
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()

    val seedManifest = initialRecord?.manifest ?: initialImport?.manifest
    val existingTileId = initialRecord?.meta?.tileId

    var step by remember { mutableIntStateOf(1) } // 1..5
    var isMultiPageFeed by remember {
        mutableStateOf(
            seedManifest?.resources?.any { it.style == WebTileResourceStyle.FEED } ?: false
        )
    }

    var pages by remember {
        mutableStateOf(
            seedManifest?.pages?.takeIf { it.isNotEmpty() }?.map { p ->
                DraftPageState(
                    layout = WebTileLayout.fromManifestName(p.layout) ?: WebTileLayout.NO_SCROLLING_TEXT,
                    condition = p.condition.ifBlank { "true" },
                    textBindings = p.textBindings.associate { it.elementId to it.value },
                    iconBindings = p.iconBindings.associate { it.elementId to it.conditions }
                )
            } ?: listOf(DraftPageState())
        )
    }
    var activePageIndex by remember { mutableIntStateOf(0) }

    var resources by remember {
        mutableStateOf(
            seedManifest?.resources?.takeIf { it.isNotEmpty() }?.mapIndexed { idx, r ->
                DraftResourceState(
                    url = r.url,
                    style = r.style,
                    content = r.content,
                    auth = initialRecord?.meta?.resourceAuth?.get(idx) ?: WebTileResourceAuth()
                )
            } ?: listOf(DraftResourceState())
        )
    }
    var activeResourceIndex by remember { mutableIntStateOf(0) }

    var notifications by remember {
        mutableStateOf(seedManifest?.notifications ?: emptyList())
    }

    // Identity fields (Step 4)
    var tileName by remember { mutableStateOf(seedManifest?.name ?: "") }
    var tileDescription by remember { mutableStateOf(seedManifest?.description ?: "") }
    var tileAuthor by remember { mutableStateOf(seedManifest?.author ?: "") }
    var tileOrganization by remember { mutableStateOf(seedManifest?.organization ?: "") }
    var refreshIntervalMinutes by remember {
        mutableIntStateOf(seedManifest?.clampedRefreshMinutes() ?: WebTileManifest.DEFAULT_REFRESH_MINUTES)
    }
    var useBandTheme by remember { mutableStateOf(seedManifest?.tileTheme == null) }
    var selectedPaletteIndex by remember {
        mutableIntStateOf(
            seedManifest?.tileTheme?.let { theme ->
                WebTileTheme.PRESET_PALETTES.indexOfFirst {
                    it.second.base.equals(theme.base, ignoreCase = true)
                }.takeIf { it >= 0 }
            } ?: 7 // Violet default
        )
    }
    var customImportedTheme by remember { mutableStateOf(seedManifest?.tileTheme) }

    // Icon assets (in-memory PNG bytes)
    var iconFiles by remember {
        mutableStateOf<Map<String, ByteArray>>(
            buildMap {
                if (initialImport != null) {
                    putAll(initialImport.extractedFiles)
                } else if (initialRecord != null) {
                    val m = initialRecord.manifest
                    m.tileIcon.values.forEach { path ->
                        storage.readAsset(initialRecord.meta.tileId, path)?.let { put(path, it) }
                    }
                    m.badgeIcon.values.forEach { path ->
                        storage.readAsset(initialRecord.meta.tileId, path)?.let { put(path, it) }
                    }
                    m.icons.values.forEach { path ->
                        storage.readAsset(initialRecord.meta.tileId, path)?.let { put(path, it) }
                    }
                }
                if (isEmpty()) {
                    loadBundledIconPngBytes(context, R.drawable.weatherclearday_envoy, 48)?.let {
                        put("icons/tileIcon.png", it)
                    }
                }
            }
        )
    }
    var tileIconPath by remember {
        mutableStateOf(seedManifest?.primaryTileIconPath() ?: "icons/tileIcon.png")
    }
    var pageIconAliases by remember {
        mutableStateOf<Map<String, String>>(seedManifest?.icons ?: emptyMap())
    }

    // Step 3 selection state
    var selectedSlotId by remember { mutableStateOf<Int?>(null) }
    var pendingIconPickAlias by remember { mutableStateOf<String?>(null) }
    var savedTileIdForExport by remember { mutableStateOf(existingTileId) }
    var readyPreviewPageIdx by remember { mutableIntStateOf(0) }

    val mainIconPicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) {
            loadUriIconPngBytes(context, uri, 48)?.let { png ->
                tileIconPath = "icons/tileIcon.png"
                iconFiles = iconFiles + ("icons/tileIcon.png" to png)
            }
        }
    }

    val pageIconPicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        val alias = pendingIconPickAlias
        pendingIconPickAlias = null
        if (uri != null && alias != null) {
            loadUriIconPngBytes(context, uri, 48)?.let { png ->
                val relPath = "icons/page_$alias.png"
                iconFiles = iconFiles + (relPath to png)
                pageIconAliases = pageIconAliases + (alias to relPath)
            }
        }
    }

    val activeAccentColor = remember(useBandTheme, selectedPaletteIndex, customImportedTheme) {
        if (useBandTheme) {
            DEFAULT_BAND_ACCENT
        } else {
            val rgb = (customImportedTheme ?: WebTileTheme.PRESET_PALETTES[selectedPaletteIndex].second)
                .toBandThemeColors().highlight
            Color(0xFF000000.toInt() or rgb)
        }
    }

    fun buildCurrentManifest(): WebTileManifest {
        val resolvedTheme = if (useBandTheme) null
        else customImportedTheme ?: WebTileTheme.PRESET_PALETTES[selectedPaletteIndex].second

        val finalName = tileName.trim().ifBlank {
            resources.firstOrNull()?.url?.let { u ->
                u.removePrefix("https://").removePrefix("http://").substringBefore("/").take(21)
            }.orEmpty().ifBlank { "My Web Tile" }
        }.take(21)

        return WebTileManifest(
            manifestVersion = 1,
            name = finalName,
            description = tileDescription.trim(),
            version = (seedManifest?.version ?: 0) + 1,
            versionString = seedManifest?.versionString ?: "1.0",
            author = tileAuthor.trim(),
            organization = tileOrganization.trim(),
            contactEmail = seedManifest?.contactEmail.orEmpty(),
            tileIcon = mapOf("46" to tileIconPath),
            badgeIcon = seedManifest?.badgeIcon.orEmpty(),
            icons = pageIconAliases,
            tileTheme = resolvedTheme,
            refreshIntervalMinutes = refreshIntervalMinutes.coerceIn(15, 1440),
            resources = resources.filter { it.url.isNotBlank() }.map { r ->
                WebTileResource(url = r.url.trim(), style = r.style, content = r.content)
            },
            pages = pages.map { p ->
                WebTilePage(
                    layout = p.layout.manifestName,
                    condition = p.condition.ifBlank { "true" },
                    textBindings = p.textBindings.entries
                        .filter { it.value.isNotEmpty() }
                        .map { WebTileTextBinding(it.key, it.value) },
                    iconBindings = p.iconBindings.entries
                        .filter { it.value.isNotEmpty() }
                        .map { WebTileIconBinding(it.key, it.value) }
                )
            },
            notifications = notifications.filter { it.title.isNotBlank() || it.body.isNotBlank() }
        )
    }

    // Compute live preview pages from any fetched responses (aligned with filtered non-blank resources)
    val liveRenderOutput = remember(pages, resources, notifications, pageIconAliases) {
        val nonBlankResources = resources.filter { it.url.isNotBlank() }
        val bodies = nonBlankResources.map { it.fetchResult?.rawBody ?: "" }
        if (bodies.all { it.isBlank() }) {
            null
        } else {
            runCatching {
                val manifest = buildCurrentManifest()
                val aliasToSlot = pageIconAliases.keys.withIndex().associate { (i, k) -> k to (i + 2) }
                WebTileEngine.renderManifest(
                    manifest = manifest,
                    fetchedBodies = bodies,
                    tileId = existingTileId ?: UUID(0L, 1L),
                    iconAliasToSlot = aliasToSlot,
                    previousFingerprints = emptyList(),
                    baselineSeeded = true
                )
            }.getOrNull()
        }
    }

    // Decode page icon bitmaps for preview rendering
    val decodedIconBitmaps = remember(iconFiles, pageIconAliases) {
        pageIconAliases.mapValues { (_, path) ->
            WebTileIconCodec.decodePngBytes(iconFiles[path])
        }
    }

    fun fetchResourceAt(idx: Int) {
        val res = resources.getOrNull(idx) ?: return
        if (res.url.isBlank()) return
        resources = resources.mapIndexed { i, r ->
            if (i == idx) r.copy(isFetching = true, fetchError = null) else r
        }
        scope.launch {
            val result = onFetchResource(res.url.trim(), res.style, res.auth)
            result.fold(
                onSuccess = { fetched ->
                    var updatedContent = res.content
                    if (updatedContent.isEmpty() && fetched.suggestedVariables.isNotEmpty()) {
                        updatedContent = fetched.suggestedVariables
                        // Smart auto-map first page if it has no bindings yet (like Screenshot 2)
                        val firstPage = pages.firstOrNull()
                        if (idx == 0 && firstPage != null && firstPage.textBindings.isEmpty()) {
                            val textSlots = firstPage.layout.textSlots()
                            val vars = fetched.suggestedVariables.keys.toList()
                            val autoBindings = LinkedHashMap<Int, String>()
                            textSlots.forEachIndexed { slotIdx, slot ->
                                vars.getOrNull(slotIdx)?.let { vName ->
                                    autoBindings[slot.elementId] = "{{$vName}}"
                                }
                            }
                            if (autoBindings.isNotEmpty()) {
                                pages = pages.mapIndexed { pIdx, p ->
                                    if (pIdx == 0) p.copy(textBindings = autoBindings) else p
                                }
                            }
                        }
                    }
                    resources = resources.mapIndexed { i, r ->
                        if (i == idx) r.copy(
                            content = updatedContent,
                            fetchResult = fetched,
                            fetchError = null,
                            isFetching = false
                        ) else r
                    }
                    if (tileName.isBlank()) {
                        val feedTitle = fetched.tree.firstOrNull()?.children
                            ?.firstOrNull { it.label.equals("title", ignoreCase = true) }
                            ?.sampleValue
                        if (!feedTitle.isNullOrBlank()) {
                            tileName = feedTitle.take(21)
                        }
                    }
                },
                onFailure = { err ->
                    resources = resources.mapIndexed { i, r ->
                        if (i == idx) r.copy(
                            isFetching = false,
                            fetchError = err.message ?: "Failed to fetch URL"
                        ) else r
                    }
                }
            )
        }
    }

    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false)
    ) {
        Surface(
            modifier = Modifier
                .fillMaxSize()
                .padding(10.dp),
            shape = RoundedCornerShape(16.dp),
            tonalElevation = 4.dp
        ) {
            Column(modifier = Modifier.fillMaxSize()) {
                // Top Header & 5-Step Progress Indicator
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp, vertical = 12.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Column {
                        Text(
                            text = if (existingTileId != null) "Edit Web Tile" else "Web Tile Builder",
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.Bold
                        )
                        Text(
                            text = when (step) {
                                1 -> "Step 1 of 4 • Choose layouts"
                                2 -> "Step 2 of 4 • Submit data sources"
                                3 -> "Step 3 of 4 • Assign data"
                                4 -> "Step 4 of 4 • Give your tile an identity"
                                else -> "You're all set!"
                            },
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                    IconButton(onClick = onDismiss) {
                        Icon(Icons.Default.Close, contentDescription = "Close")
                    }
                }

                // Stepper dots (matching Microsoft Web Tile Builder 1-2-3-4-✓)
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 20.dp, vertical = 4.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    for (s in 1..5) {
                        val active = s <= step
                        Box(
                            modifier = Modifier
                                .size(26.dp)
                                .clip(CircleShape)
                                .background(
                                    if (s == 5 && step == 5) Color(0xFF0099BC)
                                    else if (active) MaterialTheme.colorScheme.primary
                                    else MaterialTheme.colorScheme.surfaceVariant
                                )
                                .clickable(enabled = s <= step || s <= 4) { step = s },
                            contentAlignment = Alignment.Center
                        ) {
                            if (s == 5) {
                                Icon(
                                    Icons.Default.Check,
                                    contentDescription = null,
                                    tint = if (active) Color.White else MaterialTheme.colorScheme.onSurfaceVariant,
                                    modifier = Modifier.size(15.dp)
                                )
                            } else {
                                Text(
                                    text = "$s",
                                    color = if (active) Color.White else MaterialTheme.colorScheme.onSurfaceVariant,
                                    fontSize = 12.sp,
                                    fontWeight = FontWeight.Bold
                                )
                            }
                        }
                        if (s < 5) {
                            HorizontalDivider(
                                modifier = Modifier
                                    .weight(1f)
                                    .padding(horizontal = 4.dp),
                                color = if (s < step) MaterialTheme.colorScheme.primary
                                else MaterialTheme.colorScheme.outlineVariant
                            )
                        }
                    }
                }

                HorizontalDivider(modifier = Modifier.padding(top = 8.dp))

                // Main Scrollable Step Content
                Column(
                    modifier = Modifier
                        .weight(1f)
                        .verticalScroll(rememberScrollState())
                        .padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    when (step) {
                        1 -> {
                            // ── STEP 1: CHOOSE LAYOUTS (MULTI-PAGE SUPPORT) ──
                            Text(
                                "Determine if you need a multiple page tile (up to 8 pages) for an RSS/Atom/JSON feed, or a single/custom multi-page tile. Then select a layout.",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )

                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                FilterChip(
                                    selected = !isMultiPageFeed,
                                    onClick = {
                                        isMultiPageFeed = false
                                        if (resources.size == 1) {
                                            resources = listOf(resources[0].copy(style = WebTileResourceStyle.SIMPLE))
                                        }
                                    },
                                    label = { Text("Single page tile") },
                                    modifier = Modifier.weight(1f)
                                )
                                FilterChip(
                                    selected = isMultiPageFeed,
                                    onClick = {
                                        isMultiPageFeed = true
                                        if (resources.size == 1) {
                                            resources = listOf(resources[0].copy(style = WebTileResourceStyle.FEED))
                                        }
                                    },
                                    label = { Text("Multiple page (Feed)") },
                                    modifier = Modifier.weight(1f)
                                )
                            }

                            // Multi-page template strip (+ Add Page)
                            val uniqueLayoutCount = pages.map { it.layout }.distinct().size
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .horizontalScroll(rememberScrollState()),
                                horizontalArrangement = Arrangement.spacedBy(6.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                pages.forEachIndexed { idx, _ ->
                                    InputChip(
                                        selected = idx == activePageIndex,
                                        onClick = { activePageIndex = idx },
                                        label = { Text("Page ${idx + 1}") },
                                        trailingIcon = if (pages.size > 1) {
                                            {
                                                Icon(
                                                    Icons.Default.Close,
                                                    contentDescription = "Remove Page",
                                                    modifier = Modifier
                                                        .size(16.dp)
                                                        .clickable {
                                                            pages = pages.filterIndexed { i, _ -> i != idx }
                                                            activePageIndex = activePageIndex.coerceAtMost(pages.lastIndex)
                                                        }
                                                )
                                            }
                                        } else null
                                    )
                                }
                                if (pages.size < WebTileManifest.MAX_PAGES) {
                                    AssistChip(
                                        onClick = {
                                            pages = pages + DraftPageState(layout = pages.last().layout)
                                            activePageIndex = pages.lastIndex
                                        },
                                        label = { Text("+ Add Page") }
                                    )
                                }
                            }

                            if (pages.size > 1) {
                                val currentPage = pages[activePageIndex]
                                OutlinedTextField(
                                    value = currentPage.condition,
                                    onValueChange = { cond ->
                                        pages = pages.mapIndexed { i, p ->
                                            if (i == activePageIndex) p.copy(condition = cond) else p
                                        }
                                    },
                                    label = { Text("Page ${activePageIndex + 1} Display Condition (default: true)") },
                                    singleLine = true,
                                    modifier = Modifier.fillMaxWidth()
                                )
                            }

                            Text(
                                "Distinct layouts used: $uniqueLayoutCount / ${WebTileLayout.MAX_LAYOUT_SLOTS_PER_TILE} (Band limit)",
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )

                            // 2-column grid of all 6 official Band layouts
                            val activePage = pages[activePageIndex]
                            val rows = WebTileLayout.entries.chunked(2)
                            rows.forEach { pair ->
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                                ) {
                                    pair.forEach { layout ->
                                        val isSelected = activePage.layout == layout
                                        val wouldExceedLimit = !isSelected &&
                                            layout !in pages.map { it.layout } &&
                                            uniqueLayoutCount >= WebTileLayout.MAX_LAYOUT_SLOTS_PER_TILE
                                        Column(
                                            modifier = Modifier
                                                .weight(1f)
                                                .clip(RoundedCornerShape(8.dp))
                                                .background(
                                                    if (isSelected) MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.55f)
                                                    else MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.35f)
                                                )
                                                .border(
                                                    width = if (isSelected) 2.dp else 1.dp,
                                                    color = if (isSelected) MaterialTheme.colorScheme.primary
                                                    else MaterialTheme.colorScheme.outlineVariant,
                                                    shape = RoundedCornerShape(8.dp)
                                                )
                                                .clickable(enabled = !wouldExceedLimit) {
                                                    pages = pages.mapIndexed { i, p ->
                                                        if (i == activePageIndex) p.copy(layout = layout) else p
                                                    }
                                                }
                                                .padding(8.dp)
                                        ) {
                                            Text(
                                                text = layout.displayTitle,
                                                style = MaterialTheme.typography.labelSmall,
                                                fontWeight = if (isSelected) FontWeight.Bold else FontWeight.Medium,
                                                maxLines = 2,
                                                minLines = 2,
                                                overflow = TextOverflow.Ellipsis
                                            )
                                            Spacer(modifier = Modifier.height(6.dp))
                                            BandWebTilePreviewCard(
                                                layout = layout,
                                                texts = emptyMap(),
                                                accentColor = activeAccentColor,
                                                compact = true
                                            )
                                        }
                                    }
                                }
                            }
                        }

                        2 -> {
                            // ── STEP 2: SUBMIT DATA SOURCES (MULTI-RESOURCE SUPPORT) ──
                            Text(
                                "Enter one or more RSS, Atom, XML, or JSON URLs and fetch them so your data can be mapped in tree view.",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )

                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .horizontalScroll(rememberScrollState()),
                                horizontalArrangement = Arrangement.spacedBy(6.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                resources.forEachIndexed { idx, _ ->
                                    InputChip(
                                        selected = idx == activeResourceIndex,
                                        onClick = { activeResourceIndex = idx },
                                        label = { Text("Source ${idx + 1}") },
                                        trailingIcon = if (resources.size > 1) {
                                            {
                                                Icon(
                                                    Icons.Default.Close,
                                                    contentDescription = "Remove Source",
                                                    modifier = Modifier
                                                        .size(16.dp)
                                                        .clickable {
                                                            resources = resources.filterIndexed { i, _ -> i != idx }
                                                            activeResourceIndex = activeResourceIndex.coerceAtMost(resources.lastIndex)
                                                        }
                                                )
                                            }
                                        } else null
                                    )
                                }
                                if (resources.size < 4) {
                                    AssistChip(
                                        onClick = {
                                            resources = resources + DraftResourceState(style = WebTileResourceStyle.SIMPLE)
                                            activeResourceIndex = resources.lastIndex
                                        },
                                        label = { Text("+ Add Source") }
                                    )
                                }
                            }

                            val currentRes = resources[activeResourceIndex]
                            OutlinedTextField(
                                value = currentRes.url,
                                onValueChange = { url ->
                                    resources = resources.mapIndexed { i, r ->
                                        if (i == activeResourceIndex) r.copy(url = url) else r
                                    }
                                },
                                label = { Text("Data Source URL (HTTPS / HTTP)") },
                                placeholder = { Text("https://example.com/feed.xml or /api/data.json") },
                                singleLine = true,
                                modifier = Modifier.fillMaxWidth()
                            )

                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                FilterChip(
                                    selected = currentRes.style == WebTileResourceStyle.SIMPLE,
                                    onClick = {
                                        resources = resources.mapIndexed { i, r ->
                                            if (i == activeResourceIndex) r.copy(style = WebTileResourceStyle.SIMPLE) else r
                                        }
                                    },
                                    label = { Text("Simple (Single)") }
                                )
                                FilterChip(
                                    selected = currentRes.style == WebTileResourceStyle.FEED,
                                    onClick = {
                                        resources = resources.mapIndexed { i, r ->
                                            if (i == activeResourceIndex) r.copy(style = WebTileResourceStyle.FEED) else r
                                        }
                                    },
                                    label = { Text("Feed (Multi-page)") }
                                )
                                Spacer(modifier = Modifier.weight(1f))
                                Button(
                                    onClick = { fetchResourceAt(activeResourceIndex) },
                                    enabled = currentRes.url.isNotBlank() && !currentRes.isFetching
                                ) {
                                    if (currentRes.isFetching) {
                                        CircularProgressIndicator(
                                            modifier = Modifier.size(16.dp),
                                            strokeWidth = 2.dp,
                                            color = MaterialTheme.colorScheme.onPrimary
                                        )
                                        Spacer(modifier = Modifier.width(6.dp))
                                        Text("Fetching...")
                                    } else {
                                        Icon(Icons.Default.CloudDownload, contentDescription = null, modifier = Modifier.size(18.dp))
                                        Spacer(modifier = Modifier.width(6.dp))
                                        Text("Fetch Data")
                                    }
                                }
                            }

                            // Optional Basic Auth & Custom Header section
                            var showAuth by remember(activeResourceIndex) {
                                mutableStateOf(!currentRes.auth.isEmpty())
                            }
                            TextButton(
                                onClick = { showAuth = !showAuth },
                                contentPadding = PaddingValues(0.dp)
                            ) {
                                Icon(
                                    if (showAuth) Icons.Default.ExpandLess else Icons.Default.ExpandMore,
                                    contentDescription = null,
                                    modifier = Modifier.size(18.dp)
                                )
                                Spacer(modifier = Modifier.width(4.dp))
                                Text("Optional Authentication & Custom Header")
                            }
                            if (showAuth) {
                                OutlinedTextField(
                                    value = currentRes.auth.basicUser,
                                    onValueChange = { u ->
                                        resources = resources.mapIndexed { i, r ->
                                            if (i == activeResourceIndex) r.copy(auth = r.auth.copy(basicUser = u)) else r
                                        }
                                    },
                                    label = { Text("Basic Auth Username (kept local, never exported)") },
                                    singleLine = true,
                                    modifier = Modifier.fillMaxWidth()
                                )
                                OutlinedTextField(
                                    value = currentRes.auth.basicPassword,
                                    onValueChange = { p ->
                                        resources = resources.mapIndexed { i, r ->
                                            if (i == activeResourceIndex) r.copy(auth = r.auth.copy(basicPassword = p)) else r
                                        }
                                    },
                                    label = { Text("Basic Auth Password") },
                                    singleLine = true,
                                    modifier = Modifier.fillMaxWidth()
                                )
                                val firstHeader = currentRes.auth.customHeaders.entries.firstOrNull()
                                var headerKey by remember(activeResourceIndex) { mutableStateOf(firstHeader?.key.orEmpty()) }
                                var headerVal by remember(activeResourceIndex) { mutableStateOf(firstHeader?.value.orEmpty()) }
                                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                    OutlinedTextField(
                                        value = headerKey,
                                        onValueChange = { k ->
                                            headerKey = k
                                            val map = if (k.isNotBlank()) mapOf(k to headerVal) else emptyMap()
                                            resources = resources.mapIndexed { i, r ->
                                                if (i == activeResourceIndex) r.copy(auth = r.auth.copy(customHeaders = map)) else r
                                            }
                                        },
                                        label = { Text("Header Name") },
                                        singleLine = true,
                                        modifier = Modifier.weight(1f)
                                    )
                                    OutlinedTextField(
                                        value = headerVal,
                                        onValueChange = { v ->
                                            headerVal = v
                                            val map = if (headerKey.isNotBlank()) mapOf(headerKey to v) else emptyMap()
                                            resources = resources.mapIndexed { i, r ->
                                                if (i == activeResourceIndex) r.copy(auth = r.auth.copy(customHeaders = map)) else r
                                            }
                                        },
                                        label = { Text("Header Value") },
                                        singleLine = true,
                                        modifier = Modifier.weight(1f)
                                    )
                                }
                            }

                            if (currentRes.fetchError != null) {
                                Card(
                                    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.errorContainer)
                                ) {
                                    Text(
                                        text = "Fetch error: ${currentRes.fetchError}",
                                        color = MaterialTheme.colorScheme.onErrorContainer,
                                        style = MaterialTheme.typography.bodySmall,
                                        modifier = Modifier.padding(10.dp)
                                    )
                                }
                            }

                            currentRes.fetchResult?.let { fetched ->
                                val statusSummary = buildString {
                                    append("Parsed ${fetched.format.name}")
                                    if (fetched.feedItemCount > 0) append(" • ${fetched.feedItemCount} items (up to 8 shown on Band)")
                                }
                                Text(
                                    text = statusSummary,
                                    style = MaterialTheme.typography.labelMedium,
                                    color = MaterialTheme.colorScheme.primary
                                )
                            }

                            // Live Band preview card
                            val firstRendered = liveRenderOutput?.pages?.firstOrNull()
                            val activePage = pages[activePageIndex]
                            val previewIconsMap = activePage.iconBindings.mapNotNull { (elemId, conds) ->
                                val alias = firstRendered?.previewIcons?.get(elemId) ?: conds.firstOrNull()?.icon
                                alias?.let { elemId to decodedIconBitmaps[it] }
                            }.toMap()
                            BandWebTilePreviewCard(
                                layout = activePage.layout,
                                texts = firstRendered?.previewTexts ?: activePage.textBindings,
                                iconBitmaps = previewIconsMap,
                                accentColor = activeAccentColor
                            )
                        }

                        3 -> {
                            // ── STEP 3: ASSIGN DATA (INTERACTIVE BAND PREVIEW + DATA TREE) ──
                            Text(
                                "Tap a highlighted field on the Band preview, then tap a node in the data tree below to bind it — or type static text directly.",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )

                            if (pages.size > 1) {
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .horizontalScroll(rememberScrollState()),
                                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                                ) {
                                    pages.forEachIndexed { idx, p ->
                                        FilterChip(
                                            selected = idx == activePageIndex,
                                            onClick = {
                                                activePageIndex = idx
                                                selectedSlotId = p.layout.slots.firstOrNull { !it.autoDivider }?.elementId
                                            },
                                            label = { Text("Page ${idx + 1} (${p.layout.displayTitle.take(14)})") }
                                        )
                                    }
                                }
                            }

                            val activePage = pages[activePageIndex]
                            val effectiveSelectedSlot = selectedSlotId?.takeIf {
                                activePage.layout.slotForElementId(it) != null
                            } ?: activePage.layout.slots.firstOrNull { !it.autoDivider }?.elementId

                            val renderedMatch = liveRenderOutput?.pages?.firstOrNull { it.templateIndex == activePageIndex }
                                ?: liveRenderOutput?.pages?.firstOrNull { it.layout == activePage.layout }
                            val previewTexts = renderedMatch?.previewTexts ?: activePage.textBindings
                            val previewIcons = activePage.iconBindings.mapNotNull { (elemId, conds) ->
                                val alias = renderedMatch?.previewIcons?.get(elemId) ?: conds.firstOrNull()?.icon
                                alias?.let { elemId to decodedIconBitmaps[it] }
                            }.toMap()

                            BandWebTilePreviewCard(
                                layout = activePage.layout,
                                texts = previewTexts,
                                iconBitmaps = previewIcons,
                                accentColor = activeAccentColor,
                                selectedElementId = effectiveSelectedSlot,
                                onSelectElement = { selectedSlotId = it }
                            )

                            // Active slot editor
                            val activeSlot = effectiveSelectedSlot?.let { activePage.layout.slotForElementId(it) }
                            if (activeSlot != null) {
                                OutlinedCard(modifier = Modifier.fillMaxWidth()) {
                                    Column(
                                        modifier = Modifier.padding(12.dp),
                                        verticalArrangement = Arrangement.spacedBy(8.dp)
                                    ) {
                                        Text(
                                            text = "Editing: ${activeSlot.label} (Element ${activeSlot.elementId})",
                                            style = MaterialTheme.typography.labelLarge,
                                            fontWeight = FontWeight.Bold
                                        )
                                        if (activeSlot.kind == WebTileSlotKind.ICON) {
                                            val currentRules = activePage.iconBindings[activeSlot.elementId].orEmpty()
                                            val currentAlias = currentRules.firstOrNull()?.icon.orEmpty()
                                            val currentCond = currentRules.firstOrNull()?.condition ?: "true"

                                            Text(
                                                "Choose an icon for this slot (or pick a custom PNG):",
                                                style = MaterialTheme.typography.bodySmall,
                                                color = MaterialTheme.colorScheme.onSurfaceVariant
                                            )
                                            Row(
                                                modifier = Modifier
                                                    .fillMaxWidth()
                                                    .horizontalScroll(rememberScrollState()),
                                                horizontalArrangement = Arrangement.spacedBy(6.dp)
                                            ) {
                                                BUNDLED_WEB_TILE_ICONS.forEach { opt ->
                                                    FilterChip(
                                                        selected = currentAlias == opt.alias,
                                                        onClick = {
                                                            val relPath = "icons/page_${opt.alias}.png"
                                                            if (!iconFiles.containsKey(relPath)) {
                                                                loadBundledIconPngBytes(context, opt.drawableRes, 48)?.let { png ->
                                                                    iconFiles = iconFiles + (relPath to png)
                                                                }
                                                            }
                                                            pageIconAliases = pageIconAliases + (opt.alias to relPath)
                                                            val updatedRule = listOf(WebTileIconCondition(currentCond, opt.alias)) + currentRules.drop(1)
                                                            pages = pages.mapIndexed { i, p ->
                                                                if (i == activePageIndex) {
                                                                    p.copy(iconBindings = p.iconBindings + (activeSlot.elementId to updatedRule))
                                                                } else p
                                                            }
                                                        },
                                                        label = { Text(opt.label) }
                                                    )
                                                }
                                                AssistChip(
                                                    onClick = {
                                                        val alias = "custom_p${activePageIndex + 1}_${activeSlot.elementId}"
                                                        pendingIconPickAlias = alias
                                                        val updatedRule = listOf(WebTileIconCondition(currentCond, alias)) + currentRules.drop(1)
                                                        pages = pages.mapIndexed { i, p ->
                                                            if (i == activePageIndex) {
                                                                p.copy(iconBindings = p.iconBindings + (activeSlot.elementId to updatedRule))
                                                            } else p
                                                        }
                                                        pageIconPicker.launch(arrayOf("image/*"))
                                                    },
                                                    label = { Text("Pick PNG...") }
                                                )
                                            }
                                            OutlinedTextField(
                                                value = currentCond,
                                                onValueChange = { cond ->
                                                    if (currentAlias.isNotBlank()) {
                                                        val updated = listOf(WebTileIconCondition(cond, currentAlias)) + currentRules.drop(1)
                                                        pages = pages.mapIndexed { i, p ->
                                                            if (i == activePageIndex) {
                                                                p.copy(iconBindings = p.iconBindings + (activeSlot.elementId to updated))
                                                            } else p
                                                        }
                                                    }
                                                },
                                                label = { Text("Icon Display Condition (default: true)") },
                                                singleLine = true,
                                                modifier = Modifier.fillMaxWidth()
                                            )
                                        } else {
                                            val currentVal = activePage.textBindings[activeSlot.elementId].orEmpty()
                                            OutlinedTextField(
                                                value = currentVal,
                                                onValueChange = { txt ->
                                                    pages = pages.mapIndexed { i, p ->
                                                        if (i == activePageIndex) {
                                                            p.copy(textBindings = p.textBindings + (activeSlot.elementId to txt))
                                                        } else p
                                                    }
                                                },
                                                label = { Text("Value (static text and/or {{variable}})") },
                                                placeholder = { Text("Tap a field below or type text") },
                                                trailingIcon = if (currentVal.isNotEmpty()) {
                                                    {
                                                        IconButton(onClick = {
                                                            pages = pages.mapIndexed { i, p ->
                                                                if (i == activePageIndex) {
                                                                    p.copy(textBindings = p.textBindings - activeSlot.elementId)
                                                                } else p
                                                            }
                                                        }) {
                                                            Icon(Icons.Default.Clear, contentDescription = "Clear")
                                                        }
                                                    }
                                                } else null,
                                                modifier = Modifier.fillMaxWidth()
                                            )
                                        }
                                    }
                                }
                            }

                            // Data Tree Browser
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.SpaceBetween
                            ) {
                                Text(
                                    "Live Data Tree",
                                    style = MaterialTheme.typography.titleSmall,
                                    fontWeight = FontWeight.Bold
                                )
                                if (resources.size > 1) {
                                    Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                                        resources.forEachIndexed { idx, _ ->
                                            FilterChip(
                                                selected = idx == activeResourceIndex,
                                                onClick = { activeResourceIndex = idx },
                                                label = { Text("Src ${idx + 1}") }
                                            )
                                        }
                                    }
                                }
                            }

                            val currentRes = resources[activeResourceIndex]
                            val tree = currentRes.fetchResult?.tree
                            if (tree.isNullOrEmpty()) {
                                OutlinedCard(modifier = Modifier.fillMaxWidth()) {
                                    Row(
                                        modifier = Modifier.padding(12.dp),
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.SpaceBetween
                                    ) {
                                        Text(
                                            "No live data fetched yet for Source ${activeResourceIndex + 1}.",
                                            style = MaterialTheme.typography.bodySmall,
                                            modifier = Modifier.weight(1f)
                                        )
                                        TextButton(
                                            onClick = { fetchResourceAt(activeResourceIndex) },
                                            enabled = currentRes.url.isNotBlank() && !currentRes.isFetching
                                        ) {
                                            Text(if (currentRes.isFetching) "Fetching..." else "Fetch Now")
                                        }
                                    }
                                }
                            } else {
                                OutlinedCard(modifier = Modifier.fillMaxWidth()) {
                                    Column(
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .padding(10.dp),
                                        verticalArrangement = Arrangement.spacedBy(4.dp)
                                    ) {
                                        tree.forEach { rootNode ->
                                            DataTreeNodeView(
                                                node = rootNode,
                                                depth = 0,
                                                onPickNode = { picked ->
                                                    val slot = activeSlot ?: return@DataTreeNodeView
                                                    if (slot.kind == WebTileSlotKind.ICON) return@DataTreeNodeView
                                                    // Reuse existing variable for same expression or create clean name
                                                    val existingVar = currentRes.content.entries
                                                        .firstOrNull { it.value == picked.expression }?.key
                                                    val varName = existingVar ?: run {
                                                        val base = picked.label
                                                            .replace(Regex("[^A-Za-z0-9_]"), "_")
                                                            .trim('_')
                                                            .ifBlank { "field" }
                                                        var candidate = if (picked.isItemScope) "item_$base" else base
                                                        var suffix = 2
                                                        while (resources.any { it.content.containsKey(candidate) }) {
                                                            candidate = "${base}_${suffix++}"
                                                        }
                                                        resources = resources.mapIndexed { i, r ->
                                                            if (i == activeResourceIndex) {
                                                                r.copy(content = r.content + (candidate to picked.expression))
                                                            } else r
                                                        }
                                                        candidate
                                                    }
                                                    val prev = activePage.textBindings[slot.elementId].orEmpty()
                                                    val next = if (prev.isBlank()) "{{$varName}}" else "$prev {{$varName}}"
                                                    pages = pages.mapIndexed { i, p ->
                                                        if (i == activePageIndex) {
                                                            p.copy(textBindings = p.textBindings + (slot.elementId to next))
                                                        } else p
                                                    }
                                                }
                                            )
                                        }
                                    }
                                }
                            }

                            // Collapsible Conditional Notifications section
                            var showNotifications by remember { mutableStateOf(notifications.isNotEmpty()) }
                            TextButton(
                                onClick = { showNotifications = !showNotifications },
                                contentPadding = PaddingValues(0.dp)
                            ) {
                                Icon(
                                    if (showNotifications) Icons.Default.ExpandLess else Icons.Default.ExpandMore,
                                    contentDescription = null,
                                    modifier = Modifier.size(18.dp)
                                )
                                Spacer(modifier = Modifier.width(4.dp))
                                Text("Wrist Alert Notifications (${notifications.size})")
                            }
                            if (showNotifications) {
                                notifications.forEachIndexed { idx, rule ->
                                    OutlinedCard(modifier = Modifier.fillMaxWidth()) {
                                        Column(
                                            modifier = Modifier.padding(10.dp),
                                            verticalArrangement = Arrangement.spacedBy(6.dp)
                                        ) {
                                            Row(
                                                modifier = Modifier.fillMaxWidth(),
                                                horizontalArrangement = Arrangement.SpaceBetween,
                                                verticalAlignment = Alignment.CenterVertically
                                            ) {
                                                Text("Alert Rule #${idx + 1}", style = MaterialTheme.typography.labelMedium, fontWeight = FontWeight.Bold)
                                                IconButton(
                                                    onClick = { notifications = notifications.filterIndexed { i, _ -> i != idx } },
                                                    modifier = Modifier.size(28.dp)
                                                ) {
                                                    Icon(Icons.Default.DeleteOutline, contentDescription = "Remove", modifier = Modifier.size(18.dp))
                                                }
                                            }
                                            OutlinedTextField(
                                                value = rule.condition,
                                                onValueChange = { c ->
                                                    notifications = notifications.mapIndexed { i, n -> if (i == idx) n.copy(condition = c) else n }
                                                },
                                                label = { Text("Condition (e.g. true or {{temp}} > 80)") },
                                                singleLine = true,
                                                modifier = Modifier.fillMaxWidth()
                                            )
                                            OutlinedTextField(
                                                value = rule.title,
                                                onValueChange = { t ->
                                                    notifications = notifications.mapIndexed { i, n -> if (i == idx) n.copy(title = t) else n }
                                                },
                                                label = { Text("Alert Title") },
                                                singleLine = true,
                                                modifier = Modifier.fillMaxWidth()
                                            )
                                            OutlinedTextField(
                                                value = rule.body,
                                                onValueChange = { b ->
                                                    notifications = notifications.mapIndexed { i, n -> if (i == idx) n.copy(body = b) else n }
                                                },
                                                label = { Text("Alert Body") },
                                                singleLine = true,
                                                modifier = Modifier.fillMaxWidth()
                                            )
                                        }
                                    }
                                }
                                OutlinedButton(
                                    onClick = {
                                        notifications = notifications + WebTileNotificationRule("true", tileName.ifBlank { "Alert" }, "")
                                    }
                                ) {
                                    Icon(Icons.Default.NotificationsActive, contentDescription = null, modifier = Modifier.size(18.dp))
                                    Spacer(modifier = Modifier.width(6.dp))
                                    Text("Add Notification Rule")
                                }
                            }
                        }

                        4 -> {
                            // ── STEP 4: GIVE YOUR TILE AN IDENTITY ──
                            Text(
                                "Name your tile, choose a color palette, pick a monochrome icon, and set how often it refreshes.",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )

                            val previewPage = liveRenderOutput?.pages?.firstOrNull()
                            BandWebTilePreviewCard(
                                layout = pages.first().layout,
                                texts = previewPage?.previewTexts ?: pages.first().textBindings,
                                accentColor = activeAccentColor
                            )

                            OutlinedTextField(
                                value = tileName,
                                onValueChange = { if (it.length <= 21) tileName = it },
                                label = { Text("Tile Name (${tileName.length}/21)") },
                                singleLine = true,
                                modifier = Modifier.fillMaxWidth()
                            )
                            OutlinedTextField(
                                value = tileDescription,
                                onValueChange = { tileDescription = it },
                                label = { Text("Description (optional)") },
                                modifier = Modifier.fillMaxWidth()
                            )
                            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                OutlinedTextField(
                                    value = tileAuthor,
                                    onValueChange = { tileAuthor = it },
                                    label = { Text("Author") },
                                    singleLine = true,
                                    modifier = Modifier.weight(1f)
                                )
                                OutlinedTextField(
                                    value = tileOrganization,
                                    onValueChange = { tileOrganization = it },
                                    label = { Text("Organization") },
                                    singleLine = true,
                                    modifier = Modifier.weight(1f)
                                )
                            }

                            // Refresh interval selector
                            Text("Refresh Interval", style = MaterialTheme.typography.labelLarge, fontWeight = FontWeight.SemiBold)
                            val intervalOptions = listOf(15 to "15m", 30 to "30m", 60 to "1h", 180 to "3h", 360 to "6h", 720 to "12h", 1440 to "24h")
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .horizontalScroll(rememberScrollState()),
                                horizontalArrangement = Arrangement.spacedBy(6.dp)
                            ) {
                                intervalOptions.forEach { (mins, label) ->
                                    FilterChip(
                                        selected = refreshIntervalMinutes == mins,
                                        onClick = { refreshIntervalMinutes = mins },
                                        label = { Text(label) }
                                    )
                                }
                            }

                            // Color Palette picker (matching Screenshot 4)
                            Text("Tile Color Palette", style = MaterialTheme.typography.labelLarge, fontWeight = FontWeight.SemiBold)
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                modifier = Modifier.clickable { useBandTheme = !useBandTheme }
                            ) {
                                Checkbox(checked = useBandTheme, onCheckedChange = { useBandTheme = it })
                                Text("Default to Band theme colors", style = MaterialTheme.typography.bodyMedium)
                            }
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .horizontalScroll(rememberScrollState()),
                                horizontalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                WebTileTheme.PRESET_PALETTES.forEachIndexed { idx, (_, palette) ->
                                    val swatchColor = Color(0xFF000000.toInt() or palette.toBandThemeColors().base)
                                    val selected = !useBandTheme && selectedPaletteIndex == idx
                                    Box(
                                        modifier = Modifier
                                            .size(34.dp)
                                            .clip(RoundedCornerShape(6.dp))
                                            .background(swatchColor.copy(alpha = if (useBandTheme) 0.35f else 1f))
                                            .border(
                                                width = if (selected) 2.5.dp else 1.dp,
                                                color = if (selected) MaterialTheme.colorScheme.onSurface else Color.Transparent,
                                                shape = RoundedCornerShape(6.dp)
                                            )
                                            .clickable {
                                                useBandTheme = false
                                                customImportedTheme = null
                                                selectedPaletteIndex = idx
                                            }
                                    )
                                }
                            }

                            // Tile Icon Picker + 48x48 preview square
                            Text("Tile Icon", style = MaterialTheme.typography.labelLarge, fontWeight = FontWeight.SemiBold)
                            val mainIconBitmap = remember(iconFiles, tileIconPath) {
                                WebTileIconCodec.decodePngBytes(iconFiles[tileIconPath])
                            }
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(12.dp)
                            ) {
                                Box(
                                    modifier = Modifier
                                        .size(64.dp)
                                        .clip(RoundedCornerShape(8.dp))
                                        .background(activeAccentColor),
                                    contentAlignment = Alignment.Center
                                ) {
                                    if (mainIconBitmap != null) {
                                        Image(
                                            bitmap = mainIconBitmap.asImageBitmap(),
                                            contentDescription = "Tile icon preview",
                                            colorFilter = ColorFilter.tint(Color.White),
                                            modifier = Modifier.size(44.dp)
                                        )
                                    } else {
                                        Icon(Icons.Default.Extension, contentDescription = null, tint = Color.White)
                                    }
                                }
                                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                                    OutlinedButton(onClick = { mainIconPicker.launch(arrayOf("image/*")) }) {
                                        Icon(Icons.Default.Image, contentDescription = null, modifier = Modifier.size(18.dp))
                                        Spacer(modifier = Modifier.width(6.dp))
                                        Text("Choose PNG from Phone")
                                    }
                                    Text(
                                        "Auto-sized to 48×48 (Band 2) / 46×46 (Band 1) and flattened to white alpha mask.",
                                        style = MaterialTheme.typography.labelSmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant
                                    )
                                }
                            }
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .horizontalScroll(rememberScrollState()),
                                horizontalArrangement = Arrangement.spacedBy(6.dp)
                            ) {
                                BUNDLED_WEB_TILE_ICONS.forEach { opt ->
                                    AssistChip(
                                        onClick = {
                                            loadBundledIconPngBytes(context, opt.drawableRes, 48)?.let { png ->
                                                tileIconPath = "icons/tileIcon.png"
                                                iconFiles = iconFiles + ("icons/tileIcon.png" to png)
                                            }
                                        },
                                        label = { Text(opt.label) }
                                    )
                                }
                            }
                        }

                        else -> {
                            // ── STEP 5: "YOU'RE ALL SET" ──
                            val finalManifest = remember(
                                tileName, tileDescription, tileAuthor, tileOrganization,
                                refreshIntervalMinutes, useBandTheme, selectedPaletteIndex,
                                pages, resources, notifications, tileIconPath, pageIconAliases
                            ) { buildCurrentManifest() }

                            Text(
                                "You're all set",
                                style = MaterialTheme.typography.headlineSmall,
                                fontWeight = FontWeight.Light
                            )
                            Text(
                                finalManifest.name,
                                style = MaterialTheme.typography.titleLarge,
                                fontWeight = FontWeight.Bold
                            )
                            if (finalManifest.description.isNotBlank()) {
                                Text(
                                    finalManifest.description,
                                    style = MaterialTheme.typography.bodyMedium,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }

                            val previewPages = liveRenderOutput?.pages.orEmpty()
                            if (previewPages.isNotEmpty()) {
                                val safeIdx = readyPreviewPageIdx.coerceIn(0, previewPages.lastIndex)
                                val p = previewPages[safeIdx]
                                val pIcons = p.previewIcons.mapValues { (_, alias) -> decodedIconBitmaps[alias] }
                                BandWebTilePreviewCard(
                                    layout = p.layout,
                                    texts = p.previewTexts,
                                    iconBitmaps = pIcons,
                                    accentColor = activeAccentColor
                                )
                                if (previewPages.size > 1) {
                                    Row(
                                        modifier = Modifier.fillMaxWidth(),
                                        horizontalArrangement = Arrangement.Center,
                                        verticalAlignment = Alignment.CenterVertically
                                    ) {
                                        IconButton(
                                            onClick = { readyPreviewPageIdx = (safeIdx - 1).coerceAtLeast(0) },
                                            enabled = safeIdx > 0
                                        ) {
                                            Icon(Icons.AutoMirrored.Filled.KeyboardArrowLeft, contentDescription = "Previous Page")
                                        }
                                        Text("Page ${safeIdx + 1} of ${previewPages.size}", style = MaterialTheme.typography.labelMedium)
                                        IconButton(
                                            onClick = { readyPreviewPageIdx = (safeIdx + 1).coerceAtMost(previewPages.lastIndex) },
                                            enabled = safeIdx < previewPages.lastIndex
                                        ) {
                                            Icon(Icons.AutoMirrored.Filled.KeyboardArrowRight, contentDescription = "Next Page")
                                        }
                                    }
                                }
                            } else {
                                BandWebTilePreviewCard(
                                    layout = pages.first().layout,
                                    texts = pages.first().textBindings,
                                    accentColor = activeAccentColor
                                )
                            }

                            val mainBmp = WebTileIconCodec.decodePngBytes(iconFiles[tileIconPath])
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(12.dp)
                            ) {
                                Box(
                                    modifier = Modifier
                                        .size(56.dp)
                                        .clip(RoundedCornerShape(8.dp))
                                        .background(activeAccentColor),
                                    contentAlignment = Alignment.Center
                                ) {
                                    if (mainBmp != null) {
                                        Image(
                                            bitmap = mainBmp.asImageBitmap(),
                                            contentDescription = null,
                                            colorFilter = ColorFilter.tint(Color.White),
                                            modifier = Modifier.size(38.dp)
                                        )
                                    }
                                }
                                Column {
                                    Text(
                                        "${finalManifest.resources.size} data source(s) • ${finalManifest.pages.size} layout template(s)",
                                        style = MaterialTheme.typography.bodySmall
                                    )
                                    Text(
                                        "Refreshes every ${finalManifest.clampedRefreshMinutes()} min while connected",
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant
                                    )
                                    if (finalManifest.author.isNotBlank()) {
                                        Text(
                                            "Author: ${finalManifest.author}",
                                            style = MaterialTheme.typography.labelSmall,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant
                                        )
                                    }
                                }
                            }

                            val authMap = resources
                                .filter { it.url.isNotBlank() }
                                .mapIndexed { idx, r -> idx to r.auth }
                                .toMap()
                            Button(
                                onClick = {
                                    onSaveAndInstall(
                                        finalManifest,
                                        authMap,
                                        iconFiles,
                                        savedTileIdForExport ?: existingTileId,
                                        isBandConnected
                                    ) { id ->
                                        savedTileIdForExport = id
                                    }
                                    onDismiss()
                                },
                                modifier = Modifier.fillMaxWidth()
                            ) {
                                Icon(
                                    if (isBandConnected) Icons.Default.Watch else Icons.Default.Save,
                                    contentDescription = null,
                                    modifier = Modifier.size(18.dp)
                                )
                                Spacer(modifier = Modifier.width(8.dp))
                                Text(
                                    if (isBandConnected) "Save & Install to Band"
                                    else "Save Tile (Connect Band to Install)"
                                )
                            }

                            OutlinedButton(
                                onClick = {
                                    onSaveAndInstall(finalManifest, authMap, iconFiles, savedTileIdForExport, false) { id ->
                                        savedTileIdForExport = id
                                        onExportZip(id)
                                    }
                                },
                                modifier = Modifier.fillMaxWidth()
                            ) {
                                Icon(Icons.Default.FileUpload, contentDescription = null, modifier = Modifier.size(18.dp))
                                Spacer(modifier = Modifier.width(8.dp))
                                Text("Export as .webtile Archive")
                            }
                        }
                    }
                }

                // Bottom Wizard Navigation Bar
                HorizontalDivider()
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp, vertical = 10.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    if (step > 1) {
                        OutlinedButton(onClick = { step -= 1 }) {
                            Text("Previous")
                        }
                    } else {
                        TextButton(onClick = onDismiss) {
                            Text("Cancel")
                        }
                    }

                    if (step < 5) {
                        Button(
                            onClick = { step += 1 },
                            enabled = when (step) {
                                1 -> pages.isNotEmpty()
                                2 -> resources.any { it.url.isNotBlank() }
                                else -> true
                            }
                        ) {
                            Text(if (step == 4) "Review" else "Next")
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun DataTreeNodeView(
    node: WebTileDataTreeNode,
    depth: Int,
    onPickNode: (WebTileDataTreeNode) -> Unit
) {
    var expanded by remember(node.expression, node.label) { mutableStateOf(depth < 2) }
    val hasChildren = node.children.isNotEmpty()
    val isLeafSelectable = node.sampleValue != null

    Column(modifier = Modifier.padding(start = (depth * 12).dp)) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(4.dp))
                .clickable {
                    if (isLeafSelectable) onPickNode(node)
                    else if (hasChildren) expanded = !expanded
                }
                .padding(vertical = 4.dp, horizontal = 4.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            if (hasChildren) {
                Icon(
                    imageVector = if (expanded) Icons.Default.ArrowDropDown else Icons.AutoMirrored.Filled.KeyboardArrowRight,
                    contentDescription = null,
                    modifier = Modifier
                        .size(18.dp)
                        .clickable { expanded = !expanded }
                )
            } else {
                Spacer(modifier = Modifier.width(18.dp))
            }

            Text(
                text = node.label,
                style = MaterialTheme.typography.bodySmall,
                fontWeight = if (hasChildren) FontWeight.SemiBold else FontWeight.Medium,
                fontFamily = FontFamily.Monospace,
                color = if (isLeafSelectable) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface
            )

            if (node.sampleValue != null) {
                Text(
                    text = " = ${node.sampleValue}",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f)
                )
            }
        }

        if (hasChildren && expanded) {
            node.children.forEach { child ->
                DataTreeNodeView(node = child, depth = depth + 1, onPickNode = onPickNode)
            }
        }
    }
}

// ─── .WEBTILE IMPORT PREVIEW DIALOG ─────────────────────────────────────────

@Composable
fun WebTileImportDialog(
    importResult: WebTileImportResult,
    isBandConnected: Boolean,
    onDismiss: () -> Unit,
    onInstallNow: () -> Unit,
    onEditInBuilder: () -> Unit
) {
    val manifest = importResult.manifest
    val accentColor = remember(manifest.tileTheme) {
        manifest.tileTheme?.toBandThemeColors()?.highlight?.let { Color(0xFF000000.toInt() or it) }
            ?: DEFAULT_BAND_ACCENT
    }
    val iconBmp = remember(importResult) {
        val path = manifest.primaryTileIconPath()
        val match = importResult.extractedFiles.entries.firstOrNull {
            it.key.equals(path, ignoreCase = true)
        }?.value
        WebTileIconCodec.decodePngBytes(match)
    }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Import Web Tile") },
        text = {
            Column(
                modifier = Modifier.verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    Box(
                        modifier = Modifier
                            .size(52.dp)
                            .clip(RoundedCornerShape(8.dp))
                            .background(accentColor),
                        contentAlignment = Alignment.Center
                    ) {
                        if (iconBmp != null) {
                            Image(
                                bitmap = iconBmp.asImageBitmap(),
                                contentDescription = null,
                                colorFilter = ColorFilter.tint(Color.White),
                                modifier = Modifier.size(36.dp)
                            )
                        } else {
                            Icon(Icons.Default.Extension, contentDescription = null, tint = Color.White)
                        }
                    }
                    Column {
                        Text(manifest.name, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
                        if (manifest.author.isNotBlank()) {
                            Text("by ${manifest.author}", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                        Text(
                            "${manifest.resources.size} source(s) • ${manifest.pages.size} page(s) • every ${manifest.clampedRefreshMinutes()}m",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }

                if (manifest.description.isNotBlank()) {
                    Text(manifest.description, style = MaterialTheme.typography.bodySmall)
                }

                if (manifest.resources.isNotEmpty()) {
                    Text("Data URL(s):", style = MaterialTheme.typography.labelMedium, fontWeight = FontWeight.SemiBold)
                    manifest.resources.forEach { res ->
                        Text(
                            text = "• [${res.style.wireValue}] ${res.url}",
                            style = MaterialTheme.typography.bodySmall,
                            fontFamily = FontFamily.Monospace,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                }

                if (importResult.warnings.isNotEmpty()) {
                    Card(colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.tertiaryContainer)) {
                        Column(modifier = Modifier.padding(10.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                            Text("Heads up:", style = MaterialTheme.typography.labelMedium, fontWeight = FontWeight.Bold)
                            importResult.warnings.forEach { w ->
                                Text("• $w", style = MaterialTheme.typography.bodySmall)
                            }
                        }
                    }
                }
            }
        },
        confirmButton = {
            Button(onClick = onInstallNow) {
                Text(if (isBandConnected) "Install to Band" else "Save Tile")
            }
        },
        dismissButton = {
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                TextButton(onClick = onDismiss) { Text("Cancel") }
                OutlinedButton(onClick = onEditInBuilder) { Text("Edit in Builder") }
            }
        }
    )
}
