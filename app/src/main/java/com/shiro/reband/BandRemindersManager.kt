package com.shiro.reband

import android.app.AlarmManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.util.Log
import org.json.JSONArray
import org.json.JSONObject
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.Calendar
import java.util.UUID

/**
 * Day index matching Microsoft Band DailyNotification:
 *   0 = Mon, 1 = Tue, 2 = Wed, 3 = Thu, 4 = Fri, 5 = Sat, 6 = Sun
 */
data class BandReminderSchedule(
    val enabled: Boolean = false,
    val hour: Int = 22,
    val minute: Int = 30,
    val daysMask: Int = 0x7F, // bit 0 = Mon .. bit 6 = Sun
    val headerText: String = "Bedtime Reminder",
    val bodyText: String = "Time to wind down for sleep",
    val requiredLux: Int = 1000,       // LightExposureNotification only
    val requiredMinutes: Int = 30      // LightExposureNotification only
) {
    fun isDayEnabled(dayIndexMonZero: Int): Boolean = ((daysMask shr dayIndexMonZero) and 1) != 0

    fun formattedTime(): String {
        val h12 = when {
            hour == 0 -> 12
            hour > 12 -> hour - 12
            else -> hour
        }
        val amPm = if (hour < 12) "AM" else "PM"
        return "%d:%02d %s".format(h12, minute, amPm)
    }
}

/**
 * Custom phone-scheduled wrist alarm/reminder that buzzes the Band with a haptic dialog
 * when triggered via Android AlarmManager.
 */
data class BandCustomAlarm(
    val id: String = UUID.randomUUID().toString(),
    val label: String = "Band Alarm",
    val hour: Int = 7,
    val minute: Int = 0,
    val daysMask: Int = 0x1F, // Mon-Fri default (bit 0 = Mon .. bit 6 = Sun); 0 = one-shot
    val enabled: Boolean = true
) {
    fun formattedTime(): String {
        val h12 = when {
            hour == 0 -> 12
            hour > 12 -> hour - 12
            else -> hour
        }
        val amPm = if (hour < 12) "AM" else "PM"
        return "%d:%02d %s".format(h12, minute, amPm)
    }

    fun daysSummary(): String {
        if (daysMask == 0) return "Once"
        if (daysMask == 0x7F) return "Every day"
        if (daysMask == 0x1F) return "Weekdays"
        if (daysMask == 0x60) return "Weekends"
        val names = listOf("Mon", "Tue", "Wed", "Thu", "Fri", "Sat", "Sun")
        return (0..6).filter { ((daysMask shr it) and 1) != 0 }.joinToString(", ") { names[it] }
    }
}

/**
 * Exact binary codecs matching Microsoft Health's SleepNotification (264 bytes)
 * and LightExposureNotification (271 bytes) structs.
 */
object BandRemindersCodec {

    const val SLEEP_NOTIFICATION_SIZE = 264
    const val LIGHT_NOTIFICATION_SIZE = 271

    private fun toBandDaysByte(daysMaskMonBit0: Int): Byte {
        // Microsoft Band packs Mon in bit 7 (0x80) down to Sun in bit 1 (0x02)
        var out = 0
        var bit = 128
        for (day in 0..6) {
            if (((daysMaskMonBit0 shr day) and 1) != 0) {
                out = out or bit
            }
            bit = bit ushr 1
        }
        return out.toByte()
    }

    private fun fromBandDaysByte(bandByte: Byte): Int {
        val v = bandByte.toInt() and 0xFF
        var mask = 0
        var bit = 128
        for (day in 0..6) {
            if ((v and bit) == bit) {
                mask = mask or (1 shl day)
            }
            bit = bit ushr 1
        }
        return mask
    }

    private fun putUtf16Fixed(buf: ByteBuffer, text: String, maxBytes: Int) {
        val start = buf.position()
        val maxChars = (maxBytes / 2) - 1
        val trimmed = text.trim().take(maxChars)
        val raw = trimmed.toByteArray(Charsets.UTF_16LE)
        buf.put(raw, 0, minOf(raw.size, maxBytes))
        buf.position(start + maxBytes)
    }

    private fun readUtf16Fixed(buf: ByteBuffer, maxBytes: Int): String {
        val raw = ByteArray(maxBytes)
        buf.get(raw)
        return String(raw, Charsets.UTF_16LE).substringBefore('\u0000').trim()
    }

    fun encodeSleepNotification(schedule: BandReminderSchedule): ByteArray {
        val buf = ByteBuffer.allocate(SLEEP_NOTIFICATION_SIZE).order(ByteOrder.LITTLE_ENDIAN)
        val h = schedule.hour.coerceIn(0, 23).toByte()
        val m = schedule.minute.coerceIn(0, 59).toByte()
        repeat(7) {
            buf.put(h)
            buf.put(m)
        }
        buf.put(toBandDaysByte(if (schedule.enabled) schedule.daysMask else 0))
        buf.put(0.toByte()) // padding
        putUtf16Fixed(buf, schedule.headerText.ifBlank { "Bedtime Reminder" }, 160)
        putUtf16Fixed(buf, schedule.bodyText.ifBlank { "Time for bed" }, 80)
        return buf.array()
    }

    fun decodeSleepNotification(raw: ByteArray): BandReminderSchedule {
        if (raw.size < SLEEP_NOTIFICATION_SIZE) return BandReminderSchedule()
        val buf = ByteBuffer.wrap(raw).order(ByteOrder.LITTLE_ENDIAN)
        var firstHour = 22
        var firstMin = 30
        for (i in 0..6) {
            val h = buf.get().toInt() and 0xFF
            val m = buf.get().toInt() and 0xFF
            if (i == 0 && h in 0..23 && m in 0..59) {
                firstHour = h
                firstMin = m
            }
        }
        val daysByte = buf.get()
        buf.get() // pad
        val daysMask = fromBandDaysByte(daysByte)
        val header = readUtf16Fixed(buf, 160).ifBlank { "Bedtime Reminder" }
        val body = readUtf16Fixed(buf, 80).ifBlank { "Time for bed" }
        return BandReminderSchedule(
            enabled = daysMask != 0,
            hour = firstHour,
            minute = firstMin,
            daysMask = if (daysMask != 0) daysMask else 0x7F,
            headerText = header,
            bodyText = body
        )
    }

    fun encodeLightExposureNotification(schedule: BandReminderSchedule): ByteArray {
        val buf = ByteBuffer.allocate(LIGHT_NOTIFICATION_SIZE).order(ByteOrder.LITTLE_ENDIAN)
        buf.putInt(schedule.requiredLux.coerceIn(100, 100_000))
        buf.putShort(schedule.requiredMinutes.coerceIn(5, 240).toShort())
        val h = schedule.hour.coerceIn(0, 23).toByte()
        val m = schedule.minute.coerceIn(0, 59).toByte()
        repeat(7) {
            buf.put(h)
            buf.put(m)
        }
        buf.put(toBandDaysByte(if (schedule.enabled) schedule.daysMask else 0))
        putUtf16Fixed(buf, schedule.headerText.ifBlank { "Daylight Reminder" }, 160)
        putUtf16Fixed(buf, schedule.bodyText.ifBlank { "Get some natural light" }, 80)
        return buf.array()
    }

    fun decodeLightExposureNotification(raw: ByteArray): BandReminderSchedule {
        if (raw.size < LIGHT_NOTIFICATION_SIZE) {
            return BandReminderSchedule(
                enabled = false,
                hour = 10,
                minute = 0,
                headerText = "Daylight Reminder",
                bodyText = "Step outside for natural light"
            )
        }
        val buf = ByteBuffer.wrap(raw).order(ByteOrder.LITTLE_ENDIAN)
        val lux = buf.int.coerceIn(100, 100_000)
        val mins = (buf.short.toInt() and 0xFFFF).coerceIn(5, 240)
        var firstHour = 10
        var firstMin = 0
        for (i in 0..6) {
            val h = buf.get().toInt() and 0xFF
            val m = buf.get().toInt() and 0xFF
            if (i == 0 && h in 0..23 && m in 0..59) {
                firstHour = h
                firstMin = m
            }
        }
        val daysMask = fromBandDaysByte(buf.get())
        val header = readUtf16Fixed(buf, 160).ifBlank { "Daylight Reminder" }
        val body = readUtf16Fixed(buf, 80).ifBlank { "Step outside for natural light" }
        return BandReminderSchedule(
            enabled = daysMask != 0,
            hour = firstHour,
            minute = firstMin,
            daysMask = if (daysMask != 0) daysMask else 0x7F,
            headerText = header,
            bodyText = body,
            requiredLux = lux,
            requiredMinutes = mins
        )
    }
}

object BandRemindersPreferences {
    private const val PREFS_NAME = "band_reminders_prefs"
    private const val KEY_BEDTIME_ENABLED = "bedtime_enabled"
    private const val KEY_BEDTIME_HOUR = "bedtime_hour"
    private const val KEY_BEDTIME_MIN = "bedtime_min"
    private const val KEY_BEDTIME_DAYS = "bedtime_days"
    private const val KEY_BEDTIME_HEADER = "bedtime_header"
    private const val KEY_BEDTIME_BODY = "bedtime_body"

    private const val KEY_LIGHT_ENABLED = "light_enabled"
    private const val KEY_LIGHT_HOUR = "light_hour"
    private const val KEY_LIGHT_MIN = "light_min"
    private const val KEY_LIGHT_DAYS = "light_days"
    private const val KEY_LIGHT_HEADER = "light_header"
    private const val KEY_LIGHT_BODY = "light_body"
    private const val KEY_LIGHT_LUX = "light_lux"
    private const val KEY_LIGHT_MINS = "light_mins"

    private const val KEY_ALARMS_JSON = "custom_alarms_json"

    fun loadBedtime(context: Context): BandReminderSchedule {
        val p = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        return BandReminderSchedule(
            enabled = p.getBoolean(KEY_BEDTIME_ENABLED, false),
            hour = p.getInt(KEY_BEDTIME_HOUR, 22),
            minute = p.getInt(KEY_BEDTIME_MIN, 30),
            daysMask = p.getInt(KEY_BEDTIME_DAYS, 0x7F),
            headerText = p.getString(KEY_BEDTIME_HEADER, "Bedtime Reminder") ?: "Bedtime Reminder",
            bodyText = p.getString(KEY_BEDTIME_BODY, "Time to wind down for sleep") ?: "Time to wind down for sleep"
        )
    }

    fun saveBedtime(context: Context, s: BandReminderSchedule) {
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE).edit()
            .putBoolean(KEY_BEDTIME_ENABLED, s.enabled)
            .putInt(KEY_BEDTIME_HOUR, s.hour)
            .putInt(KEY_BEDTIME_MIN, s.minute)
            .putInt(KEY_BEDTIME_DAYS, s.daysMask)
            .putString(KEY_BEDTIME_HEADER, s.headerText)
            .putString(KEY_BEDTIME_BODY, s.bodyText)
            .apply()
    }

    fun loadLight(context: Context): BandReminderSchedule {
        val p = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        return BandReminderSchedule(
            enabled = p.getBoolean(KEY_LIGHT_ENABLED, false),
            hour = p.getInt(KEY_LIGHT_HOUR, 10),
            minute = p.getInt(KEY_LIGHT_MIN, 0),
            daysMask = p.getInt(KEY_LIGHT_DAYS, 0x7F),
            headerText = p.getString(KEY_LIGHT_HEADER, "Daylight Reminder") ?: "Daylight Reminder",
            bodyText = p.getString(KEY_LIGHT_BODY, "Step outside for natural light") ?: "Step outside for natural light",
            requiredLux = p.getInt(KEY_LIGHT_LUX, 1000),
            requiredMinutes = p.getInt(KEY_LIGHT_MINS, 30)
        )
    }

    fun saveLight(context: Context, s: BandReminderSchedule) {
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE).edit()
            .putBoolean(KEY_LIGHT_ENABLED, s.enabled)
            .putInt(KEY_LIGHT_HOUR, s.hour)
            .putInt(KEY_LIGHT_MIN, s.minute)
            .putInt(KEY_LIGHT_DAYS, s.daysMask)
            .putString(KEY_LIGHT_HEADER, s.headerText)
            .putString(KEY_LIGHT_BODY, s.bodyText)
            .putInt(KEY_LIGHT_LUX, s.requiredLux)
            .putInt(KEY_LIGHT_MINS, s.requiredMinutes)
            .apply()
    }

    fun loadAlarms(context: Context): List<BandCustomAlarm> {
        val raw = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .getString(KEY_ALARMS_JSON, null) ?: return emptyList()
        return runCatching {
            val arr = JSONArray(raw)
            List(arr.length()) { i ->
                val o = arr.getJSONObject(i)
                BandCustomAlarm(
                    id = o.optString("id", UUID.randomUUID().toString()),
                    label = o.optString("label", "Band Alarm"),
                    hour = o.optInt("hour", 7),
                    minute = o.optInt("minute", 0),
                    daysMask = o.optInt("daysMask", 0x1F),
                    enabled = o.optBoolean("enabled", true)
                )
            }
        }.getOrDefault(emptyList())
    }

    fun saveAlarms(context: Context, alarms: List<BandCustomAlarm>) {
        val arr = JSONArray()
        for (a in alarms) {
            arr.put(JSONObject().apply {
                put("id", a.id)
                put("label", a.label)
                put("hour", a.hour)
                put("minute", a.minute)
                put("daysMask", a.daysMask)
                put("enabled", a.enabled)
            })
        }
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE).edit()
            .putString(KEY_ALARMS_JSON, arr.toString())
            .apply()
    }
}

object BandAlarmScheduler {
    private const val TAG = "BandAlarmScheduler"
    const val EXTRA_ALARM_ID = "alarm_id"
    const val EXTRA_ALARM_LABEL = "alarm_label"

    fun computeNextTriggerMillis(alarm: BandCustomAlarm, nowMillis: Long = System.currentTimeMillis()): Long {
        val base = Calendar.getInstance().apply {
            timeInMillis = nowMillis
            set(Calendar.HOUR_OF_DAY, alarm.hour.coerceIn(0, 23))
            set(Calendar.MINUTE, alarm.minute.coerceIn(0, 59))
            set(Calendar.SECOND, 0)
            set(Calendar.MILLISECOND, 0)
        }
        if (alarm.daysMask == 0) {
            if (base.timeInMillis <= nowMillis) base.add(Calendar.DAY_OF_YEAR, 1)
            return base.timeInMillis
        }
        for (offset in 0..7) {
            val candidate = (base.clone() as Calendar).apply { add(Calendar.DAY_OF_YEAR, offset) }
            if (candidate.timeInMillis <= nowMillis) continue
            // Calendar.MONDAY=2..SATURDAY=7, SUNDAY=1 -> map to Mon=0..Sun=6
            val dow = candidate.get(Calendar.DAY_OF_WEEK)
            val monIdx = if (dow == Calendar.SUNDAY) 6 else dow - Calendar.MONDAY
            if (((alarm.daysMask shr monIdx) and 1) != 0) {
                return candidate.timeInMillis
            }
        }
        base.add(Calendar.DAY_OF_YEAR, 1)
        return base.timeInMillis
    }

    fun scheduleAlarm(context: Context, alarm: BandCustomAlarm) {
        val am = context.getSystemService(Context.ALARM_SERVICE) as? AlarmManager ?: return
        val pi = buildPendingIntent(context, alarm)
        if (!alarm.enabled) {
            am.cancel(pi)
            return
        }
        val triggerAt = computeNextTriggerMillis(alarm)
        runCatching {
            am.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, triggerAt, pi)
            Log.i(TAG, "Scheduled Band alarm '${alarm.label}' at $triggerAt")
        }.onFailure { e ->
            Log.w(TAG, "Failed to schedule alarm: ${e.message}")
        }
    }

    fun cancelAlarm(context: Context, alarm: BandCustomAlarm) {
        val am = context.getSystemService(Context.ALARM_SERVICE) as? AlarmManager ?: return
        am.cancel(buildPendingIntent(context, alarm))
    }

    fun rescheduleAll(context: Context) {
        BandRemindersPreferences.loadAlarms(context).forEach { scheduleAlarm(context, it) }
    }

    private fun buildPendingIntent(context: Context, alarm: BandCustomAlarm): PendingIntent {
        val intent = Intent(context, BandAlarmReceiver::class.java).apply {
            putExtra(EXTRA_ALARM_ID, alarm.id)
            putExtra(EXTRA_ALARM_LABEL, alarm.label)
        }
        return PendingIntent.getBroadcast(
            context,
            alarm.id.hashCode(),
            intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
    }
}

class BandAlarmReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action == Intent.ACTION_BOOT_COMPLETED || intent.action == Intent.ACTION_TIMEZONE_CHANGED ||
            intent.action == Intent.ACTION_TIME_CHANGED || intent.action == Intent.ACTION_MY_PACKAGE_REPLACED) {
            BandAlarmScheduler.rescheduleAll(context)
            val end = BandSensorToolsStore.loadUvPrefs(context).sunscreenTimerEndsAtMs
            if (end > System.currentTimeMillis()) BandSensorToolsStore.scheduleSunscreenAt(context, end)
            return
        }
        val alarmId = intent.getStringExtra(BandAlarmScheduler.EXTRA_ALARM_ID) ?: return
        val label = intent.getStringExtra(BandAlarmScheduler.EXTRA_ALARM_LABEL) ?: "Band Alarm"
        val alarms = BandRemindersPreferences.loadAlarms(context).toMutableList()
        val idx = alarms.indexOfFirst { it.id == alarmId }
        if (alarmId == "reband-sunscreen-timer") {
            val prefs = BandSensorToolsStore.loadUvPrefs(context)
            if (prefs.sunscreenTimerEndsAtMs == 0L || prefs.sunscreenTimerEndsAtMs > System.currentTimeMillis()) return
            BandSensorToolsStore.saveUvPrefs(context, prefs.copy(sunscreenTimerEndsAtMs = 0L))
        } else if (idx < 0 || !alarms[idx].enabled) return
        val client = BandBleService.instance?.getBleClient()
        if (client != null && client.isReadyForOperations()) {
            client.sendDialog(title = label, body = "ReBand Alarm")
            client.playVibration(BandVibration.Pattern.AlertAlarm)
        } else {
            val manager = context.getSystemService(android.app.NotificationManager::class.java)
            val channel = "wrist_reminders"
            manager.createNotificationChannel(android.app.NotificationChannel(
                channel, "Wrist reminder fallback", android.app.NotificationManager.IMPORTANCE_HIGH))
            if (manager.areNotificationsEnabled() && (android.os.Build.VERSION.SDK_INT < 33 ||
                    context.checkSelfPermission(android.Manifest.permission.POST_NOTIFICATIONS) ==
                    android.content.pm.PackageManager.PERMISSION_GRANTED)) {
                manager.notify(alarmId.hashCode(), android.app.Notification.Builder(context, channel)
                    .setSmallIcon(android.R.drawable.ic_lock_idle_alarm)
                    .setContentTitle(label).setContentText("Band disconnected · ReBand reminder")
                    .setCategory(android.app.Notification.CATEGORY_ALARM)
                    .setVisibility(android.app.Notification.VISIBILITY_PRIVATE)
                    .setAutoCancel(true).build())
            } else {
                context.getSharedPreferences("band_reminders_prefs", Context.MODE_PRIVATE).edit()
                    .putString("missed_alarm", label).apply()
            }
        }
        // Reschedule repeating alarms, or disable one-shot alarm
        if (idx >= 0) {
            val a = alarms[idx]
            if (a.daysMask == 0) {
                alarms[idx] = a.copy(enabled = false)
                BandRemindersPreferences.saveAlarms(context, alarms)
            } else if (a.enabled) {
                BandAlarmScheduler.scheduleAlarm(context, a)
            }
        }
    }
}
