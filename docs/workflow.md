> **中文** | [English](en/workflow.md)

# 工作流（推荐顺序）

## 0. 环境准备（首次 / AI agent 必做）

MindustryDevKit 不内置 MlogCli 与游戏 jar：

1. 配置 `MINDUSTRY_JAR` 指向官方 Mindustry 8 build 160.x 的 `Mindustry.jar`，确认 `JAVA_HOME` / `java` 为 17+。
2. 下载或构建外部 MlogCli：<https://github.com/DeterMination-Wind/MlogCli>，然后声明兼容性并验证：
   ```powershell
   $env:MLOG_CLI = "C:\path\to\MlogCli\bin\mlog.cmd"
   & $env:MLOG_CLI config --game-jar "$env:MINDUSTRY_JAR" --declare vanilla
   & $env:MLOG_CLI probe
   ```
   若遇到 `game.declaration`，按 MlogCli 提示选择 `--declare vanilla|custom|unsure`；配置保存在 `~/.mlogcli/config.yaml`。非交互环境可参照 `mlog config --help` 追加 `--non-interactive`。
3. 设置 `MLOG_CLI` 指向 `bin/mlog.cmd`（或 `MlogCli.jar`）；`project.json` 默认使用 `${MLOG_CLI}`。
4. 完整说明与 AI 自检清单见 [`setup.md`](setup.md)。

## 1. 初始化项目

```powershell
$Repo = (Get-Location).Path   # MindustryDevKit 仓库根目录（或已 pip 安装时直接使用 mindustry-devkit）
$env:PYTHONPATH = Join-Path $Repo "src"
python -m mindustry_devkit init .\MyMap --name MyMap
Set-Location .\MyMap
```

模板包含 `project.json`、`docs/`、`AGENTS.md`、`scripts/build-java.ps1`，不包含地图与逻辑文件，需要按下面步骤生成。`project.json` 默认引用 `${MINDUSTRY_JAR}`、`${JAVA_HOME}`、`${MLOG_CLI}`，无需写死本机路径；也可以改写为相对路径。

## 2. 地图基座

- 用项目自己的地图生成器（例如 `MapForge` 风格脚本）生成 base `.msav`，同时输出：
  - `map/dist/manifest.json`：处理器 tag、坐标、memory-cell 位置、地图尺寸
  - `map/dist/floor_mask.txt` / `corridor_mask.txt`
  - `validation.json`
- 用 `MapInspector` 复核：

```powershell
$DevKit = "C:\path\to\MindustryDevKit"   # 或已设置 MINDUSTRY_DEVKIT_HOME 时填 $env:MINDUSTRY_DEVKIT_HOME
$GameJar = $env:MINDUSTRY_JAR
$ScaffoldClasses = Join-Path $DevKit "java\build\classes"   # 先在 DevKit 运行 java\build.ps1
java "-Dfile.encoding=UTF-8" -cp "$ScaffoldClasses;$GameJar" `
  mindustrydevkit.MapInspector --map map\dist\base.msav --out reports\inspect_base.json
```

## 3. 逻辑生成与注入

- 生成 mlog 文件到 `logic/mlog/<tag>.mlog`（tag 与 manifest 一致）。
- 用 `LogicInjector` 注入并写候选地图（`--patch` 可选；只有存在 DataPatch 文件时才传）：

```powershell
java "-Dfile.encoding=UTF-8" -cp "$ScaffoldClasses;$GameJar" `
  mindustrydevkit.LogicInjector --base map\dist\base.msav --manifest map\dist\manifest.json `
  --mlog-dir logic\mlog --out logic\dist\candidate.msav `
  --report logic\reports\build.json
# 如项目有 DataPatch，追加：--patch logic\dist\patch.json --patch-name my_patch.json
```

默认从 `vault.memoryCell` 读取链接目标（可用 `--memory-cell-key` 改键名，或 `--link-x/--link-y/--link-name` 覆盖；`--no-link` 禁用）。未找到链接目标或 manifest 为空时默认报错（空 manifest 需显式 `--allow-empty`）。

## 4. 静态/并行验证（外部 MlogCli）

先在 DevKit 中编译脚手架（`powershell -ExecutionPolicy Bypass -File java\build.ps1`），然后：

```powershell
python -m mindustry_devkit verify-mlog --project project.json --manifest map\dist\manifest.json `
  --mlog-dir logic\mlog --verify-dir logic\reports\verify --report logic\reports\verify.json --workers 8
```

- 默认使用 `--mlog-target world`（适配 world processor）；普通逻辑处理器可传 `--mlog-target processor`。
- 也可显式传 `--game-jar $env:MINDUSTRY_JAR --mlog-cli $env:MLOG_CLI`。
- `--processors-key` / `--tag-key` 可适配不同 manifest 结构；空处理器列表默认报错（可用 `--allow-empty` 显式允许）。
- 路径缺失或 MlogCli 未声明兼容性时请按 [`setup.md`](setup.md) 配置（`mlog config --game-jar ... --declare vanilla`）。

## 5. 真实运行时 probe

- 继承 `ProbeBase`（或复制 `ProbeExample`）写项目专属 fresh-JVM 验证器：
  - `GameBootstrap.bootstrap()`（`ProbeBase.loadMap()` 在未初始化时会自动调用一次）
  - `SaveIO.load(...)` / `ProbeBase.loadMap()`
  - `check(pass, name, detail)` 收集断言
  - `tickAllLogic(n)` 驱动 LogicBuild
  - `finish(candidate, out)` 输出 `mindustrydevkit.probe/1` 报告
- 多客户端场景可复制 `templates/java/stage/StageHost.java`、`StageClient.java` 修改场景模式与 marker 序列化；Python 侧用 `harness.run_multiclient()` 启动 host + clients。
- 桌面帧捕获/高帧率一致性可参考 `templates/java/stage/StageTurn.java`，把 fog/marker 专用逻辑替换成项目自己的 marker 组。

## 6. 截图审计与证据

```python
from pathlib import Path
from mindustry_devkit.evidence import EvidenceWorkspace
from mindustry_devkit.pixels import make_contact_sheet, image_stats

ws = EvidenceWorkspace(Path.cwd(), "tests/evidence")
ws.clean_outputs()
# ws.run([...], log_name="hero_host.log")
ws.write_results({"schema": "my-acceptance/1", "allPass": True})
ws.write_checksums()
print(ws.verify_checksums())
```

- 原始截图放 `raw/`，不要覆盖或编辑。
- 派生拼图用 `make_contact_sheet` 写入 `montage/*_MONTAGE.png` 并在图中标注 MONTAGE。
- 像素审计可用 `pixels.connected_components`、`pixels.dilate_mask`、`pixels.image_stats`；DDA 几何用 `dda.oracle_rays` / `dda.visible_mask`。

## 7. 发布打包与复核

```python
from pathlib import Path
from mindustry_devkit.evidence import sha256_file
from mindustry_devkit.release import pin_artifact, stage_screenshots, verify_release, write_manifest

pin_artifact("logic/dist/candidate.msav", "release/map.msav", "release/map.msav.sha256")
items = [
    ("01_hero.png", "tests/evidence/raw/hero.png", "raw_capture", "hero frame"),
]
files = stage_screenshots(items, "release/screenshots", root=".",
                          index_path="release/screenshots/README.md")
idx = Path("release/screenshots/README.md")
manifest = {
    "schema": "my-project.release/1",
    "artifact": {"path": "release/map.msav", "bytes": Path("release/map.msav").stat().st_size,
                 "sha256": sha256_file("release/map.msav")},
    "index": {"path": "release/screenshots/README.md", "bytes": idx.stat().st_size,
              "sha256": sha256_file(idx)},
    "screenshots": files,
}
write_manifest("release/manifest.json", manifest)
print(verify_release(".", "release/manifest.json", "tests/evidence/checksums.sha256"))
```

最终检查 `verify_release` 返回 `ok: true`，且 manifest 里文档/报告/截图/证据 checksums 全部匹配。空 manifest / 空 checksums 默认判定失败；只有显式 `--allow-empty` 才允许。

## 8. 常用 CLI 速查

| 命令 | 用途 |
|---|---|
| `python -m mindustry_devkit init DIR` | 生成新项目骨架 |
| `python -m mindustry_devkit verify-mlog ...` | 外部 MlogCli 并行 verify（`--mlog-target processor|world`） |
| `python -m mindustry_devkit worst-path ...` | 最坏执行指令估算 |
| `python -m mindustry_devkit checksums create/verify --dir ...` | 生成/校验证据 checksums |
| `python -m mindustry_devkit verify-manifest --root . --manifest release/manifest.json` | 校验 manifest 引用 |
| `python -m mindustry_devkit verify-release --root . --manifest release/manifest.json --checksums tests/evidence/checksums.sha256` | 发布总校验 |
| `python -m mindustry_devkit montage --out montage/x.png --image a.png::label ...` | 生成联系表 |
