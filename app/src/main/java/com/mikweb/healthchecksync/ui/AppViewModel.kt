package com.mikweb.healthchecksync.ui

import android.app.Application
import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.mikweb.healthchecksync.BuildConfig
import com.mikweb.healthchecksync.core.*
import com.mikweb.healthchecksync.data.*
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** null = not checked yet */
typealias SourceUi = SourceAvailability?

sealed class PairUi {
    data object Idle : PairUi()
    data object Testing : PairUi()
    data class Failed(val reason: PairingResult.Reason? = null, val code: SyncErrorCode? = null, val detail: String = "") : PairUi()
    data class Success(val user: String?) : PairUi()
}

class AppViewModel(app: Application) : AndroidViewModel(app) {
    val prefs = Prefs.get(app)
    val state: StateFlow<PrefsState> = prefs.state
    val sync: StateFlow<SyncStatus> = SyncEngine.status
    val source = MutableStateFlow<SourceUi>(null)
    val pair = MutableStateFlow<PairUi>(PairUi.Idle)
    val pendingLink = MutableStateFlow<String?>(null)

    private val ctx: Context get() = getApplication()

    fun refreshSource() {
        viewModelScope.launch {
            val uri = state.value.gadgetbridgeDbUri.takeIf { it.isNotEmpty() }?.let(Uri::parse)
            val a = withContext(Dispatchers.IO) { GadgetbridgeReader(ctx, uri).availability() }
            source.value = a
        }
    }

    /** Called when the user picks the exported `Gadgetbridge` file: keep read access and store the uri. */
    fun pickGadgetbridgeDb(uri: Uri) {
        runCatching { ctx.contentResolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION) }
        prefs.update { putString("gbDbUri", uri.toString()) }
        refreshSource()
    }

    fun syncNow() = Scheduler.syncNow(ctx)

    fun acceptPrivacy() = prefs.update { putBoolean("privacy", true) }

    fun consumePendingLink(): String? = pendingLink.value.also { pendingLink.value = null }

    fun resetPair() { pair.value = PairUi.Idle }

    /** Validates the input, calls the server's ping and stores the pairing only if it answers 200. */
    fun tryPair(linkOrServer: String, token: String, unsafeLan: Boolean) {
        val parsed = PairingParser.parseAny(linkOrServer, token, unsafeLan, BuildConfig.DEBUG)
        if (parsed is PairingResult.Invalid) { pair.value = PairUi.Failed(reason = parsed.reason); return }
        val p = (parsed as PairingResult.Ok).pairing
        pair.value = PairUi.Testing
        viewModelScope.launch {
            val ui = withContext(Dispatchers.IO) {
                try {
                    val api = ApiClient(p.server, p.token, unsafeLan)
                    val r = api.ping()
                    if (r.ok) {
                        prefs.pair(p.server, p.token, api.indexPhp)
                        prefs.update { putBoolean("unsafeLan", unsafeLan) }
                        PairUi.Success(r.body?.optString("user_label")?.takeIf { it.isNotEmpty() })
                    } else {
                        PairUi.Failed(code = HttpErrors.fromResponse(r.status, r.body?.optString("error")), detail = "HTTP ${r.status}")
                    }
                } catch (e: SyncException) {
                    PairUi.Failed(code = e.code, detail = e.detail)
                }
            }
            pair.value = ui
            if (ui is PairUi.Success) { Scheduler.schedule(ctx, prefs.state.value); syncNow() }
        }
    }

    fun unpair() { prefs.unpair(); Scheduler.schedule(ctx, prefs.state.value); pair.value = PairUi.Idle }

    fun setInterval(h: Int) { prefs.update { putInt("interval", h) }; Scheduler.schedule(ctx, state.value) }
    fun setBackfill(d: Int) = prefs.update { putInt("backfill", d) }
    fun setWifiOnly(v: Boolean) { prefs.update { putBoolean("wifiOnly", v) }; Scheduler.schedule(ctx, state.value) }
    fun setBatteryNotLow(v: Boolean) { prefs.update { putBoolean("batteryNotLow", v) }; Scheduler.schedule(ctx, state.value) }
    fun setUnsafeLan(v: Boolean) = prefs.update { putBoolean("unsafeLan", v) }
    fun setMetric(m: Metric, on: Boolean) {
        val set = state.value.disabledMetrics.toMutableSet()
        if (on) set.remove(m.key) else set.add(m.key)
        prefs.update { putStringSet("disabled", set) }
    }
    fun clearLog() = prefs.clearLog()

    fun handleLink(uri: Uri?) { if (uri != null && uri.scheme == "healthcheck") pendingLink.value = uri.toString() }
}
