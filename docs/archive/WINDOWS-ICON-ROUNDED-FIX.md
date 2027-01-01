# Windows rounded app icon fix

- Replaced `windows/src-tauri/icons/icon.png` with the approved blue-gradient, white-D icon.
- Replaced `windows/src-tauri/icons/icon.ico` with a multi-resolution ICO (16–256 px).
- The outer corners are transparent and rounded; the D artwork and colors are unchanged.
- Tauri bundle configuration already references both icon files, so no configuration change is required.

Rebuild on GitHub Actions using **HomeDrop Windows - Build**. This ZIP contains source and icon assets; it is not a precompiled Windows installer.
