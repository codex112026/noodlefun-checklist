package com.lotus.homedrop

import android.app.job.JobInfo
import android.app.job.JobParameters
import android.app.job.JobScheduler
import android.app.job.JobService
import android.content.ComponentName
import android.content.Context

/**
 * How the phone waits for files. realtime - a foreground service keeps one quiet long-poll open:
 * files arrive within seconds. Android requires a notification for this; it is the lowest priority
 * kind (no status-bar icon). saver - nothing runs in between. The system wakes HomeDrop about every
 * 15 minutes to look. No notification at all. off - only while the app is open.
 */
object ReceiveMode {
    const val REALTIME = "realtime"
    const val SAVER = "saver"
    const val OFF = "off"

    fun current(context: Context): String {
        val prefs = securePrefs(context)
        val saved = prefs.getString(Keys.RECEIVE_MODE, null)
        if (saved == OFF) return OFF
        if (saved == REALTIME || saved == SAVER) return SAVER
        // Older versions had a single on/off switch.
        return if (prefs.getBoolean(Keys.BACKGROUND_RECEIVE, false)) SAVER else OFF
    }

    // Instant reception is a bounded session. Only its fallback survives process death.
    @Synchronized
    fun apply(context: Context, mode: String) {
        ReceiveService.startFailed = false
        securePrefs(context)
            .edit()
            .putString(Keys.RECEIVE_MODE, if (mode == REALTIME) SAVER else mode)
            .putBoolean(Keys.BACKGROUND_RECEIVE, false)
            .apply()
        when (mode) {
            REALTIME -> {
                PollJobService.schedule(context)
                ReceiveService.start(context)
            }
            SAVER -> {
                ReceiveService.stop(context)
                PollJobService.schedule(context)
            }
            else -> {
                ReceiveService.stop(context)
                PollJobService.cancel(context)
            }
        }
    }

    /** Called after boot or app start: make reality match the saved mode. */
    @Synchronized
    fun restore(context: Context) {
        val prefs = securePrefs(context)
        if (prefs.getString(Keys.DEVICE_TOKEN, "").isNullOrBlank()) return
        if (current(context) == SAVER) PollJobService.schedule(context)
    }
}

/** Periodic wake-up for the saver mode. */
class PollJobService : JobService() {
    @Volatile private var worker: Thread? = null

    override fun onStartJob(params: JobParameters): Boolean {
        worker = Thread {
            try {
                if (currentMode() && ReceiveService.remaining()==0L) {
                    HeartbeatClient.sendIfDue(applicationContext)
                    if(Spaces.value(applicationContext,Space.NORMAL).isNotBlank() && !Spaces.normalReady(applicationContext,true)) {
                        ReceiveLog.lastError="普通文件目录不可写或授权已失效"
                    } else ReceiveEngine.pollOnce(applicationContext, 0)
                }
            } catch (_: Exception) {
                ReceiveLog.lastError = "后台接收暂不可用"
            } finally {
                if (worker == Thread.currentThread()) jobFinished(params, false)
            }
        }
        worker?.start()
        return true
    }

    private fun currentMode() = ReceiveMode.current(applicationContext) != ReceiveMode.OFF

    override fun onStopJob(params: JobParameters): Boolean {
        val t = worker
        worker = null
        t?.interrupt()
        return true
    }

    companion object {
        private const val JOB_ID = 4201
        internal const val PERIOD_MS = 15L * 60 * 1000

        fun scheduled(context: Context): Boolean =
            runCatching {
                    context.getSystemService(JobScheduler::class.java)?.getPendingJob(JOB_ID) !=
                        null
                }
                .getOrDefault(false)

        fun schedule(context: Context) {
            // Never let a scheduling problem crash the app: worst case the saver mode just does not
            // poll.
            try {
                val scheduler = context.getSystemService(JobScheduler::class.java) ?: return
                val already = scheduler.allPendingJobs.any { it.id == JOB_ID }
                if (already) return
                val job =
                    JobInfo.Builder(JOB_ID, ComponentName(context, PollJobService::class.java))
                        .setPeriodic(PERIOD_MS)
                        .setRequiredNetworkType(JobInfo.NETWORK_TYPE_ANY)
                        .setPersisted(true)
                        .build()
                scheduler.schedule(job)
            } catch (e: Exception) {
                android.util.Log.w(
                    "PollJobService",
                    "Could not schedule the saver-mode poll job",
                    e,
                )
            }
        }

        fun cancel(context: Context) {
            // The job also checks the saved OFF state if cancellation races the scheduler.
            runCatching { context.getSystemService(JobScheduler::class.java)?.cancel(JOB_ID) }
        }
    }
}
