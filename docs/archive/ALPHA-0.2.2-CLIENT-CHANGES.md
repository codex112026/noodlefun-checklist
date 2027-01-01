# HomeDrop Alpha 0.2.2 客户端修改记录

## Android
- Device Token 使用 AndroidX EncryptedSharedPreferences 保存，主密钥由 Android Keystore 管理。
- Server URL、设备名称和 Token 在启动时读取。
- 启动时请求 GET /api/v1/devices/me 恢复身份。
- 网络错误时保留 Token；仅在 HTTP 401/403 时清除 Token。
- Launcher 图标增加 mdpi/hdpi/xhdpi/xxhdpi/xxxhdpi 资源及 Android 8.0+ Adaptive Icon。
- 包名保持 com.lotus.homedrop，versionCode=4，versionName=0.2.2-alpha。

## Windows
- Device Token 通过 Rust keyring 写入 Windows Credential Manager。
- Server URL、设备名称、接收目录、自启动开关通过 Tauri Store 保存。
- 启动时读取凭证并请求 GET /api/v1/devices/me。
- 窗口关闭按钮隐藏到系统托盘；托盘左键点击显示窗口；右键菜单支持打开和退出。
- 自启动使用当前 Windows 用户 HKCU Run 注册表项，启动参数 --minimized。
- 替换 Tauri icon.ico / icon.png 为确认的蓝底白色 D 图标。
- 保留原 Windows 接收目录设置逻辑和 Server URL。

## 重要说明
- Server 不变，继续使用 0.3.1-alpha。
- Android 与 Windows 需要重新由 GitHub Actions 构建。
- 本次修改包尚未经过 Android Gradle / Windows Tauri 实际编译及真机验收。
- 设备凭证持久化不等于文件传输功能已完成。
