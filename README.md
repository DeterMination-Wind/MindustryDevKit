> **中文** | [English](README.en.md)

# MindustryDevKit - reusable Mindustry real-runtime scaffolding

MindustryDevKit 是从 Dagger Arena 地图制作过程中抽离出来的**通用自造脚手架**，不包含 MlogCli 本体；它只保留外部 MlogCli 的并行验证适配器。目标是让后续的 Mindustry 地图 / 逻辑 / 数据补丁 / Mod 项目能直接复用：

- **真实引擎验证**：官方 Mindustry jar 的 SaveIO 加载、headless 启动、LogicBuild 注入、DataPatch 嵌入、新鲜 JVM 断言报告。
- **多进程真实客户端测试**：host + 多个远程客户端 JVM、场景 TSV、pin/ack 协议、截图与 marker JSON 捕获。
- **像素/截图审计工具箱**：裁切、拼图/联系表、连通域、蒙版膨胀、图像统计、世界↔屏幕坐标换算。
- **精确 DDA 几何**：逐格 tile-grid raycast、可见锥体像素 oracle、光照孔洞、最坏执行指令数估算。
- **证据工程**：logs/raw/audit/montage 目录规范、命令记录、sha256 校验和、results.json、release manifest 引用校验、截图索引打包。
- **Windows 构建脚本与项目模板**：`mindustry-devkit init` 一键生成新项目骨架（模板随 Python 包打包，pip 安装后也可用）。

## 目录

```text
MindustryDevKit/
  src/mindustry_devkit/          Python 工具箱（标准库 + 可选 numpy/Pillow/scipy）
    evidence.py              证据目录、run/日志、commands、checksums、results
    harness.py               javac 编译、场景 TSV、进程管理、MultiClientRunner
    mlog_verify.py           外部 MlogCli 并行 verify 适配器
    dda.py                   精确 DDA raycast + 可见性 polygon + light hole
    worst_path.py            基于 DDA 最坏格数与可配置 overhead 的执行指令预算估算
    pixels.py                图像统计、裁切、连通域、蒙版、联系表
    release.py               artifact pin、截图索引、manifest 引用校验
    cli.py                   命令行入口 `python -m mindustry_devkit`
    templates/project/       `mindustry-devkit init` 使用的项目模板（package data）
  java/src/mindustrydevkit/      通用 Java 脚手架（编译验证通过）
    GameBootstrap.java       headless 官方引擎 bootstrap
    Json.java / Args.java    零依赖 JSON 与参数解析
    MapInspector.java        通用 .msav 加载/规则/方块/Core/处理器检查
    LogicInjector.java       通用 manifest→mlog 注入 + memory-cell 链接 + patch 嵌入
    ProbeBase.java           断言/报告基类 + tickAllLogic/findProcessorByTag
    ProbeExample.java        可直接运行的最小 headless probe 示例
  java/build.ps1             编译 Java 脚手架
  templates/java/            多客户端/桌面捕获/开火阶段的可改造参考实现
  docs/                      架构、工作流、适配器、环境准备（setup.md）、从 Dagger Arena 迁移说明
  tests/                     Python 单元测试
  examples/dagger_arena_adapter/  Dagger Arena 适配映射、示例 project.json 与 DDA 冒烟脚本
```

## 首次使用 / AI agent 环境准备（重要）

本仓库**不包含 MlogCli 和游戏 jar**。AI 在使用这套工具前应先：

1. 确认 Java 17+，并获取官方 `Mindustry.jar`（Mindustry 8 build 160.x），配置 `MINDUSTRY_JAR`。
2. 下载或构建外部 **MlogCli**（<https://github.com/DeterMination-Wind/MlogCli>），执行：
   ```powershell
   $env:MLOG_CLI = "C:\path\to\MlogCli\bin\mlog.cmd"
   & $env:MLOG_CLI config --game-jar "$env:MINDUSTRY_JAR" --declare vanilla
   & $env:MLOG_CLI probe
   ```
   `--declare vanilla` 用于声明未识别客户端兼容性；不声明时 MlogCli 可能以 `game.declaration` 报错，`verify-mlog` 即使显式传 `--game-jar` 也无法绕过。配置会保存到 `~/.mlogcli/config.yaml`。
3. 模板 `project.json` 已包含 `${MLOG_CLI}` 占位符，设置 `MLOG_CLI` 环境变量即可展开；也可以直接在 `project.json` 中填写实际路径。
4. 用 `python -m mindustry_devkit verify-mlog --project project.json ...` 验证（详见 [`docs/setup.md`](docs/setup.md) 的 AI 自检清单）。

## 快速开始（源码 checkout）

> 脚手架不假定游戏或 MlogCli 的安装位置。以下命令用 `$Repo` 表示本仓库目录、`$GameJar` 表示官方
> `Mindustry.jar`。也可以先设置 `MINDUSTRY_JAR`、`JAVA_HOME`、`MLOG_CLI` 环境变量，`project.json` 模板会直接读取它们。

```powershell
# 0) 在 MindustryDevKit 仓库根目录执行
$Repo = (Get-Location).Path
$GameJar = $env:MINDUSTRY_JAR
$env:PYTHONPATH = Join-Path $Repo "src"

# 1) 生成项目骨架（只生成 project.json / docs / AGENTS / scripts；不含地图与逻辑）
python -m mindustry_devkit init .\MyNewMap --name MyNewMap
Set-Location .\MyNewMap

# 2) 编译 DevKit 的通用 Java 脚手架
powershell -ExecutionPolicy Bypass -File (Join-Path $Repo "java\build.ps1")

# 3-6) 以下命令作用于已有地图/逻辑的项目；需先按 docs/workflow.md 生成
#      map\dist\base.msav、map\dist\manifest.json、map\dist\floor_mask.txt 与 logic\mlog\
$ScaffoldClasses = Join-Path $Repo "java\build\classes"

# 3) 检查任意 .msav
java "-Dfile.encoding=UTF-8" -cp "$ScaffoldClasses;$GameJar" `
  mindustrydevkit.MapInspector --map .\map\dist\base.msav --out .\reports\inspect.json

# 4) 最小 headless probe
java "-Dfile.encoding=UTF-8" -cp "$ScaffoldClasses;$GameJar" `
  mindustrydevkit.ProbeExample --map .\map\dist\base.msav --out .\reports\probe.json

# 5) 并行 MlogCli 验证（使用外部 MlogCli 与 project.json 里的路径配置）
python -m mindustry_devkit verify-mlog --project project.json `
  --manifest .\map\dist\manifest.json --mlog-dir .\logic\mlog `
  --verify-dir .\reports\verify --report .\reports\verify.json

# 6) 最坏执行指令数估算
python -m mindustry_devkit worst-path --floor-mask .\map\dist\floor_mask.txt --out .\reports\worst_path.json
```

不依赖游戏 jar 的最小 Python 冒烟示例：

```powershell
python (Join-Path $Repo "examples\dagger_arena_adapter\smoke_demo.py")
```

## Python 使用示例

```python
from pathlib import Path
from mindustry_devkit.config import ProjectConfig
from mindustry_devkit.evidence import EvidenceWorkspace, java_cmd
from mindustry_devkit.release import verify_release

project = ProjectConfig.load("project.json")
game_jar = project.game_jar  # 来自 project.json 或 MINDUSTRY_JAR
assert game_jar and game_jar.exists(), "set MINDUSTRY_JAR or fill project.json gameJar"

ws = EvidenceWorkspace(Path("my_project"), "evidence")
classpath = [str(Path("java/classes")), str(game_jar)]
rc, log = ws.run(java_cmd("mindustrydevkit.ProbeExample", classpath, ["--map", "map/dist/base.msav"]),
                 log_name="probe.log", timeout=120)
ws.write_results({"schema": "my-acceptance/1", "probeExit": rc})
ws.write_checksums()
print(verify_release(".", "release/manifest.json", "tests/evidence/checksums.sha256"))
```

## 环境变量

| 变量 | 用途 |
|---|---|
| `MINDUSTRY_JAR` | 官方 `Mindustry.jar` 路径；模板 `project.json` 直接读取 `${MINDUSTRY_JAR}` |
| `MINDUSTRY_GAME_JAR` | `build.ps1` / `ProjectConfig.game_jar` 的兼容回退；模板 `project.json` 不会直接展开它 |
| `JAVA_HOME` | JDK 路径（`java/build.ps1`、`find_java`、`verify-mlog` 自动解析 `java`；也可在 `project.json` 写 `javaHome`） |
| `MLOG_CLI` | 外部 `MlogCli` 的 `mlog.cmd` 或 `MlogCli.jar` 路径 |
| `MINDUSTRY_DEVKIT_HOME` | 源码 checkout 根目录（从其它目录运行或显式覆盖 `init` 模板定位时使用；正常安装后自动使用包内模板） |
| `MINDUSTRY_DEVKIT_FONT` / `MINDUSTRY_DEVKIT_FONT_BOLD` | 生成联系表/拼图时使用的字体文件覆盖 |

## 从源码安装 / 打包

```powershell
python -m pip install -e .
# 或构建 wheel 后安装
python -m pip wheel --no-deps --no-build-isolation -w wheelhouse .
```

安装后可直接运行 `mindustry-devkit init ...`，模板已作为 package data 打包。

## 测试

```powershell
$env:PYTHONPATH = "$PWD\src"
python -m unittest discover -s tests -v
```

## 设计边界

- **不包含 MlogCli 本体**：`mlog_verify.py` 只调用外部 `MlogCli.jar` / `mlog.cmd`。
- **不绑定 Dagger Arena**：`dda.py` / `pixels.py` / `evidence.py` / `release.py` 对项目名、地图尺寸、间隔数、marker ID 均无硬编码。
- **项目专属适配器**留在各自项目里：例如 Dagger Arena 的 fog/HUD marker ID、CN/EN 按钮矩形、具体武器 DataPatch 断言等，见 `examples/dagger_arena_adapter/`。
- **真实运行时优先**：`MapInspector` / `LogicInjector` / `ProbeBase` 直接使用官方 `SaveIO` 与 `LogicBuild`，不是模拟器。
- **版本边界**：Java 脚手架针对官方 Mindustry 8 build 160.x（在 160.8 上验证）编译；升级游戏版本后需重新编译并跑 probe。`templates/java/stage/` 是从 Dagger Arena 适配的参考实现，marker ID/场景常量需按项目替换。
- **像素依赖**：核心 `pixels` 函数需要 `numpy + Pillow`；`connected_components` / `dilate_mask` / `erode_mask` 优先使用 SciPy，未安装时使用内置 NumPy 回退实现（不再静默返回错误结果）。

## License

本仓库代码采用 **MIT License**，见 [`LICENSE`](LICENSE)。外部依赖不随本仓库分发：MlogCli 为 GPL-3.0，Mindustry 游戏及其 jar 遵循其各自许可；本项目仅以独立进程/类路径方式调用用户自行获取的官方或外部工具。
