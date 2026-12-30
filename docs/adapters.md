> **中文** | [English](en/adapters.md)

# 适配器指南：哪些是通用的，哪些应留在项目里

## 已通用化（可直接复用）

- 文件布局/证据目录/日志/命令记录/checksums/results
- release pin、截图复制与索引、manifest 引用递归校验
- 并行 MlogCli 调用与结果合并
- javac 编译、scenario TSV、多进程启动与等待/回收
- 精确 DDA raycast、可见性 polygon、光洞几何、最坏执行指令估算
- 图像裁切、联系表、连通域、蒙版膨胀/腐蚀、图像统计、坐标换算
- headless bootstrap、MapInspector、LogicInjector、ProbeBase/ProbeExample

## 应保留在项目适配器中的内容

以下内容与具体玩法/地图强相关，脚手架不硬编码：

1. **地图生成规则**：Dagger Arena 的 2 宽迷宫、8 个 Core bay、D4 对称、vault 布局等应留在项目的 `MapForge`。
2. **Marker ID 约定**：例如 Dagger Arena 的 `1000..1251` fog、`2000..2023` ring、`3000..` HUD；项目自己定义并通过常量/配置传给 probe/StageTurn。
3. **HUD/语言/按钮几何**：CN/EN 虚拟按钮矩形、Mission 文案、字体缩放公式、aim line 回拉距离。
4. **LoS 语义**：虽然 DDA 几何通用，但“雾=锥体+光洞”“ring 覆盖”等组合逻辑是项目自己的 oracle；见 `examples/dagger_arena_adapter/` 的映射。
5. **武器/单位 DataPatch 断言**：`ProbeExample` 只演示通用加载检查；具体 `weapon.reload/damage/pierce` 断言应在新 probe 子类编写。

## 推荐的新项目 Java probe 结构

```java
public class MyProbe extends ProbeBase {
    public static void main(String[] argv) throws Exception {
        Args a = new Args(argv);
        GameBootstrap.bootstrap();
        loadMap(Path.of(a.require("map")));
        MyProbe p = new MyProbe();
        p.check(..., "my_feature.check", "...");
        System.exit(p.finish(Path.of(a.require("map")), a.str("out", null)));
    }
}
```

## 参考模板

`templates/java/stage/` 收录了从 Dagger Arena 验证过的阶段脚本（多客户端 host/client、桌面捕获/高帧率、开火阶段）。它们保留原始类名与场景模式，**不是开箱即用的通用类**；复制到项目后按文件头部说明替换 marker/场景常量即可。
