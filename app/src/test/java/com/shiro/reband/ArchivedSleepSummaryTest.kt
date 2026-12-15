package com.shiro.reband

import org.junit.Assert.*
import org.junit.Test
import java.nio.file.Files

class ArchivedSleepSummaryTest {
    private val firstEnd = 1_700_028_800_123L
    private val dayMillis = 86_400_000L

    private fun record(end: Long, efficiency: Int = 83) =
        byteArrayOf(0xd5.toByte(), 54) + syntheticSleepSummaryPayload(efficiency = efficiency, end = end)

    private fun archiveFixture() = (0L..3L).fold(byteArrayOf()) { bytes, day ->
        bytes + record(firstEnd + day * dayMillis)
    }

    @Test fun summariesRecoverWithDistinctSourceAndStableRawIdentity() {
        val fixture = archiveFixture()
        val result = SensorLogParser.parse(fixture, "band")
        assertEquals(4, result.sleepSessions.size)
        val latest = result.recoveredSleepSummaries.last()
        val lastEnd = firstEnd + 3 * dayMillis
        assertEquals(lastEnd - 28_800_000L, latest.session.startTime)
        assertEquals(lastEnd, latest.session.endTime)
        assertEquals(25_920L, latest.session.timeAsleepSeconds)
        assertEquals(ARCHIVE_SLEEP_SUMMARY_SOURCE, latest.session.summarySource)
        assertEquals(ARCHIVE_SLEEP_DECODER_VERSION, latest.decoderVersion)
        assertEquals(latest.payloadSha256, SensorLogParser.parse(fixture, "band").recoveredSleepSummaries.last().payloadSha256)
        val earlier = SensorLogParser.parse(record(firstEnd, efficiency = 94), "band").sleepSessions.single()
        assertEquals(firstEnd - 28_800_000L, earlier.startTime)
        assertEquals(firstEnd, earlier.endTime)
        assertEquals(94, earlier.nativeEfficiency)
    }

    @Test fun provenanceTracksEveryFileSpannedByARecord() {
        val root = Files.createTempDirectory("sleep-summary-spans").toFile()
        try {
            val archive = SleepLogArchive(root)
            val raw = byteArrayOf(0xee.toByte(), 4, 0, 0, 0, 0) + record(firstEnd)
            val segments = listOf(raw.copyOfRange(0,8), raw.copyOfRange(8,17), raw.copyOfRange(17,raw.size))
            val chunks = segments.mapIndexed { index, bytes -> archive.store("device", ChunkRangeMetadata(index+1L,index+1L,bytes.size.toLong()),bytes) }
            val recovered = ArchivedSensorLogReplay.open(archive,chunks).use { SensorLogParser.parse(it,chunks.first().deviceKey,chunks) }.recoveredSleepSummaries.single()
            assertEquals(6L,recovered.streamOffset)
            assertEquals(listOf(6L,0L,0L),recovered.sourceSpans.map { it.byteOffset })
            assertEquals(listOf(2L,9L,45L),recovered.sourceSpans.map { it.byteCount })
            assertEquals(chunks.map { it.sha256 },recovered.sourceSpans.map { it.sha256 })
        } finally { root.deleteRecursively() }
    }

    @Test fun replayingHistoryTwiceRecoversFourSessionsAndKeepsTheQueriedSession() {
        val initial = SensorLogParser.parse(archiveFixture(), "band").sleepSessions.last()
            .copy(summarySource = "FIRMWARE_SUMMARY", importedAt = 123)
        val stored = linkedMapOf(initial.startTime to initial)
        val evidence = linkedMapOf<String, RecoveredSleepSummary>()
        var firstReplay: Map<Long, BandSleepSessionEntity>? = null
        repeat(2) {
            val parsed = SensorLogParser.parse(archiveFixture(), "band")
            for (record in parsed.recoveredSleepSummaries) {
                evidence.putIfAbsent(record.payloadSha256, record)
                val previous = stored[record.session.startTime]
                stored[record.session.startTime] = previous?.let { mergeSleepSummary(it, record.session) } ?: record.session
            }
            if (firstReplay == null) firstReplay = stored.toMap() else assertEquals(firstReplay, stored)
        }
        assertEquals(4, stored.size)
        assertEquals(4, evidence.size)
        assertEquals(initial, stored[initial.startTime])
        assertEquals(3, stored.values.count { it.summarySource == ARCHIVE_SLEEP_SUMMARY_SOURCE })
    }

    @Test fun unsupportedVersionAndImpossibleRawCountersRemainCandidates() {
        val record = record(firstEnd)
        val versionEight = record.copyOf().also { it[10] = 8 }
        val invalidAwake = record.copyOf().also { for (i in 20..23) it[i] = 0xff.toByte() }
        for (bytes in listOf(versionEight, invalidAwake, record.copyOf(55))) {
            assertTrue(SensorLogParser.parse(bytes,"band").sleepSessions.isEmpty())
        }
    }

    @Test fun sourcePriorityAndReplaysPreserveExistingValuesAndImportTime() {
        val archive = SensorLogParser.parse(archiveFixture(),"band").sleepSessions.last().copy(importedAt=100)
        val direct = archive.copy(summarySource="FIRMWARE_SUMMARY",nativeEfficiency=90,importedAt=200)
        assertEquals(direct, mergeSleepSummary(direct, archive))
        assertEquals(archive, mergeSleepSummary(archive,archive.copy(importedAt=500)))
        assertEquals(archive, mergeSleepSummary(archive,archive.copy(nativeEfficiency=80,importedAt=500)))
        val promoted = mergeSleepSummary(archive,direct)
        assertEquals("FIRMWARE_SUMMARY",promoted.summarySource)
        assertEquals(90,promoted.nativeEfficiency)
        assertEquals(100L,promoted.importedAt)
        assertEquals(sleepSummaryFingerprint(direct),sleepSummaryFingerprint(direct.copy(importedAt=900,summarySource=ARCHIVE_SLEEP_SUMMARY_SOURCE)))
        assertNotEquals(sleepSummaryFingerprint(archive),sleepSummaryFingerprint(direct))
        assertThrows(IllegalArgumentException::class.java) { mergeSleepSummary(direct,archive.copy(deviceKey="other")) }
    }
}
