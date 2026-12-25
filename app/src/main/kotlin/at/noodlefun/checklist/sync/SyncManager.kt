package at.noodlefun.checklist.sync

import android.content.Context
import at.noodlefun.checklist.data.Entry
import at.noodlefun.checklist.data.ManagedItem
import at.noodlefun.checklist.data.Store
import at.noodlefun.checklist.pdf.Archive
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder

class SyncException(message: String) : Exception(message)

data class SyncResult(val pushedEntries: Int, val pulledEntries: Int, val pulledItems: Int)

/**
 * Abgleich mit dem Backend (Cloudflare Worker). Daten werden pro Eintrag zusammengefuehrt:
 * die neuere Aenderung (updatedAt) gewinnt. Alles ist idempotent und kann gefahrlos wiederholt werden.
 */
class SyncManager(private val context: Context, private val store: Store) {

    private class Resp(val code: Int, val body: ByteArray)

    private companion object {
        const val PUSH_OVERLAP_MS = 60_000L
        const val CURSOR_OVERLAP = 10_000_000L // 10 s in Server-Einheiten (ms * 1000)
        val ARCHIVE_NAME = Regex("^\\d{4}-\\d{2}_[a-z_]{3,40}\\.pdf$")
    }

    // ---------- E-Mail-Aktivierung ----------

    suspend fun activate(serverUrl: String, email: String, deviceName: String) = withContext(Dispatchers.IO) {
        val base = normalizeUrl(serverUrl)
        val normalizedEmail = email.trim() // intentionally preserve case
        val body = JSONObject().put("email", normalizedEmail).put("name", deviceName.trim().ifEmpty { "Gerät" })
        val res = request("POST", "$base/api/activate", null, body.toString().toByteArray(), "application/json")
        if (res.code != 200) throw SyncException(errorText(res))
        val activation = JSONObject(String(res.body))
        val token = activation.getString("token")
        activation.optJSONObject("permissions")?.let { p ->
            store.permissionCanView = p.optBoolean("canView", true)
            store.permissionCanFill = p.optBoolean("canFill", true)
            store.permissionCanEdit = p.optBoolean("canEdit", true)
            store.permissionCanManageForms = p.optBoolean("canManageForms", false)
            store.permissionTestMode = p.optBoolean("testMode", false)
            val forms = p.optJSONArray("visibleForms")
            if (forms != null) store.permissionVisibleForms = (0 until forms.length()).map { forms.getString(it) }.toSet()
        }
        store.syncUrl = base
        store.syncToken = token
        store.syncCursor = 0L
        if (store.permissionTestMode) store.beginTestMode()
        store.lastPush = 0L
        store.sigUploaded = emptySet()
        store.archiveUploaded = emptySet()
    }

    fun normalizeUrl(input: String): String {
        var u = input.trim().trimEnd('/')
        if (u.isEmpty()) throw SyncException("Bitte Server-Adresse eingeben. · 请输入服务器地址。")
        if (!u.contains("://")) u = "https://$u"
        if (!u.startsWith("https://")) throw SyncException("Nur https-Adressen sind erlaubt. · 只允许 https 地址。")
        return u
    }

    // ---------- Abgleich ----------

    suspend fun syncNow(): SyncResult = withContext(Dispatchers.IO) {
        if (!store.syncConfigured) throw SyncException("Nicht aktiviert. · 尚未激活。")
        val base = store.syncUrl
        val token = store.syncToken
        val started = System.currentTimeMillis()

        // Finish the server-side quarantine using an empty, dedicated handshake request.
        // Never reuse a precomputed upload batch from before the quarantine response.
        if (store.pendingTestQuarantineAck) {
            val ackBody = JSONObject().put("since", store.syncCursor).put("completeTestQuarantine", true)
            val ack = request("POST", "$base/api/sync", token, ackBody.toString().toByteArray(), "application/json")
            if (ack.code != 200) throw SyncException(errorText(ack))
            val ackJson = JSONObject(String(ack.body))
            if (!ackJson.optBoolean("testQuarantineReleased", false)) {
                throw SyncException("Testdaten-Isolation noch nicht bestätigt. Bitte erneut synchronisieren. · 测试数据隔离尚未确认，请重试同步。")
            }
            store.applyTestItems(parseItems(ackJson.getJSONArray("items")), restore = true)
            store.syncCursor = 0L
            store.lastPush = System.currentTimeMillis()
            store.pendingTestQuarantineAck = false
            store.lastSyncAt = System.currentTimeMillis()
            return@withContext SyncResult(0, 0, 0)
        }

        val pushSince = if (store.lastPush == 0L) 0L else store.lastPush - PUSH_OVERLAP_MS
        val pushEntries = if (store.permissionTestMode) emptyList() else store.entriesToPush(pushSince)
        val pushItems = if (store.permissionTestMode) emptyList() else store.itemsToPush(pushSince)

        var since = store.syncCursor
        val entryChunks = pushEntries.chunked(200)
        val itemChunks = pushItems.chunked(200)
        val pushRounds = maxOf(entryChunks.size, itemChunks.size, 1)
        var round = 0
        var more: Boolean
        var pulledEntries = 0
        var pulledItems = 0
        var deletedArchive: List<String> = emptyList()
        val pulledWithSig = ArrayList<String>()

        do {
            val body = JSONObject().put("since", since)
            body.put("entries", entriesJson(entryChunks.getOrElse(round) { emptyList() }))
            body.put("items", itemsJson(itemChunks.getOrElse(round) { emptyList() }))
            val res = request("POST", "$base/api/sync", token, body.toString().toByteArray(), "application/json")
            if (res.code == 401) {
                val savedServer = store.syncUrl
                store.resetSync()
                store.syncUrl = savedServer
                throw SyncException("Gerät nicht aktiviert oder Freigabe entzogen. Bitte erneut aktivieren. · 设备未激活或授权已撤销，请重新激活。")
            }
            if (res.code != 200) throw SyncException(errorText(res))
            val o = JSONObject(String(res.body))
            o.optJSONObject("permissions")?.let { p ->
                store.permissionCanView = p.optBoolean("canView", true)
                store.permissionCanFill = p.optBoolean("canFill", true)
                store.permissionCanEdit = p.optBoolean("canEdit", true)
                store.permissionCanManageForms = p.optBoolean("canManageForms", false)
                val nextTestMode = p.optBoolean("testMode", o.optBoolean("testMode", false))
                if (store.permissionTestMode && !nextTestMode) {
                    // Keep only test-period changes local forever; unchanged central records remain editable after test mode.
                    store.finishTestMode()
                    store.archiveUploaded = Archive.listAuto(context).map { it.name }.toSet()
                } else if (!store.permissionTestMode && nextTestMode) {
                    store.beginTestMode()
                }
                if (o.optBoolean("testDataQuarantined", false)) {
                    if (store.permissionTestMode) store.finishTestMode() else store.freezePendingLocalData()
                    store.archiveUploaded = Archive.listAuto(context).map { it.name }.toSet()
                    store.permissionTestMode = false
                    store.pendingTestQuarantineAck = true
                    // Abort this entire multi-batch run. No remaining precomputed chunk may be sent.
                    store.lastSyncAt = System.currentTimeMillis()
                    return@withContext SyncResult(0, 0, 0)
                }
                store.permissionTestMode = nextTestMode
                val forms = p.optJSONArray("visibleForms")
                if (forms != null) store.permissionVisibleForms = (0 until forms.length()).map { forms.getString(it) }.toSet()
            }

            val remoteEntries = parseEntries(o.getJSONArray("entries"), pulledWithSig)
            val remoteItems = parseItems(o.getJSONArray("items"))
            if (store.permissionTestMode) {
                store.applyTestItems(remoteItems)
                store.lastSyncAt = System.currentTimeMillis()
                return@withContext SyncResult(0, 0, remoteItems.size)
            }
            store.applyRemoteEntries(remoteEntries)
            store.applyRemoteItems(remoteItems)
            pulledEntries += remoteEntries.size
            pulledItems += remoteItems.size

            val da = o.optJSONArray("deletedArchive")
            if (da != null) deletedArchive = (0 until da.length()).map { da.getString(it) }

            more = o.getBoolean("more")
            since = o.getLong("cursor")
            round++
        } while ((more || round < pushRounds) && round < 200)

        if (!store.permissionTestMode) {
            uploadSignatures(base, token)
            downloadSignatures(base, token, pulledWithSig)
            syncArchive(base, token, deletedArchive)
        }

        store.syncCursor = (since - CURSOR_OVERLAP).coerceAtLeast(0L)
        store.lastPush = started
        store.lastSyncAt = System.currentTimeMillis()
        SyncResult(pushEntries.size, pulledEntries, pulledItems)
    }

    private fun uploadSignatures(base: String, token: String) {
        var done = store.sigUploaded
        var n = 0
        for (e in store.entries.value) {
            if (n >= 60) break
            if (e.id in done || store.isLocalOnlyEntry(e.id)) continue
            val bytes = store.signatureBytes(e.id) ?: continue
            val res = request("PUT", "$base/api/sig/${e.id}", token, bytes, "image/png")
            if (res.code == 200) {
                done = done + e.id
                n++
            }
        }
        store.sigUploaded = done
    }

    private fun downloadSignatures(base: String, token: String, ids: List<String>) {
        var done = store.sigUploaded
        for (id in ids.take(100)) {
            if (store.signatureFile(id) != null) continue
            val res = request("GET", "$base/api/sig/$id", token, null, null)
            if (res.code == 200 && res.body.isNotEmpty()) {
                store.saveSignatureBytes(id, res.body)
                done = done + id
            }
        }
        store.sigUploaded = done
    }

    private fun syncArchive(base: String, token: String, deletedOnServer: List<String>) {
        val dir = Archive.autoDir(context)
        for (name in deletedOnServer) {
            if (ARCHIVE_NAME.matches(name)) File(dir, name).delete()
        }
        var uploaded = store.archiveUploaded
        for (f in Archive.listAuto(context)) {
            if (f.name in uploaded || !ARCHIVE_NAME.matches(f.name)) continue
            val res = request("POST", "$base/api/archive/${URLEncoder.encode(f.name, "UTF-8")}", token, f.readBytes(), "application/pdf")
            when (res.code) {
                200 -> uploaded = uploaded + f.name
                410 -> f.delete() // im Backend geloescht
                else -> {}
            }
        }
        store.archiveUploaded = uploaded
    }

    // ---------- JSON ----------

    private fun entriesJson(list: List<Entry>): JSONArray {
        val arr = JSONArray()
        for (e in list) {
            val v = JSONObject()
            for ((k, value) in e.values) v.put(k, value)
            arr.put(
                JSONObject().put("id", e.id).put("form", e.formId).put("t", e.timeMillis)
                    .put("name", e.signerName).put("v", v)
                    .put("updatedAt", e.updatedAt).put("deleted", e.deleted),
            )
        }
        return arr
    }

    private fun itemsJson(list: List<Pair<String, ManagedItem>>): JSONArray {
        val arr = JSONArray()
        for ((key, it) in list) {
            val a = JSONObject()
            for ((k, v) in it.attrs) a.put(k, v)
            arr.put(
                JSONObject().put("list", key).put("id", it.id).put("name", it.name).put("attrs", a)
                    .put("active", it.active).put("deleted", it.attr("deleted") == "1")
                    .put("updatedAt", it.updatedAt),
            )
        }
        return arr
    }

    private fun parseEntries(arr: JSONArray, withSig: MutableList<String>): List<Entry> {
        val out = ArrayList<Entry>()
        for (i in 0 until arr.length()) {
            val o = arr.getJSONObject(i)
            val vObj = o.getJSONObject("v")
            val v = LinkedHashMap<String, String>()
            for (k in vObj.keys()) v[k] = vObj.getString(k)
            val deleted = o.optBoolean("deleted", false)
            val id = o.getString("id")
            if (o.optBoolean("hasSig", false) && !deleted) withSig.add(id)
            out.add(
                Entry(id, o.getString("form"), o.getLong("t"), v, o.optString("name"), o.getLong("updatedAt"), deleted),
            )
        }
        return out
    }

    private fun parseItems(arr: JSONArray): List<Pair<String, ManagedItem>> {
        val out = ArrayList<Pair<String, ManagedItem>>()
        for (i in 0 until arr.length()) {
            val o = arr.getJSONObject(i)
            val aObj = o.optJSONObject("attrs")
            val attrs = LinkedHashMap<String, String>()
            if (aObj != null) for (k in aObj.keys()) attrs[k] = aObj.getString(k)
            val deleted = o.optBoolean("deleted", false)
            if (deleted) attrs["deleted"] = "1" else attrs.remove("deleted")
            out.add(
                o.getString("list") to ManagedItem(
                    o.getString("id"), o.getString("name"), attrs,
                    o.optBoolean("active", true) && !deleted, o.getLong("updatedAt"),
                ),
            )
        }
        return out
    }

    // ---------- HTTP ----------

    private fun request(method: String, url: String, token: String?, body: ByteArray?, contentType: String?): Resp {
        val conn = URL(url).openConnection() as HttpURLConnection
        try {
            conn.requestMethod = method
            conn.connectTimeout = 15_000
            conn.readTimeout = 60_000
            conn.setRequestProperty("Accept", "application/json")
            if (token != null) conn.setRequestProperty("Authorization", "Bearer $token")
            if (body != null) {
                conn.doOutput = true
                conn.setRequestProperty("Content-Type", contentType ?: "application/octet-stream")
                conn.setFixedLengthStreamingMode(body.size)
                conn.outputStream.use { it.write(body) }
            }
            val code = conn.responseCode
            val stream = if (code in 200..299) conn.inputStream else conn.errorStream
            val bytes = stream?.use { it.readBytes() } ?: ByteArray(0)
            return Resp(code, bytes)
        } finally {
            conn.disconnect()
        }
    }

    private fun errorText(res: Resp): String {
        val msg = try {
            JSONObject(String(res.body)).optString("error")
        } catch (e: Exception) {
            ""
        }
        return if (msg.isNotBlank()) "$msg (HTTP ${res.code})" else "HTTP ${res.code}"
    }
}
