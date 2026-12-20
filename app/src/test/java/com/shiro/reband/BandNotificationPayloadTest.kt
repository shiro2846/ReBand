package com.shiro.reband

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.nio.charset.CodingErrorAction

class BandNotificationPayloadTest {

    private fun decodeStrictUtf8(bytes: ByteArray): String {
        val decoder = Charsets.UTF_8.newDecoder()
            .onMalformedInput(CodingErrorAction.REPORT)
            .onUnmappableCharacter(CodingErrorAction.REPORT)
        return decoder.decode(java.nio.ByteBuffer.wrap(bytes)).toString()
    }

    private fun readProtobufFields(bytes: ByteArray): Map<Int, ByteArray> {
        val fields = linkedMapOf<Int, ByteArray>()
        var i = 0
        fun readVarint(): Int {
            var value = 0
            var shift = 0
            while (i < bytes.size) {
                val b = bytes[i++].toInt() and 0xFF
                value = value or ((b and 0x7F) shl shift)
                if ((b and 0x80) == 0) break
                shift += 7
            }
            return value
        }
        while (i < bytes.size) {
            val tag = readVarint()
            val fieldNum = tag ushr 3
            when (tag and 0x07) {
                0 -> {
                    val v = readVarint()
                    fields[fieldNum] = byteArrayOf(v.toByte())
                }
                2 -> {
                    val len = readVarint()
                    fields[fieldNum] = bytes.copyOfRange(i, i + len)
                    i += len
                }
                else -> error("Unexpected wire type ${tag and 0x07}")
            }
        }
        return fields
    }

    @Test
    fun utf8TruncationNeverSplitsMultiByteCharacters() {
        val emoji = "😀" // 4 bytes in UTF-8
        val text = "A".repeat(38) + emoji + "Z"
        val truncated = text.toTruncatedUtf8Bytes(40)
        assertEquals(38, truncated.size)
        assertEquals("A".repeat(38), decodeStrictUtf8(truncated))

        val smartQuote = "’" // 3 bytes in UTF-8
        val quoteText = "B".repeat(39) + smartQuote
        val quoteTruncated = quoteText.toTruncatedUtf8Bytes(40)
        assertEquals(39, quoteTruncated.size)
        assertEquals("B".repeat(39), decodeStrictUtf8(quoteTruncated))
    }

    @Test
    fun tileMessageAndDialogPayloadsEncodeValidUtf8AndFields() {
        val longTitle = "Café ".repeat(12)
        val longBody = "Hello 🌍 — ".repeat(40)

        val tileBytes = BandNotificationBuilder.buildTileMessagePayload(
            title = longTitle,
            body = longBody,
            tileId = BuiltInTile.Feed.uuid,
            timestampEpochMillis = 1_700_000_000_000L,
            flags = BandNotificationBuilder.Flags.FORCE_DIALOG
        )
        val tileFields = readProtobufFields(tileBytes)
        assertTrue(tileFields.containsKey(1)) // ProtoFileTime
        assertTrue(tileFields.containsKey(2)) // ProtoGuid
        val tileTitle = tileFields[5]!!
        val tileBody = tileFields[6]!!
        assertTrue(tileTitle.size <= 40)
        assertTrue(tileBody.size <= 320)
        assertTrue(decodeStrictUtf8(tileTitle).startsWith("Café "))
        assertTrue(decodeStrictUtf8(tileBody).startsWith("Hello 🌍 — "))
        assertEquals(BandNotificationBuilder.Flags.FORCE_DIALOG, tileFields[10]!![0].toInt())

        val dialogBytes = BandNotificationBuilder.buildPayload(
            title = longTitle,
            body = longBody,
            tileId = BuiltInTile.Messages.uuid,
            flags = BandNotificationBuilder.Flags.FORCE_DIALOG
        )
        val dialogFields = readProtobufFields(dialogBytes)
        assertTrue(dialogFields[2]!!.size <= 40)
        assertTrue(dialogFields[3]!!.size <= 320)
        decodeStrictUtf8(dialogFields[2]!!)
        decodeStrictUtf8(dialogFields[3]!!)
    }

    @Test
    fun callProtobufPayloadEncodesIncomingVsMissedAndSafeUtf8Name() {
        val caller = "José Martínez ☎️ ".repeat(4)

        val incoming = readProtobufFields(
            BandCallNotification.buildProtobufPayload(
                callerName = caller,
                callId = 42,
                type = BandCallNotification.CallNotificationType.Incoming,
                timestampEpochMillis = 1_700_000_000_000L
            )
        )
        assertEquals(42, incoming[3]!![0].toInt())
        assertTrue(incoming[6]!!.size <= 40)
        assertTrue(decodeStrictUtf8(incoming[6]!!).startsWith("José "))
        assertEquals(1, incoming[11]!![0].toInt()) // Incoming
        assertEquals(17, incoming[13]!![0].toInt()) // Ignore | ReplyPanel
        assertEquals(24, incoming[14]!![0].toInt()) // Keyboard | Canned

        val missed = readProtobufFields(
            BandCallNotification.buildProtobufPayload(
                callerName = "Alice",
                callId = 99,
                type = BandCallNotification.CallNotificationType.Missed,
                timestampEpochMillis = 1_700_000_000_000L
            )
        )
        assertEquals(3, missed[11]!![0].toInt()) // Missed
        assertFalse(missed.containsKey(13))
        assertFalse(missed.containsKey(14))
    }

    @Test
    fun tileMessageQuickReplySetsResponseOptionsAndReplyPanel() {
        val fields = readProtobufFields(
            BandNotificationBuilder.buildTileMessagePayload(
                title = "Alice",
                body = "Hey there!",
                tileId = BuiltInTile.Messages.uuid,
                timestampEpochMillis = 1_700_000_000_000L,
                enableQuickReply = true
            )
        )
        // Field 13 = responseOptions: Keyboard(1) | Dictation(2) | Voice(4) | Canned(16) = 23
        assertEquals(23, fields[13]!![0].toInt())
        // Field 14 = defaultButtonTypes: ReplyPanel(16)
        assertEquals(16, fields[14]!![0].toInt())
    }
}
