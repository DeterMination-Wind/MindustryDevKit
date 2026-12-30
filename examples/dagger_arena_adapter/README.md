> **中文** | [English](README.en.md)

# Dagger Arena 适配映射（示例）

这个目录记录 Dagger Arena（一个独立的 `<workspace>/dagger_arena` checkout，请按实际路径替换）
如何把项目专属部分接到 MindustryDevKit 通用脚手架上。它不复制 Dagger 地图/逻辑本体，只给出适配点。

## 通用层 ↔ Dagger 适配层

| 需求 | MindustryDevKit 通用件 | Dagger 适配层 |
|---|---|---|
| 地图生成与校验 | `MapInspector` / manifest 引用校验 | `map/gen/MapForge.java`, `Verify.java`（80x80、D4 对称、8 bay、255 vault cells） |
| 逻辑注入 | `LogicInjector`（`--processors-key vault.processors`, `--link-name cell1`, `--ipt 1000`） | `logic/gen_programs.py` 输出 252 个 `fog-*.mlog` + `config.mlog` + `hud.mlog`；`logic/dist/patch/dagger_arena_patch.json` |
| 静态验证 | `python -m mindustry_devkit verify-mlog --project project.json --manifest map/dist/manifest.json --mlog-dir logic/mlog --verify-dir logic/reports/verify --report logic/reports/verify.json` | Dagger manifest 的 processor 列表与 mlog 文件 |
| 真实引擎断言 | `ProbeBase` + `ProbeExample` | `logic/java/src/arena/EngineVerify.java`（39 项：DDA 方形匹配、finite range、光洞、CN/EN、aim clip、bullet firing 等） |
| DDA / 雾几何 | `mindustry_devkit.dda` + `worst_path` | `gen_programs.py` 生成精确 DDA mlog；fog IDs `1000..1251`、ring `2000..2023`、minimap `2024` |
| 像素审计 | `mindustry_devkit.pixels`（连通域、蒙版、拼图、统计） | `tests/pixelaudit.py`：Dagger LoS polygon oracle、HUD marker mask、ring/light hole/aim-line 审计 |
| 多客户端 | `harness.run_multiclient` | `tests/src/StageHost.java` + `StageClient.java`（los/vis/respawn 模式） |
| 桌面捕获 | `templates/java/stage/StageTurn.java` + `pixels` | Dagger `turn`/`corner`/`mouse`/`lang`/`slowturn`/`highfps` 模式 |
| 证据与发布 | `EvidenceWorkspace` + `release.pin_artifact/stage_screenshots/verify_release` | `tests/run_all.py` 的 12 项验收、`tools/package_alt.py` 的 manifest/32 张截图 |

## 示例 project.json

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

## 典型接入代码

```python
from mindustry_devkit.dda import DDARaycastConfig, oracle_rays, visible_mask
from mindustry_devkit.worst_path import analyze_floor_mask, load_floor_mask, WorstPathOptions

cfg = DDARaycastConfig(fov_deg=100.0, intervals=252, range_tiles=0.0, light_radius_tiles=2.0)
mask = load_floor_mask("map/dist")   # 在 Dagger Arena 项目根目录运行，或改成实际 map/dist 路径
rays = oracle_rays(mask, 20.0, 70.5, 0.0, cfg)
vis = visible_mask(1280, 720, 160.0, 564.0, 3.0, 20.0, 70.5, 0.0, rays["near"], cfg)
print(analyze_floor_mask(mask, WorstPathOptions(angle_step_deg=1.0)))
```

Dagger 具体断言（例如 `fogHole.minNear == LIGHT_R`、CN/EN 按钮矩形、aim line 0.35 格回拉）应写在项目自己的 probe/pixelaudit 适配器中。
