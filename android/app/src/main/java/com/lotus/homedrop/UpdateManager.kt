package com.lotus.homedrop

import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageInstaller
import android.os.Build
import java.io.File
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest
import org.json.JSONObject

class UpdateInfo(
    val versionName: String,
    val versionCode: Long,
    val size: Long,
    val sha256: String,
    val notes: String,
)

/** Message from the installer, read by the screen. */
object UpdateState {
    @Volatile var message: String? = null
}

/**
 * Self-update. The server mirrors the newest release from the (private) repository; the app asks
 * the server, downloads the APK, checks its SHA-256 and hands it to Android's installer. Android
 * only accepts the update if it is signed with the same key as the installed app, so a wrong or
 * tampered file cannot replace HomeDrop. Android always asks the user to confirm the install (one
 * tap).
 */
object UpdateManager {
    @Suppress("DEPRECATION")
    fun currentVersionCode(context: Context): Long {
        val info = context.packageManager.getPackageInfo(context.packageName, 0)
        return if (Build.VERSION.SDK_INT >= 28) info.longVersionCode else info.versionCode.toLong()
    }

    fun currentVersionName(context: Context): String =
        context.packageManager.getPackageInfo(context.packageName, 0).versionName ?: ""

    private fun open(url: String, token: String, readTimeout: Int): HttpURLConnection {
        require(URL(url).protocol == "https") { "设备凭证必须通过 HTTPS 传输" }
        val c = URL(url).openConnection() as HttpURLConnection
        c.instanceFollowRedirects = false
        c.connectTimeout = 15_000
        c.readTimeout = readTimeout
        c.setRequestProperty("Authorization", "Bearer $token")
        return c
    }

    /**
     * null = already up to date (or the server has nothing). Throws IOException when the server
     * cannot be reached.
     */
    fun check(context: Context, base: String, token: String): UpdateInfo? {
        val c = open("${base.trimEnd('/')}/api/v1/updates/android", token, 20_000)
        try {
            if (c.responseCode !in 200..299) throw IOException("服务器返回 ${c.responseCode}")
            val j = JSONObject(c.inputStream.bufferedReader().use { it.readText() })
            if (!j.optBoolean("available", false)) return null
            val code = j.optLong("versionCode", 0L)
            if (code <= currentVersionCode(context)) return null
            require(
                code <= 2100000000L &&
                    j.getLong("size") in 1..536870912L &&
                    j.getString("sha256").matches(Regex("[a-fA-F0-9]{64}")) &&
                    j.getString("versionName").isNotBlank()
            )
            return UpdateInfo(
                j.optString("versionName"),
                code,
                j.optLong("size", 0L),
                j.optString("sha256"),
                j.optString("notes"),
            )
        } finally {
            c.disconnect()
        }
    }

    fun download(
        context: Context,
        base: String,
        token: String,
        info: UpdateInfo,
        onProgress: (Long) -> Unit,
    ): File {
        val dir = File(context.cacheDir, "update")
        dir.mkdirs()
        val target = File(dir, "homedrop-update.apk")
        if (target.exists()) target.delete()
        val c = open("${base.trimEnd('/')}/api/v1/updates/android/download", token, 60_000)
        try {
            if (c.responseCode !in 200..299) throw IOException("服务器返回 ${c.responseCode}")
            val digest = MessageDigest.getInstance("SHA-256")
            var total = 0L
            var lastEmit = 0L
            c.inputStream.use { input ->
                target.outputStream().use { out ->
                    val buf = ByteArray(64 * 1024)
                    while (true) {
                        val n = input.read(buf)
                        if (n < 0) break
                        require(total + n <= info.size)
                        out.write(buf, 0, n)
                        digest.update(buf, 0, n)
                        total += n
                        val now = System.currentTimeMillis()
                        if (now - lastEmit > 250) {
                            lastEmit = now
                            onProgress(total)
                        }
                    }
                }
            }
            onProgress(total)
            val sha = digest.digest().joinToString("") { "%02x".format(it) }
            if (total != info.size || !sha.equals(info.sha256, ignoreCase = true)) {
                target.delete()
                throw IOException("安装包校验失败，已丢弃")
            }
            return target
        } finally {
            c.disconnect()
        }
    }

    fun canInstall(context: Context): Boolean = context.packageManager.canRequestPackageInstalls()

    /** Streams the APK into a PackageInstaller session; the result arrives at [InstallReceiver]. */
    @Suppress("DEPRECATION")
    fun install(context: Context, apk: File, info: UpdateInfo) {
        val pm = context.packageManager
        val flagsForSigners =
            if (Build.VERSION.SDK_INT >= 28)
                android.content.pm.PackageManager.GET_SIGNING_CERTIFICATES
            else android.content.pm.PackageManager.GET_SIGNATURES
        fun signer(pkg: android.content.pm.PackageInfo): String {
            val signers =
                if (Build.VERSION.SDK_INT >= 28) pkg.signingInfo?.apkContentsSigners
                else pkg.signatures
            return MessageDigest.getInstance("SHA-256")
                .digest(requireNotNull(signers?.singleOrNull()).toByteArray())
                .hex()
        }
        val original = pm.getPackageInfo(context.packageName, flagsForSigners)
        val archive =
            requireNotNull(pm.getPackageArchiveInfo(apk.absolutePath, flagsForSigners)) { "安装包不可读" }
        val code =
            if (Build.VERSION.SDK_INT >= 28) archive.longVersionCode
            else archive.versionCode.toLong()
        verifyUpgrade(
            context.packageName,
            currentVersionCode(context),
            signer(original),
            archive.packageName,
            code,
            archive.versionName.orEmpty(),
            signer(archive),
            info,
        )

        val installer = context.packageManager.packageInstaller
        val params =
            PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL)
        if (Build.VERSION.SDK_INT >= 31) {
            params.setRequireUserAction(PackageInstaller.SessionParams.USER_ACTION_REQUIRED)
        }
        val id = installer.createSession(params)
        val session = installer.openSession(id)
        try {
            apk.inputStream().use { input ->
                session.openWrite("homedrop.apk", 0, apk.length()).use { out ->
                    val md = MessageDigest.getInstance("SHA-256")
                    val n = java.security.DigestInputStream(input, md).copyTo(out)
                    check(n == info.size && md.digest().hex().equals(info.sha256, true)) {
                        "安装包内容变化"
                    }
                    session.fsync(out)
                }
            }
            val intent =
                Intent(context, InstallReceiver::class.java)
                    .setAction("com.lotus.homedrop.INSTALL_RESULT")
            val flags =
                PendingIntent.FLAG_UPDATE_CURRENT or
                    (if (Build.VERSION.SDK_INT >= 31) PendingIntent.FLAG_MUTABLE else 0)
            val pending = PendingIntent.getBroadcast(context, id, intent, flags)
            UpdateState.message = "正在安装…"
            session.commit(pending.intentSender)
        } catch (e: Exception) {
            session.abandon()
            throw e
        } finally {
            session.close()
        }
    }
}

class InstallReceiver : BroadcastReceiver() {
    @Suppress("DEPRECATION")
    override fun onReceive(context: Context, intent: Intent) {
        when (intent.getIntExtra(PackageInstaller.EXTRA_STATUS, PackageInstaller.STATUS_FAILURE)) {
            PackageInstaller.STATUS_PENDING_USER_ACTION -> {
                // Android needs the user to confirm: show its install screen.
                val confirm = intent.getParcelableExtra<Intent>(Intent.EXTRA_INTENT)
                if (confirm != null) {
                    confirm.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                    try {
                        context.startActivity(confirm)
                    } catch (e: Exception) {
                        UpdateState.message = "无法打开安装确认界面：${e.message}"
                    }
                }
            }
            PackageInstaller.STATUS_SUCCESS -> UpdateState.message = "已更新，HomeDrop 会重新打开"
            PackageInstaller.STATUS_FAILURE_CONFLICT,
            PackageInstaller.STATUS_FAILURE_INCOMPATIBLE ->
                UpdateState.message = "安装失败：新版本和已安装的版本签名不同，请保留当前版本并联系管理员"
            else ->
                UpdateState.message =
                    "安装失败：" +
                        (intent.getStringExtra(PackageInstaller.EXTRA_STATUS_MESSAGE) ?: "未知原因")
        }
    }
}

fun verifyUpgrade(
    app: String,
    installed: Long,
    signer: String,
    pkg: String,
    code: Long,
    version: String,
    cert: String,
    info: UpdateInfo,
) {
    require(
        app == "com.lotus.homedrop" &&
            app == pkg &&
            code == info.versionCode &&
            code > installed &&
            version == info.versionName &&
            signer.isNotBlank() &&
            signer == cert
    ) {
        "应用、版本或签名不匹配，已阻止安装"
    }
}
