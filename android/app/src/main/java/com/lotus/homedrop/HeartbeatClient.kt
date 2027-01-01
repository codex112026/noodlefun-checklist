package com.lotus.homedrop

import android.content.Context
import java.net.HttpURLConnection
import java.net.URL
import java.util.concurrent.atomic.AtomicLong

/**
 * Sends an authenticated presence heartbeat. Shared throttle prevents duplicate UI/service
 * requests.
 */
object HeartbeatClient {
    private const val INTERVAL_MS = 30_000L
    private val lastSuccess = AtomicLong(0L)
    @Volatile private var lastToken = ""

    private val foreground=java.util.concurrent.atomic.AtomicInteger(0)
    private val events=java.util.concurrent.Executors.newSingleThreadExecutor()
    @Volatile private var lastMode=""
    fun activity(c:Context,visible:Boolean) {
        if(visible) foreground.incrementAndGet() else foreground.updateAndGet{(it-1).coerceAtLeast(0)}
        transition(c)
    }
    fun transition(c:Context){
        val app=c.applicationContext
        events.execute{runCatching{sendIfDue(app)}}
    }
    internal fun mode(active:Boolean,immediate:Boolean,scheduled:Boolean)=when{
        active||immediate->"online"
        scheduled->"standby"
        else->"offline"
    }
    @Synchronized
    fun sendIfDue(context: Context) {
        val mode=mode(foreground.get()>0,ReceiveService.remaining()>0,
            ReceiveMode.current(context)==ReceiveMode.SAVER && PollJobService.scheduled(context))
        val now = android.os.SystemClock.elapsedRealtime()
        val prefs = securePrefs(context)
        val token = prefs.getString(Keys.DEVICE_TOKEN, "")?.trim().orEmpty()
        if (token.isEmpty()) return
        if (lastToken != token) {
            synchronized(this) {
                if (lastToken != token) {
                    lastToken = token
                    lastSuccess.set(0L)
                }
            }
        }

        if (lastMode==mode && lastSuccess.get() != 0L && now - lastSuccess.get() < INTERVAL_MS) return

        val resolved =
            try {
                ServerResolver.resolve(context)
            } catch (_: Exception) {
                return
            }
        if (!resolved.baseUrl.startsWith("https://")) return
        var connection: HttpURLConnection? = null
        try {
            connection =
                URL(resolved.baseUrl.trimEnd('/') + "/api/v1/devices/heartbeat").openConnection()
                    as HttpURLConnection
            connection.instanceFollowRedirects = false
            connection.requestMethod = "POST"
            connection.connectTimeout = 8_000
            connection.readTimeout = 8_000
            connection.setRequestProperty("Accept", "application/json")
            connection.setRequestProperty("Authorization", "Bearer $token")
            connection.setRequestProperty("Content-Type", "application/json")
            connection.doOutput = true
            connection.outputStream.use {
                it.write(org.json.JSONObject().put("platform","android").put("presence",mode).toString().toByteArray(Charsets.UTF_8))
            }
            if (connection.responseCode in 200..299){
                lastMode=mode
                lastSuccess.set(android.os.SystemClock.elapsedRealtime())
            }
        } catch (_: Exception) {
            ServerResolver.invalidate()
            // Keep the previous success timestamp; the next loop retries after network recovery.
        } finally {
            connection?.disconnect()
        }
    }
}
