package com.shiro.reband

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class LoggerRangeProtocolTest {
    @Test
    fun metadataCanDescribeMoreChunksThanOneDataTransfer() {
        val raw = uint32le(17871) + uint32le(18316) + uint32le(446L * 4096)
        assertEquals(ChunkRangeMetadata(17871, 18316, 446L * 4096),
            LoggerProtocol.parseRangeMetadata(raw, requestedChunkCount = 446))
        assertEquals(ChunkRangeMetadata(17871, 18316, 446L * 4096),
            BandCommands.LoggerGetChunkRangeMetadata.responseParser(raw))
    }

    @Test
    fun parsesTwelveByteMetadataInBandFieldOrder() {
        val metadata = LoggerProtocol.parseRangeMetadata(
            uint32le(12) + uint32le(19) + uint32le(7000),
            requestedChunkCount = 8
        )

        assertEquals(ChunkRangeMetadata(12, 19, 7000), metadata)
    }

    @Test
    fun rejectsShortMetadata() {
        assertNull(LoggerProtocol.parseRangeMetadata(ByteArray(11), requestedChunkCount = 1))
    }

    @Test
    fun rejectsReversedSequenceRange() {
        assertNull(LoggerProtocol.parseRangeMetadata(
            uint32le(20) + uint32le(19) + uint32le(1),
            requestedChunkCount = 2
        ))
    }

    @Test
    fun rejectsByteCountAboveSdkChunkBound() {
        assertNull(LoggerProtocol.parseRangeMetadata(
            uint32le(1) + uint32le(1) + uint32le(4097),
            requestedChunkCount = 1
        ))
    }

    @Test
    fun liveMetadataCommandParserRejectsImpossibleRange() {
        val parsed = BandCommands.LoggerGetChunkRangeMetadata.responseParser(
            uint32le(1) + uint32le(1) + uint32le(256L * 4096 + 1)
        )

        assertNull(parsed)
    }

    private fun uint32le(value: Long): ByteArray = byteArrayOf(
        value.toByte(), (value shr 8).toByte(), (value shr 16).toByte(), (value shr 24).toByte()
    )
}
