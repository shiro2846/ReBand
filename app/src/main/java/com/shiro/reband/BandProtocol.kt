/**
 * Microsoft Band 2 — Protocol & Extended UUIDs
 * ============================================
 * Ported from msband-py:
 *   src/msband/protocol/zippy.py    → Zippy BLE protocol UUIDs + packet structs
 *   src/msband/protocol/__init__.py → Protocol interface, APP_ID
 *
 * The Band 2 uses the "Zippy" protocol on top of BLE GATT for reliable
 * command/response communication. This differs from the simple
 * notification-subscribe approach in the base BLE client.
 *
 * Key concepts:
 *   - APP_ID: the application GUID used to authenticate with the Band
 *   - Zippy LOCK: must be acquired before sending commands, released after
 *   - Zippy Control: manages packet framing and acknowledgements
 *   - Zippy RX/TX buffers: fragmented bulk data transfer
 *   - PUSH2 / PUSH: alternative notification-only services
 *
 * For a write-capable client, use COMMAND_SERVICE (a502ca98-...) with
 * write requests for commands and listen on PUSH_SERVICE (0bad7fcc-...)
 * for responses.
 */
package com.shiro.reband

import java.util.UUID

object BandAppId {
    val APP_ID: UUID = UUID.fromString("12bb15c4-1c72-4db5-8fef-f53b6818c50b")
}

data class ZippyControlPacket(
    val length: Int
) {
    fun toBytes(): ByteArray {
        return byteArrayOf(0xE0.toByte()) + int16le(length)
    }

    companion object {
        fun parse(raw: ByteArray): ZippyControlPacket? {
            // Fixed byte sign extension comparison
            if (raw.size < 3 || (raw[0].toInt() and 0xFF) != 0xE0) return null
            val len = (raw[1].toInt() and 0xFF) or ((raw[2].toInt() and 0xFF) shl 8)
            return ZippyControlPacket(len)
        }
    }
}

data class ZippyLockPacket(
    val appId: UUID,
    val acquire: Boolean
) {
    fun toBytes(): ByteArray {
        val appIdBytes = appId.uuidToBytes()
        val lockValue = if (acquire) 1 else 0
        return appIdBytes + int32le(lockValue)
    }

    companion object {
        fun parse(raw: ByteArray): ZippyLockPacket? {
            if (raw.size < 20) return null
            val appId = raw.copyOfRange(0, 16).bytesToUuid()
            val lockVal = (raw[16].toInt() and 0xFF) or
                    ((raw[17].toInt() and 0xFF) shl 8) or
                    ((raw[18].toInt() and 0xFF) shl 16) or
                    ((raw[19].toInt() and 0xFF) shl 24)
            return ZippyLockPacket(appId, lockVal != 0)
        }
    }
}

fun ByteArray.fragments(maxSize: Int): List<ByteArray> {
    val result = mutableListOf<ByteArray>()
    var offset = 0
    var fragmentId = 0
    while (offset < size) {
        val chunk = copyOfRange(offset, (offset + maxSize).coerceAtMost(size))
        result.add(byteArrayOf(fragmentId.toByte(), chunk.size.toByte()) + chunk)
        offset += maxSize
        fragmentId++
    }
    return result
}

fun UUID.uuidToBytes(): ByteArray {
    val bb = java.nio.ByteBuffer.allocate(16)
    bb.putLong(this.mostSignificantBits)
    bb.putLong(this.leastSignificantBits)
    val u = bb.array()
    val g = ByteArray(16)
    // Data1 (uint32 LE)
    g[0] = u[3]
    g[1] = u[2]
    g[2] = u[1]
    g[3] = u[0]
    // Data2 (uint16 LE)
    g[4] = u[5]
    g[5] = u[4]
    // Data3 (uint16 LE)
    g[6] = u[7]
    g[7] = u[6]
    // Data4 (8 bytes Big-Endian)
    System.arraycopy(u, 8, g, 8, 8)
    return g
}

fun ByteArray.bytesToUuid(): UUID {
    if (size < 16) return UUID(0L, 0L)
    val u = ByteArray(16)
    // Data1
    u[0] = this[3]
    u[1] = this[2]
    u[2] = this[1]
    u[3] = this[0]
    // Data2
    u[4] = this[5]
    u[5] = this[4]
    // Data3
    u[6] = this[7]
    u[7] = this[6]
    // Data4
    System.arraycopy(this, 8, u, 8, 8)
    val bb = java.nio.ByteBuffer.wrap(u)
    return UUID(bb.long, bb.long)
}