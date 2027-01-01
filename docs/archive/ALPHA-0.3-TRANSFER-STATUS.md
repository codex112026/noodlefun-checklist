# HomeDrop Alpha 0.3.1 — Development status

## Implemented and tested in this build
- Device tokens, pair relationships, active pairing codes, and transfer metadata persist across process restarts using `/app/data/state.json`.
- State is committed atomically.
- Expired pairing codes are discarded on startup.
- Authenticated paired upload, recipient inbox, recipient-only download, and completion remain supported.
- Completion requires a client-computed SHA-256 and the server rechecks the stored file before changing status.
- Multipart upload errors and transfer ID validation are handled.
- GHCR workflow publishes `0.3.1-alpha`, `latest`, and commit-SHA tags.

## Verified
- `go test ./...` passes.

## Not implemented
- Windows send-file and inbox UI integration.
- Windows automatic receiver saving to the configured fixed directory.
- Android share-sheet upload and receiving/save flow.
- Resumable/chunked transfer.
- LAN direct transfer and Cloudflare fallback.

## Deployment note
This remains an alpha server release. Keep `/app/data` mounted persistently. Update the clients' completion request to send the locally computed SHA-256 before relying on completion status.
