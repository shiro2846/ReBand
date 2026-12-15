package com.shiro.reband

import androidx.room.ColumnInfo
import androidx.room.Entity
import androidx.room.Index

@Entity(
    tableName = "sleep_log_archive",
    primaryKeys = ["deviceKey", "startSeq", "endSeq"],
    indices = [Index(value = ["deviceKey", "importedAt"])]
)
data class SleepLogArchiveEntity(
    val deviceKey: String,
    val startSeq: Long,
    val endSeq: Long,
    val byteCount: Long,
    val fileName: String,
    val sha256: String,
    val importedAt: Long = System.currentTimeMillis()
) {
    companion object {
        fun from(chunk: ArchivedChunk) = SleepLogArchiveEntity(
            deviceKey = chunk.deviceKey,
            startSeq = chunk.range.startSeq,
            endSeq = chunk.range.endSeq,
            byteCount = chunk.range.byteCount,
            fileName = chunk.file.name,
            sha256 = chunk.sha256
        )
    }
}

@Entity(tableName = "archive_replay_revisions", primaryKeys = ["deviceKey"])
data class ArchiveReplayRevision(val deviceKey: String, val revision: String)

@Entity(tableName = "sleep_summary_evidence", primaryKeys = ["deviceKey", "payloadSha256"],
    indices = [Index(value = ["deviceKey", "sessionStartTime"])])
data class SleepSummaryEvidenceEntity(
    val deviceKey: String,
    val payloadSha256: String,
    val sessionStartTime: Long,
    val sessionEndTime: Long,
    val summaryFingerprint: String,
    val payloadHex: String,
    val recordVersion: Int,
    val decoderVersion: String,
    val streamOffset: Long,
    val sourceLocationsJson: String
)

@Entity(
    tableName = "band_sleep_sessions",
    primaryKeys = ["deviceKey", "startTime"],
    indices = [Index(value = ["deviceKey", "startTime"])]
)
data class BandSleepSessionEntity(
    val deviceKey: String,
    val startTime: Long,                 // Epoch millis
    val endTime: Long,                   // Epoch millis
    val durationSeconds: Long,
    val timesWokeUp: Long,
    val timeAwakeSeconds: Long,
    val timeAsleepSeconds: Long,
    val caloriesBurned: Long,
    val restingHeartRate: Long,
    val timeToFallAsleepSeconds: Long,
    val feeling: String,                 // FeelingType name
    val importedAt: Long = System.currentTimeMillis(),
    val restfulSleepSeconds: Long = 0L,
    val restlessSleepSeconds: Long = 0L,
    val lowestHeartRate: Int = 0,
    val peakHeartRate: Int = 0,
    val isAutoDetected: Boolean = false,
    val nativeEfficiency: Int? = null,
    @ColumnInfo(defaultValue = "'LEGACY_UNVERIFIED'")
    val summarySource: String = "LEGACY_UNVERIFIED"
) {
    val durationMinutes: Long get() = durationSeconds / 60
    val sleepMinutes: Long get() = timeAsleepSeconds / 60
    val awakeMinutes: Long get() = timeAwakeSeconds / 60
    val fallAsleepMinutes: Long get() = timeToFallAsleepSeconds / 60
    val sleepEfficiency: Int get() = sleepEfficiencyPercent(nativeEfficiency, timeAsleepSeconds, durationSeconds)
    val fallAsleepTime: Long get() = startTime + (timeToFallAsleepSeconds * 1000L)
    val wakeUpTime: Long get() = endTime

    companion object {
        fun from(deviceKey: String, stats: BandSleepStatistics) = BandSleepSessionEntity(
            deviceKey = deviceKey,
            startTime = stats.timestamp,
            endTime = stats.endTime,
            durationSeconds = stats.durationSeconds,
            timesWokeUp = stats.timesWokeUp,
            timeAwakeSeconds = stats.timeAwakeSeconds,
            timeAsleepSeconds = stats.timeAsleepSeconds,
            caloriesBurned = stats.caloriesBurned,
            restingHeartRate = stats.restingHeartRate,
            timeToFallAsleepSeconds = stats.timeToFallAsleepSeconds,
            feeling = stats.feeling.name,
            nativeEfficiency = stats.nativeEfficiency?.takeIf { it in 0..100 },
            summarySource = "FIRMWARE_SUMMARY"
        )
    }
}


/** Only recorded observations belong here; null stages remain unknown. */
@Entity(
    tableName = "band_sleep_samples",
    primaryKeys = ["deviceKey", "timestamp", "source"]
)
data class BandSleepSampleEntity(
    val deviceKey: String,
    val timestamp: Long,
    val heartRateBpm: Int? = null,
    val stage: String? = null,
    val source: String = "LIVE_BAND"
) {
    init {
        require(stage == null || stage in setOf("AWAKE", "ASLEEP", "LIGHT", "DEEP", "UNKNOWN")) {
            "Unrecognized sleep stage: $stage"
        }
    }
}

/**
 * Raw multi-sensor observation extracted from Band logger flash memory.
 * Preserves every distinct sample moment and its stream attributes (HR, quality,
 * movement/steps, skin temp, GSR, sleep state) without destructive timestamp deduplication.
 */
@Entity(
    tableName = "band_raw_observations",
    primaryKeys = ["deviceKey", "sequenceId", "streamTag", "sampleIndexInSequence"],
    indices = [
        Index(value = ["deviceKey", "timestamp"]),
        Index(value = ["timestamp"])
    ]
)
data class BandRawObservationEntity(
    val deviceKey: String,
    val sequenceId: Long,
    val streamTag: Int, // e.g. 0x80 HR, 0x82 Steps, 0x42 Temp, 0x68 GSR, 0x99 Sleep, 0xD0 Marker
    val sampleIndexInSequence: Int,
    val timestamp: Long, // Cadence-recovered epoch millis
    val heartRateBpm: Int? = null,
    val hrAccuracy: Int? = null,
    val stepCount: Long? = null,
    val stepDelta: Int? = null,
    val skinTempCelsius: Double? = null,
    val gsrOhms: Long? = null,
    val sleepType: Int? = null,
    val segmentType: Int? = null,
    val markerAction: Int? = null,
    val markerActivity: Int? = null,
    val rawPayloadHex: String? = null
)


@Entity(tableName = "retired_sleep_exports", primaryKeys = ["deviceKey", "startTime"])
data class RetiredSleepExport(val deviceKey: String, val startTime: Long)
