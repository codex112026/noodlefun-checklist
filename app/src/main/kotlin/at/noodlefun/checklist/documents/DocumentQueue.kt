package at.noodlefun.checklist.documents

import android.content.ContentValues
import android.content.Context
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import android.util.AtomicFile
import androidx.core.content.FileProvider
import at.noodlefun.checklist.data.Store
import org.json.JSONObject
import java.io.File
import java.net.URI
import java.security.MessageDigest
import java.time.LocalDate
import java.util.UUID

internal fun shaBytes(b: ByteArray): String = MessageDigest.getInstance("SHA-256").digest(b).joinToString("") { "%02x".format(it) }
internal fun shaFile(f: File): String = f.inputStream().use { input ->
    val md=MessageDigest.getInstance("SHA-256");val buf=ByteArray(65536)
    while(true){val n=input.read(buf);if(n<0)break;md.update(buf,0,n)}
    md.digest().joinToString(""){"%02x".format(it)}
}
internal fun ownerFor(store: Store): String = if(store.syncConfigured) shaBytes((store.syncUrl+"\n"+store.syncToken).toByteArray()) else ""
internal fun AtomicFile.writeJson(o: JSONObject) {
    val out=startWrite()
    try {out.write(o.toString().toByteArray());finishWrite(out)}
    catch(e:Exception){failWrite(out);throw e}
}
internal fun AtomicFile.readJson(): JSONObject? = runCatching {JSONObject(String(readFully()))}.getOrNull()
internal fun httpsOrigin(base: String): String {
    val u=URI(base)
    require(u.scheme=="https" && u.host!=null && u.userInfo==null && u.rawQuery==null && u.rawFragment==null && (u.path.isNullOrEmpty()||u.path=="/"))
    return base.trimEnd('/')
}
internal class UploadConfig(val base: String, val app: String, val token: String, val naming:Naming, val keepDays:Int) {
    val destination get() = "$base|$app"
    companion object {
        fun from(o:JSONObject): UploadConfig {
            val n=o.getJSONObject("naming")
            val cfg=UploadConfig(httpsOrigin(o.getString("baseUrl")),o.getString("applicationId"),o.getString("token"),
                Naming(n.getString("date"),n.getString("separator"),n.getString("order")),o.getInt("keepDays"))
            require(Regex("^[a-z][a-z0-9_-]{0,47}$").matches(cfg.app) && validHomeDropToken(cfg.token) && cfg.keepDays in 0..3650)
            cfg.naming.filename(LocalDate.of(2026,1,1),DocumentInfo("test","LS","1"))
            return cfg
        }
    }
}

/** App-private scan drafts and durable immutable uploads. The user copy is
 * separate from the upload spool, never forwarded through the Checklist backend. */
internal class DocumentQueue(private val context: Context) {
    private val dir=File(context.filesDir,"documents-v1").apply{mkdirs()}
    private val jobs=File(dir,"jobs").apply{mkdirs()}
    private val scans=File(dir,"scans").apply{mkdirs()}

    fun pendingDraft(owner:String):File? = File(scans,(owner.ifEmpty{"local"})+".pdf").takeIf{it.isFile&&it.length()>0}
    fun saveDraft(owner:String,uri:Uri):File {
        val dst=File(scans,(owner.ifEmpty{"local"})+".pdf")
        val temp=File.createTempFile("scan-",".tmp",scans)
        try {
            context.contentResolver.openInputStream(uri)?.use { src -> temp.outputStream().use { out -> src.copyTo(out);out.fd.sync() } } ?: error("PDF unavailable")
            require(temp.length()>0 && temp.inputStream().use{it.readNBytesCompat(5).contentEquals("%PDF-".toByteArray())})
            val descriptor=android.os.ParcelFileDescriptor.open(temp,android.os.ParcelFileDescriptor.MODE_READ_ONLY)
            try {
                android.graphics.pdf.PdfRenderer(descriptor).use{renderer->require(renderer.pageCount>0)}
            }finally{runCatching{descriptor.close()}}
            val atomic=AtomicFile(dst)
            val out=atomic.startWrite()
            try {temp.inputStream().use{it.copyTo(out)};atomic.finishWrite(out)} catch(e:Exception){atomic.failWrite(out);throw e}
            return dst
        } finally {temp.delete()}
    }
    fun entries():List<Pair<AtomicFile,JSONObject>> = jobs.listFiles().orEmpty().filter{it.extension=="json"}
        .mapNotNull{f->val a=AtomicFile(f);a.readJson()?.let{a to it}}
    fun spool(id:String)=File(jobs,"$id.pdf")
    private fun names():Set<String> = entries().map{it.second.optString("name")}.toSet()
    private fun chooseName(original:String,test:Boolean):String {
        val existing=names()
        var name=original;var n=2
        while(name in existing || publicExists(name,test)){name=original.removeSuffix(".pdf")+"_"+n+++".pdf"}
        return name
    }
    private fun publicExists(name:String,test:Boolean):Boolean {
        if(Build.VERSION.SDK_INT < 29)return File(legacyDirectory(test),name).exists()
        return context.contentResolver.query(MediaStore.Downloads.EXTERNAL_CONTENT_URI,arrayOf(MediaStore.MediaColumns._ID),
            "${MediaStore.MediaColumns.DISPLAY_NAME}=? AND ${MediaStore.MediaColumns.RELATIVE_PATH}=?",arrayOf(name,relative(test)),null)?.use{it.moveToFirst()}?:false
    }
    private fun legacyDirectory(test:Boolean)=File(context.getExternalFilesDir(Environment.DIRECTORY_DOCUMENTS)?:File(context.filesDir,"documents"),if(test)"Noodlefun-Test" else "Noodlefun").apply{
        mkdirs(); File(this,".nomedia").createNewFile()
    }
    /** Publish only after copy + read-back digest verification. A MediaStore pending
     * row is never exposed until the bytes are complete. */
    private fun publish(src:File,name:String,hash:String,test:Boolean,reserved:(Uri,String)->Unit):Uri {
        if(Build.VERSION.SDK_INT < 29){
            val target=File(legacyDirectory(test), name)
            require(target.createNewFile())
            val uri=FileProvider.getUriForFile(context,context.packageName+".fileprovider",target)
            try {reserved(uri,name);src.inputStream().use{input->target.outputStream().use{input.copyTo(it);it.fd.sync()}};require(shaFile(target)==hash)}
            catch(e:Exception){target.delete();throw e}
            return uri
        }
        val resolver=context.contentResolver
        val values=ContentValues().apply{put(MediaStore.MediaColumns.DISPLAY_NAME,name);put(MediaStore.MediaColumns.MIME_TYPE,"application/pdf");put(MediaStore.MediaColumns.RELATIVE_PATH,relative(test));put(MediaStore.MediaColumns.IS_PENDING,1)}
        val uri=resolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI,values)?:error("Storage unavailable")
        try{
            val actual=resolver.query(uri,arrayOf(MediaStore.MediaColumns.DISPLAY_NAME),null,null,null)?.use{if(it.moveToFirst())it.getString(0) else null}
                ?:error("Filename unavailable")
            require(actual.endsWith(".pdf",true)&&actual.toByteArray().size<=220&&!Regex("[\\\\/:*?\"<>|%\\p{Cntrl}\\p{Cf}]").containsMatchIn(actual))
            reserved(uri,actual)
            val fd=resolver.openFileDescriptor(uri,"w")?:error("Storage unavailable")
            android.os.ParcelFileDescriptor.AutoCloseOutputStream(fd).use {out->src.inputStream().use{it.copyTo(out)};out.fd.sync()}
            require(hashUri(uri)==hash)
            require(resolver.update(uri,ContentValues().apply{put(MediaStore.MediaColumns.IS_PENDING,0)},null,null)==1)
            return uri
        }catch(e:Exception){runCatching{resolver.delete(uri,null,null)};throw e}
    }
    private fun hashUri(uri:Uri):String? = runCatching {
        val md=MessageDigest.getInstance("SHA-256")
        context.contentResolver.openInputStream(uri)!!.use {input->val buf=ByteArray(65536);while(true){val n=input.read(buf);if(n<0)break;md.update(buf,0,n)}}
        md.digest().joinToString(""){"%02x".format(it)}
    }.getOrNull()

    fun finalize(owner:String,info:DocumentInfo,config:UploadConfig?,eligible:Boolean):JSONObject = synchronized(lock) {
        val test=owner.startsWith("test-")
        val draft=pendingDraft(owner)?:error("Scan unavailable")
        val hash=shaFile(draft)
        val day=java.time.Instant.ofEpochMilli(draft.lastModified()).atZone(java.time.ZoneId.systemDefault()).toLocalDate()
        val category=info.type.lowercase()
        val initialName=(if(test)"TEST_" else "")+(config?.naming?:Naming()).filename(day,info)
        val previous=entries().firstOrNull{(_,j)->j.optString("owner")==owner && j.optString("status")=="publishing" &&
            j.optString("sha256")==hash && j.optString("initialName")==initialName && j.optString("category")==category}
        val (meta,job)=previous?:run{
            val id=UUID.randomUUID().toString()
            val f=spool(id)
            val m=AtomicFile(File(jobs,"$id.json"))
            // The upload spool is complete before its queue entry is committed.
            try{
                require(f.createNewFile())
                draft.inputStream().use{input->f.outputStream().use{input.copyTo(it);it.fd.sync()}}
                require(shaFile(f)==hash)
                val j=JSONObject().put("id",id).put("name",chooseName(initialName,test)).put("initialName",initialName).put("sha256",hash)
                    .put("size",f.length()).put("owner",owner).put("category",category)
                    .put("destination",config?.destination.orEmpty()).put("status","publishing")
                    .put("eligible",mayUploadScan(owner,eligible)).put("created",System.currentTimeMillis())
                m.writeJson(j)
                m to j
            }catch(e:Exception){if(m.readJson()==null)f.delete();throw e}
        }
        if(!mayUploadScan(owner,eligible)) job.put("eligible",false)
        val f=spool(job.getString("id"))
        require(f.isFile && shaFile(f)==hash)
        var uri=job.optString("uri").takeIf{it.isNotBlank()}?.let(Uri::parse)
        if(uri!=null && hashUri(uri)==hash){
            if(Build.VERSION.SDK_INT>=29 && uri.authority=="media"){
                // May be recovery from a crash after bytes were written.
                require(context.contentResolver.update(uri,ContentValues().apply{put(MediaStore.MediaColumns.IS_PENDING,0)},null,null)==1)
            }
        }else{
            // A reservation with incomplete bytes is app-owned. Only pending
            // MediaStore rows may be removed; a published/modified PDF is kept.
            if(uri!=null && Build.VERSION.SDK_INT>=29 && uri.authority=="media"){
                val isPending=runCatching{context.contentResolver.query(uri,arrayOf(MediaStore.MediaColumns.IS_PENDING),null,null,null)?.use{it.moveToFirst()&&it.getInt(0)==1}}.getOrNull()==true
                if(isPending)context.contentResolver.delete(uri,null,null)
            }
            if(publicExists(job.getString("name"),test))job.put("name",chooseName(initialName,test))
            uri=publish(f,job.getString("name"),hash,test){newUri,actual->job.put("uri",newUri.toString()).put("name",actual);meta.writeJson(job)}
        }
        job.put("uri",uri.toString()).put("status",if(job.getBoolean("eligible"))"pending" else "local")
        meta.writeJson(job)
        // Draft cleared only after local original and durable queue are both saved.
        AtomicFile(draft).delete()
        if(!job.getBoolean("eligible"))f.delete()
        job
    }
    fun discardDraft(owner:String){pendingDraft(owner)?.let{AtomicFile(it).delete()}}
    fun prune(meta:AtomicFile,job:JSONObject,keepDays:Int,now:Long){
        if(job.optBoolean("localRemoved") || job.optString("status")!="uploaded" || keepDays<=0 || now-job.optLong("uploadedAt") < keepDays*86400000L)return
        val uri=Uri.parse(job.optString("uri"))
        // Only the app-created, still matching original. If the file was moved,
        // replaced or the provider does not allow deletion, leave it alone.
        if(hashUri(uri)!=job.optString("sha256"))return
        if(runCatching{context.contentResolver.delete(uri,null,null)>0}.getOrDefault(false)){
            job.put("localRemoved",true);meta.writeJson(job)
        }
    }
    // Only explicit user recovery, with original immutable ID and verified spool.
    fun held(owner:String):List<JSONObject> = entries().map{it.second}.filter{
        it.optBoolean("eligible") && !it.optString("owner").startsWith("test-") &&
          (it.optString("status")=="quarantine" || (it.optString("status")=="pending" && it.optString("owner")!=owner))
    }
    fun requeue(id:String,owner:String,destination:String,confirmDestinationChange:Boolean=false,releaseId:String=""):Boolean = synchronized(lock){
        require(owner.isNotBlank()&&!owner.startsWith("test-"))
        val pair=entries().firstOrNull{it.second.optString("id")==id}?:return@synchronized false
        val (meta,j)=pair
        if(!mayRecoverDocument(j.optBoolean("eligible"),j.optString("status"),j.optString("owner"),owner,j.optString("destination"),destination) && !(confirmDestinationChange && j.optBoolean("eligible") && j.optString("owner")==owner && j.optString("status")=="quarantine" && j.optString("lastError")=="destination_changed" && destination.isNotBlank()))return@synchronized false
        val f=spool(id)
        if(!f.isFile||shaFile(f)!=j.optString("sha256"))return@synchronized false
        j.put("owner",owner).put("destination",destination).put("status","pending")
            .put("reviewedAfterTest",releaseId).remove("lastError")
        meta.writeJson(j)
        true
    }
    companion object {
        private val lock=Any()
        private fun relative(test:Boolean)=if(test)"Download/Noodlefun Checklist/Test Documents/" else "Download/Noodlefun Checklist/Documents/"
    }
}
private fun java.io.InputStream.readNBytesCompat(n:Int):ByteArray {
    val b=ByteArray(n);var p=0;while(p<n){val k=read(b,p,n-p);if(k<0)break;p+=k};return b.copyOf(p)
}
