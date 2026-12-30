> [中文](README.md) | **English**

# Stage Reference Templates (Extracted from Verified Dagger Arena Builds)

These classes have been verified in real multiplayer and desktop runs on official Mindustry 8 build 160.8, but they are **not fully generic drop-in classes**. After copying them into a new project, adjust a few constants and scenario branches to fit your project:

- `StageHost.java` / `StageClient.java`
  - Real loopback multiplayer + isolated data directory + hidden SDL window.
  - Scenario file `scenario.tsv`: `name team xA yA rotA xB yB rotB`.
  - Mode state machines (`los`/`respawn`, etc.) and `HOST_*`/`CLIENT_*` log formats follow Dagger Arena conventions; adapt the `mode:step` branches for your project's scenarios.
  - `markerJson` outputs the full `state.markers` fields; if your project uses different marker IDs, you only need to update the assertion side.
  - `StageHost`'s assigner override and pin/ack protocol are reusable patterns; note that for client-authoritative unit positions, the client's `applyPin` must also set the local unit position.
- `StageTurn.java`
  - Desktop `ClientLauncher` capture: UI/world screenshots, per-frame JSON, mouse injection, frame-rate throttling, and high-FPS/slow-turn consistency.
  - `FOG_N`/`RING_N`/`HUD_IDS`, fog cone coherence, and CN/EN copy are Dagger Arena-specific; replace them with your project's own marker sets and geometry.
  - Reusable parts: `captureFrame`/`captureJson` screenshot & diagnostic structure, `SdlInput` cursor injection, `slowturn`/`highfps` pacing controls, and failing fast on missing markers.
- `StageFire.java`
  - Real-engine weapon testing (unit staging, fixed ticks, projectile sampling, damage/pierce assertions). Update weapon types and assertion conditions for your project.

Recommendation: start new projects with `java/src/mindustrydevkit/ProbeBase.java` + `ProbeExample.java`; copy and adapt these templates when you need multi-client or desktop screenshot harnesses.

Compilation note: `stage/*.java` currently live in the **default package** and contain Chinese string literals; compile directly with UTF-8 encoding and Java 17 target:

```powershell
javac -encoding UTF-8 --release 17 -cp "$env:MINDUSTRY_JAR" -d java\build\classes templates\java\stage\*.java
```

When copying into a packaged project, add the appropriate `package ...;` declaration to each `.java` file and adjust compiler flags for your directory layout.
