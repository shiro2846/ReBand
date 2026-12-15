package com.shiro.reband

import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import android.os.SystemClock
import kotlinx.coroutines.flow.MutableStateFlow
import java.time.LocalTime
import java.time.format.DateTimeFormatter

/** Owned by the BLE service, independent of the Sleep tab lifecycle. */
internal class SleepMonitor(private val context: BandBleService) {
    data class State(
        val address: String? = null,
        val enabled: Boolean = false,
        val status: String = "",
        val lastEvent: String = "",
        val traceSupported: Boolean = false,
        val tracing: Boolean = false,
        val trace: String = "",
        val onWristSupported: Boolean = false,
        val onWristEnabled: Boolean = false,
        val onWristAllowDaytime: Boolean = false,
        val onWristStartEpochs: Int = 30,
        val onWristStopEpochs: Int = 10,
        val onWristStatus: String = ""
    )

    val state = MutableStateFlow(State())
    private val handler = Handler(Looper.getMainLooper())
    private val prefs get() = BandBleService.getPrefs(context)
    private var client: Band2BleClient? = null
    private var generation = 0L
    private var traceGeneration = 0L
    private var detector = LiveSleepDetector()
    private val clock = DateTimeFormatter.ofPattern("HH:mm")
    private var lastScreen: Int? = null

    fun attach(band: Band2BleClient) {
        val address = band.connectedDevice?.address ?: return
        if (client === band && state.value.address == address) return
        detach()
        client = band
        val version = BandMeTileCustom.parseVersionQuad(band.firmwareVersion)
        val isEnvoy = band.bandClass == BandClass.ENVOY
        val onWristSupported = isEnvoy && BandMeTileCustom.supportsOnWristAutoSleep(band.firmwareVersion)
        val savedOnWrist = prefs.getBoolean("sleep_onwrist_$address", false)
        val savedDaytime = prefs.getBoolean("sleep_onwrist_daytime_$address", false)
        val savedStartEp = prefs.getInt("sleep_onwrist_start_ep_$address", 30).coerceIn(10, 120)
        val savedStopEp = prefs.getInt("sleep_onwrist_stop_ep_$address", 10).coerceIn(4, 60)
        state.value = State(
            address = address,
            enabled = prefs.getBoolean("sleep_preview_$address", false),
            lastEvent = prefs.getString("sleep_event_$address", "").orEmpty(),
            traceSupported = isEnvoy && version != null &&
                BandMeTileCustom.compareVersionQuads(version, intArrayOf(2, 0, 5202, 17)) >= 0,
            onWristSupported = onWristSupported,
            onWristEnabled = savedOnWrist,
            onWristAllowDaytime = savedDaytime,
            onWristStartEpochs = savedStartEp,
            onWristStopEpochs = savedStopEp
        )
        if (onWristSupported) {
            // Re-apply saved preference to SRAM after reboot/reconnect and read live status.
            band.setCustomAutoSleep(
                enabled = savedOnWrist,
                allowDaytime = savedDaytime,
                startEpochs = savedStartEp,
                stopEpochs = savedStopEp
            ) { res ->
                res.onSuccess { st ->
                    if (client === band && state.value.address == address) {
                        state.value = state.value.copy(
                            onWristEnabled = st.enabled,
                            onWristAllowDaytime = st.allowDaytime,
                            onWristStartEpochs = st.startEpochs,
                            onWristStopEpochs = st.stopEpochs,
                            onWristStatus = formatOnWristStatus(st)
                        )
                    }
                }
            }
        }
        if (state.value.enabled) schedule(5000)
    }

    fun detach() {
        generation++
        traceGeneration++
        handler.removeCallbacksAndMessages(null)
        client = null
        detector = LiveSleepDetector()
        state.value = State()
    }

    fun enable(enabled: Boolean) {
        val address = state.value.address ?: return
        generation++
        detector = LiveSleepDetector()
        handler.removeCallbacks(sample)
        prefs.edit().putBoolean("sleep_preview_$address", enabled).apply()
        state.value = state.value.copy(enabled = enabled, status = "")
        if (enabled) schedule(0)
    }

    fun enableOnWristAutoSleep(enabled: Boolean) {
        val cur = state.value
        configureOnWristAutoSleep(
            enabled = enabled,
            allowDaytime = cur.onWristAllowDaytime,
            startEpochs = cur.onWristStartEpochs,
            stopEpochs = cur.onWristStopEpochs
        )
    }

    fun configureOnWristAutoSleep(
        enabled: Boolean,
        allowDaytime: Boolean,
        startEpochs: Int,
        stopEpochs: Int
    ) {
        val band = client ?: return
        val address = state.value.address ?: return
        if (!state.value.onWristSupported) return
        val clampedStart = startEpochs.coerceIn(10, 120)
        val clampedStop = stopEpochs.coerceIn(4, 60)
        prefs.edit()
            .putBoolean("sleep_onwrist_$address", enabled)
            .putBoolean("sleep_onwrist_daytime_$address", allowDaytime)
            .putInt("sleep_onwrist_start_ep_$address", clampedStart)
            .putInt("sleep_onwrist_stop_ep_$address", clampedStop)
            .apply()
        state.value = state.value.copy(
            onWristEnabled = enabled,
            onWristAllowDaytime = allowDaytime,
            onWristStartEpochs = clampedStart,
            onWristStopEpochs = clampedStop,
            onWristStatus = "Updating Band…"
        )
        band.setCustomAutoSleep(
            enabled = enabled,
            allowDaytime = allowDaytime,
            startEpochs = clampedStart,
            stopEpochs = clampedStop
        ) { res ->
            if (client !== band || state.value.address != address) return@setCustomAutoSleep
            state.value = res.fold(
                onSuccess = { st ->
                    state.value.copy(
                        onWristEnabled = st.enabled,
                        onWristAllowDaytime = st.allowDaytime,
                        onWristStartEpochs = st.startEpochs,
                        onWristStopEpochs = st.stopEpochs,
                        onWristStatus = formatOnWristStatus(st)
                    )
                },
                onFailure = { e -> state.value.copy(onWristStatus = "Update failed: ${e.message}") }
            )
        }
    }

    fun refreshOnWristAutoSleep() {
        val band = client ?: return
        val address = state.value.address ?: return
        if (!state.value.onWristSupported) return
        band.getCustomAutoSleep { res ->
            if (client !== band || state.value.address != address) return@getCustomAutoSleep
            res.onSuccess { st ->
                state.value = state.value.copy(onWristEnabled = st.enabled, onWristStatus = formatOnWristStatus(st))
            }
        }
    }

    private fun formatOnWristStatus(st: BandMeTileCustom.AutoSleepStatus): String = buildString {
        append(
            when {
                st.isSleeping && st.autoOwned -> "Auto-sleep recording"
                st.isSleeping -> "Manual sleep active"
                st.offWrist -> "Off wrist"
                st.enabled -> "Monitoring on-wrist"
                else -> "Off"
            }
        )
        if (st.autoStarts > 0 || st.autoStops > 0) {
            append(" · ${st.autoStarts} starts / ${st.autoStops} stops")
        }
    }

    fun phoneActive() = detector.phoneActive()

    private fun schedule(ms: Long) = handler.postDelayed(sample, ms)
    private val sample = Runnable { poll() }

    private fun poll() {
        val band = client ?: return
        val address = state.value.address ?: return
        val token = generation
        fun valid() = token == generation && band === client && state.value.enabled &&
            band.isReadyForOperations() && band.connectedDevice?.address == address
        if (!valid()) return
        // Avoid radio traffic during the day unless following a possible sleep period.
        if (!detector.monitoring && LocalTime.now().hour in 7..20) {
            detector = LiveSleepDetector()
            state.value = state.value.copy(status = "Waiting until 9 PM")
            schedule(LiveSleepDetector.SAMPLE_MS)
            return
        }
        fun record(worn: Boolean?, steps: Long?) {
            if (!valid()) return
            val now = LocalTime.now()
            val interactive = context.getSystemService(PowerManager::class.java)?.isInteractive != false
            val signal = detector.observe(SystemClock.elapsedRealtime(), now.hour, worn, steps, interactive)
            val status = when (signal) {
                LiveSleepDetector.Signal.UNKNOWN -> if (worn == false) "Off wrist" else "Waiting for readings"
                LiveSleepDetector.Signal.AWAKE -> "Waiting for quiet time"
                LiveSleepDetector.Signal.QUIET -> "Checking for sustained stillness"
                LiveSleepDetector.Signal.START, LiveSleepDetector.Signal.MONITORING -> "Possible sleep"
                LiveSleepDetector.Signal.STOP -> "Possible wake"
            }
            val event = when (signal) {
                LiveSleepDetector.Signal.START -> "Suggested start · ${java.time.LocalDate.now()} ${now.format(clock)}"
                LiveSleepDetector.Signal.STOP -> "Suggested stop · ${java.time.LocalDate.now()} ${now.format(clock)}"
                else -> null
            }
            val history = if (event == null) state.value.lastEvent else
                (state.value.lastEvent.lines().filter { it.isNotBlank() } + event).takeLast(2).joinToString("\n")
            if (event != null) prefs.edit().putString("sleep_event_$address", history).apply()
            state.value = state.value.copy(status = "$status · ${now.format(clock)}", lastEvent = history)
            schedule(LiveSleepDetector.SAMPLE_MS)
        }
        band.fetchDeviceContactOnce { contact ->
            if (!valid()) return@fetchDeviceContactOnce
            if (contact?.isWorn != true) {
                record(contact?.isWorn, null)
            } else {
                band.fetchStepsOnce { reading ->
                    val live = context.latestStepReading
                        ?.takeIf { System.currentTimeMillis() - it.timestamp in 0..15_000L }
                    record(true, (reading ?: live)?.totalSteps)
                }
            }
        }
    }

    /** User-initiated, short read-only capture. No screen navigation. */
    fun toggleTrace() {
        val band = client ?: return
        if (!state.value.traceSupported) return
        val token = ++traceGeneration
        if (state.value.tracing) {
            state.value = state.value.copy(tracing = false)
            return
        }
        val end = SystemClock.elapsedRealtime() + 180_000L
        lastScreen = null
        state.value = state.value.copy(tracing = true, trace = "")
        fun read() {
            if (token != traceGeneration) return
            if (!band.isReadyForOperations() || band.connectedDevice?.address != state.value.address ||
                SystemClock.elapsedRealtime() >= end) {
                state.value = state.value.copy(tracing = false)
                return
            }
            band.sendCommand(BandCommands.FireballUIGetScreenId) { result ->
                if (token != traceGeneration) return@sendCommand
                val id = (result as? CommandResult.Success)?.value as? Int
                if (id == null) {
                    state.value = state.value.copy(tracing = false, trace = state.value.trace + " · Read failed")
                    return@sendCommand
                }
                if (id != lastScreen) {
                    val history = (state.value.trace.split(" → ").filter { it.isNotEmpty() } + id.toString()).takeLast(20)
                    state.value = state.value.copy(trace = history.joinToString(" → "))
                    lastScreen = id
                }
                handler.postDelayed({ read() }, 1500L)
            }
        }
        read()
    }
}
