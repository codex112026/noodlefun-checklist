package com.lotus.homedrop

/** Only a response from devices/me proves the current identity. Last proof is explanatory. */
internal enum class IdentityProof { UNKNOWN, PENDING, AUTHORIZED }
internal enum class IdentityState(val label: String) {
    CHECKING("正在核实设备身份"),
    UNREGISTERED("尚未注册，请先完成设备注册"),
    PENDING("等待管理员授权"),
    AUTHORIZED("设备已注册并获授权"),
    NOT_APPROVED("设备授权未通过或凭证已失效"),
    REVOKED("设备授权已失效"),
    DENIED("设备凭证无效或未获授权"),
    UNREACHABLE("暂时无法连接服务器"),
    MISMATCH("服务器返回的身份与本机原设备不符");

    companion object {
        fun denied(previous: IdentityProof) = when (previous) {
            IdentityProof.PENDING -> NOT_APPROVED
            IdentityProof.AUTHORIZED -> REVOKED
            IdentityProof.UNKNOWN -> DENIED
        }
    }
}

internal enum class DirectoryState(val label: String) {
    CHECKING("正在检查普通文件接收目录"),
    UNSET("请设置普通文件接收目录"),
    UNAVAILABLE("请重新设置接收目录"),
    READY("普通文件接收目录有效");
    companion object {
        fun of(checked: Boolean, path: String, usable: Boolean) = when {
            !checked -> CHECKING
            path.isBlank() -> UNSET
            usable -> READY
            else -> UNAVAILABLE
        }
    }
}

internal fun initializationReady(identity: IdentityState, directory: DirectoryState) =
    identity == IdentityState.AUTHORIZED && directory == DirectoryState.READY

// Presentation only. Never infer authorization from a saved token or previous success.
internal enum class StartupPage { CHECKING, SETUP, CONNECTION, READY }

internal fun startupPage(identity: IdentityState, directory: DirectoryState, businessReady: Boolean) =
    when {
        identity == IdentityState.CHECKING -> StartupPage.CHECKING
        identity == IdentityState.UNREACHABLE -> StartupPage.CONNECTION
        identity != IdentityState.AUTHORIZED -> StartupPage.SETUP
        directory == DirectoryState.CHECKING -> StartupPage.CHECKING
        directory != DirectoryState.READY -> StartupPage.SETUP
        !businessReady -> StartupPage.CONNECTION
        else -> StartupPage.READY
    }
