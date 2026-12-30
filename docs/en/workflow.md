> [中文](../workflow.md) | **English**

# Workflow (Recommended Order)

## 0. Environment Setup (Required for First-Time Use / AI Agents)

MindustryDevKit does not bundle MlogCli or the game jar:

1. Point `MINDUSTRY_JAR` to the official Mindustry 8 build 160.x `Mindustry.jar`, and verify `JAVA_HOME` / `java` is 17+.
2. Download or build external MlogCli (<https://github.com/DeterMination-Wind/MlogCli>), then declare compatibility and verify:
   ```powershell
   $env:MLOG_CLI = "C:\path\to\MlogCli\bin\mlog.cmd"
   & $env:MLOG_CLI config --game-jar "$env:MINDUSTRY_JAR" --declare vanilla
   & $env:MLOG_CLI probe
   ```
   If `game.declaration` is reported, select `--declare vanilla|custom|unsure` as prompted by MlogCli; the configuration is saved to `~/.mlogcli/config.yaml`. In non-interactive environments, check `mlog config --help` and add `--non-interactive`.
3. Set `MLOG_CLI` to `bin/mlog.cmd` (or `MlogCli.jar`); `project.json` uses `${MLOG_CLI}` by default.
4. See [`setup.md`](setup.md) for full instructions and the AI pre-flight checklist.

## 1. Initialize a Project

```powershell
$Repo = (Get-Location).Path   # MindustryDevKit repository root (or run `mindustry-devkit` directly if pip-installed)
$env:PYTHONPATH = Join-Path $Repo "src"
python -m mindustry_devkit init .\MyMap --name MyMap
Set-Location .\MyMap
```

The template includes `project.json`, `docs/`, `AGENTS.md`, and `scripts/build-java.ps1`, without map or logic files—generate those in the steps below. `project.json` references `${MINDUSTRY_JAR}`, `${JAVA_HOME}`, and `${MLOG_CLI}` by default so no local paths need to be hardcoded; you may also replace them with relative paths.

## 2. Map Base

- Generate the base `.msav` with your project's own map generator (e.g., a `MapForge`-style script), producing:
  - `map/dist/manifest.json`: processor tags, coordinates, memory-cell location, map dimensions
  - `map/dist/floor_mask.txt` / `corridor_mask.txt`
  - `validation.json`
- Verify with `MapInspector`:

```powershell
$DevKit = "C:\path\to\MindustryDevKit"   # Or $env:MINDUSTRY_DEVKIT_HOME if set
$GameJar = $env:MINDUSTRY_JAR
$ScaffoldClasses = Join-Path $DevKit "java\build\classes"   # First run java\build.ps1 in DevKit
java "-Dfile.encoding=UTF-8" -cp "$ScaffoldClasses;$GameJar" `
  mindustrydevkit.MapInspector --map map\dist\base.msav --out reports\inspect_base.json
```

## 3. Logic Generation & Injection

- Generate mlog files into `logic/mlog/<tag>.mlog` (matching the tags in `manifest.json`).
- Inject and write the candidate map with `LogicInjector` (`--patch` is optional; pass it only when a DataPatch file exists):

```powershell
java "-Dfile.encoding=UTF-8" -cp "$ScaffoldClasses;$GameJar" `
  mindustrydevkit.LogicInjector --base map\dist\base.msav --manifest map\dist\manifest.json `
  --mlog-dir logic\mlog --out logic\dist\candidate.msav `
  --report logic\reports\build.json
# If the project has a DataPatch, append: --patch logic\dist\patch.json --patch-name my_patch.json
```

By default, the link target is read from `vault.memoryCell` (override the key with `--memory-cell-key`, override coordinates/name with `--link-x`/`--link-y`/`--link-name`, or disable linking with `--no-link`). Missing link targets or an empty manifest fail by default (pass `--allow-empty` to explicitly permit an empty manifest).

## 4. Static / Parallel Verification (External MlogCli)

Compile the scaffolding in DevKit first (`powershell -ExecutionPolicy Bypass -File java\build.ps1`), then run:

```powershell
python -m mindustry_devkit verify-mlog --project project.json --manifest map\dist\manifest.json `
  --mlog-dir logic\mlog --verify-dir logic\reports\verify --report logic\reports\verify.json --workers 8
```

- Defaults to `--mlog-target world` (for world processors); pass `--mlog-target processor` for standard logic processors.
- You can also pass `--game-jar $env:MINDUSTRY_JAR --mlog-cli $env:MLOG_CLI` explicitly.
- `--processors-key` / `--tag-key` adapt to different manifest schemas; an empty processor list fails by default (pass `--allow-empty` to explicitly allow it).
- If paths are missing or MlogCli has not declared compatibility, follow [`setup.md`](setup.md) (`mlog config --game-jar ... --declare vanilla`).

## 5. Real-Runtime Probe

- Subclass `ProbeBase` (or copy `ProbeExample`) to write a project-specific fresh-JVM verifier:
  - `GameBootstrap.bootstrap()` (`ProbeBase.loadMap()` calls this automatically once if not yet initialized)
  - `SaveIO.load(...)` / `ProbeBase.loadMap()`
  - `check(pass, name, detail)` to collect assertions
  - `tickAllLogic(n)` to drive `LogicBuild`
  - `finish(candidate, out)` to emit a `mindustrydevkit.probe/1` report
- For multi-client scenarios, copy `templates/java/stage/StageHost.java` and `StageClient.java` and adapt the scenario modes and marker serialization; on the Python side, launch host + clients with `harness.run_multiclient()`.
- For desktop frame capture and high-FPS consistency, refer to `templates/java/stage/StageTurn.java` and replace the fog/marker-specific logic with your project's own marker groups.

## 6. Screenshot Audit & Evidence

```python
from pathlib import Path
from mindustry_devkit.evidence import EvidenceWorkspace
from mindustry_devkit.pixels import make_contact_sheet, image_stats

ws = EvidenceWorkspace(Path.cwd(), "tests/evidence")
ws.clean_outputs()
# ws.run([...], log_name="hero_host.log")
ws.write_results({"schema": "my-acceptance/1", "allPass": True})
ws.write_checksums()
print(ws.verify_checksums())
```

- Store raw screenshots in `raw/` without overwriting or editing them.
- Write derived contact sheets to `montage/*_MONTAGE.png` using `make_contact_sheet`, with `MONTAGE` labeled on the image.
- Use `pixels.connected_components`, `pixels.dilate_mask`, and `pixels.image_stats` for pixel audits, and `dda.oracle_rays` / `dda.visible_mask` for DDA geometry.

## 7. Release Packaging & Verification

```python
from pathlib import Path
from mindustry_devkit.evidence import sha256_file
from mindustry_devkit.release import pin_artifact, stage_screenshots, verify_release, write_manifest

pin_artifact("logic/dist/candidate.msav", "release/map.msav", "release/map.msav.sha256")
items = [
    ("01_hero.png", "tests/evidence/raw/hero.png", "raw_capture", "hero frame"),
]
files = stage_screenshots(items, "release/screenshots", root=".",
                          index_path="release/screenshots/README.md")
idx = Path("release/screenshots/README.md")
manifest = {
    "schema": "my-project.release/1",
    "artifact": {"path": "release/map.msav", "bytes": Path("release/map.msav").stat().st_size,
                 "sha256": sha256_file("release/map.msav")},
    "index": {"path": "release/screenshots/README.md", "bytes": idx.stat().st_size,
              "sha256": sha256_file(idx)},
    "screenshots": files,
}
write_manifest("release/manifest.json", manifest)
print(verify_release(".", "release/manifest.json", "tests/evidence/checksums.sha256"))
```

Finally, verify that `verify_release` returns `ok: true`, and that all docs, reports, screenshots, and evidence checksums referenced in the manifest match. Empty manifests or empty checksums fail by default; only an explicit `--allow-empty` permits them.

## 8. Common CLI Quick Reference

| Command | Purpose |
|---|---|
| `python -m mindustry_devkit init DIR` | Generate a new project skeleton |
| `python -m mindustry_devkit verify-mlog ...` | Parallel verification via external MlogCli (`--mlog-target processor\|world`) |
| `python -m mindustry_devkit worst-path ...` | Estimate worst-case executed instruction count |
| `python -m mindustry_devkit checksums create/verify --dir ...` | Create/verify evidence checksums |
| `python -m mindustry_devkit verify-manifest --root . --manifest release/manifest.json` | Verify manifest references |
| `python -m mindustry_devkit verify-release --root . --manifest release/manifest.json --checksums tests/evidence/checksums.sha256` | Full release verification |
| `python -m mindustry_devkit montage --out montage/x.png --image a.png::label ...` | Generate a labeled contact sheet |
