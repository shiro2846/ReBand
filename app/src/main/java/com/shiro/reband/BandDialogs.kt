@file:Suppress("FunctionName")

package com.shiro.reband

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.BorderStroke
import androidx.health.connect.client.PermissionController
import kotlinx.coroutines.launch
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import kotlin.math.roundToInt
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.shiro.reband.ui.theme.*

// ─── 1. BAND INFORMATION DIALOG (FROM MOCKUP SCREEN 7) ─────────────────────────

@Composable
fun BandInformationDialog(
    viewModel: BandViewModel,
    onDismiss: () -> Unit,
    onOpenOobe: () -> Unit,
    onOpenConnectSheet: () -> Unit
) {
    val isConnected by viewModel.isConnected.collectAsState()
    val deviceInfo by viewModel.deviceInfo.collectAsState()
    val batteryInfo by viewModel.batteryInfo.collectAsState()
    val isRefreshingBattery by viewModel.isRefreshingBattery.collectAsState()
    val currentDeviceAddress by viewModel.currentDeviceAddress.collectAsState()
    val currentDeviceName by viewModel.currentDeviceName.collectAsState()
    val contactState by viewModel.contactState.collectAsState()
    val bandClass by viewModel.bandClass.collectAsState()

    AlertDialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false),
        modifier = Modifier
            .fillMaxWidth(0.92f)
            .padding(vertical = 24.dp),
        title = {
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
                        imageVector = FluentIcons.Watch,
                        contentDescription = null,
                        tint = EnvoyPrimaryLight
                    )
                    Text(
                        text = "Band Information",
                        style = MaterialTheme.typography.titleLarge,
                        fontWeight = FontWeight.Bold,
                        color = EnvoyTextPrimary
                    )
                }
                IconButton(onClick = onDismiss) {
                    Icon(FluentIcons.Close, contentDescription = "Close", tint = EnvoyTextSecondary)
                }
            }
        },
        text = {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(14.dp)
            ) {
                // Curved Band Mockup Card Header
                FluentCard(
                    modifier = Modifier.fillMaxWidth(),
                    shape = RoundedCornerShape(12.dp)) {
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .background(
                                Brush.verticalGradient(
                                    listOf(
                                        EnvoyPrimaryDark.copy(alpha = 0.3f),
                                        EnvoySurfaceElevated
                                    )
                                )
                            )
                            .padding(16.dp),
                        contentAlignment = Alignment.Center
                    ) {
                        Column(horizontalAlignment = Alignment.CenterHorizontally) {
                            // Stylized Curved Band Display
                            Box(
                                modifier = Modifier
                                    .width(180.dp)
                                    .height(60.dp)
                                    .clip(RoundedCornerShape(12.dp))
                                    .border(2.dp, EnvoyPrimaryLight, RoundedCornerShape(12.dp))
                                    .background(Color.Black),
                                contentAlignment = Alignment.Center
                            ) {
                                Text(
                                    text = "10:15",
                                    fontWeight = FontWeight.Bold,
                                    fontSize = 20.sp,
                                    color = Color.White
                                )
                            }
                            Spacer(modifier = Modifier.height(10.dp))
                            Text(
                                text = currentDeviceName ?: bandClass.displayName,
                                style = MaterialTheme.typography.titleMedium,
                                fontWeight = FontWeight.Bold,
                                color = EnvoyTextPrimary
                            )
                            Spacer(modifier = Modifier.height(4.dp))
                            Surface(
                                shape = RoundedCornerShape(12.dp),
                                color = if (isConnected) EnvoyConnected.copy(alpha = 0.2f) else EnvoyTextMuted.copy(alpha = 0.2f)
                            ) {
                                Row(
                                    modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                                ) {
                                    Box(
                                        modifier = Modifier
                                            .size(8.dp)
                                            .clip(CircleShape)
                                            .background(if (isConnected) EnvoyConnected else Color.Gray)
                                    )
                                    Text(
                                        text = if (isConnected) "Connected & Synced" else "Disconnected",
                                        style = MaterialTheme.typography.labelMedium,
                                        fontWeight = FontWeight.SemiBold,
                                        color = if (isConnected) EnvoyConnected else EnvoyTextSecondary
                                    )
                                }
                            }
                        }
                    }
                }

                // Specifications List
                FluentCard(
                    modifier = Modifier.fillMaxWidth(),
                    shape = RoundedCornerShape(12.dp)) {
                    Column(
                        modifier = Modifier.padding(14.dp),
                        verticalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        InfoRow(
                            label = "Battery Level",
                            value = "${batteryInfo?.percent?.let { "$it%" } ?: "--%"}",
                            trailing = {
                                IconButton(
                                    onClick = { viewModel.refreshBattery() },
                                    modifier = Modifier.size(24.dp),
                                    enabled = isConnected && !isRefreshingBattery
                                ) {
                                    if (isRefreshingBattery) {
                                        CircularProgressIndicator(modifier = Modifier.size(14.dp), strokeWidth = 2.dp)
                                    } else {
                                        Icon(
                                            FluentIcons.Refresh,
                                            contentDescription = "Refresh Battery",
                                            tint = EnvoyPrimaryLight,
                                            modifier = Modifier.size(16.dp)
                                        )
                                    }
                                }
                            }
                        )
                        HorizontalDivider(color = EnvoyBorderSubtle)
                        InfoRow(
                            label = "Hardware Model",
                            value = bandClass.displayName + if (bandClass != BandClass.UNKNOWN) " (${bandClass.generationName})" else ""
                        )
                        HorizontalDivider(color = EnvoyBorderSubtle)
                        InfoRow(label = "Firmware Version", value = deviceInfo?.firmwareVersion ?: "2.0.5312.0 26 R")
                        HorizontalDivider(color = EnvoyBorderSubtle)
                        InfoRow(label = "Hardware Version", value = deviceInfo?.hardwareVersion ?: "--")
                        HorizontalDivider(color = EnvoyBorderSubtle)
                        InfoRow(label = "Bluetooth Address", value = currentDeviceAddress ?: "--", isMonospace = true)
                        HorizontalDivider(color = EnvoyBorderSubtle)
                        InfoRow(
                            label = "Wrist Contact",
                            value = when (contactState) {
                                true -> "Worn on Wrist"
                                false -> "Not Worn"
                                null -> "Unknown"
                            }
                        )
                    }
                }

                // Quick Tools in Info Dialog
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    OutlinedButton(
                        onClick = onOpenOobe,
                        modifier = Modifier.weight(1f),
                        shape = RoundedCornerShape(8.dp)
                    ) {
                        Icon(FluentIcons.Build, contentDescription = null, modifier = Modifier.size(16.dp))
                        Spacer(modifier = Modifier.width(4.dp))
                        Text("Fresh Setup (OOBE)", fontSize = 11.sp, maxLines = 1)
                    }

                    if (isConnected) {
                        Button(
                            onClick = { viewModel.disconnect() },
                            colors = ButtonDefaults.buttonColors(
                                containerColor = Color(0xFFD13438),
                                contentColor = Color.White
                            ),
                            modifier = Modifier.weight(1f),
                            shape = RoundedCornerShape(8.dp)
                        ) {
                            Icon(Icons.Default.BluetoothDisabled, contentDescription = null, modifier = Modifier.size(16.dp))
                            Spacer(modifier = Modifier.width(4.dp))
                            Text("Disconnect", fontSize = 11.sp, fontWeight = FontWeight.SemiBold, maxLines = 1)
                        }
                    } else {
                        Button(
                            onClick = onOpenConnectSheet,
                            modifier = Modifier.weight(1f),
                            shape = RoundedCornerShape(8.dp)
                        ) {
                            Icon(FluentIcons.Bluetooth, contentDescription = null, modifier = Modifier.size(16.dp))
                            Spacer(modifier = Modifier.width(4.dp))
                            Text("Connect", fontSize = 11.sp, maxLines = 1)
                        }
                    }
                }
            }
        },
        confirmButton = {
            TextButton(onClick = onDismiss) {
                Text("Done", color = EnvoyPrimaryLight)
            }
        },
        containerColor = EnvoySurface
    )
}


@Composable
private fun InfoRow(
    label: String,
    value: String,
    isMonospace: Boolean = false,
    trailing: @Composable (() -> Unit)? = null
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.bodySmall,
            color = EnvoyTextSecondary
        )
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            Text(
                text = value,
                style = MaterialTheme.typography.bodyMedium,
                fontWeight = FontWeight.SemiBold,
                fontFamily = if (isMonospace) FontFamily.Monospace else com.shiro.reband.ui.theme.Selawik,
                color = EnvoyTextPrimary
            )
            trailing?.invoke()
        }
    }
}

// ─── 2. SETTINGS DIALOG (FROM MOCKUP SCREEN 6) ─────────────────────────────────

@Composable
fun SettingsDialog(
    viewModel: BandViewModel,
    onDismiss: () -> Unit,
    onOpenDiagnostics: () -> Unit,
    onOpenFirstTimeSetup: () -> Unit = {}
) {
    val context = LocalContext.current
    val isConnected by viewModel.isConnected.collectAsState()
    val userSettings by viewModel.userSettings.collectAsState()
    val isSyncingProfile by viewModel.isSyncingProfile.collectAsState()
    val profileSyncStatus by viewModel.profileSyncStatus.collectAsState()
    val lastTimeSyncMillis by viewModel.lastTimeSyncMillis.collectAsState()

    var profileName by remember(userSettings) { mutableStateOf(userSettings.displayName) }
    var distanceMetric by remember(userSettings) { mutableStateOf(userSettings.distanceMetric) }
    var tempMetric by remember(userSettings) { mutableStateOf(userSettings.tempMetric) }
    var weightMetric by remember(userSettings) { mutableStateOf(userSettings.weightMetric) }
    var use24HourClock by remember(userSettings) { mutableStateOf(userSettings.use24HourClock) }
    var gender by remember(userSettings) { mutableIntStateOf(userSettings.gender) }
    var wearWrist by remember(userSettings) { mutableStateOf(userSettings.wearWrist) }
    var heightInput by remember(userSettings, weightMetric) {
        val value = if (weightMetric) userSettings.heightCm else (userSettings.heightCm / 2.54).roundToInt()
        mutableStateOf(value.toString())
    }
    var weightInput by remember(userSettings, weightMetric) {
        val value = if (weightMetric) userSettings.weightKg.roundToInt() else (userSettings.weightKg * 2.20462262).roundToInt()
        mutableStateOf(value.toString())
    }

    val notifPrefs = remember { BandNotificationListenerService.getPrefs(context) }
    val aiPrefs = remember { AiAssistantManager.getPrefs(context) }
    val blePrefs = remember { BandBleService.getPrefs(context) }
    var pauseHubOnScreenOff by remember {
        mutableStateOf(
            viewModel.getBleService()?.pauseHubStreamsOnScreenOff
                ?: blePrefs.getBoolean(BandBleService.PREF_PAUSE_HUB_ON_SCREEN_OFF, true)
        )
    }
    var streamingSummary by remember {
        mutableStateOf(viewModel.getBleService()?.getStreamingStatusSummary() ?: "Disconnected")
    }
    val hrCheckInMode by viewModel.heartRateCheckInMode.collectAsState()
    val hrCheckInStatus by viewModel.heartRateCheckInStatus.collectAsState()

    var aiEnabled by remember { mutableStateOf(aiPrefs.getBoolean(AiAssistantManager.PREF_ENABLED, true)) }
    var aiProvider by remember { mutableStateOf(aiPrefs.getString(AiAssistantManager.PREF_PROVIDER, "gemini") ?: "gemini") }
    var geminiKey by remember { mutableStateOf(aiPrefs.getString(AiAssistantManager.PREF_GEMINI_KEY, "") ?: "") }
    var geminiModel by remember {
        val saved = aiPrefs.getString(AiAssistantManager.PREF_GEMINI_MODEL, AiAssistantManager.DEFAULT_GEMINI_MODEL) ?: AiAssistantManager.DEFAULT_GEMINI_MODEL
        mutableStateOf(if (AiAssistantManager.isDeprecatedGeminiModel(saved)) AiAssistantManager.DEFAULT_GEMINI_MODEL else saved)
    }
    var openAiKey by remember { mutableStateOf(aiPrefs.getString(AiAssistantManager.PREF_OPENAI_KEY, "") ?: "") }
    var openAiModel by remember { mutableStateOf(aiPrefs.getString(AiAssistantManager.PREF_OPENAI_MODEL, AiAssistantManager.DEFAULT_OPENAI_MODEL) ?: AiAssistantManager.DEFAULT_OPENAI_MODEL) }
    var customUrl by remember { mutableStateOf(aiPrefs.getString(AiAssistantManager.PREF_CUSTOM_URL, "") ?: "") }
    var speakTts by remember { mutableStateOf(aiPrefs.getBoolean(AiAssistantManager.PREF_SPEAK_TTS, false)) }
    var autoDailyBrief by remember { mutableStateOf(aiPrefs.getBoolean(AiAssistantManager.PREF_AUTO_DAILY_BRIEF, false)) }
    var showApiKey by remember { mutableStateOf(false) }
    var isTestingAi by remember { mutableStateOf(false) }
    var testResultText by remember { mutableStateOf<String?>(null) }

    var notificationsEnabled by remember {
        mutableStateOf(notifPrefs.getBoolean(BandNotificationListenerService.PREF_NOTIFICATIONS_ENABLED, true))
    }
    var forwardCalls by remember {
        mutableStateOf(notifPrefs.getBoolean(BandNotificationListenerService.PREF_FORWARD_CALLS, true))
    }
    var forwardMessages by remember {
        mutableStateOf(notifPrefs.getBoolean(BandNotificationListenerService.PREF_FORWARD_MESSAGES, true))
    }
    var forwardEmail by remember {
        mutableStateOf(notifPrefs.getBoolean(BandNotificationListenerService.PREF_FORWARD_EMAIL, true))
    }
    var forwardFeed by remember {
        mutableStateOf(notifPrefs.getBoolean(BandNotificationListenerService.PREF_FORWARD_FEED, true))
    }
    var showDialog by remember {
        mutableStateOf(notifPrefs.getBoolean(BandNotificationListenerService.PREF_SHOW_DIALOG, true))
    }

    var hasNotificationAccess by remember {
        mutableStateOf(BandNotificationListenerService.isNotificationAccessGranted(context))
    }
    val deviceInfo by viewModel.deviceInfo.collectAsState()
    val bandClass by viewModel.bandClass.collectAsState()
    val fwVersion = deviceInfo?.firmwareVersion ?: viewModel.getBleService()?.getBleClient()?.firmwareVersion
    val isCustomFw = remember(fwVersion, bandClass) {
        bandClass != BandClass.CARGO && BandMeTileCustom.supportsCustomMeTile(fwVersion)
    }
    val supportsModernGps = remember(fwVersion, bandClass) {
        bandClass != BandClass.CARGO && BandGpsModernEphemeris.supportsModernEphemeris(fwVersion)
    }
    val supportsOnWristSleep = remember(fwVersion, bandClass) {
        bandClass != BandClass.CARGO && BandMeTileCustom.supportsOnWristAutoSleep(fwVersion)
    }
    val gpsSettings by viewModel.gpsEphemerisSettings.collectAsState()
    val gpsStatus by viewModel.gpsEphemerisStatus.collectAsState()
    val isSyncingGps by viewModel.isSyncingEphemeris.collectAsState()
    var gpsUrlInput by remember(gpsSettings.sourceUrl) { mutableStateOf(gpsSettings.sourceUrl) }
    var bgPollInterval by remember {
        mutableStateOf(
            viewModel.getBleService()?.backgroundPollInterval
                ?: BackgroundPollInterval.fromId(blePrefs.getString(BandBleService.PREF_BG_POLL_INTERVAL, null))
        )
    }
    var defaultSleepMode by remember {
        val saved = blePrefs.getString(BandBleService.PREF_DEFAULT_SLEEP_VIEW, SleepAssessmentMode.CLASSIC.name)
        mutableStateOf(SleepAssessmentMode.entries.firstOrNull { it.name == saved } ?: SleepAssessmentMode.CLASSIC)
    }
    val sleepMonitorFlow = remember(viewModel.getBleService()) {
        viewModel.getBleService()?.sleepMonitor?.state ?: kotlinx.coroutines.flow.MutableStateFlow(SleepMonitor.State())
    }
    val sleepMonitorState by sleepMonitorFlow.collectAsState()

    val lifecycleOwner = LocalLifecycleOwner.current
    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) {
                hasNotificationAccess = BandNotificationListenerService.isNotificationAccessGranted(context)
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose {
            lifecycleOwner.lifecycle.removeObserver(observer)
        }
    }

    androidx.activity.compose.BackHandler(onBack = onDismiss)
    @OptIn(ExperimentalMaterial3Api::class)
    Scaffold(
        topBar = {
            TopAppBar(
                title = {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Icon(FluentIcons.Settings, contentDescription = null, tint = EnvoyPrimaryLight, modifier = Modifier.size(20.dp))
                        Text("Settings", style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold, color = EnvoyTextPrimary)
                    }
                },
                navigationIcon = {
                    IconButton(onClick = onDismiss) {
                        Icon(FluentIcons.ArrowBack, contentDescription = "Back", tint = EnvoyTextPrimary)
                    }
                },
                colors = TopAppBarDefaults.topAppBarColors(containerColor = EnvoyBackground)
            )
        },
        containerColor = EnvoyBackground
    ) { scaffoldPadding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(scaffoldPadding)
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 16.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp)
        ) {
                // Section -1: Profile, Units & Clock Sync
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text("Profile, Units & Clock", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.Bold, color = EnvoyPrimaryLight)
                    TextButton(
                        onClick = {
                            onDismiss()
                            onOpenFirstTimeSetup()
                        },
                        contentPadding = PaddingValues(horizontal = 8.dp, vertical = 2.dp)
                    ) {
                        Text("First-time setup", style = MaterialTheme.typography.labelSmall, color = EnvoyPrimaryLight)
                    }
                }
                FluentCard(
                    modifier = Modifier.fillMaxWidth(),
                    shape = RoundedCornerShape(12.dp)
                ) {
                    Column(
                        modifier = Modifier.padding(14.dp),
                        verticalArrangement = Arrangement.spacedBy(12.dp)
                    ) {
                        OutlinedTextField(
                            value = profileName,
                            onValueChange = { if (it.length <= 16) profileName = it },
                            label = { Text("Band name (up to 16 chars)", style = MaterialTheme.typography.labelSmall) },
                            singleLine = true,
                            modifier = Modifier.fillMaxWidth()
                        )

                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(10.dp)
                        ) {
                            OutlinedTextField(
                                value = heightInput,
                                onValueChange = { input -> heightInput = input.filter { it.isDigit() }.take(3) },
                                label = {
                                    Text(
                                        if (weightMetric) "Height (cm)" else "Height (in)",
                                        style = MaterialTheme.typography.labelSmall
                                    )
                                },
                                singleLine = true,
                                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                                modifier = Modifier.weight(1f)
                            )
                            OutlinedTextField(
                                value = weightInput,
                                onValueChange = { input -> weightInput = input.filter { it.isDigit() }.take(3) },
                                label = {
                                    Text(
                                        if (weightMetric) "Weight (kg)" else "Weight (lb)",
                                        style = MaterialTheme.typography.labelSmall
                                    )
                                },
                                singleLine = true,
                                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                                modifier = Modifier.weight(1f)
                            )
                        }

                        // Gender + Units Segmented Rows
                        ProfileOptionRow(
                            label = "Gender",
                            leftLabel = "Male",
                            rightLabel = "Female",
                            leftSelected = gender == 0,
                            onSelectLeft = { gender = 0 },
                            onSelectRight = { gender = 1 }
                        )
                        ProfileOptionRow(
                            label = "Distance",
                            leftLabel = "km",
                            rightLabel = "mi",
                            leftSelected = distanceMetric,
                            onSelectLeft = { distanceMetric = true },
                            onSelectRight = { distanceMetric = false }
                        )
                        ProfileOptionRow(
                            label = "Temperature",
                            leftLabel = "°C",
                            rightLabel = "°F",
                            leftSelected = tempMetric,
                            onSelectLeft = { tempMetric = true },
                            onSelectRight = { tempMetric = false }
                        )
                        ProfileOptionRow(
                            label = "Body units",
                            leftLabel = "kg / cm",
                            rightLabel = "lb / in",
                            leftSelected = weightMetric,
                            onSelectLeft = {
                                if (!weightMetric) {
                                    val inches = heightInput.toIntOrNull()
                                    val lbs = weightInput.toDoubleOrNull()
                                    weightMetric = true
                                    if (inches != null) heightInput = (inches * 2.54).roundToInt().toString()
                                    if (lbs != null) weightInput = (lbs / 2.20462262).roundToInt().toString()
                                }
                            },
                            onSelectRight = {
                                if (weightMetric) {
                                    val cm = heightInput.toIntOrNull()
                                    val kg = weightInput.toDoubleOrNull()
                                    weightMetric = false
                                    if (cm != null) heightInput = (cm / 2.54).roundToInt().toString()
                                    if (kg != null) weightInput = (kg * 2.20462262).roundToInt().toString()
                                }
                            }
                        )
                        ProfileOptionRow(
                            label = "Clock",
                            leftLabel = "12-hour",
                            rightLabel = "24-hour",
                            leftSelected = !use24HourClock,
                            onSelectLeft = { use24HourClock = false },
                            onSelectRight = { use24HourClock = true }
                        )
                        ProfileOptionRow(
                            label = "Wrist",
                            leftLabel = "Left",
                            rightLabel = "Right",
                            leftSelected = wearWrist != BandUserSettings.WRIST_RIGHT,
                            onSelectLeft = { wearWrist = BandUserSettings.WRIST_LEFT },
                            onSelectRight = { wearWrist = BandUserSettings.WRIST_RIGHT }
                        )
                        ProfileOptionRow(
                            label = "Default Sleep view",
                            leftLabel = SleepAssessmentMode.CLASSIC.title,
                            rightLabel = SleepAssessmentMode.ENHANCED.title,
                            leftSelected = defaultSleepMode == SleepAssessmentMode.CLASSIC,
                            onSelectLeft = {
                                defaultSleepMode = SleepAssessmentMode.CLASSIC
                                blePrefs.edit().putString(BandBleService.PREF_DEFAULT_SLEEP_VIEW, SleepAssessmentMode.CLASSIC.name).apply()
                            },
                            onSelectRight = {
                                defaultSleepMode = SleepAssessmentMode.ENHANCED
                                blePrefs.edit().putString(BandBleService.PREF_DEFAULT_SLEEP_VIEW, SleepAssessmentMode.ENHANCED.name).apply()
                            }
                        )
                        Text(
                            text = "Screen rotation is toggled directly on the Band under Settings → Rotate.",
                            style = MaterialTheme.typography.labelSmall,
                            color = EnvoyTextMuted
                        )

                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            OutlinedButton(
                                onClick = { viewModel.readProfileFromBand() },
                                enabled = isConnected && !isSyncingProfile,
                                modifier = Modifier.weight(1f),
                                shape = RoundedCornerShape(8.dp),
                                contentPadding = PaddingValues(horizontal = 10.dp, vertical = 8.dp)
                            ) {
                                Text("Read Band", style = MaterialTheme.typography.labelMedium)
                            }
                            Button(
                                onClick = {
                                    val parsedHeightCm = heightInput.toIntOrNull()?.let { raw ->
                                        if (weightMetric) raw else (raw * 2.54).roundToInt()
                                    } ?: userSettings.heightCm
                                    val parsedWeightKg = weightInput.toDoubleOrNull()?.let { raw ->
                                        if (weightMetric) raw else raw / 2.20462262
                                    } ?: userSettings.weightKg
                                    val updated = userSettings.copy(
                                        displayName = profileName,
                                        heightCm = parsedHeightCm,
                                        weightKg = parsedWeightKg,
                                        gender = gender,
                                        distanceMetric = distanceMetric,
                                        tempMetric = tempMetric,
                                        weightMetric = weightMetric,
                                        use24HourClock = use24HourClock,
                                        wearWrist = wearWrist
                                    )
                                    viewModel.saveAndSyncProfile(updated)
                                },
                                enabled = !isSyncingProfile,
                                modifier = Modifier.weight(1f),
                                shape = RoundedCornerShape(8.dp),
                                colors = ButtonDefaults.buttonColors(containerColor = EnvoyPrimary),
                                contentPadding = PaddingValues(horizontal = 10.dp, vertical = 8.dp)
                            ) {
                                Text(
                                    if (isConnected) "Save & sync" else "Save",
                                    style = MaterialTheme.typography.labelMedium,
                                    color = Color.White
                                )
                            }
                        }

                        HorizontalDivider(color = EnvoyBorderSubtle)

                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    "Auto time & timezone sync",
                                    style = MaterialTheme.typography.bodySmall,
                                    fontWeight = FontWeight.SemiBold,
                                    color = EnvoyTextPrimary
                                )
                                Text(
                                    text = lastTimeSyncMillis?.let { ts ->
                                        "Synced ${BandUnitFormatter.formatRelativeAge(ts)} · ${java.util.TimeZone.getDefault().id}"
                                    } ?: "Auto-syncs on connect & timezone change",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = EnvoyTextSecondary
                                )
                            }
                            TextButton(
                                onClick = { viewModel.syncClockAndTimezoneNow() },
                                enabled = isConnected
                            ) {
                                Text("Sync now", color = if (isConnected) EnvoyPrimaryLight else EnvoyTextMuted)
                            }
                        }

                        profileSyncStatus?.let { status ->
                            Text(
                                text = status,
                                style = MaterialTheme.typography.labelSmall,
                                color = EnvoyPrimaryLight
                            )
                        }
                    }
                }

                // Section 0: Band Battery Saver
                Text("Band Battery Saver", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.Bold, color = EnvoyPrimaryLight)
                FluentCard(
                    modifier = Modifier.fillMaxWidth(),
                    shape = RoundedCornerShape(12.dp)
                ) {
                    Column(
                        modifier = Modifier.padding(14.dp),
                        verticalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Column(modifier = Modifier.weight(1f)) {
                                Text("Low-power background external streams", style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.SemiBold, color = EnvoyTextPrimary)
                                Text(
                                    if (bgPollInterval.isEnabled) {
                                        "Replaces nonstop 1 Hz external-app streaming in the background with brief step check-ins (${bgPollInterval.label} walking / ${bgPollInterval.idleMs / 60_000L}m idle + on screen wake)"
                                    } else {
                                        "Pauses nonstop 1 Hz external-app streaming in the background; updates only on screen wake"
                                    },
                                    style = MaterialTheme.typography.bodySmall,
                                    color = EnvoyTextSecondary
                                )
                            }
                            Switch(
                                checked = pauseHubOnScreenOff,
                                onCheckedChange = { enabled ->
                                    pauseHubOnScreenOff = enabled
                                    val service = viewModel.getBleService()
                                    if (service != null) {
                                        service.pauseHubStreamsOnScreenOff = enabled
                                        streamingSummary = service.getStreamingStatusSummary()
                                    } else {
                                        blePrefs.edit().putBoolean(BandBleService.PREF_PAUSE_HUB_ON_SCREEN_OFF, enabled).apply()
                                    }
                                }
                            )
                        }
                        HorizontalDivider(color = EnvoyBorderSubtle)
                        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            Text(
                                "Background sensor polling",
                                style = MaterialTheme.typography.bodyMedium,
                                fontWeight = FontWeight.SemiBold,
                                color = EnvoyTextPrimary
                            )
                            Text(
                                text = if (bgPollInterval.isEnabled) {
                                    "Polls steps & sensors every ${bgPollInterval.label} while active (${bgPollInterval.idleMs / 60_000L}m idle) for both stock and custom firmware."
                                } else {
                                    "Periodic background sensor polling is off. Updates only when the app is open or on screen wake."
                                },
                                style = MaterialTheme.typography.bodySmall,
                                color = EnvoyTextSecondary
                            )
                            FluentSegmentedRow(
                                options = BackgroundPollInterval.entries,
                                selected = bgPollInterval,
                                labelOf = { it.label },
                                onSelect = { option ->
                                    bgPollInterval = option
                                    val service = viewModel.getBleService()
                                    if (service != null) {
                                        service.backgroundPollInterval = option
                                        streamingSummary = service.getStreamingStatusSummary()
                                    } else {
                                        blePrefs.edit().putString(BandBleService.PREF_BG_POLL_INTERVAL, option.id).apply()
                                    }
                                }
                            )
                        }
                        HorizontalDivider(color = EnvoyBorderSubtle)
                        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            Text(
                                "Heart rate check-ins",
                                style = MaterialTheme.typography.bodyMedium,
                                fontWeight = FontWeight.SemiBold,
                                color = EnvoyTextPrimary
                            )
                            Text(
                                text = when {
                                    hrCheckInMode.isPeriodic ->
                                        "Wakes the optical HR sensor briefly (${hrCheckInMode.label.lowercase()}) only while worn, then powers it off. Skips automatically while off-wrist or charging."
                                    hrCheckInMode.isContinuous ->
                                        "Continuous 1 Hz optical HR stream while connected (high Band battery drain)."
                                    else ->
                                        "Phone-side HR check-ins are off. Band still logs HR natively on its own schedule."
                                },
                                style = MaterialTheme.typography.bodySmall,
                                color = EnvoyTextSecondary
                            )
                            HeartRateCheckInModeRow(
                                selected = hrCheckInMode,
                                onSelect = { mode ->
                                    viewModel.setHeartRateCheckInMode(mode)
                                    streamingSummary = viewModel.getBleService()?.getStreamingStatusSummary() ?: streamingSummary
                                }
                            )
                            hrCheckInStatus?.let { status ->
                                Text(
                                    text = "Check-in status: $status",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = EnvoyPrimaryLight
                                )
                            }
                        }
                        HorizontalDivider(color = EnvoyBorderSubtle)
                        Text(
                            text = "Sensor radio: $streamingSummary",
                            style = MaterialTheme.typography.labelSmall,
                            color = EnvoyTextSecondary
                        )
                    }
                }

                // Section 0b: GPS Ephemeris (Auto-Sync for Stock & Custom Firmware)
                Text("GPS Ephemeris (A-GPS)", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.Bold, color = EnvoyPrimaryLight)
                FluentCard(
                    modifier = Modifier.fillMaxWidth(),
                    shape = RoundedCornerShape(12.dp)
                ) {
                    Column(
                        modifier = Modifier.padding(14.dp),
                        verticalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Column(modifier = Modifier.weight(1f)) {
                                Text("Auto-sync GPS ephemeris", style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.SemiBold, color = EnvoyTextPrimary)
                                Text(
                                    if (supportsModernGps) {
                                        "Automatically pushes fresh GPS orbits while connected (UCSD Garner RINEX or custom URL)."
                                    } else {
                                        "Stock firmware requires a user-provided .ee URL below."
                                    },
                                    style = MaterialTheme.typography.bodySmall,
                                    color = EnvoyTextSecondary
                                )
                            }
                            Switch(
                                checked = gpsSettings.autoSyncEnabled,
                                onCheckedChange = { enabled ->
                                    viewModel.updateGpsEphemerisAutoSettings(
                                        autoSyncEnabled = enabled,
                                        sourceUrl = gpsUrlInput
                                    )
                                }
                            )
                        }

                        if (supportsModernGps) {
                            ProfileOptionRow(
                                label = "Source",
                                leftLabel = "UCSD Garner (Auto)",
                                rightLabel = "Custom URL",
                                leftSelected = !gpsSettings.useCustomUrl,
                                onSelectLeft = { viewModel.updateGpsEphemerisAutoSettings(useCustomUrl = false) },
                                onSelectRight = { viewModel.updateGpsEphemerisAutoSettings(useCustomUrl = true) }
                            )
                        }

                        if (!supportsModernGps || gpsSettings.useCustomUrl) {
                            OutlinedTextField(
                                value = gpsUrlInput,
                                onValueChange = { gpsUrlInput = it },
                                label = {
                                    Text(if (supportsModernGps) "Custom RINEX / .ee URL" else "Stock .ee Ephemeris URL")
                                },
                                placeholder = {
                                    Text(
                                        if (supportsModernGps) "https://garner.ucsd.edu/pub/rinex/2026/..."
                                        else "https://example.com/packedephemeris.ee"
                                    )
                                },
                                singleLine = true,
                                modifier = Modifier.fillMaxWidth()
                            )
                        }

                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(10.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text("Refresh", style = MaterialTheme.typography.labelSmall, color = EnvoyTextSecondary)
                            FluentSegmentedRow(
                                options = listOf(2, 4, 12, 24),
                                selected = gpsSettings.autoSyncIntervalHours,
                                labelOf = { "${it}h" },
                                onSelect = { hours -> viewModel.updateGpsEphemerisAutoSettings(autoSyncIntervalHours = hours) },
                                modifier = Modifier.weight(1f)
                            )
                        }

                        val gpsFilePicker = rememberLauncherForActivityResult(
                            contract = ActivityResultContracts.OpenDocument()
                        ) { uri ->
                            if (uri != null) viewModel.importGpsEphemerisFromUri(uri)
                        }

                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            OutlinedButton(
                                onClick = { viewModel.checkGpsEphemerisValidity() },
                                enabled = isConnected && !isSyncingGps,
                                modifier = Modifier.weight(1f),
                                contentPadding = PaddingValues(horizontal = 8.dp, vertical = 8.dp)
                            ) {
                                Text("Check", fontSize = 12.sp)
                            }
                            OutlinedButton(
                                onClick = { gpsFilePicker.launch(arrayOf("*/*")) },
                                enabled = isConnected && !isSyncingGps,
                                modifier = Modifier.weight(1f),
                                contentPadding = PaddingValues(horizontal = 8.dp, vertical = 8.dp)
                            ) {
                                Text("Custom File", fontSize = 12.sp)
                            }
                            Button(
                                onClick = {
                                    viewModel.updateGpsEphemerisUrl(gpsUrlInput)
                                    viewModel.syncGpsEphemerisAutoNow()
                                },
                                enabled = isConnected && !isSyncingGps,
                                modifier = Modifier.weight(1f),
                                contentPadding = PaddingValues(horizontal = 8.dp, vertical = 8.dp)
                            ) {
                                Text(if (isSyncingGps) "Syncing…" else "Sync Now", fontSize = 12.sp)
                            }
                        }

                        Text(
                            text = gpsStatus ?: if (gpsSettings.lastSyncedMillis > 0L) {
                                "Last synced ${BandUnitFormatter.formatRelativeAge(gpsSettings.lastSyncedMillis)} (${gpsSettings.lastSourceLabel})"
                            } else {
                                "Not synced yet"
                            },
                            style = MaterialTheme.typography.labelSmall,
                            color = EnvoyPrimaryLight
                        )
                    }
                }

                // Section 0c: Custom Firmware Settings (hidden on stock firmware)
                if (isCustomFw) {
                    Text("Custom Firmware", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.Bold, color = EnvoyPrimaryLight)
                    FluentCard(
                        modifier = Modifier.fillMaxWidth(),
                        shape = RoundedCornerShape(12.dp)
                    ) {
                        Column(
                            modifier = Modifier.padding(14.dp),
                            verticalArrangement = Arrangement.spacedBy(10.dp)
                        ) {
                            val caps = buildList {
                                add("Me Tile")
                                if (BandMeTileCustom.supportsAnimatedMeTile(fwVersion)) add("B2AN Anim")
                                if (supportsModernGps) add("RINEX GPS")
                                if (BandMeTileCustom.supportsSplitMetric(fwVersion)) add("Split Metric")
                                if (supportsOnWristSleep) add("On-Wrist Sleep")
                            }
                            Text(
                                text = "Detected ${fwVersion ?: "Custom"} · ${caps.joinToString(" · ")}",
                                style = MaterialTheme.typography.labelSmall,
                                color = EnvoyPrimaryLight
                            )

                            if (supportsOnWristSleep) {
                                HorizontalDivider(color = EnvoyBorderSubtle)
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Column(modifier = Modifier.weight(1f)) {
                                        Text("On-wrist Auto-Sleep", style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.SemiBold, color = EnvoyTextPrimary)
                                        Text("Starts & stops native Sleep on the Band even without your phone.", style = MaterialTheme.typography.bodySmall, color = EnvoyTextSecondary)
                                    }
                                    Switch(
                                        checked = sleepMonitorState.onWristEnabled,
                                        onCheckedChange = { enabled ->
                                            viewModel.getBleService()?.sleepMonitor?.configureOnWristAutoSleep(
                                                enabled = enabled,
                                                allowDaytime = sleepMonitorState.onWristAllowDaytime,
                                                startEpochs = sleepMonitorState.onWristStartEpochs,
                                                stopEpochs = sleepMonitorState.onWristStopEpochs
                                            )
                                        }
                                    )
                                }

                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Column(modifier = Modifier.weight(1f)) {
                                        Text("Detect daytime naps", style = MaterialTheme.typography.bodySmall, fontWeight = FontWeight.SemiBold, color = EnvoyTextPrimary)
                                        Text("Allow auto-start outside the 9 PM–7 AM window", style = MaterialTheme.typography.labelSmall, color = EnvoyTextSecondary)
                                    }
                                    Switch(
                                        checked = sleepMonitorState.onWristAllowDaytime,
                                        onCheckedChange = { allowDaytime ->
                                            viewModel.getBleService()?.sleepMonitor?.configureOnWristAutoSleep(
                                                enabled = sleepMonitorState.onWristEnabled,
                                                allowDaytime = allowDaytime,
                                                startEpochs = sleepMonitorState.onWristStartEpochs,
                                                stopEpochs = sleepMonitorState.onWristStopEpochs
                                            )
                                        }
                                    )
                                }

                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Text("Start after", style = MaterialTheme.typography.labelSmall, color = EnvoyTextSecondary)
                                    FluentSegmentedRow(
                                        options = listOf(20, 30, 40),
                                        selected = sleepMonitorState.onWristStartEpochs,
                                        labelOf = { "${it / 2}m" },
                                        onSelect = { epochs ->
                                            viewModel.getBleService()?.sleepMonitor?.configureOnWristAutoSleep(
                                                enabled = sleepMonitorState.onWristEnabled,
                                                allowDaytime = sleepMonitorState.onWristAllowDaytime,
                                                startEpochs = epochs,
                                                stopEpochs = sleepMonitorState.onWristStopEpochs
                                            )
                                        },
                                        modifier = Modifier.weight(1f)
                                    )
                                }

                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Text("Wake after", style = MaterialTheme.typography.labelSmall, color = EnvoyTextSecondary)
                                    FluentSegmentedRow(
                                        options = listOf(6, 10, 20),
                                        selected = sleepMonitorState.onWristStopEpochs,
                                        labelOf = { "${it / 2}m" },
                                        onSelect = { epochs ->
                                            viewModel.getBleService()?.sleepMonitor?.configureOnWristAutoSleep(
                                                enabled = sleepMonitorState.onWristEnabled,
                                                allowDaytime = sleepMonitorState.onWristAllowDaytime,
                                                startEpochs = sleepMonitorState.onWristStartEpochs,
                                                stopEpochs = epochs
                                            )
                                        },
                                        modifier = Modifier.weight(1f)
                                    )
                                }

                                if (sleepMonitorState.onWristStatus.isNotBlank()) {
                                    Text(
                                        text = "Band status: ${sleepMonitorState.onWristStatus}",
                                        style = MaterialTheme.typography.labelSmall,
                                        color = EnvoyPrimaryLight
                                    )
                                }
                            } else {
                                Text(
                                    text = "Flash custom firmware 2.0.5202.18+ to enable autonomous on-wrist Auto-Sleep.",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = EnvoyTextSecondary
                                )
                            }
                        }
                    }
                }

                // Section 1: Phone Notifications
                Text("Phone Notifications", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.Bold, color = EnvoyPrimaryLight)

                // Permission Warning/Status Card
                if (!hasNotificationAccess) {
                    FluentCard(
                        modifier = Modifier.fillMaxWidth(),
                        shape = RoundedCornerShape(12.dp)
                    ) {
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .background(EnvoyWarning.copy(alpha = 0.12f))
                                .padding(14.dp),
                            verticalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                Icon(
                                    imageVector = Icons.Default.Warning,
                                    contentDescription = null,
                                    tint = EnvoyWarning,
                                    modifier = Modifier.size(18.dp)
                                )
                                Text(
                                    text = "Notification Access Required",
                                    style = MaterialTheme.typography.titleSmall,
                                    fontWeight = FontWeight.Bold,
                                    color = EnvoyTextPrimary
                                )
                            }
                            Text(
                                text = "Grant Android Notification Access so your Band can receive incoming calls, text messages, and app alerts.",
                                style = MaterialTheme.typography.bodySmall,
                                color = EnvoyTextSecondary
                            )
                            Button(
                                onClick = {
                                    context.startActivity(BandNotificationListenerService.getNotificationAccessSettingsIntent())
                                },
                                modifier = Modifier.fillMaxWidth(),
                                shape = RoundedCornerShape(8.dp),
                                colors = ButtonDefaults.buttonColors(
                                    containerColor = EnvoyWarning,
                                    contentColor = Color.Black
                                )
                            ) {
                                Icon(Icons.Default.Settings, contentDescription = null, modifier = Modifier.size(16.dp))
                                Spacer(modifier = Modifier.width(6.dp))
                                Text("Open Notification Settings", fontWeight = FontWeight.SemiBold)
                            }
                        }
                    }
                }

                // Notification Forwarding Preferences Card
                FluentCard(
                    modifier = Modifier.fillMaxWidth(),
                    shape = RoundedCornerShape(12.dp)
                ) {
                    Column(
                        modifier = Modifier.padding(14.dp),
                        verticalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        // Master Switch
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Column(modifier = Modifier.weight(1f)) {
                                Text("Forward Phone Notifications", style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.SemiBold, color = EnvoyTextPrimary)
                                Text("Mirror phone alerts to your Band", style = MaterialTheme.typography.bodySmall, color = EnvoyTextSecondary)
                            }
                            Switch(
                                checked = notificationsEnabled,
                                onCheckedChange = {
                                    notificationsEnabled = it
                                    notifPrefs.edit().putBoolean(BandNotificationListenerService.PREF_NOTIFICATIONS_ENABLED, it).apply()
                                }
                            )
                        }

                        if (notificationsEnabled) {
                            HorizontalDivider(color = EnvoyBorderSubtle)

                            // Incoming Calls
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Column(modifier = Modifier.weight(1f)) {
                                    Text("Incoming Calls", style = MaterialTheme.typography.bodyMedium, color = EnvoyTextPrimary)
                                    Text("Call alerts with Answer/Ignore buttons", style = MaterialTheme.typography.bodySmall, color = EnvoyTextSecondary)
                                }
                                Switch(
                                    checked = forwardCalls,
                                    onCheckedChange = {
                                        forwardCalls = it
                                        notifPrefs.edit().putBoolean(BandNotificationListenerService.PREF_FORWARD_CALLS, it).apply()
                                    }
                                )
                            }

                            HorizontalDivider(color = EnvoyBorderSubtle)

                            // SMS & Messaging
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Column(modifier = Modifier.weight(1f)) {
                                    Text("SMS & Messaging", style = MaterialTheme.typography.bodyMedium, color = EnvoyTextPrimary)
                                    Text("Route texts to Band Messages tile", style = MaterialTheme.typography.bodySmall, color = EnvoyTextSecondary)
                                }
                                Switch(
                                    checked = forwardMessages,
                                    onCheckedChange = {
                                        forwardMessages = it
                                        notifPrefs.edit().putBoolean(BandNotificationListenerService.PREF_FORWARD_MESSAGES, it).apply()
                                    }
                                )
                            }

                            HorizontalDivider(color = EnvoyBorderSubtle)

                            // Email
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Column(modifier = Modifier.weight(1f)) {
                                    Text("Email Messages", style = MaterialTheme.typography.bodyMedium, color = EnvoyTextPrimary)
                                    Text("Route Gmail & Outlook alerts to Mail tile", style = MaterialTheme.typography.bodySmall, color = EnvoyTextSecondary)
                                }
                                Switch(
                                    checked = forwardEmail,
                                    onCheckedChange = {
                                        forwardEmail = it
                                        notifPrefs.edit().putBoolean(BandNotificationListenerService.PREF_FORWARD_EMAIL, it).apply()
                                    }
                                )
                            }

                            HorizontalDivider(color = EnvoyBorderSubtle)

                            // Notification Center / Other Apps
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Column(modifier = Modifier.weight(1f)) {
                                    Text("Notification Center (Other Apps)", style = MaterialTheme.typography.bodyMedium, color = EnvoyTextPrimary)
                                    Text("WhatsApp, Slack, Discord, and system alerts", style = MaterialTheme.typography.bodySmall, color = EnvoyTextSecondary)
                                }
                                Switch(
                                    checked = forwardFeed,
                                    onCheckedChange = {
                                        forwardFeed = it
                                        notifPrefs.edit().putBoolean(BandNotificationListenerService.PREF_FORWARD_FEED, it).apply()
                                    }
                                )
                            }

                            HorizontalDivider(color = EnvoyBorderSubtle)

                            // Immediate Modal Dialog & Vibration
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Column(modifier = Modifier.weight(1f)) {
                                    Text("Popup Dialog & Vibrate", style = MaterialTheme.typography.bodyMedium, color = EnvoyTextPrimary)
                                    Text("Wake screen and show alert on wrist", style = MaterialTheme.typography.bodySmall, color = EnvoyTextSecondary)
                                }
                                Switch(
                                    checked = showDialog,
                                    onCheckedChange = {
                                        showDialog = it
                                        notifPrefs.edit().putBoolean(BandNotificationListenerService.PREF_SHOW_DIALOG, it).apply()
                                    }
                                )
                            }
                        }
                    }
                }

                // Section 3.5: AI Assistant (Cortana Tile)
                Text("AI Assistant (Cortana Tile)", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.Bold, color = EnvoyPrimaryLight)
                FluentCard(
                    modifier = Modifier.fillMaxWidth(),
                    shape = RoundedCornerShape(12.dp)
                ) {
                    Column(modifier = Modifier.padding(14.dp)) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Column(modifier = Modifier.weight(1f)) {
                                Text("Cortana AI Assistant", style = MaterialTheme.typography.bodyMedium, color = EnvoyTextPrimary, fontWeight = FontWeight.SemiBold)
                                Text("Repurpose Cortana tile & wrist mic for AI queries", style = MaterialTheme.typography.bodySmall, color = EnvoyTextSecondary)
                            }
                            Switch(
                                checked = aiEnabled,
                                onCheckedChange = {
                                    aiEnabled = it
                                    aiPrefs.edit().putBoolean(AiAssistantManager.PREF_ENABLED, it).apply()
                                    if (it) {
                                        viewModel.getBleService()?.getBleClient()?.setCortanaConsent(true)
                                    }
                                }
                            )
                        }

                        if (aiEnabled) {
                            HorizontalDivider(modifier = Modifier.padding(vertical = 12.dp), color = EnvoyBorder)

                            Text("AI Provider", style = MaterialTheme.typography.labelMedium, color = EnvoyTextSecondary)
                            Spacer(modifier = Modifier.height(6.dp))
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                val providers = listOf("gemini" to "Google Gemini", "openai" to "ChatGPT", "custom" to "Custom URL")
                                providers.forEach { (id, label) ->
                                    val isSel = aiProvider == id
                                    FilterChip(
                                        selected = isSel,
                                        onClick = {
                                            aiProvider = id
                                            aiPrefs.edit().putString(AiAssistantManager.PREF_PROVIDER, id).apply()
                                        },
                                        label = { Text(label, style = MaterialTheme.typography.labelSmall) }
                                    )
                                }
                            }

                            Spacer(modifier = Modifier.height(12.dp))

                            when (aiProvider) {
                                "gemini" -> {
                                    OutlinedTextField(
                                        value = geminiKey,
                                        onValueChange = {
                                            geminiKey = it
                                            aiPrefs.edit().putString(AiAssistantManager.PREF_GEMINI_KEY, it).apply()
                                        },
                                        label = { Text("Gemini API Key") },
                                        placeholder = { Text("AIzaSy...") },
                                        singleLine = true,
                                        visualTransformation = if (showApiKey) VisualTransformation.None else PasswordVisualTransformation(),
                                        trailingIcon = {
                                            IconButton(onClick = { showApiKey = !showApiKey }) {
                                                Icon(
                                                    if (showApiKey) Icons.Default.VisibilityOff else Icons.Default.Visibility,
                                                    contentDescription = null,
                                                    modifier = Modifier.size(18.dp)
                                                )
                                            }
                                        },
                                        modifier = Modifier.fillMaxWidth()
                                    )
                                    Text("Free keys available at aistudio.google.com", style = MaterialTheme.typography.labelSmall, color = EnvoyTextSecondary, modifier = Modifier.padding(top = 4.dp))

                                    Spacer(modifier = Modifier.height(8.dp))
                                    OutlinedTextField(
                                        value = geminiModel,
                                        onValueChange = {
                                            geminiModel = it
                                            aiPrefs.edit().putString(AiAssistantManager.PREF_GEMINI_MODEL, it).apply()
                                        },
                                        label = { Text("Gemini Model") },
                                        placeholder = { Text(AiAssistantManager.DEFAULT_GEMINI_MODEL) },
                                        singleLine = true,
                                        modifier = Modifier.fillMaxWidth()
                                    )
                                    Spacer(modifier = Modifier.height(4.dp))
                                    @OptIn(ExperimentalLayoutApi::class)
                                    FlowRow(
                                        modifier = Modifier.fillMaxWidth(),
                                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                                        verticalArrangement = Arrangement.spacedBy(4.dp)
                                    ) {
                                        val models = listOf(
                                            "gemini-4-hydrogen",
                                            "gemini-4-neon",
                                            "gemini-3.8-flash",
                                            "gemini-3.5-flash-lite"
                                        )
                                        models.forEach { m ->
                                            FilterChip(
                                                selected = geminiModel == m,
                                                onClick = {
                                                    geminiModel = m
                                                    aiPrefs.edit().putString(AiAssistantManager.PREF_GEMINI_MODEL, m).apply()
                                                },
                                                label = { Text(m, fontSize = 11.sp) }
                                            )
                                        }
                                    }
                                }
                                "openai" -> {
                                    OutlinedTextField(
                                        value = openAiKey,
                                        onValueChange = {
                                            openAiKey = it
                                            aiPrefs.edit().putString(AiAssistantManager.PREF_OPENAI_KEY, it).apply()
                                        },
                                        label = { Text("OpenAI API Key") },
                                        placeholder = { Text("sk-...") },
                                        singleLine = true,
                                        visualTransformation = if (showApiKey) VisualTransformation.None else PasswordVisualTransformation(),
                                        trailingIcon = {
                                            IconButton(onClick = { showApiKey = !showApiKey }) {
                                                Icon(
                                                    if (showApiKey) Icons.Default.VisibilityOff else Icons.Default.Visibility,
                                                    contentDescription = null,
                                                    modifier = Modifier.size(18.dp)
                                                )
                                            }
                                        },
                                        modifier = Modifier.fillMaxWidth()
                                    )

                                    Spacer(modifier = Modifier.height(8.dp))
                                    OutlinedTextField(
                                        value = openAiModel,
                                        onValueChange = {
                                            openAiModel = it
                                            aiPrefs.edit().putString(AiAssistantManager.PREF_OPENAI_MODEL, it).apply()
                                        },
                                        label = { Text("OpenAI Model") },
                                        placeholder = { Text(AiAssistantManager.DEFAULT_OPENAI_MODEL) },
                                        singleLine = true,
                                        modifier = Modifier.fillMaxWidth()
                                    )
                                    Spacer(modifier = Modifier.height(4.dp))
                                    Row(
                                        modifier = Modifier.fillMaxWidth(),
                                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                                    ) {
                                        val models = listOf("gpt-4o-mini", "gpt-4o")
                                        models.forEach { m ->
                                            FilterChip(
                                                selected = openAiModel == m,
                                                onClick = {
                                                    openAiModel = m
                                                    aiPrefs.edit().putString(AiAssistantManager.PREF_OPENAI_MODEL, m).apply()
                                                },
                                                label = { Text(m, fontSize = 11.sp) }
                                            )
                                        }
                                    }
                                }
                                "custom" -> {
                                    OutlinedTextField(
                                        value = customUrl,
                                        onValueChange = {
                                            customUrl = it
                                            aiPrefs.edit().putString(AiAssistantManager.PREF_CUSTOM_URL, it).apply()
                                        },
                                        label = { Text("Webhook / Endpoint URL") },
                                        placeholder = { Text("http://192.168.1.100:8123/api/webhook/...") },
                                        singleLine = true,
                                        modifier = Modifier.fillMaxWidth()
                                    )
                                }
                            }

                            Spacer(modifier = Modifier.height(10.dp))

                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Column(modifier = Modifier.weight(1f)) {
                                    Text("Speak Answers Aloud (TTS)", style = MaterialTheme.typography.bodyMedium, color = EnvoyTextPrimary)
                                    Text("Phone reads responses out loud", style = MaterialTheme.typography.bodySmall, color = EnvoyTextSecondary)
                                }
                                Switch(
                                    checked = speakTts,
                                    onCheckedChange = {
                                        speakTts = it
                                        aiPrefs.edit().putBoolean(AiAssistantManager.PREF_SPEAK_TTS, it).apply()
                                    }
                                )
                            }

                            Spacer(modifier = Modifier.height(8.dp))

                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Column(modifier = Modifier.weight(1f)) {
                                    Text("Daily Brief on Tile Open", style = MaterialTheme.typography.bodyMedium, color = EnvoyTextPrimary)
                                    Text("Generate a step & battery summary whenever you open the Cortana tile", style = MaterialTheme.typography.bodySmall, color = EnvoyTextSecondary)
                                }
                                Switch(
                                    checked = autoDailyBrief,
                                    onCheckedChange = {
                                        autoDailyBrief = it
                                        aiPrefs.edit().putBoolean(AiAssistantManager.PREF_AUTO_DAILY_BRIEF, it).apply()
                                    }
                                )
                            }

                            Spacer(modifier = Modifier.height(12.dp))

                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                OutlinedButton(
                                    onClick = {
                                        val client = viewModel.getBleService()?.getBleClient()
                                        if (client == null) {
                                            testResultText = "Connect to your Band first."
                                        } else {
                                            client.setCortanaConsent(true) { result ->
                                                testResultText = when (result) {
                                                    is CommandResult.Success -> "Mic ready! Long-press Action button on Band to speak."
                                                    is CommandResult.Failure -> "Failed to enable mic: ${result.error}"
                                                    else -> "Mic consent updated."
                                                }
                                            }
                                        }
                                    },
                                    modifier = Modifier.weight(1f)
                                ) {
                                    Text("Enable Mic", fontSize = 12.sp)
                                }

                                Button(
                                    onClick = {
                                        isTestingAi = true
                                        testResultText = "Querying $aiProvider…"
                                        AiAssistantManager.queryAssistant(
                                            context = context,
                                            prompt = "Hello from my Microsoft Band! Give a 1-sentence greeting.",
                                            overrideTitle = "Test Query",
                                            onComplete = { result ->
                                                isTestingAi = false
                                                testResultText = result.fold(
                                                    onSuccess = { "Success: Sent to Band!" },
                                                    onFailure = { it.message ?: "Failed" }
                                                )
                                            }
                                        )
                                    },
                                    enabled = !isTestingAi,
                                    modifier = Modifier.weight(1f)
                                ) {
                                    if (isTestingAi) {
                                        CircularProgressIndicator(modifier = Modifier.size(14.dp), strokeWidth = 2.dp)
                                    } else {
                                        Text("Test Query", fontSize = 12.sp)
                                    }
                                }
                            }

                            testResultText?.let { msg ->
                                Spacer(modifier = Modifier.height(6.dp))
                                Text(msg, style = MaterialTheme.typography.bodySmall, color = EnvoyPrimaryLight)
                            }

                            val lastWavFile = remember(context) { AiAssistantManager.getLastVoiceWavFile(context) }
                            val lastVoiceSummary = remember(aiPrefs) { AiAssistantManager.getLastVoiceSummary(context) }
                            if (lastVoiceSummary.isNotBlank() || lastWavFile.exists()) {
                                HorizontalDivider(modifier = Modifier.padding(vertical = 10.dp), color = EnvoyBorder)
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Column(modifier = Modifier.weight(1f)) {
                                        Text(
                                            "Last Wrist Voice Clip",
                                            style = MaterialTheme.typography.labelMedium,
                                            color = EnvoyTextPrimary,
                                            fontWeight = FontWeight.Medium
                                        )
                                        Text(
                                            lastVoiceSummary.ifBlank { "Recorded audio ready to play back" },
                                            style = MaterialTheme.typography.bodySmall,
                                            color = EnvoyTextSecondary
                                        )
                                    }
                                    if (lastWavFile.exists()) {
                                        Spacer(modifier = Modifier.width(8.dp))
                                        OutlinedButton(
                                            onClick = {
                                                runCatching {
                                                    val mp = android.media.MediaPlayer()
                                                    mp.setDataSource(lastWavFile.absolutePath)
                                                    mp.setOnCompletionListener { it.release() }
                                                    mp.setOnErrorListener { player, _, _ ->
                                                        player.release()
                                                        true
                                                    }
                                                    mp.prepare()
                                                    mp.start()
                                                    testResultText = "Playing last wrist voice clip…"
                                                }.onFailure { e ->
                                                    testResultText = "Could not play clip: ${e.message}"
                                                }
                                            }
                                        ) {
                                            Text("Play Clip", fontSize = 12.sp)
                                        }
                                    }
                                }
                            }
                        }
                    }
                }

                // Section 3.5: Android Health Connect
                val hcScope = rememberCoroutineScope()
                val hcAvailability = remember(context) { HealthConnectSyncManager.getAvailability(context) }
                var hcEnabled by remember { mutableStateOf(HealthConnectSyncManager.isEnabled(context)) }
                var hcGrantedCount by remember { mutableStateOf(0) }
                var hcSyncing by remember { mutableStateOf(false) }
                var hcStatusText by remember { mutableStateOf(HealthConnectSyncManager.getLastSyncSummary(context)) }

                LaunchedEffect(hcAvailability) {
                    if (hcAvailability == HealthConnectSyncManager.Availability.AVAILABLE) {
                        val granted = HealthConnectSyncManager.getGrantedPermissions(context)
                        hcGrantedCount = granted.intersect(HealthConnectSyncManager.REQUIRED_PERMISSIONS).size
                    }
                }

                val hcPermissionLauncher = rememberLauncherForActivityResult(
                    contract = PermissionController.createRequestPermissionResultContract()
                ) { granted ->
                    hcGrantedCount = granted.intersect(HealthConnectSyncManager.REQUIRED_PERMISSIONS).size
                    if (hcGrantedCount > 0) {
                        hcStatusText = "Permissions granted ($hcGrantedCount/${HealthConnectSyncManager.REQUIRED_PERMISSIONS.size}). Ready to sync."
                    } else {
                        hcStatusText = "No Health Connect permissions granted."
                    }
                }

                Text("Health Data Sync", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.Bold, color = EnvoyPrimaryLight)
                FluentCard(
                    modifier = Modifier.fillMaxWidth(),
                    shape = RoundedCornerShape(12.dp)
                ) {
                    Column(modifier = Modifier.padding(14.dp)) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    "Android Health Connect",
                                    style = MaterialTheme.typography.bodyMedium,
                                    color = EnvoyTextPrimary,
                                    fontWeight = FontWeight.SemiBold
                                )
                                Text(
                                    "Sync steps, HR, sleep, workouts & weight locally on-device",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = EnvoyTextSecondary
                                )
                            }
                            if (hcAvailability == HealthConnectSyncManager.Availability.AVAILABLE) {
                                Switch(
                                    checked = hcEnabled,
                                    onCheckedChange = { enabled ->
                                        hcEnabled = enabled
                                        HealthConnectSyncManager.setEnabled(context, enabled)
                                        if (enabled && hcGrantedCount < HealthConnectSyncManager.REQUIRED_PERMISSIONS.size) {
                                            hcPermissionLauncher.launch(HealthConnectSyncManager.REQUIRED_PERMISSIONS)
                                        }
                                    }
                                )
                            }
                        }

                        Spacer(modifier = Modifier.height(8.dp))

                        when (hcAvailability) {
                            HealthConnectSyncManager.Availability.UNAVAILABLE -> {
                                Text(
                                    "Health Connect is not available on this device (requires Android 14+ or the Health Connect app on Android 9–13).",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = EnvoyTextSecondary
                                )
                            }
                            HealthConnectSyncManager.Availability.UPDATE_REQUIRED -> {
                                Text(
                                    "Health Connect requires an update before ReBand can sync data.",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = EnvoyTextSecondary
                                )
                            }
                            HealthConnectSyncManager.Availability.AVAILABLE -> {
                                Text(
                                    "Permissions: $hcGrantedCount / ${HealthConnectSyncManager.REQUIRED_PERMISSIONS.size} granted" +
                                        if (hcStatusText.isNotBlank()) " · $hcStatusText" else "",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = EnvoyTextSecondary
                                )
                                Spacer(modifier = Modifier.height(10.dp))
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                                ) {
                                    OutlinedButton(
                                        onClick = {
                                            hcPermissionLauncher.launch(HealthConnectSyncManager.REQUIRED_PERMISSIONS)
                                        },
                                        modifier = Modifier.weight(1f)
                                    ) {
                                        Text("Permissions", fontSize = 12.sp)
                                    }
                                    Button(
                                        onClick = {
                                            hcSyncing = true
                                            hcStatusText = "Syncing last 30 days…"
                                            hcScope.launch {
                                                val res = HealthConnectSyncManager.syncNow(context, lookbackDays = 30)
                                                hcStatusText = res.toSummaryText()
                                                hcSyncing = false
                                            }
                                        },
                                        enabled = !hcSyncing && hcGrantedCount > 0,
                                        modifier = Modifier.weight(1f)
                                    ) {
                                        if (hcSyncing) {
                                            CircularProgressIndicator(modifier = Modifier.size(14.dp), strokeWidth = 2.dp)
                                        } else {
                                            Text("Sync Now", fontSize = 12.sp)
                                        }
                                    }
                                }
                            }
                        }
                    }
                }

                // Section 3.55: Alarms & Native On-Band Reminders
                var showRemindersDialog by remember { mutableStateOf(false) }
                val bedtimeRem by viewModel.bedtimeReminder.collectAsState()
                val lightRem by viewModel.lightReminder.collectAsState()
                val customAlarmList by viewModel.customAlarms.collectAsState()
                val activeAlarmCount = customAlarmList.count { it.enabled }

                Text("Alarms & Reminders", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.Bold, color = EnvoyPrimaryLight)
                FluentCard(
                    modifier = Modifier.fillMaxWidth(),
                    shape = RoundedCornerShape(12.dp)
                ) {
                    Column(modifier = Modifier.padding(14.dp)) {
                        Text(
                            "On-Band Reminders & Wrist Alarms",
                            style = MaterialTheme.typography.bodyMedium,
                            color = EnvoyTextPrimary,
                            fontWeight = FontWeight.SemiBold
                        )
                        Spacer(modifier = Modifier.height(2.dp))
                        val summaryParts = buildList {
                            if (bedtimeRem.enabled) add("Bedtime %02d:%02d".format(bedtimeRem.hour, bedtimeRem.minute))
                            if (bandClass != BandClass.CARGO && lightRem.enabled) add("Daylight %02d:%02d".format(lightRem.hour, lightRem.minute))
                            if (activeAlarmCount > 0) add("$activeAlarmCount custom alarm${if (activeAlarmCount == 1) "" else "s"}")
                        }
                        Text(
                            if (summaryParts.isEmpty()) {
                                "Configure offline Bedtime & Daylight reminders stored in Band firmware, plus custom scheduled wrist alarms."
                            } else {
                                "Active: " + summaryParts.joinToString(" · ")
                            },
                            style = MaterialTheme.typography.bodySmall,
                            color = EnvoyTextSecondary
                        )
                        Spacer(modifier = Modifier.height(10.dp))
                        Button(
                            onClick = { showRemindersDialog = true },
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Icon(Icons.Default.Alarm, contentDescription = null, modifier = Modifier.size(16.dp))
                            Spacer(modifier = Modifier.width(6.dp))
                            Text("Manage Alarms & Reminders")
                        }
                    }
                }

                if (showRemindersDialog) {
                    BandRemindersDialog(
                        viewModel = viewModel,
                        onDismiss = { showRemindersDialog = false }
                    )
                }

                // Section 3.6: Local Backup & Restore
                var backupBusy by remember { mutableStateOf(false) }
                var backupStatus by remember { mutableStateOf<String?>(null) }
                var backupRestoreSucceeded by remember { mutableStateOf(false) }
                var pendingRestoreUri by remember { mutableStateOf<android.net.Uri?>(null) }

                val exportBackupLauncher = rememberLauncherForActivityResult(
                    contract = ActivityResultContracts.CreateDocument("application/zip")
                ) { uri ->
                    if (uri != null) {
                        backupBusy = true
                        backupStatus = "Exporting ReBand backup…"
                        hcScope.launch {
                            val res = BandBackupManager.exportBackup(context, uri)
                            backupStatus = res.message
                            backupBusy = false
                        }
                    }
                }

                val importBackupLauncher = rememberLauncherForActivityResult(
                    contract = ActivityResultContracts.OpenDocument()
                ) { uri ->
                    if (uri != null) {
                        pendingRestoreUri = uri
                    }
                }

                pendingRestoreUri?.let { uriToRestore ->
                    AlertDialog(
                        onDismissRequest = { pendingRestoreUri = null },
                        title = { Text("Restore ReBand Backup?") },
                        text = {
                            Text("On the next app restart this will replace local history, saved cards, tile data and included settings. Only open a backup you trust. Changes made before restarting will be lost.")
                        },
                        confirmButton = {
                            Button(
                                onClick = {
                                    pendingRestoreUri = null
                                    backupBusy = true
                                    backupStatus = "Restoring backup…"
                                    hcScope.launch {
                                        val res = BandBackupManager.restoreBackup(context, uriToRestore)
                                        backupStatus = res.message
                                        backupRestoreSucceeded = res.success
                                        backupBusy = false
                                    }
                                }
                            ) {
                                Text("Restore")
                            }
                        },
                        dismissButton = {
                            TextButton(onClick = { pendingRestoreUri = null }) {
                                Text("Cancel")
                            }
                        }
                    )
                }

                Text("Backup & Restore", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.Bold, color = EnvoyPrimaryLight)
                FluentCard(
                    modifier = Modifier.fillMaxWidth(),
                    shape = RoundedCornerShape(12.dp)
                ) {
                    Column(modifier = Modifier.padding(14.dp)) {
                        Text(
                            "Local Archive (.zip)",
                            style = MaterialTheme.typography.bodyMedium,
                            color = EnvoyTextPrimary,
                            fontWeight = FontWeight.SemiBold
                        )
                        Spacer(modifier = Modifier.height(2.dp))
                        Text(
                            "The unencrypted ZIP includes health records, routes, saved cards, logger files, web tiles and Me Tile data. Keep it private. AI, finance, GPS source and device sync settings are excluded.",
                            style = MaterialTheme.typography.bodySmall,
                            color = EnvoyTextSecondary
                        )
                        Spacer(modifier = Modifier.height(10.dp))
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            Button(
                                onClick = {
                                    exportBackupLauncher.launch(BandBackupManager.suggestedBackupFileName())
                                },
                                enabled = !backupBusy && !backupRestoreSucceeded,
                                modifier = Modifier.weight(1f)
                            ) {
                                if (backupBusy) {
                                    CircularProgressIndicator(modifier = Modifier.size(14.dp), strokeWidth = 2.dp)
                                } else {
                                    Text("Export Backup", fontSize = 12.sp)
                                }
                            }
                            OutlinedButton(
                                onClick = {
                                    importBackupLauncher.launch(arrayOf("application/zip", "application/octet-stream", "*/*"))
                                },
                                enabled = !backupBusy && !backupRestoreSucceeded,
                                modifier = Modifier.weight(1f)
                            ) {
                                Text("Restore", fontSize = 12.sp)
                            }
                        }

                        backupStatus?.let { msg ->
                            Spacer(modifier = Modifier.height(8.dp))
                            Text(msg, style = MaterialTheme.typography.bodySmall, color = EnvoyPrimaryLight)
                        }

                        if (backupRestoreSucceeded) {
                            Spacer(modifier = Modifier.height(8.dp))
                            OutlinedButton(
                                onClick = {
                                    val launchIntent = context.packageManager.getLaunchIntentForPackage(context.packageName)?.apply {
                                        addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK or android.content.Intent.FLAG_ACTIVITY_CLEAR_TASK)
                                    }
                                    if (launchIntent != null) {
                                        context.startActivity(launchIntent)
                                    }
                                    Runtime.getRuntime().exit(0)
                                },
                                modifier = Modifier.fillMaxWidth()
                            ) {
                                Text("Restart ReBand Now", fontSize = 12.sp)
                            }
                        }
                    }
                }

                // Section 4: Advanced Diagnostics
                Text("Developer & Diagnostics", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.Bold, color = EnvoyPrimaryLight)
                FluentCard(
                    modifier = Modifier.fillMaxWidth(),
                    shape = RoundedCornerShape(12.dp)) {
                    Column(modifier = Modifier.padding(14.dp)) {
                        Text(
                            text = "Advanced Diagnostics Console",
                            style = MaterialTheme.typography.titleSmall,
                            fontWeight = FontWeight.Bold,
                            color = EnvoyTextPrimary
                        )
                        Spacer(modifier = Modifier.height(4.dp))
                        Text(
                            text = "Access live raw sensor data, low-level RFCOMM Cargo packets, automated smoke testing, and system debug logs.",
                            style = MaterialTheme.typography.bodySmall,
                            color = EnvoyTextSecondary
                        )
                        Spacer(modifier = Modifier.height(12.dp))
                        Button(
                            onClick = onOpenDiagnostics,
                            modifier = Modifier.fillMaxWidth(),
                            shape = RoundedCornerShape(8.dp)
                        ) {
                            Icon(FluentIcons.BugReport, contentDescription = null, modifier = Modifier.size(16.dp))
                            Spacer(modifier = Modifier.width(6.dp))
                            Text("Open Diagnostics Tools")
                        }
                    }
                }
                Spacer(modifier = Modifier.height(16.dp))
            }
        }
    }



// ─── 3. ADVANCED DIAGNOSTICS DIALOG (HOUSES SENSORS, COMMANDS, LOGS) ────────────

@Composable
fun DiagnosticsDialog(
    viewModel: BandViewModel,
    onDismiss: () -> Unit
) {
    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false)
    ) {
        Scaffold(
            topBar = {
                @OptIn(ExperimentalMaterial3Api::class)
                TopAppBar(
                    title = { Text("Diagnostics & Developer Tools") },
                    navigationIcon = {
                        IconButton(onClick = onDismiss) {
                            Icon(FluentIcons.ArrowBack, contentDescription = "Back")
                        }
                    },
                    colors = TopAppBarDefaults.topAppBarColors(
                        containerColor = EnvoySurface,
                        titleContentColor = EnvoyTextPrimary,
                        navigationIconContentColor = EnvoyTextPrimary
                    )
                )
            },
            containerColor = EnvoyBackground
        ) { padding ->
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(padding)
            ) {
                DebugTab(viewModel = viewModel)
            }
        }
    }
}

// ─── 4. DEVICE PICKER DIALOG (MODAL SHEET FOR BLUETOOTH SCANNING) ───────────────

@Composable
fun DevicePickerDialog(
    viewModel: BandViewModel,
    onDismiss: () -> Unit
) {
    val isScanning by viewModel.isScanning.collectAsState()
    val isConnecting by viewModel.isConnecting.collectAsState()
    val connectingAddress by viewModel.connectingAddress.collectAsState()
    val discoveredDevices by viewModel.discoveredDevices.collectAsState()
    val showAllBluetoothDevices by viewModel.showAllBluetoothDevices.collectAsState()
    val connectionError by viewModel.connectionError.collectAsState()

    AlertDialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false),
        modifier = Modifier
            .fillMaxWidth(0.92f)
            .padding(vertical = 24.dp),
        title = {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Icon(FluentIcons.Bluetooth, contentDescription = null, tint = EnvoyPrimary)
                Text("Select Microsoft Band", color = EnvoyTextPrimary)
            }
        },
        text = {
            Column(
                modifier = Modifier.fillMaxWidth(),
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                if (isScanning) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        CircularProgressIndicator(modifier = Modifier.size(16.dp), strokeWidth = 2.dp, color = EnvoyPrimary)
                        Text("Searching for nearby Bands...", style = MaterialTheme.typography.bodySmall, color = EnvoyTextSecondary)
                    }
                }

                connectionError?.let { err ->
                    Surface(
                        color = MaterialTheme.colorScheme.errorContainer,
                        shape = RoundedCornerShape(8.dp),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Text(
                            text = err,
                            color = MaterialTheme.colorScheme.onErrorContainer,
                            style = MaterialTheme.typography.bodySmall,
                            modifier = Modifier.padding(10.dp)
                        )
                    }
                }

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(modifier = Modifier.weight(1f).padding(end = 8.dp)) {
                        Text(
                            text = "Show all Bluetooth devices",
                            style = MaterialTheme.typography.bodySmall,
                            fontWeight = FontWeight.Medium,
                            color = EnvoyTextPrimary
                        )
                        Text(
                            text = if (showAllBluetoothDevices) "Showing all nearby & paired Bluetooth devices" else "Filtered to MSFT Band variants",
                            style = MaterialTheme.typography.labelSmall,
                            color = EnvoyTextMuted
                        )
                    }
                    Switch(
                        checked = showAllBluetoothDevices,
                        onCheckedChange = { viewModel.setShowAllBluetoothDevices(it) }
                    )
                }

                if (discoveredDevices.isEmpty()) {
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(vertical = 24.dp),
                        contentAlignment = Alignment.Center
                    ) {
                        Text(
                            text = "No Band detected yet.\n\nMake sure your Band is powered on and displaying 'Pair with phone'.",
                            style = MaterialTheme.typography.bodySmall,
                            color = EnvoyTextSecondary
                        )
                    }
                } else {
                    LazyColumn(
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(max = 280.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        items(discoveredDevices) { item ->
                            FluentCard(
                                modifier = Modifier.fillMaxWidth(),
                                shape = RoundedCornerShape(10.dp),
                                onClick = { if (!isConnecting) viewModel.connectToDevice(item.device) }
                            ) {
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .padding(12.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.SpaceBetween
                                ) {
                                    Column(modifier = Modifier.weight(1f)) {
                                        Text(item.name, style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.Bold, color = EnvoyTextPrimary)
                                        Text(
                                            item.address,
                                            style = MaterialTheme.typography.bodySmall,
                                            fontFamily = FontFamily.Monospace,
                                            color = EnvoyTextSecondary
                                        )
                                        if (item.isBonded) {
                                            Text("Paired in Android Settings", style = MaterialTheme.typography.labelSmall, color = EnvoyConnected)
                                        } else if (item.rssi != 0) {
                                            Text("Signal: ${item.rssi} dBm", style = MaterialTheme.typography.labelSmall, color = EnvoyTextMuted)
                                        }
                                    }
                                    Button(
                                        onClick = { if (!isConnecting) viewModel.connectToDevice(item.device) },
                                        enabled = !isConnecting,
                                        shape = RoundedCornerShape(8.dp),
                                        contentPadding = PaddingValues(horizontal = 12.dp, vertical = 4.dp)
                                    ) {
                                        if (isConnecting && connectingAddress == item.address) {
                                            Row(verticalAlignment = Alignment.CenterVertically) {
                                                CircularProgressIndicator(
                                                    modifier = Modifier.size(14.dp),
                                                    strokeWidth = 2.dp,
                                                    color = Color.White
                                                )
                                                Spacer(modifier = Modifier.width(6.dp))
                                                Text("Connecting...")
                                            }
                                        } else {
                                            Text("Connect")
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
            }
        },
        confirmButton = {
            TextButton(onClick = { viewModel.rescan() }) {
                Text(if (isScanning) "Scanning..." else "Rescan", color = EnvoyPrimaryLight)
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text("Close", color = EnvoyTextSecondary)
            }
        },
        containerColor = EnvoySurface
    )
}


// ─── 5. OOBE SETUP DIALOG (FRESH BAND PROVISIONING) ─────────────────────────────

@Composable
fun OobeSetupDialog(
    viewModel: BandViewModel,
    onDismiss: () -> Unit
) {
    val isConnected by viewModel.isConnected.collectAsState()
    val isProvisioning by viewModel.isProvisioning.collectAsState()
    val currentStep by viewModel.provisioningStep.collectAsState()
    val progress by viewModel.provisioningProgress.collectAsState()
    val bandClass by viewModel.bandClass.collectAsState()

    var userName by remember { mutableStateOf("Band User") }
    var heightCmText by remember { mutableStateOf("175") }
    var weightKgText by remember { mutableStateOf("70") }
    var selectedGender by remember { mutableIntStateOf(0) }

    AlertDialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false),
        modifier = Modifier
            .fillMaxWidth(0.92f)
            .padding(vertical = 24.dp),
        title = {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Icon(FluentIcons.Build, contentDescription = null, tint = EnvoyPrimary)
                val dialogTitle = when (bandClass) {
                    BandClass.CARGO -> "Band 1 Setup (OOBE)"
                    BandClass.ENVOY -> "Band 2 Setup (OOBE)"
                    else -> "Fresh Band Setup (OOBE)"
                }
                Text(dialogTitle, color = EnvoyTextPrimary)
            }
        },
        text = {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                val targetModel = when (bandClass) {
                    BandClass.CARGO -> "Microsoft Band (1st Gen)"
                    BandClass.ENVOY -> "Microsoft Band 2"
                    else -> "Microsoft Band"
                }
                Text(
                    "Provision a newly factory-reset $targetModel directly from Android without Microsoft Health cloud servers.",
                    style = MaterialTheme.typography.bodySmall,
                    color = EnvoyTextSecondary
                )

                if (!isConnected) {
                    Surface(
                        shape = RoundedCornerShape(8.dp),
                        color = MaterialTheme.colorScheme.errorContainer,
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Text(
                            text = "Please connect to your $targetModel first before starting OOBE setup.",
                            modifier = Modifier.padding(10.dp),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onErrorContainer
                        )
                    }
                } else {
                    Surface(
                        shape = RoundedCornerShape(8.dp),
                        color = EnvoySurfaceElevated,
                        border = BorderStroke(1.dp, EnvoyBorder),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 10.dp, vertical = 8.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            Icon(
                                imageVector = FluentIcons.Watch,
                                contentDescription = null,
                                tint = EnvoyPrimaryLight,
                                modifier = Modifier.size(16.dp)
                            )
                            Text(
                                text = when (bandClass) {
                                    BandClass.CARGO -> "Detected: Band 1 (Cargo) • Connected UI Flow (No GPS Ephemeris)"
                                    BandClass.ENVOY -> "Detected: Band 2 (Envoy) • Full Stage 8 Flow + GPS Ephemeris"
                                    else -> "Hardware: Auto-detection active"
                                },
                                style = MaterialTheme.typography.labelSmall,
                                color = EnvoyTextSecondary
                            )
                        }
                    }

                    OutlinedTextField(
                        value = userName,
                        onValueChange = { userName = it },
                        label = { Text("User Name") },
                        modifier = Modifier.fillMaxWidth(),
                        singleLine = true,
                        enabled = !isProvisioning
                    )

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        OutlinedTextField(
                            value = heightCmText,
                            onValueChange = { heightCmText = it.filter { c -> c.isDigit() } },
                            label = { Text("Height (cm)") },
                            modifier = Modifier.weight(1f),
                            singleLine = true,
                            enabled = !isProvisioning
                        )
                        OutlinedTextField(
                            value = weightKgText,
                            onValueChange = { weightKgText = it.filter { c -> c.isDigit() } },
                            label = { Text("Weight (kg)") },
                            modifier = Modifier.weight(1f),
                            singleLine = true,
                            enabled = !isProvisioning
                        )
                    }

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text("Gender:", style = MaterialTheme.typography.bodyMedium, color = EnvoyTextPrimary)
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            FilterChip(
                                selected = selectedGender == 0,
                                onClick = { if (!isProvisioning) selectedGender = 0 },
                                label = { Text("Male") },
                                enabled = !isProvisioning
                            )
                            FilterChip(
                                selected = selectedGender == 1,
                                onClick = { if (!isProvisioning) selectedGender = 1 },
                                label = { Text("Female") },
                                enabled = !isProvisioning
                            )
                        }
                    }

                    if (isProvisioning) {
                        Spacer(modifier = Modifier.height(4.dp))
                        Column(modifier = Modifier.fillMaxWidth()) {
                            LinearProgressIndicator(
                                progress = { progress },
                                modifier = Modifier.fillMaxWidth()
                            )
                            Spacer(modifier = Modifier.height(6.dp))
                            Text(
                                text = currentStep,
                                style = MaterialTheme.typography.bodySmall,
                                color = EnvoyPrimaryLight
                            )
                        }
                    }

                    Spacer(modifier = Modifier.height(4.dp))

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Button(
                            onClick = {
                                val height = heightCmText.toIntOrNull() ?: 175
                                val weight = weightKgText.toIntOrNull() ?: 70
                                viewModel.startProvisioning(userName, height, weight, selectedGender)
                            },
                            modifier = Modifier.weight(1f),
                            enabled = !isProvisioning && isConnected
                        ) {
                            Text(if (isProvisioning) "Setting up..." else "Start Full Setup")
                        }

                        OutlinedButton(
                            onClick = { viewModel.completeOobeQuick() },
                            enabled = !isProvisioning && isConnected
                        ) {
                            Text("Finalize Only")
                        }
                    }
                }
            }
        },
        confirmButton = {
            TextButton(onClick = onDismiss) {
                Text("Close", color = EnvoyPrimaryLight)
            }
        },
        containerColor = EnvoySurface
    )
}


@Composable
fun BandHelpDialog(onDismiss: () -> Unit) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Box(
                    modifier = Modifier
                        .size(36.dp)
                        .clip(CircleShape)
                        .background(EnvoyPrimary.copy(alpha = 0.2f)),
                    contentAlignment = Alignment.Center
                ) {
                    Icon(
                        FluentIcons.HelpOutline,
                        contentDescription = null,
                        tint = EnvoyPrimaryLight,
                        modifier = Modifier.size(20.dp)
                    )
                }
                Text(
                    "Microsoft Band Guide & Help",
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.Bold,
                    color = Color.White
                )
            }
        },
        text = {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState())
            ) {
                Text(
                    "• Step & Calorie Goals: Track your daily activity progress in real-time. Goals update as you walk, run, and move.\n\n" +
                    "• Recording Workouts: Start a Run, Bike ride, or Exercise session directly on your Band. When you finish, tap 'See all' or sync in the Fitness tab to import and inspect splits, elevation gain, and HR zones.\n\n" +
                    "• GPS & TCX Export: Outdoor workouts with GPS can be exported to standard .TCX files compatible with Strava, Garmin Connect, and Runkeeper.\n\n" +
                    "• Sensors & Live Stream: View real-time heart rate, skin temperature, GSR, UV index, and elevation from the Summary and Health tabs.",
                    style = MaterialTheme.typography.bodyMedium,
                    color = EnvoyTextSecondary,
                    lineHeight = 20.sp
                )
            }
        },
        confirmButton = {
            Button(
                onClick = onDismiss,
                colors = ButtonDefaults.buttonColors(containerColor = EnvoyPrimary)
            ) {
                Text("Got it")
            }
        },
        containerColor = EnvoySurface
    )
}

@Composable
private fun ProfileOptionRow(
    label: String,
    leftLabel: String,
    rightLabel: String,
    leftSelected: Boolean,
    onSelectLeft: () -> Unit,
    onSelectRight: () -> Unit
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.bodySmall,
            fontWeight = FontWeight.Medium,
            color = EnvoyTextSecondary
        )
        Row(
            modifier = Modifier
                .clip(RoundedCornerShape(8.dp))
                .background(EnvoySurfaceElevated)
                .border(1.dp, FluentStrokeSubtle, RoundedCornerShape(8.dp))
                .padding(2.dp),
            horizontalArrangement = Arrangement.spacedBy(2.dp)
        ) {
            ProfileSegmentButton(text = leftLabel, selected = leftSelected, onClick = onSelectLeft)
            ProfileSegmentButton(text = rightLabel, selected = !leftSelected, onClick = onSelectRight)
        }
    }
}

@Composable
private fun ProfileSegmentButton(
    text: String,
    selected: Boolean,
    onClick: () -> Unit
) {
    Box(
        modifier = Modifier
            .clip(RoundedCornerShape(6.dp))
            .background(if (selected) EnvoyPrimary.copy(alpha = 0.30f) else Color.Transparent)
            .clickable(onClick = onClick)
            .padding(horizontal = 10.dp, vertical = 5.dp),
        contentAlignment = Alignment.Center
    ) {
        Text(
            text = text,
            style = MaterialTheme.typography.labelSmall,
            fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal,
            color = if (selected) Color.White else EnvoyTextSecondary
        )
    }
}

@Composable
internal fun <T> FluentSegmentedRow(
    options: List<T>,
    selected: T,
    labelOf: (T) -> String,
    onSelect: (T) -> Unit,
    modifier: Modifier = Modifier
) {
    Row(
        modifier = modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(8.dp))
            .background(EnvoySurfaceElevated)
            .border(1.dp, FluentStrokeSubtle, RoundedCornerShape(8.dp))
            .padding(3.dp),
        horizontalArrangement = Arrangement.spacedBy(2.dp)
    ) {
        options.forEach { option ->
            val isSelected = option == selected
            Box(
                modifier = Modifier
                    .weight(1f)
                    .clip(RoundedCornerShape(6.dp))
                    .background(if (isSelected) EnvoyPrimary.copy(alpha = 0.34f) else Color.Transparent)
                    .clickable { onSelect(option) }
                    .padding(vertical = 6.dp),
                contentAlignment = Alignment.Center
            ) {
                Text(
                    text = labelOf(option),
                    style = MaterialTheme.typography.labelSmall,
                    fontWeight = if (isSelected) FontWeight.SemiBold else FontWeight.Normal,
                    color = if (isSelected) Color.White else EnvoyTextSecondary,
                    maxLines = 1
                )
            }
        }
    }
}

@Composable
internal fun HeartRateCheckInModeRow(
    selected: HeartRateCheckInMode,
    onSelect: (HeartRateCheckInMode) -> Unit,
    modifier: Modifier = Modifier
) {
    Row(
        modifier = modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(8.dp))
            .background(EnvoySurfaceElevated)
            .border(1.dp, FluentStrokeSubtle, RoundedCornerShape(8.dp))
            .padding(3.dp),
        horizontalArrangement = Arrangement.spacedBy(2.dp)
    ) {
        HeartRateCheckInMode.entries.forEach { mode ->
            val isSelected = mode == selected
            val activeBg = when {
                !isSelected -> Color.Transparent
                mode.isContinuous -> EnvoyWarning.copy(alpha = 0.28f)
                else -> EnvoyPrimary.copy(alpha = 0.34f)
            }
            val activeText = when {
                !isSelected -> EnvoyTextSecondary
                mode.isContinuous -> EnvoyWarning
                else -> Color.White
            }
            Box(
                modifier = Modifier
                    .weight(1f)
                    .clip(RoundedCornerShape(6.dp))
                    .background(activeBg)
                    .clickable { onSelect(mode) }
                    .padding(vertical = 6.dp),
                contentAlignment = Alignment.Center
            ) {
                Text(
                    text = mode.shortLabel,
                    style = MaterialTheme.typography.labelSmall,
                    fontWeight = if (isSelected) FontWeight.SemiBold else FontWeight.Normal,
                    color = activeText,
                    maxLines = 1
                )
            }
        }
    }
}


