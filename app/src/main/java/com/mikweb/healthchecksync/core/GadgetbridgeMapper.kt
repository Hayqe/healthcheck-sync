package com.mikweb.healthchecksync.core

import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.temporal.ChronoUnit

/**
 * Pure mapping from raw Gadgetbridge (Huawei) SQLite rows to [SyncData]. No Android imports, so it is
 * unit-testable.
 *
 * Timestamp conventions follow Gadgetbridge: activity and workout timestamps are Unix SECONDS,
 * sleep stats/stage timestamps are Unix MILLISECONDS.
 *
 * Only the Huawei/Honor device tables are modelled here; the reader ignores other device families.
 */
object GadgetbridgeMapper {

    /** One aggregated minute of activity data (already de-duplicated across Huawei `source` bytes). */
    data class ActivityRow(
        val timestampSec: Long,
        val steps: Int,
        val calories: Int,
        val distanceM: Int,
        val spo: Int,
        val heartRate: Int,
        val restingHr: Int,
    )

    data class SleepStageRow(val timestampMs: Long, val stage: Int)

    data class SleepStatsRow(val timestampMs: Long, val wakeupTimeMs: Long)

    data class WorkoutRow(val startSec: Long, val endSec: Long, val type: Int, val distanceM: Int, val calories: Int, val hrAvg: Int? = null)

    /** Huawei sleep stage int -> contract stage name (mirrors HuaweiSleepSessionProvider.sleepStageToActivityKind). */
    fun sleepStageName(stage: Int): String = when (stage) {
        1, 5 -> "light" // 5 = nap
        2 -> "rem"
        3 -> "deep"
        4 -> "awake"
        else -> "unknown"
    }

    /** Huawei workout TYPE byte -> contract-readable name (HuaweiWorkoutGbParser.HuaweiActivityType). */
    fun workoutTypeName(type: Int): String = when (type) {
        1 -> "Running"
        2 -> "Walking"
        3 -> "Biking"
        4 -> "Hiking"
        5 -> "Running"
        6 -> "Swimming"
        7 -> "Biking"
        8 -> "Swimming"
        11 -> "Running"
        13 -> "Walking"
        14 -> "Hiking"
        21 -> "JumpRoping"
        128 -> "TableTennis"
        129 -> "Badminton"
        130 -> "Tennis"
        131 -> "Soccer"
        132 -> "Basketball"
        133 -> "Volleyball"
        134 -> "Elliptical"
        135 -> "Rowing"
        136 -> "StairClimbing"
        137 -> "Yoga"
        138 -> "Pilates"
        139 -> "Aerobics"
        140 -> "StrengthTraining"
        141 -> "Biking"
        143 -> "Hiit"
        145 -> "Crossfit"
        149 -> "Boxing"
        151, 164 -> "MartialArts"
        153, 154, 155, 156, 162, 165, 167 -> "Dancing"
        177 -> "StairClimbing"
        else -> "Other"
    }

    fun map(
        activity: List<ActivityRow>,
        sleepStages: List<SleepStageRow>,
        sleepStats: List<SleepStatsRow>,
        workouts: List<WorkoutRow>,
        metrics: Set<Metric>,
        zone: ZoneId,
    ): SyncData {
        var d = SyncData()
        if (Metric.STEPS in metrics) d = d.copy(steps = hourly(activity, zone) { it.steps })
        if (Metric.DISTANCE in metrics) d = d.copy(distanceM = hourly(activity, zone) { it.distanceM })
        if (Metric.ACTIVE_KCAL in metrics) d = d.copy(activeKcal = hourly(activity, zone) { it.calories })
        if (Metric.HEART_RATE in metrics) {
            val hr = activity.filter { it.heartRate in 20..250 }.map {
                val t = Instant.ofEpochSecond(it.timestampSec)
                HrSample(t, zone.rules.getOffset(t), it.heartRate)
            }
            d = d.copy(heartRate = HeartRateThinner.perMinute(hr))
        }
        val days = ArrayList<DayValue>()
        if (Metric.RESTING_HR in metrics) days += perDay(activity, zone, "restingHr", mean = false, value = { it.restingHr }, valid = { it.restingHr in 1..250 })
        if (Metric.SPO2 in metrics) days += perDay(activity, zone, "spo2", mean = true, value = { it.spo }, valid = { it.spo in 1..100 })
        if (Metric.SLEEP in metrics) d = d.copy(sleep = sleep(sleepStats, sleepStages, zone))
        if (Metric.WORKOUTS in metrics) d = d.copy(workouts = workouts.map {
            val start = Instant.ofEpochSecond(it.startSec)
            val end = Instant.ofEpochSecond(it.endSec)
            WorkoutItem(
                start, zone.rules.getOffset(start), end, zone.rules.getOffset(end),
                workoutTypeName(it.type),
                it.distanceM.takeIf { v -> v > 0 }?.toDouble(),
                it.calories.takeIf { v -> v > 0 }?.toDouble(),
                it.hrAvg,
            )
        })
        return d.copy(days = days)
    }

    private fun hourly(rows: List<ActivityRow>, zone: ZoneId, value: (ActivityRow) -> Int): List<HourBucket> {
        val sum = HashMap<Instant, Double>()
        for (r in rows) {
            val v = value(r)
            if (v <= 0) continue
            val hour = Instant.ofEpochSecond(r.timestampSec).atZone(zone).truncatedTo(ChronoUnit.HOURS).toInstant()
            sum.merge(hour, v.toDouble(), Double::plus)
        }
        return sum.map { (h, v) -> HourBucket(h, zone.rules.getOffset(h), v) }.sortedBy { it.start }
    }

    private fun perDay(
        rows: List<ActivityRow>, zone: ZoneId, field: String, mean: Boolean,
        value: (ActivityRow) -> Int, valid: (ActivityRow) -> Boolean,
    ): List<DayValue> {
        val byDay = LinkedHashMap<LocalDate, MutableList<Pair<Instant, Double>>>()
        for (r in rows) {
            if (!valid(r)) continue
            val t = Instant.ofEpochSecond(r.timestampSec)
            byDay.getOrPut(t.atZone(zone).toLocalDate()) { mutableListOf() }.add(t to value(r).toDouble())
        }
        return byDay.map { (day, l) ->
            val v = if (mean) l.map { it.second }.average() else l.maxBy { it.first }.second
            DayValue(day.toString(), field, v)
        }
    }

    private fun sleep(stats: List<SleepStatsRow>, stages: List<SleepStageRow>, zone: ZoneId): List<SleepSeg> {
        val sorted = stages.sortedBy { it.timestampMs }
        val out = ArrayList<SleepSeg>()
        for (s in stats) {
            if (s.wakeupTimeMs <= s.timestampMs) continue
            val segs = sorted.filter { it.timestampMs in s.timestampMs until s.wakeupTimeMs }
            if (segs.isEmpty()) {
                out += seg(s.timestampMs, s.wakeupTimeMs, "sleeping", zone)
                continue
            }
            var i = 0
            while (i < segs.size) {
                val stage = sleepStageName(segs[i].stage)
                var j = i + 1
                while (j < segs.size && sleepStageName(segs[j].stage) == stage) j++
                val end = if (j < segs.size) segs[j].timestampMs else s.wakeupTimeMs
                out += seg(segs[i].timestampMs, end, stage, zone)
                i = j
            }
        }
        return out
    }

    private fun seg(startMs: Long, endMs: Long, stage: String, zone: ZoneId): SleepSeg {
        val s = Instant.ofEpochMilli(startMs)
        val e = Instant.ofEpochMilli(endMs)
        return SleepSeg(s, zone.rules.getOffset(s), e, zone.rules.getOffset(e), stage)
    }
}
