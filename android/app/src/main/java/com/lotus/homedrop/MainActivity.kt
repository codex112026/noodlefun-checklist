package com.lotus.homedrop

import android.content.Intent
import android.net.Uri
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.runtime.mutableStateListOf

class IncomingShare(val uris: List<Uri>, val direct: Boolean)

class ShareActivity:MainActivity()
open class MainActivity : ComponentActivity() {
    override fun onStart(){super.onStart();HeartbeatClient.activity(this,true)}
    override fun onStop(){HeartbeatClient.activity(this,false);super.onStop()}
    // Files received through the system share sheet, waiting to be uploaded.
    private val sharedUris = mutableStateListOf<IncomingShare>()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        try {
            securePrefs(this).getString(Keys.DEVICE_TOKEN, "")
        } catch (_: Exception) {
            setContent { androidx.compose.material3.Text("无法读取安全存储，原身份已保留。请先解锁设备并重试，或联系管理员恢复。") }
            return
        }
        ShareShortcut.publish(this)
        if (savedInstanceState == null && this is ShareActivity) collectShared(intent)
        if(this is ShareActivity && sharedUris.isEmpty()){finish();return}
        setContent { HomeDropApp(sharedUris,if(this is ShareActivity)({finish()}) else null) }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        if(this is ShareActivity)collectShared(intent)
    }

    @Suppress("DEPRECATION")
    private fun collectShared(intent: Intent?) {
        if (android.os.Build.VERSION.SDK_INT >= 29)
            ShareShortcut.reportUsed(this, intent?.getStringExtra(Intent.EXTRA_SHORTCUT_ID))
        if (intent == null || intent.flags and Intent.FLAG_ACTIVITY_LAUNCHED_FROM_HISTORY != 0)
            return
        val share = runCatching { readShare(intent) }.getOrNull()
        if (share != null) sharedUris.add(share)
        else if (
            intent.action == Intent.ACTION_SEND || intent.action == Intent.ACTION_SEND_MULTIPLE
        )
            android.widget.Toast.makeText(
                    this,
                    "无法读取完整分享，请重新选择文件",
                    android.widget.Toast.LENGTH_LONG,
                )
                .show()
    }

    @Suppress("DEPRECATION")
    private fun readShare(intent: Intent): IncomingShare? {
        val clip = intent.clipData
        val granted = (0 until (clip?.itemCount ?: 0)).mapNotNull { clip?.getItemAt(it)?.uri }
        val streams =
            when (intent.action) {
                Intent.ACTION_SEND ->
                    listOfNotNull(intent.getParcelableExtra<Uri>(Intent.EXTRA_STREAM))
                Intent.ACTION_SEND_MULTIPLE ->
                    intent.getParcelableArrayListExtra<Uri>(Intent.EXTRA_STREAM).orEmpty()
                else -> return null
            }
        val files = streams.ifEmpty { granted }.distinct()
        if (files.isEmpty() || files.any { it.scheme != "content" || it.authority.isNullOrBlank() })
            return null
        // Do not turn another app's bare EXTRA_STREAM into automatic access to HomeDrop's own
        // grants.
        val persisted = contentResolver.persistedUriPermissions.map { it.uri }
        val read = Intent.FLAG_GRANT_READ_URI_PERMISSION
        val direct =
            intent.flags and read != 0 &&
                granted.toSet() == files.toSet() &&
                files.all { uri ->
                    !android.provider.DocumentsContract.isTreeUri(uri) &&
                        uri !in persisted &&
                        checkUriPermission(
                            uri,
                            android.os.Process.myPid(),
                            android.os.Process.myUid(),
                            read,
                        ) == android.content.pm.PackageManager.PERMISSION_GRANTED
                }
        return IncomingShare(files, direct)
    }
}
