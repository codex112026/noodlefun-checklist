
## Folder ZIP sending (development)

- Added Windows folder picker and folder-to-ZIP sender path; folder drops and Explorer context sends are handled by the same sender pipeline.
- Added Android Storage Access Framework folder picker and streaming cache ZIP generation.
- ZIPs use the existing resumable upload path; temporary ZIPs are removed after successful upload and retained after failure for retry.
- Build and real-device validation are pending; see `FOLDER-ZIP-SENDING.md`.
