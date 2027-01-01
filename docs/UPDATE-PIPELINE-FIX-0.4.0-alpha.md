# HomeDrop 更新链路修复记录（0.4.0-alpha 客户端 / 0.5.1-alpha Server）

## 已修复

1. Windows 自动更新改用 Tauri NSIS updater 归档 `homedrop-windows-update.nsis.zip` 及其 `.sig`，不再错误地把手动安装用 `setup.exe` 当作 updater 签名文件。
2. Release Workflow 发布六个固定资产，并检查 Windows updater 归档、签名和 `updaterSigned=true`。
3. Android Release 构建缺少固定 keystore 时由 Gradle 直接失败，不再回退到 Debug 签名。
4. Android、Windows Tauri、Cargo 和 npm 版本统一为 `0.4.0-alpha`；Release Workflow 继续检查客户端版本与 tag 一致。
5. Server 校验 Android / Windows metadata 版本必须与 Release tag 一致。
6. Server 更新缓存保留当前版本和前一个版本目录，避免每次同步都立即删除上一份缓存。
7. Server Docker workflow 发布 `0.5.1-alpha` 和 `latest`；部署 Compose 模板固定使用 `latest`。
8. Compose 模板通过 `${HOMEDROP_GITHUB_TOKEN:-}` 注入只读 GitHub Token；新增不含真实凭证的 `.env.example`。
9. 更新机制文档按当前 API 和资产命名重写。

## 验证

- `go test ./...`：通过。
- `go vet ./...`：通过。
- Android / Windows / Release / Server Compose YAML：解析通过。
- Tauri config / npm package JSON：解析通过。
- Windows updater 公钥：Base64 解码成功，格式包含 minisign public-key 内容。

## 发布前仍需人工确认

- 必须确认 GitHub Secret `TAURI_SIGNING_PRIVATE_KEY` 与 `windows/src-tauri/tauri.conf.json` 内的 `plugins.updater.pubkey` 属于同一密钥对。仅检查 `.sig` 文件存在不能证明密钥配对正确。
- 必须在 GitHub Actions Windows Runner 实际运行一次签名构建，确认当前 Tauri CLI 版本生成 `.nsis.zip` 与 `.nsis.zip.sig`。本地环境没有 Windows Runner，未执行该平台构建。
- iStoreOS 生产 Compose 需要把 `HOMEDROP_GITHUB_TOKEN` 环境变量注入容器。不要把真实 Token 提交到仓库或发到聊天中。

## 部署注意

这次只修改源码包，不会自动修改 GitHub 仓库或 iStoreOS 生产容器。Server 镜像由 GitHub Actions 构建并推送到 `ghcr.io/lotusvienna/lotus-homedrop-server:latest`；生产端仍需在 Actions 成功后执行 `docker compose pull && docker compose up -d`。
