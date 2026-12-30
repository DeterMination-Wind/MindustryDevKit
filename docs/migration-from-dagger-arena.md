> **中文** | [English](en/migration-from-dagger-arena.md)

# 从 Dagger Arena 迁移映射

MindustryDevKit 的代码来源是 Dagger Arena（独立的 `<workspace>/dagger_arena` checkout，按实际路径替换）的最终制作过程。下表说明每个自造件去了哪里、哪些被通用化。

| Dagger Arena 文件 / 能力 | MindustryDevKit 位置 | 处理方式 |
|---|---|---|
| `logic/java/src/arena/Json.java` | `java/src/mindustrydevkit/Json.java` | 改包名，保留零依赖 JSON 序列化 |
| `logic/java/src/arena/Headless.java` | `java/src/mindustrydevkit/GameBootstrap.java` | 通用 headless bootstrap + 反射辅助 |
| `logic/java/src/arena/LogicBuilder.java` | `java/src/mindustrydevkit/LogicInjector.java` | 参数化 manifest key/tag key/link/IPT/patch，不再硬编码 254/`cell1` |
| `logic/java/src/arena/EngineVerify.java` | `java/src/mindustrydevkit/ProbeBase.java` + `ProbeExample.java` | 抽出断言 envelope/tick/find helper；武器/LoS 具体断言留给项目 probe |
| `tests/src/ArenaInspect.java` | `java/src/mindustrydevkit/MapInspector.java` | 通用地图检查（dimensions/rules/patches/blocks/cores/processors/memoryCells） |
| `logic/gen_programs.py` 的精确 DDA + 光洞 + worst-path 分析 | `src/mindustry_devkit/dda.py`、`worst_path.py` | 抽象成配置化 DDA / visibility mask / 扫描器；生成器本身留给项目 |
| `logic/verify_mlog_parallel.py` | `src/mindustry_devkit/mlog_verify.py` | 参数化 manifest key/tag key/MlogCli 路径；不携带 MlogCli 本体 |
| `logic/analyze_worst_path.py` | `src/mindustry_devkit/worst_path.py` | 通用配置：每射线开销、每处理器开销、指令/格、帧预算 |
| `tests/pixelaudit.py` 的通用图像函数 | `src/mindustry_devkit/pixels.py` | 抽出裁切/拼图/连通域/蒙版/统计/坐标换算/tag 剥离 |
| `tests/run_all.py` 的目录/日志/校验/自由端口/多进程 | `src/mindustry_devkit/evidence.py`、`harness.py` | 抽成 `EvidenceWorkspace` / `compile_java` / `run_multiclient` |
| `tools/package_alt.py` 的 pin/截图索引/manifest | `src/mindustry_devkit/release.py` | 通用 pin_artifact/stage_screenshots/verify_release |
| `tests/src/StageHost.java`、`StageClient.java` | `templates/java/stage/` | 保留为已验证的多客户端参考模板；项目按需改场景模式/日志字段 |
| `tests/src/StageTurn.java`、`StageFire.java` | `templates/java/stage/` | 保留为桌面捕获/高帧率/开火阶段参考模板（Dagger marker 常量需替换） |
| MlogCli | 不包含 | `mlog_verify.py` 仅调用外部 `MlogCli.jar` / `mlog.cmd` |

## Dagger Arena 仍然专属、未放入脚手架的内容

- `MapForge.java` / `Verify.java`（80x80 D4 迷宫、8 bay、vault 具体几何）
- `gen_programs.py`（Dagger 雾/HUD 具体 mlog 代码、CN/EN 文案、config cell 约定）
- `pixelaudit.py` 的 Dagger LoS oracle/HUD marker mask/ring 审计
- `run_all.py` 的 Dagger 12 项验收标准与 montage 具体分镜
- Dagger 的 `package_alt.py` 具体 manifest 字段与截图清单

这些作为 `examples/dagger_arena_adapter/` 的参考路径记录，后续同类项目可复制并按需改写。
