package com.shiro.reband

import android.app.Service
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Binder
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.IBinder
import android.os.Parcel
import android.os.RemoteCallbackList
import android.util.Log
import com.mydomain.bandhub.sdk.IHubControl
import com.mydomain.bandhub.sdk.IHubEventListener
import java.io.File
import java.util.UUID
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/**
 * AIDL IPC Gateway Service for external client applications (e.g., PokemonGame).
 *
 * Implements [IHubControl.Stub] to provide multi-client telemetry streaming and Section 9.1 tile event broadcasts.
 *
 * All BLE commands and subscriptions delegate to [BandBleService.instance.bleClient]
 * to maintain a single physical GATT/RFCOMM connection.
 */
class BandHubService : Service() {

    companion object {
        private const val TAG = "BandHubService"
        const val PERMISSION_ACCESS_BAND_API = "com.mydomain.bandhub.permission.ACCESS_BAND_API"
        const val ACTION_BIND_HUB_SERVICE = "com.mydomain.bandhub.action.BIND_HUB_SERVICE"
        const val ACTION_BIND_BAND_SERVICE = "com.microsoft.band.service.access.BIND_BAND_SERVICE"

        @Volatile
        var instance: BandHubService? = null
            private set
    }

    private val main = Handler(Looper.getMainLooper())
    private val listenerOwners = mutableMapOf<IBinder, Int>()
    private val sensorRequests = mutableMapOf<Int, MutableMap<BandSensor, Int>>()
    private val listeners = object : RemoteCallbackList<IHubEventListener>() {
        override fun onCallbackDied(callback: IHubEventListener, cookie: Any?) {
            main.post { releaseListener(callback.asBinder(), cookie as Int) }
        }
    }
    private var stepBaseline: Long? = null
    private val sleepArchive by lazy { SleepLogArchive(File(filesDir, "band_logger_archive")) }

    private fun <T> onMain(action: () -> T): T =
        runBlocking { withContext(Dispatchers.Main.immediate) { action() } }

    private data class CallerIdentity(
        val ownerId: UUID,
        val otherKnownOwners: Set<UUID>
    )

    private val ownerPrefs by lazy {
        getSharedPreferences("band_hub_tile_owners", MODE_PRIVATE)
    }

    @Suppress("DEPRECATION")
    private fun callingTileIdentity(): CallerIdentity? {
        val uid = Binder.getCallingUid()
        val packageName = packageManager.getPackagesForUid(uid)?.singleOrNull() ?: return null
        val certificates = try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                val info = packageManager.getPackageInfo(packageName, PackageManager.GET_SIGNING_CERTIFICATES)
                if (info.applicationInfo?.uid != uid) return null
                val signing = info.signingInfo ?: return null
                if (signing.hasMultipleSigners()) signing.apkContentsSigners.toList()
                else listOfNotNull(signing.signingCertificateHistory?.firstOrNull())
            } else {
                val info = packageManager.getPackageInfo(packageName, PackageManager.GET_SIGNATURES)
                if (info.applicationInfo?.uid != uid) return null
                info.signatures?.toList().orEmpty()
            }
        } catch (_: PackageManager.NameNotFoundException) {
            return null
        }
        val ownerId = BandHubLogic.tileOwnerId(packageName, certificates.map { it.toByteArray() }) ?: return null
        val key = "pkg:$packageName"
        if (ownerPrefs.getString(key, null) != ownerId.toString()) {
            ownerPrefs.edit().putString(key, ownerId.toString()).apply()
        }
        val otherKnownOwners = ownerPrefs.all.mapNotNull { (entryKey, value) ->
            if (!entryKey.startsWith("pkg:") || entryKey == key) return@mapNotNull null
            (value as? String)?.let { raw ->
                try { UUID.fromString(raw) } catch (_: IllegalArgumentException) { null }
            }
        }.toSet()
        return CallerIdentity(ownerId = ownerId, otherKnownOwners = otherKnownOwners)
    }

    private fun CommandResult.toTileResult(): Boolean {
        if (this is CommandResult.Failure && outcomeUnknown) {
            throw IllegalStateException("${IHubControl.ERROR_TILE_OUTCOME_UNKNOWN}: $error")
        }
        return this is CommandResult.Success
    }

    private fun releaseListener(listener: IBinder, uid: Int) {
        if (listenerOwners[listener] != uid) return
        listenerOwners.remove(listener)
        if (uid !in listenerOwners.values && sensorRequests.remove(uid) != null) {
            applySensorRequests()
        }
    }

    fun applySensorRequests() {
        val sensors = sensorRequests.values.flatMap { it.keys }.toSet()
        BandBleService.instance?.getBleClient()?.setHubSensorSubscriptions(sensors)
    }

    private val binder = object : IHubControl.Stub() {
        override fun onTransact(code: Int, data: Parcel, reply: Parcel?, flags: Int): Boolean {
            if (code in IBinder.FIRST_CALL_TRANSACTION..IBinder.LAST_CALL_TRANSACTION) {
                enforceCallingOrSelfPermission(PERMISSION_ACCESS_BAND_API, "BandHub access is required")
            }
            return super.onTransact(code, data, reply, flags)
        }

        override fun registerListener(listener: IHubEventListener?) {
            if (listener == null) return
            val uid = Binder.getCallingUid()
            onMain {
                val key = listener.asBinder()
                if (instance === this@BandHubService && key !in listenerOwners && listeners.register(listener, uid)) {
                    listenerOwners[key] = uid
                }
            }
        }

        override fun unregisterListener(listener: IHubEventListener?) {
            if (listener == null) return
            val uid = Binder.getCallingUid()
            onMain {
                val key = listener.asBinder()
                if (listenerOwners[key] == uid) {
                    listeners.unregister(listener)
                    releaseListener(key, uid)
                }
            }
        }

        override fun startSensorStream(sensorType: Int): Boolean {
            val uid = Binder.getCallingUid()
            return onMain {
                val sensor = BandHubLogic.sensorForId(sensorType) ?: return@onMain false
                if (uid !in listenerOwners.values ||
                    BandBleService.instance?.getBleClient()?.isReadyForTileOperations() != true) return@onMain false
                sensorRequests.getOrPut(uid) { mutableMapOf() }[sensor] = sensorType
                applySensorRequests()
                true
            }
        }

        override fun stopSensorStream(sensorType: Int): Boolean {
            val uid = Binder.getCallingUid()
            return onMain {
                val sensor = BandHubLogic.sensorForId(sensorType) ?: return@onMain false
                if (sensorRequests[uid]?.remove(sensor) == null) return@onMain false
                if (sensorRequests[uid]?.isEmpty() == true) sensorRequests.remove(uid)
                applySensorRequests()
                true
            }
        }

        override fun showPrompt(title: String, options: Array<String>): String =
            throw UnsupportedOperationException("Interactive wrist prompts are unavailable")

        override fun resolveInteraction(interactionId: String, result: String) {
            throw UnsupportedOperationException("Interactive wrist prompts are unavailable")
        }

        override fun isBandConnected(): Boolean {
            return BandBleService.instance?.getBleClient()?.isReadyForTileOperations() == true
        }

        override fun getBatteryPercentage(): Int {
            return BandBleService.instance?.getBleClient()?.latestBatteryPercent ?: -1
        }

        override fun getFirmwareVersion(): String {
            return BandBleService.instance?.getBleClient()?.firmwareVersion ?: ""
        }

        override fun getHardwareVersion(): String {
            return BandBleService.instance?.getBleClient()?.hardwareVersion ?: ""
        }

        override fun showDialog(title: String, body: String) {
            val client = BandBleService.instance?.getBleClient()
            if (client != null) {
                client.sendDialog(title, body)
            } else {
                Log.w(TAG, "showDialog called but Band is not connected")
            }
        }

        override fun sendMessage(tileUuid: String?, title: String, body: String, withDialog: Boolean) {
            val client = BandBleService.instance?.getBleClient() ?: return
            if (tileUuid.isNullOrBlank()) {
                if (withDialog) {
                    client.sendDialog(title, body)
                } else {
                    client.sendNotification(title, body)
                }
                return
            }
            val tileId = try { UUID.fromString(tileUuid) } catch (_: IllegalArgumentException) { return }
            val caller = callingTileIdentity() ?: return
            val args = if (withDialog) BandNotificationBuilder.dialogArgs(title, body, tileId)
            else BandNotificationBuilder.tileMessageArgs(title, body, tileId)
            client.sendOwnedHubTileMessage(tileId, caller.ownerId, args, caller.otherKnownOwners)
        }

        override fun vibrate(vibrationPatternId: Int) {
            val client = BandBleService.instance?.getBleClient()
            if (client != null) {
                client.playVibration(vibrationPatternId)
            } else {
                Log.w(TAG, "vibrate called but Band is not connected")
            }
        }

        override fun isTileInstalled(tileUuid: String?): Boolean {
            if (tileUuid.isNullOrBlank()) return false
            val client = BandBleService.instance?.getBleClient() ?: return false
            val targetUuid = try { UUID.fromString(tileUuid) } catch (_: Exception) { return false }
            var installed = false
            val latch = CountDownLatch(1)
            client.getInstalledTiles(withIcons = false) { tiles, success ->
                if (success) {
                    installed = tiles.any { it.tileId == targetUuid }
                }
                latch.countDown()
            }
            try {
                latch.await(5, TimeUnit.SECONDS)
            } catch (_: InterruptedException) {}
            return installed
        }

        override fun getRemainingTileCapacity(): Int {
            val client = BandBleService.instance?.getBleClient() ?: return 0
            var remaining = 0
            val latch = CountDownLatch(1)
            client.getInstalledTiles(withIcons = false) { tiles, success ->
                if (success) {
                    val max = if (client.maxTileCount > 0) client.maxTileCount else 15
                    remaining = (max - tiles.size).coerceAtLeast(0)
                }
                latch.countDown()
            }
            try {
                latch.await(5, TimeUnit.SECONDS)
            } catch (_: InterruptedException) {}
            return remaining
        }

        override fun removeTile(tileUuid: String?): Boolean {
            if (tileUuid.isNullOrBlank()) return false
            val client = BandBleService.instance?.getBleClient() ?: return false
            val targetUuid = try { UUID.fromString(tileUuid) } catch (_: Exception) { return false }
            val caller = callingTileIdentity() ?: return false
            return client.removeOwnedHubTileSync(targetUuid, caller.ownerId, caller.otherKnownOwners).toTileResult()
        }

        override fun setPageText(tileUuid: String?, pageUuid: String?, elementId: Int, text: String?): Boolean {
            if (tileUuid.isNullOrBlank() || pageUuid.isNullOrBlank() || text == null) return false
            val client = BandBleService.instance?.getBleClient() ?: return false
            val targetTile = try { UUID.fromString(tileUuid) } catch (_: Exception) { return false }
            val targetPage = try { UUID.fromString(pageUuid) } catch (_: Exception) { return false }
            val caller = callingTileIdentity() ?: return false
            val element = BandTileInstaller.PageElement.Text(elementId.toShort(), text)
            val packet = BandTileInstaller.buildSetPagesPacket(targetTile, targetPage, layoutIndex = 0, listOf(element))
            return client.runOwnedHubTileCommandSync(targetTile, caller.ownerId, caller.otherKnownOwners) {
                client.executeRfcommRawBytesSync(packet, "SetPages")
            }.toTileResult()
        }

        override fun installCustomTileWithIcons(
            tileUuid: String?,
            name: String?,
            layoutBlob: ByteArray?,
            rleIcons: ByteArray?
        ): Boolean {
            if (tileUuid.isNullOrBlank() || name.isNullOrBlank() || layoutBlob == null || rleIcons == null || rleIcons.isEmpty()) return false
            val client = BandBleService.instance?.getBleClient() ?: return false
            val targetUuid = try { UUID.fromString(tileUuid) } catch (_: Exception) { return false }
            val caller = callingTileIdentity() ?: return false
            val iconList = rleIcons.toListOfIconSlots()
            return client.installCustomTileWithIconsSync(
                targetUuid, caller.ownerId, name, layoutBlob, iconList, caller.otherKnownOwners
            ).toTileResult()
        }

        override fun setTileIcons(tileUuid: String?, rleIcons: ByteArray?): Boolean {
            if (tileUuid.isNullOrBlank() || rleIcons == null || rleIcons.isEmpty()) return false
            val client = BandBleService.instance?.getBleClient() ?: return false
            val targetUuid = try { UUID.fromString(tileUuid) } catch (_: Exception) { return false }
            val caller = callingTileIdentity() ?: return false

            val iconList = rleIcons.toListOfIconSlots()
            val regPayload = BandTileInstaller.buildDynamicAppRegistrationPayload(targetUuid, iconList)
            val cmd = CommandPacket(
                facility = Facility.ModuleFireballAppsManagement,
                code = 2, // DynamicApp_SetAppIcons
                transferless = false,
                dataLength = regPayload.size,
                arguments = ByteArray(0)
            )
            return client.runOwnedHubTileCommandSync(targetUuid, caller.ownerId, caller.otherKnownOwners) {
                client.executeRfcommRawBytesSync(cmd.toBytes() + regPayload, "DynamicApp_SetAppIcons")
            }.toTileResult()
        }

        override fun setTileLayout(tileUuid: String?, layoutIndex: Int, layoutBlob: ByteArray?): Boolean {
            if (tileUuid.isNullOrBlank() || layoutBlob == null) return false
            val client = BandBleService.instance?.getBleClient() ?: return false
            val targetUuid = try { UUID.fromString(tileUuid) } catch (_: Exception) { return false }
            val caller = callingTileIdentity() ?: return false

            val packet = BandTileInstaller.buildSetPageLayoutPacket(targetUuid, layoutIndex, layoutBlob)
            return client.runOwnedHubTileCommandSync(targetUuid, caller.ownerId, caller.otherKnownOwners) {
                client.executeRfcommRawBytesSync(packet, "DynamicPageLayout_Set")
            }.toTileResult()
        }

        override fun sendRawTileCommand(commandPacketWithPayload: ByteArray?): Boolean {
            if (commandPacketWithPayload == null) return false
            val tileId = BandHubLogic.rawTileCommandTarget(commandPacketWithPayload)
            if (tileId == null) {
                Log.w(TAG, "sendRawTileCommand rejected unsupported or malformed packet (${commandPacketWithPayload.size}B)")
                return false
            }
            val client = BandBleService.instance?.getBleClient() ?: return false
            val caller = callingTileIdentity()
            if (caller == null) {
                Log.w(TAG, "sendRawTileCommand rejected: unable to resolve calling tile owner for uid=${Binder.getCallingUid()}")
                return false
            }
            return client.runOwnedHubTileCommandSync(tileId, caller.ownerId, caller.otherKnownOwners) {
                client.executeRfcommRawBytesSync(commandPacketWithPayload, "RawTileCommand")
            }.toTileResult()
        }

        override fun getLatestSleepScore(): Int {
            val client = BandBleService.instance?.getBleClient()?.takeIf { it.isReadyForOperations() } ?: return -1
            val address = client.connectedDevice?.address ?: return -1
            return try {
                val sessions = AppDatabase.getDatabase(applicationContext).sleepDao()
                    .getSleepSessions(sleepArchive.deviceKeyFor(address))
                if (BandBleService.instance?.getBleClient() !== client || !client.isReadyForOperations() ||
                    client.connectedDevice?.address != address) return -1
                BandHubLogic.latestVerifiedSleepScore(sessions)
            } catch (e: Exception) {
                Log.w(TAG, "Failed to get latest sleep score", e)
                -1
            }
        }
    }

    override fun onCreate() {
        super.onCreate()
        instance = this
        Log.i(TAG, "BandHubService created")
    }

    override fun onDestroy() {
        super.onDestroy()
        listeners.kill()
        listenerOwners.clear()
        sensorRequests.clear()
        applySensorRequests()
        if (instance == this) {
            instance = null
        }
        Log.i(TAG, "BandHubService destroyed")
    }

    override fun onBind(intent: Intent?): IBinder? {
        Log.i(TAG, "Client binding with action: ${intent?.action}")
        return binder
    }

    // ── Telemetry Dispatch Helpers ──────────────────────────────────────────

    fun onHeartRateReceived(bpm: Int, quality: Int) {
        val bundle = Bundle().apply {
            putInt(BandHubLogic.KEY_HEART_RATE, bpm)
            putInt(BandHubLogic.KEY_HEART_RATE_QUALITY, quality)
        }
        dispatchSensorData(16, bundle)
        dispatchSensorData(1, bundle) // Section 5.3 constant
    }

    fun onStepCountReceived(totalLifetimeSteps: Long) {
        val (newBaseline, sessionSteps) = BandHubLogic.calculateSessionSteps(totalLifetimeSteps, stepBaseline)
        stepBaseline = newBaseline

        val bundle = Bundle().apply {
            putLong(BandHubLogic.KEY_TOTAL_STEPS, totalLifetimeSteps)
            putLong(BandHubLogic.KEY_SESSION_STEPS, sessionSteps)
        }
        dispatchSensorData(19, bundle)
        dispatchSensorData(109, bundle)
        dispatchSensorData(2, bundle) // Section 5.3 constant
    }

    fun onCaloriesReceived(calories: Long) {
        val bundle = Bundle().apply {
            putLong(BandHubLogic.KEY_CALORIES, calories)
        }
        dispatchSensorData(46, bundle)
        dispatchSensorData(107, bundle)
        dispatchSensorData(3, bundle) // Section 5.3 constant
    }

    fun onDeviceContactReceived(wearing: Boolean) {
        val bundle = Bundle().apply {
            putBoolean(BandHubLogic.KEY_CONTACT, wearing)
        }
        dispatchSensorData(35, bundle)
        dispatchSensorData(4, bundle) // Section 5.3 constant
    }

    fun onTileEventReceived(event: BandTileInstaller.BandTileEvent) {
        // 1. Broadcast Section 9.1 Intent
        val action = when (event.eventType) {
            BandTileInstaller.TileEventType.Opened -> BandHubLogic.ACTION_TILE_OPENED
            BandTileInstaller.TileEventType.ButtonPressed -> BandHubLogic.ACTION_TILE_BUTTON_PRESSED
            BandTileInstaller.TileEventType.Closed -> BandHubLogic.ACTION_TILE_CLOSED
        }

        val intent = Intent(action).apply {
            putExtra(BandHubLogic.EXTRA_TILE_ID, event.tileId.toString())
            putExtra(BandHubLogic.EXTRA_PAGE_ID, event.pageId.toString())
            putExtra(BandHubLogic.EXTRA_BUTTON_ID, event.elementId)
            putExtra(BandHubLogic.EXTRA_TIMESTAMP, event.timestamp)
        }
        sendBroadcast(intent, PERMISSION_ACCESS_BAND_API)

        // 2. Dispatch to registered AIDL listeners
        val tileUuidStr = event.tileId.toString()
        val pageUuidStr = event.pageId.toString()
        when (event.eventType) {
            BandTileInstaller.TileEventType.Opened -> dispatchTileOpened(tileUuidStr)
            BandTileInstaller.TileEventType.Closed -> dispatchTileClosed(tileUuidStr)
            BandTileInstaller.TileEventType.ButtonPressed -> dispatchTileButtonPressed(tileUuidStr, pageUuidStr, event.elementId)
        }
    }

    fun onBatteryReceived(percent: Int) {
        val bundle = Bundle().apply {
            putInt("percent", percent)
        }
        dispatchSensorData(14, bundle)
        dispatchSensorData(38, bundle)
    }

    fun onConnectionStateChanged(isConnected: Boolean) {
        broadcast { listener, _ -> listener.onBandConnectionChanged(isConnected) }
    }

    private fun dispatchTileOpened(tileUuid: String) {
        broadcast { listener, _ -> listener.onTileOpened(tileUuid) }
    }

    private fun dispatchTileClosed(tileUuid: String) {
        broadcast { listener, _ -> listener.onTileClosed(tileUuid) }
    }

    private fun dispatchTileButtonPressed(tileUuid: String, pageUuid: String, elementId: Int) {
        broadcast { listener, _ -> listener.onTileButtonPressed(tileUuid, pageUuid, elementId) }
    }

    internal fun publishSensor(vararg ids: Int, fields: Bundle.() -> Unit) {
        val bundle = Bundle().apply(fields)
        for (id in ids) dispatchSensorData(id, bundle)
    }

    private fun dispatchSensorData(sensorType: Int, data: Bundle) {
        broadcast { listener, uid ->
            val sensor = BandHubLogic.sensorForId(sensorType)
            if (sensor != null && sensorRequests[uid]?.get(sensor) == sensorType) listener.onSensorData(sensorType, data)
        }
    }

    private fun broadcast(deliver: (IHubEventListener, Int) -> Unit) {
        main.post {
            if (instance !== this) return@post
            val count = listeners.beginBroadcast()
            try {
                for (i in 0 until count) {
                    try {
                        deliver(listeners.getBroadcastItem(i), listeners.getBroadcastCookie(i) as Int)
                    } catch (e: Exception) {
                        Log.w(TAG, "Failed to dispatch event to listener", e)
                    }
                }
            } finally {
                listeners.finishBroadcast()
            }
        }
    }

}

private fun ByteArray.toListOfIconSlots(): List<ByteArray> {
    if (size == 0) return emptyList()
    val slotSize = BandTileInstaller.ICON_SLOT_SIZE
    val count = (size + slotSize - 1) / slotSize
    val list = ArrayList<ByteArray>(count)
    for (i in 0 until count) {
        val start = i * slotSize
        val end = minOf(start + slotSize, size)
        list.add(copyOfRange(start, end))
    }
    return list
}
