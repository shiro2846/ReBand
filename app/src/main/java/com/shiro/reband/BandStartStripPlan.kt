package com.shiro.reband

import java.util.UUID

/**
 * Microsoft Health's administrative strip reconciliation. Firmware defaults select the
 * registration command; the public SDK's KnownTiles restriction does not apply here.
 * Source: DeviceServiceProvider.setStartStripHelperInsideSync in the original Android app.
 */
data class BandStartStripPlan(
    val removeIds: List<UUID>,
    val registerDefaultIds: List<UUID>,
    val registerCustomIds: List<UUID>,
    val updateCustomIds: List<UUID>
) {
    companion object {
        fun create(installedIds: List<UUID>, targetIds: List<UUID>, defaultIds: Set<UUID>): BandStartStripPlan {
            val installed = installedIds.toSet()
            val target = targetIds.toSet()
            return BandStartStripPlan(
                removeIds = installedIds.filter { it !in target }.distinct(),
                registerDefaultIds = targetIds.filter { it !in installed && it in defaultIds },
                registerCustomIds = targetIds.filter { it !in installed && it !in defaultIds },
                updateCustomIds = targetIds.filter { it in installed && it !in defaultIds }
            )
        }
    }
}
