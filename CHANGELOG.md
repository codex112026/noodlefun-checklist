# 2026-12-31 · R2 独立复审修复候选（未完成实机验收）

Server **0.6.0-alpha.11** / Windows **0.5.0-alpha.9** / Android **0.5.0-alpha.12 (1044)**。与上一轮安全基线相比：普通定向传输不再生成公共取件凭证；在线身份恢复等限速接口验证可信代理提供的单一来源地址；注销接收者后的在途数据受保护，管理端可明确处理；注册待审批名称冲突与失效处理改进；传输重试先查询确切历史 ID，未知结果禁止自动创建新任务。Android 用户主动发送增加前台服务。保留正式签名身份、HTTPS 设备/应用/API 与管理后台要求、旧数据及现有功能。详见外层复审报告和差异文件。

**升级前须确认代理来源配置**：如果 TLS 在可信代理终止，登录、注册、恢复、公开取件等限速路由没有合法的单一来源头时返回 503，不再把所有来访者并入代理 IP 限速。仅专用可信且覆盖来访者头的代理可用：Cloudflare 专用入口使用 `HOMEDROP_CLIENT_IP_HEADER=cf-connecting-ip`；Nginx 专用入口、覆盖 XFF 时使用 `x-forwarded-for`。同时设置严格的 `HOMEDROP_TRUSTED_PROXIES` 来源范围，混合入口须统一覆盖同一头，并隔离直接 origin 访问。未验证本机桥接来源与真实代理链，不要猜测配置；直接 TLS 无需来源头。管理员登录、设备 Token 等敏感内容不走 HTTP。旧定向取件链接无法区分显式或隐式签发的，一律停止对外访问；确需取件由管理员明确重新生成。注销设备的未送达文件保持占用配额，显式管理员处理后方可清理。

# 0.6.0-alpha.10 安全复审补丁 — 2026-12-31

- 默认设备注册审批开启，新设备待审批时不可列设备、链接或上传；已有设备保留。注册尝试限速（每来源 12/15 分钟，全局 120/小时）。明确旧 `HOMEDROP_REQUIRE_DEVICE_APPROVAL=false` 仍为兼容性退出开关，生产必须核对并改为 true。
- 管理路径 `/admin` 及子路径仅 HTTPS；外网和设备/应用 API 必须 HTTPS。私网普通匿名健康检查、浏览器取件保留；HTTP 取件明文风险，敏感文件使用 HTTPS。
- `HOMEDROP_CLIENT_IP_HEADER` 缺省为空，只按直接 peer 限速。仅当专用可信入口覆盖来源头时配置 `x-forwarded-for` 或 `cf-connecting-ip`（单一 IP），绝不自动在两种头之间回退。Docker NAT 可能合并来源，必须通过防火墙/隔离确保客户端不能直接伪造可信代理头。Cloudflare 和 LAN Nginx 共用入口时优先由专用代理统一覆盖 XFF，否则留空。
- 应用/旧 PDF 上传不再持有全局 PDF 锁读请求；临时上传共享配额、磁盘余量和最多 4 个在途暂存限制（应用/旧 PDF 5 分钟，旧 multipart 30 分钟）。上传超时、超额或凭证变化不提交文件，保留原 ACK/幂等逻辑。客户端版本/签名原样保留。
- 更新前停机备份数据和 .env、保留旧镜像；不得覆盖已验证的代理范围；不自动修改用户生产设置。

## 2026-12-31 · R5 需求补齐候选
- Server 0.6.0-alpha.9：新实例不再预置 Checklist；迁移仍保留真实旧绑定及文件。显式删除须 HTTPS、管理员密码及完整应用 ID；存在未确认任务时拒绝，历史记录和留存策略保留，旧 Token 撤销。公共模态输入框支持 Enter（避开输入法组合）。
- Windows 0.5.0-alpha.8：Explorer 调整列宽不再仅凭鼠标移动触发快速发送框；启动时接收的快捷发送意图绑定现有身份，初始化完成后处理，失败提示；原离线设备发送规则不变。缺少原生拖放事件时可从主窗口、右键或快捷键发送。
- Android 0.5.0-alpha.11/1043：业务源码及原签名身份不变；保持可信 HTTPS。

## 2026-12-31 · R5 应用接入与 HTTPS 安全修复（验收候选）
- Server 0.6.0-alpha.8：统一应用接入卡片、操作按钮和公共对话框布局；复制失败时保留可选文本并明确提示。真实网络入口拒绝非 HTTPS 的设备及应用 API（不带认证的 GET /api/v1/health 除外）。内网普通网页取件保持兼容；在线恢复与应用凭证管理仍要求 HTTPS。
- Android 0.5.0-alpha.11 / 1043、Windows 0.5.0-alpha.7：禁止明文设备认证和文件传输，保留可信 HTTPS LAN 优先及 WAN 回退；HTTP 地址仅作配置记录。实际连接状态不因填写地址而认定在线。
- Checklist Worker 兼容 HomeDrop hd_ 前缀及历史 64 位十六进制凭证，保持现有加密配置、设备授权和原工作流。没有轮换生产凭证，没有改变应用删除行为。

## 2026-12-30 · R5 通用应用接入候选（待实机验收）

- Server 0.6.0-alpha.7：应用独立配置/凭证、HTTPS 上传及幂等查询、原 Checklist 数据迁移、最终 ACK 后期限冻结，无绑定及未确认任务保护，通用应用管理界面。
- Android 0.5.0-alpha.10 / 1042、Windows 0.5.0-alpha.6：按可信应用 ID 同步独立接收目录与分类映射；保留原普通文件、备份、目录授权与身份。应用路径不可用时不 ACK、不回退普通目录。
- 独立 Checklist 项目保留原工作流，新增官方扫描/OCR、持久保存/直接上传及集中配置；管理员一次授权设备，后续自动同步。本轮不修改 NFF，不触发 Actions、远端写入、签名、正式发布或部署。

## 2026-12-30 · R5 内外网与按钮精简（待实机验收）

- Server 0.6.0-alpha.6：文件管理「删除内容」改为「删除」，确认、历史及生命周期不变。
- Android 0.5.0-alpha.9 / 1041 与 Windows 0.5.0-alpha.5：真实身份/健康读取及 socket 连接状态、当前 URL、HTTPS-only 混合路由保护、HTTP 内网地址安全保存、既有同实例内网优先与只读回退。
- 新增可选可信 HTTPS 内网反代说明；不修改实际 DNS、证书、防火墙或线上部署。

## 2026-12-30 · R5 三端功能优化（待实机验收）

- Server 0.6.0-alpha.5：修复长轮询导致在线身份恢复 503 且不记日志的问题；安全复核、短期表单防重复、失败审计与回滚。容量导航动态数据、紧凑设备计数、文件 ID/重复送达状态隐藏，原文件及留存机制不变。
- Android 0.5.0-alpha.8 / 1040：同实例内网优先、自动回退、会话边界重选、身份作用域保护；精简重复成功提示。
- Windows 0.5.0-alpha.4：共享路由、原生拖放目标高亮与右下角布局改进、初始化门控、全选开关、设置与首页入口精简、页面仅本机任务。应用集成设置仍保留独立系统操作。
- 单副号 ZIP 交付，不触发 Actions、远端写入或发布；独立 Checklist 与延期故障保护不动。

## 2026-12-30 · R5 初始化与状态提示优化（待实机验收）

- Android 0.5.0-alpha.7 / 1039、Windows 0.5.0-alpha.3；Server 保持 0.6.0-alpha.4。
- 两端统一初始化界面；注册/审批与可写目录分别完成。服务断开不清理本机身份，历史认证记录不能作为当前授权。通用 401 按已知历史状态解释。
- Android 保全 R4 B 中发送队列所属账号校验，保留分享、接收、备份及目录机制。Windows 保留后台线程与托盘功能。
- R4 A/B 源码不一致已收敛，以外部摘要吻合的 R4 A 为恢复基准并保留 B 的有效差异。1038 历史台账保留，候选新增 1039，正式签名前核验跨渠道最新编号。
- Android 40/40（含真实 TLS 联调）且 Lint 通过；Windows TS/Vite、10/10 Node、29/29 Rust 核心（含 Go 联调）、Windows x64 交叉链接通过；Go 全套及独立身份协议核查通过；正式签名、原生实机、Docker 镜像、Actions 和发布均未执行。
- A/B 共用业务源码及本地测试程序，核验见 docs/r5/INITIALIZATION-VALIDATION.md。

## R4 — 双条件初始化

Android 0.5.0-alpha.6 / 1038，Windows 0.5.0-alpha.2。目录有效且设备经服务端确认授权后才启用业务。Server 不变。R4 客户端尚未编译或实机验收；旧测试程序不随包交付。

## 2026-12-30 · Windows 构建修订 R1 · 未发布

- A、B 工作流修复 Minisign 2.0.1 同时包含两种架构时出现的 `Expected one verifier`。Windows x64 任务只选取官方包内的 x86_64 程序，分别核对 ZIP 和程序的 SHA-256。路径缺失、架构错误或摘要不符时停止。
- 保持原签名、工作流手动授权、三端源码和版本台账不变。R1 为构建配置修订，未重新生成业务程序。

## 2026-12-30 · R5 三端联测候选，未发布

- Windows 0.5.0-alpha.1 完成四页与原生发送、归档重试、专属回执、托盘、快捷键和拖入。移除重复状态卡，左下角显示接收线程状态。关联设备标注在线、待机、离线或未知。
- Android 0.5.0-alpha.5 / 1037 增加目录检查、角色默认目录、分享完成自动返回、接收记录定位、后台调度提示和即时倒计时。修正已删除文件被误判为目录失权。
- Server 0.6.0-alpha.4 增加显式设备状态、删除二次确认和安全解绑，优化后台间距与账单、送货单规则。复核既有 30 天免登。保留旧客户端和 alpha.1 至 alpha.3 归档兼容。
- A、B 共用三端清单，延续原签名身份。文档故障保护和独立 Checkliste 开发延期。

## Windows R5 核心检查点 · 2026-12-29

从 b75f0e5 继续，接入四页、系统集成、发送队列及两个专属目录的落盘回执。Windows 业务核心 25 项、路由 5 项和前端构建通过，MinGW 交叉链接出 x64 开发 EXE。尚待三端优化、Windows 实机验证和正式签名。

## 2026-12-29 · Windows R5 P0/P1 · 未发布开发检查点

- 从 Android 1036 最终共同源码保全 Windows 历史本地修复 11 个文件。Server 0.6.0-alpha.3、Android 0.5.0-alpha.4 / 1036、其他客户端均冻结。
- H 现有前端入口改为验证实时设备清单后的零/一/多目标选择。设备任务不自动生成网页取件。失效目标拒绝发送，避免误投。
- 文件夹归档专用目录独占创建。已确认成功且本地历史持久化后仅清理本任务生成的归档。验证完成回执，丢失回执重试原 ID。禁止按通用临时文件名猜测所有权。
- 此检查点不具备正式构建资格。Windows 批量 ZIP、持久队列、三接收目录、通知、W 快捷入口、原生拖放、四页 UI 2.7 及真机验收仍需继续。保留正式版本台账，未执行发布。

## 2026-12-29 · Android 0.5.0-alpha.4 / 1036 · 桌面图标 R2

- 用户确认发送功能、应用内标志及缩小 20% 的桌面图标 PASS。正式构建输入分配 1036。Server 0.6.0-alpha.3 与其余客户端源码不变。

## 2026-12-29 · Server 0.6.0-alpha.3 / Android 0.5.0-alpha.3 · 1035

- 取件页采用 R2 布局和 R4 标志，跟随系统明暗模式。支持四位码粘贴、扫码直达、无脚本提交和真实文件下载。后台、恢复页、Android 应用及启动图标同步更新。
- Android 大批量分享时列表可滚动，接收设备及操作按钮独立。仅一条有效发送链接时直接投递。支持多选、全选、网页取件自动复制和单独重试。
- 多文件共用一份队列归档，最后一项完成或取消后清理，兼容旧任务。未改动 Server 留存策略、Windows 和独立 Checklist。

## 2026-12-28 · Mobile · Server 0.6.0-alpha.2 / Android 0.5.0-alpha.2

- 手机后台折叠菜单、文件卡片、等宽筛选与重置、日期弹窗和筛选标签。系统日志按需在独立窗口读取，最多 500 条，保留筛选、刷新和下载。
- 设备恢复结果支持触控复制及权限拒绝时手动全选。增加离线 backup-keygen，后台只读取公钥并显示指纹。兼容上一版本的格式 1 备份。
- Android 显示真实后台接收状态、链接操作灯和失败重试。同页传输记录支持组合筛选、排序、分页、管理和双时间。兼容缺发送时间的旧回执。
- 保留 1033，集中追加 1034。A 手动工作流的 Android 目标构建可并行安装的预览包，B 正式签名要求不变。

## 2026-12-28 · Android R5 0.5.0-alpha.1 · 开发版

- 核对原正式签名证书和历史构建。统一台账从 1032 分配至 1033。打包脚本向隔离构建目录传递已批准的台账快照，Gradle 在签名前再次验证摘要、编号、版本与证书。
- 保留原 applicationId、加密凭证、原目录、历史、分享入口、目录压缩和取件二维码。新增稳定身份校验、审批刷新、方向链接批处理与逐项重试。
- Compose 四页莲花紫主题，原生多文件与目录选择。分块发送锁定目标，保留完成摘要，支持重启续传。接收按角色分离，落盘重读成功后确认，保留在途凭据，授权检查失败时停止专属接收。
- 备份只收密文。校验新备份及保留集合后才轮换明确登记的本机文件。后台使用限时 dataSync 和系统调度。更新检查验证 APK 元数据与当前签名，由系统提示用户安装。
- 两种构建共用 Android 源码清单和版本台账，原始签名及历史下限缺失时拒绝正式构建。未更改 Server、Windows 或 Checklist 业务实现。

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

## 2026-12-19 — bella do it: remove pairing codes and harden device links

- Added `POST /api/v1/devices/register` for direct device identity registration without issuing or entering a six-digit pairing code.
- Android and Windows onboarding now registers the local device directly; global discovery and directional logical links are the current target-selection flow.
- Legacy pairing endpoints remain server-side for backward compatibility with older installed clients.
- Link actions verify the Server's refreshed linked state before setting the selected target.
- Device sends refresh the authoritative Server device directory and validate the exact selected device ID before upload.
- Added regression coverage for direct registration and logical linking.
- Client builds and integration acceptance pending.

## 2026-12-19 — bella do it: administrator retained-file download (development branch)

- Added an authenticated admin download action for pending payloads and delivered universal-device payloads while their original 24-hour retention window remains active.
- Download requests are served as attachments, validate transfer state and payload availability, and are recorded in the Server application log with transfer ID, filename, size, admin account, and remote IP.
- Expired, removed, unavailable, or non-retained completed payloads cannot be downloaded from the admin console.
- No changes to payload retention deadlines or cleanup behavior.
- Server regression tests and CI validation pending.

## 2026-12-19 — bella do it: Windows pickup QR rendering fix (development branch)

- Allow the Windows Tauri webview to render the authenticated QR PNG returned as a local `blob:` URL; the prior CSP inherited `default-src 'self'` and blocked the QR image.
- No change to Server file retention, pickup credentials, or payload data.
- Windows build and QR display acceptance pending.

## 2026-12-19 — Transfer history and retained-file sharing (development branch)

- Added persistent sender and recipient transfer-history API views backed by the Server transfer ledger.
- Added sender-authorized re-issuance of pickup QR/code for delivered universal-device files during the remaining 24-hour retention window; re-sharing does not extend retention.
- Web pickup can access completed universal-device payloads only within that fixed retention window.
- Server admin file management distinguishes pending payloads, delivered payloads retained for 24 hours, and ended retention windows.
- Android and Windows clients now restore sender/recipient history from the Server ledger; delivered retained files expose re-issue pickup-code and QR actions.
- Added regression coverage for recipient history, sender history, post-delivery pickup re-issue, successful browser download, and the 24-hour retention cutoff.
- Android/Windows builds and full regression execution remain pending.


## 2026-12-18 — Windows universal device targeting (development branch)

- Windows device panel now supports persistent logical links and selecting a registered target, including offline devices.
- Tauri send command and Rust sender carry the selected device ID into upload initialization; retry records retain the original target device. Device-target uploads request a web pickup fallback, so the sender can share a QR code / pickup code even while the device remains queued.
- Explorer context-menu sends now forward their file paths to the running HomeDrop window and use the same selected-device send path as drag-and-drop.
- Windows build, Rust tests, Android/Windows integration, and real-device acceptance remain outstanding.

## 2026-12-18 — Android universal device targeting (development branch)

- Android device directory now reads the Server `linked` state and allows linking, unlinking, and selecting a registered device, including offline devices.
- The selected target is saved locally and captured per queued upload; upload initialization sends the explicit `deviceId` to the Server.
- Resumable Android upload sessions pin the original target device so a retry cannot silently redirect an existing upload.
- This is Android client source work only; Windows migration, Android build verification, cross-device integration, and real-device acceptance remain outstanding.
# Changelog

本文件记录 HomeDrop 仓库中已确认的项目变更。日期使用 UTC；版本号反映对应源码快照，不等同于正式发布状态。

## 2026-12-18 — Universal Device Discovery & Pairing 1.0 需求规格（开发分支）

- 新增 docs/UNIVERSAL-DEVICE-DISCOVERY-AND-PAIRING.md，记录全局设备发现、选择即建立逻辑链接、离线文件永久等待、设备上线自动接收、成功送达后保留 24 小时，以及二维码/取件码分享需求。
- 明确该文档是已确认的产品需求，不代表 Server、Android 或 Windows 已实现。
- 需求基线：main Commit 13a7300e1dd0880323c6e03270678eedcbe4f23b。
- 分享文件在取件前的保留期限、分享凭证有效期和取件次数仍待单独确认；不得与设备定向队列规则混用。
- 本条目记录需求文档分支工作，不代表 PR 已合并、功能已开发或新版本已发布。

## 2026-12-18 — Multi-Device UI 1.0（已合并到 main）

- Android 增加 Devices 页面，展示注册设备、平台、设备 ID、在线状态和最后在线时间，并提供手动刷新及前台约 30 秒刷新。
- Windows 增加多设备面板，展示对应设备信息并定期刷新。
- Server 管理后台设备管理页增加设备总数、在线设备数、逐设备在线/离线状态和最后在线时间。
- 客户端复用现有认证 GET /api/v1/devices；在线状态沿用 Server 90 秒活动窗口。
- 代码通过 PR #2 合并，Squash Commit：b1f2e701a27defb5dd823cfd59e35afe738cea94。
- 此记录表示源码已合并，不表示 Android / Windows 安装包、Server 镜像已发布或所有设备验收已通过。

## 2026-12-18 — DOCS-1.0 文档基线同步（已合并到 main）

- 更新项目总览、系统架构、API 契约、验收清单、Android/Windows 指南和文档索引。
- 新增 PROJECT-STATUS.md 与 CHANGELOG.md。
- PR #1 以 Squash 方式合并；Commit：13a7300e1dd0880323c6e03270678eedcbe4f23b。
- 文档同步不代表构建、设备联调或正式发布已完成。

## 2026-12-18 — Client P2.1 Heartbeat Integration（main 源码基线）

- Android 与 Windows 客户端加入设备在线心跳，并在配对与认领时提交平台标识。
- Server 心跳接口更新并持久化设备最近活动时间和平台元数据。
- 客户端版本源码回退值更新至 0.4.5-alpha；Server 当前源码版本为 0.5.2-alpha。
- 具体行为见 docs/CLIENT-P2.1-HEARTBEAT.md 和当前源码。

## Unreleased — Universal Device Delivery 1.0 (Server foundation)
- Add persistent directional device links and linked-state reporting in the global device directory.
- Allow resumable uploads to target an explicitly selected linked device, including offline devices.
- Keep universal-device deliveries queued without a fixed expiry; retain delivered payloads for 24 hours after server-recorded completion.
- Preserve legacy paired-client lifecycle during the staged Android/Windows migration.
