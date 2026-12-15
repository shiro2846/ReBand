package com.shiro.reband

import com.shiro.reband.BandMeTileCustom.MeTileCustomConfig

/** One instance per Bluetooth client. All operations run on its serial command executor. */
internal class MeTileSync {
    sealed interface Request {
        data object Reconnect : Request
        data object Preview : Request
        data object Sync : Request
        data class Apply(val config: MeTileCustomConfig) : Request
    }

    private var checkedAttempt: Long? = null

    // Limit background commands to the known custom firmware family.
    fun canRestore(band: BandClass, firmware: String): Boolean {
        val version = BandMeTileCustom.parseVersionQuad(firmware) ?: return false
        return band == BandClass.ENVOY && version[0] == 2 && version[1] == 0 &&
            version[2] == 5202 && version[3] >= 2
    }

    private fun compatible(config: MeTileCustomConfig, firmware: String): Boolean {
        if (config.customFont && config.fontSlot !in setOf(3, 4, 6)) return false
        if ((config.splitMetric || config.hideMetric) && !BandMeTileCustom.supportsSplitMetric(firmware)) return false
        val vertical = (config.customPos && config.posY != 0) || (config.splitMetric && config.metricY != 0)
        if (vertical && !BandMeTileCustom.supportsMetricTranslation(firmware)) return false
        return BandMeTileCustom.unpackConfig(config.toPayloadBytes()) == config
    }

    /** A failed read must throw, never masquerade as a stock layout. */
    fun exchange(
        request: Request,
        attempt: Long,
        band: BandClass,
        firmware: String,
        cache: MeTileCache,
        read: () -> MeTileCustomConfig,
        write: (MeTileCustomConfig) -> Unit
    ): MeTileCustomConfig? {
        val first = checkedAttempt != attempt
        val supported = canRestore(band, firmware)
        if (request == Request.Reconnect && (!first || !supported)) return null
        checkedAttempt = attempt

        fun applyAndVerify(config: MeTileCustomConfig): MeTileCustomConfig {
            write(config)
            // An acknowledged Reset must not be undone if the link drops before readback.
            if (!config.active) cache.writeApplied(config)
            val verified = read()
            check(verified == config) { "Me Tile readback differs from the requested layout" }
            return verified
        }

        if (request is Request.Apply) {
            val verified = applyAndVerify(request.config)
            if (verified.active) cache.writeApplied(verified)
            return verified
        }

        // Appearance can open before the service finishes its post-connect inventory.
        // Whichever reads first performs the check, including when no activity is bound.
        val current = read()
        val saved = cache.readApplied()
        if (request == Request.Sync || current.active) {
            // An already active layout also seeds upgrades without trusting old preview files.
            if (current != saved) cache.writeApplied(current)
            return current
        }
        if (!first || !supported || saved == null || !compatible(saved, firmware)) return current
        return applyAndVerify(saved)
    }
}
