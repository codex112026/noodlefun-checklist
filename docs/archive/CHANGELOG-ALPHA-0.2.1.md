# HomeDrop Alpha 0.2.1

## Android
- Persist Server URL and device name.
- Persist bearer token using Android Keystore-backed EncryptedSharedPreferences.
- Validate stored token at launch via `GET /api/v1/devices/me`.
- Preserve credentials during temporary network/server failures; clear only on HTTP 401/403.
- Add the approved blue-gradient white D launcher icon.
- Keep package name `com.lotus.homedrop` and existing share intent filters.

## Windows
- Persist Server URL, device name and receive directory.
- Store bearer token in Windows Credential Manager.
- Restore and validate device identity at startup.
- Hide main window to system tray on close; tray menu opens or exits HomeDrop.
- Add optional Windows user-level autostart, launching in the tray.
- Replace installer/app/tray icon with the approved D icon.

## Not included
- File transfer UI, background transfer engine, LAN discovery/fallback and resumable transfer remain future work.
