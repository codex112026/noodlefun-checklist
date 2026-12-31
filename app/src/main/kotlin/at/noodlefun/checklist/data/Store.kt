package at.noodlefun.checklist.data

import android.content.Context
import android.graphics.Bitmap
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.UUID

/**
 * Lokale Datenhaltung (JSON-Dateien im App-Speicher, funktioniert offline).
 * Eintraege werden nach dem Speichern nicht mehr geaendert; Korrekturen sind neue Eintraege.
 */
class Store(context: Context) {

    private val prefs = context.getSharedPreferences("checklist", Context.MODE_PRIVATE)
    private val dir: File = context.filesDir
    private val entriesFile = File(dir, "entries.json")
    private val listsFile = File(dir, "lists.json")
    private val sigDir = File(dir, "signatures").apply { mkdirs() }

    /** Alle Eintraege inkl. geloeschter (Markierung fuer die Synchronisierung). */
    private var allEntries: List<Entry> = loadEntries()
    private val _entries = MutableStateFlow(allEntries.filter { !it.deleted })
    val entries: StateFlow<List<Entry>> = _entries.asStateFlow()

    /** Wird nach jeder lokalen Aenderung aufgerufen (loest die Synchronisierung aus). */
    var onChange: (() -> Unit)? = null

    private val _lists = MutableStateFlow(loadLists())
    val lists: StateFlow<Map<String, List<ManagedItem>>> = _lists.asStateFlow()

    var lastName: String
        get() = prefs.getString("lastName", "") ?: ""
        set(v) { prefs.edit().putString("lastName", v).apply() }

    // ---------- Eintraege ----------

    @Synchronized
    fun addEntry(formId: String, values: Map<String, String>, name: String, signature: Bitmap?): Entry {
        val id = UUID.randomUUID().toString()
        if (signature != null) {
            File(sigDir, "$id.png").outputStream().use { check(signature.compress(Bitmap.CompressFormat.PNG, 100, it)) }
            rememberLocalSignature(id)
        }
        val now = System.currentTimeMillis()
        val entry = Entry(id, formId, now, values, name.trim(), updatedAt = now)
        markPending(id)
        commitEntries(allEntries + entry)
        lastName = name.trim()
        onChange?.invoke()
        return entry
    }

    /** Aendert einen Eintrag (Zeitpunkt bleibt); die Aenderung wird im Eintrag vermerkt. */
    @Synchronized
    fun updateEntry(id: String, values: Map<String, String>, name: String, signature: Bitmap?) {
        val old = allEntries.firstOrNull { it.id == id && !it.deleted } ?: return
        if (signature != null) {
            File(sigDir, "$id.png").outputStream().use { check(signature.compress(Bitmap.CompressFormat.PNG, 100, it)) }
            rememberLocalSignature(id)

        }
        val now = System.currentTimeMillis()
        val v = LinkedHashMap(values)
        v["_origSigner"] = old.values["_origSigner"] ?: old.signerName
        v["_editedAt"] = now.toString()
        val updated = Entry(old.id, old.formId, old.timeMillis, v, name.trim(), updatedAt = maxOf(now, old.updatedAt + 1))
        markPending(id)
        commitEntries(allEntries.map { if (it.id == id) updated else it })
        lastName = name.trim()
        onChange?.invoke()
    }

    @Synchronized
    fun deleteEntry(id: String) {
        val now = System.currentTimeMillis()
        File(sigDir, "$id.png").delete()
        markPending(id)
        commitEntries(allEntries.map { if (it.id == id) it.copy(deleted = true, updatedAt = maxOf(now, it.updatedAt + 1)) else it })
        onChange?.invoke()
    }

    fun signatureFile(entryId: String): File? = File(sigDir, "$entryId.png").takeIf { it.exists() }


    private fun commitEntries(list: List<Entry>) {
        allEntries = list
        saveEntries(list)
        _entries.value = list.filter { !it.deleted }
    }

    fun entriesOf(formId: String): List<Entry> =
        _entries.value.filter { it.formId == formId }.sortedBy { it.timeMillis }

    // ---------- Listen ----------

    fun items(key: String): List<ManagedItem> = _lists.value[key].orEmpty()

    @Synchronized
    fun saveItem(key: String, item0: ManagedItem) {
        markPending("$key:${item0.id}")
        val item = item0.copy(updatedAt = maxOf(System.currentTimeMillis(), (items(key).find{it.id==item0.id}?.updatedAt ?: 0L)+1))
        if (permissionTestMode || pendingTestQuarantineAck) localOnlyItemKeys = localOnlyItemKeys + "$key:${item.id}"
        val current = _lists.value[key].orEmpty()
        val updated = if (current.any { it.id == item.id }) {
            current.map { if (it.id == item.id) item else it }
        } else {
            current + item
        }
        val all = _lists.value + (key to updated)
        saveLists(all)
        _lists.value = all
        onChange?.invoke()
    }

    /**
     * "Loescht" einen Eintrag aus Listen und Formularen. Intern bleibt er als ausgeblendeter Eintrag
     * erhalten, damit bisherige Aufzeichnungen und PDFs weiterhin den Namen zeigen.
     */
    @Synchronized
    fun deleteItem(key: String, id: String) {
        markPending("$key:$id")
        if (permissionTestMode || pendingTestQuarantineAck) localOnlyItemKeys = localOnlyItemKeys + "$key:$id"
        val now = System.currentTimeMillis()
        val current = _lists.value[key].orEmpty()
        val updated = current.map {
            if (it.id == id) it.copy(active = false, attrs = it.attrs + ("deleted" to "1"), updatedAt = now) else it
        }
        val all = _lists.value + (key to updated)
        saveLists(all)
        _lists.value = all
        onChange?.invoke()
    }

    fun newItemId(key: String): String = key.take(3) + UUID.randomUUID().toString().take(8)

    // ---------- Synchronisierung ----------

    var syncUrl: String
        get() = prefs.getString("syncUrl", "") ?: ""
        set(v) { prefs.edit().putString("syncUrl", v).apply() }
    var syncToken: String
        get() = prefs.getString("syncToken", "") ?: ""
        set(v) { prefs.edit().putString("syncToken", v).apply() }
    /** Cursor des Servers (naechster Abruf beginnt hier). */
    var syncCursor: Long
        get() = prefs.getLong("syncCursor", 0L)
        set(v) { prefs.edit().putLong("syncCursor", v).apply() }
    /** Zeitpunkt (Geraeteuhr) des letzten erfolgreichen Hochladens. */
    var lastPush: Long
        get() = prefs.getLong("lastPush", 0L)
        set(v) { prefs.edit().putLong("lastPush", v).apply() }
    var lastSyncAt: Long
        get() = prefs.getLong("lastSyncAt", 0L)
        set(v) { prefs.edit().putLong("lastSyncAt", v).apply() }
    var sigUploaded: Set<String>
        get() = prefs.getStringSet("sigUploaded", emptySet()) ?: emptySet()
        set(v) { prefs.edit().putStringSet("sigUploaded", HashSet(v)).apply() }
    var rejectedEntries: Set<String>
        get() = prefs.getStringSet("rejectedEntries", emptySet()) ?: emptySet()
        set(v) { check(prefs.edit().putStringSet("rejectedEntries", HashSet(v)).commit()) }
    var rejectedItems: Set<String>
        get() = prefs.getStringSet("rejectedItems", emptySet()) ?: emptySet()
        set(v) { check(prefs.edit().putStringSet("rejectedItems", HashSet(v)).commit()) }
    var archiveUploaded: Set<String>
        get() = prefs.getStringSet("archiveUploaded", emptySet()) ?: emptySet()
        set(v) { prefs.edit().putStringSet("archiveUploaded", HashSet(v)).apply() }

    /** Auf der Startseite ausgeblendete Kacheln (Modul-IDs). */
    var hiddenModules: Set<String>
        get() = prefs.getStringSet("hiddenModules", emptySet()) ?: emptySet()
        set(v) { prefs.edit().putStringSet("hiddenModules", HashSet(v)).apply() }

    /** Datensaetze, die waehrend eines lokalen Testmodus entstanden/geaendert wurden, duerfen nie spaeter hochgeladen werden. */
    private var localOnlyEntryIds: Set<String>
        get() = prefs.getStringSet("localOnlyEntryIds", emptySet()) ?: emptySet()
        set(v) { prefs.edit().putStringSet("localOnlyEntryIds", HashSet(v)).apply() }
    private var localOnlyItemKeys: Set<String>
        get() = prefs.getStringSet("localOnlyItemKeys", emptySet()) ?: emptySet()
        set(v) { prefs.edit().putStringSet("localOnlyItemKeys", HashSet(v)).apply() }

    private fun readVersionMap(key: String): Map<String, Long> {
        val raw = prefs.getString(key, null) ?: return emptyMap()
        return try {
            val o = JSONObject(raw); buildMap { for (k in o.keys()) put(k, o.getLong(k)) }
        } catch (_: Exception) { emptyMap() }
    }

    private fun writeVersionMap(key: String, map: Map<String, Long>) {
        val o = JSONObject(); map.forEach { (k, v) -> o.put(k, v) }
        prefs.edit().putString(key, o.toString()).apply()
    }

    fun freezePendingLocalData() {
        localOnlyEntryIds = localOnlyEntryIds + allEntries.filter { it.updatedAt > lastPush }.map { it.id }
        localOnlyItemKeys = localOnlyItemKeys + _lists.value.flatMap { (key, items) -> items.filter { it.updatedAt > lastPush }.map { "$key:${it.id}" } }
    }

    fun beginTestMode() {
        prefs.edit().remove("testRemoteItems").apply()
        freezePendingLocalData()
        writeVersionMap("testBaselineEntries", allEntries.associate { it.id to it.updatedAt })
        writeVersionMap("testBaselineItems", _lists.value.flatMap { (key, items) -> items.map { "$key:${it.id}" to it.updatedAt } }.toMap())
    }

    fun finishTestMode() {
        val baseEntries = readVersionMap("testBaselineEntries")
        val baseItems = readVersionMap("testBaselineItems")
        localOnlyEntryIds = localOnlyEntryIds + allEntries.filter { baseEntries[it.id] == null || it.updatedAt != baseEntries[it.id] }.map { it.id }
        localOnlyItemKeys = localOnlyItemKeys + _lists.value.flatMap { (key, items) -> items.filter { baseItems["$key:${it.id}"] == null || it.updatedAt != baseItems["$key:${it.id}"] }.map { "$key:${it.id}" } }
        prefs.edit().remove("testBaselineEntries").remove("testBaselineItems").apply()
    }

    fun isLocalOnlyEntry(id: String): Boolean = id in localOnlyEntryIds

    var permissionTestMode: Boolean
        get() = prefs.getBoolean("permissionTestMode", false)
        set(v) { prefs.edit().putBoolean("permissionTestMode", v).apply() }

    /** Persisted two-step handshake: never resume normal sync until server quarantine is explicitly released. */
    var pendingTestQuarantineAck: Boolean
        get() = prefs.getBoolean("pendingTestQuarantineAck", false)
        set(v) { prefs.edit().putBoolean("pendingTestQuarantineAck", v).apply() }

    var permissionCanView: Boolean
        get() = prefs.getBoolean("permissionCanView", true)
        set(v) { prefs.edit().putBoolean("permissionCanView", v).apply() }
    var permissionCanFill: Boolean
        get() = prefs.getBoolean("permissionCanFill", true)
        set(v) { prefs.edit().putBoolean("permissionCanFill", v).apply() }
    var permissionCanEdit: Boolean
        get() = prefs.getBoolean("permissionCanEdit", true)
        set(v) { prefs.edit().putBoolean("permissionCanEdit", v).apply() }
    var permissionCanManageForms: Boolean
        get() = prefs.getBoolean("permissionCanManageForms", false)
        set(v) { prefs.edit().putBoolean("permissionCanManageForms", v).apply() }
    var permissionVisibleForms: Set<String>
        get() = prefs.getStringSet("permissionVisibleForms", null) ?: setOf("kuehl", "wareneingang", "reinigung", "getraenke", "schaedlinge", "massnahme", "notlicht", "notlicht_jahr")
        set(v) { prefs.edit().putStringSet("permissionVisibleForms", HashSet(v)).apply() }
    val permissionCanExport: Boolean get() = permissionCanView

    var activationPending: Boolean
        get() = prefs.getBoolean("activationPending",false)
        set(v) { prefs.edit().putBoolean("activationPending",v).apply() }
    var activationDeviceId: String
        get() = prefs.getString("activationDeviceId","") ?: ""
        set(v) { prefs.edit().putString("activationDeviceId",v).apply() }
    val syncConfigured: Boolean get() = syncUrl.isNotBlank() && syncToken.isNotBlank()

    // Only signatures drawn on this device are eligible for replay on a new server.
    private fun drawnHere() = prefs.getStringSet("drawnHere", emptySet()).orEmpty()
    private fun rememberLocalSignature(id: String) {
        check(prefs.edit().putStringSet("drawnHere", drawnHere()+id)
            .putStringSet("sigUploaded", sigUploaded-id).commit())
    }

    @Synchronized
    fun restartSyncState() {
        check(prefs.edit().remove("syncCursor").remove("lastPush").remove("pendingV3")
            .remove("pendingMigrated").remove("rejectedEntries").remove("rejectedItems")
            .remove("signatureDownloads").remove("archiveUploaded")
            .putStringSet("sigUploaded",sigUploaded-drawnHere()).commit())
    }

    @Synchronized
    fun resetSync() {
        if (permissionTestMode) finishTestMode()
        restartSyncState()
        prefs.edit().remove("syncUrl").remove("syncToken").remove("syncCursor").remove("lastPush")
            .remove("activationPending").remove("activationDeviceId").remove("lastSyncAt").apply()
    }

    private fun abandoned() = prefs.getStringSet("abandonedUploads", emptySet()).orEmpty()
    fun pendingEntry(id:String) = id in pending() || id in abandoned()
    private fun pending() = prefs.getStringSet("pendingV3", emptySet()).orEmpty()
    private fun markPending(key: String) {
        if(permissionTestMode || pendingTestQuarantineAck) {
            if (':' !in key) localOnlyEntryIds=localOnlyEntryIds+key
            return
        }
        check(prefs.edit().putStringSet("pendingV3", pending() + key).putStringSet("abandonedUploads",abandoned()-key).commit())
    }

    @Synchronized
    fun migratePending() {
        // One cursor reset picks up signatures changed before this upgrade.
        if (!prefs.getBoolean("signatureHashesV4",false)) {
            check(prefs.edit().putLong("syncCursor",0).putBoolean("signatureHashesV4",true).commit())
        }
        if (prefs.getBoolean("pendingMigrated",false)) return
        val keys = pending().toMutableSet()
        keys.addAll(rejectedEntries + rejectedItems)
        allEntries.filter { lastPush == 0L || it.updatedAt >= lastPush }.forEach { keys.add(it.id) }
        _lists.value.forEach { (k,list) -> list.filter { lastPush == 0L || it.updatedAt >= lastPush }.forEach { keys.add("$k:${it.id}") } }
        keys.removeAll(localOnlyEntryIds + localOnlyItemKeys + abandoned())
        check(prefs.edit().putStringSet("pendingV3",keys).putBoolean("pendingMigrated",true).putLong("syncCursor",0).commit())
    }

    @Synchronized
    fun entriesToPush() = allEntries.filter { it.id !in localOnlyEntryIds && it.id in pending() }

    @Synchronized
    fun itemsToPush() = _lists.value.flatMap { (key, items) ->
        items.filter { "$key:${it.id}" !in localOnlyItemKeys && "$key:${it.id}" in pending() }.map { key to it }
    }

    // A rejection without a server copy is retryable until explicitly dismissed.
    @Synchronized
    fun abandonUpload(key:String, version:Long) {
        val entry=entriesToPush().any { it.id==key && it.updatedAt==version && key in rejectedEntries }
        val item=itemsToPush().any { (list,it)-> "$list:${it.id}"==key && it.updatedAt==version && key in rejectedItems }
        if (!entry && !item) return
        check(prefs.edit().putStringSet("pendingV3",pending()-key)
            .putStringSet("abandonedUploads",abandoned()+key)
            .putStringSet("rejectedEntries",rejectedEntries-key)
            .putStringSet("rejectedItems",rejectedItems-key).commit())
    }

    fun conflicts() = prefs.getStringSet("conflictsV3", emptySet()).orEmpty()
    @Synchronized
    fun dismissConflict(value:String) {
        val copy=JSONObject(value)
        if(copy.has("form")){
            val file=File(sigDir,"conflict-${copy.getString("id")}-${copy.getLong("updatedAt")}.png")
            if(file.exists() && !file.delete()) return
        }
        check(prefs.edit().putStringSet("conflictsV3", conflicts()-value).commit())
    }

    @Synchronized
    fun acknowledge(sent:JSONArray, rejected:JSONArray, list:Boolean, remote:JSONArray) {
        val keys=pending().toMutableSet()
        val copies=conflicts().toMutableSet()
        fun key(o:JSONObject)=if(list) o.getString("list")+":"+o.getString("id") else o.getString("id")
        val failures=(0 until rejected.length()).map { rejected.getJSONObject(it) }.associateBy { key(it) }
        for(i in 0 until sent.length()){
            val o=sent.getJSONObject(i)
            val id=o.getString("id")
            val k=key(o)
            val current=if(list) items(o.getString("list")).find{it.id==id}?.updatedAt else allEntries.find{it.id==id}?.updatedAt
            if(current!=o.getLong("updatedAt")) continue
            val failure=failures[k]
            if(failure!=null){
                val server=failure.optJSONObject("server") ?: continue
                copies.add(o.toString())
                check(prefs.edit().putStringSet("conflictsV3",HashSet(copies)).commit())
                remote.put(server)
                if(!list) {
                    signatureFile(id)?.let { it.copyTo(File(sigDir,"conflict-$id-$current.png"),overwrite=true); it.delete() }
                    sigUploaded=sigUploaded+id
                }
            }
            keys.remove(k)
        }
        check(prefs.edit().putStringSet("pendingV3",keys).commit())
    }

    @Synchronized
    fun applyRemoteEntries(remote: List<Entry>) {
        if (remote.isEmpty()) return
        val map = LinkedHashMap<String, Entry>()
        for (e in allEntries) map[e.id] = e
        var changed = false
        for (r in remote) {
            val local = map[r.id]
            if (r.id in pending() || r.id in localOnlyEntryIds) continue
            if (local == null || r.updatedAt > local.updatedAt || r.id in rejectedEntries) {
                if(local != null && r.id !in sigUploaded && signatureFile(r.id)!=null){
                    val copy=JSONObject().put("id",local.id).put("form",local.formId)
                        .put("updatedAt",local.updatedAt).put("name",local.signerName)
                        .put("v",JSONObject(local.values)).put("signaturePending",true).toString()
                    val backup=File(sigDir,"conflict-${local.id}-${local.updatedAt}.png")
                    signatureFile(r.id)!!.copyTo(backup,overwrite=true)
                    check(prefs.edit().putStringSet("conflictsV3",conflicts()+copy).commit())
                    sigUploaded=sigUploaded+r.id
                }
                if (r.id in drawnHere()) check(prefs.edit().putStringSet("drawnHere",drawnHere()-r.id).commit())
                if (r.id in abandoned()) check(prefs.edit().putStringSet("abandonedUploads",abandoned()-r.id).commit())
                map[r.id] = r
                changed = true
                if (r.deleted || r.id in sigUploaded) File(sigDir, "${r.id}.png").delete()
            }
        }
        if (changed) commitEntries(map.values.toList())
    }

    @Synchronized
    fun applyRemoteItems(remote: List<Pair<String, ManagedItem>>) {
        if (remote.isEmpty()) return
        var all = _lists.value
        var changed = false
        for ((key, r) in remote) {
            if ("$key:${r.id}" in pending() || "$key:${r.id}" in localOnlyItemKeys) continue
            val current = all[key].orEmpty()
            val local = current.firstOrNull { it.id == r.id }
            if (local == null) {
                all = all + (key to (current + r))
                changed = true
            } else if (r.updatedAt > local.updatedAt || "$key:${r.id}" in rejectedItems) {
                all = all + (key to current.map { if (it.id == r.id) r else it })
                changed = true
            }
        }
        if (changed) {
            saveLists(all)
            _lists.value = all
        }
    }

    /** Central changes win over local test edits only when the central version changes. */
    @Synchronized
    fun applyTestItems(remote: List<Pair<String, ManagedItem>>, restore: Boolean = false) {
        val versions = readVersionMap("testRemoteItems").toMutableMap()
        var all = _lists.value
        val centralKeys = remote.map { (key, item) -> "$key:${item.id}" }.toSet()
        if (restore) {
            all = all.mapValues { (key, items) -> items.filter { "$key:${it.id}" !in localOnlyItemKeys || "$key:${it.id}" in centralKeys } }
        }
        for ((key, item) in remote) {
            val k = "$key:${item.id}"
            if (restore || versions[k] != item.updatedAt) {
                val current = all[key].orEmpty()
                all = all + (key to (if (current.any { it.id == item.id }) current.map { if (it.id == item.id) item else it } else current + item))
                versions[k] = item.updatedAt
                // Downloaded configuration must not become an upload on leaving test mode.
                localOnlyItemKeys = localOnlyItemKeys + k
            }
        }
        saveLists(all)
        _lists.value = all
        if (restore) {
            localOnlyItemKeys = localOnlyItemKeys - centralKeys
            prefs.edit().remove("testRemoteItems").apply()
        } else writeVersionMap("testRemoteItems", versions)
    }

    fun signatureBytes(entryId: String): ByteArray? = signatureFile(entryId)?.readBytes()

    var signatureDownloads: Set<String>
        get() = prefs.getStringSet("signatureDownloads", emptySet()).orEmpty()
        set(value) { check(prefs.edit().putStringSet("signatureDownloads",HashSet(value)).commit()) }

    fun saveSignatureBytes(entryId: String, bytes: ByteArray) {
        val target = File(sigDir, "$entryId.png")
        val temp = File.createTempFile("sig-", ".tmp", sigDir)
        try {
            temp.outputStream().use { it.write(bytes); it.fd.sync() }
            check(prefs.edit().putStringSet("sigUploaded",sigUploaded+entryId)
                .putStringSet("drawnHere",drawnHere()-entryId).commit())
            check(temp.renameTo(target))
        } finally { temp.delete() }
    }

    // ---------- JSON ----------

    private fun loadEntries(): List<Entry> {
        if (!entriesFile.exists()) return emptyList()
        return try {
            val arr = JSONArray(entriesFile.readText())
            (0 until arr.length()).map { i ->
                val o = arr.getJSONObject(i)
                val v = o.getJSONObject("v")
                val map = LinkedHashMap<String, String>()
                for (k in v.keys()) map[k] = v.getString(k)
                val t = o.getLong("t")
                Entry(
                    o.getString("id"), o.getString("form"), t, map, o.optString("name"),
                    updatedAt = o.optLong("u", t), deleted = o.optBoolean("d", false),
                )
            }
        } catch (e: Exception) {
            // Beschaedigte Datei nicht ueberschreiben, sondern sichern.
            entriesFile.renameTo(File(dir, "entries.corrupt.${System.currentTimeMillis()}.json"))
            emptyList()
        }
    }

    private fun saveEntries(list: List<Entry>) {
        val arr = JSONArray()
        for (e in list) {
            val v = JSONObject()
            for ((k, value) in e.values) v.put(k, value)
            arr.put(
                JSONObject()
                    .put("id", e.id).put("form", e.formId).put("t", e.timeMillis)
                    .put("name", e.signerName).put("v", v).put("u", e.updatedAt).put("d", e.deleted),
            )
        }
        writeAtomic(entriesFile, arr.toString())
    }

    private fun loadLists(): Map<String, List<ManagedItem>> {
        val result = LinkedHashMap<String, List<ManagedItem>>()
        var fileExisted = false
        if (listsFile.exists()) {
            try {
                val root = JSONObject(listsFile.readText())
                for (key in root.keys()) {
                    val arr = root.getJSONArray(key)
                    result[key] = (0 until arr.length()).map { i ->
                        val o = arr.getJSONObject(i)
                        val a = o.optJSONObject("attrs")
                        val attrs = LinkedHashMap<String, String>()
                        if (a != null) for (k in a.keys()) attrs[k] = a.getString(k)
                        ManagedItem(o.getString("id"), o.getString("name"), attrs, o.optBoolean("active", true), o.optLong("u", 0L))
                    }
                }
                fileExisted = true
            } catch (e: Exception) {
                listsFile.renameTo(File(dir, "lists.corrupt.${System.currentTimeMillis()}.json"))
                result.clear()
            }
        }
        var changed = !fileExisted
        if (!result.containsKey(ListKeys.DEVICES)) { result[ListKeys.DEVICES] = Seeds.devices; changed = true }
        if (!result.containsKey(ListKeys.DRINKS)) { result[ListKeys.DRINKS] = Seeds.drinks; changed = true }
        if (!result.containsKey(ListKeys.CLEANING)) { result[ListKeys.CLEANING] = Seeds.cleaning; changed = true }
        if (!result.containsKey(ListKeys.LIGHTS)) { result[ListKeys.LIGHTS] = Seeds.lights; changed = true }

        // Migration: neue Standardaufgaben im Reinigungsplan nachtragen (an der Stelle der Vorlage).
        val cur = result[ListKeys.CLEANING]
        if (cur != null) {
            val merged = ArrayList(cur)
            for ((i, seed) in Seeds.cleaning.withIndex()) {
                if (merged.none { it.id == seed.id }) {
                    val prevId = if (i > 0) Seeds.cleaning[i - 1].id else null
                    val at = merged.indexOfFirst { it.id == prevId }
                    val fresh = seed.copy(updatedAt = System.currentTimeMillis())
                    if (at >= 0) merged.add(at + 1, fresh) else merged.add(fresh)
                }
            }
            if (merged.size != cur.size) {
                result[ListKeys.CLEANING] = merged
                changed = true
            }
        }
        // Migration: Standardtemperatur fuer bereits gespeicherte Standardgeraete nachtragen.
        val devs = result[ListKeys.DEVICES]
        if (devs != null) {
            val seedDefaults = Seeds.devices.associate { it.id to it.attr("default") }
            val migrated = devs.map { d ->
                val sd = seedDefaults[d.id]
                if (sd != null && !d.attrs.containsKey("default")) d.copy(attrs = d.attrs + ("default" to sd), updatedAt = System.currentTimeMillis()) else d
            }
            if (migrated != devs) {
                result[ListKeys.DEVICES] = migrated
                changed = true
            }
        }
        if (changed) saveLists(result)
        return result
    }

    private fun saveLists(all: Map<String, List<ManagedItem>>) {
        val root = JSONObject()
        for ((key, items) in all) {
            val arr = JSONArray()
            for (it in items) {
                val a = JSONObject()
                for ((k, v) in it.attrs) a.put(k, v)
                arr.put(JSONObject().put("id", it.id).put("name", it.name).put("active", it.active).put("attrs", a).put("u", it.updatedAt))
            }
            root.put(key, arr)
        }
        writeAtomic(listsFile, root.toString())
    }

    private fun writeAtomic(target: File, text: String) {
        val tmp = File(target.parentFile, target.name + ".tmp")
        tmp.writeText(text)
        if (!tmp.renameTo(target)) {
            target.writeText(text)
            tmp.delete()
        }
    }
}
