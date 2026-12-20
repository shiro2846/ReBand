package com.shiro.reband

import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.UUID

enum class Facility(val code: Int) {
    Null(0x00),
    DriverEFlash(0x33),
    LibraryDebug(0x70),
    LibraryUsbCmdProtocol(0x72),
    LibraryTime(0x75),
    LibraryJutil(0x76),
    LibraryRemoteSubscription(0x8F),
    LibraryLogger(0x8C),
    LibraryHaptic(0x9A),
    LibraryFitnessPlans(0x9B),
    LibraryGps(0x7E),
    LibrarySRAMFWUpdate(0x98),
    LibraryConfiguration(0x78),
    LibraryKeyboard(0x9F),
    LibraryGolf(0xA1),
    ModuleProfile(0xC5),
    ModuleSystemSettings(0xCA),
    ModuleFireballUI(0xC3),
    ModuleNotification(0xCC),
    ModuleFireballAppsManagement(0xD3),
    ModuleInstalledAppList(0xD4),
    ModuleFireballPageManagement(0xD5),
    ModuleThemeColor(0xD8),
    ModuleGoalTracker(0xD9),
    ModuleOobe(0xAD),
    ModuleCortana(0xDD),
    ModulePersistedApplicationData(0xD0),
    ModuleLoggerSubscriptions(0xC6),
    ModulePersistedStatistics(0xCE),
    ModuleInstrumentation(0xD2),
    ModuleFireballTilesModels(0xC7),
    DriverCrashDump(0x3A),
    CustomFirmware(0xFE);

    companion object {
        private val byCode = entries.associateBy { it.code }
        fun fromCode(code: Int): Facility = byCode[code] ?: Null
    }
}

enum class BandCortanaStatus(val code: Short) {
    Invalid(0),
    FinalMessage(1),
    Error(2),
    TurnByTurn(3),
    Timeout(4),
    NonFinalMessage(5),
    ConfirmationTurnByTurn(6),
    FinalMessageGoToPhone(7),
    TextDictation(8),
    IntermediateResult(9);

    companion object {
        private val byCode = entries.associateBy { it.code }
        fun fromCode(code: Short): BandCortanaStatus = byCode[code] ?: Invalid
    }
}

/**
 * Builds the 328-byte extended data payload for CortanaNotification (Facility 0xDD, Code 0).
 * Matches official Microsoft Health CargoCortanaNotification:
 * - 2 bytes uint16 LE: status code (1=FinalMessage, 2=Error, etc.)
 * - 2 bytes uint16 LE: string length in bytes (length * 2)
 * - 1 byte: RSVD1 (0)
 * - 1 byte: RSVD2 (0)
 * - Up to 320 bytes: UTF-16LE characters (max 160 characters)
 * - Zero-padded to 328 bytes total.
 */
fun buildCortanaNotificationPayload(status: BandCortanaStatus, message: String): ByteArray {
    val truncated = if (message.length > 160) message.take(159) + "…" else message
    val utf16Bytes = truncated.toByteArray(Charsets.UTF_16LE)
    val stringLengthInBytes = utf16Bytes.size.toShort()

    val buf = ByteArray(328)
    val byteBuffer = ByteBuffer.wrap(buf).order(ByteOrder.LITTLE_ENDIAN)
    byteBuffer.putShort(status.code)
    byteBuffer.putShort(stringLengthInBytes)
    byteBuffer.put(0.toByte()) // RSVD1
    byteBuffer.put(0.toByte()) // RSVD2
    byteBuffer.put(utf16Bytes)
    return buf
}

object CommandPacketHeader {
    const val MAGIC: Short = 12025
}

object BandTimeUtil {
    private const val BAND_EPOCH_MILLIS = -11644473600000L

    fun toFileTimeTicks(epochMillis: Long): Long {
        return (epochMillis - BAND_EPOCH_MILLIS) * 10_000L
    }

    fun fromFileTimeTicks(filetime: Long): Long {
        return filetime / 10_000L + BAND_EPOCH_MILLIS
    }

    fun nowTicks(): Long = toFileTimeTicks(System.currentTimeMillis())

    fun buildDummyEphemerisFile(size: Int = 5120): ByteArray {
        val buf = ByteArray(size)
        val now = nowTicks()
        val end = now + (7L * 24 * 3600 * 10_000_000L) // +7 days validity
        int64le(now).copyInto(buf, 0)
        int64le(end).copyInto(buf, 8)
        return buf
    }
}

data class CommandPacket(
    val facility: Facility,
    val code: Int,
    val transferless: Boolean,
    val dataLength: Int,
    val arguments: ByteArray
) {
    fun toBytes(): ByteArray {
        val encodedCode = (code and 0x7F) or ((if (transferless) 1 else 0) shl 7)
        val result = ByteArray(2 + 1 + 1 + 4 + arguments.size)
        result[0] = (CommandPacketHeader.MAGIC.toInt() and 0xFF).toByte()
        result[1] = ((CommandPacketHeader.MAGIC.toInt() shr 8) and 0xFF).toByte()
        result[2] = encodedCode.toByte()
        result[3] = facility.code.toByte()
        result[4] = (dataLength and 0xFF).toByte()
        result[5] = ((dataLength shr 8) and 0xFF).toByte()
        result[6] = ((dataLength shr 16) and 0xFF).toByte()
        result[7] = ((dataLength shr 24) and 0xFF).toByte()
        arguments.copyInto(result, 8)
        return result
    }

    companion object {
        fun fromBytes(raw: ByteArray): CommandPacket? {
            if (raw.size < 8) return null
            val magic = (raw[0].toInt() and 0xFF) or ((raw[1].toInt() and 0xFF) shl 8)
            if (magic != CommandPacketHeader.MAGIC.toInt()) return null

            val encodedCode = raw[2].toInt() and 0xFF
            val facilityCode = raw[3].toInt() and 0xFF
            val transferless = (encodedCode and 0x80) != 0
            val code = encodedCode and 0x7F
            val dataLength = (raw[4].toInt() and 0xFF) or
                    ((raw[5].toInt() and 0xFF) shl 8) or
                    ((raw[6].toInt() and 0xFF) shl 16) or
                    ((raw[7].toInt() and 0xFF) shl 24)

            val arguments = raw.copyOfRange(8, raw.size)
            return CommandPacket(
                facility = Facility.fromCode(facilityCode),
                code = code,
                transferless = transferless,
                dataLength = dataLength,
                arguments = arguments
            )
        }
    }

    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (javaClass != other?.javaClass) return false
        other as CommandPacket
        return facility == other.facility && code == other.code &&
                transferless == other.transferless &&
                dataLength == other.dataLength &&
                arguments.contentEquals(other.arguments)
    }

    override fun hashCode(): Int {
        var result = facility.hashCode()
        result = 31 * result + code
        result = 31 * result + transferless.hashCode()
        result = 31 * result + dataLength
        result = 31 * result + arguments.contentHashCode()
        return result
    }
}

data class BandCommand(
    val name: String,
    val facility: Facility,
    val code: Int,
    val transferless: Boolean,
    val expectedResponseLength: Int = 0,
    val argumentBuilder: (Map<String, Any?>) -> ByteArray = { EMPTY_ARGS },
    val payloadBuilder: (Map<String, Any?>) -> ByteArray = { EMPTY_ARGS },
    val responseParser: (ByteArray) -> Any? = { null }
) {
    companion object {
        const val NO_DATA = 0
        val EMPTY_ARGS = ByteArray(0)
    }

    fun buildPacket(kwargs: Map<String, Any?> = emptyMap()): CommandPacket {
        val args = argumentBuilder(kwargs)
        val payload = (kwargs["payload"] as? ByteArray) ?: payloadBuilder(kwargs)
        val dataLen = if (transferless) {
            (kwargs["dataLength"] as? Int)
                ?: (kwargs["expectedResponseLength"] as? Int)
                ?: if (expectedResponseLength > 0) expectedResponseLength else 0
        } else {
            (kwargs["dataStageLength"] as? Int) ?: (kwargs["dataLength"] as? Int) ?: payload.size
        }
        return CommandPacket(
            facility = facility,
            code = code,
            transferless = transferless,
            dataLength = dataLen,
            arguments = args
        )
    }
}

fun int8(value: Int) = byteArrayOf(value.toByte())

fun int16le(value: Int) = byteArrayOf(
    (value and 0xFF).toByte(),
    ((value shr 8) and 0xFF).toByte()
)

fun int32le(value: Int) = byteArrayOf(
    (value and 0xFF).toByte(),
    ((value shr 8) and 0xFF).toByte(),
    ((value shr 16) and 0xFF).toByte(),
    ((value shr 24) and 0xFF).toByte()
)

fun int64le(value: Long) = byteArrayOf(
    (value and 0xFF).toByte(),
    ((value shr 8) and 0xFF).toByte(),
    ((value shr 16) and 0xFF).toByte(),
    ((value shr 24) and 0xFF).toByte(),
    ((value shr 32) and 0xFF).toByte(),
    ((value shr 40) and 0xFF).toByte(),
    ((value shr 48) and 0xFF).toByte(),
    ((value shr 56) and 0xFF).toByte()
)

fun utf16leString(value: String, maxChars: Int): ByteArray {
    val chars = value.take(maxChars).toCharArray()
    val result = ByteArray(chars.size * 2)
    for (i in chars.indices) {
        result[i * 2] = (chars[i].code and 0xFF).toByte()
        result[i * 2 + 1] = ((chars[i].code shr 8) and 0xFF).toByte()
    }
    return result
}

object CargoScreen {
    const val SETTINGS = 0
    const val HOME = 1
    const val ME = 2
    const val OOBE_UPDATES = 20
    const val OOBE_ALMOST_THERE = 21
    const val OOBE_PRES_BUTTON_TO_START = 22
}

object BandCommands {

    val CoreModuleGetVersion = BandCommand(
        name = "CoreModule_GetVersion",
        facility = Facility.LibraryJutil,
        code = 1,
        transferless = true,
        expectedResponseLength = 57,
        responseParser = { raw -> parseModuleVersions(raw) }
    )

    val CoreModuleGetUniqueID = BandCommand(
        name = "CoreModule_GetUniqueID",
        facility = Facility.LibraryJutil,
        code = 2,
        transferless = true,
        expectedResponseLength = 33, // 1-byte length prefix + up to 32 bytes UTF-16LE GUID
        responseParser = { raw -> parseUniqueId(raw) }
    )

    val CoreModuleWhoAmI = BandCommand(
        name = "CoreModule_WhoAmI",
        facility = Facility.LibraryJutil,
        code = 3,
        transferless = true,
        expectedResponseLength = 4,
        responseParser = { raw -> if (raw.isNotEmpty()) raw[0].toInt() else null }
    )

    val CoreModuleGetLogVersion = BandCommand(
        name = "CoreModule_GetLogVersion",
        facility = Facility.LibraryJutil,
        code = 5,
        transferless = true,
        expectedResponseLength = 4,
        responseParser = { raw ->
            if (raw.size >= 2) (raw[0].toInt() and 0xFF) or ((raw[1].toInt() and 0xFF) shl 8)
            else null
        }
    )

    val CoreModuleGetApiVersion = BandCommand(
        name = "CoreModule_GetApiVersion",
        facility = Facility.LibraryJutil,
        code = 6,
        transferless = true,
        expectedResponseLength = 4,
        responseParser = { raw -> parseUInt32(raw) }
    )

    val TimeGetUtcTime = BandCommand(
        name = "Time_GetUtcTime",
        facility = Facility.LibraryTime,
        code = 0,
        transferless = true,
        expectedResponseLength = 8,
        responseParser = { raw ->
            if (raw.size >= 8) BandTimeUtil.fromFileTimeTicks(parseUInt64(raw))
            else null
        }
    )

    val TimeSetUtcTime = BandCommand(
        name = "Time_SetUtcTime",
        facility = Facility.LibraryTime,
        code = 1,
        transferless = false,
        payloadBuilder = { kwargs ->
            val time: Long = kwargs["time"] as? Long ?: BandTimeUtil.nowTicks()
            int64le(time)
        }
    )

    val TimeGetLocalTime = BandCommand(
        name = "Time_GetLocalTime",
        facility = Facility.LibraryTime,
        code = 2,
        transferless = true,
        expectedResponseLength = 16,
        responseParser = { raw -> parseSystemTime(raw) }
    )

    val LoggerGetChunkCounts = BandCommand(
        name = "Logger_GetChunkCounts",
        facility = Facility.LibraryLogger,
        code = 9,
        transferless = true,
        responseParser = { raw ->
            if (raw.size >= 8) {
                LoggerChunkCounts(
                    logged = parseUInt32(raw.copyOfRange(0, 4)),
                    total = parseUInt32(raw.copyOfRange(4, 8))
                )
            } else null
        }
    )

    val LoggerFlush = BandCommand(
        name = "Logger_Flush",
        facility = Facility.LibraryLogger,
        code = 13,
        transferless = false,
        argumentBuilder = { EMPTY_PACKET }
    )

    val LoggerGetChunkRangeMetadata = BandCommand(
        name = "Logger_GetChunkRangeMetadata",
        facility = Facility.LibraryLogger,
        code = 14,
        transferless = true,
        argumentBuilder = { kwargs ->
            int32le(kwargs["count"] as? Int ?: 1)
        },
        responseParser = { raw -> LoggerProtocol.parseRangeMetadata(raw, LoggerProtocol.MAX_METADATA_CHUNKS) }
    )

    val LoggerGetChunkRangeData = BandCommand(
        name = "Logger_GetChunkRangeData",
        facility = Facility.LibraryLogger,
        code = 15,
        transferless = true,
        argumentBuilder = { kwargs ->
            int32le(kwargs["startSeq"] as? Int ?: 0) +
                    int32le(kwargs["endSeq"] as? Int ?: 0) +
                    int32le(kwargs["length"] as? Int ?: 0)
        },
        responseParser = { raw -> raw }
    )

    val LoggerDeleteChunkRange = BandCommand(
        name = "Logger_DeleteChunkRange",
        facility = Facility.LibraryLogger,
        code = 16,
        transferless = false,
        payloadBuilder = { kwargs ->
            (kwargs["payload"] as? ByteArray) ?: (
                int32le(kwargs["startSeq"] as? Int ?: 0) +
                int32le(kwargs["endSeq"] as? Int ?: 0) +
                int32le(kwargs["byteCount"] as? Int ?: 0)
            )
        }
    )

    val PersistedStatisticsGetRun = BandCommand(
        name = "PersistedStatistics_GetRun",
        facility = Facility.ModulePersistedStatistics,
        code = 2,
        transferless = true,
        expectedResponseLength = 50,
        responseParser = { raw -> parseRunStatistics(raw) }
    )

    val PersistedStatisticsGetWorkout = BandCommand(
        name = "PersistedStatistics_GetWorkout",
        facility = Facility.ModulePersistedStatistics,
        code = 3,
        transferless = true,
        expectedResponseLength = 38,
        responseParser = { raw -> parseWorkoutStatistics(raw) }
    )

    val PersistedStatisticsGetSleep = BandCommand(
        name = "PersistedStatistics_GetSleep",
        facility = Facility.ModulePersistedStatistics,
        code = 4,
        transferless = true,
        expectedResponseLength = 54,
        responseParser = { raw -> parseSleepStatisticsResponse(raw) }
    )

    val PersistedStatisticsGetWorkoutGuided = BandCommand(
        name = "PersistedStatistics_GetWorkoutGuided",
        facility = Facility.ModulePersistedStatistics,
        code = 5,
        transferless = true,
        expectedResponseLength = 38,
        responseParser = { raw -> parseWorkoutStatistics(raw) }
    )

    val ProfileGetDataApp = BandCommand(
        name = "Profile_GetDataApp",
        facility = Facility.ModuleProfile,
        code = 6,
        transferless = true,
        expectedResponseLength = ProfileStruct.SIZE,
        argumentBuilder = { int32le(ProfileStruct.SIZE) },
        responseParser = { raw -> ProfileStruct.parse(raw) }
    )

    val ProfileSetDataApp = BandCommand(
        name = "Profile_SetDataApp",
        facility = Facility.ModuleProfile,
        code = 7,
        transferless = false,
        payloadBuilder = { kwargs ->
            val profile = kwargs["profile"] as? ProfileStruct ?: ProfileStruct.defaultProfile()
            profile.toBytes()
        }
    )

    val SystemSettingsOobeCompleteSet = BandCommand(
        name = "SystemSettings_OobeCompleteSet",
        facility = Facility.ModuleSystemSettings,
        code = 1,
        transferless = false,
        argumentBuilder = { EMPTY_PACKET }
    )

    val SystemSettingsOobeCompleteGet = BandCommand(
        name = "SystemSettings_OobeCompleteGet",
        facility = Facility.ModuleSystemSettings,
        code = 19,
        transferless = true,
        expectedResponseLength = 4,
        responseParser = { raw -> if (raw.size >= 4) parseInt32(raw) != 0 else (raw.isNotEmpty() && raw[0].toInt() != 0) }
    )

    val SystemSettingsFactoryReset = BandCommand(
        name = "SystemSettings_FactoryReset",
        facility = Facility.ModuleSystemSettings,
        code = 7,
        transferless = true
    )

    val SystemSettingsGetTimeZone = BandCommand(
        name = "SystemSettings_GetTimeZone",
        facility = Facility.ModuleSystemSettings,
        code = 10,
        transferless = true,
        expectedResponseLength = 96,
        responseParser = { raw -> TimeZoneStruct.parse(raw) }
    )

    val SystemSettingsSetTimeZone = BandCommand(
        name = "SystemSettings_SetTimeZone",
        facility = Facility.ModuleSystemSettings,
        code = 11,
        transferless = false,
        payloadBuilder = { kwargs ->
            (kwargs["tz"] as? TimeZoneStruct)?.toBytes() ?: TimeZoneStruct.current().toBytes()
        }
    )

    val SystemSettingsSetEphemerisFile = BandCommand(
        name = "SystemSettings_SetEphemerisFile",
        facility = Facility.ModuleSystemSettings,
        code = 15,
        transferless = false,
        payloadBuilder = { kwargs ->
            (kwargs["ephemeris"] as? ByteArray) ?: (kwargs["payload"] as? ByteArray) ?: ByteArray(0)
        }
    )

    val SystemSettingsEnableDemoMode = BandCommand(
        name = "SystemSettings_EnableDemoMode",
        facility = Facility.ModuleSystemSettings,
        code = 25,
        transferless = false,
        argumentBuilder = { EMPTY_PACKET }
    )

    val SystemSettingsDisableDemoMode = BandCommand(
        name = "SystemSettings_DisableDemoMode",
        facility = Facility.ModuleSystemSettings,
        code = 26,
        transferless = false,
        argumentBuilder = { EMPTY_PACKET }
    )

    val InstalledAppListGetMaxTileCount = BandCommand(
        name = "InstalledAppList_GetMaxTileCount",
        facility = Facility.ModuleInstalledAppList,
        code = 21,
        transferless = true,
        expectedResponseLength = 4,
        responseParser = { raw -> parseUInt32(raw) }
    )

    /**
     * ModuleInstalledAppList Code 22 queries maximum allocated tile capacity.
     * Note: Per official Microsoft Band SDK, this command is only supported when ApiVersion >= 32.
     * If ApiVersion < 32, max allocated capacity defaults to 15.
     */
    val InstalledAppListGetMaxTileAllocatedCount = BandCommand(
        name = "InstalledAppList_GetMaxTileAllocatedCount",
        facility = Facility.ModuleInstalledAppList,
        code = 22,
        transferless = true,
        expectedResponseLength = 4,
        responseParser = { raw -> parseUInt32(raw) }
    )

    val InstalledAppListGet = BandCommand(
        name = "InstalledAppList_Get",
        facility = Facility.ModuleInstalledAppList,
        code = 0,
        transferless = true,
        expectedResponseLength = 0,
        responseParser = { raw -> raw }
    )

    val InstalledAppListGetNoImages = BandCommand(
        name = "InstalledAppList_GetNoImages",
        facility = Facility.ModuleInstalledAppList,
        code = 18,
        transferless = true,
        // The official SDK sizes this read from GetMaxTileAllocatedCount (or 15 on
        // pre-v32 firmware), so this must not be a fixed 1764-byte contract.
        expectedResponseLength = 0,
        responseParser = { raw ->
            val count = parseUInt32(raw)
            "Installed Tiles: $count (raw bytes: ${raw.size})"
        }
    )

    val InstalledAppListGetDefaultsNoImages = BandCommand(
        name = "InstalledAppList_GetDefaultsNoImages",
        facility = Facility.ModuleInstalledAppList,
        code = 19,
        transferless = true,
        expectedResponseLength = 0,
        responseParser = { raw ->
            val count = parseUInt32(raw)
            "Default Tiles: $count (raw bytes: ${raw.size})"
        }
    )

    val InstalledAppListStartStripSyncStart = BandCommand(
        name = "InstalledAppList_StartStripSyncStart",
        facility = Facility.ModuleInstalledAppList,
        code = 2,
        transferless = false
    )

    val InstalledAppListStartStripSyncEnd = BandCommand(
        name = "InstalledAppList_StartStripSyncEnd",
        facility = Facility.ModuleInstalledAppList,
        code = 3,
        transferless = false
    )

    /**
     * Reads the 2-byte TileSettings bitmask for a specific tile GUID (Facility 0xD4, Code 13).
     */
    val InstalledAppListGetSettingsMask = BandCommand(
        name = "InstalledAppList_GetSettingsMask",
        facility = Facility.ModuleInstalledAppList,
        code = 13,
        transferless = true,
        expectedResponseLength = 2,
        argumentBuilder = { kwargs ->
            val tileId = kwargs["tileId"] as? UUID ?: UUID(0L, 0L)
            tileId.uuidToBytes()
        },
        responseParser = { raw ->
            if (raw.size >= 2) (raw[0].toInt() and 0xFF) or ((raw[1].toInt() and 0xFF) shl 8)
            else null
        }
    )

    /**
     * Writes the 2-byte TileSettings bitmask for a specific tile GUID (Facility 0xD4, Code 14).
     * Extended payload: 18 bytes = [16B little-endian tile GUID][2B LE uint16 settingsMask].
     */
    val InstalledAppListSetSettingsMask = BandCommand(
        name = "InstalledAppList_SetSettingsMask",
        facility = Facility.ModuleInstalledAppList,
        code = 14,
        transferless = false,
        payloadBuilder = { kwargs ->
            val tileId = kwargs["tileId"] as? UUID ?: UUID(0L, 0L)
            val mask = (kwargs["settingsMask"] as? Number)?.toInt() ?: 0
            tileId.uuidToBytes() + int16le(mask)
        }
    )

    val HapticPlayVibrationStream = BandCommand(
        name = "Haptic_PlayVibrationStream",
        facility = Facility.LibraryHaptic,
        code = 0,
        transferless = false,
        payloadBuilder = { kwargs ->
            val pat = (kwargs["pattern"] as? Int) ?: 0
            byteArrayOf(pat.toByte())
        }
    )

    val FireballUINavigateToScreen = BandCommand(
        name = "FireballUI_NavigateToScreen",
        facility = Facility.ModuleFireballUI,
        code = 0,
        transferless = false,
        payloadBuilder = { kwargs ->
            val screen = (kwargs["screen"] as? Int) ?: 0
            int16le(screen)
        }
    )

    val FireballUIReadMeTileImage = BandCommand(
        name = "FireballUI_ReadMeTileImage",
        facility = Facility.ModuleFireballUI,
        code = 14,
        transferless = true,
        responseParser = { raw -> raw }
    )

    val FireballUIWriteMeTileImageWithID = BandCommand(
        name = "FireballUI_WriteMeTileImageWithID",
        facility = Facility.ModuleFireballUI,
        code = 17,
        transferless = false,
        argumentBuilder = { kwargs ->
            int32le((kwargs["imageId"] as? Int) ?: 0)
        },
        payloadBuilder = { kwargs ->
            (kwargs["imageBytes"] as? ByteArray) ?: (kwargs["payload"] as? ByteArray) ?: ByteArray(0)
        }
    )

    val FireballUIClearMeTileImage = BandCommand(
        name = "FireballUI_ClearMeTileImage",
        facility = Facility.ModuleFireballUI,
        code = 6,
        transferless = false
    )

    // NOTE: ModuleFireballUI code 4 is a Band 1 (Cargo) OOBE finalization command.
    // Band 2 (Envoy) firmware does not support it and returns 0xA0720001 (UsbCmdProtocolBadCommand).
    // On Band 2, OobeFinalize (Facility 0xAD, Code 2) finalizes OOBE.
    val UIEndConnectedOOBE = BandCommand(
        name = "UI_EndConnectedOOBE",
        facility = Facility.ModuleFireballUI,
        code = 4,
        transferless = false
    )

    /**
     * Sets a canned quick response message for incoming Phone Calls (index 0..3)
     * or SMS messages (index 4..7). Supported on both Band 1 (Cargo) and Band 2 (Envoy).
     *
     * Wire layout (323 bytes total, matching SetSmsResponse in official SDK):
     *   - byte 0: index (0..7: 0..3 for incoming call canned responses, 4..7 for SMS canned responses)
     *   - bytes 1..320: UTF-16LE string (up to 160 characters)
     *   - bytes 321..322: 2 null bytes (0x00, 0x00)
     */
    val FireballUISetSmsResponse = BandCommand(
        name = "FireballUI_SetSmsResponse",
        facility = Facility.ModuleFireballUI,
        code = 7,
        transferless = false,
        payloadBuilder = { kwargs ->
            val index = (kwargs["index"] as? Number)?.toInt() ?: 0
            val message = (kwargs["message"] as? String) ?: ""
            val buffer = ByteArray(323)
            buffer[0] = (index and 0xFF).toByte()
            val truncated = message.take(160)
            var offset = 1
            for (ch in truncated) {
                val code = ch.code
                buffer[offset++] = (code and 0xFF).toByte()
                buffer[offset++] = ((code shr 8) and 0xFF).toByte()
            }
            // Remainder of buffer is zeroed (null terminator & padding)
            buffer
        }
    )

    /**
     * Reads all 8 canned quick response strings from the Band (Facility 0xC3, Code 11).
     * Response: 2576 bytes = 8 strings × 161 UTF-16LE code units (322 bytes each).
     * Slots 0..3 = Incoming Call responses, Slots 4..7 = SMS/Message responses.
     */
    val FireballUIGetAllSmsResponse = BandCommand(
        name = "FireballUI_GetAllSmsResponse",
        facility = Facility.ModuleFireballUI,
        code = 11,
        transferless = true,
        expectedResponseLength = 2576,
        responseParser = { raw -> parseAllQuickResponses(raw) }
    )

    val ThemeColorSetFirstPartyTheme = BandCommand(
        name = "ThemeColor_SetFirstPartyTheme",
        facility = Facility.ModuleThemeColor,
        code = 0,
        transferless = false,
        payloadBuilder = { kwargs ->
            (kwargs["theme"] as? ByteArray)
                ?: (kwargs["theme"] as? ThemeColors)?.toBytes()
                ?: ThemeColors.DEFAULT.toBytes()
        }
    )

    val ThemeColorGetFirstPartyTheme = BandCommand(
        name = "ThemeColor_GetFirstPartyTheme",
        facility = Facility.ModuleThemeColor,
        code = 1,
        transferless = true,
        expectedResponseLength = 24,
        responseParser = { raw -> ThemeColors.parse(raw) }
    )

    val ThemeColorSetCustomTheme = BandCommand(
        name = "ThemeColor_SetCustomTheme",
        facility = Facility.ModuleThemeColor,
        code = 2,
        transferless = false,
        payloadBuilder = { kwargs ->
            val themeBytes = (kwargs["theme"] as? ByteArray)
                ?: (kwargs["theme"] as? ThemeColors)?.toBytes()
                ?: ThemeColors.DEFAULT.toBytes()
            val tileId = kwargs["tileId"] as? UUID
            val guidBytes = tileId?.uuidToBytes() ?: ByteArray(16)
            themeBytes + guidBytes
        }
    )

    val ThemeColorReset = BandCommand(
        name = "ThemeColor_Reset",
        facility = Facility.ModuleThemeColor,
        code = 4,
        transferless = false,
        argumentBuilder = { EMPTY_PACKET }
    )

    val OobeSetStage = BandCommand(
        name = "Oobe_SetStage",
        facility = Facility.ModuleOobe,
        code = 0,
        transferless = false,
        payloadBuilder = { kwargs ->
            int16le((kwargs["stage"] as? Int) ?: 0)
        }
    )

    val OobeGetStage = BandCommand(
        name = "Oobe_GetStage",
        facility = Facility.ModuleOobe,
        code = 1,
        transferless = true,
        expectedResponseLength = 2,
        responseParser = { raw ->
            if (raw.size >= 2) (raw[0].toInt() and 0xFF) or ((raw[1].toInt() and 0xFF) shl 8)
            else null
        }
    )

    val OobeFinalize = BandCommand(
        name = "Oobe_Finalize",
        facility = Facility.ModuleOobe,
        code = 2,
        transferless = false,
        argumentBuilder = { EMPTY_PACKET }
    )

    val GetPcbId = BandCommand(
        name = "GetPcbId",
        facility = Facility.LibraryConfiguration,
        code = 11,
        transferless = true,
        expectedResponseLength = 4,
        responseParser = { raw -> parseUInt32(raw) }
    )

    val GetProductSerialNumber = BandCommand(
        name = "GetProductSerialNumber",
        facility = Facility.LibraryConfiguration,
        code = 8,
        transferless = true,
        expectedResponseLength = 12,
        responseParser = { raw ->
            String(raw, Charsets.US_ASCII).trimEnd('\u0000')
        }
    )

    val GetBluetoothMac = BandCommand(
        name = "GetBluetoothMac",
        facility = Facility.LibraryConfiguration,
        code = 13,
        transferless = true,
        expectedResponseLength = 8,
        responseParser = { raw -> parseUInt64(raw) }
    )

    val Notification = BandCommand(
        name = "Notification",
        facility = Facility.ModuleNotification,
        code = 0,
        transferless = false,
        argumentBuilder = { EMPTY_PACKET },
        payloadBuilder = { kwargs ->
            (kwargs["payload"] as? ByteArray) ?: ByteArray(0)
        }
    )

    val NotificationProtoBuf = BandCommand(
        name = "Notification_ProtoBuf",
        facility = Facility.ModuleNotification,
        code = 5,
        transferless = false,
        argumentBuilder = { kwargs ->
            val payload = (kwargs["payload"] as? ByteArray) ?: ByteArray(0)
            val pbType = (kwargs["pbType"] as? Int) ?: 104
            int16le(payload.size) + int16le(pbType)
        },
        payloadBuilder = { kwargs ->
            (kwargs["payload"] as? ByteArray) ?: ByteArray(0)
        }
    )

    val DynamicAppRegisterApp = BandCommand(
        name = "DynamicApp_RegisterApp",
        facility = Facility.ModuleFireballAppsManagement,
        code = 0,
        transferless = false,
        argumentBuilder = { EMPTY_PACKET },
        payloadBuilder = { kwargs ->
            (kwargs["payload"] as? ByteArray) ?: ByteArray(0)
        }
    )

    val DynamicAppRemoveApp = BandCommand(
        name = "DynamicApp_RemoveApp",
        facility = Facility.ModuleFireballAppsManagement,
        code = 1,
        transferless = false,
        argumentBuilder = { EMPTY_PACKET },
        payloadBuilder = { kwargs ->
            (kwargs["tileId"] as? UUID)?.uuidToBytes() ?: (kwargs["payload"] as? ByteArray) ?: ByteArray(16)
        }
    )

    val DynamicPageLayoutSet = BandCommand(
        name = "DynamicPageLayout_Set",
        facility = Facility.ModuleFireballPageManagement,
        code = 0,
        transferless = false,
        argumentBuilder = { EMPTY_PACKET },
        payloadBuilder = { kwargs ->
            (kwargs["payload"] as? ByteArray) ?: ByteArray(0)
        }
    )

    val GpsIsEnabled = BandCommand(
        name = "Gps_IsEnabled",
        facility = Facility.LibraryGps,
        code = 6,
        transferless = true,
        responseParser = { raw -> raw.isNotEmpty() && raw[0].toInt() != 0 }
    )

    val GpsGetEphemerisValidityDates = BandCommand(
        name = "Gps_GetEphemerisValidityDates",
        facility = Facility.LibraryGps,
        code = 13,
        transferless = true,
        expectedResponseLength = 16,
        responseParser = { raw -> raw }
    )

    // ── External SPI Flash (Facility 0x33, DriverEFlash) ────────────────

    /**
     * Reads arbitrary (unaligned) bytes from Band 2 external SPI flash (EFlash).
     * Pure read-only SPI_Flash_Read (0x00035D20).
     * Arguments:
     *   "address" : Int — EFlash byte offset
     *   "length"  : Int — byte count to read (must match expectedResponseLength)
     */
    val EFlashReadUnaligned = BandCommand(
        name = "EFlash_ReadUnaligned",
        facility = Facility.DriverEFlash,
        code = 1,
        transferless = true,
        argumentBuilder = { kwargs ->
            val address = (kwargs["address"] as? Int) ?: 0
            val length = (kwargs["length"] as? Int) ?: (kwargs["expectedResponseLength"] as? Int) ?: 0
            ByteBuffer.allocate(8).order(ByteOrder.LITTLE_ENDIAN)
                .putInt(address)
                .putInt(length)
                .array()
        },
        responseParser = { raw -> raw }
    )

    // ── Sensor Subscription (Facility 0x8F) ─────────────────────────────

    /**
     * Subscribe to a sensor stream.
     * Arguments:
     *   "sensorId"  : Int — the BandSensor.id
     *   "subscribe" : Boolean — true to subscribe, false to unsubscribe
     *   "period"    : Int — sample period in ms (0 = default)
     */
    val RemoteSubscriptionSubscribe = BandCommand(
        name = "RemoteSubscription_Subscribe",
        facility = Facility.LibraryRemoteSubscription,
        code = 0,
        transferless = false,
        argumentBuilder = { kwargs ->
            val sensorId = (kwargs["sensorId"] as? Int) ?: 0
            val buf = ByteArray(5)
            buf[0] = sensorId.toByte()
            // bytes 1..4 = uint32 0
            buf
        }
    )

    /**
     * Unsubscribe from a sensor stream.
     * Argument: "sensorId" : Int
     */
    val RemoteSubscriptionUnsubscribe = BandCommand(
        name = "RemoteSubscription_Unsubscribe",
        facility = Facility.LibraryRemoteSubscription,
        code = 1,
        transferless = false,
        argumentBuilder = { kwargs ->
            val sensorId = (kwargs["sensorId"] as? Int) ?: 0
            byteArrayOf(sensorId.toByte())
        }
    )

    /**
     * Query available subscription data length on Band.
     * Expected response: 4 bytes (LE Int32 available length in bytes).
     */
    val RemoteSubscriptionGetDataLength = BandCommand(
        name = "RemoteSubscription_GetDataLength",
        facility = Facility.LibraryRemoteSubscription,
        code = 2,
        transferless = true,
        expectedResponseLength = 4,
        responseParser = { raw ->
            if (raw.size >= 4) {
                (raw[0].toInt() and 0xFF) or
                        ((raw[1].toInt() and 0xFF) shl 8) or
                        ((raw[2].toInt() and 0xFF) shl 16) or
                        ((raw[3].toInt() and 0xFF) shl 24)
            } else 0
        }
    )

    /**
     * Read pending sensor data from Band's remote subscription buffer.
     * Expected response length should match available data length from RemoteSubscriptionGetDataLength.
     */
    val RemoteSubscriptionGetData = BandCommand(
        name = "RemoteSubscription_GetData",
        facility = Facility.LibraryRemoteSubscription,
        code = 3,
        transferless = true,
        expectedResponseLength = 0,
        responseParser = { raw -> raw }
    )

    @Deprecated("Use RemoteSubscriptionGetDataLength", ReplaceWith("RemoteSubscriptionGetDataLength"))
    val RemoteSubscriptionGetValues = RemoteSubscriptionGetDataLength

    // ── Additional commands ──────────────────────────────────────────────

    val FireballUIGetScreenId = BandCommand(
        name = "FireballUI_GetScreenId",
        facility = Facility.ModuleFireballUI,
        code = 1,
        transferless = true,
        expectedResponseLength = 2,
        responseParser = { raw ->
            if (raw.size >= 2) (raw[0].toInt() and 0xFF) or ((raw[1].toInt() and 0xFF) shl 8)
            else null
        }
    )

    val InstalledAppListSet = BandCommand(
        name = "InstalledAppList_Set",
        facility = Facility.ModuleInstalledAppList,
        code = 1,
        transferless = false,
        payloadBuilder = { kwargs ->
            @Suppress("UNCHECKED_CAST")
            val tiles = kwargs["tiles"] as? List<ByteArray>
            val count = tiles?.size ?: (kwargs["count"] as? Int ?: 0)
            var payload = int32le(count)
            tiles?.forEach { payload += it }
            payload
        }
    )

    /**
     * GoalTracker_Set command (Facility=0x96, Code=0).
     *
     * Wire layout (76 bytes) matches CargoGoalTrackerSet in microsoft.band.dll
     * and Goals serialization in microsoft.band.admin.dll:
     *   - [0..3]: Version uint32 = 1
     *   - [4..7]: StepsEnabled uint32 (1=enabled, 0=disabled)
     *   - [8..11]: CaloriesEnabled uint32
     *   - [12..15]: DistanceEnabled uint32
     *   - [16..19]: FloorCountEnabled uint32
     *   - [20..35]: Reserved zeros (4 x 4B for unused goal type slots)
     *   - [36..39]: StepsGoal uint32
     *   - [40..43]: CaloriesGoal uint32
     *   - [44..47]: DistanceGoal uint32
     *   - [48..51]: FloorCountGoal uint32
     *   - [52..67]: Reserved zeros (4 x 4B)
     *   - [68..75]: UtcNow uint64 ticks
     */
    val GoalTrackerSet = BandCommand(
        name = "GoalTracker_Set",
        facility = Facility.ModuleGoalTracker,
        code = 0,
        transferless = false,
        argumentBuilder = { EMPTY_PACKET },
        payloadBuilder = { kwargs ->
            val steps = (kwargs["steps"] as? Int) ?: 5000
            val calories = (kwargs["calories"] as? Int) ?: 0
            val distance = (kwargs["distance"] as? Int) ?: 0
            val floors = (kwargs["floors"] as? Int) ?: 0
            val buf = ByteArray(76)
            var offset = 0
            int32le(1).copyInto(buf, offset); offset += 4 // Version 1
            int32le(1).copyInto(buf, offset); offset += 4 // Steps enabled
            int32le(if (calories > 0) 1 else 0).copyInto(buf, offset); offset += 4
            int32le(if (distance > 0) 1 else 0).copyInto(buf, offset); offset += 4
            int32le(if (floors > 0) 1 else 0).copyInto(buf, offset); offset += 4
            offset += 16 // 4 reserved zeros
            int32le(steps).copyInto(buf, offset); offset += 4
            int32le(calories).copyInto(buf, offset); offset += 4
            int32le(distance).copyInto(buf, offset); offset += 4
            int32le(floors).copyInto(buf, offset); offset += 4
            offset += 16 // 4 reserved zeros
            int64le(BandTimeUtil.nowTicks()).copyInto(buf, offset)
            buf
        }
    )

    val CortanaNotification = BandCommand(
        name = "Cortana_Notification",
        facility = Facility.ModuleCortana,
        code = 0,
        transferless = false,
        argumentBuilder = { EMPTY_PACKET },
        payloadBuilder = { kwargs ->
            (kwargs["payload"] as? ByteArray) ?: buildCortanaNotificationPayload(
                (kwargs["status"] as? BandCortanaStatus) ?: BandCortanaStatus.FinalMessage,
                (kwargs["message"] as? String) ?: ""
            )
        }
    )

    val CortanaSetConsent = CortanaNotification

    /**
     * Queries the maximum byte size allowed for the Band's Guided Workout binary file
     * (Facility 0x9B / 155, Code 5, TX = true -> 0x9B85). Returns a 4-byte uint32_le max size.
     */
    val FitnessPlanFileMaxSize = BandCommand(
        name = "FitnessPlan_FileMaxSize",
        facility = Facility.LibraryFitnessPlans,
        code = 5,
        transferless = true,
        expectedResponseLength = 4,
        argumentBuilder = { EMPTY_PACKET },
        responseParser = { raw ->
            if (raw.size >= 4) {
                ByteBuffer.wrap(raw, 0, 4).order(ByteOrder.LITTLE_ENDIAN).int
            } else {
                0
            }
        }
    )

    /**
     * Writes a compiled Version 2 Guided Workout binary file to flash file 0x1A
     * (Facility 0x9B / 155, Code 4, TX = false -> 0x9B04).
     */
    val FitnessPlansFileWrite = BandCommand(
        name = "FitnessPlans_FileWrite",
        facility = Facility.LibraryFitnessPlans,
        code = 4,
        transferless = false,
        argumentBuilder = { EMPTY_PACKET },
        payloadBuilder = { kwargs ->
            (kwargs["data"] as? ByteArray) ?: (kwargs["payload"] as? ByteArray) ?: ByteArray(0)
        }
    )

    // ── Run & Bike On-Wrist Display Metrics (Facility 0xD0 / ModulePersistedApplicationData) ──

    val AppDataSetRunMetrics = BandCommand(
        name = "AppData_SetRunMetrics",
        facility = Facility.ModulePersistedApplicationData,
        code = 0,
        transferless = false,
        argumentBuilder = { EMPTY_PACKET },
        payloadBuilder = { kwargs -> (kwargs["data"] as? ByteArray) ?: ByteArray(14) }
    )

    val AppDataGetRunMetrics = BandCommand(
        name = "AppData_GetRunMetrics",
        facility = Facility.ModulePersistedApplicationData,
        code = 1,
        transferless = true,
        expectedResponseLength = 14,
        argumentBuilder = { EMPTY_PACKET },
        responseParser = { raw -> raw }
    )

    val AppDataSetBikeMetrics = BandCommand(
        name = "AppData_SetBikeMetrics",
        facility = Facility.ModulePersistedApplicationData,
        code = 2,
        transferless = false,
        argumentBuilder = { EMPTY_PACKET },
        payloadBuilder = { kwargs -> (kwargs["data"] as? ByteArray) ?: ByteArray(14) }
    )

    val AppDataGetBikeMetrics = BandCommand(
        name = "AppData_GetBikeMetrics",
        facility = Facility.ModulePersistedApplicationData,
        code = 3,
        transferless = true,
        expectedResponseLength = 14,
        argumentBuilder = { EMPTY_PACKET },
        responseParser = { raw -> raw }
    )

    val AppDataSetBikeSplitDist = BandCommand(
        name = "AppData_SetBikeSplitDist",
        facility = Facility.ModulePersistedApplicationData,
        code = 4,
        transferless = false,
        argumentBuilder = { EMPTY_PACKET },
        payloadBuilder = { kwargs ->
            (kwargs["data"] as? ByteArray) ?: BandActivityMetricsCodec.encodeBikeSplitMultiplier(
                (kwargs["multiplier"] as? Int) ?: 5
            )
        }
    )

    val AppDataGetBikeSplitDist = BandCommand(
        name = "AppData_GetBikeSplitDist",
        facility = Facility.ModulePersistedApplicationData,
        code = 5,
        transferless = true,
        expectedResponseLength = 4,
        argumentBuilder = { EMPTY_PACKET },
        responseParser = { raw -> BandActivityMetricsCodec.decodeBikeSplitMultiplier(raw) }
    )

    // ── Native On-Band Reminders (Facility 0xD0 / ModulePersistedApplicationData) ──

    val AppDataSetSleepNotification = BandCommand(
        name = "AppData_SetSleepNotification",
        facility = Facility.ModulePersistedApplicationData,
        code = 17,
        transferless = false,
        argumentBuilder = { EMPTY_PACKET },
        payloadBuilder = { kwargs -> (kwargs["data"] as? ByteArray) ?: ByteArray(264) }
    )

    val AppDataGetSleepNotification = BandCommand(
        name = "AppData_GetSleepNotification",
        facility = Facility.ModulePersistedApplicationData,
        code = 18,
        transferless = true,
        expectedResponseLength = BandRemindersCodec.SLEEP_NOTIFICATION_SIZE,
        argumentBuilder = { EMPTY_PACKET },
        responseParser = { raw -> raw }
    )

    val AppDataDisableSleepNotification = BandCommand(
        name = "AppData_DisableSleepNotification",
        facility = Facility.ModulePersistedApplicationData,
        code = 19,
        transferless = false,
        argumentBuilder = { EMPTY_PACKET }
    )

    val AppDataSetLightExposureNotification = BandCommand(
        name = "AppData_SetLightExposureNotification",
        facility = Facility.ModulePersistedApplicationData,
        code = 21,
        transferless = false,
        argumentBuilder = { EMPTY_PACKET },
        payloadBuilder = { kwargs -> (kwargs["data"] as? ByteArray) ?: ByteArray(271) }
    )

    val AppDataGetLightExposureNotification = BandCommand(
        name = "AppData_GetLightExposureNotification",
        facility = Facility.ModulePersistedApplicationData,
        code = 22,
        transferless = true,
        expectedResponseLength = BandRemindersCodec.LIGHT_NOTIFICATION_SIZE,
        argumentBuilder = { EMPTY_PACKET },
        responseParser = { raw -> raw }
    )

    val AppDataDisableLightExposureNotification = BandCommand(
        name = "AppData_DisableLightExposureNotification",
        facility = Facility.ModulePersistedApplicationData,
        code = 23,
        transferless = false,
        argumentBuilder = { EMPTY_PACKET }
    )

    // ── Golf Course File Transfer (Facility 0xA1 / LibraryGolf, Band 2) ─────

    val GolfCourseFileWrite = BandCommand(
        name = "Golf_CourseFileWrite",
        facility = Facility.LibraryGolf,
        code = 0,
        transferless = false,
        argumentBuilder = { EMPTY_PACKET },
        payloadBuilder = { kwargs -> (kwargs["data"] as? ByteArray) ?: EMPTY_PACKET }
    )

    val GolfCourseFileGetMaxSize = BandCommand(
        name = "Golf_CourseFileGetMaxSize",
        facility = Facility.LibraryGolf,
        code = 1,
        transferless = true,
        expectedResponseLength = 4,
        argumentBuilder = { EMPTY_PACKET },
        responseParser = { raw ->
            if (raw.size >= 4) {
                ByteBuffer.wrap(raw, 0, 4).order(ByteOrder.LITTLE_ENDIAN).int
            } else {
                0
            }
        }
    )

    // ── On-Wrist Keyboard (Facility 0x9F / LibraryKeyboard, Band 2) ─────────
    // 407-byte struct matching KeyboardCommand.java:
    //   [0]      uint8     msgType (0=Init, 2=CandidatesForNextWord, 3=CandidatesForWord, 4=End)
    //   [1]      uint8     numCandidates (0..4)
    //   [2]      uint8     wordIndex
    //   [3..6]   uint32_le dataLength
    //   [7..406] byte[400] null-terminated UTF-8 candidate strings
    val KeyboardCommand = BandCommand(
        name = "Keyboard_Command",
        facility = Facility.LibraryKeyboard,
        code = 0,
        transferless = false,
        argumentBuilder = { EMPTY_PACKET },
        payloadBuilder = { kwargs ->
            val msgType = (kwargs["msgType"] as? Int) ?: 0
            val wordIndex = (kwargs["wordIndex"] as? Int) ?: 0
            val buf = ByteBuffer.allocate(407).order(ByteOrder.LITTLE_ENDIAN)
            buf.put(msgType.toByte())
            buf.put(0.toByte()) // numCandidates
            buf.put(wordIndex.toByte())
            buf.putInt(0) // dataLength
            buf.array()
        }
    )

    val SRAMFWUpdateLoadData = BandCommand(
        name = "SRAMFWUpdate_LoadData",
        facility = Facility.LibrarySRAMFWUpdate,
        code = 0,
        transferless = false,
        argumentBuilder = { EMPTY_PACKET },
        payloadBuilder = { kwargs ->
            (kwargs["data"] as? ByteArray) ?: (kwargs["payload"] as? ByteArray) ?: ByteArray(0)
        }
    )

    val DebugGetLogDump = BandCommand(
        name = "Debug_GetLogDump",
        facility = Facility.LibraryDebug,
        code = 1,
        transferless = true,
        responseParser = { raw -> raw }
    )

    val CoreModuleSdkCheck = BandCommand(
        name = "CoreModule_SdkCheck",
        facility = Facility.LibraryJutil,
        code = 7,
        transferless = false,
        argumentBuilder = { kwargs ->
            val platform = (kwargs["platform"] as? Int) ?: 3 // Desktop=3
            int32le(platform)
        }
    )

    private val EMPTY_PACKET = ByteArray(0)

    private val ALL: List<BandCommand> by lazy {
        listOf(
            CoreModuleGetVersion, CoreModuleGetUniqueID, CoreModuleWhoAmI,
            CoreModuleGetLogVersion, CoreModuleGetApiVersion, CoreModuleSdkCheck,
            TimeGetUtcTime, TimeSetUtcTime, TimeGetLocalTime,
            LoggerGetChunkCounts, LoggerFlush, LoggerGetChunkRangeMetadata, LoggerGetChunkRangeData,
            ProfileGetDataApp, ProfileSetDataApp,
            SystemSettingsOobeCompleteSet, SystemSettingsOobeCompleteGet,
            SystemSettingsFactoryReset, SystemSettingsGetTimeZone, SystemSettingsSetTimeZone,
            SystemSettingsEnableDemoMode, SystemSettingsDisableDemoMode,
            InstalledAppListGetMaxTileCount, InstalledAppListGetMaxTileAllocatedCount,
            InstalledAppListGetNoImages,
            InstalledAppListGetDefaultsNoImages,
            InstalledAppListStartStripSyncStart, InstalledAppListStartStripSyncEnd,
            InstalledAppListGetSettingsMask, InstalledAppListSetSettingsMask,
            InstalledAppListGet, InstalledAppListSet,
            HapticPlayVibrationStream,
            FireballUINavigateToScreen, FireballUIReadMeTileImage, FireballUIWriteMeTileImageWithID,
            FireballUIClearMeTileImage, FireballUIGetScreenId, UIEndConnectedOOBE,
            FireballUISetSmsResponse, FireballUIGetAllSmsResponse,
            ThemeColorSetFirstPartyTheme, ThemeColorGetFirstPartyTheme, ThemeColorSetCustomTheme, ThemeColorReset,
            OobeSetStage, OobeGetStage, OobeFinalize,
            GetPcbId, GetProductSerialNumber, GetBluetoothMac,
            Notification, NotificationProtoBuf, GpsIsEnabled,
            DynamicAppRegisterApp, DynamicAppRemoveApp, DynamicPageLayoutSet,
            RemoteSubscriptionSubscribe, RemoteSubscriptionUnsubscribe,
            RemoteSubscriptionGetDataLength, RemoteSubscriptionGetData,
            GoalTrackerSet, CortanaNotification, CortanaSetConsent,
            PersistedStatisticsGetSleep, LoggerDeleteChunkRange,
            SRAMFWUpdateLoadData, DebugGetLogDump
        )
    }

    fun find(facility: Facility, code: Int): BandCommand? =
        ALL.find { it.facility == facility && it.code == code }

    fun byName(name: String): BandCommand? =
        ALL.find { it.name == name }

    fun all(): List<BandCommand> = ALL
}

/**
 * Parses the 2576-byte payload returned by FireballUI_GetAllSmsResponse (Facility 0xC3, Code 11):
 * 8 fixed slots × 161 UTF-16LE chars (322 bytes each). Slots 0..3 = Call, 4..7 = SMS/Messages.
 */
fun parseAllQuickResponses(raw: ByteArray): List<String> {
    val slotBytes = 161 * 2
    val result = mutableListOf<String>()
    for (slot in 0 until 8) {
        val start = slot * slotBytes
        if (start + 2 > raw.size) {
            result.add("")
            continue
        }
        val end = minOf(start + slotBytes, raw.size)
        val sb = StringBuilder()
        var pos = start
        while (pos + 1 < end) {
            val code = (raw[pos].toInt() and 0xFF) or ((raw[pos + 1].toInt() and 0xFF) shl 8)
            if (code == 0) break
            sb.append(code.toChar())
            pos += 2
        }
        result.add(sb.toString())
    }
    return result
}

data class ModuleVersion(
    val name: String,
    val pcbId: Int,
    val major: Int, val minor: Int,
    val revision: Int, val build: Int,
    val debug: Boolean
) {
    override fun toString() = "$name v$major.$minor.$revision.$build${if (debug) " (debug)" else ""}"
}

data class LoggerChunkCounts(val logged: Long, val total: Long)

data class ChunkRangeMetadata(val startSeq: Long, val endSeq: Long, val byteCount: Long)

enum class FeelingType(val code: Int) {
    Unknown(0),
    Happy(1),
    Content(2),
    Bad(3),
    Injured(4);

    companion object {
        fun fromCode(code: Int): FeelingType = entries.find { it.code == code } ?: Unknown
    }
}

data class BandSleepStatistics(
    val timestamp: Long,               // Epoch millis start
    val version: Int,                  // ushort
    val durationSeconds: Long,         // total duration in seconds
    val timesWokeUp: Long,             // number of awakenings
    val timeAwakeSeconds: Long,        // seconds awake
    val timeAsleepSeconds: Long,       // seconds asleep
    val caloriesBurned: Long,          // calories burned
    val restingHeartRate: Long,        // resting heart rate bpm
    val endTime: Long,                 // Epoch millis end
    val timeToFallAsleepSeconds: Long, // seconds to fall asleep
    val feeling: FeelingType,
    val nativeEfficiency: Int? = null, // 0..100% from firmware (bytes 34..37); null when unavailable
    val restfulSleepSeconds: Long = 0L,
    val restlessSleepSeconds: Long = 0L,
    val lowestHeartRate: Int = 0,
    val peakHeartRate: Int = 0,
    val isAutoDetected: Boolean = false
) {
    val durationMinutes: Long get() = durationSeconds / 60
    val sleepMinutes: Long get() = timeAsleepSeconds / 60
    val awakeMinutes: Long get() = timeAwakeSeconds / 60
    val fallAsleepMinutes: Long get() = timeToFallAsleepSeconds / 60
    val sleepEfficiency: Int get() = sleepEfficiencyPercent(nativeEfficiency, timeAsleepSeconds, durationSeconds)
    val hasData: Boolean get() = timestamp > 0 && endTime > timestamp &&
        durationSeconds > 0 && durationSeconds <= (endTime - timestamp) / 1000L + 1L &&
        timeAsleepSeconds in 0..durationSeconds && timeAwakeSeconds in 0..durationSeconds &&
        timeAwakeSeconds <= durationSeconds - timeAsleepSeconds &&
        timeToFallAsleepSeconds in 0..durationSeconds && timesWokeUp >= 0
}

internal fun sleepEfficiencyPercent(nativeEfficiency: Int?, asleepSeconds: Long, durationSeconds: Long): Int {
    if (nativeEfficiency != null && nativeEfficiency in 0..100) return nativeEfficiency
    if (durationSeconds <= 0 || asleepSeconds <= 0) return 0
    if (asleepSeconds >= durationSeconds) return 100
    return (asleepSeconds.toDouble() / durationSeconds.toDouble() * 100.0).toInt().coerceIn(0, 100)
}

/** A nonempty but invalid summary is a sync error, not evidence of no session. */
fun parseSleepStatisticsResponse(raw: ByteArray): BandSleepStatistics? {
    require(raw.size == 54) { "Unexpected sleep summary length (${raw.size} bytes)" }
    val stats = parseSleepStatistics(raw)
    if (stats != null) return stats
    val absent = listOf(10 until 14, 18 until 26, 38 until 50).all { range ->
        range.all { raw[it] == 0.toByte() }
    }
    require(absent) { "The Band returned a sleep summary that could not be decoded. The recorded session has not been deleted; retry sync." }
    return null
}

fun parseSleepStatistics(raw: ByteArray): BandSleepStatistics? {
    if (raw.size < 54) return null
    // The leading FILETIME is the response snapshot time, not the sleep start.
    // Captured v7 summaries advance this field on each read while EndTime and
    // millisecond duration counters remain unchanged for the completed session.
    val snapshotFileTime = parseUInt64(raw.copyOfRange(0, 8))
    val version = parseUInt16(raw.copyOfRange(8, 10))
    val durationMillis = parseUInt32(raw.copyOfRange(10, 14))
    val timesWokeUp = parseUInt32(raw.copyOfRange(14, 18))
    val timeAwake = parseUInt32(raw.copyOfRange(18, 22)) / 1000L
    val timeAsleep = parseUInt32(raw.copyOfRange(22, 26)) / 1000L
    val calories = parseUInt32(raw.copyOfRange(26, 30))
    val restingHr = parseUInt32(raw.copyOfRange(30, 34))
    // bytes 34..37: mPreviousSleepEfficiency directly from Band firmware
    val nativeEfficiency = parseUInt32(raw.copyOfRange(34, 38)).takeIf { it in 0L..100L }?.toInt()
    val endFileTime = parseUInt64(raw.copyOfRange(38, 46))
    val fallAsleep = parseUInt32(raw.copyOfRange(46, 50)) / 1000L
    val feelingCode = parseUInt32(raw.copyOfRange(50, 54)).toInt()
    val endTime = if (endFileTime > 0) BandTimeUtil.fromFileTimeTicks(endFileTime) else 0L

    return BandSleepStatistics(
        timestamp = if (snapshotFileTime > 0 && endTime > durationMillis) endTime - durationMillis else 0L,
        version = version,
        durationSeconds = durationMillis / 1000L,
        timesWokeUp = timesWokeUp,
        timeAwakeSeconds = timeAwake,
        timeAsleepSeconds = timeAsleep,
        caloriesBurned = calories,
        restingHeartRate = restingHr,
        endTime = endTime,
        timeToFallAsleepSeconds = fallAsleep,
        feeling = FeelingType.fromCode(feelingCode),
        nativeEfficiency = nativeEfficiency
    ).takeIf { it.hasData }
}

fun parseRunStatistics(raw: ByteArray): BandRunStatistics? {
    if (raw.size < 50) return null
    val startFileTime = parseUInt64(raw.copyOfRange(0, 8))
    val version = parseUInt16(raw.copyOfRange(8, 10))
    val duration = parseUInt32(raw.copyOfRange(10, 14))
    val distanceCm = parseUInt32(raw.copyOfRange(14, 18))
    val paceMsPerMeter = parseUInt32(raw.copyOfRange(18, 22))
    val bestSplitMs = parseUInt32(raw.copyOfRange(22, 26))
    val calories = parseUInt32(raw.copyOfRange(26, 30))
    val avgHr = parseUInt32(raw.copyOfRange(30, 34))
    val maxHr = parseUInt32(raw.copyOfRange(34, 38))
    val endFileTime = parseUInt64(raw.copyOfRange(38, 46))
    val feelingCode = parseUInt32(raw.copyOfRange(46, 50)).toInt()

    return BandRunStatistics(
        timestamp = if (startFileTime > 0) BandTimeUtil.fromFileTimeTicks(startFileTime) else 0L,
        version = version,
        durationSeconds = duration,
        distanceMeters = distanceCm / 100.0,
        avgPaceSecondsPerMeter = paceMsPerMeter / 1000.0,
        bestSplitSeconds = bestSplitMs / 1000L,
        calories = calories,
        avgHeartrate = avgHr,
        maxHeartrate = maxHr,
        endTime = if (endFileTime > 0) BandTimeUtil.fromFileTimeTicks(endFileTime) else 0L,
        feeling = FeelingType.fromCode(feelingCode)
    )
}

fun parseWorkoutStatistics(raw: ByteArray): BandWorkoutStatistics? {
    if (raw.size < 38) return null
    val startFileTime = parseUInt64(raw.copyOfRange(0, 8))
    val version = parseUInt16(raw.copyOfRange(8, 10))
    val duration = parseUInt32(raw.copyOfRange(10, 14))
    val calories = parseUInt32(raw.copyOfRange(14, 18))
    val avgHr = parseUInt32(raw.copyOfRange(18, 22))
    val maxHr = parseUInt32(raw.copyOfRange(22, 26))
    val endFileTime = parseUInt64(raw.copyOfRange(26, 34))
    val feelingCode = parseUInt32(raw.copyOfRange(34, 38)).toInt()

    return BandWorkoutStatistics(
        timestamp = if (startFileTime > 0) BandTimeUtil.fromFileTimeTicks(startFileTime) else 0L,
        version = version,
        durationSeconds = duration,
        calories = calories,
        avgHeartrate = avgHr,
        maxHeartrate = maxHr,
        endTime = if (endFileTime > 0) BandTimeUtil.fromFileTimeTicks(endFileTime) else 0L,
        feeling = FeelingType.fromCode(feelingCode)
    )
}


data class SystemTime(
    val year: Int, val month: Int, val dayOfWeek: Int, val day: Int,
    val hour: Int, val minute: Int, val second: Int, val millis: Int
) {
    override fun toString() = String.format(
        "%04d-%02d-%02d %02d:%02d:%02d.%03d", year, month, day, hour, minute, second, millis
    )
}

data class ThemeColors(
    val base: Int,
    val highlight: Int,
    val lowlight: Int,
    val secondaryText: Int,
    val highContrast: Int,
    val muted: Int
) {
    fun toBytes(): ByteArray {
        // Microsoft Band firmware expects 24-bit RGB (top byte 0x00) per StrappColorPalette.toBytes
        return int32le(base and 0x00FFFFFF) +
                int32le(highlight and 0x00FFFFFF) +
                int32le(lowlight and 0x00FFFFFF) +
                int32le(secondaryText and 0x00FFFFFF) +
                int32le(highContrast and 0x00FFFFFF) +
                int32le(muted and 0x00FFFFFF)
    }

    companion object {
        // Official Microsoft Band 2 signature Neon theme ("Cargo")
        val DEFAULT = ThemeColors(
            base = 0x7842CF,
            highlight = 0xA869F9,
            lowlight = 0x6638B0,
            secondaryText = 0x904BF2,
            highContrast = 0x8A5FCE,
            muted = 0x432474
        )

        fun parse(raw: ByteArray): ThemeColors? {
            if (raw.size < 24) return null
            return ThemeColors(
                base = parseUInt32(raw.copyOfRange(0, 4)).toInt() and 0x00FFFFFF,
                highlight = parseUInt32(raw.copyOfRange(4, 8)).toInt() and 0x00FFFFFF,
                lowlight = parseUInt32(raw.copyOfRange(8, 12)).toInt() and 0x00FFFFFF,
                secondaryText = parseUInt32(raw.copyOfRange(12, 16)).toInt() and 0x00FFFFFF,
                highContrast = parseUInt32(raw.copyOfRange(16, 20)).toInt() and 0x00FFFFFF,
                muted = parseUInt32(raw.copyOfRange(20, 24)).toInt() and 0x00FFFFFF
            )
        }
    }
}

class TimeZoneStruct(
    val name: String = "",
    val zoneOffsetMinutes: Short = 0,
    val daylightOffsetMinutes: Short = 0,
    val standardDate: SystemTime = SystemTime(0, 0, 0, 0, 0, 0, 0, 0),
    val daylightDate: SystemTime = SystemTime(0, 0, 0, 0, 0, 0, 0, 0)
) {
    fun toBytes(): ByteArray {
        val buf = ByteArray(96)
        val nameBytes = name.take(30).toByteArray(Charsets.UTF_16LE)
        nameBytes.copyInto(buf, 0, 0, nameBytes.size.coerceAtMost(60))

        int16le(zoneOffsetMinutes.toInt()).copyInto(buf, 60)
        int16le(daylightOffsetMinutes.toInt()).copyInto(buf, 62)

        systemTimeToBytes(standardDate).copyInto(buf, 64)
        systemTimeToBytes(daylightDate).copyInto(buf, 80)

        return buf
    }

    private fun systemTimeToBytes(st: SystemTime): ByteArray {
        return int16le(st.year) +
                int16le(st.month) +
                int16le(st.dayOfWeek) +
                int16le(st.day) +
                int16le(st.hour) +
                int16le(st.minute) +
                int16le(st.second) +
                int16le(st.millis)
    }

    companion object {
        /**
         * Build a TimeZoneStruct for the Band 2.
         *
         * Band 2 firmware does NOT support DST transitions (error 0xA0750004).
         * We always send daylightOffsetMinutes=0 and zeroed transition dates.
         * The zoneOffsetMinutes already reflects the current real UTC offset
         * (including any DST the OS applies), so the Band's clock stays correct.
         */
        fun current(): TimeZoneStruct {
            val tz = java.util.TimeZone.getDefault()
            val shortName = tz.getDisplayName(false, java.util.TimeZone.SHORT, java.util.Locale.getDefault()).take(30)
            // getOffset() returns the *actual* current offset (standard + DST if active)
            val currentOffsetMinutes = (tz.getOffset(System.currentTimeMillis()) / (1000 * 60)).toShort()

            return TimeZoneStruct(
                name = shortName,
                zoneOffsetMinutes = currentOffsetMinutes,
                daylightOffsetMinutes = 0,
                standardDate = SystemTime(0, 0, 0, 0, 0, 0, 0, 0),
                daylightDate = SystemTime(0, 0, 0, 0, 0, 0, 0, 0)
            )
        }

        fun parse(raw: ByteArray): TimeZoneStruct? {
            if (raw.size < 64) return null
            val nameBytes = raw.copyOfRange(0, 60)
            val name = String(nameBytes, Charsets.UTF_16LE).trimEnd('\u0000')
            val zoneOffset = parseInt16(raw.copyOfRange(60, 62)).toShort()
            val daylightOffset = parseInt16(raw.copyOfRange(62, 64)).toShort()
            val standardDate = if (raw.size >= 80) parseSystemTime(raw.copyOfRange(64, 80)) ?: SystemTime(0,0,0,0,0,0,0,0) else SystemTime(0,0,0,0,0,0,0,0)
            val daylightDate = if (raw.size >= 96) parseSystemTime(raw.copyOfRange(80, 96)) ?: SystemTime(0,0,0,0,0,0,0,0) else SystemTime(0,0,0,0,0,0,0,0)
            return TimeZoneStruct(name, zoneOffset, daylightOffset, standardDate, daylightDate)
        }
    }
}

class ProfileStruct(
    val version: Int = 1,
    val lastSync: Long = BandTimeUtil.nowTicks(),
    val profileId: UUID = UUID.randomUUID(),
    val birthday: Long = BandTimeUtil.nowTicks() - (25L * 365L * 24L * 3600L * 10_000_000L),
    val weightGrams: Int = 70_000,
    val heightMm: Int = 1750,
    val gender: Int = 0,
    val deviceName: String = "Band User",
    val isMetric: Boolean = true,
    val timeFormat: Int? = null, // null = auto (1 = 24h if metric else 3 = 12h)
    val dateFormat: Int? = null, // null = auto (2 = DDMMYYYY if metric else 4 = MMDDYYYY)
    val distanceMetric: Boolean? = null,
    val weightMetric: Boolean? = null,
    val tempMetric: Boolean? = null,
    val sizeMetric: Boolean? = null,
    val maxHr: Int = 190,
    val bandLocale: String = ""
) {
    val effectiveDistanceMetric: Boolean get() = distanceMetric ?: isMetric
    val effectiveWeightMetric: Boolean get() = weightMetric ?: isMetric
    val effectiveTempMetric: Boolean get() = tempMetric ?: isMetric
    val effectiveSizeMetric: Boolean get() = sizeMetric ?: weightMetric ?: isMetric
    val effectiveUse24HourClock: Boolean get() = (timeFormat ?: if (effectiveDistanceMetric) 1 else 3) == 1

    fun toBytes(): ByteArray {
        val buf = ByteArray(SIZE)
        var offset = 0

        // ProfileHeader (26 bytes)
        int16le(version).copyInto(buf, offset); offset += 2
        int64le(lastSync).copyInto(buf, offset); offset += 8
        // Profile UUID must be serialized as .NET GUID little-endian, matching
        // the same wire format used by tile IDs and everywhere else in the protocol.
        profileId.uuidToBytes().copyInto(buf, offset); offset += 16

        // Birthday: uint64 ticks (8 bytes)
        int64le(birthday).copyInto(buf, offset); offset += 8

        // Weight: uint32 grams (4 bytes, Band firmware valid range 35,000..250,000)
        int32le(weightGrams.coerceIn(35_000, 250_000)).copyInto(buf, offset); offset += 4

        // Height: uint16 mm (2 bytes, Band firmware valid range 1,000..2,500)
        int16le(heightMm.coerceIn(1_000, 2_500)).copyInto(buf, offset); offset += 2

        // Gender: uint8 (1 byte: 0 = male, 1 = female)
        buf[offset++] = (gender and 0xFF).toByte()

        // DeviceName: 16 chars * 2 = 32 bytes UTF-16LE
        val nameChars = deviceName.take(16).toCharArray()
        for (ch in nameChars) {
            buf[offset++] = (ch.code and 0xFF).toByte()
            buf[offset++] = ((ch.code shr 8) and 0xFF).toByte()
        }
        val remainingChars = 16 - nameChars.size
        for (i in 0 until remainingChars * 2) {
            buf[offset++] = 0
        }

        // LocaleSettings: 30 bytes
        // Decompiled from com.microsoft.band.device.LocaleSettings:
        // mLocaleName: 6 chars UTF-16LE (12B)
        // mLocation: uint16 LE (1 = US, 3 = GB) (2B)
        // mLanguage: uint16 LE (1 = EN_US, 2 = EN_GB) (2B)
        // mDateSeparator / mNumberSeparator / mDecimalSeparator: 3 x char UTF-16LE (6B)
        // mTimeFormat (1B), mDateFormat (1B), mSizeUnit (1B), mDistanceUnit (1B),
        // mWeightUnit (1B), mVolumeUnit (1B), mEnergyUnit (1B), mTempUnit (1B)
        val localeMetric = effectiveDistanceMetric
        val (localeStr, locationCode, languageCode) = when (bandLocale.trim()) {
            "en-US" -> Triple("en-US", 1, 1)
            "en-GB" -> Triple("en-GB", 3, 2)
            "fr-FR" -> Triple("fr-FR", 84, 3)
            "de-DE" -> Triple("de-DE", 94, 4)
            "it-IT" -> Triple("it-IT", 118, 5)
            "es-ES" -> Triple("es-ES", 217, 6)
            else -> if (localeMetric) Triple("en-GB", 3, 2) else Triple("en-US", 1, 1)
        }
        val localeChars = localeStr.take(6).toCharArray()
        for (ch in localeChars) {
            buf[offset++] = (ch.code and 0xFF).toByte()
            buf[offset++] = ((ch.code shr 8) and 0xFF).toByte()
        }
        val remainingLocale = 6 - localeChars.size
        for (i in 0 until remainingLocale * 2) {
            buf[offset++] = 0
        }
        int16le(locationCode).copyInto(buf, offset); offset += 2 // Location
        int16le(languageCode).copyInto(buf, offset); offset += 2 // Language
        buf[offset++] = '/'.code.toByte(); buf[offset++] = 0 // Date separator '/'
        buf[offset++] = ','.code.toByte(); buf[offset++] = 0 // Number separator ','
        buf[offset++] = '.'.code.toByte(); buf[offset++] = 0 // Decimal separator '.'

        // Critical: UnitType in Band firmware is 1 = IMPERIAL, 2 = METRIC (NEVER 0).
        // Sending 0 causes firmware Oobe_Finalize rejection: 0xA0AD000E (PROFILE_UNIT_INVALID).
        fun unitByte(metric: Boolean): Byte = if (metric) 2 else 1
        val effectiveTimeFormat = timeFormat ?: if (effectiveDistanceMetric) 1 else 3
        val effectiveDateFormat = dateFormat ?: if (effectiveDistanceMetric) 2 else 4
        buf[offset++] = effectiveTimeFormat.toByte() // timeFormat: 1 = 24h (HHmmss), 3 = 12h (hhmmss)
        buf[offset++] = effectiveDateFormat.toByte() // dateFormat: 2 = DDMMYYYY, 4 = MMDDYYYY
        buf[offset++] = unitByte(effectiveSizeMetric) // sizeUnit: 1 = IMPERIAL, 2 = METRIC
        buf[offset++] = unitByte(effectiveDistanceMetric) // distanceUnit: 1 = IMPERIAL, 2 = METRIC
        buf[offset++] = unitByte(effectiveWeightMetric) // weightUnit: 1 = IMPERIAL, 2 = METRIC
        buf[offset++] = unitByte(effectiveDistanceMetric) // volumeUnit: 1 = IMPERIAL, 2 = METRIC
        buf[offset++] = unitByte(effectiveDistanceMetric) // energyUnit: 1 = IMPERIAL, 2 = METRIC
        buf[offset++] = unitByte(effectiveTempMetric) // tempUnit: 1 = IMPERIAL, 2 = METRIC

        buf[offset++] = (if (effectiveDistanceMetric) 1 else 0).toByte() // runDisplayUnits: 0 = Local, 1 = SI
        buf[offset++] = 0 // telemetryEnabled

        // HWAGChangeTime
        int64le(lastSync).copyInto(buf, offset); offset += 8
        buf[offset++] = 0 // HWAGChangeAgent

        // DeviceNameChangeTime
        int64le(lastSync).copyInto(buf, offset); offset += 8
        buf[offset++] = 0 // DeviceNameChangeAgent

        // LocaleSettingsChangeTime
        int64le(lastSync).copyInto(buf, offset); offset += 8
        buf[offset++] = 0 // LocaleSettingsChangeAgent

        // LanguageChangeTime
        int64le(lastSync).copyInto(buf, offset); offset += 8
        buf[offset++] = 0 // LanguageChangeAgent

        buf[offset++] = maxHr.coerceIn(100, 230).toByte() // MaxHR

        // Remaining 255 bytes reserved are zeros (offset 142..397)
        return buf
    }

    companion object {
        const val SIZE = 397

        fun defaultProfile(
            name: String = "Band User",
            heightCm: Int = 175,
            weightKg: Int = 70,
            gender: Int = 0,
            isMetric: Boolean = true
        ): ProfileStruct {
            val nowTicks = BandTimeUtil.nowTicks()
            val approx25YearsTicks = 25L * 365L * 24L * 3600L * 10_000_000L
            val birthdayTicks = (nowTicks - approx25YearsTicks).coerceAtLeast(0L)
            return ProfileStruct(
                version = 1,
                lastSync = nowTicks,
                profileId = UUID.randomUUID(),
                birthday = birthdayTicks,
                weightGrams = weightKg * 1000,
                heightMm = heightCm * 10,
                gender = gender,
                deviceName = name,
                isMetric = isMetric
            )
        }

        fun parse(raw: ByteArray): ProfileStruct {
            val version = if (raw.size >= 2) parseInt16(raw.copyOfRange(0, 2)) else 0
            val lastSync = if (raw.size >= 10) parseUInt64(raw.copyOfRange(2, 10)) else 0L
            val parsedUuid = if (raw.size >= 26) {
                val idBytes = raw.copyOfRange(10, 26)
                if (idBytes.any { it != 0.toByte() }) idBytes.bytesToUuid() else UUID.randomUUID()
            } else {
                UUID.randomUUID()
            }
            val birthday = if (raw.size >= 34) parseUInt64(raw.copyOfRange(26, 34)) else 0L
            val weight = if (raw.size >= 38) parseInt32(raw.copyOfRange(34, 38)) else 0
            val height = if (raw.size >= 40) parseUInt16(raw.copyOfRange(38, 40)) else 0
            val gender = if (raw.size >= 41) raw[40].toInt() and 0xFF else 0
            val nameBytes = if (raw.size >= 73) raw.copyOfRange(41, 73) else ByteArray(0)
            val name = String(nameBytes, Charsets.UTF_16LE).trimEnd('\u0000')
            val timeFormat = if (raw.size >= 96) (raw[95].toInt() and 0xFF).takeIf { it == 1 || it == 3 } else null
            val dateFormat = if (raw.size >= 97) (raw[96].toInt() and 0xFF).takeIf { it in 1..4 } else null
            // UnitType bytes: 1 = Imperial, 2 = Metric
            val sizeMetric = if (raw.size >= 98) raw[97].toInt() == 2 else true
            val distanceMetric = if (raw.size >= 99) raw[98].toInt() == 2 else sizeMetric
            val weightMetric = if (raw.size >= 100) raw[99].toInt() == 2 else sizeMetric
            val tempMetric = if (raw.size >= 103) raw[102].toInt() == 2 else sizeMetric
            val maxHr = if (raw.size >= 142) (raw[141].toInt() and 0xFF).takeIf { it in 100..230 } ?: 190 else 190
            return ProfileStruct(
                version = version,
                lastSync = lastSync,
                profileId = parsedUuid,
                birthday = birthday,
                weightGrams = weight,
                heightMm = height,
                gender = gender,
                deviceName = name,
                isMetric = distanceMetric,
                timeFormat = timeFormat,
                dateFormat = dateFormat,
                distanceMetric = distanceMetric,
                weightMetric = weightMetric,
                tempMetric = tempMetric,
                sizeMetric = sizeMetric,
                maxHr = maxHr
            )
        }
    }
}


private fun parseUInt16(raw: ByteArray): Int =
    if (raw.size >= 2) (raw[0].toInt() and 0xFF) or ((raw[1].toInt() and 0xFF) shl 8) else 0

private fun parseInt16(raw: ByteArray): Int =
    if (raw.size >= 2) {
        val u = parseUInt16(raw)
        if (u >= 0x8000) u - 0x10000 else u
    } else 0

private fun parseUInt32(raw: ByteArray): Long =
    if (raw.size >= 4) {
        (raw[0].toLong() and 0xFF) or
                ((raw[1].toLong() and 0xFF) shl 8) or
                ((raw[2].toLong() and 0xFF) shl 16) or
                ((raw[3].toLong() and 0xFF) shl 24)
    } else 0L

private fun parseInt32(raw: ByteArray): Int = parseUInt32(raw).toInt()

private fun parseUInt64(raw: ByteArray): Long =
    if (raw.size >= 8) {
        var result = 0L
        for (i in 0..7) {
            result = result or ((raw[i].toLong() and 0xFF) shl (i * 8))
        }
        result
    } else 0L

private fun parseModuleVersions(raw: ByteArray): List<ModuleVersion> {
    val entries = mutableListOf<ModuleVersion>()
    var offset = 0
    while (offset + 19 <= raw.size) {
        val nameBytes = raw.copyOfRange(offset, offset + 5)
        val name = String(nameBytes, Charsets.US_ASCII).trimEnd('\u0000')
        val pcbId = raw[offset + 5].toInt() and 0xFF
        val major = parseUInt16(raw.copyOfRange(offset + 6, offset + 8))
        val minor = parseUInt16(raw.copyOfRange(offset + 8, offset + 10))
        val revision = parseUInt32(raw.copyOfRange(offset + 10, offset + 14)).toInt()
        val build = parseUInt32(raw.copyOfRange(offset + 14, offset + 18)).toInt()
        val debug = (raw[offset + 18].toInt() and 1) != 0
        entries.add(ModuleVersion(name, pcbId, major, minor, revision, build, debug))
        offset += 19
    }
    return entries
}

private fun parseUniqueId(raw: ByteArray): String {
    if (raw.size < 2) return ""
    // First byte is the length prefix (number of useful bytes that follow)
    val prefixLen = raw[0].toInt() and 0xFF
    val end = (1 + prefixLen).coerceAtMost(raw.size)
    if (end <= 1) return ""
    val guidBytes = raw.copyOfRange(1, end)
    return String(guidBytes, Charsets.UTF_16LE).trimEnd('\u0000')
}

private fun parseSystemTime(raw: ByteArray): SystemTime? {
    if (raw.size < 16) return null
    return SystemTime(
        year = parseUInt16(raw.copyOfRange(0, 2)),
        month = parseUInt16(raw.copyOfRange(2, 4)),
        dayOfWeek = parseUInt16(raw.copyOfRange(4, 6)),
        day = parseUInt16(raw.copyOfRange(6, 8)),
        hour = parseUInt16(raw.copyOfRange(8, 10)),
        minute = parseUInt16(raw.copyOfRange(10, 12)),
        second = parseUInt16(raw.copyOfRange(12, 14)),
        millis = parseUInt16(raw.copyOfRange(14, 16))
    )
}
