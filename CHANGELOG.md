# 2026-12-31 · R2 复审修复与文字精简（候选）

参见 [复审开发及升级说明](docs/REVIEW-R2.md) 与 [Android 22 项文字精简](docs/REVIEW-R2-文字精简.md)。未完成全量 Android 构建、不发布、不部署。以下是历次记录。

## 2026-12-31 · HomeDrop 需求补齐（候选）
- 手机配置解析兼容完整 hd_ 和历史 Token；测试扫描独立草稿/任务命名空间，允许扫描及本地保存，禁止上传到正式 HomeDrop。
- 普通操作按钮统一 12dp 圆角、最小 48dp 高度，保留语义、必要双行及语言。后台对照确认的完整 HTML 样式实现侧栏、主题与真实 API，不使用 Demo 模拟数据。
- 原构建及发布工作流不变。独立 Kotlin 规则与后台测试通过；手机全量 Gradle 受缺失 ML Kit 等依赖阻塞，未产出新版 APK。

## 2026-12-31 · HomeDrop 凭证格式修复（待部署）

- 兼容 `hd_` + 64 位十六进制及历史 64 位十六进制 Token；原值加密保存及 HTTPS Bearer 发送。不重复注册、不自行轮换。独立设备授权保持不变。仅 Worker 和回归测试改动，现有 APK、构建工作流及发布机制保持。

## 2026-12-30 · HomeDrop 文档接入（开发中、未发布）

- 官方多页扫描 / 本地 OCR、PDF 原件与可靠上传队列、集中加密配置、设备独立接入确认、30 天上传日志；保留原业务流程和构建工作流。实际 APK 构建和实机验收待完成。

# Changelog

## Email activation onboarding
- Require email activation before entering the app on first launch or after server-confirmed revocation.
- Persist the activation token locally; normal restarts and temporary network outages do not ask for the email again.
- Keep the Sync page status/sync-only; activation is moved to the startup gate.
- Use the configured default server `https://check.noodlefun.at` on first activation.


版本号对应 GitHub Releases 里的 `v数字`。每次发布在最上面追加一条。

## 待发布
- 界面整体改版（对照设计稿）：统一的线条图标、粉色卡片、红色胶囊按钮；首页卡片、每张卡片的独立页面（填写/记录/打印与归档/设置）、冷藏温度、进货验收（新增 Rn.Nr / Ls.Nr. 单号，写入历史与PDF）、清洁消毒（每日/每周/每月分页 + 进度条 + 可展开的做法说明）、饮料（−/＋ 计数器）、虫害检查表（带中文点位名）、出口标志灯各页均已重做
- 首页改为卡片网格（一行两张，几何图标）；每张卡片有独立页面（填写/记录/打印/归档/设置）；可隐藏不需要的表格
- 出口标志灯年度电池容量检查改为自检：记录断电开始/结束时间、每盏灯结束时是否仍亮，自动判断是否达到1小时
- 网页后台第一阶段：Cloudflare Worker（登录、设备配对、同步、月度PDF归档/删除、列表增删改）+ 手机端"同步"页面
- 应用名称改为 NF Checkliste
- 清洁项目/饮料/冰箱/出口标志灯可在 app 内删除；清洁频率可选 每天/每周/每月/按需/待定；清洁表和饮料表顶部增加编辑入口
- 饮料"每日消耗"明确为仅员工自用 + 赠饮
- 新增：出口标志灯检查（每月功能检查 + 每年电池容量检查记录，含到期提醒、PDF）
- 清洁计划新增：排油烟罩油网每日检查 / 每周清洁（批文 Auflage 31）
- 清洁消毒：每个频率分组增加"一键完成"
- PDF 导出：可多选表格，合并成一个PDF或每张表单独一个PDF
- 修复"检查更新 HTTP 404"：构建时自动写入正确的仓库路径；404 时显示更清楚的提示
- 月度 PDF 自动归档（手机端不可删除）；手动 PDF 可随时删除；导出支持自选起止日期；新增"PDF-Archiv"页面
- 修复构建错误：补上缺失的导入（App.kt 的 dp、KuehlScreen.kt 的 fillMaxWidth）
- 修复：PDF 导出点击后看不到反应——生成后自动滚动到结果、弹出提示并自动打开PDF；出错时显示详细原因
- 虫害平面图可放大；历史记录可修改/删除（修改会标注）；签名姓名历史快捷选择
- 冷藏温度：一键选择温度、可设置各设备默认温度
- 进货验收：供应商/货物/数量/温度的历史值一行快捷选择（最近10个）
- 第二阶段：5 张检查表可填写（冷藏温度、进货验收、清洁消毒、饮料、虫害检查表+措施表），电子签名，本机离线保存，可添加/停用冰箱和饮料，PDF 导出（A4 横向，带 logo）
- App 内更新提醒（与 xiaozhangben 相同：读取 GitHub Releases）
- 首页：logo 和 5 张检查表的列表（暂只显示）


## Fourth-round workflow updates

- Pest measures are now tied to the exact pest control sheet; points marked completed are locked for that control sheet.
- Follow-up points remain available until marked completed; historical measure entries can be opened for editing with a long press.
- Cleaning tasks are shown only in their selected daily, weekly, or monthly tab.
- Cleaning records now store the selected frequency and only that frequency's checked tasks.
- Cleaning-plan settings now separate daily, weekly, and monthly task management, with frequency preselected when adding a task.

## V9 – 邮箱统一权限管理
- 每个授权邮箱统一配置查看、填写、修改权限，以及允许显示的表格；同邮箱下所有设备继承相同权限。
- 查看权限自动包含 PDF 导出、发送和本地保存权限。
- 后端同步接口按邮箱权限过滤表格数据，并拒绝无填写/修改权限的新增或修改请求。
- App 同步并本地缓存权限；导航、表格入口、提交和修改入口按权限拦截。
- 新增 D1 migration 0003_email_permissions.sql。


## V23 – 邮箱测试阶段隔离

- 后台邮箱权限增加「测试阶段」开关，同邮箱全部设备统一生效。
- 测试阶段的设备同步接口不上传或下载中央检查记录/列表；签名与 PDF 归档上传也被后端拒绝。
- App 全局显示测试阶段提示，移除员工端「删除全部记录」按钮。
- 退出测试阶段必须输入完整邮箱地址，前端和后端均进行区分大小写的精确验证。
- 退出后的首轮同步进入隔离缓冲，避免测试期间的本地数据被误上传；测试期间改动保留在本机，不自动转入正式数据库。
- 后台记录页面保留管理员专用的「删除全部记录」功能，并要求输入固定确认短语及二次确认。
- 新增 D1 migrations 0005/0006。

## V24 – sichere Testmodus-Quarantäne
- Testmodus-Ende verwendet jetzt einen persistenten Quarantäne-Handshake pro Gerät.
- Server ignoriert sämtliche normalen Sync-Payloads, solange Quarantäne aktiv ist.
- Quarantäne wird nur durch eine separate, leere Bestätigungsanfrage aufgehoben.
- Android bricht einen laufenden Mehrfach-Batch-Sync sofort ab, sobald Quarantäne erkannt wird.
- Testzeitraum-Daten bleiben lokal markiert und werden nicht in spätere Upload-Batches übernommen.
- Backend-Regressionstests decken wiederholte Batches, unzulässige Ack-Payloads und explizite Freigabe ab.
