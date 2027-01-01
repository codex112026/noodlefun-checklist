# HomeDrop Alpha 0.3 — File Transfer API (server foundation)

All endpoints except health require `Authorization: Bearer <device-token>`.

## Pairing relationship
`POST /api/v1/devices/pairing` creates the initiating device token and a one-time 6-digit code (5 minute expiry).
`POST /api/v1/devices/claim` consumes the code, issues the second device token, and links the two tokens as a pair.

The current implementation supports one paired peer per pairing operation. A later device-management iteration will replace this with persistent device IDs and multi-device pairing.

## Upload to paired peer
`POST /api/v1/files`
- Content-Type: multipart/form-data
- Required part: `file`
- The server routes the uploaded file to the authenticated device's paired peer.
- Response: file metadata including ID, name, size, SHA-256, sender/recipient names, and pending status.
- Returns 409 when the device has no paired peer.

## Recipient inbox
`GET /api/v1/transfers`
Returns `{ "items": [...] }` for pending transfers addressed to the authenticated recipient token.

## Download
`GET /api/v1/transfers/{id}/download`
Only the paired recipient token can download a pending transfer. Response includes `X-HomeDrop-SHA256`.

## Complete
`POST /api/v1/transfers/{id}/complete`
Only the recipient token can mark the transfer completed.

## Alpha 0.3 limitations
- Pairings, tokens, and transfer metadata are currently in memory; restart loses them.
- Files are stored in the configured data directory; no automatic expiry/cleanup is implemented yet.
- This is server-side routing groundwork. Windows/Android UI integration, resumable chunk transfer, end-to-end file-save flows, LAN direct transfer, and Cloudflare fallback remain subsequent tasks.
