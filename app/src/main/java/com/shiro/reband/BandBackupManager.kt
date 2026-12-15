package com.shiro.reband

import android.content.Context
import android.net.Uri
import android.util.Log
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.nio.file.Files
import java.util.zip.ZipFile
import java.io.BufferedOutputStream
import java.io.File
import java.io.InputStream
import java.io.OutputStream
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

/** Validate in private staging storage. Only publish a restore before Room and preferences open. */
object BandBackupManager {

    private const val TAG = "BandBackupManager"
    const val BACKUP_FORMAT_VERSION = 2
    const val DB_NAME = "band_sleep_database"
    private const val MANIFEST_ENTRY = "manifest.json"
    private const val DB_ENTRY = "database/$DB_NAME"
    private const val PREFS_PREFIX = "prefs/"

    data class BackupResult(
        val success: Boolean,
        val message: String,
        val dbBytes: Long = 0L,
        val prefsCount: Int = 0
    )

    fun suggestedBackupFileName(now: Date = Date()): String {
        val stamp = SimpleDateFormat("yyyyMMdd-HHmm", Locale.US).format(now)
        return "reband-backup-$stamp.zip"
    }

    suspend fun exportBackup(context: Context, destinationUri: Uri): BackupResult = withContext(Dispatchers.IO) {
        try {
            val db = AppDatabase.getDatabase(context)
            val dbFile = context.getDatabasePath(DB_NAME)
            val snapshot = File.createTempFile("reband-db", ".sqlite", context.cacheDir)
            try {
                val sqlite = db.openHelper.writableDatabase
                sqlite.query("PRAGMA wal_checkpoint(TRUNCATE)").use {
                    check(it.moveToFirst() && it.getInt(0) == 0) { "Database busy. Retry after sync." }
                }
                db.runInTransaction(Runnable { dbFile.copyTo(snapshot, overwrite = true) })
                val prefsDir = File(context.applicationInfo.dataDir, "shared_prefs")
                val prefFiles = prefsDir.listFiles { f -> f.isFile && portablePreference(f.name) }
                    ?.sortedBy { it.name }
                    ?: emptyList()

                val outStream = context.contentResolver.openOutputStream(destinationUri)
                    ?: return@withContext BackupResult(false, "Could not open destination file for writing.")

                outStream.use { os ->
                    writeBackupZip(
                        outputStream = os,
                        dbFile = snapshot, prefFiles = prefFiles, assets = assetRoots(context)
                    )
                }

                val dbSizeKb = if (dbFile.exists()) (dbFile.length() / 1024L).coerceAtLeast(1L) else 0L
                val msg = "Backup exported (${dbSizeKb} KB database, ${prefFiles.size} preference files)."
                Log.i(TAG, msg)
                BackupResult(true, msg, dbBytes = snapshot.length(), prefsCount = prefFiles.size)
            } finally { snapshot.delete() }
        } catch (e: Exception) {
            Log.e(TAG, "Backup export failed: ${e.message}", e)
            BackupResult(false, "Export failed: ${e.message ?: "Unknown error"}")
        }
    }

    suspend fun restoreBackup(context: Context, sourceUri: Uri): BackupResult = withContext(Dispatchers.IO) {
        val stage = Files.createTempDirectory(context.noBackupFilesDir.toPath(), "restore-").toFile()
        try {
            val stagedDb = File(stage, DB_ENTRY)
            val result = requireNotNull(context.contentResolver.openInputStream(sourceUri)).use {
                extractBackupZip(it, stagedDb, File(stage, "prefs"))
            }
            require(result.success) { result.message }
            validateRoom(context, stagedDb, stage)
            val pending = File(context.noBackupFilesDir, "pending-restore")
            check(!pending.exists() && stage.renameTo(pending)) { "A restore is already pending. Restart ReBand." }
            result.copy(message = "Backup verified. Restart ReBand to apply it before recording more data.")
        } catch (e: Exception) {
            BackupResult(false, "Restore failed — ${e.message ?: "invalid backup"}")
        } finally {
            if (stage.exists()) stage.deleteRecursively()
        }
    }

    private fun validateRoom(context: Context, staged: File, stage: File) {
        val name = "verify-" + java.util.UUID.randomUUID()
        val file = context.getDatabasePath(name)
        file.parentFile!!.mkdirs()
        try {
            check(staged.renameTo(file))
            android.database.sqlite.SQLiteDatabase.openDatabase(file.path, null,
                android.database.sqlite.SQLiteDatabase.OPEN_READONLY).use { checkDb ->
                require(checkDb.version in 5..17 && checkDb.isDatabaseIntegrityOk) { "Invalid database" }
                checkDb.rawQuery("SELECT identity_hash FROM room_master_table WHERE id=42", null).use {
                    require(it.moveToFirst()) { "Missing Room schema" }
                }
            }
            val candidate = AppDatabase.openNamed(context, name)
            try {
                val sql = candidate.openHelper.writableDatabase
                require(sql.isDatabaseIntegrityOk)
                sql.query("PRAGMA foreign_key_check").use { require(!it.moveToFirst()) }
                // Old backups contain references to logger files they did not include.
                if (!File(stage, "v2").exists()) {
                    sql.execSQL("DELETE FROM sleep_log_archive")
                    sql.execSQL("DELETE FROM archive_replay_revisions")
                } else {
                    sql.query("SELECT deviceKey, fileName, byteCount, sha256 FROM sleep_log_archive").use { rows ->
                        while (rows.moveToNext()) {
                            val path = File(stage, "assets/logger/${rows.getString(0)}/${rows.getString(1)}")
                            require(path.canonicalFile.toPath().startsWith(File(stage, "assets/logger").toPath()))
                            require(path.isFile && path.length() == rows.getLong(2)) { "Incomplete logger archive" }
                            val digest = java.security.MessageDigest.getInstance("SHA-256")
                            path.inputStream().use { input ->
                                val buffer = ByteArray(65536)
                                while (true) {
                                    val n = input.read(buffer)
                                    if (n < 0) break
                                    digest.update(buffer, 0, n)
                                }
                            }
                            require(digest.digest().joinToString("") { "%02x".format(it) }.equals(rows.getString(3), true))
                        }
                    }
                }
                sql.query("PRAGMA wal_checkpoint(TRUNCATE)").use { check(it.moveToFirst() && it.getInt(0) == 0) }
            } finally { candidate.close() }
            check(file.renameTo(staged))
        } finally { context.deleteDatabase(name) }
    }

    internal fun assetRoots(context: Context) = mapOf(
        "logger" to File(context.filesDir, "band_logger_archive"),
        "webtiles" to File(context.filesDir, "webtiles"),
        "metile" to File(context.noBackupFilesDir, "me-tile-v1")
    )

    private fun portablePreference(name: String) =
        name.matches(Regex("[A-Za-z0-9_.:-]+[.]xml")) && !name.contains("..") &&
            name !in setOf("ai_assistant_prefs.xml", "finance_tile_prefs.xml", "reply_sequence.xml",
                "fitness_sync.xml", "band_gps_ephemeris_prefs.xml")

    internal fun writeBackupZip(
        outputStream: OutputStream,
        dbFile: File?,
        prefFiles: List<File>,
        nowMs: Long = System.currentTimeMillis(),
        assets: Map<String, File> = emptyMap()
    ) {
        val portable = prefFiles.filter { it.isFile && portablePreference(it.name) }
        ZipOutputStream(BufferedOutputStream(outputStream)).use { zos ->
            val manifestJson = """{"formatVersion":$BACKUP_FORMAT_VERSION,"app":"ReBand","createdAtMs":$nowMs,"hasDatabase":${dbFile != null && dbFile.exists()},"prefsCount":${portable.size}}"""
            zos.putNextEntry(ZipEntry(MANIFEST_ENTRY))
            zos.write(manifestJson.toByteArray(Charsets.UTF_8))
            zos.closeEntry()

            if (dbFile != null && dbFile.exists()) {
                zos.putNextEntry(ZipEntry(DB_ENTRY))
                dbFile.inputStream().use { it.copyTo(zos) }
                zos.closeEntry()
            }

            for (pf in portable) {
                zos.putNextEntry(ZipEntry("$PREFS_PREFIX${pf.name}"))
                pf.inputStream().use { it.copyTo(zos) }
                zos.closeEntry()
            }
            for ((key, root) in assets) {
                if (!root.isDirectory) continue
                for (file in root.walkTopDown().filter { it.isFile && it.extension != "tmp" }) {
                    require(file.canonicalFile.toPath().startsWith(root.canonicalFile.toPath()))
                    zos.putNextEntry(ZipEntry("assets/$key/" + file.relativeTo(root).invariantSeparatorsPath))
                    file.inputStream().use { it.copyTo(zos) }
                    zos.closeEntry()
                }
            }
        }
    }

    internal fun extractBackupZip(
        inputStream: InputStream,
        dbFile: File,
        prefsDir: File
    ): BackupResult {
        // Never extract over live state. The caller supplies an empty, private directory.
        val stage = prefsDir.parentFile!!
        stage.mkdirs()
        val archive = File.createTempFile("incoming", ".zip", stage)
        try {
            archive.outputStream().use { inputStream.copyTo(it) }
            ZipFile(archive).use { zip ->
                val entries = zip.entries().asSequence().toList()
                if (entries.isEmpty()) return BackupResult(false, "Empty backup")
                require(entries.size <= 100_000 && entries.distinctBy { it.name }.size == entries.size)
                var remaining = 2_147_483_648L
                for (entry in entries) {
                    val parts = entry.name.split('/')
                    if (parts.any { it.isBlank() || it == "." || it == ".." || '\\' in it }) {
                        throw SecurityException("Invalid path in backup")
                    }
                    require(entry.size in 0..remaining)
                    remaining -= entry.size
                }
                val manifest = entries.single { it.name == MANIFEST_ENTRY }
                require(manifest.size in 1..4096)
                val text = zip.getInputStream(manifest).bufferedReader().use { it.readText() }
                val match = Regex("""[\{]"formatVersion":([12]),"app":"ReBand","createdAtMs":[0-9]+,"hasDatabase":true,"prefsCount":([0-9]+)[\}]""")
                    .matchEntire(text) ?: error("Invalid or unsupported ReBand manifest")
                val prefCount = entries.count { it.name.startsWith(PREFS_PREFIX) }
                require(match.groupValues[2].toInt() == prefCount)
                require(entries.single { it.name == DB_ENTRY }.size >= 16)
                require(!dbFile.exists() && !prefsDir.exists() && !File(stage, "assets").exists())
                var restored = 0
                for (entry in entries) {
                    val name = entry.name
                    val target = when {
                        name == MANIFEST_ENTRY -> continue
                        name == DB_ENTRY -> dbFile
                        name.startsWith(PREFS_PREFIX) -> {
                            val file = name.removePrefix(PREFS_PREFIX)
                            require('/' !in file && file.endsWith(".xml") && entry.size <= 16_777_216)
                            if (!portablePreference(file)) continue
                            restored++
                            File(prefsDir, file)
                        }
                        name.startsWith("assets/") -> {
                            require(name.split('/').getOrNull(1) in setOf("logger", "webtiles", "metile"))
                            File(stage, name)
                        }
                        else -> error("Unexpected backup file")
                    }
                    target.parentFile!!.mkdirs()
                    val crc = java.util.zip.CRC32()
                    zip.getInputStream(entry).use { source ->
                        java.util.zip.CheckedInputStream(source, crc).use { checked ->
                            target.outputStream().use { out -> check(checked.copyTo(out) == entry.size) }
                        }
                    }
                    require(crc.value == entry.crc)
                    if (name.startsWith(PREFS_PREFIX)) {
                        val xml = target.readText()
                        require(!xml.contains("<!DOCTYPE", ignoreCase = true))
                        val parser = javax.xml.parsers.DocumentBuilderFactory.newInstance().newDocumentBuilder()
                        require(parser.parse(target).documentElement.tagName == "map")
                    }
                }
                val header = ByteArray(16)
                dbFile.inputStream().use { java.io.DataInputStream(it).readFully(header) }
                require(header.contentEquals("SQLite format 3\u0000".toByteArray())) { "Invalid SQLite header" }
                if (match.groupValues[1] == "2") File(stage, "v2").createNewFile()
                return BackupResult(true, "Validated backup", dbFile.length(), restored)
            }
        } finally { archive.delete() }
    }

    // Called once before Android creates providers, activities or services. Move originals
    // aside first. A process interruption leaves enough information to roll back next boot.
    internal fun applyPending(context: Context) {
        val root = context.noBackupFilesDir
        val stage = File(root, "pending-restore")
        val old = File(root, "restore-rollback")
        val completed = File(root, "restore-complete")
        if (completed.exists()) {
            old.deleteRecursively()
            completed.deleteRecursively()
        }
        if (!stage.exists()) return
        val db = context.getDatabasePath(DB_NAME)
        val prefs = File(context.applicationInfo.dataDir, "shared_prefs")
        val journal = File(stage, "preferences")
        if (!journal.exists()) {
            val names = File(stage, "prefs").listFiles().orEmpty().map { it.name }
            val tmp = File(stage, "journal.tmp")
            tmp.writeText(names.joinToString("\n"))
            check(tmp.renameTo(journal))
        }
        val changes = linkedMapOf(DB_ENTRY to db)
        for (suffix in listOf("-wal", "-shm", "-journal")) changes[DB_ENTRY + suffix] = File(db.path + suffix)
        for (name in journal.readLines()) {
            require(portablePreference(name))
            changes["prefs/$name"] = File(prefs, name)
            changes["prefs/$name.bak"] = File(prefs, "$name.bak")
        }
        for ((key, dir) in assetRoots(context)) {
            if (File(stage, "v2").exists()) changes["assets/$key"] = dir
        }
        fun move(source: File, dest: File) {
            dest.parentFile!!.mkdirs()
            check(source.renameTo(dest)) { "Cannot move ${source.name}" }
        }
        fun rollback() {
            for ((key, dest) in changes) {
                val saved = File(old, key)
                val missing = File(old, "absent/$key")
                if (saved.exists() || missing.exists()) {
                    if (dest.exists()) check(dest.deleteRecursively())
                    if (saved.exists()) move(saved, dest)
                }
            }
            stage.deleteRecursively()
            old.deleteRecursively()
        }
        if (old.exists()) {
            rollback()
            return
        }
        try {
            check(old.mkdir())
            for ((key, dest) in changes) {
                if (dest.exists()) move(dest, File(old, key))
                else File(old, "absent/$key").apply { parentFile!!.mkdirs(); check(createNewFile()) }
                val next = File(stage, key)
                if (next.exists()) move(next, dest)
            }
            move(stage, completed)
        } catch (failure: Exception) {
            rollback()
            Log.e(TAG, "Restore rolled back", failure)
            return
        }
        if (old.deleteRecursively()) completed.deleteRecursively()
    }
}

class ReBandApplication : android.app.Application() {
    override fun attachBaseContext(base: Context) {
        super.attachBaseContext(base)
        BandBackupManager.applyPending(base)
    }
}
