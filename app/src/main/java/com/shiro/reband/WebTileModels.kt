package com.shiro.reband

import java.io.File
import java.util.UUID

enum class WebTileResourceStyle(val wireValue: String) {
    SIMPLE("Simple"),
    FEED("Feed");

    companion object {
        fun fromWireValue(raw: String?): WebTileResourceStyle =
            entries.firstOrNull { it.wireValue.equals(raw?.trim(), ignoreCase = true) } ?: SIMPLE
    }
}

data class WebTileResource(
    val url: String,
    val style: WebTileResourceStyle = WebTileResourceStyle.SIMPLE,
    val content: Map<String, String> = emptyMap()
)

data class WebTileTextBinding(
    val elementId: Int,
    val value: String
)

data class WebTileIconCondition(
    val condition: String,
    val icon: String
)

data class WebTileIconBinding(
    val elementId: Int,
    val conditions: List<WebTileIconCondition>
)

data class WebTilePage(
    val layout: String,
    val condition: String = "true",
    val textBindings: List<WebTileTextBinding> = emptyList(),
    val iconBindings: List<WebTileIconBinding> = emptyList()
)

data class WebTileNotificationRule(
    val condition: String = "true",
    val title: String,
    val body: String
)

data class WebTileTheme(
    val base: String,
    val highlight: String,
    val lowlight: String,
    val secondary: String,
    val highContrast: String,
    val muted: String
) {
    fun toBandThemeColors(): ThemeColors = ThemeColors(
        base = parseHexRgb(base, 0x7842CF),
        highlight = parseHexRgb(highlight, 0xA869F9),
        lowlight = parseHexRgb(lowlight, 0x6638B0),
        secondaryText = parseHexRgb(secondary, 0x904BF2),
        highContrast = parseHexRgb(highContrast, 0x8A5FCE),
        muted = parseHexRgb(muted, 0x4B2984)
    )

    companion object {
        fun parseHexRgb(hex: String?, fallback: Int): Int {
            val cleaned = hex?.trim()?.removePrefix("#")?.removePrefix("0x")?.removePrefix("0X")
                ?: return fallback
            if (cleaned.length == 6) {
                return cleaned.toIntOrNull(16) ?: fallback
            }
            if (cleaned.length == 8) {
                return cleaned.substring(2).toIntOrNull(16) ?: fallback
            }
            return fallback
        }

        /** 9 official-style Metro color palettes matching Microsoft's Web Tile Builder Step 4. */
        val PRESET_PALETTES: List<Pair<String, WebTileTheme>> = listOf(
            "Crimson" to WebTileTheme("#E51400", "#FF4A38", "#B31000", "#D67A72", "#F22B18", "#7A0B00"),
            "Orange" to WebTileTheme("#FA6800", "#FF9347", "#C45200", "#E09C6C", "#FF7B1F", "#873800"),
            "Amber" to WebTileTheme("#F0A30A", "#FFC44D", "#BD8008", "#D9B873", "#FFB21A", "#825805"),
            "Lime" to WebTileTheme("#82B300", "#A6DB1A", "#648A00", "#A8BF6B", "#94CC00", "#455E00"),
            "Emerald" to WebTileTheme("#008A00", "#2EB82E", "#006600", "#6BB36B", "#00A300", "#004700"),
            "Cobalt" to WebTileTheme("#0050EF", "#4D88FF", "#003CB3", "#7399E6", "#1A66FF", "#00297A"),
            "Cyan" to WebTileTheme("#1BA1E2", "#5CC2F2", "#147BAE", "#7ABCE0", "#2EB2F2", "#0E5578"),
            "Violet" to WebTileTheme("#7842CF", "#A869F9", "#6638B0", "#904BF2", "#8A5FCE", "#4B2984"),
            "Magenta" to WebTileTheme("#D80073", "#FF4DA6", "#A60058", "#DB70A6", "#F01488", "#73003D")
        )
    }
}

data class WebTileManifest(
    val manifestVersion: Int = 1,
    val name: String,
    val description: String = "",
    val version: Int = 1,
    val versionString: String = "1.0",
    val author: String = "",
    val organization: String = "",
    val contactEmail: String = "",
    val tileIcon: Map<String, String> = mapOf("46" to "icons/tileIcon.png"),
    val badgeIcon: Map<String, String> = emptyMap(),
    val icons: Map<String, String> = emptyMap(),
    val tileTheme: WebTileTheme? = null,
    val refreshIntervalMinutes: Int = DEFAULT_REFRESH_MINUTES,
    val resources: List<WebTileResource> = emptyList(),
    val pages: List<WebTilePage> = emptyList(),
    val notifications: List<WebTileNotificationRule> = emptyList()
) {
    fun primaryTileIconPath(): String? =
        tileIcon["48"] ?: tileIcon["46"] ?: tileIcon.values.firstOrNull()

    fun primaryBadgeIconPath(): String? =
        badgeIcon["24"] ?: badgeIcon.values.firstOrNull()

    fun clampedRefreshMinutes(): Int =
        refreshIntervalMinutes.coerceIn(MIN_REFRESH_MINUTES, MAX_REFRESH_MINUTES)

    fun resolvedLayouts(): List<WebTileLayout> =
        pages.mapNotNull { WebTileLayout.fromManifestName(it.layout) }

    companion object {
        const val MIN_REFRESH_MINUTES = 15
        const val DEFAULT_REFRESH_MINUTES = 30
        const val MAX_REFRESH_MINUTES = 1440
        const val MAX_PAGES = 8
        const val MAX_PAGE_ICONS = 8
    }
}

data class WebTileResourceAuth(
    val basicUser: String = "",
    val basicPassword: String = "",
    val customHeaders: Map<String, String> = emptyMap()
) {
    fun isEmpty(): Boolean =
        basicUser.isBlank() && basicPassword.isBlank() && customHeaders.isEmpty()
}

data class WebTileMeta(
    val tileId: UUID,
    val enabled: Boolean = true,
    val resourceAuth: Map<Int, WebTileResourceAuth> = emptyMap(),
    val lastSyncMillis: Long = 0L,
    val lastSyncSuccess: Boolean = false,
    val lastError: String? = null,
    val lastContentHash: String? = null,
    val lastPageCount: Int = 0,
    val notificationsBaselineSeeded: Boolean = false,
    val lastNotifiedFingerprints: List<String> = emptyList()
)

data class WebTileRecord(
    val manifest: WebTileManifest,
    val meta: WebTileMeta,
    val directory: File
)

data class WebTileSummary(
    val tileId: UUID,
    val name: String,
    val description: String,
    val layoutSummary: String,
    val resourceCount: Int,
    val pageTemplateCount: Int,
    val refreshIntervalMinutes: Int,
    val enabled: Boolean,
    val installedOnCurrentBand: Boolean,
    val lastSyncMillis: Long,
    val lastSyncSuccess: Boolean,
    val lastError: String?,
    val lastPageCount: Int,
    val accentColorRgb: Int?
)

data class WebTileImportResult(
    val manifest: WebTileManifest,
    val extractedFiles: Map<String, ByteArray>,
    val warnings: List<String>
)
