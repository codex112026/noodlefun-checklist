# HomeDrop Alpha 0.3.2 — Tauri Cargo package metadata fix

## Root cause confirmed from uploaded Actions log and latest source ZIP

The Tauri CLI successfully parsed `tauri.conf.json` and printed:
- productName: HomeDrop
- version: 0.2.0
- identifier: com.lotus.homedrop.windows

It then failed in RustAppSettings because `windows/src-tauri/Cargo.toml` had no `[package]` section. Tauri CLI loads Cargo metadata from the Tauri Rust project manifest and requires package metadata. This caused:
`No package info in the config file`

The latest source ZIP had a Cargo.toml beginning with `[build-dependencies]`; the earlier source had `[package]`, but it was lost in the later ZIP.

## Changes
- Restored `[package]` with name, version, description, authors, edition.
- Kept `tauri`, `tauri-plugin-dialog`, and `tauri-plugin-store` under `[dependencies]`.
- Synced `tauri.conf.json` version to `0.3.0`.
- Preserved the current NSIS-only target and icon configuration.

## Expected result
Tauri CLI should now find Cargo package metadata and proceed to frontend/Rust build. This resolves the specific `No package info in the config file` error; later compilation errors, if any, must be assessed from the next Actions log.
