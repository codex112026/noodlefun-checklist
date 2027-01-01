# 2026-12-31 · R2 独立复审修复候选（未完成实机验收）

Server **0.6.0-alpha.11** / Windows **0.5.0-alpha.9** / Android **0.5.0-alpha.12 (1044)**。与上一轮安全基线相比：普通定向传输不再生成公共取件凭证；在线身份恢复等限速接口验证可信代理提供的单一来源地址；注销接收者后的在途数据受保护，管理端可明确处理；注册待审批名称冲突与失效处理改进；传输重试先查询确切历史 ID，未知结果禁止自动创建新任务。Android 用户主动发送增加前台服务。保留正式签名身份、HTTPS 设备/应用/API 与管理后台要求、旧数据及现有功能。详见外层复审报告和差异文件。

**升级前须确认代理来源配置**：如果 TLS 在可信代理终止，登录、注册、恢复、公开取件等限速路由没有合法的单一来源头时返回 503，不再把所有来访者并入代理 IP 限速。仅专用可信且覆盖来访者头的代理可用：Cloudflare 专用入口使用 `HOMEDROP_CLIENT_IP_HEADER=cf-connecting-ip`；Nginx 专用入口、覆盖 XFF 时使用 `x-forwarded-for`。同时设置严格的 `HOMEDROP_TRUSTED_PROXIES` 来源范围，混合入口须统一覆盖同一头，并隔离直接 origin 访问。未验证本机桥接来源与真实代理链，不要猜测配置；直接 TLS 无需来源头。管理员登录、设备 Token 等敏感内容不走 HTTP。旧定向取件链接无法区分显式或隐式签发的，一律停止对外访问；确需取件由管理员明确重新生成。注销设备的未送达文件保持占用配额，显式管理员处理后方可清理。

# 0.6.0-alpha.10 安全复审补丁 — 2026-12-31

- 默认设备注册审批开启，新设备待审批时不可列设备、链接或上传；已有设备保留。注册尝试限速（每来源 12/15 分钟，全局 120/小时）。明确旧 `HOMEDROP_REQUIRE_DEVICE_APPROVAL=false` 仍为兼容性退出开关，生产必须核对并改为 true。
- 管理路径 `/admin` 及子路径仅 HTTPS；外网和设备/应用 API 必须 HTTPS。私网普通匿名健康检查、浏览器取件保留；HTTP 取件明文风险，敏感文件使用 HTTPS。
- `HOMEDROP_CLIENT_IP_HEADER` 缺省为空，只按直接 peer 限速。仅当专用可信入口覆盖来源头时配置 `x-forwarded-for` 或 `cf-connecting-ip`（单一 IP），绝不自动在两种头之间回退。Docker NAT 可能合并来源，必须通过防火墙/隔离确保客户端不能直接伪造可信代理头。Cloudflare 和 LAN Nginx 共用入口时优先由专用代理统一覆盖 XFF，否则留空。
- 应用/旧 PDF 上传不再持有全局 PDF 锁读请求；临时上传共享配额、磁盘余量和最多 4 个在途暂存限制（应用/旧 PDF 5 分钟，旧 multipart 30 分钟）。上传超时、超额或凭证变化不提交文件，保留原 ACK/幂等逻辑。客户端版本/签名原样保留。
- 更新前停机备份数据和 .env、保留旧镜像；不得覆盖已验证的代理范围；不自动修改用户生产设置。

## 0.6.0-alpha.9 应用删除兼容
现有 /admin/integration POST 增加 action=delete，需 confirm=yes、revision、app、confirmID（完整相同 ID）、管理员密码及 HTTPS，保留 CSRF。不存在 404，错误确认 400，密码/HTTPS 失败 403，有未确认任务/状态冲突 409。成功撤销旧凭证并解除绑定；历史仍保留。显式重新添加同一应用 ID 后须重新生成凭证，历史仍与此逻辑 ID 对应。既有客户端 API 无破坏性变动。

# R5 0.6.0-alpha.9 · 传输安全边界

- 实际 HTTP 监听入口：任何 `/api/` 路径要求真实 TLS 或严格校验后的可信 HTTPS 代理；只有无 Authorization 的 GET `/api/v1/health` 可在私人网络 HTTP 使用（公网明文拒绝）。未授权的非安全请求返回 HTTP 403，不执行设备或应用逻辑。
- 公网 HTTP 拒绝，私网浏览器普通网页取件仍可用。可信代理必须覆盖转发协议和来源头；Docker/NAT 可能隐藏真实地址，需防火墙保证 origin 不对公网开放。自 alpha.10 起私网 HTTP 管理登录直接拒绝。身份恢复及应用凭证生成、轮换、撤销要求 HTTPS。
- 应用凭证仍为 `hd_` + 64 位十六进制；Checklist Worker 同时接受原有无前缀格式，按原值发送 Bearer。端点、状态结构、数据迁移及留存规则不变。

# R5 通用应用接入 · 0.6.0-alpha.7 候选（未发布）

以下新契约替代旧 Checklist 专属命名、人工故障保护与留存管理；旧客户端仍可使用原始兼容接口。

- HTTPS + `Authorization: Bearer <application-token>`。应用 ID 格式 `[a-z][a-z0-9_-]{0,47}`，独立凭证，只能操作本应用；凭证不是设备凭证或管理员凭证。
- `GET /api/v1/apps/{app}/health`：200，applicationId、available。
- `PUT /api/v1/apps/{app}/files/{fileId}?name=<encoded filename>&category=<optional id>`：原始文件字节（最多 64 MiB）、`X-Content-SHA256`（小写十六进制）；唯一文件 ID 建议 UUID。应用、唯一 ID、文件摘要、文件名、分类必须匹配才能重放。上传成功 201；重放 200。响应 fileId、uploadId、name、size、sha256、category、uploaded=true。收到并持久保存后才确认，**不等于接收端 ACK**。
- `GET /api/v1/apps/{app}/files/{fileId}`：200 返回同样上传结果；404 不存在；401 禁用、撤销或不属于该应用；400 无效字段；409 同 ID 不同内容/元数据；413 超限；422 摘要错误/空文件；503/507/500 暂时不可用或存储、持久化错误。重试原 ID 与原字节，禁止因回执丢失生成新 ID。任何不明确回执均保留本地原件。
- `GET /api/v1/delivery?applications=1`（设备凭证）在原 feed 中添加 applications（id、name），任务 Role 为 app:<id>（迁移的 checklist 仍为 checklist），Category 可空。已配置分类路径优先，再应用默认路径；无路径不领取。不改变设备 ACK 校验，旧客户端仅得到原 Checklist/备份任务。
- 应用停用/撤销 token 不删除待传文件。未绑定及未确认任务永久保护。最终有效 ACK 时冻结 RetainUntil（默认 30 天，0 永久）；重复 ACK 不重置；到期只清内容。迁移过的旧故障保护记录继续保护。
- schema 6：首次启动扩展旧 dispatch，不轮换已有应用凭证；回滚必须保存完整新状态与文件，使用停机且配套的旧版本快照恢复，禁止旧程序直接覆盖 schema 6。
- 候选版本已分配；正式签名、发布和生产部署未执行。

# R5 0.6.0-alpha.6 / Android 0.5.0-alpha.9 / Windows 0.5.0-alpha.5

现有 health、devices/me、上传、下载及 ACK 合约不变。客户端通过成功读取及 socket 观察更新当前网络标签；同一实例的可信 LAN HTTPS 优先，HTTP 提示地址不发送 HTTPS 身份的认证或传输。明确 401 保留原身份判定，网络/TLS 故障不认定为撤权。无新增 Server API 或 schema。

# R5 0.6.0-alpha.5 三端增量

- `GET /admin/storage`：后台会话认证，`Cache-Control: no-store`；返回 used (逻辑已用含预留字节)、limit (0 表示无配额)、diskFree、available、effectiveCapacity、known、percent、warning。available = min(磁盘可用空间, 非负配额剩余)，无配额则为磁盘可用空间。有效容量为逻辑已用加有效可用，未知磁盘时 known=false，客户端不显示猜测数值。低空间（有效余量为零、占用≥90%、磁盘余量低于 64 MiB）提示。
- `POST /admin/devices/recover`：既有会话、CSRF、复核密码、确认和 HTTPS 要求不变。客户端新版后台提交 32 位随机十六进制 operation；成功后同一会话该表单 30 分钟内重复提交返回 409（内存防误重放，重启清除）。旧后台调用无 operation 保持兼容。忙时 503 / Retry-After 5，身份/上传冲突 409，持久化异常 500；脱敏审计记录阶段。
- `GET /api/v1/transfers?wait=N`：保留等待时限及原返回格式，等待时不持有全局请求门锁，每次检查重新核验有效凭证；轮换后旧凭证等待请求返回 401。
- 文件内部 ID、生命周期、角色及 ACK 协议保持不变；仅展示状态列与内容/期限列去重。无数据模型或 schema 迁移。

# 三端增量 · Server 0.6.0-alpha.4

- POST /api/v1/devices/heartbeat 沿用设备 Bearer 身份认证。JSON 可带 platform 和 presence，后者接受 online、standby、offline。空值兼容旧客户端。成功响应保留 ok、deviceId、lastSeen。未知状态返回 400，无有效身份返回 401，保存失败返回 500 并还原内存记录。
- GET /api/v1/devices 在已批准设备中返回 presence 和 online。仅 online 的布尔值为真。确认身份、待审批和在线判断各自独立。GET /api/v1/devices/me 返回本机及已配对端的状态。新客户端优先读 presence，旧服务端缺省时用原 online 字段。列表刷新失败时显示状态未知。
- GET /admin/devices/presence 使用管理会话，仅向后台提供设备状态。POST /admin/devices/revoke 需要会话、CSRF、设备 ID 和 confirm=yes。删除设备、解绑、撤销链接和令牌在一次持久化中完成。保留文件、传输和上传记录，不沿用旧身份给重新注册的设备。若删除备份目标则关闭相关计划并清除下次调度。
- 管理 Cookie hd_admin 仅用于 /admin，使用 HttpOnly 和 SameSite Strict，HTTPS 时设 Secure。服务端在每次登录时重新签发 30 天会话并撤销携带的旧会话。会话签名绑定后台认证配置。退出、过期、凭据变化分别使旧会话失效。普通访问不延长有效期。保留原可信代理配置。
- Windows 专属接收沿用 /api/v1/delivery 和现有收据合约。设备目录授权由客户端控制。普通发送、网页取件、最终回执及原有保留策略不变。下方按版本保留历史合约。

# 取件与多目标发送 · Server 0.6.0-alpha.3 / Android 0.5.0-alpha.3

首页的 POST /pickup 接受表单字段 code（四位数字，保留前导零），沿用网页可取条件和限流。旧 GET /pickup?code=、/p/、/q/ 和下载路由继续可用。取件码、取件链接不能写入日志。多目标发送复用既有单目标上传，按目标独立分配上传任务和回执，未新增批量服务器接口。仅成功的网页取件任务触发自动复制。上传完成和设备最终接收分开计算，原留存规则不变。

# 移动端增量 · Server 0.6.0-alpha.2 / Android 0.5.0-alpha.2

沿用设备、链接和传输 API。设备发件方向根据 POST 或 DELETE 的逐项结果和设备列表复核，收件方向独立。传输历史以 createdAt 和最终 receivedAt 为准。普通接收端与专属任务分别使用 createdAt 和 Created。缺失时间不推算，已保存并确认的本地任务可显示最终确认返回时刻。网页取件与设备最终确认独立。

后台文件查询仍为 GET /admin/files，from 与 to 按服务器本地日历且包含首尾。后台首页增加 Today 供日期预设使用。GET /admin/logs 仅在打开日志窗口后读取，支持 from、to、level 和 download=1。窗口保留最近 500 条维护事件，不返回完整进程输出。身份恢复结果使用单次页面、CSP nonce、禁止缓存和手动复制回退。没有增加私钥上传、后台命令执行或代注册路由。

# Android R5 0.5.0-alpha.1 对接说明

使用下列 Server 0.6.0-alpha.1 现有接口。Android 没有新增服务端路由。身份与传输请求禁用重定向，专属任务和恢复仅走已配置的 HTTPS 地址，设备令牌只放 Authorization。

| 操作 | 协议和客户端判断 |
|---|---|
| 注册与审批 | POST /api/v1/devices/register 传 name、platform。先保存 token 与 deviceId，再用 GET /api/v1/devices/me 确认。pendingApproval 为真时不取文件。409 提示改名，401/403 保留旧身份。 |
| 改名与恢复 | PATCH /api/v1/devices/me 传 name。管理员轮换后私下导入 64 位十六进制凭证，查询 me 并核对原 deviceId。 |
| 方向链接 | GET /api/v1/devices 读 linked、linkedToMe 和 isSelf。批量操作逐台 POST 或 DELETE /api/v1/devices/{deviceId}/link，失败项可重试。 |
| 普通发送 | POST /api/v1/uploads 锁定目标，GET 上传编号查 received，PUT 分块携 offset。先记摘要再 POST finish，回包丢失沿用原编号和摘要。等待 completed，不把上传成功或下载开始显示为保存完成。 |
| 普通接收 | GET /api/v1/transfers 及 /api/v1/transfers/{id}/download，持久写入、读回校验后 POST /api/v1/transfers/{id}/complete。确认 status 为 completed。 |
| 专属接收 | GET /api/v1/delivery 读 checklist、backup、backupKeep、jobs。校验任务大写字段、Target、Attempt、State。目录可用时 GET /api/v1/delivery/{ID}/file 携 X-Destination-Ready，保留 X-Receipt 并核验 X-Content-SHA256。POST 同编号 receipt 传 result、receipt、sha256。只在 state 为 delivered 时标记完成。 |
| 更新 | GET /api/v1/updates/android 及其 /download。要求版本上升、长度与摘要正确、包名和证书匹配，安装由用户确认。 |

无效授权、目录不可写、校验失败时不发成功确认。服务端角色变化由刷新或下次轮询生效。已领取在途任务的复核由管理员处理。

# R5 Server 0.6.0-alpha.1 接口增量

下文旧版契约中与本节冲突的部分以本节为准。新增协议的字段、状态、错误重试、绑定切换、授权及保存规则见 [接收端与 Checklist 交接](Lotus-HomeDrop-R5-Client-Handover.md)。

| 使用方 | HTTP 路由 | 实际行为 |
|---|---|---|
| 设备 | POST /api/v1/devices/register、PATCH /api/v1/devices/me | 名称去两端空格，大小写不敏感。冲突返回 409 和 device_name_conflict。仅客户端提交名称 |
| 旧设备 | POST /api/v1/devices/pairing、claim | 审批模式拒绝新旧式配对请求。保留既有身份。待审批可查询 me，不能收发 |
| 管理员 | POST /admin/devices/approval、revoke、recover、rename | 审批、拒绝、注销、HTTPS 复验后轮换。旧后台改名固定 410。忙时恢复 503 |
| 管理员 | GET /admin/files | q、status、kind、source、deviceq、from、to、page。按当地日期两端包含，时间及 ID 倒序，每页 20 条 |
| 管理员 | GET /admin/maintenance、logs、config | 维护状态与清理预览、时间级别过滤日志、脱敏配置。POST /admin/cleanup 需要预览 revision 和 confirm=yes |
| 管理员 | GET 或 POST /admin/integration | 每次请求读取最新 revision。写入需 confirm=yes。action 取 bind、rules、rotate、revoke、fault、resume、reconcile、redispatch、resend。应用凭证操作需 HTTPS 和密码 |
| 管理员 | GET 或 POST /admin/backup | 查询历史、计划和密钥指纹。保存需 revision、confirm=yes、device、enabled、clock、zone、day、keep。day -1 每天，0 到 6 为星期日到星期六，keep 1 至 100。action=run 手工触发 |
| 管理员 | POST /admin/backup/preview | 只读前 16 KiB 识别密文头。私钥不传入 HTTP |
| 管理员 | POST /admin/updates/import/{platform} | android 或 windows。multipart 重复 files 字段。校验后返回 batch、version、sha256。30 分钟内同会话带 ?publish=批次 再次核验发布，409 拒绝回退及不一致 |
| 设备 | GET /api/v1/updates/{platform} 与子路径 /download | 保留原格式及 Range，缺少可信版本不提供有效更新。服务端不强制安装 |
| 应用 | PUT 或 GET /api/v1/checklist/tasks/{task} | 仅 HTTPS，单独应用 Bearer，原键与摘要去重。201 表示服务器接收 |
| 设备 | GET /api/v1/delivery、GET /api/v1/delivery/{id}/file、POST /api/v1/delivery/{id}/receipt | 仅 HTTPS，按角色与当前绑定授权，无本地目录字段，最终确认基于设备回执 |

管理端写请求需有效会话及 X-CSRF-Token 或表单 csrf。配置变更发生冲突时取最新状态并重新核对。所有管理操作都应仅对受保护的 HTTPS 管理网络开放。

## 兼容接口原文

# HomeDrop Server API 契约

本文依据当前 `server/cmd/server` 路由与测试整理。API 前缀为 `/api/v1`；JSON 响应由服务端设置 `Cache-Control: no-store`。除特别注明外，受保护接口需要：

```http
Authorization: Bearer <device-token>
```

错误状态码和字段以当前处理器为准；不要将本文件中的接口说明视为超出当前实现的承诺。

## 1. 健康检查

### `GET /api/v1/health`

公开接口。返回 `status`、`service`、`version`、UTC `timestamp`、`instanceId` 和配置的 `lanUrl`。

## 2. 设备与配对

### `POST /api/v1/devices/pairing`

公开创建配对流程。请求：

```json
{ "name": "Windows PC", "platform": "windows" }
```

`platform` 可选，支持 `android`、`windows`、`linux`、`macos`；缺省或无法识别时记录为 `unknown`。成功返回 HTTP 201，包含 6 位配对码、设备 Bearer Token、`expiresIn: 300`、设备名称和 `deviceId`。配对码有效期 5 分钟，只能认领一次。

### `POST /api/v1/devices/claim`

公开认领配对码。请求：

```json
{ "code": "123456", "name": "Android", "platform": "android" }
```

成功返回 HTTP 201，包含新设备 Token、设备 ID、配对对象名称和设备 ID。无效、过期或已使用的配对码返回 400。

### `GET /api/v1/devices/me`

受保护。返回当前设备的名称、状态、设备 ID、平台、创建时间及 `paired`；已配对时附带 `peer`，其中包含对端名称、设备 ID、在线状态和可用的 `lastSeen`。

### `PATCH /api/v1/devices/me`

受保护。请求 `{ "name": "New device name" }`，更新当前设备名称，返回 `deviceId`、`name` 和 `platform`。名称不能为空。

### `GET /api/v1/devices`

受保护。返回当前 Server 注册设备列表 `{ count, items }`。设备字段包括 `deviceId`、`name`、`platform`、`createdAt`、`online`、`isSelf`，以及有活动记录时的 `lastSeen`。在线判断基于最近活动时间和 90 秒窗口。Android 和 Windows 的多设备页面使用此接口展示设备统计与设备列表；客户端刷新不会改变服务端设备注册关系。

### `POST /api/v1/devices/heartbeat`

受保护。可提交 `{ "platform": "android" }`；空请求体仍可用于心跳。更新并持久化当前设备的 UTC `lastSeen`，有效平台值同时更新设备平台。返回 `{ ok, deviceId, lastSeen }`。

## 3. 分块上传

### `POST /api/v1/uploads`

受保护。创建上传会话：

```json
{ "name": "archive.zip", "size": 123456, "target": "device", "pickup": true }
```

- `target`：`device`（默认）或 `web`。
- `device` 目标要求当前设备已有配对对象，否则返回 409。
- `web` 目标无需配对，并自动启用网页取件。
- `pickup: true` 可为设备传输额外生成网页取件入口。
- 存储容量不足返回 507，响应包含 `code: "storage_full"`、`limit` 和 `used`。

成功返回 HTTP 201：`{ id, chunkSize, received: 0, size }`。

### `GET /api/v1/uploads/{id}`

受保护且仅上传创建者可访问。返回上传 ID、声明大小、当前已接收字节数和分块大小，用于恢复上传。

### `PUT /api/v1/uploads/{id}?offset=N`

受保护且仅上传创建者可访问。请求体为原始二进制分块。offset 必须等于当前已接收字节数；不匹配返回 409 和当前 `received`。超出声明文件大小返回 413。失败分块会回滚，不留下无法续传的部分数据。

### `POST /api/v1/uploads/{id}/finish`

受保护且仅上传创建者可完成。请求可带 `{ "sha256": "<hex>" }`；服务端总是计算 SHA-256，若提供值则必须匹配，不匹配返回 422 并丢弃上传。成功返回 HTTP 201 和传输视图；若首次成功但响应丢失，重复 finish 可返回 HTTP 200 的既有结果。

### `DELETE /api/v1/uploads/{id}`

受保护且仅上传创建者可取消。成功返回 `{ "status": "aborted" }`。

## 4. 传输与文件

### `GET /api/v1/transfers`

受保护。接收设备收件箱，返回 `{ items }`。支持 `?wait=N` 长轮询，N 最大 55 秒；无待接收项目时返回空列表。

### `GET /api/v1/transfers/{id}/download`

受保护，仅目标接收设备可下载待接收文件。支持 HTTP Range；响应包含 `X-HomeDrop-SHA256` 和 UTF-8 文件名。

### `POST /api/v1/transfers/{id}/complete`

受保护，仅目标接收设备可确认。请求必须包含 `{ "sha256": "<64 hex chars>" }`。服务端校验客户端摘要及存储文件摘要后将状态改为 `completed` 并立即删除文件内容。摘要不匹配返回 422。

### `GET /api/v1/transfers/sent`

受保护。返回当前设备最近最多 100 条发送记录，按创建时间倒序。记录状态包括 `pending`、`completed`、`expired`、`removed`，并可能包含取件码及网页下载信息。

### 兼容接口

- `POST /api/v1/files`：受保护的旧式 multipart 上传，文件字段名为 `file`；仅用于已有兼容路径，当前客户端主要使用分块上传。
- `GET /api/v1/files/{id}`：受保护的兼容下载接口，仅发送方或接收方可访问待处理文件。

## 5. 二维码与网页取件

### `GET /api/v1/qr?data=...&size=512`

受保护。返回 PNG。data 必填且最多 512 字节；size 默认 512，接受 128–1024 范围内的值。

公开网页入口：
- `GET /`：网页取件首页。
- `GET /pickup?code=1234`：规范化取件码并重定向到取件页。
- `GET /p/{code}`、`GET /p/{code}/download`：使用 4 位取件码查看和下载。
- `GET /q/{token}`、`GET /q/{token}/download`：使用 QR Token 查看和下载。

取件入口有失败速率限制；首次完整网页下载开始后，文件保留时间会缩短（默认最多 24 小时）。下载支持 Range，以便中断后续传。

## 6. 客户端更新

所有更新 API 均需要设备 Bearer Token。

- `GET /api/v1/updates/android`：返回 Android 更新元数据；无可用 APK 时返回 `{ "available": false }`。
- `GET /api/v1/updates/android/download`：下载缓存的 APK。
- `GET /api/v1/updates/windows?current_version=...`：返回 Tauri updater 元数据；无更新时返回 HTTP 204。
- `GET /api/v1/updates/windows/download`：下载缓存的 Windows 安装包。

Server 从私有 GitHub Release 读取以下固定资产名：`homedrop-android.apk`、`homedrop-android.json`、`homedrop-windows-setup.exe`、`homedrop-windows-setup.exe.sig`、`homedrop-windows.json`。Windows 更新需要签名文件。客户端不应直接接收 GitHub PAT 或私有资产 URL。

## 7. 管理后台

管理后台不是设备 API，使用独立管理员会话：
- `GET /admin`：登录页或后台。
- `POST /admin/login`、`POST /admin/logout`：登录和退出。
- 已登录后可访问管理页面表单动作，包括文件清理、传输删除、设备注销和 Release 同步。所有修改动作均要求会话及 CSRF 值。
- “设备管理”页面从现有设备状态数据展示全部设备数、在线设备数、逐设备在线/离线状态及最后在线时间；在线状态沿用 Server 90 秒活动窗口。此处是 HTML 管理页面展示，不是新增公开 API。
- 未设置有效的 `HOMEDROP_ADMIN_PASSWORD`（至少 8 字符）时后台禁用。

## 8. 通用约定与限制

- API JSON 不缓存；设备认证失败返回 401。
- ID 不是授权凭据；所有设备文件接口都必须验证 Bearer Token 和资源归属。
- 默认分块大小 8 MiB、最大存储 20 GiB、待接收文件 14 天、记录保留 30 天、取件码 24 小时。可通过 Server 环境变量调整，具体见 `server/cmd/server/config.go`。
- 不要在客户端日志、错误信息或文档中输出 Token、密码或签名私钥。
- 旧 Alpha 0.2 文档中的“内存凭据、无续传、无设备注册表”等限制已不适用于当前实现。


## Transfer history and retained-file sharing (Universal Device Delivery 1.0 development)

- `GET /api/v1/transfers/sent`: authenticated sender history backed by the persistent transfer ledger. Responses include status, pickup credentials while valid, payload availability, and `retainUntil` for delivered universal-device files.
- `GET /api/v1/transfers/received`: authenticated recipient history backed by the same ledger.
- `POST /api/v1/transfers/{id}/pickup`: only the original sender may re-issue pickup credentials for a completed universal-device transfer while its payload remains within the original 24-hour retention window. Re-issuing credentials does not extend payload retention.
- Browser pickup through `/p/{code}` or `/q/{token}` can retrieve a completed universal-device payload only until `EndedAt + 24h`. Legacy web-pickup lifecycle remains separate.


## Direct device registration and logical links

- `POST /api/v1/devices/register` accepts a device name and platform and returns a new bearer token and stable device ID. It does not create or require a one-time pairing code.
- Authenticated clients discover registered devices through `GET /api/v1/devices`, create a directional logical link with `POST /api/v1/devices/{deviceId}/link`, and remove it with `DELETE`.
- Current Android and Windows clients use direct registration. Legacy `/devices/pairing` and `/devices/claim` remain available for compatibility with older app versions.

## R5 初始化身份状态（Server 0.6.0-alpha.4 原协议，未新增 API）

- GET /api/v1/health：使用版本和 instanceId 检查可达性，不代表设备已授权。
- POST /api/v1/devices/register：成功为 201、返回 token、deviceId，审批策略可返回 pendingApproval=true；客户端保存当前设备凭证，不重复申请。
- GET /api/v1/devices/me：真实设备返回 200、deviceId、name；pendingApproval=true 表示待审批，批准后该字段可能省略。客户端核对稳定 ID，凭证当前有效且已批准才开放业务。
- 拒绝待审批申请、注销已批准设备、旋转旧凭证和不识别的凭证都可能返回 HTTP 401 与 JSON {"error":"unauthorized"}。服务端当前无独立拒绝原因字段，客户端只依据上次已验证状态说明“未通过或凭证已失效”“已失效”，未知历史显示“设备凭证无效或未获授权”。
- DNS、超时、TLS、网络错误、代理错误、非此结构的 401/403 或无效响应，均不视为明确撤权；客户端不得删除凭证或自动新注册。后续重新验证。
- 与注册授权无关的接收目录独立配置并核查实际可写性；未同时满足两项，不启动正常传输或发送成功 ACK。无需改变 Server 文件生命周期、任务与存储结构。
