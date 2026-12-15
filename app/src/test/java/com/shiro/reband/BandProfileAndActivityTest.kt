package com.shiro.reband

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate
import java.time.ZoneId
import java.util.UUID

class BandProfileAndActivityTest {

    @Test
    fun profileStructRoundTripsIndependentUnitsAndProfileId() {
        val profileId = UUID.fromString("12345678-9abc-4def-8123-456789abcdef")
        val original = ProfileStruct(
            version = 1,
            lastSync = 638_000_000_000_000_000L,
            profileId = profileId,
            birthday = 630_000_000_000_000_000L,
            weightGrams = 78_500,
            heightMm = 1810,
            gender = 1,
            deviceName = "Shiro Band",
            isMetric = false,
            timeFormat = 1, // 24h despite imperial distance
            dateFormat = 4,
            distanceMetric = false, // miles
            weightMetric = true, // kg
            tempMetric = false, // Fahrenheit
            sizeMetric = true,
            maxHr = 186
        )

        val bytes = original.toBytes()
        assertEquals(ProfileStruct.SIZE, bytes.size)

        // Ensure firmware-critical unit bytes (97..102) are strictly 1 (Imperial) or 2 (Metric), never 0.
        for (i in 97..102) {
            val unitVal = bytes[i].toInt() and 0xFF
            assertTrue("Unit byte at $i must be 1 or 2, got $unitVal", unitVal == 1 || unitVal == 2)
        }
        assertEquals(1, bytes[95].toInt() and 0xFF) // 24h
        assertEquals(2, bytes[97].toInt() and 0xFF) // size metric
        assertEquals(1, bytes[98].toInt() and 0xFF) // distance imperial
        assertEquals(2, bytes[99].toInt() and 0xFF) // weight metric
        assertEquals(1, bytes[102].toInt() and 0xFF) // temp imperial
        assertEquals(0, bytes[103].toInt() and 0xFF) // runDisplayUnits = Local (imperial)
        assertEquals(186, bytes[141].toInt() and 0xFF)

        val parsed = ProfileStruct.parse(bytes)
        assertEquals(profileId, parsed.profileId)
        assertEquals("Shiro Band", parsed.deviceName)
        assertEquals(78_500, parsed.weightGrams)
        assertEquals(1810, parsed.heightMm)
        assertEquals(1, parsed.gender)
        assertFalse(parsed.effectiveDistanceMetric)
        assertTrue(parsed.effectiveWeightMetric)
        assertFalse(parsed.effectiveTempMetric)
        assertTrue(parsed.effectiveUse24HourClock)
        assertEquals(186, parsed.maxHr)
    }

    @Test
    fun userSettingsMergeFromBandProfilePreservesGoalsAndWrist() {
        val local = BandUserSettings(
            displayName = "Old Name",
            wearWrist = BandUserSettings.WRIST_RIGHT,
            stepGoal = 12_500,
            calorieGoal = 2_800
        )
        val bandProfile = BandUserSettings(
            displayName = "Alex",
            heightCm = 172,
            weightKg = 68.0,
            gender = 0,
            distanceMetric = false,
            tempMetric = false,
            weightMetric = false,
            use24HourClock = true,
            profileId = "aaaaaaaa-bbbb-4ccc-8ddd-eeeeeeeeeeee",
            maxHr = 192
        ).toProfileStruct()

        val merged = local.mergeFromBandProfile(bandProfile)
        assertEquals("Alex", merged.displayName)
        assertEquals(172, merged.heightCm)
        assertEquals(68.0, merged.weightKg, 0.01)
        assertFalse(merged.distanceMetric)
        assertFalse(merged.tempMetric)
        assertFalse(merged.weightMetric)
        assertTrue(merged.use24HourClock)
        assertEquals("aaaaaaaa-bbbb-4ccc-8ddd-eeeeeeeeeeee", merged.profileId)
        // Local-only settings preserved
        assertEquals(BandUserSettings.WRIST_RIGHT, merged.wearWrist)
        assertEquals(12_500, merged.stepGoal)
        assertEquals(2_800, merged.calorieGoal)
    }

    @Test
    fun goalTrackerSetEncodesCustomStepAndCalorieGoals() {
        val payload = BandCommands.GoalTrackerSet.payloadBuilder(
            mapOf("steps" to 12_000, "calories" to 2_650)
        )
        assertEquals(76, payload.size)

        fun readInt32Le(offset: Int): Int =
            (payload[offset].toInt() and 0xFF) or
                ((payload[offset + 1].toInt() and 0xFF) shl 8) or
                ((payload[offset + 2].toInt() and 0xFF) shl 16) or
                ((payload[offset + 3].toInt() and 0xFF) shl 24)

        assertEquals(1, readInt32Le(0)) // Version
        assertEquals(1, readInt32Le(4)) // Steps enabled
        assertEquals(1, readInt32Le(8)) // Calories enabled
        assertEquals(0, readInt32Le(12)) // Distance disabled
        assertEquals(0, readInt32Le(16)) // Floors disabled
        assertEquals(12_000, readInt32Le(36))
        assertEquals(2_650, readInt32Le(40))
    }

    @Test
    fun unitFormatterFormatsMetricAndImperialAccurately() {
        assertEquals("5.00 km", BandUnitFormatter.formatDistance(5.0, distanceMetric = true))
        assertEquals("3.11 mi", BandUnitFormatter.formatDistance(5.0, distanceMetric = false))
        assertEquals("100 m", BandUnitFormatter.formatElevation(100.0, distanceMetric = true))
        assertEquals("328 ft", BandUnitFormatter.formatElevation(100.0, distanceMetric = false))
        assertEquals("33.5°C", BandUnitFormatter.formatTemperature(33.5, tempMetric = true))
        assertEquals("92.3°F", BandUnitFormatter.formatTemperature(33.5, tempMetric = false))
        assertEquals("+0.50°C", BandUnitFormatter.formatTemperatureDelta(0.5, tempMetric = true))
        assertEquals("+0.90°F", BandUnitFormatter.formatTemperatureDelta(0.5, tempMetric = false))
        assertEquals("70 kg", BandUnitFormatter.formatWeight(70.0, weightMetric = true))
        assertEquals("154 lb", BandUnitFormatter.formatWeight(70.0, weightMetric = false))
        assertEquals("175 cm", BandUnitFormatter.formatHeight(175, weightMetric = true))
        assertEquals("5'9\"", BandUnitFormatter.formatHeight(175, weightMetric = false))
    }

    @Test
    fun computeDailyActivityHistoryMergesLiveArchivedAndWorkouts() {
        val zone = ZoneId.of("UTC")
        val today = LocalDate.of(2026, 12, 1)
        fun ts(dayOffset: Long, hour: Int): Long =
            today.plusDays(dayOffset).atTime(hour, 0).atZone(zone).toInstant().toEpochMilli()

        val stepRecords = listOf(
            // 2 days ago: live rows (archiveKey == null) where totalSteps is daily total
            StepRecord(timestamp = ts(-2, 9), totalSteps = 2_100, archiveKey = null, deviceKey = "band"),
            StepRecord(timestamp = ts(-2, 21), totalSteps = 8_450, archiveKey = null, deviceKey = "band"),
            // Yesterday: archived cumulative Band counter (archiveKey != null) -> delta = 56_200 - 50_000 = 6_200
            StepRecord(timestamp = ts(-1, 8), totalSteps = 50_000, archiveKey = "arch_1", deviceKey = "band"),
            StepRecord(timestamp = ts(-1, 20), totalSteps = 56_200, archiveKey = "arch_2", deviceKey = "band"),
            // Today: older DB row overridden by fresher live reading
            StepRecord(timestamp = ts(0, 10), totalSteps = 3_000, archiveKey = null, deviceKey = "band")
        )

        val workouts = listOf(
            BandWorkoutSessionEntity(
                sessionId = "workout-1",
                deviceKey = "band",
                startTime = ts(-1, 18),
                endTime = ts(-1, 18) + 1_800_000L,
                durationSeconds = 1_800L,
                workoutType = "Run",
                caloriesBurned = 320,
                distanceMeters = 5_000.0,
                avgHeartRate = 152,
                maxHeartRate = 175
            )
        )

        val history = computeDailyActivityHistory(
            stepRecords = stepRecords,
            workouts = workouts,
            liveTodaySteps = 4_920L,
            today = today,
            zone = zone,
            days = 7
        )

        assertEquals(7, history.size)
        assertEquals(today.minusDays(6), history.first().date)
        assertEquals(today, history.last().date)
        assertEquals(0L, history[0].steps)
        assertEquals(8_450L, history[4].steps) // -2d
        assertEquals(6_200L, history[5].steps) // -1d
        assertEquals(30, history[5].workoutMinutes)
        assertEquals(320, history[5].workoutCalories)
        assertEquals(4_920L, history[6].steps) // today live override
    }
}
