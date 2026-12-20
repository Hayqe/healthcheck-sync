package com.mikweb.healthchecksync.ui

import android.app.Application
import android.content.Context
import android.net.Uri
import androidx.health.connect.client.HealthConnectClient
import androidx.health.connect.client.HealthConnectFeatures
import androidx.health.connect.client.permission.HealthPermission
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

enum class HcStatus { UNKNOWN, AVAILABLE, UPDATE_REQUIRED, UNAVAILABLE }

data class HcState(
    val status: HcStatus = HcStatus.UNKNOWN,
    val granted: Set<String> = emptySet(),
    /** extra permissions this Health Connect version supports (background reading, history) */
    val extras: Set<String> = emptySet(),
) {
    fun missing(enabled: List<Metric>): List<Metric> = enabled.filter { !HcPermissions.granted(it, granted) }
    val missingExtras: List<String> get() = HcPermissions.extraRecords.map { HealthPermission.getReadPermission(it) }.filter { it !in granted }
    val backgroundGranted get() = HcPermissions.BACKGROUND in granted
    val allRequested: Set<String> get() = HcPermissions.all(extras)
}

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
    val hc = MutableStateFlow(HcState())
    val pair = MutableStateFlow<PairUi>(PairUi.Idle)
    val pendingLink = MutableStateFlow<String?>(null)

    private val ctx: Context get() = getApplication()

    fun refreshHc() {
        viewModelScope.launch {
            val st = HealthConnectClient.getSdkStatus(ctx)
            val status = when (st) {
                HealthConnectClient.SDK_AVAILABLE -> HcStatus.AVAILABLE
                HealthConnectClient.SDK_UNAVAILABLE_PROVIDER_UPDATE_REQUIRED -> HcStatus.UPDATE_REQUIRED
                else -> HcStatus.UNAVAILABLE
            }
            if (status != HcStatus.AVAILABLE) { hc.value = HcState(status); return@launch }
            val s = withContext(Dispatchers.IO) {
                runCatching {
                    val client = HealthConnectClient.getOrCreate(ctx)
                    HcState(HcStatus.AVAILABLE, client.permissionController.getGrantedPermissions(), supportedExtras(client))
                }.getOrDefault(HcState(HcStatus.AVAILABLE))
            }
            hc.value = s
        }
    }

    private fun supportedExtras(client: HealthConnectClient): Set<String> {
        val out = HashSet<String>()
        val f = client.features
        if (f.getFeatureStatus(HealthConnectFeatures.FEATURE_READ_HEALTH_DATA_IN_BACKGROUND) == HealthConnectFeatures.FEATURE_STATUS_AVAILABLE) out += HcPermissions.BACKGROUND
        if (f.getFeatureStatus(HealthConnectFeatures.FEATURE_READ_HEALTH_DATA_HISTORY) == HealthConnectFeatures.FEATURE_STATUS_AVAILABLE) out += HcPermissions.HISTORY
        return out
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
