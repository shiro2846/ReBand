@file:Suppress("FunctionName")

package com.shiro.reband

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.shiro.reband.ui.theme.*

/**
 * Full-screen dialog allowing users to customize the exact on-wrist metrics shown on their Band
 * during Run and Bike workouts, plus the Bike split alert distance (Facility 0xD0).
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ActivityDisplayMetricsDialog(
    viewModel: BandViewModel,
    onDismiss: () -> Unit
) {
    val isConnected by viewModel.isConnected.collectAsState()
    val bandClass by viewModel.bandClass.collectAsState()
    val userSettings by viewModel.userSettings.collectAsState()
    val config by viewModel.activityMetricsConfig.collectAsState()
    val isSyncing by viewModel.isSyncingActivityMetrics.collectAsState()
    val statusMsg by viewModel.activityMetricsStatus.collectAsState()

    var selectedMode by remember { mutableStateOf(0) } // 0 = Run, 1 = Bike
    val runSlots = BandActivityMetricsCodec.runSlotCount(bandClass)
    val bikeSlots = BandActivityMetricsCodec.bikeSlotCount(bandClass)

    var runMetrics by remember(config, runSlots) {
        mutableStateOf(
            List(runSlots) { idx -> config.runMetrics.getOrNull(idx) ?: BandRunDisplayMetric.NONE }
        )
    }
    var bikeMetrics by remember(config, bikeSlots) {
        mutableStateOf(
            List(bikeSlots) { idx -> config.bikeMetrics.getOrNull(idx) ?: BandBikeDisplayMetric.NONE }
        )
    }
    var bikeSplit by remember(config) { mutableStateOf(config.bikeSplitMultiplier.coerceIn(1, 50)) }
    val distUnit = if (userSettings.distanceMetric) "km" else "mi"

    val runOptions = remember(bandClass) {
        if (bandClass == BandClass.CARGO) BandRunDisplayMetric.entries.filter { !it.band2Only }
        else BandRunDisplayMetric.entries
    }
    val bikeOptions = remember(bandClass) {
        if (bandClass == BandClass.CARGO) BandBikeDisplayMetric.entries.filter { !it.band2Only }
        else BandBikeDisplayMetric.entries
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
                            "Band Run & Bike Display",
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
                        if (isConnected) {
                            TextButton(
                                onClick = { viewModel.readActivityDisplayMetricsFromBand() },
                                enabled = !isSyncing
                            ) {
                                Text("Read Band", fontSize = 12.sp)
                            }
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
                            .padding(horizontal = 16.dp, vertical = 12.dp),
                        horizontalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        OutlinedButton(
                            onClick = {
                                if (selectedMode == 0) {
                                    runMetrics = if (bandClass == BandClass.CARGO) BandRunDisplayMetric.DEFAULT_BAND1 else BandRunDisplayMetric.DEFAULT_BAND2
                                } else {
                                    bikeMetrics = if (bandClass == BandClass.CARGO) BandBikeDisplayMetric.DEFAULT_BAND1 else BandBikeDisplayMetric.DEFAULT_BAND2
                                    bikeSplit = 5
                                }
                            },
                            modifier = Modifier.weight(1f)
                        ) {
                            Text("Reset Defaults")
                        }
                        Button(
                            onClick = {
                                val updated = BandActivityMetricsConfig(
                                    runMetrics = runMetrics,
                                    bikeMetrics = bikeMetrics,
                                    bikeSplitMultiplier = bikeSplit
                                )
                                viewModel.saveAndSyncActivityDisplayMetrics(updated)
                            },
                            enabled = !isSyncing,
                            modifier = Modifier.weight(1f)
                        ) {
                            if (isSyncing) {
                                CircularProgressIndicator(modifier = Modifier.size(16.dp), strokeWidth = 2.dp)
                            } else {
                                Text(if (isConnected) "Sync to Band" else "Save Locally")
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
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        FilterChip(
                            selected = selectedMode == 0,
                            onClick = { selectedMode = 0 },
                            label = { Text("Run ($runSlots slots)") },
                            modifier = Modifier.weight(1f)
                        )
                        FilterChip(
                            selected = selectedMode == 1,
                            onClick = { selectedMode = 1 },
                            label = { Text("Bike ($bikeSlots slots)") },
                            modifier = Modifier.weight(1f)
                        )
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

                if (selectedMode == 0) {
                    item {
                        Text(
                            "Choose the stats displayed on your Band screen while running (slots 1–3 appear on the main screen; remaining slots appear as you swipe).",
                            style = MaterialTheme.typography.bodySmall,
                            color = EnvoyTextSecondary
                        )
                    }
                    itemsIndexed(runMetrics) { idx, current ->
                        var expanded by remember { mutableStateOf(false) }
                        FluentCard(modifier = Modifier.fillMaxWidth(), shape = RoundedCornerShape(10.dp)) {
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(horizontal = 14.dp, vertical = 10.dp),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Column {
                                    Text("Slot ${idx + 1}", style = MaterialTheme.typography.labelSmall, color = EnvoyTextSecondary)
                                    Text(current.label, style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.SemiBold, color = EnvoyTextPrimary)
                                }
                                Box {
                                    OutlinedButton(onClick = { expanded = true }) {
                                        Text("Change", fontSize = 12.sp)
                                    }
                                    DropdownMenu(expanded = expanded, onDismissRequest = { expanded = false }) {
                                        runOptions.forEach { option ->
                                            DropdownMenuItem(
                                                text = { Text(option.label) },
                                                onClick = {
                                                    val updated = runMetrics.toMutableList()
                                                    // Swap if option is already in another slot (except NONE)
                                                    if (option != BandRunDisplayMetric.NONE) {
                                                        val existingIdx = updated.indexOf(option)
                                                        if (existingIdx >= 0 && existingIdx != idx) {
                                                            updated[existingIdx] = current
                                                        }
                                                    }
                                                    updated[idx] = option
                                                    runMetrics = updated
                                                    expanded = false
                                                }
                                            )
                                        }
                                    }
                                }
                            }
                        }
                    }
                } else {
                    item {
                        FluentCard(modifier = Modifier.fillMaxWidth(), shape = RoundedCornerShape(10.dp)) {
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(horizontal = 14.dp, vertical = 10.dp),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Column(modifier = Modifier.weight(1f)) {
                                    Text("Bike Split Alert Distance", style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.SemiBold, color = EnvoyTextPrimary)
                                    Text("Buzz & record a split every $bikeSplit $distUnit", style = MaterialTheme.typography.bodySmall, color = EnvoyTextSecondary)
                                }
                                Row(verticalAlignment = Alignment.CenterVertically) {
                                    IconButton(onClick = { if (bikeSplit > 1) bikeSplit-- }) {
                                        Icon(Icons.Default.Remove, contentDescription = "Decrease split distance", tint = EnvoyTextPrimary)
                                    }
                                    Text(
                                        "$bikeSplit",
                                        style = MaterialTheme.typography.titleMedium,
                                        fontWeight = FontWeight.Bold,
                                        color = EnvoyPrimaryLight,
                                        modifier = Modifier.padding(horizontal = 6.dp)
                                    )
                                    IconButton(onClick = { if (bikeSplit < 50) bikeSplit++ }) {
                                        Icon(Icons.Default.Add, contentDescription = "Increase split distance", tint = EnvoyTextPrimary)
                                    }
                                }
                            }
                        }
                    }
                    itemsIndexed(bikeMetrics) { idx, current ->
                        var expanded by remember { mutableStateOf(false) }
                        FluentCard(modifier = Modifier.fillMaxWidth(), shape = RoundedCornerShape(10.dp)) {
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(horizontal = 14.dp, vertical = 10.dp),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Column {
                                    Text("Slot ${idx + 1}", style = MaterialTheme.typography.labelSmall, color = EnvoyTextSecondary)
                                    Text(current.label, style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.SemiBold, color = EnvoyTextPrimary)
                                }
                                Box {
                                    OutlinedButton(onClick = { expanded = true }) {
                                        Text("Change", fontSize = 12.sp)
                                    }
                                    DropdownMenu(expanded = expanded, onDismissRequest = { expanded = false }) {
                                        bikeOptions.forEach { option ->
                                            DropdownMenuItem(
                                                text = { Text(option.label) },
                                                onClick = {
                                                    val updated = bikeMetrics.toMutableList()
                                                    if (option != BandBikeDisplayMetric.NONE) {
                                                        val existingIdx = updated.indexOf(option)
                                                        if (existingIdx >= 0 && existingIdx != idx) {
                                                            updated[existingIdx] = current
                                                        }
                                                    }
                                                    updated[idx] = option
                                                    bikeMetrics = updated
                                                    expanded = false
                                                }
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
    }
}
