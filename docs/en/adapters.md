> [中文](../adapters.md) | **English**

# Adapter Guide: What Is Generic vs. What Belongs in Your Project

## Generalized (Ready to Reuse Directly)

- Directory layout / evidence workspace / logs / command recording / checksums / results
- Release pinning, screenshot staging & indexing, recursive manifest reference verification
- Parallel MlogCli execution and result aggregation
- `javac` compilation, scenario TSV, multi-process launching and teardown
- Exact DDA raycast, visibility polygon, light-hole geometry, worst-case executed instruction estimation
- Image cropping, contact sheets, connected components, mask dilation/erosion, image stats, coordinate conversion
- Headless bootstrap, `MapInspector`, `LogicInjector`, `ProbeBase` / `ProbeExample`

## What Should Stay in Project Adapters

The following concerns are tightly coupled to specific gameplay or map designs and are not hardcoded in the scaffolding:

1. **Map generation rules**: Features like Dagger Arena's 2-tile-wide maze, 8 Core bays, D4 symmetry, and vault layout belong in the project's own `MapForge`.
2. **Marker ID conventions**: For example, Dagger Arena's `1000..1251` fog, `2000..2023` ring, and `3000..` HUD markers; define these in your project and pass them to your probe / `StageTurn` via constants or config.
3. **HUD / language / button geometry**: CN/EN virtual button rectangles, mission copy, font scaling formulas, and aim-line pullback distances.
4. **LoS semantics**: While DDA geometry is generic, composition rules such as "fog = cone + light hole" or "ring coverage" belong to the project's own oracle; see the mapping in `examples/dagger_arena_adapter/`.
5. **Weapon / unit DataPatch assertions**: `ProbeExample` only demonstrates generic load checks; specific `weapon.reload`/`damage`/`pierce` assertions should be written in a new `ProbeBase` subclass.

## Recommended Java Probe Structure for New Projects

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

## Reference Templates

`templates/java/stage/` contains stage scripts verified in Dagger Arena (multi-client host/client, desktop capture/high-FPS, and fire stage). They preserve their original class names and scenario modes and are **not drop-in generic classes**; copy them into your project and replace the marker/scenario constants as noted in each file header.
