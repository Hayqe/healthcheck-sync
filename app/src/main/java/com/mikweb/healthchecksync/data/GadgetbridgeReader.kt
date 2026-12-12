package com.mikweb.healthchecksync.data

import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.net.Uri
import com.mikweb.healthchecksync.core.GadgetbridgeMapper
import com.mikweb.healthchecksync.core.Metric
import com.mikweb.healthchecksync.core.SyncData
import com.mikweb.healthchecksync.core.SyncErrorCode
import com.mikweb.healthchecksync.core.SyncException
import com.mikweb.healthchecksync.core.Window
import java.io.File
import java.time.ZoneId

/**
 * Reads the data Gadgetbridge periodically auto-exports as a SQLite database (the `Gadgetbridge`
 * file). The user picks that file once (Storage Access Framework); we copy it to a local cache and
 * query it read-only. No Google, no Health Connect, no third-party calls.
 */
class GadgetbridgeReader(private val ctx: Context, private val dbUri: Uri?) : HealthDataSource {

    companion object {
        const val GADGETBRIDGE_PACKAGE = "nodomain.freeyourgadget.gadgetbridge"

        /** Metrics a Huawei Watch GT / band can provide through Gadgetbridge; the rest stay empty. */
        val SUPPORTED: Set<Metric> = setOf(
            Metric.STEPS, Metric.DISTANCE, Metric.ACTIVE_KCAL, Metric.HEART_RATE,
            Metric.RESTING_HR, Metric.SPO2, Metric.SLEEP, Metric.WORKOUTS,
        )
    }

    override suspend fun availability(): SourceAvailability {
        if (!gadgetbridgeInstalled()) return SourceAvailability.PROVIDER_MISSING
        if (dbUri == null) return SourceAvailability.NO_EXPORT
        return try {
            val f = materialize()
            if (f != null && f.canRead()) SourceAvailability.READY else SourceAvailability.NO_ACCESS
        } catch (e: Exception) {
            SourceAvailability.NO_ACCESS
        }
    }

    override suspend fun readable(metrics: Collection<Metric>): Set<Metric> =
        metrics.toSet().intersect(SUPPORTED)

    override suspend fun read(window: Window, metrics: Set<Metric>): SyncData {
        val local = materialize() ?: throw SyncException(SyncErrorCode.SOURCE_UNAVAILABLE, "export copy failed")
        val db = SQLiteDatabase.openDatabase(local.absolutePath, null, SQLiteDatabase.OPEN_READONLY)
        db.use {
            val zone = ZoneId.systemDefault()
            val activity = if (metrics.any { it in ACTIVITY_METRICS }) queryActivity(db, window) else emptyList()
            val stats = if (Metric.SLEEP in metrics) querySleepStats(db, window) else emptyList()
            val stages = if (stats.isNotEmpty()) querySleepStages(db, stats) else emptyList()
            val workouts = if (Metric.WORKOUTS in metrics) queryWorkouts(db, window) else emptyList()
            return GadgetbridgeMapper.map(activity, stages, stats, workouts, metrics, zone)
        }
    }

    private val ACTIVITY_METRICS = setOf(
        Metric.STEPS, Metric.DISTANCE, Metric.ACTIVE_KCAL, Metric.HEART_RATE, Metric.RESTING_HR, Metric.SPO2,
    )

    private fun gadgetbridgeInstalled(): Boolean = runCatching {
        ctx.packageManager.getPackageInfo(GADGETBRIDGE_PACKAGE, 0) != null
    }.getOrDefault(false)

    /** Copies the SAF-picked file into the app cache so [SQLiteDatabase] can open it by path. */
    private fun materialize(): File? {
        val uri = dbUri ?: return null
        val out = File(ctx.cacheDir, "gadgetbridge-export.db")
        ctx.contentResolver.openInputStream(uri)?.use { input ->
            out.outputStream().use { output -> input.copyTo(output) }
        } ?: return null
        return out
    }

    private fun queryActivity(db: SQLiteDatabase, w: Window): List<GadgetbridgeMapper.ActivityRow> {
        val sql = """
            SELECT TIMESTAMP,
                   SUM(CASE WHEN STEPS > 0 THEN STEPS ELSE 0 END),
                   SUM(CASE WHEN CALORIES > 0 THEN CALORIES ELSE 0 END),
                   SUM(CASE WHEN DISTANCE > 0 THEN DISTANCE ELSE 0 END),
                   MAX(SPO),
                   MAX(HEART_RATE),
                   MAX(RESTING_HEART_RATE)
            FROM HUAWEI_ACTIVITY_SAMPLE
            WHERE TIMESTAMP >= ? AND TIMESTAMP < ?
              AND TIMESTAMP <= OTHER_TIMESTAMP
            GROUP BY TIMESTAMP
            ORDER BY TIMESTAMP
        """.trimIndent()
        val out = ArrayList<GadgetbridgeMapper.ActivityRow>()
        db.rawQuery(sql, arrayOf(w.since.epochSecond.toString(), w.until.epochSecond.toString())).use { c ->
            while (c.moveToNext()) {
                out += GadgetbridgeMapper.ActivityRow(
                    timestampSec = c.getLong(0),
                    steps = c.getInt(1),
                    calories = c.getInt(2),
                    distanceM = c.getInt(3),
                    spo = c.getInt(4),
                    heartRate = c.getInt(5),
                    restingHr = c.getInt(6),
                )
            }
        }
        return out
    }

    private fun querySleepStats(db: SQLiteDatabase, w: Window): List<GadgetbridgeMapper.SleepStatsRow> {
        val sql = """
            SELECT TIMESTAMP, WAKEUP_TIME
            FROM HUAWEI_SLEEP_STATS_SAMPLE
            WHERE WAKEUP_TIME >= ? AND TIMESTAMP <= ?
            ORDER BY TIMESTAMP
        """.trimIndent()
        val out = ArrayList<GadgetbridgeMapper.SleepStatsRow>()
        db.rawQuery(sql, arrayOf(w.since.toEpochMilli().toString(), w.until.toEpochMilli().toString())).use { c ->
            while (c.moveToNext()) out += GadgetbridgeMapper.SleepStatsRow(c.getLong(0), c.getLong(1))
        }
        return out
    }

    private fun querySleepStages(db: SQLiteDatabase, stats: List<GadgetbridgeMapper.SleepStatsRow>): List<GadgetbridgeMapper.SleepStageRow> {
        val from = stats.minOf { it.timestampMs } - 60_000L
        val to = stats.maxOf { it.wakeupTimeMs } + 60_000L
        val sql = "SELECT TIMESTAMP, STAGE FROM HUAWEI_SLEEP_STAGE_SAMPLE WHERE TIMESTAMP >= ? AND TIMESTAMP <= ? ORDER BY TIMESTAMP"
        val out = ArrayList<GadgetbridgeMapper.SleepStageRow>()
        db.rawQuery(sql, arrayOf(from.toString(), to.toString())).use { c ->
            while (c.moveToNext()) out += GadgetbridgeMapper.SleepStageRow(c.getLong(0), c.getInt(1))
        }
        return out
    }

    private fun queryWorkouts(db: SQLiteDatabase, w: Window): List<GadgetbridgeMapper.WorkoutRow> {
        val sql = """
            SELECT w.START_TIMESTAMP, w.END_TIMESTAMP, w.TYPE, w.DISTANCE, w.CALORIES,
                   (SELECT CAST(ROUND(AVG(d.HEART_RATE & 255)) AS INTEGER)
                    FROM HUAWEI_WORKOUT_DATA_SAMPLE d
                    WHERE d.WORKOUT_ID = w.WORKOUT_ID AND (d.HEART_RATE & 255) BETWEEN 20 AND 250) AS HR_AVG
            FROM HUAWEI_WORKOUT_SUMMARY_SAMPLE w
            WHERE w.END_TIMESTAMP >= ? AND w.START_TIMESTAMP <= ?
            ORDER BY w.START_TIMESTAMP
        """.trimIndent()
        val out = ArrayList<GadgetbridgeMapper.WorkoutRow>()
        db.rawQuery(sql, arrayOf(w.since.epochSecond.toString(), w.until.epochSecond.toString())).use { c ->
            // TYPE and HEART_RATE are GreenDAO bytes (signed); mask to unsigned so values > 127 map correctly.
            while (c.moveToNext()) out += GadgetbridgeMapper.WorkoutRow(
                c.getLong(0), c.getLong(1), c.getInt(2) and 0xFF, c.getInt(3), c.getInt(4),
                if (c.isNull(5)) null else c.getInt(5),
            )
        }
        return out
    }
}
