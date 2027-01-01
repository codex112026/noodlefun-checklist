# 通用应用接入 · 2026-12-30 候选检查点
原交付 ZIP：Lotus-HomeDrop-R5-ThreeEnds-Offline-LAN-Status.zip。
SHA256 479bc266bbd8eddcf74e3b27927c2d682da33f6a97fb15d41011062fbcfdf634。
历史基线 ec92c71bd99c7c1e5d25bef3ca3bc4b04bc9d5b6。
Checklist 原始参考包 noodlefun-checklist-main(5).zip，SHA256 4ed3fcfb758b73708722ff9f91dd28ee253b662352fed443febd7bdaa671dfbb。
本轮需求文本 SHA256 d1ac3a622062a24e870425176c6b9ed57d14f95496b347c73a46404f3b4cc118。

## 已执行（开发检查点，不代表全部需求通过）
- Go race 全套：70 PASS，2 SKIP（minisign 实际签名、APK 导入框架环境）。证据 server-apps-final-test.log；新增针对性 ACK/凭证迁移测试 2 PASS。
- Android：本地 Debug 编译、Lint、Go TLS loopback、43 PASS / 0 SKIP（JUnit XML；2 SKIPPED 为 Gradle 任务而非单测）。最终候选重新构建、单测、Lint 通过，证据 android-apps-final-rerun.log（先前并行 Gradle 锁冲突已解决）。
- Windows：TypeScript/Vite PASS，Rust core 32 PASS、1 ignored；实际 Go 普通传输 loopback 33 PASS/0 ignored；x86_64-pc-windows-gnu cargo check 与实际开发 EXE 链接 PASS；前端 Node 核心 10 PASS。证据 windows-apps-ui-test.log、windows-apps-core-test.log、windows-apps-loopback-test.log、windows-apps-native-check.log。
- Checklist 后台：原始 19 项 + 新增 1 项综合权限/密文/日志测试合计 20 PASS；OCR 文本规则与命名独立 Kotlin JUnit 2 PASS；Checklist Gradle assembleDebug、testDebugUnitTest（2 PASS）、lintDebug 均成功；官方设备扫描/OCR 实机 NOT TESTED。
- Linux amd64 和 arm64 Server ELF 已编译；未构建 Docker TAR，未制作 Windows NSIS 安装包。所有真实设备、扫码/OCR、正式签名、工作流实际运行及发布部署 NOT TESTED。
- 候选版本：Server 0.6.0-alpha.7 / Android 0.5.0-alpha.10 (1042) / Windows 0.5.0-alpha.6。1042 基于现有统一台账 1041 而分配；正式签名前须确认所有渠道未占用更高编号。HomeDrop 原签名及 Checklist 原版本分配流程保持不变。

## 数据变更与回滚
schema6 扩展 dispatch，旧 Checklist 绑定及哈希不重置，旧已送达且人工保护文件不擅自删除；在途更换设备核对；已 ACK 的新任务持久化保存期限。升级前停机备份完整数据目录；旧版本不能直接打开新 schema。回滚需保留新数据快照及新应用/任务，复用匹配旧版本和旧快照，明确补齐升级后新任务，不覆盖历史。未执行生产迁移。

## Checklist 与待验收
Checklist 现有 email 激活仅校验白名单字符串，无所有权验证。用户已批准每台设备一次独立 HomeDrop 接入确认，之后自动同步配置。Checklist 扫描与队列源码已提交独立内部检查点；完整 Debug 编译已成功，保持原 Checklist 构建工作流与发布方式不变；待实机联调及验收。
