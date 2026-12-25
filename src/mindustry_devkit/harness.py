"""Java / multi-process harness helpers extracted from the Dagger Arena test runner.

Provides:
  * JDK discovery + javac compilation
  * scenario TSV writing for deterministic multi-client stage runs
  * process launch/logging/stop and log-pattern waiting
  * a generic MultiClientRunner that starts a host, waits for a ready pattern, starts clients,
    waits for completion, returns exits/logs

Project-specific commands (which Java main classes, args, map paths) are supplied by the caller.
"""
from __future__ import annotations

import os
import re
import subprocess
import time
from dataclasses import dataclass
from pathlib import Path
from typing import Any, Iterable, Mapping, Sequence

from .evidence import find_java, run_cmd


def compile_java(sources: Iterable[str | Path], classes_dir: str | Path, game_jar: str | Path,
                 java_home: str | None = None, release: int = 17,
                 extra_classpath: Sequence[str | Path] = ()) -> tuple[int, str]:
    srcs = [str(Path(s)) for s in sources]
    if not srcs:
        return 0, "no sources"
    out = Path(classes_dir)
    out.mkdir(parents=True, exist_ok=True)
    javac = find_java(java_home, "javac")
    cp = os.pathsep.join([str(game_jar), *[str(c) for c in extra_classpath]])
    cmd = [javac, "-encoding", "UTF-8", "--release", str(release), "-cp", cp, "-d", str(out), *srcs]
    return run_cmd(cmd, timeout=180)


def scenario_tsv(rows: Iterable[Mapping[str, Any]]) -> str:
    """Build scenario TSV lines: name team xA yA rotA [xB yB rotB]."""
    lines = ["# name team xA yA rotA xB yB rotB (centered tile coordinates)"]
    for idx, r in enumerate(rows):
        name = str(r["name"])
        if not name or any(ch.isspace() for ch in name):
            raise ValueError(f"scenario row {idx} name must be non-empty without whitespace: {name!r}")
        vals = [name, r["team"], r.get("xA", 0), r.get("yA", 0), r.get("rotA", 0),
                r.get("xB", r.get("xA", 0)), r.get("yB", r.get("yA", 0)), r.get("rotB", r.get("rotA", 0))]
        lines.append(" ".join(str(v) for v in vals))
    return "\n".join(lines) + "\n"


@dataclass
class ProcessHandle:
    name: str
    proc: subprocess.Popen
    log_path: Path
    log_file: Any
    cmd: list[str]

    def poll(self) -> int | None:
        return self.proc.poll()


def launch(name: str, cmd: Sequence[str], log_path: str | Path, cwd: str | Path | None = None,
           env: Mapping[str, str] | None = None) -> ProcessHandle:
    lp = Path(log_path)
    lp.parent.mkdir(parents=True, exist_ok=True)
    lf = open(lp, "w", encoding="utf-8", errors="replace")
    try:
        lf.write("$ " + " ".join(str(c) for c in cmd) + "\n")
        lf.flush()
        proc = subprocess.Popen([str(c) for c in cmd], cwd=str(cwd) if cwd else None,
                                env=dict(env) if env else None,
                                stdout=lf, stderr=subprocess.STDOUT, text=True)
    except Exception:
        lf.close()
        raise
    return ProcessHandle(name=name, proc=proc, log_path=lp, log_file=lf, cmd=[str(c) for c in cmd])


def stop_processes(handles: Sequence[ProcessHandle], timeout: float = 5.0) -> None:
    for h in handles:
        if h.proc.poll() is None:
            try:
                h.proc.terminate()
            except Exception:
                pass
    deadline = time.time() + timeout
    for h in handles:
        while h.proc.poll() is None and time.time() < deadline:
            time.sleep(0.05)
        if h.proc.poll() is None:
            try:
                h.proc.kill()
            except Exception:
                pass
            try:
                h.proc.wait(timeout=2)
            except Exception:
                pass
        try:
            h.log_file.close()
        except Exception:
            pass


def wait_for_log(log_path: str | Path, pattern: str, timeout: float = 30.0, poll: float = 0.2) -> bool:
    rx = re.compile(pattern)
    p = Path(log_path)
    deadline = time.time() + timeout
    while time.time() < deadline:
        if p.exists():
            try:
                if rx.search(p.read_text(encoding="utf-8", errors="replace")):
                    return True
            except Exception:
                pass
        time.sleep(poll)
    return False


@dataclass
class MultiClientResult:
    run_name: str
    exits: dict[str, int | None]
    logs: dict[str, str]
    duration_seconds: float
    ready_seen: bool
    killed: list[str]

    def as_dict(self) -> dict[str, Any]:
        return {"runName": self.run_name, "exits": self.exits, "logs": self.logs,
                "durationSeconds": round(self.duration_seconds, 2), "readySeen": self.ready_seen,
                "killed": self.killed}


def run_multiclient(run_name: str, host: dict[str, Any], clients: list[dict[str, Any]], *,
                    ready_pattern: str = r"HOST_LISTENING", ready_timeout: float = 40.0,
                    timeout: float = 120.0, stagger_ms: int = 500,
                    cwd: str | Path | None = None) -> MultiClientResult:
    """Launch one host process and remote clients, wait for completion and clean up.

    host: {"name"?: str, "cmd": [...], "log": path}
    clients: [{"name": str, "cmd": [...], "log": path}, ...]
    """
    t0 = time.time()
    handles: list[ProcessHandle] = []
    client_handles: list[ProcessHandle] = []
    host_h: ProcessHandle | None = None
    ready = False
    killed: list[str] = []
    try:
        host_h = launch(host.get("name", "host"), host["cmd"], host["log"], cwd=cwd)
        handles.append(host_h)
        ready = wait_for_log(host_h.log_path, ready_pattern, timeout=ready_timeout)
        if ready:
            for c in clients:
                if stagger_ms > 0:
                    time.sleep(stagger_ms / 1000.0)
                ch = launch(c["name"], c["cmd"], c["log"], cwd=cwd)
                client_handles.append(ch)
                handles.append(ch)
        # Wait for host to finish naturally; stop all when host exits or final timeout.
        deadline = time.time() + timeout
        while host_h.proc.poll() is None and time.time() < deadline:
            time.sleep(0.2)
        # give clients a short grace period to exit on their own
        grace = time.time() + 5.0
        while time.time() < grace and any(h.proc.poll() is None for h in client_handles):
            time.sleep(0.1)
        for h in reversed(handles):
            if h.proc.poll() is None:
                killed.append(h.name)
    finally:
        stop_processes(handles)
    exits: dict[str, int | None] = {"host": host_h.proc.poll() if host_h else None}
    logs: dict[str, str] = {"host": str(host_h.log_path) if host_h else str(host.get("log", ""))}
    for ch in client_handles:
        exits[ch.name] = ch.proc.poll()
        logs[ch.name] = str(ch.log_path)
    return MultiClientResult(run_name=run_name, exits=exits, logs=logs,
                             duration_seconds=time.time() - t0, ready_seen=ready, killed=killed)


def parse_kv_line(line: str) -> dict[str, str]:
    """Parse ``TAG key=value key2=value2 ...`` into a dict (quotes/spaces not unescaped)."""
    parts = line.strip().split()
    out: dict[str, str] = {}
    if parts:
        out["_tag"] = parts[0]
    for token in parts[1:]:
        if "=" in token:
            k, v = token.split("=", 1)
            out[k] = v
    return out
