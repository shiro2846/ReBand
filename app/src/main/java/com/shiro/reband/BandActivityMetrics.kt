package com.shiro.reband

import android.content.Context
import java.nio.ByteBuffer
import java.nio.ByteOrder

/**
 * Official Microsoft Band Run tile on-wrist display metrics (RunDisplayMetricType.java).
 * Band 2 (Envoy) displays 7 slots (14 bytes); Band 1 (Cargo) displays 5 slots (10 bytes).
 */
enum class BandRunDisplayMetric(val code: Int, val label: String, val band2Only: Boolean = false) {
    DURATION(0, "Duration"),
    HEART_RATE(1, "Heart Rate"),
    CALORIES(2, "Calories"),
    DISTANCE(3, "Distance"),
    PACE(4, "Pace"),
    NONE(5, "None", band2Only = true),
    ELEVATION_GAIN(6, "Elevation Gain", band2Only = true),
    AVERAGE_PACE(7, "Avg Pace", band2Only = true),
    TIME(8, "Time of Day", band2Only = true);

    companion object {
        private val byCode = entries.associateBy { it.code }
        fun fromCode(code: Int): BandRunDisplayMetric = byCode[code] ?: DURATION

        val DEFAULT_BAND2: List<BandRunDisplayMetric> = listOf(
            DURATION, HEART_RATE, CALORIES, DISTANCE, PACE, ELEVATION_GAIN, AVERAGE_PACE
        )
        val DEFAULT_BAND1: List<BandRunDisplayMetric> = listOf(
            DURATION, HEART_RATE, CALORIES, DISTANCE, PACE
        )
    }
}

/**
 * Official Microsoft Band Bike tile on-wrist display metrics (BikeDisplayMetricType.java).
 * Band 2 (Envoy) displays 7 slots (14 bytes); Band 1 (Cargo) displays 6 slots (12 bytes).
 */
enum class BandBikeDisplayMetric(val code: Int, val label: String, val band2Only: Boolean = false) {
    NONE(0, "None"),
    DURATION(1, "Duration"),
    HEART_RATE(2, "Heart Rate"),
    CALORIES(3, "Calories"),
    DISTANCE(4, "Distance"),
    SPEED(5, "Speed"),
    ELEVATION_GAIN(6, "Elevation Gain", band2Only = true),
    AVERAGE_SPEED(7, "Avg Speed", band2Only = true),
    TIME(8, "Time of Day", band2Only = true);

    companion object {
        private val byCode = entries.associateBy { it.code }
        fun fromCode(code: Int): BandBikeDisplayMetric = byCode[code] ?: NONE

        val DEFAULT_BAND2: List<BandBikeDisplayMetric> = listOf(
            DURATION, HEART_RATE, CALORIES, DISTANCE, SPEED, ELEVATION_GAIN, AVERAGE_SPEED
        )
        val DEFAULT_BAND1: List<BandBikeDisplayMetric> = listOf(
            DURATION, HEART_RATE, CALORIES, DISTANCE, SPEED, NONE
        )
    }
}

/**
 * Exact binary serializer/deserializer matching Microsoft Health's CargoRunDisplayMetrics
 * and CargoBikeDisplayMetrics.
 */
object BandActivityMetricsCodec {

    fun runSlotCount(bandClass: BandClass): Int = if (bandClass == BandClass.CARGO) 5 else 7
    fun bikeSlotCount(bandClass: BandClass): Int = if (bandClass == BandClass.CARGO) 6 else 7

    fun encodeRunMetrics(metrics: List<BandRunDisplayMetric>, bandClass: BandClass = BandClass.ENVOY): ByteArray {
        val slots = runSlotCount(bandClass)
        val seen = mutableSetOf<BandRunDisplayMetric>()
        for (m in metrics.take(slots)) {
            if (m != BandRunDisplayMetric.NONE && !seen.add(m)) {
                throw IllegalArgumentException("Duplicate Run display metric: ${m.label}")
            }
        }
        val buf = ByteBuffer.allocate(slots * 2).order(ByteOrder.LITTLE_ENDIAN)
        for (i in 0 until slots) {
            val m = metrics.getOrNull(i) ?: BandRunDisplayMetric.NONE
            buf.putShort(m.code.toShort())
        }
        return buf.array()
    }

    fun decodeRunMetrics(raw: ByteArray, bandClass: BandClass = BandClass.ENVOY): List<BandRunDisplayMetric> {
        val slots = runSlotCount(bandClass)
        if (raw.size < slots * 2) return if (bandClass == BandClass.CARGO) BandRunDisplayMetric.DEFAULT_BAND1 else BandRunDisplayMetric.DEFAULT_BAND2
        val buf = ByteBuffer.wrap(raw).order(ByteOrder.LITTLE_ENDIAN)
        return List(slots) { BandRunDisplayMetric.fromCode(buf.short.toInt() and 0xFFFF) }
    }

    fun encodeBikeMetrics(metrics: List<BandBikeDisplayMetric>, bandClass: BandClass = BandClass.ENVOY): ByteArray {
        val slots = bikeSlotCount(bandClass)
        val seen = mutableSetOf<BandBikeDisplayMetric>()
        for (m in metrics.take(slots)) {
            if (m != BandBikeDisplayMetric.NONE && !seen.add(m)) {
                throw IllegalArgumentException("Duplicate Bike display metric: ${m.label}")
            }
        }
        val buf = ByteBuffer.allocate(slots * 2).order(ByteOrder.LITTLE_ENDIAN)
        for (i in 0 until slots) {
            val m = metrics.getOrNull(i) ?: BandBikeDisplayMetric.NONE
            buf.putShort(m.code.toShort())
        }
        return buf.array()
    }

    fun decodeBikeMetrics(raw: ByteArray, bandClass: BandClass = BandClass.ENVOY): List<BandBikeDisplayMetric> {
        val slots = bikeSlotCount(bandClass)
        if (raw.size < slots * 2) return if (bandClass == BandClass.CARGO) BandBikeDisplayMetric.DEFAULT_BAND1 else BandBikeDisplayMetric.DEFAULT_BAND2
        val buf = ByteBuffer.wrap(raw).order(ByteOrder.LITTLE_ENDIAN)
        return List(slots) { BandBikeDisplayMetric.fromCode(buf.short.toInt() and 0xFFFF) }
    }

    fun encodeBikeSplitMultiplier(multiplier: Int): ByteArray {
        val clamped = multiplier.coerceIn(1, 255)
        return ByteBuffer.allocate(4).order(ByteOrder.LITTLE_ENDIAN).putInt(clamped).array()
    }

    fun decodeBikeSplitMultiplier(raw: ByteArray): Int {
        if (raw.size < 4) return 5
        return ByteBuffer.wrap(raw, 0, 4).order(ByteOrder.LITTLE_ENDIAN).int.coerceIn(1, 255)
    }
}

data class BandActivityMetricsConfig(
    val runMetrics: List<BandRunDisplayMetric> = BandRunDisplayMetric.DEFAULT_BAND2,
    val bikeMetrics: List<BandBikeDisplayMetric> = BandBikeDisplayMetric.DEFAULT_BAND2,
    val bikeSplitMultiplier: Int = 5
)

object BandActivityMetricsPreferences {
    private const val PREFS_NAME = "band_activity_metrics_prefs"
    private const val KEY_RUN_METRICS = "run_metrics_csv"
    private const val KEY_BIKE_METRICS = "bike_metrics_csv"
    private const val KEY_BIKE_SPLIT = "bike_split_multiplier"

    fun load(context: Context): BandActivityMetricsConfig {
        val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        val runCsv = prefs.getString(KEY_RUN_METRICS, null)
        val bikeCsv = prefs.getString(KEY_BIKE_METRICS, null)
        val runList = runCsv?.split(",")?.mapNotNull { it.toIntOrNull() }?.map { BandRunDisplayMetric.fromCode(it) }
            ?.takeIf { it.size >= 5 } ?: BandRunDisplayMetric.DEFAULT_BAND2
        val bikeList = bikeCsv?.split(",")?.mapNotNull { it.toIntOrNull() }?.map { BandBikeDisplayMetric.fromCode(it) }
            ?.takeIf { it.size >= 6 } ?: BandBikeDisplayMetric.DEFAULT_BAND2
        val split = prefs.getInt(KEY_BIKE_SPLIT, 5).coerceIn(1, 255)
        return BandActivityMetricsConfig(runList, bikeList, split)
    }

    fun save(context: Context, config: BandActivityMetricsConfig) {
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE).edit()
            .putString(KEY_RUN_METRICS, config.runMetrics.joinToString(",") { it.code.toString() })
            .putString(KEY_BIKE_METRICS, config.bikeMetrics.joinToString(",") { it.code.toString() })
            .putInt(KEY_BIKE_SPLIT, config.bikeSplitMultiplier.coerceIn(1, 255))
            .apply()
    }
}
