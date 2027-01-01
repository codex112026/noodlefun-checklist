# HomeDrop R5 本轮交互修复

独立检查点 HomeDrop-E0521-source.zip，SHA256 e13cd0d54697bc92527adc8df6e6ba0e074bc860d4fcb52ca38f67e47a7154a5。旧说明仅作历史记录。本轮仅源码，沿用手动 Workflow，Bella Do It 默认关闭。

- Server 0.6.0-alpha.13。console.html、console.js 仅文件列表拆分发送与接收，来源移入文件名下，未知发送设备显示横线。保留 web.go 既有完整 GET 或单次完整 Range 的写入计数与错误检查，admin.go 按 VerifiedDownloadAt 区分待取件和已取件，main.go 持久化。分段请求不累加，服务端写完无法证明浏览器落盘。没有对旧记录推断补写。
- Windows 0.5.0-alpha.12。desktop.rs、desktop/native_drop.rs 改用独立的所属弹窗注册 OLE，避免分层子窗口兼容性依赖，跟随悬浮窗隐藏、重建。原提示涵盖多种初始化错误，现场具体阶段未知。增加阶段、错误码、应用权限提示。真实拖动迹象出现后最多 6 次选择探测，限 650 ms。实际文件系统路径经原发送入口，多项或目录沿用压缩。保留检查点已有的 diagnostic 静态字符串签名。App.tsx、shortcut.ts、desktop.rs、main.rs 支持点击录制、取消、独立清空、冲突校验和暂停注册。按原设置保存生效。
- Android 0.5.0-alpha.16 (1048)。Screens.kt、HomeDropState.kt、SendService.kt 减少分享启动重复检查和无关刷新。私有副本同步、队列提交且任务加入后退出分享页，改进进度、等待确认和失败通知，保留送达确认。
- 更新组件版本文件、docs/r5 摘要、tools/ci 台账和验证、手动 Workflow 台账摘要。新增 windows/tests/shortcut.test.mjs。

## 本轮证据
通过 16 项 Python 台账、摘要、手动入口及配置检查。Node 快捷键 5、发送策略 6、初始化 4 项通过。console.js 语法和 Chromium 模拟数据布局通过，宽度 320、390、768、1001、1024、1440。悬浮窗页面模拟 100%、125%、150%、200% 下切换高亮及清除。Rust 和 Kotlin 语法解析及分享交接、取件状态、目录压缩分支和诊断签名静态断言通过。未做类型检查、产品构建或发布。

## 待验收 NOT TESTED
1. 手动构建后核对三端版本。隔离 Server 测完整 GET、完整单段 Range、部分 Range、HEAD、中断、后台下载，只有前两项成功后变已取件。核对筛选、刷新、重启、过期和设备 ACK。
2. Windows 普通权限与 Explorer 同级，浏览器、ChatGPT、其他前台和托盘下直接拖桌面未选中项目连续 10 次。单文件、多文件、目录和混合分别检查允许光标、跨屏缩放、高亮、切换、松开发送及 ZIP 内容，离开、无效区、Esc 不发送。检查列宽、框选、滚动条、右键及 H。若失败记录版本、提示阶段及 HRESULT，可临时开启 HOMEDROP_DIAGNOSTICS=1 核对事件。
3. 两项快捷键分别录制、取消、清空、冲突、长按、不同键盘布局，录制时不发送，保存后立即生效并重启复核。
4. Android 单设备、多设备、临时 URI、权限失败、断网续传、ZIP、网页取件复制、通知关闭及静音。确认交接后返回、失败可见、每批至多提醒一次，设备保存后才显示送达。

回滚前备份配置、数据和待发送队列。使用检查点源码及匹配版本台账恢复，Server 保留原数据卷，Windows 按原安装流程。Android 覆盖回滚需原签名及高于已安装版本的未用 versionCode，勿卸载清数据。
