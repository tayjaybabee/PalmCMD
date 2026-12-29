#!/usr/bin/env python3
"""
Relay Helper — Target-computer script & command runner (v1.1).

Zero external dependencies (Python 3.9+ standard library only).
Cross-platform across Linux, Windows, and macOS. Supports Python and all
common shells including PowerShell (pwsh / powershell), cmd, bash, sh, zsh, fish.
Enforces Rule One: the target computer is always the authority.

Usage:
    python3 helper.py [--host 0.0.0.0] [--port 8765] [--data-dir ./relay_data]
"""

from __future__ import annotations

import argparse
import hmac
import json
import os
import platform
import re
import secrets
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

# Ensure sibling module import works whether invoked from repo root or helper/
_HELPER_DIR = Path(__file__).resolve().parent
if str(_HELPER_DIR) not in sys.path:
    sys.path.insert(0, str(_HELPER_DIR))

from system_utils import (  # noqa: E402
    ALLOWED_SCRIPT_EXTENSIONS,
    SUPPORTED_COMMAND_SHELLS,
    build_command_spawn,
    build_script_argv,
    detect_available_shells,
    discover_local_address_entries,
    discover_local_addresses,
    find_child_pids,
    inspect_process_chain,
    is_allowed_client_ip,
    is_loopback_ip,
    open_in_local_editor,
    pid_is_alive,
    sanitize_script_filename,
    terminate_process,
)

API_VERSION = "1.1"
START_CHECK_DELAY_SEC = 2.5
WATCHDOG_INTERVAL_SEC = 5.0
MAX_SCRIPT_BYTES = 512 * 1024   # 512 KB upload cap
MAX_BODY_BYTES = 1024 * 1024    # 1 MB request cap
MAX_LOG_BYTES = 256 * 1024      # 256 KB per-entry log retention cap
OUTPUT_TAIL_BYTES = 64 * 1024   # 64 KB returned per console fetch
MAX_PID_HISTORY = 15
ENTRY_ID_RE = re.compile(r"^[a-zA-Z0-9_-]{4,64}$")


def utc_now_iso() -> str:
    return datetime.now(timezone.utc).isoformat(timespec="seconds")


def compute_uptime_seconds(started_iso: Optional[str]) -> Optional[int]:
    if not started_iso:
        return None
    try:
        dt = datetime.fromisoformat(started_iso)
        if dt.tzinfo is None:
            dt = dt.replace(tzinfo=timezone.utc)
        return max(0, int((datetime.now(timezone.utc) - dt).total_seconds()))
    except ValueError:
        return None


class RelayState:
    """Thread-safe persistent store, output logger, & PID supervisor enforcing Rule One."""

    def __init__(self, data_dir: Path, port: int, start_check_delay: float = START_CHECK_DELAY_SEC):
        self.data_dir = data_dir.resolve()
        self.scripts_dir = (self.data_dir / "scripts").resolve()
        self.logs_dir = (self.data_dir / "logs").resolve()
        self.state_file = self.data_dir / "state.json"
        self.data_dir.mkdir(parents=True, exist_ok=True)
        self.scripts_dir.mkdir(parents=True, exist_ok=True)
        self.logs_dir.mkdir(parents=True, exist_ok=True)
        self.port = port
        self.start_check_delay = start_check_delay
        self.local_csrf_token = secrets.token_urlsafe(24)
        self.lock = threading.RLock()
        self.handles: dict[str, subprocess.Popen[Any]] = {}
        self.watchdog_failures: dict[str, list[float]] = {}
        self.started_at = utc_now_iso()
        self.hostname = socket.gethostname()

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
                for eid, entry in raw_entries.items():
                    if isinstance(entry, dict):
                        entry.setdefault("shell", "auto")
                        entry.setdefault("pid_history", [])
                        entry.setdefault("child_pids", [])
                        entry.setdefault("last_pid", entry.get("pid"))
                        entry.setdefault("last_exit_code", None)
                        self.entries[eid] = entry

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

    def _safe_script_path(self, filename: str) -> Path:
        candidate = (self.scripts_dir / filename).resolve()
        try:
            candidate.relative_to(self.scripts_dir)
        except ValueError as exc:
            raise ValueError("Script path escapes scripts directory.") from exc
        return candidate

    def _safe_log_path(self, entry_id: str) -> Path:
        if not ENTRY_ID_RE.match(entry_id or ""):
            raise ValueError("Invalid entry ID.")
        candidate = (self.logs_dir / f"{entry_id}.log").resolve()
        try:
            candidate.relative_to(self.logs_dir)
        except ValueError as exc:
            raise ValueError("Log path escapes logs directory.") from exc
        return candidate

    def _append_log_line(self, entry_id: str, line: str) -> None:
        try:
            log_path = self._safe_log_path(entry_id)
            with log_path.open("ab") as fh:
                fh.write((line.rstrip("\r\n") + "\n").encode("utf-8", errors="replace"))
        except OSError:
            pass

    def _trim_log_if_needed(self, log_path: Path) -> None:
        try:
            if log_path.exists() and log_path.stat().st_size > MAX_LOG_BYTES:
                data = log_path.read_bytes()
                keep = data[-(MAX_LOG_BYTES // 2) :]
                nl = keep.find(b"\n")
                if nl != -1:
                    keep = keep[nl + 1 :]
                log_path.write_bytes(b"[relay] --- older output trimmed ---\n" + keep)
        except OSError:
            pass

    def _record_pid_start(self, entry: dict[str, Any], pid: int, started_iso: str, source: str) -> None:
        history = entry.setdefault("pid_history", [])
        if not isinstance(history, list):
            history = []
            entry["pid_history"] = history
        history.insert(0, {
            "pid": pid,
            "started_at": started_iso,
            "ended_at": None,
            "exit_code": None,
            "status": "running",
            "trigger": source,
            "child_pids": [],
            "chain": [],
        })
        del history[MAX_PID_HISTORY:]
        entry["last_pid"] = pid
        entry["last_exit_code"] = None
        entry["process_chain"] = []
        entry["child_pids"] = []

    def _sync_latest_history_chain(
        self,
        entry: dict[str, Any],
        chain: list[dict[str, Any]],
        child_pids: list[int],
    ) -> None:
        history = entry.get("pid_history")
        if not isinstance(history, list) or not history:
            return
        latest = history[0]
        latest["child_pids"] = list(child_pids)
        latest["chain"] = [
            {
                "pid": int(n.get("pid") or 0),
                "ppid": int(n.get("ppid") or 0),
                "name": str(n.get("name") or ""),
                "depth": int(n.get("depth") or 0),
                "alive": bool(n.get("alive")),
                "orphaned": bool(n.get("orphaned")),
            }
            for n in chain[:20]
        ]

    def _mark_pid_ended(
        self,
        entry: dict[str, Any],
        pid: Optional[int],
        status_label: str,
        exit_code: Optional[int] = None,
    ) -> None:
        ended_iso = utc_now_iso()
        history = entry.setdefault("pid_history", [])
        if isinstance(history, list):
            for rec in history:
                if rec.get("status") == "running" and (pid is None or rec.get("pid") == pid):
                    rec["status"] = status_label
                    rec["ended_at"] = ended_iso
                    rec["exit_code"] = exit_code
                    break
        if exit_code is not None:
            entry["last_exit_code"] = exit_code

    def _refresh_entry_runtime(self, entry: dict[str, Any]) -> dict[str, Any]:
        entry_id = entry["id"]
        handle = self.handles.get(entry_id)
        prev_pid = entry.get("pid")
        last_pid = entry.get("last_pid")
        prev_chain = list(entry.get("process_chain") or [])
        was_running = entry.get("status") == "running"
        alive, rc = pid_is_alive(prev_pid, handle)
        changed = False

        root_for_chain = prev_pid if (alive and prev_pid) else (prev_pid or last_pid)
        chain = inspect_process_chain(root_for_chain, previous_chain=prev_chain) if (root_for_chain or prev_chain) else []
        root_int = int(root_for_chain) if root_for_chain else None
        live_children = sorted(
            int(node["pid"])
            for node in chain
            if node.get("alive") and node.get("pid") and int(node["pid"]) != root_int
        )
        orphaned_children = sorted(
            int(node["pid"])
            for node in chain
            if node.get("alive") and node.get("orphaned")
        )

        if alive and prev_pid:
            entry["status"] = "running"
            entry["last_pid"] = prev_pid
            entry["child_pids"] = live_children
            entry["process_chain"] = chain
            self._sync_latest_history_chain(entry, chain, live_children)
        else:
            if handle is not None and rc is not None:
                self.handles.pop(entry_id, None)
            if was_running or prev_pid is not None:
                status_label = "completed" if rc == 0 else "exited"
                self._mark_pid_ended(entry, prev_pid, status_label=status_label, exit_code=rc)
                suffix = f" (exit code {rc})" if rc is not None else ""
                verb = "completed" if rc == 0 else "exited"
                orphan_note = (
                    f" — {len(orphaned_children)} child process(es) still running: {', '.join(str(p) for p in orphaned_children)}"
                    if orphaned_children
                    else ""
                )
                self._append_log_line(entry_id, f"[relay {utc_now_iso()}] Process PID {prev_pid} {verb}{suffix}{orphan_note}.")
                # Clean exit (rc == 0) or non-autostart one-shot entries should NOT be auto-restarted
                if rc == 0 or not entry.get("autostart"):
                    entry["desired_state"] = "stopped"
                    if rc == 0:
                        entry["last_check_result"] = f"completed (exit code 0, last PID {prev_pid}){orphan_note}"
                changed = True
            entry["status"] = "stopped"
            entry["pid"] = None
            entry["child_pids"] = orphaned_children or live_children
            entry["process_chain"] = chain
            self._sync_latest_history_chain(entry, chain, entry["child_pids"])

        if changed:
            self._save()

        out = dict(entry)
        out["uptime_seconds"] = compute_uptime_seconds(entry.get("last_started_at")) if out["status"] == "running" else None
        out["pid_history"] = list(entry.get("pid_history") or [])
        out["child_pids"] = list(entry.get("child_pids") or [])
        out["process_chain"] = list(entry.get("process_chain") or [])
        out["active_children_count"] = len(out["child_pids"])
        out["orphaned_children_count"] = len(orphaned_children)
        return out

    def _build_tracked_pids(self, entries_out: list[dict[str, Any]]) -> list[dict[str, Any]]:
        tracked: list[dict[str, Any]] = []
        for e in entries_out:
            history = e.get("pid_history") or []
            latest = history[0] if history else None
            chain = e.get("process_chain") or []
            active_children = e.get("active_children_count") or 0
            if e.get("status") == "running" or active_children > 0 or latest is not None:
                root_pid = e.get("pid") or (latest.get("pid") if latest else None)
                root_node = next((n for n in chain if n.get("pid") == root_pid), None)
                tracked.append({
                    "entry_id": e["id"],
                    "name": e["name"],
                    "category": e["category"],
                    "shell": e.get("shell") or "auto",
                    "status": e["status"],
                    "pid": root_pid,
                    "root_name": root_node.get("name") if root_node else None,
                    "child_pids": e.get("child_pids") or [],
                    "child_count": max(0, len(chain) - (1 if root_node else 0)),
                    "active_children_count": active_children,
                    "orphaned_children_count": e.get("orphaned_children_count") or 0,
                    "process_chain": chain,
                    "started_at": e.get("last_started_at") or (latest.get("started_at") if latest else None),
                    "ended_at": None if e["status"] == "running" else (latest.get("ended_at") if latest else None),
                    "exit_code": None if e["status"] == "running" else e.get("last_exit_code"),
                    "uptime_seconds": e.get("uptime_seconds"),
                    "trigger": latest.get("trigger") if latest else e.get("created_by"),
                })
        tracked.sort(
            key=lambda r: (
                0 if r["status"] == "running" else (0 if r["active_children_count"] > 0 else 1),
                r.get("started_at") or "",
            ),
            reverse=False,
        )
        return tracked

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
                "available_shells": detect_available_shells(),
                "allowed_script_extensions": sorted(ALLOWED_SCRIPT_EXTENSIONS),
                "tracked_pids": self._build_tracked_pids(entries_out),
                "scripts": scripts,
                "commands": commands,
            }
            if include_local_secrets:
                addr_entries = discover_local_address_entries(self.port)
                result["pairing_token"] = self.pairing_token
                result["address_entries"] = addr_entries
                result["suggested_addresses"] = [
                    f"{a['label']} ({a['interface']}): {a['url']}"
                    for a in addr_entries
                    if a.get("recommended")
                ] or discover_local_addresses(self.port)
                result["scripts_dir"] = str(self.scripts_dir)
                result["logs_dir"] = str(self.logs_dir)
                result["local_csrf_token"] = self.local_csrf_token
            return result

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
            return None, "Script file exceeds the 512 KB upload limit."

        target_path = self._safe_script_path(clean_file)
        target_path.write_bytes(encoded)
        if target_path.suffix.lower() in {".sh", ".bash", ".zsh", ".fish"} and os.name != "nt":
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
                "shell": Path(clean_file).suffix.lower().lstrip("."),
                "status": "stopped",
                "pid": None,
                "last_pid": None,
                "child_pids": [],
                "last_exit_code": None,
                "pid_history": [],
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
        self, name: str, command_text: str, autostart: bool, source: str, shell: str = "auto"
    ) -> tuple[Optional[dict[str, Any]], Optional[str]]:
        clean_name = (name or "").strip()
        clean_cmd = (command_text or "").strip()
        clean_shell = (shell or "auto").strip().lower()
        if clean_shell not in SUPPORTED_COMMAND_SHELLS:
            return None, f"Unsupported shell '{clean_shell}'. Supported: {', '.join(SUPPORTED_COMMAND_SHELLS)}."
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
                "shell": clean_shell,
                "status": "stopped",
                "pid": None,
                "last_pid": None,
                "child_pids": [],
                "last_exit_code": None,
                "pid_history": [],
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
        try:
            log_path = self._safe_log_path(entry_id)
            if log_path.exists():
                log_path.unlink()
        except (OSError, ValueError):
            pass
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

    def read_entry_output(
        self, entry_id: str, source: str, max_bytes: int = OUTPUT_TAIL_BYTES
    ) -> tuple[Optional[dict[str, Any]], int, str]:
        with self.lock:
            if source == "phone" and self.connection_state == "HARD_OFF":
                return (
                    None,
                    HTTPStatus.FORBIDDEN,
                    "Connection was killed on the target computer (hard off).",
                )
            entry = self.entries.get(entry_id)
            if not entry:
                return None, HTTPStatus.NOT_FOUND, "Entry not found."
            refreshed = self._refresh_entry_runtime(entry)
        try:
            log_path = self._safe_log_path(entry_id)
        except ValueError as exc:
            return None, HTTPStatus.BAD_REQUEST, str(exc)

        output = ""
        truncated = False
        byte_size = 0
        updated_at: Optional[str] = None
        if log_path.exists():
            try:
                stat = log_path.stat()
                byte_size = stat.st_size
                updated_at = datetime.fromtimestamp(stat.st_mtime, tz=timezone.utc).isoformat(timespec="seconds")
                with log_path.open("rb") as fh:
                    if byte_size > max_bytes:
                        fh.seek(byte_size - max_bytes)
                        truncated = True
                    raw = fh.read(max_bytes)
                output = raw.decode("utf-8", errors="replace")
            except OSError as exc:
                return None, HTTPStatus.INTERNAL_SERVER_ERROR, f"Could not read output log: {exc}"

        return {
            "entry": refreshed,
            "output": output,
            "truncated": truncated,
            "byte_size": byte_size,
            "updated_at": updated_at,
        }, HTTPStatus.OK, "OK"

    def clear_entry_output(self, entry_id: str, source: str) -> tuple[bool, int, str]:
        with self.lock:
            if source == "phone" and self.connection_state == "HARD_OFF":
                return False, HTTPStatus.FORBIDDEN, "Connection was killed on the target computer (hard off)."
            if entry_id not in self.entries:
                return False, HTTPStatus.NOT_FOUND, "Entry not found."
        try:
            log_path = self._safe_log_path(entry_id)
            log_path.write_bytes(b"")
            return True, HTTPStatus.OK, "Console output cleared."
        except (OSError, ValueError) as exc:
            return False, HTTPStatus.INTERNAL_SERVER_ERROR, f"Could not clear output: {exc}"

    def _spawn_entry(self, entry: dict[str, Any], source: str) -> subprocess.Popen[Any]:
        log_path = self._safe_log_path(entry["id"])
        self._trim_log_if_needed(log_path)
        env = os.environ.copy()
        env["PYTHONUNBUFFERED"] = "1"
        env["PYTHONIOENCODING"] = "utf-8"

        log_fh = log_path.open("ab")
        try:
            header = f"\n=== [{utc_now_iso()}] Starting '{entry['name']}' (trigger: {source}, shell: {entry.get('shell') or 'auto'}) ===\n"
            log_fh.write(header.encode("utf-8", errors="replace"))
            log_fh.flush()

            kwargs: dict[str, Any] = {
                "stdin": subprocess.DEVNULL,
                "stdout": log_fh,
                "stderr": subprocess.STDOUT,
                "cwd": str(self.scripts_dir),
                "env": env,
            }
            if os.name == "nt":
                kwargs["creationflags"] = subprocess.CREATE_NEW_PROCESS_GROUP  # type: ignore[attr-defined]
            else:
                kwargs["start_new_session"] = True

            if entry["category"] == "script":
                path = self._safe_script_path(entry["filename"])
                if not path.exists():
                    raise FileNotFoundError(f"Script file not found: {entry['filename']}")
                argv = build_script_argv(path)
                proc = subprocess.Popen(argv, **kwargs)
            else:
                spawn_target, use_shell = build_command_spawn(
                    entry.get("command_text") or "",
                    entry.get("shell") or "auto",
                )
                proc = subprocess.Popen(spawn_target, shell=use_shell, **kwargs)

            log_fh.write(f"[relay] Spawned PID {proc.pid}\n".encode("utf-8"))
            log_fh.flush()
            return proc
        finally:
            # Child inherits its own FD copy; parent closes immediately so detached process keeps writing.
            log_fh.close()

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
            old_children = list(entry.get("child_pids") or [])
            old_handle = self.handles.pop(entry_id, None)
            alive_now, _ = pid_is_alive(old_pid, old_handle)
            if alive_now and not restart:
                refreshed = self._refresh_entry_runtime(entry)
                entry["last_check_result"] = f"started and still running (PID {old_pid})"
                self._save()
                refreshed["last_check_result"] = entry["last_check_result"]
                return refreshed, HTTPStatus.OK, f"already running (PID {old_pid})"

        if alive_now or restart or old_children:
            terminate_process(old_pid, old_handle, extra_pids=old_children)
            with self.lock:
                if entry_id in self.entries and old_pid:
                    self._mark_pid_ended(self.entries[entry_id], old_pid, status_label="restarted")
                    self._append_log_line(entry_id, f"[relay {utc_now_iso()}] Stopped previous PID {old_pid} for restart.")

        try:
            proc = self._spawn_entry(entry, source=source)
        except Exception as exc:
            self._append_log_line(entry_id, f"[relay {utc_now_iso()}] Launch error: {exc}")
            with self.lock:
                if entry_id in self.entries:
                    e = self.entries[entry_id]
                    e["status"] = "stopped"
                    e["pid"] = None
                    e["child_pids"] = []
                    e["last_started_at"] = utc_now_iso()
                    e["last_check_result"] = f"failed to start: {exc}"
                    self._save()
                    return self._refresh_entry_runtime(e), HTTPStatus.BAD_REQUEST, f"failed to start: {exc}"
            return None, HTTPStatus.INTERNAL_SERVER_ERROR, str(exc)

        started_iso = utc_now_iso()
        with self.lock:
            self.handles[entry_id] = proc
            if source != "watchdog":
                self.watchdog_failures.pop(entry_id, None)
            if entry_id in self.entries:
                e = self.entries[entry_id]
                e["pid"] = proc.pid
                e["status"] = "running"
                e["last_started_at"] = started_iso
                e["desired_state"] = "running"
                e["stop_source"] = "none"
                e["last_check_result"] = f"starting (PID {proc.pid})..."
                self._record_pid_start(e, proc.pid, started_iso, source)
                self._save()

        # Short delay before checking if PID survived startup
        time.sleep(self.start_check_delay)
        alive, rc = pid_is_alive(proc.pid, proc)

        with self.lock:
            if entry_id not in self.entries:
                return None, HTTPStatus.NOT_FOUND, "Entry deleted while starting."
            e = self.entries[entry_id]
            if alive:
                chain = inspect_process_chain(proc.pid)
                children = sorted(
                    int(node["pid"])
                    for node in chain
                    if node.get("alive") and node.get("pid") and int(node["pid"]) != proc.pid
                )
                child_note = f" · children: {', '.join(str(c) for c in children)}" if children else ""
                msg = f"started and still running (PID {proc.pid}{child_note})"
                e["status"] = "running"
                e["pid"] = proc.pid
                e["child_pids"] = children
                e["process_chain"] = chain
                e["last_check_result"] = msg
                self._sync_latest_history_chain(e, chain, children)
            else:
                self.handles.pop(entry_id, None)
                suffix = f" (exit code {rc})" if rc is not None else ""
                if rc == 0:
                    msg = f"started and completed{suffix}"
                    status_label = "completed"
                else:
                    msg = f"started and already exited{suffix}"
                    status_label = "exited"
                e["status"] = "stopped"
                e["pid"] = None
                e["child_pids"] = []
                # Prevent watchdog loops when a command finishes immediately or isn't configured for autostart
                if rc == 0 or not e.get("autostart"):
                    e["desired_state"] = "stopped"
                e["last_check_result"] = msg
                self._mark_pid_ended(e, proc.pid, status_label=status_label, exit_code=rc)
                self._append_log_line(entry_id, f"[relay {utc_now_iso()}] Process PID {proc.pid} {status_label}{suffix}.")
            self._save()
            return self._refresh_entry_runtime(e), HTTPStatus.OK, msg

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
            chain_pids = [
                int(n["pid"])
                for n in (entry.get("process_chain") or [])
                if n.get("pid") and n.get("alive")
            ] + [int(p) for p in (entry.get("child_pids") or []) if p]
            handle = self.handles.pop(entry_id, None)
            entry["desired_state"] = "stopped"
            entry["stop_source"] = "local" if source == "local" else "phone"
            entry["pid"] = None
            entry["child_pids"] = []
            entry["status"] = "stopped"
            entry["last_check_result"] = (
                "stopped on target computer (hard off)"
                if source == "local"
                else "stopped by phone (soft off)"
            )
            self._mark_pid_ended(entry, pid, status_label=f"stopped ({source})")
            self._save()

        terminate_process(pid, handle, extra_pids=chain_pids)
        if pid or chain_pids:
            targets_note = ", ".join(str(p) for p in ([pid] if pid else []) + [c for c in sorted(set(chain_pids)) if c != pid])
            self._append_log_line(entry_id, f"[relay {utc_now_iso()}] Terminated process chain ({targets_note}) by {source}.")
        with self.lock:
            updated = self.entries.get(entry_id)
            if not updated:
                return None, HTTPStatus.NOT_FOUND, "Entry not found."
            return self._refresh_entry_runtime(updated), HTTPStatus.OK, updated["last_check_result"]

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
        now = time.time()
        max_rapid_restarts = 3
        crash_window_sec = 60.0
        with self.lock:
            if self.connection_state != "ACTIVE":
                return
            to_restart: list[str] = []
            changed = False
            for eid, entry in self.entries.items():
                if entry.get("desired_state") != "running" or entry.get("stop_source") != "none":
                    continue
                handle = self.handles.get(eid)
                prev_pid = entry.get("pid")
                alive, rc = pid_is_alive(prev_pid, handle)
                if alive:
                    # Clear stale failure history once stable past crash window
                    uptime = compute_uptime_seconds(entry.get("last_started_at"))
                    if uptime is not None and uptime >= crash_window_sec:
                        self.watchdog_failures.pop(eid, None)
                    continue

                if handle is not None and rc is not None:
                    self.handles.pop(eid, None)

                # Clean exit (exit code 0) or manual one-shot entries (autostart off) finish without restart
                if rc == 0 or not entry.get("autostart"):
                    status_label = "completed" if rc == 0 else "exited"
                    if entry.get("status") == "running" or prev_pid is not None:
                        self._mark_pid_ended(entry, prev_pid, status_label=status_label, exit_code=rc)
                        suffix = f" (exit code {rc})" if rc is not None else ""
                        self._append_log_line(eid, f"[relay {utc_now_iso()}] Process PID {prev_pid} {status_label}{suffix}.")
                    entry["status"] = "stopped"
                    entry["pid"] = None
                    entry["child_pids"] = []
                    entry["desired_state"] = "stopped"
                    if rc == 0:
                        entry["last_check_result"] = f"completed (exit code 0, last PID {prev_pid})"
                    changed = True
                    continue

                # Autostart entry crashed unexpectedly — apply crash-loop guard
                recent = [ts for ts in self.watchdog_failures.get(eid, []) if (now - ts) <= crash_window_sec]
                if len(recent) >= max_rapid_restarts:
                    if entry.get("status") == "running" or prev_pid is not None:
                        self._mark_pid_ended(entry, prev_pid, status_label="exited", exit_code=rc)
                    entry["status"] = "stopped"
                    entry["pid"] = None
                    entry["child_pids"] = []
                    entry["desired_state"] = "stopped"
                    entry["last_check_result"] = (
                        f"auto-restart paused after {max_rapid_restarts} rapid failures within {int(crash_window_sec)}s"
                    )
                    self._append_log_line(eid, f"[relay {utc_now_iso()}] Watchdog paused auto-restart after repeated failures.")
                    print(f"[watchdog] Paused {entry.get('name', eid)}: {entry['last_check_result']}")
                    changed = True
                    continue

                recent.append(now)
                self.watchdog_failures[eid] = recent
                to_restart.append(eid)

            if changed:
                self._save()

        for eid in to_restart:
            with self.lock:
                if self.connection_state != "ACTIVE":
                    return
            entry, _, msg = self.start_or_restart_entry(eid, source="watchdog", restart=True)
            name = entry.get("name") if entry else eid
            print(f"[watchdog] Restarted {name}: {msg}")


def make_handler(state: RelayState, allow_non_private: bool, static_dir: Path):
    class RelayHandler(BaseHTTPRequestHandler):
        server_version = "RelayHelper/1.1"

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
            elif action == "output" and len(parts) == 3 and parts[2] == "clear":
                ok, code, msg = state.clear_entry_output(entry_id, source=source)
                self._send_json(code, {"ok": ok, "message": msg})
            elif action == "open" and source == "local":
                ok, code, msg = state.open_script_for_edit(entry_id)
                self._send_json(code, {"ok": ok, "message": msg})
            else:
                self._send_json(HTTPStatus.NOT_FOUND, {"error": "not_found", "message": "Unknown entry action."})

        def do_GET(self) -> None:  # noqa: N802
            path = urlparse(self.path).path.rstrip("/") or "/"

            if path in {"/", "/index.html"}:
                if not is_loopback_ip(self.client_address[0]):
                    self._send_json(
                        HTTPStatus.FORBIDDEN,
                        {"error": "local_only", "message": f"Open http://127.0.0.1:{state.port} directly on the target computer."},
                    )
                    return
                index_file = static_dir / "index.html"
                if not index_file.exists():
                    self._send_json(HTTPStatus.INTERNAL_SERVER_ERROR, {"error": "missing_ui", "message": "static/index.html missing."})
                    return
                html = index_file.read_text(encoding="utf-8").replace("__RELAY_LOCAL_TOKEN__", state.local_csrf_token)
                self._send_html(html)
                return

            if path == "/api/v1/health":
                if not self._require_private_ip():
                    return
                self._send_json(HTTPStatus.OK, {"ok": True, "api_version": API_VERSION, "hostname": state.hostname})
                return

            if path == "/api/v1/status":
                if not self._require_phone_auth():
                    return
                self._send_json(HTTPStatus.OK, state.snapshot_status(include_local_secrets=False))
                return

            if path.startswith("/api/v1/entries/") and path.endswith("/output"):
                if not self._require_phone_auth():
                    return
                parts = path[len("/api/v1/entries/"):].split("/")
                if len(parts) == 2 and parts[1] == "output":
                    data, code, msg = state.read_entry_output(parts[0], source="phone")
                    self._send_json(code, data if data is not None else {"error": "output_error", "message": msg})
                    return

            if path == "/local/status":
                if not self._require_local_authority(require_csrf=True):
                    return
                self._send_json(HTTPStatus.OK, state.snapshot_status(include_local_secrets=True))
                return

            if path.startswith("/local/entries/") and path.endswith("/output"):
                if not self._require_local_authority(require_csrf=True):
                    return
                parts = path[len("/local/entries/"):].split("/")
                if len(parts) == 2 and parts[1] == "output":
                    data, code, msg = state.read_entry_output(parts[0], source="local")
                    self._send_json(code, data if data is not None else {"error": "output_error", "message": msg})
                    return

            self._send_json(HTTPStatus.NOT_FOUND, {"error": "not_found", "message": "Endpoint not found."})

        def do_POST(self) -> None:  # noqa: N802
            path = urlparse(self.path).path.rstrip("/")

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
                        shell=str(body.get("shell") or "auto"),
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
                        shell=str(body.get("shell") or "auto"),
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
    parser.add_argument("--data-dir", default="./relay_data", help="Directory for state.json, scripts/, and logs/")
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
    shells = [s["id"] for s in detect_available_shells() if s["id"] != "auto"]


    print("=" * 68)
    print(f"  Relay Helper v{API_VERSION} is running ({platform.system()})")
    print(f"  Local authority console : http://127.0.0.1:{args.port}")
    print("  Network interfaces & pairing addresses (match your phone's subnet, or use Tailscale):")
    for item in addrs:
        tag = f"{item['label']}".ljust(9)
        iface = item["interface"]
        print(f"    - [{tag}] {iface}: {item['url']}")
    print(f"  Detected shells         : {', '.join(shells) or 'default'}")

    print(f"  Pairing token           : {state.pairing_token}")
    print(f"  Connection state        : {state.connection_state}")
    print(f"  Scripts directory       : {state.scripts_dir}")
    print(f"  Logs directory          : {state.logs_dir}")
    if os.name == "nt":
        print(f'  Windows Firewall tip    : New-NetFirewallRule -DisplayName "Relay Helper" -Direction Inbound -Protocol TCP -LocalPort {args.port} -Action Allow -Profile Private')
    print("=" * 68)

    try:
        server.serve_forever()
    except KeyboardInterrupt:
        print("\nShutting down Relay Helper (running scripts stay detached).")
    finally:
        stop_event.set()
        server.server_close()


if __name__ == "__main__":
    main()
