"""MindustryDevKit - reusable real-runtime scaffolding for Mindustry maps, logic and mods.

The package intentionally does not bundle MlogCli; it only provides a thin adapter that can
invoke an externally installed MlogCli and organize its JSON results.
"""
from __future__ import annotations

__version__ = "0.1.0"

from . import config, dda, evidence, harness, mlog_verify, pixels, release, worst_path

__all__ = [
    "__version__", "config", "dda", "evidence", "harness", "mlog_verify", "pixels", "release", "worst_path",
]
