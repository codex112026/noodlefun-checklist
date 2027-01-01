package com.lotus.homedrop

import android.Manifest
import android.content.ClipboardManager
import android.content.Context
import android.content.pm.ProviderInfo
import android.net.Uri
import android.provider.DocumentsContract as DC
import androidx.compose.runtime.mutableStateListOf
import java.io.File
import java.time.LocalDate
import java.util.UUID
import java.util.zip.ZipFile
import kotlinx.coroutines.*
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class SendBatchTest : TestPreferences() {
    private val context: Context
        get() = RuntimeEnvironment.getApplication()

    private val outgoingDir
        get() = File(context.noBackupFilesDir, "outgoing")

    private val day = LocalDate.of(2026, 12, 29)
    private val devices = listOf(SendTarget("A", "Office-PC"), SendTarget("B", "平板"))
    private val web = listOf(SendTarget("", "网页取件"))
    private val info =
        ProviderInfo().apply {
            authority = "test.homedrop.batch"
            exported = true
            grantUriPermissions = true
            readPermission = Manifest.permission.MANAGE_DOCUMENTS
            writePermission = Manifest.permission.MANAGE_DOCUMENTS
        }
    private val provider by lazy {
        Robolectric.buildContentProvider(TestTree::class.java).create(info).get()
    }

    private fun photo(name: String, data: String, parent: String = provider.root): Uri {
        val id = provider.createDocument(parent, "image/jpeg", name)
        val uri = DC.buildDocumentUri(info.authority, id)
        context.contentResolver.openOutputStream(uri)!!.use { it.write(data.toByteArray()) }
        return uri
    }

    private fun queue(files: List<Uri>, recipients: List<SendTarget> = devices) =
        UploadQueue.prepareBatch(context, "one", Selection(files), "手机", recipients, day)

    @Test
    fun uniqueSafeNamesAndIndependentReplay() {
        val files =
            listOf(
                photo("a.jpg", "one"),
                photo("A.jpg", "two"),
                photo("../%2e%2e/evil.jpg", "three"),
            )
        val items = queue(files)
        assertEquals(
            listOf("手机->Office-PC_26.12.29.zip", "手机->平板_26.12.29.zip"),
            items.map { it.name },
        )
        assertEquals(items[0].uri, items[1].uri)
        assertNotEquals(items[0].session.key, items[1].session.key)
        val payload = File(items[0].uri.path!!)
        ZipFile(payload).use { zip ->
            val rows = zip.entries().toList()
            assertEquals(3, rows.size)
            assertEquals("A (2).jpg", rows[1].name)
            rows.forEach { segment(it.name) }
            assertEquals(
                listOf("one", "two", "three"),
                rows.map { zip.getInputStream(it).bufferedReader().use { r -> r.readText() } },
            )
        }
        items[1].session.uploadId = "saved"
        items[1].session.persist()
        assertTrue(UploadQueue.finish(context, items[0]))
        assertTrue(payload.isFile)
        val retry = UploadQueue.restore(context, "one").single()
        assertEquals("saved", retry.session.uploadId)
        assertEquals("B", retry.deviceId)
        assertTrue(UploadQueue.finish(context, retry))
        assertFalse(payload.exists())
        assertTrue(UploadQueue.restore(context, "one").isEmpty())
        assertEquals(
            "one",
            context.contentResolver.openInputStream(files.first())!!.bufferedReader().use {
                it.readText()
            },
        )
    }

    @Test
    fun oneFileUnchangedWebZipAndAbortedPacking() {
        val a = photo("original.jpg", "abc")
        val b = photo("second.jpg", "xyz")
        val item = queue(listOf(a), web).single()
        assertEquals("original.jpg", item.name)
        assertEquals("abc", File(item.uri.path!!).readText())
        UploadQueue.finish(context, item)
        val pack = queue(listOf(a, b), web).single()
        assertEquals("手机_网页取件_26.12.29.zip", pack.name)
        UploadQueue.finish(context, pack)
        var calls = 0
        assertTrue(
            runCatching {
                    UploadQueue.prepareBatch(
                        context,
                        "one",
                        Selection(listOf(a, b)),
                        "phone",
                        devices,
                        day,
                    ) {
                        check(++calls < 5)
                    }
                }
                .isFailure
        )
        assertTrue(outgoingDir.listFiles()!!.isEmpty())
        assertTrue(UploadQueue.restore(context, "one").isEmpty())
        assertTrue(context.cacheDir.listFiles().orEmpty().none { it.extension == "zip" })
    }

    @Test
    fun folderPreservesHierarchy() {
        val sub = provider.createDocument(provider.root, DC.Document.MIME_TYPE_DIR, "子目录")
        photo("a.jpg", "123", sub)
        val tree = DC.buildTreeDocumentUri(info.authority, provider.root)
        val pack =
            UploadQueue.prepareBatch(context, "one", Selection(emptyList(), tree), "手机", web, day)
                .single()
        ZipFile(File(pack.uri.path!!)).use { zip -> assertNotNull(zip.getEntry("root/子目录/a.jpg")) }
        assertTrue(UploadQueue.finish(context, pack))
    }

    @Test
    fun orphanSweepKeepsOtherAccountsAndOldFormat() {
        val id = UUID.randomUUID().toString()
        outgoingDir.mkdirs()
        val legacy = File(outgoingDir, id).apply { writeText("old") }
        val unused = File(outgoingDir, UUID.randomUUID().toString()).apply { writeText("partial") }
        val unknown = File(outgoingDir, "notes.txt").apply { writeText("keep") }
        securePrefs(context)
            .edit()
            .putString(
                "out.old.$id",
                JSONObject()
                    .put("name", "file")
                    .put("size", 3)
                    .put("time", 2)
                    .put("target", "A")
                    .toString(),
            )
            .commit()
        assertTrue(UploadQueue.restore(context, "new").isEmpty())
        assertFalse(unused.exists())
        assertTrue(legacy.exists() && unknown.exists())
        assertEquals("queued", UploadQueue.restore(context, "old").single().kind)
    }

    @Test
    fun deviceDirectionsAndExplicitWebOnly() {
        val first = RegisteredDevice("a", "A", "windows", false, false, null, true)
        val peers =
            listOf(
                first,
                first,
                first.copy(deviceId = "mine"),
                first.copy(deviceId = "other", linked = false, linkedToMe = true),
            )
        assertEquals(listOf(first), outgoing(peers, "mine"))
        assertTrue(destinations(setOf("a", "other"), peers).isEmpty())
        assertTrue(destinations(setOf("a", WEB_PICKUP), peers).isEmpty())
        assertEquals(web, destinations(setOf(WEB_PICKUP), emptyList()))
        assertEquals("A->B_26.12.29.zip", archiveName("A", SendTarget("id", "B"), day))
    }

    @Test
    fun realRecipientsRetryAndClipboard() {
        val dir = System.getenv("R5_FIXTURE")
        org.junit.Assume.assumeTrue(dir != null)
        val base = JSONObject(File(dir, "live.json").readText()).getString("root")
        require(base.startsWith("https://127.0.0.1:"))
        fun register(name: String) =
            JSONObject(
                R5.call(
                    base,
                    "/api/v1/devices/register",
                    null,
                    "POST",
                    JSONObject().put("name", name).put("platform", "android").toString(),
                )
            )
        val me = register("Batch-Sender")
        val token = me.getString("token")
        val peers = listOf("Batch-1", "Batch-2").map { register(it).getString("deviceId") }
        fun link(i: Int, on: Boolean) =
            R5.call(
                base,
                "/api/v1/devices/" + peers[i] + "/link",
                token,
                if (on) "POST" else "DELETE",
            )
        link(0, true)
        link(1, true)
        val p = securePrefs(context)
        p.edit()
            .putString("stableId", me.getString("deviceId"))
            .putString(Keys.SERVER_URL, base)
            .putString(Keys.DEVICE_TOKEN, token)
            .putString(Keys.DEVICE_NAME, "Batch-Sender")
            .commit()
        val clipboard = context.getSystemService(ClipboardManager::class.java)!!
        clipboard.setPrimaryClip(android.content.ClipData.newPlainText("keep", "keep"))
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        val state = HomeDropState(context, scope, mutableStateListOf())
        val directory=provider.createDocument(provider.root,DC.Document.MIME_TYPE_DIR,"Inbox")
        Spaces.select(context,Space.NORMAL,DC.buildTreeDocumentUri(info.authority,directory),token)
        runBlocking{state.checkNormal(true)}
        val selection = Selection(listOf(photo("a.jpg", "1234"), photo("b.jpg", "abc")))
        fun drain() = runBlocking {
            withTimeout(30000) { scope.coroutineContext.job.children.toList().joinAll() }
        }
        try {
            runBlocking { state.refreshIdentity(); state.refreshDevicesNow() }
            assertTrue(state.businessReady())
            link(1, false)
            assertTrue(state.enqueue(selection, peers.toSet()))
            drain()
            assertEquals(2, state.uploads.size)
            val ok = state.uploads.single { it.kind == "waiting" }
            assertEquals(peers[0], ok.deviceId)
            val retry = state.uploads.single { it.kind == "error" }
            assertEquals(peers[1], retry.deviceId)
            assertEquals("keep", clipboard.primaryClip!!.getItemAt(0).text)
            assertTrue(File(ok.uri.path!!).exists())
            link(1, true)
            state.retry(retry)
            drain()
            assertEquals("waiting", retry.kind)
            assertFalse(File(ok.uri.path!!).exists())
            assertEquals(2, Uploader.fetchHistory(base, token, "sent")!!.size)
            assertTrue(state.enqueue(selection, setOf(WEB_PICKUP)))
            drain()
            val item = state.uploads.first()
            assertEquals("waiting", item.kind)
            assertEquals("web", item.target)
            assertNotNull(item.pickupCode)
            assertTrue(
                clipboard.primaryClip!!.getItemAt(0).text.toString().contains(item.pickupCode!!)
            )
            assertTrue(
                clipboard.primaryClip!!
                    .getItemAt(0)
                    .text
                    .toString()
                    .contains(state.pickupLink(item)!!)
            )
            assertTrue(
                clipboard.primaryClip!!
                    .description
                    .extras!!
                    .getBoolean("android.content.extra.IS_SENSITIVE")
            )
            assertTrue(UploadQueue.restore(context, owner(p)).isEmpty())
            assertTrue(outgoingDir.listFiles()!!.isEmpty())
        } finally {
            scope.cancel()
        }
    }
}
