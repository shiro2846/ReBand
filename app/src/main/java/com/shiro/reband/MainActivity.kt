@file:Suppress("FunctionName")

package com.shiro.reband

import androidx.compose.foundation.focusGroup
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.LocalInputModeManager
import androidx.compose.ui.input.InputMode
import androidx.compose.ui.input.key.*
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.selection.selectable
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.paneTitle
import androidx.compose.runtime.saveable.rememberSaveable
import android.Manifest
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothManager
import android.content.BroadcastReceiver
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.ServiceConnection
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import android.os.IBinder
import android.util.Log
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.ImageDecoder
import android.net.Uri
import androidx.activity.ComponentActivity
import androidx.activity.viewModels
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.*
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import kotlin.time.Duration.Companion.milliseconds
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import android.app.Application
import androidx.core.content.ContextCompat
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.shiro.reband.ui.theme.*
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.time.Instant
import java.time.LocalTime
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.*

// ─── DATA PERSISTENCE STATS ────────────────────────────────────────────────

data class DbStats(
    val hrCount: Long = 0,
    val accelCount: Long = 0,
    val gyroCount: Long = 0,
    val stepCount: Long = 0,
    val skinTempCount: Long = 0,
    val batteryCount: Long = 0,
    val totalCount: Long = 0
)

// ─── VIEW MODEL ────────────────────────────────────────────────────────────

class BandViewModel(application: Application) : AndroidViewModel(application), BandClientCallback {

    private val db = AppDatabase.getDatabase(application)
    private val loggerArchive = SleepLogArchive(java.io.File(application.filesDir, "band_logger_archive"))
    private val archiveReplayMutex = Mutex()
    val dbStats = MutableStateFlow(DbStats())
    val isSmokeTestRunning = MutableStateFlow(false)
    val smokeTestStatus = MutableStateFlow("")
    val isSleepImporting = MutableStateFlow(false)
    val sleepImportProgress = MutableStateFlow<ImportProgress?>(null)
    val sleepImportStatus = MutableStateFlow<String?>(null)
    val sleepArchiveRanges = MutableStateFlow<List<SleepLogArchiveEntity>>(emptyList())
    val isSleepExporting = MutableStateFlow(false)
    val sleepExportStatus = MutableStateFlow<String?>(null)
    val bandSleepSessions = MutableStateFlow<List<BandSleepSessionEntity>>(emptyList())
    val latestBandSleepStats = MutableStateFlow<BandSleepStatistics?>(null)
    val isFetchingBandSleep = MutableStateFlow(false)
    val bandSleepFetchStatus = MutableStateFlow<String?>(null)
    val sleepSessionSamples = MutableStateFlow<List<BandSleepSampleEntity>>(emptyList())
    val sleepSessionRawObservations = MutableStateFlow<List<BandRawObservationEntity>>(emptyList())
    val sleepSummaryConflictCount = MutableStateFlow(0)
    val isSleepHeartRateCaptureEnabled = MutableStateFlow(false)
    val heartRateCheckInMode = MutableStateFlow(
        HeartRateCheckInMode.fromId(
            id = BandBleService.getPrefs(application).getString(BandBleService.PREF_HR_CHECKIN_MODE, null),
            legacySleepCaptureEnabled = BandBleService.getPrefs(application).getBoolean("sleep_heart_rate_capture", false)
        )
    )
    val isHeartRateCheckInActive = MutableStateFlow(false)
    val heartRateCheckInStatus = MutableStateFlow<String?>(null)
    private var serviceCheckInObserverJob: kotlinx.coroutines.Job? = null
    var selectedSession: BandSleepSessionEntity? = null
    private var sleepTimelineJob: kotlinx.coroutines.Job? = null
    private val sleepSyncCompletions = mutableListOf<() -> Unit>()
    private val fitnessSyncCompletions = mutableListOf<() -> Unit>()

    val latestRunStats = MutableStateFlow<BandRunStatistics?>(null)
    val latestWorkoutStats = MutableStateFlow<BandWorkoutStatistics?>(null)
    val isFetchingFitnessStats = MutableStateFlow(false)
    val bandWorkouts = MutableStateFlow<List<BandWorkoutSessionEntity>>(emptyList())
    val isImportingWorkouts = MutableStateFlow(false)
    val workoutImportStatus = MutableStateFlow<String?>(null)
    val workoutImportProgress = MutableStateFlow<ImportProgress?>(null)

    private var lastAccelDbTime = 0L
    private var lastGyroDbTime = 0L
    private var lastDbStatsRefresh = 0L
    private var connectionInitializationGeneration = 0L
    private val tileRefreshCompletions = mutableListOf<() -> Unit>()

    val currentDeviceAddress = MutableStateFlow<String?>(null)
    val currentDeviceName = MutableStateFlow<String?>("Microsoft Band")
    val managedTiles = MutableStateFlow<List<BandTileItem>>(emptyList())
    val lastVerifiedBandTiles = MutableStateFlow<List<BandTileItem>>(emptyList())
    private val verifiedTilesByDevice = mutableMapOf<String, List<BandTileItem>>()
    val tileStripCapacity = MutableStateFlow(0)
    val tileStripAllocatedCapacity = MutableStateFlow(0)
    val isStripSyncing = MutableStateFlow(false)
    val hasPendingTileChanges = MutableStateFlow(false)
    val tileOperationStatus = MutableStateFlow<String?>(null)
    val knownDeviceAddresses = MutableStateFlow<List<String>>(emptyList())

    // ── Milestone 2: Live Built-in Tiles (Weather, Calendar, Quick Replies, Per-Tile Settings) ──
    val liveTilesSettings = MutableStateFlow(BandLiveTilesPreferences.load(application))
    val latestWeatherForecast = MutableStateFlow<BandWeatherForecast?>(null)
    val upcomingCalendarEvents = MutableStateFlow<List<BandCalendarEvent>>(emptyList())
    val isSyncingWeather = MutableStateFlow(false)
    val weatherSyncStatus = MutableStateFlow<String?>(null)
    val isSyncingCalendar = MutableStateFlow(false)
    val calendarSyncStatus = MutableStateFlow<String?>(null)
    val isSyncingQuickReplies = MutableStateFlow(false)
    val quickReplyStatus = MutableStateFlow<String?>(null)

    // ── Web Tiles (Official v1 Builder, Importer & Background Sync) ──────────
    val webTileManager: WebTileManager = WebTileManager.getInstance(application)
    val webTiles: StateFlow<List<WebTileSummary>> = webTileManager.webTiles
    val webTileStatusMessage = MutableStateFlow<String?>(null)
    val isWebTileBusy = MutableStateFlow(false)

    // ── Project 1: Long-Term Trends & Insights (daily_summaries + Vico) ─────
    val fitnessSubTab = MutableStateFlow(0) // 0 = Workouts, 1 = Trends & Insights, 2 = Guided Workouts, 3 = Golf
    val selectedTrendsTimeframe = MutableStateFlow(TrendsTimeframe.WEEK_7D)
    val trendsReport = MutableStateFlow<TrendsReport?>(null)
    val isLoadingTrends = MutableStateFlow(false)

    // ── Guided Workouts (LibraryFitnessPlans 0x9B04 / 0x9B85) ───────────────
    val guidedWorkoutPlans = MutableStateFlow(GuidedWorkoutRepository.loadPlans(application))
    val syncedGuidedWorkoutId = MutableStateFlow<String?>(null)
    val isSyncingGuidedWorkout = MutableStateFlow(false)
    val guidedWorkoutSyncStatus = MutableStateFlow<String?>(null)

    // ── Run & Bike On-Wrist Display Metrics (Facility 0xD0) ─────────────────
    val activityMetricsConfig = MutableStateFlow(BandActivityMetricsPreferences.load(application))
    val isSyncingActivityMetrics = MutableStateFlow(false)
    val activityMetricsStatus = MutableStateFlow<String?>(null)

    // ── Alarms & Native On-Band Reminders (Facility 0xD0 + AlarmManager) ────
    val bedtimeReminder = MutableStateFlow(BandRemindersPreferences.loadBedtime(application))
    val lightReminder = MutableStateFlow(BandRemindersPreferences.loadLight(application))
    val customAlarms = MutableStateFlow(BandRemindersPreferences.loadAlarms(application))
    val isSyncingReminders = MutableStateFlow(false)
    val remindersStatus = MutableStateFlow<String?>(null)

    // ── Golf Courses (Facility 0xA1 / LibraryGolf, Band 2) ──────────────────
    val golfCourses = MutableStateFlow(GolfCourseRepository.loadCourses(application))
    val syncedGolfCourseId = MutableStateFlow<String?>(null)
    val golfSearchResults = MutableStateFlow<List<GolfCourseSearchResult>>(emptyList())
    val isSearchingGolf = MutableStateFlow(false)
    val isSyncingGolf = MutableStateFlow(false)
    val golfStatus = MutableStateFlow<String?>(null)

    // ── Actionable Health Sensor Tools (Skin Temp, Stress/GSR, UV, Baro) ────
    val stressSnapshots = MutableStateFlow(BandSensorToolsStore.loadStressSnapshots(application))
    val uvToolPrefs = MutableStateFlow(BandSensorToolsStore.loadUvPrefs(application))
    val uvChecks = MutableStateFlow(BandSensorToolsStore.loadUvChecks(application))
    val altimeterRefHpa = MutableStateFlow(BandSensorToolsStore.loadAltimeterRefHpa(application))
    val activeQuickSampleSensor = MutableStateFlow<BandSensor?>(null)
    val quickSampleStatus = MutableStateFlow<String?>(null)
    private var quickSampleJob: kotlinx.coroutines.Job? = null

    // ── Starbucks, Loyalty Cards & Finance Tiles ────────────────────────────
    val starbucksCardNumber = MutableStateFlow(StarbucksCardPreferences.loadCardNumber(application))
    val isSyncingStarbucks = MutableStateFlow(false)
    val starbucksSyncStatus = MutableStateFlow<String?>(null)

    val loyaltyCards = MutableStateFlow(LoyaltyCardsPreferences.load(application))
    val isSyncingLoyaltyCards = MutableStateFlow(false)
    val loyaltyCardsSyncStatus = MutableStateFlow<String?>(null)

    val financeTileConfig = MutableStateFlow(FinanceTilePreferences.load(application))
    val isSyncingFinance = MutableStateFlow(false)
    val financeSyncStatus = MutableStateFlow<String?>(null)

    // ── Project 2: GPS Ephemeris (A-GPS) Manager ────────────────────────────
    val gpsEphemerisSettings = MutableStateFlow(BandGpsEphemerisPreferences.load(application))
    val gpsEphemerisValidity = MutableStateFlow<GpsEphemerisValidity?>(null)
    val gpsEphemerisStatus = MutableStateFlow<String?>(null)
    val isSyncingEphemeris = MutableStateFlow(false)

    private fun notifyWebTilesInstalledSet(tiles: List<BandTileInstaller.ParsedTileInfo>) {
        val ids = tiles.map { it.tileId }.toSet()
        webTileManager.reloadList(ids)
        bleService?.updateInstalledBandTileIds(ids)
    }

    init {
        BandAlarmScheduler.rescheduleAll(application)
        viewModelScope.launch(Dispatchers.IO) {
            try {
                val cutoff = System.currentTimeMillis() - 30L * 24 * 60 * 60 * 1000
                db.sensorDao().pruneLiveTelemetryOlderThan(cutoff)
            } catch (e: Exception) {
                if (e is CancellationException) throw e
                Log.w("BandViewModel", "Failed to prune old telemetry: ${e.message}")
            }
            refreshDbStats()
        }
        viewModelScope.launch(Dispatchers.IO) {
            try {
                val latestHr = db.sensorDao().getRecentHeartRates(1).firstOrNull()
                if (latestHr != null && hrReading.value == null) {
                    withContext(Dispatchers.Main) {
                        if (hrReading.value == null) {
                            hrReading.value = HeartRateReading(
                                bpm = latestHr.bpm,
                                quality = latestHr.quality,
                                timestamp = latestHr.timestamp
                            )
                        }
                    }
                }
            } catch (e: Exception) {
                if (e is CancellationException) throw e
                Log.w("BandViewModel", "Failed to restore recent HR: ${e.message}")
            }
        }
        viewModelScope.launch(Dispatchers.IO) {
            try {
                val workouts = db.workoutDao().getAllWorkouts()
                if (workouts.isNotEmpty()) {
                    withContext(Dispatchers.Main) {
                        if (currentDeviceAddress.value == null && bandWorkouts.value.isEmpty()) {
                            bandWorkouts.value = workouts
                        }
                    }
                }
            } catch (e: Exception) {
                if (e is CancellationException) throw e
                Log.w("BandViewModel", "Failed to restore workouts: ${e.message}")
            }
        }
        viewModelScope.launch(Dispatchers.IO) {
            try {
                val sessions = db.sleepDao().getAllSleepSessions()
                if (sessions.isNotEmpty()) {
                    withContext(Dispatchers.Main) {
                        if (currentDeviceAddress.value == null && bandSleepSessions.value.isEmpty()) {
                            bandSleepSessions.value = sessions
                        }
                    }
                }
            } catch (e: Exception) {
                if (e is CancellationException) throw e
                Log.w("BandViewModel", "Failed to restore sleep sessions: ${e.message}")
            }
        }
        viewModelScope.launch(Dispatchers.IO) {
            try {
                val known = db.bandTileDao().getKnownDeviceAddresses()
                withContext(Dispatchers.Main) {
                    knownDeviceAddresses.value = known
                    if (currentDeviceAddress.value == null && known.isNotEmpty()) {
                        loadTilesForDevice(known.firstOrNull { it.equals(meTileAddress, true) } ?: known.first())
                    }
                }
            } catch (e: Exception) {
                if (e is CancellationException) throw e
                Log.w("BandViewModel", "Failed to load known devices: ${e.message}")
            }
        }
    }

    fun refreshDbStats() {
        viewModelScope.launch(Dispatchers.IO) {
            try {
                val hr = db.sensorDao().getHeartRateCount()
                val accel = db.sensorDao().getAccelCount()
                val gyro = db.sensorDao().getGyroCount()
                val steps = db.sensorDao().getStepCount()
                val temp = db.sensorDao().getSkinTempCount()
                val batt = db.sensorDao().getBatteryCount()
                val total = hr + accel + gyro + steps + temp + batt
                dbStats.value = DbStats(
                    hrCount = hr,
                    accelCount = accel,
                    gyroCount = gyro,
                    stepCount = steps,
                    skinTempCount = temp,
                    batteryCount = batt,
                    totalCount = total
                )
                refreshActivityAndLastReadingsLocked()
            } catch (e: Exception) {
                Log.w("BandViewModel", "Failed to refresh DB stats: ${e.message}")
            }
        }
    }

    fun clearDatabase() {
        viewModelScope.launch(Dispatchers.IO) {
            try {
                archiveReplayMutex.withLock {
                    db.runInTransaction {
                        db.sensorDao().clearAllData()
                        db.sleepDao().clearArchiveReplayRevisions()
                    }
                }
                withContext(Dispatchers.Main) { stepReading.value = null }
                refreshDbStats()
                log("SQLite: Cleared all persisted sensor records")
            } catch (e: Exception) {
                log("SQLite error clearing database: ${e.message}")
            }
        }
    }

    fun refreshSleepArchive() {
        val deviceAddress = currentDeviceAddress.value ?: return
        viewModelScope.launch(Dispatchers.IO) {
            try {
                val archive = SleepLogArchive(java.io.File(getApplication<Application>().filesDir, "band_logger_archive"))
                val ranges = db.sleepDao().getArchivedRanges(archive.deviceKeyFor(deviceAddress))
                withContext(Dispatchers.Main) {
                    if (currentDeviceAddress.value == deviceAddress) sleepArchiveRanges.value = ranges
                }
            } catch (e: Exception) {
                if (e is CancellationException) throw e
                log("Sleep archive read failed: ${e.message}")
            }
        }
    }

    fun refreshBandSleepSessions() {
        val deviceAddress = currentDeviceAddress.value
        viewModelScope.launch(Dispatchers.IO) {
            try {
                val sessions = if (!deviceAddress.isNullOrBlank()) {
                    val archive = SleepLogArchive(java.io.File(getApplication<Application>().filesDir, "band_logger_archive"))
                    val deviceKey = archive.deviceKeyFor(deviceAddress)
                    db.sleepDao().getSleepSessions(deviceKey)
                } else {
                    db.sleepDao().getAllSleepSessions()
                }
                withContext(Dispatchers.Main) {
                    if (currentDeviceAddress.value == deviceAddress) bandSleepSessions.value = sessions
                }
            } catch (e: Exception) {
                if (e is CancellationException) throw e
                log("Band sleep sessions read failed: ${e.message}")
            }
        }
    }

    fun refreshBandWorkouts() {
        val deviceAddress = currentDeviceAddress.value
        viewModelScope.launch(Dispatchers.IO) {
            try {
                val workouts = if (!deviceAddress.isNullOrBlank()) {
                    val archive = SleepLogArchive(java.io.File(getApplication<Application>().filesDir, "band_logger_archive"))
                    val deviceKey = archive.deviceKeyFor(deviceAddress)
                    db.workoutDao().getWorkouts(deviceKey)
                } else {
                    db.workoutDao().getAllWorkouts()
                }
                withContext(Dispatchers.Main) {
                    if (currentDeviceAddress.value == deviceAddress) bandWorkouts.value = workouts
                }
            } catch (e: Exception) {
                if (e is CancellationException) throw e
                log("Band workouts read failed: ${e.message}")
            }
        }
    }

    fun fetchBandFitnessStats(onComplete: (() -> Unit)? = null) {
        onComplete?.let(fitnessSyncCompletions::add)
        if (isFetchingFitnessStats.value) return
        val client = bleService?.getBleClient()
        if (client == null || !client.isConnected || !client.isRfcommConnected) {
            val completions = fitnessSyncCompletions.toList()
            fitnessSyncCompletions.clear()
            completions.forEach { it() }
            return
        }
        val deviceAddress = client.connectedDevice?.address
        isFetchingFitnessStats.value = true
        viewModelScope.launch(Dispatchers.IO) {
            try {
                try {
                    val runStats = client.getRunStatisticsSync()
                    withContext(Dispatchers.Main) {
                        if (deviceAddress == currentDeviceAddress.value && runStats != null) latestRunStats.value = runStats
                    }
                } catch (e: Exception) {
                    if (e is CancellationException) throw e
                    Log.w("MainActivity", "Failed parsing run stats: ${e.message}")
                }
                delay(200.milliseconds)

                try {
                    val workoutStats = client.getWorkoutStatisticsSync()
                    withContext(Dispatchers.Main) {
                        if (deviceAddress == currentDeviceAddress.value && workoutStats != null) latestWorkoutStats.value = workoutStats
                    }
                } catch (e: Exception) {
                    if (e is CancellationException) throw e
                    Log.w("MainActivity", "Failed parsing workout stats: ${e.message}")
                }
                delay(200.milliseconds)

                withContext(Dispatchers.Main) {
                    if (deviceAddress == selectedConnectedBandAddress()) {
                        client.fetchCurrentStepsSnapshot { reading ->
                            if (reading != null && deviceAddress == selectedConnectedBandAddress() &&
                                bleService?.getBleClient() === client
                            ) onStepCountUpdate(reading)
                        }
                    }
                }
            } catch (e: Exception) {
                if (e is CancellationException) throw e
                Log.w("MainActivity", "fetchBandFitnessStats error: ${e.message}")
            } finally {
                isFetchingFitnessStats.value = false
                val completions = fitnessSyncCompletions.toList()
                fitnessSyncCompletions.clear()
                completions.forEach { it() }
            }
        }
    }

    fun exportWorkoutTcx(session: BandWorkoutSessionEntity, onReady: (java.io.File) -> Unit) {
        viewModelScope.launch(Dispatchers.IO) {
            val trackpoints = db.workoutDao().getTrackpointsForSession(session.sessionId)
            val file = TcxExporter.exportToFile(getApplication(), session, trackpoints)
            withContext(Dispatchers.Main) {
                onReady(file)
            }
        }
    }

    fun loadWorkoutTrackpoints(sessionId: String, onLoaded: (List<WorkoutTrackpointEntity>) -> Unit) {
        viewModelScope.launch(Dispatchers.IO) {
            val trackpoints = db.workoutDao().getTrackpointsForSession(sessionId)
            withContext(Dispatchers.Main) {
                onLoaded(trackpoints)
            }
        }
    }

    fun deleteWorkout(session: BandWorkoutSessionEntity) {
        viewModelScope.launch(Dispatchers.IO) {
            db.workoutDao().deleteImportedWorkout(session.sessionId)
            withContext(Dispatchers.Main) {
                bandWorkouts.update { workouts -> workouts.filterNot { it.sessionId == session.sessionId } }
            }
        }
    }

    fun importBandWorkouts() {
        if (isImportingWorkouts.value) return
        val client = bleService?.getBleClient()
        if (client == null || !client.isConnected || !client.isRfcommConnected) {
            workoutImportStatus.value = "Connect to the Band before importing recorded workouts."
            return
        }
        val deviceAddress = client.connectedDevice?.address ?: currentDeviceAddress.value
        if (deviceAddress.isNullOrBlank()) {
            workoutImportStatus.value = "The connected Band did not provide a device identity."
            return
        }

        isImportingWorkouts.value = true
        workoutImportProgress.value = null
        workoutImportStatus.value = "Reading Band logger metadata…"
        val archive = SleepLogArchive(java.io.File(getApplication<Application>().filesDir, "band_logger_archive"))
        val importer = SleepLogImporter(
            source = client,
            archive = archive,
            rangeChunkLimit = 256,
            onProgress = { if (currentDeviceAddress.value == deviceAddress) workoutImportProgress.value = it },
            onArchived = { chunk -> db.sleepDao().insertArchivedRange(SleepLogArchiveEntity.from(chunk)) }
        )
        val clearOnSync = _userSettings.value.clearBandLogsAfterSync
        client.importLoggerHistory(importer, deviceAddress, acknowledgeBandChunks = clearOnSync) { outcome ->
            viewModelScope.launch(Dispatchers.IO) {
                val deviceKey = archive.deviceKeyFor(deviceAddress)
                val decodeError = runCatching { replayArchivedBandLogs(deviceAddress) }.exceptionOrNull()
                val workoutsList = db.workoutDao().getWorkouts(deviceKey)
                val sleepList = db.sleepDao().getSleepSessions(deviceKey)
                withContext(Dispatchers.Main) {
                    if (currentDeviceAddress.value == deviceAddress) {
                        bandWorkouts.value = workoutsList
                        bandSleepSessions.value = sleepList
                        workoutImportStatus.value = outcome.fold(
                            onSuccess = { res ->
                                "Saved ${res.archivedChunks} of ${res.reportedChunks} chunk(s). ${res.note.orEmpty()} " +
                                        (decodeError?.let { "Replay stopped: ${it.message}" } ?: "Decoded ${workoutsList.size} workout(s).")
                            },
                            onFailure = { err ->
                                "Import stopped: ${err.message}. Decoded ${workoutsList.size} workout(s) from saved chunks."
                            }
                        )
                    }
                    isImportingWorkouts.value = false
                }
            }
        }
    }

    fun loadSleepSessionTimeline(session: BandSleepSessionEntity?) {
        selectedSession = session
        sleepTimelineJob?.cancel()
        sleepSessionSamples.value = emptyList()
        sleepSessionRawObservations.value = emptyList()
        sleepSummaryConflictCount.value = 0
        if (session == null) return
        val selectedAddress = currentDeviceAddress.value ?: return
        val selectedKey = SleepLogArchive(java.io.File(getApplication<Application>().filesDir, "band_logger_archive"))
            .deviceKeyFor(selectedAddress)
        if (session.deviceKey != selectedKey) return
        sleepTimelineJob = viewModelScope.launch(Dispatchers.IO) {
            launch {
                db.sleepDao().getSamplesForSessionFlow(session.deviceKey, session.startTime, session.endTime)
                    .collect { samples ->
                        if (currentDeviceAddress.value == selectedAddress) sleepSessionSamples.value = samples
                    }
            }
            launch {
                db.sleepDao().getRawObservationsForSessionFlow(session.deviceKey, session.startTime, session.endTime)
                    .collect { observations ->
                        if (currentDeviceAddress.value == selectedAddress) sleepSessionRawObservations.value = observations
                    }
            }
            launch {
                db.sleepDao().getSleepSummaryEvidenceFlow(session.deviceKey, session.startTime)
                    .collect { evidence ->
                        if (currentDeviceAddress.value == selectedAddress && selectedSession?.startTime == session.startTime) {
                            sleepSummaryConflictCount.value = evidence.count { it.summaryFingerprint != sleepSummaryFingerprint(session) }
                        }
                    }
            }
        }
    }

    fun setHeartRateCheckInMode(mode: HeartRateCheckInMode) {
        val service = bleService
        if (service != null) {
            service.heartRateCheckInMode = mode
            isSleepHeartRateCaptureEnabled.value = service.sleepHeartRateCaptureEnabled
            heartRateCheckInMode.value = service.heartRateCheckInMode
            activeSubscriptions.update {
                if (service.isLiveHeartRateEnabled) it + BandSensor.HeartRate else it - BandSensor.HeartRate
            }
        } else {
            BandBleService.getPrefs(getApplication()).edit()
                .putString(BandBleService.PREF_HR_CHECKIN_MODE, mode.id)
                .putBoolean("sleep_heart_rate_capture", mode.recordsSleepHeartRate)
                .apply()
            heartRateCheckInMode.value = mode
            isSleepHeartRateCaptureEnabled.value = mode.recordsSleepHeartRate
        }
        log("Heart rate check-in mode: ${mode.label}")
    }

    fun triggerHeartRateCheckInNow() {
        val service = bleService ?: return
        service.triggerHeartRateCheckInNow()
        log("Started one-shot heart rate check-in")
    }

    fun setSleepHeartRateCaptureEnabled(enabled: Boolean) {
        val targetMode = if (enabled) {
            if (heartRateCheckInMode.value == HeartRateCheckInMode.OFF) HeartRateCheckInMode.EVERY_10_MIN
            else heartRateCheckInMode.value
        } else {
            HeartRateCheckInMode.OFF
        }
        setHeartRateCheckInMode(targetMode)
    }

    /** A user-requested sleep sync needs both the summary and the logger timeline. */
    fun syncBandSleepData() {
        if (isFetchingBandSleep.value || isSleepImporting.value) return
        val address = currentDeviceAddress.value ?: return
        fetchBandSleepData {
            // A delayed completion must never import history from a different Band.
            if (currentDeviceAddress.value == address && isConnected.value) {
                importBandSleepHistory()
            }
        }
    }

    /** Fetch the authoritative completed-session summary on the serialized Cargo executor. */
    fun fetchBandSleepData(onComplete: (() -> Unit)? = null) {
        onComplete?.let(sleepSyncCompletions::add)
        if (isFetchingBandSleep.value) return
        val client = bleService?.getBleClient()
        if (client == null || !client.isReadyForTileOperations()) {
            bandSleepFetchStatus.value = "Connect to the Band before syncing sleep."
            val completions = sleepSyncCompletions.toList()
            sleepSyncCompletions.clear()
            completions.forEach { it() }
            return
        }
        val address = client.connectedDevice?.address
        if (address == null || currentDeviceAddress.value != address) {
            val completions = sleepSyncCompletions.toList()
            sleepSyncCompletions.clear()
            completions.forEach { it() }
            return
        }
        val archive = SleepLogArchive(java.io.File(getApplication<Application>().filesDir, "band_logger_archive"))
        val deviceKey = archive.deviceKeyFor(address)
        isFetchingBandSleep.value = true
        bandSleepFetchStatus.value = "Syncing completed sleep session…"
        client.getSleepStatistics { result ->
            viewModelScope.launch(Dispatchers.IO) {
                try {
                    if (result is CommandResult.Failure) throw java.io.IOException(result.error)
                    val stats = (result as? CommandResult.Success)?.value as? BandSleepStatistics
                    if (stats != null && stats.hasData) {
                        db.sleepDao().insertSleepSession(BandSleepSessionEntity.from(deviceKey, stats))
                    }
                    val sessions = db.sleepDao().getSleepSessions(deviceKey)
                    withContext(Dispatchers.Main) {
                        if (currentDeviceAddress.value == address) {
                            latestBandSleepStats.value = stats
                            bandSleepSessions.value = sessions
                            bandSleepFetchStatus.value = if (stats != null && stats.hasData) {
                                "Sleep synced: ${stats.sleepMinutes}m asleep, ${stats.sleepEfficiency}% efficiency."
                            } else {
                                "No completed sleep session is available. Record and finish sleep using the Band’s Sleep tile, then sync again."
                            }
                        }
                    }
                } catch (e: Exception) {
                    if (e is CancellationException) throw e
                    log("Sleep sync failed: ${e.message}")
                    if (currentDeviceAddress.value == address) {
                        bandSleepFetchStatus.value = "Sleep sync failed: ${e.message}"
                    }
                } finally {
                    isFetchingBandSleep.value = false
                    withContext(Dispatchers.Main) {
                        val completions = sleepSyncCompletions.toList()
                        sleepSyncCompletions.clear()
                        completions.forEach { it() }
                    }
                }
            }
        }
    }

    private suspend fun replayArchivedBandLogs(address: String) = withContext(Dispatchers.IO) {
        archiveReplayMutex.withLock { replayChangedArchive(address) }
    }

    /** Replay the latest contiguous stream, retaining decoder state across archive files. */
    private suspend fun replayChangedArchive(address: String) {
        val deviceKey = loggerArchive.deviceKeyFor(address)
        val directory = java.io.File(getApplication<Application>().filesDir, "band_logger_archive/$deviceKey")
        val archivedChunks = db.sleepDao().getArchivedRanges(deviceKey).map { row ->
            require(row.fileName == java.io.File(row.fileName).name) { "Invalid archive file name" }
            ArchivedChunk(deviceKey, ChunkRangeMetadata(row.startSeq, row.endSeq, row.byteCount),
                java.io.File(directory, row.fileName), row.sha256)
        }
        val contiguousChunks = ArchivedSensorLogReplay.selectLatestContiguousChain(archivedChunks)
        if (contiguousChunks.isEmpty()) return
        val revision = ArchivedSensorLogReplay.revision(contiguousChunks)
        if (db.sleepDao().getArchiveReplayRevision(deviceKey) == revision) return
        val parseResult = ArchivedSensorLogReplay.open(loggerArchive, contiguousChunks).use { stream ->
            SensorLogParser.parse(stream, deviceKey, contiguousChunks)
        }
        val hasWorkoutChanges = parseResult.workouts.isNotEmpty() ||
                parseResult.workoutSummaryAliases.isNotEmpty() || parseResult.unconfirmedWorkoutIds.isNotEmpty()
        db.runInTransaction {
            if (hasWorkoutChanges) {
                db.workoutDao().replayWorkouts(
                    parseResult.workouts, parseResult.trackpoints,
                    parseResult.workoutSummaryAliases, parseResult.unconfirmedWorkoutIds
                )
            }
            if (parseResult.stepRecords.isNotEmpty()) db.sensorDao().insertSteps(parseResult.stepRecords)
            for (record in parseResult.recoveredSleepSummaries) {
                check(record.sourceSpans.isNotEmpty()) { "Recovered sleep summary has no archive location" }
                val locations = org.json.JSONArray().apply {
                    record.sourceSpans.forEach { span ->
                        put(org.json.JSONObject().apply {
                            put("fileName", span.fileName)
                            put("sha256", span.sha256)
                            put("byteOffset", span.byteOffset)
                            put("byteCount", span.byteCount)
                        })
                    }
                }
                db.sleepDao().insertSleepSummaryEvidence(SleepSummaryEvidenceEntity(
                    deviceKey, record.payloadSha256, record.session.startTime, record.session.endTime,
                    sleepSummaryFingerprint(record.session), record.payloadHex, 7,
                    record.decoderVersion, record.streamOffset, locations.toString()
                ))
                db.sleepDao().insertSleepSession(record.session)
            }

            // Offline Auto-Sleep Detection (works on stock & custom firmware, even if phone died overnight)
            val existingSessions = db.sleepDao().getSleepSessions(deviceKey)
            val autoDetected = AutoSleepSessionDetector.detectSessions(
                deviceKey = deviceKey,
                observations = parseResult.rawObservations,
                stepRecords = parseResult.stepRecords,
                existingSessions = existingSessions
            )
            for (autoSession in autoDetected) {
                db.sleepDao().insertSleepSession(autoSession)
            }

            // Retain tentative raw-tag HR decodes for investigation, excluded from recorded HR assessment.
            if (parseResult.sleepSamples.isNotEmpty()) {
                db.sleepDao().insertSamples(parseResult.sleepSamples)
            }

            if (parseResult.rawObservations.isNotEmpty()) {
                db.sleepDao().insertRawObservations(parseResult.rawObservations)
            }
            db.sleepDao().setArchiveReplayRevision(ArchiveReplayRevision(deviceKey, revision))
        }
        val updatedWorkouts = if (hasWorkoutChanges) db.workoutDao().getWorkouts(deviceKey) else null
        val updatedSleep = if (parseResult.recoveredSleepSummaries.isNotEmpty() || parseResult.rawObservations.isNotEmpty()) {
            db.sleepDao().getSleepSessions(deviceKey)
        } else null
        val refreshedSelection = selectedSession?.takeIf { it.deviceKey == deviceKey }?.let {
            db.sleepDao().getSleepSession(it.deviceKey, it.startTime)
        }

        // Compare tentative raw records only against an authoritative firmware summary.
        val latestSession = db.sleepDao().getSleepSessions(deviceKey).firstOrNull(::isVerifiedSleepSession)
        parseResult.coverageReport?.let { report ->
            Log.i(
                "SleepReplay",
                "Archive seq=${report.minSequenceId}..${report.maxSequenceId}, " +
                    "time=${report.minTimestampMillis}..${report.maxTimestampMillis}, " +
                    "candidateHrSamples=${report.candidateHeartRateSampleCount}, " +
                    "candidateSleepRecords=${report.candidateSleepRecords.size}, " +
                    "boundsEncloseLatestVerifiedSession=${latestSession?.let { report.coversSession(it) }}"
            )
            for (candidate in report.candidateSleepRecords) {
                val anchorMatches = latestSession?.let { candidate.matchKnownSessionAnchors(it) }.orEmpty()
                Log.i(
                    "SleepReplay",
                    "Candidate ${candidate.tagName} seq=${candidate.sequenceId} ts=${candidate.timestampMillis} " +
                        "len=${candidate.payloadLength} hex=${candidate.payloadHex} matches=$anchorMatches"
                )
            }
        }

        withContext(Dispatchers.Main) {
            if (currentDeviceAddress.value == address) {
                if (updatedWorkouts != null) {
                    bandWorkouts.value = updatedWorkouts
                }
                if (updatedSleep != null) {
                    bandSleepSessions.value = updatedSleep
                }
                loadSleepSessionTimeline(refreshedSelection ?: selectedSession)
            }
        }
    }

    fun exportRawSleepData(destination: Uri, address: String, sessionStart: Long?) {
        if (isSleepExporting.value) return
        isSleepExporting.value = true
        sleepExportStatus.value = "Preparing raw sleep data…"
        viewModelScope.launch(Dispatchers.IO) {
            var temporary: java.io.File? = null
            val app = getApplication<Application>()
            try {
                val archiveRoot = java.io.File(app.filesDir, "band_logger_archive")
                val archive = SleepLogArchive(archiveRoot)
                val key = archive.deviceKeyFor(address)
                val rows = db.sleepDao().getArchivedRanges(key).sortedBy { it.startSeq }
                require(rows.isNotEmpty()) { "No recorded history has been saved for this Band. Sync sleep first." }
                val chunks = rows.map { row ->
                    require(row.fileName == java.io.File(row.fileName).name) { "Invalid archive file name" }
                    ArchivedChunk(key, ChunkRangeMetadata(row.startSeq, row.endSeq, row.byteCount),
                        java.io.File(java.io.File(archiveRoot, key), row.fileName), row.sha256)
                }
                val session = sessionStart?.let { start ->
                    requireNotNull(db.sleepDao().getSleepSessions(key).find { it.startTime == start }) {
                        "The selected sleep summary is no longer available. Select a session and try again."
                    }
                }
                val summary = session?.let {
                    org.json.JSONObject().apply {
                        put("summarySource", it.summarySource)
                        put("startTimeEpochMillis", it.startTime)
                        put("endTimeEpochMillis", it.endTime)
                        put("durationSeconds", it.durationSeconds)
                        put("timeAsleepSeconds", it.timeAsleepSeconds)
                        put("timeAwakeSeconds", it.timeAwakeSeconds)
                        put("timeToFallAsleepSeconds", it.timeToFallAsleepSeconds)
                        put("timesWokeUp", it.timesWokeUp)
                        put("restingHeartRateBpm", it.restingHeartRate)
                        put("caloriesBurned", it.caloriesBurned)
                        put("nativeEfficiencyPercent", it.nativeEfficiency ?: org.json.JSONObject.NULL)
                        put("feeling", it.feeling)
                        put("importedAtEpochMillis", it.importedAt)
                    }
                }
                val liveHeartRate = session?.let {
                    SleepLiveHeartRateExport.create(it, db.sleepDao().getLiveSamplesForSession(key, it.startTime, it.endTime))
                }
                val manifest = org.json.JSONObject().apply {
                    put("formatVersion", 2)
                    put("exportedAtUtc", java.time.Instant.now().toString())
                    put("deviceKey", key)
                    put("scope", "all_saved_raw_history_for_device_plus_live_hr_for_selected_session")
                    put("sessionCoverage", "unknown; archives are not trimmed to the selected session")
                    put("summaryFormat", "stored_decoded_metrics_not_original_54_byte_response")
                    put("selectedSession", summary ?: org.json.JSONObject.NULL)
                    put("liveHeartRate", org.json.JSONObject().apply {
                        put("path", if (liveHeartRate != null) "live-heart-rate.csv" else org.json.JSONObject.NULL)
                        put("status", liveHeartRate?.status ?: "no_selected_session")
                        put("scope", "selected_session_only")
                        put("deviceKey", key)
                        put("startTimeEpochMillisInclusive", liveHeartRate?.startTime ?: org.json.JSONObject.NULL)
                        put("endTimeEpochMillisExclusive", liveHeartRate?.endTime ?: org.json.JSONObject.NULL)
                        put("timestampMeaning", "phone_receipt_wall_clock_not_band_acquisition_time")
                        put("source", "LIVE_BAND")
                        put("captureFilter", "locked_live_hr_only_raw_quality_not_stored")
                        put("sampleCount", liveHeartRate?.sampleCount ?: 0)
                        put("byteCount", liveHeartRate?.csvBytes?.size ?: org.json.JSONObject.NULL)
                        put("sha256", liveHeartRate?.sha256 ?: org.json.JSONObject.NULL)
                        put("continuousCoverage", "unknown")
                    })
                    put("summaryEvidence", org.json.JSONArray().apply {
                        session?.let { selected ->
                            db.sleepDao().getSleepSummaryEvidence(key, selected.startTime).forEach { evidence ->
                                put(org.json.JSONObject().apply {
                                    put("payloadSha256", evidence.payloadSha256)
                                    put("payloadHex", evidence.payloadHex)
                                    put("recordVersion", evidence.recordVersion)
                                    put("decoderVersion", evidence.decoderVersion)
                                    put("streamOffset", evidence.streamOffset)
                                    put("sourceLocations", org.json.JSONArray(evidence.sourceLocationsJson))
                                    put("matchesSelectedSummary", evidence.summaryFingerprint == sleepSummaryFingerprint(selected))
                                })
                            }
                        }
                    })
                    put("archives", org.json.JSONArray().apply {
                        rows.forEach { row ->
                            put(org.json.JSONObject().apply {
                                put("path", "raw/${row.fileName}")
                                put("startSequence", row.startSeq)
                                put("endSequence", row.endSeq)
                                put("byteCount", row.byteCount)
                                put("sha256", row.sha256)
                                put("importedAtEpochMillis", row.importedAt)
                            })
                        }
                    })
                }
                val staged = java.io.File.createTempFile("sleep-export-", ".zip", app.cacheDir)
                temporary = staged
                staged.outputStream().use { SleepDataExporter.write(archive, chunks, manifest.toString(2), it, liveHeartRate) }
                sleepExportStatus.value = "Saving ZIP…"
                val output = app.contentResolver.openOutputStream(destination, "w")
                    ?: throw java.io.IOException("Unable to open the selected save location")
                output.use { target -> staged.inputStream().use { it.copyTo(target) } }
                sleepExportStatus.value = "Exported ${rows.size} raw history range${if (rows.size == 1) "" else "s"} as a ZIP." +
                    when {
                        liveHeartRate == null -> " No sleep session selected for live HR export."
                        liveHeartRate.sampleCount == 0 -> " No saved live HR readings for the selected session."
                        else -> " Included ${liveHeartRate.sampleCount} saved live HR readings for the selected session."
                    }
            } catch (e: Exception) {
                val removed = runCatching {
                    android.provider.DocumentsContract.deleteDocument(app.contentResolver, destination)
                }.getOrDefault(false)
                if (e is CancellationException) throw e
                sleepExportStatus.value = "Export failed: ${e.message ?: "Unable to save ZIP"}." +
                    if (removed) "" else " An empty or incomplete file may remain at the save location."
            } finally {
                temporary?.delete()
                isSleepExporting.value = false
            }
        }
    }

    fun importBandSleepHistory() {
        if (isSleepImporting.value) return
        val client = bleService?.getBleClient()
        if (client == null || !client.isReadyForTileOperations()) {
            sleepImportStatus.value = "Connect to the Band before capturing recorded sleep history."
            return
        }
        val address = client.connectedDevice?.address ?: return
        if (currentDeviceAddress.value != address) return
        isSleepImporting.value = true
        sleepImportProgress.value = null
        sleepImportStatus.value = "Capturing recorded Band logs…"
        val archive = SleepLogArchive(java.io.File(getApplication<Application>().filesDir, "band_logger_archive"))
        val importer = SleepLogImporter(
            source = client,
            archive = archive,
            rangeChunkLimit = 256,
            onProgress = { if (currentDeviceAddress.value == address) sleepImportProgress.value = it },
            onArchived = { chunk -> db.sleepDao().insertArchivedRange(SleepLogArchiveEntity.from(chunk)) }
        )
        val clearOnSync = _userSettings.value.clearBandLogsAfterSync
        client.importLoggerHistory(importer, address, acknowledgeBandChunks = clearOnSync) { outcome ->
            viewModelScope.launch(Dispatchers.IO) {
                try {
                    val replayError = runCatching { replayArchivedBandLogs(address) }.exceptionOrNull()
                    if (replayError != null) {
                        Log.w("SleepReplay", "replayArchivedBandLogs failed for $address: ${replayError.message}", replayError)
                    }
                    val key = archive.deviceKeyFor(address)
                    val ranges = db.sleepDao().getArchivedRanges(key)
                    val sessions = db.sleepDao().getSleepSessions(key)
                    val workouts = db.workoutDao().getWorkouts(key)
                    withContext(Dispatchers.Main) {
                        if (currentDeviceAddress.value == address) {
                            sleepArchiveRanges.value = ranges
                            bandSleepSessions.value = sessions
                            bandWorkouts.value = workouts
                            sleepImportStatus.value = outcome.fold(
                                onSuccess = { result ->
                                    val coverage = if (result.complete) "Saved ${result.archivedChunks} logger chunks."
                                    else "Saved ${result.archivedChunks} of ${result.reportedChunks} logger chunks. ${result.note.orEmpty()}"
                                    val clearedNote = if (clearOnSync && result.archivedChunks > 0) " Cleared synced chunks from Band." else ""
                                    "$coverage$clearedNote " + (replayError?.let { "Replay stopped: ${it.message}. " } ?: "")
                                },
                                onFailure = { error -> "Log capture stopped: ${error.message}. Saved raw data is retained." }
                            )
                        }
                    }
                } catch (e: Exception) {
                    if (e is CancellationException) throw e
                    withContext(Dispatchers.Main) {
                        if (currentDeviceAddress.value == address) sleepImportStatus.value = "Log capture failed: ${e.message}"
                    }
                } finally {
                    withContext(Dispatchers.Main) {
                        isSleepImporting.value = false
                    }
                }
            }
        }
    }

    private fun checkDbRefreshThrottled() {
        val now = System.currentTimeMillis()
        if (now - lastDbStatsRefresh >= 2000L) {
            lastDbStatsRefresh = now
            refreshDbStats()
        }
    }

    private val _logs = MutableStateFlow<List<String>>(emptyList())
    val logs: StateFlow<List<String>> = _logs.asStateFlow()

    internal val sleepMonitorState = MutableStateFlow(SleepMonitor.State())
    private val _isConnected = MutableStateFlow(false)
    val isConnected: StateFlow<Boolean> = _isConnected.asStateFlow()

    private val _deviceInfo = MutableStateFlow<DeviceInfo?>(null)
    val deviceInfo: StateFlow<DeviceInfo?> = _deviceInfo.asStateFlow()

    private val _bandClass = MutableStateFlow(BandClass.UNKNOWN)
    val bandClass: StateFlow<BandClass> = _bandClass.asStateFlow()

    private val _batteryInfo = MutableStateFlow<BatteryInfo?>(null)
    val batteryInfo: StateFlow<BatteryInfo?> = _batteryInfo.asStateFlow()
    val isRefreshingBattery = MutableStateFlow(false)

    // Sensor States
    val hrReading = MutableStateFlow<HeartRateReading?>(null)
    val accelReading = MutableStateFlow<AccelReading?>(null)
    val gyroReading = MutableStateFlow<GyroReading?>(null)
    val stepReading = MutableStateFlow<StepReading?>(null)
    val todayStartMillis = MutableStateFlow(localDayStart(System.currentTimeMillis()))
    val skinTempReading = MutableStateFlow<SkinTempReading?>(null)
    val gsrReading = MutableStateFlow<GsrReading?>(null)
    val uvReading = MutableStateFlow<UVReading?>(null)
    val ambientLightReading = MutableStateFlow<AmbientLightReading?>(null)
    val barometerReading = MutableStateFlow<BarometerReading?>(null)
    val rrIntervalReading = MutableStateFlow<RRIntervalReading?>(null)
    val elevationReading = MutableStateFlow<ElevationReading?>(null)
    val caloriesReading = MutableStateFlow<CaloriesReading?>(null)
    val distanceReading = MutableStateFlow<DistanceReading?>(null)
    val contactState = MutableStateFlow<Boolean?>(null)
    val contactReading = MutableStateFlow<DeviceContactReading?>(null)

    // Milestone 1: User Profile, Units, Goals, Weekly History & Last-Recorded Vitals
    private val _userSettings = MutableStateFlow(BandUserPreferences.load(application))
    val userSettings: StateFlow<BandUserSettings> = _userSettings.asStateFlow()

    val weeklyActivityHistory = MutableStateFlow<List<DailyActivityPoint>>(emptyList())
    val lastRecordedSkinTemp = MutableStateFlow<SkinTempRecord?>(null)
    val recentSkinTemps = MutableStateFlow<List<SkinTempRecord>>(emptyList())
    val lastRecordedHeartRate = MutableStateFlow<HeartRateRecord?>(null)

    val weightEntries = MutableStateFlow<List<WeightEntryEntity>>(emptyList())

    val isSyncingProfile = MutableStateFlow(false)
    val profileSyncStatus = MutableStateFlow<String?>(null)
    val lastTimeSyncMillis = MutableStateFlow<Long?>(null)

    private val dailyStepsClockReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            restoreDailySteps()
            refreshActivityAndLastReadings()
        }
    }

    init {
        ContextCompat.registerReceiver(application, dailyStepsClockReceiver, IntentFilter().apply {
            addAction(Intent.ACTION_DATE_CHANGED)
            addAction(Intent.ACTION_TIME_CHANGED)
            addAction(Intent.ACTION_TIMEZONE_CHANGED)
        }, ContextCompat.RECEIVER_NOT_EXPORTED)
        refreshActivityAndLastReadings()
        viewModelScope.launch(Dispatchers.IO) {
            AppDatabase.getDatabase(application).weightDao().observeAll().collect { entries ->
                weightEntries.value = entries
            }
        }
    }

    fun updateUserSettings(updated: BandUserSettings) {
        val saved = BandUserPreferences.save(getApplication(), updated)
        _userSettings.value = saved
    }

    fun updateClearBandLogsAfterSync(enabled: Boolean) {
        updateUserSettings(_userSettings.value.copy(clearBandLogsAfterSync = enabled))
    }

    fun logWeightEntry(weightKg: Double, note: String = "", syncToBandProfile: Boolean = true) {
        val cleanKg = weightKg.coerceIn(35.0, 250.0)
        viewModelScope.launch(Dispatchers.IO) {
            AppDatabase.getDatabase(getApplication()).weightDao().insert(
                WeightEntryEntity(
                    timestamp = System.currentTimeMillis(),
                    weightKg = cleanKg,
                    note = note.trim().take(80)
                )
            )
        }
        val updated = _userSettings.value.copy(weightKg = cleanKg)
        if (syncToBandProfile) {
            saveAndSyncProfile(updated)
        } else {
            updateUserSettings(updated)
        }
    }

    fun deleteWeightEntry(id: Long) {
        viewModelScope.launch(Dispatchers.IO) {
            AppDatabase.getDatabase(getApplication()).weightDao().deleteById(id)
        }
    }

    fun updateHealthGoals(
        stepGoal: Int,
        calorieGoal: Int,
        sleepGoalMinutes: Int,
        targetWeightKg: Double
    ) {
        val updated = _userSettings.value.copy(
            stepGoal = stepGoal,
            calorieGoal = calorieGoal,
            sleepGoalMinutes = sleepGoalMinutes,
            targetWeightKg = targetWeightKg
        )
        saveAndSyncProfile(updated)
    }

    fun saveAndSyncProfile(updated: BandUserSettings) {
        val saved = BandUserPreferences.save(getApplication(), updated)
        _userSettings.value = saved
        val client = bleService?.getBleClient()
        if (client == null || !client.isReadyForTileOperations()) {
            profileSyncStatus.value = "Saved on phone (connect Band to sync)"
            return
        }
        isSyncingProfile.value = true
        profileSyncStatus.value = "Syncing profile & units to Band…"
        val profileStruct = saved.toProfileStruct()
        client.setUserProfile(profileStruct) { result ->
            viewModelScope.launch(Dispatchers.Main) {
                isSyncingProfile.value = false
                when (result) {
                    is CommandResult.Success, is CommandResult.RawBytes -> {
                        profileSyncStatus.value = "Profile & units synced to Band"
                        log("Synced user profile & units to Band (${saved.displayName}, ${if (saved.distanceMetric) "km" else "mi"}, ${if (saved.tempMetric) "°C" else "°F"}, ${if (saved.use24HourClock) "24h" else "12h"})")
                    }
                    is CommandResult.Failure -> {
                        profileSyncStatus.value = "Saved on phone · Band sync failed: ${result.error}"
                        log("Profile sync failed: ${result.error}")
                    }
                }
            }
        }
    }

    fun readProfileFromBand() {
        val client = bleService?.getBleClient()
        if (client == null || !client.isReadyForTileOperations()) {
            profileSyncStatus.value = "Connect your Band to read its profile"
            return
        }
        isSyncingProfile.value = true
        profileSyncStatus.value = "Reading profile from Band…"
        client.getUserProfile { result ->
            viewModelScope.launch(Dispatchers.Main) {
                isSyncingProfile.value = false
                result.onSuccess { bandProfile ->
                    val merged = BandUserPreferences.save(
                        getApplication(),
                        _userSettings.value.mergeFromBandProfile(bandProfile)
                    )
                    _userSettings.value = merged
                    profileSyncStatus.value = "Loaded profile from Band (${merged.displayName})"
                    log("Read Band profile: ${merged.displayName}, ${merged.heightCm}cm, ${"%.0f".format(Locale.US, merged.weightKg)}kg")
                }.onFailure { err ->
                    profileSyncStatus.value = "Could not read Band profile: ${err.message}"
                    log("Read Band profile failed: ${err.message}")
                }
            }
        }
    }

    fun saveDailyGoals(stepGoal: Int, calorieGoal: Int) {
        val saved = BandUserPreferences.save(
            getApplication(),
            _userSettings.value.copy(stepGoal = stepGoal, calorieGoal = calorieGoal)
        )
        _userSettings.value = saved
        val client = bleService?.getBleClient()
        if (client == null || !client.isReadyForTileOperations()) {
            profileSyncStatus.value = "Goals saved on phone (connect Band to sync)"
            return
        }
        client.setDailyGoals(steps = saved.stepGoal, calories = saved.calorieGoal) { result ->
            viewModelScope.launch(Dispatchers.Main) {
                when (result) {
                    is CommandResult.Success, is CommandResult.RawBytes -> {
                        profileSyncStatus.value = "Daily goals synced to Band"
                        log("Synced daily goals to Band: ${saved.stepGoal} steps, ${saved.calorieGoal} kcal")
                    }
                    is CommandResult.Failure -> {
                        profileSyncStatus.value = "Goals saved locally · Band sync failed"
                        log("GoalTracker_Set failed: ${result.error}")
                    }
                }
            }
        }
    }

    fun syncClockAndTimezoneNow() {
        val service = bleService
        if (service == null || service.getBleClient()?.isReadyForTileOperations() != true) {
            profileSyncStatus.value = "Connect your Band to sync its clock"
            return
        }
        profileSyncStatus.value = "Syncing time & timezone…"
        service.syncClockAndTimezoneIfNeeded(force = true) { result ->
            viewModelScope.launch(Dispatchers.Main) {
                when (result) {
                    is CommandResult.Success, is CommandResult.RawBytes -> {
                        lastTimeSyncMillis.value = service.lastTimeSyncMillis.takeIf { it > 0L }
                            ?: System.currentTimeMillis()
                        profileSyncStatus.value = "Clock & timezone synced to Band"
                        log("Synced UTC time & timezone (${java.util.TimeZone.getDefault().id}) to Band")
                    }
                    is CommandResult.Failure -> {
                        profileSyncStatus.value = "Clock sync failed: ${result.error}"
                        log("Clock/timezone sync failed: ${result.error}")
                    }
                }
            }
        }
    }

    // ── Milestone 2: Weather, Calendar, Quick Replies & Per-Tile Settings ────

    fun updateLiveTilesSettings(transform: (BandLiveTilesSettings) -> BandLiveTilesSettings) {
        val updated = transform(liveTilesSettings.value)
        BandLiveTilesPreferences.save(getApplication(), updated)
        liveTilesSettings.value = updated
        bleService?.reconcileLiveTilesAutoSync(triggerImmediatelyIfStale = false)
    }

    fun syncWeatherNow(
        manualCityOverride: String? = null,
        uploadLayoutsAndIcons: Boolean = false
    ) {
        if (isSyncingWeather.value) return
        val service = bleService
        if (service == null || service.getBleClient()?.isReadyForTileOperations() != true) {
            weatherSyncStatus.value = "Connect your Band to sync Weather"
            return
        }
        isSyncingWeather.value = true
        weatherSyncStatus.value = "Fetching forecast from Open-Meteo…"
        service.syncWeatherInBackground(
            force = true,
            manualCityOverride = manualCityOverride,
            uploadLayoutsAndIcons = uploadLayoutsAndIcons
        ) { result ->
            viewModelScope.launch(Dispatchers.Main) {
                isSyncingWeather.value = false
                result.onSuccess { forecast ->
                    latestWeatherForecast.value = forecast
                    liveTilesSettings.value = BandLiveTilesPreferences.load(getApplication())
                    weatherSyncStatus.value = "Synced: ${forecast.summaryText}"
                    log("Weather tile synced: ${forecast.summaryText}")
                }.onFailure { err ->
                    weatherSyncStatus.value = err.message ?: "Weather sync failed"
                    log("Weather sync failed: ${err.message}")
                }
            }
        }
    }

    fun refreshUpcomingCalendarPreview() {
        viewModelScope.launch(Dispatchers.IO) {
            val ctx = getApplication<Application>()
            if (!BandCalendarSyncEngine.hasCalendarPermission(ctx)) {
                upcomingCalendarEvents.value = emptyList()
                return@launch
            }
            val events = BandCalendarSyncEngine.queryUpcomingEvents(
                context = ctx,
                lookaheadDays = liveTilesSettings.value.calendarLookaheadDays
            )
            upcomingCalendarEvents.value = events
        }
    }

    fun syncCalendarNow() {
        if (isSyncingCalendar.value) return
        val ctx = getApplication<Application>()
        if (!BandCalendarSyncEngine.hasCalendarPermission(ctx)) {
            calendarSyncStatus.value = "Grant Calendar permission to sync events"
            return
        }
        val service = bleService
        if (service == null || service.getBleClient()?.isReadyForTileOperations() != true) {
            calendarSyncStatus.value = "Connect your Band to sync Calendar"
            return
        }
        isSyncingCalendar.value = true
        calendarSyncStatus.value = "Reading upcoming events…"
        service.syncCalendarInBackground(force = true) { result ->
            viewModelScope.launch(Dispatchers.Main) {
                isSyncingCalendar.value = false
                result.onSuccess { events ->
                    upcomingCalendarEvents.value = events
                    liveTilesSettings.value = BandLiveTilesPreferences.load(ctx)
                    calendarSyncStatus.value = if (events.isEmpty()) {
                        "Cleared Band Calendar (no upcoming events)"
                    } else {
                        "Synced ${events.size} upcoming event${if (events.size == 1) "" else "s"} to Band"
                    }
                    log("Calendar tile synced: ${events.size} event(s)")
                }.onFailure { err ->
                    calendarSyncStatus.value = err.message ?: "Calendar sync failed"
                    log("Calendar sync failed: ${err.message}")
                }
            }
        }
    }

    fun saveQuickReplies(callReplies: List<String>, smsReplies: List<String>) {
        val normalizedCall = (0 until 4).map { callReplies.getOrElse(it) { "" }.trim().take(160) }
        val normalizedSms = (0 until 4).map { smsReplies.getOrElse(it) { "" }.trim().take(160) }
        updateLiveTilesSettings {
            it.copy(callQuickReplies = normalizedCall, smsQuickReplies = normalizedSms)
        }
        val client = bleService?.getBleClient()
        if (client == null || !client.isReadyForTileOperations()) {
            quickReplyStatus.value = "Saved locally · Connect Band to push"
            return
        }
        isSyncingQuickReplies.value = true
        quickReplyStatus.value = "Syncing 8 quick replies to Band…"
        client.setAllQuickResponses(normalizedCall, normalizedSms) { result ->
            viewModelScope.launch(Dispatchers.Main) {
                isSyncingQuickReplies.value = false
                when (result) {
                    is CommandResult.Success, is CommandResult.RawBytes -> {
                        quickReplyStatus.value = "Synced Call & Message quick replies to Band"
                        log("Synced 4 Call + 4 Message quick replies to Band")
                    }
                    is CommandResult.Failure -> {
                        quickReplyStatus.value = "Saved locally · Band sync failed (${result.error})"
                        log("Quick reply sync failed: ${result.error}")
                    }
                }
            }
        }
    }

    fun readQuickRepliesFromBand() {
        val client = bleService?.getBleClient()
        if (client == null || !client.isReadyForTileOperations()) {
            quickReplyStatus.value = "Connect your Band to read quick replies"
            return
        }
        isSyncingQuickReplies.value = true
        quickReplyStatus.value = "Reading quick replies from Band…"
        client.getAllQuickResponses { result ->
            viewModelScope.launch(Dispatchers.Main) {
                isSyncingQuickReplies.value = false
                result.onSuccess { (callList, smsList) ->
                    updateLiveTilesSettings {
                        it.copy(
                            callQuickReplies = callList.mapIndexed { idx, s -> s.ifBlank { it.callQuickReplies.getOrElse(idx) { "" } } },
                            smsQuickReplies = smsList.mapIndexed { idx, s -> s.ifBlank { it.smsQuickReplies.getOrElse(idx) { "" } } }
                        )
                    }
                    quickReplyStatus.value = "Loaded quick replies from Band"
                    log("Read 8 quick replies from Band")
                }.onFailure { err ->
                    quickReplyStatus.value = "Read failed: ${err.message}"
                    log("Read quick replies failed: ${err.message}")
                }
            }
        }
    }

    fun updateTileSettingsMask(tileId: UUID, newSettingsMask: Int, onDone: ((Boolean, String) -> Unit)? = null) {
        val addr = currentDeviceAddress.value
        val currentList = managedTiles.value
        val target = currentList.firstOrNull { it.tileId == tileId }
        if (target != null) {
            val updatedItem = target.copy(settingsMask = newSettingsMask)
            managedTiles.value = currentList.map { if (it.tileId == tileId) updatedItem else it }
            if (addr != null) {
                viewModelScope.launch(Dispatchers.IO) {
                    try {
                        db.bandTileDao().insertOrUpdate(BandTileStripManager.itemToEntity(updatedItem, addr))
                    } catch (e: Exception) {
                        Log.w("BandViewModel", "Failed persisting tile settingsMask: ${e.message}")
                    }
                }
            }
        }

        val client = bleService?.getBleClient()
        if (client == null || !client.isReadyForTileOperations()) {
            val msg = "Saved locally · Connect Band to apply"
            tileOperationStatus.value = msg
            onDone?.invoke(false, msg)
            return
        }
        client.setTileSettingsMask(tileId, newSettingsMask) { res ->
            viewModelScope.launch(Dispatchers.Main) {
                when (res) {
                    is CommandResult.Success, is CommandResult.RawBytes -> {
                        val msg = "Updated tile settings on Band"
                        tileOperationStatus.value = msg
                        log("Updated settingsMask for $tileId -> 0x${newSettingsMask.toString(16)}")
                        onDone?.invoke(true, msg)
                    }
                    is CommandResult.Failure -> {
                        val msg = "Saved locally · Band returned ${res.error}"
                        tileOperationStatus.value = msg
                        log("setTileSettingsMask failed for $tileId: ${res.error}")
                        onDone?.invoke(false, msg)
                    }
                }
            }
        }
    }

    override fun onQuickReplyReceived(event: BandQuickReplyEvent) {
        val kind = if (event.isCallDismiss) "Call reply" else "Quick reply"
        quickReplyStatus.value = "$kind received from Band"
    }

    fun upgradeMusicTile() {
        val client = bleService?.getBleClient()
        if (client == null || !client.isReadyForTileOperations()) {
            tileOperationStatus.value = "Connect your Band to upgrade Music Player"
            return
        }
        tileOperationStatus.value = "Upgrading Music Player UI & icons on Band…"
        client.upgradeMusicTile { result ->
            viewModelScope.launch(Dispatchers.Main) {
                when (result) {
                    is CommandResult.Success, is CommandResult.RawBytes -> {
                        tileOperationStatus.value = "Music Player upgraded (2-page Playback + Volume)"
                        log("Music Player upgraded to 2-page IconButton UI")
                    }
                    is CommandResult.Failure -> {
                        tileOperationStatus.value = "Music upgrade failed: ${result.error}"
                        log("Music upgrade failed: ${result.error}")
                    }
                }
            }
        }
    }

    fun refreshActivityAndLastReadings() {
        viewModelScope.launch(Dispatchers.IO) {
            refreshActivityAndLastReadingsLocked()
        }
    }

    private fun refreshActivityAndLastReadingsLocked() {
        try {
            val zone = ZoneId.systemDefault()
            val now = System.currentTimeMillis()
            val today = Instant.ofEpochMilli(now).atZone(zone).toLocalDate()
            val start7d = today.minusDays(6).atStartOfDay(zone).toInstant().toEpochMilli()
            val stepRows = db.sensorDao().getStepsBetween(start7d, now)
            val workoutsList = bandWorkouts.value
            weeklyActivityHistory.value = computeDailyActivityHistory(
                stepRecords = stepRows,
                workouts = workoutsList,
                liveTodaySteps = stepReading.value?.stepsToday,
                today = today,
                zone = zone,
                days = 7
            )
            lastRecordedSkinTemp.value = db.sensorDao().getLatestSkinTemp()
            recentSkinTemps.value = db.sensorDao().dailySkinTemperatures(
                today.minusDays(7).atStartOfDay(zone).toInstant().toEpochMilli(), now
            )
            lastRecordedHeartRate.value = db.sensorDao().getLatestHeartRate()
            bleService?.lastTimeSyncMillis?.takeIf { it > 0L }?.let { lastTimeSyncMillis.value = it }
        } catch (e: Exception) {
            Log.w("BandViewModel", "Failed to refresh activity history / last readings: ${e.message}")
        }
    }

    override fun onCleared() {
        getApplication<Application>().unregisterReceiver(dailyStepsClockReceiver)
        super.onCleared()
    }

    private fun localDayStart(now: Long): Long {
        val zone = ZoneId.systemDefault()
        return Instant.ofEpochMilli(now).atZone(zone).toLocalDate()
            .atStartOfDay(zone).toInstant().toEpochMilli()
    }

    private fun restoreDailySteps() {
        val now = System.currentTimeMillis()
        val start = localDayStart(now)
        todayStartMillis.value = start
        val address = currentDeviceAddress.value ?: return
        if (stepReading.value?.timestamp?.let { it in start..now } == true) return
        stepReading.value = null
        viewModelScope.launch {
            try {
                val saved = withContext(Dispatchers.IO) {
                    db.sensorDao().getLatestLiveSteps(loggerArchive.deviceKeyFor(address), start, now)
                } ?: return@launch
                val currentTime = System.currentTimeMillis()
                if (currentDeviceAddress.value == address && stepReading.value == null &&
                    saved.timestamp in localDayStart(currentTime)..currentTime
                ) {
                    stepReading.value = StepReading(
                        steps = saved.totalSteps, totalSteps = saved.lifetimeSteps ?: return@launch, timestamp = saved.timestamp
                    )
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.w("BandViewModel", "Failed to restore daily steps", e)
            }
        }
    }

    private fun selectWellnessDevice(address: String) {
        if (currentDeviceAddress.value != address) {
            stepReading.value = null
            caloriesReading.value = null
            elevationReading.value = null
            distanceReading.value = null
            latestRunStats.value = null
            latestWorkoutStats.value = null
            trendsReport.value = null
        }
        currentDeviceAddress.value = address
        refreshFitnessSync()
        if (!address.equals(meTileAddress, true)) restoreMeTile(address)
        restoreDailySteps()
    }

    private fun selectedConnectedBandAddress(): String? =
        bleService?.getBleClient()?.connectedDevice?.address?.takeIf { it == currentDeviceAddress.value }

    // Sensor Subscription Tracking
    val activeSubscriptions = MutableStateFlow<Set<BandSensor>>(emptySet())

    // OOBE Setup & Provisioning Tracking
    val isProvisioning = MutableStateFlow(false)
    val provisioningStep = MutableStateFlow("")
    val provisioningProgress = MutableStateFlow(0f)

    // Scanning & Device Discovery Tracking
    val isScanning = MutableStateFlow(false)
    val isConnecting = MutableStateFlow(false)
    val connectingAddress = MutableStateFlow<String?>(null)
    val discoveredDevices = MutableStateFlow<List<DiscoveredBand>>(emptyList())
    val showAllBluetoothDevices = MutableStateFlow(false)
    val showDevicePicker = MutableStateFlow(false)
    val connectionError = MutableStateFlow<String?>(null)

    private val timeFormat: DateTimeFormatter = DateTimeFormatter.ofPattern("HH:mm:ss.SSS", Locale.US)

    private var bleService: BandBleService? = null
    private var isAppForeground: Boolean = false

    fun getBleService(): BandBleService? = bleService

    fun setAppForeground(foreground: Boolean) {
        isAppForeground = foreground
        bleService?.setAppForeground(foreground)
        if (foreground) {
            restoreDailySteps()
            refreshActivityAndLastReadings()
        }
    }

    fun setService(service: BandBleService?) {
        if (bleService !== service) {
            isApplyingCustomMeTile.value = false
            connectionInitializationGeneration++
            bleService?.setUiCallback(null)
        }
        bleService = service
        serviceCheckInObserverJob?.cancel()
        sleepMonitorState.value = SleepMonitor.State()
        if (service != null) {
            isSleepHeartRateCaptureEnabled.value = service.sleepHeartRateCaptureEnabled
            heartRateCheckInMode.value = service.heartRateCheckInMode
            isHeartRateCheckInActive.value = service.isHeartRateCheckInActiveFlow.value
            heartRateCheckInStatus.value = service.heartRateCheckInStatusFlow.value
            serviceCheckInObserverJob = viewModelScope.launch {
                launch { service.sleepMonitor.state.collect { sleepMonitorState.value = it } }
                launch {
                    service.heartRateCheckInModeFlow.collect { mode ->
                        heartRateCheckInMode.value = mode
                        isSleepHeartRateCaptureEnabled.value = mode.recordsSleepHeartRate
                    }
                }
                launch {
                    var wasActive = false
                    service.isHeartRateCheckInActiveFlow.collect { active ->
                        isHeartRateCheckInActive.value = active
                        if (wasActive && !active) {
                            refreshActivityAndLastReadings()
                        }
                        wasActive = active
                    }
                }
                launch {
                    service.heartRateCheckInStatusFlow.collect { status ->
                        heartRateCheckInStatus.value = status
                    }
                }
            }
        } else {
            isSleepHeartRateCaptureEnabled.value = heartRateCheckInMode.value.recordsSleepHeartRate
            isHeartRateCheckInActive.value = false
        }
        service?.setUiCallback(this)
        service?.setAppForeground(isAppForeground)
        val currentClient = service?.getBleClient()
        _isConnected.value = currentClient?.isReadyForOperations() == true
        val activeConnect = currentClient?.connectionState == BandConnectionState.CONNECTING ||
            currentClient?.connectionState == BandConnectionState.HANDSHAKING
        isConnecting.value = activeConnect
        if (!activeConnect) connectingAddress.value = null
        if (service != null) {
            _bandClass.value = service.bandClass.value
            if (currentClient?.isReadyForTileOperations() == true) currentClient.connectedDevice?.address?.let(::onConnected)
        }
    }

    fun openDevicePicker() {
        connectionError.value = null
        val clientState = bleService?.getBleClient()?.connectionState
        if (clientState != BandConnectionState.CONNECTING && clientState != BandConnectionState.HANDSHAKING) {
            isConnecting.value = false
            connectingAddress.value = null
        }
        showDevicePicker.value = true

        val service = bleService
        if (service == null) {
            log("WARNING: BLE service is not bound — cannot scan. Try tapping Connect again.")
            connectionError.value = "BLE service not ready. Please try again."
            return
        }

        val filterBandsOnly = !showAllBluetoothDevices.value
        val bonded = service.getBondedBands(filterBandsOnly = filterBandsOnly)
        discoveredDevices.value = bonded
        log("Device picker opened with ${bonded.size} bonded device(s)")
        service.startScan(filterBandsOnly = filterBandsOnly)
    }

    fun closeDevicePicker() {
        showDevicePicker.value = false
        bleService?.stopScan()
    }

    fun setShowAllBluetoothDevices(showAll: Boolean) {
        if (showAllBluetoothDevices.value == showAll) return
        showAllBluetoothDevices.value = showAll
        rescan()
    }

    fun rescan() {
        connectionError.value = null
        val filterBandsOnly = !showAllBluetoothDevices.value
        val bonded = bleService?.getBondedBands(filterBandsOnly = filterBandsOnly) ?: emptyList()
        discoveredDevices.value = bonded
        bleService?.startScan(filterBandsOnly = filterBandsOnly)
    }

    fun markSetupComplete(completed: Boolean = true) {
        val saved = BandUserPreferences.save(
            getApplication(),
            _userSettings.value.copy(hasCompletedSetup = completed)
        )
        _userSettings.value = saved
    }

    fun selectBandGeneration(generation: BandClass) {
        if (generation != BandClass.UNKNOWN) {
            _bandClass.value = generation
        }
    }

    fun connectToDevice(device: BluetoothDevice) {
        log("Connecting to ${device.address}")
        isConnecting.value = true
        connectingAddress.value = device.address
        connectionError.value = null
        bleService?.connectToDevice(device, forceRestart = true)
    }

    fun connect() {
        openDevicePicker()
    }

    fun disconnect() {
        log("Action: Disconnect")
        bleService?.disconnectFromBand()
    }

    fun refreshBattery(onComplete: (() -> Unit)? = null) {
        val client = bleService?.getBleClient() ?: run {
            onComplete?.invoke()
            return
        }
        if (!client.isConnected || !client.isRfcommConnected) {
            onComplete?.invoke()
            return
        }
        if (isRefreshingBattery.value || isStripSyncing.value) {
            onComplete?.invoke()
            return
        }
        isRefreshingBattery.value = true
        log("Refreshing Band battery level…")
        client.fetchBatteryLevel { batt ->
            isRefreshingBattery.value = false
            if (batt != null) {
                log("Battery updated: ${batt.percent}%")
            } else {
                log("Battery read returned no data")
            }
            onComplete?.invoke()
        }
    }

    fun toggleSubscription(sensor: BandSensor, subscribe: Boolean) {
        if (subscribe && sensor == BandSensor.Barometer && !bandClass.value.hasBarometer) return
        val client = bleService?.getBleClient() ?: return
        if (sensor == BandSensor.HeartRate) {
            val service = bleService ?: return
            service.setHealthHeartRateEnabled(subscribe)
            activeSubscriptions.update {
                if (service.isLiveHeartRateEnabled) it + sensor else it - sensor
            }
            if (!subscribe && service.heartRateCheckInMode.isContinuous) {
                log("Heart rate remains enabled for continuous capture")
            }
            return
        }
        val confirmed: (Boolean) -> Unit = { success ->
            if (success && bleService?.getBleClient() === client) {
                activeSubscriptions.update { if (subscribe) it + sensor else it - sensor }
                log(if (subscribe) "Subscribed to ${sensor.name}" else "Unsubscribed from ${sensor.name}")
            }
        }
        if (subscribe) client.subscribeSensor(sensor, onConfirmed = confirmed)
        else client.unsubscribeSensor(sensor, onConfirmed = confirmed)
    }

    override fun onHeartRateSubscriptionRejected() {
        activeSubscriptions.update { it - BandSensor.HeartRate }
    }

    fun syncTime() {
        bleService?.getBleClient()?.syncTime()
        log("Action: Sync Time")
    }

    fun playVibration(pattern: BandVibration.Pattern) {
        bleService?.getBleClient()?.playVibration(pattern)
        log("Action: Vibrate (${pattern.name})")
    }

    fun vibrateBand() {
        playVibration(BandVibration.Pattern.ToastTextMessage)
    }

    fun sendNotification(title: String, body: String, targetTile: BuiltInTile = BuiltInTile.Calendar) {
        val client = bleService?.getBleClient()
        if (client != null) {
            client.sendNotification(title, body, targetTile)
            log("Sent Notification to ${targetTile.displayName}: \"$title\"")
        } else {
            log("Cannot send notification: Band not connected")
        }
    }

    fun sendDialog(title: String, body: String, tileUuid: UUID = BuiltInTile.Feed.uuid) {
        val client = bleService?.getBleClient()
        if (client != null) {
            client.sendDialog(title, body, tileUuid)
            log("Sent Modal Dialog: \"$title\"")
        } else {
            log("Cannot send dialog: Band not connected")
        }
    }

    fun sendCallNotification(
        callerName: String,
        type: BandCallNotification.CallNotificationType = BandCallNotification.CallNotificationType.Incoming
    ) {
        val client = bleService?.getBleClient()
        if (client != null) {
            client.sendCallNotification(callerName = callerName, type = type)
            log("Sent Call Alert ($type) for \"$callerName\"")
        } else {
            log("Cannot send call alert: Band not connected")
        }
    }

    val isFlashingWallpaper = MutableStateFlow(false)

    fun setMeTileImage(bitmap: Bitmap) {
        val client = bleService?.getBleClient()
        if (client != null) {
            if (isFlashingWallpaper.value || isUploadingAnimWallpaper.value) {
                log("Wallpaper flash already in progress...")
                return
            }
            isFlashingWallpaper.value = true
            animUploadStatus.value = ""
            val w = bandClass.value.meTileWidth
            val h = bandClass.value.meTileHeight
            val sizeKb = "%.1f".format((w * h * 2) / 1024f)
            log("Flashing Me-Tile Wallpaper (${w}x${h} BGR565, $sizeKb KB)...")
            client.setMeTileImage(bitmap) { result ->
                when (result) {
                    is CommandResult.Success -> log("Me-Tile Wallpaper applied successfully!")
                    is CommandResult.Failure -> log("Failed to set wallpaper: ${result.error}")
                    else -> {}
                }
                // Cooldown: keep flash lock for 6 seconds so the Band NOR flash settles
                android.os.Handler(android.os.Looper.getMainLooper()).postDelayed({
                    isFlashingWallpaper.value = false
                }, 6000)
            }
        } else {
            log("Cannot set wallpaper: Band not connected")
        }
    }

    fun clearMeTileImage() {
        val client = bleService?.getBleClient()
        if (client != null) {
            if (isFlashingWallpaper.value || isUploadingAnimWallpaper.value) return
            isFlashingWallpaper.value = true
            animUploadStatus.value = ""
            val cache = meTileCache
            val previous = wallpaperBitmap.value
            log("Clearing Me-Tile Wallpaper...")
            client.clearMeTileImage { result ->
                when (result) {
                    is CommandResult.Success -> {
                        if (cache === meTileCache && wallpaperBitmap.value === previous) {
                            saveWallpaper(null)
                        }
                        log("Me-Tile Wallpaper reset to default theme!")
                    }
                    is CommandResult.Failure -> log("Failed to clear wallpaper: ${result.error}")
                    else -> {}
                }
                android.os.Handler(android.os.Looper.getMainLooper()).postDelayed({
                    isFlashingWallpaper.value = false
                }, 2000)
            }
        } else {
            log("Cannot clear wallpaper: Band not connected")
        }
    }

    val customMeTileConfig = MutableStateFlow(BandMeTileCustom.MeTileCustomConfig(active = false))
    val isApplyingCustomMeTile = MutableStateFlow(false)

    val customMeTileStatus = MutableStateFlow("")
    val meTileSyncId = MutableStateFlow(0L)

    fun applyCustomMeTileConfig(config: BandMeTileCustom.MeTileCustomConfig) {
        val client = bleService?.getBleClient() ?: return
        if (!meTileReady.value || selectedConnectedBandAddress() == null) return
        if (!isApplyingCustomMeTile.compareAndSet(false, true)) return
        val generation = connectionInitializationGeneration
        customMeTileStatus.value = "Saving layout…"
        syncMeTileLayout(client, generation, expected = config)
    }

    fun resetCustomMeTileConfig() {
        applyCustomMeTileConfig(BandMeTileCustom.MeTileCustomConfig(active = false))
    }

    fun refreshCustomMeTileConfig(explicit: Boolean = false) {
        val client = bleService?.getBleClient() ?: return
        if (!meTileReady.value || selectedConnectedBandAddress() == null) return
        if (!isApplyingCustomMeTile.compareAndSet(false, true)) return
        val generation = connectionInitializationGeneration
        customMeTileStatus.value = "Reading layout…"
        syncMeTileLayout(client, generation, explicit = explicit)
        val cache = meTileCache
        val previous = wallpaperBitmap.value
        if ((explicit || previous == null) && !isUploadingAnimWallpaper.value && !isFlashingWallpaper.value) {
            client.readMeTileBackground { result ->
                if (generation == connectionInitializationGeneration && cache === meTileCache &&
                    wallpaperBitmap.value === previous) {
                    result.onSuccess { image ->
                        if (image != null) saveWallpaper(image)
                    }
                        .onFailure { log("Wallpaper read failed: ${it.message}") }
                }
            }
        }
    }

    private fun syncMeTileLayout(
        client: Band2BleClient,
        generation: Long,
        expected: BandMeTileCustom.MeTileCustomConfig? = null,
        explicit: Boolean = false
    ) {
        val cache = meTileCache
        val initial = customMeTileConfig.value
        val request = when {
            expected != null -> MeTileSync.Request.Apply(expected)
            explicit -> MeTileSync.Request.Sync
            else -> MeTileSync.Request.Preview
        }
        client.syncCustomMeTile(request) { cfg ->
            if (generation != connectionInitializationGeneration || cache !== meTileCache) return@syncCustomMeTile
            customMeTileStatus.value = when {
                cfg == null -> "Could not verify the layout. Try Sync."
                initial != customMeTileConfig.value -> "Newer edits kept on this phone."
                expected == null && MeTileCache.preferLocal(initial, cfg, explicit) ->
                    "Saved layout differs from Band. Apply to send it or Sync to reload."
                else -> {
                    saveLayout(cfg)
                    meTileSyncId.value++
                    if (expected != null) "Settings verified. Swipe away and reopen the Me Tile."
                    else if (cfg.active) "Layout loaded from Band." else "Band uses the stock layout."
                }
            }
            log(customMeTileStatus.value)
            isApplyingCustomMeTile.value = false
        }
    }

    val isUploadingAnimWallpaper = MutableStateFlow(false)
    val animUploadStatus = MutableStateFlow("")

    internal val animationDraft = MutableStateFlow<MeTileAnimation?>(null)

    fun chooseWallpaper(uri: android.net.Uri, firmware: String?) {
        if (isFlashingWallpaper.value || !isUploadingAnimWallpaper.compareAndSet(false, true)) return
        val cache = meTileCache
        val context = getApplication<Application>()
        animUploadStatus.value = "Opening image…"
        viewModelScope.launch {
            try {
                val (animation, photo) = withContext(Dispatchers.IO) {
                    val clip = if (firmware != null && BandMeTileCustom.supportsAnimatedMeTile(firmware))
                        MeTileAnimation.load(context, uri, firmware) else null
                    clip to if (clip == null) BandMeTile.loadSafeScaledBitmap(context, uri) else null
                }
                if (cache !== meTileCache) return@launch
                animUploadStatus.value = ""
                if (animation != null) animationDraft.value = animation
                else if (photo != null) prepareCrop(photo)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                if (cache === meTileCache) animUploadStatus.value = "Cannot open this image. Try a smaller GIF or photo."
                log("Wallpaper import failed: ${e.message}")
            } finally {
                if (cache === meTileCache) isUploadingAnimWallpaper.value = false
            }
        }
    }

    fun dismissAnimation() {
        if (isUploadingAnimWallpaper.value) return
        animationDraft.value = null
        animUploadStatus.value = ""
    }

    internal fun applyAnimation(clip: MeTileAnimation, crop: MeTileCrop, ticks: Int) {
        val client = bleService?.getBleClient() ?: return
        val address = selectedConnectedBandAddress() ?: return
        if (clip !== animationDraft.value || isFlashingWallpaper.value ||
            !isUploadingAnimWallpaper.compareAndSet(false, true)) return
        val cache = meTileCache
        val firmware = client.firmwareVersion
        val compressed = BandMeTileAnimCodec.supportsB2an(firmware)
        animUploadStatus.value = "Preparing animation…"
        viewModelScope.launch {
            try {
                val (frames, blob) = withContext(Dispatchers.Default) {
                    val frames = clip.frames.map { crop.render(it) }
                    require(frames.any { !it.sameAs(frames.first()) }) { "No movement in this crop. Try reframing it." }
                    val data = if (compressed) BandMeTileAnimCodec.encodeBitmapsToB2an(frames, ticks, firmware) else null
                    frames to data
                }
                if (cache !== meTileCache) return@launch
                check(client === bleService?.getBleClient() && address == selectedConnectedBandAddress() &&
                    client.isReadyForTileOperations() && firmware == client.firmwareVersion) { "Reconnect and try again." }
                val count = blob?.let { BandMeTileAnimCodec.header(it).count } ?: frames.size
                animUploadStatus.value = "Sending $count frames…"
                val progress: (Int, Int) -> Unit = { sent, total ->
                    if (cache === meTileCache) animUploadStatus.value = "Sending animation · ${100 * sent / total.coerceAtLeast(1)}%"
                }
                val done: (CommandResult) -> Unit = { result ->
                    if (cache === meTileCache) {
                        if (result is CommandResult.Success) {
                            saveWallpaper(frames.first())
                            animationDraft.value = null
                            animUploadStatus.value = "Animation applied · $count frames. Swipe away and back on the Band to play."
                        } else {
                            animUploadStatus.value = "Upload failed. Reconnect and try again."
                            log("Animation failed: $result")
                        }
                        isUploadingAnimWallpaper.value = false
                    }
                }
                if (blob != null) client.uploadB2anAnimatedMeTile(blob, progress, done)
                else client.uploadAnimatedMeTile(frames, ticks, progress, done)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                if (cache === meTileCache) {
                    animUploadStatus.value = e.message ?: "Could not prepare the animation."
                    isUploadingAnimWallpaper.value = false
                }
            }
        }
    }

    fun stopAnimatedMeTile() {
        val client = bleService?.getBleClient() ?: return
        if (isFlashingWallpaper.value || !isUploadingAnimWallpaper.compareAndSet(false, true)) return
        val cache = meTileCache
        animUploadStatus.value = "Stopping animation…"
        client.stopAnimatedMeTile { result ->
            if (cache !== meTileCache) return@stopAnimatedMeTile
            animUploadStatus.value = if (result is CommandResult.Success) "Animation stopped." else "Could not stop the animation."
            isUploadingAnimWallpaper.value = false
        }
    }

    val isFlashingTheme = MutableStateFlow(false)

    fun setBandTheme(theme: ThemeColors) {
        val client = bleService?.getBleClient()
        if (client != null && isConnected.value) {
            isFlashingTheme.value = true
            log("Flashing theme colors to Band (Highlight: #${String.format("%06X", theme.highlight and 0xFFFFFF)})...")
            client.setCustomTheme(theme) { result ->
                when (result) {
                    is CommandResult.Success -> log("Theme updated: ${result.value}")
                    is CommandResult.Failure -> log("Failed to update theme: ${result.error}")
                    else -> {}
                }
                android.os.Handler(android.os.Looper.getMainLooper()).postDelayed({
                    isFlashingTheme.value = false
                }, 500)
            }
        } else {
            log("Cannot set theme: Band not connected")
        }
    }

    private val _wallpaperBitmap = MutableStateFlow<Bitmap?>(null)
    val wallpaperBitmap = _wallpaperBitmap.asStateFlow()
    val pendingCropBitmap = MutableStateFlow<Bitmap?>(null)
    val showCropDialog = MutableStateFlow(false)
    private var lastActiveSourceBitmap: Bitmap? = null

    // Serialize disk operations so a late drag write cannot resurrect a reset layout.
    @OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
    private val meTileDisk = Dispatchers.IO.limitedParallelism(1)
    private var meTileAddress = BandBleService.getPrefs(application)
        .getString(BandBleService.PREF_LAST_CONNECTED_ADDRESS, null)
    private lateinit var meTileCache: MeTileCache
    private var layoutWrite: kotlinx.coroutines.Job? = null
    val meTileReady = MutableStateFlow(false)

    init {
        restoreMeTile(meTileAddress)
    }

    private fun restoreMeTile(address: String?) {
        val cache = MeTileCache(getApplication<Application>().noBackupFilesDir, address)
        meTileCache = cache
        animationDraft.value = null
        animUploadStatus.value = ""
        isUploadingAnimWallpaper.value = false
        meTileAddress = address
        meTileReady.value = false
        isApplyingCustomMeTile.value = false
        layoutWrite = null
        _wallpaperBitmap.value = null
        pendingCropBitmap.value = null
        lastActiveSourceBitmap = null
        showCropDialog.value = false
        customMeTileConfig.value = BandMeTileCustom.MeTileCustomConfig(active = false)
        customMeTileStatus.value = ""
        meTileSyncId.value++
        viewModelScope.launch {
            val (config, bitmap) = withContext(meTileDisk) {
                val layout = runCatching { cache.readLayout() ?: cache.readApplied() }
                    .onFailure { log("Layout cache read failed: ${it.message}") }.getOrNull()
                val image = runCatching {
                    cache.readWallpaper()?.let { bytes ->
                        val width = BandMeTile.BAND2_ME_TILE_WIDTH
                        Bitmap.createBitmap(width, bytes.size / (2 * width), Bitmap.Config.RGB_565).apply {
                            copyPixelsFromBuffer(java.nio.ByteBuffer.wrap(bytes))
                        }
                    }
                }.onFailure { log("Wallpaper cache read failed: ${it.message}") }.getOrNull()
                layout to image
            }
            if (cache !== meTileCache) return@launch
            if (config != null) {
                customMeTileConfig.value = config
                customMeTileStatus.value = "Layout restored from this phone."
                meTileSyncId.value++
            }
            if (wallpaperBitmap.value == null) _wallpaperBitmap.value = bitmap
            meTileReady.value = true
        }
    }

    private fun saveWallpaper(bitmap: Bitmap?, fromCrop: Boolean = false) {
        if (!fromCrop && !showCropDialog.value) {
            pendingCropBitmap.value = null
            lastActiveSourceBitmap = null
        }
        _wallpaperBitmap.value = bitmap
        val cache = meTileCache
        val model = if (bitmap?.height == BandClass.CARGO.meTileHeight) BandClass.CARGO else BandClass.ENVOY
        viewModelScope.launch(meTileDisk) {
            runCatching { cache.writeWallpaper(bitmap?.let { BandMeTile.bitmapToBgr565(it, model) }) }
                .onFailure { log("Wallpaper cache write failed: ${it.message}") }
        }
    }

    private fun saveLayout(config: BandMeTileCustom.MeTileCustomConfig) {
        if (customMeTileConfig.value == config) return
        customMeTileConfig.value = config
        val cache = meTileCache
        layoutWrite?.cancel()
        layoutWrite = viewModelScope.launch(meTileDisk) {
            runCatching { cache.writeLayout(config) }
                .onFailure { log("Layout cache write failed: ${it.message}") }
        }
    }

    fun rememberMeTileDraft(config: BandMeTileCustom.MeTileCustomConfig, syncId: Long) {
        if (!meTileReady.value || meTileSyncId.value != syncId ||
            config == customMeTileConfig.value.copy(active = true)) return
        saveLayout(config)
        customMeTileStatus.value = "Local preview. Apply to Band to send changes."
    }

    fun prepareCrop(source: Bitmap) {
        pendingCropBitmap.value = source
        showCropDialog.value = true
    }

    fun applyCrop(cropped: Bitmap) {
        saveWallpaper(cropped, fromCrop = true)
        lastActiveSourceBitmap = pendingCropBitmap.value
        showCropDialog.value = false
    }

    fun cancelCrop() {
        pendingCropBitmap.value = lastActiveSourceBitmap
        showCropDialog.value = false
    }

    fun reopenCrop() {
        if (pendingCropBitmap.value != null) {
            showCropDialog.value = true
        }
    }

    fun sendIncomingCall(callerName: String) {
        val client = bleService?.getBleClient()
        if (client != null) {
            log("Sending incoming call notification from \"$callerName\"...")
            client.sendIncomingCall(callerName) { result ->
                when (result) {
                    is CommandResult.Success -> log("Incoming call shown on Band with Answer/Ignore buttons!")
                    is CommandResult.Failure -> log("Failed to send incoming call: ${result.error}")
                    else -> {}
                }
            }
        } else {
            log("Cannot send call: Band not connected")
        }
    }

    fun sendMissedCall(callerName: String) {
        val client = bleService?.getBleClient()
        if (client != null) {
            log("Sending missed call notification from \"$callerName\"...")
            client.sendMissedCall(callerName) { result ->
                when (result) {
                    is CommandResult.Success -> log("Missed call recorded on Band!")
                    is CommandResult.Failure -> log("Failed to send missed call: ${result.error}")
                    else -> {}
                }
            }
        } else {
            log("Cannot send missed call: Band not connected")
        }
    }

    val installedTiles = MutableStateFlow<List<BandTileInstaller.ParsedTileInfo>>(emptyList())
    val isLoadingTiles = MutableStateFlow(false)

    fun loadTilesForDevice(deviceAddress: String) {
        if (currentDeviceAddress.value != deviceAddress) {
            sleepArchiveRanges.value = emptyList()
            bandSleepSessions.value = emptyList()
            bandWorkouts.value = emptyList()
            latestBandSleepStats.value = null
            sleepTimelineJob?.cancel()
            sleepSessionSamples.value = emptyList()
            selectedSession = null
        }
        selectWellnessDevice(deviceAddress)
        isSleepHeartRateCaptureEnabled.value = bleService?.sleepHeartRateCaptureEnabled == true
        refreshSleepArchive()
        refreshBandSleepSessions()
        refreshBandWorkouts()
        viewModelScope.launch(Dispatchers.IO) {
            try {
                // Read sync journal and durable verified tiles for this device
                val journal = db.bandTileDao().getJournalForDevice(deviceAddress)
                val verifiedEntities = db.bandTileDao().getVerifiedTiles(deviceAddress)
                val verifiedItems = verifiedEntities.map { BandTileStripManager.entityToItem(it) }

                // Clean up any bogus "deadbea7" or "Bad Data." rows persisted by earlier builds
                val dbTiles = db.bandTileDao().getDesiredTiles(deviceAddress)
                val bogus = dbTiles.filter { it.tileUuid.startsWith("deadbea7", ignoreCase = true) || it.name.equals("Bad Data.", ignoreCase = true) }
                for (b in bogus) {
                    db.bandTileDao().deleteTileAllTypes(deviceAddress, b.tileUuid)
                }
                val cleanedTiles = dbTiles.filter { !it.tileUuid.startsWith("deadbea7", ignoreCase = true) && !it.name.equals("Bad Data.", ignoreCase = true) }
                val items = if (cleanedTiles.isNotEmpty()) {
                    val loaded = cleanedTiles.map { BandTileStripManager.entityToItem(it) }.toMutableList()
                    val existingUuids = loaded.map { it.tileId.toString().lowercase() }.toSet()
                    for (stock in BandTileStripManager.DEFAULT_STOCK_ORDER) {
                        val stockUuidStr = stock.uuid.toString().lowercase()
                        if (stockUuidStr !in existingUuids) {
                            loaded.add(
                                BandTileItem(
                                    deviceAddress = deviceAddress,
                                    tileId = stock.uuid,
                                    name = stock.displayName,
                                    orderIndex = 999,
                                    isEnabled = false,
                                    isBuiltIn = BandTileStripManager.isManagedStockTile(stock.uuid),
                                    // Do not synthesize native/app descriptors here. A real Band
                                    // descriptor will be populated by the next live inventory read.
                                    rawDescriptor = null,
                                    rawIcons = BandTileInstaller.getStockTileIconRle(stock.uuid, targetSize = bandClass.value.tileIconPreferredSize)
                                )
                            )
                        }
                    }
                    val musicUuidStr = BandTileInstaller.MUSIC_TILE_ID.toString().lowercase()
                    if (musicUuidStr !in existingUuids) {
                        loaded.add(BandTileStripManager.createMusicTileItem(deviceAddress, bandClass.value))
                    }
                    val loyaltyUuidStr = BandTileInstaller.LOYALTY_CARDS_TILE_ID.toString().lowercase()
                    if (loyaltyUuidStr !in existingUuids) {
                        loaded.add(BandTileStripManager.createLoyaltyCardsTileItem(deviceAddress, bandClass.value))
                    }
                    db.bandTileDao().insertOrUpdateAll(loaded.map { BandTileStripManager.itemToEntity(it, recordType = BandTileEntity.RECORD_TYPE_DESIRED) })
                    loaded
                } else if (verifiedItems.isNotEmpty()) {
                    // Reconstruct desired layout from verified snapshot
                    val reconstruct = verifiedItems.toMutableList()
                    val existingUuids = reconstruct.map { it.tileId.toString().lowercase() }.toSet()
                    if (BandTileInstaller.MUSIC_TILE_ID.toString().lowercase() !in existingUuids) {
                        reconstruct.add(BandTileStripManager.createMusicTileItem(deviceAddress, bandClass.value))
                    }
                    if (BandTileInstaller.LOYALTY_CARDS_TILE_ID.toString().lowercase() !in existingUuids) {
                        reconstruct.add(BandTileStripManager.createLoyaltyCardsTileItem(deviceAddress, bandClass.value))
                    }
                    db.bandTileDao().insertOrUpdateAll(reconstruct.map { BandTileStripManager.itemToEntity(it, recordType = BandTileEntity.RECORD_TYPE_DESIRED) })
                    reconstruct
                } else {
                    val defaults = BandTileStripManager.createDefaultInventory(deviceAddress, bandClass = bandClass.value)
                    db.bandTileDao().insertOrUpdateAll(defaults.map { BandTileStripManager.itemToEntity(it, recordType = BandTileEntity.RECORD_TYPE_DESIRED) })
                    defaults
                }

                // Determine whether changes are pending from durable journal and state comparison
                val isPending = when (journal?.state) {
                    TileSyncJournalEntity.STATE_PENDING,
                    TileSyncJournalEntity.STATE_IN_PROGRESS,
                    TileSyncJournalEntity.STATE_OUTCOME_UNKNOWN -> true
                    else -> {
                        if (verifiedItems.isNotEmpty()) {
                            val desiredActive = items.filter { it.isEnabled }.map { it.tileId }
                            val verifiedActive = verifiedItems.filter { it.isEnabled }.map { it.tileId }
                            desiredActive != verifiedActive
                        } else {
                            false
                        }
                    }
                }

                withContext(Dispatchers.Main) {
                    lastVerifiedBandTiles.value = verifiedItems
                    verifiedTilesByDevice[deviceAddress] = verifiedItems
                    managedTiles.value = items
                    hasPendingTileChanges.value = isPending
                    if (journal?.state == TileSyncJournalEntity.STATE_OUTCOME_UNKNOWN) {
                        tileOperationStatus.value = "Previous sync outcome unknown. Reconnect to reconcile."
                    } else if (isPending) {
                        tileOperationStatus.value = "Restored uncommitted tile layout from disk. Tap 'Apply to Band' to sync."
                    }
                }
            } catch (e: Exception) {
                Log.e("BandViewModel", "Failed to load tiles for device: ${e.message}", e)
            }
        }
    }

    fun selectDeviceForTiles(address: String) {
        if (currentDeviceAddress.value != address) {
            // Invalidate in-memory inventory and capacity for previously selected device
            tileStripCapacity.value = 0
            tileStripAllocatedCapacity.value = 0
            installedTiles.value = emptyList()
            notifyWebTilesInstalledSet(emptyList())
            lastVerifiedBandTiles.value = verifiedTilesByDevice[address] ?: emptyList()

            loadTilesForDevice(address)
            refreshDbStats()

            // Only refresh from the live Band when the selected address is the device
            // actually connected over RFCOMM. The app normally has one active connection,
            // so reading that connection while loading a different saved device would put
            // live data under the wrong device address.
            val connectedAddress = bleService?.getBleClient()?.connectedDevice?.address
            if (isConnected.value && connectedAddress.equals(address, ignoreCase = true)) {
                refreshTilesFromBand(address)
            }
        }
    }

    fun refreshInstalledTiles() {
        refreshTilesFromBand()
    }

    fun refreshTilesFromBand(address: String? = currentDeviceAddress.value, onComplete: (() -> Unit)? = null) {
        val targetAddress = address ?: currentDeviceAddress.value
        val service = bleService
        val connectedAddress = service?.getBleClient()?.connectedDevice?.address
        if (isLoadingTiles.value) {
            log("Tile inventory refresh already in progress; skipping duplicate trigger.")
            onComplete?.let(tileRefreshCompletions::add)
            return
        }
        onComplete?.let(tileRefreshCompletions::add)
        fun finishRefresh() {
            val completions = tileRefreshCompletions.toList()
            tileRefreshCompletions.clear()
            completions.forEach { it() }
        }
        log("Refreshing Band tile inventory for ${targetAddress ?: "no selected device"}...")
        if (service == null || targetAddress == null || !isConnected.value) {
            val reason = when {
                service == null -> "BLE service is unavailable"
                targetAddress == null -> "no Band is selected"
                else -> "the app reports the Band disconnected"
            }
            tileOperationStatus.value = "Cannot refresh tile inventory: $reason."
            log("Tile inventory refresh skipped: $reason")
            finishRefresh()
            return
        }
        if (!connectedAddress.equals(targetAddress, ignoreCase = true)) {
            log("Ignoring live refresh from Band: selected device ($targetAddress) does not match connected Band ($connectedAddress)")
            loadTilesForDevice(targetAddress)
            finishRefresh()
            return
        }
        isLoadingTiles.value = true
        tileOperationStatus.value = "Reading tile metadata from Band..."
            val client = service.getBleClient()
            if (client == null) {
                isLoadingTiles.value = false
                tileOperationStatus.value = "Band client not initialized"
                finishRefresh()
                return
            }
            client.getTileStripCapacity { capResult ->
                when (capResult) {
                    is CapacityResult.Failure -> {
                        isLoadingTiles.value = false
                        tileStripCapacity.value = 0
                        tileStripAllocatedCapacity.value = 0
                        val msg = "Band capacity query failed: ${capResult.reason}. Aborting tile sync."
                        log("Error: $msg")
                        tileOperationStatus.value = msg
                        finishRefresh()
                    }
                    is CapacityResult.Success -> {
                        val maxActive = capResult.capacities.maxActive
                        val maxAlloc = capResult.capacities.maxAllocated
                        tileStripCapacity.value = maxActive
                        tileStripAllocatedCapacity.value = maxAlloc
                        // Use InstalledAppList_GetNoImages (1764 B) for routine startup refresh,
                        // matching the official Microsoft Health app (GetInstalledTilesNoIcons).
                        // Reading withIcons=true requests 22,244 B from the Band SPI flash, which
                        // easily overruns Band RFCOMM buffers immediately after connection and causes disconnects.
                        service.getInstalledTiles(withIcons = false) { list, readSucceeded ->
                            if (!readSucceeded) {
                                isLoadingTiles.value = false
                                log("Warning: Band tile inventory read failed. Retaining current tile layout.")
                                tileOperationStatus.value = "Unable to read tiles from Band. Retained existing strip."
                                finishRefresh()
                                return@getInstalledTiles
                            }
                            installedTiles.value = list
                            notifyWebTilesInstalledSet(list)
                            // Local fallback descriptors cover inactive stock tiles. Avoid an
                            // optional firmware-default RFCOMM query during routine refresh.
                            viewModelScope.launch(Dispatchers.IO) {
                            try {
                                val existingInDb = db.bandTileDao().getDesiredTiles(targetAddress)
                                val bogus = existingInDb.filter { it.tileUuid.startsWith("deadbea7", ignoreCase = true) || it.name.equals("Bad Data.", ignoreCase = true) }
                                for (b in bogus) {
                                    db.bandTileDao().deleteTileAllTypes(targetAddress, b.tileUuid)
                                }
                                val merged = BandTileStripManager.mergeBandTilesWithDb(
                                    targetAddress,
                                    list,
                                    existingInDb,
                                    emptyList(),
                                    bandClass = bandClass.value
                                )
                                // Persist authoritative verified snapshot
                                val verifiedEntities = merged.map { BandTileStripManager.itemToEntity(it, recordType = BandTileEntity.RECORD_TYPE_VERIFIED) }
                                db.bandTileDao().clearTilesForDeviceAndType(targetAddress, BandTileEntity.RECORD_TYPE_VERIFIED)
                                db.bandTileDao().insertOrUpdateAll(verifiedEntities)

                                withContext(Dispatchers.Main) {
                                    lastVerifiedBandTiles.value = merged
                                    verifiedTilesByDevice[targetAddress] = merged
                                    val liveIds = list.sortedBy { it.order }.map { it.tileId }
                                    val desiredIds = managedTiles.value
                                        .filter { it.isEnabled }
                                        .sortedBy { it.orderIndex }
                                        .map { it.tileId }
                                    val recoveredCommittedLayout =
                                        hasPendingTileChanges.value && liveIds == desiredIds
                                    if (!hasPendingTileChanges.value || recoveredCommittedLayout) {
                                        managedTiles.value = merged
                                        val activeCount = merged.count { it.isEnabled }
                                        tileOperationStatus.value = if (recoveredCommittedLayout) {
                                            "Previous tile update confirmed after reconnect ($activeCount active tiles)."
                                        } else {
                                            "Synced with Band: $activeCount active tiles"
                                        }
                                        log(
                                            if (recoveredCommittedLayout) {
                                                "Reconnect reconciliation confirmed the pending strip layout (${list.size} descriptors)"
                                            } else {
                                                "Loaded $activeCount active tiles from Band (${list.size} descriptors)"
                                            }
                                        )
                                        viewModelScope.launch(Dispatchers.IO) {
                                            val desiredEntities = merged.map { BandTileStripManager.itemToEntity(it, recordType = BandTileEntity.RECORD_TYPE_DESIRED) }
                                            db.runInTransaction {
                                                db.bandTileDao().insertOrUpdateAll(desiredEntities)
                                                db.bandTileDao().setJournal(
                                                    TileSyncJournalEntity(
                                                        targetAddress,
                                                        if (recoveredCommittedLayout) TileSyncJournalEntity.STATE_VERIFIED
                                                        else TileSyncJournalEntity.STATE_IDLE
                                                    )
                                                )
                                            }
                                        }
                                    } else {
                                        log("Band reported ${list.size} descriptors (${merged.count { it.isEnabled }} active). Preserving local uncommitted changes in UI and database.")
                                        tileOperationStatus.value = "Band state refreshed in background; uncommitted changes preserved."
                                    }
                                }
                            } catch (e: Exception) {
                                if (e is CancellationException) throw e
                                Log.e("BandViewModel", "Error saving merged tiles: ${e.message}", e)
                                withContext(Dispatchers.Main) {
                                    tileOperationStatus.value = "Error parsing tiles: ${e.message}"
                                }
                            } finally {
                                withContext(Dispatchers.Main) {
                                    isLoadingTiles.value = false
                                    finishRefresh()
                                }
                            }
                        }
                    }
                }
            }
        }
    }

    fun toggleTile(tileId: UUID) {
        val address = currentDeviceAddress.value
        if (address == null) {
            tileOperationStatus.value = "No device selected"
            return
        }
        val maxCap = if (tileStripCapacity.value > 0) tileStripCapacity.value else bandClass.value.maxTiles
        // If re-enabling a saved Web Tile whose Start Strip row has rawIcons == null (from
        // withIcons=false reads), hydrate its icon/descriptor from WebTileStorage first.
        val currentList = managedTiles.value.map { item ->
            if (item.tileId == tileId && !item.isEnabled && item.rawIcons == null) {
                val rec = webTileManager.storage.load(tileId)
                val plan = rec?.let { runCatching { webTileManager.buildInstallPlan(it, bandClass.value) }.getOrNull() }
                if (plan != null && plan.iconRles.isNotEmpty()) {
                    val descriptor = item.rawDescriptor?.takeIf { it.size == BandTileInstaller.TILE_DATA_SIZE }
                        ?: BandTileInstaller.buildTileData(
                            tileId = plan.tileId,
                            name = plan.name,
                            order = item.orderIndex,
                            settingsMask = plan.settingsMask,
                            ownerId = BandAppId.APP_ID
                        )
                    item.copy(
                        name = plan.name,
                        settingsMask = plan.settingsMask,
                        rawDescriptor = descriptor,
                        rawIcons = BandTileInstaller.padIconToSlot(plan.iconRles.first())
                    )
                } else {
                    item
                }
            } else {
                item
            }
        }
        val (updated, errorMsg) = BandTileStripManager.toggleTileState(
            currentList,
            tileId,
            maxCap,
            bandClass = bandClass.value
        )
        if (errorMsg != null) {
            tileOperationStatus.value = errorMsg
            log("Tile toggle warning: $errorMsg")
            return
        }
        managedTiles.value = updated
        hasPendingTileChanges.value = true
        val activeCount = updated.count { it.isEnabled }
        tileOperationStatus.value = "Changes pending ($activeCount/$maxCap). Tap 'Apply to Band' to sync."
        viewModelScope.launch(Dispatchers.IO) {
            db.bandTileDao().insertOrUpdateAll(updated.map { BandTileStripManager.itemToEntity(it, recordType = BandTileEntity.RECORD_TYPE_DESIRED) })
            db.bandTileDao().setJournal(TileSyncJournalEntity(address, TileSyncJournalEntity.STATE_PENDING))
        }
    }

    fun moveTile(tileId: UUID, moveUp: Boolean) {
        val address = currentDeviceAddress.value ?: return
        val updated = BandTileStripManager.moveTile(managedTiles.value, tileId, moveUp)
        managedTiles.value = updated
        hasPendingTileChanges.value = true
        tileOperationStatus.value = "Order modified. Tap 'Apply to Band' to sync."
        viewModelScope.launch(Dispatchers.IO) {
            db.bandTileDao().insertOrUpdateAll(updated.map { BandTileStripManager.itemToEntity(it, recordType = BandTileEntity.RECORD_TYPE_DESIRED) })
            db.bandTileDao().setJournal(TileSyncJournalEntity(address, TileSyncJournalEntity.STATE_PENDING))
        }
    }

    fun syncTileStripToBand() {
        val service = bleService
        val address = currentDeviceAddress.value
        val connectedAddress = service?.getBleClient()?.connectedDevice?.address
        if (service == null || !isConnected.value || !service.isReadyForTileOperations()) {
            tileOperationStatus.value = "Cannot sync: Band RFCOMM transport is not READY"
            log("Cannot sync tile strip: Band RFCOMM transport is not READY")
            return
        }
        if (address == null || !connectedAddress.equals(address, ignoreCase = true)) {
            tileOperationStatus.value = "Cannot sync: selected device ($address) does not match connected Band ($connectedAddress)"
            log("Cannot sync tile strip: selected device ($address) does not match connected Band ($connectedAddress)")
            return
        }
        val maxCap = if (tileStripCapacity.value > 0) tileStripCapacity.value else bandClass.value.maxTiles
        val activeTiles = managedTiles.value.filter { it.isEnabled }.sortedBy { it.orderIndex }
        if (activeTiles.size > maxCap) {
            tileOperationStatus.value = "Too many active tiles (${activeTiles.size}/$maxCap). Max is $maxCap on ${bandClass.value.generationName}."
            return
        }

        val previouslyActiveIds = installedTiles.value.map { it.tileId }.toSet()
        val currentlyActiveIds = activeTiles.map { it.tileId }.toSet()

        val removedIds = previouslyActiveIds - currentlyActiveIds
        val addedIds = currentlyActiveIds - previouslyActiveIds

        // The administrative strip path reconciles every removed tile, including stock tiles.
        val removedStrapps = removedIds.toList()

        // Supply available icons for all additions. The transport uses the firmware default
        // inventory to choose zero-icon registration versus uploading custom icons.
        val newlyAddedDynamicIds = addedIds
            .filter { id -> !BandTileStripManager.isManagedStockTile(id) }
        val missingIconIds = mutableListOf<UUID>()
        val webTilePlansById = addedIds.mapNotNull { id ->
            val rec = webTileManager.storage.load(id) ?: return@mapNotNull null
            runCatching { id to webTileManager.buildInstallPlan(rec, bandClass.value) }.getOrNull()
        }.toMap()

        val activeTilesPrepared = activeTiles.map { item ->
            val plan = webTilePlansById[item.tileId]
            if (plan != null) item.copy(settingsMask = plan.settingsMask) else item
        }

        val strappsToSync = addedIds
            .mapNotNull { id ->
                val item = activeTilesPrepared.firstOrNull { it.tileId == id } ?: return@mapNotNull null
                val icons = when {
                    webTilePlansById.containsKey(item.tileId) -> webTilePlansById[item.tileId]?.iconRles
                    item.tileId == BandTileInstaller.MUSIC_TILE_ID && bandClass.value != BandClass.CARGO ->
                        BandMediaManager.buildMusicTileIconsRle(mainSize = bandClass.value.tileIconPreferredSize)
                    else ->
                        BandTileInstaller.getStockTileIconRles(item.tileId, targetSize = bandClass.value.tileIconPreferredSize)
                            ?: item.rawIcons?.let(BandTileInstaller::extractIconRle)?.let(::listOf)
                }
                if (!icons.isNullOrEmpty()) {
                    item.tileId to icons
                } else {
                    if (!BandTileStripManager.isManagedStockTile(id)) missingIconIds.add(id)
                    null
                }
            }
        if (missingIconIds.isNotEmpty()) {
            val message = "Cannot add dynamic tile(s) without icon data: ${missingIconIds.joinToString()}. Refresh the Band tile inventory and try again."
            tileOperationStatus.value = message
            log(message)
            return
        }

        val descriptors = try {
            BandTileStripManager.prepareDescriptorsForBand(
                activeTilesPrepared,
                newlyAddedDynamicTileIds = newlyAddedDynamicIds.toSet()
            )
        } catch (e: Exception) {
            val message = "Cannot sync tile strip: ${e.message}"
            tileOperationStatus.value = message
            log(message)
            return
        }

        isStripSyncing.value = true
        tileOperationStatus.value = "Syncing ${activeTiles.size} tiles to Band..."
        log("Syncing ${activeTiles.size} tiles to Band home screen (Ensuring ${strappsToSync.size} Strapps, Removing ${removedStrapps.size})...")

        viewModelScope.launch(Dispatchers.IO) {
            db.bandTileDao().setJournal(TileSyncJournalEntity(address, TileSyncJournalEntity.STATE_IN_PROGRESS))
        }

        service.syncStartStrip(descriptors, strappsToSync, removedStrapps) { result ->
            isStripSyncing.value = false
            when (result) {
                is CommandResult.Success -> {
                    if (addedIds.contains(BandTileInstaller.STARBUCKS_TILE_ID) ||
                        addedIds.contains(BuiltInTile.Starbucks.uuid)) {
                        val targetId = if (addedIds.contains(BandTileInstaller.STARBUCKS_TILE_ID))
                            BandTileInstaller.STARBUCKS_TILE_ID else BuiltInTile.Starbucks.uuid
                        val prefs = getApplication<Application>().getSharedPreferences("band2_tile_prefs", Context.MODE_PRIVATE)
                        val card = prefs.getString("starbucks_card_number", null)
                        if (!card.isNullOrBlank()) {
                            val cardStr: String = card
                            viewModelScope.launch(Dispatchers.IO) {
                                try {
                                    Thread.sleep(1500)
                                    service.updateStarbucksCard(cardStr, targetId)
                                } catch (_: Exception) {}
                            }
                        }
                    }

                    if (currentlyActiveIds.contains(BandTileInstaller.MUSIC_TILE_ID)) {
                        viewModelScope.launch(Dispatchers.IO) {
                            try {
                                Thread.sleep(2000)
                                BandMediaManager.syncTrackToBand(service.getBleClient())
                            } catch (_: Exception) {}
                        }
                    }

                    val reenabledWebTiles = webTilePlansById.keys
                    if (reenabledWebTiles.isNotEmpty()) {
                        service.getBleClient()?.let { ble ->
                            webTileManager.syncPostStripReenable(ble, reenabledWebTiles, bandClass.value)
                        }
                    }

                    // Authoritative post-commit verification: syncStartStrip already performed a verified
                    // read-back of installed descriptors after SyncEnd. Use that result directly to avoid
                    // issuing redundant, rapid RFCOMM reads.
                    val verifiedTiles = (result.value as? List<*>)?.filterIsInstance<BandTileInstaller.ParsedTileInfo>()
                    if (verifiedTiles != null) {
                        val verifiedIds = verifiedTiles.sortedBy { it.order }.map { it.tileId }
                        val desiredIds = activeTiles.map { it.tileId }
                        if (verifiedIds == desiredIds) {
                            viewModelScope.launch(Dispatchers.IO) {
                                try {
                                    val existingInDb = db.bandTileDao().getDesiredTiles(address)
                                    val merged = BandTileStripManager.mergeBandTilesWithDb(
                                        address,
                                        verifiedTiles,
                                        existingInDb,
                                        bandClass = bandClass.value
                                    )
                                    val verifiedEntities = merged.map { BandTileStripManager.itemToEntity(it, recordType = BandTileEntity.RECORD_TYPE_VERIFIED) }
                                    val desiredEntities = merged.map { BandTileStripManager.itemToEntity(it, recordType = BandTileEntity.RECORD_TYPE_DESIRED) }
                                    db.runInTransaction {
                                        db.bandTileDao().insertOrUpdateAll(verifiedEntities)
                                        db.bandTileDao().insertOrUpdateAll(desiredEntities)
                                        db.bandTileDao().setJournal(TileSyncJournalEntity(address, TileSyncJournalEntity.STATE_VERIFIED))
                                    }
                                    withContext(Dispatchers.Main) {
                                        installedTiles.value = verifiedTiles
                                        notifyWebTilesInstalledSet(verifiedTiles)
                                        hasPendingTileChanges.value = false
                                        lastVerifiedBandTiles.value = merged
                                        verifiedTilesByDevice[address] = merged
                                        managedTiles.value = merged
                                        tileOperationStatus.value = "Strip layout verified and committed (${verifiedIds.size} tiles)!"
                                        log("Authoritative post-commit verification successful: Band strip matches requested layout.")
                                    }
                                } catch (e: Exception) {
                                    if (e is CancellationException) throw e
                                    Log.e("BandViewModel", "Error persisting verified layout: ${e.message}", e)
                                    withContext(Dispatchers.Main) {
                                        hasPendingTileChanges.value = true
                                        tileOperationStatus.value = "Band strip updated but local persistence failed: ${e.message}"
                                    }
                                }
                            }
                        } else {
                            viewModelScope.launch(Dispatchers.IO) {
                                db.bandTileDao().setJournal(
                                    TileSyncJournalEntity(
                                        address,
                                        TileSyncJournalEntity.STATE_FAILED,
                                        "Verification mismatch: verified $verifiedIds vs desired $desiredIds"
                                    )
                                )
                            }
                            hasPendingTileChanges.value = true
                            tileOperationStatus.value = "Band strip updated with ${verifiedIds.size} tiles (layout differs; pending changes preserved)."
                            log("Post-commit read-back warning: verified IDs=$verifiedIds vs desired=$desiredIds")
                        }
                    } else {
                        viewModelScope.launch(Dispatchers.IO) {
                            db.bandTileDao().setJournal(
                                TileSyncJournalEntity(
                                    address,
                                    TileSyncJournalEntity.STATE_OUTCOME_UNKNOWN,
                                    "Verification read-back returned null"
                                )
                            )
                        }
                        hasPendingTileChanges.value = true
                        log("Warning: Authoritative post-sync verification returned null. Keeping pending changes pending.")
                        tileOperationStatus.value = "Sync completed on Band but verification read-back returned null. Pending changes preserved."
                    }
                }
                is CommandResult.Failure -> {
                    val journalState = if (result.outcomeUnknown) {
                        TileSyncJournalEntity.STATE_OUTCOME_UNKNOWN
                    } else {
                        TileSyncJournalEntity.STATE_FAILED
                    }
                    viewModelScope.launch(Dispatchers.IO) {
                        db.bandTileDao().setJournal(TileSyncJournalEntity(address, journalState, result.error))
                    }
                    hasPendingTileChanges.value = true
                    tileOperationStatus.value = "Failed to sync strip: ${result.error}. Pending changes preserved."
                    log("Failed to sync start strip: ${result.error} (outcomeUnknown=${result.outcomeUnknown}). Preserving local pending changes.")
                }
                else -> {}
            }
        }
    }

    fun revertPendingTileChanges() {
        val address = currentDeviceAddress.value ?: return
        viewModelScope.launch(Dispatchers.IO) {
            val verifiedEntities = db.bandTileDao().getVerifiedTiles(address)
            val verified = if (verifiedEntities.isNotEmpty()) {
                verifiedEntities.map { BandTileStripManager.entityToItem(it) }
            } else {
                verifiedTilesByDevice[address] ?: lastVerifiedBandTiles.value
            }

            if (verified.isNotEmpty()) {
                val desiredEntities = verified.map { BandTileStripManager.itemToEntity(it, recordType = BandTileEntity.RECORD_TYPE_DESIRED) }
                db.runInTransaction {
                    db.bandTileDao().insertOrUpdateAll(desiredEntities)
                    db.bandTileDao().setJournal(TileSyncJournalEntity(address, TileSyncJournalEntity.STATE_IDLE))
                }
                withContext(Dispatchers.Main) {
                    managedTiles.value = verified
                    lastVerifiedBandTiles.value = verified
                    verifiedTilesByDevice[address] = verified
                    hasPendingTileChanges.value = false
                    tileOperationStatus.value = "Reverted changes to match verified Band layout."
                    log("Reverted unapplied changes to match verified Band layout.")
                }
            } else {
                withContext(Dispatchers.Main) {
                    refreshTilesFromBand(address)
                }
            }
        }
    }

    fun resetDefaultStripLayout() {
        val address = currentDeviceAddress.value ?: return
        val service = bleService
        val connectedAddress = service?.getBleClient()?.connectedDevice?.address
        if (service == null || !isConnected.value || !service.isReadyForTileOperations() ||
            !connectedAddress.equals(address, ignoreCase = true)
        ) {
            tileOperationStatus.value = "Connect the selected Band to load its factory tile defaults."
            return
        }

        isLoadingTiles.value = true
        tileOperationStatus.value = "Reading factory tile defaults from Band..."
        val client = service.getBleClient()
        if (client == null) {
            isLoadingTiles.value = false
            tileOperationStatus.value = "Band client not initialized."
            return
        }
        client.getDefaultTilesNoImages { firmwareDefaults, readSucceeded ->
            isLoadingTiles.value = false
            if (!readSucceeded || firmwareDefaults.isEmpty()) {
                tileOperationStatus.value = "Could not read factory tile defaults from Band. Existing layout was kept."
                log("Reset to defaults aborted: Band default inventory was unavailable.")
                return@getDefaultTilesNoImages
            }

            val defaults = try {
                BandTileStripManager.createDefaultInventory(address, firmwareDefaults, bandClass = bandClass.value).also { inventory ->
                    val active = inventory.filter { it.isEnabled }
                    if (active.isEmpty()) {
                        throw IllegalStateException("Band returned no active factory defaults")
                    }
                    BandTileStripManager.prepareDescriptorsForBand(active)
                }
            } catch (e: Exception) {
                tileOperationStatus.value = "Could not prepare Band factory defaults: ${e.message}"
                log("Reset to defaults aborted: ${e.message}")
                return@getDefaultTilesNoImages
            }

            val activeCount = defaults.count { it.isEnabled }
            if (tileStripCapacity.value in 1 until activeCount) {
                tileOperationStatus.value = "Band defaults exceed strip capacity ($activeCount/${tileStripCapacity.value}); existing layout was kept."
                return@getDefaultTilesNoImages
            }

            managedTiles.value = defaults
            hasPendingTileChanges.value = true
            tileOperationStatus.value = "Loaded Band factory defaults ($activeCount active). Tap 'Apply to Band' to sync."
            viewModelScope.launch(Dispatchers.IO) {
                db.runInTransaction {
                    db.bandTileDao().clearTilesForDeviceAndType(address, BandTileEntity.RECORD_TYPE_DESIRED)
                    db.bandTileDao().insertOrUpdateAll(
                        defaults.map { BandTileStripManager.itemToEntity(it, recordType = BandTileEntity.RECORD_TYPE_DESIRED) }
                    )
                    db.bandTileDao().setJournal(TileSyncJournalEntity(address, TileSyncJournalEntity.STATE_PENDING))
                }
            }
        }
    }

    fun installCustomTile(
        tileId: UUID,
        name: String,
        iconBitmap: Bitmap,
        layoutBlob: ByteArray,
        order: Int = 0,
        starbucksCardNumber: String? = null
    ) {
        val client = bleService?.getBleClient()
        val address = currentDeviceAddress.value
        val connectedAddress = client?.connectedDevice?.address
        if (client != null && isConnected.value) {
            if (address == null || !connectedAddress.equals(address, ignoreCase = true)) {
                log("Cannot install tile: selected device ($address) does not match connected Band ($connectedAddress)")
                tileOperationStatus.value = "Cannot install: Band not connected"
                return
            }
            log("Installing Custom Tile \"$name\"...")
            tileOperationStatus.value = "Installing \"$name\" to Band..."
            isLoadingTiles.value = true
            try {
                client.installCustomTile(tileId, name, iconBitmap, layoutBlob, order, starbucksCardNumber) { result ->
                    isLoadingTiles.value = false
                    when (result) {
                        is CommandResult.Success -> {
                            log("Custom Tile \"$name\" installed successfully!")
                            tileOperationStatus.value = "\"$name\" installed successfully!"
                            if (tileId == BandTileInstaller.MUSIC_TILE_ID) {
                                viewModelScope.launch(Dispatchers.IO) {
                                    kotlinx.coroutines.delay(1500)
                                    BandMediaManager.syncTrackToBand(client)
                                }
                            }
                            viewModelScope.launch {
                                kotlinx.coroutines.delay(1200)
                                refreshTilesFromBand(address)
                            }
                        }
                        is CommandResult.Failure -> {
                            log("Failed to install tile: ${result.error}")
                            tileOperationStatus.value = "Failed: ${result.error}"
                        }
                        else -> {}
                    }
                }
            } catch (e: Exception) {
                isLoadingTiles.value = false
                log("Error installing tile: ${e.message}")
            }
        } else {
            log("Cannot install tile: Band not connected")
        }
    }

    fun updateStarbucksCard(cardNumber: String, tileId: UUID = BandTileInstaller.STARBUCKS_TILE_ID) {
        val service = bleService
        val address = currentDeviceAddress.value
        val connectedAddress = service?.getBleClient()?.connectedDevice?.address
        if (service != null && isConnected.value) {
            if (address == null || !connectedAddress.equals(address, ignoreCase = true)) {
                log("Cannot update Starbucks Card: selected device ($address) is not connected ($connectedAddress)")
                return
            }
            val clean = cardNumber.filter { it.isDigit() || it.isLetter() }
            log("Updating Starbucks Card Barcode ($clean)...")
            service.updateStarbucksCard(clean, tileId) { result ->
                when (result) {
                    is CommandResult.Success -> log("Starbucks barcode updated on Band!")
                    is CommandResult.Failure -> log("Failed to update Starbucks barcode: ${result.error}")
                    else -> {}
                }
            }
        } else {
            log("Cannot update Starbucks Card: Band not connected")
        }
    }

    fun removeCustomTile(tileId: UUID) {
        val service = bleService
        val address = currentDeviceAddress.value
        val connectedAddress = service?.getBleClient()?.connectedDevice?.address
        if (service != null && isConnected.value) {
            if (address == null || !connectedAddress.equals(address, ignoreCase = true)) {
                log("Cannot remove tile: selected device ($address) does not match connected Band ($connectedAddress)")
                tileOperationStatus.value = "Cannot remove: Band not connected"
                return
            }
            log("Removing Custom Tile ($tileId)...")
            tileOperationStatus.value = "Removing tile from Band..."
            isLoadingTiles.value = true
            service.removeCustomTile(tileId, requireOwnership = false) { result ->
                isLoadingTiles.value = false
                when (result) {
                    is CommandResult.Success -> {
                        log("Custom Tile removed successfully from Band!")
                        tileOperationStatus.value = "Custom tile removed!"
                        viewModelScope.launch(Dispatchers.IO) {
                            db.bandTileDao().deleteTileAllTypes(address, tileId.toString())
                        }
                        viewModelScope.launch {
                            kotlinx.coroutines.delay(1200)
                            refreshTilesFromBand(address)
                        }
                    }
                    is CommandResult.Failure -> {
                        log("Failed to remove tile: ${result.error}")
                        tileOperationStatus.value = "Failed to remove: ${result.error}"
                    }
                    else -> {}
                }
            }
        } else {
            log("Cannot remove tile: Band not connected")
        }
    }

    // ── Web Tile Builder, Importer & Sync Actions ───────────────────────────

    suspend fun fetchWebTileResource(
        url: String,
        style: WebTileResourceStyle,
        auth: WebTileResourceAuth
    ): Result<WebTileFetchResult> = withContext(Dispatchers.IO) {
        runCatching {
            val raw = WebTileEngine.fetchResource(url, auth.takeUnless { it.isEmpty() })
            WebTileEngine.inspectBody(raw, style)
        }
    }

    fun loadWebTileRecord(tileId: UUID): WebTileRecord? = webTileManager.storage.load(tileId)

    fun saveWebTile(
        manifest: WebTileManifest,
        resourceAuth: Map<Int, WebTileResourceAuth>,
        iconFiles: Map<String, ByteArray>,
        existingTileId: UUID?,
        installNow: Boolean,
        onSaved: ((UUID) -> Unit)? = null
    ) {
        viewModelScope.launch(Dispatchers.IO) {
            val tileId = existingTileId ?: UUID.randomUUID()
            val previousMeta = webTileManager.storage.load(tileId)?.meta
            val meta = (previousMeta ?: WebTileMeta(tileId = tileId)).copy(
                tileId = tileId,
                resourceAuth = resourceAuth.filterValues { !it.isEmpty() },
                lastContentHash = null // force fresh push after edits
            )
            webTileManager.storage.save(manifest = manifest, meta = meta, iconFiles = iconFiles)
            val currentIds = installedTiles.value.map { it.tileId }.toSet()
            webTileManager.reloadList(currentIds)
            withContext(Dispatchers.Main) {
                onSaved?.invoke(tileId)
                if (installNow && isConnected.value) {
                    installSavedWebTile(tileId)
                } else {
                    webTileStatusMessage.value = "Saved \"${manifest.name}\" — tap Install to Band when connected."
                }
            }
        }
    }

    fun installSavedWebTile(tileId: UUID) {
        val client = bleService?.getBleClient()
        if (client == null || !isConnected.value || !client.isReadyForTileOperations()) {
            webTileStatusMessage.value = "Connect to your Band first to install this Web Tile."
            return
        }
        val address = currentDeviceAddress.value ?: client.connectedDevice?.address
        isWebTileBusy.value = true
        webTileStatusMessage.value = "Installing Web Tile to Band..."
        webTileManager.installToBand(
            client = client,
            tileId = tileId,
            bandClass = bandClass.value,
            order = managedTiles.value.count { it.isEnabled }
        ) { ok, message ->
            isWebTileBusy.value = false
            webTileStatusMessage.value = message
            log("WebTile install ($tileId): $message")
            if (ok && address != null) {
                viewModelScope.launch {
                    kotlinx.coroutines.delay(1200)
                    refreshTilesFromBand(address)
                }
            }
        }
    }

    fun refreshWebTileNow(tileId: UUID) {
        val client = bleService?.getBleClient()
        if (client == null || !isConnected.value || !client.isReadyForTileOperations()) {
            webTileStatusMessage.value = "Band is not connected."
            return
        }
        isWebTileBusy.value = true
        webTileStatusMessage.value = "Refreshing Web Tile..."
        webTileManager.refreshTileNow(
            client = client,
            tileId = tileId,
            bandClass = bandClass.value,
            forcePagePush = true
        ) { ok, msg ->
            isWebTileBusy.value = false
            webTileStatusMessage.value = if (ok) "Synced ($msg)" else "Sync failed: $msg"
            log("WebTile refresh ($tileId): $msg")
        }
    }

    fun toggleWebTileAutoRefresh(tileId: UUID, enabled: Boolean) {
        viewModelScope.launch(Dispatchers.IO) {
            val rec = webTileManager.storage.load(tileId) ?: return@launch
            webTileManager.storage.saveMeta(rec.meta.copy(enabled = enabled))
            webTileManager.reloadList(installedTiles.value.map { it.tileId }.toSet())
        }
    }

    fun deleteWebTile(tileId: UUID) {
        val isOnBand = installedTiles.value.any { it.tileId == tileId }
        if (isOnBand && isConnected.value) {
            removeCustomTile(tileId)
        }
        viewModelScope.launch(Dispatchers.IO) {
            webTileManager.storage.delete(tileId)
            val updatedIds = installedTiles.value.map { it.tileId }.toSet() - tileId
            webTileManager.reloadList(updatedIds)
            withContext(Dispatchers.Main) {
                webTileStatusMessage.value = "Web Tile deleted."
            }
        }
    }

    suspend fun importWebTileFromUri(uri: android.net.Uri): Result<WebTileImportResult> = withContext(Dispatchers.IO) {
        runCatching {
            val resolver = getApplication<Application>().contentResolver
            resolver.openInputStream(uri)?.use { stream ->
                WebTileStorage.importZip(stream)
            } ?: throw IllegalStateException("Unable to open selected file")
        }
    }

    fun exportWebTileToUri(tileId: UUID, uri: android.net.Uri) {
        viewModelScope.launch(Dispatchers.IO) {
            val result = runCatching {
                val resolver = getApplication<Application>().contentResolver
                resolver.openOutputStream(uri)?.use { stream ->
                    webTileManager.storage.exportZip(tileId, stream)
                } ?: throw IllegalStateException("Unable to open destination file")
            }
            withContext(Dispatchers.Main) {
                webTileStatusMessage.value = result.fold(
                    onSuccess = { "Exported .webtile archive successfully!" },
                    onFailure = { "Export failed: ${it.message}" }
                )
            }
        }
    }

    // ── Long-Term Trends & Insights Actions ─────────────────────────────────

    fun selectFitnessSubTab(tab: Int) {
        fitnessSubTab.value = fitnessTabFor(tab, bandClass.value)
        if (tab == 1 && trendsReport.value == null) {
            refreshTrendsData()
        }
    }

    // ── Guided Workouts Actions ─────────────────────────────────────────────

    private fun fitnessStamp(id: String, bytes: ByteArray): String =
        id + ":" + android.util.Base64.encodeToString(
            java.security.MessageDigest.getInstance("SHA-256").digest(bytes), android.util.Base64.NO_WRAP)

    private val fitnessSync by lazy {
        getApplication<Application>().getSharedPreferences("fitness_sync", android.content.Context.MODE_PRIVATE)
    }

    private fun refreshFitnessSync() {
        val address = currentDeviceAddress.value ?: return
        val planStamp = fitnessSync.getString("plan_$address", null)
        val golfStamp = fitnessSync.getString("golf_$address", null)
        syncedGuidedWorkoutId.value = guidedWorkoutPlans.value.firstOrNull { plan ->
            planStamp?.startsWith(plan.id + ":") == true && runCatching {
                planStamp == fitnessStamp(plan.id, BandGuidedWorkoutEncoder.encode(plan))
            }.getOrDefault(false)
        }?.id
        syncedGolfCourseId.value = golfCourses.value.firstOrNull { course ->
            golfStamp?.startsWith(course.id + ":") == true && runCatching {
                golfStamp == fitnessStamp(course.id, BandGolfCourseCodec.encode(course, userSettings.value.distanceMetric))
            }.getOrDefault(false)
        }?.id
    }

    fun saveGuidedWorkoutPlan(plan: GuidedWorkoutPlan) {
        val current = guidedWorkoutPlans.value.toMutableList()
        val idx = current.indexOfFirst { it.id == plan.id }
        if (idx >= 0) current[idx] = plan else current.add(0, plan)
        guidedWorkoutPlans.value = current
        GuidedWorkoutRepository.savePlans(getApplication(), current)
        refreshFitnessSync()
    }

    fun deleteGuidedWorkoutPlan(planId: String) {
        val updated = guidedWorkoutPlans.value.filterNot { it.id == planId }
        guidedWorkoutPlans.value = updated
        GuidedWorkoutRepository.savePlans(getApplication(), updated)
        if (syncedGuidedWorkoutId.value == planId) {
            syncedGuidedWorkoutId.value = null
        }
    }

    fun syncGuidedWorkoutToBand(plan: GuidedWorkoutPlan) {
        val client = bleService?.getBleClient()
        if (client == null || !client.isConnected) {
            guidedWorkoutSyncStatus.value = "Connect your Band first to sync a Guided Workout."
            return
        }
        val address = currentDeviceAddress.value ?: return
        isSyncingGuidedWorkout.value = true
        guidedWorkoutSyncStatus.value = "Compiling & syncing \"${plan.name}\"…"
        viewModelScope.launch(Dispatchers.IO) {
            val encoded = runCatching { BandGuidedWorkoutEncoder.encode(plan) }.getOrElse { e ->
                isSyncingGuidedWorkout.value = false
                guidedWorkoutSyncStatus.value = "Failed to compile workout: ${e.message}"
                return@launch
            }
            client.pushGuidedWorkout(encoded) { result ->
                isSyncingGuidedWorkout.value = false
                when (result) {
                    is CommandResult.Success -> {
                        fitnessSync.edit().putString("plan_$address", fitnessStamp(plan.id, encoded)).apply()
                        refreshFitnessSync()
                        guidedWorkoutSyncStatus.value = "Synced \"${plan.name}\" (${encoded.size} B) to Band!"
                    }
                    is CommandResult.Failure -> {
                        guidedWorkoutSyncStatus.value = "Sync failed: ${result.error}"
                    }
                    else -> {
                        guidedWorkoutSyncStatus.value = "Sync did not complete."
                    }
                }
            }
        }
    }

    // ── Run & Bike On-Wrist Display Metrics Actions ─────────────────────────

    fun readActivityDisplayMetricsFromBand() {
        val client = bleService?.getBleClient()
        if (client == null || !client.isConnected) {
            activityMetricsStatus.value = "Connect your Band first to read display metrics."
            return
        }
        isSyncingActivityMetrics.value = true
        activityMetricsStatus.value = "Reading Run & Bike display metrics from Band…"
        client.getRunDisplayMetrics { runRes ->
            val current = activityMetricsConfig.value
            val updatedRun = runRes.getOrNull() ?: current.runMetrics
            client.getBikeDisplayMetrics { bikeRes ->
                val updatedBike = bikeRes.getOrNull() ?: current.bikeMetrics
                client.getBikeSplitMultiplier { splitRes ->
                    val updatedSplit = splitRes.getOrNull() ?: current.bikeSplitMultiplier
                    val merged = BandActivityMetricsConfig(updatedRun, updatedBike, updatedSplit)
                    activityMetricsConfig.value = merged
                    BandActivityMetricsPreferences.save(getApplication(), merged)
                    isSyncingActivityMetrics.value = false
                    activityMetricsStatus.value = "Loaded current Run & Bike display metrics from Band."
                }
            }
        }
    }

    fun saveAndSyncActivityDisplayMetrics(config: BandActivityMetricsConfig) {
        activityMetricsConfig.value = config
        BandActivityMetricsPreferences.save(getApplication(), config)
        val client = bleService?.getBleClient()
        if (client == null || !client.isConnected) {
            activityMetricsStatus.value = "Saved locally. Connect your Band to push changes."
            return
        }
        isSyncingActivityMetrics.value = true
        activityMetricsStatus.value = "Syncing Run & Bike display metrics to Band…"
        client.setRunDisplayMetrics(config.runMetrics) { runRes ->
            if (runRes is CommandResult.Failure) {
                isSyncingActivityMetrics.value = false
                activityMetricsStatus.value = "Run metrics failed: ${runRes.error}"
                return@setRunDisplayMetrics
            }
            client.setBikeDisplayMetrics(config.bikeMetrics) { bikeRes ->
                if (bikeRes is CommandResult.Failure) {
                    isSyncingActivityMetrics.value = false
                    activityMetricsStatus.value = "Bike metrics failed: ${bikeRes.error}"
                    return@setBikeDisplayMetrics
                }
                client.setBikeSplitMultiplier(config.bikeSplitMultiplier) { splitRes ->
                    isSyncingActivityMetrics.value = false
                    activityMetricsStatus.value = when (splitRes) {
                        is CommandResult.Success -> "Synced Run & Bike display metrics + split distance to Band!"
                        is CommandResult.Failure -> "Split distance failed: ${splitRes.error}"
                        else -> "Sync completed."
                    }
                }
            }
        }
    }

    // ── Alarms & Native On-Band Reminders Actions ───────────────────────────

    fun saveAndSyncBedtimeReminder(schedule: BandReminderSchedule) {
        bedtimeReminder.value = schedule
        BandRemindersPreferences.saveBedtime(getApplication(), schedule)
        val client = bleService?.getBleClient()
        if (client == null || !client.isConnected) {
            remindersStatus.value = "Bedtime reminder saved locally. Connect your Band to sync."
            return
        }
        isSyncingReminders.value = true
        remindersStatus.value = if (schedule.enabled) "Syncing Bedtime reminder to Band…" else "Disabling Bedtime reminder on Band…"
        val onDone: (CommandResult) -> Unit = { res ->
            isSyncingReminders.value = false
            remindersStatus.value = when (res) {
                is CommandResult.Success -> if (schedule.enabled) {
                    "Bedtime reminder synced to Band (runs offline on wrist)."
                } else {
                    "Bedtime reminder disabled on Band."
                }
                is CommandResult.Failure -> "Bedtime reminder failed: ${res.error}"
                else -> "Bedtime reminder updated."
            }
        }
        if (schedule.enabled && schedule.daysMask != 0) {
            client.setSleepNotification(schedule, onDone)
        } else {
            client.disableSleepNotification(onDone)
        }
    }

    fun saveAndSyncLightReminder(schedule: BandReminderSchedule) {
        lightReminder.value = schedule
        BandRemindersPreferences.saveLight(getApplication(), schedule)
        val client = bleService?.getBleClient()
        if (client == null || !client.isConnected) {
            remindersStatus.value = "Daylight reminder saved locally. Connect your Band to sync."
            return
        }
        if (client.bandClass == BandClass.CARGO) {
            remindersStatus.value = "Daylight reminder is only supported on Band 2."
            return
        }
        isSyncingReminders.value = true
        remindersStatus.value = if (schedule.enabled) "Syncing Daylight reminder to Band…" else "Disabling Daylight reminder on Band…"
        val onDone: (CommandResult) -> Unit = { res ->
            isSyncingReminders.value = false
            remindersStatus.value = when (res) {
                is CommandResult.Success -> if (schedule.enabled) {
                    "Daylight reminder synced to Band (runs offline on wrist)."
                } else {
                    "Daylight reminder disabled on Band."
                }
                is CommandResult.Failure -> "Daylight reminder failed: ${res.error}"
                else -> "Daylight reminder updated."
            }
        }
        if (schedule.enabled && schedule.daysMask != 0) {
            client.setLightExposureNotification(schedule, onDone)
        } else {
            client.disableLightExposureNotification(onDone)
        }
    }

    fun readRemindersFromBand() {
        val client = bleService?.getBleClient()
        if (client == null || !client.isConnected) {
            remindersStatus.value = "Connect your Band to read on-wrist reminders."
            return
        }
        isSyncingReminders.value = true
        remindersStatus.value = "Reading native reminders from Band…"
        client.getSleepNotification { sleepRes ->
            sleepRes.onSuccess { sched ->
                bedtimeReminder.value = sched
                BandRemindersPreferences.saveBedtime(getApplication(), sched)
            }
            if (client.bandClass == BandClass.CARGO) {
                isSyncingReminders.value = false
                remindersStatus.value = if (sleepRes.isSuccess) {
                    "Loaded Bedtime reminder from Band."
                } else {
                    "Read failed: ${sleepRes.exceptionOrNull()?.message ?: "unknown error"}"
                }
                return@getSleepNotification
            }
            client.getLightExposureNotification { lightRes ->
                lightRes.onSuccess { sched ->
                    lightReminder.value = sched
                    BandRemindersPreferences.saveLight(getApplication(), sched)
                }
                isSyncingReminders.value = false
                remindersStatus.value = when {
                    sleepRes.isSuccess && lightRes.isSuccess -> "Loaded Bedtime & Daylight reminders from Band."
                    sleepRes.isSuccess -> "Loaded Bedtime reminder (Daylight unavailable)."
                    lightRes.isSuccess -> "Loaded Daylight reminder (Bedtime unavailable)."
                    else -> "Could not read reminders: ${sleepRes.exceptionOrNull()?.message ?: "error"}"
                }
            }
        }
    }

    fun addCustomAlarm(label: String, hour: Int, minute: Int, daysMask: Int) {
        val cleanLabel = label.trim().ifBlank { "Band Alarm" }.take(32)
        val alarm = BandCustomAlarm(
            label = cleanLabel,
            hour = hour.coerceIn(0, 23),
            minute = minute.coerceIn(0, 59),
            daysMask = daysMask and 0x7F,
            enabled = true
        )
        val updated = (customAlarms.value + alarm).sortedWith(compareBy({ it.hour }, { it.minute }))
        customAlarms.value = updated
        BandRemindersPreferences.saveAlarms(getApplication(), updated)
        BandAlarmScheduler.scheduleAlarm(getApplication(), alarm)
        remindersStatus.value = "Scheduled '${alarm.label}' for %02d:%02d.".format(alarm.hour, alarm.minute)
    }

    fun toggleCustomAlarm(alarmId: String, enabled: Boolean) {
        val updated = customAlarms.value.map { a ->
            if (a.id == alarmId) a.copy(enabled = enabled) else a
        }
        customAlarms.value = updated
        BandRemindersPreferences.saveAlarms(getApplication(), updated)
        val target = updated.firstOrNull { it.id == alarmId } ?: return
        if (enabled) {
            BandAlarmScheduler.scheduleAlarm(getApplication(), target)
            remindersStatus.value = "Enabled '${target.label}'."
        } else {
            BandAlarmScheduler.cancelAlarm(getApplication(), target)
            remindersStatus.value = "Disabled '${target.label}'."
        }
    }

    fun deleteCustomAlarm(alarmId: String) {
        val target = customAlarms.value.firstOrNull { it.id == alarmId }
        if (target != null) {
            BandAlarmScheduler.cancelAlarm(getApplication(), target)
        }
        val updated = customAlarms.value.filterNot { it.id == alarmId }
        customAlarms.value = updated
        BandRemindersPreferences.saveAlarms(getApplication(), updated)
        remindersStatus.value = target?.let { "Deleted '${it.label}'." }
    }

    fun testAlarmOnBand(label: String = "ReBand Alarm") {
        val client = bleService?.getBleClient()
        if (client == null || !client.isConnected) {
            remindersStatus.value = "Connect your Band to test wrist alerts."
            return
        }
        client.sendDialog(title = label.ifBlank { "ReBand Alarm" }, body = "Test Wrist Alert")
        client.playVibration(BandVibration.Pattern.AlertAlarm)
        remindersStatus.value = "Sent test alarm buzz to Band."
    }

    // ── Golf Course Search, Library & Band 2 Sync (Facility 0xA1) ───────────

    fun searchGolfCourses(query: String) {
        val q = query.trim()
        if (q.length < 2) {
            golfSearchResults.value = emptyList()
            golfStatus.value = "Enter at least 2 characters to search OpenStreetMap."
            return
        }
        isSearchingGolf.value = true
        golfStatus.value = "Searching OpenStreetMap for \"$q\"…"
        viewModelScope.launch {
            val res = BandGolfCourseFetcher.searchCourses(q)
            isSearchingGolf.value = false
            res.onSuccess { list ->
                golfSearchResults.value = list
                golfStatus.value = if (list.isEmpty()) {
                    "No golf courses found for \"$q\". Try a city or club name."
                } else {
                    "Found ${list.size} course${if (list.size == 1) "" else "s"} — tap Import to fetch hole GPS."
                }
            }.onFailure { err ->
                golfStatus.value = "Search failed: ${err.message ?: "network error"}"
            }
        }
    }

    fun importGolfCourseFromOsm(result: GolfCourseSearchResult) {
        isSearchingGolf.value = true
        golfStatus.value = "Downloading hole & green GPS for ${result.name}…"
        viewModelScope.launch {
            val res = BandGolfCourseFetcher.fetchCourseDetails(result)
            isSearchingGolf.value = false
            res.onSuccess { course ->
                val updated = listOf(course) + golfCourses.value.filterNot { it.id == course.id }
                golfCourses.value = updated
                GolfCourseRepository.saveCourses(getApplication(), updated)
                refreshFitnessSync()
                golfStatus.value = "Imported ${course.name} (${course.holes.size} holes, ${course.mappedGpsHoles} with GPS)."
            }.onFailure { err ->
                golfStatus.value = "Import failed: ${err.message ?: "Overpass error"}"
            }
        }
    }

    fun saveGolfCourse(course: GolfCourse) {
        val updated = if (golfCourses.value.any { it.id == course.id }) {
            golfCourses.value.map { if (it.id == course.id) course else it }
        } else {
            listOf(course) + golfCourses.value
        }
        golfCourses.value = updated
        GolfCourseRepository.saveCourses(getApplication(), updated)
        refreshFitnessSync()
        golfStatus.value = "Saved ${course.name} (${course.holes.size} holes, Par ${course.totalPar})."
    }

    fun deleteGolfCourse(courseId: String) {
        val target = golfCourses.value.firstOrNull { it.id == courseId }
        val updated = golfCourses.value.filterNot { it.id == courseId }
        golfCourses.value = updated
        GolfCourseRepository.saveCourses(getApplication(), updated)
        refreshFitnessSync()
        if (syncedGolfCourseId.value == courseId) {
            syncedGolfCourseId.value = null
        }
        golfStatus.value = target?.let { "Deleted ${it.name}." }
    }

    fun syncGolfCourseToBand(course: GolfCourse) {
        val client = bleService?.getBleClient()
        if (client == null || !client.isConnected) {
            golfStatus.value = "Connect your Band 2 to sync ${course.name}."
            return
        }
        if (client.bandClass == BandClass.CARGO) {
            golfStatus.value = "Golf tile is only supported on Band 2."
            return
        }
        val useMeters = userSettings.value.distanceMetric
        val address = currentDeviceAddress.value ?: return
        if (course.hasPlaceholderGreens) {
            golfStatus.value = "Missing hole GPS. Reimport the course before syncing."
            return
        }
        val binary = runCatching { BandGolfCourseCodec.encode(course, useMeters) }.getOrElse { e ->
            golfStatus.value = "Encode failed: ${e.message}"
            return
        }
        isSyncingGolf.value = true
        golfStatus.value = "Syncing ${course.name} (${binary.size} B) to Band 2…"
        client.pushGolfCourse(binary) { res ->
            isSyncingGolf.value = false
            when (res) {
                is CommandResult.Success -> {
                    fitnessSync.edit().putString("golf_$address", fitnessStamp(course.id, binary)).apply()
                    refreshFitnessSync()
                    golfStatus.value = "Synced ${course.name} to Band 2 Golf tile!"
                }
                is CommandResult.Failure -> {
                    golfStatus.value = "Golf sync failed: ${res.error}"
                }
                else -> {
                    golfStatus.value = "Golf sync finished."
                }
            }
        }
    }

    // ── Actionable Health Sensor Tools Actions ──────────────────────────────

    /**
     * Runs an auto-stopping sensor sample (default 15s), records the reading to local history,
     * and automatically unsubscribes sensors it turned on so Band battery isn't drained.
     */
    fun startQuickSensorSample(sensor: BandSensor, durationSec: Int = 15) {
        if (!isConnected.value) {
            quickSampleStatus.value = "Connect your Band to sample ${sensor.name}."
            return
        }
        if (activeQuickSampleSensor.value != null) return
        val started = System.currentTimeMillis()
        val address = currentDeviceAddress.value
        val turnedOn = mutableListOf<BandSensor>()
        if (sensor !in activeSubscriptions.value) {
            toggleSubscription(sensor, true)
            turnedOn.add(sensor)
        }
        // For GSR Stress Check, also sample optical HR briefly for a combined stress score
        if (sensor == BandSensor.Gsr && BandSensor.HeartRate !in activeSubscriptions.value) {
            toggleSubscription(BandSensor.HeartRate, true)
            turnedOn.add(BandSensor.HeartRate)
        }
        activeQuickSampleSensor.value = sensor
        quickSampleStatus.value = "Sampling for ${durationSec}s…"

        quickSampleJob = viewModelScope.launch {
            try {
                delay(durationSec * 1000L)
                val now = System.currentTimeMillis()
                when (sensor) {
                    BandSensor.SkinTemperature -> {
                        val tempC = skinTempReading.value?.takeIf { it.timestamp >= started }?.tempCelsius
                        refreshActivityAndLastReadings()
                        quickSampleStatus.value = if (tempC != null && tempC in 20f..45f) {
                            "Logged skin temp: ${BandUnitFormatter.formatTemperature(tempC.toDouble(), userSettings.value.tempMetric)}"
                        } else {
                            "No skin temp reading received — ensure Band is worn snugly."
                        }
                    }
                    BandSensor.Gsr -> {
                        val gsr = gsrReading.value?.takeIf { it.timestamp >= started }?.resistance
                        val hr = hrReading.value?.takeIf { it.timestamp >= started && it.quality == 0 }?.bpm?.takeIf { it > 0 }
                        if (gsr != null && gsr > 0) {
                            val (score, label) = BandHealthEngine.computeStressSnapshot(gsr, hr)
                            val entry = StressSnapshotEntry(now, gsr, hr, score, label)
                            stressSnapshots.value = BandSensorToolsStore.addStressSnapshot(getApplication(), entry)
                            quickSampleStatus.value = "Stress check logged: $label ($score/100)"
                        } else {
                            quickSampleStatus.value = "No GSR reading received — ensure clasp contacts skin."
                        }
                    }
                    BandSensor.UV -> {
                        val uv = uvReading.value?.takeIf { it.timestamp >= started && it.indexLevel in 0..4 }
                        if (uv != null) {
                            val entry = UvCheckEntry(now, uv.indexLevel, uv.levelName)
                            uvChecks.value = BandSensorToolsStore.addUvCheck(getApplication(), entry)
                            quickSampleStatus.value = "UV check logged: ${uv.levelName}"
                        } else {
                            quickSampleStatus.value = "No UV reading received — point Band sensor toward sky."
                        }
                    }
                    else -> Unit
                }
            } finally {
                turnedOn.forEach { s ->
                    if (address == currentDeviceAddress.value) {
                        toggleSubscription(s, false)
                    }
                }
                if (activeQuickSampleSensor.value == sensor) {
                    activeQuickSampleSensor.value = null
                }
            }
        }
    }

    fun updateUvToolPrefs(skinType: Int, spf: Int) {
        val updated = uvToolPrefs.value.copy(skinType = skinType.coerceIn(1, 6), spf = spf)
        uvToolPrefs.value = updated
        BandSensorToolsStore.saveUvPrefs(getApplication(), updated)
    }

    fun startSunscreenTimer(minutes: Int) {
        val endMs = BandSensorToolsStore.scheduleSunscreenTimer(getApplication(), minutes)
        if (endMs == 0L) {
            quickSampleStatus.value = "Could not schedule the reminder."
            return
        }
        uvToolPrefs.value = uvToolPrefs.value.copy(sunscreenTimerEndsAtMs = endMs)
        quickSampleStatus.value = "Reminder set for $minutes min. Keep your Band connected."
    }

    fun cancelSunscreenTimer() {
        BandSensorToolsStore.cancelSunscreenTimer(getApplication())
        uvToolPrefs.value = uvToolPrefs.value.copy(sunscreenTimerEndsAtMs = 0L)
        quickSampleStatus.value = "Sunscreen reminder cancelled."
    }

    fun zeroAltimeterAtCurrentPressure() {
        if (!bandClass.value.hasBarometer || !isConnected.value) return
        val current = barometerReading.value?.takeIf {
            System.currentTimeMillis() - it.timestamp in 0..10_000L
        }?.airPressureHpa
        if (current == null || current !in 300.0..1150.0) {
            quickSampleStatus.value = "Sample barometer first to zero altitude."
            return
        }
        altimeterRefHpa.value = current
        BandSensorToolsStore.saveAltimeterRefHpa(getApplication(), current)
        quickSampleStatus.value = "Altimeter zeroed at %.1f hPa.".format(current)
    }

    fun clearAltimeterZero() {
        altimeterRefHpa.value = null
        BandSensorToolsStore.saveAltimeterRefHpa(getApplication(), null)
    }

    // ── Starbucks, Loyalty Cards & Finance Tile Actions ─────────────────────

    fun saveAndSyncStarbucksCard(cardNumber: String) {
        val clean = cardNumber.filter { it.isDigit() }.take(16)
        StarbucksCardPreferences.saveCardNumber(getApplication(), clean)
        starbucksCardNumber.value = clean
        val client = bleService?.getBleClient()
        if (client == null || !client.isConnected) {
            starbucksSyncStatus.value = "Saved locally. Connect your Band to push to the Starbucks tile."
            return
        }
        isSyncingStarbucks.value = true
        starbucksSyncStatus.value = "Pushing Starbucks barcode to Band…"
        val pkt = BandTileInstaller.buildStarbucksCardPagePacket(clean)
        client.pushTilePagePackets(BandTileInstaller.STARBUCKS_TILE_ID, listOf(pkt), uploadLayouts = true) { res ->
            isSyncingStarbucks.value = false
            starbucksSyncStatus.value = when (res) {
                is CommandResult.Success -> {
                    StarbucksCardPreferences.markSynced(getApplication())
                    "Starbucks Card barcode synced to Band!"
                }
                is CommandResult.Failure -> "Starbucks sync failed: ${res.error}"
                else -> "Starbucks sync finished."
            }
        }
    }

    fun addLoyaltyCard(entry: LoyaltyCardEntry) {
        val updated = (loyaltyCards.value + entry).take(LoyaltyCardsPreferences.MAX_CARDS)
        loyaltyCards.value = updated
        LoyaltyCardsPreferences.save(getApplication(), updated)
    }

    fun removeLoyaltyCard(cardId: String) {
        val updated = loyaltyCards.value.filterNot { it.id == cardId }
        loyaltyCards.value = updated
        LoyaltyCardsPreferences.save(getApplication(), updated)
        loyaltyCardsSyncStatus.value = "Card removed locally. Tap Sync to update Band."
    }

    fun clearAllLoyaltyCards() {
        loyaltyCards.value = emptyList()
        LoyaltyCardsPreferences.save(getApplication(), emptyList())
        val client = bleService?.getBleClient()
        if (client == null || !client.isConnected) {
            loyaltyCardsSyncStatus.value = "Cleared all saved cards locally."
            return
        }
        isSyncingLoyaltyCards.value = true
        loyaltyCardsSyncStatus.value = "Clearing all loyalty cards from Band…"
        client.clearTile(BandTileInstaller.LOYALTY_CARDS_TILE_ID) { res ->
            isSyncingLoyaltyCards.value = false
            loyaltyCardsSyncStatus.value = when (res) {
                is CommandResult.Success -> "Cleared all loyalty cards locally and on Band!"
                is CommandResult.Failure -> "Cleared locally, but Band clear failed: ${res.error}"
                else -> "Cleared all loyalty cards."
            }
        }
    }

    fun syncLoyaltyCardsToBand() {
        val cards = loyaltyCards.value
        val client = bleService?.getBleClient()
        if (client == null || !client.isConnected) {
            loyaltyCardsSyncStatus.value = "Connect your Band first to sync Loyalty Cards."
            return
        }
        isSyncingLoyaltyCards.value = true
        if (cards.isEmpty()) {
            loyaltyCardsSyncStatus.value = "Clearing all loyalty cards from Band…"
            client.clearTile(BandTileInstaller.LOYALTY_CARDS_TILE_ID) { res ->
                isSyncingLoyaltyCards.value = false
                loyaltyCardsSyncStatus.value = when (res) {
                    is CommandResult.Success -> "Cleared all loyalty cards from Band!"
                    is CommandResult.Failure -> "Failed to clear Band tile: ${res.error}"
                    else -> "Loyalty Cards tile cleared."
                }
            }
            return
        }

        loyaltyCardsSyncStatus.value = "Syncing ${cards.size} loyalty card${if (cards.size == 1) "" else "s"} to Band…"
        val packets = cards.map { card ->
            val pageUuid = runCatching { UUID.fromString(card.id) }.getOrElse { UUID.randomUUID() }
            BandTileInstaller.buildLoyaltyCardPagePacket(
                cardName = card.name,
                barcodeValue = card.barcodeValue,
                barcodeType = card.barcodeType,
                pageId = pageUuid
            )
        }
        // Clear old pages first so any removed cards are wiped from the Band before writing current cards
        client.clearTile(BandTileInstaller.LOYALTY_CARDS_TILE_ID) {
            client.pushTilePagePackets(BandTileInstaller.LOYALTY_CARDS_TILE_ID, packets, uploadLayouts = true) { res ->
                isSyncingLoyaltyCards.value = false
                loyaltyCardsSyncStatus.value = when (res) {
                    is CommandResult.Success -> "Synced ${cards.size} loyalty card${if (cards.size == 1) "" else "s"} to Band!"
                    is CommandResult.Failure -> "Loyalty Cards sync failed: ${res.error}"
                    else -> "Loyalty Cards sync finished."
                }
            }
        }
    }

    fun saveFinanceTileConfig(config: FinanceTileConfig) {
        financeTileConfig.value = config
        FinanceTilePreferences.save(getApplication(), config)
    }

    fun syncFinanceTileNow() {
        val config = financeTileConfig.value
        isSyncingFinance.value = true
        financeSyncStatus.value = "Fetching ${config.parsedSymbols().size} stock quote(s)…"
        viewModelScope.launch(Dispatchers.IO) {
            val quotes = runCatching { FinanceQuoteFetcher.fetchQuotes(config) }.getOrElse { e ->
                isSyncingFinance.value = false
                financeSyncStatus.value = e.message ?: "Failed to fetch stock quotes."
                return@launch
            }
            val summary = quotes.joinToString(" · ") { "${it.symbol} ${it.formattedPrice} (${it.formattedChangePercent})" }
            val updatedCfg = config.copy(lastSummary = summary)
            saveFinanceTileConfig(updatedCfg)

            val client = bleService?.getBleClient()
            if (client == null || !client.isConnected) {
                isSyncingFinance.value = false
                financeSyncStatus.value = "Fetched: $summary (connect Band to push)"
                return@launch
            }

            val now = Date()
            val timeStr = java.text.SimpleDateFormat("h:mm a", Locale.getDefault()).format(now)
            val dateStr = java.text.SimpleDateFormat("MMM d", Locale.getDefault()).format(now)
            val packets = mutableListOf<ByteArray>()
            packets.add(BandTileInstaller.buildFinanceLastUpdatedPagePacket(timeStr, dateStr))
            quotes.forEachIndexed { idx, q ->
                val pageUuid = UUID.fromString("5992928a-bd79-4bb5-9678-0000000000%02x".format(idx + 1))
                packets.add(
                    BandTileInstaller.buildFinanceStockPagePacket(
                        symbol = q.symbol,
                        priceText = q.formattedPrice,
                        changePercentText = q.formattedChangePercent,
                        changeValueText = q.formattedChangeValue,
                        isUp = q.isUp,
                        pageId = pageUuid
                    )
                )
            }
            client.pushTilePagePackets(BuiltInTile.Finance.uuid, packets, uploadLayouts = true) { res ->
                isSyncingFinance.value = false
                financeSyncStatus.value = when (res) {
                    is CommandResult.Success -> "Synced ${quotes.size} stocks: $summary"
                    is CommandResult.Failure -> "Band push failed: ${res.error}"
                    else -> "Finance sync finished."
                }
            }
        }
    }

    fun openFitnessTrends() {
        fitnessSubTab.value = 1
        refreshTrendsData()
    }

    fun selectTrendsTimeframe(timeframe: TrendsTimeframe) {
        selectedTrendsTimeframe.value = timeframe
        refreshTrendsData(forceBackfill = false)
    }

    fun refreshTrendsData(forceBackfill: Boolean = false) {
        viewModelScope.launch(Dispatchers.IO) {
            isLoadingTrends.value = true
            try {
                val deviceKey = currentDeviceAddress.value?.let {
                    SleepLogArchive(java.io.File(getApplication<Application>().filesDir, "band_logger_archive")).deviceKeyFor(it)
                } ?: return@launch
                val dailyDao = db.dailySummaryDao()
                val existingList = dailyDao.getAllSummaries(deviceKey)
                val existingByDay = existingList.associateBy { it.epochDay }

                val sleeps = db.sleepDao().getSleepSessions(deviceKey)
                val workouts = db.workoutDao().getWorkouts(deviceKey)

                val now = System.currentTimeMillis()
                val windowStart = if (forceBackfill || existingList.isEmpty()) 0L else (now - 35L * 86_400_000L)
                val steps = db.sensorDao().getStepsBetween(windowStart, now).filter { it.deviceKey == deviceKey }
                val heartRates = db.sensorDao().getHeartRatesBetween(windowStart, now).filter { it.deviceKey == deviceKey }

                val merged = BandTrendsEngine.buildDailySummaries(
                    deviceKey = deviceKey,
                    existingByDay = existingByDay,
                    sleepSessions = sleeps,
                    workouts = workouts,
                    stepRecords = steps,
                    heartRates = heartRates,
                    nowMillis = now
                )
                if (merged.isNotEmpty()) {
                    dailyDao.insertOrUpdateAll(merged)
                    HealthConnectSyncManager.maybeAutoSync(getApplication())
                }

                val report = BandTrendsEngine.buildReport(
                    allSummaries = merged,
                    allWorkouts = workouts,
                    timeframe = selectedTrendsTimeframe.value,
                    userSettings = userSettings.value
                )
                if (currentDeviceAddress.value?.let(loggerArchive::deviceKeyFor) == deviceKey) trendsReport.value = report
            } catch (e: Exception) {
                Log.w("BandViewModel", "Failed to compute trends report: ${e.message}")
            } finally {
                isLoadingTrends.value = false
            }
        }
    }

    // ── GPS Ephemeris (A-GPS) Actions ───────────────────────────────────────

    fun updateGpsEphemerisUrl(url: String) {
        val updated = gpsEphemerisSettings.value.copy(sourceUrl = url.trim())
        BandGpsEphemerisPreferences.save(getApplication(), updated)
        gpsEphemerisSettings.value = updated
    }

    fun updateGpsEphemerisAutoSettings(
        autoSyncEnabled: Boolean = gpsEphemerisSettings.value.autoSyncEnabled,
        useCustomUrl: Boolean = gpsEphemerisSettings.value.useCustomUrl,
        autoSyncIntervalHours: Int = gpsEphemerisSettings.value.autoSyncIntervalHours,
        sourceUrl: String = gpsEphemerisSettings.value.sourceUrl
    ) {
        val updated = gpsEphemerisSettings.value.copy(
            autoSyncEnabled = autoSyncEnabled,
            useCustomUrl = useCustomUrl,
            autoSyncIntervalHours = autoSyncIntervalHours.coerceIn(1, 48),
            sourceUrl = sourceUrl.trim()
        )
        BandGpsEphemerisPreferences.save(getApplication(), updated)
        gpsEphemerisSettings.value = updated
        bleService?.reconcileLiveTilesAutoSync(triggerImmediatelyIfStale = autoSyncEnabled)
    }

    fun syncGpsEphemerisAutoNow() {
        val client = bleService?.getBleClient()
        if (client == null || !isConnected.value) {
            gpsEphemerisStatus.value = "Connect your Band first."
            return
        }
        val settings = gpsEphemerisSettings.value
        val fwVer = deviceInfo.value?.firmwareVersion ?: client.firmwareVersion
        isSyncingEphemeris.value = true
        gpsEphemerisStatus.value = if (BandGpsModernEphemeris.supportsModernEphemeris(fwVer) && !settings.useCustomUrl) {
            "Downloading latest RINEX from UCSD Garner..."
        } else {
            "Downloading GPS ephemeris..."
        }
        viewModelScope.launch(Dispatchers.IO) {
            val fetched = BandGpsEphemerisManager.fetchAutoEphemeris(settings, fwVer)
            fetched.fold(
                onSuccess = { (bytes, sourceLabel) ->
                    withContext(Dispatchers.Main) {
                        gpsEphemerisStatus.value = "Uploading ${bytes.size / 1024} KB ($sourceLabel)..."
                        client.uploadGpsEphemeris(bytes) { uploadRes ->
                            isSyncingEphemeris.value = false
                            when (uploadRes) {
                                is CommandResult.Success -> {
                                    val updated = gpsEphemerisSettings.value.copy(
                                        lastSyncedMillis = System.currentTimeMillis(),
                                        lastSourceLabel = sourceLabel
                                    )
                                    BandGpsEphemerisPreferences.save(getApplication(), updated)
                                    gpsEphemerisSettings.value = updated
                                    gpsEphemerisStatus.value = "Synced $sourceLabel!"
                                    checkGpsEphemerisValidity()
                                }
                                is CommandResult.Failure -> {
                                    gpsEphemerisStatus.value = "Upload failed: ${uploadRes.error}"
                                }
                                else -> gpsEphemerisStatus.value = "Upload finished"
                            }
                        }
                    }
                },
                onFailure = { err ->
                    withContext(Dispatchers.Main) {
                        isSyncingEphemeris.value = false
                        gpsEphemerisStatus.value = "Sync failed: ${err.message}"
                    }
                }
            )
        }
    }

    fun checkGpsEphemerisValidity() {
        val client = bleService?.getBleClient()
        if (client == null || !isConnected.value) {
            gpsEphemerisStatus.value = "Connect your Band to check GPS ephemeris."
            return
        }
        isSyncingEphemeris.value = true
        gpsEphemerisStatus.value = "Checking Band GPS ephemeris..."
        client.getGpsEphemerisValidity { res ->
            isSyncingEphemeris.value = false
            res.fold(
                onSuccess = { (validity, rawHex) ->
                    log("GPS Ephemeris Validity raw: $rawHex")
                    gpsEphemerisValidity.value = validity
                    if (validity != null) {
                        val updated = gpsEphemerisSettings.value.copy(lastValidUntilMillis = validity.validUntilMillis)
                        BandGpsEphemerisPreferences.save(getApplication(), updated)
                        gpsEphemerisSettings.value = updated
                        gpsEphemerisStatus.value = "Status: ${validity.stateAt().label}"
                    } else {
                        gpsEphemerisStatus.value = "No valid GPS ephemeris on Band (raw: $rawHex)"
                    }
                },
                onFailure = { err ->
                    gpsEphemerisStatus.value = "Check failed: ${err.message}"
                }
            )
        }
    }

    fun syncGpsEphemerisFromUrl(url: String) {
        val client = bleService?.getBleClient()
        if (client == null || !isConnected.value) {
            gpsEphemerisStatus.value = "Connect your Band first."
            return
        }
        updateGpsEphemerisUrl(url)
        isSyncingEphemeris.value = true
        gpsEphemerisStatus.value = "Downloading GPS ephemeris..."
        viewModelScope.launch(Dispatchers.IO) {
            val fwVer = deviceInfo.value?.firmwareVersion ?: client.firmwareVersion
            val fetched = BandGpsEphemerisManager.fetchFromUrl(url, fwVer)
            fetched.fold(
                onSuccess = { bytes ->
                    withContext(Dispatchers.Main) {
                        gpsEphemerisStatus.value = "Uploading ${bytes.size / 1024} KB to Band..."
                        client.uploadGpsEphemeris(bytes) { uploadRes ->
                            isSyncingEphemeris.value = false
                            when (uploadRes) {
                                is CommandResult.Success -> {
                                    val updated = gpsEphemerisSettings.value.copy(
                                        lastSyncedMillis = System.currentTimeMillis(),
                                        lastSourceLabel = "URL (${bytes.size / 1024} KB)"
                                    )
                                    BandGpsEphemerisPreferences.save(getApplication(), updated)
                                    gpsEphemerisSettings.value = updated
                                    gpsEphemerisStatus.value = "Uploaded GPS ephemeris (${bytes.size / 1024} KB)!"
                                    checkGpsEphemerisValidity()
                                }
                                is CommandResult.Failure -> {
                                    gpsEphemerisStatus.value = "Upload failed: ${uploadRes.error}"
                                }
                                else -> gpsEphemerisStatus.value = "Upload finished"
                            }
                        }
                    }
                },
                onFailure = { err ->
                    withContext(Dispatchers.Main) {
                        isSyncingEphemeris.value = false
                        gpsEphemerisStatus.value = "Download failed: ${err.message}"
                    }
                }
            )
        }
    }

    fun importGpsEphemerisFromUri(uri: android.net.Uri) {
        val client = bleService?.getBleClient()
        if (client == null || !isConnected.value) {
            gpsEphemerisStatus.value = "Connect your Band first."
            return
        }
        isSyncingEphemeris.value = true
        gpsEphemerisStatus.value = "Reading ephemeris file..."
        viewModelScope.launch(Dispatchers.IO) {
            val readRes = runCatching {
                val bytes = getApplication<Application>().contentResolver.openInputStream(uri)?.use { it.readBytes() }
                    ?: throw IllegalStateException("Could not read selected file")
                val fwVer = deviceInfo.value?.firmwareVersion ?: client.firmwareVersion
                BandGpsEphemerisManager.validateEphemerisPayload(bytes, fwVer).getOrThrow()
            }
            readRes.fold(
                onSuccess = { bytes ->
                    withContext(Dispatchers.Main) {
                        gpsEphemerisStatus.value = "Uploading ${bytes.size / 1024} KB to Band..."
                        client.uploadGpsEphemeris(bytes) { uploadRes ->
                            isSyncingEphemeris.value = false
                            when (uploadRes) {
                                is CommandResult.Success -> {
                                    val updated = gpsEphemerisSettings.value.copy(
                                        lastSyncedMillis = System.currentTimeMillis(),
                                        lastSourceLabel = "Local file (${bytes.size / 1024} KB)"
                                    )
                                    BandGpsEphemerisPreferences.save(getApplication(), updated)
                                    gpsEphemerisSettings.value = updated
                                    gpsEphemerisStatus.value = "Uploaded GPS ephemeris (${bytes.size / 1024} KB)!"
                                    checkGpsEphemerisValidity()
                                }
                                is CommandResult.Failure -> gpsEphemerisStatus.value = "Upload failed: ${uploadRes.error}"
                                else -> gpsEphemerisStatus.value = "Upload finished"
                            }
                        }
                    }
                },
                onFailure = { err ->
                    withContext(Dispatchers.Main) {
                        isSyncingEphemeris.value = false
                        gpsEphemerisStatus.value = "Import failed: ${err.message}"
                    }
                }
            )
        }
    }

    /**
     * Dumps EFlash Slot 3 (Copy A @ 0x006000 and Copy B @ 0x02C000, up to 0x26000 B each)
     * from the connected Band 2 into app external files (`eflash_dumps/`).
     */
    fun dumpEFlashSlot3() {
        val client = bleService?.getBleClient()
        if (client == null || !isConnected.value) {
            gpsEphemerisStatus.value = "Connect your Band first."
            return
        }
        isSyncingEphemeris.value = true
        gpsEphemerisStatus.value = "Reading EFlash Slot 3 headers..."

        val dumpDir = java.io.File(getApplication<Application>().getExternalFilesDir(null), "eflash_dumps").apply { mkdirs() }
        val ts = java.text.SimpleDateFormat("yyyyMMdd_HHmmss", java.util.Locale.US).format(java.util.Date())

        fun readSlotCopy(label: String, baseAddr: Int, maxSlotBytes: Int = 0x26000, onDone: (Result<java.io.File>) -> Unit) {
            client.readEFlashRange(baseAddr, 4096) { headRes ->
                headRes.fold(
                    onSuccess = { firstPage ->
                        val bb = java.nio.ByteBuffer.wrap(firstPage).order(java.nio.ByteOrder.LITTLE_ENDIAN)
                        val flags = bb.getInt(0)
                        val crc = bb.getInt(4)
                        val payloadSz = bb.getInt(8)
                        val seq = bb.getInt(16)
                        val validHeader = (flags and 0xFF) == 0xD4 && payloadSz in 1..(maxSlotBytes - 24)
                        val targetBytes = if (validHeader) {
                            ((24 + payloadSz + 4095) / 4096) * 4096
                        } else {
                            4096
                        }
                        val finalize: (ByteArray) -> Unit = { allBytes ->
                            val outBytes = if (validHeader) allBytes.copyOfRange(0, 24 + payloadSz) else allBytes
                            val outFile = java.io.File(dumpDir, "slot3_${label}_0x${baseAddr.toString(16).padStart(6, '0')}_$ts.bin")
                            outFile.writeBytes(outBytes)
                            log("Saved Slot 3 $label (${outBytes.size} B, flags=0x${flags.toUInt().toString(16)}, crc=0x${crc.toUInt().toString(16)}, seq=$seq) -> ${outFile.absolutePath}")
                            onDone(Result.success(outFile))
                        }
                        if (targetBytes <= 4096) {
                            finalize(firstPage)
                        } else {
                            gpsEphemerisStatus.value = "Reading Slot 3 $label (${targetBytes / 1024} KB)..."
                            client.readEFlashRange(
                                startAddress = baseAddr + 4096,
                                totalBytes = targetBytes - 4096,
                                onProgress = { done, total ->
                                    gpsEphemerisStatus.value = "Reading Slot 3 $label: ${(4096 + done) / 1024}/${targetBytes / 1024} KB"
                                }
                            ) { restRes ->
                                restRes.fold(
                                    onSuccess = { rest -> finalize(firstPage + rest) },
                                    onFailure = { onDone(Result.failure(it)) }
                                )
                            }
                        }
                    },
                    onFailure = { onDone(Result.failure(it)) }
                )
            }
        }

        readSlotCopy("copyA", 0x006000) { resA ->
            resA.fold(
                onSuccess = { fileA ->
                    readSlotCopy("copyB", 0x02C000) { resB ->
                        isSyncingEphemeris.value = false
                        resB.fold(
                            onSuccess = { fileB ->
                                gpsEphemerisStatus.value = "Dumped Slot 3 A (${fileA.length()} B) & B (${fileB.length()} B) to eflash_dumps/"
                            },
                            onFailure = { err ->
                                gpsEphemerisStatus.value = "Slot 3 Copy A saved, Copy B failed: ${err.message}"
                            }
                        )
                    }
                },
                onFailure = { err ->
                    isSyncingEphemeris.value = false
                    gpsEphemerisStatus.value = "Slot 3 dump failed: ${err.message}"
                }
            )
        }
    }

    /**
     * Dumps the entire 0xC002 EFlash slot filesystem (0x000000..0xB7FFFF = 12,058,624 bytes)
     * using read-only EFlash_ReadUnaligned (0x33, Code 1) into `eflash_dumps/`.
     */
    fun dumpFullEFlashSlots() {
        val client = bleService?.getBleClient()
        if (client == null || !isConnected.value) {
            gpsEphemerisStatus.value = "Connect your Band first."
            return
        }
        isSyncingEphemeris.value = true
        val totalBytes = 0x00B80000 // 12,058,624 B (all 176 A/B slots)
        val dumpDir = java.io.File(getApplication<Application>().getExternalFilesDir(null), "eflash_dumps").apply { mkdirs() }
        val ts = java.text.SimpleDateFormat("yyyyMMdd_HHmmss", java.util.Locale.US).format(java.util.Date())
        val outFile = java.io.File(dumpDir, "eflash_slots_0x000000_0xB7FFFF_$ts.bin")
        gpsEphemerisStatus.value = "Dumping EFlash slots (0 / ${totalBytes / 1024} KB)..."
        client.readEFlashRangeToFile(
            startAddress = 0x00000000,
            totalBytes = totalBytes,
            outFile = outFile,
            chunkSize = 4096,
            onProgress = { done, total ->
                if ((done % (64 * 1024)) == 0 || done == total) {
                    val pct = (done * 100L) / total
                    gpsEphemerisStatus.value = "Dumping EFlash slots: ${done / 1024}/${total / 1024} KB ($pct%)"
                }
            }
        ) { res ->
            isSyncingEphemeris.value = false
            res.fold(
                onSuccess = { file ->
                    log("Saved full EFlash slots (${file.length()} B) -> ${file.absolutePath}")
                    gpsEphemerisStatus.value = "Saved full EFlash (${file.length() / 1024} KB) to eflash_dumps/${file.name}"
                },
                onFailure = { err ->
                    gpsEphemerisStatus.value = "Full EFlash dump failed: ${err.message}"
                }
            )
        }
    }

    fun clearTile(tileId: UUID) {
        val service = bleService
        if (service != null && isConnected.value) {
            log("Clearing notifications and pages for tile $tileId...")
            tileOperationStatus.value = "Clearing tile..."
            service.clearTile(tileId) { result ->
                when (result) {
                    is CommandResult.Success -> {
                        log("Tile $tileId cleared successfully!")
                        tileOperationStatus.value = "Tile cleared!"
                    }
                    is CommandResult.Failure -> {
                        log("Failed to clear tile $tileId: ${result.error}")
                        tileOperationStatus.value = "Failed to clear: ${result.error}"
                    }
                    else -> {}
                }
            }
        } else {
            log("Cannot clear tile: Band not connected")
        }
    }

    fun testTileCommands() {
        val client = bleService?.getBleClient()
        if (client != null) {
            log("Testing tile commands on Band...")
            client.testTileCommands { msg ->
                log(msg)
            }
        } else {
            log("Cannot test tiles: Band not connected")
        }
    }

    fun runSmokeTest() {
        if (!isConnected.value) {
            log("Smoke Test: Cannot run — Band is not connected!")
            return
        }
        if (isSmokeTestRunning.value) return

        viewModelScope.launch {
            isSmokeTestRunning.value = true
            try {
                log("═══════════════════════════════════════")
                log("🚀 STARTING AUTOMATED SMOKE TEST")
                log("═══════════════════════════════════════")

                // Step 1: Sync time
                smokeTestStatus.value = "1/6: Synchronizing UTC Time..."
                log("[Smoke Test 1/6] Synchronizing UTC time with Band...")
                syncTime()
                delay(1200.milliseconds)

                // Step 2: Haptic pulse
                smokeTestStatus.value = "2/6: Testing Haptic Vibration..."
                log("[Smoke Test 2/6] Triggering haptic feedback on wrist...")
                playVibration(BandVibration.Pattern.SystemButtonFeedback)
                delay(1200.milliseconds)

                // Step 3: Subscribe to HR
                smokeTestStatus.value = "3/6: Subscribing to Heart Rate Sensor..."
                log("[Smoke Test 3/6] Subscribing to Heart Rate sensor...")
                toggleSubscription(BandSensor.HeartRate, true)

                // Step 4: Stream HR and verify SQLite persistence
                smokeTestStatus.value = "4/6: Streaming HR and verifying SQLite writes (5s)..."
                log("[Smoke Test 4/6] Waiting 5s for live sensor samples and DB writes...")
                delay(5000.milliseconds)

                // Step 5: Unsubscribe from HR
                smokeTestStatus.value = "5/6: Unsubscribing from Heart Rate..."
                log("[Smoke Test 5/6] Unsubscribing from Heart Rate...")
                toggleSubscription(BandSensor.HeartRate, false)
                refreshDbStats()
                delay(800.milliseconds)

                // Step 6: Send Test Notification & Success vibration
                smokeTestStatus.value = "6/6: Sending Verification Tile Notification..."
                log("[Smoke Test 6/6] Sending test notification to Band screen...")
                sendNotification("Smoke Test", "All systems operational! DB rows: ${dbStats.value.totalCount}")
                delay(1200.milliseconds)
                playVibration(BandVibration.Pattern.ToastTextMessage)

                log("═══════════════════════════════════════")
                log("✅ SMOKE TEST PASSED! All systems operational.")
                log("═══════════════════════════════════════")
                smokeTestStatus.value = "Passed! All systems operational ✅"
            } catch (e: Exception) {
                if (e is CancellationException) throw e
                log("❌ SMOKE TEST FAILED: ${e.message}")
                smokeTestStatus.value = "Failed: ${e.message}"
            } finally {
                delay(3000.milliseconds)
                isSmokeTestRunning.value = false
            }
        }
    }

    fun startProvisioning(
        userName: String,
        heightCm: Int,
        weightKg: Int,
        gender: Int
    ) {
        val service = bleService
        if (service == null || !isConnected.value) {
            log("Cannot provision: Band is not connected")
            return
        }

        isProvisioning.value = true
        provisioningProgress.value = 0.05f
        provisioningStep.value = "Starting setup sequence..."
        log("Starting OOBE provisioning for \"$userName\"...")

        val profile = ProfileStruct.defaultProfile(
            name = userName.ifBlank { "Band User" },
            heightCm = heightCm,
            weightKg = weightKg,
            gender = gender
        )

        service.provisionNewBand(
            profile = profile,
            onProgress = { step, progress ->
                provisioningStep.value = step
                provisioningProgress.value = progress
                log("Setup: $step (${(progress * 100).toInt()}%)")
            },
            onResult = { result ->
                isProvisioning.value = false
                when (result) {
                    is CommandResult.Success -> {
                        provisioningProgress.value = 1f
                        provisioningStep.value = "Setup complete! Press the power button on your Band."
                        val targetModel = if (bandClass.value == BandClass.CARGO) "Microsoft Band (1st Gen)" else "Microsoft Band 2"
                        log("OOBE Setup successful! $targetModel is fully provisioned.")
                    }
                    is CommandResult.Failure -> {
                        provisioningStep.value = "Failed: ${result.error}"
                        log("OOBE Setup failed: ${result.error}")
                    }
                    else -> {}
                }
            }
        )
    }

    fun completeOobeQuick() {
        val client = bleService?.getBleClient()
        if (client != null && isConnected.value) {
            log("Sending quick OOBE Finalize...")
            client.completeOobe { result ->
                when (result) {
                    is CommandResult.Success -> log("OOBE complete signal acknowledged")
                    is CommandResult.Failure -> log("OOBE complete failed: ${result.error}")
                    else -> {}
                }
            }
        } else {
            log("Cannot complete OOBE: Band not connected")
        }
    }

    fun checkOobeStatus() {
        val client = bleService?.getBleClient()
        if (client != null && isConnected.value) {
            log("Checking OOBE status...")
            client.checkOobeCompleted { completed ->
                when (completed) {
                    true -> log("Band OOBE status: Complete (normal operation)")
                    false -> log("Band OOBE status: Incomplete (needs provisioning)")
                    null -> log("Band OOBE status: Unknown / unable to read")
                }
            }
        } else {
            log("Cannot check OOBE status: Band not connected")
        }
    }

    fun navigateToScreen(screenId: Int) {
        val client = bleService?.getBleClient()
        if (client != null && isConnected.value) {
            log("Navigating to Screen $screenId...")
            client.navigateToScreen(screenId) { result ->
                when (result) {
                    is CommandResult.Success -> log("NavigateToScreen($screenId) success!")
                    is CommandResult.Failure -> log("NavigateToScreen($screenId) failed: ${result.error}")
                    else -> {}
                }
            }
        } else {
            log("Cannot navigate: Band not connected")
        }
    }

    fun enableRetailDemoMode() {
        val client = bleService?.getBleClient()
        if (client != null && isConnected.value) {
            log("Enabling Retail Demo Mode (Band will reboot)...")
            client.enableRetailDemoMode { result ->
                when (result) {
                    is CommandResult.Success -> log("Retail Demo Mode enabled. Band rebooting...")
                    is CommandResult.Failure -> log("Enable Demo Mode failed: ${result.error}")
                    else -> {}
                }
            }
        } else {
            log("Cannot enable demo mode: Band not connected")
        }
    }

    fun disableRetailDemoMode() {
        val client = bleService?.getBleClient()
        if (client != null && isConnected.value) {
            log("Disabling Retail Demo Mode (Band will reboot to normal mode)...")
            client.disableRetailDemoMode { result ->
                when (result) {
                    is CommandResult.Success -> log("Retail Demo Mode disabled. Band rebooting...")
                    is CommandResult.Failure -> log("Disable Demo Mode failed: ${result.error}")
                    else -> {}
                }
            }
        } else {
            log("Cannot disable demo mode: Band not connected")
        }
    }

    fun log(message: String) {
        Log.i("MainActivity", message)
        val timestamp = LocalTime.now().format(timeFormat)
        _logs.update { current ->
            (listOf("[$timestamp] $message") + current).take(200)
        }
    }

    override fun onConnected(deviceAddress: String) {
        _bandClass.value = bleService?.getBleClient()?.bandClass ?: BandClass.UNKNOWN
        _isConnected.value = true
        isScanning.value = false
        isConnecting.value = false
        connectingAddress.value = null
        showDevicePicker.value = false
        connectionError.value = null
        if (currentDeviceAddress.value != deviceAddress) {
            bandSleepSessions.value = emptyList()
            bandWorkouts.value = emptyList()
        }
        selectWellnessDevice(deviceAddress)
        bleService?.latestStepReading?.let(::onStepCountUpdate)
        val name = try { bleService?.getBleClient()?.connectedDevice?.name } catch (_: SecurityException) { null } ?: "Microsoft Band"
        currentDeviceName.value = name
        if (provisioningStep.value.startsWith("Disconnected")) {
            provisioningStep.value = ""
        }
        log("Connected: $deviceAddress ($name)")

        viewModelScope.launch(Dispatchers.IO) {
            val known = db.bandTileDao().getKnownDeviceAddresses()
            val updated = (listOf(deviceAddress) + known).distinct()
            val lastBatt = db.sensorDao().getRecentBattery(1).firstOrNull()
            withContext(Dispatchers.Main) {
                knownDeviceAddresses.value = updated
                if (lastBatt != null && _batteryInfo.value == null) {
                    _batteryInfo.value = BatteryInfo(lastBatt.percent)
                }
            }
        }

        // Once a live Band connection exists, read local DB cache first.
        refreshBandSleepSessions()
        refreshBandWorkouts()
        viewModelScope.launch(Dispatchers.IO) {
            try {
                replayArchivedBandLogs(deviceAddress)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.w("MainActivity", "replayArchivedBandLogs failed: ${e.message}", e)
            }
        }

        // A generation guard prevents an old connection's delayed callbacks from opening
        // streaming on a newer connection. Duplicate tile reads wait for the active refresh.
        isApplyingCustomMeTile.value = false
        val generation = ++connectionInitializationGeneration
        fun currentInitialization(): Boolean = generation == connectionInitializationGeneration &&
                currentDeviceAddress.value == deviceAddress && bleService?.getBleClient()?.isReadyForTileOperations() == true
        // Allow the newly established RFCOMM link 300ms to settle before issuing the first post-connect command.
        viewModelScope.launch {
            delay(300.milliseconds)
            if (!currentInitialization()) return@launch
            // Save the completed sleep summary before unrelated sensor/tile requests can
            // time out and invalidate the command connection. Repeated reads are idempotent.
            fetchBandSleepData {
                if (!currentInitialization()) return@fetchBandSleepData
                viewModelScope.launch {
                    delay(300.milliseconds)
                    if (!currentInitialization()) return@launch
                    refreshTilesFromBand(deviceAddress) {
                    if (!currentInitialization()) return@refreshTilesFromBand
                    // Post-connect tile inventory is complete. Complete initialization immediately to
                    // establish steady-state subscriptions (DailySensors, HeartRate) and keep the
                    // secondary push socket persistently open before one-shot reads (e.g. step snapshot).
                    if (currentInitialization()) {
                        bleService?.completeConnectionInitialization()
                        if (bleService?.isLiveHeartRateEnabled == true) {
                            activeSubscriptions.update { it + BandSensor.HeartRate }
                        }
                    }
                    val client = bleService?.getBleClient()
                    client?.afterQueuedCommands {
                        if (!currentInitialization()) return@afterQueuedCommands
                        refreshBattery {
                            if (!currentInitialization()) return@refreshBattery
                            client.afterQueuedCommands {
                                if (!currentInitialization()) return@afterQueuedCommands
                                fetchBandFitnessStats()
                            }
                        }
                    }
                }
            }
        }
    }
}

    override fun onDisconnected() {
        quickSampleJob?.cancel()
        quickSampleStatus.value = null
        barometerReading.value = null
        skinTempReading.value = null
        gsrReading.value = null
        uvReading.value = null
        connectionInitializationGeneration++
        _isConnected.value = false
        activeSubscriptions.value = emptySet()
        isConnecting.value = false
        connectingAddress.value = null
        _deviceInfo.value = null
        isApplyingCustomMeTile.value = false
        customMeTileStatus.value = ""
        _batteryInfo.value = null
        if (isProvisioning.value) {
            provisioningStep.value = "Disconnected during setup. Tap Connect, then tap Finalize Only to complete."
            isProvisioning.value = false
        } else {
            provisioningStep.value = ""
            provisioningProgress.value = 0f
        }
        log("Disconnected")
    }

    override fun onConnectionFailed(reason: String) {
        isScanning.value = false
        isConnecting.value = false
        connectingAddress.value = null
        connectionError.value = reason
        log("Connection failed: $reason")
    }

    override fun onScanStarted() {
        isScanning.value = true
        log("Scan: Looking for Microsoft Band...")
    }

    override fun onScanStopped() {
        isScanning.value = false
        log("Scan: Scanning stopped")
    }

    override fun onDeviceDiscovered(device: DiscoveredBand) {
        discoveredDevices.update { list ->
            val existingIndex = list.indexOfFirst { it.address == device.address }
            if (existingIndex >= 0) {
                list.toMutableList().apply { set(existingIndex, device) }
            } else {
                list + device
            }
        }
        log("Scan: Discovered ${device.name} (${device.address}) [${device.rssi} dBm]")
    }

    override fun onDeviceInfo(info: DeviceInfo) {
        _deviceInfo.value = info
        _bandClass.value = info.bandClass
        log("Device Info: FW ${info.firmwareVersion}, HW ${info.hardwareVersion}, Class=${info.bandClass.displayName} (${info.bandClass.generationName})")
    }

    override fun onBatteryInfo(info: BatteryInfo) {
        _batteryInfo.value = info
        log("Battery: ${info.percent}%")
        viewModelScope.launch(Dispatchers.IO) {
            try {
                db.sensorDao().insertBattery(
                    BatteryRecord(timestamp = System.currentTimeMillis(), percent = info.percent)
                )
                checkDbRefreshThrottled()
            } catch (e: Exception) {
                Log.w("BandViewModel", "DB insert battery failed: ${e.message}")
            }
        }
    }

    override fun onHeartRateUpdate(reading: HeartRateReading) {
        hrReading.value = reading
        val sourceAddress = selectedConnectedBandAddress() ?: return
        if (reading.bpm > 0) {
            viewModelScope.launch(Dispatchers.IO) {
                try {
                    db.sensorDao().insertHeartRate(
                        HeartRateRecord(
                            timestamp = System.currentTimeMillis(),
                            bpm = reading.bpm,
                            quality = reading.quality, deviceKey = loggerArchive.deviceKeyFor(sourceAddress)
                        )
                    )
                    checkDbRefreshThrottled()
                } catch (e: Exception) {
                    Log.w("BandViewModel", "DB insert HR failed: ${e.message}")
                }
            }
        }
    }

    override fun onAccelerometerUpdate(reading: AccelReading) {
        accelReading.value = reading
        val now = System.currentTimeMillis()
        if (now - lastAccelDbTime >= 500L) { // throttle to ~2 Hz
            lastAccelDbTime = now
            viewModelScope.launch(Dispatchers.IO) {
                try {
                    db.sensorDao().insertAccel(
                        AccelRecord(
                            timestamp = now,
                            x = reading.x,
                            y = reading.y,
                            z = reading.z
                        )
                    )
                    checkDbRefreshThrottled()
                } catch (e: Exception) {
                    Log.w("BandViewModel", "DB insert accel failed: ${e.message}")
                }
            }
        }
    }

    override fun onGyroscopeUpdate(reading: GyroReading) {
        gyroReading.value = reading
        val now = System.currentTimeMillis()
        if (now - lastGyroDbTime >= 500L) { // throttle to ~2 Hz
            lastGyroDbTime = now
            viewModelScope.launch(Dispatchers.IO) {
                try {
                    db.sensorDao().insertGyro(
                        GyroRecord(
                            timestamp = now,
                            x = reading.x,
                            y = reading.y,
                            z = reading.z
                        )
                    )
                    checkDbRefreshThrottled()
                } catch (e: Exception) {
                    Log.w("BandViewModel", "DB insert gyro failed: ${e.message}")
                }
            }
        }
    }

    override fun onStepCountUpdate(reading: StepReading) {
        val address = selectedConnectedBandAddress() ?: return
        val now = System.currentTimeMillis()
        val start = localDayStart(now)
        if (reading.timestamp !in start..now) return
        val previous = stepReading.value
        if (previous != null && reading.timestamp < previous.timestamp) return
        stepReading.value = reading
        if (previous == null || previous.steps != reading.steps || previous.totalSteps != reading.totalSteps ||
            previous.timestamp < start
        ) {
            viewModelScope.launch(Dispatchers.IO) {
                try {
                    db.sensorDao().insertStep(
                        StepRecord(timestamp = reading.timestamp, totalSteps = reading.steps,
                            deviceKey = loggerArchive.deviceKeyFor(address), lifetimeSteps = reading.totalSteps)
                    )
                    checkDbRefreshThrottled()
                } catch (e: Exception) {
                    Log.w("BandViewModel", "DB insert step failed: ${e.message}")
                }
            }
        }
    }

    override fun onSkinTempUpdate(reading: SkinTempReading) {
        skinTempReading.value = reading
        val now = System.currentTimeMillis()
        viewModelScope.launch(Dispatchers.IO) {
            try {
                db.sensorDao().insertSkinTemp(
                    SkinTempRecord(timestamp = now, tempCelsius = reading.tempCelsius)
                )
                checkDbRefreshThrottled()
            } catch (e: Exception) {
                Log.w("BandViewModel", "DB insert skin temp failed: ${e.message}")
            }
        }
    }

    override fun onGsrUpdate(reading: GsrReading) {
        gsrReading.value = reading
    }

    override fun onUVUpdate(reading: UVReading) {
        uvReading.value = reading
    }

    override fun onAmbientLightUpdate(reading: AmbientLightReading) {
        ambientLightReading.value = reading
    }

    override fun onRRIntervalUpdate(reading: RRIntervalReading) {
        rrIntervalReading.value = reading
    }

    override fun onBarometerUpdate(reading: BarometerReading) {
        barometerReading.value = reading
    }

    override fun onElevationUpdate(reading: ElevationReading) {
        if (selectedConnectedBandAddress() != null) elevationReading.value = reading
    }

    override fun onDistanceUpdate(reading: DistanceReading) {
        if (selectedConnectedBandAddress() != null) distanceReading.value = reading
    }
    override fun onCaloriesUpdate(reading: CaloriesReading) {
        if (selectedConnectedBandAddress() != null) caloriesReading.value = reading
    }

    override fun onDeviceContactUpdate(wearing: Boolean) {
        contactState.value = wearing
    }

    override fun onDeviceContactReadingUpdate(reading: DeviceContactReading) {
        contactReading.value = reading
        contactState.value = reading.isWorn
    }

    override fun onCallDismissed() {
        log("Wrist Action: Call Ignored / Dismissed by user on Band screen!")
    }

    override fun onVoiceRecordingStarted() {
        log("Wrist Mic: Voice recording started on Band microphone...")
    }

    override fun onVoiceRecordingCompleted(audioBytes: ByteArray) {
        log("Wrist Mic: Voice recording completed (${audioBytes.size} bytes). Querying AI Assistant...")
    }

    override fun onVoiceRecordingCancelled() {
        log("Wrist Mic: Voice recording cancelled")
    }

    override fun onTileEvent(event: BandTileInstaller.BandTileEvent) {
        val actionDesc = when (event.eventType) {
            BandTileInstaller.TileEventType.Opened -> "Opened"
            BandTileInstaller.TileEventType.ButtonPressed -> "Button Pressed (ID=${event.elementId})"
            BandTileInstaller.TileEventType.Closed -> "Closed"
        }
        log("Wrist Tile Event: $actionDesc on '${event.tileName}'")
        tileOperationStatus.value = "Wrist Event: '${event.tileName}' $actionDesc"
    }

    override fun onCommandResult(commandName: String, result: CommandResult) {
        val status = when (result) {
            is CommandResult.Success -> "Success"
            is CommandResult.Failure -> "Failed: ${result.error}"
            is CommandResult.RawBytes -> "Raw: ${result.data.toHexString()}"
        }
        log("CMD $commandName: $status")
    }

    override fun onUnknownCharacteristic(uuid: UUID, data: ByteArray) {
        log("UNK $uuid: ${data.toHexString()}")
    }

    override fun onError(message: String) {
        log("ERROR: $message")
    }
}

// ─── MAIN ACTIVITY ─────────────────────────────────────────────────────────

class MainActivity : ComponentActivity() {

    private val viewModel: BandViewModel by viewModels()
    private var serviceBound = false

    private val serviceConnection = object : ServiceConnection {
        override fun onServiceConnected(name: ComponentName?, service: IBinder?) {
            val binder = service as? BandBleService.LocalBinder
            viewModel.setService(binder?.getService())
            serviceBound = true
            viewModel.log("BLE service bound")
        }

        override fun onServiceDisconnected(name: ComponentName?) {
            viewModel.setService(null)
            serviceBound = false
            viewModel.log("BLE service unbound")
        }
    }

    private fun hasRequiredBluetoothPermissions(): Boolean {
        val locationGranted = ContextCompat.checkSelfPermission(
            this, Manifest.permission.ACCESS_FINE_LOCATION
        ) == PackageManager.PERMISSION_GRANTED
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            ContextCompat.checkSelfPermission(this, Manifest.permission.BLUETOOTH_SCAN) == PackageManager.PERMISSION_GRANTED &&
                ContextCompat.checkSelfPermission(this, Manifest.permission.BLUETOOTH_CONNECT) == PackageManager.PERMISSION_GRANTED &&
                locationGranted
        } else {
            locationGranted
        }
    }

    // Permission launcher used ONLY from the Connect button flow
    private val connectPermissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) { _ ->
        if (hasRequiredBluetoothPermissions()) {
            viewModel.log("Bluetooth permissions granted")
            // Now that we have permissions, ensure the service is started and bound
            ensureServiceStarted()
            // Continue device discovery flow
            startDeviceDiscovery()
        } else {
            viewModel.log("Required Bluetooth permissions were not granted. Please grant them in Settings.")
            viewModel.connectionError.value = "Bluetooth permissions are required to scan for and connect to your Band. Please grant them and try again."
        }
    }

    // Separate launcher for the initial onCreate permission request (does NOT auto-connect)
    private val initialPermissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) { _ ->
        if (hasRequiredBluetoothPermissions()) {
            viewModel.log("Initial Bluetooth permissions granted")
            // Start the service now that we have permissions
            ensureServiceStarted()
        } else {
            viewModel.log("Initial permissions not fully granted — will re-request on Connect")
        }
    }

    private val enableBtLauncher = registerForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) { result ->
        if (result.resultCode == RESULT_OK) {
            viewModel.log("Bluetooth enabled by user")
            startDeviceDiscovery()
        } else {
            viewModel.log("Bluetooth was not enabled")
            viewModel.connectionError.value = "Bluetooth must be turned on to connect to your Band."
        }
    }

    /**
     * Ensures the foreground service is started and bound.
     * Safe to call multiple times — no-ops if already bound.
     */
    private fun ensureServiceStarted() {
        if (serviceBound) return

        // Check that we have the necessary permissions before starting
        val hasConnectPermission = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            ContextCompat.checkSelfPermission(this, Manifest.permission.BLUETOOTH_CONNECT) ==
                    PackageManager.PERMISSION_GRANTED
        } else {
            true
        }

        if (!hasConnectPermission) {
            viewModel.log("Deferring service start until BLUETOOTH_CONNECT is granted")
            return
        }

        try {
            Intent(this, BandBleService::class.java).also { intent ->
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                    startForegroundService(intent)
                } else {
                    startService(intent)
                }
                bindService(intent, serviceConnection, Context.BIND_AUTO_CREATE)
            }
            viewModel.log("BLE service starting...")
        } catch (e: Exception) {
            viewModel.log("Failed to start BLE service: ${e.message}")
        }
    }

    /**
     * Main entry point when user taps "Connect".
     * Checks permissions → checks BT enabled → opens device picker.
     */
    private fun startDeviceDiscovery() {
        val bluetoothManager = getSystemService(Context.BLUETOOTH_SERVICE) as? BluetoothManager
        val adapter = bluetoothManager?.adapter
        if (adapter == null) {
            viewModel.log("Bluetooth is not supported on this device")
            viewModel.connectionError.value = "This device does not support Bluetooth."
            return
        }

        // Step 1: Check permissions
        val permissions = mutableListOf<String>()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            permissions.add(Manifest.permission.BLUETOOTH_SCAN)
            permissions.add(Manifest.permission.BLUETOOTH_CONNECT)
        }
        // Location is needed for both classic BT discovery AND BLE scanning
        permissions.add(Manifest.permission.ACCESS_FINE_LOCATION)

        val needed = permissions.filter {
            ContextCompat.checkSelfPermission(this, it) != PackageManager.PERMISSION_GRANTED
        }

        if (needed.isNotEmpty()) {
            viewModel.log("Requesting Bluetooth permissions: ${needed.joinToString()}")
            connectPermissionLauncher.launch(needed.toTypedArray())
            return
        }

        // Step 2: Check Bluetooth is enabled
        if (!adapter.isEnabled) {
            viewModel.log("Bluetooth is off — prompting user to enable")
            try {
                enableBtLauncher.launch(Intent(BluetoothAdapter.ACTION_REQUEST_ENABLE))
            } catch (e: Exception) {
                viewModel.log("Cannot prompt to enable Bluetooth: ${e.message}")
                viewModel.connectionError.value = "Please enable Bluetooth in your device settings."
            }
            return
        }

        // Step 3: Ensure service is started
        if (!serviceBound) {
            viewModel.log("Service not yet bound — starting service and retrying...")
            ensureServiceStarted()
            // Retry after a short delay to allow service binding
            android.os.Handler(mainLooper).postDelayed({
                if (serviceBound) {
                    viewModel.log("Service bound, opening device picker")
                    viewModel.openDevicePicker()
                } else {
                    viewModel.log("Service still not ready. Please try again in a moment.")
                    viewModel.connectionError.value = "BLE service is still initializing. Please tap Connect again."
                }
            }, 1000)
            return
        }

        // Step 4: All checks passed — open the device picker
        viewModel.log("All checks passed — opening device picker")
        viewModel.openDevicePicker()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        BandTileInstaller.init(applicationContext)

        // Check if we already have permissions
        val initialNeeded = mutableListOf<String>()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            if (ContextCompat.checkSelfPermission(this, Manifest.permission.BLUETOOTH_SCAN) != PackageManager.PERMISSION_GRANTED) {
                initialNeeded.add(Manifest.permission.BLUETOOTH_SCAN)
            }
            if (ContextCompat.checkSelfPermission(this, Manifest.permission.BLUETOOTH_CONNECT) != PackageManager.PERMISSION_GRANTED) {
                initialNeeded.add(Manifest.permission.BLUETOOTH_CONNECT)
            }
        }
        // Location is needed on all versions for classic BT discovery
        if (ContextCompat.checkSelfPermission(this, Manifest.permission.ACCESS_FINE_LOCATION) != PackageManager.PERMISSION_GRANTED) {
            initialNeeded.add(Manifest.permission.ACCESS_FINE_LOCATION)
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            if (ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) {
                initialNeeded.add(Manifest.permission.POST_NOTIFICATIONS)
            }
        }

        if (initialNeeded.isNotEmpty() && viewModel.userSettings.value.hasCompletedSetup) {
            // Request permissions using the initial launcher (does NOT auto-trigger discovery)
            initialPermissionLauncher.launch(initialNeeded.toTypedArray())
        } else if (initialNeeded.isEmpty()) {
            // Permissions already granted — start the service immediately
            ensureServiceStarted()
        }

        setContent {
            ReBandTheme {
                val userSettings by viewModel.userSettings.collectAsState()
                var showFirstTimeSetup by rememberSaveable { mutableStateOf(false) }

                if (!userSettings.hasCompletedSetup || showFirstTimeSetup) {
                    FirstTimeSetupScreen(
                        viewModel = viewModel,
                        onEnsureBleServiceReady = { ensureServiceStarted() },
                        onFinish = { showFirstTimeSetup = false }
                    )
                } else {
                    MainScreen(
                        viewModel = viewModel,
                        onConnectClick = { startDeviceDiscovery() },
                        onOpenFirstTimeSetup = { showFirstTimeSetup = true }
                    )
                }
            }
        }
    }

    override fun onStart() {
        super.onStart()
        viewModel.setAppForeground(true)
    }

    override fun onStop() {
        viewModel.setAppForeground(false)
        super.onStop()
    }

    override fun onDestroy() {
        super.onDestroy()
        viewModel.setAppForeground(false)
        if (serviceBound) {
            try {
                viewModel.setService(null)
                unbindService(serviceConnection)
            } catch (e: Exception) {
                // Already unbound
            }
            serviceBound = false
        }
    }
}

// ─── COMPOSE UI ────────────────────────────────────────────────────────────

@OptIn(ExperimentalMaterial3Api::class, androidx.compose.ui.ExperimentalComposeUiApi::class)
@Composable
fun MainScreen(
    viewModel: BandViewModel,
    onConnectClick: () -> Unit,
    onOpenFirstTimeSetup: () -> Unit = {}
) {
    var selectedTab by rememberSaveable { mutableIntStateOf(0) }
    val isConnected by viewModel.isConnected.collectAsState()
    val isConnecting by viewModel.isConnecting.collectAsState()
    val batteryInfo by viewModel.batteryInfo.collectAsState()
    val showDevicePicker by viewModel.showDevicePicker.collectAsState()

    var showBandInfoDialog by remember { mutableStateOf(false) }
    var showSettingsDialog by remember { mutableStateOf(false) }
    var showDiagnosticsDialog by remember { mutableStateOf(false) }
    var showOobeDialog by remember { mutableStateOf(false) }
    var showHelpDialog by remember { mutableStateOf(false) }
    var showAboutPage by rememberSaveable { mutableStateOf(false) }
    var showMenu by remember { mutableStateOf(false) }

    androidx.activity.compose.BackHandler(enabled = selectedTab != 0 && !showAboutPage) {
        selectedTab = 0
    }

    // Modal Dialogs
    if (showDevicePicker) {
        DevicePickerDialog(
            viewModel = viewModel,
            onDismiss = { viewModel.closeDevicePicker() }
        )
    }

    if (showBandInfoDialog) {
        BandInformationDialog(
            viewModel = viewModel,
            onDismiss = { showBandInfoDialog = false },
            onOpenOobe = {
                showBandInfoDialog = false
                showOobeDialog = true
            },
            onOpenConnectSheet = {
                showBandInfoDialog = false
                onConnectClick()
            }
        )
    }

    if (showSettingsDialog) {
        SettingsDialog(
            viewModel = viewModel,
            onDismiss = { showSettingsDialog = false },
            onOpenDiagnostics = {
                showSettingsDialog = false
                showDiagnosticsDialog = true
            },
            onOpenFirstTimeSetup = {
                showSettingsDialog = false
                onOpenFirstTimeSetup()
            }
        )
        return
    }

    if (showDiagnosticsDialog) {
        DiagnosticsDialog(
            viewModel = viewModel,
            onDismiss = { showDiagnosticsDialog = false }
        )
    }

    if (showOobeDialog) {
        OobeSetupDialog(
            viewModel = viewModel,
            onDismiss = { showOobeDialog = false }
        )
    }

    if (showHelpDialog) {
        BandHelpDialog(onDismiss = { showHelpDialog = false })
    }

    if (showAboutPage) {
        AboutScreen(onBack = { showAboutPage = false })
        return
    }

    val tabTitles = listOf("Summary", "Sleep", "Fitness", "Health", "Appearance")
    val backdrop = rememberFluentHaze()
    val foreground = rememberFluentHaze()
    // Haze 0.7.3 does not invalidate removal of one area when another remains.
    // Keep transient flyouts separate from the persistent navigation blur so
    // dismissing the last flyout clears its render layer immediately.
    val menuBackdrop = rememberFluentHaze()
    val inputModeManager = LocalInputModeManager.current
    val menuFocus = remember { FocusRequester() }
    val menuButtonFocus = remember { FocusRequester() }
    val layoutDirection = LocalLayoutDirection.current
    var menuWasOpened by remember { mutableStateOf(false) }
    LaunchedEffect(showMenu) {
        if (showMenu) {
            menuWasOpened = true
            inputModeManager.requestInputMode(InputMode.Keyboard)
            withFrameNanos { }
            menuFocus.requestFocus()
        } else if (menuWasOpened && !showSettingsDialog && !showBandInfoDialog && !showHelpDialog && !showAboutPage && !showDevicePicker) {
            menuButtonFocus.requestFocus()
        }
    }
    BackHandler(showMenu) { showMenu = false }
    CompositionLocalProvider(LocalCardBackdrop provides backdrop, LocalContentColor provides EnvoyTextPrimary) {
        Box(Modifier.fillMaxSize()) {
            FluentBackdrop(Modifier.fillMaxSize().fluentHazeBackdrop(backdrop))
            Scaffold(
                modifier = Modifier.focusProperties { canFocus = !showMenu }.then(if (showMenu) Modifier.clearAndSetSemantics { } else Modifier),
                containerColor = Color.Transparent,
                contentColor = EnvoyTextPrimary,
                topBar = {
                    TopAppBar(
                        title = { Text(tabTitles[selectedTab], style = MaterialTheme.typography.titleLarge) },
                        colors = TopAppBarDefaults.topAppBarColors(containerColor = EnvoyBackground),
                        actions = {
                            TextButton(onClick = { if (isConnected) showBandInfoDialog = true else onConnectClick() }) {
                                Box(
                                    modifier = Modifier
                                        .size(6.dp)
                                        .background(
                                            when {
                                                isConnected -> EnvoyConnected
                                                isConnecting -> EnvoyWarning
                                                else -> EnvoyTextMuted
                                            },
                                            CircleShape
                                        )
                                )
                                Spacer(Modifier.width(8.dp))
                                Column {
                                    Text(if (isConnecting) "Connecting…" else if (isConnected) "Band connected" else "Connect Band",
                                        style = MaterialTheme.typography.labelSmall, color = EnvoyTextPrimary)
                                    if (isConnected) Text(batteryInfo?.percent?.let { "$it% battery" } ?: "Battery unavailable",
                                        style = MaterialTheme.typography.labelSmall, color = EnvoyTextMuted)
                                }
                            }
                            IconButton(modifier = Modifier.focusRequester(menuButtonFocus), onClick = { showMenu = !showMenu }) {
                                Icon(FluentIcons.MoreVert, "Menu", tint = EnvoyTextSecondary)
                            }
                        }
                    )
                },
                bottomBar = {
                    Column(Modifier.fillMaxWidth().background(FluentMicaBackground)) {
                        HorizontalDivider(thickness = 1.dp, color = FluentStrokeCard)
                        Row(
                            Modifier.fillMaxWidth()
                                .navigationBarsPadding().heightIn(min = 64.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            val regular = listOf(FluentIcons.Home, FluentIcons.Bedtime, FluentIcons.DirectionsRun, FluentIcons.Favorite, FluentIcons.Palette)
                            val filled = listOf(FluentIcons.HomeFilled, FluentIcons.BedtimeFilled, FluentIcons.DirectionsRunFilled, FluentIcons.FavoriteFilled, FluentIcons.Palette)
                            tabTitles.forEachIndexed { index, title ->
                                val selected = selectedTab == index
                                val color = if (selected) EnvoyTextPrimary else EnvoyTextMuted
                                Column(
                                    Modifier.weight(1f).selectable(selected, role = Role.Tab, onClick = { selectedTab = index })
                                        .padding(vertical = 8.dp),
                                    horizontalAlignment = Alignment.CenterHorizontally,
                                    verticalArrangement = Arrangement.spacedBy(4.dp)
                                ) {
                                    Icon(if (selected) filled[index] else regular[index], null, tint = if (selected) EnvoyPrimaryLight else EnvoyTextMuted, modifier = Modifier.size(20.dp))
                                    Text(title, color = color, style = MaterialTheme.typography.labelSmall, maxLines = 1)
                                }
                            }
                        }
                    }
                }
            ) { insets ->
                // Scrolling content continues underneath the glass navigation bar.
                Box(Modifier.fillMaxSize().fluentHazeContent(menuBackdrop).fluentHazeContent(foreground)
                    .padding(top = insets.calculateTopPadding(), start = insets.calculateStartPadding(layoutDirection), end = insets.calculateEndPadding(layoutDirection))) {
                    when (selectedTab) {
                        0 -> SummaryTab(viewModel, { selectedTab = it }, { showBandInfoDialog = true })
                        1 -> SleepTab(viewModel)
                        2 -> FitnessTab(viewModel)
                        3 -> HealthTab(viewModel)
                        4 -> AppearanceTab(viewModel)
                    }
                }
            }
            // Keep the flyout in the same coordinate space as its blur source.
            if (showMenu) {
                Box(Modifier.fillMaxSize().clickable(onClickLabel = "Close menu") { showMenu = false })
                Column(
                    Modifier.align(Alignment.TopEnd).statusBarsPadding().padding(top = 54.dp, end = 12.dp)
                        .focusProperties { exit = { FocusRequester.Cancel } }.focusGroup()
                        .onPreviewKeyEvent { event ->
                            if (event.key == Key.Escape && event.type == KeyEventType.KeyUp) {
                                showMenu = false
                                true
                            } else false
                        }
                        .width(224.dp).semantics { paneTitle = "App menu" }.fluentGlass(RoundedCornerShape(10.dp), menuBackdrop, FluentAcrylicFlyout)
                        .padding(vertical = 4.dp)
                ) {
                    DropdownMenuItem(modifier = Modifier.focusRequester(menuFocus), text = { Text("Settings") }, leadingIcon = { Icon(FluentIcons.Settings, null) },
                        onClick = { showMenu = false; showSettingsDialog = true })
                    DropdownMenuItem(text = { Text("Band information") }, leadingIcon = { Icon(FluentIcons.Watch, null) },
                        onClick = { showMenu = false; showBandInfoDialog = true })
                    DropdownMenuItem(text = { Text("Help") }, leadingIcon = { Icon(FluentIcons.HelpOutline, null) },
                        onClick = { showMenu = false; showHelpDialog = true })
                    DropdownMenuItem(text = { Text("About") }, leadingIcon = { Icon(FluentIcons.Info, null) },
                        onClick = { showMenu = false; showAboutPage = true })
                    if (!isConnected) {
                        DropdownMenuItem(text = { Text("Connect Band") }, leadingIcon = { Icon(FluentIcons.Bluetooth, null) },
                            onClick = { showMenu = false; onConnectClick() })
                    }
                }
            }
        }
    }
}


@Composable
fun SensorsTab(viewModel: BandViewModel) {
    val generation by viewModel.bandClass.collectAsState()
    val isConnected by viewModel.isConnected.collectAsState()
    val subs by viewModel.activeSubscriptions.collectAsState()

    LazyColumn(
        contentPadding = PaddingValues(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        item {
            val dbStats by viewModel.dbStats.collectAsState()
            ElevatedCard(
                modifier = Modifier.fillMaxWidth(),
                colors = CardDefaults.elevatedCardColors(
                    containerColor = MaterialTheme.colorScheme.surfaceVariant
                )
            ) {
                Column(modifier = Modifier.padding(16.dp)) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            "💾 SQLite Sensor Persistence",
                            style = MaterialTheme.typography.titleMedium
                        )
                        FilledTonalButton(
                            onClick = { viewModel.refreshDbStats() },
                            contentPadding = PaddingValues(horizontal = 12.dp, vertical = 4.dp)
                        ) {
                            Text("Refresh")
                        }
                    }
                    Spacer(modifier = Modifier.height(6.dp))
                    Text(
                        "Total Persisted Samples: ${dbStats.totalCount}",
                        style = MaterialTheme.typography.bodyLarge,
                        color = MaterialTheme.colorScheme.primary
                    )
                    Spacer(modifier = Modifier.height(4.dp))
                    Text(
                        "HR: ${dbStats.hrCount}  •  Accel: ${dbStats.accelCount}  •  Gyro: ${dbStats.gyroCount}  •  Steps: ${dbStats.stepCount}  •  Temp: ${dbStats.skinTempCount}  •  Batt: ${dbStats.batteryCount}",
                        style = MaterialTheme.typography.bodySmall,
                        fontFamily = FontFamily.Monospace,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    Spacer(modifier = Modifier.height(8.dp))
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.End
                    ) {
                        OutlinedButton(
                            onClick = { viewModel.clearDatabase() },
                            colors = ButtonDefaults.outlinedButtonColors(
                                contentColor = MaterialTheme.colorScheme.error
                            )
                        ) {
                            Text("Clear SQLite Data")
                        }
                    }
                }
            }
        }

        if (!isConnected) {
            item {
                Card(
                    modifier = Modifier.fillMaxWidth(),
                    colors = CardDefaults.cardColors(
                        containerColor = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.5f)
                    )
                ) {
                    Box(modifier = Modifier.fillMaxWidth().padding(16.dp), contentAlignment = Alignment.Center) {
                        Text(
                            "Band is disconnected. Historical database is available above. Connect to stream live sensors.",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
            }
        }

        item {
            val hr by viewModel.hrReading.collectAsState()
            SensorCard(
                name = "Heart Rate",
                value = hr?.let { "${it.bpm} bpm (q: ${it.quality})" } ?: "--",
                isSubscribed = subs.contains(BandSensor.HeartRate),
                onToggle = { viewModel.toggleSubscription(BandSensor.HeartRate, it) }
            )
        }
        item {
            val rr by viewModel.rrIntervalReading.collectAsState()
            SensorCard(
                name = "R-R Interval (HRV)",
                value = rr?.let { "${"%.1f".format(it.intervalMs)} ms (${it.totalSamples} beats)" } ?: "--",
                isSubscribed = subs.contains(BandSensor.RRInterval),
                onToggle = { viewModel.toggleSubscription(BandSensor.RRInterval, it) }
            )
        }
        item {
            val accel by viewModel.accelReading.collectAsState()
            SensorCard(
                name = "Accelerometer (32ms)",
                value = accel?.let { "X: ${"%.2f".format(it.x)}  Y: ${"%.2f".format(it.y)}  Z: ${"%.2f".format(it.z)}" } ?: "--",
                isSubscribed = subs.contains(BandSensor.Accelerometer32MS),
                onToggle = { viewModel.toggleSubscription(BandSensor.Accelerometer32MS, it) }
            )
        }
        item {
            val gyro by viewModel.gyroReading.collectAsState()
            SensorCard(
                name = "Gyroscope",
                value = gyro?.let { "X: ${"%.2f".format(it.x)}  Y: ${"%.2f".format(it.y)}  Z: ${"%.2f".format(it.z)}" } ?: "--",
                isSubscribed = subs.contains(BandSensor.AccelerometerGyroscope32MS),
                onToggle = { viewModel.toggleSubscription(BandSensor.AccelerometerGyroscope32MS, it) }
            )
        }
        item {
            val temp by viewModel.skinTempReading.collectAsState()
            SensorCard(
                name = "Skin Temperature",
                value = temp?.let { "${"%.1f".format(it.tempCelsius)} °C" } ?: "--",
                isSubscribed = subs.contains(BandSensor.SkinTemperature),
                onToggle = { viewModel.toggleSubscription(BandSensor.SkinTemperature, it) }
            )
        }
        if (generation.hasBarometer) item {
            val barometer by viewModel.barometerReading.collectAsState()
            SensorCard(
                name = "Barometer & Temperature",
                value = barometer?.let { "${"%.2f".format(it.airPressureHpa)} hPa, ${"%.1f".format(it.temperatureC)} °C (${"%.1f".format(it.temperatureC * 9.0/5.0 + 32.0)} °F)" } ?: "--",
                isSubscribed = subs.contains(BandSensor.Barometer),
                onToggle = { viewModel.toggleSubscription(BandSensor.Barometer, it) }
            )
        }
        item {
            val elev by viewModel.elevationReading.collectAsState()
            SensorCard(
                name = "Elevation Tracker",
                value = elev?.let { "${"%.1f".format(it.totalGainMeters)} m gain (${it.flightsAscended} flights, ${it.elevationRate} cm/s)" } ?: "--",
                isSubscribed = subs.contains(BandSensor.Elevation),
                onToggle = { viewModel.toggleSubscription(BandSensor.Elevation, it) }
            )
        }
        item {
            val gsr by viewModel.gsrReading.collectAsState()
            SensorCard(
                name = "Galvanic Skin Response (GSR)",
                value = gsr?.let { "${it.resistance} kΩ" } ?: "--",
                isSubscribed = subs.contains(BandSensor.Gsr),
                onToggle = { viewModel.toggleSubscription(BandSensor.Gsr, it) }
            )
        }
        item {
            val als by viewModel.ambientLightReading.collectAsState()
            SensorCard(
                name = "Ambient Light (ALS)",
                value = als?.let { "${it.brightness} lux (exposure: ${it.exposureTodaySeconds}s)" } ?: "--",
                isSubscribed = subs.contains(BandSensor.AmbientLight),
                onToggle = { viewModel.toggleSubscription(BandSensor.AmbientLight, it) }
            )
        }
        item {
            val uv by viewModel.uvReading.collectAsState()
            SensorCard(
                name = "UV Index",
                value = uv?.let { "${it.levelName} (${it.indexLevel})" } ?: "--",
                isSubscribed = subs.contains(BandSensor.UV),
                onToggle = { viewModel.toggleSubscription(BandSensor.UV, it) }
            )
        }
        item {
            val steps by viewModel.stepReading.collectAsState()
            SensorCard(
                name = "Pedometer / Steps",
                value = steps?.let { "${it.steps} steps (${it.totalSteps} lifetime)" } ?: "--",
                isSubscribed = subs.contains(BandSensor.Pedometer) || subs.contains(BandSensor.PedometerWithDailyValues),
                onToggle = { viewModel.toggleSubscription(BandSensor.PedometerWithDailyValues, it) }
            )
        }
        item {
            val contact by viewModel.contactReading.collectAsState()
            SensorCard(
                name = "Device Contact (Wear State)",
                value = contact?.let { "${if (it.isWorn) "WORN" else "NOT WORN"} (GSR: ${it.gsrContact.label}, Optical: ${it.opticalContact.label})" } ?: "--",
                isSubscribed = subs.contains(BandSensor.DeviceContact),
                onToggle = { viewModel.toggleSubscription(BandSensor.DeviceContact, it) }
            )
        }
    }
}

@Composable
fun SensorCard(name: String, value: String, isSubscribed: Boolean, onToggle: (Boolean) -> Unit) {
    ElevatedCard(modifier = Modifier.fillMaxWidth()) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(16.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text(name, style = MaterialTheme.typography.titleMedium)
                Spacer(modifier = Modifier.height(4.dp))
                Text(value, style = MaterialTheme.typography.bodyLarge, fontFamily = FontFamily.Monospace)
            }
            Switch(
                checked = isSubscribed,
                onCheckedChange = onToggle
            )
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun CommandsTab(viewModel: BandViewModel) {
    val isConnected by viewModel.isConnected.collectAsState()
    val bandClass by viewModel.bandClass.collectAsState()

    LaunchedEffect(isConnected) {
        if (isConnected) {
            viewModel.refreshInstalledTiles()
        }
    }
    
    if (!isConnected) {
        Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
            Text("Connect device to send commands")
        }
        return
    }

    var showVibrateDialog by remember { mutableStateOf(false) }
    var notifTitle by remember { mutableStateOf("ReBand Test") }
    var notifBody by remember { mutableStateOf("Hello from Android!") }
    var selectedTile by remember { mutableStateOf(BuiltInTile.Messages) }
    var tileDropdownExpanded by remember { mutableStateOf(false) }

    LazyColumn(
        contentPadding = PaddingValues(16.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp)
    ) {
        if (bandClass != BandClass.CARGO) {
            item {
                val isSyncingEphemeris by viewModel.isSyncingEphemeris.collectAsState()
                val gpsEphemerisStatus by viewModel.gpsEphemerisStatus.collectAsState()
                ElevatedCard(modifier = Modifier.fillMaxWidth()) {
                    Column(
                        modifier = Modifier.padding(16.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Text(
                            "GPS & EFlash Dumps (Band 2)",
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.SemiBold
                        )
                        Text(
                            "Dump Band 2 EFlash slots (including GPS ephemeris slot 3) to local storage for inspection.",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                        OutlinedButton(
                            onClick = { viewModel.dumpEFlashSlot3() },
                            enabled = !isSyncingEphemeris,
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Text("Dump EFlash Slot 3 (0x006000 & 0x02C000)")
                        }
                        OutlinedButton(
                            onClick = { viewModel.dumpFullEFlashSlots() },
                            enabled = !isSyncingEphemeris,
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Text("Dump Full EFlash Slots (0x000000..0xB7FFFF)")
                        }
                        if (!gpsEphemerisStatus.isNullOrBlank()) {
                            Text(
                                text = gpsEphemerisStatus!!,
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.primary
                            )
                        }
                    }
                }
            }
        }

        item {
            val isSmokeRunning by viewModel.isSmokeTestRunning.collectAsState()
            val smokeStatus by viewModel.smokeTestStatus.collectAsState()

            ElevatedCard(
                modifier = Modifier.fillMaxWidth(),
                colors = CardDefaults.elevatedCardColors(
                    containerColor = MaterialTheme.colorScheme.primaryContainer
                )
            ) {
                Column(modifier = Modifier.padding(16.dp)) {
                    Text(
                        "🧪 Automated Smoke Test",
                        style = MaterialTheme.typography.titleMedium,
                        color = MaterialTheme.colorScheme.onPrimaryContainer
                    )
                    Spacer(modifier = Modifier.height(4.dp))
                    Text(
                        "Runs scripted regression sequence: Sync Time → Haptic Pulse → HR Subscribe → 5s Data Verification → Unsubscribe → Tile Notification → Confirmation Buzz.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onPrimaryContainer.copy(alpha = 0.8f)
                    )
                    if (smokeStatus.isNotBlank()) {
                        Spacer(modifier = Modifier.height(8.dp))
                        Text(
                            text = smokeStatus,
                            style = MaterialTheme.typography.bodyMedium,
                            fontFamily = FontFamily.Monospace,
                            color = MaterialTheme.colorScheme.onPrimaryContainer
                        )
                    }
                    Spacer(modifier = Modifier.height(12.dp))
                    Button(
                        onClick = { viewModel.runSmokeTest() },
                        enabled = !isSmokeRunning,
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        if (isSmokeRunning) {
                            CircularProgressIndicator(
                                modifier = Modifier.size(18.dp),
                                color = MaterialTheme.colorScheme.onPrimary,
                                strokeWidth = 2.dp
                            )
                            Spacer(modifier = Modifier.width(8.dp))
                            Text("Running Smoke Test...")
                        } else {
                            Text("Run Full Smoke Test")
                        }
                    }
                }
            }
        }

        item {
            ElevatedCard(modifier = Modifier.fillMaxWidth()) {
                Column(modifier = Modifier.padding(16.dp)) {
                    Text("Basic Commands", style = MaterialTheme.typography.titleMedium)
                    Spacer(modifier = Modifier.height(16.dp))
                    
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Button(onClick = { viewModel.syncTime() }, modifier = Modifier.weight(1f)) {
                            Text("Sync Time")
                        }
                        Button(onClick = { showVibrateDialog = true }, modifier = Modifier.weight(1f)) {
                            Text("Vibrate...")
                        }
                        Button(onClick = { viewModel.testTileCommands() }, modifier = Modifier.weight(1f)) {
                            Text("Test Tiles")
                        }
                    }
                }
            }
        }

        item {
            ElevatedCard(modifier = Modifier.fillMaxWidth()) {
                Column(modifier = Modifier.padding(16.dp)) {
                    Text("Send Tile Notification", style = MaterialTheme.typography.titleMedium)
                    Spacer(modifier = Modifier.height(6.dp))
                    Text(
                        "Route notifications to specific Microsoft Band tiles using official GUIDs.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    Spacer(modifier = Modifier.height(12.dp))

                    // Target Tile Dropdown
                    ExposedDropdownMenuBox(
                        expanded = tileDropdownExpanded,
                        onExpandedChange = { tileDropdownExpanded = it },
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        OutlinedTextField(
                            value = selectedTile.displayName,
                            onValueChange = {},
                            readOnly = true,
                            label = { Text("Target Tile") },
                            trailingIcon = { ExposedDropdownMenuDefaults.TrailingIcon(expanded = tileDropdownExpanded) },
                            modifier = Modifier
                                .menuAnchor()
                                .fillMaxWidth()
                        )
                        ExposedDropdownMenu(
                            expanded = tileDropdownExpanded,
                            onDismissRequest = { tileDropdownExpanded = false }
                        ) {
                            BuiltInTile.entries.forEach { tile ->
                                DropdownMenuItem(
                                    text = { Text(tile.displayName) },
                                    onClick = {
                                        selectedTile = tile
                                        tileDropdownExpanded = false
                                    }
                                )
                            }
                        }
                    }

                    Spacer(modifier = Modifier.height(8.dp))

                    OutlinedTextField(
                        value = notifTitle,
                        onValueChange = { if (it.length <= 20) notifTitle = it },
                        label = { Text("Title (max 20 chars)") },
                        modifier = Modifier.fillMaxWidth(),
                        singleLine = true
                    )

                    Spacer(modifier = Modifier.height(8.dp))

                    OutlinedTextField(
                        value = notifBody,
                        onValueChange = { if (it.length <= 160) notifBody = it },
                        label = { Text("Message Body (max 160 chars)") },
                        modifier = Modifier.fillMaxWidth(),
                        maxLines = 3
                    )

                    Spacer(modifier = Modifier.height(16.dp))

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        OutlinedButton(
                            onClick = {
                                viewModel.sendDialog(notifTitle, notifBody, selectedTile.uuid)
                            },
                            modifier = Modifier.weight(1f)
                        ) {
                            Text("Dialog Popup")
                        }
                        Button(
                            onClick = {
                                viewModel.sendNotification(notifTitle, notifBody, selectedTile)
                            },
                            modifier = Modifier.weight(1f)
                        ) {
                            Text("Send to ${selectedTile.displayName}")
                        }
                    }

                    Spacer(modifier = Modifier.height(16.dp))
                    HorizontalDivider()
                    Spacer(modifier = Modifier.height(12.dp))

                    Text("Simulate Phone Calls", style = MaterialTheme.typography.titleSmall)
                    Spacer(modifier = Modifier.height(4.dp))
                    Text(
                        "Test incoming call haptics and caller ID screen with Answer/Ignore buttons on the Band.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    Spacer(modifier = Modifier.height(10.dp))

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Button(
                            onClick = {
                                val caller = notifTitle.ifBlank { "Jane Doe" }
                                viewModel.sendCallNotification(caller, BandCallNotification.CallNotificationType.Incoming)
                            },
                            modifier = Modifier.weight(1f)
                        ) {
                            Text("Incoming Call")
                        }
                        OutlinedButton(
                            onClick = {
                                val caller = notifTitle.ifBlank { "Jane Doe" }
                                viewModel.sendCallNotification(caller, BandCallNotification.CallNotificationType.Missed)
                            },
                            modifier = Modifier.weight(1f)
                        ) {
                            Text("Missed Call")
                        }
                    }
                }
            }
        }

        item {
            val context = LocalContext.current
            val wallpaperBitmap by viewModel.wallpaperBitmap.collectAsState()
            val pendingCropBitmap by viewModel.pendingCropBitmap.collectAsState()
            val showCropDialog by viewModel.showCropDialog.collectAsState()

            val isFlashingWallpaper by viewModel.isFlashingWallpaper.collectAsState()

            val imagePickerLauncher = rememberLauncherForActivityResult(
                contract = ActivityResultContracts.PickVisualMedia()
            ) { uri: Uri? ->
                if (uri != null) {
                    try {
                        val bmp = BandMeTile.loadSafeScaledBitmap(context, uri)
                        viewModel.prepareCrop(bmp)
                    } catch (e: Exception) {
                        viewModel.log("Failed to load image: ${e.message}")
                    }
                }
            }

            val cropBmp = pendingCropBitmap
            if (showCropDialog && cropBmp != null) {
                MeTileCropDialog(
                    sourceBitmap = cropBmp,
                    bandClass = bandClass,
                    onCropApplied = { cropped ->
                        viewModel.applyCrop(cropped)
                    },
                    onDismiss = {
                        viewModel.cancelCrop()
                    }
                )
            }

            val w = bandClass.meTileWidth
            val h = bandClass.meTileHeight
            val screenRatio = if (bandClass == BandClass.CARGO) 310f / 102f else 310f / 128f
            val targetModel = if (bandClass == BandClass.CARGO) "Microsoft Band (1st Gen)" else "Microsoft Band 2"

            ElevatedCard(modifier = Modifier.fillMaxWidth()) {
                Column(modifier = Modifier.padding(16.dp)) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Text("Me-Tile Wallpaper (${w}×${h})", style = MaterialTheme.typography.titleMedium)
                        Surface(
                            color = MaterialTheme.colorScheme.primaryContainer,
                            shape = RoundedCornerShape(4.dp)
                        ) {
                            Text(
                                "BGR565",
                                modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp),
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onPrimaryContainer,
                                fontWeight = FontWeight.Bold
                            )
                        }
                    }
                    Spacer(modifier = Modifier.height(4.dp))
                    Text(
                        "Upload a custom lock screen wallpaper to $targetModel. Tap an image or preset to choose and crop the exact ${w}×${h} screen area.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    Spacer(modifier = Modifier.height(12.dp))

                    val currentBmp = wallpaperBitmap
                    if (currentBmp != null) {
                        // Lockscreen Mockup Preview
                        Box(
                            modifier = Modifier
                                .fillMaxWidth()
                                .aspectRatio(screenRatio)
                                .clip(RoundedCornerShape(if (bandClass == BandClass.CARGO) 4.dp else 8.dp))
                                .border(1.5.dp, MaterialTheme.colorScheme.outline, RoundedCornerShape(if (bandClass == BandClass.CARGO) 4.dp else 8.dp))
                                .background(Color.Black),
                            contentAlignment = Alignment.Center
                        ) {
                            Image(
                                bitmap = currentBmp.asImageBitmap(),
                                contentDescription = "Me-Tile Preview",
                                modifier = Modifier.fillMaxSize(),
                                contentScale = ContentScale.FillBounds
                            )
                            // Simulated Band 2 lockscreen clock overlay
                            Column(
                                modifier = Modifier
                                    .fillMaxSize()
                                    .padding(start = 14.dp, top = 8.dp)
                            ) {
                                Text(
                                    "10:15",
                                    fontSize = 24.sp,
                                    fontWeight = FontWeight.Bold,
                                    color = Color.White,
                                    style = androidx.compose.ui.text.TextStyle(
                                        shadow = androidx.compose.ui.graphics.Shadow(
                                            color = Color.Black.copy(alpha = 0.85f),
                                            offset = Offset(2f, 2f),
                                            blurRadius = 4f
                                        )
                                    )
                                )
                                Text(
                                    "FRI, OCT 2",
                                    fontSize = 11.sp,
                                    fontWeight = FontWeight.Medium,
                                    color = Color.White.copy(alpha = 0.9f),
                                    style = androidx.compose.ui.text.TextStyle(
                                        shadow = androidx.compose.ui.graphics.Shadow(
                                            color = Color.Black.copy(alpha = 0.85f),
                                            offset = Offset(1f, 1f),
                                            blurRadius = 3f
                                        )
                                    )
                                )
                            }
                        }
                        Spacer(modifier = Modifier.height(6.dp))
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            val sizeKb = if (bandClass == BandClass.CARGO) "63.2" else "79.4"
                            Text(
                                "$w × $h px • 16-bit BGR565 ($sizeKb KB)",
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                            Text(
                                "✓ Cropped",
                                style = MaterialTheme.typography.labelSmall,
                                fontWeight = FontWeight.Bold,
                                color = MaterialTheme.colorScheme.primary
                            )
                        }
                        Spacer(modifier = Modifier.height(12.dp))
                    } else {
                        // Empty state placeholder
                        Box(
                            modifier = Modifier
                                .fillMaxWidth()
                                .aspectRatio(screenRatio)
                                .clip(RoundedCornerShape(if (bandClass == BandClass.CARGO) 4.dp else 8.dp))
                                .border(1.dp, MaterialTheme.colorScheme.outlineVariant, RoundedCornerShape(if (bandClass == BandClass.CARGO) 4.dp else 8.dp))
                                .background(Color(0xFF141419)),
                            contentAlignment = Alignment.Center
                        ) {
                            Column(
                                horizontalAlignment = Alignment.CenterHorizontally,
                                verticalArrangement = Arrangement.Center
                            ) {
                                Icon(
                                    Icons.Default.Wallpaper,
                                    contentDescription = null,
                                    tint = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.5f),
                                    modifier = Modifier.size(32.dp)
                                )
                                Spacer(modifier = Modifier.height(4.dp))
                                Text(
                                    "No wallpaper selected",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                        }
                        Spacer(modifier = Modifier.height(6.dp))
                    }

                    // Sample Presets row
                    Text(
                        "Sample Wallpapers (Tap to crop):",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    Spacer(modifier = Modifier.height(4.dp))
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        val ctx = LocalContext.current
                        SuggestionChip(
                            onClick = {
                                viewModel.prepareCrop(BandMeTile.createSampleWallpaper(ctx, 0))
                            },
                            label = { Text("Waves") },
                            modifier = Modifier.weight(1f)
                        )
                        SuggestionChip(
                            onClick = {
                                viewModel.prepareCrop(BandMeTile.createSampleWallpaper(ctx, 1))
                            },
                            label = { Text("City") },
                            modifier = Modifier.weight(1f)
                        )
                        SuggestionChip(
                            onClick = {
                                viewModel.prepareCrop(BandMeTile.createSampleWallpaper(ctx, 2))
                            },
                            label = { Text("Shapes") },
                            modifier = Modifier.weight(1f)
                        )
                        SuggestionChip(
                            onClick = {
                                viewModel.prepareCrop(BandMeTile.createSampleWallpaper(ctx, 3))
                            },
                            label = { Text("Cat") },
                            modifier = Modifier.weight(1f)
                        )
                    }
                    Spacer(modifier = Modifier.height(10.dp))

                    // Image picker & Recrop buttons
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        OutlinedButton(
                            onClick = {
                                imagePickerLauncher.launch(
                                    PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly)
                                )
                            },
                            modifier = Modifier.weight(1f),
                            contentPadding = PaddingValues(horizontal = 8.dp, vertical = 8.dp)
                        ) {
                            Icon(Icons.Default.AddPhotoAlternate, contentDescription = null, modifier = Modifier.size(18.dp))
                            Spacer(modifier = Modifier.width(6.dp))
                            Text(if (wallpaperBitmap != null) "New Photo" else "Pick Photo", maxLines = 1)
                        }

                        if (wallpaperBitmap != null && pendingCropBitmap != null) {
                            OutlinedButton(
                                onClick = { viewModel.reopenCrop() },
                                modifier = Modifier.weight(1f),
                                contentPadding = PaddingValues(horizontal = 8.dp, vertical = 8.dp)
                            ) {
                                Icon(Icons.Default.Crop, contentDescription = null, modifier = Modifier.size(18.dp))
                                Spacer(modifier = Modifier.width(6.dp))
                                Text("Recrop", maxLines = 1)
                            }
                        }
                    }

                    Spacer(modifier = Modifier.height(8.dp))

                    Button(
                        onClick = {
                            wallpaperBitmap?.let { viewModel.setMeTileImage(it) }
                        },
                        enabled = wallpaperBitmap != null && !isFlashingWallpaper,
                        modifier = Modifier.fillMaxWidth(),
                        contentPadding = PaddingValues(vertical = 10.dp)
                    ) {
                        if (isFlashingWallpaper) {
                            CircularProgressIndicator(
                                modifier = Modifier.size(18.dp),
                                color = MaterialTheme.colorScheme.onPrimary,
                                strokeWidth = 2.dp
                            )
                            Spacer(modifier = Modifier.width(8.dp))
                            Text("Flashing to Band...", fontWeight = FontWeight.Bold)
                        } else {
                            Icon(Icons.Default.FlashOn, contentDescription = null, modifier = Modifier.size(20.dp))
                            Spacer(modifier = Modifier.width(8.dp))
                            Text("Flash to Band (${w}×${h})", fontWeight = FontWeight.Bold)
                        }
                    }

                    Spacer(modifier = Modifier.height(6.dp))
                    OutlinedButton(
                        onClick = {
                            viewModel.clearMeTileImage()
                        },
                        enabled = !isFlashingWallpaper,
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Text("Reset to Default Theme")
                    }
                }
            }
        }

        item {
            var callerName by remember { mutableStateOf("Alice Smith") }

            ElevatedCard(modifier = Modifier.fillMaxWidth()) {
                Column(modifier = Modifier.padding(16.dp)) {
                    Text("Phone Call Simulator", style = MaterialTheme.typography.titleMedium)
                    Spacer(modifier = Modifier.height(4.dp))
                    Text(
                        "Send incoming or missed calls via official CargoCall protocol. Incoming calls ring the Band and present interactive Answer/Ignore actions on the wrist.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    Spacer(modifier = Modifier.height(12.dp))

                    OutlinedTextField(
                        value = callerName,
                        onValueChange = { if (it.length <= 20) callerName = it },
                        label = { Text("Caller Name / Number (max 20 chars)") },
                        modifier = Modifier.fillMaxWidth(),
                        singleLine = true
                    )

                    Spacer(modifier = Modifier.height(12.dp))

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Button(
                            onClick = { viewModel.sendIncomingCall(callerName) },
                            modifier = Modifier.weight(1f)
                        ) {
                            Icon(Icons.Default.Call, contentDescription = null, modifier = Modifier.size(18.dp))
                            Spacer(modifier = Modifier.width(6.dp))
                            Text("Incoming Call")
                        }
                        OutlinedButton(
                            onClick = { viewModel.sendMissedCall(callerName) },
                            modifier = Modifier.weight(1f)
                        ) {
                            Text("Missed Call")
                        }
                    }
                }
            }
        }

        item {
            val context = LocalContext.current
            var customTileName by remember { mutableStateOf("Quick Metric") }

            val prefs = remember { context.getSharedPreferences("band2_tile_prefs", Context.MODE_PRIVATE) }
            var starbucksCardNumber by remember {
                mutableStateOf(prefs.getString("starbucks_card_number", "6044 1234 5678 9012") ?: "6044 1234 5678 9012")
            }

            data class LayoutOption(val label: String, val rawId: Int)
            val layoutOptions = remember {
                listOf(
                    LayoutOption("Metric with Icons", R.raw.msband_metrics_with_icons_v2),
                    LayoutOption("Scrolling Text", R.raw.msband_scrolling_text_v2),
                    LayoutOption("Single Metric", R.raw.msband_single_metric_v2),
                    LayoutOption("Weather 1 Envoy", R.raw.weather_1_envoy),
                    LayoutOption("Starbucks Barcode", R.raw.starbucks_card_barcode_layout_envoy)
                )
            }
            var selectedLayoutIndex by remember { mutableIntStateOf(0) }
            var layoutMenuExpanded by remember { mutableStateOf(false) }

            data class IconOption(val label: String, val resId: Int)
            val iconOptions = remember {
                listOf(
                    IconOption("Weather Clear", R.drawable.weatherclearday_envoy),
                    IconOption("Cortana", R.drawable.cortanatile_envoy),
                    IconOption("Mail", R.drawable.mailtile_envoy),
                    IconOption("Stocks / Finance", R.drawable.stockstile_envoy),
                    IconOption("Starbucks", R.drawable.starbuckstile_envoy),
                    IconOption("Twitter", R.drawable.twittertile_envoy)
                )
            }
            var selectedIconIndex by remember { mutableIntStateOf(0) }
            var iconMenuExpanded by remember { mutableStateOf(false) }

            val installedTilesList by viewModel.installedTiles.collectAsState()
            val isLoadingTiles by viewModel.isLoadingTiles.collectAsState()

            val isStarbucks = customTileName.equals("Starbucks", ignoreCase = true)
            val starbucksInstalled = installedTilesList.any {
                it.tileId == BandTileInstaller.STARBUCKS_TILE_ID || it.name.equals("Starbucks", ignoreCase = true)
            }

            ElevatedCard(modifier = Modifier.fillMaxWidth()) {
                Column(modifier = Modifier.padding(16.dp)) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text("Custom Tile Installer", style = MaterialTheme.typography.titleMedium)
                        IconButton(
                            onClick = { viewModel.refreshInstalledTiles() },
                            enabled = !isLoadingTiles
                        ) {
                            if (isLoadingTiles) {
                                CircularProgressIndicator(modifier = Modifier.size(18.dp), strokeWidth = 2.dp)
                            } else {
                                Icon(Icons.Default.Refresh, contentDescription = "Refresh Tiles")
                            }
                        }
                    }
                    Spacer(modifier = Modifier.height(4.dp))
                    Text(
                        "Create and install a brand new tile onto the Band using 88-byte TileData, 4-bit alpha icon RLE compression, and official binary layout blobs.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    Spacer(modifier = Modifier.height(10.dp))

                    // Preset Chips
                    Text("Presets:", style = MaterialTheme.typography.labelMedium)
                    Spacer(modifier = Modifier.height(4.dp))
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        SuggestionChip(
                            onClick = {
                                customTileName = "Starbucks"
                                selectedLayoutIndex = 4 // Starbucks Barcode
                                selectedIconIndex = 4 // Starbucks icon
                            },
                            label = { Text("Starbucks") }
                        )
                        SuggestionChip(
                            onClick = {
                                customTileName = "Quick Metric"
                                selectedLayoutIndex = 0 // Metric with Icons
                                selectedIconIndex = 0 // Weather Clear
                            },
                            label = { Text("Metric") }
                        )
                        SuggestionChip(
                            onClick = {
                                customTileName = "Weather"
                                selectedLayoutIndex = 3 // Weather 1 Envoy
                                selectedIconIndex = 0 // Weather Clear
                            },
                            label = { Text("Weather") }
                        )
                        SuggestionChip(
                            onClick = {
                                customTileName = "Stocks"
                                selectedLayoutIndex = 2 // Single Metric
                                selectedIconIndex = 3 // Stocks / Finance
                            },
                            label = { Text("Stocks") }
                        )
                    }

                    Spacer(modifier = Modifier.height(12.dp))

                    OutlinedTextField(
                        value = customTileName,
                        onValueChange = { if (it.length <= 21) customTileName = it },
                        label = { Text("Tile Name (max 21 chars)") },
                        modifier = Modifier.fillMaxWidth(),
                        singleLine = true
                    )

                    Spacer(modifier = Modifier.height(8.dp))

                    // Layout Dropdown
                    ExposedDropdownMenuBox(
                        expanded = layoutMenuExpanded,
                        onExpandedChange = { layoutMenuExpanded = it },
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        OutlinedTextField(
                            value = layoutOptions[selectedLayoutIndex].label,
                            onValueChange = {},
                            readOnly = true,
                            label = { Text("Page Layout (.lblob)") },
                            trailingIcon = { ExposedDropdownMenuDefaults.TrailingIcon(expanded = layoutMenuExpanded) },
                            modifier = Modifier
                                .menuAnchor()
                                .fillMaxWidth()
                        )
                        ExposedDropdownMenu(
                            expanded = layoutMenuExpanded,
                            onDismissRequest = { layoutMenuExpanded = false }
                        ) {
                            layoutOptions.forEachIndexed { idx, opt ->
                                DropdownMenuItem(
                                    text = { Text(opt.label) },
                                    onClick = {
                                        selectedLayoutIndex = idx
                                        layoutMenuExpanded = false
                                    }
                                )
                            }
                        }
                    }

                    Spacer(modifier = Modifier.height(8.dp))

                    // Icon Dropdown
                    ExposedDropdownMenuBox(
                        expanded = iconMenuExpanded,
                        onExpandedChange = { iconMenuExpanded = it },
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        OutlinedTextField(
                            value = iconOptions[selectedIconIndex].label,
                            onValueChange = {},
                            readOnly = true,
                            label = { Text("Tile Icon (46×46 Envoy)") },
                            trailingIcon = { ExposedDropdownMenuDefaults.TrailingIcon(expanded = iconMenuExpanded) },
                            modifier = Modifier
                                .menuAnchor()
                                .fillMaxWidth()
                        )
                        ExposedDropdownMenu(
                            expanded = iconMenuExpanded,
                            onDismissRequest = { iconMenuExpanded = false }
                        ) {
                            iconOptions.forEachIndexed { idx, opt ->
                                DropdownMenuItem(
                                    text = { Text(opt.label) },
                                    onClick = {
                                        selectedIconIndex = idx
                                        iconMenuExpanded = false
                                    }
                                )
                            }
                        }
                    }

                    // Starbucks Card / Barcode Configuration Section
                    if (isStarbucks) {
                        Spacer(modifier = Modifier.height(14.dp))
                        Card(
                            modifier = Modifier.fillMaxWidth(),
                            colors = CardDefaults.cardColors(
                                containerColor = Color(0xFF006241).copy(alpha = 0.08f)
                            ),
                            border = androidx.compose.foundation.BorderStroke(1.dp, Color(0xFF00704A).copy(alpha = 0.4f))
                        ) {
                            Column(modifier = Modifier.padding(14.dp)) {
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.SpaceBetween
                                ) {
                                    Row(verticalAlignment = Alignment.CenterVertically) {
                                        Text("☕", fontSize = 18.sp)
                                        Spacer(modifier = Modifier.width(6.dp))
                                        Text(
                                            "Starbucks Card / Barcode",
                                            style = MaterialTheme.typography.titleSmall,
                                            fontWeight = FontWeight.Bold,
                                            color = Color(0xFF00704A)
                                        )
                                    }
                                    Surface(
                                        color = Color(0xFF00704A).copy(alpha = 0.18f),
                                        shape = RoundedCornerShape(4.dp)
                                    ) {
                                        Text(
                                            "PDF417",
                                            modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp),
                                            style = MaterialTheme.typography.labelSmall,
                                            color = Color(0xFF00704A),
                                            fontWeight = FontWeight.Bold
                                        )
                                    }
                                }
                                Spacer(modifier = Modifier.height(6.dp))
                                Text(
                                    "Enter your 16-digit Starbucks card or rewards number. It displays a live scannable PDF417 barcode on your Band for easy in-store checkout.",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                                Spacer(modifier = Modifier.height(10.dp))

                                OutlinedTextField(
                                    value = starbucksCardNumber,
                                    onValueChange = { input ->
                                        val digits = input.filter { it.isDigit() }.take(16)
                                        val formatted = digits.chunked(4).joinToString(" ")
                                        starbucksCardNumber = formatted
                                        prefs.edit().putString("starbucks_card_number", formatted).apply()
                                    },
                                    label = { Text("Starbucks Card Number (16 digits)") },
                                    placeholder = { Text("6044 1234 5678 9012") },
                                    modifier = Modifier.fillMaxWidth(),
                                    singleLine = true,
                                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                                    trailingIcon = {
                                        if (starbucksCardNumber.isNotEmpty()) {
                                            IconButton(onClick = {
                                                starbucksCardNumber = ""
                                                prefs.edit().remove("starbucks_card_number").apply()
                                            }) {
                                                Icon(Icons.Default.Clear, contentDescription = "Clear")
                                            }
                                        }
                                    }
                                )

                                Spacer(modifier = Modifier.height(8.dp))
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                                ) {
                                    SuggestionChip(
                                        onClick = {
                                            starbucksCardNumber = "6044 1234 5678 9012"
                                            prefs.edit().putString("starbucks_card_number", starbucksCardNumber).apply()
                                        },
                                        label = { Text("Sample 1") }
                                    )
                                    SuggestionChip(
                                        onClick = {
                                            starbucksCardNumber = "1234 5678 9012 3456"
                                            prefs.edit().putString("starbucks_card_number", starbucksCardNumber).apply()
                                        },
                                        label = { Text("Sample 2") }
                                    )
                                }

                                Spacer(modifier = Modifier.height(10.dp))
                                BandBarcodePreview(cardNumber = starbucksCardNumber)

                                if (starbucksInstalled) {
                                    Spacer(modifier = Modifier.height(12.dp))
                                    Button(
                                        onClick = {
                                            val targetTileId = installedTilesList.find {
                                                it.tileId == BandTileInstaller.STARBUCKS_TILE_ID || it.name.equals("Starbucks", ignoreCase = true)
                                            }?.tileId ?: BandTileInstaller.STARBUCKS_TILE_ID
                                            viewModel.updateStarbucksCard(starbucksCardNumber, targetTileId)
                                        },
                                        modifier = Modifier.fillMaxWidth(),
                                        colors = ButtonDefaults.buttonColors(
                                            containerColor = Color(0xFF00704A)
                                        )
                                    ) {
                                        Icon(Icons.Default.Refresh, contentDescription = null, modifier = Modifier.size(18.dp))
                                        Spacer(modifier = Modifier.width(8.dp))
                                        Text("Update Barcode on Band")
                                    }
                                }
                            }
                        }
                    }

                    Spacer(modifier = Modifier.height(16.dp))

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Button(
                            onClick = {
                                try {
                                    val tileId = if (isStarbucks) {
                                        BandTileInstaller.STARBUCKS_TILE_ID
                                    } else {
                                        UUID.nameUUIDFromBytes(customTileName.toByteArray())
                                    }
                                    val decodeOptions = BitmapFactory.Options().apply { inScaled = false }
                                    val iconBmp = BitmapFactory.decodeResource(context.resources, iconOptions[selectedIconIndex].resId, decodeOptions) ?: run {
                                        viewModel.log("Failed to decode icon resource: ${iconOptions[selectedIconIndex].label}")
                                        return@Button
                                    }
                                    val layoutBlob = BandTileInstaller.readRawLayoutBlob(context, layoutOptions[selectedLayoutIndex].rawId)
                                    viewModel.installCustomTile(
                                        tileId = tileId,
                                        name = customTileName,
                                        iconBitmap = iconBmp,
                                        layoutBlob = layoutBlob,
                                        order = 1,
                                        starbucksCardNumber = if (isStarbucks) starbucksCardNumber else null
                                    )
                                } catch (e: Exception) {
                                    viewModel.log("Failed to start tile installation: ${e.message}")
                                }
                            },
                            modifier = Modifier.weight(1f)
                        ) {
                            Text("Install Tile")
                        }

                        OutlinedButton(
                            onClick = {
                                val tileId = if (isStarbucks) {
                                    BandTileInstaller.STARBUCKS_TILE_ID
                                } else {
                                    UUID.nameUUIDFromBytes(customTileName.toByteArray())
                                }
                                viewModel.removeCustomTile(tileId)
                            },
                            modifier = Modifier.weight(1f),
                            colors = ButtonDefaults.outlinedButtonColors(
                                contentColor = MaterialTheme.colorScheme.error
                            )
                        ) {
                            Text("Remove Tile")
                        }
                    }

                    // Display Installed Custom Tiles list if available
                    val customTilesOnBand = installedTilesList.filter { tile ->
                        !BandTileStripManager.isManagedStockTile(tile.tileId)
                    }
                    if (customTilesOnBand.isNotEmpty()) {
                        Spacer(modifier = Modifier.height(16.dp))
                        HorizontalDivider()
                        Spacer(modifier = Modifier.height(12.dp))
                        Text(
                            "Installed Custom Tiles (${customTilesOnBand.size}):",
                            style = MaterialTheme.typography.titleSmall
                        )
                        Spacer(modifier = Modifier.height(8.dp))
                        customTilesOnBand.forEach { tile ->
                            val isThisStarbucks = tile.tileId == BandTileInstaller.STARBUCKS_TILE_ID || tile.name.equals("Starbucks", ignoreCase = true)
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(vertical = 4.dp),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(
                                        tile.name.ifBlank { "Custom Tile" },
                                        style = MaterialTheme.typography.bodyMedium
                                    )
                                    Text(
                                        "Order: ${tile.order} • ${tile.tileId.toString().take(8)}...",
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant
                                    )
                                }
                                if (isThisStarbucks) {
                                    TextButton(
                                        onClick = { viewModel.updateStarbucksCard(starbucksCardNumber, tile.tileId) },
                                        colors = ButtonDefaults.textButtonColors(
                                            contentColor = Color(0xFF00704A)
                                        )
                                    ) {
                                        Text("Set Barcode")
                                    }
                                }
                                TextButton(
                                    onClick = { viewModel.removeCustomTile(tile.tileId) },
                                    colors = ButtonDefaults.textButtonColors(
                                        contentColor = MaterialTheme.colorScheme.error
                                    )
                                ) {
                                    Text("Remove")
                                }
                            }
                        }
                    }
                }
            }
        }
    }

    if (showVibrateDialog) {
        AlertDialog(
            onDismissRequest = { showVibrateDialog = false },
            title = { Text("Select Vibration Pattern") },
            text = {
                Column {
                    BandVibration.Pattern.entries.forEach { pattern ->
                        TextButton(
                            onClick = {
                                viewModel.playVibration(pattern)
                                showVibrateDialog = false
                            },
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Text(pattern.name)
                        }
                    }
                }
            },
            confirmButton = {
                TextButton(onClick = { showVibrateDialog = false }) {
                    Text("Cancel")
                }
            }
        )
    }
}

@Composable
fun LogsTab(viewModel: BandViewModel) {
    val logs by viewModel.logs.collectAsState()
    val dbStats by viewModel.dbStats.collectAsState()
    val listState = rememberLazyListState()

    // Auto-scroll to top when new logs arrive (since list is reversed chronologically)
    LaunchedEffect(logs.size) {
        if (logs.isNotEmpty()) {
            listState.animateScrollToItem(0)
        }
    }

    Column(modifier = Modifier.fillMaxSize()) {
        Surface(
            color = MaterialTheme.colorScheme.surfaceVariant,
            modifier = Modifier.fillMaxWidth()
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 8.dp),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = "💾 SQLite: ${dbStats.totalCount} rows (HR: ${dbStats.hrCount}, Accel: ${dbStats.accelCount})",
                    style = MaterialTheme.typography.bodySmall,
                    fontFamily = FontFamily.Monospace
                )
                TextButton(
                    onClick = { viewModel.refreshDbStats() },
                    contentPadding = PaddingValues(horizontal = 8.dp, vertical = 2.dp)
                ) {
                    Text("Refresh", style = MaterialTheme.typography.labelSmall)
                }
            }
        }

        LazyColumn(
            state = listState,
            contentPadding = PaddingValues(16.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp),
            modifier = Modifier.weight(1f)
        ) {
            items(logs) { log ->
                Text(
                    text = log,
                    style = MaterialTheme.typography.bodySmall,
                    fontFamily = FontFamily.Monospace,
                    color = if (log.contains("ERROR") || log.contains("failed", ignoreCase = true)) 
                                MaterialTheme.colorScheme.error 
                            else 
                                MaterialTheme.colorScheme.onBackground
                )
            }
        }
    }
}

/**
 * Renders a visual preview simulating the physical Microsoft Band 2 display running
 * the Starbucks Card tile layout (orange back button on left, centered PDF417 barcode,
 * and 16-digit card number in monospace).
 */
@Composable
fun BandBarcodePreview(cardNumber: String, modifier: Modifier = Modifier) {
    val clean = cardNumber.filter { it.isDigit() || it.isLetter() }
    val formatted = if (clean.length == 16) {
        "${clean.substring(0, 4)} ${clean.substring(4, 8)} ${clean.substring(8, 12)} ${clean.substring(12, 16)}"
    } else if (clean.isNotEmpty()) {
        clean.chunked(4).joinToString(" ")
    } else {
        "6044 1234 5678 9012"
    }

    Box(
        modifier = modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(12.dp))
            .background(Color(0xFF0F0F12))
            .border(1.dp, Color(0xFF2E3238), RoundedCornerShape(12.dp))
            .padding(10.dp)
    ) {
        Column(
            modifier = Modifier.fillMaxWidth(),
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            Text(
                "BAND 2 SCREEN PREVIEW",
                style = MaterialTheme.typography.labelSmall,
                color = Color(0xFF888899),
                letterSpacing = 1.2.sp
            )
            Spacer(modifier = Modifier.height(6.dp))

            // Simulated Curved Band 2 Screen (320x128 aspect approx)
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(86.dp)
                    .clip(RoundedCornerShape(8.dp))
                    .background(Color.Black)
                    .border(1.5.dp, Color(0xFF333340), RoundedCornerShape(8.dp))
                    .padding(horizontal = 10.dp, vertical = 7.dp)
            ) {
                Row(
                    modifier = Modifier.fillMaxSize(),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    // Left Orange Back Button (matches physical Band 2 Starbucks layout!)
                    Box(
                        modifier = Modifier
                            .width(26.dp)
                            .fillMaxHeight()
                            .clip(RoundedCornerShape(4.dp))
                            .background(Color(0xFFD35400)),
                        contentAlignment = Alignment.Center
                    ) {
                        Text("‹", color = Color.White, fontSize = 22.sp, fontWeight = FontWeight.Bold)
                    }

                    Spacer(modifier = Modifier.width(10.dp))

                    // Barcode + Number Column
                    Column(
                        modifier = Modifier
                            .weight(1f)
                            .fillMaxHeight(),
                        verticalArrangement = Arrangement.Center,
                        horizontalAlignment = Alignment.CenterHorizontally
                    ) {
                        // Simulated PDF417 Barcode Container (white background with black bar pattern)
                        Box(
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(44.dp)
                                .clip(RoundedCornerShape(2.dp))
                                .background(Color.White)
                                .padding(horizontal = 4.dp, vertical = 2.dp)
                        ) {
                            Canvas(modifier = Modifier.fillMaxSize()) {
                                val w = size.width
                                val h = size.height
                                val bars = 52
                                val step = w / bars
                                for (i in 0 until bars) {
                                    val isBar = ((i * 7 + (clean.hashCode() and 0xFF)) % 3) != 0
                                    if (isBar) {
                                        val barW = step * ((i % 2) + 1) * 0.75f
                                        drawRect(
                                            color = Color.Black,
                                            topLeft = Offset(i * step, 0f),
                                            size = Size(barW, h)
                                        )
                                    }
                                }
                                drawLine(
                                    color = Color.White,
                                    start = Offset(0f, h * 0.33f),
                                    end = Offset(w, h * 0.33f),
                                    strokeWidth = 1.5f
                                )
                                drawLine(
                                    color = Color.White,
                                    start = Offset(0f, h * 0.66f),
                                    end = Offset(w, h * 0.66f),
                                    strokeWidth = 1.5f
                                )
                            }
                        }

                        Spacer(modifier = Modifier.height(3.dp))

                        Text(
                            text = formatted,
                            color = Color(0xFFDDDDDD),
                            fontSize = 11.sp,
                            fontFamily = FontFamily.Monospace,
                            fontWeight = FontWeight.Medium,
                            maxLines = 1
                        )
                    }
                }
            }
        }
    }
}
