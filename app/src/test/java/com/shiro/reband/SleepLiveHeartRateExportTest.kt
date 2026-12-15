package com.shiro.reband

import org.junit.Assert.*
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.nio.file.Files
import java.security.MessageDigest
import java.util.zip.ZipInputStream

class SleepLiveHeartRateExportTest {
    private val session = BandSleepSessionEntity(
        deviceKey = "band", startTime = 10_000, endTime = 70_000,
        durationSeconds = 60, timeAsleepSeconds = 50, timeAwakeSeconds = 10,
        timesWokeUp = 0, caloriesBurned = 1, restingHeartRate = 55,
        timeToFallAsleepSeconds = 0, feeling = "Content", summarySource = "FIRMWARE_SUMMARY"
    )

    @Test fun exportsOnlyActualLiveReadingsWithinTheSelectedDeviceAndHalfOpenSession() {
        fun sample(time: Long, bpm: Int = 55, source: String = "LIVE_BAND", device: String = "band") =
            BandSleepSampleEntity(device, time, bpm, source = source)
        val export = SleepLiveHeartRateExport.create(session, listOf(
            sample(40_000, 61), sample(10_000), sample(10_000),
            sample(9_999), sample(70_000), sample(20_000, device = "other"),
            sample(30_000, source = "LOG_ARCHIVE_CANDIDATE"),
            sample(30_000, source = "LOG_ARCHIVE"), sample(30_000, source = "ESTIMATED"),
            sample(50_000, 0), sample(60_000, 256)
        ))
        assertEquals(2, export.sampleCount)
        assertEquals("available", export.status)
        assertEquals("phoneReceiptTimeEpochMillis,heartRateBpm,source\n10000,55,LIVE_BAND\n40000,61,LIVE_BAND\n", export.csvBytes.toString(Charsets.UTF_8))
        assertEquals(MessageDigest.getInstance("SHA-256").digest(export.csvBytes).joinToString("") { "%02x".format(it) }, export.sha256)
    }

    @Test fun noSavedLiveReadingsProduceAnExplicitEmptySeriesRatherThanFabricatedData() {
        val export = SleepLiveHeartRateExport.create(session, emptyList())
        assertEquals(0, export.sampleCount)
        assertEquals("no_saved_samples", export.status)
        assertEquals("phoneReceiptTimeEpochMillis,heartRateBpm,source\n", export.csvBytes.toString(Charsets.UTF_8))
    }

    @Test fun zipIncludesTheLiveSeriesWithoutChangingRawBytesAndRejectsAnotherBand() {
        val root = Files.createTempDirectory("sleep-live-export").toFile()
        try {
            val archive = SleepLogArchive(root)
            val chunk = archive.store("band", ChunkRangeMetadata(10, 10, 3), byteArrayOf(1, 2, 3))
            val live = SleepLiveHeartRateExport.create(session.copy(deviceKey = chunk.deviceKey),
                listOf(BandSleepSampleEntity(chunk.deviceKey, 10_000, 55)))
            val output = ByteArrayOutputStream()
            SleepDataExporter.write(archive, listOf(chunk), "{}", output, live)
            val entries = mutableMapOf<String, ByteArray>()
            ZipInputStream(output.toByteArray().inputStream()).use { zip ->
                while (true) { val entry = zip.nextEntry ?: break; entries[entry.name] = zip.readBytes() }
            }
            assertArrayEquals(live.csvBytes, entries.getValue("live-heart-rate.csv"))
            assertArrayEquals(byteArrayOf(1, 2, 3), entries.getValue("raw/0000000A-0000000A.bin"))
            assertArrayEquals(byteArrayOf(1, 2, 3), archive.read(chunk))
            assertThrows(IllegalArgumentException::class.java) {
                SleepDataExporter.write(archive, listOf(chunk), "{}", ByteArrayOutputStream(),
                    SleepLiveHeartRateExport.create(session.copy(deviceKey = "other"), emptyList()))
            }
        } finally { root.deleteRecursively() }
    }
}
