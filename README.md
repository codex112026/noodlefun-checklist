# noodlefun-checklist

NOODLE FUN 的 Android 检查表 app（Alser Straße 19/5, 1080 Wien）。
目标：取代打印纸质表格，集中保存记录，并可导出 PDF 供政府检查。

## 当前状态：第一阶段（应用内更新提醒）

已包含：
- 打开 app 时、以及每隔 6 小时回到 app 时，自动检查更新（无网络时每 15 分钟重试）
- 有新版本：弹窗（德语 + 中文），可选"稍后"；若低于 `minSupportedVersionCode` 则为强制更新
- 应用内下载 APK，校验 SHA-256，再调用系统安装器
- 信息页：版本号、手动"检查更新"
- 品牌：app 图标和首页抬头使用矢量 logo（`brand/Nooldefun.ai` 转换而来，字样未改动；图标为 noodle 在上、fun 在下的排版，背景为 logo 的红色 #AA0D0C）
- 首页：5 张检查表的列表（暂只显示，填写功能在第二阶段）
- GitHub Actions：打 tag 后自动构建、签名、发布到 Cloudflare Pages

## 一次性设置（按顺序）

### 1. 创建仓库
在 GitHub 新建**私有**仓库 `noodlefun-checklist`，把本目录全部文件推送上去。
推送到 main 后，`Build (Test)` 会自动运行，用来确认代码能编译。**请先确认它是绿色的**，再往下做。

### 2. 生成签名密钥（只做一次，务必备份）
```
keytool -genkeypair -v -keystore release.jks -alias noodlefun -keyalg RSA -keysize 2048 -validity 10000
```
- 之后所有新版本必须用**同一个密钥**，否则设备无法覆盖安装更新。
- `release.jks` 和密码请备份到至少两个地方（例如 OneDrive 之外再放一个 U 盘）。**不要提交到 Git。**
- 转成文本：Windows PowerShell 用
  `[Convert]::ToBase64String([IO.File]::ReadAllBytes("release.jks"))`，
  Mac/Linux 用 `base64 -w0 release.jks`。

### 3. Cloudflare
1. 登录 Cloudflare → 右上角头像 → My Profile → API Tokens → Create Token → Custom token，
   权限：Account → Cloudflare Pages → Edit。
2. 记下 Account ID（Workers & Pages 页面右侧）。
3. 不需要手动建 Pages 项目，第一次发布时会自动创建 `noodlefun-checklist`，
   地址为 `https://noodlefun-checklist.pages.dev`。
4. 之后可在该项目的 Custom domains 里绑定你的域名，例如 `checklist.你的域名`。

### 4. GitHub 设置（仓库 → Settings → Secrets and variables → Actions）
Secrets：
| 名称 | 内容 |
|---|---|
| `KEYSTORE_BASE64` | 第 2 步得到的 Base64 文本 |
| `KEYSTORE_PASSWORD` | keystore 密码 |
| `KEY_ALIAS` | `noodlefun` |
| `KEY_PASSWORD` | 密钥密码 |
| `CLOUDFLARE_API_TOKEN` | 第 3 步的 Token |
| `CLOUDFLARE_ACCOUNT_ID` | 第 3 步的 Account ID |

Variables：
| 名称 | 内容 |
|---|---|
| `UPDATE_BASE_URL` | `https://noodlefun-checklist.pages.dev`（绑定自有域名后改成该域名，不要结尾斜杠） |

### 5. 发布第一个版本
```
git tag v1.0.0
git push origin v1.0.0
```
几分钟后，`https://noodlefun-checklist.pages.dev/version.json` 应该能打开。
用手机浏览器打开 `.../noodlefun-checklist-1.0.0.apk` 下载并安装（首次需允许"安装未知应用"）。

### 6. 测试更新提醒
1. 修改 `release-notes.json` 里的说明，提交。
2. 发布 `v1.0.1`（`git tag v1.0.1 && git push origin v1.0.1`）。
3. 打开已安装的 1.0.0：应弹出更新窗口 → "立即更新" → 下载 → 系统安装器 → 安装。

## 版本规则
- Tag 必须是 `vMAJOR.MINOR.PATCH`。
- versionCode = MAJOR×10000 + MINOR×100 + PATCH（v1.2.3 → 10203）。
- **强制更新**：把 `release-notes.json` 里的 `minSupportedVersionCode` 设为新版本的 versionCode，再发布。低于该值的旧版本会收到不能跳过的更新窗口。
- 平常的小更新保持 `minSupportedVersionCode` 为 0，用户可以选"稍后"。

## 安全说明
- 更新地址和 APK 地址必须是 https。
- app 下载后会校验 SHA-256；Android 本身还会拒绝签名与已安装版本不同的 APK，所以即使下载地址被冒用，也装不上被替换的程序。
- 唯一必须保管好的是签名密钥。

## 已确认的后续阶段设计（第二阶段起）
- 无登录，打开即用；提交记录时弹出电子签名栏。
- 冰箱/冷冻柜可在 app 内添加和删除（不预设 Kühlschrank 7）。
- 虫害监测以平面图为准：P01、P04 超声波；P02、P03、P06、P08 粘鼠板（蟑螂）；P05 信息素诱捕器（蛾）；P07 粘鼠板（银鱼虫）。点位 P08 名称为 Servicebereich。检查频率：每月。
- 所有表格和 PDF 抬头地址统一为 Alser Straße 19/5, 1080 Wien。
- 清洁表的"方法 / 清洁剂 / 作用时间"先出草稿由老板确认。
- 记录在本机离线保存，并导出统一风格的 PDF。
