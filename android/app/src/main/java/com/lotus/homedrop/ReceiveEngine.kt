package com.lotus.homedrop

import android.content.Context
import android.net.Uri
import android.provider.DocumentsContract
import java.security.MessageDigest
import org.json.JSONObject

data class ReceivedItem(
    val id: String,
    val name: String,
    val size: Long,
    val sender: String,
    /** "downloading" | "done" | "error" */
    val status: String,
    val received: Long,
    val savedName: String?,
    val error: String?,
    val updatedAt: Long,
    /** Document id of the saved file inside the receive folder (used to open it). */
    val docId: String? = null,
    val space: Space = Space.NORMAL,
    val tree: String = "",
    val sentAt: Long = 0L,
)

/** Process-wide list the UI reads; written by the receive engine from any thread. */
object ReceiveLog {
    private val lock = Any()
    private var items: List<ReceivedItem> = emptyList()
    private var storage: android.content.SharedPreferences? = null
    private var activeScope: String? = null
    private var activeHistory: String? = null
    private var appContext: Context? = null

    internal fun scope(context: Context): String? {
        val prefs = securePrefs(context)
        val token = prefs.getString(Keys.DEVICE_TOKEN, "").orEmpty()
        if (token.isBlank()) return null
        val server = prefs.getString(Keys.SERVER_URL, DEFAULT_SERVER).orEmpty().trim().trimEnd('/')
        return MessageDigest.getInstance("SHA-256")
            .digest((server + "\u0000" + token).toByteArray(Charsets.UTF_8))
            .joinToString("") { "%02x".format(it.toInt() and 255) }
    }

    // Bind only a server-verified identity to the exact credential scope.
    fun bindIdentity(context: Context, expectedScope: String?, deviceId: String) =
        synchronized(lock) {
            if (expectedScope == null || scope(context) != expectedScope || deviceId.isBlank())
                return@synchronized
            val prefs = securePrefs(context)
            val server =
                prefs.getString(Keys.SERVER_URL, DEFAULT_SERVER).orEmpty().trim().trimEnd('/')
            val stable =
                "device_" +
                    MessageDigest.getInstance("SHA-256")
                        .digest((server + "\u0000" + deviceId).toByteArray(Charsets.UTF_8))
                        .joinToString("") { "%02x".format(it.toInt() and 255) }
            val store = context.getSharedPreferences("local_receive_history", Context.MODE_PRIVATE)
            val old = store.getString("completed_$expectedScope", null)
            val edit = store.edit().putString("identity_$expectedScope", stable)
            if (old != null) {
                // Merge by transfer ID; retain the newest completed record. Remove the
                // migrated source atomically so clearing history cannot resurrect it.
                val merged = linkedMapOf<String, JSONObject>()
                for (raw in listOf(store.getString("completed_$stable", "[]") ?: "[]", old)) {
                    val records = org.json.JSONArray(raw)
                    for (i in 0 until records.length()) {
                        val record = records.getJSONObject(i)
                        val id = record.getString("id")
                        if (
                            merged[id] == null ||
                                record.getLong("updatedAt") >
                                    merged.getValue(id).getLong("updatedAt")
                        )
                            merged[id] = record
                    }
                }
                val result = org.json.JSONArray()
                merged.values
                    .sortedByDescending { it.getLong("updatedAt") }
                    .forEach { result.put(it) }
                edit
                    .putString("completed_$stable", result.toString())
                    .remove("completed_$expectedScope")
            }
            check(edit.commit())
            initialize(context)
        }

    fun initialize(context: Context) =
        synchronized(lock) {
            appContext = context.applicationContext
            val next = scope(context)
            storage =
                context.applicationContext.getSharedPreferences(
                    "local_receive_history",
                    Context.MODE_PRIVATE,
                )
            val history = next?.let { storage?.getString("identity_$it", it) }
            if (activeScope == next && activeHistory == history) return@synchronized
            activeScope = next
            activeHistory = history
            items = emptyList()
            lastError = null
            usingLan = false
            if (next == null) return@synchronized
            try {
                val arr = org.json.JSONArray(storage?.getString("completed_$history", "[]") ?: "[]")
                items =
                    (0 until arr.length()).map { i ->
                        val o = arr.getJSONObject(i)
                        ReceivedItem(
                            o.getString("id"),
                            o.getString("name"),
                            o.getLong("size"),
                            o.optString("sender"),
                            "done",
                            o.getLong("size"),
                            o.optString("savedName").takeIf { it.isNotEmpty() },
                            null,
                            o.getLong("updatedAt"),
                            o.optString("docId").takeIf { it.isNotEmpty() },
                            Space.valueOf(o.optString("space", "NORMAL"), o.optString("spaceTitle")),
                            o.optString("tree"),
                            o.optLong("sentAt"),
                        )
                    }
            } catch (_: Exception) {
                items = emptyList()
            }
        }

    private fun persistCompleted() {
        val arr = org.json.JSONArray()
        items
            .filter { it.status == "done" }
            .forEach { item ->
                arr.put(
                    JSONObject()
                        .put("id", item.id)
                        .put("name", item.name)
                        .put("size", item.size)
                        .put("sender", item.sender)
                        .put("savedName", item.savedName ?: "")
                        .put("updatedAt", item.updatedAt)
                        .put("sentAt", item.sentAt)
                        .put("docId", item.docId ?: "")
                        .put("space", item.space.name)
                        .put("spaceTitle", item.space.title)
                        .put("tree", item.tree)
                )
            }
        activeHistory?.let { storage?.edit()?.putString("completed_$it", arr.toString())?.apply() }
    }

    @Volatile var lastError: String? = null
    /** True while the last successful contact used the local-network address. */
    @Volatile var usingLan: Boolean = false

    fun snapshot(): List<ReceivedItem> =
        synchronized(lock) {
            appContext?.let { initialize(it) }
            items
        }

    /** Clear completed local display records only; never touch files or pending confirmations. */
    fun clearCompleted() =
        synchronized(lock) {
            appContext?.let { initialize(it) }
            items = items.filter { it.status != "done" }
            persistCompleted()
        }

    fun upsert(expectedScope: String, item: ReceivedItem) {
        synchronized(lock) {
            appContext?.let { initialize(it) }
            if (activeScope != expectedScope) return
            val list = items.toMutableList()
            val index = list.indexOfFirst { it.id == item.id }
            if (index >= 0) list[index] = item else list.add(0, item)
            items = list
            if (item.status == "done") persistCompleted()
        }
    }
}

object ReceiveEngine {
    fun sanitizeName(name: String): String {
        val bad = "/\\:*?\"<>|"
        var s =
            name
                .map { c -> if (c.isISOControl() || bad.indexOf(c) >= 0) '_' else c }
                .joinToString("")
        s = s.trim(' ', '.')
        if (s.isEmpty()) s = "file"
        if (s.length > 180) {
            val dot = s.lastIndexOf('.')
            val ext = if (dot > 0 && s.length - dot <= 21) s.substring(dot) else ""
            s = s.substring(0, 150) + ext
        }
        return s
    }

    fun folderLabel(treeUri: Uri): String =
        try {
            DocumentsContract.getTreeDocumentId(treeUri)
        } catch (e: Exception) {
            treeUri.toString()
        }

    private val lock = java.util.concurrent.atomic.AtomicBoolean()
    private val retryAt = java.util.concurrent.ConcurrentHashMap<String, Long>()
    @Volatile private var last: Pair<String, Feed>? = null

    fun working() = lock.get()

    fun latest(c: Context): Feed =
        last?.takeIf { it.first == ReceiveLog.scope(c) }?.second ?: Feed()

    fun pollOnce(context: Context, waitSeconds: Int = 0, manual: Boolean = false): Boolean {
        if (!lock.compareAndSet(false, true)) return true
        try {
            ReceiveLog.initialize(context)
            val scope = ReceiveLog.scope(context) ?: return false
            val p = securePrefs(context)
            val root = ServerResolver.resolve(context)
            val wan = p.getString(Keys.SERVER_URL, DEFAULT_SERVER).orEmpty().trimEnd('/')
            val token = p.getString(Keys.DEVICE_TOKEN, "").orEmpty()
            val id = p.getString("stableId", "").orEmpty()
            if (id.isBlank() || token.isBlank()) return false
            val me = JSONObject(R5.call(root.baseUrl, "/api/v1/devices/me", token))
            if (
                me.optBoolean("pendingApproval") ||
                    R5.identity(me, id) != id ||
                    ReceiveLog.scope(context) != scope
            )
                return false
            val journal = Journal(context, owner(p))
            ReceiveLog.usingLan = root.isLan
            var error: String? = null
            ReceiveLog.lastError = null
            val feed =
                if (wan.startsWith("https://"))
                    try {
                        R5.feed(wan, token, id)
                    } catch (_: Exception) {
                        error = "专属接收授权暂不可用"
                        Feed()
                    }
                else Feed()
            last = scope to feed
            if (Spaces.value(context,Space.NORMAL).isBlank() && (feed.appSpaces.isNotEmpty()||feed.backup))
                runCatching { Spaces.provision(context,feed,token) }
            if (!Spaces.normalReady(context,true)) {
                ReceiveLog.lastError="请在设置中授权可写的普通文件接收目录"
                return false
            }
            val outstanding = journal.pending()
            if (waitSeconds > 0 && feed.jobs.isNotEmpty()) HeartbeatClient.sendIfDue(context)
            fun handle(job: Inbound) {
                val key = journal.prefix + job.key
                val now = android.os.SystemClock.elapsedRealtime()
                if (!manual && (retryAt[key] ?: 0L) > now) return
                val base = if (job.space == Space.NORMAL) root.baseUrl else wan
                try {
                    receive(context, scope, base, token, id, job, journal)
                    retryAt.remove(key)
                } catch (e: Exception) {
                    retryAt[key] = android.os.SystemClock.elapsedRealtime() + 30000
                    val reason =
                        when (e) {
                            is ApiFailure -> e.message
                            is java.net.SocketException,
                            is java.net.SocketTimeoutException,
                            is java.net.UnknownHostException -> "连接中断，稍后重试"
                            is SecurityException -> "目录权限失效"
                            else -> "请检查目录授权、可用空间、文件校验和回执状态"
                        }
                    error = "${job.space.title} · $reason"
                    ReceiveLog.upsert(scope, job.item("error", 0, error))
                }
            }
            // A successful POST may have lost its response. Replay the saved proof, never the
            // download.
            (feed.jobs +
                    outstanding.filter {
                        it.space != Space.NORMAL &&
                            feed.permits(it.space) &&
                            feed.jobs.none { j -> j.id == it.id && j.attempt != it.attempt }
                    })
                .distinctBy { it.key }
                .sortedBy { it.created }
                .forEach(::handle)
            val wait =
                if (feed.jobs.isEmpty() && outstanding.isEmpty()) waitSeconds.coerceIn(0, 20) else 0
            val items =
                JSONObject(R5.call(root.baseUrl, "/api/v1/transfers?wait=$wait", token))
                    .optJSONArray("items")
            val jobs =
                (0 until (items?.length() ?: 0)).map { i ->
                    val o = items!!.getJSONObject(i)
                    Inbound(
                        o.getString("id"),
                        sanitizeName(
                            o.getString("name").let {
                                if (it.endsWith(".zip", true)) it.replace("->", "→") else it
                            }
                        ),
                        o.getLong("size"),
                        o.getString("sha256"),
                        o.optString("senderName"),
                        created = o.optString("createdAt"),
                    )
                }
            (jobs + outstanding.filter { it.space == Space.NORMAL })
                .distinctBy { it.key }
                .forEach(::handle)
            if (ReceiveLog.scope(context) != scope) return false
            // Authenticated inbox contact is independent of local save failures.
            p.edit().putLong("lastPoll_$scope", System.currentTimeMillis()).apply()
            if (error != null) ReceiveLog.lastError = error
            return ReceiveLog.lastError == null
        } catch (e: Exception) {
            last = null
            ReceiveLog.lastError = if (e is ApiFailure) e.message else "接收连接或任务校验失败，请检查服务器及本地存储"
            return false
        } finally {
            lock.set(false)
        }
    }

    private fun Inbound.item(status: String, n: Long, error: String? = null, r: Receipt? = null) =
        ReceivedItem(
            if (space == Space.NORMAL) id else key,
            name,
            size,
            sender,
            status,
            n,
            r?.doc?.name,
            error,
            System.currentTimeMillis(),
            r?.doc?.id,
            space,
            r?.tree.orEmpty(),
            parseHistoryTime(created),
        )

    private fun receive(
        c: Context,
        scope: String,
        base: String,
        token: String,
        id: String,
        job: Inbound,
        journal: Journal,
    ) {
        val special = job.space != Space.NORMAL
        val path =
            if (special) "/api/v1/delivery/${job.id}/file"
            else "/api/v1/transfers/${job.id}/download"
        val previous = journal.read(job)
        if (previous?.phase == "done" || previous?.phase == "rotated") return
        fun active() = check(scope == ReceiveLog.scope(c) && !Thread.currentThread().isInterrupted)
        active()
        val dest =
            try {
                Spaces.open(c, job)
            } catch (e: Exception) {
                if (special && previous == null)
                    runCatching { R5.download(base, path, token, false) {} }
                throw e
            }
        val tree = dest.tree.toString()
        var row = previous
        if (row != null && row.phase == "writing") {
            // Crash between closing the document and persisting the saved state.
            if (row.tree == tree && runCatching { dest.verify(job, row!!.doc) }.isSuccess)
                row = journal.save(row.copy(phase = "saved"))
            else row = null // never truncate an old provider document
        }
        if (row == null) {
            var proof = ""
            val stage =
                java.io.File(
                    c.noBackupFilesDir,
                    fingerprint(journal.prefix + job.key) + ".incoming",
                )
            try {
                ReceiveLog.upsert(scope, job.item("downloading", 0))
                var lastTime = 0L
                R5.download(base, path, token, special) { response ->
                    if (special) {
                        proof = response.header("X-Receipt").orEmpty()
                        check(
                            proof.matches(Regex("[0-9a-f]{48}")) &&
                                response.header("X-Content-SHA256") == job.hash
                        )
                    }
                    val body = checkNotNull(response.body)
                    check(body.contentLength() < 0 || body.contentLength() == job.size)
                    stage.outputStream().use { out ->
                        job.copyChecked(body.byteStream(), out) { n ->
                            val now = android.os.SystemClock.elapsedRealtime()
                            if (now - lastTime >= 250) {
                                active()
                                ReceiveLog.upsert(scope, job.item("downloading", n))
                                lastTime = now
                            }
                        }
                        out.fd.sync()
                    }
                }
                if (job.space == Space.BACKUP) {
                    stage.inputStream().use(::checkEnvelope)
                }
                active()
                if (special) check(R5.feed(base, token, id).jobs.contains(job))
                check(Spaces.open(c, job).tree == dest.tree)
                val doc = dest.reserve(job)
                val writing = journal.save(Receipt(job, tree, doc, proof, "writing"))
                dest.write(doc, stage)
                dest.verify(job, doc)
                row = journal.save(writing.copy(phase = "saved"))
            } catch (e: Exception) {
                if (special && proof.isNotEmpty())
                    runCatching { R5.receipt(base, token, job, proof, false) }
                throw e
            } finally {
                stage.delete()
            }
        }
        val saved = checkNotNull(row)
        active()
        check(
            saved.tree == tree &&
                saved.phase == "saved" &&
                Spaces.open(c, job).tree == dest.tree
        )
        dest.verify(job, saved.doc)
        if (special) check(R5.feed(base, token, id).permits(job.space))
        R5.receipt(base, token, job, saved.proof, true)
        val done = journal.save(saved.copy(phase = "done", proof = ""))
        ReceiveLog.upsert(scope, job.item("done", job.size, r = done))
        runCatching { Notifier.received(c, done.doc.name, job.space.title, tree, done.doc.id) }
        if (job.space == Space.BACKUP) {
            runCatching {
                    val policy = R5.feed(base, token, id)
                    check(policy.backup && Spaces.open(c, job).tree == dest.tree)
                    dest.verify(job, done.doc)
                    val confirmed = journal.backups(tree)
                    val candidates = rotationCandidates(confirmed, done, policy.keep)
                    // A missing retained archive must never count towards the retention floor.
                    if (candidates.isNotEmpty()) {
                        val retained =
                            confirmed.distinctBy { it.doc.id }.filterNot { it in candidates }
                        check(retained.size >= policy.keep)
                        retained.forEach { dest.verify(it.job, it.doc) }
                    }
                    for (old in candidates) {
                        active()
                        val current = R5.feed(base, token, id)
                        check(
                            current.backup &&
                                current.keep == policy.keep &&
                                Spaces.open(c, job).tree == dest.tree
                        )
                        dest.verify(job, done.doc)
                        dest.removeBackup(old.job, old.doc)
                        journal.save(old.copy(phase = "rotated"))
                    }
                }
                .onFailure { ReceiveLog.lastError = "备份已保存，轮换未完成，旧文件保留待核对" }
        }
    }
}

data class Receipt(
    val job: Inbound,
    val tree: String,
    val doc: LocalDoc,
    val proof: String,
    val phase: String,
) {
    fun json() =
        JSONObject()
            .put("id", job.id)
            .put("name", job.name)
            .put("size", job.size)
            .put("hash", job.hash)
            .put("sender", job.sender)
            .put("space", job.space.name)
            .put("spaceTitle",job.space.title)
            .put("category",job.category)
            .put("attempt", job.attempt)
            .put("folder", job.folder)
            .put("created", job.created)
            .put("tree", tree)
            .put("doc", doc.id)
            .put("local", doc.name)
            .put("receipt", proof)
            .put("phase", phase)
            .toString()

    companion object {
        fun parse(text: String): Receipt {
            val j = JSONObject(text)
            val job =
                Inbound(
                    j.getString("id"),
                    j.getString("name"),
                    j.getLong("size"),
                    j.getString("hash"),
                    j.getString("sender"),
                    Space.valueOf(j.getString("space"),j.optString("spaceTitle")),
                    j.getInt("attempt"),
                    j.getString("folder"),
                    j.getString("created"),
                    j.optString("category"),
                )
            return Receipt(
                job,
                j.getString("tree"),
                LocalDoc(j.getString("doc"), j.getString("local"), false),
                j.getString("receipt"),
                j.getString("phase"),
            )
        }
    }
}

class Journal(c: Context, account: String) {
    val prefix = "receive.$account."
    private val p = securePrefs(c)

    fun read(job: Inbound) =
        p.getString(prefix + job.key, null)?.let(Receipt::parse)?.also {
            // Before alpha.2 normal tasks carried no creation time. Accept only this
            // optional display-field difference. Keep content, attempt and space pinned.
            val stored = it.job
            val created =
                if (
                    job.space == Space.NORMAL && (stored.created.isBlank() || job.created.isBlank())
                )
                    job.created
                else stored.created
            check(stored.copy(sender = job.sender, created = created) == job)
        }

    fun save(r: Receipt): Receipt {
        check(p.edit().putString(prefix + r.job.key, r.json()).commit())
        return r
    }

    private fun rows() =
        p.all.filterKeys { it.startsWith(prefix) }.values.map { Receipt.parse(it as String) }

    fun pending() = rows().filter { it.phase == "saved" }.map { it.job }

    fun backups(tree: String) =
        rows().filter { it.phase == "done" && it.tree == tree && it.job.space == Space.BACKUP }
}

fun rotationCandidates(rows: List<Receipt>, new: Receipt, keep: Int): List<Receipt> {
    if (new.phase != "done" || new.job.space != Space.BACKUP || keep !in 1..100) return emptyList()
    val eligible =
        rows
            .filter { it.phase == "done" && it.tree == new.tree && it.job.space == Space.BACKUP }
            .distinctBy { it.doc.id }
            .sortedByDescending { java.time.Instant.parse(it.job.created) }
    if (new !in eligible.take(keep)) return emptyList()
    return eligible.drop(keep).filter { it.doc.id != new.doc.id && it.job.key != new.job.key }
}
