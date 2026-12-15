@file:Suppress("FunctionName")

package com.shiro.reband

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.shiro.reband.ui.theme.*
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.temporal.ChronoUnit
import java.util.Calendar
import java.util.Locale

private val SUMMARY_DAY_HEADER_FORMAT: DateTimeFormatter = DateTimeFormatter.ofPattern("EEEE, MMM d")
private val SUMMARY_WEEKDAY_DATE_FORMAT: DateTimeFormatter = DateTimeFormatter.ofPattern("EEE, MMM d")
private val SUMMARY_MONTH_DATE_FORMAT: DateTimeFormatter = DateTimeFormatter.ofPattern("MMM d")

@Composable
fun SummaryTab(
    viewModel: BandViewModel,
    onNavigateToTab: (Int) -> Unit,
    onOpenBandInfo: () -> Unit = {}
) {
    val connected by viewModel.isConnected.collectAsState()
    val deviceName by viewModel.currentDeviceName.collectAsState()
    val heart by viewModel.hrReading.collectAsState()
    val steps by viewModel.stepReading.collectAsState()
    val caloriesReading by viewModel.caloriesReading.collectAsState()
    val distanceReading by viewModel.distanceReading.collectAsState()
    val latestSleep by viewModel.latestBandSleepStats.collectAsState()
    val sleepSessions by viewModel.bandSleepSessions.collectAsState()
    val runStats by viewModel.latestRunStats.collectAsState()
    val workoutStats by viewModel.latestWorkoutStats.collectAsState()
    val workouts by viewModel.bandWorkouts.collectAsState()
    val isFetchingFitness by viewModel.isFetchingFitnessStats.collectAsState()
    val isFetchingSleep by viewModel.isFetchingBandSleep.collectAsState()
    val userSettings by viewModel.userSettings.collectAsState()
    val lastRecordedHr by viewModel.lastRecordedHeartRate.collectAsState()
    val trendsReport by viewModel.trendsReport.collectAsState()

    LaunchedEffect(sleepSessions.size, workouts.size) {
        viewModel.refreshTrendsData(forceBackfill = false)
    }

    val hour = Calendar.getInstance().get(Calendar.HOUR_OF_DAY)
    val isSyncing = isFetchingFitness || isFetchingSleep

    val todayStart = remember(Calendar.getInstance().get(Calendar.DAY_OF_YEAR)) {
        Calendar.getInstance().apply {
            set(Calendar.HOUR_OF_DAY, 0)
            set(Calendar.MINUTE, 0)
            set(Calendar.SECOND, 0)
            set(Calendar.MILLISECOND, 0)
        }.timeInMillis
    }

    // ── Heart Rate ────────────────────────────────────────────────────────
    val hrValue: String
    val hrCaption: String
    when {
        heart != null && heart!!.bpm > 0 -> {
            hrValue = "${heart!!.bpm}"
            hrCaption = "Live reading"
        }
        lastRecordedHr != null && lastRecordedHr!!.bpm > 0 -> {
            hrValue = "${lastRecordedHr!!.bpm}"
            hrCaption = "Last · ${BandUnitFormatter.formatRelativeAge(lastRecordedHr!!.timestamp)}"
        }
        latestSleep?.restingHeartRate != null && latestSleep!!.restingHeartRate > 0 -> {
            hrValue = "${latestSleep!!.restingHeartRate}"
            hrCaption = "Resting HR"
        }
        sleepSessions.firstOrNull()?.restingHeartRate != null && sleepSessions.first().restingHeartRate > 0 -> {
            hrValue = "${sleepSessions.first().restingHeartRate}"
            hrCaption = "Resting HR"
        }
        workouts.firstOrNull()?.avgHeartRate != null && workouts.first().avgHeartRate > 0 -> {
            hrValue = "${workouts.first().avgHeartRate}"
            hrCaption = "Workout avg"
        }
        runStats?.avgHeartrate != null && runStats!!.avgHeartrate > 0 -> {
            hrValue = "${runStats!!.avgHeartrate}"
            hrCaption = "Run avg"
        }
        workoutStats?.avgHeartrate != null && workoutStats!!.avgHeartrate > 0 -> {
            hrValue = "${workoutStats!!.avgHeartrate}"
            hrCaption = "Workout avg"
        }
        connected -> {
            hrValue = "—"
            hrCaption = "Tap to measure"
        }
        else -> {
            hrValue = "—"
            hrCaption = "No reading yet"
        }
    }

    // ── Calories ──────────────────────────────────────────────────────────
    val todayWorkoutsCalories = workouts.filter { it.startTime >= todayStart }.sumOf { it.caloriesBurned }
    val calValue: String
    val calCaption: String
    when {
        caloriesReading != null && caloriesReading!!.caloriesToday > 0L -> {
            calValue = "%,d".format(Locale.US, caloriesReading!!.caloriesToday)
            calCaption = "Today's burn"
        }
        caloriesReading != null && caloriesReading!!.totalCalories > 0L -> {
            calValue = "%,d".format(Locale.US, caloriesReading!!.totalCalories)
            calCaption = "Total burn"
        }
        todayWorkoutsCalories > 0 -> {
            calValue = "%,d".format(Locale.US, todayWorkoutsCalories)
            calCaption = "Workouts today"
        }
        workouts.firstOrNull()?.caloriesBurned != null && workouts.first().caloriesBurned > 0 -> {
            calValue = "%,d".format(Locale.US, workouts.first().caloriesBurned)
            calCaption = "Recent workout"
        }
        runStats?.calories != null && runStats!!.calories > 0 -> {
            calValue = "%,d".format(Locale.US, runStats!!.calories)
            calCaption = "Latest run"
        }
        workoutStats?.calories != null && workoutStats!!.calories > 0 -> {
            calValue = "%,d".format(Locale.US, workoutStats!!.calories)
            calCaption = "Latest workout"
        }
        connected -> {
            calValue = "0"
            calCaption = "Today's burn"
        }
        else -> {
            calValue = "—"
            calCaption = "No reading yet"
        }
    }

    // ── Steps ─────────────────────────────────────────────────────────────
    val stepCount = steps?.steps ?: 0L
    val stepGoal = userSettings.stepGoal.toLong().coerceAtLeast(1L)
    val stepProgress = (stepCount.toFloat() / stepGoal.toFloat()).coerceIn(0f, 1f)
    val stepValue = if (steps != null) "%,d".format(Locale.US, stepCount) else "—"
    val stepCaption = if (steps != null) {
        "${(stepProgress * 100).toInt()}% of ${"%,d".format(Locale.US, stepGoal)} goal"
    } else {
        "Goal ${"%,d".format(Locale.US, stepGoal)} steps"
    }

    // ── Distance ──────────────────────────────────────────────────────────
    val distanceMetric = userSettings.distanceMetric
    val distUnit = if (distanceMetric) "km" else "mi"
    val todayWorkoutsDistanceKm = workouts.filter { it.startTime >= todayStart }.sumOf { it.distanceKm }
    val distKmValue: Double?
    val distCaption: String
    when {
        distanceReading != null && distanceReading!!.distanceTodayCm > 0L -> {
            distKmValue = distanceReading!!.distanceTodayCm / 100000.0
            distCaption = "Today's distance"
        }
        distanceReading != null && distanceReading!!.totalCm > 0L -> {
            distKmValue = distanceReading!!.totalCm / 100000.0
            distCaption = "Total distance"
        }
        stepCount > 0L -> {
            distKmValue = stepCount * 0.000762
            distCaption = "Estimated from steps"
        }
        todayWorkoutsDistanceKm > 0.0 -> {
            distKmValue = todayWorkoutsDistanceKm
            distCaption = "Workouts today"
        }
        workouts.firstOrNull()?.distanceMeters != null && workouts.first().distanceMeters > 0.0 -> {
            distKmValue = workouts.first().distanceKm
            distCaption = "Recent workout"
        }
        runStats != null && runStats!!.distanceMeters > 0 -> {
            distKmValue = runStats!!.distanceMeters / 1000.0
            distCaption = "Latest run"
        }
        connected -> {
            distKmValue = 0.0
            distCaption = "Today's distance"
        }
        else -> {
            distKmValue = null
            distCaption = "No reading yet"
        }
    }
    val distValue = distKmValue?.let { BandUnitFormatter.distanceValueAndUnit(it, distanceMetric).first } ?: "—"

    // ── Recent Exercise ───────────────────────────────────────────────────
    val recentWorkout = workouts.firstOrNull()
    val hasRecentWorkout = recentWorkout != null
    val hasRunStats = runStats != null && (runStats!!.durationSeconds > 0 || runStats!!.calories > 0)
    val hasWorkoutStats = workoutStats != null && (workoutStats!!.durationSeconds > 0 || workoutStats!!.calories > 0)

    val exerciseIcon: ImageVector
    val exerciseTitle: String
    val exerciseSubtitle: String
    val exerciseTimeAgo: String?

    when {
        hasRecentWorkout -> {
            val w = recentWorkout
            exerciseIcon = when {
                w.workoutType.contains("bike", ignoreCase = true) -> FluentIcons.DirectionsBike
                w.workoutType.contains("walk", ignoreCase = true) -> FluentIcons.DirectionsWalk
                w.workoutType.contains("run", ignoreCase = true) -> FluentIcons.DirectionsRun
                else -> FluentIcons.FitnessCenter
            }
            exerciseTitle = w.workoutType.ifBlank { "Workout" }
            val details = mutableListOf<String>()
            if (w.durationMinutes > 0) details.add("${w.durationMinutes} min")
            else if (w.durationSeconds > 0) details.add("${w.durationSeconds}s")
            if (w.distanceMeters > 50) details.add(BandUnitFormatter.formatDistance(w.distanceKm, distanceMetric))
            if (w.caloriesBurned > 0) details.add("${w.caloriesBurned} kcal")
            if (w.avgHeartRate > 0) details.add("${w.avgHeartRate} bpm")
            exerciseSubtitle = if (details.isNotEmpty()) details.joinToString(" · ") else "Session recorded"
            exerciseTimeAgo = formatRelativeTime(w.startTime)
        }
        hasRunStats -> {
            val r = runStats!!
            exerciseIcon = FluentIcons.DirectionsRun
            exerciseTitle = "Run"
            val details = mutableListOf<String>()
            if (r.durationSeconds > 0) details.add("${r.durationSeconds / 60} min")
            if (r.distanceMeters > 0) details.add(BandUnitFormatter.formatDistance(r.distanceMeters / 1000.0, distanceMetric))
            if (r.calories > 0) details.add("${r.calories} kcal")
            if (r.avgHeartrate > 0) details.add("${r.avgHeartrate} bpm")
            exerciseSubtitle = details.joinToString(" · ")
            exerciseTimeAgo = "Band summary"
        }
        hasWorkoutStats -> {
            val ws = workoutStats!!
            exerciseIcon = FluentIcons.FitnessCenter
            exerciseTitle = "Workout"
            val details = mutableListOf<String>()
            if (ws.durationSeconds > 0) details.add("${ws.durationSeconds / 60} min")
            if (ws.calories > 0) details.add("${ws.calories} kcal")
            if (ws.avgHeartrate > 0) details.add("${ws.avgHeartrate} bpm")
            exerciseSubtitle = details.joinToString(" · ")
            exerciseTimeAgo = "Band summary"
        }
        else -> {
            exerciseIcon = FluentIcons.DirectionsRun
            exerciseTitle = "No exercise recorded yet"
            exerciseSubtitle = "Start a workout on your Band or sync from Fitness"
            exerciseTimeAgo = null
        }
    }

    // ── Latest Sleep ──────────────────────────────────────────────────────
    val recentSleepSession = sleepSessions.firstOrNull()
    val hasLiveSleepStats = latestSleep != null && latestSleep!!.hasData && latestSleep!!.durationMinutes > 0
    val hasPersistedSleep = recentSleepSession != null && recentSleepSession.durationMinutes > 0

    val sleepDurationText: String
    val sleepDetailsText: String
    val sleepDateTag: String?

    when {
        hasLiveSleepStats -> {
            val s = latestSleep!!
            val asleepMin = (s.timeAsleepSeconds / 60).takeIf { it > 0 } ?: s.durationMinutes.toLong()
            val hrs = asleepMin / 60
            val mins = asleepMin % 60
            sleepDurationText = if (hrs > 0) "${hrs}h ${mins}m" else "${mins}m"
            val details = mutableListOf<String>()
            details.add("${s.sleepEfficiency}% efficiency")
            if (s.restingHeartRate > 0) details.add("${s.restingHeartRate} bpm resting")
            sleepDetailsText = details.joinToString(" · ")
            sleepDateTag = "Latest"
        }
        hasPersistedSleep -> {
            val s = recentSleepSession
            val asleepMin = (s.timeAsleepSeconds / 60).takeIf { it > 0 } ?: s.durationMinutes.toLong()
            val hrs = asleepMin / 60
            val mins = asleepMin % 60
            sleepDurationText = if (hrs > 0) "${hrs}h ${mins}m" else "${mins}m"
            val details = mutableListOf<String>()
            details.add("${s.sleepEfficiency}% efficiency")
            if (s.restingHeartRate > 0) details.add("${s.restingHeartRate} bpm resting")
            sleepDetailsText = details.joinToString(" · ")
            sleepDateTag = formatRelativeTime(s.endTime)
        }
        else -> {
            sleepDurationText = "No sleep synced yet"
            sleepDetailsText = "Wear your Band to bed to track sleep and recovery"
            sleepDateTag = null
        }
    }

    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 2.dp, bottom = 112.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        // ── Top Date + Sync Strip ─────────────────────────────────────────
        item {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    LocalDate.now().format(SUMMARY_DAY_HEADER_FORMAT.withLocale(Locale.getDefault())),
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.Medium,
                    color = EnvoyTextSecondary
                )
                FluentSyncAction(
                    isSyncing = isSyncing,
                    enabled = connected,
                    label = "Sync",
                    onClick = {
                        viewModel.fetchBandFitnessStats()
                        viewModel.fetchBandSleepData()
                    }
                )
            }
        }

        // ── Band Status & Daily Goal Card ─────────────────────────────────
        item {
            FluentCard(shape = RoundedCornerShape(12.dp), onClick = onOpenBandInfo) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.Top
                    ) {
                        Column(
                            modifier = Modifier.weight(1f),
                            verticalArrangement = Arrangement.spacedBy(4.dp)
                        ) {
                            Text(
                                text = deviceName ?: "Microsoft Band",
                                style = MaterialTheme.typography.titleLarge,
                                color = EnvoyTextPrimary,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                            Text(
                                text = if (connected) {
                                    "Tracking active"
                                } else {
                                    "Offline · Connect to sync live stats"
                                },
                                style = MaterialTheme.typography.bodySmall,
                                color = EnvoyTextSecondary,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                        FluentStatusBadge(
                            text = if (connected) "Active" else "Offline",
                            accent = if (connected) EnvoyConnected else EnvoyTextMuted
                        )
                    }

                    if (steps != null) {
                        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween
                            ) {
                                Text(
                                    "Daily steps",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = EnvoyTextSecondary
                                )
                                Text(
                                    "$stepValue / ${"%,d".format(Locale.US, stepGoal)}",
                                    style = MaterialTheme.typography.labelSmall,
                                    fontWeight = FontWeight.SemiBold,
                                    color = EnvoyTextPrimary
                                )
                            }
                            LinearProgressIndicator(
                                progress = { stepProgress },
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .height(4.dp)
                                    .clip(RoundedCornerShape(2.dp)),
                                color = EnvoyPrimaryLight,
                                trackColor = EnvoySurfaceVariant
                            )
                        }
                    }
                }
            }
        }

        // ── 2x2 Metrics Grid ──────────────────────────────────────────────
        item {
            Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                SummaryMetricTile(
                    title = "Heart rate",
                    value = hrValue,
                    unit = "bpm",
                    caption = hrCaption,
                    icon = FluentIcons.Favorite,
                    accent = EnvoyTextMuted,
                    modifier = Modifier.weight(1f)
                ) { onNavigateToTab(3) }

                SummaryMetricTile(
                    title = "Calories",
                    value = calValue,
                    unit = "kcal",
                    caption = calCaption,
                    icon = FluentIcons.LocalFireDepartment,
                    accent = EnvoyTextMuted,
                    modifier = Modifier.weight(1f)
                ) { onNavigateToTab(2) }
            }
        }

        item {
            Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                SummaryMetricTile(
                    title = "Steps",
                    value = stepValue,
                    unit = "",
                    caption = stepCaption,
                    icon = FluentIcons.DirectionsWalk,
                    accent = EnvoyTextMuted,
                    modifier = Modifier.weight(1f)
                ) { onNavigateToTab(2) }

                SummaryMetricTile(
                    title = "Distance",
                    value = distValue,
                    unit = distUnit,
                    caption = distCaption,
                    icon = FluentIcons.Place,
                    accent = EnvoyTextMuted,
                    modifier = Modifier.weight(1f)
                ) { onNavigateToTab(2) }
            }
        }

        // ── Trends & Insights Highlight Card (taps into Fitness -> Trends) ──
        item {
            SummaryTrendsHighlightCard(
                report = trendsReport,
                onOpenTrends = {
                    viewModel.openFitnessTrends()
                    onNavigateToTab(2)
                }
            )
        }

        // ── Recent Exercise ───────────────────────────────────────────────
        item {
            SummaryHighlightCard(
                sectionTitle = "Recent exercise",
                trailingTag = exerciseTimeAgo,
                icon = exerciseIcon,
                iconAccent = EnvoyTextMuted,
                headline = exerciseTitle,
                subtitle = exerciseSubtitle,
                onClick = { onNavigateToTab(2) }
            )
        }

        // ── Latest Sleep ──────────────────────────────────────────────────
        item {
            SummaryHighlightCard(
                sectionTitle = "Latest sleep",
                trailingTag = sleepDateTag,
                icon = FluentIcons.Bedtime,
                iconAccent = EnvoyTextMuted,
                headline = sleepDurationText,
                subtitle = sleepDetailsText,
                onClick = { onNavigateToTab(1) }
            )
        }

        // ── Band Information Row ──────────────────────────────────────────
        item {
            FluentCard(shape = RoundedCornerShape(12.dp), onClick = onOpenBandInfo) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(16.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(12.dp)
                    ) {
                        Icon(FluentIcons.Watch, null, tint = EnvoyTextMuted, modifier = Modifier.size(18.dp))
                        Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                            Text(
                                "Band information",
                                style = MaterialTheme.typography.titleSmall,
                                fontWeight = FontWeight.SemiBold,
                                color = EnvoyTextPrimary
                            )
                            Text(
                                "Firmware, serial, connection & setup",
                                style = MaterialTheme.typography.labelSmall,
                                color = EnvoyTextMuted
                            )
                        }
                    }
                    Icon(FluentIcons.ChevronRight, null, tint = EnvoyTextMuted, modifier = Modifier.size(18.dp))
                }
            }
        }
    }
}

private fun formatRelativeTime(epochMillis: Long): String {
    val zone = ZoneId.systemDefault()
    val today = LocalDate.now(zone)
    val date = Instant.ofEpochMilli(epochMillis).atZone(zone).toLocalDate()
    val daysDiff = ChronoUnit.DAYS.between(date, today)
    return when {
        daysDiff == 0L -> "Today"
        daysDiff == 1L -> "Yesterday"
        daysDiff in 2L..6L -> date.format(SUMMARY_WEEKDAY_DATE_FORMAT.withLocale(Locale.getDefault()))
        else -> date.format(SUMMARY_MONTH_DATE_FORMAT.withLocale(Locale.getDefault()))
    }
}

@Composable
private fun SummaryMetricTile(
    title: String,
    value: String,
    unit: String,
    caption: String,
    icon: ImageVector,
    accent: Color,
    modifier: Modifier,
    onClick: () -> Unit
) {
    FluentCard(modifier = modifier, shape = RoundedCornerShape(12.dp), onClick = onClick) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Icon(icon, null, tint = accent, modifier = Modifier.size(18.dp))
                Text(
                    title,
                    style = MaterialTheme.typography.labelMedium,
                    color = EnvoyTextSecondary,
                    maxLines = 1
                )
            }
            Row(
                verticalAlignment = Alignment.Bottom,
                horizontalArrangement = Arrangement.spacedBy(4.dp)
            ) {
                Text(
                    value,
                    style = MaterialTheme.typography.headlineMedium,
                    fontWeight = FontWeight.Normal,
                    color = EnvoyTextPrimary,
                    maxLines = 1
                )
                if (unit.isNotEmpty() && value != "—") {
                    Text(
                        unit,
                        style = MaterialTheme.typography.labelSmall,
                        color = EnvoyTextSecondary,
                        modifier = Modifier.padding(bottom = 4.dp)
                    )
                }
            }
            Text(
                caption,
                style = MaterialTheme.typography.labelSmall,
                color = EnvoyTextMuted,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }
    }
}

@Composable
private fun SummaryHighlightCard(
    sectionTitle: String,
    trailingTag: String?,
    icon: ImageVector,
    iconAccent: Color,
    headline: String,
    subtitle: String,
    onClick: () -> Unit
) {
    FluentCard(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(12.dp),
        onClick = onClick
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(16.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Row(
                modifier = Modifier.weight(1f),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                Icon(icon, null, tint = iconAccent, modifier = Modifier.size(18.dp))
                Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Text(
                            sectionTitle,
                            style = MaterialTheme.typography.labelSmall,
                            color = EnvoyTextMuted
                        )
                        if (trailingTag != null) {
                            Text(
                                "· $trailingTag",
                                style = MaterialTheme.typography.labelSmall,
                                color = EnvoyPrimaryLight
                            )
                        }
                    }
                    Text(
                        headline,
                        style = MaterialTheme.typography.titleLarge,
                        fontWeight = FontWeight.Normal,
                        color = EnvoyTextPrimary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    Text(
                        subtitle,
                        style = MaterialTheme.typography.bodySmall,
                        color = EnvoyTextSecondary,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            }
            Spacer(Modifier.width(8.dp))
            Icon(FluentIcons.ChevronRight, null, tint = EnvoyTextMuted, modifier = Modifier.size(18.dp))
        }
    }
}
