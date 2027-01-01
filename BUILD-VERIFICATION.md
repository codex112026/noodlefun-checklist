# 2026-12-31 · R2 独立复审修复候选（未完成实机验收）

Server **0.6.0-alpha.11** / Windows **0.5.0-alpha.9** / Android **0.5.0-alpha.12 (1044)**。与上一轮安全基线相比：普通定向传输不再生成公共取件凭证；在线身份恢复等限速接口验证可信代理提供的单一来源地址；注销接收者后的在途数据受保护，管理端可明确处理；注册待审批名称冲突与失效处理改进；传输重试先查询确切历史 ID，未知结果禁止自动创建新任务。Android 用户主动发送增加前台服务。保留正式签名身份、HTTPS 设备/应用/API 与管理后台要求、旧数据及现有功能。详见外层复审报告和差异文件。

**升级前须确认代理来源配置**：如果 TLS 在可信代理终止，登录、注册、恢复、公开取件等限速路由没有合法的单一来源头时返回 503，不再把所有来访者并入代理 IP 限速。仅专用可信且覆盖来访者头的代理可用：Cloudflare 专用入口使用 `HOMEDROP_CLIENT_IP_HEADER=cf-connecting-ip`；Nginx 专用入口、覆盖 XFF 时使用 `x-forwarded-for`。同时设置严格的 `HOMEDROP_TRUSTED_PROXIES` 来源范围，混合入口须统一覆盖同一头，并隔离直接 origin 访问。未验证本机桥接来源与真实代理链，不要猜测配置；直接 TLS 无需来源头。管理员登录、设备 Token 等敏感内容不走 HTTP。旧定向取件链接无法区分显式或隐式签发的，一律停止对外访问；确需取件由管理员明确重新生成。注销设备的未送达文件保持占用配额，显式管理员处理后方可清理。

# 0.6.0-alpha.10 安全复审补丁 — 2026-12-31

- 默认设备注册审批开启，新设备待审批时不可列设备、链接或上传；已有设备保留。注册尝试限速（每来源 12/15 分钟，全局 120/小时）。明确旧 `HOMEDROP_REQUIRE_DEVICE_APPROVAL=false` 仍为兼容性退出开关，生产必须核对并改为 true。
- 管理路径 `/admin` 及子路径仅 HTTPS；外网和设备/应用 API 必须 HTTPS。私网普通匿名健康检查、浏览器取件保留；HTTP 取件明文风险，敏感文件使用 HTTPS。
- `HOMEDROP_CLIENT_IP_HEADER` 缺省为空，只按直接 peer 限速。仅当专用可信入口覆盖来源头时配置 `x-forwarded-for` 或 `cf-connecting-ip`（单一 IP），绝不自动在两种头之间回退。Docker NAT 可能合并来源，必须通过防火墙/隔离确保客户端不能直接伪造可信代理头。Cloudflare 和 LAN Nginx 共用入口时优先由专用代理统一覆盖 XFF，否则留空。
- 应用/旧 PDF 上传不再持有全局 PDF 锁读请求；临时上传共享配额、磁盘余量和最多 4 个在途暂存限制（应用/旧 PDF 5 分钟，旧 multipart 30 分钟）。上传超时、超额或凭证变化不提交文件，保留原 ACK/幂等逻辑。客户端版本/签名原样保留。
- 更新前停机备份数据和 .env、保留旧镜像；不得覆盖已验证的代理范围；不自动修改用户生产设置。

## 当前候选 · HTTPS Hotfix
Server 0.6.0-alpha.10 / Android 0.5.0-alpha.11 (1043) / Windows 0.5.0-alpha.8。统一台账 SHA256：`aa3be3fbe77f80d3e591f93a884f3df784029af77933c49ece62b8b80f44d51d`。以下历史说明中的旧编号均保留作历史，不作为当前构建输入。1043 为最新本地台账 1042 之后的候选分配；正式签名前核验所有渠道编号且使用原签名身份。A 不要求签名 Secrets，仅独立 Android 预览及 Windows 测试安装器；不得导入正式更新。B 仅供保全主仓库源码与原签名流程，本轮不交付第二个 ZIP，不触发 Actions、Release 或 GHCR。

**本轮实测：** Go Race 74 项通过，amd64/arm64 ELF 构建成功；Android 43 项中 36 通过、7 联机 fixture 跳过，debug APK 编译成功；Windows Vite 与 Windows GNU 目标 cargo check 通过、5 路由测试通过；构建策略测试 21 项通过。完整交付报告位于外层归档。未运行 GitHub Actions / 正式签名 / Docker 镜像构建 / 实机验收。

# R5 构建核验

> 本轮仅交付副账号 Offline 源码 ZIP；当前真实测试结果、签名及实机限制以 [OPTIMIZATION-VALIDATION](docs/r5/OPTIMIZATION-VALIDATION.md) 为准。以下构建操作说明不代表已运行 Actions 或发布。

2026-12-30 · Server 0.6.0-alpha.6 · 开发源码。离线和正常版共用业务源码、服务端协议、版本台账、更新格式和签名校验。差异限 .github/workflows/homedrop-manual.yml 和 deploy/compose.yaml。三端的当前清单位于 docs/r5 下的 android.sha256.json、windows.sha256.json 和 server.sha256.json。baseline.json 仅供追溯。Windows 0.5.0-alpha.5 使用已锁定的 npm 和 Cargo 输入。

## 可重复验证

先在上级目录用独立的 SHA256SUMS.txt 核对 ZIP，再各自解压到空目录。在干净源码根目录执行以下步骤。Server 自带 Go vendor。完整测试需要 Linux、Go 1.26、C 编译器、Node、Python 3.12、PyYAML、JDK、aapt、apksigner、minisign 和 Android framework-res.apk。TEST_FRAMEWORK_RES 指向该资源包绝对路径。缺少工具时须检查 SKIP 和错误，不可把跳过记作通过。

```bash
python3 -B tools/ci/test_p0.py
python3 tools/ci/plan.py Server --version 0.6.0-alpha.6 --arch amd64
python3 tools/ci/plan.py Server --arch arm64
node --check server/cmd/server/console.js
cd server
go vet ./...
go test -count=1 -v -cover ./...
go test -count=1 -race -v ./...
CGO_ENABLED=0 GOOS=linux GOARCH=amd64 go build -trimpath -o /tmp/homedrop-amd64 ./cmd/server
CGO_ENABLED=0 GOOS=linux GOARCH=arm64 go build -trimpath -o /tmp/homedrop-arm64 ./cmd/server
```

本地已用 Go 1.26.12 编译上述架构，并在 Linux amd64 跑服务进程、Chromium、Go 及 Race。临时密钥只用于隔离测试。条件枚举独立于 Actions，不能证明远端 Runner、镜像仓库、Docker 安装或正式签名可用。完整证据以随附的测试报告和证据包为准。

## 签名与统一版本

- 唯一台账为 `tools/ci/versions.json`。2026-12-28 核对主仓库 22 份同签名历史构建，最高为 [0.4.5-alpha / 1032](https://github.com/lotusVienna/lotus-homedrop/actions/runs/50632345829)。所有者确认副账号、本地及其他渠道没有更高同签名编号。历史编号 1033 至 1040 均已保留。R5 候选 `0.5.0-alpha.9` 已分配 `1041`，不得为同一版本再次分配。旧的 1051 是另一证书的调试包，不得替代正式签名。
- 核对两个 ZIP 中的台账文件和下方固定值。使用受信任的交付记录验证摘要，禁止从未经确认的待构建目录自动设置授权摘要。A 版 Workflow 内置固定摘要，无需仓库变量；B 版 Actions 变量及本地环境使用相同摘要。Server 配置项指向证书指纹。二者用途不同，均为公开校验值。本次未设置远程变量或变更现网。

```text
ANDROID_LEDGER_SHA256=761be9a2528b59106f688ee9ea90a434fbfc20ace6d58f0a3814d686a6238e87
HOMEDROP_ANDROID_SIGNER_SHA256=124edbc03506f0585e4250968c890264cb72ce031f5b3ab61e8a823c8854e738
```

在已核验的完整源码包根目录执行以下只读预检。无需签名材料或 Bella Do It，命令不会启动正式构建。

```bash
export ANDROID_LEDGER_SHA256=761be9a2528b59106f688ee9ea90a434fbfc20ace6d58f0a3814d686a6238e87
python3 -B tools/ci/plan.py Android --version 0.5.0-alpha.9
python3 -B tools/ci/plan.py All --version 0.5.0-alpha.9
```

- 将来另一个新版本获批时在唯一权威副本中串行调用 `python3 tools/ci/allocate.py --expected-sha256 "$LEDGER_SHA" --confirmed-last-code "$LAST" --signer-sha256 "$CERT" --version "$NEXT_VERSION"`。要求 Android 输入与当前清单匹配，NEXT_VERSION 必须为台账 androidVersion。新号为上一确认编号加一，绑定版本名和源码摘要。禁止并行分叉分配。审查追加差异，同步更新 tools/ci/offline.py 中的固定摘要、重新生成 A 版 Workflow，并更新 B 版仓库变量及本地环境。脚本没有跨仓库分布式锁。只分发同一次受信任构建的已签名文件。
- Android 采用 JDK 17、SDK 35 与 Build Tools 34.0.0、35.0.0、Gradle 8.9，保留 com.lotus.homedrop。B 正式构建的受保护环境提供 ANDROID_KEYSTORE_B64、ANDROID_KEYSTORE_PASSWORD、ANDROID_KEY_ALIAS 和 ANDROID_KEY_PASSWORD。本机用 ANDROID_KEYSTORE_PATH 绝对路径替代 Base64。Server 单独配置相同可信证书的 HOMEDROP_ANDROID_SIGNER_SHA256。
- Windows 原生主机需要 Node 22、Rust stable、NSIS/Tauri 及 minisign。使用原 TAURI_SIGNING_PRIVATE_KEY 和 TAURI_SIGNING_PRIVATE_KEY_PASSWORD。必须匹配预置更新公钥。禁止新建替代密钥。
- 仅在后续授权和上述条件满足后，在对应原生环境单次设置 BELLA_DO_IT=true，使用 `python tools/ci/client.py Android` 或 `python tools/ci/client.py Windows`。签名输入在隔离目录准备。输出分别为 homedrop-android.apk、homedrop-android.json 以及 homedrop-windows-setup.exe、homedrop-windows-setup.exe.sig、homedrop-windows.json，每个平台含 SHA256SUMS.txt。导入 Server 时只选平台文件组，不上传校验清单或密钥。
- 本次已核验原证书和台账，未执行正式签名、真机安装或升级。原签名私钥的可用性须在受保护的构建环境独立验证。相关前置条件不影响 Server 编译与普通文件传输。

## Android R5 调试复核

在 android 目录执行 `gradle --no-daemon :app:assembleDebug :app:testDebugUnitTest :app:lintDebug`。完整本机 TLS 联调用 `bash tools/ci/android-test.sh`，需先安装 Go、JDK、Gradle 及 Android SDK。本次台账的 Android 编号为 1041。常规本地测试使用 .debug，A 工作流使用 .preview 并行测试包。二者的调试签名均不能用于正式更新。

授权台账经过 Python 源码清单检查后，在隔离目录供 Gradle 二次核对。预检拒绝错误台账、编号、版本名、证书指纹和缺失签名条件。构建后仍须使用 apksigner 和 aapt2 验证最终安装包。服务器本地导入要求新 JSON 含 size 与 sha256。历史 v0.4.4-alpha 的 JSON 仅有版本名和编号，不能原样用于本地导入。只分发同一次签名构建的一组文件，禁止复用 1041 或历史编号分发不同字节的 APK。

A 手动工作流只输出独立的 Android 预览包，无需四项 Android Secrets。B 保持正式签名校验。两版业务输入完全相同，只有打包类型、工作流和默认部署环境不同。预览包元数据的 productionInstallable 为 false。按 OFFLINE-BUILD.md 核验后侧载，禁止导入正式更新。


## Windows R5 与三端联查

### Windows 工作流修订 R1

Windows 任务使用 x64 运行器，Server 的架构选项不改变 Windows 验签程序。工作流先校验 Minisign 2.0.1 的 win64 ZIP，再校验 `minisign-win64/x86_64/minisign.exe`。包内的 aarch64 目录不加入搜索路径。看到 `Minisign 2.0.1 x64 verified` 仅代表工具安装检查完成。只有后续的 NSIS 打包、原公钥验签和 Artifacts 上传成功，才能取得 Windows 更新套件。

副账号使用 A 版，已有 R5 三端联测候选源码时只需合入 `.github/workflows/homedrop-manual.yml` 中安装 Minisign 这一段。保留仓库后续自有修改，不要新增第二个工作流。主账号使用 B 版。Windows 仍需要原有的两项 Tauri 签名 Secret。若副账号没有原签名配置，请先停止正式 Windows 构建，勿重新生成或在聊天中发送私钥。Android 台账变量仅在 Android 或 All 时检查。

更新工作流以后，在已授权的情况下从包含修订的 main 手动发起一次新的 Windows 运行，版本可留空。旧任务的重试沿用旧代码。两个版本均保留手动授权开关，B 版的发布开关保持关闭。

### 本地测试

Windows 0.5.0-alpha.5 采用固定依赖。配套包保留相同版本的 package.json、package-lock.json、Cargo.toml、Cargo.lock 和 tauri.conf.json。预检时验证更新公钥和输入清单。更新程序发布仍须原持有人使用正式密钥。不要将本机开发 EXE 放到更新源。

在仓库根执行 python3 tools/ci/windows-core-test.py，在 windows 子目录用 npm ci、npm run build、node --test tests/sendPolicy.test.mjs 验证。Node 建议使用 22.18 或以上。浏览器测试和原生验收的分界见 docs/r5/THREE-ENDS.md。

交付包内的 local-products 目录在 Git 忽略清单中，不属于编译输入。校验时在该目录执行 sha256sum -c SHA256SUMS.txt。两个 ZIP 都附同一组测试程序。预览 APK 使用独立包名，不能覆盖正式客户端。Windows 开发 EXE 与已安装程序使用相同配置位置，必须隔离测试。Linux 二进制需要配套的验签工具。正式 Docker 构建仍使用 server/Dockerfile。

## R2 无 Secrets 测试构建
A Windows 使用 `python tools/ci/client.py Windows --preview`，禁用 updater artifacts，输出 out/windows-test，无 SIG，不可导入正式更新。B 正式签名流程不变。上文 R1 的 A 签名要求已被本节替代。Android 台账公开变量仍需配置。Windows 测试包使用原应用标识，请使用隔离用户或虚拟机。

## R5 三端功能优化候选

Android 0.5.0-alpha.9 / 1041，Windows 0.5.0-alpha.5，Server 0.6.0-alpha.6。A 的 Android 与 Windows 测试构建无需正式签名配置；不得导入正式更新。B 正式签名身份不变，构建前应由所有者核对跨渠道最新台账。当前台账 SHA-256：`761be9a2528b59106f688ee9ea90a434fbfc20ace6d58f0a3814d686a6238e87`。详见 docs/r5/OPTIMIZATION-VALIDATION.md。

本轮连接补充详见 [LAN-STATUS-VALIDATION.md](docs/r5/LAN-STATUS-VALIDATION.md)。
