/**
 * Microsoft Band 2 — All BLE UUIDs (Consolidated)
 * ===============================================
 * Sources:
 *   - Gadgetbridge PR #2746 (ITCactus/MsftBandConstants.java)  ← user's original
 *   - msband-py: src/msband/protocol/zippy.py                   ← Zippy protocol
 *   - msband-py: src/msband/static/__init__.py                  ← push services
 *
 * Structure:
 *   COMMAND_SERVICE  = Zippy protocol service (write commands here)
 *   PUSH_SERVICE     = PUSH legacy service (notifications)
 *   PUSH2_SERVICE   = PUSH v2 service (notifications, Band 2 BLE)
 *   INPUT_ONLY_SERVICE = Input-only characteristic service
 *   Standard GATT   = Device Info, Battery (same across all BLE devices)
 *   Zippy protocol  = Framing, lock, buffer management
 *   Sensor UUIDs   = Heart rate, accelerometer, etc. (discovered)
 */
package com.shiro.reband

import java.util.UUID


/**
 * All Band 2 BLE service and characteristic UUIDs.
 *
 * Naming convention:
 *   SERVICE  = full service UUID
 *   *_SVC   = alias for SERVICE (shorter)
 *   *_CHAR  = characteristic UUID
 *   _CCCD   = Client Characteristic Configuration Descriptor (for notifications)
 */
object BandUUIDs {

    // =========================================================================
    // CLASSIC BLUETOOTH RFCOMM / SPP PROTOCOL UUIDs (Used on Android)
    // =========================================================================

    /**
     * Primary RFCOMM SPP protocol UUID for Microsoft Band 1 & 2 on Android.
     * Decompiled from official Microsoft Health Android app (CargoBluetoothProtocolConnection.NORMAL_PROTOCOL_UUID).
     */
    val CARGO_BLUETOOTH_PROTOCOL: UUID = UUID.fromString("A502CA97-2BA5-413C-A4E0-13804E47B38F")

    /**
     * Secondary/legacy RFCOMM protocol UUID (protocol 601).
     */
    val CARGO_BLUETOOTH_PROTOCOL_601: UUID = UUID.fromString("8FB3474E-8013-E0A4-3C41-A52B97CA02A5")

    /**
     * Standard Bluetooth Serial Port Profile (SPP) UUID.
     */
    val STANDARD_SPP: UUID = UUID.fromString("00001101-0000-1000-8000-00805F9B34FB")

    /**
     * Secondary RFCOMM protocol UUID for push notifications / event streaming.
     * Decompiled from official Microsoft Health Android app (CargoBluetoothPushConnection.PUSH_PROTOCOL_UUID).
     */
    val CARGO_BLUETOOTH_PUSH: UUID = UUID.fromString("C742E1A2-6320-5ABC-9643-D206C677E580")

    // =========================================================================
    // PRIMARY BLE SERVICES
    // =========================================================================

    /**
     * COMMAND_SERVICE — Zippy protocol service.
     * This is the main write target for commands.
     * Contains: RX1/RX2 (write), TX1/TX2 (notify), CONTROL, LOCK, etc.
     *
     * msband-py: ZIPPY_SERVICE
     */
    val COMMAND_SERVICE: UUID = UUID.fromString("a502ca98-2ba5-413c-a4e0-13804e47b38f")

    /**
     * PUSH_SERVICE — Legacy push notification service (Band 1 era).
     * One-way notifications from Band to phone.
     *
     * msband-py: PUSH_SERVICE
     */
    val PUSH_SERVICE: UUID = UUID.fromString("0bad7fcc-2ee4-f1ac-439f-d7b2ba250294")

    /**
     * PUSH2_SERVICE — Modern push notification service for Band 2 in BLE mode.
     * Higher throughput than the legacy PUSH_SERVICE.
     *
     * msband-py: PUSH2_SERVICE
     */
    val PUSH2_SERVICE: UUID = UUID.fromString("d8895bfd-0461-400d-bd52-dbe2a3c33021")

    /**
     * INPUT_ONLY_SERVICE — Read-only sensor input characteristics.
     * Contains sensor characteristics that don't need write access.
     */
    val INPUT_ONLY_SERVICE: UUID = UUID.fromString("0000feb2-0000-1000-8000-00805f9b34fb")


    // =========================================================================
    // ZIPPY PROTOCOL CHARACTERISTICS (within COMMAND_SERVICE)
    // =========================================================================

    // --- TX (Band → Phone) ---

    /** Primary TX notification characteristic */
    val ZIPPY_TX1: UUID = UUID.fromString("0534594a-a8e7-4b1a-a6b1-cd5243059a55")

    /** Secondary TX notification characteristic */
    val ZIPPY_TX2: UUID = UUID.fromString("0434594a-a8e7-4b1a-a6b1-cd5243059a54")

    /** TX control channel — write + notify (ACK/NAK, packet size) */
    val ZIPPY_TX_CONTROL: UUID = UUID.fromString("af04c4b2-892b-43be-b69c-5d13f2195391")

    /** TX buffer limit watermark characteristic */
    val ZIPPY_TX_BUFFER: UUID = UUID.fromString("8004c4b2-892b-43be-b69c-5d13f2195380")

    // --- RX (Phone → Band) ---

    /** Primary RX write characteristic (main command channel) */
    val ZIPPY_RX1: UUID = UUID.fromString("0734594a-a8e7-4b1a-a6b1-cd5243059a57")

    /** Secondary RX write characteristic */
    val ZIPPY_RX2: UUID = UUID.fromString("0634594a-a8e7-4b1a-a6b1-cd5243059a56")

    /** RX control channel — write + notify */
    val ZIPPY_RX_CONTROL: UUID = UUID.fromString("ae04c4b2-892b-43be-b69c-5d13f2195390")

    /** RX buffer status — read + notify */
    val ZIPPY_RX_BUFFER: UUID = UUID.fromString("7f04c4b2-892b-43be-b69c-5d13f2195379")

    // --- Utility ---

    /** Read max aligned transfer size — indicates optimal MTU for transfers */
    val ZIPPY_MAX_ALIGNED: UUID = UUID.fromString("4204c4b2-892b-43be-b69c-5d13f2195359")

    /** Error characteristic — Band reports protocol errors here */
    val ZIPPY_ERROR: UUID = UUID.fromString("d2a1e333-c56c-445c-a24d-4a4440c676f6")

    /** Lock characteristic — acquire/release exclusive command access */
    val ZIPPY_LOCK: UUID = UUID.fromString("2f8784ec-6a34-11b6-634d-b7369dce1c55")


    // =========================================================================
    // PUSH2 CHARACTERISTICS (within PUSH2_SERVICE)
    // =========================================================================

    /** Main data notification characteristic on PUSH2 service */
    val PUSH2_DATA: UUID = UUID.fromString("80B22CC2-8C79-CAA6-B341-3D0675F9859F")


    // =========================================================================
    // STANDARD BLUETOOTH GATT SERVICES
    // =========================================================================

    /** Device Information service (standard GATT 0x180A) */
    val DEVICE_INFORMATION: UUID = UUID.fromString("0000180a-0000-1000-8000-00805f9b34fb")

    /** Firmware Revision String characteristic (0x2A26) */
    val FIRMWARE_REVISION: UUID = UUID.fromString("00002a26-0000-1000-8000-00805f9b34fb")

    /** Hardware Revision String characteristic (0x2A27) */
    val HARDWARE_REVISION: UUID = UUID.fromString("00002a27-0000-1000-8000-00805f9b34fb")

    /** Manufacturer Name String characteristic (0x2A29) */
    val MANUFACTURER_NAME: UUID = UUID.fromString("00002a29-0000-1000-8000-00805f9b34fb")

    /** Battery Service (standard GATT 0x180F) */
    val BATTERY_SERVICE: UUID = UUID.fromString("0000180f-0000-1000-8000-00805f9b34fb")

    /** Battery Level characteristic (0x2A19) */
    val BATTERY_LEVEL: UUID = UUID.fromString("00002a19-0000-1000-8000-00805f9b34fb")


    // =========================================================================
    // DISCOVERED SENSOR CHARACTERISTICS
    // =========================================================================

    /**
     * Heart rate measurement characteristic.
     * Format: [Status] [Unknown] [BPM] [Pad×4]
     * Example: 03 1D 52 00 00 F3 0F → 82 bpm
     * Status 0x03 = sensor contact detected + HR value is valid
     */
    val HEART_RATE: UUID = UUID.fromString("1a3e8239-7b01-5892-ee4a-2fa822d1bd0a")

    /**
     * Accelerometer sensor characteristic.
     * Format: [Header] [X1][Y1][Z1] [X2][Y2][Z2] ...
     * Each axis: 16-bit signed little-endian, divide by 4096 for G-force.
     */
    val ACCELEROMETER: UUID = UUID.fromString("1a3e8239-7b01-5892-ee4a-2fa822d1bd00")

    /** Gyroscope sensor characteristic (same format as accelerometer) */
    val GYROSCOPE: UUID = UUID.fromString("1a3e8239-7b01-5892-ee4a-2fa822d1bd01")

    /**
     * Step count / pedometer delta characteristic.
     * Format: uint32 little-endian total step count.
     */
    val STEP_DELTA: UUID = UUID.fromString("1a3e8239-7b01-5892-ee4a-2fa822d1bd0c")

    /**
     * Skin temperature characteristic.
     * Format: varies — needs further discovery.
     */
    val SKIN_TEMP: UUID = UUID.fromString("1a3e8239-7b01-5892-ee4a-2fa822d1bd0d")


    // =========================================================================
    // DESCRIPTORS
    // =========================================================================

    /** Client Characteristic Configuration Descriptor — enables notifications */
    val CCCD: UUID = UUID.fromString("00002902-0000-1000-8000-00805f9b34fb")


    // =========================================================================
    // SCAN / PAIRING CONSTANTS
    // =========================================================================

    /** BLE device name must contain this substring */
    const val BLE_NAME_CONTAINS = "MSFT Band"

    /** BLE device name must end with this suffix */
    const val BLE_NAME_SUFFIX = " LE"

    /** Human-readable name for logging */
    const val DEVICE_NAME = "Microsoft Band 2"
}
