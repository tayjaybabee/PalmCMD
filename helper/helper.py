#!/usr/bin/env python3
"""
Relay Helper — Target-computer script & command runner (v1).

Zero external dependencies (Python 3.9+ standard library only).
Enforces Rule One: the target computer is always the authority.

Usage:
    python3 helper.py [--host 0.0.0.0] [--port 8765] [--data-dir ./relay_data]
"""

from __future__ import annotations

import argparse
import hmac
import ipaddress
import json
import os
import platform
import secrets
import shutil
import signal
import socket
import subprocess
import sys
import threading
import time
import uuid
from datetime import datetime, timezone
from http import HTTPStatus
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
from pathlib import Path
from typing import Any, Optional
from urllib.parse import urlparse

API_VERSION = "1.0"
START_CHECK_DELAY_SEC = 2.5
WATCHDOG_INTERVAL_SEC = 5.0
MAX_SCRIPT_BYTES = 512 * 1024  # 512 KB upload cap
MAX_BODY_BYTES = 1024 * 1024   # 1 MB request cap
ALLOWED_SCRIPT_EXTENSIONS = {".py", ".sh"}

# RFC1918 + loopback + link-local + Tailscale CGNAT (100.64.0.0/10)
PRIVATE_NETWORKS = [
    ipaddress.ip_network("127.0.0.0/8"),
    ipaddress.ip_network("10.0.0.0/8"),
    ipaddress.ip_network("172.16.0.0/12"),
    ipaddress.ip_network("192.168.0.0/16"),
    ipaddress.ip_network("100.64.0.0/10"),  # Tailscale IPv4 range
    ipaddress.ip_network("169.254.0.0/16"),
    ipaddress.ip_network("::1/128"),
    ipaddress.ip_network("fc00::/7"),       # ULA / Tailscale IPv6 (fd7a:115c:a1e0::/48)
    ipaddress.ip_network("fe80::/10"),
]


def utc_now_iso() -> str:
    return datetime.now(timezone.utc).isoformat(timespec="seconds")


def is_loopback_ip(raw_ip: str) -> bool:
    try:
        addr = ipaddress.ip_address(raw_ip)
        if isinstance(addr, ipaddress.IPv6Address) and addr.ipv4_mapped:
            addr = addr.ipv4_mapped
        return addr.is_loopback
    except ValueError:
        return False


def is_allowed_client_ip(raw_ip: str, allow_non_private: bool) -> bool:
    if allow_non_private:
        return True
    try:
        addr = ipaddress.ip_address(raw_ip)
        if isinstance(addr, ipaddress.IPv6Address) and addr.ipv4_mapped:
            addr = addr.ipv4_mapped
        return any(addr in net for net in PRIVATE_NETWORKS)
    except ValueError:
        return False


def sanitize_script_filename(filename: str) -> tuple[Optional[str], Optional[str]]:
    raw = (filename or "").strip()
    if not raw or "\x00" in raw:
        return None, "Script filename is required."
    base = Path(raw).name
    if base in {".", ".."} or base.startswith("."):
        return None, "Script filename cannot be hidden or relative."
    if "/" in base or "\\" in base:
        return None, "Script filename cannot contain path separators."
    ext = Path(base).suffix.lower()
    if ext not in ALLOWED_SCRIPT_EXTENSIONS:
        return None, "Only .py and .sh script files are allowed."
    # Keep safe characters only while preserving readability
    cleaned = "".join(ch if (ch.isalnum() or ch in "._-") else "_" for ch in base)
    if Path(cleaned).suffix.lower() not in ALLOWED_SCRIPT_EXTENSIONS:
        return None, "Only .py and .sh script files are allowed."
    return cleaned, None


def pid_is_alive(pid: Optional[int], handle: Optional[subprocess.Popen[Any]] = None) -> tuple[bool, Optional[int]]:
    if handle is not None:
        rc = handle.poll()
        if rc is not None:
            return False, rc
        return True, None
    if not pid or pid <= 0:
        return False, None
    if os.name == "nt":
        try:
            # Windows check via tasklist fallback when handle isn't in memory
            out = subprocess.run(
                ["tasklist", "/FI", f"PID eq {pid}", "/NH"],
                capture_output=True,
                text=True,
                timeout=3,
                check=False,
            )
            return str(pid) in out.stdout, None
        except Exception:
            return False, None
    try:
        os.kill(pid, 0)
    except ProcessLookupError:
        return False, None
    except PermissionError:
        return True, None
    # Detect zombie state on Linux if /proc is available
    stat_path = Path(f"/proc/{pid}/stat")
    if stat_path.exists():
        try:
            fields = stat_path.read_text(encoding="utf-8", errors="ignore").split()
            if len(fields) > 2 and fields[2] == "Z":
                return False, None
        except OSError:
            pass
    return True, None


def terminate_process(pid: Optional[int], handle: Optional[subprocess.Popen[Any]] = None) -> None:
    if handle is not None and handle.poll() is None:
        try:
            if os.name == "nt":
                handle.terminate()
            else:
                os.killpg(os.getpgid(handle.pid), signal.SIGTERM)
            try:
                handle.wait(timeout=3.0)
                return
            except subprocess.TimeoutExpired:
                if os.name == "nt":
                    handle.kill()
                else:
                    os.killpg(os.getpgid(handle.pid), signal.SIGKILL)
                return
        except (ProcessLookupError, PermissionError, OSError):
            pass

    if not pid or pid <= 0:
        return
    try:
        if os.name == "nt":
            subprocess.run(["taskkill", "/PID", str(pid), "/T", "/F"], capture_output=True, check=False)
        else:
            try:
                pgid = os.getpgid(pid)
                os.killpg(pgid, signal.SIGTERM)
            except OSError:
                os.kill(pid, signal.SIGTERM)
            time.sleep(0.5)
            alive, _ = pid_is_alive(pid)
            if alive:
                try:
                    pgid = os.getpgid(pid)
                    os.killpg(pgid, signal.SIGKILL)
                except OSError:
                    os.kill(pid, signal.SIGKILL)
    except (ProcessLookupError, PermissionError, OSError):
        pass


def open_in_local_editor(target_path: Path) -> tuple[bool, str]:
    try:
        system = platform.system()
        if system == "Darwin":
            subprocess.Popen(["open", "-t", str(target_path)])
        elif system == "Windows":
            os.startfile(str(target_path))  # type: ignore[attr-defined]
        else:
            editor = os.environ.get("EDITOR") or os.environ.get("VISUAL")
            if editor and shutil.which(editor):
                subprocess.Popen([editor, str(target_path)])
            elif shutil.which("xdg-open"):
                subprocess.Popen(["xdg-open", str(target_path)])
            else:
                return False, f"No GUI editor found. Edit manually at: {target_path}"
        return True, f"Opened {target_path.name} on the target computer."
    except Exception as exc:
        return False, f"Could not open editor: {exc}"


def discover_local_addresses(port: int) -> list[str]:
    ips: list[str] = []
    try:
        with socket.socket(socket.AF_INET, socket.SOCK_DGRAM) as s:
            s.connect(("10.255.255.255", 1))
            primary = s.getsockname()[0]
            if primary and primary != "0.0.0.0":
                ips.append(primary)
    except OSError:
        pass
    try:
        hostname = socket.gethostname()
        for info in socket.getaddrinfo(hostname, None, socket.AF_INET):
            ip = info[4][0]
            if ip not in ips and not ip.startswith("127."):
                ips.append(ip)
    except OSError:
        pass
    # Also try tailscale CLI if present
    if shutil.which("tailscale"):
        try:
            res = subprocess.run(
                ["tailscale", "ip", "-4"],
                capture_output=True,
                text=True,
                timeout=2,
                check=False,
            )
            for line in res.stdout.splitlines():
                ip = line.strip()
                if ip and ip not in ips:
                    ips.append(ip)
        except Exception:
            pass
    return [f"http://{ip}:{port}" for ip in ips] or [f"http://127.0.0.1:{port}"]


class RelayState:
    """Thread-safe persistent store & process supervisor enforcing Rule One."""

    def __init__(self, data_dir: Path, port: int, start_check_delay: float = START_CHECK_DELAY_SEC):
        self.data_dir = data_dir.resolve()
        self.scripts_dir = (self.data_dir / "scripts").resolve()
        self.state_file = self.data_dir / "state.json"
        self.data_dir.mkdir(parents=True, exist_ok=True)
        self.scripts_dir.mkdir(parents=True, exist_ok=True)
        self.port = port
        self.start_check_delay = start_check_delay
        self.local_csrf_token = secrets.token_urlsafe(24)
        self.lock = threading.RLock()
        self.handles: dict[str, subprocess.Popen[Any]] = {}
        self.started_at = utc_now_iso()
        self.hostname = socket.gethostname()

        # Default state
        self.pairing_token: str = ""
        self.connection_state: str = "ACTIVE"  # ACTIVE | SOFT_OFF | HARD_OFF
        self.connection_changed_by: str = "computer"
        self.connection_changed_at: str = utc_now_iso()
        self.entries: dict[str, dict[str, Any]] = {}

        self._load()
        if not self.pairing_token:
            self.pairing_token = secrets.token_urlsafe(18)
            self._save()

    def _load(self) -> None:
        if not self.state_file.exists():
            return
        try:
            data = json.loads(self.state_file.read_text(encoding="utf-8"))
        except (OSError, json.JSONDecodeError):
            return
        with self.lock:
            self.pairing_token = str(data.get("pairing_token") or "")
            cs = str(data.get("connection_state") or "ACTIVE")
            self.connection_state = cs if cs in {"ACTIVE", "SOFT_OFF", "HARD_OFF"} else "ACTIVE"
            self.connection_changed_by = str(data.get("connection_changed_by") or "computer")
            self.connection_changed_at = str(data.get("connection_changed_at") or utc_now_iso())
            raw_entries = data.get("entries") or {}
            if isinstance(raw_entries, dict):
                self.entries = raw_entries

    def _save(self) -> None:
        with self.lock:
            payload = {
                "pairing_token": self.pairing_token,
                "connection_state": self.connection_state,
                "connection_changed_by": self.connection_changed_by,
                "connection_changed_at": self.connection_changed_at,
                "entries": self.entries,
            }
            tmp_path = self.state_file.with_suffix(".tmp")
            tmp_path.write_text(json.dumps(payload, indent=2), encoding="utf-8")
            try:
                os.chmod(tmp_path, 0o600)
            except OSError:
                pass
            tmp_path.replace(self.state_file)

    def verify_bearer_token(self, auth_header: Optional[str]) -> bool:
        if not auth_header or not auth_header.startswith("Bearer "):
            return False
        candidate = auth_header[7:].strip()
        with self.lock:
            if not self.pairing_token or not candidate:
                return False
            return hmac.compare_digest(candidate, self.pairing_token)

    def verify_local_csrf(self, token_header: Optional[str]) -> bool:
        if not token_header:
            return False
        return hmac.compare_digest(token_header.strip(), self.local_csrf_token)

    def rotate_pairing_token(self) -> str:
        with self.lock:
            self.pairing_token = secrets.token_urlsafe(18)
            self._save()
            return self.pairing_token

    def _refresh_entry_runtime(self, entry: dict[str, Any]) -> dict[str, Any]:
        entry_id = entry["id"]
        handle = self.handles.get(entry_id)
        alive, rc = pid_is_alive(entry.get("pid"), handle)
        if alive:
            entry["status"] = "running"
        else:
            if handle is not None and rc is not None:
                self.handles.pop(entry_id, None)
            entry["status"] = "stopped"
            entry["pid"] = None
        return dict(entry)

    def snapshot_status(self, include_local_secrets: bool = False) -> dict[str, Any]:
        with self.lock:
            entries_out = [self._refresh_entry_runtime(e) for e in self.entries.values()]
            entries_out.sort(key=lambda x: (x.get("category", ""), x.get("name", "").lower()))
            scripts = [e for e in entries_out if e.get("category") == "script"]
            commands = [e for e in entries_out if e.get("category") == "command"]
            result: dict[str, Any] = {
                "api_version": API_VERSION,
                "hostname": self.hostname,
                "platform": platform.system(),
                "helper_started_at": self.started_at,
                "connection_state": self.connection_state,
                "connection_changed_by": self.connection_changed_by,
                "connection_changed_at": self.connection_changed_at,
                "watchdog_active": self.connection_state == "ACTIVE",
                "running_count": sum(1 for e in entries_out if e.get("status") == "running"),
                "scripts": scripts,
                "commands": commands,
            }
            if include_local_secrets:
                result["pairing_token"] = self.pairing_token
                result["suggested_addresses"] = discover_local_addresses(self.port)
                result["scripts_dir"] = str(self.scripts_dir)
                result["local_csrf_token"] = self.local_csrf_token
            return result

    def _safe_script_path(self, filename: str) -> Path:
        candidate = (self.scripts_dir / filename).resolve()
        try:
            candidate.relative_to(self.scripts_dir)
        except ValueError as exc:
            raise ValueError("Script path escapes scripts directory.") from exc
        return candidate

    def create_or_upload_script(
        self, name: str, filename: str, content: str, autostart: bool, source: str
    ) -> tuple[Optional[dict[str, Any]], Optional[str]]:
        clean_name = (name or "").strip()
        if not clean_name:
            return None, "Entry name is required."
        clean_file, err = sanitize_script_filename(filename)
        if err or not clean_file:
            return None, err or "Invalid script filename."
        encoded = (content or "").encode("utf-8")
        if len(encoded) > MAX_SCRIPT_BYTES:
            return None, "Script file exceeds the 512 KB v1 upload limit."

        target_path = self._safe_script_path(clean_file)
        target_path.write_bytes(encoded)
        if target_path.suffix.lower() == ".sh" and os.name != "nt":
            try:
                os.chmod(target_path, 0o750)
            except OSError:
                pass

        with self.lock:
            entry_id = uuid.uuid4().hex[:12]
            entry: dict[str, Any] = {
                "id": entry_id,
                "name": clean_name,
                "category": "script",
                "filename": clean_file,
                "command_text": None,
                "status": "stopped",
                "pid": None,
                "last_started_at": None,
                "last_check_result": "never started",
                "autostart": bool(autostart),
                "stop_source": "none",
                "desired_state": "stopped",
                "created_by": source,
                "created_at": utc_now_iso(),
            }
            self.entries[entry_id] = entry
            self._save()
            return dict(entry), None

    def create_command(
        self, name: str, command_text: str, autostart: bool, source: str
    ) -> tuple[Optional[dict[str, Any]], Optional[str]]:
        clean_name = (name or "").strip()
        clean_cmd = (command_text or "").strip()
        if not clean_name:
            return None, "Entry name is required."
        if not clean_cmd:
            return None, "Command text is required."
        if len(clean_cmd) > 4096:
            return None, "Command text is too long."

        with self.lock:
            entry_id = uuid.uuid4().hex[:12]
            entry: dict[str, Any] = {
                "id": entry_id,
                "name": clean_name,
                "category": "command",
                "filename": None,
                "command_text": clean_cmd,
                "status": "stopped",
                "pid": None,
                "last_started_at": None,
                "last_check_result": "never started",
                "autostart": bool(autostart),
                "stop_source": "none",
                "desired_state": "stopped",
                "created_by": source,
                "created_at": utc_now_iso(),
            }
            self.entries[entry_id] = entry
            self._save()
            return dict(entry), None

    def update_autostart(self, entry_id: str, autostart: bool) -> tuple[Optional[dict[str, Any]], Optional[str]]:
        with self.lock:
            entry = self.entries.get(entry_id)
            if not entry:
                return None, "Entry not found."
            entry["autostart"] = bool(autostart)
            self._save()
            return self._refresh_entry_runtime(entry), None

    def delete_entry(self, entry_id: str, source: str) -> tuple[bool, int, str]:
        with self.lock:
            entry = self.entries.get(entry_id)
            if not entry:
                return False, HTTPStatus.NOT_FOUND, "Entry not found."
            if source == "phone" and entry.get("stop_source") == "local":
                return (
                    False,
                    HTTPStatus.FORBIDDEN,
                    "This entry was disabled on the target computer (hard off). Only the target computer can modify it.",
                )
            pid = entry.get("pid")
            handle = self.handles.pop(entry_id, None)
            del self.entries[entry_id]
            self._save()
        terminate_process(pid, handle)
        return True, HTTPStatus.OK, "Entry deleted."

    def open_script_for_edit(self, entry_id: str) -> tuple[bool, int, str]:
        with self.lock:
            entry = self.entries.get(entry_id)
            if not entry:
                return False, HTTPStatus.NOT_FOUND, "Entry not found."
            if entry.get("category") != "script" or not entry.get("filename"):
                return False, HTTPStatus.BAD_REQUEST, "Only script entries have files to open."
            path = self._safe_script_path(entry["filename"])
        if not path.exists():
            return False, HTTPStatus.NOT_FOUND, f"Script file missing: {path.name}"
        ok, msg = open_in_local_editor(path)
        return ok, (HTTPStatus.OK if ok else HTTPStatus.INTERNAL_SERVER_ERROR), msg

    def _spawn_entry(self, entry: dict[str, Any]) -> subprocess.Popen[Any]:
        kwargs: dict[str, Any] = {
            "stdin": subprocess.DEVNULL,
            "stdout": subprocess.DEVNULL,
            "stderr": subprocess.DEVNULL,
            "cwd": str(self.scripts_dir),
        }
        if os.name == "nt":
            kwargs["creationflags"] = subprocess.CREATE_NEW_PROCESS_GROUP  # type: ignore[attr-defined]
        else:
            kwargs["start_new_session"] = True

        if entry["category"] == "script":
            path = self._safe_script_path(entry["filename"])
            if not path.exists():
                raise FileNotFoundError(f"Script file not found: {entry['filename']}")
            ext = path.suffix.lower()
            if ext == ".py":
                return subprocess.Popen([sys.executable, str(path)], **kwargs)
            if ext == ".sh":
                shell_bin = shutil.which("sh") or "/bin/sh"
                return subprocess.Popen([shell_bin, str(path)], **kwargs)
            raise ValueError("Only .py and .sh script files are allowed.")
        else:
            cmd = entry.get("command_text") or ""
            if not cmd.strip():
                raise ValueError("Command text is empty.")
            return subprocess.Popen(cmd, shell=True, **kwargs)

    def start_or_restart_entry(
        self, entry_id: str, source: str, restart: bool = False
    ) -> tuple[Optional[dict[str, Any]], int, str]:
        with self.lock:
            entry = self.entries.get(entry_id)
            if not entry:
                return None, HTTPStatus.NOT_FOUND, "Entry not found."

            if source == "phone":
                if self.connection_state == "HARD_OFF":
                    return (
                        None,
                        HTTPStatus.FORBIDDEN,
                        "Connection was killed on the target computer (hard off). Re-enable it locally on that computer.",
                    )
                if self.connection_state == "SOFT_OFF":
                    return (
                        None,
                        HTTPStatus.CONFLICT,
                        "Connection is paused (soft off). Reconnect from the phone first.",
                    )
                if entry.get("stop_source") == "local":
                    return (
                        None,
                        HTTPStatus.FORBIDDEN,
                        "Stopped on the target computer (hard off). Only someone at the computer can re-enable it.",
                    )

            old_pid = entry.get("pid")
            old_handle = self.handles.pop(entry_id, None)
            alive_now, _ = pid_is_alive(old_pid, old_handle)
            if alive_now and not restart:
                entry["status"] = "running"
                entry["last_check_result"] = f"started and still running (PID {old_pid})"
                self._save()
                return dict(entry), HTTPStatus.OK, f"already running (PID {old_pid})"

        if alive_now or restart:
            terminate_process(old_pid, old_handle)

        try:
            proc = self._spawn_entry(entry)
        except Exception as exc:
            with self.lock:
                if entry_id in self.entries:
                    self.entries[entry_id]["status"] = "stopped"
                    self.entries[entry_id]["pid"] = None
                    self.entries[entry_id]["last_started_at"] = utc_now_iso()
                    self.entries[entry_id]["last_check_result"] = f"failed to start: {exc}"
                    self._save()
                    return dict(self.entries[entry_id]), HTTPStatus.BAD_REQUEST, f"failed to start: {exc}"
            return None, HTTPStatus.INTERNAL_SERVER_ERROR, str(exc)

        started_iso = utc_now_iso()
        with self.lock:
            self.handles[entry_id] = proc
            if entry_id in self.entries:
                e = self.entries[entry_id]
                e["pid"] = proc.pid
                e["status"] = "running"
                e["last_started_at"] = started_iso
                e["desired_state"] = "running"
                e["stop_source"] = "none"
                e["last_check_result"] = f"starting (PID {proc.pid})..."
                self._save()

        # Short delay before checking if PID survived startup
        time.sleep(self.start_check_delay)
        alive, rc = pid_is_alive(proc.pid, proc)

        with self.lock:
            if entry_id not in self.entries:
                return None, HTTPStatus.NOT_FOUND, "Entry deleted while starting."
            e = self.entries[entry_id]
            if alive:
                msg = f"started and still running (PID {proc.pid})"
                e["status"] = "running"
                e["pid"] = proc.pid
                e["last_check_result"] = msg
            else:
                self.handles.pop(entry_id, None)
                suffix = f" (exit code {rc})" if rc is not None else ""
                msg = f"started and already exited{suffix}"
                e["status"] = "stopped"
                e["pid"] = None
                e["last_check_result"] = msg
            self._save()
            return dict(e), HTTPStatus.OK, msg

    def stop_entry(self, entry_id: str, source: str) -> tuple[Optional[dict[str, Any]], int, str]:
        with self.lock:
            entry = self.entries.get(entry_id)
            if not entry:
                return None, HTTPStatus.NOT_FOUND, "Entry not found."
            if source == "phone" and self.connection_state == "HARD_OFF":
                return (
                    None,
                    HTTPStatus.FORBIDDEN,
                    "Connection was killed on the target computer (hard off).",
                )
            pid = entry.get("pid")
            handle = self.handles.pop(entry_id, None)
            # Rule One: local stop = hard off; phone stop = soft off
            entry["desired_state"] = "stopped"
            entry["stop_source"] = "local" if source == "local" else "phone"
            entry["pid"] = None
            entry["status"] = "stopped"
            entry["last_check_result"] = (
                "stopped on target computer (hard off)"
                if source == "local"
                else "stopped by phone (soft off)"
            )
            self._save()

        terminate_process(pid, handle)
        with self.lock:
            updated = self.entries.get(entry_id)
            if not updated:
                return None, HTTPStatus.NOT_FOUND, "Entry not found."
            return dict(updated), HTTPStatus.OK, updated["last_check_result"]

    def kill_connection(self, source: str) -> tuple[dict[str, Any], int, str]:
        """Stops app<->helper connection & watchdog WITHOUT killing running processes."""
        with self.lock:
            if source == "local":
                self.connection_state = "HARD_OFF"
                self.connection_changed_by = "computer"
                msg = "Connection killed on target computer (hard off). Watchdog paused; running processes continue unmanaged."
            else:
                if self.connection_state == "HARD_OFF":
                    return (
                        self.snapshot_status(),
                        HTTPStatus.FORBIDDEN,
                        "Already killed on the target computer (hard off).",
                    )
                self.connection_state = "SOFT_OFF"
                self.connection_changed_by = "phone"
                msg = "Connection killed by phone (soft off). Watchdog paused; running processes continue unmanaged."
            self.connection_changed_at = utc_now_iso()
            self._save()
            return self.snapshot_status(include_local_secrets=(source == "local")), HTTPStatus.OK, msg

    def reconnect(self, source: str) -> tuple[dict[str, Any], int, str]:
        with self.lock:
            if source == "phone" and self.connection_state == "HARD_OFF":
                return (
                    self.snapshot_status(),
                    HTTPStatus.FORBIDDEN,
                    "Connection was killed on the target computer (hard off). Only someone at that computer can re-enable it.",
                )
            self.connection_state = "ACTIVE"
            self.connection_changed_by = "computer" if source == "local" else "phone"
            self.connection_changed_at = utc_now_iso()
            self._save()
            return (
                self.snapshot_status(include_local_secrets=(source == "local")),
                HTTPStatus.OK,
                "Connection and watchdog are active.",
            )

    def run_autostart_on_boot(self) -> None:
        with self.lock:
            if self.connection_state != "ACTIVE":
                print(f"[autostart] Skipped — connection state is {self.connection_state}.")
                return
            ids = [
                eid
                for eid, e in self.entries.items()
                if e.get("autostart") and e.get("stop_source") != "local"
            ]
        for eid in ids:
            print(f"[autostart] Starting entry {eid}...")
            entry, _, msg = self.start_or_restart_entry(eid, source="local", restart=False)
            name = entry.get("name") if entry else eid
            print(f"[autostart] {name}: {msg}")

    def watchdog_tick(self) -> None:
        with self.lock:
            if self.connection_state != "ACTIVE":
                return
            to_restart: list[str] = []
            for eid, entry in self.entries.items():
                if entry.get("desired_state") == "running" and entry.get("stop_source") == "none":
                    alive, _ = pid_is_alive(entry.get("pid"), self.handles.get(eid))
                    if not alive:
                        to_restart.append(eid)
        for eid in to_restart:
            with self.lock:
                if self.connection_state != "ACTIVE":
                    return
            entry, _, msg = self.start_or_restart_entry(eid, source="watchdog", restart=True)
            name = entry.get("name") if entry else eid
            print(f"[watchdog] Restarted {name}: {msg}")


def make_handler(state: RelayState, allow_non_private: bool, static_dir: Path):
    class RelayHandler(BaseHTTPRequestHandler):
        server_version = "RelayHelper/1.0"

        def log_message(self, format: str, *args: Any) -> None:  # noqa: A002
            print(f"[http] {self.client_address[0]} - {format % args}")

        def _send_json(self, code: int, payload: dict[str, Any]) -> None:
            body = json.dumps(payload).encode("utf-8")
            self.send_response(code)
            self.send_header("Content-Type", "application/json; charset=utf-8")
            self.send_header("Content-Length", str(len(body)))
            self.send_header("Cache-Control", "no-store")
            self.send_header("X-Content-Type-Options", "nosniff")
            self.end_headers()
            self.wfile.write(body)

        def _send_html(self, html: str) -> None:
            body = html.encode("utf-8")
            self.send_response(HTTPStatus.OK)
            self.send_header("Content-Type", "text/html; charset=utf-8")
            self.send_header("Content-Length", str(len(body)))
            self.send_header("Cache-Control", "no-store")
            self.send_header("X-Content-Type-Options", "nosniff")
            self.send_header("X-Frame-Options", "DENY")
            self.end_headers()
            self.wfile.write(body)

        def _read_json(self) -> tuple[Optional[dict[str, Any]], Optional[str]]:
            try:
                length = int(self.headers.get("Content-Length", "0"))
            except ValueError:
                return None, "Invalid Content-Length header."
            if length < 0 or length > MAX_BODY_BYTES:
                return None, "Request body too large."
            raw = self.rfile.read(length) if length > 0 else b"{}"
            if not raw:
                return {}, None
            try:
                obj = json.loads(raw.decode("utf-8"))
            except (UnicodeDecodeError, json.JSONDecodeError):
                return None, "Invalid JSON payload."
            if not isinstance(obj, dict):
                return None, "JSON body must be an object."
            return obj, None

        def _require_private_ip(self) -> bool:
            if not is_allowed_client_ip(self.client_address[0], allow_non_private):
                self._send_json(
                    HTTPStatus.FORBIDDEN,
                    {"error": "private_network_only", "message": "Relay helper only accepts LAN or Tailscale connections."},
                )
                return False
            return True

        def _require_local_authority(self, require_csrf: bool = True) -> bool:
            if not is_loopback_ip(self.client_address[0]):
                self._send_json(
                    HTTPStatus.FORBIDDEN,
                    {"error": "local_only", "message": "This control is restricted to the target computer (localhost)."},
                )
                return False
            if require_csrf and not state.verify_local_csrf(self.headers.get("X-Relay-Local-Token")):
                self._send_json(
                    HTTPStatus.FORBIDDEN,
                    {"error": "invalid_local_token", "message": "Local session token missing or expired. Reload localhost console."},
                )
                return False
            return True

        def _require_phone_auth(self) -> bool:
            if not self._require_private_ip():
                return False
            if not state.verify_bearer_token(self.headers.get("Authorization")):
                self._send_json(
                    HTTPStatus.UNAUTHORIZED,
                    {"error": "invalid_token", "message": "Pairing token is invalid or was revoked on the target computer."},
                )
                return False
            return True

        def _handle_entry_action(self, parts: list[str], source: str) -> None:
            # Expected: [prefix, 'v1'? , 'entries', '<id>', '<action>']
            if len(parts) < 2:
                self._send_json(HTTPStatus.NOT_FOUND, {"error": "not_found", "message": "Endpoint not found."})
                return
            entry_id, action = parts[0], parts[1]
            if action == "start":
                entry, code, msg = state.start_or_restart_entry(entry_id, source=source, restart=False)
                self._send_json(code, {"message": msg, "entry": entry} if entry else {"error": "start_failed", "message": msg})
            elif action == "restart":
                entry, code, msg = state.start_or_restart_entry(entry_id, source=source, restart=True)
                self._send_json(code, {"message": msg, "entry": entry} if entry else {"error": "restart_failed", "message": msg})
            elif action == "stop":
                entry, code, msg = state.stop_entry(entry_id, source=source)
                self._send_json(code, {"message": msg, "entry": entry} if entry else {"error": "stop_failed", "message": msg})
            elif action == "autostart":
                body, err = self._read_json()
                if err or body is None:
                    self._send_json(HTTPStatus.BAD_REQUEST, {"error": "bad_request", "message": err or "Bad request."})
                    return
                if source == "phone":
                    with state.lock:
                        if state.connection_state == "HARD_OFF":
                            self._send_json(HTTPStatus.FORBIDDEN, {"error": "hard_off", "message": "Killed on target computer (hard off)."})
                            return
                entry, err_msg = state.update_autostart(entry_id, bool(body.get("autostart")))
                if err_msg or not entry:
                    self._send_json(HTTPStatus.NOT_FOUND, {"error": "not_found", "message": err_msg or "Entry not found."})
                    return
                self._send_json(HTTPStatus.OK, {"message": "Autostart updated.", "entry": entry})
            elif action == "open" and source == "local":
                ok, code, msg = state.open_script_for_edit(entry_id)
                self._send_json(code, {"ok": ok, "message": msg})
            else:
                self._send_json(HTTPStatus.NOT_FOUND, {"error": "not_found", "message": "Unknown entry action."})

        def do_GET(self) -> None:  # noqa: N802
            path = urlparse(self.path).path.rstrip("/") or "/"

            # Local console UI — strictly localhost only
            if path in {"/", "/index.html"}:
                if not is_loopback_ip(self.client_address[0]):
                    self._send_json(
                        HTTPStatus.FORBIDDEN,
                        {"error": "local_only", "message": "Open http://127.0.0.1:%d directly on the target computer." % state.port},
                    )
                    return
                index_file = static_dir / "index.html"
                if not index_file.exists():
                    self._send_json(HTTPStatus.INTERNAL_SERVER_ERROR, {"error": "missing_ui", "message": "static/index.html missing."})
                    return
                html = index_file.read_text(encoding="utf-8").replace("__RELAY_LOCAL_TOKEN__", state.local_csrf_token)
                self._send_html(html)
                return

            # Health probe (private LAN/Tailscale only, no secrets returned)
            if path == "/api/v1/health":
                if not self._require_private_ip():
                    return
                self._send_json(HTTPStatus.OK, {"ok": True, "api_version": API_VERSION, "hostname": state.hostname})
                return

            # Phone status endpoint
            if path == "/api/v1/status":
                if not self._require_phone_auth():
                    return
                self._send_json(HTTPStatus.OK, state.snapshot_status(include_local_secrets=False))
                return

            # Local computer status endpoint (includes pairing token & LAN/Tailscale addresses)
            if path == "/local/status":
                if not self._require_local_authority(require_csrf=True):
                    return
                self._send_json(HTTPStatus.OK, state.snapshot_status(include_local_secrets=True))
                return

            self._send_json(HTTPStatus.NOT_FOUND, {"error": "not_found", "message": "Endpoint not found."})

        def do_POST(self) -> None:  # noqa: N802
            path = urlparse(self.path).path.rstrip("/")

            # -------- Phone API (/api/v1/*) --------
            if path.startswith("/api/v1/"):
                if not self._require_phone_auth():
                    return
                sub = path[len("/api/v1/"):]

                if sub == "connection/kill":
                    snap, code, msg = state.kill_connection(source="phone")
                    self._send_json(code, {"message": msg, "status": snap})
                    return
                if sub == "connection/reconnect":
                    snap, code, msg = state.reconnect(source="phone")
                    self._send_json(code, {"message": msg, "status": snap})
                    return
                if sub == "scripts/upload":
                    with state.lock:
                        if state.connection_state == "HARD_OFF":
                            self._send_json(HTTPStatus.FORBIDDEN, {"error": "hard_off", "message": "Connection killed on target computer (hard off)."})
                            return
                    body, err = self._read_json()
                    if err or body is None:
                        self._send_json(HTTPStatus.BAD_REQUEST, {"error": "bad_request", "message": err or "Invalid body."})
                        return
                    entry, err_msg = state.create_or_upload_script(
                        name=str(body.get("name", "")),
                        filename=str(body.get("filename", "")),
                        content=str(body.get("content", "")),
                        autostart=bool(body.get("autostart", False)),
                        source="phone",
                    )
                    if err_msg or not entry:
                        self._send_json(HTTPStatus.BAD_REQUEST, {"error": "invalid_script", "message": err_msg or "Invalid script."})
                        return
                    self._send_json(HTTPStatus.CREATED, {"message": f"Uploaded {entry['filename']}.", "entry": entry})
                    return
                if sub == "commands":
                    with state.lock:
                        if state.connection_state == "HARD_OFF":
                            self._send_json(HTTPStatus.FORBIDDEN, {"error": "hard_off", "message": "Connection killed on target computer (hard off)."})
                            return
                    body, err = self._read_json()
                    if err or body is None:
                        self._send_json(HTTPStatus.BAD_REQUEST, {"error": "bad_request", "message": err or "Invalid body."})
                        return
                    entry, err_msg = state.create_command(
                        name=str(body.get("name", "")),
                        command_text=str(body.get("command_text", "")),
                        autostart=bool(body.get("autostart", False)),
                        source="phone",
                    )
                    if err_msg or not entry:
                        self._send_json(HTTPStatus.BAD_REQUEST, {"error": "invalid_command", "message": err_msg or "Invalid command."})
                        return
                    self._send_json(HTTPStatus.CREATED, {"message": f"Added command {entry['name']}.", "entry": entry})
                    return
                if sub.startswith("entries/"):
                    parts = sub[len("entries/"):].split("/")
                    self._handle_entry_action(parts, source="phone")
                    return

                self._send_json(HTTPStatus.NOT_FOUND, {"error": "not_found", "message": "Endpoint not found."})
                return

            # -------- Local Target Computer Authority (/local/*) --------
            if path.startswith("/local/"):
                if not self._require_local_authority(require_csrf=True):
                    return
                sub = path[len("/local/"):]

                if sub == "connection/kill":
                    snap, code, msg = state.kill_connection(source="local")
                    self._send_json(code, {"message": msg, "status": snap})
                    return
                if sub == "connection/reconnect":
                    snap, code, msg = state.reconnect(source="local")
                    self._send_json(code, {"message": msg, "status": snap})
                    return
                if sub == "token/rotate":
                    new_token = state.rotate_pairing_token()
                    self._send_json(HTTPStatus.OK, {"message": "Old token revoked. Pair phone with the new token.", "pairing_token": new_token})
                    return
                if sub == "scripts/create":
                    body, err = self._read_json()
                    if err or body is None:
                        self._send_json(HTTPStatus.BAD_REQUEST, {"error": "bad_request", "message": err or "Invalid body."})
                        return
                    entry, err_msg = state.create_or_upload_script(
                        name=str(body.get("name", "")),
                        filename=str(body.get("filename", "")),
                        content=str(body.get("content", "")),
                        autostart=bool(body.get("autostart", False)),
                        source="local",
                    )
                    if err_msg or not entry:
                        self._send_json(HTTPStatus.BAD_REQUEST, {"error": "invalid_script", "message": err_msg or "Invalid script."})
                        return
                    self._send_json(HTTPStatus.CREATED, {"message": f"Created {entry['filename']}.", "entry": entry})
                    return
                if sub == "commands":
                    body, err = self._read_json()
                    if err or body is None:
                        self._send_json(HTTPStatus.BAD_REQUEST, {"error": "bad_request", "message": err or "Invalid body."})
                        return
                    entry, err_msg = state.create_command(
                        name=str(body.get("name", "")),
                        command_text=str(body.get("command_text", "")),
                        autostart=bool(body.get("autostart", False)),
                        source="local",
                    )
                    if err_msg or not entry:
                        self._send_json(HTTPStatus.BAD_REQUEST, {"error": "invalid_command", "message": err_msg or "Invalid command."})
                        return
                    self._send_json(HTTPStatus.CREATED, {"message": f"Added command {entry['name']}.", "entry": entry})
                    return
                if sub.startswith("entries/"):
                    parts = sub[len("entries/"):].split("/")
                    self._handle_entry_action(parts, source="local")
                    return

            self._send_json(HTTPStatus.NOT_FOUND, {"error": "not_found", "message": "Endpoint not found."})

        def do_DELETE(self) -> None:  # noqa: N802
            path = urlparse(self.path).path.rstrip("/")
            if path.startswith("/api/v1/entries/"):
                if not self._require_phone_auth():
                    return
                entry_id = path[len("/api/v1/entries/"):]
                ok, code, msg = state.delete_entry(entry_id, source="phone")
                self._send_json(code, {"ok": ok, "message": msg})
                return
            if path.startswith("/local/entries/"):
                if not self._require_local_authority(require_csrf=True):
                    return
                entry_id = path[len("/local/entries/"):]
                ok, code, msg = state.delete_entry(entry_id, source="local")
                self._send_json(code, {"ok": ok, "message": msg})
                return
            self._send_json(HTTPStatus.NOT_FOUND, {"error": "not_found", "message": "Endpoint not found."})

    return RelayHandler


def start_watchdog_thread(state: RelayState, stop_event: threading.Event) -> threading.Thread:
    def loop() -> None:
        state.run_autostart_on_boot()
        while not stop_event.wait(WATCHDOG_INTERVAL_SEC):
            try:
                state.watchdog_tick()
            except Exception as exc:
                print(f"[watchdog] Error: {exc}")

    t = threading.Thread(target=loop, daemon=True, name="relay-watchdog")
    t.start()
    return t


def main() -> None:
    parser = argparse.ArgumentParser(description="Relay Helper — authoritative target-computer agent")
    parser.add_argument("--host", default="0.0.0.0", help="Bind address (default: 0.0.0.0 for LAN/Tailscale)")
    parser.add_argument("--port", type=int, default=8765, help="Port to listen on (default: 8765)")
    parser.add_argument("--data-dir", default="./relay_data", help="Directory for state.json and scripts/")
    parser.add_argument("--delay", type=float, default=START_CHECK_DELAY_SEC, help="Seconds to wait for PID check after start")
    parser.add_argument("--allow-non-private", action="store_true", help="Disable LAN/Tailscale IP check (not recommended)")
    args = parser.parse_args()

    state = RelayState(Path(args.data_dir), port=args.port, start_check_delay=args.delay)
    static_dir = Path(__file__).resolve().parent / "static"
    stop_event = threading.Event()
    start_watchdog_thread(state, stop_event)

    handler = make_handler(state, allow_non_private=args.allow_non_private, static_dir=static_dir)
    server = ThreadingHTTPServer((args.host, args.port), handler)
    addrs = discover_local_address_entries(args.port)

    print("=" * 62)
    print("  Relay Helper v1.0 is running")
    print(f"  Local authority console : http://127.0.0.1:{args.port}")
    print("  Phone pairing addresses (match your phone's subnet, or use Tailscale):")
    for item in addrs:
        print(f"    - {item['label']:<9} {item['url']}")
    print(f"  Pairing token           : {state.pairing_token}")
    print(f"  Connection state        : {state.connection_state}")
    print(f"  Scripts directory       : {state.scripts_dir}")
    if os.name == "nt":
        print(f"  Windows Firewall tip    : New-NetFirewallRule -DisplayName \"Relay Helper\" -Direction Inbound -Protocol TCP -LocalPort {args.port} -Action Allow -Profile Private")
    print("=" * 62)

    try:
        server.serve_forever()
    except KeyboardInterrupt:
        print("\nShutting down Relay Helper (running scripts stay detached).")
    finally:
        stop_event.set()
        server.server_close()


if __name__ == "__main__":
    main()
