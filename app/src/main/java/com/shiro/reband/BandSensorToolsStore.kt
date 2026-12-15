package com.shiro.reband

import android.app.AlarmManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import org.json.JSONArray
import org.json.JSONObject

data class StressSnapshotEntry(
    val timestamp: Long,
    val gsrKohm: Int,
    val hrBpm: Int?,
    val stressScore: Int,
    val label: String
)

data class UvCheckEntry(
    val timestamp: Long,
    val uvLevel: Int,
    val levelName: String
)

data class BarometerSampleEntry(
    val timestamp: Long,
    val pressureHpa: Double
)

data class UvToolPrefs(
    val skinType: Int = 3, // Fitzpatrick I..VI
    val spf: Int = 30,     // 0, 15, 30, 50
    val sunscreenTimerEndsAtMs: Long = 0L
)

/**
 * Lightweight local persistence for actionable Health sensor tool logs
 * (Stress snapshots, UV checks + sunscreen timer, Barometer trend & altimeter zero).
 */
object BandSensorToolsStore {
    private const val PREFS = "reband_sensor_tools"
    private const val KEY_STRESS = "stress_snapshots_json"
    private const val KEY_UV_CHECKS = "uv_checks_json"
    private const val KEY_UV_SKIN_TYPE = "uv_skin_type"
    private const val KEY_UV_SPF = "uv_spf"
    private const val KEY_UV_TIMER_END = "uv_timer_end_ms"
    private const val KEY_BARO_SAMPLES = "baro_samples_json"
    private const val KEY_ALTIMETER_REF_HPA = "altimeter_ref_hpa"
    private const val SUNSCREEN_TIMER_REQ_CODE = 77421

    fun loadStressSnapshots(context: Context): List<StressSnapshotEntry> {
        val raw = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getString(KEY_STRESS, null)
            ?: return emptyList()
        return runCatching {
            val arr = JSONArray(raw)
            List(arr.length()) { i ->
                val o = arr.getJSONObject(i)
                val hr = o.optInt("hr", -1).takeIf { it > 0 }
                StressSnapshotEntry(
                    timestamp = o.optLong("ts", 0L),
                    gsrKohm = o.optInt("gsr", 0),
                    hrBpm = hr,
                    stressScore = o.optInt("score", 50),
                    label = o.optString("label", "Balanced")
                )
            }.sortedByDescending { it.timestamp }
        }.getOrDefault(emptyList())
    }

    fun addStressSnapshot(context: Context, entry: StressSnapshotEntry): List<StressSnapshotEntry> {
        val updated = (listOf(entry) + loadStressSnapshots(context)).take(30)
        val arr = JSONArray()
        for (e in updated) {
            arr.put(JSONObject().apply {
                put("ts", e.timestamp)
                put("gsr", e.gsrKohm)
                put("hr", e.hrBpm ?: -1)
                put("score", e.stressScore)
                put("label", e.label)
            })
        }
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
            .putString(KEY_STRESS, arr.toString())
            .apply()
        return updated
    }

    fun loadUvPrefs(context: Context): UvToolPrefs {
        val p = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        return UvToolPrefs(
            skinType = p.getInt(KEY_UV_SKIN_TYPE, 3).coerceIn(1, 6),
            spf = p.getInt(KEY_UV_SPF, 30),
            sunscreenTimerEndsAtMs = p.getLong(KEY_UV_TIMER_END, 0L)
        )
    }

    fun saveUvPrefs(context: Context, prefs: UvToolPrefs) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
            .putInt(KEY_UV_SKIN_TYPE, prefs.skinType.coerceIn(1, 6))
            .putInt(KEY_UV_SPF, prefs.spf)
            .putLong(KEY_UV_TIMER_END, prefs.sunscreenTimerEndsAtMs)
            .apply()
    }

    fun loadUvChecks(context: Context): List<UvCheckEntry> {
        val raw = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getString(KEY_UV_CHECKS, null)
            ?: return emptyList()
        return runCatching {
            val arr = JSONArray(raw)
            List(arr.length()) { i ->
                val o = arr.getJSONObject(i)
                UvCheckEntry(
                    timestamp = o.optLong("ts", 0L),
                    uvLevel = o.optInt("lvl", 0),
                    levelName = o.optString("name", "Low")
                )
            }.sortedByDescending { it.timestamp }
        }.getOrDefault(emptyList())
    }

    fun addUvCheck(context: Context, entry: UvCheckEntry): List<UvCheckEntry> {
        val updated = (listOf(entry) + loadUvChecks(context)).take(20)
        val arr = JSONArray()
        for (e in updated) {
            arr.put(JSONObject().apply {
                put("ts", e.timestamp)
                put("lvl", e.uvLevel)
                put("name", e.levelName)
            })
        }
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
            .putString(KEY_UV_CHECKS, arr.toString())
            .apply()
        return updated
    }

    fun scheduleSunscreenTimer(context: Context, minutes: Int): Long {
        val triggerAt = System.currentTimeMillis() + minutes.coerceIn(1, 120) * 60_000L
        return scheduleSunscreenAt(context, triggerAt)
    }

    fun scheduleSunscreenAt(context: Context, triggerAt: Long): Long {
        val am = context.getSystemService(Context.ALARM_SERVICE) as? AlarmManager
        val intent = Intent(context, BandAlarmReceiver::class.java).apply {
            putExtra(BandAlarmScheduler.EXTRA_ALARM_ID, "reband-sunscreen-timer")
            putExtra(BandAlarmScheduler.EXTRA_ALARM_LABEL, "Reapply Sunscreen")
        }
        val pi = PendingIntent.getBroadcast(
            context,
            SUNSCREEN_TIMER_REQ_CODE,
            intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        if (am == null) return 0L
        runCatching { am.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, triggerAt, pi) }
            .onFailure { return 0L }
        val prefs = loadUvPrefs(context).copy(sunscreenTimerEndsAtMs = triggerAt)
        saveUvPrefs(context, prefs)
        return triggerAt
    }

    fun cancelSunscreenTimer(context: Context) {
        val am = context.getSystemService(Context.ALARM_SERVICE) as? AlarmManager
        val intent = Intent(context, BandAlarmReceiver::class.java)
        val pi = PendingIntent.getBroadcast(
            context,
            SUNSCREEN_TIMER_REQ_CODE,
            intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        runCatching { am?.cancel(pi) }
        val prefs = loadUvPrefs(context).copy(sunscreenTimerEndsAtMs = 0L)
        saveUvPrefs(context, prefs)
    }

    fun loadBarometerSamples(context: Context, address: String): List<BarometerSampleEntry> {
        val raw = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getString(KEY_BARO_SAMPLES + address, null)
            ?: return emptyList()
        return runCatching {
            val arr = JSONArray(raw)
            List(arr.length()) { i ->
                val o = arr.getJSONObject(i)
                BarometerSampleEntry(
                    timestamp = o.optLong("ts", 0L),
                    pressureHpa = o.optDouble("hpa", 0.0)
                )
            }.filter { it.pressureHpa in 300.0..1150.0 }.sortedByDescending { it.timestamp }
        }.getOrDefault(emptyList())
    }

    fun addBarometerSample(context: Context, address: String, pressureHpa: Double, nowMs: Long = System.currentTimeMillis()): List<BarometerSampleEntry> {
        if (pressureHpa !in 300.0..1150.0) return loadBarometerSamples(context, address)
        val existing = loadBarometerSamples(context, address)
        // Avoid spamming duplicates within 60 seconds
        val updated = if (existing.isNotEmpty() && nowMs - existing.first().timestamp < 60_000L) {
            listOf(BarometerSampleEntry(nowMs, pressureHpa)) + existing.drop(1)
        } else {
            (listOf(BarometerSampleEntry(nowMs, pressureHpa)) + existing).take(48)
        }
        val arr = JSONArray()
        for (e in updated) {
            arr.put(JSONObject().apply {
                put("ts", e.timestamp)
                put("hpa", e.pressureHpa)
            })
        }
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
            .putString(KEY_BARO_SAMPLES + address, arr.toString())
            .apply()
        return updated
    }

    fun loadAltimeterRefHpa(context: Context): Double? {
        val raw = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .getFloat(KEY_ALTIMETER_REF_HPA, -1f).toDouble()
        return raw.takeIf { it in 300.0..1150.0 }
    }

    fun saveAltimeterRefHpa(context: Context, hpa: Double?) {
        val edit = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
        if (hpa == null) edit.remove(KEY_ALTIMETER_REF_HPA) else edit.putFloat(KEY_ALTIMETER_REF_HPA, hpa.toFloat())
        edit.apply()
    }
}
