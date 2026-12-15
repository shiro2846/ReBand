package com.shiro.reband

import android.content.Context
import android.content.Intent
import androidx.core.content.FileProvider
import java.io.File
import java.io.FileOutputStream
import java.time.Instant
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import java.time.temporal.ChronoUnit
import java.util.Locale

object TcxExporter {

    private val FILE_DATE_FORMAT: DateTimeFormatter =
        DateTimeFormatter.ofPattern("yyyyMMdd_HHmmss", Locale.US)

    private fun formatIsoUtc(epochMillis: Long): String =
        DateTimeFormatter.ISO_INSTANT.format(Instant.ofEpochMilli(epochMillis).truncatedTo(ChronoUnit.SECONDS))

    fun buildTcxXml(
        session: BandWorkoutSessionEntity,
        trackpoints: List<WorkoutTrackpointEntity>
    ): String {
        val isoStart = formatIsoUtc(session.startTime)
        val sport = if (session.workoutType.equals("Biking", ignoreCase = true)) "Biking" else "Running"

        val sb = StringBuilder()
        sb.append("""<?xml version="1.0" encoding="UTF-8"?>""").append("\n")
        sb.append("""<TrainingCenterDatabase xsi:schemaLocation="http://www.garmin.com/xmlschemas/TrainingCenterDatabase/v2 http://www.garmin.com/xmlschemas/TrainingCenterDatabasev2.xsd" xmlns="http://www.garmin.com/xmlschemas/TrainingCenterDatabase/v2" xmlns:xsi="http://www.w3.org/2001/XMLSchema-instance">""").append("\n")
        sb.append("  <Activities>\n")
        sb.append("""    <Activity Sport="$sport">""").append("\n")
        sb.append("      <Id>").append(isoStart).append("</Id>\n")
        sb.append("""      <Lap StartTime="$isoStart">""").append("\n")
        sb.append("        <TotalTimeSeconds>").append(session.durationSeconds.toDouble()).append("</TotalTimeSeconds>\n")
        sb.append("        <DistanceMeters>").append(session.distanceMeters).append("</DistanceMeters>\n")
        if (session.maxSpeedMps > 0) {
            sb.append("        <MaximumSpeed>").append(session.maxSpeedMps).append("</MaximumSpeed>\n")
        }
        sb.append("        <Calories>").append(session.caloriesBurned).append("</Calories>\n")
        if (session.avgHeartRate > 0) {
            sb.append("        <AverageHeartRateBpm><Value>").append(session.avgHeartRate).append("</Value></AverageHeartRateBpm>\n")
        }
        if (session.maxHeartRate > 0) {
            sb.append("        <MaximumHeartRateBpm><Value>").append(session.maxHeartRate).append("</Value></MaximumHeartRateBpm>\n")
        }
        sb.append("        <Intensity>Active</Intensity>\n")
        sb.append("        <TriggerMethod>Manual</TriggerMethod>\n")

        if (trackpoints.isNotEmpty()) {
            sb.append("        <Track>\n")
            for (tp in trackpoints) {
                sb.append("          <Trackpoint>\n")
                sb.append("            <Time>").append(formatIsoUtc(tp.timestamp)).append("</Time>\n")
                if (tp.latitude != null && tp.longitude != null && (tp.latitude != 0.0 || tp.longitude != 0.0)) {
                    sb.append("            <Position>\n")
                    sb.append("              <LatitudeDegrees>").append(tp.latitude).append("</LatitudeDegrees>\n")
                    sb.append("              <LongitudeDegrees>").append(tp.longitude).append("</LongitudeDegrees>\n")
                    sb.append("            </Position>\n")
                }
                if (tp.altitudeMeters != null) {
                    sb.append("            <AltitudeMeters>").append(tp.altitudeMeters).append("</AltitudeMeters>\n")
                }
                if (tp.heartRateBpm != null && tp.heartRateBpm > 0) {
                    sb.append("            <HeartRateBpm><Value>").append(tp.heartRateBpm).append("</Value></HeartRateBpm>\n")
                }
                if (tp.cadence != null && tp.cadence > 0) {
                    sb.append("            <Cadence>").append(tp.cadence).append("</Cadence>\n")
                }
                sb.append("          </Trackpoint>\n")
            }
            sb.append("        </Track>\n")
        }

        sb.append("      </Lap>\n")
        sb.append("      <Creator xsi:type=\"Device_t\">\n")
        sb.append("        <Name>Microsoft Band 2</Name>\n")
        sb.append("        <UnitId>0</UnitId>\n")
        sb.append("        <ProductID>0</ProductID>\n")
        sb.append("      </Creator>\n")
        sb.append("    </Activity>\n")
        sb.append("  </Activities>\n")
        sb.append("</TrainingCenterDatabase>\n")

        return sb.toString()
    }

    fun exportToFile(
        context: Context,
        session: BandWorkoutSessionEntity,
        trackpoints: List<WorkoutTrackpointEntity>
    ): File {
        val dir = File(context.cacheDir, "tcx_exports")
        if (!dir.exists()) dir.mkdirs()

        val datePrefix = FILE_DATE_FORMAT.format(Instant.ofEpochMilli(session.startTime).atZone(ZoneOffset.systemDefault()))
        val typeSafe = session.workoutType.replace("\\s+".toRegex(), "_")
        val file = File(dir, "band_${datePrefix}_${typeSafe}.tcx")

        val xml = buildTcxXml(session, trackpoints)
        FileOutputStream(file).use { out ->
            out.write(xml.toByteArray(Charsets.UTF_8))
        }
        return file
    }

    fun createShareIntent(context: Context, file: File): Intent {
        val uri = FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", file)
        return Intent(Intent.ACTION_SEND).apply {
            type = "application/vnd.garmin.tcx+xml"
            putExtra(Intent.EXTRA_STREAM, uri)
            putExtra(Intent.EXTRA_SUBJECT, "Microsoft Band 2 Workout - ${file.name}")
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
    }
}
