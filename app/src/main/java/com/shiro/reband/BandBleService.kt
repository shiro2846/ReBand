package com.shiro.reband

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothManager
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.Binder
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.PowerManager
import android.util.Log
import kotlinx.coroutines.flow.MutableStateFlow
import java.util.UUID

/**
 * Foreground service that owns the [Band2BleClient] BLE lifecycle.
 *
 * [MainActivity] binds to this service via [LocalBinder], sets itself as the
 * UI callback, and delegates connect/disconnect calls here. The service
 * keeps running (with a foreground notification and START_STICKY) so BLE/RFCOMM
 * stays alive even when the activity is backgrounded or killed.
 *
 * It manages persistent auto-reconnect with exponential backoff and dynamic
 * system Bluetooth state / ACL broadcast watching based on Microsoft Health SDK architecture.
 */
class BandBleService : Service() {

    companion object {
        private const val TAG = "BandBleService"
        private const val CHANNEL_ID = "band_ble_channel"
        private const val NOTIFICATION_ID = 1

        private const val PREFS_NAME = "band_ble_service_prefs"
        internal const val PREF_LAST_CONNECTED_ADDRESS = "last_connected_address"
        private const val PREF_AUTO_RECONNECT_ENABLED = "auto_reconnect_enabled"
        const val PREF_PAUSE_HUB_ON_SCREEN_OFF = "pause_hub_on_screen_off"
        const val PREF_HR_CHECKIN_MODE = "hr_check_in_mode"
        const val PREF_BG_POLL_INTERVAL = "bg_sensor_poll_interval"
        const val PREF_DEFAULT_SLEEP_VIEW = "default_sleep_view"

        // Exponential backoff schedule: quick initial recovery, then 5-minute cap overnight
        private val BACKOFF_DELAYS_MS = longArrayOf(2_000L, 5_000L, 10_000L, 30_000L, 60_000L, 180_000L, 300_000L)

        private const val BATTERY_POLL_INTERVAL_FOREGROUND_MS = 60_000L   // 1 minute when app is in focus/opened

        fun getPrefs(context: Context) = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

        @Volatile
        var instance: BandBleService? = null
            private set
    }

    // Binder given to clients (MainActivity)
    inner class LocalBinder : Binder() {
        fun getService(): BandBleService = this@BandBleService
    }

    private val binder = LocalBinder()

    /** The BLE client that does all scanning / GATT / RFCOMM work. */
    private var bleClient: Band2BleClient? = null

    /** Optional UI callback — set by the bound activity, cleared on unbind. */
    private var uiCallback: BandClientCallback? = null
    internal val sleepMonitor = SleepMonitor(this)
    private var connectionGeneration = 0L

    private val sleepSampleExecutor = java.util.concurrent.Executors.newSingleThreadExecutor()
    private val liveTileSyncExecutor = java.util.concurrent.Executors.newSingleThreadExecutor()
    private val sleepArchive by lazy { SleepLogArchive(java.io.File(filesDir, "band_logger_archive")) }
    private val heartRateSubscriptions: HeartRateSubscriptionController by lazy {
        HeartRateSubscriptionController(
            subscribe = {
                bleClient?.subscribeSensor(BandSensor.HeartRate) { confirmed ->
                    if (!confirmed) {
                        heartRateSubscriptions.onSubscriptionStartRejected()
                        if (isHeartRateCheckInActive) {
                            finishHeartRateCheckIn(reason = "rejected", lockedReading = null)
                        }
                        uiCallback?.onHeartRateSubscriptionRejected()
                    }
                }
            },
            unsubscribe = { bleClient?.unsubscribeSensor(BandSensor.HeartRate) }
        )
    }

    val heartRateCheckInModeFlow = MutableStateFlow(HeartRateCheckInMode.OFF)
    val isHeartRateCheckInActiveFlow = MutableStateFlow(false)
    val heartRateCheckInStatusFlow = MutableStateFlow<String?>(null)
    val backgroundPollIntervalFlow = MutableStateFlow(BackgroundPollInterval.EVERY_2_MIN)

    var backgroundPollInterval: BackgroundPollInterval
        get() = BackgroundPollInterval.fromId(prefs.getString(PREF_BG_POLL_INTERVAL, null))
        set(value) {
            prefs.edit().putString(PREF_BG_POLL_INTERVAL, value.id).apply()
            backgroundPollIntervalFlow.value = value
            stopHubStepCheckIn()
            reconcileHubStepCheckIn()
        }

    var heartRateCheckInMode: HeartRateCheckInMode
        get() = HeartRateCheckInMode.fromId(
            id = prefs.getString(PREF_HR_CHECKIN_MODE, null),
            legacySleepCaptureEnabled = prefs.getBoolean("sleep_heart_rate_capture", false)
        )
        set(value) {
            prefs.edit()
                .putString(PREF_HR_CHECKIN_MODE, value.id)
                .putBoolean("sleep_heart_rate_capture", value.recordsSleepHeartRate)
                .apply()
            heartRateCheckInModeFlow.value = value
            if (!value.isPeriodic && isHeartRateCheckInActive) {
                finishHeartRateCheckIn(reason = "mode changed", lockedReading = hrCheckInBestReading)
            }
            heartRateSubscriptions.setSleepEnabled(value.isContinuous)
            syncPowerPolicyToClient()
            reconcileHeartRateCheckIn()
            updateConnectedNotification()
        }

    val sleepHeartRateCaptureEnabled: Boolean
        get() = heartRateCheckInMode.recordsSleepHeartRate

    val isHeartRateRequested: Boolean
        get() = heartRateSubscriptions.isRequested

    val isLiveHeartRateEnabled: Boolean
        get() = heartRateSubscriptions.isLiveStreamRequested

    /** The Band records sleep itself; this optional phone-side capture stores real HR only. */
    fun setSleepHeartRateCaptureEnabled(enabled: Boolean) {
        heartRateCheckInMode = if (enabled) {
            if (heartRateCheckInMode == HeartRateCheckInMode.OFF) HeartRateCheckInMode.EVERY_10_MIN
            else heartRateCheckInMode
        } else {
            HeartRateCheckInMode.OFF
        }
    }

    fun setHealthHeartRateEnabled(enabled: Boolean) {
        heartRateSubscriptions.setHealthEnabled(enabled)
        syncPowerPolicyToClient()
    }

    // ── Periodic worn-only Heart Rate check-in scheduler ─────────────────
    private var isHeartRateCheckInActive: Boolean = false
    private var isHrCheckInScheduled: Boolean = false
    private var isCheckingContactForHr: Boolean = false
    private var hrCheckInLockedCount: Int = 0
    private var hrCheckInBestReading: HeartRateReading? = null
    private var lastHrCheckInAttemptElapsedMs: Long = 0L
    private var latestContactReading: DeviceContactReading? = null
    private var latestContactElapsedMs: Long = 0L
    private var lastBackgroundHrPersistMs: Long = 0L
    private val hrCheckInHandler = Handler(Looper.getMainLooper())
    private val hrCheckInRunnable = Runnable { performHeartRateCheckIn(manual = false) }
    private val hrCheckInTimeoutRunnable = Runnable {
        finishHeartRateCheckIn(reason = "35s timeout", lockedReading = hrCheckInBestReading)
    }

    fun triggerHeartRateCheckInNow() {
        performHeartRateCheckIn(manual = true)
    }

    private fun reconcileHeartRateCheckIn() {
        val client = bleClient
        val mode = heartRateCheckInMode
        val intervalMs = mode.intervalMs
        if (client != null && client.isReadyForOperations() && intervalMs != null) {
            if (!isHrCheckInScheduled && !isHeartRateCheckInActive && !isCheckingContactForHr) {
                val now = android.os.SystemClock.elapsedRealtime()
                val elapsedSinceLast = if (lastHrCheckInAttemptElapsedMs > 0L) now - lastHrCheckInAttemptElapsedMs else Long.MAX_VALUE
                val delayMs = if (elapsedSinceLast >= intervalMs) HR_CHECKIN_INITIAL_DELAY_MS
                else (intervalMs - elapsedSinceLast).coerceAtLeast(HR_CHECKIN_INITIAL_DELAY_MS)
                isHrCheckInScheduled = true
                hrCheckInHandler.postDelayed(hrCheckInRunnable, delayMs)
                Log.i(TAG, "Periodic HR check-in scheduled (${mode.label}, next in ${delayMs / 1000}s)")
            }
        } else {
            stopHeartRateCheckIn(cancelActiveWindow = !isHeartRateCheckInActive || client?.isReadyForOperations() != true)
        }
    }

    private fun scheduleNextHeartRateCheckIn() {
        hrCheckInHandler.removeCallbacks(hrCheckInRunnable)
        isHrCheckInScheduled = false
        val client = bleClient ?: return
        val intervalMs = heartRateCheckInMode.intervalMs ?: return
        if (!client.isReadyForOperations()) return
        isHrCheckInScheduled = true
        hrCheckInHandler.postDelayed(hrCheckInRunnable, intervalMs)
    }

    private fun stopHeartRateCheckIn(cancelActiveWindow: Boolean = true) {
        hrCheckInHandler.removeCallbacks(hrCheckInRunnable)
        hrCheckInHandler.removeCallbacks(hrCheckInTimeoutRunnable)
        isHrCheckInScheduled = false
        isCheckingContactForHr = false
        if (cancelActiveWindow && isHeartRateCheckInActive) {
            isHeartRateCheckInActive = false
            isHeartRateCheckInActiveFlow.value = false
            hrCheckInLockedCount = 0
            hrCheckInBestReading = null
            heartRateSubscriptions.setCheckInActive(false)
            syncPowerPolicyToClient()
        }
    }

    private fun performHeartRateCheckIn(manual: Boolean) {
        if (!manual) {
            hrCheckInHandler.removeCallbacks(hrCheckInRunnable)
            isHrCheckInScheduled = false
        }
        val client = bleClient
        if (client == null || !client.isReadyForOperations()) return
        if (!manual && !heartRateCheckInMode.isPeriodic) return
        if (isHeartRateCheckInActive || isCheckingContactForHr) return

        lastHrCheckInAttemptElapsedMs = android.os.SystemClock.elapsedRealtime()

        // If continuous or Health live HR is already streaming, no need to touch subscriptions.
        if (BandSensor.HeartRate in client.activeSensorsSnapshot()) {
            if (!manual) scheduleNextHeartRateCheckIn()
            return
        }

        if (manual) {
            beginHeartRateCheckInWindow()
            return
        }

        // Check wrist contact first so we never wake the green optical LED while off-wrist or charging.
        val now = android.os.SystemClock.elapsedRealtime()
        val cachedContact = latestContactReading
        if (cachedContact != null && (now - latestContactElapsedMs) <= 15_000L) {
            if (cachedContact.isWorn) {
                beginHeartRateCheckInWindow()
            } else {
                Log.i(TAG, "Skipping HR check-in: Band is not worn / charging (cached contact=${cachedContact.wornState})")
                heartRateCheckInStatusFlow.value = "Skipped · Not worn / charging"
                scheduleNextHeartRateCheckIn()
            }
            return
        }

        isCheckingContactForHr = true
        val gen = connectionGeneration
        client.fetchDeviceContactOnce { contact ->
            isCheckingContactForHr = false
            if (gen != connectionGeneration || bleClient?.isReadyForOperations() != true) return@fetchDeviceContactOnce
            if (!heartRateCheckInMode.isPeriodic) return@fetchDeviceContactOnce
            if (contact != null) {
                latestContactReading = contact
                latestContactElapsedMs = android.os.SystemClock.elapsedRealtime()
            }
            if (contact?.isWorn == true) {
                beginHeartRateCheckInWindow()
            } else {
                val reason = if (contact?.wornState == ContactState.NotWorn) "Not worn / charging" else "Contact unavailable"
                Log.i(TAG, "Skipping HR check-in: $reason")
                heartRateCheckInStatusFlow.value = "Skipped · $reason"
                scheduleNextHeartRateCheckIn()
            }
        }
    }

    private fun beginHeartRateCheckInWindow() {
        val client = bleClient
        if (client == null || !client.isReadyForOperations()) return
        isHeartRateCheckInActive = true
        isHeartRateCheckInActiveFlow.value = true
        hrCheckInLockedCount = 0
        hrCheckInBestReading = null
        heartRateCheckInStatusFlow.value = "Checking heart rate…"
        Log.i(TAG, "Starting bounded HR check-in window (max ${HR_CHECKIN_MAX_WINDOW_MS / 1000}s)")
        heartRateSubscriptions.setCheckInActive(true)
        syncPowerPolicyToClient()
        hrCheckInHandler.removeCallbacks(hrCheckInTimeoutRunnable)
        hrCheckInHandler.postDelayed(hrCheckInTimeoutRunnable, HR_CHECKIN_MAX_WINDOW_MS)
        updateConnectedNotification()
    }

    private fun finishHeartRateCheckIn(reason: String, lockedReading: HeartRateReading?) {
        if (!isHeartRateCheckInActive) return
        hrCheckInHandler.removeCallbacks(hrCheckInTimeoutRunnable)
        isHeartRateCheckInActive = false
        isHeartRateCheckInActiveFlow.value = false
        hrCheckInLockedCount = 0
        hrCheckInBestReading = null
        heartRateSubscriptions.setCheckInActive(false)
        syncPowerPolicyToClient()

        if (lockedReading != null) {
            heartRateCheckInStatusFlow.value = "Last check-in: ${lockedReading.bpm} bpm"
            Log.i(TAG, "HR check-in complete: ${lockedReading.bpm} bpm ($reason); optical LED stopped")
            persistHeartRateRecordAsync(lockedReading)
        } else {
            heartRateCheckInStatusFlow.value = "Last check-in: no lock ($reason)"
            Log.i(TAG, "HR check-in finished without lock ($reason); optical LED stopped")
        }
        if (heartRateCheckInMode.isPeriodic) {
            scheduleNextHeartRateCheckIn()
        }
        updateConnectedNotification()
    }

    private fun persistHeartRateRecordAsync(reading: HeartRateReading) {
        val address = lastConnectedAddress ?: return
        try {
            sleepSampleExecutor.execute {
                try {
                    AppDatabase.getDatabase(applicationContext).sensorDao().insertHeartRate(
                        HeartRateRecord(
                            timestamp = reading.timestamp.takeIf { it > 0L } ?: System.currentTimeMillis(),
                            bpm = reading.bpm,
                            quality = reading.quality, deviceKey = sleepArchive.deviceKeyFor(address)
                        )
                    )
                } catch (e: Exception) {
                    Log.w(TAG, "Unable to persist background HR check-in: ${e.message}")
                }
            }
        } catch (_: java.util.concurrent.RejectedExecutionException) {
        }
    }

    var pauseHubStreamsOnScreenOff: Boolean
        get() = prefs.getBoolean(PREF_PAUSE_HUB_ON_SCREEN_OFF, true)
        set(value) {
            prefs.edit().putBoolean(PREF_PAUSE_HUB_ON_SCREEN_OFF, value).apply()
            syncPowerPolicyToClient()
        }

    private var isScreenInteractive: Boolean = true
    private var isHubStepCheckInScheduled: Boolean = false
    private var isFetchingHubSteps: Boolean = false
    private var lastHubCheckInSteps: Long? = null
    private var lastHubCheckInElapsedMs: Long = 0L
    private var consecutiveUnchangedStepCheckIns: Int = 0
    private val hubStepCheckInHandler = Handler(Looper.getMainLooper())
    private val hubStepCheckInRunnable = Runnable { performHubStepCheckIn() }

    private fun needsHubStepCheckIn(): Boolean {
        val client = bleClient ?: return false
        if (!client.isReadyForOperations()) return false
        if (!backgroundPollInterval.isEnabled) return false
        if (isAppForeground || !client.isHubStreamsPaused()) return false
        val hub = client.hubSensorsSnapshot()
        return BandSensor.Pedometer in hub || BandSensor.PedometerWithDailyValues in hub
    }

    private fun reconcileHubStepCheckIn() {
        if (needsHubStepCheckIn()) {
            if (!isHubStepCheckInScheduled) {
                val interval = backgroundPollInterval
                isHubStepCheckInScheduled = true
                lastHubCheckInSteps = latestStepReading?.totalSteps
                consecutiveUnchangedStepCheckIns = 0
                hubStepCheckInHandler.postDelayed(hubStepCheckInRunnable, interval.activeMs)
                Log.i(TAG, "Low-power external step check-in started (${interval.activeMs / 1000}s active / ${interval.idleMs / 1000}s idle)")
            }
        } else {
            stopHubStepCheckIn()
        }
    }

    private fun stopHubStepCheckIn() {
        hubStepCheckInHandler.removeCallbacks(hubStepCheckInRunnable)
        isHubStepCheckInScheduled = false
        isFetchingHubSteps = false
        consecutiveUnchangedStepCheckIns = 0
    }

    private fun performHubStepCheckIn() {
        isHubStepCheckInScheduled = false
        if (!needsHubStepCheckIn()) return
        val client = bleClient ?: return
        val interval = backgroundPollInterval
        if (isFetchingHubSteps) {
            isHubStepCheckInScheduled = true
            hubStepCheckInHandler.postDelayed(hubStepCheckInRunnable, interval.activeMs)
            return
        }
        isFetchingHubSteps = true
        lastHubCheckInElapsedMs = android.os.SystemClock.elapsedRealtime()
        client.fetchStepsOnce { reading ->
            isFetchingHubSteps = false
            if (!needsHubStepCheckIn()) return@fetchStepsOnce
            val total = reading?.totalSteps
            val changed = total != null && lastHubCheckInSteps != null && total != lastHubCheckInSteps
            if (total != null) lastHubCheckInSteps = total
            consecutiveUnchangedStepCheckIns = if (changed) 0 else consecutiveUnchangedStepCheckIns + 1
            val currentInterval = backgroundPollInterval
            val nextDelay = if (!changed && consecutiveUnchangedStepCheckIns >= 2) {
                currentInterval.idleMs
            } else {
                currentInterval.activeMs
            }
            isHubStepCheckInScheduled = true
            hubStepCheckInHandler.postDelayed(hubStepCheckInRunnable, nextDelay)
            Log.d(TAG, "Hub step check-in done (total=$total, changed=$changed, nextIn=${nextDelay / 1000}s)")
        }
    }

    private fun syncPowerPolicyToClient() {
        val client = bleClient ?: return
        client.setForegroundStreaming(
            isAppForeground,
            keepBackgroundHeartRate = shouldKeepBackgroundHeartRate(heartRateCheckInMode, isHeartRateCheckInActive)
        )
        // Pause continuous 1 Hz external-app (BandHub) streams whenever ReBand is backgrounded
        // (screen on OR off) so the Band stays in low-power Sniff mode and uses adaptive step check-ins.
        client.setHubStreamsPaused(pauseHubStreamsOnScreenOff && !isAppForeground)
        reconcileHubStepCheckIn()
        updateConnectedNotification()
    }

    fun getStreamingStatusSummary(): String {
        val client = bleClient
        if (client == null || !client.isReadyForOperations()) return "Disconnected"
        if (isHeartRateCheckInActive) return "HR check-in…"
        val active = client.activeSensorsSnapshot()
        val hub = client.hubSensorsSnapshot()
        val pausedHub = client.isHubStreamsPaused() && hub.isNotEmpty()
        if (active.isEmpty()) {
            val periodicHr = heartRateCheckInMode.takeIf { it.isPeriodic }?.let { "HR every ${it.shortLabel}" }
            val stepLabel = when {
                needsHubStepCheckIn() -> "step check-in"
                pausedHub -> "external app paused"
                else -> null
            }
            val details = listOfNotNull(periodicHr, stepLabel)
            return if (details.isEmpty()) "Idle (low power)"
            else "Idle (low power • ${details.joinToString(", ")})"
        }
        val names = active.map { shortSensorName(it) }.distinct().sorted()
        val label = if (names.size <= 3) names.joinToString(", ") else "${names.size} sensors"
        val sourceSuffix = if (hub.any { it in active }) " (incl. external app)" else ""
        return "Streaming $label$sourceSuffix"
    }

    private fun shortSensorName(sensor: BandSensor): String = when (sensor) {
        BandSensor.HeartRate -> "HR"
        BandSensor.Pedometer, BandSensor.PedometerWithDailyValues -> "Steps"
        BandSensor.Calories1S, BandSensor.CaloriesWithDailyValues -> "Calories"
        BandSensor.Distance, BandSensor.DistanceWithDailyValues -> "Distance"
        BandSensor.Elevation, BandSensor.ElevationWithDailyValues -> "Elevation"
        BandSensor.DeviceContact -> "Contact"
        BandSensor.SkinTemperature -> "Temp"
        BandSensor.Gsr, BandSensor.Gsr200MS -> "GSR"
        BandSensor.Barometer -> "Barometer"
        else -> sensor.label
    }

    private fun updateConnectedNotification() {
        if (bleClient?.isReadyForOperations() != true) return
        updateNotification("Connected • ${getStreamingStatusSummary()}")
    }

    /** Restore streaming only after post-connect inventory/summary commands finish. */
    fun completeConnectionInitialization() {
        val client = bleClient ?: return
        if (!client.isReadyForTileOperations()) return
        sleepMonitor.attach(client)
        restorePressureChecks(client)
        client.syncCustomMeTile(MeTileSync.Request.Reconnect)
        client.onActiveSensorsChanged = {
            reconcileHubStepCheckIn()
            updateConnectedNotification()
        }
        syncPowerPolicyToClient()
        heartRateSubscriptions.setSleepEnabled(heartRateCheckInMode.isContinuous)
        heartRateSubscriptions.onInitializationComplete()
        BandHubService.instance?.applySensorRequests()
        client.resumeSensorStreamingAfterInitialization()
        reconcileHeartRateCheckIn()
        syncClockAndTimezoneIfNeeded(force = false)
        // Populate installed Band tile IDs when reconnecting unbound/in background so
        // periodic Web Tile polling knows which saved Web Tiles are on this Band.
        if (uiCallback == null || activeBandInstalledTileIds.isEmpty()) {
            client.getInstalledTiles(withIcons = false) { tiles, ok ->
                if (ok) {
                    updateInstalledBandTileIds(tiles.map { it.tileId }.toSet())
                }
            }
        }
        reconcileLiveTilesAutoSync(triggerImmediatelyIfStale = true)
        if (AiAssistantManager.isEnabled(applicationContext)) {
            client.setCortanaConsent(true)
        }
        if (isAppForeground || client.latestBatteryPercent < 0) {
            pollBattery()
        }
        if (isAppForeground) {
            scheduleNextBatteryPoll()
        } else {
            stopBatteryPolling()
        }
        updateConnectedNotification()
    }

    var latestStepReading: StepReading? = null
        private set

    private var isAppForeground: Boolean = false

    // Opt-in pressure monitoring is independent of the foreground sensor streams.
    private val pressureHandler = Handler(Looper.getMainLooper())
    private var samplingPressure = false
    val pressureAlerts = MutableStateFlow(false)
    val pressureHistory = MutableStateFlow<List<BarometerSampleEntry>>(emptyList())

    private val finishPressureCheck = Runnable {
        samplingPressure = false
        bleClient?.setPressureCheck(false)
    }
    private val pressureCheck = object : Runnable {
        override fun run() {
            val client = bleClient ?: return
            if (!pressureAlerts.value || !client.bandClass.hasBarometer || !client.isConnected) return
            if (client.isReadyForTileOperations()) {
                samplingPressure = true
                client.setPressureCheck(true)
                pressureHandler.postDelayed(finishPressureCheck, 15_000L)
            }
            pressureHandler.postDelayed(this, 15 * 60_000L)
        }
    }

    private fun stopPressureChecks() {
        pressureHandler.removeCallbacksAndMessages(null)
        if (samplingPressure) finishPressureCheck.run()
        pressureAlerts.value = false
    }

    fun setPressureAlerts(enabled: Boolean) {
        val client = bleClient ?: return
        val address = lastConnectedAddress ?: return
        if (!client.bandClass.hasBarometer) return
        prefs.edit().putBoolean("pressure_alert_$address", enabled).apply()
        stopPressureChecks()
        pressureAlerts.value = enabled
        if (enabled) pressureHandler.post(pressureCheck)
    }

    private fun restorePressureChecks(client: Band2BleClient) {
        val address = lastConnectedAddress ?: return
        if (!client.bandClass.hasBarometer) return
        pressureHistory.value = BandSensorToolsStore.loadBarometerSamples(this, address)
        if (prefs.getBoolean("pressure_alert_$address", false) && !pressureAlerts.value) {
            pressureAlerts.value = true
            pressureHandler.post(pressureCheck)
        }
    }

    private fun recordPressure(reading: BarometerReading) {
        val client = bleClient ?: return
        val address = lastConnectedAddress ?: return
        if (!client.bandClass.hasBarometer || reading.airPressureHpa !in 300.0..1150.0) return
        if (!samplingPressure) return
        pressureHandler.removeCallbacks(finishPressureCheck)
        finishPressureCheck.run()
        val history = BandSensorToolsStore.addBarometerSample(this, address, reading.airPressureHpa, reading.timestamp)
        pressureHistory.value = history
        val key = "last_pressure_buzz_$address"
        if (BandHealthEngine.shouldAlertPressure(history, prefs.getLong(key, 0L))) {
            prefs.edit().putLong(key, reading.timestamp).apply()
            client.sendDialog(title = "Pressure drop", body = "Down at least 3 hPa in 3 hours. Check elevation changes.")
            client.playVibration(BandVibration.Pattern.AlertAlarm)
        }
    }

    private var isFetchingBattery: Boolean = false
    private val batteryPollHandler = Handler(Looper.getMainLooper())
    private val batteryPollRunnable = Runnable {
        if (isAppForeground) {
            pollBattery()
            scheduleNextBatteryPoll()
        }
    }

    /**
     * Notify service whether the app is in focus/open.
     * Foreground: streams daily wellness sensors and refreshes battery every 1 min.
     * Background: unsubscribes foreground sensors and stops battery polling so the Band can sleep.
     */
    fun setAppForeground(foreground: Boolean) {
        if (isAppForeground == foreground) return
        isAppForeground = foreground
        Log.i(TAG, "setAppForeground: $foreground")
        syncPowerPolicyToClient()
        if (foreground) {
            batteryPollHandler.removeCallbacks(batteryPollRunnable)
            pollBattery()
            batteryPollHandler.postDelayed(batteryPollRunnable, BATTERY_POLL_INTERVAL_FOREGROUND_MS)
            if (autoReconnectEnabled && bleClient?.isReadyForOperations() != true) {
                reconnectAttemptIndex = 0
                scheduleReconnect(delayMs = 1000L)
            }
        } else {
            stopBatteryPolling()
        }
    }

    fun pollBattery() {
        val client = bleClient ?: return
        if (!client.isConnected || !client.isRfcommConnected || client.connectionState != BandConnectionState.READY) {
            return
        }
        if (isFetchingBattery) return
        isFetchingBattery = true
        client.fetchBatteryLevel {
            isFetchingBattery = false
        }
    }

    private fun scheduleNextBatteryPoll() {
        batteryPollHandler.removeCallbacks(batteryPollRunnable)
        if (!isAppForeground) return
        batteryPollHandler.postDelayed(batteryPollRunnable, BATTERY_POLL_INTERVAL_FOREGROUND_MS)
    }

    private fun stopBatteryPolling() {
        batteryPollHandler.removeCallbacks(batteryPollRunnable)
        isFetchingBattery = false
    }

    /** Current hardware generation (Band 1 vs Band 2) */
    val bandClass = MutableStateFlow(BandClass.UNKNOWN)

    // Preferences
    private val prefs by lazy {
        getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
    }

    var lastConnectedAddress: String?
        get() = prefs.getString(PREF_LAST_CONNECTED_ADDRESS, null)
        set(value) = prefs.edit().putString(PREF_LAST_CONNECTED_ADDRESS, value).apply()

    var autoReconnectEnabled: Boolean
        get() = prefs.getBoolean(PREF_AUTO_RECONNECT_ENABLED, true)
        set(value) = prefs.edit().putBoolean(PREF_AUTO_RECONNECT_ENABLED, value).apply()

    // Auto-reconnect engine state
    private var reconnectAttemptIndex = 0
    private val reconnectHandler = Handler(Looper.getMainLooper())
    private val reconnectRunnable = Runnable { performAutoReconnect() }

    // Screen state receiver to optionally pause external-app (BandHub) sensor streams when screen is off
    private val screenStateReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            when (intent?.action) {
                Intent.ACTION_SCREEN_OFF -> {
                    isScreenInteractive = false
                    Log.i(TAG, "Screen OFF: applying Band battery saver policy (pauseHub=$pauseHubStreamsOnScreenOff)")
                    syncPowerPolicyToClient()
                }
                Intent.ACTION_SCREEN_ON -> {
                    isScreenInteractive = true
                    sleepMonitor.phoneActive()
                    Log.i(TAG, "Screen ON: checking low-power BandHub step sync")
                    syncPowerPolicyToClient()
                    val now = android.os.SystemClock.elapsedRealtime()
                    if (needsHubStepCheckIn() && !isFetchingHubSteps && (now - lastHubCheckInElapsedMs) >= 30_000L) {
                        hubStepCheckInHandler.removeCallbacks(hubStepCheckInRunnable)
                        performHubStepCheckIn()
                    }
                    val hrIntervalMs = heartRateCheckInMode.intervalMs
                    if (hrIntervalMs != null && !isHeartRateCheckInActive && !isCheckingContactForHr &&
                        (now - lastHrCheckInAttemptElapsedMs) >= hrIntervalMs
                    ) {
                        hrCheckInHandler.removeCallbacks(hrCheckInRunnable)
                        performHeartRateCheckIn(manual = false)
                    }
                }
            }
        }
    }

    @Volatile
    var lastTimeSyncMillis: Long = 0L
        private set
    private var lastSyncedTimeZoneId: String? = null
    private var isSyncingClock: Boolean = false

    fun syncClockAndTimezoneIfNeeded(force: Boolean, onResult: ((CommandResult) -> Unit)? = null) {
        val client = bleClient
        if (client == null || !client.isReadyForTileOperations()) {
            onResult?.invoke(CommandResult.Failure("Band is not connected"))
            return
        }
        val currentTz = java.util.TimeZone.getDefault().id
        val now = System.currentTimeMillis()
        if (!force && lastSyncedTimeZoneId == currentTz && (now - lastTimeSyncMillis) < 15 * 60_000L) {
            onResult?.invoke(CommandResult.Success(ByteArray(0)))
            return
        }
        if (isSyncingClock) {
            onResult?.invoke(CommandResult.Success(ByteArray(0)))
            return
        }
        isSyncingClock = true
        client.syncClockAndTimezone { result ->
            isSyncingClock = false
            if (result is CommandResult.Success) {
                lastTimeSyncMillis = System.currentTimeMillis()
                lastSyncedTimeZoneId = currentTz
                Log.i(TAG, "Auto-synced Band clock & timezone ($currentTz)")
            } else if (result is CommandResult.Failure) {
                Log.w(TAG, "Clock/timezone sync failed: ${result.error}")
            }
            onResult?.invoke(result)
        }
    }

    // ── Automatic Background Live Tiles Sync (Weather, Calendar & Web Tiles) ────────
    val webTileManager: WebTileManager by lazy { WebTileManager.getInstance(applicationContext) }

    @Volatile
    private var activeBandInstalledTileIds: Set<UUID> = emptySet()

    fun updateInstalledBandTileIds(tileIds: Set<UUID>) {
        activeBandInstalledTileIds = tileIds
        webTileManager.reloadList(tileIds)
    }

    private val liveTileSyncHandler = Handler(Looper.getMainLooper())
    private val weatherAutoSyncRunnable = Runnable {
        if (bleClient?.isReadyForTileOperations() == true) {
            val settings = BandLiveTilesPreferences.load(applicationContext)
            if (settings.weatherEnabled) {
                syncWeatherInBackground(force = false)
            }
            scheduleWeatherAutoSync()
        }
    }
    private val calendarAutoSyncRunnable = Runnable {
        if (bleClient?.isReadyForTileOperations() == true) {
            val settings = BandLiveTilesPreferences.load(applicationContext)
            if (settings.calendarEnabled && BandCalendarSyncEngine.hasCalendarPermission(applicationContext)) {
                syncCalendarInBackground(force = false)
            }
            scheduleCalendarAutoSync()
        }
    }
    private val webTileAutoSyncRunnable = Runnable {
        val client = bleClient
        if (client?.isReadyForTileOperations() == true) {
            if (activeBandInstalledTileIds.isNotEmpty()) {
                webTileManager.syncDueTiles(client, activeBandInstalledTileIds, client.bandClass)
            }
            scheduleWebTileAutoSync()
        }
    }
    private val gpsEphemerisAutoSyncRunnable = Runnable {
        val client = bleClient
        if (client?.isReadyForTileOperations() == true) {
            syncGpsEphemerisInBackground(force = false)
            scheduleGpsEphemerisAutoSync()
        }
    }

    fun reconcileLiveTilesAutoSync(triggerImmediatelyIfStale: Boolean = false) {
        liveTileSyncHandler.removeCallbacks(weatherAutoSyncRunnable)
        liveTileSyncHandler.removeCallbacks(calendarAutoSyncRunnable)
        liveTileSyncHandler.removeCallbacks(webTileAutoSyncRunnable)
        liveTileSyncHandler.removeCallbacks(gpsEphemerisAutoSyncRunnable)
        val client = bleClient ?: return
        if (!client.isReadyForTileOperations()) return
        val settings = BandLiveTilesPreferences.load(applicationContext)
        val now = System.currentTimeMillis()
        if (settings.weatherEnabled) {
            if (triggerImmediatelyIfStale && (now - settings.lastWeatherSyncMillis) >= 45 * 60_000L) {
                liveTileSyncHandler.postDelayed({ syncWeatherInBackground(force = false) }, 8_000L)
            }
            scheduleWeatherAutoSync()
        }
        if (settings.calendarEnabled && BandCalendarSyncEngine.hasCalendarPermission(applicationContext)) {
            if (triggerImmediatelyIfStale && (now - settings.lastCalendarSyncMillis) >= 20 * 60_000L) {
                liveTileSyncHandler.postDelayed({ syncCalendarInBackground(force = false) }, 10_000L)
            }
            scheduleCalendarAutoSync()
        }
        if (triggerImmediatelyIfStale) {
            liveTileSyncHandler.postDelayed({
                val activeClient = bleClient
                if (activeClient?.isReadyForTileOperations() == true && activeBandInstalledTileIds.isNotEmpty()) {
                    webTileManager.syncDueTiles(activeClient, activeBandInstalledTileIds, activeClient.bandClass)
                }
            }, 12_000L)
        }
        scheduleWebTileAutoSync()
        val gpsSettings = BandGpsEphemerisPreferences.load(applicationContext)
        if (gpsSettings.autoSyncEnabled) {
            val staleMs = gpsSettings.autoSyncIntervalHours.coerceIn(1, 48) * 3_600_000L
            val isStale = (now - gpsSettings.lastSyncedMillis) >= staleMs ||
                (gpsSettings.lastValidUntilMillis in 1L..now)
            if (triggerImmediatelyIfStale && isStale) {
                liveTileSyncHandler.postDelayed({ syncGpsEphemerisInBackground(force = false) }, 15_000L)
            }
            scheduleGpsEphemerisAutoSync()
        }
    }

    private fun stopLiveTilesAutoSync() {
        liveTileSyncHandler.removeCallbacks(weatherAutoSyncRunnable)
        liveTileSyncHandler.removeCallbacks(calendarAutoSyncRunnable)
        liveTileSyncHandler.removeCallbacks(webTileAutoSyncRunnable)
        liveTileSyncHandler.removeCallbacks(gpsEphemerisAutoSyncRunnable)
    }

    private fun scheduleGpsEphemerisAutoSync() {
        liveTileSyncHandler.removeCallbacks(gpsEphemerisAutoSyncRunnable)
        liveTileSyncHandler.postDelayed(gpsEphemerisAutoSyncRunnable, 30 * 60_000L)
    }

    fun syncGpsEphemerisInBackground(
        force: Boolean = false,
        onComplete: ((Result<String>) -> Unit)? = null
    ) {
        val client = bleClient
        if (client == null || !client.isReadyForTileOperations()) {
            onComplete?.invoke(Result.failure(IllegalStateException("Band is not connected")))
            return
        }
        liveTileSyncExecutor.execute {
            val current = BandGpsEphemerisPreferences.load(applicationContext)
            if (!force && !current.autoSyncEnabled) return@execute
            val now = System.currentTimeMillis()
            val intervalMs = current.autoSyncIntervalHours.coerceIn(1, 48) * 3_600_000L
            if (!force && (now - current.lastSyncedMillis) < intervalMs &&
                (current.lastValidUntilMillis <= 0L || now < current.lastValidUntilMillis)
            ) {
                return@execute
            }
            val fwVer = client.firmwareVersion
            val fetched = BandGpsEphemerisManager.fetchAutoEphemeris(current, fwVer)
            fetched.fold(
                onSuccess = { (bytes, sourceLabel) ->
                    client.uploadGpsEphemeris(bytes) { uploadRes ->
                        if (uploadRes is CommandResult.Success) {
                            val updated = BandGpsEphemerisPreferences.load(applicationContext).copy(
                                lastSyncedMillis = System.currentTimeMillis(),
                                lastSourceLabel = sourceLabel
                            )
                            BandGpsEphemerisPreferences.save(applicationContext, updated)
                            Log.i(TAG, "Background GPS ephemeris synced: $sourceLabel (${bytes.size / 1024} KB)")
                            onComplete?.invoke(Result.success(sourceLabel))
                        } else {
                            val err = (uploadRes as? CommandResult.Failure)?.error ?: "Upload failed"
                            Log.w(TAG, "Background GPS ephemeris upload failed: $err")
                            onComplete?.invoke(Result.failure(IllegalStateException(err)))
                        }
                    }
                },
                onFailure = { err ->
                    Log.w(TAG, "Background GPS ephemeris fetch failed: ${err.message}")
                    onComplete?.invoke(Result.failure(err))
                }
            )
        }
    }

    private fun scheduleWeatherAutoSync() {
        liveTileSyncHandler.removeCallbacks(weatherAutoSyncRunnable)
        liveTileSyncHandler.postDelayed(weatherAutoSyncRunnable, 60 * 60_000L)
    }

    private fun scheduleCalendarAutoSync() {
        liveTileSyncHandler.removeCallbacks(calendarAutoSyncRunnable)
        liveTileSyncHandler.postDelayed(calendarAutoSyncRunnable, 30 * 60_000L)
    }

    private fun scheduleWebTileAutoSync() {
        liveTileSyncHandler.removeCallbacks(webTileAutoSyncRunnable)
        liveTileSyncHandler.postDelayed(webTileAutoSyncRunnable, 60_000L)
    }

    fun syncWeatherInBackground(
        force: Boolean = true,
        manualCityOverride: String? = null,
        uploadLayoutsAndIcons: Boolean = false,
        onComplete: ((Result<BandWeatherForecast>) -> Unit)? = null
    ) {
        val client = bleClient
        if (client == null || !client.isReadyForTileOperations()) {
            onComplete?.invoke(Result.failure(IllegalStateException("Band is not connected")))
            return
        }
        liveTileSyncExecutor.execute {
            val currentSettings = BandLiveTilesPreferences.load(applicationContext)
            if (!force && !currentSettings.weatherEnabled) return@execute
            val userPrefs = BandUserPreferences.load(applicationContext)
            val locResult = BandWeatherEngine.resolveLocation(applicationContext, currentSettings, manualCityOverride)
            val loc = locResult.getOrElse { err ->
                Handler(Looper.getMainLooper()).post { onComplete?.invoke(Result.failure(err)) }
                return@execute
            }
            val forecastResult = BandWeatherEngine.fetchOpenMeteoForecast(loc, useMetric = userPrefs.tempMetric)
            val forecast = forecastResult.getOrElse { err ->
                Handler(Looper.getMainLooper()).post { onComplete?.invoke(Result.failure(err)) }
                return@execute
            }
            client.syncWeatherTile(
                forecast = forecast,
                use24HourClock = userPrefs.use24HourClock,
                uploadLayoutsAndIcons = uploadLayoutsAndIcons
            ) { cmdRes ->
                if (cmdRes is CommandResult.Success) {
                    val updated = BandLiveTilesPreferences.load(applicationContext).copy(
                        weatherLocationName = loc.name,
                        weatherLatitude = loc.latitude,
                        weatherLongitude = loc.longitude,
                        lastWeatherSyncMillis = forecast.updatedAtMillis,
                        lastWeatherSummary = forecast.summaryText
                    )
                    BandLiveTilesPreferences.save(applicationContext, updated)
                    Log.i(TAG, "Synced Weather tile: ${forecast.summaryText}")
                    onComplete?.invoke(Result.success(forecast))
                } else {
                    val msg = (cmdRes as? CommandResult.Failure)?.error ?: "Weather push failed"
                    onComplete?.invoke(Result.failure(IllegalStateException(msg)))
                }
            }
        }
    }

    fun syncCalendarInBackground(
        force: Boolean = true,
        onComplete: ((Result<List<BandCalendarEvent>>) -> Unit)? = null
    ) {
        val client = bleClient
        if (client == null || !client.isReadyForTileOperations()) {
            onComplete?.invoke(Result.failure(IllegalStateException("Band is not connected")))
            return
        }
        if (!BandCalendarSyncEngine.hasCalendarPermission(applicationContext)) {
            onComplete?.invoke(Result.failure(SecurityException("Calendar permission not granted")))
            return
        }
        liveTileSyncExecutor.execute {
            val currentSettings = BandLiveTilesPreferences.load(applicationContext)
            if (!force && !currentSettings.calendarEnabled) return@execute
            val events = BandCalendarSyncEngine.queryUpcomingEvents(
                context = applicationContext,
                lookaheadDays = currentSettings.calendarLookaheadDays
            )
            client.sendCalendarEvents(events) { cmdRes ->
                if (cmdRes is CommandResult.Success) {
                    val updated = BandLiveTilesPreferences.load(applicationContext).copy(
                        lastCalendarSyncMillis = System.currentTimeMillis(),
                        lastCalendarCount = events.size
                    )
                    BandLiveTilesPreferences.save(applicationContext, updated)
                    Log.i(TAG, "Synced Calendar tile: ${events.size} upcoming event(s)")
                    onComplete?.invoke(Result.success(events))
                } else {
                    val msg = (cmdRes as? CommandResult.Failure)?.error ?: "Calendar push failed"
                    onComplete?.invoke(Result.failure(IllegalStateException(msg)))
                }
            }
        }
    }

    private val timeChangeReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            val action = intent?.action ?: return
            if (action == Intent.ACTION_TIMEZONE_CHANGED || action == Intent.ACTION_TIME_CHANGED) {
                Log.i(TAG, "System time/timezone changed ($action); syncing Band clock")
                syncClockAndTimezoneIfNeeded(force = true)
            }
        }
    }

    // Dynamic Bluetooth broadcast receiver
    private val bluetoothReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            val action = intent?.action ?: return
            when (action) {
                BluetoothAdapter.ACTION_STATE_CHANGED -> {
                    val state = intent.getIntExtra(BluetoothAdapter.EXTRA_STATE, BluetoothAdapter.ERROR)
                    Log.i(TAG, "Bluetooth adapter state changed: $state")
                    if (state == BluetoothAdapter.STATE_ON) {
                        if (autoReconnectEnabled && bleClient?.isReadyForOperations() != true) {
                            Log.i(TAG, "Bluetooth turned ON: initiating recovery")
                            cancelPendingReconnect()
                            reconnectAttemptIndex = 0
                            scheduleReconnect(delayMs = 1000L)
                        }
                    } else if (state == BluetoothAdapter.STATE_TURNING_OFF || state == BluetoothAdapter.STATE_OFF) {
                        cancelPendingReconnect()
                        updateNotification("Bluetooth is OFF")
                    }
                }
                BluetoothDevice.ACTION_ACL_CONNECTED -> {
                    val device = getDeviceFromIntent(intent)
                    if (device != null && Band2BleClient.isBand(device)) {
                        Log.i(TAG, "Physical ACL link connected for Band: ${device.address}")
                        if (autoReconnectEnabled && bleClient?.isReadyForOperations() != true) {
                            Log.i(TAG, "Band in range: immediate RFCOMM connect triggered")
                            cancelPendingReconnect()
                            reconnectAttemptIndex = 0
                            lastConnectedAddress = device.address
                            connectToDevice(device)
                        }
                    }
                }
                BluetoothDevice.ACTION_ACL_DISCONNECTED -> {
                    val device = getDeviceFromIntent(intent)
                    if (device != null && Band2BleClient.isBand(device)) {
                        Log.w(TAG, "Physical ACL link disconnected for Band: ${device.address}")
                        if (bleClient?.isConnected == true || bleClient?.isRfcommConnected == true) {
                            bleClient?.disconnect(keepBondReceiver = true)
                        } else if (autoReconnectEnabled) {
                            scheduleReconnect()
                        }
                    }
                }
                BluetoothDevice.ACTION_BOND_STATE_CHANGED -> {
                    val bondState = intent.getIntExtra(BluetoothDevice.EXTRA_BOND_STATE, BluetoothDevice.BOND_NONE)
                    val device = getDeviceFromIntent(intent)
                    if (bondState == BluetoothDevice.BOND_BONDED && device != null && Band2BleClient.isBand(device)) {
                        Log.i(TAG, "Band bonded: ${device.address}; auto-connecting")
                        lastConnectedAddress = device.address
                        autoReconnectEnabled = true
                        cancelPendingReconnect()
                        reconnectAttemptIndex = 0
                        connectToDevice(device)
                    }
                }
            }
        }
    }

    @Suppress("DEPRECATION")
    private fun getDeviceFromIntent(intent: Intent): BluetoothDevice? {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            intent.getParcelableExtra(BluetoothDevice.EXTRA_DEVICE, BluetoothDevice::class.java)
        } else {
            intent.getParcelableExtra(BluetoothDevice.EXTRA_DEVICE)
        }
    }

    // ── Service lifecycle ────────────────────────────────────────────────

    override fun onCreate() {
        super.onCreate()
        instance = this
        BandTileInstaller.init(applicationContext)
        BandMediaManager.init(applicationContext) { bleClient }
        createNotificationChannel()
        startForeground(NOTIFICATION_ID, buildNotification("BLE service running"))

        val filter = IntentFilter().apply {
            addAction(BluetoothAdapter.ACTION_STATE_CHANGED)
            addAction(BluetoothDevice.ACTION_ACL_CONNECTED)
            addAction(BluetoothDevice.ACTION_ACL_DISCONNECTED)
            addAction(BluetoothDevice.ACTION_BOND_STATE_CHANGED)
        }
        registerReceiver(bluetoothReceiver, filter)

        val powerManager = getSystemService(Context.POWER_SERVICE) as? PowerManager
        isScreenInteractive = powerManager?.isInteractive != false
        val screenFilter = IntentFilter().apply {
            addAction(Intent.ACTION_SCREEN_OFF)
            addAction(Intent.ACTION_SCREEN_ON)
        }
        registerReceiver(screenStateReceiver, screenFilter)

        val timeFilter = IntentFilter().apply {
            addAction(Intent.ACTION_TIMEZONE_CHANGED)
            addAction(Intent.ACTION_TIME_CHANGED)
        }
        registerReceiver(timeChangeReceiver, timeFilter)

        // Initialize HR check-in mode (migrates legacy continuous sleep capture -> 10m periodic)
        val initialHrMode = heartRateCheckInMode
        if (prefs.getString(PREF_HR_CHECKIN_MODE, null) == null && initialHrMode != HeartRateCheckInMode.OFF) {
            prefs.edit().putString(PREF_HR_CHECKIN_MODE, initialHrMode.id).apply()
            Log.i(TAG, "Migrated legacy continuous sleep HR capture to periodic mode: ${initialHrMode.label}")
        }
        heartRateCheckInModeFlow.value = initialHrMode
        backgroundPollIntervalFlow.value = backgroundPollInterval

        // Preload saved band class for last connected device if available
        lastConnectedAddress?.let { addr ->
            val savedCode = prefs.getInt("band_class_$addr", 0)
            bandClass.value = BandClass.fromCode(savedCode)
        }
        Log.i(TAG, "Service created and Bluetooth broadcast receiver registered")
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        Log.i(TAG, "onStartCommand (flags=$flags, startId=$startId)")
        if (autoReconnectEnabled && bleClient?.isReadyForOperations() != true) {
            scheduleReconnect(delayMs = 1500L)
        }
        return START_STICKY
    }

    override fun onBind(intent: Intent?): IBinder = binder

    override fun onDestroy() {
        stopPressureChecks()
        sleepMonitor.detach()
        BandMediaManager.cleanup()
        cancelPendingReconnect()
        stopBatteryPolling()
        stopHubStepCheckIn()
        stopHeartRateCheckIn()
        stopLiveTilesAutoSync()
        if (instance == this) {
            instance = null
        }
        try {
            unregisterReceiver(bluetoothReceiver)
        } catch (e: Exception) {
            Log.w(TAG, "Error unregistering receiver: ${e.message}")
        }
        try {
            unregisterReceiver(screenStateReceiver)
        } catch (e: Exception) {
            Log.w(TAG, "Error unregistering screen receiver: ${e.message}")
        }
        try {
            unregisterReceiver(timeChangeReceiver)
        } catch (e: Exception) {
            Log.w(TAG, "Error unregistering time receiver: ${e.message}")
        }
        bleClient?.shutdown()
        bleClient = null
        uiCallback = null
        sleepSampleExecutor.shutdown()
        liveTileSyncExecutor.shutdown()
        Log.i(TAG, "Service destroyed")
        super.onDestroy()
    }

    // ── Reconnection Engine ──────────────────────────────────────────────

    private fun scheduleReconnect(delayMs: Long? = null) {
        if (!autoReconnectEnabled) {
            Log.i(TAG, "Auto-reconnect is disabled; skipping reconnect")
            return
        }
        if (bleClient?.isReadyForOperations() == true) {
            Log.i(TAG, "Already connected; skipping reconnect")
            return
        }
        cancelPendingReconnect()
        val delay = delayMs ?: BACKOFF_DELAYS_MS[reconnectAttemptIndex.coerceIn(0, BACKOFF_DELAYS_MS.size - 1)]
        Log.i(TAG, "Scheduling auto-reconnect attempt #$reconnectAttemptIndex in ${delay}ms")
        updateNotification("Reconnecting to Band (retry in ${delay / 1000}s)...")
        reconnectHandler.postDelayed(reconnectRunnable, delay)
    }

    private fun cancelPendingReconnect() {
        reconnectHandler.removeCallbacks(reconnectRunnable)
    }

    private fun performAutoReconnect() {
        if (!autoReconnectEnabled) return
        if (bleClient?.isReadyForOperations() == true) return

        val bluetoothManager = getSystemService(Context.BLUETOOTH_SERVICE) as? BluetoothManager
        val adapter = bluetoothManager?.adapter ?: @Suppress("DEPRECATION") BluetoothAdapter.getDefaultAdapter()
        if (adapter == null || !adapter.isEnabled) {
            Log.i(TAG, "Auto-reconnect deferred: Bluetooth is disabled")
            updateNotification("Bluetooth is OFF")
            return
        }

        val targetAddress = lastConnectedAddress
        var targetDevice: BluetoothDevice? = null

        if (!targetAddress.isNullOrBlank()) {
            try {
                val bonded = adapter.bondedDevices
                targetDevice = bonded?.firstOrNull { it.address.equals(targetAddress, ignoreCase = true) }
                if (targetDevice == null && BluetoothAdapter.checkBluetoothAddress(targetAddress)) {
                    targetDevice = adapter.getRemoteDevice(targetAddress)
                }
            } catch (_: SecurityException) {
                updateNotification("Grant Nearby devices access to reconnect")
                return
            } catch (e: Exception) {
                Log.w(TAG, "Failed to resolve target device for $targetAddress: ${e.message}")
            }
        }

        if (targetDevice == null) {
            val bondedBands = getBondedBands()
            targetDevice = bondedBands.firstOrNull()?.device
        }

        if (targetDevice != null) {
            val name = try { targetDevice.name } catch (_: SecurityException) { null } ?: "Microsoft Band"
            Log.i(TAG, "Auto-reconnect attempt #$reconnectAttemptIndex targeting $name (${targetDevice.address})")
            updateNotification("Connecting to $name...")
            reconnectAttemptIndex = (reconnectAttemptIndex + 1).coerceAtMost(BACKOFF_DELAYS_MS.size - 1)
            connectToDevice(targetDevice)
        } else {
            Log.i(TAG, "Auto-reconnect attempt #$reconnectAttemptIndex: No bonded Band found, starting scan...")
            updateNotification("Scanning for Microsoft Band...")
            reconnectAttemptIndex = (reconnectAttemptIndex + 1).coerceAtMost(BACKOFF_DELAYS_MS.size - 1)
            connectToBand()
        }
    }

    // ── Public API for the bound activity ────────────────────────────────

    /**
     * Set (or clear) the callback that receives BLE events on the main thread.
     * Pass `null` when the activity unbinds.
     */
    fun setUiCallback(callback: BandClientCallback?) {
        uiCallback = callback
        if (callback == null) {
            val generation = connectionGeneration
            bleClient?.afterQueuedCommands {
                if (uiCallback == null && generation == connectionGeneration) completeConnectionInitialization()
            }
        }
    }

    /**
     * Start scanning for and connecting to the Microsoft Band 2.
     * Safe to call multiple times — a new client is created only if one
     * doesn't already exist.
     */
    fun connectToBand() {
        autoReconnectEnabled = true
        cancelPendingReconnect()
        if (bleClient != null) {
            Log.w(TAG, "connectToBand() called but client already exists — shutting down old client first")
            bleClient?.shutdown()
        }
        updateNotification("Scanning for Microsoft Band...")
        bleClient = Band2BleClient(this, bridgeCallback)
        bleClient?.connect()
    }

    fun startScan(filterBandsOnly: Boolean = true) {
        if (bleClient == null) {
            bleClient = Band2BleClient(this, bridgeCallback)
        }
        bleClient?.startScanning(filterBandsOnly = filterBandsOnly)
    }

    fun stopScan() {
        bleClient?.stopScan()
    }

    fun connectToDevice(device: BluetoothDevice, forceRestart: Boolean = false) {
        autoReconnectEnabled = true
        lastConnectedAddress = device.address
        cancelPendingReconnect()
        val savedCode = prefs.getInt("band_class_${device.address}", 0)
        if (savedCode != 0) {
            bandClass.value = BandClass.fromCode(savedCode)
        }
        val name = try { device.name } catch (_: SecurityException) { null } ?: "Microsoft Band"
        updateNotification("Connecting to $name...")
        if (bleClient == null) {
            bleClient = Band2BleClient(this, bridgeCallback)
        }
        bleClient?.connectTo(device, forceRestart = forceRestart)
    }

    fun getBondedBands(filterBandsOnly: Boolean = true): List<DiscoveredBand> {
        // If the client already exists, delegate to it
        bleClient?.let { return it.getBondedBands(filterBandsOnly = filterBandsOnly) }

        // Otherwise, query bonded devices directly without allocating a full BLE client
        return try {
            val bluetoothManager = getSystemService(Context.BLUETOOTH_SERVICE) as? BluetoothManager
            val adapter = bluetoothManager?.adapter ?: @Suppress("DEPRECATION") BluetoothAdapter.getDefaultAdapter()
                ?: return emptyList()
            adapter.bondedDevices?.mapNotNull { device ->
                val likelyBand = Band2BleClient.isBand(device)
                if (filterBandsOnly && !likelyBand) return@mapNotNull null
                DiscoveredBand(
                    device = device,
                    name = try { device.name?.takeIf { it.isNotBlank() } } catch (_: SecurityException) { null }
                        ?: if (likelyBand) "Microsoft Band 2" else "Bluetooth Device",
                    address = device.address,
                    isBonded = true,
                    isLikelyBand = likelyBand
                )
            } ?: emptyList()
        } catch (e: SecurityException) {
            Log.w(TAG, "SecurityException reading bonded devices: ${e.message}")
            emptyList()
        }
    }

    /** Disconnect from the Band (if connected) and tear down the client. */
    fun disconnectFromBand() {
        sleepMonitor.detach()
        Log.i(TAG, "User requested disconnect; disabling auto-reconnect")
        autoReconnectEnabled = false
        stopBatteryPolling()
        stopHubStepCheckIn()
        stopHeartRateCheckIn()
        stopLiveTilesAutoSync()
        updateInstalledBandTileIds(emptySet())
        cancelPendingReconnect()
        reconnectAttemptIndex = 0
        bleClient?.shutdown()
        bleClient = null
        updateNotification("Disconnected")
    }

    /** Direct access to the underlying BLE client for advanced commands. */
    fun getBleClient(): Band2BleClient? = bleClient

    fun updateStarbucksCard(
        cardNumber: String,
        tileId: UUID = BandTileInstaller.STARBUCKS_TILE_ID,
        onResult: ((CommandResult) -> Unit)? = null
    ) {
        bleClient?.updateStarbucksCard(cardNumber, tileId, onResult)
    }

    fun removeCustomTile(
        tileId: UUID,
        requireOwnership: Boolean = true,
        onResult: ((CommandResult) -> Unit)? = null
    ) {
        bleClient?.removeCustomTile(tileId, requireOwnership, onResult)
    }

    fun clearTile(
        tileId: UUID,
        onResult: ((CommandResult) -> Unit)? = null
    ) {
        bleClient?.clearTile(tileId, onResult)
    }

    fun getInstalledTiles(withIcons: Boolean = false, onResult: (List<BandTileInstaller.ParsedTileInfo>, Boolean) -> Unit) {
        bleClient?.getInstalledTiles(withIcons, onResult) ?: onResult(emptyList(), false)
    }

    fun syncStartStrip(
        descriptors: List<ByteArray>,
        addedStrapps: List<Pair<UUID, List<ByteArray>>>,
        removedStrapps: List<UUID>,
        onResult: ((CommandResult) -> Unit)? = null
    ) {
        bleClient?.syncStartStrip(descriptors, addedStrapps, removedStrapps, onResult)
            ?: onResult?.invoke(CommandResult.Failure("Band is not connected"))
    }

    fun isReadyForTileOperations(): Boolean = bleClient?.isReadyForTileOperations() == true

    fun provisionNewBand(
        profile: ProfileStruct = ProfileStruct.defaultProfile(),
        onProgress: (step: String, progress: Float) -> Unit,
        onResult: (CommandResult) -> Unit
    ) {
        bleClient?.provisionNewBand(profile, onProgress, onResult)
            ?: onResult(CommandResult.Failure("Band is not connected"))
    }

    // ── Bridge callback ──────────────────────────────────────────────────

    /**
     * Internal callback that the [Band2BleClient] calls back on.
     * We forward every event to [uiCallback] if one is set.
     */
    private val bridgeCallback = object : BandClientCallback {
        override fun onConnected(deviceAddress: String) {
            sleepMonitor.detach()
            connectionGeneration++
            latestStepReading = null
            latestContactReading = null
            latestContactElapsedMs = 0L
            stopHeartRateCheckIn()
            Log.i(TAG, "Band connected: $deviceAddress")
            cancelPendingReconnect()
            reconnectAttemptIndex = 0
            lastConnectedAddress = deviceAddress
            autoReconnectEnabled = true
            updateNotification("Connected to Microsoft Band 2")
            heartRateSubscriptions.onConnectionReset()
            heartRateSubscriptions.setSleepEnabled(heartRateCheckInMode.isContinuous)
            val currentCallback = uiCallback
            if (currentCallback == null) completeConnectionInitialization()
            else currentCallback.onConnected(deviceAddress)
        }

        override fun onDisconnected() {
            BandNotificationListenerService.clearReplyTargets()
            stopPressureChecks()
            pressureHistory.value = emptyList()
            sleepMonitor.detach()
            stopBatteryPolling()
            stopHubStepCheckIn()
            stopHeartRateCheckIn()
            stopLiveTilesAutoSync()
            updateInstalledBandTileIds(emptySet())
            connectionGeneration++
            latestStepReading = null
            latestContactReading = null
            latestContactElapsedMs = 0L
            heartRateSubscriptions.onConnectionReset()
            Log.i(TAG, "Band disconnected")
            updateNotification("Disconnected - Waiting for Band...")
            if (autoReconnectEnabled) {
                scheduleReconnect()
            }
            uiCallback?.onDisconnected()
        }

        override fun onConnectionFailed(reason: String) {
            stopBatteryPolling()
            Log.w(TAG, "Connection failed: $reason")
            updateNotification("Connection failed: $reason")
            if (autoReconnectEnabled) {
                scheduleReconnect()
            }
            uiCallback?.onConnectionFailed(reason)
        }

        override fun onConnectionStateChanged(state: BandConnectionState) {
            Log.i(TAG, "Band connection state changed: $state")
            when (state) {
                BandConnectionState.CONNECTING -> updateNotification("Connecting to Microsoft Band...")
                BandConnectionState.HANDSHAKING -> updateNotification("Handshaking with Microsoft Band...")
                BandConnectionState.READY -> {
                    updateConnectedNotification()
                    if (isAppForeground) scheduleNextBatteryPoll()
                }
                BandConnectionState.RECOVERING,
                BandConnectionState.RECONCILING -> updateNotification("Reconnecting to Microsoft Band 2...")
                BandConnectionState.DISCONNECTED -> {
                    stopBatteryPolling()
                    if (autoReconnectEnabled) {
                        updateNotification("Disconnected - Waiting for Band...")
                    } else {
                        updateNotification("Disconnected")
                    }
                }
                else -> {}
            }
            BandHubService.instance?.onConnectionStateChanged(state == BandConnectionState.READY)
            uiCallback?.onConnectionStateChanged(state)
        }

        override fun onScanStarted() {
            uiCallback?.onScanStarted()
        }

        override fun onScanStopped() {
            uiCallback?.onScanStopped()
        }

        override fun onDeviceDiscovered(device: DiscoveredBand) {
            uiCallback?.onDeviceDiscovered(device)
        }

        override fun onDeviceInfo(info: DeviceInfo) {
            bandClass.value = info.bandClass
            if (info.bandClass != BandClass.UNKNOWN) {
                lastConnectedAddress?.let { addr ->
                    prefs.edit().putInt("band_class_$addr", info.bandClass.code).apply()
                }
            }
            if (!info.bandClass.hasBarometer) stopPressureChecks()
            uiCallback?.onDeviceInfo(info)
        }

        override fun onBatteryInfo(info: BatteryInfo) {
            BandHubService.instance?.onBatteryReceived(info.percent)
            if (isAppForeground) scheduleNextBatteryPoll()
            uiCallback?.onBatteryInfo(info)
        }

        override fun onHeartRateUpdate(reading: HeartRateReading) {
            // Persist in the foreground service, even while no activity is bound.
            val address = bleClient?.connectedDevice?.address
            val isLockedValid = reading.quality == 0 && reading.bpm in 30..240 && reading.timestamp > 0
            if (sleepHeartRateCaptureEnabled && address != null && isLockedValid) {
                val sample = BandSleepSampleEntity(
                    deviceKey = sleepArchive.deviceKeyFor(address),
                    timestamp = reading.timestamp,
                    heartRateBpm = reading.bpm,
                    source = "LIVE_BAND"
                )
                try {
                    sleepSampleExecutor.execute {
                        try {
                            AppDatabase.getDatabase(applicationContext).sleepDao().insertSamples(listOf(sample))
                        } catch (e: Exception) {
                            Log.e(TAG, "Unable to save recorded sleep HR: ${e.message}", e)
                        }
                    }
                } catch (e: java.util.concurrent.RejectedExecutionException) {
                    Log.w(TAG, "Sleep HR capture stopped with service shutdown")
                }
            }
            if (isLockedValid && uiCallback == null && !isHeartRateCheckInActive) {
                val now = android.os.SystemClock.elapsedRealtime()
                if (now - lastBackgroundHrPersistMs >= 30_000L) {
                    lastBackgroundHrPersistMs = now
                    persistHeartRateRecordAsync(reading)
                }
            }
            if (isHeartRateCheckInActive && isLockedValid) {
                hrCheckInLockedCount++
                hrCheckInBestReading = reading
                if (hrCheckInLockedCount >= HR_CHECKIN_LOCKED_SAMPLES_TARGET) {
                    finishHeartRateCheckIn(reason = "locked", lockedReading = reading)
                }
            }
            BandHubService.instance?.onHeartRateReceived(reading.bpm, reading.quality)
            uiCallback?.onHeartRateUpdate(reading)
        }

        override fun onAccelerometerUpdate(reading: AccelReading) {
            uiCallback?.onAccelerometerUpdate(reading)
        }

        override fun onGyroscopeUpdate(reading: GyroReading) {
            uiCallback?.onGyroscopeUpdate(reading)
        }

        override fun onStepCountUpdate(reading: StepReading) {
            latestStepReading = reading
            BandHubService.instance?.onStepCountReceived(reading.totalSteps)
            uiCallback?.onStepCountUpdate(reading)
        }

        override fun onSkinTempUpdate(reading: SkinTempReading) {
            BandHubService.instance?.publishSensor(20) {
                putFloat("temperature", reading.tempCelsius)
            }
            uiCallback?.onSkinTempUpdate(reading)
        }

        override fun onGsrUpdate(reading: GsrReading) {
            BandHubService.instance?.publishSensor(15, 113) {
                putInt("gsr", reading.resistance)
            }
            uiCallback?.onGsrUpdate(reading)
        }

        override fun onUVUpdate(reading: UVReading) {
            BandHubService.instance?.publishSensor(21, 111) {
                putInt("uv", reading.indexLevel)
            }
            uiCallback?.onUVUpdate(reading)
        }

        override fun onAmbientLightUpdate(reading: AmbientLightReading) {
            uiCallback?.onAmbientLightUpdate(reading)
        }

        override fun onRRIntervalUpdate(reading: RRIntervalReading) {
            uiCallback?.onRRIntervalUpdate(reading)
        }

        override fun onBarometerUpdate(reading: BarometerReading) {
            recordPressure(reading)
            BandHubService.instance?.publishSensor(58) {
                putFloat("airPressure", reading.airPressureHpa.toFloat())
                putFloat("temperature", reading.temperatureC.toFloat())
            }
            uiCallback?.onBarometerUpdate(reading)
        }

        override fun onElevationUpdate(reading: ElevationReading) {
            BandHubService.instance?.publishSensor(71, 110) {
                putLong("elevation", reading.totalGainCm)
            }
            uiCallback?.onElevationUpdate(reading)
        }

        override fun onDistanceUpdate(reading: DistanceReading) {
            BandHubService.instance?.publishSensor(13, 108) {
                putLong("distance", reading.totalCm)
            }
            uiCallback?.onDistanceUpdate(reading)
        }

        override fun onCaloriesUpdate(reading: CaloriesReading) {
            BandHubService.instance?.onCaloriesReceived(reading.totalCalories)
            uiCallback?.onCaloriesUpdate(reading)
        }

        override fun onDeviceContactUpdate(wearing: Boolean) {
            if (!wearing && isHeartRateCheckInActive) {
                finishHeartRateCheckIn(reason = "taken off wrist", lockedReading = hrCheckInBestReading)
            }
            BandHubService.instance?.onDeviceContactReceived(wearing)
            uiCallback?.onDeviceContactUpdate(wearing)
        }

        override fun onDeviceContactReadingUpdate(reading: DeviceContactReading) {
            latestContactReading = reading
            latestContactElapsedMs = android.os.SystemClock.elapsedRealtime()
            if (!reading.isWorn && isHeartRateCheckInActive) {
                finishHeartRateCheckIn(reason = "taken off wrist", lockedReading = hrCheckInBestReading)
            }
            BandHubService.instance?.onDeviceContactReceived(reading.isWorn)
            uiCallback?.onDeviceContactReadingUpdate(reading)
        }

        override fun onCallDismissed() {
            uiCallback?.onCallDismissed()
        }

        override fun onQuickReplyReceived(event: BandQuickReplyEvent) {
            if (!event.isCallDismiss && event.message.isNotBlank() && event.threadId != 0) {
                val res = BandNotificationListenerService.sendDirectReply(
                    applicationContext,
                    event.threadId,
                    event.message
                )
                res.onSuccess { Log.i(TAG, "Band Quick Reply dispatched: $it") }
                    .onFailure { Log.w(TAG, "Band Quick Reply could not be sent: ${it.message}") }
            }
            uiCallback?.onQuickReplyReceived(event)
        }

        override fun onNativeMediaEvent(eventCode: Int) {
            BandMediaManager.handleNativeBandMediaEvent(eventCode, bleClient)
            uiCallback?.onNativeMediaEvent(eventCode)
        }

        override fun onTileEvent(event: BandTileInstaller.BandTileEvent) {
            if (event.tileId == BuiltInTile.Cortana.uuid && event.eventType == BandTileInstaller.TileEventType.Opened) {
                AiAssistantManager.onCortanaTileOpened(applicationContext)
            }
            if (event.tileId == BandMediaManager.MUSIC_TILE_ID) {
                BandMediaManager.onTileEvent(event, bleClient)
            }
            BandHubService.instance?.onTileEventReceived(event)
            uiCallback?.onTileEvent(event)
        }

        override fun onVoiceRecordingStarted() {
            Log.i(TAG, "Voice recording started on Band microphone (firmware native listening active)")
            uiCallback?.onVoiceRecordingStarted()
        }

        override fun onVoiceRecordingData(chunk: ByteArray) {
            uiCallback?.onVoiceRecordingData(chunk)
        }

        override fun onVoiceRecordingCompleted(audioBytes: ByteArray) {
            Log.i(TAG, "Voice recording completed (${audioBytes.size} bytes). Querying AI Assistant...")
            AiAssistantManager.queryAssistantWithAudio(applicationContext, audioBytes)
            uiCallback?.onVoiceRecordingCompleted(audioBytes)
        }

        override fun onVoiceDictationCompleted(audioBytes: ByteArray) {
            Log.i(TAG, "Voice dictation completed (${audioBytes.size} bytes). Transcribing for Band reply...")
            AiAssistantManager.transcribeForDictation(applicationContext, audioBytes)
            uiCallback?.onVoiceDictationCompleted(audioBytes)
        }

        override fun onVoiceRecordingCancelled() {
            Log.i(TAG, "Voice recording cancelled on Band")
            uiCallback?.onVoiceRecordingCancelled()
        }

        override fun onCortanaContext(contextData: ByteArray) {
            uiCallback?.onCortanaContext(contextData)
        }

        override fun onCommandResult(commandName: String, result: CommandResult) {
            uiCallback?.onCommandResult(commandName, result)
        }

        override fun onUnknownCharacteristic(uuid: UUID, data: ByteArray) {
            uiCallback?.onUnknownCharacteristic(uuid, data)
        }

        override fun onError(message: String) {
            Log.e(TAG, "BLE error: $message")
            uiCallback?.onError(message)
        }
    }

    // ── Notification helpers ─────────────────────────────────────────────

    private var lastNotificationText: String? = null
    private var lastNotificationPostTime: Long = 0L

    private fun updateNotification(statusText: String, force: Boolean = false) {
        val now = System.currentTimeMillis()
        if (!force && statusText == lastNotificationText) return
        val isTerminal = statusText.startsWith("Connected") || statusText.startsWith("Disconnected")
        if (!force && !isTerminal && (now - lastNotificationPostTime < 1000L)) {
            return
        }
        lastNotificationText = statusText
        lastNotificationPostTime = now
        try {
            val manager = getSystemService(NotificationManager::class.java)
            manager?.notify(NOTIFICATION_ID, buildNotification(statusText))
        } catch (e: Exception) {
            Log.w(TAG, "Failed to update notification: ${e.message}")
        }
    }

    private fun createNotificationChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val channel = NotificationChannel(
                CHANNEL_ID,
                "Band 2 BLE Connection",
                NotificationManager.IMPORTANCE_LOW
            ).apply {
                description = "Keeps the Bluetooth connection to the Microsoft Band 2 alive"
                setShowBadge(false)
                enableVibration(false)
                enableLights(false)
                setSound(null, null)
            }
            val manager = getSystemService(NotificationManager::class.java)
            manager.createNotificationChannel(channel)
        }
    }

    private fun buildNotification(statusText: String = "BLE service running"): Notification {
        val launchIntent = packageManager.getLaunchIntentForPackage(packageName)?.apply {
            flags = Intent.FLAG_ACTIVITY_SINGLE_TOP
        }
        val pendingIntent = launchIntent?.let {
            val flags = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
                PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
            } else {
                PendingIntent.FLAG_UPDATE_CURRENT
            }
            PendingIntent.getActivity(this, 0, it, flags)
        }

        val builder = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            Notification.Builder(this, CHANNEL_ID)
        } else {
            @Suppress("DEPRECATION")
            Notification.Builder(this)
        }
        @Suppress("DEPRECATION")
        return builder
            .setContentTitle("Microsoft Band 2")
            .setContentText(statusText)
            .setSmallIcon(android.R.drawable.stat_sys_data_bluetooth)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setDefaults(0)
            .apply {
                if (pendingIntent != null) {
                    setContentIntent(pendingIntent)
                }
            }
            .build()
    }
}
