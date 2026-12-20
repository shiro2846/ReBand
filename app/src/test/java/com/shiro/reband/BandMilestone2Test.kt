package com.shiro.reband

import org.junit.Assert.*
import org.junit.Test
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.UUID

class BandMilestone2Test {

    @Test
    fun calendarUpdateProtobufEncodesTitleLocationAndFlagsPerBand2Spec() {
        val withLocation = BandCalendarEvent(
            title = "Team Standup",
            location = "Room 4B",
            startTimeMillis = 1_796_200_000_000L,
            durationMinutes = 30,
            notificationMinutes = 15,
            allDay = false,
            acceptedState = BandCalendarAcceptedState.ACCEPTED,
            canceled = false
        )
        val argsWithLoc = BandNotificationBuilder.calendarUpdateArgs(withLocation)
        assertEquals(NotificationPBMessageType.CalendarUpdate, argsWithLoc["pbType"])
        val bytesWithLoc = argsWithLoc["payload"] as ByteArray
        assertTrue(bytesWithLoc.isNotEmpty())
        assertEquals(0x0A.toByte(), bytesWithLoc[0]) // Field 1: ProtoFileTime
        assertTrue(bytesWithLoc.containsSubarray("Team Standup".toByteArray(Charsets.UTF_8)))
        assertTrue(bytesWithLoc.containsSubarray("Room 4B".toByteArray(Charsets.UTF_8)))
        // Field 4 (0x22) should be present when location is non-blank
        assertTrue(bytesWithLoc.contains(0x22.toByte()))
        assertTrue(bytesWithLoc.contains(0x2A.toByte()))

        val allDayCanceled = BandCalendarEvent(
            title = "Company Holiday",
            location = "",
            startTimeMillis = 1_796_200_000_000L,
            durationMinutes = 1440,
            notificationMinutes = null,
            allDay = true,
            acceptedState = BandCalendarAcceptedState.TENTATIVE,
            canceled = true
        )
        val bytesNoLoc = BandNotificationBuilder.buildCalendarUpdatePayload(allDayCanceled)
        assertTrue(bytesNoLoc.containsSubarray("Company Holiday".toByteArray(Charsets.UTF_8)))
        // Field 7 (0x38) with flags 0x05 (AllDay 0x04 | Canceled 0x01)
        assertTrue(bytesNoLoc.containsSubarray(byteArrayOf(0x38, 0x05)))
    }

    @Test
    fun weatherWmoMappingAndTilePacketOrderMatchOfficialBand2Layout() {
        assertEquals(BandWeatherIcon.CLEAR_DAY to "Clear", BandWeatherEngine.mapWmoCodeToBandWeather(0, isDay = true))
        assertEquals(BandWeatherIcon.CLEAR_NIGHT to "Clear", BandWeatherEngine.mapWmoCodeToBandWeather(0, isDay = false))
        assertEquals(BandWeatherIcon.RAIN to "Rain", BandWeatherEngine.mapWmoCodeToBandWeather(61))
        assertEquals(BandWeatherIcon.SNOW to "Snow", BandWeatherEngine.mapWmoCodeToBandWeather(73))
        assertEquals(BandWeatherIcon.LIGHTNING to "Storms", BandWeatherEngine.mapWmoCodeToBandWeather(95))

        val forecast = BandWeatherForecast(
            locationName = "Chicago",
            currentTemp = 68,
            currentIconId = BandWeatherIcon.CLEAR_DAY,
            currentCaption = "Clear",
            isMetric = false,
            daily = listOf(
                BandWeatherDay("Today", 72, 54, BandWeatherIcon.CLEAR_DAY, "Clear"),
                BandWeatherDay("Tomorrow", 65, 50, BandWeatherIcon.RAIN, "Rain")
            ),
            updatedAtMillis = 1_796_200_000_000L
        )

        val packets = BandWeatherEngine.buildWeatherTilePackets(forecast, use24HourClock = false)
        // 1 LastUpdated + 2 forecast days + 1 Now = 4 packets
        assertEquals(4, packets.size)

        // Packet 0 = LastUpdated (layoutIndex 0, pageId = WEATHER_LAST_UPDATED_PAGE_ID)
        assertTrue(packets[0].containsSubarray(BandWeatherEngine.WEATHER_LAST_UPDATED_PAGE_ID.uuidToBytes()))
        assertTrue(packets[0].containsSubarray("Chicago".toByteArray(Charsets.UTF_16LE)))

        // Packet 1 = Tomorrow (reverse order so Today is closer to Now)
        assertTrue(packets[1].containsSubarray(BandWeatherEngine.WEATHER_PAGE_IDS[2].uuidToBytes()))
        assertTrue(packets[1].containsSubarray("Tomorrow".toByteArray(Charsets.UTF_16LE)))

        // Packet 2 = Today
        assertTrue(packets[2].containsSubarray(BandWeatherEngine.WEATHER_PAGE_IDS[1].uuidToBytes()))
        assertTrue(packets[2].containsSubarray("Today".toByteArray(Charsets.UTF_16LE)))

        // Packet 3 (last pushed -> first shown on wrist) = Now with PageElement.Icon (3101)
        assertTrue(packets[3].containsSubarray(BandWeatherEngine.WEATHER_PAGE_IDS[0].uuidToBytes()))
        val iconElem = BandTileInstaller.PageElement.Icon(21, BandWeatherIcon.CLEAR_DAY.toShort()).serialize()
        assertEquals(6, iconElem.size)
        val iconBuf = ByteBuffer.wrap(iconElem).order(ByteOrder.LITTLE_ENDIAN)
        assertEquals(3101.toShort(), iconBuf.short)
        assertEquals(21.toShort(), iconBuf.short)
        assertEquals(0.toShort(), iconBuf.short)
        assertTrue(packets[3].containsSubarray(iconElem))
    }

    @Test
    fun quickReplyPacketParsingAndNotificationFlagsRoundTrip() {
        val tileUuid = BuiltInTile.Messages.uuid
        val replyText = "On my way!"
        val utf16 = replyText.toByteArray(Charsets.UTF_16LE)
        val buf = ByteBuffer.allocate(6 + 26 + utf16.size + 2).order(ByteOrder.LITTLE_ENDIAN)
        // 6-byte Push packet prefix
        buf.putShort(100) // PushServicePacketType.Sms
        buf.putInt(26 + utf16.size + 2)
        // TextMessageData payload
        buf.put(tileUuid.uuidToBytes())
        buf.putShort(1) // subType
        buf.putShort((utf16.size + 2).toShort()) // length
        buf.putInt(1042) // threadId
        buf.putShort(replyText.length.toShort()) // messageLength
        buf.put(utf16)
        buf.putShort(0) // null terminator

        val parsed = BandQuickReplyParser.parse(buf.array(), offset = 6, isCallDismiss = false)
        assertNotNull(parsed)
        assertEquals(tileUuid, parsed!!.tileId)
        assertEquals(1042, parsed.threadId)
        assertEquals("On my way!", parsed.message)
        assertFalse(parsed.isCallDismiss)

        // Verify quick-reply notification payload carries threadId + button/response capability tags
        val notifPayload = BandNotificationBuilder.buildTileMessagePayload(
            title = "Alex",
            body = "Where are you?",
            tileId = BuiltInTile.Messages.uuid,
            threadId = 42,
            enableQuickReply = true
        )
        assertTrue(notifPayload.containsSubarray(byteArrayOf(0x18, 42)))
        assertTrue(notifPayload.containsSubarray(byteArrayOf(0x68, 23))) // responseOptions: Keyboard | Dictation | Voice | Canned
        assertTrue(notifPayload.containsSubarray(byteArrayOf(0x70, 16))) // defaultButtonTypes: ReplyPanel
    }

    @Test
    fun quickResponseAllParserAndSettingsMaskCommandBuildExactBytes() {
        val raw = ByteArray(2576)
        val samples = listOf("Call 1", "Call 2", "Call 3", "Call 4", "SMS 1", "SMS 2", "SMS 3", "SMS 4")
        samples.forEachIndexed { idx, msg ->
            val bytes = msg.toByteArray(Charsets.UTF_16LE)
            bytes.copyInto(raw, destinationOffset = idx * 322)
        }
        val parsed = parseAllQuickResponses(raw)
        assertEquals(samples, parsed)

        val tileId = BuiltInTile.Calendar.uuid
        val mask = BandTileInstaller.TileSettings.ENABLE_NOTIFICATION or BandTileInstaller.TileSettings.ENABLE_BADGING
        val payload = BandCommands.InstalledAppListSetSettingsMask.payloadBuilder(
            mapOf("tileId" to tileId, "settingsMask" to mask)
        )
        assertEquals(18, payload.size)
        assertArrayEquals(tileId.uuidToBytes(), payload.copyOfRange(0, 16))
        assertEquals(0x03.toByte(), payload[16])
        assertEquals(0x00.toByte(), payload[17])
    }

    private fun ByteArray.containsSubarray(needle: ByteArray): Boolean {
        if (needle.isEmpty() || needle.size > size) return false
        outer@ for (i in 0..(size - needle.size)) {
            for (j in needle.indices) {
                if (this[i + j] != needle[j]) continue@outer
            }
            return true
        }
        return false
    }
}
