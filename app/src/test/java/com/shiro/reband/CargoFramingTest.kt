package com.shiro.reband

import org.junit.Assert.*
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.net.SocketTimeoutException
import java.util.UUID
import java.util.concurrent.Executors
import java.util.concurrent.locks.ReentrantLock
import kotlin.concurrent.withLock

class CargoFramingTest {

    @Test
    fun interruptedReadReportsHowManyBytesArrived() {
        val stream = object : InputStream() {
            var sent = false
            override fun read(): Int = throw UnsupportedOperationException()
            override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
                if (sent) throw IOException("transport closed")
                sent = true
                byteArrayOf(1, 2, 3).copyInto(buffer, offset)
                return 3
            }
        }
        try {
            CargoFraming.readExact(stream, ByteArray(54), 0, 54)
            fail("Expected a transport failure")
        } catch (error: IOException) {
            assertTrue(error.message.orEmpty(), error.message.orEmpty().contains("3 of 54 bytes"))
            assertEquals("transport closed", error.cause?.message)
        }
    }

    @Test
    fun dynamicTileRegistrationIncludesMainAndSmallIconSlots() {
        val tileId = UUID.fromString("fb9d005a-c3da-49d4-8e7b-c6f674fc4710")
        val mainIconRle = byteArrayOf(1, 2, 3, 4, 0, 6)
        val smallIconRle = byteArrayOf(7, 8, 9, 10, 0, 6)

        val payload = BandTileInstaller.buildDynamicAppRegistrationPayload(
            tileId,
            listOf(mainIconRle, smallIconRle)
        )

        val payloadOffset = 0
        val countOffset = payloadOffset + 16
        val iconSlotsOffset = countOffset + 4
        assertEquals(20 + 2 * BandTileInstaller.ICON_SLOT_SIZE, payload.size)
        assertTrue(payload.copyOfRange(payloadOffset, payloadOffset + 16).contentEquals(tileId.uuidToBytes()))
        assertEquals(2, readInt32le(payload, countOffset))
        val firstSlot = payload.copyOfRange(iconSlotsOffset, iconSlotsOffset + BandTileInstaller.ICON_SLOT_SIZE)
        val secondSlot = payload.copyOfRange(
            iconSlotsOffset + BandTileInstaller.ICON_SLOT_SIZE,
            iconSlotsOffset + 2 * BandTileInstaller.ICON_SLOT_SIZE
        )
        assertTrue(firstSlot.copyOfRange(0, mainIconRle.size).contentEquals(mainIconRle))
        assertTrue(secondSlot.copyOfRange(0, smallIconRle.size).contentEquals(smallIconRle))
    }

    @Test
    fun dynamicTileIconIndexesMatchOfficialSdkWhenTwoIconsAreRegistered() {
        val expected = listOf(3 to 0, 5 to 1, 11 to 1)
        val actual = BandTileInstaller.dynamicAppIconIndexes(
            iconCount = 2,
            settingsMask = BandTileInstaller.TileSettings.ENABLE_NOTIFICATION or
                    BandTileInstaller.TileSettings.ENABLE_BADGING,
            supportsNotificationIndex = true
        )
        assertEquals(expected, actual)
    }

    @Test
    fun golfSettingsDoNotRequestBadgeIndex() {
        val expected = listOf(3 to 0, 11 to 1)
        val actual = BandTileInstaller.dynamicAppIconIndexes(
            iconCount = 2,
            settingsMask = BandTileInstaller.TileSettings.ENABLE_NOTIFICATION,
            supportsNotificationIndex = true
        )
        assertEquals(expected, actual)
    }

    @Test
    fun oneIconNotificationUsesTheOnlyAvailableSlot() {
        val expected = listOf(3 to 0, 11 to 0)
        val actual = BandTileInstaller.dynamicAppIconIndexes(
            iconCount = 1,
            settingsMask = BandTileInstaller.TileSettings.ENABLE_NOTIFICATION,
            supportsNotificationIndex = true
        )
        assertEquals(expected, actual)
    }

    @Test
    fun cargoFirmwareDoesNotReceiveEnvoyNotificationIconIndex() {
        val expected = listOf(3 to 0, 5 to 1)
        val actual = BandTileInstaller.dynamicAppIconIndexes(
            iconCount = 2,
            settingsMask = BandTileInstaller.TileSettings.ENABLE_NOTIFICATION or
                    BandTileInstaller.TileSettings.ENABLE_BADGING,
            supportsNotificationIndex = false
        )
        assertEquals(expected, actual)
    }

    private fun readInt32le(bytes: ByteArray, offset: Int): Int =
        (bytes[offset].toInt() and 0xFF) or
                ((bytes[offset + 1].toInt() and 0xFF) shl 8) or
                ((bytes[offset + 2].toInt() and 0xFF) shl 16) or
                ((bytes[offset + 3].toInt() and 0xFF) shl 24)

    @Test
    fun testInstalledAppListSetWireBytesHasLengthPrefixThenMagicHeader() {
        val dummyTile = ByteArray(BandTileInstaller.TILE_DATA_SIZE) { 0x11 }
        val dataPayload = BandTileInstaller.buildSetInstalledAppListDataStage(listOf(dummyTile))
        val cmd = CommandPacket(
            facility = Facility.ModuleInstalledAppList,
            code = 1,
            transferless = false,
            dataLength = dataPayload.size,
            arguments = int32le(1)
        )
        val header = cmd.toBytes()
        assertEquals(12, header.size) // 8 byte base header + 4 byte int32 count

        val out = ByteArrayOutputStream()
        CargoFraming.writeCargoCommand(
            out = out,
            header = header,
            dataStage = dataPayload,
            mode = CargoFrameMode.COMMAND_WITH_DATA_STAGE
        )

        val wireBytes = out.toByteArray()
        // Bluetooth Cargo framing: [1-byte packet size] [magic 0xF9 0x2E] [header rest] [data stage]
        // Packet size = header.size = 12 (8 base + 4 arguments), matching CargoCommandBT.CommandLength
        assertEquals(12.toByte(), wireBytes[0])
        assertEquals(0xF9.toByte(), wireBytes[1])
        assertEquals(0x2E.toByte(), wireBytes[2])
        assertEquals(1 + header.size + dataPayload.size, wireBytes.size)
    }

    @Test
    fun testPrefixedCommandWireBytesHasLengthPrefixByte() {
        val startPacket = BandTileInstaller.buildSyncStartPacket()
        assertEquals(8, startPacket.size)

        val writes = mutableListOf<ByteArray>()
        val out = object : OutputStream() {
            override fun write(b: Int) {
                writes.add(byteArrayOf(b.toByte()))
            }

            override fun write(b: ByteArray, off: Int, len: Int) {
                writes.add(b.copyOfRange(off, off + len))
            }
        }
        CargoFraming.writeCargoCommand(
            out = out,
            header = startPacket,
            dataStage = ByteArray(0),
            mode = CargoFrameMode.PREFIXED_COMMAND
        )

        assertEquals("Length prefix and command header must be sent in one write call", 1, writes.size)
        val wireBytes = writes[0]
        assertEquals(9, wireBytes.size)
        // First byte is header length (8)
        assertEquals(8.toByte(), wireBytes[0])
        // Followed immediately by 0xF9 0x2E magic header
        assertEquals(0xF9.toByte(), wireBytes[1])
        assertEquals(0x2E.toByte(), wireBytes[2])
    }

    @Test
    fun testStrictStatusPacketValidSuccessAndError() {
        // Valid Success (status 0x00000000)
        val successBytes = byteArrayOf(0xFE.toByte(), 0xA6.toByte(), 0x00, 0x00, 0x00, 0x00)
        val successCode = CargoFraming.parseStatusPacket(ByteArrayInputStream(successBytes))
        assertEquals(0, successCode)

        // Valid Error (status 0xA0D30003 = FireballAppsManagementAppIdNotFound)
        val errorBytes = byteArrayOf(
            0xFE.toByte(), 0xA6.toByte(),
            0x03.toByte(), 0x00.toByte(), 0xD3.toByte(), 0xA0.toByte()
        )
        val errorCode = CargoFraming.parseStatusPacket(ByteArrayInputStream(errorBytes))
        assertEquals(0xA0D30003.toInt(), errorCode)
    }

    @Test
    fun testStrictStatusPacketInvalidMarkerThrowsIOExceptionWithoutScanning() {
        // Corrupted marker bytes: does not match 0xFE, 0xA6
        val badBytes = byteArrayOf(0x00, 0x12, 0x34, 0x56, 0x78, 0x9A.toByte())
        try {
            CargoFraming.parseStatusPacket(ByteArrayInputStream(badBytes))
            fail("Expected IOException on invalid marker")
        } catch (e: IOException) {
            assertTrue(e.message?.contains("Invalid status packet marker") == true)
        }
    }

    @Test
    fun testStrictStatusPacketFragmentedStream() {
        // Simulates receiving 6 bytes in chunks: [0xFE, 0xA6], [0x00], [0x00, 0x00, 0x00]
        val chunks = listOf(
            byteArrayOf(0xFE.toByte(), 0xA6.toByte()),
            byteArrayOf(0x05),
            byteArrayOf(0x00, 0x00, 0x00)
        )
        val slowStream = object : InputStream() {
            var chunkIdx = 0
            var byteIdx = 0
            override fun read(): Int {
                if (chunkIdx >= chunks.size) return -1
                val chunk = chunks[chunkIdx]
                val b = chunk[byteIdx].toInt() and 0xFF
                byteIdx++
                if (byteIdx >= chunk.size) {
                    chunkIdx++
                    byteIdx = 0
                }
                return b
            }

            override fun available(): Int {
                if (chunkIdx >= chunks.size) return 0
                return chunks[chunkIdx].size - byteIdx
            }
        }

        val code = CargoFraming.parseStatusPacket(slowStream)
        assertEquals(5, code)
    }

    @Test
    fun testCargoFramingEnforcesDataStageInvariants() {
        val validHeader = ByteArray(8) { 0x01 }
        val out = ByteArrayOutputStream()

        // 1. COMMAND_WITH_DATA_STAGE requires non-empty data stage
        try {
            CargoFraming.writeCargoCommand(
                out,
                validHeader,
                ByteArray(0),
                CargoFrameMode.COMMAND_WITH_DATA_STAGE
            )
            fail("Expected IllegalArgumentException when dataStage is empty for COMMAND_WITH_DATA_STAGE")
        } catch (e: IllegalArgumentException) {
            assertTrue(e.message?.contains("COMMAND_WITH_DATA_STAGE must have outbound dataStage") == true)
        }

        // 2. PREFIXED_COMMAND rejects non-empty data stage
        try {
            CargoFraming.writeCargoCommand(
                out,
                validHeader,
                ByteArray(10) { 0x02 },
                CargoFrameMode.PREFIXED_COMMAND
            )
            fail("Expected IllegalArgumentException when dataStage is non-empty for PREFIXED_COMMAND")
        } catch (e: IllegalArgumentException) {
            assertTrue(e.message?.contains("PREFIXED_COMMAND cannot have outbound dataStage") == true)
        }

        // 3. PREFIXED_COMMAND rejects invalid header size (< 8 bytes)
        try {
            CargoFraming.writeCargoCommand(
                out,
                ByteArray(5) { 0x01 },
                ByteArray(0),
                CargoFrameMode.PREFIXED_COMMAND
            )
            fail("Expected IllegalArgumentException when header size is < 8 bytes")
        } catch (e: IllegalArgumentException) {
            assertTrue(e.message?.contains("Header size 5 must be in 8..255") == true)
        }
    }

    class BlockingInputStreamFake(
        private val initialBytes: ByteArray = ByteArray(0)
    ) : InputStream(), AutoCloseable {
        private var offset = 0
        @Volatile
        var isClosed = false
            private set
        private val lock = ReentrantLock()
        private val condition = lock.newCondition()

        override fun read(): Int {
            lock.withLock {
                if (offset < initialBytes.size) {
                    val b = initialBytes[offset].toInt() and 0xFF
                    offset++
                    return b
                }
                while (!isClosed) {
                    try {
                        condition.await()
                    } catch (e: InterruptedException) {
                        throw IOException("Interrupted while waiting for bytes", e)
                    }
                }
                throw IOException("Transport closed by watchdog while reading")
            }
        }

        override fun read(b: ByteArray, off: Int, len: Int): Int {
            if (len == 0) return 0
            lock.withLock {
                if (offset < initialBytes.size) {
                    val available = initialBytes.size - offset
                    val toCopy = minOf(len, available)
                    System.arraycopy(initialBytes, offset, b, off, toCopy)
                    offset += toCopy
                    return toCopy
                }
                while (!isClosed) {
                    try {
                        condition.await()
                    } catch (e: InterruptedException) {
                        throw IOException("Interrupted while waiting for bytes", e)
                    }
                }
                throw IOException("Transport closed by watchdog while reading")
            }
        }

        override fun close() {
            lock.withLock {
                isClosed = true
                condition.signalAll()
            }
        }
    }

    class BlockingOutputStreamFake : OutputStream(), AutoCloseable {
        @Volatile
        var isClosed = false
            private set
        private val lock = ReentrantLock()
        private val condition = lock.newCondition()

        override fun write(b: Int) {
            lock.withLock {
                while (!isClosed) {
                    try {
                        condition.await()
                    } catch (e: InterruptedException) {
                        throw IOException("Interrupted while writing", e)
                    }
                }
                throw IOException("Transport closed by watchdog while writing")
            }
        }

        override fun write(b: ByteArray, off: Int, len: Int) {
            lock.withLock {
                while (!isClosed) {
                    try {
                        condition.await()
                    } catch (e: InterruptedException) {
                        throw IOException("Interrupted while writing", e)
                    }
                }
                throw IOException("Transport closed by watchdog while writing")
            }
        }

        override fun close() {
            lock.withLock {
                isClosed = true
                condition.signalAll()
            }
        }
    }

    class BlockingTransportFake(
        val inputStream: BlockingInputStreamFake,
        val outputStream: BlockingOutputStreamFake
    ) : AutoCloseable {
        @Volatile
        var isClosed = false
            private set

        override fun close() {
            isClosed = true
            inputStream.close()
            outputStream.close()
        }
    }

    @Test
    fun testWatchdogClosesStalledReadTransportWithinDeadline() {
        val scheduler = Executors.newSingleThreadScheduledExecutor()
        try {
            // Fake input stream delivers 2 bytes, then stalls indefinitely on reading further
            val fakeIn = BlockingInputStreamFake(byteArrayOf(0xFE.toByte(), 0xA6.toByte()))
            val fakeOut = BlockingOutputStreamFake()
            val transport = BlockingTransportFake(fakeIn, fakeOut)
            val timeoutMs = 120L
            val startNs = System.nanoTime()

            try {
                SocketTransactionWatchdog(transport, timeoutMs, scheduler).use { watchdog ->
                    try {
                        val destination = ByteArray(6)
                        // This blocks inside InputStream.read() until the watchdog closes the transport
                        CargoFraming.readExact(fakeIn, destination, 0, 6, timeoutMs = 2000L)
                        fail("Expected read to be terminated by watchdog")
                    } catch (e: Exception) {
                        if (watchdog.hasTimedOut()) {
                            throw SocketTimeoutException("Read deadline of ${timeoutMs}ms exceeded; transport closed by watchdog: ${e.message}")
                        }
                        throw e
                    }
                }
                fail("Expected SocketTimeoutException")
            } catch (e: SocketTimeoutException) {
                val elapsedMs = (System.nanoTime() - startNs) / 1_000_000L
                assertTrue("Transport must be closed by watchdog", transport.isClosed)
                assertTrue("InputStream must be closed", fakeIn.isClosed)
                assertTrue("Elapsed time ${elapsedMs}ms should be >= 100ms", elapsedMs >= 100L)
                assertTrue(e.message?.contains("Read deadline of 120ms exceeded") == true)
                assertTrue(e.message?.contains("transport closed by watchdog") == true)
            }
        } finally {
            scheduler.shutdownNow()
        }
    }

    @Test
    fun testWatchdogClosesStalledWriteTransportWithinDeadline() {
        val scheduler = Executors.newSingleThreadScheduledExecutor()
        try {
            val fakeIn = BlockingInputStreamFake()
            val fakeOut = BlockingOutputStreamFake() // Blocks indefinitely on write
            val transport = BlockingTransportFake(fakeIn, fakeOut)
            val timeoutMs = 120L
            val startNs = System.nanoTime()

            try {
                SocketTransactionWatchdog(transport, timeoutMs, scheduler).use { watchdog ->
                    var writePhase = true
                    try {
                        CargoFraming.writeCargoCommand(
                            out = fakeOut,
                            header = ByteArray(8) { 0x01 },
                            dataStage = ByteArray(0),
                            mode = CargoFrameMode.PREFIXED_COMMAND
                        )
                        writePhase = false
                        fail("Expected write to be blocked and aborted by watchdog")
                    } catch (e: Exception) {
                        if (watchdog.hasTimedOut()) {
                            val phaseStr = if (writePhase) "Write" else "Read"
                            throw SocketTimeoutException("$phaseStr deadline of ${timeoutMs}ms exceeded; transport closed by watchdog: ${e.message}")
                        }
                        throw e
                    }
                }
                fail("Expected SocketTimeoutException")
            } catch (e: SocketTimeoutException) {
                val elapsedMs = (System.nanoTime() - startNs) / 1_000_000L
                assertTrue("Transport must be closed by watchdog", transport.isClosed)
                assertTrue("OutputStream must be closed", fakeOut.isClosed)
                assertTrue("Elapsed time ${elapsedMs}ms should be >= 100ms", elapsedMs >= 100L)
                assertTrue(e.message?.contains("Write deadline of 120ms exceeded") == true)
                assertTrue(e.message?.contains("transport closed by watchdog") == true)
            }
        } finally {
            scheduler.shutdownNow()
        }
    }

    @Test
    fun testReadExactThrowsEOFExceptionOnStreamEnd() {
        val truncatedStream = ByteArrayInputStream(byteArrayOf(0x01, 0x02))
        val buf = ByteArray(6)
        try {
            CargoFraming.readExact(truncatedStream, buf, 0, 6, timeoutMs = 1000L)
            fail("Expected EOFException on truncated stream")
        } catch (e: java.io.EOFException) {
            assertTrue(e.message?.contains("End of stream") == true)
        }
    }

    @Test
    fun testCapacityResultExplicitContract() {
        val success = CapacityResult.Success(TileCapacities(maxActive = 13, maxAllocated = 20))
        val failure = CapacityResult.Failure("GetMaxTileCount timed out")

        assertEquals(13, success.capacities.maxActive)
        assertEquals(20, success.capacities.maxAllocated)
        assertEquals("GetMaxTileCount timed out", failure.reason)
    }

    @Test
    fun testFragmentedBytesDeliveredBeforeDeadlineSucceeds() {
        val sourceBytes = byteArrayOf(0xFE.toByte(), 0xA6.toByte(), 0x00, 0x00, 0x00, 0x00)
        val delayedStream = object : InputStream() {
            var index = 0
            override fun read(): Int {
                if (index >= sourceBytes.size) return -1
                Thread.sleep(10)
                val b = sourceBytes[index].toInt() and 0xFF
                index++
                return b
            }

            override fun read(b: ByteArray, off: Int, len: Int): Int {
                if (index >= sourceBytes.size) return -1
                Thread.sleep(10)
                // Deliver at most 1 byte per call to simulate delayed fragmented stream
                b[off] = sourceBytes[index]
                index++
                return 1
            }
        }

        val destination = ByteArray(6)
        CargoFraming.readExact(delayedStream, destination, 0, 6, timeoutMs = 2000L)
        assertArrayEquals(sourceBytes, destination)
    }

    @Test
    fun testPrepareDescriptorsForBandPreservesBandSuppliedOwnerId() {
        val tileId = UUID.randomUUID()
        val customOwnerId = UUID.fromString("11223344-5566-7788-99aa-bbccddeeff00")

        // Construct 88-byte raw descriptor with specific customOwnerId at byte 72
        val raw = ByteArray(BandTileInstaller.TILE_DATA_SIZE) { 0 }
        tileId.uuidToBytes().copyInto(raw, 0)
        raw[16] = 5 // Initial order index
        customOwnerId.uuidToBytes().copyInto(raw, 72)

        val item = BandTileItem(
            deviceAddress = "00:11:22:33:44:55",
            tileId = tileId,
            name = "Test Tile",
            orderIndex = 0,
            isEnabled = true,
            isBuiltIn = false,
            rawDescriptor = raw
        )

        val prepared = BandTileStripManager.prepareDescriptorsForBand(listOf(item))
        assertEquals(1, prepared.size)
        val preparedDescriptor = prepared[0]

        // Verify orderIndex at byte 16 was updated to 0
        assertEquals(0.toByte(), preparedDescriptor[16])

        // Verify owner ID at byte 72 was strictly PRESERVED and not overwritten with APP_ID
        val preservedOwnerBytes = preparedDescriptor.copyOfRange(72, 88)
        val preservedOwner = preservedOwnerBytes.bytesToUuid()
        assertEquals(customOwnerId, preservedOwner)
    }

    @Test
    fun testRegisterAppPadsEachIconToFixed1024ByteSlot() {
        val tileId = UUID.fromString("11223344-5566-7788-99aa-bbccddeeff00")
        // Two deliberately short RLE blobs to prove padding happens
        val iconA = ByteArray(6).also { it[1] = 48; it[3] = 48; it[5] = 6 }
        val iconB = ByteArray(20) { 0x33.toByte() }.also { it[4] = 0; it[5] = 20 }

        val packet = BandTileInstaller.buildRegisterAppPacket(tileId, listOf(iconA, iconB))

        // dataLength lives at header bytes 4..7 (little-endian) and must equal 20 + 1024 * iconCount,
        // matching RegisterTileIcons: dataSize = 20; dataSize += pooledBuffer.Length (1024) per icon.
        val expectedDataLength = 20 + 2 * BandTileInstaller.ICON_SLOT_SIZE
        val dataLength = (packet[4].toInt() and 0xFF) or
                ((packet[5].toInt() and 0xFF) shl 8) or
                ((packet[6].toInt() and 0xFF) shl 16) or
                ((packet[7].toInt() and 0xFF) shl 24)
        assertEquals(expectedDataLength, dataLength)

        // Total wire bytes = 8-byte header (no arguments) + data stage
        assertEquals(8 + expectedDataLength, packet.size)

        // Data stage layout: [16B tileId][4B count=2][1024B slot A][1024B slot B]
        val dataStage = packet.copyOfRange(8, packet.size)
        assertArrayEquals(tileId.uuidToBytes(), dataStage.copyOfRange(0, 16))
        assertEquals(2, (dataStage[16].toInt() and 0xFF) or ((dataStage[17].toInt() and 0xFF) shl 8))

        // Slot A: real RLE bytes followed by zero padding up to 1024
        val slotA = dataStage.copyOfRange(20, 20 + BandTileInstaller.ICON_SLOT_SIZE)
        assertArrayEquals(iconA, slotA.copyOfRange(0, iconA.size))
        assertTrue("Slot A padding must be zero-filled", slotA.drop(iconA.size).all { it == 0.toByte() })

        // Slot B begins exactly at 20 + 1024, proving slots are fixed-width not packed
        val slotB = dataStage.copyOfRange(
            20 + BandTileInstaller.ICON_SLOT_SIZE,
            20 + 2 * BandTileInstaller.ICON_SLOT_SIZE
        )
        assertArrayEquals(iconB, slotB.copyOfRange(0, iconB.size))
        assertTrue("Slot B padding must be zero-filled", slotB.drop(iconB.size).all { it == 0.toByte() })
    }

    @Test
    fun testPadIconToSlotRejectsOversizedAndUndersizedBlobs() {
        // Exactly slot size is returned unchanged
        val exact = ByteArray(BandTileInstaller.ICON_SLOT_SIZE) { 0x7F }
        assertSame(exact, BandTileInstaller.padIconToSlot(exact))

        try {
            BandTileInstaller.padIconToSlot(ByteArray(5))
            fail("Expected IllegalArgumentException for blob smaller than the 6-byte RLE header")
        } catch (e: IllegalArgumentException) {
            assertTrue(e.message?.contains("must be between 6 and 1024") == true)
        }

        try {
            BandTileInstaller.padIconToSlot(ByteArray(BandTileInstaller.ICON_SLOT_SIZE + 1))
            fail("Expected IllegalArgumentException for blob larger than one icon slot")
        } catch (e: IllegalArgumentException) {
            assertTrue(e.message?.contains("must be between 6 and 1024") == true)
        }
    }

    @Test
    fun testDynamicStrappsRequireRegistrationWhileRomTilesDoNot() {
        val golfId = BuiltInTile.Golf.uuid
        val hikeId = BuiltInTile.Hike.uuid

        // All 24 stock tiles (including Golf and Hike on Band 2) are native firmware stock tiles.
        // They are managed purely by presence or omission in InstalledAppList_Set.
        // Invoking DynamicApp_RemoveApp on them causes FireballAppsManagementAppIdNotFound (0xA0D30003).
        assertTrue(BandTileStripManager.isManagedStockTile(golfId))
        assertTrue(BandTileStripManager.isManagedStockTile(hikeId))
        assertTrue(BandTileStripManager.isKnownNativeTile(golfId))
        assertTrue(BandTileStripManager.isKnownNativeTile(hikeId))
        assertFalse(BandTileStripManager.requiresDynamicAppRegistration(golfId))
        assertFalse(BandTileStripManager.requiresDynamicAppRegistration(hikeId))

        // Firmware stock tiles are exempt from DynamicApp_* entirely
        assertFalse(BandTileStripManager.requiresDynamicAppRegistration(BuiltInTile.Messages.uuid))
        assertFalse(BandTileStripManager.requiresDynamicAppRegistration(BuiltInTile.Starbucks.uuid))

        // User-created custom tiles always require registration
        val customId = UUID.randomUUID()
        assertTrue(BandTileStripManager.requiresDynamicAppRegistration(customId))

        // All 24 stock tiles are exempt, and they are precisely the isKnownNativeTile / isManagedStockTile set
        val exempt = BuiltInTile.entries.filter { !BandTileStripManager.requiresDynamicAppRegistration(it.uuid) }
        assertEquals(24, exempt.size)
        assertTrue(exempt.all { it.isKnownNativeTile })

        // A strip sync toggling Golf, Hike, Messages, and a custom tile off must only unregister the custom tile,
        // while leaving all stock tiles exempt from DynamicApp_RemoveApp
        val removedCandidates = listOf(golfId, hikeId, BuiltInTile.Messages.uuid, customId)
        val strappsToUnregister = removedCandidates.filter { id ->
            BandTileStripManager.requiresDynamicAppRegistration(id)
        }
        assertEquals(1, strappsToUnregister.size)
        assertFalse(strappsToUnregister.contains(golfId))
        assertFalse(strappsToUnregister.contains(hikeId))
        assertFalse(strappsToUnregister.contains(BuiltInTile.Messages.uuid))
        assertTrue(strappsToUnregister.contains(customId))
    }

    @Test
    fun batteryGaugeStreamSampleParsedCorrectly() {
        // BatteryGauge sample: 4 bytes header [type=38, missed=0, sizeLo=5, sizeHi=0]
        // followed by 5 bytes payload [pct=85, voltLo=0x12, voltHi=0x10, alertLo=0, alertHi=0]
        val rawBuffer = byteArrayOf(
            38.toByte(), 0.toByte(), 5.toByte(), 0.toByte(),
            85.toByte(), 0x12.toByte(), 0x10.toByte(), 0.toByte(), 0.toByte()
        )
        val samples = SensorReadingParser.parseStreamSamples(rawBuffer)
        assertEquals(1, samples.size)
        assertEquals(BandSensor.BatteryGauge, samples[0].first)
        val batteryInfo = samples[0].second as? BatteryInfo
        assertNotNull(batteryInfo)
        assertEquals(85, batteryInfo?.percent)
    }

    @Test
    fun testParseRunStatistics() {
        val buf = ByteArray(50)
        val now = BandTimeUtil.nowTicks()
        int64le(now).copyInto(buf, 0)
        int16le(1).copyInto(buf, 8) // version
        int32le(1800).copyInto(buf, 10) // duration seconds
        int32le(500000).copyInto(buf, 14) // 500000 cm = 5000 meters
        int32le(360).copyInto(buf, 18) // pace
        int32le(120000).copyInto(buf, 22) // best split
        int32le(350).copyInto(buf, 26) // calories
        int32le(145).copyInto(buf, 30) // avg hr
        int32le(172).copyInto(buf, 34) // max hr
        int64le(now + 18000000000L).copyInto(buf, 38) // end time
        int32le(2).copyInto(buf, 46) // feeling

        val stats = parseRunStatistics(buf)
        assertNotNull(stats)
        assertEquals(1800L, stats?.durationSeconds)
        assertEquals(5000.0, stats?.distanceMeters ?: 0.0, 0.01)
        assertEquals(350L, stats?.calories)
        assertEquals(145L, stats?.avgHeartrate)
        assertEquals(172L, stats?.maxHeartrate)
    }

    @Test
    fun testSensorLogParserDecodesWorkoutAndTrackpoints() {
        val stream = java.io.ByteArrayOutputStream()
        val nowTicks = BandTimeUtil.nowTicks()

        // 1. Timestamp (0x00, len 8)
        stream.write(0x00)
        stream.write(8)
        stream.write(int64le(nowTicks))

        // 2. WorkoutMarker Start (0xD0, len 3): Action=1 (Start), Type=4 (Running), Val2=0
        stream.write(0xD0)
        stream.write(3)
        stream.write(byteArrayOf(1, 4, 0))

        // 3. HeartRate (0x80, len 2): bpm=150, accuracy=10
        stream.write(0x80)
        stream.write(2)
        stream.write(byteArrayOf(150.toByte(), 10.toByte()))

        // 4. Waypoint (0x53, len 14): speed=250 (2.5 m/s), lat=476400000, lon=-1221290000, alt=12000
        val wp = ByteArray(14)
        int16le(250).copyInto(wp, 0)
        int32le(476400000).copyInto(wp, 2)
        int32le(-1221290000).copyInto(wp, 6)
        int32le(12000).copyInto(wp, 10)
        stream.write(0x53)
        stream.write(14)
        stream.write(wp)

        // 5. WorkoutMarker End (0xD0, len 3): Action=2 (End), Type=4 (Running), Val2=0
        stream.write(0xD0)
        stream.write(3)
        stream.write(byteArrayOf(2, 4, 0))

        // 6. WorkoutSummary (0xA1, len 54)
        val sum = ByteArray(54)
        int64le(nowTicks).copyInto(sum, 0)
        int32le(120000).copyInto(sum, 10) // durMs = 120s
        int32le(30000).copyInto(sum, 14) // distCm = 300m
        int32le(250).copyInto(sum, 18) // avgSpeed
        int32le(350).copyInto(sum, 22) // maxSpeed
        int32le(45).copyInto(sum, 26) // cals
        int32le(150).copyInto(sum, 30) // avgHr
        int32le(165).copyInto(sum, 34) // maxHr
        stream.write(0xA1)
        stream.write(54)
        stream.write(sum)

        val result = SensorLogParser.parse(stream.toByteArray(), "test_device")
        assertEquals(1, result.workouts.size)
        val workout = result.workouts[0]
        assertEquals("Running", workout.workoutType)
        assertEquals(300.0, workout.distanceMeters, 0.01)
        assertEquals(45, workout.caloriesBurned)
        assertEquals(150, workout.avgHeartRate)
        assertTrue(workout.hasGps)

        val tps = result.trackpoints[workout.sessionId]
        assertNotNull(tps)
        assertTrue((tps?.size ?: 0) >= 2)
    }

    @Test
    fun testTcxExporterGeneratesValidXml() {
        val session = BandWorkoutSessionEntity(
            sessionId = "dev_12345",
            deviceKey = "dev",
            workoutType = "Running",
            startTime = 1729000000000L,
            endTime = 1729001800000L,
            durationSeconds = 1800L,
            distanceMeters = 5000.0,
            caloriesBurned = 350,
            avgHeartRate = 148,
            maxHeartRate = 170,
            avgSpeedMps = 2.77,
            maxSpeedMps = 3.5,
            hasGps = true
        )
        val tps = listOf(
            WorkoutTrackpointEntity(
                sessionId = "dev_12345",
                timestamp = 1729000000000L,
                latitude = 47.64,
                longitude = -122.12,
                altitudeMeters = 100.0,
                heartRateBpm = 140
            ),
            WorkoutTrackpointEntity(
                sessionId = "dev_12345",
                timestamp = 1729000060000L,
                latitude = 47.641,
                longitude = -122.121,
                altitudeMeters = 102.0,
                heartRateBpm = 152
            )
        )

        val xml = TcxExporter.buildTcxXml(session, tps)
        assertTrue(xml.contains("<TrainingCenterDatabase"))
        assertTrue(xml.contains("<Activity Sport=\"Running\">"))
        assertTrue(xml.contains("<TotalTimeSeconds>1800.0</TotalTimeSeconds>"))
        assertTrue(xml.contains("<DistanceMeters>5000.0</DistanceMeters>"))
        assertTrue(xml.contains("<LatitudeDegrees>47.64</LatitudeDegrees>"))
        assertTrue(xml.contains("<HeartRateBpm><Value>140</Value></HeartRateBpm>"))
    }

    @Test
    fun testReadCommandResponseShortPayloadsAndStatusMarkerPrefix() {
        val okStatus = byteArrayOf(0xFE.toByte(), 0xA6.toByte(), 0x00, 0x00, 0x00, 0x00)

        // 1-byte payload
        val (p1, s1) = CargoFraming.readCommandResponse(
            ByteArrayInputStream(byteArrayOf(0x01) + okStatus),
            expectedResponseLength = 1
        )
        assertArrayEquals(byteArrayOf(0x01), p1)
        assertEquals(0, s1)

        // 2-byte payload that happens to equal 0xFE, 0xA6
        val payload2 = byteArrayOf(0xFE.toByte(), 0xA6.toByte())
        val (p2, s2) = CargoFraming.readCommandResponse(
            ByteArrayInputStream(payload2 + okStatus),
            expectedResponseLength = 2
        )
        assertArrayEquals(payload2, p2)
        assertEquals(0, s2)

        // 4-byte payload starting with 0xFE, 0xA6
        val payload4 = byteArrayOf(0xFE.toByte(), 0xA6.toByte(), 0x12, 0x34)
        val (p4, s4) = CargoFraming.readCommandResponse(
            ByteArrayInputStream(payload4 + okStatus),
            expectedResponseLength = 4
        )
        assertArrayEquals(payload4, p4)
        assertEquals(0, s4)

        // Early 6-byte error status without payload
        val errStatus = byteArrayOf(0xFE.toByte(), 0xA6.toByte(), 0x00, 0x00, 0xCE.toByte(), 0xA0.toByte())
        val (pErr, sErr) = CargoFraming.readCommandResponse(
            ByteArrayInputStream(errStatus),
            expectedResponseLength = 4
        )
        assertEquals(0, pErr.size)
        assertEquals(0xA0CE0000.toInt(), sErr)
    }

    @Test
    fun testReadCommandResponseToStreamMultiChunkAndEarlyError() {
        val okStatus = byteArrayOf(0xFE.toByte(), 0xA6.toByte(), 0x00, 0x00, 0x00, 0x00)
        val payload = ByteArray(96 * 1024 + 13) { (it % 251).toByte() }
        val out = java.io.ByteArrayOutputStream()
        var lastReported = 0L
        val (written, status) = CargoFraming.readCommandResponseToStream(
            inputStream = ByteArrayInputStream(payload + okStatus),
            expectedResponseLength = payload.size.toLong(),
            outputStream = out,
            onProgress = { read, _ -> lastReported = read }
        )
        assertEquals(payload.size.toLong(), written)
        assertEquals(payload.size.toLong(), lastReported)
        assertEquals(0, status)
        assertArrayEquals(payload, out.toByteArray())

        // Early Band error abort (e.g. 0xA08C0018) with no payload
        val errStatus = byteArrayOf(0xFE.toByte(), 0xA6.toByte(), 0x18, 0x00, 0x8C.toByte(), 0xA0.toByte())
        val errOut = java.io.ByteArrayOutputStream()
        val (errWritten, errCode) = CargoFraming.readCommandResponseToStream(
            inputStream = ByteArrayInputStream(errStatus),
            expectedResponseLength = 5L * 1024 * 1024,
            outputStream = errOut
        )
        assertEquals(0L, errWritten)
        assertEquals(0, errOut.size())
        assertEquals(0xA08C0018.toInt(), errCode)
    }
}


