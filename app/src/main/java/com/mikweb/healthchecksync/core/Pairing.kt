package com.mikweb.healthchecksync.core

import java.net.URI
import java.net.URLDecoder

/** Result of parsing a pairing link or a manual entry. */
data class Pairing(val server: String, val token: String)

sealed class PairingResult {
    data class Ok(val pairing: Pairing) : PairingResult()
    data class Invalid(val reason: Reason) : PairingResult()
    enum class Reason { NOT_A_LINK, MISSING_SERVER, MISSING_TOKEN, BAD_TOKEN, BAD_SERVER, INSECURE }
}

/**
 * Server URL rules: HTTPS only. Plain http is accepted only for local test hosts
 * (localhost / 10.0.2.2 in debug builds) or, when the user switched on "unsafe LAN", for private network addresses.
 */
object UrlPolicy {
    private val privateV4 = Regex("""^(10\.\d+\.\d+\.\d+|192\.168\.\d+\.\d+|172\.(1[6-9]|2\d|3[01])\.\d+\.\d+|127\.\d+\.\d+\.\d+)$""")

    fun isPrivateHost(host: String): Boolean {
        val h = host.lowercase().trim('[', ']')
        return h == "localhost" || h.endsWith(".local") || h.endsWith(".lan") || h == "::1" ||
            privateV4.matches(h) || h.startsWith("fd") && h.contains(':') || h.startsWith("fe80:")
    }

    /** Returns the normalised server URL (no trailing slash) or null when the policy rejects it. */
    fun normalize(input: String, unsafeLan: Boolean, debugBuild: Boolean): Pair<String?, PairingResult.Reason?> {
        var s = input.trim().trimEnd('/')
        if (s.isEmpty()) return null to PairingResult.Reason.MISSING_SERVER
        if (!s.contains("://")) s = "https://$s"
        val uri = try { URI(s) } catch (e: Exception) { return null to PairingResult.Reason.BAD_SERVER }
        val host = uri.host ?: return null to PairingResult.Reason.BAD_SERVER
        when (uri.scheme?.lowercase()) {
            "https" -> {}
            "http" -> {
                val ok = (debugBuild && (host == "localhost" || host == "10.0.2.2")) || (unsafeLan && isPrivateHost(host))
                if (!ok) return null to PairingResult.Reason.INSECURE
            }
            else -> return null to PairingResult.Reason.BAD_SERVER
        }
        if (uri.rawQuery != null || uri.rawFragment != null || uri.userInfo != null) return null to PairingResult.Reason.BAD_SERVER
        return s.trimEnd('/') to null
    }

    /** Inserts `/index.php` in front of the app path for servers without pretty URLs; no-op when it is already there. */
    fun withIndexPhp(url: String): String {
        val marker = "/apps/healthcheck/"
        val i = url.indexOf(marker)
        if (i < 0) return url
        val before = url.substring(0, i)
        return if (before.endsWith("/index.php")) url else before + "/index.php" + url.substring(i)
    }
}

object PairingParser {
    private val tokenRe = Regex("""^hc_[A-Za-z0-9]{16,128}$""")

    fun validToken(t: String) = tokenRe.matches(t)

    /** Parses `healthcheck://pair?server=<url>&token=<hc_...>&v=1` (also with surrounding spaces / line breaks). */
    fun parseLink(raw: String, unsafeLan: Boolean = false, debugBuild: Boolean = false): PairingResult {
        val link = raw.trim()
        if (!link.startsWith("healthcheck://pair", ignoreCase = true)) return PairingResult.Invalid(PairingResult.Reason.NOT_A_LINK)
        val q = link.substringAfter('?', "")
        val params = HashMap<String, String>()
        for (part in q.split('&')) {
            if (part.isEmpty()) continue
            val k = part.substringBefore('=')
            val v = part.substringAfter('=', "")
            params[k] = try { URLDecoder.decode(v, "UTF-8") } catch (e: Exception) { v }
        }
        return build(params["server"].orEmpty(), params["token"].orEmpty(), unsafeLan, debugBuild)
    }

    /** Manual entry: server and token typed or pasted. */
    fun build(server: String, token: String, unsafeLan: Boolean, debugBuild: Boolean): PairingResult {
        val t = token.trim()
        if (server.isBlank()) return PairingResult.Invalid(PairingResult.Reason.MISSING_SERVER)
        if (t.isEmpty()) return PairingResult.Invalid(PairingResult.Reason.MISSING_TOKEN)
        if (!validToken(t)) return PairingResult.Invalid(PairingResult.Reason.BAD_TOKEN)
        val (url, err) = UrlPolicy.normalize(server, unsafeLan, debugBuild)
        if (url == null) return PairingResult.Invalid(err ?: PairingResult.Reason.BAD_SERVER)
        return PairingResult.Ok(Pairing(url, t))
    }

    /** Accepts either a full pairing link or just a server URL plus a separate token. */
    fun parseAny(text: String, tokenField: String, unsafeLan: Boolean, debugBuild: Boolean): PairingResult =
        if (text.trim().startsWith("healthcheck://", ignoreCase = true)) parseLink(text, unsafeLan, debugBuild)
        else build(text, tokenField, unsafeLan, debugBuild)
}
