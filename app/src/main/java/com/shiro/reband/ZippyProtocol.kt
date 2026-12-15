/**
 * Microsoft Band 2 — Zippy Protocol Implementation
 * =================================================
 * Ported from msband-py: src/msband/protocol/zippy.py
 *
 * The "Zippy" protocol sits on top of BLE GATT and provides:
 *   1. Exclusive lock acquisition (APP_ID-based)
 *   2. Packet fragmentation for payloads > MTU
 *   3. Control channel signaling (length announcement)
 *   4. Response reassembly from fragmented TX notifications
 *   5. Buffer management via watermark characteristics
 *
 * Lifecycle for a typical command:
 *   1. Acquire lock (write to LOCK char)
 *   2. Write control packet (total length) to RX_CONTROL
 *   3. Write fragmented data to RX1/RX2
 *   4. Wait for response fragments on TX1/TX2
 *   5. Reassemble response, dispatch
 *   6. Release lock
 *
 * If the Zippy characteristics are not available (e.g., the Band
 * exposes only basic GATT), we fall back to simple characteristic writes.
 */
package com.shiro.reband

import android.bluetooth.BluetoothGatt
import android.bluetooth.BluetoothGattCharacteristic
import android.bluetooth.BluetoothGattDescriptor
import android.os.Handler
import android.os.Looper
import android.util.Log
import java.util.UUID
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.atomic.AtomicBoolean

/**
 * State of the Zippy lock.
 */
enum class ZippyLockState {
    UNLOCKED,
    ACQUIRING,
    LOCKED,
    RELEASING
}

/**
 * Manages the Zippy protocol layer over BLE GATT.
 *
 * This class handles lock acquisition, packet fragmentation/reassembly,
 * and buffer management for reliable command transport to the Band 2.
 */
class ZippyProtocolManager(
    private val gatt: BluetoothGatt,
    private val onResponseComplete: (ByteArray) -> Unit,
    private val onError: (String) -> Unit
) {
    companion object {
        private const val TAG = "ZippyProtocol"
        private const val LOCK_TIMEOUT_MS = 5_000L
        private const val DEFAULT_MTU = 20
        private const val FRAGMENT_HEADER_SIZE = 2 // [fragmentId:1][chunkLen:1]
    }

    private val mainHandler = Handler(Looper.getMainLooper())

    // ── Characteristics (set during service discovery) ────────────────
    var lockChar: BluetoothGattCharacteristic? = null
    var rxControlChar: BluetoothGattCharacteristic? = null
    var txControlChar: BluetoothGattCharacteristic? = null
    var rx1Char: BluetoothGattCharacteristic? = null
    var rx2Char: BluetoothGattCharacteristic? = null
    var tx1Char: BluetoothGattCharacteristic? = null
    var tx2Char: BluetoothGattCharacteristic? = null
    var rxBufferChar: BluetoothGattCharacteristic? = null
    var txBufferChar: BluetoothGattCharacteristic? = null
    var maxAlignedChar: BluetoothGattCharacteristic? = null
    var errorChar: BluetoothGattCharacteristic? = null

    // ── State ────────────────────────────────────────────────────────
    var lockState = ZippyLockState.UNLOCKED
        private set

    private var maxMtu = DEFAULT_MTU
    private var maxAlignedSize = DEFAULT_MTU

    // Response reassembly
    private val responseBuffer = mutableListOf<ByteArray>()
    @Volatile private var expectedResponseLength = -1
    @Volatile private var totalResponseReceived = 0

    // Command queue
    private val commandQueue = ConcurrentLinkedQueue<PendingZippyCommand>()
    private val isBusy = AtomicBoolean(false)
    @Volatile private var currentCommand: PendingZippyCommand? = null

    /**
     * Whether the Zippy protocol is available (all required characteristics found).
     */
    val isAvailable: Boolean
        get() = lockChar != null && rxControlChar != null && rx1Char != null

    /**
     * Discover and bind Zippy characteristics from the GATT service.
     * Call this during onServicesDiscovered.
     */
    fun discoverCharacteristics(gatt: BluetoothGatt) {
        val svc = gatt.getService(BandUUIDs.COMMAND_SERVICE) ?: return

        lockChar = svc.getCharacteristic(BandUUIDs.ZIPPY_LOCK)
        rxControlChar = svc.getCharacteristic(BandUUIDs.ZIPPY_RX_CONTROL)
        txControlChar = svc.getCharacteristic(BandUUIDs.ZIPPY_TX_CONTROL)
        rx1Char = svc.getCharacteristic(BandUUIDs.ZIPPY_RX1)
        rx2Char = svc.getCharacteristic(BandUUIDs.ZIPPY_RX2)
        tx1Char = svc.getCharacteristic(BandUUIDs.ZIPPY_TX1)
        tx2Char = svc.getCharacteristic(BandUUIDs.ZIPPY_TX2)
        rxBufferChar = svc.getCharacteristic(BandUUIDs.ZIPPY_RX_BUFFER)
        txBufferChar = svc.getCharacteristic(BandUUIDs.ZIPPY_TX_BUFFER)
        maxAlignedChar = svc.getCharacteristic(BandUUIDs.ZIPPY_MAX_ALIGNED)
        errorChar = svc.getCharacteristic(BandUUIDs.ZIPPY_ERROR)

        if (isAvailable) {
            Log.i(TAG, "Zippy protocol available — lock, RX_CONTROL, RX1 found")
        } else {
            Log.w(TAG, "Zippy protocol NOT fully available — falling back to simple writes")
        }
    }

    /**
     * Enqueue Zippy characteristics for notification subscription.
     * Returns the list of characteristics that should be subscribed to.
     */
    fun getNotifiableCharacteristics(): List<BluetoothGattCharacteristic> {
        return listOfNotNull(
            tx1Char, tx2Char, txControlChar,
            txBufferChar, errorChar
        ).filter { c ->
            c.properties and (BluetoothGattCharacteristic.PROPERTY_NOTIFY or
                    BluetoothGattCharacteristic.PROPERTY_INDICATE) != 0
        }
    }

    /**
     * Called when the max-aligned characteristic is read.
     * Updates the optimal transfer size.
     */
    fun onMaxAlignedRead(data: ByteArray) {
        if (data.size >= 2) {
            maxAlignedSize = (data[0].toInt() and 0xFF) or ((data[1].toInt() and 0xFF) shl 8)
            Log.i(TAG, "Max aligned transfer size: $maxAlignedSize")
        }
    }

    /**
     * Update MTU size when negotiated.
     */
    fun setMtu(mtu: Int) {
        // BLE overhead is 3 bytes, so effective payload is mtu - 3
        maxMtu = (mtu - 3).coerceAtLeast(DEFAULT_MTU)
        Log.i(TAG, "Effective MTU payload size: $maxMtu")
    }

    // ── Send command via Zippy protocol ──────────────────────────────

    /**
     * Send a command packet through the Zippy protocol.
     *
     * Flow:
     *   1. Queue the command
     *   2. If not busy, process the next command
     *   3. Acquire lock → send control → send fragments → wait for response
     */
    fun sendCommand(
        data: ByteArray,
        enqueueGattOp: (() -> Unit) -> Unit,
        onComplete: ((ByteArray?) -> Unit)? = null
    ) {
        commandQueue.add(PendingZippyCommand(data, enqueueGattOp, onComplete))
        processNextCommand()
    }

    private fun processNextCommand() {
        if (!isBusy.compareAndSet(false, true)) return
        val cmd = commandQueue.poll()
        if (cmd == null) {
            isBusy.set(false)
            return
        }
        currentCommand = cmd

        // Step 1: Acquire lock
        acquireLock(cmd.enqueueGattOp) { lockAcquired ->
            if (!lockAcquired) {
                Log.w(TAG, "Failed to acquire Zippy lock — sending without lock")
            }

            // Step 2: Send control packet (total data length)
            sendControlPacket(cmd.data.size, cmd.enqueueGattOp)

            // Step 3: Fragment and send data
            sendFragmented(cmd.data, cmd.enqueueGattOp)

            // Step 4: Set up response listener
            cmd.responseCallback?.let { callback ->
                mainHandler.postDelayed({
                    if (isBusy.get() && currentCommand === cmd) {
                        // Response timeout
                        Log.w(TAG, "Zippy response timeout")
                        val assembled = assembleResponse()
                        currentCommand = null
                        releaseLock(cmd.enqueueGattOp)
                        isBusy.set(false)
                        callback(assembled)
                        processNextCommand()
                    }
                }, LOCK_TIMEOUT_MS)
            } ?: run {
                // Fire and forget — release lock after a small delay
                mainHandler.postDelayed({
                    if (currentCommand === cmd) {
                        currentCommand = null
                        releaseLock(cmd.enqueueGattOp)
                        isBusy.set(false)
                        processNextCommand()
                    }
                }, 500)
            }
        }
    }

    // ── Lock management ─────────────────────────────────────────────

    private fun acquireLock(
        enqueueGattOp: (() -> Unit) -> Unit,
        onResult: (Boolean) -> Unit
    ) {
        val char = lockChar
        if (char == null) {
            onResult(false)
            return
        }

        lockState = ZippyLockState.ACQUIRING
        val lockPacket = ZippyLockPacket(BandAppId.APP_ID, acquire = true)
        val bytes = lockPacket.toBytes()

        enqueueGattOp {
            @Suppress("DEPRECATION")
            char.value = bytes
            val started = writePacket(char)
            if (started) {
                lockState = ZippyLockState.LOCKED
                Log.i(TAG, "Lock acquired")
                onResult(true)
            } else {
                lockState = ZippyLockState.UNLOCKED
                Log.w(TAG, "Lock acquisition write failed")
                onResult(false)
            }
        }
    }

    @Suppress("DEPRECATION")
    private fun writePacket(char: BluetoothGattCharacteristic): Boolean {
        return try {
            gatt.writeCharacteristic(char)
        } catch (e: SecurityException) {
            lockState = ZippyLockState.UNLOCKED
            // The GATT queue owns the pending callbacks and cancels them together.
            throw e
        }
    }

    private fun releaseLock(enqueueGattOp: (() -> Unit) -> Unit) {
        val char = lockChar ?: return
        if (lockState != ZippyLockState.LOCKED) return

        lockState = ZippyLockState.RELEASING
        val lockPacket = ZippyLockPacket(BandAppId.APP_ID, acquire = false)
        val bytes = lockPacket.toBytes()

        enqueueGattOp {
            @Suppress("DEPRECATION")
            char.value = bytes
            writePacket(char)
            lockState = ZippyLockState.UNLOCKED
            Log.i(TAG, "Lock released")
        }
    }

    // ── Packet fragmentation ────────────────────────────────────────

    private fun sendControlPacket(totalLength: Int, enqueueGattOp: (() -> Unit) -> Unit) {
        val char = rxControlChar ?: return
        val control = ZippyControlPacket(totalLength)
        val bytes = control.toBytes()

        enqueueGattOp {
            @Suppress("DEPRECATION")
            char.value = bytes
            val started = writePacket(char)
            if (!started) {
                Log.w(TAG, "RX_CONTROL write failed")
            }
        }
    }

    private fun sendFragmented(data: ByteArray, enqueueGattOp: (() -> Unit) -> Unit) {
        val char = rx1Char ?: return
        val maxPayload = maxMtu - FRAGMENT_HEADER_SIZE
        val fragments = data.fragments(maxPayload)

        Log.i(TAG, "Sending ${fragments.size} fragments (total ${data.size} bytes, MTU payload $maxMtu)")

        for (fragment in fragments) {
            enqueueGattOp {
                @Suppress("DEPRECATION")
                char.value = fragment
                val started = writePacket(char)
                if (!started) {
                    Log.w(TAG, "Fragment write failed")
                }
            }
        }
    }

    // ── Response reassembly ─────────────────────────────────────────

    /**
     * Called when a TX_CONTROL notification is received.
     * This announces the total expected response length.
     */
    fun onTxControlNotification(data: ByteArray) {
        val control = ZippyControlPacket.parse(data) ?: return
        expectedResponseLength = control.length
        totalResponseReceived = 0
        responseBuffer.clear()
        Log.i(TAG, "Response expected: ${control.length} bytes")
    }

    /**
     * Called when a TX1 or TX2 data notification is received.
     * Accumulates fragment data for reassembly.
     */
    fun onTxDataNotification(data: ByteArray) {
        if (data.size < FRAGMENT_HEADER_SIZE) return

        // Fragment format: [fragmentId:1][chunkLen:1][payload:N]
        val payload = data.copyOfRange(FRAGMENT_HEADER_SIZE, data.size)
        responseBuffer.add(payload)
        totalResponseReceived += payload.size

        if (expectedResponseLength > 0 && totalResponseReceived >= expectedResponseLength) {
            // Response complete
            val assembled = assembleResponse()
            Log.i(TAG, "Response complete: ${assembled.size} bytes")

            // Clear state and process next command
            expectedResponseLength = -1
            totalResponseReceived = 0
            responseBuffer.clear()

            if (isBusy.get()) {
                val cmd = currentCommand
                currentCommand = null
                if (cmd != null) {
                    if (cmd.responseCallback != null) {
                        mainHandler.post { cmd.responseCallback.invoke(assembled) }
                    } else {
                        mainHandler.post { onResponseComplete(assembled) }
                    }
                    releaseLock(cmd.enqueueGattOp)
                } else {
                    mainHandler.post { onResponseComplete(assembled) }
                }
                isBusy.set(false)
                processNextCommand()
            } else {
                mainHandler.post { onResponseComplete(assembled) }
            }
        }
    }

    /**
     * Called when the error characteristic notifies.
     */
    fun onErrorNotification(data: ByteArray) {
        val hex = data.joinToString(" ") { "%02X".format(it) }
        Log.e(TAG, "Zippy error: $hex")
        onError("Zippy protocol error: $hex")
    }

    /**
     * Handle a notification from a Zippy characteristic.
     * Returns true if the UUID was handled.
     */
    fun handleNotification(uuid: UUID, data: ByteArray): Boolean {
        return when (uuid) {
            BandUUIDs.ZIPPY_TX_CONTROL -> {
                onTxControlNotification(data)
                true
            }
            BandUUIDs.ZIPPY_TX1, BandUUIDs.ZIPPY_TX2 -> {
                onTxDataNotification(data)
                true
            }
            BandUUIDs.ZIPPY_ERROR -> {
                onErrorNotification(data)
                true
            }
            BandUUIDs.ZIPPY_TX_BUFFER -> {
                // Buffer status update — could use for flow control
                Log.d(TAG, "TX buffer status: ${data.joinToString(" ") { "%02X".format(it) }}")
                true
            }
            else -> false
        }
    }

    private fun assembleResponse(): ByteArray {
        if (responseBuffer.isEmpty()) return ByteArray(0)
        val totalSize = responseBuffer.sumOf { it.size }
        val result = ByteArray(totalSize)
        var offset = 0
        for (fragment in responseBuffer) {
            fragment.copyInto(result, offset)
            offset += fragment.size
        }
        return result
    }

    /**
     * Reset all protocol state. Called on disconnect.
     */
    fun reset() {
        lockState = ZippyLockState.UNLOCKED
        responseBuffer.clear()
        expectedResponseLength = -1
        totalResponseReceived = 0
        commandQueue.clear()
        currentCommand = null
        isBusy.set(false)
    }
}

/**
 * Represents a command queued for Zippy protocol transport.
 */
private data class PendingZippyCommand(
    val data: ByteArray,
    val enqueueGattOp: (() -> Unit) -> Unit,
    val responseCallback: ((ByteArray?) -> Unit)?
) {
    override fun equals(other: Any?) = this === other
    override fun hashCode() = System.identityHashCode(this)
}
