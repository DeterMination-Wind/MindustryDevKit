> **中文** | [English](README.en.md)

# MindustryDevKit

**MindustryDevKit** 是一套面向 Mindustry 地图、逻辑（mlog）、DataPatch 与 Mod 开发者的**真实运行时开发与验证工具包**。它直接基于官方 `Mindustry.jar` 运行，帮助你告别纯静态猜测，用真实引擎结果、自动化测试与可复核证据交付高质量作品。

## 核心能力

- **真实引擎验证**：直接调用官方 `Mindustry.jar` 的 `SaveIO` 与 `LogicBuild`，支持无头（headless）启动、地图结构检查、逻辑程序注入、DataPatch 嵌入以及独立 JVM 断言报告。
- **多客户端联机测试**：支持在本地同时拉起主机与多个客户端进程，配合场景文件（TSV）、pin/ack 同步协议完成截图与 marker 状态采集。
- **像素与截图审计**：内置图像裁切、联系表拼图（montage）、连通域分析、蒙版膨胀/腐蚀、图像统计以及世界↔屏幕坐标换算。
- **精确 DDA 几何与指令预算**：提供逐格 tile-grid DDA 射线投射、可见锥体像素 oracle、光照孔洞计算与处理器最坏执行指令数估算。
- **自动化证据与发布校验**：内置 `logs`/`raw`/`audit`/`montage` 证据目录管理、命令留痕、SHA-256 校验和、截图索引打包与发布 manifest 完整性核验。
- **一键初始化项目**：通过 `mindustry-devkit init` 快速生成规范的新项目骨架，自带配置模板与构建脚本。

## 环境准备

MindustryDevKit **不自带游戏本体和 MlogCli**，开始使用前请先准备好以下依赖：

1. **基础运行环境**：安装 **Java 17+** 与 **Python 3.10+**，并准备好官方 `Mindustry.jar`（适用于 Mindustry 8 build 160.x，已在 160.8 上验证）。
2. **设置环境变量**（或在项目的 `project.json` 中填写实际路径）：
   ```powershell
   $env:MINDUSTRY_JAR = "C:\path\to\Mindustry.jar"
   $env:JAVA_HOME = "C:\Program Files\Java\jdk-17"
   ```
3. **准备外部 MlogCli**（如需使用 `verify-mlog` 并行校验逻辑）：从 [MlogCli](https://github.com/DeterMination-Wind/MlogCli) 下载发行包或从源码构建，然后配置并验证游戏路径：
   ```powershell
   $env:MLOG_CLI = "C:\path\to\MlogCli\bin\mlog.cmd"
   & $env:MLOG_CLI config --game-jar "$env:MINDUSTRY_JAR" --declare vanilla
   & $env:MLOG_CLI probe
   ```
   > 首次使用 MlogCli 时请务必加上 `--declare vanilla`（若为自定义客户端可选 `custom` 或 `unsure`），配置会保存到 `~/.mlogcli/config.yaml`。未声明时，`verify-mlog` 会因 `game.declaration` 报错。

更详细的配置步骤与常见问题排查，请参阅 [`docs/setup.md`](docs/setup.md)。

## 安装

从源码安装（推荐，安装后可在任意目录直接使用 `mindustry-devkit` 命令）：

```powershell
python -m pip install -e .
```

也可以构建 wheel 后安装：

```powershell
python -m pip wheel --no-deps --no-build-isolation -w wheelhouse .
```

如果你希望直接从源码目录运行而不安装，只需在运行前设置 `PYTHONPATH` 指向本仓库的 `src` 目录即可。

## 快速开始

### 1. 不依赖游戏 jar 体验冒烟示例

想先快速看看 DDA 射线与最坏指令数分析的效果，可以直接运行自带示例：

```powershell
$env:PYTHONPATH = "$PWD\src"
python examples\dagger_arena_adapter\smoke_demo.py
```

### 2. 创建并验证你的项目

以下示例演示如何从仓库根目录初始化新项目、编译 Java 工具并运行基础验证：

```powershell
# 0) 在 MindustryDevKit 仓库根目录设置路径
$Repo = (Get-Location).Path
$GameJar = $env:MINDUSTRY_JAR
$env:PYTHONPATH = Join-Path $Repo "src"

# 1) 生成新项目骨架（包含 project.json、docs、脚本模板）
python -m mindustry_devkit init .\MyNewMap --name MyNewMap
Set-Location .\MyNewMap

# 2) 编译 MindustryDevKit 提供的 Java 工具
powershell -ExecutionPolicy Bypass -File (Join-Path $Repo "java\build.ps1")

# 以下步骤需要你的项目已生成 map\dist\base.msav、manifest.json、floor_mask.txt 与 logic\mlog\
# （完整制作流程见 docs/workflow.md）
$ScaffoldClasses = Join-Path $Repo "java\build\classes"

# 3) 检查 .msav 地图结构（规则、方块、Core、处理器等）
java "-Dfile.encoding=UTF-8" -cp "$ScaffoldClasses;$GameJar" `
  mindustrydevkit.MapInspector --map .\map\dist\base.msav --out .\reports\inspect.json

# 4) 运行最小无头探针验证地图可正常加载
java "-Dfile.encoding=UTF-8" -cp "$ScaffoldClasses;$GameJar" `
  mindustrydevkit.ProbeExample --map .\map\dist\base.msav --out .\reports\probe.json

# 5) 使用外部 MlogCli 并行校验全部 mlog 程序
python -m mindustry_devkit verify-mlog --project project.json `
  --manifest .\map\dist\manifest.json --mlog-dir .\logic\mlog `
  --verify-dir .\reports\verify --report .\reports\verify.json

# 6) 估算处理器最坏执行指令数与帧预算余量
python -m mindustry_devkit worst-path --floor-mask .\map\dist\floor_mask.txt --out .\reports\worst_path.json
```

## Python API 示例

除了命令行，你也可以直接在自己的测试或构建脚本中调用 `mindustry_devkit`：

```python
from pathlib import Path
from mindustry_devkit.config import ProjectConfig
from mindustry_devkit.evidence import EvidenceWorkspace, java_cmd
from mindustry_devkit.release import verify_release

project = ProjectConfig.load("project.json")
game_jar = project.game_jar  # 自动读取 project.json 或 MINDUSTRY_JAR
assert game_jar and game_jar.exists(), "请先设置 MINDUSTRY_JAR 或在 project.json 中配置 gameJar"

ws = EvidenceWorkspace(Path("my_project"), "evidence")
classpath = [str(Path("java/classes")), str(game_jar)]
rc, log = ws.run(
    java_cmd("mindustrydevkit.ProbeExample", classpath, ["--map", "map/dist/base.msav"]),
    log_name="probe.log",
    timeout=120,
)
ws.write_results({"schema": "my-acceptance/1", "probeExit": rc})
ws.write_checksums()
print(verify_release(".", "release/manifest.json", "tests/evidence/checksums.sha256"))
```

## 环境变量参考

| 变量 | 说明 |
|---|---|
| `MINDUSTRY_JAR` | 官方 `Mindustry.jar` 路径；新项目模板中的 `project.json` 会自动读取 `${MINDUSTRY_JAR}` |
| `MINDUSTRY_GAME_JAR` | `build.ps1` 与 `ProjectConfig.game_jar` 的兼容备用变量（模板 `project.json` 不会直接展开它） |
| `JAVA_HOME` | JDK 安装路径，用于定位 `java` / `javac`（也可在 `project.json` 中填写 `javaHome`） |
| `MLOG_CLI` | 外部 `MlogCli` 的 `mlog.cmd` / `mlog` 或 `MlogCli.jar` 路径 |
| `MINDUSTRY_DEVKIT_HOME` | 从源码运行或需要手动指定模板目录时，指向本仓库根目录 |
| `MINDUSTRY_DEVKIT_FONT` / `MINDUSTRY_DEVKIT_FONT_BOLD` | 自定义生成联系表/拼图时使用的字体文件 |

## 目录结构与文档导航

```text
MindustryDevKit/
  src/mindustry_devkit/          Python 工具箱与 CLI（evidence / harness / mlog_verify / dda / worst_path / pixels / release）
  java/src/mindustrydevkit/      通用 Java 工具（GameBootstrap / MapInspector / LogicInjector / ProbeBase / ProbeExample）
  java/build.ps1                 Java 工具编译脚本
  templates/java/                多客户端联机、桌面捕获与武器测试的参考模板
  examples/dagger_arena_adapter/ 真实项目接入示例、project.json 示例与 DDA 冒烟脚本
  docs/                          完整文档（英文版位于 docs/en/）
  tests/                         Python 单元测试
```

推荐按以下顺序阅读文档：

- [环境准备指南（`docs/setup.md`）](docs/setup.md) — 配置 Java、`Mindustry.jar` 与外部 MlogCli
- [推荐开发工作流（`docs/workflow.md`）](docs/workflow.md) — 从项目初始化到发布校验的完整流程与 CLI 速查
- [架构说明（`docs/architecture.md`）](docs/architecture.md) — Python / Java 各模块职责与证据流水线
- [适配器指南（`docs/adapters.md`）](docs/adapters.md) — 了解哪些能力开箱即用、哪些应按项目自定义
- [参考模板说明（`templates/java/README.md`）](templates/java/README.md) — 如何改造多客户端与桌面截图测试模板
- [实战接入示例（`examples/dagger_arena_adapter/README.md`）](examples/dagger_arena_adapter/README.md) 与 [迁移映射（`docs/migration-from-dagger-arena.md`）](docs/migration-from-dagger-arena.md)

## 测试与兼容性说明

运行内置单元测试：

```powershell
$env:PYTHONPATH = "$PWD\src"
python -m unittest discover -s tests -v
```

- **游戏版本**：Java 工具针对官方 **Mindustry 8 build 160.x**（在 160.8 上验证）编写；升级游戏版本后请重新运行 `java/build.ps1` 并用探针确认兼容性。
- **可选依赖**：大多数 Python 模块仅依赖标准库；使用 `pixels` 图像审计功能需要安装 `numpy` 与 `Pillow`（连通域/膨胀/腐蚀在安装 `scipy` 时会自动加速，未安装时使用内置 NumPy 实现）。
- **外部工具**：MlogCli 需自行获取并配置，本工具包仅通过命令行调用它。

## 许可证

本仓库代码基于 **MIT License** 开源，详见 [`LICENSE`](LICENSE)。外部工具不随本仓库分发：MlogCli 采用 GPL-3.0 协议，Mindustry 游戏及其 jar 遵循其各自许可。
