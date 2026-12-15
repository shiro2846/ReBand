package com.shiro.reband

import java.io.BufferedInputStream
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.nio.file.AtomicMoveNotSupportedException
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.security.MessageDigest
import java.util.Locale

data class ArchivedChunk(
    val deviceKey: String,
    val range: ChunkRangeMetadata,
    val file: File,
    val sha256: String
)

/** App-private, repeat-safe raw Band logger archive. */
class SleepLogArchive(private val root: File) {
    fun deviceKeyFor(deviceId: String): String = sha256(deviceId.toByteArray(Charsets.UTF_8))

    /** True when this range partially overlaps a durable range for the same device. */
    @Synchronized
    fun hasOverlappingRange(deviceId: String, range: ChunkRangeMetadata): Boolean {
        val directory = File(root, deviceKeyFor(deviceId))
        val files = directory.listFiles() ?: return false
        return files.asSequence()
            .filter { it.isFile && it.extension == "bin" }
            .mapNotNull { file ->
                val match = RANGE_FILE_NAME.matchEntire(file.name) ?: return@mapNotNull null
                val start = match.groupValues[1].toLongOrNull(16) ?: return@mapNotNull null
                val end = match.groupValues[2].toLongOrNull(16) ?: return@mapNotNull null
                start to end
            }
            .any { (start, end) ->
                start <= range.endSeq && range.startSeq <= end &&
                    (start != range.startSeq || end != range.endSeq)
            }
    }

    /**
     * If [range] is a growing prefix that starts at the exact beginning of a contiguous chain
     * of already-archived files `[range.startSeq .. coveredEndSeq]`, returns that ordered chain.
     * A chain may cover the whole range: a previous index callback may have failed after storing
     * its last file. The importer can verify and reindex these files without rewriting raw bytes.
     * Returns null if the overlap is unaligned or its byte counts cannot match the requested range.
     */
    @Synchronized
    fun findContiguousPrefixChain(deviceId: String, range: ChunkRangeMetadata): List<ArchivedChunk>? {
        if (range.startSeq < 0 || range.endSeq < range.startSeq) return null
        val deviceKey = deviceKeyFor(deviceId)
        val directory = File(root, deviceKey)
        val files = directory.listFiles() ?: return null

        val overlapping = files.asSequence()
            .filter { it.isFile && it.extension == "bin" }
            .mapNotNull { file ->
                val match = RANGE_FILE_NAME.matchEntire(file.name) ?: return@mapNotNull null
                val start = match.groupValues[1].toLongOrNull(16) ?: return@mapNotNull null
                val end = match.groupValues[2].toLongOrNull(16) ?: return@mapNotNull null
                if (start <= range.endSeq && range.startSeq <= end) {
                    Triple(start, end, file)
                } else {
                    null
                }
            }
            .sortedWith(compareBy<Triple<Long, Long, File>> { it.first }.thenBy { it.second })
            .toList()

        if (overlapping.isEmpty()) return null
        if (overlapping.first().first != range.startSeq) return null

        val chain = mutableListOf<ArchivedChunk>()
        var expectedStart = range.startSeq
        var totalPrefixBytes = 0L

        for ((start, end, file) in overlapping) {
            if (start != expectedStart || end < start) return null
            val length = file.length()
            if (length <= 0L) return null
            val chunkRange = ChunkRangeMetadata(startSeq = start, endSeq = end, byteCount = length)
            chain += ArchivedChunk(deviceKey, chunkRange, file, sha256File(file))
            totalPrefixBytes += length
            expectedStart = end + 1
        }

        val coveredEndSeq = chain.last().range.endSeq
        if (coveredEndSeq > range.endSeq) return null
        if (coveredEndSeq == range.endSeq) {
            if (range.byteCount != totalPrefixBytes) return null
        } else if (range.byteCount <= totalPrefixBytes) return null
        return chain
    }

    /**
     * Verifies that [bytes] begins with the exact bytes of [prefixChain], preserves the existing
     * prefix files untouched, and stores only the newly added contiguous tail range
     * `[prefixChain.last().range.endSeq + 1 .. range.endSeq]`. If the chain already covers the
     * whole range, returns its last file without rewriting anything.
     * [onVerifiedPrefix] runs for each existing file only after the entire prefix matches, before
     * publishing any tail. An index failure therefore leaves the prefix-extension retry possible.
     * Returns null if the leading bytes of [bytes] do not match [prefixChain].
     */
    @Synchronized
    @Throws(IOException::class)
    fun storeVerifiedPrefixExtension(
        deviceId: String,
        range: ChunkRangeMetadata,
        prefixChain: List<ArchivedChunk>,
        bytes: ByteArray,
        onVerifiedPrefix: (ArchivedChunk) -> Unit = {}
    ): ArchivedChunk? {
        require(prefixChain.isNotEmpty()) { "Prefix chain cannot be empty" }
        if (range.byteCount != bytes.size.toLong()) return null

        var offset = 0
        for (prefixChunk in prefixChain) {
            val existingBytes = read(prefixChunk)
            if (offset + existingBytes.size > bytes.size) return null
            val incomingSlice = bytes.copyOfRange(offset, offset + existingBytes.size)
            if (!incomingSlice.contentEquals(existingBytes)) {
                return null
            }
            offset += existingBytes.size
        }

        val tailStartSeq = prefixChain.last().range.endSeq + 1
        if (offset == bytes.size) {
            if (tailStartSeq != range.endSeq + 1) return null
            prefixChain.forEach(onVerifiedPrefix)
            return prefixChain.last()
        }
        if (tailStartSeq > range.endSeq) return null
        prefixChain.forEach(onVerifiedPrefix)

        val tailBytes = bytes.copyOfRange(offset, bytes.size)
        val tailRange = ChunkRangeMetadata(
            startSeq = tailStartSeq,
            endSeq = range.endSeq,
            byteCount = tailBytes.size.toLong()
        )
        return store(deviceId, tailRange, tailBytes)
    }

    @Synchronized
    @Throws(IOException::class)
    fun store(deviceId: String, range: ChunkRangeMetadata, bytes: ByteArray): ArchivedChunk {
        require(deviceId.isNotBlank()) { "Band device identity is required" }
        require(range.startSeq >= 0 && range.endSeq >= range.startSeq) { "Invalid logger sequence range" }
        require(range.byteCount == bytes.size.toLong()) {
            "Logger byte count ${range.byteCount} does not match received${bytes.size} bytes"
        }
        require(bytes.isNotEmpty()) { "Cannot archive an empty logger range" }
        val maxBytes = (range.endSeq - range.startSeq + 1) * LoggerProtocol.MAX_BYTES_PER_CHUNK
        require(range.byteCount <= maxBytes) { "Logger range exceeds the SDK chunk size bound" }

        val deviceKey = deviceKeyFor(deviceId)
        val directory = File(root, deviceKey)
        if (!directory.exists() && !directory.mkdirs()) throw IOException("Unable to create logger archive directory")
        val fileName = String.format(Locale.US, "%08X-%08X.bin", range.startSeq, range.endSeq)
        val destination = File(directory, fileName)
        val digest = sha256(bytes)

        if (destination.exists()) {
            val existing = destination.readBytes()
            if (existing.size != bytes.size || sha256(existing) != digest) {
                throw IllegalStateException("Archived logger range conflicts with existing local data")
            }
            return ArchivedChunk(deviceKey, range, destination, digest)
        }

        val temporary = File.createTempFile("logger-", ".tmp", directory)
        try {
            FileOutputStream(temporary).use {
                it.write(bytes)
                it.fd.sync()
            }
            val staged = temporary.readBytes()
            check(staged.size == bytes.size && sha256(staged) == digest) { "Logger archive verification failed" }
            try {
                Files.move(temporary.toPath(), destination.toPath(), StandardCopyOption.ATOMIC_MOVE)
            } catch (_: AtomicMoveNotSupportedException) {
                Files.move(temporary.toPath(), destination.toPath())
            }
        } finally {
            if (temporary.exists()) temporary.delete()
        }
        return ArchivedChunk(deviceKey, range, destination, digest)
    }

    /**
     * Streaming counterpart to [storeVerifiedPrefixExtension]: verifies incoming bytes against
     * [prefixChain] on disk in 32 KiB chunks without allocating the full snapshot in RAM, and
     * writes only the new contiguous tail range to disk atomically.
     */
    @Synchronized
    @Throws(IOException::class)
    fun storeVerifiedPrefixExtensionStream(
        deviceId: String,
        range: ChunkRangeMetadata,
        prefixChain: List<ArchivedChunk>,
        writer: (OutputStream) -> Unit,
        onVerifiedPrefix: (ArchivedChunk) -> Unit = {}
    ): ArchivedChunk? {
        require(prefixChain.isNotEmpty()) { "Prefix chain cannot be empty" }
        require(deviceId.isNotBlank()) { "Band device identity is required" }
        require(range.startSeq >= 0 && range.endSeq >= range.startSeq) { "Invalid logger sequence range" }
        val maxBytes = (range.endSeq - range.startSeq + 1) * LoggerProtocol.MAX_BYTES_PER_CHUNK
        require(range.byteCount in 1..maxBytes) { "Logger range exceeds the SDK chunk size bound" }

        // Pre-verify every existing prefix file on disk before streaming begins.
        for (prefixChunk in prefixChain) {
            if (!prefixChunk.file.isFile || prefixChunk.file.length() != prefixChunk.range.byteCount ||
                sha256File(prefixChunk.file) != prefixChunk.sha256
            ) {
                throw IllegalArgumentException("Archived prefix range failed integrity check")
            }
        }

        val deviceKey = deviceKeyFor(deviceId)
        val directory = File(root, deviceKey)
        if (!directory.exists() && !directory.mkdirs()) throw IOException("Unable to create logger archive directory")

        var prefixIndex = 0
        var prefixStream: InputStream? = BufferedInputStream(FileInputStream(prefixChain[0].file), STREAM_BUFFER_BYTES)
        var prefixRemaining = prefixChain[0].range.byteCount
        val compareBuf = ByteArray(STREAM_BUFFER_BYTES)
        var mismatch = false
        var totalWritten = 0L

        var tempTail: File? = null
        var tailOut: FileOutputStream? = null
        val tailDigest = MessageDigest.getInstance("SHA-256")
        var tailBytes = 0L
        var published = false

        val sink = object : OutputStream() {
            override fun write(b: Int) {
                write(byteArrayOf(b.toByte()), 0, 1)
            }

            override fun write(b: ByteArray, off: Int, len: Int) {
                if (len <= 0) return
                totalWritten += len.toLong()
                if (mismatch) return

                var cursor = off
                var remaining = len
                while (remaining > 0 && prefixIndex < prefixChain.size) {
                    val active = prefixStream ?: break
                    val toCompare = minOf(remaining.toLong(), minOf(prefixRemaining, compareBuf.size.toLong())).toInt()
                    var readSoFar = 0
                    while (readSoFar < toCompare) {
                        val n = active.read(compareBuf, readSoFar, toCompare - readSoFar)
                        if (n < 0) {
                            mismatch = true
                            return
                        }
                        readSoFar += n
                    }
                    for (i in 0 until toCompare) {
                        if (b[cursor + i] != compareBuf[i]) {
                            mismatch = true
                            return
                        }
                    }
                    cursor += toCompare
                    remaining -= toCompare
                    prefixRemaining -= toCompare.toLong()
                    if (prefixRemaining == 0L) {
                        active.close()
                        prefixStream = null
                        prefixIndex++
                        if (prefixIndex < prefixChain.size) {
                            prefixStream = BufferedInputStream(FileInputStream(prefixChain[prefixIndex].file), STREAM_BUFFER_BYTES)
                            prefixRemaining = prefixChain[prefixIndex].range.byteCount
                        }
                    }
                }

                if (remaining > 0) {
                    if (tailOut == null) {
                        tempTail = File.createTempFile("logger-", ".tmp", directory)
                        tailOut = FileOutputStream(tempTail!!)
                    }
                    tailOut!!.write(b, cursor, remaining)
                    tailDigest.update(b, cursor, remaining)
                    tailBytes += remaining.toLong()
                }
            }
        }

        try {
            writer(sink)
            try { prefixStream?.close() } catch (_: Exception) {}
            prefixStream = null
            tailOut?.let { out ->
                out.flush()
                out.fd.sync()
                out.close()
            }
            tailOut = null

            if (mismatch || totalWritten != range.byteCount || prefixIndex != prefixChain.size) {
                return null
            }

            val tailStartSeq = prefixChain.last().range.endSeq + 1
            if (tailBytes == 0L) {
                if (tailStartSeq != range.endSeq + 1) return null
                prefixChain.forEach(onVerifiedPrefix)
                return prefixChain.last()
            }
            if (tailStartSeq > range.endSeq) return null

            val tailFile = tempTail ?: return null
            val tailSha = tailDigest.digest().joinToString("") { "%02x".format(it) }
            check(tailFile.length() == tailBytes && sha256File(tailFile) == tailSha) {
                "Logger archive verification failed"
            }

            val tailRange = ChunkRangeMetadata(
                startSeq = tailStartSeq,
                endSeq = range.endSeq,
                byteCount = tailBytes
            )
            prefixChain.forEach(onVerifiedPrefix)
            val destination = publishStagedFile(directory, deviceKey, tailRange, tailFile, tailSha)
            published = true
            return destination
        } finally {
            try { prefixStream?.close() } catch (_: Exception) {}
            try { tailOut?.close() } catch (_: Exception) {}
            if (!published) {
                tempTail?.let { if (it.exists()) it.delete() }
            }
        }
    }

    /**
     * Streaming counterpart to [store]: writes incoming bytes directly to disk in bounded memory,
     * verifies byte count and SHA-256 on disk, and publishes atomically.
     */
    @Synchronized
    @Throws(IOException::class)
    fun storeStream(
        deviceId: String,
        range: ChunkRangeMetadata,
        writer: (OutputStream) -> Unit
    ): ArchivedChunk {
        require(deviceId.isNotBlank()) { "Band device identity is required" }
        require(range.startSeq >= 0 && range.endSeq >= range.startSeq) { "Invalid logger sequence range" }
        require(range.byteCount > 0L) { "Cannot archive an empty logger range" }
        val maxBytes = (range.endSeq - range.startSeq + 1) * LoggerProtocol.MAX_BYTES_PER_CHUNK
        require(range.byteCount <= maxBytes) { "Logger range exceeds the SDK chunk size bound" }

        val deviceKey = deviceKeyFor(deviceId)
        val directory = File(root, deviceKey)
        if (!directory.exists() && !directory.mkdirs()) throw IOException("Unable to create logger archive directory")

        val temporary = File.createTempFile("logger-", ".tmp", directory)
        val digest = MessageDigest.getInstance("SHA-256")
        var written = 0L
        var published = false
        try {
            FileOutputStream(temporary).use { fos ->
                val countingOut = object : OutputStream() {
                    override fun write(b: Int) {
                        fos.write(b)
                        digest.update(b.toByte())
                        written++
                    }

                    override fun write(b: ByteArray, off: Int, len: Int) {
                        if (len <= 0) return
                        fos.write(b, off, len)
                        digest.update(b, off, len)
                        written += len.toLong()
                    }
                }
                writer(countingOut)
                fos.flush()
                fos.fd.sync()
            }
            require(written == range.byteCount) {
                "Logger byte count ${range.byteCount} does not match received $written bytes"
            }
            val sha = digest.digest().joinToString("") { "%02x".format(it) }
            check(temporary.length() == range.byteCount && sha256File(temporary) == sha) {
                "Logger archive verification failed"
            }
            val result = publishStagedFile(directory, deviceKey, range, temporary, sha)
            published = true
            return result
        } finally {
            if (!published && temporary.exists()) temporary.delete()
        }
    }

    private fun publishStagedFile(
        directory: File,
        deviceKey: String,
        range: ChunkRangeMetadata,
        stagedFile: File,
        digest: String
    ): ArchivedChunk {
        val fileName = String.format(Locale.US, "%08X-%08X.bin", range.startSeq, range.endSeq)
        val destination = File(directory, fileName)
        if (destination.exists()) {
            if (destination.length() != range.byteCount || sha256File(destination) != digest) {
                throw IllegalStateException("Archived logger range conflicts with existing local data")
            }
            stagedFile.delete()
            return ArchivedChunk(deviceKey, range, destination, digest)
        }
        try {
            Files.move(stagedFile.toPath(), destination.toPath(), StandardCopyOption.ATOMIC_MOVE)
        } catch (_: AtomicMoveNotSupportedException) {
            Files.move(stagedFile.toPath(), destination.toPath())
        }
        return ArchivedChunk(deviceKey, range, destination, digest)
    }

    fun openVerifiedStream(archived: ArchivedChunk): InputStream {
        require(archived.file.length() == archived.range.byteCount) { "Archived logger range is truncated" }
        require(sha256File(archived.file) == archived.sha256) { "Archived logger range checksum mismatch" }
        return BufferedInputStream(FileInputStream(archived.file), STREAM_BUFFER_BYTES)
    }

    fun read(archived: ArchivedChunk): ByteArray {
        val bytes = archived.file.readBytes()
        require(bytes.size.toLong() == archived.range.byteCount) { "Archived logger range is truncated" }
        require(sha256(bytes) == archived.sha256) { "Archived logger range checksum mismatch" }
        return bytes
    }

    private fun sha256File(file: File): String {
        val md = MessageDigest.getInstance("SHA-256")
        val buf = ByteArray(STREAM_BUFFER_BYTES)
        FileInputStream(file).use { input ->
            while (true) {
                val n = input.read(buf)
                if (n < 0) break
                if (n > 0) md.update(buf, 0, n)
            }
        }
        return md.digest().joinToString("") { "%02x".format(it) }
    }

    private fun sha256(bytes: ByteArray): String = MessageDigest.getInstance("SHA-256")
        .digest(bytes)
        .joinToString("") { "%02x".format(it) }

    private companion object {
        const val STREAM_BUFFER_BYTES = 32 * 1024
        val RANGE_FILE_NAME = Regex("([0-9A-F]{8})-([0-9A-F]{8})\\.bin")
    }
}