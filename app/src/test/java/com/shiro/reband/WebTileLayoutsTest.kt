package com.shiro.reband

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.nio.ByteBuffer
import java.nio.ByteOrder

class WebTileLayoutsTest {

    @Test
    fun wrappedTextElementSerializesWithType3002AndUtf16Le() {
        val bytes = BandTileInstaller.PageElement.WrappedText(elementId = 2, text = "Hi").serialize()
        assertEquals(10, bytes.size)
        val bb = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
        assertEquals(3002.toShort(), bb.short)
        assertEquals(2.toShort(), bb.short)
        assertEquals(2.toShort(), bb.short)
        assertEquals("Hi", String(bytes, 6, 4, Charsets.UTF_16LE))
    }

    @Test
    fun allSixOfficialLayoutsMatchVerifiedElementIdsAndKinds() {
        assertEquals(6, WebTileLayout.entries.size)

        val scrolling = WebTileLayout.fromManifestName("MSBand_ScrollingText")!!
        assertEquals(WebTileSlotKind.TEXT, scrolling.slotForElementId(1)?.kind)
        assertEquals(WebTileSlotKind.WRAPPED_TEXT, scrolling.slotForElementId(2)?.kind)
        assertEquals(WebTileSlotKind.TEXT, scrolling.slotForElementId(3)?.kind)
        assertEquals(R.raw.msband_scrolling_text_v2, scrolling.rawResFor(BandClass.ENVOY))
        assertEquals(R.raw.msband_scrolling_text, scrolling.rawResFor(BandClass.CARGO))

        val noScrolling = WebTileLayout.fromManifestName("MSBand_NoScrollingText")!!
        assertEquals(listOf(1, 2, 3), noScrolling.slots.map { it.elementId })

        val singleMetric = WebTileLayout.fromManifestName("MSBand_SingleMetric")!!
        assertEquals(listOf(1, 2), singleMetric.slots.map { it.elementId })

        val threeIcons = WebTileLayout.fromManifestName("MSBand_MetricsWithIcons")!!
        assertEquals(listOf(11, 12, 21, 22, 31, 32), threeIcons.slots.map { it.elementId })
        assertEquals(WebTileSlotKind.ICON, threeIcons.slotForElementId(11)?.kind)
        assertEquals(WebTileSlotKind.TEXT, threeIcons.slotForElementId(12)?.kind)

        val iconMetric = WebTileLayout.fromManifestName("MSBand_SingleMetricWithIcon")!!
        assertEquals(listOf(11, 12, 21), iconMetric.slots.map { it.elementId })

        val secondary = WebTileLayout.fromManifestName("MSBand_SingleMetricWithSecondary")!!
        assertEquals(listOf(11, 13, 12, 21, 22), secondary.slots.map { it.elementId })
        assertTrue(secondary.slotForElementId(13)?.autoDivider == true)
        assertEquals(WebTileSlotKind.ICON, secondary.slotForElementId(21)?.kind)
        assertEquals(WebTileSlotKind.TEXT, secondary.slotForElementId(22)?.kind)

        assertNull(WebTileLayout.fromManifestName("Unknown_Layout"))
    }

    @Test
    fun assignLayoutSlotsDeduplicatesAndEnforcesFiveSlotHardwareLimit() {
        val mapped = WebTileLayout.assignLayoutSlots(
            listOf(WebTileLayout.SCROLLING_TEXT, WebTileLayout.SINGLE_METRIC, WebTileLayout.SCROLLING_TEXT)
        )
        assertEquals(
            mapOf(WebTileLayout.SCROLLING_TEXT to 0, WebTileLayout.SINGLE_METRIC to 1),
            mapped
        )

        assertThrows(IllegalArgumentException::class.java) {
            WebTileLayout.assignLayoutSlots(WebTileLayout.entries)
        }
    }
}
