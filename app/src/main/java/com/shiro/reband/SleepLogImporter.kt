package com.shiro.reband

import java.io.OutputStream

interface LoggerChunkSource {
    fun flushLogger() {}
    fun getChunkCounts(): LoggerChunkCounts
    fun getChunkRangeMetadata(requestedChunkCount: Int): ChunkRangeMetadata?
    fun getChunkRangeData(range: ChunkRangeMetadata): ByteArray
    fun supportsStreamingRangeData(): Boolean = false
    fun streamChunkRangeData(
        range: ChunkRangeMetadata,
        output: OutputStream,
        onBytesRead: (bytesRead: Long, totalBytes: Long) -> Unit = { _, _ -> }
    ) {
        val bytes = getChunkRangeData(range)
        output.write(bytes)
        onBytesRead(bytes.size.toLong(), range.byteCount)
    }
    fun deleteChunkRange(range: ChunkRangeMetadata) {}
}

data class ImportProgress(
    val completedChunks: Long,
    val totalChunks: Long,
    val bytesRead: Long = 0L,
    val totalBytes: Long = 0L
)

data class SleepLogImportResult(
    val reportedChunks: Long,
    val archivedChunks: Long,
    val archivedRanges: List<ArchivedChunk>,
    val complete: Boolean,
    val note: String? = null
)

/** Blocking by design: call from an IO executor. Each range is durable before the next read begins. */
class SleepLogImporter(
    private val source: LoggerChunkSource,
    private val archive: SleepLogArchive,
    private val rangeChunkLimit: Int = 64,
    private val onProgress: (ImportProgress) -> Unit = {},
    private val onArchived: (ArchivedChunk) -> Unit = {}
) {
    fun importAvailable(deviceId: String, acknowledgeBandChunks: Boolean = false): SleepLogImportResult {
        require(rangeChunkLimit in 1..LoggerProtocol.MAX_CHUNK_RANGE)
        source.flushLogger()
        val counts = source.getChunkCounts()
        require(counts.logged >= 0 && counts.total >= 0 && counts.logged <= counts.total) {
            "Band returned invalid logger chunk counts (${counts.logged}/${counts.total})"
        }

        var remaining = counts.logged
        var completed = 0L
        val archived = mutableListOf<ArchivedChunk>()
        val seenRanges = mutableSetOf<Pair<Long, Long>>()
        var note: String? = null
        onProgress(ImportProgress(completed, counts.logged))

        while (remaining > 0) {
            // Firmware rejected a derived suffix with 0xA08C0018. Read the exact snapshot,
            // then verify and strip already archived prefix bytes locally.
            val requested = minOf(remaining, if (acknowledgeBandChunks) rangeChunkLimit.toLong()
                else LoggerProtocol.MAX_METADATA_CHUNKS.toLong()).toInt()
            val range = source.getChunkRangeMetadata(requested)
                ?: throw IllegalStateException("Band returned malformed logger range metadata")
            check(LoggerProtocol.isValidRangeMetadata(range, LoggerProtocol.MAX_METADATA_CHUNKS)) {
                "Band returned invalid logger range metadata"
            }
            val rangeKey = range.startSeq to range.endSeq
            val duplicate = seenRanges.any { (start, end) -> start == range.startSeq && end == range.endSeq }
            if (duplicate) {
                note =
                    "Band repeated logger range ${range.startSeq}-${range.endSeq}; this non-destructive import cannot advance because no new chunks were exposed. Saved history is preserved."
                break
            }
            val overlapsThisRun = seenRanges.any { (start, end) ->
                start <= range.endSeq && range.startSeq <= end
            }
            if (overlapsThisRun) {
                note =
                    "Band returned logger range ${range.startSeq}-${range.endSeq} overlapping an already archived range; stopped to avoid storing duplicate chunk data."
                break
            }

            val hasDiskOverlap = archive.hasOverlappingRange(deviceId, range)
            val prefixChain = if (hasDiskOverlap) archive.findContiguousPrefixChain(deviceId, range) else null
            if (hasDiskOverlap && prefixChain == null) {
                note =
                    "Band returned logger range ${range.startSeq}-${range.endSeq} overlapping an already archived range; stopped to avoid storing duplicate chunk data."
                break
            }

            check(LoggerProtocol.isValidRangeMetadata(range, requested)) {
                "Band returned logger range larger than the requested remaining chunk count"
            }
            if (range.byteCount == 0L) {
                throw IllegalStateException("Band reported $remaining chunks but returned an empty logger range")
            }

            val rangeChunks = range.endSeq - range.startSeq + 1
            check(rangeChunks <= remaining) { "Band logger range exceeds the reported remaining chunk count" }

            // Fast path: if the exact contiguous byte range is already archived on disk, skip the
            // multi-megabyte RFCOMM stream transfer completely.
            val alreadyArchivedExact = prefixChain != null &&
                prefixChain.last().range.endSeq == range.endSeq &&
                prefixChain.sumOf { it.range.byteCount } == range.byteCount
            if (alreadyArchivedExact) {
                prefixChain!!.forEach(onArchived)
                seenRanges += rangeKey
                if (acknowledgeBandChunks) {
                    source.deleteChunkRange(range)
                } else {
                    note = "Band logger chunks (${range.startSeq}–${range.endSeq}) are already archived locally."
                }
                completed += rangeChunks
                remaining -= rangeChunks
                onProgress(ImportProgress(completed, counts.logged))
                if (!acknowledgeBandChunks) break
                continue
            }
            val streaming = source.supportsStreamingRangeData()
            val maxAllowedBytes = if (streaming) LoggerProtocol.MAX_STREAM_BYTES else LoggerProtocol.MAX_SNAPSHOT_BYTES
            if (range.byteCount > maxAllowedBytes) {
                val limitMiB = maxAllowedBytes / (1024 * 1024)
                note = "History exceeds the $limitMiB MiB snapshot limit. Saved data is preserved; larger captures need streaming support."
                break
            }

            val stored = if (streaming) {
                var lastReportedBytes = -1L
                val emitStreamProgress: (Long, Long) -> Unit = { bytesRead, totalBytes ->
                    if (bytesRead == totalBytes || bytesRead - lastReportedBytes >= 64 * 1024) {
                        lastReportedBytes = bytesRead
                        val approxRangeChunks = if (totalBytes > 0L) {
                            ((bytesRead * rangeChunks) / totalBytes).coerceIn(0L, rangeChunks)
                        } else 0L
                        onProgress(ImportProgress(completed + approxRangeChunks, counts.logged, bytesRead, totalBytes))
                    }
                }
                if (prefixChain != null) {
                    val sliced = archive.storeVerifiedPrefixExtensionStream(
                        deviceId = deviceId,
                        range = range,
                        prefixChain = prefixChain,
                        writer = { out -> source.streamChunkRangeData(range, out, emitStreamProgress) },
                        onVerifiedPrefix = onArchived
                    )
                    if (sliced == null) {
                        note =
                            "Band returned logger range ${range.startSeq}-${range.endSeq} overlapping an already archived range; stopped to avoid storing duplicate chunk data."
                        break
                    }
                    sliced
                } else {
                    archive.storeStream(deviceId, range) { out ->
                        source.streamChunkRangeData(range, out, emitStreamProgress)
                    }
                }
            } else {
                val bytes = source.getChunkRangeData(range)
                if (prefixChain != null) {
                    val sliced = archive.storeVerifiedPrefixExtension(deviceId, range, prefixChain, bytes, onVerifiedPrefix = onArchived)
                    if (sliced == null) {
                        note =
                            "Band returned logger range ${range.startSeq}-${range.endSeq} overlapping an already archived range; stopped to avoid storing duplicate chunk data."
                        break
                    }
                    sliced
                } else {
                    archive.store(deviceId, range, bytes)
                }
            }

            seenRanges += rangeKey
            // Persist the archive index before any acknowledgement can remove the source copy.
            // A Room failure must leave both the verified raw file and Band data available for retry.
            // Prefix files were reindexed after byte verification, before creating a new tail.
            // A fully covered split range has already indexed every file through that callback.
            if (prefixChain == null || prefixChain.last().range.endSeq < range.endSeq) {
                onArchived(stored)
            }
            if (acknowledgeBandChunks) {
                source.deleteChunkRange(range)
            }
            archived += stored
            completed += rangeChunks
            remaining -= rangeChunks
            onProgress(ImportProgress(completed, counts.logged))
        }

        return SleepLogImportResult(counts.logged, completed, archived, complete = remaining == 0L, note = note)
    }
}
