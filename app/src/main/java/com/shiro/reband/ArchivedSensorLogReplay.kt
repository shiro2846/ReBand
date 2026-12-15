package com.shiro.reband

import java.io.ByteArrayInputStream
import java.io.InputStream
import java.io.SequenceInputStream
import java.security.MessageDigest
import java.util.Enumeration

/** Replays contiguous, integrity-checked logger ranges without resetting the record decoder. */
object ArchivedSensorLogReplay {
    // Increment when changes to decoding or replay need to rebuild existing derived rows.
    private const val REPLAY_VERSION = 1

    fun revision(chunks: List<ArchivedChunk>): String {
        val digest = MessageDigest.getInstance("SHA-256")
        digest.update(REPLAY_VERSION.toString().toByteArray())
        for (chunk in chunks) {
            require(chunk.file.isFile && chunk.file.length() == chunk.range.byteCount) {
                "Archived logger range is missing or truncated"
            }
            val metadata = "\n${chunk.file.name}\t${chunk.range.startSeq}\t${chunk.range.endSeq}" +
                    "\t${chunk.range.byteCount}\t${chunk.sha256}\t${chunk.file.lastModified()}"
            digest.update(metadata.toByteArray())
        }
        return digest.digest().joinToString("") { "%02x".format(it) }
    }

    /**
     * Selects the latest contiguous, non-overlapping chain of [ArchivedChunk]s for a single device.
     * Useful when Room contains historical ranges separated by an earlier buffer reset or gap.
     */
    fun selectLatestContiguousChain(chunks: List<ArchivedChunk>): List<ArchivedChunk> {
        if (chunks.isEmpty()) return emptyList()
        require(chunks.map { it.deviceKey }.distinct().size <= 1) {
            "Cannot replay logger ranges from different Bands together"
        }
        val deduplicated = chunks
            .distinctBy { it.range.startSeq to it.range.endSeq }
            .sortedWith(compareBy<ArchivedChunk> { it.range.startSeq }.thenBy { it.range.endSeq })

        // Keep alternatives that overlap: a shorter early range must not hide a newer
        // contiguous chain. For each endpoint, retain the chain with the earliest start.
        data class Link(val chunk: ArchivedChunk, val prefix: Link?, val firstStart: Long)
        val bestChainByEnd = mutableMapOf<Long, Link>()
        for (chunk in deduplicated) {
            val prefix = bestChainByEnd[chunk.range.startSeq - 1]
            val firstStart = prefix?.firstStart ?: chunk.range.startSeq
            val previous = bestChainByEnd[chunk.range.endSeq]
            if (previous == null || firstStart < previous.firstStart) {
                bestChainByEnd[chunk.range.endSeq] = Link(chunk, prefix, firstStart)
            }
        }
        val latest = bestChainByEnd.maxByOrNull { it.key }?.value
        return generateSequence(latest) { it.prefix }.map { it.chunk }.toList().asReversed()
    }

    fun open(archive: SleepLogArchive, chunks: List<ArchivedChunk>): InputStream {
        val ordered = chunks.sortedBy { it.range.startSeq }
        require(ordered.map { it.deviceKey }.distinct().size <= 1) {
            "Cannot replay logger ranges from different Bands together"
        }
        ordered.zipWithNext().forEach { (previous, next) ->
            require(next.range.startSeq > previous.range.endSeq) {
                "Archived logger ranges overlap at sequence ${next.range.startSeq}; replay stopped to avoid duplicate samples"
            }
            require(next.range.startSeq == previous.range.endSeq + 1) {
                "Archived logger history has a gap after sequence ${previous.range.endSeq}; replay stopped to avoid joining incomplete records"
            }
        }
        val iterator = ordered.iterator()
        // Open and verify one bounded range at a time; closing the sequence also closes its
        // remaining streams. Records may span any number of contiguous archive boundaries.
        return SequenceInputStream(object : Enumeration<InputStream> {
            override fun hasMoreElements(): Boolean = iterator.hasNext()
            override fun nextElement(): InputStream = archive.openVerifiedStream(iterator.next())
        })
    }
}
