package com.shiro.reband

import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.security.MessageDigest
import java.util.UUID
import java.util.concurrent.ExecutionException
import java.util.concurrent.Executor
import java.util.concurrent.FutureTask
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Pure business logic and constants for BandHub IPC and data normalization.
 */
object BandHubLogic {

    internal fun sensorForId(id: Int): BandSensor? = when (id) {
        1, 16 -> BandSensor.HeartRate
        2, 19, 109 -> BandSensor.Pedometer
        3, 46, 107 -> BandSensor.Calories1S
        4, 35 -> BandSensor.DeviceContact
        13, 108 -> BandSensor.Distance
        14, 38 -> BandSensor.BatteryGauge
        15, 113 -> BandSensor.Gsr
        20 -> BandSensor.SkinTemperature
        21, 111 -> BandSensor.UV
        58 -> BandSensor.Barometer
        71, 110 -> BandSensor.Elevation
        else -> null
    }

    internal fun rawTileCommandTarget(bytes: ByteArray): UUID? {
        if (bytes.size !in 8..(48 + 0xffff)) return null
        val header = CommandPacket.fromBytes(bytes.copyOf(8)) ?: return null
        if (header.facility != Facility.ModuleNotification || header.transferless) return null
        val buffer = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
        fun u16(offset: Int) = buffer.getShort(offset).toInt() and 0xffff

        return when (header.code) {
            BandCommands.Notification.code -> {
                if (bytes.size < 48 || header.dataLength != bytes.size - 8 ||
                    u16(8) != 101 || u16(26) != bytes.size - 48 ||
                    u16(28) !in 0..4 || u16(46) != 0) return null
                var offset = 48
                while (offset < bytes.size) {
                    if (bytes.size - offset < 6) return null
                    val elemLen = when (u16(offset)) {
                        3001, 3002, 3201, 3202, 3303 -> 6 + u16(offset + 4) * 2
                        3101 -> 6
                        3302, 3304 -> 8
                        13001 -> 6 + u16(offset + 4) * 4
                        else -> return null
                    }
                    if (elemLen > bytes.size - offset) return null
                    offset += elemLen
                }
                if (offset == bytes.size) bytes.copyOfRange(10, 26).bytesToUuid() else null
            }
            BandCommands.NotificationProtoBuf.code -> {
                if (header.dataLength != bytes.size - 12 || bytes.size !in setOf(34, 54) ||
                    u16(8) != header.dataLength || u16(10) != NotificationPBMessageType.TileManagement) return null
                val tileId = bytes.copyOfRange(16, 32).bytesToUuid()
                val expected = if (bytes.size == 34) BandNotificationBuilder.buildClearTilePayload(tileId)
                else BandNotificationBuilder.buildClearPagePayload(tileId, bytes.copyOfRange(36, 52).bytesToUuid())
                if (expected.contentEquals(bytes.copyOfRange(12, bytes.size))) tileId else null
            }
            else -> null
        }
    }

    internal fun canClaimExistingHubTile(
        tileId: UUID,
        existingOwner: UUID?,
        callerOwner: UUID,
        otherKnownOwners: Set<UUID> = emptySet(),
        allowUnclaimedOrphan: Boolean = false
    ): Boolean {
        if (existingOwner == null) return false
        if (BandTileStripManager.isManagedStockTile(tileId) || tileId == BandTileInstaller.MUSIC_TILE_ID) return false
        if (existingOwner == callerOwner ||
            existingOwner == UUID(0L, 0L) ||
            existingOwner == BandAppId.APP_ID
        ) {
            return true
        }
        return allowUnclaimedOrphan && existingOwner !in otherKnownOwners
    }

    internal fun tileOwnerId(packageName: String, certificates: List<ByteArray>): UUID? {
        if (certificates.isEmpty()) return null
        val digest = MessageDigest.getInstance("SHA-256")
        digest.update("BandHub tile owner\n$packageName\n".toByteArray(Charsets.UTF_8))
        val certificateHashes = certificates.map { MessageDigest.getInstance("SHA-256").digest(it).toHexString() }
        certificateHashes.sorted().forEach { digest.update(it.toByteArray(Charsets.US_ASCII)) }
        val result = ByteBuffer.wrap(digest.digest())
        return UUID(result.getLong(), result.getLong())
    }

    internal fun runTileCommand(executor: Executor, timeoutMs: Long, operation: () -> CommandResult): CommandResult {
        val claimed = AtomicBoolean(false)
        val deadline = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(timeoutMs)
        val expired = CommandResult.Failure("Tile command expired before it started")
        val work = FutureTask {
            if (System.nanoTime() - deadline >= 0L || !claimed.compareAndSet(false, true)) expired else operation()
        }
        executor.execute(work)
        return try {
            work.get(timeoutMs, TimeUnit.MILLISECONDS)
        } catch (_: TimeoutException) {
            if (claimed.compareAndSet(false, true)) {
                work.cancel(false)
                expired
            } else {
                CommandResult.Failure("Tile command did not finish before the deadline", outcomeUnknown = true)
            }
        } catch (_: InterruptedException) {
            val canceled = claimed.compareAndSet(false, true)
            if (canceled) work.cancel(false)
            Thread.currentThread().interrupt()
            CommandResult.Failure("Interrupted while waiting for tile command", outcomeUnknown = !canceled)
        } catch (e: ExecutionException) {
            CommandResult.Failure("Tile command could not be completed", outcomeUnknown = true)
        }
    }

    internal fun latestVerifiedSleepScore(sessionsNewestFirst: List<BandSleepSessionEntity>): Int {
        val session = sessionsNewestFirst.firstOrNull(::isVerifiedSleepSession) ?: return -1
        return estimatedSleepScore(session.timeAsleepSeconds, session.durationSeconds, session.sleepEfficiency, session.timesWokeUp) ?: -1
    }

    // Bundle keys matching Microsoft Band SDK Section 5.3 specifications
    const val KEY_HEART_RATE = "heartRate"
    const val KEY_HEART_RATE_QUALITY = "quality"
    const val KEY_TOTAL_STEPS = "totalSteps"
    const val KEY_SESSION_STEPS = "sessionSteps"
    const val KEY_CALORIES = "calories"
    const val KEY_CONTACT = "contact"

    // Section 9.1 Intent Action & Extra constants
    const val ACTION_TILE_BUTTON_PRESSED = "com.microsoft.band.action.ACTION_TILE_BUTTON_PRESSED"
    const val ACTION_TILE_OPENED = "com.microsoft.band.action.ACTION_TILE_OPENED"
    const val ACTION_TILE_CLOSED = "com.microsoft.band.action.ACTION_TILE_CLOSED"

    const val EXTRA_TILE_ID = "com.microsoft.band.extra.TILE_ID"
    const val EXTRA_PAGE_ID = "com.microsoft.band.extra.PAGE_ID"
    const val EXTRA_BUTTON_ID = "com.microsoft.band.extra.BUTTON_ID"
    const val EXTRA_TIMESTAMP = "com.microsoft.band.extra.TIMESTAMP"

    /**
     * Calculates the normalized session steps given the lifetime cumulative step count
     * and the cached session baseline.
     *
     * @param totalLifetimeSteps Current cumulative total steps reported by the Band
     * @param baseline Current baseline counter, or null if uninitialized
     * @return Pair of (updatedBaseline, sessionSteps)
     */
    fun calculateSessionSteps(totalLifetimeSteps: Long, baseline: Long?): Pair<Long, Long> {
        val currentBaseline = when {
            baseline == null -> totalLifetimeSteps
            totalLifetimeSteps < baseline -> totalLifetimeSteps // Counter reset or wrap-around
            else -> baseline
        }
        val sessionSteps = (totalLifetimeSteps - currentBaseline).coerceAtLeast(0L)
        return Pair(currentBaseline, sessionSteps)
    }
}
