## 当前候选 · HTTPS Hotfix
Server 0.6.0-alpha.10 / Android 0.5.0-alpha.11 (1043) / Windows 0.5.0-alpha.8。统一台账 SHA256：`aa3be3fbe77f80d3e591f93a884f3df784029af77933c49ece62b8b80f44d51d`。以下历史说明中的旧编号均保留作历史，不作为当前构建输入。1043 为最新本地台账 1042 之后的候选分配；正式签名前核验所有渠道编号且使用原签名身份。A 不要求签名 Secrets，仅独立 Android 预览及 Windows 测试安装器；不得导入正式更新。B 仅供保全主仓库源码与原签名流程，本轮不交付第二个 ZIP，不触发 Actions、Release 或 GHCR。

# B · GitHub Manual Build Edition

> 本轮仅交付副账号 Offline 源码 ZIP；当前真实测试结果、签名及实机限制以 [OPTIMIZATION-VALIDATION](docs/r5/OPTIMIZATION-VALIDATION.md) 为准。以下构建操作说明不代表已运行 Actions 或发布。

适用于 lotusVienna/lotus-homedrop 的审核后主分支。当前工作流只接受 main。旧 main 仍有自动事件，未经授权不得开 PR、合并、推送 main 或从旧入口试跑。开发分支已包含三端的源码和保全的本地编译修复，禁止整包覆盖仓库。

1. 先完成代码审核和独立的主分支变更授权，核查默认分支只有 HomeDrop Manual Build。配置与工具版本见 BUILD-VERIFICATION.md。Server 目标使用 Linux、Docker Buildx、QEMU、Python 和固定到提交的 Actions。单次本地打包入口与 OFFLINE-BUILD.md 相同。
2. 在 Actions 的 Run workflow 手选 main。可选 Server、Windows、Android 或 All。架构为 amd64 或 arm64。版本须与 tools/ci/versions.json 一致，留空读取台账。All 用 Android 版本作为发布标签，Windows 和 Server 分别使用各自台账版本。Bella Do It 为 false 时不运行构建。
3. 普通构建仅在明确授权后勾选 Bella Do It。额外发布选项保持默认 false。下载本次运行中相应的 Artifacts，验 SHA-256、产品身份、版本及目标架构。日常构建无包写入和 Release 写入权限。
4. 正式发布另需独立授权。只有原仓库、main、手动事件、两项均勾选且依赖任务成功时，publish 才获 contents 和 packages 写权限。Server 仅推送带版本和架构的 GHCR 镜像，All 在检查完整文件组后先推镜像，再创建带正式签名客户端资产的 GitHub **预发布**。单独客户端目标只生成 Artifacts，不发布不完整资产。没有自动设为 latest 或升级为稳定 Release 的步骤。
5. GHCR 和 GitHub Release 是先后两个外部写入。发布前检查目标标签是否已存在，防止覆盖。若第二步失败，先核实镜像摘要、标签、版本台账，再决定如何处理，禁止盲目重跑。实际部署另需批准，B 的 deploy/compose.yaml 要求设置可信 HOMEDROP_IMAGE 引用，建议固定到已验摘要。离线部署可直接使用构建产物中的 compose.yaml。

服务器读取更新时只用仓库只读凭证，和构建、发布权限分离。启用同步前确认是否接受最新非草稿 Release 所含的预发布版本。也支持离线本地导入并确认发布，见 docs/UPDATES.md。

## Android 版本核验

本包 `com.lotus.homedrop` 的正式构建输入为 `0.5.0-alpha.9 / 1041`。单独在此仓库设置 Actions 变量 `ANDROID_LEDGER_SHA256` 为 `761be9a2528b59106f688ee9ea90a434fbfc20ace6d58f0a3814d686a6238e87`。本地预检、原证书和密钥配置见 BUILD-VERIFICATION.md。变量未设置或错误时，Android 和 All 会停止。仅使用已保存的原签名身份。不要另行生成密钥或重分配编号。

## Android 安装与回退

核对 SHA256SUMS.txt、已安装应用包名、证书与版本编号。将受信任的 APK 和更新 JSON 一同导入 Server，或将核验过的 APK 传到设备，由用户确认覆盖安装。保留旧手机应用、目录授权和设备 ID 记录。检查升级后没有重复注册并试收普通文件。失败时停止分发，保留现有安装，使用同证书和更高台账号发布修复版。禁止卸载旧应用或降低 Server 可信版本下限。本次未执行正式构建或发布。


## 本轮随附的本地测试程序

三端源码与两版工作流通过根目录 BUILD-VERIFICATION.md 对照。Windows 0.5.0-alpha.5 正式 NSIS 构建需要原 Tauri 更新签名密钥，Server 0.6.0-alpha.6 镜像需要 Docker Buildx。随附 local-products 是便于实机验证的本地程序，请跳过该目录再上传源码。切勿将它导入正式更新，也不能用 Linux 裸程序替换现网镜像。验收时查阅 docs/r5/DEVICE-ACCEPTANCE.md 及目录内说明。

## R5 三端功能优化候选

Android 0.5.0-alpha.9 / 1041，Windows 0.5.0-alpha.5，Server 0.6.0-alpha.6。A 的 Android 与 Windows 测试构建无需正式签名配置；不得导入正式更新。B 正式签名身份不变，构建前应由所有者核对跨渠道最新台账。当前台账 SHA-256：`761be9a2528b59106f688ee9ea90a434fbfc20ace6d58f0a3814d686a6238e87`。详见 docs/r5/OPTIMIZATION-VALIDATION.md。
