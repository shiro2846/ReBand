package com.shiro.reband

import androidx.room.Dao
import androidx.room.Entity
import androidx.room.Index
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.PrimaryKey
import androidx.room.Query
import kotlinx.coroutines.flow.Flow

/**
 * Manual weight check-in entry stored in Room (DB v16+).
 */
@Entity(
    tableName = "weight_entries",
    indices = [Index(value = ["timestamp"])]
)
data class WeightEntryEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val timestamp: Long,
    val weightKg: Double,
    val note: String = ""
)

@Dao
interface WeightDao {
    @Insert(onConflict = OnConflictStrategy.REPLACE)
    fun insert(entry: WeightEntryEntity): Long

    @Query("SELECT * FROM weight_entries ORDER BY timestamp DESC")
    fun observeAll(): Flow<List<WeightEntryEntity>>

    @Query("SELECT * FROM weight_entries ORDER BY timestamp DESC")
    fun getAllSync(): List<WeightEntryEntity>

    @Query("SELECT * FROM weight_entries ORDER BY timestamp DESC LIMIT 1")
    fun getLatest(): WeightEntryEntity?

    @Query("DELETE FROM weight_entries WHERE id = :id")
    fun deleteById(id: Long)
}
