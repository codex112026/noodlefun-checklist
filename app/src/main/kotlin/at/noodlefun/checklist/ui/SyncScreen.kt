package at.noodlefun.checklist.ui

import at.noodlefun.checklist.data.Store
import androidx.compose.foundation.clickable
import androidx.compose.foundation.selection.triStateToggleable
import androidx.compose.material3.TriStateCheckbox
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.state.ToggleableState
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Card
import androidx.compose.material3.Surface
import androidx.compose.material3.Checkbox
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.ui.Alignment
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Modifier
import androidx.compose.runtime.Composable
import androidx.compose.ui.text.font.FontWeight
import at.noodlefun.checklist.data.fmtDateTime
import at.noodlefun.checklist.data.Forms
import at.noodlefun.checklist.data.Entry
import at.noodlefun.checklist.data.Logic

@Composable
private fun ReviewPanel(vm:AppViewModel,count:Int,onRefresh:()->Unit) {
    var open by remember { mutableStateOf(false) }
    val store=vm.store
    val enabled=!vm.syncBusy && !store.inSession && !vm.testMode && store.permissionCanView
    if(count>0)NfTextButton(onClick={open=true},enabled=enabled){
        Text("Zu prüfen · 待核对 $count  ›")
    }
    if(!open || count==0)return
    val context=androidx.compose.ui.platform.LocalContext.current
    var rows by remember { mutableStateOf<List<Store.Review>?>(null) }
    var selected by remember { mutableStateOf(emptySet<String>()) }
    var expanded by remember { mutableStateOf(emptySet<String>()) }
    var confirm by remember { mutableStateOf<Boolean?>(null) }
    var message by remember { mutableStateOf("") }
    var revision by remember { mutableStateOf(0) }
    LaunchedEffect(enabled,revision){
        selected=emptySet()
        confirm=null
        rows=null
        if(enabled)rows=withContext(Dispatchers.IO){store.reviewData()}
    }
    val shown=rows.orEmpty()
    val chosen=shown.filter { it.key in selected }
    val ready=enabled && chosen.isNotEmpty()
    val uniqueTargets=chosen.map { if(it.key.startsWith("review:")) it.key.substringAfter(':').substringAfter(':') else it.key }.distinct().size==chosen.size
    Dialog(onDismissRequest={if(!vm.reviewBusy)open=false},properties=DialogProperties(usePlatformDefaultWidth=false, decorFitsSystemWindows=false)){
        Surface(modifier=Modifier.fillMaxWidth().fillMaxHeight(0.90f)){
            Column(Modifier.safeDrawingPadding().padding(16.dp),verticalArrangement=Arrangement.spacedBy(8.dp)){
                Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.SpaceBetween){
                    Text("Zu prüfen · 待核对 $count",style=MaterialTheme.typography.titleLarge)
                    NfTextButton(onClick={open=false},enabled=!vm.reviewBusy){Text("Schließen · 关闭")}
                }
                val selectable=shown.filter { it.canRelease || it.canDiscard }.map { it.key }.toSet()
                val canSelect=enabled && selectable.isNotEmpty()
                val selectionState=when {
                    selected.isEmpty() -> ToggleableState.Off
                    selected.containsAll(selectable) -> ToggleableState.On
                    else -> ToggleableState.Indeterminate
                }
                Row(Modifier.fillMaxWidth().heightIn(min=48.dp).triStateToggleable(
                    state=selectionState, enabled=canSelect, role=Role.Checkbox,
                    onClick={ selected=if(selectionState==ToggleableState.On) emptySet() else selectable }
                ),verticalAlignment=Alignment.CenterVertically){
                    TriStateCheckbox(state=selectionState,onClick=null,enabled=canSelect,modifier=Modifier.padding(horizontal=8.dp))
                    Text("Alle · 全选    Ausgewählt · 已选 "+chosen.size+" / "+count,style=MaterialTheme.typography.bodyMedium)
                }
                if(!uniqueTargets)Text("Doppelte ID · 相同 ID 的副本请分别核对")
                if(message.isNotEmpty())Text(message)
                if(!enabled || rows==null)Text(if(vm.syncBusy || rows==null && enabled)"Bitte warten · 请稍候" else "Keine Freigabe · 无权限或处于测试模式")
                LazyColumn(Modifier.weight(1f),verticalArrangement=Arrangement.spacedBy(8.dp)){
                    for((category,group) in shown.groupBy { it.category }){
                        item { Text(category+" ("+group.size+")",fontWeight=FontWeight.Bold) }
                        items(group,key={it.key}){row->
                            val id=row.key
                            Card(Modifier.fillMaxWidth()){
                                Row(verticalAlignment=Alignment.CenterVertically){
                                    Checkbox(checked=id in selected,enabled=enabled && (row.canRelease || row.canDiscard),
                                        onCheckedChange={selected=if(it)selected+id else selected-id})
                                    Column(Modifier.weight(1f).clickable {
                                        expanded=if(id in expanded)expanded-id else expanded+id
                                    }.padding(10.dp)){
                                        Text(row.title,fontWeight=FontWeight.SemiBold)
                                        Text(row.details.lineSequence().firstOrNull().orEmpty(),style=MaterialTheme.typography.bodySmall)
                                        Text(if(id in expanded)"Weniger · 收起" else "Details · 展开详情",color=MaterialTheme.colorScheme.primary)
                                    }
                                }
                                if(id in expanded)Column(Modifier.padding(12.dp)){
                                    Text(row.details)
                                    if(row.note.isNotBlank())Text(row.note,color=MaterialTheme.colorScheme.error)
                                    row.pdf?.let { file-> NfTextButton(onClick={openPdf(context,file)}){Text("PDF öffnen · 查看月报")} }
                                    if(!row.canRelease && !row.canDiscard)Text("Nur Lesen · 仅供查看")
                                    else if(!row.canDiscard)Text("Nur Freigabe · 仅可恢复同步")
                                    else if(!row.canRelease)Text("Nur lokal entfernen · 仅可清理本地数据")
                                }
                            }
                        }
                    }
                }
                NfButton(onClick={confirm=true},enabled=ready && uniqueTargets && chosen.all { it.canRelease },modifier=Modifier.fillMaxWidth()){
                    Text("Freigeben · 确认正式数据并恢复同步")
                }
                NfOutlinedButton(onClick={confirm=false},enabled=ready && chosen.all { it.canDiscard },modifier=Modifier.fillMaxWidth()){
                    Text("Testdaten entfernen · 清理本地测试数据",color=MaterialTheme.colorScheme.error)
                }
            }
        }
    }
    confirm?.let { release->
        AlertDialog(onDismissRequest={confirm=null},
            title={Text(if(release)"Synchronisieren? · 确认恢复同步？" else "Lokal löschen? · 确认清理本地数据？")},
            text={Text("Ausgewählt · 已选 "+chosen.size+"\n"+chosen.groupingBy { it.category }.eachCount().entries.joinToString("\n"){it.key+" × "+it.value}+
                if(release)"\nNach Freigabe werden Daten synchronisiert. · 将进入正式同步队列，可能更新同 ID 的后台数据。"
                else "\nUnwiderruflich, nur lokal. · 将永久清理选中的本地数据及其签名或月报。后台数据不会删除，已同步记录可能重新下载。")},
            confirmButton={NfButton(enabled=ready,onClick={
                confirm=null
                vm.resolveReviews(chosen,release){ok->
                    message=if(!ok)"Bitte erneut prüfen · 处理未全部完成，请重新核对剩余项目"
                        else if(release)"Vorgemerkt · 已加入同步队列" else "Lokal entfernt · 已清理本地数据"
                    vm.toast(message)
                    revision++
                    onRefresh()
                }
            }){Text(if(release)"Freigeben · 确认恢复" else "Löschen · 确认清理")}},
            dismissButton={NfTextButton(onClick={confirm=null}){Text("Abbrechen · 取消")}})
    }
}

private fun conflictText(data:org.json.JSONObject,vm:AppViewModel):String {
    val form=data.optString("form")
    val title=Forms.all.find { it.id==form }?.let { "${it.de} · ${it.zh}" }
        ?: data.optString("list",form)
    val values=data.optJSONObject("v") ?: data.optJSONObject("attrs")
    val fields=values?.keys()?.asSequence()?.associateWith { values.optString(it) }.orEmpty()
    val name=data.optString("name")
    val stamp=data.optLong("updatedAt")
    val entry=Entry(data.optString("id"),form,data.optLong("t",stamp),fields,name,stamp)
    val lines=if(form.isEmpty()) emptyList() else runCatching { Logic.describe(entry,vm.store.lists.value) }.getOrDefault(emptyList())
    return buildString {
        appendLine("$title · $name")
        appendLine(fmtDateTime(stamp))
        if(data.optBoolean("deleted")) appendLine("Gelöscht · 已删除")
        if(data.has("active")) appendLine(if(data.optBoolean("active")) "Aktiv · 启用" else "Inaktiv · 停用")
        if(lines.isNotEmpty()) append(lines.joinToString("\n"))
        else fields.filterKeys { !it.startsWith("_") }.forEach { (k,v) -> appendLine("$k · $v") }
    }.trim()
}

@Composable
private fun RejectedUpload(vm:AppViewModel,key:String,version:Long,label:String,refresh:()->Unit) {
    var confirm by remember(key,version){mutableStateOf(false)}
    Text("$label · ${fmtDateTime(version)}")
    NfTextButton(onClick={confirm=true},enabled=!vm.syncBusy){Text("Upload aufgeben · 放弃上传")}
    if(confirm) androidx.compose.material3.AlertDialog(
        onDismissRequest={confirm=false},
        title={Text("Upload aufgeben? · 放弃上传？")},
        text={Text("Lokal behalten. Erneuter Upload erst nach Änderung. · 保留本地内容，修改后才会重新上传。")},
        confirmButton={NfButton(enabled=!vm.syncBusy,onClick={
            vm.store.abandonUpload(key,version)
            confirm=false
            refresh()
        }){Text("Bestätigen · 确认")}},
        dismissButton={NfButton(onClick={confirm=false}){Text("Abbrechen · 取消")}})
}

/** Synchronisierungsseite nach erfolgreicher Erstaktivierung; Aktivierung erfolgt nur beim App-Start. */
@Composable
fun SyncScreen(vm: AppViewModel) {
    FormScreen("Synchronisierung", "同步（网页后台）", onBack = vm::back) {
        if (!vm.testMode) {
            Text("Aktiviert · Offline nutzbar · Automatische Synchronisierung.\n已激活 · 支持离线 · 自动同步。", style = MaterialTheme.typography.bodySmall)
        }
        Text("Server · 服务器: ${vm.store.syncUrl}", fontWeight = FontWeight.SemiBold)
        var refresh by remember { mutableStateOf(0) }
        val heldCount=vm.store.reviewCount
        ReviewPanel(vm,heldCount){refresh++}
        val copies=remember(refresh,vm.syncBusy,vm.syncStatus){vm.store.conflicts()}
        if(!vm.testMode && vm.store.permissionCanView && copies.isNotEmpty()){
            var expanded by remember { mutableStateOf(false) }
            NfButton(onClick={expanded=!expanded}){ Text("Lokale Konflikte · 本地冲突副本 (${copies.size})") }
            if(expanded) copies.forEach { copy ->
                val data=org.json.JSONObject(copy)
                if(!data.has("form") || data.optString("form") in vm.store.permissionVisibleForms){
                    Text(conflictText(data,vm))
                    var confirm by remember(copy){mutableStateOf(false)}
                    NfButton(onClick={confirm=true}){Text("Kopie verwerfen · 放弃副本")}
                    if(confirm) androidx.compose.material3.AlertDialog(
                        onDismissRequest={confirm=false},
                        title={Text("Lokale Kopie endgültig löschen? · 永久删除本地副本？")},
                        confirmButton={NfButton(onClick={vm.store.dismissConflict(copy);confirm=false;refresh++}){Text("Löschen · 删除")}},
                        dismissButton={NfButton(onClick={confirm=false}){Text("Abbrechen · 取消")}})
                }
            }
        }
        if(!vm.testMode && vm.store.permissionCanView && !vm.syncBusy){
            val store=vm.store
            val update={ vm.uploadAbandoned(); refresh+=1 }
            if(store.rejectedEntries.isNotEmpty()) store.entriesToPush().filter {
                it.id in store.rejectedEntries && it.formId in store.permissionVisibleForms
            }.forEach { e ->
                val title=Forms.all.find{it.id==e.formId}?.let{"${it.de} · ${it.zh}"} ?: e.formId
                RejectedUpload(vm,e.id,e.updatedAt,"$title · ${e.signerName}",update)
            }
            if(store.rejectedItems.isNotEmpty()) store.itemsToPush().forEach { (list,item) ->
                val k="$list:${item.id}"
                if(k in store.rejectedItems) RejectedUpload(vm,k,item.updatedAt,"$list · ${item.name}",update)
            }
        }
        val last = vm.store.lastSyncAt
        if (last > 0L) Text("Letzter Abgleich · 上次同步: ${fmtDateTime(last)}", style = MaterialTheme.typography.bodySmall)
        NfButton(onClick = { vm.syncNowManual() }, enabled = !vm.syncBusy) {
            Text(if (vm.syncBusy) "Synchronisiere … · 同步中…" else "Jetzt synchronisieren · 立即同步")
        }
        if (vm.syncStatus.isNotBlank()) {
            val isError = vm.syncStatus.startsWith("Fehler")
            Text(vm.syncStatus, color = if (isError) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurface, fontWeight = FontWeight.SemiBold)
        }
    }
}

/** Erzwungener Erststart-Bildschirm. Lokaler Token verhindert erneute Eingabe bei jedem Neustart. */
@Composable
fun ActivationScreen(vm: AppViewModel) {
    val defaultServer = "https://check.noodlefun.at"
    androidx.compose.runtime.key("first-activation") {
        var url by remember { mutableStateOf(vm.store.syncUrl.ifBlank { defaultServer }) }
        var email by remember { mutableStateOf("") }
        var name by remember { mutableStateOf(android.os.Build.MODEL ?: "Gerät") }
        FormScreen("Gerät aktivieren", "设备激活", onBack = {}, showBack = false) {
            if(vm.pendingApproval){
                Text("Wartet auf Freigabe · 等待管理员授权")
                Text("Geräte-ID · 设备 ID: ${vm.store.activationDeviceId}",fontWeight=FontWeight.SemiBold)
                NfButton(onClick=vm::checkApproval,enabled=!vm.syncBusy,modifier=Modifier.fillMaxWidth()){Text("Freigabe prüfen · 检查授权")}
                NfTextButton(onClick=vm::unpair,enabled=!vm.syncBusy){Text("Antrag lokal verlassen · 退出本机申请")}
            } else {
            Text("Freigegebene E-Mail-Adresse eingeben. Kein Bestätigungscode erforderlich. Gerätefreigabe durch den Administrator nötig. · 输入授权邮箱，无需验证码，仍须管理员批准设备。", style = MaterialTheme.typography.bodySmall)
            Text("Groß-/Kleinschreibung beachten. · 注意区分大小写。", style = MaterialTheme.typography.bodySmall)
            TextInput("Server-Adresse · 服务器地址", url, { url = it })
            TextInput("Freigegebene E-Mail-Adresse · 管理员授权邮箱", email, { email = it })
            TextInput("Name dieses Geräts · 设备名称", name, { name = it })
            NfButton(onClick = { vm.activateDevice(url, email, name) }, enabled = !vm.syncBusy && url.isNotBlank() && email.trim().isNotBlank(), modifier = Modifier.fillMaxWidth()) {
                Text(if (vm.syncBusy) "Bitte warten … · 请稍候…" else "Aktivieren · 激活")
            }
            }
            if (vm.syncStatus.isNotBlank()) {
                Text(vm.syncStatus, color = MaterialTheme.colorScheme.error, fontWeight = FontWeight.SemiBold)
            }
        }
    }
}
