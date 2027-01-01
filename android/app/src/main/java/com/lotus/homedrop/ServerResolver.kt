package com.lotus.homedrop

import android.content.Context
import java.net.InetAddress
import java.net.Inet6Address
import java.net.URL

/**
 * Chooses which address to talk to: the server's address on the local network when it can be
 * reached (fast, no internet needed), otherwise the public address.
 *
 * Only the phone and the server have to be able to reach each other: files travel phone -> server
 * -> computer, so the phone and the computer do not need to see each other (VLANs / client
 * isolation do not matter, as long as both can open the server's local address).
 */
object ServerResolver {
    class Resolved(val baseUrl: String, val isLan: Boolean)
    internal data class Verified(val address: String, val read: R5.ConnectionRead)
    internal fun isLocalAddress(address: InetAddress?): Boolean =
        address != null && (address.isLoopbackAddress || address.isSiteLocalAddress ||
            address.isLinkLocalAddress || (address is Inet6Address &&
                (address.address[0].toInt() and 0xfe) == 0xfc))
    internal fun connectionLabel(address: String?, local: Boolean) =
        if (address == null) "未连接" else if (local) "内网" else "外网"
    internal fun lanWarning(wan: String, lan: String): String? =
        if (lan.isNotBlank() && isAllowed(lan) && !routeAllowed(wan, lan))
            "HTTP 内网地址仅保存为参考，不会传输设备凭证。请配置可信 HTTPS 内网地址；否则使用外网 HTTPS。"
        else null

    private const val CACHE_MS = 20_000L
    private const val PROBE_TIMEOUT_MS = 1_200

    internal fun routeAllowed(wan: String, lan: String): Boolean =
        lan.startsWith("https://") && isAllowed(lan)

    @Volatile private var cached: Resolved? = null
    @Volatile private var cachedAt = 0L
    @Volatile private var cachedKey = ""

    /** Private ranges, link-local, loopback and plain host names / .local names. */
    fun isPrivateHost(host: String): Boolean {
        val h = host.lowercase()
        if (
            h == "localhost" ||
                h.endsWith(".local") ||
                h.endsWith(".lan") ||
                h.endsWith(".home.arpa")
        )
            return true
        if (!h.contains('.') && !h.contains(':')) return true
        val p = h.split('.')
        if (p.size == 4 && p.all { it.toIntOrNull() in 0..255 }) {
            val a = p[0].toInt()
            val b = p[1].toInt()
            return a == 10 ||
                a == 127 ||
                (a == 192 && b == 168) ||
                (a == 172 && b in 16..31) ||
                (a == 169 && b == 254)
        }
        return false
    }

    /** https anywhere; plain http only for local-network hosts. */
    fun isAllowed(url: String): Boolean {
        val u =
            try {
                URL(url.trim())
            } catch (e: Exception) {
                return false
            }
        if (
            u.userInfo != null ||
                u.host.isBlank() ||
                u.query != null ||
                u.ref != null ||
                url.contains('\\')
        )
            return false
        return when (u.protocol) {
            "https" -> true
            "http" -> isPrivateHost(u.host)
            else -> false
        }
    }

    fun invalidate() {
        cached = null
        cachedAt = 0L
    }

    private fun health(base: String, timeoutMs: Int): R5.ConnectionRead? =
        runCatching { R5.connectionRead(base, "/api/v1/health", null, timeoutMs.toLong()) }
            .getOrNull()?.takeIf { it.code in 200..299 && it.json.optString("instanceId").isNotBlank() }

    private fun manualOrLearned(prefs: android.content.SharedPreferences, wan: String): String {
        val manual = prefs.getString(Keys.LAN_URL, "").orEmpty().trim().trimEnd('/')
        val advertised = prefs.getString(Keys.LAN_ADVERTISED, "").orEmpty().trim().trimEnd('/')
        return if (routeAllowed(wan, manual)) manual else advertised.takeIf { routeAllowed(wan, it) }.orEmpty()
    }

    private fun cacheKey(prefs: android.content.SharedPreferences, wan: String): String =
        "$wan|${prefs.getString(Keys.LAN_URL, "")}|${manualOrLearned(prefs, wan)}|${prefs.getString(Keys.SERVER_INSTANCE, "")}"

    /** Only idempotent identity/health reads may retry immediately at the canonical address.
     * On failure hold the canonical route briefly so ensuing transfers don't immediately retry a broken LAN.
     */
    internal fun verify(context: Context, token: String?): Verified {
        val prefs = securePrefs(context)
        val wan = prefs.getString(Keys.SERVER_URL, DEFAULT_SERVER).orEmpty().trimEnd('/')
        val selected = resolve(context)
        check(selected.baseUrl == wan || routeAllowed(wan, selected.baseUrl))
        val path = if (token.isNullOrBlank()) "/api/v1/health" else "/api/v1/devices/me"
        fun read(base: String) = Verified(base, R5.connectionRead(base, path, token?.takeIf { it.isNotBlank() }, 8_000))
        fun fallback(): Verified {
            check(prefs.getString(Keys.SERVER_URL, DEFAULT_SERVER).orEmpty().trimEnd('/') == wan)
            cached = Resolved(wan, false)
            cachedKey = cacheKey(prefs, wan)
            cachedAt = android.os.SystemClock.elapsedRealtime()
            return read(wan)
        }
        check(prefs.getString(Keys.SERVER_URL, DEFAULT_SERVER).orEmpty().trimEnd('/') == wan)
        val result = try { read(selected.baseUrl) } catch (e: Exception) {
            if (selected.baseUrl == wan) { invalidate(); throw e }
            return fallback()
        }
        return if (selected.baseUrl != wan && result.read.code >= 500) fallback() else result
    }

    /**
     * Learns the server's identity (and, the first time, its advertised local address) from the
     * public address. Call it from a background thread whenever the public address works.
     */
    fun learn(context: Context, wanBase: String) {
        val prefs = securePrefs(context)
        val needInstance = (prefs.getString(Keys.SERVER_INSTANCE, "") ?: "").isBlank()
        val needLan = manualOrLearned(prefs, wanBase).isBlank()
        if (!needInstance && !needLan) return
        val h = health(wanBase, 4_000)?.json ?: return
        if (prefs.getString(Keys.SERVER_URL, DEFAULT_SERVER).orEmpty().trimEnd('/') != wanBase.trimEnd('/')) return
        val known = prefs.getString(Keys.SERVER_INSTANCE, "").orEmpty()
        val observed = h.optString("instanceId")
        if (observed.isBlank() || (known.isNotBlank() && known != observed)) return
        val edit = prefs.edit()
        if (needInstance) edit.putString(Keys.SERVER_INSTANCE, h.optString("instanceId"))
        if (needLan) {
            val lan = h.optString("lanUrl")
            if (routeAllowed(wanBase, lan))
                edit.putString(Keys.LAN_ADVERTISED, lan)
        }
        edit.apply()
    }

    /** Blocking: call from a background thread. */
    fun resolve(context: Context): Resolved {
        val prefs = securePrefs(context)
        val wan =
            (prefs.getString(Keys.SERVER_URL, DEFAULT_SERVER) ?: DEFAULT_SERVER).trim().trimEnd('/')
        require(wan.startsWith("https://") && isAllowed(wan)) { "设备连接必须使用 HTTPS，请检查服务器设置" }
        var lan = manualOrLearned(prefs, wan)
        var instance = prefs.getString(Keys.SERVER_INSTANCE, "") ?: ""
        var key = cacheKey(prefs, wan)
        val now = android.os.SystemClock.elapsedRealtime()
        val c = cached
        if (c != null && key == cachedKey && now - cachedAt < CACHE_MS) return c

        if (instance.isBlank() || lan.isBlank()) {
            learn(context, wan)
            if (prefs.getString(Keys.SERVER_URL, DEFAULT_SERVER).orEmpty().trimEnd('/') != wan)
                return Resolved(wan, false)
            lan = manualOrLearned(prefs, wan)
            instance = prefs.getString(Keys.SERVER_INSTANCE, "").orEmpty()
            key = cacheKey(prefs, wan)
        }
        var result = Resolved(wan, false)
        if (routeAllowed(wan, lan) && instance.isNotBlank()) {
            val h = health(lan, PROBE_TIMEOUT_MS)
            if (h?.isLan == true && h.json.optString("instanceId") == instance) result = Resolved(lan, true)
        }
        cached = result
        cachedAt = now
        cachedKey = key
        return result
    }
}
