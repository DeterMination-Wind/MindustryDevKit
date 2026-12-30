> [中文](README.md) | **English**

# Dagger Arena Adapter Mapping (Example)

This directory documents how Dagger Arena (a separate `<workspace>/dagger_arena` checkout; substitute your actual path) connects its project-specific components to the generic MindustryDevKit scaffolding. It does not duplicate Dagger's map or logic sources—only the adapter boundaries.

## Generic Layer ↔ Dagger Adapter Layer

| Need | MindustryDevKit Generic Component | Dagger Adapter Layer |
|---|---|---|
| Map generation & validation | `MapInspector` / manifest reference verification | `map/gen/MapForge.java`, `Verify.java` (80x80, D4 symmetry, 8 bays, 255 vault cells) |
| Logic injection | `LogicInjector` (`--processors-key vault.processors`, `--link-name cell1`, `--ipt 1000`) | `logic/gen_programs.py` outputting 252 `fog-*.mlog` + `config.mlog` + `hud.mlog`; `logic/dist/patch/dagger_arena_patch.json` |
| Static verification | `python -m mindustry_devkit verify-mlog --project project.json --manifest map/dist/manifest.json --mlog-dir logic/mlog --verify-dir logic/reports/verify --report logic/reports/verify.json` | Processor list in Dagger's manifest and generated mlog files |
| Real-engine assertions | `ProbeBase` + `ProbeExample` | `logic/java/src/arena/EngineVerify.java` (39 checks: exact DDA match, finite range, light hole, CN/EN, aim clip, bullet firing, etc.) |
| DDA / fog geometry | `mindustry_devkit.dda` + `worst_path` | `gen_programs.py` generating exact DDA mlog; fog IDs `1000..1251`, ring `2000..2023`, minimap `2024` |
| Pixel audit | `mindustry_devkit.pixels` (connected components, masks, montages, stats) | `tests/pixelaudit.py`: Dagger LoS polygon oracle, HUD marker mask, ring/light-hole/aim-line audits |
| Multi-client | `harness.run_multiclient` | `tests/src/StageHost.java` + `StageClient.java` (`los`/`vis`/`respawn` modes) |
| Desktop capture | `templates/java/stage/StageTurn.java` + `pixels` | Dagger `turn`/`corner`/`mouse`/`lang`/`slowturn`/`highfps` modes |
| Evidence & release | `EvidenceWorkspace` + `release.pin_artifact/stage_screenshots/verify_release` | 12 acceptance checks in `tests/run_all.py`; manifest and 32 screenshots in `tools/package_alt.py` |

## Example `project.json`

```json
{
  "name": "DaggerArena",
  "gameJar": "${MINDUSTRY_JAR}",
  "javaHome": "${JAVA_HOME}",
  "mlogCli": "${MLOG_CLI}",
  "paths": {
    "mapBase": "map/dist/dagger_arena_base.msav",
    "mapManifest": "map/dist/manifest.json",
    "floorMask": "map/dist/floor_mask.txt",
    "mlogDir": "logic/mlog",
    "candidate": "logic/dist/dagger_arena_candidate.msav",
    "evidence": "tests/evidence",
    "release": "release",
    "docs": "docs"
  }
}
```

## Typical Integration Code

```python
from mindustry_devkit.dda import DDARaycastConfig, oracle_rays, visible_mask
from mindustry_devkit.worst_path import analyze_floor_mask, load_floor_mask, WorstPathOptions

cfg = DDARaycastConfig(fov_deg=100.0, intervals=252, range_tiles=0.0, light_radius_tiles=2.0)
mask = load_floor_mask("map/dist")   # Run from the Dagger Arena project root, or replace with actual map/dist path
rays = oracle_rays(mask, 20.0, 70.5, 0.0, cfg)
vis = visible_mask(1280, 720, 160.0, 564.0, 3.0, 20.0, 70.5, 0.0, rays["near"], cfg)
print(analyze_floor_mask(mask, WorstPathOptions(angle_step_deg=1.0)))
```

Dagger-specific assertions (such as `fogHole.minNear == LIGHT_R`, CN/EN button rectangles, and aim-line 0.35-tile pullback) should live in the project's own probe/pixelaudit adapters.
