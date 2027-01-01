# HomeDrop Alpha 0.3 — Development Build

## Confirmed product decision

Windows receive directory:
- User selects a fixed directory in Settings.
- The selected directory is persisted in the Tauri Store (`settings.json`).
- The application does not ask for a destination on every incoming file.
- The directory can be changed at any time.
- The first-run UI asks the user to select a directory.

Android receive behavior remains user-directed through Android's system document picker in the later transfer implementation.

## Included in this development ZIP

- Preserves the uploaded Alpha 0.2 source tree and pairing API/UI.
- Adds Tauri v2 dialog plugin for native Windows folder selection.
- Adds Tauri v2 store plugin for persistent receive-directory settings.
- Adds Windows Settings UI for choosing and displaying the fixed receive directory.
- Updates Windows application label to Alpha 0.3 Dev.

## Not yet implemented / not claimed as complete

- Actual automatic inbound file delivery into the selected directory.
- Android share-sheet upload and receiving/saving workflow.
- Device-to-device transfer routing and inbox/list API.
- Chunked upload, resumable transfer, integrity acknowledgement.
- LAN discovery/direct transfer and Cloudflare fallback.
- Device revocation, persistent pairing/token database, production hardening.

The current server's Alpha 0.2 API is retained. The receive-directory setting is groundwork for the Windows receiver; it is not itself a working file-transfer receiver.

## Build

Windows:
- `cd windows`
- `npm install`
- `npm run tauri -- build --bundles nsis`

Android:
- Existing Alpha 0.2 Android project is retained unchanged.
- Use the existing Android GitHub Actions workflow.

Server:
- Existing Alpha 0.2 server is retained unchanged.
- Do not deploy this development ZIP to production as a completed Alpha 0.3 service.
