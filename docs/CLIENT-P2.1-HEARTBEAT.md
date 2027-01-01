# 当前 R5 行为

下列 P2.1 参数仅代表历史版本。现行以 docs/r5/THREE-ENDS.md 及 docs/API-CONTRACT.md 为准。Windows 约 25 秒，Android 前台约 30 秒，后台省电由 JobScheduler 调度。在线租期 55 秒，待机记录的时限 45 分钟。

# HomeDrop Client P2.1 — Heartbeat Integration

Version: Windows `0.4.5-alpha`; Android fallback version `0.4.5-alpha`; Server `0.5.2-alpha`.

## Behavior

- Windows sends an authenticated `POST /api/v1/devices/heartbeat` every 35 seconds while HomeDrop remains resident in the system tray.
- Android sends an authenticated heartbeat every 30 seconds while the app is active. The existing foreground receive service also sends heartbeats during its receive polling loop, so background receiving devices remain visible while that service is running.
- Both clients send their platform (`windows` / `android`) in the heartbeat body. The server updates platform metadata for existing devices as well as newly paired devices.
- Heartbeats use the existing device token. No re-pairing is required.
- Network failures are non-fatal. The clients retry on the next cycle; they do not erase the token or interrupt file transfers.
- The server's existing 90-second presence window remains authoritative.

## Android background behavior

Android does not keep an ordinary background process alive indefinitely. When HomeDrop is active, it sends heartbeats from the app loop. When the app is backgrounded and its existing foreground receive service is running, that service sends heartbeats. If the user disables background receiving and closes the app, the device may correctly appear offline after 90 seconds.

## Cloudflare and transfer traffic

Heartbeat requests are small control-plane API calls. They do not upload file contents. Existing LAN/public server resolution remains in place. This change does not route file payloads through a new Cloudflare path.

## Verification

- Go server tests, race tests, and `go vet` cover the server heartbeat and persisted presence API.
- Windows Rust and Android Gradle builds must be run in the respective CI/build environments; those toolchains are not installed in the current editing environment.
- Deployment acceptance: verify both devices appear online, stop one client's heartbeat and wait more than 90 seconds, restore connectivity, and confirm it returns online without re-pairing.
