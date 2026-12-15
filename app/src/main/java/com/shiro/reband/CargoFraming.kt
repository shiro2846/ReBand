package com.shiro.reband

import android.util.Log
import java.io.EOFException
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.net.SocketTimeoutException
import java.util.concurrent.ScheduledExecutorService
import java.util.concurrent.TimeUnit

/**
 * Command deadline watchdog that encapsulates a single RFCOMM transaction.
 * Closes the underlying socket/transport if the deadline is exceeded,
 * unblocking any stuck read() or write() call.
 */
class SocketTransactionWatchdog(
    private val target: AutoCloseable?,
    val timeoutMs: Long,
    scheduler: ScheduledExecutorService,
    private val onTimeout: (() -> Unit)? = null
) : AutoCloseable {
    @Volatile
    private var timedOut = false
    private val future = scheduler.schedule({
        timedOut = true
        onTimeout?.invoke()
        try { target?.close() } catch (_: Exception) {}
    }, timeoutMs, TimeUnit.MILLISECONDS)

    fun hasTimedOut(): Boolean = timedOut

    override fun close() {
        future.cancel(false)
    }
}

/**
 * Stall-based watchdog for long streaming RFCOMM transfers (such as multi-megabyte logger captures).
 * Closes [target] only if no bytes arrive for [stallTimeoutMs], allowing healthy large transfers
 * to complete without tripping a short fixed wall-clock deadline.
 */
class SocketActivityWatchdog(
    private val target: AutoCloseable?,
    val stallTimeoutMs: Long,
    scheduler: ScheduledExecutorService,
    private val onTimeout: (() -> Unit)? = null
) : AutoCloseable {
    @Volatile
    private var timedOut = false
    @Volatile
    private var lastActivityNano = System.nanoTime()

    private val checkIntervalMs = minOf(2_000L, maxOf(250L, stallTimeoutMs / 4L))
    private val future = scheduler.scheduleAtFixedRate({
        val idleMs = (System.nanoTime() - lastActivityNano) / 1_000_000L
        if (idleMs >= stallTimeoutMs && !timedOut) {
            timedOut = true
            onTimeout?.invoke()
            try { target?.close() } catch (_: Exception) {}
        }
    }, checkIntervalMs, checkIntervalMs, TimeUnit.MILLISECONDS)

    fun markActivity() {
        lastActivityNano = System.nanoTime()
    }

    fun hasTimedOut(): Boolean = timedOut

    override fun close() {
        future.cancel(false)
    }
}

/**
 * Cargo framing mode matching decompiled Microsoft Band SDK / CargoStreamWriter behavior.
 *
 * Both modes prepend a 1-byte packet size (8 + argBufSize) before the header on Bluetooth,
 * matching CargoStreamWriter.WriteCommandPacket(prependPacketSize=true) and the CargoCommandBT
 * struct in the official SDK. USB transport omits this prefix (prependPacketSize=false).
 *
 * PREFIXED_COMMAND:
 * Used for commands with NO outbound data stage (e.g. ProtocolWrite, ProtocolWriteWithArgs,
 * ProtocolRead expecting response data).
 *
 * COMMAND_WITH_DATA_STAGE:
 * Used for commands WITH an outbound data stage (e.g. ProtocolWriteWithData, ProtocolBeginWrite,
 * InstalledAppList_Set, DynamicApp_RegisterApp, DynamicApp_RemoveApp).
 */
enum class CargoFrameMode {
    PREFIXED_COMMAND,
    COMMAND_WITH_DATA_STAGE
}

/**
 * Firm active and allocated tile capacities reported by Band firmware.
 */
data class TileCapacities(
    val maxActive: Int,
    val maxAllocated: Int
)

/**
 * Result of querying Band tile strip capacities. Query failures must be represented explicitly;
 * never substitute guessed pairs (such as 13/15 or 13/20).
 */
sealed interface CapacityResult {
    data class Success(
        val capacities: TileCapacities
    ) : CapacityResult

    data class Failure(
        val reason: String
    ) : CapacityResult
}

/**
 * Explicit connection lifecycle states for Microsoft Band RFCOMM transport.
 * Protocol and capability readiness are prerequisites for tile operations.
 */
enum class BandConnectionState {
    DISCONNECTED,
    CONNECTING,
    HANDSHAKING,
    READY,
    DEGRADED,
    RECOVERING,
    RECONCILING,
    DISCONNECTING
}

object CargoFraming {
    private const val TAG = "CargoFraming"

    /**
     * Writes a command packet according to official Cargo wire framing rules.
     */
    fun writeCargoCommand(
        out: OutputStream,
        header: ByteArray,
        dataStage: ByteArray,
        mode: CargoFrameMode
    ) {
        when (mode) {
            CargoFrameMode.PREFIXED_COMMAND -> {
                require(dataStage.isEmpty()) { "PREFIXED_COMMAND cannot have outbound dataStage" }
                require(header.size in 8..255) { "Header size ${header.size} must be in 8..255" }
            }
            CargoFrameMode.COMMAND_WITH_DATA_STAGE -> {
                require(dataStage.isNotEmpty()) { "COMMAND_WITH_DATA_STAGE must have outbound dataStage" }
                require(header.size in 8..255) { "Header size ${header.size} must be in 8..255" }
            }
        }
        // Write the 1-byte length prefix and command header in one buffer so unbuffered
        // BluetoothSocket streams never split the length byte into its own RFCOMM frame.
        val framedHeader = ByteArray(1 + header.size)
        framedHeader[0] = header.size.toByte()
        System.arraycopy(header, 0, framedHeader, 1, header.size)
        out.write(framedHeader)
        if (dataStage.isNotEmpty()) {
            out.write(dataStage)
        }
        out.flush()
    }

    /**
     * Reads and strictly validates the 6-byte status packet returned after each RFCOMM command.
     * Status header must strictly match 0xFE, 0xA6 (42750 / 0xA6FE little-endian).
     * Does NOT scan forward or drain bytes if a mismatch occurs.
     * Throws IOException immediately on invalid marker or stream end.
     */
    fun parseStatusPacket(
        inputStream: InputStream,
        timeoutMs: Long = 5000L
    ): Int {
        val statusBytes = ByteArray(6)
        readExact(inputStream, statusBytes, 0, 6, timeoutMs = timeoutMs)
        val marker0 = statusBytes[0].toInt() and 0xFF
        val marker1 = statusBytes[1].toInt() and 0xFF
        if (marker0 != 0xFE || marker1 != 0xA6) {
            throw IOException(
                "Invalid status packet marker: expected [0xFE, 0xA6] but got [0x%02X, 0x%02X] (raw: %s)"
                    .format(marker0, marker1, statusBytes.toHexString())
            )
        }
        val statusCode = (statusBytes[2].toInt() and 0xFF) or
                ((statusBytes[3].toInt() and 0xFF) shl 8) or
                ((statusBytes[4].toInt() and 0xFF) shl 16) or
                ((statusBytes[5].toInt() and 0xFF) shl 24)
        return statusCode
    }

    /**
     * Reads exactly [length] bytes into [buffer] starting at [offset] within [timeoutMs].
     * Uses blocking reads without InputStream.available() polling.
     * Uses monotonic System.nanoTime() for deadline tracking.
     * Throws [EOFException] immediately on end of stream.
     * Throws [SocketTimeoutException] if the deadline is exceeded before reading [length] bytes.
     */
    fun readExact(
        inputStream: InputStream,
        buffer: ByteArray,
        offset: Int,
        length: Int,
        timeoutMs: Long = 10000L
    ) {
        var totalRead = 0
        val deadlineNano = System.nanoTime() + timeoutMs * 1_000_000L
        while (totalRead < length) {
            val remaining = length - totalRead
            if (System.nanoTime() > deadlineNano) {
                throw SocketTimeoutException(
                    "Timed out reading $length bytes after ${timeoutMs}ms (read $totalRead bytes)"
                )
            }
            val count = try {
                inputStream.read(buffer, offset + totalRead, remaining)
            } catch (error: IOException) {
                val message = "Read failed after $totalRead of $length bytes: ${error.message}"
                if (error is SocketTimeoutException) {
                    throw SocketTimeoutException(message).apply { initCause(error) }
                }
                throw IOException(message, error)
            }
            if (count < 0) {
                throw EOFException("End of stream while reading $length bytes (read $totalRead bytes)")
            }
            if (count > 0) {
                totalRead += count
            }
        }
    }

    /**
     * Reads a command response from the Band, properly handling commands that expect a response payload.
     *
     * In the Microsoft Band Cargo protocol:
     * - Successful response: [expectedResponseLength bytes of payload] + [6-byte status packet (0xFE, 0xA6, 0x00000000)].
     * - Error response: If the Band firmware encounters an error (such as PersistedStatisticsNotInitialized 0xA0CE0000),
     *   it does NOT send a payload. It sends ONLY the 6-byte status packet [0xFE, 0xA6, errorCode].
     *
     * If the client blindly calls readExact(expectedResponseLength) when an error occurred, it reads 6 bytes and blocks
     * indefinitely waiting for the remaining bytes that will never arrive, causing a 15-second RFCOMM timeout and session drop.
     *
     * This function detects whether the first bytes arriving are a standalone status packet.
     */
    fun readCommandResponse(
        inputStream: InputStream,
        expectedResponseLength: Int,
        timeoutMs: Long = 10000L
    ): Pair<ByteArray, Int> {
        if (expectedResponseLength <= 0) {
            val status = parseStatusPacket(inputStream, timeoutMs = timeoutMs)
            return ByteArray(0) to status
        }

        // Read the first 2 bytes to inspect the response header
        val header2 = ByteArray(2)
        readExact(inputStream, header2, 0, 2, timeoutMs = timeoutMs)

        val marker0 = header2[0].toInt() and 0xFF
        val marker1 = header2[1].toInt() and 0xFF

        // Check if this begins with the Cargo Status Packet marker 0xA6FE (0xFE, 0xA6)
        if (marker0 == 0xFE && marker1 == 0xA6) {
            val statusRemainder = ByteArray(4)
            readExact(inputStream, statusRemainder, 0, 4, timeoutMs = timeoutMs)
            val statusCode = (statusRemainder[0].toInt() and 0xFF) or
                    ((statusRemainder[1].toInt() and 0xFF) shl 8) or
                    ((statusRemainder[2].toInt() and 0xFF) shl 16) or
                    ((statusRemainder[3].toInt() and 0xFF) shl 24)

            val firstSix = ByteArray(6)
            header2.copyInto(firstSix, 0)
            statusRemainder.copyInto(firstSix, 2)

            // For short payloads (2..4 bytes) starting with [0xFE, 0xA6], the real trailing status
            // marker [0xFE, 0xA6] already sits inside firstSix at offset expectedResponseLength.
            val hasEmbeddedStatusMarker = expectedResponseLength in 2..4 &&
                (firstSix[expectedResponseLength].toInt() and 0xFF) == 0xFE &&
                (firstSix[expectedResponseLength + 1].toInt() and 0xFF) == 0xA6

            val isSevereError = (statusCode.toLong() and 0x80000000L) != 0L
            if (!hasEmbeddedStatusMarker && (isSevereError || expectedResponseLength == 6)) {
                // The Band aborted and returned an error status without payload
                return ByteArray(0) to statusCode
            }

            // Rare case: legitimate payload begins with [0xFE, 0xA6].
            if (expectedResponseLength < 6) {
                val fullPayload = firstSix.copyOf(expectedResponseLength)
                val statusBytes = ByteArray(6)
                val carried = 6 - expectedResponseLength
                firstSix.copyInto(statusBytes, 0, expectedResponseLength, 6)
                readExact(inputStream, statusBytes, carried, expectedResponseLength, timeoutMs = timeoutMs)
                return fullPayload to parseStatusBytes(statusBytes)
            }

            val fullPayload = ByteArray(expectedResponseLength)
            firstSix.copyInto(fullPayload, 0)
            readExact(inputStream, fullPayload, 6, expectedResponseLength - 6, timeoutMs = timeoutMs)
            val trailingStatus = parseStatusPacket(inputStream, timeoutMs = timeoutMs)
            return fullPayload to trailingStatus
        }

        // Normal payload flow: the bytes read are the start of the payload data
        if (expectedResponseLength == 1) {
            val statusBytes = ByteArray(6)
            statusBytes[0] = header2[1]
            readExact(inputStream, statusBytes, 1, 5, timeoutMs = timeoutMs)
            return byteArrayOf(header2[0]) to parseStatusBytes(statusBytes)
        }

        val payload = ByteArray(expectedResponseLength)
        payload[0] = header2[0]
        payload[1] = header2[1]
        if (expectedResponseLength > 2) {
            readExact(inputStream, payload, 2, expectedResponseLength - 2, timeoutMs = timeoutMs)
        }
        val status = parseStatusPacket(inputStream, timeoutMs = timeoutMs)
        return payload to status
    }

    /**
     * Streams a large Cargo response payload directly into [outputStream] using a fixed 32 KiB buffer
     * while preserving early-abort `0xFE 0xA6` error detection and trailing status validation.
     * Returns `(bytesWritten, statusCode)`.
     */
    fun readCommandResponseToStream(
        inputStream: InputStream,
        expectedResponseLength: Long,
        outputStream: OutputStream,
        stallTimeoutMs: Long = 20_000L,
        onActivity: () -> Unit = {},
        onProgress: (bytesRead: Long, totalBytes: Long) -> Unit = { _, _ -> }
    ): Pair<Long, Int> {
        if (expectedResponseLength <= 0L) {
            val status = parseStatusPacket(inputStream, timeoutMs = stallTimeoutMs)
            onActivity()
            return 0L to status
        }

        val header2 = ByteArray(2)
        readExact(inputStream, header2, 0, 2, timeoutMs = stallTimeoutMs)
        onActivity()

        val marker0 = header2[0].toInt() and 0xFF
        val marker1 = header2[1].toInt() and 0xFF
        var written = 0L

        if (marker0 == 0xFE && marker1 == 0xA6) {
            val statusRemainder = ByteArray(4)
            readExact(inputStream, statusRemainder, 0, 4, timeoutMs = stallTimeoutMs)
            onActivity()
            val statusCode = (statusRemainder[0].toInt() and 0xFF) or
                    ((statusRemainder[1].toInt() and 0xFF) shl 8) or
                    ((statusRemainder[2].toInt() and 0xFF) shl 16) or
                    ((statusRemainder[3].toInt() and 0xFF) shl 24)

            val firstSix = ByteArray(6)
            header2.copyInto(firstSix, 0)
            statusRemainder.copyInto(firstSix, 2)

            val hasEmbeddedStatusMarker = expectedResponseLength in 2L..4L &&
                (firstSix[expectedResponseLength.toInt()].toInt() and 0xFF) == 0xFE &&
                (firstSix[expectedResponseLength.toInt() + 1].toInt() and 0xFF) == 0xA6

            val isSevereError = (statusCode.toLong() and 0x80000000L) != 0L
            if (!hasEmbeddedStatusMarker && (isSevereError || expectedResponseLength == 6L)) {
                return 0L to statusCode
            }

            if (expectedResponseLength < 6L) {
                val len = expectedResponseLength.toInt()
                outputStream.write(firstSix, 0, len)
                written = expectedResponseLength
                onProgress(written, expectedResponseLength)
                val statusBytes = ByteArray(6)
                val carried = 6 - len
                firstSix.copyInto(statusBytes, 0, len, 6)
                readExact(inputStream, statusBytes, carried, len, timeoutMs = stallTimeoutMs)
                onActivity()
                return written to parseStatusBytes(statusBytes)
            }

            outputStream.write(firstSix, 0, 6)
            written = 6L
            onProgress(written, expectedResponseLength)
        } else if (expectedResponseLength == 1L) {
            outputStream.write(header2, 0, 1)
            written = 1L
            onProgress(written, expectedResponseLength)
            val statusBytes = ByteArray(6)
            statusBytes[0] = header2[1]
            readExact(inputStream, statusBytes, 1, 5, timeoutMs = stallTimeoutMs)
            onActivity()
            return written to parseStatusBytes(statusBytes)
        } else {
            outputStream.write(header2, 0, 2)
            written = 2L
            onProgress(written, expectedResponseLength)
        }

        val buffer = ByteArray(32 * 1024)
        var lastActivityNano = System.nanoTime()
        while (written < expectedResponseLength) {
            val toRead = minOf(buffer.size.toLong(), expectedResponseLength - written).toInt()
            val count = try {
                inputStream.read(buffer, 0, toRead)
            } catch (error: IOException) {
                val message = "Stream read failed after $written of $expectedResponseLength bytes: ${error.message}"
                if (error is SocketTimeoutException) {
                    throw SocketTimeoutException(message).apply { initCause(error) }
                }
                throw IOException(message, error)
            }
            if (count < 0) {
                throw EOFException("End of stream while reading $expectedResponseLength bytes (read $written bytes)")
            }
            if (count > 0) {
                outputStream.write(buffer, 0, count)
                written += count.toLong()
                lastActivityNano = System.nanoTime()
                onActivity()
                onProgress(written, expectedResponseLength)
            } else if ((System.nanoTime() - lastActivityNano) / 1_000_000L >= stallTimeoutMs) {
                throw SocketTimeoutException(
                    "Timed out streaming $expectedResponseLength bytes after ${stallTimeoutMs}ms idle (read $written bytes)"
                )
            }
        }

        val status = parseStatusPacket(inputStream, timeoutMs = stallTimeoutMs)
        onActivity()
        return written to status
    }

    private fun parseStatusBytes(statusBytes: ByteArray): Int {
        val marker0 = statusBytes[0].toInt() and 0xFF
        val marker1 = statusBytes[1].toInt() and 0xFF
        if (marker0 != 0xFE || marker1 != 0xA6) {
            throw IOException(
                "Invalid status packet marker: expected [0xFE, 0xA6] but got [0x%02X, 0x%02X] (raw: %s)"
                    .format(marker0, marker1, statusBytes.toHexString())
            )
        }
        return (statusBytes[2].toInt() and 0xFF) or
                ((statusBytes[3].toInt() and 0xFF) shl 8) or
                ((statusBytes[4].toInt() and 0xFF) shl 16) or
                ((statusBytes[5].toInt() and 0xFF) shl 24)
    }
}
