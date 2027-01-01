> R5 当前入口见 [构建与验证](../BUILD-VERIFICATION.md)、[接口增量](API-CONTRACT.md) 和 [恢复手册](r5/RECOVERY.md)。下列旧版构建、发布和密钥指令仅供历史追溯。

# Private GitHub repository with in-app updates

## Decision

Keep `lotusVienna/lotus-homedrop` private. Do not make the repository or release assets public merely to enable updates.

The clients must never call the private GitHub API directly and must never contain a GitHub Personal Access Token (PAT).

## Architecture

1. Android APK and Windows Tauri updater artifacts are published as assets of a private GitHub Release.
2. HomeDrop Server on iStoreOS calls the GitHub Releases API using a Fine-grained PAT.
3. The server reads release metadata and downloads the required assets using the PAT.
4. The server caches the assets on persistent storage and exposes authenticated HTTPS update endpoints.
5. Clients authenticate to HomeDrop Server with their paired-device credentials.
6. Windows receives a Tauri updater manifest and signed installer artifact from the HomeDrop server.
7. Android receives APK metadata and the APK from the HomeDrop server, validates package ID and signing certificate, then opens Android's installer flow.

The server-side proxy/cache is intentional: it prevents GitHub credentials from reaching clients and avoids relying on clients being able to access private release assets.

## GitHub setup

Create a Fine-grained Personal Access Token for the server:
- Resource owner: `lotusVienna`
- Repository access: Only `lotus-homedrop`
- Repository permissions: Contents = Read-only
- No Actions, Administration, Issues, Pull requests or write permissions required for reading Releases.
- Set an expiration and document a rotation date.

GitHub's Releases API and release assets are accessible through repository contents/release APIs with appropriate repository access. The server implementation must handle GitHub API rate limits, pagination, missing assets and token expiry.

Do not use a classic broad-scope token if a fine-grained token is sufficient.

## iStoreOS secret placement

Store the PAT only in the server's environment or a root-readable secret file on iStoreOS. For the initial Compose template, `deploy/.env` is ignored by Git and should be permission-restricted (`chmod 600`). Do not:
- put the PAT in Android or Windows code;
- put it in Docker build args;
- bake it into the Docker image;
- print it in logs;
- commit `.env`;
- expose it through any API response.

For stronger isolation, use a root-readable secret file mounted read-only and have the server read the file. The Compose template reserves `/run/homedrop-secrets`.

## Update metadata contract

### Android response (example)

```json
{
  "channel": "stable",
  "latestVersion": "1.2.0",
  "versionCode": 10200,
  "minimumSupportedVersion": "1.0.0",
  "releaseNotes": "Bug fixes and improvements",
  "assetId": "android-1.2.0",
  "sha256": "HEX_SHA256",
  "size": 12345678
}
```

The actual download URL should be a HomeDrop server URL requiring device authentication, not a GitHub URL.

### Windows Tauri updater manifest

The HomeDrop server serves a Tauri-compatible manifest at:

`GET /api/v1/updates/windows/{channel}/latest.json`

The manifest contains the version, notes, publication date, platform-specific signed artifact URL and Tauri signature. The artifact URL points back to the authenticated HomeDrop server. Confirm the selected Tauri updater version's exact manifest schema during implementation.

## Android signing and install behavior

- Keep one stable Android application ID.
- Use the same Android signing certificate for all in-place updates.
- Back up the Android signing keystore and recovery credentials securely.
- Never commit the keystore or passwords.
- Verify APK package identity and signing certificate before install.
- Ordinary sideloaded APK installation requires the user's Android system confirmation and may require the user to allow installs from HomeDrop. Do not promise silent installation.
- If distributing through Google Play later, use Play's in-app update flow instead.

## Windows Tauri signing

- Generate the Tauri updater signing keypair.
- Embed only the public verification key in the Windows app configuration.
- Keep the private updater key outside GitHub and outside the app package.
- Store it in a protected release environment or offline release machine.
- Sign each update artifact and publish the matching signature/manifest.
- The server proxies the signed artifact unchanged; it must not modify the bytes after signing.

## Channels

- `alpha`: internal development builds
- `beta`: pre-release testing
- `stable`: production releases

Clients select a channel in Settings. Server must enforce channel compatibility and must not silently downgrade clients.

## Update safety

- Show release notes and allow postponement.
- Rate-limit background checks.
- Never interrupt an active file transfer; defer installation/restart when necessary.
- Preserve device identity, settings and transfer queue outside replaceable app files.
- Verify cryptographic signatures before installation.
- Provide retry and clear error messages.
- Do not force-install an update without explicit user policy and user-facing warning.
