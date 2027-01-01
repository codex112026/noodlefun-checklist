package com.lotus.homedrop

import android.content.Context
import android.content.Intent
import android.content.pm.ShortcutInfo
import android.content.pm.ShortcutManager
import android.graphics.drawable.Icon
import android.os.Build

/**
 * Publishes a "Direct Share" target so HomeDrop shows up in the top row of the system share sheet
 * (the row with recent chats), not only in the long app list. Needs Android 10+ (API 29). The
 * system still decides the exact order: targets that are used more often move further left.
 */
object ShareShortcut {
    const val SHORTCUT_ID = "homedrop_send_to_device"
    const val CATEGORY = "com.lotus.homedrop.category.SEND_TO_DEVICE"

    fun publish(context: Context) {
        if (Build.VERSION.SDK_INT < 29) return
        try {
            val manager = context.getSystemService(ShortcutManager::class.java) ?: return
            val builder =
                ShortcutInfo.Builder(context, SHORTCUT_ID)
                    .setShortLabel("HomeDrop")
                    .setLongLabel("用 HomeDrop 发送到配对设备")
                    .setIcon(Icon.createWithResource(context, context.applicationInfo.icon))
                    .setCategories(setOf(CATEGORY))
                    .setIntent(
                        Intent(context, MainActivity::class.java).setAction(Intent.ACTION_MAIN)
                    )
                    .setRank(0)
            if (Build.VERSION.SDK_INT >= 30) builder.setLongLived(true)
            manager.setDynamicShortcuts(listOf(builder.build()))
        } catch (e: Exception) {
            // Sharing from the normal app list keeps working if the shortcut cannot be published.
        }
    }

    /** Tell the system this target was used, so it ranks higher next time. */
    fun reportUsed(context: Context, shortcutId: String?) {
        if (shortcutId != SHORTCUT_ID) return
        try {
            context.getSystemService(ShortcutManager::class.java)?.reportShortcutUsed(SHORTCUT_ID)
        } catch (e: Exception) {
            // Ranking is a nicety, never an error.
        }
    }
}
