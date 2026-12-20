package com.mikweb.healthchecksync.data

import android.content.Context
import androidx.health.connect.client.HealthConnectClient
import androidx.health.connect.client.permission.HealthPermission
import androidx.health.connect.client.records.*
import androidx.health.connect.client.request.AggregateGroupByDurationRequest
import androidx.health.connect.client.request.AggregateRequest
import androidx.health.connect.client.request.ReadRecordsRequest
import androidx.health.connect.client.time.TimeRangeFilter
import com.mikweb.healthchecksync.core.*
import java.time.Duration
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.ZoneOffset
import java.time.temporal.ChronoUnit
import kotlin.reflect.KClass

/** Read-only access to Health Connect. Only the official androidx client API is used. */
object HcPermissions {
    const val BACKGROUND = "android.permission.health.READ_HEALTH_DATA_IN_BACKGROUND"
    const val HISTORY = "android.permission.health.READ_HEALTH_DATA_HISTORY"

    val records: Map<Metric, List<KClass<out Record>>> = mapOf(
        Metric.STEPS to listOf(StepsRecord::class),
        Metric.DISTANCE to listOf(DistanceRecord::class),
        Metric.ACTIVE_KCAL to listOf(ActiveCaloriesBurnedRecord::class),
        Metric.FLOORS to listOf(FloorsClimbedRecord::class),
        Metric.HEART_RATE to listOf(HeartRateRecord::class),
        Metric.RESTING_HR to listOf(RestingHeartRateRecord::class),
        Metric.HRV to listOf(HeartRateVariabilityRmssdRecord::class),
        Metric.SPO2 to listOf(OxygenSaturationRecord::class),
        Metric.VO2MAX to listOf(Vo2MaxRecord::class),
        Metric.WEIGHT to listOf(WeightRecord::class),
        Metric.BODY_FAT to listOf(BodyFatRecord::class),
        Metric.BLOOD_PRESSURE to listOf(BloodPressureRecord::class),
        Metric.GLUCOSE to listOf(BloodGlucoseRecord::class),
        Metric.SLEEP to listOf(SleepSessionRecord::class),
        Metric.WORKOUTS to listOf(ExerciseSessionRecord::class),
    )

    /** Supplementary records read opportunistically (workout total kcal, speed): requested, but never gate a metric. */
    val extraRecords: List<KClass<out Record>> = listOf(TotalCaloriesBurnedRecord::class, SpeedRecord::class)

    fun readPermission(m: Metric): List<String> = records.getValue(m).map { HealthPermission.getReadPermission(it) }

    /** All permissions the app asks for in one dialog: every read permission, plus history and background. */
    fun all(includeExtras: Set<String>): Set<String> =
        (Metric.entries.flatMap { readPermission(it) } + extraRecords.map { HealthPermission.getReadPermission(it) }).toSet() + includeExtras

    fun granted(m: Metric, grantedSet: Set<String>) = readPermission(m).all { it in grantedSet }
}

class HcReader(context: Context, private val client: HealthConnectClient) {
    private val zone: ZoneId = ZoneId.systemDefault()
    private fun off(t: Instant, z: ZoneOffset?): ZoneOffset = z ?: zone.rules.getOffset(t)

    suspend fun grantedPermissions(): Set<String> = client.permissionController.getGrantedPermissions()

    suspend fun read(w: Window, metrics: Set<Metric>): SyncData {
        val range = TimeRangeFilter.between(w.since, w.until)
        val days = ArrayList<DayValue>()
        var d = SyncData()

        if (Metric.STEPS in metrics) d = d.copy(steps = hourly(w, StepsRecord.COUNT_TOTAL, { it.toDouble() }) { readAll<StepsRecord>(range).map { RawAmount(it.startTime, it.endTime, it.metadata.dataOrigin.packageName, it.count.toDouble()) } })
        if (Metric.DISTANCE in metrics) d = d.copy(distanceM = hourly(w, DistanceRecord.DISTANCE_TOTAL, { it.inMeters }) { readAll<DistanceRecord>(range).map { RawAmount(it.startTime, it.endTime, it.metadata.dataOrigin.packageName, it.distance.inMeters) } })
        if (Metric.ACTIVE_KCAL in metrics) d = d.copy(activeKcal = hourly(w, ActiveCaloriesBurnedRecord.ACTIVE_CALORIES_TOTAL, { it.inKilocalories }) { readAll<ActiveCaloriesBurnedRecord>(range).map { RawAmount(it.startTime, it.endTime, it.metadata.dataOrigin.packageName, it.energy.inKilocalories) } })
        if (Metric.FLOORS in metrics) d = d.copy(floors = hourly(w, FloorsClimbedRecord.FLOORS_CLIMBED_TOTAL, { it }) { readAll<FloorsClimbedRecord>(range).map { RawAmount(it.startTime, it.endTime, it.metadata.dataOrigin.packageName, it.floors) } })

        if (Metric.HEART_RATE in metrics) {
            val raw = ArrayList<HrSample>()
            for (r in readAll<HeartRateRecord>(range)) for (s in r.samples) raw.add(HrSample(s.time, off(s.time, r.startZoneOffset), s.beatsPerMinute.toInt()))
            d = d.copy(heartRate = HeartRateThinner.perMinute(raw))
        }
        if (Metric.RESTING_HR in metrics) days += perDay(readAll<RestingHeartRateRecord>(range), "restingHr", mean = true, { it.time }, { it.zoneOffset }) { it.beatsPerMinute.toDouble() }
        if (Metric.HRV in metrics) days += perDay(readAll<HeartRateVariabilityRmssdRecord>(range), "hrv", mean = true, { it.time }, { it.zoneOffset }) { it.heartRateVariabilityMillis }
        if (Metric.SPO2 in metrics) days += perDay(readAll<OxygenSaturationRecord>(range), "spo2", mean = true, { it.time }, { it.zoneOffset }) { it.percentage.value }
        if (Metric.VO2MAX in metrics) days += perDay(readAll<Vo2MaxRecord>(range), "vo2max", mean = false, { it.time }, { it.zoneOffset }) { it.vo2MillilitersPerMinuteKilogram }
        if (Metric.BODY_FAT in metrics) days += perDay(readAll<BodyFatRecord>(range), "bodyFatPct", mean = false, { it.time }, { it.zoneOffset }) { it.percentage.value }
        if (Metric.WEIGHT in metrics) {
            val ws = readAll<WeightRecord>(range)
            days += perDay(ws, "weightKg", mean = false, { it.time }, { it.zoneOffset }) { it.weight.inKilograms }
            d = d.copy(weight = ws.map { WeightSample(it.time, off(it.time, it.zoneOffset), it.weight.inKilograms) })
        }
        if (Metric.BLOOD_PRESSURE in metrics) d = d.copy(bloodPressure = readAll<BloodPressureRecord>(range).map {
            BpSample(it.time, off(it.time, it.zoneOffset), it.systolic.inMillimetersOfMercury, it.diastolic.inMillimetersOfMercury)
        }.filter { it.sys in 60.0..260.0 && it.dia in 30.0..160.0 })
        if (Metric.GLUCOSE in metrics) d = d.copy(glucose = readAll<BloodGlucoseRecord>(range).map {
            GlucoseSample(it.time, off(it.time, it.zoneOffset), it.level.inMilligramsPerDeciliter, mealOf(it.relationToMeal))
        })
        if (Metric.SLEEP in metrics) d = d.copy(sleep = sleep(readAll<SleepSessionRecord>(range)))
        if (Metric.WORKOUTS in metrics) d = d.copy(workouts = workouts(readAll<ExerciseSessionRecord>(range), metrics))
        return d.copy(days = days)
    }

    private suspend inline fun <reified T : Record> readAll(
        range: TimeRangeFilter,
        dataOriginFilter: Set<androidx.health.connect.client.records.metadata.DataOrigin> = emptySet(),
    ): List<T> {
        val out = ArrayList<T>()
        var token: String? = null
        do {
            val r = client.readRecords(ReadRecordsRequest(recordType = T::class, timeRangeFilter = range, dataOriginFilter = dataOriginFilter, pageSize = 5000, pageToken = token))
            out += r.records
            token = r.pageToken
        } while (!token.isNullOrEmpty())
        return out
    }

    /** One bucket per hour from Health Connect's own aggregation (it already de-duplicates apps and watches). */
    private suspend fun <T : Any> hourly(
        w: Window, metric: androidx.health.connect.client.aggregate.AggregateMetric<T>, conv: (T) -> Double,
        raw: suspend () -> List<RawAmount>,
    ): List<HourBucket> {
        val start = w.since.atZone(zone).truncatedTo(ChronoUnit.HOURS).toInstant()
        val res = client.aggregateGroupByDuration(
            AggregateGroupByDurationRequest(setOf(metric), TimeRangeFilter.between(start, w.until), Duration.ofHours(1)),
        )
        val out = res.mapNotNull { g ->
            val v = g.result[metric] ?: return@mapNotNull null
            val x = conv(v)
            if (x <= 0.0) null else HourBucket(g.startTime, g.zoneOffset, x)
        }
        if (out.isNotEmpty()) return out
        // aggregation empty: either really no data, or the writing app is not in Health Connect's priority list
        return HourFallback.buckets(raw(), zone)
    }

    private fun <R : Any> perDay(
        recs: List<R>, field: String, mean: Boolean, time: (R) -> Instant, zo: (R) -> ZoneOffset?, value: (R) -> Double,
    ): List<DayValue> {
        val byDay = LinkedHashMap<LocalDate, MutableList<Pair<Instant, Double>>>()
        for (r in recs) {
            val t = time(r)
            byDay.getOrPut(t.atOffset(off(t, zo(r))).toLocalDate()) { mutableListOf() }.add(t to value(r))
        }
        return byDay.map { (day, l) ->
            val v = if (mean) l.map { it.second }.average() else l.maxBy { it.first }.second
            DayValue(day.toString(), field, v)
        }
    }

    private fun mealOf(rel: Int): String? = when (rel) { // BloodGlucoseRecord.RELATION_TO_MEAL_*
        1 -> "general"; 2 -> "fasting"; 3 -> "before_meal"; 4 -> "after_meal"; else -> null
    }

    private fun sleep(sessions: List<SleepSessionRecord>): List<SleepSeg> {
        val out = ArrayList<SleepSeg>()
        for (s in sessions) {
            val so = off(s.startTime, s.startZoneOffset)
            val eo = off(s.endTime, s.endZoneOffset)
            if (s.stages.isEmpty()) {
                out += SleepSeg(s.startTime, so, s.endTime, eo, "sleeping")
            } else for (st in s.stages) {
                out += SleepSeg(st.startTime, off(st.startTime, s.startZoneOffset), st.endTime, off(st.endTime, s.endZoneOffset), stageName(st.stage))
            }
        }
        return out
    }

    // SleepSessionRecord.STAGE_TYPE_*
    private fun stageName(t: Int) = when (t) {
        1, 7 -> "awake"; 2 -> "sleeping"; 3 -> "out_of_bed"; 4 -> "light"; 5 -> "deep"; 6 -> "rem"; else -> "unknown"
    }

    private suspend fun workouts(recs: List<ExerciseSessionRecord>, metrics: Set<Metric>): List<WorkoutItem> {
        val granted = grantedPermissions()
        val out = ArrayList<WorkoutItem>(recs.size)
        for (r in recs) {
            val range = TimeRangeFilter.between(r.startTime, r.endTime)
            val origin = setOf(r.metadata.dataOrigin)
            var dist: Double? = null; var totalKcal: Double? = null; var activeKcal: Double? = null; var hr: Int? = null

            val wanted = HashSet<androidx.health.connect.client.aggregate.AggregateMetric<*>>()
            if (HealthPermission.getReadPermission(DistanceRecord::class) in granted) wanted += DistanceRecord.DISTANCE_TOTAL
            if (HealthPermission.getReadPermission(TotalCaloriesBurnedRecord::class) in granted) wanted += TotalCaloriesBurnedRecord.ENERGY_TOTAL
            if (HealthPermission.getReadPermission(ActiveCaloriesBurnedRecord::class) in granted) wanted += ActiveCaloriesBurnedRecord.ACTIVE_CALORIES_TOTAL
            if (HealthPermission.getReadPermission(HeartRateRecord::class) in granted) wanted += HeartRateRecord.BPM_AVG
            if (wanted.isNotEmpty()) runCatching {
                val a = client.aggregate(AggregateRequest(wanted, range, dataOriginFilter = origin))
                dist = a[DistanceRecord.DISTANCE_TOTAL]?.inMeters
                totalKcal = a[TotalCaloriesBurnedRecord.ENERGY_TOTAL]?.inKilocalories
                activeKcal = a[ActiveCaloriesBurnedRecord.ACTIVE_CALORIES_TOTAL]?.inKilocalories
                hr = a[HeartRateRecord.BPM_AVG]?.toInt()
            }

            // Fallback when Health Connect's aggregation returns nothing (writing app not in its priority list).
            if (dist == null && HealthPermission.getReadPermission(DistanceRecord::class) in granted) {
                dist = readAll<DistanceRecord>(range, origin).sumOf { it.distance.inMeters }.takeIf { it > 0.0 }
            }
            if (totalKcal == null && HealthPermission.getReadPermission(TotalCaloriesBurnedRecord::class) in granted) {
                totalKcal = readAll<TotalCaloriesBurnedRecord>(range, origin).sumOf { it.energy.inKilocalories }.takeIf { it > 0.0 }
            }
            if (activeKcal == null && HealthPermission.getReadPermission(ActiveCaloriesBurnedRecord::class) in granted) {
                activeKcal = readAll<ActiveCaloriesBurnedRecord>(range, origin).sumOf { it.energy.inKilocalories }.takeIf { it > 0.0 }
            }
            if (hr == null && HealthPermission.getReadPermission(HeartRateRecord::class) in granted) {
                val bpm = readAll<HeartRateRecord>(range, origin).flatMap { it.samples.map { s -> s.beatsPerMinute.toInt() } }.filter { it in 20..250 }
                if (bpm.isNotEmpty()) hr = Math.round(bpm.average()).toInt()
            }
            // Some apps (Fitbit cycling) write speed samples instead of a usable distance record: integrate and take the larger value.
            if (HealthPermission.getReadPermission(SpeedRecord::class) in granted) {
                val speedDist = runCatching {
                    val samples = readAll<SpeedRecord>(range, origin).flatMap { rec ->
                        rec.samples.filter { !it.time.isBefore(r.startTime) && !it.time.isAfter(r.endTime) }
                            .map { SpeedDistance.Sample(it.time.toEpochMilli(), it.speed.inMetersPerSecond) }
                    }
                    SpeedDistance.integrate(samples)
                }.getOrNull()
                if (speedDist != null && speedDist > (dist ?: 0.0)) dist = speedDist
            }

            val kcal = totalKcal?.takeIf { it > 0.0 } ?: activeKcal?.takeIf { it > 0.0 }
            val name = r.title?.trim()?.toString()?.takeIf { it.isNotEmpty() } ?: exerciseName(r.exerciseType)
            out += WorkoutItem(r.startTime, off(r.startTime, r.startZoneOffset), r.endTime, off(r.endTime, r.endZoneOffset), name, dist?.takeIf { it > 0.0 }, kcal, hr)
        }
        return out
    }

    companion object {
        private val names = mapOf(
            0 to "Other",
            2 to "Badminton", 4 to "Baseball", 5 to "Basketball",
            8 to "Biking", 9 to "Biking", 10 to "BootCamp", 11 to "Boxing",
            13 to "Calisthenics", 14 to "Cricket", 16 to "Dancing",
            25 to "Elliptical", 26 to "ExerciseClass", 27 to "Fencing",
            28 to "Football", 29 to "AustralianFootball", 31 to "FrisbeeDisc",
            32 to "Golf", 33 to "GuidedBreathing", 34 to "Gymnastics", 35 to "Handball",
            36 to "Hiit", 37 to "Hiking", 38 to "IceHockey", 39 to "IceSkating",
            44 to "MartialArts", 46 to "Paddling", 47 to "Paragliding", 48 to "Pilates",
            50 to "Racquetball", 51 to "RockClimbing", 52 to "RollerHockey", 53 to "Rowing", 54 to "Rowing",
            55 to "Rugby", 56 to "Running", 57 to "Running", 58 to "Sailing", 59 to "ScubaDiving",
            60 to "Skating", 61 to "Skiing", 62 to "Snowboarding", 63 to "Snowshoeing",
            64 to "Soccer", 65 to "Softball", 66 to "Squash",
            68 to "StairClimbing", 69 to "StairClimbing", 70 to "StrengthTraining",
            71 to "Stretching", 72 to "Surfing", 73 to "Swimming", 74 to "Swimming",
            75 to "TableTennis", 76 to "Tennis", 78 to "Volleyball", 79 to "Walking",
            80 to "WaterPolo", 81 to "Weightlifting", 82 to "Wheelchair", 83 to "Yoga",
        )
        fun exerciseName(type: Int) = names[type] ?: "Other"
    }
}
