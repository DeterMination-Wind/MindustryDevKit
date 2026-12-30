> [中文](README.md) | **English**

# MindustryDevKit - Reusable Mindustry Real-Runtime Scaffolding

MindustryDevKit is a **general-purpose reusable scaffolding toolkit** extracted from the development of the Dagger Arena map. It does not bundle MlogCli itself; instead, it provides a parallel verification adapter for an external MlogCli installation. Its goal is to let future Mindustry map, logic, data patch, and mod projects directly reuse:

- **Real-engine verification**: Loading maps with the official Mindustry jar via `SaveIO`, headless bootstrap, `LogicBuild` injection, `DataPatch` embedding, and fresh-JVM assertion reports.
- **Multi-process real-client testing**: Host + multiple remote client JVMs, scenario TSV files, pin/ack protocol, and screenshot + marker JSON capture.
- **Pixel/screenshot audit toolbox**: Cropping, montages/contact sheets, connected components, mask dilation/erosion, image statistics, and world↔screen coordinate conversion.
- **Exact DDA geometry**: Tile-by-tile grid raycasting, visibility cone pixel oracle, light holes, and worst-case executed instruction count estimation.
- **Evidence engineering**: `logs`/`raw`/`audit`/`montage` directory layout, command logging, SHA-256 checksums, `results.json`, release manifest reference verification, and screenshot index packaging.
- **Windows build scripts & project templates**: One-command project scaffolding via `mindustry-devkit init` (templates are bundled as Python package data and work after `pip install`).

## Directory Structure

```text
MindustryDevKit/
  src/mindustry_devkit/          Python toolbox (stdlib + optional numpy/Pillow/scipy)
    evidence.py              Evidence workspace, run/logs, commands, checksums, results
    harness.py               javac compilation, scenario TSV, process management, MultiClientRunner
    mlog_verify.py           Parallel verify adapter for external MlogCli
    dda.py                   Exact DDA raycast + visibility polygon + light hole
    worst_path.py            Worst-case executed instruction budget estimation from DDA cell count & configurable overheads
    pixels.py                Image stats, cropping, connected components, masks, contact sheets
    release.py               Artifact pinning, screenshot indexing, manifest reference verification
    cli.py                   CLI entry point `python -m mindustry_devkit`
    templates/project/       Project template used by `mindustry-devkit init` (package data)
  java/src/mindustrydevkit/      General-purpose Java scaffolding (compile-verified)
    GameBootstrap.java       Headless official-engine bootstrap
    Json.java / Args.java    Zero-dependency JSON serializer and argument parser
    MapInspector.java        General .msav inspection for rules/blocks/cores/processors
    LogicInjector.java       General manifest→mlog injection + memory-cell linking + patch embedding
    ProbeBase.java           Assertion/report base class + tickAllLogic/findProcessorByTag
    ProbeExample.java        Minimal runnable headless probe example
  java/build.ps1             Compiles the Java scaffolding
  templates/java/            Adaptable reference implementations for multi-client/desktop capture/fire stages
  docs/                      Architecture, workflow, adapters, setup guide (setup.md), migration notes (English in docs/en/)
  tests/                     Python unit tests
  examples/dagger_arena_adapter/  Dagger Arena adapter mapping, sample project.json, and DDA smoke script
```

## First-Time Use / AI Agent Environment Setup (Important)

This repository **does not bundle MlogCli or the game jar**. Before using these tools (especially for AI agents), complete the following steps:

1. Verify Java 17+ is installed, obtain the official `Mindustry.jar` (Mindustry 8 build 160.x), and configure `MINDUSTRY_JAR`.
2. Download or build external **MlogCli** (<https://github.com/DeterMination-Wind/MlogCli>), then run:
   ```powershell
   $env:MLOG_CLI = "C:\path\to\MlogCli\bin\mlog.cmd"
   & $env:MLOG_CLI config --game-jar "$env:MINDUSTRY_JAR" --declare vanilla
   & $env:MLOG_CLI probe
   ```
   `--declare vanilla` declares compatibility for unrecognized clients; without a declaration, MlogCli may fail with `game.declaration`, and `verify-mlog` cannot bypass this even when passing `--game-jar` explicitly. The configuration is saved to `~/.mlogcli/config.yaml`.
3. The template `project.json` already includes the `${MLOG_CLI}` placeholder, which expands automatically when the `MLOG_CLI` environment variable is set; alternatively, you can write the actual path directly in `project.json`.
4. Verify with `python -m mindustry_devkit verify-mlog --project project.json ...` (see the AI pre-flight checklist in [`docs/en/setup.md`](docs/en/setup.md)).

## Quick Start (Source Checkout)

> The scaffolding makes no assumptions about where the game or MlogCli is installed. The commands below use `$Repo` for this repository directory and `$GameJar` for the official `Mindustry.jar`. You can also set the `MINDUSTRY_JAR`, `JAVA_HOME`, and `MLOG_CLI` environment variables upfront, which the `project.json` template reads directly.

```powershell
# 0) Run from the MindustryDevKit repository root
$Repo = (Get-Location).Path
$GameJar = $env:MINDUSTRY_JAR
$env:PYTHONPATH = Join-Path $Repo "src"

# 1) Generate a project skeleton (creates project.json / docs / AGENTS / scripts; no map or logic files)
python -m mindustry_devkit init .\MyNewMap --name MyNewMap
Set-Location .\MyNewMap

# 2) Compile DevKit's general-purpose Java scaffolding
powershell -ExecutionPolicy Bypass -File (Join-Path $Repo "java\build.ps1")

# 3-6) The commands below operate on a project that already has a map and logic; first follow docs/en/workflow.md
#      to generate map\dist\base.msav, map\dist\manifest.json, map\dist\floor_mask.txt, and logic\mlog\
$ScaffoldClasses = Join-Path $Repo "java\build\classes"

# 3) Inspect any .msav
java "-Dfile.encoding=UTF-8" -cp "$ScaffoldClasses;$GameJar" `
  mindustrydevkit.MapInspector --map .\map\dist\base.msav --out .\reports\inspect.json

# 4) Minimal headless probe
java "-Dfile.encoding=UTF-8" -cp "$ScaffoldClasses;$GameJar" `
  mindustrydevkit.ProbeExample --map .\map\dist\base.msav --out .\reports\probe.json

# 5) Parallel MlogCli verification (using external MlogCli and paths configured in project.json)
python -m mindustry_devkit verify-mlog --project project.json `
  --manifest .\map\dist\manifest.json --mlog-dir .\logic\mlog `
  --verify-dir .\reports\verify --report .\reports\verify.json

# 6) Worst-case executed instruction count estimation
python -m mindustry_devkit worst-path --floor-mask .\map\dist\floor_mask.txt --out .\reports\worst_path.json
```

Minimal Python smoke example (no game jar required):

```powershell
python (Join-Path $Repo "examples\dagger_arena_adapter\smoke_demo.py")
```

## Python Usage Example

```python
from pathlib import Path
from mindustry_devkit.config import ProjectConfig
from mindustry_devkit.evidence import EvidenceWorkspace, java_cmd
from mindustry_devkit.release import verify_release

project = ProjectConfig.load("project.json")
game_jar = project.game_jar  # from project.json or MINDUSTRY_JAR
assert game_jar and game_jar.exists(), "set MINDUSTRY_JAR or fill project.json gameJar"

ws = EvidenceWorkspace(Path("my_project"), "evidence")
classpath = [str(Path("java/classes")), str(game_jar)]
rc, log = ws.run(java_cmd("mindustrydevkit.ProbeExample", classpath, ["--map", "map/dist/base.msav"]),
                 log_name="probe.log", timeout=120)
ws.write_results({"schema": "my-acceptance/1", "probeExit": rc})
ws.write_checksums()
print(verify_release(".", "release/manifest.json", "tests/evidence/checksums.sha256"))
```

## Environment Variables

| Variable | Purpose |
|---|---|
| `MINDUSTRY_JAR` | Path to official `Mindustry.jar`; the template `project.json` reads `${MINDUSTRY_JAR}` directly |
| `MINDUSTRY_GAME_JAR` | Compatibility fallback for `build.ps1` / `ProjectConfig.game_jar`; not expanded directly by the template `project.json` |
| `JAVA_HOME` | JDK path (`java/build.ps1`, `find_java`, and `verify-mlog` resolve `java` automatically; can also be set via `javaHome` in `project.json`) |
| `MLOG_CLI` | Path to external `MlogCli`'s `mlog.cmd` or `MlogCli.jar` |
| `MINDUSTRY_DEVKIT_HOME` | Source checkout root directory (used when running from another directory or explicitly overriding `init` template lookup; installed packages use bundled templates automatically) |
| `MINDUSTRY_DEVKIT_FONT` / `MINDUSTRY_DEVKIT_FONT_BOLD` | Font file overrides used when generating contact sheets/montages |

## Installing / Packaging from Source

```powershell
python -m pip install -e .
# Or build a wheel and install
python -m pip wheel --no-deps --no-build-isolation -w wheelhouse .
```

Once installed, you can run `mindustry-devkit init ...` directly; templates are bundled as package data.

## Testing

```powershell
$env:PYTHONPATH = "$PWD\src"
python -m unittest discover -s tests -v
```

## Design Boundaries

- **Does not bundle MlogCli**: `mlog_verify.py` only invokes an external `MlogCli.jar` / `mlog.cmd`.
- **Not coupled to Dagger Arena**: `dda.py`, `pixels.py`, `evidence.py`, and `release.py` contain no hardcoded project names, map dimensions, interval counts, or marker IDs.
- **Project-specific adapters** stay in their respective projects: e.g., Dagger Arena's fog/HUD marker IDs, CN/EN button rectangles, and weapon DataPatch assertions—see `examples/dagger_arena_adapter/`.
- **Real-runtime first**: `MapInspector`, `LogicInjector`, and `ProbeBase` use the official `SaveIO` and `LogicBuild` directly rather than a simulator.
- **Version boundary**: The Java scaffolding is compiled against official Mindustry 8 build 160.x (verified on 160.8); recompile and run probes after upgrading game versions. `templates/java/stage/` contains reference implementations adapted from Dagger Arena—replace marker IDs and scenario constants for your project.
- **Pixel dependencies**: Core `pixels` functions require `numpy + Pillow`; `connected_components`, `dilate_mask`, and `erode_mask` prefer SciPy and fall back to built-in NumPy implementations when SciPy is absent (instead of silently returning incorrect results).

## License

The code in this repository is licensed under the **MIT License**—see [`LICENSE`](LICENSE). External dependencies are not distributed with this repository: MlogCli is GPL-3.0, and the Mindustry game and its jar follow their respective licenses; this project only invokes user-supplied official or external tools as separate processes or on the classpath.
