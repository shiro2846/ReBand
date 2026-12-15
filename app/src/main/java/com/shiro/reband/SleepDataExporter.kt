package com.shiro.reband

import java.io.OutputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

/** Exports original archive bytes; decoded timestamps cannot safely select a single night yet. */
object SleepDataExporter {
    fun write(
        archive: SleepLogArchive,
        chunks: List<ArchivedChunk>,
        manifestJson: String,
        output: OutputStream,
        liveHeartRate: SleepLiveHeartRateExport? = null
    ) {
        require(chunks.isNotEmpty()) { "No recorded history has been saved for this Band. Sync sleep first." }
        require(chunks.map { it.deviceKey }.distinct().size == 1) { "Cannot export history from different Bands together" }
        require(chunks.map { it.file.name }.distinct().size == chunks.size) { "Duplicate archive file names" }
        require(chunks.all { it.file.name.matches(Regex("[0-9A-F]{8}-[0-9A-F]{8}\\.bin")) }) { "Invalid archive file name" }
        require(liveHeartRate == null || liveHeartRate.deviceKey == chunks.first().deviceKey) {
            "Cannot export live heart rate from another Band"
        }

        ZipOutputStream(output).use { zip ->
            fun entry(name: String, bytes: ByteArray) {
                zip.putNextEntry(ZipEntry(name))
                zip.write(bytes)
                zip.closeEntry()
            }
            entry("manifest.json", manifestJson.toByteArray(Charsets.UTF_8))
            liveHeartRate?.let { entry("live-heart-rate.csv", it.csvBytes) }
            entry("README.txt", """
                Raw Band history export

                raw/ contains unchanged, checksum-verified logger archives in sequence order.
                All locally indexed history for this Band is included. It may contain other activities
                and other nights. Files are not trimmed or joined using unvalidated sleep timestamps.
                The selected sleep session in manifest.json is context, not proof of archive coverage.
                The summary contains stored decoded metrics, not the original 54-byte response.
                When a sleep session is selected, live-heart-rate.csv contains only saved LIVE_BAND
                heart-rate samples for that Band within [session start, session end).
                These timestamps are PHONE RECEIPT TIMES, not Band acquisition times or decoded
                logger timestamps. Transport delay and phone clock changes are not corrected.
                Only readings accepted as locked during live capture were saved; raw optical quality
                is not available in this series. Archive candidates and estimates are excluded.
                The manifest records the exact live-series range, count, SHA-256 and availability.
                A header-only CSV means no saved live samples in that range, not zero heart rate
                or proof of continuous capture. Without a selected session this file is omitted.
                Missing history, raw record timing and sleep-stage decoding may remain unresolved.
                No Band data or local archives were deleted by this export.
            """.trimIndent().toByteArray(Charsets.UTF_8))
            for (chunk in chunks.sortedWith(compareBy({ it.range.startSeq }, { it.range.endSeq }))) {
                entry("raw/${chunk.file.name}", archive.read(chunk))
            }
        }
    }
}
