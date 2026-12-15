@file:Suppress("FunctionName")

package com.shiro.reband

import android.Manifest
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedContent
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import com.shiro.reband.ui.theme.*
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlin.math.roundToInt

private enum class SetupStep(val title: String) {
    WELCOME("Welcome"),
    PERMISSIONS("Permissions"),
    LANGUAGE("Band Language"),
    PERSONAL_INFO("Personal Info"),
    SELECT_BAND("Add your Band"),
    PAIR_BAND("Pair your Band"),
    NAME_BAND("Name your Band"),
    APPEARANCE("Style your Band")
}

private data class BandLanguageOption(
    val code: String,
    val label: String,
    val region: String,
    val defaultMetric: Boolean
)

private val BAND_LANGUAGE_OPTIONS = listOf(
    BandLanguageOption("en-US", "English (United States)", "12-hour · mi / °F / lb", false),
    BandLanguageOption("en-GB", "English (United Kingdom)", "24-hour · km / °C / kg", true),
    BandLanguageOption("fr-FR", "Français (France)", "24-hour · km / °C / kg", true),
    BandLanguageOption("de-DE", "Deutsch (Deutschland)", "24-hour · km / °C / kg", true),
    BandLanguageOption("it-IT", "Italiano (Italia)", "24-hour · km / °C / kg", true),
    BandLanguageOption("es-ES", "Español (España)", "24-hour · km / °C / kg", true)
)

@Composable
fun FirstTimeSetupScreen(
    viewModel: BandViewModel,
    onEnsureBleServiceReady: () -> Unit,
    onFinish: () -> Unit
) {
    val context = LocalContext.current
    val userSettings by viewModel.userSettings.collectAsState()
    val isConnected by viewModel.isConnected.collectAsState()
    val isConnecting by viewModel.isConnecting.collectAsState()
    val connectingAddress by viewModel.connectingAddress.collectAsState()
    val isScanning by viewModel.isScanning.collectAsState()
    val discoveredDevices by viewModel.discoveredDevices.collectAsState()
    val showAllBluetoothDevices by viewModel.showAllBluetoothDevices.collectAsState()
    val connectionError by viewModel.connectionError.collectAsState()
    val bandClass by viewModel.bandClass.collectAsState()
    val isProvisioning by viewModel.isProvisioning.collectAsState()
    val provisioningStep by viewModel.provisioningStep.collectAsState()

    var currentStep by rememberSaveable { mutableStateOf(SetupStep.WELCOME) }
    var selectedLanguageCode by rememberSaveable { mutableStateOf(userSettings.bandLanguageCode) }
    var selectedBandGen by rememberSaveable {
        mutableStateOf(if (bandClass == BandClass.CARGO) BandClass.CARGO else BandClass.ENVOY)
    }

    // Personal info draft state
    var profileName by rememberSaveable { mutableStateOf(userSettings.displayName) }
    var gender by rememberSaveable { mutableIntStateOf(userSettings.gender) }
    var distanceMetric by rememberSaveable { mutableStateOf(userSettings.distanceMetric) }
    var tempMetric by rememberSaveable { mutableStateOf(userSettings.tempMetric) }
    var weightMetric by rememberSaveable { mutableStateOf(userSettings.weightMetric) }
    var use24HourClock by rememberSaveable { mutableStateOf(userSettings.use24HourClock) }
    var wearWrist by rememberSaveable { mutableStateOf(userSettings.wearWrist) }
    var heightInput by rememberSaveable {
        val v = if (userSettings.weightMetric) userSettings.heightCm else (userSettings.heightCm / 2.54).roundToInt()
        mutableStateOf(v.toString())
    }
    var weightInput by rememberSaveable {
        val v = if (userSettings.weightMetric) userSettings.weightKg.roundToInt() else (userSettings.weightKg * 2.20462262).roundToInt()
        mutableStateOf(v.toString())
    }

    // Band rename draft (post-pair step)
    var bandNickname by rememberSaveable { mutableStateOf(userSettings.displayName) }

    // Permissions status
    var permissionRefreshTick by remember { mutableIntStateOf(0) }
    val requiredPermissions = remember {
        buildList {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                add(Manifest.permission.BLUETOOTH_SCAN)
                add(Manifest.permission.BLUETOOTH_CONNECT)
            }
            add(Manifest.permission.ACCESS_FINE_LOCATION)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                add(Manifest.permission.POST_NOTIFICATIONS)
            }
        }
    }
    val permissionLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) {
        permissionRefreshTick++
        onEnsureBleServiceReady()
    }
    val btEnableLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) {
        permissionRefreshTick++
        if (currentStep == SetupStep.PAIR_BAND) {
            onEnsureBleServiceReady()
            viewModel.rescan()
        }
    }

    val hasBtPermissions = remember(permissionRefreshTick) {
        val btPerms = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            listOf(Manifest.permission.BLUETOOTH_SCAN, Manifest.permission.BLUETOOTH_CONNECT, Manifest.permission.ACCESS_FINE_LOCATION)
        } else {
            listOf(Manifest.permission.ACCESS_FINE_LOCATION)
        }
        btPerms.all { ContextCompat.checkSelfPermission(context, it) == PackageManager.PERMISSION_GRANTED }
    }
    val hasNotifPermission = remember(permissionRefreshTick) {
        Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU ||
            ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED
    }

    // Trigger scanning whenever entering the Pair step
    LaunchedEffect(currentStep) {
        if (currentStep == SetupStep.PAIR_BAND) {
            onEnsureBleServiceReady()
            val btMgr = context.getSystemService(Context.BLUETOOTH_SERVICE) as? BluetoothManager
            val adapter = btMgr?.adapter
            if (adapter != null && !adapter.isEnabled) {
                runCatching { btEnableLauncher.launch(Intent(BluetoothAdapter.ACTION_REQUEST_ENABLE)) }
            } else if (hasBtPermissions) {
                viewModel.rescan()
            }
        }
    }

    // Auto-advance from Pair -> Name Band when connected
    var pairedDuringSetup by rememberSaveable { mutableStateOf(false) }
    LaunchedEffect(isConnected, currentStep) {
        if (isConnected && currentStep == SetupStep.PAIR_BAND) {
            pairedDuringSetup = true
            bandNickname = profileName
            currentStep = SetupStep.NAME_BAND
        }
    }

    fun buildPersonalSettings(): BandUserSettings {
        val parsedHeightCm = heightInput.toIntOrNull()?.let { raw ->
            if (weightMetric) raw else (raw * 2.54).roundToInt()
        } ?: userSettings.heightCm
        val parsedWeightKg = weightInput.toDoubleOrNull()?.let { raw ->
            if (weightMetric) raw else raw * 0.45359237
        } ?: userSettings.weightKg
        return userSettings.copy(
            displayName = profileName.trim().take(16).ifEmpty { "Band User" },
            heightCm = parsedHeightCm,
            weightKg = parsedWeightKg,
            gender = gender,
            distanceMetric = distanceMetric,
            tempMetric = tempMetric,
            weightMetric = weightMetric,
            use24HourClock = use24HourClock,
            wearWrist = wearWrist,
            bandLanguageCode = selectedLanguageCode
        ).normalized()
    }

    Surface(
        modifier = Modifier
            .fillMaxSize()
            .systemBarsPadding(),
        color = EnvoyBackground
    ) {
        Column(modifier = Modifier.fillMaxSize()) {
            // Top step indicator
            val stepIndex = SetupStep.entries.indexOf(currentStep)
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 20.dp, vertical = 12.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = "Step ${stepIndex + 1} of ${SetupStep.entries.size}",
                        style = MaterialTheme.typography.labelSmall,
                        color = EnvoyTextMuted
                    )
                    if (currentStep != SetupStep.WELCOME) {
                        TextButton(
                            onClick = {
                                viewModel.markSetupComplete(true)
                                onFinish()
                            },
                            contentPadding = PaddingValues(horizontal = 8.dp, vertical = 2.dp)
                        ) {
                            Text("Exit setup", style = MaterialTheme.typography.labelSmall, color = EnvoyTextSecondary)
                        }
                    }
                }
                LinearProgressIndicator(
                    progress = { (stepIndex + 1).toFloat() / SetupStep.entries.size.toFloat() },
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(4.dp)
                        .clip(CircleShape),
                    color = EnvoyPrimary,
                    trackColor = EnvoySurfaceVariant
                )
            }

            AnimatedContent(
                targetState = currentStep,
                modifier = Modifier.weight(1f),
                label = "SetupStepContent"
            ) { step ->
                when (step) {
                    SetupStep.WELCOME -> WelcomeStep(
                        onGetStarted = { currentStep = SetupStep.PERMISSIONS },
                        onSkipToApp = {
                            viewModel.markSetupComplete(true)
                            onFinish()
                        }
                    )

                    SetupStep.PERMISSIONS -> PermissionsStep(
                        hasBtPermissions = hasBtPermissions,
                        hasNotifPermission = hasNotifPermission,
                        onGrantPermissions = {
                            permissionLauncher.launch(requiredPermissions.toTypedArray())
                        },
                        onBack = { currentStep = SetupStep.WELCOME },
                        onContinue = {
                            onEnsureBleServiceReady()
                            currentStep = SetupStep.LANGUAGE
                        }
                    )

                    SetupStep.LANGUAGE -> BandLanguageStep(
                        selectedCode = selectedLanguageCode,
                        onSelect = { opt ->
                            selectedLanguageCode = opt.code
                            distanceMetric = opt.defaultMetric
                            tempMetric = opt.defaultMetric
                            weightMetric = opt.defaultMetric
                            use24HourClock = opt.defaultMetric
                            heightInput = if (opt.defaultMetric) userSettings.heightCm.toString() else (userSettings.heightCm / 2.54).roundToInt().toString()
                            weightInput = if (opt.defaultMetric) userSettings.weightKg.roundToInt().toString() else (userSettings.weightKg * 2.20462262).roundToInt().toString()
                        },
                        onBack = { currentStep = SetupStep.PERMISSIONS },
                        onContinue = { currentStep = SetupStep.PERSONAL_INFO }
                    )

                    SetupStep.PERSONAL_INFO -> PersonalInfoStep(
                        profileName = profileName,
                        onNameChange = { if (it.length <= 16) profileName = it },
                        heightInput = heightInput,
                        onHeightChange = { heightInput = it.filter { c -> c.isDigit() }.take(3) },
                        weightInput = weightInput,
                        onWeightChange = { weightInput = it.filter { c -> c.isDigit() }.take(3) },
                        gender = gender,
                        onGenderChange = { gender = it },
                        weightMetric = weightMetric,
                        onUnitsChange = { metric ->
                            if (weightMetric != metric) {
                                val h = heightInput.toIntOrNull()
                                val w = weightInput.toDoubleOrNull()
                                weightMetric = metric
                                distanceMetric = metric
                                tempMetric = metric
                                if (h != null) {
                                    heightInput = if (metric) (h * 2.54).roundToInt().toString() else (h / 2.54).roundToInt().toString()
                                }
                                if (w != null) {
                                    weightInput = if (metric) (w * 0.45359237).roundToInt().toString() else (w * 2.20462262).roundToInt().toString()
                                }
                            }
                        },
                        use24HourClock = use24HourClock,
                        onClockChange = { use24HourClock = it },
                        wearWrist = wearWrist,
                        onWristChange = { wearWrist = it },
                        onBack = { currentStep = SetupStep.LANGUAGE },
                        onContinue = {
                            viewModel.saveAndSyncProfile(buildPersonalSettings())
                            bandNickname = profileName
                            currentStep = SetupStep.SELECT_BAND
                        }
                    )

                    SetupStep.SELECT_BAND -> SelectBandGenerationStep(
                        onSelectBand = { gen ->
                            selectedBandGen = gen
                            viewModel.selectBandGeneration(gen)
                            currentStep = SetupStep.PAIR_BAND
                        },
                        onBack = { currentStep = SetupStep.PERSONAL_INFO },
                        onSkipPairing = {
                            currentStep = SetupStep.NAME_BAND
                        }
                    )

                    SetupStep.PAIR_BAND -> PairBandFullPageStep(
                        selectedGeneration = selectedBandGen,
                        isScanning = isScanning,
                        isConnecting = isConnecting,
                        connectingAddress = connectingAddress,
                        isConnected = isConnected,
                        isProvisioning = isProvisioning,
                        provisioningStep = provisioningStep,
                        discoveredDevices = discoveredDevices,
                        showAllBluetoothDevices = showAllBluetoothDevices,
                        connectionError = connectionError,
                        onToggleShowAll = { viewModel.setShowAllBluetoothDevices(it) },
                        onSelectDevice = { band ->
                            if (!isConnecting) viewModel.connectToDevice(band.device)
                        },
                        onRefresh = {
                            onEnsureBleServiceReady()
                            viewModel.rescan()
                        },
                        onCancel = {
                            viewModel.closeDevicePicker()
                            currentStep = SetupStep.SELECT_BAND
                        },
                        onCompleteOobe = {
                            val settings = buildPersonalSettings()
                            viewModel.startProvisioning(
                                userName = settings.displayName,
                                heightCm = settings.heightCm,
                                weightKg = settings.weightKg.roundToInt(),
                                gender = settings.gender
                            )
                        },
                        onContinue = {
                            bandNickname = profileName
                            currentStep = SetupStep.NAME_BAND
                        }
                    )

                    SetupStep.NAME_BAND -> NameBandStep(
                        bandName = bandNickname,
                        onNameChange = { if (it.length <= 16) bandNickname = it },
                        isConnected = isConnected,
                        onBack = {
                            currentStep = if (pairedDuringSetup) SetupStep.PAIR_BAND else SetupStep.SELECT_BAND
                        },
                        onSkip = { currentStep = SetupStep.APPEARANCE },
                        onSaveAndContinue = {
                            val trimmed = bandNickname.trim().take(16).ifEmpty { "Band User" }
                            profileName = trimmed
                            viewModel.saveAndSyncProfile(buildPersonalSettings().copy(displayName = trimmed))
                            currentStep = SetupStep.APPEARANCE
                        }
                    )

                    SetupStep.APPEARANCE -> AppearanceSetupStep(
                        viewModel = viewModel,
                        bandClass = if (bandClass != BandClass.UNKNOWN) bandClass else selectedBandGen,
                        isConnected = isConnected,
                        onBack = { currentStep = SetupStep.NAME_BAND },
                        onSkip = {
                            viewModel.markSetupComplete(true)
                            onFinish()
                        },
                        onApplyAndFinish = { theme, wallpaperBmp ->
                            if (isConnected) {
                                viewModel.setBandTheme(theme.colors)
                                viewModel.applyCrop(wallpaperBmp)
                                viewModel.setMeTileImage(wallpaperBmp)
                            } else {
                                viewModel.applyCrop(wallpaperBmp)
                            }
                            viewModel.markSetupComplete(true)
                            onFinish()
                        }
                    )
                }
            }
        }
    }
}

@Composable
private fun WelcomeStep(
    onGetStarted: () -> Unit,
    onSkipToApp: () -> Unit
) {
    Column(
        modifier = Modifier
            .fillMaxSize()
            .padding(24.dp),
        verticalArrangement = Arrangement.SpaceBetween
    ) {
        Column(
            modifier = Modifier.weight(1f),
            verticalArrangement = Arrangement.Center,
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            Box(
                modifier = Modifier
                    .size(88.dp)
                    .clip(RoundedCornerShape(24.dp))
                    .background(Brush.linearGradient(listOf(EnvoyPrimary, Color(0xFF0078D4)))),
                contentAlignment = Alignment.Center
            ) {
                Icon(
                    imageVector = FluentIcons.Watch,
                    contentDescription = null,
                    tint = Color.White,
                    modifier = Modifier.size(44.dp)
                )
            }
            Spacer(modifier = Modifier.height(24.dp))
            Text(
                text = "Welcome to ReBand",
                style = MaterialTheme.typography.headlineMedium,
                fontWeight = FontWeight.Light,
                color = EnvoyTextPrimary,
                textAlign = TextAlign.Center
            )
            Spacer(modifier = Modifier.height(10.dp))
            Text(
                text = "Set up your Microsoft Band 1 or Band 2 locally on Android — sleep staging, workouts, GPS ephemeris, notifications, and live tiles with no cloud account required.",
                style = MaterialTheme.typography.bodyMedium,
                color = EnvoyTextSecondary,
                textAlign = TextAlign.Center
            )
        }

        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Button(
                onClick = onGetStarted,
                modifier = Modifier.fillMaxWidth().height(50.dp),
                shape = RoundedCornerShape(10.dp)
            ) {
                Text("Get started", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold)
            }
            TextButton(
                onClick = onSkipToApp,
                modifier = Modifier.fillMaxWidth()
            ) {
                Text("Skip setup and open app", color = EnvoyTextSecondary)
            }
        }
    }
}

@Composable
private fun PermissionsStep(
    hasBtPermissions: Boolean,
    hasNotifPermission: Boolean,
    onGrantPermissions: () -> Unit,
    onBack: () -> Unit,
    onContinue: () -> Unit
) {
    Column(
        modifier = Modifier
            .fillMaxSize()
            .padding(24.dp),
        verticalArrangement = Arrangement.SpaceBetween
    ) {
        Column(
            modifier = Modifier
                .weight(1f)
                .verticalScroll(rememberScrollState()),
            verticalArrangement = Arrangement.spacedBy(16.dp)
        ) {
            Text(
                text = "Permissions",
                style = MaterialTheme.typography.headlineMedium,
                fontWeight = FontWeight.Light,
                color = EnvoyTextPrimary
            )
            Text(
                text = "Grant access so the app can discover your Band over Bluetooth, keep background sync alive, and forward phone alerts.",
                style = MaterialTheme.typography.bodyMedium,
                color = EnvoyTextSecondary
            )

            PermissionStatusCard(
                title = "Bluetooth & Nearby Devices",
                description = "Required to scan for, pair with, and sync data from Microsoft Band 1 and Band 2.",
                granted = hasBtPermissions
            )
            PermissionStatusCard(
                title = "Location Access",
                description = "Required by Android for Bluetooth discovery and outdoor GPS workout tracking.",
                granted = hasBtPermissions
            )
            PermissionStatusCard(
                title = "Notifications",
                description = "Keeps the Band connection service running reliably and shows sync alerts.",
                granted = hasNotifPermission
            )

            if (!hasBtPermissions || !hasNotifPermission) {
                OutlinedButton(
                    onClick = onGrantPermissions,
                    modifier = Modifier.fillMaxWidth().height(46.dp),
                    shape = RoundedCornerShape(10.dp)
                ) {
                    Text("Grant needed permissions")
                }
            }
        }

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            OutlinedButton(
                onClick = onBack,
                modifier = Modifier.weight(1f).height(48.dp),
                shape = RoundedCornerShape(10.dp)
            ) {
                Text("Back")
            }
            Button(
                onClick = onContinue,
                modifier = Modifier.weight(1f).height(48.dp),
                shape = RoundedCornerShape(10.dp)
            ) {
                Text(if (hasBtPermissions) "Continue" else "Continue anyway")
            }
        }
    }
}

@Composable
private fun PermissionStatusCard(
    title: String,
    description: String,
    granted: Boolean
) {
    FluentCard(shape = RoundedCornerShape(12.dp)) {
        Row(
            modifier = Modifier.fillMaxWidth().padding(14.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Icon(
                imageVector = if (granted) Icons.Default.CheckCircle else FluentIcons.Info,
                contentDescription = null,
                tint = if (granted) EnvoyConnected else EnvoyWarning,
                modifier = Modifier.size(22.dp)
            )
            Column(modifier = Modifier.weight(1f)) {
                Text(title, style = MaterialTheme.typography.titleSmall, color = EnvoyTextPrimary)
                Text(description, style = MaterialTheme.typography.labelSmall, color = EnvoyTextSecondary)
            }
            Text(
                text = if (granted) "Granted" else "Needed",
                style = MaterialTheme.typography.labelSmall,
                fontWeight = FontWeight.SemiBold,
                color = if (granted) EnvoyConnected else EnvoyWarning
            )
        }
    }
}

@Composable
private fun BandLanguageStep(
    selectedCode: String,
    onSelect: (BandLanguageOption) -> Unit,
    onBack: () -> Unit,
    onContinue: () -> Unit
) {
    Column(
        modifier = Modifier
            .fillMaxSize()
            .padding(24.dp),
        verticalArrangement = Arrangement.SpaceBetween
    ) {
        Column(
            modifier = Modifier.weight(1f),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Text(
                text = "Band language",
                style = MaterialTheme.typography.headlineMedium,
                fontWeight = FontWeight.Light,
                color = EnvoyTextPrimary
            )
            Text(
                text = "Choose the language and regional defaults to sync to your Microsoft Band.",
                style = MaterialTheme.typography.bodyMedium,
                color = EnvoyTextSecondary
            )

            LazyColumn(
                modifier = Modifier.fillMaxWidth().weight(1f),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                items(BAND_LANGUAGE_OPTIONS) { opt ->
                    val selected = opt.code == selectedCode
                    Surface(
                        shape = RoundedCornerShape(10.dp),
                        color = if (selected) EnvoyPrimary.copy(alpha = 0.18f) else EnvoySurfaceElevated,
                        border = BorderStroke(1.dp, if (selected) EnvoyPrimaryLight else FluentStrokeSubtle),
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(10.dp))
                            .clickable { onSelect(opt) }
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth().padding(14.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween
                        ) {
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = opt.label,
                                    style = MaterialTheme.typography.bodyMedium,
                                    fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal,
                                    color = EnvoyTextPrimary
                                )
                                Text(
                                    text = opt.region,
                                    style = MaterialTheme.typography.labelSmall,
                                    color = EnvoyTextMuted
                                )
                            }
                            RadioButton(selected = selected, onClick = { onSelect(opt) })
                        }
                    }
                }
            }
        }

        Row(
            modifier = Modifier.fillMaxWidth().padding(top = 12.dp),
            horizontalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            OutlinedButton(
                onClick = onBack,
                modifier = Modifier.weight(1f).height(48.dp),
                shape = RoundedCornerShape(10.dp)
            ) { Text("Back") }
            Button(
                onClick = onContinue,
                modifier = Modifier.weight(1f).height(48.dp),
                shape = RoundedCornerShape(10.dp)
            ) { Text("Continue") }
        }
    }
}

@Composable
private fun PersonalInfoStep(
    profileName: String,
    onNameChange: (String) -> Unit,
    heightInput: String,
    onHeightChange: (String) -> Unit,
    weightInput: String,
    onWeightChange: (String) -> Unit,
    gender: Int,
    onGenderChange: (Int) -> Unit,
    weightMetric: Boolean,
    onUnitsChange: (Boolean) -> Unit,
    use24HourClock: Boolean,
    onClockChange: (Boolean) -> Unit,
    wearWrist: String,
    onWristChange: (String) -> Unit,
    onBack: () -> Unit,
    onContinue: () -> Unit
) {
    Column(
        modifier = Modifier
            .fillMaxSize()
            .padding(24.dp),
        verticalArrangement = Arrangement.SpaceBetween
    ) {
        Column(
            modifier = Modifier
                .weight(1f)
                .verticalScroll(rememberScrollState()),
            verticalArrangement = Arrangement.spacedBy(14.dp)
        ) {
            Text(
                text = "Personal info",
                style = MaterialTheme.typography.headlineMedium,
                fontWeight = FontWeight.Light,
                color = EnvoyTextPrimary
            )
            Text(
                text = "Used for calorie burn, stride length, and syncing your Band profile.",
                style = MaterialTheme.typography.bodyMedium,
                color = EnvoyTextSecondary
            )

            OutlinedTextField(
                value = profileName,
                onValueChange = onNameChange,
                label = { Text("Your name / Band name (max 16 chars)") },
                singleLine = true,
                modifier = Modifier.fillMaxWidth()
            )

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                OutlinedTextField(
                    value = heightInput,
                    onValueChange = onHeightChange,
                    label = { Text(if (weightMetric) "Height (cm)" else "Height (in)") },
                    singleLine = true,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                    modifier = Modifier.weight(1f)
                )
                OutlinedTextField(
                    value = weightInput,
                    onValueChange = onWeightChange,
                    label = { Text(if (weightMetric) "Weight (kg)" else "Weight (lb)") },
                    singleLine = true,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                    modifier = Modifier.weight(1f)
                )
            }

            SetupSegmentedRow("Gender", "Male", "Female", gender == 0, { onGenderChange(0) }, { onGenderChange(1) })
            SetupSegmentedRow("Units", "Metric", "Imperial", weightMetric, { onUnitsChange(true) }, { onUnitsChange(false) })
            SetupSegmentedRow("Clock", "12-hour", "24-hour", !use24HourClock, { onClockChange(false) }, { onClockChange(true) })
            SetupSegmentedRow("Wrist", "Left", "Right", wearWrist != BandUserSettings.WRIST_RIGHT, { onWristChange(BandUserSettings.WRIST_LEFT) }, { onWristChange(BandUserSettings.WRIST_RIGHT) })
        }

        Row(
            modifier = Modifier.fillMaxWidth().padding(top = 12.dp),
            horizontalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            OutlinedButton(
                onClick = onBack,
                modifier = Modifier.weight(1f).height(48.dp),
                shape = RoundedCornerShape(10.dp)
            ) { Text("Back") }
            Button(
                onClick = onContinue,
                modifier = Modifier.weight(1f).height(48.dp),
                shape = RoundedCornerShape(10.dp)
            ) { Text("Continue") }
        }
    }
}

@Composable
private fun SetupSegmentedRow(
    label: String,
    leftLabel: String,
    rightLabel: String,
    leftSelected: Boolean,
    onSelectLeft: () -> Unit,
    onSelectRight: () -> Unit
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween
    ) {
        Text(label, style = MaterialTheme.typography.bodyMedium, color = EnvoyTextPrimary)
        Surface(
            shape = RoundedCornerShape(8.dp),
            color = EnvoySurfaceVariant,
            border = BorderStroke(1.dp, FluentStrokeSubtle)
        ) {
            Row(modifier = Modifier.padding(2.dp)) {
                listOf(leftLabel to true, rightLabel to false).forEach { (text, isLeft) ->
                    val active = leftSelected == isLeft
                    Surface(
                        shape = RoundedCornerShape(6.dp),
                        color = if (active) EnvoyPrimary else Color.Transparent,
                        modifier = Modifier
                            .clip(RoundedCornerShape(6.dp))
                            .clickable { if (isLeft) onSelectLeft() else onSelectRight() }
                    ) {
                        Text(
                            text = text,
                            style = MaterialTheme.typography.labelMedium,
                            color = if (active) Color.White else EnvoyTextSecondary,
                            modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp)
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun SelectBandGenerationStep(
    onSelectBand: (BandClass) -> Unit,
    onBack: () -> Unit,
    onSkipPairing: () -> Unit
) {
    Column(
        modifier = Modifier
            .fillMaxSize()
            .padding(24.dp),
        verticalArrangement = Arrangement.SpaceBetween
    ) {
        Column(
            modifier = Modifier
                .weight(1f)
                .verticalScroll(rememberScrollState()),
            verticalArrangement = Arrangement.spacedBy(16.dp)
        ) {
            Text(
                text = "Add your Band",
                style = MaterialTheme.typography.headlineMedium,
                fontWeight = FontWeight.Light,
                color = EnvoyTextPrimary
            )
            Text(
                text = "Which Microsoft Band do you own? Choose below.",
                style = MaterialTheme.typography.bodyMedium,
                color = EnvoyTextSecondary
            )

            // Microsoft Band 2 card (Blue, curved side profile)
            Surface(
                shape = RoundedCornerShape(10.dp),
                color = Color(0xFF1582D8),
                modifier = Modifier
                    .fillMaxWidth()
                    .height(168.dp)
                    .clip(RoundedCornerShape(10.dp))
                    .clickable { onSelectBand(BandClass.ENVOY) }
            ) {
                Box(modifier = Modifier.fillMaxSize()) {
                    Text(
                        text = "Microsoft Band 2",
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.Medium,
                        color = Color.White,
                        modifier = Modifier
                            .align(Alignment.TopStart)
                            .padding(16.dp)
                    )
                    Image(
                        painter = painterResource(id = R.drawable.addbandenvoy),
                        contentDescription = "Microsoft Band 2",
                        contentScale = ContentScale.Fit,
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(118.dp)
                            .align(Alignment.BottomCenter)
                            .padding(horizontal = 24.dp)
                    )
                }
            }

            // Microsoft Band 1 card (Purple, flat side profile)
            Surface(
                shape = RoundedCornerShape(10.dp),
                color = Color(0xFF6B558E),
                modifier = Modifier
                    .fillMaxWidth()
                    .height(168.dp)
                    .clip(RoundedCornerShape(10.dp))
                    .clickable { onSelectBand(BandClass.CARGO) }
            ) {
                Box(modifier = Modifier.fillMaxSize()) {
                    Text(
                        text = "Microsoft Band",
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.Medium,
                        color = Color.White,
                        modifier = Modifier
                            .align(Alignment.TopStart)
                            .padding(16.dp)
                    )
                    Image(
                        painter = painterResource(id = R.drawable.addbandcargo),
                        contentDescription = "Microsoft Band",
                        contentScale = ContentScale.Fit,
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(118.dp)
                            .align(Alignment.BottomCenter)
                            .padding(horizontal = 24.dp)
                    )
                }
            }

            TextButton(
                onClick = onSkipPairing,
                modifier = Modifier.align(Alignment.Start),
                contentPadding = PaddingValues(0.dp)
            ) {
                Text(
                    text = "Set up without pairing a Band for now  >",
                    style = MaterialTheme.typography.bodySmall,
                    color = EnvoyTextSecondary
                )
            }
        }

        OutlinedButton(
            onClick = onBack,
            modifier = Modifier.fillMaxWidth().height(48.dp),
            shape = RoundedCornerShape(10.dp)
        ) {
            Text("Back")
        }
    }
}

@Composable
private fun PairBandFullPageStep(
    selectedGeneration: BandClass,
    isScanning: Boolean,
    isConnecting: Boolean,
    connectingAddress: String?,
    isConnected: Boolean,
    isProvisioning: Boolean,
    provisioningStep: String?,
    discoveredDevices: List<DiscoveredBand>,
    showAllBluetoothDevices: Boolean,
    connectionError: String?,
    onToggleShowAll: (Boolean) -> Unit,
    onSelectDevice: (DiscoveredBand) -> Unit,
    onRefresh: () -> Unit,
    onCancel: () -> Unit,
    onCompleteOobe: () -> Unit,
    onContinue: () -> Unit
) {
    val targetLabel = if (selectedGeneration == BandClass.CARGO) "Microsoft Band" else "Microsoft Band 2"

    Column(
        modifier = Modifier
            .fillMaxSize()
            .padding(24.dp),
        verticalArrangement = Arrangement.SpaceBetween
    ) {
        Column(
            modifier = Modifier.weight(1f),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Text(
                text = "Pair your Band",
                style = MaterialTheme.typography.headlineMedium,
                fontWeight = FontWeight.Light,
                color = EnvoyTextPrimary
            )
            Text(
                text = "Choose the name of your $targetLabel from the list below.",
                style = MaterialTheme.typography.bodyMedium,
                color = EnvoyTextSecondary
            )

            // Filter toggle: MSFT Band variants by default, or all Bluetooth devices
            FluentCard(shape = RoundedCornerShape(10.dp)) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 12.dp, vertical = 10.dp),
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
                            text = if (showAllBluetoothDevices) {
                                "Showing all nearby & paired Bluetooth devices"
                            } else {
                                "Filtered to MSFT Band / Microsoft Band devices"
                            },
                            style = MaterialTheme.typography.labelSmall,
                            color = EnvoyTextMuted
                        )
                    }
                    Switch(
                        checked = showAllBluetoothDevices,
                        onCheckedChange = onToggleShowAll
                    )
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

            if (isConnected) {
                FluentCard(shape = RoundedCornerShape(12.dp)) {
                    Column(
                        modifier = Modifier.fillMaxWidth().padding(14.dp),
                        verticalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            Icon(Icons.Default.CheckCircle, contentDescription = null, tint = EnvoyConnected)
                            Text("Band connected!", style = MaterialTheme.typography.titleSmall, color = EnvoyConnected)
                        }
                        if (provisioningStep != null) {
                            Text(provisioningStep, style = MaterialTheme.typography.bodySmall, color = EnvoyTextSecondary)
                        }
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            OutlinedButton(
                                onClick = onCompleteOobe,
                                enabled = !isProvisioning,
                                modifier = Modifier.weight(1f),
                                shape = RoundedCornerShape(8.dp)
                            ) {
                                Text(if (isProvisioning) "Setting up…" else "Finalize Band OOBE", maxLines = 1)
                            }
                            Button(
                                onClick = onContinue,
                                modifier = Modifier.weight(1f),
                                shape = RoundedCornerShape(8.dp)
                            ) {
                                Text("Continue")
                            }
                        }
                    }
                }
            }

            if (discoveredDevices.isEmpty()) {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .weight(1f),
                    contentAlignment = Alignment.Center
                ) {
                    Column(
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(14.dp)
                    ) {
                        // Searching magnifying glass icon
                        Box(
                            modifier = Modifier
                                .size(72.dp)
                                .clip(CircleShape)
                                .background(EnvoySurfaceElevated),
                            contentAlignment = Alignment.Center
                        ) {
                            if (isScanning) {
                                CircularProgressIndicator(
                                    modifier = Modifier.size(36.dp),
                                    strokeWidth = 3.dp,
                                    color = EnvoyPrimaryLight
                                )
                            } else {
                                Icon(
                                    imageVector = FluentIcons.Bluetooth,
                                    contentDescription = null,
                                    tint = EnvoyPrimaryLight,
                                    modifier = Modifier.size(32.dp)
                                )
                            }
                        }
                        Text(
                            text = if (isScanning) "Searching for nearby devices…" else "No matching devices found yet.",
                            style = MaterialTheme.typography.bodyMedium,
                            color = EnvoyTextPrimary,
                            textAlign = TextAlign.Center
                        )
                        Text(
                            text = "Swipe on your Band and select \"Pair now\" to begin pairing.",
                            style = MaterialTheme.typography.bodySmall,
                            color = EnvoyTextSecondary,
                            textAlign = TextAlign.Center
                        )
                    }
                }
            } else {
                LazyColumn(
                    modifier = Modifier
                        .fillMaxWidth()
                        .weight(1f),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    items(discoveredDevices, key = { it.address }) { item ->
                        FluentCard(
                            modifier = Modifier.fillMaxWidth(),
                            shape = RoundedCornerShape(10.dp),
                            onClick = { onSelectDevice(item) }
                        ) {
                            Row(
                                modifier = Modifier.fillMaxWidth().padding(14.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.SpaceBetween
                            ) {
                                Column(modifier = Modifier.weight(1f).padding(end = 8.dp)) {
                                    Row(
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                                    ) {
                                        Text(
                                            text = item.name,
                                            style = MaterialTheme.typography.titleSmall,
                                            fontWeight = FontWeight.SemiBold,
                                            color = EnvoyTextPrimary,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis
                                        )
                                        if (item.isLikelyBand) {
                                            FluentStatusBadge("Band", EnvoyPrimaryLight)
                                        }
                                    }
                                    Text(
                                        text = item.address,
                                        style = MaterialTheme.typography.bodySmall,
                                        fontFamily = FontFamily.Monospace,
                                        color = EnvoyTextSecondary
                                    )
                                    val sub = when {
                                        item.isBonded -> "Paired in Android Settings"
                                        item.rssi != 0 -> "Signal: ${item.rssi} dBm"
                                        else -> "Available"
                                    }
                                    Text(sub, style = MaterialTheme.typography.labelSmall, color = EnvoyTextMuted)
                                }
                                Button(
                                    onClick = { onSelectDevice(item) },
                                    enabled = !isConnecting,
                                    shape = RoundedCornerShape(8.dp),
                                    contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp)
                                ) {
                                    if (isConnecting && connectingAddress == item.address) {
                                        CircularProgressIndicator(modifier = Modifier.size(14.dp), strokeWidth = 2.dp, color = Color.White)
                                    } else {
                                        Text("Pair")
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }

        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            if (discoveredDevices.isNotEmpty()) {
                Text(
                    text = "Swipe on your Band and select \"Pair now\" to begin pairing.",
                    style = MaterialTheme.typography.labelSmall,
                    color = EnvoyTextMuted,
                    textAlign = TextAlign.Center,
                    modifier = Modifier.fillMaxWidth()
                )
            }
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                OutlinedButton(
                    onClick = onCancel,
                    modifier = Modifier.weight(1f).height(48.dp),
                    shape = RoundedCornerShape(10.dp)
                ) {
                    Text("Cancel")
                }
                Button(
                    onClick = onRefresh,
                    modifier = Modifier.weight(1f).height(48.dp),
                    shape = RoundedCornerShape(10.dp)
                ) {
                    Text("Refresh")
                }
            }
        }
    }
}

@Composable
private fun NameBandStep(
    bandName: String,
    onNameChange: (String) -> Unit,
    isConnected: Boolean,
    onBack: () -> Unit,
    onSkip: () -> Unit,
    onSaveAndContinue: () -> Unit
) {
    Column(
        modifier = Modifier
            .fillMaxSize()
            .padding(24.dp),
        verticalArrangement = Arrangement.SpaceBetween
    ) {
        Column(verticalArrangement = Arrangement.spacedBy(14.dp)) {
            Text(
                text = "Name your Band",
                style = MaterialTheme.typography.headlineMedium,
                fontWeight = FontWeight.Light,
                color = EnvoyTextPrimary
            )
            Text(
                text = "Give your Band a personal name (up to 16 characters). You can also rename it anytime in Settings or the Appearance tab.",
                style = MaterialTheme.typography.bodyMedium,
                color = EnvoyTextSecondary
            )

            OutlinedTextField(
                value = bandName,
                onValueChange = onNameChange,
                label = { Text("Band name (up to 16 chars)") },
                singleLine = true,
                modifier = Modifier.fillMaxWidth()
            )

            if (!isConnected) {
                Text(
                    text = "Not currently connected — your name will be saved on this phone and synced automatically when you connect.",
                    style = MaterialTheme.typography.labelSmall,
                    color = EnvoyTextMuted
                )
            }
        }

        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                OutlinedButton(
                    onClick = onBack,
                    modifier = Modifier.weight(1f).height(48.dp),
                    shape = RoundedCornerShape(10.dp)
                ) { Text("Back") }
                Button(
                    onClick = onSaveAndContinue,
                    modifier = Modifier.weight(1f).height(48.dp),
                    shape = RoundedCornerShape(10.dp)
                ) { Text("Save & continue") }
            }
            TextButton(
                onClick = onSkip,
                modifier = Modifier.fillMaxWidth()
            ) {
                Text("Skip for now", color = EnvoyTextSecondary)
            }
        }
    }
}

@Composable
private fun AppearanceSetupStep(
    viewModel: BandViewModel,
    bandClass: BandClass,
    isConnected: Boolean,
    onBack: () -> Unit,
    onSkip: () -> Unit,
    onApplyAndFinish: (BandThemePreset, android.graphics.Bitmap) -> Unit
) {
    val context = LocalContext.current
    val coroutineScope = rememberCoroutineScope()
    val wallpaperBitmap by viewModel.wallpaperBitmap.collectAsState()
    val showCropDialog by viewModel.showCropDialog.collectAsState()
    val pendingCropBitmap by viewModel.pendingCropBitmap.collectAsState()

    val themes = remember(bandClass) {
        if (bandClass == BandClass.CARGO) OfficialBand1ClassicThemes else OfficialBand2NeonThemes
    }
    var selectedTheme by remember(bandClass) { mutableStateOf(themes.first()) }
    var selectedWallpaperIndex by rememberSaveable { mutableIntStateOf(0) }
    var useCustomPhoto by rememberSaveable { mutableStateOf(false) }

    val photoPickerLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.PickVisualMedia()
    ) { uri: Uri? ->
        uri?.let { pickedUri ->
            coroutineScope.launch {
                try {
                    val source = withContext(Dispatchers.IO) {
                        BandMeTile.loadSafeScaledBitmap(context, pickedUri)
                    }
                    useCustomPhoto = true
                    viewModel.prepareCrop(source)
                } catch (e: Exception) {
                    viewModel.log("Error loading picked image: ${e.message}")
                }
            }
        }
    }

    if (showCropDialog && pendingCropBitmap != null) {
        MeTileCropDialog(
            sourceBitmap = pendingCropBitmap!!,
            bandClass = bandClass,
            onCropApplied = { cropped ->
                useCustomPhoto = true
                viewModel.applyCrop(cropped)
            },
            onDismiss = { viewModel.cancelCrop() }
        )
    }

    val activeWallpaperBitmap = remember(useCustomPhoto, wallpaperBitmap, selectedWallpaperIndex, bandClass) {
        if (useCustomPhoto && wallpaperBitmap != null) {
            wallpaperBitmap!!
        } else {
            val raw = BandMeTile.createSampleWallpaper(context, selectedWallpaperIndex)
            BandMeTile.centerCropToWallpaper(raw, bandClass.meTileWidth, bandClass.meTileHeight)
        }
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .padding(24.dp),
        verticalArrangement = Arrangement.SpaceBetween
    ) {
        Column(
            modifier = Modifier
                .weight(1f)
                .verticalScroll(rememberScrollState()),
            verticalArrangement = Arrangement.spacedBy(14.dp)
        ) {
            Text(
                text = "Personalize your Band",
                style = MaterialTheme.typography.headlineMedium,
                fontWeight = FontWeight.Light,
                color = EnvoyTextPrimary
            )
            Text(
                text = "Pick an accent color and Me Tile wallpaper, or choose your own photo.",
                style = MaterialTheme.typography.bodyMedium,
                color = EnvoyTextSecondary
            )

            // Preview bezel
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(10.dp))
                    .background(Color(0xFF13151A))
                    .border(1.dp, Color(0xFF343A46), RoundedCornerShape(10.dp))
                    .padding(6.dp)
            ) {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .aspectRatio(if (bandClass == BandClass.CARGO) 310f / 102f else 310f / 128f)
                        .clip(RoundedCornerShape(3.dp))
                ) {
                    Image(
                        bitmap = activeWallpaperBitmap.asImageBitmap(),
                        contentDescription = "Wallpaper preview",
                        modifier = Modifier.fillMaxSize(),
                        contentScale = ContentScale.FillBounds
                    )
                    Box(
                        modifier = Modifier
                            .fillMaxHeight()
                            .width(6.dp)
                            .background(selectedTheme.highlightColor)
                    )
                }
            }

            Text("Accent color (${selectedTheme.name})", style = MaterialTheme.typography.titleSmall, color = EnvoyTextPrimary)
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                themes.forEach { preset ->
                    val active = preset.name == selectedTheme.name
                    Box(
                        modifier = Modifier
                            .size(38.dp)
                            .clip(CircleShape)
                            .background(preset.highlightColor)
                            .border(
                                width = if (active) 3.dp else 1.dp,
                                color = if (active) Color.White else Color.White.copy(alpha = 0.25f),
                                shape = CircleShape
                            )
                            .clickable { selectedTheme = preset }
                    )
                }
            }

            Text("Wallpaper", style = MaterialTheme.typography.titleSmall, color = EnvoyTextPrimary)
            val presetNames = listOf("Soft Waves", "City Lights", "Neon Shapes", "Cozy Cat")
            val presetResIds = listOf(
                R.drawable.wallpaper_preset_1,
                R.drawable.wallpaper_preset_2,
                R.drawable.wallpaper_preset_3,
                R.drawable.wallpaper_preset_4
            )
            LazyRow(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                modifier = Modifier.fillMaxWidth()
            ) {
                items(4) { index ->
                    val active = !useCustomPhoto && selectedWallpaperIndex == index
                    Surface(
                        shape = RoundedCornerShape(8.dp),
                        color = EnvoySurfaceElevated,
                        border = BorderStroke(
                            width = if (active) 2.dp else 1.dp,
                            color = if (active) EnvoyPrimaryLight else FluentStrokeSubtle
                        ),
                        modifier = Modifier
                            .width(112.dp)
                            .clickable {
                                useCustomPhoto = false
                                selectedWallpaperIndex = index
                            }
                    ) {
                        Column(
                            modifier = Modifier.padding(6.dp),
                            horizontalAlignment = Alignment.CenterHorizontally
                        ) {
                            Image(
                                painter = painterResource(id = presetResIds[index]),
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
                                color = if (active) EnvoyPrimaryLight else EnvoyTextPrimary,
                                maxLines = 1
                            )
                        }
                    }
                }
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
                    modifier = Modifier.weight(1f),
                    shape = RoundedCornerShape(8.dp)
                ) {
                    Icon(FluentIcons.AddPhotoAlternate, contentDescription = null, modifier = Modifier.size(16.dp))
                    Spacer(modifier = Modifier.width(6.dp))
                    Text("Choose photo", maxLines = 1)
                }
                if (useCustomPhoto && pendingCropBitmap != null) {
                    OutlinedButton(
                        onClick = { pendingCropBitmap?.let { viewModel.prepareCrop(it) } },
                        shape = RoundedCornerShape(8.dp)
                    ) {
                        Icon(FluentIcons.Crop, contentDescription = null, modifier = Modifier.size(16.dp))
                        Spacer(modifier = Modifier.width(4.dp))
                        Text("Adjust crop", maxLines = 1)
                    }
                }
            }
        }

        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                OutlinedButton(
                    onClick = onBack,
                    modifier = Modifier.weight(1f).height(48.dp),
                    shape = RoundedCornerShape(10.dp)
                ) { Text("Back") }
                Button(
                    onClick = { onApplyAndFinish(selectedTheme, activeWallpaperBitmap) },
                    modifier = Modifier.weight(1f).height(48.dp),
                    shape = RoundedCornerShape(10.dp)
                ) {
                    Text(if (isConnected) "Apply & finish" else "Finish")
                }
            }
            TextButton(
                onClick = onSkip,
                modifier = Modifier.fillMaxWidth()
            ) {
                Text("Skip & finish", color = EnvoyTextSecondary)
            }
        }
    }
}
