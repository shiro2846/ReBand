@file:Suppress("FunctionName")

package com.shiro.reband

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.shiro.reband.ui.theme.*
import java.text.SimpleDateFormat
import java.time.Instant
import java.time.ZoneId
import java.util.Date
import java.util.Locale
import kotlin.math.abs

enum class HealthSensorTool {
    SkinTemp,
    StressGsr,
    UvAdvisor,
    Barometer
}

private fun formatShortTime(ts: Long): String =
    SimpleDateFormat("MMM d, HH:mm", Locale.US).format(Date(ts))

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun HealthSensorToolDialog(
    tool: HealthSensorTool,
    viewModel: BandViewModel,
    onOpenCalmCheckIn: () -> Unit,
    onDismiss: () -> Unit
) {
    val isConnected by viewModel.isConnected.collectAsState()
    val userSettings by viewModel.userSettings.collectAsState()
    val activeSample by viewModel.activeQuickSampleSensor.collectAsState()
    val sampleStatus by viewModel.quickSampleStatus.collectAsState()

    val skinTempReading by viewModel.skinTempReading.collectAsState()
    val lastRecordedSkinTemp by viewModel.lastRecordedSkinTemp.collectAsState()
    val recentSkinTemps by viewModel.recentSkinTemps.collectAsState()

    val gsrReading by viewModel.gsrReading.collectAsState()
    val hrReading by viewModel.hrReading.collectAsState()
    val stressSnapshots by viewModel.stressSnapshots.collectAsState()

    val uvReading by viewModel.uvReading.collectAsState()
    val uvPrefs by viewModel.uvToolPrefs.collectAsState()
    val uvChecks by viewModel.uvChecks.collectAsState()

    val barometerReading by viewModel.barometerReading.collectAsState()
    val service = viewModel.getBleService()
    val barometerSamples = service?.pressureHistory?.collectAsState()?.value.orEmpty()
    val alerts = service?.pressureAlerts?.collectAsState()?.value == true
    val sessionAddress = viewModel.currentDeviceAddress.collectAsState().value
    var liveSince by remember(sessionAddress, isConnected) { mutableLongStateOf(0L) }
    var now by remember { mutableLongStateOf(System.currentTimeMillis()) }
    var interval by remember { mutableIntStateOf(120) }
    var appliedAgo by remember { mutableIntStateOf(0) }
    LaunchedEffect(tool) {
        if (activeSample == null) viewModel.quickSampleStatus.value = null
        while (tool == HealthSensorTool.UvAdvisor || tool == HealthSensorTool.Barometer) {
            now = System.currentTimeMillis()
            kotlinx.coroutines.delay(1000)
        }
    }
    DisposableEffect(liveSince, sessionAddress) {
        val owned = liveSince > 0 && BandSensor.Barometer !in viewModel.activeSubscriptions.value
        if (owned) viewModel.toggleSubscription(BandSensor.Barometer, true)
        onDispose {
            if (owned && viewModel.currentDeviceAddress.value == sessionAddress) viewModel.toggleSubscription(BandSensor.Barometer, false)
        }
    }
    val altimeterRefHpa by viewModel.altimeterRefHpa.collectAsState()

    val title = when (tool) {
        HealthSensorTool.SkinTemp -> "Personal baseline & recovery"
        HealthSensorTool.StressGsr -> "Stress & Skin Response"
        HealthSensorTool.UvAdvisor -> "Sun-safety calculator"
        HealthSensorTool.Barometer -> "Barometer & Altimeter"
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
                            title,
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
                    colors = TopAppBarDefaults.topAppBarColors(
                        containerColor = EnvoySurface,
                        titleContentColor = EnvoyTextPrimary
                    )
                )
            }
        ) { padding ->
            LazyColumn(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(padding),
                contentPadding = PaddingValues(16.dp),
                verticalArrangement = Arrangement.spacedBy(14.dp)
            ) {
                if (activeSample != null) {
                    item {
                        LinearProgressIndicator(modifier = Modifier.fillMaxWidth(), color = EnvoyPrimary)
                    }
                }
                if (!sampleStatus.isNullOrBlank()) {
                    item {
                        FluentCard(modifier = Modifier.fillMaxWidth(), shape = RoundedCornerShape(10.dp)) {
                            Row(
                                modifier = Modifier.padding(12.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Icon(Icons.Default.Info, null, tint = EnvoyPrimaryLight, modifier = Modifier.size(18.dp))
                                Spacer(Modifier.width(8.dp))
                                Text(sampleStatus!!, style = MaterialTheme.typography.bodySmall, color = EnvoyTextPrimary)
                            }
                        }
                    }
                }

                when (tool) {
                    HealthSensorTool.SkinTemp -> {
                        val liveC = skinTempReading?.tempCelsius?.toDouble()?.takeIf { it in 20.0..45.0 }
                        val savedC = lastRecordedSkinTemp?.takeIf { it.tempCelsius in 20f..45f }?.tempCelsius?.toDouble()
                        val effectiveC = liveC ?: savedC
                        val baseline = BandHealthEngine.computeSkinTempBaseline(effectiveC, recentSkinTemps.drop(1))

                        item {
                            FluentCard(modifier = Modifier.fillMaxWidth(), shape = RoundedCornerShape(12.dp)) {
                                Column(
                                    modifier = Modifier.padding(16.dp),
                                    verticalArrangement = Arrangement.spacedBy(8.dp)
                                ) {
                                    Text("Latest wrist temperature", style = MaterialTheme.typography.labelMedium, color = EnvoyTextSecondary)
                                    Text(
                                        effectiveC?.let { BandUnitFormatter.formatTemperature(it, userSettings.tempMetric) } ?: "—",
                                        style = MaterialTheme.typography.displaySmall,
                                        fontWeight = FontWeight.Light,
                                        color = EnvoyTextPrimary
                                    )
                                    if (baseline != null) {
                                        Text(
                                            BandHealthEngine.formatTempDelta(baseline.deltaCelsius, userSettings.tempMetric),
                                            style = MaterialTheme.typography.bodyMedium,
                                            fontWeight = FontWeight.SemiBold,
                                            color = if (abs(baseline.deltaCelsius) >= 1.0) EnvoyWarning else EnvoyConnected
                                        )
                                        Text(
                                            BandHealthEngine.describeSkinTempDeviation(baseline.deltaCelsius),
                                            style = MaterialTheme.typography.bodySmall,
                                            color = EnvoyTextSecondary
                                        )
                                        Text(
                                            "Personal baseline: ${BandUnitFormatter.formatTemperature(baseline.baselineCelsius, userSettings.tempMetric)} (${baseline.sampleCount} prior days)",
                                            style = MaterialTheme.typography.labelSmall,
                                            color = EnvoyTextMuted
                                        )
                                    } else {
                                        Text(
                                            "Take a reading at a similar time each day. Your baseline uses at least two prior days in the past week.",
                                            style = MaterialTheme.typography.bodySmall,
                                            color = EnvoyTextSecondary
                                        )
                                    }
                                    Spacer(Modifier.height(4.dp))
                                    Button(
                                        onClick = { viewModel.startQuickSensorSample(BandSensor.SkinTemperature, 15) },
                                        enabled = isConnected && activeSample == null,
                                        modifier = Modifier.fillMaxWidth()
                                    ) {
                                        Icon(Icons.Default.Thermostat, null, modifier = Modifier.size(16.dp))
                                        Spacer(Modifier.width(6.dp))
                                        Text(if (activeSample == BandSensor.SkinTemperature) "Sampling (15s)…" else "Sample Skin Temp (15s Auto-Stop)")
                                    }
                                }
                            }
                        }

                        item {
                            Text("Recovery trend · daily averages", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.Bold, color = EnvoyPrimaryLight)
                        }
                        if (recentSkinTemps.size >= 2 && baseline != null) {
                            item { TemperatureTrend(recentSkinTemps, baseline.baselineCelsius) }
                        }
                        if (recentSkinTemps.isEmpty()) {
                            item {
                                Text("No skin temperature history recorded yet.", style = MaterialTheme.typography.bodySmall, color = EnvoyTextSecondary)
                            }
                        } else {
                            items(recentSkinTemps) { rec ->
                                FluentCard(modifier = Modifier.fillMaxWidth(), shape = RoundedCornerShape(10.dp)) {
                                    Row(
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .padding(horizontal = 14.dp, vertical = 10.dp),
                                        horizontalArrangement = Arrangement.SpaceBetween,
                                        verticalAlignment = Alignment.CenterVertically
                                    ) {
                                        Column(Modifier.weight(1f)) {
                                            Text(formatShortTime(rec.timestamp).substringBefore(","), color = EnvoyTextPrimary)
                                            if (baseline != null) Text(
                                                BandHealthEngine.formatTempDelta(rec.tempCelsius - baseline.baselineCelsius, userSettings.tempMetric),
                                                style = MaterialTheme.typography.bodySmall, color = EnvoyTextSecondary)
                                        }
                                        Text(
                                            BandUnitFormatter.formatTemperature(rec.tempCelsius.toDouble(), userSettings.tempMetric),
                                            style = MaterialTheme.typography.bodyMedium,
                                            fontWeight = FontWeight.SemiBold,
                                            color = EnvoyTextPrimary
                                        )
                                    }
                                }
                            }
                        }
                    }

                    HealthSensorTool.StressGsr -> {
                        val liveGsr = gsrReading?.resistance?.takeIf { it > 0 && activeSample == BandSensor.Gsr }
                        val liveHr = hrReading?.takeIf { it.quality == 0 }?.bpm?.takeIf { it > 0 }
                        val latestSnap = stressSnapshots.firstOrNull()
                        val displayScore = liveGsr?.let { BandHealthEngine.computeStressSnapshot(it, liveHr) }
                            ?: latestSnap?.let { it.stressScore to it.label }

                        item {
                            FluentCard(modifier = Modifier.fillMaxWidth(), shape = RoundedCornerShape(12.dp)) {
                                Column(
                                    modifier = Modifier.padding(16.dp),
                                    verticalArrangement = Arrangement.spacedBy(8.dp)
                                ) {
                                    Text("Stress snapshot", style = MaterialTheme.typography.labelMedium, color = EnvoyTextSecondary)
                                    Row(
                                        verticalAlignment = Alignment.Bottom,
                                        horizontalArrangement = Arrangement.spacedBy(10.dp)
                                    ) {
                                        Text(
                                            displayScore?.second ?: "No check yet",
                                            style = MaterialTheme.typography.headlineMedium,
                                            fontWeight = FontWeight.SemiBold,
                                            color = when (displayScore?.second) {
                                                "Calm" -> EnvoyConnected
                                                "Balanced" -> EnvoyPrimaryLight
                                                "Elevated", "High" -> EnvoyWarning
                                                else -> EnvoyTextPrimary
                                            }
                                        )
                                        displayScore?.let { (score, _) ->
                                            Text(
                                                "$score / 100",
                                                style = MaterialTheme.typography.titleMedium,
                                                color = EnvoyTextSecondary,
                                                modifier = Modifier.padding(bottom = 3.dp)
                                            )
                                        }
                                    }
                                    Text(
                                        "A 15-second estimate from skin response and available heart rate. Movement and sweat can affect this score. Higher means more arousal.",
                                        style = MaterialTheme.typography.bodySmall,
                                        color = EnvoyTextSecondary
                                    )
                                    Spacer(Modifier.height(4.dp))
                                    Button(
                                        onClick = { viewModel.startQuickSensorSample(BandSensor.Gsr, 15) },
                                        enabled = isConnected && activeSample == null,
                                        modifier = Modifier.fillMaxWidth()
                                    ) {
                                        Icon(Icons.Default.Bolt, null, modifier = Modifier.size(16.dp))
                                        Spacer(Modifier.width(6.dp))
                                        Text(if (activeSample == BandSensor.Gsr) "Checking Stress (15s)…" else "Run 15s Stress Check")
                                    }
                                    OutlinedButton(
                                        onClick = {
                                            onDismiss()
                                            onOpenCalmCheckIn()
                                        },
                                        enabled = isConnected && activeSample == null,
                                        modifier = Modifier.fillMaxWidth()
                                    ) {
                                        Icon(Icons.Default.SelfImprovement, null, modifier = Modifier.size(16.dp))
                                        Spacer(Modifier.width(6.dp))
                                        Text("Compare calm scores · 1 min")
                                    }
                                }
                            }
                        }

                        item {
                            Text("Stress History", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.Bold, color = EnvoyPrimaryLight)
                        }
                        if (stressSnapshots.isEmpty()) {
                            item {
                                Text("No stress checks logged yet.", style = MaterialTheme.typography.bodySmall, color = EnvoyTextSecondary)
                            }
                        } else {
                            items(stressSnapshots.take(12)) { snap ->
                                FluentCard(modifier = Modifier.fillMaxWidth(), shape = RoundedCornerShape(10.dp)) {
                                    Row(
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .padding(horizontal = 14.dp, vertical = 10.dp),
                                        horizontalArrangement = Arrangement.SpaceBetween,
                                        verticalAlignment = Alignment.CenterVertically
                                    ) {
                                        Column {
                                            Text(
                                                "${snap.label} (${snap.stressScore}/100)",
                                                style = MaterialTheme.typography.bodyMedium,
                                                fontWeight = FontWeight.SemiBold,
                                                color = EnvoyTextPrimary
                                            )
                                            Text(
                                                buildString {
                                                    append(formatShortTime(snap.timestamp))
                                                    append(" · ${snap.gsrKohm} kΩ")
                                                    snap.hrBpm?.let { append(" · $it bpm") }
                                                },
                                                style = MaterialTheme.typography.labelSmall,
                                                color = EnvoyTextSecondary
                                            )
                                        }
                                    }
                                }
                            }
                        }
                    }

                    HealthSensorTool.UvAdvisor -> {
                        val liveUv = uvReading?.takeIf { activeSample == BandSensor.UV && now - it.timestamp in 0..10_000L }
                        val effectiveUv = liveUv?.indexLevel ?: uvChecks.firstOrNull()?.uvLevel
                        val effectiveUvName = liveUv?.levelName ?: uvChecks.firstOrNull()?.levelName
                        val uvGuidance = BandHealthEngine.describeUvExposure(effectiveUv)
                        val remainingMs = uvPrefs.sunscreenTimerEndsAtMs - now
                        val timerActive = remainingMs > 0
                        val remainingMins = (remainingMs + 59_999) / 60_000
                        val reapplyMins = BandHealthEngine.reapplyInMinutes(appliedAgo, interval)

                        item {
                            FluentCard(modifier = Modifier.fillMaxWidth(), shape = RoundedCornerShape(12.dp)) {
                                Column(
                                    modifier = Modifier.padding(16.dp),
                                    verticalArrangement = Arrangement.spacedBy(10.dp)
                                ) {
                                    Text(if (liveUv != null) "Live UV" else uvChecks.firstOrNull()?.let { "Last UV check · ${formatShortTime(it.timestamp)}" } ?: "UV exposure", style = MaterialTheme.typography.labelMedium, color = EnvoyTextSecondary)
                                    Text(
                                        effectiveUvName ?: "Not sampled yet",
                                        style = MaterialTheme.typography.headlineMedium,
                                        fontWeight = FontWeight.SemiBold,
                                        color = EnvoyTextPrimary
                                    )
                                    Text(
                                        uvGuidance.advice,
                                        style = MaterialTheme.typography.bodySmall, color = EnvoyPrimaryLight
                                    )
                                    Text("Reapply at least every two hours and sooner after swimming or sweating. Follow the label. UV readings cannot determine a safe time in the sun.",
                                        style = MaterialTheme.typography.bodySmall, color = EnvoyTextSecondary)
                                    if (!timerActive) {
                                        Text("Reminder interval · $interval min")
                                        Slider(value = interval.toFloat(), onValueChange = { interval = it.toInt() },
                                            valueRange = 15f..120f, steps = 6)
                                        Text("Applied $appliedAgo min ago")
                                        Slider(value = appliedAgo.toFloat(), onValueChange = { appliedAgo = it.toInt() },
                                            valueRange = 0f..120f, steps = 23)
                                        Text(if (reapplyMins == 0) "Reapply now" else
                                            "Next application around " + SimpleDateFormat("HH:mm", Locale.getDefault()).format(Date(now + reapplyMins * 60_000L)))
                                    }
                                    Text("Your Band buzzes if connected. Android may delay reminders.",
                                        style = MaterialTheme.typography.bodySmall, color = EnvoyTextSecondary)
                                    Button(
                                        onClick = { viewModel.startQuickSensorSample(BandSensor.UV, 10) },
                                        enabled = isConnected && activeSample == null,
                                        modifier = Modifier.fillMaxWidth()
                                    ) {
                                        Icon(Icons.Default.WbSunny, null, modifier = Modifier.size(16.dp))
                                        Spacer(Modifier.width(6.dp))
                                        Text(if (activeSample == BandSensor.UV) "Sampling UV (10s)…" else "Sample UV Sensor (10s)")
                                    }

                                    if (timerActive) {
                                        OutlinedButton(
                                            onClick = { viewModel.cancelSunscreenTimer() },
                                            modifier = Modifier.fillMaxWidth()
                                        ) {
                                            Icon(Icons.Default.TimerOff, null, modifier = Modifier.size(16.dp))
                                            Spacer(Modifier.width(6.dp))
                                            Text("Cancel Reapply Timer ($remainingMins min left)")
                                        }
                                    } else {
                                        OutlinedButton(
                                            onClick = { viewModel.startSunscreenTimer(reapplyMins) },
                                            enabled = reapplyMins > 0 && isConnected,
                                            modifier = Modifier.fillMaxWidth()
                                        ) {
                                            Icon(Icons.Default.Alarm, null, modifier = Modifier.size(16.dp))
                                            Spacer(Modifier.width(6.dp))
                                            Text(if (reapplyMins == 0) "Reapplication due" else "Buzz Band in $reapplyMins min")
                                        }
                                    }
                                }
                            }
                        }

                        if (uvChecks.isNotEmpty()) {
                            item {
                                Text("Recent UV Checks", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.Bold, color = EnvoyPrimaryLight)
                            }
                            items(uvChecks.take(10)) { check ->
                                FluentCard(modifier = Modifier.fillMaxWidth(), shape = RoundedCornerShape(10.dp)) {
                                    Row(
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .padding(horizontal = 14.dp, vertical = 10.dp),
                                        horizontalArrangement = Arrangement.SpaceBetween
                                    ) {
                                        Text(formatShortTime(check.timestamp), style = MaterialTheme.typography.bodySmall, color = EnvoyTextSecondary)
                                        Text(check.levelName, style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.SemiBold, color = EnvoyTextPrimary)
                                    }
                                }
                            }
                        }
                    }

                    HealthSensorTool.Barometer -> {
                        val liveHpa = barometerReading?.takeIf {
                            liveSince > 0 && it.timestamp >= liveSince && now - it.timestamp <= 10_000
                        }?.airPressureHpa?.takeIf { it in 300.0..1150.0 }
                        val latestHpa = liveHpa ?: barometerSamples.firstOrNull()?.pressureHpa
                        val trendSamples = buildList {
                            if (liveHpa != null) barometerReading?.let { add(it.timestamp to liveHpa) }
                            barometerSamples.forEach { add(it.timestamp to it.pressureHpa) }
                        }
                        val trend = BandHealthEngine.analyzeBarometerTrend(trendSamples)
                        val relMeters = if (liveHpa != null && altimeterRefHpa != null) {
                            BandHealthEngine.computeRelativeAltitudeMeters(liveHpa, altimeterRefHpa!!)
                        } else null

                        item {
                            FluentCard(modifier = Modifier.fillMaxWidth(), shape = RoundedCornerShape(12.dp)) {
                                Column(
                                    modifier = Modifier.padding(16.dp),
                                    verticalArrangement = Arrangement.spacedBy(8.dp)
                                ) {
                                    Text(if (liveHpa != null) "Live pressure" else barometerSamples.firstOrNull()?.let { "Last check · ${formatShortTime(it.timestamp)}" } ?: "Barometric pressure", style = MaterialTheme.typography.labelMedium, color = EnvoyTextSecondary)
                                    Text(
                                        latestHpa?.let { String.format(Locale.US, "%.1f hPa", it) } ?: "—",
                                        style = MaterialTheme.typography.displaySmall,
                                        fontWeight = FontWeight.Light,
                                        color = EnvoyTextPrimary
                                    )
                                    if (trend != null) {
                                        val sign = if (trend.deltaHpa >= 0) "+" else ""
                                        Text(
                                            "${trend.label} ($sign%.1f hPa)".format(Locale.US, trend.deltaHpa),
                                            style = MaterialTheme.typography.bodyMedium,
                                            fontWeight = FontWeight.SemiBold,
                                            color = if (trend.deltaHpa <= -2.5) EnvoyWarning else EnvoyConnected
                                        )
                                        Text(trend.advice, style = MaterialTheme.typography.bodySmall, color = EnvoyTextSecondary)
                                    } else {
                                        Text(
                                            "Enable pressure checks to build a three-hour history.",
                                            style = MaterialTheme.typography.bodySmall,
                                            color = EnvoyTextSecondary
                                        )
                                    }
                                    Spacer(Modifier.height(4.dp))
                                    Row(verticalAlignment = Alignment.CenterVertically) {
                                        Text("Pressure drop alerts", modifier = Modifier.weight(1f))
                                        Switch(checked = alerts, enabled = isConnected && service != null,
                                            onCheckedChange = { service?.setPressureAlerts(it) })
                                    }
                                    Text("For tracking possible migraine triggers. While connected, the app checks about every 15 minutes and buzzes for a drop of 3 hPa or more within 3 hours. Elevation changes can also trigger alerts. This cannot predict migraines.",
                                        style = MaterialTheme.typography.bodySmall, color = EnvoyTextSecondary)
                                }
                            }
                        }

                        item {
                            FluentCard(modifier = Modifier.fillMaxWidth(), shape = RoundedCornerShape(12.dp)) {
                                Column(
                                    modifier = Modifier.padding(16.dp),
                                    verticalArrangement = Arrangement.spacedBy(8.dp)
                                ) {
                                    Text("Relative Altimeter", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold, color = EnvoyTextPrimary)
                                    Button(
                                        onClick = { liveSince = if (liveSince == 0L) System.currentTimeMillis() else 0L },
                                        enabled = isConnected, modifier = Modifier.fillMaxWidth()
                                    ) { Text(if (liveSince > 0) "Stop live altimeter" else "Start live altimeter") }
                                    if (liveSince > 0 && liveHpa == null) Text("Waiting for a fresh pressure reading…")
                                    if (relMeters != null) {
                                        val sign = if (relMeters >= 0) "+" else "−"
                                        Text(
                                            "$sign${BandUnitFormatter.formatElevation(abs(relMeters), userSettings.distanceMetric)}",
                                            style = MaterialTheme.typography.headlineMedium,
                                            fontWeight = FontWeight.SemiBold,
                                            color = EnvoyPrimaryLight
                                        )
                                        Text(
                                            "Zeroed at %.1f hPa".format(Locale.US, altimeterRefHpa!!),
                                            style = MaterialTheme.typography.labelSmall,
                                            color = EnvoyTextSecondary
                                        )
                                    } else {
                                        Text(
                                            "Zero at your current floor or trailhead to measure live elevation change.",
                                            style = MaterialTheme.typography.bodySmall,
                                            color = EnvoyTextSecondary
                                        )
                                    }
                                    Row(
                                        modifier = Modifier.fillMaxWidth(),
                                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                                    ) {
                                        OutlinedButton(
                                            onClick = { viewModel.zeroAltimeterAtCurrentPressure() },
                                            enabled = liveHpa != null,
                                            modifier = Modifier.weight(1f)
                                        ) {
                                            Text("Zero Altitude Here")
                                        }
                                        if (altimeterRefHpa != null) {
                                            TextButton(onClick = { viewModel.clearAltimeterZero() }) {
                                                Text("Reset")
                                            }
                                        }
                                    }
                                }
                            }
                        }

                        if (barometerSamples.isNotEmpty()) {
                            item {
                                Text("Recent Pressure Samples", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.Bold, color = EnvoyPrimaryLight)
                            }
                            items(barometerSamples.take(10)) { sample ->
                                FluentCard(modifier = Modifier.fillMaxWidth(), shape = RoundedCornerShape(10.dp)) {
                                    Row(
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .padding(horizontal = 14.dp, vertical = 10.dp),
                                        horizontalArrangement = Arrangement.SpaceBetween
                                    ) {
                                        Text(formatShortTime(sample.timestamp), style = MaterialTheme.typography.bodySmall, color = EnvoyTextSecondary)
                                        Text(
                                            String.format(Locale.US, "%.1f hPa", sample.pressureHpa),
                                            style = MaterialTheme.typography.bodyMedium,
                                            fontWeight = FontWeight.SemiBold,
                                            color = EnvoyTextPrimary
                                        )
                                    }
                                }
                            }
                        }
                    }
                }

                item { Spacer(Modifier.height(24.dp)) }
            }
        }
    }
}

@Composable
private fun TemperatureTrend(days: List<SkinTempRecord>, baseline: Double) {
    val zone = ZoneId.systemDefault()
    val points = days.asReversed().map {
        Instant.ofEpochMilli(it.timestamp).atZone(zone).toLocalDate().toEpochDay() to
            (it.tempCelsius - baseline).toFloat()
    }
    val range = maxOf(0.5f, points.maxOf { abs(it.second) })
    val line = EnvoyPrimaryLight
    val center = EnvoyTextMuted
    FluentCard(modifier = Modifier.fillMaxWidth(), shape = RoundedCornerShape(12.dp)) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text("Daily wrist temperature", style = MaterialTheme.typography.titleSmall, color = EnvoyTextPrimary)
            Canvas(Modifier.fillMaxWidth().height(92.dp).padding(5.dp)) {
                drawLine(center, Offset(0f, size.height / 2), Offset(size.width, size.height / 2), 1.dp.toPx())
                val spacing = size.width / (points.last().first - points.first().first).coerceAtLeast(1).toFloat()
                var previous: Offset? = null
                for ((day, delta) in points) {
                    val point = Offset((day - points.first().first) * spacing, (1 - delta / range) * size.height / 2)
                    previous?.let { drawLine(line, it, point, 2.dp.toPx()) }
                    drawCircle(line, 4.dp.toPx(), point)
                    previous = point
                }
            }
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                Text(formatShortTime(days.last().timestamp).substringBefore(","), color = center)
                Text("Baseline", color = center)
                Text(formatShortTime(days.first().timestamp).substringBefore(","), color = center)
            }
            Text("Compare similar times of day. Fit, activity and room temperature can shift wrist readings.",
                style = MaterialTheme.typography.bodySmall, color = EnvoyTextSecondary)
        }
    }
}
