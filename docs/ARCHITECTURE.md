# 2026-12-31 · R2 独立复审修复候选（未完成实机验收）

Server **0.6.0-alpha.11** / Windows **0.5.0-alpha.9** / Android **0.5.0-alpha.12 (1044)**。与上一轮安全基线相比：普通定向传输不再生成公共取件凭证；在线身份恢复等限速接口验证可信代理提供的单一来源地址；注销接收者后的在途数据受保护，管理端可明确处理；注册待审批名称冲突与失效处理改进；传输重试先查询确切历史 ID，未知结果禁止自动创建新任务。Android 用户主动发送增加前台服务。保留正式签名身份、HTTPS 设备/应用/API 与管理后台要求、旧数据及现有功能。详见外层复审报告和差异文件。

**升级前须确认代理来源配置**：如果 TLS 在可信代理终止，登录、注册、恢复、公开取件等限速路由没有合法的单一来源头时返回 503，不再把所有来访者并入代理 IP 限速。仅专用可信且覆盖来访者头的代理可用：Cloudflare 专用入口使用 `HOMEDROP_CLIENT_IP_HEADER=cf-connecting-ip`；Nginx 专用入口、覆盖 XFF 时使用 `x-forwarded-for`。同时设置严格的 `HOMEDROP_TRUSTED_PROXIES` 来源范围，混合入口须统一覆盖同一头，并隔离直接 origin 访问。未验证本机桥接来源与真实代理链，不要猜测配置；直接 TLS 无需来源头。管理员登录、设备 Token 等敏感内容不走 HTTP。旧定向取件链接无法区分显式或隐式签发的，一律停止对外访问；确需取件由管理员明确重新生成。注销设备的未送达文件保持占用配额，显式管理员处理后方可清理。

# 0.6.0-alpha.10 安全复审补丁 — 2026-12-31

- 默认设备注册审批开启，新设备待审批时不可列设备、链接或上传；已有设备保留。注册尝试限速（每来源 12/15 分钟，全局 120/小时）。明确旧 `HOMEDROP_REQUIRE_DEVICE_APPROVAL=false` 仍为兼容性退出开关，生产必须核对并改为 true。
- 管理路径 `/admin` 及子路径仅 HTTPS；外网和设备/应用 API 必须 HTTPS。私网普通匿名健康检查、浏览器取件保留；HTTP 取件明文风险，敏感文件使用 HTTPS。
- `HOMEDROP_CLIENT_IP_HEADER` 缺省为空，只按直接 peer 限速。仅当专用可信入口覆盖来源头时配置 `x-forwarded-for` 或 `cf-connecting-ip`（单一 IP），绝不自动在两种头之间回退。Docker NAT 可能合并来源，必须通过防火墙/隔离确保客户端不能直接伪造可信代理头。Cloudflare 和 LAN Nginx 共用入口时优先由专用代理统一覆盖 XFF，否则留空。
- 应用/旧 PDF 上传不再持有全局 PDF 锁读请求；临时上传共享配额、磁盘余量和最多 4 个在途暂存限制（应用/旧 PDF 5 分钟，旧 multipart 30 分钟）。上传超时、超额或凭证变化不提交文件，保留原 ACK/幂等逻辑。客户端版本/签名原样保留。
- 更新前停机备份数据和 .env、保留旧镜像；不得覆盖已验证的代理范围；不自动修改用户生产设置。

# R5 应用生命周期与 Windows 快捷发送补齐
真实旧 Checklist 配置或历史任务仅在旧状态迁移时保留；初始化空白实例不创建默认应用。删除记录用可选 Deleted 退役标识保留历史语义、清空凭证和绑定、不改已接收数据，不改变旧文件留存规则。新版不自动恢复退役应用；旧版可能仍显示停用的退役卡片。升级前备份整个数据目录，若必须回到旧版应评估回滚状态，不覆盖新产生的业务文件。Windows 内存启动意图仅以现有可信服务器及设备凭证所属作用域保留，恢复初始化再进入原持久化发送队列；未入发送队列前退出仍需重选文件。

# R5 HTTPS hotfix · 2026-12-31

客户端所有认证 API、心跳、上传、下载及更新保持可信 TLS；Android 禁止全局明文通信，Windows 主连接与有凭证的原生 API 禁止 HTTP。HTTP LAN 地址只作提示，不能参与实际设备路由。Server 监听边界统一拒绝明文受保护 API，普通网页取件兼容无 Secure Context 浏览器；复制能力检测失败时手动选择复制，不能安全替代的身份恢复及凭证操作保留 HTTPS。反代 origin 应仅能从受控私网/本机访问。无业务 schema 变化。

# 通用应用接入（开发检查点）

上传应用负责业务命名、原件和上传重试；Server 按稳定应用 ID 保存、分发及确认后留存；接收端负责应用/分类目录授权和完整保存后 ACK。应用凭证独立，归属接收设备不由上传端指定。旧 Checklist 作为迁移应用保全认证、绑定、历史与在途任务；已领取任务的换绑须核对。正常 HomeDrop 传输与加密备份不改变。

# R5 客户端连接观察补充

从真实健康/身份读取的 socket 判断内外网，连接失败清除当前地址。Android OkHttp 观察直连代理类型与 socket，Windows 原生 ureq 观察 remote_addr。不改原配置身份作用域；只读验证可短暂回退，HTTP 候选不能降级 HTTPS。部署见 ../deploy/LAN-HTTPS.md。

## 2026-12-30 · R5 路由与恢复修复

设备凭证及本地任务始终归属原配置服务地址/稳定设备身份，不随有效网络路由变化。局域网 health 返回 instanceId 必须与已学习的原实例一致，HTTPS 不自动降级。Windows 管理请求和发送注册表走共同解析器，专属投递的账本仍使用原服务地址。上传已有会话在分块和完成确认重试重选端点；接收在下一轮查询恢复。尚未取得会话编号的非幂等请求不得由网络代理盲目自动重放。

恢复门锁只在长轮询重新鉴权/查询和输出时短暂共享、空闲等待释放。管理员恢复通过授权与复核后独占，保留活动上传拒绝、持久化失败回滚和旧凭证失效。容量来自原内存占用统计与 Linux statfs 可用块，不扫描目录。

# R5 三端增量 · 2026-12-30

身份注册、链接授权与在线状态分别管理。Server 按心跳判断状态。新设备上报明确状态后，普通请求和长轮询不再延长在线时间。后台会话使用独立签名 Cookie 和撤销记录，设备令牌不参与管理会话。注销按事务解绑角色并隔离未交付路由。

Windows 用 React 展示四页，Tauri 管理单实例、系统集成、接收与发送。历史与中断任务按服务器及身份隔离。传输核心通过测试工程直接引用原模块。专属接收先验证授权、任务和文件，再持久化回执并尝试 ACK。普通文件和两个专属目录互相隔离。托盘状态取自真实接收线程与服务器注册表。

Android 在正常入口和分享入口复用相同的身份、目录检查和传输队列。SAF 持久授权继续有效，新增的系统下载区方案只用于空配置且获指定角色的设备。Android 的分享入口完成后结束自身 Activity。电源模式、前台服务倒计时、调度及状态刷新见 docs/r5/THREE-ENDS.md。

# Android 1036 图标资源

仅将自适应启动图标的白色前景缩放从 0.80 改为 0.64。应用内部和 Server 侧品牌资源保持不变。正式签名、API 与持久化结构不变。

# R2 取件页与 Android 1035

Go 内嵌静态资源与服务端模板，复用现有查询、下载、有效期和访问控制。Logo R4 使用同源 SVG，Android 用矢量路径及自适应启动图标。设计包 HomeDrop-Pickup-UI-R2-Logo-R4.zip 的 SHA-256 为 d7249d92011498cd9b5210699ffbe33e9627c1de0afe4596a90fce386500d653，HTML 为 340f67a1dc014b28b1dcd82000e62ca63bde7dc13b76785e00941ecbff6a0fea，SVG 为 2d3b71b0a7104478a716b714f93daa4f43ea8d7ffa4d8cd64b000dcebf7995f8。

Android 将多文件流式写入私有队列，按目标建立任务，共用只读快照。新客户端能读取旧队列，回退前应完成所有任务或明确取消，并保留原应用数据。异常终止后的孤立文件由队列恢复清理。Server 状态结构不变，格式 1 备份可读 alpha.1、alpha.2 和 alpha.3。

# 移动 UI 修订

后台沿用 Go 内嵌模板与同源脚本。维护页只展示日志入口，独立 dialog 内文本用 textContent 渲染，请求通过 AbortController 取消，关闭后清空并释放滚动锁。私钥不进入网页。backup-keygen 独立构建，服务器只读公钥并显示 PKCS#1 公钥 DER 的 SHA-256。原有格式 1 档案仅增加对上一版的明确兼容。

Android 的 HomeDropState 汇总设备、系统调度和即时服务状态。即时接收截止时间仅保留在进程内，使用单调时钟。持久化只区分关闭和省电。接收历史新增可选 sentAt，不重写旧设备身份。旧普通任务缺创建时间仍可按原任务、目标空间、大小、摘要和尝试号续认。筛选与清空不修改回执日志。

# Android R5 客户端

Compose Dashboard 读取 HomeDropState。R5Protocol 负责接口、角色、文件约束和校验，Spaces 处理 DocumentsProvider 的 tree/document ID，UploadQueue 和 ReceiveEngine 分别管理发送、接收。主进程串行领取文件，前台可见期间刷新，主动即时模式最多 30 分钟，后台用系统约束作业。Android 可以延迟执行，不保证后台常驻。

加密偏好沿用 homedrop_secure。先验证身份，再按服务器地址和稳定 ID 区分专属授权、上传和回执。普通目录沿用 receiveTreeUri。原令牌散列历史迁移到稳定身份。旧 Keystore 不可读时保留存储并报告。退出须明确确认，不删除服务器设备或历史文件。

发送源复制到应用私有 noBackupFilesDir，按上传编号记录完成摘要，完成后删除私有暂存。收件私有暂存校验后在 SAF 树中创建全新文档。回执记录 writing、saved、done 或 rotated。写入中断先核验原文档，已保存则重放确认。无法证明完整时保留原件并以新名称重试。备份只核对信封与归档摘要，不导入解密私钥。没有替代系统文件选择器的路径输入接口。

升级回退须保留应用数据、旧授权和发布记录。禁止卸载、清除应用数据或重置签名来绕开安装失败。新增加密键与旧客户端键分开，回退前先核对未完成会话和已保存回执，使用相同签名且版本号更高的修复包。

# R5 Server 运行架构

Go 单实例持有数据目录独占锁。嵌入式六页管理台调用同源受保护路由。升级沿用文件存储和 state.json。registry.go 负责稳定 ID 和名称约束，identity.go 在独占请求窗口轮换身份。写入先同步临时文件再原子替换，将已提交状态与可推迟的物理清理分开。目录同步异常时暂停破坏性清理。禁止多实例共用卷。

普通分块上传、定向链接和取件流程与 private/ 中的角色投递隔离。delivery.go 对每次领取、传输和回执复核授权。变更通过 revision 长轮询传播。备份和单据各有一个独立的设备角色。应用只可提交和查询单据。配置变更、任务、尝试和收据随 schema 5 持久化。events.json 仅保留最近 500 条维护事件，不承担永久审计归档。

updates/ 以不可变批次、签名复核和原子索引切换工作。备份只包含版本下限。archive.go 以独立公钥加密，并在隔离目录严格验证后切换。恢复边界、外部配置和轮换要求见 [恢复手册](r5/RECOVERY.md)。客户端职责见 [交接](Lotus-HomeDrop-R5-Client-Handover.md)。后续旧版章节仅解释保留的历史实现。

## 历史架构

# HomeDrop 系统架构

本文描述仓库当前实现（Android 0.4.5-alpha、Windows 0.4.5-alpha、Server 0.5.2-alpha），不是早期 Alpha 规划稿。实现细节以源码和自动化测试为准。

## 1. 组件

- **Android**：Kotlin + Jetpack Compose；接收 Android Sharesheet / Open With 分享内容，使用服务端 API 上传和接收文件；凭据保存在应用安全偏好存储中。
- **Windows**：Tauri 2 + React + TypeScript + Rust；托盘常驻、后台接收、文件发送和接收、系统凭据库保存设备 Token。
- **Server**：Go HTTP 服务；设备、配对、上传会话和传输记录保存在数据目录的 `state.json`，文件内容存储为独立文件。不是 SQLite 架构。
- **更新分发**：Server 使用只读 GitHub Token 读取私有 Release，将元数据和安装包缓存到数据目录；客户端通过带设备认证的 Server API 检查和下载更新。
- **部署**：Docker Compose 配置位于 `deploy/`；该配置是测试/Alpha 快照，生产环境必须单独核对。

## 2. 网络与传输

### 控制面

客户端访问 Server 的 `/api/v1` 接口进行健康检查、设备配对、身份查询、心跳、设备列表、上传会话管理、传输状态查询和更新检查。设备 API 使用 `Authorization: Bearer <device-token>`。健康检查不要求设备 Token。

### 文件传输

- **设备目标**：发送端创建上传会话，按 offset 顺序提交分块；Server 完成 SHA-256 计算后创建待接收传输，接收设备从收件箱查询并下载。
- **网页目标**：未配对设备也可创建 `target=web` 上传；完成后生成短取件码和 QR Token，通过网页取件页下载。
- **设备目标 + 网页备用入口**：客户端可为设备传输请求 pickup 入口；配对设备仍可从收件箱接收，网页也可凭取件码/二维码下载。
- **断点续传**：上传端通过 `GET /uploads/{id}` 查询服务端已接收字节数，并用 `PUT ...?offset=N` 从当前偏移继续。服务端拒绝偏移不匹配的分块，并回滚失败的部分写入。
- **完整性**：Server 在完成上传时计算 SHA-256；接收端确认时提交 SHA-256，Server 再核对存储文件。下载支持 HTTP Range。
- **清理**：默认待接收文件保留 14 天；网页首次下载后默认最多再保留 24 小时；完成/过期/移除记录默认保留 30 天；未完成上传 24 小时后清理。

Server 是中继与暂存层，不是长期文件网盘。设备成功确认接收后，文件内容立即删除；网页取件文件按取件生命周期清理。

## 3. 设备身份、在线状态与多设备展示

- 配对创建接口生成 6 位、5 分钟有效的一次性配对码和 Bearer Token。
- 认领配对码的第二台设备获得自己的 Token；两台设备建立现有的一对一配对关系。
- `deviceId` 是 Token 的 SHA-256 派生短标识（格式 `XXXX-XXXX`），不是凭据，不能用于恢复 Token。
- 受保护的 `GET /api/v1/devices` 返回 Server 已注册设备列表及 `count`、`items`；设备项包含 `deviceId`、`name`、`platform`、`createdAt`、`online`、`isSelf`，有活动记录时包含 `lastSeen`。
- 客户端活动和显式心跳更新在线时间。Android 约每 30 秒尝试心跳；Windows 托盘常驻时约每 35 秒尝试心跳。Server 的在线窗口为 90 秒。
- 心跳将 `lastSeen` 持久化，Server 重启后仍可据最近活动时间判断在线状态。平台字段支持 `android`、`windows`、`linux`、`macos`，未知或未提供时为 `unknown`。
- Android 的 Devices 页面展示设备统计和设备列表，支持手动刷新及前台约 30 秒刷新；Windows 多设备面板展示对应设备信息并定期刷新。两端均复用现有认证设备列表接口。
- Server 管理后台“设备管理”页面展示全部设备数、在线设备数、每台设备的在线/离线状态及最后在线时间。后台展示使用现有设备状态数据，不新增设备 API。
- Android 在前台循环及现有前台接收服务运行期间发送心跳；用户关闭后台接收并退出应用后，设备可能在在线窗口后显示离线。Windows 心跳线程随托盘常驻进程运行。

当前注册表和客户端页面提供多设备可见性；文件路由仍沿用配对关系，不代表已实现任意设备选择或多接收方广播。

## 4. 更新架构

1. GitHub 私有 Release 发布 Android / Windows 安装包和元数据。
2. Server 使用 `HOMEDROP_GITHUB_TOKEN` 读取 Release，下载并缓存资产。
3. Server 将元数据、文件大小和 SHA-256 保存在更新索引中。
4. 已配对客户端向 Server 发起带 Token 的更新检查和下载。
5. Windows 更新遵循 Tauri updater 签名校验；Android 安装包使用正式签名并由客户端更新逻辑校验元数据/文件。

GitHub Token 不下发给客户端，客户端不直接访问私有 Release 资产。同步默认在启动后延迟约 20 秒开始，此后每 30 分钟执行一次；也可从管理后台触发同步。

## 5. 安全边界

- 除 `GET /api/v1/health`、网页取件页及管理后台登录入口等明确公开入口外，设备 API 要求有效 Bearer Token。
- 上传会话仅允许创建者访问；传输下载仅允许目标接收设备访问；网页取件使用短码或随机 QR Token，并带失败速率限制。
- 管理后台由 `HOMEDROP_ADMIN_PASSWORD` 启用，密码至少 8 个字符；管理操作使用会话和 CSRF 校验，并对登录失败限速。
- 文件名在服务端清理；文件内容和状态文件写入服务端数据目录。生产环境必须限制该目录访问并配置持久化卷。
- 生产流量应使用 HTTPS 或受信任 LAN。不要将 PAT、设备 Token、签名私钥、密码或真实文件写入日志和文档。

## 6. 端口与配置

- Server 默认监听 TCP `:8788`（可由 `HOMEDROP_LISTEN` 覆盖）。
- 默认数据目录为 `/app/data`（可由 `HOMEDROP_DATA_DIR` 覆盖）。
- LAN 地址可通过 `HOMEDROP_LAN_URL` 提供给客户端。
- 上传分块默认 8 MiB；最大存储默认 20 GiB；待接收文件默认 14 天；传输记录默认 30 天；取件码默认 24 小时有效。详细环境变量见部署文档和 Server `config.go`。

mDNS / 直连 LAN 仅在客户端相应实现和配置支持的范围内使用；不要将历史架构文档中规划的端口视为当前 Server 对外监听端口。


## Transfer history and retained payload sharing

The Server transfer ledger is the authoritative source for sender and recipient history. Android and Windows clients restore their historical views from authenticated sender/recipient history endpoints rather than relying only on in-memory upload/receiver queues. A delivered universal-device payload remains available for 24 hours after the Server records completion. The original sender may request a fresh pickup code and QR token during that remaining window; this operation never moves the retention deadline. The admin file view distinguishes transfer records from physical payload availability.

## R5 双条件初始化与状态一致性

客户端启动读取本机凭据和目录独立进行。当前授权来自 devices/me，而非健康接口或已缓存的设备 ID；目录由平台自身检查（Android SAF/受控 MediaStore；Windows 原生目录写入探测）。两项完成顺序无关。初始化界面提供注册、身份恢复、服务器配置、刷新、路径选择和重新检查；条件失效自动返回。Android 将上次审批证据保存在本机安全偏好，Windows 按服务器和凭证摘要隔离最后一次已验证状态；历史证明仅用于解释通用 401，绝不用于跳过当前认证。正常接收、后台线程、原生安全检查、专属路径、自动角色默认路径、队列及 ACK 继续沿用现有机制。
