package com.shiro.reband

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Calendar

class BandRemindersTest {

    @Test
    fun sleepNotificationEncodeDecodeRoundTrip() {
        val original = BandReminderSchedule(
            enabled = true,
            hour = 22,
            minute = 45,
            daysMask = 0x1F, // Mon-Fri
            headerText = "Wind Down",
            bodyText = "Get ready for sleep"
        )
        val encoded = BandRemindersCodec.encodeSleepNotification(original)
        assertEquals(BandRemindersCodec.SLEEP_NOTIFICATION_SIZE, encoded.size)
        // Verify bit layout: Mon=bit7..Fri=bit3 -> 0xF8 at offset 14
        assertEquals(0xF8, encoded[14].toInt() and 0xFF)
        assertEquals(22, encoded[0].toInt() and 0xFF)
        assertEquals(45, encoded[1].toInt() and 0xFF)

        val decoded = BandRemindersCodec.decodeSleepNotification(encoded)
        assertTrue(decoded.enabled)
        assertEquals(22, decoded.hour)
        assertEquals(45, decoded.minute)
        assertEquals(0x1F, decoded.daysMask)
        assertEquals("Wind Down", decoded.headerText)
        assertEquals("Get ready for sleep", decoded.bodyText)
    }

    @Test
    fun sleepNotificationDisabledClearsDaysByte() {
        val disabled = BandReminderSchedule(
            enabled = false,
            hour = 23,
            minute = 0,
            daysMask = 0x7F
        )
        val encoded = BandRemindersCodec.encodeSleepNotification(disabled)
        assertEquals(0x00, encoded[14].toInt() and 0xFF)
        val decoded = BandRemindersCodec.decodeSleepNotification(encoded)
        assertFalse(decoded.enabled)
    }

    @Test
    fun lightExposureNotificationEncodeDecodeRoundTrip() {
        val original = BandReminderSchedule(
            enabled = true,
            hour = 11,
            minute = 15,
            daysMask = 0x60, // Sat-Sun (bit 5 & bit 6 -> Band bits 2 & 1 -> 0x06)
            headerText = "Daylight Check",
            bodyText = "Step outside for sun",
            requiredLux = 2500,
            requiredMinutes = 45
        )
        val encoded = BandRemindersCodec.encodeLightExposureNotification(original)
        assertEquals(BandRemindersCodec.LIGHT_NOTIFICATION_SIZE, encoded.size)
        // daysEnabled is at offset 4 (lux) + 2 (mins) + 14 (7*2) = 20
        assertEquals(0x06, encoded[20].toInt() and 0xFF)

        val decoded = BandRemindersCodec.decodeLightExposureNotification(encoded)
        assertTrue(decoded.enabled)
        assertEquals(11, decoded.hour)
        assertEquals(15, decoded.minute)
        assertEquals(0x60, decoded.daysMask)
        assertEquals(2500, decoded.requiredLux)
        assertEquals(45, decoded.requiredMinutes)
        assertEquals("Daylight Check", decoded.headerText)
        assertEquals("Step outside for sun", decoded.bodyText)
    }

    @Test
    fun computeNextTriggerMillis_oneShotTodayAndTomorrow() {
        val nowCal = Calendar.getInstance().apply {
            set(2026, Calendar.DECEMBER, 14, 10, 0, 0) // Monday 10:00
            set(Calendar.MILLISECOND, 0)
        }
        val laterToday = BandCustomAlarm(label = "Lunch", hour = 12, minute = 30, daysMask = 0)
        val nextToday = BandAlarmScheduler.computeNextTriggerMillis(laterToday, nowCal.timeInMillis)
        val resToday = Calendar.getInstance().apply { timeInMillis = nextToday }
        assertEquals(14, resToday.get(Calendar.DAY_OF_MONTH))
        assertEquals(12, resToday.get(Calendar.HOUR_OF_DAY))
        assertEquals(30, resToday.get(Calendar.MINUTE))

        val earlierToday = BandCustomAlarm(label = "Wake", hour = 7, minute = 0, daysMask = 0)
        val nextTomorrow = BandAlarmScheduler.computeNextTriggerMillis(earlierToday, nowCal.timeInMillis)
        val resTomorrow = Calendar.getInstance().apply { timeInMillis = nextTomorrow }
        assertEquals(15, resTomorrow.get(Calendar.DAY_OF_MONTH))
        assertEquals(7, resTomorrow.get(Calendar.HOUR_OF_DAY))
        assertEquals(0, resTomorrow.get(Calendar.MINUTE))
    }

    @Test
    fun computeNextTriggerMillis_weekdayMaskSkipsWeekend() {
        val friEvening = Calendar.getInstance().apply {
            set(2026, Calendar.DECEMBER, 18, 20, 0, 0) // Friday 20:00
            set(Calendar.MILLISECOND, 0)
        }
        val weekdayAlarm = BandCustomAlarm(label = "Work", hour = 7, minute = 30, daysMask = 0x1F)
        val nextMillis = BandAlarmScheduler.computeNextTriggerMillis(weekdayAlarm, friEvening.timeInMillis)
        val nextCal = Calendar.getInstance().apply { timeInMillis = nextMillis }
        assertEquals(Calendar.MONDAY, nextCal.get(Calendar.DAY_OF_WEEK))
        assertEquals(21, nextCal.get(Calendar.DAY_OF_MONTH))
        assertEquals(7, nextCal.get(Calendar.HOUR_OF_DAY))
        assertEquals(30, nextCal.get(Calendar.MINUTE))
    }
}
