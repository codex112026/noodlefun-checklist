# HomeDrop Windows Build Fix — Alpha 0.2.2

## Findings from uploaded GitHub Actions logs

1. Earlier run (commit `2d0a371622791813348583976df7b84e90e1c3f8`) stopped at `actions/setup-node` because the workflow requested npm caching with `windows/package-lock.json`, which did not exist.
2. Newer run successfully passed Node setup, installed dependencies, compiled the Rust/Tauri executable, and started bundling both NSIS and MSI packages. It then failed with `Couldn't find a .ico icon`.
3. The repository already contains `windows/src-tauri/icons/icon.ico`, but `tauri.conf.json` did not declare the icon under `bundle.icon`. This patch adds the explicit icon paths.

## Change
- `windows/src-tauri/tauri.conf.json`: adds:
  `"icon": ["icons/icon.ico", "icons/icon.png"]`

The Windows workflow in this source ZIP has no npm cache setting, so the earlier missing-lockfile failure is already addressed.

## Next step
Commit the updated `windows/src-tauri/tauri.conf.json` to `main`, then rerun `HomeDrop Windows - Build`.
