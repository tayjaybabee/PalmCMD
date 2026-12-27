# Relay API Reference (v1.0)

All `/api/v1/*` routes accept only **LAN / Tailscale / loopback** client IPs and require the pairing token:

```http
Authorization: Bearer <PAIRING_TOKEN>
```

Local authority routes (`/local/*`) accept **only `127.0.0.1` / `::1`** plus the per-boot CSRF header `X-Relay-Local-Token`.

## Rule One — Status & Authority Codes

| State / Action | HTTP Status | Meaning |
| --- | --- | --- |
| Valid phone call on active/soft-off item | `200` / `201` | Allowed |
| Invalid or revoked pairing token | `401` | `invalid_token` |
| Phone tries to override computer **Hard Off** (connection or entry) | `403` | `hard_off` / `local_authority` |
| Phone tries to start an entry while connection is **Soft Off** | `409` | Reconnect first |
| Uploading a script that is not `.py` or `.sh` | `400` | `Only .py and .sh script files are allowed.` |
| Non-LAN/Tailscale IP hits helper | `403` | `private_network_only` |

---

## Phone Endpoints (`/api/v1/*`)

### `GET /api/v1/health` *(no auth, private IP only)*
Response `200`:
```json
{ "ok": true, "api_version": "1.0", "hostname": "studio-pc" }
```

### `GET /api/v1/status`
Response `200`:
```json
{
  "api_version": "1.0",
  "hostname": "studio-pc",
  "platform": "Linux",
  "helper_started_at": "2026-12-27T07:00:00+00:00",
  "connection_state": "ACTIVE",
  "connection_changed_by": "computer",
  "connection_changed_at": "2026-12-27T07:00:00+00:00",
  "watchdog_active": true,
  "running_count": 1,
  "scripts": [
    {
      "id": "a1b2c3d4e5f6",
      "name": "Heartbeat worker",
      "category": "script",
      "filename": "heartbeat.py",
      "command_text": null,
      "status": "running",
      "pid": 48210,
      "last_started_at": "2026-12-27T07:05:12+00:00",
      "last_check_result": "started and still running (PID 48210)",
      "autostart": true,
      "stop_source": "none",
      "desired_state": "running",
      "created_by": "phone",
      "created_at": "2026-12-27T07:04:50+00:00"
    }
  ],
  "commands": []
}
```

### `POST /api/v1/connection/kill` *(Soft Off)*
Stops phone control and pauses the watchdog. **Already-running processes keep running unmanaged.**
Response `200`: `{ "message": "Connection killed by phone (soft off)...", "status": { ... } }`
Response `403` if already killed locally (`HARD_OFF`).

### `POST /api/v1/connection/reconnect`
Re-enables connection & watchdog **only from `SOFT_OFF`**.
Response `200`: `{ "message": "Connection and watchdog are active.", "status": { ... } }`
Response `403` if killed locally (`HARD_OFF`).

### `POST /api/v1/scripts/upload`
Request:
```json
{
  "name": "Heartbeat worker",
  "filename": "heartbeat.py",
  "content": "import time\nwhile True:\n    time.sleep(5)\n",
  "autostart": true
}
```
Response `201`: `{ "message": "Uploaded heartbeat.py.", "entry": { ... } }`
Rejects extensions other than `.py` or `.sh` with `400`.

### `POST /api/v1/commands`
Request:
```json
{
  "name": "Local file server",
  "command_text": "python3 -m http.server 8080",
  "autostart": false
}
```
Response `201`: `{ "message": "Added command Local file server.", "entry": { ... } }`

### `POST /api/v1/entries/{id}/start` & `POST /api/v1/entries/{id}/restart`
Starts (or restarts) the process, waits `2.5s`, checks the PID, and responds:
```json
{
  "message": "started and still running (PID 48210)",
  "entry": { "status": "running", "pid": 48210, "last_check_result": "started and still running (PID 48210)" }
}
```
Or if it exited quickly:
```json
{
  "message": "started and already exited (exit code 1)",
  "entry": { "status": "stopped", "pid": null, "last_check_result": "started and already exited (exit code 1)" }
}
```
Returns `403` if the entry or connection was hard-stopped on the target computer.

### `POST /api/v1/entries/{id}/stop` *(Soft Off)*
Stops the process and sets `stop_source = "phone"`. Phone can start it again.

### `POST /api/v1/entries/{id}/autostart`
Request: `{ "autostart": true }`

### `DELETE /api/v1/entries/{id}`
Deletes an entry (blocked with `403` if hard-stopped locally).

---

## Local Computer Authority Endpoints (`/local/*`, localhost only)

- `GET /local/status` — includes `pairing_token`, `suggested_addresses`, and `scripts_dir`
- `POST /local/connection/kill` — **Hard Off** (phone cannot reconnect; autostart disabled)
- `POST /local/connection/reconnect` — overrides any off state back to `ACTIVE`
- `POST /local/token/rotate` — revokes old token immediately and generates a new one
- `POST /local/scripts/create` — creates `.py` or `.sh` script locally
- `POST /local/scripts/{id}/open` (via `/local/entries/{id}/open`) — opens script in local editor
- `POST /local/commands` — adds command entry locally
- `POST /local/entries/{id}/{start|restart|stop|autostart}` — local stop sets **Hard Off**
- `DELETE /local/entries/{id}` — always allowed locally
