/**
 * Microsoft Band 2 — Notification Payload Builder
 * ================================================
 * Ported from libmsftband: libband/notifications.py
 *
 * The Band uses a proprietary binary format for notifications
 * sent via the Notification_ProtoBuf command (Facility 0xCC, Code 5).
 *
 * Push service packet types define how the Band interprets
 * incoming push data on the PUSH/PUSH2 service.
 */
package com.shiro.reband

import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.UUID

internal fun String.toTruncatedUtf8Bytes(maxBytes: Int): ByteArray {
    if (maxBytes <= 0) return ByteArray(0)
    val bytes = toByteArray(Charsets.UTF_8)
    if (bytes.size <= maxBytes) return bytes
    var end = maxBytes
    while (end > 0 && (bytes[end].toInt() and 0xC0) == 0x80) {
        end--
    }
    return bytes.copyOf(end)
}

/**
 * Push service packet types received on the PUSH/PUSH2 services.
 * These identify the kind of data being pushed from the Band to the phone
 * or are used as packet type headers in outgoing notifications.
 *
 * Source: libmsftband device.py PushServicePacketType
 */
enum class PushServicePacketType(val code: Int) {
    WakeApp(0),
    RemoteSubscription(1),
    MediaEvent(2),
    Sms(100),
    DismissCall(101),
    VoicePacketBegin(200),
    VoicePacketData(201),
    VoicePacketEnd(202),
    VoicePacketCancel(203),
    StrappEvent(204),
    StrappSyncRequest(205),
    CortanaContext(206),
    ActivityEvent(208),
    Keyboard(220),
    KeyboardSetContent(222),
    BatteryEvent(230);

    companion object {
        private val byCode = entries.associateBy { it.code }
        fun fromCode(code: Int): PushServicePacketType? = byCode[code]
    }
}

/**
 * Official built-in tile UUIDs for Microsoft Band 2 extracted from the official APK.
 */
enum class BuiltInTile(
    val uuid: UUID,
    val displayName: String,
    val stockName: String = displayName,
    /** True only for IDs present in Microsoft.Band.BandClient.KnownTiles.AllTileIds. */
    val isKnownNativeTile: Boolean = true
) {
    Messages(UUID.fromString("b4edbc35-027b-4d10-a797-1099cd2ad98a"), "Messages / SMS", "SMS"),
    Mail(UUID.fromString("823ba55a-7c98-4261-ad5e-929031289c6e"), "Email / Mail", "Mail"),
    Cortana(UUID.fromString("d7fb5ff5-906a-4f2c-8269-dde6a75138c4"), "Cortana", "Cortana"),
    Calls(UUID.fromString("22b1c099-f2be-4bac-8ed8-2d6b0b3c25d1"), "Phone / Calls", "Calls"),
    Calendar(UUID.fromString("ec149021-ce45-40e9-aeee-08f86e4746a7"), "Calendar", "Calendar"),
    Run(UUID.fromString("65bd93db-4293-46af-9a28-bdd6513b4677"), "Run / Workout", "Run"),
    Bike(UUID.fromString("96430fcb-0060-41cb-9de2-e00cac97f85d"), "Bike", "Bike"),
    Exercise(UUID.fromString("a708f02a-03cd-4da0-bb33-be904e6a2924"), "Exercise", "Workout"),
    Sleep(UUID.fromString("23e7bc94-f90d-44e0-843f-250910fdf74e"), "Sleep", "Sleep"),
    Alarm(UUID.fromString("d36a92ea-3e85-4aed-a726-2898a6f2769b"), "Alarm & Timer", "Timer"),
    GuidedWorkout(UUID.fromString("0281c878-afa8-40ff-acfd-bca06c5c4922"), "Guided Workout", "GuidedWorkout"),
    Weather(UUID.fromString("69a39b4e-084b-4b53-9a1b-581826df9e36"), "Weather", "Weather"),
    Finance(UUID.fromString("5992928a-bd79-4bb5-9678-f08246d03e68"), "Finance / Stocks", "Finance"),
    UV(UUID.fromString("59976cf5-15c8-4799-9e31-f34c765a6bd1"), "UV Monitor", "UV"),
    Hike(UUID.fromString("e9e376af-fa3d-486d-8351-959cc20f4d8f"), "Hike / Explore", "Hike"),
    Golf(UUID.fromString("fb9d005a-c3da-49d4-8e7b-c6f674fc4710"), "Golf", "Golf"),
    Feed(UUID.fromString("4076b009-0455-4af7-a705-6d4acd45a556"), "Notification Center", "Feed"),
    Facebook(UUID.fromString("fd06b486-bbda-4da5-9014-124936386237"), "Facebook", "Facebook"),
    FacebookMessenger(UUID.fromString("76b08699-2f2e-9041-96c2-1f4bfc7eab10"), "FB Messenger", "Messenger"),
    Twitter(UUID.fromString("2e76a806-f509-4110-9c03-43dd2359d2ad"), "Twitter", "Twitter"),
    Starbucks(UUID.fromString("64a29f65-70bb-4f32-99a2-0f250a05d427"), "Starbucks", "Starbucks"),
    Workouts(UUID.fromString("2af008a7-cd03-a04d-bb33-be904e6a2924"), "Workouts", "Workouts"),
    Lync(UUID.fromString("c06dc40e-61d2-485c-99de-20bf991a504d"), "Lync", "Lync"),
    Whatsapp(UUID.fromString("73942f52-23dc-464a-a7e1-b3a6ba95321f"), "Whatsapp", "Whatsapp");

    companion object {
        private val byUuid = entries.associateBy { it.uuid }
        fun fromUuid(uuid: UUID): BuiltInTile? = byUuid[uuid]
    }
}

/**
 * Protocol Buffer Message Types accepted by Notification_ProtoBuf (Facility 0xCC, Code 5).
 * Reverse-engineered from Microsoft.Band.Notifications.NotificationPBMessageType.
 */
object NotificationPBMessageType {
    const val Messaging = 101       // Tile Inbox message (SMS, Mail, Notification Center/Feed, Calls)
    const val CalendarUpdate = 102  // Calendar reminder / sync
    const val ThirdPartyUpdate = 103 // 3rd party Strapp update
    const val GenericDialog = 104   // Modal Dialog popup only (not stored in tile inbox)
    const val TileManagement = 105  // Clear tile / clear page
}

/**
 * Builds notification payloads for the Band 2.
 *
 * Official Microsoft Band 2 notifications use Notification_ProtoBuf (Facility 0xCC, Code 5).
 * Two main message types exist:
 *   1. NotificationPBMessageType.Messaging (101):
 *      Adds the notification to the target Tile inbox, increments badge count,
 *      and displays a popup dialog on the wrist when FORCE_DIALOG flag is set.
 *   2. NotificationPBMessageType.GenericDialog (104):
 *      Displays a transient modal alert dialog across the screen without saving to a tile inbox.
 */
object BandNotificationBuilder {

    /**
     * Notification display flags matching Microsoft.Band.Notifications.BandNotificationFlags
     */
    object Flags {
        const val UNMODIFIED = 0x00
        const val FORCE_DIALOG = 0x01
        const val SUPPRESS_DIALOG = 0x02
        const val SUPPRESS_SMS_REPLY = 0x04
        const val AUTO_RESPONSE_AVAILABLE = 0x08
        const val MAX_VALUE = 0x0F

        // Compatibility aliases
        const val SHOW_DIALOG = FORCE_DIALOG
        const val VIBRATE = FORCE_DIALOG
        const val SHOW_IN_CENTER = UNMODIFIED
    }

    /**
     * Default tile UUID used for generic notifications when
     * no specific tile is specified (defaults to Messages / SMS).
     */
    val GENERIC_TILE_ID: UUID = BuiltInTile.Messages.uuid

    /**
     * Build a notification payload for the Band.
     *
     * @param title Notification title (max 40 bytes UTF-8)
     * @param body  Notification body (max 320 bytes UTF-8)
     * @param targetTile The target built-in tile
     * @param flags Combination of [Flags] constants
     */
    fun buildPayload(
        title: String,
        body: String,
        targetTile: BuiltInTile,
        flags: Int = Flags.FORCE_DIALOG
    ): ByteArray = buildPayload(title, body, targetTile.uuid, flags)

    /**
     * Build the official Protobuf notification payload for the Band 2.
     *
     * @param title Notification title (max 40 bytes UTF-8)
     * @param body  Notification body (max 320 bytes UTF-8)
     * @param tileId The tile UUID to show the notification on
     * @param flags Combination of [Flags] constants
     */
    fun buildPayload(
        title: String,
        body: String,
        tileId: UUID = GENERIC_TILE_ID,
        flags: Int = Flags.FORCE_DIALOG
    ): ByteArray {
        val bos = java.io.ByteArrayOutputStream()

        // Field 1: ProtoGuid (tag 10 = (1 shl 3) or 2 = 0x0A)
        val guidBytes = tileId.uuidToBytes()
        // ProtoGuid internal: tag 10 (0x0A), length 16 (0x10), 16B guid
        val protoGuid = byteArrayOf(0x0A.toByte(), 0x10.toByte()) + guidBytes
        bos.write(0x0A)
        writeVarint(bos, protoGuid.size) // 18
        bos.write(protoGuid)

        // Field 2: Title (tag 18 = (2 shl 3) or 2 = 0x12)
        if (title.isNotBlank()) {
            val titleUtf8 = title.toTruncatedUtf8Bytes(40)
            bos.write(0x12)
            writeVarint(bos, titleUtf8.size)
            bos.write(titleUtf8)
        }

        // Field 3: Body (tag 26 = (3 shl 3) or 2 = 0x1A)
        if (body.isNotBlank()) {
            val bodyUtf8 = body.toTruncatedUtf8Bytes(320)
            bos.write(0x1A)
            writeVarint(bos, bodyUtf8.size)
            bos.write(bodyUtf8)
        }

        // Field 4: Flags (tag 32 = (4 shl 3) or 0 = 0x20)
        if (flags != 0) {
            bos.write(0x20)
            writeVarint(bos, flags)
        }

        return bos.toByteArray()
    }

    /**
     * Builds the official Protobuf payload for clearing a tile's active dialogs,
     * notifications, and badges (Facility 0xCC, Code 5, NotificationPBMessageType.TileManagement = 105,
     * command = ClearTile = 1).
     *
     * Wire structure (22 bytes total):
     *   - Field 1 (tag 10 / 0x0A): ProtoGuid (length 18: tag 10, length 16, 16B Little-Endian UUID)
     *   - Field 3 (tag 24 / 0x18): TileManagementCommandId.ClearTile (enum varint = 1)
     */
    fun buildClearTilePayload(tileId: UUID): ByteArray {
        val bos = java.io.ByteArrayOutputStream()
        val guidBytes = tileId.uuidToBytes()
        // ProtoGuid internal: tag 10 (0x0A), length 16 (0x10), 16B guid
        val protoGuid = byteArrayOf(0x0A.toByte(), 0x10.toByte()) + guidBytes
        bos.write(0x0A)
        writeVarint(bos, protoGuid.size) // 18
        bos.write(protoGuid)

        // Field 3: TileManagementCommandId.ClearTile = 1 (tag 24 = (3 shl 3) or 0 = 0x18)
        bos.write(0x18)
        writeVarint(bos, 1)

        return bos.toByteArray()
    }

    /**
     * Builds arguments for [BandCommands.NotificationProtoBuf] (Facility 0xCC, Code 5)
     * to clear all notifications, dialogs, and badges on the specified tile.
     */
    fun clearTileArgs(tileId: UUID): Map<String, Any?> {
        return mapOf(
            "payload" to buildClearTilePayload(tileId),
            "pbType" to 105 // NotificationPBMessageType.TileManagement
        )
    }

    /**
     * Builds the official Protobuf payload for clearing a specific page from a tile
     * (Facility 0xCC, Code 5, NotificationPBMessageType.TileManagement = 105,
     * command = ClearPage = 2).
     *
     * Wire structure (42 bytes total):
     *   - Field 1 (tag 10 / 0x0A): ProtoGuid TileId (length 18: tag 10, length 16, 16B Little-Endian UUID)
     *   - Field 2 (tag 18 / 0x12): ProtoGuid PageId (length 18: tag 10, length 16, 16B Little-Endian UUID)
     *   - Field 3 (tag 24 / 0x18): TileManagementCommandId.ClearPage (enum varint = 2)
     */
    fun buildClearPagePayload(tileId: UUID, pageId: UUID): ByteArray {
        val bos = java.io.ByteArrayOutputStream()

        // Field 1: ProtoGuid TileId
        val tileGuidBytes = tileId.uuidToBytes()
        val tileProtoGuid = byteArrayOf(0x0A.toByte(), 0x10.toByte()) + tileGuidBytes
        bos.write(0x0A)
        writeVarint(bos, tileProtoGuid.size) // 18
        bos.write(tileProtoGuid)

        // Field 2: ProtoGuid PageId
        val pageGuidBytes = pageId.uuidToBytes()
        val pageProtoGuid = byteArrayOf(0x0A.toByte(), 0x10.toByte()) + pageGuidBytes
        bos.write(0x12)
        writeVarint(bos, pageProtoGuid.size) // 18
        bos.write(pageProtoGuid)

        // Field 3: TileManagementCommandId.ClearPage = 2 (tag 24 = (3 shl 3) or 0 = 0x18)
        bos.write(0x18)
        writeVarint(bos, 2)

        return bos.toByteArray()
    }

    /**
     * Builds arguments for [BandCommands.NotificationProtoBuf] (Facility 0xCC, Code 5)
     * to clear a specific page on a tile.
     */
    fun clearPageArgs(tileId: UUID, pageId: UUID): Map<String, Any?> {
        return mapOf(
            "payload" to buildClearPagePayload(tileId, pageId),
            "pbType" to 105 // NotificationPBMessageType.TileManagement
        )
    }

    // ─── Band 1 (Cargo) Legacy Binary Notification Packets (Facility 0xCC, Code 0) ───
    // Verified directly against com.microsoft.band.device.command.NotificationCommand &
    // com.microsoft.band.device.NotificationGenericDialog from com.microsoft.kapp 1.3.31002.2.

    const val BAND1_NOTIFICATION_GENERIC_DIALOG: Short = 100
    const val BAND1_NOTIFICATION_GENERIC_CLEAR_STRAPP: Short = 102
    const val BAND1_NOTIFICATION_GENERIC_CLEAR_PAGE: Short = 103

    fun buildBand1GenericDialogPayload(
        tileId: UUID,
        title: String,
        body: String,
        forceDialog: Boolean = true
    ): ByteArray {
        val line1 = title.take(20).toByteArray(Charsets.UTF_16LE)
        val line2 = body.take(160).toByteArray(Charsets.UTF_16LE)
        val bb = ByteBuffer.allocate(18 + 6 + line1.size + line2.size).order(ByteOrder.LITTLE_ENDIAN)
        bb.putShort(BAND1_NOTIFICATION_GENERIC_DIALOG)
        bb.put(tileId.uuidToBytes())
        bb.putShort(line1.size.toShort())
        bb.putShort(line2.size.toShort())
        bb.put(if (forceDialog) 1.toByte() else 0.toByte())
        bb.put(0.toByte())
        bb.put(line1)
        bb.put(line2)
        return bb.array()
    }

    fun buildBand1ClearTilePayload(tileId: UUID): ByteArray {
        val bb = ByteBuffer.allocate(18).order(ByteOrder.LITTLE_ENDIAN)
        bb.putShort(BAND1_NOTIFICATION_GENERIC_CLEAR_STRAPP)
        bb.put(tileId.uuidToBytes())
        return bb.array()
    }

    fun buildBand1ClearPagePayload(tileId: UUID, pageId: UUID): ByteArray {
        val bb = ByteBuffer.allocate(34).order(ByteOrder.LITTLE_ENDIAN)
        bb.putShort(BAND1_NOTIFICATION_GENERIC_CLEAR_PAGE)
        bb.put(tileId.uuidToBytes())
        bb.put(pageId.uuidToBytes())
        return bb.array()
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
     * Builds the official Protobuf payload for a Tile Message (pbType = 101).
     *
     * Wire Structure (matching Microsoft.Band.Notifications.NotificationMessaging):
     *   - Field 1 (tag 10 / 0x0A): ProtoFileTime (Fixed32 low, Fixed32 high) [10 bytes]
     *   - Field 2 (tag 18 / 0x12): ProtoGuid (tag 10, length 16, 16B Little-Endian UUID) [18 bytes]
     *   - Field 5 (tag 42 / 0x2A): Title UTF-8 string (max 40 bytes)
     *   - Field 6 (tag 50 / 0x32): Body UTF-8 string (max 320 bytes)
     *   - Field 10 (tag 80 / 0x50): BandNotificationFlags (uint32 varint)
     */
    fun buildTileMessagePayload(
        title: String,
        body: String,
        tileId: UUID = BuiltInTile.Feed.uuid,
        timestampEpochMillis: Long = System.currentTimeMillis(),
        flags: Int = Flags.FORCE_DIALOG,
        threadId: Int? = null,
        enableQuickReply: Boolean = false
    ): ByteArray {
        val bos = java.io.ByteArrayOutputStream()

        // Field 1: ProtoFileTime (tag 10 = (1 shl 3) or 2 = 0x0A, length = 10)
        val fileTimeTicks = BandTimeUtil.toFileTimeTicks(timestampEpochMillis)
        bos.write(0x0A)
        writeVarint(bos, 10)
        // ProtoFileTime submessage:
        // Tag 13 = (1 shl 3) or 5 = 0x0D (Fixed32 low)
        bos.write(0x0D)
        val low = (fileTimeTicks and 0xFFFFFFFFL).toInt()
        bos.write(low and 0xFF)
        bos.write((low ushr 8) and 0xFF)
        bos.write((low ushr 16) and 0xFF)
        bos.write((low ushr 24) and 0xFF)
        // Tag 21 = (2 shl 3) or 5 = 0x15 (Fixed32 high)
        bos.write(0x15)
        val high = (fileTimeTicks ushr 32).toInt()
        bos.write(high and 0xFF)
        bos.write((high ushr 8) and 0xFF)
        bos.write((high ushr 16) and 0xFF)
        bos.write((high ushr 24) and 0xFF)

        // Field 2: ProtoGuid (tag 18 = (2 shl 3) or 2 = 0x12, length = 18)
        val guidBytes = tileId.uuidToBytes()
        val protoGuid = byteArrayOf(0x0A.toByte(), 0x10.toByte()) + guidBytes
        bos.write(0x12)
        writeVarint(bos, protoGuid.size) // 18
        bos.write(protoGuid)

        // Field 3: ThreadID (tag 24 = (3 shl 3) or 0 = 0x18) — links Band Quick Replies back to phone thread
        if (threadId != null && threadId != 0) {
            bos.write(0x18)
            writeVarint(bos, threadId)
        }

        // Field 5: Title (tag 42 = (5 shl 3) or 2 = 0x2A)
        if (title.isNotBlank()) {
            val titleUtf8 = title.toTruncatedUtf8Bytes(40)
            bos.write(0x2A)
            writeVarint(bos, titleUtf8.size)
            bos.write(titleUtf8)
        }

        // Field 6: Body (tag 50 = (6 shl 3) or 2 = 0x32)
        if (body.isNotBlank()) {
            val bodyUtf8 = body.toTruncatedUtf8Bytes(320)
            bos.write(0x32)
            writeVarint(bos, bodyUtf8.size)
            bos.write(bodyUtf8)
        }

        // Field 10: Flags (tag 80 = (10 shl 3) or 0 = 0x50)
        if (flags != 0) {
            bos.write(0x50)
            writeVarint(bos, flags)
        }

        // Fields 13 & 14: Quick Reply panel & response capabilities (per Notifications.proto):
        //   Field 13 (tag 0x68) responseOptions    = Keyboard(1) | Dictation(2) | Voice(4) | Canned(16) = 23
        //   Field 14 (tag 0x70) defaultButtonTypes = ReplyPanel(16)
        if (enableQuickReply) {
            bos.write(0x68) // Field 13: responseOptions
            writeVarint(bos, 23)
            bos.write(0x70) // Field 14: defaultButtonTypes
            writeVarint(bos, 16)
        }

        return bos.toByteArray()
    }

    /**
     * Build the arguments for a [BandCommands.NotificationProtoBuf] command
     * with a Tile Message notification (pbType = 101).
     */
    fun tileMessageArgs(
        title: String,
        body: String,
        tileId: UUID = BuiltInTile.Feed.uuid,
        timestampEpochMillis: Long = System.currentTimeMillis(),
        flags: Int = Flags.FORCE_DIALOG,
        threadId: Int? = null,
        enableQuickReply: Boolean = false
    ): Map<String, Any?> {
        val payload = buildTileMessagePayload(
            title = title,
            body = body,
            tileId = tileId,
            timestampEpochMillis = timestampEpochMillis,
            flags = flags,
            threadId = threadId,
            enableQuickReply = enableQuickReply
        )
        return mapOf(
            "payload" to payload,
            "pbType" to NotificationPBMessageType.Messaging // 101
        )
    }

    /**
     * Builds the official Band 2 Protobuf payload for a Calendar event (pbType = 102).
     * Exact wire match for Microsoft.Band.device.command.protoCommand.CalendarUpdateCommandPB:
     *   - Field 1 (0x0A): ProtoFileTime (EventTime)
     *   - Field 2 (0x10): NotificationTime (uint32 minutes before event, or 0xFFFF = none)
     *   - Field 3 (0x18): Duration (uint32 minutes, omitted when 0)
     *   - If location is non-blank:
     *       - Field 4 (0x22): Title (UTF-8, max 40 bytes)
     *       - Field 5 (0x2A): Location (UTF-8, max 320 bytes)
     *     Else:
     *       - Field 5 (0x2A): Title (UTF-8, max 320 bytes)
     *   - Field 6 (0x30): AcceptedState enum (0=Accepted, 1=Tentative, 2=NotResponded/Free)
     *   - Field 7 (0x38): Flags bitmask (0x04=AllDay, 0x01=Canceled)
     */
    fun buildCalendarUpdatePayload(event: BandCalendarEvent): ByteArray {
        val bos = java.io.ByteArrayOutputStream()

        // Field 1: ProtoFileTime (tag 10, length 10)
        val fileTimeTicks = BandTimeUtil.toFileTimeTicks(event.startTimeMillis)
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

        // Field 2: NotificationTime (tag 16 = 0x10)
        val reminder = event.notificationMinutes ?: 0xFFFF
        bos.write(0x10)
        writeVarint(bos, reminder.coerceIn(0, 0xFFFF))

        // Field 3: Duration in minutes (tag 24 = 0x18)
        if (event.durationMinutes > 0) {
            bos.write(0x18)
            writeVarint(bos, event.durationMinutes.coerceAtMost(0xFFFF))
        }

        // Fields 4 & 5: Title & Location (official Band 2 short/long string layout)
        if (event.location.isNotBlank()) {
            if (event.title.isNotBlank()) {
                val shortUtf8 = event.title.toTruncatedUtf8Bytes(40)
                bos.write(0x22) // Field 4: ShortString
                writeVarint(bos, shortUtf8.size)
                bos.write(shortUtf8)
            }
            val longUtf8 = event.location.toTruncatedUtf8Bytes(320)
            bos.write(0x2A) // Field 5: LongString
            writeVarint(bos, longUtf8.size)
            bos.write(longUtf8)
        } else if (event.title.isNotBlank()) {
            val longUtf8 = event.title.toTruncatedUtf8Bytes(320)
            bos.write(0x2A) // Field 5: LongString
            writeVarint(bos, longUtf8.size)
            bos.write(longUtf8)
        }

        // Field 6: AcceptedState (tag 48 = 0x30)
        bos.write(0x30)
        writeVarint(bos, event.acceptedState.protoValue)

        // Field 7: Flags (tag 56 = 0x38)
        var flags = 0
        if (event.allDay) flags = flags or 0x04
        if (event.canceled) flags = flags or 0x01
        if (flags != 0) {
            bos.write(0x38)
            writeVarint(bos, flags)
        }

        return bos.toByteArray()
    }

    fun calendarUpdateArgs(event: BandCalendarEvent): Map<String, Any?> {
        return mapOf(
            "payload" to buildCalendarUpdatePayload(event),
            "pbType" to NotificationPBMessageType.CalendarUpdate // 102
        )
    }

    /**
     * Build the arguments for a [BandCommands.NotificationProtoBuf] command
     * with a generic dialog notification (pbType = 104).
     */
    fun dialogArgs(
        title: String,
        body: String,
        tileId: UUID = GENERIC_TILE_ID,
        flags: Int = Flags.FORCE_DIALOG
    ): Map<String, Any?> {
        val payload = buildPayload(title, body, tileId, flags)
        return mapOf(
            "payload" to payload,
            "pbType" to NotificationPBMessageType.GenericDialog // 104
        )
    }
}

/**
 * Tile clear notification payload — tells the Band to remove
 * all notifications from a specific tile.
 */
data class GenericClearTilePayload(val tileId: UUID) {
    fun toBytes(): ByteArray {
        return BandNotificationBuilder.buildClearTilePayload(tileId)
    }
}

enum class BandCalendarAcceptedState(val protoValue: Int) {
    ACCEPTED(0),
    TENTATIVE(1),
    FREE(2)
}

data class BandCalendarEvent(
    val title: String,
    val location: String = "",
    val startTimeMillis: Long,
    val durationMinutes: Int = 30,
    val notificationMinutes: Int? = 15,
    val allDay: Boolean = false,
    val acceptedState: BandCalendarAcceptedState = BandCalendarAcceptedState.ACCEPTED,
    val canceled: Boolean = false
)

/**
 * Parsed quick reply event sent from the Band over Push protocol (packetType 100 = SMS / Message reply,
 * packetType 101 = Call dismiss with reply). Matches TextMessageData.java layout.
 */
data class BandQuickReplyEvent(
    val tileId: UUID,
    val subType: Int,
    val threadId: Int,
    val message: String,
    val isCallDismiss: Boolean = false,
    val timestampMillis: Long = System.currentTimeMillis()
)

object BandQuickReplyParser {
    private const val HEADER_SIZE = 16 + 2 + 2 + 4 + 2 // 26 bytes

    fun parse(packet: ByteArray, offset: Int = 6, isCallDismiss: Boolean = false): BandQuickReplyEvent? {
        if (packet.size < offset + HEADER_SIZE) return null
        val tileId = packet.copyOfRange(offset, offset + 16).bytesToUuid()
        var pos = offset + 16
        val subType = (packet[pos].toInt() and 0xFF) or ((packet[pos + 1].toInt() and 0xFF) shl 8)
        pos += 2
        // length field (2B LE)
        pos += 2
        val threadId = (packet[pos].toInt() and 0xFF) or
            ((packet[pos + 1].toInt() and 0xFF) shl 8) or
            ((packet[pos + 2].toInt() and 0xFF) shl 16) or
            ((packet[pos + 3].toInt() and 0xFF) shl 24)
        pos += 4
        val msgCharsHint = (packet[pos].toInt() and 0xFF) or ((packet[pos + 1].toInt() and 0xFF) shl 8)
        pos += 2

        val maxChars = if (msgCharsHint in 1..161) msgCharsHint else 161
        val sb = StringBuilder()
        var charsRead = 0
        while (pos + 1 < packet.size && charsRead < maxChars) {
            val ch = (packet[pos].toInt() and 0xFF) or ((packet[pos + 1].toInt() and 0xFF) shl 8)
            if (ch == 0) break
            sb.append(ch.toChar())
            pos += 2
            charsRead++
        }
        return BandQuickReplyEvent(
            tileId = tileId,
            subType = subType,
            threadId = threadId,
            message = sb.toString().trim(),
            isCallDismiss = isCallDismiss
        )
    }
}
