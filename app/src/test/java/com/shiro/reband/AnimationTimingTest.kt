package com.shiro.reband

import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.abs
import kotlin.random.Random
import org.junit.Assert.*
import org.junit.Test

class AnimationTimingTest {
    private val codec = BandMeTileAnimCodec

    @Test fun playbackUsesFirmwareFloorAndSpansTheLoop() {
        assertEquals(15, codec.minimumTicks("2.0.5202.11"))
        assertEquals(6, codec.minimumTicks("2.0.5202.15"))
        assertEquals(2, codec.minimumTicks("2.0.16.5202"))
        assertEquals(6, codec.minimumTicks("2.0.5300.1"))
        assertEquals(2, codec.timing(20, "2.0.5202.16").count)
        assertEquals(6, codec.timing(1080, "2.0.5202.15").count)
        assertEquals(18, codec.timing(1080, "2.0.5202.16").count)
        val long = codec.timing(18000, "2.0.5202.16")
        assertEquals(60, long.count)
        assertEquals(18000, long.count * long.delayMs)
        assertEquals(8, codec.timing(18000, "2.0.5202.11").count)
    }

    @Test fun firmwarePreincrementStartsWithTheKeyframeAndLoopsCleanly() {
        val frames = List(5) { index -> ShortArray(codec.PIXEL_COUNT) { if (it == index * 2 + 1) 31 else 0 } }
        val stream = codec.encodeB2anFromRgb565(frames, 2, 2)
        val timing = codec.header(stream)
        assertEquals(2, timing.ticks)
        var cursor = ByteBuffer.wrap(stream).order(ByteOrder.LITTLE_ENDIAN).getShort(8).toInt()
        val buffer = ShortArray(codec.PIXEL_COUNT) { -1 }
        repeat(2 * timing.count) { i ->
            cursor = (cursor + 1) % timing.count
            codec.decodeFrameInto(stream, cursor, buffer)
            assertArrayEquals(frames[i % frames.size], buffer)
        }
    }

    @Test fun oversizedStreamsAreResampledAndDeltasAreRebased() {
        val rng = Random(123)
        val frames = List(60) { ShortArray(codec.PIXEL_COUNT) { rng.nextInt(32).toShort() } }
        val stream = codec.encodeB2anFromRgb565(frames, 6)
        val timing = codec.header(stream)
        assertTrue(stream.size <= codec.MAX_B2AN_BYTES)
        assertTrue(timing.count in 2..59)
        assertTrue(abs(timing.count * timing.ticks - 60 * 6) <= timing.count / 2)
        val buffer = ShortArray(codec.PIXEL_COUNT)
        repeat(timing.count) { i ->
            codec.decodeFrameInto(stream, i, buffer)
            assertArrayEquals(frames[i * frames.size / timing.count], buffer)
        }
    }
}
