> **中文** | [English](README.en.md)

# Stage 参考模板（从 Dagger Arena 验证版本抽取）

这些类经过官方 Mindustry 8 build 160.8 的真实多人/桌面运行验证，但**不是完全通用的开箱类**；
复制到新项目后需要按项目修改少量常量/场景逻辑：

- `StageHost.java` / `StageClient.java`
  - 真实 loopback 联机 + 独立 data dir + 隐藏 SDL 窗口。
  - 场景文件 `scenario.tsv`：`name team xA yA rotA xB yB rotB`。
  - 模式状态机（`los`/`respawn` 等）与 `HOST_*`/`CLIENT_*` 日志格式沿用 Dagger Arena 的约定；按项目场景修改 `mode:step` 分支即可。
  - `markerJson` 输出完整的 `state.markers` 字段；如项目使用不同 marker ID 只需改断言侧。
  - `StageHost` 的 assigner override、pin/ack 协议是通用做法；注意客户端权威单位位置需要在 client `applyPin` 中同时设置本地 unit。
- `StageTurn.java`
  - 桌面 `ClientLauncher` 捕获：UI/world 截图、逐帧 JSON、鼠标注入、帧率节流、高帧率/慢速转向一致性。
  - `FOG_N`/`RING_N`/`HUD_IDS`、fog 锥体 coherence 和 CN/EN 文案是 Dagger Arena 专属；新项目应把这些替换为自己的 marker 集合/几何。
  - 可复用的部分：`captureFrame`/`captureJson` 的截图与诊断结构、SdlInput 光标注入、`slowturn`/`highfps` 节奏控制、缺失 marker 必须 fail 的写法。
- `StageFire.java`
  - 真实引擎武器测试（stage 单位、固定 tick、弹道采样、伤害/穿透断言）。武器类型/断言条件需按项目修改。

建议：新项目先从 `java/src/mindustrydevkit/ProbeBase.java` + `ProbeExample.java` 开始；需要多客户端或桌面截图时再复制这些模板并适配。

编译提示：`stage/*.java` 目前都在**默认包**且包含中文字符串，直接编译需使用 UTF-8 与 Java 17 目标：

```powershell
javac -encoding UTF-8 --release 17 -cp "$env:MINDUSTRY_JAR" -d java\build\classes templates\java\stage\*.java
```

复制到带包名的项目时，请给每个 `.java` 添加相应的 `package ...;` 声明并按项目目录调整编译参数。
