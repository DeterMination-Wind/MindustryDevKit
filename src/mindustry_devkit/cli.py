"""Command line entry point for MindustryDevKit scaffolding tools."""
from __future__ import annotations

import argparse
import json
import os
import shutil
import sys
from pathlib import Path
from typing import Sequence

from . import __version__
from .config import ProjectConfig
from .evidence import EvidenceWorkspace, find_java
from .mlog_verify import verify_manifest_mlog
from .pixels import make_contact_sheet
from .release import verify_manifest_references, verify_release
from .worst_path import WorstPathOptions, analyze_floor_mask, load_floor_mask


def _template_root() -> Path:
    env = os.environ.get("MINDUSTRY_DEVKIT_HOME")
    candidates: list[Path] = []
    if env:
        candidates.extend([
            Path(env) / "src" / "mindustry_devkit" / "templates" / "project",
            Path(env) / "templates" / "project",
        ])
    here = Path(__file__).resolve()
    candidates.append(here.parent / "templates" / "project")
    for parent in here.parents:
        candidates.append(parent / "templates" / "project")
    for c in candidates:
        if c.is_dir():
            return c
    raise FileNotFoundError("templates/project not found; reinstall the package or set MINDUSTRY_DEVKIT_HOME")


def cmd_init(args: argparse.Namespace) -> int:
    src = _template_root()
    dst = Path(args.target).resolve()
    if dst.exists() and not dst.is_dir():
        print(f"target exists and is not a directory: {dst}", file=sys.stderr)
        return 2
    if dst.exists() and any(dst.iterdir()) and not args.force:
        print(f"target already exists and is not empty: {dst} (use --force to overwrite)", file=sys.stderr)
        return 2
    name = args.name or dst.name
    if not name or any(ord(ch) < 32 for ch in name):
        print("project name must be non-empty and contain no control characters", file=sys.stderr)
        return 2
    dst.mkdir(parents=True, exist_ok=True)
    for f in src.rglob("*"):
        rel = f.relative_to(src)
        out = dst / rel
        if f.is_dir():
            out.mkdir(parents=True, exist_ok=True)
            continue
        out.parent.mkdir(parents=True, exist_ok=True)
        if f.suffix.lower() in {".md", ".json", ".txt", ".ps1", ".py", ".hjson", ".java", ".yaml", ".yml"} or f.name == ".gitignore":
            text = f.read_text(encoding="utf-8")
            if rel.as_posix() == "project.json":
                cfg = json.loads(text)
                cfg["name"] = name
                out.write_text(json.dumps(cfg, ensure_ascii=False, indent=2) + "\n", encoding="utf-8")
            else:
                out.write_text(text.replace("{{PROJECT_NAME}}", name), encoding="utf-8")
        else:
            shutil.copy2(f, out)
    print(f"created MindustryDevKit project at {dst} (name={name})")
    return 0


def cmd_verify_mlog(args: argparse.Namespace) -> int:
    cfg = ProjectConfig.load(args.project) if args.project else None
    game_jar = args.game_jar or (str(cfg.game_jar) if cfg and cfg.game_jar else None) or \
        os.environ.get("MINDUSTRY_JAR") or os.environ.get("MINDUSTRY_GAME_JAR")
    mlog_cli = args.mlog_cli or (cfg.mlog_cli if cfg else None) or os.environ.get("MLOG_CLI")
    if not game_jar:
        print("verify-mlog: missing game jar; pass --game-jar, set MINDUSTRY_JAR, or use --project project.json",
              file=sys.stderr)
        return 2
    if not mlog_cli:
        print("verify-mlog: missing MlogCli path; download/build MlogCli "
              "(https://github.com/DeterMination-Wind/MlogCli), pass --mlog-cli, set MLOG_CLI, "
              "or use --project project.json", file=sys.stderr)
        return 2
    java = args.java or (find_java(cfg.java_home) if cfg and cfg.java_home else find_java())
    try:
        rep = verify_manifest_mlog(args.manifest, args.mlog_dir, game_jar, mlog_cli,
                                   args.verify_dir, args.report, processors_key=args.processors_key,
                                   tag_key=args.tag_key, workers=args.workers, java=java,
                                   target=args.mlog_target, allow_empty=args.allow_empty)
    except (ValueError, FileNotFoundError) as e:
        print(f"verify-mlog: {e}", file=sys.stderr)
        return 2
    print(json.dumps(rep["summary"], ensure_ascii=False))
    return 0 if rep["summary"]["allOk"] else 1


def cmd_worst_path(args: argparse.Namespace) -> int:
    if args.angle_step <= 0 or args.frame_budget <= 0 or args.rays_per_processor <= 0 \
            or args.instr_per_cell < 0 or args.per_ray_overhead < 0 or args.per_processor_overhead < 0 \
            or len(args.open_char) != 1:
        print("worst-path: require angle-step>0, frame-budget>0, rays-per-processor>=1, "
              "non-negative overheads and a single open-char", file=sys.stderr)
        return 2
    fixture = None
    if getattr(args, "fixture", None):
        try:
            fx, fy = args.fixture.split(",", 1)
            fixture = (float(fx), float(fy))
        except ValueError:
            print("worst-path: --fixture must be tileX,tileY", file=sys.stderr)
            return 2
    try:
        res = analyze_floor_mask(load_floor_mask(args.floor_mask), WorstPathOptions(
            rays_per_processor=args.rays_per_processor, instr_per_cell=args.instr_per_cell,
            per_ray_overhead=args.per_ray_overhead, per_processor_overhead=args.per_processor_overhead,
            frame_budget=args.frame_budget, angle_step_deg=args.angle_step, open_char=args.open_char),
            fixture=fixture)
    except (ValueError, OSError) as e:
        print(f"worst-path: {e}", file=sys.stderr)
        return 2
    text = json.dumps(res, indent=2)
    print(text)
    if args.out:
        p = Path(args.out)
        p.parent.mkdir(parents=True, exist_ok=True)
        p.write_text(text + "\n", encoding="utf-8")
    return 0 if res["pass"] else 1


def cmd_checksums(args: argparse.Namespace) -> int:
    root = Path(args.dir).resolve()
    ws = EvidenceWorkspace(root, evidence_dir=root, create_dirs=(args.action == "create"))
    ck = Path(args.file).resolve() if args.file else (root / "checksums.sha256")
    if args.action == "create":
        ws.write_checksums(ck, root=root)
        print(f"wrote {ck}")
        return 0
    res = ws.verify_checksums(ck, root=root)
    print(json.dumps(res, indent=2))
    return 0 if res["ok"] else 1


def _resolve_from(root: Path, value: str | None) -> Path | None:
    if not value:
        return None
    p = Path(value)
    if p.is_absolute():
        return p.resolve()
    cand = root / p
    return (cand if cand.exists() else Path.cwd() / p).resolve()


def cmd_verify_manifest(args: argparse.Namespace) -> int:
    root = Path(args.root).resolve()
    mp = _resolve_from(root, args.manifest)
    m = json.loads(Path(mp).read_text(encoding="utf-8"))
    res = verify_manifest_references(root, m, allow_empty=args.allow_empty)
    print(json.dumps(res, indent=2))
    return 0 if res["ok"] else 1


def cmd_verify_release(args: argparse.Namespace) -> int:
    root = Path(args.root).resolve()
    res = verify_release(root, _resolve_from(root, args.manifest), _resolve_from(root, args.checksums),
                         allow_empty=args.allow_empty)
    print(json.dumps(res, indent=2))
    return 0 if res["ok"] else 1


def cmd_montage(args: argparse.Namespace) -> int:
    if args.cols <= 0 or args.cell_width <= 0:
        print("montage: --cols and --cell-width must be positive", file=sys.stderr)
        return 2
    items = []
    for entry in args.image:
        if "::" in entry:
            path, label = entry.split("::", 1)
        else:
            path, label = entry, Path(entry).name
        items.append((path, label))
    out = make_contact_sheet(args.out, args.title, items, cols=args.cols, cell_w=args.cell_width,
                             footer_note=args.footer or "")
    print(out)
    return 0


def build_parser() -> argparse.ArgumentParser:
    ap = argparse.ArgumentParser(prog="mindustry-devkit", description=f"MindustryDevKit scaffolding CLI {__version__}")
    sub = ap.add_subparsers(dest="command", required=True)

    p = sub.add_parser("init", help="create a new project from templates/project")
    p.add_argument("target")
    p.add_argument("--name")
    p.add_argument("--force", action="store_true")
    p.set_defaults(func=cmd_init)

    p = sub.add_parser("verify-mlog", help="parallel MlogCli verify for manifest processors")
    p.add_argument("--manifest", required=True)
    p.add_argument("--mlog-dir", required=True)
    p.add_argument("--game-jar", help="Mindustry.jar path (default: --project / MINDUSTRY_JAR)")
    p.add_argument("--mlog-cli", help="MlogCli bin/mlog.cmd or MlogCli.jar (default: --project / MLOG_CLI)")
    p.add_argument("--project", help="project.json to read gameJar / mlogCli / javaHome from")
    p.add_argument("--verify-dir", required=True)
    p.add_argument("--report", required=True)
    p.add_argument("--processors-key", default="vault.processors")
    p.add_argument("--tag-key", default="tag")
    p.add_argument("--mlog-target", choices=["processor", "world"], default="world",
                   help="MlogCli verify -t target (default: world)")
    p.add_argument("--workers", type=int, default=8)
    p.add_argument("--java", help="java executable (default: resolve from JAVA_HOME or PATH)")
    p.add_argument("--allow-empty", action="store_true", help="allow a manifest with zero processors")
    p.set_defaults(func=cmd_verify_mlog)

    p = sub.add_parser("worst-path", help="bound worst-case executed instructions for exact-DDA raycasts")
    p.add_argument("--floor-mask", required=True)
    p.add_argument("--out")
    p.add_argument("--angle-step", type=float, default=1.0)
    p.add_argument("--rays-per-processor", type=int, default=2)
    p.add_argument("--instr-per-cell", type=int, default=5)
    p.add_argument("--per-ray-overhead", type=int, default=46)
    p.add_argument("--per-processor-overhead", type=int, default=40)
    p.add_argument("--frame-budget", type=int, default=1000)
    p.add_argument("--fixture", help="tileX,tileY for an extra fixture-pose report")
    p.add_argument("--open-char", default="#")
    p.set_defaults(func=cmd_worst_path)

    p = sub.add_parser("checksums", help="create or verify sha256 checksums for an evidence directory")
    p.add_argument("action", choices=["create", "verify"])
    p.add_argument("--dir", required=True)
    p.add_argument("--file")
    p.set_defaults(func=cmd_checksums)

    p = sub.add_parser("verify-manifest", help="verify every path/bytes/sha256 reference in a manifest")
    p.add_argument("--root", required=True)
    p.add_argument("--manifest", required=True)
    p.add_argument("--allow-empty", action="store_true", help="allow a manifest with zero references")
    p.set_defaults(func=cmd_verify_manifest)

    p = sub.add_parser("verify-release", help="verify manifest references and evidence checksums")
    p.add_argument("--root", required=True)
    p.add_argument("--manifest", required=True)
    p.add_argument("--checksums")
    p.add_argument("--allow-empty", action="store_true", help="allow empty manifests / checksum lists")
    p.set_defaults(func=cmd_verify_release)

    p = sub.add_parser("montage", help="build a labeled contact sheet")
    p.add_argument("--out", required=True)
    p.add_argument("--title", default="")
    p.add_argument("--cols", type=int, default=3)
    p.add_argument("--cell-width", type=int, default=640)
    p.add_argument("--footer", default="")
    p.add_argument("--image", action="append", required=True, help="path or 'path::label'")
    p.set_defaults(func=cmd_montage)

    p = sub.add_parser("version", help="print version")
    p.set_defaults(func=lambda a: (print(__version__), 0)[1])
    return ap


def main(argv: Sequence[str] | None = None) -> int:
    ap = build_parser()
    args = ap.parse_args(argv)
    return int(args.func(args) or 0)


if __name__ == "__main__":
    raise SystemExit(main())
