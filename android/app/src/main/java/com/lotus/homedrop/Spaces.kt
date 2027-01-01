package com.lotus.homedrop

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.provider.DocumentsContract as DC
import android.provider.DocumentsContract.Document as Doc
import java.io.File

/** Tree and document IDs are opaque provider keys. Never convert them to File paths. */
object Spaces {
    private fun key(c: Context, s: Space) =
        if (s == Space.NORMAL) Keys.RECEIVE_TREE_URI else "tree.${owner(securePrefs(c))}.${s.role}" + if (s.category.isEmpty()) "" else "#${s.category}"

    fun value(c: Context, s: Space): String = securePrefs(c).getString(key(c, s), "").orEmpty()

    internal fun granted(c: Context, t: Uri): String {
        check(
            t.scheme == "content" &&
                DC.isTreeUri(t) &&
                c.contentResolver.persistedUriPermissions.any {
                    it.uri == t && it.isReadPermission && it.isWritePermission
                }
        ) {
            "目录授权已失效"
        }
        val root = DC.buildDocumentUriUsingTree(t, DC.getTreeDocumentId(t))
        val fields = arrayOf(Doc.COLUMN_DISPLAY_NAME, Doc.COLUMN_MIME_TYPE, Doc.COLUMN_FLAGS)
        return checkNotNull(c.contentResolver.query(root, fields, null, null)).use {
            check(
                it.moveToFirst() &&
                    it.getString(1) == Doc.MIME_TYPE_DIR &&
                    (it.getInt(2) and Doc.FLAG_DIR_SUPPORTS_CREATE) != 0
            ) {
                "目录不存在或不可写"
            }
            it.getString(0) ?: "已授权"
        }
    }

    private fun related(c: Context, a: Uri, b: Uri): Boolean {
        if(a.toString()==NormalDownloads.MARKER)return NormalDownloads.conflicts(b)
        if(b.toString()==NormalDownloads.MARKER)return NormalDownloads.conflicts(a)
        if (a.authority != b.authority) return false
        val x = DC.getTreeDocumentId(a)
        val y = DC.getTreeDocumentId(b)
        if (overlaps(x, y)) return true
        fun path(t: Uri) =
            runCatching {
                    DC.findDocumentPath(
                            c.contentResolver,
                            DC.buildDocumentUriUsingTree(t, DC.getTreeDocumentId(t)),
                        )
                        ?.path
                        .orEmpty()
                }
                .getOrDefault(emptyList())
        if (android.os.Build.VERSION.SDK_INT < 29) return x in path(b) || y in path(a)
        fun child(p: Uri, q: Uri) =
            runCatching {
                    DC.isChildDocument(
                        c.contentResolver,
                        DC.buildDocumentUriUsingTree(p, DC.getTreeDocumentId(p)),
                        DC.buildDocumentUriUsingTree(q, DC.getTreeDocumentId(q)),
                    )
                }
                .getOrDefault(false)
        return child(a, b) || child(b, a)
    }

    private fun configured(c: Context): Map<String, String> {
        val prefs = securePrefs(c)
        val prefix = runCatching { "tree.${owner(prefs)}." }.getOrNull()
        return prefs.all.mapNotNull { (k, v) ->
            if ((k == Keys.RECEIVE_TREE_URI || prefix != null && k.startsWith(prefix)) && v is String && v.isNotBlank()) k to v else null
        }.toMap()
    }

    /** Category entries are scoped to the same server and stable device. */
    fun categories(c: Context, s: Space): List<Space> {
        if (!s.application) return emptyList()
        val prefix = key(c, s) + "#"
        return configured(c).keys.filter { it.startsWith(prefix) }.mapNotNull { k ->
            runCatching { s.forCategory(k.removePrefix(prefix)) }.getOrNull()
        }.sortedBy { it.category }
    }

    private fun independent(c: Context, s: Space, t: Uri) {
        val current = key(c, s)
        configured(c).filterKeys { it != current }.values.forEach { other ->
            require(!related(c, t, Uri.parse(other))) { "请选择独立且不嵌套的目录" }
        }
    }

    @Synchronized
    fun select(c: Context, s: Space, t: Uri, auth: String) {
        val p = securePrefs(c)
        independent(c, s, t)
        val before = c.contentResolver.persistedUriPermissions.any { it.uri == t }
        val flags = Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION
        c.contentResolver.takePersistableUriPermission(t, flags)
        try {
            granted(c, t)
            if(s==Space.NORMAL){Destination(c,t).probe();failedProbe=null}
            check(p.getString(Keys.DEVICE_TOKEN, "") == auth)
            check(p.edit().putString(key(c, s), t.toString()).commit())
        } catch (e: Exception) {
            if (!before) runCatching { c.contentResolver.releasePersistableUriPermission(t, flags) }
            throw e
        }
    }

    @Synchronized
    fun provision(c:Context,feed:Feed,credential:String) {
        if(feed.appSpaces.isEmpty()&&!feed.backup || !value(c,Space.NORMAL).isBlank() || Build.VERSION.SDK_INT<29)return
        val prefs=securePrefs(c)
        check(credential.isNotBlank() && prefs.getString(Keys.DEVICE_TOKEN,"")==credential)
        independent(c,Space.NORMAL,Uri.parse(NormalDownloads.MARKER))
        NormalDownloads.probe(c)
        check(prefs.getString(Keys.DEVICE_TOKEN,"")==credential && value(c,Space.NORMAL).isBlank())
        check(prefs.edit().putString(Keys.RECEIVE_TREE_URI,NormalDownloads.MARKER).commit())
    }

    @Volatile private var failedProbe:String?=null
    @Synchronized
    fun normalReady(c:Context,probe:Boolean=false):Boolean=runCatching {
        val path=value(c,Space.NORMAL)
        if(!probe&&failedProbe==path)return false
        val destination=open(c,Space.NORMAL)
        if(probe){
            failedProbe=path
            destination.probe()
            failedProbe=null
        }
        true
    }.getOrDefault(false)

    fun label(c: Context, s: Space): String {
        val t = value(c, s)
        if (t.isBlank()) return "未设置"
        val u = Uri.parse(t)
        independent(c, s, u)
        if(t==NormalDownloads.MARKER){
            check(s==Space.NORMAL && NormalDownloads.mounted())
            return NormalDownloads.DIRECTORY+" · 自动设置"
        }
        return granted(c, u)
    }

    fun open(c: Context, job: Inbound): Destination {
        val category = job.category.takeIf { it.isNotEmpty() }?.let { job.space.forCategory(it) }
        return open(c, if (category != null && value(c, category).isNotBlank()) category else job.space)
    }

    fun open(c: Context, s: Space): Destination {
        val t = value(c, s)
        check(t.isNotEmpty()) { "请先设置${s.title}目录" }
        val uri = Uri.parse(t)
        if(t==NormalDownloads.MARKER) check(s==Space.NORMAL && NormalDownloads.mounted())
        else granted(c, uri)
        independent(c, s, uri)
        return Destination(c, uri)
    }
}

data class LocalDoc(val id: String, val name: String, val dir: Boolean)

class Destination(private val c: Context, val tree: Uri) {
    private val cr = c.contentResolver
    private val scoped=tree.toString()==NormalDownloads.MARKER
    private val root = if(scoped)"" else DC.getTreeDocumentId(tree)

    private fun uri(id:String):Uri{
        if(!scoped)return DC.buildDocumentUriUsingTree(tree,id)
        if (Build.VERSION.SDK_INT < 29) error("请授权普通文件目录")
        return NormalDownloads.uri(id)
    }

    fun probe(){
        if(scoped){
            if (Build.VERSION.SDK_INT < 29) error("请授权普通文件目录")
            NormalDownloads.probe(c)
            return
        }
        val name="HomeDrop-check-"+java.util.UUID.randomUUID()+".bin"
        val doc=create(root,"application/octet-stream",name)
        val target=uri(doc.id)
        try{
            checkNotNull(cr.openOutputStream(target,"w")).use{it.write(1)}
            checkNotNull(cr.openInputStream(target)).use{check(it.read()==1)}
        } finally {check(DC.deleteDocument(cr,target))}
    }

    private fun list(id: String): List<LocalDoc> {
        val q = DC.buildChildDocumentsUriUsingTree(tree, id)
        val projection =
            arrayOf(Doc.COLUMN_DOCUMENT_ID, Doc.COLUMN_DISPLAY_NAME, Doc.COLUMN_MIME_TYPE)
        return checkNotNull(cr.query(q, projection, null, null)).use { cursor ->
            check(!cursor.extras.getBoolean(DC.EXTRA_LOADING))
            buildList {
                while (cursor.moveToNext()) add(
                    LocalDoc(
                        cursor.getString(0),
                        cursor.getString(1),
                        cursor.getString(2) == Doc.MIME_TYPE_DIR,
                    )
                )
            }
        }
    }

    private fun create(parent: String, mime: String, name: String): LocalDoc {
        val before = list(parent)
        require(before.none { it.name.equals(name, true) })
        val u = checkNotNull(DC.createDocument(cr, uri(parent), mime, segment(name)))
        val id = DC.getDocumentId(u)
        check(u.authority == tree.authority && id != root && before.none { it.id == id })
        return list(parent).single { it.id == id && it.dir == (mime == Doc.MIME_TYPE_DIR) }
    }

    fun reserve(job: Inbound): LocalDoc {
        if(scoped){
            if (Build.VERSION.SDK_INT < 29) error("请授权普通文件目录")
            check(job.space==Space.NORMAL && job.dirs.isEmpty())
            return NormalDownloads.insert(cr,job.name)
        }
        var parent = root
        for (part in job.dirs) {
            val matches = list(parent).filter { it.name.equals(part, true) }
            val sub =
                if (matches.isEmpty()) create(parent, Doc.MIME_TYPE_DIR, part) else matches.single()
            check(sub.dir && sub.id != parent && sub.id != root && sub.name == part)
            parent = sub.id
        }
        val seen = list(parent).map { it.name.lowercase() }.toSet()
        var name = job.name
        val dot = name.lastIndexOf('.').takeIf { it > 0 } ?: name.length
        var i = 0
        while (name.lowercase() in seen) name =
            job.name.take(dot) + " (${++i})" + job.name.drop(dot)
        val mime = if (job.name.endsWith(".pdf", true)) "application/pdf" else "application/octet-stream"
        return create(parent, mime, name)
    }

    fun write(doc: LocalDoc, source: File) {
        checkNotNull(cr.openOutputStream(uri(doc.id), "w")).use { out ->
            source.inputStream().use { it.copyTo(out, 65536) }
        }
    }

    fun verify(job: Inbound, doc: LocalDoc) {
        val target = uri(doc.id)
        checkNotNull(cr.query(target, arrayOf(Doc.COLUMN_DISPLAY_NAME), null, null)).use {
            check(it.moveToFirst() && it.getString(0) == doc.name)
        }
        checkNotNull(cr.openInputStream(target)).use { job.copyChecked(it) }
        if(scoped){
            if (Build.VERSION.SDK_INT < 29) error("请授权普通文件目录")
            check(job.space==Space.NORMAL)
            NormalDownloads.publish(cr,target)
        }
    }

    fun removeBackup(job: Inbound, doc: LocalDoc) {
        check(job.space == Space.BACKUP && list(root).single { it.id == doc.id } == doc)
        verify(job, doc)
        check(DC.deleteDocument(cr, uri(doc.id)))
    }
}
