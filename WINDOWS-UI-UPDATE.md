# Windows UI Update

This update refreshes the Windows client interface only.

## Included
- Compact dark interface with blue accent color.
- Sidebar navigation: Overview, Devices, Transfer history, Settings.
- Drag-and-drop sending area and file/folder picker actions.
- Transfer progress rows with percentage and existing retry/pickup-link actions.
- Device pairing and identity display.
- Separate send and receive history sections.
- Settings for receive directory, auto-start, server/LAN URL, Explorer context menu, and updates.

## Compatibility
- Existing React state, Tauri invoke commands, Rust backend, and API calls are retained.
- No Android or Server files are intentionally changed.
- Existing version numbers are unchanged.
- This is a UI pass; tray behavior and global shortcut behavior remain whatever the existing native backend currently implements.

## Build note
The source archive does not contain `windows/package-lock.json`. `npm ci` therefore cannot be used until a lockfile is generated. The local dependency install did not complete in this environment, so a full TypeScript/Vite/Tauri build has not been verified here. GitHub Actions should run the existing `npm install` workflow and expose any remaining compile issues.
