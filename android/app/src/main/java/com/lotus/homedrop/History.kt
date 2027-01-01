package com.lotus.homedrop

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.launch
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.time.*
import java.time.format.DateTimeFormatter
import java.util.Locale

private fun historyCategory(name: String): String {
    val ext = if (name.lastIndexOf('.') > 0) name.substringAfterLast('.').lowercase() else ""
    return when (ext) {
        in listOf("jpg", "jpeg", "png", "gif", "webp", "heic", "bmp", "svg") -> "图片"
        in listOf("mp4", "mkv", "mov", "avi", "webm") -> "视频"
        in listOf("mp3", "wav", "flac", "m4a", "ogg") -> "音频"
        in listOf("pdf", "doc", "docx", "xls", "xlsx", "ppt", "pptx", "txt", "md", "csv") -> "文档"
        in listOf("zip", "rar", "7z", "gz", "tar") -> "压缩包"
        in listOf("apk", "exe", "msi", "msix") -> "安装包"
        else -> "其他"
    }
}

internal fun historyTime(ms: Long, zone: ZoneId = ZoneId.systemDefault()): String =
    if (ms <= 0) "暂无时间记录"
    else
        Instant.ofEpochMilli(ms)
            .atZone(zone)
            .format(DateTimeFormatter.ofPattern("yy年MM月dd号HH点mm", Locale.ROOT))

internal data class HistoryRow(
    val name: String,
    val size: Long,
    val space: Space,
    val peer: String,
    val state: String,
    val sentAt: Long,
    val ack: Long,
    val sent: UploadItem? = null,
    val local: ReceivedItem? = null,
    val remote: TransferHistory? = null,
) {
    val outgoing
        get() = sent != null

    val time
        get() = sentAt.takeIf { it > 0 } ?: local?.updatedAt ?: ack

    val confirmed
        get() = state == "已保存并确认" || state == "对方已接受" || state == "设备已确认"

    val key
        get() = sent ?: local?.id ?: remote?.id.orEmpty()
}

internal fun historyRows(
    uploads: List<UploadItem>,
    received: List<ReceivedItem>,
    remote: List<TransferHistory>,
    serverOnly: Boolean = false,
): List<HistoryRow> {
    val ledger = remote.associateBy { it.id }
    return buildList {
        if (serverOnly) {
            for (h in remote) {
                val label =
                    when (h.status) {
                        "completed" -> "设备已确认"
                        "removed" -> "已删除"
                        "expired" -> "已过期"
                        else -> "待接收"
                    }
                add(
                    HistoryRow(
                        h.name,
                        h.size,
                        Space.NORMAL,
                        h.senderName,
                        label,
                        parseHistoryTime(h.createdAt),
                        if (h.status == "completed") parseHistoryTime(h.receivedAt.orEmpty())
                        else 0,
                        remote = h,
                    )
                )
            }
            return@buildList
        }
        for (u in uploads) {
            val web = u.target == "web"
            val label =
                when (u.kind) {
                    "queued" -> "等待发送"
                    "uploading" -> "发送中"
                    "delivered" -> if (web) "网页已取件" else "对方已接受"
                    "waiting" -> "待接收"
                    "expired" -> "已过期"
                    "removed" -> "已删除"
                    else -> "失败"
                }
            add(
                HistoryRow(
                    u.name,
                    u.size,
                    Space.NORMAL,
                    if (web) "网页取件" else u.recipient.ifBlank { u.deviceId },
                    label,
                    u.recordTime,
                    if (u.kind == "delivered" && !web) u.acknowledgedAt else 0L,
                    sent = u,
                )
            )
        }
        for (r in received) {
            val h = ledger[r.id]?.takeIf { r.space == Space.NORMAL }
            val label =
                when (r.status) {
                    "done" -> "已保存并确认"
                    "downloading" -> "接收中"
                    else -> "失败"
                }
            // Completed local records are written only after the final receipt succeeds.
            val ack =
                if (r.status == "done")
                    parseHistoryTime(h?.receivedAt.orEmpty()).takeIf { it > 0 } ?: r.updatedAt
                else 0L
            add(
                HistoryRow(
                    r.name,
                    r.size,
                    r.space,
                    r.sender,
                    label,
                    r.sentAt.takeIf { it > 0 } ?: parseHistoryTime(h?.createdAt.orEmpty()),
                    ack,
                    local = r,
                )
            )
        }
    }
}

internal data class HistoryFilter(
    val category: Int = 0,
    val direction: Int = 0,
    val query: String = "",
    val type: String = "全部",
    val status: String = "全部",
    val date: String = "全部",
    val order: String = "时间",
    val asc: Boolean = false,
) {
    fun select(
        rows: List<HistoryRow>,
        today: LocalDate = LocalDate.now(),
        zone: ZoneId = ZoneId.systemDefault(),
    ): List<HistoryRow> {
        val days =
            when (date) {
                "今天" -> 1L
                "最近7天" -> 7L
                "最近30天" -> 30L
                else -> 0L
            }
        val start =
            if (days == 0L) 0L
            else today.minusDays(days - 1).atStartOfDay(zone).toInstant().toEpochMilli()
        val end = today.plusDays(1).atStartOfDay(zone).toInstant().toEpochMilli()
        val result =
            rows.filter { r ->
                (category == 0 || r.space.ordinal + 1 == category) &&
                    (direction == 0 || r.outgoing == (direction == 1)) &&
                    r.name.contains(query.trim(), ignoreCase = true) &&
                    (type == "全部" || type == historyCategory(r.name)) &&
                    (status == "全部" || status == r.state) &&
                    (days == 0L || r.time in start until end)
            }
        val comparator =
            when (order) {
                "名称" -> compareBy<HistoryRow> { it.name.lowercase() }
                "大小" -> compareBy { it.size }
                "默认" -> return if (asc) result.reversed() else result
                else -> compareBy { it.time }
            }
        return result.sortedWith(if (asc) comparator else comparator.reversed())
    }
}

@Composable
private fun Choice(
    label: String,
    value: String,
    options: List<String>,
    modifier: Modifier = Modifier,
    choose: (String) -> Unit,
) {
    var open by remember { mutableStateOf(false) }
    Box(modifier) {
        Column(Modifier.fillMaxWidth()) {
            if (label.isNotBlank()) Sub(label)
            OutlinedButton(
                { open = true },
                modifier = Modifier.fillMaxWidth().heightIn(min = 44.dp),
                contentPadding = PaddingValues(horizontal = 6.dp),
                shape = RoundedCornerShape(12.dp),
            ) {
                Text(value + " ▾", fontSize = 13.sp)
            }
        }
        DropdownMenu(open, { open = false }) {
            options.forEach { option ->
                DropdownMenuItem(
                    text = { Text(option) },
                    onClick = {
                        open = false
                        choose(option)
                    },
                )
            }
        }
    }
}

@Composable
internal fun Transfers(s: HomeDropState) {
    if (s.preparingCount > 0) {
        Text("正在准备发送 · " + s.preparingCount + " 批")
        LinearProgressIndicator(Modifier.fillMaxWidth())
    }
    Head("传输", true)
    val prefs = LocalContext.current.getSharedPreferences("history_views", 0)
    var f by remember {
        mutableStateOf(
            HistoryFilter(
                order = prefs.getString("all.sort", "时间") ?: "时间",
                asc = prefs.getBoolean("all.asc", false),
            )
        )
    }
    var page by remember { mutableIntStateOf(1) }
    var jump by remember { mutableStateOf("") }
    var per by remember {
        mutableIntStateOf(prefs.getInt("all.size", 10).takeIf { it in listOf(10, 20, 50) } ?: 10)
    }
    var cards by remember { mutableStateOf(prefs.getBoolean("all.cards", true)) }
    var expand by remember { mutableStateOf(false) }
    var manage by remember { mutableStateOf("") }
    var server by remember { mutableStateOf(false) }
    fun update(next: HistoryFilter) {
        if (next.order != f.order || next.asc != f.asc)
            prefs.edit().putString("all.sort", next.order).putBoolean("all.asc", next.asc).apply()
        f = next
        page = 1
        jump = ""
    }
    Categories(f.category) {
        server = false
        update(f.copy(category = it))
    }
    val colors = MaterialTheme.colorScheme
    Row(
        Modifier.fillMaxWidth().background(colors.surface, RoundedCornerShape(14.dp)).padding(4.dp)
    ) {
        listOf("全部记录", "发送记录", "接收记录").forEachIndexed { i, label ->
            val selected = f.direction == i
            Box(
                Modifier.weight(1f)
                    .clip(RoundedCornerShape(11.dp))
                    .background(if (selected) colors.primary else colors.surface)
                    .clickable {
                        server = false
                        update(f.copy(direction = i))
                    }
                    .heightIn(min = 42.dp)
                    .padding(3.dp),
                Alignment.Center,
            ) {
                Text(
                    label,
                    fontSize = 13.sp,
                    textAlign = TextAlign.Center,
                    color = if (selected) colors.onPrimary else colors.onSurface,
                )
            }
        }
    }
    val count = listOf(f.type, f.status, f.date).count { it != "全部" }
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        OutlinedTextField(
            f.query,
            { update(f.copy(query = it)) },
            modifier = Modifier.weight(1f),
            placeholder = { Text("搜索文件名或扩展名", fontSize = 13.sp) },
            singleLine = true,
            shape = RoundedCornerShape(15.dp),
        )
        FilledTonalButton(
            { expand = !expand },
            shape = RoundedCornerShape(15.dp),
            modifier = Modifier.heightIn(min = 50.dp),
            contentPadding = PaddingValues(10.dp),
            colors =
                ButtonDefaults.filledTonalButtonColors(
                    containerColor = colors.primaryContainer,
                    contentColor = colors.primary,
                ),
        ) {
            Text("筛选" + (if (count > 0) " · $count" else "") + if (expand) " ⌃" else " ⌄")
        }
    }
    if (expand)
        Panel {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Choice(
                    "文件类型",
                    f.type,
                    listOf("全部", "图片", "视频", "音频", "文档", "压缩包", "安装包", "其他"),
                    Modifier.weight(1f),
                ) {
                    update(f.copy(type = it))
                }
                Choice(
                    "状态",
                    f.status,
                    listOf(
                        "全部",
                        "对方已接受",
                        "已保存并确认",
                        "待接收",
                        "失败",
                        "等待发送",
                        "发送中",
                        "接收中",
                        "已过期",
                        "已删除",
                        "网页已取件",
                        "设备已确认",
                    ),
                    Modifier.weight(1f),
                ) {
                    update(f.copy(status = it))
                }
            }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Choice("日期", f.date, listOf("全部", "今天", "最近7天", "最近30天"), Modifier.weight(1f)) {
                    update(f.copy(date = it))
                }
                Choice("排序", f.order, listOf("时间", "名称", "大小", "默认"), Modifier.weight(1f)) {
                    update(f.copy(order = it))
                }
            }
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                TextButton({ update(f.copy(asc = !f.asc)) }) { Text(if (f.asc) "↑ 升序" else "↓ 降序") }
                TextButton({ update(HistoryFilter(f.category, f.direction)) }) { Text("清除筛选") }
            }
            if (f.direction == 2 && f.category <= 1)
                TextButton({
                    server = !server
                    update(f.copy(status = "全部"))
                }) {
                    Text(if (server) "返回本地接收" else "查看服务器接收历史")
                }
        }
    if (server)
        TextButton({
            server = false
            update(f.copy(status = "全部"))
        }) {
            Text("服务器接收历史 · 返回本地")
        }
    val rows = f.select(historyRows(s.uploads, s.receivedItems, s.serverReceivedHistory, server))
    val pages = maxOf(1, (rows.size + per - 1) / per)
    val current = page.coerceIn(1, pages)
    LaunchedEffect(pages) { page = page.coerceIn(1, pages) }
    Row(verticalAlignment = Alignment.CenterVertically) {
        Box(Modifier.weight(1f)) {
            Sub("共 " + rows.size + " 条记录 · " + f.order + if (f.asc) "升序" else "降序")
        }
        TextButton({
            cards = !cards
            prefs.edit().putBoolean("all.cards", cards).apply()
        }) {
            Text(if (cards) "卡片 ▾" else "列表 ▾")
        }
        if (!server) TextButton({ manage = "pick" }) { Text("管理") }
    }
    s.receiveError?.let { Sub(it) }
    if (rows.isEmpty()) Panel { Sub("没有符合筛选条件的文件") }
    for (row in rows.drop((current - 1) * per).take(per)) key(row.key) {
        TransferCard(s, row, cards)
    }
    if (rows.isNotEmpty()) {
        Row(
            Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            TextButton(
                { page = current - 1 },
                enabled = current > 1,
                contentPadding = PaddingValues(4.dp),
            ) {
                Text("上一页")
            }
            Sub("$current / $pages")
            TextButton(
                { page = current + 1 },
                enabled = current < pages,
                contentPadding = PaddingValues(4.dp),
            ) {
                Text("下一页")
            }
            Choice("", "$per 条", listOf("10 条", "20 条", "50 条"), Modifier.width(75.dp)) {
                per = it.substringBefore(" ").toInt()
                page = 1
                prefs.edit().putInt("all.size", per).apply()
            }
        }
        if (pages > 1)
            Row(verticalAlignment = Alignment.CenterVertically) {
                OutlinedTextField(
                    jump,
                    { jump = it.filter(Char::isDigit).take(7) },
                    Modifier.weight(1f),
                    singleLine = true,
                    placeholder = { Text("跳转页码") },
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                )
                TextButton(
                    {
                        page = jump.toInt()
                        jump = ""
                    },
                    enabled = (jump.toIntOrNull() ?: 0) in 1..pages,
                ) {
                    Text("跳转")
                }
            }
    }
    if (manage != "")
        AlertDialog(
            onDismissRequest = { manage = "" },
            title = { Text(if (manage == "pick") "管理本地记录" else "清空本地" + manage + "历史？") },
            text = {
                Column {
                    Text("仅清除本机全部分类中已结束的记录，保留文件、服务器记录及待处理任务。")
                    if (manage == "pick") {
                        TextButton(
                            { manage = "发送" },
                            enabled =
                                s.uploads.any {
                                    it.kind in listOf("delivered", "expired", "removed")
                                },
                        ) {
                            Text("清空本地已结束发送记录")
                        }
                        TextButton(
                            { manage = "接收" },
                            enabled = s.receivedItems.any { it.status == "done" },
                        ) {
                            Text("清空本地已完成接收记录")
                        }
                    }
                }
            },
            confirmButton = {
                if (manage != "pick")
                    TextButton({
                        if (manage == "发送") s.clearCompletedSentHistory()
                        else {
                            ReceiveLog.clearCompleted()
                            s.receivedItems = ReceiveLog.snapshot()
                        }
                        manage = ""
                    }) {
                        Text("确认清空")
                    }
            },
            dismissButton = { TextButton({ manage = "" }) { Text("取消") } },
        )
}

@Composable
private fun TransferCard(s: HomeDropState, row: HistoryRow, cards: Boolean) {
    var details by remember { mutableStateOf(false) }
    val context = LocalContext.current
    val info =
        row.space.title +
            " · " +
            formatBytes(row.size) +
            (if (row.outgoing) " · 发往 " else " · 来自 ") +
            row.peer.ifBlank { "未知设备" }
    val c = MaterialTheme.colorScheme
    val r = row.local
    val u = row.sent
    Surface(
        Modifier.fillMaxWidth(),
        color = c.surface,
        shape = RoundedCornerShape(if (cards) 20.dp else 12.dp),
    ) {
        Column(
            Modifier.padding(if (cards) 14.dp else 9.dp),
            verticalArrangement = Arrangement.spacedBy(if (cards) 8.dp else 3.dp),
        ) {
            if (cards) Info(if (row.outgoing) "send" else "files", row.name, info)
            else {
                Text(row.name, fontSize = 14.sp, fontWeight = FontWeight.SemiBold)
                Sub(info)
            }
            if (u?.kind == "uploading" || r?.status == "downloading") {
                val bytes = u?.sent ?: r?.received ?: 0L
                LinearProgressIndicator(
                    progress = { (bytes.toFloat() / row.size.coerceAtLeast(1)).coerceIn(0f, 1f) },
                    modifier = Modifier.fillMaxWidth(),
                )
                Sub(formatBytes(bytes) + " / " + formatBytes(row.size))
            }
            HorizontalDivider()
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                Column(Modifier.weight(1f)) {
                    Sub(
                        if (u?.kind == "queued" || u?.kind == "uploading" || u?.kind == "error")
                            "发起："
                        else "发送："
                    )
                    Text(historyTime(row.sentAt), fontSize = 12.sp, lineHeight = 16.sp)
                }
                Column(Modifier.weight(1f), horizontalAlignment = Alignment.End) {
                    val label = if (row.state == "已保存并确认") "本机已接收" else row.state
                    Text(
                        "$label：",
                        color =
                            if (row.confirmed) if (s.dark) Color(0xFF75DFA8) else Color(0xFF147147)
                            else c.primary,
                        fontSize = 12.sp,
                    )
                    Text(
                        when {
                            row.confirmed -> historyTime(row.ack)
                            row.state == "网页已取件" -> "无设备回执"
                            else -> "尚未确认"
                        },
                        fontSize = 12.sp,
                        lineHeight = 16.sp,
                        textAlign = TextAlign.End,
                    )
                }
            }
            if (row.state == "失败") {
                Sub(r?.error ?: u?.error ?: "等待重试")
                if (u != null && u.kind == "error") TextButton({ s.retry(u) }) { Text("继续发送") }
                if (r != null && s.roles.permits(r.space))
                    TextButton({ s.receiveNow() }) { Text("接收并校验") }
            }
            TextButton({ details = !details }, contentPadding = PaddingValues(0.dp)) {
                Text(if (details) "收起详情 ⌃" else "展开详情 ⌄", fontSize = 12.sp)
            }
            if (details) {
                Sub(
                    (if (row.outgoing) "发送" else "接收") +
                        " · " +
                        row.state +
                        " · " +
                        formatBytes(row.size)
                )
                if (u != null) SentDetails(s, u)
                if (r?.status == "done") {
                    Sub("已保存为 " + (r.savedName ?: r.name))
                    val tree = r.tree.ifEmpty { if (r.space == Space.NORMAL) s.treeUri else "" }
                    if (tree.isNotBlank() && s.roles.permits(r.space)){
                        val task=rememberCoroutineScope()
                        var problem by remember(r.id){mutableStateOf("")}
                        fun view(folder:Boolean){
                            task.launch {
                                val id=r.docId
                                val missing=if(id==null)null else withContext(Dispatchers.IO){FolderOpener.inspect(context,tree,id)}
                                problem=when{
                                    missing!=null->missing
                                    folder->if(FolderOpener.openFolder(context,tree,id))"" else "请在系统文件管理器中查看接收目录"
                                    id==null->"旧记录没有文件标识，请使用打开所在文件夹"
                                    FolderOpener.openFile(context,tree,id)->""
                                    else->"未安装能打开此文件的应用"
                                }
                            }
                        }
                        Row{
                            TextButton({view(false)}){Text("打开文件")}
                            TextButton({view(true)}){Text("打开所在文件夹")}
                        }
                        if(problem.isNotBlank())Sub(problem)
                    }
                }
            }
        }
    }
}

@Composable
private fun SentDetails(state: HomeDropState, item: UploadItem) {
    if (item.viaLan) Sub("局域网")
    Sub(describeUpload(item))
    if (item.kind == "error" || item.kind == "lost") {
        var confirm by remember(item) { mutableStateOf(false) }
        TextButton({ confirm = true }) { Text("取消此项重试") }
        if (confirm)
            AlertDialog(
                onDismissRequest = { confirm = false },
                title = { Text("取消这台设备的重试？") },
                text = { Text("不删除原文件，不撤回已上传的文件。最后一项结束后清理暂存副本。") },
                confirmButton = {
                    TextButton({
                        confirm = false
                        state.discardFailed(item)
                    }) {
                        Text("确认取消")
                    }
                },
                dismissButton = { TextButton({ confirm = false }) { Text("保留") } },
            )
    }
    if (item.downloaded) {
        Sub("✓ 已被下载" + (if (item.downloadedVia == "web") "（通过网页）" else "（对方设备）"))
    }
    val code = item.pickupCode
    if (item.serverId != null && item.kind == "delivered" && code == null) {
        OutlinedButton(onClick = { state.showQr(item) }) { Text("重新生成二维码 / 取件码") }
    } else if (code != null && (item.kind == "waiting" || item.kind == "delivered")) {
        Text("取件码 $code", style = MaterialTheme.typography.titleMedium)
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedButton(onClick = { state.showQr(item) }) { Text("二维码") }
            OutlinedButton(onClick = { state.copyPickup(item) }) { Text("复制取件信息") }
        }
    }
}

@Composable
fun QrDialog(state: HomeDropState) {
    val item = state.qrItem ?: return
    AlertDialog(
        onDismissRequest = { state.closeQr() },
        confirmButton = { TextButton(onClick = { state.closeQr() }) { Text("关闭") } },
        title = { Text("扫码取件") },
        text = {
            Column(
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                val bmp = state.qrBitmap
                if (bmp != null) {
                    Image(
                        bitmap = bmp.asImageBitmap(),
                        contentDescription = "取件二维码",
                        modifier = Modifier.size(240.dp),
                    )
                } else {
                    Text("正在生成二维码…")
                }
                Text(item.name, style = MaterialTheme.typography.bodyMedium)
                item.pickupCode?.let {
                    Text("或打开 ${state.base} 输入取件码 $it", style = MaterialTheme.typography.bodySmall)
                }
            }
        },
    )
}
