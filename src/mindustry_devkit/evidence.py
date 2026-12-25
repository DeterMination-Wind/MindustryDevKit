"""Evidence workspace primitives extracted from the Dagger Arena harness.

Typical layout inside a project:

    evidence/
      logs/       one log per subprocess / command
      raw/        untouched runtime captures (PNG/JSON)
      audit/      derived audits and reports
      montage/    labeled contact sheets
      commands.txt
      results.json
      checksums.sha256

The class is intentionally generic: callers decide which commands to run and what to put in
results.json; the workspace handles directories, logging, command recording, hashing and
checksum verification.
"""
from __future__ import annotations

import hashlib
import json
import os
import shutil
import socket
import subprocess
import time
from dataclasses import dataclass, field
from pathlib import Path
from typing import Any, Mapping, Sequence


def sha256_file(path: str | Path) -> str:
    h = hashlib.sha256()
    with open(path, "rb") as f:
        for chunk in iter(lambda: f.read(1 << 20), b""):
            h.update(chunk)
    return h.hexdigest()


def resolve_within(base: str | Path, rel: str | Path) -> Path | None:
    """Resolve *rel* under *base*; reject absolute paths and ``..``/symlink escapes."""
    base_p = Path(base).resolve()
    p = Path(rel)
    if p.is_absolute():
        return None
    try:
        cand = (base_p / p).resolve()
        cand.relative_to(base_p)
    except (ValueError, OSError):
        return None
    return cand


def verify_checksums_file(path: str | Path, base: str | Path | None = None, *,
                          allow_empty: bool = False) -> dict[str, Any]:
    """Verify a ``<sha256>  <relative-path>`` checksum file safely within *base*."""
    ck = Path(path)
    base_p = Path(base).resolve() if base is not None else ck.resolve().parent
    if not ck.is_file():
        return {"entries": 0, "verified": 0, "bad": ["<missing checksums file>"],
                "issues": [{"error": "missing_checksums_file", "path": str(ck)}], "ok": False}
    lines = [l for l in ck.read_text(encoding="utf-8").splitlines() if l.strip()]
    bad: list[str] = []
    issues: list[dict[str, Any]] = []
    verified = 0
    for idx, line in enumerate(lines, 1):
        if "  " not in line:
            issues.append({"line": idx, "error": "malformed"})
            bad.append(f"<malformed line {idx}>")
            continue
        digest, rel = line.split("  ", 1)
        digest = digest.strip().lower()
        rel = rel.strip()
        if len(digest) != 64 or any(ch not in "0123456789abcdef" for ch in digest):
            issues.append({"line": idx, "path": rel, "error": "malformed_digest"})
            bad.append(rel or f"<line {idx}>")
            continue
        if not rel:
            issues.append({"line": idx, "error": "empty_path"})
            bad.append(f"<line {idx}>")
            continue
        fp = resolve_within(base_p, rel)
        if fp is None:
            issues.append({"line": idx, "path": rel, "error": "outside_root"})
            bad.append(rel)
            continue
        if not fp.is_file():
            issues.append({"line": idx, "path": rel, "error": "missing"})
            bad.append(rel)
            continue
        try:
            actual = sha256_file(fp)
        except OSError as e:
            issues.append({"line": idx, "path": rel, "error": "read_error", "detail": str(e)})
            bad.append(rel)
            continue
        if actual != digest:
            issues.append({"line": idx, "path": rel, "error": "sha256"})
            bad.append(rel)
            continue
        verified += 1
    if not lines and not allow_empty:
        issues.append({"error": "empty"})
        bad.append("<empty checksums file>")
    return {"entries": len(lines), "verified": verified, "bad": bad, "issues": issues,
            "ok": not issues and not bad and (bool(lines) or allow_empty)}


def meta(path: str | Path) -> dict[str, Any]:
    p = Path(path)
    return {"bytes": p.stat().st_size, "sha256": sha256_file(p)}


def rmeta(root: str | Path, path: str | Path, **extra: Any) -> dict[str, Any]:
    root_p, p = Path(root), Path(path)
    try:
        rel = p.relative_to(root_p).as_posix()
    except ValueError:
        rel = p.as_posix()
    d = {"path": rel, **meta(p)}
    d.update(extra)
    return d


def free_port(host: str = "127.0.0.1") -> int:
    """Reserve an ephemeral TCP port (note: UDP may still race; tests can retry/reuse)."""
    with socket.socket(socket.AF_INET, socket.SOCK_STREAM) as s:
        s.bind((host, 0))
        return int(s.getsockname()[1])


def find_java(java_home: str | None = None, executable: str = "java") -> str:
    if java_home:
        candidate = Path(java_home) / "bin" / (executable + (".exe" if os.name == "nt" else ""))
        if candidate.exists():
            return str(candidate)
    env_home = os.environ.get("JAVA_HOME")
    if env_home:
        candidate = Path(env_home) / "bin" / (executable + (".exe" if os.name == "nt" else ""))
        if candidate.exists():
            return str(candidate)
    return executable


def java_cmd(main_class: str, classpath: str | Sequence[str], args: Sequence[str] = (), *,
             xmx: str | None = "512m", jvm_flags: Sequence[str] | None = None,
             java: str = "java") -> list[str]:
    """Build a JVM command line with a small set of safe defaults."""
    cp = os.pathsep.join(classpath) if not isinstance(classpath, str) else classpath
    cmd = [java, "--enable-native-access=ALL-UNNAMED", "-Dnodiscord=true",
           "-Djava.net.useSystemProxies=false", "-Dfile.encoding=UTF-8",
           "-Dstdout.encoding=UTF-8", "-Dstderr.encoding=UTF-8"]
    if xmx:
        cmd.append(f"-Xmx{xmx}")
    if jvm_flags:
        cmd.extend(jvm_flags)
    cmd += ["-cp", cp, main_class, *[str(a) for a in args]]
    return cmd


def run_cmd(cmd: Sequence[str], log_path: str | Path | None = None, timeout: int = 120,
            cwd: str | Path | None = None, env: Mapping[str, str] | None = None) -> tuple[int, str]:
    """Run a command, optionally tee-ing combined stdout/stderr to a log file."""
    log_p = Path(log_path) if log_path else None
    if log_p is not None:
        log_p.parent.mkdir(parents=True, exist_ok=True)
    chunks: list[str] = []
    try:
        proc = subprocess.run([str(c) for c in cmd], cwd=str(cwd) if cwd else None,
                              env=dict(env) if env else None, stdout=subprocess.PIPE,
                              stderr=subprocess.STDOUT, text=True, encoding="utf-8",
                              errors="replace", timeout=timeout)
        out = proc.stdout or ""
        rc = proc.returncode
    except subprocess.TimeoutExpired as e:
        out = (e.stdout or "") if isinstance(e.stdout, str) else ""
        out += f"\n[TIMEOUT after {timeout}s]\n"
        rc = -9
    chunks.append(out)
    text = "".join(chunks)
    if log_p is not None:
        log_p.write_text(text, encoding="utf-8")
    return rc, text


@dataclass
class EvidenceWorkspace:
    """Directory layout + logging + checksum bookkeeping for a real-runtime harness."""

    root: Path
    evidence_dir: Path | None = None
    create_dirs: bool = True
    commands: list[str] = field(default_factory=list)

    def __post_init__(self) -> None:
        self.root = Path(self.root).resolve()
        self.evidence_dir = Path(self.evidence_dir) if self.evidence_dir else self.root / "evidence"
        if not self.evidence_dir.is_absolute():
            self.evidence_dir = self.root / self.evidence_dir
        if self.create_dirs:
            for name in ("logs", "raw", "audit", "montage"):
                (self.evidence_dir / name).mkdir(parents=True, exist_ok=True)

    @property
    def logs(self) -> Path:
        return self.evidence_dir / "logs"

    @property
    def raw(self) -> Path:
        return self.evidence_dir / "raw"

    @property
    def audit(self) -> Path:
        return self.evidence_dir / "audit"

    @property
    def montage(self) -> Path:
        return self.evidence_dir / "montage"

    def relative(self, path: str | Path) -> str:
        p = Path(path).resolve()
        try:
            return p.relative_to(self.evidence_dir or self.root).as_posix()
        except ValueError:
            return p.as_posix()

    def record(self, cmd: Sequence[str] | str) -> None:
        if isinstance(cmd, str):
            self.commands.append(cmd)
        else:
            self.commands.append(" ".join(_quote_arg(str(c)) for c in cmd))

    def run(self, cmd: Sequence[str], log_name: str | None = None, timeout: int = 120,
            cwd: str | Path | None = None, env: Mapping[str, str] | None = None) -> tuple[int, str]:
        self.record(cmd)
        log_p = self.logs / log_name if log_name else None
        return run_cmd(cmd, log_p, timeout=timeout, cwd=cwd or self.root, env=env)

    def write_json(self, path: str | Path, data: Any, indent: int = 2) -> Path:
        p = Path(path)
        if not p.is_absolute():
            p = self.evidence_dir / p
        p.parent.mkdir(parents=True, exist_ok=True)
        p.write_text(json.dumps(data, indent=indent, ensure_ascii=False) + "\n", encoding="utf-8")
        return p

    def write_commands(self, path: str | Path | None = None) -> Path:
        p = Path(path) if path else (self.evidence_dir / "commands.txt")
        if not p.is_absolute():
            p = self.evidence_dir / p
        p.parent.mkdir(parents=True, exist_ok=True)
        lines = [
            "# MindustryDevKit harness commands (generated)",
            f"# Working directory: {self.root}",
            "",
            "## Recorded invocations (in order)",
            *self.commands,
        ]
        p.write_text("\n".join(lines) + "\n", encoding="utf-8")
        return p

    def write_results(self, results: dict[str, Any], path: str | Path | None = None) -> Path:
        p = self.write_json(path or "results.json", results)
        self.write_commands()
        return p

    def write_checksums(self, path: str | Path | None = None, root: str | Path | None = None) -> list[str]:
        """Write sha256 lines for every file under *root* except the checksum file itself."""
        base = Path(root) if root else (self.evidence_dir or self.root)
        base = base if base.is_absolute() else (self.evidence_dir or self.root) / base
        ck = Path(path) if path else (self.evidence_dir / "checksums.sha256")
        if not ck.is_absolute():
            ck = self.evidence_dir / ck
        ck_resolved = ck.resolve()
        lines: list[str] = []
        for f in sorted(base.rglob("*")):
            if not f.is_file() or f.resolve() == ck_resolved:
                continue
            rel = f.relative_to(base).as_posix()
            lines.append(f"{sha256_file(f)}  {rel}")
        ck.parent.mkdir(parents=True, exist_ok=True)
        ck.write_text("\n".join(lines) + ("\n" if lines else ""), encoding="utf-8")
        return lines

    def verify_checksums(self, path: str | Path | None = None, root: str | Path | None = None,
                         *, allow_empty: bool = False) -> dict[str, Any]:
        base = Path(root) if root else (self.evidence_dir or self.root)
        base = base if base.is_absolute() else (self.evidence_dir or self.root) / base
        ck = Path(path) if path else (self.evidence_dir / "checksums.sha256")
        if not ck.is_absolute():
            ck = self.evidence_dir / ck
        return verify_checksums_file(ck, base, allow_empty=allow_empty)

    def clean_dir(self, path: str | Path, keep: Sequence[str] = ()) -> None:
        p = Path(path)
        if not p.is_absolute():
            p = self.evidence_dir / p
        p.mkdir(parents=True, exist_ok=True)
        for child in list(p.iterdir()):
            if child.name in keep:
                continue
            if child.is_dir():
                shutil.rmtree(child)
            else:
                child.unlink()

    def clean_outputs(self) -> None:
        """Remove generated logs/raw/audit/montage files (keeps directory structure)."""
        for d in (self.logs, self.raw, self.audit, self.montage):
            self.clean_dir(d)


def _quote_arg(s: str) -> str:
    if not s or any(ch.isspace() for ch in s) or any(ch in s for ch in "\"'\\"):
        return '"' + s.replace('"', '\\"') + '"'
    return s


def elapsed(t0: float) -> float:
    return round(time.time() - t0, 1)
