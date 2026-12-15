package com.shiro.reband

import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class WorkoutArchiveRegressionTest {
    private val start = 1_700_000_000_000L

    @Test fun markerAndSummaryWithinOneSecondKeepOneBikeRide() {
        val log = ByteArrayOutputStream().apply {
            timestamp(start)
            marker(1)
            record(0x80, byteArrayOf(100, 7))
            record(0xA4, byteArrayOf())
            marker(2)
            summary(start + 500L, calories = 95)
        }

        val parsed = SensorLogParser.parse(log.toByteArray(), "band")
        val ride = parsed.workouts.single()
        assertEquals("Biking", ride.workoutType)
        assertEquals(95, ride.caloriesBurned)
        assertEquals(60L, ride.durationSeconds)
        assertEquals(start, ride.startTime)
        assertTrue(ride.endTime >= ride.startTime + 60_000L)
        assertEquals(100, parsed.trackpoints.getValue(ride.sessionId).single().heartRateBpm)
        assertEquals(mapOf("band_${start + 500L}" to ride.sessionId), parsed.workoutSummaryAliases)
    }

    @Test fun matchingSummaryCanCompleteAWorkoutWithoutEndMarker() {
        val log = ByteArrayOutputStream().apply {
            timestamp(start)
            marker(1)
            summary(start + 500L, calories = 95)
        }

        val ride = SensorLogParser.parse(log.toByteArray(), "band").workouts.single()
        assertEquals("Biking", ride.workoutType)
        assertEquals(95, ride.caloriesBurned)
    }

    @Test fun startAndPauseWithoutCompletionDoNotCreateWorkoutsOrTrackpoints() {
        val log = ByteArrayOutputStream().apply {
            timestamp(start)
            marker(1)
            record(0x80, byteArrayOf(100, 7))
            record(0xA4, byteArrayOf())
            marker(4)
        }

        val parsed = SensorLogParser.parse(log.toByteArray(), "band")
        assertTrue(parsed.workouts.isEmpty())
        assertTrue(parsed.trackpoints.isEmpty())
        assertEquals(setOf("band_$start"), parsed.unconfirmedWorkoutIds)
    }

    @Test fun laterStartDoesNotCompleteAnAbandonedWorkout() {
        val later = start + 3_600_000L
        val log = ByteArrayOutputStream().apply {
            timestamp(start)
            marker(1)
            record(0x0F, byteArrayOf(1, 0, 0, 0))
            timestamp(later)
            marker(1)
            record(0xA4, byteArrayOf())
            marker(2)
        }

        val parsed = SensorLogParser.parse(log.toByteArray(), "band")
        assertEquals(later, parsed.workouts.single().startTime)
        assertEquals(setOf("band_$start"), parsed.unconfirmedWorkoutIds)
    }

    @Test fun summaryWithoutStartCanUseThePrecedingEndedMarker() {
        val log = ByteArrayOutputStream().apply {
            timestamp(start)
            marker(1)
            record(0xA4, byteArrayOf())
            marker(2)
            summary(0L, calories = 95)
        }

        val parsed = SensorLogParser.parse(log.toByteArray(), "band")
        val ride = parsed.workouts.single()
        assertEquals("Biking", ride.workoutType)
        assertEquals(95, ride.caloriesBurned)
        assertTrue(parsed.workoutSummaryAliases.isEmpty())
    }

    @Test fun closeSummariesCannotBothClaimTheSameMarker() {
        val log = ByteArrayOutputStream().apply {
            timestamp(start)
            marker(1)
            record(0xA4, byteArrayOf())
            marker(2)
            summary(start + 250L, calories = 95)
            summary(start + 500L, calories = 23)
        }

        val parsed = SensorLogParser.parse(log.toByteArray(), "band")
        assertEquals(mapOf(start to 95, start + 500L to 23),
            parsed.workouts.associate { it.startTime to it.caloriesBurned })
        assertEquals(mapOf("band_${start + 250L}" to "band_$start"), parsed.workoutSummaryAliases)
    }

    @Test fun summaryDoesNotChooseBetweenTwoCloseMarkers() {
        val later = start + 750L
        val summaryStart = start + 500L
        val log = ByteArrayOutputStream().apply {
            timestamp(start)
            marker(1)
            marker(2)
            record(0x0F, byteArrayOf(1, 0, 0, 0))
            timestamp(later)
            marker(1)
            summary(summaryStart, calories = 95)
        }

        val parsed = SensorLogParser.parse(log.toByteArray(), "band")
        assertEquals(mapOf(start to 0, summaryStart to 95), parsed.workouts.associate { it.startTime to it.caloriesBurned })
        assertEquals(setOf("band_$later"), parsed.unconfirmedWorkoutIds)
        assertTrue(parsed.workoutSummaryAliases.isEmpty())
    }

    @Test fun exactSummaryWinsOverEarlierApproximateCandidate() {
        val log = ByteArrayOutputStream().apply {
            timestamp(start)
            marker(1)
            record(0xA4, byteArrayOf())
            marker(2)
            summary(start + 250L, calories = 23)
            summary(start, calories = 95)
        }

        val parsed = SensorLogParser.parse(log.toByteArray(), "band")
        assertEquals(mapOf(start to 95, start + 250L to 23),
            parsed.workouts.associate { it.startTime to it.caloriesBurned })
        assertTrue(parsed.workoutSummaryAliases.isEmpty())
    }

    @Test fun summariesWithDifferentStartsKeepTheirOwnMeasurements() {
        val second = start + 500L
        val log = ByteArrayOutputStream().apply {
            summary(start, calories = 10)
            summary(second, calories = 99)
        }

        val sessions = SensorLogParser.parse(log.toByteArray(), "band").workouts
        assertEquals(mapOf(start to 10, second to 99), sessions.associate { it.startTime to it.caloriesBurned })
    }

    private fun ByteArrayOutputStream.timestamp(time: Long) {
        record(0x00, ByteBuffer.allocate(8).order(ByteOrder.LITTLE_ENDIAN)
            .putLong(BandTimeUtil.toFileTimeTicks(time)).array())
    }

    private fun ByteArrayOutputStream.marker(action: Byte) = record(0xD0, byteArrayOf(action, 6, 0))

    private fun ByteArrayOutputStream.summary(startTime: Long, calories: Int) {
        val payload = ByteBuffer.allocate(54).order(ByteOrder.LITTLE_ENDIAN)
            .putLong(if (startTime > 0) BandTimeUtil.toFileTimeTicks(startTime) else 0L)
            .putInt(10, 60_000).putInt(26, calories).array()
        record(0xA1, payload)
    }

    private fun ByteArrayOutputStream.record(tag: Int, payload: ByteArray) {
        write(tag)
        write(payload.size)
        write(payload)
    }
}
