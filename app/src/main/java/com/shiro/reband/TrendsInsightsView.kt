@file:Suppress("FunctionName")

package com.shiro.reband

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.TrendingUp
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.patrykandpatrick.vico.compose.axis.horizontal.rememberBottomAxis
import com.patrykandpatrick.vico.compose.axis.vertical.rememberStartAxis
import com.patrykandpatrick.vico.compose.chart.Chart
import com.patrykandpatrick.vico.compose.chart.column.columnChart
import com.patrykandpatrick.vico.compose.chart.line.lineChart
import com.patrykandpatrick.vico.compose.component.shapeComponent
import com.patrykandpatrick.vico.compose.component.textComponent
import com.patrykandpatrick.vico.compose.m3.style.m3ChartStyle
import com.patrykandpatrick.vico.compose.style.ProvideChartStyle
import com.patrykandpatrick.vico.core.axis.AxisItemPlacer
import com.patrykandpatrick.vico.core.chart.decoration.ThresholdLine
import com.patrykandpatrick.vico.core.chart.values.AxisValuesOverrider
import com.patrykandpatrick.vico.core.component.shape.DashedShape
import com.patrykandpatrick.vico.core.component.shape.Shapes
import com.patrykandpatrick.vico.core.entry.entryModelOf
import com.shiro.reband.ui.theme.*
import java.util.Locale
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.roundToInt

/**
 * Compact glanceable highlight card rendered in SummaryTab.
 * Tapping navigates directly to FitnessTab's Trends & Insights pivot.
 */
@Composable
fun SummaryTrendsHighlightCard(
    report: TrendsReport?,
    onOpenTrends: () -> Unit
) {
    FluentCard(
        modifier = Modifier
            .fillMaxWidth()
            .clickable { onOpenTrends() },
        shape = RoundedCornerShape(14.dp)
    ) {
        Column(
            modifier = Modifier.padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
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
                        Icons.AutoMirrored.Filled.TrendingUp,
                        contentDescription = null,
                        tint = EnvoyPrimaryLight,
                        modifier = Modifier.size(20.dp)
                    )
                    Text(
                        "Trends & Insights",
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.SemiBold,
                        color = EnvoyTextPrimary
                    )
                }
                val readinessText = report?.estimates?.readinessScore?.let {
                    "$it · ${report.estimates.readinessLabel}"
                } ?: "View details"
                FluentStatusBadge(
                    text = readinessText,
                    accent = when (report?.estimates?.readinessLabel) {
                        "Optimal", "Good" -> Color(0xFF39BF6F)
                        "Moderate" -> Color(0xFFF79B16)
                        "Recover" -> Color(0xFFE74856)
                        else -> EnvoyPrimaryLight
                    }
                )
            }

            if (report == null) {
                Text(
                    "Sync your Band to see 7-day averages, resting HR trends, Personal Records, and VO₂ Max estimates.",
                    style = MaterialTheme.typography.bodySmall,
                    color = EnvoyTextSecondary
                )
            } else {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    SummaryTrendMiniStat(
                        label = "7d Avg Steps",
                        value = if (report.avgSteps7d > 0) "%,d".format(report.avgSteps7d) else "—"
                    )
                    SummaryTrendMiniStat(
                        label = "7d Sleep",
                        value = if (report.avgSleepHours7d > 0f) "%.1fh".format(report.avgSleepHours7d) else "—"
                    )
                    SummaryTrendMiniStat(
                        label = "Resting HR",
                        value = report.avgRestingHr7d?.let { "$it bpm" } ?: "—"
                    )
                    SummaryTrendMiniStat(
                        label = "Est. VO₂",
                        value = report.estimates.estimatedVo2Max?.toString() ?: "—"
                    )
                }

                val topInsight = report.insights.firstOrNull()
                if (topInsight != null) {
                    Text(
                        text = "${topInsight.title} — ${topInsight.detail}",
                        style = MaterialTheme.typography.bodySmall,
                        color = EnvoyTextSecondary,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            }
        }
    }
}

@Composable
private fun SummaryTrendMiniStat(label: String, value: String) {
    Column(horizontalAlignment = Alignment.Start) {
        Text(
            text = value,
            style = MaterialTheme.typography.titleSmall,
            fontWeight = FontWeight.Bold,
            color = EnvoyTextPrimary
        )
        Text(
            text = label,
            style = MaterialTheme.typography.labelSmall,
            color = EnvoyTextSecondary
        )
    }
}

/**
 * Full Trends & Insights experience hosted inside FitnessTab's "Trends & Insights" pivot.
 */
@Composable
fun TrendsInsightsView(viewModel: BandViewModel) {
    val timeframe by viewModel.selectedTrendsTimeframe.collectAsState()
    val report by viewModel.trendsReport.collectAsState()
    val isLoading by viewModel.isLoadingTrends.collectAsState()
    val userSettings by viewModel.userSettings.collectAsState()

    LaunchedEffect(Unit) {
        if (report == null) {
            viewModel.refreshTrendsData(forceBackfill = false)
        }
    }

    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 8.dp, bottom = 120.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        // 1. Timeframe Selector (Week | Month | Year) + Refresh
        item {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    TrendsTimeframe.entries.forEach { tf ->
                        FilterChip(
                            selected = timeframe == tf,
                            onClick = { viewModel.selectTrendsTimeframe(tf) },
                            label = { Text(tf.label) }
                        )
                    }
                }
                IconButton(
                    onClick = { viewModel.refreshTrendsData(forceBackfill = true) },
                    enabled = !isLoading
                ) {
                    if (isLoading) {
                        CircularProgressIndicator(modifier = Modifier.size(18.dp), strokeWidth = 2.dp)
                    } else {
                        Icon(Icons.Default.Refresh, contentDescription = "Refresh Trends")
                    }
                }
            }
        }

        val currentReport = report
        if (currentReport == null) {
            item {
                FluentCard(modifier = Modifier.fillMaxWidth(), shape = RoundedCornerShape(14.dp)) {
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(24.dp),
                        contentAlignment = Alignment.Center
                    ) {
                        Text(
                            if (isLoading) "Analyzing your Band history..." else "No history available yet. Sync sleep or workouts from your Band.",
                            style = MaterialTheme.typography.bodyMedium,
                            color = EnvoyTextSecondary
                        )
                    }
                }
            }
            return@LazyColumn
        }

        // 2. Recovery Readiness & Estimated VO₂ Max Card
        item {
            FluentCard(modifier = Modifier.fillMaxWidth(), shape = RoundedCornerShape(14.dp)) {
                Column(
                    modifier = Modifier.padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    Text(
                        "Recovery & Fitness Estimates",
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.SemiBold,
                        color = EnvoyTextPrimary
                    )
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        EstimateMetricBox(
                            title = "Readiness",
                            value = currentReport.estimates.readinessScore?.let { "$it/100" } ?: "—",
                            subtitle = currentReport.estimates.readinessLabel,
                            modifier = Modifier.weight(1f)
                        )
                        EstimateMetricBox(
                            title = "Est. VO₂ Max",
                            value = currentReport.estimates.estimatedVo2Max?.toString() ?: "—",
                            subtitle = currentReport.estimates.vo2MaxCategory ?: "Needs resting HR",
                            modifier = Modifier.weight(1f)
                        )
                        EstimateMetricBox(
                            title = "Recovery",
                            value = if (currentReport.estimates.recommendedRecoveryHours > 0) {
                                "${currentReport.estimates.recommendedRecoveryHours}h"
                            } else "Ready",
                            subtitle = "Post-workout est.",
                            modifier = Modifier.weight(1f)
                        )
                    }
                    Text(
                        "Estimates use your Band profile max HR, 30-day resting HR baseline, latest sleep, and recent workout load.",
                        style = MaterialTheme.typography.labelSmall,
                        color = EnvoyTextSecondary
                    )
                }
            }
        }

        // 3. Plain-English Insights
        if (currentReport.insights.isNotEmpty()) {
            item {
                FluentCard(modifier = Modifier.fillMaxWidth(), shape = RoundedCornerShape(14.dp)) {
                    Column(
                        modifier = Modifier.padding(16.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Text(
                            "Key Insights",
                            style = MaterialTheme.typography.titleSmall,
                            fontWeight = FontWeight.SemiBold,
                            color = EnvoyTextPrimary
                        )
                        currentReport.insights.forEach { insight ->
                            val accent = when (insight.tone) {
                                InsightTone.POSITIVE -> Color(0xFF39BF6F)
                                InsightTone.ATTENTION -> Color(0xFFF79B16)
                                InsightTone.NEUTRAL -> EnvoyPrimaryLight
                            }
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clip(RoundedCornerShape(8.dp))
                                    .background(accent.copy(alpha = 0.10f))
                                    .padding(10.dp),
                                verticalAlignment = Alignment.Top,
                                horizontalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                Icon(
                                    imageVector = when (insight.tone) {
                                        InsightTone.POSITIVE -> Icons.Default.CheckCircle
                                        InsightTone.ATTENTION -> Icons.Default.Info
                                        InsightTone.NEUTRAL -> Icons.AutoMirrored.Filled.TrendingUp
                                    },
                                    contentDescription = null,
                                    tint = accent,
                                    modifier = Modifier.size(18.dp)
                                )
                                Column {
                                    Text(
                                        text = insight.title,
                                        style = MaterialTheme.typography.bodyMedium,
                                        fontWeight = FontWeight.SemiBold,
                                        color = EnvoyTextPrimary
                                    )
                                    Text(
                                        text = insight.detail,
                                        style = MaterialTheme.typography.bodySmall,
                                        color = EnvoyTextSecondary
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }

        // 4. Steps Bar Chart (Vico)
        item {
            val stepValues = currentReport.buckets.map { it.steps.toFloat() }
            val stepGoalLine = if (timeframe != TrendsTimeframe.YEAR_12M) userSettings.stepGoal.toFloat() else null
            val stepMaxY = computeNiceCeiling(
                maxVal = maxOf(stepValues.maxOrNull() ?: 0f, stepGoalLine ?: 0f),
                minFloor = 4000f,
                quantum = 2000f
            )
            VicoBarTrendCard(
                title = "Steps (${timeframe.label})",
                subtitle = "Goal: %,d/day · Current streak: %dd · Best: %dd".format(
                    userSettings.stepGoal,
                    currentReport.currentStepStreak,
                    currentReport.longestStepStreak
                ),
                labels = currentReport.buckets.map { it.label },
                values = stepValues,
                accentColor = Color(0xFF00B9F2),
                emptyHint = "No step history recorded for this period.",
                maxY = stepMaxY,
                yValueFormatter = { y -> formatCompactStepsTick(y) },
                goalValue = stepGoalLine,
                goalLabel = stepGoalLine?.let { "Goal ${formatCompactStepsTick(it)}" }
            )
        }

        // 5. Resting Heart Rate Line Chart (Vico)
        item {
            val hrPoints = currentReport.buckets.filter { it.restingHr > 0 }
            val hrValues = hrPoints.map { it.restingHr.toFloat() }
            val hrMinY = ((hrValues.minOrNull() ?: 50f) - 6f).let { (floor(it / 5f) * 5f).coerceAtLeast(35f) }
            val hrMaxY = ((hrValues.maxOrNull() ?: 80f) + 6f).let { (ceil(it / 5f) * 5f).coerceAtLeast(hrMinY + 20f) }
            VicoLineTrendCard(
                title = "Resting Heart Rate (${timeframe.label})",
                subtitle = currentReport.estimates.baselineRestingHr30d?.let { "30-day median baseline: $it bpm" }
                    ?: "Sync sleep or worn HR check-ins to build your baseline",
                labels = hrPoints.map { it.label },
                values = hrValues,
                accentColor = Color(0xFFE74856),
                emptyHint = "Need at least 2 days with resting HR to plot a trend line.",
                minY = hrMinY,
                maxY = hrMaxY,
                yValueFormatter = { y -> "${y.roundToInt()}" }
            )
        }

        // 6. Sleep Duration Bar Chart (Vico)
        item {
            val sleepValues = currentReport.buckets.map { it.sleepHours }
            val sleepGoalHrs = (userSettings.sleepGoalMinutes / 60f).coerceIn(4f, 12f)
            val sleepMaxY = computeNiceCeiling(
                maxVal = maxOf(sleepValues.maxOrNull() ?: 0f, sleepGoalHrs),
                minFloor = 8f,
                quantum = 2f
            )
            VicoBarTrendCard(
                title = "Sleep Duration (${timeframe.label})",
                subtitle = if (currentReport.avgSleepHours7d > 0f) {
                    "7-day avg: %.1f hrs · Goal: %.1f hrs".format(currentReport.avgSleepHours7d, sleepGoalHrs)
                } else "Hours asleep per period",
                labels = currentReport.buckets.map { it.label },
                values = sleepValues,
                accentColor = Color(0xFFA869F9),
                emptyHint = "No sleep sessions recorded for this period.",
                maxY = sleepMaxY,
                yValueFormatter = { y -> "${y.roundToInt()}h" },
                goalValue = sleepGoalHrs,
                goalLabel = "Goal %.0fh".format(Locale.US, sleepGoalHrs)
            )
        }

        // 7. Workout Volume Bar Chart (Vico)
        item {
            val distText = if (userSettings.distanceMetric) {
                "%.1f km".format(currentReport.totalPeriodDistanceMeters / 1000.0)
            } else {
                "%.1f mi".format(currentReport.totalPeriodDistanceMeters / 1609.344)
            }
            val calValues = currentReport.buckets.map { it.workoutCalories.toFloat() }
            val calMaxY = computeNiceCeiling(
                maxVal = calValues.maxOrNull() ?: 0f,
                minFloor = 400f,
                quantum = 200f
            )
            VicoBarTrendCard(
                title = "Workout Calories (${timeframe.label})",
                subtitle = "${currentReport.totalPeriodWorkouts} workouts · $distText · %,d kcal".format(
                    currentReport.totalPeriodWorkoutCalories
                ),
                labels = currentReport.buckets.map { it.label },
                values = calValues,
                accentColor = Color(0xFFF16422),
                emptyHint = "No workouts recorded for this period.",
                maxY = calMaxY,
                yValueFormatter = { y -> "%,d".format(Locale.US, y.roundToInt()) }
            )
        }

        // 8. All-Time Personal Records (2-column grid)
        item {
            FluentCard(modifier = Modifier.fillMaxWidth(), shape = RoundedCornerShape(14.dp)) {
                Column(
                    modifier = Modifier.padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    Text(
                        "All-Time Personal Records",
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.SemiBold,
                        color = EnvoyTextPrimary
                    )
                    currentReport.personalRecords.chunked(2).forEach { pair ->
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(10.dp)
                        ) {
                            pair.forEach { pr ->
                                OutlinedCard(
                                    modifier = Modifier.weight(1f),
                                    shape = RoundedCornerShape(10.dp)
                                ) {
                                    Column(
                                        modifier = Modifier.padding(10.dp),
                                        verticalArrangement = Arrangement.spacedBy(2.dp)
                                    ) {
                                        Text(
                                            text = pr.label,
                                            style = MaterialTheme.typography.labelSmall,
                                            color = EnvoyTextSecondary,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis
                                        )
                                        Text(
                                            text = pr.valueText,
                                            style = MaterialTheme.typography.titleMedium,
                                            fontWeight = FontWeight.Bold,
                                            color = EnvoyTextPrimary,
                                            maxLines = 1
                                        )
                                        Text(
                                            text = pr.detailText,
                                            style = MaterialTheme.typography.labelSmall,
                                            color = EnvoyTextSecondary,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis
                                        )
                                    }
                                }
                            }
                            if (pair.size == 1) {
                                Spacer(modifier = Modifier.weight(1f))
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun EstimateMetricBox(
    title: String,
    value: String,
    subtitle: String,
    modifier: Modifier = Modifier
) {
    Column(modifier = modifier, horizontalAlignment = Alignment.Start) {
        Text(text = title, style = MaterialTheme.typography.labelSmall, color = EnvoyTextSecondary)
        Text(
            text = value,
            style = MaterialTheme.typography.titleLarge,
            fontWeight = FontWeight.Bold,
            color = EnvoyTextPrimary
        )
        Text(
            text = subtitle,
            style = MaterialTheme.typography.labelSmall,
            color = EnvoyPrimaryLight,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
        )
    }
}

private fun computeNiceCeiling(maxVal: Float, minFloor: Float, quantum: Float): Float {
    val target = maxOf(maxVal * 1.08f, minFloor)
    // Round up to a multiple of (quantum * 4) / 4 that divides cleanly into 4 intervals
    val step = maxOf(quantum, ceil(target / 4f / quantum) * quantum)
    return step * 4f
}

private fun formatCompactStepsTick(y: Float): String {
    val n = y.roundToInt()
    return when {
        n == 0 -> "0"
        n >= 1000 && n % 1000 == 0 -> "${n / 1000}k"
        n >= 1000 -> String.format(Locale.US, "%.1fk", n / 1000f)
        else -> "$n"
    }
}

@Composable
private fun VicoBarTrendCard(
    title: String,
    subtitle: String,
    labels: List<String>,
    values: List<Float>,
    accentColor: Color,
    emptyHint: String,
    maxY: Float,
    yValueFormatter: (Float) -> String,
    goalValue: Float? = null,
    goalLabel: String? = null
) {
    FluentCard(modifier = Modifier.fillMaxWidth(), shape = RoundedCornerShape(14.dp)) {
        Column(
            modifier = Modifier.padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Text(title, style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold, color = EnvoyTextPrimary)
            Text(subtitle, style = MaterialTheme.typography.bodySmall, color = EnvoyTextSecondary)

            val hasNonZero = values.any { it > 0f }
            if (values.isEmpty() || !hasNonZero) {
                Text(
                    text = emptyHint,
                    style = MaterialTheme.typography.bodySmall,
                    color = EnvoyTextSecondary,
                    modifier = Modifier.padding(vertical = 16.dp)
                )
            } else {
                val model = remember(values) { entryModelOf(*values.toTypedArray()) }
                val step = (labels.size / 6).coerceAtLeast(1)
                val goalLineColor = EnvoyTextSecondary.copy(alpha = 0.55f)
                val goalDecoration = goalValue?.let { gv ->
                    ThresholdLine(
                        thresholdValue = gv,
                        thresholdLabel = goalLabel ?: "",
                        lineComponent = shapeComponent(
                            shape = DashedShape(
                                shape = Shapes.rectShape,
                                dashLengthDp = 6f,
                                gapLengthDp = 4f
                            ),
                            color = goalLineColor
                        ),
                        labelComponent = textComponent(
                            color = EnvoyTextSecondary,
                            textSize = 10.sp
                        )
                    )
                }
                ProvideChartStyle(
                    chartStyle = m3ChartStyle(entityColors = listOf(accentColor))
                ) {
                    Chart(
                        chart = columnChart(
                            axisValuesOverrider = AxisValuesOverrider.fixed(minY = 0f, maxY = maxY),
                            decorations = listOfNotNull(goalDecoration)
                        ),
                        model = model,
                        startAxis = rememberStartAxis(
                            itemPlacer = AxisItemPlacer.Vertical.default(maxItemCount = 5),
                            valueFormatter = { y, _ -> yValueFormatter(y) }
                        ),
                        bottomAxis = rememberBottomAxis(
                            valueFormatter = { x, _ ->
                                val idx = x.toInt()
                                if (idx in labels.indices && (idx % step == 0 || idx == labels.lastIndex)) {
                                    labels[idx]
                                } else ""
                            }
                        ),
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(185.dp)
                    )
                }
            }
        }
    }
}

@Composable
private fun VicoLineTrendCard(
    title: String,
    subtitle: String,
    labels: List<String>,
    values: List<Float>,
    accentColor: Color,
    emptyHint: String,
    minY: Float,
    maxY: Float,
    yValueFormatter: (Float) -> String
) {
    FluentCard(modifier = Modifier.fillMaxWidth(), shape = RoundedCornerShape(14.dp)) {
        Column(
            modifier = Modifier.padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Text(title, style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold, color = EnvoyTextPrimary)
            Text(subtitle, style = MaterialTheme.typography.bodySmall, color = EnvoyTextSecondary)

            if (values.size < 2) {
                Text(
                    text = emptyHint,
                    style = MaterialTheme.typography.bodySmall,
                    color = EnvoyTextSecondary,
                    modifier = Modifier.padding(vertical = 16.dp)
                )
            } else {
                val model = remember(values) { entryModelOf(*values.toTypedArray()) }
                val step = (labels.size / 6).coerceAtLeast(1)
                ProvideChartStyle(
                    chartStyle = m3ChartStyle(entityColors = listOf(accentColor))
                ) {
                    Chart(
                        chart = lineChart(
                            axisValuesOverrider = AxisValuesOverrider.fixed(minY = minY, maxY = maxY)
                        ),
                        model = model,
                        startAxis = rememberStartAxis(
                            itemPlacer = AxisItemPlacer.Vertical.default(maxItemCount = 5),
                            valueFormatter = { y, _ -> yValueFormatter(y) }
                        ),
                        bottomAxis = rememberBottomAxis(
                            valueFormatter = { x, _ ->
                                val idx = x.toInt()
                                if (idx in labels.indices && (idx % step == 0 || idx == labels.lastIndex)) {
                                    labels[idx]
                                } else ""
                            }
                        ),
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(185.dp)
                    )
                }
            }
        }
    }
}
