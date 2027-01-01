package com.lotus.homedrop

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import android.provider.OpenableColumns
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshots.SnapshotStateList
import java.io.File
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.json.JSONObject

data class RegisteredDevice(
    val deviceId: String,
    val name: String,
    val platform: String,
    val online: Boolean,
    val isSelf: Boolean,
    val lastSeen: String?,
    val linked: Boolean,
    val linkedToMe: Boolean = false,
    val presence:String=if(online)"online" else "offline",
)

suspend fun apiRequest(
    base: String,
    path: String,
    method: String,
    body: String?,
    token: String?,
): String = withContext(Dispatchers.IO) {
    try { R5.call(base, path, token, method, body) }
    catch (e: java.io.IOException) { if (e !is ApiFailure) ServerResolver.invalidate(); throw e }
}

/** One file this phone sent. */
class UploadItem(val uri: Uri, val name: String, val size: Long) {
    var acknowledgedAt by mutableLongStateOf(0L)
    var recipient by mutableStateOf("")
    var recordTime by mutableLongStateOf(if (uri == Uri.EMPTY) 0L else System.currentTimeMillis())
    /** uploading | waiting | delivered | expired | removed | error */
    var kind by mutableStateOf("uploading")
    var error by mutableStateOf<String?>(null)
    var sent by mutableLongStateOf(0L)
    var serverId by mutableStateOf<String?>(null)
    var pickupCode by mutableStateOf<String?>(null)
    var pickupToken by mutableStateOf<String?>(null)
    /** Explicit destination, pinned before the first network call. */
    var target by mutableStateOf("device")
    var deviceId by mutableStateOf("")
    var downloaded by mutableStateOf(false)
    var downloadedVia by mutableStateOf("")
    var viaLan by mutableStateOf(false)
    var peerWasOnline by mutableStateOf(false)
    val session = UploadSession()
}

fun parseHistoryTime(value: String): Long =
    try {
        java.time.Instant.parse(value).toEpochMilli()
    } catch (_: Exception) {
        0L
    }

fun formatBytes(n: Long): String =
    when {
        n < 0 -> "大小未知"
        n < 1024 -> "$n B"
        n < 1024 * 1024 -> String.format(java.util.Locale.getDefault(), "%.1f KB", n / 1024.0)
        n < 1024L * 1024 * 1024 ->
            String.format(java.util.Locale.getDefault(), "%.1f MB", n / 1024.0 / 1024.0)
        else ->
            String.format(java.util.Locale.getDefault(), "%.2f GB", n / 1024.0 / 1024.0 / 1024.0)
    }

fun queryNameAndSize(context: Context, uri: Uri): Pair<String, Long> {
    var name: String? = null
    var size = -1L
    try {
        context.contentResolver
            .query(uri, arrayOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE), null, null)
            ?.use { c ->
                if (c.moveToFirst()) {
                    val ni = c.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                    val si = c.getColumnIndex(OpenableColumns.SIZE)
                    if (ni >= 0 && !c.isNull(ni)) name = c.getString(ni)
                    if (si >= 0 && !c.isNull(si)) size = c.getLong(si)
                }
            }
    } catch (e: Exception) {
        // fall back to the last path segment below
    }
    if (uri.scheme == "file") {
        val file = uri.path?.let { File(it) }
        if (file != null && file.exists()) size = file.length()
    }
    val fallback = uri.lastPathSegment?.substringAfterLast('/') ?: "file"
    return Pair(name?.takeIf { it.isNotBlank() } ?: fallback, size)
}

fun describeUpload(item: UploadItem): String =
    when (item.kind) {
        "queued" -> "等待发送"
        "uploading" -> {
            val pct = if (item.size > 0) item.sent * 100 / item.size else 0L
            "上传中 $pct%（网络中断会自动续传）"
        }
        "waiting" ->
            when {
                item.target == "web" -> "已上传，等待对方在网页上取件"
                item.peerWasOnline -> "已上传，对方设备在线，会自动接收"
                else -> "已上传，对方设备不在线，上线后会自动接收（也可用取件码 / 二维码在浏览器下载）"
            }
        "delivered" -> if (item.target == "web") "已被取走" else "对方已接收"
        "expired" -> "已过期：对方一直没有接收，文件已从服务器删除"
        "removed" -> "已被管理员从服务器移除"
        else -> "失败：${item.error ?: "未知错误"}"
    }

/**
 * Everything the screens show, and everything they can do. Plain state + coroutines; the screens
 * only read fields and call functions, so they stay short.
 */
class HomeDropState(
    private val context: Context,
    private val scope: CoroutineScope,
    val pending: SnapshotStateList<IncomingShare>,
) {
    private val prefs = securePrefs(context)

    // ---- connection and identity
    var base by mutableStateOf(prefs.getString(Keys.SERVER_URL, DEFAULT_SERVER) ?: DEFAULT_SERVER)
    var lanUrl by mutableStateOf(prefs.getString(Keys.LAN_URL, "") ?: "")
    var device by mutableStateOf(prefs.getString(Keys.DEVICE_NAME, "Android") ?: "Android")
    var token by mutableStateOf(prefs.getString(Keys.DEVICE_TOKEN, "") ?: "")
    var status by mutableStateOf(if (token.isBlank()) "尚未连接" else "正在恢复设备身份…")
    var busy by mutableStateOf(false)
    var myId by mutableStateOf(prefs.getString("stableId", "").orEmpty())
    var foreground by mutableStateOf(true)
    var serverVersion by mutableStateOf("")
    var dark by mutableStateOf(prefs.getBoolean("darkR5", false))
    var roles by mutableStateOf(Feed())
    var normalOK by mutableStateOf(false)
        private set
    var folderChecked by mutableStateOf(false)
        private set
    private val checks=Mutex()
    private var checkedTree=""
    suspend fun checkNormal(force:Boolean=false)=checks.withLock{
        val value=Spaces.value(context,Space.NORMAL)
        val previous=normalOK
        val usable=withContext(Dispatchers.IO){
            Spaces.normalReady(context,force||value!=checkedTree)
        }
        if(value!=Spaces.value(context,Space.NORMAL))return@withLock
        checkedTree=if(usable)value else ""
        normalOK=usable
        folderChecked=true
        treeUri=value
        if(!previous&&usable&&ready())restoreQueue()
    }
    fun resume(): kotlinx.coroutines.Job {
        foreground=true
        return scope.launch{
            checkNormal(true)
            refreshIdentity()
            if(ready())refreshDevicesNow()
        }
    }
    var folders by mutableStateOf<Map<Space, String>>(emptyMap())
    var results by mutableStateOf<List<LinkResult>>(emptyList())
    var invalid by mutableStateOf(false)
    internal var identityState by mutableStateOf(if (token.isBlank()) IdentityState.UNREGISTERED else IdentityState.CHECKING)
        private set
    var serverReachable by mutableStateOf<Boolean?>(null)
        private set
    internal val directoryState get() = DirectoryState.of(folderChecked, treeUri, normalOK)
    private val lastProof get() = when {
        token.isBlank() || myId.isBlank() -> IdentityProof.UNKNOWN
        prefs.getBoolean("pendingApproval", false) -> IdentityProof.PENDING
        prefs.contains("pendingApproval") -> IdentityProof.AUTHORIZED
        else -> IdentityProof.UNKNOWN
    }
    private val identityChecks = Mutex()

    fun theme(on: Boolean) {
        dark = on
        prefs.edit().putBoolean("darkR5", on).apply()
    }

    fun testServer(url: String) {
        if (!url.startsWith("https://") || !ServerResolver.isAllowed(url)) {
            status = "设备连接需要可信 HTTPS；HTTP 地址仅保存为参考"
            return
        }
        scope.launch {
            status =
                try {
                    val j = JSONObject(apiRequest(url, "/api/v1/health", "GET", null, null))
                    val version = j.getString("version")
                    require(j.getString("instanceId").isNotBlank())
                    if (url == base) serverVersion = version
                    "服务器可达 · $version"
                } catch (_: Exception) {
                    "服务器不可用，请检查地址或网络"
                }
        }
    }

    var paired by mutableStateOf(false)
    var peerName by mutableStateOf("")
    var peerId by mutableStateOf("")
    var peerOnline by mutableStateOf(false)
    var devices by mutableStateOf<List<RegisteredDevice>>(emptyList())
    var devicesLoading by mutableStateOf(false)
    var devicesError by mutableStateOf<String?>(null)
    var devicesUpdatedAt by mutableStateOf<Long?>(null)
    var selectedDeviceId by mutableStateOf(prefs.getString("selected_device_id", "") ?: "")
    var deviceActionBusy by mutableStateOf(false)
    /** null = not known yet */
    var connected by mutableStateOf<Boolean?>(null)
    var activeAddress by mutableStateOf<String?>(null)
        private set
    var viaLan by mutableStateOf(false)
        private set
    val connectionLabel get() = ServerResolver.connectionLabel(activeAddress, viaLan)
    val lanWarning get() = ServerResolver.lanWarning(base, lanUrl)
    private fun observed(result: ServerResolver.Verified?) {
        activeAddress = result?.address
        viaLan = result?.read?.isLan == true
        serverReachable = result != null
    }

    // ---- receiving
    var treeUri by mutableStateOf(prefs.getString(Keys.RECEIVE_TREE_URI, "") ?: "")
    var remainingMs by mutableLongStateOf(0L)
    var lastCheck by mutableLongStateOf(0L)
    var scheduled by mutableStateOf(false)
    var instantFailed by mutableStateOf(false)
    var transitioning by mutableStateOf(false)
    var pendingLinks by mutableStateOf<Map<String, Boolean>>(emptyMap())
    var failedLinks by mutableStateOf<Map<String, Boolean>>(emptyMap())
    var receiveMode by mutableStateOf(ReceiveMode.current(context))
    var receivedItems by
        mutableStateOf<List<ReceivedItem>>(
            run {
                ReceiveLog.initialize(context)
                ReceiveLog.snapshot()
            }
        )
    var receiveError by mutableStateOf<String?>(ReceiveLog.lastError)

    // ---- sending
    val uploads = mutableStateListOf<UploadItem>()

    private fun historyDigest(value: String): String =
        java.security.MessageDigest.getInstance("SHA-256")
            .digest(value.toByteArray(Charsets.UTF_8))
            .joinToString("") { "%02x".format(it.toInt() and 255) }

    private fun hiddenSentKey(): String {
        val credentialScope = ReceiveLog.scope(context) ?: return "hidden_sent_unbound"
        return prefs.getString("sent_identity_$credentialScope", null)
            ?: "hidden_sent_scope_$credentialScope"
    }

    private fun bindSentHistory(expectedScope: String?, id: String) {
        if (expectedScope == null || ReceiveLog.scope(context) != expectedScope || id.isBlank())
            return
        val server = prefs.getString(Keys.SERVER_URL, DEFAULT_SERVER).orEmpty().trim().trimEnd('/')
        val stable = "hidden_sent_device_" + historyDigest(server + "\u0000" + id)
        val scoped = "hidden_sent_scope_$expectedScope"
        val legacy = "hidden_sent_" + historyDigest(token)
        val merged =
            prefs.getStringSet(stable, emptySet()).orEmpty() +
                prefs.getStringSet(scoped, emptySet()).orEmpty() +
                prefs.getStringSet(legacy, emptySet()).orEmpty()
        check(
            prefs
                .edit()
                .putStringSet(stable, merged)
                .putString("sent_identity_$expectedScope", stable)
                .remove(scoped)
                .remove(legacy)
                .commit()
        )
    }

    fun clearCompletedSentHistory() {
        if (token.isBlank()) return
        val completed = uploads.filter { it.kind in listOf("delivered", "expired", "removed") }
        val key = hiddenSentKey()
        val hidden = prefs.getStringSet(key, emptySet()).orEmpty().toMutableSet()
        hidden.addAll(completed.mapNotNull { it.serverId })
        if (!prefs.edit().putStringSet(key, hidden).commit()) {
            status = "无法保存历史清理设置，请重试"
            return
        }
        if (completed.any { it === qrItem }) closeQr()
        uploads.removeAll(completed.toSet())
        status = "已清空本地已结束发送记录，服务器历史及文件保留"
    }

    private val draining = UploadQueue.lock

    // ---- updates
    var updateInfo by mutableStateOf<UpdateInfo?>(null)
    var updateMessage by mutableStateOf("")
    var updateBusy by mutableStateOf(false)
    var autoUpdate by mutableStateOf(prefs.getBoolean(Keys.AUTO_UPDATE, true))

    // ---- QR dialog
    var serverReceivedHistory by mutableStateOf<List<TransferHistory>>(emptyList())
    var qrItem by mutableStateOf<UploadItem?>(null)
    var qrBitmap by mutableStateOf<Bitmap?>(null)

    val versionName: String
        get() = UpdateManager.currentVersionName(context)

    private var started = false

    /** Starts the background loops of the open app. Safe to call more than once. */
    fun start(sharing: Boolean = false) {
        if (started) return
        started = true
        scope.launch {
            withContext(Dispatchers.IO) { ReceiveMode.restore(context) }
            checkNormal(sharing)
            refreshIdentity()
            // Direct shares refresh the registry in Send before selecting any target.
            // Avoid competing history, receive and update calls during the short handoff.
            if (sharing) {
                if (ready() && pending.firstOrNull()?.direct != true) refreshDevicesNow()
                return@launch
            }
            if (token.isNotBlank()) {
                if (ready()) {
                    refreshDevicesNow()
                    refreshTransferHistory()
                    receiveNow(false)
                }
            }
            if (autoUpdate && ready()) maybeAutoCheckUpdate()
        }
        scope.launch { receiveLoop() }

        scope.launch { sentStatusLoop() }
        scope.launch { presenceLoop() }
    }

    private suspend fun effective(): ServerResolver.Resolved =
        withContext(Dispatchers.IO) { ServerResolver.resolve(context) }

    // ------------------------------------------------------------------ settings

    fun saveBasics(address: String, local: String) {
        val wan = address.trim().trimEnd('/')
        val lan = local.trim().trimEnd('/')
        if (token.isNotBlank() && base != wan) {
            status = "当前身份绑定原服务器，请先确认移除本机身份后再更换服务器"
            return
        }
        if (!wan.startsWith("https://") || !ServerResolver.isAllowed(wan)) {
            status = "服务器地址必须使用可信 HTTPS"
            return
        }
        if (lan.isNotEmpty() && !ServerResolver.isAllowed(lan)) {
            status = "局域网地址格式无效"
            return
        }
        if (wan != base) {
            prefs.edit().remove(Keys.SERVER_INSTANCE).remove(Keys.LAN_ADVERTISED).apply()
            serverVersion = ""
        }
        base = wan
        lanUrl = lan
        require(base.startsWith("https://") && ServerResolver.isAllowed(base))
        device = device.trim().ifEmpty { "Android" }
        if (
            !prefs
                .edit()
                .putString(Keys.SERVER_URL, wan)
                .putString(Keys.LAN_URL, lan)
                .putString(Keys.DEVICE_NAME, device)
                .commit()
        ) {
            status = "无法保存服务器设置，请检查存储"
            return
        }
        ServerResolver.invalidate()
        observed(null)
        status = ServerResolver.lanWarning(wan, lan) ?: "已保存"
        scope.launch { refreshIdentity() }
    }

    fun changeAutoUpdate(on: Boolean) {
        autoUpdate = on
        prefs.edit().putBoolean(Keys.AUTO_UPDATE, on).apply()
    }

    fun onFolderPicked(space: Space, uri: Uri) {
        scope.launch {
            val current = token
            status =
                try {
                    withContext(Dispatchers.IO) {
                        if (space != Space.NORMAL) {
                            val fresh = R5.feed(base, current, myId)
                            check(fresh.permits(space) && current == token && connected == true)
                        }
                        Spaces.select(context, space, uri, current)
                    }
                    treeUri = prefs.getString(Keys.RECEIVE_TREE_URI, "").orEmpty()
                    checkNormal(true)
                    refreshFolders()
                    "已授权 ${space.title} 目录"
                } catch (e: Exception) {
                    if (e is IllegalArgumentException) "请选择独立且不嵌套的目录" else "权限失效或目录不可用，请重新选择"
                }
        }
    }

    private suspend fun refreshFolders() {
        checkNormal()
        folders =
            withContext(Dispatchers.IO) {
                (roles.spaces + roles.appSpaces.flatMap { app ->
                  Spaces.categories(context,app) + roles.jobs.filter { it.space == app && it.category.isNotEmpty() }.map { app.forCategory(it.category) }
                }).distinct().associateWith { space ->
                    runCatching { Spaces.label(context, space) }.getOrDefault("授权失效，请重新选择")
                }
            }
    }

    fun receiveNow(manual: Boolean = true) {
        scope.launch {
            val active = token
            val result =
                withContext(Dispatchers.IO) { ReceiveEngine.pollOnce(context, manual = manual) }
            if (active != token) return@launch
            roles = ReceiveEngine.latest(context)
            status = if (result) "已刷新接收任务" else ReceiveLog.lastError ?: "接收处理中"
            refreshFolders()
        }
    }

    fun changeReceiveMode(mode: String) {
        if (mode == ReceiveMode.REALTIME && (!ready()||!normalOK)) return
        receiveMode = if (mode == ReceiveMode.REALTIME) ReceiveMode.SAVER else mode
        if (mode != ReceiveMode.REALTIME) remainingMs = 0
        transitioning = true
        scope.launch {
            receiveChanges.withLock {
                try {
                    withContext(Dispatchers.IO) {
                            ReceiveMode.apply(context, mode)
                            PollJobService.scheduled(context)
                        }
                        .let { scheduled = it }
                } finally {
                    transitioning = false
                }
            }
        }
    }

    private val receiveChanges = Mutex()

    private suspend fun syncReceiver(checkJob: Boolean) {
        remainingMs = ReceiveService.remaining()
        instantFailed = ReceiveService.startFailed
        if (checkJob) scheduled = withContext(Dispatchers.IO) { PollJobService.scheduled(context) }
        val account = ReceiveLog.scope(context)
        lastCheck = if (account == null) 0L else prefs.getLong("lastPoll_$account", 0L)
    }

    // ------------------------------------------------------------------ identity and pairing

    var pendingApproval by mutableStateOf(prefs.getBoolean("pendingApproval", false))
        private set

    private fun applyIdentity(json: JSONObject) {
        pendingApproval = json.optBoolean("pendingApproval", false)
        val stable = R5.identity(json, myId)
        val label = json.optString("name").ifBlank { device }
        if (
            prefs.getString("stableId", "") != stable ||
                prefs.getString(Keys.DEVICE_NAME, "") != label ||
                !prefs.contains("pendingApproval") || prefs.getBoolean("pendingApproval", false) != pendingApproval
        )
            check(
                prefs
                    .edit()
                    .putString("stableId", stable)
                    .putString(Keys.DEVICE_NAME, label)
                    .putBoolean("pendingApproval", pendingApproval)
                    .commit()
            )
        myId = stable
        device = label
        invalid = false
        paired = json.optBoolean("paired", false)
        val peer = json.optJSONObject("peer")
        peerName = peer?.optString("name") ?: ""
        peerId = peer?.optString("deviceId") ?: ""
        peerOnline = peer?.optBoolean("online", false) ?: false
    }

    fun refreshDevices() {
        if (token.isBlank()) {
            devices = emptyList()
            devicesError = "请先注册本机设备"
            return
        }
        if (devicesLoading) return
        scope.launch { refreshDevicesNow() }
    }

    private val devicesRefreshMutex = Mutex()

    suspend fun refreshDevicesNow() =
        devicesRefreshMutex.withLock {
            if (token.isBlank()) {
                devices = emptyList()
                devicesError = "请先注册本机设备"
                return@withLock
            }
            devicesLoading = true
            try {
                val r = effective()
                if (pendingApproval) {
                    refreshIdentity()
                    if (pendingApproval || token.isBlank()) {
                        devices = emptyList()
                        devicesError = status
                        return@withLock
                    }
                }
                val auth = token
                val json = JSONObject(apiRequest(r.baseUrl, "/api/v1/devices", "GET", null, auth))
                if (auth != token) return@withLock
                val items = json.optJSONArray("items")
                val result = mutableListOf<RegisteredDevice>()
                if (items != null) {
                    for (i in 0 until items.length()) {
                        val item = items.optJSONObject(i) ?: continue
                        result +=
                            RegisteredDevice(
                                deviceId = item.optString("deviceId"),
                                name = item.optString("name", "Unknown device"),
                                platform = item.optString("platform", "unknown"),
                                online = item.optString("presence",if(item.optBoolean("online",false))"online" else "offline")=="online",
                                presence=item.optString("presence",if(item.optBoolean("online",false))"online" else "offline"),
                                isSelf = item.optBoolean("isSelf", false),
                                lastSeen =
                                    item.optString("lastSeen").takeIf {
                                        it.isNotBlank() && it != "null"
                                    },
                                linked = item.optBoolean("linked", false),
                                linkedToMe = item.optBoolean("linkedToMe", false),
                            )
                    }
                }
                failedLinks =
                    failedLinks.filter { (id, target) ->
                        result.any { it.deviceId == id && it.linked != target }
                    }
                devices = result
                devicesError = null
                devicesUpdatedAt = System.currentTimeMillis()
                // Keep the explicit selection across refreshes; sending still requires a verified
                // link.
            } catch (e: kotlinx.coroutines.CancellationException) { throw e }
            catch (e: ApiFailure) {
                if (e.code == 401 || e.code == 403) refreshIdentity()
                devicesError =
                    if (e.code == 401 || e.code == 403) "设备暂未获授权，请联系管理员"
                    else "设备列表暂时不可用（HTTP " + e.code + "）"
            } catch (_: Exception) {
                devicesError = "网络暂不可用，设备列表未能更新"
            } finally {
                if(devicesError!=null)devices=devices.map{it.copy(online=false,presence="unknown")}
                devicesLoading = false
            }
        }

    fun batch(ids: Set<String>, enable: Boolean) {
        if (!normalOK || deviceActionBusy || !ready() || ids.isEmpty()) return
        deviceActionBusy = true
        val list = devices.filter { !it.isSelf && it.deviceId in ids }.distinctBy { it.deviceId }
        val auth = token
        pendingLinks = list.associate { it.deviceId to enable }
        results = emptyList()
        scope.launch {
            try {
                val root = runCatching { effective().baseUrl }.getOrNull()
                for (d in list) {
                    val result =
                        linkBatch(listOf(d), enable) {
                                check(auth == token)
                                val id = it.deviceId
                                require(id.matches(Regex("[A-Za-z0-9_-]+")))
                                apiRequest(
                                    checkNotNull(root),
                                    "/api/v1/devices/$id/link",
                                    if (enable) "POST" else "DELETE",
                                    null,
                                    auth,
                                )
                            }
                            .single()
                    if (token != auth) return@launch
                    results = results + result
                    pendingLinks = pendingLinks - d.deviceId
                    if (result.failure == null) {
                        devices =
                            devices.map {
                                if (it.deviceId == d.deviceId) it.copy(linked = enable) else it
                            }
                        failedLinks = failedLinks - d.deviceId
                    } else failedLinks = failedLinks + (d.deviceId to enable)
                }
                refreshDevicesNow()
                val success = results.filter { it.failure == null }.map { it.device.deviceId }
                if (enable && success.size == 1) selectedDeviceId = success.first()
                if (!enable && selectedDeviceId in success) selectedDeviceId = ""
                prefs.edit().putString("selected_device_id", selectedDeviceId).apply()
                status = "完成 ${success.size}/${results.size}，已排队文件不受影响"
            } finally {
                pendingLinks = emptyMap()
                deviceActionBusy = false
            }
        }
    }

    fun businessReady() = initializationReady(identityState, directoryState) && ready()

    fun ready() =
        identityState == IdentityState.AUTHORIZED && connected == true && !pendingApproval && !invalid && token.isNotBlank() && myId.isNotBlank()

    fun verifyIdentity() {
        scope.launch { refreshIdentity() }
    }

    suspend fun refreshIdentity() = identityChecks.withLock {
        val auth = token
        val origin = base
        val local = lanUrl
        fun current() = token == auth && base == origin && lanUrl == local
        if (auth.isBlank()) {
            identityState = IdentityState.UNREGISTERED
            connected = null
            try {
                val result = withContext(Dispatchers.IO) { ServerResolver.verify(context, null) }
                val health = result.read.json
                require(result.read.code in 200..299 && health.optString("instanceId").isNotBlank())
                if (current()) {
                    observed(result)
                    serverVersion = health.optString("version")
                }
            } catch (e: kotlinx.coroutines.CancellationException) { throw e }
            catch (_: Exception) { if (current()) observed(null) }
            return@withLock
        }
        try {
            val expectedScope = ReceiveLog.scope(context)
            val r = withContext(Dispatchers.IO) { ServerResolver.verify(context, auth) }
            if (!current() || ReceiveLog.scope(context) != expectedScope) return@withLock
            val json = r.read.json
            val denied = r.read.code == 401 && json.optString("error") == "unauthorized"
            if (r.read.code !in 200..299) {
                if (denied) observed(r)
                throw ApiFailure(r.read.code, denied)
            }
            require(json.optString("deviceId").isNotBlank() && json.optString("name").isNotBlank())
            observed(r)
            val returned = json.optString("deviceId")
            if (returned.isBlank() || (myId.isNotBlank() && myId != returned) || json.optString("name").isBlank()) {
                identityState = IdentityState.MISMATCH
                connected = false
                devices = emptyList()
                roles = Feed()
                status = identityState.label
                return@withLock
            }
            applyIdentity(json)
            identityState = if (pendingApproval) IdentityState.PENDING else IdentityState.AUTHORIZED
            connected = !pendingApproval
            status = if (pendingApproval) identityState.label else "设备身份有效 · 已连接服务器"
            if (!pendingApproval) {
                ReceiveLog.bindIdentity(context, expectedScope, myId)
                bindSentHistory(expectedScope, myId)
            }
            if (!current()) return@withLock
            if (serverVersion.isBlank())
                runCatching {
                    JSONObject(apiRequest(r.address, "/api/v1/health", "GET", null, null)).optString("version")
                }.getOrNull()?.let { if (current()) serverVersion = it }
            if (current() && ready()) {
                if (foreground) HeartbeatClient.transition(context)
                restoreQueue()
            }
        } catch (e: kotlinx.coroutines.CancellationException) { throw e }
        catch (e: ApiFailure) {
            if (!current()) return@withLock
            connected = false
            if (e.identityDenied) {
                serverReachable = true
                rememberRecoveryTarget()
                invalid = true
                identityState = IdentityState.denied(lastProof)
                devices = emptyList()
                roles = Feed()
                // Preserve pendingApproval and the stable ID across reconnects/restarts.
            } else {
                observed(null)
                identityState = IdentityState.UNREACHABLE
            }
            status = identityState.label
        } catch (_: Exception) {
            if (!current()) return@withLock
            connected = false
            observed(null)
            identityState = IdentityState.UNREACHABLE
            status = identityState.label
        }
    }

    fun renameDevice(proposed: String) {
        val next = proposed.trim()
        if (next.isBlank() || token.isBlank() || busy) return
        scope.launch {
            busy = true
            try {
                apiRequest(
                    effective().baseUrl,
                    "/api/v1/devices/me",
                    "PATCH",
                    JSONObject().put("name", next).toString(),
                    token,
                )
                device = next
                check(prefs.edit().putString(Keys.DEVICE_NAME, next).commit())
                refreshDevicesNow()
                status = "设备名称已更新：$next"
            } catch (e: ApiFailure) {
                status = if (e.code == 409) "设备名称已存在，请使用其他名称" else "重命名失败（${e.code}）"
            } catch (e: Exception) {
                status = "重命名失败：${e.message}"
            } finally {
                busy = false
            }
        }
    }

    fun importRecoveryCredential(proposed: String) {
        if (busy || (token.isNotBlank() && !invalid) || preparingCount > 0 || draining.isLocked)
            return
        val credential = proposed.trim()
        if (!credential.matches(Regex("[0-9a-f]{64}"))) {
            status = "恢复凭证格式无效"
            return
        }
        busy = true
        val original = token
        val server = base.trim().trimEnd('/')
        val local = lanUrl
        scope.launch {
            var stage = "本机身份检查"
            var saved = false
            try {
                identityChecks.withLock {
                    fun unchanged() = token == original && (token.isBlank() || invalid) &&
                        base.trim().trimEnd('/') == server && lanUrl == local &&
                        prefs.getString(Keys.SERVER_URL, DEFAULT_SERVER).orEmpty().trim().trimEnd('/') == server &&
                        prefs.getString(Keys.DEVICE_TOKEN, "").orEmpty() == original
                    check(unchanged())
                    stage = "HTTPS 连接"
                    require(server.startsWith("https://") && ServerResolver.isAllowed(server))
                    val result = withContext(Dispatchers.IO) { ServerResolver.verify(context, credential) }
                    val read = result.read
                    stage = "凭证验证"
                    if (read.code !in 200..299) throw ApiFailure(read.code)
                    stage = "身份响应解析"
                    val json = read.json
                    val recoveredName = json.getString("name")
                    val id = R5.identity(json, "")
                    require(recoveredName.isNotBlank())
                    stage = "设备待审批"
                    require(!json.optBoolean("pendingApproval"))
                    stage = "设备平台不匹配"
                    require(json.optString("platform").equals("android", ignoreCase = true))
                    stage = "本机身份或服务器已变化"
                    check(unchanged())
                    stage = "原设备 ID 不匹配"
                    val sameServer = prefs.getString("recovery_target_server", "").orEmpty().trimEnd('/') == server
                    val rememberedOwner = if (sameServer) prefs.getString("recovery_target_owner", "").orEmpty() else ""
                    val stable = prefs.getString("stableId", "").orEmpty()
                    R5.identity(json, myId)
                    R5.identity(json, stable)
                    if (myId.isBlank() && stable.isBlank()) R5.identity(json, rememberedOwner)
                    val target = if (rememberedOwner == id)
                        prefs.getString("recovery_target_id", "").orEmpty() else selectedDeviceId
                    stage = "本地加密保存"
                    val previousName = prefs.getString(Keys.DEVICE_NAME, null)
                    val previousId = prefs.getString("stableId", null)
                    val previousToken = prefs.getString(Keys.DEVICE_TOKEN, null)
                    val hadPending = prefs.contains("pendingApproval")
                    val previousPending = prefs.getBoolean("pendingApproval", false)
                    if (!prefs.edit().putString("stableId", id)
                            .putString(Keys.DEVICE_NAME, recoveredName)
                            .putString(Keys.DEVICE_TOKEN, credential)
                            .putBoolean("pendingApproval", false).commit()) {
                        // SharedPreferences can publish to memory before a failed disk write.
                        val rollback = prefs.edit()
                        fun restore(key: String, value: String?) {
                            if (value == null) rollback.remove(key) else rollback.putString(key, value)
                        }
                        restore(Keys.DEVICE_NAME, previousName)
                        restore("stableId", previousId)
                        restore(Keys.DEVICE_TOKEN, previousToken)
                        if (hadPending) rollback.putBoolean("pendingApproval", previousPending)
                        else rollback.remove("pendingApproval")
                        if (!rollback.commit()) stage = "本地保存及回滚未确认，请重启核对"
                        error("commit")
                    }
                    saved = true
                    stage = "本机状态同步"
                    token = credential
                    applyIdentity(json)
                    connected = true
                    identityState = IdentityState.AUTHORIZED
                    observed(result)
                    status = "身份已保存，正在刷新"
                    stage = "历史关联"
                    val account = ReceiveLog.scope(context)
                    ReceiveLog.bindIdentity(context, account, myId)
                    bindSentHistory(account, myId)
                    restoreQueue()
                    target
                }.let { remembered ->
                    // Device refresh can itself request the identity lock.
                    stage = "设备列表刷新"
                    refreshDevicesNow()
                    check(devicesError == null && token == credential && ready())
                    val linked = devices.any { it.deviceId == remembered && it.linked && !it.isSelf }
                    if (linked) {
                        stage = "发送目标保存"
                        check(prefs.edit().putString("selected_device_id", remembered).commit())
                        selectedDeviceId = remembered
                    }
                    stage = "接收任务刷新"
                    val refreshed = withContext(Dispatchers.IO) { ReceiveEngine.pollOnce(context, manual = false) }
                    check(refreshed && token == credential)
                    roles = ReceiveEngine.latest(context)
                    refreshFolders()
                    status = if (linked) "设备身份恢复成功，已恢复原发送目标" else "设备身份恢复成功，请重新选择发送目标"
                }
            } catch (e: kotlinx.coroutines.CancellationException) {
                if (saved) status = "身份已保存，刷新已取消"
                throw e
            } catch (e: Exception) {
                val detail = when (e) {
                    is ApiFailure -> "HTTP ${e.code}"
                    is org.json.JSONException -> "JSON 解析异常"
                    is javax.net.ssl.SSLException -> "TLS 异常"
                    is java.net.SocketTimeoutException -> "超时"
                    else -> e.javaClass.simpleName
                }
                val prefix = if (saved) "身份已保存，后续步骤未完成" else "未恢复身份"
                status = "$prefix · $stage（$detail）"
                android.util.Log.w("HomeDrop", "recovery saved=$saved stage=$stage type=$detail")
            } finally {
                busy = false
            }
        }
    }

    fun registerDevice() {
        if (token.isNotBlank() || busy || myId.isNotBlank()) return
        busy = true
        scope.launch {
            try {
                saveBasicsQuietly()
                val body =
                    JSONObject().put("name", device.trim()).put("platform", "android").toString()
                val json =
                    JSONObject(
                        apiRequest(
                            effective().baseUrl,
                            "/api/v1/devices/register",
                            "POST",
                            body,
                            null,
                        )
                    )
                val newToken = json.optString("token")
                if (newToken.isBlank()) error("服务器没有返回设备凭证")
                check(
                    prefs
                        .edit()
                        .putString(Keys.DEVICE_TOKEN, newToken)
                        .putString("stableId", R5.identity(json, ""))
                        .putBoolean("pendingApproval", json.optBoolean("pendingApproval"))
                        .commit()
                )
                token = newToken
                myId = json.getString("deviceId")
                invalid = false
                pendingApproval = json.optBoolean("pendingApproval", false)
                identityState = if (pendingApproval) IdentityState.PENDING else IdentityState.CHECKING
                serverReachable = true
                status = if (pendingApproval) "等待管理员批准设备注册" else "设备注册成功，正在加载设备列表…"
                refreshIdentity()
                if (ready()) {
                    refreshDevicesNow()
                    receiveNow(false)
                }
            } catch (e: Exception) {
                status =
                    if (e is ApiFailure && e.code == 409) "设备名称已存在，请修改名称或联系管理员恢复旧设备"
                    else "设备注册失败：${e.message}"
            } finally {
                busy = false
            }
        }
    }

    private fun rememberRecoveryTarget() {
        if (myId.isBlank() || pendingApproval) return
        val server = prefs.getString(Keys.SERVER_URL, "")?.trim()?.trimEnd('/') ?: return
        if (server.isBlank() || server != base.trim().trimEnd('/')) return
        prefs
            .edit()
            .putString("recovery_target_server", server)
            .putString("recovery_target_owner", myId)
            .putString("recovery_target_id", selectedDeviceId)
            .apply()
    }

    fun clearDeviceCredentials() {
        if (
            busy ||
                preparingCount > 0 ||
                draining.isLocked ||
                deviceActionBusy ||
                updateBusy ||
                ReceiveEngine.working()
        ) {
            status = "任务处理中，请完成后重试"
            return
        }
        rememberRecoveryTarget()
        if (
            !prefs
                .edit()
                .remove(Keys.DEVICE_TOKEN)
                .remove("stableId")
                .remove("pendingApproval")
                .remove("selected_device_id")
                .commit()
        )
            return
        pendingCopy = null
        uploads.clear()
        serverReceivedHistory = emptyList()
        receivedItems = emptyList()
        updateInfo = null
        roles = Feed()
        results = emptyList()
        failedLinks = emptyMap()
        lastCheck = 0L
        invalid = false
        restored = ""
        closeQr()
        changeReceiveMode(ReceiveMode.OFF)
        token = ""
        identityState = IdentityState.UNREGISTERED
        pendingApproval = false
        selectedDeviceId = ""
        myId = ""
        paired = false
        peerName = ""
        peerId = ""
        peerOnline = false
        connected = null
        devices = emptyList()
        status = "已清除此设备的本地凭证；服务器登记记录不会自动删除"
    }

    private fun saveBasicsQuietly() {
        base = base.trim().trimEnd('/')
        require(base.startsWith("https://") && ServerResolver.isAllowed(base))
        device = device.trim().ifEmpty { "Android" }
        check(
            prefs
                .edit()
                .putString(Keys.SERVER_URL, base)
                .putString(Keys.DEVICE_NAME, device)
                .commit()
        )
        ServerResolver.invalidate()
    }

    // ------------------------------------------------------------------ background loops of the
    // open app

    private suspend fun receiveLoop() {
        var tick = 0
        var next: kotlinx.coroutines.Job? = null
        while (currentCoroutineContext().isActive) {
            if (foreground && tick++ % 10 == 0 && next?.isActive != true) {
                next =
                    scope.launch {
                        refreshFolders()
                        if (ready()) {
                            withContext(Dispatchers.IO) { ReceiveEngine.pollOnce(context) }
                            if(!normalOK)refreshFolders()
                        }
                    }
            }
            if (foreground) {
                pendingCopy?.let {
                    pendingCopy = null
                    if (it in uploads && it.kind == "waiting") copyReadyPickup(it)
                }
                syncReceiver(tick % 10 == 1)
            }
            receivedItems = ReceiveLog.snapshot()
            receiveError = ReceiveLog.lastError
            val nextRoles = if (ready()) ReceiveEngine.latest(context) else Feed()
            if (nextRoles.appSpaces != roles.appSpaces || nextRoles.appDisplayNames != roles.appDisplayNames || nextRoles.jobs.map { it.space to it.category }.toSet() != roles.jobs.map { it.space to it.category }.toSet()) {
                roles = nextRoles
                refreshFolders()
            } else roles = nextRoles
            UpdateState.message?.let {
                updateMessage = it
                UpdateState.message = null
            }
            delay(1000)
        }
    }

    private suspend fun presenceLoop() {
        while (currentCoroutineContext().isActive) {
            delay(if (pendingApproval) 10_000 else 30_000)
            if (!foreground) continue
            if (token.isBlank()) refreshIdentity()
            else {
                val wasPending = pendingApproval
                if (!wasPending) withContext(Dispatchers.IO) { HeartbeatClient.sendIfDue(context) }
                refreshIdentity()
                if (ready()) {
                    refreshDevicesNow()
                    if (wasPending) refreshTransferHistory()
                    if (autoUpdate && !updateBusy && wasPending) maybeAutoCheckUpdate()
                }
            }
        }
    }

    // ------------------------------------------------------------------ sending

    var preparingCount by androidx.compose.runtime.mutableIntStateOf(0)
        private set

    private var pendingCopy: UploadItem? = null

    /**
     * A single explicit selection event can dispatch at most one batch. Never switch targets on
     * retry.
     */
    var shareStarted by mutableStateOf(false)
    var shareReport by mutableStateOf("")
    var shareWork by mutableStateOf<List<UploadItem>>(emptyList())

    internal fun enqueue(selection: Selection, ids: Set<String>,fromShare:Boolean=false): Boolean {
        if(!normalOK){status="请先授权普通文件目录";return false}
        if(fromShare){shareReport="";shareWork=emptyList()}
        if (!selection.hasInput || !businessReady() || deviceActionBusy) return false
        val recipients = destinations(ids, outgoing(devices, myId))
        if (recipients.isEmpty()) return false
        val account = owner(prefs)
        val auth = token
        val sender = device
        val date = java.time.LocalDate.now()
        selectedDeviceId = recipients.singleOrNull()?.id.orEmpty()
        prefs.edit().putString("selected_device_id", selectedDeviceId).apply()
        preparingCount++
        status = if (selection.archive) "正在打包 ZIP…" else "正在准备发送…"
        val started = SendService.submit(context) {
            val work =
                try {
                    withContext(Dispatchers.IO) {
                        check(Spaces.normalReady(context,true))
                        val job = currentCoroutineContext()
                        UploadQueue.prepareBatch(
                            context,
                            account,
                            selection,
                            sender,
                            recipients,
                            date,
                        ) {
                            job.ensureActive()
                        }
                    }
                } catch (e: kotlinx.coroutines.CancellationException) {
                    throw e
                } catch (_: Exception) {
                    status = "准备失败，未发送。请检查文件授权和可用空间后重选"
                    if(fromShare)shareReport=status
                    return@submit status
                } finally {
                    preparingCount--
                }
            if (auth != token || owner(prefs)!=account) {if(fromShare)shareReport="设备身份已更改，已停止发送";return@submit "设备身份已更改，已停止发送"}
            val keys = work.mapTo(hashSetOf()) { it.session.key }
            uploads.removeAll { it.session.key in keys }
            uploads.addAll(0, work)
            // URI contents are synced and every recipient is durably queued at this point.
            if (fromShare) {
                shareWork = work
                kotlinx.coroutines.yield()
            }
            status =
                if (recipients.size == 1) "正在发送至 " + recipients.single().label
                else "正在发送至 " + recipients.size + " 台设备"
            work.forEach { runUpload(it, this) }
            val web = work.singleOrNull()?.takeIf { it.target == "web" && it.kind == "waiting" }
            if (web != null) pickup = web.serverId
            if(fromShare){
                val failed=work.count{it.kind=="error"}
                shareReport=when{
                    failed>0->"有 "+failed+" 项上传失败，可在传输记录重试"
                    work.singleOrNull()?.target=="web"->status
                    else->"已上传 "+work.size+" 份，等待对方确认"
                }
            }
            if (auth == token && work.size > 1) {
                val failed = work.count { it.kind == "error" }
                status =
                    "已上传 " +
                        (work.size - failed) +
                        "/" +
                        work.size +
                        " 份" +
                        if (failed > 0) "，失败项可单独重试" else "，等待设备确认"
            }
            val failures=work.count{it.kind=="error"}
            successful = work.all { it.kind == "waiting" || it.kind == "delivered" }
            when {
                failures > 0 -> "$failures 项发送失败，" + failure
                !successful -> "请在传输记录核对上传结果"
                web != null -> "文件已上传，点击复制取件信息"
                else -> "文件已上传至服务器，等待对方接收。"
            }
        }
        if(!started){preparingCount--;status="系统未允许启动发送服务，请在 HomeDrop 中重试";if(fromShare)shareReport=status;return false}
        return true
    }

    private var restored = ""

    private suspend fun restoreQueue() {
        if(!normalOK)return
        val account = owner(prefs)
        if (restored == account) return
        val list = withContext(Dispatchers.IO) { UploadQueue.restore(context, account) }
        if (!ready() || owner(prefs) != account || restored == account) return
        restored = account
        val existing = uploads.mapTo(hashSetOf()) { it.session.key }
        val fresh = list.filterNot { it.session.key in existing }
        uploads.addAll(0, fresh)
        if(fresh.isNotEmpty() && !SendService.submit(context) {
            fresh.filterNot{it.session.manualRetry}.forEach { runUpload(it, this) }
            val failures=fresh.count{it.kind!="waiting"}
            successful=fresh.all{it.kind=="waiting"}
            if(successful) "已上传恢复任务，等待接收确认" else "$failures 项恢复任务失败，可重试"
        }) {fresh.forEach { it.kind="error";it.error="请打开应用后继续发送" }}
    }

    private suspend fun runUpload(item: UploadItem, batch: SendService.Batch) =
        draining.withLock {
            if(!normalOK||!withContext(Dispatchers.IO){Spaces.normalReady(context,true)}){item.kind="error";item.error="请重新授权普通接收目录";batch.failure="请重新授权普通接收目录";return@withLock}
            if (item !in uploads || item.kind !in listOf("queued", "error")) return@withLock
            if (!prefs.contains(item.session.key)) {
                uploads.remove(item)
                refreshTransferHistory()
                return@withLock
            }
            // Another Activity instance may have persisted a resumable session while this one
            // waited.
            val current = JSONObject(prefs.getString(item.session.key, "{}")!!)
            item.session.uploadId=current.optString("id").takeIf{it.isNotBlank()}
            item.session.finishDigest=current.optString("digest").takeIf{it.isNotBlank()}
            item.session.manualRetry=current.optBoolean("manualRetry")
            if(item.session.manualRetry){item.kind="error";item.error="请核对历史后手动继续发送";batch.failure="请先核对历史后手动继续发送";return@withLock}
            batch.progress(item, "正在准备")
            item.kind = "uploading"
            item.error = null
            try {
                val requested = item.session.deviceId ?: item.deviceId
                val uploadAccount = owner(prefs)
                val uploadCredential = token
                refreshIdentity()
                if (!ready() || owner(prefs) != uploadAccount || !item.session.key.startsWith("out.$uploadAccount.")) throw UploadFailure("设备身份未获授权或已变化", true)
                if (requested.isNotEmpty() && ready()) refreshDevicesNow()
                if (pendingApproval) throw UploadFailure("等待管理员批准后才能发送文件", false)
                if (!ready()) throw UploadFailure("连接中断或身份未确认，请重试", true)
                if (requested.isNotEmpty() && devicesError != null)
                    throw UploadFailure("无法刷新设备链接状态：$devicesError", true)
                val resolved = effective()
                item.viaLan = resolved.isLan
                val target = outgoing(devices, myId).firstOrNull { it.deviceId == requested }
                if (requested.isNotEmpty() && target == null && item.session.uploadId == null)
                    throw UploadFailure("原目标链接不可用，已保留文件，未改为网页取件", true)
                item.deviceId = requested
                item.peerWasOnline = target?.online == true
                item.target = if (requested.isEmpty()) "web" else "device"
                val pickup = requested.isEmpty()
                val result =
                    withContext(Dispatchers.IO) {
                        Uploader.upload(
                            context,
                            resolved.baseUrl,
                            uploadCredential,
                            item.uri,
                            item.name,
                            item.size,
                            item.target,
                            item.deviceId,
                            pickup,
                            item.session,
                            route = { force ->
                                if (owner(prefs) != uploadAccount || prefs.getString(Keys.DEVICE_TOKEN, "") != uploadCredential)
                                    throw UploadFailure("设备身份已变化，已停止旧任务", true)
                                if (force) ServerResolver.invalidate()
                                val resolvedRoute = ServerResolver.resolve(context)
                                if (owner(prefs) != uploadAccount || prefs.getString(Keys.DEVICE_TOKEN, "") != uploadCredential)
                                    throw UploadFailure("设备身份已变化，已停止旧任务", true)
                                item.viaLan = resolvedRoute.isLan
                                resolvedRoute.baseUrl
                            },
                            retryNotice = { batch.progress(item, "等待连接，自动重试 $it") },
                        ) { sent ->
                            item.sent = sent
                            batch.progress(item)
                        }
                    }
                check(item.session.uploadId == result.serverId)
                item.serverId = result.serverId
                item.pickupCode = result.pickupCode
                item.pickupToken = result.pickupToken
                item.sent = item.size
                item.kind = "waiting"
                if (!pickup) runCatching { prefs.edit().putBoolean("ack_notice_${uploadAccount}_${result.serverId}", true).apply() }
                else batch.pickup = result.serverId
                val cleaned =
                    withContext(Dispatchers.IO + kotlinx.coroutines.NonCancellable) {
                        runCatching { UploadQueue.finish(context, item) }.getOrDefault(false)
                    }
                if (!cleaned) status = "已上传，本地发送副本待清理"
                if (requested.isEmpty() && item in uploads) {
                    if (foreground) copyReadyPickup(item) else pendingCopy = item
                }
            } catch (e: kotlinx.coroutines.CancellationException) { item.kind="error";item.error="发送中断，任务已保留";throw e
            } catch (e: UploadFailure) {
                item.kind = "error"
                item.error = e.message
                batch.failure = when {
                    e.message?.contains("网络") == true -> "网络异常，恢复后请在传输记录继续发送"
                    item.session.manualRetry -> "请先核对传输记录，再手动操作"
                    e.canResume -> "请检查授权与文件后重试"
                    else -> "未能完成上传，请核对记录后重新选择文件"
                }
            } catch (e: Exception) {
                item.kind = "error"
                item.error = e.message ?: e.javaClass.simpleName
            }
        }

    fun retry(item: UploadItem) {
        if (!normalOK || !ready()) return
        if(!SendService.submit(context){if(item.session.manualRetry){item.session.manualRetry=false;item.session.persist()};runUpload(item,this);successful=item.kind=="waiting";if(item.kind=="error") "发送失败：${item.error.orEmpty()}" else "已上传，等待接收确认"}){status="请在应用前台重试发送"}
    }

    suspend fun refreshTransferHistory() {
        if (!ready()) return
        val r = effective()
        val expectedScope = ReceiveLog.scope(context) ?: return
        val credential = token
        val sent =
            withContext(Dispatchers.IO) { Uploader.fetchHistory(r.baseUrl, credential, "sent") }
                ?: return
        val received =
            withContext(Dispatchers.IO) { Uploader.fetchHistory(r.baseUrl, credential, "received") }
                ?: emptyList()
        if (ReceiveLog.scope(context) != expectedScope || token != credential) return
        serverReceivedHistory = received
        val hidden = prefs.getStringSet(hiddenSentKey(), emptySet()).orEmpty()
        sent.forEach { h ->
            if (h.id in hidden && h.status in listOf("completed", "expired", "removed"))
                return@forEach
            var item = uploads.firstOrNull { it.serverId == h.id || it.session.uploadId == h.id }
            if (item != null && item.serverId == null) return@forEach
            if (item == null) {
                item = UploadItem(Uri.EMPTY, h.name, h.size)
                item.serverId = h.id
                uploads.add(item)
            }
            item.recordTime = parseHistoryTime(h.createdAt)
            item.acknowledgedAt =
                if (h.status == "completed" && h.kind != "web")
                    parseHistoryTime(h.receivedAt.orEmpty())
                else 0L
            if (h.kind != "web" && h.status in listOf("completed","removed","expired")) {
                val key = "ack_notice_${owner(prefs)}_${h.id}"
                if (prefs.contains(key) && (h.status != "completed" || item.acknowledgedAt > 0L)) {
                    prefs.edit().remove(key).apply()
                    if (h.status == "completed") SendService.delivered(context,h.id)
                }
            }
            item.target = if (h.kind == "web") "web" else "device"
            item.recipient = h.recipientName
            item.sent = item.size
            item.downloaded = h.downloaded
            item.downloadedVia = h.downloadedVia
            item.pickupCode = h.pickupCode
            item.pickupToken = h.pickupToken
            item.kind =
                when (h.status) {
                    "pending" -> "waiting"
                    "completed" -> "delivered"
                    "expired" -> "expired"
                    "removed" -> "removed"
                    else -> item.kind
                }
        }
    }

    private suspend fun sentStatusLoop() {
        while (currentCoroutineContext().isActive) {
            delay(if (pendingApproval) 10_000 else 30_000)
            if (!foreground) continue
            if (!ready()) continue
            refreshTransferHistory()
            val r = effective()
            val statuses =
                withContext(Dispatchers.IO) { Uploader.fetchSentStatuses(r.baseUrl, token) }
                    ?: continue
            uploads.forEach { item ->
                val id = item.serverId
                val info = if (id != null) statuses[id] else null
                if (info != null && item.kind == "waiting") {
                    item.downloaded = info.downloaded
                    item.downloadedVia = info.downloadedVia
                    item.pickupCode = info.pickupCode
                    item.pickupToken = info.pickupToken
                    when (info.status) {
                        "completed" -> item.kind = "delivered"
                        "expired" -> item.kind = "expired"
                        "removed" -> item.kind = "removed"
                    }
                }
            }
        }
    }

    // ------------------------------------------------------------------ pickup: QR and copy

    /**
     * The address a recipient's browser must open. Always the public one: the recipient is usually
     * not on this network.
     */
    fun pickupLink(item: UploadItem): String? {
        val t = item.pickupToken ?: return null
        return base.trim().trimEnd('/') + "/q/" + t
    }

    fun copyPickup(item: UploadItem) {
        if (item.pickupCode == null || item.pickupToken == null) {
            scope.launch { if (ensurePickup(item)) copyPickup(item) }
            return
        }
        copyReadyPickup(item)
    }

    internal fun copyReadyPickup(item: UploadItem) {
        val code = item.pickupCode
        val link = pickupLink(item)
        val success =
            runCatching {
                    require(
                        code != null &&
                            code.matches(Regex("[0-9]{4}")) &&
                            link != null &&
                            item.pickupToken?.matches(Regex("[a-fA-F0-9]{24}")) == true &&
                            ServerResolver.isAllowed(base)
                    )
                    val clip =
                        ClipData.newPlainText(
                            "HomeDrop",
                            "HomeDrop 取件：打开 " +
                                base.trim().trimEnd('/') +
                                " 输入取件码 " +
                                code +
                                "\n或直接打开 " +
                                link,
                        )
                    clip.description.extras =
                        android.os.PersistableBundle().apply {
                            putBoolean("android.content.extra.IS_SENSITIVE", true)
                        }
                    checkNotNull(context.getSystemService(ClipboardManager::class.java))
                        .setPrimaryClip(clip)
                }
                .isSuccess
        status = if (success) "取件码和链接已复制到剪贴板" else "未能复制，请在传输详情中查看取件信息"
        val notice = status
        android.os.Handler(android.os.Looper.getMainLooper()).post {
            android.widget.Toast.makeText(context, notice, android.widget.Toast.LENGTH_SHORT).show()
        }
    }

    fun discardFailed(item: UploadItem) {
        scope.launch {
            draining.withLock {
                if (item !in uploads || item.kind !in setOf("error", "lost")) return@withLock
                val removed = withContext(Dispatchers.IO) { UploadQueue.finish(context, item) }
                if (!prefs.contains(item.session.key)) uploads.remove(item)
                status = if (removed) "已取消本地重试，原文件未改动" else "本地清理未完成，请重启后核对"
            }
        }
    }

    private suspend fun ensurePickup(item: UploadItem): Boolean {
        val id = item.serverId ?: return false
        val r = effective()
        val info = withContext(Dispatchers.IO) { Uploader.reissuePickup(r.baseUrl, token, id) }
        if (info != null && info.pickupCode != null && info.pickupToken != null) {
            item.pickupCode = info.pickupCode
            item.pickupToken = info.pickupToken
            return true
        }
        status = "文件可能已超过 24 小时留存期限，无法重新分享"
        return false
    }

    fun showQr(item: UploadItem) {
        if (item.pickupCode == null || item.pickupToken == null) {
            scope.launch { if (ensurePickup(item)) showQr(item) }
            return
        }
        val link = pickupLink(item) ?: return
        qrItem = item
        qrBitmap = null
        scope.launch {
            val r = effective()
            val png = withContext(Dispatchers.IO) { Uploader.fetchQrPng(r.baseUrl, token, link) }
            qrBitmap = if (png != null) BitmapFactory.decodeByteArray(png, 0, png.size) else null
            if (png == null) status = "二维码生成失败，请检查网络"
        }
    }

    fun closeQr() {
        qrItem = null
        qrBitmap = null
    }

    // ------------------------------------------------------------------ updates

    private suspend fun maybeAutoCheckUpdate() {
        val last = prefs.getLong(Keys.LAST_UPDATE_CHECK, 0L)
        if (System.currentTimeMillis() - last < 6L * 3600 * 1000) return
        checkUpdate(manual = false)
    }

    fun checkUpdateNow() {
        scope.launch { checkUpdate(manual = true) }
    }

    private suspend fun checkUpdate(manual: Boolean) {
        if (token.isBlank()) {
            if (manual) updateMessage = "请先注册本机设备"
            return
        }
        updateBusy = true
        try {
            updateInfo = null
            val r = effective()
            val info =
                withContext(Dispatchers.IO) { UpdateManager.check(context, r.baseUrl, token) }
            prefs.edit().putLong(Keys.LAST_UPDATE_CHECK, System.currentTimeMillis()).apply()
            updateInfo = info
            updateMessage =
                if (info != null) "发现新版本 ${info.versionName}" else if (manual) "已是最新版本" else ""
        } catch (e: Exception) {
            if (manual) updateMessage = "检查更新失败：${e.message ?: "网络错误"}"
        } finally {
            updateBusy = false
        }
    }

    /**
     * Returns false if Android first needs the "install unknown apps" permission (the screen opens
     * that setting).
     */
    fun installUpdate(onNeedPermission: () -> Unit) {
        val info = updateInfo ?: return
        if (!UpdateManager.canInstall(context)) {
            updateMessage = "请在接下来的设置里允许 HomeDrop 安装应用，然后回来再点一次“立即更新”"
            onNeedPermission()
            return
        }
        scope.launch {
            updateBusy = true
            try {
                val r = effective()
                updateMessage = "正在下载…"
                val file =
                    withContext(Dispatchers.IO) {
                        UpdateManager.download(context, r.baseUrl, token, info) { got ->
                            val pct = if (info.size > 0) got * 100 / info.size else 0L
                            updateMessage = "正在下载 $pct%"
                        }
                    }
                withContext(Dispatchers.IO) { UpdateManager.install(context, file, info) }
                updateMessage = "已交给系统安装，请按提示确认"
            } catch (e: Exception) {
                updateMessage = "更新失败：${e.message ?: "未知错误"}"
            } finally {
                updateBusy = false
            }
        }
    }
}
