package com.lotus.homedrop

import java.io.*
import java.security.MessageDigest
import java.time.Instant
import java.util.Base64
import java.util.concurrent.TimeUnit
import okhttp3.*
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONObject

class ApiFailure(val code: Int, val identityDenied: Boolean = false) :
    IOException(
        when (code) {
            401 -> "身份失效，请联系管理员恢复"
            403 -> "暂未获授权"
            404 -> "任务或授权已变化"
            409 -> "状态冲突，请刷新"
            410 -> "服务器文件已不可用"
            507 -> "服务器空间不足"
            else -> "服务器响应 HTTP $code"
        }
    )

object R5 {
    private val http =
        OkHttpClient.Builder()
            .connectTimeout(10, TimeUnit.SECONDS)
            .readTimeout(50, TimeUnit.SECONDS)
            .callTimeout(65, TimeUnit.SECONDS)
            .retryOnConnectionFailure(false)
            .followRedirects(false)
            .followSslRedirects(false)
            .build()
    private val stream = http.newBuilder().callTimeout(0, TimeUnit.SECONDS).build()

    fun request(
        base: String,
        path: String,
        token: String?,
        method: String = "GET",
        body: String? = null,
        ready: Boolean = false,
    ): Request {
        require(base.startsWith("https://") && ServerResolver.isAllowed(base)) { "设备 API 必须使用可信 HTTPS" }
        val b = Request.Builder().url(base.trimEnd('/') + path)
        if (token != null) b.header("Authorization", "Bearer $token")
        if (ready) b.header("X-Destination-Ready", "true")
        val data = body ?: if (method == "POST") "" else null
        return b.method(method, data?.toRequestBody("application/json".toMediaType())).build()
    }

    fun call(
        base: String,
        path: String,
        token: String? = null,
        method: String = "GET",
        body: String? = null,
    ): String =
        http.newCall(request(base, path, token, method, body)).execute().use {
            if (!it.isSuccessful) {
                // Both rejection and credential withdrawal return this exact Server response.
                // A proxy error page is not evidence that the credential was revoked.
                val denied = path == "/api/v1/devices/me" && it.code == 401 &&
                    runCatching { JSONObject(it.peekBody(4096).string()).optString("error") == "unauthorized" }.getOrDefault(false)
                throw ApiFailure(it.code, denied)
            }
            it.body?.string().orEmpty()
        }

    /** A real, read-only request with the socket route observed by OkHttp.
     * Proxy sockets are not evidence of a direct LAN server connection.
     */
    internal data class ConnectionRead(val code: Int, val json: JSONObject, val isLan: Boolean)

    internal fun connectionRead(base: String, path: String, token: String?, timeoutMs: Long): ConnectionRead {
        require(path == "/api/v1/health" || path == "/api/v1/devices/me")
        var local = false
        val client = http.newBuilder()
            .connectTimeout(timeoutMs, TimeUnit.MILLISECONDS)
            .readTimeout(timeoutMs, TimeUnit.MILLISECONDS)
            .callTimeout(timeoutMs, TimeUnit.MILLISECONDS)
            .eventListener(object : EventListener() {
                override fun connectionAcquired(call: Call, connection: Connection) {
                    val route = connection.route()
                    local = route.proxy.type() == java.net.Proxy.Type.DIRECT &&
                        ServerResolver.isLocalAddress(route.socketAddress.address)
                }
            }).build()
        return client.newCall(request(base, path, token)).execute().use {
            ConnectionRead(it.code, JSONObject(it.body?.string().orEmpty()), local)
        }
    }

    fun download(
        base: String,
        path: String,
        token: String,
        ready: Boolean,
        consume: (Response) -> Unit,
    ) {
        stream.newCall(request(base, path, token, ready = ready)).execute().use {
            if (it.code != 200) throw ApiFailure(it.code)
            consume(it)
        }
    }

    fun identity(json: JSONObject, previous: String): String {
        val id = json.getString("deviceId")
        require(id.isNotBlank() && (previous.isEmpty() || id == previous)) { "身份与原设备不符" }
        return id
    }

    fun feed(base: String, token: String, id: String): Feed {
        require(base.startsWith("https://"))
        return Feed.parse(JSONObject(call(base, "/api/v1/delivery?applications=1", token)), id)
    }

    fun receipt(base: String, token: String, job: Inbound, proof: String, success: Boolean) {
        val data = JSONObject().put("sha256", job.hash)
        val path =
            if (job.space == Space.NORMAL) {
                require(success)
                "/api/v1/transfers/${job.id}/complete"
            } else {
                require(base.startsWith("https://") && proof.matches(Regex("[a-f0-9]{48}")))
                data.put("receipt", proof).put("result", if (success) "saved" else "failed")
                "/api/v1/delivery/${job.id}/receipt"
            }
        val reply = JSONObject(call(base, path, token, "POST", data.toString()))
        if (job.space == Space.NORMAL) check(reply.getString("status") == "completed")
        else check(reply.getString("state") == if (success) "delivered" else "retry")
    }
}

/** Dedicated directories use stable application IDs, not display names. */
class Space private constructor(val title: String, val role: String, val category: String = "") {
    val application get() = role == "checklist" || role.startsWith("app:")
    val ordinal get() = if (this == NORMAL) 0 else if (this == BACKUP) 2 else 1
    val name: String get() = when (role) {
        "normal" -> "NORMAL"
        "backup" -> "BACKUP"
        "checklist" -> "CHECK"
        else -> role
    } + if (category.isEmpty()) "" else "#$category"
    fun forCategory(value: String): Space {
        require(application && idPattern.matches(value))
        return Space("$title · $value", role, value)
    }
    override fun equals(other: Any?) = other is Space && other.role == role && other.category == category
    override fun hashCode() = 31 * role.hashCode() + category.hashCode()
    companion object {
        val NORMAL = Space("普通文件", "normal")
        val CHECK = Space("Checklist 单据", "checklist") // legacy server/receipt compatibility
        val BACKUP = Space("Server 备份", "backup")
        val entries = listOf(NORMAL, CHECK, BACKUP)
        private val idPattern = Regex("[a-z][a-z0-9_-]{0,47}")
        fun app(id: String, title: String): Space {
            require(idPattern.matches(id) && id != "backup" && title.isNotBlank())
            return Space(title, if (id == "checklist") id else "app:$id")
        }
        fun validCategory(id: String) = idPattern.matches(id)
        fun valueOf(value: String, title: String = ""): Space {
            val encoded = value.substringBefore('#')
            val space = when(encoded) {
                "NORMAL" -> NORMAL
                "CHECK" -> if(title.isEmpty()) CHECK else app("checklist", title)
                "BACKUP" -> BACKUP
                else -> {
                    require(encoded.startsWith("app:"))
                    val id = encoded.removePrefix("app:")
                    app(id, title.ifBlank { id })
                }
            }
            return if(value.contains('#')) space.forCategory(value.substringAfter('#')) else space
        }
    }
}

fun segment(value: String): String {
    require(
        value.isNotBlank() &&
            value == value.trim() &&
            value != "." &&
            value != ".." &&
            !value.endsWith('.') &&
            value.none { it.isISOControl() || it in "/\\:*?\"<>|" } &&
            !Regex("(?i)%2e|%2f|%5c").containsMatchIn(value)
    ) {
        "文件名或分类不安全"
    }
    return value
}

fun overlaps(first: String, second: String): Boolean {
    val a = first.trimEnd('/').lowercase()
    val b = second.trimEnd('/').lowercase()
    return a == b ||
        a.startsWith("$b/") ||
        b.startsWith("$a/") ||
        (a.endsWith(':') && b.startsWith(a)) ||
        (b.endsWith(':') && a.startsWith(b))
}

fun ByteArray.hex() = joinToString("") { "%02x".format(it.toInt() and 255) }

fun fingerprint(value: String) =
    MessageDigest.getInstance("SHA-256").digest(value.toByteArray()).hex()

data class Inbound(
    val id: String,
    val name: String,
    val size: Long,
    val hash: String,
    val sender: String,
    val space: Space = Space.NORMAL,
    val attempt: Int = 1,
    val folder: String = "",
    val created: String = "",
    val category: String = "",
) {
    val key
        get() = "${space.role}.$id.$attempt"

    val dirs
        get() = if (folder.isEmpty()) emptyList() else folder.split('/').map(::segment)

    init {
        require(
            id.matches(Regex("[0-9a-f]{32}")) &&
                hash.matches(Regex("[a-f0-9]{64}")) &&
                size >= 0 &&
                attempt > 0
        )
        segment(name)
        require(dirs.size <= 4)
        if (space == Space.BACKUP)
            require(
                folder.isEmpty() &&
                    name.matches(Regex("HomeDrop-[0-9]{8}-[0-9]{6}-${id.take(8)}[.]enc"))
            )
        require(category.isEmpty() || space.application && Space.validCategory(category))
    }

    fun copyChecked(input: InputStream, out: OutputStream? = null, progress: (Long) -> Unit = {}) {
        val md = MessageDigest.getInstance("SHA-256")
        var count = 0L
        val buf = ByteArray(65536)
        while (true) {
            if (Thread.currentThread().isInterrupted) throw InterruptedIOException()
            val n = input.read(buf)
            if (n < 0) break
            count += n
            check(count <= size) { "文件超出任务长度" }
            md.update(buf, 0, n)
            out?.write(buf, 0, n)
            progress(count)
        }
        check(count == size && md.digest().hex() == hash) { "文件长度或 SHA-256 不符" }
    }
}

data class Feed(
    val check: Boolean = false,
    val backup: Boolean = false,
    val keep: Int = 0,
    val jobs: List<Inbound> = emptyList(),
    val applications: List<Space> = emptyList(),
    val appDisplayNames: Map<String,String> = emptyMap(),
) {
    val appSpaces get() = (applications + if (check && applications.none { it.role == "checklist" }) listOf(Space.CHECK) else emptyList()).distinct()
    val spaces get() = listOf(Space.NORMAL) + appSpaces + Space.BACKUP
    fun permits(s: Space) = when {
        s == Space.NORMAL -> true
        s == Space.BACKUP -> backup
        else -> appSpaces.any { it.role == s.role }
    }
    companion object {
        fun parse(j: JSONObject, id: String): Feed {
            val appJson = j.optJSONArray("applications")
            val apps = (0 until (appJson?.length() ?: 0)).map { i ->
                val o = appJson!!.getJSONObject(i)
                Space.app(o.getString("id"), o.getString("name"))
            }
            require(apps.distinct().size == apps.size)
            val flags = Feed(j.getBoolean("checklist"), j.getBoolean("backup"), j.optInt("backupKeep"), applications=apps,appDisplayNames=apps.associate { it.role to it.title })
            val a = j.optJSONArray("jobs") ?: return flags
            val jobs = (0 until a.length()).map { i ->
                val o = a.getJSONObject(i)
                val space = flags.spaces.single { it.role == o.getString("Role") && it != Space.NORMAL }
                require(flags.permits(space) && o.getString("Target") == id)
                require(o.getString("State") in setOf("waiting", "downloading", "retry"))
                val task = o.getString("Task")
                require(task.matches(Regex("[a-zA-Z0-9_-]{1,100}")))
                if (space == Space.BACKUP) require(task == o.getString("ID"))
                val created = o.getString("Created")
                Instant.parse(created)
                Inbound(o.getString("ID"), o.getString("Name"), o.getLong("Size"), o.getString("SHA256"),
                    space.title, space, o.getInt("Attempt"), o.optString("Folder"), created, o.optString("Category"))
            }
            return flags.copy(jobs = jobs)
        }
    }
}

fun checkEnvelope(input: InputStream) {
    val data = DataInputStream(input)
    val magic = ByteArray(8).also(data::readFully)
    check(String(magic, Charsets.US_ASCII) == "HDROP5A1")
    val n = data.readInt()
    check(n in 1..8192)
    val h = JSONObject(String(ByteArray(n).also(data::readFully), Charsets.UTF_8))
    check(
        h.getInt("Format") == 1 &&
            h.getString("Version").isNotBlank() &&
            h.getString("KeyID").matches(Regex("[a-f0-9]{64}")) &&
            Base64.getDecoder().decode(h.getString("Wrapped")).size >= 384 &&
            data.read() != -1
    )
}

data class LinkResult(val device: RegisteredDevice, val enable: Boolean, val failure: String?)

suspend fun linkBatch(
    devices: List<RegisteredDevice>,
    enable: Boolean,
    apply: suspend (RegisteredDevice) -> Unit,
): List<LinkResult> =
    devices
        .filterNot { it.isSelf }
        .distinctBy { it.deviceId }
        .map {
            try {
                apply(it)
                LinkResult(it, enable, null)
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Exception) {
                LinkResult(it, enable, if (e is ApiFailure) e.message else "连接中断，请重试")
            }
        }
