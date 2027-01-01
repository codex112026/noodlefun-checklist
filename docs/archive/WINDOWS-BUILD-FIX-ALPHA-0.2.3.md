# HomeDrop Alpha 0.2.3 — Windows NSIS-only build

## Diagnosis
The uploaded Windows Actions log shows:
- npm dependency installation succeeded.
- Rust/Tauri release executable compilation succeeded.
- NSIS bundling started.
- The build then failed during the subsequent WiX/MSI bundling stage with `Couldn't find a .ico icon`.

The repository contains `windows/src-tauri/icons/icon.ico` and declares it in `bundle.icon`. Rather than continue blocking the Windows deliverable on the MSI/WiX icon integration, this patch limits the Windows build to the NSIS installer.

## Changes
- `windows/src-tauri/tauri.conf.json`: bundle targets set to `nsis`.
- `.github/workflows/windows-build.yml`: explicitly builds `--bundles nsis` and uploads only the generated `.exe` installer.
- Existing Android and Server files are preserved unchanged.

## Expected artifact
`homedrop-windows-alpha02-nsis` containing `HomeDrop_0.2.0_x64-setup.exe` (exact filename may follow the Tauri product/version configuration).

MSI is intentionally deferred. This does not claim MSI support is fixed.
