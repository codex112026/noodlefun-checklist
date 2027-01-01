package com.lotus.homedrop

import android.content.Context
import android.net.Uri
import java.io.File
import java.time.LocalDate
import java.util.UUID
import org.json.JSONObject

/** All targets share one immutable file. Each owns an independent resumable upload session. */
object UploadQueue {
    val lock = kotlinx.coroutines.sync.Mutex()

    private fun directory(c: Context) = File(c.noBackupFilesDir, "outgoing").also { it.mkdirs() }

    // Read both legacy out.account.UUID and out.account.UUID.index keys.
    private fun payload(key: String) = UUID.fromString(key.split('.')[2]).toString()

    internal fun prepareBatch(
        c: Context,
        account: String,
        selection: Selection,
        sender: String,
        targets: List<SendTarget>,
        date: LocalDate = LocalDate.now(),
        checkActive: () -> Unit = {},
    ): List<UploadItem> {
        require(account.isNotBlank() && '.' !in account && targets.isNotEmpty())
        require(targets.distinctBy { it.id }.size == targets.size)
        require(
            targets.all {
                it.id != WEB_PICKUP &&
                    (it.id.isNotBlank() || (it.id.isEmpty() && targets.size == 1))
            }
        )
        val local = File(directory(c), UUID.randomUUID().toString())
        synchronized(this) {
            check(local.createNewFile())
            preparing.add(local.name)
        }
        try {
            val singleName =
                local.outputStream().use { out ->
                    val result = selection.writeTo(c, out, checkActive)
                    out.fd.sync()
                    result
                }
            val items =
                targets.mapIndexed { index, target ->
                    create(
                        c,
                        "out.$account." + local.name + "." + index,
                        local,
                        singleName ?: archiveName(sender, target, date),
                        target.id,
                        target.label,
                    )
                }
            checkActive()
            val edit = securePrefs(c).edit()
            items.forEach { edit.putString(it.session.key, row(it)) }
            if (!edit.commit()) {
                val rollback = securePrefs(c).edit()
                items.forEach { rollback.remove(it.session.key) }
                check(rollback.commit()) { "发送队列未能回滚，请检查存储" }
                error("无法保存发送队列")
            }
            return items
        } catch (e: Throwable) {
            local.delete()
            throw e
        } finally {
            synchronized(this) { preparing.remove(local.name) }
        }
    }

    private val preparing = hashSetOf<String>()

    private fun row(item: UploadItem) =
        JSONObject()
            .put("name", item.name)
            .put("target", item.deviceId)
            .put("recipient", item.recipient)
            .put("size", item.size)
            .put("time", item.recordTime)
            .put("id", item.session.uploadId)
            .put("digest", item.session.finishDigest)
            .put("manualRetry",item.session.manualRetry)
            .toString()

    private fun create(
        c: Context,
        key: String,
        file: File,
        name: String,
        target: String,
        recipient: String,
    ): UploadItem {
        val item = UploadItem(Uri.fromFile(file), name, file.length())
        item.kind = "queued"
        item.target = if (target.isEmpty()) "web" else "device"
        item.recipient = recipient
        item.deviceId = target
        item.session.deviceId = target
        item.session.key = key
        item.session.persist = {
            check(securePrefs(c).edit().putString(key, row(item)).commit()) { "无法保存发送进度" }
        }
        return item
    }

    @Synchronized
    fun restore(c: Context, account: String): List<UploadItem> {
        val all = securePrefs(c).all.filterKeys { it.startsWith("out.") }
        val referenced = all.keys.mapTo(hashSetOf(), ::payload)
        // Reap only UUID files owned by this queue, never provider files or a live writer.
        directory(c).listFiles()?.forEach { file ->
            if (
                file.isFile &&
                    file.name !in referenced &&
                    file.name !in preparing &&
                    runCatching { UUID.fromString(file.name).toString() == file.name }
                        .getOrDefault(false)
            )
                file.delete()
        }
        return all.filterKeys { it.startsWith("out.$account.") }
            .map { (key, row) ->
                val j = JSONObject(row as String)
                val file = File(directory(c), payload(key))
                create(
                        c,
                        key,
                        file,
                        j.getString("name"),
                        j.getString("target"),
                        j.optString("recipient"),
                    )
                    .also { item ->
                        item.session.uploadId = j.optString("id").takeIf { it.isNotBlank() }
                        item.session.finishDigest = j.optString("digest").takeIf { it.isNotBlank() }
                        item.session.manualRetry=j.optBoolean("manualRetry")
                        if(item.session.manualRetry){item.kind="error";item.error="请核对历史后手动继续发送"}
                        item.recordTime = j.getLong("time")
                        if (!file.isFile || file.length() != j.getLong("size")) {
                            item.kind = "lost"
                            item.error = "本地发送副本损坏，请核对历史后重选"
                        }
                    }
            }
    }

    @Synchronized
    fun finish(c: Context, item: UploadItem): Boolean {
        val key = item.session.key
        val id = payload(key)
        val file = File(directory(c), id)
        check(Uri.fromFile(file) == item.uri)
        val prefs = securePrefs(c)
        if (!prefs.edit().remove(key).commit()) return false
        if (prefs.all.keys.any { it.startsWith("out.") && payload(it) == id }) return true
        return !file.exists() || file.delete()
    }
}
