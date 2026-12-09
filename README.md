# noodlefun-checklist 

NOODLE FUN 的 Android 检查表 app（Alser Straße 19/5, 1080 Wien）。
目标：取代打印纸质表格，集中保存记录，并可导出 PDF 供政府检查。

## 当前状态：第一阶段（应用内更新提醒）

- 更新机制与 xiaozhangben 完全相同：推送到 `main` → GitHub Actions 构建并签名 → 发布为 Release `v构建号` → app 读取最新 Release，发现新版本就弹窗，可"稍后"。
- 弹窗为德语 + 中文，显示新版本说明；app 内下载 APK，再调用系统安装器覆盖安装，数据保留。
- 首次需允许"安装未知应用"，app 会提示。
- **强制更新：** 提交说明里写上 `[force]`，该版本的更新窗口就不能跳过。
- 更新说明 = 本次提交的说明（commit message），建议用德语 + 中文写一两句。
- 首页：logo 与 5 张检查表的列表（填写功能在第二阶段）。
- 信息页：版本号、手动"检查更新"。

## 设置（一次性）

### 1. 仓库
- 仓库必须是**公开**的（和 xiaozhangben 一样）：app 通过 GitHub 公开接口读取最新 Release，私有仓库读不到。
- 仓库里不放任何密码或密钥（密钥只放在 GitHub Secrets 里）。
- 更新读取的仓库写在 `gradle.properties` 的 `updateRepo`，默认 `lotusVienna/noodlefun-checklist`。如果你的仓库路径不同，改这一行。

### 2. 签名密钥（必须，且要一直用同一个）
没有密钥就无法发布可更新的版本。GitHub 上自动构建的 debug 版每次签名都不同，所以不能覆盖更新，只能用来试一试。

最简单的做法：**直接使用 xiaozhangben 的同一个 `.jks` 和密码**（你备份过的那份）。不同 app 可以共用一个密钥。
1. 把 `.jks` 转成 Base64：PowerShell 运行
   `[Convert]::ToBase64String([IO.File]::ReadAllBytes("release.jks")) | Set-Clipboard`
2. 在本仓库 Settings → Secrets and variables → Actions 添加 4 个 Secret：
   `KEYSTORE_BASE64`（上一步复制的内容）、`KEYSTORE_PASSWORD`、`KEY_ALIAS`、`KEY_PASSWORD`。

如果想用新密钥：`keytool -genkeypair -v -keystore release.jks -alias noodlefun -keyalg RSA -keysize 2048 -validity 10000`，并把 `.jks` 和密码备份到至少两个地方。丢了密钥就无法覆盖更新，只能卸载重装（本地数据会丢）。

### 3. 第一次发布与测试
1. 推送任意代码到 `main`（只改 `.md` 不会触发构建），Actions 会生成 Release `v1`、`v2`…
2. 手机浏览器打开仓库的 Releases 页面，下载 `noodlefun-checklist.apk` 安装（先卸载之前装的 debug 版）。
3. 再推送一次修改，等 Release 出现后，打开 app：应弹出更新窗口。

## 版本规则
- versionCode = 构建序号（`github.run_number`），versionName = `1.0.序号`。
- 小更新：提交说明正常写，用户可选"稍后"。
- 强制更新：提交说明里加 `[force]`。

## 已确认的后续阶段设计（第二阶段起）
- 无登录，打开即用；提交记录时弹出电子签名栏。
- 冰箱/冷冻柜可在 app 内添加和删除（不预设 Kühlschrank 7）。
- 虫害监测以平面图为准：P01、P04 超声波；P02、P03、P06、P08 粘鼠板（蟑螂）；P05 信息素诱捕器（蛾）；P07 粘鼠板（银鱼虫）。P08 名称为 Servicebereich。检查频率：每月。
- 所有表格和 PDF 抬头地址统一为 Alser Straße 19/5, 1080 Wien。
- 清洁表的"方法 / 清洁剂 / 作用时间"先出草稿由老板确认。
- 记录在本机离线保存，并导出统一风格的 PDF。
- 品牌：logo 矢量文件在 `brand/Nooldefun.ai`；字样不改动，颜色可调整，排版可改。
