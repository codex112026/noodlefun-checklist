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

**本轮构建：** 使用副账号 HomeDrop Offline Build，选择目标与架构，版本号一律留空（直接读取本包统一台账），由用户勾选 Bella Do It。下文旧版本示例为历史记录，不能直接复制旧版本号。

# A · GitHub Offline Edition

> 本轮仅交付副账号 Offline 源码 ZIP；当前真实测试结果、签名及实机限制以 [OPTIMIZATION-VALIDATION](docs/r5/OPTIMIZATION-VALIDATION.md) 为准。以下构建操作说明不代表已运行 Actions 或发布。

Server 0.6.0-alpha.6，面向独立私有仓库。离线指安装与部署，构建机仍需能够获取工具链、基础镜像和系统包。源码不含密钥、容器镜像或签名安装包。Server 运行期可单独启用私有 GitHub 更新镜像，也可只使用本地更新导入。

## 手动构建入口

1. 核对源码 ZIP 的独立 SHA-256。将 A 的源码含隐藏文件放入独立私有仓库，跳过 local-products 目录，默认分支名为 main。不得混入旧 Workflow。仅保留 .github/workflows/homedrop-manual.yml，名称为 HomeDrop Offline Build，只有 workflow_dispatch。不要在现有主仓库上直接覆盖源码。
2. 在仓库根执行 `python3 -B tools/ci/test_p0.py` 和 `python3 tools/ci/plan.py Server --arch amd64`。前者需 PyYAML，后者只核对版本。指定目标架构 amd64 或 arm64。Server 无需主账号 Release、仓库权限、GHCR 或主账号 Secrets。
3. 实际构建需获得授权后手动在 Actions 选 Run workflow，选 main、Server、对应架构，版本留空或填写 0.6.0-alpha.6，主动勾选默认关闭的 Bella Do It。Actions Artifacts 下载 homedrop-server。普通推送、PR、标签、定时和 Release 事件均不启动任务。A 没有发布入口。
4. Linux 本地打包需要 Bash、Python 3、Docker Buildx、gzip 和 sha256sum。跨架构时须有对应原生构建器或 QEMU。仅在单次授权后运行 `BELLA_DO_IT=true bash tools/ci/server.sh amd64 0.6.0-alpha.6`，arm64 替换架构参数。输出目录 out/server 必须原先不存在。Go 本机验证见 BUILD-VERIFICATION.md。

## 离线安装与升级

输出为镜像 TAR.GZ、image-info.txt、compose.yaml、environment.example、OFFLINE-SERVER-README.md 和 SHA256SUMS。只传输核对过的文件组。在目标服务器使用 `sha256sum -c SHA256SUMS`，确认可信摘要和架构，再用 `docker load -i` 导入对应归档。保留 pull_policy 为 never。新装先准备可写数据目录和只含备份公钥的 keys 目录，配置受限 .env 和 HTTPS 入口。不要直接套用到现网。

升级必须停服、保存同一时间点的原版本、环境和数据卷。按 deploy/OFFLINE-SERVER-README.md 与 docs/r5/RECOVERY.md 进行检查、切换和回退。失败时隔离新数据，成套回退。切勿删除原卷。

## 副账号 Android 预览版

选择 Android 时，无需配置任何 Android 签名 Secret。无需设置任何仓库 Variables。A 版 Workflow 已内置以下经核对的公开校验值，仍执行台账完整性检查。

```text
761be9a2528b59106f688ee9ea90a434fbfc20ace6d58f0a3814d686a6238e87
```

在已授权的手动运行中选择 main、Android、Bella Do It，版本留空或填 0.5.0-alpha.9。单独构建 Android 时忽略服务器架构。下载 Artifacts 中的 homedrop-android-preview，核验 homedrop-android-preview.apk、同名 JSON 和 SHA256SUMS.txt。包名 com.lotus.homedrop.preview，编号 1041，使用独立调试签名，无发布权限。首次安装不会接管 .debug 或正式版的凭证和目录。每台干净的构建机可能产生不同的调试证书，不能承诺覆盖其他预览包。

若在已授权的本地测试机打包，请按 BUILD-VERIFICATION.md 配置 Python 3.12、JDK、Gradle 与 Android SDK，设置 ANDROID_HOME 并在完整源码根目录执行以下命令。输出目录须为空或尚未创建。

```bash
ANDROID_LEDGER_SHA256=761be9a2528b59106f688ee9ea90a434fbfc20ace6d58f0a3814d686a6238e87 BELLA_DO_IT=true python3 -B tools/ci/android_debug.py --parallel
```

本地工具不带 --parallel 时为 .debug，仍须比对原调试证书。不要卸载旧包、清除应用数据或轮换现用设备身份来测试。预览包仅用于测试，不得导入正式更新渠道。正式打包使用同一份源码和原签名，通过受保护的本地 client.py 或 B 版手动流程，见 GITHUB-MANUAL-BUILD.md。保留现有正式包，更新失败时停止分发并用原证书和更高版本修复。

## Windows 与 All

Windows 使用无正式更新签名的测试安装包，All 无需任何自定义 Secrets。Android 不需要仓库变量。Windows 测试安装包使用原应用标识，仅在隔离 Windows 用户或虚拟机测试，不覆盖生产安装。下载 homedrop-windows-test Artifact，不得导入更新渠道。只测试 Android 时请选择 Android。A 的 Server 保留 GitHub 同步和本地更新导入能力，没有同步权限时仍可独立部署。镜像升级保留原实例的 Compose 端口、数据目录、环境文件和可信代理配置。


## 本轮随附的本地测试程序

三端源码与两版工作流通过根目录 BUILD-VERIFICATION.md 对照。Windows 0.5.0-alpha.5 正式 NSIS 更新构建仅在 B 版使用原 Tauri 更新签名密钥，Server 0.6.0-alpha.6 镜像需要 Docker Buildx。随附 local-products 是便于实机验证的本地程序，请跳过该目录再上传源码。切勿将它导入正式更新，也不能用 Linux 裸程序替换现网镜像。验收时查阅 docs/r5/DEVICE-ACCEPTANCE.md 及目录内说明。

## R5 三端功能优化候选

Android 0.5.0-alpha.9 / 1041，Windows 0.5.0-alpha.5，Server 0.6.0-alpha.6。A 的 Android 与 Windows 测试构建无需正式签名配置；不得导入正式更新。B 正式签名身份不变，构建前应由所有者核对跨渠道最新台账。当前台账 SHA-256：`761be9a2528b59106f688ee9ea90a434fbfc20ace6d58f0a3814d686a6238e87`。详见 docs/r5/OPTIMIZATION-VALIDATION.md。

内外网真实状态及内网 HTTPS 入口配置：[deploy/LAN-HTTPS.md](deploy/LAN-HTTPS.md)。示例不自动部署。

本轮连接补充详见 [LAN-STATUS-VALIDATION.md](docs/r5/LAN-STATUS-VALIDATION.md)。
