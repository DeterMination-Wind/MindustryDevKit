# AGENTS.md - {{PROJECT_NAME}}

## AI 使用前必读：准备 MlogCli 与游戏路径

MindustryDevKit 不包含 MlogCli 与 Mindustry 游戏 jar。开始构建/验证前先完成：

1. 配置 `MINDUSTRY_JAR` 指向官方 `Mindustry.jar`（Mindustry 8 build 160.x），确认 Java 17+（`JAVA_HOME` 或 `PATH`）。
2. 下载或构建外部 MlogCli：<https://github.com/DeterMination-Wind/MlogCli>，设置 `MLOG_CLI` 指向 `bin/mlog.cmd`（或 `MlogCli.jar`），然后执行：
   ```powershell
   $env:MLOG_CLI = "C:\path\to\MlogCli\bin\mlog.cmd"
   & $env:MLOG_CLI config --game-jar "$env:MINDUSTRY_JAR" --declare vanilla
   & $env:MLOG_CLI probe
   ```
   未声明兼容性时 MlogCli 可能报 `game.declaration`；`--declare vanilla|custom|unsure` 的配置保存在 `~/.mlogcli/config.yaml`。
3. `project.json` 默认用 `${MINDUSTRY_JAR}` / `${MLOG_CLI}` / `${JAVA_HOME}`，设置好环境变量或直接修改 `project.json`。
4. 路径无法确认时先询问用户，不要猜测或写死本机路径；详见 MindustryDevKit `docs/setup.md`。

## 项目定位

基于 MindustryDevKit 脚手架的 Mindustry 地图/逻辑/数据补丁项目。以官方 Mindustry jar 的真实 SaveIO / LogicBuild / 客户端运行时为准，不以静态模拟替代运行验证。

## 目录约定

- `map/`：基础地图、`floor_mask.txt`、`manifest.json`、`validation.json`。
- `logic/`：mlog 生成器、`config/`、data patch、`reports/`。
- `java/src/`：项目专属 Java 注入器/验证器源码（由 `scripts/build-java.ps1` 编译到 `java/build/classes`）。
- `tests/`：真实运行时 harness；`tests/evidence/` 存放原始日志/截图/审计与 checksums。
- `release/`：最终 `.msav`、`manifest.json`、截图索引；必须与候选产物字节一致。
- `docs/`：README、ACCEPTANCE、精度/预算说明；不要保留过时哈希与旧架构描述。

## 构建与验证

- Java: `powershell -ExecutionPolicy Bypass -File scripts\build-java.ps1`（需要设置 `MINDUSTRY_JAR` 或传 `-GameJar`；JDK 从 `JAVA_HOME` 或 `PATH` 解析）。
- MlogCli 是外部依赖，不随脚手架分发；完成 `mlog config --declare` 并设置 `MLOG_CLI` 后可用 `python -m mindustry_devkit verify-mlog --project project.json` 并行验证。
- 像素/证据/manifest 校验优先复用 `mindustry_devkit` 包。

## 质量门槛

1. 每个新增功能都要有真实运行证据 + 截图/日志。
2. 证据目录生成 `checksums.sha256` 并全部校验通过。
3. release manifest 中每个 `path/bytes/sha256` 引用可复核（`python -m mindustry_devkit verify-release`）。
4. 任何被推翻的旧 hash / 旧架构文档必须标记 historical 或移出当前文档路径。
