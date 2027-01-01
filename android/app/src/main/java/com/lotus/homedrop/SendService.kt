package com.lotus.homedrop

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.os.IBinder
import android.os.Build
import kotlinx.coroutines.*
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap

/** User-initiated sends outlive an Activity. The durable UploadQueue remains the
 * source of truth; an interrupted service never creates a replacement task. */
class SendService : Service() {
    private val jobs = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var running = 0
    private var lastStart = 0
    override fun onBind(intent:Intent?):IBinder? = null
    class Batch(private val service: SendService) {
        var successful = false
        var pickup: String? = null
        var failure = "请打开传输记录检查"
        private var last = -1000L
        fun progress(item: UploadItem, phase: String = "") {
            val now = android.os.SystemClock.elapsedRealtime()
            if (phase.isEmpty() && now-last < 500 && item.sent != item.size) return
            last = now
            val pct = if (item.size > 0) (100.0*item.sent/item.size).toInt().coerceIn(0,100) else 0
            val target = if (item.target == "web") "网页取件" else item.recipient
            val detail = phase.ifEmpty { if (item.sent == item.size) "等待服务器确认" else "上传中" }
            val text = "${item.name} → $target\n$detail $pct% · ${item.sent} / ${item.size} B"
            runCatching { service.manager.notify(ID, service.notice("正在发送",text,true)
                .setProgress(100,pct,item.size==0L).build()) }
        }
    }

    private val manager get() = checkNotNull(getSystemService(NotificationManager::class.java))
    private fun notice(title:String,text:String,ongoing:Boolean):Notification.Builder {
        val open=PendingIntent.getActivity(this,0,Intent(this,MainActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        return Notification.Builder(this,if(ongoing) CHANNEL else RESULT)
            .setSmallIcon(android.R.drawable.stat_sys_upload)
            .setContentTitle("HomeDrop · $title").setContentText(text)
            .setVisibility(Notification.VISIBILITY_SECRET).setOnlyAlertOnce(true)
            .setStyle(Notification.BigTextStyle().bigText(text)).setOngoing(ongoing)
            .setAutoCancel(!ongoing).setContentIntent(open)
    }
    override fun onStartCommand(intent:Intent?,flags:Int,startId:Int):Int {
        lastStart=startId
        manager.createNotificationChannel(NotificationChannel(CHANNEL,"发送进度",NotificationManager.IMPORTANCE_LOW).apply { setSound(null,null) })
        manager.createNotificationChannel(NotificationChannel(RESULT,"发送结果",NotificationManager.IMPORTANCE_DEFAULT))
        if (running == 0) startForeground(ID,notice("正在发送","正在准备文件",true).build())
        val task=intent?.getStringExtra("task")?.let{requests.remove(it)}
        if(task==null){if(running==0)stopSelfResult(lastStart);return START_NOT_STICKY}
        running++
        jobs.launch {
            var result="发送中断，已准备的文件保留在传输记录"
            val batch=Batch(this@SendService)
            try { result=task(batch) } catch(e:CancellationException){throw e} catch(_:Exception){result="发送失败，请打开传输记录检查"} finally {
                runCatching {
                    val b=notice(if(batch.successful) "发送完成" else "发送失败",result,false)
                    batch.pickup?.let { id ->
                        val intent=Intent(this@SendService,CopyPickupActivity::class.java)
                            .setAction(UUID.randomUUID().toString()).putExtra("transfer",id)
                        val copy=PendingIntent.getActivity(this@SendService,0,intent,PendingIntent.FLAG_IMMUTABLE)
                        b.setContentIntent(copy).addAction(android.R.drawable.ic_menu_save,"复制取件信息",copy)
                    }
                    manager.notify(UUID.randomUUID().toString(),RESULT_ID,b.build())
                }
                running--
                if(running==0) {stopForeground(STOP_FOREGROUND_REMOVE);stopSelfResult(lastStart)}
            }
        }
        return START_NOT_STICKY
    }
    override fun onDestroy(){jobs.cancel();super.onDestroy()}
    override fun onTimeout(startId:Int,fgsType:Int){jobs.cancel();stopSelf()}
    companion object {
        private const val CHANNEL="homedrop_sending_progress_v2"
        private const val RESULT="homedrop_sending"
        fun visible(c:Context):Boolean {
            val nm=checkNotNull(c.getSystemService(NotificationManager::class.java))
            return nm.areNotificationsEnabled() && nm.getNotificationChannel(RESULT)?.importance != NotificationManager.IMPORTANCE_NONE
        }
        fun delivered(c:Context,id:String) {
            runCatching {
                val nm=checkNotNull(c.getSystemService(NotificationManager::class.java))
                nm.createNotificationChannel(NotificationChannel(CHANNEL,"发送进度",NotificationManager.IMPORTANCE_LOW).apply { setSound(null,null) })
                nm.notify(id,1004,Notification.Builder(c,CHANNEL).setSmallIcon(android.R.drawable.stat_sys_upload_done)
                    .setContentTitle("HomeDrop · 已送达").setContentText("接收设备已接收文件。")
                    .setVisibility(Notification.VISIBILITY_SECRET).setAutoCancel(true).build())
            }
        }
        private const val ID=1002
        private const val RESULT_ID=1003
        private val requests=ConcurrentHashMap<String,suspend Batch.()->String>()
        fun submit(context:Context,task:suspend Batch.()->String):Boolean {
            val id=UUID.randomUUID().toString()
            requests[id]=task
            return try {
                context.startForegroundService(Intent(context,SendService::class.java).putExtra("task",id))
                true
            } catch(_:Exception){requests.remove(id);false}
        }
    }
}

// An explicit, private foreground action. The notification never carries a pickup secret.
class CopyPickupActivity : android.app.Activity() {
    private val jobs=CoroutineScope(SupervisorJob()+Dispatchers.Main.immediate)
    private var started=false
    override fun onWindowFocusChanged(focus:Boolean) {
        super.onWindowFocusChanged(focus)
        if (!focus || started) return
        started=true
        jobs.launch {
            val ok=runCatching {
                val p=securePrefs(this@CopyPickupActivity)
                val base=p.getString(Keys.SERVER_URL,DEFAULT_SERVER).orEmpty().trimEnd('/')
                val auth=p.getString(Keys.DEVICE_TOKEN,"").orEmpty()
                require(auth.isNotBlank() && base.startsWith("https://") && ServerResolver.isAllowed(base))
                val id=checkNotNull(intent.getStringExtra("transfer"))
                val info=checkNotNull(withContext(Dispatchers.IO){Uploader.fetchSentStatuses(base,auth)?.get(id)})
                val code=info.pickupCode.orEmpty()
                val token=info.pickupToken.orEmpty()
                require(info.status=="pending" && code.matches(Regex("[0-9]{4}")) && token.matches(Regex("[a-fA-F0-9]{24}")))
                check(hasWindowFocus() && p.getString(Keys.DEVICE_TOKEN,"")==auth &&
                    p.getString(Keys.SERVER_URL,DEFAULT_SERVER).orEmpty().trimEnd('/')==base)
                val clip=android.content.ClipData.newPlainText("HomeDrop","HomeDrop 取件：打开 $base 输入取件码 $code\n或直接打开 $base/q/$token")
                clip.description.extras=android.os.PersistableBundle().apply { putBoolean("android.content.extra.IS_SENSITIVE",true) }
                checkNotNull(getSystemService(android.content.ClipboardManager::class.java)).setPrimaryClip(clip)
            }.isSuccess
            android.widget.Toast.makeText(applicationContext,if(ok)"取件信息已复制" else "无法复制，请在传输记录核对取件信息",android.widget.Toast.LENGTH_LONG).show()
            finish()
        }
    }
    override fun onDestroy(){jobs.cancel();super.onDestroy()}
}
