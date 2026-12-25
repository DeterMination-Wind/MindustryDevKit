# {{PROJECT_NAME}}

由 MindustryDevKit 脚手架生成的项目。建议目录：

```text
{{PROJECT_NAME}}/
  project.json           机器可读的项目配置
  docs/README.md         项目说明与发布 pin
  docs/ACCEPTANCE.md     验收矩阵
  map/                   地图生成/基础地图/manifest/validation/floor_mask
  logic/                 mlog 生成器、config、data patch 与生成物
  tests/                 真实运行时 harness 与截图证据
  release/               最终发布 .msav、manifest、截图
  java/                  项目专属 Java 工具（可选；源码放 java/src）
```

## 起步

> **AI / 首次使用提示**：MindustryDevKit 不捆绑 MlogCli 和游戏 jar。请先下载或构建外部 MlogCli（<https://github.com/DeterMination-Wind/MlogCli>），用 `mlog config --game-jar <Mindustry.jar> --declare vanilla` 配置并声明游戏路径，执行 `mlog probe` 自检，并设置 `MINDUSTRY_JAR`、`JAVA_HOME`、`MLOG_CLI`。完整步骤与自检清单见 MindustryDevKit 的 `docs/setup.md`。

1. 设置环境变量（`project.json` 默认引用 `${MINDUSTRY_JAR}`、`${JAVA_HOME}`、`${MLOG_CLI}`）：
   ```powershell
   $env:MINDUSTRY_JAR = "C:\path\to\Mindustry.jar"
   $env:JAVA_HOME = "C:\Program Files\Java\jdk-17"
   ```

   MlogCli 准备示例（外部依赖，不在本项目中）：
   ```powershell
   git clone https://github.com/DeterMination-Wind/MlogCli
   Set-Location MlogCli
   .\gradlew.bat assemble -PmindustryJar="$env:MINDUSTRY_JAR"
   $env:MLOG_CLI = (Resolve-Path .\build\app\bin\mlog.cmd).Path   # 或发行 zip 解压后的 bin\mlog.cmd
   & $env:MLOG_CLI config --game-jar "$env:MINDUSTRY_JAR" --declare vanilla
   & $env:MLOG_CLI probe
   ```
   若 `config` 报 `game.declaration`，请使用 `--declare vanilla|custom|unsure`（配置保存在 `~/.mlogcli/config.yaml`）。也可以直接编辑 `project.json` 把占位符替换为本机路径；未解析的占位符会返回 `None` 而不是猜测路径。
2. 使用 MindustryDevKit 的 Java 基础类：
   - `mindustrydevkit.MapInspector` 检查 `.msav`
   - `mindustrydevkit.LogicInjector` 注入 mlog / 链接 memory cell / 嵌入 DataPatch
   - `mindustrydevkit.ProbeBase` + `ProbeExample` 写新的 fresh-JVM 验证器
3. 使用 `mindustry_devkit` Python 工具箱：
   - `EvidenceWorkspace` 管理 logs/raw/audit/montage、commands、checksums、results
   - `verify-mlog` 并行验证全部处理器（需要外部 MlogCli；`--mlog-target processor|world`）
   - `verify-release` 校验 manifest 所有 path/bytes/sha256 引用与证据 checksums
   - `worst-path` 估算最坏执行指令数
   - `montage` 生成带标签的联系表

## 最小验收标准

- 每个功能都有真实引擎运行证据（非纯静态检查）。
- 所有截图保留原始 PNG；派生拼图必须明确标注 MONTAGE。
- 最终发布 map 与候选 map 字节一致，manifest/checksums 可复核。
