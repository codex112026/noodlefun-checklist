# 2026-12-31 · R2 独立复审修复候选（未完成实机验收）

Server **0.6.0-alpha.11** / Windows **0.5.0-alpha.9** / Android **0.5.0-alpha.12 (1044)**。与上一轮安全基线相比：普通定向传输不再生成公共取件凭证；在线身份恢复等限速接口验证可信代理提供的单一来源地址；注销接收者后的在途数据受保护，管理端可明确处理；注册待审批名称冲突与失效处理改进；传输重试先查询确切历史 ID，未知结果禁止自动创建新任务。Android 用户主动发送增加前台服务。保留正式签名身份、HTTPS 设备/应用/API 与管理后台要求、旧数据及现有功能。详见外层复审报告和差异文件。

**升级前须确认代理来源配置**：如果 TLS 在可信代理终止，登录、注册、恢复、公开取件等限速路由没有合法的单一来源头时返回 503，不再把所有来访者并入代理 IP 限速。仅专用可信且覆盖来访者头的代理可用：Cloudflare 专用入口使用 `HOMEDROP_CLIENT_IP_HEADER=cf-connecting-ip`；Nginx 专用入口、覆盖 XFF 时使用 `x-forwarded-for`。同时设置严格的 `HOMEDROP_TRUSTED_PROXIES` 来源范围，混合入口须统一覆盖同一头，并隔离直接 origin 访问。未验证本机桥接来源与真实代理链，不要猜测配置；直接 TLS 无需来源头。管理员登录、设备 Token 等敏感内容不走 HTTP。旧定向取件链接无法区分显式或隐式签发的，一律停止对外访问；确需取件由管理员明确重新生成。注销设备的未送达文件保持占用配额，显式管理员处理后方可清理。

# 0.6.0-alpha.10 安全复审补丁 — 2026-12-31

- 默认设备注册审批开启，新设备待审批时不可列设备、链接或上传；已有设备保留。注册尝试限速（每来源 12/15 分钟，全局 120/小时）。明确旧 `HOMEDROP_REQUIRE_DEVICE_APPROVAL=false` 仍为兼容性退出开关，生产必须核对并改为 true。
- 管理路径 `/admin` 及子路径仅 HTTPS；外网和设备/应用 API 必须 HTTPS。私网普通匿名健康检查、浏览器取件保留；HTTP 取件明文风险，敏感文件使用 HTTPS。
- `HOMEDROP_CLIENT_IP_HEADER` 缺省为空，只按直接 peer 限速。仅当专用可信入口覆盖来源头时配置 `x-forwarded-for` 或 `cf-connecting-ip`（单一 IP），绝不自动在两种头之间回退。Docker NAT 可能合并来源，必须通过防火墙/隔离确保客户端不能直接伪造可信代理头。Cloudflare 和 LAN Nginx 共用入口时优先由专用代理统一覆盖 XFF，否则留空。
- 应用/旧 PDF 上传不再持有全局 PDF 锁读请求；临时上传共享配额、磁盘余量和最多 4 个在途暂存限制（应用/旧 PDF 5 分钟，旧 multipart 30 分钟）。上传超时、超额或凭证变化不提交文件，保留原 ACK/幂等逻辑。客户端版本/签名原样保留。
- 更新前停机备份数据和 .env、保留旧镜像；不得覆盖已验证的代理范围；不自动修改用户生产设置。

## 2026-12-31 · R5 18 项需求补齐候选
- Server 0.6.0-alpha.9 / HomeDrop Android 0.5.0-alpha.11 (1043，源码未变) / Windows 0.5.0-alpha.8。副账号 Offline 交付。
- Go Race、真实临时签名测试、Server 两架构、本地 Windows EXE 交叉链接、浏览器与工作流策略检查通过。Windows Explorer 实机拖放、右键 H、离线接收和真实 LAN TLS 等尚未验收。
- 不触发 GitHub Actions、不发布、不部署；见交付报告。

## 2026-12-31 · HTTPS Hotfix 候选

- 采用上一次完整 Applications Offline 交付归档作为经 SHA-256 核验的源码基线，不以旧 main 覆盖。独立本地 Git 快照，不操作 GitHub。
- Server 0.6.0-alpha.8 / Android 0.5.0-alpha.11 (1043) / Windows 0.5.0-alpha.7。仅副账号 Offline 交付；正式签名、实际 Actions、生产部署及实机未验收。
- 本次用户明确选择不在内网 HTTP 传输设备 Token，故不支持 HTTP 设备文件收发。Checklist 凭证格式修复及应用接入界面兼容性见交付报告。原应用及其历史数据保持不变。

## 2026-12-30 · 通用应用接入候选（未发布、待实机）

- Server 0.6.0-alpha.7、Android 0.5.0-alpha.10 / 1042、Windows 0.5.0-alpha.6；基线 ec92c71bd99c7c1e5d25bef3ca3bc4b04bc9d5b6。仅离线版交付，原正式签名不变，1042 须在正式签名前核验跨渠道最新编号。
- 通用应用上传与分发、旧配置迁移、动态目录、接收 ACK 后保留期限已接入；Checklist 的扫描、共享配置和队列独立开发并保持其原 workflow。身份、普通文件、备份及可信网络机制继续保留。
- Go race、Windows 原生交叉编译/链接、Android 测试及独立 Checklist 后台/Android 测试见 docs/r5/APPLICATIONS-CHECKPOINT.md 与交付证据。非正式签名、实机、Docker 镜像、Windows 安装包和上线未验收。

## 2026-12-30 · R5 内网连接补充候选

- 基线 07da4a5d672e5912a4b334c3d1bc83dadce98256；Server 0.6.0-alpha.6、Android 0.5.0-alpha.9 / 1041、Windows 0.5.0-alpha.5。
- 单副号 ZIP。Server 及两端核心/浏览器回归完成；具体证据见 docs/r5/LAN-STATUS-VALIDATION.md。真实 iStoreOS LAN/Tunnel 与手机/Windows 实机尚待验收。

## 2026-12-30 · R5 三端优化候选

- Server 0.6.0-alpha.5，Android 0.5.0-alpha.8 / 1040，Windows 0.5.0-alpha.4。基线 152dfb758de0c80442f5fdcdf963d7e17e0bbead，独立本地 feature/windows-r5。
- 本轮候选使用同一份源码和统一台账；仅生成副账号 Offline Edition。正式签名、现实网络/实机验收、Actions、Docker 镜像构建、发布、部署尚未执行。核验与限制见 docs/r5/OPTIMIZATION-VALIDATION.md。

## 2026-12-30 · R5 初始化与状态提示优化（待实机验收）

- Android 0.5.0-alpha.7 / 1039、Windows 0.5.0-alpha.3；Server 保持 0.6.0-alpha.4。
- 两端统一初始化界面；注册/审批与可写目录分别完成。服务断开不清理本机身份，历史认证记录不能作为当前授权。通用 401 按已知历史状态解释。
- Android 保全 R4 B 中发送队列所属账号校验，保留分享、接收、备份及目录机制。Windows 保留后台线程与托盘功能。
- R4 A/B 源码不一致已收敛，以外部摘要吻合的 R4 A 为恢复基准并保留 B 的有效差异。1038 历史台账保留，候选新增 1039，正式签名前核验跨渠道最新编号。
- Android 40/40（含真实 TLS 联调）且 Lint 通过；Windows TS/Vite、10/10 Node、29/29 Rust 核心（含 Go 联调）、Windows x64 交叉链接通过；Go 全套及独立身份协议核查通过；正式签名、原生实机、Docker 镜像、Actions 和发布均未执行。
- A/B 共用业务源码及本地测试程序，核验见 docs/r5/INITIALIZATION-VALIDATION.md。

## R4 — 双条件初始化

Android 0.5.0-alpha.6 / 1038，Windows 0.5.0-alpha.2。目录有效且设备经服务端确认授权后才启用业务。Server 不变。R4 客户端尚未编译或实机验收；旧测试程序不随包交付。

## 2026-12-30 · Windows 构建修订 R1

副账号一次手动 Windows 任务通过版本预检后，在选择 Minisign 时停止。已在 Linux PowerShell 中重现旧错误，应用双重摘要检查后，实际下载和安装步骤通过。没有运行 Windows 版验签程序、重新触发 Actions、制作正式签名安装包或部署。等待修订后 Windows 环境验证。三端业务代码及原验收边界不变。

## 2026-12-30 · 三端代码联测候选

开发分支 feature/windows-r5。Windows 核心检查点 ddd5205629c3da43f5ed7c8aa4bf61b3718a48f1。三端业务与版本台账提交 9b60a9f9c0eead4a413251e4ff7f0254d431ec79。最后文档提交以交付报告为准。

本地 Linux 双架构 Server、Windows x64 开发程序及 Android 1037 预览 APK 已生成。自动测试通过的范围、剩余限制和验证步骤详见 docs/r5/THREE-ENDS.md 和 DEVICE-ACCEPTANCE.md。尚无本轮正式签名、Windows 10/11 系统实测、手机实测、Docker 现场验收、实际 Actions、正式发布和部署。保持现网及默认分支不变。以前的通过记录只适用于当时的版本。

## Windows R5 核心检查点 · 2026-12-29

从 b75f0e5 继续，接入四页、系统集成、发送队列及两个专属目录的落盘回执。Windows 业务核心 25 项、路由 5 项和前端构建通过，MinGW 交叉链接出 x64 开发 EXE。尚待三端优化、Windows 实机验证和正式签名。

## 2026-12-29 · Windows R5 开发检查点

本地 feature/windows-r5 从 d784bf543b26a005f65ee4af3e03db655ce1a92f 分出。P0 f04bf1dd1eb9f4c66b341a54e60b7d9f16e78d8e 保全原始修复。需求与 UI 2.7 审核后开始 P1 发送安全。TypeScript/Vite 编译通过，五项路由单元测试通过，九项 Linux Rust 核心单元测试通过。原生 Windows 交叉编译因 MinGW GCC 缺失未通过，安装索引 TLS 验证失败，未关闭验证。Windows 真实运行、Explorer 交互、系统集成与签名均未验收。

A/B 最终交付必须包括 Server 0.6.0-alpha.3、Android 0.5.0-alpha.4 / 1036 及完成后的 Windows R5，逐文件校验其业务一致性。当前未发布 A/B Windows 最终包，Windows 构建清单仍锁定历史基准，不能用旧版本号发出新代码。Server alpha.3 源码不代表已经部署；Android 1036 正式签名构建未完成。

## 2026-12-29 · Android 1036 · 图标验收

用户在手机上确认 1035 发送功能与应用内标志 PASS，并确认独立测试 APK 的桌面图标 R2 PASS。已采用 R2 前景资源作为 1036 构建输入。正式签名、实际 Actions、Server 新版部署、四端联合验收仍未完成。

## 2026-12-29 · 取件与发送修订 · 开发构建

Android 1035、Server 0.6.0-alpha.3。已执行 Android 构建、32 项自动化测试、Lint、回环服务测试、Go 测试及竞态检查、取件和管理页浏览器测试。仍需 Android 实机、正式签名、iStoreOS 镜像与升级回退验收。未执行线上部署或发布。当前代码支持旧取件链接。更新网页需重建服务端镜像。

## 2026-12-28 · 移动端 UI 修订 · 开发构建

Android 1.3 与 Server R5.3.5 移动端设计已映射到原生客户端和真实后台。系统日志改为独立弹窗。Android 编号 1034。Go、竞态、回环 TLS、Android 单元和 Compose 测试、Lint、浏览器交互已在隔离环境执行，详见随附证据。尚未执行正式签名、GitHub Actions、四端实机验收、发布或部署。用户已验收的线上 Server 仍为 0.6.0-alpha.1。新版必须重建镜像并另行验收。Windows 与独立 Checklist 客户端业务未变。

## 2026-12-28 · Android R5 0.5.0-alpha.1

Server 来源为 abf3bb7，用户已确认 iStoreOS 上的 0.6.0-alpha.1 通过验收，本次没有修改或部署 Server。Android 以 50818e9 保全本地修复，bd68cbe 引入原生页面、接收与升级协议。验收 Demo 1.1 的摘要与实现见 android/README.md。eac9d46 通过本地 Debug 构建、17 项 Android 测试、Lint（0 错误、0 警告）、61 项 Server 回归、Go Race 和 16 项构建规则测试。测试记录随 Android 交付包提供。

核验上传 APK 和原仓库发布资产，原证书与 22 份历史构建一致。确认同签名历史最高编号 1032，统一台账已分配 1033。两种源码包使用相同的证书和台账摘要，见 BUILD-VERIFICATION.md。18 项本地构建规则检查和 6 项 Gradle 预检已通过。未验证原私钥可用性、运行 Actions 或制作正式 APK。Android 真机、Windows、Checklist 和四端验收各自独立，不能从调试编译或 Demo 验收推断。

## 2026-12-28 · Server R5 P7 · 开发分支

Server 0.6.0-alpha.1 开发版。补齐目录同步保护、在途授权复核、恢复与回滚的可信版本下限、部署配置、恢复手册和客户端协议交接。Linux amd64 与 arm64 编译、61 项 Go 测试、61 项 Race、go vet、实际进程演练、Chromium 和 16 项本地构建规则测试已通过。客户端冻结，两个交付 ZIP 使用原始本地修复文件。没有运行 Actions、制作正式安装包、发布或部署。

## 2026-12-28 · Server R5 P6 · 开发分支

定时与手动备份采用独立 RSA-OAEP 公钥封装 AES-GCM 会话密钥。停机解密、校验、切换和回滚在隔离目录测试通过。接收端轮换与真实联调仍待客户端。

## 2026-12-28 · Server R5 P5 · 开发分支

仅 Server 实现独立应用鉴权、设备授权变更通知、单据幂等投递、切换隔离与最终回执。schema 5 兼容载入旧 JSON。Go 测试通过。三端业务及配置未改，未做联调。

## 2026-12-28 · Server R5 P4 · 开发分支

统一定时与手动清理，执行时复核预览。状态写入失败还原内存并禁止删文件。修复上传撤销与网页取件持久化。增加维护事件、配置白名单导出及状态。Go 全套通过。

## 2026-12-28 · Server R5 P3 · 开发分支

统一 GitHub 和本地隔离导入、版本与签名校验、按平台发布、启动复验与下载摘要。Go 全套含隔离证书 APK 导入、Minisign 正反样本通过。无正式密钥和实机验收。运行容器改为 Debian，升级前复核卷权限。

## 2026-12-28 · Server R5 P2 · 开发分支

沿用 R5.3.1 已验收模板和样式。接入概览、完整历史组合筛选、稳定分页、设备状态与双向关系、审批及恢复。Go 全套通过。

## 2026-12-28 · Server R5 P1 · 开发分支

保留旧客户端注册、配对与身份恢复。统一锁内名称冲突、目标唯一性、改名及链接失败回滚。禁止管理端改名，存在待收或在途文件时阻止注销。转发头仅信任明确配置的代理。Go 全套及 race 通过。

## 2026-12-27 · R5 Server P0 · development only

- Preserved the audited local Server snapshot on main history at `94b5e80607cc820d28e61cf8b314396200448828`. Client sources remain frozen at main. See [the baseline manifest](docs/r5/baseline.json).
- Isolated manual packaging, version allocation and offline deployment in `d9c5b2155794c65d5ed96e5c801030b8f7e95028`. Explicit authorization is required. No build, PR merge, publication or deployment in this phase.
- Completed the [approved R5.3.1 UI mapping](docs/r5/UI-MAPPING.md). The product UI and new Server features are pending. See [P0](docs/r5/P0.md) for missing client prerequisites, tests and scope.

## 2026-12-20 — PR #4–#9 integration (development branch)

- Integration starts from PR #9 head `a5d2f4f1273162612a0aafdf1f2e8317b807e3db`, which contains the heads of PRs #4, #6, #7 and #8 and current main `4ba561e44a4fa1f2355d210cdf747f5247f529c3`.
- PR #5 is documentation-only; its six-digit pairing requirement is superseded by direct registration. Its non-conflicting security goals (protected credentials, authenticated transport, identity proof before identity merging, credential rotation/revocation and abuse prevention) remain security requirements, not verified implementations.
- Source fallback versions unchanged: Android/Windows 0.4.5-alpha; Server 0.5.2-alpha. Integration CI and real-device acceptance pending; no release or main merge.

## bella do it: direct device registration and reliable device target selection — implementation in progress

- Android and Windows new-device onboarding uses direct registration, with no six-digit pairing code.
- Server issues a unique device token and ID through `POST /api/v1/devices/register`; legacy pairing APIs remain for old clients.
- Device link actions verify the authoritative Server linked state before saving a target.
- Before sending, Android and Windows refresh the device directory and validate the exact selected device ID.
- No production deployment or main-branch changes.

## bella do it: administrator retained-file download — implementation in progress

- Admin-only download route is being added for pending payloads and delivered universal-device payloads during the remaining original 24-hour retention window.
- Downloads are audited in Server logs; unavailable and expired payloads are denied.
- No changes to retention policy or production deployment.

## bella do it: Windows pickup QR rendering fix — implementation in progress

- Root cause identified: Tauri CSP omitted `blob:` from image sources, blocking QR PNG blobs created by the Windows client.
- Fix adds `img-src 'self' blob:'`; Server payload retention/download behavior is unchanged.
- Windows CI build and visual QR verification pending.

## Transfer history and retained-file sharing — implementation in progress

- Server exposes authenticated sender and recipient history from its persistent transfer ledger.
- Original senders can request fresh pickup credentials for completed universal-device files during the remaining 24-hour retention period; this does not extend retention.
- Web pickup accepts completed universal-device payloads only while the fixed retention window remains active.
- Admin file management labels retained payload availability and the retention deadline.
- Android/Windows history UI integration, builds, and regression tests remain pending.

# HomeDrop 项目状态

**状态快照日期：** 2026-12-18 UTC  
**权威源码：** GitHub 私有仓库 lotusVienna/lotus-homedrop  
**默认分支：** main  
**当前 main Commit（开发基线）：** 4ba561e44a4fa1f2355d210cdf747f5247f529c3

> 本文件区分已合并源码、已确认需求、开发分支提交、测试验收和正式发布。需求规格不等同于已实现功能。

## 1. 版本基线

| 组件 | 当前源码版本 | 说明 |
|---|---|---|
| Android | 0.4.5-alpha | 本地 fallback；CI 可注入正式版本和递增 versionCode |
| Windows | 0.4.5-alpha | Tauri / Cargo / npm 源码版本 |
| Server | 0.5.2-alpha | Go 本地 fallback 版本 |

Android 固定 applicationId：com.lotus.homedrop。

## 2. 当前已实现能力（源码层面）

### Server

- 设备配对、认领、身份查询、设备重命名和注册设备列表。
- Bearer Token 认证；设备 ID 是非秘密的短标识。
- 心跳接口和持久化 lastSeen；90 秒在线窗口。
- 分块上传会话、断点续传、SHA-256 校验、存储容量限制。
- 接收收件箱、长轮询、Range 下载、接收确认及当前实现中的确认后删除文件内容。
- 网页取件码和 QR Token、二维码 PNG 生成、失败速率限制。
- 过期文件清理、记录保留、未完成上传清理和孤立文件清理。
- 管理后台、会话和 CSRF 保护、传输删除、设备注销。
- 管理后台设备管理页展示设备总数、在线设备数、逐设备在线/离线状态及最后在线时间。
- 开发分支新增发送/接收历史 API；已送达的 universal-device 文件在 24 小时保留窗口内可重新签发取件码/二维码，分享不延长原保留期限。
- 管理后台文件列表区分待接收文件、已送达留存文件和留存期结束的文件内容状态。
- 私有 GitHub Release 同步、更新资产缓存和认证更新 API。

### Android

- Kotlin / Jetpack Compose 客户端。
- 开发分支已加入全局设备链接/目标选择，并将显式 deviceId 写入上传初始化；离线设备可作为目标，续传会固定原目标。
- 文件页从 Server 恢复发送历史与接收历史；已送达且仍留存的文件可重新生成取件码和二维码。
- 配对与设备身份、分享入口、分块文件发送、接收服务和状态查看。
- Devices 页面展示注册设备列表、设备平台、设备 ID、在线状态、最后在线时间和设备统计。
- 手动刷新及前台约 30 秒刷新；前台活动和现有前台接收服务运行期间发送心跳。
- 目录 ZIP 发送、网页取件入口、客户端更新。

### Windows

- Tauri 2 / React / TypeScript / Rust 客户端。
- 开发分支已加入全局设备链接/目标选择，并将显式 deviceId 贯穿 Tauri 发送命令、Rust 上传初始化和重试记录；设备定向上传也会生成网页取件备用入口和二维码/取件码；资源管理器右键入口已接入同一选定目标发送流程，不再静默走旧配对路由。
- 文件页从 Server 恢复发送历史与接收历史；支持在留存期内重新签发取件码并显示二维码。
- 系统托盘常驻、后台接收、文件发送和接收。
- 多设备面板展示注册设备、平台、设备 ID、在线状态和最后在线时间，并定期刷新。
- 系统凭据库存储设备 Token、网页取件入口和客户端更新。
- 托盘常驻期间约每 35 秒发送心跳。

上述旧配对路由及清理规则仅适用于旧版兼容路径；整合分支的显式设备目标使用永久离线队列及送达后 24 小时留存。实际运行仍待验证。

## 3. 已确认但尚未实现的需求

### Universal Device Discovery & Pairing 1.0

- 所有已登记设备全局可发现，在线和离线设备均显示。
- 用户选择设备即建立持久化逻辑链接，不要求接收方首次配对确认。
- 向链接设备发送文件；目标离线时，Server 持久排队并永久等待，不设置自动过期时间。
- 目标上线后自动接收。
- 接收端完整收到并由 Server 记录成功送达后，文件内容再保留 24 小时，之后自动删除。
- 发送端和 Server 分享入口支持二维码及取件码。
- 详细需求见 docs/UNIVERSAL-DEVICE-DISCOVERY-AND-PAIRING.md。

**需求状态：已确认；Server 基础与 Android 目标选择源码已提交开发分支；Windows 目标选择源码已提交；客户端构建、端到端测试与实机验收尚未完成；发布状态：未发布。**

分享文件取件前的保存期限、分享链接有效期和取件次数仍待单独确认。不要把设备定向离线队列的永久等待规则自动套用到分享文件。

## 4. 当前重要规则（已实现行为）

- Server 默认监听 :8788，默认数据目录 /app/data。
- 默认上传分块 8 MiB，默认存储限制 20 GiB。
- 当前源码待接收文件默认保留 14 天；传输记录默认保留 30 天。
- 网页取件码默认有效 24 小时；首次下载后默认最多再保留 24 小时。
- 未完成上传超过 24 小时会被清理。
- 客户端更新由 Server 读取私有 GitHub Release 并缓存；客户端不接触 GitHub PAT。

上述是当前源码行为。Universal Device Discovery & Pairing 1.0 实施后，设备定向文件队列生命周期应按新规格替换，不能提前将需求描述为当前运行规则。

## 5. 尚需执行的验证

- Server go test ./...、go test -race ./...、go vet ./... 结果核对。
- Android Debug / Release 构建及真实设备分享、接收、后台心跳和更新安装测试。
- Windows 安装包构建、多设备面板、托盘后台接收、心跳和签名更新测试。
- Android 与 Windows 跨设备联调、设备列表一致性、网络切换、Server 重启及在线状态恢复。
- 生产部署、持久化卷、HTTPS / Cloudflare 路径、备份与回滚验收。
- Universal Device Discovery & Pairing 1.0 的技术设计、API/数据模型迁移、Server/Android/Windows 开发和专门验收。

## 6. Git 与发布状态

| 项目 | 状态 |
|---|---|
| 正式源码分支 | main |
| 本次需求基线 main Commit | 13a7300e1dd0880323c6e03270678eedcbe4f23b |
| Multi-Device UI 1.0 | 已通过 PR #2 合并到 main |
| DOCS-1.0 | 已通过 PR #1 合并到 main |
| Universal Device Discovery & Pairing 1.0 | 整合分支已有实现源码，测试及验收待完成 |
| 本次文档工作分支 | docs/universal-device-discovery-1.0 |
| 本次文档 PR | 尚未创建 |
| 正式 Release | 未由本次需求规格工作发布 |

## Universal Device Delivery 1.0 — implementation in progress
- Server foundation: persistent directional links, explicit device-target upload routing, permanent offline queue, and 24-hour post-delivery payload retention implemented on the feature branch.
- Legacy paired-client API remains compatible during staged migration; Android and Windows target-selection source changes are present on the feature branch, pending build and integration verification.
- Automated Server tests: run locally against the provided source snapshot; result recorded in the implementation commit/PR.
- Android/Windows builds, real-device delivery, and production deployment: not yet completed.
