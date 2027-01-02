package at.noodlefun.checklist.data

import android.content.Context
import android.util.AtomicFile
import at.noodlefun.checklist.documents.*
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
class Store(context: Context, private val background:Boolean=false) {

    private val prefs = context.getSharedPreferences("checklist", Context.MODE_PRIVATE)
    private val dir: File = context.filesDir
    // The originals are the immutable baseline. Test changes go to a private overlay.
    private val journal = AtomicFile(File(dir,"test-session.json"))
    @Volatile private var session:JSONObject? = if(background) null else try {
        JSONObject(String(journal.readFully()))
    } catch (_:java.io.FileNotFoundException) { null }
    private fun overlay(j:JSONObject) = File(dir,"test-session-"+UUID.fromString(j.getString("id")))
    private var restoring=false
    private fun workingFile(name:String):File {
        if(restoring)return File(dir,name)
        val temp=session?.let { File(overlay(it),name) }
        return temp?.takeIf { it.exists() } ?: File(dir,name)
    }
    private fun target(name:String)=if(restoring) File(dir,name) else File(session?.let { overlay(it) } ?: dir,name)
    private val entriesFile get()=workingFile("entries.json")
    private val listsFile get()=workingFile("lists.json")
    private val sigDir = File(dir, "signatures").apply { mkdirs() }
    private val state=MutableStateFlow(session?.optString("phase").orEmpty())
    val testPhase=state.asStateFlow()
    val inSession get()=(background && journal.baseFile.exists()) || state.value.isNotEmpty() || permissionTestMode || pendingTestQuarantineAck
    private val app=context.applicationContext

    /** Alle Eintraege inkl. geloeschter (Markierung fuer die Synchronisierung). */
    private var allEntries: List<Entry> = loadEntries()
    private val _entries = MutableStateFlow(allEntries.filter { !it.deleted })
    val entries: StateFlow<List<Entry>> = _entries.asStateFlow()

    /** Wird nach jeder lokalen Aenderung aufgerufen (loest die Synchronisierung aus). */
    var onChange: (() -> Unit)? = null

    private val _lists = MutableStateFlow(loadLists())
    val lists: StateFlow<Map<String, List<ManagedItem>>> = _lists.asStateFlow()

    var lastName: String
        get() = session?.optString("name") ?: prefs.getString("lastName", "") ?: ""
        set(v) {
            val j=session
            if(j==null) prefs.edit().putString("lastName",v).apply()
            else persist(j.put("name",v))
        }

    // ---------- Eintraege ----------

    @Synchronized
    fun addEntry(formId: String, values: Map<String, String>, name: String, signature: Bitmap?): Entry {
        val id = UUID.randomUUID().toString()
        beforeChange(id,signature!=null)
        if (signature != null) {
            signatureTarget(id).outputStream().use { check(signature.compress(Bitmap.CompressFormat.PNG, 100, it)) }
            if(session==null) rememberLocalSignature(id)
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
        beforeChange(id,signature!=null)
        if (signature != null) {
            signatureTarget(id).outputStream().use { check(signature.compress(Bitmap.CompressFormat.PNG, 100, it)) }
            if(session==null) rememberLocalSignature(id)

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
        beforeChange(id,true)
        signatureTarget(id).delete()
        markPending(id)
        commitEntries(allEntries.map { if (it.id == id) it.copy(deleted = true, updatedAt = maxOf(now, it.updatedAt + 1)) else it })
        onChange?.invoke()
    }

    private fun signatureTarget(id:String):File {
        require('/' !in id && '\\' !in id)
        return File(session?.let { overlay(it) } ?: sigDir,"$id.png")
    }
    fun signatureFile(entryId: String): File? =
        (if(session?.getJSONObject("signatures")?.has(entryId)==true) signatureTarget(entryId)
         else File(sigDir,"$entryId.png")).takeIf { it.isFile }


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
        beforeChange("$key:${item0.id}")
        markPending("$key:${item0.id}")
        val item = item0.copy(updatedAt = maxOf(System.currentTimeMillis(), (items(key).find{it.id==item0.id}?.updatedAt ?: 0L)+1))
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
        beforeChange("$key:$id")
        markPending("$key:$id")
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

    internal data class Review(
        val key:String, val category:String, val title:String, val details:String,
        val owner:String, val entry:Entry?=null, val item:ManagedItem?=null,
        val pdf:File?=null, val signature:String="", val canRelease:Boolean=false,
        val canDiscard:Boolean=false, val note:String=""
    )

    private fun reviewReports()=prefs.getStringSet("testReviewReports",emptySet()).orEmpty()
    private fun reviewDir(key:String):File? {
        if(!key.startsWith("review:"))return null
        val batch=key.substringAfter(':').substringBefore(':')
        require(Regex("[a-f0-9-]{36}-[0-9]+").matches(batch))
        return File(dir,"review-$batch")
    }
    private fun reviewTarget(key:String)=if(key.startsWith("review:")) key.split(':',limit=3)[2] else key
    private fun rows(file:File,key:String?):JSONArray {
        if(!file.exists())return JSONArray()
        if(key==null)return JSONArray(file.readText())
        val root=JSONObject(file.readText())
        // JSONObject.accumulate stores a single item as an object, multiple as an array.
        return when(val group=root.opt(key)){
            null -> JSONArray()
            is JSONObject -> JSONArray().put(group)
            is JSONArray -> group
            else -> error("Invalid review group")
        }
    }
    private fun fields(o:JSONObject)=o.keys().asSequence().associateWith { o.getString(it) }
    private fun findRow(array:JSONArray,id:String)=(0 until array.length()).map { array.getJSONObject(it) }
        .singleOrNull { it.getString("id")==id }

    private fun reviewRow(key:String,report:Boolean):Review {
        val owner=ownerFor(this)
        val blocked=Review(key,"Hinweise · 提示","Geschützt · 已保护","Keine Berechtigung · 权限不足",owner)
        if(report){
            val name=key.substringBefore('\n')
            if(!Regex("""\d{4}-\d{2}_[a-z_]{3,40}\.pdf""").matches(name) ||
                name.substringAfter('_').removeSuffix(".pdf") !in permissionVisibleForms)return blocked
            val file=File(at.noodlefun.checklist.pdf.Archive.autoDir(app),name)
            val intact=file.isFile && shaFile(file)==key.substringAfter('\n')
            return Review(key,"PDF · 月报",name,if(intact)fmtDateTime(file.lastModified()) else "Datei fehlt oder geändert · 原件缺失或已变化",
                owner,pdf=file.takeIf { intact },canRelease=intact && permissionCanFill,
                canDiscard=intact && permissionCanEdit && key !in archiveUploaded)
        }
        val folder=reviewDir(key)
        val target=reviewTarget(key)
        val id=target.substringAfter(':')
        require(id.isNotBlank() && '/' !in id && '\\' !in id)
        val missing=blocked.copy(title="Lokale Markierung · 旧标记",details="Kein eindeutiges Original · 找不到唯一原件，保留待核对")
        val occupied=folder!=null && (target in reviewKeys || target in localOnlyEntryIds ||
            target in localOnlyItemKeys || target in pending() || target in abandoned())
        val collision="Gleiche ID vorhanden · 已有同 ID 数据，不能覆盖"
        val deleted="Löschvermerk · 删除标记不可上传"
        if(':' in target){
            val group=target.substringBefore(':')
            val current=items(group).singleOrNull { it.id==id }
            val item=if(folder==null)current else findRow(rows(File(folder,"lists.json"),group),id)?.let {
                ManagedItem(id,it.getString("name"),fields(it.getJSONObject("attrs")),it.getBoolean("active"),it.getLong("u"))
            }
            if(item==null)return missing
            val reason=when {
                item.attr("deleted")=="1" -> deleted
                occupied || (folder!=null && current!=null) -> collision
                else -> ""
            }
            val details=listOf(group,fmtDateTime(item.updatedAt),if(item.active)"Aktiv · 启用" else "Inaktiv · 停用")+
                item.attrs.map { it.key+" · "+it.value }
            return Review(key,"Listen · 列表",item.name,details.joinToString("\n"),owner,item=item,
                canRelease=permissionCanManageForms && reason.isEmpty(),canDiscard=permissionCanManageForms,note=reason)
        }
        val current=allEntries.singleOrNull { it.id==id }
        val entry=if(folder==null)current else findRow(rows(File(folder,"entries.json"),null),id)?.let {
            Entry(id,it.getString("form"),it.getLong("t"),fields(it.getJSONObject("v")),
                it.optString("name"),it.getLong("u"),it.optBoolean("d"))
        }
        if(entry==null)return missing
        if(entry.formId !in permissionVisibleForms)return blocked
        val sig=File(folder ?: sigDir,"$id.png")
        val reason=when {
            entry.deleted -> deleted
            occupied || (folder!=null && (current!=null || signatureFile(id)!=null)) -> collision
            else -> ""
        }
        val title=Forms.all.find { it.id==entry.formId }?.let { it.de+" · "+it.zh } ?: entry.formId
        val lines=runCatching { Logic.describe(entry,lists.value) }.getOrDefault(emptyList())
        val details=buildString {
            appendLine(fmtDateTime(entry.timeMillis)+" · "+entry.signerName)
            if(lines.isNotEmpty())appendLine(lines.joinToString("\n"))
            entry.values.filterKeys { !it.startsWith("_") }.forEach { (k,v)->appendLine("$k · $v") }
            if(sig.isFile)appendLine("Unterschrift vorhanden · 有签名")
        }
        return Review(key,"Einträge · 记录",title,details.trim(),owner,entry=entry,
            signature=if(sig.isFile)shaFile(sig) else "",
            canRelease=reason.isEmpty() && permissionCanFill,canDiscard=permissionCanEdit,note=reason)
    }

    @Synchronized
    internal fun reviewData():List<Review> {
        if(inSession || activationPending || !syncConfigured || !permissionCanView)return emptyList()
        fun load(key:String,report:Boolean)=runCatching { reviewRow(key,report) }.getOrElse {
            Review(key,"Hinweise · 提示","Lesefehler · 无法读取","Geschützt · 已保留原件",ownerFor(this))
        }
        return ((reviewKeys+localOnlyEntryIds+localOnlyItemKeys).map { load(it,false) }+
            reviewReports().map { load(it,true) }).sortedWith(compareBy({it.category},{it.title},{it.key}))
    }

    private fun removeCopy(folder:File,target:String){
        val group=target.substringBefore(':').takeIf { ':' in target }
        val file=File(folder,if(group==null)"entries.json" else "lists.json")
        val old=rows(file,group)
        val kept=JSONArray()
        for(i in 0 until old.length()){
            val row=old.getJSONObject(i)
            if(row.getString("id")!=target.substringAfter(':'))kept.put(row)
        }
        if(group==null){
            writeAtomic(file,kept.toString())
            val sig=File(folder,"$target.png")
            check(!sig.exists() || sig.delete())
        }else writeAtomic(file,JSONObject(file.readText()).put(group,kept).toString())
    }

    // Never call deleteEntry/deleteItem here: they generate server tombstones.
    @Synchronized
    internal fun resolveReviews(selection:List<Review>,release:Boolean) {
        require(selection.isNotEmpty())
        if(release)check(selection.map { reviewTarget(it.key) }.distinct().size==selection.size)
        val current=reviewData().associateBy { it.key }
        check(selection.all { current[it.key]==it && (if(release)it.canRelease else it.canDiscard) })
        for(row in selection){
            check(!inSession && !activationPending && row.owner==ownerFor(this))
            val key=row.key
            val pdf=row.pdf
            if(pdf!=null){
                check(shaFile(pdf)==key.substringAfter('\n'))
                if(!release)check(pdf.delete())
                check(prefs.edit().putStringSet("testReviewReports",reviewReports()-key).commit())
                continue
            }
            val folder=reviewDir(key)
            val target=reviewTarget(key)
            val group=target.substringBefore(':')
            val e=row.entry
            val item=row.item
            val edit=prefs.edit()
            if(folder!=null && release){
                // Protect an imported copy until its original ID is safely queued.
                check(!isLocalOnlyEntry(target) && target !in localOnlyItemKeys && target !in pending())
                hold(setOf(target))
                if(e!=null){
                    check(allEntries.none { it.id==target } && signatureFile(target)==null)
                    if(row.signature.isNotEmpty()){
                        val file=File(folder,"$target.png")
                        check(shaFile(file)==row.signature)
                        file.copyTo(File(sigDir,file.name))
                        rememberLocalSignature(target)
                    }
                    commitEntries(allEntries+e)
                }else if(item!=null){
                    check(items(group).none { it.id==item.id })
                    val updated=_lists.value+(group to (items(group)+item))
                    saveLists(updated)
                    _lists.value=updated
                }
            }
            if(folder!=null)removeCopy(folder,target)
            if(folder==null && !release){
                if(e!=null){
                    commitEntries(allEntries.filterNot { it.id==target })
                    val f=signatureFile(target)
                    if(f!=null)check(f.delete())
                    edit.putStringSet("drawnHere",drawnHere()-target)
                        .putStringSet("sigUploaded",sigUploaded-target)
                        .putStringSet("signatureDownloads",signatureDownloads.filterNot { it.startsWith("$target|") }.toSet())
                }else if(item!=null){
                    val updated=_lists.value+(group to items(group).filterNot { it.id==item.id })
                    saveLists(updated)
                    _lists.value=updated
                }
                edit.putLong("syncCursor",0L)
                    .putStringSet("rejectedEntries",rejectedEntries-target)
                    .putStringSet("rejectedItems",rejectedItems-target)
            }
            if(folder==null || release){
                edit.putStringSet("pendingV3",if(release)pending()+target else pending()-target)
                    .putStringSet("abandonedUploads",abandoned()-target)
                    .putStringSet("localOnlyEntryIds",localOnlyEntryIds-target)
                    .putStringSet("localOnlyItemKeys",localOnlyItemKeys-target)
                    .putStringSet("testReview",reviewKeys-key-target)
            }else edit.putStringSet("testReview",reviewKeys-key)
            check(edit.commit())
        }
    }

    private val reviewKeys get()=prefs.getStringSet("testReview",emptySet()).orEmpty()
    val reviewCount get()=(reviewKeys + localOnlyEntryIds + localOnlyItemKeys).size +
        prefs.getStringSet("testReviewReports",emptySet()).orEmpty().size
    fun isLocalOnlyEntry(id:String)=id in localOnlyEntryIds || id in reviewKeys
    val testSessionId get()=session?.getString("id")
    fun requireSameOwner() {
        val j=session ?: return
        check(j.getString("owner")==ownerFor(this)) { "Testgerät geändert · 设备身份已变化，测试会话保留待核对" }
    }
    fun exportDirectory(normal:File):File {
        val id=testSessionId ?: return normal
        return File(normal,"isolated/$id/"+UUID.randomUUID()).apply { check(mkdirs()) }
    }
    val formalCutoff get()=lastPush
    fun canSyncReport(key:String)=key !in prefs.getStringSet("testReviewReports",emptySet()).orEmpty()
    fun hasRelease(owner:String)=prefs.getString("releaseOwner",null)==owner
    val releaseId get()=prefs.getString("lastRelease","").orEmpty()
    fun needsDocumentReview(owner:String,created:Long,destination:String,current:String):Boolean {
        if(!hasRelease(owner) || created>prefs.getLong("releasedAt",0))return false
        return created<=0 || created>=prefs.getLong("releaseCutoff",0) || destination!=current
    }

    private fun persist(j:JSONObject) {
        journal.writeJson(j)
        check(JSONObject(String(journal.readFully())).getString("phase")==j.getString("phase"))
        session=j
        state.value=j.getString("phase")
    }

    private fun hold(keys:Set<String>) {
        if(keys.isNotEmpty())check(prefs.edit().putStringSet("testReview",reviewKeys+keys).commit())
    }

    // Only the last confirmed formal sync provides a lower bound for offline changes.
    private fun freezePendingLocalData() {
        val cutoff=formalCutoff
        val uncertain=allEntries.filter { (cutoff<=0 || it.updatedAt>=cutoff) && it.id in pending() }.map { it.id } +
            _lists.value.flatMap { (k,list)->list.filter { (cutoff<=0 || it.updatedAt>=cutoff) && "$k:${it.id}" in pending() }
                .map { "$k:${it.id}" } }
        hold(uncertain.toSet())
    }

    @Synchronized
    fun beginTestMode() {
        val j=session
        if(j!=null) {
            check(j.getString("phase")!="CLEANING")
            check(j.getString("owner")==ownerFor(this))
            if(j.getString("phase")!="ACTIVE"){
                retainUncertain(j)
                persist(JSONObject(j.toString()).put("phase","ACTIVE")
                    .put("uncertain",JSONObject()).put("round",j.optInt("round")+1))
            }
        } else {
            openSession("ACTIVE",false)
        }
        check(prefs.edit().putBoolean("permissionTestMode",true).putBoolean("pendingTestQuarantineAck",false).commit())
    }

    private fun openSession(phase:String, legacy:Boolean) {
        val id=UUID.randomUUID().toString()
        val j=JSONObject().put("id",id).put("phase",phase).put("owner",ownerFor(this))
            .put("name",lastName).put("legacy",legacy).put("cutoff",formalCutoff)
            .put("signatures",JSONObject()).put("versions",JSONObject()).put("changes",JSONObject())
            .put("uncertain",JSONObject())
        check(overlay(j).mkdirs())
        if(legacy){
            // Older versions could generate mixed monthly reports. Retain the files
            // and keep suspect versions out of uploads, without inventing receipts.
            val disputed=at.noodlefun.checklist.pdf.Archive.listAuto(app)
                .filter { it.lastModified()>=formalCutoff }
                .map { it.name+"\n"+shaFile(it) }.toSet()-archiveUploaded
            val held=prefs.getStringSet("testReviewReports",emptySet()).orEmpty()
            check(prefs.edit().putStringSet("testReviewReports",held+disputed).commit())
        }
        if(!legacy && !permissionTestMode && !pendingTestQuarantineAck)migratePending()
        freezePendingLocalData()
        persist(j)
    }

    @Synchronized
    fun waitForRelease() {
        val j=session
        if(j==null) openSession("WAIT_ACK",false)
        else if(j.getString("phase")!="CLEANING")persist(JSONObject(j.toString()).put("phase","WAIT_ACK"))
        check(prefs.edit().putBoolean("pendingTestQuarantineAck",true).commit())
    }

    private fun beforeChange(key:String, signature:Boolean=false) {
        val j=session ?: return
        val phase=j.getString("phase")
        j.getJSONObject("changes").put(key,true)
        if(phase!="ACTIVE")j.getJSONObject("uncertain").put(key,true)
        check(overlay(j).isDirectory || overlay(j).mkdirs())
        if(signature){
            require('/' !in key && '\\' !in key)
            j.getJSONObject("signatures").put(key,true)
        }
        persist(j)
    }

    private fun mergeLists(base:Map<String,List<ManagedItem>>, remote:List<Pair<String,ManagedItem>>, protectedKeys:Set<String>):Map<String,List<ManagedItem>> {
        val all=base.toMutableMap()
        for((k,item) in remote) {
            if("$k:${item.id}" in protectedKeys)continue
            val list=all[k].orEmpty()
            all[k]=if(list.any { it.id==item.id })list.map { if(it.id==item.id)item else it } else list+item
        }
        return all
    }

    @Synchronized
    fun released(remote:List<Pair<String,ManagedItem>>) {
        val j=session ?: return
        check(j.getString("phase")=="WAIT_ACK" && j.getString("owner")==ownerFor(this))
        val ack=JSONArray()
        for((k,item) in remote)ack.put(JSONObject().put("key",k).put("id",item.id)
            .put("name",item.name).put("attrs",JSONObject(item.attrs)).put("active",item.active).put("u",item.updatedAt))
        persist(JSONObject(j.toString()).put("ack",ack).put("phase","CLEANING"))
        resumeCleanup()
    }

    // Protect ambiguous writes separately, before discarding the test overlay.
    private fun retainUncertain(j:JSONObject) {
        val uncertain=j.getJSONObject("uncertain").keys().asSequence().toSet()
        if(uncertain.isEmpty())return
        val batch=j.getString("id")+"-"+j.optInt("round")
        val dest=File(dir,"review-"+batch).apply { mkdirs() }
        val root=overlay(j)
        val rows=File(root,"entries.json")
        if(rows.exists()){
            val arr=JSONArray(rows.readText())
            val kept=JSONArray()
            for(i in 0 until arr.length()){
                val e=arr.getJSONObject(i)
                if(e.getString("id") in uncertain)kept.put(e)
            }
            writeAtomic(File(dest,"entries.json"),kept.toString())
        }
        val lists=File(root,"lists.json")
        if(lists.exists()){
            val obj=JSONObject(lists.readText())
            val kept=JSONObject()
            for(k in obj.keys()){
                val arr=obj.getJSONArray(k)
                for(i in 0 until arr.length()){
                    val row=arr.getJSONObject(i)
                    if(k+":"+row.getString("id") in uncertain)kept.accumulate(k,row)
                }
            }
            writeAtomic(File(dest,"lists.json"),kept.toString())
        }
        for(id in j.getJSONObject("signatures").keys())if(id in uncertain){
            val f=File(root,"$id.png")
            if(f.isFile){
                val out=AtomicFile(File(dest,f.name))
                val stream=out.startWrite()
                try {
                    f.inputStream().use { it.copyTo(stream) }
                    out.finishWrite(stream)
                } catch(e:Exception){ out.failWrite(stream);throw e }
                check(shaFile(f)==shaFile(out.baseFile))
            }
        }
        hold(uncertain.map { "review:"+batch+":"+it }.toSet())
    }

    @Synchronized
    fun resumeCleanup() {
        val j=session ?: return
        if(j.getString("phase")!="CLEANING")return
        requireSameOwner()
        val ack=j.getJSONArray("ack")
        val remote=(0 until ack.length()).map { i ->
            val o=ack.getJSONObject(i)
            val a=o.getJSONObject("attrs")
            o.getString("key") to ManagedItem(o.getString("id"),o.getString("name"),
                a.keys().asSequence().associateWith { a.getString(it) },o.getBoolean("active"),o.getLong("u"))
        }
        retainUncertain(j)
        // Keep the journal until all durable writes succeed. The formal files have
        // never received changes made through the session.
        restoring=true
        try {
            var entries=loadEntries()
            var lists=loadLists()
            if(j.optBoolean("legacy") && prefs.getString("lastRelease",null)!=j.getString("id")){
                val old=readVersionMap("testBaselineEntries")
                val items=readVersionMap("testBaselineItems")
                val central=remote.map { (k,r)->"$k:${r.id}" }.toSet()+readVersionMap("testRemoteItems").keys
                val changed=mutableSetOf<String>()
                val known=old.isNotEmpty() || prefs.getString("testBaselineEntries",null)=="{}"
                val fresh=entries.filter { known && it.id in localOnlyEntryIds && it.id !in old && it.id !in pending() && it.id !in reviewKeys }.map { it.id }.toSet()
                for(e in entries)if(e.id !in fresh && old[e.id]!=e.updatedAt)changed.add(e.id)
                lists=lists.mapValues { (k,rows)->rows.filter { r->
                    val key="$k:${r.id}"
                    val remove=items.isNotEmpty() && key in localOnlyItemKeys && key !in items && key !in central && key !in pending() && key !in reviewKeys
                    if(!remove && items[key]!=r.updatedAt && key !in central)changed.add(key)
                    !remove
                } }
                hold(changed)
                if(fresh.isNotEmpty()){
                    for(id in fresh)if(runCatching { UUID.fromString(id) }.isSuccess){
                        val f=File(sigDir,"$id.png")
                        check(!f.exists() || f.delete())
                    }
                    entries=entries.filterNot { it.id in fresh }
                    saveEntries(entries)
                }
                if(fresh.isNotEmpty())check(prefs.edit()
                    .putStringSet("localOnlyEntryIds",localOnlyEntryIds-fresh)
                    .putStringSet("drawnHere",drawnHere()-fresh).commit())

            }
            val merged=mergeLists(lists,remote,pending()+abandoned()+localOnlyItemKeys+reviewKeys)
            saveLists(merged)
            val root=overlay(j)
            val draft=j.optString("draft")
            if(draft.matches(Regex("test-[a-f0-9]{64}"))){
                val queue=DocumentQueue(app)
                val file=queue.pendingDraft(draft)
                if(file!=null && shaFile(file)==j.optString("draftHash"))queue.discardDraft(draft)
            }
            check(!root.exists() || root.deleteRecursively())
            check(prefs.edit().remove("testBaselineEntries").remove("testBaselineItems").remove("testRemoteItems")
                .putBoolean("permissionTestMode",false).putBoolean("pendingTestQuarantineAck",false)
                .putLong("syncCursor",0L).putString("lastRelease",j.getString("id"))
                .putString("releaseOwner",j.getString("owner")).putLong("releaseCutoff",j.getLong("cutoff"))
                .putLong("releasedAt",System.currentTimeMillis()).commit())
            journal.delete()
            check(!journal.baseFile.exists())
            session=null
            allEntries=entries
            _entries.value=entries.filterNot { it.deleted }
            _lists.value=merged
            state.value=""
        } finally { restoring=false }
    }

    @Synchronized
    fun noteDraft(owner:String,hash:String) {
        val j=session ?: return
        if(state.value=="ACTIVE" && owner=="test-"+j.getString("owner"))
            persist(j.put("draft",owner).put("draftHash",hash))
    }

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
        if(inSession)return
        check(prefs.edit().remove("syncCursor").remove("lastPush").remove("pendingV3")
            .remove("pendingMigrated").remove("rejectedEntries").remove("rejectedItems")
            .remove("signatureDownloads").remove("archiveUploaded")
            .putStringSet("sigUploaded",sigUploaded-drawnHere()).commit())
    }

    @Synchronized
    fun resetSync() {
        if (session!=null && state.value!="CLEANING") waitForRelease()
        restartSyncState()
        prefs.edit().remove("syncUrl").remove("syncToken").remove("syncCursor").remove("lastPush")
            .remove("activationPending").remove("activationDeviceId").remove("lastSyncAt").apply()
    }

    private fun abandoned() = prefs.getStringSet("abandonedUploads", emptySet()).orEmpty()
    fun pendingEntry(id:String) = id in pending() || id in abandoned()
    private fun pending() = prefs.getStringSet("pendingV3", emptySet()).orEmpty()
    private fun markPending(key: String) {
        if(session!=null)return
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
    fun entriesToPush() = allEntries.filter { !isLocalOnlyEntry(it.id) && it.id in pending() }

    @Synchronized
    fun itemsToPush() = _lists.value.flatMap { (key, items) ->
        items.filter { "$key:${it.id}" !in reviewKeys && "$key:${it.id}" !in localOnlyItemKeys && "$key:${it.id}" in pending() }.map { key to it }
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
            if (r.id in pending() || isLocalOnlyEntry(r.id)) continue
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
            if ("$key:${r.id}" in pending() || "$key:${r.id}" in reviewKeys || "$key:${r.id}" in localOnlyItemKeys) continue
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
    fun applyTestItems(remote: List<Pair<String, ManagedItem>>) {
        val j=session ?: return
        val versions=j.getJSONObject("versions")
        val changes=remote.filter { (k,it) -> !j.getJSONObject("uncertain").has("$k:${it.id}") && versions.optLong("$k:${it.id}",-1)!=it.updatedAt }
        if(changes.isEmpty())return
        persist(j.put("listWrite",true))
        val updated=mergeLists(_lists.value,changes,emptySet())
        saveLists(updated)
        _lists.value=updated
        changes.forEach { (k,it)->versions.put("$k:${it.id}",it.updatedAt) }
        persist(j.put("listWrite",false))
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
            if(session!=null || background) throw e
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
        writeAtomic(target("entries.json"), arr.toString())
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
                if(session!=null || background) throw e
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
        if (changed && !background && !restoring && session==null && !permissionTestMode && !pendingTestQuarantineAck) saveLists(result)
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
        writeAtomic(target("lists.json"), root.toString())
    }

    private fun writeAtomic(target: File, text: String) {
        val tmp = File(target.parentFile, target.name + ".tmp")
        tmp.outputStream().use { it.write(text.toByteArray()); it.fd.sync() }
        check(tmp.renameTo(target))
    }
    init {
        if(!background){
            if(session==null && (permissionTestMode || pendingTestQuarantineAck))
                openSession(if(pendingTestQuarantineAck)"WAIT_ACK" else "ACTIVE",true)
            when(state.value){
                "CLEANING" -> runCatching { resumeCleanup() }
                "WAIT_ACK" -> pendingTestQuarantineAck=true
                "ACTIVE" -> {
                    permissionTestMode=true
                    pendingTestQuarantineAck=false
                }
            }
        }
    }

}
