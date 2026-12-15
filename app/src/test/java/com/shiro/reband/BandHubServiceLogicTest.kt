package com.shiro.reband

import org.junit.Assert.*
import org.junit.Test
import java.util.UUID
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executor
import java.util.concurrent.TimeUnit

class BandHubServiceLogicTest {

    @Test fun rawGatewayAcceptsOnlyCompleteSupportedTilePackets() {
        val tile = UUID(1, 2)
        val page = UUID(3, 4)
        val update = BandTileInstaller.buildSetPagesPacket(tile, page, 0,
            listOf(BandTileInstaller.PageElement.Text(1, "Ready")))
        val clearArgs = BandNotificationBuilder.clearPageArgs(tile, page)
        val clear = BandCommands.NotificationProtoBuf.buildPacket(clearArgs).toBytes() +
            (clearArgs.getValue("payload") as ByteArray)
        assertEquals(tile, BandHubLogic.rawTileCommandTarget(update))
        assertEquals(tile, BandHubLogic.rawTileCommandTarget(clear))
        assertNull(BandHubLogic.rawTileCommandTarget(update.copyOf(update.size - 1)))
        assertNull(BandHubLogic.rawTileCommandTarget(update.copyOf().apply { this[52] = 100 }))
        assertNull(BandHubLogic.rawTileCommandTarget(clear.copyOf().apply { this[lastIndex] = 0 }))
        assertNull(BandHubLogic.rawTileCommandTarget(BandCommands.LoggerGetChunkCounts.buildPacket().toBytes()))
    }

    @Test fun rawGatewayAcceptsIconsWrappedTextButtonsAndSetColors() {
        val tile = UUID(0x11, 0x22)
        val page = UUID(0x33, 0x44)
        val iconElem = java.nio.ByteBuffer.allocate(6).order(java.nio.ByteOrder.LITTLE_ENDIAN)
            .putShort(3101).putShort(10).putShort(2).array()
        val wrappedTextBytes = "Wild Pikachu!".toByteArray(Charsets.UTF_16LE)
        val wrappedTextElem = java.nio.ByteBuffer.allocate(6 + wrappedTextBytes.size).order(java.nio.ByteOrder.LITTLE_ENDIAN)
            .putShort(3002).putShort(11).putShort("Wild Pikachu!".length.toShort()).put(wrappedTextBytes).array()
        val filledBtnElem = java.nio.ByteBuffer.allocate(8).order(java.nio.ByteOrder.LITTLE_ENDIAN)
            .putShort(3302).putShort(12).putInt(0x00FF0000).array()
        val iconBtnElem = java.nio.ByteBuffer.allocate(8).order(java.nio.ByteOrder.LITTLE_ENDIAN)
            .putShort(3304).putShort(13).putShort(3).putShort(4).array()
        val setColorsElem = java.nio.ByteBuffer.allocate(6 + 4 * 4).order(java.nio.ByteOrder.LITTLE_ENDIAN)
            .putShort(13001).putShort(13).putShort(4)
            .putInt(0x01111111).putInt(0x01222222).putInt(0x01333333).putInt(0x01444444).array()

        val elements = iconElem + wrappedTextElem + filledBtnElem + iconBtnElem + setColorsElem
        val header = java.nio.ByteBuffer.allocate(40).order(java.nio.ByteOrder.LITTLE_ENDIAN).apply {
            putShort(101)
            put(tile.uuidToBytes())
            putShort(elements.size.toShort())
            putShort(0)
            put(page.uuidToBytes())
            put(0); put(0)
        }.array()
        val payload = header + elements
        val packet = CommandPacket(Facility.ModuleNotification, 0, false, payload.size, ByteArray(0)).toBytes() + payload

        assertEquals(tile, BandHubLogic.rawTileCommandTarget(packet))
        assertNull(BandHubLogic.rawTileCommandTarget(packet.copyOf(packet.size - 2)))
    }

    @Test fun legacyTileOwnershipCanBeMigratedWithoutExposingOtherAppsOrStockTiles() {
        val customTile = UUID(0xAA, 0xBB)
        val pokeOwner = UUID(0x10, 0x20)
        val otherAppOwner = UUID(0x30, 0x40)

        assertTrue(BandHubLogic.canClaimExistingHubTile(customTile, pokeOwner, pokeOwner))
        assertTrue(BandHubLogic.canClaimExistingHubTile(customTile, BandAppId.APP_ID, pokeOwner))
        assertTrue(BandHubLogic.canClaimExistingHubTile(customTile, UUID(0L, 0L), pokeOwner))
        assertFalse(BandHubLogic.canClaimExistingHubTile(customTile, otherAppOwner, pokeOwner))
        assertFalse(BandHubLogic.canClaimExistingHubTile(BuiltInTile.Messages.uuid, UUID(0L, 0L), pokeOwner))
        assertFalse(BandHubLogic.canClaimExistingHubTile(BandTileInstaller.MUSIC_TILE_ID, BandAppId.APP_ID, pokeOwner))

        // Orphaned random-UUID legacy tile (not owned by any other registered companion app) can be recovered,
        // while tiles owned by another known companion app or stock/music tiles stay protected.
        val orphanedLegacyOwner = UUID.fromString("b9e7e005-c1d8-4df2-8184-5457c6788d16")
        val knownOtherApps = setOf(otherAppOwner)
        assertTrue(BandHubLogic.canClaimExistingHubTile(customTile, orphanedLegacyOwner, pokeOwner, knownOtherApps, allowUnclaimedOrphan = true))
        assertFalse(BandHubLogic.canClaimExistingHubTile(customTile, otherAppOwner, pokeOwner, knownOtherApps, allowUnclaimedOrphan = true))
        assertFalse(BandHubLogic.canClaimExistingHubTile(BuiltInTile.Messages.uuid, orphanedLegacyOwner, pokeOwner, knownOtherApps, allowUnclaimedOrphan = true))
        assertFalse(BandHubLogic.canClaimExistingHubTile(BandTileInstaller.MUSIC_TILE_ID, orphanedLegacyOwner, pokeOwner, knownOtherApps, allowUnclaimedOrphan = true))
    }

    @Test fun tileOwnerRequiresBothPackageAndSigningIdentity() {
        val first = byteArrayOf(3, 7)
        val second = byteArrayOf(1, 8)
        val owner = BandHubLogic.tileOwnerId("com.example.first", listOf(first, second))
        assertNotNull(owner)
        assertEquals(owner, BandHubLogic.tileOwnerId("com.example.first", listOf(second, first)))
        assertNotEquals(owner, BandHubLogic.tileOwnerId("com.example.second", listOf(first, second)))
        assertNotEquals(owner, BandHubLogic.tileOwnerId("com.example.first", listOf(first)))
        assertNull(BandHubLogic.tileOwnerId("com.example.first", emptyList()))
    }

    @Test fun timedOutQueuedTileCommandNeverRuns() {
        lateinit var queued: Runnable
        var writes = 0
        val result = BandHubLogic.runTileCommand(Executor { queued = it }, 5) {
            writes++
            CommandResult.Success(Unit)
        }
        queued.run()
        assertTrue(result is CommandResult.Failure && !result.outcomeUnknown)
        assertEquals(0, writes)
    }

    @Test fun timedOutStartedTileCommandReportsUnknownOutcome() {
        val started = CountDownLatch(1)
        val finish = CountDownLatch(1)
        val result = try {
            val executor = Executor { work ->
                Thread(work).apply { isDaemon = true }.start()
                assertTrue(started.await(1, TimeUnit.SECONDS))
            }
            BandHubLogic.runTileCommand(executor, 250) {
                started.countDown()
                finish.await(2, TimeUnit.SECONDS)
                CommandResult.Success(Unit)
            }
        } finally {
            finish.countDown()
        }
        assertTrue(result is CommandResult.Failure && result.outcomeUnknown)
    }

    @Test fun latestSleepScoreSkipsUnverifiedRecentRows() {
        val verified = BandSleepSessionEntity(
            "device", 1, 28_800_001, 28_800, 1, 1_800, 27_000, 0, 50, 600, "Good",
            summarySource = "FIRMWARE_SUMMARY"
        )
        val newer = verified.copy(startTime = verified.startTime + 1, summarySource = "LEGACY_UNVERIFIED")
        val expected = estimatedSleepScore(27_000, 28_800, verified.sleepEfficiency, 1)
        assertNotNull(expected)
        assertEquals(expected, BandHubLogic.latestVerifiedSleepScore(listOf(newer, verified)))
        assertEquals(-1, BandHubLogic.latestVerifiedSleepScore(listOf(newer)))
    }

    @Test
    fun testPedometerBaselineInitialization() {
        val (baseline, sessionSteps) = BandHubLogic.calculateSessionSteps(12345L, null)
        assertEquals(12345L, baseline)
        assertEquals(0L, sessionSteps)
    }

    @Test
    fun testPedometerSessionStepsProgression() {
        val initialBaseline = 10000L
        val (baseline, sessionSteps) = BandHubLogic.calculateSessionSteps(10250L, initialBaseline)
        assertEquals(10000L, baseline)
        assertEquals(250L, sessionSteps)
    }

    @Test
    fun testPedometerResetHandling() {
        // If band counter resets (factory reset or wrap-around) below baseline
        val oldBaseline = 10000L
        val (newBaseline, sessionSteps) = BandHubLogic.calculateSessionSteps(50L, oldBaseline)
        assertEquals(50L, newBaseline)
        assertEquals(0L, sessionSteps)
    }

    @Test
    fun testBundleKeysMatchSdkSpec() {
        assertEquals("heartRate", BandHubLogic.KEY_HEART_RATE)
        assertEquals("quality", BandHubLogic.KEY_HEART_RATE_QUALITY)
        assertEquals("totalSteps", BandHubLogic.KEY_TOTAL_STEPS)
        assertEquals("sessionSteps", BandHubLogic.KEY_SESSION_STEPS)
        assertEquals("calories", BandHubLogic.KEY_CALORIES)
        assertEquals("contact", BandHubLogic.KEY_CONTACT)
    }
}
