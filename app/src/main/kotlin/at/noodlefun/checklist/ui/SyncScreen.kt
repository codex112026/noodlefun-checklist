package at.noodlefun.checklist.ui

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.foundation.layout.fillMaxWidth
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
        if(heldCount>0)Text("Zu prüfen · 待核对 $heldCount",style=MaterialTheme.typography.bodySmall)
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
