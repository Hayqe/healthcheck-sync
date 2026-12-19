package com.mikweb.healthchecksync.data

import android.content.Context
import android.content.SharedPreferences
import androidx.security.crypto.EncryptedSharedPreferences
import androidx.security.crypto.MasterKey
import com.mikweb.healthchecksync.core.Metric
import com.mikweb.healthchecksync.core.SyncErrorCode
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import org.json.JSONArray
import org.json.JSONObject

data class LogEntry(
    val ts: Long, val ok: Boolean, val rows: Int, val chunks: Int, val durationMs: Long,
    val code: SyncErrorCode?, val detail: String, val trigger: String,
)

data class PrefsState(
    val server: String = "",
    val paired: Boolean = false,
    val intervalHours: Int = 6,
    val backfillDays: Int = 30,
    val wifiOnly: Boolean = false,
    val batteryNotLow: Boolean = true,
    val unsafeLan: Boolean = false,
    val gadgetbridgeDbUri: String = "",
    val disabledMetrics: Set<String> = emptySet(),
    val cursorUntil: Long? = null,
    val lastSuccessMs: Long? = null,
    val lastRows: Int = 0,
    val totalRows: Long = 0,
    val log: List<LogEntry> = emptyList(),
    val freshness: Map<String, Long> = emptyMap(),
    val privacyAccepted: Boolean = false,
) {
    fun enabled(m: Metric) = m.key !in disabledMetrics
}

/** Settings in normal SharedPreferences, server token in EncryptedSharedPreferences. No other storage. */
class Prefs private constructor(private val ctx: Context) {
    private val sp: SharedPreferences = ctx.getSharedPreferences("settings", Context.MODE_PRIVATE)
    private val secure: SharedPreferences = openSecure()
    private val _state = MutableStateFlow(read())
    val state: StateFlow<PrefsState> = _state

    private fun openSecure(): SharedPreferences {
        fun open(): SharedPreferences {
            val key = MasterKey.Builder(ctx).setKeyScheme(MasterKey.KeyScheme.AES256_GCM).build()
            return EncryptedSharedPreferences.create(
                ctx, "secure", key,
                EncryptedSharedPreferences.PrefKeyEncryptionScheme.AES256_SIV,
                EncryptedSharedPreferences.PrefValueEncryptionScheme.AES256_GCM,
            )
        }
        return try { open() } catch (e: Exception) {
            // keystore keys lost (restore, OS bug): start clean, the user pairs again
            ctx.deleteSharedPreferences("secure")
            open()
        }
    }

    val token: String get() = secure.getString("token", "") ?: ""
    val server: String get() = secure.getString("server", "") ?: ""
    val useIndexPhp: Boolean get() = secure.getBoolean("useIndexPhp", false)

    fun pair(server: String, token: String, useIndexPhp: Boolean = false) {
        secure.edit().putString("server", server).putString("token", token).putBoolean("useIndexPhp", useIndexPhp).apply()
        sp.edit().remove("cursor").apply() // a new server gets a fresh backfill
        refresh()
    }

    fun setUseIndexPhp(v: Boolean) {
        secure.edit().putBoolean("useIndexPhp", v).apply()
        refresh()
    }

    fun unpair() {
        secure.edit().clear().apply()
        sp.edit().remove("cursor").remove("freshness").remove("lastSuccess").remove("lastRows").apply()
        refresh()
    }

    fun update(block: SharedPreferences.Editor.() -> Unit) { sp.edit().apply(block).apply(); refresh() }

    fun setCursor(until: Long) = update { putLong("cursor", until) }

    fun mergeFreshness(newest: Map<Metric, Long>) {
        if (newest.isEmpty()) return
        val cur = JSONObject(sp.getString("freshness", "{}") ?: "{}")
        for ((m, t) in newest) if (t > cur.optLong(m.key, 0L)) cur.put(m.key, t)
        sp.edit().putString("freshness", cur.toString()).apply()
        refresh()
    }

    fun addLog(e: LogEntry) {
        val arr = JSONArray()
        arr.put(toJson(e))
        val old = JSONArray(sp.getString("log", "[]") ?: "[]")
        for (i in 0 until minOf(old.length(), 49)) arr.put(old.get(i))
        val ed = sp.edit().putString("log", arr.toString())
        if (e.ok) {
            ed.putLong("lastSuccess", e.ts).putInt("lastRows", e.rows)
                .putLong("totalRows", sp.getLong("totalRows", 0L) + e.rows)
        }
        ed.apply()
        refresh()
    }

    fun clearLog() = update { putString("log", "[]") }

    fun refresh() { _state.value = read() }

    private fun read(): PrefsState {
        val log = ArrayList<LogEntry>()
        runCatching {
            val a = JSONArray(sp.getString("log", "[]") ?: "[]")
            for (i in 0 until a.length()) log.add(fromJson(a.getJSONObject(i)))
        }
        val fresh = HashMap<String, Long>()
        runCatching {
            val o = JSONObject(sp.getString("freshness", "{}") ?: "{}")
            o.keys().forEach { fresh[it] = o.getLong(it) }
        }
        val srv = server
        return PrefsState(
            server = srv,
            paired = srv.isNotEmpty() && token.isNotEmpty(),
            intervalHours = sp.getInt("interval", 6),
            backfillDays = sp.getInt("backfill", 30),
            wifiOnly = sp.getBoolean("wifiOnly", false),
            batteryNotLow = sp.getBoolean("batteryNotLow", true),
            unsafeLan = sp.getBoolean("unsafeLan", false),
            gadgetbridgeDbUri = sp.getString("gbDbUri", "") ?: "",
            disabledMetrics = sp.getStringSet("disabled", emptySet()) ?: emptySet(),
            cursorUntil = if (sp.contains("cursor")) sp.getLong("cursor", 0L) else null,
            lastSuccessMs = if (sp.contains("lastSuccess")) sp.getLong("lastSuccess", 0L) else null,
            lastRows = sp.getInt("lastRows", 0),
            totalRows = sp.getLong("totalRows", 0L),
            log = log, freshness = fresh,
            privacyAccepted = sp.getBoolean("privacy", false),
        )
    }

    private fun toJson(e: LogEntry) = JSONObject().put("ts", e.ts).put("ok", e.ok).put("rows", e.rows).put("chunks", e.chunks)
        .put("ms", e.durationMs).put("code", e.code?.name ?: "").put("detail", e.detail.take(300)).put("trigger", e.trigger)

    private fun fromJson(o: JSONObject) = LogEntry(
        o.getLong("ts"), o.getBoolean("ok"), o.optInt("rows"), o.optInt("chunks"), o.optLong("ms"),
        o.optString("code").takeIf { it.isNotEmpty() }?.let { c -> SyncErrorCode.entries.firstOrNull { it.name == c } },
        o.optString("detail"), o.optString("trigger"),
    )

    companion object {
        @Volatile private var inst: Prefs? = null
        fun get(ctx: Context): Prefs = inst ?: synchronized(this) { inst ?: Prefs(ctx.applicationContext).also { inst = it } }
    }
}
