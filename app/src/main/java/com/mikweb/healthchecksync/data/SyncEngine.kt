package com.mikweb.healthchecksync.data

import android.content.Context
import android.os.Build
import androidx.health.connect.client.HealthConnectClient
import com.mikweb.healthchecksync.BuildConfig
import com.mikweb.healthchecksync.core.*
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.time.Instant
import java.time.ZoneId

sealed class SyncStatus {
    data object Idle : SyncStatus()
    data object Queued : SyncStatus()
    data class Running(val done: Int, val total: Int, val rows: Int) : SyncStatus()
}

data class SyncResult(val ok: Boolean, val rows: Int, val chunks: Int, val code: SyncErrorCode?, val detail: String)

object SyncEngine {
    private val lock = kotlinx.coroutines.sync.Mutex() // one sync at a time (manual + periodic could overlap)
    private val _status = MutableStateFlow<SyncStatus>(SyncStatus.Idle)
    val status: StateFlow<SyncStatus> = _status
    fun markQueued() { if (_status.value is SyncStatus.Idle) _status.value = SyncStatus.Queued }

    fun deviceInfo() = DeviceInfo(
        label = Build.MODEL ?: "Android",
        model = "${Build.MANUFACTURER} ${Build.MODEL}".trim(),
        os = "Android ${Build.VERSION.RELEASE}",
        app = BuildConfig.VERSION_NAME.removeSuffix("-debug"),
    )

    /** Runs one full sync. Never throws; the cursor advances only for windows the server accepted. */
    suspend fun run(ctx: Context, trigger: String): SyncResult = lock.withLock { runLocked(ctx, trigger) }

    private suspend fun runLocked(ctx: Context, trigger: String): SyncResult = withContext(Dispatchers.IO) {
        val prefs = Prefs.get(ctx)
        val t0 = System.currentTimeMillis()
        var rows = 0
        var chunks = 0
        val result = try {
            sync(ctx, prefs, trigger) { r, c -> rows = r; chunks = c }
        } catch (e: CancellationException) {
            _status.value = SyncStatus.Idle
            throw e
        } catch (e: SyncException) {
            SyncResult(false, rows, chunks, e.code, e.detail)
        } catch (e: SecurityException) {
            val bg = runCatching { HcReader(ctx, HealthConnectClient.getOrCreate(ctx)).grantedPermissions() }.getOrDefault(emptySet())
            val code = if (HcPermissions.BACKGROUND !in bg && trigger == "periodic") SyncErrorCode.NO_BACKGROUND_PERMISSION else SyncErrorCode.NO_PERMISSION
            SyncResult(false, rows, chunks, code, e.message.orEmpty())
        } catch (e: Exception) {
            SyncResult(false, rows, chunks, SyncErrorCode.OTHER, "${e.javaClass.simpleName}: ${e.message}")
        }
        _status.value = SyncStatus.Idle
        prefs.addLog(LogEntry(System.currentTimeMillis(), result.ok, result.rows, result.chunks, System.currentTimeMillis() - t0, result.code, result.detail, trigger))
        result
    }

    private suspend fun sync(ctx: Context, prefs: Prefs, trigger: String, progress: (Int, Int) -> Unit): SyncResult {
        val st = prefs.state.value
        if (!st.paired) throw SyncException(SyncErrorCode.NOT_PAIRED)
        if (HealthConnectClient.getSdkStatus(ctx) != HealthConnectClient.SDK_AVAILABLE) throw SyncException(SyncErrorCode.HC_UNAVAILABLE)
        val reader = HcReader(ctx, HealthConnectClient.getOrCreate(ctx))
        val granted = reader.grantedPermissions()
        val metrics = Metric.entries.filter { st.enabled(it) && HcPermissions.granted(it, granted) }.toSet()
        if (metrics.isEmpty()) throw SyncException(SyncErrorCode.NO_PERMISSION)

        val api = ApiClient(prefs.server, prefs.token, st.unsafeLan, prefs.useIndexPhp)
        val zone = ZoneId.systemDefault()
        val now = Instant.now()
        val windows = SyncPlanner.plan(now, st.cursorUntil?.let { Instant.ofEpochMilli(it) }, st.backfillDays, zone)
        val device = deviceInfo()
        var rows = 0
        var chunks = 0
        _status.value = SyncStatus.Running(0, windows.size, 0)

        for ((i, w) in windows.withIndex()) {
            val data = reader.read(w, metrics)
            var windowRows = 0
            for (part in Chunker.split(data)) {
                windowRows += sendWithRetry(api, device, w, part)
                chunks++
            }
            rows += windowRows
            progress(rows, chunks)
            prefs.mergeFreshness(data.newestByMetric()) // only after the server accepted all parts of this window
            prefs.setCursor(w.until.toEpochMilli())
            _status.value = SyncStatus.Running(i + 1, windows.size, rows)
        }
        if (windows.isEmpty()) prefs.setCursor(now.toEpochMilli())
        if (api.indexPhp) prefs.setUseIndexPhp(true)
        return SyncResult(true, rows, chunks, null, "")
    }

    /** Sends one part; returns its row count. 413: halves the part. Transient errors: 3 tries with backoff. */
    private suspend fun sendWithRetry(api: ApiClient, device: DeviceInfo, w: Window, part: SyncData, depth: Int = 0): Int {
        if (part.rowCount == 0) return 0
        val body = PayloadBuilder.build(device, w.since, w.until, part)
        var attempt = 0
        while (true) {
            try {
                api.post(body)
                return part.rowCount
            } catch (e: SyncException) {
                if (e.code == SyncErrorCode.TOO_LARGE && depth < 6) {
                    val halves = Chunker.halve(part)
                    if (halves.size > 1) return halves.sumOf { sendWithRetry(api, device, w, it, depth + 1) }
                }
                // 429 is not retried here: the next run (WorkManager back-off) continues from the cursor
                val retryable = e.code == SyncErrorCode.NETWORK || e.code == SyncErrorCode.SERVER
                if (!retryable || ++attempt >= 3) throw e
                delay(2000L shl (attempt - 1))
            }
        }
    }
}
