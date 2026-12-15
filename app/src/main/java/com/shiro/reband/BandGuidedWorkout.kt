package com.shiro.reband

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.UUID

/**
 * Guided Workout completion triggers matching Band 2 Main-App-5202 FUN_0010e23a:
 *   0 = Manual (advance via Band Action button)
 *   1 = Seconds (countdown timer)
 *   2 = Repetitions (rep counter)
 *   3 = Meters (distance)
 *   4 = Calories
 */
enum class GuidedCompletionType(val code: Int, val label: String, val unitSuffix: String) {
    MANUAL(0, "Manual", "button"),
    SECONDS(1, "Timed", "sec"),
    REPS(2, "Reps", "reps"),
    METERS(3, "Distance", "m"),
    CALORIES(4, "Calories", "kcal");

    companion object {
        fun fromCode(code: Int): GuidedCompletionType =
            entries.firstOrNull { it.code == code } ?: MANUAL
    }
}

data class GuidedWorkoutExercise(
    val id: String = UUID.randomUUID().toString(),
    val name: String,
    val completionType: GuidedCompletionType = GuidedCompletionType.SECONDS,
    val completionValue: Int = 30,
    val isRest: Boolean = false
)

data class GuidedWorkoutCircuit(
    val id: String = UUID.randomUUID().toString(),
    val name: String,
    val rounds: Int = 1,
    val exercises: List<GuidedWorkoutExercise>
)

data class GuidedWorkoutPlan(
    val id: String = UUID.randomUUID().toString(),
    val name: String,
    val subtitle: String = "Custom Workout",
    val circuits: List<GuidedWorkoutCircuit>,
    val updatedAtMs: Long = System.currentTimeMillis()
) {
    val totalSteps: Int
        get() = circuits.sumOf { it.exercises.size * it.rounds.coerceAtLeast(1) }

    val estimatedMinutes: Int
        get() {
            var totalSec = 0
            for (c in circuits) {
                val r = c.rounds.coerceAtLeast(1)
                for (ex in c.exercises) {
                    totalSec += r * when (ex.completionType) {
                        GuidedCompletionType.SECONDS -> ex.completionValue.coerceAtLeast(5)
                        GuidedCompletionType.REPS -> (ex.completionValue.coerceAtLeast(1) * 3)
                        GuidedCompletionType.METERS -> (ex.completionValue / 3).coerceAtLeast(20)
                        GuidedCompletionType.CALORIES -> (ex.completionValue * 5).coerceAtLeast(20)
                        GuidedCompletionType.MANUAL -> 30
                    }
                }
            }
            return (totalSec / 60).coerceAtLeast(1)
        }
}

/**
 * Exact Microsoft Band Version 2 Guided Workout binary compiler & decoder,
 * reverse-engineered from Band 2 firmware Main-App-5202:
 *   - FUN_0010b392 / FUN_0010b444: 24-byte header (magic 0xF2C7, version 2, sectionCount=4, IEEE CRC-32 init 0)
 *   - FUN_0010b320: 40-byte section directory (tags -5 Plan, -4 Circuits, -3 Exercises, -2 Strings)
 *   - FUN_0010b56c / FUN_0010b5e4: 41-byte (0x29) Plan record
 *   - FUN_0010b71c / FUN_0010b792: 23-byte (0x17) Circuit records
 *   - FUN_0010b8d6 / FUN_0010b90a: 22-byte (0x16) Exercise records
 *   - UTF-16LE deduplicated string table
 */
object BandGuidedWorkoutEncoder {

    const val MAGIC: Int = 0xF2C7
    const val VERSION: Int = 2
    const val HEADER_SIZE: Int = 0x18          // 24 bytes
    const val SECTION_DIR_SIZE: Int = 0x28     // 4 * 10 = 40 bytes
    const val PLAN_RECORD_SIZE: Int = 0x29     // 41 bytes (v2)
    const val CIRCUIT_RECORD_SIZE: Int = 0x17  // 23 bytes (v2)
    const val EXERCISE_RECORD_SIZE: Int = 0x16 // 22 bytes (v2)

    const val TAG_PLAN: Short = -5
    const val TAG_CIRCUITS: Short = -4
    const val TAG_EXERCISES: Short = -3
    const val TAG_STRINGS: Short = -2

    private const val MAX_STRING_BYTES = 254 // uint8 byte length, even for UTF-16LE

    private val CRC32_TABLE: IntArray = IntArray(256) { i ->
        var c = i
        repeat(8) {
            c = if ((c and 1) != 0) (c ushr 1) xor 0xEDB88320.toInt() else (c ushr 1)
        }
        c
    }

    /**
     * Exact Band 2 firmware CRC-32 (FUN_00100334): IEEE 802.3 polynomial 0xEDB88320,
     * initial value 0, no final XOR.
     */
    fun computeBandCrc32(data: ByteArray, initial: Int = 0): Int {
        var crc = initial
        for (b in data) {
            val idx = (crc xor (b.toInt() and 0xFF)) and 0xFF
            crc = CRC32_TABLE[idx] xor (crc ushr 8)
        }
        return crc
    }

    private class StringPool {
        private val out = ByteArrayOutputStream()
        private val offsets = LinkedHashMap<String, Pair<Int, Int>>() // text -> (offset, byteLen)

        fun intern(raw: String): Pair<Int, Int> {
            val trimmed = raw.trim()
            if (trimmed.isEmpty()) return 0 to 0
            offsets[trimmed]?.let { return it }

            var utf16 = trimmed.toByteArray(Charsets.UTF_16LE)
            if (utf16.size > MAX_STRING_BYTES) {
                utf16 = utf16.copyOf(MAX_STRING_BYTES and 1.inv())
            }
            val offset = out.size()
            out.write(utf16)
            val entry = offset to utf16.size
            offsets[trimmed] = entry
            return entry
        }

        fun toByteArray(): ByteArray = out.toByteArray()
    }

    /**
     * Compiles a [GuidedWorkoutPlan] into a ready-to-upload Band Version 2 binary file.
     * Circuits with rounds > 1 are expanded into sequential rounds ("Circuit (1/3)", "Circuit (2/3)", ...)
     * so every round displays cleanly on the Band wrist screen.
     */
    fun encode(plan: GuidedWorkoutPlan): ByteArray {
        require(plan.circuits.isNotEmpty()) { "Workout plan must have at least one circuit." }

        val expandedCircuits = mutableListOf<Pair<String, List<GuidedWorkoutExercise>>>()
        for (circuit in plan.circuits) {
            if (circuit.exercises.isEmpty()) continue
            val rounds = circuit.rounds.coerceIn(1, 20)
            if (rounds == 1) {
                expandedCircuits.add(circuit.name to circuit.exercises)
            } else {
                for (r in 1..rounds) {
                    expandedCircuits.add("${circuit.name} ($r/$rounds)" to circuit.exercises)
                }
            }
        }
        require(expandedCircuits.isNotEmpty()) { "Workout plan must contain at least one exercise." }

        val stringPool = StringPool()
        val (planNameOff, planNameLen) = stringPool.intern(plan.name.ifBlank { "Guided Workout" })
        val (planSubOff, planSubLen) = stringPool.intern(plan.subtitle)
        val (planDescOff, planDescLen) = stringPool.intern("Workout Complete")
        val (planExtraOff, planExtraLen) = stringPool.intern("")

        // Encode circuits + exercises
        val circuitsBuf = ByteArrayOutputStream()
        val exercisesBuf = ByteArrayOutputStream()
        var runningExerciseOffset = 0
        var nextExerciseId = 1

        expandedCircuits.forEachIndexed { cIdx, (circuitName, exercises) ->
            val (cName1Off, cName1Len) = stringPool.intern(circuitName)
            val (cName2Off, cName2Len) = stringPool.intern("")

            val cRec = ByteBuffer.allocate(CIRCUIT_RECORD_SIZE).order(ByteOrder.LITTLE_ENDIAN)
            cRec.putInt(cIdx + 1)                          // 0x00: circuitId
            cRec.putInt(0)                                 // 0x04: circuitFlags
            cRec.putShort(exercises.size.toShort())        // 0x08: exerciseCount
            cRec.putShort(runningExerciseOffset.toShort()) // 0x0A: firstExerciseRelOffset
            cRec.put(cName1Len.toByte())                   // 0x0C: name1Len
            cRec.putShort(cName1Off.toShort())             // 0x0D: name1Off
            cRec.put(cName2Len.toByte())                   // 0x0F: name2Len
            cRec.putShort(cName2Off.toShort())             // 0x10: name2Off
            cRec.put(0.toByte())                           // 0x12: completionType (0 = all exercises once)
            cRec.putInt(0)                                 // 0x13: completionValue
            circuitsBuf.write(cRec.array())

            for (ex in exercises) {
                val (exNameOff, exNameLen) = stringPool.intern(ex.name.ifBlank { if (ex.isRest) "Rest" else "Exercise" })
                val eRec = ByteBuffer.allocate(EXERCISE_RECORD_SIZE).order(ByteOrder.LITTLE_ENDIAN)
                eRec.putInt(nextExerciseId++)              // 0x00: exerciseId
                eRec.putShort(if (ex.isRest) 1 else 0)     // 0x04: flags
                eRec.put(0.toByte())                       // 0x06: subType
                eRec.put(if (ex.isRest) 1 else 0)          // 0x07: isRest / do-not-count
                eRec.putInt(0)                             // 0x08: secondary metadata
                eRec.put(exNameLen.toByte())               // 0x0C: nameLen
                eRec.putInt(exNameOff)                     // 0x0D: nameOffset (uint32)
                eRec.put(ex.completionType.code.toByte())  // 0x11: completionType
                eRec.putInt(ex.completionValue.coerceAtLeast(0)) // 0x12: completionValue
                exercisesBuf.write(eRec.array())
                runningExerciseOffset += EXERCISE_RECORD_SIZE
            }
        }

        val circuitsBytes = circuitsBuf.toByteArray()
        val exercisesBytes = exercisesBuf.toByteArray()
        val stringsBytes = stringPool.toByteArray()

        // Plan record (41 bytes)
        val planUuid = runCatching { UUID.fromString(plan.id) }.getOrElse { UUID.randomUUID() }
        val planRec = ByteBuffer.allocate(PLAN_RECORD_SIZE).order(ByteOrder.LITTLE_ENDIAN)
        planRec.put(uuidToBandLeBytes(planUuid))           // 0x00..0x0F: 16-byte GUID
        planRec.put(planNameLen.toByte())                  // 0x10
        planRec.putShort(planNameOff.toShort())            // 0x11
        planRec.put(planSubLen.toByte())                   // 0x13
        planRec.putShort(planSubOff.toShort())             // 0x14
        planRec.put(planDescLen.toByte())                  // 0x16
        planRec.putShort(planDescOff.toShort())            // 0x17
        planRec.put(planExtraLen.toByte())                 // 0x19
        planRec.putShort(planExtraOff.toShort())           // 0x1A
        planRec.putInt(0)                                  // 0x1C: planFlags
        planRec.putShort(expandedCircuits.size.toShort())  // 0x20: circuitCount
        planRec.putShort(0)                                // 0x22: firstCircuitRelOffset
        planRec.put(0.toByte())                            // 0x24: planCompletionType
        planRec.putInt(0)                                  // 0x25: planCompletionValue
        val planBytes = planRec.array()

        // Compute section offsets
        val planOffset = HEADER_SIZE + SECTION_DIR_SIZE
        val circuitsOffset = planOffset + planBytes.size
        val exercisesOffset = circuitsOffset + circuitsBytes.size
        val stringsOffset = exercisesOffset + exercisesBytes.size
        val totalSize = stringsOffset + stringsBytes.size

        val fileBuf = ByteBuffer.allocate(totalSize).order(ByteOrder.LITTLE_ENDIAN)

        // Header (24 bytes) with CRC slot zeroed for checksum computation
        fileBuf.putShort(MAGIC.toShort())                  // 0x00: 0xF2C7
        fileBuf.put(VERSION.toByte())                      // 0x02: version 2
        fileBuf.put(0.toByte())                            // 0x03: flags
        fileBuf.putInt(0)                                  // 0x04: plan index
        fileBuf.putInt(0)                                  // 0x08: reserved
        fileBuf.putInt(4)                                  // 0x0C: section count (must be >= 4)
        fileBuf.putInt(totalSize)                          // 0x10: total size
        fileBuf.putInt(0)                                  // 0x14: CRC32 placeholder

        // Section directory (4 * 10 = 40 bytes)
        fileBuf.putShort(TAG_PLAN);      fileBuf.putInt(planOffset);      fileBuf.putInt(planBytes.size)
        fileBuf.putShort(TAG_CIRCUITS);  fileBuf.putInt(circuitsOffset);  fileBuf.putInt(circuitsBytes.size)
        fileBuf.putShort(TAG_EXERCISES); fileBuf.putInt(exercisesOffset); fileBuf.putInt(exercisesBytes.size)
        fileBuf.putShort(TAG_STRINGS);   fileBuf.putInt(stringsOffset);   fileBuf.putInt(stringsBytes.size)

        // Section payloads
        fileBuf.put(planBytes)
        fileBuf.put(circuitsBytes)
        fileBuf.put(exercisesBytes)
        fileBuf.put(stringsBytes)

        val result = fileBuf.array()
        val crc = computeBandCrc32(result)
        ByteBuffer.wrap(result, 0x14, 4).order(ByteOrder.LITTLE_ENDIAN).putInt(crc)
        return result
    }

    /**
     * Decodes a Version 2 Guided Workout binary file back into a [GuidedWorkoutPlan],
     * validating magic, version, section directory, and CRC-32 identically to Band 2 firmware.
     */
    fun decode(bytes: ByteArray): GuidedWorkoutPlan {
        require(bytes.size >= HEADER_SIZE + SECTION_DIR_SIZE) { "Binary too short (${bytes.size}B)" }
        val buf = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)

        val magic = buf.short.toInt() and 0xFFFF
        require(magic == MAGIC) { "Invalid magic 0x${magic.toString(16)}" }
        val version = buf.get().toInt() and 0xFF
        require(version == VERSION) { "Unsupported version $version" }
        buf.get() // flags
        buf.int   // plan index
        buf.int   // reserved
        val sectionCount = buf.int
        require(sectionCount >= 4) { "Expected >= 4 sections, got $sectionCount" }
        buf.int   // total size
        val storedCrc = buf.int

        val copyForCrc = bytes.copyOf()
        copyForCrc[0x14] = 0; copyForCrc[0x15] = 0; copyForCrc[0x16] = 0; copyForCrc[0x17] = 0
        val computedCrc = computeBandCrc32(copyForCrc)
        require(storedCrc == computedCrc) {
            "CRC mismatch: stored=0x${storedCrc.toString(16)}, computed=0x${computedCrc.toString(16)}"
        }

        var planOffset = -1
        var circuitsOffset = -1
        var exercisesOffset = -1
        var stringsOffset = -1
        repeat(4) {
            val tag = buf.short
            val off = buf.int
            buf.int // size
            when (tag) {
                TAG_PLAN -> planOffset = off
                TAG_CIRCUITS -> circuitsOffset = off
                TAG_EXERCISES -> exercisesOffset = off
                TAG_STRINGS -> stringsOffset = off
                else -> error("Unknown section tag $tag")
            }
        }
        require(planOffset >= 0 && circuitsOffset >= 0 && exercisesOffset >= 0 && stringsOffset >= 0) {
            "Missing required sections"
        }

        fun readStr(relOffset: Int, byteLen: Int): String {
            if (byteLen <= 0) return ""
            val start = stringsOffset + relOffset
            return String(bytes, start, byteLen, Charsets.UTF_16LE)
        }

        val pBuf = ByteBuffer.wrap(bytes, planOffset, PLAN_RECORD_SIZE).order(ByteOrder.LITTLE_ENDIAN)
        val guidBytes = ByteArray(16)
        pBuf.get(guidBytes)
        val planNameLen = pBuf.get().toInt() and 0xFF
        val planNameOff = pBuf.short.toInt() and 0xFFFF
        val planSubLen = pBuf.get().toInt() and 0xFF
        val planSubOff = pBuf.short.toInt() and 0xFFFF
        pBuf.get(); pBuf.short // desc
        pBuf.get(); pBuf.short // extra
        pBuf.int // flags
        val circuitCount = pBuf.short.toInt() and 0xFFFF
        val firstCircuitRel = pBuf.short.toInt() and 0xFFFF

        val circuits = mutableListOf<GuidedWorkoutCircuit>()
        for (cIdx in 0 until circuitCount) {
            val cPos = circuitsOffset + firstCircuitRel + cIdx * CIRCUIT_RECORD_SIZE
            val cBuf = ByteBuffer.wrap(bytes, cPos, CIRCUIT_RECORD_SIZE).order(ByteOrder.LITTLE_ENDIAN)
            cBuf.int // circuitId
            cBuf.int // circuitFlags
            val exCount = cBuf.short.toInt() and 0xFFFF
            val firstExRel = cBuf.short.toInt() and 0xFFFF
            val cName1Len = cBuf.get().toInt() and 0xFF
            val cName1Off = cBuf.short.toInt() and 0xFFFF

            val exercises = mutableListOf<GuidedWorkoutExercise>()
            for (eIdx in 0 until exCount) {
                val ePos = exercisesOffset + firstExRel + eIdx * EXERCISE_RECORD_SIZE
                val eBuf = ByteBuffer.wrap(bytes, ePos, EXERCISE_RECORD_SIZE).order(ByteOrder.LITTLE_ENDIAN)
                eBuf.int // exerciseId
                val flags = eBuf.short.toInt() and 0xFFFF
                eBuf.get() // subType
                val isRest = (eBuf.get().toInt() and 0xFF) != 0 || (flags and 1) != 0
                eBuf.int // secondary
                val exNameLen = eBuf.get().toInt() and 0xFF
                val exNameOff = eBuf.int
                val compType = GuidedCompletionType.fromCode(eBuf.get().toInt() and 0xFF)
                val compVal = eBuf.int
                exercises.add(
                    GuidedWorkoutExercise(
                        name = readStr(exNameOff, exNameLen),
                        completionType = compType,
                        completionValue = compVal,
                        isRest = isRest
                    )
                )
            }
            circuits.add(
                GuidedWorkoutCircuit(
                    name = readStr(cName1Off, cName1Len),
                    rounds = 1,
                    exercises = exercises
                )
            )
        }

        return GuidedWorkoutPlan(
            id = bandLeBytesToUuid(guidBytes).toString(),
            name = readStr(planNameOff, planNameLen),
            subtitle = readStr(planSubOff, planSubLen),
            circuits = circuits
        )
    }

    private fun uuidToBandLeBytes(uuid: UUID): ByteArray {
        val msb = uuid.mostSignificantBits
        val lsb = uuid.leastSignificantBits
        val out = ByteArray(16)
        // Data1 (uint32 LE)
        out[0] = ((msb ushr 32) and 0xFF).toByte()
        out[1] = ((msb ushr 40) and 0xFF).toByte()
        out[2] = ((msb ushr 48) and 0xFF).toByte()
        out[3] = ((msb ushr 56) and 0xFF).toByte()
        // Data2 (uint16 LE)
        out[4] = ((msb ushr 16) and 0xFF).toByte()
        out[5] = ((msb ushr 24) and 0xFF).toByte()
        // Data3 (uint16 LE)
        out[6] = (msb and 0xFF).toByte()
        out[7] = ((msb ushr 8) and 0xFF).toByte()
        // Data4 (8 bytes BE)
        for (i in 0..7) {
            out[8 + i] = ((lsb ushr (56 - i * 8)) and 0xFF).toByte()
        }
        return out
    }

    private fun bandLeBytesToUuid(b: ByteArray): UUID {
        val d1 = ((b[3].toLong() and 0xFF) shl 24) or ((b[2].toLong() and 0xFF) shl 16) or
            ((b[1].toLong() and 0xFF) shl 8) or (b[0].toLong() and 0xFF)
        val d2 = ((b[5].toLong() and 0xFF) shl 8) or (b[4].toLong() and 0xFF)
        val d3 = ((b[7].toLong() and 0xFF) shl 8) or (b[6].toLong() and 0xFF)
        val msb = (d1 shl 32) or (d2 shl 16) or d3
        var lsb = 0L
        for (i in 0..7) {
            lsb = (lsb shl 8) or (b[8 + i].toLong() and 0xFF)
        }
        return UUID(msb, lsb)
    }
}

/**
 * Local JSON store for Guided Workout plans with built-in starter templates.
 */
object GuidedWorkoutRepository {

    private const val PREFS_NAME = "guided_workouts_prefs"
    private const val KEY_PLANS_JSON = "plans_json"
    private const val KEY_SEEDED = "starter_plans_seeded"

    fun loadPlans(context: Context): List<GuidedWorkoutPlan> {
        val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        if (!prefs.getBoolean(KEY_SEEDED, false)) {
            val starters = defaultStarterPlans()
            savePlans(context, starters)
            prefs.edit().putBoolean(KEY_SEEDED, true).apply()
            return starters
        }
        val raw = prefs.getString(KEY_PLANS_JSON, null) ?: return emptyList()
        return runCatching { decodeJson(raw) }.getOrElse { defaultStarterPlans() }
    }

    fun savePlans(context: Context, plans: List<GuidedWorkoutPlan>) {
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit()
            .putString(KEY_PLANS_JSON, encodeJson(plans))
            .putBoolean(KEY_SEEDED, true)
            .apply()
    }

    internal fun encodeJson(plans: List<GuidedWorkoutPlan>): String {
        val arr = JSONArray()
        for (p in plans) {
            arr.put(JSONObject().apply {
                put("id", p.id)
                put("name", p.name)
                put("subtitle", p.subtitle)
                put("updatedAtMs", p.updatedAtMs)
                put("circuits", JSONArray().apply {
                    for (c in p.circuits) {
                        put(JSONObject().apply {
                            put("id", c.id)
                            put("name", c.name)
                            put("rounds", c.rounds)
                            put("exercises", JSONArray().apply {
                                for (ex in c.exercises) {
                                    put(JSONObject().apply {
                                        put("id", ex.id)
                                        put("name", ex.name)
                                        put("completionType", ex.completionType.code)
                                        put("completionValue", ex.completionValue)
                                        put("isRest", ex.isRest)
                                    })
                                }
                            })
                        })
                    }
                })
            })
        }
        return arr.toString()
    }

    internal fun decodeJson(raw: String): List<GuidedWorkoutPlan> {
        val arr = JSONArray(raw)
        val out = mutableListOf<GuidedWorkoutPlan>()
        for (i in 0 until arr.length()) {
            val po = arr.getJSONObject(i)
            val cArr = po.optJSONArray("circuits") ?: JSONArray()
            val circuits = mutableListOf<GuidedWorkoutCircuit>()
            for (j in 0 until cArr.length()) {
                val co = cArr.getJSONObject(j)
                val eArr = co.optJSONArray("exercises") ?: JSONArray()
                val exercises = mutableListOf<GuidedWorkoutExercise>()
                for (k in 0 until eArr.length()) {
                    val eo = eArr.getJSONObject(k)
                    exercises.add(
                        GuidedWorkoutExercise(
                            id = eo.optString("id", UUID.randomUUID().toString()),
                            name = eo.optString("name", "Exercise"),
                            completionType = GuidedCompletionType.fromCode(eo.optInt("completionType", 1)),
                            completionValue = eo.optInt("completionValue", 30),
                            isRest = eo.optBoolean("isRest", false)
                        )
                    )
                }
                circuits.add(
                    GuidedWorkoutCircuit(
                        id = co.optString("id", UUID.randomUUID().toString()),
                        name = co.optString("name", "Circuit"),
                        rounds = co.optInt("rounds", 1).coerceIn(1, 20),
                        exercises = exercises
                    )
                )
            }
            out.add(
                GuidedWorkoutPlan(
                    id = po.optString("id", UUID.randomUUID().toString()),
                    name = po.optString("name", "Guided Workout"),
                    subtitle = po.optString("subtitle", "Custom Workout"),
                    circuits = circuits,
                    updatedAtMs = po.optLong("updatedAtMs", System.currentTimeMillis())
                )
            )
        }
        return out
    }

    fun defaultStarterPlans(): List<GuidedWorkoutPlan> = listOf(
        GuidedWorkoutPlan(
            id = "8c1e4a20-7f12-4c9a-9a01-000000000001",
            name = "7-Minute HIIT",
            subtitle = "Full-body bodyweight circuit",
            circuits = listOf(
                GuidedWorkoutCircuit(
                    name = "HIIT Circuit",
                    rounds = 1,
                    exercises = listOf(
                        GuidedWorkoutExercise(name = "Jumping Jacks", completionType = GuidedCompletionType.SECONDS, completionValue = 30),
                        GuidedWorkoutExercise(name = "Rest", completionType = GuidedCompletionType.SECONDS, completionValue = 10, isRest = true),
                        GuidedWorkoutExercise(name = "Wall Sit", completionType = GuidedCompletionType.SECONDS, completionValue = 30),
                        GuidedWorkoutExercise(name = "Rest", completionType = GuidedCompletionType.SECONDS, completionValue = 10, isRest = true),
                        GuidedWorkoutExercise(name = "Push-ups", completionType = GuidedCompletionType.SECONDS, completionValue = 30),
                        GuidedWorkoutExercise(name = "Rest", completionType = GuidedCompletionType.SECONDS, completionValue = 10, isRest = true),
                        GuidedWorkoutExercise(name = "Bodyweight Squats", completionType = GuidedCompletionType.SECONDS, completionValue = 30),
                        GuidedWorkoutExercise(name = "Rest", completionType = GuidedCompletionType.SECONDS, completionValue = 10, isRest = true),
                        GuidedWorkoutExercise(name = "Plank", completionType = GuidedCompletionType.SECONDS, completionValue = 30),
                        GuidedWorkoutExercise(name = "Rest", completionType = GuidedCompletionType.SECONDS, completionValue = 10, isRest = true),
                        GuidedWorkoutExercise(name = "High Knees", completionType = GuidedCompletionType.SECONDS, completionValue = 30),
                        GuidedWorkoutExercise(name = "Rest", completionType = GuidedCompletionType.SECONDS, completionValue = 10, isRest = true),
                        GuidedWorkoutExercise(name = "Lunges", completionType = GuidedCompletionType.SECONDS, completionValue = 30)
                    )
                )
            )
        ),
        GuidedWorkoutPlan(
            id = "8c1e4a20-7f12-4c9a-9a01-000000000002",
            name = "Upper Body Strength",
            subtitle = "3-round push & core",
            circuits = listOf(
                GuidedWorkoutCircuit(
                    name = "Strength Set",
                    rounds = 3,
                    exercises = listOf(
                        GuidedWorkoutExercise(name = "Push-ups", completionType = GuidedCompletionType.REPS, completionValue = 15),
                        GuidedWorkoutExercise(name = "Tricep Dips", completionType = GuidedCompletionType.REPS, completionValue = 12),
                        GuidedWorkoutExercise(name = "Shoulder Taps", completionType = GuidedCompletionType.REPS, completionValue = 20),
                        GuidedWorkoutExercise(name = "Rest", completionType = GuidedCompletionType.SECONDS, completionValue = 45, isRest = true)
                    )
                )
            )
        ),
        GuidedWorkoutPlan(
            id = "8c1e4a20-7f12-4c9a-9a01-000000000003",
            name = "Core & Abs",
            subtitle = "2-round core stability",
            circuits = listOf(
                GuidedWorkoutCircuit(
                    name = "Core Circuit",
                    rounds = 2,
                    exercises = listOf(
                        GuidedWorkoutExercise(name = "Forearm Plank", completionType = GuidedCompletionType.SECONDS, completionValue = 45),
                        GuidedWorkoutExercise(name = "Bicycle Crunches", completionType = GuidedCompletionType.REPS, completionValue = 20),
                        GuidedWorkoutExercise(name = "Dead Bug", completionType = GuidedCompletionType.REPS, completionValue = 16),
                        GuidedWorkoutExercise(name = "Rest", completionType = GuidedCompletionType.SECONDS, completionValue = 30, isRest = true)
                    )
                )
            )
        ),
        GuidedWorkoutPlan(
            id = "8c1e4a20-7f12-4c9a-9a01-000000000004",
            name = "Morning Mobility",
            subtitle = "5-minute stretch & wake-up",
            circuits = listOf(
                GuidedWorkoutCircuit(
                    name = "Stretch Flow",
                    rounds = 1,
                    exercises = listOf(
                        GuidedWorkoutExercise(name = "Cat-Cow Stretch", completionType = GuidedCompletionType.SECONDS, completionValue = 45),
                        GuidedWorkoutExercise(name = "World's Greatest Stretch", completionType = GuidedCompletionType.SECONDS, completionValue = 60),
                        GuidedWorkoutExercise(name = "Child's Pose", completionType = GuidedCompletionType.SECONDS, completionValue = 45),
                        GuidedWorkoutExercise(name = "Standing Forward Fold", completionType = GuidedCompletionType.SECONDS, completionValue = 45)
                    )
                )
            )
        )
    )
}
