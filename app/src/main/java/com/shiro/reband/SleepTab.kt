@file:Suppress("FunctionName")

package com.shiro.reband

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.BarChart
import androidx.compose.material.icons.filled.Visibility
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
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.shiro.reband.ui.theme.*
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlin.math.abs
import kotlin.math.roundToInt

private enum class SleepChartTab { STAGES, HEART_RATE, SKIN_TEMP }

private data class SleepSessionComputedData(
    val sessionKey: Long,
    val baseline: SleepPersonalBaseline?,
    val coverage: SleepDataCoverage,
    val skinTemp: NocturnalSkinTemperature?,
    val classicHypnogram: ClassicSleepHypnogram,
    val hasRecordedStages: Boolean,
    val enhancedBlocks: List<SleepStageBlock>,
    val recordedHr: List<BandSleepSampleEntity>,
    val hrSamples: List<BandSleepSampleEntity>,
    val isCandidateHrOnly: Boolean,
    val stageSummary: ReconciledSleepStageSummary
)

private fun computeSleepSessionData(
    session: BandSleepSessionEntity,
    week: List<BandSleepSessionEntity>,
    samples: List<BandSleepSampleEntity>,
    rawObservations: List<BandRawObservationEntity>
): SleepSessionComputedData {
    val baseline = computeSleepPersonalBaseline(session, week)
    val coverage = computeSleepDataCoverage(session, samples, rawObservations)
    val skinTemp = computeNocturnalSkinTemperature(session, rawObservations)
    val classicHypnogram = classicSleepHypnogram(session, rawObservations, samples)
    val recordedIntervals = recordedStageIntervals(session, samples)
    val windowedTimeline = SleepAnalysisEngine.buildTimeline(session, rawObservations, samples, allowArchiveCandidates = true)
    val windowedBlocks = if (windowedTimeline.isNotEmpty()) {
        SleepAnalysisEngine.classifyStages(windowedTimeline, session)
    } else {
        emptyList()
    }
    val preview = estimateExperimentalArchiveStagePreview(session, samples, rawObservations)
    val hasRecordedStages = hasKnownRecordedStages(recordedIntervals)
    val enhancedBlocks = when {
        hasRecordedStages -> recordedIntervals.map { interval ->
            SleepStageBlock(
                stage = interval.stage,
                startTime = interval.startTime,
                endTime = interval.endTime,
                durationMinutes = ((interval.endTime - interval.startTime) / 60_000.0).coerceAtLeast(0.5),
                avgHeartRate = null, minHeartRate = null, maxHeartRate = null,
                avgHrvRmssd = null, totalMotionSteps = 0, avgQualityScore = null,
                modelVersion = "RECORDED_OBSERVATION"
            )
        }
        windowedBlocks.isNotEmpty() -> windowedBlocks
        preview.intervals.isNotEmpty() -> preview.intervals.map { interval ->
            SleepStageBlock(
                stage = interval.stage,
                startTime = interval.startTime,
                endTime = interval.endTime,
                durationMinutes = (interval.endTime - interval.startTime) / 60_000.0,
                avgHeartRate = null, minHeartRate = null, maxHeartRate = null,
                avgHrvRmssd = null, totalMotionSteps = 0, avgQualityScore = null,
                modelVersion = interval.modelVersion
            )
        }
        else -> emptyList()
    }
    val recordedHr = recordedHeartRateSamples(session, samples)
    val candidateHr = experimentalArchiveHeartRateSamples(session, samples, rawObservations)
    val hrSamples = if (recordedHr.isNotEmpty()) recordedHr else candidateHr
    val isCandidateHrOnly = recordedHr.isEmpty() && candidateHr.isNotEmpty()
    val stageSummary = reconcileSleepStagesWithSummary(session = session, samples = samples, allowLocalEstimation = false)
    return SleepSessionComputedData(
        sessionKey = session.startTime,
        baseline = baseline,
        coverage = coverage,
        skinTemp = skinTemp,
        classicHypnogram = classicHypnogram,
        hasRecordedStages = hasRecordedStages,
        enhancedBlocks = enhancedBlocks,
        recordedHr = recordedHr,
        hrSamples = hrSamples,
        isCandidateHrOnly = isCandidateHrOnly,
        stageSummary = stageSummary
    )
}

private val MsHealthPurpleTop = Color(0xFF6B33A8)
private val MsHealthPurpleMid = Color(0xFF5C2D91)
private val MsHealthPurpleDeep = Color(0xFF5B3CC4)
private val MsHealthAwakeCoral = Color(0xFFE81123)
private val MsHealthLightPurple = Color(0xFF744DA9)

private val LocalSleepUnits = compositionLocalOf { BandUserSettings() }

@Composable
fun SleepTab(viewModel: BandViewModel) {
    val userSettings by viewModel.userSettings.collectAsState()
    CompositionLocalProvider(LocalSleepUnits provides userSettings) {
        SleepTabContent(viewModel)
    }
}

@Composable
private fun SleepTabContent(viewModel: BandViewModel) {
    val connected by viewModel.isConnected.collectAsState()
    val monitor by viewModel.sleepMonitorState.collectAsState()
    val fetching by viewModel.isFetchingBandSleep.collectAsState()
    val fetchStatus by viewModel.bandSleepFetchStatus.collectAsState()
    val sessions by viewModel.bandSleepSessions.collectAsState()
    val samples by viewModel.sleepSessionSamples.collectAsState()
    val rawObservations by viewModel.sleepSessionRawObservations.collectAsState()
    val summaryConflictCount by viewModel.sleepSummaryConflictCount.collectAsState()
    val deviceAddress by viewModel.currentDeviceAddress.collectAsState()
    val importing by viewModel.isSleepImporting.collectAsState()
    val progress by viewModel.sleepImportProgress.collectAsState()
    val importStatus by viewModel.sleepImportStatus.collectAsState()
    val ranges by viewModel.sleepArchiveRanges.collectAsState()
    val exporting by viewModel.isSleepExporting.collectAsState()
    val exportStatus by viewModel.sleepExportStatus.collectAsState()
    val userSettings by viewModel.userSettings.collectAsState()

    var showWeek by rememberSaveable { mutableStateOf(false) }
    val appContext = androidx.compose.ui.platform.LocalContext.current
    val defaultModeName = remember(appContext) {
        BandBleService.getPrefs(appContext).getString(
            BandBleService.PREF_DEFAULT_SLEEP_VIEW,
            SleepAssessmentMode.CLASSIC.name
        ) ?: SleepAssessmentMode.CLASSIC.name
    }
    var modeName by rememberSaveable(defaultModeName) { mutableStateOf(defaultModeName) }
    val mode = remember(modeName) {
        SleepAssessmentMode.entries.firstOrNull { it.name == modeName } ?: SleepAssessmentMode.CLASSIC
    }
    var showDataDrawer by rememberSaveable { mutableStateOf(false) }
    var dismissedStatusMessage by remember { mutableStateOf<String?>(null) }

    var selectedStart by remember(deviceAddress) { mutableStateOf<Long?>(null) }
    val verified = sessions.filter(::isVerifiedSleepSession).sortedByDescending { it.startTime }
    val selected = verified.find { it.startTime == selectedStart } ?: verified.firstOrNull()
    var exportAddress by rememberSaveable { mutableStateOf<String?>(null) }
    var exportSessionStart by rememberSaveable { mutableStateOf<Long?>(null) }
    val exportLauncher = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/zip")) { uri ->
        val address = exportAddress
        val start = exportSessionStart
        exportAddress = null
        exportSessionStart = null
        if (uri != null && address != null) viewModel.exportRawSleepData(uri, address, start)
    }

    val week = recentSleepSessions(verified)
    val computedDataState by produceState<SleepSessionComputedData?>(
        initialValue = null,
        selected,
        week,
        samples,
        rawObservations
    ) {
        val currentSession = selected
        if (currentSession == null) {
            value = null
        } else {
            value = withContext(Dispatchers.Default) {
                computeSleepSessionData(currentSession, week, samples, rawObservations)
            }
        }
    }
    val activeComputed = computedDataState?.takeIf { it.sessionKey == selected?.startTime }
    val baseline = activeComputed?.baseline
    val coverage = activeComputed?.coverage
    val skinTemp = activeComputed?.skinTemp
    val calendarWeek = remember(selected?.endTime, verified) {
        selected?.let {
            val date = Instant.ofEpochMilli(it.endTime).atZone(ZoneId.systemDefault()).toLocalDate()
            computeSleepCalendarWeek(date, verified)
        } ?: emptyList()
    }
    val consistencySummary = remember(verified, userSettings.sleepGoalMinutes) {
        computeSleepConsistency(verified, userSettings.sleepGoalMinutes)
    }

    LaunchedEffect(deviceAddress, selected?.deviceKey, selected?.startTime, selected?.endTime) {
        viewModel.loadSleepSessionTimeline(selected)
    }

    val isSyncing = fetching || importing
    val activeBannerMessage = when {
        fetching -> fetchStatus ?: "Syncing sleep summary…"
        importing -> progress?.let { p ->
            if (p.totalBytes > 0L) {
                "Importing history · %.1f / %.1f MB (%d / %d chunks)".format(
                    Locale.US,
                    p.bytesRead / (1024f * 1024f),
                    p.totalBytes / (1024f * 1024f),
                    p.completedChunks,
                    p.totalChunks
                )
            } else {
                "Importing history · ${p.completedChunks} / ${p.totalChunks} chunks"
            }
        } ?: "Importing recorded sleep history…"
        else -> importStatus ?: fetchStatus
    }
    val showBanner = isSyncing || (!activeBannerMessage.isNullOrBlank() && activeBannerMessage != dismissedStatusMessage)

    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 2.dp, bottom = 112.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        // ── 1. Microsoft Fluent Pivot & Top Command Row ───────────────────────
        item {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Row(horizontalArrangement = Arrangement.spacedBy(20.dp)) {
                    FluentPivotTab("Night", selected = !showWeek) { showWeek = false }
                    FluentPivotTab("Week", selected = showWeek) { showWeek = true }
                }

                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    SleepModeSegmentedPill(
                        mode = mode,
                        onSelect = { modeName = it.name }
                    )
                    TextButton(
                        onClick = {
                            dismissedStatusMessage = null
                            viewModel.syncBandSleepData()
                        },
                        enabled = connected && !isSyncing,
                        contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp)
                    ) {
                        if (isSyncing) {
                            CircularProgressIndicator(
                                modifier = Modifier.size(14.dp),
                                strokeWidth = 2.dp,
                                color = EnvoyPrimaryLight
                            )
                        } else {
                            Icon(
                                FluentIcons.Refresh,
                                contentDescription = "Sync sleep",
                                tint = if (connected) EnvoyPrimaryLight else EnvoyTextMuted,
                                modifier = Modifier.size(16.dp)
                            )
                        }
                        Spacer(Modifier.width(5.dp))
                        Text(
                            if (isSyncing) "Syncing" else "Sync",
                            style = MaterialTheme.typography.labelMedium,
                            fontWeight = FontWeight.SemiBold,
                            color = if (connected || isSyncing) EnvoyPrimaryLight else EnvoyTextMuted
                        )
                    }
                }
            }
        }

        // ── 2. Transient Fluent InfoBar (Active Sync / Status / Conflicts) ────
        if (showBanner || summaryConflictCount > 0) {
            item {
                FluentCard(shape = RoundedCornerShape(12.dp)) {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 14.dp, vertical = 10.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        if (showBanner && activeBannerMessage != null) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(10.dp)
                            ) {
                                Icon(
                                    imageVector = if (isSyncing) FluentIcons.Download else FluentIcons.Info,
                                    contentDescription = null,
                                    tint = EnvoyPrimaryLight,
                                    modifier = Modifier.size(16.dp)
                                )
                                Text(
                                    text = activeBannerMessage,
                                    style = MaterialTheme.typography.bodySmall,
                                    color = EnvoyTextSecondary,
                                    modifier = Modifier.weight(1f)
                                )
                                if (!isSyncing) {
                                    IconButton(
                                        onClick = { dismissedStatusMessage = activeBannerMessage },
                                        modifier = Modifier.size(24.dp)
                                    ) {
                                        Icon(
                                            FluentIcons.Close,
                                            contentDescription = "Dismiss",
                                            tint = EnvoyTextMuted,
                                            modifier = Modifier.size(14.dp)
                                        )
                                    }
                                }
                            }
                        }

                        if (isSyncing) {
                            val fraction = progress?.takeIf { importing && it.totalBytes > 0L }?.let {
                                (it.bytesRead.toFloat() / it.totalBytes.toFloat()).coerceIn(0f, 1f)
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

                        if (summaryConflictCount > 0) {
                            Text(
                                "$summaryConflictCount conflicting archive summaries retained; verified Band summary is shown.",
                                style = MaterialTheme.typography.labelSmall,
                                color = EnvoyWarning
                            )
                        }
                    }
                }
            }
        }

        // ── 3. Main Content: Week Pivot vs Night Pivot ────────────────────────
        if (showWeek) {
            item {
                SleepWeekOverviewCard(week = week, mode = mode)
            }
            if (week.isNotEmpty()) {
                item {
                    Text(
                        "Recorded nights",
                        style = MaterialTheme.typography.labelLarge,
                        fontWeight = FontWeight.SemiBold,
                        color = EnvoyTextSecondary,
                        modifier = Modifier.padding(top = 4.dp, start = 2.dp)
                    )
                }
                items(week, key = { "${it.deviceKey}:${it.startTime}" }) { session ->
                    SleepWeekSessionRow(
                        session = session,
                        mode = mode,
                        onClick = {
                            selectedStart = session.startTime
                            showWeek = false
                        }
                    )
                }
            }
        } else if (selected == null) {
            item {
                SleepEmptyStateCard(
                    connected = connected,
                    isSyncing = isSyncing,
                    onSync = { viewModel.syncBandSleepData() }
                )
            }
        } else {
            if (calendarWeek.isNotEmpty()) {
                item {
                    SleepCalendarBar(
                        calendarWeek = calendarWeek,
                        onSelectDay = { day -> day.session?.let { selectedStart = it.startTime } }
                    )
                }
            }

            // Hero Summary Card (Microsoft Health Purple Gradient + Fluent Glass)
            item {
                SleepHeroCard(
                    session = selected,
                    mode = mode,
                    baseline = baseline
                )
            }

            // Unified Interactive Chart Card (Moon Stages / Heart Rate / Skin Temp)
            item {
                SleepTimelineChartCard(
                    session = selected,
                    computed = activeComputed,
                    mode = mode,
                    connected = connected,
                    isSyncing = isSyncing,
                    onSyncHistory = { viewModel.importBandSleepHistory() }
                )
            }

            // Clean Microsoft Health 2-Column Metrics Card (with inline baseline deltas in Enhanced)
            item {
                SleepMetricsGridCard(
                    session = selected,
                    computed = activeComputed,
                    baseline = baseline,
                    coverage = coverage,
                    consistency = consistencySummary,
                    mode = mode
                )
            }
        }

        // ── 4. Progressive Disclosure: Recording, Archive & Export Drawer ─────
        item {
            SleepDataAndRecordingDrawer(
                expanded = showDataDrawer,
                onToggleExpanded = { showDataDrawer = !showDataDrawer },
                connected = connected,
                isSyncing = isSyncing,
                clearBandLogsAfterSync = userSettings.clearBandLogsAfterSync,
                onToggleClearBandLogsAfterSync = { viewModel.updateClearBandLogsAfterSync(it) },
                rangesCount = ranges.size,
                selected = selected,
                coverage = coverage,
                exporting = exporting,
                exportStatus = exportStatus,
                canExport = deviceAddress != null && ranges.isNotEmpty() && !isSyncing && !exporting && exportAddress == null,
                onImportHistory = {
                    dismissedStatusMessage = null
                    viewModel.importBandSleepHistory()
                },
                onExport = {
                    exportAddress = deviceAddress
                    exportSessionStart = selected?.startTime
                    val date = Instant.ofEpochMilli(selected?.endTime ?: System.currentTimeMillis())
                        .atZone(ZoneId.systemDefault())
                        .format(SLEEP_EXPORT_FILE_FORMAT)
                    exportLauncher.launch("band-sleep-raw-$date.zip")
                }
            )
        }
    }
}

// ─── TOP CONTROLS ─────────────────────────────────────────────────────────────

@Composable
private fun SleepModeSegmentedPill(
    mode: SleepAssessmentMode,
    onSelect: (SleepAssessmentMode) -> Unit
) {
    Surface(
        shape = RoundedCornerShape(8.dp),
        color = Color.White.copy(alpha = 0.05f),
        border = BorderStroke(1.dp, FluentStrokeSubtle)
    ) {
        Row(modifier = Modifier.padding(2.dp)) {
            SleepAssessmentMode.entries.forEach { candidate ->
                val selected = mode == candidate
                Box(
                    modifier = Modifier
                        .clip(RoundedCornerShape(6.dp))
                        .background(if (selected) EnvoyPrimary.copy(alpha = 0.28f) else Color.Transparent)
                        .clickable { onSelect(candidate) }
                        .padding(horizontal = 9.dp, vertical = 4.dp),
                    contentAlignment = Alignment.Center
                ) {
                    Text(
                        text = candidate.title,
                        style = MaterialTheme.typography.labelSmall,
                        fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal,
                        color = if (selected) Color.White else EnvoyTextSecondary
                    )
                }
            }
        }
    }
}

// ─── EMPTY STATE ──────────────────────────────────────────────────────────────

@Composable
private fun SleepEmptyStateCard(
    connected: Boolean,
    isSyncing: Boolean,
    onSync: () -> Unit
) {
    FluentCard(shape = RoundedCornerShape(12.dp)) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(20.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                Box(
                    modifier = Modifier
                        .size(44.dp)
                        .clip(RoundedCornerShape(10.dp))
                        .background(MsHealthPurpleMid.copy(alpha = 0.35f)),
                    contentAlignment = Alignment.Center
                ) {
                    Icon(FluentIcons.Bedtime, null, tint = EnvoyPrimaryLight, modifier = Modifier.size(24.dp))
                }
                Column {
                    Text(
                        "No sleep session synced yet",
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.SemiBold,
                        color = EnvoyTextPrimary
                    )
                    Text(
                        if (connected) "Ready to sync from your Band" else "Connect your Band to sync",
                        style = MaterialTheme.typography.bodySmall,
                        color = if (connected) EnvoyConnected else EnvoyTextMuted
                    )
                }
            }
            Text(
                "Record a night using the Sleep tile on your Band, end the session when you wake up, then tap Sync sleep to import your summary and timeline.",
                style = MaterialTheme.typography.bodySmall,
                color = EnvoyTextSecondary
            )
            Button(
                onClick = onSync,
                enabled = connected && !isSyncing,
                shape = RoundedCornerShape(8.dp)
            ) {
                Icon(FluentIcons.Refresh, null, modifier = Modifier.size(16.dp))
                Spacer(Modifier.width(8.dp))
                Text(if (isSyncing) "Syncing sleep…" else "Sync sleep")
            }
        }
    }
}

// ─── 7-DAY CALENDAR STRIP ─────────────────────────────────────────────────────

@Composable
private fun SleepCalendarBar(
    calendarWeek: List<SleepCalendarDay>,
    onSelectDay: (SleepCalendarDay) -> Unit,
    modifier: Modifier = Modifier
) {
    FluentCard(
        modifier = modifier.fillMaxWidth(),
        shape = RoundedCornerShape(12.dp)
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 8.dp, vertical = 10.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            calendarWeek.forEach { day ->
                val hasSession = day.session != null
                val isSelected = day.isSelected
                val score = day.score
                val ringColor = scoreColor(score)

                Column(
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(4.dp),
                    modifier = Modifier
                        .clip(RoundedCornerShape(10.dp))
                        .background(if (isSelected) Color.White.copy(alpha = 0.06f) else Color.Transparent)
                        .clickable(enabled = hasSession) { onSelectDay(day) }
                        .padding(horizontal = 5.dp, vertical = 4.dp)
                ) {
                    Text(
                        text = day.dayOfWeekShort.take(3),
                        style = MaterialTheme.typography.labelSmall,
                        fontWeight = if (isSelected) FontWeight.SemiBold else FontWeight.Normal,
                        color = if (isSelected) Color.White else EnvoyTextMuted
                    )

                    Box(
                        modifier = Modifier.size(34.dp),
                        contentAlignment = Alignment.Center
                    ) {
                        Canvas(modifier = Modifier.fillMaxSize()) {
                            val strokeWidth = 2.2.dp.toPx()
                            val radius = (size.minDimension - strokeWidth) / 2f
                            val center = Offset(size.width / 2f, size.height / 2f)

                            if (hasSession) {
                                drawCircle(
                                    color = ringColor.copy(alpha = 0.22f),
                                    radius = radius,
                                    center = center,
                                    style = Stroke(width = strokeWidth)
                                )
                                drawArc(
                                    color = ringColor,
                                    startAngle = -90f,
                                    sweepAngle = ((score ?: 0) * 3.6f).coerceIn(18f, 360f),
                                    useCenter = false,
                                    topLeft = Offset(strokeWidth / 2f, strokeWidth / 2f),
                                    size = Size(size.width - strokeWidth, size.height - strokeWidth),
                                    style = Stroke(width = strokeWidth, cap = StrokeCap.Round)
                                )
                            } else {
                                drawCircle(
                                    color = Color.White.copy(alpha = 0.06f),
                                    radius = radius,
                                    center = center,
                                    style = Stroke(width = 1.dp.toPx())
                                )
                            }

                            if (isSelected) {
                                drawCircle(
                                    color = EnvoyPrimary.copy(alpha = 0.28f),
                                    radius = radius - 2.dp.toPx(),
                                    center = center
                                )
                            }
                        }

                        Text(
                            text = "${day.dayOfMonth}",
                            style = MaterialTheme.typography.labelMedium,
                            fontWeight = if (isSelected) FontWeight.Bold else FontWeight.Medium,
                            color = when {
                                isSelected -> Color.White
                                hasSession -> EnvoyTextPrimary
                                else -> EnvoyTextMuted
                            }
                        )
                    }

                    Box(
                        modifier = Modifier
                            .size(width = 12.dp, height = 2.dp)
                            .background(
                                color = if (isSelected) EnvoyPrimaryLight else Color.Transparent,
                                shape = CircleShape
                            )
                    )
                }
            }
        }
    }
}

// ─── MICROSOFT HEALTH × FLUENT 2 HERO CARD ────────────────────────────────────

@Composable
private fun SleepHeroCard(
    session: BandSleepSessionEntity,
    mode: SleepAssessmentMode,
    baseline: SleepPersonalBaseline?
) {
    val breakdown = remember(session) {
        val isAutoDetected = session.summarySource == AutoSleepSessionDetector.AUTO_DETECTED_SLEEP_SOURCE
        val effectiveWakeups = if (!isAutoDetected) {
            session.timesWokeUp
        } else {
            // Auto-detected sensor-log sessions count brief 30s movement blips as wakeups;
            // scale down to sustained awakening equivalents so continuity isn't zeroed out.
            ((session.timesWokeUp + 1) / 3).coerceAtMost(session.timesWokeUp)
        }
        estimatedSleepScoreBreakdown(
            session.timeAsleepSeconds,
            session.durationSeconds,
            session.sleepEfficiency,
            effectiveWakeups
        )
    }
    var showBreakdown by rememberSaveable(session.startTime) { mutableStateOf(false) }
    val scoreTierColor = scoreColor(breakdown?.totalScore)

    FluentCard(shape = RoundedCornerShape(12.dp)) {
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .padding(16.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(
                    modifier = Modifier.weight(1f),
                    verticalArrangement = Arrangement.spacedBy(2.dp)
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Text(
                            text = sleepDate(session.endTime),
                            style = MaterialTheme.typography.labelMedium,
                            fontWeight = FontWeight.Medium,
                            color = Color.White.copy(alpha = 0.88f)
                        )
                        if (mode == SleepAssessmentMode.ENHANCED && breakdown != null) {
                            Surface(
                                shape = RoundedCornerShape(4.dp),
                                color = Color.Black.copy(alpha = 0.28f),
                                border = BorderStroke(1.dp, scoreTierColor.copy(alpha = 0.55f))
                            ) {
                                Text(
                                    breakdown.ratingLabel,
                                    modifier = Modifier.padding(horizontal = 6.dp, vertical = 1.dp),
                                    style = MaterialTheme.typography.labelSmall,
                                    fontWeight = FontWeight.SemiBold,
                                    color = scoreTierColor
                                )
                            }
                        }
                    }

                    Spacer(Modifier.height(2.dp))
                    Text(
                        text = "Actual sleep",
                        style = MaterialTheme.typography.labelSmall,
                        color = Color.White.copy(alpha = 0.72f)
                    )
                    Text(
                        text = sleepDuration(session.timeAsleepSeconds),
                        style = MaterialTheme.typography.displayMedium,
                        fontWeight = FontWeight.Light,
                        color = Color.White
                    )
                    Spacer(Modifier.height(2.dp))
                    Text(
                        text = "${sleepClock(session.startTime)} – ${sleepClock(session.endTime)}  ·  ${session.sleepEfficiency}% efficiency",
                        style = MaterialTheme.typography.bodySmall,
                        color = Color.White.copy(alpha = 0.85f)
                    )
                }

                Spacer(Modifier.width(12.dp))

                if (mode == SleepAssessmentMode.ENHANCED) {
                    Column(
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(4.dp)
                    ) {
                        RadialSleepScoreGauge(
                            score = breakdown?.totalScore,
                            scoreTierColor = scoreTierColor,
                            modifier = Modifier.size(84.dp)
                        )
                        baseline?.scoreDelta?.takeIf { baseline.sessionCount >= 2 }?.let { delta ->
                            val sign = if (delta >= 0) "+" else ""
                            Text(
                                "$sign$delta vs 7d",
                                style = MaterialTheme.typography.labelSmall,
                                fontWeight = FontWeight.SemiBold,
                                color = if (delta >= 0) Color(0xFF86EFAC) else Color(0xFFFCA5A5)
                            )
                        }
                    }
                } else {
                    Column(
                        horizontalAlignment = Alignment.End,
                        verticalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Icon(
                            FluentIcons.BedtimeFilled,
                            contentDescription = "Sleep",
                            tint = Color.White.copy(alpha = 0.92f),
                            modifier = Modifier.size(44.dp)
                        )
                        if (session.restingHeartRate > 0) {
                            Surface(
                                shape = RoundedCornerShape(6.dp),
                                color = Color.Black.copy(alpha = 0.28f)
                            ) {
                                Text(
                                    "♥ ${session.restingHeartRate} bpm",
                                    modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp),
                                    style = MaterialTheme.typography.labelSmall,
                                    color = Color.White
                                )
                            }
                        }
                    }
                }
            }
        }

        // Enhanced compact inline score breakdown expander (keeps above-the-fold clean!)
        if (mode == SleepAssessmentMode.ENHANCED && breakdown != null) {
            Column(modifier = Modifier.fillMaxWidth()) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clickable { showBreakdown = !showBreakdown }
                        .padding(horizontal = 16.dp, vertical = 10.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = "Score breakdown · Duration ${breakdown.durationPoints}/${breakdown.maxDurationPoints} · Eff ${breakdown.efficiencyPoints}/${breakdown.maxEfficiencyPoints} · Cont ${breakdown.wakeupPoints}/${breakdown.maxWakeupPoints}",
                        style = MaterialTheme.typography.labelSmall,
                        color = EnvoyTextSecondary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f)
                    )
                    Icon(
                        imageVector = if (showBreakdown) FluentIcons.ExpandLess else FluentIcons.ExpandMore,
                        contentDescription = if (showBreakdown) "Collapse breakdown" else "Expand breakdown",
                        tint = EnvoyTextMuted,
                        modifier = Modifier.size(18.dp)
                    )
                }

                AnimatedVisibility(
                    visible = showBreakdown,
                    enter = expandVertically() + fadeIn(),
                    exit = shrinkVertically() + fadeOut()
                ) {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(start = 16.dp, end = 16.dp, bottom = 14.dp),
                        verticalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        HorizontalDivider(color = FluentStrokeSubtle)
                        ScoreComponentRow(
                            label = "Sleep duration (${sleepDuration(session.timeAsleepSeconds)} / 8h target)",
                            points = breakdown.durationPoints,
                            maxPoints = breakdown.maxDurationPoints
                        )
                        ScoreComponentRow(
                            label = "Sleep efficiency (${session.sleepEfficiency}%)",
                            points = breakdown.efficiencyPoints,
                            maxPoints = breakdown.maxEfficiencyPoints
                        )
                        ScoreComponentRow(
                            label = "Sleep continuity (${session.timesWokeUp} wakeups)",
                            points = breakdown.wakeupPoints,
                            maxPoints = breakdown.maxWakeupPoints
                        )
                        Text(
                            "Local Band score estimate (not a clinical metric).",
                            style = MaterialTheme.typography.labelSmall,
                            color = EnvoyTextMuted
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun RadialSleepScoreGauge(
    score: Int?,
    scoreTierColor: Color,
    modifier: Modifier = Modifier
) {
    Box(modifier = modifier, contentAlignment = Alignment.Center) {
        Canvas(modifier = Modifier.fillMaxSize()) {
            val strokeWidth = 7.dp.toPx()
            val arcSize = Size(size.width - strokeWidth, size.height - strokeWidth)
            val topLeft = Offset(strokeWidth / 2f, strokeWidth / 2f)
            val startAngle = 135f
            val totalSweep = 270f

            drawArc(
                color = Color.White.copy(alpha = 0.16f),
                startAngle = startAngle,
                sweepAngle = totalSweep,
                useCenter = false,
                topLeft = topLeft,
                size = arcSize,
                style = Stroke(width = strokeWidth, cap = StrokeCap.Round)
            )

            if (score != null && score > 0) {
                val progressSweep = (score / 100f).coerceIn(0f, 1f) * totalSweep
                drawArc(
                    color = scoreTierColor,
                    startAngle = startAngle,
                    sweepAngle = progressSweep,
                    useCenter = false,
                    topLeft = topLeft,
                    size = arcSize,
                    style = Stroke(width = strokeWidth, cap = StrokeCap.Round)
                )
            }
        }
        Column(horizontalAlignment = Alignment.CenterHorizontally) {
            Text(
                text = score?.toString() ?: "—",
                style = MaterialTheme.typography.headlineSmall,
                fontWeight = FontWeight.SemiBold,
                color = Color.White
            )
            Text(
                text = "Score",
                style = MaterialTheme.typography.labelSmall,
                color = Color.White.copy(alpha = 0.72f)
            )
        }
    }
}

@Composable
private fun ScoreComponentRow(label: String, points: Int, maxPoints: Int) {
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
            Text(label, style = MaterialTheme.typography.bodySmall, color = EnvoyTextSecondary)
            Text(
                "$points / $maxPoints",
                style = MaterialTheme.typography.labelSmall,
                fontWeight = FontWeight.SemiBold,
                color = EnvoyTextPrimary
            )
        }
        LinearProgressIndicator(
            progress = { (points.toFloat() / maxPoints.coerceAtLeast(1).toFloat()).coerceIn(0f, 1f) },
            modifier = Modifier
                .fillMaxWidth()
                .height(4.dp)
                .clip(RoundedCornerShape(2.dp)),
            color = EnvoyPrimaryLight,
            trackColor = EnvoySurfaceVariant
        )
    }
}

// ─── UNIFIED TIMELINE CHART CARD (STAGES / HEART RATE / SKIN TEMP) ───────────

@Composable
private fun SleepTimelineChartCard(
    session: BandSleepSessionEntity,
    computed: SleepSessionComputedData?,
    mode: SleepAssessmentMode,
    connected: Boolean,
    isSyncing: Boolean,
    onSyncHistory: () -> Unit
) {
    var activeChart by rememberSaveable { mutableStateOf(SleepChartTab.STAGES) }
    val skinTemp = computed?.skinTemp
    val coverage = computed?.coverage
    val hasSkinTemp = mode == SleepAssessmentMode.ENHANCED && skinTemp != null
    LaunchedEffect(hasSkinTemp) {
        if (!hasSkinTemp && activeChart == SleepChartTab.SKIN_TEMP) {
            activeChart = SleepChartTab.STAGES
        }
    }

    var scrubFractionX by remember(session.startTime, session.endTime) { mutableStateOf<Float?>(null) }

    FluentCard(shape = RoundedCornerShape(12.dp)) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            // Microsoft Health Moon / Heart / Temp switcher + time pills on separate rows so pills never wrap
            Column(
                modifier = Modifier.fillMaxWidth(),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    ChartModeButton(
                        icon = FluentIcons.Bedtime,
                        label = "Stages",
                        selected = activeChart == SleepChartTab.STAGES,
                        activeColor = MsHealthPurpleMid,
                        onClick = { activeChart = SleepChartTab.STAGES }
                    )
                    ChartModeButton(
                        icon = FluentIcons.Favorite,
                        label = "HR",
                        selected = activeChart == SleepChartTab.HEART_RATE,
                        activeColor = MsHealthAwakeCoral,
                        onClick = { activeChart = SleepChartTab.HEART_RATE }
                    )
                    if (hasSkinTemp) {
                        ChartModeButton(
                            icon = FluentIcons.Thermostat,
                            label = "Temp",
                            selected = activeChart == SleepChartTab.SKIN_TEMP,
                            activeColor = EnvoyWarning,
                            onClick = { activeChart = SleepChartTab.SKIN_TEMP }
                        )
                    }
                }

                when (activeChart) {
                    SleepChartTab.STAGES -> {
                        val use24h = LocalSleepUnits.current.use24HourClock
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            TimeCalloutPill("Asleep ${sleepClockTimeShort(session.fallAsleepTime, use24h)}")
                            TimeCalloutPill("Woke ${sleepClockTimeShort(session.endTime, use24h)}")
                        }
                    }
                    SleepChartTab.HEART_RATE -> {
                        if (session.restingHeartRate > 0) {
                            TimeCalloutPill("♥ ${session.restingHeartRate} resting", MsHealthPurpleDeep)
                        }
                    }
                    SleepChartTab.SKIN_TEMP -> {
                        val tempMetric = LocalSleepUnits.current.tempMetric
                        skinTemp?.let {
                            TimeCalloutPill("${BandUnitFormatter.formatTemperature(it.avgTempCelsius, tempMetric)} avg")
                        }
                    }
                }
            }

            if (computed == null) {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(140.dp),
                    contentAlignment = Alignment.Center
                ) {
                    CircularProgressIndicator(
                        modifier = Modifier.size(24.dp),
                        strokeWidth = 2.dp,
                        color = EnvoyPrimaryLight
                    )
                }
                return@Column
            }

            val classicHypnogram = computed.classicHypnogram
            val enhancedBlocks = computed.enhancedBlocks
            val hasRecordedStages = computed.hasRecordedStages
            val recordedHr = computed.recordedHr
            val hrSamples = computed.hrSamples
            val isCandidateHrOnly = computed.isCandidateHrOnly

            when (activeChart) {
                SleepChartTab.STAGES -> {
                    if (mode == SleepAssessmentMode.CLASSIC) {
                        if (classicHypnogram.intervals.isEmpty()) {
                            TimelineEmptyNotice(
                                message = "No stage timeline for this night yet. Sync Band history to build the hypnogram.",
                                connected = connected,
                                isSyncing = isSyncing,
                                onSyncHistory = onSyncHistory
                            )
                        } else {
                            MicrosoftHealthHypnogramCanvas(
                                session = session,
                                intervals = classicHypnogram.intervals
                            )
                            Text(
                                text = if (classicHypnogram.isEstimated) {
                                    "Local sleep-stage estimate from Band sensor logs · gaps remain blank."
                                } else {
                                    "Recorded sleep-stage intervals · gaps remain blank."
                                },
                                style = MaterialTheme.typography.labelSmall,
                                color = EnvoyTextMuted
                            )
                        }
                    } else {
                        EnhancedInteractiveHypnogramSection(
                            session = session,
                            activeBlocks = enhancedBlocks,
                            hasRecordedStages = hasRecordedStages,
                            scrubFractionX = scrubFractionX,
                            onScrubChange = { scrubFractionX = it },
                            connected = connected,
                            isSyncing = isSyncing,
                            onSyncHistory = onSyncHistory
                        )
                    }
                }

                SleepChartTab.HEART_RATE -> {
                    SleepHeartRateSection(
                        session = session,
                        hrSamples = hrSamples,
                        recordedHr = recordedHr,
                        isCandidateOnly = isCandidateHrOnly,
                        coverage = coverage,
                        classicStyle = mode == SleepAssessmentMode.CLASSIC,
                        scrubFractionX = if (mode == SleepAssessmentMode.ENHANCED) scrubFractionX else null,
                        onScrubChange = if (mode == SleepAssessmentMode.ENHANCED) ({ scrubFractionX = it }) else null,
                        connected = connected,
                        isSyncing = isSyncing,
                        onSyncHistory = onSyncHistory
                    )
                }

                SleepChartTab.SKIN_TEMP -> {
                    skinTemp?.let { SleepSkinTempSection(it) }
                }
            }
        }
    }
}

@Composable
private fun ChartModeButton(
    icon: ImageVector,
    label: String,
    selected: Boolean,
    activeColor: Color,
    onClick: () -> Unit
) {
    Surface(
        shape = RoundedCornerShape(8.dp),
        color = if (selected) activeColor else Color.White.copy(alpha = 0.06f),
        border = BorderStroke(1.dp, if (selected) Color.White.copy(alpha = 0.18f) else FluentStrokeSubtle),
        modifier = Modifier
            .clip(RoundedCornerShape(8.dp))
            .clickable(onClick = onClick)
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(5.dp)
        ) {
            Icon(
                imageVector = icon,
                contentDescription = label,
                tint = if (selected) Color.White else EnvoyTextSecondary,
                modifier = Modifier.size(15.dp)
            )
            Text(
                text = label,
                style = MaterialTheme.typography.labelSmall,
                fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal,
                color = if (selected) Color.White else EnvoyTextSecondary
            )
        }
    }
}

@Composable
private fun TimeCalloutPill(text: String, bg: Color = Color.White.copy(alpha = 0.07f)) {
    Surface(
        shape = RoundedCornerShape(6.dp),
        color = bg,
        border = BorderStroke(1.dp, FluentStrokeSubtle)
    ) {
        Text(
            text = text,
            modifier = Modifier.padding(horizontal = 7.dp, vertical = 3.dp),
            style = MaterialTheme.typography.labelSmall,
            color = EnvoyTextPrimary,
            maxLines = 1,
            softWrap = false
        )
    }
}

@Composable
private fun TimelineEmptyNotice(
    message: String,
    connected: Boolean,
    isSyncing: Boolean,
    onSyncHistory: () -> Unit
) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(8.dp))
            .background(Color.White.copy(alpha = 0.03f))
            .border(1.dp, FluentStrokeSubtle, RoundedCornerShape(8.dp))
            .padding(horizontal = 14.dp, vertical = 16.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        Text(
            text = message,
            style = MaterialTheme.typography.bodySmall,
            color = EnvoyTextSecondary
        )
        if (connected) {
            OutlinedButton(
                onClick = onSyncHistory,
                enabled = !isSyncing,
                shape = RoundedCornerShape(8.dp),
                contentPadding = PaddingValues(horizontal = 14.dp, vertical = 6.dp)
            ) {
                Icon(FluentIcons.Download, null, modifier = Modifier.size(15.dp))
                Spacer(Modifier.width(6.dp))
                Text(if (isSyncing) "Importing history…" else "Sync sleep history", style = MaterialTheme.typography.labelMedium)
            }
        }
    }
}

@Composable
private fun EnhancedInteractiveHypnogramSection(
    session: BandSleepSessionEntity,
    activeBlocks: List<SleepStageBlock>,
    hasRecordedStages: Boolean,
    scrubFractionX: Float?,
    onScrubChange: (Float?) -> Unit,
    connected: Boolean,
    isSyncing: Boolean,
    onSyncHistory: () -> Unit
) {
    val hasUsableData = activeBlocks.any { it.stage != "UNKNOWN" }
    if (!hasUsableData) {
        TimelineEmptyNotice(
            message = "No stage timeline imported for this session yet. Sync Band history to render sleep stages.",
            connected = connected,
            isSyncing = isSyncing,
            onSyncHistory = onSyncHistory
        )
        return
    }

    val displayBlocks = remember(activeBlocks) { smoothStageBlocksForDisplay(activeBlocks) }
    val hasRem = remember(displayBlocks) { displayBlocks.any { it.stage == "REM" } }
    val laneStages = remember(hasRem) {
        if (hasRem) listOf("AWAKE", "REM", "LIGHT", "DEEP") else listOf("AWAKE", "LIGHT", "DEEP")
    }
    val laneLabels = remember(hasRem) {
        if (hasRem) listOf("Awake", "REM", "Light", "Restful") else listOf("Awake", "Light", "Restful")
    }
    val ticks = remember(session.startTime, session.endTime) { computeSleepTimeTicks(session.startTime, session.endTime) }
    val inspectedBlock = remember(scrubFractionX, displayBlocks, session.startTime, session.endTime) {
        scrubFractionX?.let { frac ->
            val targetTime = session.startTime + (frac * (session.endTime - session.startTime)).toLong()
            displayBlocks.find { targetTime in it.startTime..it.endTime }
                ?: displayBlocks.minByOrNull { abs(it.startTime - targetTime) }
        }
    }

    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Row(
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Column(
                modifier = Modifier
                    .width(56.dp)
                    .height(156.dp),
                verticalArrangement = Arrangement.SpaceAround
            ) {
                laneLabels.forEach { label ->
                    Text(label, color = EnvoyTextSecondary, style = MaterialTheme.typography.labelSmall)
                }
            }

            Canvas(
                modifier = Modifier
                    .weight(1f)
                    .height(156.dp)
                    .pointerInput(displayBlocks, session.startTime, session.endTime) {
                        detectTapGestures { offset ->
                            val fraction = (offset.x / size.width).coerceIn(0f, 1f)
                            val sameSpot = scrubFractionX != null && abs(scrubFractionX - fraction) < 0.03f
                            onScrubChange(if (sameSpot) null else fraction)
                        }
                    }
            ) {
                val totalSpan = (session.endTime - session.startTime).coerceAtLeast(1L).toDouble()
                val laneCount = laneStages.size
                val laneHeight = size.height / laneCount.toFloat()
                val barHeight = laneHeight * 0.72f

                drawSleepTimeGrid(session.startTime, session.endTime, ticks)

                for (i in 0 until laneCount) {
                    val trackY = i * laneHeight + (laneHeight - barHeight) * 0.5f
                    drawRoundRect(
                        color = Color.White.copy(alpha = 0.04f),
                        topLeft = Offset(0f, trackY),
                        size = Size(size.width, barHeight),
                        cornerRadius = CornerRadius(4.dp.toPx(), 4.dp.toPx())
                    )
                }

                fun laneIndexFor(stage: String): Int =
                    laneStages.indexOf(stage).takeIf { it >= 0 } ?: laneStages.indexOf("LIGHT").coerceAtLeast(0)

                for (i in 0 until (displayBlocks.size - 1)) {
                    val curr = displayBlocks[i]
                    val next = displayBlocks[i + 1]
                    if (curr.stage != "UNKNOWN" && next.stage != "UNKNOWN" && curr.stage != next.stage) {
                        val currLane = laneIndexFor(curr.stage)
                        val nextLane = laneIndexFor(next.stage)
                        val connX = ((curr.endTime - session.startTime) / totalSpan * size.width).toFloat().coerceIn(0f, size.width)
                        val y1 = currLane * laneHeight + laneHeight * 0.5f
                        val y2 = nextLane * laneHeight + laneHeight * 0.5f
                        drawLine(
                            color = Color.White.copy(alpha = 0.16f),
                            start = Offset(connX, minOf(y1, y2)),
                            end = Offset(connX, maxOf(y1, y2)),
                            strokeWidth = 1.5.dp.toPx()
                        )
                    }
                }

                displayBlocks.forEach { block ->
                    val x0 = ((block.startTime - session.startTime) / totalSpan * size.width).toFloat().coerceIn(0f, size.width)
                    val x1 = ((block.endTime - session.startTime) / totalSpan * size.width).toFloat().coerceIn(0f, size.width)
                    val w = (x1 - x0).coerceAtLeast(2f).coerceAtMost((size.width - x0).coerceAtLeast(1f))

                    if (block.stage == "UNKNOWN") {
                        drawRect(
                            color = Color.White.copy(alpha = 0.03f),
                            topLeft = Offset(x0, 0f),
                            size = Size(w, size.height)
                        )
                    } else {
                        val laneIndex = laneIndexFor(block.stage)
                        val y = laneIndex * laneHeight + (laneHeight - barHeight) * 0.5f
                        val pillRadius = (barHeight * 0.30f).coerceAtMost(w * 0.5f)
                        drawRoundRect(
                            color = stageColor(block.stage),
                            topLeft = Offset(x0, y),
                            size = Size(w, barHeight),
                            cornerRadius = CornerRadius(pillRadius, pillRadius)
                        )
                    }
                }

                scrubFractionX?.let { frac ->
                    val cursorX = frac * size.width
                    drawLine(
                        color = EnvoyPrimaryLight,
                        start = Offset(cursorX, 0f),
                        end = Offset(cursorX, size.height),
                        strokeWidth = 1.5.dp.toPx()
                    )
                    drawCircle(
                        color = EnvoyPrimaryLight,
                        radius = 3.5.dp.toPx(),
                        center = Offset(cursorX, 4.dp.toPx())
                    )
                }
            }
        }

        SleepTimelineTimeAxis(session, leadingPadding = 64.dp, classicMode = false)

        inspectedBlock?.let { inspected ->
            Surface(
                shape = RoundedCornerShape(8.dp),
                color = Color.White.copy(alpha = 0.05f),
                border = BorderStroke(1.dp, stageColor(inspected.stage).copy(alpha = 0.45f)),
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(
                    modifier = Modifier.padding(10.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            Box(Modifier.size(8.dp).clip(CircleShape).background(stageColor(inspected.stage)))
                            Text(
                                "${stageLabel(inspected.stage, classicMode = false)} · ${inspected.durationMinutes.roundToInt()} min",
                                style = MaterialTheme.typography.labelMedium,
                                fontWeight = FontWeight.SemiBold,
                                color = EnvoyTextPrimary
                            )
                        }
                        Text(
                            "${sleepClock(inspected.startTime)} – ${sleepClock(inspected.endTime)}",
                            style = MaterialTheme.typography.labelSmall,
                            color = EnvoyTextMuted
                        )
                    }
                    if (inspected.stage != "UNKNOWN") {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween
                        ) {
                            Text(
                                "HR: ${inspected.avgHeartRate?.let { "$it bpm" } ?: "—"}",
                                style = MaterialTheme.typography.labelSmall,
                                color = EnvoyHeartRate
                            )
                            Text(
                                "Motion: ${if (inspected.totalMotionSteps > 0) "${inspected.totalMotionSteps} steps" else "Still"}",
                                style = MaterialTheme.typography.labelSmall,
                                color = EnvoyTextSecondary
                            )
                            inspected.avgHrvRmssd?.let {
                                Text(
                                    "HRV: ${it.roundToInt()} ms",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = EnvoyPrimaryLight
                                )
                            }
                        }
                    }
                }
            }
        } ?: Text(
            text = if (hasRecordedStages) "Tap the chart to inspect any stage." else "Local stage model · tap any bar to inspect.",
            style = MaterialTheme.typography.labelSmall,
            color = EnvoyTextMuted
        )

        EnhancedStageBreakdownGrid(activeBlocks = activeBlocks)
    }
}

@Composable
private fun SleepHeartRateSection(
    session: BandSleepSessionEntity,
    hrSamples: List<BandSleepSampleEntity>,
    recordedHr: List<BandSleepSampleEntity>,
    isCandidateOnly: Boolean,
    coverage: SleepDataCoverage?,
    classicStyle: Boolean,
    scrubFractionX: Float?,
    onScrubChange: ((Float?) -> Unit)?,
    connected: Boolean,
    isSyncing: Boolean,
    onSyncHistory: () -> Unit
) {
    val cleanedSamples = remember(hrSamples) { filterOutlierHeartRateSamples(hrSamples) }
    val plotValues = cleanedSamples.mapNotNull { it.heartRateBpm }
    val recordedValues = remember(recordedHr) { filterOutlierHeartRateSamples(recordedHr).mapNotNull { it.heartRateBpm } }
    val inspectedSample = remember(scrubFractionX, cleanedSamples, session.startTime, session.endTime) {
        scrubFractionX?.let { frac ->
            val targetTime = session.startTime + (frac * (session.endTime - session.startTime)).toLong()
            cleanedSamples.minByOrNull { abs(it.timestamp - targetTime) }
        }
    }

    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            CompactStatCell(
                label = "Resting",
                value = session.restingHeartRate.takeIf { it > 0 }?.let { "$it bpm" } ?: "—",
                modifier = Modifier.weight(1f)
            )
            CompactStatCell(
                label = "Min / Max",
                value = when {
                    recordedValues.isNotEmpty() -> "${recordedValues.minOrNull()}–${recordedValues.maxOrNull()}"
                    plotValues.isNotEmpty() -> "${plotValues.minOrNull()}–${plotValues.maxOrNull()}"
                    else -> "—"
                },
                modifier = Modifier.weight(1f)
            )
            CompactStatCell(
                label = "Average",
                value = when {
                    recordedValues.isNotEmpty() -> coverage?.avgHeartRateBpm?.let { "$it bpm" } ?: "—"
                    plotValues.isNotEmpty() -> "${plotValues.average().roundToInt()} bpm"
                    else -> "—"
                },
                modifier = Modifier.weight(1f)
            )
        }

        if (plotValues.isEmpty()) {
            TimelineEmptyNotice(
                message = "No overnight heart-rate timeline for this session yet. Sync history or enable connected HR capture for future nights.",
                connected = connected,
                isSyncing = isSyncing,
                onSyncHistory = onSyncHistory
            )
        } else {
            val minimum = (plotValues.minOrNull() ?: 50).coerceAtMost(session.restingHeartRate.toInt().takeIf { it > 0 } ?: 50)
            val maximum = (plotValues.maxOrNull() ?: 80).coerceAtLeast(minimum + 15)
            val hrRange = (maximum - minimum).coerceAtLeast(10).toFloat()
            val segments = remember(hrSamples, classicStyle) {
                if (classicStyle) heartRateSegments(hrSamples) else smoothHeartRateSamples(hrSamples)
            }
            val ticks = remember(session.startTime, session.endTime) {
                computeSleepTimeTicks(session.startTime, session.endTime)
            }

            if (classicStyle) {
                Row(modifier = Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    Spacer(Modifier.width(44.dp))
                    ClassicTopTimeAxis(session = session, modifier = Modifier.weight(1f))
                }
            }

            Row(modifier = Modifier.fillMaxWidth().height(148.dp)) {
                Column(
                    modifier = Modifier.width(44.dp).fillMaxHeight(),
                    verticalArrangement = Arrangement.SpaceBetween
                ) {
                    Text("$maximum", style = MaterialTheme.typography.labelSmall, color = EnvoyTextMuted)
                    Text("${(maximum + minimum) / 2}", style = MaterialTheme.typography.labelSmall, color = EnvoyTextMuted)
                    Text("$minimum", style = MaterialTheme.typography.labelSmall, color = EnvoyTextMuted)
                }

                Canvas(
                    modifier = Modifier
                        .weight(1f)
                        .fillMaxHeight()
                        .pointerInput(cleanedSamples, session.startTime, session.endTime, onScrubChange) {
                            if (onScrubChange != null) {
                                detectTapGestures { offset ->
                                    val fraction = (offset.x / size.width).coerceIn(0f, 1f)
                                    val sameSpot = scrubFractionX != null && abs(scrubFractionX - fraction) < 0.03f
                                    onScrubChange(if (sameSpot) null else fraction)
                                }
                            }
                        }
                ) {
                    val span = (session.endTime - session.startTime).coerceAtLeast(1L).toDouble()
                    drawSleepTimeGrid(session.startTime, session.endTime, ticks, classicMode = classicStyle)

                    if (session.restingHeartRate in minimum..maximum) {
                        val rhrFraction = (session.restingHeartRate - minimum).toFloat() / hrRange
                        val rhrY = size.height - (rhrFraction * (size.height - 16.dp.toPx())) - 8.dp.toPx()
                        drawLine(
                            color = EnvoyDistance.copy(alpha = 0.42f),
                            start = Offset(0f, rhrY),
                            end = Offset(size.width, rhrY),
                            strokeWidth = 1.dp.toPx(),
                            pathEffect = PathEffect.dashPathEffect(floatArrayOf(10f, 8f), 0f)
                        )
                    }

                    val lineColor = if (classicStyle) MsHealthAwakeCoral else EnvoyHeartRate
                    segments.forEach { segment ->
                        if (segment.size == 1) {
                            val sample = segment[0]
                            val bpm = sample.heartRateBpm ?: return@forEach
                            val x = ((sample.timestamp - session.startTime) / span * size.width).toFloat().coerceIn(0f, size.width)
                            val y = size.height - ((bpm - minimum).toFloat() / hrRange * (size.height - 16.dp.toPx())) - 8.dp.toPx()
                            drawCircle(lineColor, radius = 2.5.dp.toPx(), center = Offset(x, y))
                            return@forEach
                        }
                        val path = Path()
                        val fillPath = Path()
                        var lastX = 0f
                        segment.forEachIndexed { index, sample ->
                            val bpm = sample.heartRateBpm!!
                            val x = ((sample.timestamp - session.startTime) / span * size.width).toFloat().coerceIn(0f, size.width)
                            val y = size.height - ((bpm - minimum).toFloat() / hrRange * (size.height - 16.dp.toPx())) - 8.dp.toPx()
                            if (index == 0) {
                                path.moveTo(x, y)
                                fillPath.moveTo(x, size.height)
                                fillPath.lineTo(x, y)
                            } else {
                                path.lineTo(x, y)
                                fillPath.lineTo(x, y)
                            }
                            lastX = x
                        }
                        fillPath.lineTo(lastX, size.height)
                        fillPath.close()

                        drawPath(
                            path = fillPath,
                            brush = Brush.verticalGradient(listOf(lineColor.copy(alpha = 0.24f), lineColor.copy(alpha = 0.02f)))
                        )
                        drawPath(
                            path = path,
                            color = lineColor,
                            style = Stroke(width = 2.dp.toPx(), cap = StrokeCap.Round)
                        )
                    }

                    scrubFractionX?.let { frac ->
                        val cursorX = frac * size.width
                        drawLine(
                            color = EnvoyPrimaryLight,
                            start = Offset(cursorX, 0f),
                            end = Offset(cursorX, size.height),
                            strokeWidth = 1.5.dp.toPx()
                        )
                    }
                }
            }

            inspectedSample?.let { sample ->
                val bpm = sample.heartRateBpm
                if (bpm != null) {
                    val deltaResting = session.restingHeartRate.takeIf { it > 0 }?.let { bpm - it }
                    val deltaText = deltaResting?.let { d ->
                        when {
                            d > 0 -> " (+$d vs resting)"
                            d < 0 -> " ($d vs resting)"
                            else -> " (at resting)"
                        }
                    }.orEmpty()
                    Text(
                        text = "${sleepClock(sample.timestamp)} · $bpm bpm$deltaText",
                        style = MaterialTheme.typography.labelSmall,
                        fontWeight = FontWeight.SemiBold,
                        color = EnvoyPrimaryLight
                    )
                }
            }

            if (!classicStyle) {
                SleepTimelineTimeAxis(session, leadingPadding = 44.dp, classicMode = false)
            }

            Text(
                text = if (isCandidateOnly) {
                    "${hrSamples.size} archive HR observations · dashed line shows resting HR."
                } else {
                    "${recordedValues.size} recorded HR samples (${coverage?.hrTimelineCoveragePercent ?: 0}% coverage) · dashed line shows resting HR."
                },
                style = MaterialTheme.typography.labelSmall,
                color = EnvoyTextMuted
            )
        }
    }
}

@Composable
private fun SleepSkinTempSection(temp: NocturnalSkinTemperature) {
    val tempMetric = LocalSleepUnits.current.tempMetric
    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            CompactStatCell(
                label = "Average",
                value = BandUnitFormatter.formatTemperature(temp.avgTempCelsius, tempMetric),
                modifier = Modifier.weight(1f)
            )
            CompactStatCell(
                label = "Min – Max",
                value = BandUnitFormatter.formatTemperatureRange(temp.minTempCelsius, temp.maxTempCelsius, tempMetric),
                modifier = Modifier.weight(1f)
            )
        }
        temp.deltaFromOnset?.let { delta ->
            val trend = if (delta >= 0.2) "normal sleep-onset rise" else "steady overnight"
            Text(
                text = "From sleep onset: ${BandUnitFormatter.formatTemperatureDelta(delta, tempMetric)} ($trend · ${temp.sampleCount} readings)",
                style = MaterialTheme.typography.bodySmall,
                color = EnvoyTextSecondary
            )
        }
    }
}

// ─── MICROSOFT HEALTH 2-COLUMN METRICS CARD ───────────────────────────────────

@Composable
private fun SleepMetricsGridCard(
    session: BandSleepSessionEntity,
    computed: SleepSessionComputedData?,
    baseline: SleepPersonalBaseline?,
    coverage: SleepDataCoverage?,
    consistency: SleepConsistencySummary?,
    mode: SleepAssessmentMode
) {
    val stageSummary = computed?.stageSummary
    val classicHypnogram = computed?.classicHypnogram
    val hasBaseline = mode == SleepAssessmentMode.ENHANCED && baseline != null && baseline.sessionCount >= 2

    val asleepDelta = if (hasBaseline) {
        val m = baseline!!.asleepDeltaSeconds / 60
        val sign = if (m >= 0) "+" else "-"
        val absM = abs(m)
        val formatted = if (absM >= 60) {
            val h = absM / 60
            val remM = absM % 60
            if (remM > 0) "${h}h ${remM}m" else "${h}h"
        } else {
            "${absM}m"
        }
        "$sign$formatted vs 7d" to (m >= 0)
    } else null
    val effDelta = if (hasBaseline) {
        val d = baseline!!.efficiencyDeltaPercent
        val sign = if (d >= 0) "+" else ""
        "$sign$d% vs 7d" to (d >= 0)
    } else null
    val rhrDelta = if (hasBaseline && baseline!!.restingHrDeltaBpm != null) {
        val d = baseline.restingHrDeltaBpm!!
        val sign = if (d >= 0) "+" else ""
        "$sign$d vs 7d" to (d <= 0)
    } else null

    FluentCard(shape = RoundedCornerShape(12.dp)) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = "Sleep details",
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.SemiBold,
                    color = EnvoyTextPrimary
                )
                Text(
                    text = sleepSummarySourceLabel(session),
                    style = MaterialTheme.typography.labelSmall,
                    color = EnvoyTextMuted
                )
            }

            if (mode == SleepAssessmentMode.CLASSIC) {
                val restfulText = stageSummary?.restfulSleepSeconds?.let(::sleepDuration)
                    ?: classicHypnogram?.intervals?.takeIf { it.isNotEmpty() }?.let { list ->
                        val sec = list.filter { it.stage == "DEEP" }.sumOf { (it.endTime - it.startTime) / 1000L }
                        "${sleepDuration(sec)} (est)"
                    } ?: "—"
                val lightText = stageSummary?.lightSleepSeconds?.let(::sleepDuration)
                    ?: classicHypnogram?.intervals?.takeIf { it.isNotEmpty() }?.let { list ->
                        val sec = list.filter { it.stage == "LIGHT" }.sumOf { (it.endTime - it.startTime) / 1000L }
                        "${sleepDuration(sec)} (est)"
                    } ?: "—"

                MetricPairRow(
                    left = {
                        FluentSleepMetric(
                            icon = Icons.Default.BarChart,
                            iconTint = EnvoyPrimaryLight,
                            label = "Restful sleep",
                            value = restfulText
                        )
                    },
                    right = {
                        FluentSleepMetric(
                            icon = Icons.Default.BarChart,
                            iconTint = MsHealthLightPurple,
                            label = "Light sleep",
                            value = lightText
                        )
                    }
                )
            }

            MetricPairRow(
                left = {
                    FluentSleepMetric(
                        icon = FluentIcons.Bed,
                        iconTint = EnvoyPrimaryLight,
                        label = "Time asleep",
                        value = sleepDuration(session.timeAsleepSeconds),
                        deltaText = asleepDelta?.first,
                        deltaPositive = asleepDelta?.second
                    )
                },
                right = {
                    FluentSleepMetric(
                        icon = FluentIcons.Schedule,
                        iconTint = EnvoyDistance,
                        label = "Total in bed",
                        value = sleepDuration(session.durationSeconds)
                    )
                }
            )

            MetricPairRow(
                left = {
                    FluentSleepMetric(
                        icon = FluentIcons.Bolt,
                        iconTint = EnvoyConnected,
                        label = "Efficiency",
                        value = "${session.sleepEfficiency}%",
                        deltaText = effDelta?.first,
                        deltaPositive = effDelta?.second
                    )
                },
                right = {
                    FluentSleepMetric(
                        icon = Icons.Default.Visibility,
                        iconTint = MsHealthAwakeCoral,
                        label = "Wakeups",
                        value = "${session.timesWokeUp}x",
                        caption = "${sleepDuration(session.timeAwakeSeconds)} awake"
                    )
                }
            )

            MetricPairRow(
                left = {
                    FluentSleepMetric(
                        icon = FluentIcons.Bedtime,
                        iconTint = EnvoySecondary,
                        label = "Time to fall asleep",
                        value = sleepDurationWithSeconds(session.timeToFallAsleepSeconds)
                    )
                },
                right = {
                    FluentSleepMetric(
                        icon = FluentIcons.Favorite,
                        iconTint = EnvoyHeartRate,
                        label = "Resting HR",
                        value = session.restingHeartRate.takeIf { it > 0 }?.let { "$it bpm" } ?: "—",
                        deltaText = rhrDelta?.first,
                        deltaPositive = rhrDelta?.second
                    )
                }
            )

            MetricPairRow(
                left = {
                    val calValue = if (session.caloriesBurned > 0) {
                        "${session.caloriesBurned} kcal"
                    } else {
                        val estKcal = ((session.durationSeconds / 3600.0) * 65.0).toInt()
                        if (estKcal > 0) "~$estKcal kcal (est)" else "—"
                    }
                    FluentSleepMetric(
                        icon = FluentIcons.LocalFireDepartment,
                        iconTint = EnvoyCalories,
                        label = "Calories burned",
                        value = calValue
                    )
                },
                right = {
                    val feelingText = sleepFeelingLabel(session.feeling)
                    val hasFeeling = feelingText.isNotBlank() && !feelingText.equals("Not recorded", ignoreCase = true)
                    val showRestoration = mode == SleepAssessmentMode.ENHANCED || !hasFeeling
                    FluentSleepMetric(
                        icon = FluentIcons.Check,
                        iconTint = EnvoyConnected,
                        label = if (showRestoration) "Restoration" else "How you felt",
                        value = if (showRestoration) computeLocalRestorationMessage(session) else sleepFeelingLabel(session.feeling),
                        caption = if (mode == SleepAssessmentMode.ENHANCED && hasFeeling) "Felt: ${sleepFeelingLabel(session.feeling)}" else null
                    )
                }
            )

            HorizontalDivider(color = FluentStrokeSubtle)

            // Clean timing strip (Bedtime -> Asleep -> Wake)
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                CompactStatCell("Bedtime", sleepClock(session.startTime))
                CompactStatCell("Sleep onset", sleepClock(session.fallAsleepTime))
                CompactStatCell("Wake up", sleepClock(session.endTime))
            }

            if (mode == SleepAssessmentMode.ENHANCED) {
                val extraNotes = buildList {
                    coverage?.nocturnalHrDipPercent?.let { add("Nocturnal HR dip $it%") }
                    consistency?.takeIf { it.sessionCount >= 3 }?.let { c ->
                        add("Schedule consistency ${c.consistencyScore}% (±${c.bedtimeStdMinutes}m)")
                        if (c.sleepDebtMinutes > 0) {
                            add("7d sleep debt ${sleepDuration(c.sleepDebtMinutes * 60L)}")
                        }
                    } ?: baseline?.takeIf { it.sessionCount >= 3 }?.wakeTimeConsistencyMinutes?.let {
                        add("Wake consistency ±${it}m")
                    }
                }
                if (extraNotes.isNotEmpty()) {
                    Text(
                        text = extraNotes.joinToString("  ·  "),
                        style = MaterialTheme.typography.labelSmall,
                        color = EnvoyTextSecondary
                    )
                }
            }
        }
    }
}

@Composable
private fun MetricPairRow(
    left: @Composable () -> Unit,
    right: @Composable () -> Unit
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        Box(modifier = Modifier.weight(1f)) { left() }
        Box(modifier = Modifier.weight(1f)) { right() }
    }
}

@Composable
private fun FluentSleepMetric(
    icon: ImageVector,
    iconTint: Color,
    label: String,
    value: String,
    caption: String? = null,
    deltaText: String? = null,
    deltaPositive: Boolean? = null
) {
    Column(verticalArrangement = Arrangement.spacedBy(3.dp)) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(5.dp)
        ) {
            Icon(icon, contentDescription = null, tint = iconTint, modifier = Modifier.size(14.dp))
            Text(label, style = MaterialTheme.typography.labelSmall, color = EnvoyTextSecondary, maxLines = 1)
        }
        Text(
            text = value,
            style = MaterialTheme.typography.titleLarge,
            fontWeight = FontWeight.Normal,
            color = EnvoyTextPrimary,
            maxLines = 1
        )
        if (deltaText != null) {
            Text(
                text = deltaText,
                style = MaterialTheme.typography.labelSmall,
                fontWeight = FontWeight.Medium,
                color = if (deltaPositive == true) EnvoyConnected else EnvoyWarning
            )
        } else if (caption != null) {
            Text(
                text = caption,
                style = MaterialTheme.typography.labelSmall,
                color = EnvoyTextMuted
            )
        }
    }
}

@Composable
private fun CompactStatCell(label: String, value: String, modifier: Modifier = Modifier) {
    Column(modifier = modifier, verticalArrangement = Arrangement.spacedBy(2.dp)) {
        Text(label, style = MaterialTheme.typography.labelSmall, color = EnvoyTextMuted)
        Text(value, style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.SemiBold, color = EnvoyTextPrimary)
    }
}

// ─── COLLAPSIBLE RECORDING & DATA DRAWER ──────────────────────────────────────

@Composable
private fun SleepDataAndRecordingDrawer(
    expanded: Boolean,
    onToggleExpanded: () -> Unit,
    connected: Boolean,
    isSyncing: Boolean,
    clearBandLogsAfterSync: Boolean,
    onToggleClearBandLogsAfterSync: (Boolean) -> Unit,
    rangesCount: Int,
    selected: BandSleepSessionEntity?,
    coverage: SleepDataCoverage?,
    exporting: Boolean,
    exportStatus: String?,
    canExport: Boolean,
    onImportHistory: () -> Unit,
    onExport: () -> Unit
) {
    val summaryLine = if (rangesCount > 0) "$rangesCount archive${if (rangesCount == 1) "" else "s"}" else "No local archives"

    FluentCard(shape = RoundedCornerShape(12.dp)) {
        Column(modifier = Modifier.fillMaxWidth()) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clickable(onClick = onToggleExpanded)
                    .padding(horizontal = 16.dp, vertical = 14.dp),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                    modifier = Modifier.weight(1f)
                ) {
                    Icon(FluentIcons.Folder, null, tint = EnvoyPrimaryLight, modifier = Modifier.size(18.dp))
                    Column {
                        Text(
                            "Recording, archive & export",
                            style = MaterialTheme.typography.titleSmall,
                            fontWeight = FontWeight.Medium,
                            color = EnvoyTextPrimary
                        )
                        Text(
                            summaryLine,
                            style = MaterialTheme.typography.labelSmall,
                            color = EnvoyTextMuted
                        )
                    }
                }
                Icon(
                    imageVector = if (expanded) FluentIcons.ExpandLess else FluentIcons.ExpandMore,
                    contentDescription = if (expanded) "Collapse" else "Expand",
                    tint = EnvoyTextSecondary,
                    modifier = Modifier.size(20.dp)
                )
            }

            AnimatedVisibility(
                visible = expanded,
                enter = expandVertically() + fadeIn(),
                exit = shrinkVertically() + fadeOut()
            ) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(start = 16.dp, end = 16.dp, bottom = 16.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    if (selected != null && coverage != null) {
                        HorizontalDivider(color = FluentStrokeSubtle)
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween
                        ) {
                            CompactStatCell("HR coverage", "${coverage.hrTimelineCoveragePercent}%")
                            CompactStatCell(
                                "Stage coverage",
                                when {
                                    coverage.recordedStageCoveragePercent > 0 -> "${coverage.recordedStageCoveragePercent}%"
                                    coverage.estimatedStageCoveragePercent > 0 -> "${coverage.estimatedStageCoveragePercent}% (est)"
                                    else -> "0%"
                                }
                            )
                            CompactStatCell(
                                "Samples",
                                "${coverage.totalHrSampleCount} (${coverage.liveHrSampleCount}L/${coverage.archivedHrSampleCount}A)"
                            )
                        }
                    }

                    HorizontalDivider(color = FluentStrokeSubtle)

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column(modifier = Modifier.weight(1f).padding(end = 12.dp)) {
                            Text(
                                "Fast incremental sync",
                                style = MaterialTheme.typography.bodySmall,
                                fontWeight = FontWeight.Medium,
                                color = EnvoyTextPrimary
                            )
                            Text(
                                if (clearBandLogsAfterSync) {
                                    "Clears synced chunks from Band after verified save so future syncs only transfer new data."
                                } else {
                                    "Keeps Band logs untouched (skips transfer automatically if already archived)."
                                },
                                style = MaterialTheme.typography.labelSmall,
                                color = EnvoyTextMuted
                            )
                        }
                        Switch(
                            checked = clearBandLogsAfterSync,
                            onCheckedChange = onToggleClearBandLogsAfterSync
                        )
                    }

                    HorizontalDivider(color = FluentStrokeSubtle)

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        OutlinedButton(
                            onClick = onImportHistory,
                            enabled = connected && !isSyncing,
                            shape = RoundedCornerShape(8.dp),
                            modifier = Modifier.weight(1f)
                        ) {
                            Icon(FluentIcons.Download, null, modifier = Modifier.size(15.dp))
                            Spacer(Modifier.width(6.dp))
                            Text(
                                if (isSyncing) "Saving…" else "Save history",
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                        OutlinedButton(
                            onClick = onExport,
                            enabled = canExport,
                            shape = RoundedCornerShape(8.dp),
                            modifier = Modifier.weight(1f)
                        ) {
                            Icon(FluentIcons.Share, null, modifier = Modifier.size(15.dp))
                            Spacer(Modifier.width(6.dp))
                            Text(
                                if (exporting) "Exporting…" else "Export .zip",
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                    }

                    if (exporting) {
                        LinearProgressIndicator(
                            modifier = Modifier.fillMaxWidth().height(4.dp).clip(CircleShape),
                            color = EnvoyPrimaryLight,
                            trackColor = FluentStrokeSubtle
                        )
                    }
                    exportStatus?.let {
                        Text(it, style = MaterialTheme.typography.labelSmall, color = EnvoyTextSecondary)
                    }
                }
            }
        }
    }
}

// ─── WEEK PIVOT VIEW ──────────────────────────────────────────────────────────

@Composable
private fun SleepWeekOverviewCard(week: List<BandSleepSessionEntity>, mode: SleepAssessmentMode) {
    FluentCard(shape = RoundedCornerShape(12.dp)) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column {
                    Text(
                        "Last 7 days",
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.SemiBold,
                        color = EnvoyTextPrimary
                    )
                    Text(
                        "${week.size} recorded night${if (week.size == 1) "" else "s"}",
                        style = MaterialTheme.typography.labelSmall,
                        color = EnvoyTextMuted
                    )
                }
                if (week.isNotEmpty()) {
                    val avgAsleepSec = week.map { it.timeAsleepSeconds }.average().toLong()
                    val avgScore = week.mapNotNull {
                        estimatedSleepScore(it.timeAsleepSeconds, it.durationSeconds, it.sleepEfficiency, it.timesWokeUp)
                    }.takeIf { it.isNotEmpty() }?.average()?.roundToInt()

                    Column(horizontalAlignment = Alignment.End) {
                        Text(
                            text = if (mode == SleepAssessmentMode.ENHANCED && avgScore != null) "$avgScore / 100" else sleepDuration(avgAsleepSec),
                            style = MaterialTheme.typography.headlineSmall,
                            fontWeight = FontWeight.Light,
                            color = EnvoyPrimaryLight
                        )
                        Text(
                            text = if (mode == SleepAssessmentMode.ENHANCED) "Avg score" else "Avg sleep",
                            style = MaterialTheme.typography.labelSmall,
                            color = EnvoyTextMuted
                        )
                    }
                }
            }

            if (week.isEmpty()) {
                Text("No completed sleep sessions in this 7-day window.", style = MaterialTheme.typography.bodySmall, color = EnvoyTextSecondary)
            } else {
                // Visual 7-day bar chart with 8h reference guide
                val ordered = remember(week) { week.sortedBy { it.endTime } }
                val maxHours = maxOf(9f, ordered.maxOf { it.timeAsleepSeconds / 3600f } + 0.5f)
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Box(modifier = Modifier.fillMaxWidth().height(110.dp)) {
                        Canvas(modifier = Modifier.fillMaxSize()) {
                            val targetY = size.height * (1f - (8f / maxHours))
                            drawLine(
                                color = EnvoyPrimaryLight.copy(alpha = 0.35f),
                                start = Offset(0f, targetY),
                                end = Offset(size.width, targetY),
                                strokeWidth = 1.dp.toPx(),
                                pathEffect = PathEffect.dashPathEffect(floatArrayOf(8f, 6f), 0f)
                            )
                            val count = ordered.size.coerceAtLeast(1)
                            val slotW = size.width / count
                            val barW = (slotW * 0.44f).coerceIn(14.dp.toPx(), 36.dp.toPx())
                            ordered.forEachIndexed { idx, s ->
                                val hrs = (s.timeAsleepSeconds / 3600f).coerceAtLeast(0.1f)
                                val barH = (hrs / maxHours) * size.height
                                val left = idx * slotW + (slotW - barW) / 2f
                                drawRoundRect(
                                    color = if (idx == ordered.lastIndex) EnvoyPrimaryLight else EnvoySurfaceElevated,
                                    topLeft = Offset(left, size.height - barH),
                                    size = Size(barW, barH),
                                    cornerRadius = CornerRadius(4.dp.toPx(), 4.dp.toPx())
                                )
                            }
                        }
                        Text(
                            "8h goal",
                            style = MaterialTheme.typography.labelSmall,
                            color = EnvoyPrimaryLight.copy(alpha = 0.75f),
                            modifier = Modifier.align(Alignment.TopEnd)
                        )
                    }
                    Row(modifier = Modifier.fillMaxWidth()) {
                        ordered.forEach { s ->
                            val dayLabel = Instant.ofEpochMilli(s.endTime)
                                .atZone(ZoneId.systemDefault())
                                .format(SLEEP_WEEKDAY_SHORT_FORMAT.withLocale(Locale.getDefault()))
                            Text(
                                text = dayLabel,
                                style = MaterialTheme.typography.labelSmall,
                                color = EnvoyTextMuted,
                                modifier = Modifier.weight(1f),
                                textAlign = androidx.compose.ui.text.style.TextAlign.Center
                            )
                        }
                    }
                }

                HorizontalDivider(color = FluentStrokeSubtle)

                val avgAsleepSec = week.map { it.timeAsleepSeconds }.average().toLong()
                val avgEff = week.map { it.sleepEfficiency }.average().roundToInt()
                val avgWakeups = week.map { it.timesWokeUp }.average()
                val rhrList = week.filter { it.restingHeartRate > 0 }.map { it.restingHeartRate }
                val avgRhr = if (rhrList.isNotEmpty()) rhrList.average().roundToInt() else null

                MetricPairRow(
                    left = {
                        FluentSleepMetric(FluentIcons.Bed, EnvoyPrimaryLight, "Avg asleep", sleepDuration(avgAsleepSec))
                    },
                    right = {
                        FluentSleepMetric(FluentIcons.Bolt, EnvoyConnected, "Avg efficiency", "$avgEff%")
                    }
                )
                MetricPairRow(
                    left = {
                        FluentSleepMetric(Icons.Default.Visibility, MsHealthAwakeCoral, "Avg wakeups", String.format(Locale.US, "%.1fx", avgWakeups))
                    },
                    right = {
                        FluentSleepMetric(FluentIcons.Favorite, EnvoyHeartRate, "Avg resting HR", avgRhr?.let { "$it bpm" } ?: "—")
                    }
                )
            }
        }
    }
}

@Composable
private fun SleepWeekSessionRow(
    session: BandSleepSessionEntity,
    mode: SleepAssessmentMode,
    onClick: () -> Unit
) {
    val score = if (mode == SleepAssessmentMode.ENHANCED) {
        estimatedSleepScore(session.timeAsleepSeconds, session.durationSeconds, session.sleepEfficiency, session.timesWokeUp)
    } else null

    FluentCard(shape = RoundedCornerShape(12.dp), onClick = onClick) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 14.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                Text(
                    text = sleepDate(session.endTime),
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.SemiBold,
                    color = EnvoyTextPrimary
                )
                Text(
                    text = "${sleepDuration(session.timeAsleepSeconds)} asleep · ${session.sleepEfficiency}% eff · ${session.timesWokeUp}x wake",
                    style = MaterialTheme.typography.bodySmall,
                    color = EnvoyTextSecondary
                )
                Text(
                    text = "${sleepClock(session.startTime)} – ${sleepClock(session.endTime)}" +
                        (session.restingHeartRate.takeIf { it > 0 }?.let { " · ♥ $it bpm" } ?: ""),
                    style = MaterialTheme.typography.labelSmall,
                    color = EnvoyTextMuted
                )
            }
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                if (score != null) {
                    val color = scoreColor(score)
                    Surface(
                        shape = RoundedCornerShape(6.dp),
                        color = color.copy(alpha = 0.16f),
                        border = BorderStroke(1.dp, color.copy(alpha = 0.4f))
                    ) {
                        Text(
                            "$score",
                            modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp),
                            style = MaterialTheme.typography.labelMedium,
                            fontWeight = FontWeight.SemiBold,
                            color = color
                        )
                    }
                }
                Icon(FluentIcons.ChevronRight, null, tint = EnvoyTextMuted, modifier = Modifier.size(18.dp))
            }
        }
    }
}

// ─── CLASSIC MICROSOFT HEALTH HYPNOGRAM & SHARED CHART HELPERS ────────────────

@Composable
private fun MicrosoftHealthHypnogramCanvas(
    session: BandSleepSessionEntity,
    intervals: List<RecordedSleepStageInterval>
) {
    val ticks = remember(session.startTime, session.endTime) {
        computeSleepTimeTicks(session.startTime, session.endTime)
    }

    Column(modifier = Modifier.fillMaxWidth()) {
        Row(modifier = Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Spacer(modifier = Modifier.width(52.dp))
            ClassicTopTimeAxis(session = session, modifier = Modifier.weight(1f))
        }
        Spacer(modifier = Modifier.height(4.dp))
        Row(
            modifier = Modifier.fillMaxWidth().height(148.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Column(modifier = Modifier.width(52.dp).height(148.dp)) {
                Box(modifier = Modifier.weight(0.28f).fillMaxWidth(), contentAlignment = Alignment.CenterStart) {
                    Text("Awake", style = MaterialTheme.typography.labelSmall, color = EnvoyTextSecondary)
                }
                Box(modifier = Modifier.weight(0.36f).fillMaxWidth(), contentAlignment = Alignment.CenterStart) {
                    Text("Light", style = MaterialTheme.typography.labelSmall, color = EnvoyTextSecondary)
                }
                Box(modifier = Modifier.weight(0.36f).fillMaxWidth(), contentAlignment = Alignment.CenterStart) {
                    Text("Restful", style = MaterialTheme.typography.labelSmall, color = EnvoyTextSecondary)
                }
            }
            Canvas(modifier = Modifier.weight(1f).fillMaxHeight()) {
                val span = (session.endTime - session.startTime).coerceAtLeast(1L).toDouble()
                val baselineY = size.height * 0.28f
                val lightDividerY = size.height * 0.64f
                val awakeHeight = baselineY * 0.86f
                val lightDepth = lightDividerY - baselineY
                val restfulDepth = size.height - baselineY

                drawRect(Color.White.copy(alpha = 0.02f), Offset(0f, 0f), Size(size.width, baselineY))
                drawRect(Color.White.copy(alpha = 0.05f), Offset(0f, baselineY), Size(size.width, lightDepth))
                drawRect(Color.White.copy(alpha = 0.08f), Offset(0f, lightDividerY), Size(size.width, size.height - lightDividerY))

                drawSleepTimeGrid(session.startTime, session.endTime, ticks, classicMode = true)

                drawLine(FluentStrokeSubtle, Offset(0f, baselineY), Offset(size.width, baselineY), 1.dp.toPx())
                drawLine(FluentStrokeSubtle.copy(alpha = 0.5f), Offset(0f, lightDividerY), Offset(size.width, lightDividerY), 1.dp.toPx())

                intervals.forEach { interval ->
                    val x0 = ((interval.startTime - session.startTime) / span * size.width).toFloat().coerceIn(0f, size.width)
                    val x1 = ((interval.endTime - session.startTime) / span * size.width).toFloat().coerceIn(0f, size.width)
                    val w = (x1 - x0).coerceAtLeast(1.5f).coerceAtMost((size.width - x0).coerceAtLeast(1f))
                    when (interval.stage) {
                        "AWAKE" -> drawRect(MsHealthAwakeCoral, Offset(x0, baselineY - awakeHeight), Size(w, awakeHeight))
                        "LIGHT" -> drawRect(MsHealthLightPurple, Offset(x0, baselineY), Size(w, lightDepth))
                        "DEEP" -> drawRect(MsHealthPurpleDeep, Offset(x0, lightDividerY), Size(w, size.height - lightDividerY))
                    }
                }
            }
        }
    }
}

@Composable
private fun EnhancedStageBreakdownGrid(
    activeBlocks: List<SleepStageBlock>,
    modifier: Modifier = Modifier
) {
    val totalSec = activeBlocks.sumOf { (it.endTime - it.startTime) / 1000L }.coerceAtLeast(1L)
    val stageData = listOf("AWAKE", "REM", "LIGHT", "DEEP", "UNKNOWN").mapNotNull { stage ->
        val seconds = activeBlocks.filter { it.stage == stage }.sumOf { (it.endTime - it.startTime) / 1000L }
        val pct = ((seconds * 100L) / totalSec).toInt()
        val include = when (stage) {
            "UNKNOWN" -> seconds >= 300L && pct >= 1
            "REM" -> seconds > 0L
            else -> true
        }
        if (include) stage to (seconds to pct) else null
    }

    Column(modifier = modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        // Modern Sleep Architecture proportional bar
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .height(8.dp)
                .clip(RoundedCornerShape(4.dp))
                .background(Color.White.copy(alpha = 0.06f)),
            horizontalArrangement = Arrangement.spacedBy(1.dp)
        ) {
            stageData.filter { it.second.first > 0L }.forEach { (stage, stats) ->
                val weight = (stats.first.toFloat() / totalSec.toFloat()).coerceAtLeast(0.01f)
                Box(
                    modifier = Modifier
                        .weight(weight)
                        .fillMaxHeight()
                        .background(stageColor(stage))
                )
            }
        }
        stageData.chunked(2).forEach { rowStages ->
            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                rowStages.forEach { (stage, stats) ->
                    val (seconds, percent) = stats
                    Surface(
                        modifier = Modifier.weight(1f),
                        shape = RoundedCornerShape(8.dp),
                        color = Color.White.copy(alpha = 0.04f),
                        border = BorderStroke(1.dp, FluentStrokeSubtle)
                    ) {
                        Row(
                            modifier = Modifier.padding(horizontal = 10.dp, vertical = 8.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            Box(Modifier.size(9.dp).clip(CircleShape).background(stageColor(stage)))
                            Column(verticalArrangement = Arrangement.spacedBy(1.dp)) {
                                Text(stageLabel(stage, classicMode = false), style = MaterialTheme.typography.labelSmall, color = EnvoyTextSecondary)
                                Text(
                                    "${sleepDuration(seconds)} ($percent%)",
                                    style = MaterialTheme.typography.bodySmall,
                                    fontWeight = FontWeight.SemiBold,
                                    color = Color.White
                                )
                            }
                        }
                    }
                }
                if (rowStages.size == 1) Spacer(modifier = Modifier.weight(1f))
            }
        }
    }
}

private fun DrawScope.drawSleepTimeGrid(
    startTime: Long,
    endTime: Long,
    ticks: List<SleepTimeTick>,
    classicMode: Boolean = false
) {
    if (ticks.isEmpty() || endTime <= startTime) return
    val span = (endTime - startTime).toDouble()
    ticks.forEach { tick ->
        val x = ((tick.timestamp - startTime) / span * size.width).toFloat()
        drawLine(
            color = when {
                tick.isMidnight -> if (classicMode) Color.White.copy(alpha = 0.35f) else EnvoyDistance.copy(alpha = 0.4f)
                classicMode -> Color.White.copy(alpha = 0.14f)
                else -> Color.White.copy(alpha = 0.07f)
            },
            start = Offset(x, 0f),
            end = Offset(x, size.height),
            strokeWidth = if (tick.isMidnight) 1.5.dp.toPx() else 1.dp.toPx()
        )
    }
}

@Composable
private fun SleepTimelineTimeAxis(
    session: BandSleepSessionEntity,
    leadingPadding: Dp = 0.dp,
    classicMode: Boolean = false
) {
    val ticks = remember(session.startTime, session.endTime) {
        computeSleepTimeTicks(session.startTime, session.endTime)
    }
    val span = (session.endTime - session.startTime).coerceAtLeast(1L).toDouble()

    Row(modifier = Modifier.fillMaxWidth()) {
        if (leadingPadding > 0.dp) Spacer(modifier = Modifier.width(leadingPadding))
        BoxWithConstraints(modifier = Modifier.weight(1f)) {
            val totalWidth = maxWidth
            Text(
                if (classicMode) sleepClockAmPm(session.startTime) else sleepClock(session.startTime),
                style = MaterialTheme.typography.labelSmall,
                color = EnvoyTextMuted,
                modifier = Modifier.align(Alignment.CenterStart)
            )
            ticks.forEach { tick ->
                val fraction = ((tick.timestamp - session.startTime) / span).toFloat()
                if (fraction in 0.16f..0.84f && (tick.isMidnight || ticks.size <= 5 || tick.hour % 2 == 0)) {
                    val labelText = when {
                        tick.isMidnight -> if (classicMode) "12a" else "00:00"
                        classicMode -> "${(tick.hour % 12).let { if (it == 0) 12 else it }}${if (tick.hour < 12) "a" else "p"}"
                        else -> String.format(Locale.US, "%02d:00", tick.hour)
                    }
                    Text(
                        text = labelText,
                        style = MaterialTheme.typography.labelSmall,
                        fontWeight = if (tick.isMidnight) FontWeight.SemiBold else FontWeight.Normal,
                        color = if (tick.isMidnight) EnvoyPrimaryLight else EnvoyTextMuted,
                        modifier = Modifier
                            .align(Alignment.CenterStart)
                            .offset(x = (totalWidth * fraction) - 14.dp)
                    )
                }
            }
            Text(
                if (classicMode) sleepClockAmPm(session.endTime) else sleepClock(session.endTime),
                style = MaterialTheme.typography.labelSmall,
                color = EnvoyTextMuted,
                modifier = Modifier.align(Alignment.CenterEnd)
            )
        }
    }
}

@Composable
private fun ClassicTopTimeAxis(
    session: BandSleepSessionEntity,
    modifier: Modifier = Modifier
) {
    val ticks = remember(session.startTime, session.endTime) {
        computeSleepTimeTicks(session.startTime, session.endTime)
    }
    val span = (session.endTime - session.startTime).coerceAtLeast(1L).toDouble()

    BoxWithConstraints(modifier = modifier.fillMaxWidth().height(18.dp)) {
        val totalWidth = maxWidth
        ticks.forEach { tick ->
            val fraction = ((tick.timestamp - session.startTime) / span).toFloat()
            if (fraction in 0.04f..0.96f) {
                val label = when {
                    tick.hour == 0 -> "12a"
                    tick.hour == 12 -> "12p"
                    tick.hour > 12 -> "${tick.hour - 12}p"
                    else -> "${tick.hour}a"
                }
                Text(
                    text = label,
                    style = MaterialTheme.typography.labelSmall,
                    fontWeight = if (tick.isMidnight) FontWeight.SemiBold else FontWeight.Normal,
                    color = if (tick.isMidnight) Color.White else EnvoyTextMuted,
                    modifier = Modifier
                        .align(Alignment.CenterStart)
                        .offset(x = (totalWidth * fraction) - 8.dp)
                )
            }
        }
    }
}

// ─── FORMATTING & COLOR HELPERS ───────────────────────────────────────────────

private val SLEEP_CLOCK_TIME_SHORT_FORMAT: DateTimeFormatter = DateTimeFormatter.ofPattern("h:mma")
private val SLEEP_DATE_FORMAT: DateTimeFormatter = DateTimeFormatter.ofPattern("EEE, MMM d")
private val SLEEP_CLOCK_24H_FORMAT: DateTimeFormatter = DateTimeFormatter.ofPattern("HH:mm")
private val SLEEP_CLOCK_AMPM_FORMAT: DateTimeFormatter = DateTimeFormatter.ofPattern("M/d h:mma")
private val SLEEP_EXPORT_FILE_FORMAT: DateTimeFormatter = DateTimeFormatter.ofPattern("yyyy-MM-dd_HHmmss", Locale.US)
private val SLEEP_WEEKDAY_SHORT_FORMAT: DateTimeFormatter = DateTimeFormatter.ofPattern("EEE")

private fun scoreColor(score: Int?): Color = when {
    score == null -> Color.Transparent
    score >= 80 -> EnvoyConnected
    score >= 70 -> EnvoyDistance
    score >= 50 -> EnvoyWarning
    else -> EnvoyHeartRate
}

private fun stageLabel(stage: String, classicMode: Boolean): String = when (stage) {
    "DEEP" -> if (classicMode) "Restful" else "Restful (Deep)"
    "REM" -> if (classicMode) "Light" else "REM (Est.)"
    "LIGHT" -> "Light"
    "AWAKE" -> "Awake"
    else -> "Unknown"
}

private fun stageColor(stage: String): Color = when (stage) {
    "DEEP" -> EnvoyPrimary
    "REM" -> Color(0xFF38BDF8)
    "LIGHT" -> EnvoyDistance
    "AWAKE" -> MsHealthAwakeCoral
    else -> Color(0xFF64748B)
}

private fun sleepClockTimeShort(time: Long, use24h: Boolean = false): String =
    if (time <= 0L) "—"
    else if (use24h) Instant.ofEpochMilli(time).atZone(ZoneId.systemDefault())
        .format(SLEEP_CLOCK_24H_FORMAT.withLocale(Locale.getDefault()))
    else Instant.ofEpochMilli(time).atZone(ZoneId.systemDefault())
        .format(SLEEP_CLOCK_TIME_SHORT_FORMAT.withLocale(Locale.getDefault()))
        .lowercase(Locale.getDefault())
        .replace("m", "")

private fun sleepDuration(seconds: Long): String = "${seconds / 3600}h ${(seconds % 3600) / 60}m"

private fun sleepDurationWithSeconds(seconds: Long): String =
    if (seconds < 3600L) "${seconds / 60}m ${seconds % 60}s"
    else "${seconds / 3600}h ${(seconds % 3600) / 60}m"

private fun sleepDate(time: Long): String =
    if (time <= 0L) "—" else Instant.ofEpochMilli(time).atZone(ZoneId.systemDefault())
        .format(SLEEP_DATE_FORMAT.withLocale(Locale.getDefault()))

@Composable
private fun sleepClock(time: Long): String {
    val use24h = LocalSleepUnits.current.use24HourClock
    return if (time <= 0L) "—"
    else BandUnitFormatter.formatClockTime(time, use24HourClock = use24h)
}

private fun sleepClockAmPm(time: Long): String =
    if (time <= 0L) "—" else Instant.ofEpochMilli(time).atZone(ZoneId.systemDefault())
        .format(SLEEP_CLOCK_AMPM_FORMAT.withLocale(Locale.getDefault()))
        .lowercase(Locale.getDefault())
