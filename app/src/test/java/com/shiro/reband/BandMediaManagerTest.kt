package com.shiro.reband

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.nio.ByteBuffer
import java.nio.ByteOrder

class BandMediaManagerTest {

    @Test
    fun testMusicPageLayoutBlobEnvoy() {
        val blob = BandMediaManager.buildMusicPageLayoutBlob(isEnvoy = true)
        assertEquals(348, blob.size)

        val buf = ByteBuffer.wrap(blob).order(ByteOrder.LITTLE_ENDIAN)
        // Validate Header (16 bytes)
        assertEquals(1, buf.short.toInt()) // v1
        assertEquals(0, buf.short.toInt()) // v2
        assertEquals(0, buf.short.toInt()) // v3
        assertEquals(1, buf.short.toInt()) // PageHeader (type 1)
        assertEquals(0, buf.short.toInt())
        assertEquals(1, buf.short.toInt()) // Root count
        assertEquals(9, buf.short.toInt()) // Total elements (Root + Title + Artist + ControlsPanel + 5 Buttons)
        assertEquals(0xFFFE.toShort(), buf.short) // Check digit

        // Validate Root FlowPanel (type 1001, id 1)
        assertEquals(1001, buf.short.toInt())
        assertEquals(1, buf.short.toInt()) // id
        assertEquals(3, buf.short.toInt()) // 3 direct children (Title, Artist, ControlsPanel)
        val x1 = buf.short.toInt()
        val y1 = buf.short.toInt()
        val x2 = buf.short.toInt()
        val y2 = buf.short.toInt()
        assertEquals(15, x1)
        assertEquals(0, y1)
        assertEquals(260, x2) // 15 + 245
        assertEquals(128, y2)

        // Validate Artist TextBlock (type 3001, id 12) color is -1 (0xFFFFFFFF)
        buf.position(16 + 36 + 40) // skip header + root flow panel + title textblock
        assertEquals(3001, buf.short.toInt())
        assertEquals(12, buf.short.toInt()) // id 12 (ELEMENT_ARTIST)
        buf.position(buf.position() + 18) // skip childCount (2) + rect (8) + margins (8)
        val artStyle = buf.int
        val artStatus = buf.int
        val artColor = buf.int
        assertEquals(0x4840, artStyle)
        assertEquals(0, artStatus)
        assertEquals(-1, artColor) // Verified visible white
    }

    @Test
    fun testMusicPageLayoutBlobCargo() {
        val blob = BandMediaManager.buildMusicPageLayoutBlob(isEnvoy = false)
        assertEquals(348, blob.size)

        val buf = ByteBuffer.wrap(blob).order(ByteOrder.LITTLE_ENDIAN)
        buf.position(16) // skip header
        assertEquals(1001, buf.short.toInt())
        assertEquals(1, buf.short.toInt()) // id
        assertEquals(3, buf.short.toInt()) // 3 children
        val x1 = buf.short.toInt()
        val y1 = buf.short.toInt()
        val x2 = buf.short.toInt()
        val y2 = buf.short.toInt()
        assertEquals(15, x1)
        assertEquals(0, y1)
        assertEquals(260, x2)
        assertEquals(105, y2) // Cargo height
    }

    @Test
    fun testMusicPagePacketGeneration() {
        val title = "Bohemian Rhapsody"
        val artist = "Queen"
        val packet = BandTileInstaller.buildMusicPagePacket(
            title = title,
            artist = artist,
            isPlaying = true
        )

        assertNotNull(packet)
        assertTrue(packet.size > 50)

        val cmd = CommandPacket.fromBytes(packet)
        assertNotNull(cmd)
        assertEquals(Facility.ModuleNotification, cmd!!.facility)
        assertEquals(0, cmd.code)
        assertEquals(packet.size - 8, cmd.dataLength)

        // Notification GenericUpdate header (40 bytes):
        val payload = packet.copyOfRange(8, packet.size)
        val buf = ByteBuffer.wrap(payload).order(ByteOrder.LITTLE_ENDIAN)
        assertEquals(101.toShort(), buf.short) // GenericUpdate (101)
        val tileIdBytes = ByteArray(16)
        buf.get(tileIdBytes)
        assertEquals(BandMediaManager.MUSIC_TILE_ID.toString(), tileIdBytes.bytesToUuid().toString())
    }

    @Test
    fun testTextButtonElementSerialization() {
        val btn = BandTileInstaller.PageElement.TextButton(
            elementId = 22,
            text = "PLAY"
        )
        val bytes = btn.serialize()
        val buf = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)

        assertEquals(3303.toShort(), buf.short) // PageElementType.InteractiveButtonWithText
        assertEquals(22.toShort(), buf.short) // ElementId
        assertEquals(4.toShort(), buf.short) // Text length in chars

        val textBytes = ByteArray(8)
        buf.get(textBytes)
        val decoded = String(textBytes, Charsets.UTF_16LE)
        assertEquals("PLAY", decoded)
    }

    @Test
    fun testMusicPagePacketSymbolsWhenPlaying() {
        val packet = BandTileInstaller.buildMusicPagePacket(
            title = "Starboy",
            artist = "The Weeknd",
            isPlaying = true
        )
        // Check payload contains symbol buttons: "|<", "||", ">|", "-", "+"
        val payload = packet.copyOfRange(48, packet.size) // skip 8B cmd + 40B generic update header
        val payloadStr = String(payload, Charsets.UTF_16LE)
        assertTrue(payloadStr.contains("Starboy"))
        assertTrue(payloadStr.contains("The Weeknd"))
        assertTrue(payloadStr.contains("|<"))
        assertTrue(payloadStr.contains("||"))
        assertTrue(payloadStr.contains(">|"))
        assertTrue(payloadStr.contains("-"))
        assertTrue(payloadStr.contains("+"))
    }

    @Test
    fun testMusicPagePacketSymbolsWhenPaused() {
        val packet = BandTileInstaller.buildMusicPagePacket(
            title = "Starboy",
            artist = "The Weeknd",
            isPlaying = false
        )
        val payload = packet.copyOfRange(48, packet.size)
        val payloadStr = String(payload, Charsets.UTF_16LE)
        assertTrue(payloadStr.contains(">"))
        assertTrue(payloadStr.contains("|<"))
        assertTrue(payloadStr.contains(">|"))
    }

    @Test
    fun testBand2TwoPageIconButtonMusicLayoutsAndPackets() {
        val playbackBlob = BandMediaManager.buildMusicPlaybackLayoutBlob()
        val volumeBlob = BandMediaManager.buildMusicVolumeLayoutBlob()
        assertEquals(276, playbackBlob.size)
        assertEquals(276, volumeBlob.size)

        val pbBuf = ByteBuffer.wrap(playbackBlob).order(ByteOrder.LITTLE_ENDIAN)
        pbBuf.position(12)
        assertEquals(7, pbBuf.short.toInt()) // 7 elements: Root + Title + Artist + Row + 3 IconButtons

        val iconBtn = BandTileInstaller.PageElement.IconButton(
            elementId = BandMediaManager.ELEMENT_PLAY_PAUSE,
            iconIndex = BandMediaManager.ICON_PAUSE
        ).serialize()
        assertEquals(30, iconBtn.size)
        val ibBuf = ByteBuffer.wrap(iconBtn).order(ByteOrder.LITTLE_ENDIAN)
        assertEquals(3304.toShort(), ibBuf.short) // PageElementType.InteractiveButtonWithIcon
        assertEquals(BandMediaManager.ELEMENT_PLAY_PAUSE, ibBuf.short)
        assertEquals(BandMediaManager.ICON_PAUSE, ibBuf.short)
        assertEquals(BandMediaManager.ICON_PAUSE, ibBuf.short)
        assertEquals(13001.toShort(), ibBuf.short) // SetColors

        val playPkt = BandTileInstaller.buildMusicPlaybackPagePacket("Daft Punk", "Random Access Memories", isPlaying = true)
        val volPkt = BandTileInstaller.buildMusicVolumePagePacket(volumePercent = 67, isMuted = false)
        assertTrue(String(playPkt.copyOfRange(48, playPkt.size), Charsets.UTF_16LE).contains("Daft Punk"))
        assertTrue(String(volPkt.copyOfRange(48, volPkt.size), Charsets.UTF_16LE).contains("VOLUME  67%"))

        val mutedPkt = BandTileInstaller.buildMusicVolumePagePacket(volumePercent = 0, isMuted = true)
        assertTrue(String(mutedPkt.copyOfRange(48, mutedPkt.size), Charsets.UTF_16LE).contains("MUTED"))
    }

    @Test
    fun testControllerScoringPrioritizesActivePlayingSession() {
        val playingScore = BandMediaManager.scoreControllerState(
            playbackState = android.media.session.PlaybackState.STATE_PLAYING,
            actions = android.media.session.PlaybackState.ACTION_PLAY_PAUSE,
            hasTitle = true
        )
        val pausedScore = BandMediaManager.scoreControllerState(
            playbackState = android.media.session.PlaybackState.STATE_PAUSED,
            actions = android.media.session.PlaybackState.ACTION_PLAY_PAUSE,
            hasTitle = true
        )
        val idleScore = BandMediaManager.scoreControllerState(
            playbackState = android.media.session.PlaybackState.STATE_NONE,
            actions = 0L,
            hasTitle = false
        )
        assertTrue(playingScore > pausedScore)
        assertTrue(pausedScore > idleScore)
    }
}

