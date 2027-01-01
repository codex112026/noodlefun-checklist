package com.lotus.homedrop

import android.content.Context
import android.net.Uri
import java.io.IOException
import java.io.InputStream
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest
import org.json.JSONObject

/**
 * A failure worth showing to the user. [canResume] means "continue" will pick up where it stopped.
 */
class UploadFailure(message: String, val canResume: Boolean) : Exception(message)

/**
 * Remembers the server-side upload session so a manual retry continues instead of starting over.
 */
class UploadSession {
    var key = ""
    var persist: () -> Unit = {}
    var finishDigest: String? = null
    var manualRetry: Boolean = false
    @Volatile var uploadId: String? = null
    @Volatile var deviceId: String? = null
}

class UploadResult(val serverId: String, val pickupCode: String?, val pickupToken: String?)

class PeerState(val paired: Boolean, val online: Boolean, val name: String, val deviceId: String)

/** What the server knows about a file this device sent. */
class SentInfo(
    val status: String,
    val downloaded: Boolean,
    val downloadedVia: String,
    val pickupCode: String?,
    val pickupToken: String?,
)

data class TransferHistory(
    val id: String,
    val name: String,
    val size: Long,
    val status: String,
    val senderName: String,
    val recipientName: String,
    val createdAt: String,
    val downloaded: Boolean,
    val downloadedVia: String,
    val pickupCode: String?,
    val pickupToken: String?,
    val payloadAvailable: Boolean,
    val receivedAt: String? = null,
    val kind: String = "device",
)

/**
 * Uploads a file through the server's resumable chunk API (/api/v1/uploads). Short network drops
 * are retried automatically from the byte the server already holds, so a flaky mobile connection
 * does not force the whole file to be sent again.
 */
object Uploader {
    private const val MAX_ATTEMPTS = 10
    private const val DEFAULT_CHUNK = 8L * 1024 * 1024

    private class Reply(val code: Int, val json: JSONObject?)

    private fun readReply(c: HttpURLConnection): Reply {
        val code = c.responseCode
        val stream = if (code in 200..299) c.inputStream else c.errorStream
        val text = stream?.bufferedReader()?.use { it.readText() } ?: ""
        val json =
            try {
                if (text.isBlank()) null else JSONObject(text)
            } catch (e: Exception) {
                null
            }
        return Reply(code, json)
    }

    private fun open(method: String, url: String, token: String): HttpURLConnection {
        require(URL(url).protocol == "https") { "设备凭证必须通过 HTTPS 传输" }
        val c = URL(url).openConnection() as HttpURLConnection
        c.instanceFollowRedirects = false
        c.requestMethod = method
        c.connectTimeout = 15_000
        c.readTimeout = 120_000
        c.setRequestProperty("Authorization", "Bearer $token")
        c.setRequestProperty("Accept", "application/json")
        return c
    }

    private fun jsonCall(method: String, url: String, token: String, body: JSONObject?): Reply {
        val c = open(method, url, token)
        try {
            if (body != null) {
                val bytes = body.toString().toByteArray(Charsets.UTF_8)
                c.doOutput = true
                c.setRequestProperty("Content-Type", "application/json")
                c.setFixedLengthStreamingMode(bytes.size)
                c.outputStream.use { it.write(bytes) }
            }
            return readReply(c)
        } finally {
            c.disconnect()
        }
    }

    private fun putChunk(
        url: String,
        token: String,
        buf: ByteArray,
        len: Int,
        onBytes: (Int) -> Unit,
    ): Reply {
        val c = open("PUT", url, token)
        try {
            c.doOutput = true
            c.setRequestProperty("Content-Type", "application/octet-stream")
            c.setFixedLengthStreamingMode(len)
            c.outputStream.use { out ->
                var written = 0
                while (written < len) {
                    val n = minOf(64 * 1024, len - written)
                    out.write(buf, written, n)
                    written += n
                    onBytes(written)
                }
                out.flush()
            }
            return readReply(c)
        } finally {
            c.disconnect()
        }
    }

    private fun message(code: Int, json: JSONObject?): String =
        when (code) {
            409 -> "链接或上传状态冲突，请刷新"
            401,
            403 -> "设备凭证无效，请联系管理员恢复"
            507 -> json?.optString("error")?.takeIf { it.isNotBlank() } ?: "服务器存储空间已满，请稍后再试"
            413 -> "文件超过服务器允许的大小"
            422 -> "服务器校验文件失败，请重新发送"
            else -> "服务器返回 $code"
        }

    /** Reads the shared file at arbitrary offsets without loading it into memory. */
    private class Source(private val context: Context, private val uri: Uri) {
        private var stream: InputStream? = null
        private var position = 0L

        fun read(offset: Long, buf: ByteArray, len: Int) {
            if (stream == null || offset != position) reopen(offset)
            val s = stream ?: throw IOException("无法读取所选文件")
            var done = 0
            while (done < len) {
                val n = s.read(buf, done, len - done)
                if (n < 0) throw IOException("文件比预期短，可能在发送过程中被修改")
                done += n
            }
            position = offset + len
        }

        private fun reopen(offset: Long) {
            stream?.close()
            val s = context.contentResolver.openInputStream(uri) ?: throw IOException("无法读取所选文件")
            var skipped = 0L
            while (skipped < offset) {
                val n = s.skip(offset - skipped)
                if (n > 0) {
                    skipped += n
                } else {
                    if (s.read() < 0) throw IOException("文件比预期短，可能在发送过程中被修改")
                    skipped += 1
                }
            }
            stream = s
            position = offset
        }

        fun close() {
            try {
                stream?.close()
            } catch (e: Exception) {
                // nothing to do
            }
            stream = null
        }
    }

    /**
     * Running SHA-256 of the file in order; catches up (or restarts) if the upload position jumps.
     */
    private class HashTracker {
        var digest: MessageDigest = MessageDigest.getInstance("SHA-256")
        var upto = 0L

        fun catchUp(source: Source, target: Long) {
            if (upto > target) {
                digest = MessageDigest.getInstance("SHA-256")
                upto = 0
            }
            val tmp = ByteArray(1 shl 20)
            while (upto < target) {
                val n = minOf(tmp.size.toLong(), target - upto).toInt()
                source.read(upto, tmp, n)
                digest.update(tmp, 0, n)
                upto += n
            }
        }

        fun feed(buf: ByteArray, len: Int) {
            digest.update(buf, 0, len)
            upto += len
        }

        fun hex(): String = digest.digest().hex()
    }

    private fun backoff(attempt: Int) {
        val seconds = minOf(1L shl minOf(attempt, 5), 30L)
        try {
            Thread.sleep(seconds * 1000)
        } catch (e: InterruptedException) {
            throw UploadFailure("上传已取消，可点“继续发送”接着传", true)
        }
    }

    /**
     * target is "device" (the paired device) or "web" (a pickup code). Blocking: call from a
     * background thread. [onProgress] receives the number of bytes the server has plus those
     * currently being sent.
     */
    fun upload(
        context: Context,
        base: String,
        token: String,
        uri: Uri,
        name: String,
        size: Long,
        target: String,
        deviceId: String,
        pickup: Boolean,
        session: UploadSession,
        route: (Boolean) -> String = { base },
        retryNotice: (Int) -> Unit = {},
        onProgress: (Long) -> Unit,
    ): UploadResult {
        var root = route(false).trim().trimEnd('/')
        var chunk = DEFAULT_CHUNK
        var offset = 0L

        fun missingSession(id:String):Nothing {
            val confirmation=jsonCall("GET","$root/api/v1/transfers/$id/known",token,null)
            if(confirmation.code!=200 || confirmation.json?.has("known")!=true || confirmation.json.optBoolean("known",true)) throw UploadFailure("无法确认原任务不存在，已保留发送编号",true)
            session.uploadId=null;session.finishDigest=null;session.manualRetry=true;session.persist()
            throw UploadFailure("原上传会话已过期；文件已保留。请核对历史后手动继续发送",true)
        }

        // 1. open (or reopen) the session
        try {
            var id = session.uploadId
            val pinnedDeviceId = session.deviceId ?: deviceId.also { session.deviceId = it }
            if (id != null) {
                val saved = session.finishDigest
                if (saved != null) {
                    session.persist()
                    val r =
                        jsonCall(
                            "POST",
                            "$root/api/v1/uploads/$id/finish",
                            token,
                            JSONObject().put("sha256", saved),
                        )
                    if(r.code==404)missingSession(id)
                    if (r.code !in 200..201) throw UploadFailure(message(r.code, r.json), true)
                    check(r.json?.getString("id") == id)
                    return UploadResult(
                        id,
                        r.json?.optString("pickupCode")?.ifBlank { null },
                        r.json?.optString("pickupToken")?.ifBlank { null },
                    )
                }
                val r = jsonCall("GET", "$root/api/v1/uploads/$id", token, null)
                when {
                    r.code in 200..299 -> {
                        offset = r.json?.optLong("received", 0L) ?: 0L
                        chunk = r.json?.optLong("chunkSize", chunk) ?: chunk
                    }
                    r.code == 404 -> missingSession(id)
                    else -> throw UploadFailure(message(r.code, r.json), true)
                }
            }
            if (id == null) {
                val body =
                    JSONObject()
                        .put("name", name)
                        .put("size", size)
                        .put("target", target)
                        .put("deviceId", pinnedDeviceId)
                        .put("pickup", pickup)
                val r = jsonCall("POST", "$root/api/v1/uploads", token, body)
                if (r.code != 201) throw UploadFailure(message(r.code, r.json), false)
                id =
                    r.json?.optString("id")?.takeIf { it.isNotBlank() }
                        ?: throw UploadFailure("服务器没有返回上传编号", false)
                chunk = r.json?.optLong("chunkSize", chunk) ?: chunk
                offset = 0
                session.uploadId = id
                session.persist()
            }
        } catch (e: IOException) {
            throw UploadFailure("网络错误：${e.message ?: "连接失败"}", session.uploadId != null)
        }
        val uploadId = session.uploadId ?: throw UploadFailure("服务器没有返回上传编号", false)
        if (chunk <= 0) chunk = DEFAULT_CHUNK
        require(chunk <= 64L * 1024 * 1024 && offset in 0..size)
        onProgress(offset)

        val source = Source(context, uri)
        try {
            // 2. send chunks, resuming from whatever the server has after any failure
            val tracker = HashTracker()
            val buf = ByteArray(minOf(chunk, maxOf(size, 1L)).toInt())
            var attempts = 0
            while (offset < size) {
                root = route(false).trimEnd('/')
                val len = minOf(chunk, size - offset).toInt()
                try {
                    tracker.catchUp(source, offset)
                    source.read(offset, buf, len)
                } catch (e: IOException) {
                    throw UploadFailure("读取文件失败：${e.message}", true)
                }
                val base0 = offset
                try {
                    val r =
                        putChunk(
                            "$root/api/v1/uploads/$uploadId?offset=$offset",
                            token,
                            buf,
                            len,
                        ) { written ->
                            onProgress(base0 + written)
                        }
                    when {
                        r.code in 200..299 -> {
                            tracker.feed(buf, len)
                            offset = r.json?.optLong("received", offset + len) ?: (offset + len)
                            check(offset == base0 + len)
                            attempts = 0
                            onProgress(offset)
                        }
                        r.code == 409 -> {
                            if (++attempts > MAX_ATTEMPTS) throw UploadFailure("分块位置冲突，请稍后重试", true)
                            offset = r.json?.optLong("received", 0L) ?: 0L
                            require(offset in 0..size)
                            onProgress(offset)
                        }
                        r.code == 404 -> {
                            missingSession(uploadId)
                        }
                        r.code < 500 -> throw UploadFailure(message(r.code, r.json), true)
                        else -> throw IOException("服务器返回 ${r.code}")
                    }
                } catch (e: IOException) {
                    attempts += 1
                    if (attempts > MAX_ATTEMPTS) {
                        val pct = if (size > 0) offset * 100 / size else 0
                        throw UploadFailure("网络中断（已上传 $pct%），可点“继续发送”接着传", true)
                    }
                    retryNotice(attempts)
                    backoff(attempts)
                    root = route(true).trimEnd('/')
                    // Ask the server where it really is before trying again.
                    try {
                        val s = jsonCall("GET", "$root/api/v1/uploads/$uploadId", token, null)
                        if (s.code in 200..299) {
                            offset = s.json?.optLong("received", offset) ?: offset
                            onProgress(offset)
                        }
                    } catch (e2: IOException) {
                        // still offline: the next loop iteration will try again
                    }
                }
            }

            // 3. finish: the server verifies size and checksum, then publishes the transfer
            try {
                tracker.catchUp(source, size)
            } catch (e: IOException) {
                throw UploadFailure("读取文件失败：${e.message}", true)
            }
            val digest = tracker.hex()
            session.finishDigest = digest
            session.persist()
            var finishAttempts = 0
            while (true) {
                root = route(finishAttempts > 0).trimEnd('/')
                try {
                    val r =
                        jsonCall(
                            "POST",
                            "$root/api/v1/uploads/$uploadId/finish",
                            token,
                            JSONObject().put("sha256", digest),
                        )
                    if (r.code == 200 || r.code == 201) {
                        val sid = r.json?.optString("id")?.takeIf { it.isNotBlank() } ?: uploadId
                        val code = r.json?.optString("pickupCode")?.takeIf { it.isNotBlank() }
                        val qrToken = r.json?.optString("pickupToken")?.takeIf { it.isNotBlank() }
                        onProgress(size)
                        return UploadResult(sid, code, qrToken)
                    }
                    if(r.code==404)missingSession(uploadId)
                    if (r.code == 422) {
                        session.uploadId=null;session.finishDigest=null;session.manualRetry=true;session.persist()
                        throw UploadFailure("服务器校验文件失败，请重新发送", false)
                    }
                    if (r.code < 500) throw UploadFailure(message(r.code, r.json), true)
                    throw IOException("服务器返回 ${r.code}")
                } catch (e: IOException) {
                    finishAttempts += 1
                    if (finishAttempts > MAX_ATTEMPTS)
                        throw UploadFailure("上传已完成，但确认时网络中断，可点“继续发送”重试", true)
                    retryNotice(finishAttempts)
                    backoff(finishAttempts)
                }
            }
        } finally {
            source.close()
        }
    }

    /** Is the paired device reachable right now? null = could not ask. */
    fun fetchPeer(base: String, token: String): PeerState? {
        return try {
            val r = jsonCall("GET", "${base.trim().trimEnd('/')}/api/v1/devices/me", token, null)
            if (r.code !in 200..299) return null
            val peer = r.json?.optJSONObject("peer")
            PeerState(
                paired = r.json?.optBoolean("paired", false) ?: false,
                online = peer?.optBoolean("online", false) ?: false,
                name = peer?.optString("name") ?: "",
                deviceId = peer?.optString("deviceId") ?: "",
            )
        } catch (e: Exception) {
            null
        }
    }

    /**
     * What happened to the files this device sent: server id -> status, whether it was downloaded,
     * pickup info.
     */
    fun fetchSentStatuses(base: String, token: String): Map<String, SentInfo>? {
        return try {
            val r =
                jsonCall("GET", "${base.trim().trimEnd('/')}/api/v1/transfers/sent", token, null)
            if (r.code !in 200..299) return null
            val arr = r.json?.optJSONArray("items") ?: return emptyMap()
            val out = HashMap<String, SentInfo>()
            for (i in 0 until arr.length()) {
                val o = arr.getJSONObject(i)
                out[o.optString("id")] =
                    SentInfo(
                        status = o.optString("status"),
                        downloaded = o.optBoolean("downloaded", false),
                        downloadedVia = o.optString("downloadedVia"),
                        pickupCode = o.optString("pickupCode").takeIf { it.isNotBlank() },
                        pickupToken = o.optString("pickupToken").takeIf { it.isNotBlank() },
                    )
            }
            out
        } catch (e: Exception) {
            null
        }
    }

    fun fetchHistory(base: String, token: String, direction: String): List<TransferHistory>? {
        return try {
            val r =
                jsonCall(
                    "GET",
                    "${base.trim().trimEnd('/')}/api/v1/transfers/$direction",
                    token,
                    null,
                )
            if (r.code !in 200..299) null
            else {
                val arr = r.json?.optJSONArray("items") ?: org.json.JSONArray()
                (0 until arr.length()).map { i ->
                    val o = arr.getJSONObject(i)
                    TransferHistory(
                        o.optString("id"),
                        o.optString("name"),
                        o.optLong("size"),
                        o.optString("status"),
                        o.optString("senderName"),
                        o.optString("recipientName"),
                        o.optString("createdAt"),
                        o.optBoolean("downloaded"),
                        o.optString("downloadedVia"),
                        o.optString("pickupCode").takeIf { it.isNotBlank() },
                        o.optString("pickupToken").takeIf { it.isNotBlank() },
                        o.optBoolean("payloadAvailable"),
                        o.optString("receivedAt").takeIf { it.isNotBlank() },
                        o.optString("kind", "device"),
                    )
                }
            }
        } catch (e: Exception) {
            null
        }
    }

    fun reissuePickup(base: String, token: String, id: String): SentInfo? {
        return try {
            val r =
                jsonCall(
                    "POST",
                    "${base.trim().trimEnd('/')}/api/v1/transfers/$id/pickup",
                    token,
                    JSONObject(),
                )
            if (r.code !in 200..299) null
            else
                r.json?.let { o ->
                    SentInfo(
                        o.optString("status"),
                        o.optBoolean("downloaded"),
                        o.optString("downloadedVia"),
                        o.optString("pickupCode").takeIf { it.isNotBlank() },
                        o.optString("pickupToken").takeIf { it.isNotBlank() },
                    )
                }
        } catch (e: Exception) {
            null
        }
    }

    /** PNG of a QR code for [data], drawn by the server. */
    fun fetchQrPng(base: String, token: String, data: String): ByteArray? {
        return try {
            val url =
                "${base.trim().trimEnd('/')}/api/v1/qr?size=512&data=" +
                    java.net.URLEncoder.encode(data, "UTF-8")
            val c = open("GET", url, token)
            try {
                if (c.responseCode !in 200..299) null else c.inputStream.use { it.readBytes() }
            } finally {
                c.disconnect()
            }
        } catch (e: Exception) {
            null
        }
    }
}
