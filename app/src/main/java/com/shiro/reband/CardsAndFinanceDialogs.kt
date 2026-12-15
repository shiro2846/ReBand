@file:Suppress("FunctionName")

package com.shiro.reband

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.journeyapps.barcodescanner.ScanContract
import com.journeyapps.barcodescanner.ScanOptions
import com.shiro.reband.ui.theme.*
import java.util.UUID

// ─── 1. STARBUCKS CARD DIALOG ──────────────────────────────────────────────────

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun StarbucksCardDialog(
    viewModel: BandViewModel,
    onDismiss: () -> Unit
) {
    val isConnected by viewModel.isConnected.collectAsState()
    val savedCard by viewModel.starbucksCardNumber.collectAsState()
    val isSyncing by viewModel.isSyncingStarbucks.collectAsState()
    val statusMsg by viewModel.starbucksSyncStatus.collectAsState()

    var cardInput by remember(savedCard) { mutableStateOf(savedCard) }

    val scanLauncher = rememberLauncherForActivityResult(ScanContract()) { result ->
        val contents = result.contents?.filter { it.isDigit() }?.take(16)
        if (!contents.isNullOrBlank()) {
            cardInput = contents
        }
    }

    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false)
    ) {
        Scaffold(
            modifier = Modifier.fillMaxSize(),
            containerColor = EnvoyBackground,
            topBar = {
                TopAppBar(
                    title = {
                        Text(
                            "Starbucks Card",
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.SemiBold,
                            color = EnvoyTextPrimary
                        )
                    },
                    navigationIcon = {
                        IconButton(onClick = onDismiss) {
                            Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Back", tint = EnvoyTextPrimary)
                        }
                    },
                    colors = TopAppBarDefaults.topAppBarColors(containerColor = EnvoyBackground)
                )
            }
        ) { innerPadding ->
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(innerPadding)
                    .padding(horizontal = 16.dp, vertical = 12.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                Text(
                    "Add your 16-digit Starbucks Card number to display a scannable PDF417 barcode directly on your Band's Starbucks tile.",
                    style = MaterialTheme.typography.bodySmall,
                    color = EnvoyTextSecondary
                )

                OutlinedTextField(
                    value = cardInput,
                    onValueChange = { cardInput = it.filter { ch -> ch.isDigit() }.take(16) },
                    label = { Text("16-Digit Starbucks Card Number") },
                    placeholder = { Text("6000123456789012") },
                    singleLine = true,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                    modifier = Modifier.fillMaxWidth()
                )

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    OutlinedButton(
                        onClick = {
                            val opts = ScanOptions().apply {
                                setPrompt("Scan your Starbucks Card barcode")
                                setBeepEnabled(false)
                                setOrientationLocked(false)
                            }
                            scanLauncher.launch(opts)
                        },
                        modifier = Modifier.weight(1f)
                    ) {
                        Icon(Icons.Default.QrCodeScanner, contentDescription = null, modifier = Modifier.size(16.dp))
                        Spacer(modifier = Modifier.width(6.dp))
                        Text("Scan Card", fontSize = 12.sp)
                    }
                    Button(
                        onClick = { viewModel.saveAndSyncStarbucksCard(cardInput) },
                        enabled = cardInput.length >= 8 && !isSyncing,
                        modifier = Modifier.weight(1f)
                    ) {
                        if (isSyncing) {
                            CircularProgressIndicator(modifier = Modifier.size(16.dp), strokeWidth = 2.dp)
                        } else {
                            Text(if (isConnected) "Sync to Band" else "Save Locally", fontSize = 12.sp)
                        }
                    }
                }

                if (!statusMsg.isNullOrBlank()) {
                    FluentCard(modifier = Modifier.fillMaxWidth(), shape = RoundedCornerShape(10.dp)) {
                        Text(
                            statusMsg!!,
                            style = MaterialTheme.typography.bodySmall,
                            color = EnvoyPrimaryLight,
                            modifier = Modifier.padding(12.dp)
                        )
                    }
                }
            }
        }
    }
}

// ─── 2. LOYALTY CARDS DIALOG (SEPARATE CUSTOM TILE, UP TO 8 CARDS) ─────────────

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun LoyaltyCardsDialog(
    viewModel: BandViewModel,
    onDismiss: () -> Unit
) {
    val isConnected by viewModel.isConnected.collectAsState()
    val cards by viewModel.loyaltyCards.collectAsState()
    val isSyncing by viewModel.isSyncingLoyaltyCards.collectAsState()
    val statusMsg by viewModel.loyaltyCardsSyncStatus.collectAsState()

    var newName by remember { mutableStateOf("") }
    var newCode by remember { mutableStateOf("") }
    var newType by remember { mutableStateOf(BandTileInstaller.BarcodeType.Code39) }

    val scanLauncher = rememberLauncherForActivityResult(ScanContract()) { result ->
        val contents = result.contents?.trim()
        if (!contents.isNullOrBlank()) {
            newCode = contents
            newType = if (result.formatName.equals("PDF_417", ignoreCase = true)) {
                BandTileInstaller.BarcodeType.Pdf417
            } else {
                BandTileInstaller.BarcodeType.Code39
            }
        }
    }

    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false)
    ) {
        Scaffold(
            modifier = Modifier.fillMaxSize(),
            containerColor = EnvoyBackground,
            topBar = {
                TopAppBar(
                    title = {
                        Text(
                            "Loyalty Cards (${cards.size}/${LoyaltyCardsPreferences.MAX_CARDS})",
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.SemiBold,
                            color = EnvoyTextPrimary
                        )
                    },
                    navigationIcon = {
                        IconButton(onClick = onDismiss) {
                            Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Back", tint = EnvoyTextPrimary)
                        }
                    },
                    actions = {
                        TextButton(
                            onClick = { viewModel.syncLoyaltyCardsToBand() },
                            enabled = isConnected && !isSyncing
                        ) {
                            Text(if (isSyncing) "Syncing…" else "Sync", fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
                        }
                    },
                    colors = TopAppBarDefaults.topAppBarColors(containerColor = EnvoyBackground)
                )
            },
            bottomBar = {
                Surface(color = EnvoySurface, tonalElevation = 4.dp) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .navigationBarsPadding()
                            .padding(horizontal = 16.dp, vertical = 12.dp)
                    ) {
                        Button(
                            onClick = { viewModel.syncLoyaltyCardsToBand() },
                            enabled = isConnected && !isSyncing,
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            if (isSyncing) {
                                CircularProgressIndicator(modifier = Modifier.size(16.dp), strokeWidth = 2.dp)
                            } else {
                                Text(
                                    when {
                                        !isConnected -> "Connect Band to Sync"
                                        cards.isEmpty() -> "Clear Cards on Band"
                                        else -> "Sync ${cards.size} Card${if (cards.size == 1) "" else "s"} to Band"
                                    }
                                )
                            }
                        }
                    }
                }
            }
        ) { innerPadding ->
            LazyColumn(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(innerPadding)
                    .padding(horizontal = 16.dp),
                contentPadding = PaddingValues(top = 8.dp, bottom = 24.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                item {
                    Text(
                        "Store up to 8 gym, library, or store rewards cards on a dedicated Loyalty Cards tile (separate from Starbucks). Swipe between cards on your Band.",
                        style = MaterialTheme.typography.bodySmall,
                        color = EnvoyTextSecondary
                    )
                }

                if (!statusMsg.isNullOrBlank()) {
                    item {
                        FluentCard(modifier = Modifier.fillMaxWidth(), shape = RoundedCornerShape(10.dp)) {
                            Text(
                                statusMsg!!,
                                style = MaterialTheme.typography.bodySmall,
                                color = EnvoyPrimaryLight,
                                modifier = Modifier.padding(12.dp)
                            )
                        }
                    }
                }

                if (cards.size < LoyaltyCardsPreferences.MAX_CARDS) {
                    item {
                        FluentCard(modifier = Modifier.fillMaxWidth(), shape = RoundedCornerShape(12.dp)) {
                            Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                Text("Add Loyalty Card", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold, color = EnvoyTextPrimary)
                                OutlinedTextField(
                                    value = newName,
                                    onValueChange = { newName = it },
                                    label = { Text("Card Name") },
                                    placeholder = { Text("Gym, Target, Library…") },
                                    singleLine = true,
                                    modifier = Modifier.fillMaxWidth()
                                )
                                OutlinedTextField(
                                    value = newCode,
                                    onValueChange = { newCode = it },
                                    label = { Text("Barcode Number / Value") },
                                    placeholder = { Text("Scan or enter card number") },
                                    singleLine = true,
                                    modifier = Modifier.fillMaxWidth()
                                )
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    FilterChip(
                                        selected = newType == BandTileInstaller.BarcodeType.Code39,
                                        onClick = { newType = BandTileInstaller.BarcodeType.Code39 },
                                        label = { Text("Code 39 (1D)", fontSize = 11.sp) }
                                    )
                                    FilterChip(
                                        selected = newType == BandTileInstaller.BarcodeType.Pdf417,
                                        onClick = { newType = BandTileInstaller.BarcodeType.Pdf417 },
                                        label = { Text("PDF417 (2D)", fontSize = 11.sp) }
                                    )
                                }
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                                ) {
                                    OutlinedButton(
                                        onClick = {
                                            val opts = ScanOptions().apply {
                                                setPrompt("Scan loyalty card barcode")
                                                setBeepEnabled(false)
                                                setOrientationLocked(false)
                                            }
                                            scanLauncher.launch(opts)
                                        },
                                        modifier = Modifier.weight(1f)
                                    ) {
                                        Icon(Icons.Default.QrCodeScanner, contentDescription = null, modifier = Modifier.size(16.dp))
                                        Spacer(modifier = Modifier.width(6.dp))
                                        Text("Scan", fontSize = 12.sp)
                                    }
                                    Button(
                                        onClick = {
                                            val entry = LoyaltyCardEntry(
                                                id = UUID.randomUUID().toString(),
                                                name = newName.trim().ifBlank { "Loyalty Card" },
                                                barcodeValue = newCode.trim(),
                                                barcodeType = newType
                                            )
                                            viewModel.addLoyaltyCard(entry)
                                            newName = ""
                                            newCode = ""
                                        },
                                        enabled = newCode.isNotBlank(),
                                        modifier = Modifier.weight(1f)
                                    ) {
                                        Text("Add Card", fontSize = 12.sp)
                                    }
                                }
                            }
                        }
                    }
                }

                item {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Button(
                            onClick = { viewModel.syncLoyaltyCardsToBand() },
                            enabled = isConnected && !isSyncing,
                            modifier = Modifier.weight(1f)
                        ) {
                            if (isSyncing) {
                                CircularProgressIndicator(modifier = Modifier.size(16.dp), strokeWidth = 2.dp)
                            } else {
                                Icon(Icons.Default.Sync, contentDescription = null, modifier = Modifier.size(16.dp))
                                Spacer(modifier = Modifier.width(6.dp))
                                Text(
                                    when {
                                        !isConnected -> "Connect Band"
                                        cards.isEmpty() -> "Sync Empty"
                                        else -> "Sync (${cards.size})"
                                    },
                                    fontSize = 12.sp
                                )
                            }
                        }
                        OutlinedButton(
                            onClick = { viewModel.clearAllLoyaltyCards() },
                            enabled = !isSyncing && (cards.isNotEmpty() || isConnected),
                            modifier = Modifier.weight(1f)
                        ) {
                            Icon(Icons.Default.DeleteSweep, contentDescription = null, tint = MaterialTheme.colorScheme.error, modifier = Modifier.size(16.dp))
                            Spacer(modifier = Modifier.width(6.dp))
                            Text("Clear All", fontSize = 12.sp, color = MaterialTheme.colorScheme.error)
                        }
                    }
                }

                items(cards, key = { it.id }) { card ->
                    FluentCard(modifier = Modifier.fillMaxWidth(), shape = RoundedCornerShape(10.dp)) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 14.dp, vertical = 10.dp),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Column(modifier = Modifier.weight(1f)) {
                                Text(card.name, style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.SemiBold, color = EnvoyTextPrimary)
                                Text(
                                    "${card.barcodeValue} · ${if (card.barcodeType == BandTileInstaller.BarcodeType.Pdf417) "PDF417" else "Code 39"}",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = EnvoyTextSecondary
                                )
                            }
                            IconButton(onClick = { viewModel.removeLoyaltyCard(card.id) }) {
                                Icon(Icons.Default.Delete, contentDescription = "Remove card", tint = MaterialTheme.colorScheme.error)
                            }
                        }
                    }
                }
            }
        }
    }
}

// ─── 3. FINANCE / STOCKS DIALOG (BYO API KEY) ──────────────────────────────────

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun FinanceTileDialog(
    viewModel: BandViewModel,
    onDismiss: () -> Unit
) {
    val isConnected by viewModel.isConnected.collectAsState()
    val savedConfig by viewModel.financeTileConfig.collectAsState()
    val isSyncing by viewModel.isSyncingFinance.collectAsState()
    val statusMsg by viewModel.financeSyncStatus.collectAsState()

    var provider by remember(savedConfig) { mutableStateOf(savedConfig.provider) }
    var apiKey by remember(savedConfig) { mutableStateOf(savedConfig.apiKey) }
    var customUrl by remember(savedConfig) { mutableStateOf(savedConfig.customUrl) }
    var symbolsCsv by remember(savedConfig) { mutableStateOf(savedConfig.symbolsCsv) }
    var showKey by remember { mutableStateOf(false) }

    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false)
    ) {
        Scaffold(
            modifier = Modifier.fillMaxSize(),
            containerColor = EnvoyBackground,
            topBar = {
                TopAppBar(
                    title = {
                        Text(
                            "Finance / Stocks Tile",
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.SemiBold,
                            color = EnvoyTextPrimary
                        )
                    },
                    navigationIcon = {
                        IconButton(onClick = onDismiss) {
                            Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Back", tint = EnvoyTextPrimary)
                        }
                    },
                    colors = TopAppBarDefaults.topAppBarColors(containerColor = EnvoyBackground)
                )
            }
        ) { innerPadding ->
            LazyColumn(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(innerPadding)
                    .padding(horizontal = 16.dp),
                contentPadding = PaddingValues(top = 8.dp, bottom = 24.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                item {
                    Text(
                        "Connect your own stock API key to push up to 7 live ticker quotes to your Band's Finance tile.",
                        style = MaterialTheme.typography.bodySmall,
                        color = EnvoyTextSecondary
                    )
                }

                item {
                    Text("Stock Data Provider", style = MaterialTheme.typography.labelMedium, color = EnvoyTextSecondary)
                    Spacer(modifier = Modifier.height(6.dp))
                    FlowRow(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                        verticalArrangement = Arrangement.spacedBy(4.dp)
                    ) {
                        FinanceProvider.entries.forEach { p ->
                            FilterChip(
                                selected = provider == p,
                                onClick = { provider = p },
                                label = { Text(p.label, fontSize = 11.sp) }
                            )
                        }
                    }
                }

                item {
                    if (provider == FinanceProvider.CUSTOM_URL) {
                        OutlinedTextField(
                            value = customUrl,
                            onValueChange = { customUrl = it },
                            label = { Text("Custom Quote JSON URL") },
                            placeholder = { Text("https://my-api.example/quote?symbol={SYMBOL}") },
                            singleLine = true,
                            modifier = Modifier.fillMaxWidth()
                        )
                    } else {
                        OutlinedTextField(
                            value = apiKey,
                            onValueChange = { apiKey = it },
                            label = { Text("${provider.label} API Key") },
                            singleLine = true,
                            visualTransformation = if (showKey) VisualTransformation.None else PasswordVisualTransformation(),
                            trailingIcon = {
                                IconButton(onClick = { showKey = !showKey }) {
                                    Icon(
                                        if (showKey) Icons.Default.VisibilityOff else Icons.Default.Visibility,
                                        contentDescription = null,
                                        modifier = Modifier.size(18.dp)
                                    )
                                }
                            },
                            modifier = Modifier.fillMaxWidth()
                        )
                    }
                    Text(
                        provider.keyHint,
                        style = MaterialTheme.typography.labelSmall,
                        color = EnvoyTextSecondary,
                        modifier = Modifier.padding(top = 4.dp)
                    )
                }

                item {
                    OutlinedTextField(
                        value = symbolsCsv,
                        onValueChange = { symbolsCsv = it },
                        label = { Text("Ticker Symbols (up to 7, comma-separated)") },
                        placeholder = { Text("AAPL, MSFT, SPY, NVDA") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth()
                    )
                }

                item {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        OutlinedButton(
                            onClick = {
                                viewModel.saveFinanceTileConfig(
                                    savedConfig.copy(
                                        provider = provider,
                                        apiKey = apiKey,
                                        customUrl = customUrl,
                                        symbolsCsv = symbolsCsv
                                    )
                                )
                            },
                            modifier = Modifier.weight(1f)
                        ) {
                            Text("Save")
                        }
                        Button(
                            onClick = {
                                val updated = savedConfig.copy(
                                    provider = provider,
                                    apiKey = apiKey,
                                    customUrl = customUrl,
                                    symbolsCsv = symbolsCsv
                                )
                                viewModel.saveFinanceTileConfig(updated)
                                viewModel.syncFinanceTileNow()
                            },
                            enabled = !isSyncing,
                            modifier = Modifier.weight(1f)
                        ) {
                            if (isSyncing) {
                                CircularProgressIndicator(modifier = Modifier.size(16.dp), strokeWidth = 2.dp)
                            } else {
                                Text(if (isConnected) "Sync to Band" else "Test Fetch")
                            }
                        }
                    }
                }

                if (!statusMsg.isNullOrBlank()) {
                    item {
                        FluentCard(modifier = Modifier.fillMaxWidth(), shape = RoundedCornerShape(10.dp)) {
                            Text(
                                statusMsg!!,
                                style = MaterialTheme.typography.bodySmall,
                                color = EnvoyPrimaryLight,
                                modifier = Modifier.padding(12.dp)
                            )
                        }
                    }
                }
            }
        }
    }
}
