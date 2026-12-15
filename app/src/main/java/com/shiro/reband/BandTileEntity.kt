package com.shiro.reband

import androidx.room.Entity
import androidx.room.Index

/**
 * Room entity representing an installed, desired, or verified tile/app for a specific Microsoft Band 2.
 * Composite primary key [deviceAddress, tileUuid, recordType] guarantees per-device and per-state isolation.
 */
@Entity(
    tableName = "band_tiles",
    primaryKeys = ["deviceAddress", "tileUuid", "recordType"],
    indices = [Index(value = ["deviceAddress", "recordType"])]
)
data class BandTileEntity(
    val deviceAddress: String,
    val tileUuid: String,
    val name: String,
    val orderIndex: Int,
    val isEnabled: Boolean,
    val isBuiltIn: Boolean,
    val themeColor: Int = 0,
    val settingsMask: Int = 0x0003,
    val rawDescriptor: ByteArray? = null,
    val rawIcons: ByteArray? = null,
    val recordType: String = RECORD_TYPE_DESIRED,
    val updatedAt: Long = System.currentTimeMillis()
) {
    companion object {
        const val RECORD_TYPE_DESIRED = "DESIRED"
        const val RECORD_TYPE_VERIFIED = "VERIFIED"
    }

    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is BandTileEntity) return false
        return deviceAddress == other.deviceAddress &&
                tileUuid == other.tileUuid &&
                recordType == other.recordType &&
                orderIndex == other.orderIndex &&
                isEnabled == other.isEnabled &&
                isBuiltIn == other.isBuiltIn &&
                name == other.name &&
                themeColor == other.themeColor &&
                settingsMask == other.settingsMask
    }

    override fun hashCode(): Int {
        var result = deviceAddress.hashCode()
        result = 31 * result + tileUuid.hashCode()
        result = 31 * result + recordType.hashCode()
        result = 31 * result + orderIndex
        result = 31 * result + isEnabled.hashCode()
        result = 31 * result + isBuiltIn.hashCode()
        return result
    }
}

/**
 * Sync journal entity distinguishing layout synchronization lifecycle per device:
 * IDLE, PENDING, IN_PROGRESS, OUTCOME_UNKNOWN, VERIFIED, FAILED.
 */
@Entity(
    tableName = "tile_sync_journal",
    primaryKeys = ["deviceAddress"]
)
data class TileSyncJournalEntity(
    val deviceAddress: String,
    val state: String,
    val lastError: String? = null,
    val updatedAt: Long = System.currentTimeMillis()
) {
    companion object {
        const val STATE_IDLE = "IDLE"
        const val STATE_PENDING = "PENDING"
        const val STATE_IN_PROGRESS = "IN_PROGRESS"
        const val STATE_OUTCOME_UNKNOWN = "OUTCOME_UNKNOWN"
        const val STATE_VERIFIED = "VERIFIED"
        const val STATE_FAILED = "FAILED"
    }
}
