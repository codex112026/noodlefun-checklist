# 源码整理报告

整理基准：用户于 2026-12-16 上传的 `lotus-homedrop.zip`。

## 已完成

- 以仓库根目录 `lotus-homedrop/` 为唯一源码基准。
- 删除压缩包中的嵌套重复目录 `lotus-homedrop-main/`；其内容未覆盖根目录版本。
- 不打包 `.git/`，因此本 ZIP 可覆盖复制到现有 Git 仓库而不会替换 Git 历史。
- 将根目录散落的 Alpha 开发记录、历史 changelog、图标修复记录和 Windows 构建排错记录移入 `docs/archive/`。
- 将旧部署快照和旧版 Alpha 0.3 文件传输 API 快照移入 `docs/archive/`。
- 保留 Android、Windows、Server、测试、vendor、图标工具、当前工作流和现有部署文件。
- 增加文档索引、根 README 和 `.gitignore`。
- 不因文件名或“看起来旧”而删除业务源代码；未完成静态引用分析的代码保留。

## 未擅自修改

- 未更改 Android / Windows / Server 业务逻辑。
- 未更改应用版本号、包名、API 路由或数据格式。
- 未更改 `deploy/compose.yaml` 的端口、镜像和环境变量；该文件当前是 Alpha 测试配置，使用前需核对。
- 未包含 `.git`、`.env`、本地数据目录、日志目录、构建产物或签名密钥。

## 验证边界

本次为结构和文档整理，不等于 Android / Windows 完整构建验收。请在目标开发环境运行 Go 测试、Android 构建和 Windows Tauri 构建后再发布。
