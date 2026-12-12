package com.mikweb.healthchecksync

import com.mikweb.healthchecksync.core.*
import org.junit.Assert.*
import org.junit.Test
import java.time.Duration
import java.time.Instant
import java.time.ZoneId
import java.time.ZoneOffset

class PlannerChunkTest {
    private val zone = ZoneId.of("Europe/Berlin")
    private val now = Instant.parse("2026-12-01T08:00:00Z") // 09:00 local

    @Test fun firstRunBackfills30DaysInSevenDayWindows() {
        val w = SyncPlanner.plan(now, null, 30, zone)
        assertEquals(Instant.parse("2026-10-31T23:00:00Z"), w.first().since) // 1 Nov 00:00 local = 30 days before 1 Dec
        assertEquals(now, w.last().until)
        w.forEach { assertTrue(Duration.between(it.since, it.until) <= Duration.ofDays(7).plusHours(1)) }
        for (i in 1 until w.size) assertEquals(w[i - 1].until, w[i].since) // contiguous, nothing skipped
        assertEquals(5, w.size)
    }

    @Test fun laterRunsStartFromCursorMinusOverlapButAtLeastYesterday() {
        val cursor = Instant.parse("2026-12-01T05:00:00Z")
        val w = SyncPlanner.plan(now, cursor, 30, zone)
        assertEquals(1, w.size)
        // yesterday 00:00 local (30 Nov) is earlier than cursor - 2h, so it wins
        assertEquals(Instant.parse("2026-11-29T23:00:00Z"), w[0].since)
        assertEquals(now, w[0].until)
    }

    @Test fun oldCursorUsesOverlapOnly() {
        val cursor = Instant.parse("2026-11-20T10:00:00Z")
        val w = SyncPlanner.plan(now, cursor, 30, zone)
        assertEquals(cursor.minus(Duration.ofHours(2)), w.first().since)
    }

    @Test fun neverGoesBeyondServerWindow() {
        val w = SyncPlanner.plan(now, Instant.parse("2025-01-01T00:00:00Z"), 365, zone)
        val floor = Instant.parse("2026-10-17T22:00:00Z") // 44 days before 1 Dec local midnight, CEST->CET handled
        assertFalse(w.first().since.isBefore(floor.minus(Duration.ofHours(2))))
        val first = SyncPlanner.plan(now, null, 365, zone)
        assertTrue(Duration.between(first.first().since, now).toDays() <= 45)
    }

    @Test fun cursorOnlyAdvancesWithWindows() {
        // contract of the engine: cursor = window.until after success; a failed window leaves the next plan starting there
        val w = SyncPlanner.plan(now, null, 30, zone)
        val cursorAfterTwo = w[1].until
        val replanned = SyncPlanner.plan(now, cursorAfterTwo, 30, zone)
        assertTrue(replanned.first().since <= cursorAfterTwo)
        assertEquals(now, replanned.last().until)
    }

    @Test fun nothingToDoWhenCursorIsNow() {
        val w = SyncPlanner.plan(now, now, 30, zone)
        assertEquals(1, w.size) // still re-sends yesterday + today (idempotent)
    }

    // ----- chunking -----
    private fun hr(n: Int) = (0 until n).map { HrSample(Instant.ofEpochSecond(1_700_000_000L + it * 60), ZoneOffset.UTC, 60 + it % 30) }

    @Test fun smallPayloadIsOneChunk() {
        assertEquals(1, Chunker.split(SyncData(heartRate = hr(100))).size)
    }

    @Test fun largeHeartRateIsSplitWithoutLosingRows() {
        val d = SyncData(heartRate = hr(25_000), steps = listOf(HourBucket(Instant.EPOCH, ZoneOffset.UTC, 5.0)), sleep = listOf(SleepSeg(Instant.EPOCH, ZoneOffset.UTC, Instant.EPOCH.plusSeconds(60), ZoneOffset.UTC, "deep")))
        val parts = Chunker.split(d, 10_000)
        assertEquals(d.rowCount, parts.sumOf { it.rowCount })
        assertTrue(parts.all { it.rowCount <= 10_000 })
        assertEquals(25_000, parts.sumOf { it.heartRate.size })
        assertEquals(1, parts.count { it.sleep.isNotEmpty() }) // a sleep session is never split
        assertEquals(1, parts.count { it.steps.isNotEmpty() })
    }

    @Test fun halveSplitsAfter413() {
        val d = SyncData(heartRate = hr(1000))
        val parts = Chunker.halve(d)
        assertEquals(2, parts.size)
        assertEquals(1000, parts.sumOf { it.rowCount })
        val one = SyncData(heartRate = hr(1))
        assertEquals(listOf(one), Chunker.halve(one))
    }

    @Test fun rePlanIsIdempotentForSamePayload() {
        // same input -> byte-identical JSON, so a re-send is a pure repeat for the server
        val dev = DeviceInfo("P", "P", "A", "0")
        val d = SyncData(heartRate = hr(50))
        val a = PayloadBuilder.build(dev, Instant.EPOCH, Instant.EPOCH, d).toString()
        val b = PayloadBuilder.build(dev, Instant.EPOCH, Instant.EPOCH, d).toString()
        assertEquals(a, b)
    }
}
