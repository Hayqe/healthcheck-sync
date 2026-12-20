package com.mikweb.healthchecksync

import com.mikweb.healthchecksync.core.SpeedDistance
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class SpeedDistanceTest {
    private fun s(tSeconds: Long, v: Double) = SpeedDistance.Sample(tSeconds * 1000, v)

    @Test fun integratesTrapezoid() {
        // 0->10 s at 2 m/s, 10->20 s ramping from 2 to 4 m/s: 20 + 30 = 50 m
        val meters = SpeedDistance.integrate(listOf(s(0, 2.0), s(10, 2.0), s(20, 4.0)))!!
        assertEquals(50.0, meters, 1e-9)
    }

    @Test fun bridgesContiguousChunks() {
        // two 1-minute-ish chunks with a 1 s gap still add up (records are chunks, not pauses)
        val meters = SpeedDistance.integrate(listOf(s(0, 5.0), s(1, 5.0), s(2, 5.0), s(3, 5.0)))!!
        assertEquals(15.0, meters, 1e-9)
    }

    @Test fun ignoresGapsLongerThanTenSeconds() {
        // 20 s gap is a pause: only the two 1 s intervals (5 m each) count
        val meters = SpeedDistance.integrate(listOf(s(0, 5.0), s(1, 5.0), s(21, 5.0), s(22, 5.0)))!!
        assertEquals(10.0, meters, 1e-9)
    }

    @Test fun returnsNullWithoutUsablePairs() {
        assertNull(SpeedDistance.integrate(emptyList()))
        assertNull(SpeedDistance.integrate(listOf(s(0, 5.0))))
        assertNull(SpeedDistance.integrate(listOf(s(0, 0.0), s(1, 0.0))))
    }
}
