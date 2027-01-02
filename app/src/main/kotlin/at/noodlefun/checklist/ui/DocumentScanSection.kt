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
import androidx.compose.runtime.saveable.rememberSaveable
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
    val testScan=vm.testMode || vm.store.inSession
    val owner=scanOwner(ownerFor(vm.store),testScan)
    var launchedOwner by rememberSaveable { mutableStateOf<String?>(null) }
    val queue=remember(context){DocumentQueue(context.applicationContext)}
    val cache=remember(context){ConfigCache(context.applicationContext)}
    val scope=rememberCoroutineScope()
    var pending by remember(owner){mutableStateOf(queue.pendingDraft(owner)!=null)}
    var show by remember(owner){mutableStateOf(false)}
    var busy by remember{mutableStateOf(false)}
    var status by remember(owner){mutableStateOf("")}
    val templates=remember(owner){ScanTemplates(context,vm.store,owner)}
    var issuer by remember(owner){mutableStateOf("")}
    var reviewed by remember(owner){mutableStateOf(false)}
    var scanNotice by remember(owner){mutableStateOf("")}
    var suggestion by remember(owner){mutableStateOf(DocumentInfo("","",""))}
    var supplier by remember(owner){mutableStateOf("")}
    var number by remember(owner){mutableStateOf("")}
    var invoiceDay by remember(owner){mutableStateOf("")}
    var references by remember(owner){mutableStateOf("")}
    var type by remember(owner){mutableStateOf("")}
    var error by remember(owner){mutableStateOf("")}
    var discard by remember(owner){mutableStateOf(false)}
    var approvedStatus by remember(owner){mutableStateOf(cache.message(owner))}
    var queueStatus by remember(owner){mutableStateOf("")}
    var held by remember(owner){mutableStateOf(queue.held(owner))}
    var recoverId by remember(owner){mutableStateOf<String?>(null)}
    var lastPdf by remember(owner){mutableStateOf<android.net.Uri?>(null)}
    fun updateQueue(){
        held=queue.held(owner)
        val jobs=queue.entries().map{it.second}.filter{it.optString("owner")==owner}
        val waiting=jobs.count{it.optString("status")=="pending"}
        val failed=jobs.count{it.optString("status")=="pending"&&it.optString("lastError").isNotBlank()}
        val uploaded=jobs.count{it.optString("status")=="uploaded"}
        queueStatus=if(waiting+uploaded>0)"${waiting} ausstehend · 待上传 / ${uploaded} gesendet · 已上传"+if(failed>0)" · ${failed} Fehler · 失败待重试" else "" else ""
    }
    val latestOwner by rememberUpdatedState(owner)
    fun review(result:DocumentInfo=DocumentInfo("","",""), notice:String=""){
        reviewed=true
        scanNotice=notice
        suggestion=result
        supplier=d["supplier"].ifBlank{result.supplier}
        number=d["docnr"].ifBlank{result.number}
        type=d["docType"].ifBlank{result.type}
        invoiceDay=if(type=="RN")result.date else ""
        references=if(type=="RN")result.refs.joinToString(", ") else ""
        error="";show=true
    }
    fun storeScan(uri:android.net.Uri,first:android.net.Uri?,originalOwner:String){
        issuer=""
        busy=true
        scope.launch{
            try{
                val draft=withContext(Dispatchers.IO){
                    val file=queue.saveDraft(originalOwner,uri)
                    if(originalOwner.startsWith("test-"))vm.store.noteDraft(originalOwner,shaFile(file))
                    file
                }
                if(latestOwner!=originalOwner){status="Gerät gewechselt · 身份已变化，扫描已保留";return@launch}
                pending=true
                // Clear only after the new draft was saved for this owner.
                d["docdate"]=""
                d["docref"]=""
                invoiceDay=""
                references=""
                // The PDF has already been saved. OCR failure never destroys the
                // draft or prevents manual confirmation.
                var bitmap:android.graphics.Bitmap?=null
                val image=runCatching{withContext(Dispatchers.IO){
                    if(first!=null)InputImage.fromFilePath(context,first) else {
                        val fd=android.os.ParcelFileDescriptor.open(draft,android.os.ParcelFileDescriptor.MODE_READ_ONLY)
                        android.graphics.pdf.PdfRenderer(fd).use{renderer->
                            renderer.openPage(0).use{page->
                                val scale=1600.0/maxOf(page.width,page.height)
                                val rendered=android.graphics.Bitmap.createBitmap(maxOf(1,(page.width*scale).toInt()),maxOf(1,(page.height*scale).toInt()),android.graphics.Bitmap.Config.ARGB_8888)
                                bitmap=rendered
                                rendered.eraseColor(android.graphics.Color.WHITE)
                                page.render(rendered,null,null,android.graphics.pdf.PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY)
                                InputImage.fromBitmap(rendered,0)
                            }
                        }
                    }
                }}.getOrNull()
                if(image==null){bitmap?.recycle();review(notice="Bild nicht lesbar · 无法读取首页，请手动填写");return@launch}
                val recognizer=TextRecognition.getClient(TextRecognizerOptions.DEFAULT_OPTIONS)
                val recognized=suspendCancellableCoroutine<String?>{cont->
                    recognizer.process(image).addOnCompleteListener{task->
                        val text=if(task.isSuccessful)task.result?.text else null
                        recognizer.close()
                        bitmap?.recycle()
                        if(cont.isActive)cont.resume(text)
                    }
                }
                if(latestOwner==originalOwner){
                    if(recognized.isNullOrBlank()) review(notice="OCR ohne Text · OCR 未读到文字，请手动填写")
                    else {
                        val base=recognizeDocument(recognized,suppliers)
                        issuer=if(testScan) "" else issuerKey(recognized)
                        val result=runCatching { templates.suggest(recognized,issuer,base) }.getOrDefault(base)
                        review(result, if(result.valid) "" else "Text erkannt, Angaben unklar · 已读到文字，字段不完整或有冲突，请核对")
                    }
                }
            }catch(e:kotlinx.coroutines.CancellationException){throw e}
            catch(e:Exception){if(queue.pendingDraft(originalOwner)!=null && latestOwner==originalOwner){pending=true;status="OCR nicht verfügbar · OCR 不可用，可手动填写";review(notice=status)}else status="Scan konnte nicht gespeichert werden · 扫描未保存，请重试"}
            finally{busy=false}
        }
    }
    val scanner=rememberLauncherForActivityResult(ActivityResultContracts.StartIntentSenderForResult()){res->
        val captureOwner=launchedOwner;launchedOwner=null
        if(res.resultCode==Activity.RESULT_OK && captureOwner!=null){
            val result=GmsDocumentScanningResult.fromActivityResultIntent(res.data)
            val pdf=result?.pdf?.uri
            if(pdf!=null)storeScan(pdf,result.pages?.firstOrNull()?.imageUri,captureOwner)
            else status="Kein PDF erhalten · 未获得 PDF"
        }else status="Scan abgebrochen · 已取消"
    }
    val importPdf=rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()){uri->val captureOwner=launchedOwner;launchedOwner=null;if(uri!=null&&captureOwner!=null)storeScan(uri,null,captureOwner)}
    val canScan=vm.store.permissionCanFill
    LaunchedEffect(owner){
        if(!testScan && owner.isNotBlank())DocumentUploadWorker.schedule(context.applicationContext)
        WorkManager.getInstance(context).getWorkInfosByTagFlow("nf-documents").collect{
            approvedStatus=cache.message(owner)
            updateQueue()
        }
    }
    HeaderCard(title="Beleg scannen · 单据扫描",icon=Li.ClipboardList,ghost=Li.PackageOpen){
        if(pending){
            NfButton(onClick={if(reviewed)show=true else review()},enabled=!busy&&canScan,modifier=Modifier.fillMaxWidth()){Text("Scan prüfen · 核对已扫描单据")}
            NfTextButton(onClick={discard=true},enabled=!busy){Text("Scan verwerfen · 丢弃扫描草稿")}
            // Keep the PDF available if the user dismisses the review.
        }else{
            NfButton(onClick={
                val activity=context as? Activity
                if(activity==null){status="Scanner nicht verfügbar · 扫描不可用";return@NfButton}
                busy=true
                launchedOwner=owner
                val options=GmsDocumentScannerOptions.Builder().setGalleryImportAllowed(true).setPageLimit(30)
                    .setResultFormats(GmsDocumentScannerOptions.RESULT_FORMAT_JPEG,GmsDocumentScannerOptions.RESULT_FORMAT_PDF)
                    .setScannerMode(GmsDocumentScannerOptions.SCANNER_MODE_FULL).build()
                GmsDocumentScanning.getClient(options).getStartScanIntent(activity).addOnSuccessListener{
                    busy=false;scanner.launch(IntentSenderRequest.Builder(it).build())
                }.addOnFailureListener{busy=false;launchedOwner=null;status="Scanner nicht verfügbar. PDF auswählen · 扫描不可用，可选 PDF"}
            },enabled=!busy&&canScan,modifier=Modifier.fillMaxWidth()){Text("Lieferschein / Rechnung scannen · 扫描送货单 / 发票")}
            NfTextButton(onClick={launchedOwner=owner;importPdf.launch(arrayOf("application/pdf"))},enabled=!busy&&canScan){Text("PDF auswählen · 选择已有 PDF")}
        }
        if(!canScan)Text("Keine Freigabe · 无填写权限")
        if(testScan)Text("Testmodus · 测试单据仅保存在本机，不会自动上传。",color=MaterialTheme.colorScheme.error)
        if(status.isNotBlank())Text(status)
        if(approvedStatus.isNotBlank())Text(approvedStatus,style=MaterialTheme.typography.bodySmall)
        if(queueStatus.isNotBlank())Text(queueStatus,style=MaterialTheme.typography.bodySmall)
        if(!testScan && held.isNotEmpty()){
            Text("Zurückgehalten · 已保留待恢复：${held.size}")
            held.forEach{job->
                Text(job.optString("name"),style=MaterialTheme.typography.bodySmall)
                NfTextButton(onClick={
                    runCatching{context.startActivity(android.content.Intent(android.content.Intent.ACTION_VIEW).setDataAndType(android.net.Uri.parse(job.getString("uri")),"application/pdf").addFlags(android.content.Intent.FLAG_GRANT_READ_URI_PERMISSION))}
                        .onFailure{status="PDF nicht verfügbar · 原始 PDF 不可用"}
                }){Text("PDF öffnen · 打开原始 PDF")}
                NfTextButton(onClick={recoverId=job.optString("id")},enabled=!busy&&canScan){Text("Wiederherstellen · 恢复上传")}
            }

        }
        lastPdf?.let{uri->NfTextButton(onClick={
            runCatching{context.startActivity(android.content.Intent(android.content.Intent.ACTION_VIEW).setDataAndType(uri,"application/pdf").addFlags(android.content.Intent.FLAG_GRANT_READ_URI_PERMISSION))}
                .onFailure{status="PDF kann nicht geöffnet werden · 无法打开 PDF"}
        }){Text("PDF öffnen · 打开 PDF")}}
    }
    recoverId?.let{id->
        val job=held.firstOrNull{it.optString("id")==id}
        val oldTarget=job?.optString("destination").orEmpty()
        val changed=job?.optString("lastError")=="destination_changed"
        val newTarget=if(changed) ConfigCache(context).get(owner)?.destination else null
        AlertDialog(onDismissRequest={recoverId=null},title={Text("Upload wiederherstellen · 恢复上传？")},
        text={Text(if(changed) "Altes Ziel · 原目标：$oldTarget\nNeues Ziel · 新目标：${newTarget ?: "未确认"}\n旧目标可能已收到单据，请确认后再改投，避免重复。" else "Nur bei identischem HomeDrop-Ziel und unverändertem PDF. · 仅在目标一致、原文件完整时重新排队，不自动跨身份发送。")},
        confirmButton={NfTextButton(onClick={
            recoverId=null;busy=true
            scope.launch{
                try{
                    val recovered=DocumentUploadWorker.recover(context.applicationContext,id,if(changed) newTarget ?: "" else null)
                    status=if(recovered)"Wiederhergestellt · 已重新排队" else "Ziel oder Datei nicht bestätigt · 目标或原文件无法确认，已保留"
                    if(recovered)DocumentUploadWorker.schedule(context.applicationContext,true)
                    updateQueue()
                }finally{busy=false}
            }
        }){Text("Bestätigen · 确认")}},dismissButton={NfTextButton(onClick={recoverId=null}){Text("Abbrechen · 取消")}})}
    if(discard)AlertDialog(onDismissRequest={discard=false},title={Text("Scanentwurf löschen? · 删除扫描草稿？")},
        text={Text("Gespeicherte PDFs bleiben erhalten. · 已保存的 PDF 不受影响。")},
        confirmButton={NfTextButton(onClick={queue.discardDraft(owner);reviewed=false;pending=false;discard=false;status=""}){Text("Löschen · 删除")}},
        dismissButton={NfTextButton(onClick={discard=false}){Text("Abbrechen · 取消")}})
    if(show)AlertDialog(
        onDismissRequest={if(!busy)show=false},
        title={Text("Beleg prüfen · 单据信息核对")},
        text={Column(Modifier.verticalScroll(rememberScrollState()),verticalArrangement=Arrangement.spacedBy(8.dp)){
            if(scanNotice.isNotBlank())Text(scanNotice)
            if(listOf(suggestion.supplier to supplier,suggestion.number to number,suggestion.type to type).any{(a,b)->a.isNotBlank()&&b.isNotBlank()&&!a.equals(b,true)})
                Text("OCR weicht ab · OCR 与当前填写不同：${suggestion.supplier} ${suggestion.type} ${suggestion.number}")
            OutlinedTextField(value=supplier,onValueChange={supplier=it},label={Text("Lieferant · 供应商")},singleLine=true)
            HistoryChips(suppliers){supplier=it}
            Row(horizontalArrangement=Arrangement.spacedBy(8.dp)){
                FilterChip(selected=type=="LS",onClick={type="LS";invoiceDay="";references=""},label={Text("LS · 送货单")})
                FilterChip(selected=type=="RN",onClick={type="RN"},label={Text("RN · 发票")})
            }
            OutlinedTextField(value=number,onValueChange={number=it},label={Text("Belegnummer · 单据编号")},singleLine=true)
            if(type=="RN"){
                OutlinedTextField(value=invoiceDay,onValueChange={invoiceDay=it},
                    label={Text("Rechnungsdatum · 发票日期")},placeholder={Text("yyyy-MM-dd")},singleLine=true)
                OutlinedTextField(value=references,onValueChange={references=it},
                    label={Text("Lieferschein-Nr. · 关联送货单号")},placeholder={Text("Mit Komma trennen · 逗号分隔")})
            }
            if(error.isNotBlank())Text(error,color=MaterialTheme.colorScheme.error)
        }},
        confirmButton={NfButton(enabled=!busy&&canScan,onClick={
            val date=if(type=="RN" && invoiceDay.isNotBlank()){
                parseInvoiceDate(invoiceDay.trim())?.toString() ?: run {
                    error="Ungültiges Datum · 日期无效";return@NfButton
                }
            }else ""
            val refs=if(type=="RN") references.split(',', '，').map { it.trim() }
                .filter { it.isNotBlank() && !it.equals(number.trim(),true) }.distinct() else emptyList()
            val info=DocumentInfo(supplier.trim(),type,number.trim(),date,refs)
            if(!info.valid){error="Bitte alle Belegdaten ergänzen · 请补全信息";return@NfButton}
            val confirmedOwner=owner
            val confirmedIssuer=issuer
            busy=true
            scope.launch{
                try{
                    val cfg=withContext(Dispatchers.IO){cache.get(confirmedOwner)}
                    val job=withContext(Dispatchers.IO){
                        queue.finalize(confirmedOwner,info,cfg,confirmedOwner==latestOwner && vm.store.syncConfigured&&!vm.store.permissionTestMode&&!vm.store.pendingTestQuarantineAck)
                    }
                    if(latestOwner==confirmedOwner){d["supplier"]=info.supplier;d["docnr"]=info.number;d["docType"]=info.type
                        d["docdate"]=info.date
                        d["docref"]=info.refs.joinToString(", ")
                        reviewed=false;pending=false;show=false}
                    val learningFailed = if(!testScan && latestOwner==confirmedOwner && confirmedIssuer.isNotBlank()){
                        try {
                            withContext(Dispatchers.IO){
                                if(templates.confirmed(confirmedIssuer,info))
                                    at.noodlefun.checklist.sync.TemplateUploadWorker.schedule(context.applicationContext)
                            }
                            false
                        } catch(e:kotlinx.coroutines.CancellationException){throw e}
                        catch(_:Exception){true}
                    } else false
                    lastPdf=android.net.Uri.parse(job.getString("uri"))
                    updateQueue()
                    status=if(job.optBoolean("eligible"))"PDF gespeichert · 已保存，等待自动上传" else "PDF lokal gespeichert · 仅本地保存"
                    if(learningFailed)status+=" · Vorlage nicht bestätigt · 模板学习未确认"
                    if(job.optBoolean("eligible"))DocumentUploadWorker.schedule(context.applicationContext,true,job.getString("id"))
                }catch(e:Exception){error="Speichern fehlgeschlagen; Scan bleibt erhalten · 保存失败，扫描已保留"}
                finally{busy=false}
            }
        }){Text(if(testScan) "Lokal speichern · 仅本地保存" else "Speichern · 保存并上传")}},
        dismissButton={NfTextButton(enabled=!busy,onClick={show=false}){Text("Später · 稍后")}}
    )
}
