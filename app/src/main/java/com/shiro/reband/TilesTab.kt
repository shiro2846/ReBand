@file:Suppress("FunctionName")

package com.shiro.reband

import android.Manifest
import android.content.Context
import android.graphics.BitmapFactory
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.*
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.vector.ImageVector
import kotlinx.coroutines.launch
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.shiro.reband.ui.theme.*
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.UUID

@Composable
fun TilesTab(viewModel: BandViewModel) {
    val context = LocalContext.current
    val isConnected by viewModel.isConnected.collectAsState()
    val managedTiles by viewModel.managedTiles.collectAsState()
    val currentDeviceAddress by viewModel.currentDeviceAddress.collectAsState()
    val currentDeviceName by viewModel.currentDeviceName.collectAsState()
    val knownDeviceAddresses by viewModel.knownDeviceAddresses.collectAsState()
    val tileStripCapacity by viewModel.tileStripCapacity.collectAsState()
    val tileStripAllocatedCapacity by viewModel.tileStripAllocatedCapacity.collectAsState()
    val isStripSyncing by viewModel.isStripSyncing.collectAsState()
    val isLoadingTiles by viewModel.isLoadingTiles.collectAsState()
    val hasPendingChanges by viewModel.hasPendingTileChanges.collectAsState()
    val statusMessage by viewModel.tileOperationStatus.collectAsState()
    val bandClass by viewModel.bandClass.collectAsState()
    val userSettings by viewModel.userSettings.collectAsState()
    val liveSettings by viewModel.liveTilesSettings.collectAsState()
    val latestWeather by viewModel.latestWeatherForecast.collectAsState()
    val upcomingEvents by viewModel.upcomingCalendarEvents.collectAsState()
    val isSyncingWeather by viewModel.isSyncingWeather.collectAsState()
    val weatherSyncStatus by viewModel.weatherSyncStatus.collectAsState()
    val isSyncingCalendar by viewModel.isSyncingCalendar.collectAsState()
    val calendarSyncStatus by viewModel.calendarSyncStatus.collectAsState()
    val isSyncingQuickReplies by viewModel.isSyncingQuickReplies.collectAsState()
    val quickReplyStatus by viewModel.quickReplyStatus.collectAsState()
    val webTiles by viewModel.webTiles.collectAsState()
    val webTileStatus by viewModel.webTileStatusMessage.collectAsState()
    val isWebTileBusy by viewModel.isWebTileBusy.collectAsState()
    val scope = rememberCoroutineScope()

    val effectiveCapacity = if (tileStripCapacity > 0) tileStripCapacity else bandClass.maxTiles

    var showCustomInstaller by remember { mutableStateOf(false) }
    var showWebTileBuilder by remember { mutableStateOf(false) }
    var editingWebTileRecord by remember { mutableStateOf<WebTileRecord?>(null) }
    var importedWebTileForBuilder by remember { mutableStateOf<WebTileImportResult?>(null) }
    var pendingImportPreview by remember { mutableStateOf<WebTileImportResult?>(null) }
    var pendingExportTileId by remember { mutableStateOf<UUID?>(null) }
    var webTileToDelete by remember { mutableStateOf<WebTileSummary?>(null) }

    val webTileImportLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.OpenDocument()
    ) { uri ->
        if (uri != null) {
            scope.launch {
                val res = viewModel.importWebTileFromUri(uri)
                res.fold(
                    onSuccess = { imported -> pendingImportPreview = imported },
                    onFailure = { err -> viewModel.webTileStatusMessage.value = "Import failed: ${err.message}" }
                )
            }
        }
    }

    val webTileExportLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.CreateDocument("application/zip")
    ) { uri ->
        val targetId = pendingExportTileId
        pendingExportTileId = null
        if (uri != null && targetId != null) {
            viewModel.exportWebTileToUri(targetId, uri)
        }
    }
    var showDeviceDropdown by remember { mutableStateOf(false) }
    var showResetDialog by remember { mutableStateOf(false) }
    var tileToDelete by remember { mutableStateOf<BandTileItem?>(null) }
    var starbucksEditTile by remember { mutableStateOf<BandTileItem?>(null) }
    var tileSettingsTarget by remember { mutableStateOf<BandTileItem?>(null) }
    var showWeatherDialog by remember { mutableStateOf(false) }
    var showCalendarDialog by remember { mutableStateOf(false) }
    var showQuickRepliesDialog by remember { mutableStateOf(false) }
    var showStarbucksDialog by remember { mutableStateOf(false) }
    var showLoyaltyCardsDialog by remember { mutableStateOf(false) }
    var showFinanceDialog by remember { mutableStateOf(false) }
    var showGolfCoursesDialog by remember { mutableStateOf(false) }
    val savedStarbucksCardNumber by viewModel.starbucksCardNumber.collectAsState()
    val loyaltyCards by viewModel.loyaltyCards.collectAsState()
    val financeConfig by viewModel.financeTileConfig.collectAsState()
    val isSyncingFinance by viewModel.isSyncingFinance.collectAsState()
    var hasCalendarPermission by remember {
        mutableStateOf(BandCalendarSyncEngine.hasCalendarPermission(context))
    }

    val calendarPermissionLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { granted ->
        hasCalendarPermission = granted
        if (granted) {
            viewModel.refreshUpcomingCalendarPreview()
            if (isConnected) viewModel.syncCalendarNow()
        }
    }

    LaunchedEffect(hasCalendarPermission) {
        if (hasCalendarPermission) {
            viewModel.refreshUpcomingCalendarPreview()
        }
    }

    val prefs = remember { context.getSharedPreferences("band2_tile_prefs", Context.MODE_PRIVATE) }
    var starbucksCardNumber by remember {
        mutableStateOf(prefs.getString("starbucks_card_number", "6044 1234 5678 9012") ?: "6044 1234 5678 9012")
    }

    val activeTiles = remember(managedTiles) {
        managedTiles
            .filter { it.isEnabled && !it.tileId.toString().startsWith("deadbea7", ignoreCase = true) && !it.name.equals("Bad Data.", ignoreCase = true) }
            .distinctBy { it.tileId }
            .sortedBy { it.orderIndex }
    }
    val inactiveTiles = remember(managedTiles, activeTiles) {
        val activeIds = activeTiles.map { it.tileId }.toSet()
        managedTiles
            .filter { !it.isEnabled && it.tileId !in activeIds && !it.tileId.toString().startsWith("deadbea7", ignoreCase = true) && !it.name.equals("Bad Data.", ignoreCase = true) }
            .distinctBy { it.tileId }
            .sortedWith(
                compareBy<BandTileItem> { !it.isBuiltIn && it.tileId != BandTileInstaller.MUSIC_TILE_ID }.thenBy { it.name }
            )
    }

    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 12.dp, bottom = 110.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp)
    ) {
        // ─── 1. STRIP CAPACITY, DEVICE SWITCHER & SYNC CONTROLS ────────────
        item {
            FluentCard(modifier = Modifier.fillMaxWidth()) {
                Column(modifier = Modifier.padding(16.dp)) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Text(
                                    "Tile Strip",
                                    style = MaterialTheme.typography.titleMedium,
                                    fontWeight = FontWeight.Bold
                                )
                                if (knownDeviceAddresses.size > 1) {
                                    Spacer(modifier = Modifier.width(6.dp))
                                    TextButton(
                                        onClick = { showDeviceDropdown = true },
                                        contentPadding = PaddingValues(horizontal = 6.dp, vertical = 0.dp)
                                    ) {
                                        Text(
                                            currentDeviceName ?: bandClass.displayName,
                                            style = MaterialTheme.typography.labelMedium,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis
                                        )
                                        Icon(Icons.Default.ArrowDropDown, contentDescription = "Switch Band Profile", modifier = Modifier.size(18.dp))
                                    }
                                }
                            }
                            Text(
                                "${activeTiles.size} of $effectiveCapacity active slots used",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }

                        val remaining = (effectiveCapacity - activeTiles.size).coerceAtLeast(0)
                        FluentStatusBadge(
                            text = "$remaining free",
                            accent = when {
                                remaining == 0 -> EnvoyHeartRate
                                remaining <= 2 -> EnvoyWarning
                                else -> EnvoyPrimaryLight
                            }
                        )
                    }

                    if (knownDeviceAddresses.size > 1) {
                        DropdownMenu(
                            expanded = showDeviceDropdown,
                            onDismissRequest = { showDeviceDropdown = false }
                        ) {
                            Text(
                                "Select Band Profile:",
                                style = MaterialTheme.typography.labelSmall,
                                modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp)
                            )
                            knownDeviceAddresses.forEach { addr ->
                                DropdownMenuItem(
                                    text = {
                                        Text(
                                            addr,
                                            fontFamily = FontFamily.Monospace,
                                            fontWeight = if (addr == currentDeviceAddress) FontWeight.Bold else FontWeight.Normal
                                        )
                                    },
                                    onClick = {
                                        viewModel.selectDeviceForTiles(addr)
                                        showDeviceDropdown = false
                                    },
                                    leadingIcon = {
                                        if (addr == currentDeviceAddress) {
                                            Icon(FluentIcons.Check, contentDescription = null, tint = MaterialTheme.colorScheme.primary)
                                        }
                                    }
                                )
                            }
                        }
                    }

                    Spacer(modifier = Modifier.height(10.dp))

                    val progress = (activeTiles.size.toFloat() / effectiveCapacity.coerceAtLeast(1).toFloat()).coerceIn(0f, 1f)
                    LinearProgressIndicator(
                        progress = { progress },
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(5.dp)
                            .clip(CircleShape),
                        color = when {
                            activeTiles.size >= effectiveCapacity -> EnvoyHeartRate
                            activeTiles.size >= effectiveCapacity - 2 -> EnvoyWarning
                            else -> EnvoyPrimaryLight
                        },
                        trackColor = FluentStrokeSubtle
                    )

                    if (statusMessage != null) {
                        Spacer(modifier = Modifier.height(10.dp))
                        Surface(
                            shape = RoundedCornerShape(8.dp),
                            color = MaterialTheme.colorScheme.surfaceVariant,
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Row(
                                modifier = Modifier.padding(8.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Icon(
                                    FluentIcons.Info,
                                    contentDescription = null,
                                    modifier = Modifier.size(16.dp),
                                    tint = MaterialTheme.colorScheme.primary
                                )
                                Spacer(modifier = Modifier.width(8.dp))
                                Text(
                                    statusMessage ?: "",
                                    style = MaterialTheme.typography.bodySmall,
                                    modifier = Modifier.weight(1f)
                                )
                            }
                        }
                    }

                    Spacer(modifier = Modifier.height(14.dp))

                    // Action Buttons Row
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Button(
                            onClick = { viewModel.syncTileStripToBand() },
                            modifier = Modifier.weight(1.4f),
                            enabled = isConnected && !isStripSyncing && effectiveCapacity > 0,
                            shape = RoundedCornerShape(8.dp),
                            colors = if (hasPendingChanges) ButtonDefaults.buttonColors(
                                containerColor = MaterialTheme.colorScheme.primary
                            ) else ButtonDefaults.buttonColors()
                        ) {
                            if (isStripSyncing) {
                                CircularProgressIndicator(
                                    modifier = Modifier.size(16.dp),
                                    color = MaterialTheme.colorScheme.onPrimary,
                                    strokeWidth = 2.dp
                                )
                                Spacer(modifier = Modifier.width(8.dp))
                                Text("Syncing…", maxLines = 1)
                            } else {
                                Icon(Icons.Default.Sync, contentDescription = null, modifier = Modifier.size(16.dp))
                                Spacer(modifier = Modifier.width(6.dp))
                                Text(if (hasPendingChanges) "Apply" else "In Sync", maxLines = 1)
                            }
                        }

                        OutlinedButton(
                            onClick = { viewModel.refreshTilesFromBand() },
                            modifier = Modifier.weight(1f),
                            enabled = isConnected && !isLoadingTiles,
                            shape = RoundedCornerShape(8.dp)
                        ) {
                            if (isLoadingTiles) {
                                CircularProgressIndicator(
                                    modifier = Modifier.size(16.dp),
                                    strokeWidth = 2.dp
                                )
                            } else {
                                Icon(FluentIcons.Refresh, contentDescription = null, modifier = Modifier.size(16.dp))
                                Spacer(modifier = Modifier.width(4.dp))
                                Text("Read", maxLines = 1)
                            }
                        }

                        TextButton(
                            onClick = { showResetDialog = true },
                            enabled = isConnected,
                            contentPadding = PaddingValues(horizontal = 8.dp, vertical = 6.dp)
                        ) {
                            Text("Reset", maxLines = 1, color = if (isConnected) EnvoyTextSecondary else EnvoyTextMuted)
                        }
                    }
                }
            }
        }

        // ─── 2. ACTIVE HOME STRIP LIST (REORDERABLE & TOGGLEABLE) ───────────
        item {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        "Active Carousel Strip (${activeTiles.size})",
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.Bold
                    )
                    Text(
                        "Order on Band from left to right. Tap arrows to rearrange.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }

                TextButton(
                    onClick = { showCustomInstaller = !showCustomInstaller },
                    contentPadding = PaddingValues(horizontal = 8.dp, vertical = 4.dp)
                ) {
                    Icon(if (showCustomInstaller) Icons.Default.ExpandLess else Icons.Default.Add, contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(modifier = Modifier.width(4.dp))
                    Text(if (showCustomInstaller) "Close" else "Add Custom", maxLines = 1, softWrap = false)
                }
            }
        }

        // Custom installer card when expanded
        if (showCustomInstaller) {
            item {
                CustomTileInstallerCard(
                    viewModel = viewModel,
                    bandClass = bandClass,
                    activeTileCount = activeTiles.size,
                    maxCapacity = effectiveCapacity,
                    starbucksCardNumber = starbucksCardNumber,
                    onStarbucksCardChange = { starbucksCardNumber = it; prefs.edit().putString("starbucks_card_number", it).apply() },
                    onInstalled = { showCustomInstaller = false }
                )
            }
        }

        if (activeTiles.isEmpty()) {
            item {
                FluentCard(modifier = Modifier.fillMaxWidth()) {
                    Box(modifier = Modifier.padding(20.dp).fillMaxWidth(), contentAlignment = Alignment.Center) {
                        Text(
                            if (inactiveTiles.isEmpty()) {
                                "Connect your Band and tap Read to load your tile strip."
                            } else {
                                "No active tiles. Turn on apps from the Available list below or tap Reset."
                            },
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
            }
        } else {
            itemsIndexed(activeTiles, key = { _, tile -> "active_${tile.tileId}" }) { index, tile ->
                ActiveTileRow(
                    tile = tile,
                    index = index,
                    totalActive = activeTiles.size,
                    onMoveUp = { viewModel.moveTile(tile.tileId, moveUp = true) },
                    onMoveDown = { viewModel.moveTile(tile.tileId, moveUp = false) },
                    onToggleOff = { viewModel.toggleTile(tile.tileId) },
                    onEditStarbucks = { starbucksEditTile = tile },
                    onDeleteCustom = { tileToDelete = tile },
                    onOpenSettings = { tileSettingsTarget = tile }
                )
            }
        }

        // ─── 3. AVAILABLE / DISABLED APPS (INVENTORY) ────────────────────────
        if (activeTiles.isNotEmpty() || inactiveTiles.isNotEmpty()) {
            item {
                Spacer(modifier = Modifier.height(4.dp))
                Column {
                    Text(
                        "Available Apps (${inactiveTiles.size})",
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.Bold
                    )
                    Text(
                        "Toggle ON to display on your Band home screen carousel.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }

            if (inactiveTiles.isEmpty()) {
                item {
                    FluentCard(modifier = Modifier.fillMaxWidth()) {
                        Box(modifier = Modifier.padding(16.dp).fillMaxWidth(), contentAlignment = Alignment.Center) {
                            Text(
                                "All available stock and custom apps are currently enabled.",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }
                }
            } else {
                itemsIndexed(inactiveTiles, key = { _, tile -> "inactive_${tile.tileId}" }) { _, tile ->
                    InactiveTileRow(
                        tile = tile,
                        canEnable = activeTiles.size < effectiveCapacity,
                        onToggleOn = { viewModel.toggleTile(tile.tileId) },
                        onDeleteCustom = { tileToDelete = tile }
                    )
                }
            }
        }

        // ─── 4. LIVE BUILT-IN TILES (WEATHER, CALENDAR, QUICK REPLIES) ──────
        item {
            LiveBuiltInTilesCard(
                isConnected = isConnected,
                liveSettings = liveSettings,
                latestWeather = latestWeather,
                upcomingEventCount = upcomingEvents.size,
                hasCalendarPermission = hasCalendarPermission,
                isSyncingWeather = isSyncingWeather,
                isSyncingCalendar = isSyncingCalendar,
                quickReplyStatus = quickReplyStatus,
                onOpenWeather = { showWeatherDialog = true },
                onQuickSyncWeather = { viewModel.syncWeatherNow() },
                onOpenCalendar = {
                    if (hasCalendarPermission) viewModel.refreshUpcomingCalendarPreview()
                    showCalendarDialog = true
                },
                onQuickSyncCalendar = {
                    if (!hasCalendarPermission) {
                        calendarPermissionLauncher.launch(Manifest.permission.READ_CALENDAR)
                    } else {
                        viewModel.syncCalendarNow()
                    }
                },
                onOpenQuickReplies = { showQuickRepliesDialog = true },
                onUpgradeMusic = { viewModel.upgradeMusicTile() },
                starbucksSubtitle = if (savedStarbucksCardNumber.isNotBlank()) "Card ending in ${savedStarbucksCardNumber.takeLast(4)}" else "Add 16-digit Starbucks barcode",
                loyaltySubtitle = if (loyaltyCards.isNotEmpty()) "${loyaltyCards.size} card${if (loyaltyCards.size == 1) "" else "s"} saved (separate tile)" else "Up to 8 gym/store barcodes",
                financeSubtitle = financeConfig.lastSummary.ifBlank {
                    if (financeConfig.apiKey.isNotBlank() || financeConfig.customUrl.isNotBlank()) "${financeConfig.provider.label} · ${financeConfig.parsedSymbols().joinToString(", ")}"
                    else "Configure your stock API key"
                },
                isSyncingFinance = isSyncingFinance,
                onOpenStarbucks = { showStarbucksDialog = true },
                onOpenLoyaltyCards = { showLoyaltyCardsDialog = true },
                onOpenFinance = { showFinanceDialog = true },
                onQuickSyncFinance = { viewModel.syncFinanceTileNow() }
            )
        }

        // ─── 5. WEB TILES BUILDER & IMPORTER HUB ────────────────────────────
        item {
            WebTilesHubCard(
                webTiles = webTiles,
                storage = viewModel.webTileManager.storage,
                isBandConnected = isConnected,
                isBusy = isWebTileBusy,
                statusMessage = webTileStatus,
                onCreateNew = {
                    editingWebTileRecord = null
                    importedWebTileForBuilder = null
                    showWebTileBuilder = true
                },
                onImportFile = {
                    webTileImportLauncher.launch(arrayOf("application/zip", "application/octet-stream", "*/*"))
                },
                onRefresh = { viewModel.refreshWebTileNow(it) },
                onInstall = { viewModel.installSavedWebTile(it) },
                onEdit = { tileId ->
                    editingWebTileRecord = viewModel.loadWebTileRecord(tileId)
                    importedWebTileForBuilder = null
                    showWebTileBuilder = true
                },
                onExport = { tileId, name ->
                    pendingExportTileId = tileId
                    val slug = name.lowercase().replace(Regex("[^a-z0-9]+"), "_").trim('_').ifBlank { "tile" }
                    webTileExportLauncher.launch("$slug.webtile")
                },
                onDelete = { webTileToDelete = it }
            )
        }
    }

    // ─── DIALOGS ────────────────────────────────────────────────────────────

    // Confirm Reset to Defaults Dialog
    if (showResetDialog) {
        AlertDialog(
            onDismissRequest = { showResetDialog = false },
            icon = { Icon(Icons.Default.RestartAlt, contentDescription = null) },
            title = { Text("Reset to Default Tiles?") },
            text = {
                Text("This will load the factory default tile layout from the connected Band and mark layout changes as pending.")
            },
            confirmButton = {
                Button(onClick = {
                    viewModel.resetDefaultStripLayout()
                    showResetDialog = false
                }) {
                    Text("Reset Layout")
                }
            },
            dismissButton = {
                OutlinedButton(onClick = { showResetDialog = false }) {
                    Text("Cancel")
                }
            }
        )
    }

    // Confirm Delete Web Tile Dialog
    webTileToDelete?.let { tile ->
        AlertDialog(
            onDismissRequest = { webTileToDelete = null },
            icon = { Icon(Icons.Default.Delete, contentDescription = null, tint = MaterialTheme.colorScheme.error) },
            title = { Text("Delete Web Tile?") },
            text = {
                Text(
                    if (tile.installedOnCurrentBand) {
                        "Delete \"${tile.name}\" from ReBand and remove it from the connected Band?"
                    } else {
                        "Delete saved Web Tile \"${tile.name}\" from ReBand?"
                    }
                )
            },
            confirmButton = {
                Button(
                    onClick = {
                        viewModel.deleteWebTile(tile.tileId)
                        webTileToDelete = null
                    },
                    colors = ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.error)
                ) {
                    Text("Delete")
                }
            },
            dismissButton = {
                OutlinedButton(onClick = { webTileToDelete = null }) {
                    Text("Cancel")
                }
            }
        )
    }

    // .webtile Import Preview Dialog
    pendingImportPreview?.let { imported ->
        WebTileImportDialog(
            importResult = imported,
            isBandConnected = isConnected,
            onDismiss = { pendingImportPreview = null },
            onInstallNow = {
                viewModel.saveWebTile(
                    manifest = imported.manifest,
                    resourceAuth = emptyMap(),
                    iconFiles = imported.extractedFiles,
                    existingTileId = null,
                    installNow = isConnected
                )
                pendingImportPreview = null
            },
            onEditInBuilder = {
                editingWebTileRecord = null
                importedWebTileForBuilder = imported
                pendingImportPreview = null
                showWebTileBuilder = true
            }
        )
    }

    // 4-Step Multi-Source / Multi-Page Web Tile Builder Wizard
    if (showWebTileBuilder) {
        WebTileBuilderDialog(
            initialRecord = editingWebTileRecord,
            initialImport = importedWebTileForBuilder,
            storage = viewModel.webTileManager.storage,
            isBandConnected = isConnected,
            onDismiss = {
                showWebTileBuilder = false
                editingWebTileRecord = null
                importedWebTileForBuilder = null
            },
            onFetchResource = { url, style, auth ->
                viewModel.fetchWebTileResource(url, style, auth)
            },
            onSaveAndInstall = { manifest, authMap, iconFiles, existingId, installNow, onSaved ->
                viewModel.saveWebTile(
                    manifest = manifest,
                    resourceAuth = authMap,
                    iconFiles = iconFiles,
                    existingTileId = existingId,
                    installNow = installNow,
                    onSaved = onSaved
                )
            },
            onExportZip = { tileId ->
                val rec = viewModel.loadWebTileRecord(tileId)
                val slug = (rec?.manifest?.name ?: "tile").lowercase().replace(Regex("[^a-z0-9]+"), "_").trim('_').ifBlank { "tile" }
                pendingExportTileId = tileId
                webTileExportLauncher.launch("$slug.webtile")
            }
        )
    }

    // Confirm Delete Custom Tile Dialog
    tileToDelete?.let { tile ->
        AlertDialog(
            onDismissRequest = { tileToDelete = null },
            icon = { Icon(Icons.Default.Delete, contentDescription = null, tint = MaterialTheme.colorScheme.error) },
            title = { Text("Delete Custom Tile?") },
            text = {
                Text("Do you want to permanently remove \"${tile.name}\" from the Band and this device's inventory?")
            },
            confirmButton = {
                Button(
                    onClick = {
                        viewModel.removeCustomTile(tile.tileId)
                        tileToDelete = null
                    },
                    colors = ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.error)
                ) {
                    Text("Remove")
                }
            },
            dismissButton = {
                OutlinedButton(onClick = { tileToDelete = null }) {
                    Text("Cancel")
                }
            }
        )
    }

    // Starbucks Card Barcode Quick Edit Dialog
    starbucksEditTile?.let { tile ->
        var cardInput by remember { mutableStateOf(starbucksCardNumber) }
        AlertDialog(
            onDismissRequest = { starbucksEditTile = null },
            icon = { Icon(Icons.Default.LocalCafe, contentDescription = null, tint = Color(0xFF00704A)) },
            title = { Text("Update Starbucks Card Barcode") },
            text = {
                Column {
                    Text(
                        "Enter your 16-digit Starbucks Card number. The PDF417 barcode and formatted number will be sent to the Band.",
                        style = MaterialTheme.typography.bodySmall
                    )
                    Spacer(modifier = Modifier.height(12.dp))
                    OutlinedTextField(
                        value = cardInput,
                        onValueChange = { cardInput = it },
                        label = { Text("Starbucks Card Number") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth()
                    )
                }
            },
            confirmButton = {
                Button(
                    onClick = {
                        val clean = cardInput.filter { it.isDigit() || it.isLetter() }
                        starbucksCardNumber = clean
                        prefs.edit().putString("starbucks_card_number", clean).apply()
                        viewModel.updateStarbucksCard(clean, tile.tileId)
                        starbucksEditTile = null
                    },
                    colors = ButtonDefaults.buttonColors(containerColor = Color(0xFF00704A))
                ) {
                    Text("Send to Band")
                }
            },
            dismissButton = {
                OutlinedButton(onClick = { starbucksEditTile = null }) {
                    Text("Cancel")
                }
            }
        )
    }

    // Weather Tile Configuration & Sync Dialog
    if (showWeatherDialog) {
        WeatherTileConfigDialog(
            isConnected = isConnected,
            settings = liveSettings,
            tempMetric = userSettings.tempMetric,
            latestForecast = latestWeather,
            isSyncing = isSyncingWeather,
            statusMessage = weatherSyncStatus,
            onUpdateSettings = { viewModel.updateLiveTilesSettings(it) },
            onSyncNow = { cityOverride, uploadLayouts ->
                viewModel.syncWeatherNow(manualCityOverride = cityOverride, uploadLayoutsAndIcons = uploadLayouts)
            },
            onDismiss = { showWeatherDialog = false }
        )
    }

    // Calendar Tile Configuration & Sync Dialog
    if (showCalendarDialog) {
        CalendarTileConfigDialog(
            isConnected = isConnected,
            settings = liveSettings,
            hasPermission = hasCalendarPermission,
            upcomingEvents = upcomingEvents,
            use24HourClock = userSettings.use24HourClock,
            isSyncing = isSyncingCalendar,
            statusMessage = calendarSyncStatus,
            onRequestPermission = {
                calendarPermissionLauncher.launch(Manifest.permission.READ_CALENDAR)
            },
            onUpdateSettings = { transform ->
                viewModel.updateLiveTilesSettings(transform)
                if (hasCalendarPermission) viewModel.refreshUpcomingCalendarPreview()
            },
            onSyncNow = { viewModel.syncCalendarNow() },
            onDismiss = { showCalendarDialog = false }
        )
    }

    // Quick Replies (Call + Message) Editor Dialog
    if (showQuickRepliesDialog) {
        QuickRepliesConfigDialog(
            isConnected = isConnected,
            settings = liveSettings,
            isSyncing = isSyncingQuickReplies,
            statusMessage = quickReplyStatus,
            onSaveAndSync = { callList, smsList ->
                viewModel.saveQuickReplies(callList, smsList)
            },
            onReadFromBand = { viewModel.readQuickRepliesFromBand() },
            onDismiss = { showQuickRepliesDialog = false }
        )
    }

    if (showStarbucksDialog) {
        StarbucksCardDialog(viewModel = viewModel, onDismiss = { showStarbucksDialog = false })
    }

    if (showLoyaltyCardsDialog) {
        LoyaltyCardsDialog(viewModel = viewModel, onDismiss = { showLoyaltyCardsDialog = false })
    }

    if (showFinanceDialog) {
        FinanceTileDialog(viewModel = viewModel, onDismiss = { showFinanceDialog = false })
    }

    if (showGolfCoursesDialog) {
        GolfCoursesDialog(viewModel = viewModel, onDismiss = { showGolfCoursesDialog = false })
    }

    // Per-Tile Settings Dialog (Notifications, Badging, Timeout, Contextual Actions)
    tileSettingsTarget?.let { tile ->
        PerTileSettingsDialog(
            tile = tile,
            isConnected = isConnected,
            onApplySettingsMask = { newMask ->
                viewModel.updateTileSettingsMask(tile.tileId, newMask)
                tileSettingsTarget = tile.copy(settingsMask = newMask)
            },
            onClearTile = {
                viewModel.clearTile(tile.tileId)
            },
            onOpenWeatherConfig = {
                tileSettingsTarget = null
                showWeatherDialog = true
            },
            onOpenCalendarConfig = {
                tileSettingsTarget = null
                if (hasCalendarPermission) viewModel.refreshUpcomingCalendarPreview()
                showCalendarDialog = true
            },
            onOpenQuickReplies = {
                tileSettingsTarget = null
                showQuickRepliesDialog = true
            },
            onEditStarbucks = {
                tileSettingsTarget = null
                showStarbucksDialog = true
            },
            onOpenLoyaltyCards = {
                tileSettingsTarget = null
                showLoyaltyCardsDialog = true
            },
            onOpenFinance = {
                tileSettingsTarget = null
                showFinanceDialog = true
            },
            onOpenGolf = {
                tileSettingsTarget = null
                showGolfCoursesDialog = true
            },
            onUpgradeMusic = {
                tileSettingsTarget = null
                viewModel.upgradeMusicTile()
            },
            onDismiss = { tileSettingsTarget = null }
        )
    }
}

// ─── LIVE BUILT-IN TILES CARD ────────────────────────────────────────────────

@Composable
private fun LiveBuiltInTilesCard(
    isConnected: Boolean,
    liveSettings: BandLiveTilesSettings,
    latestWeather: BandWeatherForecast?,
    upcomingEventCount: Int,
    hasCalendarPermission: Boolean,
    isSyncingWeather: Boolean,
    isSyncingCalendar: Boolean,
    quickReplyStatus: String?,
    onOpenWeather: () -> Unit,
    onQuickSyncWeather: () -> Unit,
    onOpenCalendar: () -> Unit,
    onQuickSyncCalendar: () -> Unit,
    onOpenQuickReplies: () -> Unit,
    onUpgradeMusic: () -> Unit,
    starbucksSubtitle: String,
    loyaltySubtitle: String,
    financeSubtitle: String,
    isSyncingFinance: Boolean,
    onOpenStarbucks: () -> Unit,
    onOpenLoyaltyCards: () -> Unit,
    onOpenFinance: () -> Unit,
    onQuickSyncFinance: () -> Unit
) {
    FluentCard(modifier = Modifier.fillMaxWidth(), shape = RoundedCornerShape(12.dp)) {
        Column(
            modifier = Modifier.padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column {
                    Text(
                        "Live Built-in Tiles",
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.Bold
                    )
                    Text(
                        "Weather, Calendar & wrist Quick Replies",
                        style = MaterialTheme.typography.bodySmall,
                        color = EnvoyTextSecondary
                    )
                }
            }

            HorizontalDivider(color = FluentStrokeSubtle)

            val weatherSubtitle = when {
                latestWeather != null -> latestWeather.summaryText
                liveSettings.lastWeatherSummary.isNotBlank() -> liveSettings.lastWeatherSummary
                liveSettings.weatherLocationName.isNotBlank() -> "${liveSettings.weatherLocationName} · Not synced yet"
                liveSettings.weatherUseGps -> "Uses device location (Open-Meteo)"
                else -> "Tap to choose a city"
            }
            LiveTileSummaryRow(
                icon = Icons.Default.Cloud,
                iconTint = Color(0xFF4FC3F7),
                title = "Weather",
                subtitle = weatherSubtitle,
                actionLabel = if (isSyncingWeather) "Syncing…" else "Sync",
                actionEnabled = isConnected && !isSyncingWeather,
                onRowClick = onOpenWeather,
                onActionClick = onQuickSyncWeather
            )

            HorizontalDivider(color = FluentStrokeSubtle)

            val calendarSubtitle = when {
                !hasCalendarPermission -> "Tap Allow to sync Android Calendar"
                liveSettings.lastCalendarSyncMillis > 0L ->
                    "$upcomingEventCount upcoming · synced ${BandUnitFormatter.formatRelativeAge(liveSettings.lastCalendarSyncMillis)}"
                else -> "$upcomingEventCount upcoming event${if (upcomingEventCount == 1) "" else "s"} ready"
            }
            LiveTileSummaryRow(
                icon = Icons.Default.CalendarMonth,
                iconTint = Color(0xFFBA8BFF),
                title = "Calendar",
                subtitle = calendarSubtitle,
                actionLabel = when {
                    !hasCalendarPermission -> "Allow"
                    isSyncingCalendar -> "Syncing…"
                    else -> "Sync"
                },
                actionEnabled = (!hasCalendarPermission) || (isConnected && !isSyncingCalendar),
                onRowClick = onOpenCalendar,
                onActionClick = onQuickSyncCalendar
            )

            HorizontalDivider(color = FluentStrokeSubtle)

            LiveTileSummaryRow(
                icon = Icons.Default.Quickreply,
                iconTint = EnvoyConnected,
                title = "Quick Replies",
                subtitle = quickReplyStatus ?: "4 Call · 4 Message canned replies",
                actionLabel = "Edit",
                actionEnabled = true,
                onRowClick = onOpenQuickReplies,
                onActionClick = onOpenQuickReplies
            )

            HorizontalDivider(color = FluentStrokeSubtle)

            val musicStatus by BandMediaManager.statusFlow.collectAsState()
            LiveTileSummaryRow(
                icon = Icons.Default.MusicNote,
                iconTint = Color(0xFF42A5F5),
                title = "Music Player",
                subtitle = musicStatus,
                actionLabel = "Upgrade",
                actionEnabled = isConnected,
                onRowClick = { if (isConnected) onUpgradeMusic() },
                onActionClick = onUpgradeMusic
            )

            HorizontalDivider(color = FluentStrokeSubtle)

            LiveTileSummaryRow(
                icon = Icons.Default.LocalCafe,
                iconTint = Color(0xFF00704A),
                title = "Starbucks Card",
                subtitle = starbucksSubtitle,
                actionLabel = "Edit",
                actionEnabled = true,
                onRowClick = onOpenStarbucks,
                onActionClick = onOpenStarbucks
            )

            HorizontalDivider(color = FluentStrokeSubtle)

            LiveTileSummaryRow(
                icon = Icons.Default.QrCode2,
                iconTint = Color(0xFFAB47BC),
                title = "Loyalty Cards",
                subtitle = loyaltySubtitle,
                actionLabel = "Manage",
                actionEnabled = true,
                onRowClick = onOpenLoyaltyCards,
                onActionClick = onOpenLoyaltyCards
            )

            HorizontalDivider(color = FluentStrokeSubtle)

            LiveTileSummaryRow(
                icon = Icons.Default.ShowChart,
                iconTint = Color(0xFF26A69A),
                title = "Finance / Stocks",
                subtitle = financeSubtitle,
                actionLabel = if (isSyncingFinance) "…" else "Sync",
                actionEnabled = !isSyncingFinance,
                onRowClick = onOpenFinance,
                onActionClick = onQuickSyncFinance
            )
        }
    }
}

@Composable
private fun LiveTileSummaryRow(
    icon: ImageVector,
    iconTint: Color,
    title: String,
    subtitle: String,
    actionLabel: String,
    actionEnabled: Boolean,
    onRowClick: () -> Unit,
    onActionClick: () -> Unit
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(8.dp))
            .clickable(onClick = onRowClick)
            .padding(vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Surface(
            shape = RoundedCornerShape(8.dp),
            color = iconTint.copy(alpha = 0.16f),
            modifier = Modifier.size(34.dp)
        ) {
            Box(contentAlignment = Alignment.Center) {
                Icon(icon, contentDescription = null, tint = iconTint, modifier = Modifier.size(18.dp))
            }
        }
        Spacer(modifier = Modifier.width(12.dp))
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = title,
                style = MaterialTheme.typography.bodyMedium,
                fontWeight = FontWeight.SemiBold,
                color = EnvoyTextPrimary
            )
            Text(
                text = subtitle,
                style = MaterialTheme.typography.labelSmall,
                color = EnvoyTextSecondary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }
        Spacer(modifier = Modifier.width(8.dp))
        FilledTonalButton(
            onClick = onActionClick,
            enabled = actionEnabled,
            shape = RoundedCornerShape(8.dp),
            contentPadding = PaddingValues(horizontal = 12.dp, vertical = 4.dp),
            modifier = Modifier.height(32.dp)
        ) {
            Text(actionLabel, style = MaterialTheme.typography.labelSmall, fontWeight = FontWeight.SemiBold)
        }
    }
}

@Composable
private fun WeatherTileConfigDialog(
    isConnected: Boolean,
    settings: BandLiveTilesSettings,
    tempMetric: Boolean,
    latestForecast: BandWeatherForecast?,
    isSyncing: Boolean,
    statusMessage: String?,
    onUpdateSettings: ((BandLiveTilesSettings) -> BandLiveTilesSettings) -> Unit,
    onSyncNow: (manualCityOverride: String?, uploadLayoutsAndIcons: Boolean) -> Unit,
    onDismiss: () -> Unit
) {
    var cityInput by remember(settings.weatherLocationName) { mutableStateOf(settings.weatherLocationName) }
    var useGps by remember(settings.weatherUseGps) { mutableStateOf(settings.weatherUseGps) }
    var autoSync by remember(settings.weatherEnabled) { mutableStateOf(settings.weatherEnabled) }

    AlertDialog(
        onDismissRequest = onDismiss,
        icon = { Icon(Icons.Default.Cloud, contentDescription = null, tint = Color(0xFF4FC3F7)) },
        title = { Text("Weather Tile") },
        text = {
            Column(
                modifier = Modifier.verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Text(
                    "Powered by Open-Meteo (no API key). Units follow your Profile setting (${if (tempMetric) "°C" else "°F"}).",
                    style = MaterialTheme.typography.bodySmall,
                    color = EnvoyTextSecondary
                )
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text("Auto-sync hourly", style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.Medium)
                        Text("Refreshes Weather tile on connect & every 60 min", style = MaterialTheme.typography.labelSmall, color = EnvoyTextSecondary)
                    }
                    Switch(
                        checked = autoSync,
                        onCheckedChange = { enabled ->
                            autoSync = enabled
                            onUpdateSettings { it.copy(weatherEnabled = enabled) }
                        }
                    )
                }
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text("Use device location", style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.Medium)
                        Text("Falls back to city name below if GPS unavailable", style = MaterialTheme.typography.labelSmall, color = EnvoyTextSecondary)
                    }
                    Switch(
                        checked = useGps,
                        onCheckedChange = { enabled ->
                            useGps = enabled
                            onUpdateSettings { it.copy(weatherUseGps = enabled) }
                        }
                    )
                }
                OutlinedTextField(
                    value = cityInput,
                    onValueChange = { cityInput = it },
                    label = { Text(if (useGps) "Fallback city (optional)" else "City name (e.g. Chicago)") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
                latestForecast?.let { fc ->
                    Surface(
                        shape = RoundedCornerShape(8.dp),
                        color = EnvoySurfaceElevated,
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Column(modifier = Modifier.padding(10.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                            Text(fc.summaryText, style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.SemiBold)
                            fc.daily.take(4).forEach { day ->
                                Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                                    Text(day.dayLabel, style = MaterialTheme.typography.labelSmall, color = EnvoyTextSecondary)
                                    Text(
                                        "${day.caption}  ${day.highTemp}° / ${day.lowTemp}°",
                                        style = MaterialTheme.typography.labelSmall,
                                        color = EnvoyTextPrimary
                                    )
                                }
                            }
                        }
                    }
                }
                statusMessage?.let {
                    Text(it, style = MaterialTheme.typography.labelSmall, color = EnvoyPrimaryLight)
                }
                TextButton(
                    onClick = {
                        val trimmed = cityInput.trim()
                        onUpdateSettings { it.copy(weatherLocationName = trimmed, weatherUseGps = useGps, weatherEnabled = autoSync) }
                        onSyncNow(if (!useGps && trimmed.isNotBlank()) trimmed else null, true)
                    },
                    enabled = isConnected && !isSyncing,
                    contentPadding = PaddingValues(0.dp)
                ) {
                    Text("Repair Weather layouts & icons + Sync", style = MaterialTheme.typography.labelSmall)
                }
            }
        },
        confirmButton = {
            Button(
                onClick = {
                    val trimmed = cityInput.trim()
                    onUpdateSettings { it.copy(weatherLocationName = trimmed, weatherUseGps = useGps, weatherEnabled = autoSync) }
                    onSyncNow(if (!useGps && trimmed.isNotBlank()) trimmed else null, false)
                },
                enabled = isConnected && !isSyncing
            ) {
                Text(if (isSyncing) "Syncing…" else "Sync Weather")
            }
        },
        dismissButton = {
            OutlinedButton(onClick = onDismiss) { Text("Close") }
        },
        containerColor = EnvoySurface
    )
}

@Composable
private fun CalendarTileConfigDialog(
    isConnected: Boolean,
    settings: BandLiveTilesSettings,
    hasPermission: Boolean,
    upcomingEvents: List<BandCalendarEvent>,
    use24HourClock: Boolean,
    isSyncing: Boolean,
    statusMessage: String?,
    onRequestPermission: () -> Unit,
    onUpdateSettings: ((BandLiveTilesSettings) -> BandLiveTilesSettings) -> Unit,
    onSyncNow: () -> Unit,
    onDismiss: () -> Unit
) {
    var autoSync by remember(settings.calendarEnabled) { mutableStateOf(settings.calendarEnabled) }
    var lookaheadDays by remember(settings.calendarLookaheadDays) { mutableStateOf(settings.calendarLookaheadDays) }
    val timeFmt = remember(use24HourClock) {
        SimpleDateFormat(if (use24HourClock) "EEE HH:mm" else "EEE h:mm a", Locale.getDefault())
    }

    AlertDialog(
        onDismissRequest = onDismiss,
        icon = { Icon(Icons.Default.CalendarMonth, contentDescription = null, tint = Color(0xFFBA8BFF)) },
        title = { Text("Calendar Tile") },
        text = {
            Column(
                modifier = Modifier.verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                if (!hasPermission) {
                    Surface(
                        shape = RoundedCornerShape(8.dp),
                        color = EnvoyWarning.copy(alpha = 0.14f),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Column(modifier = Modifier.padding(10.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                            Text("Calendar permission required", style = MaterialTheme.typography.labelLarge, fontWeight = FontWeight.SemiBold, color = EnvoyWarning)
                            Text(
                                "Allow read access to Android Calendar so up to 8 upcoming events can be pushed to your Band's Calendar tile.",
                                style = MaterialTheme.typography.bodySmall,
                                color = EnvoyTextSecondary
                            )
                            Button(onClick = onRequestPermission, shape = RoundedCornerShape(8.dp)) {
                                Text("Grant Calendar Access")
                            }
                        }
                    }
                } else {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text("Auto-sync every 30 min", style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.Medium)
                            Text("Pushes up to 8 upcoming events to the Band", style = MaterialTheme.typography.labelSmall, color = EnvoyTextSecondary)
                        }
                        Switch(
                            checked = autoSync,
                            onCheckedChange = { enabled ->
                                autoSync = enabled
                                onUpdateSettings { it.copy(calendarEnabled = enabled) }
                            }
                        )
                    }
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text("Lookahead:", style = MaterialTheme.typography.labelMedium, color = EnvoyTextSecondary)
                        listOf(3, 7, 14).forEach { days ->
                            FilterChip(
                                selected = lookaheadDays == days,
                                onClick = {
                                    lookaheadDays = days
                                    onUpdateSettings { it.copy(calendarLookaheadDays = days) }
                                },
                                label = { Text("${days}d", style = MaterialTheme.typography.labelSmall) }
                            )
                        }
                    }
                    if (upcomingEvents.isEmpty()) {
                        Text(
                            "No upcoming events found in the next $lookaheadDays days.",
                            style = MaterialTheme.typography.bodySmall,
                            color = EnvoyTextMuted
                        )
                    } else {
                        Surface(
                            shape = RoundedCornerShape(8.dp),
                            color = EnvoySurfaceElevated,
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Column(modifier = Modifier.padding(10.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                                Text("Next on Band (${upcomingEvents.size}/8)", style = MaterialTheme.typography.labelMedium, color = EnvoyPrimaryLight)
                                upcomingEvents.take(5).forEach { ev ->
                                    Column {
                                        Text(ev.title, style = MaterialTheme.typography.bodySmall, fontWeight = FontWeight.Medium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                        val whenLabel = if (ev.allDay) "All day" else timeFmt.format(Date(ev.startTimeMillis))
                                        val locSuffix = if (ev.location.isNotBlank()) " · ${ev.location}" else ""
                                        Text(
                                            "$whenLabel$locSuffix",
                                            style = MaterialTheme.typography.labelSmall,
                                            color = EnvoyTextSecondary,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
                statusMessage?.let {
                    Text(it, style = MaterialTheme.typography.labelSmall, color = EnvoyPrimaryLight)
                }
            }
        },
        confirmButton = {
            if (hasPermission) {
                Button(onClick = onSyncNow, enabled = isConnected && !isSyncing) {
                    Text(if (isSyncing) "Syncing…" else "Sync Calendar")
                }
            }
        },
        dismissButton = {
            OutlinedButton(onClick = onDismiss) { Text("Close") }
        },
        containerColor = EnvoySurface
    )
}

@Composable
private fun QuickRepliesConfigDialog(
    isConnected: Boolean,
    settings: BandLiveTilesSettings,
    isSyncing: Boolean,
    statusMessage: String?,
    onSaveAndSync: (List<String>, List<String>) -> Unit,
    onReadFromBand: () -> Unit,
    onDismiss: () -> Unit
) {
    var sms0 by remember(settings.smsQuickReplies) { mutableStateOf(settings.smsQuickReplies.getOrElse(0) { "" }) }
    var sms1 by remember(settings.smsQuickReplies) { mutableStateOf(settings.smsQuickReplies.getOrElse(1) { "" }) }
    var sms2 by remember(settings.smsQuickReplies) { mutableStateOf(settings.smsQuickReplies.getOrElse(2) { "" }) }
    var sms3 by remember(settings.smsQuickReplies) { mutableStateOf(settings.smsQuickReplies.getOrElse(3) { "" }) }
    var call0 by remember(settings.callQuickReplies) { mutableStateOf(settings.callQuickReplies.getOrElse(0) { "" }) }
    var call1 by remember(settings.callQuickReplies) { mutableStateOf(settings.callQuickReplies.getOrElse(1) { "" }) }
    var call2 by remember(settings.callQuickReplies) { mutableStateOf(settings.callQuickReplies.getOrElse(2) { "" }) }
    var call3 by remember(settings.callQuickReplies) { mutableStateOf(settings.callQuickReplies.getOrElse(3) { "" }) }

    AlertDialog(
        onDismissRequest = onDismiss,
        icon = { Icon(Icons.Default.Quickreply, contentDescription = null, tint = EnvoyConnected) },
        title = { Text("Quick Replies") },
        text = {
            Column(
                modifier = Modifier.verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Text(
                    "Customize the canned replies shown on your Band. Tapping a reply on forwarded messages sends directly via Android notification reply (SMS, RCS, WhatsApp, Messenger, Signal).",
                    style = MaterialTheme.typography.bodySmall,
                    color = EnvoyTextSecondary
                )
                Text("Messages / SMS replies", style = MaterialTheme.typography.labelLarge, fontWeight = FontWeight.SemiBold, color = EnvoyPrimaryLight)
                OutlinedTextField(value = sms0, onValueChange = { sms0 = it.take(160) }, label = { Text("Message reply 1") }, singleLine = true, modifier = Modifier.fillMaxWidth())
                OutlinedTextField(value = sms1, onValueChange = { sms1 = it.take(160) }, label = { Text("Message reply 2") }, singleLine = true, modifier = Modifier.fillMaxWidth())
                OutlinedTextField(value = sms2, onValueChange = { sms2 = it.take(160) }, label = { Text("Message reply 3") }, singleLine = true, modifier = Modifier.fillMaxWidth())
                OutlinedTextField(value = sms3, onValueChange = { sms3 = it.take(160) }, label = { Text("Message reply 4") }, singleLine = true, modifier = Modifier.fillMaxWidth())

                Spacer(modifier = Modifier.height(4.dp))
                Text("Incoming call replies", style = MaterialTheme.typography.labelLarge, fontWeight = FontWeight.SemiBold, color = EnvoyPrimaryLight)
                OutlinedTextField(value = call0, onValueChange = { call0 = it.take(160) }, label = { Text("Call reply 1") }, singleLine = true, modifier = Modifier.fillMaxWidth())
                OutlinedTextField(value = call1, onValueChange = { call1 = it.take(160) }, label = { Text("Call reply 2") }, singleLine = true, modifier = Modifier.fillMaxWidth())
                OutlinedTextField(value = call2, onValueChange = { call2 = it.take(160) }, label = { Text("Call reply 3") }, singleLine = true, modifier = Modifier.fillMaxWidth())
                OutlinedTextField(value = call3, onValueChange = { call3 = it.take(160) }, label = { Text("Call reply 4") }, singleLine = true, modifier = Modifier.fillMaxWidth())

                OutlinedButton(
                    onClick = onReadFromBand,
                    enabled = isConnected && !isSyncing,
                    modifier = Modifier.fillMaxWidth(),
                    shape = RoundedCornerShape(8.dp)
                ) {
                    Text("Read Current Replies from Band")
                }

                statusMessage?.let {
                    Text(it, style = MaterialTheme.typography.labelSmall, color = EnvoyPrimaryLight)
                }
            }
        },
        confirmButton = {
            Button(
                onClick = {
                    onSaveAndSync(listOf(call0, call1, call2, call3), listOf(sms0, sms1, sms2, sms3))
                },
                enabled = !isSyncing
            ) {
                Text(if (isSyncing) "Syncing…" else "Save & Sync")
            }
        },
        dismissButton = {
            OutlinedButton(onClick = onDismiss) { Text("Close") }
        },
        containerColor = EnvoySurface
    )
}

@Composable
private fun PerTileSettingsDialog(
    tile: BandTileItem,
    isConnected: Boolean,
    onApplySettingsMask: (Int) -> Unit,
    onClearTile: () -> Unit,
    onOpenWeatherConfig: () -> Unit,
    onOpenCalendarConfig: () -> Unit,
    onOpenQuickReplies: () -> Unit,
    onEditStarbucks: () -> Unit,
    onOpenLoyaltyCards: () -> Unit,
    onOpenFinance: () -> Unit,
    onOpenGolf: () -> Unit,
    onUpgradeMusic: () -> Unit,
    onDismiss: () -> Unit
) {
    var mask by remember(tile.tileId, tile.settingsMask) { mutableStateOf(tile.settingsMask) }
    val notificationsOn = (mask and BandTileInstaller.TileSettings.ENABLE_NOTIFICATION) != 0
    val badgingOn = (mask and BandTileInstaller.TileSettings.ENABLE_BADGING) != 0
    val screenTimeout30s = (mask and BandTileInstaller.TileSettings.SCREEN_TIMEOUT_30_SECONDS) != 0

    fun toggleBit(bit: Int, enabled: Boolean) {
        mask = if (enabled) (mask or bit) else (mask and bit.inv())
        onApplySettingsMask(mask)
    }

    AlertDialog(
        onDismissRequest = onDismiss,
        icon = { TileAppIcon(tile = tile) },
        title = { Text("${tile.name} Settings") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text(
                    "Settings mask: 0x${mask.toString(16).uppercase(Locale.US).padStart(4, '0')}",
                    style = MaterialTheme.typography.labelSmall,
                    fontFamily = FontFamily.Monospace,
                    color = EnvoyTextMuted
                )

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text("Notifications", style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.Medium)
                        Text("Show alerts & vibrate on Band for this tile", style = MaterialTheme.typography.labelSmall, color = EnvoyTextSecondary)
                    }
                    Switch(
                        checked = notificationsOn,
                        onCheckedChange = { toggleBit(BandTileInstaller.TileSettings.ENABLE_NOTIFICATION, it) }
                    )
                }

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text("Unread badge counter", style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.Medium)
                        Text("Display unread count on the tile", style = MaterialTheme.typography.labelSmall, color = EnvoyTextSecondary)
                    }
                    Switch(
                        checked = badgingOn,
                        onCheckedChange = { toggleBit(BandTileInstaller.TileSettings.ENABLE_BADGING, it) }
                    )
                }

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text("Extended 30s screen timeout", style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.Medium)
                        Text("Keeps Band display awake longer in this tile", style = MaterialTheme.typography.labelSmall, color = EnvoyTextSecondary)
                    }
                    Switch(
                        checked = screenTimeout30s,
                        onCheckedChange = { toggleBit(BandTileInstaller.TileSettings.SCREEN_TIMEOUT_30_SECONDS, it) }
                    )
                }

                HorizontalDivider(color = FluentStrokeSubtle)

                when (tile.tileId) {
                    BuiltInTile.Weather.uuid -> {
                        FilledTonalButton(onClick = onOpenWeatherConfig, modifier = Modifier.fillMaxWidth(), shape = RoundedCornerShape(8.dp)) {
                            Icon(Icons.Default.Cloud, null, modifier = Modifier.size(16.dp))
                            Spacer(modifier = Modifier.width(6.dp))
                            Text("Configure & Sync Weather")
                        }
                    }
                    BuiltInTile.Calendar.uuid -> {
                        FilledTonalButton(onClick = onOpenCalendarConfig, modifier = Modifier.fillMaxWidth(), shape = RoundedCornerShape(8.dp)) {
                            Icon(Icons.Default.CalendarMonth, null, modifier = Modifier.size(16.dp))
                            Spacer(modifier = Modifier.width(6.dp))
                            Text("Configure & Sync Calendar")
                        }
                    }
                    BuiltInTile.Messages.uuid, BuiltInTile.Calls.uuid -> {
                        FilledTonalButton(onClick = onOpenQuickReplies, modifier = Modifier.fillMaxWidth(), shape = RoundedCornerShape(8.dp)) {
                            Icon(Icons.Default.Quickreply, null, modifier = Modifier.size(16.dp))
                            Spacer(modifier = Modifier.width(6.dp))
                            Text("Edit Quick Replies")
                        }
                    }
                    BandTileInstaller.STARBUCKS_TILE_ID, BuiltInTile.Starbucks.uuid -> {
                        FilledTonalButton(onClick = onEditStarbucks, modifier = Modifier.fillMaxWidth(), shape = RoundedCornerShape(8.dp)) {
                            Icon(Icons.Default.QrCode, null, modifier = Modifier.size(16.dp))
                            Spacer(modifier = Modifier.width(6.dp))
                            Text("Edit & Sync Starbucks Barcode")
                        }
                    }
                    BandTileInstaller.LOYALTY_CARDS_TILE_ID -> {
                        FilledTonalButton(onClick = onOpenLoyaltyCards, modifier = Modifier.fillMaxWidth(), shape = RoundedCornerShape(8.dp)) {
                            Icon(Icons.Default.QrCode2, null, modifier = Modifier.size(16.dp))
                            Spacer(modifier = Modifier.width(6.dp))
                            Text("Manage & Sync Loyalty Cards")
                        }
                    }
                    BuiltInTile.Finance.uuid -> {
                        FilledTonalButton(onClick = onOpenFinance, modifier = Modifier.fillMaxWidth(), shape = RoundedCornerShape(8.dp)) {
                            Icon(Icons.AutoMirrored.Filled.ShowChart, null, modifier = Modifier.size(16.dp))
                            Spacer(modifier = Modifier.width(6.dp))
                            Text("Configure & Sync Stocks")
                        }
                    }
                    BuiltInTile.Golf.uuid -> {
                        FilledTonalButton(onClick = onOpenGolf, modifier = Modifier.fillMaxWidth(), shape = RoundedCornerShape(8.dp)) {
                            Icon(Icons.Default.GolfCourse, null, modifier = Modifier.size(16.dp))
                            Spacer(modifier = Modifier.width(6.dp))
                            Text("Manage & Sync Golf Courses")
                        }
                    }
                    BandTileInstaller.MUSIC_TILE_ID -> {
                        FilledTonalButton(
                            onClick = onUpgradeMusic,
                            enabled = isConnected,
                            modifier = Modifier.fillMaxWidth(),
                            shape = RoundedCornerShape(8.dp)
                        ) {
                            Icon(Icons.Default.MusicNote, null, modifier = Modifier.size(16.dp))
                            Spacer(modifier = Modifier.width(6.dp))
                            Text("Upgrade Music Player UI & Icons")
                        }
                    }
                }

                OutlinedButton(
                    onClick = onClearTile,
                    enabled = isConnected,
                    modifier = Modifier.fillMaxWidth(),
                    shape = RoundedCornerShape(8.dp)
                ) {
                    Icon(Icons.Default.LayersClear, null, modifier = Modifier.size(16.dp))
                    Spacer(modifier = Modifier.width(6.dp))
                    Text("Clear Tile Badges & Pages")
                }
            }
        },
        confirmButton = {
            Button(onClick = onDismiss) { Text("Done") }
        },
        containerColor = EnvoySurface
    )
}

// ─── ACTIVE TILE ITEM ROW ───────────────────────────────────────────────────

@Composable
private fun ActiveTileRow(
    tile: BandTileItem,
    index: Int,
    totalActive: Int,
    onMoveUp: () -> Unit,
    onMoveDown: () -> Unit,
    onToggleOff: () -> Unit,
    onEditStarbucks: () -> Unit,
    onDeleteCustom: () -> Unit,
    onOpenSettings: () -> Unit
) {
    FluentCard(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(12.dp)) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(12.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            // Position Badge
            Surface(
                shape = CircleShape,
                color = MaterialTheme.colorScheme.primaryContainer,
                modifier = Modifier.size(32.dp)
            ) {
                Box(contentAlignment = Alignment.Center) {
                    Text(
                        text = "#${index + 1}",
                        style = MaterialTheme.typography.labelMedium,
                        fontWeight = FontWeight.Bold,
                        color = MaterialTheme.colorScheme.onPrimaryContainer
                    )
                }
            }

            Spacer(modifier = Modifier.width(12.dp))

            // App Icon
            TileAppIcon(tile = tile)

            Spacer(modifier = Modifier.width(12.dp))

            // Tile Info
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = tile.name,
                    style = MaterialTheme.typography.bodyLarge,
                    fontWeight = FontWeight.SemiBold
                )
                Text(
                    text = when {
                        tile.tileId == BandTileInstaller.MUSIC_TILE_ID -> "Music Controller"
                        tile.isBuiltIn -> "Stock Band App"
                        else -> "Custom Strapp"
                    },
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }

            // Quick Actions (Starbucks Barcode or Custom Delete)
            if (tile.isStarbucks) {
                IconButton(onClick = onEditStarbucks, modifier = Modifier.size(36.dp)) {
                    Icon(
                        Icons.Default.QrCode,
                        contentDescription = "Update Barcode",
                        tint = Color(0xFF00704A),
                        modifier = Modifier.size(20.dp)
                    )
                }
            } else if (!tile.isBuiltIn && tile.tileId != BandTileInstaller.MUSIC_TILE_ID) {
                IconButton(onClick = onDeleteCustom, modifier = Modifier.size(36.dp)) {
                    Icon(
                        Icons.Default.DeleteOutline,
                        contentDescription = "Delete Tile",
                        tint = MaterialTheme.colorScheme.error,
                        modifier = Modifier.size(20.dp)
                    )
                }
            }

            // Per-Tile Settings (Notifications, Badging, Timeout, Live Tile Config, Clear)
            IconButton(onClick = onOpenSettings, modifier = Modifier.size(36.dp)) {
                Icon(
                    Icons.Default.Tune,
                    contentDescription = "Tile Settings",
                    tint = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.85f),
                    modifier = Modifier.size(20.dp)
                )
            }

            // Reorder Controls
            IconButton(
                onClick = onMoveUp,
                enabled = index > 0,
                modifier = Modifier.size(36.dp)
            ) {
                Icon(Icons.Default.KeyboardArrowUp, contentDescription = "Move Up")
            }

            IconButton(
                onClick = onMoveDown,
                enabled = index < totalActive - 1,
                modifier = Modifier.size(36.dp)
            ) {
                Icon(Icons.Default.KeyboardArrowDown, contentDescription = "Move Down")
            }

            // Enabled Toggle
            Switch(
                checked = true,
                onCheckedChange = { onToggleOff() },
                modifier = Modifier.padding(start = 4.dp)
            )
        }
    }
}

// ─── INACTIVE TILE ITEM ROW ─────────────────────────────────────────────────

@Composable
private fun InactiveTileRow(
    tile: BandTileItem,
    canEnable: Boolean,
    onToggleOn: () -> Unit,
    onDeleteCustom: () -> Unit
) {
    FluentCard(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(10.dp)) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(12.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            TileAppIcon(tile = tile, alpha = 0.6f)

            Spacer(modifier = Modifier.width(12.dp))

            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = tile.name,
                    style = MaterialTheme.typography.bodyMedium,
                    fontWeight = FontWeight.Medium
                )
                Text(
                    text = when {
                        tile.tileId == BandTileInstaller.MUSIC_TILE_ID -> "Music Controller • Disabled"
                        tile.isBuiltIn -> "Stock App • Disabled"
                        else -> "Custom App • Disabled"
                    },
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }

            if (!tile.isBuiltIn && tile.tileId != BandTileInstaller.MUSIC_TILE_ID) {
                IconButton(onClick = onDeleteCustom, modifier = Modifier.size(36.dp)) {
                    Icon(
                        Icons.Default.DeleteOutline,
                        contentDescription = "Delete Tile",
                        tint = MaterialTheme.colorScheme.error,
                        modifier = Modifier.size(20.dp)
                    )
                }
            }

            if (!canEnable) {
                Text(
                    text = "Strip Full",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.error,
                    modifier = Modifier.padding(end = 6.dp)
                )
            }

            Switch(
                checked = false,
                onCheckedChange = { onToggleOn() },
                enabled = canEnable
            )
        }
    }
}

// ─── TILE APP ICON RENDERER ─────────────────────────────────────────────────

private val stockTileIconCache = mutableMapOf<String, ImageBitmap?>()

@Composable
private fun TileAppIcon(tile: BandTileItem, alpha: Float = 1.0f) {
    val context = LocalContext.current
    val size = 36.dp
    val assetPath = remember(tile.tileId, tile.name, tile.isStarbucks) {
        BandTileInstaller.STOCK_ICON_ASSETS[tile.tileId] ?: when {
            tile.isStarbucks -> "stock_icons/starbuckstile.png"
            tile.tileId == BandTileInstaller.MUSIC_TILE_ID ||
                tile.name.equals("Music", ignoreCase = true) ||
                tile.name.equals("Music Controls", ignoreCase = true) -> "stock_icons/musictile.png"
            tile.tileId == BuiltInTile.UV.uuid -> "stock_icons/uvtile.png"
            else -> null
        }
    }
    val stockBitmap = remember(assetPath) {
        if (assetPath == null) null
        else stockTileIconCache.getOrPut(assetPath) {
            runCatching {
                context.assets.open(assetPath).use { stream ->
                    android.graphics.BitmapFactory.decodeStream(stream)?.asImageBitmap()
                }
            }.getOrNull()
        }
    }

    val boxModifier = Modifier
        .size(size)
        .clip(RoundedCornerShape(8.dp))
        .background(EnvoyPrimary.copy(alpha = 0.14f * alpha))

    Box(modifier = boxModifier, contentAlignment = Alignment.Center) {
        if (stockBitmap != null) {
            Image(
                bitmap = stockBitmap,
                contentDescription = null,
                modifier = Modifier.size(22.dp),
                alpha = alpha,
                colorFilter = ColorFilter.tint(EnvoyPrimaryLight)
            )
        } else {
            val fallbackVector = when {
                tile.tileId == BandTileInstaller.LOYALTY_CARDS_TILE_ID ||
                    tile.name.contains("Loyalty", ignoreCase = true) -> Icons.Default.QrCode2
                else -> Icons.Default.Extension
            }
            Icon(
                imageVector = fallbackVector,
                contentDescription = null,
                modifier = Modifier.size(20.dp),
                tint = EnvoyPrimaryLight.copy(alpha = alpha)
            )
        }
    }
}

// ─── CUSTOM TILE INSTALLER CARD ─────────────────────────────────────────────

@Composable
private fun CustomTileInstallerCard(
    viewModel: BandViewModel,
    bandClass: BandClass,
    activeTileCount: Int,
    maxCapacity: Int,
    starbucksCardNumber: String,
    onStarbucksCardChange: (String) -> Unit,
    onInstalled: () -> Unit
) {
    val context = LocalContext.current
    var customTileName by remember { mutableStateOf("Quick Metric") }

    data class LayoutOption(val label: String, val rawId: Int)
    val layoutOptions = remember {
        listOf(
            LayoutOption("Music Controller", R.raw.music_controller_envoy),
            LayoutOption("Metric with Icons", R.raw.msband_metrics_with_icons_v2),
            LayoutOption("Scrolling Text", R.raw.msband_scrolling_text_v2),
            LayoutOption("Single Metric", R.raw.msband_single_metric_v2),
            LayoutOption("Weather 1 Envoy", R.raw.weather_1_envoy),
            LayoutOption("Starbucks Barcode", R.raw.starbucks_card_barcode_layout_envoy)
        )
    }
    var selectedLayoutIndex by remember { mutableIntStateOf(0) }
    var layoutMenuExpanded by remember { mutableStateOf(false) }

    data class IconOption(val label: String, val resId: Int)
    val iconOptions = remember {
        listOf(
            IconOption("Music", R.drawable.musictile_envoy),
            IconOption("Weather Clear", R.drawable.weatherclearday_envoy),
            IconOption("Cortana", R.drawable.cortanatile_envoy),
            IconOption("Mail", R.drawable.mailtile_envoy),
            IconOption("Stocks / Finance", R.drawable.stockstile_envoy),
            IconOption("Starbucks", R.drawable.starbuckstile_envoy),
            IconOption("Twitter", R.drawable.twittertile_envoy)
        )
    }
    var selectedIconIndex by remember { mutableIntStateOf(0) }
    var iconMenuExpanded by remember { mutableStateOf(false) }

    val isStarbucks = customTileName.equals("Starbucks", ignoreCase = true)
    val canInstall = activeTileCount < maxCapacity

    OutlinedCard(modifier = Modifier.fillMaxWidth()) {
        Column(modifier = Modifier.padding(16.dp)) {
            Text("Install Custom Tile / Strapp", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
            Spacer(modifier = Modifier.height(4.dp))
            Text(
                "Upload custom ${bandClass.tileIconPreferredSize}x${bandClass.tileIconPreferredSize} icon (strictly 4-bit alpha RLE compressed under 1024 bytes), register layout blob, and add to start carousel.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            Spacer(modifier = Modifier.height(10.dp))

            // Presets
            Text("Presets:", style = MaterialTheme.typography.labelSmall)
            Spacer(modifier = Modifier.height(4.dp))
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                SuggestionChip(
                    onClick = {
                        customTileName = "Music"
                        selectedLayoutIndex = layoutOptions.indexOfFirst { it.rawId == R.raw.music_controller_envoy }.coerceAtLeast(0)
                        selectedIconIndex = iconOptions.indexOfFirst { it.resId == R.drawable.musictile_envoy }.coerceAtLeast(0)
                    },
                    label = { Text("Music") }
                )
                SuggestionChip(
                    onClick = {
                        customTileName = "Starbucks"
                        selectedLayoutIndex = layoutOptions.indexOfFirst { it.rawId == R.raw.starbucks_card_barcode_layout_envoy }.coerceAtLeast(0)
                        selectedIconIndex = iconOptions.indexOfFirst { it.resId == R.drawable.starbuckstile_envoy }.coerceAtLeast(0)
                    },
                    label = { Text("Starbucks") }
                )
                SuggestionChip(
                    onClick = {
                        customTileName = "Quick Metric"
                        selectedLayoutIndex = 0
                        selectedIconIndex = 0
                    },
                    label = { Text("Metric") }
                )
                SuggestionChip(
                    onClick = {
                        customTileName = "Weather Envoy"
                        selectedLayoutIndex = 3
                        selectedIconIndex = 0
                    },
                    label = { Text("Weather") }
                )
            }

            Spacer(modifier = Modifier.height(10.dp))

            OutlinedTextField(
                value = customTileName,
                onValueChange = { customTileName = it },
                label = { Text("Tile Name") },
                singleLine = true,
                modifier = Modifier.fillMaxWidth()
            )

            Spacer(modifier = Modifier.height(10.dp))

            // Layout Picker
            Box {
                OutlinedTextField(
                    value = layoutOptions[selectedLayoutIndex].label,
                    onValueChange = {},
                    readOnly = true,
                    label = { Text("Page Layout") },
                    trailingIcon = {
                        IconButton(onClick = { layoutMenuExpanded = true }) {
                            Icon(Icons.Default.ArrowDropDown, contentDescription = "Select Layout")
                        }
                    },
                    modifier = Modifier.fillMaxWidth()
                )
                DropdownMenu(
                    expanded = layoutMenuExpanded,
                    onDismissRequest = { layoutMenuExpanded = false }
                ) {
                    layoutOptions.forEachIndexed { idx, opt ->
                        DropdownMenuItem(
                            text = { Text(opt.label) },
                            onClick = {
                                selectedLayoutIndex = idx
                                layoutMenuExpanded = false
                            }
                        )
                    }
                }
            }

            Spacer(modifier = Modifier.height(10.dp))

            // Icon Picker
            Box {
                OutlinedTextField(
                    value = iconOptions[selectedIconIndex].label,
                    onValueChange = {},
                    readOnly = true,
                    label = { Text("Tile Icon") },
                    trailingIcon = {
                        IconButton(onClick = { iconMenuExpanded = true }) {
                            Icon(Icons.Default.ArrowDropDown, contentDescription = "Select Icon")
                        }
                    },
                    modifier = Modifier.fillMaxWidth()
                )
                DropdownMenu(
                    expanded = iconMenuExpanded,
                    onDismissRequest = { iconMenuExpanded = false }
                ) {
                    iconOptions.forEachIndexed { idx, opt ->
                        DropdownMenuItem(
                            text = { Text(opt.label) },
                            onClick = {
                                selectedIconIndex = idx
                                iconMenuExpanded = false
                            }
                        )
                    }
                }
            }

            if (isStarbucks) {
                Spacer(modifier = Modifier.height(10.dp))
                OutlinedTextField(
                    value = starbucksCardNumber,
                    onValueChange = onStarbucksCardChange,
                    label = { Text("Starbucks Card Number (16 digits)") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
            }

            Spacer(modifier = Modifier.height(16.dp))

            Button(
                onClick = {
                    try {
                        val isMusic = customTileName.equals("Music", ignoreCase = true) || customTileName.equals("Music Controls", ignoreCase = true)
                        val tileId = when {
                            isStarbucks -> BandTileInstaller.STARBUCKS_TILE_ID
                            isMusic -> BandTileInstaller.MUSIC_TILE_ID
                            else -> UUID.nameUUIDFromBytes(customTileName.toByteArray())
                        }
                        val decodeOptions = BitmapFactory.Options().apply { inScaled = false }
                        val iconBmp = BitmapFactory.decodeResource(context.resources, iconOptions[selectedIconIndex].resId, decodeOptions) ?: run {
                            viewModel.log("Failed to decode icon resource")
                            return@Button
                        }
                        val layoutBlob = BandTileInstaller.readRawLayoutBlob(context, layoutOptions[selectedLayoutIndex].rawId)
                        viewModel.installCustomTile(
                            tileId = tileId,
                            name = customTileName,
                            iconBitmap = iconBmp,
                            layoutBlob = layoutBlob,
                            order = activeTileCount,
                            starbucksCardNumber = if (isStarbucks) starbucksCardNumber else null
                        )
                        onInstalled()
                    } catch (e: Exception) {
                        viewModel.log("Install failed: ${e.message}")
                    }
                },
                enabled = canInstall && customTileName.isNotBlank(),
                modifier = Modifier.fillMaxWidth()
            ) {
                Icon(Icons.Default.Add, contentDescription = null)
                Spacer(modifier = Modifier.width(6.dp))
                Text(if (canInstall) "Install Tile to Band" else "Strip Full ($activeTileCount/$maxCapacity)")
            }
        }
    }
}

// ─── WEB TILES HUB CARD (BUILDER, IMPORTER & SYNC) ──────────────────────────

@Composable
private fun WebTilesHubCard(
    webTiles: List<WebTileSummary>,
    storage: WebTileStorage,
    isBandConnected: Boolean,
    isBusy: Boolean,
    statusMessage: String?,
    onCreateNew: () -> Unit,
    onImportFile: () -> Unit,
    onRefresh: (UUID) -> Unit,
    onInstall: (UUID) -> Unit,
    onEdit: (UUID) -> Unit,
    onExport: (UUID, String) -> Unit,
    onDelete: (WebTileSummary) -> Unit
) {
    FluentCard(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(14.dp)
    ) {
        Column(
            modifier = Modifier.padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        "Web Tiles (${webTiles.size})",
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.Bold
                    )
                    Text(
                        "Build live RSS, Atom, XML & JSON tiles using official Band layouts, or import .webtile packages.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                if (isBusy) {
                    CircularProgressIndicator(modifier = Modifier.size(20.dp), strokeWidth = 2.dp)
                }
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Button(
                    onClick = onCreateNew,
                    modifier = Modifier.weight(1f)
                ) {
                    Icon(Icons.Default.AutoAwesome, contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(modifier = Modifier.width(6.dp))
                    Text("Create Web Tile")
                }
                OutlinedButton(
                    onClick = onImportFile,
                    modifier = Modifier.weight(1f)
                ) {
                    Icon(Icons.Default.FileOpen, contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(modifier = Modifier.width(6.dp))
                    Text("Import .webtile")
                }
            }

            if (!statusMessage.isNullOrBlank()) {
                Text(
                    text = statusMessage,
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.primary
                )
            }

            if (webTiles.isEmpty()) {
                Text(
                    text = "No Web Tiles saved yet. Tap Create Web Tile to build one in 4 steps, or import a .webtile ZIP archive.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            } else {
                webTiles.forEach { tile ->
                    val record = remember(tile.tileId, tile.lastSyncMillis, tile.name) {
                        storage.load(tile.tileId)
                    }
                    val iconBmp = remember(tile.tileId, record?.manifest?.primaryTileIconPath()) {
                        record?.manifest?.primaryTileIconPath()
                            ?.let { storage.readAsset(tile.tileId, it) }
                            ?.let(WebTileIconCodec::decodePngBytes)
                    }
                    val badgeColor = tile.accentColorRgb?.let { Color(0xFF000000.toInt() or it) }
                        ?: MaterialTheme.colorScheme.primary

                    OutlinedCard(
                        modifier = Modifier.fillMaxWidth(),
                        shape = RoundedCornerShape(10.dp)
                    ) {
                        Column(
                            modifier = Modifier.padding(10.dp),
                            verticalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(10.dp)
                            ) {
                                Box(
                                    modifier = Modifier
                                        .size(38.dp)
                                        .clip(RoundedCornerShape(8.dp))
                                        .background(badgeColor),
                                    contentAlignment = Alignment.Center
                                ) {
                                    if (iconBmp != null) {
                                        Image(
                                            bitmap = iconBmp.asImageBitmap(),
                                            contentDescription = null,
                                            colorFilter = ColorFilter.tint(Color.White),
                                            modifier = Modifier.size(26.dp)
                                        )
                                    } else {
                                        Icon(
                                            Icons.Default.Language,
                                            contentDescription = null,
                                            tint = Color.White,
                                            modifier = Modifier.size(20.dp)
                                        )
                                    }
                                }

                                Column(modifier = Modifier.weight(1f)) {
                                    Text(
                                        text = tile.name,
                                        style = MaterialTheme.typography.bodyMedium,
                                        fontWeight = FontWeight.SemiBold,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                    val statusSub = buildString {
                                        append(if (tile.installedOnCurrentBand) "On Band" else "Saved • Not on Band")
                                        append(" • every ${tile.refreshIntervalMinutes}m")
                                        if (tile.lastSyncMillis > 0L && tile.lastSyncSuccess) {
                                            val timeStr = SimpleDateFormat("h:mm a", Locale.getDefault())
                                                .format(Date(tile.lastSyncMillis))
                                            append(" • ${tile.lastPageCount}p @ $timeStr")
                                        }
                                    }
                                    Text(
                                        text = statusSub,
                                        style = MaterialTheme.typography.labelSmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                    if (!tile.lastError.isNullOrBlank()) {
                                        Text(
                                            text = "Error: ${tile.lastError}",
                                            style = MaterialTheme.typography.labelSmall,
                                            color = MaterialTheme.colorScheme.error,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis
                                        )
                                    }
                                }
                            }

                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.End,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                if (tile.installedOnCurrentBand) {
                                    TextButton(
                                        onClick = { onRefresh(tile.tileId) },
                                        enabled = isBandConnected && !isBusy,
                                        contentPadding = PaddingValues(horizontal = 8.dp, vertical = 0.dp)
                                    ) {
                                        Icon(Icons.Default.Refresh, contentDescription = null, modifier = Modifier.size(16.dp))
                                        Spacer(modifier = Modifier.width(4.dp))
                                        Text("Sync")
                                    }
                                } else {
                                    TextButton(
                                        onClick = { onInstall(tile.tileId) },
                                        enabled = isBandConnected && !isBusy,
                                        contentPadding = PaddingValues(horizontal = 8.dp, vertical = 0.dp)
                                    ) {
                                        Icon(Icons.Default.Watch, contentDescription = null, modifier = Modifier.size(16.dp))
                                        Spacer(modifier = Modifier.width(4.dp))
                                        Text("Install")
                                    }
                                }
                                IconButton(onClick = { onEdit(tile.tileId) }, modifier = Modifier.size(34.dp)) {
                                    Icon(Icons.Default.Edit, contentDescription = "Edit Web Tile", modifier = Modifier.size(18.dp))
                                }
                                IconButton(onClick = { onExport(tile.tileId, tile.name) }, modifier = Modifier.size(34.dp)) {
                                    Icon(Icons.Default.FileUpload, contentDescription = "Export .webtile", modifier = Modifier.size(18.dp))
                                }
                                IconButton(onClick = { onDelete(tile) }, modifier = Modifier.size(34.dp)) {
                                    Icon(
                                        Icons.Default.DeleteOutline,
                                        contentDescription = "Delete Web Tile",
                                        tint = MaterialTheme.colorScheme.error,
                                        modifier = Modifier.size(18.dp)
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}
