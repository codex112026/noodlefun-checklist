package at.noodlefun.checklist.sync

import android.content.Context
import at.noodlefun.checklist.documents.ScanTemplates
import at.noodlefun.checklist.documents.ownerFor
import kotlinx.coroutines.sync.withLock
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

data class SyncResult(val pushedEntries: Int, val pulledEntries: Int, val pulledItems: Int, val rejected: Int = 0, val archiveConflicts: Int = 0, val signatureUploads:Int = 0, val signatureDownloads:Int = 0)

/**
 * Abgleich mit dem Backend (Cloudflare Worker). Daten werden pro Eintrag zusammengefuehrt:
 * die neuere Aenderung (updatedAt) gewinnt. Alles ist idempotent und kann gefahrlos wiederholt werden.
 */
class SyncManager(private val context: Context, private val store: Store) {

    private class Resp(val code: Int, val body: ByteArray)

    private companion object {
        val templateLock=kotlinx.coroutines.sync.Mutex()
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
            if(!store.inSession)store.permissionTestMode = p.optBoolean("testMode", false)
            val forms = p.optJSONArray("visibleForms")
            if (forms != null) store.permissionVisibleForms = (0 until forms.length()).map { forms.getString(it) }.toSet()
        }
        store.restartSyncState()
        store.activationPending = activation.optBoolean("pendingApproval",false)
        store.activationDeviceId = activation.optString("deviceId")
        store.syncUrl = base
        store.syncToken = token
        store.syncCursor = 0L
        if (store.permissionTestMode && !store.pendingTestQuarantineAck) store.beginTestMode()
    }

    suspend fun checkActivation(): Boolean = withContext(Dispatchers.IO) {
        val token=store.syncToken
        val base=store.syncUrl
        if(!store.syncConfigured)return@withContext false
        val res=request("GET","$base/api/activation",token,null,null)
        if(store.syncToken!=token||store.syncUrl!=base)return@withContext false
        if(res.code==401){store.resetSync();store.syncUrl=base;throw SyncException("Freigabe entzogen · 授权未通过或已撤销")}
        if(res.code!=200)throw SyncException(errorText(res))
        val data=JSONObject(String(res.body))
        if(data.optBoolean("pendingApproval",true))return@withContext false
        val p=data.getJSONObject("permissions")
        store.permissionCanView=p.optBoolean("canView")
        store.permissionCanFill=p.optBoolean("canFill")
        store.permissionCanEdit=p.optBoolean("canEdit")
        store.permissionCanManageForms=p.optBoolean("canManageForms")
        if(p.optBoolean("testMode"))store.beginTestMode()
        val forms=p.getJSONArray("visibleForms")
        store.permissionVisibleForms=(0 until forms.length()).map{forms.getString(it)}.toSet()
        store.activationPending=false
        true
    }

    fun normalizeUrl(input: String): String {
        var u = input.trim().trimEnd('/')
        if (u.isEmpty()) throw SyncException("Bitte Server-Adresse eingeben. · 请输入服务器地址。")
        if (!u.contains("://")) u = "https://$u"
        if (!u.startsWith("https://")) throw SyncException("Nur https-Adressen sind erlaubt. · 只允许 https 地址。")
        return u
    }

    // ---------- Abgleich ----------

    // Keep template transport independent of record and signature acknowledgements.
    internal suspend fun syncTemplates(onlyPending:Boolean=false):Boolean = templateLock.withLock {
        withContext(Dispatchers.IO){
            val owner=ownerFor(store)
            val rules=ScanTemplates(context,store,owner)
            val base=store.syncUrl
            val token=store.syncToken
            fun permitted()=rules.allowed() && store.syncUrl==base && store.syncToken==token
            try {
                if(!permitted() || (onlyPending && !rules.hasPending()))return@withContext true
                var failed=false
                if(store.permissionCanFill){
                    for(vote in rules.pending()){
                        if(!permitted() || !store.permissionCanFill)return@withContext true
                        val res=request("POST","$base/api/templates/confirm",token,vote.toString().toByteArray(),"application/json")
                        if(res.code==404 || res.code==403 || res.code==401)return@withContext true
                        if(res.code!=200){failed=true;break}
                        val receipt=JSONObject(String(res.body))
                        if(!receipt.optBoolean("ok") || receipt.optString("id")!=vote.getString("id")){
                            failed=true
                            break
                        }
                        rules.acknowledge(vote.getString("number_hash"))
                    }
                }
                if(!permitted())return@withContext true
                val res=request("GET","$base/api/templates",token,null,null)
                when(res.code){
                    200 -> if(permitted())rules.refresh(JSONObject(String(res.body)))
                    401,403,404 -> return@withContext true
                    else -> return@withContext false
                }
                !failed && (!store.permissionCanFill || !rules.hasPending())
            }catch(e:kotlinx.coroutines.CancellationException){throw e}
            catch(_:Exception){false}
        }
    }

    private fun acknowledgeTestExit(base:String,token:String):SyncResult {
        store.requireSameOwner()
        val body=JSONObject().put("since",store.syncCursor).put("completeTestQuarantine",true)
            .put("entries",JSONArray()).put("items",JSONArray())
        val response=request("POST","$base/api/sync",token,body.toString().toByteArray(),"application/json")
        if(response.code!=200)throw SyncException(errorText(response))
        val ack=JSONObject(String(response.body))
        val p=ack.getJSONObject("permissions")
        val forms=p.getJSONArray("visibleForms")
        val visible=(0 until forms.length()).map { forms.getString(it) }.toSet()
        val items=parseItems(ack.getJSONArray("items"))
        synchronized(store) {
            if(store.syncToken!=token || store.syncUrl!=base)throw SyncException("Gerät geändert · 设备已变化")
            store.permissionCanView=p.getBoolean("canView")
            store.permissionCanFill=p.getBoolean("canFill")
            store.permissionCanEdit=p.getBoolean("canEdit")
            store.permissionCanManageForms=p.getBoolean("canManageForms")
            store.permissionVisibleForms=visible
            if(ack.getBoolean("testMode") && p.getBoolean("testMode")){
                store.beginTestMode()
                store.applyTestItems(items)
            } else {
                if(!ack.optBoolean("testQuarantineReleased") || ack.getBoolean("testMode") ||
                    p.getBoolean("testMode") || ack.optBoolean("testDataQuarantined"))
                    throw SyncException("Isolation nicht bestätigt · 尚未确认退出测试")
                store.released(items)
            }
            store.lastSyncAt=System.currentTimeMillis()
        }
        return SyncResult(0,0,items.size)
    }

    suspend fun syncNow(): SyncResult = withContext(Dispatchers.IO) {
        if (!store.syncConfigured || store.activationPending) throw SyncException("Nicht aktiviert. · 尚未激活。")
        val base = store.syncUrl
        val token = store.syncToken
        val started = System.currentTimeMillis()

        // Finish the server-side quarantine using an empty, dedicated handshake request.
        store.resumeCleanup()
        store.requireSameOwner()
        if(store.pendingTestQuarantineAck || store.testPhase.value=="WAIT_ACK")
            return@withContext acknowledgeTestExit(base,token)

        if (!store.inSession) store.migratePending()
        val pushEntries = if (store.inSession) emptyList() else store.entriesToPush()
        val pushItems = if (store.inSession) emptyList() else store.itemsToPush()

        var since = store.syncCursor
        val entryChunks = pushEntries.chunked(200)
        val itemChunks = pushItems.chunked(200)
        val pushRounds = maxOf(entryChunks.size, itemChunks.size, 1)
        var round = 0
        var more: Boolean
        var pulledEntries = 0
        var pulledItems = 0
        var deletedArchive: List<String> = emptyList()
        val pulledWithSig = linkedMapOf<String, SignatureRef>()
        for (saved in store.signatureDownloads) {
            val parts=saved.split('|')
            if(parts.size==3) pulledWithSig[parts[0]]=SignatureRef(parts[1].toLongOrNull() ?: continue,parts[2])
        }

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
            if(store.syncToken!=token || store.syncUrl!=base)throw SyncException("Gerät geändert · 设备已变化")
            o.getJSONObject("permissions").let { p ->
                store.permissionCanView = p.optBoolean("canView", true)
                store.permissionCanFill = p.optBoolean("canFill", true)
                store.permissionCanEdit = p.optBoolean("canEdit", true)
                store.permissionCanManageForms = p.optBoolean("canManageForms", false)
                val nextTestMode = p.getBoolean("testMode")
                val forms = p.getJSONArray("visibleForms")
                store.permissionVisibleForms = (0 until forms.length()).map { forms.getString(it) }.toSet()
                if(nextTestMode) {
                    store.beginTestMode()
                } else if(o.optBoolean("testDataQuarantined") || store.inSession) {
                    store.waitForRelease()
                    return@withContext acknowledgeTestExit(base,token)
                }
            }

            if (!store.permissionTestMode) {
                val re = o.optJSONArray("rejectedEntries")
                val ri = o.optJSONArray("rejectedItems")
                if (re == null || ri == null) throw SyncException("Backend-Update erforderlich · 服务端未支持逐项同步回执，已保留本地待同步数据")
                store.acknowledge(body.getJSONArray("entries"),re,false,o.getJSONArray("entries"))
                store.acknowledge(body.getJSONArray("items"),ri,true,o.getJSONArray("items"))
                val deniedEntries = (0 until re.length()).map { re.getJSONObject(it).getString("id") }.toSet()
                val deniedItems = (0 until ri.length()).map { ri.getJSONObject(it).let { r -> r.getString("list")+":"+r.getString("id") } }.toSet()
                store.rejectedEntries = (store.rejectedEntries - entryChunks.getOrElse(round){emptyList()}.map{it.id}.toSet()) + deniedEntries
                store.rejectedItems = (store.rejectedItems - itemChunks.getOrElse(round){emptyList()}.map{(key,item)->"$key:${item.id}"}.toSet()) + deniedItems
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
            store.rejectedEntries = store.rejectedEntries.intersect(store.entriesToPush().map { it.id }.toSet())
            store.rejectedItems = store.rejectedItems.intersect(store.itemsToPush().map { (k,it) -> "$k:${it.id}" }.toSet())
            pulledEntries += remoteEntries.size
            pulledItems += remoteItems.size

            val da = o.optJSONArray("deletedArchive")
            if (da != null) deletedArchive = (0 until da.length()).map { da.getString(it) }

            more = o.getBoolean("more")
            since = o.getLong("cursor")
            round++
        } while ((more || round < pushRounds) && round < 200)

        var uploadFailures=0
        var downloadFailures=0
        var archiveConflicts=0
        if (!store.permissionTestMode) {
            uploadFailures=uploadSignatures(base, token, pulledWithSig)
            downloadFailures=downloadSignatures(base, token, pulledWithSig)
            archiveConflicts=syncArchive(base, token, deletedArchive)
        }

        store.syncCursor = (since - CURSOR_OVERLAP).coerceAtLeast(0L)
        if (round < pushRounds || more) throw SyncException("Synchronisierung unvollständig · 同步未完成，已保留待同步数据")
        store.lastPush = started
        store.lastSyncAt = System.currentTimeMillis()
        syncTemplates()
        SyncResult(pushEntries.count { it.id !in store.rejectedEntries }, pulledEntries, pulledItems, store.rejectedEntries.size+store.rejectedItems.size+store.conflicts().size, archiveConflicts, uploadFailures, downloadFailures)
    }

    private data class SignatureRef(val version: Long, val hash: String)
    private fun digest(bytes: ByteArray) = java.security.MessageDigest.getInstance("SHA-256")
        .digest(bytes).joinToString("") { "%02x".format(it) }

    private fun canSyncSignature(e: Entry) = !store.isLocalOnlyEntry(e.id) &&
        e.id !in store.rejectedEntries && !store.pendingEntry(e.id) &&
        store.permissionCanView && e.formId in store.permissionVisibleForms

    private fun uploadSignatures(base: String, token: String, remote: Map<String, SignatureRef>): Int {
        var failures=0
        for (e in store.entries.value) {
            try {
                val bytes=synchronized(store) {
                    if(e.id in store.sigUploaded || !canSyncSignature(e) ||
                        store.entries.value.find{it.id==e.id}!=e) null else store.signatureBytes(e.id)
                } ?: continue
                val hash=digest(bytes)
                // Older clients could lose the acknowledgement on reactivation.
                val alreadyPresent=remote[e.id]==SignatureRef(e.updatedAt,hash)
                if(!alreadyPresent) {
                    val res=request("PUT","$base/api/sig/${e.id}",token,bytes,"image/png",e.updatedAt,hash)
                    if(res.code!=200) { failures++; continue }
                }
                synchronized(store) {
                    if(store.entries.value.find{it.id==e.id}==e) store.sigUploaded=store.sigUploaded+e.id
                }
            } catch (cancel: kotlinx.coroutines.CancellationException) { throw cancel }
              catch (_: java.io.IOException) { failures++ }
        }
        return failures
    }

    private fun downloadSignatures(base: String, token: String, remote: Map<String, SignatureRef>): Int {
        val retry=mutableSetOf<String>()
        val entries=store.entries.value.associateBy { it.id }
        for ((id,ref) in remote) {
            val entry=entries[id] ?: continue
            if (entry.updatedAt!=ref.version || !canSyncSignature(entry)) continue
            val key="$id|${ref.version}|${ref.hash}"
            try {
                val local=store.signatureBytes(id)
                if(local!=null && (id !in store.sigUploaded || ref.hash.isBlank() || digest(local)==ref.hash)) continue
                val res=request("GET","$base/api/sig/$id",token,null,null)
                if(res.code!=200 || res.body.isEmpty() || (ref.hash.isNotBlank() && digest(res.body)!=ref.hash)){
                    retry.add(key)
                    continue
                }
                synchronized(store) {
                    if(store.entries.value.find{it.id==id}==entry && canSyncSignature(entry) &&
                        (store.signatureFile(id)==null || id in store.sigUploaded)) {
                        store.saveSignatureBytes(id,res.body)
                    }
                }
            } catch (cancel: kotlinx.coroutines.CancellationException) { throw cancel }
              catch (_: java.io.IOException) { retry.add(key) }
              catch (_: IllegalStateException) { retry.add(key) }
        }
        store.signatureDownloads=retry
        return retry.size
    }

    private fun archiveKey(f:File):String {
        val md=java.security.MessageDigest.getInstance("SHA-256")
        f.inputStream().use { input -> val buffer=ByteArray(65536); while(true){val n=input.read(buffer);if(n<0)break;md.update(buffer,0,n)} }
        return f.name+"\n"+md.digest().joinToString(""){ "%02x".format(it) }
    }
    private fun syncArchive(base: String, token: String, deletedOnServer: List<String>):Int {
        var conflicts=0
        var uploaded=store.archiveUploaded
        for(f in Archive.listAuto(context)) {
            if(!ARCHIVE_NAME.matches(f.name))continue
            val key=archiveKey(f)
            if(!store.canSyncReport(key))continue
            if(f.name in deletedOnServer){
                // Only delete a previously confirmed identical local PDF.
                if(key in uploaded) f.delete() else conflicts++
                continue
            }
            if(key in uploaded) continue
            val res=request("POST","$base/api/archive/${URLEncoder.encode(f.name,"UTF-8")}",token,f.readBytes(),"application/pdf")
            when(res.code){
                200 -> { uploaded=uploaded+key;store.archiveUploaded=uploaded }
                409,410 -> conflicts++ // never overwrite or discard a different local PDF
                else -> conflicts++
            }
        }
        return conflicts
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

    private fun parseEntries(arr: JSONArray, withSig: MutableMap<String, SignatureRef>): List<Entry> {
        val out = ArrayList<Entry>()
        for (i in 0 until arr.length()) {
            val o = arr.getJSONObject(i)
            val vObj = o.getJSONObject("v")
            val v = LinkedHashMap<String, String>()
            for (k in vObj.keys()) v[k] = vObj.getString(k)
            val deleted = o.optBoolean("deleted", false)
            val id = o.getString("id")
            if (o.optBoolean("hasSig", false) && !deleted) {
                val hash=if(o.isNull("sigHash")) "" else o.getString("sigHash")
                withSig[id]=SignatureRef(o.getLong("updatedAt"),hash)
            } else withSig.remove(id)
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

    private fun request(method: String, url: String, token: String?, body: ByteArray?, contentType: String?, version:Long?=null, digest:String?=null): Resp {
        val endpoint=URL(url)
        if(endpoint.protocol!="https")throw SyncException("HTTPS erforderlich · 必须使用 HTTPS")
        val conn = endpoint.openConnection() as HttpURLConnection
        try {
            conn.instanceFollowRedirects=false
            conn.requestMethod = method
            conn.connectTimeout = 15_000
            conn.readTimeout = 60_000
            if(version!=null && digest!=null){
                conn.setRequestProperty("X-Entry-Version",version.toString())
                conn.setRequestProperty("X-Signature-SHA256",digest)
            }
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
