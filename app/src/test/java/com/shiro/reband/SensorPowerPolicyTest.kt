package com.shiro.reband

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SensorPowerPolicyTest {

    private val daily = setOf(
        BandSensor.PedometerWithDailyValues,
        BandSensor.CaloriesWithDailyValues,
        BandSensor.DistanceWithDailyValues,
        BandSensor.ElevationWithDailyValues,
        BandSensor.DeviceContact
    )

    @Test
    fun backgroundIdleStreamsZeroSensors() {
        val desired = computeDesiredSensors(
            isForeground = false,
            dailySensors = daily,
            manualSensors = setOf(BandSensor.HeartRate, BandSensor.Accelerometer128MS),
            keepBackgroundHeartRate = false,
            hubSensors = emptySet(),
            hubStreamsPaused = false
        )
        assertTrue(desired.isEmpty())
    }

    @Test
    fun backgroundKeepsOnlyHeartRateWhenSleepCaptureEnabled() {
        val desired = computeDesiredSensors(
            isForeground = false,
            dailySensors = daily,
            manualSensors = setOf(BandSensor.HeartRate, BandSensor.Barometer),
            keepBackgroundHeartRate = true,
            hubSensors = emptySet(),
            hubStreamsPaused = false
        )
        assertEquals(setOf(BandSensor.HeartRate), desired)
    }

    @Test
    fun screenOffPauseStopsExternalHubStreamsInBackground() {
        val hub = setOf(BandSensor.HeartRate, BandSensor.PedometerWithDailyValues)

        val unpaused = computeDesiredSensors(
            isForeground = false,
            dailySensors = daily,
            manualSensors = emptySet(),
            keepBackgroundHeartRate = false,
            hubSensors = hub,
            hubStreamsPaused = false
        )
        assertEquals(hub, unpaused)

        val paused = computeDesiredSensors(
            isForeground = false,
            dailySensors = daily,
            manualSensors = emptySet(),
            keepBackgroundHeartRate = false,
            hubSensors = hub,
            hubStreamsPaused = true
        )
        assertTrue(paused.isEmpty())
    }

    @Test
    fun foregroundRestoresDailyManualAndActiveHubSensors() {
        val manual = setOf(BandSensor.SkinTemperature)
        val hub = setOf(BandSensor.HeartRate)
        val desired = computeDesiredSensors(
            isForeground = true,
            dailySensors = daily,
            manualSensors = manual,
            keepBackgroundHeartRate = false,
            hubSensors = hub,
            hubStreamsPaused = false
        )
        assertEquals(daily + manual + hub, desired)
    }

    @Test
    fun periodicCheckInOnlyKeepsBackgroundHeartRateDuringActiveWindow() {
        assertFalse(shouldKeepBackgroundHeartRate(HeartRateCheckInMode.OFF, checkInActive = false))
        assertFalse(shouldKeepBackgroundHeartRate(HeartRateCheckInMode.EVERY_10_MIN, checkInActive = false))
        assertTrue(shouldKeepBackgroundHeartRate(HeartRateCheckInMode.EVERY_10_MIN, checkInActive = true))
        assertTrue(shouldKeepBackgroundHeartRate(HeartRateCheckInMode.CONTINUOUS, checkInActive = false))

        val idleBetweenCheckIns = computeDesiredSensors(
            isForeground = false,
            dailySensors = daily,
            manualSensors = setOf(BandSensor.HeartRate),
            keepBackgroundHeartRate = shouldKeepBackgroundHeartRate(HeartRateCheckInMode.EVERY_10_MIN, checkInActive = false),
            hubSensors = emptySet(),
            hubStreamsPaused = true
        )
        assertTrue(idleBetweenCheckIns.isEmpty())

        val duringCheckIn = computeDesiredSensors(
            isForeground = false,
            dailySensors = daily,
            manualSensors = setOf(BandSensor.HeartRate),
            keepBackgroundHeartRate = shouldKeepBackgroundHeartRate(HeartRateCheckInMode.EVERY_10_MIN, checkInActive = true),
            hubSensors = emptySet(),
            hubStreamsPaused = true
        )
        assertEquals(setOf(BandSensor.HeartRate), duringCheckIn)
    }

    @Test
    fun stepCheckInBacksOffWhenStationaryAndSpeedsUpWhenWalking() {
        assertEquals(HUB_STEP_CHECKIN_ACTIVE_MS, nextHubStepCheckInDelayMs(stepsChanged = true, consecutiveUnchanged = 0))
        assertEquals(HUB_STEP_CHECKIN_ACTIVE_MS, nextHubStepCheckInDelayMs(stepsChanged = false, consecutiveUnchanged = 1))
        assertEquals(HUB_STEP_CHECKIN_IDLE_MS, nextHubStepCheckInDelayMs(stepsChanged = false, consecutiveUnchanged = 2))
        assertEquals(HUB_STEP_CHECKIN_IDLE_MS, nextHubStepCheckInDelayMs(stepsChanged = false, consecutiveUnchanged = 10))
        assertEquals(HUB_STEP_CHECKIN_ACTIVE_MS, nextHubStepCheckInDelayMs(stepsChanged = true, consecutiveUnchanged = 0))
    }
}
