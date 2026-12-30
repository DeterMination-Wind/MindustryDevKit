> [中文](../migration-from-dagger-arena.md) | **English**

# Migration Mapping from Dagger Arena

MindustryDevKit was extracted from the final build pipeline of Dagger Arena (a separate `<workspace>/dagger_arena` checkout; substitute your actual path). The table below shows where each custom tool moved and how it was generalized.

| Dagger Arena File / Capability | MindustryDevKit Location | Treatment |
|---|---|---|
| `logic/java/src/arena/Json.java` | `java/src/mindustrydevkit/Json.java` | Renamed package; retained zero-dependency JSON serialization |
| `logic/java/src/arena/Headless.java` | `java/src/mindustrydevkit/GameBootstrap.java` | Generic headless bootstrap + reflection helpers |
| `logic/java/src/arena/LogicBuilder.java` | `java/src/mindustrydevkit/LogicInjector.java` | Parameterized manifest key, tag key, link target, IPT, and patch; removed hardcoded 254/`cell1` |
| `logic/java/src/arena/EngineVerify.java` | `java/src/mindustrydevkit/ProbeBase.java` + `ProbeExample.java` | Extracted assertion envelope, tick, and find helpers; weapon/LoS assertions left to project probes |
| `tests/src/ArenaInspect.java` | `java/src/mindustrydevkit/MapInspector.java` | Generic map inspection (`dimensions`/`rules`/`patches`/`blocks`/`cores`/`processors`/`memoryCells`) |
| Exact DDA + light hole + worst-path analysis in `logic/gen_programs.py` | `src/mindustry_devkit/dda.py`, `worst_path.py` | Abstracted into configurable DDA, visibility mask, and sweep analyzer; generator itself stays in project |
| `logic/verify_mlog_parallel.py` | `src/mindustry_devkit/mlog_verify.py` | Parameterized manifest key, tag key, and MlogCli path; does not bundle MlogCli |
| `logic/analyze_worst_path.py` | `src/mindustry_devkit/worst_path.py` | Configurable per-ray overhead, per-processor overhead, instructions/cell, and frame budget |
| Generic image helpers in `tests/pixelaudit.py` | `src/mindustry_devkit/pixels.py` | Extracted cropping, montages, connected components, masks, stats, coordinate projection, and tag stripping |
| Directory/log/checksum/free-port/multi-process logic in `tests/run_all.py` | `src/mindustry_devkit/evidence.py`, `harness.py` | Extracted into `EvidenceWorkspace`, `compile_java`, and `run_multiclient` |
| Pinning / screenshot index / manifest logic in `tools/package_alt.py` | `src/mindustry_devkit/release.py` | Generic `pin_artifact`, `stage_screenshots`, and `verify_release` |
| `tests/src/StageHost.java`, `StageClient.java` | `templates/java/stage/` | Preserved as verified multi-client reference templates; projects adapt scenario modes/log fields as needed |
| `tests/src/StageTurn.java`, `StageFire.java` | `templates/java/stage/` | Preserved as desktop capture / high-FPS / fire-stage reference templates (Dagger marker constants must be replaced) |
| MlogCli | Not included | `mlog_verify.py` invokes external `MlogCli.jar` / `mlog.cmd` only |

## Parts Remaining Exclusive to Dagger Arena (Not in Scaffolding)

- `MapForge.java` / `Verify.java` (80x80 D4 maze, 8 bays, vault geometry)
- `gen_programs.py` (Dagger fog/HUD mlog code, CN/EN copy, config cell conventions)
- Dagger LoS oracle, HUD marker mask, and ring audit in `pixelaudit.py`
- Dagger's 12 acceptance criteria and specific montage storyboards in `run_all.py`
- Dagger-specific manifest fields and screenshot list in `package_alt.py`

These are documented as reference mappings in `examples/dagger_arena_adapter/` so similar future projects can copy and adapt them.
