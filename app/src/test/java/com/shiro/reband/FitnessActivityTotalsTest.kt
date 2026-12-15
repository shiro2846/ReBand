package com.shiro.reband

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import java.time.LocalDate
import java.time.ZoneOffset

class FitnessActivityTotalsTest {
    private val day = LocalDate.of(2026, 11, 29)
    private val zone = ZoneOffset.UTC
    private val midnight = day.atStartOfDay(zone).toInstant().toEpochMilli()

    @Test fun noWorkoutsTodayLeavesMinutesUnavailable() {
        assertNull(recordedWorkoutMinutes(emptyList(), day, zone))
        assertNull(recordedWorkoutMinutes(listOf(workout(midnight - 3_600_000, 600)), day, zone))
    }

    @Test fun secondsFromTodayAreAddedBeforeRounding() {
        assertEquals(1L, recordedWorkoutMinutes(listOf(
            workout(midnight, 40),
            workout(midnight + 120_000, 40),
            workout(midnight + 86_400_000, 600)
        ), day, zone))
        assertEquals(0L, recordedWorkoutMinutes(listOf(workout(midnight, 40)), day, zone))
    }

    private fun workout(start: Long, durationSeconds: Long) = BandWorkoutSessionEntity(
        sessionId = start.toString(),
        deviceKey = "test-band",
        workoutType = "Running",
        startTime = start,
        endTime = start + durationSeconds * 1_000,
        durationSeconds = durationSeconds
    )
}
