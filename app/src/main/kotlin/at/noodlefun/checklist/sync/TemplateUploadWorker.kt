package at.noodlefun.checklist.sync

import android.content.Context
import androidx.work.*
import at.noodlefun.checklist.data.Store

class TemplateUploadWorker(context:Context,params:WorkerParameters):CoroutineWorker(context,params) {
    override suspend fun doWork():Result {
        val store=Store(applicationContext,background=true)
        val sync=SyncManager(applicationContext,store)
        return if(sync.syncTemplates(onlyPending=true))Result.success() else Result.retry()
    }

    companion object {
        fun schedule(context:Context) {
            val job=OneTimeWorkRequestBuilder<TemplateUploadWorker>()
                .setConstraints(Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build())
                .build()
            WorkManager.getInstance(context).enqueueUniqueWork("nf-scan-votes",ExistingWorkPolicy.APPEND_OR_REPLACE,job)
        }
    }
}
