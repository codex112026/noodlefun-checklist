package com.lotus.homedrop

import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder

/** Foreground service that keeps polling the inbox while the app is closed. */
class ReceiveService : Service() {
    @Volatile private var running = false
    private var worker: Thread? = null

    private val timer = android.os.Handler(android.os.Looper.getMainLooper())
    private val finish = Runnable { stopSelf() }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        try {
            val notification = Notifier.serviceNotification(this)
            if (Build.VERSION.SDK_INT >= 34) {
                startForeground(
                    Notifier.SERVICE_ID,
                    notification,
                    ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC,
                )
            } else {
                startForeground(Notifier.SERVICE_ID, notification)
            }
        } catch (_: Exception) {
            startFailed = true
            stopSelf()
            return START_NOT_STICKY
        }
        if (ReceiveMode.current(this) == ReceiveMode.OFF) {
            stopSelf()
            return START_NOT_STICKY
        }
        if (worker == null) {
            startFailed = false
            val deadline = android.os.SystemClock.elapsedRealtime() + WINDOW_MS
            until = deadline
            timer.postDelayed(finish, WINDOW_MS)
            running = true
            val t = Thread {
                var failures = 0

                while (running && android.os.SystemClock.elapsedRealtime() < deadline) {
                    try {
                        HeartbeatClient.sendIfDue(applicationContext)
                    } catch (_: Exception) {
                        /* retry next cycle */
                    }
                    var ok = false
                    try {
                        // Hold one request open for up to 20 s: the server answers the moment a
                        // file arrives.
                        ok = ReceiveEngine.pollOnce(applicationContext, 20)
                    } catch (e: Exception) {
                        // pollOnce records its own errors; keep the loop alive.
                    }
                    failures = if (ok) 0 else failures + 1
                    // Keep a minimum delay even when the server returns immediately.
                    // Failure (offline, not configured...): back off so an idle phone stays idle.
                    val pauseMs =
                        if (ok) 3000L else minOf(5_000L * (1L shl minOf(failures - 1, 4)), 60_000L)
                    if (pauseMs > 0) {
                        try {
                            Thread.sleep(pauseMs)
                        } catch (e: InterruptedException) {
                            break
                        }
                    }
                }
                if (running) stopSelf()
            }
            t.isDaemon = true
            t.start()
            worker = t
        }
        return START_NOT_STICKY
    }

    override fun onTimeout(startId: Int, fgsType: Int) {
        running = false
        worker?.interrupt()
        stopSelf()
    }

    override fun onDestroy() {
        running = false
        worker?.interrupt()
        timer.removeCallbacks(finish)
        until = 0L
        worker = null
        HeartbeatClient.transition(applicationContext)
        super.onDestroy()
    }

    companion object {
        const val WINDOW_MS = 30 * 60 * 1000L
        @Volatile private var until = 0L
        @Volatile var startFailed = false

        fun remaining(): Long =
            (until - android.os.SystemClock.elapsedRealtime()).coerceIn(0L, WINDOW_MS)

        fun start(context: Context) {
            try {
                context.startForegroundService(Intent(context, ReceiveService::class.java))
            } catch (e: Exception) {
                startFailed = true
            }
        }

        fun stop(context: Context) {
            until = 0L
            context.stopService(Intent(context, ReceiveService::class.java))
        }
    }
}
