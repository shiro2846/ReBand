package com.shiro.reband

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.UUID

class BandTileStripManagerTest {
    @Test
    fun enablingCustomStrappWithoutSavedIconIsRejected() {
        val customId = UUID.fromString("aaaaaaaa-bbbb-cccc-dddd-eeeeeeeeeeee")
        val tile = BandTileItem(
            deviceAddress = "00:11:22:33:44:55",
            tileId = customId,
            name = "Custom",
            orderIndex = 999,
            isEnabled = false,
            isBuiltIn = false,
            rawDescriptor = BandTileInstaller.buildTileData(customId, "Custom"),
            rawIcons = null
        )

        val (updated, error) = BandTileStripManager.toggleTileState(listOf(tile), customId, maxActive = 13)

        assertNotNull("a dynamic app cannot be enabled without an icon to register", error)
        assertFalse(updated.single().isEnabled)
    }

    @Test
    fun firmwareDefaultInventoryCarriesDescriptorsForEveryActiveTile() {
        val address = "00:11:22:33:44:55"
        val stock = BuiltInTile.Messages
        val descriptor = BandTileInstaller.buildStockTileDescriptor(stock, order = 0)
        val firmwareDefault = BandTileInstaller.parseTileDescriptor(descriptor)!!

        val inventory = BandTileStripManager.createDefaultInventory(address, listOf(firmwareDefault))
        val active = inventory.filter { it.isEnabled }

        assertEquals(1, active.size)
        assertEquals(stock.uuid, active.single().tileId)
        assertNotNull(active.single().rawDescriptor)
        assertEquals(1, BandTileStripManager.prepareDescriptorsForBand(active).size)
    }

    @Test
    fun enablingCustomStrappWithSavedIconPreservesItForRegistration() {
        val customId = UUID.fromString("aaaaaaaa-bbbb-cccc-dddd-eeeeeeeeeeee")
        val icon = byteArrayOf(1, 2, 3, 4, 5, 6)
        val tile = BandTileItem(
            deviceAddress = "00:11:22:33:44:55",
            tileId = customId,
            name = "Custom",
            orderIndex = 999,
            isEnabled = false,
            isBuiltIn = false,
            rawDescriptor = BandTileInstaller.buildTileData(customId, "Custom"),
            rawIcons = icon
        )

        val (updated, error) = BandTileStripManager.toggleTileState(listOf(tile), customId, maxActive = 13)

        assertNull(error)
        assertTrue(updated.single().isEnabled)
        assertTrue(updated.single().rawIcons!!.contentEquals(icon))
    }

    @Test
    fun golfAndHikeAreNativeStockTilesOnBand2() {
        for (tile in listOf(BuiltInTile.Golf, BuiltInTile.Hike)) {
            assertTrue(tile.isKnownNativeTile)
            assertTrue(BandTileStripManager.isKnownNativeTile(tile.uuid))
            assertTrue(BandTileStripManager.isManagedStockTile(tile.uuid))
            assertFalse(BandTileStripManager.requiresDynamicAppRegistration(tile.uuid))
        }
    }

    @Test
    fun newlyAddedCustomTileDescriptorGetsApplicationOwnerId() {
        val customId = UUID.fromString("aaaaaaaa-bbbb-cccc-dddd-eeeeeeeeeeee")
        val descriptor = BandTileInstaller.buildTileData(
            tileId = customId,
            name = "Custom",
            order = 6,
            ownerId = UUID(0L, 0L)
        )
        val item = BandTileItem(
            deviceAddress = "00:11:22:33:44:55",
            tileId = customId,
            name = "Custom",
            orderIndex = 7,
            isEnabled = true,
            isBuiltIn = false,
            rawDescriptor = descriptor
        )

        val prepared = BandTileStripManager.prepareDescriptorsForBand(
            listOf(item), newlyAddedDynamicTileIds = setOf(customId)
        ).single()

        assertEquals(BandAppId.APP_ID, prepared.copyOfRange(72, 88).bytesToUuid())
    }

    @Test
    fun inactiveKnownStockTilesGetFallbackDescriptorsWhenFirmwareOmitsThem() {
        val installedDescriptor = BandTileInstaller.buildStockTileDescriptor(BuiltInTile.Messages)
        val installedTile = BandTileInstaller.parseTileDescriptor(installedDescriptor)!!

        val inventory = BandTileStripManager.mergeBandTilesWithDb(
            deviceAddress = "00:11:22:33:44:55",
            bandTiles = listOf(installedTile),
            existingDbTiles = emptyList(),
            defaultBandTiles = emptyList()
        )

        for (stock in BuiltInTile.entries.filter { it != BuiltInTile.Messages }) {
            val item = inventory.single { it.tileId == stock.uuid }
            assertNotNull("${stock.displayName} should have a usable stock descriptor", item.rawDescriptor)
            assertEquals(stock.uuid, BandTileInstaller.parseTileDescriptor(item.rawDescriptor!!)!!.tileId)
        }
        val (enabledInventory, error) = BandTileStripManager.toggleTileState(
            inventory,
            BuiltInTile.Cortana.uuid,
            maxActive = 13
        )
        assertNull(error)
        assertTrue(enabledInventory.single { it.tileId == BuiltInTile.Cortana.uuid }.isEnabled)
        val hikeDescriptor = inventory.single { it.tileId == BuiltInTile.Hike.uuid }.rawDescriptor!!
        assertEquals(UUID(0L, 0L), hikeDescriptor.copyOfRange(72, 88).bytesToUuid())
    }

    @Test
    fun tileItemsAreDifferentWhenBandDescriptorOrIconsChange() {
        val tileId = BuiltInTile.Messages.uuid
        val base = BandTileItem(
            deviceAddress = "00:11:22:33:44:55",
            tileId = tileId,
            name = "Messages",
            orderIndex = 0,
            isEnabled = true,
            isBuiltIn = true,
            rawDescriptor = byteArrayOf(1, 2),
            rawIcons = byteArrayOf(3, 4)
        )

        assertNotEquals(base, base.copy(rawDescriptor = byteArrayOf(1, 9)))
        assertNotEquals(base, base.copy(rawIcons = byteArrayOf(3, 9)))
    }

    @Test
    fun defaultNameStringResolvesToBuiltInTileDisplayName() {
        val stock = BuiltInTile.Mail
        val rawDesc = BandTileInstaller.buildTileData(stock.uuid, "(DEFAULT NAME)", order = 2)
        val parsed = BandTileInstaller.parseTileDescriptor(rawDesc)
        assertNotNull(parsed)
        assertEquals(stock.displayName, parsed?.name)

        val entity = BandTileEntity(
            deviceAddress = "00:11:22:33:44:55",
            tileUuid = stock.uuid.toString(),
            name = "(DEFAULT NAME)",
            orderIndex = 2,
            isEnabled = true,
            isBuiltIn = true
        )
        val item = BandTileStripManager.entityToItem(entity)
        assertEquals(stock.displayName, item.name)
    }

    @Test
    fun testClearTileProtobufPayloadWireFormat() {
        val testGuid = UUID.fromString("12345678-1234-5678-1234-567812345678")
        val payload = BandNotificationBuilder.buildClearTilePayload(testGuid)

        // 22 bytes total
        assertEquals(22, payload.size)
        // Tag 10 (0x0A), length 18 (0x12)
        assertEquals(0x0A.toByte(), payload[0])
        assertEquals(0x12.toByte(), payload[1])
        // ProtoGuid internal: tag 10 (0x0A), length 16 (0x10)
        assertEquals(0x0A.toByte(), payload[2])
        assertEquals(0x10.toByte(), payload[3])
        // Tag 24 (0x18), Enum varint 1 (ClearTile)
        assertEquals(0x18.toByte(), payload[20])
        assertEquals(0x01.toByte(), payload[21])

        val args = BandNotificationBuilder.clearTileArgs(testGuid)
        assertEquals(105, args["pbType"])
        assertArrayEquals(payload, args["payload"] as ByteArray)

        // GenericClearTilePayload compatibility wrapper
        assertArrayEquals(payload, GenericClearTilePayload(testGuid).toBytes())
    }

    @Test
    fun testClearPageProtobufPayloadWireFormat() {
        val tileId = UUID.fromString("11111111-2222-3333-4444-555555555555")
        val pageId = UUID.fromString("66666666-7777-8888-9999-000000000000")
        val payload = BandNotificationBuilder.buildClearPagePayload(tileId, pageId)

        // 42 bytes total: 20B (tag 10 + len 18 + 18B ProtoGuid) + 20B (tag 18 + len 18 + 18B ProtoGuid) + 2B (tag 24 + enum 2)
        assertEquals(42, payload.size)
        assertEquals(0x0A.toByte(), payload[0])
        assertEquals(0x12.toByte(), payload[1])
        assertEquals(0x12.toByte(), payload[20])
        assertEquals(0x12.toByte(), payload[21])
        assertEquals(0x18.toByte(), payload[40])
        assertEquals(0x02.toByte(), payload[41]) // ClearPage enum = 2

        val args = BandNotificationBuilder.clearPageArgs(tileId, pageId)
        assertEquals(105, args["pbType"])
        assertArrayEquals(payload, args["payload"] as ByteArray)
    }

    @Test
    fun testCreateDefaultInventoryEnforcesCapacityAndFiltersDeprecatedTiles() {
        // Create 16 mock firmware defaults including UV and Exercise
        val mockDefaults = mutableListOf<BandTileInstaller.ParsedTileInfo>()
        mockDefaults.add(
            BandTileInstaller.ParsedTileInfo(
                tileId = BuiltInTile.UV.uuid,
                order = 0,
                themeColor = 0,
                friendlyNameLength = 2,
                settingsMask = 0,
                name = "UV",
                ownerId = UUID(0L, 0L)
            )
        )
        mockDefaults.add(
            BandTileInstaller.ParsedTileInfo(
                tileId = BuiltInTile.Exercise.uuid,
                order = 1,
                themeColor = 0,
                friendlyNameLength = 8,
                settingsMask = 0,
                name = "Exercise",
                ownerId = UUID(0L, 0L)
            )
        )
        for (i in 2..15) {
            val guid = UUID.randomUUID()
            mockDefaults.add(
                BandTileInstaller.ParsedTileInfo(
                    tileId = guid,
                    order = i,
                    themeColor = 0,
                    friendlyNameLength = 6,
                    settingsMask = 0,
                    name = "Tile $i",
                    ownerId = UUID(0L, 0L)
                )
            )
        }

        val inventory = BandTileStripManager.createDefaultInventory(
            deviceAddress = "00:11:22:33:44:55",
            firmwareDefaults = mockDefaults
        )

        // UV and Exercise must NOT be enabled by default on Band 2
        val uv = inventory.single { it.tileId == BuiltInTile.UV.uuid }
        assertFalse(uv.isEnabled)
        assertEquals(999, uv.orderIndex)

        val exercise = inventory.single { it.tileId == BuiltInTile.Exercise.uuid }
        assertFalse(exercise.isEnabled)
        assertEquals(999, exercise.orderIndex)

        // Active tiles must never exceed DEFAULT_MAX_ACTIVE_TILES (13)
        val activeTiles = inventory.filter { it.isEnabled }
        assertTrue(activeTiles.size <= BandTileStripManager.DEFAULT_MAX_ACTIVE_TILES)
        assertEquals(13, activeTiles.size)

        // All active tiles must have contiguous order indices 0..12
        assertEquals((0..12).toList(), activeTiles.map { it.orderIndex }.sorted())
    }

    @Test
    fun registerDefaultAppPayloadMatchesOfficialWireFormat() {
        val tileId = UUID.fromString("22e7ecd8-4ef6-4371-aa5c-82c3523323a0")
        val payload = BandTileInstaller.buildRegisterDefaultAppPayload(tileId)

        assertEquals(20, payload.size)
        // First 16 bytes match UUID GUID array
        assertArrayEquals(tileId.uuidToBytes(), payload.copyOfRange(0, 16))
        // Trailing 4 bytes must be 0 (numIcons = 0)
        assertArrayEquals(byteArrayOf(0, 0, 0, 0), payload.copyOfRange(16, 20))
    }

    @Test
    fun parseTileEventCorrectlyDecodesPushPacket204() {
        val tileId = UUID.fromString("11111111-2222-3333-4444-555555555555")
        val pageId = UUID.fromString("66666666-7777-8888-9999-000000000000")
        val elementId = 105

        // Construct 106-byte StrappEvent packet
        val buffer = java.nio.ByteBuffer.allocate(106).order(java.nio.ByteOrder.LITTLE_ENDIAN)
        buffer.putInt(1) // Context 1 = ButtonPressed
        buffer.put(tileId.uuidToBytes())
        buffer.put(pageId.uuidToBytes())
        buffer.putShort(elementId.toShort())
        
        // 44-byte UTF-16LE string ("TestTile")
        val nameBytes = "TestTile".toByteArray(Charsets.UTF_16LE)
        val namePadded = ByteArray(44)
        System.arraycopy(nameBytes, 0, namePadded, 0, nameBytes.size)
        buffer.put(namePadded)
        
        // 16-byte appHash
        buffer.put(ByteArray(16))
        // 8-byte timestamp
        buffer.putLong(123456789L)

        val event = BandTileInstaller.parseTileEvent(buffer.array())
        assertNotNull(event)
        assertEquals(BandTileInstaller.TileEventType.ButtonPressed, event!!.eventType)
        assertEquals(tileId, event.tileId)
        assertEquals(pageId, event.pageId)
        assertEquals(105, event.elementId)
        assertEquals("TestTile", event.tileName)
    }

    @Test
    fun enablingDisabledStockTileWithoutCachedDescriptorConstructsOne() {
        val stockTile = BuiltInTile.Finance
        val item = BandTileItem(
            deviceAddress = "00:11:22:33:44:55",
            tileId = stockTile.uuid,
            name = stockTile.displayName,
            orderIndex = 999,
            isEnabled = false,
            isBuiltIn = true,
            rawDescriptor = null,
            rawIcons = null
        )

        val (updated, error) = BandTileStripManager.toggleTileState(
            currentTiles = listOf(item),
            tileId = stockTile.uuid,
            maxActive = 13
        )

        assertNull(error)
        val enabled = updated.single()
        assertTrue(enabled.isEnabled)
        assertNotNull(enabled.rawDescriptor)
        val parsed = BandTileInstaller.parseTileDescriptor(enabled.rawDescriptor!!)
        assertNotNull(parsed)
        assertEquals(stockTile.uuid, parsed!!.tileId)
    }

    @Test
    fun band1CargoEnforces10TileLimit() {
        val deviceAddress = "00:11:22:33:44:55"
        val activeTiles = (0 until 10).map { i ->
            val stock = BuiltInTile.entries[i]
            BandTileItem(
                deviceAddress = deviceAddress,
                tileId = stock.uuid,
                name = stock.displayName,
                orderIndex = i,
                isEnabled = true,
                isBuiltIn = true,
                rawDescriptor = BandTileInstaller.buildStockTileDescriptor(stock, order = i)
            )
        }
        val eleventhStock = BuiltInTile.entries[10] // 11th tile
        val inactiveItem = BandTileItem(
            deviceAddress = deviceAddress,
            tileId = eleventhStock.uuid,
            name = eleventhStock.displayName,
            orderIndex = 999,
            isEnabled = false,
            isBuiltIn = true,
            rawDescriptor = BandTileInstaller.buildStockTileDescriptor(eleventhStock, order = 999)
        )

        val inventory = activeTiles + inactiveItem
        val (updated, error) = BandTileStripManager.toggleTileState(
            currentTiles = inventory,
            tileId = eleventhStock.uuid,
            maxActive = BandClass.CARGO.maxTiles,
            bandClass = BandClass.CARGO
        )

        assertNotNull("11th tile must be rejected on Band 1 (Cargo)", error)
        assertTrue(error!!.contains("Strip capacity reached (10 tiles max on Band 1 (Cargo))"))
        assertFalse(updated.single { it.tileId == eleventhStock.uuid }.isEnabled)
    }

    @Test
    fun band2EnvoyAllowsUpTo15Tiles() {
        val deviceAddress = "00:11:22:33:44:55"
        val activeTiles = (0 until 14).map { i ->
            val stock = BuiltInTile.entries[i]
            BandTileItem(
                deviceAddress = deviceAddress,
                tileId = stock.uuid,
                name = stock.displayName,
                orderIndex = i,
                isEnabled = true,
                isBuiltIn = true,
                rawDescriptor = BandTileInstaller.buildStockTileDescriptor(stock, order = i)
            )
        }.toMutableList()

        val fifteenthStock = BuiltInTile.entries[14]
        val fifteenthItem = BandTileItem(
            deviceAddress = deviceAddress,
            tileId = fifteenthStock.uuid,
            name = fifteenthStock.displayName,
            orderIndex = 999,
            isEnabled = false,
            isBuiltIn = true,
            rawDescriptor = BandTileInstaller.buildStockTileDescriptor(fifteenthStock, order = 999),
            rawIcons = byteArrayOf(1, 2, 3, 4)
        )

        val inventory = activeTiles + fifteenthItem
        val (updated, error) = BandTileStripManager.toggleTileState(
            currentTiles = inventory,
            tileId = fifteenthStock.uuid,
            maxActive = BandClass.ENVOY.maxTiles,
            bandClass = BandClass.ENVOY
        )

        assertNull("Band 2 must allow up to 15 active tiles", error)
        assertTrue(updated.single { it.tileId == fifteenthStock.uuid }.isEnabled)
        assertEquals(15, updated.count { it.isEnabled })
    }

    @Test
    fun band1RejectsGolfAndHike() {
        val deviceAddress = "00:11:22:33:44:55"
        for (unsupportedTile in listOf(BuiltInTile.Golf, BuiltInTile.Hike)) {
            val item = BandTileItem(
                deviceAddress = deviceAddress,
                tileId = unsupportedTile.uuid,
                name = unsupportedTile.displayName,
                orderIndex = 999,
                isEnabled = false,
                isBuiltIn = true,
                rawDescriptor = BandTileInstaller.buildStockTileDescriptor(unsupportedTile, order = 999)
            )

            val (updated, error) = BandTileStripManager.toggleTileState(
                currentTiles = listOf(item),
                tileId = unsupportedTile.uuid,
                maxActive = BandClass.CARGO.maxTiles,
                bandClass = BandClass.CARGO
            )

            assertNotNull("${unsupportedTile.displayName} must be rejected on Band 1", error)
            assertTrue(error!!.contains("is not supported on Band 1 (Cargo)"))
            assertFalse(updated.single().isEnabled)
        }
    }

    @Test
    fun band1OfflineDefaultInventoryRespects10TileLimitAndExcludesGolfAndHike() {
        val address = "00:11:22:33:44:55"
        val inventory = BandTileStripManager.createDefaultInventory(
            deviceAddress = address,
            bandClass = BandClass.CARGO
        )

        val active = inventory.filter { it.isEnabled }
        assertEquals(10, active.size)
        assertTrue(active.none { it.tileId == BuiltInTile.Golf.uuid || it.tileId == BuiltInTile.Hike.uuid })
        assertTrue(inventory.none { it.tileId == BuiltInTile.Golf.uuid || it.tileId == BuiltInTile.Hike.uuid })
    }

    @Test
    fun resolveTileNameHandlesDefaultNameBug() {
        // Case-insensitive "(DEFAULT NAME)" resolution
        assertEquals("Messages / SMS", BandTileStripManager.resolveTileName("(DEFAULT NAME)", BuiltInTile.Messages.uuid))
        assertEquals("Email / Mail", BandTileStripManager.resolveTileName("(default name)", BuiltInTile.Mail.uuid))
        assertEquals("Calendar", BandTileStripManager.resolveTileName("   ", BuiltInTile.Calendar.uuid))

        // Custom name preserved when present
        assertEquals("My Custom Name", BandTileStripManager.resolveTileName("My Custom Name", BuiltInTile.Messages.uuid))

        // Fallback for non-builtin tile with "(DEFAULT NAME)"
        val unknownId = UUID.randomUUID()
        assertEquals("Custom Tile", BandTileStripManager.resolveTileName("(DEFAULT NAME)", unknownId))
    }

    @Test
    fun bandClassHardwareGenerationSpecs() {
        assertEquals(10, BandClass.CARGO.maxTiles)
        assertEquals(15, BandClass.ENVOY.maxTiles)
        assertEquals(46, BandClass.CARGO.tileIconPreferredSize)
        assertEquals(48, BandClass.ENVOY.tileIconPreferredSize)
        assertEquals(310, BandClass.CARGO.meTileWidth)
        assertEquals(102, BandClass.CARGO.meTileHeight)
        assertEquals(310, BandClass.ENVOY.meTileWidth)
        assertEquals(128, BandClass.ENVOY.meTileHeight)
    }

    @Test
    fun disablingRomKnownTilesExcludesThemFromStrappsToUnregister() {
        // Disabling firmware stock tiles (like Starbucks, SMS, Calls, Sleep, Run, UV, Golf, Hike)
        // must NOT send them to DynamicApp_RemoveApp (Facility 0xD3)
        val starbucksId = BuiltInTile.Starbucks.uuid
        val smsId = BuiltInTile.Messages.uuid
        val runId = BuiltInTile.Run.uuid
        val customId = UUID.randomUUID()
        val golfId = BuiltInTile.Golf.uuid
        val hikeId = BuiltInTile.Hike.uuid

        val removedIds = setOf(starbucksId, smsId, runId, customId, golfId, hikeId)
        val strappsToUnregister = removedIds
            .filter { BandTileStripManager.requiresDynamicAppRegistration(it) }

        // Starbucks, SMS, Run, Golf, Hike are built-in stock tiles and must be excluded
        assertFalse(strappsToUnregister.contains(starbucksId))
        assertFalse(strappsToUnregister.contains(smsId))
        assertFalse(strappsToUnregister.contains(runId))
        assertFalse(strappsToUnregister.contains(golfId))
        assertFalse(strappsToUnregister.contains(hikeId))

        // Only 3rd-party custom tiles require DynamicApp_RemoveApp
        assertTrue(strappsToUnregister.contains(customId))
        assertEquals(1, strappsToUnregister.size)
    }

    @Test
    fun starbucksIsKnownNativeRomTile() {
        val starbucks = BuiltInTile.Starbucks
        assertTrue(starbucks.isKnownNativeTile)
        assertTrue(BandTileStripManager.isKnownNativeTile(starbucks.uuid))
        assertFalse(BandTileStripManager.requiresDynamicAppRegistration(starbucks.uuid))
    }

    @Test
    fun bandTileItemHashCodeMatchesEqualsContract() {
        val id = UUID.randomUUID()
        val item1 = BandTileItem("addr", id, "Name", 1, isEnabled = true, isBuiltIn = false, themeColor = 0xFF0000, settingsMask = 1)
        val item2 = BandTileItem("addr", id, "Name", 1, isEnabled = true, isBuiltIn = false, themeColor = 0x00FF00, settingsMask = 1)
        val item3 = BandTileItem("addr", id, "Name", 1, isEnabled = true, isBuiltIn = false, themeColor = 0xFF0000, settingsMask = 1)

        assertEquals(item1, item3)
        assertEquals(item1.hashCode(), item3.hashCode())
        assertNotEquals(item1, item2)
        assertNotEquals(item1.hashCode(), item2.hashCode())
    }
}


