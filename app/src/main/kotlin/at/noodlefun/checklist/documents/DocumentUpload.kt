package at.noodlefun.checklist.documents

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.AtomicFile
import android.util.Base64
import androidx.work.BackoffPolicy
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import at.noodlefun.checklist.data.Store
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.withContext
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.security.KeyStore
import java.util.UUID
import java.util.concurrent.TimeUnit
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/** Cached application credential is scoped to the paired Checklist account
 * and encrypted with a non-exported Android Keystore key. */
internal class ConfigCache(private val context: Context) {
    private val dir=File(context.filesDir,"documents-v1").apply{mkdirs()}
    private val cache=AtomicFile(File(dir,"config.enc"))
    private val status=AtomicFile(File(dir,"config.status"))
    private val alias="nf-documents-home-drop-v1"
    private fun key():SecretKey {
        val ks=KeyStore.getInstance("AndroidKeyStore").apply{load(null)}
        (ks.getKey(alias,null) as? SecretKey)?.let{return it}
        return KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES,"AndroidKeyStore").apply{
            init(KeyGenParameterSpec.Builder(alias,KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM).setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE).build())
        }.generateKey()
    }
    fun get(owner:String):UploadConfig?=runCatching {
        require(owner.isNotBlank())
        val o=cache.readJson()?:return null
        require(o.getString("owner")==owner)
        val c=Cipher.getInstance("AES/GCM/NoPadding")
        c.init(Cipher.DECRYPT_MODE,key(),GCMParameterSpec(128,Base64.decode(o.getString("iv"),Base64.NO_WRAP)))
        c.updateAAD(owner.toByteArray())
        UploadConfig.from(JSONObject(String(c.doFinal(Base64.decode(o.getString("data"),Base64.NO_WRAP)))))
    }.getOrNull()
    fun save(owner:String,data:JSONObject){
        UploadConfig.from(data)
        val c=Cipher.getInstance("AES/GCM/NoPadding").apply{init(Cipher.ENCRYPT_MODE,key());updateAAD(owner.toByteArray())}
        cache.writeJson(JSONObject().put("owner",owner).put("iv",Base64.encodeToString(c.iv,Base64.NO_WRAP))
            .put("data",Base64.encodeToString(c.doFinal(data.toString().toByteArray()),Base64.NO_WRAP)))
    }
    fun clear(owner:String){if(cache.readJson()?.optString("owner")==owner) cache.delete()}
    fun setStatus(owner:String,message:String,device:String=""){
        status.writeJson(JSONObject().put("owner",owner).put("message",message).put("device",device))
    }
    fun message(owner:String):String=status.readJson()?.takeIf{it.optString("owner")==owner}?.let{
        val suffix=it.optString("device").takeIf{d->d.isNotBlank()}?.let{d->" · ID: $d"}.orEmpty()
        it.optString("message")+suffix
    }.orEmpty()
}
private class Reply(val code:Int,val json:JSONObject?)
private fun encode(s:String)=URLEncoder.encode(s,"UTF-8")
private fun http(method:String,url:String,token:String,body:ByteArray?=null,file:File?=null,hash:String?=null):Reply{
    require(URL(url).protocol=="https")
    val c=URL(url).openConnection() as HttpURLConnection
    try{
        c.instanceFollowRedirects=false;c.requestMethod=method;c.connectTimeout=10000;c.readTimeout=30000
        c.setRequestProperty("Authorization","Bearer $token")
        hash?.let{c.setRequestProperty("X-Content-SHA256",it)}
        if(body!=null||file!=null){
            c.doOutput=true;c.setRequestProperty("Content-Type",if(file!=null)"application/pdf" else "application/json")
            c.setFixedLengthStreamingMode(file?.length()?:body!!.size.toLong())
            c.outputStream.use{out->if(file!=null)file.inputStream().use{it.copyTo(out)}else out.write(body!!)}
        }
        val code=c.responseCode
        val parsed=if(code in 200..299||code==403) runCatching{
            val data=c.inputStreamOrError().use{input->
                val out=java.io.ByteArrayOutputStream();val b=ByteArray(4096)
                while(true){val n=input.read(b);if(n<0)break;require(out.size()+n<=65536);out.write(b,0,n)}
                out.toString("UTF-8")
            };JSONObject(data)
        }.getOrNull() else null
        return Reply(code,parsed)
    }finally{c.disconnect()}
}
private fun HttpURLConnection.inputStreamOrError()=if(responseCode>=400)errorStream?:error("No response") else inputStream

internal class DocumentUploadWorker(context:Context,params:WorkerParameters):CoroutineWorker(context,params) {
    override suspend fun doWork():Result=runMutex.withLock {
        try{runUploads()}catch(e:CancellationException){throw e}catch(e:Exception){Result.retry()}
    }
    private suspend fun runUploads():Result=withContext(Dispatchers.IO){
        val store=Store(applicationContext,background=true)
        val owner=ownerFor(store)
        if(owner.isBlank())return@withContext Result.success()
        val q=DocumentQueue(applicationContext);val cache=ConfigCache(applicationContext)
        val backend=runCatching{httpsOrigin(store.syncUrl)}.getOrElse{return@withContext Result.failure()}
        val token=store.syncToken
        fun isolate(){
            q.entries().filter{it.second.optString("owner")==owner&&it.second.optString("status")=="pending"}.forEach{(m,j)->
                j.put("status","quarantine").put("lastError","test_isolation")
                    .put("testCutoff",store.formalCutoff)
                m.writeJson(j)
            }
            cache.setStatus(owner,"Testdaten isoliert · 测试期间队列已隔离")
        }
        var config:UploadConfig?=null
        if(store.activationPending)return@withContext Result.success()
        if(store.inSession){isolate();return@withContext Result.success()}
        if(!store.permissionCanView||!store.permissionCanFill||"wareneingang" !in store.permissionVisibleForms){
            cache.clear(owner);return@withContext Result.success()
        }
        val resp=runCatching{http("GET","$backend/api/homedrop/config",token)}.getOrNull()
        when(resp?.code){
            200->{
                val data=resp.json
                if(data?.optBoolean("configured")==true){
                    config=runCatching{UploadConfig.from(data)}.getOrNull()
                    if(config==null)return@withContext Result.retry()
                    runCatching{cache.save(owner,data)}
                    cache.setStatus(owner,"HomeDrop bereit · 已授权",data.optString("deviceId"))
                }else{cache.clear(owner);cache.setStatus(owner,"HomeDrop nicht konfiguriert · 未配置",data?.optString("deviceId").orEmpty());return@withContext Result.success()}
            }
            401,403->{
                if(resp.json?.optString("reason")=="test_isolation"){isolate();return@withContext Result.success()}
                cache.clear(owner);cache.setStatus(owner,if(resp.json?.optString("reason")=="rotation_required")"Token muss rotiert werden · 等待管理员轮换凭证" else "HomeDrop-Freigabe erforderlich · 等待授权",resp.json?.optString("deviceId").orEmpty());return@withContext Result.success()
            }
            404->{cache.clear(owner);cache.setStatus(owner,"Backend ohne HomeDrop · 后台未升级");return@withContext Result.success()}
            else->{cache.setStatus(owner,"Backend nicht erreichbar · 后台暂时不可用，单据已保留");return@withContext Result.retry()}
        }
        val cfg=config?:return@withContext Result.retry()
        val logDir=File(applicationContext.filesDir,"documents-v1/logs").apply{mkdirs()}
        fun event(job:JSONObject,result:String,reason:String){
            val id=if(result=="uploaded")job.getString("id") else UUID.randomUUID().toString()
            AtomicFile(File(logDir,"$id.json")).writeJson(JSONObject().put("owner",owner).put("id",id).put("name",job.getString("name"))
                .put("time",if(result=="uploaded")job.getLong("uploadedAt") else System.currentTimeMillis()).put("result",result).put("reason",reason))
        }
        var retry=false
        val target=inputData.getString("documentId").orEmpty()
        for((meta,j) in q.entries().filter{it.second.optString("owner")==owner && matchesDocument(target,it.second.optString("id"))}){
            if(isStopped||ownerFor(store)!=owner||store.inSession)return@withContext Result.retry()
            if(j.optString("status")=="uploaded"){
                // Only after verified upload and local copy; a missing/replaced
                // user document is not deleted or silently replaced.
                if(!j.optBoolean("logSent"))event(j,"uploaded","")
                q.spool(j.getString("id")).delete()
                q.prune(meta,j,cfg.keepDays,System.currentTimeMillis());continue
            }
            // Only resume after a fresh server authorization, never from cached credentials.
            if(j.optString("status")=="quarantine" && j.optString("lastError")=="test_isolation" &&
                j.optBoolean("eligible") && j.optLong("created") in 1L until j.optLong("testCutoff") &&
                j.optString("destination")==cfg.destination && store.hasRelease(owner)){
                j.put("status","pending").remove("lastError")
                meta.writeJson(j)
            }
            if(j.optString("status")!="pending"||!j.optBoolean("eligible"))continue
            if(store.needsDocumentReview(owner,j.optLong("created"),j.optString("destination"),cfg.destination) &&
                j.optString("reviewedAfterTest")!=store.releaseId){
                val changed=j.optString("destination").isNotBlank() && j.optString("destination")!=cfg.destination
                j.put("status","quarantine").put("lastError",if(changed)"destination_changed" else "test_isolation")
                meta.writeJson(j)
                continue
            }
            if(j.optLong("size")>64L*1024*1024){
                if(j.optString("lastError")!="invalid"){event(j,"failed","invalid");j.put("lastError","invalid");meta.writeJson(j)}
                continue
            }
            if(j.optString("destination").isBlank()){j.put("destination",cfg.destination);meta.writeJson(j)}
            if(j.optString("destination")!=cfg.destination){j.put("status","quarantine").put("lastError","destination_changed");meta.writeJson(j);cache.setStatus(owner,"HomeDrop-Ziel geändert · 队列目标变更，已保留待确认");continue}
            val file=q.spool(j.getString("id"))
            if(!file.isFile||runCatching{shaFile(file)}.getOrNull()!=j.getString("sha256")){
                if(j.optString("lastError")!="local_file"){event(j,"failed","local_file");j.put("lastError","local_file");meta.writeJson(j)}
                retry=true;continue
            }
            val path="${cfg.base}/api/v1/apps/${cfg.app}/files/${j.getString("id")}"
            val query="?name="+encode(j.getString("name"))+"&category="+encode(j.getString("category"))
            // A lost response is checked by the same immutable ID before replay.
            val got=runCatching{http("GET",path,cfg.token)}.getOrNull()
            val res=if(got?.code==404)runCatching{http("PUT",path+query,cfg.token,file=file,hash=j.getString("sha256"))}.getOrNull() else got
            val r=res?.json
            val accepted=(res?.code==200||res?.code==201) && r?.optBoolean("uploaded")==true &&
                r.optString("fileId")==j.getString("id") && r.optString("name")==j.getString("name") &&
                r.optString("category")==j.getString("category") && r.optLong("size")==j.getLong("size") &&
                r.optString("sha256")==j.getString("sha256") && r.optString("uploadId").isNotBlank()
            if(accepted){
                // Record server receipt before touching the local spool. The
                // user copy stays independent and has its own retention.
                j.put("status","uploaded").put("uploadedAt",System.currentTimeMillis()).put("receipt",r)
                meta.writeJson(j);event(j,"uploaded","")
                file.delete()
            }else{
                val reason=when(res?.code){null->"network";401,403->"auth";409->"conflict";507->"storage";400,413,422->"invalid";200,201->"receipt";else->"unavailable"}
                if(j.optString("lastError")!=reason){event(j,"failed",reason);j.put("lastError",reason);meta.writeJson(j)}
                if(reason=="auth"){cache.clear(owner);retry=true;break}
                retry=true
            }
        }
        // Upload status metadata only; duplicate log IDs are ignored by backend.
        val batch=logDir.listFiles().orEmpty().filter{it.extension=="json"}.mapNotNull{f->AtomicFile(f).readJson()?.takeIf{it.optString("owner")==owner}?.let{f to it}}.take(40)
        if(batch.isNotEmpty()){
            val arr=JSONArray();batch.forEach{(_,entry)->arr.put(JSONObject(entry.toString()).apply{remove("owner")})}
            val result=runCatching{http("POST","$backend/api/homedrop/logs",token,JSONObject().put("logs",arr).toString().toByteArray())}.getOrNull()
            if(result?.code==200&&result.json?.optBoolean("ok")==true)batch.forEach{(f,entry)->
                if(entry.optString("result")=="uploaded"){
                    q.entries().firstOrNull{it.second.optString("id")==entry.optString("id") && it.second.optString("owner")==owner}?.let{(meta,job)->
                        job.put("logSent",true);meta.writeJson(job)
                    }
                }
                AtomicFile(f).delete()
            } else retry=true
            if(batch.size==40)retry=true
        }
        if(retry)Result.retry() else Result.success()
    }
    companion object {
        private val runMutex=Mutex()
        suspend fun recover(context:Context,id:String,expectedDestination:String?=null):Boolean=runMutex.withLock {
            withContext(Dispatchers.IO){
                val store=Store(context,background=true);val owner=ownerFor(store)
                if(owner.isBlank()||store.activationPending||store.inSession)return@withContext false
                val response=runCatching{http("GET","${httpsOrigin(store.syncUrl)}/api/homedrop/config",store.syncToken)}.getOrNull()
                val cfg=response?.json?.takeIf{response?.code==200&&it.optBoolean("configured")}?.let{runCatching{UploadConfig.from(it)}.getOrNull()}?:return@withContext false
                if(ownerFor(store)!=owner||store.activationPending||store.inSession)return@withContext false
                if(expectedDestination!=null && expectedDestination!=cfg.destination)return@withContext false
                DocumentQueue(context).requeue(id,owner,cfg.destination,expectedDestination!=null,store.releaseId)
            }
        }
        fun schedule(context:Context,urgent:Boolean=false,documentId:String?=null){
            val work=OneTimeWorkRequestBuilder<DocumentUploadWorker>()
                .setInputData(androidx.work.workDataOf("documentId" to documentId.orEmpty()))
                .setConstraints(Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build())
                .setBackoffCriteria(BackoffPolicy.EXPONENTIAL,1,TimeUnit.MINUTES).addTag("nf-documents").build()
            val manager=WorkManager.getInstance(context)
            if(documentId!=null) manager.enqueueUniqueWork(documentWorkName(documentId),ExistingWorkPolicy.KEEP,work)
            else if(urgent)manager.enqueueUniqueWork("nf-documents-urgent",ExistingWorkPolicy.KEEP,work) else manager.enqueueUniqueWork("nf-documents-upload",ExistingWorkPolicy.KEEP,work)
            val periodic=PeriodicWorkRequestBuilder<DocumentUploadWorker>(30,TimeUnit.MINUTES)
                .setConstraints(Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build())
                .setInitialDelay(30,TimeUnit.MINUTES).addTag("nf-documents").build()
            manager.enqueueUniquePeriodicWork("nf-documents-maintenance",ExistingPeriodicWorkPolicy.UPDATE,periodic)
        }
    }
}

internal fun documentWorkName(id:String)="nf-document-$id"
internal fun matchesDocument(target:String,id:String)=target.isEmpty() || target==id
