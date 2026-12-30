# HomeDrop 文档传输 · 开发说明与检查点

本轮保留原 Checklist 包名、业务验收记录、签名、PDF 归档及 Backend 同步机制。原三个 GitHub workflow 保持逐文件不变。不执行 Actions 或部署；现有 backend.yml 会在 main 下 backend 文件变化时部署，故本次不推送 main 或创建 PR。

## 管理员配置
1. 在 HomeDrop Server「应用接入」选择迁移的 Checklist 应用，或新建独立应用。设置接收设备，生成/轮换应用 Token。
2. Checklist 网页管理「HomeDrop」填入公网可信 HTTPS Server origin、Application ID、Token。保存并测试连接。默认命名 YY-MM-DD_供应商_类型-编号.pdf，本地保存永久。
3. 每台手机按原方式激活后，在设备页核对真实手机显示的完整 ID，点击一次「允许接入」。原 email 白名单激活没有验证邮箱所有权，因此未额外确认的设备绝不能获取共享 Token。依据 2026-12-30 用户明确批准实施。旧设备默认未确认。
4. Token 只下发给有 Wareneingang 写入、查看权限且已确认、非 test/quarantine 的设备。撤销设备不会撤销已经取得的共享 Token；遗失设备或怀疑泄露须在 HomeDrop 轮换 Token，并保存新值至 Checklist 后台。
5. 配置密文使用 AES-GCM，独立 HKDF 派生自现有 SESSION_SECRET，不新增构建 Secret。要求 SECRET 至少 32 字符；轮换 SESSION_SECRET 后须重新输入 HomeDrop Token。地址或应用 ID 变更必须重新输入 Token。
6. D1 migration 0007 只增加列与两张表及索引；不改变旧数据。每日 UTC 03:15 清理日志；新上传日志不含原件。

## 客户端
- 官方 Google ML Kit document scanner (16.0.0) + bundled Latin Text Recognition (16.0.1)。只识别首页、供应商历史、LS/RN 与明确标签号码。OCR 与当前人工字段冲突须核对，不覆盖已有人工值。已有 PDF 导入作为扫描不可用时的替代；原项目不存在独立拍照扫描器。首次组件下载、HONOR 相机与多页 UI 必须实机测试。
- 扫描 PDF 先保存 app 私有草稿，确认后建立独立持久化任务及用户 PDF。Android 10+ 通过 MediaStore Downloads/Noodlefun Checklist/Documents 保存 PDF，非照片媒体，不声明 .nomedia 是权限保护；Android 8/9 使用独立外部 App 文档目录和 .nomedia，提供打开文档。收到 Server 上传回执后才删除私有上传副本；用户 PDF 留存默认永久。仅在设置正数期限且内容仍匹配已确认记录时轮换。
- 每个任务稳定 UUID、SHA256、命名、分类、所属 Checklist 认证作用域及 HomeDrop 目的地；不使用最终设备回执作为本地上传成功。按相同 ID 查回执或重传，不经过 Checklist Worker。新目的地不静默迁移旧队列；换身份/后台后旧任务保留，需人工核对恢复。WorkManager 网络约束、退避、启动触发与低频维护；不新增常驻服务。权限撤销、测试模式、明确拒绝时停用缓存。获知测试隔离时，未确认归属的待上传文件转隔离状态、保留原件，不自动向生产上传；待管理员核对。大于 Server 64 MiB 上限的 PDF 保留本地并报告失败，未自动压缩降质。
- 新文档上传状态仅上报文件名、时间、结果与受限错误类别；不传 PDF、图片、Token 或路径。日志 30 日与两端原件保留独立。
- 本次本地 Debug 使用原默认 0.1.0 / 100、applicationId at.noodlefun.checklist.debug，不能覆盖正式包；沿用 Checklist 原构建方式，在正式发布前沿既有版本流程分配，保持原签名。

## 自动化测试
- Worker 原 19 项 + 新配置/设备审批/Token 轮换/加密存储/日志测试合计 20 PASS。
- OCR 规则及命名纯 Kotlin JUnit 2 PASS（未运行 Google 图像识别）。
- Gradle assembleDebug、testDebugUnitTest（2 PASS）、lintDebug 实际成功；见统一检查点证据。相机、真实 OCR、MediaStore、工作调度、断网队列恢复及完整四模块联测 NOT TESTED。
- 回滚：独立源代码基线 494b842f5c48f4609cfbcf8e988de95c66e089c1；保留 D1 additive migration 表与手机文件，回滚旧 APK 不删除新队列/原件。回滚前先备份 D1，避免卸载丢失 App 私有文件；禁止直接删除 D1 列/表或生产数据。旧 Worker 不会读取新表，仍需撤销暴露的 Token。
