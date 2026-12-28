# Relay Setup Guide (Linux, Windows & macOS)

Relay has two parts:
1. **Helper** (`helper/helper.py` + `helper/system_utils.py`) — runs on your target computer (Windows, Linux, or macOS). Requires Python 3.9+ with **no pip packages**.
2. **Phone app** (`Relay`) — connects to the helper over **LAN or Tailscale only**.

## 1. Install & start the helper on your target computer

Copy the `helper/` folder to your target computer and run:

- **Linux / macOS:**
  ```bash
  python3 helper/helper.py
  ```
- **Windows (PowerShell or CMD):**
  ```powershell
  py helper\helper.py
  ```
  *(If phones on your LAN cannot connect on Windows, allow TCP port 8765 through Windows Defender Firewall for your Private network profile.)*

The terminal prints:
- Local authority console: `http://127.0.0.1:8765`
- **Network Interfaces & Pairing Addresses**, listing the exact adapter name (`Wi-Fi`, `Ethernet`, `eth0`, `wlan0`, `tailscale0`, `vEthernet (WSL)`, etc.) and whether it is LAN, Tailscale, or a Virtual adapter
- Detected installed shells (`pwsh`, `powershell`, `cmd`, `bash`, `sh`, `zsh`, `fish`)
- One-time **pairing token**

Open `http://127.0.0.1:8765` in a browser on that same computer for the **Local Authority Console**.

## 2. Pair the phone app

1. Open **Relay** on your phone. On Android 17+, allow the **Local Network Access** prompt so the app can reach LAN/Tailscale hosts.
2. Tap **Target computer** (gear icon).
3. Enter a display name (e.g. `Workstation`).
4. Add your addresses in priority order — e.g. your `Wi-Fi` / `Ethernet` LAN address **first**, your `Tailscale` address **second**. Avoid virtual adapters like `vEthernet (WSL)` or `docker0`.
5. Paste the **pairing token** shown in the helper console (you can revoke & regenerate it locally anytime).
6. Tap **Test addresses**, then **Save & Connect**.

## 3. Add Scripts (cross-platform)

Supported script types: `.py`, `.ps1` (PowerShell), `.sh`, `.bash`, `.zsh`, `.fish`, `.bat`, `.cmd`.

- From the **phone**: switch to **Scripts** → tap **+ Upload script** → pick a supported script file.
- From the **computer**: open `http://127.0.0.1:8765` → **+ New script** (or click **Open in editor** on an existing script).

## 4. Add Commands (with shell selection)

- Switch to **Commands** → tap **+ New command**.
- Pick a shell (`Auto`, `PowerShell 7 (pwsh)`, `Windows PowerShell`, `CMD`, `Bash`, `POSIX sh`, `Zsh`, `Fish`).
- Enter a name and command (e.g. `python3 -m http.server 8080` or `Get-Date; Start-Sleep 30`).

## 5. Console Output & PID Tracking

- Every script and command captures combined **stdout & stderr** into bounded per-entry logs (`data_dir/logs/<id>.log`, auto-trimmed at 256 KB).
- On the **Local Authority Console**:
  - Use the **Tracked PIDs** tab to monitor all running and recent root PIDs, spawned child PIDs, uptime, and exit codes.
  - Use the **Output Console** tab (auto-refreshes every 2 seconds) to watch command/script output, copy logs, or clear logs.
- On the **Phone App**:
  - Expand any entry card to see its **Tracked PID**, **Child PIDs**, **Uptime / Exit code**, and **Recent PID history**.
  - Tap **Console output & PIDs** to view stdout/stderr and full PID history in a terminal sheet.

## 6. Cross-platform & Security Choices

- **Zero dependencies**: Python 3.9+ standard library only on Windows, Linux, and macOS.
- **Process tree management**: Uses `CREATE_NEW_PROCESS_GROUP` + `taskkill /T /F` + Win32 `OpenProcess`/`GetExitCodeProcess` on Windows, and process groups + `/proc` inspection on Linux.
- **Rule One authority**: Target computer is always the authority (`Hard Off` locally blocks phone restarts and remote console reads until re-enabled locally).
- **Private network only**: Helper rejects non-LAN/non-Tailscale IPs; `/local/*` requires loopback + per-boot CSRF token.
