package at.noodlefun.checklist.update

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL

object UpdateChecker {

    suspend fun fetch(versionUrl: String): UpdateInfo = withContext(Dispatchers.IO) {
        val conn = (URL(versionUrl).openConnection() as HttpURLConnection).apply {
            connectTimeout = 10_000
            readTimeout = 10_000
            useCaches = false
            setRequestProperty("Cache-Control", "no-cache")
        }
        try {
            if (conn.responseCode != 200) throw IOException("HTTP ${conn.responseCode}")
            val text = conn.inputStream.bufferedReader().use { it.readText() }
            parse(text)
        } finally {
            conn.disconnect()
        }
    }

    fun parse(text: String): UpdateInfo {
        val o = JSONObject(text)
        val notes = o.optJSONObject("notes")
        val apkUrl = o.getString("apkUrl")
        if (!apkUrl.startsWith("https://")) throw IOException("apkUrl muss https sein")
        val sha = o.getString("sha256").trim().lowercase()
        if (!Regex("^[0-9a-f]{64}$").matches(sha)) throw IOException("sha256 ungueltig")
        return UpdateInfo(
            versionCode = o.getInt("versionCode"),
            versionName = o.getString("versionName"),
            minSupportedVersionCode = o.optInt("minSupportedVersionCode", 0),
            apkUrl = apkUrl,
            sha256 = sha,
            notesDe = notes?.optString("de").orEmpty(),
            notesZh = notes?.optString("zh").orEmpty(),
        )
    }
}
