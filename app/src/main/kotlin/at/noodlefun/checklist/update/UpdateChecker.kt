package at.noodlefun.checklist.update

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL

/**
 * Fragt die neueste GitHub-Release des Repos ab (Tag "v<Nummer>", Nummer = versionCode),
 * genau wie die App xiaozhangben. Das Repo muss oeffentlich sein.
 */
object UpdateChecker {

    suspend fun fetch(repo: String): UpdateInfo = withContext(Dispatchers.IO) {
        val conn = (URL("https://api.github.com/repos/$repo/releases/latest").openConnection() as HttpURLConnection).apply {
            connectTimeout = 10_000
            readTimeout = 10_000
            useCaches = false
            setRequestProperty("Accept", "application/vnd.github+json")
            setRequestProperty("User-Agent", "noodlefun-checklist")
        }
        try {
            if (conn.responseCode != 200) throw IOException("GitHub HTTP ${conn.responseCode} (Repo: $repo)")
            val text = conn.inputStream.bufferedReader().use { it.readText() }
            parse(text)
        } finally {
            conn.disconnect()
        }
    }

    fun parse(text: String): UpdateInfo {
        val o = JSONObject(text)
        val tag = o.optString("tag_name").removePrefix("v")
        val versionParts = tag.split(".")
        val code = when {
            versionParts.size == 3 && versionParts.all { it.toIntOrNull() != null } -> {
                val major = versionParts[0].toInt()
                val minor = versionParts[1].toInt()
                val patch = versionParts[2].toInt()
                major * 10_000 + minor * 100 + patch
            }
            versionParts.size == 1 -> versionParts[0].toIntOrNull() ?: 0
            else -> 0
        }

        val assets = o.optJSONArray("assets")
        var apkUrl: String? = null
        var sha: String? = null
        if (assets != null) {
            for (i in 0 until assets.length()) {
                val a = assets.getJSONObject(i)
                if (a.optString("name").endsWith(".apk", ignoreCase = true)) {
                    apkUrl = a.optString("browser_download_url")
                    val digest = a.optString("digest")
                    if (digest.startsWith("sha256:")) sha = digest.removePrefix("sha256:").lowercase()
                    break
                }
            }
        }
        if (apkUrl.isNullOrBlank() || !apkUrl.startsWith("https://")) {
            // Kein APK im neuesten Release: nichts zu aktualisieren.
            return UpdateInfo(0, "", "", null, "", false)
        }

        val body = o.optString("body")
        val forced = body.contains("[force]", ignoreCase = true)
        val notes = body.replace("[force]", "", ignoreCase = true).trim().take(400)
        return UpdateInfo(
            versionCode = code,
            versionName = tag,
            apkUrl = apkUrl,
            sha256 = sha,
            notes = notes,
            forced = forced,
        )
    }
}
