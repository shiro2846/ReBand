package com.shiro.reband

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.Update
import androidx.room.Transaction
import kotlinx.coroutines.flow.Flow

@Dao
interface SleepDao {
    @Insert(onConflict = OnConflictStrategy.REPLACE)
    fun insertArchivedRange(range: SleepLogArchiveEntity): Long

    @Query("SELECT * FROM sleep_log_archive WHERE deviceKey = :deviceKey ORDER BY importedAt DESC, startSeq DESC")
    fun getArchivedRanges(deviceKey: String): List<SleepLogArchiveEntity>

    @Query("SELECT COUNT(*) FROM sleep_log_archive WHERE deviceKey = :deviceKey")
    fun getArchivedRangeCount(deviceKey: String): Long

    @Query("SELECT revision FROM archive_replay_revisions WHERE deviceKey = :deviceKey")
    fun getArchiveReplayRevision(deviceKey: String): String?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    fun setArchiveReplayRevision(revision: ArchiveReplayRevision)

    @Query("DELETE FROM archive_replay_revisions")
    fun clearArchiveReplayRevisions()

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    fun insertSamples(samples: List<BandSleepSampleEntity>)

    @Query("SELECT * FROM band_sleep_samples WHERE deviceKey = :deviceKey AND timestamp >= :startTime AND timestamp < :endTime ORDER BY timestamp ASC, source ASC")
    fun getSamplesForSession(deviceKey: String, startTime: Long, endTime: Long): List<BandSleepSampleEntity>

    @Query("SELECT * FROM band_sleep_samples WHERE deviceKey = :deviceKey AND source = 'LIVE_BAND' AND timestamp >= :startTime AND timestamp < :endTime ORDER BY timestamp ASC")
    fun getLiveSamplesForSession(deviceKey: String, startTime: Long, endTime: Long): List<BandSleepSampleEntity>

    @Query("SELECT * FROM band_sleep_samples WHERE deviceKey = :deviceKey AND timestamp >= :startTime AND timestamp < :endTime ORDER BY timestamp ASC, source ASC")
    fun getSamplesForSessionFlow(deviceKey: String, startTime: Long, endTime: Long): Flow<List<BandSleepSampleEntity>>

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    fun insertSleepSessionIfAbsent(session: BandSleepSessionEntity): Long

    @Update
    fun updateSleepSession(session: BandSleepSessionEntity)

    @Query("SELECT * FROM band_sleep_sessions WHERE deviceKey = :deviceKey AND startTime = :startTime")
    fun getSleepSession(deviceKey: String, startTime: Long): BandSleepSessionEntity?

    @Query("""SELECT * FROM band_sleep_sessions WHERE deviceKey=:key AND startTime < :end AND endTime > :start
        AND summarySource IN ('FIRMWARE_SUMMARY','ARCHIVE_SUMMARY_V7','AUTO_DETECTED_LOG')""")
    fun overlappingSleep(key: String, start: Long, end: Long): List<BandSleepSessionEntity>

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    fun retireExport(row: RetiredSleepExport)

    @Query("SELECT * FROM retired_sleep_exports")
    fun retiredExports(): List<RetiredSleepExport>

    @androidx.room.Delete
    fun clearRetiredExports(rows: List<RetiredSleepExport>)

    @androidx.room.Delete
    fun removeEstimate(row: BandSleepSessionEntity)

    @Transaction
    fun insertSleepSession(session: BandSleepSessionEntity): Long {
        val auto = AutoSleepSessionDetector.AUTO_DETECTED_SLEEP_SOURCE
        if (session.summarySource in setOf(auto, "FIRMWARE_SUMMARY", ARCHIVE_SLEEP_SUMMARY_SOURCE)) {
            val overlaps = overlappingSleep(session.deviceKey, session.startTime, session.endTime)
            if (session.summarySource == auto && overlaps.any { it.summarySource != auto }) return -1L
            for (old in overlaps.filter { it.summarySource == auto }) {
                if (old == session) continue
                retireExport(RetiredSleepExport(old.deviceKey, old.startTime))
                removeEstimate(old)
            }
        }
        val inserted = insertSleepSessionIfAbsent(session)
        if (inserted != -1L) return inserted
        val existing = requireNotNull(getSleepSession(session.deviceKey, session.startTime))
        val merged = mergeSleepSummary(existing, session)
        if (merged != existing) updateSleepSession(merged)
        return -1L
    }

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    fun insertSleepSummaryEvidence(evidence: SleepSummaryEvidenceEntity): Long

    @Query("SELECT * FROM sleep_summary_evidence WHERE deviceKey = :deviceKey AND sessionStartTime = :startTime ORDER BY payloadSha256")
    fun getSleepSummaryEvidence(deviceKey: String, startTime: Long): List<SleepSummaryEvidenceEntity>

    @Query("SELECT * FROM sleep_summary_evidence WHERE deviceKey = :deviceKey AND sessionStartTime = :startTime ORDER BY payloadSha256")
    fun getSleepSummaryEvidenceFlow(deviceKey: String, startTime: Long): Flow<List<SleepSummaryEvidenceEntity>>

    @Query("SELECT * FROM band_sleep_sessions WHERE deviceKey = :deviceKey ORDER BY startTime DESC")
    fun getSleepSessions(deviceKey: String): List<BandSleepSessionEntity>

    @Query("SELECT * FROM band_sleep_sessions ORDER BY startTime DESC")
    fun getAllSleepSessions(): List<BandSleepSessionEntity>

    @Query("SELECT * FROM band_sleep_sessions WHERE deviceKey = :deviceKey ORDER BY startTime DESC LIMIT 1")
    fun getLatestSleepSession(deviceKey: String): BandSleepSessionEntity?

    @Query("SELECT * FROM band_sleep_sessions WHERE deviceKey = :deviceKey ORDER BY startTime DESC")
    fun getSleepSessionsFlow(deviceKey: String): Flow<List<BandSleepSessionEntity>>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    fun insertRawObservations(observations: List<BandRawObservationEntity>)

    @Query("SELECT * FROM band_raw_observations WHERE deviceKey = :deviceKey AND timestamp >= :startTime AND timestamp < :endTime ORDER BY timestamp ASC, sampleIndexInSequence ASC")
    fun getRawObservationsForSession(deviceKey: String, startTime: Long, endTime: Long): List<BandRawObservationEntity>

    @Query("SELECT * FROM band_raw_observations WHERE deviceKey = :deviceKey AND timestamp >= :startTime AND timestamp < :endTime ORDER BY timestamp ASC, sampleIndexInSequence ASC")
    fun getRawObservationsForSessionFlow(deviceKey: String, startTime: Long, endTime: Long): Flow<List<BandRawObservationEntity>>

    @Query("DELETE FROM band_raw_observations WHERE deviceKey = :deviceKey")
    fun deleteRawObservationsForDevice(deviceKey: String)
}
