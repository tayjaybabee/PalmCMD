# Relay v1 Setup Guide

Relay has two parts:
1. **Helper** (`helper/helper.py`) — runs on your target computer (macOS, Linux, or Windows). Requires Python 3.9+ with **no pip packages**.
2. **Phone app** (`Relay`) — connects to the helper over **LAN or Tailscale only**.

## 1. Install & start the helper on your target computer

Copy the `helper/` folder to your target computer and run:

```bash
python3 helper/helper.py
```

The terminal prints:
- Local authority console: `http://127.0.0.1:8765`
- Suggested LAN / Tailscale addresses (e.g. `http://192.168.1.42:8765`, `http://100.88.12.5:8765`)
- One-time **pairing token**

Open `http://127.0.0.1:8765` in a browser on that same computer for the local authority console (OS light/dark theme supported, with manual override).

## 2. Pair the phone app

1. Open **Relay** on your phone.
2. Tap **Target computer** (gear icon).
3. Enter a display name (e.g. `Home Desktop`).
4. Add your addresses in priority order — e.g. LAN address **first**, Tailscale address **second**.
5. Paste the **pairing token** shown in the helper console (you can revoke & regenerate it locally anytime).
6. Tap **Test addresses**, then **Save & Connect**.

## 3. Add your first Script (.py or .sh)

- From the **phone**: switch to **Scripts** → tap **+ Upload script** → pick a `.py` or `.sh` file. Other file types are rejected with a plain error.
- From the **computer**: open `http://127.0.0.1:8765` → **+ New script** (or click **Open in editor** on an existing script).

## 4. Add your first Command

- Switch to **Commands** → tap **+ New command**.
- Enter a name (e.g. `Test HTTP`) and a simple command (e.g. `python3 -m http.server 8080`).

## 5. Test Start / Restart PID check

1. Tap an entry to expand all fields (category, file/command, status, PID, last started, last check result, autostart checkbox).
2. Tap **Start** (or **Restart**).
3. The helper launches it detached, waits `2.5` seconds, checks the PID, and reports back:
   - `"started and still running (PID …)"` for long-running scripts/commands, or
   - `"started and already exited"` for one-shot or crashing commands.

## 6. v1 Simple Choices Made

- **Helper runtime**: Python 3 stdlib HTTP server (zero external installs).
- **Script upload format**: JSON body (`name`, `filename`, `content`, `autostart`) with 512 KB cap.
- **PID check delay**: `2.5s` (configurable via `--delay`).
- **Transport**: HTTP over private LAN or Tailscale (Tailscale encrypts end-to-end with WireGuard); non-private IPs are rejected by default.
- **Local authority**: `/local/*` endpoints and web console accept `127.0.0.1` / `::1` only plus an ephemeral CSRF header.

## Future Features (Not Built in v1)

1. Saving and switching between multiple target computers.
2. Kill Running Things / Stop All (separate from Kill Connection).
3. Ongoing monitoring after start-up (live status dashboard, continuous health checks, logs).
