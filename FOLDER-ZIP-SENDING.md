# HomeDrop folder ZIP sending (development)

## Behavior

- Windows: use **选择文件夹（自动 ZIP）**, drag a folder onto the window, or send a folder from Explorer context-menu/CLI. The sender creates a temporary ZIP and uploads it through the existing resumable upload API.
- Android: use **选择文件夹（自动 ZIP）**. The Android Storage Access Framework grants access to the selected tree; HomeDrop streams its files into a cache ZIP and enqueues that ZIP through the existing uploader.
- Normal single-file and multi-file sharing behavior is unchanged.
- ZIP entries retain the selected folder name and relative subfolder structure. Original source files are never modified.
- Temporary ZIPs are deleted after successful upload. Failed uploads retain the ZIP so the existing retry action can resume.

## Notes

Compression streams file data rather than loading complete files into memory. Android ZIP uses `java.util.zip.ZipOutputStream`; ZIP64 behavior for extremely large individual files depends on the Android runtime implementation and still requires device validation. The Windows ZIP implementation uses the Rust `zip` 0.6 crate with DEFLATE.

## Validation status

Source changes are in place. Build validation has not completed in this environment because Rust/Cargo and the Android Gradle wrapper are unavailable, and the Windows Node dependencies are not installed. Real-device tests are still required for SAF providers, large folders, Chinese filenames, empty directories, retry cleanup, drag/drop, and Explorer context-menu sending.
