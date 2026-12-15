package com.shiro.reband

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertThrows
import org.junit.Test
import java.nio.file.Files

class ArchivedSensorLogReplayTest {
    @Test
    fun archiveRevisionIsStableUntilTheChainOrItsFilesChange() = withArchive { archive ->
        val first = archive.store("device", ChunkRangeMetadata(1, 1, 1), byteArrayOf(1))
        val tail = archive.store("device", ChunkRangeMetadata(2, 2, 1), byteArrayOf(2))
        val original = ArchivedSensorLogReplay.revision(listOf(first))

        assertEquals(original, ArchivedSensorLogReplay.revision(listOf(first)))
        assertNotEquals(original, ArchivedSensorLogReplay.revision(listOf(first, tail)))
        check(first.file.setLastModified(first.file.lastModified() + 120_000))
        assertNotEquals(original, ArchivedSensorLogReplay.revision(listOf(first)))

        first.file.writeBytes(byteArrayOf())
        assertThrows(IllegalArgumentException::class.java) {
            ArchivedSensorLogReplay.revision(listOf(first))
        }
    }

    @Test
    fun keepsOverlappingAlternativeThatReachesNewestArchive() = withArchive { archive ->
        val earlier = archive.store("device", ChunkRangeMetadata(1, 10, 1), byteArrayOf(1))
        val alternative = archive.store("device", ChunkRangeMetadata(5, 20, 1), byteArrayOf(2))
        val tail = archive.store("device", ChunkRangeMetadata(21, 30, 1), byteArrayOf(3))

        val chain = ArchivedSensorLogReplay.selectLatestContiguousChain(listOf(earlier, alternative, tail))

        assertEquals(listOf(alternative, tail), chain)
        assertArrayEquals(byteArrayOf(2, 3), ArchivedSensorLogReplay.open(archive, chain).use { it.readBytes() })
    }

    @Test
    fun choosesLongestContiguousCoverageWhenNewestEndpointMatches() = withArchive { archive ->
        val shortPrefix = archive.store("device", ChunkRangeMetadata(1, 10, 1), byteArrayOf(1))
        val wholePrefix = archive.store("device", ChunkRangeMetadata(1, 20, 1), byteArrayOf(2))
        val tail = archive.store("device", ChunkRangeMetadata(21, 30, 1), byteArrayOf(3))

        assertEquals(listOf(wholePrefix, tail),
            ArchivedSensorLogReplay.selectLatestContiguousChain(listOf(shortPrefix, wholePrefix, tail)))
    }

    @Test
    fun replaysLatestChainWithoutJoiningAnOlderDisconnectedArchive() = withArchive { archive ->
        val older = archive.store("device", ChunkRangeMetadata(1, 2, 2), byteArrayOf(9, 9))
        val first = archive.store("device", ChunkRangeMetadata(8, 8, 2), byteArrayOf(0x99.toByte(), 4))
        val second = archive.store("device", ChunkRangeMetadata(9, 9, 4), byteArrayOf(1, 0, 2, 0))

        val chain = ArchivedSensorLogReplay.selectLatestContiguousChain(listOf(second, older, first))
        val actual = ArchivedSensorLogReplay.open(archive, chain).use { it.readBytes() }

        assertArrayEquals(byteArrayOf(0x99.toByte(), 4, 1, 0, 2, 0), actual)
    }

    @Test
    fun replaysUnsortedContiguousRangesAsOneUnbrokenByteStream() = withArchive { archive ->
        val first = archive.store("device", ChunkRangeMetadata(4, 4, 2), byteArrayOf(0x99.toByte(), 4))
        val second = archive.store("device", ChunkRangeMetadata(5, 5, 4), byteArrayOf(1, 0, 2, 0))

        val actual = ArchivedSensorLogReplay.open(archive, listOf(second, first)).use { it.readBytes() }

        assertArrayEquals(byteArrayOf(0x99.toByte(), 4, 1, 0, 2, 0), actual)
    }

    @Test
    fun refusesGapInsteadOfJoiningUnrelatedRecords() = withArchive { archive ->
        val first = archive.store("device", ChunkRangeMetadata(4, 4, 1), byteArrayOf(1))
        val second = archive.store("device", ChunkRangeMetadata(6, 6, 1), byteArrayOf(2))

        assertThrows(IllegalArgumentException::class.java) {
            ArchivedSensorLogReplay.open(archive, listOf(first, second)).use { it.readBytes() }
        }
    }

    @Test
    fun refusesOverlappingRangesToAvoidCountingSamplesTwice() = withArchive { archive ->
        val first = archive.store("device", ChunkRangeMetadata(4, 5, 2), byteArrayOf(1, 2))
        val second = archive.store("device", ChunkRangeMetadata(5, 6, 2), byteArrayOf(2, 3))

        assertThrows(IllegalArgumentException::class.java) {
            ArchivedSensorLogReplay.open(archive, listOf(first, second)).use { it.readBytes() }
        }
    }

    @Test
    fun refusesCorruptArchiveBeforeReplayingItsBytes() = withArchive { archive ->
        val stored = archive.store("device", ChunkRangeMetadata(4, 4, 2), byteArrayOf(1, 2))
        stored.file.writeBytes(byteArrayOf(3, 4))

        assertThrows(IllegalArgumentException::class.java) {
            ArchivedSensorLogReplay.open(archive, listOf(stored)).use { it.readBytes() }
        }
    }

    @Test
    fun refusesMixedDeviceRanges() = withArchive { archive ->
        val first = archive.store("device-a", ChunkRangeMetadata(4, 4, 1), byteArrayOf(1))
        val second = archive.store("device-b", ChunkRangeMetadata(5, 5, 1), byteArrayOf(2))

        assertThrows(IllegalArgumentException::class.java) {
            ArchivedSensorLogReplay.open(archive, listOf(first, second)).use { it.readBytes() }
        }
    }

    private fun withArchive(block: (SleepLogArchive) -> Unit) {
        val root = Files.createTempDirectory("band-log-replay-test").toFile()
        try { block(SleepLogArchive(root)) } finally { root.deleteRecursively() }
    }
}
