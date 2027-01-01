# HomeDrop Alpha 0.2 — iStoreOS isolated test deployment

This deployment is deliberately separate from the existing Alpha 0.1 production service.

## 1. GitHub build

Commit the `server/` changes and `.github/workflows/server-build.yml` to `main`.
Wait for **HomeDrop Server - Build and Publish** to finish successfully. It publishes:

`ghcr.io/lotusvienna/lotus-homedrop-server:0.2.0-alpha`

Do not use `latest` for this test deployment.

## 2. iStoreOS preparation

Run on iStoreOS. This does not clone or build source code on the router.

```sh
mkdir -p /mnt/apps/homedrop-alpha02/data
cd /mnt/apps/homedrop-alpha02
```

Create `/mnt/apps/homedrop-alpha02/compose.yaml` with:

```yaml
services:
  homedrop-server-alpha02:
    image: ghcr.io/lotusvienna/lotus-homedrop-server:0.2.0-alpha
    container_name: homedrop-server-alpha02
    restart: unless-stopped
    init: true
    ports:
      - "8789:8788"
    environment:
      TZ: Europe/Vienna
      HOMEDROP_LISTEN: ":8788"
      HOMEDROP_DATA_DIR: /app/data
    volumes:
      - ./data:/app/data
    security_opt:
      - no-new-privileges:true
```

Then:

```sh
docker compose pull
docker compose up -d
docker compose ps
docker logs --tail 50 homedrop-server-alpha02
```

## 3. Verify from Windows PowerShell

Health endpoint:

```powershell
Invoke-RestMethod "http://192.168.100.1:8789/api/v1/health"
```

Expected version: `0.2.0-alpha`.

Create pairing code (this is the actual API implemented by this source; it is NOT `/api/v1/pairing/create`):

```powershell
Invoke-RestMethod -Method Post -Uri "http://192.168.100.1:8789/api/v1/devices/pairing" -ContentType "application/json" -Body '{"name":"Windows PC"}'
```

Expected: HTTP 201 and JSON containing `code`, `token`, `expiresIn`, `deviceName`.

The Windows and Android clients in this source use:
- `POST /api/v1/devices/pairing` with `{ "name": "..." }`
- `POST /api/v1/devices/claim` with `{ "code": "...", "name": "..." }`
- `GET /api/v1/devices/me` with `Authorization: Bearer <token>`

Set the Windows app Server URL to:

`http://192.168.100.1:8789`

Do not change the existing production container on port 8788 or Cloudflare Tunnel route.

## Important limitations of this Alpha 0.2 server

- Pairing codes and device tokens are held in memory and are lost when the container restarts.
- File metadata/listing and recipient routing are not implemented yet.
- This Alpha 0.2 test server is not ready to replace production.
