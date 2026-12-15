package com.shiro.reband

import com.shiro.reband.BandMeTileCustom.MeTileCustomConfig
import java.io.File
import java.io.FileOutputStream
import java.nio.ByteBuffer
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.security.MessageDigest
import java.util.zip.CRC32

/** Persistent, app-private preview data. Never stores the source photo or its URI. */
internal class MeTileCache(root: File, address: String?) {
    private val directory = File(root, "me-tile-v1")
    private val key = MessageDigest.getInstance("SHA-256")
        .digest(address.orEmpty().trim().uppercase().toByteArray())
        .joinToString("") { "%02x".format(it) }
    private val wallpaper = File(directory, "$key.rgb565")
    private val layout = File(directory, "$key.layout")
    private val applied = File(directory, "$key.applied")

    fun readWallpaper(): ByteArray? =
        read(wallpaper, BandClass.ENVOY.meTileByteCount, BandClass.CARGO.meTileByteCount)

    fun writeWallpaper(pixels: ByteArray?) {
        require(pixels == null || pixels.size == BandClass.ENVOY.meTileByteCount ||
            pixels.size == BandClass.CARGO.meTileByteCount)
        write(wallpaper, pixels)
    }

    fun readLayout(): MeTileCustomConfig? = read(layout, BandMeTileCustom.CONFIG_SIZE)
        ?.let(BandMeTileCustom::unpackConfig)?.takeIf { it.active }

    fun writeLayout(config: MeTileCustomConfig) {
        write(layout, config.takeIf { it.active }?.toPayloadBytes())
    }

    // The preview can be an unsent draft, including on upgrades from earlier builds.
    fun readApplied(): MeTileCustomConfig? = read(applied, BandMeTileCustom.CONFIG_SIZE)
        ?.let(BandMeTileCustom::unpackConfig)?.takeIf { it.active }

    fun writeApplied(config: MeTileCustomConfig) {
        write(applied, config.takeIf { it.active }?.toPayloadBytes())
    }

    private fun read(file: File, vararg sizes: Int): ByteArray? {
        if (sizes.none { file.length() == it + 4L }) return null
        val bytes = file.readBytes()
        if (bytes.size - 4 !in sizes) return null
        val checksum = CRC32().apply { update(bytes, 4, bytes.size - 4) }.value.toInt()
        if (ByteBuffer.wrap(bytes).int != checksum) return null
        return bytes.copyOfRange(4, bytes.size)
    }

    private fun write(file: File, bytes: ByteArray?) {
        if (bytes == null) {
            Files.deleteIfExists(file.toPath())
            return
        }
        directory.mkdirs()
        val temp = File.createTempFile("pending-", ".tmp", directory)
        try {
            FileOutputStream(temp).use { stream ->
                val checksum = CRC32().apply { update(bytes) }.value.toInt()
                stream.write(ByteBuffer.allocate(4).putInt(checksum).array())
                stream.write(bytes)
                stream.fd.sync()
            }
            Files.move(temp.toPath(), file.toPath(), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
        } finally {
            temp.delete()
        }
    }

    companion object {
        /** An automatic read can fill an empty cache. Only an explicit Sync replaces local edits. */
        fun preferLocal(local: MeTileCustomConfig, remote: MeTileCustomConfig, explicit: Boolean) =
            local.active && local != remote && !explicit
    }
}
