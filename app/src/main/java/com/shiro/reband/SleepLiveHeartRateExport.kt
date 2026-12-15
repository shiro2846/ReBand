package com.shiro.reband

import java.security.MessageDigest

/** Saved live HR uses phone receipt time, not the Band logger's reconstructed clock. */
class SleepLiveHeartRateExport private constructor(
    val deviceKey: String,
    val startTime: Long,
    val endTime: Long,
    val sampleCount: Int,
    val csvBytes: ByteArray
) {
    val status: String get() = if (sampleCount == 0) "no_saved_samples" else "available"
    val sha256: String = MessageDigest.getInstance("SHA-256").digest(csvBytes)
        .joinToString("") { "%02x".format(it) }

    companion object {
        fun create(session: BandSleepSessionEntity, samples: List<BandSleepSampleEntity>): SleepLiveHeartRateExport {
            require(session.startTime > 0 && session.endTime > session.startTime) { "Invalid live HR export time range" }
            val eligible = samples.filter {
                it.deviceKey == session.deviceKey && it.source == "LIVE_BAND" &&
                    it.timestamp >= session.startTime && it.timestamp < session.endTime &&
                    it.heartRateBpm in 1..255
            }.distinctBy { it.timestamp }.sortedBy { it.timestamp }
            val csv = buildString {
                append("phoneReceiptTimeEpochMillis,heartRateBpm,source\n")
                eligible.forEach { append("${it.timestamp},${it.heartRateBpm},LIVE_BAND\n") }
            }
            return SleepLiveHeartRateExport(session.deviceKey, session.startTime, session.endTime,
                eligible.size, csv.toByteArray(Charsets.UTF_8))
        }
    }
}
