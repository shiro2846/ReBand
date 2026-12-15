package com.shiro.reband

import java.util.UUID

/**
 * Microsoft Band 2 — Incoming / Phone Call Notifications
 * ========================================================
 * Reverse-engineered from official C# assembly:
 *   - Microsoft.Band.Admin.CargoCall.cs
 *   - Microsoft.Band.Admin.NotificationID.cs
 *   - Microsoft.Band.BandClient.cs (SendNotification)
 *
 * When an incoming call notification is pushed:
 *   - The wrist band vibrates continuously with call cadence
 *   - Displays caller name with full-screen "Answer" and "Ignore" actions
 *   - User interaction (e.g. Ignore) returns a DismissCall (code 101) push packet
 */
object BandCallNotification {

    /**
     * Official Calls Tile GUID from CargoCall.cs
     */
    val CALLS_TILE_ID: UUID = BuiltInTile.Calls.uuid

    /**
     * Notification IDs from Microsoft.Band.Admin.NotificationID and PhoneCallType
     */
    enum class CallNotificationType(val notificationId: Int, val callTypeIndex: Int) {
        Incoming(11, 1),
        Answered(12, 2),
        Missed(13, 3),
        Hangup(14, 4),
        Voicemail(15, 5)
    }

    /**
     * Flags matching Microsoft.Band.Admin.NotificationFlags
     */
    object Flags {
        const val UNMODIFIED = 0x00
        const val FORCE_DIALOG = 0x01
        /** Suppresses the notification dialog on the Band (which also suppresses its vibration). */
        const val SUPPRESS_DIALOG = 0x02

        // Backwards-compatible alias (the name was incorrect — vibration is tied to dialog display)
        @Deprecated("Use SUPPRESS_DIALOG instead", ReplaceWith("SUPPRESS_DIALOG"))
        const val SUPPRESS_VIBRATE = SUPPRESS_DIALOG
    }

    /**
     * Builds the binary notification payload for a phone call event.
     *
     * Wire Format:
     *   [2B NotificationID, LE uint16] (11=Incoming, 13=Missed, etc.)
     *   [16B Tile GUID, Little-Endian]
     *   [2B Caller Name Byte Length, LE uint16] (chars * 2)
     *   [4B Call ID, LE uint32]
     *   [8B Windows FILETIME ticks, LE uint64]
     *   [1B Flags, uint8]
     *   [1B Padding = 0x00, uint8]
     *   [N B Caller Name, UTF-16LE, truncated to 20 chars]
     */
    fun buildPayload(
        callerName: String,
        callId: Int = (1..65535).random(),
        type: CallNotificationType = CallNotificationType.Incoming,
        timestampEpochMillis: Long = System.currentTimeMillis(),
        flags: Int = Flags.UNMODIFIED
    ): ByteArray {
        val truncatedName = callerName.take(20)
        val nameBytes = truncatedName.toByteArray(Charsets.UTF_16LE)
        val nameByteLength = nameBytes.size

        val fileTimeTicks = BandTimeUtil.toFileTimeTicks(timestampEpochMillis)

        // Calculate total buffer size
        val totalSize = 2 + 16 + 2 + 4 + 8 + 1 + 1 + nameByteLength
        val payload = ByteArray(totalSize)
        var offset = 0

        // 1. NotificationID (uint16 LE)
        payload[offset++] = (type.notificationId and 0xFF).toByte()
        payload[offset++] = ((type.notificationId shr 8) and 0xFF).toByte()

        // 2. Tile GUID (16 bytes LE)
        val guidBytes = CALLS_TILE_ID.uuidToBytes()
        guidBytes.copyInto(payload, offset)
        offset += 16

        // 3. Name Byte Length (uint16 LE)
        payload[offset++] = (nameByteLength and 0xFF).toByte()
        payload[offset++] = ((nameByteLength shr 8) and 0xFF).toByte()

        // 4. Call ID (uint32 LE)
        payload[offset++] = (callId and 0xFF).toByte()
        payload[offset++] = ((callId shr 8) and 0xFF).toByte()
        payload[offset++] = ((callId shr 16) and 0xFF).toByte()
        payload[offset++] = ((callId shr 24) and 0xFF).toByte()

        // 5. Windows FILETIME ticks (uint64 LE)
        for (i in 0..7) {
            payload[offset++] = ((fileTimeTicks shr (i * 8)) and 0xFF).toByte()
        }

        // 6. Flags (uint8)
        payload[offset++] = (flags and 0xFF).toByte()

        // 7. Padding (uint8 = 0)
        payload[offset++] = 0.toByte()

        // 8. Caller Name (UTF-16LE)
        nameBytes.copyInto(payload, offset)

        return payload
    }

    /**
     * Builds the official Protobuf notification payload for a phone call event on Microsoft Band 2 (Envoy).
     *
     * Wire Format (matching Microsoft.Band.Admin.CargoCall):
     *   - Field 1 (tag 10 / 0x0A): ProtoFileTime (Fixed32 low, Fixed32 high) [10 bytes]
     *   - Field 2 (tag 18 / 0x12): ProtoGuid Calls tile [18 bytes]
     *   - Field 3 (tag 24 / 0x18): Call ID (int32 varint)
     *   - Field 6 (tag 50 / 0x32): Caller Name (UTF-8 string, max 40 bytes)
     *   - Field 10 (tag 80 / 0x50): Flags (uint32 varint)
     *   - Field 11 (tag 88 / 0x58): CallType enum (1=Incoming, 2=Answered, 3=Missed, 4=Hangup, 5=VoiceMail)
     *   - If CallType == Incoming:
     *       - Field 13 (tag 104 / 0x68): 17 (Ignore | ReplyPanel)
     *       - Field 14 (tag 112 / 0x70): 24 (Keyboard | Canned)
     */
    fun buildProtobufPayload(
        callerName: String,
        callId: Int = (1..65535).random(),
        type: CallNotificationType = CallNotificationType.Incoming,
        timestampEpochMillis: Long = System.currentTimeMillis(),
        flags: Int = Flags.UNMODIFIED
    ): ByteArray {
        val bos = java.io.ByteArrayOutputStream()

        // Field 1: ProtoFileTime (tag 10, length 10)
        val fileTimeTicks = BandTimeUtil.toFileTimeTicks(timestampEpochMillis)
        bos.write(0x0A)
        writeVarint(bos, 10)
        bos.write(0x0D)
        val low = (fileTimeTicks and 0xFFFFFFFFL).toInt()
        bos.write(low and 0xFF)
        bos.write((low ushr 8) and 0xFF)
        bos.write((low ushr 16) and 0xFF)
        bos.write((low ushr 24) and 0xFF)
        bos.write(0x15)
        val high = (fileTimeTicks ushr 32).toInt()
        bos.write(high and 0xFF)
        bos.write((high ushr 8) and 0xFF)
        bos.write((high ushr 16) and 0xFF)
        bos.write((high ushr 24) and 0xFF)

        // Field 2: ProtoGuid (tag 18, length 18)
        val guidBytes = CALLS_TILE_ID.uuidToBytes()
        val protoGuid = byteArrayOf(0x0A.toByte(), 0x10.toByte()) + guidBytes
        bos.write(0x12)
        writeVarint(bos, protoGuid.size) // 18
        bos.write(protoGuid)

        // Field 3: Call ID (tag 24 = (3 shl 3) or 0 = 0x18)
        bos.write(0x18)
        writeVarint(bos, callId)

        // Field 6: Caller Name (tag 50 = (6 shl 3) or 2 = 0x32)
        if (callerName.isNotBlank()) {
            val nameUtf8 = callerName.toTruncatedUtf8Bytes(40)
            bos.write(0x32)
            writeVarint(bos, nameUtf8.size)
            bos.write(nameUtf8)
        }

        // Field 10: Flags (tag 80 = (10 shl 3) or 0 = 0x50)
        if (flags != 0) {
            bos.write(0x50)
            writeVarint(bos, flags)
        }

        // Field 11: CallType (tag 88 = (11 shl 3) or 0 = 0x58)
        bos.write(0x58)
        writeVarint(bos, type.callTypeIndex)

        // Incoming Call buttons and reply capabilities
        if (type == CallNotificationType.Incoming) {
            // Field 13: AllowedDefaultButtonTypes (tag 104 = 0x68) -> 17 (Ignore | ReplyPanel)
            bos.write(0x68)
            writeVarint(bos, 17)
            // Field 14: AllowedResponseTypes (tag 112 = 0x70) -> 24 (Keyboard | Canned)
            bos.write(0x70)
            writeVarint(bos, 24)
        }

        return bos.toByteArray()
    }

    /**
     * Builds arguments for [BandCommands.NotificationProtoBuf] (Facility 0xCC, Code 5, pbType = 101)
     * to push a call event to the Band 2.
     */
    fun callArgs(
        callerName: String,
        callId: Int = (1..65535).random(),
        type: CallNotificationType = CallNotificationType.Incoming,
        timestampEpochMillis: Long = System.currentTimeMillis(),
        flags: Int = Flags.UNMODIFIED
    ): Map<String, Any?> {
        val payload = buildProtobufPayload(callerName, callId, type, timestampEpochMillis, flags)
        return mapOf(
            "payload" to payload,
            "pbType" to NotificationPBMessageType.Messaging // 101
        )
    }

    private fun writeVarint(bos: java.io.ByteArrayOutputStream, value: Int) {
        var v = value
        while ((v and 0x7F.inv()) != 0) {
            bos.write((v and 0x7F) or 0x80)
            v = v ushr 7
        }
        bos.write(v and 0x7F)
    }

    /**
     * Builds the complete CommandPacket for sending a call notification via
     * Facility.ModuleNotification (0xCC), Code 0 (Band 1 Cargo legacy).
     */
    fun buildCallCommandPacket(
        callerName: String,
        callId: Int = (1..65535).random(),
        type: CallNotificationType = CallNotificationType.Incoming,
        timestampEpochMillis: Long = System.currentTimeMillis(),
        flags: Int = Flags.UNMODIFIED
    ): ByteArray {
        val payload = buildPayload(callerName, callId, type, timestampEpochMillis, flags)
        val cmd = CommandPacket(
            facility = Facility.ModuleNotification,
            code = 0,
            transferless = false,
            dataLength = payload.size,
            arguments = ByteArray(0)
        )
        return cmd.toBytes() + payload
    }
}
