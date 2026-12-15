package com.shiro.reband

import org.junit.Assert.*
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.nio.file.Files
import java.util.zip.ZipInputStream

class SleepDataExporterTest {
    @Test
    fun exportsOriginalBytesInSequenceOrderWithManifestAndLeavesSourcesUntouched() {
        val root = Files.createTempDirectory("sleep-export-test").toFile()
        try {
            val archive = SleepLogArchive(root)
            val first = archive.store("band", ChunkRangeMetadata(10, 10, 3), byteArrayOf(0, -1, 2))
            val second = archive.store("band", ChunkRangeMetadata(11, 11, 2), byteArrayOf(3, 4))
            val output = ByteArrayOutputStream()
            val manifest = "{\"selectedSession\":null,\"scope\":\"all_saved_history\"}"

            SleepDataExporter.write(archive, listOf(second, first), manifest, output)

            val entries = linkedMapOf<String, ByteArray>()
            ZipInputStream(output.toByteArray().inputStream()).use { zip ->
                while (true) {
                    val entry = zip.nextEntry ?: break
                    entries[entry.name] = zip.readBytes()
                }
            }
            assertEquals(manifest, entries.getValue("manifest.json").toString(Charsets.UTF_8))
            assertTrue(entries.getValue("README.txt").toString(Charsets.UTF_8).contains("other activities"))
            assertEquals(listOf("raw/0000000A-0000000A.bin", "raw/0000000B-0000000B.bin"), entries.keys.filter { it.startsWith("raw/") })
            assertArrayEquals(byteArrayOf(0, -1, 2), entries.getValue("raw/0000000A-0000000A.bin"))
            assertArrayEquals(byteArrayOf(3, 4), entries.getValue("raw/0000000B-0000000B.bin"))
            assertArrayEquals(byteArrayOf(0, -1, 2), archive.read(first))
            assertArrayEquals(byteArrayOf(3, 4), archive.read(second))
        } finally { root.deleteRecursively() }
    }

    @Test
    fun rejectsCorruptMissingEmptyAndMixedDeviceArchives() {
        val root = Files.createTempDirectory("sleep-export-test").toFile()
        try {
            val archive = SleepLogArchive(root)
            val first = archive.store("band", ChunkRangeMetadata(10, 10, 2), byteArrayOf(1, 2))
            val other = archive.store("other", ChunkRangeMetadata(11, 11, 2), byteArrayOf(3, 4))
            assertThrows(IllegalArgumentException::class.java) {
                SleepDataExporter.write(archive, emptyList(), "{}", ByteArrayOutputStream())
            }
            assertThrows(IllegalArgumentException::class.java) {
                SleepDataExporter.write(archive, listOf(first, other), "{}", ByteArrayOutputStream())
            }
            first.file.writeBytes(byteArrayOf(9, 9))
            assertThrows(IllegalArgumentException::class.java) {
                SleepDataExporter.write(archive, listOf(first), "{}", ByteArrayOutputStream())
            }
            first.file.delete()
            assertThrows(java.io.IOException::class.java) {
                SleepDataExporter.write(archive, listOf(first), "{}", ByteArrayOutputStream())
            }
        } finally { root.deleteRecursively() }
    }
}
