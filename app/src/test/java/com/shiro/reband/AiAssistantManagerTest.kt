package com.shiro.reband

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.assertThrows
import org.junit.Test
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.util.concurrent.Executor

class AiAssistantManagerTest {

    @Test fun queuedAutomaticBriefChecksPermissionWhenItRuns() {
        val pending = ArrayDeque<Runnable>()
        val executor = Executor { pending.addLast(it) }
        var enabled = true
        var requests = 0

        AiAssistantManager.enqueueTextRequest(executor, { enabled }) { requests++ }
        enabled = false
        pending.removeFirst().run()
        assertEquals(0, requests)

        AiAssistantManager.enqueueTextRequest(executor, null) { requests++ }
        pending.removeFirst().run()
        assertEquals(1, requests)
    }

    @Test fun http500IsAnErrorAndClosesTheConnection() {
        var closed = false
        val connection = object : HttpURLConnection(URL("http://localhost/")) {
            override fun getResponseCode() = 500
            override fun disconnect() { closed = true }
            override fun usingProxy() = false
            override fun connect() = Unit
            override fun getErrorStream() = "offline".byteInputStream()
        }
        val error = assertThrows(IOException::class.java) { AiAssistantManager.readHttpResponse(connection) }
        assertTrue(error.message.orEmpty().contains("500"))
        assertTrue(closed)
    }

    @Test
    fun testSanitizeForBandStripsMarkdown() {
        val markdownText = "### Weather Update\n**Paris** is currently *sunny* with `22°C`.\n- Rain: 0%\n- Wind: 10km/h"
        val clean = AiAssistantManager.sanitizeForBand(markdownText)

        assertFalse(clean.contains("###"))
        assertFalse(clean.contains("**"))
        assertFalse(clean.contains("`"))
        assertTrue(clean.contains("Paris is currently sunny with 22°C."))
        assertTrue(clean.contains("Rain: 0%"))
    }

    @Test
    fun testSanitizeForBandTruncatesLongResponses() {
        val longText = "A".repeat(500)
        val clean = AiAssistantManager.sanitizeForBand(longText)

        assertEquals(318, clean.length) // 317 chars + 1 ellipsis char '…'
        assertTrue(clean.endsWith("…"))
    }

    @Test
    fun testPcmToWavGeneratesValidRiffHeader() {
        val dummyPcm = ByteArray(320) { it.toByte() }
        val wav = AiAssistantManager.pcmToWav(dummyPcm, sampleRate = 16000, channels = 1, bitsPerSample = 16)

        assertEquals(44 + 320, wav.size)

        // RIFF header
        assertEquals('R'.code.toByte(), wav[0])
        assertEquals('I'.code.toByte(), wav[1])
        assertEquals('F'.code.toByte(), wav[2])
        assertEquals('F'.code.toByte(), wav[3])

        // WAVE marker
        assertEquals('W'.code.toByte(), wav[8])
        assertEquals('A'.code.toByte(), wav[9])
        assertEquals('V'.code.toByte(), wav[10])
        assertEquals('E'.code.toByte(), wav[11])

        // fmt marker
        assertEquals('f'.code.toByte(), wav[12])
        assertEquals('m'.code.toByte(), wav[13])
        assertEquals('t'.code.toByte(), wav[14])
        assertEquals(' '.code.toByte(), wav[15])

        // Audio format = 1 (PCM)
        assertEquals(1, wav[20].toInt())
        assertEquals(0, wav[21].toInt())

        // Channels = 1
        assertEquals(1, wav[22].toInt())
        assertEquals(0, wav[23].toInt())

        // Sample rate = 16000 (0x3E80 -> LE 0x80, 0x3E, 0x00, 0x00)
        assertEquals(0x80.toByte(), wav[24])
        assertEquals(0x3E.toByte(), wav[25])

        // data marker
        assertEquals('d'.code.toByte(), wav[36])
        assertEquals('a'.code.toByte(), wav[37])
        assertEquals('t'.code.toByte(), wav[38])
        assertEquals('a'.code.toByte(), wav[39])

        // Data payload verified
        val payload = wav.copyOfRange(44, wav.size)
        assertArrayEquals(dummyPcm, payload)
    }

    @Test
    fun testDefaultGeminiModelIsCurrentSupported() {
        assertEquals("gemini-4-hydrogen", AiAssistantManager.DEFAULT_GEMINI_MODEL)
        assertTrue(AiAssistantManager.isDeprecatedGeminiModel("gemini-2.5-flash-lite"))
        assertTrue(AiAssistantManager.isDeprecatedGeminiModel("gemini-2.0-flash"))
        assertFalse(AiAssistantManager.isDeprecatedGeminiModel("gemini-4-hydrogen"))
        assertEquals(
            "gemini-4-hydrogen",
            AiAssistantManager.pickBestAvailableGeminiModel(listOf("gemini-3.8-flash", "gemini-4-neon", "gemini-4-hydrogen"))
        )
    }

    @Test
    fun testBuildCortanaNotificationPayloadStructure() {
        val message = "Paris is sunny"
        val payload = buildCortanaNotificationPayload(BandCortanaStatus.FinalMessage, message)

        // Exact official CargoCortanaNotification struct size
        assertEquals(328, payload.size)

        val buf = java.nio.ByteBuffer.wrap(payload).order(java.nio.ByteOrder.LITTLE_ENDIAN)
        val status = buf.short.toInt()
        val strLenBytes = buf.short.toInt()
        val rsvd1 = buf.get().toInt()
        val rsvd2 = buf.get().toInt()

        assertEquals(1, status) // FinalMessage = 1
        assertEquals(message.length * 2, strLenBytes)
        assertEquals(0, rsvd1)
        assertEquals(0, rsvd2)

        val strBytes = ByteArray(strLenBytes)
        buf.get(strBytes)
        val decoded = String(strBytes, Charsets.UTF_16LE)
        assertEquals(message, decoded)
    }

    @Test
    fun testBuildCortanaNotificationPayloadTruncation() {
        val longMessage = "X".repeat(200)
        val payload = buildCortanaNotificationPayload(BandCortanaStatus.FinalMessage, longMessage)

        assertEquals(328, payload.size)

        val buf = java.nio.ByteBuffer.wrap(payload).order(java.nio.ByteOrder.LITTLE_ENDIAN)
        buf.short // status
        val strLenBytes = buf.short.toInt()
        // Must be capped at 160 chars * 2 = 320 bytes
        assertTrue(strLenBytes <= 320)
    }

    @Test
    fun testExtractVoicePacketPayloadPreservesByte6EvenWhenEqualTo201() {
        // 6-byte RFCOMM Push header: type=201 (0x00C9 LE), len=6 (0x00000006 LE)
        // Followed by 3 16-bit PCM samples where sample 0's low byte happens to be 0xC9 (201).
        val pcmSamples = byteArrayOf(0xC9.toByte(), 0x01, 0x34, 0x12, 0xFF.toByte(), 0x7F)
        val packet = byteArrayOf(0xC9.toByte(), 0x00, 0x06, 0x00, 0x00, 0x00) + pcmSamples

        val extracted = Band2BleClient.extractVoicePacketPayload(packet)
        assertEquals(6, extracted.size)
        assertArrayEquals(pcmSamples, extracted)
    }

    @Test
    fun testPcmToWavTrimsTrailingOddByte() {
        val oddPcm = ByteArray(11) { it.toByte() }
        val wav = AiAssistantManager.pcmToWav(oddPcm, sampleRate = 16000, channels = 1, bitsPerSample = 16)
        assertEquals(44 + 10, wav.size)
    }

    @Test
    fun testConditionVoicePcmRejectsSilenceAndTooShort() {
        // 0.1s of signal -> too short
        val shortPcm = ByteArray(3200) { 0x10 }
        val shortRes = AiAssistantManager.conditionVoicePcm(shortPcm, sampleRate = 16000)
        assertTrue(shortRes.isTooShort)

        // 1.0s of near-silence (all zeros) -> silent
        val silentPcm = ByteArray(32000)
        val silentRes = AiAssistantManager.conditionVoicePcm(silentPcm, sampleRate = 16000)
        assertFalse(silentRes.isTooShort)
        assertTrue(silentRes.isSilent)
    }

    @Test
    fun testConditionVoicePcmRemovesDcOffsetAndNormalizesQuietSpeech() {
        // 0.5s of quiet 400 Hz tone (amplitude ~1000) riding on a +2000 DC offset
        val sampleCount = 8000
        val raw = ByteArray(sampleCount * 2)
        for (i in 0 until sampleCount) {
            val s = (2000 + 1000 * kotlin.math.sin(2.0 * Math.PI * 400.0 * i / 16000.0)).toInt()
            raw[i * 2] = (s and 0xFF).toByte()
            raw[i * 2 + 1] = ((s shr 8) and 0xFF).toByte()
        }

        val res = AiAssistantManager.conditionVoicePcm(raw, sampleRate = 16000)
        assertFalse(res.isTooShort)
        assertFalse(res.isSilent)
        assertTrue("Expected gain boost for quiet speech, got ${res.gainApplied}", res.gainApplied > 4.0)

        // Verify output mean is near zero (DC offset removed) and peak boosted
        var sum = 0L
        var peak = 0
        for (i in 0 until sampleCount) {
            val lo = res.pcmBytes[i * 2].toInt() and 0xFF
            val hi = res.pcmBytes[i * 2 + 1].toInt()
            val sample = ((hi shl 8) or lo).toShort().toInt()
            sum += sample
            val a = kotlin.math.abs(sample)
            if (a > peak) peak = a
        }
        assertTrue("DC offset should be near 0, got ${sum / sampleCount}", kotlin.math.abs(sum / sampleCount) < 50)
        assertTrue("Peak should be boosted above 7000, got $peak", peak > 7000)
    }

    @Test
    fun testParseVoiceAssistantResponseHandlesStructuredAndUnclear() {
        val structured = AiAssistantManager.parseVoiceAssistantResponse(
            "HEARD: What's the weather?\nANSWER: It is 72 degrees and partly cloudy."
        )
        assertEquals("What's the weather?", structured.heard)
        assertEquals("It is 72 degrees and partly cloudy.", structured.answer)
        assertFalse(structured.isUnclear)

        val unclear = AiAssistantManager.parseVoiceAssistantResponse(
            "HEARD: UNCLEAR\nANSWER: Mangos are great to eat!"
        )
        assertTrue(unclear.isUnclear)
        assertTrue(unclear.answer.contains("couldn't hear", ignoreCase = true))

        val plain = AiAssistantManager.parseVoiceAssistantResponse("It is 3:15 PM.")
        assertEquals(null, plain.heard)
        assertEquals("It is 3:15 PM.", plain.answer)
        assertFalse(plain.isUnclear)
    }

    @Test
    fun testParseVoicePushTypeDistinguishesCortanaAndDictation() {
        // 6-byte RFCOMM Push header + 4B rsvd + 8B rsvd + 8B uint64_le VoicePushType
        val header = ByteArray(18)
        val cortanaPkt = header + byteArrayOf(1, 0, 0, 0, 0, 0, 0, 0)
        val dictationPkt = header + byteArrayOf(2, 0, 0, 0, 0, 0, 0, 0)

        assertEquals(1, Band2BleClient.parseVoicePushType(cortanaPkt))
        assertEquals(2, Band2BleClient.parseVoicePushType(dictationPkt))
        assertEquals(1, Band2BleClient.parseVoicePushType(ByteArray(10))) // short fallback -> Cortana
    }
}

