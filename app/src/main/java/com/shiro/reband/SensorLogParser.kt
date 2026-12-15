package com.shiro.reband

import android.util.Log
import java.io.ByteArrayInputStream
import java.io.InputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.abs

object SensorLogParser {
    private const val TAG = "SensorLogParser"

    /** Band 2 raw logger tag 0x80 emits quality values {0, 5, 8, 10}; >= 5 matches workout lock threshold. */
    const val LOCKED_HR_RAW_QUALITY_THRESHOLD = 5

    enum class LogTag(val id: Int) {
        Timestamp(0x00),
        Timestamp3(0x0D),
        SequenceId(0x0F),
        UtcOffset(0x13),
        SkinTemperature(0x42),
        Waypoint(0x53),
        Sensor(0x68),
        HeartRate(0x80),
        Steps(0x82),
        Sleep(0x99),
        WorkoutSummary(0xA1),
        Counter(0xA4),
        WorkoutMarker(0xD0),
        WorkoutMarker2(0xD2),
        SleepSummary(0xD5),
        Timestamp2(0xE0),
        Timestamp4(0xE2),
        DailySummary(0xE6),
        Unknown(-1);

        companion object {
            private val map = entries.associateBy { it.id }
            fun fromId(id: Int): LogTag = map[id] ?: Unknown
        }
    }

    enum class MarkerAction(val code: Int) {
        Unknown(0), Start(1), End(2), Split(3), Pause(4);

        companion object {
            fun fromCode(code: Int): MarkerAction = entries.firstOrNull { it.code == code } ?: Unknown
        }
    }

    enum class ActivityType(val code: Int, val displayName: String) {
        Unknown(-2, "Activity"),
        None(0, "Activity"),
        Running(4, "Running"),
        Biking(6, "Biking"),
        Walking(16, "Walking"),
        Sleeping(21, "Sleeping"),
        Hike(32, "Hiking"),
        Workout(99, "Workout");

        companion object {
            fun fromCode(code: Int): ActivityType = entries.firstOrNull { it.code == code } ?: Workout
        }
    }

    /**
     * Diagnostic capture of candidate sleep log records (0x99, 0xD5, and Sleeping 0xD0/0xD2 markers).
     * Does not fabricate sessions or stages.
     */
    data class CandidateSleepRecord(
        val tagId: Int,
        val tagName: String,
        val sequenceId: Long?,
        val timestampMillis: Long,
        val utcOffsetMinutes: Int,
        val payloadLength: Int,
        val payloadHex: String
    ) {
        /**
         * Scans this candidate record's little-endian words against a verified firmware summary
         * to identify matching field offsets (duration, asleep, awake, latency, calories, HR, efficiency).
         */
        fun matchKnownSessionAnchors(session: BandSleepSessionEntity): List<String> {
            val bytes = payloadHex.chunked(2).mapNotNull { it.toIntOrNull(16)?.toByte() }.toByteArray()
            if (bytes.size < 4) return emptyList()
            val matches = mutableListOf<String>()

            for (offset in 0..(bytes.size - 4)) {
                val u32 = ByteBuffer.wrap(bytes, offset, 4).order(ByteOrder.LITTLE_ENDIAN).int.toLong() and 0xFFFFFFFFL
                val u32Sec = u32 / 1000L
                if (session.durationSeconds > 0 && u32Sec == session.durationSeconds) {
                    matches += "offset $offset u32=$u32 (~durationSeconds ${session.durationSeconds}s)"
                }
                if (session.timeAsleepSeconds > 0 && u32Sec == session.timeAsleepSeconds) {
                    matches += "offset $offset u32=$u32 (~timeAsleepSeconds ${session.timeAsleepSeconds}s)"
                }
                if (session.timeAwakeSeconds > 0 && u32Sec == session.timeAwakeSeconds) {
                    matches += "offset $offset u32=$u32 (~timeAwakeSeconds ${session.timeAwakeSeconds}s)"
                }
                if (session.timeToFallAsleepSeconds > 0 && u32Sec == session.timeToFallAsleepSeconds) {
                    matches += "offset $offset u32=$u32 (~latencySeconds ${session.timeToFallAsleepSeconds}s)"
                }
                if (session.caloriesBurned > 0 && u32 == session.caloriesBurned) {
                    matches += "offset $offset u32=$u32 (==caloriesBurned)"
                }
                if (session.restingHeartRate > 0 && u32 == session.restingHeartRate) {
                    matches += "offset $offset u32=$u32 (==restingHeartRate)"
                }
                if (session.nativeEfficiency != null && u32 == session.nativeEfficiency.toLong()) {
                    matches += "offset $offset u32=$u32 (==nativeEfficiency)"
                }
            }
            if (bytes.size >= 8) {
                for (offset in 0..(bytes.size - 8)) {
                    val ticks = ByteBuffer.wrap(bytes, offset, 8).order(ByteOrder.LITTLE_ENDIAN).long
                    if (ticks > 116444736000000000L) {
                        val millis = BandTimeUtil.fromFileTimeTicks(ticks)
                        if (kotlin.math.abs(millis - session.endTime) <= 2000L) {
                            matches += "offset $offset FILETIME=$ticks (~session.endTime)"
                        } else if (kotlin.math.abs(millis - session.startTime) <= 2000L) {
                            matches += "offset $offset FILETIME=$ticks (~session.startTime)"
                        }
                    }
                }
            }
            return matches
        }
    }

    /** Summary of timestamp/sequence bounds and candidate sleep records across an archive replay. */
    data class ArchiveCoverageReport(
        val minTimestampMillis: Long?,
        val maxTimestampMillis: Long?,
        val minSequenceId: Long?,
        val maxSequenceId: Long?,
        val tagCounts: Map<Int, Int>,
        val candidateHeartRateSampleCount: Int,
        val candidateSleepRecords: List<CandidateSleepRecord>
    ) {
        /** Timestamp bounds enclose the session; this does not prove uninterrupted record/sample coverage. */
        fun coversSession(session: BandSleepSessionEntity): Boolean {
            val minTs = minTimestampMillis ?: return false
            val maxTs = maxTimestampMillis ?: return false
            return minTs <= session.startTime && maxTs >= session.endTime
        }
    }

    data class ParseResult(
        val workouts: List<BandWorkoutSessionEntity>,
        val trackpoints: Map<String, List<WorkoutTrackpointEntity>>,
        val recoveredSleepSummaries: List<RecoveredSleepSummary>,
        val stepRecords: List<StepRecord> = emptyList(),
        val sleepSamples: List<BandSleepSampleEntity> = emptyList(),
        val rawObservations: List<BandRawObservationEntity> = emptyList(),
        val candidateSleepRecords: List<CandidateSleepRecord> = emptyList(),
        val coverageReport: ArchiveCoverageReport? = null,
        // Older replays used the summary timestamp as a separate session ID.
        val workoutSummaryAliases: Map<String, String> = emptyMap(),
        val unconfirmedWorkoutIds: Set<String> = emptySet()
    ) {
        val sleepSessions: List<BandSleepSessionEntity> get() = recoveredSleepSummaries.map { it.session }
    }

    fun parse(data: ByteArray, deviceKey: String): ParseResult {
        return parse(ByteArrayInputStream(data), deviceKey)
    }

    private class ParsedRecord(
        val tagByte: Int,
        val length: Int,
        val buffer: ByteArray,
        val counterOffsetMs: Long,
        val explicitTimestamp: Long = 0L,
        val streamOffset: Long = 0L
    )

    private class ParsedSequence(
        var id: Long,
        var startTimestamp: Long,
        var endTimestamp: Long = 0L,
        var utcOffsetMinutes: Int = 0
    ) {
        val records = mutableListOf<ParsedRecord>()
        var counterCount: Int = 0
    }

    fun parse(stream: InputStream, deviceKey: String, archives: List<ArchivedChunk> = emptyList()): ParseResult {
        val tagCounts = linkedMapOf<Int, Int>()
        var minTimestampMillis: Long? = null
        var maxTimestampMillis: Long? = null
        var minSequenceId: Long? = null
        var maxSequenceId: Long? = null

        fun recordTimestamp(epochMillis: Long) {
            if (epochMillis <= 0L) return
            minTimestampMillis = minTimestampMillis?.let { minOf(it, epochMillis) } ?: epochMillis
            maxTimestampMillis = maxTimestampMillis?.let { maxOf(it, epochMillis) } ?: epochMillis
        }

        // Pass 1: Stream TLV records into bounded sequences
        val sequences = mutableListOf<ParsedSequence>()
        var currentSequence = ParsedSequence(id = 0L, startTimestamp = 0L)
        var currentUtcOffsetMinutes = 0
        var currentCounterOffsetMs = 0L
        var lastExplicitTimestamp = 0L
        var streamOffset = 0L
        val explicitSummaryStarts = mutableSetOf<Long>()

        while (true) {
            val recordOffset = streamOffset
            val tagByte = stream.read()
            if (tagByte == -1) break
            streamOffset++
            val length = stream.read()
            if (length == -1) break
            streamOffset++

            val buffer = ByteArray(length)
            var readTotal = 0
            while (readTotal < length) {
                val r = stream.read(buffer, readTotal, length - readTotal)
                if (r == -1) break
                readTotal += r
                streamOffset += r
            }
            if (readTotal < length) break

            tagCounts[tagByte] = (tagCounts[tagByte] ?: 0) + 1
            val tag = LogTag.fromId(tagByte)
            val bb = ByteBuffer.wrap(buffer).order(ByteOrder.LITTLE_ENDIAN)

            try {
                when (tag) {
                    LogTag.Timestamp -> {
                        if (length >= 8) {
                            val fileTime = bb.long
                            if (fileTime > 0) {
                                val epoch = BandTimeUtil.fromFileTimeTicks(fileTime)
                                recordTimestamp(epoch)
                                lastExplicitTimestamp = epoch
                                if (currentSequence.startTimestamp == 0L) {
                                    currentSequence.startTimestamp = epoch
                                }
                            }
                        }
                    }

                    LogTag.Timestamp2, LogTag.Timestamp3, LogTag.Timestamp4 -> {
                        if (length >= 9) {
                            bb.get() // skip 1-byte prefix
                            val fileTime = bb.long
                            if (fileTime > 0) {
                                val epoch = BandTimeUtil.fromFileTimeTicks(fileTime)
                                recordTimestamp(epoch)
                                lastExplicitTimestamp = epoch
                                if (currentSequence.startTimestamp == 0L) {
                                    currentSequence.startTimestamp = epoch
                                }
                            }
                        }
                    }

                    LogTag.UtcOffset -> {
                        if (length >= 2) {
                            currentUtcOffsetMinutes = bb.short.toInt()
                            currentSequence.utcOffsetMinutes = currentUtcOffsetMinutes
                        }
                    }

                    LogTag.SequenceId -> {
                        if (length >= 4) {
                            val seq = bb.int.toLong() and 0xFFFFFFFFL
                            currentSequence.id = seq
                            minSequenceId = minSequenceId?.let { minOf(it, seq) } ?: seq
                            maxSequenceId = maxSequenceId?.let { maxOf(it, seq) } ?: seq
                            if (currentSequence.endTimestamp <= currentSequence.startTimestamp && lastExplicitTimestamp > currentSequence.startTimestamp) {
                                currentSequence.endTimestamp = lastExplicitTimestamp
                            }
                            sequences.add(currentSequence)
                            currentSequence = ParsedSequence(
                                id = 0L,
                                startTimestamp = 0L,
                                utcOffsetMinutes = currentUtcOffsetMinutes
                            )
                            currentCounterOffsetMs = 0L
                        }
                    }

                    LogTag.Counter -> {
                        currentCounterOffsetMs += 1000L
                        currentSequence.counterCount++
                        if (currentSequence.startTimestamp > 0L) {
                            recordTimestamp(currentSequence.startTimestamp + currentCounterOffsetMs)
                        }
                        currentSequence.records.add(ParsedRecord(tagByte, length, buffer, currentCounterOffsetMs, lastExplicitTimestamp, recordOffset))
                    }

                    else -> {
                        if (tagByte == LogTag.WorkoutSummary.id && length >= 54) {
                            val fileTime = bb.long
                            if (fileTime > 0L) explicitSummaryStarts.add(BandTimeUtil.fromFileTimeTicks(fileTime))
                        }
                        currentSequence.records.add(ParsedRecord(tagByte, length, buffer, currentCounterOffsetMs, lastExplicitTimestamp, recordOffset))
                    }
                }
            } catch (e: Exception) {
                Log.w(TAG, "Error parsing sensor tag 0x%02X: ${e.message}".format(tagByte))
            }
        }

        if (currentSequence.records.isNotEmpty() || currentSequence.startTimestamp > 0L) {
            if (currentSequence.endTimestamp <= currentSequence.startTimestamp && lastExplicitTimestamp > currentSequence.startTimestamp) {
                currentSequence.endTimestamp = lastExplicitTimestamp
            }
            sequences.add(currentSequence)
        }

        // Anchor sequence durations and sequence IDs
        var autoSeqId = 1L
        for (i in 0 until sequences.size) {
            val seq = sequences[i]
            if (seq.id == 0L) {
                seq.id = autoSeqId++
            }
            if (seq.counterCount == 0 &&
                i + 1 < sequences.size &&
                sequences[i + 1].startTimestamp > seq.startTimestamp &&
                (sequences[i + 1].startTimestamp - seq.startTimestamp) <= 3_600_000L
            ) {
                seq.endTimestamp = maxOf(seq.endTimestamp, sequences[i + 1].startTimestamp)
            } else if (seq.endTimestamp <= seq.startTimestamp) {
                if (i + 1 < sequences.size && sequences[i + 1].startTimestamp > seq.startTimestamp) {
                    seq.endTimestamp = sequences[i + 1].startTimestamp
                } else if (seq.counterCount > 0) {
                    seq.endTimestamp = seq.startTimestamp + (seq.counterCount * 1000L)
                } else if (lastExplicitTimestamp > seq.startTimestamp) {
                    seq.endTimestamp = lastExplicitTimestamp
                }
            }
        }

        // Pass 2: Cadence-spaced stream recovery and entity projection
        val workouts = mutableListOf<BandWorkoutSessionEntity>()
        val workoutIndices = mutableMapOf<Long, Int>()
        val markerOnlyWorkoutIndices = mutableMapOf<Long, Int>()
        val workoutSummaryAliases = mutableMapOf<String, String>()
        val unconfirmedWorkoutIds = mutableSetOf<String>()
        val trackpointsMap = mutableMapOf<String, MutableList<WorkoutTrackpointEntity>>()
        val recoveredSleepSummaries = mutableListOf<RecoveredSleepSummary>()
        val stepRecords = mutableListOf<StepRecord>()
        val orderedArchives = archives.sortedBy { it.range.startSeq }
        var archiveIndex = 0
        var archiveOffset = 0L

        fun stepArchiveKey(recordOffset: Long): String {
            while (archiveIndex < orderedArchives.size &&
                recordOffset >= archiveOffset + orderedArchives[archiveIndex].range.byteCount) {
                archiveOffset += orderedArchives[archiveIndex++].range.byteCount
            }
            val chunk = orderedArchives.getOrNull(archiveIndex)
            return "$deviceKey:${chunk?.file?.name.orEmpty()}:${recordOffset - archiveOffset}"
        }
        val sleepSamples = mutableListOf<BandSleepSampleEntity>()
        val rawObservations = mutableListOf<BandRawObservationEntity>()
        val candidateSleepRecords = mutableListOf<CandidateSleepRecord>()

        var lastEmittedHrSampleTime = -1L
        var lastStepCount: Long? = null

        // Active workout state
        var activeSessionId: String? = null
        var activeActivity = ActivityType.None
        var activeStartTime = 0L
        var activeTrackpoints = mutableListOf<WorkoutTrackpointEntity>()
        var activeHasGps = false
        var activeMaxHr = 0
        var activeHrSum = 0L
        var activeHrCount = 0

        fun discardActiveWorkout() {
            activeSessionId?.let(unconfirmedWorkoutIds::add)
            activeSessionId = null
        }

        fun finishActiveWorkout(endTime: Long): Int {
            val sessionId = checkNotNull(activeSessionId)
            val workoutEnd = endTime.coerceAtLeast(activeStartTime)
            val index = workouts.size
            workouts.add(BandWorkoutSessionEntity(
                sessionId = sessionId,
                deviceKey = deviceKey,
                workoutType = activeActivity.displayName,
                startTime = activeStartTime,
                endTime = workoutEnd,
                durationSeconds = (workoutEnd - activeStartTime) / 1000L,
                avgHeartRate = if (activeHrCount > 0) (activeHrSum / activeHrCount).toInt() else 0,
                maxHeartRate = activeMaxHr,
                hasGps = activeHasGps,
                trackpointCount = activeTrackpoints.size
            ))
            workoutIndices[activeStartTime] = index
            markerOnlyWorkoutIndices[activeStartTime] = index
            trackpointsMap[sessionId] = activeTrackpoints
            activeSessionId = null
            return index
        }

        val streamIndices = mutableMapOf<Pair<Long, Int>, Int>()
        for (seq in sequences) {
            val isCounterDriven = seq.counterCount > 0
            val streamCounts = seq.records.groupingBy { it.tagByte }.eachCount()
            val duration = (seq.endTimestamp - seq.startTimestamp).coerceAtLeast(0L)

            for (record in seq.records) {
                val tagByte = record.tagByte
                val tag = LogTag.fromId(tagByte)
                val buffer = record.buffer
                val length = record.length
                val bb = ByteBuffer.wrap(buffer).order(ByteOrder.LITTLE_ENDIAN)

                val streamKey = Pair(seq.id, tagByte)
                val sampleIndex = streamIndices.getOrDefault(streamKey, 0)
                streamIndices[streamKey] = sampleIndex + 1

                val totalForStream = streamCounts[tagByte] ?: 1

                val recordTime: Long = when {
                    isCounterDriven -> {
                        if (seq.startTimestamp > 0L) seq.startTimestamp + record.counterOffsetMs else 0L
                    }
                    seq.startTimestamp > 0L -> {
                        if (totalForStream > 1 && duration > 0L) {
                            seq.startTimestamp + (sampleIndex.toLong() * duration / totalForStream.toLong())
                        } else if (totalForStream > 1) {
                            seq.startTimestamp + (sampleIndex.toLong() * 60_000L)
                        } else {
                            seq.startTimestamp
                        }
                    }
                    record.explicitTimestamp > 0L -> record.explicitTimestamp
                    else -> 0L
                }

                var rawObs: BandRawObservationEntity? = null
                when (tag) {
                    LogTag.HeartRate -> {
                        if (length >= 2) {
                            val bpm = buffer[0].toInt() and 0xFF
                            val accuracy = buffer[1].toInt() and 0xFF
                            rawObs = BandRawObservationEntity(
                                deviceKey = deviceKey,
                                sequenceId = seq.id,
                                streamTag = tagByte,
                                sampleIndexInSequence = sampleIndex,
                                timestamp = recordTime,
                                heartRateBpm = bpm,
                                hrAccuracy = accuracy,
                                rawPayloadHex = buffer.toHex()
                            )

                            // Backward-compatible projection for candidate sleep samples
                            if (recordTime > 0L && bpm in 1..255 && accuracy >= LOCKED_HR_RAW_QUALITY_THRESHOLD) {
                                var sampleTimestamp = recordTime
                                if (sampleTimestamp <= lastEmittedHrSampleTime) {
                                    sampleTimestamp = lastEmittedHrSampleTime + 1L
                                }
                                lastEmittedHrSampleTime = sampleTimestamp
                                sleepSamples.add(
                                    BandSleepSampleEntity(
                                        deviceKey = deviceKey,
                                        timestamp = sampleTimestamp,
                                        heartRateBpm = bpm,
                                        stage = null,
                                        source = "LOG_ARCHIVE_CANDIDATE"
                                    )
                                )
                            }

                            if (activeSessionId != null && bpm > 0) {
                                if (accuracy >= 5) {
                                    activeHrSum += bpm
                                    activeHrCount++
                                    if (bpm > activeMaxHr) activeMaxHr = bpm
                                    activeTrackpoints.add(
                                        WorkoutTrackpointEntity(
                                            sessionId = activeSessionId!!,
                                            timestamp = recordTime,
                                            heartRateBpm = bpm
                                        )
                                    )
                                }
                            }
                        }
                    }

                    LogTag.Steps -> {
                        if (length >= 4) {
                            val steps = bb.int.toLong() and 0xFFFFFFFFL
                            val delta = if (lastStepCount != null && steps >= lastStepCount!!) (steps - lastStepCount!!).toInt() else 0
                            lastStepCount = steps

                            rawObs = BandRawObservationEntity(
                                deviceKey = deviceKey,
                                sequenceId = seq.id,
                                streamTag = tagByte,
                                sampleIndexInSequence = sampleIndex,
                                timestamp = recordTime,
                                stepCount = steps,
                                stepDelta = delta,
                                rawPayloadHex = buffer.toHex()
                            )

                            if (recordTime > 0L) {
                                stepRecords.add(StepRecord(timestamp = recordTime, totalSteps = steps,
                                    archiveKey = stepArchiveKey(record.streamOffset), deviceKey = deviceKey))
                            }
                        }
                    }

                    LogTag.SkinTemperature -> {
                        if (length >= 2) {
                            val rawTemp = bb.short.toInt()
                            val degC = if (rawTemp > 0) rawTemp / 100.0 else null

                            rawObs = BandRawObservationEntity(
                                deviceKey = deviceKey,
                                sequenceId = seq.id,
                                streamTag = tagByte,
                                sampleIndexInSequence = sampleIndex,
                                timestamp = recordTime,
                                skinTempCelsius = degC,
                                rawPayloadHex = buffer.toHex()
                            )

                            if (activeSessionId != null && degC != null) {
                                activeTrackpoints.add(
                                    WorkoutTrackpointEntity(
                                        sessionId = activeSessionId!!,
                                        timestamp = recordTime,
                                        skinTempCelsius = degC
                                    )
                                )
                            }
                        }
                    }

                    LogTag.Sensor -> {
                        if (length >= 8) {
                            bb.int // val1
                            val gsr = bb.int.toLong() and 0xFFFFFFFFL

                            rawObs = BandRawObservationEntity(
                                deviceKey = deviceKey,
                                sequenceId = seq.id,
                                streamTag = tagByte,
                                sampleIndexInSequence = sampleIndex,
                                timestamp = recordTime,
                                gsrOhms = if (gsr > 0L) gsr else null,
                                rawPayloadHex = buffer.toHex()
                            )

                            if (activeSessionId != null && gsr > 0) {
                                activeTrackpoints.add(
                                    WorkoutTrackpointEntity(
                                        sessionId = activeSessionId!!,
                                        timestamp = recordTime,
                                        gsrOhms = gsr
                                    )
                                )
                            }
                        }
                    }

                    LogTag.Waypoint -> {
                        if (length >= 14) {
                            val speedRaw = bb.short.toInt()
                            val latRaw = bb.int
                            val lonRaw = bb.int
                            val elevRaw = bb.int

                            val speedMps = if (speedRaw > 0) speedRaw / 100.0 else 0.0
                            val latitude = latRaw / 10000000.0
                            val longitude = lonRaw / 10000000.0
                            val altitude = elevRaw / 100.0

                            if (activeSessionId != null && (latitude != 0.0 || longitude != 0.0)) {
                                activeHasGps = true
                                activeTrackpoints.add(
                                    WorkoutTrackpointEntity(
                                        sessionId = activeSessionId!!,
                                        timestamp = recordTime,
                                        latitude = latitude,
                                        longitude = longitude,
                                        altitudeMeters = altitude,
                                        speedMps = speedMps
                                    )
                                )
                            }
                        }
                    }

                    LogTag.Sleep -> {
                        val sType = if (length >= 2) bb.short.toInt() and 0xFFFF else null
                        val segType = if (length >= 4) bb.short.toInt() and 0xFFFF else null
                        rawObs = BandRawObservationEntity(
                            deviceKey = deviceKey,
                            sequenceId = seq.id,
                            streamTag = tagByte,
                            sampleIndexInSequence = sampleIndex,
                            timestamp = recordTime,
                            sleepType = sType,
                            segmentType = segType,
                            rawPayloadHex = buffer.toHex()
                        )

                        candidateSleepRecords += CandidateSleepRecord(
                            tagId = tagByte,
                            tagName = "Sleep(0x99)",
                            sequenceId = seq.id,
                            timestampMillis = recordTime,
                            utcOffsetMinutes = seq.utcOffsetMinutes,
                            payloadLength = length,
                            payloadHex = buffer.toHex()
                        )
                    }

                    LogTag.WorkoutMarker -> {
                        if (length >= 2) {
                            val actionCode = buffer[0].toInt() and 0xFF
                            val actCode = buffer[1].toInt() and 0xFF
                            val action = MarkerAction.fromCode(actionCode)
                            val activity = ActivityType.fromCode(actCode)

                            rawObs = BandRawObservationEntity(
                                deviceKey = deviceKey,
                                sequenceId = seq.id,
                                streamTag = tagByte,
                                sampleIndexInSequence = sampleIndex,
                                timestamp = recordTime,
                                markerAction = actionCode,
                                markerActivity = actCode,
                                rawPayloadHex = buffer.toHex()
                            )

                            if (activity == ActivityType.Sleeping) {
                                candidateSleepRecords += CandidateSleepRecord(
                                    tagId = tagByte,
                                    tagName = "WorkoutMarker_Sleeping(0xD0, action=${action.name})",
                                    sequenceId = seq.id,
                                    timestampMillis = recordTime,
                                    utcOffsetMinutes = seq.utcOffsetMinutes,
                                    payloadLength = length,
                                    payloadHex = buffer.toHex()
                                )
                            }

                            when (action) {
                                MarkerAction.Start -> {
                                    discardActiveWorkout()
                                    if (activity != ActivityType.Sleeping && recordTime > 0L) {
                                        activeSessionId = "${deviceKey}_${recordTime}"
                                    }
                                    activeActivity = activity
                                    activeStartTime = recordTime
                                    activeTrackpoints = mutableListOf()
                                    activeHasGps = false
                                    activeMaxHr = 0
                                    activeHrSum = 0L
                                    activeHrCount = 0
                                }
                                MarkerAction.End -> {
                                    if (activeSessionId != null && (activity == activeActivity || activity == ActivityType.None)) {
                                        finishActiveWorkout(recordTime)
                                    }
                                }
                                MarkerAction.Pause, MarkerAction.Split, MarkerAction.Unknown -> Unit
                            }
                        }
                    }

                    LogTag.WorkoutMarker2 -> {
                        rawObs = BandRawObservationEntity(
                            deviceKey = deviceKey,
                            sequenceId = seq.id,
                            streamTag = tagByte,
                            sampleIndexInSequence = sampleIndex,
                            timestamp = recordTime,
                            rawPayloadHex = buffer.toHex()
                        )

                        candidateSleepRecords += CandidateSleepRecord(
                            tagId = tagByte,
                            tagName = "WorkoutMarker2(0xD2)",
                            sequenceId = seq.id,
                            timestampMillis = recordTime,
                            utcOffsetMinutes = seq.utcOffsetMinutes,
                            payloadLength = length,
                            payloadHex = buffer.toHex()
                        )
                    }

                    LogTag.WorkoutSummary -> {
                        if (length >= 54) {
                            val ftStart = bb.long
                            bb.short // unknown1
                            val durMs = bb.int
                            val distCm = bb.int
                            val avgSpeedCmS = bb.int
                            val maxSpeedCmS = bb.int
                            val cals = bb.int
                            val avgHr = bb.int
                            val maxHr = bb.int
                            bb.long // ftInter
                            bb.int // utcDiff
                            val elevCm = bb.int

                            val startTime = when {
                                ftStart > 0 -> BandTimeUtil.fromFileTimeTicks(ftStart)
                                activeSessionId != null || activeStartTime in workoutIndices -> activeStartTime
                                else -> 0L
                            }
                            if (startTime <= 0L) continue
                            val durationMillis = durMs.coerceAtLeast(0)
                            val durationSec = durationMillis / 1000L
                            val summaryEnd = startTime + durationMillis
                            val distanceMeters = distCm / 100.0
                            val avgSpeed = avgSpeedCmS / 100.0
                            val maxSpeed = maxSpeedCmS / 100.0
                            val elevMeters = elevCm / 100.0

                            val matchingIndex = when {
                                activeSessionId != null && activeStartTime == startTime -> finishActiveWorkout(summaryEnd)
                                startTime in workoutIndices -> workoutIndices[startTime]
                                else -> {
                                    // Logger counters have one-second resolution. Match only an unambiguous marker.
                                    val closeActive = activeSessionId != null && activeStartTime !in explicitSummaryStarts &&
                                        abs(activeStartTime - startTime) < 1000L
                                    val closeCompleted = markerOnlyWorkoutIndices.filterKeys {
                                        it !in explicitSummaryStarts && abs(it - startTime) < 1000L
                                    }
                                    when {
                                        closeActive && closeCompleted.isEmpty() -> finishActiveWorkout(summaryEnd)
                                        !closeActive && closeCompleted.size == 1 -> closeCompleted.values.single()
                                        else -> null
                                    }
                                }
                            }
                            val summaryId = "${deviceKey}_${startTime}"
                            if (matchingIndex != null) {
                                val prev = workouts[matchingIndex]
                                val summarySpeed = when {
                                    avgSpeed > 0 -> avgSpeed
                                    durationSec > 0 && distanceMeters > 0 -> distanceMeters / durationSec
                                    else -> prev.avgSpeedMps
                                }
                                val updated = prev.copy(
                                    endTime = maxOf(prev.endTime, summaryEnd),
                                    distanceMeters = if (distanceMeters > 0) distanceMeters else prev.distanceMeters,
                                    durationSeconds = if (durationSec > 0) durationSec else prev.durationSeconds,
                                    caloriesBurned = if (cals > 0) cals else prev.caloriesBurned,
                                    avgHeartRate = if (avgHr > 0) avgHr else prev.avgHeartRate,
                                    maxHeartRate = if (maxHr > 0) maxHr else prev.maxHeartRate,
                                    avgSpeedMps = summarySpeed,
                                    maxSpeedMps = if (maxSpeed > 0) maxSpeed else prev.maxSpeedMps,
                                    elevationGainMeters = if (elevMeters > 0) elevMeters else prev.elevationGainMeters
                                )
                                workouts[matchingIndex] = updated
                                markerOnlyWorkoutIndices.remove(prev.startTime)
                                workoutIndices[startTime] = matchingIndex
                                if (summaryId != prev.sessionId) workoutSummaryAliases[summaryId] = prev.sessionId
                            } else {
                                workoutIndices[startTime] = workouts.size
                                workouts.add(
                                    BandWorkoutSessionEntity(
                                        sessionId = summaryId,
                                        deviceKey = deviceKey,
                                        workoutType = ActivityType.Running.displayName,
                                        startTime = startTime,
                                        endTime = summaryEnd,
                                        durationSeconds = durationSec,
                                        distanceMeters = distanceMeters,
                                        caloriesBurned = cals,
                                        avgHeartRate = avgHr,
                                        maxHeartRate = maxHr,
                                        avgSpeedMps = avgSpeed,
                                        maxSpeedMps = maxSpeed,
                                        elevationGainMeters = elevMeters,
                                        hasGps = false,
                                        feeling = "Normal",
                                        trackpointCount = 0
                                    )
                                )
                            }
                        }
                    }

                    LogTag.SleepSummary -> {
                        rawObs = BandRawObservationEntity(
                            deviceKey = deviceKey,
                            sequenceId = seq.id,
                            streamTag = tagByte,
                            sampleIndexInSequence = sampleIndex,
                            timestamp = recordTime,
                            rawPayloadHex = buffer.toHex()
                        )

                        candidateSleepRecords += CandidateSleepRecord(
                            tagId = tagByte,
                            tagName = "SleepSummary(0xD5)",
                            sequenceId = seq.id,
                            timestampMillis = recordTime,
                            utcOffsetMinutes = seq.utcOffsetMinutes,
                            payloadLength = length,
                            payloadHex = buffer.toHex()
                        )

                        decodeArchivedSleepSummary(buffer, deviceKey, record.streamOffset, archives)?.let {
                            recoveredSleepSummaries.add(it)
                        }
                    }

                    else -> {
                        // Skip unhandled tags safely
                    }
                }

                if (rawObs != null) {
                    rawObservations.add(rawObs)
                }
            }
        }

        discardActiveWorkout()

        val coverage = ArchiveCoverageReport(
            minTimestampMillis = minTimestampMillis,
            maxTimestampMillis = maxTimestampMillis,
            minSequenceId = minSequenceId,
            maxSequenceId = maxSequenceId,
            tagCounts = tagCounts,
            candidateHeartRateSampleCount = sleepSamples.size,
            candidateSleepRecords = candidateSleepRecords
        )

        val workoutIds = workouts.mapTo(mutableSetOf()) { it.sessionId }
        return ParseResult(
            workouts = workouts,
            trackpoints = trackpointsMap,
            recoveredSleepSummaries = recoveredSleepSummaries,
            stepRecords = stepRecords,
            sleepSamples = sleepSamples,
            rawObservations = rawObservations,
            candidateSleepRecords = candidateSleepRecords,
            coverageReport = coverage,
            workoutSummaryAliases = workoutSummaryAliases - workoutIds,
            unconfirmedWorkoutIds = unconfirmedWorkoutIds - workoutIds
        )
    }

    private fun ByteArray.toHex(): String = joinToString("") { "%02X".format(it) }
}
