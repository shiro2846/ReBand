package com.shiro.reband

import android.content.Context
import android.content.SharedPreferences
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale
import java.util.UUID
import kotlin.math.roundToInt

/**
 * Persistent user profile, display units, wrist preference, and daily activity goals.
 * Biometrics & unit preferences sync bidirectionally with the Band via Profile_GetDataApp / Profile_SetDataApp;
 * daily step & calorie goals sync to the Band via GoalTracker_Set.
 */
data class BandUserSettings(
    val displayName: String = "Band User",
    val heightCm: Int = 175,
    val weightKg: Double = 70.0,
    val gender: Int = 0, // 0 = Male, 1 = Female
    val distanceMetric: Boolean = true, // true = km / m, false = mi / ft
    val tempMetric: Boolean = true, // true = °C, false = °F
    val weightMetric: Boolean = true, // true = kg / cm, false = lb / ft·in
    val use24HourClock: Boolean = false, // false = 12h, true = 24h
    val wearWrist: String = WRIST_LEFT, // Stored locally; Band display rotation is set on-wrist
    val stepGoal: Int = DEFAULT_STEP_GOAL,
    val calorieGoal: Int = DEFAULT_CALORIE_GOAL,
    val profileId: String = DEFAULT_PROFILE_ID,
    val birthdayTicks: Long = 0L,
    val maxHr: Int = 190,
    val targetWeightKg: Double = 0.0, // 0.0 = unset
    val sleepGoalMinutes: Int = DEFAULT_SLEEP_GOAL_MINUTES,
    val clearBandLogsAfterSync: Boolean = false,
    val bandLanguageCode: String = "en-US",
    val hasCompletedSetup: Boolean = false
) {
    fun normalized(): BandUserSettings = copy(
        displayName = displayName.trim().take(16).ifEmpty { "Band User" },
        heightCm = heightCm.coerceIn(100, 250),
        weightKg = weightKg.coerceIn(35.0, 250.0),
        gender = if (gender == 1) 1 else 0,
        wearWrist = if (wearWrist == WRIST_RIGHT) WRIST_RIGHT else WRIST_LEFT,
        stepGoal = stepGoal.coerceIn(500, 100_000),
        calorieGoal = calorieGoal.coerceIn(500, 10_000),
        maxHr = maxHr.coerceIn(100, 230),
        targetWeightKg = if (targetWeightKg <= 0.0) 0.0 else targetWeightKg.coerceIn(35.0, 250.0),
        sleepGoalMinutes = sleepGoalMinutes.coerceIn(240, 720)
    )

    fun toProfileStruct(nowTicks: Long = BandTimeUtil.nowTicks()): ProfileStruct {
        val clean = normalized()
        val parsedUuid = runCatching { UUID.fromString(clean.profileId) }.getOrElse { UUID.randomUUID() }
        val approx25YearsTicks = 25L * 365L * 24L * 3600L * 10_000_000L
        val effectiveBirthday = clean.birthdayTicks.takeIf { it > 0L }
            ?: (nowTicks - approx25YearsTicks).coerceAtLeast(0L)
        return ProfileStruct(
            version = 1,
            lastSync = nowTicks,
            profileId = parsedUuid,
            birthday = effectiveBirthday,
            weightGrams = (clean.weightKg * 1000.0).roundToInt().coerceIn(35_000, 250_000),
            heightMm = (clean.heightCm * 10).coerceIn(1_000, 2_500),
            gender = clean.gender,
            deviceName = clean.displayName,
            isMetric = clean.distanceMetric,
            timeFormat = if (clean.use24HourClock) 1 else 3,
            dateFormat = if (clean.distanceMetric) 2 else 4,
            distanceMetric = clean.distanceMetric,
            weightMetric = clean.weightMetric,
            tempMetric = clean.tempMetric,
            sizeMetric = clean.weightMetric,
            maxHr = clean.maxHr,
            bandLocale = clean.bandLanguageCode
        )
    }

    fun mergeFromBandProfile(profile: ProfileStruct): BandUserSettings {
        val mergedHeight = (profile.heightMm / 10).takeIf { it in 100..250 } ?: heightCm
        val mergedWeight = (profile.weightGrams / 1000.0).takeIf { it in 35.0..250.0 } ?: weightKg
        val mergedName = profile.deviceName.trim().take(16).ifEmpty { displayName }
        return copy(
            displayName = mergedName,
            heightCm = mergedHeight,
            weightKg = mergedWeight,
            gender = if (profile.gender == 1) 1 else 0,
            distanceMetric = profile.effectiveDistanceMetric,
            tempMetric = profile.effectiveTempMetric,
            weightMetric = profile.effectiveWeightMetric,
            use24HourClock = profile.effectiveUse24HourClock,
            profileId = profile.profileId.toString(),
            birthdayTicks = profile.birthday.takeIf { it > 0L } ?: birthdayTicks,
            maxHr = profile.maxHr.coerceIn(100, 230)
        ).normalized()
    }

    companion object {
        const val WRIST_LEFT = "Left"
        const val WRIST_RIGHT = "Right"
        const val DEFAULT_STEP_GOAL = 10_000
        const val DEFAULT_CALORIE_GOAL = 2_400
        const val DEFAULT_SLEEP_GOAL_MINUTES = 480
        const val DEFAULT_PROFILE_ID = "00000000-0000-0000-0000-000000000000"
    }
}

object BandUserPreferences {
    private const val PREFS_NAME = "band_user_profile_prefs"
    private const val KEY_DISPLAY_NAME = "display_name"
    private const val KEY_HEIGHT_CM = "height_cm"
    private const val KEY_WEIGHT_KG = "weight_kg"
    private const val KEY_GENDER = "gender"
    private const val KEY_DISTANCE_METRIC = "distance_metric"
    private const val KEY_TEMP_METRIC = "temp_metric"
    private const val KEY_WEIGHT_METRIC = "weight_metric"
    private const val KEY_USE_24H_CLOCK = "use_24h_clock"
    private const val KEY_WEAR_WRIST = "wear_wrist"
    private const val KEY_STEP_GOAL = "step_goal"
    private const val KEY_CALORIE_GOAL = "calorie_goal"
    private const val KEY_PROFILE_ID = "profile_id"
    private const val KEY_BIRTHDAY_TICKS = "birthday_ticks"
    private const val KEY_MAX_HR = "max_hr"
    private const val KEY_TARGET_WEIGHT_KG = "target_weight_kg"
    private const val KEY_SLEEP_GOAL_MINUTES = "sleep_goal_minutes"
    private const val KEY_CLEAR_BAND_LOGS_AFTER_SYNC = "clear_band_logs_after_sync"
    private const val KEY_BAND_LANGUAGE_CODE = "band_language_code"
    private const val KEY_HAS_COMPLETED_SETUP = "has_completed_setup"

    fun getPrefs(context: Context): SharedPreferences =
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    fun load(context: Context): BandUserSettings {
        val prefs = getPrefs(context)
        val existingId = prefs.getString(KEY_PROFILE_ID, null)?.takeIf { it.isNotBlank() }
            ?: UUID.randomUUID().toString().also { generated ->
                prefs.edit().putString(KEY_PROFILE_ID, generated).apply()
            }
        return BandUserSettings(
            displayName = prefs.getString(KEY_DISPLAY_NAME, "Band User") ?: "Band User",
            heightCm = prefs.getInt(KEY_HEIGHT_CM, 175),
            weightKg = prefs.getFloat(KEY_WEIGHT_KG, 70f).toDouble(),
            gender = prefs.getInt(KEY_GENDER, 0),
            distanceMetric = prefs.getBoolean(KEY_DISTANCE_METRIC, true),
            tempMetric = prefs.getBoolean(KEY_TEMP_METRIC, true),
            weightMetric = prefs.getBoolean(KEY_WEIGHT_METRIC, true),
            use24HourClock = prefs.getBoolean(KEY_USE_24H_CLOCK, false),
            wearWrist = prefs.getString(KEY_WEAR_WRIST, BandUserSettings.WRIST_LEFT) ?: BandUserSettings.WRIST_LEFT,
            stepGoal = prefs.getInt(KEY_STEP_GOAL, BandUserSettings.DEFAULT_STEP_GOAL),
            calorieGoal = prefs.getInt(KEY_CALORIE_GOAL, BandUserSettings.DEFAULT_CALORIE_GOAL),
            profileId = existingId,
            birthdayTicks = prefs.getLong(KEY_BIRTHDAY_TICKS, 0L),
            maxHr = prefs.getInt(KEY_MAX_HR, 190),
            targetWeightKg = prefs.getFloat(KEY_TARGET_WEIGHT_KG, 0f).toDouble(),
            sleepGoalMinutes = prefs.getInt(KEY_SLEEP_GOAL_MINUTES, BandUserSettings.DEFAULT_SLEEP_GOAL_MINUTES),
            clearBandLogsAfterSync = prefs.getBoolean(KEY_CLEAR_BAND_LOGS_AFTER_SYNC, false),
            bandLanguageCode = prefs.getString(KEY_BAND_LANGUAGE_CODE, "en-US") ?: "en-US",
            hasCompletedSetup = if (prefs.contains(KEY_HAS_COMPLETED_SETUP)) {
                prefs.getBoolean(KEY_HAS_COMPLETED_SETUP, false)
            } else {
                !BandBleService.getPrefs(context).getString("last_connected_address", null).isNullOrBlank()
            }
        ).normalized()
    }

    fun save(context: Context, settings: BandUserSettings): BandUserSettings {
        val clean = settings.normalized()
        getPrefs(context).edit()
            .putString(KEY_DISPLAY_NAME, clean.displayName)
            .putInt(KEY_HEIGHT_CM, clean.heightCm)
            .putFloat(KEY_WEIGHT_KG, clean.weightKg.toFloat())
            .putInt(KEY_GENDER, clean.gender)
            .putBoolean(KEY_DISTANCE_METRIC, clean.distanceMetric)
            .putBoolean(KEY_TEMP_METRIC, clean.tempMetric)
            .putBoolean(KEY_WEIGHT_METRIC, clean.weightMetric)
            .putBoolean(KEY_USE_24H_CLOCK, clean.use24HourClock)
            .putString(KEY_WEAR_WRIST, clean.wearWrist)
            .putInt(KEY_STEP_GOAL, clean.stepGoal)
            .putInt(KEY_CALORIE_GOAL, clean.calorieGoal)
            .putString(KEY_PROFILE_ID, clean.profileId)
            .putLong(KEY_BIRTHDAY_TICKS, clean.birthdayTicks)
            .putInt(KEY_MAX_HR, clean.maxHr)
            .putFloat(KEY_TARGET_WEIGHT_KG, clean.targetWeightKg.toFloat())
            .putInt(KEY_SLEEP_GOAL_MINUTES, clean.sleepGoalMinutes)
            .putBoolean(KEY_CLEAR_BAND_LOGS_AFTER_SYNC, clean.clearBandLogsAfterSync)
            .putString(KEY_BAND_LANGUAGE_CODE, clean.bandLanguageCode)
            .putBoolean(KEY_HAS_COMPLETED_SETUP, clean.hasCompletedSetup)
            .apply()
        return clean
    }
}

object BandUnitFormatter {
    private const val KM_TO_MILES = 0.621371192
    private const val METERS_TO_FEET = 3.2808399
    private const val KG_TO_LBS = 2.20462262
    private val FORMAT_24H = DateTimeFormatter.ofPattern("HH:mm", Locale.US)
    private val FORMAT_12H = DateTimeFormatter.ofPattern("h:mm a", Locale.US)
    private val FORMAT_12H_COMPACT = DateTimeFormatter.ofPattern("h:mma", Locale.US)

    fun distanceValueAndUnit(distanceKm: Double, distanceMetric: Boolean): Pair<String, String> {
        return if (distanceMetric) {
            String.format(Locale.US, "%.2f", distanceKm) to "km"
        } else {
            String.format(Locale.US, "%.2f", distanceKm * KM_TO_MILES) to "mi"
        }
    }

    fun formatDistance(distanceKm: Double, distanceMetric: Boolean): String {
        val (value, unit) = distanceValueAndUnit(distanceKm, distanceMetric)
        return "$value $unit"
    }

    fun formatElevation(meters: Double, distanceMetric: Boolean): String {
        return if (distanceMetric) {
            String.format(Locale.US, "%.0f m", meters)
        } else {
            String.format(Locale.US, "%.0f ft", meters * METERS_TO_FEET)
        }
    }

    fun formatTemperature(celsius: Double, tempMetric: Boolean): String {
        return if (tempMetric) {
            String.format(Locale.US, "%.1f°C", celsius)
        } else {
            String.format(Locale.US, "%.1f°F", celsius * 9.0 / 5.0 + 32.0)
        }
    }

    fun formatTemperatureRange(minCelsius: Double, maxCelsius: Double, tempMetric: Boolean): String {
        return if (tempMetric) {
            String.format(Locale.US, "%.1f – %.1f°C", minCelsius, maxCelsius)
        } else {
            val minF = minCelsius * 9.0 / 5.0 + 32.0
            val maxF = maxCelsius * 9.0 / 5.0 + 32.0
            String.format(Locale.US, "%.1f – %.1f°F", minF, maxF)
        }
    }

    fun formatTemperatureDelta(deltaCelsius: Double, tempMetric: Boolean): String {
        val scaled = if (tempMetric) deltaCelsius else deltaCelsius * 9.0 / 5.0
        val sign = if (scaled >= 0.0) "+" else ""
        val unit = if (tempMetric) "°C" else "°F"
        return String.format(Locale.US, "%s%.2f%s", sign, scaled, unit)
    }

    fun formatWeight(weightKg: Double, weightMetric: Boolean): String {
        return if (weightMetric) {
            String.format(Locale.US, "%.0f kg", weightKg)
        } else {
            String.format(Locale.US, "%.0f lb", weightKg * KG_TO_LBS)
        }
    }

    fun formatHeight(heightCm: Int, weightMetric: Boolean): String {
        return if (weightMetric) {
            "$heightCm cm"
        } else {
            val totalInches = (heightCm / 2.54).roundToInt()
            val feet = totalInches / 12
            val inches = totalInches % 12
            "$feet'$inches\""
        }
    }

    fun formatClockTime(
        epochMillis: Long,
        use24HourClock: Boolean,
        zone: ZoneId = ZoneId.systemDefault(),
        compactAmPm: Boolean = false
    ): String {
        val zdt = Instant.ofEpochMilli(epochMillis).atZone(zone)
        return when {
            use24HourClock -> zdt.format(FORMAT_24H)
            compactAmPm -> zdt.format(FORMAT_12H_COMPACT).lowercase(Locale.US)
            else -> zdt.format(FORMAT_12H)
        }
    }

    fun formatRelativeAge(timestampMillis: Long, nowMillis: Long = System.currentTimeMillis()): String {
        val deltaSec = ((nowMillis - timestampMillis) / 1000L).coerceAtLeast(0L)
        return when {
            deltaSec < 90L -> "Just now"
            deltaSec < 3600L -> "${deltaSec / 60L}m ago"
            deltaSec < 86_400L -> "${deltaSec / 3600L}h ago"
            deltaSec < 172_800L -> "Yesterday"
            else -> "${deltaSec / 86_400L}d ago"
        }
    }
}

data class DailyActivityPoint(
    val date: LocalDate,
    val steps: Long,
    val workoutMinutes: Int = 0,
    val workoutCalories: Int = 0
)

/**
 * Pure 7-day daily activity rollup combining:
 * - live daily step rows (archiveKey == null, where totalSteps stores today's steps -> take max per day),
 * - archived logger step rows (archiveKey != null, cumulative Band step counter -> take max - min per day),
 * - current in-memory live StepReading for today,
 * - recorded BandWorkoutSessionEntity minutes and calories per local day.
 */
fun computeDailyActivityHistory(
    stepRecords: List<StepRecord>,
    workouts: List<BandWorkoutSessionEntity>,
    liveTodaySteps: Long?,
    today: LocalDate,
    zone: ZoneId = ZoneId.systemDefault(),
    days: Int = 7
): List<DailyActivityPoint> {
    val startDate = today.minusDays((days - 1).toLong())
    val liveMaxByDay = mutableMapOf<LocalDate, Long>()
    val archiveMinByDay = mutableMapOf<LocalDate, Long>()
    val archiveMaxByDay = mutableMapOf<LocalDate, Long>()

    for (rec in stepRecords) {
        if (rec.timestamp <= 0L) continue
        val day = Instant.ofEpochMilli(rec.timestamp).atZone(zone).toLocalDate()
        if (day.isBefore(startDate) || day.isAfter(today)) continue
        if (rec.archiveKey == null) {
            val prev = liveMaxByDay[day] ?: 0L
            if (rec.totalSteps > prev) liveMaxByDay[day] = rec.totalSteps
        } else {
            val prevMin = archiveMinByDay[day]
            val prevMax = archiveMaxByDay[day]
            if (prevMin == null || rec.totalSteps < prevMin) archiveMinByDay[day] = rec.totalSteps
            if (prevMax == null || rec.totalSteps > prevMax) archiveMaxByDay[day] = rec.totalSteps
        }
    }

    val workoutMinByDay = mutableMapOf<LocalDate, Int>()
    val workoutCalByDay = mutableMapOf<LocalDate, Int>()
    for (w in workouts) {
        if (w.startTime <= 0L) continue
        val day = Instant.ofEpochMilli(w.startTime).atZone(zone).toLocalDate()
        if (day.isBefore(startDate) || day.isAfter(today)) continue
        val mins = (w.durationSeconds / 60L).toInt().coerceAtLeast(0)
        workoutMinByDay[day] = (workoutMinByDay[day] ?: 0) + mins
        workoutCalByDay[day] = (workoutCalByDay[day] ?: 0) + w.caloriesBurned.coerceAtLeast(0)
    }

    return (0 until days).map { offset ->
        val day = startDate.plusDays(offset.toLong())
        val liveMax = liveMaxByDay[day] ?: 0L
        val archiveDelta = if (archiveMinByDay.containsKey(day) && archiveMaxByDay.containsKey(day)) {
            (archiveMaxByDay[day]!! - archiveMinByDay[day]!!).coerceAtLeast(0L)
        } else {
            0L
        }
        val liveOverride = if (day == today) (liveTodaySteps ?: 0L) else 0L
        val steps = maxOf(liveMax, archiveDelta, liveOverride)
        DailyActivityPoint(
            date = day,
            steps = steps,
            workoutMinutes = workoutMinByDay[day] ?: 0,
            workoutCalories = workoutCalByDay[day] ?: 0
        )
    }
}
