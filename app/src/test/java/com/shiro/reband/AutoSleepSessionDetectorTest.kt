package com.shiro.reband

import org.junit.Assert.*
import org.junit.Test
import java.time.ZoneId
import java.time.ZonedDateTime

class AutoSleepSessionDetectorTest {

    private val utc = ZoneId.of("UTC")

    private fun obs(
        seq: Long,
        ts: Long,
        hr: Int? = null,
        stepDelta: Int? = 0,
        tempC: Double? = 32.5
    ) = BandRawObservationEntity(
        deviceKey = "band-1",
        sequenceId = seq,
        streamTag = 0x80,
        sampleIndexInSequence = 0,
        timestamp = ts,
        heartRateBpm = hr,
        stepDelta = stepDelta,
        skinTempCelsius = tempC
    )

    @Test
    fun detectsOvernightSleepFromBackgroundLog() {
        val base = ZonedDateTime.of(2026, 12, 13, 22, 0, 0, 0, utc).toInstant().toEpochMilli()
        val list = mutableListOf<BandRawObservationEntity>()
        var seq = 1L
        // 22:00..23:00 awake walking
        for (m in 0 until 60 step 5) {
            list.add(obs(seq++, base + m * 60_000L, hr = 86, stepDelta = 120))
        }
        // 23:00..06:00 asleep (7 hours, 10-min background HR cadence, worn skin temp, 0 steps)
        for (m in 60 until 480 step 10) {
            list.add(obs(seq++, base + m * 60_000L, hr = 56 + (m % 5), stepDelta = 0))
        }
        // 06:00..07:00 awake walking
        for (m in 480 until 540 step 5) {
            list.add(obs(seq++, base + m * 60_000L, hr = 88, stepDelta = 150))
        }

        val sessions = AutoSleepSessionDetector.detectSessions("band-1", list, zone = utc)
        assertEquals("Expected 1 auto-detected night session", 1, sessions.size)
        val s = sessions.first()
        assertTrue(s.isAutoDetected)
        assertEquals(AutoSleepSessionDetector.AUTO_DETECTED_SLEEP_SOURCE, s.summarySource)
        assertTrue(isVerifiedSleepSession(s))
        assertEquals("Auto-detected from Band log", sleepSummarySourceLabel(s))
        assertTrue("Expected ~7h duration, got ${s.durationMinutes} min", s.durationMinutes in 400..440)
        assertTrue("Expected resting HR ~56, got ${s.restingHeartRate}", s.restingHeartRate in 50..65)
    }

    @Test
    fun rejectsOffWristNightstandMotionlessness() {
        val base = ZonedDateTime.of(2026, 12, 13, 23, 0, 0, 0, utc).toInstant().toEpochMilli()
        val list = (0 until 420 step 10).mapIndexed { i, m ->
            obs(i.toLong(), base + m * 60_000L, hr = null, stepDelta = 0, tempC = 22.0)
        }
        val sessions = AutoSleepSessionDetector.detectSessions("band-1", list, zone = utc)
        assertTrue("Off-wrist Band must never trigger auto-sleep", sessions.isEmpty())
    }

    @Test
    fun skipsWindowOverlappingManualFirmwareSession() {
        val base = ZonedDateTime.of(2026, 12, 13, 23, 0, 0, 0, utc).toInstant().toEpochMilli()
        val list = (0 until 420 step 10).mapIndexed { i, m ->
            obs(i.toLong(), base + m * 60_000L, hr = 58, stepDelta = 0)
        }
        val manual = BandSleepSessionEntity(
            deviceKey = "band-1",
            startTime = base,
            endTime = base + 420L * 60_000L,
            durationSeconds = 420L * 60L,
            timesWokeUp = 1,
            timeAwakeSeconds = 600,
            timeAsleepSeconds = 410L * 60L,
            caloriesBurned = 450,
            restingHeartRate = 57,
            timeToFallAsleepSeconds = 600,
            feeling = "GOOD",
            summarySource = "FIRMWARE_SUMMARY"
        )
        val sessions = AutoSleepSessionDetector.detectSessions("band-1", list, existingSessions = listOf(manual), zone = utc)
        assertTrue("Must not create auto-sleep overlapping a manual session", sessions.isEmpty())
    }

    @Test
    fun ignoresShortDaytimeSitting() {
        val base = ZonedDateTime.of(2026, 12, 14, 14, 0, 0, 0, utc).toInstant().toEpochMilli()
        val list = (0 until 60 step 5).mapIndexed { i, m ->
            obs(i.toLong(), base + m * 60_000L, hr = 64, stepDelta = 0)
        }
        val sessions = AutoSleepSessionDetector.detectSessions("band-1", list, zone = utc)
        assertTrue("Short daytime stillness must not trigger auto-sleep", sessions.isEmpty())
    }
}
