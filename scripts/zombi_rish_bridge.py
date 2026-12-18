#!/usr/bin/env python3
from __future__ import annotations
import json, os, signal, subprocess, sys, threading, time, uuid
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
from pathlib import Path
from typing import Any

HOST = "127.0.0.1"
PORT = 8765
RISH_PATH = Path.home() / "rish"
_LOCK = threading.Lock()
_GROUPS: dict[str, subprocess.Popen[bytes]] = {}

def _reap(proc: subprocess.Popen[bytes], grace: float = 1.5) -> None:
    if proc.poll() is not None:
        return
    try:
        os.killpg(os.getpgid(proc.pid), signal.SIGTERM)
    except Exception:
        try: proc.terminate()
        except Exception: return
    deadline = time.monotonic() + grace
    while time.monotonic() < deadline:
        if proc.poll() is not None: return
        time.sleep(0.05)
    try:
        os.killpg(os.getpgid(proc.pid), signal.SIGKILL)
    except Exception:
        try: proc.kill()
        except Exception: pass
    try: proc.wait(timeout=2.0)
    except Exception: pass

def _build_cmd(cmd: str, use_rish: bool) -> tuple[list[str], dict[str, str]]:
    env = os.environ.copy()
    env.setdefault("RISH_APPLICATION_ID", "com.termux")
    if use_rish and RISH_PATH.exists():
        return [str(RISH_PATH), "-c", cmd], env
    return ["/data/data/com.termux/files/usr/bin/sh", "-c", cmd], env

def _run_sync(cmd: str, use_rish: bool, timeout_sec: float) -> dict[str, Any]:
    job_id = uuid.uuid4().hex[:12]
    argv, env = _build_cmd(cmd, use_rish)
    t0 = time.monotonic()
    timed_out = False
    proc = subprocess.Popen(argv, stdin=subprocess.DEVNULL, stdout=subprocess.PIPE, stderr=subprocess.PIPE, env=env, start_new_session=True)
    with _LOCK: _GROUPS[job_id] = proc
    try:
        out, err = proc.communicate(timeout=max(0.5, timeout_sec))
    except subprocess.TimeoutExpired:
        timed_out = True
        _reap(proc)
        out, err = proc.communicate()
    finally:
        _reap(proc)
        with _LOCK: _GROUPS.pop(job_id, None)
    return {"job_id": job_id, "exit_code": proc.returncode, "timed_out": timed_out, "duration_ms": int((time.monotonic()-t0)*1000), "stdout": out.decode("utf-8","replace"), "stderr": err.decode("utf-8","replace")}

class Handler(BaseHTTPRequestHandler):
    protocol_version = "HTTP/1.1"
    def log_message(self, *args: Any) -> None: return
    def _json(self, code: int, obj: dict[str, Any]) -> None:
        raw = json.dumps(obj).encode("utf-8")
        self.send_response(code)
        self.send_header("Content-Type", "application/json")
        self.send_header("Content-Length", str(len(raw)))
        self.send_header("Access-Control-Allow-Origin", "*")
        self.send_header("Connection", "close")
        self.end_headers()
        self.wfile.write(raw)
    def do_OPTIONS(self) -> None:
        self.send_response(204)
        self.send_header("Access-Control-Allow-Origin", "*")
        self.send_header("Access-Control-Allow-Methods", "GET, POST, OPTIONS")
        self.send_header("Access-Control-Allow-Headers", "Content-Type")
        self.send_header("Content-Length", "0")
        self.end_headers()
    def do_GET(self) -> None:
        if self.path == "/health":
            self._json(200, {"ok": True, "rish_present": RISH_PATH.exists(), "rish_path": str(RISH_PATH), "active_jobs": len(_GROUPS)})
            return
        if self.path == "/sysdiag":
            self._json(200, {"ok": True, "rish": _run_sync("id && getprop ro.build.version.release", True, 10.0), "termux": _run_sync("id && uname -m", False, 10.0)})
            return
        self._json(404, {"ok": False})
    def do_POST(self) -> None:
        n = int(self.headers.get("Content-Length", "0") or "0")
        data = json.loads((self.rfile.read(n) if n else b"{}").decode("utf-8") or "{}")
        cmd = str(data.get("command", "")).strip()
        timeout_sec = float(data.get("timeout_sec", 30.0))
        if self.path == "/exec":
            self._json(200, _run_sync(cmd, True, timeout_sec)); return
        if self.path == "/termux":
            self._json(200, _run_sync(cmd, False, timeout_sec)); return
        if self.path in ("/exec/stream", "/termux/stream"):
            use_rish = self.path.startswith("/exec/")
            job_id = uuid.uuid4().hex[:12]
            argv, env = _build_cmd(cmd, use_rish)
            self.send_response(200)
            self.send_header("Content-Type", "text/event-stream")
            self.send_header("Cache-Control", "no-cache")
            self.send_header("Access-Control-Allow-Origin", "*")
            self.send_header("Connection", "close")
            self.end_headers()
            proc = subprocess.Popen(argv, stdin=subprocess.DEVNULL, stdout=subprocess.PIPE, stderr=subprocess.STDOUT, env=env, start_new_session=True)
            with _LOCK: _GROUPS[job_id] = proc
            t0 = time.monotonic()
            try:
                assert proc.stdout is not None
                while True:
                    if time.monotonic() - t0 > timeout_sec:
                        _reap(proc); break
                    line = proc.stdout.readline()
                    if not line: break
                    try:
                        self.wfile.write(f"data: {json.dumps({'line': line.decode('utf-8','replace')})}\n\n".encode("utf-8"))
                        self.wfile.flush()
                    except BrokenPipeError:
                        _reap(proc); break
                rc = proc.wait(timeout=2.0)
                self.wfile.write(f"data: {json.dumps({'done': True, 'exit_code': rc})}\n\n".encode("utf-8"))
                self.wfile.flush()
            finally:
                _reap(proc)
                with _LOCK: _GROUPS.pop(job_id, None)
            return
        self._json(404, {"ok": False})

def main() -> None:
    srv = ThreadingHTTPServer((HOST, PORT), Handler)
    srv.daemon_threads = True
    signal.signal(signal.SIGTERM, lambda *_: sys.exit(0))
    signal.signal(signal.SIGINT, lambda *_: sys.exit(0))
    srv.serve_forever(poll_interval=0.25)

if __name__ == "__main__":
    main()
