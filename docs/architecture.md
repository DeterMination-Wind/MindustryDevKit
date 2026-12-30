> **中文** | [English](en/architecture.md)

# 架构

MindustryDevKit 分三层：**Python 工具箱**、**Java 通用运行时脚手架**、**项目适配器**。

```text
             ┌────────────────────── 项目适配器（各项目自己维护） ──────────────────────┐
             │ map generator / marker IDs / HUD & fog 断言 / 武器 DataPatch 断言 / ... │
             └───────────────┬───────────────────────────────┬──────────────────────────┘
                             │                               │
        ┌────────────────────▼──────────────┐      ┌────────────▼─────────────────────────────┐
        │ Python: mindustry_devkit          │      │ Java: mindustrydevkit (官方 jar)         │
        │ evidence / harness / release      │      │ GameBootstrap / MapInspector             │
        │ mlog_verify / dda / worst_path    │      │ LogicInjector / ProbeBase / ProbeExample │
        │ pixels                            │      │ StageHost/Client/Turn 参考模板            │
        └───────────────────────────────────┘      └──────────────────────────────────────────┘
```

## Python 模块职责

| 模块 | 作用 | 是否依赖外部库 |
|---|---|---|
| `evidence` | `EvidenceWorkspace`：logs/raw/audit/montage、`run()` 记录命令与日志、`results.json`、`checksums.sha256`、sha256/meta | 仅标准库 |
| `harness` | `compile_java`、`scenario_tsv`、`launch`/`stop_processes`、`wait_for_log`、`run_multiclient`、日志 kv 解析 | 仅标准库 |
| `mlog_verify` | 读取 manifest 处理器 tag，多线程调用外部 `MlogCli.jar verify`，合并 JSON 报告（支持 `target=processor|world`；空列表默认拒绝） | 外部 MlogCli（不内置） |
| `dda` | 精确 tile-grid DDA（Amanatides-Woo）、射线/多边形 oracle、光照孔洞、最坏格数扫描 | numpy 可选 |
| `worst_path` | 基于 DDA 扫描估算每处理器最坏执行指令数并对比帧预算 | numpy 可选 |
| `pixels` | 图像统计、裁切、连通域、蒙版膨胀/腐蚀、world↔screen、带标签 MONTAGE | numpy + Pillow；连通域/膨胀/腐蚀优先 scipy，缺失时 NumPy 回退 |
| `release` | artifact pin、截图索引生成、manifest 所有 `{path,bytes,sha256}` 引用校验、checksums 校验（空 manifest/checksums 默认拒绝） | 仅标准库 |
| `config` | JSON/HJSON-ish 项目配置加载、路径解析 | 仅标准库 |

## Java 模块职责

- `GameBootstrap`：无窗口初始化官方 Mindustry 160.x headless 环境（Mock app/platform、content init、Unsafe control stub），并提供 `readDrawLayer` 等反射辅助。
- `MapInspector`：真实 SaveIO 加载 `.msav`，输出 dimensions/rules/patches/block histogram/cores/processors/memoryCells JSON。
- `LogicInjector`：按 manifest 的处理器列表注入 `<tag>.mlog`，统一链接到 memory-cell（默认 `cell1`；`--no-link` 可禁用，缺失链接目标默认报错），设置 IPT，嵌入单个 DataPatch，SaveIO 写回并立刻重载校验数量、代码和链接一致性；空 manifest 默认拒绝（`--allow-empty` 可显式允许）。
- `ProbeBase` / `ProbeExample`：断言收集 + JSON 报告 envelope；`tickAllLogic` 以固定 delta=1 tick 全部 LogicBuild；`findProcessorByTag`；可直接运行的 probe 示例。
- `Json` / `Args`：零依赖 JSON 序列化与 `--key value` 参数解析。

## 证据与发布流

1. 运行命令 → `EvidenceWorkspace.run()` 写 `logs/<name>.log` 并记录 `commands.txt`。
2. 原始截图/JSON → `evidence/raw/`；派生审计 → `evidence/audit/`；标签拼图 → `evidence/montage/`。
3. `write_results()` 写 `results.json`；`write_checksums()` 写 `checksums.sha256`；`verify_checksums()` 复核。
4. `release.pin_artifact()` 复制候选产物并写 `.sha256`。
5. `release.stage_screenshots()` 生成发布截图目录与 `README.md` 索引。
6. `release.verify_release()` 递归校验 manifest 中所有 `path/bytes/sha256` 引用 + checksums。
