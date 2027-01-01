# HomeDrop R5 第二轮交付

基线 Lotus-HomeDrop-R5-Bugfix-Offline.zip，SHA256 9b3b071d590669c5e0f5e3a07444780cafe9ff7091cf8ed6481cbc5ae9bb991c，原始清单 272/272。以 tools/ci/versions.json 为当前台账，原有说明中的旧版本号仅供历史参考。

## BUG 02-A 源码补充 · Android 0.5.0-alpha.15（1047）

本包只含三端源码与构建流程，不含镜像和安装包。以下为第二轮历史记录，其中构建产物路径仅适用于此前的完整包。
本次仅调整启动页面选择与重试，保留身份和目录验证。检查时沿用主题和应用标志，20 秒未完成可重试。网络异常保留凭证，已确认需要配置才显示初始化页。分享沿用原面板。
脚本核对 72 种状态组合，版本和清单等 11 项通过。新增 Kotlin 单测未执行，未构建。请实机核对冷启动、完全退出重开、后台恢复、断网重试、目录失效、撤销、首次注册、系统分享和深浅色。

## 第二轮历史修改和限制

1. Server 0.6.0-alpha.12。admin.go 原来只看传输状态。现用网页可取性和 VerifiedDownloadAt 生成后台显示状态，同步 console.html、console.js 的筛选和统计。设备传输独立等待 ACK，双通道记录附注网页已取件。web.go 仅在 GET 成功写满、未观察到取消且响应是完整 200 或单段覆盖全部字节的 206 时记录。没有合并多个分段请求，也无法证明浏览器已经保存文件。过期优先，保留原有清理、留存及历史 API。
2. Android 0.5.0-alpha.14（1046）。Screens.kt 原来等待上传结果。现由 SendService 接管，在 UploadQueue 完成私有副本同步和所有任务提交后 HomeDropState 才通知分享页退出。准备大文件时仍会短暂占用界面，提交前强杀须重新分享。中断后已入队任务沿用下次启动恢复机制，未知回执仍需手动核对。Uploader 提供重试反馈，进度静音，批次结果走系统通知渠道。送达提醒依赖原有前台历史刷新读到设备 completed 和 receivedAt，可能延迟。网页前台沿用自动复制，后台通过非导出 Activity 点击复制，重新验证当前凭证并联网获取有效信息。关闭通知时从传输记录操作。
3. Windows 0.5.0-alpha.11。禁止拖入与首次唤醒分开处理。原有 Tauri/Wry 子窗口注册和运行时权限缺少实机证据。desktop/native_drop.rs 为悬浮窗增加自有 OLE 子窗口，按文件系统项目、复制能力和实际落点决定效果，沿用 desktop.rs 高亮与入队逻辑，保留原拖放入口。main.rs 处理退出。首次唤醒原来只查一次前台选择，浏览器仍在前台时可能漏取。增加按下时桌面来源识别，只有对象拖放或可见拖动图像才启动最多六次选择探测，间隔至少 70ms。保留系统原生开始事件，未增加常驻轮询。现场根因和子窗口兼容性待验。
4. App.tsx 和 sender.rs。明确指定设备或网页时，去掉前端重复请求，原生入队前仍校验身份、设备清单和链接。自动选择和重试继续核验。ureq 复用连接池，凭证按请求设置。两端默认分块均为 8 MiB，遵循 Server 下发值。Windows 保留初始摘要、发送前文件复核和传输时摘要以防源文件变化，Android 从私有副本流式计算。未改 ZIP、并发及重试规则。没有跨平台实测提速数据。
5. 构建和部署。更新三端配置与清单、版本锁、手动 Workflow 台账指纹、tools/ci/server.sh、offline.py 和 test_p0.py。Bella Do It 默认 false，未触发 Actions。首次安装模板改名，升级仅叠加 image-only.yaml。未修改生产网络、数据或 Checkliste。

## 本轮验证

- Go 定向 10 项通过。含新增 pickup_status_test.go 的 HEAD、部分 Range、短写、完整 Range、重复下载、重启及过期状态，还有常规网页取件、后台下载与筛选、定向接收及历史回归。
- Docker Linux amd64 使用原脚本构建导出，gzip 与内部清单通过。无外网、只读根目录、临时数据目录启动，容器内 health 返回 200 及正确版本。Compose 在隔离样例下 host 与 bridge 通过，仅信任回环的 bridge 及映射端口错误被拦截。
- Windows 原有 Node 发送策略 6 项、初始化 4 项通过。模拟 DOM 执行原 quick-drop.js 高亮切换及清除 10 轮通过。版本、源码清单和 Workflow 等 16 项通过。Rust 和 Kotlin 只作语法检查（Kotlin 解析器对 catch 换行敏感，检查时规范了换行），另检查 XML、TOML 与控制台 JS 语法。未进行客户端类型检查。
- NOT TESTED：Android SDK、Gradle 及正式签名环境不可用，没有 APK。无 Windows/Rust 构建环境，没有安装包。手机生命周期、真实通知和剪贴板、OLE、权限差异、实机速度和生产升级均未验证。未更换签名。

## 部署及回滚

先在解压根目录执行 sha256sum -c SHA256SUMS.txt。镜像和操作说明在 artifacts/server/，仅用于 Linux amd64。确认宿主架构。使用独立解包目录，按其中 OFFLINE-SERVER-README.md 核验镜像、备份、检查覆盖配置、切换和回退。原项目目录与环境保持不动。当前同机隧道沿用 host、127.0.0.1:8789、127.0.0.1/32 和 cf-connecting-ip。切勿将首装模板覆盖生产配置。客户端保留原安装和签名机制，副账号预览不能覆盖正式 Android。回退保留本地数据，Android 用原签名及新增更高版本码重编旧代码，Windows 使用受信安装包按原策略恢复。

## 待实机验收

- 网页取件前后、重复与中断、过期、后台下载、过滤统计和重启。双通道文件在设备 ACK 前仍待接收。
- Android 系统分享单个、多个文件、文件夹及 ZIP，单个离线目标、多选、全选、网页复制。核对返回来源、通知被拒、静音与勿扰、每批一次、断网恢复、强杀再开、连续分享、历史和最终 ACK。
- Windows 普通权限，从浏览器、ChatGPT、其他前台应用及资源管理器直接拖未预选的桌面文件和文件夹。交替重复 10 次，每次观察首次唤醒、复制光标、高亮、切换、松开及唯一发送。覆盖混合拖动、全部设备、离线、网页、无效落点、ESC、连续、托盘、多屏 DPI、列宽、框选、滚动条、右键及 H。
- 诊断默认关闭。退出托盘后在 PowerShell 设置 $env:HOMEDROP_DIAGNOSTICS='1' 再从该窗口启动程序。检查 %LOCALAPPDATA%/HomeDrop-diagnostic.log（上限 512 KiB）。selection-not-ready 表示选择未就绪，overlay-not-ready 表示窗口未就绪，ole-access-denied 或 elevated 提示核对权限，no-native-enter 表示未观察到进入，target-miss 表示落点无效，handoff 仅表示本地交接。移除环境变量后重启停用。
- 同一网络及目标，用相同小文件、较大文件和多文件 ZIP 各测 3 次，区分冷启动与复用连接。比较两端从提交到上传确认的中位数，另记 ACK。Windows 核对 intent-queue、identity/devices-http、prepare-archive、initial-sha256、verify-source、open-session、read-chunk、chunk-http、upload-including-retries 和 finish-http。HTTP 耗时含连接与服务端等待，不能单独推断 TLS 开销。
