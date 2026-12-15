package com.shiro.reband

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Test
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.UUID

class Band1CargoNotificationTest {

    @Test
    fun band1GenericDialogMatchesOfficialNotificationCommandWireFormat() {
        val tileId = UUID.fromString("64a29f65-70bb-4f32-99a2-0f250a05d427")
        val payload = BandNotificationBuilder.buildBand1GenericDialogPayload(
            tileId = tileId,
            title = "Hello",
            body = "Band 1",
            forceDialog = true
        )
        val bb = ByteBuffer.wrap(payload).order(ByteOrder.LITTLE_ENDIAN)
        assertEquals(100.toShort(), bb.short) // NotificationID.GENERIC_DIALOG = 100
        val guid = ByteArray(16).also { bb.get(it) }
        assertArrayEquals(tileId.uuidToBytes(), guid)
        assertEquals(10.toShort(), bb.short) // "Hello" = 5 chars * 2B UTF-16LE
        assertEquals(12.toShort(), bb.short) // "Band 1" = 6 chars * 2B UTF-16LE
        assertEquals(1.toByte(), bb.get())   // FORCE_GENERIC_DIALOG = 1
        assertEquals(0.toByte(), bb.get())   // rsvd2 = 0
        val line1 = ByteArray(10).also { bb.get(it) }
        val line2 = ByteArray(12).also { bb.get(it) }
        assertEquals("Hello", String(line1, Charsets.UTF_16LE))
        assertEquals("Band 1", String(line2, Charsets.UTF_16LE))
        assertEquals(0, bb.remaining())
    }

    @Test
    fun band1GenericDialogTruncatesTitleAt20AndBodyAt160Chars() {
        val tileId = UUID.randomUUID()
        val payload = BandNotificationBuilder.buildBand1GenericDialogPayload(
            tileId = tileId,
            title = "T".repeat(50),
            body = "B".repeat(300),
            forceDialog = false
        )
        val bb = ByteBuffer.wrap(payload).order(ByteOrder.LITTLE_ENDIAN)
        bb.short // 100
        bb.position(18)
        assertEquals(40.toShort(), bb.short)  // 20 * 2B
        assertEquals(320.toShort(), bb.short) // 160 * 2B
        assertEquals(0.toByte(), bb.get())    // UNMODIFIED_SETTING = 0
    }

    @Test
    fun band1ClearTileAndClearPageMatchOfficialIds102And103() {
        val tileId = UUID.fromString("22e2c56a-e64e-4e6f-8700-1ea1a3003001")
        val pageId = UUID.fromString("22e2c56a-e64e-4e6f-8700-1ea1a3003002")

        val clearTile = BandNotificationBuilder.buildBand1ClearTilePayload(tileId)
        assertEquals(18, clearTile.size)
        val bbTile = ByteBuffer.wrap(clearTile).order(ByteOrder.LITTLE_ENDIAN)
        assertEquals(102.toShort(), bbTile.short) // GENERIC_CLEAR_STRAPP = 102
        val tileGuid = ByteArray(16).also { bbTile.get(it) }
        assertArrayEquals(tileId.uuidToBytes(), tileGuid)

        val clearPage = BandNotificationBuilder.buildBand1ClearPagePayload(tileId, pageId)
        assertEquals(34, clearPage.size)
        val bbPage = ByteBuffer.wrap(clearPage).order(ByteOrder.LITTLE_ENDIAN)
        assertEquals(103.toShort(), bbPage.short) // GENERIC_CLEAR_PAGE = 103
        val tGuid = ByteArray(16).also { bbPage.get(it) }
        val pGuid = ByteArray(16).also { bbPage.get(it) }
        assertArrayEquals(tileId.uuidToBytes(), tGuid)
        assertArrayEquals(pageId.uuidToBytes(), pGuid)
    }
}
