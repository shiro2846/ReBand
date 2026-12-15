package com.shiro.reband

import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test
import java.nio.file.Files

class SleepLogImporterTest {
    @Test
    fun oversizedSnapshotStopsBeforeAllocatingOrReadingHistory() {
        val root = Files.createTempDirectory("band-log-test").toFile()
        try {
            val source = object : LoggerChunkSource {
                override fun getChunkCounts() = LoggerChunkCounts(2048, 2048)
                override fun getChunkRangeMetadata(requestedChunkCount: Int) = ChunkRangeMetadata(1, 2048, 8L * 1024 * 1024)
                override fun getChunkRangeData(range: ChunkRangeMetadata): ByteArray = error("Oversized snapshot must not be read")
            }
            val result = SleepLogImporter(source, SleepLogArchive(root)).importAvailable("device")
            assertEquals(false, result.complete)
            assertEquals(0L, result.archivedChunks)
            assertEquals(true, result.note?.contains("snapshot limit") == true)
            assertEquals(0, root.walkTopDown().count { it.isFile })
        } finally { root.deleteRecursively() }
    }

    @Test
    fun downloadsExactSnapshotAndCanRetryWithoutNewFiles() {
        val root = Files.createTempDirectory("band-log-test").toFile()
        try {
            val archive = SleepLogArchive(root)
            val source = PrefixLoggerSource(100, 620)
            val indexed = mutableListOf<ArchivedChunk>()
            val importer = SleepLogImporter(source, archive, rangeChunkLimit = 256, onArchived = { indexed += it })
            assertEquals(true, importer.importAvailable("device").complete)
            assertEquals(listOf(620), source.metadataRequests)
            assertEquals(listOf(620L), source.dataRequests.map { it.endSeq - it.startSeq + 1 })
            assertEquals(source.bytes(0, 620).toList(), ArchivedSensorLogReplay.open(archive, indexed).use { it.readBytes().toList() })
            assertEquals(true, importer.importAvailable("device").complete)
            assertEquals(1, root.walkTopDown().count { it.isFile })
            assertEquals(0, source.deleteCalls)
        } finally { root.deleteRecursively() }
    }

    @Test
    fun rejectsChangedSavedPrefixWithoutPublishingNewTail() {
        val root = Files.createTempDirectory("band-log-test").toFile()
        try {
            val archive = SleepLogArchive(root)
            val source = PrefixLoggerSource(100, 446)
            archive.store("device", source.range(256), source.bytes(0, 256))
            val broken = object : LoggerChunkSource by source {
                override fun getChunkRangeData(range: ChunkRangeMetadata): ByteArray {
                    return source.getChunkRangeData(range).apply { this[0] = (this[0] + 1).toByte() }
                }
            }
            val result = SleepLogImporter(broken, archive, rangeChunkLimit = 256).importAvailable("device")
            assertEquals(false, result.complete)
            assertEquals(1, source.dataRequests.size)
            assertEquals(1, root.walkTopDown().count { it.isFile })
            assertEquals(0, source.deleteCalls)
        } finally { root.deleteRecursively() }
    }

    @Test
    fun readsNewTailFromCumulativeMetadataWithoutDeletingOrDuplicatingSavedPrefix() {
        val root = Files.createTempDirectory("band-log-test").toFile()
        try {
            val archive = SleepLogArchive(root)
            val source = PrefixLoggerSource(17871, 446)
            archive.store("device", source.range(144), source.bytes(0, 144))
            val secondBytes = source.bytes(144, 256)
            archive.store("device", ChunkRangeMetadata(18015, 18126, secondBytes.size.toLong()), secondBytes)
            val indexed = mutableListOf<ArchivedChunk>()

            val result = SleepLogImporter(source, archive, rangeChunkLimit = 256, onArchived = { indexed += it })
                .importAvailable("device")

            assertEquals("all 446 chunks must be saved, rather than stopping on a repeated prefix", true, result.complete)
            assertEquals(446L, result.archivedChunks)
            assertEquals(listOf(446), source.metadataRequests)
            assertEquals(listOf(17871L to 18316L), source.dataRequests.map { it.startSeq to it.endSeq })
            assertEquals(0, source.deleteCalls)
            assertEquals(3, root.walkTopDown().count { it.isFile })
            assertEquals(source.bytes(0, 446).toList(), ArchivedSensorLogReplay.open(archive, indexed).use { it.readBytes().toList() })
        } finally { root.deleteRecursively() }
    }

    private class PrefixLoggerSource(private val start: Long, private val count: Int) : LoggerChunkSource {
        val metadataRequests = mutableListOf<Int>()
        val dataRequests = mutableListOf<ChunkRangeMetadata>()
        var deleteCalls = 0
        private var selectedMetadata: ChunkRangeMetadata? = null
        fun bytes(from: Int, until: Int): ByteArray = (from until until).flatMap { index ->
            List(index % 4 + 1) { (index % 256).toByte() }
        }.toByteArray()
        fun range(size: Int) = ChunkRangeMetadata(start, start + size - 1, bytes(0, size).size.toLong())
        override fun getChunkCounts() = LoggerChunkCounts(count.toLong(), count.toLong())
        override fun getChunkRangeMetadata(requestedChunkCount: Int): ChunkRangeMetadata {
            metadataRequests += requestedChunkCount
            return range(minOf(count, requestedChunkCount)).also { selectedMetadata = it }
        }
        override fun getChunkRangeData(range: ChunkRangeMetadata): ByteArray {
            dataRequests += range
            check(range == selectedMetadata) { "Firmware requires the exact metadata range (observed status 0xA08C0018 for a derived tail)" }
            val data = bytes((range.startSeq - start).toInt(), (range.endSeq - start + 1).toInt())
            check(data.size.toLong() == range.byteCount)
            return data
        }
        override fun deleteChunkRange(range: ChunkRangeMetadata) { deleteCalls++ }
    }

    @Test
    fun neverAcknowledgesBandDataWhenMetadataPersistenceFails() {
        val root = Files.createTempDirectory("band-log-test").toFile()
        try {
            val source = FakeLoggerSource(listOf(ChunkRangeMetadata(10, 10, 2) to byteArrayOf(1, 2)))
            val importer = SleepLogImporter(source, SleepLogArchive(root), onArchived = { error("Room write failed") })

            assertThrows(IllegalStateException::class.java) {
                importer.importAvailable("device", acknowledgeBandChunks = true)
            }

            assertEquals(0, source.deleteCalls)
            assertEquals(1, root.walkTopDown().count { it.isFile })
        } finally {
            root.deleteRecursively()
        }
    }

    @Test
    fun importsChunksAndCanBeRepeatedWithoutDuplicates() {
        val root = Files.createTempDirectory("band-log-test").toFile()
        try {
            val source = FakeLoggerSource(
                listOf(ChunkRangeMetadata(10, 10, 3) to byteArrayOf(1, 2, 3))
            )
            val archive = SleepLogArchive(root)
            val importer = SleepLogImporter(source, archive)

            val first = importer.importAvailable("device")
            val second = importer.importAvailable("device")

            assertEquals(1, first.archivedRanges.size)
            assertEquals(1, second.archivedRanges.size)
            assertEquals(1, root.walkTopDown().count { it.isFile })
            assertEquals(0, source.deleteCalls)
        } finally {
            root.deleteRecursively()
        }
    }

    @Test
    fun deletesChunkRangeWhenAcknowledged() {
        val root = Files.createTempDirectory("band-log-test").toFile()
        try {
            val source = FakeLoggerSource(
                listOf(ChunkRangeMetadata(10, 10, 3) to byteArrayOf(1, 2, 3))
            )
            val importer = SleepLogImporter(source, SleepLogArchive(root))
            val res = importer.importAvailable("device", acknowledgeBandChunks = true)
            assertEquals(1, res.archivedRanges.size)
            assertEquals(1, source.deleteCalls)
        } finally {
            root.deleteRecursively()
        }
    }

    @Test
    fun keepsEarlierRangesWhenLaterRangeReadFails() {
        val root = Files.createTempDirectory("band-log-test").toFile()
        try {
            val source = FakeLoggerSource(
                listOf(
                    ChunkRangeMetadata(10, 10, 2) to byteArrayOf(1, 2),
                    ChunkRangeMetadata(11, 11, 2) to byteArrayOf(3, 4)
                ),
                failOnRead = 2
            )
            val importer = SleepLogImporter(source, SleepLogArchive(root))

            assertThrows(IllegalStateException::class.java) { importer.importAvailable("device") }
            assertEquals(1, root.walkTopDown().count { it.isFile })
        } finally {
            root.deleteRecursively()
        }
    }

    @Test
    fun stopsWhenBandRepeatsRangeBecauseImportMustNotDeleteBandChunks() {
        val root = Files.createTempDirectory("band-log-test").toFile()
        try {
            val source = RepeatingRangeSource()
            val result = SleepLogImporter(source, SleepLogArchive(root)).importAvailable("device")

            assertEquals(false, result.complete)
            assertEquals(64L, result.archivedChunks)
            assertEquals(1, source.rangeReads)
            assertEquals(true, result.note?.contains("cannot advance") == true)
        } finally {
            root.deleteRecursively()
        }
    }

    @Test
    fun stopsBeforeArchivingOverlappingSequenceRanges() {
        val root = Files.createTempDirectory("band-log-test").toFile()
        try {
            val source = FakeLoggerSource(
                listOf(
                    ChunkRangeMetadata(10, 11, 4) to byteArrayOf(1, 2, 3, 4),
                    ChunkRangeMetadata(11, 12, 4) to byteArrayOf(3, 4, 5, 6)
                ), reportedChunkCount = 3
            )
            val result = SleepLogImporter(source, SleepLogArchive(root), rangeChunkLimit = 2)
                .importAvailable("device")

            assertEquals(false, result.complete)
            assertEquals(2L, result.archivedChunks)
            assertEquals(1, result.archivedRanges.size)
            assertEquals(1, root.walkTopDown().count { it.isFile })
            assertEquals(true, result.note?.contains("overlap") == true)
        } finally {
            root.deleteRecursively()
        }
    }

    @Test
    fun stopsBeforeArchivingRangeThatOverlapsEarlierImport() {
        val root = Files.createTempDirectory("band-log-test").toFile()
        try {
            val archive = SleepLogArchive(root)
            archive.store("device", ChunkRangeMetadata(10, 11, 4), byteArrayOf(1, 2, 3, 4))
            val result = SleepLogImporter(
                FakeLoggerSource(listOf(ChunkRangeMetadata(11, 12, 4) to byteArrayOf(3, 4, 5, 6)), reportedChunkCount = 2),
                archive
            ).importAvailable("device")

            assertEquals(false, result.complete)
            assertEquals(0L, result.archivedChunks)
            assertEquals(1, root.walkTopDown().count { it.isFile })
            assertEquals(true, result.note?.contains("overlap") == true)
        } finally {
            root.deleteRecursively()
        }
    }

    @Test
    fun storesRawRangeAndRepeatedImportIsIdempotent() {
        val root = Files.createTempDirectory("band-log-test").toFile()
        try {
            val archive = SleepLogArchive(root)
            val bytes = byteArrayOf(1, 2, 3, 4)
            val range = ChunkRangeMetadata(5, 5, bytes.size.toLong())

            val first = archive.store("58:82:A8:CC:24:46", range, bytes)
            val second = archive.store("58:82:A8:CC:24:46", range, bytes)

            assertEquals(first.file, second.file)
            assertEquals(bytes.toList(), second.file.readBytes().toList())
            assertEquals(1, root.walkTopDown().count { it.isFile })
        } finally {
            root.deleteRecursively()
        }
    }

    @Test
    fun rejectsByteCountMismatchWithoutPublishingPartialFile() {
        val root = Files.createTempDirectory("band-log-test").toFile()
        try {
            val archive = SleepLogArchive(root)
            assertThrows(IllegalArgumentException::class.java) {
                archive.store("device", ChunkRangeMetadata(1, 1, 5), byteArrayOf(1, 2, 3, 4))
            }
            assertEquals(0, root.walkTopDown().count { it.isFile })
        } finally {
            root.deleteRecursively()
        }
    }

    @Test
    fun rawChunkSurvivesMetadataPersistenceFailureAndRetry() {
        val root = Files.createTempDirectory("band-log-test").toFile()
        try {
            val range = ChunkRangeMetadata(3, 3, 2)
            val source = FakeLoggerSource(listOf(range to byteArrayOf(7, 8)))
            val archive = SleepLogArchive(root)
            assertThrows(IllegalStateException::class.java) {
                SleepLogImporter(source, archive, onArchived = { error("simulated Room failure") })
                    .importAvailable("device")
            }
            assertEquals(1, root.walkTopDown().count { it.isFile })

            val persisted = mutableListOf<ArchivedChunk>()
            val retry = SleepLogImporter(
                FakeLoggerSource(listOf(range to byteArrayOf(7, 8))),
                archive,
                onArchived = { persisted += it }
            ).importAvailable("device")

            assertEquals(1, retry.archivedChunks)
            assertEquals(1, persisted.size)
            assertEquals(1, root.walkTopDown().count { it.isFile })
        } finally {
            root.deleteRecursively()
        }
    }

    @Test
    fun retryReindexesExactlyCoveredSplitRangeAfterTailIndexFailure() {
        val root = Files.createTempDirectory("band-log-test").toFile()
        try {
            val archive = SleepLogArchive(root)
            archive.store("device", ChunkRangeMetadata(1, 2, 2), byteArrayOf(1, 2))
            fun growingSource() = FakeLoggerSource(
                listOf(ChunkRangeMetadata(1, 3, 3) to byteArrayOf(1, 2, 3)), reportedChunkCount = 3)
            assertThrows(IllegalStateException::class.java) {
                SleepLogImporter(growingSource(), archive, onArchived = {
                    if (it.range.startSeq == 3L) error("tail index failed")
                }).importAvailable("device")
            }
            val indexed = mutableListOf<ArchivedChunk>()
            val result = SleepLogImporter(growingSource(), archive, onArchived = { indexed += it })
                .importAvailable("device")

            assertEquals(true, result.complete)
            assertEquals(listOf(1L to 2L, 3L to 3L), indexed.map { it.range.startSeq to it.range.endSeq })
            assertEquals(listOf<Byte>(1, 2, 3),
                ArchivedSensorLogReplay.open(archive, indexed).use { it.readBytes().toList() })
            assertEquals(2, root.walkTopDown().count { it.isFile })
        } finally {
            root.deleteRecursively()
        }
    }

    @Test
    fun prefixIndexFailureDoesNotPublishAnUnindexedTail() {
        val root = Files.createTempDirectory("band-log-test").toFile()
        try {
            val archive = SleepLogArchive(root)
            archive.store("device", ChunkRangeMetadata(1, 2, 2), byteArrayOf(1, 2))
            assertThrows(IllegalStateException::class.java) {
                SleepLogImporter(
                    FakeLoggerSource(listOf(ChunkRangeMetadata(1, 3, 3) to byteArrayOf(1, 2, 3)), reportedChunkCount = 3),
                    archive, onArchived = { error("Room still unavailable") }
                ).importAvailable("device")
            }
            assertEquals("keep retryable growing-prefix shape until prefix indexing succeeds",
                1, root.walkTopDown().count { it.isFile })
        } finally {
            root.deleteRecursively()
        }
    }

    @Test
    fun growingRetryReindexesPrefixAfterMetadataFailure() {
        val root = Files.createTempDirectory("band-log-test").toFile()
        try {
            val archive = SleepLogArchive(root)
            assertThrows(IllegalStateException::class.java) {
                SleepLogImporter(
                    FakeLoggerSource(listOf(ChunkRangeMetadata(1, 2, 2) to byteArrayOf(1, 2)), reportedChunkCount = 2),
                    archive, onArchived = { error("Room write failed") }
                ).importAvailable("device")
            }
            val indexed = mutableListOf<ArchivedChunk>()
            val retrySource = FakeLoggerSource(
                listOf(ChunkRangeMetadata(1, 3, 3) to byteArrayOf(1, 2, 3)), reportedChunkCount = 3)

            SleepLogImporter(retrySource, archive, onArchived = { indexed += it }).importAvailable("device")

            assertEquals(listOf(1L to 2L, 3L to 3L), indexed.map { it.range.startSeq to it.range.endSeq })
            assertEquals(listOf<Byte>(1, 2, 3),
                ArchivedSensorLogReplay.open(archive, indexed).use { it.readBytes().toList() })
            assertEquals(0, retrySource.deleteCalls)
            assertEquals(2, root.walkTopDown().count { it.isFile })
        } finally {
            root.deleteRecursively()
        }
    }

    @Test
    fun rejectsConflictingBytesForAlreadyArchivedRange() {
        val root = Files.createTempDirectory("band-log-test").toFile()
        try {
            val archive = SleepLogArchive(root)
            val range = ChunkRangeMetadata(5, 5, 2)
            archive.store("device", range, byteArrayOf(1, 2))
            assertThrows(IllegalStateException::class.java) {
                archive.store("device", range, byteArrayOf(2, 1))
            }
        } finally {
            root.deleteRecursively()
        }
    }

    private class FakeLoggerSource(
        private val ranges: List<Pair<ChunkRangeMetadata, ByteArray>>,
        private val failOnRead: Int? = null,
        private val reportedChunkCount: Long = ranges.size.toLong()
    ) : LoggerChunkSource {
        private var metadataIndex = 0
        private var readCount = 0
        var deleteCalls = 0
            private set

        override fun getChunkCounts(): LoggerChunkCounts {
            metadataIndex = 0
            readCount = 0
            return LoggerChunkCounts(reportedChunkCount, reportedChunkCount)
        }

        override fun getChunkRangeMetadata(requestedChunkCount: Int): ChunkRangeMetadata? =
            ranges.getOrNull(metadataIndex++)?.first

        override fun getChunkRangeData(range: ChunkRangeMetadata): ByteArray {
            readCount++
            if (readCount == failOnRead) throw IllegalStateException("simulated transport failure")
            return ranges.first { it.first == range }.second
        }

        override fun deleteChunkRange(range: ChunkRangeMetadata) {
            deleteCalls++
        }
    }

    private class RepeatingRangeSource : LoggerChunkSource {
        private val range = ChunkRangeMetadata(1, 64, 64)
        var rangeReads = 0
            private set

        override fun getChunkCounts() = LoggerChunkCounts(65, 128)
        override fun getChunkRangeMetadata(requestedChunkCount: Int) = range
        override fun getChunkRangeData(range: ChunkRangeMetadata): ByteArray {
            rangeReads++
            return ByteArray(range.byteCount.toInt()) { it.toByte() }
        }
    }

    @Test
    fun streamsCaptureLargerThanFourMiBDirectlyToArchiveAndReplaysExactBytes() {
        val root = Files.createTempDirectory("band-log-stream-test").toFile()
        try {
            val archive = SleepLogArchive(root)
            val totalChunks = 1985
            val bytesPerChunk = 2500 // ~4.96 MiB > 4 MiB snapshot limit
            val totalBytes = totalChunks.toLong() * bytesPerChunk
            val expectedRange = ChunkRangeMetadata(1000L, 1000L + totalChunks - 1, totalBytes)
            val progressEvents = mutableListOf<ImportProgress>()

            val source = object : LoggerChunkSource {
                override fun supportsStreamingRangeData() = true
                override fun getChunkCounts() = LoggerChunkCounts(totalChunks.toLong(), 12288L)
                override fun getChunkRangeMetadata(requestedChunkCount: Int) = expectedRange
                override fun getChunkRangeData(range: ChunkRangeMetadata): ByteArray =
                    error("Streaming source must not allocate full in-memory ByteArray")

                override fun streamChunkRangeData(
                    range: ChunkRangeMetadata,
                    output: java.io.OutputStream,
                    onBytesRead: (Long, Long) -> Unit
                ) {
                    val buf = ByteArray(16 * 1024)
                    var sent = 0L
                    while (sent < range.byteCount) {
                        val n = minOf(buf.size.toLong(), range.byteCount - sent).toInt()
                        for (i in 0 until n) {
                            buf[i] = ((sent + i) % 251L).toByte()
                        }
                        output.write(buf, 0, n)
                        sent += n
                        onBytesRead(sent, range.byteCount)
                    }
                }
            }

            val indexed = mutableListOf<ArchivedChunk>()
            val result = SleepLogImporter(
                source = source,
                archive = archive,
                rangeChunkLimit = 256,
                onProgress = { progressEvents += it },
                onArchived = { indexed += it }
            ).importAvailable("device")

            assertEquals(true, result.complete)
            assertEquals(totalChunks.toLong(), result.archivedChunks)
            assertEquals(1, indexed.size)
            assertEquals(totalBytes, indexed.single().file.length())
            assertEquals(true, progressEvents.any { it.bytesRead in 1 until totalBytes && it.totalBytes == totalBytes })

            // Verify replay reads exact streamed bytes without loading into a single ByteArray
            var verifiedCount = 0L
            ArchivedSensorLogReplay.open(archive, indexed).use { stream ->
                val buf = ByteArray(32 * 1024)
                while (true) {
                    val n = stream.read(buf)
                    if (n < 0) break
                    for (i in 0 until n) {
                        assertEquals(((verifiedCount + i) % 251L).toByte(), buf[i])
                    }
                    verifiedCount += n
                }
            }
            assertEquals(totalBytes, verifiedCount)
        } finally {
            root.deleteRecursively()
        }
    }

    @Test
    fun streamingPrefixExtensionVerifiesExistingFilesAndStoresOnlyNewTail() {
        val root = Files.createTempDirectory("band-log-stream-prefix-test").toFile()
        try {
            val archive = SleepLogArchive(root)
            val prefixBytes = ByteArray(120 * 1024) { (it % 239).toByte() }
            val tailBytes = ByteArray(4 * 1024 * 1024 + 50 * 1024) { ((it + 17) % 241).toByte() }
            val prefixRange = ChunkRangeMetadata(100L, 199L, prefixBytes.size.toLong())
            archive.store("device", prefixRange, prefixBytes)

            val fullRange = ChunkRangeMetadata(100L, 1999L, (prefixBytes.size + tailBytes.size).toLong())
            val source = object : LoggerChunkSource {
                override fun supportsStreamingRangeData() = true
                override fun getChunkCounts() = LoggerChunkCounts(1900L, 12288L)
                override fun getChunkRangeMetadata(requestedChunkCount: Int) = fullRange
                override fun getChunkRangeData(range: ChunkRangeMetadata): ByteArray =
                    error("Streaming source must not call getChunkRangeData")

                override fun streamChunkRangeData(
                    range: ChunkRangeMetadata,
                    output: java.io.OutputStream,
                    onBytesRead: (Long, Long) -> Unit
                ) {
                    output.write(prefixBytes)
                    onBytesRead(prefixBytes.size.toLong(), range.byteCount)
                    output.write(tailBytes)
                    onBytesRead(range.byteCount, range.byteCount)
                }
            }

            val indexed = mutableListOf<ArchivedChunk>()
            val result = SleepLogImporter(source, archive, onArchived = { indexed += it })
                .importAvailable("device")

            assertEquals(true, result.complete)
            assertEquals(1900L, result.archivedChunks)
            assertEquals(2, indexed.size)
            assertEquals(100L to 199L, indexed[0].range.startSeq to indexed[0].range.endSeq)
            assertEquals(200L to 1999L, indexed[1].range.startSeq to indexed[1].range.endSeq)
            assertEquals(tailBytes.size.toLong(), indexed[1].file.length())
            assertEquals(2, root.walkTopDown().count { it.isFile })
        } finally {
            root.deleteRecursively()
        }
    }
}
