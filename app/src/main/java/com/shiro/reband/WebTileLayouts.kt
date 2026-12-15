package com.shiro.reband

import androidx.annotation.RawRes

enum class WebTileSlotKind {
    TEXT,
    WRAPPED_TEXT,
    ICON
}

data class WebTileLayoutSlot(
    val elementId: Int,
    val kind: WebTileSlotKind,
    val label: String,
    val placeholder: String,
    val autoDivider: Boolean = false
)

/**
 * Registry of all 6 official Microsoft Band Web Tile page layouts bundled in res/raw/.
 * Element IDs and types are verified directly against the official Cargo (Band 1) and
 * Envoy (Band 2 _v2) binary .lblob files.
 */
enum class WebTileLayout(
    val manifestName: String,
    val displayTitle: String,
    @RawRes val cargoRawRes: Int,
    @RawRes val envoyRawRes: Int,
    val slots: List<WebTileLayoutSlot>
) {
    SCROLLING_TEXT(
        manifestName = "MSBand_ScrollingText",
        displayTitle = "Scrolling text wrap",
        cargoRawRes = R.raw.msband_scrolling_text,
        envoyRawRes = R.raw.msband_scrolling_text_v2,
        slots = listOf(
            WebTileLayoutSlot(1, WebTileSlotKind.TEXT, "Header", "Header"),
            WebTileLayoutSlot(2, WebTileSlotKind.WRAPPED_TEXT, "Body (scrolling)", "Body lines can have text wrap."),
            WebTileLayoutSlot(3, WebTileSlotKind.TEXT, "Footer / Secondary", "Secondary line")
        )
    ),
    NO_SCROLLING_TEXT(
        manifestName = "MSBand_NoScrollingText",
        displayTitle = "Header, primary and secondary content",
        cargoRawRes = R.raw.msband_no_scrolling_text,
        envoyRawRes = R.raw.msband_no_scrolling_text_v2,
        slots = listOf(
            WebTileLayoutSlot(1, WebTileSlotKind.TEXT, "Header", "Header"),
            WebTileLayoutSlot(2, WebTileSlotKind.TEXT, "Primary content", "Body line 1"),
            WebTileLayoutSlot(3, WebTileSlotKind.TEXT, "Secondary content", "Secondary Content")
        )
    ),
    SINGLE_METRIC(
        manifestName = "MSBand_SingleMetric",
        displayTitle = "Header and metric",
        cargoRawRes = R.raw.msband_single_metric,
        envoyRawRes = R.raw.msband_single_metric_v2,
        slots = listOf(
            WebTileLayoutSlot(1, WebTileSlotKind.TEXT, "Header", "Header"),
            WebTileLayoutSlot(2, WebTileSlotKind.TEXT, "Metric", "0000")
        )
    ),
    METRICS_WITH_ICONS(
        manifestName = "MSBand_MetricsWithIcons",
        displayTitle = "Three lines with icons",
        cargoRawRes = R.raw.msband_metrics_with_icons,
        envoyRawRes = R.raw.msband_metrics_with_icons_v2,
        slots = listOf(
            WebTileLayoutSlot(11, WebTileSlotKind.ICON, "Icon 1", "Icon"),
            WebTileLayoutSlot(12, WebTileSlotKind.TEXT, "Caption 1", "Caption 1"),
            WebTileLayoutSlot(21, WebTileSlotKind.ICON, "Icon 2", "Icon"),
            WebTileLayoutSlot(22, WebTileSlotKind.TEXT, "Caption 2", "Caption 2"),
            WebTileLayoutSlot(31, WebTileSlotKind.ICON, "Icon 3", "Icon"),
            WebTileLayoutSlot(32, WebTileSlotKind.TEXT, "Caption 3", "Caption 3")
        )
    ),
    SINGLE_METRIC_WITH_ICON(
        manifestName = "MSBand_SingleMetricWithIcon",
        displayTitle = "Icon, header and metric",
        cargoRawRes = R.raw.msband_single_metric_with_icon,
        envoyRawRes = R.raw.msband_single_metric_with_icon_v2,
        slots = listOf(
            WebTileLayoutSlot(11, WebTileSlotKind.ICON, "Header Icon", "Icon"),
            WebTileLayoutSlot(12, WebTileSlotKind.TEXT, "Header", "Header"),
            WebTileLayoutSlot(21, WebTileSlotKind.TEXT, "Metric", "0000")
        )
    ),
    SINGLE_METRIC_WITH_SECONDARY(
        manifestName = "MSBand_SingleMetricWithSecondary",
        displayTitle = "Header, secondary, large icon and metric",
        cargoRawRes = R.raw.msband_single_metric_with_secondary,
        envoyRawRes = R.raw.msband_single_metric_with_secondary_v2,
        slots = listOf(
            WebTileLayoutSlot(11, WebTileSlotKind.TEXT, "Header", "Header"),
            WebTileLayoutSlot(13, WebTileSlotKind.TEXT, "Divider", "|", autoDivider = true),
            WebTileLayoutSlot(12, WebTileSlotKind.TEXT, "Secondary", "Secondary"),
            WebTileLayoutSlot(21, WebTileSlotKind.ICON, "Large Icon", "Icon"),
            WebTileLayoutSlot(22, WebTileSlotKind.TEXT, "Metric", "0000")
        )
    );

    @RawRes
    fun rawResFor(bandClass: BandClass): Int =
        if (bandClass == BandClass.CARGO) cargoRawRes else envoyRawRes

    fun slotForElementId(elementId: Int): WebTileLayoutSlot? =
        slots.firstOrNull { it.elementId == elementId }

    fun textSlots(includeAutoDivider: Boolean = false): List<WebTileLayoutSlot> =
        slots.filter {
            (it.kind == WebTileSlotKind.TEXT || it.kind == WebTileSlotKind.WRAPPED_TEXT) &&
                (includeAutoDivider || !it.autoDivider)
        }

    fun iconSlots(): List<WebTileLayoutSlot> =
        slots.filter { it.kind == WebTileSlotKind.ICON }

    companion object {
        const val MAX_LAYOUT_SLOTS_PER_TILE = 5

        fun fromManifestName(name: String?): WebTileLayout? {
            if (name.isNullOrBlank()) return null
            val trimmed = name.trim()
            return entries.firstOrNull { it.manifestName.equals(trimmed, ignoreCase = true) }
        }

        /**
         * Deduplicates layouts in declaration order and assigns Band firmware layout slots (0..4).
         * Throws IllegalArgumentException if more than 5 distinct layouts are requested.
         */
        fun assignLayoutSlots(layouts: List<WebTileLayout>): Map<WebTileLayout, Int> {
            val unique = layouts.distinct()
            require(unique.isNotEmpty()) { "At least one page layout is required" }
            require(unique.size <= MAX_LAYOUT_SLOTS_PER_TILE) {
                "Microsoft Band supports at most $MAX_LAYOUT_SLOTS_PER_TILE distinct layouts per tile (got ${unique.size})"
            }
            return unique.withIndex().associate { (index, layout) -> layout to index }
        }
    }
}
