# CODEX_GUIDE.md

> 本文件是基于仓库 `main` 分支当前目录和源码入口整理的导航。路径均相对于仓库根目录。

## 1. 仓库结构与工程边界

| 路径 | 用途 | 主要技术 |
|---|---|---|
| `app/` | 根 Gradle 工程中的 NoodleFun Checkliste Android 主应用 | Kotlin、Jetpack Compose、Android SDK |
| `backend/` | Checkliste Web 管理与手机同步 Worker | Cloudflare Workers、JavaScript ES modules、D1、R2 |
| `backend/migrations/` | Worker 的 D1 SQL 迁移 | SQL |
| `android/` | 独立的 HomeDrop Android 客户端工程 | Kotlin、Jetpack Compose、WorkManager |
| `windows/` | HomeDrop Windows 桌面客户端 | Tauri 2、React、TypeScript、Rust |
| `server/` | HomeDrop Go 服务端 | Go |
| `tools/` | 构建辅助、校验和开发工具 | Python、Shell |
| `tools/ci/` | 版本台账、构建/签名辅助和隔离测试脚本 | Python、Shell、JSON |
| `.github/workflows/` | GitHub Actions 工作流 | YAML、GitHub Actions |
| `docs/` | 架构、API、验收和历史资料 | Markdown |
| `deploy/` | HomeDrop 测试部署与 LAN HTTPS 说明/模板 | Docker Compose、配置文件 |
| `cloudflare/` | Cloudflare Pages 等静态配置 | 配置文件 |
| `brand/` | 品牌素材 | 图片/设计资源 |

### 重要工程区分

- 根目录 `settings.gradle.kts` 将根 Gradle 工程命名为 `noodlefun-checklist`，并只包含 `:app`。根目录 `app/` 是 Checkliste Android 主应用。
- `android/` 是另一套独立 Gradle 工程，`android/app/` 是 HomeDrop Android 客户端；不要把它与根目录 `app/` 混为一谈。
- `backend/` 是 Checkliste Worker（包含 HomeDrop 集成端点），不是 `server/` 下的 Go Server。
- `windows/` 和 `server/` 属于 HomeDrop 桌面端/服务端体系。
- 根目录 `README.md` 的介绍重点是 HomeDrop，与当前根目录同时存在的 Checkliste Gradle App、Cloudflare Worker 结构并不完全对应。遇到描述冲突时，先以当前源码、Gradle/npm/Go 配置、迁移文件和有效工作流为准，再参考与目标模块直接相关的现行文档。`docs/archive/` 和历史版本记录仅作追溯。

## 2. Checkliste Android App（根目录 `app/`）

### 入口与 UI

- 应用入口：`app/src/main/kotlin/at/noodlefun/checklist/MainActivity.kt`
- Compose 应用组装：`app/src/main/kotlin/at/noodlefun/checklist/ui/App.kt`
- 状态与业务协调：`app/src/main/kotlin/at/noodlefun/checklist/ui/AppViewModel.kt`
- 页面入口：`app/src/main/kotlin/at/noodlefun/checklist/ui/`
  - `HomeScreen.kt`、`ModuleScreens.kt`：首页/模块导航
  - `KuehlScreen.kt`、`ReinigungScreen.kt`、`GetraenkeScreen.kt`、`WareneingangScreen.kt`：表单页面
  - `PestScreens.kt`、`NotlichtScreens.kt`：虫害/应急照明相关页面
  - `SettingsScreens.kt`、`SyncScreen.kt`：设置与同步 UI
  - `DocumentScanSection.kt`：单据扫描入口、ML Kit 扫描与 OCR 交互
  - `PdfActions.kt`、`ExportScreen.kt`、`ArchiveScreen.kt`：PDF 操作、导出与归档界面

### 数据与业务规则

- `app/src/main/kotlin/at/noodlefun/checklist/data/Models.kt`：领域数据模型。
- `data/Forms.kt`、`data/Checklists.kt`、`data/Modules.kt`：表单、清单和模块定义。
- `data/Logic.kt`、`data/Formats.kt`：业务逻辑与格式化。
- `data/Store.kt`：本地持久化入口。当前实现使用 App 私有目录中的 JSON 文件（例如 entries/lists）及 SharedPreferences；不要误认为这里使用 Room/SQLite。
- `sync/SyncManager.kt`：Checkliste 手机端同步协调。
- `update/`：应用更新检查、下载、安装及状态。

### PDF、扫描与单据上传

- 扫描 UI、ML Kit Document Scanner 和文本识别：`ui/DocumentScanSection.kt`。
- 扫描/上传规则：`documents/DocumentRules.kt`。
- 扫描模板和字段建议：`documents/ScanTemplates.kt`。
- 草稿、PDF spool、任务队列和文件完整性处理：`documents/DocumentQueue.kt`。
- 上传 Worker、配置缓存、上传重试与网络请求：`documents/DocumentUpload.kt`。
- PDF 生成：`pdf/PdfBuilder.kt`；报告：`pdf/Reports.kt`；归档：`pdf/Archive.kt`。
- 相关单元测试：`app/src/test/kotlin/at/noodlefun/checklist/documents/DocumentRulesTest.kt`、`app/src/test/kotlin/at/noodlefun/checklist/documents/DocumentWorkTest.kt`。
- 修改扫描或上传时，重点确认原 PDF 保留、OCR 失败回退、队列持久化、身份/目标隔离、SHA-256 校验和重试语义；不要仅凭 UI 状态推断上传已成功。

## 3. Checkliste 后台、Worker 与数据库

### Worker 入口

- Worker 路由与主要同步逻辑：`backend/src/index.js`。
- HomeDrop 集成 API：`backend/src/homedrop.js`。
- 管理后台前端：`backend/public/index.html`、`backend/public/app.js`、`backend/public/style.css`。
- Cloudflare 绑定与部署配置：`backend/wrangler.jsonc`。
- 后端说明及本地测试说明：`backend/README.md`。
- 测试入口：`backend/test/run.mjs`；`backend/package.json` 当前定义的测试脚本为 `npm test`（工作目录 `backend/`），README 也记录了 `node --no-warnings test/run.mjs`。

### D1 迁移

- 迁移目录：`backend/migrations/`。
- 当前目录中可见迁移序列：`0001_init.sql` 至 `0011_signature_version.sql`。
- 迁移会影响远端 D1 数据结构和既有记录。新增/修改迁移前，先追踪 `backend/src/index.js`、`backend/src/homedrop.js` 的实际 SQL 使用及现有迁移约束；不要重写旧迁移或假设可安全回滚。
- 本地 App 的 JSON 持久化（`app/.../data/Store.kt`）与 Worker 的 D1 数据库是不同存储边界。

## 4. HomeDrop API、上传与传输

### Android 客户端（`android/`）

- 工程说明：`android/README.md`；Gradle 配置：`android/app/build.gradle.kts`。
- Compose/状态入口：`android/app/src/main/java/com/lotus/homedrop/MainActivity.kt`、`HomeDropState.kt`、`Screens.kt`。
- 协议和连接：`R5Protocol.kt`、`ServerResolver.kt`、`HeartbeatClient.kt`。
- 发送/上传：`SendBatch.kt`、`SendService.kt`、`Uploader.kt`、`UploadQueue.kt`。
- 接收/后台 Worker：`ReceiveEngine.kt`、`ReceiveMode.kt`、`ReceiveService.kt`、`BootReceiver.kt`。
- 历史、存储和目录：`History.kt`、`Spaces.kt`、`Store.kt`、`FolderOpener.kt`。
- 单元测试目录：`android/app/src/test/java/com/lotus/homedrop/`，包含初始化、Compose/UI、协议/提供者和发送批次相关测试。

### Go Server（`server/`）

- 模块：`server/go.mod`；程序入口：`server/cmd/server/main.go`。
- HTTP 路由/管理：`web.go`、`admin.go`、`console.go`。
- 上传与传输：`uploads.go`、`delivery.go`、`staging.go`、`updates.go`。
- 设备/身份/在线状态：`registry.go`、`identity.go`、`presence.go`、`applications.go`。
- 存储/归档/维护：`storage.go`、`archive.go`、`cleanup.go`、`maintenance.go`、`backup.go`。
- 对应测试与实现同在 `server/cmd/server/`，例如 `main_test.go`、`delivery_test.go`、`registry_test.go`、`identity_test.go`、`presence_window_test.go`、`security_regression_test.go`、`update_verify_test.go`。
- 仓库 README 记录的 Go 测试命令为：在 `server/` 目录执行 `go test ./...`。默认仍不运行，除非当前任务授权。

### Windows 客户端（`windows/`）

- React 入口：`windows/src/main.tsx`、`App.tsx`、`TransferView.tsx`。
- Tauri/Rust 入口：`windows/src-tauri/src/main.rs`；传输、历史和归档逻辑在同目录的 `sender.rs`、`receiver.rs`、`delivery.rs`、`history.rs`、`history_db.rs` 等文件。
- 前端测试目录：`windows/tests/`；`windows/package.json` 当前有 `build` 脚本，但没有声明通用 `test` 脚本。不要凭习惯虚构 `npm test` 命令；先检查测试文件及 `tools/ci/` 中实际脚本。

## 5. PDF / 扫描任务定位速查

| 任务 | 首选入口 | 相关实现/测试 |
|---|---|---|
| Checklist 表单内扫描 UI | `app/src/main/kotlin/at/noodlefun/checklist/ui/DocumentScanSection.kt` | `documents/ScanTemplates.kt`、`DocumentRules.kt` |
| 扫描 PDF 草稿、持久队列 | `documents/DocumentQueue.kt` | `app/src/test/kotlin/at/noodlefun/checklist/documents/DocumentWorkTest.kt` |
| OCR/字段识别 | `ui/DocumentScanSection.kt` | ML Kit 相关实现；识别失败需保留手动录入路径 |
| 生成 Checklist PDF | `pdf/PdfBuilder.kt` | `pdf/Reports.kt`、`pdf/Archive.kt` |
| 单据上传 HomeDrop | `documents/DocumentUpload.kt` | `documents/DocumentQueue.kt`、`backend/src/homedrop.js` |
| HomeDrop 普通文件上传 | `android/.../Uploader.kt` | `UploadQueue.kt`、`server/cmd/server/uploads.go` |

## 6. GitHub Actions 与构建入口

当前 `.github/workflows/` 下可见：

- `backend.yml`：手动 `workflow_dispatch`；部署 Job 还受输入布尔值条件控制，包含 Worker 测试、D1 远端迁移和部署步骤。
- `build.yml`：手动 APK 构建工作流；可选发布 GitHub Release。
- `release.yml`：基于既有 Tag 的手动 Release/Cloudflare Pages 发布工作流。

这些工作流包含构建、签名、远端迁移、发布或部署能力。查看工作流文件不等于获得执行授权；不得通过推送、手动 dispatch 或其他方式触发它们，除非当前任务明确授权。

相关辅助入口：
- `BUILD-VERIFICATION.md`：正式构建核验要求。
- `tools/ci/versions.json`：版本/身份台账；不得擅自分配或修改正式版本身份。
- `tools/ci/client.py`、`tools/ci/android-test.sh`、`tools/ci/server.sh`：构建/隔离测试辅助脚本；执行前必须核对脚本内容和当前任务授权。
- `deploy/`：部署模板与说明，不代表线上配置；不要直接应用到生产环境。

## 7. 指南维护原则

- 只有当重要模块、入口文件、技术栈、数据边界、API/协议边界、迁移体系或构建工作流发生变化时，才更新本指南。
- 普通 Bug 修复、局部 UI 调整、文案变化或不改变模块边界的内部重构，无需更新本指南。
- 更新前重新核实路径、文件名、命令和当前分支；删除过时路径，不要保留猜测性入口。
- 本指南只负责源码导航和模块关系；通用工作规则由根目录 `AGENTS.md` 维护，避免重复维护。
