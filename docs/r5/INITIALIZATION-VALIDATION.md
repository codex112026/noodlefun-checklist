# HomeDrop R5 · 初始化及状态提示优化验收报告

2026-12-30 · 候选交付。三个产品对应同一份业务源码，尚未实机验收或正式发布。

## 1. 基准及保护

- 本地分支 feature/windows-r5，R4 恢复检查点 cca8a054af6b9f46625e8ee46550f0832aba6954。基于用户保存的最新 R4 ZIP，而非过时的 main。当前工作区无 Git remote，未核实可能存在的远端后续变更；未作任何远端写入。
- R4 A 外部 SHA-256 匹配：d2c7354c2891dfe0d73817ee3a5fbdb957502c1f8fe3f66a1ec6193809af4a25。R4 B 实际 f2e2797ed2ccc117832bc80982fadff017b0b3fee7e68ee01e47f6ca6b314535，与原随附清单 2bc680a4293d4ee01d834c5e892875de82e55b92365682916bb8af07552e1e6f 不同。两者各自 ZIP 完整性及三端内部源清单通过，但存在客户端源码差异，不可作为二者完全一致的依据。
- 以摘要吻合的 A 恢复业务源码，B 保留正式工作流和部署配置，合入 B 额外的 Android 上传所属身份保护。保全 1038 台账，不覆盖历史分配；候选 1039 适用两版及本地。正式版本签名前由所有者确认不存在更新的同签名版本。
- Server 0.6.0-alpha.4 的每个源码文件摘要与 R4 基准一致，没有数据库迁移、现网配置修改或业务逻辑变化。Server Linux amd64 和 arm64 程序沿用 R4 A 已校验文件，重新核对 SHA-256，不重复构建已冻结部分。
- 先前已授权的三端优化继续保留：状态/心跳、30 天会话、注销安全、分享发送、默认目录、背景接收、打开文件/目录、托盘、移动 UI、文件分发和清理。未启动 Checklist App 开发；文档故障保护仍延期。

## 2. 实际功能核对

| 流程 | Android | Windows | 验证 |
|---|---|---|---|
| 首次及条件失效 | 统一 SetupOnly，主题、注册/恢复/服务器配置、路径选择 | 统一 setup 卡片、状态、状态刷新/配置/恢复/选目录 | Compose 界面测试、前端编译；Windows 实机待测 |
| 任意完成顺序、自动启用 | 只有当前 me 授权和目录可用才开放 | initializationReady + businessAllowed | Kotlin/TS 状态组合测试 |
| 已提交注册 | 待审批提示 | 同一文案 | 真实 Server API、状态测试 |
| 拒绝申请 | 待审批后的通用 401：“设备授权未通过或凭证已失效” | 同左 | 真实 Server API；无单独的拒绝码 |
| 已注册后失权 | 已成功核实的身份收到真实 401：“设备授权已失效” | 同左 | 真实 Server 通过批准后注销；未知历史单独提示 |
| 服务器不可达 | 保留凭证及稳定 ID，不自动新建身份 | 保留凭证及缓存证据，不误报注销 | 状态测试；断网及真机恢复待验 |
| 缺目录/无效 | 实际写入/授权检查；保留设置入口 | 原生写入/路径校验；恢复后自动开放 | Kotlin Provider、Rust 安全测试、状态测试 |
| 角色目录 | 保留已有默认路径逻辑及独立授权 | 保留默认路径、目录安全及专属授权 | 相关既有回归；真实系统授权待验 |
| 发送接收 | 保全现有发送规则、后台、可靠回执、失败重试 | 保全发送/回执、后台及托盘 | Android 真实 TLS 测试、Rust 本地 Go API 测试 |

注意：Server 对拒绝、注销、令牌轮换等共用 401 JSON。无历史认证时不能断言被拒绝或注销。网络/代理错误不代表撤销授权。目录条件不足只阻止业务，不阻止完成设置。未重设计已验收界面。

## 3. 自动化与编译证据

| 测试 | 结果 | 说明 |
|---|---|---|
| Go 全套 + Race Detector | 66 PASS（两次） | 真实 Minisign/Android APK 验证、设备与接收、清理等；-race 无报告；Server 源码不变 |
| 真实 Server 身份契约 | PASS | 临时副本新增测试验证待审批→拒绝、待审批→批准→注销、稳定 ID、两种 401 完全相同 |
| Android Gradle Debug/Kotlin | PASS | 生成预览 APK，com.lotus.homedrop.preview / 0.5.0-alpha.7 / 1039 |
| Android JVM/Compose/Robolectric | 40 PASS / 0 fail / 0 skip | Compose 9、初始化 3、MobileUi 4、Provider 8、R5Test 10、SendBatch 6；5 项需要真实本地 TLS 的测试实际执行 |
| Android Lint | PASS | No issues found |
| Android APK | PASS（预览签名） | apksigner 验证有效独立调试证书；正式证书保持锁定，未签正式包 |
| Windows TypeScript / Vite | PASS | 生产前端；原生测试 EXE 内置最新 JS 资源 |
| Windows Node | 10 PASS / 0 fail / 0 skip | 含两项初始化排序、错误状态、证据解析等 |
| Windows Rust 核心 | 29 PASS / 0 fail / 0 skip | 本地真实 Go API 发送/接收联调；非 Windows 原生 UI |
| Windows x64 MinGW | PASS | custom-protocol 编译，生成 x64 PE GUI EXE + DLL，仅测试用途，非 NSIS 正式安装包 |
| Windows 浏览器/原生实机 | NOT TESTED | 此环境 Chromium 程序缺失，安装未完成；Windows WebView2、托盘及原生目录授权需实机 |
| Server Docker TAR | NOT BUILT | 此环境无 Docker；保留 Server Docker、Compose、离线导出能力及已核验两架构 Linux 程序 |
| 手动工作流、本地预检 | PASS | 21 项策略/清单/台账测试；A 不需仓库 Secrets；B 原正式签名且发布须额外授权 |
| 正式签名、Actions、发布、生产部署 | NOT RUN | 无正式签名密钥，不触发 Actions；不修改 main，不合并 PR，不推送 |

首次回归中旧的 Compose 渲染 fixture 与发送集成 fixture 没有经过新增的身份状态门槛，出现断言失败；修正测试以使用实际 me 验证或测试专用渲染状态后完整重测，40/40。未修改生产权限检查来迎合测试。

## 4. 复现及后续验收

- 根目录运行 python3 -B tools/ci/test_p0.py；A/B 分别预检四种构建目标。Go 运行 go test -race -count=1 -v ./...；身份专项运行 bash tools/ci/initialization-contract-test.sh（临时副本）。
- Android 从根目录运行 bash tools/ci/android-test.sh，需 Go、Android SDK、JDK、Gradle。它使用临时 TLS 证书而非真实服务；本次云端使用缓存 SDK 及 Robolectric 依赖，实际运行完整测试。
- Windows：windows 目录 npm ci、npm run build、node --test tests/*.test.mjs。根目录 python3 tools/ci/windows-core-test.py。原生 Windows 运行 custom-protocol 测试安装、WebView2 等项目仍需用户验证。
- 详细实机操作见 docs/r5/DEVICE-ACCEPTANCE.md，先用隔离服务和测试身份。备份原数据，正式包不应因预览签名不匹配而卸载或清除凭证。不得将预览 APK 或未签名 EXE 导入生产更新源。
- A/B 完整产品、SHA-256、逐文件比较以及真实日志随 ZIP；仅工作流与默认 Compose 允许有差异。两端同版本；不包含私钥、Keystore、密码或实际 Token。正式发布需独立授权。
