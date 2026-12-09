package at.noodlefun.checklist.update

import java.io.File

/** Inhalt von version.json auf dem Update-Server. */
data class UpdateInfo(
    val versionCode: Int,
    val versionName: String,
    val minSupportedVersionCode: Int,
    val apkUrl: String,
    val sha256: String,
    val notesDe: String,
    val notesZh: String,
)

enum class Phase {
    /** Noch nicht geprueft. */
    Idle,
    Checking,
    UpToDate,
    Available,
    Downloading,
    ReadyToInstall,
    Error,
    /** UPDATE_BASE_URL ist leer. */
    NotConfigured,
}

data class UpdateUiState(
    val phase: Phase = Phase.Idle,
    val info: UpdateInfo? = null,
    /** true = aktuelle Version liegt unter minSupportedVersionCode, Update ist Pflicht. */
    val mandatory: Boolean = false,
    /** Nutzer hat bei einem optionalen Update "Spaeter" gewaehlt. */
    val dismissed: Boolean = false,
    /** 0..1, null = unbekannt. */
    val progress: Float? = null,
    val errorMessage: String? = null,
    val needsInstallPermission: Boolean = false,
    val apkFile: File? = null,
    val lastCheckedMillis: Long = 0L,
)
