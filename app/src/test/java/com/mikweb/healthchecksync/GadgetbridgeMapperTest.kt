package com.mikweb.healthchecksync

import com.mikweb.healthchecksync.core.GadgetbridgeMapper
import com.mikweb.healthchecksync.core.Metric
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.ZoneId
import java.time.ZoneOffset

class GadgetbridgeMapperTest {

    private val zone: ZoneId = ZoneId.of("UTC")
    private val all = Metric.entries.toSet()

    private fun activity(vararg rows: GadgetbridgeMapper.ActivityRow) = rows.toList()

    @Test
    fun stepsAreSummedPerHour() {
        val rows = activity(
            GadgetbridgeMapper.ActivityRow(3600L, steps = 10, calories = 0, distanceM = 0, spo = 0, heartRate = 0, restingHr = 0),
            GadgetbridgeMapper.ActivityRow(3660L, steps = 20, calories = 0, distanceM = 0, spo = 0, heartRate = 0, restingHr = 0),
            GadgetbridgeMapper.ActivityRow(7200L, steps = 5, calories = 0, distanceM = 0, spo = 0, heartRate = 0, restingHr = 0),
        )
        val d = GadgetbridgeMapper.map(rows, emptyList(), emptyList(), emptyList(), setOf(Metric.STEPS), zone)
        assertEquals(2, d.steps.size)
        val first = d.steps.first()
        assertEquals(3600L, first.start.epochSecond)
        assertEquals(30.0, first.value, 0.001)
        assertEquals(ZoneOffset.UTC, first.offset)
        assertEquals(5.0, d.steps[1].value, 0.001)
    }

    @Test
    fun heartRateIsFilteredAndAveragedPerMinute() {
        val rows = activity(
            GadgetbridgeMapper.ActivityRow(3600L, steps = 0, calories = 0, distanceM = 0, spo = 0, heartRate = 80, restingHr = 0),
            GadgetbridgeMapper.ActivityRow(3630L, steps = 0, calories = 0, distanceM = 0, spo = 0, heartRate = 100, restingHr = 0),
            GadgetbridgeMapper.ActivityRow(3700L, steps = 0, calories = 0, distanceM = 0, spo = 0, heartRate = 300, restingHr = 0), // out of range
            GadgetbridgeMapper.ActivityRow(3800L, steps = 0, calories = 0, distanceM = 0, spo = 0, heartRate = 10, restingHr = 0),  // out of range
        )
        val d = GadgetbridgeMapper.map(rows, emptyList(), emptyList(), emptyList(), setOf(Metric.HEART_RATE), zone)
        assertEquals(1, d.heartRate.size)
        assertEquals(90, d.heartRate[0].bpm)
    }

    @Test
    fun spo2IsAveragedPerDay() {
        val rows = activity(
            GadgetbridgeMapper.ActivityRow(3600L, steps = 0, calories = 0, distanceM = 0, spo = 96, heartRate = 0, restingHr = 0),
            GadgetbridgeMapper.ActivityRow(7200L, steps = 0, calories = 0, distanceM = 0, spo = 98, heartRate = 0, restingHr = 0),
        )
        val d = GadgetbridgeMapper.map(rows, emptyList(), emptyList(), emptyList(), setOf(Metric.SPO2), zone)
        assertEquals(1, d.days.size)
        assertEquals("spo2", d.days[0].field)
        assertEquals(97.0, d.days[0].value, 0.001)
    }

    @Test
    fun restingHrKeepsLatestOfTheDay() {
        val rows = activity(
            GadgetbridgeMapper.ActivityRow(3600L, steps = 0, calories = 0, distanceM = 0, spo = 0, heartRate = 0, restingHr = 50),
            GadgetbridgeMapper.ActivityRow(7200L, steps = 0, calories = 0, distanceM = 0, spo = 0, heartRate = 0, restingHr = 55),
        )
        val d = GadgetbridgeMapper.map(rows, emptyList(), emptyList(), emptyList(), setOf(Metric.RESTING_HR), zone)
        assertEquals(1, d.days.size)
        assertEquals("restingHr", d.days[0].field)
        assertEquals(55.0, d.days[0].value, 0.001)
    }

    @Test
    fun sleepStagesAreMappedAndMerged() {
        val stats = listOf(GadgetbridgeMapper.SleepStatsRow(timestampMs = 1000L, wakeupTimeMs = 5000L))
        val stages = listOf(
            GadgetbridgeMapper.SleepStageRow(1000L, 1), // light
            GadgetbridgeMapper.SleepStageRow(2000L, 1), // light (merged)
            GadgetbridgeMapper.SleepStageRow(3000L, 3), // deep
            GadgetbridgeMapper.SleepStageRow(4000L, 4), // awake
        )
        val d = GadgetbridgeMapper.map(emptyList(), stages, stats, emptyList(), setOf(Metric.SLEEP), zone)
        assertEquals(3, d.sleep.size)
        assertEquals("light", d.sleep[0].stage)
        assertEquals(1000L, d.sleep[0].start.toEpochMilli())
        assertEquals(3000L, d.sleep[0].end.toEpochMilli())
        assertEquals("deep", d.sleep[1].stage)
        assertEquals("awake", d.sleep[2].stage)
        assertEquals(5000L, d.sleep[2].end.toEpochMilli())
    }

    @Test
    fun sleepWithoutStagesBecomesOneSleepingSegment() {
        val stats = listOf(GadgetbridgeMapper.SleepStatsRow(timestampMs = 1000L, wakeupTimeMs = 5000L))
        val d = GadgetbridgeMapper.map(emptyList(), emptyList(), stats, emptyList(), setOf(Metric.SLEEP), zone)
        assertEquals(1, d.sleep.size)
        assertEquals("sleeping", d.sleep[0].stage)
    }

    @Test
    fun workoutsAreMapped() {
        val workouts = listOf(GadgetbridgeMapper.WorkoutRow(startSec = 3600L, endSec = 7200L, type = 1, distanceM = 5000, calories = 320))
        val d = GadgetbridgeMapper.map(emptyList(), emptyList(), emptyList(), workouts, setOf(Metric.WORKOUTS), zone)
        assertEquals(1, d.workouts.size)
        assertEquals(5000.0, d.workouts[0].distanceM!!, 0.001)
        assertEquals(320.0, d.workouts[0].kcal!!, 0.001)
        assertEquals("Running", d.workouts[0].type)
    }

    @Test
    fun unknownWorkoutTypeFallsBackToOther() {
        val workouts = listOf(GadgetbridgeMapper.WorkoutRow(startSec = 3600L, endSec = 7200L, type = 999, distanceM = 0, calories = 0))
        val d = GadgetbridgeMapper.map(emptyList(), emptyList(), emptyList(), workouts, setOf(Metric.WORKOUTS), zone)
        assertEquals("Other", d.workouts[0].type)
    }

    @Test
    fun rowingWorkoutMapsToRowing() {
        val workouts = listOf(GadgetbridgeMapper.WorkoutRow(startSec = 3600L, endSec = 7200L, type = 135, distanceM = 0, calories = 446))
        val d = GadgetbridgeMapper.map(emptyList(), emptyList(), emptyList(), workouts, setOf(Metric.WORKOUTS), zone)
        assertEquals("Rowing", d.workouts[0].type)
        assertEquals(446.0, d.workouts[0].kcal!!, 0.001)
    }

    @Test
    fun workoutAverageHeartRateIsPassedThrough() {
        val workouts = listOf(GadgetbridgeMapper.WorkoutRow(startSec = 3600L, endSec = 7200L, type = 6, distanceM = 0, calories = 300, hrAvg = 166))
        val d = GadgetbridgeMapper.map(emptyList(), emptyList(), emptyList(), workouts, setOf(Metric.WORKOUTS), zone)
        assertEquals(166, d.workouts[0].hrAvg)
    }

    @Test
    fun workoutWithoutHeartRateHasNullHrAvg() {
        val workouts = listOf(GadgetbridgeMapper.WorkoutRow(startSec = 3600L, endSec = 7200L, type = 1, distanceM = 100, calories = 5))
        val d = GadgetbridgeMapper.map(emptyList(), emptyList(), emptyList(), workouts, setOf(Metric.WORKOUTS), zone)
        assertEquals(null, d.workouts[0].hrAvg)
    }

    @Test
    fun unsupportedMetricsProduceNoRows() {
        val rows = activity(
            GadgetbridgeMapper.ActivityRow(3600L, steps = 10, calories = 0, distanceM = 0, spo = 0, heartRate = 0, restingHr = 0),
        )
        val d = GadgetbridgeMapper.map(rows, emptyList(), emptyList(), emptyList(), setOf(Metric.WEIGHT, Metric.GLUCOSE), zone)
        assertTrue(d.days.isEmpty())
        assertTrue(d.steps.isEmpty())
    }
}
