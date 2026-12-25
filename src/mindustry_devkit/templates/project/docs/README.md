# {{PROJECT_NAME}} - Documentation

> 模板占位：完成构建后替换为真实产物、字节数与 SHA-256。

## 最终产物

| Artifact | Path | Bytes | SHA-256 |
|---|---|---:|---|
| Playable map | `release/<map>.msav` | TBD | TBD |

## 架构摘要

- 地图：`map/`（尺寸、对称性、走廊、Core/队伍、vault）。
- 逻辑：`logic/`（处理器数量、IPT、静态指令、共享 wait、memory-cell 配置）。
- 验证：`tests/evidence/`（原始 PNG、日志、审计 JSON、checksums）。
- 发布：`release/manifest.json` 必须与候选产物、证据 checksums、文档哈希一致。
