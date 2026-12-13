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

    private val _entries = MutableStateFlow(loadEntries())
    val entries: StateFlow<List<Entry>> = _entries.asStateFlow()

    private val _lists = MutableStateFlow(loadLists())
    val lists: StateFlow<Map<String, List<ManagedItem>>> = _lists.asStateFlow()

    var lastName: String
        get() = prefs.getString("lastName", "") ?: ""
        set(v) { prefs.edit().putString("lastName", v).apply() }

    // ---------- Eintraege ----------

    fun addEntry(formId: String, values: Map<String, String>, name: String, signature: Bitmap?): Entry {
        val id = UUID.randomUUID().toString()
        if (signature != null) {
            File(sigDir, "$id.png").outputStream().use { signature.compress(Bitmap.CompressFormat.PNG, 100, it) }
        }
        val entry = Entry(id, formId, System.currentTimeMillis(), values, name.trim())
        val list = _entries.value + entry
        saveEntries(list)
        _entries.value = list
        lastName = name.trim()
        return entry
    }

    /** Aendert einen Eintrag (Zeitpunkt bleibt); die Aenderung wird im Eintrag vermerkt. */
    fun updateEntry(id: String, values: Map<String, String>, name: String, signature: Bitmap?) {
        val old = _entries.value.firstOrNull { it.id == id } ?: return
        if (signature != null) {
            File(sigDir, "$id.png").outputStream().use { signature.compress(Bitmap.CompressFormat.PNG, 100, it) }
        }
        val v = LinkedHashMap(values)
        v["_origSigner"] = old.values["_origSigner"] ?: old.signerName
        v["_editedAt"] = System.currentTimeMillis().toString()
        val updated = Entry(old.id, old.formId, old.timeMillis, v, name.trim())
        val list = _entries.value.map { if (it.id == id) updated else it }
        saveEntries(list)
        _entries.value = list
        lastName = name.trim()
    }

    fun deleteEntry(id: String) {
        File(sigDir, "$id.png").delete()
        val list = _entries.value.filter { it.id != id }
        saveEntries(list)
        _entries.value = list
    }

    fun signatureFile(entryId: String): File? = File(sigDir, "$entryId.png").takeIf { it.exists() }

    /** Nur fuer Tests: loescht alle Eintraege und Unterschriften (Listen bleiben). */
    fun deleteAllEntries() {
        sigDir.listFiles()?.forEach { it.delete() }
        saveEntries(emptyList())
        _entries.value = emptyList()
    }

    fun entriesOf(formId: String): List<Entry> =
        _entries.value.filter { it.formId == formId }.sortedBy { it.timeMillis }

    // ---------- Listen ----------

    fun items(key: String): List<ManagedItem> = _lists.value[key].orEmpty()

    fun saveItem(key: String, item: ManagedItem) {
        val current = _lists.value[key].orEmpty()
        val updated = if (current.any { it.id == item.id }) {
            current.map { if (it.id == item.id) item else it }
        } else {
            current + item
        }
        val all = _lists.value + (key to updated)
        saveLists(all)
        _lists.value = all
    }

    /**
     * "Loescht" einen Eintrag aus Listen und Formularen. Intern bleibt er als ausgeblendeter Eintrag
     * erhalten, damit bisherige Aufzeichnungen und PDFs weiterhin den Namen zeigen.
     */
    fun deleteItem(key: String, id: String) {
        val current = _lists.value[key].orEmpty()
        val updated = current.map {
            if (it.id == id) it.copy(active = false, attrs = it.attrs + ("deleted" to "1")) else it
        }
        val all = _lists.value + (key to updated)
        saveLists(all)
        _lists.value = all
    }

    fun newItemId(key: String): String = key.take(3) + UUID.randomUUID().toString().take(8)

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
                Entry(o.getString("id"), o.getString("form"), o.getLong("t"), map, o.optString("name"))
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
                    .put("name", e.signerName).put("v", v),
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
                        ManagedItem(o.getString("id"), o.getString("name"), attrs, o.optBoolean("active", true))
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
                    if (at >= 0) merged.add(at + 1, seed) else merged.add(seed)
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
                if (sd != null && !d.attrs.containsKey("default")) d.copy(attrs = d.attrs + ("default" to sd)) else d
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
                arr.put(JSONObject().put("id", it.id).put("name", it.name).put("active", it.active).put("attrs", a))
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
