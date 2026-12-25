"""Small smoke example for the MindustryDevKit DDA + pixel toolkit.

Run from the scaffold checkout:
    PYTHONPATH=src python examples/dagger_arena_adapter/smoke_demo.py
"""
from __future__ import annotations

import sys
from pathlib import Path

sys.path.insert(0, str(Path(__file__).resolve().parents[2] / "src"))

from mindustry_devkit.dda import DDARaycastConfig, oracle_rays, visible_mask  # noqa: E402
from mindustry_devkit.worst_path import WorstPathOptions, analyze_floor_mask  # noqa: E402

# A tiny 9x5 corridor map: '#' open, '.' wall. (Same convention as Dagger Arena floor_mask.txt)
MASK = [
    "#########",
    "#.......#",
    "#.......#",
    "#.......#",
    "#########",
]

if __name__ == "__main__":
    cfg = DDARaycastConfig(fov_deg=100.0, intervals=24, light_radius_tiles=2.0)
    rays = oracle_rays(MASK, 2.0, 2.0, 0.0, cfg)
    print("rays:", rays["blocked"], "blocked /", rays["open"], "open; step=", round(cfg.angular_step_deg, 4))
    vis = visible_mask(640, 360, 16.0, 16.0, 3.0, 2.0, 2.0, 0.0, rays["near"], cfg)
    print("visible pixels:", int(vis.sum()))
    res = analyze_floor_mask(MASK, WorstPathOptions(frame_budget=1000, angle_step_deg=5.0))
    print("worst cells:", res["maxCellsPerRay"], "bound:", res["executedInstructionsPerProcessorBound"], "pass:", res["pass"])
