#!/usr/bin/env python3
"""
Cross-platform OS utilities for Relay Helper (Linux, Windows, macOS).
Zero external dependencies (Python 3.9+ standard library only).
"""

from __future__ import annotations

import ipaddress
import json
import os
import platform
import re
import shutil
import signal
import socket
import subprocess
import sys
import time
from pathlib import Path
from typing import Any, Optional

ALLOWED_SCRIPT_EXTENSIONS = {".py", ".sh", ".bash", ".zsh", ".fish", ".ps1", ".bat", ".cmd"}
SUPPORTED_COMMAND_SHELLS = ("auto", "pwsh", "powershell", "cmd", "bash", "sh", "zsh", "fish")

PRIVATE_NETWORKS = [
    ipaddress.ip_network("127.0.0.0/8"),
    ipaddress.ip_network("10.0.0.0/8"),
    ipaddress.ip_network("172.16.0.0/12"),
    ipaddress.ip_network("192.168.0.0/16"),
    ipaddress.ip_network("100.64.0.0/10"),  # Tailscale IPv4 CGNAT
    ipaddress.ip_network("169.254.0.0/16"),
    ipaddress.ip_network("::1/128"),
    ipaddress.ip_network("fc00::/7"),       # ULA / Tailscale IPv6
    ipaddress.ip_network("fe80::/10"),
]

VIRTUAL_IFACE_PATTERNS = (
    "vethernet",
    "wsl",
    "hyper-v",
    "docker",
    "br-",
    "virbr",
    "vbox",
    "virtualbox",
    "vmware",
    "vmnet",
    "podman",
    "cni",
    "flannel",
    "veth",
    "teredo",
    "isatap",
    "loopback",
)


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


def is_tailscale_ip(ip: str) -> bool:
    try:
        addr = ipaddress.ip_address(ip)
        return addr in ipaddress.ip_network("100.64.0.0/10")
    except ValueError:
        return False


def is_likely_virtual_interface(iface_name: str, ip: str) -> bool:
    lower_name = (iface_name or "").lower()
    if any(pat in lower_name for pat in VIRTUAL_IFACE_PATTERNS):
        return True
    try:
        addr = ipaddress.ip_address(ip)
        if addr in ipaddress.ip_network("172.16.0.0/12") and ip.endswith(".1"):
            return True
        if ip.endswith(".1") and (ip.startswith("192.168.88.") or ip.startswith("192.168.122.")):
            return True
    except ValueError:
        pass
    return False


def _find_windows_git_shell(name: str) -> Optional[str]:
    if os.name != "nt":
        return None
    candidates = [
        Path(os.environ.get("ProgramFiles", r"C:\Program Files")) / "Git" / "bin" / f"{name}.exe",
        Path(os.environ.get("ProgramFiles", r"C:\Program Files")) / "Git" / "usr" / "bin" / f"{name}.exe",
        Path(os.environ.get("ProgramFiles(x86)", r"C:\Program Files (x86)")) / "Git" / "bin" / f"{name}.exe",
    ]
    for path in candidates:
        if path.exists():
            return str(path)
    return None


def resolve_shell_executable(shell_name: str) -> Optional[str]:
    name = (shell_name or "").strip().lower()
    if name == "pwsh":
        return shutil.which("pwsh")
    if name == "powershell":
        return shutil.which("powershell") or shutil.which("powershell.exe") or shutil.which("pwsh")
    if name == "cmd":
        return os.environ.get("COMSPEC") if os.name == "nt" else shutil.which("cmd.exe")
    if name in {"bash", "sh", "zsh", "fish"}:
        found = shutil.which(name)
        if found:
            return found
        if os.name == "nt" and name in {"bash", "sh"}:
            return _find_windows_git_shell(name)
        if name == "sh" and os.name != "nt" and Path("/bin/sh").exists():
            return "/bin/sh"
        return None
    return None


def detect_available_shells() -> list[dict[str, Any]]:
    default_label = "Default (cmd)" if os.name == "nt" else "Default (sh)"
    shells: list[dict[str, Any]] = [{"id": "auto", "label": default_label, "available": True}]
    specs = [
        ("pwsh", "PowerShell 7 (pwsh)"),
        ("powershell", "Windows PowerShell"),
        ("cmd", "Command Prompt (cmd)"),
        ("bash", "Bash"),
        ("sh", "POSIX sh"),
        ("zsh", "Zsh"),
        ("fish", "Fish"),
    ]
    for sid, label in specs:
        exe = resolve_shell_executable(sid)
        if sid == "powershell" and os.name != "nt":
            # On Linux/macOS, pwsh is the real PowerShell binary; avoid duplicate entry
            continue
        if sid == "cmd" and os.name != "nt":
            continue
        if exe:
            shells.append({"id": sid, "label": label, "path": exe, "available": True})
    return shells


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
        allowed = ", ".join(sorted(ALLOWED_SCRIPT_EXTENSIONS))
        return None, f"Unsupported script type '{ext or 'none'}'. Allowed: {allowed}."
    cleaned = "".join(ch if (ch.isalnum() or ch in "._-") else "_" for ch in base)
    if Path(cleaned).suffix.lower() not in ALLOWED_SCRIPT_EXTENSIONS:
        allowed = ", ".join(sorted(ALLOWED_SCRIPT_EXTENSIONS))
        return None, f"Unsupported script type. Allowed: {allowed}."
    return cleaned, None


def build_script_argv(script_path: Path) -> list[str]:
    ext = script_path.suffix.lower()
    if ext == ".py":
        return [sys.executable, "-u", str(script_path)]
    if ext == ".ps1":
        exe = resolve_shell_executable("pwsh") or resolve_shell_executable("powershell")
        if not exe:
            raise ValueError("PowerShell (pwsh or powershell) is not installed on this computer.")
        return [exe, "-NoProfile", "-ExecutionPolicy", "Bypass", "-File", str(script_path)]
    if ext in {".bat", ".cmd"}:
        if os.name != "nt":
            raise ValueError(f"{ext} batch scripts can only run on Windows.")
        cmd_exe = resolve_shell_executable("cmd") or "cmd.exe"
        return [cmd_exe, "/c", str(script_path)]
    if ext in {".sh", ".bash", ".zsh", ".fish"}:
        shell_key = ext.lstrip(".")
        exe = resolve_shell_executable(shell_key)
        if not exe and shell_key in {"bash", "zsh"}:
            exe = resolve_shell_executable("sh")
        if not exe:
            raise ValueError(f"Shell '{shell_key}' is not installed on this computer.")
        return [exe, str(script_path)]
    allowed = ", ".join(sorted(ALLOWED_SCRIPT_EXTENSIONS))
    raise ValueError(f"Unsupported script extension '{ext}'. Allowed: {allowed}.")


def build_command_spawn(command_text: str, shell_type: str = "auto") -> tuple[Any, bool]:
    cmd = (command_text or "").strip()
    if not cmd:
        raise ValueError("Command text is empty.")
    sh = (shell_type or "auto").strip().lower()
    if sh not in SUPPORTED_COMMAND_SHELLS:
        sh = "auto"
    if sh == "auto":
        return cmd, True
    if sh == "pwsh":
        exe = resolve_shell_executable("pwsh") or resolve_shell_executable("powershell")
        if not exe:
            raise ValueError("PowerShell (pwsh) is not installed on this computer.")
        return [exe, "-NoProfile", "-Command", cmd], False
    if sh == "powershell":
        exe = resolve_shell_executable("powershell") or resolve_shell_executable("pwsh")
        if not exe:
            raise ValueError("PowerShell is not installed on this computer.")
        return [exe, "-NoProfile", "-Command", cmd], False
    if sh == "cmd":
        if os.name != "nt":
            raise ValueError("cmd.exe is only available on Windows.")
        exe = resolve_shell_executable("cmd") or "cmd.exe"
        return [exe, "/c", cmd], False
    exe = resolve_shell_executable(sh)
    if not exe:
        raise ValueError(f"Shell '{sh}' is not installed on this computer.")
    return [exe, "-c", cmd], False


def _pid_alive_windows(pid: int) -> bool:
    try:
        import ctypes

        PROCESS_QUERY_LIMITED_INFORMATION = 0x1000
        STILL_ACTIVE = 259
        kernel32 = ctypes.windll.kernel32  # type: ignore[attr-defined]
        handle = kernel32.OpenProcess(PROCESS_QUERY_LIMITED_INFORMATION, False, int(pid))
        if not handle:
            return False
        try:
            exit_code = ctypes.c_ulong()
            if kernel32.GetExitCodeProcess(handle, ctypes.byref(exit_code)):
                return exit_code.value == STILL_ACTIVE
            return False
        finally:
            kernel32.CloseHandle(handle)
    except Exception:
        try:
            out = subprocess.run(
                ["tasklist", "/FI", f"PID eq {int(pid)}", "/NH"],
                capture_output=True,
                text=True,
                timeout=3,
                check=False,
            )
            return str(pid) in out.stdout
        except Exception:
            return False


def pid_is_alive(pid: Optional[int], handle: Optional[subprocess.Popen[Any]] = None) -> tuple[bool, Optional[int]]:
    if handle is not None:
        rc = handle.poll()
        if rc is not None:
            return False, rc
        return True, None
    if not pid or pid <= 0:
        return False, None
    if os.name == "nt":
        return _pid_alive_windows(int(pid)), None
    try:
        os.kill(int(pid), 0)
    except ProcessLookupError:
        return False, None
    except PermissionError:
        return True, None
    stat_path = Path(f"/proc/{int(pid)}/stat")
    if stat_path.exists():
        try:
            raw = stat_path.read_text(encoding="utf-8", errors="ignore")
            rparen = raw.rfind(")")
            if rparen != -1:
                after = raw[rparen + 2 :].split()
                if after and after[0] == "Z":
                    return False, None
        except OSError:
            pass
    return True, None


def _read_process_table() -> dict[int, dict[str, Any]]:
    """Return {pid: {pid, ppid, name, cmdline, alive}} across Linux, Windows, and macOS."""
    table: dict[int, dict[str, Any]] = {}
    system = platform.system()

    if system == "Linux" and Path("/proc").exists():
        try:
            for entry in os.scandir("/proc"):
                if not entry.name.isdigit():
                    continue
                pid = int(entry.name)
                proc_dir = Path(entry.path)
                ppid = 0
                name = ""
                is_zombie = False
                try:
                    status_text = (proc_dir / "status").read_text(encoding="utf-8", errors="ignore")
                    for line in status_text.splitlines():
                        if line.startswith("Name:"):
                            name = line.split(":", 1)[1].strip()
                        elif line.startswith("PPid:"):
                            ppid = int(line.split(":", 1)[1].strip())
                        elif line.startswith("State:"):
                            state_val = line.split(":", 1)[1].strip()
                            if state_val.startswith("Z"):
                                is_zombie = True
                except (OSError, ValueError):
                    continue
                cmdline = ""
                try:
                    raw_cmd = (proc_dir / "cmdline").read_bytes()
                    if raw_cmd:
                        cmdline = " ".join(
                            part.decode("utf-8", errors="replace")
                            for part in raw_cmd.split(b"\x00")
                            if part
                        )
                except OSError:
                    pass
                table[pid] = {
                    "pid": pid,
                    "ppid": ppid,
                    "name": name or str(pid),
                    "cmdline": cmdline[:240],
                    "alive": not is_zombie,
                }
        except OSError:
            return {}
        return table

    if os.name == "nt":
        try:
            import ctypes
            from ctypes import wintypes

            TH32CS_SNAPPROCESS = 0x00000002
            PROCESS_QUERY_LIMITED_INFORMATION = 0x1000
            INVALID_HANDLE_VALUE = ctypes.c_void_p(-1).value

            class PROCESSENTRY32W(ctypes.Structure):
                _fields_ = [
                    ("dwSize", wintypes.DWORD),
                    ("cntUsage", wintypes.DWORD),
                    ("th32ProcessID", wintypes.DWORD),
                    ("th32DefaultHeapID", ctypes.c_size_t),
                    ("th32ModuleID", wintypes.DWORD),
                    ("cntThreads", wintypes.DWORD),
                    ("th32ParentProcessID", wintypes.DWORD),
                    ("pcPriClassBase", ctypes.c_long),
                    ("dwFlags", wintypes.DWORD),
                    ("szExeFile", wintypes.WCHAR * 260),
                ]

            kernel32 = ctypes.windll.kernel32  # type: ignore[attr-defined]
            kernel32.CreateToolhelp32Snapshot.restype = wintypes.HANDLE
            snap = kernel32.CreateToolhelp32Snapshot(TH32CS_SNAPPROCESS, 0)
            if not snap or snap == INVALID_HANDLE_VALUE:
                return {}
            try:
                pe = PROCESSENTRY32W()
                pe.dwSize = ctypes.sizeof(PROCESSENTRY32W)
                if kernel32.Process32FirstW(snap, ctypes.byref(pe)):
                    while True:
                        pid = int(pe.th32ProcessID)
                        ppid = int(pe.th32ParentProcessID)
                        name = str(pe.szExeFile)
                        cmdline = ""
                        if pid > 0:
                            handle = kernel32.OpenProcess(PROCESS_QUERY_LIMITED_INFORMATION, False, pid)
                            if handle:
                                try:
                                    buf_len = wintypes.DWORD(512)
                                    buf = ctypes.create_unicode_buffer(512)
                                    if kernel32.QueryFullProcessImageNameW(handle, 0, buf, ctypes.byref(buf_len)):
                                        cmdline = buf.value
                                finally:
                                    kernel32.CloseHandle(handle)
                        table[pid] = {
                            "pid": pid,
                            "ppid": ppid,
                            "name": name or str(pid),
                            "cmdline": cmdline[:240],
                            "alive": True,
                        }
                        if not kernel32.Process32NextW(snap, ctypes.byref(pe)):
                            break
            finally:
                kernel32.CloseHandle(snap)
        except Exception:
            return {}
        return table

    # macOS / BSD fallback via single ps call
    if shutil.which("ps"):
        try:
            res = subprocess.run(
                ["ps", "-eo", "pid=,ppid=,stat=,comm=,args="],
                capture_output=True,
                text=True,
                timeout=3,
                check=False,
            )
            for line in res.stdout.splitlines():
                parts = line.strip().split(None, 4)
                if len(parts) < 4:
                    continue
                try:
                    pid = int(parts[0])
                    ppid = int(parts[1])
                except ValueError:
                    continue
                stat = parts[2]
                name = parts[3]
                cmdline = parts[4] if len(parts) > 4 else name
                table[pid] = {
                    "pid": pid,
                    "ppid": ppid,
                    "name": Path(name).name or name,
                    "cmdline": cmdline[:240],
                    "alive": not stat.startswith("Z"),
                }
        except Exception:
            return {}
    return table


def inspect_process_chain(
    root_pid: Optional[int],
    previous_chain: Optional[list[dict[str, Any]]] = None,
    max_nodes: int = 32,
) -> list[dict[str, Any]]:
    """
    Build an ordered process chain tree starting from root_pid and retaining
    previously seen descendant processes (including orphaned children whose
    parent exited while the child stayed alive).
    """
    if (not root_pid or root_pid <= 0) and not previous_chain:
        return []

    table = _read_process_table()
    ppid_map: dict[int, list[int]] = {}
    for pid, info in table.items():
        if info.get("alive", True):
            ppid_map.setdefault(int(info.get("ppid") or 0), []).append(pid)
    for children in ppid_map.values():
        children.sort()

    prev_by_pid: dict[int, dict[str, Any]] = {}
    for item in previous_chain or []:
        try:
            p = int(item.get("pid") or 0)
            if p > 0:
                prev_by_pid[p] = item
        except (TypeError, ValueError):
            continue

    chain: list[dict[str, Any]] = []
    seen: set[int] = set()

    def walk(pid: int, depth: int, orphaned_branch: bool) -> None:
        if pid <= 0 or pid in seen or len(chain) >= max_nodes:
            return
        seen.add(pid)
        live = table.get(pid)
        prev = prev_by_pid.get(pid)
        if live is not None:
            alive = bool(live.get("alive", True))
            chain.append({
                "pid": pid,
                "ppid": int(live.get("ppid") or (prev.get("ppid") if prev else 0) or 0),
                "name": str(live.get("name") or (prev.get("name") if prev else pid)),
                "cmdline": str(live.get("cmdline") or (prev.get("cmdline") if prev else "")),
                "depth": depth,
                "alive": alive,
                "orphaned": bool(orphaned_branch and alive),
            })
            if alive:
                for child_pid in ppid_map.get(pid, []):
                    walk(child_pid, depth + 1, orphaned_branch)
        elif prev is not None:
            chain.append({
                "pid": pid,
                "ppid": int(prev.get("ppid") or 0),
                "name": str(prev.get("name") or pid),
                "cmdline": str(prev.get("cmdline") or ""),
                "depth": depth,
                "alive": False,
                "orphaned": False,
            })

    if root_pid and root_pid > 0:
        walk(int(root_pid), depth=0, orphaned_branch=False)

    # Retain previously observed descendants (detects orphaned still-running children)
    root_alive = bool(chain and chain[0].get("alive"))
    for prev_item in previous_chain or []:
        if len(chain) >= max_nodes:
            break
        try:
            p = int(prev_item.get("pid") or 0)
            d = int(prev_item.get("depth") or 1)
        except (TypeError, ValueError):
            continue
        if p <= 0 or p in seen:
            continue
        live = table.get(p)
        if live is not None and live.get("alive", True):
            walk(p, depth=max(1, d), orphaned_branch=not root_alive)
        else:
            seen.add(p)
            chain.append({
                "pid": p,
                "ppid": int(prev_item.get("ppid") or 0),
                "name": str(prev_item.get("name") or p),
                "cmdline": str(prev_item.get("cmdline") or ""),
                "depth": max(0, d),
                "alive": False,
                "orphaned": False,
            })

    return chain[:max_nodes]


def find_child_pids(root_pid: Optional[int], previous_chain: Optional[list[dict[str, Any]]] = None) -> list[int]:
    """Return sorted live descendant PIDs spawned by root_pid (including orphaned tracked children)."""
    chain = inspect_process_chain(root_pid, previous_chain=previous_chain)
    root = int(root_pid) if root_pid and root_pid > 0 else None
    return sorted(
        int(node["pid"])
        for node in chain
        if node.get("alive") and node.get("pid") and int(node["pid"]) != root
    )


def terminate_process(
    pid: Optional[int],
    handle: Optional[subprocess.Popen[Any]] = None,
    extra_pids: Optional[list[int]] = None,
) -> None:
    self_pid = os.getpid()
    extras = sorted({
        int(p)
        for p in (extra_pids or [])
        if p and int(p) > 1 and int(p) != self_pid
    })

    if os.name == "nt":
        targets = []
        primary = handle.pid if handle is not None else pid
        if primary and int(primary) > 0 and int(primary) != self_pid:
            targets.append(int(primary))
        for p in extras:
            if p not in targets:
                targets.append(p)
        for target_pid in targets:
            try:
                subprocess.run(
                    ["taskkill", "/PID", str(target_pid), "/T", "/F"],
                    capture_output=True,
                    timeout=5,
                    check=False,
                )
            except Exception:
                if handle is not None and target_pid == handle.pid and handle.poll() is None:
                    try:
                        handle.terminate()
                    except OSError:
                        pass
        return

    if handle is not None and handle.poll() is None:
        try:
            os.killpg(os.getpgid(handle.pid), signal.SIGTERM)
            try:
                handle.wait(timeout=3.0)
            except subprocess.TimeoutExpired:
                os.killpg(os.getpgid(handle.pid), signal.SIGKILL)
        except (ProcessLookupError, PermissionError, OSError):
            pass
    elif pid and int(pid) > 0:
        try:
            try:
                os.killpg(os.getpgid(int(pid)), signal.SIGTERM)
            except OSError:
                os.kill(int(pid), signal.SIGTERM)
            time.sleep(0.4)
            alive, _ = pid_is_alive(pid)
            if alive:
                try:
                    os.killpg(os.getpgid(int(pid)), signal.SIGKILL)
                except OSError:
                    os.kill(int(pid), signal.SIGKILL)
        except (ProcessLookupError, PermissionError, OSError):
            pass

    # Terminate any surviving orphaned descendants that were tracked in the chain
    for ep in extras:
        alive, _ = pid_is_alive(ep, None)
        if not alive:
            continue
        try:
            try:
                os.killpg(os.getpgid(ep), signal.SIGTERM)
            except OSError:
                os.kill(ep, signal.SIGTERM)
            time.sleep(0.2)
            alive_after, _ = pid_is_alive(ep, None)
            if alive_after:
                try:
                    os.killpg(os.getpgid(ep), signal.SIGKILL)
                except OSError:
                    os.kill(ep, signal.SIGKILL)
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


def _discover_linux_interfaces() -> list[tuple[str, str]]:
    pairs: list[tuple[str, str]] = []
    if shutil.which("ip"):
        try:
            res = subprocess.run(["ip", "-j", "-4", "addr", "show"], capture_output=True, text=True, timeout=3, check=False)
            if res.returncode == 0 and res.stdout.strip():
                data = json.loads(res.stdout)
                for iface in data:
                    ifname = str(iface.get("ifname") or "unknown")
                    for info in iface.get("addr_info") or []:
                        ip = str(info.get("local") or "").strip()
                        if ip and not ip.startswith("127.") and not ip.startswith("169.254."):
                            pairs.append((ifname, ip))
                if pairs:
                    return pairs
        except Exception:
            pass
        try:
            res = subprocess.run(["ip", "-o", "-4", "addr", "show"], capture_output=True, text=True, timeout=3, check=False)
            for line in res.stdout.splitlines():
                parts = line.split()
                if len(parts) >= 4 and parts[2] == "inet":
                    ifname = parts[1]
                    ip = parts[3].split("/")[0]
                    if ip and not ip.startswith("127.") and not ip.startswith("169.254."):
                        pairs.append((ifname, ip))
        except Exception:
            pass
    return pairs


def _discover_windows_interfaces() -> list[tuple[str, str]]:
    pairs: list[tuple[str, str]] = []
    ps = resolve_shell_executable("pwsh") or resolve_shell_executable("powershell")
    if ps:
        cmd = (
            "Get-NetIPAddress -AddressFamily IPv4 | "
            "Where-Object { $_.IPAddress -ne '127.0.0.1' -and $_.IPAddress -notlike '169.254.*' } | "
            "Select-Object InterfaceAlias,IPAddress | ConvertTo-Json -Compress"
        )
        try:
            res = subprocess.run([ps, "-NoProfile", "-Command", cmd], capture_output=True, text=True, timeout=4, check=False)
            if res.returncode == 0 and res.stdout.strip():
                rows = json.loads(res.stdout)
                if isinstance(rows, dict):
                    rows = [rows]
                for row in rows:
                    alias = str(row.get("InterfaceAlias") or "Adapter").strip()
                    ip = str(row.get("IPAddress") or "").strip()
                    if ip:
                        pairs.append((alias, ip))
                if pairs:
                    return pairs
        except Exception:
            pass
    # Fallback to ipconfig parsing
    try:
        res = subprocess.run(["ipconfig"], capture_output=True, text=True, timeout=3, check=False)
        current_iface = "Adapter"
        for line in res.stdout.splitlines():
            if line and not line.startswith(" ") and line.rstrip().endswith(":"):
                current_iface = line.rstrip(":").replace("Ethernet adapter ", "").replace("Wireless LAN adapter ", "").replace("Unknown adapter ", "").strip()
            elif "IPv4 Address" in line or "IPv4" in line:
                match = re.search(r"(\d{1,3}(?:\.\d{1,3}){3})", line)
                if match:
                    ip = match.group(1)
                    if not ip.startswith("127.") and not ip.startswith("169.254."):
                        pairs.append((current_iface, ip))
    except Exception:
        pass
    return pairs


def _discover_macos_interfaces() -> list[tuple[str, str]]:
    pairs: list[tuple[str, str]] = []
    port_names: dict[str, str] = {}
    if shutil.which("networksetup"):
        try:
            res = subprocess.run(["networksetup", "-listallhardwareports"], capture_output=True, text=True, timeout=2, check=False)
            cur_port = ""
            for line in res.stdout.splitlines():
                if line.startswith("Hardware Port:"):
                    cur_port = line.split(":", 1)[1].strip()
                elif line.startswith("Device:") and cur_port:
                    dev = line.split(":", 1)[1].strip()
                    port_names[dev] = f"{cur_port} ({dev})"
        except Exception:
            pass
    if shutil.which("ifconfig"):
        try:
            res = subprocess.run(["ifconfig"], capture_output=True, text=True, timeout=3, check=False)
            cur_iface = ""
            for line in res.stdout.splitlines():
                if line and not line.startswith(("\t", " ")) and ":" in line:
                    cur_iface = line.split(":", 1)[0].strip()
                elif cur_iface and "inet " in line and "inet6" not in line:
                    parts = line.strip().split()
                    if len(parts) >= 2:
                        ip = parts[1]
                        if not ip.startswith("127.") and not ip.startswith("169.254."):
                            pairs.append((port_names.get(cur_iface, cur_iface), ip))
        except Exception:
            pass
    return pairs


def discover_local_address_entries(port: int) -> list[dict[str, Any]]:
    """Return structured address entries with real OS interface names and LAN/Tailscale/Virtual classification."""
    system = platform.system()
    raw_pairs: list[tuple[str, str]] = []
    if system == "Windows":
        raw_pairs = _discover_windows_interfaces()
    elif system == "Linux":
        raw_pairs = _discover_linux_interfaces()
    elif system == "Darwin":
        raw_pairs = _discover_macos_interfaces()

    # Merge primary outbound socket IP and hostname IPs if not already present
    seen_ips: dict[str, str] = {}
    for iface, ip in raw_pairs:
        if ip not in seen_ips:
            seen_ips[ip] = iface

    try:
        with socket.socket(socket.AF_INET, socket.SOCK_DGRAM) as s:
            s.connect(("10.255.255.255", 1))
            primary = s.getsockname()[0]
            if primary and primary != "0.0.0.0" and not primary.startswith("127.") and primary not in seen_ips:
                seen_ips[primary] = "Primary LAN"
    except OSError:
        pass

    try:
        for info in socket.getaddrinfo(socket.gethostname(), None, socket.AF_INET):
            ip = info[4][0]
            if ip and not ip.startswith("127.") and not ip.startswith("169.254.") and ip not in seen_ips:
                seen_ips[ip] = "Network Adapter"
    except OSError:
        pass

    tailscale_ips: set[str] = set()
    if shutil.which("tailscale"):
        try:
            res = subprocess.run(["tailscale", "ip", "-4"], capture_output=True, text=True, timeout=2, check=False)
            for line in res.stdout.splitlines():
                ip = line.strip()
                if ip:
                    tailscale_ips.add(ip)
                    if ip not in seen_ips:
                        seen_ips[ip] = "Tailscale"
        except Exception:
            pass

    lan_entries: list[dict[str, Any]] = []
    ts_entries: list[dict[str, Any]] = []
    virt_entries: list[dict[str, Any]] = []

    for ip, iface in seen_ips.items():
        url = f"http://{ip}:{port}"
        if ip in tailscale_ips or is_tailscale_ip(ip) or "tailscale" in iface.lower():
            ts_entries.append({
                "interface": iface,
                "ip": ip,
                "url": url,
                "label": "Tailscale",
                "kind": "tailscale",
                "virtual": False,
                "recommended": True,
            })
        elif is_likely_virtual_interface(iface, ip):
            virt_entries.append({
                "interface": iface,
                "ip": ip,
                "url": url,
                "label": "Virtual",
                "kind": "virtual",
                "virtual": True,
                "recommended": False,
            })
        else:
            lan_entries.append({
                "interface": iface,
                "ip": ip,
                "url": url,
                "label": "LAN",
                "kind": "lan",
                "virtual": False,
                "recommended": True,
            })

    ordered = lan_entries + ts_entries + virt_entries
    if not ordered:
        ordered = [{
            "interface": "Loopback",
            "ip": "127.0.0.1",
            "url": f"http://127.0.0.1:{port}",
            "label": "Local",
            "kind": "local",
            "virtual": False,
            "recommended": False,
        }]
    return ordered


def discover_local_addresses(port: int) -> list[str]:
    entries = discover_local_address_entries(port)
    recommended = [e for e in entries if e.get("recommended")]
    chosen = recommended or entries
    return [f"{e['label']} ({e['interface']}): {e['url']}" for e in chosen]
