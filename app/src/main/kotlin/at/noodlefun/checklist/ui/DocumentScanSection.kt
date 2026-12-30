package at.noodlefun.checklist.ui

import android.app.Activity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.IntentSenderRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import at.noodlefun.checklist.documents.*
import com.google.mlkit.vision.documentscanner.GmsDocumentScannerOptions
import com.google.mlkit.vision.documentscanner.GmsDocumentScanning
import com.google.mlkit.vision.documentscanner.GmsDocumentScanningResult
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.text.TextRecognition
import com.google.mlkit.vision.text.latin.TextRecognizerOptions
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlin.coroutines.resume
import androidx.work.WorkManager
import kotlinx.coroutines.withContext

@Composable
internal fun DocumentScanSection(vm:AppViewModel,d:FormDraft,suppliers:List<String>){
    val context=LocalContext.current
    val owner=ownerFor(vm.store)
    val queue=remember(context){DocumentQueue(context.applicationContext)}
    val cache=remember(context){ConfigCache(context.applicationContext)}
    val scope=rememberCoroutineScope()
    var pending by remember(owner){mutableStateOf(queue.pendingDraft(owner)!=null)}
    var show by remember{mutableStateOf(false)}
    var busy by remember{mutableStateOf(false)}
    var status by remember{mutableStateOf("")}
    var suggestion by remember{mutableStateOf(DocumentInfo("","",""))}
    var supplier by remember{mutableStateOf("")}
    var number by remember{mutableStateOf("")}
    var type by remember{mutableStateOf("")}
    var error by remember{mutableStateOf("")}
    var discard by remember{mutableStateOf(false)}
    var approvedStatus by remember(owner){mutableStateOf(cache.message(owner))}
    var queueStatus by remember(owner){mutableStateOf("")}
    var lastPdf by remember{mutableStateOf<android.net.Uri?>(null)}
    fun updateQueue(){
        val jobs=queue.entries().map{it.second}.filter{it.optString("owner")==owner}
        val waiting=jobs.count{it.optString("status")=="pending"}
        val failed=jobs.count{it.optString("status")=="pending"&&it.optString("lastError").isNotBlank()}
        val uploaded=jobs.count{it.optString("status")=="uploaded"}
        queueStatus=if(waiting+uploaded>0)"${waiting} ausstehend · 待上传 / ${uploaded} gesendet · 已上传"+if(failed>0)" · ${failed} Fehler · 失败待重试" else "" else ""
    }
    val latestOwner by rememberUpdatedState(owner)
    fun review(result:DocumentInfo=DocumentInfo("","","")){
        suggestion=result
        supplier=d["supplier"].ifBlank{result.supplier}
        number=d["docnr"].ifBlank{result.number}
        type=d["docType"].ifBlank{result.type}
        error="";show=true
    }
    fun storeScan(uri:android.net.Uri,first:android.net.Uri?){
        val originalOwner=owner
        busy=true
        scope.launch{
            try{
                withContext(Dispatchers.IO){queue.saveDraft(originalOwner,uri)}
                if(latestOwner!=originalOwner){status="Gerät gewechselt · 身份已变化，扫描已保留";return@launch}
                pending=true
                // The PDF has already been saved. OCR failure never destroys the
                // draft or prevents manual confirmation.
                if(first==null){review();return@launch}
                val image=runCatching{withContext(Dispatchers.IO){InputImage.fromFilePath(context,first)}}.getOrNull()
                if(image==null){review();return@launch}
                val recognizer=TextRecognition.getClient(TextRecognizerOptions.DEFAULT_OPTIONS)
                val recognized=suspendCancellableCoroutine<String?>{cont->
                    recognizer.process(image).addOnCompleteListener{task->
                        val text=if(task.isSuccessful)task.result?.text else null
                        recognizer.close()
                        if(cont.isActive)cont.resume(text)
                    }
                }
                if(latestOwner==originalOwner)review(recognized?.let{recognizeDocument(it,suppliers)}?:DocumentInfo("","",""))
            }catch(e:Exception){status="Scan konnte nicht gespeichert werden · 扫描未保存，请重试"}
            finally{busy=false}
        }
    }
    val scanner=rememberLauncherForActivityResult(ActivityResultContracts.StartIntentSenderForResult()){res->
        if(res.resultCode==Activity.RESULT_OK){
            val result=GmsDocumentScanningResult.fromActivityResultIntent(res.data)
            val pdf=result?.pdf?.uri
            if(pdf!=null)storeScan(pdf,result.pages?.firstOrNull()?.imageUri)
            else status="Kein PDF erhalten · 未获得 PDF"
        }else status="Scan abgebrochen · 已取消"
    }
    val importPdf=rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()){uri->uri?.let{storeScan(it,null)}}
    val canScan=vm.store.permissionCanFill && !vm.store.permissionTestMode && !vm.store.pendingTestQuarantineAck
    LaunchedEffect(owner){
        if(owner.isNotBlank())DocumentUploadWorker.schedule(context.applicationContext)
        WorkManager.getInstance(context).getWorkInfosForUniqueWorkFlow("nf-documents-upload").collect{
            approvedStatus=cache.message(owner)
            updateQueue()
        }
    }
    HeaderCard(title="Beleg scannen · 单据扫描",icon=Li.ClipboardList,ghost=Li.PackageOpen){
        if(pending){
            Button(onClick={review()},enabled=!busy&&canScan,modifier=Modifier.fillMaxWidth()){Text("Scan prüfen · 核对已扫描单据")}
            TextButton(onClick={discard=true},enabled=!busy){Text("Scan verwerfen · 丢弃扫描草稿")}
            // Keep the PDF available if the user dismisses the review.
        }else{
            Button(onClick={
                val activity=context as? Activity
                if(activity==null){status="Scanner nicht verfügbar · 扫描不可用";return@Button}
                busy=true
                val options=GmsDocumentScannerOptions.Builder().setGalleryImportAllowed(true).setPageLimit(30)
                    .setResultFormats(GmsDocumentScannerOptions.RESULT_FORMAT_JPEG,GmsDocumentScannerOptions.RESULT_FORMAT_PDF)
                    .setScannerMode(GmsDocumentScannerOptions.SCANNER_MODE_FULL).build()
                GmsDocumentScanning.getClient(options).getStartScanIntent(activity).addOnSuccessListener{
                    busy=false;scanner.launch(IntentSenderRequest.Builder(it).build())
                }.addOnFailureListener{busy=false;status="Scanner nicht verfügbar. PDF auswählen · 扫描不可用，可选 PDF"}
            },enabled=!busy&&canScan,modifier=Modifier.fillMaxWidth()){Text("Lieferschein / Rechnung scannen · 扫描送货单 / 发票")}
            TextButton(onClick={importPdf.launch(arrayOf("application/pdf"))},enabled=!busy&&canScan){Text("PDF auswählen · 选择已有 PDF")}
        }
        if(!canScan)Text("Keine Freigabe / Testmodus · 无权限或测试模式")
        if(status.isNotBlank())Text(status)
        if(approvedStatus.isNotBlank())Text(approvedStatus,style=MaterialTheme.typography.bodySmall)
        if(queueStatus.isNotBlank())Text(queueStatus,style=MaterialTheme.typography.bodySmall)
        lastPdf?.let{uri->TextButton(onClick={
            runCatching{context.startActivity(android.content.Intent(android.content.Intent.ACTION_VIEW).setDataAndType(uri,"application/pdf").addFlags(android.content.Intent.FLAG_GRANT_READ_URI_PERMISSION))}
                .onFailure{status="PDF kann nicht geöffnet werden · 无法打开 PDF"}
        }){Text("PDF öffnen · 打开 PDF")}}
    }
    if(discard)AlertDialog(onDismissRequest={discard=false},title={Text("Scanentwurf löschen? · 删除扫描草稿？")},
        text={Text("Gespeicherte PDFs bleiben erhalten. · 已保存的 PDF 不受影响。")},
        confirmButton={TextButton(onClick={queue.discardDraft(owner);pending=false;discard=false;status=""}){Text("Löschen · 删除")}},
        dismissButton={TextButton(onClick={discard=false}){Text("Abbrechen · 取消")}})
    if(show)AlertDialog(
        onDismissRequest={if(!busy)show=false},
        title={Text("Beleg prüfen · 单据信息核对")},
        text={Column(Modifier.verticalScroll(rememberScrollState()),verticalArrangement=Arrangement.spacedBy(8.dp)){
            if(listOf(suggestion.supplier to supplier,suggestion.number to number,suggestion.type to type).any{(a,b)->a.isNotBlank()&&b.isNotBlank()&&!a.equals(b,true)})
                Text("OCR weicht ab · OCR 与当前填写不同：${suggestion.supplier} ${suggestion.type} ${suggestion.number}")
            OutlinedTextField(value=supplier,onValueChange={supplier=it},label={Text("Lieferant · 供应商")},singleLine=true)
            HistoryChips(suppliers){supplier=it}
            Row(horizontalArrangement=Arrangement.spacedBy(8.dp)){
                FilterChip(selected=type=="LS",onClick={type="LS"},label={Text("LS · 送货单")})
                FilterChip(selected=type=="RN",onClick={type="RN"},label={Text("RN · 发票")})
            }
            OutlinedTextField(value=number,onValueChange={number=it},label={Text("Belegnummer · 单据编号")},singleLine=true)
            if(error.isNotBlank())Text(error,color=MaterialTheme.colorScheme.error)
        }},
        confirmButton={Button(enabled=!busy&&canScan,onClick={
            val info=DocumentInfo(supplier.trim(),type,number.trim())
            if(!info.valid){error="Bitte alle Belegdaten ergänzen · 请补全信息";return@Button}
            val confirmedOwner=owner
            busy=true
            scope.launch{
                try{
                    val cfg=withContext(Dispatchers.IO){cache.get(confirmedOwner)}
                    val job=withContext(Dispatchers.IO){
                        queue.finalize(confirmedOwner,info,cfg,vm.store.syncConfigured&&!vm.store.permissionTestMode&&!vm.store.pendingTestQuarantineAck)
                    }
                    if(latestOwner==confirmedOwner){d["supplier"]=info.supplier;d["docnr"]=info.number;d["docType"]=info.type;pending=false;show=false}
                    lastPdf=android.net.Uri.parse(job.getString("uri"))
                    updateQueue()
                    status=if(job.optBoolean("eligible"))"PDF gespeichert · 已保存，等待自动上传" else "PDF lokal gespeichert · 仅本地保存"
                    DocumentUploadWorker.schedule(context.applicationContext)
                }catch(e:Exception){error="Speichern fehlgeschlagen; Scan bleibt erhalten · 保存失败，扫描已保留"}
                finally{busy=false}
            }
        }){Text("Speichern · 保存并上传")}},
        dismissButton={TextButton(enabled=!busy,onClick={show=false}){Text("Später · 稍后")}}
    )
}
