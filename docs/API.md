# Relay API Reference (v1.1)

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
| Uploading an unsupported script type | `400` | Allowed: `.py`, `.sh`, `.bash`, `.zsh`, `.fish`, `.ps1`, `.bat`, `.cmd` |
| Non-LAN/Tailscale IP hits helper | `403` | `private_network_only` |

---

## Phone Endpoints (`/api/v1/*`)

### `GET /api/v1/health` *(no auth, private IP only)*
Response `200`:
```json
{ "ok": true, "api_version": "1.1", "hostname": "studio-pc", "platform": "Windows" }
```

### `GET /api/v1/status`
Response `200`:
```json
{
  "api_version": "1.1",
  "hostname": "studio-pc",
  "platform": "Windows",
  "helper_started_at": "2026-12-27T07:00:00+00:00",
  "connection_state": "ACTIVE",
  "connection_changed_by": "computer",
  "connection_changed_at": "2026-12-27T07:00:00+00:00",
  "watchdog_active": true,
  "running_count": 1,
  "available_shells": [
    { "id": "auto", "label": "Default (cmd)", "available": true },
    { "id": "pwsh", "label": "PowerShell 7 (pwsh)", "path": "C:\\Program Files\\PowerShell\\7\\pwsh.exe", "available": true },
    { "id": "powershell", "label": "Windows PowerShell", "path": "C:\\Windows\\System32\\WindowsPowerShell\\v1.0\\powershell.exe", "available": true },
    { "id": "cmd", "label": "Command Prompt (cmd)", "path": "C:\\Windows\\System32\\cmd.exe", "available": true }
  ],
  "tracked_pids": [
    {
      "entry_id": "a1b2c3d4e5f6",
      "name": "Heartbeat worker",
      "category": "script",
      "shell": "python",
      "pid": 48210,
      "root_name": "python3",
      "child_pids": [48215, 48221],
      "child_count": 2,
      "active_children_count": 2,
      "orphaned_children_count": 0,
      "process_chain": [
        { "pid": 48210, "ppid": 1200, "name": "python3", "cmdline": "python3 -u heartbeat.py", "depth": 0, "alive": true, "orphaned": false },
        { "pid": 48215, "ppid": 48210, "name": "sh", "cmdline": "sh -c sleep 60", "depth": 1, "alive": true, "orphaned": false },
        { "pid": 48221, "ppid": 48215, "name": "sleep", "cmdline": "sleep 60", "depth": 2, "alive": true, "orphaned": false }
      ],
      "status": "running",
      "uptime_seconds": 128,
      "started_at": "2026-12-27T07:05:12+00:00"
    }
  ],
  "scripts": [
    {
      "id": "a1b2c3d4e5f6",
      "name": "Heartbeat worker",
      "category": "script",
      "filename": "heartbeat.py",
      "command_text": null,
      "shell": "python",
      "status": "running",
      "pid": 48210,
      "last_pid": 48210,
      "child_pids": [48215, 48221],
      "active_children_count": 2,
      "orphaned_children_count": 0,
      "process_chain": [
        { "pid": 48210, "ppid": 1200, "name": "python3", "cmdline": "python3 -u heartbeat.py", "depth": 0, "alive": true, "orphaned": false },
        { "pid": 48215, "ppid": 48210, "name": "sh", "cmdline": "sh -c sleep 60", "depth": 1, "alive": true, "orphaned": false },
        { "pid": 48221, "ppid": 48215, "name": "sleep", "cmdline": "sleep 60", "depth": 2, "alive": true, "orphaned": false }
      ],
      "last_exit_code": null,
      "uptime_seconds": 128,
      "last_started_at": "2026-12-27T07:05:12+00:00",
      "last_check_result": "started and still running (PID 48210)",
      "pid_history": [
        {
          "pid": 48210,
          "started_at": "2026-12-27T07:05:12+00:00",
          "ended_at": null,
          "status": "running",
          "exit_code": null,
          "trigger": "phone",
          "child_pids": [48215, 48221],
          "chain": []
        }
      ],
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
  "filename": "heartbeat.ps1",
  "content": "while ($true) { Write-Output 'alive'; Start-Sleep 5 }\n",
  "autostart": true
}
```
Response `201`: `{ "message": "Uploaded heartbeat.ps1.", "entry": { ... } }`
Allowed extensions: `.py`, `.sh`, `.bash`, `.zsh`, `.fish`, `.ps1`, `.bat`, `.cmd`. Other extensions return `400`.

### `POST /api/v1/commands`
Request:
```json
{
  "name": "System info",
  "command_text": "Get-Process | Select-Object -First 5",
  "shell": "pwsh",
  "autostart": false
}
```
Supported `shell` values: `auto`, `pwsh`, `powershell`, `cmd`, `bash`, `sh`, `zsh`, `fish`.
Response `201`: `{ "message": "Added command System info.", "entry": { ... } }`

### `POST /api/v1/entries/{id}/start` & `POST /api/v1/entries/{id}/restart`
Starts (or restarts) the process with combined stdout/stderr logging, waits `2.5s`, checks the PID, and responds:
```json
{
  "message": "started and still running (PID 48210)",
  "entry": { "status": "running", "pid": 48210, "child_pids": [], "last_check_result": "started and still running (PID 48210)" }
}
```
Returns `403` if the entry or connection was hard-stopped on the target computer.

### `POST /api/v1/entries/{id}/stop` *(Soft Off)*
Terminates the full process tree (`taskkill /T /F` on Windows, `killpg` on Linux/macOS) and sets `stop_source = "phone"`.

### `GET /api/v1/entries/{id}/output`
Returns the latest stdout/stderr console output (up to 64 KB tail) along with refreshed PID & child PID info:
```json
{
  "entry": { ... },
  "output": "alive\n",
  "byte_size": 6,
  "truncated": false,
  "updated_at": "2026-12-27T07:05:15+00:00"
}
```
Blocked with `403` if connection is `HARD_OFF`.

### `POST /api/v1/entries/{id}/output/clear`
Clears the saved console output buffer for that entry.

### `POST /api/v1/entries/{id}/autostart`
Request: `{ "autostart": true }`

### `DELETE /api/v1/entries/{id}`
Deletes an entry and its log file (blocked with `403` if hard-stopped locally).

---

## Local Computer Authority Endpoints (`/local/*`, localhost only)

- `GET /local/status` — includes `pairing_token`, `address_entries` (each with `interface`, `ip`, `url`, `label`, `kind`, `virtual`, `recommended`), `suggested_addresses`, `available_shells`, `tracked_pids`, and `scripts_dir`
- `POST /local/connection/kill` — **Hard Off** (phone cannot reconnect; autostart disabled)
- `POST /local/connection/reconnect` — overrides any off state back to `ACTIVE`
- `POST /local/token/rotate` — revokes old token immediately and generates a new one
- `POST /local/scripts/create` — creates a `.py`, `.ps1`, `.sh`, `.bash`, `.zsh`, `.fish`, `.bat`, or `.cmd` script locally
- `POST /local/entries/{id}/open` — opens script in local editor
- `POST /local/commands` — adds command entry locally (with `shell` choice)
- `GET /local/entries/{id}/output` — reads live/recent stdout & stderr console output
- `POST /local/entries/{id}/output/clear` — clears console output log
- `POST /local/entries/{id}/{start|restart|stop|autostart}` — local stop sets **Hard Off**
- `DELETE /local/entries/{id}` — always allowed locally
