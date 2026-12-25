"""Pixel / screenshot auditing helpers extracted from Dagger Arena's pixelaudit.py.

Only generic primitives live here: color-tag stripping, world<->screen projection, connected
components, mask dilation/erosion, image statistics, crops and labeled contact sheets.
Game-specific oracles (e.g. DDA LoS polygon vs fog pixels) belong in project adapters; see
``mindustry_devkit.dda`` for the reusable exact-DDA geometry.
"""
from __future__ import annotations

import re
import os
from pathlib import Path
from typing import Any, Iterable, Sequence

try:
    import numpy as np
    from PIL import Image, ImageDraw, ImageFont
except Exception as exc:  # pragma: no cover - optional dependency surface
    np = None  # type: ignore[assignment]
    Image = None  # type: ignore[assignment]
    ImageDraw = None  # type: ignore[assignment]
    ImageFont = None  # type: ignore[assignment]
    _IMPORT_ERROR = exc
else:
    _IMPORT_ERROR = None

try:
    from scipy import ndimage as ndi
except Exception:  # pragma: no cover
    ndi = None


def _require_pixels() -> None:
    if _IMPORT_ERROR is not None:
        raise RuntimeError("pixels helpers require numpy + Pillow (and optional scipy): %s" % _IMPORT_ERROR)


def strip_color_tags(text: str) -> str:
    """Remove Mindustry color tags like '[orange]' / '[]' from a log or marker string."""
    return re.sub(r"\[[^\]]*\]", "", text or "")


def font(size: int, bold: bool = False):
    _require_pixels()
    env_key = "MINDUSTRY_DEVKIT_FONT_BOLD" if bold else "MINDUSTRY_DEVKIT_FONT"
    candidates = [os.environ.get(env_key)]
    if bold:
        candidates += [
            "C:/Windows/Fonts/arialbd.ttf", "C:/Windows/Fonts/segoeuib.ttf",
            "/usr/share/fonts/truetype/dejavu/DejaVuSans-Bold.ttf",
            "/usr/share/fonts/truetype/liberation/LiberationSans-Bold.ttf",
            "/System/Library/Fonts/Supplemental/Arial Bold.ttf",
            "/Library/Fonts/Arial Bold.ttf",
        ]
    else:
        candidates += [
            "C:/Windows/Fonts/arial.ttf", "C:/Windows/Fonts/segoeui.ttf",
            "/usr/share/fonts/truetype/dejavu/DejaVuSans.ttf",
            "/usr/share/fonts/truetype/liberation/LiberationSans-Regular.ttf",
            "/System/Library/Fonts/Supplemental/Arial.ttf",
            "/Library/Fonts/Arial.ttf",
        ]
    for candidate in candidates:
        if not candidate:
            continue
        try:
            return ImageFont.truetype(candidate, size)
        except Exception:
            continue
    return ImageFont.load_default()


def world_to_screen(wx: float, wy: float, cam_x: float, cam_y: float, zoom: float,
                    width: int, height: int) -> tuple[float, float]:
    """Convert centered world pixel coordinates to screenshot pixel coordinates."""
    return (width / 2.0 + (wx - cam_x) * zoom, height / 2.0 - (wy - cam_y) * zoom)


def screen_to_world(sx: float, sy: float, cam_x: float, cam_y: float, zoom: float,
                    width: int, height: int) -> tuple[float, float]:
    return (cam_x + (sx - width / 2.0) / zoom, cam_y - (sy - height / 2.0) / zoom)


def srgb_array(path: str | Path) -> "np.ndarray":
    _require_pixels()
    return np.asarray(Image.open(path).convert("RGB")).astype(np.int16)


def image_stats(path: str | Path, box: Sequence[int] | None = None) -> dict[str, Any]:
    """Basic brightness statistics for a screenshot or crop box=(x0,y0,x1,y1)."""
    arr = srgb_array(path)
    if box is not None:
        x0, y0, x1, y1 = [int(v) for v in box]
        arr = arr[max(0, y0):max(0, y1), max(0, x0):max(0, x1)]
    mx = arr.max(axis=2)
    return {
        "width": int(arr.shape[1]), "height": int(arr.shape[0]),
        "maxChannel": int(mx.max()) if mx.size else 0,
        "meanMaxChannel": round(float(mx.mean()), 4) if mx.size else 0.0,
        "nonBlackFrac": round(float((mx > 8).mean()), 6) if mx.size else 0.0,
        "meanRgb": [round(float(v), 3) for v in arr.reshape(-1, 3).mean(axis=0)] if arr.size else [0, 0, 0],
    }


def crop_image(src: str | Path, dst: str | Path, box: Sequence[int] | None = None,
               resize: tuple[int, int] | None = None) -> Path:
    _require_pixels()
    im = Image.open(src).convert("RGB")
    if box is not None:
        im = im.crop(tuple(int(v) for v in box))
    if resize is not None:
        im = im.resize(tuple(int(v) for v in resize), Image.LANCZOS)
    d = Path(dst)
    d.parent.mkdir(parents=True, exist_ok=True)
    im.save(d)
    return d


def _fallback_connected_components(mask: "np.ndarray") -> tuple[int, int, list[int]]:
    """8-connected component labeling with a pure-Python/numpy fallback."""
    arr = np.asarray(mask, dtype=bool)
    if not arr.any():
        return 0, 0, [0, 0, 0, 0]
    h, w = arr.shape
    seen = np.zeros((h, w), dtype=bool)
    best_size = 0
    best_bbox = [0, 0, 0, 0]
    count = 0
    for y in range(h):
        for x in range(w):
            if not arr[y, x] or seen[y, x]:
                continue
            count += 1
            stack = [(y, x)]
            seen[y, x] = True
            size = 0
            x0 = x1 = x
            y0 = y1 = y
            while stack:
                cy, cx = stack.pop()
                size += 1
                if cx < x0: x0 = cx
                if cx > x1: x1 = cx
                if cy < y0: y0 = cy
                if cy > y1: y1 = cy
                for dy in (-1, 0, 1):
                    for dx in (-1, 0, 1):
                        if dx == 0 and dy == 0:
                            continue
                        ny, nx = cy + dy, cx + dx
                        if 0 <= ny < h and 0 <= nx < w and arr[ny, nx] and not seen[ny, nx]:
                            seen[ny, nx] = True
                            stack.append((ny, nx))
            if size > best_size:
                best_size = size
                best_bbox = [x0, y0, x1, y1]
    return count, best_size, best_bbox


def connected_components(mask: "np.ndarray") -> tuple[int, int, list[int]]:
    """Return (componentCount, largestComponentPixels, [x0,y0,x1,y1] of largest)."""
    _require_pixels()
    if not mask.any():
        return 0, 0, [0, 0, 0, 0]
    if ndi is None:
        return _fallback_connected_components(mask)
    lab, n = ndi.label(mask, structure=np.ones((3, 3), dtype=int))
    sizes = np.atleast_1d(ndi.sum(mask, lab, index=range(1, n + 1))).astype(int)
    if len(sizes) == 0:
        return 0, 0, [0, 0, 0, 0]
    biggest = int(np.argmax(sizes)) + 1
    ys, xs = np.nonzero(lab == biggest)
    return int(n), int(sizes.max()), [int(xs.min()), int(ys.min()), int(xs.max()), int(ys.max())]


def _fallback_dilate(mask: "np.ndarray", iterations: int) -> "np.ndarray":
    arr = np.asarray(mask, dtype=bool).copy()
    for _ in range(max(0, int(iterations))):
        p = np.pad(arr, 1, mode="constant", constant_values=False)
        arr = p[1:-1, 1:-1] | p[:-2, 1:-1] | p[2:, 1:-1] | p[1:-1, :-2] | p[1:-1, 2:]
    return arr


def _fallback_erode(mask: "np.ndarray", iterations: int) -> "np.ndarray":
    arr = np.asarray(mask, dtype=bool).copy()
    for _ in range(max(0, int(iterations))):
        p = np.pad(arr, 1, mode="constant", constant_values=False)
        arr = p[1:-1, 1:-1] & p[:-2, 1:-1] & p[2:, 1:-1] & p[1:-1, :-2] & p[1:-1, 2:]
    return arr


def dilate_mask(mask: "np.ndarray", iterations: int = 1) -> "np.ndarray":
    _require_pixels()
    if ndi is None:
        return _fallback_dilate(mask, iterations)
    return ndi.binary_dilation(mask, iterations=iterations)


def erode_mask(mask: "np.ndarray", iterations: int = 1) -> "np.ndarray":
    _require_pixels()
    if ndi is None:
        return _fallback_erode(mask, iterations)
    return ndi.binary_erosion(mask, iterations=iterations)


def save_mask_debug(background: str | Path, mask: "np.ndarray", out_path: str | Path,
                    color: tuple[int, int, int] = (255, 0, 0), dim: int = 3) -> Path:
    """Overlay a boolean mask on a dimmed copy of an image (derived debug artifact)."""
    _require_pixels()
    arr = (srgb_array(background) // dim).astype(np.uint8)
    if arr.shape[:2] != mask.shape:
        raise ValueError(f"mask shape {mask.shape} != image shape {arr.shape[:2]}")
    arr[mask] = np.array(color, dtype=np.uint8)
    out = Path(out_path)
    out.parent.mkdir(parents=True, exist_ok=True)
    Image.fromarray(arr).save(out)
    return out


def make_contact_sheet(out_path: str | Path, title: str, items: Iterable[tuple[str | Path, str]],
                       cols: int = 3, cell_w: int = 640, header_h: int = 74, label_h: int = 34,
                       footer_note: str = "") -> Path | None:
    """Build a labeled MONTAGE contact sheet; source images are never modified."""
    _require_pixels()
    item_list = list(items)
    if not item_list:
        return None
    ims = []
    for src, label in item_list:
        im = Image.open(src).convert("RGB")
        cw, ch = im.size
        nh = max(1, int(round(cell_w * ch / cw)))
        ims.append((im.resize((cell_w, nh), Image.LANCZOS), label))
    cell_h = max(im.size[1] for im, _ in ims)
    rows = (len(ims) + cols - 1) // cols
    footer_h = 44 if footer_note else 0
    W = cols * cell_w
    H = header_h + rows * (cell_h + label_h) + footer_h
    sheet = Image.new("RGB", (W, H), (18, 18, 22))
    dr = ImageDraw.Draw(sheet)
    f_title = font(26, True)
    f_note = font(15, False)
    f_label = font(20, True)
    dr.text((16, 8), "MONTAGE (derived labeled composite - raw screenshots untouched)", font=f_title, fill=(255, 170, 60))
    if title:
        dr.text((16, 42), title, font=f_note, fill=(230, 230, 230))
    for idx, (im, label) in enumerate(ims):
        r, c = divmod(idx, cols)
        x = c * cell_w
        yy = header_h + r * (cell_h + label_h)
        dr.rectangle([x, yy, x + cell_w - 1, yy + label_h - 1], fill=(38, 38, 46))
        lf = f_label
        try:
            tw = dr.textlength(label, font=f_label)
            if tw > cell_w - 20:
                lf = font(max(10, int(20 * (cell_w - 20) / tw)), True)
        except Exception:
            pass
        dr.text((x + 10, yy + 5), label, font=lf, fill=(255, 220, 140))
        sheet.paste(im, (x, yy + label_h))
        dr.rectangle([x, yy, x + cell_w - 1, yy + label_h + im.size[1] - 1], outline=(70, 70, 80))
    if footer_note:
        dr.text((16, H - footer_h + 12), footer_note, font=f_note, fill=(190, 190, 190))
    out = Path(out_path)
    out.parent.mkdir(parents=True, exist_ok=True)
    sheet.save(out)
    return out
