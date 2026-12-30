> [中文](../architecture.md) | **English**

# Architecture

MindustryDevKit is structured into three layers: the **Python toolbox**, the **general-purpose Java runtime scaffolding**, and **project adapters**.

```text
             ┌──────────────────── Project Adapters (maintained per project) ────────────────────┐
             │ map generator / marker IDs / HUD & fog assertions / weapon DataPatch assertions   │
             └───────────────┬───────────────────────────────────────────────┬───────────────────┘
                             │                                               │
        ┌────────────────────▼──────────────┐      ┌─────────────────────────▼───────────────────────┐
        │ Python: mindustry_devkit          │      │ Java: mindustrydevkit (official jar)            │
        │ evidence / harness / release      │      │ GameBootstrap / MapInspector                    │
        │ mlog_verify / dda / worst_path    │      │ LogicInjector / ProbeBase / ProbeExample        │
        │ pixels                            │      │ StageHost/Client/Turn reference templates       │
        └───────────────────────────────────┘      └─────────────────────────────────────────────────┘
```

## Python Module Responsibilities

| Module | Responsibility | External Dependencies |
|---|---|---|
| `evidence` | `EvidenceWorkspace`: `logs`/`raw`/`audit`/`montage`, `run()` command & log recording, `results.json`, `checksums.sha256`, sha256/meta | Stdlib only |
| `harness` | `compile_java`, `scenario_tsv`, `launch`/`stop_processes`, `wait_for_log`, `run_multiclient`, log key-value parsing | Stdlib only |
| `mlog_verify` | Reads processor tags from manifest, invokes external `MlogCli.jar verify` across threads, merges JSON report (supports `target=processor\|world`; rejects empty list by default) | External MlogCli (not bundled) |
| `dda` | Exact tile-grid DDA (Amanatides-Woo), ray/polygon oracle, light holes, worst-case cell count sweep | Optional `numpy` |
| `worst_path` | Estimates worst-case executed instruction count per processor from DDA sweep and compares against frame budget | Optional `numpy` |
| `pixels` | Image statistics, cropping, connected components, mask dilation/erosion, world↔screen projection, labeled `MONTAGE` sheets | `numpy` + `Pillow`; connected components/dilation/erosion prefer `scipy`, with NumPy fallback if absent |
| `release` | Artifact pinning, screenshot index generation, recursive `{path,bytes,sha256}` manifest verification, checksum verification (rejects empty manifest/checksums by default) | Stdlib only |
| `config` | JSON/HJSON-ish project config loader and path resolution | Stdlib only |

## Java Module Responsibilities

- `GameBootstrap`: Headless initialization of the official Mindustry 160.x environment (mock app/platform, content init, Unsafe control stub), plus reflection helpers such as `readDrawLayer`.
- `MapInspector`: Loads `.msav` via real `SaveIO` and outputs JSON for `dimensions`, `rules`, `patches`, block histogram, `cores`, `processors`, and `memoryCells`.
- `LogicInjector`: Injects `<tag>.mlog` per the manifest processor list, links processors to a memory cell (default `cell1`; `--no-link` disables, missing link target errors by default), sets IPT, embeds a single DataPatch, writes back via `SaveIO`, and immediately reloads to verify count, code, and link consistency; empty manifests are rejected by default (`--allow-empty` permits explicitly).
- `ProbeBase` / `ProbeExample`: Assertion collection + JSON report envelope; `tickAllLogic` ticks all `LogicBuild` instances with fixed `delta=1`; `findProcessorByTag`; minimal runnable probe example.
- `Json` / `Args`: Zero-dependency JSON serialization and `--key value` CLI argument parsing.

## Evidence & Release Pipeline

1. Run commands → `EvidenceWorkspace.run()` writes `logs/<name>.log` and logs to `commands.txt`.
2. Raw screenshots/JSON → `evidence/raw/`; derived audits → `evidence/audit/`; labeled montages → `evidence/montage/`.
3. `write_results()` writes `results.json`; `write_checksums()` writes `checksums.sha256`; `verify_checksums()` re-verifies integrity.
4. `release.pin_artifact()` copies the candidate artifact and writes `.sha256`.
5. `release.stage_screenshots()` builds the release screenshots directory and `README.md` index.
6. `release.verify_release()` recursively verifies every `path`/`bytes`/`sha256` reference in the manifest plus checksums.
