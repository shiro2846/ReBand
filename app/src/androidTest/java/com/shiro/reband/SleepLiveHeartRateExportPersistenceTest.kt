package com.shiro.reband

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class SleepLiveHeartRateExportPersistenceTest {
    @Test fun liveExportQueryScopesDeviceSourceAndSessionWithoutChangingStoredSamples() {
        val db = Room.inMemoryDatabaseBuilder(ApplicationProvider.getApplicationContext<Context>(), AppDatabase::class.java)
            .allowMainThreadQueries().build()
        try {
            val dao = db.sleepDao()
            val samples = listOf(
                BandSleepSampleEntity("band", 10_000, 55),
                BandSleepSampleEntity("band", 40_000, 61),
                BandSleepSampleEntity("band", 9_999, 50),
                BandSleepSampleEntity("band", 70_000, 60),
                BandSleepSampleEntity("other", 20_000, 70),
                BandSleepSampleEntity("band", 30_000, 65, source = "LOG_ARCHIVE_CANDIDATE"),
                BandSleepSampleEntity("band", 30_000, 65, source = "LOG_ARCHIVE")
            )
            dao.insertSamples(samples)
            val selected = dao.getLiveSamplesForSession("band", 10_000, 70_000)
            assertEquals(listOf(10_000L, 40_000L), selected.map { it.timestamp })
            assertTrue(selected.all { it.source == "LIVE_BAND" && it.deviceKey == "band" })
            val session = BandSleepSessionEntity("band", 10_000, 70_000, 60, 0, 10, 50, 1, 55, 0, "Content")
            val export = SleepLiveHeartRateExport.create(session, selected)
            assertEquals("phoneReceiptTimeEpochMillis,heartRateBpm,source\n10000,55,LIVE_BAND\n40000,61,LIVE_BAND\n", export.csvBytes.toString(Charsets.UTF_8))
            assertEquals(6, dao.getSamplesForSession("band", 1, 80_000).size)
            assertTrue(dao.getLiveSamplesForSession("band", 80_000, 90_000).isEmpty())
        } finally { db.close() }
    }
}
