@file:Suppress("FunctionName")

package com.shiro.reband

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.patrykandpatrick.vico.compose.axis.vertical.rememberStartAxis
import com.patrykandpatrick.vico.compose.chart.Chart
import com.patrykandpatrick.vico.compose.chart.line.lineChart
import com.patrykandpatrick.vico.compose.m3.style.m3ChartStyle
import com.patrykandpatrick.vico.compose.style.ProvideChartStyle
import com.patrykandpatrick.vico.core.entry.entryModelOf
import com.shiro.reband.ui.theme.*
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.math.abs
import kotlin.math.roundToInt
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

// ═════════════════════════════════════════════════════════════════════════════
// 1. WEIGHT & BODY TRACKER CARD + LOG DIALOG
// ═════════════════════════════════════════════════════════════════════════════

@Composable
internal fun WeightTrackerCard(
    entriesDesc: List<WeightEntryEntity>,
    userSettings: BandUserSettings,
    onOpenLogDialog: () -> Unit
) {
    var selectedRange by rememberSaveable { mutableStateOf(WeightRange.ONE_MONTH) }
    val summary = remember(entriesDesc, userSettings.weightKg, userSettings.heightCm, userSettings.targetWeightKg) {
        BandHealthEngine.summarizeWeight(
            entriesDesc = entriesDesc,
            profileWeightKg = userSettings.weightKg,
            heightCm = userSettings.heightCm,
            targetWeightKg = userSettings.targetWeightKg
        )
    }
    val chartEntries = remember(entriesDesc, selectedRange) {
        BandHealthEngine.filterWeightEntries(entriesDesc, selectedRange)
    }

    FluentCard(shape = RoundedCornerShape(12.dp)) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column {
                    Text(
                        "Weight & body",
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.SemiBold,
                        color = EnvoyTextPrimary
                    )
                    Text(
                        text = if (entriesDesc.isEmpty()) "From Band profile · log to track trends"
                        else "${entriesDesc.size} logged check-in${if (entriesDesc.size == 1) "" else "s"}",
                        style = MaterialTheme.typography.labelSmall,
                        color = EnvoyTextMuted
                    )
                }
                Surface(
                    shape = RoundedCornerShape(8.dp),
                    color = EnvoyPrimary.copy(alpha = 0.16f),
                    modifier = Modifier
                        .clip(RoundedCornerShape(8.dp))
                        .clickable(onClick = onOpenLogDialog)
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(4.dp)
                    ) {
                        Icon(
                            Icons.Default.Add,
                            contentDescription = "Log weight",
                            tint = EnvoyPrimaryLight,
                            modifier = Modifier.size(14.dp)
                        )
                        Text(
                            "Log",
                            style = MaterialTheme.typography.labelSmall,
                            fontWeight = FontWeight.SemiBold,
                            color = EnvoyPrimaryLight
                        )
                    }
                }
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.Bottom
            ) {
                Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    Text(
                        text = BandHealthEngine.formatWeight(summary.currentKg, userSettings.weightMetric),
                        style = MaterialTheme.typography.headlineMedium,
                        fontWeight = FontWeight.SemiBold,
                        color = EnvoyTextPrimary
                    )
                    val deltaText = summary.deltaKg?.let {
                        "${BandHealthEngine.formatWeightDelta(it, userSettings.weightMetric)} since last"
                    } ?: summary.toGoalKg?.let { toGoal ->
                        if (abs(toGoal) < 0.1) "At target weight"
                        else "${BandHealthEngine.formatWeight(abs(toGoal), userSettings.weightMetric)} ${if (toGoal > 0) "above" else "below"} goal"
                    } ?: "Height ${userSettings.heightCm} cm"
                    Text(
                        text = deltaText,
                        style = MaterialTheme.typography.bodySmall,
                        color = EnvoyTextSecondary
                    )
                }

                FluentStatusBadge(
                    text = String.format(Locale.US, "BMI %.1f · %s", summary.bmi, summary.bmiCategory),
                    accent = when (summary.bmiCategory) {
                        "Healthy" -> EnvoyConnected
                        "Underweight", "Overweight" -> EnvoyWarning
                        else -> EnvoyHeartRate
                    }
                )
            }

            if (chartEntries.size >= 2) {
                Row(
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    WeightRange.entries.forEach { range ->
                        val active = selectedRange == range
                        Surface(
                            shape = RoundedCornerShape(8.dp),
                            color = if (active) EnvoyPrimary.copy(alpha = 0.22f) else MaterialTheme.colorScheme.surfaceVariant,
                            modifier = Modifier
                                .clip(RoundedCornerShape(8.dp))
                                .clickable { selectedRange = range }
                        ) {
                            Text(
                                text = range.label,
                                style = MaterialTheme.typography.labelSmall,
                                fontWeight = if (active) FontWeight.SemiBold else FontWeight.Normal,
                                color = if (active) EnvoyPrimaryLight else EnvoyTextSecondary,
                                modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp)
                            )
                        }
                    }
                }

                val values = remember(chartEntries, userSettings.weightMetric) {
                    chartEntries.map { entry ->
                        val v = if (userSettings.weightMetric) entry.weightKg
                        else entry.weightKg * BandHealthEngine.KG_TO_LBS
                        v.toFloat()
                    }
                }
                val model = remember(values) { entryModelOf(*values.toTypedArray()) }
                ProvideChartStyle(m3ChartStyle(entityColors = listOf(EnvoyPrimaryLight))) {
                    Chart(
                        chart = lineChart(),
                        model = model,
                        startAxis = rememberStartAxis(guideline = null),
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(120.dp)
                    )
                }
            }
        }
    }
}

@Composable
internal fun LogWeightDialog(
    entriesDesc: List<WeightEntryEntity>,
    userSettings: BandUserSettings,
    isConnected: Boolean,
    onDismiss: () -> Unit,
    onLogWeight: (weightKg: Double, note: String, syncToBand: Boolean) -> Unit,
    onDeleteEntry: (Long) -> Unit
) {
    val unitLabel = if (userSettings.weightMetric) "kg" else "lb"
    val initialDisplay = remember(userSettings.weightKg, userSettings.weightMetric) {
        val v = if (userSettings.weightMetric) userSettings.weightKg
        else userSettings.weightKg * BandHealthEngine.KG_TO_LBS
        String.format(Locale.US, "%.1f", v)
    }
    var weightText by remember { mutableStateOf(initialDisplay) }
    var noteText by remember { mutableStateOf("") }
    var syncToBand by remember { mutableStateOf(true) }
    val dateFormat = remember { SimpleDateFormat("MMM d, h:mm a", Locale.US) }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Log weight") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                OutlinedTextField(
                    value = weightText,
                    onValueChange = { weightText = it },
                    label = { Text("Weight ($unitLabel)") },
                    singleLine = true,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
                    modifier = Modifier.fillMaxWidth()
                )
                OutlinedTextField(
                    value = noteText,
                    onValueChange = { noteText = it.take(80) },
                    label = { Text("Note (optional)") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            "Sync to Band profile",
                            style = MaterialTheme.typography.bodyMedium,
                            color = EnvoyTextPrimary
                        )
                        Text(
                            if (isConnected) "Updates Band calorie calculations"
                            else "Saves locally until Band connects",
                            style = MaterialTheme.typography.labelSmall,
                            color = EnvoyTextMuted
                        )
                    }
                    Switch(checked = syncToBand, onCheckedChange = { syncToBand = it })
                }

                if (entriesDesc.isNotEmpty()) {
                    HorizontalDivider(color = FluentStrokeSubtle)
                    Text(
                        "Recent entries",
                        style = MaterialTheme.typography.labelMedium,
                        color = EnvoyTextSecondary
                    )
                    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        entriesDesc.take(4).forEach { entry ->
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(
                                        text = BandHealthEngine.formatWeight(entry.weightKg, userSettings.weightMetric),
                                        style = MaterialTheme.typography.bodyMedium,
                                        fontWeight = FontWeight.Medium,
                                        color = EnvoyTextPrimary
                                    )
                                    Text(
                                        text = buildString {
                                            append(dateFormat.format(Date(entry.timestamp)))
                                            if (entry.note.isNotBlank()) append(" · ${entry.note}")
                                        },
                                        style = MaterialTheme.typography.labelSmall,
                                        color = EnvoyTextMuted,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                }
                                IconButton(
                                    onClick = { onDeleteEntry(entry.id) },
                                    modifier = Modifier.size(32.dp)
                                ) {
                                    Icon(
                                        Icons.Default.Delete,
                                        contentDescription = "Delete entry",
                                        tint = EnvoyTextMuted,
                                        modifier = Modifier.size(16.dp)
                                    )
                                }
                            }
                        }
                    }
                }
            }
        },
        confirmButton = {
            TextButton(
                onClick = {
                    val parsed = weightText.trim().toDoubleOrNull()
                    if (parsed != null && parsed > 0.0) {
                        val kg = if (userSettings.weightMetric) parsed else parsed / BandHealthEngine.KG_TO_LBS
                        onLogWeight(kg, noteText, syncToBand)
                        onDismiss()
                    }
                }
            ) {
                Text("Save")
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text("Cancel") }
        }
    )
}

// ═════════════════════════════════════════════════════════════════════════════
// 2. HEALTH GOALS CARD + EDIT DIALOG
// ═════════════════════════════════════════════════════════════════════════════

@Composable
internal fun HealthGoalsCard(
    userSettings: BandUserSettings,
    todaySteps: Long?,
    todayCalories: Long?,
    lastSleepMinutes: Int,
    currentWeightKg: Double,
    onEditGoals: () -> Unit
) {
    FluentCard(shape = RoundedCornerShape(12.dp)) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column {
                    Text(
                        "Health goals",
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.SemiBold,
                        color = EnvoyTextPrimary
                    )
                    Text(
                        "Daily targets & body goal",
                        style = MaterialTheme.typography.labelSmall,
                        color = EnvoyTextMuted
                    )
                }
                Surface(
                    shape = RoundedCornerShape(8.dp),
                    color = MaterialTheme.colorScheme.surfaceVariant,
                    modifier = Modifier
                        .clip(RoundedCornerShape(8.dp))
                        .clickable(onClick = onEditGoals)
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(4.dp)
                    ) {
                        Icon(
                            Icons.Default.Edit,
                            contentDescription = "Edit goals",
                            tint = EnvoyTextSecondary,
                            modifier = Modifier.size(13.dp)
                        )
                        Text(
                            "Edit",
                            style = MaterialTheme.typography.labelSmall,
                            fontWeight = FontWeight.Medium,
                            color = EnvoyTextPrimary
                        )
                    }
                }
            }

            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                GoalMiniBar(
                    label = "Steps",
                    valueText = if (todaySteps != null) {
                        "%,d / %,d".format(Locale.US, todaySteps, userSettings.stepGoal)
                    } else {
                        "— / %,d".format(Locale.US, userSettings.stepGoal)
                    },
                    progress = ((todaySteps ?: 0L).toFloat() / userSettings.stepGoal.coerceAtLeast(1)).coerceIn(0f, 1f),
                    accent = EnvoySteps,
                    modifier = Modifier.weight(1f)
                )
                GoalMiniBar(
                    label = "Calories",
                    valueText = if (todayCalories != null) {
                        "%,d / %,d".format(Locale.US, todayCalories, userSettings.calorieGoal)
                    } else {
                        "— / %,d".format(Locale.US, userSettings.calorieGoal)
                    },
                    progress = ((todayCalories ?: 0L).toFloat() / userSettings.calorieGoal.coerceAtLeast(1)).coerceIn(0f, 1f),
                    accent = EnvoyCalories,
                    modifier = Modifier.weight(1f)
                )
            }

            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                val sleepGoalHrs = userSettings.sleepGoalMinutes / 60.0
                val sleepHrs = lastSleepMinutes / 60.0
                GoalMiniBar(
                    label = "Sleep",
                    valueText = if (lastSleepMinutes > 0)
                        String.format(Locale.US, "%.1fh / %.1fh", sleepHrs, sleepGoalHrs)
                    else
                        String.format(Locale.US, "— / %.1fh", sleepGoalHrs),
                    progress = (lastSleepMinutes.toFloat() / userSettings.sleepGoalMinutes.coerceAtLeast(1)).coerceIn(0f, 1f),
                    accent = EnvoySecondary,
                    modifier = Modifier.weight(1f)
                )

                val targetKg = userSettings.targetWeightKg.takeIf { it > 0.0 }
                val weightGoalText = if (targetKg != null) {
                    val diff = currentWeightKg - targetKg
                    if (abs(diff) < 0.2) "Reached!"
                    else "${BandHealthEngine.formatWeight(targetKg, userSettings.weightMetric)} target"
                } else {
                    "Tap Edit to set"
                }
                val weightProgress = if (targetKg != null) {
                    (1f - (abs(currentWeightKg - targetKg).toFloat() / 15f)).coerceIn(0.08f, 1f)
                } else 0f
                GoalMiniBar(
                    label = "Target weight",
                    valueText = weightGoalText,
                    progress = weightProgress,
                    accent = if (targetKg != null) EnvoyPrimaryLight else EnvoyTextMuted,
                    modifier = Modifier.weight(1f)
                )
            }
        }
    }
}

@Composable
private fun GoalMiniBar(
    label: String,
    valueText: String,
    progress: Float,
    accent: Color,
    modifier: Modifier = Modifier
) {
    Column(
        modifier = modifier
            .clip(RoundedCornerShape(10.dp))
            .background(MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.65f))
            .padding(10.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp)
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.labelSmall,
            color = EnvoyTextSecondary
        )
        Text(
            text = valueText,
            style = MaterialTheme.typography.labelMedium,
            fontWeight = FontWeight.SemiBold,
            color = EnvoyTextPrimary,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
        )
        LinearProgressIndicator(
            progress = { progress },
            color = accent,
            trackColor = if (progress > 0f) accent.copy(alpha = 0.16f) else EnvoyTextMuted.copy(alpha = 0.14f),
            modifier = Modifier
                .fillMaxWidth()
                .height(5.dp)
                .clip(RoundedCornerShape(3.dp))
        )
    }
}

@Composable
internal fun EditHealthGoalsDialog(
    userSettings: BandUserSettings,
    onDismiss: () -> Unit,
    onSave: (stepGoal: Int, calorieGoal: Int, sleepGoalMinutes: Int, targetWeightKg: Double) -> Unit
) {
    val weightUnit = if (userSettings.weightMetric) "kg" else "lb"
    var stepText by remember { mutableStateOf(userSettings.stepGoal.toString()) }
    var calText by remember { mutableStateOf(userSettings.calorieGoal.toString()) }
    var sleepHoursText by remember {
        mutableStateOf(String.format(Locale.US, "%.1f", userSettings.sleepGoalMinutes / 60.0))
    }
    var targetWeightText by remember {
        mutableStateOf(
            if (userSettings.targetWeightKg > 0.0) {
                val v = if (userSettings.weightMetric) userSettings.targetWeightKg
                else userSettings.targetWeightKg * BandHealthEngine.KG_TO_LBS
                String.format(Locale.US, "%.1f", v)
            } else ""
        )
    }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Edit health goals") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                OutlinedTextField(
                    value = stepText,
                    onValueChange = { stepText = it.filter(Char::isDigit) },
                    label = { Text("Daily step goal") },
                    singleLine = true,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                    modifier = Modifier.fillMaxWidth()
                )
                OutlinedTextField(
                    value = calText,
                    onValueChange = { calText = it.filter(Char::isDigit) },
                    label = { Text("Daily calorie goal (kcal)") },
                    singleLine = true,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                    modifier = Modifier.fillMaxWidth()
                )
                OutlinedTextField(
                    value = sleepHoursText,
                    onValueChange = { sleepHoursText = it },
                    label = { Text("Sleep goal (hours)") },
                    singleLine = true,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
                    modifier = Modifier.fillMaxWidth()
                )
                OutlinedTextField(
                    value = targetWeightText,
                    onValueChange = { targetWeightText = it },
                    label = { Text("Target weight ($weightUnit, optional)") },
                    singleLine = true,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
                    modifier = Modifier.fillMaxWidth()
                )
            }
        },
        confirmButton = {
            TextButton(
                onClick = {
                    val steps = stepText.toIntOrNull() ?: userSettings.stepGoal
                    val cals = calText.toIntOrNull() ?: userSettings.calorieGoal
                    val sleepMins = ((sleepHoursText.toDoubleOrNull() ?: 8.0) * 60.0).roundToInt()
                    val targetKg = targetWeightText.trim().toDoubleOrNull()?.let { v ->
                        if (userSettings.weightMetric) v else v / BandHealthEngine.KG_TO_LBS
                    } ?: 0.0
                    onSave(steps, cals, sleepMins, targetKg)
                    onDismiss()
                }
            ) {
                Text("Save & sync")
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text("Cancel") }
        }
    )
}

// ═════════════════════════════════════════════════════════════════════════════
// 3. CALM CHECK-IN / 1-MIN GUIDED BREATHING (LIVE HR + GSR BIOFEEDBACK)
// ═════════════════════════════════════════════════════════════════════════════

@Composable
internal fun CalmCheckInDialog(viewModel: BandViewModel, onDismiss: () -> Unit) {
    var elapsed by remember { mutableIntStateOf(0) }
    var scores by remember { mutableStateOf<Pair<Int, Int>?>(null) }
    val gsr = remember { mutableListOf<GsrReading>() }
    val heart = remember { mutableListOf<HeartRateReading>() }
    LaunchedEffect(viewModel) {
        val start = System.currentTimeMillis()
        val sensors = listOf(BandSensor.Gsr, BandSensor.HeartRate)
            .filterNot { it in viewModel.activeSubscriptions.value }
        val address = viewModel.currentDeviceAddress.value
        try {
            sensors.forEach { viewModel.toggleSubscription(it, true) }
            kotlinx.coroutines.coroutineScope {
                val skinJob = launch { viewModel.gsrReading.collect { if (it != null) gsr.add(it) } }
                val pulseJob = launch { viewModel.hrReading.collect { if (it != null) heart.add(it) } }
                repeat(60) {
                    delay(1000)
                    elapsed++
                }
                skinJob.cancel()
                pulseJob.cancel()
            }
            scores = BandHealthEngine.calmScores(start, gsr, heart)
        } finally {
            if (viewModel.currentDeviceAddress.value == address) {
                sensors.forEach { viewModel.toggleSubscription(it, false) }
            }
        }
    }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("One-minute calm check") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(14.dp)) {
                if (elapsed < 60) {
                    val phase = elapsed % 10
                    Text(if (phase < 4) "Breathe in · ${4 - phase}s" else "Breathe out · ${10 - phase}s",
                        color = EnvoyPrimaryLight, style = MaterialTheme.typography.headlineSmall)
                    LinearProgressIndicator(progress = { elapsed / 60f }, modifier = Modifier.fillMaxWidth())
                    Text("${60 - elapsed}s remaining · Keep your wrist still and breathe comfortably.")
                } else {
                    val result = scores
                    if (result == null) {
                        Text("Missing skin contact at the start or end. Adjust the clasp and try again.")
                    } else {
                        val delta = result.second - result.first
                        Text("Before ${result.first}  →  After ${result.second}", style = MaterialTheme.typography.titleLarge)
                        Text("Calm score · ${if (delta > 0) "+" else ""}$delta points", color = EnvoyPrimaryLight)
                    }
                }
                Text("Higher scores indicate a calmer response on a 0–100 scale. We compare the first and last 15 seconds, using heart rate only when available in both.",
                    style = MaterialTheme.typography.bodySmall)
            }
        },
        confirmButton = { TextButton(onClick = onDismiss) { Text(if (elapsed == 60) "Done" else "Stop") } }
    )
}
