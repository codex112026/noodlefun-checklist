# Alpha 0.2.4 — Android → Windows 文件传输（第一版）

## 功能
- Android：系统分享菜单（单个/多个文件）→ HomeDrop → 自动流式上传到 `POST /api/v1/files`。
  未配对时先排队，配对成功后自动上传。显示发送进度与错误原因。
- Windows：Rust 后台线程每 5 秒轮询 `GET /api/v1/transfers`，窗口隐藏在托盘时也继续运行。
  下载到固定接收目录的临时文件 → 校验大小与 SHA-256 → 以"不覆盖"方式命名
  （`a.txt`、`a (1).txt`、`a (2).txt`…）→ `POST /transfers/{id}/complete`。
  Windows 非法字符与保留名（CON、NUL…）会被替换。
- 保存成功但确认请求失败时，不会重复下载，只重试确认。
- 窗口内新增"接收记录"。

## 已验证（本地，真实 Go Server 0.3.1）
- 300 MB 文件接收，SHA-256 一致；0 字节文件；中文与带引号文件名。
- 同名文件不覆盖；接收后服务器收件箱清空；重复轮询不会重复下载。
- Server 重启后旧 Token 仍有效。
- 按 Android 代码相同的 multipart 字节结构（固定长度与分块）上传，Server 正常解析。
- 错误场景：Token 无效、Server 不可达、未选接收目录，提示正确。
- `receiver.rs` 单元测试通过；Windows 前端 `tsc` / `vite build` 通过。

## 未验证（必须实机）
- Android Kotlin、Windows Tauri 集成代码尚未经过实际编译（没有 Kotlin / Tauri 构建环境）。
- 微信、相册、文件管理器分享到 HomeDrop 的实际行为。
- Windows 托盘隐藏时的后台接收。

## 已知限制
- 上传绑定在 Activity 内：切到别的 App 太久或被系统杀掉，大文件上传会中断（没有前台服务/断点续传）。
- 经 Cloudflare Tunnel 单次请求有大小上限（免费版约 100 MB），超限时服务器会返回 413。
- Windows → Android 方向、分块与断点续传、LAN 优先尚未实现。
