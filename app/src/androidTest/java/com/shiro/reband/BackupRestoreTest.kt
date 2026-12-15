package com.shiro.reband

import android.content.Context
import android.content.ContextWrapper
import android.net.Uri
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import java.io.File
import java.nio.file.Files
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class BackupRestoreTest {
    @Test fun validatedRestoreIsDeferredUntilColdStart() = runBlocking {
        val base = ApplicationProvider.getApplicationContext<Context>()
        val sandbox = Files.createTempDirectory(base.cacheDir.toPath(), "backup-test").toFile()
        val context = object : ContextWrapper(base) {
            override fun getNoBackupFilesDir() = File(sandbox, "staging").apply { mkdirs() }
            override fun getFilesDir() = File(sandbox, "files").apply { mkdirs() }
            override fun getDatabasePath(name: String): File =
                if (name == BandBackupManager.DB_NAME) File(sandbox, "original") else base.getDatabasePath(name)
        }
        val name = "test-${java.util.UUID.randomUUID()}"
        try {
            val db = AppDatabase.openNamed(base, name)
            try {
                db.sensorDao().insertHeartRate(HeartRateRecord(timestamp=123L, bpm=71, quality=0))
            } finally { db.close() }
            val original = context.getDatabasePath(BandBackupManager.DB_NAME)
            original.writeText("original")
            val zip = File(sandbox, "backup.zip")
            zip.outputStream().use { BandBackupManager.writeBackupZip(it, base.getDatabasePath(name), emptyList()) }
            val result = BandBackupManager.restoreBackup(context, Uri.fromFile(zip))
            assertTrue(result.message, result.success)
            assertEquals("original", original.readText())
            BandBackupManager.applyPending(context)
            android.database.sqlite.SQLiteDatabase.openDatabase(original.path, null,
                android.database.sqlite.SQLiteDatabase.OPEN_READONLY).use { restored ->
                restored.rawQuery("SELECT bpm FROM heart_rate_records", null).use {
                    assertTrue(it.moveToFirst())
                    assertEquals(71, it.getInt(0))
                }
            }
        } finally {
            base.deleteDatabase(name)
            sandbox.deleteRecursively()
        }
        Unit
    }
}
