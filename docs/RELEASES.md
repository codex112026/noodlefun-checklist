> R5 当前入口见 [构建与验证](../BUILD-VERIFICATION.md)、[接口增量](API-CONTRACT.md) 和 [恢复手册](r5/RECOVERY.md)。下列旧版构建、发布和密钥指令仅供历史追溯。

# Release procedure

## Repository

Private GitHub repository: `lotusVienna/lotus-homedrop`.

Use semantic versions and separate channels:
- `1.0.0-alpha.1`
- `1.0.0-beta.1`
- `1.0.0`

## Release assets

Each release should contain:
- Android APK
- Windows installer
- Tauri updater bundle(s) for supported architectures
- Tauri signature files / updater metadata
- SHA-256 checksums
- Release notes

Use stable Android application ID and signing certificate across upgrades.

## GitHub Actions

Use GitHub Actions `GITHUB_TOKEN` for CI publishing when possible; grant only the workflow permissions it needs (for example `contents: write` for creating a release). This is separate from the server-side read-only PAT used by HomeDrop to retrieve private release assets.

Do not store signing private keys in the repository. Use protected GitHub Actions secrets or an offline release machine. Restrict who can trigger release workflows.

## Server synchronization

The future update manager periodically checks private Releases via GitHub API, caches release metadata and assets, and serves them through authenticated HomeDrop endpoints. A client must never receive the GitHub PAT or a private GitHub asset URL.
