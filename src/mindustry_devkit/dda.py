"""Exact tile-grid DDA raycast + visibility polygon oracle.

Generalized from the Dagger Arena final logic: tile indices use round(px)=floor(px+0.5), tile
boundaries are at n +/- 0.5, and rays march cell-by-cell so a 1-tile wall corner is never skipped.
Supports a finite max range and an optional circular "light hole" that pushes near vertices out to
a fixed radius along the ray.

All coordinates are centered tile coordinates. ``floor_mask`` is a list of strings with one char
per tile ("#" or configured open char = walkable, anything else = blocked).
"""
from __future__ import annotations

import math
from dataclasses import dataclass
from typing import Any, Sequence

try:
    import numpy as np
except Exception:  # pragma: no cover
    np = None  # type: ignore[assignment]


@dataclass
class DDARaycastConfig:
    fov_deg: float = 100.0
    intervals: int = 252
    range_tiles: float = 0.0          # 0 = unlimited until wall / map edge
    light_radius_tiles: float = 2.0   # 0 disables the light hole
    open_char: str = "#"
    cardinal_epsilon: float = 1e-6
    cardinal_nudge: float = 1e-9
    max_cells: int = 512

    def __post_init__(self) -> None:
        if self.intervals < 1:
            raise ValueError("intervals must be >= 1")
        if self.fov_deg <= 0:
            raise ValueError("fov_deg must be > 0")
        if self.range_tiles < 0 or self.light_radius_tiles < 0:
            raise ValueError("range_tiles and light_radius_tiles must be >= 0")
        if self.max_cells < 1:
            raise ValueError("max_cells must be >= 1")
        if len(self.open_char) != 1:
            raise ValueError("open_char must be a single character")

    @property
    def rays(self) -> int:
        return self.intervals + 1

    @property
    def angular_step_deg(self) -> float:
        return self.fov_deg / self.intervals


def blocked_tile(mask: Sequence[str], x: float, y: float, open_char: str = "#") -> bool:
    """Mathf.round-style tile lookup; out-of-bounds counts as blocked."""
    tx = int(math.floor(x + 0.5))
    ty = int(math.floor(y + 0.5))
    if ty < 0 or ty >= len(mask) or tx < 0 or tx >= len(mask[ty]):
        return True
    return mask[ty][tx] != open_char


def dda_ray(mask: Sequence[str], px: float, py: float, dx: float, dy: float, *,
            range_tiles: float = 0.0, light_radius_tiles: float = 0.0,
            cfg: DDARaycastConfig | None = None) -> dict[str, Any]:
    """One exact DDA ray.

    Returns hit point, DDA step count (transparent cells plus the terminal blocked-cell
    check) and hit flag. When ``cfg`` is supplied its range/light settings take precedence
    over the ``range_tiles`` / ``light_radius_tiles`` keyword arguments.
    """
    c = cfg or DDARaycastConfig(range_tiles=range_tiles, light_radius_tiles=light_radius_tiles)
    # Match Mindustry notEqual epsilon + mlog cardinal guard (sets positive nudge).
    if abs(dx) < c.cardinal_epsilon:
        dx = c.cardinal_nudge
    if abs(dy) < c.cardinal_epsilon:
        dy = c.cardinal_nudge
    tx, ty = int(math.floor(px + 0.5)), int(math.floor(py + 0.5))
    sx = 1 if dx >= 0 else -1
    sy = 1 if dy >= 0 else -1
    tdx, tdy = 1.0 / abs(dx), 1.0 / abs(dy)
    tmx = ((tx + sx * 0.5) - px) / dx
    tmy = ((ty + sy * 0.5) - py) / dy
    hx, hy = px, py
    hit = False
    truncated = False
    cells = 0
    last_t = 0.0
    for _ in range(c.max_cells):
        if tmx <= tmy:
            tmx += tdx
            tx += sx
            cells += 1
            if blocked_tile(mask, float(tx), float(ty), c.open_char):
                hx = tx - sx * 0.5
                hy = py + dy * ((hx - px) / dx)
                hit = True
                break
            last_t = min(tmx, tmy)
        else:
            tmy += tdy
            ty += sy
            cells += 1
            if blocked_tile(mask, float(tx), float(ty), c.open_char):
                hy = ty - sy * 0.5
                hx = px + dx * ((hy - py) / dy)
                hit = True
                break
            last_t = min(tmx, tmy)
    else:
        truncated = True
        hx, hy = px + dx * last_t, py + dy * last_t
    if c.range_tiles > 0:
        d2 = (hx - px) ** 2 + (hy - py) ** 2
        if d2 > c.range_tiles ** 2:
            hx, hy = px + dx * c.range_tiles, py + dy * c.range_tiles
    if c.light_radius_tiles > 0:
        d2 = (hx - px) ** 2 + (hy - py) ** 2
        if d2 < c.light_radius_tiles ** 2:
            hx, hy = px + dx * c.light_radius_tiles, py + dy * c.light_radius_tiles
    return {"x": hx, "y": hy, "cells": cells, "hit": hit, "truncated": truncated}


def oracle_rays(mask: Sequence[str], px: float, py: float, rot_deg: float,
                cfg: DDARaycastConfig | None = None) -> dict[str, Any]:
    """Compute near/far boundary vertices for all rays in the FOV."""
    if np is None:
        raise RuntimeError("mindustry_devkit.dda.oracle_rays requires numpy")
    c = cfg or DDARaycastConfig()
    near = np.zeros((c.rays, 2), dtype=np.float64)
    far = np.zeros((c.rays, 2), dtype=np.float64)
    far_r = 160.0
    blocked = 0
    for k in range(c.rays):
        ang = math.radians(rot_deg - c.fov_deg / 2.0 + k * c.angular_step_deg)
        dx, dy = math.cos(ang), math.sin(ang)
        r = dda_ray(mask, px, py, dx, dy, cfg=c)
        near[k, 0], near[k, 1] = r["x"], r["y"]
        far[k, 0], far[k, 1] = px + dx * far_r, py + dy * far_r
        if r["hit"]:
            blocked += 1
    return {"near": near, "far": far, "blocked": blocked, "open": c.rays - blocked, "config": c}


def visible_mask(width: int, height: int, cam_x_px: float, cam_y_px: float, zoom: float,
                 px: float, py: float, rot_deg: float, near: "np.ndarray",
                 cfg: DDARaycastConfig | None = None) -> "np.ndarray":
    """Boolean [H,W] union of the exact cone polygon and the circular light hole."""
    if np is None:
        raise RuntimeError("visible_mask requires numpy")
    c = cfg or DDARaycastConfig()
    sy, sx = np.mgrid[0:height, 0:width]
    wx = cam_x_px / 8.0 + (sx + 0.5 - width / 2.0) / (zoom * 8.0)
    wy = cam_y_px / 8.0 - (sy + 0.5 - height / 2.0) / (zoom * 8.0)
    rx, ry = wx - px, wy - py
    dist = np.hypot(rx, ry)
    ang = np.degrees(np.arctan2(ry, rx))
    diff = (ang - rot_deg + 180.0) % 360.0 - 180.0
    in_cone = np.abs(diff) <= c.fov_deg / 2.0
    visible = np.zeros((height, width), dtype=bool)
    if in_cone.any():
        delta = c.fov_deg / c.intervals
        sector = np.clip(np.floor((diff + c.fov_deg / 2.0) / delta).astype(np.int32), 0, c.intervals - 1)
        rel = near - np.array([px, py])
        ys, xs = np.nonzero(in_cone)
        d = diff[ys, xs]
        sec = sector[ys, xs]
        r = dist[ys, xs]
        ax, ay = rel[sec, 0], rel[sec, 1]
        bx, by = rel[sec + 1, 0], rel[sec + 1, 1]
        ex, ey = bx - ax, by - ay
        theta = np.radians(rot_deg + d)
        dx, dy = np.cos(theta), np.sin(theta)
        denom = dx * ey - dy * ex
        numer = ax * ey - ay * ex
        with np.errstate(divide="ignore", invalid="ignore"):
            rb = np.where(np.abs(denom) > 1e-12, numer / denom,
                          np.maximum(np.hypot(ax, ay), np.hypot(bx, by)))
        visible[ys, xs] = r <= np.maximum(rb, 0.0) + 1e-9
    if c.light_radius_tiles > 0:
        visible |= dist <= c.light_radius_tiles + 1e-9
    return visible


def worst_cells_sweep(mask: Sequence[str], angle_step_deg: float = 1.0,
                      open_char: str = "#") -> dict[str, Any]:
    """Sample every walkable tile across evenly spaced ray angles and return the worst DDA step count."""
    if angle_step_deg <= 0:
        raise ValueError("angle_step_deg must be > 0")
    c = DDARaycastConfig(open_char=open_char)
    best_cells = 0
    best_pose: tuple[int, int, float] | None = None
    walked = 0
    angles = max(1, int(math.ceil(360.0 / angle_step_deg)))
    for y in range(len(mask)):
        for x in range(len(mask[y])):
            if mask[y][x] != open_char:
                continue
            walked += 1
            for i in range(angles):
                deg = i * 360.0 / angles + 0.37
                ang = math.radians(deg)
                r = dda_ray(mask, float(x), float(y), math.cos(ang), math.sin(ang), cfg=c)
                if r["cells"] > best_cells:
                    best_cells = r["cells"]
                    best_pose = (x, y, deg)
    return {
        "walkableTiles": walked,
        "anglesPerTile": angles,
        "maxCellsPerRay": best_cells,
        "worstPose": ({"tileX": best_pose[0], "tileY": best_pose[1], "angleDeg": round(best_pose[2], 3)}
                      if best_pose else None),
    }
