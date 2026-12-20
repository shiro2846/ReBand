package com.shiro.reband

import android.bluetooth.*
import android.bluetooth.le.*
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.graphics.Bitmap
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.util.Log
import androidx.core.content.ContextCompat
import java.io.EOFException
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.net.SocketTimeoutException
import java.util.UUID
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.ScheduledExecutorService
import java.util.concurrent.TimeUnit

fun ByteArray.toHexString(): String = joinToString(" ") { "%02X".format(it) }

data class DeviceInfo(
    val firmwareVersion: String,
    val hardwareVersion: String,
    val manufacturer: String,
    val bandClass: BandClass = BandClass.UNKNOWN
)

data class BatteryInfo(
    val percent: Int,
    val timestamp: Long = System.currentTimeMillis()
)

sealed class CommandResult {
    data class Success(val value: Any?) : CommandResult()
    data class Failure(val error: String, val outcomeUnknown: Boolean = false) : CommandResult()
    data class RawBytes(val data: ByteArray) : CommandResult() {
        override fun equals(other: Any?) = other is RawBytes && data.contentEquals(other.data)
        override fun hashCode() = data.contentHashCode()
    }
}

data class DiscoveredBand(
    val device: BluetoothDevice,
    val name: String,
    val address: String,
    val rssi: Int = 0,
    val isBonded: Boolean = false,
    val isLikelyBand: Boolean = true
)

interface BandClientCallback {
    fun onConnected(deviceAddress: String)
    fun onDisconnected()
    fun onConnectionFailed(reason: String)
    fun onConnectionStateChanged(state: BandConnectionState) {}
    fun onDeviceInfo(info: DeviceInfo)
    fun onBatteryInfo(info: BatteryInfo)
    fun onScanStarted() {}
    fun onScanStopped() {}
    fun onDeviceDiscovered(device: DiscoveredBand) {}

    // Sensor Callbacks
    fun onHeartRateUpdate(reading: HeartRateReading)
    fun onAccelerometerUpdate(reading: AccelReading)
    fun onGyroscopeUpdate(reading: GyroReading)
    fun onStepCountUpdate(reading: StepReading)
    fun onSkinTempUpdate(reading: SkinTempReading)
    fun onGsrUpdate(reading: GsrReading)
    fun onUVUpdate(reading: UVReading)
    fun onAmbientLightUpdate(reading: AmbientLightReading)
    fun onRRIntervalUpdate(reading: RRIntervalReading)
    fun onBarometerUpdate(reading: BarometerReading)
    fun onElevationUpdate(reading: ElevationReading)
    fun onDistanceUpdate(reading: DistanceReading)
    fun onCaloriesUpdate(reading: CaloriesReading)
    fun onDeviceContactUpdate(wearing: Boolean)
    fun onDeviceContactReadingUpdate(reading: DeviceContactReading) {}
    fun onHeartRateSubscriptionRejected() {}
    fun onCallDismissed() {}
    fun onQuickReplyReceived(event: BandQuickReplyEvent) {}
    fun onNativeMediaEvent(eventCode: Int) {}
    fun onTileEvent(event: BandTileInstaller.BandTileEvent) {}

    // Voice & Assistant Callbacks
    fun onVoiceRecordingStarted() {}
    fun onVoiceRecordingData(chunk: ByteArray) {}
    fun onVoiceRecordingCompleted(audioBytes: ByteArray) {}
    fun onVoiceDictationCompleted(audioBytes: ByteArray) {}
    fun onVoiceRecordingCancelled() {}
    fun onCortanaContext(contextData: ByteArray) {}

    fun onCommandResult(commandName: String, result: CommandResult)
    fun onUnknownCharacteristic(uuid: UUID, data: ByteArray)
    fun onError(message: String)
}

abstract class BandClientCallbackAdapter : BandClientCallback {
    override fun onConnected(deviceAddress: String) {}
    override fun onDisconnected() {}
    override fun onConnectionFailed(reason: String) {}
    override fun onConnectionStateChanged(state: BandConnectionState) {}
    override fun onDeviceInfo(info: DeviceInfo) {}
    override fun onBatteryInfo(info: BatteryInfo) {}
    override fun onHeartRateUpdate(reading: HeartRateReading) {}
    override fun onAccelerometerUpdate(reading: AccelReading) {}
    override fun onGyroscopeUpdate(reading: GyroReading) {}
    override fun onStepCountUpdate(reading: StepReading) {}
    override fun onSkinTempUpdate(reading: SkinTempReading) {}
    override fun onGsrUpdate(reading: GsrReading) {}
    override fun onUVUpdate(reading: UVReading) {}
    override fun onAmbientLightUpdate(reading: AmbientLightReading) {}
    override fun onRRIntervalUpdate(reading: RRIntervalReading) {}
    override fun onBarometerUpdate(reading: BarometerReading) {}
    override fun onElevationUpdate(reading: ElevationReading) {}
    override fun onDistanceUpdate(reading: DistanceReading) {}
    override fun onCaloriesUpdate(reading: CaloriesReading) {}
    override fun onDeviceContactUpdate(wearing: Boolean) {}
    override fun onDeviceContactReadingUpdate(reading: DeviceContactReading) {}
    override fun onCallDismissed() {}
    override fun onTileEvent(event: BandTileInstaller.BandTileEvent) {}
    override fun onCommandResult(commandName: String, result: CommandResult) {}
    override fun onUnknownCharacteristic(uuid: UUID, data: ByteArray) {}
    override fun onError(message: String) {}
}

internal const val HUB_STEP_CHECKIN_ACTIVE_MS = 120_000L // 2 minutes while steps are increasing
internal const val HUB_STEP_CHECKIN_IDLE_MS = 600_000L   // 10 minutes when stationary / asleep

internal fun nextHubStepCheckInDelayMs(stepsChanged: Boolean, consecutiveUnchanged: Int): Long =
    if (!stepsChanged && consecutiveUnchanged >= 2) HUB_STEP_CHECKIN_IDLE_MS else HUB_STEP_CHECKIN_ACTIVE_MS

/**
 * Pure sensor power policy: determines which live RemoteSubscription streams should be active.
 * Daily wellness and foreground manual sensors stop when the app is backgrounded so the Band
 * can drop into low-power Bluetooth Sniff mode.
 */
internal fun computeDesiredSensors(
    isForeground: Boolean,
    dailySensors: Set<BandSensor>,
    manualSensors: Set<BandSensor>,
    keepBackgroundHeartRate: Boolean,
    hubSensors: Set<BandSensor>,
    hubStreamsPaused: Boolean
): Set<BandSensor> {
    val desired = mutableSetOf<BandSensor>()
    if (isForeground) {
        desired += dailySensors
        desired += manualSensors
    } else if (keepBackgroundHeartRate) {
        desired += BandSensor.HeartRate
    }
    if (!hubStreamsPaused) {
        desired += hubSensors
    }
    return desired
}

internal const val CONNECT_ATTEMPT_STALE_MS = 30_000L
internal const val RFCOMM_SOCKET_CONNECT_TIMEOUT_MS = 8_000L
internal const val PUSH_SOCKET_CONNECT_TIMEOUT_MS = 8_000L
internal const val TRANSPORT_CLOSE_SETTLE_MS = 450L

internal enum class ConnectDecision {
    START_FRESH,
    RESET_AND_START,
    IGNORE_ALREADY_READY,
    IGNORE_IN_PROGRESS
}

internal data class RfcommConnectCandidate(val uuid: UUID, val secure: Boolean)

/**
 * Pure connection admission policy used by [Band2BleClient.connectToDevice].
 * Ensures manual reconnects and stale/degraded attempts always reset cleanly instead of
 * permanently deadlocking in CONNECTING/HANDSHAKING or leaving a BLE-only zombie link.
 */
internal fun decideConnectAction(
    state: BandConnectionState,
    isConnected: Boolean,
    isRfcommConnected: Boolean,
    connectionInProgress: Boolean,
    attemptAgeMs: Long,
    forceRestart: Boolean
): ConnectDecision {
    if (forceRestart) return ConnectDecision.RESET_AND_START
    if (isConnected && isRfcommConnected && state == BandConnectionState.READY) {
        return ConnectDecision.IGNORE_ALREADY_READY
    }
    if (connectionInProgress || state == BandConnectionState.CONNECTING || state == BandConnectionState.HANDSHAKING) {
        return if (attemptAgeMs >= CONNECT_ATTEMPT_STALE_MS) {
            ConnectDecision.RESET_AND_START
        } else {
            ConnectDecision.IGNORE_IN_PROGRESS
        }
    }
    if (isConnected && !isRfcommConnected) {
        return ConnectDecision.RESET_AND_START
    }
    return ConnectDecision.START_FRESH
}

/** Bonded Band 1/2 devices communicate over Classic RFCOMM Cargo only; BLE GATT holds a zombie link on the Band. */
internal fun shouldFallbackToBleGatt(isBonded: Boolean): Boolean = !isBonded

/** Ordered Classic RFCOMM Cargo endpoints; excludes generic SPP and raw Channel 1 to avoid binding wrong Band ports. */
internal fun rfcommConnectCandidates(): List<RfcommConnectCandidate> = listOf(
    RfcommConnectCandidate(BandUUIDs.CARGO_BLUETOOTH_PROTOCOL, secure = true),
    RfcommConnectCandidate(BandUUIDs.CARGO_BLUETOOTH_PROTOCOL, secure = false),
    RfcommConnectCandidate(BandUUIDs.CARGO_BLUETOOTH_PROTOCOL_601, secure = true)
)

class Band2BleClient(
    private val context: Context,
    private val callback: BandClientCallback
) : LoggerChunkSource {
    companion object {
        private const val TAG = "Band2BleClient"
        private const val SCAN_TIMEOUT_MS = 20_000L
        private const val GATT_OP_DELAY_MS = 300L
        private const val COMMAND_TIMEOUT_MS = 10_000L

        /** Extra attempts for idempotent tile-inventory reads after a transient firmware stall. */
        private const val TILE_READ_RETRIES = 2

        /**
         * Minimum quiet time between successive RFCOMM command transactions on Port 4.
         * The Band MCU / Bluetooth controller requires turnaround settling time after transmitting
         * a response before it can reliably receive and parse the next inbound Cargo command.
         * Firing back-to-back commands with < 50ms delay leads to dropped frames and 15s watchdog timeouts.
         */
        private const val RFCOMM_INTER_COMMAND_PACING_MS = 60L

        val BAND_NAME_PATTERNS = listOf(
            "MSFT Band",
            "Microsoft Band",
            "Band 2",
            "MSFT_Band"
        )

        /**
         * Extracts the raw 16-bit signed LE PCM audio payload from an RFCOMM Push VoicePacketData
         * (type 201) frame. Per Microsoft's CargoBluetoothPushConnection, the outer RFCOMM frame
         * header is always 6 bytes ([uint16_le type][uint32_le payloadLen]) with no inner audio
         * sub-header; skipping byte 6 when it happens to equal 0xC9 (201) shifts every subsequent
         * 16-bit PCM sample by 1 byte and turns voice into white noise.
         */
        internal fun extractVoicePacketPayload(packet: ByteArray): ByteArray {
            return if (packet.size > 6) packet.copyOfRange(6, packet.size) else ByteArray(0)
        }

        /**
         * Parses VoiceStartPushMessage.VoicePushType from a VoicePacketBegin (type 200) RFCOMM frame.
         * Layout (per VoiceStartPushMessage.java):
         *   [0..5]   6-byte RFCOMM Push header
         *   [6..9]   4 reserved bytes
         *   [10..17] 8 reserved bytes (uint64_le)
         *   [18..25] VoicePushType (uint64_le): 0=None, 1=Cortana, 2=Dictation
         */
        internal fun parseVoicePushType(packet: ByteArray): Int {
            if (packet.size < 26) return 1 // Default to Cortana
            val lo = (packet[18].toInt() and 0xFF) or
                ((packet[19].toInt() and 0xFF) shl 8) or
                ((packet[20].toInt() and 0xFF) shl 16) or
                ((packet[21].toInt() and 0xFF) shl 24)
            return lo
        }

        /**
         * Comprehensive check if a Bluetooth device is a Microsoft Band matching
         * Microsoft Health's CargoKit.isCargoDevice logic and Bluetooth device class / OUI checks.
         */
        fun isBand(name: String?, address: String = "", device: BluetoothDevice? = null): Boolean {
            if (!name.isNullOrBlank()) {
                if (BAND_NAME_PATTERNS.any { name.contains(it, ignoreCase = true) }) return true
                if (Regex("^.+ [0-9A-Fa-f]{2}:[0-9A-Fa-f]{2}$").matches(name)) return true
            }
            val targetAddr = address.ifBlank { device?.address ?: "" }
            if (targetAddr.isNotBlank()) {
                val upperAddr = targetAddr.uppercase()
                if (upperAddr.startsWith("58:82:A8") ||
                    upperAddr.startsWith("00:78:9E") ||
                    upperAddr.startsWith("00:22:D2") ||
                    upperAddr.startsWith("28:18:78") ||
                    upperAddr.startsWith("60:45:BD") ||
                    upperAddr.startsWith("C0:33:5E")
                ) {
                    return true
                }
            }
            if (device != null) {
                val btClass = try {
                    device.bluetoothClass
                } catch (e: SecurityException) {
                    null
                }
                if (btClass != null && (btClass.majorDeviceClass == BluetoothClass.Device.Major.WEARABLE || btClass.deviceClass == 1796)) {
                    return true
                }
            }
            return false
        }

        fun isBand(device: BluetoothDevice?): Boolean {
            if (device == null) return false
            val name = try {
                device.name
            } catch (e: SecurityException) {
                null
            }
            return isBand(name, device.address ?: "", device)
        }
    }

    private fun discoverServicesSafely(link: BluetoothGatt) {
        val started = try { link.discoverServices() } catch (_: SecurityException) { false }
        if (!started && !isRfcommConnected) {
            connectionInProgress = false
            mainHandler.post { callback.onConnectionFailed("Could not discover services. Check Bluetooth permissions.") }
        }
    }

    private val adapter = (context.getSystemService(Context.BLUETOOTH_SERVICE) as BluetoothManager).adapter
    private val mainHandler = Handler(Looper.getMainLooper())

    private var scanner: BluetoothLeScanner? = null
    private var gatt: BluetoothGatt? = null
    @Volatile
    var isConnected = false
        private set

    // Classic Bluetooth RFCOMM transport (Primary transport for Band 1 & 2 on Android)
    private var rfcommSocket: BluetoothSocket? = null
    private var rfcommIn: InputStream? = null
    private var rfcommOut: OutputStream? = null
    @Volatile
    var isRfcommConnected = false
        private set
    @Volatile
    var connectedDevice: BluetoothDevice? = null

    @Volatile
    var connectionState: BandConnectionState = BandConnectionState.DISCONNECTED
        private set

    @Volatile
    private var connectionAttemptId = 0L
    @Volatile
    private var connectionAttemptStartMs = 0L
    @Volatile
    private var connectingSocket: BluetoothSocket? = null
    @Volatile
    private var connectingPushSocket: BluetoothSocket? = null

    private data class DetachedTransport(
        val input: InputStream?,
        val output: OutputStream?,
        val socket: BluetoothSocket?,
        val pushSocket: BluetoothSocket?,
        val pushThread: Thread?,
        val gatt: BluetoothGatt?
    ) {
        fun hasActiveTransport(): Boolean =
            input != null || output != null || socket != null || pushSocket != null || pushThread != null || gatt != null

        fun closeQuietly() {
            try { pushSocket?.close() } catch (_: Exception) {}
            try { pushThread?.interrupt() } catch (_: Exception) {}
            try { input?.close() } catch (_: Exception) {}
            try { output?.close() } catch (_: Exception) {}
            try { socket?.close() } catch (_: Exception) {}
            try { gatt?.disconnect() } catch (_: SecurityException) { Log.w(TAG, "Bluetooth access revoked during disconnect") } catch (_: Exception) {}
            try { gatt?.close() } catch (_: SecurityException) { Log.w(TAG, "Bluetooth access revoked during cleanup") } catch (_: Exception) {}
        }
    }

    val watchdogScheduler: ScheduledExecutorService = Executors.newSingleThreadScheduledExecutor { runnable ->
        Thread(runnable, "BandWatchdog").apply { isDaemon = true }
    }

    // Uses top-level SocketTransactionWatchdog defined in CargoFraming.kt

    fun setConnectionState(newState: BandConnectionState) {
        if (connectionState != newState) {
            Log.i(TAG, "BandConnectionState: $connectionState -> $newState")
            connectionState = newState
            if (newState == BandConnectionState.READY || newState == BandConnectionState.HANDSHAKING) {
                stopScan()
                try {
                    if (adapter.isDiscovering) {
                        adapter.cancelDiscovery()
                    }
                } catch (_: SecurityException) {}
            }
            mainHandler.post { callback.onConnectionStateChanged(newState) }
        }
    }

    fun isReadyForOperations(): Boolean {
        return isRfcommConnected && connectionState == BandConnectionState.READY
    }

    fun isReadyForTileOperations(): Boolean {
        return isReadyForOperations()
    }

    private var cachedCapacityDeviceAddress: String? = null
    private var cachedDefaultTileIds: Set<UUID>? = null
    private var hubTileOwners: Map<UUID, UUID>? = null
    private var hubTileOwnersSocket: BluetoothSocket? = null

    private fun invalidateCachedCapacities(force: Boolean = false) {
        if (force) {
            cachedApiVersion = 0L
            cachedMaxTileCount = 0
            cachedMaxAllocatedTiles = 0
            cachedCapacityDeviceAddress = null
            cachedDefaultTileIds = null
        }
    }

    /** Prevent ACTION_ACL_CONNECTED, UI clicks, and reconnect logic from starting
     * overlapping transport negotiations for the same Band. */
    @Volatile
    private var connectionInProgress = false

    private val rfcommLock = Any()
    private val pushSocketLock = Any()
    @Volatile
    private var pushSocket: BluetoothSocket? = null
    @Volatile
    private var pushThread: Thread? = null
    @Volatile
    private var pushConnectInProgress = false

    private var sensorPollingThread: Thread? = null
    @Volatile
    private var isSensorPollingRunning = false
    @Volatile
    private var isStripSyncActive = false
    private val activeSensorSubscriptions = java.util.concurrent.ConcurrentHashMap.newKeySet<BandSensor>()
    private val manualSensorSubscriptions = java.util.concurrent.ConcurrentHashMap.newKeySet<BandSensor>()
    @Volatile
    private var hubSensorSubscriptions = emptySet<BandSensor>()
    @Volatile
    private var isForegroundStreamingEnabled = false
    @Volatile
    private var keepBackgroundHeartRate = false
    @Volatile
    private var hubStreamsPaused = false
    @Volatile
    private var pendingBatteryLatch: CountDownLatch? = null
    @Volatile
    private var pendingBatteryInfo: BatteryInfo? = null
    @Volatile
    private var pendingStepLatch: CountDownLatch? = null
    @Volatile
    private var pendingStepInfo: StepReading? = null
    @Volatile
    private var pendingContactLatch: CountDownLatch? = null
    @Volatile
    private var pendingContactInfo: DeviceContactReading? = null
    var onActiveSensorsChanged: (() -> Unit)? = null
    private val pendingStepSnapshotCallbacks = java.util.concurrent.CopyOnWriteArrayList<(StepReading?) -> Unit>()
    private val voiceAudioBuffer = java.io.ByteArrayOutputStream()
    @Volatile private var activeVoiceIsDictation: Boolean = false

    private val commandExecutor = Executors.newSingleThreadExecutor()

    private val opQueue = ArrayDeque<() -> Unit>()
    private var opInProgress = false

    private val pendingCommands = java.util.concurrent.ConcurrentHashMap<String, (CommandResult) -> Unit>()

    private var fwVersion = ""
    private var hwVersion = ""
    private var mfrName = ""
    var bandClass: BandClass = BandClass.UNKNOWN
        private set
    private var cachedApiVersion: Long = 0L
    private var cachedMaxTileCount: Int = 0
    private var cachedMaxAllocatedTiles: Int = 0
    private var lastRfcommCommandEndTimeMs: Long = 0L

    var latestBatteryPercent: Int = -1
        private set

    val firmwareVersion: String get() = fwVersion
    val hardwareVersion: String get() = hwVersion
    val maxTileCount: Int get() = cachedMaxTileCount
    val maxAllocatedTiles: Int get() = cachedMaxAllocatedTiles

    private var commandChar: BluetoothGattCharacteristic? = null
    private var pushChar: BluetoothGattCharacteristic? = null

    // Downsampling logic for high-frequency sensors (e.g. 1Hz persistence rate)
    private var lastAccelEmit = 0L
    private var lastGyroEmit = 0L

    private lateinit var zippyManager: ZippyProtocolManager
    private var isBondReceiverRegistered = false

    init {
        // This marker makes it possible to verify which source revision is actually installed.
        Log.i(TAG, "RFCOMM fail-fast tile-sync revision v3 loaded")
    }

    private val bondReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            val device = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                intent.getParcelableExtra(BluetoothDevice.EXTRA_DEVICE, BluetoothDevice::class.java)
            } else {
                @Suppress("DEPRECATION")
                intent.getParcelableExtra(BluetoothDevice.EXTRA_DEVICE)
            }

            when (intent.action) {
                BluetoothDevice.ACTION_BOND_STATE_CHANGED -> {
                    val bondState = intent.getIntExtra(BluetoothDevice.EXTRA_BOND_STATE, BluetoothDevice.BOND_NONE)
                    val prevBondState =
                        intent.getIntExtra(BluetoothDevice.EXTRA_PREVIOUS_BOND_STATE, BluetoothDevice.BOND_NONE)
                    Log.i(TAG, "Bond state changed for ${device?.address}: $prevBondState -> $bondState")
                    if (device != null && (device.address == gatt?.device?.address || isBandDevice(device))) {
                        when (bondState) {
                            BluetoothDevice.BOND_BONDED -> {
                                Log.i(TAG, "Device bonded successfully! Connecting to Band...")
                                if (!isConnected && !isRfcommConnected && !connectionInProgress) {
                                    connectToDevice(device)
                                } else {
                                    gatt?.let(::discoverServicesSafely)
                                }
                            }

                            BluetoothDevice.BOND_NONE -> {
                                Log.w(TAG, "Device bonding failed or bond removed")
                            }
                        }
                    }
                }

                BluetoothDevice.ACTION_ACL_CONNECTED -> {
                    if (device != null && (device.address == gatt?.device?.address || isBandDevice(device))) {
                        // BandBleService.bluetoothReceiver owns ACL-triggered auto-reconnect policy.
                        Log.i(TAG, "Band ACL link connected: ${device.address}")
                    }
                }

                BluetoothDevice.ACTION_ACL_DISCONNECTED -> {
                    if (device != null && (device.address == gatt?.device?.address || isBandDevice(device))) {
                        Log.i(TAG, "Band ACL link disconnected: ${device.address}")
                        if (isConnected || isRfcommConnected) {
                            disconnect(keepBondReceiver = true)
                        }
                    }
                }
            }
        }
    }

    private fun registerBondReceiver() {
        if (!isBondReceiverRegistered) {
            val filter = IntentFilter().apply {
                addAction(BluetoothDevice.ACTION_BOND_STATE_CHANGED)
                addAction(BluetoothDevice.ACTION_ACL_CONNECTED)
                addAction(BluetoothDevice.ACTION_ACL_DISCONNECTED)
            }
            ContextCompat.registerReceiver(context, bondReceiver, filter, ContextCompat.RECEIVER_NOT_EXPORTED)
            isBondReceiverRegistered = true
        }
    }

    private fun unregisterBondReceiver() {
        if (isBondReceiverRegistered) {
            try {
                context.unregisterReceiver(bondReceiver)
            } catch (e: Exception) {
                Log.w(TAG, "Failed to unregister bondReceiver: ${e.message}")
            }
            isBondReceiverRegistered = false
        }
    }

    fun connect(forceScan: Boolean = false) {
        if (!adapter.isEnabled) {
            callback.onConnectionFailed("Bluetooth is disabled")
            return
        }

        registerBondReceiver()

        if (!forceScan) {
            val bondedBand = try {
                adapter.bondedDevices?.firstOrNull { device ->
                    isBandDevice(device)
                }
            } catch (e: SecurityException) {
                Log.w(TAG, "SecurityException checking bonded devices: ${e.message}")
                null
            }

            if (bondedBand != null) {
                Log.i(
                    TAG,
                    "Found previously bonded Band: ${bondedBand.address}. Connecting directly..."
                )
                connectToDevice(bondedBand)
                return
            }
        }

        Log.i(TAG, "Scanning for Band 2 BLE...")
        startScanning()
    }

    fun disconnect(keepBondReceiver: Boolean = false) {
        // Pre-emptively close active and in-flight sockets to unblock connect() / read() immediately.
        try { connectingSocket?.close() } catch (_: Exception) {}
        try { connectingPushSocket?.close() } catch (_: Exception) {}
        try { rfcommSocket?.close() } catch (_: Exception) {}
        try { pushSocket?.close() } catch (_: Exception) {}

        val (detached, wasConnected) = synchronized(rfcommLock) {
            setConnectionState(BandConnectionState.DISCONNECTED)
            ++connectionAttemptId // Invalidate in-flight connect attempts
            connectionAttemptStartMs = 0L
            val wasConn = isConnected || isRfcommConnected
            isConnected = false
            isRfcommConnected = false
            connectionInProgress = false

            stopSensorPolling()
            activeSensorSubscriptions.clear()
            invalidateCachedCapacities(force = !keepBondReceiver)
            lastRfcommCommandEndTimeMs = SystemClock.elapsedRealtime()

            val (pSock, pThrd) = synchronized(pushSocketLock) {
                val s = pushSocket
                val t = pushThread
                pushSocket = null
                pushThread = null
                pushConnectInProgress = false
                s to t
            }

            val d = DetachedTransport(
                input = rfcommIn,
                output = rfcommOut,
                socket = rfcommSocket,
                pushSocket = pSock,
                pushThread = pThrd,
                gatt = gatt
            )
            rfcommIn = null
            rfcommOut = null
            rfcommSocket = null
            gatt = null
            d to wasConn
        }

        stopScan()
        if (!keepBondReceiver) {
            unregisterBondReceiver()
        }
        pendingCommands.clear()
        if (::zippyManager.isInitialized) zippyManager.reset()

        // Offload all socket closures to background thread operating solely on the detached snapshot
        Thread {
            detached.closeQuietly()
        }.apply {
            isDaemon = true
            name = "BandDisconnectThread"
            start()
        }

        opQueue.clear()
        opInProgress = false
        commandChar = null
        pushChar = null
        Log.i(TAG, "Disconnected and cleaned up")

        if (wasConnected) {
            mainHandler.post { callback.onDisconnected() }
        }
    }

    /** Disconnects and terminates this client's background thread pools when discarding the instance. */
    fun shutdown() {
        disconnect()
        commandExecutor.shutdownNow()
        watchdogScheduler.shutdownNow()
    }

    /**
     * Sends a command via RFCOMM SPP socket if connected, or Zippy Protocol / GATT otherwise.
     */
    fun sendCommand(
        command: BandCommand,
        args: Map<String, Any?> = emptyMap(),
        onResult: ((CommandResult) -> Unit)? = null
    ) {
        if (isRfcommConnected) {
            if (connectionState != BandConnectionState.READY) {
                val failure = CommandResult.Failure("Band transport is not READY (state=$connectionState)")
                onResult?.invoke(failure)
                mainHandler.post { callback.onCommandResult(command.name, failure) }
                return
            }
            val headerArgs = command.argumentBuilder(args)
            val explicitPayload = args["payload"] as? ByteArray
            val payloadBytes = explicitPayload ?: command.payloadBuilder(args)
            val explicitDataLength = args["dataLength"] as? Int
            val expectedResponseLength = (args["expectedResponseLength"] as? Int) ?: command.expectedResponseLength
            val dataLength = if (command.transferless) {
                explicitDataLength ?: if (expectedResponseLength > 0) expectedResponseLength else 0
            } else {
                (args["dataStageLength"] as? Int) ?: explicitDataLength ?: payloadBytes.size
            }
            val packet = CommandPacket(
                facility = command.facility,
                code = command.code,
                transferless = command.transferless,
                dataLength = dataLength,
                arguments = headerArgs
            )
            val customTimeout = args["timeoutMs"] as? Long
            val effectiveTimeout = customTimeout
                ?: if (command.name == BandCommands.RemoteSubscriptionUnsubscribe.name) 2500L else 15000L
            executeRfcommCommand(
                command.name,
                packet,
                payloadBytes,
                expectedResponseLength,
                command.responseParser,
                onResult,
                timeoutMs = effectiveTimeout
            )
            return
        }

        val writeChar = commandChar ?: run {
            Log.w(TAG, "Command char not found — cannot send ${command.name}")
            val failure = CommandResult.Failure(
                if (isConnected || isRfcommConnected) "COMMAND_SERVICE not available"
                else "Band is not connected"
            )
            onResult?.invoke(failure)
            mainHandler.post { callback.onCommandResult(command.name, failure) }
            return
        }

        val packet = command.buildPacket(args)
        val bytes = packet.toBytes()
        Log.i(TAG, "CMD ${command.name}: ${bytes.toHexString()}")

        if (onResult != null) {
            pendingCommands[command.name] = onResult
            mainHandler.postDelayed({
                pendingCommands.remove(command.name)?.let { timeoutCb ->
                    val failure = CommandResult.Failure("Command timed out")
                    timeoutCb(failure)
                    callback.onCommandResult(command.name, failure)
                }
            }, COMMAND_TIMEOUT_MS)
        }

        if (::zippyManager.isInitialized && zippyManager.isAvailable) {
            zippyManager.sendCommand(bytes, { op -> enqueue(op) }) { response ->
                if (response != null) {
                    handleCommandResponse(response)
                }
            }
        } else {
            // Fallback to simple write
            enqueue {
                @Suppress("DEPRECATION")
                val started = run {
                    writeChar.value = bytes
                    try { gatt?.writeCharacteristic(writeChar) ?: false } catch (_: SecurityException) { false }
                }
                if (!started) {
                    opInProgress = false
                    pendingCommands.remove(command.name)?.let { cb ->
                        val failure = CommandResult.Failure("Write failed to start")
                        cb(failure)
                        callback.onCommandResult(command.name, failure)
                    }
                    processNext()
                }
            }
        }
    }

    fun sendCommandNoWait(
        command: BandCommand,
        args: Map<String, Any?> = emptyMap()
    ) {
        sendCommand(command, args, null)
    }

    // ── Convenience Methods ───────────────────────────────────────────────

    fun isSensorSubscribed(sensor: BandSensor): Boolean = sensor in activeSensorSubscriptions

    fun afterQueuedCommands(action: () -> Unit) {
        try {
            commandExecutor.execute { mainHandler.post(action) }
        } catch (_: java.util.concurrent.RejectedExecutionException) {
            // The service's readiness check will reject completion on a disposed transport.
            mainHandler.post(action)
        }
    }

    private fun resolveSensor(sensor: BandSensor): BandSensor =
        if (bandClass == BandClass.CARGO) sensor else sensor.toBand2Sensor()

    private fun dailySensors(): Set<BandSensor> = setOf(
        BandSensor.Pedometer, BandSensor.Calories1S, BandSensor.Distance,
        BandSensor.Elevation, BandSensor.DeviceContact
    ).mapTo(mutableSetOf(), ::resolveSensor)

    @Volatile private var pressureCheckActive = false

    // Periodic pressure checks must not cancel a live altimeter or an external sensor stream.
    fun setPressureCheck(active: Boolean) {
        val enabled = active && bandClass.hasBarometer
        if (pressureCheckActive == enabled) return
        pressureCheckActive = enabled
        if (enabled) startSensor(BandSensor.Barometer, SamplePeriod.Default)
        else if (BandSensor.Barometer !in desiredSensors()) stopSensor(BandSensor.Barometer)
    }

    private fun desiredSensors(): Set<BandSensor> = computeDesiredSensors(
        isForeground = isForegroundStreamingEnabled,
        dailySensors = dailySensors(),
        manualSensors = manualSensorSubscriptions,
        keepBackgroundHeartRate = keepBackgroundHeartRate,
        hubSensors = hubSensorSubscriptions,
        hubStreamsPaused = hubStreamsPaused
    ).let { base ->
        when {
            !bandClass.hasBarometer -> base - BandSensor.Barometer
            pressureCheckActive -> base + BandSensor.Barometer
            else -> base
        }
    }

    private fun reconcileSensorSubscriptions() {
        if (!isReadyForTileOperations()) return
        val desired = desiredSensors()
        val toStop = activeSensorSubscriptions.toSet() - desired
        val toStart = desired - activeSensorSubscriptions
        for (sensor in toStop) stopSensor(sensor)
        for (sensor in toStart) startSensor(sensor, SamplePeriod.Default)
        if (toStop.isEmpty() && toStart.isEmpty()) {
            mainHandler.post { onActiveSensorsChanged?.invoke() }
        }
    }

    fun setForegroundStreaming(foreground: Boolean, keepBackgroundHeartRate: Boolean = this.keepBackgroundHeartRate) {
        isForegroundStreamingEnabled = foreground
        this.keepBackgroundHeartRate = keepBackgroundHeartRate
        reconcileSensorSubscriptions()
    }

    fun setHubStreamsPaused(paused: Boolean) {
        hubStreamsPaused = paused
        reconcileSensorSubscriptions()
    }

    fun activeSensorsSnapshot(): Set<BandSensor> = activeSensorSubscriptions.toSet()

    fun hubSensorsSnapshot(): Set<BandSensor> = hubSensorSubscriptions

    fun isHubStreamsPaused(): Boolean = hubStreamsPaused

    fun resumeSensorStreamingAfterInitialization() {
        reconcileSensorSubscriptions()
    }

    fun setHubSensorSubscriptions(sensors: Set<BandSensor>) {
        hubSensorSubscriptions = sensors.map(::resolveSensor).toSet()
        reconcileSensorSubscriptions()
        mainHandler.post { onActiveSensorsChanged?.invoke() }
    }

    fun subscribeSensor(
        sensor: BandSensor, period: SamplePeriod = SamplePeriod.Default, onConfirmed: ((Boolean) -> Unit)? = null
    ) {
        val resolved = resolveSensor(sensor)
        if (resolved == BandSensor.Barometer && !bandClass.hasBarometer) {
            onConfirmed?.invoke(false)
            return
        }
        manualSensorSubscriptions.add(resolved)
        if (resolved in desiredSensors()) {
            startSensor(resolved, period, onConfirmed)
        } else {
            onConfirmed?.let { mainHandler.post { it(true) } }
        }
    }

    private fun startSensor(sensor: BandSensor, period: SamplePeriod, onConfirmed: ((Boolean) -> Unit)? = null) {
        changeSensorSubscription(sensor, period, onConfirmed)
    }

    fun unsubscribeSensor(sensor: BandSensor, onConfirmed: ((Boolean) -> Unit)? = null) {
        val resolved = resolveSensor(sensor)
        manualSensorSubscriptions.remove(resolved)
        if (resolved !in desiredSensors()) stopSensor(resolved, onConfirmed)
        else onConfirmed?.let { mainHandler.post { it(true) } }
    }

    private fun stopSensor(sensor: BandSensor, onConfirmed: ((Boolean) -> Unit)? = null) {
        changeSensorSubscription(sensor, null, onConfirmed)
    }

    private fun changeSensorSubscription(sensor: BandSensor, period: SamplePeriod?, onConfirmed: ((Boolean) -> Unit)?) {
        val subscribing = period != null
        val command = if (subscribing) BandCommands.RemoteSubscriptionSubscribe else BandCommands.RemoteSubscriptionUnsubscribe
        val args = if (period != null) mapOf("sensorId" to sensor.id, "subscribe" to true, "period" to period.ms)
            else mapOf("sensorId" to sensor.id)
        val attempt = connectionAttemptId

        fun confirm(success: Boolean) {
            if (attempt != connectionAttemptId) return
            if (success) {
                if (subscribing) {
                    if (activeSensorSubscriptions.add(sensor) && activeSensorSubscriptions.size == 1) ensurePushSocketConnected()
                } else {
                    if (activeSensorSubscriptions.remove(sensor) && activeSensorSubscriptions.isEmpty()) stopSensorPolling()
                }
                mainHandler.post { if (attempt == connectionAttemptId) onActiveSensorsChanged?.invoke() }
            }
            onConfirmed?.let { mainHandler.post { if (attempt == connectionAttemptId) it(success) } }
        }

        if (!isRfcommConnected) {
            if ((sensor in activeSensorSubscriptions) == subscribing) confirm(true)
            else sendCommand(command, args) { confirm(it is CommandResult.Success) }
            return
        }
        commandExecutor.execute {
            synchronized(rfcommLock) {
                if (attempt != connectionAttemptId || !isReadyForOperations()) return@execute
                val success = if ((sensor in activeSensorSubscriptions) == subscribing) true
                    else executeRfcommCommandSync(
                        command.name, command, args, timeoutMs = if (subscribing) 15000L else 2500L
                    ) is CommandResult.Success
                confirm(success)
            }
        }
    }

    fun unsubscribeAllSensors() {
        manualSensorSubscriptions.clear()
        val toStop = activeSensorSubscriptions.toSet() - desiredSensors()
        toStop.forEach { stopSensor(it) }
    }

    /**
     * Fetch a one-shot snapshot of the current step count without tearing down sensor streams.
     * Subscribes to PedometerWithDailyValues if not already active and completes the callback
     * with the latest reading received. Step counting remains active so live step count
     * updates continue streaming to the Fitness and Summary tabs.
     */
    fun fetchCurrentStepsSnapshot(callback: (StepReading?) -> Unit) {
        if (!isConnected || !isRfcommConnected) {
            callback(null)
            return
        }
        pendingStepSnapshotCallbacks.add(callback)

        // Safety timeout (3s) in case no packet is received
        mainHandler.postDelayed({
            if (pendingStepSnapshotCallbacks.remove(callback)) {
                callback(null)
            }
        }, 3000L)

        subscribeDailyWellnessSensors()
    }

    /**
     * Subscribes to daily wellness streams (steps, calories, distance, elevation, contact).
     */
    fun subscribeDailyWellnessSensors() {
        if (!isConnected || !isRfcommConnected) return
        for (sensor in dailySensors()) startSensor(sensor, SamplePeriod.Default)
    }

    /**
     * Send a notification to a specific tile (adds to tile inbox and pops up a modal dialog with vibration).
     * Matches Microsoft.Band.Admin.CargoClient.SendTileMessage (NotificationPBMessageType.Messaging = 101).
     */
    fun sendTileMessage(
        title: String,
        body: String,
        tileId: UUID = BuiltInTile.Feed.uuid,
        timestampEpochMillis: Long = System.currentTimeMillis(),
        flags: Int = BandNotificationBuilder.Flags.FORCE_DIALOG,
        threadId: Int? = null,
        enableQuickReply: Boolean = false
    ) {
        sendCommandNoWait(
            BandCommands.NotificationProtoBuf,
            BandNotificationBuilder.tileMessageArgs(
                title = title,
                body = body,
                tileId = tileId,
                timestampEpochMillis = timestampEpochMillis,
                flags = flags,
                threadId = threadId,
                enableQuickReply = enableQuickReply
            )
        )
    }

    fun sendTileMessage(
        title: String,
        body: String,
        targetTile: BuiltInTile,
        timestampEpochMillis: Long = System.currentTimeMillis(),
        flags: Int = BandNotificationBuilder.Flags.FORCE_DIALOG,
        threadId: Int? = null,
        enableQuickReply: Boolean = false
    ) {
        sendTileMessage(title, body, targetTile.uuid, timestampEpochMillis, flags, threadId, enableQuickReply)
    }

    /**
     * Send an interactive Cortana response back to the Band 2 (Facility 0xDD, Code 0).
     * This directly displays the assistant's answer on the active Cortana voice screen
     * on the wrist and plays the completion haptics, resolving the "Thinking..." state.
     */
    fun sendCortanaNotification(
        status: BandCortanaStatus,
        message: String,
        onResult: ((CommandResult) -> Unit)? = null
    ) {
        val payload = buildCortanaNotificationPayload(status, message)
        if (onResult != null) {
            sendCommand(
                BandCommands.CortanaNotification,
                mapOf("payload" to payload),
                onResult = onResult
            )
        } else {
            sendCommandNoWait(
                BandCommands.CortanaNotification,
                mapOf("payload" to payload)
            )
        }
    }

    /**
     * Legacy helper kept for compatibility. The Band 2 enables voice recording natively
     * when the Cortana tile is installed or the action button is long-pressed.
     */
    fun setCortanaConsent(enabled: Boolean = true, onResult: ((CommandResult) -> Unit)? = null) {
        onResult?.invoke(CommandResult.Success(true))
    }

    /**
     * Uploads a compiled Version 2 Guided Workout binary file to the Band's flash file 0x1A
     * matching Microsoft Health's CargoDeviceClient.pushFitnessPlan:
     *   1. Query FitnessPlanFileMaxSize (0x9B85)
     *   2. Validate payload fits within maxSize
     *   3. Write payload via FitnessPlansFileWrite (0x9B04)
     */
    fun pushGuidedWorkout(
        binaryData: ByteArray,
        onResult: (CommandResult) -> Unit
    ) {
        if (binaryData.isEmpty()) {
            onResult(CommandResult.Failure("Guided workout payload is empty"))
            return
        }
        sendCommand(
            BandCommands.FitnessPlanFileMaxSize,
            onResult = { sizeRes ->
                when (sizeRes) {
                    is CommandResult.Success -> {
                        val maxSize = (sizeRes.value as? Int) ?: 0
                        if (maxSize > 0 && binaryData.size > maxSize) {
                            onResult(
                                CommandResult.Failure(
                                    "Workout plan (${binaryData.size} B) exceeds Band max size ($maxSize B)"
                                )
                            )
                            return@sendCommand
                        }
                        Log.i(TAG, "Pushing Guided Workout (${binaryData.size} B, max=$maxSize B) via 0x9B04")
                        sendCommand(
                            BandCommands.FitnessPlansFileWrite,
                            mapOf("data" to binaryData),
                            onResult = onResult
                        )
                    }
                    is CommandResult.Failure -> {
                        // Fall back to direct write if max-size query fails transiently
                        Log.w(TAG, "FitnessPlanFileMaxSize failed (${sizeRes.error}), attempting direct write")
                        sendCommand(
                            BandCommands.FitnessPlansFileWrite,
                            mapOf("data" to binaryData),
                            onResult = onResult
                        )
                    }
                    else -> onResult(sizeRes)
                }
            }
        )
    }

    /**
     * Pushes a compiled Band 2 Golf Course binary file (magic 0x676F) to the Band via
     * Facility 0xA1 (GolfCourseFileGetMaxSize 0xA181 -> GolfCourseFileWrite 0xA100).
     */
    fun pushGolfCourse(
        binaryData: ByteArray,
        onResult: (CommandResult) -> Unit
    ) {
        if (bandClass == BandClass.CARGO) {
            onResult(CommandResult.Failure("Golf tile is only supported on Band 2"))
            return
        }
        if (binaryData.isEmpty()) {
            onResult(CommandResult.Failure("Golf course payload is empty"))
            return
        }
        sendCommand(
            BandCommands.GolfCourseFileGetMaxSize,
            onResult = { sizeRes ->
                when (sizeRes) {
                    is CommandResult.Success -> {
                        val maxSize = (sizeRes.value as? Int) ?: 0
                        if (maxSize > 0 && binaryData.size > maxSize) {
                            onResult(
                                CommandResult.Failure(
                                    "Golf course (${binaryData.size} B) exceeds Band max size ($maxSize B)"
                                )
                            )
                            return@sendCommand
                        }
                        Log.i(TAG, "Pushing Golf Course (${binaryData.size} B, max=$maxSize B) via 0xA100")
                        sendCommand(
                            BandCommands.GolfCourseFileWrite,
                            mapOf("data" to binaryData),
                            onResult = onResult
                        )
                    }
                    is CommandResult.Failure -> {
                        Log.w(TAG, "GolfCourseFileGetMaxSize failed (${sizeRes.error}), attempting direct write")
                        sendCommand(
                            BandCommands.GolfCourseFileWrite,
                            mapOf("data" to binaryData),
                            onResult = onResult
                        )
                    }
                    else -> onResult(sizeRes)
                }
            }
        )
    }

    /**
     * Reads the Band's configured Run on-wrist display metrics (Facility 0xD0, Code 1).
     */
    fun getRunDisplayMetrics(onResult: (Result<List<BandRunDisplayMetric>>) -> Unit) {
        sendCommand(BandCommands.AppDataGetRunMetrics) { res ->
            when (res) {
                is CommandResult.Success -> {
                    val raw = res.value as? ByteArray ?: ByteArray(0)
                    onResult(Result.success(BandActivityMetricsCodec.decodeRunMetrics(raw, bandClass)))
                }
                is CommandResult.Failure -> onResult(Result.failure(Exception(res.error)))
                else -> onResult(Result.failure(Exception("Unexpected response")))
            }
        }
    }

    /**
     * Writes the Band's Run on-wrist display metrics (Facility 0xD0, Code 0).
     */
    fun setRunDisplayMetrics(metrics: List<BandRunDisplayMetric>, onResult: (CommandResult) -> Unit) {
        val bytes = runCatching { BandActivityMetricsCodec.encodeRunMetrics(metrics, bandClass) }
            .getOrElse { e ->
                onResult(CommandResult.Failure(e.message ?: "Invalid Run metrics"))
                return
            }
        sendCommand(BandCommands.AppDataSetRunMetrics, mapOf("data" to bytes), onResult = onResult)
    }

    /**
     * Reads the Band's configured Bike on-wrist display metrics (Facility 0xD0, Code 3).
     */
    fun getBikeDisplayMetrics(onResult: (Result<List<BandBikeDisplayMetric>>) -> Unit) {
        sendCommand(BandCommands.AppDataGetBikeMetrics) { res ->
            when (res) {
                is CommandResult.Success -> {
                    val raw = res.value as? ByteArray ?: ByteArray(0)
                    onResult(Result.success(BandActivityMetricsCodec.decodeBikeMetrics(raw, bandClass)))
                }
                is CommandResult.Failure -> onResult(Result.failure(Exception(res.error)))
                else -> onResult(Result.failure(Exception("Unexpected response")))
            }
        }
    }

    /**
     * Writes the Band's Bike on-wrist display metrics (Facility 0xD0, Code 2).
     */
    fun setBikeDisplayMetrics(metrics: List<BandBikeDisplayMetric>, onResult: (CommandResult) -> Unit) {
        val bytes = runCatching { BandActivityMetricsCodec.encodeBikeMetrics(metrics, bandClass) }
            .getOrElse { e ->
                onResult(CommandResult.Failure(e.message ?: "Invalid Bike metrics"))
                return
            }
        sendCommand(BandCommands.AppDataSetBikeMetrics, mapOf("data" to bytes), onResult = onResult)
    }

    /**
     * Reads the Band's Bike split alert distance multiplier (Facility 0xD0, Code 5).
     */
    fun getBikeSplitMultiplier(onResult: (Result<Int>) -> Unit) {
        sendCommand(BandCommands.AppDataGetBikeSplitDist) { res ->
            when (res) {
                is CommandResult.Success -> onResult(Result.success((res.value as? Int) ?: 5))
                is CommandResult.Failure -> onResult(Result.failure(Exception(res.error)))
                else -> onResult(Result.failure(Exception("Unexpected response")))
            }
        }
    }

    /**
     * Writes the Band's Bike split alert distance multiplier (1..255 km/mi, Facility 0xD0, Code 4).
     */
    fun setBikeSplitMultiplier(multiplier: Int, onResult: (CommandResult) -> Unit) {
        sendCommand(
            BandCommands.AppDataSetBikeSplitDist,
            mapOf("multiplier" to multiplier.coerceIn(1, 255)),
            onResult = onResult
        )
    }

    // ── Native On-Band Reminders (Facility 0xD0) ──

    /**
     * Reads the Band's native Bedtime / Sleep reminder schedule (Facility 0xD0, Code 18).
     */
    fun getSleepNotification(onResult: (Result<BandReminderSchedule>) -> Unit) {
        sendCommand(BandCommands.AppDataGetSleepNotification) { res ->
            when (res) {
                is CommandResult.Success -> {
                    val raw = res.value as? ByteArray ?: ByteArray(0)
                    runCatching { BandRemindersCodec.decodeSleepNotification(raw) }
                        .onSuccess { onResult(Result.success(it)) }
                        .onFailure { onResult(Result.failure(it)) }
                }
                is CommandResult.Failure -> onResult(Result.failure(Exception(res.error)))
                else -> onResult(Result.failure(Exception("Unexpected response")))
            }
        }
    }

    /**
     * Writes the Band's native Bedtime / Sleep reminder schedule (Facility 0xD0, Code 17).
     */
    fun setSleepNotification(schedule: BandReminderSchedule, onResult: (CommandResult) -> Unit) {
        val bytes = BandRemindersCodec.encodeSleepNotification(schedule)
        sendCommand(BandCommands.AppDataSetSleepNotification, mapOf("data" to bytes), onResult = onResult)
    }

    /**
     * Disables the Band's native Bedtime / Sleep reminder (Facility 0xD0, Code 19).
     */
    fun disableSleepNotification(onResult: (CommandResult) -> Unit) {
        sendCommand(BandCommands.AppDataDisableSleepNotification, onResult = onResult)
    }

    /**
     * Reads the Band 2's native Daylight / Light Exposure reminder (Facility 0xD0, Code 22).
     */
    fun getLightExposureNotification(onResult: (Result<BandReminderSchedule>) -> Unit) {
        if (bandClass == BandClass.CARGO) {
            onResult(Result.failure(UnsupportedOperationException("Daylight reminder is Band 2 only")))
            return
        }
        sendCommand(BandCommands.AppDataGetLightExposureNotification) { res ->
            when (res) {
                is CommandResult.Success -> {
                    val raw = res.value as? ByteArray ?: ByteArray(0)
                    runCatching { BandRemindersCodec.decodeLightExposureNotification(raw) }
                        .onSuccess { onResult(Result.success(it)) }
                        .onFailure { onResult(Result.failure(it)) }
                }
                is CommandResult.Failure -> onResult(Result.failure(Exception(res.error)))
                else -> onResult(Result.failure(Exception("Unexpected response")))
            }
        }
    }

    /**
     * Writes the Band 2's native Daylight / Light Exposure reminder (Facility 0xD0, Code 21).
     */
    fun setLightExposureNotification(schedule: BandReminderSchedule, onResult: (CommandResult) -> Unit) {
        if (bandClass == BandClass.CARGO) {
            onResult(CommandResult.Failure("Daylight reminder is Band 2 only"))
            return
        }
        val bytes = BandRemindersCodec.encodeLightExposureNotification(schedule)
        sendCommand(BandCommands.AppDataSetLightExposureNotification, mapOf("data" to bytes), onResult = onResult)
    }

    /**
     * Disables the Band 2's native Daylight / Light Exposure reminder (Facility 0xD0, Code 23).
     */
    fun disableLightExposureNotification(onResult: (CommandResult) -> Unit) {
        if (bandClass == BandClass.CARGO) {
            onResult(CommandResult.Failure("Daylight reminder is Band 2 only"))
            return
        }
        sendCommand(BandCommands.AppDataDisableLightExposureNotification, onResult = onResult)
    }

    /**
     * Send a transient modal dialog popup (pbType = 104).
     * Does NOT save to tile inbox.
     */
    fun sendDialog(title: String, body: String, tileId: UUID? = null, flags: Int = BandNotificationBuilder.Flags.FORCE_DIALOG) {
        val targetId = tileId ?: BandNotificationBuilder.GENERIC_TILE_ID
        if (bandClass == BandClass.CARGO) {
            sendCommandNoWait(
                BandCommands.Notification,
                mapOf("payload" to BandNotificationBuilder.buildBand1GenericDialogPayload(targetId, title, body, forceDialog = flags != 0))
            )
            return
        }
        sendCommandNoWait(
            BandCommands.NotificationProtoBuf,
            BandNotificationBuilder.dialogArgs(title, body, targetId, flags)
        )
    }

    /**
     * Send a notification. Routes to Tile Message on Band 2, or Band 1 binary GenericDialog on Cargo.
     */
    fun sendNotification(title: String, body: String, tileId: UUID? = null) {
        val targetId = tileId ?: BandNotificationBuilder.GENERIC_TILE_ID
        if (bandClass == BandClass.CARGO) {
            sendDialog(title, body, targetId)
            return
        }
        sendTileMessage(title, body, targetId)
    }

    fun sendNotification(title: String, body: String, targetTile: BuiltInTile) {
        if (bandClass == BandClass.CARGO) {
            sendDialog(title, body, targetTile.uuid)
            return
        }
        sendTileMessage(title, body, targetTile.uuid)
    }

    /**
     * Send an incoming, answered, or missed phone call alert to the Band 2.
     * Uses Calls Tile and NotificationPBMessageType.Messaging (101).
     */
    fun sendCallNotification(
        callerName: String,
        callId: Int = (1..65535).random(),
        type: BandCallNotification.CallNotificationType = BandCallNotification.CallNotificationType.Incoming,
        timestampEpochMillis: Long = System.currentTimeMillis(),
        flags: Int = BandCallNotification.Flags.UNMODIFIED
    ) {
        sendCommandNoWait(
            BandCommands.NotificationProtoBuf,
            BandCallNotification.callArgs(callerName, callId, type, timestampEpochMillis, flags)
        )
    }

    /**
     * Clears all notifications, dialogs, and badging from the given tile.
     * Routes to Band 1 (Cargo) binary Notification (Facility 0xCC, Code 0, ID 102) on Band 1,
     * and Band 2 ProtoBuf Notification (Facility 0xCC, Code 5, pbType 105) on Band 2.
     */
    fun clearTile(tileId: UUID, onResult: ((CommandResult) -> Unit)? = null) {
        if (bandClass == BandClass.CARGO) {
            val payload = BandNotificationBuilder.buildBand1ClearTilePayload(tileId)
            if (onResult != null) {
                sendCommand(
                    BandCommands.Notification,
                    mapOf("payload" to payload),
                    onResult = onResult
                )
            } else {
                sendCommandNoWait(
                    BandCommands.Notification,
                    mapOf("payload" to payload)
                )
            }
            return
        }
        if (onResult != null) {
            sendCommand(
                BandCommands.NotificationProtoBuf,
                BandNotificationBuilder.clearTileArgs(tileId),
                onResult = onResult
            )
        } else {
            sendCommandNoWait(
                BandCommands.NotificationProtoBuf,
                BandNotificationBuilder.clearTileArgs(tileId)
            )
        }
    }

    /**
     * Clears a specific page from the given tile.
     * Routes to Band 1 (Cargo) binary Notification (Facility 0xCC, Code 0, ID 103) on Band 1,
     * and Band 2 ProtoBuf Notification (Facility 0xCC, Code 5, pbType 105) on Band 2.
     */
    fun clearPage(tileId: UUID, pageId: UUID, onResult: ((CommandResult) -> Unit)? = null) {
        if (bandClass == BandClass.CARGO) {
            val payload = BandNotificationBuilder.buildBand1ClearPagePayload(tileId, pageId)
            if (onResult != null) {
                sendCommand(
                    BandCommands.Notification,
                    mapOf("payload" to payload),
                    onResult = onResult
                )
            } else {
                sendCommandNoWait(
                    BandCommands.Notification,
                    mapOf("payload" to payload)
                )
            }
            return
        }
        if (onResult != null) {
            sendCommand(
                BandCommands.NotificationProtoBuf,
                BandNotificationBuilder.clearPageArgs(tileId, pageId),
                onResult = onResult
            )
        } else {
            sendCommandNoWait(
                BandCommands.NotificationProtoBuf,
                BandNotificationBuilder.clearPageArgs(tileId, pageId)
            )
        }
    }

    fun playVibration(pattern: BandVibration.Pattern) {
        if (pattern.code > 0x1D) {
            Log.w(
                TAG,
                "Vibration pattern ${pattern.name} (code 0x%02X) is outside official AdminVibrationType enum (0x00..0x1D)".format(
                    pattern.code
                )
            )
        }
        sendCommandNoWait(
            BandCommands.HapticPlayVibrationStream,
            mapOf("pattern" to pattern.code)
        )
    }

    fun playVibration(patternId: Int) {
        sendCommandNoWait(
            BandCommands.HapticPlayVibrationStream,
            mapOf("pattern" to patternId)
        )
    }

    fun syncTime() {
        sendCommand(
            BandCommands.TimeSetUtcTime,
            mapOf("time" to BandTimeUtil.nowTicks())
        )
    }

    /**
     * Synchronizes both UTC time and local timezone/DST rules to the Band.
     * Runs on the serialized command queue so it never collides with other RFCOMM traffic.
     */
    fun syncClockAndTimezone(onResult: ((CommandResult) -> Unit)? = null) {
        sendCommand(
            BandCommands.TimeSetUtcTime,
            mapOf("time" to BandTimeUtil.nowTicks())
        ) { timeResult ->
            if (timeResult is CommandResult.Failure) {
                onResult?.invoke(timeResult)
                return@sendCommand
            }
            sendCommand(
                BandCommands.SystemSettingsSetTimeZone,
                mapOf("tz" to TimeZoneStruct.current())
            ) { tzResult ->
                if (tzResult is CommandResult.Failure) {
                    Log.w(TAG, "SystemSettings_SetTimeZone warning: ${tzResult.error}")
                }
                onResult?.invoke(tzResult)
            }
        }
    }

    /** Reads the user profile & unit settings stored on the Band via Profile_GetDataApp. */
    fun getUserProfile(onResult: (Result<ProfileStruct>) -> Unit) {
        sendCommand(BandCommands.ProfileGetDataApp) { result ->
            when (result) {
                is CommandResult.Success -> {
                    val parsed = result.value as? ProfileStruct
                    if (parsed != null) {
                        onResult(Result.success(parsed))
                    } else {
                        onResult(Result.failure(IllegalStateException("Unexpected profile payload")))
                    }
                }
                is CommandResult.RawBytes -> {
                    onResult(Result.success(ProfileStruct.parse(result.data)))
                }
                is CommandResult.Failure -> {
                    onResult(Result.failure(IllegalStateException(result.error)))
                }
            }
        }
    }

    /** Pushes edited user profile & unit settings to the Band via Profile_SetDataApp. */
    fun setUserProfile(profile: ProfileStruct, onResult: ((CommandResult) -> Unit)? = null) {
        sendCommand(
            BandCommands.ProfileSetDataApp,
            mapOf("profile" to profile),
            onResult
        )
    }

    /** Syncs daily step & calorie goals to the Band via GoalTracker_Set. */
    fun setDailyGoals(
        steps: Int,
        calories: Int,
        distance: Int = 0,
        floors: Int = 0,
        onResult: ((CommandResult) -> Unit)? = null
    ) {
        sendCommand(
            BandCommands.GoalTrackerSet,
            mapOf(
                "steps" to steps.coerceIn(500, 100_000),
                "calories" to calories.coerceIn(0, 10_000),
                "distance" to distance.coerceAtLeast(0),
                "floors" to floors.coerceAtLeast(0)
            ),
            onResult
        )
    }

    fun setOobeStage(stage: Int, onResult: ((CommandResult) -> Unit)? = null) {
        sendCommand(BandCommands.OobeSetStage, mapOf("stage" to stage), onResult)
    }

    fun finalizeOobe(onResult: ((CommandResult) -> Unit)? = null) {
        val isCargo = (bandClass == BandClass.CARGO)
        if (!isRfcommConnected) {
            if (isCargo) {
                sendCommand(BandCommands.SystemSettingsOobeCompleteSet, emptyMap()) { _ ->
                    sendCommand(BandCommands.UIEndConnectedOOBE, emptyMap()) { _ ->
                        sendCommand(
                            BandCommands.FireballUINavigateToScreen,
                            mapOf("screen" to CargoScreen.OOBE_PRES_BUTTON_TO_START)
                        ) { r1 ->
                            sendCommand(BandCommands.HapticPlayVibrationStream, mapOf("pattern" to 6)) { _ ->
                                onResult?.invoke(r1)
                            }
                        }
                    }
                }
            } else {
                sendCommand(BandCommands.OobeFinalize, emptyMap()) { r1 ->
                    sendCommand(BandCommands.HapticPlayVibrationStream, mapOf("pattern" to 6)) { _ ->
                        onResult?.invoke(r1)
                    }
                }
            }
            return
        }

        Thread({
            if (isCargo) {
                Log.i(TAG, "Finalizing Band 1 (Cargo) OOBE...")
                executeRfcommCommandSync(
                    "FireballUI_NavigateToScreen",
                    BandCommands.FireballUINavigateToScreen,
                    mapOf("screen" to CargoScreen.OOBE_ALMOST_THERE)
                )
                Thread.sleep(150)

                val oobeSetResult = executeRfcommCommandSync(
                    "SystemSettings_OobeCompleteSet",
                    BandCommands.SystemSettingsOobeCompleteSet
                )
                Log.i(TAG, "Band 1 SystemSettings_OobeCompleteSet: $oobeSetResult")
                Thread.sleep(150)

                val endOobeResult = executeRfcommCommandSync(
                    "UI_EndConnectedOOBE",
                    BandCommands.UIEndConnectedOOBE
                )
                Log.i(TAG, "Band 1 UI_EndConnectedOOBE: $endOobeResult")
                Thread.sleep(150)

                var navResult = executeRfcommCommandSync(
                    "FireballUI_NavigateToScreen",
                    BandCommands.FireballUINavigateToScreen,
                    mapOf("screen" to CargoScreen.OOBE_PRES_BUTTON_TO_START)
                )
                Log.i(TAG, "Band 1 FireballUI_NavigateToScreen(22): $navResult")
                if (navResult is CommandResult.Failure) {
                    navResult = executeRfcommCommandSync(
                        "FireballUI_NavigateToScreen",
                        BandCommands.FireballUINavigateToScreen,
                        mapOf("screen" to CargoScreen.HOME)
                    )
                }

                executeRfcommCommandSync(
                    "Haptic_PlayVibrationStream",
                    BandCommands.HapticPlayVibrationStream,
                    mapOf("pattern" to 6)
                )
                val finalRes = if (navResult is CommandResult.Success || oobeSetResult is CommandResult.Success) {
                    CommandResult.Success("Band 1 OOBE finalized successfully")
                } else {
                    CommandResult.Failure("Band 1 OOBE finalization failed: ${(navResult as? CommandResult.Failure)?.error}")
                }
                mainHandler.post { onResult?.invoke(finalRes) }
                return@Thread
            }

            // Band 2 (Envoy) Flow:
            executeRfcommCommandSync("Oobe_SetStage", BandCommands.OobeSetStage, mapOf("stage" to 8))
            Thread.sleep(150)

            // Upload dummy ephemeris before finalizing
            try {
                val dummyEphemeris = BandTimeUtil.buildDummyEphemerisFile()
                executeRfcommCommandSync(
                    "SystemSettings_SetEphemerisFile",
                    BandCommands.SystemSettingsSetEphemerisFile,
                    mapOf("ephemeris" to dummyEphemeris)
                )
            } catch (e: Exception) {
                Log.w(TAG, "Ephemeris write exception non-fatal: ${e.message}")
            }
            Thread.sleep(150)

            var r1 = executeRfcommCommandSync("Oobe_Finalize", BandCommands.OobeFinalize)
            if (r1 is CommandResult.Failure) {
                Log.w(TAG, "Oobe_Finalize failed: ${r1.error}. Trying bypass fallback...")
                executeRfcommCommandSync("SystemSettings_OobeCompleteSet", BandCommands.SystemSettingsOobeCompleteSet)
                Thread.sleep(150)
                val nav = executeRfcommCommandSync(
                    "FireballUI_NavigateToScreen",
                    BandCommands.FireballUINavigateToScreen,
                    mapOf("screen" to CargoScreen.OOBE_PRES_BUTTON_TO_START)
                )
                if (nav is CommandResult.Success) {
                    r1 = CommandResult.Success("OOBE completed via bypass navigation")
                }
            }
            executeRfcommCommandSync(
                "Haptic_PlayVibrationStream",
                BandCommands.HapticPlayVibrationStream,
                mapOf("pattern" to 6)
            )
            mainHandler.post { onResult?.invoke(r1) }
        }, "BandFinalizeThread").start()
    }

    fun completeOobe(onResult: ((CommandResult) -> Unit)? = null) {
        finalizeOobe(onResult)
    }

    /**
     * Configures quick canned phone call responses (up to 4 responses, indices 0..3).
     */
    fun setPhoneCallResponses(
        responses: List<String>,
        onResult: ((CommandResult) -> Unit)? = null
    ) {
        commandExecutor.execute {
            if (!isRfcommConnected) {
                mainHandler.post { onResult?.invoke(CommandResult.Failure("Band not connected")) }
                return@execute
            }
            var lastResult: CommandResult = CommandResult.Success("Call responses updated")
            for (i in 0 until minOf(4, responses.size)) {
                val res = executeRfcommCommandSync(
                    "FireballUI_SetSmsResponse",
                    BandCommands.FireballUISetSmsResponse,
                    mapOf("index" to i, "message" to responses[i])
                )
                if (res is CommandResult.Failure) lastResult = res
            }
            mainHandler.post { onResult?.invoke(lastResult) }
        }
    }

    /**
     * Configures quick canned SMS text responses (up to 4 responses, indices 4..7).
     */
    fun setSmsResponses(
        responses: List<String>,
        onResult: ((CommandResult) -> Unit)? = null
    ) {
        commandExecutor.execute {
            if (!isRfcommConnected) {
                mainHandler.post { onResult?.invoke(CommandResult.Failure("Band not connected")) }
                return@execute
            }
            var lastResult: CommandResult = CommandResult.Success("SMS responses updated")
            for (i in 0 until minOf(4, responses.size)) {
                val res = executeRfcommCommandSync(
                    "FireballUI_SetSmsResponse",
                    BandCommands.FireballUISetSmsResponse,
                    mapOf("index" to (i + 4), "message" to responses[i])
                )
                if (res is CommandResult.Failure) lastResult = res
            }
            mainHandler.post { onResult?.invoke(lastResult) }
        }
    }

    /**
     * Writes all 8 quick responses (0..3 Call, 4..7 SMS/Messages) sequentially on the RFCOMM command queue.
     */
    fun setAllQuickResponses(
        callResponses: List<String>,
        smsResponses: List<String>,
        onResult: ((CommandResult) -> Unit)? = null
    ) {
        commandExecutor.execute {
            if (!isRfcommConnected) {
                mainHandler.post { onResult?.invoke(CommandResult.Failure("Band not connected")) }
                return@execute
            }
            var lastFailure: CommandResult.Failure? = null
            for (i in 0 until 4) {
                val res = executeRfcommCommandSync(
                    "FireballUI_SetSmsResponse",
                    BandCommands.FireballUISetSmsResponse,
                    mapOf("index" to i, "message" to callResponses.getOrElse(i) { "" })
                )
                if (res is CommandResult.Failure) lastFailure = res
            }
            for (i in 0 until 4) {
                val res = executeRfcommCommandSync(
                    "FireballUI_SetSmsResponse",
                    BandCommands.FireballUISetSmsResponse,
                    mapOf("index" to (i + 4), "message" to smsResponses.getOrElse(i) { "" })
                )
                if (res is CommandResult.Failure) lastFailure = res
            }
            val finalResult = lastFailure ?: CommandResult.Success("Quick replies synced to Band")
            mainHandler.post { onResult?.invoke(finalResult) }
        }
    }

    /**
     * Reads all 8 canned quick responses (0..3 Call, 4..7 SMS/Messages) from the Band.
     */
    fun getAllQuickResponses(onResult: (Result<Pair<List<String>, List<String>>>) -> Unit) {
        commandExecutor.execute {
            if (!isRfcommConnected) {
                mainHandler.post { onResult(Result.failure(IllegalStateException("Band not connected"))) }
                return@execute
            }
            val res = executeRfcommCommandSync(
                "FireballUI_GetAllSmsResponse",
                BandCommands.FireballUIGetAllSmsResponse,
                emptyMap(),
                timeoutMs = 10000L
            )
            val parsed = when (res) {
                is CommandResult.Success -> {
                    @Suppress("UNCHECKED_CAST")
                    val all = res.value as? List<String>
                    if (all != null && all.size >= 8) Result.success(all.subList(0, 4) to all.subList(4, 8))
                    else Result.failure(IllegalStateException("Unexpected quick response payload"))
                }
                is CommandResult.Failure -> Result.failure(IllegalStateException(res.error))
                is CommandResult.RawBytes -> {
                    val all = parseAllQuickResponses(res.data)
                    Result.success(all.subList(0, 4) to all.subList(4, 8))
                }
            }
            mainHandler.post { onResult(parsed) }
        }
    }

    /**
     * Pushes upcoming Calendar events to the Band's native Calendar tile (up to 8 events).
     * Matches CargoDeviceClient.sendCalendarEvents: clears existing events first, then writes each
     * event via Notification_ProtoBuf (pbType = 102 / CalendarUpdate).
     */
    fun sendCalendarEvents(
        events: List<BandCalendarEvent>,
        onResult: ((CommandResult) -> Unit)? = null
    ) {
        commandExecutor.execute {
            if (!isRfcommConnected || !isReadyForTileOperations()) {
                mainHandler.post { onResult?.invoke(CommandResult.Failure("Band not connected")) }
                return@execute
            }
            try {
                // 1. Clear stale events from Calendar tile
                val clearRes = executeRfcommCommandSync(
                    "Notification_ProtoBuf_ClearCalendar",
                    BandCommands.NotificationProtoBuf,
                    BandNotificationBuilder.clearTileArgs(BuiltInTile.Calendar.uuid),
                    emitResultToCallback = false,
                    timeoutMs = 10000L
                )
                if (clearRes is CommandResult.Failure) {
                    Log.w(TAG, "ClearCalendar warning (continuing): ${clearRes.error}")
                }

                // 2. Push up to 8 upcoming events
                val capped = events.take(BandCalendarSyncEngine.MAX_BAND_CALENDAR_EVENTS)
                var lastFailure: CommandResult.Failure? = null
                for (event in capped) {
                    val res = executeRfcommCommandSync(
                        "Notification_ProtoBuf_CalendarUpdate",
                        BandCommands.NotificationProtoBuf,
                        BandNotificationBuilder.calendarUpdateArgs(event),
                        emitResultToCallback = false,
                        timeoutMs = 10000L
                    )
                    if (res is CommandResult.Failure) {
                        lastFailure = res
                        Log.w(TAG, "Calendar event push failed ('${event.title}'): ${res.error}")
                    }
                }
                val result = lastFailure ?: CommandResult.Success("Synced ${capped.size} calendar event(s)")
                Log.i(TAG, "Calendar tile sync completed: ${capped.size} event(s), result=$result")
                mainHandler.post { onResult?.invoke(result) }
            } catch (e: Exception) {
                Log.e(TAG, "sendCalendarEvents failed: ${e.message}", e)
                mainHandler.post { onResult?.invoke(CommandResult.Failure("Calendar sync failed: ${e.message}")) }
            }
        }
    }

    /**
     * Pushes live Open-Meteo weather forecast pages to the Band's native Weather tile.
     * Optionally uploads the official Weather layouts (0=LastUpdated, 1=Weather) and 10 condition icons first.
     */
    fun syncWeatherTile(
        forecast: BandWeatherForecast,
        use24HourClock: Boolean,
        uploadLayoutsAndIcons: Boolean = false,
        onResult: ((CommandResult) -> Unit)? = null
    ) {
        commandExecutor.execute {
            if (!isRfcommConnected || !isReadyForTileOperations()) {
                mainHandler.post { onResult?.invoke(CommandResult.Failure("Band not connected")) }
                return@execute
            }
            try {
                val weatherTileId = BuiltInTile.Weather.uuid
                if (uploadLayoutsAndIcons) {
                    val layouts = BandTileInstaller.getStockPageLayouts(weatherTileId, bandClass)
                    layouts.forEachIndexed { layoutIdx, blob ->
                        val pkt = BandTileInstaller.buildSetPageLayoutPacket(weatherTileId, layoutIdx, blob)
                        val r = executeRfcommRawBytesSync(pkt, "DynamicPageLayout_Set_Weather_$layoutIdx", timeoutMs = 15000L)
                        if (r is CommandResult.Failure) {
                            Log.w(TAG, "Weather layout $layoutIdx upload warning: ${r.error}")
                        }
                    }
                    val weatherIcons = BandTileInstaller.loadWeatherConditionIconsRle()
                    if (weatherIcons.isNotEmpty()) {
                        val iconPkt = BandTileInstaller.buildRegisterAppPacket(weatherTileId, weatherIcons)
                        val r = executeRfcommRawBytesSync(iconPkt, "DynamicApp_RegisterWeatherIcons", timeoutMs = 20000L)
                        if (r is CommandResult.Failure) {
                            Log.w(TAG, "Weather icons upload warning: ${r.error}")
                        }
                    }
                }

                // Clear old weather pages before writing fresh pages
                executeRfcommCommandSync(
                    "Notification_ProtoBuf_ClearWeather",
                    BandCommands.NotificationProtoBuf,
                    BandNotificationBuilder.clearTileArgs(weatherTileId),
                    emitResultToCallback = false,
                    timeoutMs = 10000L
                )

                val packets = BandWeatherEngine.buildWeatherTilePackets(forecast, use24HourClock, weatherTileId)
                var lastFailure: CommandResult.Failure? = null
                for ((idx, pkt) in packets.withIndex()) {
                    val res = executeRfcommRawBytesSync(pkt, "SetPages_Weather_$idx", timeoutMs = 15000L)
                    if (res is CommandResult.Failure) {
                        lastFailure = res
                        Log.w(TAG, "Weather page $idx push failed: ${res.error}")
                    }
                }
                val result = lastFailure ?: CommandResult.Success("Weather synced (${forecast.summaryText})")
                Log.i(TAG, "Weather tile sync finished (${packets.size} pages): $result")
                mainHandler.post { onResult?.invoke(result) }
            } catch (e: Exception) {
                Log.e(TAG, "syncWeatherTile failed: ${e.message}", e)
                mainHandler.post { onResult?.invoke(CommandResult.Failure("Weather sync failed: ${e.message}")) }
            }
        }
    }

    /**
     * Reads the TileSettings bitmask for a specific tile (Facility 0xD4, Code 13).
     */
    fun getTileSettingsMask(tileId: UUID, onResult: (Result<Int>) -> Unit) {
        commandExecutor.execute {
            if (!isRfcommConnected || !isReadyForTileOperations()) {
                mainHandler.post { onResult(Result.failure(IllegalStateException("Band not connected"))) }
                return@execute
            }
            val res = executeRfcommCommandSync(
                "InstalledAppList_GetSettingsMask",
                BandCommands.InstalledAppListGetSettingsMask,
                mapOf("tileId" to tileId),
                emitResultToCallback = false,
                timeoutMs = 10000L
            )
            val parsed = when (res) {
                is CommandResult.Success -> {
                    val mask = res.value as? Int
                    if (mask != null) Result.success(mask)
                    else Result.failure(IllegalStateException("Invalid settings mask"))
                }
                is CommandResult.Failure -> Result.failure(IllegalStateException(res.error))
                is CommandResult.RawBytes -> {
                    if (res.data.size >= 2) {
                        Result.success((res.data[0].toInt() and 0xFF) or ((res.data[1].toInt() and 0xFF) shl 8))
                    } else Result.failure(IllegalStateException("Short settings mask payload"))
                }
            }
            mainHandler.post { onResult(parsed) }
        }
    }

    /**
     * Updates the TileSettings bitmask for a specific tile on the Band (Facility 0xD4, Code 14).
     */
    fun setTileSettingsMask(
        tileId: UUID,
        settingsMask: Int,
        onResult: ((CommandResult) -> Unit)? = null
    ) {
        commandExecutor.execute {
            if (!isRfcommConnected || !isReadyForTileOperations()) {
                mainHandler.post { onResult?.invoke(CommandResult.Failure("Band not connected")) }
                return@execute
            }
            val res = executeRfcommCommandSync(
                "InstalledAppList_SetSettingsMask",
                BandCommands.InstalledAppListSetSettingsMask,
                mapOf("tileId" to tileId, "settingsMask" to settingsMask),
                emitResultToCallback = false,
                timeoutMs = 10000L
            )
            Log.i(TAG, "setTileSettingsMask($tileId, 0x${settingsMask.toString(16)}) -> $res")
            mainHandler.post { onResult?.invoke(res) }
        }
    }

    /**
     * Upgrades an already-installed Music tile on Band 2 to the official-style 2-page Metro IconButton
     * layout (registers all 9 icons, uploads Playback + Volume layouts, clears old pages, and pushes
     * fresh track + volume pages). On Band 1 (Cargo), refreshes the single-page layout.
     */
    fun upgradeMusicTile(onResult: ((CommandResult) -> Unit)? = null) {
        commandExecutor.execute {
            if (!isRfcommConnected || !isReadyForTileOperations()) {
                mainHandler.post { onResult?.invoke(CommandResult.Failure("Band not connected")) }
                return@execute
            }
            try {
                val tileId = BandTileInstaller.MUSIC_TILE_ID
                if (bandClass != BandClass.CARGO) {
                    val icons = BandMediaManager.buildMusicTileIconsRle(mainSize = bandClass.tileIconPreferredSize)
                    val regPacket = BandTileInstaller.buildRegisterAppPacket(tileId, icons)
                    val regRes = executeRfcommRawBytesSync(regPacket, "DynamicApp_RegisterMusicIcons", timeoutMs = 25000L)
                    if (regRes is CommandResult.Failure) {
                        Log.w(TAG, "Music icon registration warning: ${regRes.error}")
                    }
                    executeRfcommRawBytesSync(
                        BandTileInstaller.buildSetTileIconIndexPacket(tileId, BandTileInstaller.CODE_DYNAMIC_APP_SET_TILE_INDEX, 0),
                        "DynamicApp_SetMusicTileIconIdx",
                        timeoutMs = 10000L
                    )
                    executeRfcommRawBytesSync(
                        BandTileInstaller.buildSetTileIconIndexPacket(tileId, BandTileInstaller.CODE_DYNAMIC_APP_SET_BADGE_INDEX, 1),
                        "DynamicApp_SetMusicBadgeIconIdx",
                        timeoutMs = 10000L
                    )
                }

                val layouts = BandTileInstaller.getStockPageLayouts(tileId, bandClass)
                var lastFailure: CommandResult.Failure? = null
                layouts.forEachIndexed { idx, blob ->
                    val pkt = BandTileInstaller.buildSetPageLayoutPacket(tileId, idx, blob)
                    val r = executeRfcommRawBytesSync(pkt, "DynamicPageLayout_Set_Music_$idx", timeoutMs = 20000L)
                    if (r is CommandResult.Failure) {
                        lastFailure = r
                        Log.w(TAG, "Music layout $idx upload failed: ${r.error}")
                    }
                }

                // Clear stale pages before pushing fresh Playback + Volume pages
                executeRfcommCommandSync(
                    "Notification_ProtoBuf_ClearMusic",
                    BandCommands.NotificationProtoBuf,
                    BandNotificationBuilder.clearTileArgs(tileId),
                    emitResultToCallback = false,
                    timeoutMs = 10000L
                )

                val result = lastFailure ?: CommandResult.Success("Music Player upgraded on Band")
                mainHandler.post {
                    BandMediaManager.refreshActiveSession()
                    BandMediaManager.syncTrackToBand(this)
                    onResult?.invoke(result)
                }
            } catch (e: Exception) {
                Log.e(TAG, "upgradeMusicTile failed: ${e.message}", e)
                mainHandler.post { onResult?.invoke(CommandResult.Failure("Music upgrade failed: ${e.message}")) }
            }
        }
    }

    fun navigateToScreen(screen: Int, onResult: ((CommandResult) -> Unit)? = null) {
        sendCommand(BandCommands.FireballUINavigateToScreen, mapOf("screen" to screen), onResult)
    }

    fun enableRetailDemoMode(onResult: ((CommandResult) -> Unit)? = null) {
        sendCommand(BandCommands.SystemSettingsEnableDemoMode, emptyMap(), onResult)
    }

    fun disableRetailDemoMode(onResult: ((CommandResult) -> Unit)? = null) {
        sendCommand(BandCommands.SystemSettingsDisableDemoMode, emptyMap(), onResult)
    }

    fun checkOobeCompleted(onResult: (Boolean?) -> Unit) {
        sendCommand(BandCommands.SystemSettingsOobeCompleteGet, emptyMap()) { res ->
            if (res is CommandResult.Success) {
                onResult(res.value as? Boolean)
            } else {
                onResult(null)
            }
        }
    }

    /**
     * Executes the complete Out-Of-Box Experience (OOBE) provisioning sequence
     * for a new or factory-reset Microsoft Band (Band 1 Cargo or Band 2 Envoy) without requiring Microsoft servers:
     *   1. Prepare device -> Band 1 navigates to screen 21 (Almost There), Band 2 advances OOBE stage to 8
     *   2. Sync UTC Time (Windows FILETIME ticks)
     *   3. Configure Timezone & DST transition dates
     *   4. Push User Profile biometrics with valid non-zero units
     *   5. Configure default Daily Goals (5,000 steps, 5,000 calories via GoalTrackerSet)
     *   5b. Configure default Quick Responses (Calls 0..3, SMS 4..7)
     *   5c. (Band 2 only) Upload GPS Ephemeris file
     *   6. Finalize OOBE -> Band 1 sends SystemSettings_OobeCompleteSet + UI_EndConnectedOOBE + Screen 22,
     *                       Band 2 sends OobeFinalize (or bypass) -> Wrist shows "Press power button to begin"
     *   7. Play feedback vibration
     */
    fun provisionNewBand(
        profile: ProfileStruct = ProfileStruct.defaultProfile(),
        onProgress: (step: String, progress: Float) -> Unit,
        onResult: (CommandResult) -> Unit
    ) {
        if (!isConnected || !isRfcommConnected) {
            onResult(CommandResult.Failure("Band is not connected"))
            return
        }

        Thread({
            val isCargo = (bandClass == BandClass.CARGO)
            val modelName = if (isCargo) "Microsoft Band (1st Gen)" else "Microsoft Band 2"
            Log.i(TAG, "Starting full $modelName OOBE provisioning sequence (Class: $bandClass)...")

            fun reportProgress(step: String, progress: Float) {
                mainHandler.post { onProgress(step, progress) }
            }

            try {
                // Step 1: Set OOBE screen / stage -> Wrist displays "Almost there..."
                reportProgress("Preparing device for setup...", 0.10f)
                if (isCargo) {
                    executeRfcommCommandSync(
                        "FireballUI_NavigateToScreen",
                        BandCommands.FireballUINavigateToScreen,
                        mapOf("screen" to CargoScreen.OOBE_ALMOST_THERE)
                    )
                } else {
                    executeRfcommCommandSync(
                        "Oobe_SetStage",
                        BandCommands.OobeSetStage,
                        mapOf("stage" to 8)
                    )
                }
                Thread.sleep(300)

                // Step 2: Sync UTC Time (Windows FILETIME ticks)
                reportProgress("Synchronizing UTC Time...", 0.25f)
                executeRfcommCommandSync(
                    "Time_SetUtcTime",
                    BandCommands.TimeSetUtcTime,
                    mapOf("time" to BandTimeUtil.nowTicks())
                )
                Thread.sleep(200)

                // Step 3: Configure TimeZone
                reportProgress("Configuring Time Zone...", 0.40f)
                try {
                    val tzResult = executeRfcommCommandSync(
                        "SystemSettings_SetTimeZone",
                        BandCommands.SystemSettingsSetTimeZone,
                        mapOf("tz" to TimeZoneStruct.current())
                    )
                    if (tzResult is CommandResult.Failure) {
                        Log.w(TAG, "TimeZone config non-fatal status: ${tzResult.error}")
                    }
                } catch (e: Exception) {
                    Log.w(TAG, "TimeZone config exception non-fatal: ${e.message}")
                }
                Thread.sleep(200)

                // Step 4: Upload User Profile biometrics
                reportProgress("Uploading User Profile...", 0.55f)
                try {
                    val profResult = executeRfcommCommandSync(
                        "Profile_SetDataApp",
                        BandCommands.ProfileSetDataApp,
                        mapOf("profile" to profile)
                    )
                    if (profResult is CommandResult.Failure) {
                        Log.w(TAG, "Profile upload non-fatal status: ${profResult.error}")
                    }
                } catch (e: Exception) {
                    Log.w(TAG, "Profile upload exception non-fatal: ${e.message}")
                }
                Thread.sleep(200)

                // Step 5: Configure Daily Goals
                reportProgress("Configuring Daily Goals...", 0.68f)
                try {
                    val goalResult = executeRfcommCommandSync(
                        "GoalTracker_Set",
                        BandCommands.GoalTrackerSet,
                        mapOf("steps" to 5000, "calories" to 5000)
                    )
                    if (goalResult is CommandResult.Failure) {
                        Log.w(TAG, "GoalTracker_Set non-fatal: ${goalResult.error}")
                    }
                } catch (e: Exception) {
                    Log.w(TAG, "GoalTracker_Set exception non-fatal: ${e.message}")
                }
                Thread.sleep(200)

                // Step 5b: Configure Default Quick Canned Responses (Phone & SMS)
                reportProgress("Setting Quick Responses...", 0.78f)
                try {
                    val defaultCallResponses = listOf(
                        "Can't pick up right now!",
                        "I'll call you back later!",
                        "Can you call me again later?",
                        ""
                    )
                    for (i in defaultCallResponses.indices) {
                        executeRfcommCommandSync(
                            "FireballUI_SetSmsResponse",
                            BandCommands.FireballUISetSmsResponse,
                            mapOf("index" to i, "message" to defaultCallResponses[i])
                        )
                    }

                    val defaultSmsResponses = listOf(
                        "Yes!",
                        "No!",
                        "OK",
                        ""
                    )
                    for (i in defaultSmsResponses.indices) {
                        executeRfcommCommandSync(
                            "FireballUI_SetSmsResponse",
                            BandCommands.FireballUISetSmsResponse,
                            mapOf("index" to (i + 4), "message" to defaultSmsResponses[i])
                        )
                    }
                } catch (e: Exception) {
                    Log.w(TAG, "Setting quick canned responses non-fatal: ${e.message}")
                }
                Thread.sleep(200)

                // Step 5c: Upload GPS Ephemeris file (Band 2 / Envoy only - Band 1 has no GPS chip)
                if (!isCargo) {
                    reportProgress("Writing GPS Ephemeris...", 0.85f)
                    try {
                        val dummyEphemeris = BandTimeUtil.buildDummyEphemerisFile()
                        val ephResult = executeRfcommCommandSync(
                            "SystemSettings_SetEphemerisFile",
                            BandCommands.SystemSettingsSetEphemerisFile,
                            mapOf("ephemeris" to dummyEphemeris)
                        )
                        Log.i(TAG, "SystemSettings_SetEphemerisFile result: $ephResult")
                    } catch (e: Exception) {
                        Log.w(TAG, "Ephemeris write exception non-fatal: ${e.message}")
                    }
                    Thread.sleep(200)
                }

                // Step 6: Finalize OOBE
                reportProgress("Finalizing OOBE...", 0.92f)
                if (isCargo) {
                    // Band 1 (Cargo) completion sequence:
                    // 1. Mark OOBE complete in system settings
                    val oobeSetResult = executeRfcommCommandSync(
                        "SystemSettings_OobeCompleteSet",
                        BandCommands.SystemSettingsOobeCompleteSet
                    )
                    Log.i(TAG, "Band 1 SystemSettings_OobeCompleteSet: $oobeSetResult")
                    Thread.sleep(150)

                    // 2. Signal UI subsystem that connected OOBE is finished
                    val endOobeResult = executeRfcommCommandSync(
                        "UI_EndConnectedOOBE",
                        BandCommands.UIEndConnectedOOBE
                    )
                    Log.i(TAG, "Band 1 UI_EndConnectedOOBE: $endOobeResult")
                    Thread.sleep(150)

                    // 3. Direct UI transition to OobePresButtonToStart screen (screen = 22)
                    var navResult = executeRfcommCommandSync(
                        "FireballUI_NavigateToScreen",
                        BandCommands.FireballUINavigateToScreen,
                        mapOf("screen" to CargoScreen.OOBE_PRES_BUTTON_TO_START)
                    )
                    Log.i(TAG, "Band 1 FireballUI_NavigateToScreen(22): $navResult")
                    if (navResult is CommandResult.Failure) {
                        navResult = executeRfcommCommandSync(
                            "FireballUI_NavigateToScreen",
                            BandCommands.FireballUINavigateToScreen,
                            mapOf("screen" to CargoScreen.HOME)
                        )
                        Log.i(TAG, "Band 1 FireballUI_NavigateToScreen(1) fallback: $navResult")
                    }
                } else {
                    // Band 2 (Envoy) completion sequence:
                    var finResult = executeRfcommCommandSync("Oobe_Finalize", BandCommands.OobeFinalize)
                    if (finResult is CommandResult.Failure) {
                        Log.w(TAG, "Oobe_Finalize status: ${finResult.error}. Initiating community OOBE bypass...")

                        val oobeSetResult = executeRfcommCommandSync(
                            "SystemSettings_OobeCompleteSet",
                            BandCommands.SystemSettingsOobeCompleteSet
                        )
                        Log.i(TAG, "SystemSettings_OobeCompleteSet result: $oobeSetResult")
                        Thread.sleep(200)

                        val navResult = executeRfcommCommandSync(
                            "FireballUI_NavigateToScreen",
                            BandCommands.FireballUINavigateToScreen,
                            mapOf("screen" to CargoScreen.OOBE_PRES_BUTTON_TO_START)
                        )
                        Log.i(TAG, "FireballUI_NavigateToScreen(22) result: $navResult")
                        Thread.sleep(200)

                        if (navResult !is CommandResult.Success && oobeSetResult !is CommandResult.Success) {
                            val navHomeResult = executeRfcommCommandSync(
                                "FireballUI_NavigateToScreen",
                                BandCommands.FireballUINavigateToScreen,
                                mapOf("screen" to CargoScreen.HOME)
                            )
                            Log.i(TAG, "FireballUI_NavigateToScreen(1) result: $navHomeResult")
                            if (navHomeResult !is CommandResult.Success) {
                                throw IllegalStateException("Oobe_Finalize failed: ${finResult.error}")
                            }
                        }
                    }
                }
                Thread.sleep(200)

                // Step 7: Celebration haptic vibration
                executeRfcommCommandSync(
                    "Haptic_PlayVibrationStream",
                    BandCommands.HapticPlayVibrationStream,
                    mapOf("pattern" to 6)
                )

                reportProgress("Setup complete! Press the power button on your Band.", 1.0f)
                mainHandler.post {
                    onResult(CommandResult.Success("$modelName provisioned successfully"))
                }
            } catch (e: Exception) {
                Log.e(TAG, "Exception during provisioning: ${e.message}", e)
                // Attempt emergency rescue finalization and screen navigation
                try {
                    executeRfcommCommandSync(
                        "SystemSettings_OobeCompleteSet",
                        BandCommands.SystemSettingsOobeCompleteSet
                    )
                    if (isCargo) {
                        executeRfcommCommandSync(
                            "UI_EndConnectedOOBE",
                            BandCommands.UIEndConnectedOOBE
                        )
                    }
                    executeRfcommCommandSync(
                        "FireballUI_NavigateToScreen",
                        BandCommands.FireballUINavigateToScreen,
                        mapOf("screen" to CargoScreen.OOBE_PRES_BUTTON_TO_START)
                    )
                    executeRfcommCommandSync(
                        "Haptic_PlayVibrationStream",
                        BandCommands.HapticPlayVibrationStream,
                        mapOf("pattern" to 6)
                    )
                } catch (_: Exception) {
                }
                mainHandler.post {
                    onResult(CommandResult.Failure(e.message ?: "Provisioning error"))
                }
            }
        }, "BandProvisioningThread").start()
    }

    /**
     * Flashes a complete 6-color theme palette to the Band's FirstPartyTheme registers,
     * wrapped inside CargoInstalledAppUISyncStart and CargoInstalledAppUISyncEnd per official
     * Microsoft Health app protocol.
     */
    fun setCustomTheme(
        theme: ThemeColors,
        onResult: ((CommandResult) -> Unit)? = null
    ) {
        if (!isRfcommConnected && connectedDevice == null) {
            val failure = CommandResult.Failure("Band not connected")
            mainHandler.post {
                callback.onCommandResult("ThemeColor_SetFirstPartyTheme", failure)
                onResult?.invoke(failure)
            }
            return
        }

        commandExecutor.execute {
            isStripSyncActive = true
            try {
                Thread.sleep(150)
                synchronized(rfcommLock) {
                    if (!ensureRfcommConnectedSync()) {
                        val failure = CommandResult.Failure("RFCOMM socket not connected")
                        mainHandler.post {
                            callback.onCommandResult("ThemeColor_SetFirstPartyTheme", failure)
                            onResult?.invoke(failure)
                        }
                        return@execute
                    }

                    // 1. CargoInstalledAppUISyncStart (Facility 0xD4, Code 2)
                    executeRfcommCommandSync(
                        "InstalledAppList_StartStripSyncStart",
                        BandCommands.InstalledAppListStartStripSyncStart,
                        emitResultToCallback = false
                    )

                    // 2. CargoThemeColorSetFirstPartyTheme (Facility 0x0D, Code 0)
                    val themeRes = executeRfcommCommandSync(
                        "ThemeColor_SetFirstPartyTheme",
                        BandCommands.ThemeColorSetFirstPartyTheme,
                        args = mapOf("theme" to theme.toBytes()),
                        emitResultToCallback = false
                    )

                    // 3. CargoInstalledAppUISyncEnd (Facility 0xD4, Code 3)
                    val syncEndRes = executeRfcommCommandSync(
                        "InstalledAppList_StartStripSyncEnd",
                        BandCommands.InstalledAppListStartStripSyncEnd,
                        emitResultToCallback = false
                    )

                    val finalResult = if (themeRes is CommandResult.Failure) {
                        themeRes
                    } else if (syncEndRes is CommandResult.Failure) {
                        syncEndRes
                    } else {
                        CommandResult.Success("Theme colors updated successfully")
                    }

                    mainHandler.post {
                        callback.onCommandResult("ThemeColor_SetFirstPartyTheme", finalResult)
                        onResult?.invoke(finalResult)
                    }
                }
            } finally {
                isStripSyncActive = false
                if (!isRfcommConnected && connectedDevice != null) {
                    ensureRfcommConnectedSync()
                }
            }
        }
    }


    fun getBandTime() {
        sendCommand(BandCommands.TimeGetUtcTime)
    }

    fun navigateToScreen(screenId: Int) {
        sendCommandNoWait(
            BandCommands.FireballUINavigateToScreen,
            mapOf("screen" to screenId)
        )
    }

    /**
     * Sends raw byte payloads through Zippy protocol if available,
     * or GATT characteristic write otherwise.
     */
    fun sendRawBytes(
        bytes: ByteArray,
        operationName: String = "RawCommand",
        onResult: ((CommandResult) -> Unit)? = null
    ) {
        if (isRfcommConnected) {
            if (connectionState != BandConnectionState.READY) {
                val failure = CommandResult.Failure("Band transport is not READY (state=$connectionState)")
                onResult?.invoke(failure)
                mainHandler.post { callback.onCommandResult(operationName, failure) }
                return
            }
            executeRfcommRawBytes(bytes, operationName, onResult)
            return
        }

        val writeChar = commandChar ?: run {
            Log.w(TAG, "Command char not found — cannot send $operationName")
            val failure = CommandResult.Failure(
                if (isConnected || isRfcommConnected) "COMMAND_SERVICE not available"
                else "Band is not connected"
            )
            onResult?.invoke(failure)
            mainHandler.post { callback.onCommandResult(operationName, failure) }
            return
        }

        Log.i(TAG, "RAW $operationName: ${bytes.size} bytes")

        if (onResult != null) {
            pendingCommands[operationName] = onResult
            mainHandler.postDelayed({
                pendingCommands.remove(operationName)?.let { timeoutCb ->
                    val failure = CommandResult.Failure("Operation timed out")
                    timeoutCb(failure)
                    callback.onCommandResult(operationName, failure)
                }
            }, COMMAND_TIMEOUT_MS * 4)
        }

        if (::zippyManager.isInitialized && zippyManager.isAvailable) {
            zippyManager.sendCommand(bytes, { op -> enqueue(op) }) { response ->
                if (response != null) {
                    handleCommandResponse(response)
                }
            }
        } else {
            enqueue {
                @Suppress("DEPRECATION")
                val started = run {
                    writeChar.value = bytes
                    try { gatt?.writeCharacteristic(writeChar) ?: false } catch (_: SecurityException) { false }
                }
                if (!started) {
                    opInProgress = false
                    pendingCommands.remove(operationName)?.let { cb ->
                        val failure = CommandResult.Failure("Write failed to start")
                        cb(failure)
                        callback.onCommandResult(operationName, failure)
                    }
                    processNext()
                }
            }
        }
    }

    /**
     * Converts a [Bitmap] to Band 2 (310x128) 16-bit BGR565 format and flashes it
     * as the Me-Tile lock screen wallpaper.
     */
    fun setMeTileImage(
        bitmap: Bitmap,
        imageId: Int = -1,
        onResult: ((CommandResult) -> Unit)? = null
    ) {
        if (!isRfcommConnected && connectedDevice == null) {
            val failure = CommandResult.Failure("Band not connected")
            mainHandler.post {
                callback.onCommandResult("FireballUI_WriteMeTileImageWithID", failure)
                onResult?.invoke(failure)
            }
            return
        }

        // Set strip sync active immediately so background sensor polling pauses right away
        val attempt = connectionAttemptId
        isStripSyncActive = true

        commandExecutor.execute {
            try {
                // Yield briefly to let any in-flight sensor poll finish its transaction
                Thread.sleep(150)

                synchronized(rfcommLock) {
                    if (attempt != connectionAttemptId || !isReadyForTileOperations()) {
                        val failure = CommandResult.Failure("RFCOMM socket not connected")
                        mainHandler.post {
                            callback.onCommandResult("FireballUI_WriteMeTileImageWithID", failure)
                            onResult?.invoke(failure)
                        }
                        return@execute
                    }
                    if (!pauseAnimationForWallpaper(onResult)) return@execute

                    val targetW = bandClass.meTileWidth
                    val targetH = bandClass.meTileHeight
                    val bgrBytes = try {
                        BandMeTile.bitmapToBgr565(bitmap, targetWidth = targetW, targetHeight = targetH)
                    } catch (e: Exception) {
                        val failure = CommandResult.Failure("Bitmap conversion failed: ${e.message}")
                        mainHandler.post {
                            callback.onCommandResult("FireballUI_WriteMeTileImageWithID", failure)
                            onResult?.invoke(failure)
                        }
                        return@execute
                    }
                    Log.i(TAG, "Uploading Me-Tile image: ${targetW}x${targetH} (${bgrBytes.size} bytes) for $bandClass...")

                    val resolvedImageId = if (imageId == -1) {
                        (System.currentTimeMillis() and 0x7FFFFFFF).toInt().coerceAtLeast(1)
                    } else {
                        imageId
                    }

                    val packet = CommandPacket(
                        facility = Facility.ModuleFireballUI,
                        code = 17,
                        transferless = false,
                        dataLength = bgrBytes.size,
                        arguments = int32le(resolvedImageId)
                    )

                    // 1. Enter Strip Sync mode (60s timeout matching official Microsoft SDK)
                    val startRes = executeRfcommPacketSync(
                        name = "InstalledAppList_StartStripSyncStart",
                        packet = CommandPacket(
                            facility = Facility.ModuleInstalledAppList,
                            code = 2,
                            transferless = false,
                            dataLength = 0,
                            arguments = ByteArray(0)
                        ),
                        dataStageBytes = ByteArray(0),
                        expectedResponseLength = 0,
                        responseParser = { true },
                        emitResultToCallback = true,
                        timeoutMs = 60000L
                    )
                    if (startRes is CommandResult.Failure) {
                        mainHandler.post {
                            callback.onCommandResult("FireballUI_WriteMeTileImageWithID", startRes)
                            onResult?.invoke(startRes)
                        }
                        return@execute
                    }

                    // 2. Stream wallpaper payload (60s timeout matching official Microsoft SDK)
                    val writeRes = try {
                        executeRfcommPacketSync(
                            name = "FireballUI_WriteMeTileImageWithID",
                            packet = packet,
                            dataStageBytes = bgrBytes,
                            expectedResponseLength = 0,
                            responseParser = { true },
                            emitResultToCallback = true,
                            timeoutMs = 60000L
                        )
                    } catch (e: Exception) {
                        CommandResult.Failure("Exception writing wallpaper: ${e.message}")
                    }

                    if (writeRes is CommandResult.Failure) {
                        Log.e(TAG, "WriteMeTileImage payload transfer failed: ${writeRes.error}")
                        // Gracefully tell Band to abort strip sync mode so firmware doesn't get stuck
                        try {
                            executeRfcommPacketSync(
                                name = "InstalledAppList_StartStripSyncEnd_Abort",
                                packet = CommandPacket(
                                    facility = Facility.ModuleInstalledAppList,
                                    code = 3,
                                    transferless = false,
                                    dataLength = 0,
                                    arguments = ByteArray(0)
                                ),
                                dataStageBytes = ByteArray(0),
                                expectedResponseLength = 0,
                                responseParser = { true },
                                emitResultToCallback = false,
                                timeoutMs = 3000L
                            )
                        } catch (_: Exception) {
                        }

                        // Reset RFCOMM socket to resync Cargo state machine if payload was interrupted
                        try {
                            rfcommSocket?.close()
                        } catch (_: Exception) {
                        }
                        isRfcommConnected = false
                        rfcommIn = null
                        rfcommOut = null
                        rfcommSocket = null

                        mainHandler.post {
                            callback.onCommandResult("FireballUI_WriteMeTileImageWithID", writeRes)
                            onResult?.invoke(writeRes)
                        }
                        return@execute
                    }

                    // Yield 1,500ms for Band 2 MCU and SPI flash to settle the RAM buffer before requesting sync commit
                    try {
                        Thread.sleep(1500)
                    } catch (_: Exception) {
                    }

                    // 3. Exit Strip Sync mode and commit image to flash (up to 3 attempts matching official Microsoft SDK)
                    var endRes: CommandResult = CommandResult.Failure("StripSyncEnd not attempted")
                    for (attempt in 1..3) {
                        Log.i(TAG, "InstalledAppList_StartStripSyncEnd commit attempt $attempt of 3...")
                        endRes = executeRfcommPacketSync(
                            name = "InstalledAppList_StartStripSyncEnd",
                            packet = CommandPacket(
                                facility = Facility.ModuleInstalledAppList,
                                code = 3,
                                transferless = false,
                                dataLength = 0,
                                arguments = ByteArray(0)
                            ),
                            dataStageBytes = ByteArray(0),
                            expectedResponseLength = 0,
                            responseParser = { true },
                            emitResultToCallback = false,
                            timeoutMs = 12000L
                        )
                        if (endRes is CommandResult.Success) {
                            Log.i(TAG, "InstalledAppList_StartStripSyncEnd committed successfully on attempt $attempt!")
                            break
                        }
                        Log.w(
                            TAG,
                            "InstalledAppList_StartStripSyncEnd attempt $attempt failed or timed out: ${(endRes as? CommandResult.Failure)?.error}"
                        )
                        if (attempt < 3) {
                            try {
                                Thread.sleep(1000)
                            } catch (_: Exception) {
                            }
                        }
                    }

                    // Crucial: Give Band 2 MCU 3.5 seconds to commit to flash and reload lockscreen UI
                    try {
                        Thread.sleep(3500)
                    } catch (_: Exception) {
                    }

                    val finalResult = if (endRes is CommandResult.Failure) {
                        Log.e(TAG, "InstalledAppList_StartStripSyncEnd failed after retries: ${endRes.error}")
                        try {
                            rfcommSocket?.close()
                        } catch (_: Exception) {
                        }
                        isRfcommConnected = false
                        rfcommIn = null
                        rfcommOut = null
                        rfcommSocket = null
                        endRes
                    } else {
                        writeRes
                    }
                    mainHandler.post {
                        callback.onCommandResult("FireballUI_WriteMeTileImageWithID", finalResult)
                        onResult?.invoke(finalResult)
                    }
                }
            } finally {
                isStripSyncActive = false
                if (!isRfcommConnected && connectedDevice != null) {
                    ensureRfcommConnectedSync()
                }
            }
        }
    }


    /**
     * Clears the Me-Tile custom wallpaper, reverting to the default theme colors.
     */
    fun clearMeTileImage(onResult: ((CommandResult) -> Unit)? = null) {
        val packet = BandMeTile.buildClearMeTilePacket()

        if (!isRfcommConnected && connectedDevice == null) {
            val failure = CommandResult.Failure("Band not connected")
            mainHandler.post {
                callback.onCommandResult("FireballUI_ClearMeTileImage", failure)
                onResult?.invoke(failure)
            }
            return
        }

        val attempt = connectionAttemptId
        isStripSyncActive = true

        commandExecutor.execute {
            try {
                Thread.sleep(150)

                synchronized(rfcommLock) {
                    if (attempt != connectionAttemptId || !isReadyForTileOperations()) {
                        val failure = CommandResult.Failure("RFCOMM socket not connected")
                        mainHandler.post {
                            callback.onCommandResult("FireballUI_ClearMeTileImage", failure)
                            onResult?.invoke(failure)
                        }
                        return@execute
                    }
                    if (!pauseAnimationForWallpaper(onResult)) return@execute

                    val startRes = executeRfcommRawBytesSync(
                        BandTileInstaller.buildSyncStartPacket(),
                        "InstalledAppList_StartStripSyncStart",
                        timeoutMs = 60000L
                    )
                    if (startRes is CommandResult.Failure) {
                        mainHandler.post {
                            callback.onCommandResult("FireballUI_ClearMeTileImage", startRes)
                            onResult?.invoke(startRes)
                        }
                        return@execute
                    }

                    val clearRes = try {
                        executeRfcommRawBytesSync(
                            packet,
                            "FireballUI_ClearMeTileImage",
                            timeoutMs = 10000L
                        )
                    } catch (e: Exception) {
                        CommandResult.Failure("Exception clearing wallpaper: ${e.message}")
                    }

                    // Yield 500ms before ending strip sync
                    try {
                        Thread.sleep(500)
                    } catch (_: Exception) {
                    }

                    executeRfcommRawBytesSync(
                        BandTileInstaller.buildSyncEndPacket(),
                        "InstalledAppList_StartStripSyncEnd",
                        timeoutMs = 20000L
                    )

                    // Yield 2.5s for Band 2 to redraw theme
                    try {
                        Thread.sleep(2500)
                    } catch (_: Exception) {
                    }

                    mainHandler.post {
                        callback.onCommandResult("FireballUI_ClearMeTileImage", clearRes)
                        onResult?.invoke(clearRes)
                    }
                }
            } finally {
                isStripSyncActive = false
                if (!isRfcommConnected && connectedDevice != null) {
                    ensureRfcommConnectedSync()
                }
            }
        }
    }

    private val meTileSync = MeTileSync()

    /** Keep the check, optional write and verification on the same connected Band. */
    internal fun syncCustomMeTile(
        request: MeTileSync.Request,
        onResult: ((BandMeTileCustom.MeTileCustomConfig?) -> Unit)? = null
    ) {
        val attempt = connectionAttemptId
        val address = connectedDevice?.address
        if (request == MeTileSync.Request.Reconnect && !meTileSync.canRestore(bandClass, fwVersion)) return
        commandExecutor.execute {
            var restoring = false
            val result = runCatching {
                synchronized(rfcommLock) {
                    fun checkConnection() {
                        check(address != null && connectedDevice?.address == address &&
                            attempt == connectionAttemptId && isReadyForTileOperations()) { "Band connection changed" }
                        check(BandMeTileCustom.supportsCustomMeTile(fwVersion)) { "Custom Me Tile unavailable" }
                    }
                    checkConnection()
                    meTileSync.exchange(
                        request, attempt, bandClass, fwVersion, MeTileCache(context.noBackupFilesDir, address),
                        read = {
                            checkConnection()
                            readCustomMeTileSync()
                        },
                        write = { config ->
                            checkConnection()
                            restoring = request !is MeTileSync.Request.Apply
                            val response = executeRfcommRawBytesSync(
                                BandMeTileCustom.buildSetConfigPacket(config), "Custom_SetMeTileConfig", timeoutMs = 8000L
                            )
                            check(response is CommandResult.Success) { "Me Tile write failed: $response" }
                        }
                    )
                }
            }
            result.onFailure { Log.w(TAG, "Me Tile sync failed: ${it.message}") }
            if (restoring && result.isSuccess) {
                Log.i(TAG, "Me Tile layout restored and verified after reconnect")
            }
            if (onResult != null) mainHandler.post { onResult(result.getOrNull()) }
        }
    }

    private fun readCustomMeTileSync(): BandMeTileCustom.MeTileCustomConfig {
        val packet = CommandPacket(
            facility = Facility.CustomFirmware,
            code = BandMeTileCustom.CODE_METILE_CFG,
            transferless = true,
            dataLength = BandMeTileCustom.CONFIG_SIZE,
            arguments = ByteArray(0)
        )
        val response = executeRfcommPacketSync(
            "Custom_GetMeTileConfig", packet, ByteArray(0), BandMeTileCustom.CONFIG_SIZE,
            { it }, emitResultToCallback = false, timeoutMs = 8000L
        )
        val bytes = (response as? CommandResult.Success)?.value as? ByteArray
        check(bytes != null && bytes.size == BandMeTileCustom.CONFIG_SIZE) { "Incomplete Me Tile response" }
        return checkNotNull(BandMeTileCustom.unpackConfig(bytes))
    }

    /** Custom firmware >= 2.0.5202.18: configure or test on-wrist autonomous sleep (0xFE06 + 0xFE86). */
    fun setCustomAutoSleep(
        enabled: Boolean,
        allowDaytime: Boolean = false,
        startEpochs: Int = 30,
        stopEpochs: Int = 10,
        action: Int = 0,
        onResult: (Result<BandMeTileCustom.AutoSleepStatus>) -> Unit
    ) {
        if (!BandMeTileCustom.supportsOnWristAutoSleep(firmwareVersion)) {
            mainHandler.post { onResult(Result.failure(IllegalStateException("Requires custom firmware >= 2.0.5202.18"))) }
            return
        }
        commandExecutor.execute {
            val result = runCatching {
                synchronized(rfcommLock) {
                    // .18 keeps streaks in SRAM when disabled. Action 3 clears them without
                    // interfering with an active session or resetting on a normal reconnect.
                    val request = if (action != 0) action else if (!enabled || !readCustomAutoSleepSync().enabled) 3 else 0
                    val writeRes = executeRfcommRawBytesSync(
                        BandMeTileCustom.buildSetAutoSleepPacket(enabled, allowDaytime, startEpochs, stopEpochs, request),
                        "Custom_SetAutoSleep",
                        timeoutMs = 8000L
                    )
                    check(writeRes is CommandResult.Success) { "Auto-Sleep write failed: $writeRes" }
                    readCustomAutoSleepSync()
                }
            }
            mainHandler.post { onResult(result) }
        }
    }

    /** Custom firmware >= 2.0.5202.18: read 16-byte on-wrist autonomous sleep status (0xFE86). */
    fun getCustomAutoSleep(onResult: (Result<BandMeTileCustom.AutoSleepStatus>) -> Unit) {
        if (!BandMeTileCustom.supportsOnWristAutoSleep(firmwareVersion)) {
            mainHandler.post { onResult(Result.failure(IllegalStateException("Requires custom firmware >= 2.0.5202.18"))) }
            return
        }
        commandExecutor.execute {
            val result = runCatching { synchronized(rfcommLock) { readCustomAutoSleepSync() } }
            mainHandler.post { onResult(result) }
        }
    }

    private fun readCustomAutoSleepSync(): BandMeTileCustom.AutoSleepStatus {
        val packet = CommandPacket(
            facility = Facility.CustomFirmware,
            code = BandMeTileCustom.CODE_AUTOSLEEP,
            transferless = true,
            dataLength = BandMeTileCustom.CONFIG_SIZE,
            arguments = ByteArray(0)
        )
        val response = executeRfcommPacketSync(
            "Custom_GetAutoSleep", packet, ByteArray(0), BandMeTileCustom.CONFIG_SIZE,
            { it }, emitResultToCallback = false, timeoutMs = 8000L
        )
        val bytes = (response as? CommandResult.Success)?.value as? ByteArray
        check(bytes != null && bytes.size == BandMeTileCustom.CONFIG_SIZE) { "Incomplete Auto-Sleep response" }
        return checkNotNull(BandMeTileCustom.unpackAutoSleepStatus(bytes))
    }

    /** The SDK checks the image ID before reading one static RGB565 frame. */
    fun readMeTileBackground(onResult: (Result<Bitmap?>) -> Unit) {
        commandExecutor.execute {
            val result = runCatching {
                synchronized(rfcommLock) {
                    check(bandClass == BandClass.ENVOY && ensureRfcommConnectedSync())
                    fun read(name: String, facility: Facility, code: Int, size: Int): ByteArray {
                        val response = executeRfcommPacketSync(
                            name, CommandPacket(facility, code, true, size, ByteArray(0)),
                            ByteArray(0), size, { it }, emitResultToCallback = false, timeoutMs = 60000L
                        )
                        val bytes = (response as? CommandResult.Success)?.value as? ByteArray
                        check(bytes != null && bytes.size == size) { "Incomplete $name response" }
                        return bytes
                    }
                    val id = read("GetMeTileImageID", Facility.ModuleSystemSettings, 18, 4)
                    if (id.all { it == 0.toByte() }) return@synchronized null
                    val pixels = read("ReadMeTileImage", Facility.ModuleFireballUI, 14,
                        BandMeTile.BAND2_ME_TILE_BYTE_COUNT)
                    Bitmap.createBitmap(BandMeTile.BAND2_ME_TILE_WIDTH, BandMeTile.BAND2_ME_TILE_HEIGHT,
                        Bitmap.Config.RGB_565).apply {
                        copyPixelsFromBuffer(java.nio.ByteBuffer.wrap(pixels))
                    }
                }
            }
            mainHandler.post { onResult(result) }
        }
    }

    // Both animation formats reuse PSRAM. Stop the timer decoder before replacing
    // any bytes, or it can follow a delta offset into a half-written stream.
    private fun pauseAnimationForWallpaper(onResult: ((CommandResult) -> Unit)?): Boolean {
        if (!BandMeTileCustom.supportsAnimatedMeTile(fwVersion)) return true
        val result = executeRfcommRawBytesSync(
            BandMeTileCustom.buildSetAnimConfigPacket(false, 0), "Custom_StopBeforeWallpaper", timeoutMs = 8000L
        )
        if (result is CommandResult.Success) return true
        mainHandler.post { onResult?.invoke(result) }
        return false
    }

    /**
     * Uploads 2..8 animated Me Tile wallpaper frames (310x128 RGB565 each) via Cargo 0xFE02
     * and activates playback via Cargo 0xFE03 (custom firmware >= 2.0.5202.7).
     */
    fun uploadAnimatedMeTile(
        frames: List<Bitmap>,
        intervalTicks: Int = 25,
        onProgress: ((currentFrame: Int, totalFrames: Int) -> Unit)? = null,
        onResult: ((CommandResult) -> Unit)? = null
    ) {
        if (!BandMeTileCustom.supportsAnimatedMeTile(fwVersion)) {
            val failure = CommandResult.Failure("Animated Me Tile requires custom firmware 2.0.5202.7+ (current: $fwVersion)")
            mainHandler.post { onResult?.invoke(failure) }
            return
        }
        if (frames.size < 2 || frames.size > BandMeTileCustom.MAX_ANIM_FRAMES) {
            val failure = CommandResult.Failure("Animated Me Tile requires 2..${BandMeTileCustom.MAX_ANIM_FRAMES} frames (got ${frames.size})")
            mainHandler.post { onResult?.invoke(failure) }
            return
        }
        if (!isRfcommConnected && connectedDevice == null) {
            val failure = CommandResult.Failure("Band not connected")
            mainHandler.post { onResult?.invoke(failure) }
            return
        }

        val attempt = connectionAttemptId
        isStripSyncActive = true
        commandExecutor.execute {
            try {
                synchronized(rfcommLock) {
                    if (attempt != connectionAttemptId || !isReadyForTileOperations()) {
                        val failure = CommandResult.Failure("RFCOMM socket not connected")
                        mainHandler.post { onResult?.invoke(failure) }
                        return@execute
                    }
                    if (!pauseAnimationForWallpaper(onResult)) return@execute

                    for ((idx, bmp) in frames.withIndex()) {
                        mainHandler.post { onProgress?.invoke(idx + 1, frames.size) }
                        val bgrBytes = BandMeTile.bitmapToBgr565(
                            bmp,
                            BandMeTile.BAND2_ME_TILE_WIDTH,
                            BandMeTile.BAND2_ME_TILE_HEIGHT
                        )
                        val argsBuf = java.nio.ByteBuffer.allocate(8)
                            .order(java.nio.ByteOrder.LITTLE_ENDIAN)
                            .put(idx.toByte())
                            .put(0.toByte())
                            .putShort(0)
                            .putInt(0)
                            .array()
                        val pkt = CommandPacket(
                            facility = Facility.CustomFirmware,
                            code = BandMeTileCustom.CODE_WRITE_ANIM_FRAME,
                            transferless = false,
                            dataLength = bgrBytes.size,
                            arguments = argsBuf
                        )
                        val frameRes = try {
                            executeRfcommPacketSync(
                                name = "Custom_WriteAnimFrame_$idx",
                                packet = pkt,
                                dataStageBytes = bgrBytes,
                                expectedResponseLength = 0,
                                responseParser = { true },
                                emitResultToCallback = false,
                                timeoutMs = 60000L
                            )
                        } catch (e: Exception) {
                            CommandResult.Failure("Exception uploading frame $idx: ${e.message}")
                        }
                        if (frameRes is CommandResult.Failure) {
                            mainHandler.post {
                                callback.onCommandResult("Custom_WriteAnimFrame", frameRes)
                                onResult?.invoke(frameRes)
                            }
                            return@execute
                        }
                    }

                    val cfgPkt = BandMeTileCustom.buildSetAnimConfigPacket(
                        active = true,
                        frameCount = frames.size,
                        intervalTicks = intervalTicks
                    )
                    val cfgRes = try {
                        executeRfcommRawBytesSync(cfgPkt, "Custom_SetAnimConfig", timeoutMs = 8000L)
                    } catch (e: Exception) {
                        CommandResult.Failure("Exception enabling animation: ${e.message}")
                    }
                    mainHandler.post {
                        callback.onCommandResult("Custom_SetAnimConfig", cfgRes)
                        onResult?.invoke(cfgRes)
                    }
                }
            } finally {
                isStripSyncActive = false
            }
        }
    }

    /**
     * Stops animated Me Tile wallpaper playback via Cargo 0xFE03 (custom firmware >= 2.0.5202.7).
     */
    fun stopAnimatedMeTile(onResult: ((CommandResult) -> Unit)? = null) {
        if (!BandMeTileCustom.supportsAnimatedMeTile(fwVersion)) {
            val failure = CommandResult.Failure("Animated Me Tile requires custom firmware 2.0.5202.7+")
            mainHandler.post { onResult?.invoke(failure) }
            return
        }
        if (!isRfcommConnected && connectedDevice == null) {
            val failure = CommandResult.Failure("Band not connected")
            mainHandler.post { onResult?.invoke(failure) }
            return
        }
        val pkt = BandMeTileCustom.buildSetAnimConfigPacket(active = false, frameCount = 0)
        commandExecutor.execute {
            synchronized(rfcommLock) {
                if (!ensureRfcommConnectedSync()) {
                    val failure = CommandResult.Failure("RFCOMM socket not connected")
                    mainHandler.post { onResult?.invoke(failure) }
                    return@execute
                }
                val res = try {
                    executeRfcommRawBytesSync(pkt, "Custom_SetAnimConfig", timeoutMs = 8000L)
                } catch (e: Exception) {
                    CommandResult.Failure("Exception stopping animation: ${e.message}")
                }
                mainHandler.post {
                    callback.onCommandResult("Custom_SetAnimConfig", res)
                    onResult?.invoke(res)
                }
            }
        }
    }

    /**
     * Uploads a B2AN compressed animated wallpaper blob (palette + RLE + skip-delta, up to 60 frames)
     * in 32 KB chunks via Cargo 0xFE02 (frame_idx=0xFF) and enables B2AN playback via 0xFE03 (fw >= 2.0.5202.12).
     */
    fun uploadB2anAnimatedMeTile(
        b2anBlob: ByteArray,
        onProgress: ((sentBytes: Int, totalBytes: Int) -> Unit)? = null,
        onResult: ((CommandResult) -> Unit)? = null
    ) {
        val timing = BandMeTileAnimCodec.header(b2anBlob)
        if (!BandMeTileAnimCodec.supportsB2an(fwVersion)) {
            val failure = CommandResult.Failure("B2AN compressed animation requires custom firmware 2.0.5202.12+ (current: $fwVersion)")
            mainHandler.post { onResult?.invoke(failure) }
            return
        }
        if (!isRfcommConnected && connectedDevice == null) {
            val failure = CommandResult.Failure("Band not connected")
            mainHandler.post { onResult?.invoke(failure) }
            return
        }

        val attempt = connectionAttemptId
        isStripSyncActive = true
        commandExecutor.execute {
            try {
                synchronized(rfcommLock) {
                    if (attempt != connectionAttemptId || !isReadyForTileOperations()) {
                        val failure = CommandResult.Failure("RFCOMM socket not connected")
                        mainHandler.post { onResult?.invoke(failure) }
                        return@execute
                    }
                    if (!pauseAnimationForWallpaper(onResult)) return@execute

                    val chunkSize = 32768
                    var offset = 0
                    while (offset < b2anBlob.size) {
                        val end = minOf(offset + chunkSize, b2anBlob.size)
                        val slice = b2anBlob.copyOfRange(offset, end)
                        val curOff = offset
                        mainHandler.post { onProgress?.invoke(curOff, b2anBlob.size) }

                        val argsBuf = java.nio.ByteBuffer.allocate(8)
                            .order(java.nio.ByteOrder.LITTLE_ENDIAN)
                            .put(BandMeTileAnimCodec.FRAME_IDX_B2AN_STREAM.toByte())
                            .put(0.toByte())
                            .putShort(0)
                            .putInt(offset)
                            .array()
                        val pkt = CommandPacket(
                            facility = Facility.CustomFirmware,
                            code = BandMeTileCustom.CODE_WRITE_ANIM_FRAME,
                            transferless = false,
                            dataLength = slice.size,
                            arguments = argsBuf
                        )
                        val chunkRes = try {
                            executeRfcommPacketSync(
                                name = "Custom_WriteB2anChunk_$offset",
                                packet = pkt,
                                dataStageBytes = slice,
                                expectedResponseLength = 0,
                                responseParser = { true },
                                emitResultToCallback = false,
                                timeoutMs = 60000L
                            )
                        } catch (e: Exception) {
                            CommandResult.Failure("Exception uploading B2AN chunk @$offset: ${e.message}")
                        }
                        if (chunkRes is CommandResult.Failure) {
                            mainHandler.post {
                                callback.onCommandResult("Custom_WriteB2an", chunkRes)
                                onResult?.invoke(chunkRes)
                            }
                            return@execute
                        }
                        offset = end
                    }
                    mainHandler.post { onProgress?.invoke(b2anBlob.size, b2anBlob.size) }

                    // Enable B2AN playback via 0xFE03 (magic = 'B2AN')
                    val cfgArgs = java.nio.ByteBuffer.allocate(8)
                        .order(java.nio.ByteOrder.LITTLE_ENDIAN)
                        .putInt(BandMeTileAnimCodec.B2AN_MAGIC)
                        .put(timing.count.toByte())
                        .put(0.toByte())
                        .putShort(timing.ticks.coerceAtLeast(BandMeTileAnimCodec.minimumTicks(fwVersion)).toShort())
                        .array()
                    val cfgPkt = CommandPacket(
                        facility = Facility.CustomFirmware,
                        code = BandMeTileCustom.CODE_SET_ANIM_CFG,
                        transferless = false,
                        dataLength = 0,
                        arguments = cfgArgs
                    )
                    val cfgRes = try {
                        executeRfcommPacketSync(
                            name = "Custom_SetAnimConfig_B2AN",
                            packet = cfgPkt,
                            dataStageBytes = ByteArray(0),
                            expectedResponseLength = 0,
                            responseParser = { true },
                            emitResultToCallback = false,
                            timeoutMs = 8000L
                        )
                    } catch (e: Exception) {
                        CommandResult.Failure("Exception enabling B2AN animation: ${e.message}")
                    }
                    mainHandler.post {
                        callback.onCommandResult("Custom_SetAnimConfig", cfgRes)
                        onResult?.invoke(cfgRes)
                    }
                }
            } finally {
                isStripSyncActive = false
            }
        }
    }

    /**
     * Sends an incoming phone call notification to the Band with caller name,
     * triggering vibration and Answer / Ignore wrist buttons.
     */
    fun sendIncomingCall(
        callerName: String,
        callId: Int = (1..65535).random(),
        onResult: ((CommandResult) -> Unit)? = null
    ) {
        val packet = BandCallNotification.buildCallCommandPacket(
            callerName = callerName,
            callId = callId,
            type = BandCallNotification.CallNotificationType.Incoming
        )
        sendRawBytes(packet, "CallNotification_Incoming", onResult)
    }

    /**
     * Sends a missed call notification to the Band.
     */
    fun sendMissedCall(
        callerName: String,
        callId: Int = (1..65535).random(),
        onResult: ((CommandResult) -> Unit)? = null
    ) {
        val packet = BandCallNotification.buildCallCommandPacket(
            callerName = callerName,
            callId = callId,
            type = BandCallNotification.CallNotificationType.Missed
        )
        sendRawBytes(packet, "CallNotification_Missed", onResult)
    }

    /**
     * Installs a custom tile on the Band 2 with its icon, page layout (.lblob),
     * and strip configuration.
     */
    /**
     * Installs a custom tile on the Band 2 following the official Microsoft Band SDK workflow:
     *   1. Fetches existing installed tiles via InstalledAppList_GetNoImages to preserve them.
     *   2. Enters synchronization transaction (InstalledAppList_StartStripSyncStart).
     *   3. Registers main tile icon (48x48) and small badge icon (24x24) in 1024-byte fixed slots.
     *   4. Configures icon slot indexes (Main=0, Badge=1, Notification=1).
     *   5. Updates the full start strip (InstalledAppList_Set) preserving all existing tiles.
     *   6. Exits synchronization transaction (InstalledAppList_StartStripSyncEnd).
     *   7. Uploads page layout blob (.lblob) via DynamicPageLayout_Set outside sync.
     */
    fun installCustomTile(
        tileId: UUID,
        name: String,
        iconBitmap: Bitmap,
        layoutBlob: ByteArray,
        order: Int = 0,
        starbucksCardNumber: String? = null,
        onResult: ((CommandResult) -> Unit)? = null
    ) {
        commandExecutor.execute {
            try {
                if (!isRfcommConnected) {
                    val failure = CommandResult.Failure("Band not connected via RFCOMM")
                    mainHandler.post {
                        callback.onCommandResult("InstallTile", failure)
                        onResult?.invoke(failure)
                    }
                    return@execute
                }

                // Set strip sync active immediately so background sensor polling pauses right away
                isStripSyncActive = true
                try {
                    if (BandTileStripManager.isManagedStockTile(tileId)) {
                        val builtIn = BuiltInTile.fromUuid(tileId)
                        val failure = CommandResult.Failure(
                            "${builtIn?.displayName ?: tileId} is a stock Band tile and cannot be registered as a custom app."
                        )
                        mainHandler.post {
                            callback.onCommandResult("InstallTile", failure)
                            onResult?.invoke(failure)
                        }
                        return@execute
                    }

                    Log.i(TAG, "Starting tile installation for \"$name\" ($tileId)")

                    // 1. Prepare icons: Main (48x48 on Band 2, 46x46 on Band 1) + Small badge (24x24)
                    val iconPreferredSize = bandClass.tileIconPreferredSize
                    val (mainRle, smallRle) = try {
                        val mainBandIcon = BandTileInstaller.BandIcon.fromBitmap(iconBitmap, iconPreferredSize, iconPreferredSize)
                        val mRle = BandTileInstaller.encodeIconRle(mainBandIcon)

                        val smallBmp = Bitmap.createScaledBitmap(
                            iconBitmap,
                            BandTileInstaller.SMALL_ICON_SIZE,
                            BandTileInstaller.SMALL_ICON_SIZE,
                            true
                        )
                        val smallBandIcon = BandTileInstaller.BandIcon.fromBitmap(
                            smallBmp,
                            BandTileInstaller.SMALL_ICON_SIZE,
                            BandTileInstaller.SMALL_ICON_SIZE
                        )
                        val sRle = BandTileInstaller.encodeIconRle(smallBandIcon)
                        mRle to sRle
                    } catch (e: Exception) {
                        val errorMsg = "Icon encoding failed: ${e.message}. Custom tile icons must be ${iconPreferredSize}x${iconPreferredSize} and compress to under 1024 bytes. Please choose a simpler icon with a solid or transparent background."
                        Log.e(TAG, errorMsg, e)
                        val failure = CommandResult.Failure(errorMsg)
                        mainHandler.post {
                            callback.onCommandResult("InstallTile", failure)
                            onResult?.invoke(failure)
                        }
                        return@execute
                    }

                    // 2. Fetch existing installed tiles without images so we do not overwrite the user's strip
                    var existingTiles: List<ByteArray> = emptyList()
                    synchronized(rfcommLock) {
                        val rawStripBytes = getInstalledTilesRawSync(withIcons = false)
                        if (rawStripBytes == null) {
                            val failure = CommandResult.Failure(
                                "Could not read existing tile strip from Band — aborting install to avoid wiping tiles"
                            )
                            Log.e(TAG, failure.error)
                            mainHandler.post {
                                callback.onCommandResult("InstallTile", failure)
                                onResult?.invoke(failure)
                            }
                            return@execute
                        }
                        existingTiles = BandTileInstaller.parseInstalledTiles(rawStripBytes)
                        Log.i(TAG, "Found ${existingTiles.size} existing tiles on Band start strip")

                        val (maxActive, _) = ensureTileCapacitiesSync()
                        if (existingTiles.size >= maxActive) {
                            val failure = CommandResult.Failure(
                                "Band tile capacity is full (${existingTiles.size}/$maxActive active tiles). Disable or remove a tile first."
                            )
                            mainHandler.post {
                                callback.onCommandResult("InstallTile", failure)
                                onResult?.invoke(failure)
                            }
                            return@execute
                        }
                    }

                    // Work from the firmware's actual StartStripOrder. Installing a second tile
                    // with the same GUID is not the same operation as registering a fresh dynamic app;
                    // refuse it here rather than attempting a second DynamicApp_RegisterApp. Also do not
                    // delete an unrelated custom tile merely because its display name happens to match.
                    val tileIdBytes = tileId.uuidToBytes()
                    if (existingTiles.any { rawTile ->
                            rawTile.size >= 16 && rawTile.copyOfRange(0, 16).contentEquals(tileIdBytes)
                        }) {
                        val failure = CommandResult.Failure(
                            "Tile $tileId is already installed. Remove it first before installing it again."
                        )
                        mainHandler.post {
                            callback.onCommandResult("InstallTile", failure)
                            onResult?.invoke(failure)
                        }
                        return@execute
                    }

                    val orderedExistingTiles = existingTiles.sortedWith(
                        compareBy<ByteArray> {
                            BandTileInstaller.parseTileDescriptor(it)?.order ?: Int.MAX_VALUE
                        }.thenBy { it.copyOfRange(0, minOf(16, it.size)).toHexString() }
                    ).toMutableList()
                    val insertAt = order.coerceIn(0, orderedExistingTiles.size)

                    // Insert the new descriptor at the requested carousel index and let the final
                    // InstalledAppList_Set serialization compact all StartStripOrder values.
                    val newTileData = BandTileInstaller.buildTileData(
                        tileId = tileId,
                        name = name,
                        order = insertAt,
                        settingsMask = BandTileInstaller.TileSettings.ENABLE_NOTIFICATION or
                                BandTileInstaller.TileSettings.ENABLE_BADGING or
                                BandTileInstaller.TileSettings.ENABLE_AUTO_UPDATE,
                        ownerId = BandAppId.APP_ID
                    )
                    orderedExistingTiles.add(insertAt, newTileData)

                    // 3. FirmwareUiSyncStart (Facility 0xD4, Code 2)
                    synchronized(rfcommLock) {
                        val syncStartRes = executeRfcommRawBytesSync(
                            BandTileInstaller.buildSyncStartPacket(),
                            "InstalledAppList_StartStripSyncStart",
                            timeoutMs = 60000L
                        )
                        if (syncStartRes is CommandResult.Failure) {
                            mainHandler.post {
                                callback.onCommandResult("InstallTile", syncStartRes)
                                onResult?.invoke(syncStartRes)
                            }
                            return@execute
                        }

                        // Pacing delay after StartStripSyncStart
                        Thread.sleep(500)

                        var syncEndFailed = false
                        try {
                            // 4. Register Icons: DynamicApp_RegisterApp (Facility 0xD3, Code 0)
                            val regPacket = BandTileInstaller.buildRegisterAppPacket(
                                tileId,
                                listOf(mainRle, smallRle)
                            )
                            val regRes =
                                executeRfcommRawBytesSync(regPacket, "DynamicApp_RegisterApp", timeoutMs = 60000L)
                            if (regRes is CommandResult.Failure) {
                                mainHandler.post {
                                    callback.onCommandResult("InstallTile", regRes)
                                    onResult?.invoke(regRes)
                                }
                                return@execute
                            }

                            // 5. Configure icon indexes. On Envoy (Band 2), official SDK invokes:
                            // - Main start strip icon index = 0 (Code 3: CargoDynamicAppSetAppTileIndex)
                            // - Badge icon index = 1 (Code 5: CargoDynamicAppSetAppBadgeTileIndex)
                            // - Notification dialog icon index = 1 (Code 11: CargoDynamicAppSetAppNotificationTileIndex)
                            val setTileIdxRes = executeRfcommRawBytesSync(
                                BandTileInstaller.buildSetTileIconIndexPacket(
                                    tileId,
                                    BandTileInstaller.CODE_DYNAMIC_APP_SET_TILE_INDEX,
                                    0
                                ),
                                "DynamicApp_SetAppTileIndex",
                                timeoutMs = 15000L
                            )
                            if (setTileIdxRes is CommandResult.Failure) {
                                throw IllegalStateException(setTileIdxRes.error)
                            }

                            val setBadgeIdxRes = executeRfcommRawBytesSync(
                                BandTileInstaller.buildSetTileIconIndexPacket(
                                    tileId,
                                    BandTileInstaller.CODE_DYNAMIC_APP_SET_BADGE_INDEX,
                                    1
                                ),
                                "DynamicApp_SetAppBadgeTileIndex",
                                timeoutMs = 15000L
                            )
                            if (setBadgeIdxRes is CommandResult.Failure) {
                                throw IllegalStateException(setBadgeIdxRes.error)
                            }

                            val setNotificationIdxRes = executeRfcommRawBytesSync(
                                BandTileInstaller.buildSetTileIconIndexPacket(
                                    tileId,
                                    BandTileInstaller.CODE_DYNAMIC_APP_SET_NOTIFICATION_INDEX,
                                    1
                                ),
                                "DynamicApp_SetAppNotificationTileIndex",
                                timeoutMs = 15000L
                            )
                            if (setNotificationIdxRes is CommandResult.Failure) {
                                throw IllegalStateException(setNotificationIdxRes.error)
                            }

                            // 6. Set Start Strip Data (Facility 0xD4, Code 1)
                            val dataStage = BandTileInstaller.buildSetInstalledAppListDataStage(orderedExistingTiles)
                            val setStripPacket = CommandPacket(
                                facility = Facility.ModuleInstalledAppList,
                                code = 1,
                                transferless = false,
                                dataLength = dataStage.size,
                                arguments = int32le(orderedExistingTiles.size)
                            )
                            val setStripRes = executeRfcommPacketSync(
                                name = "InstalledAppList_Set",
                                packet = setStripPacket,
                                dataStageBytes = dataStage,
                                expectedResponseLength = 0,
                                responseParser = { true },
                                emitResultToCallback = true,
                                timeoutMs = 60000L
                            )
                            if (setStripRes is CommandResult.Failure) {
                                mainHandler.post {
                                    callback.onCommandResult("InstallTile", setStripRes)
                                    onResult?.invoke(setStripRes)
                                }
                                return@execute
                            }

                            // Pacing delay after InstalledAppList_Set
                            Thread.sleep(500)
                        } finally {
                            // 7. FirmwareUiSyncEnd (Facility 0xD4, Code 3). The official SDK treats
                            // this as the transaction boundary, so a reported error cannot be ignored.
                            // Capture the result here so a prior exception or return@execute is not
                            // masked by a session-lost SyncEnd failure.
                            try {
                                val endRes = executeRfcommRawBytesSync(
                                    BandTileInstaller.buildSyncEndPacket(),
                                    "InstalledAppList_StartStripSyncEnd",
                                    timeoutMs = 60000L
                                )
                                if (endRes is CommandResult.Failure) {
                                    Log.e(TAG, "StartStripSyncEnd failed during install: ${endRes.error}")
                                    syncEndFailed = true
                                }
                            } catch (e: Exception) {
                                Log.e(TAG, "StartStripSyncEnd exception during install: ${e.message}")
                                syncEndFailed = true
                            }
                        }
                        if (syncEndFailed) {
                            throw IllegalStateException("StartStripSyncEnd failed during tile install")
                        }
                    }

                // Give Band 2 firmware 1.5 seconds to commit strip changes to flash and reload start strip
                try {
                    Thread.sleep(1500)
                } catch (_: Exception) {
                }

                // 8. Outside Sync: Set Page Layout (Facility 0xD5, Code 0)
                // Mirrors official Microsoft Health app (DeviceServiceProvider.setLayout).
                // Only uploads layout 0 if a binary layout blob was provided. Does not execute
                // blind DynamicPageLayout_Remove calls on non-existent layout slots 1..4, which
                // returns firmware error status codes and fails the installation.
                if (layoutBlob.isNotEmpty()) {
                    val layoutPacket = BandTileInstaller.buildSetPageLayoutPacket(tileId, 0, layoutBlob)
                    val layoutRes = executeRfcommRawBytesSync(layoutPacket, "DynamicPageLayout_Set", timeoutMs = 60000L)
                    if (layoutRes is CommandResult.Failure) {
                        Log.w(TAG, "DynamicPageLayout_Set warning (non-fatal): ${layoutRes.error}")
                    }
                }

                // 9. If Starbucks tile and card number is provided, send the Barcode Page Update immediately!
                if (!starbucksCardNumber.isNullOrBlank() && (tileId == BandTileInstaller.STARBUCKS_TILE_ID || name.equals(
                        "Starbucks",
                        ignoreCase = true
                    ))
                ) {
                    try {
                        Thread.sleep(500)
                        Log.i(TAG, "Sending initial Starbucks barcode to Band...")
                        val pagePacket = BandTileInstaller.buildStarbucksCardPagePacket(starbucksCardNumber, tileId)
                        val pageRes =
                            executeRfcommRawBytesSync(pagePacket, "SetPages_StarbucksBarcode", timeoutMs = 15000L)
                        if (pageRes is CommandResult.Failure) {
                            Log.w(TAG, "SetPages_StarbucksBarcode warning: $pageRes")
                        } else {
                            Log.i(TAG, "Starbucks barcode page set successfully!")
                        }
                    } catch (e: Exception) {
                        Log.w(TAG, "Failed to send initial Starbucks barcode: ${e.message}")
                    }
                }

                val success = CommandResult.Success("Tile \"$name\" installed successfully!")
                Log.i(TAG, "Custom tile \"$name\" installation completed successfully")
                mainHandler.post {
                    callback.onCommandResult("InstallTile", success)
                    onResult?.invoke(success)
                }
            } finally {
                isStripSyncActive = false
                if (!isRfcommConnected && connectedDevice != null) {
                    ensureRfcommConnectedSync()
                }
            }
        } catch (e: Exception) {
                Log.e(TAG, "installCustomTile failed: ${e.message}", e)
                val failure = CommandResult.Failure("Failed to install tile: ${e.message}")
                mainHandler.post {
                    callback.onCommandResult("InstallTile", failure)
                    onResult?.invoke(failure)
                }
            }
        }
    }

    /**
     * Installs or updates a multi-icon, multi-layout Web Tile onto the connected Band.
     * Supports 1..15 RLE icons, 1..5 .lblob layout slots (0..4), Band 1/2 icon indexing rules,
     * and optional Band 2 per-tile custom theme palette (ThemeColor_SetCustomTheme).
     */
    fun installWebTile(
        tileId: UUID,
        name: String,
        iconRles: List<ByteArray>,
        layoutBlobs: List<ByteArray>,
        settingsMask: Int,
        customTheme: ThemeColors?,
        order: Int = 99,
        onResult: ((CommandResult) -> Unit)? = null
    ) {
        commandExecutor.execute {
            try {
                if (!isRfcommConnected) {
                    val failure = CommandResult.Failure("Band not connected via RFCOMM")
                    mainHandler.post { onResult?.invoke(failure) }
                    return@execute
                }
                if (BandTileStripManager.isManagedStockTile(tileId)) {
                    val failure = CommandResult.Failure("Cannot overwrite a built-in Band tile.")
                    mainHandler.post { onResult?.invoke(failure) }
                    return@execute
                }
                require(iconRles.size in 1..15) { "Web Tile requires 1..15 icons (got ${iconRles.size})" }
                require(layoutBlobs.size in 1..5) { "Web Tile requires 1..5 layouts (got ${layoutBlobs.size})" }

                isStripSyncActive = true
                try {
                    var existingTiles: List<ByteArray>
                    var maxActive: Int
                    synchronized(rfcommLock) {
                        val rawStripBytes = getInstalledTilesRawSync(withIcons = false)
                        if (rawStripBytes == null) {
                            val failure = CommandResult.Failure("Could not read Band tile strip")
                            mainHandler.post { onResult?.invoke(failure) }
                            return@execute
                        }
                        existingTiles = BandTileInstaller.parseInstalledTiles(rawStripBytes)
                        maxActive = ensureTileCapacitiesSync().first
                    }

                    val tileIdBytes = tileId.uuidToBytes()
                    val orderedExisting = existingTiles.sortedWith(
                        compareBy<ByteArray> {
                            BandTileInstaller.parseTileDescriptor(it)?.order ?: Int.MAX_VALUE
                        }.thenBy { it.copyOfRange(0, minOf(16, it.size)).toHexString() }
                    ).toMutableList()

                    val existingIndex = orderedExisting.indexOfFirst { raw ->
                        raw.size >= 16 && raw.copyOfRange(0, 16).contentEquals(tileIdBytes)
                    }
                    val isUpdate = existingIndex >= 0
                    if (!isUpdate && orderedExisting.size >= maxActive) {
                        val failure = CommandResult.Failure(
                            "Band tile capacity is full (${orderedExisting.size}/$maxActive). Disable or remove a tile first."
                        )
                        mainHandler.post { onResult?.invoke(failure) }
                        return@execute
                    }

                    val targetOrder = if (isUpdate) existingIndex else order.coerceIn(0, orderedExisting.size)
                    val descriptor = BandTileInstaller.buildTileData(
                        tileId = tileId,
                        name = name.take(21),
                        order = targetOrder,
                        settingsMask = settingsMask,
                        ownerId = BandAppId.APP_ID
                    )
                    if (isUpdate) {
                        orderedExisting[existingIndex] = descriptor
                    } else {
                        orderedExisting.add(targetOrder, descriptor)
                    }

                    synchronized(rfcommLock) {
                        val syncStartRes = executeRfcommRawBytesSync(
                            BandTileInstaller.buildSyncStartPacket(),
                            "InstalledAppList_StartStripSyncStart",
                            timeoutMs = 60000L
                        )
                        if (syncStartRes is CommandResult.Failure) {
                            mainHandler.post { onResult?.invoke(syncStartRes) }
                            return@execute
                        }
                        Thread.sleep(500)
                        var syncEndFailed = false
                        try {
                            // Register or update all RLE icon slots
                            val iconPacket = if (isUpdate) {
                                val regPayload = BandTileInstaller.buildDynamicAppRegistrationPayload(tileId, iconRles)
                                CommandPacket(
                                    facility = Facility.ModuleFireballAppsManagement,
                                    code = 2, // DynamicApp_SetAppIcons
                                    transferless = false,
                                    dataLength = regPayload.size,
                                    arguments = ByteArray(0)
                                ).toBytes() + regPayload
                            } else {
                                BandTileInstaller.buildRegisterAppPacket(tileId, iconRles)
                            }
                            val regRes = executeRfcommRawBytesSync(iconPacket, "WebTile_Icons", timeoutMs = 60000L)
                            if (regRes is CommandResult.Failure) {
                                mainHandler.post { onResult?.invoke(regRes) }
                                return@execute
                            }

                            val iconIndexes = BandTileInstaller.dynamicAppIconIndexes(
                                iconCount = iconRles.size,
                                settingsMask = settingsMask,
                                supportsNotificationIndex = bandClass != BandClass.CARGO
                            )
                            for ((code, slotIndex) in iconIndexes) {
                                val idxRes = executeRfcommRawBytesSync(
                                    BandTileInstaller.buildSetTileIconIndexPacket(tileId, code, slotIndex),
                                    "WebTile_SetIconIndex_$code",
                                    timeoutMs = 15000L
                                )
                                if (idxRes is CommandResult.Failure) {
                                    throw IllegalStateException(idxRes.error)
                                }
                            }

                            val dataStage = BandTileInstaller.buildSetInstalledAppListDataStage(orderedExisting)
                            val setStripPacket = CommandPacket(
                                facility = Facility.ModuleInstalledAppList,
                                code = 1,
                                transferless = false,
                                dataLength = dataStage.size,
                                arguments = int32le(orderedExisting.size)
                            )
                            val setStripRes = executeRfcommPacketSync(
                                name = "InstalledAppList_Set",
                                packet = setStripPacket,
                                dataStageBytes = dataStage,
                                expectedResponseLength = 0,
                                responseParser = { true },
                                emitResultToCallback = true,
                                timeoutMs = 60000L
                            )
                            if (setStripRes is CommandResult.Failure) {
                                mainHandler.post { onResult?.invoke(setStripRes) }
                                return@execute
                            }
                            Thread.sleep(500)
                        } finally {
                            try {
                                val endRes = executeRfcommRawBytesSync(
                                    BandTileInstaller.buildSyncEndPacket(),
                                    "InstalledAppList_StartStripSyncEnd",
                                    timeoutMs = 60000L
                                )
                                if (endRes is CommandResult.Failure) syncEndFailed = true
                            } catch (e: Exception) {
                                Log.e(TAG, "StartStripSyncEnd exception during WebTile install: ${e.message}")
                                syncEndFailed = true
                            }
                        }
                        if (syncEndFailed) {
                            throw IllegalStateException("StartStripSyncEnd failed during Web Tile install")
                        }
                    }

                    try { Thread.sleep(1500) } catch (_: Exception) {}

                    synchronized(rfcommLock) {
                        layoutBlobs.forEachIndexed { slot, blob ->
                            val layoutPacket = BandTileInstaller.buildSetPageLayoutPacket(tileId, slot, blob)
                            val layoutRes = executeRfcommRawBytesSync(
                                layoutPacket,
                                "DynamicPageLayout_Set_$slot",
                                timeoutMs = 30000L
                            )
                            if (layoutRes is CommandResult.Failure) {
                                Log.w(TAG, "Web Tile layout slot $slot upload warning: ${layoutRes.error}")
                            }
                        }
                        if (customTheme != null && bandClass != BandClass.CARGO) {
                            val themeRes = executeRfcommCommandSync(
                                "ThemeColor_SetCustomTheme",
                                BandCommands.ThemeColorSetCustomTheme,
                                args = mapOf("theme" to customTheme.toBytes(), "tileId" to tileId),
                                emitResultToCallback = false
                            )
                            if (themeRes is CommandResult.Failure) {
                                Log.w(TAG, "Web Tile custom theme warning: ${themeRes.error}")
                            }
                        }
                    }

                    val success = CommandResult.Success("Web Tile \"$name\" installed!")
                    mainHandler.post { onResult?.invoke(success) }
                } finally {
                    isStripSyncActive = false
                    if (!isRfcommConnected && connectedDevice != null) {
                        ensureRfcommConnectedSync()
                    }
                }
            } catch (e: Exception) {
                Log.e(TAG, "installWebTile failed: ${e.message}", e)
                val failure = CommandResult.Failure("Web Tile install failed: ${e.message}")
                mainHandler.post { onResult?.invoke(failure) }
            }
        }
    }

    /** Uploads .lblob layouts (0..4) and optional Band 2 custom tile theme synchronously on commandExecutor. */
    fun uploadWebTileLayoutsAndThemeSync(
        tileId: UUID,
        layoutBlobs: List<ByteArray>,
        customTheme: ThemeColors?
    ): CommandResult {
        return BandHubLogic.runTileCommand(commandExecutor, 45_000L) {
            synchronized(rfcommLock) {
                if (!isReadyForTileOperations()) return@synchronized CommandResult.Failure("Band not ready")
                layoutBlobs.forEachIndexed { slot, blob ->
                    val packet = BandTileInstaller.buildSetPageLayoutPacket(tileId, slot, blob)
                    val res = executeRfcommRawBytesSync(packet, "DynamicPageLayout_Set_$slot", timeoutMs = 20_000L)
                    if (res is CommandResult.Failure) return@synchronized res
                }
                if (customTheme != null && bandClass != BandClass.CARGO) {
                    executeRfcommCommandSync(
                        "ThemeColor_SetCustomTheme",
                        BandCommands.ThemeColorSetCustomTheme,
                        args = mapOf("theme" to customTheme.toBytes(), "tileId" to tileId),
                        emitResultToCallback = false
                    )
                }
                CommandResult.Success(true)
            }
        }
    }

    /** Clears existing pages (Band 2) and pushes a batch of SetPages packets synchronously. */
    fun pushWebTilePagesSync(
        tileId: UUID,
        pagePackets: List<ByteArray>,
        clearFirst: Boolean = true
    ): CommandResult {
        return BandHubLogic.runTileCommand(commandExecutor, 45_000L) {
            synchronized(rfcommLock) {
                if (!isReadyForTileOperations()) return@synchronized CommandResult.Failure("Band not ready")
                if (clearFirst) {
                    if (bandClass == BandClass.CARGO) {
                        executeRfcommCommandSync(
                            "WebTile_ClearTile_Cargo",
                            BandCommands.Notification,
                            args = mapOf("payload" to BandNotificationBuilder.buildBand1ClearTilePayload(tileId)),
                            emitResultToCallback = false
                        )
                    } else {
                        executeRfcommCommandSync(
                            "WebTile_ClearTile",
                            BandCommands.NotificationProtoBuf,
                            args = BandNotificationBuilder.clearTileArgs(tileId),
                            emitResultToCallback = false
                        )
                    }
                }
                for ((idx, pkt) in pagePackets.withIndex()) {
                    val res = executeRfcommRawBytesSync(pkt, "WebTile_SetPages_$idx", timeoutMs = 15_000L)
                    if (res is CommandResult.Failure) return@synchronized res
                }
                CommandResult.Success(pagePackets.size)
            }
        }
    }

    /** Sends a transient modal dialog targeting a specific tile icon (Band 2 pbType 104 or Band 1 GenericDialog 100). */
    fun sendTileDialog(tileId: UUID, title: String, body: String) {
        if (!isReadyForTileOperations()) return
        if (bandClass == BandClass.CARGO) {
            sendCommandNoWait(
                BandCommands.Notification,
                mapOf("payload" to BandNotificationBuilder.buildBand1GenericDialogPayload(tileId, title, body, forceDialog = true))
            )
            return
        }
        sendCommandNoWait(
            BandCommands.NotificationProtoBuf,
            BandNotificationBuilder.dialogArgs(title, body, tileId)
        )
    }

    /** Queries the Band's current GPS Ephemeris validity dates (Facility 0x7E, Code 13). */
    fun getGpsEphemerisValidity(onResult: (Result<Pair<GpsEphemerisValidity?, String>>) -> Unit) {
        sendCommand(BandCommands.GpsGetEphemerisValidityDates) { res ->
            when (res) {
                is CommandResult.Success -> {
                    val raw = res.value as? ByteArray
                    val hex = raw?.joinToString(" ") { "%02X".format(it) } ?: "null"
                    onResult(Result.success(BandGpsEphemerisManager.parseValidityDates(raw) to hex))
                }
                is CommandResult.Failure -> onResult(Result.failure(IllegalStateException(res.error)))
                else -> onResult(Result.failure(IllegalStateException("Unexpected ephemeris response")))
            }
        }
    }

    /** Uploads a validated binary GPS Ephemeris file to the Band (SystemSettings_SetEphemerisFile). */
    fun uploadGpsEphemeris(ephemerisBytes: ByteArray, onResult: (CommandResult) -> Unit) {
        sendCommand(
            BandCommands.SystemSettingsSetEphemerisFile,
            mapOf("ephemeris" to ephemerisBytes, "timeoutMs" to 60_000L),
            onResult = onResult
        )
    }

    /**
     * Reads [totalBytes] from Band 2 external SPI flash (EFlash) starting at [startAddress]
     * in [chunkSize]-byte chunks using DriverEFlash (0x33, Code 1: EFlash_ReadUnaligned).
     */
    fun readEFlashRange(
        startAddress: Int,
        totalBytes: Int,
        chunkSize: Int = 1024,
        onProgress: ((Int, Int) -> Unit)? = null,
        onResult: (Result<ByteArray>) -> Unit
    ) {
        if (bandClass == BandClass.CARGO) {
            mainHandler.post { onResult(Result.failure(UnsupportedOperationException("Band 1 does not support Band 2 EFlash read"))) }
            return
        }
        if (totalBytes <= 0 || chunkSize <= 0) {
            mainHandler.post { onResult(Result.failure(IllegalArgumentException("Invalid EFlash read range"))) }
            return
        }
        commandExecutor.execute {
            val out = java.io.ByteArrayOutputStream(totalBytes)
            var offset = 0
            while (offset < totalBytes) {
                val addr = startAddress + offset
                val len = minOf(chunkSize, totalBytes - offset)
                val cmd = BandCommands.EFlashReadUnaligned
                val res = executeRfcommCommandSync(
                    name = cmd.name,
                    command = cmd,
                    args = mapOf(
                        "address" to addr,
                        "length" to len,
                        "expectedResponseLength" to len
                    ),
                    emitResultToCallback = false,
                    timeoutMs = 15_000L
                )
                when (res) {
                    is CommandResult.Success -> {
                        val bytes = res.value as? ByteArray
                        if (bytes == null || bytes.size != len) {
                            mainHandler.post {
                                onResult(Result.failure(IllegalStateException("EFlash read at 0x${addr.toString(16)} returned ${bytes?.size ?: 0} B (expected $len B)")))
                            }
                            return@execute
                        }
                        out.write(bytes)
                        offset += len
                        onProgress?.let { cb -> mainHandler.post { cb(offset, totalBytes) } }
                    }
                    is CommandResult.Failure -> {
                        mainHandler.post { onResult(Result.failure(IllegalStateException(res.error))) }
                        return@execute
                    }
                    else -> {
                        mainHandler.post { onResult(Result.failure(IllegalStateException("Unexpected EFlash read result"))) }
                        return@execute
                    }
                }
            }
            val full = out.toByteArray()
            mainHandler.post { onResult(Result.success(full)) }
        }
    }

    /**
     * Streams [totalBytes] from Band 2 external SPI flash (EFlash) starting at [startAddress]
     * directly to [outFile] in [chunkSize]-byte chunks using EFlash_ReadUnaligned (0x33, Code 1).
     */
    fun readEFlashRangeToFile(
        startAddress: Int,
        totalBytes: Int,
        outFile: java.io.File,
        chunkSize: Int = 2048,
        onProgress: ((Int, Int) -> Unit)? = null,
        onResult: (Result<java.io.File>) -> Unit
    ) {
        if (bandClass == BandClass.CARGO) {
            mainHandler.post { onResult(Result.failure(UnsupportedOperationException("Band 1 does not support Band 2 EFlash read"))) }
            return
        }
        if (totalBytes <= 0 || chunkSize <= 0) {
            mainHandler.post { onResult(Result.failure(IllegalArgumentException("Invalid EFlash read range"))) }
            return
        }
        commandExecutor.execute {
            try {
                java.io.BufferedOutputStream(java.io.FileOutputStream(outFile)).use { bos ->
                    var offset = 0
                    while (offset < totalBytes) {
                        val addr = startAddress + offset
                        val len = minOf(chunkSize, totalBytes - offset)
                        val cmd = BandCommands.EFlashReadUnaligned
                        val res = executeRfcommCommandSync(
                            name = cmd.name,
                            command = cmd,
                            args = mapOf(
                                "address" to addr,
                                "length" to len,
                                "expectedResponseLength" to len
                            ),
                            emitResultToCallback = false,
                            timeoutMs = 15_000L
                        )
                        when (res) {
                            is CommandResult.Success -> {
                                val bytes = res.value as? ByteArray
                                if (bytes == null || bytes.size != len) {
                                    throw IllegalStateException("EFlash read at 0x${addr.toString(16)} returned ${bytes?.size ?: 0} B (expected $len B)")
                                }
                                bos.write(bytes)
                                offset += len
                                onProgress?.let { cb -> mainHandler.post { cb(offset, totalBytes) } }
                            }
                            is CommandResult.Failure -> throw IllegalStateException(res.error)
                            else -> throw IllegalStateException("Unexpected EFlash read result")
                        }
                    }
                    bos.flush()
                }
                mainHandler.post { onResult(Result.success(outFile)) }
            } catch (t: Throwable) {
                mainHandler.post { onResult(Result.failure(t)) }
            }
        }
    }

    private fun runHubTileCommandSync(timeoutMs: Long, action: () -> CommandResult): CommandResult {
        val attempt = connectionAttemptId
        val address = connectedDevice?.address ?: return CommandResult.Failure("Band not connected")
        return BandHubLogic.runTileCommand(commandExecutor, timeoutMs) {
            synchronized(rfcommLock) {
                if (connectionAttemptId != attempt || connectedDevice?.address != address || !isReadyForTileOperations()) {
                    CommandResult.Failure("Band connection changed before the tile command started")
                } else {
                    action()
                }
            }
        }
    }

    internal fun runOwnedHubTileCommandSync(
        tileId: UUID,
        ownerId: UUID,
        otherKnownOwners: Set<UUID> = emptySet(),
        action: () -> CommandResult
    ): CommandResult = runHubTileCommandSync(20_000L) {
        if (!isOwnedHubTile(tileId, ownerId, otherKnownOwners)) {
            Log.w(TAG, "Hub tile command rejected for $tileId: storedOwner=${hubOwnerForTile(tileId)}, callerOwner=$ownerId")
            CommandResult.Failure("Tile is not owned by this companion app")
        } else {
            action()
        }
    }

    internal fun sendOwnedHubTileMessage(
        tileId: UUID,
        ownerId: UUID,
        args: Map<String, Any?>,
        otherKnownOwners: Set<UUID> = emptySet()
    ) {
        val attempt = connectionAttemptId
        val address = connectedDevice?.address ?: return
        commandExecutor.execute {
            synchronized(rfcommLock) {
                if (connectionAttemptId == attempt && connectedDevice?.address == address && isReadyForTileOperations()) {
                    if (isOwnedHubTile(tileId, ownerId, otherKnownOwners)) {
                        executeRfcommCommandSync("HubTileMessage", BandCommands.NotificationProtoBuf, args)
                    } else {
                        Log.w(TAG, "Hub tile message rejected for $tileId: storedOwner=${hubOwnerForTile(tileId)}, callerOwner=$ownerId")
                    }
                }
            }
        }
    }

    private fun isOwnedHubTile(tileId: UUID, ownerId: UUID, otherKnownOwners: Set<UUID> = emptySet()): Boolean {
        val existingOwner = hubOwnerForTile(tileId) ?: return false
        return BandHubLogic.canClaimExistingHubTile(
            tileId = tileId,
            existingOwner = existingOwner,
            callerOwner = ownerId,
            otherKnownOwners = otherKnownOwners,
            allowUnclaimedOrphan = true
        )
    }

    private fun hubOwnerForTile(tileId: UUID): UUID? {
        if (hubTileOwners == null || hubTileOwnersSocket !== rfcommSocket) {
            val raw = getInstalledTilesRawSync(withIcons = false) ?: return null
            hubTileOwners = BandTileInstaller.parseInstalledTiles(raw).mapNotNull { descriptor ->
                BandTileInstaller.parseTileDescriptor(descriptor)?.let { it.tileId to it.ownerId }
            }.toMap()
            hubTileOwnersSocket = rfcommSocket
        }
        return hubTileOwners?.get(tileId)
    }

    private fun invalidateHubTileOwnersForWrite(facility: Facility, code: Int) {
        if ((facility == Facility.ModuleInstalledAppList && code == 1) ||
            (facility == Facility.ModuleFireballAppsManagement && code in 0..1)) {
            hubTileOwners = null
            hubTileOwnersSocket = null
        }
    }

    internal fun installCustomTileWithIconsSync(
        tileId: UUID,
        ownerId: UUID,
        name: String,
        layoutBlob: ByteArray,
        rleIcons: List<ByteArray>,
        otherKnownOwners: Set<UUID> = emptySet()
    ): CommandResult = runHubTileCommandSync(30_000L) {
        if (installCustomTileWithIconsOnCommandThread(tileId, ownerId, name, layoutBlob, rleIcons, otherKnownOwners)) {
            CommandResult.Success(true)
        } else {
            CommandResult.Failure("Unable to install custom tile")
        }
    }

    private fun installCustomTileWithIconsOnCommandThread(
        tileId: UUID,
        ownerId: UUID,
        name: String,
        layoutBlob: ByteArray,
        rleIcons: List<ByteArray>,
        otherKnownOwners: Set<UUID> = emptySet()
    ): Boolean {
        if (!isReadyForTileOperations()) return false
        if (BandTileStripManager.isManagedStockTile(tileId) || tileId == BandTileInstaller.MUSIC_TILE_ID) return false
        if (rleIcons.isEmpty() || rleIcons.size > 15) return false

        isStripSyncActive = true
        try {
            val existingTiles = synchronized(rfcommLock) {
                val rawStripBytes = getInstalledTilesRawSync(withIcons = false) ?: return false
                val tiles = BandTileInstaller.parseInstalledTiles(rawStripBytes)
                val (maxActive, _) = ensureTileCapacitiesSync()
                if (tiles.size >= maxActive && !tiles.any { it.size >= 16 && it.copyOfRange(0, 16).contentEquals(tileId.uuidToBytes()) }) {
                    Log.w(TAG, "installCustomTileWithIcons rejected: strip full (${tiles.size}/$maxActive)")
                    return false
                }
                tiles
            }

            val tileIdBytes = tileId.uuidToBytes()
            val existing = existingTiles.firstOrNull { rawTile ->
                rawTile.size >= 16 && rawTile.copyOfRange(0, 16).contentEquals(tileIdBytes)
            }
            val isExisting = existing != null
            val existingOwner = existing?.let { BandTileInstaller.parseTileDescriptor(it)?.ownerId }
            if (isExisting && !BandHubLogic.canClaimExistingHubTile(
                    tileId = tileId,
                    existingOwner = existingOwner,
                    callerOwner = ownerId,
                    otherKnownOwners = otherKnownOwners,
                    allowUnclaimedOrphan = true
                )
            ) {
                Log.w(TAG, "installCustomTileWithIcons rejected for $tileId: owned by $existingOwner, caller=$ownerId")
                return false
            }
            val migratingLegacyOwner = isExisting && existingOwner != ownerId

            val orderedExistingTiles = existingTiles.sortedWith(
                compareBy<ByteArray> {
                    BandTileInstaller.parseTileDescriptor(it)?.order ?: Int.MAX_VALUE
                }.thenBy { it.copyOfRange(0, minOf(16, it.size)).toHexString() }
            ).toMutableList()

            if (!isExisting) {
                val newTileData = BandTileInstaller.buildTileData(
                    tileId = tileId,
                    name = name,
                    order = 0,
                    settingsMask = BandTileInstaller.TileSettings.ENABLE_NOTIFICATION or
                            BandTileInstaller.TileSettings.ENABLE_BADGING or
                            BandTileInstaller.TileSettings.ENABLE_AUTO_UPDATE,
                    ownerId = ownerId
                )
                orderedExistingTiles.add(0, newTileData)
            } else if (migratingLegacyOwner) {
                Log.i(TAG, "Migrating legacy tile $tileId ownership from $existingOwner to $ownerId")
                for (i in orderedExistingTiles.indices) {
                    val desc = orderedExistingTiles[i]
                    if (desc.size == BandTileInstaller.TILE_DATA_SIZE &&
                        desc.copyOfRange(0, 16).contentEquals(tileIdBytes)
                    ) {
                        val updated = desc.copyOf()
                        ownerId.uuidToBytes().copyInto(updated, 72)
                        orderedExistingTiles[i] = updated
                        break
                    }
                }
            }

            synchronized(rfcommLock) {
                val syncStartRes = executeRfcommRawBytesSync(
                    BandTileInstaller.buildSyncStartPacket(),
                    "InstalledAppList_StartStripSyncStart",
                    timeoutMs = 60000L
                )
                if (syncStartRes is CommandResult.Failure) return false

                val syncEndResult: CommandResult
                try {
                    Thread.sleep(500)
                    // Register icons (Facility 0xD3, Code 0 for new registration, Code 2 for existing)
                    val regCode = if (isExisting) 2 else 0
                    val regPayload = BandTileInstaller.buildDynamicAppRegistrationPayload(tileId, rleIcons)
                    val regCmd = CommandPacket(
                        facility = Facility.ModuleFireballAppsManagement,
                        code = regCode,
                        transferless = false,
                        dataLength = regPayload.size,
                        arguments = ByteArray(0)
                    )
                    val regRes = executeRfcommRawBytesSync(regCmd.toBytes() + regPayload, "DynamicApp_RegisterApp", timeoutMs = 60000L)
                    if (regRes is CommandResult.Failure) return false

                    if (executeRfcommRawBytesSync(
                        BandTileInstaller.buildSetTileIconIndexPacket(tileId, BandTileInstaller.CODE_DYNAMIC_APP_SET_TILE_INDEX, 0),
                        "DynamicApp_SetAppTileIndex",
                        15000L
                    ) is CommandResult.Failure) return false
                    if (executeRfcommRawBytesSync(
                        BandTileInstaller.buildSetTileIconIndexPacket(tileId, BandTileInstaller.CODE_DYNAMIC_APP_SET_BADGE_INDEX, if (rleIcons.size > 1) 1 else 0),
                        "DynamicApp_SetAppBadgeTileIndex",
                        15000L
                    ) is CommandResult.Failure) return false
                    if (executeRfcommRawBytesSync(
                        BandTileInstaller.buildSetTileIconIndexPacket(tileId, BandTileInstaller.CODE_DYNAMIC_APP_SET_NOTIFICATION_INDEX, if (rleIcons.size > 1) 1 else 0),
                        "DynamicApp_SetAppNotificationTileIndex",
                        15000L
                    ) is CommandResult.Failure) return false

                    if (!isExisting || migratingLegacyOwner) {
                        val dataStage = BandTileInstaller.buildSetInstalledAppListDataStage(orderedExistingTiles)
                        val setStripPacket = CommandPacket(
                            facility = Facility.ModuleInstalledAppList,
                            code = 1,
                            transferless = false,
                            dataLength = dataStage.size,
                            arguments = int32le(orderedExistingTiles.size)
                        )
                        val setStripRes = executeRfcommPacketSync(
                            name = "InstalledAppList_Set",
                            packet = setStripPacket,
                            dataStageBytes = dataStage,
                            expectedResponseLength = 0,
                            responseParser = { true },
                            emitResultToCallback = false,
                            timeoutMs = 60000L
                        )
                        if (setStripRes is CommandResult.Failure) return false
                    }

                    Thread.sleep(500)
                } finally {
                    syncEndResult = executeRfcommRawBytesSync(
                        BandTileInstaller.buildSyncEndPacket(),
                        "InstalledAppList_StartStripSyncEnd",
                        timeoutMs = 60000L
                    )
                }
                if (syncEndResult is CommandResult.Failure) return false
            }

            Thread.sleep(1500)

            if (layoutBlob.isNotEmpty()) {
                val layoutPacket = BandTileInstaller.buildSetPageLayoutPacket(tileId, 0, layoutBlob)
                if (executeRfcommRawBytesSync(layoutPacket, "DynamicPageLayout_Set", timeoutMs = 60000L) is CommandResult.Failure) return false
            }

            val verified = synchronized(rfcommLock) { getInstalledTilesRawSync(withIcons = false) } ?: return false
            return BandTileInstaller.parseInstalledTiles(verified).any {
                BandTileInstaller.parseTileDescriptor(it)?.let { tile -> tile.tileId == tileId && tile.ownerId == ownerId } == true
            }
        } catch (e: Exception) {
            Log.e(TAG, "installCustomTileWithIconsSync error: ${e.message}", e)
            return false
        } finally {
            isStripSyncActive = false
            if (!isRfcommConnected && connectedDevice != null) {
                ensureRfcommConnectedSync()
            }
        }
    }

    /**
     * Updates the Starbucks card barcode and formatted text on the Band 2.
     * Uses Facility.ModuleNotification (0xCC), Code 0, MessageType 101 (NotificationID.GenericUpdate).
     */
    fun updateStarbucksCard(
        cardNumber: String,
        tileId: UUID = BandTileInstaller.STARBUCKS_TILE_ID,
        onResult: ((CommandResult) -> Unit)? = null
    ) {
        commandExecutor.execute {
            try {
                if (!isRfcommConnected) {
                    val failure = CommandResult.Failure("Band not connected via RFCOMM")
                    mainHandler.post {
                        callback.onCommandResult("UpdateStarbucksCard", failure)
                        onResult?.invoke(failure)
                    }
                    return@execute
                }
                val clean = cardNumber.filter { it.isDigit() || it.isLetter() }
                if (clean.isBlank()) {
                    val failure = CommandResult.Failure("Card number cannot be empty")
                    mainHandler.post {
                        callback.onCommandResult("UpdateStarbucksCard", failure)
                        onResult?.invoke(failure)
                    }
                    return@execute
                }

                Log.i(TAG, "Updating Starbucks Card Barcode on Band ($clean)...")
                val packet = BandTileInstaller.buildStarbucksCardPagePacket(clean, tileId)
                val res = executeRfcommRawBytesSync(packet, "SetPages_StarbucksBarcode", timeoutMs = 15000L)
                mainHandler.post {
                    callback.onCommandResult("UpdateStarbucksCard", res)
                    onResult?.invoke(res)
                }
            } catch (e: Exception) {
                Log.e(TAG, "updateStarbucksCard failed: ${e.message}", e)
                val failure = CommandResult.Failure("Failed to update Starbucks Card: ${e.message}")
                mainHandler.post {
                    callback.onCommandResult("UpdateStarbucksCard", failure)
                    onResult?.invoke(failure)
                }
            }
        }
    }

    /**
     * General API to update page elements for any custom tile.
     */
    fun setTilePages(
        tileId: UUID,
        pageId: UUID,
        layoutIndex: Int,
        elements: List<BandTileInstaller.PageElement>,
        onResult: ((CommandResult) -> Unit)? = null
    ) {
        commandExecutor.execute {
            try {
                if (!isRfcommConnected) {
                    val failure = CommandResult.Failure("Band not connected via RFCOMM")
                    mainHandler.post {
                        callback.onCommandResult("SetTilePages", failure)
                        onResult?.invoke(failure)
                    }
                    return@execute
                }
                val packet = BandTileInstaller.buildSetPagesPacket(tileId, pageId, layoutIndex, elements)
                val res = executeRfcommRawBytesSync(packet, "SetPages", timeoutMs = 15000L)
                mainHandler.post {
                    callback.onCommandResult("SetTilePages", res)
                    onResult?.invoke(res)
                }
            } catch (e: Exception) {
                Log.e(TAG, "setTilePages failed: ${e.message}", e)
                val failure = CommandResult.Failure("Failed to set tile pages: ${e.message}")
                mainHandler.post {
                    callback.onCommandResult("SetTilePages", failure)
                    onResult?.invoke(failure)
                }
            }
        }
    }

    /**
     * Pushes a batch of pre-built SetPages RFCOMM packets for a tile (e.g., Loyalty Cards or Finance),
     * optionally uploading the tile's registered binary layouts first.
     */
    fun pushTilePagePackets(
        tileId: UUID,
        packets: List<ByteArray>,
        uploadLayouts: Boolean = true,
        onResult: (CommandResult) -> Unit
    ) {
        commandExecutor.execute {
            try {
                if (!isRfcommConnected) {
                    mainHandler.post { onResult(CommandResult.Failure("Band not connected via RFCOMM")) }
                    return@execute
                }
                if (uploadLayouts) {
                    val layouts = BandTileInstaller.getStockPageLayouts(tileId, bandClass, context)
                    layouts.forEachIndexed { idx, blob ->
                        val layoutPkt = BandTileInstaller.buildSetPageLayoutPacket(tileId, idx, blob)
                        executeRfcommRawBytesSync(layoutPkt, "SetLayout_${idx}", timeoutMs = 15000L)
                    }
                }
                var lastRes: CommandResult = CommandResult.Success(true)
                for ((idx, pkt) in packets.withIndex()) {
                    lastRes = executeRfcommRawBytesSync(pkt, "SetPages_$idx", timeoutMs = 15000L)
                    if (lastRes is CommandResult.Failure) break
                }
                mainHandler.post { onResult(lastRes) }
            } catch (e: Exception) {
                Log.e(TAG, "pushTilePagePackets failed: ${e.message}", e)
                mainHandler.post { onResult(CommandResult.Failure("Failed to push tile pages: ${e.message}")) }
            }
        }
    }

    /** Removes a custom tile and preserves the order of the surviving strip entries. */
    fun removeCustomTile(
        tileId: UUID,
        requireOwnership: Boolean = true,
        onResult: ((CommandResult) -> Unit)? = null
    ) {
        val attempt = connectionAttemptId
        val address = connectedDevice?.address
        commandExecutor.execute {
            val result = synchronized(rfcommLock) {
                if (address == null || connectionAttemptId != attempt || connectedDevice?.address != address) {
                    CommandResult.Failure("Band connection changed before the tile command started")
                } else {
                    removeCustomTileOnCommandThread(tileId, requireOwnership)
                }
            }
            mainHandler.post {
                callback.onCommandResult("RemoveTile", result)
                onResult?.invoke(result)
            }
        }
    }

    internal fun removeOwnedHubTileSync(
        tileId: UUID,
        ownerId: UUID,
        otherKnownOwners: Set<UUID> = emptySet()
    ): CommandResult = runHubTileCommandSync(10_000L) {
        removeCustomTileOnCommandThread(
            tileId,
            requireOwnership = true,
            requiredOwnerId = ownerId,
            otherKnownOwners = otherKnownOwners
        )
    }

    private fun removeCustomTileOnCommandThread(
        tileId: UUID,
        requireOwnership: Boolean,
        requiredOwnerId: UUID? = null,
        otherKnownOwners: Set<UUID> = emptySet()
    ): CommandResult {
        if (!isRfcommConnected) return CommandResult.Failure("Band not connected via RFCOMM")
        if (BandTileStripManager.isKnownNativeTile(tileId) ||
            (requiredOwnerId != null && BandTileStripManager.isManagedStockTile(tileId))) {
            return CommandResult.Failure("Stock Band tiles cannot be removed as custom apps")
        }

        isStripSyncActive = true
        try {
            val existingTiles = synchronized(rfcommLock) {
                getInstalledTilesRawSync(withIcons = false)?.let(BandTileInstaller::parseInstalledTiles)
            } ?: return CommandResult.Failure("Could not read existing tile strip from Band")
            val tileIdBytes = tileId.uuidToBytes()
            val target = existingTiles.singleOrNull {
                it.size >= 16 && it.copyOfRange(0, 16).contentEquals(tileIdBytes)
            } ?: return CommandResult.Failure("Tile $tileId does not have a unique entry on the Band start strip")
            val owner = BandTileInstaller.parseTileDescriptor(target)?.ownerId
            val isAuthorized = when {
                requiredOwnerId != null -> BandHubLogic.canClaimExistingHubTile(
                    tileId = tileId,
                    existingOwner = owner,
                    callerOwner = requiredOwnerId,
                    otherKnownOwners = otherKnownOwners,
                    allowUnclaimedOrphan = true
                )
                requireOwnership -> owner == BandAppId.APP_ID || owner == UUID(0L, 0L)
                else -> true
            }
            if (!isAuthorized) return CommandResult.Failure("Tile $tileId is owned by another application")

            val remaining = existingTiles.filter { it !== target }
                .sortedBy { BandTileInstaller.parseTileDescriptor(it)?.order ?: Int.MAX_VALUE }
            synchronized(rfcommLock) {
                val start = executeRfcommRawBytesSync(
                    BandTileInstaller.buildSyncStartPacket(),
                    "InstalledAppList_StartStripSyncStart",
                    timeoutMs = 60_000L
                )
                if (start is CommandResult.Failure) return start

                val end: CommandResult
                var removed = false
                val update = try {
                    Thread.sleep(500)
                    val remove = executeRfcommRawBytesSync(
                        BandTileInstaller.buildRemoveAppPacket(tileId), "DynamicApp_RemoveApp", timeoutMs = 60_000L
                    )
                    if (remove is CommandResult.Failure) {
                        if (remove.outcomeUnknown) return remove
                        Log.w(TAG, "DynamicApp_RemoveApp non-fatal warning: ${remove.error}")
                    } else {
                        removed = true
                    }

                    val dataStage = BandTileInstaller.buildSetInstalledAppListDataStage(remaining)
                    executeRfcommPacketSync(
                        name = "InstalledAppList_Set",
                        packet = CommandPacket(
                            facility = Facility.ModuleInstalledAppList,
                            code = 1,
                            transferless = false,
                            dataLength = dataStage.size,
                            arguments = int32le(remaining.size)
                        ),
                        dataStageBytes = dataStage,
                        expectedResponseLength = 0,
                        responseParser = { true },
                        emitResultToCallback = false,
                        timeoutMs = 60_000L
                    ).also { Thread.sleep(500) }
                } finally {
                    end = executeRfcommRawBytesSync(
                        BandTileInstaller.buildSyncEndPacket(),
                        "InstalledAppList_StartStripSyncEnd",
                        timeoutMs = 60_000L
                    )
                }
                if (update is CommandResult.Failure) {
                    return update.copy(outcomeUnknown = update.outcomeUnknown || removed)
                }
                if (end is CommandResult.Failure) return end.copy(outcomeUnknown = true)
            }

            Thread.sleep(1500)
            return CommandResult.Success("Tile removed successfully from Band")
        } catch (e: Exception) {
            Log.e(TAG, "removeCustomTile failed", e)
            return CommandResult.Failure("Failed to remove tile: ${e.message}", outcomeUnknown = true)
        } finally {
            isStripSyncActive = false
            if (!isRfcommConnected && connectedDevice != null) ensureRfcommConnectedSync()
        }
    }

    /**
     * Diagnostic routine to test tile capacity queries and sync commands on the Band.
     */
    fun testTileCommands(logger: (String) -> Unit) {
        commandExecutor.execute {
            try {
                logger("--- Testing Tile Protocol Commands ---")

                val apiVer = executeRfcommCommandSync("CoreModule_GetApiVersion", BandCommands.CoreModuleGetApiVersion)
                logger("1. CoreModule_GetApiVersion: $apiVer")

                val maxCount = executeRfcommCommandSync(
                    "InstalledAppList_GetMaxTileCount",
                    BandCommands.InstalledAppListGetMaxTileCount
                )
                logger("2. InstalledAppList_GetMaxTileCount: $maxCount")

                val (_, allocatedCap) = ensureTileCapacitiesSync()
                logger("3. Query Allocated Capacity: $allocatedCap")
                val expectedNoImageBytes = 4 + allocatedCap * BandTileInstaller.TILE_DATA_SIZE
                logger("Calculated NoImages bytes: $expectedNoImageBytes for cap=$allocatedCap")

                val getNoImagesRes = executeRfcommPacketSync(
                    name = "InstalledAppList_GetNoImages",
                    packet = CommandPacket(
                        facility = Facility.ModuleInstalledAppList,
                        code = 18,
                        transferless = true,
                        dataLength = expectedNoImageBytes,
                        arguments = ByteArray(0)
                    ),
                    dataStageBytes = ByteArray(0),
                    expectedResponseLength = expectedNoImageBytes,
                    responseParser = { raw ->
                        val count = if (raw.size >= 4) {
                            (raw[0].toLong() and 0xFF) or
                                    ((raw[1].toLong() and 0xFF) shl 8) or
                                    ((raw[2].toLong() and 0xFF) shl 16) or
                                    ((raw[3].toLong() and 0xFF) shl 24)
                        } else 0L
                        val parsedTiles = BandTileInstaller.parseInstalledTiles(raw)
                        val tileNames = parsedTiles.mapIndexedNotNull { idx, tileBytes ->
                            val info = BandTileInstaller.parseTileDescriptor(tileBytes)
                            if (info != null) "[$idx] ${info.name} (order=${info.order}, ID=${info.tileId})" else null
                        }
                        "count=$count (rawLen=${raw.size})\n" + tileNames.joinToString("\n")
                    },
                    emitResultToCallback = true
                )
                logger("4. InstalledAppList_GetNoImages ($expectedNoImageBytes B):\n$getNoImagesRes")

                logger("--- Test Complete ---")
            } catch (e: Exception) {
                logger("testTileCommands error: ${e.message}")
                Log.e(TAG, "testTileCommands failed", e)
            }
        }
    }

    /** Read-only logger count query. Caller must invoke this off the main thread. */
    override fun getChunkCounts(): LoggerChunkCounts {
        val result = executeRfcommCommandSync(
            BandCommands.LoggerGetChunkCounts.name,
            BandCommands.LoggerGetChunkCounts,
            args = mapOf("expectedResponseLength" to 8),
            emitResultToCallback = false,
            timeoutMs = 15000L
        )
        if (result is CommandResult.Failure) throw java.io.IOException(result.error)
        val counts = (result as? CommandResult.Success)?.value as? LoggerChunkCounts
            ?: throw java.io.IOException("Logger_GetChunkCounts returned malformed data")
        if (counts.logged > counts.total) throw java.io.IOException("Band returned invalid logger chunk counts")
        Log.i(TAG, "Logger chunk counts: logged=${counts.logged}, total=${counts.total}")
        return counts
    }

    /** Read-only logger metadata query, checked against the SDK's chunk bounds. */
    override fun getChunkRangeMetadata(requestedChunkCount: Int): ChunkRangeMetadata? {
        require(requestedChunkCount in 1..LoggerProtocol.MAX_METADATA_CHUNKS)
        val result = executeRfcommCommandSync(
            BandCommands.LoggerGetChunkRangeMetadata.name,
            BandCommands.LoggerGetChunkRangeMetadata,
            args = mapOf("count" to requestedChunkCount, "expectedResponseLength" to 12),
            emitResultToCallback = false,
            timeoutMs = 15000L
        )
        if (result is CommandResult.Failure) throw java.io.IOException(result.error)
        val metadata = (result as? CommandResult.Success)?.value as? ChunkRangeMetadata
            ?: return null
        if (!LoggerProtocol.isValidRangeMetadata(metadata, requestedChunkCount)) return null
        Log.i(
            TAG,
            "Logger range metadata: requested=$requestedChunkCount start=${metadata.startSeq} " +
                    "end=${metadata.endSeq} bytes=${metadata.byteCount}"
        )
        return metadata
    }

    override fun supportsStreamingRangeData(): Boolean = true

    /**
     * Streams validated logger bytes directly to [output] in 32 KiB chunks with an activity-based
     * stall watchdog, supporting multi-megabyte Band captures without holding them in RAM.
     */
    override fun streamChunkRangeData(
        range: ChunkRangeMetadata,
        output: java.io.OutputStream,
        onBytesRead: (bytesRead: Long, totalBytes: Long) -> Unit
    ) {
        require(
            range.byteCount in 1..LoggerProtocol.MAX_STREAM_BYTES &&
                LoggerProtocol.isValidRangeMetadata(range, LoggerProtocol.MAX_METADATA_CHUNKS)
        )
        val headerArgs = BandCommands.LoggerGetChunkRangeData.argumentBuilder(
            mapOf(
                "startSeq" to range.startSeq.toInt(),
                "endSeq" to range.endSeq.toInt(),
                "length" to range.byteCount.toInt()
            )
        )
        val packet = CommandPacket(
            facility = BandCommands.LoggerGetChunkRangeData.facility,
            code = BandCommands.LoggerGetChunkRangeData.code,
            transferless = true,
            dataLength = range.byteCount.toInt(),
            arguments = headerArgs
        )
        executeRfcommStreamToOutputSync(
            name = BandCommands.LoggerGetChunkRangeData.name,
            packet = packet,
            expectedResponseLength = range.byteCount,
            output = output,
            stallTimeoutMs = 20_000L,
            onBytesRead = onBytesRead
        )
    }

    private fun executeRfcommStreamToOutputSync(
        name: String,
        packet: CommandPacket,
        expectedResponseLength: Long,
        output: java.io.OutputStream,
        stallTimeoutMs: Long = 20_000L,
        onBytesRead: (bytesRead: Long, totalBytes: Long) -> Unit
    ) {
        synchronized(rfcommLock) {
            val currentOut = rfcommOut
            val currentInp = rfcommIn
            val socketOpen = try { rfcommSocket?.isConnected == true } catch (_: Exception) { false }
            if (currentOut == null || currentInp == null || !isRfcommConnected || !socketOpen) {
                throw java.io.IOException("RFCOMM not connected (state=$connectionState)")
            }

            val now = SystemClock.elapsedRealtime()
            val timeSinceLast = now - lastRfcommCommandEndTimeMs
            if (lastRfcommCommandEndTimeMs > 0L && timeSinceLast < RFCOMM_INTER_COMMAND_PACING_MS) {
                try {
                    Thread.sleep(RFCOMM_INTER_COMMAND_PACING_MS - timeSinceLast)
                } catch (_: InterruptedException) {
                    Thread.currentThread().interrupt()
                }
            }

            try {
                val packetBytes = packet.toBytes()
                val currentSocket = rfcommSocket
                val (bytesWritten, statusCode) = SocketActivityWatchdog(
                    currentSocket,
                    stallTimeoutMs,
                    watchdogScheduler
                ).use { watchdog ->
                    var writePhase = true
                    try {
                        CargoFraming.writeCargoCommand(
                            currentOut,
                            packetBytes,
                            ByteArray(0),
                            CargoFrameMode.PREFIXED_COMMAND
                        )
                        watchdog.markActivity()
                        writePhase = false
                        Log.i(TAG, "RFCOMM streaming $name ($expectedResponseLength bytes)...")
                        CargoFraming.readCommandResponseToStream(
                            inputStream = currentInp,
                            expectedResponseLength = expectedResponseLength,
                            outputStream = output,
                            stallTimeoutMs = stallTimeoutMs,
                            onActivity = { watchdog.markActivity() },
                            onProgress = onBytesRead
                        )
                    } catch (e: Exception) {
                        if (watchdog.hasTimedOut()) {
                            val phase = if (writePhase) "Write" else "Read"
                            throw SocketTimeoutException(
                                "$phase stalled for ${stallTimeoutMs}ms during $name; transport closed by watchdog: ${e.message}"
                            )
                        }
                        throw e
                    }
                }

                val isError = (statusCode.toLong() and 0x80000000L) != 0L
                if (isError) {
                    val decoded = decodeBandStatus(statusCode)
                    Log.w(TAG, "RFCOMM stream $name returned error status: $decoded")
                    throw java.io.IOException(decoded)
                }
                if (bytesWritten != expectedResponseLength) {
                    throw java.io.IOException("Logger returned $bytesWritten bytes; expected $expectedResponseLength")
                }
                Log.i(TAG, "RFCOMM stream $name completed ($bytesWritten bytes, status=0x%08X)".format(statusCode))
            } catch (e: Exception) {
                val isBandStatusError = e.message?.startsWith("status=0x") == true
                if (!isBandStatusError) {
                    Log.e(TAG, "RFCOMM stream transport error in $name: ${e.message}")
                    if (!isStripSyncActive) {
                        setConnectionState(BandConnectionState.RECOVERING)
                        disconnect(keepBondReceiver = true)
                    }
                }
                if (e is java.io.IOException) throw e
                throw java.io.IOException(e.message ?: "RFCOMM stream failed", e)
            } finally {
                lastRfcommCommandEndTimeMs = SystemClock.elapsedRealtime()
            }
        }
    }

    /** Read-only logger bytes for one already validated range. Never acknowledges/deletes data. */
    override fun getChunkRangeData(range: ChunkRangeMetadata): ByteArray {
        require(range.byteCount in 1..LoggerProtocol.MAX_SNAPSHOT_BYTES &&
            LoggerProtocol.isValidRangeMetadata(range, LoggerProtocol.MAX_METADATA_CHUNKS))
        val result = executeRfcommCommandSync(
            BandCommands.LoggerGetChunkRangeData.name,
            BandCommands.LoggerGetChunkRangeData,
            args = mapOf(
                "startSeq" to range.startSeq.toInt(),
                "endSeq" to range.endSeq.toInt(),
                "length" to range.byteCount.toInt(),
                "expectedResponseLength" to range.byteCount.toInt()
            ),
            emitResultToCallback = false,
            timeoutMs = maxOf(30000L, 15000L + range.byteCount * 1000L / 32768L)
        )
        if (result is CommandResult.Failure) throw java.io.IOException(result.error)
        val bytes = (result as? CommandResult.Success)?.value as? ByteArray
            ?: throw java.io.IOException("Logger_GetChunkRangeData returned no bytes")
        if (bytes.size.toLong() != range.byteCount) {
            throw java.io.IOException("Logger returned ${bytes.size} bytes; expected ${range.byteCount}")
        }
        return bytes
    }

    override fun flushLogger() {
        val result = executeRfcommCommandSync(
            BandCommands.LoggerFlush.name,
            BandCommands.LoggerFlush,
            emitResultToCallback = false,
            timeoutMs = 10000L
        )
        if (result is CommandResult.Failure) throw java.io.IOException(result.error)
        Log.i(TAG, "Logger_Flush completed")
    }

    override fun deleteChunkRange(range: ChunkRangeMetadata) {
        val result = executeRfcommCommandSync(
            BandCommands.LoggerDeleteChunkRange.name,
            BandCommands.LoggerDeleteChunkRange,
            args = mapOf(
                "startSeq" to range.startSeq.toInt(),
                "endSeq" to range.endSeq.toInt(),
                "byteCount" to range.byteCount.toInt()
            ),
            emitResultToCallback = false,
            timeoutMs = 10000L
        )
        if (result is CommandResult.Failure) throw java.io.IOException(result.error)
        Log.i(TAG, "Logger_DeleteChunkRange completed for ${range.startSeq}..${range.endSeq}")
    }

    fun getSleepStatistics(onResult: (CommandResult) -> Unit) {
        commandExecutor.execute {
            val result = executeRfcommCommandSync(
                BandCommands.PersistedStatisticsGetSleep.name,
                BandCommands.PersistedStatisticsGetSleep,
                emitResultToCallback = true,
                timeoutMs = 15000L
            )
            mainHandler.post { onResult(result) }
        }
    }

    fun getSleepStatisticsSync(): BandSleepStatistics? {
        val result = executeRfcommCommandSync(
            BandCommands.PersistedStatisticsGetSleep.name,
            BandCommands.PersistedStatisticsGetSleep,
            emitResultToCallback = false,
            timeoutMs = 15000L
        )
        if (result is CommandResult.Failure) throw java.io.IOException(result.error)
        return (result as? CommandResult.Success)?.value as? BandSleepStatistics
    }

    fun getRunStatistics(onResult: (CommandResult) -> Unit) {
        commandExecutor.execute {
            val result = executeRfcommCommandSync(
                BandCommands.PersistedStatisticsGetRun.name,
                BandCommands.PersistedStatisticsGetRun,
                emitResultToCallback = true,
                timeoutMs = 3000L
            )
            mainHandler.post { onResult(result) }
        }
    }

    fun getRunStatisticsSync(): BandRunStatistics? {
        val result = executeRfcommCommandSync(
            BandCommands.PersistedStatisticsGetRun.name,
            BandCommands.PersistedStatisticsGetRun,
            emitResultToCallback = false,
            timeoutMs = 3000L
        )
        if (result is CommandResult.Failure) throw java.io.IOException(result.error)
        return (result as? CommandResult.Success)?.value as? BandRunStatistics
    }

    fun getWorkoutStatistics(onResult: (CommandResult) -> Unit) {
        commandExecutor.execute {
            val result = executeRfcommCommandSync(
                BandCommands.PersistedStatisticsGetWorkout.name,
                BandCommands.PersistedStatisticsGetWorkout,
                emitResultToCallback = true,
                timeoutMs = 3000L
            )
            mainHandler.post { onResult(result) }
        }
    }

    fun getWorkoutStatisticsSync(): BandWorkoutStatistics? {
        val result = executeRfcommCommandSync(
            BandCommands.PersistedStatisticsGetWorkout.name,
            BandCommands.PersistedStatisticsGetWorkout,
            emitResultToCallback = false,
            timeoutMs = 3000L
        )
        if (result is CommandResult.Failure) throw java.io.IOException(result.error)
        return (result as? CommandResult.Success)?.value as? BandWorkoutStatistics
    }

    fun getWorkoutGuidedStatisticsSync(): BandWorkoutStatistics? {
        val result = executeRfcommCommandSync(
            BandCommands.PersistedStatisticsGetWorkoutGuided.name,
            BandCommands.PersistedStatisticsGetWorkoutGuided,
            emitResultToCallback = false,
            timeoutMs = 3000L
        )
        if (result is CommandResult.Failure) throw java.io.IOException(result.error)
        return (result as? CommandResult.Success)?.value as? BandWorkoutStatistics
    }


    /**
     * Queries the on-device battery gauge over the primary RFCOMM channel.
     * Subscribes to BatteryGauge, waits for the firmware sample to enter the FIFO,
     * reads the payload via GetData, and dispatches onBatteryInfo.
     */
    fun fetchBatteryLevelSync(): BatteryInfo? {
        synchronized(rfcommLock) {
            if (!isRfcommConnected || connectionState != BandConnectionState.READY || isStripSyncActive) return null

            var subscribed = false
            var battery: BatteryInfo? = null
            var receivedViaPush = false
            val pushActive = pushSocket?.isConnected == true
            val pushLatch = if (pushActive) CountDownLatch(1) else null
            if (pushLatch != null) {
                pendingBatteryInfo = null
                pendingBatteryLatch = pushLatch
            }
            try {
                // 1. Subscribe to BatteryGauge
                val subRes = executeRfcommCommandSync(
                    BandCommands.RemoteSubscriptionSubscribe.name,
                    BandCommands.RemoteSubscriptionSubscribe,
                    args = mapOf("sensorId" to BandSensor.BatteryGauge.id),
                    emitResultToCallback = false,
                    timeoutMs = 10000L
                )
                if (subRes is CommandResult.Failure) {
                    Log.w(TAG, "Failed to subscribe to BatteryGauge: ${subRes.error}")
                    return null
                }
                subscribed = true

                // 2. When Push socket is active, BatteryGauge arrives over Push without Port 4 polling.
                if (pushLatch != null) {
                    try {
                        pushLatch.await(1500, TimeUnit.MILLISECONDS)
                    } catch (_: InterruptedException) {
                        Thread.currentThread().interrupt()
                    }
                    val pushed = pendingBatteryInfo
                    if (pushed != null) {
                        battery = pushed
                        receivedViaPush = true
                    }
                }

                // Fallback: Poll Port 4 FIFO only if Push did not deliver the sample
                if (battery == null) {
                    var len = 0
                    for (attempt in 1..3) {
                        try {
                            Thread.sleep(150)
                        } catch (_: InterruptedException) {
                            break
                        }
                        val lenRes = executeRfcommCommandSync(
                            BandCommands.RemoteSubscriptionGetDataLength.name,
                            BandCommands.RemoteSubscriptionGetDataLength,
                            emitResultToCallback = false,
                            timeoutMs = 5000L
                        )
                        len = (lenRes as? CommandResult.Success)?.value as? Int ?: 0
                        if (len > 0) break
                    }

                    if (len in 1..4096) {
                        val dataRes = executeRfcommCommandSync(
                            BandCommands.RemoteSubscriptionGetData.name,
                            BandCommands.RemoteSubscriptionGetData,
                            args = mapOf(
                                "dataLength" to len,
                                "expectedResponseLength" to len
                            ),
                            emitResultToCallback = false,
                            timeoutMs = 10000L
                        )
                        val rawData = (dataRes as? CommandResult.Success)?.value as? ByteArray
                        if (rawData != null) {
                            val samples = SensorReadingParser.parseStreamSamples(rawData)
                            for ((sensor, reading) in samples) {
                                if (reading is BatteryInfo) {
                                    battery = reading
                                } else {
                                    handleSensorReading(sensor, reading)
                                }
                            }
                        }
                    }
                }
            } finally {
                pendingBatteryLatch = null
                // 3. Unsubscribe to avoid filling the buffer when streaming is not active
                if (subscribed && !activeSensorSubscriptions.contains(BandSensor.BatteryGauge)) {
                    // Brief settling pause to allow Band MCU to clear GetData transaction
                    try { Thread.sleep(150) } catch (_: Exception) {}
                    executeRfcommCommandSync(
                        BandCommands.RemoteSubscriptionUnsubscribe.name,
                        BandCommands.RemoteSubscriptionUnsubscribe,
                        args = mapOf("sensorId" to BandSensor.BatteryGauge.id),
                        emitResultToCallback = false,
                        timeoutMs = 2500L
                    )
                }
            }

            if (battery != null && !receivedViaPush) {
                latestBatteryPercent = battery.percent
                Log.i(TAG, "Battery level successfully read from Band: ${battery.percent}%")
                mainHandler.post { callback.onBatteryInfo(battery) }
            }
            return battery
        }
    }

    fun fetchBatteryLevel(onResult: ((BatteryInfo?) -> Unit)? = null) {
        commandExecutor.execute {
            val batt = runCatching { fetchBatteryLevelSync() }.getOrNull()
            onResult?.let { mainHandler.post { it(batt) } }
        }
    }

    /**
     * Low-power one-shot pedometer check-in: subscribes briefly, captures one sample off Push
     * (falling back to Port 4 FIFO if Push is unavailable), and immediately unsubscribes so the
     * Band returns to low-power Bluetooth Sniff mode.
     */
    fun fetchStepsOnceSync(): StepReading? {
        synchronized(rfcommLock) {
            if (!isRfcommConnected || connectionState != BandConnectionState.READY || isStripSyncActive) return null
            val pedometer = resolveSensor(BandSensor.Pedometer)
            if (pedometer in activeSensorSubscriptions) return null

            var subscribed = false
            var reading: StepReading? = null
            val pushActive = pushSocket?.isConnected == true
            val pushLatch = if (pushActive) CountDownLatch(1) else null
            if (pushLatch != null) {
                pendingStepInfo = null
                pendingStepLatch = pushLatch
            }
            try {
                val subRes = executeRfcommCommandSync(
                    BandCommands.RemoteSubscriptionSubscribe.name,
                    BandCommands.RemoteSubscriptionSubscribe,
                    args = mapOf("sensorId" to pedometer.id, "subscribe" to true, "period" to SamplePeriod.Default.ms),
                    emitResultToCallback = false,
                    timeoutMs = 10000L
                )
                if (subRes is CommandResult.Failure) return null
                subscribed = true

                if (pushLatch != null) {
                    try {
                        pushLatch.await(1500, TimeUnit.MILLISECONDS)
                    } catch (_: InterruptedException) {
                        Thread.currentThread().interrupt()
                    }
                    reading = pendingStepInfo
                }

                if (reading == null) {
                    var len = 0
                    for (attempt in 1..3) {
                        try { Thread.sleep(150) } catch (_: InterruptedException) { break }
                        val lenRes = executeRfcommCommandSync(
                            BandCommands.RemoteSubscriptionGetDataLength.name,
                            BandCommands.RemoteSubscriptionGetDataLength,
                            emitResultToCallback = false,
                            timeoutMs = 5000L
                        )
                        len = (lenRes as? CommandResult.Success)?.value as? Int ?: 0
                        if (len > 0) break
                    }
                    if (len in 1..4096) {
                        val dataRes = executeRfcommCommandSync(
                            BandCommands.RemoteSubscriptionGetData.name,
                            BandCommands.RemoteSubscriptionGetData,
                            args = mapOf("dataLength" to len, "expectedResponseLength" to len),
                            emitResultToCallback = false,
                            timeoutMs = 10000L
                        )
                        val rawData = (dataRes as? CommandResult.Success)?.value as? ByteArray
                        if (rawData != null) {
                            for ((sensor, sample) in SensorReadingParser.parseStreamSamples(rawData)) {
                                if (sample is StepReading) reading = sample
                                handleSensorReading(sensor, sample)
                            }
                        }
                    }
                }
            } finally {
                pendingStepLatch = null
                if (subscribed && pedometer !in activeSensorSubscriptions) {
                    try { Thread.sleep(150) } catch (_: Exception) {}
                    executeRfcommCommandSync(
                        BandCommands.RemoteSubscriptionUnsubscribe.name,
                        BandCommands.RemoteSubscriptionUnsubscribe,
                        args = mapOf("sensorId" to pedometer.id),
                        emitResultToCallback = false,
                        timeoutMs = 2500L
                    )
                }
            }
            return reading
        }
    }

    fun fetchStepsOnce(onResult: ((StepReading?) -> Unit)? = null) {
        commandExecutor.execute {
            val steps = runCatching { fetchStepsOnceSync() }.getOrNull()
            onResult?.let { mainHandler.post { it(steps) } }
        }
    }

    /**
     * Low-power one-shot wrist contact check: subscribes briefly to DeviceContact (which uses
     * the capacitive skin sensor without powering the green optical PPG LED), captures one sample,
     * and immediately unsubscribes so periodic HR check-ins skip when off-wrist or charging.
     */
    fun fetchDeviceContactOnceSync(): DeviceContactReading? {
        synchronized(rfcommLock) {
            if (!isRfcommConnected || connectionState != BandConnectionState.READY || isStripSyncActive) return null
            val contactSensor = resolveSensor(BandSensor.DeviceContact)
            val alreadyActive = contactSensor in activeSensorSubscriptions

            var subscribed = false
            var reading: DeviceContactReading? = null
            val pushActive = pushSocket?.isConnected == true
            val pushLatch = if (pushActive) CountDownLatch(1) else null
            if (pushLatch != null) {
                pendingContactInfo = null
                pendingContactLatch = pushLatch
            }
            try {
                if (!alreadyActive) {
                    val subRes = executeRfcommCommandSync(
                        BandCommands.RemoteSubscriptionSubscribe.name,
                        BandCommands.RemoteSubscriptionSubscribe,
                        args = mapOf("sensorId" to contactSensor.id, "subscribe" to true, "period" to SamplePeriod.Default.ms),
                        emitResultToCallback = false,
                        timeoutMs = 10000L
                    )
                    if (subRes is CommandResult.Failure) return null
                    subscribed = true
                }

                if (pushLatch != null) {
                    try {
                        pushLatch.await(1500, TimeUnit.MILLISECONDS)
                    } catch (_: InterruptedException) {
                        Thread.currentThread().interrupt()
                    }
                    reading = pendingContactInfo
                }

                if (reading == null) {
                    var len = 0
                    for (attempt in 1..3) {
                        try { Thread.sleep(150) } catch (_: InterruptedException) { break }
                        val lenRes = executeRfcommCommandSync(
                            BandCommands.RemoteSubscriptionGetDataLength.name,
                            BandCommands.RemoteSubscriptionGetDataLength,
                            emitResultToCallback = false,
                            timeoutMs = 5000L
                        )
                        len = (lenRes as? CommandResult.Success)?.value as? Int ?: 0
                        if (len > 0) break
                    }
                    if (len in 1..4096) {
                        val dataRes = executeRfcommCommandSync(
                            BandCommands.RemoteSubscriptionGetData.name,
                            BandCommands.RemoteSubscriptionGetData,
                            args = mapOf("dataLength" to len, "expectedResponseLength" to len),
                            emitResultToCallback = false,
                            timeoutMs = 10000L
                        )
                        val rawData = (dataRes as? CommandResult.Success)?.value as? ByteArray
                        if (rawData != null) {
                            for ((sensor, sample) in SensorReadingParser.parseStreamSamples(rawData)) {
                                if (sample is DeviceContactReading) reading = sample
                                handleSensorReading(sensor, sample)
                            }
                        }
                    }
                }
            } finally {
                pendingContactLatch = null
                if (subscribed && contactSensor !in activeSensorSubscriptions) {
                    try { Thread.sleep(150) } catch (_: Exception) {}
                    executeRfcommCommandSync(
                        BandCommands.RemoteSubscriptionUnsubscribe.name,
                        BandCommands.RemoteSubscriptionUnsubscribe,
                        args = mapOf("sensorId" to contactSensor.id),
                        emitResultToCallback = false,
                        timeoutMs = 2500L
                    )
                }
            }
            return reading
        }
    }

    fun fetchDeviceContactOnce(onResult: ((DeviceContactReading?) -> Unit)? = null) {
        commandExecutor.execute {
            val contact = runCatching { fetchDeviceContactOnceSync() }.getOrNull()
            onResult?.let { mainHandler.post { it(contact) } }
        }
    }

    /** Run every count/metadata/data transaction as one queued operation so other RFCOMM
     * commands cannot slip between logger ranges during an import. */
    fun importLoggerHistory(
        importer: SleepLogImporter,
        deviceId: String,
        acknowledgeBandChunks: Boolean = false,
        onComplete: (Result<SleepLogImportResult>) -> Unit
    ) {
        commandExecutor.execute {
            val result = runCatching { importer.importAvailable(deviceId, acknowledgeBandChunks) }
            mainHandler.post { onComplete(result) }
        }
    }

    /**
     * Resolves tile capacities exactly as Microsoft.Band.BandClient.CachedThings does.
     * The allocated capacity is the response buffer size for GetNoImages/GetDefaultsNoImages.
     */
    private fun ensureTileCapacitiesSync(): Pair<Int, Int> {
        val currentAddr = connectedDevice?.address
        if (cachedMaxTileCount > 0 && cachedMaxAllocatedTiles > 0 && (cachedCapacityDeviceAddress == currentAddr || currentAddr == null)) {
            return cachedMaxTileCount to cachedMaxAllocatedTiles
        }

        // Fast-path matching Microsoft Health app (DeviceServiceProvider.getAllocatedStrappCount):
        // Band 2 (Envoy, PCB ID >= 20) has fixed firmware capacities:
        // 13 active, 20 allocated. Band 1 (Cargo) has 13 active, 15 allocated.
        val pcbId = hwVersion.substringAfter("PCB ", "").toIntOrNull() ?: 0
        val isV2 = bandClass == BandClass.ENVOY || pcbId >= 20
        if (isV2) {
            cachedMaxTileCount = 13
            cachedMaxAllocatedTiles = 20
            if (cachedApiVersion <= 0L) cachedApiVersion = 32L
            cachedCapacityDeviceAddress = currentAddr
            return 13 to 20
        } else if (bandClass == BandClass.CARGO) {
            cachedMaxTileCount = 13
            cachedMaxAllocatedTiles = BandTileInstaller.MAX_ALLOCATED_TILES_BAND1
            if (cachedApiVersion <= 0L) cachedApiVersion = 20L
            cachedCapacityDeviceAddress = currentAddr
            return 13 to BandTileInstaller.MAX_ALLOCATED_TILES_BAND1
        }

        // Never substitute guessed capacities after a transport timeout. A failed command can
        // leave the request/response stream unsynchronized; issuing another command at that point
        // is exactly how one timeout turns into several and can leave the UI stuck in "syncing".
        fun requiredInt(commandName: String, result: CommandResult): Int {
            if (result is CommandResult.Failure) {
                throw java.io.IOException(
                    "$commandName failed (${result.error}); aborting tile operation without sending another command"
                )
            }
            val value = (result as? CommandResult.Success)?.value as? Number
                ?: throw java.io.IOException("$commandName returned no numeric value; aborting tile operation")
            return value.toInt()
        }

        var apiVersion = cachedApiVersion
        if (apiVersion <= 0L) {
            val apiRes = executeRfcommCommandSync(
                "CoreModule_GetApiVersion",
                BandCommands.CoreModuleGetApiVersion,
                emitResultToCallback = false,
                timeoutMs = 15000L
            )
            if (apiRes is CommandResult.Failure) {
                throw java.io.IOException(
                    "CoreModule_GetApiVersion failed (${apiRes.error}); aborting tile operation"
                )
            }
            apiVersion = ((apiRes as? CommandResult.Success)?.value as? Number)?.toLong()
                ?.takeIf { it > 0L }
                ?: throw java.io.IOException("CoreModule_GetApiVersion returned an invalid version; aborting tile operation")
            cachedApiVersion = apiVersion
        }
        Log.i(TAG, "Tile capacity query: API version=$apiVersion")

        var maxActive = cachedMaxTileCount
        if (maxActive <= 0) {
            try { Thread.sleep(100) } catch (_: Exception) {}
            val activeRes = executeRfcommCommandSync(
                "InstalledAppList_GetMaxTileCount",
                BandCommands.InstalledAppListGetMaxTileCount,
                emitResultToCallback = false,
                timeoutMs = 15000L
            )
            maxActive = requiredInt("InstalledAppList_GetMaxTileCount", activeRes)
            if (maxActive !in 1..30) {
                throw java.io.IOException("Band returned invalid active tile capacity $maxActive; aborting tile operation")
            }
            cachedMaxTileCount = maxActive
        }
        Log.i(TAG, "Tile capacity query: max active=$maxActive")

        var maxAllocated = cachedMaxAllocatedTiles
        if (maxAllocated <= 0) {
            maxAllocated = if (apiVersion >= 32L) {
                try { Thread.sleep(100) } catch (_: Exception) {}
                fun readAllocatedCapacity() = executeRfcommCommandSync(
                    "InstalledAppList_GetMaxTileAllocatedCount",
                    BandCommands.InstalledAppListGetMaxTileAllocatedCount,
                    emitResultToCallback = false,
                    timeoutMs = 15000L
                )
                var allocRes = readAllocatedCapacity()
                if (allocRes is CommandResult.Failure && !isRfcommConnected) {
                    Log.w(TAG, "Allocated tile capacity read failed after disconnect; reconnecting for one safe retry")
                    if (ensureRfcommConnectedSync()) {
                        allocRes = readAllocatedCapacity()
                    }
                }
                requiredInt("InstalledAppList_GetMaxTileAllocatedCount", allocRes).also {
                    if (it !in 1..30) {
                        throw java.io.IOException("Band returned invalid allocated tile capacity $it; aborting tile operation")
                    }
                }
            } else {
                BandTileInstaller.MAX_ALLOCATED_TILES_BAND1
            }
            cachedMaxAllocatedTiles = maxAllocated
        }
        cachedCapacityDeviceAddress = connectedDevice?.address
        Log.i(TAG, "Tile capacity query: max allocated=$maxAllocated")
        return maxActive to maxAllocated
    }

    /**
     * Runs an idempotent tile read, retrying across a reconnect on transient firmware stalls.
     *
     * `InstalledAppList_GetNoImages` sporadically gets no reply at all, most often for the full
     * 1764-byte read shortly after the RFCOMM channel is established, while the small 4-byte
     * capacity reads immediately before it succeed. A timeout tears the session down, so a retry
     * has to re-establish first. These are pure reads with no device-side effect, so retrying is
     * always safe.
     */
    private fun withTileReadRetry(label: String, block: () -> ByteArray?): ByteArray? {
        var lastError: String? = null
        for (attempt in 0..TILE_READ_RETRIES) {
            if (attempt > 0) {
                Log.i(TAG, "Retrying $label (attempt ${attempt + 1} of ${TILE_READ_RETRIES + 1})...")
                if (!ensureRfcommConnectedSync()) {
                    Log.w(TAG, "$label retry aborted: reconnect failed (${lastRfcommError?.message})")
                    return null
                }
            }
            try {
                val result = block()
                if (result != null) return result
                lastError = "firmware returned no data"
            } catch (e: Exception) {
                lastError = e.message
                Log.w(TAG, "$label attempt ${attempt + 1} failed: ${e.message}")
            }
        }
        Log.w(TAG, "$label failed after ${TILE_READ_RETRIES + 1} attempts: $lastError")
        return null
    }

    private fun getInstalledTilesRawSync(withIcons: Boolean): ByteArray? = withTileReadRetry(
        if (withIcons) "InstalledAppList_Get" else "InstalledAppList_GetNoImages"
    ) { readInstalledTilesOnce(withIcons) }

    /**
     * Single attempt at reading raw installed tile descriptors (InstalledAppList_GetNoImages).
     * Uses the firmware-reported allocated capacity for this hardware/API version.
     * Returns null if the query fails.
     * MUST be called while holding rfcommLock.
     */
    private fun readInstalledTilesOnce(withIcons: Boolean): ByteArray? {
        val (_, maxAllocated) = ensureTileCapacitiesSync()
        require(maxAllocated > 0) { "Band returned invalid allocated tile capacity: $maxAllocated" }
        // Brief settling delay so Band MCU finishes turnaround after capacity queries and SPI flash access
        try { Thread.sleep(400) } catch (_: Exception) {}
        
        val rawBytes = if (withIcons) {
            maxAllocated * 1024 + 4 + maxAllocated * BandTileInstaller.TILE_DATA_SIZE
        } else {
            4 + maxAllocated * BandTileInstaller.TILE_DATA_SIZE
        }
        
        val code = if (withIcons) 0 else 18
        val name = if (withIcons) "InstalledAppList_Get" else "InstalledAppList_GetNoImages"
        
        Log.d(TAG, "Querying $name with allocatedCapacity=$maxAllocated ($rawBytes bytes)")
        val res = executeRfcommPacketSync(
            name = name,
            packet = CommandPacket(
                facility = Facility.ModuleInstalledAppList,
                code = code,
                transferless = true,
                dataLength = rawBytes,
                arguments = ByteArray(0)
            ),
            dataStageBytes = ByteArray(0),
            expectedResponseLength = rawBytes,
            responseParser = { it },
            emitResultToCallback = false,
            timeoutMs = if (withIcons) 60000L else 30000L
        )
        if (res is CommandResult.Success && res.value is ByteArray) {
            Log.i(TAG, "$name succeeded with cap=$maxAllocated ($rawBytes bytes)")
            return res.value
        } else {
            Log.w(TAG, "$name failed with cap=$maxAllocated: ${(res as? CommandResult.Failure)?.error}")
        }
        return null
    }

    private fun getDefaultTilesNoImagesRawSync(): ByteArray? {
        val (_, maxAllocated) = ensureTileCapacitiesSync()
        require(maxAllocated > 0) { "Band returned invalid allocated tile capacity: $maxAllocated" }
        try { Thread.sleep(150) } catch (_: Exception) {}
        val rawBytes = 4 + maxAllocated * BandTileInstaller.TILE_DATA_SIZE
        val res = executeRfcommPacketSync(
            name = "InstalledAppList_GetDefaultsNoImages",
            packet = CommandPacket(
                facility = Facility.ModuleInstalledAppList,
                code = 19,
                transferless = true,
                dataLength = rawBytes,
                arguments = ByteArray(0)
            ),
            dataStageBytes = ByteArray(0),
            expectedResponseLength = rawBytes,
            responseParser = { it },
            emitResultToCallback = false,
            timeoutMs = 30000L
        )
        if (res is CommandResult.Success && res.value is ByteArray) {
            val parsed = BandTileInstaller.parseInstalledTiles(res.value)
                .mapNotNull { BandTileInstaller.parseTileDescriptor(it)?.tileId }
                .toSet()
            if (parsed.isNotEmpty()) {
                cachedDefaultTileIds = parsed
            }
            return res.value
        }
        return null
    }

    /**
     * Queries the Band for all currently installed tiles without locking UI strip sync.
     */
    fun getInstalledTiles(
        withIcons: Boolean = false,
        onResult: (List<BandTileInstaller.ParsedTileInfo>, Boolean) -> Unit
    ) {
        commandExecutor.execute {
            try {
                if (!isReadyForTileOperations()) {
                    Log.w(TAG, "getInstalledTiles: Band transport is not READY (state=$connectionState)")
                    mainHandler.post { onResult(emptyList(), false) }
                    return@execute
                }

                isStripSyncActive = true
                try {
                    val parsed = synchronized(rfcommLock) {
                        val successfulPayload = getInstalledTilesRawSync(withIcons) ?: return@synchronized null
                        
                        if (withIcons) {
                            val (_, maxAllocated) = ensureTileCapacitiesSync()
                            val rawTilesWithIcons = BandTileInstaller.parseInstalledTilesWithIcons(successfulPayload, maxAllocated)
                            rawTilesWithIcons.mapNotNull { BandTileInstaller.parseTileDescriptor(it.first, it.second) }
                        } else {
                            val rawTiles = BandTileInstaller.parseInstalledTiles(successfulPayload)
                            rawTiles.mapNotNull { BandTileInstaller.parseTileDescriptor(it) }
                        }
                    }
                    if (parsed != null) {
                        Log.i(TAG, "InstalledAppList_Get${if(withIcons) "" else "NoImages"} parsed ${parsed.size} tiles: ${parsed.map { it.name }}")
                        mainHandler.post { onResult(parsed, true) }
                    } else {
                        Log.w(TAG, "InstalledAppList_Get${if(withIcons) "" else "NoImages"} failed")
                        mainHandler.post { onResult(emptyList(), false) }
                    }
                } finally {
                    isStripSyncActive = false
                }
            } catch (e: Exception) {
                isStripSyncActive = false
                Log.e(TAG, "getInstalledTiles failed: ${e.message}", e)
                mainHandler.post { onResult(emptyList(), false) }
            }
        }
    }

    /**
     * Reads the Band firmware's stock/default tile descriptors. These are needed when a
     * built-in tile has never been active in the app database and is later enabled.
     */
    fun getDefaultTilesNoImages(
        onResult: (List<BandTileInstaller.ParsedTileInfo>, Boolean) -> Unit
    ) {
        commandExecutor.execute {
            try {
                if (!isReadyForTileOperations()) {
                    Log.w(TAG, "getDefaultTilesNoImages: Band transport is not READY (state=$connectionState)")
                    mainHandler.post { onResult(emptyList(), false) }
                    return@execute
                }
                synchronized(rfcommLock) {
                    val raw = getDefaultTilesNoImagesRawSync()
                    if (raw == null) {
                        mainHandler.post { onResult(emptyList(), false) }
                    } else {
                        val parsed = BandTileInstaller.parseInstalledTiles(raw).mapNotNull { BandTileInstaller.parseTileDescriptor(it) }
                        cachedDefaultTileIds = parsed.map { it.tileId }.toSet()
                        Log.i(
                            TAG,
                            "InstalledAppList_GetDefaultsNoImages parsed ${parsed.size} descriptors: " +
                                    parsed.joinToString { "${it.name} (${it.tileId})" }
                        )
                        mainHandler.post { onResult(parsed, true) }
                    }
                }
            } catch (e: Exception) {
                Log.e(TAG, "getDefaultTilesNoImages failed: ${e.message}", e)
                mainHandler.post { onResult(emptyList(), false) }
            }
        }
    }


    private fun setDynamicAppIconIndicesSync(
        tileId: UUID,
        descriptors: List<ByteArray>,
        trimmedIconCount: Int
    ): CommandResult {
        val pcbId = hwVersion.substringAfter("PCB ", "").toIntOrNull()
        val settingsMask = descriptors.asSequence()
            .mapNotNull(BandTileInstaller::parseTileDescriptor)
            .firstOrNull { it.tileId == tileId }
            ?.settingsMask ?: 0
        val iconIndexes = BandTileInstaller.dynamicAppIconIndexes(
            trimmedIconCount,
            settingsMask = settingsMask,
            supportsNotificationIndex = pcbId != null && pcbId >= 20
        )
        for ((code, iconIndex) in iconIndexes) {
            val indexRes = executeRfcommPacketSync(
                name = "DynamicApp_SetIconIndex_$code",
                packet = CommandPacket(
                    facility = Facility.ModuleFireballAppsManagement,
                    code = code,
                    transferless = false,
                    dataLength = 20,
                    arguments = ByteArray(0)
                ),
                dataStageBytes = tileId.uuidToBytes() + int32le(iconIndex),
                expectedResponseLength = 0,
                responseParser = { true },
                emitResultToCallback = false,
                timeoutMs = 15000L
            )
            if (indexRes is CommandResult.Failure) {
                val optionalIndexRejected = code != BandTileInstaller.CODE_DYNAMIC_APP_SET_TILE_INDEX &&
                        indexRes.error.contains("0xA0D30008", ignoreCase = true)
                if (optionalIndexRejected) {
                    Log.w(
                        TAG,
                        "Band rejected optional icon index code=$code for $tileId " +
                                "(InvalidTileIconIndex); continuing with the main tile icon"
                    )
                    continue
                }
                return indexRes
            }
        }
        return CommandResult.Success(true)
    }

    /**
     * Updates and commits the entire start strip layout to the Band.
     * Takes the ordered list of 88-byte TileData byte arrays for the active tiles.
     */
    fun syncStartStrip(
        descriptors: List<ByteArray>,
        addedStrapps: List<Pair<UUID, List<ByteArray>>> = emptyList(),
        removedStrapps: List<UUID> = emptyList(),
        onResult: ((CommandResult) -> Unit)? = null
    ) {
        if (!isReadyForTileOperations()) {
            val failure = CommandResult.Failure("Band transport is not READY for tile operations (state=$connectionState)")
            mainHandler.post {
                callback.onCommandResult("SyncStartStrip", failure)
                onResult?.invoke(failure)
            }
            return
        }

        // Set strip sync active immediately so background sensor polling pauses right away
        isStripSyncActive = true

        commandExecutor.execute {
            try {
                Log.i(TAG, "Syncing start strip layout with ${descriptors.size} tiles (Adding: ${addedStrapps.size}, Removing: ${removedStrapps.size})...")

                if (!ensureRfcommConnectedSync()) {
                    val failure = CommandResult.Failure("RFCOMM not connected (state=$connectionState)")
                    mainHandler.post {
                        callback.onCommandResult("SyncStartStrip", failure)
                        onResult?.invoke(failure)
                    }
                    return@execute
                }

                // Barrier: the sensor polling fallback holds rfcommLock for the whole of each
                // GetDataLength/GetData exchange, so briefly acquiring it guarantees no poll is
                // mid-transaction when the strip sync starts issuing commands. isStripSyncActive
                // is @Volatile and already true, so once this returns no new poll can start.
                // A fixed sleep would only make this race less likely, not impossible.
                synchronized(rfcommLock) { }

                var syncEndRes: CommandResult = CommandResult.Failure("StartStripSyncEnd not executed")
                var syncEndOutcomeUnknown = false

                var allStrappsInStrip: List<UUID> = emptyList()

                val (maxActive, _) = ensureTileCapacitiesSync()
                if (descriptors.size > maxActive) {
                    val failure = CommandResult.Failure(
                        "Requested strip has ${descriptors.size} tiles, but firmware capacity is $maxActive."
                    )
                    mainHandler.post {
                        callback.onCommandResult("SyncStartStrip", failure)
                        onResult?.invoke(failure)
                    }
                    return@execute
                }

                val tileIds = descriptors.mapIndexed { index, descriptor ->
                    require(descriptor.size == BandTileInstaller.TILE_DATA_SIZE) {
                        "Tile descriptor $index must be ${BandTileInstaller.TILE_DATA_SIZE} bytes"
                    }
                    descriptor.copyOfRange(0, 16).bytesToUuid()
                }
                if (tileIds.size != tileIds.toSet().size) {
                    val failure = CommandResult.Failure("Strip contains duplicate tile GUIDs")
                    mainHandler.post {
                        callback.onCommandResult("SyncStartStrip", failure)
                        onResult?.invoke(failure)
                    }
                    return@execute
                }

                // Read authoritative inventories before any mutation. Do not infer firmware
                // defaults from the UI catalog or continue with stale caller hints on failure.
                val onDeviceRaw = getInstalledTilesRawSync(withIcons = false)
                    ?: throw IllegalStateException("Cannot sync strip: installed tile inventory could not be read")
                val onDeviceIds = BandTileInstaller.parseInstalledTiles(onDeviceRaw)
                    .mapNotNull { BandTileInstaller.parseTileDescriptor(it)?.tileId }
                val defaultsRaw = withTileReadRetry("InstalledAppList_GetDefaultsNoImages") { getDefaultTilesNoImagesRawSync() }
                    ?: throw IllegalStateException("Cannot sync strip: default tile inventory could not be read")
                val defaultTileIds = BandTileInstaller.parseInstalledTiles(defaultsRaw)
                    .mapNotNull { BandTileInstaller.parseTileDescriptor(it)?.tileId }.toSet()
                val plan = BandStartStripPlan.create(onDeviceIds, tileIds, defaultTileIds)
                val strappsToUnregister = plan.removeIds
                val missingIcons = plan.registerCustomIds.filter { id ->
                    addedStrapps.none { it.first == id && it.second.isNotEmpty() }
                }
                require(missingIcons.isEmpty()) { "No icons available for newly-added tiles: $missingIcons" }
                Log.i(TAG, "Strip reconciliation: remove=${plan.removeIds}, " +
                        "registerDefault=${plan.registerDefaultIds}, registerCustom=${plan.registerCustomIds}")

                allStrappsInStrip = tileIds.filter { it !in defaultTileIds }

                // Pacing settling delay before entering sync mode so Band MCU is completely idle
                try { Thread.sleep(200) } catch (_: Exception) {}

                // 1. Enter Strip Sync mode; reconnect and retry once if the RFCOMM session stalled.
                var startRes: CommandResult = CommandResult.Failure("StartStripSyncStart not executed")
                for (attempt in 1..2) {
                    if (attempt > 1) {
                        Log.w(TAG, "Retrying InstalledAppList_StartStripSyncStart (attempt $attempt of 2) after reconnecting...")
                        if (!ensureRfcommConnectedSync()) {
                            startRes = CommandResult.Failure("RFCOMM reconnect failed before StartStripSyncStart retry")
                            break
                        }
                        try { Thread.sleep(200) } catch (_: Exception) {}
                    }
                    startRes = executeRfcommPacketSync(
                        name = "InstalledAppList_StartStripSyncStart",
                        packet = CommandPacket(
                            facility = Facility.ModuleInstalledAppList,
                            code = 2,
                            transferless = false,
                            dataLength = 0,
                            arguments = ByteArray(0)
                        ),
                        dataStageBytes = ByteArray(0),
                        expectedResponseLength = 0,
                        responseParser = { true },
                        emitResultToCallback = true,
                        timeoutMs = 15000L
                    )
                    if (startRes is CommandResult.Success) break
                    val err = (startRes as? CommandResult.Failure)?.error.orEmpty()
                    val isTransportFailure = err.startsWith("Timeout:", ignoreCase = true) ||
                            err.startsWith("IO error:", ignoreCase = true) ||
                            err.contains("RFCOMM", ignoreCase = true)
                    if (!isTransportFailure) break
                }
                if (startRes is CommandResult.Failure) {
                    mainHandler.post {
                        callback.onCommandResult("SyncStartStrip", startRes)
                        onResult?.invoke(startRes)
                    }
                    return@execute
                }

                try {
                    // Pacing delay after StartStripSyncStart
                    Thread.sleep(500)

                    for (removedId in strappsToUnregister) {
                        val removeRes = executeRfcommPacketSync(
                            name = "DynamicApp_RemoveApp",
                            packet = CommandPacket(
                                facility = Facility.ModuleFireballAppsManagement,
                                code = 1,
                                transferless = false,
                                dataLength = 16,
                                arguments = ByteArray(0)
                            ),
                            dataStageBytes = removedId.uuidToBytes(),
                            expectedResponseLength = 0,
                            responseParser = { true },
                            emitResultToCallback = false,
                            timeoutMs = 60000L
                        )
                        if (removeRes is CommandResult.Failure) {
                            throw IllegalStateException("Failed to unregister tile $removedId: ${removeRes.error}")
                        }
                        Log.i(TAG, "Unregistered tile $removedId from Band during sync")
                        mainHandler.post { callback.onCommandResult("DynamicApp_RemoveApp", removeRes) }
                        Thread.sleep(200)
                    }

                    // Step 3: Register newly-added or stock tiles per Microsoft Health setStartStripHelperInsideSync

                    for (tileId in tileIds) {
                        if (tileId in plan.registerDefaultIds) {
                            // Firmware defaults (including stock tiles) use GUID + zero icons.
                            Log.i(TAG, "Registering stock/default Strapp $tileId on Band")
                            val defaultPayload = BandTileInstaller.buildRegisterDefaultAppPayload(tileId)
                            val regPacket = CommandPacket(
                                facility = Facility.ModuleFireballAppsManagement,
                                code = 0,
                                transferless = false,
                                dataLength = defaultPayload.size,
                                arguments = ByteArray(0)
                            )
                            val regRes = executeRfcommPacketSync(
                                name = "DynamicApp_RegisterDefaultApp",
                                packet = regPacket,
                                dataStageBytes = defaultPayload,
                                expectedResponseLength = 0,
                                responseParser = { true },
                                emitResultToCallback = false,
                                timeoutMs = 60000L
                            )
                            if (regRes is CommandResult.Failure) {
                                throw IllegalStateException("Failed to register default tile $tileId: ${regRes.error}")
                            }
                            Log.i(TAG, "Default tile $tileId registered")
                            Thread.sleep(150)
                        } else if (tileId in plan.updateCustomIds) {
                            // Custom Strapp already on device: update icons if provided
                            val added = addedStrapps.firstOrNull { it.first == tileId }
                            val iconRles = added?.second
                            if (!iconRles.isNullOrEmpty()) {
                                val trimmedIcons = iconRles.mapIndexed { iconIndex, bytes ->
                                    BandTileInstaller.extractIconRle(bytes)
                                        ?: throw IllegalArgumentException("Invalid icon RLE at index $iconIndex for Strapp $tileId")
                                }
                                Log.i(TAG, "Updating icons for existing custom Strapp $tileId (${trimmedIcons.size} icons)")
                                val iconPayload = BandTileInstaller.buildDynamicAppRegistrationPayload(tileId, trimmedIcons)
                                val iconPacket = CommandPacket(
                                    facility = Facility.ModuleFireballAppsManagement,
                                    code = 2, // CargoDynamicAppRegisterAppIcons
                                    transferless = false,
                                    dataLength = iconPayload.size,
                                    arguments = ByteArray(0)
                                )
                                val iconRes = executeRfcommPacketSync(
                                    name = "DynamicApp_RegisterAppIcons",
                                    packet = iconPacket,
                                    dataStageBytes = iconPayload,
                                    expectedResponseLength = 0,
                                    responseParser = { true },
                                    emitResultToCallback = false,
                                    timeoutMs = 30000L
                                )
                                if (iconRes is CommandResult.Failure) {
                                    throw IllegalStateException("Failed to update icons for $tileId: ${iconRes.error}")
                                }
                                val indexRes = setDynamicAppIconIndicesSync(tileId, descriptors, trimmedIcons.size)
                                if (indexRes is CommandResult.Failure) {
                                    throw IllegalStateException("Failed to set icon indices for $tileId: ${indexRes.error}")
                                }
                                Thread.sleep(150)
                            }
                        } else if (tileId !in plan.registerCustomIds) {
                            // Stock tile already present: no action needed
                            continue
                        } else {
                            // !isDefault && !alreadyOnDevice: Newly added custom Strapp
                            val added = addedStrapps.firstOrNull { it.first == tileId }
                            val iconRles = added?.second ?: emptyList()
                            if (iconRles.isEmpty()) {
                                val err = "No icons available for newly-added Strapp $tileId"
                                Log.e(TAG, err)
                                val failure = CommandResult.Failure(err)
                                mainHandler.post {
                                    callback.onCommandResult("DynamicApp_RegisterApp", failure)
                                    onResult?.invoke(failure)
                                }
                                return@execute
                            }
                            val trimmedIcons = iconRles.mapIndexed { iconIndex, bytes ->
                                BandTileInstaller.extractIconRle(bytes)
                                    ?: throw IllegalArgumentException("Invalid icon RLE at index $iconIndex for Strapp $tileId")
                            }
                            Log.i(TAG, "Registering newly-added custom Strapp $tileId (${trimmedIcons.size} icons)")
                            val registrationPayload = BandTileInstaller.buildDynamicAppRegistrationPayload(tileId, trimmedIcons)
                            val regPacket = CommandPacket(
                                facility = Facility.ModuleFireballAppsManagement,
                                code = 0,
                                transferless = false,
                                dataLength = registrationPayload.size,
                                arguments = ByteArray(0)
                            )
                            val regRes = executeRfcommPacketSync(
                                name = "DynamicApp_RegisterApp",
                                packet = regPacket,
                                dataStageBytes = registrationPayload,
                                expectedResponseLength = 0,
                                responseParser = { true },
                                emitResultToCallback = false,
                                timeoutMs = 60000L
                            )

                            if (regRes is CommandResult.Failure) {
                                throw IllegalStateException("Failed to register tile $tileId: ${regRes.error}")
                            }
                            Log.i(TAG, "Custom Strapp $tileId registered")

                            val indexRes = setDynamicAppIconIndicesSync(tileId, descriptors, trimmedIcons.size)
                            if (indexRes is CommandResult.Failure) {
                                val err = "Failed to set icon index for Strapp $tileId: ${indexRes.error}"
                                Log.e(TAG, err)
                                val failure = CommandResult.Failure(err)
                                mainHandler.post {
                                    callback.onCommandResult("DynamicApp_SetIconIndex", failure)
                                    onResult?.invoke(failure)
                                }
                                return@execute
                            }
                            Thread.sleep(150)
                        }
                    }

                    // 2. Send InstalledAppList_Set with 4-byte count in packet arguments per official SDK
                    // Dump the exact descriptor identities so a future firmware status can be
                    // tied to one GUID/owner instead of guessing from UI state.
                    descriptors.forEachIndexed { idx, descriptor ->
                        val parsed = BandTileInstaller.parseTileDescriptor(descriptor)
                        if (parsed == null) {
                            Log.e(TAG, "InstalledAppList_Set[$idx]: unable to parse 88-byte descriptor")
                        } else {
                            Log.i(
                                TAG,
                                "InstalledAppList_Set[$idx]: tile=${parsed.tileId} name=\"${parsed.name}\" " +
                                        "managedStock=${BandTileStripManager.isManagedStockTile(parsed.tileId)} " +
                                        "knownNative=${BandTileStripManager.isKnownNativeTile(parsed.tileId)} " +
                                        "owner=${parsed.ownerId} order=${parsed.order} settings=0x%04X".format(parsed.settingsMask)
                            )
                        }
                    }
                    val dataStage = BandTileInstaller.buildSetInstalledAppListDataStage(descriptors)
                    val setStripPacket = CommandPacket(
                        facility = Facility.ModuleInstalledAppList,
                        code = 1,
                        transferless = false,
                        dataLength = dataStage.size,
                        arguments = int32le(descriptors.size)
                    )
                    val setStripRes = executeRfcommPacketSync(
                        name = "InstalledAppList_Set",
                        packet = setStripPacket,
                        dataStageBytes = dataStage,
                        expectedResponseLength = 0,
                        responseParser = { true },
                        emitResultToCallback = true,
                        timeoutMs = 60000L
                    )
                    if (setStripRes is CommandResult.Failure) {
                        mainHandler.post {
                            callback.onCommandResult("SyncStartStrip", setStripRes)
                            onResult?.invoke(setStripRes)
                        }
                        return@execute
                    }

                    // Pacing delay after InstalledAppList_Set
                    Thread.sleep(500)
                } finally {
                    val sameSessionStillUsable = isRfcommConnected &&
                            (try { rfcommSocket?.isConnected == true && rfcommIn != null && rfcommOut != null } catch (_: Exception) { false })

                    if (sameSessionStillUsable) {
                        // Retry SyncEnd up to 3 times. A timeout invalidates the RFCOMM session,
                        // so reconnect before the next attempt instead of retrying on dead streams.
                        for (attempt in 1..3) {
                            val sessionUsableForAttempt = isRfcommConnected &&
                                    (try { rfcommSocket?.isConnected == true && rfcommIn != null && rfcommOut != null } catch (_: Exception) { false })
                            if (!sessionUsableForAttempt) {
                                Log.w(TAG, "RFCOMM session lost before SyncEnd attempt $attempt; reconnecting for cleanup")
                                if (!ensureRfcommConnectedSync()) {
                                    syncEndRes = CommandResult.Failure(
                                        "RFCOMM reconnect failed before SyncEnd attempt $attempt",
                                        outcomeUnknown = syncEndOutcomeUnknown
                                    )
                                    break
                                }
                            }
                            Log.i(TAG, "InstalledAppList_StartStripSyncEnd commit attempt $attempt of 3...")
                            syncEndRes = executeRfcommPacketSync(
                                name = "InstalledAppList_StartStripSyncEnd",
                                packet = CommandPacket(
                                    facility = Facility.ModuleInstalledAppList,
                                    code = 3,
                                    transferless = false,
                                    dataLength = 0,
                                    arguments = ByteArray(0)
                                ),
                                dataStageBytes = ByteArray(0),
                                expectedResponseLength = 0,
                                responseParser = { true },
                                emitResultToCallback = true,
                                timeoutMs = 60000L
                            )
                            if (syncEndRes is CommandResult.Success) {
                                Log.i(TAG, "InstalledAppList_StartStripSyncEnd committed successfully on attempt $attempt!")
                                break
                            }
                            syncEndOutcomeUnknown = syncEndOutcomeUnknown ||
                                    (syncEndRes as? CommandResult.Failure)?.outcomeUnknown == true
                            val failure = syncEndRes as? CommandResult.Failure
                            val err = failure?.error.orEmpty()
                            Log.w(
                                TAG,
                                "InstalledAppList_StartStripSyncEnd attempt $attempt failed or timed out: $err"
                            )
                            // If the Band firmware explicitly replied with a protocol status error (not a transport timeout or IO error),
                            // the sync transaction was aborted by firmware. Retrying will only send a no-op to an already-closed
                            // transaction and can produce a false success. Do not retry on explicit firmware status rejections.
                            val isTransportFailure = err.startsWith("Timeout:", ignoreCase = true) ||
                                    err.startsWith("IO error:", ignoreCase = true) ||
                                    err.contains("RFCOMM session invalidated", ignoreCase = true)
                            if (!isTransportFailure) {
                                Log.w(TAG, "Firmware rejected StartStripSyncEnd with status error ($err); aborting retry loop.")
                                break
                            }
                            if (attempt < 3 && isRfcommConnected) {
                                try { Thread.sleep(200) } catch (_: Exception) {}
                            }
                        }
                    } else {
                        // Session was invalidated mid-transaction. The Band firmware is still in
                        // sync mode (locked UI). Attempt to reconnect and send a cleanup SyncEnd
                        // so the Band does not stay stuck until its internal 60 s timeout expires.
                        Log.e(TAG, "RFCOMM session lost during strip sync; attempting reconnect + SyncEnd abort...")
                        syncEndRes = CommandResult.Failure("RFCOMM session lost during sync; SyncEnd not sent")
                        try {
                            if (ensureRfcommConnectedSync()) {
                                Log.i(TAG, "Reconnected after mid-sync failure; sending abort SyncEnd")
                                syncEndRes = executeRfcommPacketSync(
                                    name = "InstalledAppList_StartStripSyncEnd",
                                    packet = CommandPacket(
                                        facility = Facility.ModuleInstalledAppList,
                                        code = 3,
                                        transferless = false,
                                        dataLength = 0,
                                        arguments = ByteArray(0)
                                    ),
                                    dataStageBytes = ByteArray(0),
                                    expectedResponseLength = 0,
                                    responseParser = { true },
                                    emitResultToCallback = true,
                                    timeoutMs = 60000L
                                )
                                Log.i(TAG, "Abort SyncEnd result: $syncEndRes")
                            } else {
                                Log.e(TAG, "Reconnect for SyncEnd abort also failed; Band will self-recover after 60 s sync-mode timeout")
                            }
                        } catch (e: Exception) {
                            Log.e(TAG, "Exception during reconnect + SyncEnd abort: ${e.message}")
                        }
                    }
                }

                if (syncEndRes is CommandResult.Failure) {
                    val err = syncEndRes.error
                    val failure = CommandResult.Failure(
                        "Strip commit failed: $err",
                        outcomeUnknown = syncEndOutcomeUnknown || syncEndRes.outcomeUnknown
                    )
                    Log.w(TAG, failure.error)
                    mainHandler.post {
                        callback.onCommandResult("SyncStartStrip", failure)
                        onResult?.invoke(failure)
                    }
                    return@execute
                }

                // Yield 3 seconds for Band 2 MCU and SPI flash to commit and reload home carousel
                try {
                    Thread.sleep(3000)
                } catch (_: Exception) {
                }

                // Verify by reading the strip back from the Band before declaring success
                val verifyRaw = getInstalledTilesRawSync(withIcons = false)
                if (verifyRaw == null) {
                    val failure = CommandResult.Failure(
                        "Post-commit strip read-back failed: Band layout could not be confirmed",
                        outcomeUnknown = true
                    )
                    Log.w(TAG, failure.error)
                    mainHandler.post {
                        callback.onCommandResult("SetTileStripLayout", failure)
                        onResult?.invoke(failure)
                    }
                    return@execute
                }

                val parsed = BandTileInstaller.parseInstalledTiles(verifyRaw)
                    .mapNotNull { BandTileInstaller.parseTileDescriptor(it) }
                    .sortedBy { it.order }
                val actualIds = parsed.map { it.tileId }
                val expectedIds = descriptors
                    .mapNotNull { BandTileInstaller.parseTileDescriptor(it) }
                    .sortedBy { it.order }
                    .map { it.tileId }

                if (actualIds != expectedIds) {
                    val failure = CommandResult.Failure(
                        "Band strip read-back differs from requested layout: expected=$expectedIds actual=$actualIds",
                        outcomeUnknown = false
                    )
                    Log.w(TAG, failure.error)
                    mainHandler.post {
                        callback.onCommandResult("SetTileStripLayout", failure)
                        onResult?.invoke(failure)
                    }
                    return@execute
                }

                Log.i(TAG, "SetTileStripLayout: verified read-back of ${actualIds.size} tiles matching requested strip")

                // Outside Sync: Upload default page layout blobs ONLY after verification succeeds
                for (strappId in allStrappsInStrip) {
                    try {
                        val layouts = BandTileInstaller.getStockPageLayouts(strappId, bandClass)
                        layouts.forEachIndexed { layoutIndex, layoutBlob ->
                            if (layoutBlob.isNotEmpty()) {
                                Log.i(TAG, "Uploading default page layout #$layoutIndex for Strapp $strappId (${layoutBlob.size} bytes)...")
                                val layoutPacket = BandTileInstaller.buildSetPageLayoutPacket(strappId, layoutIndex, layoutBlob)
                                executeRfcommRawBytesSync(layoutPacket, "DynamicPageLayout_Set_${strappId}_$layoutIndex", timeoutMs = 30000L)
                            }
                        }
                        if (strappId == BuiltInTile.Weather.uuid) {
                            val weatherIcons = BandTileInstaller.loadWeatherConditionIconsRle()
                            if (weatherIcons.isNotEmpty()) {
                                val iconPkt = BandTileInstaller.buildRegisterAppPacket(strappId, weatherIcons)
                                executeRfcommRawBytesSync(iconPkt, "DynamicApp_RegisterWeatherIcons", timeoutMs = 20000L)
                            }
                        }
                    } catch (e: Exception) {
                        Log.w(TAG, "Non-fatal: Failed uploading page layout for $strappId: ${e.message}")
                    }
                }

                val success = CommandResult.Success(parsed)
                Log.i(TAG, "Strip layout committed and verified successfully (${parsed.size} tiles)!")
                mainHandler.post {
                    callback.onCommandResult("SetTileStripLayout", success)
                    onResult?.invoke(success)
                }
            } catch (e: Exception) {
                Log.e(TAG, "setTileStripLayout failed: ${e.message}", e)
                val failure = CommandResult.Failure("Failed to update strip layout: ${e.message}")
                mainHandler.post {
                    callback.onCommandResult("SetTileStripLayout", failure)
                    onResult?.invoke(failure)
                }
            } finally {
                isStripSyncActive = false
                if (!isRfcommConnected && connectedDevice != null) {
                    ensureRfcommConnectedSync()
                }
            }
        }
    }


    /**
     * Reads maximum active tiles allowed on strip from firmware (InstalledAppList_GetMaxTileCount),
     * and reports maximum allocated tile capacity (InstalledAppList_GetMaxTileAllocatedCount or Band 1 constant).
     * Represents failures explicitly via [CapacityResult.Failure]; never returns fake fallback numbers.
     */
    fun getTileStripCapacity(
        onResult: (CapacityResult) -> Unit
    ) {
        commandExecutor.execute {
            try {
                if (!isRfcommConnected || connectionState != BandConnectionState.READY) {
                    mainHandler.post {
                        onResult(CapacityResult.Failure("Band RFCOMM is not ready (state=$connectionState)"))
                    }
                    return@execute
                }
                val (maxActive, maxAlloc) = ensureTileCapacitiesSync()
                val capacities = TileCapacities(maxActive, maxAlloc)
                mainHandler.post { onResult(CapacityResult.Success(capacities)) }
            } catch (e: Exception) {
                Log.e(TAG, "getTileStripCapacity error: ${e.message}", e)
                mainHandler.post {
                    onResult(CapacityResult.Failure(e.message ?: "Failed to read tile capacity"))
                }
            }
        }
    }

    // ── BLE Scanning & Connection ─────────────────────────────────────────

    fun isBandDevice(name: String?, address: String = "", device: BluetoothDevice? = null): Boolean =
        isBand(name, address, device)

    fun isBandDevice(device: BluetoothDevice?): Boolean =
        isBand(device)

    private fun isBandDeviceName(name: String?): Boolean = isBand(name)

    fun getBondedBands(filterBandsOnly: Boolean = true): List<DiscoveredBand> {
        return try {
            adapter.bondedDevices?.mapNotNull { device ->
                val likelyBand = isBandDevice(device)
                if (filterBandsOnly && !likelyBand) return@mapNotNull null
                DiscoveredBand(
                    device = device,
                    name = device.name?.takeIf { it.isNotBlank() } ?: if (likelyBand) "Microsoft Band 2" else "Bluetooth Device",
                    address = device.address,
                    isBonded = true,
                    isLikelyBand = likelyBand
                )
            } ?: emptyList()
        } catch (e: SecurityException) {
            Log.w(TAG, "SecurityException reading bonded devices: ${e.message}")
            emptyList()
        }
    }

    fun connectTo(device: BluetoothDevice, forceRestart: Boolean = false): Boolean {
        return connectToDevice(device, forceRestart = forceRestart)
    }

    private var lastRfcommError: Exception? = null

    /** Detaches active RFCOMM, Push, and GATT handles under [rfcommLock] without blocking on close(). */
    private fun detachActiveTransportLocked(): DetachedTransport {
        stopSensorPolling()
        activeSensorSubscriptions.clear()
        val (pSock, pThrd) = synchronized(pushSocketLock) {
            val s = pushSocket
            val t = pushThread
            pushSocket = null
            pushThread = null
            pushConnectInProgress = false
            s to t
        }
        val detached = DetachedTransport(
            input = rfcommIn,
            output = rfcommOut,
            socket = rfcommSocket,
            pushSocket = pSock,
            pushThread = pThrd,
            gatt = gatt
        )
        rfcommIn = null
        rfcommOut = null
        rfcommSocket = null
        gatt = null
        commandChar = null
        pushChar = null
        isRfcommConnected = false
        isConnected = false
        return detached
    }

    private fun closeRfcommStreamsSync() {
        val detached = synchronized(rfcommLock) {
            val (pSock, pThrd) = synchronized(pushSocketLock) {
                val s = pushSocket
                val t = pushThread
                pushSocket = null
                pushThread = null
                pushConnectInProgress = false
                s to t
            }
            val d = DetachedTransport(
                input = rfcommIn,
                output = rfcommOut,
                socket = rfcommSocket,
                pushSocket = pSock,
                pushThread = pThrd,
                gatt = null
            )
            rfcommIn = null
            rfcommOut = null
            rfcommSocket = null
            isRfcommConnected = false
            isConnected = false
            d
        }
        detached.closeQuietly()
    }

    private fun establishRfcommSocketsSync(
        device: BluetoothDevice,
        attemptId: Long? = null,
        preDetached: DetachedTransport? = null
    ): Boolean {
        val oldTransport = synchronized(rfcommLock) {
            detachActiveTransportLocked()
        }

        // Close any previous Command/Push/GATT handles synchronously before dialing a new socket so
        // the Band MCU finishes releasing stale overnight RFCOMM channels instead of rejecting us.
        val hadPreviousTransport = (preDetached?.hasActiveTransport() == true) || oldTransport.hasActiveTransport()
        preDetached?.closeQuietly()
        oldTransport.closeQuietly()
        if (hadPreviousTransport) {
            try {
                Thread.sleep(TRANSPORT_CLOSE_SETTLE_MS)
            } catch (_: InterruptedException) {
                Thread.currentThread().interrupt()
                return false
            }
        }

        if (attemptId != null && connectionAttemptId != attemptId) {
            return false
        }

        try {
            if (adapter.isDiscovering) {
                adapter.cancelDiscovery()
            }
        } catch (_: SecurityException) {
        }

        // Try Classic Bluetooth RFCOMM Cargo endpoints with a bounded per-socket connect watchdog.
        // Do NOT hold rfcommLock across blocking socket.connect() so disconnect() can always preempt.
        val candidates = rfcommConnectCandidates()
        var connectedSocket: BluetoothSocket? = null
        lastRfcommError = null

        for ((index, candidate) in candidates.withIndex()) {
            if (attemptId != null && connectionAttemptId != attemptId) {
                Log.w(TAG, "RFCOMM connect attempt $attemptId superseded before ${candidate.uuid}; aborting")
                return false
            }
            val modeLabel = if (candidate.secure) "secure" else "insecure"
            Log.i(TAG, "Attempting RFCOMM ($modeLabel) connection with UUID: ${candidate.uuid}")
            var socket: BluetoothSocket? = null
            try {
                try {
                    if (adapter.isDiscovering) {
                        adapter.cancelDiscovery()
                    }
                } catch (_: SecurityException) {
                }
                socket = if (candidate.secure) {
                    device.createRfcommSocketToServiceRecord(candidate.uuid)
                } else {
                    device.createInsecureRfcommSocketToServiceRecord(candidate.uuid)
                }
                connectingSocket = socket
                if (attemptId != null && connectionAttemptId != attemptId) {
                    try { socket.close() } catch (_: Exception) {}
                    return false
                }
                SocketTransactionWatchdog(
                    socket,
                    RFCOMM_SOCKET_CONNECT_TIMEOUT_MS,
                    watchdogScheduler
                ).use { watchdog ->
                    try {
                        socket.connect()
                    } catch (e: Exception) {
                        if (watchdog.hasTimedOut()) {
                            throw SocketTimeoutException(
                                "RFCOMM connect timed out after ${RFCOMM_SOCKET_CONNECT_TIMEOUT_MS}ms (${candidate.uuid})"
                            )
                        }
                        throw e
                    }
                }
                Log.i(TAG, "RFCOMM socket connected successfully ($modeLabel, UUID=${candidate.uuid})")
                connectedSocket = socket
                break
            } catch (e: Exception) {
                lastRfcommError = e
                Log.w(TAG, "RFCOMM ($modeLabel, ${candidate.uuid}) failed: ${e.message}")
                try {
                    socket?.close()
                } catch (_: Exception) {
                }
                if (index < candidates.lastIndex && (attemptId == null || connectionAttemptId == attemptId)) {
                    try { Thread.sleep(200) } catch (_: InterruptedException) {
                        Thread.currentThread().interrupt()
                        return false
                    }
                }
            } finally {
                if (connectingSocket === socket) {
                    connectingSocket = null
                }
            }
        }

        if (connectedSocket != null) {
            return synchronized(rfcommLock) {
                if (attemptId != null && connectionAttemptId != attemptId) {
                    try { connectedSocket.close() } catch (_: Exception) {}
                    false
                } else {
                    rfcommSocket = connectedSocket
                    rfcommIn = connectedSocket.inputStream
                    rfcommOut = connectedSocket.outputStream
                    connectedDevice = device
                    Log.i(TAG, "RFCOMM socket transport connected; awaiting handshake")
                    true
                }
            }
        }
        return false
    }

    private fun performHandshakeAndCapabilityDiscoverySync(): Boolean {
        try {
            // 1. Fetch Firmware and Hardware info
            val verRes = executeRfcommCommandSync(
                "CoreModule_GetVersion",
                BandCommands.CoreModuleGetVersion,
                emitResultToCallback = false,
                timeoutMs = 10000L
            )
            if (verRes is CommandResult.Failure) {
                Log.e(TAG, "CoreModule_GetVersion failed during handshake: ${verRes.error}")
                return false
            }
            if (verRes is CommandResult.Success && verRes.value is List<*>) {
                @Suppress("UNCHECKED_CAST")
                val versions = verRes.value as List<ModuleVersion>
                val appVer = versions.firstOrNull { it.name.startsWith("App", ignoreCase = true) }
                    ?: versions.firstOrNull()
                if (appVer != null) {
                    fwVersion = "${appVer.major}.${appVer.minor}.${appVer.build}.${appVer.revision}"
                    hwVersion = "PCB ${appVer.pcbId}"
                    mfrName = "Microsoft"
                    bandClass = BandClass.fromPcbId(appVer.pcbId)
                    Log.i(TAG, "Hardware classified: $bandClass (PCB ID ${appVer.pcbId})")
                    maybeEmitDeviceInfo()
                }
            }

            // 2. Tile strip capacities are deliberately NOT queried here (deferred to first tile op).
            Log.i(TAG, "RFCOMM handshake succeeded (fw=$fwVersion hw=$hwVersion); tile capacities deferred to first tile operation")
            return true
        } catch (e: Exception) {
            Log.e(TAG, "RFCOMM handshake and capability discovery failed: ${e.message}", e)
            return false
        }
    }

    fun ensureRfcommConnectedSync(): Boolean {
        val (target, attemptId) = synchronized(rfcommLock) {
            if (isRfcommConnected && rfcommSocket?.isConnected == true && connectionState == BandConnectionState.READY) {
                return true
            }
            val now = SystemClock.elapsedRealtime()
            val attemptAgeMs = if (connectionAttemptStartMs > 0L) (now - connectionAttemptStartMs).coerceAtLeast(0L) else Long.MAX_VALUE
            if (connectionInProgress && attemptAgeMs < CONNECT_ATTEMPT_STALE_MS) {
                Log.i(TAG, "ensureRfcommConnectedSync skipped: connection attempt already in progress (${attemptAgeMs}ms old)")
                return false
            }
            val resolved = connectedDevice ?: try {
                adapter.bondedDevices?.firstOrNull { isBandDevice(it) }
            } catch (_: SecurityException) {
                null
            }
            if (resolved == null) {
                if (isConnected) {
                    isConnected = false
                    stopSensorPolling()
                    mainHandler.post { callback.onDisconnected() }
                }
                setConnectionState(BandConnectionState.DISCONNECTED)
                return false
            }
            connectionInProgress = true
            connectionAttemptStartMs = now
            connectedDevice = resolved
            setConnectionState(BandConnectionState.CONNECTING)
            resolved to ++connectionAttemptId
        }

        Log.i(TAG, "ensureRfcommConnectedSync: Reconnecting to ${target.address} (attempt $attemptId)...")
        try {
            val success = establishRfcommSocketsSync(target, attemptId)
            if (success && connectionAttemptId == attemptId) {
                setConnectionState(BandConnectionState.HANDSHAKING)
                val ready = performHandshakeAndCapabilityDiscoverySync()
                if (ready) {
                    val committed = synchronized(rfcommLock) {
                        if (connectionAttemptId != attemptId) {
                            false
                        } else {
                            isConnected = true
                            isRfcommConnected = true
                            connectionInProgress = false
                            connectionAttemptStartMs = 0L
                            setConnectionState(BandConnectionState.READY)
                            true
                        }
                    }
                    if (committed) {
                        Log.i(TAG, "ensureRfcommConnectedSync: Reconnection and handshake successful")
                        mainHandler.post { callback.onConnected(target.address) }
                        ensurePushSocketConnected()
                        return true
                    }
                } else {
                    Log.w(TAG, "ensureRfcommConnectedSync: Handshake failed after socket connect")
                }
                invalidateCachedCapacities()
                closeRfcommStreamsSync()
            } else if (!success) {
                Log.w(TAG, "ensureRfcommConnectedSync: Reconnection failed: ${lastRfcommError?.message}")
            }
        } finally {
            synchronized(rfcommLock) {
                if (connectionAttemptId == attemptId && !isRfcommConnected) {
                    connectionInProgress = false
                    connectionAttemptStartMs = 0L
                    setConnectionState(BandConnectionState.DISCONNECTED)
                }
            }
        }
        return false
    }

    fun forceRfcommResync() {
        Log.w(TAG, "Force RFCOMM resync initiated...")
        closeRfcommStreamsSync()
        try {
            Thread.sleep(1500) // Give the Band MCU time to reset its protocol parser
        } catch (_: Exception) {}
        ensureRfcommConnectedSync()
    }

    fun connectToDevice(device: BluetoothDevice, forceRestart: Boolean = false): Boolean {
        if (forceRestart) {
            // Unblock any hung connect()/read() immediately before acquiring rfcommLock.
            try { connectingSocket?.close() } catch (_: Exception) {}
            try { connectingPushSocket?.close() } catch (_: Exception) {}
            try { rfcommSocket?.close() } catch (_: Exception) {}
            try { pushSocket?.close() } catch (_: Exception) {}
        }

        val (attemptId, staleTransport) = synchronized(rfcommLock) {
            val now = SystemClock.elapsedRealtime()
            val attemptAgeMs = if (connectionAttemptStartMs > 0L) (now - connectionAttemptStartMs).coerceAtLeast(0L) else Long.MAX_VALUE
            val decision = decideConnectAction(
                state = connectionState,
                isConnected = isConnected,
                isRfcommConnected = isRfcommConnected,
                connectionInProgress = connectionInProgress,
                attemptAgeMs = attemptAgeMs,
                forceRestart = forceRestart
            )
            when (decision) {
                ConnectDecision.IGNORE_ALREADY_READY -> {
                    Log.i(TAG, "connectToDevice ignored: Band transport is already connected and READY")
                    return false
                }
                ConnectDecision.IGNORE_IN_PROGRESS -> {
                    Log.i(TAG, "connectToDevice ignored: connection attempt already in progress (state=$connectionState, age=${attemptAgeMs}ms)")
                    return false
                }
                ConnectDecision.RESET_AND_START -> {
                    Log.w(TAG, "connectToDevice resetting prior transport (state=$connectionState, forceRestart=$forceRestart, age=${attemptAgeMs}ms)")
                    try { connectingSocket?.close() } catch (_: Exception) {}
                    try { connectingPushSocket?.close() } catch (_: Exception) {}
                    val detached = detachActiveTransportLocked()
                    pendingCommands.clear()
                    if (::zippyManager.isInitialized) zippyManager.reset()
                    opQueue.clear()
                    opInProgress = false
                    if (device.address != cachedCapacityDeviceAddress) {
                        invalidateCachedCapacities(force = true)
                        cachedCapacityDeviceAddress = device.address
                    }
                    connectionInProgress = true
                    connectionAttemptStartMs = now
                    connectedDevice = device
                    setConnectionState(BandConnectionState.CONNECTING)
                    ++connectionAttemptId to detached
                }
                ConnectDecision.START_FRESH -> {
                    if (device.address != cachedCapacityDeviceAddress) {
                        invalidateCachedCapacities(force = true)
                        cachedCapacityDeviceAddress = device.address
                    }
                    connectionInProgress = true
                    connectionAttemptStartMs = now
                    connectedDevice = device
                    setConnectionState(BandConnectionState.CONNECTING)
                    ++connectionAttemptId to null
                }
            }
        }

        stopScan()
        Log.i(TAG, "Initiating connection (attempt $attemptId) to ${device.address}...")

        Thread {
            var handoffToGatt = false
            try {
                if (connectionAttemptId != attemptId) {
                    staleTransport?.closeQuietly()
                    Log.w(TAG, "Connection attempt $attemptId superseded before start; aborting")
                    return@Thread
                }
                try {
                    if (adapter.isDiscovering) {
                        adapter.cancelDiscovery()
                    }
                } catch (e: SecurityException) {
                    Log.w(TAG, "cancelDiscovery SecurityException: ${e.message}")
                }

                if (establishRfcommSocketsSync(device, attemptId, preDetached = staleTransport)) {
                    if (connectionAttemptId != attemptId) {
                        closeRfcommStreamsSync()
                        Log.w(TAG, "Connection attempt $attemptId superseded after socket connect; aborting")
                        return@Thread
                    }
                    setConnectionState(BandConnectionState.HANDSHAKING)
                    val ready = performHandshakeAndCapabilityDiscoverySync()
                    if (connectionAttemptId != attemptId) {
                        closeRfcommStreamsSync()
                        Log.w(TAG, "Connection attempt $attemptId superseded after handshake; aborting")
                        return@Thread
                    }
                    if (ready) {
                        val committed = synchronized(rfcommLock) {
                            if (connectionAttemptId != attemptId) {
                                false
                            } else {
                                isConnected = true
                                isRfcommConnected = true
                                connectionInProgress = false
                                connectionAttemptStartMs = 0L
                                setConnectionState(BandConnectionState.READY)
                                true
                            }
                        }
                        if (committed) {
                            mainHandler.post { callback.onConnected(device.address) }
                            // Connect secondary push socket concurrently, matching official Microsoft Health
                            ensurePushSocketConnected()
                        } else {
                            closeRfcommStreamsSync()
                        }
                        return@Thread
                    } else {
                        Log.e(TAG, "RFCOMM handshake/capability discovery failed. Invalidating session.")
                        setConnectionState(BandConnectionState.RECOVERING)
                        invalidateCachedCapacities()
                        closeRfcommStreamsSync()
                        synchronized(rfcommLock) {
                            if (connectionAttemptId == attemptId) {
                                connectionInProgress = false
                                connectionAttemptStartMs = 0L
                                setConnectionState(BandConnectionState.DISCONNECTED)
                            }
                        }
                        mainHandler.post { callback.onConnectionFailed("Handshake/capability discovery timed out or failed") }
                        return@Thread
                    }
                }

                if (connectionAttemptId != attemptId) {
                    Log.w(TAG, "Connection attempt $attemptId superseded after RFCOMM failure; aborting")
                    return@Thread
                }

                val isBonded = try {
                    device.bondState == BluetoothDevice.BOND_BONDED
                } catch (_: SecurityException) {
                    true
                }
                if (!shouldFallbackToBleGatt(isBonded)) {
                    Log.w(TAG, "RFCOMM connection failed for bonded Band; skipping BLE GATT fallback", lastRfcommError)
                    synchronized(rfcommLock) {
                        if (connectionAttemptId == attemptId) {
                            connectionInProgress = false
                            connectionAttemptStartMs = 0L
                            setConnectionState(BandConnectionState.DISCONNECTED)
                        }
                    }
                    val reason = lastRfcommError?.message ?: "RFCOMM connection timed out"
                    mainHandler.post { callback.onConnectionFailed(reason) }
                    return@Thread
                }

                // 2. Unbonded device only: fall back to BLE GATT if RFCOMM could not establish.
                // Mark handoffToGatt BEFORE posting so finally does not clear connectionInProgress.
                handoffToGatt = true
                Log.w(TAG, "RFCOMM connection failed for unbonded Band. Falling back to BLE GATT...", lastRfcommError)
                mainHandler.post {
                    if (connectionAttemptId != attemptId) return@post
                    try {
                        try { gatt?.close() } catch (_: SecurityException) { Log.w(TAG, "Bluetooth access revoked during cleanup") } catch (_: Exception) {}
                        gatt = null
                        gatt = device.connectGatt(
                            context, false, gattCallback, BluetoothDevice.TRANSPORT_LE
                        )
                        // Set a 12-second timeout for GATT fallback bound to this attemptId
                        mainHandler.postDelayed({
                            if (connectionAttemptId == attemptId && !isConnected && !isRfcommConnected && connectionInProgress) {
                                Log.w(TAG, "BLE GATT fallback attempt $attemptId timed out")
                                disconnect(keepBondReceiver = true)
                                callback.onConnectionFailed(lastRfcommError?.message ?: "Connection timed out")
                            }
                        }, 12000)
                    } catch (e: SecurityException) {
                        synchronized(rfcommLock) {
                            if (connectionAttemptId == attemptId) {
                                connectionInProgress = false
                                connectionAttemptStartMs = 0L
                                setConnectionState(BandConnectionState.DISCONNECTED)
                            }
                        }
                        Log.e(TAG, "SecurityException connecting GATT: ${e.message}")
                        callback.onConnectionFailed("SecurityException: ${e.message}")
                    }
                }
            } finally {
                if (!handoffToGatt) {
                    synchronized(rfcommLock) {
                        if (connectionAttemptId == attemptId && !isRfcommConnected) {
                            connectionInProgress = false
                            connectionAttemptStartMs = 0L
                            if (connectionState == BandConnectionState.CONNECTING ||
                                connectionState == BandConnectionState.HANDSHAKING
                            ) {
                                setConnectionState(BandConnectionState.DISCONNECTED)
                            }
                        }
                    }
                }
            }
        }.apply {
            isDaemon = true
            name = "BandConnectThread-$attemptId"
            start()
        }
        return true
    }

    /**
     * Connects to the Band's Push Protocol socket (GUID_CARGO_BLUETOOTH_PUSH_PROTOCOL).
     *
     * Official Microsoft Health Android architecture:
     * Microsoft Health maintains two concurrent RFCOMM connections:
     * 1. Command Protocol (A502CA97-2BA5-413C-A4E0-13804E47B38F) for transactional commands.
     * 2. Push Protocol (C742E1A2-6320-5ABC-9643-D206C677E580) for continuous telemetry, button/tile
     *    events (CargoTileEvent 204), and phone call/SMS dismiss events (100/101).
     *
     * Subscribing via RemoteSubscription_Subscribe causes the Band firmware to route telemetry
     * automatically over the Push Socket. The Command Socket remains completely silent and free of traffic.
     */
    fun ensurePushSocketConnected() {
        if (!isRfcommConnected || connectionState != BandConnectionState.READY) return
        val device = connectedDevice ?: return
        val shouldConnect = synchronized(pushSocketLock) {
            if (pushSocket?.isConnected == true || pushConnectInProgress) {
                false
            } else {
                pushConnectInProgress = true
                true
            }
        }
        if (!shouldConnect) return

        connectPushSocketAsync(device)
    }

    private fun connectPushSocketAsync(device: BluetoothDevice) {
        Thread({
            try {
                if (!isRfcommConnected || connectionState != BandConnectionState.READY) {
                    synchronized(pushSocketLock) { pushConnectInProgress = false }
                    return@Thread
                }
                Log.i(TAG, "Connecting to Band Push Protocol (${BandUUIDs.CARGO_BLUETOOTH_PUSH})...")

                try {
                    if (adapter.isDiscovering) {
                        adapter.cancelDiscovery()
                    }
                } catch (_: SecurityException) {}

                var pSock: BluetoothSocket? = null
                for (attempt in 1..2) {
                    if (!isRfcommConnected || connectionState != BandConnectionState.READY) break
                    try {
                        val candidate = device.createRfcommSocketToServiceRecord(BandUUIDs.CARGO_BLUETOOTH_PUSH)
                        pSock = candidate
                        connectingPushSocket = candidate
                        SocketTransactionWatchdog(
                            candidate,
                            PUSH_SOCKET_CONNECT_TIMEOUT_MS,
                            watchdogScheduler
                        ).use { watchdog ->
                            try {
                                candidate.connect()
                            } catch (e: Exception) {
                                if (watchdog.hasTimedOut()) {
                                    throw SocketTimeoutException("Push socket connect timed out after ${PUSH_SOCKET_CONNECT_TIMEOUT_MS}ms")
                                }
                                throw e
                            }
                        }
                        Log.i(TAG, "Push socket connected successfully on attempt $attempt")
                        break
                    } catch (e: Exception) {
                        Log.w(TAG, "Push socket connect attempt $attempt failed: ${e.message}")
                        try { pSock?.close() } catch (_: Exception) {}
                        pSock = null
                        if (attempt < 2 && isRfcommConnected) {
                            try { Thread.sleep(250) } catch (_: InterruptedException) { break }
                        }
                    } finally {
                        if (connectingPushSocket === pSock) {
                            connectingPushSocket = null
                        }
                    }
                }

                if (pSock != null && pSock.isConnected && isRfcommConnected && connectionState == BandConnectionState.READY) {
                    synchronized(pushSocketLock) {
                        pushSocket = pSock
                        pushConnectInProgress = false
                    }
                    // Push socket active: disable command channel polling so Port 4 remains completely quiet
                    stopSensorPolling()
                    startPushReaderThread(pSock.inputStream)
                    Log.i(TAG, "Push reader thread active; sensor data will stream asynchronously via Push socket")
                } else {
                    try { pSock?.close() } catch (_: Exception) {}
                    Log.w(TAG, "Push socket could not connect after 2 attempts; falling back to command-channel polling if subscriptions active")
                    synchronized(pushSocketLock) {
                        pushConnectInProgress = false
                    }
                    if (isRfcommConnected && activeSensorSubscriptions.isNotEmpty()) {
                        startSensorPolling()
                    }
                }
            } catch (e: Exception) {
                Log.e(TAG, "Push socket connection error: ${e.message}", e)
                synchronized(pushSocketLock) {
                    pushConnectInProgress = false
                }
                if (activeSensorSubscriptions.isNotEmpty()) {
                    startSensorPolling()
                }
            }
        }, "BandPushConnectThread").apply {
            isDaemon = true
            start()
        }
    }

    /**
     * Closes the secondary push socket and its reader thread quietly.
     */
    private fun closePushSocketQuietly() {
        val (sock, thrd) = synchronized(pushSocketLock) {
            val s = pushSocket
            val t = pushThread
            pushSocket = null
            pushThread = null
            pushConnectInProgress = false
            s to t
        }
        Thread {
            try { sock?.close() } catch (_: Exception) {}
            try { thrd?.interrupt() } catch (_: Exception) {}
        }.apply {
            isDaemon = true
            name = "BandPushQuietCleanup"
            start()
        }
        stopSensorPolling()
    }

    private fun startPushReaderThread(inputStream: InputStream) {
        val thread = Thread {
            val buffer = ByteArray(2048)
            var accum = ByteArray(0)
            try {
                while (isRfcommConnected && !Thread.currentThread().isInterrupted) {
                    val bytesRead = inputStream.read(buffer)
                    if (bytesRead < 0) break
                    if (bytesRead > 0) {
                        Log.v(TAG, "PUSH RECV ${bytesRead}B: ${buffer.copyOf(minOf(bytesRead, 32)).toHexString()}")
                        accum += buffer.copyOf(bytesRead)

                        while (accum.size >= 6) {
                            val packetType = (accum[0].toInt() and 0xFF) or ((accum[1].toInt() and 0xFF) shl 8)
                            val payloadLen = (accum[2].toLong() and 0xFF) or
                                    ((accum[3].toLong() and 0xFF) shl 8) or
                                    ((accum[4].toLong() and 0xFF) shl 16) or
                                    ((accum[5].toLong() and 0xFF) shl 24)

                            if (payloadLen > 4096) {
                                Log.w(TAG, "Push framing error: payloadLen=$payloadLen, dropping 1 byte")
                                accum = accum.copyOfRange(1, accum.size)
                                continue
                            }

                            val totalPacketLen = 6 + payloadLen.toInt()
                            if (accum.size < totalPacketLen) {
                                break // Wait for more data from socket
                            }

                            val packet = accum.copyOfRange(0, totalPacketLen)
                            accum = accum.copyOfRange(totalPacketLen, accum.size)

                            if (packetType == 1) { // Sensor data push
                                var offset = 6
                                while (offset + 4 <= totalPacketLen) {
                                    val subType = packet[offset].toInt() and 0xFF
                                    val missed = packet[offset + 1].toInt() and 0xFF
                                    val sampleSize = (packet[offset + 2].toInt() and 0xFF) or
                                            ((packet[offset + 3].toInt() and 0xFF) shl 8)
                                    offset += 4

                                    if (sampleSize <= 0 || offset + sampleSize > totalPacketLen) {
                                        break
                                    }

                                    val samplePayload = packet.copyOfRange(offset, offset + sampleSize)
                                    val sensor = BandSensor.fromId(subType)
                                    if (sensor != null) {
                                        val reading = SensorReadingParser.parsePayload(sensor, samplePayload)
                                        if (reading != null) {
                                            handleSensorReading(sensor, reading)
                                        } else {
                                            Log.d(
                                                TAG,
                                                "Push: parsePayload returned null for $sensor (${samplePayload.size}B)"
                                            )
                                        }
                                    } else {
                                        Log.d(
                                            TAG,
                                            "Push: unrecognized sensor subType=$subType (${samplePayload.size}B)"
                                        )
                                    }
                                    offset += sampleSize
                                }
                            } else if (packetType == 0) {
                                // Keepalive / sync packet
                            } else {
                                val pushType = PushServicePacketType.fromCode(packetType)
                                if (pushType == PushServicePacketType.VoicePacketData) {
                                    Log.v(TAG, "Push VoicePacketData len=${packet.size}")
                                } else {
                                    Log.i(TAG, "Push packetType=$packetType len=${packet.size}: ${packet.toHexString()}")
                                }
                                when (pushType) {
                                    PushServicePacketType.MediaEvent -> {
                                        val eventCode = if (packet.size > 6) packet[6].toInt() and 0xFF else 0
                                        if (eventCode != 0) {
                                            Log.i(TAG, "Push: Native Band MediaEvent code=$eventCode")
                                            mainHandler.post { callback.onNativeMediaEvent(eventCode) }
                                        }
                                    }
                                    PushServicePacketType.Sms -> {
                                        val reply = BandQuickReplyParser.parse(packet, offset = 6, isCallDismiss = false)
                                        if (reply != null) {
                                            mainHandler.post { callback.onQuickReplyReceived(reply) }
                                        }
                                    }
                                    PushServicePacketType.DismissCall -> {
                                        Log.i(TAG, "Push: Call dismissed on Band")
                                        val reply = BandQuickReplyParser.parse(packet, offset = 6, isCallDismiss = true)
                                        mainHandler.post {
                                            callback.onCallDismissed()
                                            if (reply != null && reply.message.isNotBlank()) {
                                                callback.onQuickReplyReceived(reply)
                                            }
                                        }
                                    }
                                    PushServicePacketType.StrappEvent -> {
                                        val event = BandTileInstaller.parseTileEvent(packet, offset = 6)
                                            ?: BandTileInstaller.parseTileEvent(packet, offset = 10)
                                            ?: BandTileInstaller.parseTileEvent(packet, offset = 4)
                                            ?: BandTileInstaller.parseTileEvent(packet, offset = 0)
                                        if (event != null) {
                                            Log.i(TAG, "RFCOMM Push: Tile Event ${event.eventType} on '${event.tileName}' (elementId=${event.elementId})")
                                            mainHandler.post { callback.onTileEvent(event) }
                                        }
                                    }
                                    PushServicePacketType.VoicePacketBegin -> {
                                        val voiceType = parseVoicePushType(packet)
                                        activeVoiceIsDictation = (voiceType == 2)
                                        Log.i(TAG, "RFCOMM Push: Voice recording started on Band (type=$voiceType, dictation=$activeVoiceIsDictation, ${packet.size - 6}B header)")
                                        synchronized(voiceAudioBuffer) { voiceAudioBuffer.reset() }
                                        mainHandler.post { callback.onVoiceRecordingStarted() }
                                    }
                                    PushServicePacketType.VoicePacketData -> {
                                        val audioChunk = extractVoicePacketPayload(packet)
                                        if (audioChunk.isNotEmpty()) {
                                            synchronized(voiceAudioBuffer) { voiceAudioBuffer.write(audioChunk) }
                                            mainHandler.post { callback.onVoiceRecordingData(audioChunk) }
                                        }
                                    }
                                    PushServicePacketType.VoicePacketEnd -> {
                                        val completeAudio = synchronized(voiceAudioBuffer) {
                                            val b = voiceAudioBuffer.toByteArray()
                                            voiceAudioBuffer.reset()
                                            b
                                        }
                                        val isDictation = activeVoiceIsDictation
                                        activeVoiceIsDictation = false
                                        Log.i(TAG, "RFCOMM Push: Voice recording completed (${completeAudio.size} bytes, dictation=$isDictation)")
                                        if (isDictation) {
                                            mainHandler.post { callback.onVoiceDictationCompleted(completeAudio) }
                                        } else {
                                            mainHandler.post { callback.onVoiceRecordingCompleted(completeAudio) }
                                        }
                                    }
                                    PushServicePacketType.VoicePacketCancel -> {
                                        Log.i(TAG, "RFCOMM Push: Voice recording cancelled")
                                        activeVoiceIsDictation = false
                                        synchronized(voiceAudioBuffer) { voiceAudioBuffer.reset() }
                                        mainHandler.post { callback.onVoiceRecordingCancelled() }
                                    }
                                    PushServicePacketType.CortanaContext -> {
                                        val contextData = if (packet.size > 6) packet.copyOfRange(6, packet.size) else ByteArray(0)
                                        Log.i(TAG, "RFCOMM Push: Cortana Context packet received (${contextData.size} bytes)")
                                        mainHandler.post { callback.onCortanaContext(contextData) }
                                    }
                                    PushServicePacketType.Keyboard -> {
                                        if (packet.size >= 8) {
                                            val msgType = packet[6].toInt() and 0xFF
                                            val wordIndex = packet[7].toInt() and 0xFF
                                            when (msgType) {
                                                0 -> { // KeyboardMessageType.Init -> reply immediately with Inited
                                                    Log.i(TAG, "RFCOMM Push: Keyboard Init -> replying with 0x9F00 Init ACK")
                                                    sendCommandNoWait(BandCommands.KeyboardCommand, mapOf("msgType" to 0, "wordIndex" to wordIndex))
                                                }
                                                2, 3 -> { // CandidatesForNextWord / CandidatesForWord -> reply immediately with 0 candidates so Band doesn't stall
                                                    sendCommandNoWait(BandCommands.KeyboardCommand, mapOf("msgType" to msgType, "wordIndex" to wordIndex))
                                                }
                                                else -> {
                                                    // PreInit(5), PreInitV2(7), Stroke(1), End(4) — no response required
                                                    Log.d(TAG, "RFCOMM Push: Keyboard msgType=$msgType wordIndex=$wordIndex (${packet.size - 6}B)")
                                                }
                                            }
                                        }
                                    }
                                    PushServicePacketType.KeyboardSetContent -> {
                                        Log.d(TAG, "RFCOMM Push: Keyboard context packet (${packet.size - 6}B)")
                                    }
                                    else -> {}
                                }
                            }
                        }
                    }
                }
            } catch (e: Exception) {
                if (isRfcommConnected) {
                    Log.w(TAG, "Push reader thread stopped: ${e.message}")
                }
            } finally {
                val droppedUnexpectedly = isRfcommConnected && connectionState == BandConnectionState.READY
                synchronized(pushSocketLock) {
                    if (pushThread === Thread.currentThread()) {
                        try { pushSocket?.close() } catch (_: Exception) {}
                        pushSocket = null
                        pushThread = null
                    }
                }
                if (droppedUnexpectedly) {
                    Log.w(TAG, "Push reader thread exited while READY; probing Command socket liveness")
                    if (activeSensorSubscriptions.isNotEmpty()) {
                        startSensorPolling()
                    }
                    probeCommandChannelAfterPushDrop()
                }
            }
        }.apply {
            isDaemon = true
            name = "BandPushReaderThread"
            start()
        }
        synchronized(pushSocketLock) {
            pushThread = thread
        }
    }

    /**
     * Verifies whether the Command RFCOMM socket is still alive after an unexpected Push EOF/error
     * (common after overnight sleep or Android Doze). If dead, the probe tears down the zombie
     * session cleanly so auto-reconnect can recover; if alive, it re-establishes the Push socket.
     */
    private fun probeCommandChannelAfterPushDrop() {
        val attemptSnapshot = connectionAttemptId
        try {
            commandExecutor.execute {
                if (connectionAttemptId != attemptSnapshot || !isReadyForOperations()) return@execute
                val result = executeRfcommCommandSync(
                    "CoreModule_GetVersion_LivenessProbe",
                    BandCommands.CoreModuleGetVersion,
                    emitResultToCallback = false,
                    timeoutMs = 5000L
                )
                if (result is CommandResult.Success && connectionAttemptId == attemptSnapshot && isReadyForOperations()) {
                    Log.i(TAG, "Command channel still alive after Push drop; restoring Push socket")
                    ensurePushSocketConnected()
                }
            }
        } catch (_: java.util.concurrent.RejectedExecutionException) {
        }
    }

    private fun fetchDeviceInfoRfcomm() {
        sendCommand(BandCommands.CoreModuleGetVersion) { result ->
            if (result is CommandResult.Success && result.value is List<*>) {
                @Suppress("UNCHECKED_CAST")
                val versions = result.value as List<ModuleVersion>
                val appVer = versions.firstOrNull { it.name.startsWith("App", ignoreCase = true) }
                    ?: versions.firstOrNull()
                if (appVer != null) {
                    fwVersion = "${appVer.major}.${appVer.minor}.${appVer.build}.${appVer.revision}"
                    hwVersion = "PCB ${appVer.pcbId}"
                    mfrName = "Microsoft"
                    maybeEmitDeviceInfo()
                }
            }
        }
    }

    private fun isKnownMutation(name: String, facility: Facility, code: Int): Boolean {
        if (facility == Facility.ModuleInstalledAppList) {
            return code == 1 || code == 2 || code == 3
        }
        if (facility == Facility.ModuleFireballAppsManagement) return true
        if (facility == Facility.ModuleFireballUI && code == 1) return true
        if (facility == Facility.ModuleNotification) return true
        return isKnownMutationName(name)
    }

    private fun isKnownMutationName(name: String): Boolean {
        val lower = name.lowercase()
        return lower.contains("set") ||
                lower.contains("start") ||
                lower.contains("end") ||
                lower.contains("remove") ||
                lower.contains("register") ||
                lower.contains("clear") ||
                lower.contains("dialog") ||
                lower.contains("notification")
    }

    private fun decodeBandStatus(status: Int): String {
        when (status) {
            0xA0D30003.toInt() -> return "FireballAppsManagementAppIdNotFound"
            0xA0D30006.toInt() -> return "FireballAppsManagementAppAlreadyExists"
            0xA0D30007.toInt() -> return "FireballAppsManagementCannotModifyNativeIcons"
            0xA072000B.toInt() -> return "UsbCmdProtocolNotSupportedForNativeEntity"
            0xA0CE0000.toInt() -> return "PersistedStatisticsNotInitialized"
            0xA0CE0001.toInt() -> return "PersistedStatisticsFileIoBusy"
            0xA0CE0002.toInt() -> return "PersistedStatisticsInvalidFileSize"
            0xA0CE0003.toInt() -> return "PersistedStatisticsInvalidBufferSize"
        }
        val severityError = (status and 0x80000000.toInt()) != 0
        val customer = (status and 0x20000000) != 0
        val facility = (status ushr 16) and 0x07FF
        val code = status and 0xFFFF
        return "status=0x%08X error=%s customer=%s facility=0x%03X code=%d"
            .format(status, severityError, customer, facility, code)
    }

    private fun executeRfcommPacketSync(
        name: String,
        packet: CommandPacket,
        dataStageBytes: ByteArray,
        expectedResponseLength: Int,
        responseParser: (ByteArray) -> Any?,
        emitResultToCallback: Boolean = true,
        timeoutMs: Long = 30000L
    ): CommandResult {
        val result = synchronized(rfcommLock) {
                val currentOut = rfcommOut
                val currentInp = rfcommIn
                val socketOpen = try { rfcommSocket?.isConnected == true } catch (_: Exception) { false }
                val transportPermitted = isRfcommConnected || connectionState == BandConnectionState.HANDSHAKING
                if (currentOut == null || currentInp == null || !transportPermitted || !socketOpen) {
                    Log.w(TAG, "RFCOMM preflight for $name failed: flag=$isRfcommConnected state=$connectionState socketOpen=$socketOpen in=${currentInp != null} out=${currentOut != null}")
                    val failure = CommandResult.Failure("RFCOMM not connected (state=$connectionState)")
                    if (emitResultToCallback) {
                        mainHandler.post { callback.onCommandResult(name, failure) }
                    }
                    return@synchronized failure
                }

                // Enforce minimum quiet time between successive RFCOMM command transactions on Port 4.
                // Exception: RemoteSubscription_GetData immediately consumes the data stage queried
                // by RemoteSubscription_GetDataLength; introducing a pause risks buffer drift/stale length.
                val isImmediateDataStageRead = name == BandCommands.RemoteSubscriptionGetData.name
                val now = SystemClock.elapsedRealtime()
                val timeSinceLast = now - lastRfcommCommandEndTimeMs
                if (!isImmediateDataStageRead && lastRfcommCommandEndTimeMs > 0L && timeSinceLast < RFCOMM_INTER_COMMAND_PACING_MS) {
                    val sleepTime = RFCOMM_INTER_COMMAND_PACING_MS - timeSinceLast
                    try {
                        Thread.sleep(sleepTime)
                    } catch (_: InterruptedException) {
                        Thread.currentThread().interrupt()
                    }
                }

                var writeStarted = false
                val mode = if (dataStageBytes.isNotEmpty()) {
                    CargoFrameMode.COMMAND_WITH_DATA_STAGE
                } else {
                    CargoFrameMode.PREFIXED_COMMAND
                }

                try {
                    val packetBytes = packet.toBytes()
                    if (packetBytes.size !in 8..255) {
                        val failure = CommandResult.Failure(
                            "RFCOMM packet header size ${packetBytes.size} is invalid (must be 8..255)"
                        )
                        Log.e(TAG, failure.error)
                        if (emitResultToCallback) mainHandler.post { callback.onCommandResult(name, failure) }
                        return failure
                    }

                    if (dataStageBytes.isNotEmpty() && packet.dataLength != dataStageBytes.size) {
                        val failure = CommandResult.Failure(
                            "RFCOMM dataLength mismatch for $name: header=${packet.dataLength}, " +
                                    "dataStage=${dataStageBytes.size}"
                        )
                        Log.e(TAG, failure.error)
                        if (emitResultToCallback) mainHandler.post { callback.onCommandResult(name, failure) }
                        return failure
                    }

                    invalidateHubTileOwnersForWrite(packet.facility, packet.code)
                    val currentSocket = rfcommSocket
                    val (responseData, statusCode) = SocketTransactionWatchdog(currentSocket, timeoutMs, watchdogScheduler).use { watchdog ->
                        var writePhase = true
                        try {
                            writeStarted = true
                            CargoFraming.writeCargoCommand(currentOut, packetBytes, dataStageBytes, mode)
                            writePhase = false

                            // Both framing modes now prepend the 1-byte packet size on Bluetooth
                            val wirePreview = byteArrayOf(packetBytes.size.toByte()) + packetBytes +
                                    if (mode == CargoFrameMode.COMMAND_WITH_DATA_STAGE) dataStageBytes else ByteArray(0)
                            val first24 = wirePreview.take(minOf(24, wirePreview.size)).toByteArray()
                            Log.i(
                                TAG,
                                "RFCOMM writeCargoCommand $name mode=$mode first ${first24.size}B: ${first24.toHexString()}"
                            )

                            CargoFraming.readCommandResponse(currentInp, expectedResponseLength, timeoutMs = timeoutMs)
                        } catch (e: Exception) {
                            if (watchdog.hasTimedOut()) {
                                val phaseStr = if (writePhase) "Write" else "Read"
                                throw SocketTimeoutException("$phaseStr deadline of ${timeoutMs}ms exceeded; transport closed by watchdog: ${e.message}")
                            }
                            throw e
                        }
                    }
                    Log.i(
                        TAG,
                        "RFCOMM $name: got status 0x%08X".format(statusCode)
                    )

                    val isError = (statusCode.toLong() and 0x80000000L) != 0L
                    if (!isError) {
                        val parsedValue = try {
                            if (responseData.isNotEmpty()) responseParser(responseData) else true
                        } catch (e: Exception) {
                            Log.w(TAG, "Response parser exception for $name", e)
                            if (name == BandCommands.PersistedStatisticsGetSleep.name) {
                                val failure = CommandResult.Failure(e.message ?: "Unable to decode the Band sleep summary")
                                if (emitResultToCallback) mainHandler.post { callback.onCommandResult(name, failure) }
                                return failure
                            }
                            responseData
                        }
                        val success = CommandResult.Success(parsedValue)
                        Log.i(TAG, "RFCOMM $name success (status 0x%08X)".format(statusCode))
                        if (emitResultToCallback) {
                            mainHandler.post { callback.onCommandResult(name, success) }
                        }
                        return success
                    } else {
                        val failure = CommandResult.Failure(decodeBandStatus(statusCode))
                        if (emitResultToCallback) {
                            Log.w(TAG, "RFCOMM $name returned error status: 0x%08X".format(statusCode))
                            mainHandler.post { callback.onCommandResult(name, failure) }
                        }
                        return failure
                    }
                } catch (e: Exception) {
                    val isTimeout = e is SocketTimeoutException
                    val outcomeUnknown = writeStarted && (mode == CargoFrameMode.COMMAND_WITH_DATA_STAGE || isKnownMutation(name, packet.facility, packet.code))
                    val errType = if (isTimeout) "timeout" else "IO exception"
                    val isHandshake = connectionState == BandConnectionState.HANDSHAKING
                    Log.e(TAG, "RFCOMM $errType for $name: ${e.message} (writeStarted=$writeStarted, outcomeUnknown=$outcomeUnknown, isStripSyncActive=$isStripSyncActive, isHandshake=$isHandshake).")
                    // During HANDSHAKING, connectToDevice() owns teardown and onConnectionFailed() emission;
                    // calling disconnect() here would bump connectionAttemptId and swallow the failure callback.
                    val shouldDisconnect = !isStripSyncActive && !isHandshake
                    if (shouldDisconnect) {
                        Log.w(TAG, "Invalidating RFCOMM session due to unrecoverable transport error in $name")
                        setConnectionState(if (outcomeUnknown) BandConnectionState.RECONCILING else BandConnectionState.RECOVERING)
                        disconnect(keepBondReceiver = true)
                    } else {
                        try { rfcommIn?.close() } catch (_: Exception) {}
                        try { rfcommOut?.close() } catch (_: Exception) {}
                        try { rfcommSocket?.close() } catch (_: Exception) {}
                        rfcommIn = null
                        rfcommOut = null
                        rfcommSocket = null
                        isRfcommConnected = false
                    }
                    val failure = CommandResult.Failure(
                        error = "${if (isTimeout) "Timeout: " else "IO error: "}${e.message}${if (shouldDisconnect) "; RFCOMM session invalidated" else ""}",
                        outcomeUnknown = outcomeUnknown
                    )
                    if (emitResultToCallback) {
                        mainHandler.post { callback.onCommandResult(name, failure) }
                    }
                    failure
                } finally {
                    lastRfcommCommandEndTimeMs = SystemClock.elapsedRealtime()
                }
            }

        return result
    }

    fun executeRfcommCommandSync(
        name: String,
        command: BandCommand,
        args: Map<String, Any?> = emptyMap(),
        emitResultToCallback: Boolean = true,
        timeoutMs: Long = if (name == BandCommands.RemoteSubscriptionUnsubscribe.name) 5000L else 30000L
    ): CommandResult {
        val headerArgs = command.argumentBuilder(args)
        val explicitPayload = args["payload"] as? ByteArray
        val payloadBytes = explicitPayload ?: command.payloadBuilder(args)
        val explicitDataLength = args["dataLength"] as? Int
        val expectedResponseLength = (args["expectedResponseLength"] as? Int) ?: command.expectedResponseLength
        val dataLength = if (command.transferless) {
            explicitDataLength ?: if (expectedResponseLength > 0) expectedResponseLength else 0
        } else {
            (args["dataStageLength"] as? Int) ?: explicitDataLength ?: payloadBytes.size
        }
        val packet = CommandPacket(
            facility = command.facility,
            code = command.code,
            transferless = command.transferless,
            dataLength = dataLength,
            arguments = headerArgs
        )
        return executeRfcommPacketSync(
            name,
            packet,
            payloadBytes,
            expectedResponseLength,
            command.responseParser,
            emitResultToCallback,
            timeoutMs
        )
    }

    private fun executeRfcommCommand(
        name: String,
        packet: CommandPacket,
        dataStageBytes: ByteArray,
        expectedResponseLength: Int,
        responseParser: (ByteArray) -> Any?,
        onResult: ((CommandResult) -> Unit)?,
        timeoutMs: Long = if (name == BandCommands.RemoteSubscriptionUnsubscribe.name) 5000L else 30000L
    ) {
        commandExecutor.execute {
            val result = executeRfcommPacketSync(
                name,
                packet,
                dataStageBytes,
                expectedResponseLength,
                responseParser,
                timeoutMs = timeoutMs
            )
            onResult?.let { mainHandler.post { it(result) } }
        }
    }

    // ── Sensor Polling Loop ───────────────────────────────────────────────

    private fun startSensorPolling() {
        if (isSensorPollingRunning || !isRfcommConnected) return
        if (pushSocket?.isConnected == true) {
            Log.i(TAG, "startSensorPolling called but pushSocket is active; skipping Port 4 polling")
            return
        }
        isSensorPollingRunning = true
        sensorPollingThread = Thread({
            Log.i(TAG, "BandSensorPollingThread started (fallback mode)")
            while (isRfcommConnected && isSensorPollingRunning && !Thread.currentThread().isInterrupted) {
                try {
                    // When secondary push socket is connected, all sensor streams arrive
                    // asynchronously on the push socket. Polling Port 4 is not needed.
                    if (pushSocket?.isConnected == true) {
                        Log.i(TAG, "Push socket active; stopping fallback sensor polling")
                        break
                    }

                    if (activeSensorSubscriptions.isEmpty()) {
                        Thread.sleep(500)
                        continue
                    }

                    if (connectionState != BandConnectionState.READY || isStripSyncActive) {
                        Thread.sleep(500)
                        continue
                    }

                    // GetDataLength and GetData are one logical FIFO transaction. Holding the
                    // transport lock across both prevents strip sync (or another command) from
                    // consuming the pending sensor payload after its length has been read.
                    val (lenResult, dataResult) = synchronized(rfcommLock) {
                        if (connectionState != BandConnectionState.READY || isStripSyncActive) {
                            null to null
                        } else {
                            val length = executeRfcommCommandSync(
                                "RemoteSubscription_GetDataLength",
                                BandCommands.RemoteSubscriptionGetDataLength,
                                emitResultToCallback = false,
                                timeoutMs = 15000L
                            )
                            val bytes = if (length is CommandResult.Success && length.value is Int &&
                                length.value in 1..4096
                            ) {
                                executeRfcommCommandSync(
                                    "RemoteSubscription_GetData",
                                    BandCommands.RemoteSubscriptionGetData,
                                    mapOf(
                                        "dataLength" to length.value,
                                        "expectedResponseLength" to length.value
                                    ),
                                    emitResultToCallback = false,
                                    timeoutMs = 15000L
                                )
                            } else null
                            length to bytes
                        }
                    }

                    if (lenResult is CommandResult.Success && lenResult.value is Int) {
                        val availableBytes = lenResult.value
                        if (availableBytes in 1..4096) {
                            Log.d(TAG, "Sensor poll GetDataLength: availableBytes=$availableBytes")
                            if (dataResult is CommandResult.Success && dataResult.value is ByteArray) {
                                val rawData = dataResult.value
                                val samples = SensorReadingParser.parseStreamSamples(rawData)
                                for ((sensor, reading) in samples) {
                                    handleSensorReading(sensor, reading)
                                }
                            } else if (dataResult is CommandResult.Failure) {
                                Log.w(TAG, "Sensor poll GetData non-fatal: ${dataResult.error}")
                                Thread.sleep(3000)
                                continue
                            }
                            // Relaxed cadence: yield 3500ms so sensor samples accumulate and Band MCU rests
                            Thread.sleep(3500)
                            continue
                        } else {
                            // Buffer empty, wait before querying Band again
                            Thread.sleep(4000)
                            continue
                        }
                    } else if (lenResult is CommandResult.Failure) {
                        Log.w(TAG, "Sensor poll GetDataLength non-fatal: ${lenResult.error}")
                        Thread.sleep(4000)
                        continue
                    } else if (isStripSyncActive || connectionState != BandConnectionState.READY) {
                        Thread.sleep(500)
                        continue
                    }
                } catch (e: InterruptedException) {
                    break
                } catch (e: Exception) {
                    if (isRfcommConnected) {
                        Log.w(TAG, "Sensor polling exception: ${e.message}")
                    }
                }

                try {
                    Thread.sleep(1000)
                } catch (e: InterruptedException) {
                    break
                }
            }
            Log.i(TAG, "BandSensorPollingThread stopped")
        }, "BandSensorPollingThread").apply {
            isDaemon = true
            start()
        }
    }

    private fun stopSensorPolling() {
        isSensorPollingRunning = false
        try {
            sensorPollingThread?.interrupt()
        } catch (_: Exception) {
        }
        sensorPollingThread = null
    }

    fun executeRfcommRawBytesSync(
        bytes: ByteArray,
        operationName: String,
        timeoutMs: Long = 15000L
    ): CommandResult {
        val result = synchronized(rfcommLock) {
                val currentOut = rfcommOut
                val currentInp = rfcommIn
                val transportPermitted = isRfcommConnected || connectionState == BandConnectionState.HANDSHAKING
                if (currentOut == null || currentInp == null || !transportPermitted) {
                    val failure = CommandResult.Failure("RFCOMM not connected (state=$connectionState)")
                    mainHandler.post { callback.onCommandResult(operationName, failure) }
                    return@synchronized failure
                }

                // Enforce minimum quiet time between successive RFCOMM command transactions on Port 4.
                val now = SystemClock.elapsedRealtime()
                val timeSinceLast = now - lastRfcommCommandEndTimeMs
                if (lastRfcommCommandEndTimeMs > 0L && timeSinceLast < RFCOMM_INTER_COMMAND_PACING_MS) {
                    val sleepTime = RFCOMM_INTER_COMMAND_PACING_MS - timeSinceLast
                    try {
                        Thread.sleep(sleepTime)
                    } catch (_: InterruptedException) {
                        Thread.currentThread().interrupt()
                    }
                }

                var writeStarted = false
                var mode = CargoFrameMode.PREFIXED_COMMAND
                try {
                    val isMagicHeader = bytes.size >= 8 &&
                            (bytes[0].toInt() and 0xFF) == (CommandPacketHeader.MAGIC.toInt() and 0xFF) &&
                            (bytes[1].toInt() and 0xFF) == ((CommandPacketHeader.MAGIC.toInt() shr 8) and 0xFF)

                    if (!isMagicHeader) {
                        val failure = CommandResult.Failure(
                            "RFCOMM raw payload missing CommandPacket magic header"
                        )
                        Log.e(TAG, failure.error)
                        mainHandler.post { callback.onCommandResult(operationName, failure) }
                        return failure
                    }

                    val dataLength = (bytes[4].toInt() and 0xFF) or
                            ((bytes[5].toInt() and 0xFF) shl 8) or
                            ((bytes[6].toInt() and 0xFF) shl 16) or
                            ((bytes[7].toInt() and 0xFF) shl 24)

                    val headerSize = if (bytes.size > dataLength && (bytes.size - dataLength) in 8..255) {
                        bytes.size - dataLength
                    } else {
                        bytes.size
                    }
                    if (headerSize !in 8..255) {
                        val failure = CommandResult.Failure(
                            "Invalid CommandPacket header size $headerSize (must be 8..255)"
                        )
                        Log.e(TAG, failure.error)
                        mainHandler.post { callback.onCommandResult(operationName, failure) }
                        return failure
                    }

                    val header = if (bytes.size > headerSize) bytes.copyOfRange(0, headerSize) else bytes
                    val dataStage = if (bytes.size > headerSize) bytes.copyOfRange(headerSize, bytes.size) else ByteArray(0)

                    mode = if (dataStage.isNotEmpty()) {
                        CargoFrameMode.COMMAND_WITH_DATA_STAGE
                    } else {
                        CargoFrameMode.PREFIXED_COMMAND
                    }

                    CommandPacket.fromBytes(header)?.let { invalidateHubTileOwnersForWrite(it.facility, it.code) }
                    val currentSocket = rfcommSocket
                    val statusCode = SocketTransactionWatchdog(currentSocket, timeoutMs, watchdogScheduler).use { watchdog ->
                        var writePhase = true
                        try {
                            writeStarted = true
                            CargoFraming.writeCargoCommand(currentOut, header, dataStage, mode)
                            writePhase = false

                            // Both framing modes now prepend the 1-byte packet size on Bluetooth
                            val wirePreview = byteArrayOf(header.size.toByte()) + header +
                                    if (mode == CargoFrameMode.COMMAND_WITH_DATA_STAGE) dataStage else ByteArray(0)
                            val first24 = wirePreview.take(minOf(24, wirePreview.size)).toByteArray()
                            Log.i(
                                TAG,
                                "RFCOMM writeCargoCommand raw $operationName mode=$mode first ${first24.size}B: ${first24.toHexString()}"
                            )

                            CargoFraming.parseStatusPacket(currentInp, timeoutMs = timeoutMs)
                        } catch (e: Exception) {
                            if (watchdog.hasTimedOut()) {
                                val phaseStr = if (writePhase) "Write" else "Read"
                                throw SocketTimeoutException("$phaseStr deadline of ${timeoutMs}ms exceeded; transport closed by watchdog: ${e.message}")
                            }
                            throw e
                        }
                    }
                    Log.i(
                        TAG,
                        "RFCOMM raw $operationName: got status 0x%08X".format(statusCode)
                    )

                    val isError = (statusCode.toLong() and 0x80000000L) != 0L
                    if (!isError) {
                        val success = CommandResult.Success("Success (0x%08X)".format(statusCode))
                        Log.i(TAG, "RFCOMM raw $operationName success (status 0x%08X)".format(statusCode))
                        mainHandler.post { callback.onCommandResult(operationName, success) }
                        return success
                    } else {
                        val failure = CommandResult.Failure(decodeBandStatus(statusCode))
                        Log.w(TAG, "RFCOMM raw $operationName status error: 0x%08X".format(statusCode))
                        mainHandler.post { callback.onCommandResult(operationName, failure) }
                        return failure
                    }
                } catch (e: Exception) {
                    val isTimeout = e is SocketTimeoutException
                    val outcomeUnknown = writeStarted && (mode == CargoFrameMode.COMMAND_WITH_DATA_STAGE || isKnownMutationName(operationName))
                    val errType = if (isTimeout) "timeout" else "IO exception"
                    Log.e(TAG, "RFCOMM raw $errType for $operationName: ${e.message} (writeStarted=$writeStarted, outcomeUnknown=$outcomeUnknown, isStripSyncActive=$isStripSyncActive).")
                    val shouldDisconnect = !isStripSyncActive
                    if (shouldDisconnect) {
                        Log.w(TAG, "Invalidating RFCOMM session due to unrecoverable transport error in raw $operationName")
                        setConnectionState(if (outcomeUnknown) BandConnectionState.RECONCILING else BandConnectionState.RECOVERING)
                        disconnect(keepBondReceiver = true)
                    } else {
                        try { rfcommIn?.close() } catch (_: Exception) {}
                        try { rfcommOut?.close() } catch (_: Exception) {}
                        try { rfcommSocket?.close() } catch (_: Exception) {}
                        rfcommIn = null
                        rfcommOut = null
                        rfcommSocket = null
                        isRfcommConnected = false
                    }
                    val failure = CommandResult.Failure(
                        error = "${if (isTimeout) "Timeout: " else "IO error: "}${e.message}${if (shouldDisconnect) "; RFCOMM session invalidated" else ""}",
                        outcomeUnknown = outcomeUnknown
                    )
                    mainHandler.post { callback.onCommandResult(operationName, failure) }
                    failure
                } finally {
                    lastRfcommCommandEndTimeMs = SystemClock.elapsedRealtime()
                }
            }

        return result
    }

    internal fun executeRfcommRawBytes(
        bytes: ByteArray,
        operationName: String,
        onResult: ((CommandResult) -> Unit)? = null,
        timeoutMs: Long = 15000L
    ) {
        commandExecutor.execute {
            val result = executeRfcommRawBytesSync(bytes, operationName, timeoutMs)
            onResult?.let { mainHandler.post { it(result) } }
        }
    }

    // ── BLE Scan Callback ────────────────────────────────────────────────

    @Volatile
    private var filterBandsOnly: Boolean = true

    private val scanCallback = object : ScanCallback() {
        override fun onScanResult(callbackType: Int, result: ScanResult) {
            val deviceName = try { result.device.name } catch (_: SecurityException) { null } ?: result.scanRecord?.deviceName
            val serviceUuids = result.scanRecord?.serviceUuids?.map { it.uuid } ?: emptyList()
            val isBandName = isBandDevice(result.device) || isBandDevice(deviceName, result.device.address)
            val hasBandService = serviceUuids.contains(BandUUIDs.COMMAND_SERVICE) ||
                    serviceUuids.contains(BandUUIDs.PUSH_SERVICE) ||
                    serviceUuids.contains(BandUUIDs.PUSH2_SERVICE)
            val likelyBand = isBandName || hasBandService

            if (likelyBand || !filterBandsOnly) {
                val band = DiscoveredBand(
                    device = result.device,
                    name = deviceName?.takeIf { it.isNotBlank() } ?: if (likelyBand) "MSFT Band" else "Bluetooth Device",
                    address = result.device.address,
                    rssi = result.rssi,
                    isBonded = try { result.device.bondState == BluetoothDevice.BOND_BONDED } catch (_: SecurityException) { false },
                    isLikelyBand = likelyBand
                )
                Log.i(TAG, "BLE Discovered ${if (likelyBand) "Band" else "Device"}: ${result.device.address} (${band.name})")
                mainHandler.post { callback.onDeviceDiscovered(band) }
            }
        }

        override fun onScanFailed(errorCode: Int) {
            Log.e(TAG, "BLE scan failed: error $errorCode")
            mainHandler.post {
                callback.onScanStopped()
                callback.onConnectionFailed("BLE scan failed: error $errorCode")
            }
        }
    }

    // ── Classic Bluetooth Discovery ──────────────────────────────────────

    private var isClassicDiscoveryRegistered = false

    /**
     * BroadcastReceiver for classic Bluetooth device discovery.
     * The Band 2 in OOBE mode primarily advertises via classic Bluetooth,
     * not BLE, so we need this to find it during initial setup.
     */
    private val classicDiscoveryReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            when (intent.action) {
                BluetoothDevice.ACTION_FOUND -> {
                    val device = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                        intent.getParcelableExtra(BluetoothDevice.EXTRA_DEVICE, BluetoothDevice::class.java)
                    } else {
                        @Suppress("DEPRECATION")
                        intent.getParcelableExtra(BluetoothDevice.EXTRA_DEVICE)
                    }
                    val rssi = intent.getShortExtra(BluetoothDevice.EXTRA_RSSI, Short.MIN_VALUE).toInt()
                    val deviceName = try {
                        device?.name
                    } catch (e: SecurityException) {
                        null
                    }

                    val likelyBand = device != null && (isBandDevice(device) || isBandDevice(deviceName, device.address))
                    if (device != null && (likelyBand || !filterBandsOnly)) {
                        val band = DiscoveredBand(
                            device = device,
                            name = deviceName?.takeIf { it.isNotBlank() } ?: if (likelyBand) "Microsoft Band" else "Bluetooth Device",
                            address = device.address,
                            rssi = rssi,
                            isBonded = try { device.bondState == BluetoothDevice.BOND_BONDED } catch (_: SecurityException) { false },
                            isLikelyBand = likelyBand
                        )
                        Log.i(TAG, "Classic BT Discovered ${if (likelyBand) "Band" else "Device"}: ${device.address} (${band.name})")
                        mainHandler.post { callback.onDeviceDiscovered(band) }
                    }
                }

                BluetoothAdapter.ACTION_DISCOVERY_FINISHED -> {
                    Log.i(TAG, "Classic BT discovery finished")
                }
            }
        }
    }

    private fun registerClassicDiscoveryReceiver() {
        if (!isClassicDiscoveryRegistered) {
            val filter = IntentFilter().apply {
                addAction(BluetoothDevice.ACTION_FOUND)
                addAction(BluetoothAdapter.ACTION_DISCOVERY_FINISHED)
            }
            ContextCompat.registerReceiver(context, classicDiscoveryReceiver, filter, ContextCompat.RECEIVER_EXPORTED)
            isClassicDiscoveryRegistered = true
        }
    }

    private fun unregisterClassicDiscoveryReceiver() {
        if (isClassicDiscoveryRegistered) {
            try {
                context.unregisterReceiver(classicDiscoveryReceiver)
            } catch (e: Exception) {
                Log.w(TAG, "Exception unregistering classic discovery receiver: ${e.message}")
            }
            isClassicDiscoveryRegistered = false
        }
    }

    // ── Combined Scan Start/Stop ─────────────────────────────────────────

    fun startScanning(filterBandsOnly: Boolean = true) {
        if (!adapter.isEnabled) {
            callback.onConnectionFailed("Bluetooth is disabled")
            return
        }
        this.filterBandsOnly = filterBandsOnly
        stopScan()
        registerBondReceiver()

        // Emit any bonded devices immediately
        val bonded = getBondedBands(filterBandsOnly = filterBandsOnly)
        bonded.forEach { band ->
            Log.i(TAG, "Bonded Band found: ${band.name} (${band.address})")
            mainHandler.post { callback.onDeviceDiscovered(band) }
        }

        // Start BLE scan
        scanner = adapter.bluetoothLeScanner
        if (scanner != null) {
            try {
                scanner?.startScan(
                    null,
                    ScanSettings.Builder()
                        .setScanMode(ScanSettings.SCAN_MODE_LOW_LATENCY)
                        .build(),
                    scanCallback
                )
                Log.i(TAG, "BLE scan started")
            } catch (e: SecurityException) {
                Log.e(TAG, "SecurityException starting BLE scan: ${e.message}")
            }
        } else {
            Log.w(TAG, "BLE Scanner unavailable — will rely on classic discovery")
        }

        // Start classic Bluetooth discovery (finds Band in OOBE mode)
        registerClassicDiscoveryReceiver()
        try {
            if (adapter.isDiscovering) {
                adapter.cancelDiscovery()
            }
            val started = adapter.startDiscovery()
            Log.i(TAG, "Classic BT discovery started: $started")
        } catch (e: SecurityException) {
            Log.w(TAG, "SecurityException starting classic discovery: ${e.message}")
        }

        mainHandler.post { callback.onScanStarted() }

        // Auto-stop after timeout
        mainHandler.postDelayed({
            if (!isConnected) {
                stopScan()
                mainHandler.post { callback.onScanStopped() }
            }
        }, SCAN_TIMEOUT_MS)
    }

    fun stopScan() {
        // Stop BLE scan
        try {
            scanner?.stopScan(scanCallback)
        } catch (_: SecurityException) {
            Log.w(TAG, "Bluetooth scan permission revoked")
        } catch (e: Exception) {
            Log.w(TAG, "Exception stopping BLE scan: ${e.message}")
        }
        scanner = null

        // Stop classic Bluetooth discovery
        try {
            if (adapter.isDiscovering) {
                adapter.cancelDiscovery()
            }
        } catch (e: SecurityException) {
            Log.w(TAG, "SecurityException stopping classic discovery: ${e.message}")
        }
        unregisterClassicDiscoveryReceiver()
    }

    // ── GATT Callback ─────────────────────────────────────────────────────

    private val gattCallback = object : BluetoothGattCallback() {

        override fun onConnectionStateChange(gatt: BluetoothGatt, status: Int, newState: Int) {
            when (newState) {
                BluetoothProfile.STATE_CONNECTED -> {
                    Log.i(TAG, "GATT connected — requesting MTU and discovering services")
                    // Do not advertise a logical connection merely because the BLE link is up.
                    // RFCOMM is the authoritative Cargo transport for Band tile operations.
                    if (isRfcommConnected) {
                        Log.i(TAG, "Ignoring GATT connected state because RFCOMM transport is already authoritative")
                    }
                    // Request max MTU for Zippy transfers. Fall back to discovering services if requestMtu fails.
                    if (!try { gatt.requestMtu(512) } catch (_: SecurityException) { false }) {
                        Log.w(TAG, "requestMtu returned false, discovering services directly")
                        discoverServicesSafely(gatt)
                    }
                }

                BluetoothProfile.STATE_DISCONNECTED -> {
                    val wasConn = isConnected
                    // A stale/auxiliary GATT disconnect must not tear down an otherwise healthy
                    // RFCOMM Cargo session. Only publish logical disconnect when both transports are down.
                    if (!isRfcommConnected) {
                        connectionInProgress = false
                        connectionAttemptStartMs = 0L
                        isConnected = false
                        if (this@Band2BleClient.gatt === gatt) {
                            this@Band2BleClient.gatt = null
                        }
                        try { gatt.close() } catch (_: SecurityException) { Log.w(TAG, "Bluetooth access revoked during cleanup") } catch (_: Exception) {}
                        setConnectionState(BandConnectionState.DISCONNECTED)
                        pendingCommands.values.forEach { it(CommandResult.Failure("Disconnected")) }
                        pendingCommands.clear()
                        if (::zippyManager.isInitialized) zippyManager.reset()
                    }
                    if (wasConn && !isRfcommConnected) {
                        mainHandler.post { callback.onDisconnected() }
                    }
                }
            }
        }

        override fun onMtuChanged(gatt: BluetoothGatt, mtu: Int, status: Int) {
            Log.i(TAG, "MTU changed to $mtu (status $status)")
            if (status == BluetoothGatt.GATT_SUCCESS && ::zippyManager.isInitialized) {
                zippyManager.setMtu(mtu)
            }
            discoverServicesSafely(gatt)
        }

        override fun onServicesDiscovered(gatt: BluetoothGatt, status: Int) {
            if (status != BluetoothGatt.GATT_SUCCESS) {
                connectionInProgress = false
                if (!isRfcommConnected) isConnected = false
                mainHandler.post {
                    callback.onConnectionFailed("Service discovery failed: $status")
                }
                return
            }

            if (!isRfcommConnected) {
                isConnected = true
                connectionInProgress = false
                setConnectionState(BandConnectionState.DEGRADED)
            }

            zippyManager = ZippyProtocolManager(
                gatt,
                onResponseComplete = { data -> handleCommandResponse(data) },
                onError = { err -> mainHandler.post { callback.onError(err) } }
            )
            zippyManager.discoverCharacteristics(gatt)
            zippyManager.setMtu(20) // Default until negotiated

            commandChar = findWritableChar(gatt, BandUUIDs.COMMAND_SERVICE)
            pushChar = findNotifiableChar(gatt, BandUUIDs.PUSH_SERVICE)
                ?: findNotifiableChar(gatt, BandUUIDs.PUSH2_SERVICE)

            mainHandler.post { callback.onConnected(gatt.device.address) }

            enqueueDeviceInfoReads(gatt)
            enqueueBatteryRead(gatt)
            enqueueBatterySubscribe(gatt)
            enqueueAllSubscriptions(gatt)

            if (zippyManager.maxAlignedChar != null) {
                enqueue {
                    val started = try { gatt.readCharacteristic(zippyManager.maxAlignedChar) }
                    catch (_: SecurityException) { false }
                    if (!started) {
                        opInProgress = false
                        processNext()
                    }
                }
            }

            processNext()
        }

        @Deprecated("Deprecated in Java")
        @Suppress("DEPRECATION")
        override fun onCharacteristicRead(
            gatt: BluetoothGatt, char: BluetoothGattCharacteristic, status: Int
        ) {
            try {
                if (status == BluetoothGatt.GATT_SUCCESS) {
                    char.value?.let { dispatch(char.uuid, it) }
                } else {
                    Log.w(TAG, "Characteristic read failed for ${char.uuid}: $status")
                }
            } finally {
                mainHandler.post {
                    opInProgress = false
                    processNext()
                }
            }
        }

        override fun onCharacteristicWrite(
            gatt: BluetoothGatt, char: BluetoothGattCharacteristic, status: Int
        ) {
            try {
                if (status != BluetoothGatt.GATT_SUCCESS) {
                    Log.w(TAG, "Characteristic write failed for ${char.uuid}: $status")
                }
            } finally {
                mainHandler.post {
                    opInProgress = false
                    processNext()
                }
            }
        }

        @Deprecated("Deprecated in Java")
        @Suppress("DEPRECATION")
        override fun onCharacteristicChanged(
            gatt: BluetoothGatt, char: BluetoothGattCharacteristic
        ) {
            char.value?.let { dispatch(char.uuid, it) }
        }

        override fun onCharacteristicChanged(
            gatt: BluetoothGatt, char: BluetoothGattCharacteristic, value: ByteArray
        ) {
            dispatch(char.uuid, value)
        }

        override fun onDescriptorWrite(
            gatt: BluetoothGatt, desc: BluetoothGattDescriptor, status: Int
        ) {
            try {
                if (status != BluetoothGatt.GATT_SUCCESS) {
                    Log.w(TAG, "Descriptor write failed for ${desc.characteristic.uuid}")
                }
            } finally {
                mainHandler.post {
                    opInProgress = false
                    processNext()
                }
            }
        }
    }

    private fun dispatch(uuid: UUID, data: ByteArray) {
        if (::zippyManager.isInitialized && zippyManager.handleNotification(uuid, data)) {
            return
        }

        when (uuid) {
            BandUUIDs.FIRMWARE_REVISION -> {
                // Do not let BLE GATT Device Info overwrite the authoritative RFCOMM App version
                if (fwVersion.isBlank()) {
                    fwVersion = parseVersionString(data)
                    maybeEmitDeviceInfo()
                }
            }

            BandUUIDs.HARDWARE_REVISION -> {
                hwVersion = parseVersionString(data)
                maybeEmitDeviceInfo()
            }

            BandUUIDs.MANUFACTURER_NAME -> {
                mfrName = parseVersionString(data)
                maybeEmitDeviceInfo()
            }

            BandUUIDs.BATTERY_LEVEL -> {
                if (data.isNotEmpty()) {
                    val pct = (data[0].toInt() and 0xFF).coerceIn(0, 100)
                    mainHandler.post { callback.onBatteryInfo(BatteryInfo(pct)) }
                }
            }

            BandUUIDs.ZIPPY_MAX_ALIGNED -> {
                zippyManager.onMaxAlignedRead(data)
            }

            BandUUIDs.PUSH2_DATA,
            BandUUIDs.PUSH_SERVICE -> {
                // First check if it's a command response
                if (data.size >= 4) {
                    val magic = (data[0].toInt() and 0xFF) or ((data[1].toInt() and 0xFF) shl 8)
                    if (magic == CommandPacketHeader.MAGIC.toInt()) {
                        handleCommandResponse(data)
                        return
                    }
                }

                // Next check if it's a sensor push packet
                val sensorData = SensorReadingParser.parse(data)
                if (sensorData != null) {
                    handleSensorReading(sensorData.first, sensorData.second)
                    return
                }
                if (data.isNotEmpty()) {
                    val pushType = PushServicePacketType.fromCode(data[0].toInt() and 0xFF)
                    if (pushType == PushServicePacketType.DismissCall) {
                        Log.i(TAG, "Call dismissed by user on the Band wrist interface")
                        mainHandler.post { callback.onCallDismissed() }
                        return
                    } else if (pushType == PushServicePacketType.StrappEvent) {
                        val event = BandTileInstaller.parseTileEvent(data, offset = 6)
                            ?: BandTileInstaller.parseTileEvent(data, offset = 4)
                            ?: BandTileInstaller.parseTileEvent(data, offset = 0)
                        if (event != null) {
                            Log.i(TAG, "BLE Push: Tile Event ${event.eventType} on '${event.tileName}' (elementId=${event.elementId})")
                            mainHandler.post { callback.onTileEvent(event) }
                            return
                        }
                    } else if (pushType == PushServicePacketType.VoicePacketBegin) {
                        synchronized(voiceAudioBuffer) { voiceAudioBuffer.reset() }
                        mainHandler.post { callback.onVoiceRecordingStarted() }
                        return
                    } else if (pushType == PushServicePacketType.VoicePacketData) {
                        val chunk = if (data.size > 6) data.copyOfRange(6, data.size) else ByteArray(0)
                        if (chunk.isNotEmpty()) {
                            synchronized(voiceAudioBuffer) { voiceAudioBuffer.write(chunk) }
                            mainHandler.post { callback.onVoiceRecordingData(chunk) }
                        }
                        return
                    } else if (pushType == PushServicePacketType.VoicePacketEnd) {
                        val audio = synchronized(voiceAudioBuffer) {
                            val b = voiceAudioBuffer.toByteArray()
                            voiceAudioBuffer.reset()
                            b
                        }
                        mainHandler.post { callback.onVoiceRecordingCompleted(audio) }
                        return
                    } else if (pushType == PushServicePacketType.VoicePacketCancel) {
                        synchronized(voiceAudioBuffer) { voiceAudioBuffer.reset() }
                        mainHandler.post { callback.onVoiceRecordingCancelled() }
                        return
                    }
                }
                Log.i(TAG, "Unknown push data: ${data.toHexString()}")
            }

            else -> {
                Log.i(TAG, "UNK $uuid: ${data.toHexString()}")
                mainHandler.post { callback.onUnknownCharacteristic(uuid, data) }
            }
        }
    }

    private fun handleSensorReading(sensor: BandSensor, reading: Any) {
        val now = System.currentTimeMillis()
        val attempt = connectionAttemptId
        fun postWellnessUpdate(update: () -> Unit) {
            mainHandler.post { if (attempt == connectionAttemptId && isConnected) update() }
        }
        if (sensor != BandSensor.PedometerWithDailyValues && sensor != BandSensor.Pedometer) {
            Log.v(TAG, "handleSensorReading: sensor=$sensor reading=$reading")
        } else {
            Log.d(TAG, "Pedometer reading: $reading")
        }
        when (reading) {
            is BatteryInfo -> {
                latestBatteryPercent = reading.percent
                pendingBatteryInfo = reading
                pendingBatteryLatch?.countDown()
                mainHandler.post { callback.onBatteryInfo(reading) }
            }
            is HeartRateReading -> mainHandler.post { callback.onHeartRateUpdate(reading) }
            is AccelReading -> {
                if (now - lastAccelEmit >= 250) {
                    lastAccelEmit = now
                    mainHandler.post { callback.onAccelerometerUpdate(reading) }
                }
            }

            is GyroReading -> {
                if (now - lastGyroEmit >= 250) {
                    lastGyroEmit = now
                    mainHandler.post { callback.onGyroscopeUpdate(reading) }
                }
            }

            is Pair<*, *> -> { // Accel + Gyro combo
                if (reading.first is AccelReading && reading.second is GyroReading) {
                    if (now - lastAccelEmit >= 250) {
                        lastAccelEmit = now
                        lastGyroEmit = now
                        mainHandler.post {
                            callback.onAccelerometerUpdate(reading.first as AccelReading)
                            callback.onGyroscopeUpdate(reading.second as GyroReading)
                        }
                    }
                }
            }

            is StepReading -> {
                pendingStepInfo = reading
                pendingStepLatch?.countDown()
                postWellnessUpdate { callback.onStepCountUpdate(reading) }
                if (pendingStepSnapshotCallbacks.isNotEmpty()) {
                    val callbacks = pendingStepSnapshotCallbacks.toList()
                    pendingStepSnapshotCallbacks.clear()
                    mainHandler.post {
                        callbacks.forEach { it(reading) }
                    }
                }
            }
            is SkinTempReading -> mainHandler.post { callback.onSkinTempUpdate(reading) }
            is GsrReading -> mainHandler.post { callback.onGsrUpdate(reading) }
            is UVReading -> mainHandler.post { callback.onUVUpdate(reading) }
            is AmbientLightReading -> mainHandler.post { callback.onAmbientLightUpdate(reading) }
            is RRIntervalReading -> mainHandler.post { callback.onRRIntervalUpdate(reading) }
            is BarometerReading -> mainHandler.post { callback.onBarometerUpdate(reading) }
            is DistanceReading -> postWellnessUpdate { callback.onDistanceUpdate(reading) }
            is ElevationReading -> postWellnessUpdate { callback.onElevationUpdate(reading) }
            is CaloriesReading -> postWellnessUpdate { callback.onCaloriesUpdate(reading) }
            is DeviceContactReading -> {
                pendingContactInfo = reading
                pendingContactLatch?.countDown()
                mainHandler.post {
                    callback.onDeviceContactUpdate(reading.isWorn)
                    callback.onDeviceContactReadingUpdate(reading)
                }
            }

            is Boolean -> {
                if (sensor == BandSensor.DeviceContact) {
                    mainHandler.post { callback.onDeviceContactUpdate(reading) }
                }
            }
        }
    }

    private fun handleCommandResponse(data: ByteArray) {
        if (data.size < 4) return
        val packet = CommandPacket.fromBytes(data) ?: return
        val command = BandCommands.find(packet.facility, packet.code)

        if (command != null) {
            Log.i(TAG, "CMD RESP ${command.name}: ${packet.arguments.toHexString()}")
            val result = try {
                val value = command.responseParser(packet.arguments)
                CommandResult.Success(value)
            } catch (e: Exception) {
                Log.w(TAG, "Parse error for ${command.name}", e)
                CommandResult.RawBytes(packet.arguments)
            }

            pendingCommands.remove(command.name)?.let { continuation ->
                mainHandler.post { continuation(result) }
            }
            mainHandler.post { callback.onCommandResult(command.name, result) }
        } else {
            Log.i(
                TAG, "UNK CMD ${packet.facility.name} code=${packet.code} " +
                        "tx=${packet.transferless} len=${packet.dataLength}: " +
                        packet.arguments.toHexString()
            )
        }
    }

    private fun parseVersionString(data: ByteArray): String =
        String(data, Charsets.UTF_8).trimEnd('\u0000')

    private fun maybeEmitDeviceInfo() {
        if (fwVersion.isNotEmpty() && hwVersion.isNotEmpty()) {
            mainHandler.post {
                callback.onDeviceInfo(DeviceInfo(fwVersion, hwVersion, mfrName, bandClass))
            }
        }
    }

    private fun enqueue(op: () -> Unit) {
        mainHandler.post {
            opQueue.addLast(op)
            processNext()
        }
    }

    private fun processNext() {
        if (opInProgress || opQueue.isEmpty()) return
        opInProgress = true
        val op = opQueue.removeFirst()
        mainHandler.postDelayed({
            try {
                op()
            } catch (_: SecurityException) {
                opQueue.clear()
                opInProgress = false
                if (::zippyManager.isInitialized) zippyManager.reset()
                val pending = pendingCommands.values.toList()
                pendingCommands.clear()
                pending.forEach { it(CommandResult.Failure("Bluetooth permission revoked")) }
                callback.onError("Grant Nearby devices access to resume Bluetooth operations.")
            }
        }, GATT_OP_DELAY_MS)
    }

    private fun enqueueDeviceInfoReads(gatt: BluetoothGatt) {
        val svc = gatt.getService(BandUUIDs.DEVICE_INFORMATION) ?: return
        listOf(
            BandUUIDs.FIRMWARE_REVISION,
            BandUUIDs.HARDWARE_REVISION,
            BandUUIDs.MANUFACTURER_NAME
        ).mapNotNull { svc.getCharacteristic(it) }
            .forEach { char ->
                enqueue {
                    val started = try { gatt.readCharacteristic(char) } catch (_: SecurityException) { false }
                    if (!started) {
                        Log.w(TAG, "Failed to start characteristic read for ${char.uuid}")
                        opInProgress = false
                        processNext()
                    }
                }
            }
    }

    private fun enqueueBatteryRead(gatt: BluetoothGatt) {
        val char = gatt.getService(BandUUIDs.BATTERY_SERVICE)
            ?.getCharacteristic(BandUUIDs.BATTERY_LEVEL) ?: return
        enqueue {
            val started = try { gatt.readCharacteristic(char) } catch (_: SecurityException) { false }
            if (!started) {
                Log.w(TAG, "Failed to start battery level read")
                opInProgress = false
                processNext()
            }
        }
    }

    private fun enqueueBatterySubscribe(gatt: BluetoothGatt) {
        val char = gatt.getService(BandUUIDs.BATTERY_SERVICE)
            ?.getCharacteristic(BandUUIDs.BATTERY_LEVEL) ?: return
        enqueueSubscribe(gatt, char)
    }

    private fun enqueueAllSubscriptions(gatt: BluetoothGatt) {
        val toSubscribe = mutableListOf<BluetoothGattCharacteristic>()

        // Push and command services
        listOf(
            BandUUIDs.PUSH_SERVICE,
            BandUUIDs.PUSH2_SERVICE,
            BandUUIDs.COMMAND_SERVICE,
            BandUUIDs.INPUT_ONLY_SERVICE
        ).forEach { svcUuid ->
            gatt.getService(svcUuid)?.characteristics
                ?.filter { c ->
                    c.properties and (BluetoothGattCharacteristic.PROPERTY_NOTIFY or
                            BluetoothGattCharacteristic.PROPERTY_INDICATE) != 0
                }?.let { toSubscribe.addAll(it) }
        }

        // Zippy protocol
        if (::zippyManager.isInitialized) {
            toSubscribe.addAll(zippyManager.getNotifiableCharacteristics())
        }

        // De-duplicate in case of overlap
        toSubscribe.distinctBy { it.uuid }.forEach { char ->
            enqueueSubscribe(gatt, char)
        }
    }

    private fun enqueueSubscribe(gatt: BluetoothGatt, char: BluetoothGattCharacteristic) {
        enqueue {
            val enabled = try { gatt.setCharacteristicNotification(char, true) }
            catch (_: SecurityException) { false }
            if (!enabled) {
                opInProgress = false
                processNext()
                return@enqueue
            }
            val cccd = char.getDescriptor(BandUUIDs.CCCD)
            if (cccd != null) {
                @Suppress("DEPRECATION")
                val started = run {
                    cccd.value = BluetoothGattDescriptor.ENABLE_NOTIFICATION_VALUE
                    try { gatt.writeDescriptor(cccd) } catch (_: SecurityException) { false }
                }
                if (!started) {
                    Log.w(TAG, "Failed to start descriptor write for ${char.uuid}")
                    opInProgress = false
                    processNext()
                }
            } else {
                opInProgress = false
                processNext()
            }
        }
    }

    private fun findWritableChar(gatt: BluetoothGatt, serviceUuid: UUID): BluetoothGattCharacteristic? {
        return gatt.getService(serviceUuid)?.characteristics?.find { c ->
            (c.properties and (BluetoothGattCharacteristic.PROPERTY_WRITE or
                    BluetoothGattCharacteristic.PROPERTY_WRITE_NO_RESPONSE)) != 0
        }
    }

    private fun findNotifiableChar(gatt: BluetoothGatt, serviceUuid: UUID): BluetoothGattCharacteristic? {
        return gatt.getService(serviceUuid)?.characteristics?.find { c ->
            (c.properties and (BluetoothGattCharacteristic.PROPERTY_NOTIFY or
                    BluetoothGattCharacteristic.PROPERTY_INDICATE)) != 0
        }
    }
}
