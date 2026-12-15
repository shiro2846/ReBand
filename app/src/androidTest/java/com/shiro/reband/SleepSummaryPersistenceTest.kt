package com.shiro.reband

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

@RunWith(AndroidJUnit4::class)
class SleepSummaryPersistenceTest {
    private fun session(source: String, efficiency: Int = 89, importedAt: Long = 100) = BandSleepSessionEntity(
        "band", 1000, 61000, 60, 1, 10, 50, 5, 59, 3, "Content",
        importedAt = importedAt, nativeEfficiency = efficiency, summarySource = source
    )
    private fun evidence(session: BandSleepSessionEntity, hash: String) = SleepSummaryEvidenceEntity(
        "band", hash, session.startTime, session.endTime, sleepSummaryFingerprint(session),
        "00", 7, ARCHIVE_SLEEP_DECODER_VERSION, 12,
        "[{\"fileName\":\"00000001-00000002.bin\",\"sha256\":\"archive-hash\",\"byteOffset\":12,\"byteCount\":56}]"
    )
    private fun database() = Room.inMemoryDatabaseBuilder(ApplicationProvider.getApplicationContext<Context>(), AppDatabase::class.java)
        .allowMainThreadQueries().build()

    @Test fun directSummarySurvivesConflictingArchiveReplayWithEvidenceAndStableImportTime() {
        val db = database()
        try {
            val dao = db.sleepDao()
            val direct = session("FIRMWARE_SUMMARY")
            val archived = session(ARCHIVE_SLEEP_SUMMARY_SOURCE, 80, 999)
            dao.insertSleepSession(direct)
            repeat(2) {
                db.runInTransaction {
                    dao.insertSleepSummaryEvidence(evidence(archived,"conflicting-record"))
                    dao.insertSleepSession(archived)
                }
            }
            assertEquals(direct, dao.getSleepSession("band",1000))
            val records = dao.getSleepSummaryEvidence("band",1000)
            assertEquals(1,records.size)
            assertNotEquals(sleepSummaryFingerprint(direct),records.single().summaryFingerprint)
            assertTrue(records.single().sourceLocationsJson.contains("archive-hash"))
            assertEquals(1,dao.getSleepSessions("band").size)
        } finally { db.close() }
    }

    @Test fun archiveRecoveryIsIdempotentAndDirectQueryCanPromoteIt() {
        val db = database()
        try {
            val dao = db.sleepDao()
            val archived = session(ARCHIVE_SLEEP_SUMMARY_SOURCE)
            dao.insertSleepSession(archived)
            dao.insertSleepSession(archived.copy(importedAt=999))
            dao.insertSleepSummaryEvidence(evidence(archived,"original-record"))
            val conflicting = archived.copy(nativeEfficiency=80)
            dao.insertSleepSession(conflicting)
            dao.insertSleepSummaryEvidence(evidence(conflicting,"other-record"))
            assertEquals(archived,dao.getSleepSession("band",1000))
            assertEquals(2,dao.getSleepSummaryEvidence("band",1000).size)
            val direct = archived.copy(summarySource="FIRMWARE_SUMMARY",nativeEfficiency=90,importedAt=999)
            dao.insertSleepSession(direct)
            assertEquals(direct.copy(importedAt=100),dao.getSleepSession("band",1000))
            assertEquals(2,dao.getSleepSummaryEvidence("band",1000).size)
        } finally { db.close() }
    }

    @Test fun concurrentArchiveAndDirectWritesAlwaysPreserveTheDirectSummary() {
        val db = database()
        val executor = Executors.newFixedThreadPool(2)
        try {
            val start = CountDownLatch(1)
            val tasks = listOf(session(ARCHIVE_SLEEP_SUMMARY_SOURCE,80),session("FIRMWARE_SUMMARY",89))
                .map { value -> executor.submit { start.await(); db.sleepDao().insertSleepSession(value) } }
            start.countDown()
            tasks.forEach { it.get(10,TimeUnit.SECONDS) }
            val stored = requireNotNull(db.sleepDao().getSleepSession("band",1000))
            assertEquals("FIRMWARE_SUMMARY",stored.summarySource)
            assertEquals(89,stored.nativeEfficiency)
            assertEquals(1,db.sleepDao().getSleepSessions("band").size)
        } finally { executor.shutdownNow(); db.close() }
    }

    @Test fun firmwareReplacesOverlappingEstimateInEitherOrder() {
        val db = database()
        try {
            val dao = db.sleepDao()
            val estimated = session("AUTO_DETECTED_LOG").copy(startTime = 500)
            val actual = session("FIRMWARE_SUMMARY")
            dao.insertSleepSession(estimated)
            dao.insertSleepSession(actual)
            dao.insertSleepSession(estimated)
            assertEquals(listOf(actual), dao.getSleepSessions("band"))
            assertEquals(listOf(RetiredSleepExport("band", 500)), dao.retiredExports())
        } finally { db.close() }
    }
}
