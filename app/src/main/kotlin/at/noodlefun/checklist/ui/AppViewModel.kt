package at.noodlefun.checklist.ui

import android.app.Application
import android.graphics.Bitmap
import android.widget.Toast
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshots.SnapshotStateMap
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import at.noodlefun.checklist.data.Entry
import at.noodlefun.checklist.data.ManagedItem
import at.noodlefun.checklist.data.DateRange
import at.noodlefun.checklist.data.Store
import at.noodlefun.checklist.pdf.Archive
import at.noodlefun.checklist.pdf.Reports
import at.noodlefun.checklist.sync.SyncManager
import at.noodlefun.checklist.data.fmtDateTime
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

sealed interface Route {
    data object Home : Route
    data class Form(val id: String) : Route
    data object PestInfo : Route
    data class History(val formId: String) : Route
    data class Export(val moduleId: String? = null) : Route
    data class Module(val id: String) : Route
    data class ModuleSettings(val id: String) : Route
    data object ModuleVisibility : Route
    data object Settings : Route
    data class ListEdit(val key: String, val freqFilter: String? = null) : Route
    data object Info : Route
    data class Archive(val moduleId: String? = null) : Route
    data object Sync : Route
}

/** Entwurf eines Formulars: bleibt erhalten, bis gespeichert wird. Leere Werte werden entfernt. */
class FormDraft(private val map: SnapshotStateMap<String, String>, private val prefix: String) {
    operator fun get(key: String): String = map[prefix + key] ?: ""

    operator fun set(key: String, value: String) {
        if (value.isEmpty()) map.remove(prefix + key) else map[prefix + key] = value
    }

    fun values(): Map<String, String> {
        val out = LinkedHashMap<String, String>()
        for ((k, v) in map.entries.toList()) {
            if (k.startsWith(prefix) && v.isNotBlank()) out[k.removePrefix(prefix)] = v
        }
        return out
    }

    /** Entfernt alle Werte, deren Schluessel mit [p] beginnt. */
    fun removePrefix(p: String) {
        for (k in map.keys.toList()) if (k.startsWith(prefix + p)) map.remove(k)
    }

    fun clear() {
        for (k in map.keys.toList()) if (k.startsWith(prefix)) map.remove(k)
    }
}

class AppViewModel(application: Application) : AndroidViewModel(application) {

    val store = Store(application)
    val entries: StateFlow<List<Entry>> get() = store.entries
    val lists: StateFlow<Map<String, List<ManagedItem>>> get() = store.lists

    // ---------- Synchronisierung (Backend) ----------

    private val syncManager = SyncManager(application, store)
    var paired: Boolean by mutableStateOf(store.syncConfigured && !store.activationPending)
        private set
    var pendingApproval by mutableStateOf(store.activationPending)
        private set
    var testMode: Boolean by mutableStateOf(store.inSession)
        private set
    var syncBusy by mutableStateOf(false)
        private set
    var syncStatus by mutableStateOf("")
        private set
    private var syncJob: Job? = null
    private var lastSyncAttempt = 0L

    init {
        store.onChange = { syncSoon() }
    }

    /** Kurz nach einer Aenderung automatisch abgleichen. */
    fun syncSoon() {
        if (!store.syncConfigured || store.activationPending) return
        syncJob?.cancel()
        syncJob = viewModelScope.launch {
            delay(3000)
            runSync()
        }
    }

    /** Beim Oeffnen der App, hoechstens alle 5 Minuten. */
    fun syncIfDue() {
        if (!store.syncConfigured) return
        if (System.currentTimeMillis() - lastSyncAttempt < 5 * 60_000L) return
        viewModelScope.launch { runSync() }
    }

    fun uploadAbandoned() {
        syncStatus="Lokal behalten · 已保留本地内容"
    }

    var reviewBusy by mutableStateOf(false)
        private set

    internal fun resolveReviews(rows:List<Store.Review>,release:Boolean,done:(Boolean)->Unit) {
        if(syncBusy || reviewBusy || store.inSession || !paired || rows.isEmpty())return
        reviewBusy=true
        syncBusy=true
        viewModelScope.launch {
            var ok=false
            try {
                withContext(Dispatchers.IO){ store.resolveReviews(rows,release) }
                ok=true
            } catch(e:CancellationException){throw e}
            catch(_:Exception){ /* Keep unresolved rows for a fresh review. */ }
            finally {
                archiveTick++
                syncBusy=false
                reviewBusy=false
                done(ok)
            }
            if(ok && release)syncSoon()
        }
    }

    fun syncNowManual() {
        viewModelScope.launch { runSync(true) }
    }

    private suspend fun runSync(urgentDocs:Boolean=false) {
        if (syncBusy || !store.syncConfigured || store.activationPending) return
        syncBusy = true
        lastSyncAttempt = System.currentTimeMillis()
        val previousSession=store.testSessionId
        val previousRelease=store.releaseId
        try {
            val r = syncManager.syncNow()
            syncStatus = if(r.rejected+r.archiveConflicts+r.signatureUploads+r.signatureDownloads>0) {
                "Ausstehend · 待处理  ${r.rejected} Konflikte / 冲突 · ${r.archiveConflicts} PDF" +
                    "\nUnterschriften · 签名 ↑ ${r.signatureUploads} ↓ ${r.signatureDownloads}"
            } else "Synchronisiert ✓ ${fmtDateTime(System.currentTimeMillis())} · ↑${r.pushedEntries} ↓${r.pulledEntries}"
            archiveTick++
            at.noodlefun.checklist.documents.DocumentUploadWorker.schedule(getApplication(),urgentDocs)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            android.util.Log.e("Checkliste", "Sync-Fehler", e)
            if (!store.syncConfigured) paired = false
            syncStatus = "Fehler: " + (e.message ?: e.javaClass.simpleName)
        } finally {
            if(previousSession!=store.testSessionId || previousRelease!=store.releaseId){
                editingId=null
                editingForm=null
                clearPdf()
                if(!store.inSession){
                    testDrafts.clear()
                    checkArchive()
                    syncSoon()
                }
            }
            testMode = store.inSession
            syncBusy = false
        }
    }

    fun activateDevice(serverUrl: String, email: String, deviceName: String) {
        viewModelScope.launch {
            syncBusy = true
            try {
                syncManager.activate(serverUrl, email, deviceName)
                pendingApproval=store.activationPending
                paired=!pendingApproval
                syncStatus=if(pendingApproval)"Wartet auf Freigabe · 等待管理员授权" else "Aktiviert ✓ · 激活成功"
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                syncStatus = "Fehler: " + (e.message ?: e.javaClass.simpleName)
            } finally {
                testMode = store.inSession
                syncBusy = false
            }
            if (paired) runSync(true)
        }
    }

    fun checkApproval(){
        if(syncBusy||!pendingApproval)return
        viewModelScope.launch {
            syncBusy=true
            try {
                paired=syncManager.checkActivation()
                syncStatus=if(paired)"Aktiviert ✓ · 激活成功" else "Wartet auf Freigabe · 等待管理员授权"
            }catch(e:CancellationException){throw e}
            catch(e:Exception){syncStatus=e.message.orEmpty()}
            finally{pendingApproval=store.activationPending;testMode=store.inSession;syncBusy=false}
            if(paired)runSync(true)
        }
    }
    fun unpair() {
        store.resetSync()
        paired = false
        pendingApproval=false
        syncStatus = "Nicht aktiviert · 尚未激活"
    }

    // ---------- Ausgeblendete Kacheln ----------

    var hiddenModules: Set<String> by mutableStateOf(store.hiddenModules)
        private set

    fun setModuleVisible(id: String, visible: Boolean) {
        hiddenModules = if (visible) hiddenModules - id else hiddenModules + id
        store.hiddenModules = hiddenModules
    }

    // ---------- Navigation ----------

    var route: Route by mutableStateOf(Route.Home)
        private set
    private val stack = ArrayList<Route>()

    fun go(r: Route) {
        if (!store.permissionCanView) { toast("没有查看权限 · Keine Leseberechtigung"); return }
        if (r is Route.Form && r.id !in store.permissionVisibleForms) { toast("此表格未获授权 · Formular nicht freigegeben"); return }
        if (r is Route.History && r.formId !in store.permissionVisibleForms) { toast("此表格未获授权 · Formular nicht freigegeben"); return }
        stack.add(route)
        route = r
    }

    fun back() {
        if (editingId != null && route is Route.Form) cancelEdit()
        route = if (stack.isNotEmpty()) stack.removeAt(stack.size - 1) else Route.Home
    }

    fun goHome() {
        cancelEdit()
        stack.clear()
        route = Route.Home
    }

    val canGoBack: Boolean get() = route != Route.Home

    // ---------- Entwuerfe ----------

    private val draftMap = mutableStateMapOf<String, String>()
    private val testDrafts = mutableStateMapOf<String,String>()
    fun draft(formId: String): FormDraft = FormDraft(if(store.inSession)testDrafts else draftMap, "$formId|")

    // ---------- Bearbeiten ----------

    var editingId: String? by mutableStateOf(null)
        private set
    private var editingForm: String? = null

    fun isEditing(formId: String): Boolean = editingId != null && editingForm == formId

    /** Laedt einen vorhandenen Eintrag in das Formular zum Aendern. */
    fun beginEdit(e: Entry) {
        val d = draft(e.formId)
        d.clear()
        for ((k, v) in e.values) if (!k.startsWith("_")) d[k] = v
        editingId = e.id
        editingForm = e.formId
        go(Route.Form(e.formId))
    }

    fun cancelEdit() {
        val f = editingForm
        if (editingId != null && f != null) draft(f).clear()
        editingId = null
        editingForm = null
    }

    // ---------- Speichern ----------

    val lastName: String get() = store.lastName

    /** Die zuletzt verwendeten Namen (neueste zuerst, max. 10). */
    fun recentNames(): List<String> =
        store.entries.value.sortedByDescending { it.timeMillis }
            .map { it.signerName }.filter { it.isNotBlank() }.distinct().take(10)

    fun submit(formId: String, values: Map<String, String>, name: String, signature: Bitmap) {
        if (formId !in store.permissionVisibleForms || (!store.permissionCanFill && editingId == null) || (editingId != null && !store.permissionCanEdit)) {
            toast("当前邮箱没有此操作权限 · Keine Berechtigung für diese Aktion"); return
        }
        val id = editingId
        if (id != null && editingForm == formId) {
            store.updateEntry(id, values, name, signature)
            editingId = null
            editingForm = null
            toast("Änderung gespeichert ✓ · 修改已保存")
        } else {
            store.addEntry(formId, values, name, signature)
            toast("Gespeichert ✓ · 已保存")
        }
        draft(formId).clear()
    }

    fun deleteEntry(id: String) = store.deleteEntry(id)

    fun toast(msg: String) {
        Toast.makeText(getApplication<Application>(), msg, Toast.LENGTH_LONG).show()
    }


    // ---------- PDF ----------

    var pdfBusy by mutableStateOf(false)
        private set
    var pdfFiles: List<File> by mutableStateOf(emptyList())
        private set
    var pdfError: String? by mutableStateOf(null)
        private set

    fun clearPdf() {
        pdfFiles = emptyList()
        pdfError = null
    }

    /** Wird erhoeht, wenn sich PDF-Listen aendern (Archiv-Ansicht aktualisiert sich). */
    var archiveTick by mutableStateOf(0)
        private set

    private var archiving = false

    /**
     * Erstellt PDFs fuer die gewaehlten Formulare: [combined] = ein gemeinsames PDF,
     * sonst je Formular ein eigenes PDF.
     */
    fun createPdfs(formIds: List<String>, range: DateRange, combined: Boolean) {
        if (pdfBusy || formIds.isEmpty()) return
        pdfBusy = true
        pdfFiles = emptyList()
        pdfError = null
        val app = getApplication<Application>()
        val outs = ArrayList<java.io.File>()
        viewModelScope.launch {
            try {
                val session=store.testSessionId
                val files = withContext(Dispatchers.Default) {
                    synchronized(store) {
                        check(store.testSessionId==session)
                        val dir=store.exportDirectory(Archive.manualDir(app))
                        if (combined && formIds.size > 1) {
                            val out = java.io.File(dir, Reports.combinedFileName(range.tag))
                            outs.add(out)
                            listOf(Reports.createMulti(app, store, formIds, range, out))
                        } else {
                            formIds.map { id ->
                                val out = java.io.File(dir, Reports.manualFileName(id, range.tag))
                                outs.add(out)
                                Reports.create(app, store, id, range, out)
                            }
                        }
                    }
                }
                if(store.testSessionId!=session)return@launch
                pdfFiles = files
                archiveTick++
                toast("PDF erstellt ✓ · PDF已生成")
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                outs.forEach { it.delete() }
                android.util.Log.e("Checkliste", "PDF-Fehler", e)
                pdfError = e.javaClass.simpleName + ": " + (e.message ?: "") + "\n" +
                    e.stackTrace.take(4).joinToString("\n") { "  at " + it.fileName + ":" + it.lineNumber }
                toast("PDF-Fehler · PDF生成失败")
            } finally { pdfBusy=false }
        }
    }

    /** Loescht nur manuell erstellte PDFs; das Monatsarchiv kann am Handy nicht geloescht werden. */
    fun deleteManualPdf(file: java.io.File) {
        val dir = Archive.manualDir(getApplication<Application>()).canonicalPath
        if (file.parentFile?.canonicalPath == dir) {
            file.delete()
            pdfFiles = pdfFiles.filter { it.path != file.path }
            archiveTick++
        }
    }

    /** Erstellt fehlende Monatsberichte abgeschlossener Monate. */
    fun checkArchive() {
        if (archiving) return
        archiving = true
        val app = getApplication<Application>()
        viewModelScope.launch {
            try {
                val n = withContext(Dispatchers.Default) { Archive.catchUp(app, store) }
                if (n > 0) {
                    archiveTick++
                    toast("Monatsberichte erstellt: $n · 已生成月度报告 $n 份")
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                android.util.Log.e("Checkliste", "Monatsarchiv-Fehler", e)
            }
            archiving = false
        }
    }
}
