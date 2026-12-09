# noodlefun-checklist

NOODLE FUN 的 Android 检查表 app（Alser Straße 19/5, 1080 Wien）。
目标：取代打印纸质表格，集中保存记录，并可导出 PDF 供政府检查。

## 当前状态：第二阶段（检查表可填写 + PDF）

**第一阶段（更新）**
- 更新机制与 xiaozhangben 完全相同：推送到 `main` → GitHub Actions 构建并签名 → 发布为 Release `v构建号` → app 读取最新 Release，发现新版本就弹窗，可"稍后"。
- 提交说明里写 `[force]` 可让该版本变成强制更新。更新说明 = 提交说明（建议德语 + 中文各一句）。

**第二阶段（检查表）**
- 5 张检查表可直接填写（无需登录），保存时弹出电子签名栏（姓名 + 手写签名）：
  1. 冷藏温度：所有冰箱/冷冻柜逐台录入温度；超出标准值自动标红并强制填写措施。
  2. 进货验收：一次送货可添加多种货物；任何"否"或拒收必须填写措施。
  3. 清洁消毒：按每日/每周/每月分组勾选已完成项目，显示"今天/本周已完成"。
  4. 饮料：每日消耗 / 进货 / 月末库存三种记录。
  5. 虫害监测：检查表（8 个点位，按平面图）+ 措施表；检查发现异常后自动跳到措施表。
- 首页每张表显示状态（例如"今天尚未记录"会标红），点"记录"查看历史并展开看签名。
- 设置：可添加/停用冰箱并设置标准温度；可编辑清洁计划（方法/清洁剂/作用时间）；可增减饮料。
- PDF 导出（A4 横向，带 logo 和地址 Alser Straße 19/5）：选择表格 + 期间（本月/上月/近 3 个月/今年/全部），可分享、保存或打开。虫害 PDF 末页附平面图。
- 记录保存后**不能修改**（更正请新增一条）。信息页有"删除全部记录"，仅供测试阶段使用。
- 数据只保存在**本机**（离线可用）。多台设备之间目前不同步，请定期导出 PDF 留存。

**清洁计划说明：** "方法/清洁剂/作用时间"目前是草稿（通用写法，"作用时间"写"按产品标签/按厂家说明"）。请在 设置 → 清洁计划 里改成店里实际使用的产品名称。洗碗机、洗杯机、制冰机、咖啡机的清洁频率尚未确定，显示为"频率待定"。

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
- 第三阶段（待定）：多台设备数据同步与集中查看。
- 品牌：logo 矢量文件在 `brand/Nooldefun.ai`；字样不改动，颜色可调整，排版可改。
