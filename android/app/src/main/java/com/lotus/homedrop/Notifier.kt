package com.lotus.homedrop

import android.Manifest
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.drawable.Icon
import android.os.Build

object Notifier {
    const val SERVICE_ID = 1001
    private const val CHANNEL_SERVICE = "homedrop_service"
    private const val CHANNEL_RECEIVED = "homedrop_received"

    fun ensureChannels(context: Context) {
        val nm = context.getSystemService(NotificationManager::class.java)
        // IMPORTANCE_MIN: no status-bar icon, no sound; only a quiet entry in the notification shade.
        val service = NotificationChannel(CHANNEL_SERVICE, "后台接收", NotificationManager.IMPORTANCE_MIN)
        service.description = "保持 HomeDrop 在后台等待另一台设备发来的文件"
        service.setShowBadge(false)
        nm.createNotificationChannel(service)
        val received = NotificationChannel(CHANNEL_RECEIVED, "收到文件", NotificationManager.IMPORTANCE_DEFAULT)
        received.description = "文件接收完成时提醒"
        nm.createNotificationChannel(received)
    }

    private fun openAppIntent(context: Context): PendingIntent {
        val intent = Intent(context, MainActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
        return PendingIntent.getActivity(context, 0, intent, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
    }

    fun serviceNotification(context: Context): Notification {
        ensureChannels(context)
        return Notification.Builder(context, CHANNEL_SERVICE)
            .setSmallIcon(android.R.drawable.stat_notify_sync)
            .setContentTitle("HomeDrop 正在后台等待文件")
            .setContentText("在 HomeDrop 里可以关闭后台接收")
            .setOngoing(true)
            .setContentIntent(openAppIntent(context))
            .build()
    }

    private fun openFolderIntent(context: Context, id: Int, tree: String, fileDocId: String?): PendingIntent {
        val intent = Intent(context, OpenFolderActivity::class.java)
            .setAction("com.lotus.homedrop.OPEN.$id.${fileDocId != null}") // unique, so the two PendingIntents never merge
            .putExtra(FolderOpener.EXTRA_TREE, tree)
        if (fileDocId != null) intent.putExtra(FolderOpener.EXTRA_FILE_DOC_ID, fileDocId)
        val request = if (fileDocId != null) id + 1 else id
        return PendingIntent.getActivity(context, request, intent, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
    }

    /** Tapping the notification opens the receive folder; the "打开文件" button opens the file itself. */
    fun received(context: Context, name: String, folderHint: String, tree: String, fileDocId: String?) {
        if (Build.VERSION.SDK_INT >= 33 &&
            context.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) return
        try {
            ensureChannels(context)
            val id = (System.nanoTime() and 0x3fffffff).toInt() and 0x7ffffffe
            val builder = Notification.Builder(context, CHANNEL_RECEIVED)
                .setSmallIcon(android.R.drawable.stat_sys_download_done)
                .setContentTitle("已收到文件")
                .setContentText("$name · 点击打开文件夹（$folderHint）")
                .setStyle(Notification.BigTextStyle().bigText("$name\n已保存到 $folderHint\n点击通知打开文件夹"))
                .setAutoCancel(true)
            if (tree.isNotBlank()) {
                builder.setContentIntent(openFolderIntent(context, id, tree, null))
                if (fileDocId != null) {
                    val open = Notification.Action.Builder(
                        Icon.createWithResource(context, android.R.drawable.ic_menu_view),
                        "打开文件",
                        openFolderIntent(context, id, tree, fileDocId)
                    ).build()
                    builder.addAction(open)
                }
            } else {
                builder.setContentIntent(openAppIntent(context))
            }
            val nm = context.getSystemService(NotificationManager::class.java)
            nm.notify(id, builder.build())
        } catch (e: Exception) {
            // A missing notification must never break a successful transfer.
        }
    }
}
