# HomeDrop

> Android R5 0.5.0-alpha.9 / 1041 · Windows 0.5.0-alpha.5 · Server 0.6.0-alpha.6。请从 [Android 操作说明](android/README.md) 和 [构建核验](BUILD-VERIFICATION.md) 开始。下文早期版本记录仅供追溯。

HomeDrop 是面向 Android 与 Windows 的私有文件传递系统，Server 使用 Go。当前源码包含 Android 客户端、Windows 客户端、Go Server、GitHub Actions 和部署配置。

## 当前源码基线

| 组件 | 当前源码版本 | 技术栈 |
|---|---:|---|
| Android | 0.5.0-alpha.5 | Kotlin、Jetpack Compose |
| Windows | 0.5.0-alpha.1 | Tauri 2、React、TypeScript、Rust |
| Server | 0.6.0-alpha.6 | Go、JSON state + filesystem payload storage |

三端在同一开发分支维护，保留了原有本地编译修复。见 [Windows 使用说明](windows/README.md)、[三端核查](docs/r5/THREE-ENDS.md) 和 [实机清单](docs/r5/DEVICE-ACCEPTANCE.md)。交付压缩包另外附带 local-products 测试程序，请勿作为正式更新包导入。

## 项目结构

- `android/`：Android 客户端。
- `windows/`：Windows Tauri 客户端。
- `server/`：Go 服务端及自动化测试。
- `deploy/`：Docker Compose 测试部署配置。
- `docs/`：当前架构、API、验收、更新和发布文档。
- `docs/archive/`：历史 Alpha 开发记录、旧 API 快照和旧部署记录，仅供追溯。
- `.github/workflows/`：Android、Windows、Server 构建和 Release 工作流。

## 已实现能力概览

- 设备配对、设备身份编号和 Server 设备注册表。
- Android 与 Windows 客户端查看已注册设备、设备平台、设备 ID、在线/离线状态和最后在线时间。
- Server 管理后台设备管理页展示设备总数、在线设备数及逐设备状态。
- Android / Windows 设备在线心跳；Server 持久化最近活动时间，在线窗口为 55 秒。
- Android 与 Windows 客户端文件发送、后台接收和传输状态查看。
- 分块续传上传、SHA-256 完整性校验和 Range 下载。
- 网页取件码与二维码取件；可选为设备传输同时生成网页取件入口。
- 发送记录、待接收文件过期清理、记录保留和存储容量限制。
- 私有 GitHub Release 经 Server 缓存后分发客户端更新；客户端不直接持有 GitHub Token。

多设备状态展示复用受保护的 `GET /api/v1/devices` 与现有心跳/在线状态机制；在线判断窗口为 55 秒。保留旧配对兼容接口和现有定向链接。

功能细节和边界以当前 Server 路由、客户端源码及测试为准，见 [架构](docs/ARCHITECTURE.md)、[API 契约](docs/API-CONTRACT.md) 和 [验收清单](docs/ACCEPTANCE.md)。

## 固定应用身份

Android `applicationId`：`com.lotus.homedrop`。除非制定并批准迁移方案，不得随意更改。

## 构建与测试入口

以下是工具链说明。执行前需要明确授权。正式打包仅通过 BUILD-VERIFICATION.md 指定入口，原生开发命令不能用于发布。

- Server：`cd server && go test ./...`。
- Server 静态检查：`cd server && go vet ./...`。
- Android：在 `android/` 使用 JDK 17、Android SDK 35 和 Gradle；执行 `gradle assembleDebug`。仓库不包含 Gradle Wrapper，CI 会安装 Gradle。
- Windows：在 `windows/` 使用 Node.js 22、Rust stable 和 WebView2；执行 `npm ci` 和 `npm run build`，正式打包遵循 BUILD-VERIFICATION.md。

Android Release 必须使用固定的正式 keystore；Windows updater 必须使用匹配的签名私钥。签名材料只通过受保护的构建环境提供。

## 安全与部署注意

- 不得提交 keystore、密码、GitHub Token、Tauri updater 私钥、生产 `.env` 或设备 Token。
- Server 的 GitHub PAT 只用于读取私有 Release；客户端只能访问需要设备 Bearer Token 的 HomeDrop Server 更新 API。
- `deploy/compose.yaml` 是随源码提供的 Alpha 测试部署配置，不代表生产环境配置。部署到 iStoreOS 前，必须核对 Compose、镜像标签、端口、数据卷和环境变量；不要直接覆盖正在运行的生产配置。
- 服务端默认监听 `:8788`，默认数据目录为 `/app/data`。生产部署应为数据目录配置持久化存储，并通过 HTTPS / 可信 LAN 保护传输。

## 文档入口

从 [docs/README.md](docs/README.md) 开始。当前项目状态见 [PROJECT-STATUS.md](PROJECT-STATUS.md)，版本变更见 [CHANGELOG.md](CHANGELOG.md)。历史文档仅用于追溯，不应作为当前 API 或验收依据。

内外网真实状态及内网 HTTPS 入口配置：[deploy/LAN-HTTPS.md](deploy/LAN-HTTPS.md)。示例不自动部署。
