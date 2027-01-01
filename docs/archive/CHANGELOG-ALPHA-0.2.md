# HomeDrop Alpha 0.2 — development snapshot

## Added
- Go server pairing create/claim flow with five-minute one-time pairing codes and bearer tokens.
- Authenticated device identity endpoint.
- Authenticated multipart file upload and authenticated file download with SHA-256 metadata.
- Go tests covering pairing, one-time code use, auth enforcement and upload/download byte integrity.
- Android Gradle + Kotlin/Compose project using the fixed `com.lotus.homedrop` application ID and Android share intent registration.
- Windows Tauri 2 + React + TypeScript project with pairing and token validation UI.
- CI workflows for Android debug APK and Windows bundle builds.
- Separate test deployment compose on host port 8789; production 8788 deployment is not changed.

## Known limitations
- Pairing codes and device tokens are in-memory only and are cleared on server restart.
- Android share intent receives a URI but does not yet upload its content.
- Windows has no background receiver or system tray.
- Transfer is whole-file multipart, not chunked/resumable; there are no transfer events or acknowledgements.
- No device revocation, persistent device registry, rate limiting, update proxy, signed production build, or automatic app updater.
- Android/Windows native builds have not been executed in this build environment; use the provided GitHub Actions workflows to verify them.


## Alpha 0.2.1 build fixes

- Android workflow no longer invokes the obsolete Android SDK `tools` package through setup-android.
- Android workflow installs the required Android 35 platform and build-tools explicitly.
- Updated setup-java to v5.
- Added the Windows Tauri `icon.ico` resource required by the Windows build.
