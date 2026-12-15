package com.shiro.reband

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import kotlinx.coroutines.flow.Flow

/**
 * Data Access Object for Band tiles and sync journal, scoped by device MAC address.
 */
@Dao
interface BandTileDao {

    @Query("SELECT * FROM band_tiles WHERE deviceAddress = :deviceAddress AND recordType = 'DESIRED' ORDER BY isEnabled DESC, orderIndex ASC")
    fun getTilesForDevice(deviceAddress: String): List<BandTileEntity>

    @Query("SELECT * FROM band_tiles WHERE deviceAddress = :deviceAddress AND recordType = :recordType ORDER BY isEnabled DESC, orderIndex ASC")
    fun getTilesForDeviceAndType(deviceAddress: String, recordType: String): List<BandTileEntity>

    @Query("SELECT * FROM band_tiles WHERE deviceAddress = :deviceAddress AND recordType = 'DESIRED' ORDER BY isEnabled DESC, orderIndex ASC")
    fun getDesiredTiles(deviceAddress: String): List<BandTileEntity>

    @Query("SELECT * FROM band_tiles WHERE deviceAddress = :deviceAddress AND recordType = 'VERIFIED' ORDER BY isEnabled DESC, orderIndex ASC")
    fun getVerifiedTiles(deviceAddress: String): List<BandTileEntity>

    @Query("SELECT DISTINCT deviceAddress FROM band_tiles")
    fun getKnownDeviceAddresses(): List<String>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    fun insertOrUpdateAll(tiles: List<BandTileEntity>)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    fun insertOrUpdate(tile: BandTileEntity)

    @Query("DELETE FROM band_tiles WHERE deviceAddress = :deviceAddress AND tileUuid = :tileUuid AND recordType = :recordType")
    fun deleteTile(deviceAddress: String, tileUuid: String, recordType: String = BandTileEntity.RECORD_TYPE_DESIRED)

    @Query("DELETE FROM band_tiles WHERE deviceAddress = :deviceAddress AND tileUuid = :tileUuid")
    fun deleteTileAllTypes(deviceAddress: String, tileUuid: String)

    @Query("DELETE FROM band_tiles WHERE deviceAddress = :deviceAddress")
    fun clearTilesForDevice(deviceAddress: String)

    @Query("DELETE FROM band_tiles WHERE deviceAddress = :deviceAddress AND recordType = :recordType")
    fun clearTilesForDeviceAndType(deviceAddress: String, recordType: String)

    // ── Sync Journal ─────────────────────────────────────────────────────────

    @Query("SELECT * FROM tile_sync_journal WHERE deviceAddress = :deviceAddress")
    fun getJournalForDevice(deviceAddress: String): TileSyncJournalEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    fun setJournal(journal: TileSyncJournalEntity)
}
