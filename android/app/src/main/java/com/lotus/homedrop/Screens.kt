package com.lotus.homedrop

import android.content.Intent
import android.net.Uri
import android.os.Build
import android.provider.Settings
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts.*
import androidx.compose.animation.core.*
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.snapshots.SnapshotStateList
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.*
import androidx.compose.ui.graphics.*
import androidx.compose.ui.graphics.drawscope.*
import androidx.compose.ui.graphics.vector.PathParser
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.*
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext

private val light =
    lightColorScheme(
        background = Color(0xFFF6F4FB),
        surface = Color.White,
        onSurface = Color(0xFF252238),
        onBackground = Color(0xFF252238),
        onSurfaceVariant = Color(0xFF777388),
        primary = Color(0xFF6953B5),
        primaryContainer = Color(0xFFECE6FA),
        surfaceVariant = Color(0xFFECE6FA),
    )
private val night =
    darkColorScheme(
        background = Color(0xFF191722),
        surface = Color(0xFF262332),
        onSurface = Color(0xFFF3EEFC),
        onBackground = Color(0xFFF3EEFC),
        onSurfaceVariant = Color(0xFFB6AEC7),
        primary = Color(0xFFBCA9FF),
        primaryContainer = Color(0xFF39304E),
        surfaceVariant = Color(0xFF39304E),
    )
private val colors
    @Composable get() = MaterialTheme.colorScheme
private val names = listOf("首页", "设备", "传输", "设置")
private val icons = listOf("home", "devices", "files", "settings")
private val paths =
    mapOf(
        "home" to "M3 10 12 3l9 7v11H3z M9 21v-8h6v8",
        "devices" to "M7 20h6",
        "files" to "M4 3h10l6 6v12H4z M14 3v6h6 M8 14h8 M8 17h8",
        "settings" to "M12 2v3m0 14v3M2 12h3m14 0h3M5 5l2 2m10 10 2 2M5 19l2-2M17 7l2-2",
        "send" to "m3 3 19 9-19 9 4-9z M7 12h15",
        "folder" to "M3 6h7l2 3h9v12H3z",
        "shield" to "m12 2 9 4v7c0 4-5 8-9 10-4-2-9-6-9-10V6z M8 12l3 3 5-6",
    )

@Composable
private fun Glyph(icon: String, tint: Color = colors.primary, dp: Int = 24) {
    val path = remember(icon) { PathParser().parsePathString(paths.getValue(icon)).toPath() }
    Canvas(Modifier.size(dp.dp)) {
        scale(size.width / 24f, size.height / 24f, Offset.Zero) {
            val stroke = Stroke(width = 1.8f, cap = StrokeCap.Round, join = StrokeJoin.Round)
            drawPath(path, tint, style = stroke)
            if (icon == "devices") {
                drawRoundRect(
                    tint,
                    Offset(3f, 4f),
                    Size(13f, 12f),
                    CornerRadius(2f),
                    style = stroke,
                )
                drawRoundRect(
                    tint,
                    Offset(17f, 9f),
                    Size(5f, 12f),
                    CornerRadius(1f),
                    style = stroke,
                )
            }
            if (icon == "settings") drawCircle(tint, 3f, Offset(12f, 12f), style = stroke)
        }
    }
}

@Composable
internal fun Head(text: String, large: Boolean = false) {
    Text(
        text,
        fontSize = if (large) 25.sp else 18.sp,
        fontWeight = FontWeight.Bold,
        modifier = Modifier.padding(top = if (large) 2.dp else 8.dp),
    )
}

@Composable
internal fun Sub(text: String) =
    Text(text, fontSize = 12.sp, lineHeight = 18.sp, color = colors.onSurfaceVariant)

@Composable
internal fun Panel(modifier: Modifier = Modifier, body: @Composable ColumnScope.() -> Unit) {
    Surface(modifier.fillMaxWidth(), shape = RoundedCornerShape(20.dp), color = colors.surface) {
        Column(
            Modifier.padding(15.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
            content = body,
        )
    }
}

@Composable
internal fun Badge(text: String, ok: Boolean = false) {
    Text(
        text,
        Modifier.background(
                if (ok) Color(0xFFDFF4E8) else colors.primaryContainer,
                RoundedCornerShape(20.dp),
            )
            .padding(horizontal = 10.dp, vertical = 6.dp),
        color = if (ok) Color(0xFF236747) else colors.primary,
        fontSize = 12.sp,
        fontWeight = FontWeight.SemiBold,
    )
}

@Composable
internal fun Info(
    icon: String,
    title: String,
    detail: String,
    action: @Composable () -> Unit = {},
) {
    Row(
        Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Box(
            Modifier.size(44.dp).background(colors.primaryContainer, RoundedCornerShape(15.dp)),
            Alignment.Center,
        ) {
            Glyph(icon)
        }
        Column(Modifier.weight(1f)) {
            Text(title, fontWeight = FontWeight.SemiBold, fontSize = 15.sp)
            if (detail.isNotEmpty()) Sub(detail)
        }
        action()
    }
}

@Composable
private fun Action(
    label: String,
    modifier: Modifier = Modifier,
    active: Boolean = true,
    soft: Boolean = false,
    onClick: () -> Unit,
) {
    Button(
        onClick,
        modifier.heightIn(min = 48.dp),
        enabled = active,
        shape = RoundedCornerShape(15.dp),
        colors =
            if (soft)
                ButtonDefaults.buttonColors(
                    containerColor = colors.primaryContainer,
                    contentColor = colors.primary,
                )
            else ButtonDefaults.buttonColors(),
        contentPadding = PaddingValues(horizontal = 12.dp, vertical = 10.dp),
    ) {
        Text(label, fontWeight = FontWeight.SemiBold)
    }
}

@Composable
private fun PairButtons(
    left: String,
    right: String,
    enable: Boolean = true,
    cancel: () -> Unit,
    accept: () -> Unit,
) {
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        Action(left, Modifier.weight(1f), soft = true, onClick = cancel)
        Action(right, Modifier.weight(1f), active = enable, onClick = accept)
    }
}

@Composable
fun HomeDropApp(pending: SnapshotStateList<IncomingShare>,finishShare:(()->Unit)?=null) {
    val c = LocalContext.current
    val scope = rememberCoroutineScope()
    val state = remember { HomeDropState(c.applicationContext, scope, pending) }
    val owner = LocalLifecycleOwner.current
    DisposableEffect(owner) {
        val observer = LifecycleEventObserver { _, event ->
            // The first share launch is already verified by start(). Recheck on real resumes.
            if (event == Lifecycle.Event.ON_START && (finishShare == null || !state.foreground)) state.resume()
            if (event == Lifecycle.Event.ON_STOP) state.foreground = false
        }
        owner.lifecycle.addObserver(observer)
        onDispose {
            owner.lifecycle.removeObserver(observer)
            state.foreground = false
        }
    }
    LaunchedEffect(Unit) { state.start(sharing = finishShare != null) }
    // prepareBatch has synced the private payload and committed every target.
    if (finishShare != null) LaunchedEffect(state.shareWork, state.shareStarted) {
        if (state.shareStarted && state.shareWork.isNotEmpty()) {
            if (!SendService.visible(c)) android.widget.Toast.makeText(c,
                "已转后台发送，通知未开启，请在传输记录查看或复制取件信息",
                android.widget.Toast.LENGTH_LONG).show()
            finishShare()
        }
    }

    MaterialTheme(colorScheme = if (state.dark) night else light) {
        val page = startupPage(state.identityState, state.directoryState, state.businessReady())
        when {
            page == StartupPage.SETUP -> SetupOnly(state, finishShare)
            finishShare != null -> ShareFlow(state, finishShare)
            page == StartupPage.READY -> Dashboard(state)
            else -> Surface(Modifier.fillMaxSize(), color = colors.background) {
                Box(Modifier.safeDrawingPadding().padding(24.dp), contentAlignment = Alignment.Center) {
                    CheckProgress(state, page)
                }
            }
        }
    }
}

@Composable
private fun CheckProgress(s: HomeDropState, page: StartupPage, finishShare: (() -> Unit)? = null) {
    var retry by remember(page) { mutableStateOf<kotlinx.coroutines.Job?>(null) }
    var checking by remember(page) { mutableStateOf(page == StartupPage.CHECKING) }
    var serverDialog by remember { mutableStateOf(false) }
    // Only the fallback has a deadline. State changes leave this screen immediately.
    LaunchedEffect(page, retry) {
        if (checking) {
            val job = retry
            if (job == null) kotlinx.coroutines.delay(20_000)
            else kotlinx.coroutines.withTimeoutOrNull(20_000) { job.join() }
            checking = false
        }
    }
    Column(Modifier.padding(16.dp), horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(12.dp)) {
        if (finishShare == null) {
            Image(androidx.compose.ui.res.painterResource(R.drawable.homedrop_mark), null, Modifier.size(56.dp))
            Head("HomeDrop", true)
        }
        if (checking) {
            LinearProgressIndicator(Modifier.fillMaxWidth())
            Sub(if (s.directoryState == DirectoryState.CHECKING) "正在检查接收目录…" else "正在核实设备身份…")
        } else {
            Sub(if (page == StartupPage.CONNECTION) "暂时无法连接服务器，已保留本机凭证。请检查网络后重试。"
                else "检查超时，请检查网络和接收目录是否可用。")
            Button(onClick = {
                checking = true
                retry = s.resume()
            }) { Text("重新检查") }
            TextButton({ serverDialog = true }) { Text("服务器配置") }
        }
        if (finishShare != null) TextButton(finishShare) { Text("返回来源应用") }
    }
    if (serverDialog) Dialog(onDismissRequest = { serverDialog = false }) {
        Surface(shape = RoundedCornerShape(24.dp)) {
            Column(Modifier.verticalScroll(rememberScrollState()).padding(20.dp)) {
                Edit(s, "server") { serverDialog = false }
            }
        }
    }
}

@Composable
internal fun SetupOnly(s:HomeDropState,finishShare:(()->Unit)?=null){
    var edit by rememberSaveable {mutableStateOf("")}
    Surface(Modifier.fillMaxSize(),color=colors.background){
        Column(Modifier.safeDrawingPadding().imePadding().verticalScroll(rememberScrollState()).padding(18.dp),verticalArrangement=Arrangement.spacedBy(12.dp)){
            val picker=rememberLauncherForActivityResult(OpenDocumentTree()){uri->if(uri!=null)s.onFolderPicked(Space.NORMAL,uri)}
            Head("完成 HomeDrop 初始化",true)
            if(finishShare!=null) TextButton(finishShare){Text("返回来源应用")}
            Panel {
                Head("设备注册")
                Text(s.identityState.label)
                if(s.myId.isNotBlank()) Sub(s.device+" · "+s.myId)
                if(s.identityState==IdentityState.NOT_APPROVED)
                    Sub("上次为待审批；服务器未区分拒绝申请和凭证失效，请联系管理员核实。")
                if(s.serverReachable==false && s.identityState!=IdentityState.UNREACHABLE)
                    Sub("暂时无法连接服务器")
                if(s.token.isBlank()) Button({edit="name"},enabled=!s.busy){Text("注册本机")}
                else {
                    TextButton(s::verifyIdentity,enabled=!s.busy){Text("刷新授权状态")}
                    TextButton({edit="clear"}){Text("移除本机凭证",color=colors.error)}
                }
                TextButton({edit="recover"}){Text("恢复身份")}
                Sub(s.connectionLabel + " · " + (s.activeAddress ?: "—"))
                s.lanWarning?.let { Sub(it) }
                TextButton({edit="server"}){Text("服务器配置")}
            }
            Panel {
                Head("普通文件接收目录")
                Text(s.directoryState.label)
                if(s.normalOK) Sub(s.folders[Space.NORMAL] ?: "已选择可写目录")
                Button({picker.launch(null)}){Text(if(s.normalOK) "更换目录" else "选择接收目录")}
                TextButton({s.resume()}){Text("重新检查")}
            }
            Sub("两项设置可以分别完成。设备授权和目录均有效后，将自动启用文件传输。")
            if(s.status.isNotBlank() && s.status!=s.identityState.label && s.status!="尚未连接" && s.status!="设备身份有效 · 已连接服务器") Sub(s.status)
            Row(verticalAlignment=Alignment.CenterVertically){Text("深色模式",Modifier.weight(1f));Switch(s.dark,s::theme)}
        }
    }
    if(edit.isNotBlank()) Dialog(onDismissRequest={edit=""}){
        Surface(shape=RoundedCornerShape(24.dp)){Column(Modifier.verticalScroll(rememberScrollState()).padding(20.dp),verticalArrangement=Arrangement.spacedBy(12.dp)){Edit(s,edit){edit=""}}}
    }
}

@Composable
internal fun ShareFlow(s:HomeDropState,finish:()->Unit){
    val started=s.shareStarted
    val incoming=s.pending.firstOrNull()
    val result=s.shareReport
    BackHandler(started&&result.isEmpty()){s.status="正在保存分享文件，请稍候"}
    Surface(Modifier.fillMaxSize(),color=colors.background){
        Box(Modifier.safeDrawingPadding().imePadding().padding(12.dp),contentAlignment=Alignment.Center){
            Surface(Modifier.widthIn(max=450.dp).fillMaxWidth(),shape=RoundedCornerShape(24.dp)){
                when{
                    started->Column(Modifier.verticalScroll(rememberScrollState()).padding(20.dp),verticalArrangement=Arrangement.spacedBy(10.dp)){
                        Head("HomeDrop · 分享",true)
                        if(result.isEmpty()){LinearProgressIndicator(Modifier.fillMaxWidth());Sub(s.status)}
                        else Text(result)
                        if(result.isNotEmpty())Button(finish){Text("返回来源应用")}
                    }
                    incoming==null -> TextButton(finish){Text("没有可发送的文件，返回")}
                    s.businessReady() -> Send(s,incoming,finish){s.shareStarted=true}
                    else -> CheckProgress(s, startupPage(s.identityState, s.directoryState, false), finish)
                }
            }
        }
    }
}

@Composable
fun Dashboard(s: HomeDropState) {
    var page by rememberSaveable { mutableIntStateOf(0) }
    var modal by rememberSaveable { mutableStateOf("") }
    val snack = remember { SnackbarHostState() }
    LaunchedEffect(s.status) {
        if (s.status.isNotBlank() && s.status != "尚未连接" && s.status != "设备身份有效 · 已连接服务器")
            snack.showSnackbar(s.status)
    }
    val incoming = s.pending.firstOrNull()
    LaunchedEffect(incoming, modal) {
        if (incoming != null && modal.isBlank()) modal = "share"
        if (incoming == null && modal == "share") modal = ""
    }
    fun go(i: Int) {
        page = i
        if (i == 1 && s.ready()) s.refreshDevices()
        if ((i == 2 || i == 3) && s.ready()) s.receiveNow(false)
    }
    BackHandler(page != 0) { go(0) }
    Surface(Modifier.fillMaxSize(), color = colors.background) {
        Column(
            Modifier.safeDrawingPadding().imePadding(),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Box(Modifier.widthIn(max = 480.dp).fillMaxWidth().weight(1f)) {
                key(page) {
                    Column(
                        Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(18.dp),
                        verticalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        Row(
                            Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Column(Modifier.weight(1f)) {
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                                ) {
                                    Image(
                                        androidx.compose.ui.res.painterResource(
                                            R.drawable.homedrop_mark
                                        ),
                                        null,
                                        Modifier.size(29.dp),
                                    )
                                    Text(
                                        "HomeDrop",
                                        fontSize = 23.sp,
                                        letterSpacing = (-0.7).sp,
                                        fontWeight = FontWeight.Bold,
                                        color = colors.primary,
                                    )
                                }
                                Sub("LOTUS · Android R5")
                            }
                            Badge(
                                when {
                                    s.activeAddress != null -> s.connectionLabel
                                    s.pendingApproval -> "待审批"
                                    s.invalid -> "身份失效"
                                    s.token.isBlank() -> "未注册"
                                    s.connected == null -> "连接中"
                                    else -> "未连接"
                                },
                                s.ready(),
                            )
                        }
                        Sub(s.connectionLabel + " · " + (s.activeAddress ?: "—"))
                        when (page) {
                            0 -> Home(s, ::go) { modal = "send" }
                            1 -> Devices(s)
                            2 -> Transfers(s)
                            3 -> Options(s) { modal = it }
                        }
                    }
                }
                SnackbarHost(snack, Modifier.align(Alignment.BottomCenter))
            }
            Surface(Modifier.widthIn(max = 480.dp).fillMaxWidth(), color = colors.surface) {
                Row(Modifier.padding(8.dp), horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                    names.forEachIndexed { index, name ->
                        val color = if (page == index) colors.primary else colors.onSurfaceVariant
                        Column(
                            Modifier.weight(1f)
                                .clip(RoundedCornerShape(14.dp))
                                .background(
                                    if (page == index) colors.primaryContainer
                                    else Color.Transparent
                                )
                                .clickable { go(index) }
                                .padding(vertical = 7.dp),
                            horizontalAlignment = Alignment.CenterHorizontally,
                        ) {
                            Glyph(icons[index], color, 22)
                            Text(name, fontSize = 11.sp, color = color)
                        }
                    }
                }
            }
        }
    }
    QrDialog(s)
    if (modal.isNotBlank()) {
        val close = {
            if (modal == "share" && s.pending.isNotEmpty()) s.pending.removeAt(0)
            modal = ""
        }
        Dialog(
            onDismissRequest = close,
            properties = DialogProperties(usePlatformDefaultWidth = false),
        ) {
            Surface(
                Modifier.safeDrawingPadding()
                    .imePadding()
                    .padding(vertical = 8.dp)
                    .widthIn(max = 420.dp)
                    .fillMaxWidth(.94f),
                shape = RoundedCornerShape(25.dp),
                color = colors.surface,
            ) {
                if (modal == "send" || modal == "share") {
                    val share = if (modal == "share") incoming else null
                    key(share) {
                        Send(s, share, close) {
                            close()
                            go(2)
                        }
                    }
                } else
                    Column(
                        Modifier.verticalScroll(rememberScrollState()).padding(22.dp),
                        verticalArrangement = Arrangement.spacedBy(14.dp),
                    ) {
                        Edit(s, modal, close)
                    }
            }
        }
    }
}

@Composable
private fun Home(s: HomeDropState, go: (Int) -> Unit, send: () -> Unit) {
    Column(
        Modifier.fillMaxWidth()
            .background(
                Brush.linearGradient(listOf(Color(0xFF6650AD), Color(0xFF8871CF))),
                RoundedCornerShape(26.dp),
            )
            .padding(22.dp),
        verticalArrangement = Arrangement.spacedBy(7.dp),
    ) {
        Text("我的设备 · Android", fontSize = 12.sp, color = Color.White)
        Text(s.device, fontWeight = FontWeight.Bold, fontSize = 25.sp, color = Color.White)
        if (!s.ready()) Text(s.status, color = Color.White, fontSize = 14.sp)
        Text(
            "HomeDrop Server · " + s.serverVersion.ifEmpty { "版本待确认" },
            color = Color.White,
            fontSize = 12.sp,
        )
        Spacer(Modifier.height(6.dp))
        Button(
            onClick = { if (s.ready()) send() else go(3) },
            modifier = Modifier.fillMaxWidth().heightIn(min = 50.dp),
            colors =
                ButtonDefaults.buttonColors(
                    containerColor = Color.White,
                    contentColor = Color(0xFF6953B5),
                ),
            shape = RoundedCornerShape(16.dp),
        ) {
            Glyph("send", Color(0xFF6953B5), 21)
            Spacer(Modifier.width(8.dp))
            Text(if (s.ready()) "发送文件" else "设备与服务器", fontWeight = FontWeight.Bold)
        }
    }
    val peers = s.devices.filterNot { it.isSelf }
    val active = s.receivedItems.filter { it.status != "done" }
    val count =
        (active.map { it.id } + s.roles.jobs.map { it.key }).distinct().size +
            s.uploads.count { it.kind in setOf("queued", "uploading", "waiting", "error") }
    Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        Panel(Modifier.weight(1f).clickable { go(1) }) {
            Sub("在线设备")
            Head(
                if (s.ready() && s.devicesError == null)
                    "${peers.count { it.online }} / ${peers.size}"
                else "—"
            )
        }
        Panel(Modifier.weight(1f).clickable { go(2) }) {
            Sub("待处理任务")
            Head(count.toString())
        }
    }
    Panel(Modifier.clickable { go(3) }) {
        Head("后台接收")
        ReceiverStatus(s)
    }
    Head("接收空间")
    s.roles.spaces.forEach { space ->
        val allowed = s.roles.permits(space)
        val label = s.folders[space] ?: "未设置"
        val valid = allowed && label != "未设置" && !label.startsWith("授权失效")
        Panel {
            Info(
                when (space) {
                    Space.NORMAL -> "folder"
                    Space.BACKUP -> "shield"
                    else -> "files"
                },
                space.title,
                if (allowed) label else "等待管理员绑定",
            ) {
                Badge(if (!allowed) "锁定" else if (valid) "已授权" else "待配置", valid)
            }
        }
    }
    Action("管理接收目录", Modifier.fillMaxWidth(), soft = true) { go(3) }
    Head("最近活动")
    val recent =
        (s.receivedItems.map {
                Triple(it.updatedAt, it.name, it.space.title + " · " + formatBytes(it.size))
            } + s.uploads.map { Triple(it.recordTime, it.name, describeUpload(it)) })
            .sortedByDescending { it.first }
            .take(2)
    if (recent.isEmpty()) Sub("暂无传输记录")
    recent.forEach { Panel(Modifier.clickable { go(2) }) { Info("files", it.second, it.third) } }
}

@Composable
private fun Devices(s: HomeDropState) {
    Head("设备", true)
    val list = s.devices.filterNot { it.isSelf }
    var selected by remember(s.myId) { mutableStateOf(setOf<String>()) }
    val ids = selected.intersect(list.map { it.deviceId }.toSet())
    if (!s.ready()) Sub(s.status)
    s.devicesError?.let { Sub(it) }
    Row(verticalAlignment = Alignment.CenterVertically) {
        TextButton({ selected = list.map { it.deviceId }.toSet() }) { Text("全选") }
        TextButton({ selected = emptySet() }) { Text("取消") }
        Sub("已选 ${ids.size} 台")
        Spacer(Modifier.weight(1f))
        TextButton({ s.refreshDevices() }, enabled = !s.devicesLoading) { Text("刷新") }
    }
    list.forEach { d ->
        Panel {
            Info(
                "devices",
                d.name,
                d.platform + " · " + d.presenceText() + " · " + d.deviceId,
            ) {
                Checkbox(
                    d.deviceId in ids,
                    { selected = if (it) ids + d.deviceId else ids - d.deviceId },
                )
            }
            HorizontalDivider()
            listOf("我 → 对方" to d.linked, "对方 → 我" to d.linkedToMe).forEach { (text, linked) ->
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(text, Modifier.weight(1f))
                    Badge(if (linked) "已链接" else "未链接", linked)
                }
            }
            LinkAction(
                d,
                s.pendingLinks[d.deviceId],
                s.failedLinks[d.deviceId],
                s.ready() && !s.deviceActionBusy,
            ) { target ->
                s.batch(setOf(d.deviceId), target)
            }
        }
    }
    val enabled = s.ready() && ids.isNotEmpty() && !s.deviceActionBusy
    Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        Action("批量链接", Modifier.weight(1f), enabled) {
            s.batch(ids, true)
            selected = emptySet()
        }
        Action("批量解除", Modifier.weight(1f), enabled, true) {
            s.batch(ids, false)
            selected = emptySet()
        }
    }
    if (s.results.isNotEmpty())
        Panel {
            s.results.forEach {
                Sub(it.device.name + " · " + (it.failure ?: if (it.enable) "已链接" else "已解除"))
            }
            val failed = s.results.filter { it.failure != null }
            if (failed.isNotEmpty())
                Action("重试失败项", active = !s.deviceActionBusy) {
                    s.batch(failed.map { it.device.deviceId }.toSet(), failed.first().enable)
                }
        }
}

@Composable
fun Categories(choice: Int, onChange: (Int) -> Unit) {
    val labels = listOf("全部", "普通文件", "应用文件", "Server 备份")
    BoxWithConstraints(Modifier.fillMaxWidth()) {
        val columns =
            when {
                maxWidth.value / LocalDensity.current.fontScale >= 383 -> 4
                maxWidth.value / LocalDensity.current.fontScale >= 210 -> 2
                else -> 1
            }
        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
            labels.indices.chunked(columns).forEach { group ->
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    group.forEach { index ->
                        val selected = index == choice
                        Box(
                            Modifier.weight(1f)
                                .clip(RoundedCornerShape(14.dp))
                                .background(if (selected) colors.primary else colors.surface)
                                .clickable { onChange(index) }
                                .heightIn(min = 44.dp)
                                .padding(vertical = 7.dp),
                            Alignment.Center,
                        ) {
                            Text(
                                labels[index],
                                fontSize = 12.sp,
                                color = if (selected) colors.onPrimary else colors.onSurface,
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun Options(s: HomeDropState, edit: (String) -> Unit) {
    val c = LocalContext.current
    var which by rememberSaveable { mutableStateOf(Space.NORMAL.name) }
    var categoryApp by remember { mutableStateOf<Space?>(null) }
    var categoryText by remember { mutableStateOf("") }
    val tree =
        rememberLauncherForActivityResult(OpenDocumentTree()) {
            if (it != null) {
                val selected = Space.valueOf(which)
                val app = s.roles.appSpaces.find { a -> a.role == selected.role }
                s.onFolderPicked(if (app == null) selected else if (selected.category.isEmpty()) app else app.forCategory(selected.category), it)
            }
        }
    val notify =
        rememberLauncherForActivityResult(RequestPermission()) {
            s.changeReceiveMode(if (it) ReceiveMode.REALTIME else ReceiveMode.SAVER)
            if (!it) s.status = "未授权通知，使用省电模式"
        }
    fun realtime() {
        if (Build.VERSION.SDK_INT >= 33)
            notify.launch(android.Manifest.permission.POST_NOTIFICATIONS)
        else s.changeReceiveMode(ReceiveMode.REALTIME)
    }
    Head("设置", true)
    Head("设备与服务器")
    Panel {
        Info("devices", s.device, if (s.myId.isBlank()) "尚未注册" else "稳定设备 ID · " + s.myId) {
            TextButton({ edit("name") }, enabled = !s.busy && !s.pendingApproval && !s.invalid) {
                Text(if (s.token.isBlank()) "注册" else "改名")
            }
        }
        Sub(s.status)
        if (s.pendingApproval) TextButton({ s.refreshDevices() }) { Text("刷新审批状态") }
    }
    Panel {
        Info("shield", "身份恢复", "恢复原设备身份，不新建重复设备") { TextButton({ edit("recover") }) { Text("恢复") } }
    }
    Panel {
        Info("home", "服务器连接 · " + s.connectionLabel, s.activeAddress ?: "—") {
            TextButton({ edit("server") }) { Text("配置") }
        }
        s.lanWarning?.let { Sub(it) }
    }
    Head("独立接收目录")
    (s.roles.spaces + s.folders.keys.filter { it.category.isNotEmpty() && s.roles.permits(it) }).distinct().forEach { space ->
        val allowed = s.roles.permits(space)
        Panel {
            Info(
                if (space == Space.BACKUP) "shield" else "folder",
                space.title,
                if (allowed) s.folders[space] ?: "尚未选择目录" else "未获服务器授权 · 已锁定",
            ) {
                if (allowed)
                    TextButton({
                        which = space.name
                        tree.launch(null)
                    }) {
                        Text("选择")
                    }
                else Badge("锁定")
            }
            if (allowed && space.application && space.category.isEmpty()) {
                TextButton({ categoryApp = space; categoryText = "" }) { Text("添加分类目录") }
            }
        }
    }
    categoryApp?.let { app ->
        AlertDialog(onDismissRequest={categoryApp=null},title={Text("分类接收目录")},
            text={OutlinedTextField(categoryText,{categoryText=it},label={Text("分类标识（如 ls、rn）")},singleLine=true)},
            confirmButton={TextButton({which=app.forCategory(categoryText.trim()).name;categoryApp=null;tree.launch(null)},enabled=Space.validCategory(categoryText.trim())){Text("选择目录")}},
            dismissButton={TextButton({categoryApp=null}){Text("取消")}})
    }
    Panel {
        Info("shield", "备份保留数量", "仅管理专属备份目录内已确认的备份") {
            Badge(if (s.roles.backup && s.roles.keep in 1..100) "${s.roles.keep} 份" else "未启用")
        }
    }
    Head("应用")
    Panel {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text("深色模式", Modifier.weight(1f))
            Switch(s.dark, s::theme)
        }
        HorizontalDivider()
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text("后台接收", Modifier.weight(1f))
            Switch(
                s.receiveMode != ReceiveMode.OFF,
                { s.changeReceiveMode(if (it) ReceiveMode.SAVER else ReceiveMode.OFF) },
                enabled = !s.transitioning,
            )
        }
        ReceiverStatus(s)
        if (s.receiveMode != ReceiveMode.OFF) {
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                val instant = s.remainingMs > 0
                Action(
                    if (instant) "切换省电模式" else if (s.scheduled) "✓ 省电模式" else "重试省电模式",
                    Modifier.weight(1f),
                    !s.transitioning,
                    soft = instant,
                ) {
                    s.changeReceiveMode(ReceiveMode.SAVER)
                }
                Action(
                    if (instant) "结束即时接收" else "启动即时接收",
                    Modifier.weight(1f),
                    !s.transitioning && (instant || s.ready()),
                    soft = !instant,
                ) {
                    if (instant) s.changeReceiveMode(ReceiveMode.SAVER) else realtime()
                }
            }
        }
    }
    Panel {
        Info("files", "客户端更新", "当前版本 · " + s.versionName) {
            TextButton(s::checkUpdateNow, enabled = !s.updateBusy && s.ready()) { Text("检查") }
        }
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text("自动检查", Modifier.weight(1f))
            Switch(s.autoUpdate, s::changeAutoUpdate)
        }
        if (s.updateMessage.isNotBlank()) Sub(s.updateMessage)
        s.updateInfo?.let { info ->
            Sub(info.notes)
            Action("立即更新", active = !s.updateBusy) {
                s.installUpdate {
                    runCatching {
                            c.startActivity(
                                Intent(
                                    Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
                                    Uri.parse("package:${c.packageName}"),
                                )
                            )
                        }
                        .onFailure { s.updateMessage = "请在系统设置中允许安装应用" }
                }
            }
        }
    }
    if (s.token.isNotBlank()) TextButton({ edit("clear") }) { Text("移除本机凭证", color = colors.error) }
}

@Composable
private fun Edit(s: HomeDropState, mode: String, close: () -> Unit) {
    var name by remember { mutableStateOf(s.device) }
    var secret by remember { mutableStateOf("") }
    var address by remember { mutableStateOf(s.base) }
    var local by remember { mutableStateOf(s.lanUrl) }
    when (mode) {
        "name" -> {
            Head(if (s.token.isEmpty()) "注册本机设备" else "修改设备名称")
            OutlinedTextField(name, { name = it }, label = { Text("设备名称") }, singleLine = true)
            PairButtons("取消", "提交检查", name.isNotBlank() && !s.busy, close) {
                if (s.token.isEmpty()) {
                    s.device = name.trim()
                    s.registerDevice()
                } else s.renameDevice(name)
                close()
            }
        }
        "recover" -> {
            Head("恢复设备身份")
            Sub("仅使用管理员签发的恢复凭证。验证原设备 ID 后恢复链接及历史。")
            if (s.token.isNotBlank() && !s.invalid) {
                Sub("已保留本机凭证。请联系管理员执行恢复，再刷新验证。")
                Action("重新验证身份") {
                    s.verifyIdentity()
                    close()
                }
            } else {
                OutlinedTextField(
                    secret,
                    { secret = it },
                    visualTransformation = PasswordVisualTransformation(),
                    singleLine = true,
                    label = { Text("恢复凭证") },
                )
                PairButtons("取消", "确认恢复", secret.isNotBlank() && !s.busy, close) {
                    s.importRecoveryCredential(secret)
                    secret = ""
                    close()
                }
            }
        }
        "server" -> {
            Head("服务器配置")
            OutlinedTextField(
                address,
                { address = it },
                singleLine = true,
                label = { Text("服务器地址") },
            )
            OutlinedTextField(
                local,
                { local = it },
                singleLine = true,
                label = { Text("局域网地址（可选）") },
            )
            Sub("当前：" + s.connectionLabel + " · " + (s.activeAddress ?: "—"))
            ServerResolver.lanWarning(address.trim(), local.trim())?.let { Sub(it) }
            Sub("内网 HTTP 仅保存为参考，不传输设备 Token。内网需要可信 HTTPS；不可用时自动使用外网。")
            TextButton({ s.testServer(address.trim()) }) { Text("测试连接") }
            Sub(s.status)
            PairButtons("取消", "保存", true, close) {
                s.saveBasics(address, local)
                close()
            }
        }
        "clear" -> {
            Head("移除本机凭证？")
            Sub("本机将退出登录，保留服务器设备记录和已收文件。再次访问旧设备需要管理员签发恢复凭证。")
            PairButtons("取消", "确认移除", true, close) {
                s.clearDeviceCredentials()
                close()
            }
        }
    }
}

@Composable
internal fun Send(
    s: HomeDropState,
    incoming: IncomingShare?,
    close: () -> Unit,
    submit: () -> Unit,
) {
    val c = LocalContext.current
    val linked = outgoing(s.devices, s.myId)
    var input by remember { mutableStateOf(Selection(incoming?.uris.orEmpty())) }
    var selected by remember { mutableStateOf(emptySet<String>()) }
    var menu by remember { mutableStateOf(false) }
    var auto by remember { mutableStateOf(incoming?.direct == true && linked.size <= 1) }
    var expected by remember { mutableStateOf(linked.singleOrNull()?.deviceId) }
    var message by remember { mutableStateOf("") }
    var consumed by remember { mutableStateOf(false) }

    fun queue(ids: Set<String>) {
        if (consumed) return
        if (s.enqueue(input, ids,incoming!=null)) {
            consumed = true
            submit()
        } else message = "接收设备已变化，请重新选择"
    }
    fun picked(value: Selection) {
        input = value
        message = ""
        expected = linked.singleOrNull()?.deviceId
        auto = selected.isEmpty() && linked.size <= 1
    }
    val picker =
        rememberLauncherForActivityResult(OpenMultipleDocuments()) {
            if (it.isNotEmpty()) picked(Selection(it.distinct()))
        }
    val folderPicker =
        rememberLauncherForActivityResult(OpenDocumentTree()) {
            if (it != null) picked(Selection(emptyList(), it))
        }
    // Only the selection/share event arms automatic dispatch. Link changes never arm it.
    LaunchedEffect(auto, input, s.connected, s.foreground) {
        if (!auto || !s.foreground) return@LaunchedEffect
        if (s.connected == null && s.token.isNotBlank()) return@LaunchedEffect
        if (s.ready() && !s.deviceActionBusy && selected.isEmpty()) {
            val identity = s.token
            s.refreshDevicesNow()
            kotlinx.coroutines.currentCoroutineContext().ensureActive()
            val one = outgoing(s.devices, s.myId).singleOrNull()
            if (
                auto &&
                    identity == s.token &&
                    one != null &&
                    selected.isEmpty() &&
                    s.devicesError == null &&
                    s.foreground &&
                    (expected == null || expected == one.deviceId)
            ) {
                queue(setOf(one.deviceId))
            } else if (expected != null && one?.deviceId != expected) {
                message = "链接已变化，请重新选择接收设备"
            }
        }
        auto = false
    }

    if (auto && incoming?.direct == true) {
        Column(
            Modifier.fillMaxWidth().padding(20.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Text("正在核对发送链接…", fontWeight = FontWeight.SemiBold)
            LinearProgressIndicator(Modifier.fillMaxWidth())
            TextButton(onClick = close) { Text("取消") }
        }
        return
    }
    val chosen = destinations(selected, linked)
    val web = selected == setOf(WEB_PICKUP)
    val caption =
        when {
            auto -> "正在核对发送链接…"
            web -> "仅网页取件"
            chosen.size == 1 -> chosen.single().label
            chosen.size > 1 -> "已选 " + chosen.size + " 台设备"
            else -> "请选择接收设备"
        }
    val total = input.files.size
    var names by remember(input) { mutableStateOf<List<Pair<String, Long>>>(emptyList()) }
    LaunchedEffect(input, auto) {
        if (input.hasInput && !auto) {
            names =
                withContext(Dispatchers.IO) {
                    input.tree?.let {
                        val root = android.provider.DocumentsContract.getTreeDocumentId(it)
                        listOf(
                            queryNameAndSize(
                                c,
                                android.provider.DocumentsContract.buildDocumentUriUsingTree(
                                    it,
                                    root,
                                ),
                            )
                        )
                    }
                        ?: input.files.map {
                            ensureActive()
                            queryNameAndSize(c, it)
                        }
                }
        }
    }
    BoxWithConstraints(Modifier.fillMaxWidth().heightIn(max = 680.dp)) {
        val tight = maxHeight < 440.dp
        Column(
            Modifier.fillMaxWidth().padding(if (tight) 12.dp else 18.dp),
            verticalArrangement = Arrangement.spacedBy(if (tight) 6.dp else 10.dp),
        ) {
            val accent = colors.primary
            val summary =
                when {
                    input.tree != null -> "文件夹 · 压缩为 ZIP"
                    total > 1 -> "已选 " + total + " 个文件 · 自动打包 ZIP"
                    else -> "发送文件"
                }
            if (!tight)
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    Glyph("send", dp = 22)
                    Text(summary, fontWeight = FontWeight.Bold, modifier = Modifier.weight(1f))
                }
            // Only this bounded area scrolls. Controls below are measured before the file list.
            androidx.compose.foundation.lazy.LazyColumn(
                Modifier.fillMaxWidth().weight(1f, fill = false),
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                item {
                    Column(
                        Modifier.fillMaxWidth()
                            .clip(RoundedCornerShape(18.dp))
                            .background(colors.primaryContainer)
                            .drawBehind {
                                drawRoundRect(
                                    accent,
                                    cornerRadius = CornerRadius(18.dp.toPx()),
                                    style =
                                        Stroke(
                                            3.dp.toPx(),
                                            pathEffect =
                                                PathEffect.dashPathEffect(floatArrayOf(12f, 8f)),
                                        ),
                                )
                            }
                            .clickable(enabled = !auto) { picker.launch(arrayOf("*/*")) }
                            .padding(if (tight || input.hasInput) 12.dp else 22.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(5.dp),
                    ) {
                        if (!tight) Glyph("folder", dp = 28)
                        if (!input.hasInput) {
                            Text("选择文件", fontWeight = FontWeight.Bold)
                            Sub("点击浏览手机中的文件")
                        } else {
                            if (tight) Text(summary, fontWeight = FontWeight.Bold)
                            val size =
                                if (names.isEmpty() || names.any { it.second < 0 }) "大小未知"
                                else formatBytes(names.sumOf { it.second })
                            Sub(size + " · 点击更换")
                        }
                    }
                }
                item {
                    TextButton({ folderPicker.launch(null) }, enabled = !auto) {
                        Text("选择文件夹并压缩发送")
                    }
                }
                items(names.size) { i ->
                    val (name, size) = names[i]
                    Row(
                        Modifier.fillMaxWidth().padding(vertical = 5.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        Text(
                            name,
                            modifier = Modifier.weight(1f),
                            fontSize = 14.sp,
                            maxLines = 2,
                            overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis,
                        )
                        if (size >= 0) Sub(formatBytes(size))
                    }
                }
            }
            val note =
                when {
                    !s.ready() -> if (auto) "正在检查设备身份" else "请先在设置中完成注册和连接"
                    s.devicesError != null -> "设备列表刷新失败，请重试"
                    message.isNotEmpty() -> message
                    web -> "上传成功后自动复制取件码和链接"
                    selected.isNotEmpty() && chosen.isEmpty() -> "接收设备已变化，请重新选择"
                    selected.isEmpty() && linked.size == 1 && !input.hasInput ->
                        "选文件后直发至 " + linked.single().name + "，也可先选网页取件"
                    linked.size > 1 -> "接收设备 · 可多选"
                    else -> "接收设备"
                }
            if (!tight || message.isNotEmpty() || web)
                Text(
                    note,
                    color = colors.onSurfaceVariant,
                    fontSize = 13.sp,
                    lineHeight = 18.sp,
                    maxLines = 2,
                    overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis,
                )
            Box(Modifier.fillMaxWidth()) {
                Button(
                    { menu = true },
                    Modifier.fillMaxWidth().heightIn(min = 48.dp),
                    enabled = !auto && s.ready(),
                    shape = RoundedCornerShape(15.dp),
                    colors =
                        ButtonDefaults.buttonColors(
                            containerColor = colors.primaryContainer,
                            contentColor = colors.primary,
                        ),
                ) {
                    Text(
                        caption,
                        maxLines = 1,
                        overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f, fill = false),
                    )
                    Text("  ▾")
                }
                DropdownMenu(
                    menu,
                    { menu = false },
                    modifier = Modifier.widthIn(min = 225.dp, max = 305.dp).heightIn(max = 380.dp),
                ) {
                    if (s.devicesError != null)
                        DropdownMenuItem(
                            { Text("重新获取设备") },
                            {
                                menu = false
                                s.refreshDevices()
                            },
                        )
                    if (linked.size > 1) {
                        val all = linked.map { it.deviceId }.toSet()
                        DropdownMenuItem(
                            { Text(if (selected == all) "取消全选" else "全选接收设备") },
                            {
                                selected = if (selected == all) emptySet() else all
                                message = ""
                            },
                            leadingIcon = { Checkbox(selected == all, null) },
                        )
                    }
                    DropdownMenuItem(
                        { Text("仅网页取件") },
                        {
                            selected = setOf(WEB_PICKUP)
                            message = ""
                            menu = false
                        },
                        leadingIcon = { RadioButton(web, null) },
                    )
                    HorizontalDivider()
                    linked.forEach { d ->
                        val id = d.deviceId
                        DropdownMenuItem(
                            { Text(d.name+" · "+d.presenceText()) },
                            {
                                selected =
                                    if (id in selected) selected - id
                                    else selected - WEB_PICKUP + id
                                message = ""
                                if (linked.size == 1) menu = false
                            },
                            leadingIcon = { Checkbox(id in selected, null) },
                        )
                    }
                    if (linked.size > 1)
                        DropdownMenuItem(
                            { Text("完成选择（" + chosen.size + "）", color = colors.primary) },
                            { menu = false },
                        )
                }
            }
            PairButtons(
                "取消",
                "开始发送",
                s.ready() &&
                    !auto &&
                    !s.deviceActionBusy &&
                    !consumed &&
                    input.hasInput &&
                    chosen.isNotEmpty() &&
                    (web || s.devicesError == null),
                close,
            ) {
                queue(selected)
            }
        }
    }
}

@Composable
internal fun LinkAction(
    d: RegisteredDevice,
    pending: Boolean?,
    failed: Boolean?,
    active: Boolean,
    apply: (Boolean) -> Unit,
) {
    val light =
        when {
            pending != null -> Color(0xFFF0BB51)
            failed != null -> Color(0xFFEB6868)
            d.linked -> Color(0xFF45C68A)
            else -> Color(0xFF8B8995)
        }
    val opacity =
        if (pending == null) 1f
        else
            rememberInfiniteTransition(label = "链接等待")
                .animateFloat(
                    0.4f,
                    1f,
                    infiniteRepeatable(tween(850), RepeatMode.Reverse),
                    label = "等待确认",
                )
                .value
    val label =
        when {
            pending != null -> if (pending) "正在建立…" else "正在解除…"
            failed != null -> if (failed) "重试建立发送链接" else "重试解除发送链接"
            d.linked -> "解除发送链接"
            else -> "建立发送链接"
        }
    val state =
        when {
            pending != null -> "等待服务器确认"
            failed != null -> "操作失败"
            d.linked -> "已链接"
            else -> "未链接"
        }
    FilledTonalButton(
        onClick = { apply(failed ?: !d.linked) },
        enabled = active && pending == null,
        modifier = Modifier.heightIn(min = 44.dp).semantics { stateDescription = state },
        colors =
            ButtonDefaults.filledTonalButtonColors(
                containerColor = colors.primaryContainer,
                contentColor = colors.primary,
                disabledContainerColor = colors.primaryContainer,
                disabledContentColor = colors.primary.copy(alpha = .75f),
            ),
        shape = RoundedCornerShape(14.dp),
        contentPadding = PaddingValues(horizontal = 15.dp, vertical = 9.dp),
    ) {
        Box(
            Modifier.size(10.dp)
                .background(
                    light.copy(alpha = opacity),
                    androidx.compose.foundation.shape.CircleShape,
                )
        )
        Spacer(Modifier.width(9.dp))
        Text(label, fontWeight = FontWeight.SemiBold)
    }
    if (failed != null && pending == null)
        Text("操作未确认 · 请刷新或重试", color = colors.error, fontSize = 12.sp)
}

internal fun RegisteredDevice.presenceText()=when(presence){
    "standby"->"省电待机"
    "online"->"在线"
    "offline"->"离线"
    else->"状态未知"
}

internal fun receiverLabel(
    off: Boolean,
    ready: Boolean,
    instant: Boolean,
    scheduled: Boolean,
): String =
    when {
        off -> "已关闭"
        !ready -> "等待服务器连接"
        instant -> "即时接收运行中"
        scheduled -> "省电模式"
        else -> "后台检查未就绪"
    }

@Composable
internal fun ReceiverStatus(s: HomeDropState) {
    val off = s.receiveMode == ReceiveMode.OFF
    val instant = !off && s.remainingMs > 0
    val seconds = (s.remainingMs + 999) / 1000
    val label =
        when {
            s.transitioning -> "正在切换…"
            !off && s.token.isBlank() -> "等待设备注册"
            !off && s.pendingApproval -> "等待审批"
            !off && s.invalid -> "请恢复设备身份"
            else -> receiverLabel(off, s.ready(), instant, s.scheduled)
        }
    val tag =
        when {
            off -> "关闭"
            instant -> "%02d:%02d".format(java.util.Locale.ROOT, seconds / 60, seconds % 60)
            s.scheduled -> "已调度"
            else -> "未调度"
        }
    Column(
        Modifier.fillMaxWidth()
            .background(colors.primaryContainer.copy(alpha = .5f), RoundedCornerShape(14.dp))
            .padding(12.dp),
        verticalArrangement = Arrangement.spacedBy(5.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(
                (if (off) "○ " else "● ") + label,
                Modifier.weight(1f),
                fontSize = 14.sp,
                fontWeight = FontWeight.SemiBold,
            )
            if(!instant)Badge(tag,false)
        }
        if(instant){
            Text("即时接收剩余时间　"+tag,fontWeight=FontWeight.SemiBold)
        }else if(!off&&s.scheduled){
            Text("后台检查间隔　约 "+PollJobService.PERIOD_MS/60000+" 分钟")
            Sub("调度方式：系统自动")
        }
        Sub(
            when {
                off -> "后台自动检查已关闭，打开应用仍可接收。"
                instant && !s.scheduled -> "即时接收结束后，请重试省电模式。"
                instant -> "前台服务已启动，最多 30 分钟，结束后恢复省电模式。"
                s.scheduled -> "省电模式下，新文件可能延迟接收。打开 App 或启用即时接收可主动检查新文件。"
                else -> "请检查系统后台限制并重新启用省电模式。"
            }
        )
        if (!off && s.instantFailed) Sub("即时接收启动失败，请检查通知和后台权限。")
        if (!off) s.receiveError?.let { Sub(it) }
        Sub("最近检查：" + if (s.lastCheck > 0) historyTime(s.lastCheck) else "暂无记录")
    }
}
