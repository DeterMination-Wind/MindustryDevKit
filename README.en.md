> [中文](README.md) | **English**

# MindustryDevKit

**MindustryDevKit** is a **real-runtime development and verification toolkit** for Mindustry map, logic (mlog), DataPatch, and mod creators. Running directly against the official `Mindustry.jar`, it replaces guesswork with real-engine checks, automated multi-client tests, and reproducible release evidence.

## What You Can Do

- **Real-engine verification**: Load maps through the official `Mindustry.jar` (`SaveIO` and `LogicBuild`) for headless map inspection, mlog injection, DataPatch embedding, and fresh-JVM assertion reports.
- **Multi-client testing**: Launch a local host and multiple client JVMs together with scenario TSV files and a pin/ack protocol to capture synchronized screenshots and marker states.
- **Pixel & screenshot auditing**: Crop frames, build labeled contact sheets (montages), run connected-component analysis and mask dilation/erosion, compute image stats, and project between world and screen coordinates.
- **Exact DDA geometry & instruction budgets**: Run tile-by-tile DDA raycasting, compute visibility-cone pixel oracles and light holes, and estimate worst-case executed instruction counts per processor.
- **Automated evidence & release checks**: Manage `logs`/`raw`/`audit`/`montage` workspaces, log commands, generate and verify SHA-256 checksums, stage screenshot indexes, and validate release manifests.
- **One-command project scaffolding**: Bootstrap a clean project layout with `mindustry-devkit init`, complete with config templates and build scripts.

## Prerequisites & Setup

MindustryDevKit **does not bundle the game jar or MlogCli**. Before you get started, prepare the following dependencies:

1. **Core runtime**: Install **Java 17+** and **Python 3.10+**, and have the official `Mindustry.jar` ready (Mindustry 8 build 160.x; verified on 160.8).
2. **Set environment variables** (or fill in the paths in your project's `project.json`):
   ```powershell
   $env:MINDUSTRY_JAR = "C:\path\to\Mindustry.jar"
   $env:JAVA_HOME = "C:\Program Files\Java\jdk-17"
   ```
3. **Set up external MlogCli** (required for parallel `verify-mlog` checks): Download a release or build [MlogCli](https://github.com/DeterMination-Wind/MlogCli) from source, then configure and verify its game path:
   ```powershell
   $env:MLOG_CLI = "C:\path\to\MlogCli\bin\mlog.cmd"
   & $env:MLOG_CLI config --game-jar "$env:MINDUSTRY_JAR" --declare vanilla
   & $env:MLOG_CLI probe
   ```
   > On first-time setup, include `--declare vanilla` (or `custom` / `unsure` for modified clients). MlogCli saves this to `~/.mlogcli/config.yaml`; without it, `verify-mlog` will fail with a `game.declaration` error.

For full setup instructions and troubleshooting, see [`docs/en/setup.md`](docs/en/setup.md).

## Installation

Install from source (recommended—lets you run `mindustry-devkit` from any directory):

```powershell
python -m pip install -e .
```

Or build and install a wheel:

```powershell
python -m pip wheel --no-deps --no-build-isolation -w wheelhouse .
```

To run directly from a source checkout without installing, simply point `PYTHONPATH` to this repository's `src` directory.

## Quick Start

### 1. Try the Smoke Demo (No Game Jar Required)

To quickly see exact DDA raycasting and worst-case instruction budget analysis in action:

```powershell
$env:PYTHONPATH = "$PWD\src"
python examples\dagger_arena_adapter\smoke_demo.py
```

### 2. Initialize and Verify Your Own Project

The steps below walk through creating a new project, compiling the Java tools, and running basic checks from the repository root:

```powershell
# 0) Set paths from the MindustryDevKit repository root
$Repo = (Get-Location).Path
$GameJar = $env:MINDUSTRY_JAR
$env:PYTHONPATH = Join-Path $Repo "src"

# 1) Create a new project skeleton (project.json, docs, and build scripts)
python -m mindustry_devkit init .\MyNewMap --name MyNewMap
Set-Location .\MyNewMap

# 2) Compile MindustryDevKit's Java tools
powershell -ExecutionPolicy Bypass -File (Join-Path $Repo "java\build.ps1")

# The following steps apply once your project has map\dist\base.msav, manifest.json,
# floor_mask.txt, and logic\mlog\ (see docs/en/workflow.md for the full workflow)
$ScaffoldClasses = Join-Path $Repo "java\build\classes"

# 3) Inspect a .msav map (rules, blocks, cores, processors, memory cells)
java "-Dfile.encoding=UTF-8" -cp "$ScaffoldClasses;$GameJar" `
  mindustrydevkit.MapInspector --map .\map\dist\base.msav --out .\reports\inspect.json

# 4) Run a minimal headless probe to confirm the map loads cleanly
java "-Dfile.encoding=UTF-8" -cp "$ScaffoldClasses;$GameJar" `
  mindustrydevkit.ProbeExample --map .\map\dist\base.msav --out .\reports\probe.json

# 5) Verify all mlog programs in parallel with external MlogCli
python -m mindustry_devkit verify-mlog --project project.json `
  --manifest .\map\dist\manifest.json --mlog-dir .\logic\mlog `
  --verify-dir .\reports\verify --report .\reports\verify.json

# 6) Estimate worst-case executed instruction count and frame-budget margin
python -m mindustry_devkit worst-path --floor-mask .\map\dist\floor_mask.txt --out .\reports\worst_path.json
```

## Python API Example

In addition to the CLI, you can call `mindustry_devkit` directly from your own build or test scripts:

```python
from pathlib import Path
from mindustry_devkit.config import ProjectConfig
from mindustry_devkit.evidence import EvidenceWorkspace, java_cmd
from mindustry_devkit.release import verify_release

project = ProjectConfig.load("project.json")
game_jar = project.game_jar  # reads from project.json or MINDUSTRY_JAR
assert game_jar and game_jar.exists(), "set MINDUSTRY_JAR or fill gameJar in project.json"

ws = EvidenceWorkspace(Path("my_project"), "evidence")
classpath = [str(Path("java/classes")), str(game_jar)]
rc, log = ws.run(
    java_cmd("mindustrydevkit.ProbeExample", classpath, ["--map", "map/dist/base.msav"]),
    log_name="probe.log",
    timeout=120,
)
ws.write_results({"schema": "my-acceptance/1", "probeExit": rc})
ws.write_checksums()
print(verify_release(".", "release/manifest.json", "tests/evidence/checksums.sha256"))
```

## Environment Variables

| Variable | Purpose |
|---|---|
| `MINDUSTRY_JAR` | Path to official `Mindustry.jar`; new `project.json` templates expand `${MINDUSTRY_JAR}` automatically |
| `MINDUSTRY_GAME_JAR` | Compatibility fallback for `build.ps1` and `ProjectConfig.game_jar` (not expanded directly in template `project.json`) |
| `JAVA_HOME` | JDK directory used to locate `java` / `javac` (can also be set via `javaHome` in `project.json`) |
| `MLOG_CLI` | Path to external `MlogCli`'s `mlog.cmd` / `mlog` or `MlogCli.jar` |
| `MINDUSTRY_DEVKIT_HOME` | Path to this repository root when running from source or overriding template lookup |
| `MINDUSTRY_DEVKIT_FONT` / `MINDUSTRY_DEVKIT_FONT_BOLD` | Custom font files used when rendering contact sheets/montages |

## Project Layout & Documentation

```text
MindustryDevKit/
  src/mindustry_devkit/          Python toolbox & CLI (evidence / harness / mlog_verify / dda / worst_path / pixels / release)
  java/src/mindustrydevkit/      Reusable Java tools (GameBootstrap / MapInspector / LogicInjector / ProbeBase / ProbeExample)
  java/build.ps1                 Build script for the Java tools
  templates/java/                Reference templates for multi-client, desktop capture, and weapon tests
  examples/dagger_arena_adapter/ Real-world adapter example, sample project.json, and DDA smoke demo
  docs/                          Full documentation (English in docs/en/)
  tests/                         Python unit tests
```

Recommended reading order:

- [Environment Setup (`docs/en/setup.md`)](docs/en/setup.md) — Configure Java, `Mindustry.jar`, and external MlogCli
- [Recommended Workflow (`docs/en/workflow.md`)](docs/en/workflow.md) — End-to-end guide from project init to release verification + CLI quick reference
- [Architecture (`docs/en/architecture.md`)](docs/en/architecture.md) — Python/Java module responsibilities and the evidence pipeline
- [Adapter Guide (`docs/en/adapters.md`)](docs/en/adapters.md) — What works out of the box vs. what to customize per project
- [Stage Reference Templates (`templates/java/README.en.md`)](templates/java/README.en.md) — Adapting multi-client and desktop capture templates
- [Real-World Adapter Example (`examples/dagger_arena_adapter/README.en.md`)](examples/dagger_arena_adapter/README.en.md) & [Migration Notes (`docs/en/migration-from-dagger-arena.md`)](docs/en/migration-from-dagger-arena.md)

## Testing & Compatibility

Run the unit test suite:

```powershell
$env:PYTHONPATH = "$PWD\src"
python -m unittest discover -s tests -v
```

- **Game version**: The Java tools target official **Mindustry 8 build 160.x** (verified on 160.8). Re-run `java/build.ps1` and verify with a probe after upgrading your game jar.
- **Optional dependencies**: Most Python modules use only the standard library; image auditing (`pixels`) requires `numpy` and `Pillow` (`scipy` is optional and accelerates connected components, dilation, and erosion, with a built-in NumPy fallback when absent).
- **External tools**: MlogCli is obtained and configured separately; this toolkit invokes it via CLI.

## License

This repository is licensed under the **MIT License**—see [`LICENSE`](LICENSE). External tools are not distributed with this repository: MlogCli is licensed under GPL-3.0, and Mindustry and its jar follow their respective licenses.
