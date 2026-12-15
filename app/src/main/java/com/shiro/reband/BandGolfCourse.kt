package com.shiro.reband

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.UUID
import kotlin.math.*

data class GolfCoordinate(
    val lat: Double = 0.0,
    val lon: Double = 0.0
) {
    val isValid: Boolean
        get() = (lat != 0.0 || lon != 0.0) && lat in -90.0..90.0 && lon in -180.0..180.0

    fun latE7(): Int = (lat * 1e7).roundToInt()
    fun lonE7(): Int = (lon * 1e7).roundToInt()

    fun distanceMetersTo(other: GolfCoordinate): Double {
        if (!isValid || !other.isValid) return 0.0
        val r = 6371000.0
        val dLat = Math.toRadians(other.lat - lat)
        val dLon = Math.toRadians(other.lon - lon)
        val a = sin(dLat / 2).pow(2) +
            cos(Math.toRadians(lat)) * cos(Math.toRadians(other.lat)) * sin(dLon / 2).pow(2)
        return 2 * r * atan2(sqrt(a), sqrt(1 - a))
    }

    fun distanceYardsTo(other: GolfCoordinate): Int =
        (distanceMetersTo(other) * 1.0936133).roundToInt()

    companion object {
        fun fromE7(latE7: Int, lonE7: Int): GolfCoordinate =
            GolfCoordinate(latE7 / 1e7, lonE7 / 1e7)
    }
}

data class GolfHole(
    val number: Int,
    val name: String = "Hole $number",
    val par: Int = 4,
    val handicap: Int = number,
    val lengthYards: Int = 0,
    val tee: GolfCoordinate = GolfCoordinate(),
    val greenFront: GolfCoordinate = GolfCoordinate(),
    val greenCenter: GolfCoordinate = GolfCoordinate(),
    val greenBack: GolfCoordinate = GolfCoordinate(),
    val waypoints: List<GolfCoordinate> = emptyList()
) {
    fun effectiveLengthYards(): Int {
        if (lengthYards > 0) return lengthYards
        val target = when {
            greenCenter.isValid -> greenCenter
            greenFront.isValid -> greenFront
            else -> return 0
        }
        return if (tee.isValid) tee.distanceYardsTo(target) else 0
    }
}

data class GolfCourse(
    val id: String = UUID.randomUUID().toString(),
    val name: String,
    val city: String = "",
    val teeName: String = "Regular",
    val holes: List<GolfHole>,
    val source: String = "Custom"
) {
    val hasPlaceholderGreens: Boolean get() = source == "OpenStreetMap" &&
        (holes.isEmpty() || mappedGpsHoles == 0 || (holes.size > 1 && holes.all { it.greenCenter == holes.first().greenCenter }))
    val totalPar: Int get() = holes.sumOf { it.par }
    val totalYards: Int get() = holes.sumOf { it.effectiveLengthYards() }
    val mappedGpsHoles: Int get() = holes.count { it.greenCenter.isValid || it.greenFront.isValid }
}

/**
 * Exact Microsoft Band 2 (Envoy) Golf Course binary encoder & decoder,
 * reverse-engineered from Main-App-5202 (FUN_001060e8 / FUN_0010609c / FUN_00106024 /
 * FUN_00106222 / FUN_0010632e / FUN_00105a40).
 *
 * File layout:
 *  - Header (24 bytes):
 *      [0x00] uint16_le magic   = 0x676F ("go")
 *      [0x02] uint8     version = 1
 *      [0x03] uint8     flags   = 0 (yards) or 1 (meters)
 *      [0x04..0x0B]     reserved (8 bytes = 0)
 *      [0x0C] uint32_le dirCount = 3
 *      [0x10] uint32_le reserved = 0
 *      [0x14] uint32_le crc32    (IEEE CRC-32 init=0, no final XOR, over whole file with crc field=0)
 *  - Directory (3 * 10 = 30 bytes):
 *      Entry 0: id=1000  (Course Header, 49 bytes)
 *      Entry 1: id=1001  (Holes Array, N * 136 bytes)
 *      Entry 2: id=-2    (UTF-16LE String Pool)
 *  - Course Record (49 bytes):
 *      [0x00..0x0F] UUID (16B)
 *      [0x10..0x11] reserved (2B)
 *      [0x12] uint8     courseNameByteLen
 *      [0x13] uint16_le courseNamePoolOffset
 *      [0x15] uint8     teeNameByteLen
 *      [0x16] uint16_le teeNamePoolOffset
 *      [0x18] uint32_le totalLength
 *      [0x1C] uint8     totalPar
 *      [0x1D] uint8     flags
 *      [0x1E] uint8     cityByteLen
 *      [0x1F] uint16_le cityPoolOffset
 *      [0x21] uint32_le courseIdHash
 *      [0x25] uint16_le holeCount (1..18)
 *      [0x27] uint16_le holesSectionOffset (0)
 *      [0x29..0x30]     reserved (8B)
 *  - Hole Record (136 bytes = 0x88 per hole):
 *      [0x00..0x0F] Hole UUID (16B)
 *      [0x10] uint16_le holeNamePoolOffset
 *      [0x12] uint8     holeNameByteLen
 *      [0x13] uint8     pad
 *      [0x14] uint8     par
 *      [0x15] uint16_le handicap
 *      [0x17] uint32_le length
 *      [0x1B] uint32_le flags
 *      [0x1F] uint8     pad
 *      [0x20..0x5F] 8 * (int32_le latE7, int32_le lonE7) waypoints/hazards
 *      [0x60..0x67] Green Front  (latE7, lonE7)
 *      [0x68..0x6F] Green Center (latE7, lonE7)
 *      [0x70..0x77] Green Back   (latE7, lonE7)
 *      [0x78..0x7F] Tee Box      (latE7, lonE7)
 *      [0x80..0x87] Pin/Exit     (latE7, lonE7)
 */
object BandGolfCourseCodec {
    const val MAGIC: Short = 0x676F
    const val VERSION: Byte = 1
    const val HEADER_SIZE = 24
    const val DIR_ENTRY_SIZE = 10
    const val DIR_COUNT = 3
    const val COURSE_RECORD_SIZE = 49
    const val HOLE_RECORD_SIZE = 136

    const val SECTION_COURSE: Short = 1000
    const val SECTION_HOLES: Short = 1001
    const val SECTION_STRINGS: Short = -2

    private val CRC_TABLE = IntArray(256) { i ->
        var c = i
        repeat(8) {
            c = if ((c and 1) != 0) (c ushr 1) xor 0xEDB88320.toInt() else (c ushr 1)
        }
        c
    }

    /** Band 2 firmware CRC-32 (FUN_00100334): init = 0, no final XOR. */
    fun crc32Band(data: ByteArray): Int {
        var crc = 0
        for (b in data) {
            crc = CRC_TABLE[(crc xor (b.toInt() and 0xFF)) and 0xFF] xor (crc ushr 8)
        }
        return crc
    }

    private class StringPoolBuilder {
        private val out = ByteArrayOutputStream()
        fun add(text: String, maxChars: Int = 60): Pair<Int, Int> {
            val clean = text.trim().take(maxChars)
            val offset = out.size()
            val bytes = clean.toByteArray(Charsets.UTF_16LE)
            val len = minOf(bytes.size, 254)
            out.write(bytes, 0, len)
            // Null-terminate in pool for safety (length stored separately does not include null)
            out.write(0)
            out.write(0)
            return offset to len
        }
        fun toByteArray(): ByteArray = out.toByteArray()
    }

    private fun uuidBytes(id: String): ByteArray {
        val uuid = runCatching { UUID.fromString(id) }.getOrElse { UUID.nameUUIDFromBytes(id.toByteArray()) }
        return ByteBuffer.allocate(16).order(ByteOrder.LITTLE_ENDIAN)
            .putLong(uuid.mostSignificantBits)
            .putLong(uuid.leastSignificantBits)
            .array()
    }

    private fun putCoord(buf: ByteBuffer, coord: GolfCoordinate) {
        buf.putInt(coord.latE7())
        buf.putInt(coord.lonE7())
    }

    fun encode(course: GolfCourse, useMeters: Boolean = false): ByteArray {
        val holes = course.holes.take(18)
        require(holes.isNotEmpty()) { "Golf course must have at least 1 hole" }

        val pool = StringPoolBuilder()
        val (nameOff, nameLen) = pool.add(course.name.ifBlank { "Golf Course" }, 60)
        val (teeOff, teeLen) = pool.add(course.teeName.ifBlank { "Regular" }, 32)
        val (cityOff, cityLen) = pool.add(course.city, 40)

        val holeStrRefs = holes.map { h ->
            pool.add(h.name.ifBlank { "Hole ${h.number}" }, 24)
        }
        val poolBytes = pool.toByteArray()

        // Course Record (49 bytes)
        val courseBuf = ByteBuffer.allocate(COURSE_RECORD_SIZE).order(ByteOrder.LITTLE_ENDIAN)
        courseBuf.put(uuidBytes(course.id))               // 0x00..0x0F
        courseBuf.putShort(0)                             // 0x10..0x11
        courseBuf.put(nameLen.toByte())                   // 0x12
        courseBuf.putShort(nameOff.toShort())             // 0x13..0x14
        courseBuf.put(teeLen.toByte())                    // 0x15
        courseBuf.putShort(teeOff.toShort())              // 0x16..0x17
        val totalLen = if (useMeters) (course.totalYards * 0.9144).roundToInt() else course.totalYards
        courseBuf.putInt(totalLen)                        // 0x18..0x1B
        courseBuf.put(course.totalPar.coerceIn(1, 255).toByte()) // 0x1C
        courseBuf.put(0.toByte())                         // 0x1D
        courseBuf.put(cityLen.toByte())                   // 0x1E
        courseBuf.putShort(cityOff.toShort())             // 0x1F..0x20
        courseBuf.putInt(course.id.hashCode())            // 0x21..0x24
        courseBuf.putShort(holes.size.toShort())          // 0x25..0x26
        courseBuf.putShort(0)                             // 0x27..0x28
        // 0x29..0x30 left as 0

        // Holes Array (N * 136 bytes)
        val holesBuf = ByteBuffer.allocate(holes.size * HOLE_RECORD_SIZE).order(ByteOrder.LITTLE_ENDIAN)
        holes.forEachIndexed { idx, hole ->
            val recStart = holesBuf.position()
            val (hOff, hLen) = holeStrRefs[idx]
            holesBuf.put(uuidBytes("${course.id}-hole-${hole.number}")) // 0x00..0x0F
            holesBuf.putShort(hOff.toShort())             // 0x10..0x11
            holesBuf.put(hLen.toByte())                   // 0x12
            holesBuf.put(0.toByte())                      // 0x13
            holesBuf.put(hole.par.coerceIn(1, 10).toByte()) // 0x14
            holesBuf.putShort(hole.handicap.coerceIn(1, 18).toShort()) // 0x15..0x16
            val holeLen = if (useMeters) {
                (hole.effectiveLengthYards() * 0.9144).roundToInt()
            } else {
                hole.effectiveLengthYards()
            }
            holesBuf.putInt(holeLen)                      // 0x17..0x1A
            holesBuf.putInt(0)                            // 0x1B..0x1E
            holesBuf.put(0.toByte())                      // 0x1F (align to 0x20)

            // 0x20..0x5F: 8 waypoint/hazard coordinates
            for (w in 0 until 8) {
                putCoord(holesBuf, hole.waypoints.getOrElse(w) { GolfCoordinate() })
            }
            // 0x60..0x87: Green Front, Green Center, Green Back, Tee Box, Pin
            val center = if (hole.greenCenter.isValid) hole.greenCenter else hole.greenFront
            val front = if (hole.greenFront.isValid) hole.greenFront else center
            val back = if (hole.greenBack.isValid) hole.greenBack else center
            putCoord(holesBuf, front)                     // 0x60..0x67
            putCoord(holesBuf, center)                    // 0x68..0x6F
            putCoord(holesBuf, back)                      // 0x70..0x77
            putCoord(holesBuf, hole.tee)                  // 0x78..0x7F
            putCoord(holesBuf, center)                    // 0x80..0x87
            check(holesBuf.position() - recStart == HOLE_RECORD_SIZE)
        }

        val dirSize = DIR_COUNT * DIR_ENTRY_SIZE
        val courseOffset = HEADER_SIZE + dirSize
        val holesOffset = courseOffset + COURSE_RECORD_SIZE
        val poolOffset = holesOffset + holesBuf.capacity()
        val totalSize = poolOffset + poolBytes.size

        val fileBuf = ByteBuffer.allocate(totalSize).order(ByteOrder.LITTLE_ENDIAN)
        // Header (24B)
        fileBuf.putShort(MAGIC)                           // 0x00
        fileBuf.put(VERSION)                              // 0x02
        fileBuf.put(if (useMeters) 1.toByte() else 0.toByte()) // 0x03
        fileBuf.putInt(0)                                 // 0x04
        fileBuf.putInt(0)                                 // 0x08
        fileBuf.putInt(DIR_COUNT)                         // 0x0C
        fileBuf.putInt(totalSize)                         // 0x10
        fileBuf.putInt(0)                                 // 0x14 (CRC placeholder)

        // Section Directory (30B)
        fileBuf.putShort(SECTION_COURSE)
        fileBuf.putInt(courseOffset)
        fileBuf.putInt(COURSE_RECORD_SIZE)

        fileBuf.putShort(SECTION_HOLES)
        fileBuf.putInt(holesOffset)
        fileBuf.putInt(holesBuf.capacity())

        fileBuf.putShort(SECTION_STRINGS)
        fileBuf.putInt(poolOffset)
        fileBuf.putInt(poolBytes.size)

        // Sections
        fileBuf.put(courseBuf.array())
        fileBuf.put(holesBuf.array())
        fileBuf.put(poolBytes)

        val out = fileBuf.array()
        val crc = crc32Band(out)
        ByteBuffer.wrap(out, 0x14, 4).order(ByteOrder.LITTLE_ENDIAN).putInt(crc)
        return out
    }

    fun decode(raw: ByteArray): GolfCourse {
        require(raw.size >= HEADER_SIZE + DIR_COUNT * DIR_ENTRY_SIZE) { "Golf file too small" }
        val buf = ByteBuffer.wrap(raw).order(ByteOrder.LITTLE_ENDIAN)
        val magic = buf.short
        require(magic == MAGIC) { "Invalid golf magic: 0x${magic.toInt().and(0xFFFF).toString(16)}" }
        val version = buf.get()
        require(version == VERSION) { "Unsupported golf version: $version" }
        buf.position(0x0C)
        val dirCount = buf.int
        require(dirCount >= DIR_COUNT) { "Expected >= 3 sections, got $dirCount" }
        buf.position(0x14)
        val storedCrc = buf.int
        val copyForCrc = raw.copyOf()
        for (i in 0x14..0x17) copyForCrc[i] = 0
        val computedCrc = crc32Band(copyForCrc)
        require(storedCrc == computedCrc) { "Golf CRC mismatch" }

        var courseOff = -1
        var holesOff = -1
        var poolOff = -1
        buf.position(HEADER_SIZE)
        repeat(dirCount) {
            val id = buf.short
            val off = buf.int
            buf.int // size
            when (id) {
                SECTION_COURSE -> courseOff = off
                SECTION_HOLES -> holesOff = off
                SECTION_STRINGS -> poolOff = off
            }
        }
        require(courseOff >= 0 && holesOff >= 0 && poolOff >= 0) { "Missing required golf section" }

        fun readPoolStr(relOff: Int, byteLen: Int): String {
            if (byteLen <= 0) return ""
            val abs = poolOff + relOff
            if (abs < 0 || abs + byteLen > raw.size) return ""
            return String(raw, abs, byteLen, Charsets.UTF_16LE).substringBefore('\u0000').trim()
        }

        buf.position(courseOff + 0x12)
        val nameLen = buf.get().toInt() and 0xFF
        val nameOff = buf.short.toInt() and 0xFFFF
        val teeLen = buf.get().toInt() and 0xFF
        val teeOff = buf.short.toInt() and 0xFFFF
        buf.int // totalLen
        buf.get() // totalPar
        buf.get() // flags
        val cityLen = buf.get().toInt() and 0xFF
        val cityOff = buf.short.toInt() and 0xFFFF
        buf.int // courseIdHash
        val holeCount = buf.short.toInt() and 0xFFFF

        val holes = (0 until holeCount).map { i ->
            val base = holesOff + i * HOLE_RECORD_SIZE
            buf.position(base + 0x10)
            val hOff = buf.short.toInt() and 0xFFFF
            val hLen = buf.get().toInt() and 0xFF
            buf.get() // pad
            val par = buf.get().toInt() and 0xFF
            val handicap = buf.short.toInt() and 0xFFFF
            val length = buf.int
            buf.position(base + 0x60)
            val gFront = GolfCoordinate.fromE7(buf.int, buf.int)
            val gCenter = GolfCoordinate.fromE7(buf.int, buf.int)
            val gBack = GolfCoordinate.fromE7(buf.int, buf.int)
            val tee = GolfCoordinate.fromE7(buf.int, buf.int)
            GolfHole(
                number = i + 1,
                name = readPoolStr(hOff, hLen).ifBlank { "Hole ${i + 1}" },
                par = par,
                handicap = handicap,
                lengthYards = length,
                tee = tee,
                greenFront = gFront,
                greenCenter = gCenter,
                greenBack = gBack
            )
        }

        return GolfCourse(
            name = readPoolStr(nameOff, nameLen),
            city = readPoolStr(cityOff, cityLen),
            teeName = readPoolStr(teeOff, teeLen),
            holes = holes,
            source = "Band Binary"
        )
    }
}

object GolfCourseRepository {
    private const val PREFS_NAME = "reband_golf_courses"
    private const val KEY_COURSES_JSON = "courses_json"

    fun loadCourses(context: Context): List<GolfCourse> {
        val raw = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .getString(KEY_COURSES_JSON, null)
        if (raw.isNullOrBlank()) return listOf(defaultStarterCourse())
        return runCatching { parseCoursesJson(raw) }.getOrElse { listOf(defaultStarterCourse()) }
    }

    fun saveCourses(context: Context, courses: List<GolfCourse>) {
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE).edit()
            .putString(KEY_COURSES_JSON, serializeCoursesJson(courses))
            .apply()
    }

    fun serializeCoursesJson(courses: List<GolfCourse>): String {
        val arr = JSONArray()
        for (c in courses) {
            val holesArr = JSONArray()
            for (h in c.holes) {
                holesArr.put(JSONObject().apply {
                    put("number", h.number)
                    put("name", h.name)
                    put("par", h.par)
                    put("handicap", h.handicap)
                    put("lengthYards", h.lengthYards)
                    put("teeLat", h.tee.lat)
                    put("teeLon", h.tee.lon)
                    put("gfLat", h.greenFront.lat)
                    put("gfLon", h.greenFront.lon)
                    put("gcLat", h.greenCenter.lat)
                    put("gcLon", h.greenCenter.lon)
                    put("gbLat", h.greenBack.lat)
                    put("gbLon", h.greenBack.lon)
                })
            }
            arr.put(JSONObject().apply {
                put("id", c.id)
                put("name", c.name)
                put("city", c.city)
                put("teeName", c.teeName)
                put("source", c.source)
                put("holes", holesArr)
            })
        }
        return arr.toString()
    }

    fun parseCoursesJson(raw: String): List<GolfCourse> {
        val arr = JSONArray(raw)
        return List(arr.length()) { i ->
            val o = arr.getJSONObject(i)
            val hArr = o.optJSONArray("holes") ?: JSONArray()
            val holes = List(hArr.length()) { j ->
                val h = hArr.getJSONObject(j)
                GolfHole(
                    number = h.optInt("number", j + 1),
                    name = h.optString("name", "Hole ${j + 1}"),
                    par = h.optInt("par", 4),
                    handicap = h.optInt("handicap", j + 1),
                    lengthYards = h.optInt("lengthYards", 0),
                    tee = GolfCoordinate(h.optDouble("teeLat", 0.0), h.optDouble("teeLon", 0.0)),
                    greenFront = GolfCoordinate(h.optDouble("gfLat", 0.0), h.optDouble("gfLon", 0.0)),
                    greenCenter = GolfCoordinate(h.optDouble("gcLat", 0.0), h.optDouble("gcLon", 0.0)),
                    greenBack = GolfCoordinate(h.optDouble("gbLat", 0.0), h.optDouble("gbLon", 0.0))
                )
            }
            GolfCourse(
                id = o.optString("id", UUID.randomUUID().toString()),
                name = o.optString("name", "Golf Course"),
                city = o.optString("city", ""),
                teeName = o.optString("teeName", "Regular"),
                source = o.optString("source", "Custom"),
                holes = holes
            )
        }
    }

    fun defaultStarterCourse(): GolfCourse = GolfCourse(
        id = "reband-starter-9-hole",
        name = "Starter 9-Hole Practice",
        city = "Sample Course",
        teeName = "White",
        source = "Built-in Sample",
        holes = listOf(
            GolfHole(1, "Hole 1", par = 4, handicap = 5, lengthYards = 385),
            GolfHole(2, "Hole 2", par = 3, handicap = 9, lengthYards = 165),
            GolfHole(3, "Hole 3", par = 5, handicap = 1, lengthYards = 515),
            GolfHole(4, "Hole 4", par = 4, handicap = 3, lengthYards = 410),
            GolfHole(5, "Hole 5", par = 4, handicap = 7, lengthYards = 350),
            GolfHole(6, "Hole 6", par = 3, handicap = 8, lengthYards = 180),
            GolfHole(7, "Hole 7", par = 4, handicap = 4, lengthYards = 395),
            GolfHole(8, "Hole 8", par = 5, handicap = 2, lengthYards = 530),
            GolfHole(9, "Hole 9", par = 4, handicap = 6, lengthYards = 375)
        )
    )
}
