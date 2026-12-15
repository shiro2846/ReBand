package com.shiro.reband

import java.security.MessageDigest

const val ARCHIVE_SLEEP_SUMMARY_SOURCE = "ARCHIVE_SUMMARY_V7"
const val ARCHIVE_SLEEP_DECODER_VERSION = "SLEEP_SUMMARY_V7_1"

data class ArchiveRecordSpan(val fileName: String, val sha256: String, val byteOffset: Long, val byteCount: Long)

data class RecoveredSleepSummary(
    val session: BandSleepSessionEntity,
    val payloadHex: String,
    val payloadSha256: String,
    val streamOffset: Long,
    val sourceSpans: List<ArchiveRecordSpan>,
    val decoderVersion: String = ARCHIVE_SLEEP_DECODER_VERSION
)

fun decodeArchivedSleepSummary(
    payload: ByteArray,
    deviceKey: String,
    streamOffset: Long,
    archives: List<ArchivedChunk> = emptyList()
): RecoveredSleepSummary? {
    if (payload.size != 54) return null
    val stats = parseSleepStatistics(payload)?.takeIf { it.version == 7 } ?: return null
    fun u32(offset: Int) = (0..3).sumOf { (payload[offset + it].toLong() and 255) shl (it * 8) }
    val duration = u32(10)
    if (u32(18) + u32(22) > duration || u32(46) > duration || stats.restingHeartRate !in 0..255) return null
    val session = BandSleepSessionEntity.from(deviceKey, stats).copy(summarySource = ARCHIVE_SLEEP_SUMMARY_SOURCE)
    var offset = 0L
    val end = streamOffset + payload.size + 2L
    val spans = archives.sortedBy { it.range.startSeq }.mapNotNull { archive ->
        require(archive.deviceKey == deviceKey) { "Archive belongs to another Band" }
        val start = maxOf(streamOffset, offset)
        val stop = minOf(end, offset + archive.range.byteCount)
        val span = if (stop > start) ArchiveRecordSpan(archive.file.name, archive.sha256, start - offset, stop - start) else null
        offset += archive.range.byteCount
        span
    }
    require(archives.isEmpty() || spans.sumOf { it.byteCount } == payload.size + 2L) { "Sleep record is outside the archive bounds" }
    return RecoveredSleepSummary(session, payload.joinToString("") { "%02x".format(it) }, sleepDigest(payload), streamOffset, spans)
}

/** Compare aggregate values only; capture time and provenance must not create a conflict. */
fun sleepSummaryFingerprint(session: BandSleepSessionEntity): String = with(session) {
    sleepDigest(listOf(startTime, endTime, durationSeconds, timesWokeUp, timeAwakeSeconds,
        timeAsleepSeconds, caloriesBurned, restingHeartRate, timeToFallAsleepSeconds,
        feeling, nativeEfficiency).joinToString("|").toByteArray(Charsets.UTF_8))
}

fun mergeSleepSummary(existing: BandSleepSessionEntity, incoming: BandSleepSessionEntity): BandSleepSessionEntity {
    require(existing.deviceKey == incoming.deviceKey && existing.startTime == incoming.startTime)
    fun priority(source: String) = when (source) {
        "FIRMWARE_SUMMARY" -> 3
        ARCHIVE_SLEEP_SUMMARY_SOURCE -> 2
        AutoSleepSessionDetector.AUTO_DETECTED_SLEEP_SOURCE -> 1
        else -> 0
    }
    if (priority(incoming.summarySource) > priority(existing.summarySource) ||
        incoming.summarySource == "FIRMWARE_SUMMARY" && existing.summarySource == "FIRMWARE_SUMMARY" &&
        sleepSummaryFingerprint(incoming) != sleepSummaryFingerprint(existing)) {
        return incoming.copy(importedAt = existing.importedAt)
    }
    return existing
}

private fun sleepDigest(bytes: ByteArray): String = MessageDigest.getInstance("SHA-256")
    .digest(bytes).joinToString("") { "%02x".format(it) }
