# AGENTS.md - MindustryDevKit scaffold

## AI 使用前必读：外部依赖准备

MindustryDevKit 不包含 MlogCli 与 Mindustry 游戏 jar。AI agent 开始任务前必须先完成环境准备（详见 `docs/setup.md`）：

1. 确认 Java 17+；找到/询问官方 `Mindustry.jar` 路径并设置 `MINDUSTRY_JAR`（Mindustry 8 build 160.x）。
2. 下载或构建外部 MlogCli：<https://github.com/DeterMination-Wind/MlogCli>（下载 release zip 或 `gradlew assemble -PmindustryJar=<Mindustry.jar>`）。
3. 执行 `mlog config --game-jar <Mindustry.jar> --declare vanilla` 并用 `mlog probe` 自检（未识别客户端不声明会报 `game.declaration`，配置保存在 `~/.mlogcli/config.yaml`）。
4. 设置 `MLOG_CLI` 指向 `bin/mlog.cmd`（或 `MlogCli.jar`）；模板 `project.json` 已含 `${MLOG_CLI}`，`verify-mlog --project project.json` 读取 `gameJar` / `mlogCli` / `javaHome`。
5. 若游戏或 MlogCli 路径无法确认，先询问用户；不得静默伪造路径或跳过真实运行时验证。

## 项目定位

MindustryDevKit 是面向 Mindustry 地图/逻辑/Mod/数据补丁项目的**通用真实运行时脚手架**。它从 Dagger Arena 地图制作过程抽取，但不包含 MlogCli 本体，也不硬编码 Dagger Arena 的地图几何、marker ID、HUD 文案或验收标准。

## 目录约定

- `src/mindustry_devkit/`：Python 工具箱；保持无第三方强依赖（`pixels`/`dda` 才可选 numpy/Pillow/scipy；连通域/膨胀/腐蚀有 NumPy 回退）。
- `java/src/mindustrydevkit/`：通用 Java 脚手架；必须能用官方 Mindustry jar 编译（`java/build.ps1`）。
- `src/mindustry_devkit/templates/project/`：`mindustry-devkit init` 的项目骨架（package data，随 wheel 打包）；修改后运行 init 与 wheel 安装测试。
- `templates/java/stage/`：从 Dagger Arena 抽取的参考模板，允许保留 Dagger 场景逻辑，但必须在 README 标明需适配项。
- `docs/`：架构、工作流、适配器边界、迁移映射、`docs/setup.md`（MlogCli 与游戏路径准备）。
- `tests/`：Python 单元测试（unittest，不依赖 pytest）。

## 约束

1. **不内置 MlogCli**：只允许 `mlog_verify.py` 调用外部 `MlogCli.jar` / `mlog.cmd`。
2. **不写死本机/游戏路径**：源码与模板不得包含本机用户目录、固定盘符游戏 jar 或 JDK 路径；通过参数、环境变量（`MINDUSTRY_JAR`、`JAVA_HOME`、`MLOG_CLI`、`MINDUSTRY_DEVKIT_HOME`、`MINDUSTRY_DEVKIT_FONT`）或项目配置解析。
3. **通用件不引用 Dagger Arena 路径/常量**；项目专属示例放 `examples/`。
4. Java 类保持零第三方依赖，只用官方 Mindustry jar（Mindustry 160.x / Java 17+）。
5. 新增 Python 模块提供 docstring、类型注解和 `cli.py` 子命令/可编程 API 时同步 README/docs；空 manifest / 空引用默认应报错而不是返回成功。
6. 提交前：
   ```powershell
   $env:PYTHONPATH = "$PWD\src"
   python -m unittest discover -s tests -v
   powershell -ExecutionPolicy Bypass -File java/build.ps1
   python examples\dagger_arena_adapter\smoke_demo.py
   ```
7. 文档保持中英术语一致：功能名/类名/命令用英文原样，说明用中文为主。
