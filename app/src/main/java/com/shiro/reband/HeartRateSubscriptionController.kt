package com.shiro.reband

internal const val HR_CHECKIN_MAX_WINDOW_MS = 35_000L
internal const val HR_CHECKIN_LOCKED_SAMPLES_TARGET = 4
internal const val HR_CHECKIN_INITIAL_DELAY_MS = 15_000L

/**
 * Controls how the phone app samples the Band's optical heart rate sensor in the background.
 * Periodic modes briefly wake HR only when worn, capture a locked reading, and immediately
 * unsubscribe so the optical LED powers off and Bluetooth returns to low-power Sniff mode.
 */
enum class HeartRateCheckInMode(
    val id: String,
    val label: String,
    val shortLabel: String,
    val intervalMs: Long?
) {
    OFF("off", "Off (manual only)", "Off", null),
    EVERY_5_MIN("5m", "Every 5 min", "5m", 5 * 60_000L),
    EVERY_10_MIN("10m", "Every 10 min", "10m", 10 * 60_000L),
    EVERY_15_MIN("15m", "Every 15 min", "15m", 15 * 60_000L),
    EVERY_30_MIN("30m", "Every 30 min", "30m", 30 * 60_000L),
    CONTINUOUS("continuous", "Continuous", "Live", null);

    val isPeriodic: Boolean get() = intervalMs != null
    val isContinuous: Boolean get() = this == CONTINUOUS
    val recordsSleepHeartRate: Boolean get() = this != OFF

    companion object {
        /**
         * Resolves the stored mode, migrating legacy continuous sleep HR capture (`true`)
         * to battery-friendly 10-minute periodic check-ins by default.
         */
        fun fromId(id: String?, legacySleepCaptureEnabled: Boolean = false): HeartRateCheckInMode {
            if (id != null) {
                entries.firstOrNull { it.id == id }?.let { return it }
            }
            return if (legacySleepCaptureEnabled) EVERY_10_MIN else OFF
        }
    }
}

/**
 * Controls how often the app polls Band sensors (steps / wrist contact) in the background
 * for both stock and custom firmware.
 */
enum class BackgroundPollInterval(
    val id: String,
    val label: String,
    val activeMs: Long,
    val idleMs: Long
) {
    OFF("off", "Off", 0L, 0L),
    EVERY_1_MIN("1m", "1m", 60_000L, 5 * 60_000L),
    EVERY_2_MIN("2m", "2m", 2 * 60_000L, 10 * 60_000L),
    EVERY_5_MIN("5m", "5m", 5 * 60_000L, 15 * 60_000L),
    EVERY_15_MIN("15m", "15m", 15 * 60_000L, 30 * 60_000L);

    val isEnabled: Boolean get() = activeMs > 0L

    companion object {
        fun fromId(id: String?): BackgroundPollInterval =
            entries.firstOrNull { it.id == id } ?: EVERY_2_MIN
    }
}

internal fun shouldKeepBackgroundHeartRate(
    mode: HeartRateCheckInMode,
    checkInActive: Boolean
): Boolean = mode.isContinuous || checkInActive

/** Shared HR ownership. Call from the service's main thread with transport callbacks.
 * Desired consumers survive a connection loss; commands wait until initialization finishes.
 */
class HeartRateSubscriptionController(
    private val subscribe: () -> Unit,
    private val unsubscribe: () -> Unit
) {
    private var sleepEnabled = false
    private var healthEnabled = false
    private var checkInActive = false
    private var initialized = false
    private var subscribed = false

    val isRequested: Boolean get() = sleepEnabled || healthEnabled || checkInActive
    val isLiveStreamRequested: Boolean get() = sleepEnabled || healthEnabled

    fun setSleepEnabled(enabled: Boolean) {
        sleepEnabled = enabled
        reconcile()
    }

    fun setHealthEnabled(enabled: Boolean) {
        healthEnabled = enabled
        reconcile()
    }

    fun setCheckInActive(active: Boolean) {
        checkInActive = active
        reconcile()
    }

    fun onConnectionReset() {
        initialized = false
        subscribed = false
        checkInActive = false
    }

    fun onInitializationComplete() {
        initialized = true
        reconcile()
    }

    fun onSubscriptionStartRejected() {
        subscribed = false
    }

    private fun reconcile() {
        if (!initialized || subscribed == isRequested) return
        if (isRequested) subscribe() else unsubscribe()
        subscribed = isRequested
    }
}
