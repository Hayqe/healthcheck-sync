package com.mikweb.healthchecksync.core

/**
 * Estimates distance from speed samples by integrating them with the trapezoid rule.
 * A gap larger than [MAX_GAP_MS] between consecutive samples is treated as a pause and not bridged.
 */
object SpeedDistance {
    data class Sample(val timeMs: Long, val metersPerSecond: Double)

    const val MAX_GAP_MS = 10_000L

    fun integrate(samples: List<Sample>): Double? {
        val sorted = samples.sortedBy { it.timeMs }
        var meters = 0.0
        var used = false
        for (i in 1 until sorted.size) {
            val a = sorted[i - 1]
            val b = sorted[i]
            val dtMs = b.timeMs - a.timeMs
            if (dtMs <= 0 || dtMs > MAX_GAP_MS) continue
            val v = (a.metersPerSecond + b.metersPerSecond) / 2.0
            if (!v.isFinite() || v <= 0.0) continue
            meters += v * dtMs / 1000.0
            used = true
        }
        return if (used) meters else null
    }
}
