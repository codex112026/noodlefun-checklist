package com.lotus.homedrop

import android.content.Context
import android.content.SharedPreferences
import androidx.security.crypto.EncryptedSharedPreferences
import androidx.security.crypto.MasterKey

const val DEFAULT_SERVER = "https://drop.lotus-vienna.com"

object Keys {
    const val SERVER_URL = "serverUrl"
    const val DEVICE_NAME = "deviceName"
    const val DEVICE_TOKEN = "deviceToken"
    const val RECEIVE_TREE_URI = "receiveTreeUri"
    const val BACKGROUND_RECEIVE = "backgroundReceive"
    const val WEB_MODE = "webMode"
    const val LAN_URL = "lanUrl"
    const val LAN_ADVERTISED = "lanAdvertisedHttps"
    const val SERVER_INSTANCE = "serverInstance"
    const val RECEIVE_MODE = "receiveMode" // realtime | saver | off
    const val AUTO_UPDATE = "autoUpdate"
    const val LAST_UPDATE_CHECK = "lastUpdateCheck"
}

private const val PREFS_NAME = "homedrop_secure"

private fun createSecurePrefs(context: Context): SharedPreferences =
    EncryptedSharedPreferences.create(
        context,
        PREFS_NAME,
        MasterKey.Builder(context).setKeyScheme(MasterKey.KeyScheme.AES256_GCM).build(),
        EncryptedSharedPreferences.PrefKeyEncryptionScheme.AES256_SIV,
        EncryptedSharedPreferences.PrefValueEncryptionScheme.AES256_GCM,
    )

@Volatile private var opened: SharedPreferences? = null

@Synchronized
fun securePrefs(context: Context): SharedPreferences =
    opened ?: createSecurePrefs(context.applicationContext).also { opened = it }

fun owner(p: SharedPreferences): String {
    val id = p.getString("stableId", "").orEmpty()
    check(id.isNotBlank())
    return fingerprint(
        p.getString(Keys.SERVER_URL, DEFAULT_SERVER).orEmpty().trimEnd('/') + "|" + id
    )
}
