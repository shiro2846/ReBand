package com.shiro.reband

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.nio.file.Files
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

class BandBackupManagerTest {

    @Test
    fun testBackupAndRestoreRoundTrip() {
        val srcDir = Files.createTempDirectory("reband-backup-src").toFile()
        val dstDir = Files.createTempDirectory("reband-backup-dst").toFile()
        try {
            val srcDb = File(srcDir, BandBackupManager.DB_NAME).apply {
                writeBytes("SQLite format 3\u0000dummy-db-payload-12345".toByteArray())
            }
            val pref1 = File(srcDir, "band_user_prefs.xml").apply {
                writeText("<map><string name=\"name\">Shiro</string></map>")
            }
            val pref2 = File(srcDir, "loyalty_cards_prefs.xml").apply {
                writeText("<map><string name=\"cards\">[]</string></map>")
            }

            val zipBytes = ByteArrayOutputStream().also { out ->
                BandBackupManager.writeBackupZip(out, srcDb, listOf(pref1, pref2), nowMs = 1_700_000_000_000L)
            }.toByteArray()
            assertTrue(zipBytes.isNotEmpty())

            val dstDb = File(File(dstDir, "databases"), BandBackupManager.DB_NAME)
            val dstPrefs = File(dstDir, "shared_prefs")
            val result = BandBackupManager.extractBackupZip(ByteArrayInputStream(zipBytes), dstDb, dstPrefs)

            assertTrue(result.success)
            assertEquals(srcDb.length(), result.dbBytes)
            assertEquals(2, result.prefsCount)
            assertArrayEquals(srcDb.readBytes(), dstDb.readBytes())
            assertEquals(pref1.readText(), File(dstPrefs, "band_user_prefs.xml").readText())
            assertEquals(pref2.readText(), File(dstPrefs, "loyalty_cards_prefs.xml").readText())
        } finally {
            srcDir.deleteRecursively()
            dstDir.deleteRecursively()
        }
    }

    @Test
    fun testRestoreRejectsPathTraversalAndEmptyArchive() {
        val dstDir = Files.createTempDirectory("reband-backup-sec").toFile()
        try {
            val badZip = ByteArrayOutputStream().apply {
                ZipOutputStream(this).use { zos ->
                    zos.putNextEntry(ZipEntry("prefs/../../evil.xml"))
                    zos.write("pwn".toByteArray())
                    zos.closeEntry()
                }
            }.toByteArray()

            assertThrows(SecurityException::class.java) {
                BandBackupManager.extractBackupZip(
                    ByteArrayInputStream(badZip),
                    File(dstDir, BandBackupManager.DB_NAME),
                    File(dstDir, "shared_prefs")
                )
            }

            val emptyZip = ByteArrayOutputStream().apply {
                ZipOutputStream(this).use { /* empty */ }
            }.toByteArray()
            val emptyRes = BandBackupManager.extractBackupZip(
                ByteArrayInputStream(emptyZip),
                File(dstDir, BandBackupManager.DB_NAME),
                File(dstDir, "shared_prefs")
            )
            assertFalse(emptyRes.success)
        } finally {
            dstDir.deleteRecursively()
        }
    }

    @Test fun malformedBackupsLeaveOriginalsIntact() {
        val dir = Files.createTempDirectory("restore-safety").toFile()
        try {
            val db = File(dir, BandBackupManager.DB_NAME).apply { writeText("original") }
            val prefs = File(dir, "prefs").apply { mkdir() }
            val setting = File(prefs, "settings.xml").apply { writeText("original") }
            for (version in listOf(null, 999, 2)) {
                val data = ByteArrayOutputStream()
                ZipOutputStream(data).use { zip ->
                    zip.putNextEntry(ZipEntry("database/${db.name}"))
                    zip.write("invalid database".toByteArray())
                    zip.putNextEntry(ZipEntry("prefs/settings.xml"))
                    zip.write("<map/>".toByteArray())
                    if (version != null) {
                        zip.putNextEntry(ZipEntry("manifest.json"))
                        zip.write("""{"formatVersion":$version,"app":"ReBand","createdAtMs":1,"hasDatabase":true,"prefsCount":1}""".toByteArray())
                    }
                }
                assertThrows(Exception::class.java) {
                    BandBackupManager.extractBackupZip(data.toByteArray().inputStream(), db, prefs)
                }
                assertEquals("original", db.readText())
                assertEquals("original", setting.readText())
            }
        } finally { dir.deleteRecursively() }
    }

    @Test fun backupSkipsCredentialsAndIncludesSupportFiles() {
        val dir = Files.createTempDirectory("backup-files").toFile()
        try {
            val db = File(dir, "db").apply { writeText("SQLite format 3\u0000test") }
            val secrets = listOf("ai_assistant_prefs", "finance_tile_prefs", "reply_sequence").map {
                File(dir, "$it.xml").apply { writeText("test secret") }
            }
            val tile = File(dir, "tile").apply { mkdir() }
            File(tile, "face.layout").writeText("position")
            val out = ByteArrayOutputStream()
            BandBackupManager.writeBackupZip(out, db, secrets, assets = mapOf("metile" to tile))
            val dst = File(dir, "stage")
            val result = BandBackupManager.extractBackupZip(out.toByteArray().inputStream(),
                File(dst, "db"), File(dst, "prefs"))
            assertEquals(0, result.prefsCount)
            assertEquals("position", File(dst, "assets/metile/face.layout").readText())
            java.util.zip.ZipInputStream(out.toByteArray().inputStream()).use { zip ->
                while (true) assertFalse((zip.nextEntry ?: break).name.startsWith("prefs/"))
            }
        } finally { dir.deleteRecursively() }
    }
}
