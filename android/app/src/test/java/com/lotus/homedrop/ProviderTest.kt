package com.lotus.homedrop

import android.Manifest
import android.content.Context
import android.content.pm.ProviderInfo
import android.database.MatrixCursor
import android.os.CancellationSignal
import android.os.ParcelFileDescriptor
import android.provider.DocumentsContract
import android.provider.DocumentsContract.Document as Doc
import android.provider.DocumentsProvider
import java.io.File
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

/** A test-only DocumentsProvider with opaque IDs, not filesystem-style IDs. */
class TestTree : DocumentsProvider() {
    private val cols =
        arrayOf(
            Doc.COLUMN_DOCUMENT_ID,
            Doc.COLUMN_DISPLAY_NAME,
            Doc.COLUMN_MIME_TYPE,
            Doc.COLUMN_FLAGS,
        )
    val root = "opaque-0"
    private val names = mutableMapOf(root to "root")
    private val parent = mutableMapOf<String, String>()
    private val mime = mutableMapOf(root to Doc.MIME_TYPE_DIR)
    var rejectWrites = false
    private var sequence = 0

    override fun onCreate() = true

    override fun queryRoots(projection: Array<out String>?) = MatrixCursor(cols)

    private fun rows(ids: List<String>, projection: Array<out String>?): MatrixCursor {
        val cursor = MatrixCursor(projection ?: cols)
        for (id in ids) {
            val row = cursor.newRow()
            row.add(Doc.COLUMN_DOCUMENT_ID, id)
            row.add(Doc.COLUMN_DISPLAY_NAME, names[id])
            row.add(Doc.COLUMN_MIME_TYPE, mime[id])
            row.add(Doc.COLUMN_FLAGS, Doc.FLAG_SUPPORTS_WRITE or Doc.FLAG_DIR_SUPPORTS_CREATE)
        }
        return cursor
    }

    override fun queryDocument(id: String, projection: Array<out String>?) =
        rows(listOf(id), projection)

    override fun queryChildDocuments(
        id: String,
        projection: Array<out String>?,
        sortOrder: String?,
    ) = rows(parent.filterValues { it == id }.keys.toList(), projection)

    override fun createDocument(parentId: String, mimeType: String, displayName: String): String {
        val id = "opaque-" + (++sequence)
        parent[id] = parentId
        names[id] = displayName
        mime[id] = mimeType
        return id
    }

    override fun isChildDocument(parentDocumentId: String, documentId: String): Boolean {
        var next = parent[documentId]
        while (next != null) {
            if (next == parentDocumentId) return true
            next = parent[next]
        }
        return false
    }

    private fun file(id: String) = File(context!!.filesDir, id)

    override fun deleteDocument(id: String) {
        check(file(id).delete())
        names.remove(id)
        mime.remove(id)
        parent.remove(id)
    }

    override fun openDocument(
        id: String,
        mode: String,
        signal: CancellationSignal?,
    ): ParcelFileDescriptor {
        if (rejectWrites && 'w' in mode) throw java.io.FileNotFoundException("storage full")
        return ParcelFileDescriptor.open(file(id), ParcelFileDescriptor.parseMode(mode))
    }
}

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class ProviderTest : TestPreferences() {
    @Test
    fun opaqueTreeNoOverwriteAndStorageFailure() {
        val c: Context = RuntimeEnvironment.getApplication()
        val info =
            ProviderInfo().apply {
                authority = "test.homedrop.provider"
                exported = true
                grantUriPermissions = true
                readPermission = Manifest.permission.MANAGE_DOCUMENTS
                writePermission = Manifest.permission.MANAGE_DOCUMENTS
            }
        val provider = Robolectric.buildContentProvider(TestTree::class.java).create(info).get()
        val tree = DocumentsContract.buildTreeDocumentUri(info.authority, provider.root)
        val d = Destination(c, tree)
        val j =
            Inbound(
                "0".repeat(32),
                "file.pdf",
                3,
                fingerprint("abc"),
                "",
                Space.CHECK,
                folder = "2026/12",
            )
        val src = File(c.cacheDir, "test").apply { writeText("abc") }
        val first = d.reserve(j)
        d.write(first, src)
        d.verify(j, first)
        val second = d.reserve(j)
        assertNotEquals(first.id, second.id)
        assertEquals("file (1).pdf", second.name)
        provider.rejectWrites = true
        assertTrue(runCatching { d.write(second, src) }.isFailure)
        d.verify(j, first)
        assertTrue(runCatching { d.removeBackup(j, first) }.isFailure)
    }

    @Test
    fun pendingNormalReceiptSurvivesOptionalTimestampUpgrade() {
        val c: Context = RuntimeEnvironment.getApplication()
        val previous = Inbound("1".repeat(32), "same.pdf", 3, fingerprint("abc"), "Old name")
        val j = Journal(c, "upgrade")
        val saved = Receipt(previous, "tree", LocalDoc("opaque", "same.pdf", false), "", "saved")
        j.save(saved)
        val current = previous.copy(created = "2026-12-27T18:50:00Z", sender = "New name")
        assertEquals(saved, j.read(current))
        assertTrue(runCatching { j.read(current.copy(hash = fingerprint("xyz"))) }.isFailure)
        assertTrue(runCatching { j.read(current.copy(size = 4)) }.isFailure)
        assertEquals(1, j.pending().size)
    }

    @Test
    fun instantDoesNotRestartFromOldPreferences() {
        val c: Context = RuntimeEnvironment.getApplication()
        securePrefs(c).edit().putString(Keys.RECEIVE_MODE, ReceiveMode.REALTIME).commit()
        assertEquals(ReceiveMode.SAVER, ReceiveMode.current(c))
        assertEquals(0L, ReceiveService.remaining())
        ReceiveMode.apply(c, ReceiveMode.SAVER)
        assertTrue(PollJobService.scheduled(c))
        ReceiveMode.apply(c, ReceiveMode.OFF)
        assertTrue(!PollJobService.scheduled(c))
        assertEquals(ReceiveMode.OFF, ReceiveMode.current(c))
    }

    @Test
    fun durableAckIsolationAcrossRestart() {
        val c: Context = RuntimeEnvironment.getApplication()
        val p = securePrefs(c)
        p.edit().putString("stableId", "owner").putString(Keys.DEVICE_TOKEN, "before").commit()
        val j =
            Inbound(
                "0".repeat(32),
                "test.pdf",
                3,
                fingerprint("abc"),
                "",
                Space.CHECK,
                folder = "2026",
            )
        val row =
            Receipt(j, "testTree", LocalDoc("opaque", "test.pdf", false), "a".repeat(48), "saved")
        Journal(c, owner(p)).save(row)
        p.edit().putString(Keys.DEVICE_TOKEN, "after").commit()
        val reopened = Journal(c, owner(p))
        assertEquals(row, reopened.read(j))
        assertEquals(listOf(j), reopened.pending())
        assertNull(reopened.read(j.copy(attempt = 2)))
        assertNull(Journal(c, "someoneElse").read(j))
        reopened.save(row.copy(proof = "", phase = "done"))
        ReceiveLog.clearCompleted()
        assertTrue(Journal(c, owner(p)).pending().isEmpty())
    }

    @Test
    fun liveResolverChecksIdentityAndFallsBack() {
        val dir = System.getenv("R5_FIXTURE")
        org.junit.Assume.assumeTrue(dir != null)
        val base = org.json.JSONObject(File(dir, "live.json").readText()).getString("root")
        val other = org.json.JSONObject(File(dir, "storage.json").readText()).getString("root")
        val c: Context = RuntimeEnvironment.getApplication()
        val p = securePrefs(c)
        p.edit().putString(Keys.SERVER_URL,base).putString(Keys.LAN_URL,base).remove(Keys.SERVER_INSTANCE).commit()
        ServerResolver.invalidate()
        assertTrue(ServerResolver.resolve(c).isLan)
        p.edit().putString(Keys.LAN_URL,other).commit()
        ServerResolver.invalidate()
        assertFalse(ServerResolver.resolve(c).isLan)
        p.edit().putString(Keys.LAN_URL,"https://127.0.0.1:9").commit()
        ServerResolver.invalidate()
        assertEquals(base,ServerResolver.resolve(c).baseUrl)
        p.edit().putString(Keys.LAN_URL,base).commit()
        ServerResolver.invalidate()
        assertTrue(ServerResolver.resolve(c).isLan)
        assertFalse(ServerResolver.routeAllowed(base,"http://127.0.0.1"))
    }

    @Test
    fun observedRouteAndHttpHint() {
        val dir = System.getenv("R5_FIXTURE")
        org.junit.Assume.assumeTrue(dir != null)
        val f = org.json.JSONObject(File(dir, "live.json").readText())
        val base = f.getString("root")
        val c: Context = RuntimeEnvironment.getApplication()
        val p = securePrefs(c)
        val hint = "http://192.168.100.1:8789"
        p.edit().putString(Keys.SERVER_URL,base).putString(Keys.LAN_URL,hint)
            .remove(Keys.SERVER_INSTANCE).remove(Keys.LAN_ADVERTISED).commit()
        ServerResolver.invalidate()
        assertTrue(ServerResolver.isAllowed(hint))
        assertFalse(ServerResolver.routeAllowed(base,hint))
        assertNotNull(ServerResolver.lanWarning(base,hint))
        val actual = ServerResolver.verify(c,f.getString("token"))
        assertEquals(base,actual.address)
        assertTrue(actual.read.isLan) // real direct loopback TLS socket, not configured hostname
        assertEquals(f.getString("id"),actual.read.json.getString("deviceId"))
        assertEquals(hint,p.getString(Keys.LAN_URL,""))
        p.edit().putString(Keys.LAN_ADVERTISED,base).commit()
        ServerResolver.invalidate()
        assertTrue(ServerResolver.resolve(c).isLan)
        p.edit().putString(Keys.LAN_URL,"https://127.0.0.1:9").commit()
        ServerResolver.invalidate()
        assertEquals(base,ServerResolver.verify(c,f.getString("token")).address)
        p.edit().putString(Keys.SERVER_URL,"https://127.0.0.1:9").remove(Keys.LAN_ADVERTISED)
            .remove(Keys.SERVER_INSTANCE).commit()
        ServerResolver.invalidate()
        assertTrue(runCatching { ServerResolver.verify(c,null) }.isFailure)
        assertEquals("未连接",ServerResolver.connectionLabel(null,false))
        assertEquals("内网",ServerResolver.connectionLabel(base,true))
        assertEquals("外网",ServerResolver.connectionLabel(base,false))
        assertFalse(ServerResolver.isLocalAddress(java.net.InetAddress.getByName("1.1.1.1")))
    }

    @Test
    fun realUploaderFinishReplay() {
        val dir = System.getenv("R5_FIXTURE")
        org.junit.Assume.assumeTrue(dir != null)
        val f = org.json.JSONObject(File(dir, "live.json").readText())
        val base = f.getString("root")
        require(base.startsWith("https://127.0.0.1:"))
        val auth =
            org.json
                .JSONObject(
                    R5.call(
                        base,
                        "/api/v1/devices/register",
                        null,
                        "POST",
                        """{"name":"Uploader","platform":"android"}""",
                    )
                )
                .getString("token")
        val id = f.getString("id")
        R5.call(base, "/api/v1/devices/$id/link", auth, "POST")
        val c: Context = RuntimeEnvironment.getApplication()
        val info =
            ProviderInfo().apply {
                authority = "test.homedrop.resume"
                exported = true
                grantUriPermissions = true
                readPermission = Manifest.permission.MANAGE_DOCUMENTS
                writePermission = Manifest.permission.MANAGE_DOCUMENTS
            }
        val provider = Robolectric.buildContentProvider(TestTree::class.java).create(info).get()
        val doc = provider.createDocument(provider.root, "application/zip", "archive.zip")
        val src = DocumentsContract.buildDocumentUri(info.authority, doc)
        c.contentResolver.openOutputStream(src)!!.use {
            it.write(ByteArray(1200000) { i -> i.toByte() })
        }
        val account = "reboot"
        val item =
            UploadQueue.prepareBatch(
                    c,
                    account,
                    Selection(listOf(src)),
                    "Uploader",
                    listOf(SendTarget(id, "Peer")),
                )
                .single()
        var routeCalls = 0
        var forced = false
        fun send(i: UploadItem) =
            Uploader.upload(c, base, auth, i.uri, i.name, i.size, "device", id, false, i.session,
                route = { force ->
                    if (force) forced = true
                    if (++routeCalls == 2 && !force) "https://127.0.0.1:9" else base
                }) {}
        val first = send(item)
        assertTrue("route recovery was not exercised", forced)
        val restored = UploadQueue.restore(c, account).single()
        assertEquals(first.serverId, restored.session.uploadId)
        assertNotNull(restored.session.finishDigest)
        assertEquals(first.serverId, send(restored).serverId)
        UploadQueue.finish(c, restored)
        assertTrue(UploadQueue.restore(c, account).isEmpty())
    }

    @Test
    fun liveDeliveryLostResponseAndRevokedTree() {
        val dir = System.getenv("R5_FIXTURE")
        org.junit.Assume.assumeTrue(dir != null)
        val f = org.json.JSONObject(File(dir, "storage.json").readText())
        val base = f.getString("root")
        require(base.startsWith("https://127.0.0.1:"))
        val t = f.getString("token")
        val id = f.getString("id")
        val c: Context = RuntimeEnvironment.getApplication()
        val p = securePrefs(c)
        p.edit()
            .putString("stableId", id)
            .putString(Keys.DEVICE_TOKEN, t)
            .putString(Keys.SERVER_URL, base)
            .commit()
        val info =
            ProviderInfo().apply {
                authority = "test.homedrop.storage"
                exported = true
                grantUriPermissions = true
                readPermission = Manifest.permission.MANAGE_DOCUMENTS
                writePermission = Manifest.permission.MANAGE_DOCUMENTS
            }
        val provider = Robolectric.buildContentProvider(TestTree::class.java).create(info).get()
        val trees =
            Space.entries.associateWith { s ->
                val name = provider.createDocument(provider.root, Doc.MIME_TYPE_DIR, s.title)
                val tree = DocumentsContract.buildTreeDocumentUri(info.authority, name)
                Spaces.select(c, s, tree, t)
                tree
            }
        assertTrue(
            runCatching { Spaces.select(c, Space.CHECK, trees.getValue(Space.NORMAL), t) }.isFailure
        )
        val initial = R5.feed(base, t, id).jobs
        assertEquals(2, initial.size)
        assertFalse(ReceiveEngine.pollOnce(c, manual = true))
        val log = Journal(c, owner(p))
        assertEquals(1, log.pending().size)
        assertTrue(R5.feed(base, t, id).jobs.isEmpty())
        val docs = initial.map { log.read(it)!!.doc }
        assertTrue(ReceiveEngine.pollOnce(c, manual = true))
        assertEquals(docs, initial.map { log.read(it)!!.doc })
        assertTrue(log.pending().isEmpty())
        for (job in initial) {
            val row = log.read(job)!!
            assertEquals("done", row.phase)
            assertEquals(trees.getValue(job.space).toString(), row.tree)
            Spaces.open(c, job.space).verify(job, row.doc)
        }
        c.contentResolver.releasePersistableUriPermission(
            trees.getValue(Space.CHECK),
            android.content.Intent.FLAG_GRANT_READ_URI_PERMISSION or
                android.content.Intent.FLAG_GRANT_WRITE_URI_PERMISSION,
        )
        assertTrue(runCatching { Spaces.open(c, Space.CHECK) }.isFailure)
        Spaces.open(c, Space.NORMAL)
        Spaces.open(c, Space.BACKUP)
    }

    @Test
    fun ordinaryGateTestsRealWritesAndDoesNotReplaceAnExistingTree(){
        val c:Context=RuntimeEnvironment.getApplication()
        val p=securePrefs(c)
        p.edit().putString(Keys.DEVICE_TOKEN,"device").remove(Keys.RECEIVE_TREE_URI).commit()
        assertFalse(Spaces.normalReady(c,true))
        val info=ProviderInfo().apply{authority="test.homedrop.normal";exported=true;grantUriPermissions=true;readPermission=Manifest.permission.MANAGE_DOCUMENTS;writePermission=readPermission}
        val provider=Robolectric.buildContentProvider(TestTree::class.java).create(info).get()
        val tree=DocumentsContract.buildTreeDocumentUri(info.authority,provider.root)
        Spaces.select(c,Space.NORMAL,tree,"device")
        assertTrue(Spaces.normalReady(c,true))
        for(feed in listOf(Feed(check=true),Feed(backup=true))){
            Spaces.provision(c,feed,"device")
            assertEquals(tree.toString(),Spaces.value(c,Space.NORMAL))
        }
        provider.rejectWrites=true
        assertFalse(Spaces.normalReady(c,true))
        assertFalse(Spaces.normalReady(c))
        provider.rejectWrites=false
        assertTrue(Spaces.normalReady(c,true))
        val id=provider.createDocument(provider.root,"text/plain","open.txt")
        c.contentResolver.openOutputStream(DocumentsContract.buildDocumentUriUsingTree(tree,id))!!.close()
        assertNull(FolderOpener.inspect(c,tree.toString(),id))
        provider.deleteDocument(id)
        assertEquals("文件不存在或已被删除",FolderOpener.inspect(c,tree.toString(),id))
        c.contentResolver.releasePersistableUriPermission(tree,3)
        assertEquals("目录授权失效，请重新授权",FolderOpener.inspect(c,tree.toString(),id))
        assertFalse(Spaces.normalReady(c,true))
    }
    @Test
    fun defaultFolderRecognizesKnownNestedTrees(){
        fun known(path:String)=DocumentsContract.buildTreeDocumentUri("com.android.externalstorage.documents","primary:"+path)
        assertTrue(NormalDownloads.conflicts(known("Download/HomeDrop")))
        assertTrue(NormalDownloads.conflicts(known("Download/HomeDrop/Files/child")))
        assertFalse(NormalDownloads.conflicts(known("Download/HomeDrop/Backup")))
    }
}
