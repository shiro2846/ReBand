package com.shiro.reband

/** Protocol validation shared by logger range import and parser tests. */
object LoggerProtocol {
    const val MAX_CHUNK_RANGE = 256
    // The original SDK requests whole-buffer metadata separately from bounded data transfers.
    const val MAX_METADATA_CHUNKS = 12288
    // In-memory snapshot cap for non-streaming LoggerChunkSource implementations.
    const val MAX_SNAPSHOT_BYTES = 4L * 1024 * 1024
    const val MAX_BYTES_PER_CHUNK = 4096
    // Streaming sources write directly to disk in 32 KiB blocks up to the full Band flash buffer.
    const val MAX_STREAM_BYTES = MAX_METADATA_CHUNKS.toLong() * MAX_BYTES_PER_CHUNK

    /**
     * The Band SDK serializes range metadata as start sequence, end sequence, byte count.
     * Returns null when the response is incomplete or violates the SDK's size/order bounds.
     */
    fun parseRangeMetadata(raw: ByteArray, requestedChunkCount: Int): ChunkRangeMetadata? {
        if (requestedChunkCount !in 1..MAX_METADATA_CHUNKS || raw.size < 12) return null
        val metadata = ChunkRangeMetadata(
            startSeq = uint32le(raw, 0),
            endSeq = uint32le(raw, 4),
            byteCount = uint32le(raw, 8)
        )
        return metadata.takeIf { isValidRangeMetadata(it, requestedChunkCount) }
    }

    fun isValidRangeMetadata(metadata: ChunkRangeMetadata, requestedChunkCount: Int): Boolean {
        if (requestedChunkCount !in 1..MAX_METADATA_CHUNKS) return false
        if (metadata.startSeq !in 0..0xffff_ffffL || metadata.endSeq !in 0..0xffff_ffffL) return false
        if (metadata.byteCount !in 0..0xffff_ffffL) return false
        if (metadata.byteCount > requestedChunkCount.toLong() * MAX_BYTES_PER_CHUNK) return false
        if (metadata.byteCount > 0 && metadata.endSeq < metadata.startSeq) return false
        if (metadata.byteCount == 0L) return true
        val sequenceCount = metadata.endSeq - metadata.startSeq + 1
        if (sequenceCount !in 1..requestedChunkCount.toLong()) return false
        if (metadata.byteCount > sequenceCount * MAX_BYTES_PER_CHUNK) return false
        return true
    }

    private fun uint32le(bytes: ByteArray, offset: Int): Long =
        (bytes[offset].toLong() and 0xff) or
                ((bytes[offset + 1].toLong() and 0xff) shl 8) or
                ((bytes[offset + 2].toLong() and 0xff) shl 16) or
                ((bytes[offset + 3].toLong() and 0xff) shl 24)
}
