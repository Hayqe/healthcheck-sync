package com.mikweb.healthchecksync

import com.mikweb.healthchecksync.core.*
import com.mikweb.healthchecksync.data.HcReader
import org.junit.Assert.*
import org.junit.Test
import java.time.Instant
import java.time.ZoneOffset

class PayloadTest {
    private val dev = DeviceInfo("Pixel 8", "Google Pixel 8", "Android 15", "0.1.0")
    private val cet = ZoneOffset.ofHours(1)
    private val t0 = Instant.parse("2026-12-01T06:00:00Z")

    @Test fun headerFollowsContract() {
        val j = PayloadBuilder.build(dev, Instant.parse("2026-11-30T23:00:00Z"), Instant.parse("2026-12-01T08:00:00Z"), SyncData())
        assertEquals(1, j.getInt("v"))
        assertEquals("Pixel 8", j.getJSONObject("device").getString("label"))
        assertEquals("0.1.0", j.getJSONObject("device").getString("app"))
        assertFalse(j.has("hourly")); assertFalse(j.has("samples")); assertFalse(j.has("days"))
        assertTrue(j.getString("since").matches(Regex("""\d{4}-\d\d-\d\dT\d\d:\d\d:\d\d(Z|[+-]\d\d:\d\d)""")))
    }

    @Test fun hourlyDropsZeroBucketsAndKeepsOffset() {
        val d = SyncData(steps = listOf(HourBucket(t0, cet, 812.0), HourBucket(t0.plusSeconds(3600), cet, 0.0)),
            distanceM = listOf(HourBucket(t0, cet, 640.54)))
        val j = PayloadBuilder.build(dev, t0, t0.plusSeconds(7200), d)
        val steps = j.getJSONObject("hourly").getJSONArray("steps")
        assertEquals(1, steps.length())
        assertEquals("2026-12-01T07:00:00+01:00", steps.getJSONObject(0).getString("t"))
        assertEquals(812.0, steps.getJSONObject(0).getDouble("v"), 0.0)
        assertEquals(640.5, j.getJSONObject("hourly").getJSONArray("distanceM").getJSONObject(0).getDouble("v"), 0.0001)
    }

    @Test fun daysMergeFieldsPerDay() {
        val d = SyncData(days = listOf(DayValue("2026-12-01", "restingHr", 54.0), DayValue("2026-12-01", "hrv", 41.5), DayValue("2026-11-30", "weightKg", 78.2)))
        val arr = PayloadBuilder.build(dev, t0, t0, d).getJSONArray("days")
        assertEquals(2, arr.length())
        assertEquals("2026-11-30", arr.getJSONObject(0).getString("day"))
        assertEquals(54.0, arr.getJSONObject(1).getDouble("restingHr"), 0.0)
        assertEquals(41.5, arr.getJSONObject(1).getDouble("hrv"), 0.0)
    }

    @Test fun samplesShapes() {
        val d = SyncData(
            sleep = listOf(SleepSeg(t0, cet, t0.plusSeconds(3300), cet, "deep")),
            bloodPressure = listOf(BpSample(t0, cet, 128.0, 82.0)),
            glucose = listOf(GlucoseSample(t0, cet, 96.0, "fasting"), GlucoseSample(t0.plusSeconds(60), cet, 110.0, null)),
            weight = listOf(WeightSample(t0, cet, 78.2)),
            workouts = listOf(WorkoutItem(t0, cet, t0.plusSeconds(2400), cet, "Running", 6200.0, 410.0, 148), WorkoutItem(t0, cet, t0.plusSeconds(60), cet, "Other", null, null, null)),
        )
        val s = PayloadBuilder.build(dev, t0, t0, d).getJSONObject("samples")
        assertEquals("deep", s.getJSONArray("sleep").getJSONObject(0).getString("stage"))
        assertEquals(128.0, s.getJSONArray("bloodPressure").getJSONObject(0).getDouble("sys"), 0.0)
        assertEquals("fasting", s.getJSONArray("glucose").getJSONObject(0).getString("meal"))
        assertFalse(s.getJSONArray("glucose").getJSONObject(1).has("meal"))
        assertEquals(78.2, s.getJSONArray("weight").getJSONObject(0).getDouble("kg"), 0.0)
        val w = s.getJSONArray("workouts")
        assertEquals(6200.0, w.getJSONObject(0).getDouble("distanceM"), 0.0)
        assertEquals(148, w.getJSONObject(0).getInt("hrAvg"))
        assertFalse(w.getJSONObject(1).has("distanceM"))
    }

    @Test fun exerciseNameMapsKnownTypes() {
        assertEquals("BootCamp", HcReader.exerciseName(10))
        assertEquals("Running", HcReader.exerciseName(56))
        assertEquals("Weightlifting", HcReader.exerciseName(81))
        assertEquals("Other", HcReader.exerciseName(0))
        assertEquals("Other", HcReader.exerciseName(999))
    }

    @Test fun heartRateThinnedToOnePerMinuteMean() {
        val raw = listOf(
            HrSample(t0.plusSeconds(1), cet, 60), HrSample(t0.plusSeconds(20), cet, 70), HrSample(t0.plusSeconds(40), cet, 80),
            HrSample(t0.plusSeconds(61), cet, 90), HrSample(t0.plusSeconds(100), cet, 400), HrSample(t0.plusSeconds(130), cet, 10),
        )
        val out = HeartRateThinner.perMinute(raw)
        assertEquals(2, out.size) // out-of-range 400 and 10 are dropped
        assertEquals(70, out[0].bpm)
        assertEquals(90, out[1].bpm)
        assertEquals(t0, out[0].time)
    }

    @Test fun newestByMetricTracksFreshness() {
        val d = SyncData(steps = listOf(HourBucket(t0, cet, 5.0), HourBucket(t0.plusSeconds(3600), cet, 5.0)), sleep = listOf(SleepSeg(t0, cet, t0.plusSeconds(100), cet, "rem")))
        val m = d.newestByMetric()
        assertEquals(t0.plusSeconds(3600).toEpochMilli(), m[Metric.STEPS])
        assertEquals(t0.plusSeconds(100).toEpochMilli(), m[Metric.SLEEP])
        assertNull(m[Metric.GLUCOSE])
    }

    @Test fun errorMapping() {
        assertEquals(SyncErrorCode.UNAUTHORIZED, HttpErrors.fromResponse(401, "unauthorized"))
        assertEquals(SyncErrorCode.DISABLED, HttpErrors.fromResponse(403, "disabled"))
        assertEquals(SyncErrorCode.TOO_LARGE, HttpErrors.fromResponse(413, "too_large"))
        assertEquals(SyncErrorCode.RATE_LIMITED, HttpErrors.fromResponse(429, null))
        assertEquals(SyncErrorCode.UNSUPPORTED_VERSION, HttpErrors.fromResponse(400, "unsupported_version"))
        assertEquals(SyncErrorCode.BAD_PAYLOAD, HttpErrors.fromResponse(400, "invalid_payload"))
        assertEquals(SyncErrorCode.SERVER, HttpErrors.fromResponse(503, null))
        assertTrue(SyncErrorCode.SERVER.transient); assertFalse(SyncErrorCode.UNAUTHORIZED.transient)
    }
}
