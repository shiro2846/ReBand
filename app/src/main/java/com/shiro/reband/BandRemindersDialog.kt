@file:Suppress("FunctionName")

package com.shiro.reband

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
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
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.shiro.reband.ui.theme.*
import java.util.Locale

private val DAY_LABELS = listOf("M", "T", "W", "T", "F", "S", "S")
private val DAY_NAMES = listOf("Mon", "Tue", "Wed", "Thu", "Fri", "Sat", "Sun")

private fun formatTime24(hour: Int, minute: Int): String =
    String.format(Locale.US, "%02d:%02d", hour.coerceIn(0, 23), minute.coerceIn(0, 59))

private fun formatDaysSummary(daysMask: Int): String {
    val m = daysMask and 0x7F
    return when (m) {
        0 -> "One-time"
        0x7F -> "Every day"
        0x1F -> "Weekdays (Mon–Fri)"
        0x60 -> "Weekends (Sat–Sun)"
        else -> DAY_NAMES.filterIndexed { idx, _ -> ((m shr idx) and 1) != 0 }.joinToString(", ")
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun BandRemindersDialog(
    viewModel: BandViewModel,
    onDismiss: () -> Unit
) {
    val reminderContext = androidx.compose.ui.platform.LocalContext.current
    LaunchedEffect(reminderContext) {
        val prefs = reminderContext.getSharedPreferences("band_reminders_prefs", android.content.Context.MODE_PRIVATE)
        prefs.getString("missed_alarm", null)?.let {
            android.widget.Toast.makeText(reminderContext, "Missed reminder · $it", android.widget.Toast.LENGTH_LONG).show()
            prefs.edit().remove("missed_alarm").apply()
        }
    }
    val isConnected by viewModel.isConnected.collectAsState()
    val bandClass by viewModel.bandClass.collectAsState()
    val savedBedtime by viewModel.bedtimeReminder.collectAsState()
    val savedLight by viewModel.lightReminder.collectAsState()
    val customAlarms by viewModel.customAlarms.collectAsState()
    val isSyncing by viewModel.isSyncingReminders.collectAsState()
    val statusMsg by viewModel.remindersStatus.collectAsState()

    // Local editable drafts synced with ViewModel state
    var bedtime by remember(savedBedtime) { mutableStateOf(savedBedtime) }
    var light by remember(savedLight) { mutableStateOf(savedLight) }
    var showAddAlarmDialog by remember { mutableStateOf(false) }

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
                            "Alarms & Reminders",
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.SemiBold,
                            color = EnvoyTextPrimary
                        )
                    },
                    navigationIcon = {
                        IconButton(onClick = onDismiss) {
                            Icon(
                                Icons.AutoMirrored.Filled.ArrowBack,
                                contentDescription = "Back",
                                tint = EnvoyTextPrimary
                            )
                        }
                    },
                    actions = {
                        if (isConnected) {
                            TextButton(
                                onClick = { viewModel.readRemindersFromBand() },
                                enabled = !isSyncing
                            ) {
                                Icon(
                                    Icons.Default.Refresh,
                                    contentDescription = null,
                                    modifier = Modifier.size(16.dp)
                                )
                                Spacer(modifier = Modifier.width(4.dp))
                                Text("Read Band")
                            }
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
                if (isSyncing) {
                    item {
                        LinearProgressIndicator(
                            modifier = Modifier.fillMaxWidth(),
                            color = EnvoyPrimary
                        )
                    }
                }

                if (!statusMsg.isNullOrBlank()) {
                    item {
                        FluentCard(
                            modifier = Modifier.fillMaxWidth(),
                            shape = RoundedCornerShape(10.dp)
                        ) {
                            Row(
                                modifier = Modifier.padding(12.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Icon(
                                    Icons.Default.Info,
                                    contentDescription = null,
                                    tint = EnvoyPrimaryLight,
                                    modifier = Modifier.size(18.dp)
                                )
                                Spacer(modifier = Modifier.width(8.dp))
                                Text(
                                    statusMsg!!,
                                    style = MaterialTheme.typography.bodySmall,
                                    color = EnvoyTextPrimary
                                )
                            }
                        }
                    }
                }

                // ── Section 1: Native On-Band Reminders (Offline) ────────────
                item {
                    Text(
                        "Native On-Band Reminders (Offline)",
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.Bold,
                        color = EnvoyPrimaryLight
                    )
                    Spacer(modifier = Modifier.height(2.dp))
                    Text(
                        "Stored directly inside your Band's firmware so they fire on your wrist even if your phone is disconnected or powered off.",
                        style = MaterialTheme.typography.bodySmall,
                        color = EnvoyTextSecondary
                    )
                }

                // Bedtime / Sleep Notification Card
                item {
                    NativeReminderCard(
                        title = "Bedtime Reminder",
                        subtitle = "Reminds you when it's time to wind down for sleep.",
                        schedule = bedtime,
                        isConnected = isConnected,
                        isSyncing = isSyncing,
                        showLightTargets = false,
                        onScheduleChange = { bedtime = it },
                        onSync = { viewModel.saveAndSyncBedtimeReminder(bedtime) }
                    )
                }

                // Daylight / Light Exposure Notification Card (Band 2 only)
                if (bandClass != BandClass.CARGO) {
                    item {
                        NativeReminderCard(
                            title = "Daylight Exposure Reminder",
                            subtitle = "Alerts you if your Band 2's ambient light sensor hasn't logged enough natural daylight.",
                            schedule = light,
                            isConnected = isConnected,
                            isSyncing = isSyncing,
                            showLightTargets = true,
                            onScheduleChange = { light = it },
                            onSync = { viewModel.saveAndSyncLightReminder(light) }
                        )
                    }
                }

                // ── Section 2: Custom Wrist Alarms (Phone -> Band) ───────────
                item {
                    Spacer(modifier = Modifier.height(4.dp))
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                "Custom Wrist Alarms",
                                style = MaterialTheme.typography.titleSmall,
                                fontWeight = FontWeight.Bold,
                                color = EnvoyPrimaryLight
                            )
                            Text(
                                "Scheduled on your phone and buzzed on your Band via BLE.",
                                style = MaterialTheme.typography.bodySmall,
                                color = EnvoyTextSecondary
                            )
                        }
                        Spacer(modifier = Modifier.width(8.dp))
                        Button(
                            onClick = { showAddAlarmDialog = true },
                            contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp)
                        ) {
                            Icon(
                                Icons.Default.Add,
                                contentDescription = null,
                                modifier = Modifier.size(16.dp)
                            )
                            Spacer(modifier = Modifier.width(4.dp))
                            Text("Add Alarm", fontSize = 13.sp)
                        }
                    }
                }

                if (isConnected) {
                    item {
                        OutlinedButton(
                            onClick = { viewModel.testAlarmOnBand("ReBand Alarm") },
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Icon(
                                Icons.Default.NotificationsActive,
                                contentDescription = null,
                                modifier = Modifier.size(16.dp)
                            )
                            Spacer(modifier = Modifier.width(6.dp))
                            Text("Send Test Alarm Buzz to Band")
                        }
                    }
                }

                if (customAlarms.isEmpty()) {
                    item {
                        FluentCard(
                            modifier = Modifier.fillMaxWidth(),
                            shape = RoundedCornerShape(12.dp)
                        ) {
                            Column(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(20.dp),
                                horizontalAlignment = Alignment.CenterHorizontally
                            ) {
                                Icon(
                                    Icons.Default.Alarm,
                                    contentDescription = null,
                                    tint = EnvoyTextSecondary,
                                    modifier = Modifier.size(28.dp)
                                )
                                Spacer(modifier = Modifier.height(6.dp))
                                Text(
                                    "No custom alarms yet",
                                    style = MaterialTheme.typography.bodyMedium,
                                    color = EnvoyTextPrimary,
                                    fontWeight = FontWeight.Medium
                                )
                                Text(
                                    "Tap \"Add Alarm\" to schedule a wrist vibration alert.",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = EnvoyTextSecondary
                                )
                            }
                        }
                    }
                } else {
                    items(customAlarms, key = { it.id }) { alarm ->
                        FluentCard(
                            modifier = Modifier.fillMaxWidth(),
                            shape = RoundedCornerShape(12.dp)
                        ) {
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(horizontal = 14.dp, vertical = 12.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(
                                        formatTime24(alarm.hour, alarm.minute),
                                        style = MaterialTheme.typography.headlineSmall,
                                        fontWeight = FontWeight.Bold,
                                        color = if (alarm.enabled) EnvoyTextPrimary else EnvoyTextSecondary
                                    )
                                    Text(
                                        alarm.label,
                                        style = MaterialTheme.typography.bodyMedium,
                                        color = if (alarm.enabled) EnvoyTextPrimary else EnvoyTextSecondary,
                                        fontWeight = FontWeight.Medium
                                    )
                                    Text(
                                        formatDaysSummary(alarm.daysMask),
                                        style = MaterialTheme.typography.bodySmall,
                                        color = EnvoyTextSecondary
                                    )
                                }
                                Switch(
                                    checked = alarm.enabled,
                                    onCheckedChange = { viewModel.toggleCustomAlarm(alarm.id, it) }
                                )
                                IconButton(onClick = { viewModel.deleteCustomAlarm(alarm.id) }) {
                                    Icon(
                                        Icons.Default.Delete,
                                        contentDescription = "Delete alarm",
                                        tint = MaterialTheme.colorScheme.error
                                    )
                                }
                            }
                        }
                    }
                }

                item { Spacer(modifier = Modifier.height(24.dp)) }
            }
        }
    }

    if (showAddAlarmDialog) {
        AddCustomAlarmDialog(
            onDismiss = { showAddAlarmDialog = false },
            onSave = { label, hour, minute, daysMask ->
                viewModel.addCustomAlarm(label, hour, minute, daysMask)
                showAddAlarmDialog = false
            }
        )
    }
}

@Composable
private fun NativeReminderCard(
    title: String,
    subtitle: String,
    schedule: BandReminderSchedule,
    isConnected: Boolean,
    isSyncing: Boolean,
    showLightTargets: Boolean,
    onScheduleChange: (BandReminderSchedule) -> Unit,
    onSync: () -> Unit
) {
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
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        title,
                        style = MaterialTheme.typography.bodyLarge,
                        fontWeight = FontWeight.SemiBold,
                        color = EnvoyTextPrimary
                    )
                    Text(
                        subtitle,
                        style = MaterialTheme.typography.bodySmall,
                        color = EnvoyTextSecondary
                    )
                }
                Spacer(modifier = Modifier.width(8.dp))
                Switch(
                    checked = schedule.enabled,
                    onCheckedChange = { onScheduleChange(schedule.copy(enabled = it)) }
                )
            }

            if (schedule.enabled) {
                // Time selector row
                TimeStepperRow(
                    hour = schedule.hour,
                    minute = schedule.minute,
                    onTimeChange = { h, m -> onScheduleChange(schedule.copy(hour = h, minute = m)) }
                )

                // Days of week selector
                DayOfWeekPillRow(
                    daysMask = schedule.daysMask,
                    onMaskChange = { onScheduleChange(schedule.copy(daysMask = it)) }
                )

                if (showLightTargets) {
                    Text(
                        "Target Natural Light",
                        style = MaterialTheme.typography.labelMedium,
                        color = EnvoyTextSecondary
                    )
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        listOf(500, 1000, 2500, 5000).forEach { lux ->
                            FilterChip(
                                selected = schedule.requiredLux == lux,
                                onClick = { onScheduleChange(schedule.copy(requiredLux = lux)) },
                                label = { Text("${lux} lx", fontSize = 11.sp) }
                            )
                        }
                    }
                    Text(
                        "Daily Exposure Duration",
                        style = MaterialTheme.typography.labelMedium,
                        color = EnvoyTextSecondary
                    )
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        listOf(15, 30, 45, 60).forEach { mins ->
                            FilterChip(
                                selected = schedule.requiredMinutes == mins,
                                onClick = { onScheduleChange(schedule.copy(requiredMinutes = mins)) },
                                label = { Text("${mins}m", fontSize = 11.sp) }
                            )
                        }
                    }
                }

                OutlinedTextField(
                    value = schedule.headerText,
                    onValueChange = { onScheduleChange(schedule.copy(headerText = it.take(79))) },
                    label = { Text("Wrist Title") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )

                OutlinedTextField(
                    value = schedule.bodyText,
                    onValueChange = { onScheduleChange(schedule.copy(bodyText = it.take(39))) },
                    label = { Text("Wrist Message") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
            }

            Button(
                onClick = onSync,
                enabled = !isSyncing,
                modifier = Modifier.fillMaxWidth()
            ) {
                Icon(
                    if (isConnected) Icons.Default.Sync else Icons.Default.Save,
                    contentDescription = null,
                    modifier = Modifier.size(16.dp)
                )
                Spacer(modifier = Modifier.width(6.dp))
                Text(
                    if (isConnected) {
                        if (schedule.enabled) "Sync to Band" else "Disable on Band"
                    } else {
                        "Save Locally"
                    }
                )
            }
        }
    }
}

@Composable
private fun TimeStepperRow(
    hour: Int,
    minute: Int,
    onTimeChange: (Int, Int) -> Unit
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceEvenly,
        verticalAlignment = Alignment.CenterVertically
    ) {
        // Hour stepper
        Row(verticalAlignment = Alignment.CenterVertically) {
            IconButton(onClick = { onTimeChange((hour + 23) % 24, minute) }) {
                Icon(Icons.Default.Remove, contentDescription = "Decrease hour", tint = EnvoyTextPrimary)
            }
            Text(
                String.format(Locale.US, "%02d", hour.coerceIn(0, 23)),
                style = MaterialTheme.typography.headlineSmall,
                fontWeight = FontWeight.Bold,
                color = EnvoyTextPrimary
            )
            IconButton(onClick = { onTimeChange((hour + 1) % 24, minute) }) {
                Icon(Icons.Default.Add, contentDescription = "Increase hour", tint = EnvoyTextPrimary)
            }
        }

        Text(
            ":",
            style = MaterialTheme.typography.headlineSmall,
            fontWeight = FontWeight.Bold,
            color = EnvoyTextSecondary
        )

        // Minute stepper (5-min steps for quick adjustment)
        Row(verticalAlignment = Alignment.CenterVertically) {
            IconButton(onClick = { onTimeChange(hour, (minute + 55) % 60) }) {
                Icon(Icons.Default.Remove, contentDescription = "Decrease minute", tint = EnvoyTextPrimary)
            }
            Text(
                String.format(Locale.US, "%02d", minute.coerceIn(0, 59)),
                style = MaterialTheme.typography.headlineSmall,
                fontWeight = FontWeight.Bold,
                color = EnvoyTextPrimary
            )
            IconButton(onClick = { onTimeChange(hour, (minute + 5) % 60) }) {
                Icon(Icons.Default.Add, contentDescription = "Increase minute", tint = EnvoyTextPrimary)
            }
        }
    }
}

@Composable
private fun DayOfWeekPillRow(
    daysMask: Int,
    onMaskChange: (Int) -> Unit
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(4.dp)
    ) {
        DAY_LABELS.forEachIndexed { idx, label ->
            val selected = ((daysMask shr idx) and 1) != 0
            Surface(
                modifier = Modifier
                    .weight(1f)
                    .height(34.dp)
                    .clickable {
                        onMaskChange(daysMask xor (1 shl idx))
                    },
                shape = RoundedCornerShape(8.dp),
                color = if (selected) EnvoyPrimary else EnvoySurface,
                border = BorderStroke(1.dp, if (selected) EnvoyPrimary else EnvoyBorder)
            ) {
                Box(contentAlignment = Alignment.Center) {
                    Text(
                        label,
                        fontSize = 12.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = if (selected) EnvoyBackground else EnvoyTextSecondary
                    )
                }
            }
        }
    }
}

@Composable
private fun AddCustomAlarmDialog(
    onDismiss: () -> Unit,
    onSave: (label: String, hour: Int, minute: Int, daysMask: Int) -> Unit
) {
    var label by remember { mutableStateOf("Wake Up") }
    var hour by remember { mutableStateOf(7) }
    var minute by remember { mutableStateOf(0) }
    var daysMask by remember { mutableStateOf(0x1F) } // Mon-Fri default

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("New Wrist Alarm") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                OutlinedTextField(
                    value = label,
                    onValueChange = { label = it.take(32) },
                    label = { Text("Alarm Label") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
                TimeStepperRow(
                    hour = hour,
                    minute = minute,
                    onTimeChange = { h, m ->
                        hour = h
                        minute = m
                    }
                )
                Text(
                    "Repeat (${formatDaysSummary(daysMask)})",
                    style = MaterialTheme.typography.labelMedium,
                    color = EnvoyTextSecondary
                )
                DayOfWeekPillRow(
                    daysMask = daysMask,
                    onMaskChange = { daysMask = it }
                )
            }
        },
        confirmButton = {
            Button(onClick = { onSave(label, hour, minute, daysMask) }) {
                Text("Save Alarm")
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text("Cancel")
            }
        }
    )
}
