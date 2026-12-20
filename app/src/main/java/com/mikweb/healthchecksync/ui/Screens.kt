package com.mikweb.healthchecksync.ui

import android.content.Intent
import android.net.Uri
import android.provider.Settings
import android.text.format.DateUtils
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.health.connect.client.HealthConnectClient
import androidx.health.connect.client.PermissionController
import androidx.compose.material.icons.automirrored.filled.List
import androidx.activity.compose.rememberLauncherForActivityResult
import com.mikweb.healthchecksync.BuildConfig
import com.mikweb.healthchecksync.R
import com.mikweb.healthchecksync.core.*
import com.mikweb.healthchecksync.data.*

// ---------- text helpers ----------

@Composable
fun metricLabel(m: Metric): String = stringResource(when (m) {
    Metric.STEPS -> R.string.m_steps; Metric.DISTANCE -> R.string.m_distance; Metric.ACTIVE_KCAL -> R.string.m_kcal
    Metric.FLOORS -> R.string.m_floors; Metric.HEART_RATE -> R.string.m_hr; Metric.RESTING_HR -> R.string.m_rhr
    Metric.HRV -> R.string.m_hrv; Metric.SPO2 -> R.string.m_spo2; Metric.VO2MAX -> R.string.m_vo2
    Metric.WEIGHT -> R.string.m_weight; Metric.BODY_FAT -> R.string.m_fat; Metric.BLOOD_PRESSURE -> R.string.m_bp
    Metric.GLUCOSE -> R.string.m_glucose; Metric.SLEEP -> R.string.m_sleep; Metric.WORKOUTS -> R.string.m_workouts
})

@Composable
fun errorText(code: SyncErrorCode?): String = stringResource(when (code) {
    SyncErrorCode.NOT_PAIRED -> R.string.err_not_paired
    SyncErrorCode.HC_UNAVAILABLE -> R.string.err_hc_unavailable
    SyncErrorCode.NO_PERMISSION -> R.string.err_no_permission
    SyncErrorCode.NO_BACKGROUND_PERMISSION -> R.string.err_no_bg_permission
    SyncErrorCode.NETWORK -> R.string.err_network
    SyncErrorCode.TLS -> R.string.err_tls
    SyncErrorCode.UNAUTHORIZED -> R.string.err_unauthorized
    SyncErrorCode.DISABLED -> R.string.err_disabled
    SyncErrorCode.TOO_LARGE -> R.string.err_too_large
    SyncErrorCode.RATE_LIMITED -> R.string.err_rate_limited
    SyncErrorCode.SERVER -> R.string.err_server
    SyncErrorCode.BAD_PAYLOAD -> R.string.err_bad_payload
    SyncErrorCode.UNSUPPORTED_VERSION -> R.string.err_unsupported
    SyncErrorCode.UNSAFE_URL -> R.string.err_unsafe_url
    SyncErrorCode.NO_NETWORK_POLICY -> R.string.err_network
    else -> R.string.err_other
})

@Composable
fun reasonText(r: PairingResult.Reason): String = stringResource(when (r) {
    PairingResult.Reason.NOT_A_LINK -> R.string.pr_not_a_link
    PairingResult.Reason.MISSING_SERVER -> R.string.pr_missing_server
    PairingResult.Reason.MISSING_TOKEN -> R.string.pr_missing_token
    PairingResult.Reason.BAD_TOKEN -> R.string.pr_bad_token
    PairingResult.Reason.BAD_SERVER -> R.string.pr_bad_server
    PairingResult.Reason.INSECURE -> R.string.pr_insecure
})

private fun relative(ms: Long): CharSequence = DateUtils.getRelativeTimeSpanString(ms, System.currentTimeMillis(), DateUtils.MINUTE_IN_MILLIS, DateUtils.FORMAT_ABBREV_RELATIVE)

private fun clock(ctx: android.content.Context, ms: Long): String =
    DateUtils.formatDateTime(ctx, ms, DateUtils.FORMAT_SHOW_TIME or DateUtils.FORMAT_SHOW_DATE or DateUtils.FORMAT_ABBREV_MONTH)

// ---------- onboarding / privacy ----------

@Composable
fun PrivacyContent() {
    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Text(stringResource(R.string.privacy_title), style = MaterialTheme.typography.headlineSmall)
        Text(stringResource(R.string.privacy_body))
    }
}

@Composable
fun OnboardingScreen(onAccept: () -> Unit) {
    var showPrivacy by remember { mutableStateOf(false) }
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(24.dp).systemBarsPadding(), verticalArrangement = Arrangement.spacedBy(16.dp)) {
        Spacer(Modifier.height(16.dp))
        Box(Modifier.size(72.dp).clip(CircleShape).background(MaterialTheme.colorScheme.primaryContainer), contentAlignment = Alignment.Center) {
            Icon(Icons.Filled.Favorite, null, tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(36.dp))
        }
        Text(stringResource(R.string.onb_title), style = MaterialTheme.typography.headlineMedium)
        Text(stringResource(R.string.onb_lead), style = MaterialTheme.typography.bodyLarge)
        BulletCard(Icons.Filled.Lock, stringResource(R.string.onb_1))
        BulletCard(Icons.Filled.Refresh, stringResource(R.string.onb_2))
        BulletCard(Icons.Filled.Info, stringResource(R.string.onb_3))
        TextButton(onClick = { showPrivacy = !showPrivacy }) { Text(stringResource(R.string.set_privacy)) }
        if (showPrivacy) PrivacyContent()
        Button(onClick = onAccept, modifier = Modifier.fillMaxWidth().heightIn(min = 52.dp)) { Text(stringResource(R.string.btn_continue)) }
    }
}

@Composable
private fun BulletCard(icon: androidx.compose.ui.graphics.vector.ImageVector, text: String) {
    Card(colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant)) {
        Row(Modifier.padding(16.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(14.dp)) {
            Icon(icon, null, tint = MaterialTheme.colorScheme.primary)
            Text(text, style = MaterialTheme.typography.bodyMedium)
        }
    }
}

// ---------- pairing ----------

@Composable
fun PairScreen(vm: AppViewModel, initialLink: String?) {
    val ui by vm.pair.collectAsState()
    val st by vm.state.collectAsState()
    var link by remember { mutableStateOf(initialLink.orEmpty()) }
    var token by remember { mutableStateOf("") }
    var scanning by remember { mutableStateOf(false) }
    var unsafe by remember { mutableStateOf(st.unsafeLan) }
    val isLink = link.trim().startsWith("healthcheck://", ignoreCase = true)

    LaunchedEffect(initialLink) { if (!initialLink.isNullOrBlank()) { link = initialLink; vm.tryPair(initialLink, "", unsafe) } }

    if (scanning) {
        QrScanner(onResult = { scanning = false; link = it; vm.tryPair(it, "", unsafe) }, onClose = { scanning = false })
        return
    }
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(24.dp).systemBarsPadding(), verticalArrangement = Arrangement.spacedBy(14.dp)) {
        Text(stringResource(R.string.pair_title), style = MaterialTheme.typography.headlineMedium)
        Text(stringResource(R.string.pair_intro))
        Button(onClick = { scanning = true }, modifier = Modifier.fillMaxWidth().heightIn(min = 56.dp)) {
            Icon(Icons.Filled.Search, null); Spacer(Modifier.width(8.dp)); Text(stringResource(R.string.btn_scan))
        }
        Text(stringResource(R.string.pair_or), color = MaterialTheme.colorScheme.onSurfaceVariant)
        OutlinedTextField(
            value = link, onValueChange = { link = it; vm.resetPair() }, label = { Text(stringResource(R.string.pair_link_label)) },
            modifier = Modifier.fillMaxWidth(), keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri), maxLines = 3,
        )
        if (!isLink) {
            OutlinedTextField(
                value = token, onValueChange = { token = it; vm.resetPair() }, label = { Text(stringResource(R.string.pair_token_label)) },
                modifier = Modifier.fillMaxWidth(), singleLine = true, keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
            )
        }
        SwitchRow(stringResource(R.string.set_unsafe), stringResource(R.string.set_unsafe_note), unsafe) { unsafe = it }
        Button(onClick = { vm.tryPair(link, token, unsafe) }, enabled = ui !is PairUi.Testing, modifier = Modifier.fillMaxWidth().heightIn(min = 52.dp)) {
            if (ui is PairUi.Testing) { CircularProgressIndicator(Modifier.size(20.dp), strokeWidth = 2.dp); Spacer(Modifier.width(10.dp)); Text(stringResource(R.string.pair_testing)) }
            else Text(stringResource(R.string.btn_connect))
        }
        when (val u = ui) {
            is PairUi.Failed -> ResultBanner(false, u.reason?.let { reasonText(it) } ?: (errorText(u.code) + if (u.detail.isNotBlank()) " (${u.detail})" else ""))
            is PairUi.Success -> ResultBanner(true, if (u.user != null) stringResource(R.string.pair_ok_user, u.user) else stringResource(R.string.pair_ok))
            else -> {}
        }
    }
}

@Composable
fun ResultBanner(ok: Boolean, text: String) {
    val c = if (ok) MaterialTheme.colorScheme.primaryContainer else MaterialTheme.colorScheme.errorContainer
    val on = if (ok) MaterialTheme.colorScheme.onPrimaryContainer else MaterialTheme.colorScheme.onErrorContainer
    Card(colors = CardDefaults.cardColors(containerColor = c, contentColor = on)) {
        Row(Modifier.padding(14.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            Icon(if (ok) Icons.Filled.CheckCircle else Icons.Filled.Warning, null)
            Text(text)
        }
    }
}

// ---------- home ----------

@Composable
fun HomeScreen(vm: AppViewModel) {
    val ctx = LocalContext.current
    val st by vm.state.collectAsState()
    val run by vm.sync.collectAsState()
    val hc by vm.hc.collectAsState()
    val now = remember(st, run) { System.currentTimeMillis() }
    val last = st.log.firstOrNull()
    val failed = last != null && !last.ok
    val intervalMs = st.intervalHours * 3_600_000L

    val permLauncher = rememberLauncherForActivityResult(PermissionController.createRequestPermissionResultContract()) { vm.refreshHc() }

    val busy = run !is SyncStatus.Running && run !is SyncStatus.Queued
    val (progress, color, title, sub) = when {
        run is SyncStatus.Running -> {
            val r = run as SyncStatus.Running
            Quad(if (r.total == 0) 0.15f else r.done.toFloat() / r.total, MaterialTheme.colorScheme.primary, stringResource(R.string.status_syncing), stringResource(R.string.status_rows, r.rows))
        }
        run is SyncStatus.Queued -> Quad(0.15f, MaterialTheme.colorScheme.primary, stringResource(R.string.status_queued), "")
        failed -> Quad(0.25f, Brand.Red, stringResource(R.string.status_error), relative(last!!.ts).toString())
        st.lastSuccessMs == null -> Quad(0f, Brand.Grey, stringResource(R.string.status_never), "")
        else -> {
            val age = now - st.lastSuccessMs!!
            val frac = (1f - age.toFloat() / (intervalMs * 2f)).coerceIn(0.08f, 1f)
            val c = if (age > intervalMs * 2) Brand.Amber else MaterialTheme.colorScheme.primary
            Quad(frac, c, relative(st.lastSuccessMs!!).toString(), stringResource(R.string.status_rows, st.lastRows))
        }
    }
    val spinning = run is SyncStatus.Running || run is SyncStatus.Queued
    val desc = stringResource(R.string.ring_desc, "$title ${sub}".trim())
    val next = Scheduler.nextRunEstimate(st)

    LazyColumn(Modifier.fillMaxSize().systemBarsPadding(), contentPadding = PaddingValues(20.dp), verticalArrangement = Arrangement.spacedBy(14.dp), horizontalAlignment = Alignment.CenterHorizontally) {
        item { Text(stringResource(R.string.app_name), style = MaterialTheme.typography.titleLarge, color = MaterialTheme.colorScheme.primary) }
        item { StatusRing(progress, color, spinning, title, sub, desc) }
        item {
            val line = if (st.lastSuccessMs != null) stringResource(R.string.status_last, clock(ctx, st.lastSuccessMs!!)) else ""
            val nx = if (next != null) stringResource(R.string.status_next, clock(ctx, maxOf(next, now))) else stringResource(R.string.status_next_unknown)
            Text("$line\n$nx".trim(), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.fillMaxWidth(), textAlign = androidx.compose.ui.text.style.TextAlign.Center)
            Text(stringResource(R.string.status_total, st.totalRows), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        item {
            Button(onClick = { vm.syncNow() }, enabled = !spinning && hc.status == HcStatus.AVAILABLE, modifier = Modifier.fillMaxWidth().heightIn(min = 56.dp)) {
                Icon(Icons.Filled.Refresh, null); Spacer(Modifier.width(8.dp)); Text(stringResource(R.string.btn_sync_now))
            }
        }
        if (failed) item {
            ResultBanner(false, errorText(last!!.code) + if (last.detail.isNotBlank()) "\n(${last.detail})" else "")
        }
        item { HcGuidance(vm, hc, st, onGrant = { permLauncher.launch(hc.allRequested) }) }
        item { Text(stringResource(R.string.fresh_title), style = MaterialTheme.typography.titleMedium, modifier = Modifier.fillMaxWidth()) }
        items(Metric.entries.filter { st.enabled(it) }) { m -> FreshnessRow(m, st.freshness[m.key], now) }
        item { Spacer(Modifier.height(8.dp)) }
    }
}

private data class Quad(val a: Float, val b: Color, val c: String, val d: String)

@Composable
private fun FreshnessRow(m: Metric, ts: Long?, now: Long) {
    val age = ts?.let { now - it }
    val dot = when {
        age == null -> Brand.Grey
        age < 24 * 3_600_000L -> Brand.Teal
        age < 72 * 3_600_000L -> Brand.Amber
        else -> Brand.Red
    }
    val text = if (ts == null) stringResource(R.string.fresh_none) else relative(ts).toString()
    Row(Modifier.fillMaxWidth().heightIn(min = 40.dp), verticalAlignment = Alignment.CenterVertically) {
        Box(Modifier.size(10.dp).clip(CircleShape).background(dot))
        Spacer(Modifier.width(12.dp))
        Text(metricLabel(m), Modifier.weight(1f))
        Text(text, color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.bodyMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
}

@Composable
private fun HcGuidance(vm: AppViewModel, hc: HcState, st: PrefsState, onGrant: () -> Unit) {
    val ctx = LocalContext.current
    when (hc.status) {
        HcStatus.UNAVAILABLE -> InfoCard(Icons.Filled.Warning, stringResource(R.string.hc_unavailable_title), stringResource(R.string.hc_unavailable_body), null, null)
        HcStatus.UPDATE_REQUIRED -> {
            val android14 = android.os.Build.VERSION.SDK_INT >= 34
            InfoCard(Icons.Filled.Warning, stringResource(R.string.hc_update_title),
                stringResource(if (android14) R.string.hc_update_body_14 else R.string.hc_update_body_old),
                stringResource(if (android14) R.string.btn_open_hc_settings else R.string.btn_open_play)) {
                val i = if (android14) Intent(HealthConnectClient.ACTION_HEALTH_CONNECT_SETTINGS)
                else Intent(Intent.ACTION_VIEW, Uri.parse("market://details?id=com.google.android.apps.healthdata&url=healthconnect%3A%2F%2Fonboarding")).setPackage("com.android.vending")
                runCatching { ctx.startActivity(i) }
            }
        }
        HcStatus.AVAILABLE -> {
            val missing = hc.missing(Metric.entries.filter { st.enabled(it) })
            val missingNames = missing.map { ctx.getString(metricRes(it)) } +
                hc.missingExtras.mapNotNull { extraPermRes(it)?.let { r -> ctx.getString(r) } }
            if (missingNames.isNotEmpty()) {
                InfoCard(Icons.Filled.Lock, stringResource(R.string.perm_title), stringResource(R.string.perm_body) + "\n" + missingNames.joinToString(", "), stringResource(R.string.btn_grant), onGrant)
            } else if (hc.extras.contains(HcPermissions.BACKGROUND) && !hc.backgroundGranted) {
                InfoCard(Icons.Filled.Info, stringResource(R.string.perm_bg_title), stringResource(R.string.perm_bg_body), stringResource(R.string.btn_grant), onGrant)
            } else if (st.paired) {
                BatteryHint()
            }
        }
        HcStatus.UNKNOWN -> {}
    }
}

private fun extraPermRes(p: String): Int? = when (p) {
    androidx.health.connect.client.permission.HealthPermission.getReadPermission(androidx.health.connect.client.records.TotalCaloriesBurnedRecord::class) -> R.string.perm_type_total_kcal
    androidx.health.connect.client.permission.HealthPermission.getReadPermission(androidx.health.connect.client.records.SpeedRecord::class) -> R.string.perm_type_speed
    else -> null
}

private fun metricRes(m: Metric) = when (m) {
    Metric.STEPS -> R.string.m_steps; Metric.DISTANCE -> R.string.m_distance; Metric.ACTIVE_KCAL -> R.string.m_kcal
    Metric.FLOORS -> R.string.m_floors; Metric.HEART_RATE -> R.string.m_hr; Metric.RESTING_HR -> R.string.m_rhr
    Metric.HRV -> R.string.m_hrv; Metric.SPO2 -> R.string.m_spo2; Metric.VO2MAX -> R.string.m_vo2
    Metric.WEIGHT -> R.string.m_weight; Metric.BODY_FAT -> R.string.m_fat; Metric.BLOOD_PRESSURE -> R.string.m_bp
    Metric.GLUCOSE -> R.string.m_glucose; Metric.SLEEP -> R.string.m_sleep; Metric.WORKOUTS -> R.string.m_workouts
}

@Composable
private fun BatteryHint() {
    val ctx = LocalContext.current
    var hidden by rememberSaveable { mutableStateOf(false) }
    if (hidden) return
    InfoCard(Icons.Filled.Info, stringResource(R.string.batt_title), stringResource(R.string.batt_body), stringResource(R.string.btn_battery_settings)) {
        runCatching { ctx.startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:${ctx.packageName}"))) }
    }
}

@Composable
fun InfoCard(icon: androidx.compose.ui.graphics.vector.ImageVector, title: String, body: String, action: String?, onAction: (() -> Unit)?) {
    Card(colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.secondaryContainer, contentColor = MaterialTheme.colorScheme.onSecondaryContainer), modifier = Modifier.fillMaxWidth()) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                Icon(icon, null); Text(title, style = MaterialTheme.typography.titleMedium)
            }
            Text(body, style = MaterialTheme.typography.bodyMedium)
            if (action != null && onAction != null) FilledTonalButton(onClick = onAction) { Text(action) }
        }
    }
}

// ---------- log ----------

@Composable
fun LogScreen(vm: AppViewModel) {
    val st by vm.state.collectAsState()
    val ctx = LocalContext.current
    LazyColumn(Modifier.fillMaxSize().systemBarsPadding(), contentPadding = PaddingValues(20.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        item {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Text(stringResource(R.string.log_title), style = MaterialTheme.typography.headlineSmall, modifier = Modifier.weight(1f))
                if (st.log.isNotEmpty()) TextButton(onClick = { vm.clearLog() }) { Text(stringResource(R.string.btn_clear_log)) }
            }
        }
        if (st.log.isEmpty()) item { Text(stringResource(R.string.log_empty), color = MaterialTheme.colorScheme.onSurfaceVariant) }
        items(st.log) { e ->
            val container = if (e.ok) MaterialTheme.colorScheme.surfaceVariant else MaterialTheme.colorScheme.errorContainer
            Card(colors = CardDefaults.cardColors(containerColor = container)) {
                Row(Modifier.padding(14.dp), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    Icon(if (e.ok) Icons.Filled.CheckCircle else Icons.Filled.Warning, null, tint = if (e.ok) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.error)
                    Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                        Text(clock(ctx, e.ts) + " · " + stringResource(if (e.trigger == "manual") R.string.log_manual else R.string.log_periodic), style = MaterialTheme.typography.labelLarge)
                        if (e.ok) Text(stringResource(R.string.log_ok, e.rows, e.chunks, e.durationMs / 1000.0))
                        else {
                            Text(errorText(e.code))
                            if (e.detail.isNotBlank()) Text(e.detail, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                    }
                }
            }
        }
    }
}

// ---------- settings ----------

@Composable
fun SwitchRow(title: String, note: String?, checked: Boolean, enabled: Boolean = true, onChange: (Boolean) -> Unit) {
    Row(
        Modifier.fillMaxWidth().heightIn(min = 56.dp).toggleable(checked, enabled = enabled, role = Role.Switch, onValueChange = onChange).padding(vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            Text(title)
            if (note != null) Text(note, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        Spacer(Modifier.width(12.dp))
        Switch(checked, null, enabled = enabled)
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun ChipChoice(options: List<Int>, selected: Int, label: @Composable (Int) -> String, onSelect: (Int) -> Unit) {
    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        options.forEach { o -> FilterChip(selected = o == selected, onClick = { onSelect(o) }, label = { Text(label(o)) }) }
    }
}

@Composable
fun SettingsScreen(vm: AppViewModel) {
    val st by vm.state.collectAsState()
    val ctx = LocalContext.current
    var confirm by remember { mutableStateOf(false) }
    var privacy by remember { mutableStateOf(false) }
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).systemBarsPadding().padding(20.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Text(stringResource(R.string.tab_settings), style = MaterialTheme.typography.headlineSmall)
        Text(stringResource(R.string.set_server, st.server), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)

        SectionTitle(R.string.set_interval)
        ChipChoice(listOf(1, 3, 6, 12, 24), st.intervalHours, { stringResource(R.string.set_hours, it) }) { vm.setInterval(it) }
        SectionTitle(R.string.set_backfill)
        ChipChoice(listOf(7, 14, 30, 45), st.backfillDays, { stringResource(R.string.set_days, it) }) { vm.setBackfill(it) }
        Text(stringResource(R.string.set_backfill_note), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)

        HorizontalDivider()
        SwitchRow(stringResource(R.string.set_wifi), null, st.wifiOnly) { vm.setWifiOnly(it) }
        SwitchRow(stringResource(R.string.set_battery), null, st.batteryNotLow) { vm.setBatteryNotLow(it) }
        SwitchRow(stringResource(R.string.set_unsafe), stringResource(R.string.set_unsafe_note), st.unsafeLan) { vm.setUnsafeLan(it) }

        HorizontalDivider()
        SectionTitle(R.string.set_metrics)
        Metric.entries.forEach { m -> SwitchRow(metricLabel(m), null, st.enabled(m)) { vm.setMetric(m, it) } }

        HorizontalDivider()
        OutlinedButton(onClick = { runCatching { ctx.startActivity(Intent(HealthConnectClient.ACTION_HEALTH_CONNECT_SETTINGS)) } }, modifier = Modifier.fillMaxWidth()) {
            Text(stringResource(R.string.btn_open_hc_settings))
        }
        OutlinedButton(onClick = { privacy = !privacy }, modifier = Modifier.fillMaxWidth()) { Text(stringResource(R.string.set_privacy)) }
        if (privacy) PrivacyContent()
        OutlinedButton(
            onClick = { confirm = true }, modifier = Modifier.fillMaxWidth(),
            colors = ButtonDefaults.outlinedButtonColors(contentColor = MaterialTheme.colorScheme.error),
            border = BorderStroke(1.dp, MaterialTheme.colorScheme.error),
        ) { Text(stringResource(R.string.set_unpair)) }
        Text(stringResource(R.string.set_about, BuildConfig.VERSION_NAME), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
    if (confirm) AlertDialog(
        onDismissRequest = { confirm = false },
        title = { Text(stringResource(R.string.unpair_title)) }, text = { Text(stringResource(R.string.unpair_body)) },
        confirmButton = { TextButton(onClick = { confirm = false; vm.unpair() }) { Text(stringResource(R.string.btn_unpair)) } },
        dismissButton = { TextButton(onClick = { confirm = false }) { Text(stringResource(R.string.btn_cancel)) } },
    )
}

@Composable
private fun SectionTitle(res: Int) = Text(stringResource(res), style = MaterialTheme.typography.titleMedium, modifier = Modifier.padding(top = 6.dp))
