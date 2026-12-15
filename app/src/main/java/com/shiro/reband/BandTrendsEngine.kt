package com.shiro.reband

import java.time.Instant
import java.time.LocalDate
import java.time.YearMonth
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale
import kotlin.math.roundToInt

enum class TrendsTimeframe(val label: String) {
    WEEK_7D("Week"),
    MONTH_30D("Month"),
    YEAR_12M("Year")
}

data class TrendBucket(
    val label: String,
    val startEpochDay: Long,
    val steps: Long,
    val restingHr: Int,
    val sleepHours: Float,
    val sleepEfficiency: Int,
    val sleepScore: Int,
    val workoutCount: Int,
    val workoutDistanceMeters: Double,
    val workoutCalories: Int,
    val workoutDurationSeconds: Int
)

data class PersonalRecordEntry(
    val label: String,
    val valueText: String,
    val detailText: String,
    val epochDay: Long?
)

data class FitnessEstimates(
    val estimatedVo2Max: Int?,
    val vo2MaxCategory: String?,
    val readinessScore: Int?,
    val readinessLabel: String,
    val recommendedRecoveryHours: Int,
    val baselineRestingHr30d: Int?
)

enum class InsightTone {
    POSITIVE,
    NEUTRAL,
    ATTENTION
}

data class TrendInsight(
    val title: String,
    val detail: String,
    val tone: InsightTone
)

data class TrendsReport(
    val timeframe: TrendsTimeframe,
    val buckets: List<TrendBucket>,
    val avgSteps7d: Long,
    val avgSleepHours7d: Float,
    val avgRestingHr7d: Int?,
    val goalDaysHit7d: Int,
    val currentStepStreak: Int,
    val longestStepStreak: Int,
    val totalPeriodWorkouts: Int,
    val totalPeriodDistanceMeters: Double,
    val totalPeriodWorkoutCalories: Int,
    val estimates: FitnessEstimates,
    val personalRecords: List<PersonalRecordEntry>,
    val insights: List<TrendInsight>
)

object BandTrendsEngine {

    private val DAY_SHORT_FORMAT = DateTimeFormatter.ofPattern("EEE", Locale.US)
    private val MONTH_DAY_FORMAT = DateTimeFormatter.ofPattern("M/d", Locale.US)
    private val MONTH_SHORT_FORMAT = DateTimeFormatter.ofPattern("MMM", Locale.US)
    private val DATE_FULL_FORMAT = DateTimeFormatter.ofPattern("MMM d, yyyy", Locale.US)

    fun buildDailySummaries(
        deviceKey: String,
        existingByDay: Map<Long, DailySummaryEntity>,
        sleepSessions: List<BandSleepSessionEntity>,
        workouts: List<BandWorkoutSessionEntity>,
        stepRecords: List<StepRecord>,
        heartRates: List<HeartRateRecord>,
        zoneId: ZoneId = ZoneId.systemDefault(),
        nowMillis: Long = System.currentTimeMillis()
    ): List<DailySummaryEntity> {
        fun epochDayOf(millis: Long): Long =
            Instant.ofEpochMilli(millis).atZone(zoneId).toLocalDate().toEpochDay()

        // Sleep attributed to wake-up date (endTime)
        val sleepByDay = sleepSessions.groupBy { s ->
            val ts = if (s.endTime > 0L) s.endTime else s.startTime
            epochDayOf(ts)
        }
        val workoutsByDay = workouts.groupBy { epochDayOf(it.startTime) }
        val stepsByDay = stepRecords.groupBy { epochDayOf(it.timestamp) }
        val hrByDay = heartRates.groupBy { epochDayOf(it.timestamp) }

        val allDays = LinkedHashSet<Long>().apply {
            addAll(existingByDay.keys)
            addAll(sleepByDay.keys)
            addAll(workoutsByDay.keys)
            addAll(stepsByDay.keys)
            addAll(hrByDay.keys)
        }

        var lastArchiveOdometer: Long? = null

        return allDays.sorted().map { day ->
            val prev = existingByDay[day]

            // Steps: distinguish live daily rows (archiveKey == null -> stepsToday) from
            // archived SensorLog rows (archiveKey != null -> cumulative lifetime odometer).
            val dayStepRows = stepsByDay[day].orEmpty()
            val liveDailyMax = dayStepRows
                .filter { it.archiveKey == null }
                .maxOfOrNull { it.totalSteps } ?: 0L
            val archiveRows = dayStepRows
                .filter { it.archiveKey != null }
                .sortedBy { it.timestamp }
            var archiveDailyDelta = 0L
            if (archiveRows.isNotEmpty()) {
                var prevOdo = lastArchiveOdometer ?: archiveRows.first().totalSteps
                for (row in archiveRows) {
                    val cur = row.totalSteps
                    if (cur > prevOdo) {
                        val diff = cur - prevOdo
                        // Guard against corrupted jumps > 100k in a single interval
                        if (diff <= 100_000L) archiveDailyDelta += diff
                    }
                    prevOdo = cur
                }
                lastArchiveOdometer = archiveRows.last().totalSteps
            }
            val computedSteps = maxOf(liveDailyMax, archiveDailyDelta)
            // When raw step rows exist for this day, trust the freshly computed daily total
            // (self-heals legacy rows that accidentally stored the lifetime odometer).
            val mergedSteps = if (dayStepRows.isNotEmpty()) {
                computedSteps
            } else {
                prev?.totalSteps ?: 0L
            }

            // Workouts for the day
            val dayWorkouts = workoutsByDay[day].orEmpty()
            val workoutCount = dayWorkouts.size
            val workoutDist = dayWorkouts.sumOf { it.distanceMeters.coerceAtLeast(0.0) }
            val workoutDur = dayWorkouts.sumOf { it.durationSeconds.coerceAtLeast(0L) }.toInt()
            val workoutCal = dayWorkouts.sumOf { it.caloriesBurned.coerceAtLeast(0) }
            val workoutElev = dayWorkouts.sumOf { it.elevationGainMeters.coerceAtLeast(0.0) }

            // Sleep: sum durations & calories; take efficiency/score/RHR from longest (primary) session
            val daySleeps = sleepByDay[day].orEmpty()
            val primarySleep = daySleeps.maxByOrNull { it.durationSeconds }
            val sleepDur = daySleeps.sumOf { it.durationSeconds.toLong().coerceAtLeast(0L) }.toInt()
            val sleepAsleep = daySleeps.sumOf { it.timeAsleepSeconds.toLong().coerceAtLeast(0L) }.toInt()
            val sleepCal = daySleeps.sumOf { it.caloriesBurned.toLong().coerceAtLeast(0L) }.toInt()
            val sleepEff = primarySleep?.sleepEfficiency ?: 0
            val sleepScore = primarySleep?.let { s ->
                estimatedSleepScore(s.timeAsleepSeconds, s.durationSeconds, s.sleepEfficiency, s.timesWokeUp)
            } ?: -1

            // Resting HR: prefer primary sleep RHR, fallback to 10th-percentile locked HR (>=5 samples),
            // durable against pruned raw HR rows
            val lockedHrs = hrByDay[day].orEmpty()
                .filter { it.quality == 0 && it.bpm in 35..220 }
                .map { it.bpm }
                .sorted()
            val computedMinHr = lockedHrs.firstOrNull() ?: 0
            val fallbackRestingHr = if (lockedHrs.size >= 5) {
                val p10Idx = ((lockedHrs.size - 1) * 0.10).roundToInt().coerceIn(0, lockedHrs.lastIndex)
                lockedHrs[p10Idx].takeIf { it in 35..120 } ?: 0
            } else {
                0
            }
            val sleepRhr = primarySleep?.restingHeartRate?.toInt()?.takeIf { it in 35..120 } ?: 0
            val computedRhr = if (sleepRhr > 0) sleepRhr else fallbackRestingHr
            val mergedRhr = if (computedRhr > 0) computedRhr else (prev?.restingHeartRate ?: 0)
            val mergedMinHr = when {
                computedMinHr > 0 && (prev?.minHeartRate ?: 0) > 0 -> minOf(computedMinHr, prev!!.minHeartRate)
                computedMinHr > 0 -> computedMinHr
                else -> prev?.minHeartRate ?: 0
            }

            DailySummaryEntity(
                deviceKey = deviceKey,
                epochDay = day,
                totalSteps = mergedSteps,
                workoutCount = workoutCount,
                workoutDistanceMeters = workoutDist,
                workoutDurationSeconds = workoutDur,
                workoutCalories = workoutCal,
                workoutElevationGainMeters = workoutElev,
                sleepDurationSeconds = sleepDur,
                sleepAsleepSeconds = sleepAsleep,
                sleepEfficiency = sleepEff,
                sleepScore = sleepScore,
                sleepCalories = sleepCal,
                restingHeartRate = mergedRhr,
                minHeartRate = mergedMinHr,
                updatedAt = nowMillis
            )
        }
    }

    fun bucketSummaries(
        summaries: List<DailySummaryEntity>,
        timeframe: TrendsTimeframe,
        todayEpochDay: Long
    ): List<TrendBucket> {
        val byDay = summaries.associateBy { it.epochDay }
        val todayDate = LocalDate.ofEpochDay(todayEpochDay)

        return when (timeframe) {
            TrendsTimeframe.WEEK_7D -> {
                (6 downTo 0).map { offset ->
                    val d = todayDate.minusDays(offset.toLong())
                    val row = byDay[d.toEpochDay()]
                    bucketFromDaily(d.format(DAY_SHORT_FORMAT), d.toEpochDay(), row)
                }
            }
            TrendsTimeframe.MONTH_30D -> {
                (29 downTo 0).map { offset ->
                    val d = todayDate.minusDays(offset.toLong())
                    val row = byDay[d.toEpochDay()]
                    bucketFromDaily(d.format(MONTH_DAY_FORMAT), d.toEpochDay(), row)
                }
            }
            TrendsTimeframe.YEAR_12M -> {
                val thisMonth = YearMonth.from(todayDate)
                (11 downTo 0).map { offset ->
                    val ym = thisMonth.minusMonths(offset.toLong())
                    val startDay = ym.atDay(1).toEpochDay()
                    val endDay = ym.atEndOfMonth().toEpochDay()
                    val monthRows = summaries.filter { it.epochDay in startDay..endDay }
                    val hrRows = monthRows.filter { it.restingHeartRate > 0 }
                    val sleepRows = monthRows.filter { it.sleepAsleepSeconds > 0 }
                    val scoreRows = monthRows.filter { it.sleepScore >= 0 }
                    TrendBucket(
                        label = ym.atDay(1).format(MONTH_SHORT_FORMAT),
                        startEpochDay = startDay,
                        steps = monthRows.sumOf { it.totalSteps },
                        restingHr = if (hrRows.isNotEmpty()) hrRows.map { it.restingHeartRate }.average().roundToInt() else 0,
                        sleepHours = if (sleepRows.isNotEmpty()) {
                            (sleepRows.map { it.sleepAsleepSeconds }.average() / 3600.0).toFloat()
                        } else 0f,
                        sleepEfficiency = if (sleepRows.isNotEmpty()) {
                            sleepRows.map { it.sleepEfficiency }.average().roundToInt()
                        } else 0,
                        sleepScore = if (scoreRows.isNotEmpty()) {
                            scoreRows.map { it.sleepScore }.average().roundToInt()
                        } else -1,
                        workoutCount = monthRows.sumOf { it.workoutCount },
                        workoutDistanceMeters = monthRows.sumOf { it.workoutDistanceMeters },
                        workoutCalories = monthRows.sumOf { it.workoutCalories },
                        workoutDurationSeconds = monthRows.sumOf { it.workoutDurationSeconds }
                    )
                }
            }
        }
    }

    private fun bucketFromDaily(label: String, epochDay: Long, row: DailySummaryEntity?): TrendBucket =
        TrendBucket(
            label = label,
            startEpochDay = epochDay,
            steps = row?.totalSteps ?: 0L,
            restingHr = row?.restingHeartRate ?: 0,
            sleepHours = ((row?.sleepAsleepSeconds ?: 0) / 3600.0).toFloat(),
            sleepEfficiency = row?.sleepEfficiency ?: 0,
            sleepScore = row?.sleepScore ?: -1,
            workoutCount = row?.workoutCount ?: 0,
            workoutDistanceMeters = row?.workoutDistanceMeters ?: 0.0,
            workoutCalories = row?.workoutCalories ?: 0,
            workoutDurationSeconds = row?.workoutDurationSeconds ?: 0
        )

    fun buildReport(
        allSummaries: List<DailySummaryEntity>,
        allWorkouts: List<BandWorkoutSessionEntity>,
        timeframe: TrendsTimeframe,
        userSettings: BandUserSettings,
        todayEpochDay: Long = LocalDate.now().toEpochDay(),
        zoneId: ZoneId = ZoneId.systemDefault()
    ): TrendsReport {
        val sorted = allSummaries.sortedBy { it.epochDay }
        val buckets = bucketSummaries(sorted, timeframe, todayEpochDay)

        val last7 = sorted.filter { it.epochDay in (todayEpochDay - 6)..todayEpochDay }
        val prev7 = sorted.filter { it.epochDay in (todayEpochDay - 13)..(todayEpochDay - 7) }
        val last30 = sorted.filter { it.epochDay in (todayEpochDay - 29)..todayEpochDay }

        val stepDays7 = last7.filter { it.totalSteps > 0 }
        val avgSteps7d = if (stepDays7.isNotEmpty()) stepDays7.map { it.totalSteps }.average().toLong() else 0L
        val sleepDays7 = last7.filter { it.sleepAsleepSeconds > 0 }
        val avgSleepHours7d = if (sleepDays7.isNotEmpty()) {
            (sleepDays7.map { it.sleepAsleepSeconds }.average() / 3600.0).toFloat()
        } else 0f
        val hrDays7 = last7.filter { it.restingHeartRate > 0 }
        val avgRestingHr7d = if (hrDays7.isNotEmpty()) hrDays7.map { it.restingHeartRate }.average().roundToInt() else null

        val goal = userSettings.stepGoal.coerceAtLeast(500).toLong()
        val goalDaysHit7d = last7.count { it.totalSteps >= goal }
        val (currentStreak, longestStreak) = computeStepStreaks(sorted, goal, todayEpochDay)

        val estimates = computeFitnessEstimates(last30, userSettings, todayEpochDay)
        val prs = computePersonalRecords(sorted, allWorkouts, userSettings, zoneId)
        val insights = buildInsights(
            last7 = last7,
            prev7 = prev7,
            goalDaysHit7d = goalDaysHit7d,
            currentStreak = currentStreak,
            estimates = estimates,
            avgSleepHours7d = avgSleepHours7d
        )

        return TrendsReport(
            timeframe = timeframe,
            buckets = buckets,
            avgSteps7d = avgSteps7d,
            avgSleepHours7d = avgSleepHours7d,
            avgRestingHr7d = avgRestingHr7d,
            goalDaysHit7d = goalDaysHit7d,
            currentStepStreak = currentStreak,
            longestStepStreak = longestStreak,
            totalPeriodWorkouts = buckets.sumOf { it.workoutCount },
            totalPeriodDistanceMeters = buckets.sumOf { it.workoutDistanceMeters },
            totalPeriodWorkoutCalories = buckets.sumOf { it.workoutCalories },
            estimates = estimates,
            personalRecords = prs,
            insights = insights
        )
    }

    private fun computeStepStreaks(
        sorted: List<DailySummaryEntity>,
        stepGoal: Long,
        todayEpochDay: Long
    ): Pair<Int, Int> {
        val hitDays = sorted.filter { it.totalSteps >= stepGoal }.map { it.epochDay }.distinct().sorted()
        if (hitDays.isEmpty()) return 0 to 0

        var longest = 1
        var run = 1
        for (i in 1 until hitDays.size) {
            if (hitDays[i] == hitDays[i - 1] + 1L) {
                run++
                if (run > longest) longest = run
            } else {
                run = 1
            }
        }

        val hitSet = hitDays.toHashSet()
        var cursor = if (todayEpochDay in hitSet) todayEpochDay else todayEpochDay - 1L
        var current = 0
        while (cursor in hitSet) {
            current++
            cursor--
        }
        return current to longest
    }

    private fun computeFitnessEstimates(
        last30: List<DailySummaryEntity>,
        userSettings: BandUserSettings,
        todayEpochDay: Long
    ): FitnessEstimates {
        val rhrValues = last30.map { it.restingHeartRate }.filter { it in 35..120 }.sorted()
        val baselineRhr = if (rhrValues.isNotEmpty()) rhrValues[rhrValues.size / 2] else null

        val hrMax = resolveHrMax(userSettings)
        val vo2Max = if (baselineRhr != null && hrMax != null) {
            (15.3 * (hrMax.toDouble() / baselineRhr.toDouble())).roundToInt().coerceIn(20, 85)
        } else {
            null
        }
        val vo2Category = vo2Max?.let { v ->
            when {
                v >= 55 -> "Superior"
                v >= 48 -> "Excellent"
                v >= 42 -> "Good"
                v >= 35 -> "Fair"
                else -> "Developing"
            }
        }

        val latestSleepRow = last30.lastOrNull { it.sleepAsleepSeconds > 0 || it.sleepScore >= 0 }
        val latestRhrRow = last30.lastOrNull { it.restingHeartRate in 35..120 }
        val recent48h = last30.filter { it.epochDay in (todayEpochDay - 1)..todayEpochDay }
        val recentWorkoutMinutes = recent48h.sumOf { it.workoutDurationSeconds } / 60

        val readiness: Int? = if (latestSleepRow == null && latestRhrRow == null) {
            null
        } else {
            val sleepPart = when {
                latestSleepRow != null && latestSleepRow.sleepScore >= 0 -> latestSleepRow.sleepScore.toDouble()
                latestSleepRow != null -> ((latestSleepRow.sleepAsleepSeconds / (8.0 * 3600.0)) * 100.0).coerceIn(30.0, 100.0)
                else -> 75.0
            }
            val rhrPart = if (latestRhrRow != null && baselineRhr != null) {
                val delta = latestRhrRow.restingHeartRate - baselineRhr // negative = better recovery
                (85.0 - delta * 4.0).coerceIn(30.0, 100.0)
            } else {
                80.0
            }
            val loadPart = (100.0 - (recentWorkoutMinutes * 0.45)).coerceIn(35.0, 100.0)
            (sleepPart * 0.50 + rhrPart * 0.30 + loadPart * 0.20).roundToInt().coerceIn(0, 100)
        }

        val readinessLabel = when {
            readiness == null -> "No data yet"
            readiness >= 85 -> "Optimal"
            readiness >= 70 -> "Good"
            readiness >= 55 -> "Moderate"
            else -> "Recover"
        }

        val last24hWorkouts = last30.filter { it.epochDay == todayEpochDay }
        val todayWorkoutMins = last24hWorkouts.sumOf { it.workoutDurationSeconds } / 60
        val recoveryHours = when {
            todayWorkoutMins >= 90 -> 36
            todayWorkoutMins >= 45 -> 24
            todayWorkoutMins >= 20 -> 12
            else -> 0
        }

        return FitnessEstimates(
            estimatedVo2Max = vo2Max,
            vo2MaxCategory = vo2Category,
            readinessScore = readiness,
            readinessLabel = readinessLabel,
            recommendedRecoveryHours = recoveryHours,
            baselineRestingHr30d = baselineRhr
        )
    }

    private fun resolveHrMax(settings: BandUserSettings): Int? {
        if (settings.maxHr in 120..220) return settings.maxHr
        if (settings.birthdayTicks > 0L) {
            val birthMillis = BandTimeUtil.fromFileTimeTicks(settings.birthdayTicks)
            val birthYear = Instant.ofEpochMilli(birthMillis).atZone(ZoneId.systemDefault()).year
            val age = (LocalDate.now().year - birthYear).coerceIn(10, 100)
            return (220 - age).coerceIn(120, 210)
        }
        return null
    }

    private fun computePersonalRecords(
        summaries: List<DailySummaryEntity>,
        workouts: List<BandWorkoutSessionEntity>,
        settings: BandUserSettings,
        zoneId: ZoneId
    ): List<PersonalRecordEntry> {
        fun formatDate(epochDay: Long): String = LocalDate.ofEpochDay(epochDay).format(DATE_FULL_FORMAT)
        fun epochDayOf(millis: Long): Long = Instant.ofEpochMilli(millis).atZone(zoneId).toLocalDate().toEpochDay()

        val list = mutableListOf<PersonalRecordEntry>()

        // 1. Best Daily Steps
        val bestSteps = summaries.filter { it.totalSteps > 0 }.maxByOrNull { it.totalSteps }
        list.add(
            PersonalRecordEntry(
                label = "Best Daily Steps",
                valueText = bestSteps?.let { "%,d".format(it.totalSteps) } ?: "—",
                detailText = bestSteps?.let { formatDate(it.epochDay) } ?: "No step history yet",
                epochDay = bestSteps?.epochDay
            )
        )

        // 2. Longest Workout Distance
        val longestWorkout = workouts.filter { it.distanceMeters > 0.0 }.maxByOrNull { it.distanceMeters }
        list.add(
            PersonalRecordEntry(
                label = "Longest Workout",
                valueText = longestWorkout?.let { formatDistance(it.distanceMeters, settings.distanceMetric) } ?: "—",
                detailText = longestWorkout?.let { "${it.workoutType} · ${formatDate(epochDayOf(it.startTime))}" } ?: "No distance workouts",
                epochDay = longestWorkout?.let { epochDayOf(it.startTime) }
            )
        )

        // 3. Fastest Run Pace (running workouts >= 1 km only)
        val fastestRun = workouts
            .filter { it.workoutType.contains("run", ignoreCase = true) && it.distanceMeters >= 1000.0 && it.durationSeconds > 0L }
            .minByOrNull { it.durationSeconds.toDouble() / it.distanceMeters }
        list.add(
            PersonalRecordEntry(
                label = "Fastest Run Pace",
                valueText = fastestRun?.let { formatPace(it.durationSeconds, it.distanceMeters, settings.distanceMetric) } ?: "—",
                detailText = fastestRun?.let { "${formatDistance(it.distanceMeters, settings.distanceMetric)} · ${formatDate(epochDayOf(it.startTime))}" }
                    ?: if (settings.distanceMetric) "Need a 1+ km run" else "Need a 1+ mi run",
                epochDay = fastestRun?.let { epochDayOf(it.startTime) }
            )
        )

        // 4. Highest Elevation Gain
        val bestElev = workouts.filter { it.elevationGainMeters > 0.0 }.maxByOrNull { it.elevationGainMeters }
        list.add(
            PersonalRecordEntry(
                label = "Highest Elevation",
                valueText = bestElev?.let {
                    if (settings.distanceMetric) "${it.elevationGainMeters.roundToInt()} m"
                    else "${(it.elevationGainMeters * 3.28084).roundToInt()} ft"
                } ?: "—",
                detailText = bestElev?.let { "${it.workoutType} · ${formatDate(epochDayOf(it.startTime))}" } ?: "No elevation data",
                epochDay = bestElev?.let { epochDayOf(it.startTime) }
            )
        )

        // 5. Best Sleep Score / Longest Sleep
        val bestSleep = summaries.filter { it.sleepScore >= 0 }.maxByOrNull { it.sleepScore }
            ?: summaries.filter { it.sleepAsleepSeconds > 0 }.maxByOrNull { it.sleepAsleepSeconds }
        list.add(
            PersonalRecordEntry(
                label = "Best Sleep",
                valueText = bestSleep?.let {
                    if (it.sleepScore >= 0) "${it.sleepScore}/100"
                    else "%.1fh".format(it.sleepAsleepSeconds / 3600.0)
                } ?: "—",
                detailText = bestSleep?.let { "%.1fh · %s".format(it.sleepAsleepSeconds / 3600.0, formatDate(it.epochDay)) } ?: "No sleep history yet",
                epochDay = bestSleep?.epochDay
            )
        )

        // 6. Lowest Resting HR
        val lowestRhr = summaries.filter { it.restingHeartRate >= 35 }.minByOrNull { it.restingHeartRate }
        list.add(
            PersonalRecordEntry(
                label = "Lowest Resting HR",
                valueText = lowestRhr?.let { "${it.restingHeartRate} bpm" } ?: "—",
                detailText = lowestRhr?.let { formatDate(it.epochDay) } ?: "No resting HR yet",
                epochDay = lowestRhr?.epochDay
            )
        )

        return list
    }

    private fun buildInsights(
        last7: List<DailySummaryEntity>,
        prev7: List<DailySummaryEntity>,
        goalDaysHit7d: Int,
        currentStreak: Int,
        estimates: FitnessEstimates,
        avgSleepHours7d: Float
    ): List<TrendInsight> {
        val out = mutableListOf<TrendInsight>()

        if (currentStreak >= 2) {
            out.add(
                TrendInsight(
                    title = "$currentStreak-day step goal streak",
                    detail = "You hit your daily step target $goalDaysHit7d of the last 7 days.",
                    tone = InsightTone.POSITIVE
                )
            )
        } else if (goalDaysHit7d > 0) {
            out.add(
                TrendInsight(
                    title = "Goal hit $goalDaysHit7d of 7 days",
                    detail = "Consistent daily movement keeps your weekly baseline trending up.",
                    tone = if (goalDaysHit7d >= 5) InsightTone.POSITIVE else InsightTone.NEUTRAL
                )
            )
        }

        val latestRhr = last7.lastOrNull { it.restingHeartRate in 35..120 }?.restingHeartRate
        val baseRhr = estimates.baselineRestingHr30d
        if (latestRhr != null && baseRhr != null) {
            val diff = latestRhr - baseRhr
            when {
                diff <= -2 -> out.add(
                    TrendInsight(
                        title = "Resting HR ${-diff} bpm below baseline",
                        detail = "Latest $latestRhr bpm vs. $baseRhr bpm 30-day median — strong recovery signal.",
                        tone = InsightTone.POSITIVE
                    )
                )
                diff >= 4 -> out.add(
                    TrendInsight(
                        title = "Resting HR +$diff bpm above baseline",
                        detail = "Latest $latestRhr bpm vs. $baseRhr bpm 30-day median — consider extra rest.",
                        tone = InsightTone.ATTENTION
                    )
                )
            }
        }

        val dist7 = last7.sumOf { it.workoutDistanceMeters }
        val prevDist7 = prev7.sumOf { it.workoutDistanceMeters }
        if (dist7 > 0.0 && prevDist7 > 500.0) {
            val pct = (((dist7 - prevDist7) / prevDist7) * 100.0).roundToInt()
            if (pct >= 10) {
                out.add(
                    TrendInsight(
                        title = "Weekly distance up $pct%",
                        detail = "You covered more workout distance over the last 7 days than the week before.",
                        tone = InsightTone.POSITIVE
                    )
                )
            }
        }

        if (avgSleepHours7d > 0f) {
            val tone = when {
                avgSleepHours7d >= 7.0f -> InsightTone.POSITIVE
                avgSleepHours7d < 6.0f -> InsightTone.ATTENTION
                else -> InsightTone.NEUTRAL
            }
            out.add(
                TrendInsight(
                    title = "7-day sleep avg: %.1f hrs".format(avgSleepHours7d),
                    detail = if (avgSleepHours7d >= 7.0f) "Right in the healthy 7–9 hour recovery zone."
                    else "Aiming for 7+ hours helps improve readiness and resting heart rate.",
                    tone = tone
                )
            )
        }

        return out.take(4)
    }

    private fun formatDistance(meters: Double, metric: Boolean): String =
        if (metric) "%.2f km".format(meters / 1000.0) else "%.2f mi".format(meters / 1609.344)

    private fun formatPace(durationSeconds: Long, distanceMeters: Double, metric: Boolean): String {
        val unitMeters = if (metric) 1000.0 else 1609.344
        val secPerUnit = ((durationSeconds.toDouble() / distanceMeters) * unitMeters).roundToInt()
        val mins = secPerUnit / 60
        val secs = secPerUnit % 60
        return "%d:%02d %s".format(mins, secs, if (metric) "/km" else "/mi")
    }
}
