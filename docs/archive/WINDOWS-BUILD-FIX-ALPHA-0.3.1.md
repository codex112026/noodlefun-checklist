# Alpha 0.3.1 — Windows build fix

## Root cause from uploaded Actions log

The Windows workflow checked out commit `ad16d867afcf0aa96b1c0da0d32a70ccafd038c5`.
Node setup and `npm install` succeeded. Tauri failed before compiling Rust because `cargo metadata` parsed `windows/src-tauri/Cargo.toml` and reported:

`invalid type: string "2", expected an array or map`

The two Tauri plugin dependencies had been appended after `[features]`, so Cargo interpreted them as feature values rather than dependencies.

## Fixes

1. Moved `tauri-plugin-dialog = "2"` and `tauri-plugin-store = "2"` into `[dependencies]`.
2. Added `windows/src-tauri/capabilities/default.json` with the required `dialog:allow-open` and `store:default` permissions for Tauri v2.

No Server or Android source was changed.

## Expected next build

The previous failure at `cargo metadata` should be cleared. The next run may reveal further Rust/Tauri API or frontend type errors; those must be fixed from the new log rather than assumed resolved.
