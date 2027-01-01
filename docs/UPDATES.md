# 当前更新方式 · R5

自动同步在配置只读 HOMEDROP_GITHUB_TOKEN 后启用，启动约 20 秒后开始，每轮结束后等 30 分钟，也可后台手动同步。HOMEDROP_GITHUB_REPO 指向指定私有仓库。取列表中首个非草稿版本，含预发布。未配置凭证则只用本地导入。不得在日志记录凭证、请求头或带签名的临时链接。

两条路径使用同一验证器。文件名见 [构建核验](../BUILD-VERIFICATION.md)。本地 JSON 需 size 字节数、sha256 小写摘要，Android 附 versionName 和整数 versionCode，Windows 附 version。单个安装包不超过 512 MiB，元数据和签名各不超过 64 KiB。兼容旧 GitHub 元数据缺少 size 和 sha256 时，另核对 Release 资产长度、实际摘要和可信签名。Android 校验应用 ID、APK 实际版本及既有证书。Windows 验证原 Tauri 公钥匹配的 minisign 签名和已签名 PE 版本数字。签名工具或可信身份缺失时停止对应分发。

Android 按 versionCode，Windows 按三段数字比较，不允许同一数字版本变更后缀覆盖。较低版本或同版本不同内容拒绝。保持原有另一平台索引。本地导入先返回校验结果，再由管理员确认发布。该动作只影响本机服务缓存，不发布 GitHub Release。下节为历史背景，旧自动发布、生成密钥及重新安装建议不得作为本次操作指令。

2026-12-28 已用 v0.4.4-alpha 的原始 APK 及 JSON 验证 GitHub 旧格式兼容性。旧 JSON 无大小和摘要，本地导入必须拒绝。新客户端包由打包脚本附带这两个字段。Android R5 的原证书和台账见 [构建核验](../BUILD-VERIFICATION.md)。未验证签名或低于已知版本下限的包不得导入。

## 历史说明

# 自更新：一次性设置，之后不用再卸载

## 为什么以前每次都要先卸载
Android 只允许"同一个签名密钥"的新版本覆盖安装旧版本。以前的 CI 每次都随机生成一把调试密钥来签名，
所以每个 APK 的签名都不一样，系统拒绝覆盖，只能先卸载。**解决办法是用一把固定的密钥，每次都用它签名。**

## 工作方式
1. 你在 GitHub Actions 里运行 **HomeDrop Alpha Release**，它构建 Android 和 Windows，并发布一个 GitHub Release。
2. 你的 **HomeDrop 服务器**用只读令牌，每 30 分钟（或在后台点"立即从 GitHub 同步"）把最新的 Release 复制到自己的磁盘上。
3. 手机和电脑只向**你的服务器**询问更新（用设备凭证认证），**不会直接访问 GitHub**。仓库可以一直保持私有。
4. Android：下载 → 校验 SHA-256 → 交给系统安装器，你点一下"更新"（Android 总是要求确认）。
   Windows：Tauri 更新器下载 → 校验签名 → 静默安装 → 自动重启；只在没有文件传输时才会自动安装。

## 一次性设置

### A. Android 固定签名（在你自己的电脑上做，密钥不要发给任何人）
需要 JDK 里的 `keytool`（没有的话：`winget install EclipseAdoptium.Temurin.17.JDK`）。
```
keytool -genkeypair -v -keystore homedrop-release.jks -alias homedrop -keyalg RSA -keysize 2048 -validity 36500
```
记住你设的密码。**把 `homedrop-release.jks` 和密码备份好——丢了就再也无法更新已安装的 App。**
转成文本并复制（PowerShell）：
```
[Convert]::ToBase64String([IO.File]::ReadAllBytes("homedrop-release.jks")) | Set-Clipboard
```
到 GitHub 仓库 → Settings → Secrets and variables → Actions → New repository secret，添加 4 个：

| 名称 | 内容 |
|---|---|
| `ANDROID_KEYSTORE_B64` | 上面复制的那一长串 |
| `ANDROID_KEYSTORE_PASSWORD` | 密钥库密码 |
| `ANDROID_KEY_ALIAS` | `homedrop` |
| `ANDROID_KEY_PASSWORD` | 密钥密码（通常和上面相同） |

> 不要把 `.jks` 提交进仓库。

### B. Windows 更新签名
在仓库的 `windows` 目录里（先 `npm install`）：
```
npm run tauri -- signer generate -w homedrop-updater.key
```
它会打印一段**公钥**。把它填进 `windows/src-tauri/tauri.conf.json` 的 `plugins.updater.pubkey`
（替换 `REPLACE_WITH_UPDATER_PUBLIC_KEY`），提交。再添加两个 Secret：

| 名称 | 内容 |
|---|---|
| `TAURI_SIGNING_PRIVATE_KEY` | `homedrop-updater.key` 文件的全部内容 |
| `TAURI_SIGNING_PRIVATE_KEY_PASSWORD` | 生成时设的密码 |

同样要备份私钥；不要提交它。

### C. 让服务器能读取 Release
GitHub → Settings → Developer settings → Personal access tokens → **Fine-grained tokens** → Generate：
仓库只选 `lotus-homedrop`，权限只给 **Contents: Read-only**，有效期按你的习惯。
把令牌填进 `deploy/compose.yaml` 的 `HOMEDROP_GITHUB_TOKEN`，然后 `docker compose up -d`。
令牌只放在服务器的环境变量里，不会写进缓存文件，也不会发给手机或电脑。

## 发布一个新版本
1. 不用再手动改版本号：Actions → **HomeDrop Alpha Release** → Run workflow，填 tag（例如 `v0.4.4-alpha`，每次要是新的，且必须比上一版大）和更新说明。
   - 构建时 CI 会自动把 tag 里的版本号写进 Android（`versionName`）和 Windows（`tauri.conf.json`、`Cargo.toml`、`package.json`），`versionCode` 也由 CI 自动递增。
   - 只有自上一个 Release 以来 `android/` 或 `windows/` 有改动的客户端才会重新构建；没改动的那个会原样沿用上一个 Release 里的文件（版本号不变，所以不会提示更新）。
   - 两端可以用不同版本号：运行时可选填 `android_version` / `windows_version`（不带 v，例如 `0.4.6-alpha`），不填就用 tag 的版本；填了的那一端会强制重新构建。
   - 两边都没改动时会直接报错停止；确实想强制全部重建，运行时勾选 `force_all`。
   - 仓库里源码的版本号只是本地开发用的默认值，不需要跟 tag 保持一致。
2. 等它跑完（会生成 Release）。服务器 30 分钟内自动拉取，或者在 `/admin` 点"立即从 GitHub 同步"。
3. 手机：设置 → 基础设置 → 检查更新（打开 App 时也会每 6 小时自动检查一次）。电脑：几分钟内自动更新，或设置里点"检查更新"。

## 第一次要注意
- **手机要最后卸载一次旧版**：因为旧版是用随机调试密钥签的，和新的固定密钥不同。之后就都能直接覆盖了。
- 第一次让 Android 安装更新时，系统会要求你允许 HomeDrop"安装未知应用"。允许一次即可。
- Windows 不需要卸载：直接运行新安装包覆盖即可；但**带更新器的第一个版本**必须手动安装一次。
- 如果某次 CI 没有设置密钥，构建仍然成功，但会用临时密钥（日志里有黄色警告），那个版本又要先卸载。

## 安全
- APK：服务器计算并公布 SHA-256，手机下载后核对；Android 本身还会拒绝签名不同的更新，所以被替换的文件装不上。
- Windows：更新包用你的私钥签名，App 里内置公钥，签名不对不会安装。
- 更新接口只对已配对的设备开放。
