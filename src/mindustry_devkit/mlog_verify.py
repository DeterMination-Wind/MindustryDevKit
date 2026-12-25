"""Parallel MlogCli verify adapter (MlogCli itself is an external dependency).

The adapter reads processor tags from a project manifest, invokes ``java -jar MlogCli.jar
verify ...`` for each tag in a thread pool, stores per-program JSON, and writes a merged report.
It does not bundle or reimplement MlogCli.
"""
from __future__ import annotations

import argparse
import concurrent.futures
import json
import os
import re
import subprocess
from pathlib import Path
from typing import Any, Sequence


def _lookup(obj: Any, dotted: str) -> Any:
    cur = obj
    for part in dotted.split("."):
        if not isinstance(cur, dict) or part not in cur:
            raise ValueError(f"manifest key not found: {dotted}")
        cur = cur[part]
    return cur


def mlog_cli_jar(mlog_cli: str | Path) -> Path:
    """Derive lib/MlogCli.jar from a bin/mlog.cmd wrapper path when given the wrapper."""
    p = Path(mlog_cli)
    if p.suffix.lower() == ".jar":
        if not p.is_file():
            raise FileNotFoundError(f"MlogCli jar not found: {p}")
        return p
    candidate = p.parent.parent / "lib" / "MlogCli.jar"
    if candidate.is_file():
        return candidate
    raise FileNotFoundError(f"cannot locate MlogCli.jar from {p}; pass a jar path as --mlog-cli")


_TAG_RE = re.compile(r"^[A-Za-z0-9._-]+$")
_WINDOWS_RESERVED = {
    "CON", "PRN", "AUX", "NUL",
    *{f"COM{i}" for i in range(1, 10)},
    *{f"LPT{i}" for i in range(1, 10)},
}


def _valid_tag(tag: Any) -> bool:
    if not isinstance(tag, str) or not _TAG_RE.fullmatch(tag):
        return False
    if tag in {".", ".."} or tag.endswith((".", " ")):
        return False
    if tag.split(".", 1)[0].upper() in _WINDOWS_RESERVED:
        return False
    return True


def verify_manifest_mlog(manifest: str | Path, mlog_dir: str | Path, game_jar: str | Path,
                         mlog_cli: str | Path, verify_dir: str | Path, report: str | Path,
                         processors_key: str = "vault.processors", tag_key: str = "tag",
                         workers: int = 8, java: str = "java", max_workers: int | None = None,
                         target: str = "world", allow_empty: bool = False) -> dict[str, Any]:
    manifest_data = json.loads(Path(manifest).read_text(encoding="utf-8"))
    procs = _lookup(manifest_data, processors_key)
    if not isinstance(procs, list):
        raise ValueError(f"{processors_key} is not a list")
    tags: list[str] = []
    seen_tags: set[str] = set()
    for idx, entry in enumerate(procs):
        if isinstance(entry, dict):
            if tag_key not in entry:
                raise ValueError(f"processor[{idx}] missing {tag_key!r}")
            tag = entry[tag_key]
        else:
            tag = entry
        if not _valid_tag(tag):
            raise ValueError(f"processor[{idx}] has invalid tag: {tag!r}")
        if tag in seen_tags:
            raise ValueError(f"duplicate processor tag: {tag}")
        seen_tags.add(tag)
        tags.append(tag)
    if not tags and not allow_empty:
        raise ValueError(f"manifest contains no processors under {processors_key}; pass --allow-empty to permit")
    if not Path(game_jar).is_file():
        raise FileNotFoundError(f"Mindustry.jar not found: {game_jar}")
    mlog_p = Path(mlog_dir)
    verify_p = Path(verify_dir)
    verify_p.mkdir(parents=True, exist_ok=True)
    jar = mlog_cli_jar(mlog_cli)
    worker_count = max(1, max_workers or workers)

    mlog_base = mlog_p.resolve()
    verify_base = verify_p.resolve()

    def run_one(tag: str) -> dict[str, Any]:
        mlog = (mlog_base / f"{tag}.mlog").resolve()
        try:
            mlog.relative_to(mlog_base)
        except ValueError:
            return {"tag": tag, "ok": False, "error": f"invalid tag path: {tag}"}
        if not mlog.is_file():
            return {"tag": tag, "ok": False, "error": f"missing {mlog}"}
        cmd = [java, "-Dfile.encoding=UTF-8", "-Dsun.stdout.encoding=UTF-8", "-Dsun.stderr.encoding=UTF-8",
               "-jar", str(jar), "verify", str(mlog), "-t", target, "--game-jar", str(game_jar), "--json"]
        try:
            r = subprocess.run(cmd, capture_output=True, text=True, encoding="utf-8", errors="replace", timeout=120)
        except subprocess.TimeoutExpired:
            return {"tag": tag, "ok": False, "error": "timeout"}
        except OSError as e:
            return {"tag": tag, "ok": False, "error": f"spawn failed: {e}"}
        raw = (r.stdout or "") + (r.stderr or "")
        j = None
        if "{" in raw:
            try:
                j = json.loads(raw[raw.index("{"):])
            except Exception:
                j = None
        if r.returncode != 0 or not isinstance(j, dict):
            return {"tag": tag, "ok": False, "error": "mlogcli verify failed", "raw": raw[-2000:]}
        raw_path = (verify_base / f"{tag}.verify.json").resolve()
        try:
            raw_path.relative_to(verify_base)
        except ValueError:
            return {"tag": tag, "ok": False, "error": f"invalid verify path: {tag}"}
        raw_path.write_text(raw.strip() + "\n", encoding="utf-8")
        v = (j.get("verification") or {}).get("main") or {}
        used = int(v.get("used", 0)); limit = int(v.get("limit", 1000)); invalid = int(v.get("invalid", 1))
        diags = j.get("diagnostics") or []
        ok = bool(j.get("ok")) and used <= limit and invalid == 0 and len(diags) == 0
        return {"tag": tag, "file": str(mlog).replace("\\", "/"), "ok": ok, "used": used, "limit": limit,
                "parsed": int(v.get("parsed", 0)), "invalid": invalid, "assembled": int(v.get("assembled", 0)),
                "bytes": int((v.get("storage") or {}).get("bytes", 0)),
                "storageLimit": int((v.get("storage") or {}).get("limit", 0)),
                "diagnostics": diags, "rawJson": str(raw_path).replace("\\", "/")}

    results: list[dict[str, Any]] = []
    with concurrent.futures.ThreadPoolExecutor(max_workers=worker_count) as ex:
        for res in ex.map(run_one, tags):
            results.append(res)
    merged = {
        "schema": "mindustry-devkit.mlog-verify/1",
        "gameJar": str(game_jar),
        "mlogCli": str(mlog_cli),
        "mlogDir": str(mlog_dir).replace("\\", "/"),
        "target": target,
        "processors": results,
        "summary": {
            "count": len(results),
            "allOk": (bool(results) or allow_empty) and all(r.get("ok") for r in results),
            "maxUsed": max((int(r.get("used", 0)) for r in results), default=0),
            "totalStaticInstructions": sum(int(r.get("used", 0)) for r in results),
            "failed": sum(1 for r in results if not r.get("ok")),
        },
    }
    out = Path(report)
    out.parent.mkdir(parents=True, exist_ok=True)
    out.write_text(json.dumps(merged, ensure_ascii=False, indent=2) + "\n", encoding="utf-8")
    return merged


def main(argv: Sequence[str] | None = None) -> int:
    ap = argparse.ArgumentParser(description="Parallel MlogCli verify for manifest processors")
    ap.add_argument("--manifest", required=True)
    ap.add_argument("--mlog-dir", required=True)
    ap.add_argument("--game-jar", required=True)
    ap.add_argument("--mlog-cli", required=True, help="path to mlog.cmd or MlogCli.jar")
    ap.add_argument("--verify-dir", required=True)
    ap.add_argument("--report", required=True)
    ap.add_argument("--processors-key", default="vault.processors")
    ap.add_argument("--tag-key", default="tag")
    ap.add_argument("--workers", type=int, default=8)
    ap.add_argument("--java", default="java")
    ap.add_argument("--target", choices=["processor", "world"], default="world")
    ap.add_argument("--allow-empty", action="store_true")
    a = ap.parse_args(argv)
    rep = verify_manifest_mlog(a.manifest, a.mlog_dir, a.game_jar, a.mlog_cli, a.verify_dir, a.report,
                               processors_key=a.processors_key, tag_key=a.tag_key, workers=a.workers,
                               java=a.java, target=a.target, allow_empty=a.allow_empty)
    print(json.dumps(rep["summary"], ensure_ascii=False))
    return 0 if rep["summary"]["allOk"] else 1


if __name__ == "__main__":
    raise SystemExit(main())
