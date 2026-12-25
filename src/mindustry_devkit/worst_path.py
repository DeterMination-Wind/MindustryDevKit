"""Sampled worst-case instruction-budget estimator for exact-DDA world-processor logic.

The DDA traversal cost is dominated by transparent tile crossings. For each ray the analyzer
counts steps and adds configurable per-ray and per-processor overheads, then compares the
sampled worst estimate with a frame budget (e.g. 1000 instructions at 60 fps with IPT 1000).
"""
from __future__ import annotations

import argparse
import json
from dataclasses import asdict, dataclass
from pathlib import Path
from typing import Any, Sequence

from .dda import worst_cells_sweep


@dataclass
class WorstPathOptions:
    rays_per_processor: int = 2
    instr_per_cell: int = 5
    per_ray_overhead: int = 46
    per_processor_overhead: int = 40
    frame_budget: int = 1000
    safety_margin: int = 50
    angle_step_deg: float = 1.0
    open_char: str = "#"


def load_floor_mask(path: str | Path) -> list[str]:
    p = Path(path)
    if p.is_dir():
        p = p / "floor_mask.txt"
    lines = [l.rstrip("\n") for l in p.read_text(encoding="utf-8").splitlines() if l.strip()]
    if not lines:
        raise ValueError(f"empty floor mask: {p}")
    return lines


def analyze_floor_mask(floor_mask: Sequence[str], opts: WorstPathOptions | None = None,
                       fixture: tuple[float, float] | None = None) -> dict[str, Any]:
    o = opts or WorstPathOptions()
    if o.angle_step_deg <= 0:
        raise ValueError("angle_step_deg must be > 0")
    if o.rays_per_processor < 0 or o.instr_per_cell < 0 or o.per_ray_overhead < 0 or o.per_processor_overhead < 0:
        raise ValueError("instruction/ray/processor parameters must be non-negative")
    if o.frame_budget <= 0:
        raise ValueError("frame_budget must be > 0")
    sweep = worst_cells_sweep(floor_mask, angle_step_deg=o.angle_step_deg, open_char=o.open_char)
    max_cells = sweep["maxCellsPerRay"]
    per_ray = max_cells * o.instr_per_cell + o.per_ray_overhead
    per_proc = per_ray * o.rays_per_processor + o.per_processor_overhead
    margin = o.frame_budget - o.safety_margin - per_proc
    res: dict[str, Any] = {
        "schema": "mindustry-devkit.worst-path/1",
        "method": (f"sampled exact tile-grid DDA over {sweep['walkableTiles']} walkable tiles x "
                   f"{sweep['anglesPerTile']} angles (step {o.angle_step_deg} deg)"),
        "sampled": True,
        "maxCellsPerRay": max_cells,
        "worstPose": sweep["worstPose"],
        "executedInstructionsPerRayBound": per_ray,
        "executedInstructionsPerProcessorBound": per_proc,
        "frameBudget60fps": o.frame_budget,
        "rawMarginInstr": o.frame_budget - per_proc,
        "marginInstr": margin,
        "pass": margin >= 0,
        "options": asdict(o),
    }
    if fixture is not None:
        from .dda import DDARaycastConfig, dda_ray
        ang = 0.0
        r = dda_ray(floor_mask, fixture[0], fixture[1], 1.0, 0.0, cfg=DDARaycastConfig(open_char=o.open_char))
        res["fixture"] = {"tileX": fixture[0], "tileY": fixture[1], "angleDeg": ang, "cellsEast": r["cells"]}
    return res


def main(argv: Sequence[str] | None = None) -> int:
    ap = argparse.ArgumentParser(description="Bound worst-case executed instructions for exact-DDA logic")
    ap.add_argument("--floor-mask", required=True, help="floor_mask.txt or directory containing it")
    ap.add_argument("--out", help="write JSON report here")
    ap.add_argument("--angle-step", type=float, default=1.0)
    ap.add_argument("--rays-per-processor", type=int, default=2)
    ap.add_argument("--instr-per-cell", type=int, default=5)
    ap.add_argument("--per-ray-overhead", type=int, default=46)
    ap.add_argument("--per-processor-overhead", type=int, default=40)
    ap.add_argument("--frame-budget", type=int, default=1000)
    ap.add_argument("--fixture", help="tileX,tileY for a fixture pose report")
    ap.add_argument("--open-char", default="#")
    a = ap.parse_args(argv)
    fixture = None
    if a.fixture:
        x, y = a.fixture.split(",", 1)
        fixture = (float(x), float(y))
    res = analyze_floor_mask(load_floor_mask(a.floor_mask), WorstPathOptions(
        rays_per_processor=a.rays_per_processor, instr_per_cell=a.instr_per_cell,
        per_ray_overhead=a.per_ray_overhead, per_processor_overhead=a.per_processor_overhead,
        frame_budget=a.frame_budget, angle_step_deg=a.angle_step, open_char=a.open_char), fixture=fixture)
    text = json.dumps(res, indent=2)
    print(text)
    if a.out:
        out = Path(a.out)
        out.parent.mkdir(parents=True, exist_ok=True)
        out.write_text(text + "\n", encoding="utf-8")
    return 0 if res["pass"] else 1


if __name__ == "__main__":
    raise SystemExit(main())
