@file:Suppress("FunctionName")

package com.shiro.reband

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.filled.Compress
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.shiro.reband.ui.theme.*
import kotlinx.coroutines.launch

@Composable
fun HealthTab(viewModel: BandViewModel) {
    LaunchedEffect(viewModel) { viewModel.refreshActivityAndLastReadings() }
    val context = LocalContext.current
    val coroutineScope = rememberCoroutineScope()
    val isConnected by viewModel.isConnected.collectAsState()
    val bandClass by viewModel.bandClass.collectAsState()
    val hrReading by viewModel.hrReading.collectAsState()
    val latestSleep by viewModel.latestBandSleepStats.collectAsState()
    val sleepSessions by viewModel.bandSleepSessions.collectAsState()
    val contactState by viewModel.contactState.collectAsState()
    val activeSubscriptions by viewModel.activeSubscriptions.collectAsState()
    val userSettings by viewModel.userSettings.collectAsState()
    val lastRecordedHr by viewModel.lastRecordedHeartRate.collectAsState()
    val lastRecordedSkinTemp by viewModel.lastRecordedSkinTemp.collectAsState()
    val recentSkinTemps by viewModel.recentSkinTemps.collectAsState()
    val weightEntries by viewModel.weightEntries.collectAsState()
    val stepReading by viewModel.stepReading.collectAsState()
    val caloriesReading by viewModel.caloriesReading.collectAsState()
    val hrCheckInMode by viewModel.heartRateCheckInMode.collectAsState()
    val isHrCheckInActive by viewModel.isHeartRateCheckInActive.collectAsState()
    val hrCheckInStatus by viewModel.heartRateCheckInStatus.collectAsState()
    val stressSnapshots by viewModel.stressSnapshots.collectAsState()
    val uvChecks by viewModel.uvChecks.collectAsState()

    var showLogWeightDialog by rememberSaveable { mutableStateOf(false) }
    var showEditGoalsDialog by rememberSaveable { mutableStateOf(false) }
    var showCalmCheckInDialog by remember { mutableStateOf(false) }
    var activeSensorTool by remember { mutableStateOf<HealthSensorTool?>(null) }

    val isHrSubscribed = BandSensor.HeartRate in activeSubscriptions

    val fallbackRestingHr = latestSleep?.restingHeartRate?.takeIf { it > 0 }
        ?: sleepSessions.firstOrNull()?.restingHeartRate?.takeIf { it > 0 }
    val recordedHr = lastRecordedHr?.takeIf { it.bpm > 0 }
    val displayBpm = hrReading?.bpm?.takeIf { it > 0 } ?: recordedHr?.bpm ?: fallbackRestingHr
    val hrStatusLine = when {
        isHrCheckInActive ->
            if (hrReading != null && hrReading!!.quality == 0 && hrReading!!.bpm > 0) "Check-in · Locking reading"
            else "Check-in · Acquiring optical lock…"
        isHrSubscribed && hrReading != null && hrReading!!.bpm > 0 ->
            if (hrReading!!.quality == 0) "Live · Locked signal" else "Live · Acquiring lock"
        recordedHr != null -> "Last reading · ${BandUnitFormatter.formatRelativeAge(recordedHr.timestamp)}"
        hrReading != null && hrReading!!.bpm > 0 ->
            if (hrReading!!.quality == 0) "Recent · Locked signal" else "Recent · Acquiring lock"
        fallbackRestingHr != null -> "Latest resting HR · Tap Check now or toggle live"
        isConnected -> "Tap Check now or toggle live to read optical HR"
        else -> "Connect your Band to monitor vitals"
    }

    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 4.dp, bottom = 112.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        // ── 1. Heart Rate & Wrist Contact Hero Card ───────────────────────
        item {
            FluentCard(shape = RoundedCornerShape(12.dp)) {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(16.dp)
                ) {
                    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                Icon(
                                    FluentIcons.FavoriteFilled,
                                    contentDescription = null,
                                    tint = EnvoyHeartRate,
                                    modifier = Modifier.size(18.dp)
                                )
                                Text(
                                    "Heart rate",
                                    style = MaterialTheme.typography.labelLarge,
                                    fontWeight = FontWeight.Medium,
                                    color = Color.White.copy(alpha = 0.90f)
                                )
                            }
                            FluentStatusBadge(
                                text = when (contactState) {
                                    true -> "Worn on wrist"
                                    false -> "Not worn"
                                    null -> if (isConnected) "Standby" else "Offline"
                                },
                                accent = when (contactState) {
                                    true -> EnvoyConnected
                                    false -> EnvoyWarning
                                    null -> EnvoyTextSecondary
                                }
                            )
                        }

                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Column(modifier = Modifier.weight(1f)) {
                                Row(
                                    verticalAlignment = Alignment.Bottom,
                                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                                ) {
                                    Text(
                                        text = displayBpm?.toString() ?: "—",
                                        style = MaterialTheme.typography.displayMedium,
                                        fontWeight = FontWeight.Light,
                                        color = Color.White
                                    )
                                    if (displayBpm != null) {
                                        Text(
                                            text = "bpm",
                                            style = MaterialTheme.typography.titleSmall,
                                            color = Color.White.copy(alpha = 0.75f),
                                            modifier = Modifier.padding(bottom = 8.dp)
                                        )
                                    }
                                }
                                Text(
                                    text = hrStatusLine,
                                    style = MaterialTheme.typography.bodySmall,
                                    color = Color.White.copy(alpha = 0.78f)
                                )
                            }

                            Column(
                                horizontalAlignment = Alignment.CenterHorizontally,
                                verticalArrangement = Arrangement.spacedBy(2.dp)
                            ) {
                                Switch(
                                    checked = isHrSubscribed,
                                    onCheckedChange = { viewModel.toggleSubscription(BandSensor.HeartRate, !isHrSubscribed) },
                                    enabled = isConnected,
                                    modifier = Modifier.semantics { contentDescription = "Heart rate live readings" }
                                )
                                Text(
                                    text = if (isHrSubscribed) "Live" else "Off",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = if (isHrSubscribed) EnvoyConnected else Color.White.copy(alpha = 0.65f)
                                )
                            }
                        }

                        HorizontalDivider(color = Color.White.copy(alpha = 0.12f))
                        Column(
                            modifier = Modifier.fillMaxWidth(),
                            verticalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Text(
                                    text = "Background HR check-ins",
                                    style = MaterialTheme.typography.labelMedium,
                                    fontWeight = FontWeight.SemiBold,
                                    color = Color.White
                                )
                                if (isConnected && !isHrSubscribed) {
                                    Surface(
                                        shape = RoundedCornerShape(8.dp),
                                        color = Color.White.copy(alpha = if (isHrCheckInActive) 0.10f else 0.16f),
                                        modifier = Modifier
                                            .clip(RoundedCornerShape(8.dp))
                                            .clickable(enabled = !isHrCheckInActive) {
                                                viewModel.triggerHeartRateCheckInNow()
                                            }
                                    ) {
                                        Text(
                                            text = if (isHrCheckInActive) "Checking…" else "Check now",
                                            style = MaterialTheme.typography.labelSmall,
                                            fontWeight = FontWeight.SemiBold,
                                            color = Color.White,
                                            modifier = Modifier.padding(horizontal = 10.dp, vertical = 5.dp)
                                        )
                                    }
                                }
                            }
                            Text(
                                text = when {
                                    isHrCheckInActive ->
                                        "Check-in active · auto-stops on optical lock."
                                    hrCheckInMode.isPeriodic && contactState == false ->
                                        "Every ${hrCheckInMode.shortLabel} while worn · paused while off-wrist."
                                    hrCheckInMode.isPeriodic ->
                                        "Samples optical HR every ${hrCheckInMode.shortLabel} while worn (~15s window), then turns the LED off."
                                    hrCheckInMode.isContinuous ->
                                        "Streams optical HR continuously while connected (high Band battery drain)."
                                    else ->
                                        "Band tracks sleep on its own; phone-side HR check-ins are off."
                                },
                                style = MaterialTheme.typography.labelSmall,
                                color = Color.White.copy(alpha = 0.72f)
                            )
                            HeartRateCheckInModeRow(
                                selected = hrCheckInMode,
                                onSelect = { viewModel.setHeartRateCheckInMode(it) }
                            )
                            hrCheckInStatus?.let { status ->
                                Text(
                                    text = status,
                                    style = MaterialTheme.typography.labelSmall,
                                    color = Color.White.copy(alpha = 0.85f)
                                )
                            }
                        }
                    }
                }
            }
        }

        // ── 2. Weight & Body Tracker ──────────────────────────────────────
        item {
            WeightTrackerCard(
                entriesDesc = weightEntries,
                userSettings = userSettings,
                onOpenLogDialog = { showLogWeightDialog = true }
            )
        }

        // ── 3. Health Goals ───────────────────────────────────────────────
        item {
            val lastSleepMinutes = ((latestSleep?.durationSeconds
                ?: sleepSessions.firstOrNull()?.durationSeconds ?: 0L) / 60L).toInt()
            val currentWeightKg = weightEntries.firstOrNull()?.weightKg ?: userSettings.weightKg
            HealthGoalsCard(
                userSettings = userSettings,
                todaySteps = stepReading?.steps,
                todayCalories = caloriesReading?.caloriesToday,
                lastSleepMinutes = lastSleepMinutes,
                currentWeightKg = currentWeightKg,
                onEditGoals = { showEditGoalsDialog = true }
            )
        }

        item {
            Text("Health tools", style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.SemiBold, color = EnvoyTextPrimary)
        }
        item {
            val baseline = BandHealthEngine.computeSkinTempBaseline(
                lastRecordedSkinTemp?.tempCelsius?.toDouble(), recentSkinTemps.drop(1))
            HealthToolRow("Personal baseline & recovery trend", "Skin temperature",
                baseline?.let { BandHealthEngine.formatTempDelta(it.deltaCelsius, userSettings.tempMetric) }
                    ?: "Build your baseline with daily readings",
                FluentIcons.Thermostat, EnvoyCalories) { activeSensorTool = HealthSensorTool.SkinTemp }
        }
        item {
            val last = stressSnapshots.firstOrNull()
            HealthToolRow("Stress snapshot", "Skin response · GSR",
                last?.let { "Last check ${it.stressScore}/100 · Compare calm scores" }
                    ?: "Compare calm scores before and after breathing",
                FluentIcons.Bolt, EnvoyWarning) { activeSensorTool = HealthSensorTool.StressGsr }
        }
        item {
            HealthToolRow("Sun-safety calculator", "UV exposure",
                (uvChecks.firstOrNull()?.let { "Last UV check · ${it.levelName}   ·   " } ?: "") + "Sunscreen timer",
                FluentIcons.WbSunny, EnvoyDistance) { activeSensorTool = HealthSensorTool.UvAdvisor }
        }
        if (bandClass.hasBarometer) {
            item {
                HealthToolRow("Pressure drop alerts", "Barometer · Band 2",
                    "Migraine trigger tracking & live altimeter", Icons.Default.Compress, EnvoySecondary) {
                    activeSensorTool = HealthSensorTool.Barometer
                }
            }
        }

        // ── 6.5. Compact Health Connect Quick-Sync Row ────────────────────
        if (HealthConnectSyncManager.getAvailability(context) == HealthConnectSyncManager.Availability.AVAILABLE) {
            item {
                var hcSyncing by remember { mutableStateOf(false) }
                var hcSummary by remember { mutableStateOf(HealthConnectSyncManager.getLastSyncSummary(context)) }
                val hcEnabled = HealthConnectSyncManager.isEnabled(context)
                FluentCard(shape = RoundedCornerShape(12.dp)) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 16.dp, vertical = 12.dp),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(10.dp),
                            modifier = Modifier.weight(1f)
                        ) {
                            Icon(
                                FluentIcons.FavoriteFilled,
                                contentDescription = null,
                                tint = EnvoyConnected,
                                modifier = Modifier.size(18.dp)
                            )
                            Column {
                                Text(
                                    "Health Connect",
                                    style = MaterialTheme.typography.titleSmall,
                                    fontWeight = FontWeight.Medium,
                                    color = EnvoyTextPrimary
                                )
                                Text(
                                    text = if (hcEnabled) hcSummary else "Off · Enable in Settings to sync vitals",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = EnvoyTextMuted,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                            }
                        }
                        if (hcEnabled) {
                            Spacer(Modifier.width(8.dp))
                            TextButton(
                                onClick = {
                                    hcSyncing = true
                                    coroutineScope.launch {
                                        val res = HealthConnectSyncManager.syncNow(context)
                                        hcSummary = res.toSummaryText()
                                        hcSyncing = false
                                    }
                                },
                                enabled = !hcSyncing
                            ) {
                                Text(if (hcSyncing) "Syncing…" else "Sync")
                            }
                        }
                    }
                }
            }
        }

    }

    if (showLogWeightDialog) {
        LogWeightDialog(
            entriesDesc = weightEntries,
            userSettings = userSettings,
            isConnected = isConnected,
            onDismiss = { showLogWeightDialog = false },
            onLogWeight = { kg, note, syncToBand ->
                viewModel.logWeightEntry(kg, note, syncToBand)
            },
            onDeleteEntry = { id -> viewModel.deleteWeightEntry(id) }
        )
    }

    if (showEditGoalsDialog) {
        EditHealthGoalsDialog(
            userSettings = userSettings,
            onDismiss = { showEditGoalsDialog = false },
            onSave = { steps, cals, sleepMins, targetKg ->
                viewModel.updateHealthGoals(steps, cals, sleepMins, targetKg)
            }
        )
    }

    if (showCalmCheckInDialog && isConnected) {
        CalmCheckInDialog(viewModel) { showCalmCheckInDialog = false }
    }
    LaunchedEffect(isConnected, bandClass) {
        if (!isConnected) showCalmCheckInDialog = false
        if (!bandClass.hasBarometer && activeSensorTool == HealthSensorTool.Barometer) activeSensorTool = null
    }

    activeSensorTool?.takeIf { it != HealthSensorTool.Barometer || bandClass.hasBarometer }?.let { tool ->
        HealthSensorToolDialog(
            tool = tool,
            viewModel = viewModel,
            onOpenCalmCheckIn = { showCalmCheckInDialog = true },
            onDismiss = { activeSensorTool = null }
        )
    }
}

@Composable
private fun HealthToolRow(
    title: String, sensor: String, detail: String, icon: ImageVector, accent: Color, onClick: () -> Unit
) {
    FluentCard(modifier = Modifier.fillMaxWidth().clickable(onClick = onClick), shape = RoundedCornerShape(16.dp)) {
        Row(Modifier.fillMaxWidth().padding(16.dp), verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            Icon(icon, null, tint = accent, modifier = Modifier.size(44.dp)
                .background(accent.copy(alpha = 0.12f), CircleShape).padding(10.dp))
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                Text(sensor, style = MaterialTheme.typography.labelMedium, color = accent)
                Text(title, style = MaterialTheme.typography.titleMedium, color = EnvoyTextPrimary,
                    fontWeight = FontWeight.SemiBold)
                Text(detail, style = MaterialTheme.typography.bodySmall, color = EnvoyTextSecondary)
            }
            Icon(Icons.AutoMirrored.Filled.KeyboardArrowRight, null, tint = EnvoyTextMuted)
        }
    }
}
