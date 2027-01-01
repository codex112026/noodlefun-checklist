> R5 当前入口见 [构建与验证](../BUILD-VERIFICATION.md)、[接口增量](API-CONTRACT.md) 和 [恢复手册](r5/RECOVERY.md)。下列旧版构建、发布和密钥指令仅供历史追溯。

# HomeDrop 当前版本验收清单

适用源码基线：Android 0.4.5-alpha、Windows 0.4.5-alpha、Server 0.5.2-alpha。此清单是验收项目，不表示所有条目已在本次 DOCS-1.0 文档任务中执行。执行后应填写日期、环境、结果和证据。

## 1. Server 自动化检查

- [ ] 在 `server/` 执行 `go test ./...`。
- [ ] 执行 `go test -race ./...`。
- [ ] 执行 `go vet ./...`。
- [ ] `GET /api/v1/health` 返回服务状态、版本和实例信息。
- [ ] 配对创建、一次性认领、过期码和无效码行为符合 API 契约。
- [ ] 设备身份、重命名、设备列表、平台元数据和心跳持久化通过测试。
- [ ] 设备列表在线判断同时考虑当前服务活动时间和持久化的 `lastSeen`；在线窗口为 90 秒。
- [ ] 管理后台设备管理页显示设备总数、在线数量、逐设备状态及最后在线时间；在线和离线测试覆盖通过。
- [ ] 未授权设备不能读取或操作其他设备的上传会话和传输文件。
- [ ] 分块上传可续传；offset 不匹配、超限分块和错误 SHA-256 均被正确拒绝。
- [ ] 接收端 Range 下载、SHA-256 确认和确认后删除文件内容符合预期。
- [ ] 待接收过期、发送记录保留、孤立文件及超过 24 小时的未完成上传清理符合配置。
- [ ] 网页取件码 / QR Token 下载、Range 续传和失败限速符合预期。
- [ ] 存储容量限制返回 507 和 `storage_full` 信息。
- [ ] 管理后台未配置密码时禁用；登录限速、会话 Cookie、CSRF、文件删除和设备注销符合预期。
- [ ] 私有 Release 同步失败不会泄漏 PAT；客户端更新 API 要求设备认证，Windows 安装包带签名。

## 2. Android 客户端

- [ ] 使用 JDK 17、Android SDK 35 构建 Debug APK。
- [ ] 安装包 ID 为 `com.lotus.homedrop`，最低系统版本为 Android 8.0（API 26）。
- [ ] 首次配对和认领配对码成功；设备名称、设备 ID 和对端信息显示正确。
- [ ] Android Sharesheet / Open With 能将支持的文件交给 HomeDrop。
- [ ] 文件发送支持分块上传、失败后续传和 SHA-256 校验。
- [ ] 接收服务能获取待接收文件，完成后向 Server 确认。
- [ ] Devices 页面能显示设备总数、在线数量、名称、平台、设备 ID、在线/离线状态和最后在线时间。
- [ ] Devices 页面手动刷新和前台约 30 秒刷新正常；网络错误有可见反馈。
- [ ] 网页取件二维码/取件码可用；下载后发送端状态正确。
- [ ] 应用前台时心跳正常；启用前台接收服务后后台心跳正常；关闭服务后按 90 秒窗口转为离线。
- [ ] 更新检查、下载和正式签名 APK 安装行为符合预期。
- [ ] 正式 Release 构建缺少固定 keystore 时应失败，不得回退到 Debug 签名。

## 3. Windows 客户端

- [ ] 使用 Node.js 22、Rust stable、WebView2 构建前端和 Tauri 安装包。
- [ ] 配对、认领、设备身份显示和设备 Token 安全存储正常。
- [ ] 托盘常驻、窗口隐藏后接收循环仍正常工作。
- [ ] 文件发送、接收、续传、状态同步和网页取件入口正常。
- [ ] 多设备面板能显示设备总数、在线数量、名称、平台、设备 ID、在线/离线状态和最后在线时间。
- [ ] 多设备面板刷新及约 30 秒轮询正常；网络错误有可见反馈。
- [ ] Windows 托盘常驻期间约每 35 秒发送心跳；退出进程后按 90 秒窗口转为离线。
- [ ] 更新检查返回 Tauri updater 格式；安装包签名校验成功后才允许更新。
- [ ] 不存在于仓库中的 updater 私钥不得被打包或提交。

## 4. 跨设备与部署验收

- [ ] Android 与 Windows 完成一对一配对，双方看到一致的设备名称和设备 ID。
- [ ] Android 和 Windows 多设备列表对同一 Server 注册设备集合显示一致；设备增删后刷新结果一致。
- [ ] 两端在线/离线状态在心跳、网络中断、恢复和 Server 重启后符合预期。
- [ ] 小文件、大文件、中文文件名、空格文件名和目录 ZIP 发送/接收正常。
- [ ] 接收端确认后，Server 删除文件内容；发送端仍在记录保留期内看到完成状态。
- [ ] 网页取件可在无客户端设备上完成下载；首次下载后保留窗口和过期行为符合配置。
- [ ] Cloudflare / HTTPS 路径只承担 API 与控制请求；按当前部署策略验证文件传输路径，不将历史规划当作已实现功能。
- [ ] 部署升级前备份数据目录；核对端口、容器名、镜像标签、环境变量、持久化卷和回滚方案。
- [ ] 验证生产配置未暴露 PAT、管理员密码、设备 Token、Android keystore 或 updater 私钥。

## 5. 本次验收记录

| 日期 | 组件 / 范围 | 环境 | 结果 | 证据 / Commit |
|---|---|---|---|---|
| 待执行 | DOCS-1.0 文档同步 | GitHub 文档分支 | 待记录 | 待填写 |

**状态说明：** 文档中的版本号来自当前源码快照。未实际执行的构建、测试、设备联调和生产部署项目必须保持未勾选；不得把计划验收写成已通过。


## Transfer history and retained-file sharing acceptance

- Sender history survives client restart and is restored from the Server transfer ledger.
- Recipient history is visible on both clients from the Server transfer ledger, including completed deliveries.
- The original sender can re-issue a pickup code and QR for a delivered universal-device file while its original 24-hour retention window is active.
- A re-issued pickup credential permits browser download but does not extend the payload retention deadline.
- After the 24-hour retention deadline, payload bytes are removed, the admin view reports no retained payload, and re-issue is rejected.
- Admin file management clearly distinguishes pending payloads, delivered payloads retained on Server, and completed records whose payload retention has ended.


## Direct registration and reliable target selection acceptance

- A new Android or Windows installation registers itself without displaying, creating, or entering a six-digit pairing code.
- The Server returns a device token and ID; the device appears in the global directory.
- Linking a device is confirmed by a fresh Server directory response before the client saves it as the selected target.
- Before device-target upload, clients refresh the Server directory and verify that the exact selected device remains linked.
- Online and offline linked devices can both be selected; offline transfers remain queued by the Server.
