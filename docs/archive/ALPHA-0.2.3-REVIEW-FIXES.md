# Alpha 0.2.3 审查修复记录（基于 0.2.2 源码）

只做了静态审查和有限编译检查：Windows 前端 `tsc` 与 `vite build` 已通过；
Android Gradle、Windows Rust/Tauri 未在本地编译，需由 GitHub Actions 构建并实机验收。

## Android
- 删除重复资源：`values/colors.xml` 与 `values/ic_launcher_background.xml` 同时定义
  `ic_launcher_background`，会导致 Gradle "Duplicate resources" 构建失败。
- 自适应图标重做：前景为透明底白色 D（108dp 规格 108/162/216/324/432px），
  背景为 `drawable/ic_launcher_background.xml` 渐变；旧版图标为圆角方形，round 为圆形。
- 删除 1254px 的 `mipmap-nodpi` / `drawable-nodpi` 大图。
- Manifest：`allowBackup=false` + `dataExtractionRules`，避免备份恢复后 Keystore 密钥与数据不匹配。
- `EncryptedSharedPreferences` 解密失败时重置而不是每次启动崩溃；Token 写入改为 `commit()`。

## Windows
- 托盘 `show_menu_on_left_click(false)`：左键只恢复窗口，右键才弹菜单。
- `Cargo.toml` 版本对齐为 0.2.2。

## 仍未验证（必须实机）
Keystore / Credential Manager 重启恢复、托盘、自启动、APK 图标、文件传输。

## 已配对时不覆盖（两端）
- 本机已有设备凭证时，"创建配对码"与"使用配对码加入"禁用，避免新 Token 覆盖旧 Token。
- 新增"解除配对"按钮（仅清除本机凭证），重新配对前先点它。
- Server 未改动。注意：创建配对码后若无人在 5 分钟内加入，本机仍持有该未配对 Token，需先"解除配对"再重新创建。
