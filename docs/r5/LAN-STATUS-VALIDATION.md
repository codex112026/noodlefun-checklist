# R5 三端连接补充与文件管理精简验收报告 · 2026-12-30
## 基线及范围
- 继续本地 feature/windows-r5，起点 07da4a5d672e5912a4b334c3d1bc83dadce98256。保全上一统一包的源码历史及已有修复；只改本次指定连接、显示、删除按钮、测试、版本和部署说明。无数据结构调整。无 Checklist 业务改动；无远端写入、Actions、发布或生产部署。
- Server 0.6.0-alpha.6；Android 0.5.0-alpha.9 / 1041（前次候选 1040 保留，原证书及 applicationId 未改变）；Windows 0.5.0-alpha.5。分支历史和校验清单随包。1041 是本轮未发放候选，本轮内部只更新了最终文档绑定的摘要，既有 1033–1040 台账不变。
- Server 仅将文件管理里 payload 删除按钮从「删除内容」改为「删除」；删除历史仍显示「删除记录」。原确认提示、权限、保留和删除策略不变，内容/期限与状态去重沿用上一检查点。

## 问题定位及修复
| 条目 | 结论 |
|---|---|
| Android/Windows 不接受内网 HTTP 地址 | 两端都有 HTTPS canonical 禁止 HTTP LAN 降级的策略。该安全约束正确，但此前表单错误地把合法的私网 HTTP origin 与可用于认证传输的地址混为一谈。 |
| HTTP 记录 | 合法 HTTP 内网地址可保存；明确提示未启用安全内网传输；HTTPS 身份不向该地址发送 Token 或文件。支持 Server 通过原可信地址声明 HTTPS LAN 候选，或手工配置可用的可信 HTTPS 内网。 |
| 真实状态 | Android OkHttp 的真实连接 socket/直连代理类型与 Windows ureq remote_addr 支撑最近一次有效 identity/health 读取的实际 URL。身份与网络状态分离；失败清空实际地址。不是单纯根据 LAN 配置或后台快照。 |
| 路由与完整性 | 同一实例检查及 TLS 校验保留。真实 LAN 读取失败，短暂回退原地址；后续正常重探。只自动回退只读验证，不重发非幂等业务。现有任务、已知分块会话、文件摘要及最终 ACK 契约不变。 |
| 可用内网方案 | deploy/LAN-HTTPS.md 与 lan-nginx.conf.example。HTTP origin 192.168.100.1:8789 保持，内网增加可信 HTTPS 域名入口需要管理员真实配置和验证。没有任何自动部署。 |

## 真实测试
| 检查 | 结果 | 证据 |
|---|---|---|
| Go 单测与 Race | PASS，70 项，含备份工具、安全及数据路径 | go-race.log |
| Server Linux amd64 / arm64 | PASS，实际编译，ELF | server-build.log、product-formats.log |
| Server 管理 UI | PASS，真实 Go 服务、实际传输与 ACK，320/390/768/1366 宽度；验证「删除」和内容/期限、不显示文件 ID，仍可使用 ID 搜索 | browser-server.log、测试脚本和截图 |
| Android Gradle Debug、JNI/Compose/Kotlin、Robolectric、Lint | PASS，42 项、0 跳过；真实 Go TLS fixture，检查相同/不同实例、HTTPS URL、HTTP hint、错误回退断连、真实 socket | android-verified.log、android-test-counts.txt、android-live-fixture.log、android-lint.txt |
| Android 本地 APK | PASS，仅独立 .preview 调试应用，aapt2 与 apksigner 验证 | Android APK、JSON、certs/badging |
| Windows Node / TypeScript / Vite | PASS，10 项 | windows-ui.log |
| Windows Rust 核心及真实 Go 文件传输 | PASS，32 项；缓存 LAN 失效回退，HTTP hint 监听器确认零请求，公网/私网 IP 分类 | windows-core.log |
| Windows x64 交叉链接 | PASS，开发 EXE + WebView2Loader.dll；不是签名安装器 | windows-cross.log、product-formats.log |
| Windows Chromium 界面 | PASS，实际 Go API + 测试 IPC 适配层，HTTP 地址保存、模拟 native route observations 的内外网/未连接呈现、初始化/身份/目录回归 | browser-windows.log、脚本 |
| 构建隔离 | PASS，21 项静态测试，副号手动触发、台账和密钥隔离 | ci.log |
| 真公网公网地址、真实局域网 TLS 反代、Cloudflare Tunnel、VPN 网络切换、跨端真实传输中断恢复 | NOT TESTED；本地 loopback 模拟端点均为私网，未假装公网实测。需用户实际部署可信 LAN HTTPS，手机和 Windows 上验收。 |
| Android 原生手机 UI、Windows 原生 WebView2、Explorer OLE、签名更新、Docker TAR、Actions、正式发布/生产部署 | NOT TESTED。Windows core/Robolectric/Chromium 的通过不等同于实机验收。 |

## 注意
- Android 1041 预览 APK 的证书 SHA256 为 2857abcf2d6d07ebe7a26a2b78c49e944b6bf194e2e67af43e5a656a822f20b7；1040 预览为 68e5f96773c63642af62a719ac5e886ddbf468b8e6978decfdd95b5f93ef6297。不同签名，不能覆盖旧预览；勿卸载或清除原数据。请使用隔离测试设备/用户配置，或等正式签名。副账号新构建依然可能产生不同调试证书。正式签名身份未更改。
- 源码采用同一主地址与台账，现有数据库 schema 5 不变。回滚可使用原镜像和原客户端，按既有备份与版本签名约束操作；任何真实升级先备份。
- 当前不发布 B ZIP，保留主仓库历史构建能力说明供之后使用；副号只交付一个 ZIP。
