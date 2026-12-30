> **中文** | [English](en/setup.md)

# 环境准备：MlogCli 与游戏文件路径

MindustryDevKit **不捆绑 MlogCli，也不捆绑 Mindustry 游戏 jar**。首次使用这套工具（尤其是 AI agent 执行任务）时，请先按本文准备外部依赖并配置路径。不要在源码、模板或提交的文档里写死本机路径；统一使用环境变量或项目 `project.json` 占位符。

## 前置要求

- **Java 17+**：`java -version` 可用，建议设置 `JAVA_HOME`。
- **Python 3.10+**（运行 `mindustry_devkit` Python 工具链）。
- **官方 `Mindustry.jar`**：Mindustry 8 build 160.x（本脚手架在 160.8 上验证）。

## 1. 配置游戏 jar 路径

任选一种方式：

```powershell
# PowerShell（当前会话）
$env:MINDUSTRY_JAR = "C:\path\to\Mindustry.jar"
$env:JAVA_HOME = "C:\Program Files\Java\jdk-17"
```

```bash
# bash / zsh
export MINDUSTRY_JAR=/path/to/Mindustry.jar
export JAVA_HOME=/path/to/jdk-17
```

或者编辑项目的 `project.json`，把 `gameJar` 指向实际路径（模板默认是 `${MINDUSTRY_JAR}`，会自动读取环境变量）。

检查路径存在：

```powershell
Test-Path $env:MINDUSTRY_JAR
```

## 2. 下载 / 准备 MlogCli（外部依赖）

MlogCli 是独立项目，需要单独获取：

- 仓库：<https://github.com/DeterMination-Wind/MlogCli>
- 如果 GitHub Releases 提供发行 zip，下载并解压，确保目录中有 `bin/mlog.cmd`（Linux/macOS 为 `bin/mlog`）和 `lib/MlogCli.jar`。
- 也可以从源码构建：

```powershell
git clone https://github.com/DeterMination-Wind/MlogCli
cd MlogCli
.\gradlew.bat assemble -PmindustryJar="$env:MINDUSTRY_JAR"
```

```bash
git clone https://github.com/DeterMination-Wind/MlogCli
cd MlogCli
./gradlew assemble -PmindustryJar="$MINDUSTRY_JAR"
```

构建产物通常在 `build/app/bin/mlog(.cmd)` 与 `build/distributions/MlogCli-*.zip`。如果开发构建中 `bin` 的上一级 `lib/` 目录下没有 `MlogCli.jar`，请解压发行 zip，或把 `--mlog-cli` 直接指向实际的 `MlogCli.jar`。

### 配置 MlogCli 自己的游戏路径

MlogCli 需要知道 `Mindustry.jar` 才能做原版校验。任选一种：

```powershell
$env:MLOG_CLI = "C:\path\to\MlogCli\bin\mlog.cmd"
# 保存游戏路径并声明客户端兼容性（未识别客户端必须声明；配置保存到 ~/.mlogcli/config.yaml）
& $env:MLOG_CLI config --game-jar "$env:MINDUSTRY_JAR" --declare vanilla
# 检查配置是否生效
& $env:MLOG_CLI probe
```

- 如果 `config` 报 `game.declaration`，加 `--declare vanilla`（官方原版 jar）或 `custom` / `unsure` 后重试。非交互环境可参照 `mlog config --help` 追加 `--non-interactive`。
- 仅设置环境变量 `MINDUSTRY_JAR` 但仍会被声明检查拦截；请先完成 `config ... --declare ...`。
- `verify-mlog` 调用 MlogCli 时会显式传入 `--game-jar`，但**不能绕过声明检查**；仍需要 MlogCli 能识别该 jar 或已在 `~/.mlogcli/config.yaml` 中完成声明。

## 3. 配置 MindustryDevKit 使用 MlogCli

把 `MLOG_CLI` 设为 `mlog.cmd` 或 `MlogCli.jar` 的路径：

```powershell
$env:MLOG_CLI = "C:\path\to\MlogCli\bin\mlog.cmd"
# 或者直接指向 jar
# $env:MLOG_CLI = "C:\path\to\MlogCli\lib\MlogCli.jar"
```

`verify-mlog` 的路径解析优先级：

1. 命令行 `--game-jar` / `--mlog-cli`
2. `--project project.json` 中的 `gameJar` / `mlogCli`（展开 `${VAR}` 环境变量）与 `javaHome`（用于解析 `java`）
3. 环境变量 `MINDUSTRY_JAR` / `MINDUSTRY_GAME_JAR` / `MLOG_CLI` / `JAVA_HOME`
4. 仍缺失时直接报错并提示如何配置（不会猜测路径）

示例（在已配置环境变量或 `project.json` 的项目根目录）：

```powershell
$env:PYTHONPATH = "C:\path\to\MindustryDevKit\src"
python -m mindustry_devkit verify-mlog --project project.json `
  --manifest map\dist\manifest.json --mlog-dir logic\mlog `
  --verify-dir logic\reports\verify --report logic\reports\verify.json
```

默认 `--mlog-target world`；普通逻辑处理器可传 `--mlog-target processor`。

也可以显式传参：

```powershell
python -m mindustry_devkit verify-mlog --manifest map\dist\manifest.json --mlog-dir logic\mlog `
  --game-jar $env:MINDUSTRY_JAR --mlog-cli $env:MLOG_CLI `
  --verify-dir logic\reports\verify --report logic\reports\verify.json
```

## 4. AI agent 执行前自检清单

在开始构建/验证前，AI agent 应先完成并确认：

- [ ] `java -version` 为 17+；`JAVA_HOME` 或 `PATH` 能找到 `java` / `javac`。
- [ ] `MINDUSTRY_JAR` 指向真实存在的官方 `Mindustry.jar`（询问用户或从项目配置读取，不要猜路径）。
- [ ] 已下载/构建外部 MlogCli（仓库：<https://github.com/DeterMination-Wind/MlogCli>），或确认用户已有可用副本。
- [ ] 已执行 `mlog config --game-jar <path> --declare vanilla`（或 `custom`/`unsure`），并用 `mlog probe` 验证；配置保存在 `~/.mlogcli/config.yaml`。
- [ ] `MLOG_CLI` 指向存在的 `mlog.cmd` / `mlog` / `MlogCli.jar`；`verify-mlog --project project.json` 可解析。
- [ ] 未把本机绝对路径写进源码、模板或要提交的文档；只保留环境变量/占位符。
- [ ] 若上述任一项无法确认，先向用户询问路径，不要静默跳过真实运行时验证。
