# HomeDrop Server Alpha 0.3.1

## Changes
- Persist device tokens, pairing relationships, unexpired pairing codes, and transfer metadata in `/app/data/state.json`.
- Write state atomically using a temporary file, fsync, and rename.
- Restore persisted state at startup and discard expired pairing codes.
- Require the receiving client to submit its locally calculated SHA-256 when completing a transfer.
- Verify the stored file against the upload-time SHA-256 before marking a transfer completed.
- Reject malformed/oversized multipart uploads and validate transfer IDs before file access.
- Publish server images with `0.3.1-alpha`, `latest`, and commit-SHA tags.

## Compatibility note
The completion endpoint now requires JSON `{ "sha256": "<64-character-hex-digest>" }`. The receiving client must hash the downloaded bytes and submit that digest. Existing Alpha 0.3 clients that POST an empty completion body must be updated before they can complete transfers.

## Remaining limitations
- No resumable/chunked upload.
- No client-side Android/Windows transfer UI integration in this release.
- No LAN direct transfer or Cloudflare fallback.
- Persistent state is a single JSON file; it is suitable for this alpha's single-process server, not concurrent multi-instance deployment.
