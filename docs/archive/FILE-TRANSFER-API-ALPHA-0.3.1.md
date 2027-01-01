# HomeDrop Alpha 0.3.1 — Server API

All endpoints except health require `Authorization: Bearer <device-token>`.

## Pairing
- `POST /api/v1/devices/pairing` JSON `{ "name": "Windows PC" }` returns a token and one-time code.
- `POST /api/v1/devices/claim` JSON `{ "code": "123456", "name": "Android" }` consumes the code and links the devices.
- Device tokens, pair relationships, unexpired pairing codes, and transfer metadata persist in `/app/data/state.json`.

## Upload
`POST /api/v1/files` with `multipart/form-data` part `file`. The authenticated device's paired peer becomes the recipient. The server stores the payload in `/app/data/<id>.bin` and returns metadata including `size` and upload-time `sha256`.

## Inbox and download
- `GET /api/v1/transfers` returns pending transfers addressed to the authenticated recipient.
- `GET /api/v1/transfers/{id}/download` is available only to the intended recipient. The response includes `X-HomeDrop-SHA256`.

## Completion and integrity
After downloading and hashing the exact received bytes on the client, call `POST /api/v1/transfers/{id}/complete` with JSON `{ "sha256": "<64-character-hex-digest>" }`. The server rejects a mismatch with HTTP 422 and independently re-hashes its stored payload before marking the transfer completed. This confirms the client-reported digest matches the upload-time digest and that the server-side stored file has not changed. The server cannot independently inspect the recipient's saved local file; clients must only call complete after verifying their saved file.

## Storage
`/app/data/state.json` contains device tokens and transfer metadata. Keep the mounted data directory persistent and restrict host-side access. State writes are atomic. Do not run multiple server replicas against the same data directory.

## Alpha limitations
No resumable/chunked transfer, client UI integration, automatic expiry/cleanup, LAN direct transfer, or Cloudflare fallback yet.
