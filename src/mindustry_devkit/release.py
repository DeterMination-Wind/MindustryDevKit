"""Release packaging helpers: pin artifacts, stage screenshots, verify manifest references.

Extracted from Dagger Arena's package_alt.py / evidence checks, but project-agnostic: callers
supply the artifact paths and manifest update logic via a callback if needed.
"""
from __future__ import annotations

import hashlib
import json
import os
import shutil
from pathlib import Path
from typing import Any, Callable, Iterable, Sequence

from .evidence import sha256_file, meta, rmeta, resolve_within, verify_checksums_file


def pin_artifact(candidate: str | Path, release_path: str | Path,
                 checksum_path: str | Path | None = None) -> dict[str, Any]:
    """Copy candidate -> release path, optionally write ``<sha>  <filename>`` checksum file."""
    src, dst = Path(candidate), Path(release_path)
    dst.parent.mkdir(parents=True, exist_ok=True)
    shutil.copy2(src, dst)
    digest = sha256_file(dst)
    if checksum_path is not None:
        cp = Path(checksum_path)
        cp.parent.mkdir(parents=True, exist_ok=True)
        rel = Path(os.path.relpath(dst.resolve(), cp.parent.resolve())).as_posix()
        cp.write_text(f"{digest}  {rel}\n", encoding="utf-8")
    return {"path": dst.as_posix(), "bytes": dst.stat().st_size, "sha256": digest}


def stage_screenshots(items: Iterable[dict[str, Any] | tuple[str, str | Path, str, str]],
                      out_dir: str | Path, *, root: str | Path,
                      index_path: str | Path | None = None,
                      title: str = "Release Screenshots - Curated Index",
                      intro: str | None = None,
                      key_prefix: str = "screenshots",
                      remove_existing_png: bool = False) -> list[dict[str, Any]]:
    """Copy curated screenshots and write a Markdown index with size/sha256/description.

    items entries can be dicts with keys ``name``, ``src``, ``kind``, ``description`` or tuples
    ``(name, src, kind, description)``. Paths in the returned metadata are relative to *root* when
    possible. Existing PNG files are only removed when ``remove_existing_png=True``; the function
    refuses to clean a directory that contains one of the source screenshots.
    """
    out = Path(out_dir)
    out.mkdir(parents=True, exist_ok=True)
    out_resolved = out.resolve()
    root_p = Path(root)
    normalized: list[tuple[str, Path, str, str]] = []
    for item in items:
        if isinstance(item, dict):
            name, src, kind, desc = item["name"], item["src"], item.get("kind", "raw_capture"), item.get("description", "")
        else:
            name, src, kind, desc = item
        name = str(name)
        if not name or name in (".", "..") or Path(name).name != name:
            raise ValueError(f"screenshot name must be a plain filename, got: {name!r}")
        src_p = Path(src)
        if not src_p.is_file():
            raise FileNotFoundError(src_p)
        normalized.append((name, src_p, str(kind), str(desc)))
    if remove_existing_png:
        if any(src_p.resolve().parent == out_resolved for _, src_p, _, _ in normalized):
            raise ValueError("remove_existing_png refuses to clean a directory containing a source screenshot")
        for old in out.glob("*.png"):
            old.unlink()
    files: list[dict[str, Any]] = []
    for name, src_p, kind, desc in normalized:
        dst = out / name
        shutil.copy2(src_p, dst)
        try:
            src_rel = src_p.resolve().relative_to(root_p.resolve()).as_posix()
        except ValueError:
            src_rel = src_p.as_posix()
        try:
            rel_out = dst.resolve().relative_to(root_p.resolve()).as_posix()
        except ValueError:
            rel_out = dst.as_posix()
        files.append({
            "path": rel_out,
            "release_path": rel_out,
            "source_path": src_rel,
            **meta(dst),
            "byte_identical_to_source": dst.read_bytes() == src_p.read_bytes(),
            "kind": kind,
            "description": desc,
        })
    md = [f"# {title}", ""]
    if intro:
        md += [intro, ""]
    md += ["| # | File | Bytes | SHA-256 | Kind / description |", "|---:|---|---:|---|---|"]
    for i, f in enumerate(files, 1):
        md.append(f"| {i:02d} | `{Path(f['release_path']).name}` | {f['bytes']} | `{f['sha256']}` | {f['kind']} - {f['description']} |")
    idx = Path(index_path) if index_path else (out / "README.md")
    idx.parent.mkdir(parents=True, exist_ok=True)
    idx.write_text("\n".join(md) + "\n", encoding="utf-8")
    return files


def _walk_refs(obj: Any, trail: str = "$"):
    if isinstance(obj, dict):
        # Yield when a path key exists even if its value is malformed, so validation does not
        # silently skip broken entries. Accept legacy ``release_path`` aliases produced by older
        # stage_screenshots versions.
        if ("path" in obj or "release_path" in obj) and ("sha256" in obj or "bytes" in obj):
            yield trail, obj
        for k, v in obj.items():
            yield from _walk_refs(v, f"{trail}.{k}")
    elif isinstance(obj, list):
        for i, v in enumerate(obj):
            yield from _walk_refs(v, f"{trail}[{i}]")


def verify_manifest_references(root: str | Path, manifest: dict[str, Any] | str | Path,
                               *, allow_empty: bool = False) -> dict[str, Any]:
    """Validate every {path, bytes, sha256} reference inside a release manifest."""
    root_res = Path(root).resolve()
    data = json.loads(Path(manifest).read_text(encoding="utf-8")) if not isinstance(manifest, dict) else manifest
    checked = 0
    issues: list[dict[str, Any]] = []
    for trail, ref in _walk_refs(data):
        checked += 1
        rp = ref.get("path") if "path" in ref else ref.get("release_path")
        if not isinstance(rp, str) or not rp:
            issues.append({"ref": trail, "error": "invalid_path", "path": rp})
            continue
        fp = resolve_within(root_res, rp)
        if fp is None:
            issues.append({"ref": trail, "path": rp, "error": "outside_root"})
            continue
        if not fp.exists():
            issues.append({"ref": trail, "path": rp, "error": "missing"})
            continue
        if not fp.is_file():
            issues.append({"ref": trail, "path": rp, "error": "not_file"})
            continue
        if "bytes" in ref:
            try:
                expected_bytes = int(ref["bytes"])
            except (TypeError, ValueError):
                issues.append({"ref": trail, "path": rp, "error": "invalid_bytes", "expected": ref["bytes"]})
            else:
                if expected_bytes != fp.stat().st_size:
                    issues.append({"ref": trail, "path": rp, "error": "bytes", "expected": ref["bytes"],
                                   "actual": fp.stat().st_size})
        if "sha256" in ref:
            try:
                actual = sha256_file(fp)
            except OSError as e:
                issues.append({"ref": trail, "path": rp, "error": "read_error", "detail": str(e)})
            else:
                if str(ref["sha256"]).lower() != actual:
                    issues.append({"ref": trail, "path": rp, "error": "sha256", "expected": ref["sha256"],
                                   "actual": actual})
    if checked == 0 and not allow_empty:
        issues.append({"ref": "$", "error": "empty", "detail": "no {path, bytes, sha256} references found"})
    return {"checked": checked, "issues": issues, "ok": not issues}


def verify_release(root: str | Path, manifest_path: str | Path,
                   checksum_path: str | Path | None = None, *, allow_empty: bool = False) -> dict[str, Any]:
    """Run manifest reference validation + optional evidence checksum verification."""
    root_p = Path(root)
    m = json.loads(Path(manifest_path).read_text(encoding="utf-8"))
    refs = verify_manifest_references(root_p, m, allow_empty=allow_empty)
    out: dict[str, Any] = {"manifest": refs, "ok": bool(refs["ok"])}
    if checksum_path is not None:
        cp = Path(checksum_path)
        out["checksums"] = verify_checksums_file(cp, cp.resolve().parent, allow_empty=allow_empty)
        out["ok"] = out["ok"] and bool(out["checksums"]["ok"])
    return out


def write_manifest(path: str | Path, manifest: dict[str, Any]) -> Path:
    p = Path(path)
    p.parent.mkdir(parents=True, exist_ok=True)
    p.write_text(json.dumps(manifest, ensure_ascii=False, indent=2) + "\n", encoding="utf-8")
    return p


def update_manifest(path: str | Path, updater: Callable[[dict[str, Any]], dict[str, Any] | None | None]) -> dict[str, Any]:
    """Read manifest, call updater(manifest) in-place (or return a new dict), write back."""
    p = Path(path)
    data = json.loads(p.read_text(encoding="utf-8")) if p.exists() else {}
    new = updater(data)
    if isinstance(new, dict):
        data = new
    write_manifest(p, data)
    return data
