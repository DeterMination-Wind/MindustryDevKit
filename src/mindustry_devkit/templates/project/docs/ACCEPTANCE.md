# {{PROJECT_NAME}} - Acceptance Matrix

| # | Requirement | Implementation | Runtime evidence |
|---:|---|---|---|
| 1 | 地图可在官方 Mindustry jar 通过 SaveIO 加载 | `map/` + `logic/` | `mindustrydevkit.MapInspector` / `ProbeExample` 报告 |
| 2 | 逻辑程序注入、内存单元链接、DataPatch 生效 | `logic/` | fresh-JVM probe + MlogCli verify |
| 3 | 玩家/客户端/截图证据 | `tests/` harness | raw PNG + JSON + montage + checksums |
| 4 | 发布可复核 | `release/` | `python -m mindustry_devkit verify-release` |

> 按项目实际功能增删行，禁止保留已失效的旧哈希或旧架构描述。
