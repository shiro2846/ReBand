package com.shiro.reband

import java.util.Locale
import kotlin.math.abs

enum class WeightRange(val label: String, val days: Long?) {
    ONE_MONTH("1M", 30L),
    THREE_MONTHS("3M", 90L),
    ALL("All", null)
}

data class WeightSummary(
    val currentKg: Double,
    val previousKg: Double?,
    val deltaKg: Double?,
    val bmi: Double,
    val bmiCategory: String,
    val targetKg: Double?,
    val toGoalKg: Double?
)

data class SkinTempBaselineSummary(
    val baselineCelsius: Double,
    val deltaCelsius: Double,
    val sampleCount: Int
)

data class UvGuidance(
    val title: String,
    val advice: String
)

data class GsrGuidance(
    val stateLabel: String,
    val advice: String
)

object BandHealthEngine {
    const val KG_TO_LBS = 2.20462262
    private const val DAY_MS = 86_400_000L

    fun computeBmi(weightKg: Double, heightCm: Int): Double {
        if (weightKg <= 0.0 || heightCm <= 0) return 0.0
        val heightM = heightCm / 100.0
        return weightKg / (heightM * heightM)
    }

    fun bmiCategory(bmi: Double): String = when {
        bmi <= 0.0 -> "—"
        bmi < 18.5 -> "Underweight"
        bmi < 25.0 -> "Healthy"
        bmi < 30.0 -> "Overweight"
        else -> "Obese"
    }

    fun filterWeightEntries(
        entriesDesc: List<WeightEntryEntity>,
        range: WeightRange,
        nowMs: Long = System.currentTimeMillis()
    ): List<WeightEntryEntity> {
        val sortedAsc = entriesDesc.sortedBy { it.timestamp }
        val days = range.days ?: return sortedAsc
        val cutoff = nowMs - days * DAY_MS
        val filtered = sortedAsc.filter { it.timestamp >= cutoff }
        return if (filtered.isNotEmpty()) filtered else sortedAsc.takeLast(1)
    }

    fun summarizeWeight(
        entriesDesc: List<WeightEntryEntity>,
        profileWeightKg: Double,
        heightCm: Int,
        targetWeightKg: Double
    ): WeightSummary {
        val current = entriesDesc.firstOrNull()?.weightKg ?: profileWeightKg
        val previous = entriesDesc.getOrNull(1)?.weightKg
        val delta = previous?.let { current - it }
        val bmi = computeBmi(current, heightCm)
        val target = targetWeightKg.takeIf { it > 0.0 }
        val toGoal = target?.let { current - it }
        return WeightSummary(
            currentKg = current,
            previousKg = previous,
            deltaKg = delta,
            bmi = bmi,
            bmiCategory = bmiCategory(bmi),
            targetKg = target,
            toGoalKg = toGoal
        )
    }

    fun formatWeight(weightKg: Double, weightMetric: Boolean): String {
        return if (weightMetric) {
            String.format(Locale.US, "%.1f kg", weightKg)
        } else {
            String.format(Locale.US, "%.1f lb", weightKg * KG_TO_LBS)
        }
    }

    fun formatWeightDelta(deltaKg: Double, weightMetric: Boolean): String {
        val value = if (weightMetric) deltaKg else deltaKg * KG_TO_LBS
        val unit = if (weightMetric) "kg" else "lb"
        val sign = if (value > 0.05) "+" else if (value < -0.05) "−" else "±"
        return String.format(Locale.US, "%s%.1f %s", sign, abs(value), unit)
    }

    fun computeSkinTempBaseline(
        currentTempC: Double?,
        recentRecords: List<SkinTempRecord>
    ): SkinTempBaselineSummary? {
        val valid = recentRecords.map { it.tempCelsius.toDouble() }.filter { it in 20.0..45.0 }
        if (valid.size < 2 || currentTempC == null || currentTempC !in 20.0..45.0) return null
        val baseline = valid.average()
        return SkinTempBaselineSummary(
            baselineCelsius = baseline,
            deltaCelsius = currentTempC - baseline,
            sampleCount = valid.size
        )
    }

    fun formatTempDelta(deltaCelsius: Double, tempMetric: Boolean): String {
        val delta = if (tempMetric) deltaCelsius else deltaCelsius * 9.0 / 5.0
        val unit = if (tempMetric) "°C" else "°F"
        val sign = if (delta >= 0.05) "+" else if (delta <= -0.05) "−" else "±"
        return String.format(Locale.US, "%s%.1f%s vs baseline", sign, abs(delta), unit)
    }

    /**
     * Translates Band UV index level (0 = None .. 5 = Very High) into practical sun-safety advice.
     */
    fun describeUvExposure(indexLevel: Int?): UvGuidance = when (indexLevel) {
        null -> UvGuidance("Sun exposure", "Tap to sample optical UV sensor")
        0 -> UvGuidance("None", "No UV detected at the sensor")
        1 -> UvGuidance("Low", "Minimal risk · sunglasses if bright")
        2 -> UvGuidance("Medium", "Use shade, protective clothing and sunscreen")
        3 -> UvGuidance("High", "Seek shade midday · SPF 30+ & hat")
        4 -> UvGuidance("Very High", "Seek shade and cover exposed skin")
        else -> UvGuidance("Extreme", "Avoid direct sun · cover up & SPF 50+")
    }

    /**
     * Translates Band 2 GSR skin resistance (kΩ) into a human-readable arousal / calm cue.
     * Higher skin resistance = drier skin / lower sympathetic arousal (calmer).
     * Lower skin resistance = higher sweat-gland conductance (higher stress / activity).
     */
    fun describeGsrState(resistanceKohm: Long?): GsrGuidance = when {
        resistanceKohm == null -> GsrGuidance("Stress / calm", "Tap to sample or run Calm Check-In")
        resistanceKohm >= 500L -> GsrGuidance("Calm", "High resistance · relaxed state")
        resistanceKohm >= 180L -> GsrGuidance("Balanced", "Moderate conductance · steady")
        else -> GsrGuidance("Elevated", "Low resistance · active or tense")
    }

    /**
     * Classifies skin temperature deviation from personal baseline.
     */
    fun describeSkinTempDeviation(deltaCelsius: Double): String = when {
        deltaCelsius >= 1.0 -> "Elevated relative to your usual wrist temperature"
        deltaCelsius >= 0.4 -> "Slightly warmer than your baseline"
        deltaCelsius <= -1.0 -> "Cooler than usual · cold environment or loose fit"
        else -> "Normal variation around your baseline"
    }

    /**
     * Combines Band 2 GSR resistance (kΩ) and optional optical HR (bpm) into a 0..100 stress score
     * (0 = very calm, 100 = high sympathetic arousal) and label.
     */
    fun computeStressSnapshot(resistanceKohm: Int, hrBpm: Int?): Pair<Int, String> {
        val gsrComponent = when {
            resistanceKohm >= 600 -> 15
            resistanceKohm >= 400 -> 30
            resistanceKohm >= 200 -> 50
            resistanceKohm >= 100 -> 72
            else -> 88
        }
        val hrAdjustment = when {
            hrBpm == null || hrBpm <= 0 -> 0
            hrBpm < 62 -> -10
            hrBpm <= 78 -> 0
            hrBpm <= 95 -> 10
            else -> 18
        }
        val score = (gsrComponent + hrAdjustment).coerceIn(5, 99)
        val label = when {
            score < 35 -> "Calm"
            score < 60 -> "Balanced"
            score < 80 -> "Elevated"
            else -> "High"
        }
        return score to label
    }

    // Compare both windows with the same inputs, even if optical HR only locks late.
    fun calmScores(startMs: Long, samples: List<GsrReading>, heart: List<HeartRateReading>): Pair<Int, Int>? {
        fun resistance(offset: Long) = samples.filter {
            it.timestamp - startMs in offset until offset + 15_000L && it.resistance > 0
        }.map { it.resistance }.sorted().let { it.getOrNull(it.size / 2) }
        fun pulse(offset: Long) = heart.filter {
            it.timestamp - startMs in offset until offset + 15_000L && it.quality == 0 && it.bpm > 0
        }.map { it.bpm }.sorted().let { it.getOrNull(it.size / 2) }
        val before = resistance(0) ?: return null
        val after = resistance(45_000) ?: return null
        val firstHr = pulse(0)
        val lastHr = pulse(45_000)
        val paired = firstHr != null && lastHr != null
        return (100 - computeStressSnapshot(before, firstHr.takeIf { paired }).first) to
            (100 - computeStressSnapshot(after, lastHr.takeIf { paired }).first)
    }

    fun reapplyInMinutes(minutesSinceApplication: Int, intervalMinutes: Int): Int =
        (intervalMinutes.coerceIn(1, 120) - minutesSinceApplication.coerceAtLeast(0)).coerceAtLeast(0)

    fun shouldAlertPressure(samples: List<BarometerSampleEntry>, lastAlert: Long): Boolean {
        val current = samples.firstOrNull() ?: return false
        if (lastAlert > 0 && current.timestamp - lastAlert in 0 until 10_800_000L) return false
        return samples.any { current.timestamp - it.timestamp in 600_000L..10_800_000L &&
            it.pressureHpa - current.pressureHpa >= 3.0 }
    }

    data class BarometerTrend(
        val deltaHpa: Double,
        val label: String,
        val advice: String
    )

    /**
     * Analyzes barometric pressure change across recent samples (typically up to 3 hours).
     */
    fun analyzeBarometerTrend(samplesDesc: List<Pair<Long, Double>>): BarometerTrend? {
        if (samplesDesc.size < 2) return null
        val latest = samplesDesc.first()
        val windowStart = latest.first - 3L * 60L * 60L * 1000L
        val baseline = samplesDesc.lastOrNull { it.first >= windowStart && it.first < latest.first }
            ?: return null
        val delta = latest.second - baseline.second
        return when {
            delta <= -3.0 -> BarometerTrend(delta, "Falling fast", "Pressure dropped at least 3 hPa. A change in elevation can also cause this.")
            delta <= -1.2 -> BarometerTrend(delta, "Falling", "Weather shifting · clouds or rain possible")
            delta >= 3.0 -> BarometerTrend(delta, "Rising fast", "Rapidly clearing · breezy high pressure")
            delta >= 1.2 -> BarometerTrend(delta, "Rising", "Stabilizing · fair weather ahead")
            else -> BarometerTrend(delta, "Steady", "Stable barometric pressure")
        }
    }

    /**
     * Computes relative altitude change in meters from a reference pressure P0 (hPa)
     * to current pressure P (hPa) using the International Barometric Formula.
     */
    fun computeRelativeAltitudeMeters(currentHpa: Double, referenceHpa: Double): Double {
        if (currentHpa <= 0.0 || referenceHpa <= 0.0) return 0.0
        return 44330.0 * (1.0 - Math.pow(currentHpa / referenceHpa, 0.190294957))
    }
}
