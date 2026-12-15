package com.shiro.reband

import java.util.UUID

/**
 * High-level model for a tile or app in the Band 2 inventory.
 */
data class BandTileItem(
    val deviceAddress: String,
    val tileId: UUID,
    val name: String,
    val orderIndex: Int,
    val isEnabled: Boolean,
    val isBuiltIn: Boolean,
    val themeColor: Int = 0,
    val settingsMask: Int = 0x0003,
    val rawDescriptor: ByteArray? = null,
    val rawIcons: ByteArray? = null
) {
    val isStarbucks: Boolean
        get() = tileId == BandTileInstaller.STARBUCKS_TILE_ID || name.equals("Starbucks", ignoreCase = true)

    val builtInType: BuiltInTile?
        get() = BuiltInTile.fromUuid(tileId)

    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is BandTileItem) return false
        return deviceAddress == other.deviceAddress &&
                tileId == other.tileId &&
                orderIndex == other.orderIndex &&
                isEnabled == other.isEnabled &&
                isBuiltIn == other.isBuiltIn &&
                name == other.name &&
                themeColor == other.themeColor &&
                settingsMask == other.settingsMask &&
                byteArrayContentEquals(rawDescriptor, other.rawDescriptor) &&
                byteArrayContentEquals(rawIcons, other.rawIcons)
    }

    override fun hashCode(): Int {
        var result = deviceAddress.hashCode()
        result = 31 * result + tileId.hashCode()
        result = 31 * result + name.hashCode()
        result = 31 * result + orderIndex
        result = 31 * result + isEnabled.hashCode()
        result = 31 * result + isBuiltIn.hashCode()
        result = 31 * result + themeColor
        result = 31 * result + settingsMask
        result = 31 * result + (rawDescriptor?.contentHashCode() ?: 0)
        result = 31 * result + (rawIcons?.contentHashCode() ?: 0)
        return result
    }

    private fun byteArrayContentEquals(left: ByteArray?, right: ByteArray?): Boolean = when {
        left === right -> true
        left == null || right == null -> false
        else -> left.contentEquals(right)
    }
}

/**
 * Manages the Band 2 home carousel tile strip inventory, layout ordering,
 * capacity checks, and firmware descriptor synchronization.
 */
object BandTileStripManager {

    const val DEFAULT_MAX_ACTIVE_TILES = 13
    const val DEFAULT_MAX_ALLOCATED_TILES = 20

    /**
     * UUIDs that Microsoft.Band.BandClient.KnownTiles treats as firmware-native Band tiles.
     * This is the exact 22-ID set from the decompiled SDK.
     */
    val KNOWN_NATIVE_TILE_IDS: Set<UUID> = BuiltInTile.entries
        .filter { it.isKnownNativeTile }
        .map { it.uuid }
        .toSet()

    /**
     * Legacy name retained for callers that used the old constant. It now means the complete
     * KnownTiles set from the Microsoft SDK, not an invented subset of "ROM" tiles.
     */
    val CORE_ROM_TILE_IDS: Set<UUID> = KNOWN_NATIVE_TILE_IDS

    /** Backward-compatible alias for the complete Microsoft KnownTiles set. */
    val CORE_NATIVE_TILE_IDS: Set<UUID> = KNOWN_NATIVE_TILE_IDS

    fun isKnownNativeTile(tileId: UUID): Boolean = tileId in KNOWN_NATIVE_TILE_IDS

    /**
     * Stock tiles managed by the Microsoft Health app.
     * All 24 built-in tiles (including Golf and Hike on Band 2) are native firmware stock tiles.
     */
    val MANAGED_STOCK_TILE_IDS: Set<UUID> = BuiltInTile.entries
        .map { it.uuid }
        .toSet()

    fun isManagedStockTile(tileId: UUID): Boolean = tileId in MANAGED_STOCK_TILE_IDS

    /**
     * UI fallback: non-catalog tiles need saved icon data before they can be enabled.
     * This is not the administrative registration/removal policy. Strip sync must use
     * the device's installed/default inventories (see BandStartStripPlan), even for stock tiles.
     */
    fun requiresDynamicAppRegistration(tileId: UUID): Boolean = !isManagedStockTile(tileId)

    /**
     * Standard factory default stock tile arrangement.
     */
    val DEFAULT_STOCK_ORDER: List<BuiltInTile> = listOf(
        BuiltInTile.Messages,
        BuiltInTile.Mail,
        BuiltInTile.Calls,
        BuiltInTile.Calendar,
        BuiltInTile.Run,
        BuiltInTile.Bike,
        BuiltInTile.GuidedWorkout,
        BuiltInTile.Workouts,
        BuiltInTile.Sleep,
        BuiltInTile.Alarm,
        BuiltInTile.Weather,
        // Non-default/optional tiles still belong in the inventory so they can be enabled.
        BuiltInTile.Finance,
        BuiltInTile.Golf,
        BuiltInTile.Cortana,
        BuiltInTile.Hike,
        BuiltInTile.Exercise,
        BuiltInTile.UV,
        BuiltInTile.Feed,
        BuiltInTile.Facebook,
        BuiltInTile.FacebookMessenger,
        BuiltInTile.Twitter,
        BuiltInTile.Starbucks,
        BuiltInTile.Lync,
        BuiltInTile.Whatsapp
    )

    /**
     * Resolves tile display name, handling the BandUnlocker-documented firmware anomaly
     * where stock tiles report literal "(DEFAULT NAME)" instead of a localized string.
     */
    fun resolveTileName(name: String, tileId: UUID): String {
        return if (name.isNotBlank() && !name.equals("(DEFAULT NAME)", ignoreCase = true)) {
            name
        } else {
            BuiltInTile.fromUuid(tileId)?.displayName ?: "Custom Tile"
        }
    }

    /**
     * Returns true if the tile is supported on the target Band hardware generation.
     * Band 1 (Cargo) lacks firmware support for dynamic Golf and Hike apps.
     */
    fun isSupportedOnBandClass(tileId: UUID, bandClass: BandClass): Boolean {
        if (bandClass == BandClass.CARGO) {
            if (tileId == BuiltInTile.Golf.uuid || tileId == BuiltInTile.Hike.uuid) {
                return false
            }
        }
        return true
    }

    /**
     * Filters a list of tiles to only those supported on the given Band hardware generation.
     */
    fun filterForBandClass(tiles: List<BandTileItem>, bandClass: BandClass): List<BandTileItem> {
        return tiles.filter { isSupportedOnBandClass(it.tileId, bandClass) }
    }

    fun entityToItem(entity: BandTileEntity, bandClass: BandClass = BandClass.ENVOY): BandTileItem {
        val uuid = try { UUID.fromString(entity.tileUuid) } catch (_: Exception) { UUID.randomUUID() }
        val resolvedName = resolveTileName(entity.name, uuid)
        val rawDescriptor = entity.rawDescriptor?.takeIf { it.size == BandTileInstaller.TILE_DATA_SIZE }
        val rawIcons = entity.rawIcons ?: BandTileInstaller.getStockTileIconRle(uuid, targetSize = bandClass.tileIconPreferredSize)
        return BandTileItem(
            deviceAddress = entity.deviceAddress,
            tileId = uuid,
            name = resolvedName,
            orderIndex = entity.orderIndex,
            isEnabled = entity.isEnabled,
            isBuiltIn = isManagedStockTile(uuid),
            themeColor = entity.themeColor,
            settingsMask = entity.settingsMask,
            rawDescriptor = rawDescriptor,
            rawIcons = rawIcons
        )
    }

    fun itemToEntity(item: BandTileItem, recordType: String = BandTileEntity.RECORD_TYPE_DESIRED): BandTileEntity {
        return BandTileEntity(
            deviceAddress = item.deviceAddress,
            tileUuid = item.tileId.toString(),
            name = item.name,
            orderIndex = item.orderIndex,
            isEnabled = item.isEnabled,
            isBuiltIn = item.isBuiltIn,
            themeColor = item.themeColor,
            settingsMask = item.settingsMask,
            rawDescriptor = item.rawDescriptor,
            rawIcons = item.rawIcons,
            recordType = recordType,
            updatedAt = System.currentTimeMillis()
        )
    }

    /**
     * Merges live tiles read from the Band (via InstalledAppList_GetNoImages)
     * with existing database entries and known stock tiles for the given device.
     */
    fun mergeBandTilesWithDb(
        deviceAddress: String,
        bandTiles: List<BandTileInstaller.ParsedTileInfo>,
        existingDbTiles: List<BandTileEntity>,
        defaultBandTiles: List<BandTileInstaller.ParsedTileInfo> = emptyList(),
        bandClass: BandClass = BandClass.ENVOY
    ): List<BandTileItem> {
        val existingByUuid = existingDbTiles
            .filter { !it.tileUuid.startsWith("deadbea7", ignoreCase = true) && !it.name.equals("Bad Data.", ignoreCase = true) }
            .associateBy { it.tileUuid.lowercase() }
        val result = mutableListOf<BandTileItem>()
        val seenUuids = mutableSetOf<String>()

        // 1. InstalledAppList_GetNoImages is the descriptor inventory used by the
        // official SDK. Use StartStripOrder when present rather than the response-array
        // position; the firmware owns the order field.
        val orderedBandTiles = bandTiles
            .filter { it.tileId != UUID(0L, 0L) && !it.tileId.toString().startsWith("deadbea7", ignoreCase = true) && !it.name.equals("Bad Data.", ignoreCase = true) }
            .sortedWith(compareBy<BandTileInstaller.ParsedTileInfo> { it.order }.thenBy { it.tileId.toString() })
        for ((idx, tileInfo) in orderedBandTiles.withIndex()) {
            val uuidStr = tileInfo.tileId.toString().lowercase()
            if (!seenUuids.add(uuidStr)) continue // Never add duplicates!

            val name = resolveTileName(tileInfo.name, tileInfo.tileId)
            val rawDescriptor = tileInfo.rawDescriptor?.takeIf { it.size == BandTileInstaller.TILE_DATA_SIZE }
            val existing = existingDbTiles.firstOrNull { it.tileUuid.equals(uuidStr, ignoreCase = true) }
            val rawIcons = tileInfo.rawIcons ?: existing?.rawIcons ?: BandTileInstaller.getStockTileIconRle(tileInfo.tileId, targetSize = bandClass.tileIconPreferredSize)

            result.add(
                BandTileItem(
                    deviceAddress = deviceAddress,
                    tileId = tileInfo.tileId,
                    name = name,
                    orderIndex = idx,
                    isEnabled = true,
                    isBuiltIn = isManagedStockTile(tileInfo.tileId),
                    themeColor = tileInfo.themeColor,
                    settingsMask = tileInfo.settingsMask,
                    rawDescriptor = rawDescriptor,
                    rawIcons = rawIcons
                )
            )
        }

        // 2. Any custom tiles previously installed for this device in the DB that are not currently on strip
        for (dbTile in existingDbTiles) {
            val uuidStr = dbTile.tileUuid.lowercase()
            if (uuidStr.startsWith("deadbea7") || dbTile.name.equals("Bad Data.", ignoreCase = true)) continue
            if (!seenUuids.contains(uuidStr) && !dbTile.isBuiltIn) {
                seenUuids.add(uuidStr)
                result.add(
                    entityToItem(dbTile, bandClass).copy(
                        isEnabled = false,
                        orderIndex = 999
                    )
                )
            }
        }

        // 3. Add all known stock BuiltInTiles supported by this generation that are not on the active strip as available/disabled
        val supportedStock = DEFAULT_STOCK_ORDER.filter { isSupportedOnBandClass(it.uuid, bandClass) }
        for (stock in supportedStock) {
            val uuidStr = stock.uuid.toString().lowercase()
            if (!seenUuids.contains(uuidStr)) {
                seenUuids.add(uuidStr)
                val existing = existingByUuid[uuidStr]
                val defaultDescriptor = defaultBandTiles.firstOrNull { it.tileId == stock.uuid }
                val themeColor = existing?.themeColor ?: defaultDescriptor?.themeColor ?: 0
                val validRaw = existing?.rawDescriptor?.takeIf { it.size == BandTileInstaller.TILE_DATA_SIZE }
                    ?: defaultDescriptor?.rawDescriptor?.takeIf { it.size == BandTileInstaller.TILE_DATA_SIZE }
                    // Firmware default-list responses can omit optional stock tiles. Their IDs,
                    // names, owner rules, and settings are known from the stock catalog, so keep
                    // a usable descriptor instead of leaving refresh unable to enable the tile.
                    ?: BandTileInstaller.buildStockTileDescriptor(stock, themeColor = themeColor)
                val icons = existing?.rawIcons ?: BandTileInstaller.getStockTileIconRle(stock.uuid, targetSize = bandClass.tileIconPreferredSize)
                val resolvedName = resolveTileName(
                    existing?.name?.takeIf { it.isNotBlank() }
                        ?: defaultDescriptor?.name?.takeIf { it.isNotBlank() }
                        ?: stock.displayName,
                    stock.uuid
                )
                result.add(
                    BandTileItem(
                        deviceAddress = deviceAddress,
                        tileId = stock.uuid,
                        name = resolvedName,
                        orderIndex = 999,
                        isEnabled = false,
                        isBuiltIn = isManagedStockTile(stock.uuid),
                        themeColor = themeColor,
                        settingsMask = existing?.settingsMask ?: defaultDescriptor?.settingsMask
                            ?: BandTileInstaller.parseTileDescriptor(validRaw)?.settingsMask ?: 0x0003,
                        rawDescriptor = validRaw,
                        rawIcons = icons
                    )
                )
            }
        }

        // Add app-provided virtual tiles (Music Controls, Loyalty Cards) as inactive
        val musicUuidStr = BandTileInstaller.MUSIC_TILE_ID.toString().lowercase()
        if (seenUuids.add(musicUuidStr)) {
            result.add(createMusicTileItem(deviceAddress, bandClass))
        }
        val loyaltyUuidStr = BandTileInstaller.LOYALTY_CARDS_TILE_ID.toString().lowercase()
        if (seenUuids.add(loyaltyUuidStr)) {
            result.add(createLoyaltyCardsTileItem(deviceAddress, bandClass))
        }

        return result
    }

    /**
     * Creates an inactive BandTileItem for the built-in Music Controller tile.
     */
    fun createMusicTileItem(deviceAddress: String, bandClass: BandClass): BandTileItem {
        val musicRaw = BandTileInstaller.buildTileData(
            tileId = BandTileInstaller.MUSIC_TILE_ID,
            name = "Music",
            order = 999,
            themeColor = 0,
            settingsMask = BandTileInstaller.TileSettings.ENABLE_NOTIFICATION or
                    BandTileInstaller.TileSettings.ENABLE_BADGING or
                    BandTileInstaller.TileSettings.SCREEN_TIMEOUT_30_SECONDS,
            ownerId = BandAppId.APP_ID
        )
        val musicIcons = BandTileInstaller.getStockTileIconRle(BandTileInstaller.MUSIC_TILE_ID, targetSize = bandClass.tileIconPreferredSize)
        return BandTileItem(
            deviceAddress = deviceAddress,
            tileId = BandTileInstaller.MUSIC_TILE_ID,
            name = "Music",
            orderIndex = 999,
            isEnabled = false,
            isBuiltIn = false,
            themeColor = 0,
            settingsMask = BandTileInstaller.TileSettings.ENABLE_NOTIFICATION or
                    BandTileInstaller.TileSettings.ENABLE_BADGING or
                    BandTileInstaller.TileSettings.SCREEN_TIMEOUT_30_SECONDS,
            rawDescriptor = musicRaw,
            rawIcons = musicIcons
        )
    }

    /**
     * Creates an inactive BandTileItem for the dedicated ReBand Loyalty Cards tile (separate from Starbucks).
     */
    fun createLoyaltyCardsTileItem(deviceAddress: String, bandClass: BandClass): BandTileItem {
        val loyaltyRaw = BandTileInstaller.buildTileData(
            tileId = BandTileInstaller.LOYALTY_CARDS_TILE_ID,
            name = "Loyalty Cards",
            order = 998,
            themeColor = 0,
            settingsMask = BandTileInstaller.TileSettings.SCREEN_TIMEOUT_30_SECONDS,
            ownerId = BandAppId.APP_ID
        )
        val loyaltyIcons = BandTileInstaller.getStockTileIconRle(
            BandTileInstaller.LOYALTY_CARDS_TILE_ID,
            targetSize = bandClass.tileIconPreferredSize
        )
        return BandTileItem(
            deviceAddress = deviceAddress,
            tileId = BandTileInstaller.LOYALTY_CARDS_TILE_ID,
            name = "Loyalty Cards",
            orderIndex = 998,
            isEnabled = false,
            isBuiltIn = false,
            themeColor = 0,
            settingsMask = BandTileInstaller.TileSettings.SCREEN_TIMEOUT_30_SECONDS,
            rawDescriptor = loyaltyRaw,
            rawIcons = loyaltyIcons
        )
    }

    /**
     * Builds a default set of tiles for a device.
     * When [firmwareDefaults] are supplied (from InstalledAppList_GetDefaultsNoImages),
     * factory default tiles, order, and flags are derived directly from the Band firmware
     * rather than handwritten heuristics.
     */
    fun createDefaultInventory(
        deviceAddress: String,
        firmwareDefaults: List<BandTileInstaller.ParsedTileInfo> = emptyList(),
        bandClass: BandClass = BandClass.ENVOY
    ): List<BandTileItem> {
        val result = mutableListOf<BandTileItem>()
        val seenUuids = mutableSetOf<String>()

        if (firmwareDefaults.isNotEmpty()) {
            val orderedDefaults = firmwareDefaults
                .filter { it.tileId != UUID(0L, 0L) && !it.tileId.toString().startsWith("deadbea7", ignoreCase = true) }
                .sortedWith(compareBy<BandTileInstaller.ParsedTileInfo> { it.order }.thenBy { it.tileId.toString() })

            var activeCount = 0
            val maxActive = if (bandClass == BandClass.CARGO) BandClass.CARGO.maxTiles else DEFAULT_MAX_ACTIVE_TILES
            for (tileInfo in orderedDefaults) {
                val uuidStr = tileInfo.tileId.toString().lowercase()
                if (!seenUuids.add(uuidStr)) continue
                val builtIn = BuiltInTile.fromUuid(tileInfo.tileId)
                val isDeprecatedDefault = tileInfo.tileId == BuiltInTile.UV.uuid || tileInfo.tileId == BuiltInTile.Exercise.uuid
                val isUnsupported = !isSupportedOnBandClass(tileInfo.tileId, bandClass)
                val shouldEnable = !isDeprecatedDefault && !isUnsupported && activeCount < maxActive
                val orderIdx = if (shouldEnable) activeCount++ else 999
                val name = resolveTileName(tileInfo.name, tileInfo.tileId)
                val rawDescriptor = tileInfo.rawDescriptor?.takeIf { it.size == BandTileInstaller.TILE_DATA_SIZE }
                    ?: builtIn?.let {
                        BandTileInstaller.buildStockTileDescriptor(it, order = orderIdx, themeColor = tileInfo.themeColor)
                    }
                val rawIcons = tileInfo.rawIcons ?: BandTileInstaller.getStockTileIconRle(tileInfo.tileId, targetSize = bandClass.tileIconPreferredSize)
                result.add(
                    BandTileItem(
                        deviceAddress = deviceAddress,
                        tileId = tileInfo.tileId,
                        name = name,
                        orderIndex = orderIdx,
                        isEnabled = shouldEnable,
                        isBuiltIn = isManagedStockTile(tileInfo.tileId),
                        themeColor = tileInfo.themeColor,
                        settingsMask = tileInfo.settingsMask,
                        rawDescriptor = rawDescriptor,
                        rawIcons = rawIcons
                    )
                )
            }
        } else {
            // Initial offline fallback before Band default inventory has been read
            val supportedOrder = DEFAULT_STOCK_ORDER.filter { isSupportedOnBandClass(it.uuid, bandClass) }
            val defaultActiveCount = if (bandClass == BandClass.CARGO) BandClass.CARGO.maxTiles else 11
            val defaultActive = supportedOrder.take(defaultActiveCount)
            for ((idx, stock) in defaultActive.withIndex()) {
                val uuidStr = stock.uuid.toString().lowercase()
                seenUuids.add(uuidStr)
                val icons = BandTileInstaller.getStockTileIconRle(stock.uuid, targetSize = bandClass.tileIconPreferredSize)
                result.add(
                    BandTileItem(
                        deviceAddress = deviceAddress,
                        tileId = stock.uuid,
                        name = stock.displayName,
                        orderIndex = idx,
                        isEnabled = true,
                        isBuiltIn = isManagedStockTile(stock.uuid),
                        rawDescriptor = BandTileInstaller.buildStockTileDescriptor(stock, order = idx),
                        rawIcons = icons
                    )
                )
            }
        }

        // Add remaining known stock tiles as inactive (orderIndex 999)
        val remainingStock = DEFAULT_STOCK_ORDER.filter { isSupportedOnBandClass(it.uuid, bandClass) }
        for (stock in remainingStock) {
            val uuidStr = stock.uuid.toString().lowercase()
            if (seenUuids.add(uuidStr)) {
                val icons = BandTileInstaller.getStockTileIconRle(stock.uuid, targetSize = bandClass.tileIconPreferredSize)
                result.add(
                    BandTileItem(
                        deviceAddress = deviceAddress,
                        tileId = stock.uuid,
                        name = stock.displayName,
                        orderIndex = 999,
                        isEnabled = false,
                        isBuiltIn = isManagedStockTile(stock.uuid),
                        rawDescriptor = BandTileInstaller.buildStockTileDescriptor(stock, order = 999),
                        rawIcons = icons
                    )
                )
            }
        }

        // Add app-provided virtual tiles (Music Controls, Loyalty Cards) as inactive
        val musicUuidStr = BandTileInstaller.MUSIC_TILE_ID.toString().lowercase()
        if (seenUuids.add(musicUuidStr)) {
            result.add(createMusicTileItem(deviceAddress, bandClass))
        }
        val loyaltyUuidStr = BandTileInstaller.LOYALTY_CARDS_TILE_ID.toString().lowercase()
        if (seenUuids.add(loyaltyUuidStr)) {
            result.add(createLoyaltyCardsTileItem(deviceAddress, bandClass))
        }

        return result
    }

    /**
     * Toggles a tile between enabled (active on strip) and disabled (inventory only).
     * Enforces the max active tile capacity (10 on Band 1 / Cargo, up to 15 on Band 2 / Envoy).
     */
    fun toggleTileState(
        currentTiles: List<BandTileItem>,
        tileId: UUID,
        maxActive: Int = DEFAULT_MAX_ACTIVE_TILES,
        bandClass: BandClass? = null
    ): Pair<List<BandTileItem>, String?> {
        val target = currentTiles.find { it.tileId == tileId }
            ?: return currentTiles to "Tile not found in strip inventory"

        if (bandClass != null && !isSupportedOnBandClass(tileId, bandClass)) {
            return currentTiles to "${target.name} is not supported on ${bandClass.generationName}."
        }

        val activeTiles = currentTiles.filter { it.isEnabled }.sortedBy { it.orderIndex }.toMutableList()
        val inactiveTiles = currentTiles.filter { !it.isEnabled }.toMutableList()

        if (target.isEnabled) {
            // Turning OFF
            activeTiles.removeAll { it.tileId == tileId }
            val updatedInactive = target.copy(isEnabled = false, orderIndex = 999)
            inactiveTiles.add(updatedInactive)

            // Recompact active order indexes (0, 1, 2...)
            val reindexedActive = activeTiles.mapIndexed { idx, item -> item.copy(orderIndex = idx) }
            return (reindexedActive + inactiveTiles) to null
        } else {
            // Turning ON
            val effectiveMax = if (bandClass != null) {
                if (maxActive in 1..bandClass.maxTiles) maxActive else bandClass.maxTiles
            } else {
                maxActive
            }

            if (activeTiles.size >= effectiveMax) {
                val generationSuffix = if (bandClass != null) " on ${bandClass.generationName}" else ""
                return currentTiles to "Strip capacity reached ($effectiveMax tiles max$generationSuffix). Please disable an active tile first."
            }

            val descriptor = target.rawDescriptor?.takeIf { it.size == BandTileInstaller.TILE_DATA_SIZE }
                ?: target.builtInType?.let {
                    BandTileInstaller.buildStockTileDescriptor(it, order = activeTiles.size, themeColor = target.themeColor)
                }

            // Prefer Band-supplied TileData. Known stock tiles receive a catalog fallback
            // during inventory merge or activation; unknown/custom tiles still require an actual descriptor.
            if (descriptor == null) {
                return currentTiles to
                    "${target.name} has no usable tile descriptor. Refresh the tile inventory before enabling it."
            }

            val preferredIconSize = bandClass?.tileIconPreferredSize ?: BandTileInstaller.TILE_ICON_SIZE_BAND2
            val icons = target.rawIcons ?: BandTileInstaller.getStockTileIconRle(target.tileId, targetSize = preferredIconSize)
            if (requiresDynamicAppRegistration(tileId) && (icons == null || icons.isEmpty())) {
                return currentTiles to
                    "${target.name} has no icon data to register. Refresh the tile inventory before enabling it."
            }

            inactiveTiles.removeAll { it.tileId == tileId }
            val newActiveItem = target.copy(
                isEnabled = true,
                orderIndex = activeTiles.size,
                rawDescriptor = descriptor,
                rawIcons = icons
            )
            activeTiles.add(newActiveItem)
            return (activeTiles + inactiveTiles) to null
        }
    }

    /**
     * Moves an active tile up (towards index 0) or down in the carousel strip order.
     */
    fun moveTile(
        currentTiles: List<BandTileItem>,
        tileId: UUID,
        moveUp: Boolean
    ): List<BandTileItem> {
        val activeTiles = currentTiles.filter { it.isEnabled }.sortedBy { it.orderIndex }.toMutableList()
        val inactiveTiles = currentTiles.filter { !it.isEnabled }

        val currentIndex = activeTiles.indexOfFirst { it.tileId == tileId }
        if (currentIndex < 0) return currentTiles

        val targetIndex = if (moveUp) currentIndex - 1 else currentIndex + 1
        if (targetIndex < 0 || targetIndex >= activeTiles.size) return currentTiles

        val item = activeTiles.removeAt(currentIndex)
        activeTiles.add(targetIndex, item)

        // Reassign consecutive order indices
        val reindexedActive = activeTiles.mapIndexed { idx, it -> it.copy(orderIndex = idx) }
        return reindexedActive + inactiveTiles
    }

    /**
     * Prepares the ordered list of 88-byte TileData descriptors to commit via InstalledAppList_Set.
     */
    fun prepareDescriptorsForBand(
        activeTiles: List<BandTileItem>,
        newlyAddedDynamicTileIds: Set<UUID> = emptySet()
    ): List<ByteArray> {
        val sortedActive = activeTiles.filter { it.isEnabled }.sortedBy { it.orderIndex }
        val descriptors = mutableListOf<ByteArray>()

        for ((idx, tile) in sortedActive.withIndex()) {
            val raw = tile.rawDescriptor
            if (raw != null && raw.size == BandTileInstaller.TILE_DATA_SIZE) {
                val copy = raw.copyOf()
                // Update StartStripOrder (offset 16..19) and SettingsMask (offset 26..27)
                int32le(idx).copyInto(copy, 16)
                int16le(tile.settingsMask).copyInto(copy, 26)
                // The firmware defaults carry dynamic Strapps (Golf/Hike) with an empty owner.
                // The SDK supplies the app ID when adding a tile; preserve this for existing
                // descriptors and stamp it only onto newly-added dynamic tiles.
                if (tile.tileId in newlyAddedDynamicTileIds && requiresDynamicAppRegistration(tile.tileId)) {
                    BandAppId.APP_ID.uuidToBytes().copyInto(copy, 72)
                }
                descriptors.add(copy)
            } else {
                throw IllegalStateException(
                    "Tile '${tile.name}' (${tile.tileId}) does not have a usable descriptor. " +
                            "Refresh the inventory before applying this layout."
                )
            }
        }

        return descriptors
    }
}
