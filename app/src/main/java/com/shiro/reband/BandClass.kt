package com.shiro.reband

/**
 * Microsoft Band Hardware Generations
 * ===================================
 * Corresponds to Microsoft.Band.Admin.BandClass from the official SDK/decompiled app:
 * - CARGO: Microsoft Band 1 (PcbId < 20, typically 9)
 * - ENVOY: Microsoft Band 2 (PcbId >= 20, typically 20..22)
 *
 * Device Specifications:
 * - Band 1 (Cargo): 310 x 102 display, 10 tiles max, 46px icons, binary notifications, 10 sensors (no barometer)
 * - Band 2 (Envoy): 310 x 128 curved display, 15 tiles max, 48px icons, protobuf notifications, 11 sensors (+ barometer)
 */
enum class BandClass(
    val code: Int,
    val displayName: String,
    val generationName: String,
    val meTileWidth: Int,
    val meTileHeight: Int,
    val maxTiles: Int,
    val tileIconPreferredSize: Int,
    val hasBarometer: Boolean
) {
    UNKNOWN(
        code = 0,
        displayName = "Microsoft Band",
        generationName = "Unknown Generation",
        meTileWidth = 310,
        meTileHeight = 128,
        maxTiles = 15,
        tileIconPreferredSize = 48,
        hasBarometer = false
    ),
    CARGO(
        code = 1,
        displayName = "Microsoft Band",
        generationName = "Band 1 (Cargo)",
        meTileWidth = 310,
        meTileHeight = 102,
        maxTiles = 10,
        tileIconPreferredSize = 46,
        hasBarometer = false
    ),
    ENVOY(
        code = 2,
        displayName = "Microsoft Band 2",
        generationName = "Band 2 (Envoy)",
        meTileWidth = 310,
        meTileHeight = 128,
        maxTiles = 15,
        tileIconPreferredSize = 48,
        hasBarometer = true
    );

    val meTileByteCount: Int
        get() = meTileWidth * meTileHeight * 2 // 16-bit BGR565

    companion object {
        const val CARGO_PCB_ID = 9
        const val ENVOY_MINIMUM_PCB_ID = 20

        fun fromPcbId(pcbId: Int?): BandClass {
            if (pcbId == null) return UNKNOWN
            return when {
                pcbId in 1 until ENVOY_MINIMUM_PCB_ID -> CARGO
                pcbId >= ENVOY_MINIMUM_PCB_ID -> ENVOY
                else -> UNKNOWN
            }
        }

        fun fromCode(code: Int): BandClass {
            return entries.firstOrNull { it.code == code } ?: UNKNOWN
        }
    }
}
