/**
 * Microsoft Band 2 — Sensor Definitions & Parsers
 * ================================================
 * Ported from libmsftband: libband/sensors.py
 *
 * Each sensor has a numeric ID used when subscribing via the
 * RemoteSubscription facility (0x8F). The Band firmware sends
 * sensor readings as push-service packets whose payload starts
 * with an 8-byte header:
 *   [4B packet_length][1B subscription_type][1B missed_samples][2B sample_size]
 *
 * After the header, the payload contains one or more samples of
 * `sample_size` bytes each.
 */
package com.shiro.reband

/**
 * All known sensor subscription type IDs on the Microsoft Band 2.
 *
 * These IDs are sent as the first argument of the
 * RemoteSubscription_Subscribe command (Facility 0x8F, Code 0).
 */
enum class BandSensor(val id: Int, val label: String) {

    // ─── Accelerometer variants ─────────────────────────────────────
    Accelerometer128MS(0, "Accelerometer (128ms)"),
    Accelerometer32MS(1, "Accelerometer (32ms)"),
    Accelerometer16MS(48, "Accelerometer (16ms)"),

    // ─── Accelerometer + Gyroscope combo ────────────────────────────
    AccelerometerGyroscope128MS(4, "Accel+Gyro (128ms)"),
    AccelerometerGyroscope32MS(5, "Accel+Gyro (32ms)"),
    AccelerometerGyroscope16MS(49, "Accel+Gyro (16ms)"),

    // ─── Individual sensors ─────────────────────────────────────────
    Distance(13, "Distance"),
    Gsr(15, "Galvanic Skin Response"),
    HeartRate(16, "Heart Rate"),
    Pedometer(19, "Pedometer"),
    SkinTemperature(20, "Skin Temperature"),
    UV(21, "UV Index"),
    AmbientLight(25, "Ambient Light"),
    RRInterval(26, "R-R Interval"),
    DeviceContact(35, "Device Contact"),
    BatteryGauge(38, "Battery Gauge"),
    UVFast(40, "UV (fast)"),
    Calories1S(46, "Calories (1s)"),
    Barometer(58, "Barometer"),
    Elevation(71, "Elevation"),

    // ─── Daily-values variants ──────────────────────────────────────
    CaloriesWithDailyValues(107, "Calories (daily)"),
    DistanceWithDailyValues(108, "Distance (daily)"),
    PedometerWithDailyValues(109, "Pedometer (daily)"),
    ElevationWithDailyValues(110, "Elevation (daily)"),
    UVWithDailyValues(111, "UV (daily)"),
    AmbientLightWithDailyValues(112, "Ambient Light (daily)"),
    Gsr200MS(113, "GSR (200ms)"),
    LogEntry(124, "Log Entry");

    /**
     * Map Band 1 Cargo sensor subscriptions to their Band 2 Envoy daily-value equivalents.
     * Matches Microsoft.Band.Sensors.PedometerSensor / BandTypeConstants.GetBandSpecificValue.
     */
    fun toBand2Sensor(): BandSensor = when (this) {
        Pedometer -> PedometerWithDailyValues
        Calories1S -> CaloriesWithDailyValues
        Distance -> DistanceWithDailyValues
        Elevation -> ElevationWithDailyValues
        UV -> UVWithDailyValues
        AmbientLight -> AmbientLightWithDailyValues
        else -> this
    }

    companion object {
        private val byId = entries.associateBy { it.id }
        fun fromId(id: Int): BandSensor? = byId[id]
    }
}

/**
 * Sampling period hints for sensor subscriptions.
 *
 * The actual rate is determined by the sensor variant chosen
 * (e.g., Accelerometer16MS vs Accelerometer128MS), but
 * this provides a way to request a different base interval.
 */
enum class SamplePeriod(val ms: Int) {
    /** Use the sensor's default interval */
    Default(0),
    MS16(16),
    MS32(32),
    MS128(128),
    MS200(200),
    S1(1000)
}

// ─── Additional sensor data classes ────────────────────────────────────

data class HeartRateReading(
    val bpm: Int,
    val quality: Int, // 0=Locked, 1=Acquiring
    val timestamp: Long = System.currentTimeMillis()
)

data class AccelReading(
    val x: Float,
    val y: Float,
    val z: Float,
    val timestamp: Long = System.currentTimeMillis()
)

data class GyroReading(
    val x: Float,
    val y: Float,
    val z: Float,
    val timestamp: Long = System.currentTimeMillis()
)

data class StepReading(
    val steps: Long,                 // Steps today (since midnight reset)
    val totalSteps: Long = steps,    // Lifetime cumulative steps on device
    val timestamp: Long = System.currentTimeMillis()
) {
    val stepsToday: Long get() = steps
}

data class SkinTempReading(
    val tempCelsius: Float,
    val timestamp: Long = System.currentTimeMillis()
)
data class GsrReading(
    val resistance: Int,     // kΩ
    val timestamp: Long = System.currentTimeMillis()
)

data class UVReading(
    val indexLevel: Int,     // 0=None, 1=Low, 2=Med, 3=High, 4=VeryHigh
    val timestamp: Long = System.currentTimeMillis()
) {
    val levelName: String
        get() = when (indexLevel) {
            0 -> "None"
            1 -> "Low"
            2 -> "Medium"
            3 -> "High"
            4 -> "Very High"
            else -> "Unknown ($indexLevel)"
        }
}

data class AmbientLightReading(
    val brightness: Int,     // lux
    val exposureTodaySeconds: Long = 0L,
    val timestamp: Long = System.currentTimeMillis()
)

data class RRIntervalReading(
    val intervalMs: Double,  // milliseconds between R-wave peaks
    val totalSamples: Long = 0L,
    val timestamp: Long = System.currentTimeMillis()
)

data class BarometerReading(
    val airPressureHpa: Double,  // Atmospheric pressure in hPa / mbar
    val temperatureC: Double,    // Sensor temperature in °C (LPS25H formula: 42.5 + raw/480)
    val timestamp: Long = System.currentTimeMillis()
) {
    val pressurePa: Double get() = airPressureHpa * 100.0
}

enum class ContactState(val id: Int, val label: String) {
    NotWorn(0, "Not Worn"),
    Worn(1, "Worn"),
    Unknown(2, "Unknown");

    companion object {
        fun fromId(id: Int): ContactState = when (id) {
            0 -> NotWorn
            1 -> Worn
            else -> Unknown
        }
    }
}

data class DeviceContactReading(
    val wornState: ContactState,
    val gsrContact: ContactState,
    val opticalContact: ContactState,
    val isWorn: Boolean = wornState == ContactState.Worn,
    val timestamp: Long = System.currentTimeMillis()
)

data class ElevationReading(
    val totalGainCm: Long,
    val totalLossCm: Long,
    val stepsAscended: Long,
    val stepsDescended: Long,
    val elevationRate: Int,
    val flightsAscended: Int,
    val flightsDescended: Int,
    val timestamp: Long = System.currentTimeMillis()
) {
    val totalGainMeters: Float get() = totalGainCm / 100.0f
    val totalLossMeters: Float get() = totalLossCm / 100.0f
    val totalGain: Float get() = totalGainMeters
    val totalLoss: Float get() = totalLossMeters
}

data class DistanceReading(
    val totalCm: Long,                 // total centimeters
    val speed: Float,                  // cm/s
    val pace: Float,                   // s/m
    val motionType: Int,               // 0=Unknown, 1=Idle, 2=Walking, 3=Jogging, 4=Running
    val distanceTodayCm: Long = totalCm, // distance today in cm
    val timestamp: Long = System.currentTimeMillis()
) {
    val motionName: String
        get() = when (motionType) {
            0 -> "Unknown"
            1 -> "Idle"
            2 -> "Walking"
            3 -> "Jogging"
            4 -> "Running"
            else -> "?"
        }
}

data class CaloriesReading(
    val totalCalories: Long,           // Calories burned today (or lifetime total)
    val caloriesToday: Long = totalCalories,
    val timestamp: Long = System.currentTimeMillis()
)

/**
 * Header of a sensor reading push-service packet.
 *
 * Layout:
 *   [4B packetLength, LE uint32]
 *   [1B subscriptionType]
 *   [1B missedSamples]
 *   [2B sampleSize, LE uint16]
 */
data class SensorReadingHeader(
    val packetLength: Long,
    val subscriptionType: Int,
    val missedSamples: Int,
    val sampleSize: Int
) {
    companion object {
        const val SIZE = 8

        fun parse(data: ByteArray): SensorReadingHeader? {
            if (data.size < SIZE) return null
            val packetLength = (data[0].toLong() and 0xFF) or
                    ((data[1].toLong() and 0xFF) shl 8) or
                    ((data[2].toLong() and 0xFF) shl 16) or
                    ((data[3].toLong() and 0xFF) shl 24)
            val subscriptionType = data[4].toInt() and 0xFF
            val missedSamples = data[5].toInt() and 0xFF
            val sampleSize = (data[6].toInt() and 0xFF) or
                    ((data[7].toInt() and 0xFF) shl 8)
            return SensorReadingHeader(packetLength, subscriptionType, missedSamples, sampleSize)
        }
    }
}

/**
 * Parser for sensor reading payloads received via push service.
 *
 * Given a raw push packet, extracts the header and dispatches
 * the sample data to the appropriate parser based on sensor type.
 */
object SensorReadingParser {

    /**
     * Attempt to parse a push-service sensor packet (8-byte header).
     * Returns a pair of (BandSensor, parsed reading) or null if unrecognized.
     */
    fun parse(data: ByteArray): Pair<BandSensor, Any>? {
        val header = SensorReadingHeader.parse(data) ?: return null
        val sensor = BandSensor.fromId(header.subscriptionType) ?: return null
        val payload = if (data.size > SensorReadingHeader.SIZE) {
            data.copyOfRange(SensorReadingHeader.SIZE, data.size)
        } else {
            return null
        }
        val reading = parsePayload(sensor, payload) ?: return null
        return sensor to reading
    }

    /**
     * Parse consecutive serialized samples from a RemoteSubscription_GetData RFCOMM buffer.
     * Each sample consists of:
     *   [1B subscriptionType]
     *   [1B missedSamples]
     *   [2B sampleSize LE uint16]
     *   [sampleSize bytes payload]
     */
    fun parseStreamSamples(data: ByteArray): List<Pair<BandSensor, Any>> {
        val results = mutableListOf<Pair<BandSensor, Any>>()
        var offset = 0
        while (offset + 4 <= data.size) {
            val subscriptionType = data[offset].toInt() and 0xFF
            val missedSamples = data[offset + 1].toInt() and 0xFF
            val sampleSize = (data[offset + 2].toInt() and 0xFF) or ((data[offset + 3].toInt() and 0xFF) shl 8)
            offset += 4

            if (offset + sampleSize > data.size) {
                // Incomplete sample at end of buffer
                break
            }

            val payload = data.copyOfRange(offset, offset + sampleSize)
            offset += sampleSize

            val sensor = BandSensor.fromId(subscriptionType)
            if (sensor != null) {
                val reading = parsePayload(sensor, payload)
                if (reading != null) {
                    results.add(sensor to reading)
                }
            }
        }
        return results
    }

    fun parsePayload(sensor: BandSensor, payload: ByteArray): Any? {
        return when (sensor) {
            BandSensor.HeartRate -> parseHeartRateSub(payload)
            BandSensor.Accelerometer128MS,
            BandSensor.Accelerometer32MS,
            BandSensor.Accelerometer16MS -> parseAccelSub(payload)

            BandSensor.AccelerometerGyroscope128MS,
            BandSensor.AccelerometerGyroscope32MS,
            BandSensor.AccelerometerGyroscope16MS -> parseAccelGyroSub(payload)

            BandSensor.Pedometer,
            BandSensor.PedometerWithDailyValues -> parseStepsSub(payload)

            BandSensor.SkinTemperature -> parseSkinTempSub(payload)
            BandSensor.Gsr, BandSensor.Gsr200MS -> parseGsrSub(payload)
            BandSensor.UV, BandSensor.UVFast,
            BandSensor.UVWithDailyValues -> parseUVSub(sensor, payload)

            BandSensor.AmbientLight,
            BandSensor.AmbientLightWithDailyValues -> parseAmbientLightSub(payload)

            BandSensor.RRInterval -> parseRRIntervalSub(payload)
            BandSensor.Barometer -> parseBarometerSub(payload)
            BandSensor.DeviceContact -> parseDeviceContactSub(payload)
            BandSensor.Calories1S,
            BandSensor.CaloriesWithDailyValues -> parseCaloriesSub(payload)

            BandSensor.Distance,
            BandSensor.DistanceWithDailyValues -> parseDistanceSub(payload)

            BandSensor.Elevation,
            BandSensor.ElevationWithDailyValues -> parseElevationSub(payload)

            BandSensor.BatteryGauge -> parseBatteryGaugeSub(payload)
            BandSensor.LogEntry -> payload  // raw bytes
        }
    }

    private fun readInt16LE(data: ByteArray, offset: Int): Int {
        if (offset + 1 >= data.size) return 0
        val raw = (data[offset].toInt() and 0xFF) or ((data[offset + 1].toInt() and 0xFF) shl 8)
        return if (raw >= 0x8000) raw - 0x10000 else raw
    }

    private fun readUInt16LE(data: ByteArray, offset: Int): Int {
        if (offset + 1 >= data.size) return 0
        return (data[offset].toInt() and 0xFF) or ((data[offset + 1].toInt() and 0xFF) shl 8)
    }

    private fun readUInt32LE(data: ByteArray, offset: Int): Long {
        if (offset + 3 >= data.size) return 0L
        return (data[offset].toLong() and 0xFF) or
                ((data[offset + 1].toLong() and 0xFF) shl 8) or
                ((data[offset + 2].toLong() and 0xFF) shl 16) or
                ((data[offset + 3].toLong() and 0xFF) shl 24)
    }

    private fun readInt32LE(data: ByteArray, offset: Int): Int {
        if (offset + 3 >= data.size) return 0
        return (data[offset].toInt() and 0xFF) or
                ((data[offset + 1].toInt() and 0xFF) shl 8) or
                ((data[offset + 2].toInt() and 0xFF) shl 16) or
                ((data[offset + 3].toInt() and 0xFF) shl 24)
    }

    private fun parseHeartRateSub(payload: ByteArray): HeartRateReading? {
        if (payload.size < 2) return null
        val bpm = payload[0].toInt() and 0xFF
        val rawQuality = payload[1].toInt() and 0xFF
        // Band 2: rawQuality >= 6 indicates Locked (0), else Acquiring (1)
        val quality = if (rawQuality >= 6) 0 else 1
        return HeartRateReading(bpm = bpm, quality = quality)
    }

    private fun parseAccelSub(payload: ByteArray): AccelReading? {
        if (payload.size < 6) return null
        val x = readInt16LE(payload, 0) / 4096.0f
        val y = readInt16LE(payload, 2) / 4096.0f
        val z = readInt16LE(payload, 4) / 4096.0f
        return AccelReading(x, y, z)
    }

    private fun parseAccelGyroSub(payload: ByteArray): Pair<AccelReading, GyroReading> {
        val ax = if (payload.size >= 6) readInt16LE(payload, 0) / 4096.0f else 0f
        val ay = if (payload.size >= 6) readInt16LE(payload, 2) / 4096.0f else 0f
        val az = if (payload.size >= 6) readInt16LE(payload, 4) / 4096.0f else 0f
        // Official Microsoft Band 2 Gyroscope conversion factor: 5.0 / 164.0 (0.0304878 deg/s)
        val gx = if (payload.size >= 12) readInt16LE(payload, 6) * (5.0f / 164.0f) else 0f
        val gy = if (payload.size >= 12) readInt16LE(payload, 8) * (5.0f / 164.0f) else 0f
        val gz = if (payload.size >= 12) readInt16LE(payload, 10) * (5.0f / 164.0f) else 0f
        return AccelReading(ax, ay, az) to GyroReading(gx, gy, gz)
    }

    private fun parseStepsSub(payload: ByteArray): StepReading? {
        if (payload.size < 4) return null
        val total = readUInt32LE(payload, 0)
        // Band 2 PedometerWithDailyValues: 8 bytes total [0..3: TotalSteps, 4..7: StepsToday]
        val today = if (payload.size >= 8) readUInt32LE(payload, 4) else total
        return StepReading(steps = today, totalSteps = total)
    }

    private fun parseSkinTempSub(payload: ByteArray): SkinTempReading? {
        if (payload.size < 2) return null
        val raw = readInt16LE(payload, 0)
        return SkinTempReading(raw / 100.0f)
    }

    private fun parseGsrSub(payload: ByteArray): GsrReading? {
        if (payload.size < 5) return null
        // Official Microsoft Band 2 BandGsrReading: 1 byte discarded, then uint32 resistance
        return GsrReading(readUInt32LE(payload, 1).toInt())
    }

    private fun parseUVSub(sensor: BandSensor, payload: ByteArray): UVReading? {
        if (payload.isEmpty()) return null
        return if (sensor == BandSensor.UVWithDailyValues) {
            val uv = payload[0].toInt() and 0xFF
            UVReading(indexLevel = uv)
        } else {
            val uv = if (payload.size >= 4) readUInt16LE(payload, 2) else readUInt16LE(payload, 0)
            UVReading(indexLevel = uv)
        }
    }

    private fun parseAmbientLightSub(payload: ByteArray): AmbientLightReading? {
        if (payload.size < 2) return null
        val lux = readUInt16LE(payload, 0)
        val exposure = if (payload.size >= 6) readUInt32LE(payload, 2) else 0L
        return AmbientLightReading(brightness = lux, exposureTodaySeconds = exposure)
    }

    private fun parseRRIntervalSub(payload: ByteArray): RRIntervalReading? {
        if (payload.size < 6) return null
        val totalSamples = readUInt32LE(payload, 0)
        val sampleCount = readUInt16LE(payload, 4)
        // Official Microsoft Band 2 formula: sampleCount * 0.016592s (~60.27 Hz clock) = sampleCount * 16.592 ms
        val intervalMs = sampleCount * 16.592
        return RRIntervalReading(intervalMs = intervalMs, totalSamples = totalSamples)
    }

    private fun parseBarometerSub(payload: ByteArray): BarometerReading? {
        if (payload.size < 6) return null
        // Official Microsoft Band 2 BarometerData formula:
        // rawAirPressure: int32 / 4096.0 -> hPa
        // rawTemperature: int16 / 480.0 + 42.5 -> °C
        val rawAirPressure = readInt32LE(payload, 0)
        val rawTemp = readInt16LE(payload, 4)
        val airPressureHpa = rawAirPressure / 4096.0
        val tempC = 42.5 + (rawTemp / 480.0)
        return BarometerReading(airPressureHpa = airPressureHpa, temperatureC = tempC)
    }

    private fun parseDeviceContactSub(payload: ByteArray): DeviceContactReading {
        // Official Microsoft Band 2 DeviceContactData format:
        // byte 0 = wornState (0=Not Worn, 1=Worn, 2=Unknown)
        // byte 1 = gsrContact
        // byte 2 = opticalHeartRateContact
        val wornByte = if (payload.isNotEmpty()) payload[0].toInt() and 0xFF else 0
        val gsrByte = if (payload.size > 1) payload[1].toInt() and 0xFF else 2
        val opticalByte = if (payload.size > 2) payload[2].toInt() and 0xFF else 2
        return DeviceContactReading(
            wornState = ContactState.fromId(wornByte),
            gsrContact = ContactState.fromId(gsrByte),
            opticalContact = ContactState.fromId(opticalByte)
        )
    }

    private fun parseCaloriesSub(payload: ByteArray): CaloriesReading? {
        if (payload.size < 4) return null
        val total = readUInt32LE(payload, 0)
        // Band 2 CaloriesWithDailyValues: 8 bytes total [0..3: TotalCalories, 4..7: CaloriesToday]
        val today = if (payload.size >= 8) readUInt32LE(payload, 4) else total
        return CaloriesReading(totalCalories = today, caloriesToday = today)
    }

    private fun parseDistanceSub(payload: ByteArray): DistanceReading? {
        if (payload.size < 13) return null
        val totalCm = readUInt32LE(payload, 0)
        val speed = readUInt32LE(payload, 4).toFloat()
        val pace = readUInt32LE(payload, 8).toFloat()
        val motion = if (payload.size >= 13) payload[12].toInt() and 0xFF else 0
        // Band 2 DistanceWithDailyValues: 17 bytes total [0..3: TotalDist, 4..7: Speed, 8..11: Pace, 12: Motion, 13..16: DistanceToday]
        val todayCm = if (payload.size >= 17) readUInt32LE(payload, 13) else totalCm
        return DistanceReading(totalCm = totalCm, speed = speed, pace = pace, motionType = motion, distanceTodayCm = todayCm)
    }

    private fun parseElevationSub(payload: ByteArray): ElevationReading? {
        if (payload.size < 28) return null
        val gain = readUInt32LE(payload, 0)
        val loss = readUInt32LE(payload, 4)
        val stepsGain = readUInt32LE(payload, 16)
        val stepsLoss = readUInt32LE(payload, 20)
        val rate = readInt16LE(payload, 24)
        val flightsUp = if (payload.size >= 42) readUInt32LE(payload, 26).toInt() else readUInt16LE(payload, 26)
        val flightsDown = if (payload.size >= 42) readUInt32LE(payload, 30).toInt() else if (payload.size >= 30) readUInt16LE(payload, 28) else 0
        return ElevationReading(
            totalGainCm = gain,
            totalLossCm = loss,
            stepsAscended = stepsGain,
            stepsDescended = stepsLoss,
            elevationRate = rate,
            flightsAscended = flightsUp,
            flightsDescended = flightsDown
        )
    }

    private fun parseBatteryGaugeSub(payload: ByteArray): BatteryInfo? {
        if (payload.isEmpty()) return null
        val pct = (payload[0].toInt() and 0xFF).coerceIn(0, 100)
        return BatteryInfo(pct)
    }
}
