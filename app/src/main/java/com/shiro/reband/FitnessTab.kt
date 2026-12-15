@file:Suppress("FunctionName")

package com.shiro.reband

import android.content.Intent
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.*
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.shiro.reband.ui.theme.*
import java.text.NumberFormat
import java.text.SimpleDateFormat
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Calendar
import java.util.Date
import java.util.Locale
import kotlin.math.roundToInt

@Composable
fun FitnessTab(viewModel: BandViewModel) {
    val context = LocalContext.current
    val isConnected by viewModel.isConnected.collectAsState()
    val bandClass by viewModel.bandClass.collectAsState()
    val workouts by viewModel.bandWorkouts.collectAsState()
    val isFetchingStats by viewModel.isFetchingFitnessStats.collectAsState()
    val isImporting by viewModel.isImportingWorkouts.collectAsState()
    val importStatus by viewModel.workoutImportStatus.collectAsState()
    val importProgress by viewModel.workoutImportProgress.collectAsState()

    val stepReading by viewModel.stepReading.collectAsState()
    val caloriesReading by viewModel.caloriesReading.collectAsState()
    val distanceReading by viewModel.distanceReading.collectAsState()
    val elevationReading by viewModel.elevationReading.collectAsState()
    val userSettings by viewModel.userSettings.collectAsState()
    val weeklyHistory by viewModel.weeklyActivityHistory.collectAsState()

    var selectedSessionForDetail by remember { mutableStateOf<BandWorkoutSessionEntity?>(null) }
    var isSeeAllExpanded by rememberSaveable { mutableStateOf(false) }
    var showEditGoalsDialog by remember { mutableStateOf(false) }
    var showActivityMetricsDialog by remember { mutableStateOf(false) }

    val todayStart by viewModel.todayStartMillis.collectAsState()
    val zone = ZoneId.systemDefault()
    val today = Instant.ofEpochMilli(todayStart).atZone(zone).toLocalDate()
    val todayEnd = today.plusDays(1).atStartOfDay(zone).toInstant().toEpochMilli()
    val visibleWorkouts = if (isSeeAllExpanded) workouts else workouts.take(4)
    val caloriesToday = caloriesReading?.takeIf { it.timestamp in todayStart until todayEnd }?.caloriesToday
    val workoutMinutes = recordedWorkoutMinutes(workouts, today, zone)
    val distanceKmToday: Double? = when {
        distanceReading != null && distanceReading!!.distanceTodayCm > 0L -> distanceReading!!.distanceTodayCm / 100000.0
        stepReading?.stepsToday != null && stepReading!!.stepsToday > 0L -> stepReading!!.stepsToday * 0.000762
        else -> null
    }
    val isSyncing = isImporting || isFetchingStats
    val requestedTab by viewModel.fitnessSubTab.collectAsState()
    val selectedSubTab = fitnessTabFor(requestedTab, bandClass)

    Column(modifier = Modifier.fillMaxSize()) {
        // ── Fluent Pivot Selector (Workouts | Guided | Golf | Trends) ───────
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 2.dp),
            horizontalArrangement = Arrangement.spacedBy(18.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            FluentPivotTab("Workouts", selected = selectedSubTab == 0) {
                viewModel.selectFitnessSubTab(0)
            }
            FluentPivotTab("Guided", selected = selectedSubTab == 2) {
                viewModel.selectFitnessSubTab(2)
            }
            if (bandClass != BandClass.CARGO) {
                FluentPivotTab("Golf", selected = selectedSubTab == 3) {
                    viewModel.selectFitnessSubTab(3)
                }
            }
            FluentPivotTab("Trends", selected = selectedSubTab == 1) {
                viewModel.selectFitnessSubTab(1)
            }
        }

        if (selectedSubTab == 1) {
            TrendsInsightsView(viewModel)
        } else if (selectedSubTab == 2) {
            GuidedWorkoutsView(viewModel)
        } else if (selectedSubTab == 3 && bandClass != BandClass.CARGO) {
            GolfCoursesView(viewModel)
        } else {
            LazyColumn(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(horizontal = 16.dp),
                contentPadding = PaddingValues(top = 2.dp, bottom = 112.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
        // ── 0. Top Activity Header & Sync Action ─────────────────────────────
        item {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    "Today's activity",
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.Medium,
                    color = EnvoyTextSecondary
                )
                FluentSyncAction(
                    isSyncing = isSyncing,
                    enabled = isConnected,
                    label = "Sync",
                    onClick = {
                        if (isConnected && !isImporting) {
                            viewModel.importBandWorkouts()
                        } else if (isConnected && !isFetchingStats) {
                            viewModel.fetchBandFitnessStats()
                        }
                    }
                )
            }
        }

        // ── 1. Transient Fluent Import Progress InfoBar ──────────────────────
        if (isSyncing) {
            item {
                FluentCard(shape = RoundedCornerShape(12.dp)) {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 14.dp, vertical = 12.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            Icon(FluentIcons.Download, null, tint = EnvoyPrimaryLight, modifier = Modifier.size(16.dp))
                            Text(
                                text = if (isImporting) {
                                    importProgress?.let { p ->
                                        if (p.totalBytes > 0L) {
                                            "Importing workouts · %.1f / %.1f MB (%d / %d chunks)".format(
                                                Locale.US,
                                                p.bytesRead / (1024f * 1024f),
                                                p.totalBytes / (1024f * 1024f),
                                                p.completedChunks,
                                                p.totalChunks
                                            )
                                        } else {
                                            "Importing workouts · ${p.completedChunks} / ${p.totalChunks} chunks"
                                        }
                                    } ?: (importStatus ?: "Syncing Band sensor logs…")
                                } else {
                                    "Refreshing Band activity stats…"
                                },
                                style = MaterialTheme.typography.bodySmall,
                                color = EnvoyTextSecondary
                            )
                        }
                        val fraction = importProgress?.takeIf { isImporting }?.let { p ->
                            when {
                                p.totalBytes > 0L -> (p.bytesRead.toFloat() / p.totalBytes.toFloat()).coerceIn(0f, 1f)
                                p.totalChunks > 0L -> (p.completedChunks.toFloat() / p.totalChunks.toFloat()).coerceIn(0f, 1f)
                                else -> null
                            }
                        }
                        if (fraction != null) {
                            LinearProgressIndicator(
                                progress = { fraction },
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .height(4.dp)
                                    .clip(CircleShape),
                                color = EnvoyPrimaryLight,
                                trackColor = FluentStrokeSubtle
                            )
                        } else {
                            LinearProgressIndicator(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .height(4.dp)
                                    .clip(CircleShape),
                                color = EnvoyPrimaryLight,
                                trackColor = FluentStrokeSubtle
                            )
                        }
                    }
                }
            }
        }

        // ── 2. Microsoft Health Daily Goals Hero Card ────────────────────────
        item {
            FluentCard(shape = RoundedCornerShape(12.dp)) {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .background(
                            Brush.linearGradient(
                                colors = listOf(
                                    Color(0xFF1F3B5C).copy(alpha = 0.65f),
                                    Color(0xFF2B2252).copy(alpha = 0.52f),
                                    Color(0xFF181C2E).copy(alpha = 0.40f)
                                )
                            )
                        )
                        .padding(16.dp)
                ) {
                    Column(verticalArrangement = Arrangement.spacedBy(14.dp)) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text(
                                "Daily goals",
                                style = MaterialTheme.typography.labelLarge,
                                fontWeight = FontWeight.Medium,
                                color = Color.White.copy(alpha = 0.85f)
                            )
                            Text(
                                text = "Edit goals",
                                style = MaterialTheme.typography.labelMedium,
                                fontWeight = FontWeight.SemiBold,
                                color = EnvoyPrimaryLight,
                                modifier = Modifier
                                    .clip(RoundedCornerShape(6.dp))
                                    .clickable { showEditGoalsDialog = true }
                                    .padding(horizontal = 6.dp, vertical = 2.dp)
                            )
                        }
                        FitnessGoalRow(
                            label = "Step goal",
                            amount = stepReading?.stepsToday,
                            goal = userSettings.stepGoal.toLong(),
                            unit = "steps",
                            icon = FluentIcons.Footsteps,
                            accent = EnvoyTextMuted,
                            progressColors = listOf(EnvoyPrimaryLight, EnvoyPrimaryLight)
                        )
                        HorizontalDivider(color = FluentStrokeSubtle)
                        FitnessGoalRow(
                            label = "Calories goal",
                            amount = caloriesToday,
                            goal = userSettings.calorieGoal.toLong(),
                            unit = "kcal",
                            icon = FluentIcons.LocalFireDepartment,
                            accent = EnvoyTextMuted,
                            progressColors = listOf(EnvoyTextSecondary, EnvoyTextSecondary)
                        )
                    }
                }
            }
        }

        // ── 3. Daily Quick Stats Row (Flights today / Workout min / Distance) ─
        item {
            val formattedDist = distanceKmToday?.let {
                BandUnitFormatter.distanceValueAndUnit(it, userSettings.distanceMetric)
            }
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                if (bandClass != BandClass.CARGO) {
                    FitnessMiniStatTile(
                        label = "Flights",
                        value = elevationReading?.flightsAscended?.toString() ?: "—",
                        caption = "Climbed today",
                        accent = EnvoySecondary,
                        modifier = Modifier.weight(1f)
                    )
                }
                FitnessMiniStatTile(
                    label = "Workouts",
                    value = workoutMinutes?.let { "${it}m" } ?: "—",
                    caption = "Active today",
                    accent = EnvoyConnected,
                    modifier = Modifier.weight(1f)
                )
                FitnessMiniStatTile(
                    label = "Distance",
                    value = formattedDist?.first ?: "—",
                    unit = formattedDist?.second ?: "",
                    caption = "Today",
                    accent = EnvoyDistance,
                    modifier = Modifier.weight(1f)
                )
            }
        }

        // ── 3b. Last 7 Days Step History Chart ───────────────────────────────
        item {
            FitnessWeeklyStepsCard(
                history = weeklyHistory,
                stepGoal = userSettings.stepGoal.toLong(),
                today = today
            )
        }

        // ── 4. Recent Activities Header ──────────────────────────────────────
        item {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(top = 2.dp, start = 2.dp, end = 2.dp),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    "Recent activities",
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.SemiBold,
                    color = EnvoyTextPrimary
                )
                if (workouts.size > 4) {
                    Text(
                        if (isSeeAllExpanded) "Show less" else "See all (${workouts.size})",
                        style = MaterialTheme.typography.labelMedium,
                        fontWeight = FontWeight.SemiBold,
                        color = EnvoyPrimaryLight,
                        modifier = Modifier
                            .clickable { isSeeAllExpanded = !isSeeAllExpanded }
                            .padding(horizontal = 4.dp, vertical = 2.dp)
                    )
                }
            }
        }

        // ── 5. Activities List Card ──────────────────────────────────────────
        item {
            FluentCard(shape = RoundedCornerShape(12.dp)) {
                Column(modifier = Modifier.fillMaxWidth()) {
                    if (visibleWorkouts.isEmpty()) {
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 16.dp, vertical = 18.dp),
                            verticalArrangement = Arrangement.spacedBy(4.dp)
                        ) {
                            Text(
                                "No recorded workouts yet",
                                style = MaterialTheme.typography.titleSmall,
                                color = EnvoyTextPrimary
                            )
                            Text(
                                "Complete a Run, Bike, or Exercise session on your Band, then tap Sync above to import it.",
                                style = MaterialTheme.typography.bodySmall,
                                color = EnvoyTextMuted
                            )
                        }
                    } else {
                        visibleWorkouts.forEachIndexed { index, session ->
                            FitnessActivityItem(
                                session = session,
                                distanceMetric = userSettings.distanceMetric,
                                use24HourClock = userSettings.use24HourClock,
                                onClick = { selectedSessionForDetail = session }
                            )
                            if (index < visibleWorkouts.lastIndex) {
                                HorizontalDivider(
                                    color = FluentStrokeSubtle,
                                    modifier = Modifier.padding(horizontal = 16.dp)
                                )
                            }
                        }
                    }
                }
            }
        }

        item {
            FluentCard(
                modifier = Modifier
                    .fillMaxWidth()
                    .clickable { showActivityMetricsDialog = true },
                shape = RoundedCornerShape(12.dp)
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(14.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            "Band Run & Bike Display",
                            style = MaterialTheme.typography.titleSmall,
                            fontWeight = FontWeight.SemiBold,
                            color = EnvoyTextPrimary
                        )
                        Text(
                            "Customize on-wrist stats & bike split alert distance",
                            style = MaterialTheme.typography.bodySmall,
                            color = EnvoyTextSecondary
                        )
                    }
                    Icon(
                        Icons.AutoMirrored.Filled.KeyboardArrowRight,
                        contentDescription = "Open Run & Bike Display",
                        tint = EnvoyTextSecondary
                    )
                }
            }
        }
            }
        }
    }

    if (showActivityMetricsDialog) {
        ActivityDisplayMetricsDialog(
            viewModel = viewModel,
            onDismiss = { showActivityMetricsDialog = false }
        )
    }

    // ── Edit Daily Goals Dialog ──────────────────────────────────────────────
    if (showEditGoalsDialog) {
        EditDailyGoalsDialog(
            initialSteps = userSettings.stepGoal,
            initialCalories = userSettings.calorieGoal,
            isConnected = isConnected,
            onDismiss = { showEditGoalsDialog = false },
            onSave = { steps, calories ->
                viewModel.saveDailyGoals(steps, calories)
                showEditGoalsDialog = false
            }
        )
    }

    // ── Full Activity Summary Dialog ─────────────────────────────────────────
    selectedSessionForDetail?.let { session ->
        WorkoutDetailDialog(
            session = session,
            viewModel = viewModel,
            onDismiss = { selectedSessionForDetail = null },
            onExportTcx = {
                viewModel.exportWorkoutTcx(session) { file ->
                    val shareIntent = TcxExporter.createShareIntent(context, file)
                    context.startActivity(Intent.createChooser(shareIntent, "Export Workout TCX"))
                }
            }
        )
    }
}

@Composable
private fun FitnessGoalRow(
    label: String,
    amount: Long?,
    goal: Long,
    unit: String,
    icon: ImageVector,
    accent: Color,
    progressColors: List<Color>
) {
    val formatter = NumberFormat.getIntegerInstance(Locale.US)
    val measured = amount?.coerceAtLeast(0)
    val progress = measured?.let { it.toFloat() / goal }

    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Box(
                    modifier = Modifier
                        .size(34.dp)
                        .clip(RoundedCornerShape(8.dp))
                        .background(accent.copy(alpha = 0.18f)),
                    contentAlignment = Alignment.Center
                ) {
                    Icon(icon, contentDescription = null, tint = accent, modifier = Modifier.size(18.dp))
                }
                Column {
                    Text(label, style = MaterialTheme.typography.labelSmall, color = Color.White.copy(alpha = 0.72f))
                    Row(verticalAlignment = Alignment.Bottom) {
                        Text(
                            measured?.let { formatter.format(it) } ?: "—",
                            style = MaterialTheme.typography.headlineSmall,
                            fontWeight = FontWeight.Light,
                            color = Color.White
                        )
                        Text(
                            " / ${formatter.format(goal)}",
                            style = MaterialTheme.typography.bodyMedium,
                            color = Color.White.copy(alpha = 0.65f),
                            modifier = Modifier.padding(bottom = 3.dp)
                        )
                    }
                }
            }

            Text(
                text = progress?.let { "${(it * 100).roundToInt()}%" } ?: "—",
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.SemiBold,
                color = if (progress != null && progress >= 1f) EnvoyConnected else Color.White
            )
        }

        Box(
            modifier = Modifier
                .fillMaxWidth()
                .height(4.dp)
                .clip(RoundedCornerShape(2.dp))
                .background(EnvoySurfaceVariant)
        ) {
            if (progress != null) {
                Box(
                    modifier = Modifier
                        .fillMaxHeight()
                        .fillMaxWidth(progress.coerceIn(0f, 1f))
                        .clip(RoundedCornerShape(2.dp))
                        .background(progressColors.first())
                )
            }
        }

        Text(
            text = when {
                measured == null -> "No reading today"
                measured < goal -> "${formatter.format(goal - measured)} $unit to go"
                else -> "Goal achieved"
            },
            style = MaterialTheme.typography.labelSmall,
            color = Color.White.copy(alpha = 0.70f)
        )
    }
}

@Composable
private fun FitnessMiniStatTile(
    label: String,
    value: String,
    caption: String,
    accent: Color,
    modifier: Modifier = Modifier,
    unit: String = ""
) {
    FluentCard(modifier = modifier, shape = RoundedCornerShape(12.dp)) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(12.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp)
        ) {
            Text(label, style = MaterialTheme.typography.labelSmall, color = EnvoyTextSecondary, maxLines = 1)
            Row(verticalAlignment = Alignment.Bottom, horizontalArrangement = Arrangement.spacedBy(3.dp)) {
                Text(
                    text = value,
                    style = MaterialTheme.typography.titleLarge,
                    fontWeight = FontWeight.Light,
                    color = EnvoyTextPrimary,
                    maxLines = 1
                )
                if (unit.isNotEmpty()) {
                    Text(
                        text = unit,
                        style = MaterialTheme.typography.labelSmall,
                        color = accent,
                        modifier = Modifier.padding(bottom = 3.dp)
                    )
                }
            }
            Text(caption, style = MaterialTheme.typography.labelSmall, color = EnvoyTextMuted, maxLines = 1)
        }
    }
}

@Composable
private fun FitnessWeeklyStepsCard(
    history: List<DailyActivityPoint>,
    stepGoal: Long,
    today: LocalDate
) {
    val points = remember(history, today) {
        if (history.size == 7) history
        else (6 downTo 0).map { offset -> DailyActivityPoint(date = today.minusDays(offset.toLong()), steps = 0L) }
    }
    val nonZeroDays = points.filter { it.steps > 0L }
    val avgSteps = if (nonZeroDays.isNotEmpty()) nonZeroDays.sumOf { it.steps } / nonZeroDays.size else 0L
    val goalDays = points.count { it.steps >= stepGoal && stepGoal > 0L }
    val maxScale = maxOf(stepGoal, points.maxOfOrNull { it.steps } ?: 0L, 1_000L)
    val weekdayFmt = remember { DateTimeFormatter.ofPattern("EEE", Locale.getDefault()) }

    FluentCard(shape = RoundedCornerShape(12.dp)) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(
                    modifier = Modifier.weight(1f),
                    verticalArrangement = Arrangement.spacedBy(2.dp)
                ) {
                    Text(
                        text = "Last 7 days",
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.SemiBold,
                        color = EnvoyTextPrimary
                    )
                    Text(
                        text = if (avgSteps > 0L) {
                            "%,d avg steps/day · %d/7 at goal".format(Locale.US, avgSteps, goalDays)
                        } else {
                            "Daily steps accumulate automatically as you wear your Band"
                        },
                        style = MaterialTheme.typography.labelSmall,
                        color = EnvoyTextMuted
                    )
                }
                FluentStatusBadge(
                    text = "Goal %,d".format(Locale.US, stepGoal),
                    accent = EnvoyPrimaryLight
                )
            }

            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(118.dp)
            ) {
                Canvas(modifier = Modifier.fillMaxSize()) {
                    val chartBottom = size.height - 4.dp.toPx()
                    val chartTop = 8.dp.toPx()
                    val chartHeight = (chartBottom - chartTop).coerceAtLeast(1f)

                    // Dashed goal line
                    val goalFraction = (stepGoal.toFloat() / maxScale.toFloat()).coerceIn(0.05f, 1f)
                    val goalY = chartBottom - chartHeight * goalFraction
                    drawLine(
                        color = EnvoyPrimaryLight.copy(alpha = 0.45f),
                        start = Offset(0f, goalY),
                        end = Offset(size.width, goalY),
                        strokeWidth = 1.dp.toPx(),
                        pathEffect = PathEffect.dashPathEffect(floatArrayOf(8f, 6f))
                    )

                    val slotWidth = size.width / points.size
                    val barWidth = (slotWidth * 0.46f).coerceIn(14.dp.toPx(), 28.dp.toPx())
                    val corner = CornerRadius(5.dp.toPx(), 5.dp.toPx())

                    points.forEachIndexed { index, point ->
                        val centerX = slotWidth * index + slotWidth / 2f
                        val barLeft = centerX - barWidth / 2f

                        // Background track
                        drawRoundRect(
                            color = FluentStrokeSubtle.copy(alpha = 0.35f),
                            topLeft = Offset(barLeft, chartTop),
                            size = Size(barWidth, chartHeight),
                            cornerRadius = corner
                        )

                        if (point.steps > 0L) {
                            val frac = (point.steps.toFloat() / maxScale.toFloat()).coerceIn(0.06f, 1f)
                            val barH = chartHeight * frac
                            val isToday = point.date == today
                            val hitGoal = point.steps >= stepGoal
                            val barColor = when {
                                hitGoal -> EnvoyConnected
                                isToday -> EnvoyPrimaryLight
                                else -> EnvoyPrimary.copy(alpha = 0.78f)
                            }
                            drawRoundRect(
                                color = barColor,
                                topLeft = Offset(barLeft, chartBottom - barH),
                                size = Size(barWidth, barH),
                                cornerRadius = corner
                            )
                        }
                    }
                }
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                points.forEach { point ->
                    val isToday = point.date == today
                    Column(
                        modifier = Modifier.weight(1f),
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(2.dp)
                    ) {
                        Text(
                            text = if (point.steps >= 1000L) {
                                String.format(Locale.US, "%.1fk", point.steps / 1000.0)
                            } else if (point.steps > 0L) {
                                point.steps.toString()
                            } else {
                                "—"
                            },
                            style = MaterialTheme.typography.labelSmall,
                            fontSize = 10.sp,
                            color = if (isToday) Color.White else EnvoyTextMuted
                        )
                        Text(
                            text = point.date.format(weekdayFmt).take(3),
                            style = MaterialTheme.typography.labelSmall,
                            fontWeight = if (isToday) FontWeight.SemiBold else FontWeight.Normal,
                            color = if (isToday) EnvoyPrimaryLight else EnvoyTextSecondary
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun EditDailyGoalsDialog(
    initialSteps: Int,
    initialCalories: Int,
    isConnected: Boolean,
    onDismiss: () -> Unit,
    onSave: (steps: Int, calories: Int) -> Unit
) {
    var stepsText by remember { mutableStateOf(initialSteps.toString()) }
    var caloriesText by remember { mutableStateOf(initialCalories.toString()) }

    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = EnvoySurface,
        title = {
            Text(
                "Edit daily goals",
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.SemiBold,
                color = EnvoyTextPrimary
            )
        },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Text(
                    text = if (isConnected) {
                        "Your step and calorie goals will be saved and synced to your Band."
                    } else {
                        "Goals will be saved on your phone. Connect your Band to push them to your wrist."
                    },
                    style = MaterialTheme.typography.bodySmall,
                    color = EnvoyTextSecondary
                )
                OutlinedTextField(
                    value = stepsText,
                    onValueChange = { stepsText = it.filter { ch -> ch.isDigit() }.take(6) },
                    label = { Text("Daily step goal") },
                    singleLine = true,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                    modifier = Modifier.fillMaxWidth()
                )
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    listOf(5_000, 8_000, 10_000, 12_000).forEach { preset ->
                        FilterChip(
                            selected = stepsText.toIntOrNull() == preset,
                            onClick = { stepsText = preset.toString() },
                            label = { Text("${preset / 1000}k", style = MaterialTheme.typography.labelSmall) },
                            modifier = Modifier.weight(1f)
                        )
                    }
                }
                OutlinedTextField(
                    value = caloriesText,
                    onValueChange = { caloriesText = it.filter { ch -> ch.isDigit() }.take(5) },
                    label = { Text("Daily calories goal (kcal)") },
                    singleLine = true,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                    modifier = Modifier.fillMaxWidth()
                )
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    listOf(1_800, 2_400, 3_000).forEach { preset ->
                        FilterChip(
                            selected = caloriesText.toIntOrNull() == preset,
                            onClick = { caloriesText = preset.toString() },
                            label = { Text("%,d".format(Locale.US, preset), style = MaterialTheme.typography.labelSmall) },
                            modifier = Modifier.weight(1f)
                        )
                    }
                }
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text("Cancel", color = EnvoyTextSecondary) }
        },
        confirmButton = {
            Button(
                onClick = {
                    val steps = (stepsText.toIntOrNull() ?: initialSteps).coerceIn(500, 100_000)
                    val cals = (caloriesText.toIntOrNull() ?: initialCalories).coerceIn(500, 10_000)
                    onSave(steps, cals)
                },
                colors = ButtonDefaults.buttonColors(containerColor = EnvoyPrimary)
            ) {
                Text(if (isConnected) "Save & sync" else "Save", color = Color.White)
            }
        }
    )
}

@Composable
private fun FitnessActivityItem(
    session: BandWorkoutSessionEntity,
    distanceMetric: Boolean = true,
    use24HourClock: Boolean = false,
    onClick: () -> Unit
) {
    val activityTypeLower = session.workoutType.lowercase()
    val icon = when {
        activityTypeLower.contains("run") -> Icons.AutoMirrored.Filled.DirectionsRun
        activityTypeLower.contains("bike") || activityTypeLower.contains("cycle") -> Icons.AutoMirrored.Filled.DirectionsBike
        activityTypeLower.contains("walk") || activityTypeLower.contains("hike") -> Icons.AutoMirrored.Filled.DirectionsWalk
        else -> Icons.Default.FitnessCenter
    }

    val title = when {
        activityTypeLower.contains("run") -> "Run"
        activityTypeLower.contains("bike") || activityTypeLower.contains("cycle") -> "Bike"
        activityTypeLower.contains("walk") -> "Walk"
        activityTypeLower.contains("hike") -> "Hike"
        else -> session.workoutType
    }

    val subtitle = remember(session, distanceMetric) {
        val duration = session.durationMinutes
        val distKm = session.distanceKm
        val cals = session.caloriesBurned
        if (distKm > 0.08) {
            "%d min  •  %s  •  %d kcal".format(
                Locale.US,
                duration,
                BandUnitFormatter.formatDistance(distKm, distanceMetric),
                cals
            )
        } else {
            "%d min  •  %d kcal".format(Locale.US, duration, cals)
        }
    }

    val timeFormatted = remember(session.startTime, use24HourClock) {
        val now = Calendar.getInstance()
        val sessionCal = Calendar.getInstance().apply { timeInMillis = session.startTime }
        val isToday = now.get(Calendar.YEAR) == sessionCal.get(Calendar.YEAR) &&
                now.get(Calendar.DAY_OF_YEAR) == sessionCal.get(Calendar.DAY_OF_YEAR)
        now.add(Calendar.DAY_OF_YEAR, -1)
        val isYesterday = now.get(Calendar.YEAR) == sessionCal.get(Calendar.YEAR) &&
                now.get(Calendar.DAY_OF_YEAR) == sessionCal.get(Calendar.DAY_OF_YEAR)

        val clockPattern = if (use24HourClock) "HH:mm" else "h:mm a"
        val timeFormat = SimpleDateFormat(clockPattern, Locale.getDefault())
        when {
            isToday -> "Today, " + timeFormat.format(Date(session.startTime))
            isYesterday -> "Yesterday, " + timeFormat.format(Date(session.startTime))
            else -> SimpleDateFormat("MMM d, $clockPattern", Locale.getDefault()).format(Date(session.startTime))
        }
    }

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onClick)
            .padding(horizontal = 16.dp, vertical = 14.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Box(
            modifier = Modifier
                .size(46.dp)
                .clip(CircleShape)
                .background(Color(0xFF2C2250)),
            contentAlignment = Alignment.Center
        ) {
            Icon(
                icon,
                contentDescription = session.workoutType,
                tint = Color(0xFFA78BFA),
                modifier = Modifier.size(22.dp)
            )
        }

        Spacer(modifier = Modifier.width(14.dp))

        Column(modifier = Modifier.weight(1f)) {
            Text(
                title,
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.Bold,
                color = Color.White
            )
            Spacer(modifier = Modifier.height(2.dp))
            Text(
                subtitle,
                style = MaterialTheme.typography.bodySmall,
                color = Color(0xFF9E9EA7)
            )
            Spacer(modifier = Modifier.height(2.dp))
            Text(
                timeFormatted,
                style = MaterialTheme.typography.labelSmall,
                color = Color(0xFF747B8E)
            )
        }

        Icon(
            FluentIcons.ChevronRight,
            contentDescription = "View Details",
            tint = Color(0xFF6B7280),
            modifier = Modifier.size(18.dp)
        )
    }
}

internal fun recordedWorkoutMinutes(
    workouts: List<BandWorkoutSessionEntity>,
    day: LocalDate,
    zone: ZoneId
): Long? {
    val start = day.atStartOfDay(zone).toInstant().toEpochMilli()
    val end = day.plusDays(1).atStartOfDay(zone).toInstant().toEpochMilli()
    val recordedToday = workouts.filter { it.startTime in start until end }
    return if (recordedToday.isEmpty()) null else recordedToday.sumOf { it.durationSeconds } / 60
}

// ─────────────────────────────────────────────────────────────────────────────
// WORKOUT DETAIL DIALOG (FULL MICROSOFT HEALTH ACTIVITY SUMMARY)
// ─────────────────────────────────────────────────────────────────────────────

@Composable
private fun WorkoutDetailDialog(
    session: BandWorkoutSessionEntity,
    viewModel: BandViewModel,
    onDismiss: () -> Unit,
    onExportTcx: () -> Unit
) {
    var trackpoints by remember { mutableStateOf<List<WorkoutTrackpointEntity>>(emptyList()) }
    var isLoadingPoints by remember { mutableStateOf(true) }
    var showDeleteConfirm by remember { mutableStateOf(false) }

    LaunchedEffect(session.sessionId) {
        viewModel.loadWorkoutTrackpoints(session.sessionId) { points ->
            trackpoints = points
            isLoadingPoints = false
        }
    }

    val userSettings by viewModel.userSettings.collectAsState()
    val metricsConfig by viewModel.activityMetricsConfig.collectAsState()
    val splitMeters = remember(session.workoutType, userSettings.distanceMetric, metricsConfig.bikeSplitMultiplier) {
        val baseUnit = if (userSettings.distanceMetric) 1000.0 else 1609.344
        if (session.workoutType.contains("bike", ignoreCase = true) || session.workoutType.contains("cycl", ignoreCase = true)) {
            baseUnit * metricsConfig.bikeSplitMultiplier.coerceIn(1, 50)
        } else {
            baseUnit
        }
    }
    val zones = remember(session, trackpoints) { computeHeartRateZones(session, trackpoints) }
    val calories = remember(session, zones) { computeCalorieBreakdown(session, zones) }
    val recovery = remember(session, trackpoints) { computeRecoveryAnalysis(session, trackpoints) }
    val splits = remember(session, trackpoints, splitMeters) { computeSplits(session, trackpoints, splitDistanceMeters = splitMeters) }
    val vo2Max = remember(session) { estimateWorkoutVo2Max(session) }
    val routeData = remember(trackpoints) { computeRouteData(trackpoints) }

    val dateFormatted = remember(session.startTime) {
        val sdf = SimpleDateFormat("EEEE, MMMM d, yyyy · h:mm a", Locale.getDefault())
        sdf.format(Date(session.startTime))
    }

    val icon = when (session.workoutType.lowercase()) {
        "running", "run" -> Icons.AutoMirrored.Filled.DirectionsRun
        "biking", "bike" -> Icons.AutoMirrored.Filled.DirectionsBike
        "walking", "walk", "hiking", "hike" -> Icons.AutoMirrored.Filled.DirectionsWalk
        else -> Icons.Default.FitnessCenter
    }

    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false)
    ) {
        Surface(
            modifier = Modifier
                .fillMaxWidth(0.96f)
                .fillMaxHeight(0.94f)
                .clip(RoundedCornerShape(16.dp)),
            color = EnvoyBackground,
            border = androidx.compose.foundation.BorderStroke(1.dp, FluentStrokeCard)
        ) {
            Column(modifier = Modifier.fillMaxSize()) {
                // ── Top App Bar ──────────────────────────────────────────────
                Surface(
                    color = FluentAcrylicCardElevated,
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 16.dp, vertical = 12.dp),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                            Box(
                                modifier = Modifier
                                    .size(36.dp)
                                    .clip(CircleShape)
                                    .background(MaterialTheme.colorScheme.primary.copy(alpha = 0.2f)),
                                contentAlignment = Alignment.Center
                            ) {
                                Icon(icon, contentDescription = null, tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(20.dp))
                            }
                            Column {
                                Text(
                                    session.workoutType,
                                    style = MaterialTheme.typography.titleMedium,
                                    fontWeight = FontWeight.Bold
                                )
                                Text(
                                    dateFormatted,
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                        }

                        IconButton(onClick = onDismiss) {
                            Icon(FluentIcons.Close, contentDescription = "Close")
                        }
                    }
                }

                // ── Scrollable Summary Body ──────────────────────────────────
                Column(
                    modifier = Modifier
                        .weight(1f)
                        .verticalScroll(rememberScrollState())
                        .padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(14.dp)
                ) {
                    // 1. Hero Overview Metrics
                    FluentCard(modifier = Modifier.fillMaxWidth()) {
                        Column(modifier = Modifier.padding(16.dp)) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Text(
                                    "Workout Summary",
                                    style = MaterialTheme.typography.titleSmall,
                                    fontWeight = FontWeight.SemiBold,
                                    color = MaterialTheme.colorScheme.primary
                                )
                                if (session.hasGps) {
                                    Surface(
                                        shape = RoundedCornerShape(8.dp),
                                        color = EnvoyDistance.copy(alpha = 0.15f)
                                    ) {
                                        Text(
                                            "GPS TRACKED",
                                            modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp),
                                            style = MaterialTheme.typography.labelSmall,
                                            fontWeight = FontWeight.Bold,
                                            color = EnvoyDistance
                                        )
                                    }
                                }
                            }

                            Spacer(modifier = Modifier.height(12.dp))

                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween
                            ) {
                                HeroStatItem("Duration", formatDurationDetailed(session.durationSeconds))
                                if (session.distanceMeters > 0) {
                                    HeroStatItem("Distance", "%.2f km".format(session.distanceKm))
                                }
                                HeroStatItem("Calories", "${session.caloriesBurned} kcal")
                                HeroStatItem("Avg HR", "${session.avgHeartRate} bpm")
                            }
                        }
                    }

                    // 2. Interactive OpenStreetMap GPS Route Map (if GPS points available)
                    if (routeData != null && routeData.normalizedPoints.isNotEmpty()) {
                        BandGpsMapCard(
                            trackpoints = trackpoints,
                            isMetric = userSettings.distanceMetric
                        )
                    }

                    // 2b. Compact Route Vector Fallback (kept for reference, disabled)
                    if (routeData != null && routeData.normalizedPoints.isNotEmpty() && false) {
                        FluentCard(modifier = Modifier.fillMaxWidth()) {
                            Column(modifier = Modifier.padding(16.dp)) {
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Text(
                                        "Route Map",
                                        style = MaterialTheme.typography.titleSmall,
                                        fontWeight = FontWeight.SemiBold
                                    )
                                    Text(
                                        "${routeData.totalPoints} GPS Points",
                                        style = MaterialTheme.typography.labelSmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant
                                    )
                                }

                                Spacer(modifier = Modifier.height(10.dp))

                                Box(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .height(180.dp)
                                        .clip(RoundedCornerShape(10.dp))
                                        .background(Color(0xFF0F1420))
                                ) {
                                    WorkoutRouteMapCanvas(
                                        routeData = routeData,
                                        modifier = Modifier.fillMaxSize()
                                    )
                                }

                                Spacer(modifier = Modifier.height(8.dp))

                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.SpaceBetween
                                ) {
                                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                        Box(modifier = Modifier.size(8.dp).clip(CircleShape).background(Color(0xFF10B981)))
                                        Text("Start", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                                    }
                                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                        Box(modifier = Modifier.size(8.dp).clip(CircleShape).background(Color(0xFFE81123)))
                                        Text("Finish", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                                    }
                                    if (session.elevationGainMeters > 0) {
                                        Text("+%.0f m elev".format(session.elevationGainMeters), style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                                    }
                                }
                            }
                        }
                    }

                    // 3. Microsoft Health 2-Tier Stats Grid (StatsWidget Architecture)
                    Text(
                        "Detailed Statistics",
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.Bold
                    )

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        Box(modifier = Modifier.weight(1f)) {
                            StatBlockCard(
                                label = "CALORIES BURNED",
                                value = "${calories.totalCalories} kcal",
                                subStat1Label = "Fat Burn",
                                subStat1Value = "${calories.fatBurnCalories} kcal (${calories.fatBurnPercentage}%)",
                                subStat2Label = "Carbs",
                                subStat2Value = "${calories.carbCalories} kcal"
                            )
                        }
                        Box(modifier = Modifier.weight(1f)) {
                            StatBlockCard(
                                label = "HEART RATE",
                                value = "${session.avgHeartRate} bpm",
                                subStat1Label = "Peak HR",
                                subStat1Value = "${session.maxHeartRate} bpm",
                                subStat2Label = "Ending HR",
                                subStat2Value = "${recovery.endingHeartRate} bpm"
                            )
                        }
                    }

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        Box(modifier = Modifier.weight(1f)) {
                            StatBlockCard(
                                label = if (session.distanceMeters > 0) "AVG PACE" else "AVG SPEED",
                                value = if (session.distanceMeters > 0) session.avgPaceMinPerKm + " /km" else "%.1f km/h".format(session.avgSpeedMps * 3.6),
                                subStat1Label = "Max Speed",
                                subStat1Value = "%.1f km/h".format(session.maxSpeedMps * 3.6),
                                subStat2Label = "Distance",
                                subStat2Value = "%.2f km".format(session.distanceKm)
                            )
                        }
                        Box(modifier = Modifier.weight(1f)) {
                            StatBlockCard(
                                label = "HR RECOVERY DROP",
                                value = "-${recovery.drop1MinBpm} bpm",
                                subStat1Label = "1-Min Recovery",
                                subStat1Value = "-${recovery.drop1MinBpm} bpm",
                                subStat2Label = "2-Min Recovery",
                                subStat2Value = "-${recovery.drop2MinBpm} bpm"
                            )
                        }
                    }

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        Box(modifier = Modifier.weight(1f)) {
                            StatBlockCard(
                                label = "RECOVERY TIME",
                                value = "${recovery.recoveryHours} hrs",
                                subStat1Label = "Full Recovery",
                                subStat1Value = recovery.recoveredByFormatted,
                                subStat2Label = "Training Effect",
                                subStat2Value = recovery.fitnessBenefitTitle
                            )
                        }
                        Box(modifier = Modifier.weight(1f)) {
                            StatBlockCard(
                                label = "ELEVATION",
                                value = "+%.0f m".format(session.elevationGainMeters),
                                subStat1Label = "Gain",
                                subStat1Value = "+%.0f m".format(session.elevationGainMeters),
                                subStat2Label = "Feeling",
                                subStat2Value = session.feeling
                            )
                        }
                    }

                    // 4. Heart Rate Zones Breakdown (Microsoft Health 5-Zone Stack)
                    FluentCard(modifier = Modifier.fillMaxWidth()) {
                        Column(modifier = Modifier.padding(16.dp)) {
                            Text(
                                "Heart Rate Zones",
                                style = MaterialTheme.typography.titleSmall,
                                fontWeight = FontWeight.SemiBold
                            )
                            Spacer(modifier = Modifier.height(10.dp))

                            // Stacked Multi-Segment Bar
                            MultiSegmentZoneBar(
                                zones = zones,
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .height(16.dp)
                                    .clip(RoundedCornerShape(8.dp))
                            )

                            Spacer(modifier = Modifier.height(14.dp))

                            // Zone detail rows
                            zones.forEach { z ->
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .padding(vertical = 4.dp),
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                        Box(
                                            modifier = Modifier
                                                .size(10.dp)
                                                .clip(CircleShape)
                                                .background(z.zone.color)
                                        )
                                        Column {
                                            Text(
                                                z.zone.title,
                                                style = MaterialTheme.typography.bodySmall,
                                                fontWeight = FontWeight.SemiBold
                                            )
                                            Text(
                                                z.bpmRange,
                                                style = MaterialTheme.typography.labelSmall,
                                                color = MaterialTheme.colorScheme.onSurfaceVariant
                                            )
                                        }
                                    }

                                    Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                                        Text(
                                            z.formattedDuration,
                                            style = MaterialTheme.typography.bodySmall,
                                            fontWeight = FontWeight.Medium
                                        )
                                        Text(
                                            "${z.percentage}%",
                                            style = MaterialTheme.typography.bodySmall,
                                            fontWeight = FontWeight.Bold,
                                            color = z.zone.color
                                        )
                                    }
                                }
                            }
                        }
                    }

                    // 5. Splits / Intervals Table (if distance activity)
                    if (splits.isNotEmpty()) {
                        FluentCard(modifier = Modifier.fillMaxWidth()) {
                            Column(modifier = Modifier.padding(16.dp)) {
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Text(
                                        "Splits & Intervals (1 km)",
                                        style = MaterialTheme.typography.titleSmall,
                                        fontWeight = FontWeight.SemiBold
                                    )
                                    splits.find { it.isFastest }?.let { fastest ->
                                        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                                            Icon(Icons.Default.Star, contentDescription = null, tint = EnvoyWarning, modifier = Modifier.size(14.dp))
                                            Text("Lap ${fastest.splitIndex} Fastest", style = MaterialTheme.typography.labelSmall, color = EnvoyWarning)
                                        }
                                    }
                                }

                                Spacer(modifier = Modifier.height(10.dp))

                                // Table Header
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .padding(vertical = 4.dp),
                                    horizontalArrangement = Arrangement.SpaceBetween
                                ) {
                                    Text("SPLIT", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.weight(1f))
                                    Text("TIME", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.weight(1f))
                                    Text("PACE", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.weight(1f))
                                    Text("AVG HR", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.weight(1f))
                                }
                                HorizontalDivider()

                                splits.forEach { split ->
                                    Row(
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .padding(vertical = 6.dp),
                                        horizontalArrangement = Arrangement.SpaceBetween,
                                        verticalAlignment = Alignment.CenterVertically
                                    ) {
                                        Row(
                                            modifier = Modifier.weight(1f),
                                            verticalAlignment = Alignment.CenterVertically,
                                            horizontalArrangement = Arrangement.spacedBy(4.dp)
                                        ) {
                                            Text(
                                                "${split.splitIndex}",
                                                style = MaterialTheme.typography.bodySmall,
                                                fontWeight = FontWeight.Bold
                                            )
                                            if (split.isFastest) {
                                                Icon(Icons.Default.Star, contentDescription = "Fastest", tint = EnvoyWarning, modifier = Modifier.size(12.dp))
                                            }
                                        }
                                        Text(
                                            formatDurationMinSec(split.durationSeconds),
                                            style = MaterialTheme.typography.bodySmall,
                                            modifier = Modifier.weight(1f)
                                        )
                                        Text(
                                            split.paceMinPerKm,
                                            style = MaterialTheme.typography.bodySmall,
                                            fontWeight = if (split.isFastest) FontWeight.Bold else FontWeight.Normal,
                                            color = if (split.isFastest) EnvoyWarning else MaterialTheme.colorScheme.onSurface,
                                            modifier = Modifier.weight(1f)
                                        )
                                        Text(
                                            if (split.avgHeartRate > 0) "${split.avgHeartRate} bpm" else "--",
                                            style = MaterialTheme.typography.bodySmall,
                                            modifier = Modifier.weight(1f)
                                        )
                                    }
                                }
                            }
                        }
                    }

                    // 6. Heart Rate Progression Sparkline (if HR points available)
                    val hrTrackpoints = remember(trackpoints) {
                        trackpoints.filter { (it.heartRateBpm ?: 0) > 40 }.sortedBy { it.timestamp }
                    }
                    if (hrTrackpoints.size >= 5) {
                        FluentCard(modifier = Modifier.fillMaxWidth()) {
                            Column(modifier = Modifier.padding(16.dp)) {
                                Text(
                                    "Heart Rate Timeline",
                                    style = MaterialTheme.typography.titleSmall,
                                    fontWeight = FontWeight.SemiBold
                                )
                                Spacer(modifier = Modifier.height(10.dp))

                                Box(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .height(100.dp)
                                        .clip(RoundedCornerShape(8.dp))
                                        .background(Color(0xFF0F1420))
                                ) {
                                    HeartRateSparklineCanvas(
                                        hrPoints = hrTrackpoints,
                                        modifier = Modifier.fillMaxSize()
                                    )
                                }
                            }
                        }
                    }

                    // 7. Training Effect Note
                    FluentCard(modifier = Modifier.fillMaxWidth()) {
                        Column(modifier = Modifier.padding(14.dp)) {
                            Text(
                                "FITNESS BENEFIT · ${recovery.fitnessBenefitTitle.uppercase()}",
                                style = MaterialTheme.typography.labelSmall,
                                fontWeight = FontWeight.Bold,
                                color = MaterialTheme.colorScheme.primary
                            )
                            Spacer(modifier = Modifier.height(4.dp))
                            Text(
                                recovery.fitnessBenefitDescription,
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }

                    // 8. Estimated VO2 Max (Outdoor Runs >= 10 min)
                    vo2Max?.let { est ->
                        FluentCard(modifier = Modifier.fillMaxWidth()) {
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(14.dp),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(
                                        "ESTIMATED VO2 MAX",
                                        style = MaterialTheme.typography.labelSmall,
                                        fontWeight = FontWeight.Bold,
                                        color = est.accentColor
                                    )
                                    Spacer(modifier = Modifier.height(2.dp))
                                    Text(
                                        "${est.rating} aerobic fitness (pace & heart-rate reserve)",
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant
                                    )
                                }
                                Text(
                                    "${est.vo2Max}",
                                    style = MaterialTheme.typography.headlineSmall,
                                    fontWeight = FontWeight.Bold,
                                    color = est.accentColor
                                )
                            }
                        }
                    }
                }

                // ── Bottom Actions Bar ───────────────────────────────────────
                Surface(
                    color = FluentAcrylicCardElevated,
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(16.dp),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        TextButton(
                            onClick = { showDeleteConfirm = true },
                            colors = ButtonDefaults.textButtonColors(contentColor = Color(0xFFEF4444))
                        ) {
                            Icon(Icons.Default.Delete, contentDescription = null, modifier = Modifier.size(16.dp))
                            Spacer(modifier = Modifier.width(4.dp))
                            Text("Delete")
                        }

                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            OutlinedButton(onClick = onExportTcx) {
                                Icon(FluentIcons.Share, contentDescription = null, modifier = Modifier.size(16.dp))
                                Spacer(modifier = Modifier.width(6.dp))
                                Text("Export TCX")
                            }

                            Button(onClick = onDismiss) {
                                Text("Done")
                            }
                        }
                    }
                }
            }
        }
    }

    if (showDeleteConfirm) {
        AlertDialog(
            onDismissRequest = { showDeleteConfirm = false },
            title = { Text("Delete Workout Session?") },
            text = { Text("This will permanently remove this session and all its recorded trackpoints from your local database.") },
            confirmButton = {
                Button(
                    onClick = {
                        showDeleteConfirm = false
                        viewModel.deleteWorkout(session)
                        onDismiss()
                    },
                    colors = ButtonDefaults.buttonColors(containerColor = Color(0xFFEF4444))
                ) {
                    Text("Delete")
                }
            },
            dismissButton = {
                TextButton(onClick = { showDeleteConfirm = false }) {
                    Text("Cancel")
                }
            }
        )
    }
}

// ─────────────────────────────────────────────────────────────────────────────
// CUSTOM CANVAS COMPONENTS (ROUTE MAP & CHARTS)
// ─────────────────────────────────────────────────────────────────────────────

@Composable
private fun WorkoutRouteMapCanvas(
    routeData: WorkoutRouteData,
    modifier: Modifier = Modifier
) {
    Canvas(modifier = modifier) {
        val pts = routeData.normalizedPoints
        if (pts.size < 2) return@Canvas

        val w = size.width
        val h = size.height

        // Subtle background grid lines
        val gridColor = Color(0x15FFFFFF)
        for (i in 1..3) {
            val y = h * (i / 4f)
            drawLine(gridColor, Offset(0f, y), Offset(w, y), strokeWidth = 1f)
            val x = w * (i / 4f)
            drawLine(gridColor, Offset(x, 0f), Offset(x, h), strokeWidth = 1f)
        }

        // Polyline path
        val path = Path()
        path.moveTo(pts[0].x * w, pts[0].y * h)
        for (i in 1 until pts.size) {
            path.lineTo(pts[i].x * w, pts[i].y * h)
        }

        // Draw shadow path
        drawPath(
            path = path,
            color = Color(0x60000000),
            style = Stroke(width = 8f, cap = StrokeCap.Round, join = StrokeJoin.Round)
        )

        // Draw gradient route line
        drawPath(
            path = path,
            brush = Brush.horizontalGradient(
                listOf(EnvoyConnected, EnvoyDistance, EnvoyPrimary)
            ),
            style = Stroke(width = 4.5f, cap = StrokeCap.Round, join = StrokeJoin.Round)
        )

        // Start Pin (Green)
        val startPt = Offset(pts.first().x * w, pts.first().y * h)
        drawCircle(Color(0xFF10B981), radius = 6f, center = startPt)
        drawCircle(Color.White, radius = 2.5f, center = startPt)

        // Finish Pin (Red)
        val endPt = Offset(pts.last().x * w, pts.last().y * h)
        drawCircle(Color(0xFFE81123), radius = 6f, center = endPt)
        drawCircle(Color.White, radius = 2.5f, center = endPt)
    }
}

@Composable
private fun HeartRateSparklineCanvas(
    hrPoints: List<WorkoutTrackpointEntity>,
    modifier: Modifier = Modifier
) {
    Canvas(modifier = modifier) {
        if (hrPoints.size < 2) return@Canvas

        val w = size.width
        val h = size.height
        val hrs = hrPoints.mapNotNull { it.heartRateBpm }
        val minHr = (hrs.minOrNull() ?: 60).coerceAtLeast(40)
        val maxHr = (hrs.maxOrNull() ?: 180).coerceAtLeast(minHr + 20)
        val range = (maxHr - minHr).toFloat().coerceAtLeast(1f)

        val path = Path()
        val fillPath = Path()

        val stepX = w / (hrs.size - 1).toFloat()

        hrs.forEachIndexed { index, bpm ->
            val x = index * stepX
            val y = h - (((bpm - minHr) / range) * (h * 0.8f)) - (h * 0.1f)
            if (index == 0) {
                path.moveTo(x, y)
                fillPath.moveTo(x, h)
                fillPath.lineTo(x, y)
            } else {
                path.lineTo(x, y)
                fillPath.lineTo(x, y)
            }
        }
        fillPath.lineTo(w, h)
        fillPath.close()

        // Gradient fill under curve
        drawPath(
            path = fillPath,
            brush = Brush.verticalGradient(
                listOf(EnvoyHeartRate.copy(alpha = 0.35f), Color.Transparent)
            )
        )

        // HR line
        drawPath(
            path = path,
            color = EnvoyHeartRate,
            style = Stroke(width = 2.5f, cap = StrokeCap.Round, join = StrokeJoin.Round)
        )
    }
}

@Composable
private fun MultiSegmentZoneBar(
    zones: List<HeartRateZoneSummary>,
    modifier: Modifier = Modifier
) {
    Row(modifier = modifier) {
        zones.forEach { z ->
            if (z.percentage > 0) {
                Box(
                    modifier = Modifier
                        .weight(z.percentage.toFloat().coerceAtLeast(1f))
                        .fillMaxHeight()
                        .background(z.zone.color)
                )
            }
        }
    }
}

// ─────────────────────────────────────────────────────────────────────────────
// STAT ITEMS & 2-TIER STAT CARDS
// ─────────────────────────────────────────────────────────────────────────────

@Composable
private fun HeroStatItem(label: String, value: String) {
    Column {
        Text(
            label.uppercase(),
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            fontSize = 10.sp
        )
        Text(
            value,
            style = MaterialTheme.typography.titleMedium,
            fontWeight = FontWeight.Bold
        )
    }
}

@Composable
private fun StatBlockCard(
    label: String,
    value: String,
    subStat1Label: String,
    subStat1Value: String,
    subStat2Label: String,
    subStat2Value: String
) {
    FluentCard(modifier = Modifier.fillMaxWidth()) {
        Column(modifier = Modifier.padding(12.dp)) {
            Text(
                label,
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                fontSize = 10.sp,
                fontWeight = FontWeight.Medium
            )
            Spacer(modifier = Modifier.height(2.dp))
            Text(
                value,
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.Bold
            )
            Spacer(modifier = Modifier.height(8.dp))
            HorizontalDivider(color = FluentStrokeSubtle)
            Spacer(modifier = Modifier.height(6.dp))

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Text(
                    subStat1Label,
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                Text(
                    subStat1Value,
                    style = MaterialTheme.typography.labelSmall,
                    fontWeight = FontWeight.SemiBold
                )
            }
            Spacer(modifier = Modifier.height(2.dp))
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Text(
                    subStat2Label,
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                Text(
                    subStat2Value,
                    style = MaterialTheme.typography.labelSmall,
                    fontWeight = FontWeight.SemiBold
                )
            }
        }
    }
}

@Composable
private fun MetricItem(label: String, value: String) {
    Column {
        Text(
            label,
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
        Text(
            value,
            style = MaterialTheme.typography.bodyMedium,
            fontWeight = FontWeight.SemiBold
        )
    }
}

internal fun fitnessTabFor(tab: Int, generation: BandClass): Int = when (tab) {
    0, 1, 2 -> tab
    3 -> if (generation == BandClass.CARGO) 0 else 3
    else -> 0
}
