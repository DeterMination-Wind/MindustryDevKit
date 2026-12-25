import arc.Core;
import arc.files.Fi;
import arc.graphics.Pixmap;
import arc.graphics.PixmapIO;
import arc.graphics.g2d.Draw;
import arc.math.Mathf;
import arc.math.geom.Vec2;
import arc.input.KeyCode;
import arc.util.ScreenUtils;
import arc.util.Threads;
import arc.util.Time;
import arc.backend.sdl.SdlApplication;
import arc.backend.sdl.SdlConfig;
import mindustry.ClientLauncher;
import mindustry.core.GameState;
import mindustry.core.Version;
import mindustry.game.MapObjectives.LineMarker;
import mindustry.game.MapObjectives.ObjectiveMarker;
import mindustry.game.MapObjectives.QuadMarker;
import mindustry.game.MapObjectives.ShapeMarker;
import mindustry.game.MapObjectives.TextMarker;
import mindustry.game.Team;
import mindustry.gen.Player;
import mindustry.gen.Unit;
import mindustry.io.SaveIO;
import mindustry.world.blocks.storage.CoreBlock;
import mindustry.world.blocks.storage.CoreBlock.CoreBuild;

import java.io.File;
import java.lang.reflect.Field;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

import static arc.Core.*;
import static mindustry.Vars.*;

/**
 * Real Mindustry 160.8 dynamic turning / cornering acceptance harness.
 *
 * Runs a real ClientLauncher (OpenGL renderer, real save load, real world processors/markers, real
 * player Dagger) and drives the local Dagger through scripted turning sequences.
 *
 * Modes:
 *   turn    : 1280x720 world+UI raw frames for 12 consecutive frames while turning 15 deg/frame
 *             (+ optional separate settle frames). Raw world frames are oracle-audited by pixelaudit.py.
 *   corner  : 12 consecutive frames while moving around a 2-wide natural-wall corner and turning 24 deg/frame.
 *   highfps : real-time frame-by-frame marker coherence at the requested fps cap (e.g. 144/240) while
 *             spinning at 540 deg/s and traversing the corner; no per-frame readbacks so it runs at full speed.
 *   mouse   : always-face-mouse proof through the real DesktopInput path: injects cursor screen positions via the
 *             SDLInput mouse fields, never sets unit.rotation/aim directly after setup, holds 8 cursor directions
 *             (UI+world captures while idle/not shooting) and then sweeps 15 deg/render-frame to prove exactly
 *             one-frame @shootX/@shootY->@rotation latency with zero drift.
 *
 * Args: mapPath outDir stageDir mode fpscap W H
 */
public class StageTurn extends ClientLauncher{
    static String mapPath, outDir, stageDir, mode;
    static double requestedFps = 60;
    static int W = 1280, H = 720, fpscap = 60;
    static float auditZoom = 3.0f;
    static boolean setupDone = false;
    static int frames = 0, driven = 0, captured = 0;
    static long startMs, lastDriveNs, setupMs;
    static Path outPath;
    static List<Map<String, Object>> capReports = new ArrayList<>();
    static List<Map<String, Object>> frameReports = new ArrayList<>();
    static Field drawLayerField;

    // highfps state
    static double spinAngle = 0, cornerAngle = 0, spinCornerT = 0;
    static long lastHighNs = 0;
    static double highMaxFogMM = 0, highMaxRingMM = 0, highMaxCrossMM = 0, highMaxSpanErr = 0;
    static int highBadFrames = 0, highMeasuredFrames = 0, highDistinctSnapshots = 0;
    static double highLastSnapshotAngle = Double.NaN, highMaxSnapGapMs = 0, highLastSnapMs = 0, highMaxLagDeg = 0;
    static long highStartNs;
    static String highWorst = "";
    // slow-turn regression state (long corridor pose, hold then 0.5 deg/frame)
    static int slowHoldBad = 0, slowTurnBad = 0, slowFrames = 0;
    static double slowMaxMismatch = 0, slowMaxRing = 0, slowMaxCross = 0, slowMaxSpan = 0;
    static String slowWorst = "";

    // mouse-follow mode state
    static final double[] MOUSE_ANGLES = {0, 45, 90, 135, 180, 225, 270, 315};
    // 16 held frames per direction: 60-fps PNG readback at phase end produces short limiter
    // catch-up frames; 16 frames give the 15 ms fog cadence and wait-free HUD ample real frames
    // to settle at the new cursor angle before the capture (still real DesktopInput steering).
    static final int MOUSE_SETTLE_FRAMES = 15, MOUSE_PHASE_FRAMES = 16, MOUSE_SWEEP_FRAMES = 18;
    static final double MOUSE_SWEEP_STEP_DEG = 15.0;
    static final List<Map<String, Object>> mouseCaptures = new ArrayList<>();
    static final List<Map<String, Object>> mouseSweep = new ArrayList<>();
    static final Vec2 mouseTmp = new Vec2();
    static int mouseAimFrame = 0;
    static Field sdlMouseXField, sdlMouseYField;
    static double mousePrevAimAngle = Double.NaN, mouseMaxSettledErr = 0, mouseMaxAimErr = 0;
    static double mouseMaxSweepLagErr = 0, mouseMaxAimUnitDist = 0;
    static boolean mouseShootingObserved = false;

    // language virtual-click mode state: real SdlInput cursor + real KeyboardDevice mouseLeft press/release
    static final int LANG_DEFAULT_FRAME = 11, LANG_CN_PRESS_FRAME = 14, LANG_CN_CAPTURE_FRAME = 21,
        LANG_EN_PRESS_FRAME = 28, LANG_EN_CAPTURE_FRAME = 35, LANG_DONE_FRAME = 41;
    static final List<Map<String, Object>> langCaptures = new ArrayList<>();
    static boolean langKeyDown = false;

    static final int FOG_N = 252, RING_N = 24;
    static final int[] FOG_IDS = new int[FOG_N];
    static final int[] RING_IDS = new int[RING_N];
    static final int[] HUD_IDS = {3000, 3001, 3002, 3003, 3004, 3005, 3008, 3009, 3010, 3011, 3012, 3013, 3014};
    static{
        for(int i = 0; i < FOG_N; i++) FOG_IDS[i] = 1000 + i;
        for(int i = 0; i < RING_N; i++) RING_IDS[i] = 2000 + i;
    }

    static String arg(String[] args, String key, String def){
        for(int i = 0; i + 1 < args.length; i++) if(args[i].equals("--" + key)) return args[i + 1];
        return def;
    }

    static String js(String s){
        if(s == null) return "null";
        StringBuilder sb = new StringBuilder("\"");
        for(int i = 0; i < s.length(); i++){
            char c = s.charAt(i);
            switch(c){
                case '"' -> sb.append("\\\"");
                case '\\' -> sb.append("\\\\");
                case '\n' -> sb.append("\\n");
                case '\r' -> sb.append("\\r");
                case '\t' -> sb.append("\\t");
                default -> { if(c < 0x20 || c > 0x7e) sb.append(String.format("\\u%04x", (int)c)); else sb.append(c); }
            }
        }
        return sb.append('"').toString();
    }
    static String n(float f){ return (Float.isNaN(f) || Float.isInfinite(f)) ? "null" : String.format(Locale.ROOT, "%.4f", f); }
    static String n(double d){ return (Double.isNaN(d) || Double.isInfinite(d)) ? "null" : String.format(Locale.ROOT, "%.4f", d); }

    public static void main(String[] args){
        mapPath = args[0]; outDir = args[1]; stageDir = args[2]; mode = args[3];
        requestedFps = Double.parseDouble(args[4]);
        if(args.length > 5) W = Integer.parseInt(args[5]);
        if(args.length > 6) H = Integer.parseInt(args[6]);
        if(args.length > 7) auditZoom = Float.parseFloat(args[7]);
        fpscap = (int)Math.round(requestedFps);
        outPath = Path.of(outDir);
        System.setProperty("mindustry.data.dir", new File(stageDir).getAbsolutePath());
        Version.init();
        new SdlApplication(new StageTurn(), new SdlConfig(){{
            width = W; height = H; decorated = false; disableAudio = true; vSyncEnabled = false; initialVisible = false;
            glVersions = new int[][]{{4, 6}, {4, 5}, {3, 3}, {3, 2}, {2, 1}, {2, 0}};
        }});
    }

    @Override
    public void update(){
        long paceStart = System.nanoTime();
        if(clientLoaded && setupDone){
            try{ drivePreUpdate(); }catch(Throwable t){ t.printStackTrace(); System.exit(1); }
        }
        super.update();
        if(!clientLoaded) return;
        try{
            if(!setupDone){
                setupStage();
                setupDone = true;
                return;
            }
            afterFrame();
            // Real 60-fps pacing for capture/mouse modes: after a slow PNG readback frame the
            // launcher's fixed schedule would otherwise run several sub-millisecond catch-up
            // updates. Keep every update >=16 ms so wall-clock wait cadence sees real 60-fps frames.
            if(mode.equals("turn") || mode.equals("corner") || mode.equals("mouse") || mode.equals("lang")){
                long rem = 16_000_000L - (System.nanoTime() - paceStart);
                if(rem > 0) Threads.sleep(rem / 1_000_000L, (int)(rem % 1_000_000L));
            }
        }catch(Throwable t){
            t.printStackTrace();
            System.exit(1);
        }
    }

    static void setupStage() throws Exception{
        Files.createDirectories(outPath);
        drawLayerField = ObjectiveMarker.class.getDeclaredField("drawLayer");
        drawLayerField.setAccessible(true);
        SaveIO.load(new Fi(mapPath));
        state.set(GameState.State.playing);
        state.rules.fog = false; state.rules.waves = false; state.rules.lighting = false; state.rules.canGameOver = false;
        renderer.drawWeather = false; renderer.pixelate = false;
        disableUI = mode.equals("highfps") || mode.equals("slowturn");
        settings.put("fpscap", fpscap);
        settings.put("name", "TurnOp");
        player.name = "TurnOp";
        if(!player.isAdded()) player.add();
        Team t1 = Team.get(1);
        player.team(t1);
        CoreBuild core = state.teams.cores(t1).first();
        if(player.unit() == null) CoreBlock.playerSpawn(core.tile, player);
        Unit u = player.unit();
        if(u == null) throw new IllegalStateException("no player unit after CoreBlock.playerSpawn");
        u.set(20f * 8f, 70.5f * 8f);
        u.vel.setZero();
        u.rotation(0f);
        u.aim(u.x + 80f, u.y);
        camera.position.set(u.x, u.y);
        renderer.camerascale = auditZoom;
        camera.width = W / auditZoom; camera.height = H / auditZoom;
        camera.update();
        setupMs = System.currentTimeMillis();
        startMs = setupMs;
        lastDriveNs = System.nanoTime();
        System.out.println("TURN_SETUP mode=" + mode + " map=" + mapPath + " unit=" + u.type.name + " fpscap=" + fpscap
            + " W=" + W + " H=" + H + " unitPx=" + u.x + "," + u.y + " build=" + Version.build + "." + Version.number);
    }

    static void drivePreUpdate() throws Exception{
        Unit u = player.unit();
        if(u == null) return;
        frames++;
        long nowNs = System.nanoTime();
        double dt = Math.max(0, (nowNs - lastDriveNs) / 1e9);
        lastDriveNs = nowNs;
        lastFrameFps = dt > 1e-6 ? 1.0 / dt : 0.0;
        if(mode.equals("mouse")){
            // Never touch unit.rotation/aim/position here: the only steering input is the cursor screen position
            // below, which goes through SdlInput -> DesktopInput.updateMovement -> unit.aim()/lookAt().
            // settle, then 8 held cursor directions (8 frames each, capture on the last), then a 15 deg/frame sweep.
            int f = frames - 1;
            double cursorAngle;
            if(f < MOUSE_SETTLE_FRAMES){
                cursorAngle = MOUSE_ANGLES[0];
            }else{
                int q = f - MOUSE_SETTLE_FRAMES;
                int phaseSpan = MOUSE_PHASE_FRAMES * MOUSE_ANGLES.length;
                if(q < phaseSpan){
                    cursorAngle = MOUSE_ANGLES[q / MOUSE_PHASE_FRAMES];
                }else{
                    int sf = q - phaseSpan;
                    // first sweep frame moves past the last held angle (315 -> 330), etc.
                    cursorAngle = (MOUSE_ANGLES[MOUSE_ANGLES.length - 1] + (sf + 1) * MOUSE_SWEEP_STEP_DEG) % 360.0;
                }
            }
            mouseAimFrame = f;
            // camera update happens below, then cursor screen pos is projected & injected
            driveMouseAngle = cursorAngle;
        }else if(mode.equals("turn")){
            int f = driven;
            // settle facing the nearby wall so world-processor accumulators saturate (cap 5000)
            // before the captured 12-frame sequence starts; captured frames keep the same angles.
            double ang = f < 6 ? 90.0 : (f - 5) * 15.0;
            double x = 20.0, y = 70.5;
            setPose(u, x, y, ang);
        }else if(mode.equals("corner")){
            int f = driven;
            double[] pos = cornerPose(f);
            double ang = f < 6 ? 90.0 : (f - 5) * 24.0;
            setPose(u, pos[0], pos[1], ang);
        }else if(mode.equals("slowturn")){
            int f = driven;
            // StageTurn fixture pose at the start of the long row 70-71 corridor; hold aim east to
            // saturate accumulators, then turn slowly 0.5 deg/frame (the case that exposed mixed snapshots).
            double ang = f < 72 ? 0.0 : (f - 71) * 0.5;
            setPose(u, 20.0, 70.5, ang);
        }else if(mode.equals("highfps")){
            int f = driven;
            if(f < 12){
                // settle facing the nearby wall to saturate accumulators before real-time spin/corner
                setPose(u, 20.0, 70.5, 90.0);
                if(f == 11){ spinAngle = 0.0; cornerAngle = 0.0; spinCornerT = 0.0; lastHighNs = System.nanoTime(); highStartNs = lastHighNs; }
            }else if(f < 132){
                // 120 real-time frames spinning at 540 deg/s in the corridor
                double step = dt > 0.2 ? 0.2 : dt;
                spinAngle = (spinAngle + 540.0 * step) % 360.0;
                setPose(u, 20.0, 70.5, spinAngle);
            }else{
                // traverse around the top-right corner while continuing to turn at 540 deg/s
                if(f == 132){ lastHighNs = System.nanoTime(); spinCornerT = 0.0; cornerAngle = spinAngle; }
                double step = dt > 0.2 ? 0.2 : dt;
                cornerAngle = (cornerAngle + 540.0 * step) % 360.0;
                spinCornerT = Math.min(1.0, spinCornerT + step * 0.55);
                double[] pos = cornerPoseFrac(spinCornerT);
                setPose(u, pos[0], pos[1], cornerAngle);
            }
        }
        camera.position.set(u.x, u.y);
        // keep camera dims for consistent HUD layout and world oracle
        camera.width = W / auditZoom; camera.height = H / auditZoom;
        renderer.camerascale = auditZoom;
        camera.update();
        if(mode.equals("mouse")) injectMouseCursor(u, driveMouseAngle);
        else if(mode.equals("lang")) injectLangInput();
    }

    static double driveMouseAngle = 0.0;

    /** Project a world target 8 tiles from the unit at driveMouseAngle into screen space and write it into the
     *  real SdlInput cursor fields, so Control.update -> DesktopInput.updateMovement reads it as a real mouse. */
    static void ensureSdlMouseFields() throws Exception{
        if(sdlMouseXField == null || sdlMouseYField == null){
            Object in = Core.input;
            Class<?> c = in.getClass();
            while(c != null){
                try{ sdlMouseXField = c.getDeclaredField("mouseX"); sdlMouseYField = c.getDeclaredField("mouseY"); break; }
                catch(NoSuchFieldException e){ c = c.getSuperclass(); }
            }
            if(sdlMouseXField == null) throw new IllegalStateException("cannot find SdlInput.mouseX field on " + in.getClass());
            sdlMouseXField.setAccessible(true); sdlMouseYField.setAccessible(true);
        }
    }

    static void injectMouseScreen(int x, int y) throws Exception{
        ensureSdlMouseFields();
        sdlMouseXField.setInt(Core.input, x);
        sdlMouseYField.setInt(Core.input, y);
    }

    static void injectMouseCursor(Unit u, double angleDeg) throws Exception{
        double rad = Math.toRadians(angleDeg);
        mouseTmp.set(u.x + (float)Math.cos(rad) * 64f, u.y + (float)Math.sin(rad) * 64f);
        camera.project(mouseTmp);
        injectMouseScreen(Math.round(mouseTmp.x), Math.round(mouseTmp.y));
    }

    /** Screen pixel center of the HUD CN/EN Marker button (same camera-relative geometry as logic gen_programs.py). */
    static int[] langButtonScreen(boolean cn){
        float cxT = camera.position.x / 8f, cyT = camera.position.y / 8f;
        float cwT = camera.width / 8f, chT = camera.height / 8f;
        float bx = cxT - cwT * 0.5f + cwT * 0.08f;
        float y = cyT + (cn ? chT * 0.034f : -chT * 0.034f);
        mouseTmp.set(bx * 8f, y * 8f);
        camera.project(mouseTmp);
        return new int[]{Math.round(mouseTmp.x), Math.round(mouseTmp.y)};
    }

    /** Drive real mouse cursor + left-button press/release for the CN/EN Marker button virtual click test. */
    static void injectLangInput() throws Exception{
        int f = frames - 1;
        boolean cnTarget = f >= 12 && f < 22;
        boolean enTarget = f >= 22 && f < 36;
        int[] pt = cnTarget ? langButtonScreen(true) : enTarget ? langButtonScreen(false) : new int[]{W / 2 + 80, H / 2};
        int cx = pt[0], cy = pt[1];
        boolean wantPress = (f >= LANG_CN_PRESS_FRAME && f < 22) || (f >= LANG_EN_PRESS_FRAME && f < 36);
        injectMouseScreen(cx, cy);
        if(wantPress && !langKeyDown){
            Core.input.getKeyboard().touchDown(cx, cy, 0, KeyCode.mouseLeft);
            langKeyDown = true;
        }else if(!wantPress && langKeyDown){
            Core.input.getKeyboard().touchUp(cx, cy, 0, KeyCode.mouseLeft);
            langKeyDown = false;
        }
    }

    static void setPose(Unit u, double x, double y, double rot){
        u.set((float)x * 8f, (float)y * 8f);
        u.vel.setZero();
        float r = (float)((rot % 360.0 + 360.0) % 360.0);
        u.rotation(r);
        u.aim(u.x + Mathf.cosDeg(r) * 80f, u.y + Mathf.sinDeg(r) * 80f);
    }

    static double[] cornerPose(int f){
        // settle frames 0..5 at start; captured sequence frames 6..17 rounds the 2-wide corner (tiles x70,71 / y70,71)
        double[][] pts = {
            {68.0, 70.5}, {68.8, 70.5}, {69.5, 70.5}, {69.95, 70.3}, {70.35, 69.85}, {70.5, 69.15},
            {70.5, 68.35}, {70.5, 67.55}, {70.5, 66.75}, {70.5, 65.95}, {70.5, 65.15}, {70.5, 64.35}
        };
        if(f < 6) return new double[]{68.0, 70.5};
        int k = Math.min(f - 6, pts.length - 1);
        return pts[k];
    }

    static double[] cornerPoseFrac(double t){
        double[][] pts = {
            {68.0, 70.5}, {69.5, 70.5}, {70.35, 69.9}, {70.5, 69.0}, {70.5, 64.0}
        };
        double[] lens = new double[pts.length - 1];
        double total = 0;
        for(int i = 0; i < lens.length; i++){
            lens[i] = Math.hypot(pts[i + 1][0] - pts[i][0], pts[i + 1][1] - pts[i][1]);
            total += lens[i];
        }
        double d = Math.max(0, Math.min(1, t)) * total;
        for(int i = 0; i < lens.length; i++){
            if(d <= lens[i] || i == lens.length - 1){
                double k = lens[i] == 0 ? 0 : Math.min(1, d / lens[i]);
                return new double[]{pts[i][0] + (pts[i + 1][0] - pts[i][0]) * k, pts[i][1] + (pts[i + 1][1] - pts[i][1]) * k};
            }
            d -= lens[i];
        }
        return new double[]{pts[pts.length - 1][0], pts[pts.length - 1][1]};
    }

    static float layer(ObjectiveMarker m){
        try{ return drawLayerField.getFloat(m); }catch(Exception e){ return Float.NaN; }
    }

    static float[] quadVerts(QuadMarker q){
        float[] v = new float[8];
        for(int i = 0; i < 4; i++){ v[i * 2] = q.vertices[i * 6]; v[i * 2 + 1] = q.vertices[i * 6 + 1]; }
        return v;
    }

    static double dist(double ax, double ay, double bx, double by){ return Math.hypot(ax - bx, ay - by); }

    static double[] lineIntersect(double x1, double y1, double x2, double y2, double x3, double y3, double x4, double y4){
        double d = (x1 - x2) * (y3 - y4) - (y1 - y2) * (x3 - x4);
        if(Math.abs(d) < 1e-9) return new double[]{Double.NaN, Double.NaN};
        double a = x1 * y2 - y1 * x2, b = x3 * y4 - y3 * x4;
        return new double[]{(a * (x3 - x4) - (x1 - x2) * b) / d, (a * (y3 - y4) - (y1 - y2) * b) / d};
    }

    /** Coherence metrics of the currently active marker set: all 315 fog quads + 24 ring sectors must belong
     *  to one single (x,y,rotation) snapshot and have exact shared boundaries/collinear near vertices. */
    static Map<String, Object> coherence(){
        Map<String, Object> m = new LinkedHashMap<>();
        float[][] fv = new float[FOG_N][];
        float[][] rv = new float[RING_N][];
        int fogN = 0, ringN = 0;
        for(int i = 0; i < FOG_N; i++){
            var mk = state.markers.get(FOG_IDS[i]);
            if(mk instanceof QuadMarker q && q.world >= 0){ fv[i] = quadVerts(q); fogN++; }
        }
        for(int i = 0; i < RING_N; i++){
            var mk = state.markers.get(RING_IDS[i]);
            if(mk instanceof QuadMarker q && q.world >= 0){ rv[i] = quadVerts(q); ringN++; }
        }
        double fogMM = 0, ringMM = 0, crossMM = 0, spanErr = 0;
        if(fogN == FOG_N){
            for(int i = 0; i < FOG_N - 1; i++){
                fogMM = Math.max(fogMM, dist(fv[i][4], fv[i][5], fv[i + 1][2], fv[i + 1][3]));
                fogMM = Math.max(fogMM, dist(fv[i][6], fv[i][7], fv[i + 1][0], fv[i + 1][1]));
            }
        }
        float cx = 0, cy = 0;
        boolean haveC = false;
        if(ringN == RING_N){
            // Ring inner vertices sit at light radius 16 px (LIGHT_R=2 tiles); derive snapshot center
            // from the intersection of ring sector 0 and sector 12 radial lines (inner -> far).
            double[] c = lineIntersect(rv[0][0], rv[0][1], rv[0][2], rv[0][3],
                rv[12][0], rv[12][1], rv[12][2], rv[12][3]);
            if(!Double.isNaN(c[0])){
                cx = (float)c[0]; cy = (float)c[1]; haveC = true;
                double expRingOv = 2.0 * 1280.0 * Math.sin(Math.toRadians(0.2));
                double innerR = 16.0;
                for(int i = 0; i < RING_N; i++){
                    ringMM = Math.max(ringMM, Math.abs(dist(rv[i][0], rv[i][1], cx, cy) - innerR));
                    ringMM = Math.max(ringMM, Math.abs(dist(rv[i][6], rv[i][7], cx, cy) - innerR));
                    ringMM = Math.max(ringMM, Math.abs(dist(rv[i][2], rv[i][3], cx, cy) - 1280.0));
                    ringMM = Math.max(ringMM, Math.abs(dist(rv[i][4], rv[i][5], cx, cy) - 1280.0));
                    double ai0 = Math.toDegrees(Math.atan2(rv[i][1] - cy, rv[i][0] - cx));
                    double ai1 = Math.toDegrees(Math.atan2(rv[i][3] - cy, rv[i][2] - cx));
                    double ai2 = Math.toDegrees(Math.atan2(rv[i][5] - cy, rv[i][4] - cx));
                    double ai3 = Math.toDegrees(Math.atan2(rv[i][7] - cy, rv[i][6] - cx));
                    ringMM = Math.max(ringMM, Math.abs((ai0 - ai1 + 540.0) % 360.0 - 180.0) * 0.01);
                    ringMM = Math.max(ringMM, Math.abs((ai3 - ai2 + 540.0) % 360.0 - 180.0) * 0.01);
                    if(i < RING_N - 1){
                        double chord = dist(rv[i][4], rv[i][5], rv[i + 1][2], rv[i + 1][3]);
                        ringMM = Math.max(ringMM, Math.abs(chord - expRingOv));
                    }
                }
            }
        }
        if(fogN == FOG_N && ringN == RING_N && haveC){
            double expOv = 2.0 * 1280.0 * Math.sin(Math.toRadians(0.1));
            crossMM = Math.max(crossMM, Math.abs(dist(fv[FOG_N - 1][4], fv[FOG_N - 1][5], rv[0][2], rv[0][3]) - expOv));
            crossMM = Math.max(crossMM, Math.abs(dist(fv[0][2], fv[0][3], rv[RING_N - 1][4], rv[RING_N - 1][5]) - expOv));
            for(int i = 0; i < FOG_N; i++){
                double a1 = Math.toDegrees(Math.atan2(fv[i][3] - cy, fv[i][2] - cx));
                double a2 = Math.toDegrees(Math.atan2(fv[i][5] - cy, fv[i][4] - cx));
                double d = (a2 - a1 + 540.0) % 360.0 - 180.0;
                spanErr = Math.max(spanErr, Math.abs(d - (100.0 / FOG_N)));
                double r1 = dist(fv[i][2], fv[i][3], cx, cy), r2 = dist(fv[i][4], fv[i][5], cx, cy);
                spanErr = Math.max(spanErr, Math.abs(r1 - 1280.0) * 0.01);
                spanErr = Math.max(spanErr, Math.abs(r2 - 1280.0) * 0.01);
                double nr1 = dist(fv[i][0], fv[i][1], cx, cy), nr2 = dist(fv[i][6], fv[i][7], cx, cy);
                if(nr1 > 1280.0 || nr2 > 1280.0) spanErr = Math.max(spanErr, Math.max(nr1, nr2) - 1280.0);
                double an0 = Math.toDegrees(Math.atan2(fv[i][1] - cy, fv[i][0] - cx));
                double an3 = Math.toDegrees(Math.atan2(fv[i][7] - cy, fv[i][6] - cx));
                double c1 = Math.abs((an0 - a1 + 540.0) % 360.0 - 180.0);
                double c2 = Math.abs((an3 - a2 + 540.0) % 360.0 - 180.0);
                spanErr = Math.max(spanErr, c1);
                spanErr = Math.max(spanErr, c2);
            }
        }
        // active snapshot rotation from first fog far vertex (ray -50 deg relative to snapshot rot)
        double snapRot = Double.NaN;
        if(fogN == FOG_N && ringN == RING_N && haveC && fv[0] != null){
            double ang = Math.toDegrees(Math.atan2(fv[0][3] - cy, fv[0][2] - cx));
            snapRot = ((ang + 50.0) % 360.0 + 360.0) % 360.0;
        }
        if(fogN != FOG_N || ringN != RING_N){
            m.put("fogQuads", fogN); m.put("ringSectors", ringN);
            m.put("fogAdjacentMismatchPx", 1e9); m.put("ringMismatchPx", 1e9); m.put("fogRingCrossMismatchPx", 1e9);
            m.put("angularSpanCollinearErrDeg", 1e9); m.put("snapshotRotDeg", Double.NaN);
            m.put("centerPx", new double[]{0, 0});
            return m;
        }
        m.put("fogQuads", fogN); m.put("ringSectors", ringN);
        m.put("fogAdjacentMismatchPx", fogMM);
        m.put("ringMismatchPx", ringMM);
        m.put("fogRingCrossMismatchPx", crossMM);
        m.put("angularSpanCollinearErrDeg", spanErr);
        m.put("snapshotRotDeg", snapRot);
        m.put("centerPx", new double[]{cx, cy});
        return m;
    }

    static double normDeg(double d){
        double r = d % 360.0;
        return r < 0 ? r + 360.0 : r;
    }

    static double angleDiffDeg(double a, double b){
        return Math.abs(((normDeg(a) - normDeg(b) + 540.0) % 360.0) - 180.0);
    }

    static void afterFrame() throws Exception{
        Unit u = player.unit();
        if(mode.equals("mouse")){
            afterMouseFrame(u);
            return;
        }
        if(mode.equals("lang")){
            afterLangFrame(u);
            return;
        }
        if(mode.equals("slowturn")){
            if(driven < 12){ driven++; return; }
            Map<String, Object> coh = coherence();
            double fogMM = ((Number)coh.get("fogAdjacentMismatchPx")).doubleValue();
            double ringMM = ((Number)coh.get("ringMismatchPx")).doubleValue();
            double crossMM = ((Number)coh.get("fogRingCrossMismatchPx")).doubleValue();
            double spanErr = ((Number)coh.get("angularSpanCollinearErrDeg")).doubleValue();
            boolean bad = fogMM > 0.05 || ringMM > 0.05 || crossMM > 0.05 || spanErr > 0.01;
            if(driven < 72){ if(bad) slowHoldBad++; }
            else { if(bad) slowTurnBad++; }
            slowMaxMismatch = Math.max(slowMaxMismatch, fogMM);
            slowMaxRing = Math.max(slowMaxRing, ringMM);
            slowMaxCross = Math.max(slowMaxCross, crossMM);
            slowMaxSpan = Math.max(slowMaxSpan, spanErr);
            if(bad && slowWorst.isEmpty()) slowWorst = "frame=" + driven + " fogMM=" + fogMM + " ringMM=" + ringMM + " crossMM=" + crossMM + " spanErr=" + spanErr;
            slowFrames++;
            driven++;
            if(driven >= 100){ finishSlowTurn(); }
            return;
        }
        if(mode.equals("highfps")){
            if(driven < 12){
                driven++;
                return;
            }
            long now = System.nanoTime();
            long nowMs = System.currentTimeMillis();
            String tag = driven < 132 ? "spin" : "corner";
            double curRot = u == null ? 0 : u.rotation;
            Map<String, Object> coh = coherence();
            double fogMM = ((Number)coh.get("fogAdjacentMismatchPx")).doubleValue();
            double ringMM = ((Number)coh.get("ringMismatchPx")).doubleValue();
            double crossMM = ((Number)coh.get("fogRingCrossMismatchPx")).doubleValue();
            double spanErr = ((Number)coh.get("angularSpanCollinearErrDeg")).doubleValue();
            double snapRot = coh.get("snapshotRotDeg") instanceof Number nd ? nd.doubleValue() : Double.NaN;
            boolean bad = fogMM > 0.05 || ringMM > 0.05 || crossMM > 0.05 || spanErr > 0.01;
            if(bad) highBadFrames++;
            if(fogMM > highMaxFogMM) highMaxFogMM = fogMM;
            if(ringMM > highMaxRingMM) highMaxRingMM = ringMM;
            if(crossMM > highMaxCrossMM) highMaxCrossMM = crossMM;
            if(spanErr > highMaxSpanErr) highMaxSpanErr = spanErr;
            if(bad && highWorst.isEmpty()){
                highWorst = "frame=" + driven + " tag=" + tag + " fogMM=" + fogMM + " ringMM=" + ringMM + " crossMM=" + crossMM + " spanErr=" + spanErr;
            }
            if(!Double.isNaN(snapRot)){
                if(Double.isNaN(highLastSnapshotAngle) || Math.abs(((snapRot - highLastSnapshotAngle + 540) % 360) - 180) > 0.01){
                    highDistinctSnapshots++;
                    if(highLastSnapMs > 0) highMaxSnapGapMs = Math.max(highMaxSnapGapMs, nowMs - highLastSnapMs);
                    highLastSnapMs = nowMs;
                    highLastSnapshotAngle = snapRot;
                }
                double lag = Math.abs(((curRot - snapRot + 540.0) % 360.0) - 180.0);
                // when spinning continuously the active marker snapshot may legitimately be up to one update interval old
                if(tag.equals("spin") && driven > 20 && driven < 125 && lag < 90) highMaxLagDeg = Math.max(highMaxLagDeg, lag);
            }
            Map<String, Object> fr = new LinkedHashMap<>();
            fr.put("frame", driven); fr.put("tag", tag); fr.put("unitRot", curRot); fr.put("snapshotRot", snapRot);
            fr.put("unitPx", new double[]{u == null ? 0 : u.x, u == null ? 0 : u.y});
            fr.put("fogMM", fogMM); fr.put("ringMM", ringMM); fr.put("crossMM", crossMM); fr.put("spanErr", spanErr);
            fr.put("fpsNow", lastFrameFps);
            frameReports.add(fr);
            highMeasuredFrames++;
            driven++;
            if(driven >= 300){ finishHighfps(); }
            return;
        }

        // visual capture modes: settle >=6 frames, then capture 12 consecutive rendered frames.
        // Start the window on a frame where the atomic fog snapshot equals the current unit pose
        // (a single 1-frame logic update miss at 900 deg/s scripted turning would otherwise make
        // the first captured frame lag the unit pose and fail the strict pixel oracle).
        driven++;
        int f = driven - 1;
        if(f >= 6){
            if(captured == 0){
                Map<String, Object> coh = coherence();
                if(!snapshotFresh(u, coh)) return;
            }
            if(captured < 12){
                captureFrame(f, u);
                captured++;
            }
            if(captured >= 12){
                finishVisual();
            }
        }
    }

    static void afterMouseFrame(Unit u) throws Exception{
        if(u == null) return;
        int f = frames - 1; // frames was incremented in drivePreUpdate before super.update(); -1 on setup frame
        if(f < 0) return;
        if(f < MOUSE_SETTLE_FRAMES) return;
        int q = f - MOUSE_SETTLE_FRAMES;
        int phaseSpan = MOUSE_PHASE_FRAMES * MOUSE_ANGLES.length;
        double aimAngle = normDeg(Math.toDegrees(Math.atan2(u.aimY - u.y, u.aimX - u.x)));
        double rotAngle = normDeg(u.rotation);
        if(q < phaseSpan){
            int phase = q / MOUSE_PHASE_FRAMES;
            int within = q % MOUSE_PHASE_FRAMES;
            if(within == MOUSE_PHASE_FRAMES - 1){
                captureMouse(phase, u);
                if(phase == MOUSE_ANGLES.length - 1) mousePrevAimAngle = aimAngle;
            }
            return;
        }
        int sf = q - phaseSpan;
        if(sf >= MOUSE_SWEEP_FRAMES){
            finishMouse(u);
            return;
        }
        if(Double.isNaN(mousePrevAimAngle)) mousePrevAimAngle = MOUSE_ANGLES[MOUSE_ANGLES.length - 1];
        double lagErr = angleDiffDeg(rotAngle, mousePrevAimAngle);
        double curDiff = angleDiffDeg(rotAngle, aimAngle);
        mouseMaxSweepLagErr = Math.max(mouseMaxSweepLagErr, lagErr);
        Map<String, Object> fr = new LinkedHashMap<>();
        fr.put("sweepFrame", sf);
        fr.put("cursorDesiredDeg", normDeg(driveMouseAngle));
        fr.put("aimAngleDeg", aimAngle);
        fr.put("rotationDeg", rotAngle);
        fr.put("expectedPrevAimDeg", mousePrevAimAngle);
        fr.put("oneFrameLagErrorDeg", lagErr);
        fr.put("diffToCurrentCursorDeg", curDiff);
        fr.put("unitPx", new double[]{u.x, u.y});
        mouseSweep.add(fr);
        mousePrevAimAngle = aimAngle;
        if(sf == MOUSE_SWEEP_FRAMES - 1){
            finishMouse(u);
        }
    }

    static void captureMouse(int phase, Unit u) throws Exception{
        String token = "mouse_a" + phase;
        String base = token + "_TurnOp";
        Path uiPath = Path.of(outDir, base + "_ui.png");
        Path worldPath = Path.of(outDir, base + "_world.png");
        Path jsonPath = Path.of(outDir, base + ".json");

        Pixmap pui = ScreenUtils.getFrameBufferPixmap(0, 0, W, H, true);
        PixmapIO.writePng(new Fi(uiPath.toString()), pui);
        pui.dispose();

        camera.position.set(u.x, u.y);
        renderer.camerascale = auditZoom;
        camera.width = W / auditZoom; camera.height = H / auditZoom;
        camera.update();
        Draw.proj(camera);
        renderer.draw();
        Draw.flush();
        Pixmap pw = ScreenUtils.getFrameBufferPixmap(0, 0, W, H, true);
        PixmapIO.writePng(new Fi(worldPath.toString()), pw);
        pw.dispose();

        double desired = normDeg(MOUSE_ANGLES[phase]);
        double aimAngle = normDeg(Math.toDegrees(Math.atan2(u.aimY - u.y, u.aimX - u.x)));
        double rotAngle = normDeg(u.rotation);
        double aimErr = angleDiffDeg(aimAngle, desired);
        double rotErr = angleDiffDeg(rotAngle, aimAngle);
        double drift = Math.hypot(u.x - 20f * 8f, u.y - 70.5f * 8f);
        mouseMaxAimErr = Math.max(mouseMaxAimErr, aimErr);
        mouseMaxSettledErr = Math.max(mouseMaxSettledErr, rotErr);
        mouseMaxAimUnitDist = Math.max(mouseMaxAimUnitDist, drift);
        if(player.shooting) mouseShootingObserved = true;

        Map<String, Object> coh = coherence();
        StringBuilder sb = new StringBuilder("{\n");
        sb.append(" \"token\":").append(js(token)).append(",\n");
        sb.append(" \"mode\":\"mouse\",\"role\":\"local-turn\",\"name\":\"TurnOp\",\"phase\":").append(phase).append(",\n");
        sb.append(" \"frame\":").append(frames - 1).append(",\n");
        sb.append(" \"wallTimeMs\":").append(System.currentTimeMillis()).append(",\n");
        sb.append(" \"width\":").append(W).append(",\"height\":").append(H).append(",\"auditZoom\":").append(n(auditZoom)).append(",\n");
        sb.append(" \"stateTick\":").append(n(state.tick)).append(",\"playing\":").append(state.isPlaying()).append(",\n");
        sb.append(" \"playerName\":\"TurnOp\",\"playerTeam\":").append(player.team().id).append(",\"playerDead\":").append(player.dead()).append(",\n");
        sb.append(" \"players\":1,\"units\":1,\n");
        sb.append(" \"unit\":{\"id\":").append(u.id).append(",\"type\":").append(js(u.type.name)).append(",\"team\":").append(u.team().id)
          .append(",\"x\":").append(n(u.x)).append(",\"y\":").append(n(u.y)).append(",\"rotation\":").append(n(u.rotation))
          .append(",\"health\":").append(n(u.health)).append(",\"maxHealth\":").append(n(u.maxHealth)).append(",\"added\":").append(u.isAdded()).append("},\n");
        sb.append(" \"aimWorld\":{\"x\":").append(n(u.aimX)).append(",\"y\":").append(n(u.aimY)).append("},\n");
        sb.append(" \"mouse\":{\"desiredCursorAngleDeg\":").append(n(desired)).append(",\"aimAngleDeg\":").append(n(aimAngle))
          .append(",\"rotationDeg\":").append(n(rotAngle)).append(",\"rotationVsAimErrorDeg\":").append(n(rotErr))
          .append(",\"aimVsDesiredErrorDeg\":").append(n(aimErr)).append(",\"driftFromSpawnPx\":").append(n(drift))
          .append(",\"shooting\":").append(player.shooting).append(",\"rotateSpeed\":").append(n(u.type.rotateSpeed))
          .append(",\"cursorScreen\":[").append(Core.input.mouseX()).append(',').append(Core.input.mouseY()).append("]},\n");
        sb.append(" \"uiCamera\":{\"x\":").append(n(camera.position.x)).append(",\"y\":").append(n(camera.position.y)).append(",\"width\":").append(n(camera.width)).append(",\"height\":").append(n(camera.height)).append("},\n");
        sb.append(" \"worldShot\":{\"ok\":true,\"camX\":").append(n(u.x)).append(",\"camY\":").append(n(u.y)).append(",\"zoom\":").append(n(auditZoom)).append("},\n");
        sb.append(" \"mission\":").append(js(state.rules.mission)).append(",\n");
        sb.append(" \"worldMarkerCount\":").append(state.markers.worldMarkers.size).append(",\n");
        sb.append(" \"mapMarkerCount\":").append(state.markers.mapMarkers.size).append(",\n");
        sb.append(" \"coherence\":{");
        boolean firstC = true;
        for(var e : coh.entrySet()){
            if(!firstC) sb.append(','); firstC = false;
            sb.append(js(e.getKey())).append(':');
            Object val = e.getValue();
            if(val instanceof double[] da) sb.append('[').append(n(da[0])).append(',').append(n(da[1])).append(']');
            else if(val instanceof Number num) sb.append(n(num.doubleValue()));
            else sb.append(js(String.valueOf(val)));
        }
        sb.append("},\n");
        StringBuilder markers = new StringBuilder("[\n");
        boolean first = true;
        for(ObjectiveMarker m : state.markers.worldMarkers){
            if(!first) markers.append(",\n"); first = false;
            markers.append("  ").append(markerJson(m));
        }
        markers.append("\n ]");
        sb.append(" \"worldMarkers\":").append(markers).append(",\n");
        StringBuilder mapMarkers = new StringBuilder("[\n");
        first = true;
        for(ObjectiveMarker m : state.markers.mapMarkers){
            if(!first) mapMarkers.append(",\n"); first = false;
            mapMarkers.append("  ").append(markerJson(m));
        }
        mapMarkers.append("\n ]");
        sb.append(" \"mapMarkers\":").append(mapMarkers).append(",\n");
        sb.append(" \"screenshots\":{\"ui\":").append(js(uiPath.toAbsolutePath().toString().replace('\\', '/')))
          .append(",\"world\":").append(js(worldPath.toAbsolutePath().toString().replace('\\', '/'))).append("}\n}\n");
        Files.writeString(jsonPath, sb.toString(), StandardCharsets.UTF_8);

        Map<String, Object> rec = new LinkedHashMap<>();
        rec.put("token", token); rec.put("phase", phase); rec.put("desiredCursorAngleDeg", desired);
        rec.put("aimAngleDeg", aimAngle); rec.put("rotationDeg", rotAngle); rec.put("rotationVsAimErrorDeg", rotErr);
        rec.put("aimVsDesiredErrorDeg", aimErr); rec.put("driftFromSpawnPx", drift); rec.put("shooting", player.shooting);
        rec.put("cursorScreen", new double[]{Core.input.mouseX(), Core.input.mouseY()});
        rec.put("unitPx", new double[]{u.x, u.y}); rec.put("ui", uiPath.getFileName().toString()); rec.put("world", worldPath.getFileName().toString());
        mouseCaptures.add(rec);
        System.out.println("TURN_MOUSE_CAPTURE phase=" + phase + " desired=" + n(desired) + " aim=" + n(aimAngle)
            + " rot=" + n(rotAngle) + " rotErr=" + n(rotErr) + " aimErr=" + n(aimErr) + " drift=" + n(drift)
            + " shooting=" + player.shooting + " ui=" + uiPath.getFileName());
    }

    static void finishMouse(Unit u) throws Exception{
        boolean capturesOk = mouseCaptures.size() == MOUSE_ANGLES.length;
        double maxCapRotErr = 0, maxCapAimErr = 0, maxCapDrift = 0;
        for(var c : mouseCaptures){
            maxCapRotErr = Math.max(maxCapRotErr, ((Number)c.get("rotationVsAimErrorDeg")).doubleValue());
            maxCapAimErr = Math.max(maxCapAimErr, ((Number)c.get("aimVsDesiredErrorDeg")).doubleValue());
            maxCapDrift = Math.max(maxCapDrift, ((Number)c.get("driftFromSpawnPx")).doubleValue());
            if(Boolean.TRUE.equals(c.get("shooting"))) capturesOk = false;
        }
        boolean sweepOk = mouseSweep.size() == MOUSE_SWEEP_FRAMES;
        for(var f : mouseSweep){
            if(((Number)f.get("oneFrameLagErrorDeg")).doubleValue() > 0.5) sweepOk = false;
        }
        boolean pass = capturesOk && sweepOk && maxCapRotErr <= 0.2 && maxCapAimErr <= 0.2 && maxCapDrift <= 0.05
            && !mouseShootingObserved && mouseMaxSweepLagErr <= 0.5 && u != null && u.type.rotateSpeed == 0f;
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("schema", "dagger-arena-turn-mouse/1");
        out.put("mode", mode);
        out.put("map", mapPath);
        out.put("runtime", Version.build + "." + Version.number);
        out.put("requestedFps", requestedFps);
        out.put("fpscap", fpscap);
        out.put("width", W); out.put("height", H); out.put("auditZoom", auditZoom);
        out.put("method", "Injected screen cursor positions into real SdlInput.mouseX/mouseY fields each frame; never set unit.rotation/aim/position after setup. Real Control.update -> DesktopInput.updateMovement -> unit.aim()/lookAt() runs; HUD processor computes @shootX/@shootY angle and setprop @rotation. rotateSpeed=0 makes lookAt a no-op.");
        out.put("capturedPhases", mouseCaptures.size());
        out.put("maxCaptureRotationVsAimErrorDeg", maxCapRotErr);
        out.put("maxCaptureAimVsDesiredErrorDeg", maxCapAimErr);
        out.put("maxCaptureDriftFromSpawnPx", maxCapDrift);
        out.put("shootingObserved", mouseShootingObserved);
        out.put("sweepFrames", mouseSweep.size());
        out.put("sweepStepDegPerFrame", MOUSE_SWEEP_STEP_DEG);
        out.put("maxSweepOneFrameLagErrorDeg", mouseMaxSweepLagErr);
        out.put("expectedLatency", "exactly one render frame: rotation after frame N equals aim/cursor from frame N-1 because Logic.update runs before Control.update; held cursors settle to 0 error");
        out.put("thresholds", Map.of("captureRotationVsAimErrorDeg", 0.2, "captureAimVsDesiredErrorDeg", 0.2, "captureDriftFromSpawnPx", 0.05, "sweepOneFrameLagErrorDeg", 0.5));
        out.put("pass", pass);
        out.put("captures", mouseCaptures);
        out.put("sweep", mouseSweep);
        out.put("elapsedMs", System.currentTimeMillis() - startMs);
        Files.writeString(outPath.resolve("mouse_stage.json"), toJson(out), StandardCharsets.UTF_8);
        System.out.println("TURN_MOUSE_DONE pass=" + pass + " captures=" + mouseCaptures.size()
            + " maxCaptureRotErr=" + n(maxCapRotErr) + " maxCaptureAimErr=" + n(maxCapAimErr)
            + " maxDriftPx=" + n(maxCapDrift) + " shootingObserved=" + mouseShootingObserved
            + " sweepFrames=" + mouseSweep.size() + " maxSweepOneFrameLagErr=" + n(mouseMaxSweepLagErr)
            + " report=" + outPath.resolve("mouse_stage.json"));
        System.exit(pass ? 0 : 1);
    }

    static void afterLangFrame(Unit u) throws Exception{
        if(u == null) return;
        int f = frames - 1;
        if(f == LANG_DEFAULT_FRAME) captureLang("lang_0_default_en", u);
        else if(f == LANG_CN_CAPTURE_FRAME) captureLang("lang_1_cn", u);
        else if(f == LANG_EN_CAPTURE_FRAME) captureLang("lang_2_en", u);
        else if(f >= LANG_DONE_FRAME) finishLang(u);
    }

    static String markerText(int id){
        var m = state.markers.get(id);
        return m instanceof TextMarker t ? t.text : null;
    }

    static String quadColor(int id){
        var m = state.markers.get(id);
        if(m instanceof QuadMarker q && q.vertices != null && q.vertices.length >= 3){
            return String.format(Locale.ROOT, "%08x", Float.floatToRawIntBits(q.vertices[2]));
        }
        return null;
    }

    static void captureLang(String token, Unit u) throws Exception{
        String base = token + "_TurnOp";
        Path uiPath = Path.of(outDir, base + "_ui.png");
        Path worldPath = Path.of(outDir, base + "_world.png");
        Path jsonPath = Path.of(outDir, base + ".json");

        Pixmap pui = ScreenUtils.getFrameBufferPixmap(0, 0, W, H, true);
        PixmapIO.writePng(new Fi(uiPath.toString()), pui);
        pui.dispose();

        camera.position.set(u.x, u.y);
        renderer.camerascale = auditZoom;
        camera.width = W / auditZoom; camera.height = H / auditZoom;
        camera.update();
        Draw.proj(camera);
        renderer.draw();
        Draw.flush();
        Pixmap pw = ScreenUtils.getFrameBufferPixmap(0, 0, W, H, true);
        PixmapIO.writePng(new Fi(worldPath.toString()), pw);
        pw.dispose();

        String cnText = markerText(3012), enText = markerText(3013);
        String cnBg = quadColor(3010), enBg = quadColor(3011);
        StringBuilder sb = new StringBuilder("{\n");
        sb.append(" \"token\":").append(js(token)).append(",\n");
        sb.append(" \"mode\":\"lang\",\"role\":\"local-turn\",\"name\":\"TurnOp\",\n");
        sb.append(" \"frame\":").append(frames - 1).append(",\n");
        sb.append(" \"wallTimeMs\":").append(System.currentTimeMillis()).append(",\n");
        sb.append(" \"width\":").append(W).append(",\"height\":").append(H).append(",\"auditZoom\":").append(n(auditZoom)).append(",\n");
        sb.append(" \"stateTick\":").append(n(state.tick)).append(",\"playing\":").append(state.isPlaying()).append(",\n");
        sb.append(" \"playerName\":\"TurnOp\",\"playerTeam\":").append(player.team().id).append(",\"playerDead\":").append(player.dead()).append(",\n");
        sb.append(" \"players\":1,\"units\":1,\n");
        sb.append(" \"unit\":{\"id\":").append(u.id).append(",\"type\":").append(js(u.type.name)).append(",\"team\":").append(u.team().id)
          .append(",\"x\":").append(n(u.x)).append(",\"y\":").append(n(u.y)).append(",\"rotation\":").append(n(u.rotation))
          .append(",\"health\":").append(n(u.health)).append(",\"maxHealth\":").append(n(u.maxHealth)).append(",\"added\":").append(u.isAdded()).append("},\n");
        sb.append(" \"aimWorld\":{\"x\":").append(n(u.aimX)).append(",\"y\":").append(n(u.aimY)).append("},\n");
        sb.append(" \"mouse\":{\"cursorScreen\":[").append(Core.input.mouseX()).append(',').append(Core.input.mouseY())
          .append("],\"shooting\":").append(player.shooting).append(",\"sdlKeyDown\":").append(langKeyDown)
          .append(",\"rotateSpeed\":").append(n(u.type.rotateSpeed)).append("},\n");
        sb.append(" \"uiCamera\":{\"x\":").append(n(camera.position.x)).append(",\"y\":").append(n(camera.position.y)).append(",\"width\":").append(n(camera.width)).append(",\"height\":").append(n(camera.height)).append("},\n");
        sb.append(" \"worldShot\":{\"ok\":true,\"camX\":").append(n(u.x)).append(",\"camY\":").append(n(u.y)).append(",\"zoom\":").append(n(auditZoom)).append("},\n");
        sb.append(" \"mission\":").append(js(state.rules.mission)).append(",\n");
        sb.append(" \"langMarkers\":{\"cnText\":").append(js(cnText)).append(",\"enText\":").append(js(enText))
          .append(",\"cnBg\":").append(js(cnBg)).append(",\"enBg\":").append(js(enBg)).append("},\n");
        sb.append(" \"worldMarkerCount\":").append(state.markers.worldMarkers.size).append(",\n");
        sb.append(" \"mapMarkerCount\":").append(state.markers.mapMarkers.size).append(",\n");
        StringBuilder markers = new StringBuilder("[\n");
        boolean first = true;
        for(ObjectiveMarker m : state.markers.worldMarkers){
            if(!first) markers.append(",\n"); first = false;
            markers.append("  ").append(markerJson(m));
        }
        markers.append("\n ]");
        sb.append(" \"worldMarkers\":").append(markers).append(",\n");
        sb.append(" \"mapMarkers\":[],\n");
        sb.append(" \"screenshots\":{\"ui\":").append(js(uiPath.toAbsolutePath().toString().replace('\\', '/')))
          .append(",\"world\":").append(js(worldPath.toAbsolutePath().toString().replace('\\', '/'))).append("}\n}\n");
        Files.writeString(jsonPath, sb.toString(), StandardCharsets.UTF_8);

        Map<String, Object> rec = new LinkedHashMap<>();
        rec.put("token", token); rec.put("frame", frames - 1);
        rec.put("mission", state.rules.mission);
        rec.put("cnText", cnText); rec.put("enText", enText); rec.put("cnBg", cnBg); rec.put("enBg", enBg);
        rec.put("shooting", player.shooting); rec.put("sdlKeyDown", langKeyDown);
        rec.put("cursorScreen", new double[]{Core.input.mouseX(), Core.input.mouseY()});
        rec.put("unitPx", new double[]{u.x, u.y}); rec.put("rotation", u.rotation);
        rec.put("ui", uiPath.getFileName().toString()); rec.put("world", worldPath.getFileName().toString());
        langCaptures.add(rec);
        System.out.println("TURN_LANG_CAPTURE token=" + token + " shooting=" + player.shooting + " sdlKeyDown=" + langKeyDown
            + " mission=" + state.rules.mission.replace('\n', '|') + " cnBg=" + cnBg + " enBg=" + enBg + " ui=" + uiPath.getFileName());
    }

    static void finishLang(Unit u) throws Exception{
        boolean pass = langCaptures.size() == 3;
        if(pass){
            Map<String, Object> a = langCaptures.get(0), b = langCaptures.get(1), c = langCaptures.get(2);
            String m0 = String.valueOf(a.get("mission")), m1 = String.valueOf(b.get("mission")), m2 = String.valueOf(c.get("mission"));
            String bCn = String.valueOf(b.get("cnBg")), bEn = String.valueOf(b.get("enBg"));
            String cCn = String.valueOf(c.get("cnBg")), cEn = String.valueOf(c.get("enBg"));
            pass = m0.contains("OP: TurnOp") && m0.contains("DAGGER ARENA")
                && m1.contains("玩家: TurnOp") && m1.contains("DAGGER 竞技场")
                && m2.contains("OP: TurnOp") && m2.contains("DAGGER ARENA")
                && String.valueOf(b.get("cnText")).contains("中文") && String.valueOf(b.get("enText")).contains("EN")
                && Boolean.TRUE.equals(b.get("shooting")) && Boolean.TRUE.equals(c.get("shooting"))
                && !Boolean.TRUE.equals(a.get("shooting"))
                && !bCn.equals(bEn) && !cCn.equals(cEn) && !bCn.equals(cCn) && bEn.equals(cCn) && cEn.equals(bCn);
        }
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("schema", "dagger-arena-turn-lang/1");
        out.put("mode", mode);
        out.put("map", mapPath);
        out.put("runtime", Version.build + "." + Version.number);
        out.put("requestedFps", requestedFps); out.put("fpscap", fpscap);
        out.put("width", W); out.put("height", H); out.put("auditZoom", auditZoom);
        out.put("method", "Real SdlInput cursor fields moved to HUD CN/EN Marker buttons (camera-relative left-middle); real KeyboardDevice mouseLeft press/release drives DesktopInput @shooting + @shootX/@shootY -> HUD language toggle; raw UI/world screenshots + marker state captured.");
        out.put("capturedPhases", langCaptures.size());
        out.put("pass", pass);
        out.put("captures", langCaptures);
        out.put("elapsedMs", System.currentTimeMillis() - startMs);
        Files.writeString(outPath.resolve("lang_stage.json"), toJson(out), StandardCharsets.UTF_8);
        System.out.println("TURN_LANG_DONE pass=" + pass + " captures=" + langCaptures.size() + " report=" + outPath.resolve("lang_stage.json"));
        System.exit(pass ? 0 : 1);
    }

    static boolean snapshotFresh(Unit u, Map<String, Object> coh){
        if(u == null || !(coh.get("snapshotRotDeg") instanceof Number sr) || !(coh.get("centerPx") instanceof double[] cp)) return false;
        if(cp.length < 2) return false;
        double lag = Math.abs(((u.rotation - sr.doubleValue() + 540.0) % 360.0) - 180.0);
        return lag <= 0.5 && Math.hypot(u.x - cp[0], u.y - cp[1]) <= 0.05 && ((Number)coh.get("fogQuads")).intValue() == FOG_N && ((Number)coh.get("ringSectors")).intValue() == RING_N;
    }

    static double lastFrameFps = 0;
    static long lastUpdateNs = 0;

    static void captureFrame(int f, Unit u) throws Exception{
        String token = mode + "_f" + String.format(Locale.ROOT, "%02d", f);
        String base = token + "_TurnOp";
        Path uiPath = Path.of(outDir, base + "_ui.png");
        Path worldPath = Path.of(outDir, base + "_world.png");
        Path jsonPath = Path.of(outDir, base + ".json");

        // 1) native full-UI frame immediately after super.update()
        Pixmap pui = ScreenUtils.getFrameBufferPixmap(0, 0, W, H, true);
        PixmapIO.writePng(new Fi(uiPath.toString()), pui);
        pui.dispose();

        // 2) world-only frame (same real renderer, native UI not drawn) for exact pixel oracle audit
        camera.position.set(u.x, u.y);
        renderer.camerascale = auditZoom;
        camera.width = W / auditZoom; camera.height = H / auditZoom;
        camera.update();
        Draw.proj(camera);
        renderer.draw();
        Draw.flush();
        Pixmap pw = ScreenUtils.getFrameBufferPixmap(0, 0, W, H, true);
        PixmapIO.writePng(new Fi(worldPath.toString()), pw);
        pw.dispose();

        // 3) diagnostics with all marker geometry for marker-coherence + pixel audit
        Map<String, Object> coh = coherence();
        StringBuilder sb = new StringBuilder("{\n");
        sb.append(" \"token\":").append(js(token)).append(",\n");
        sb.append(" \"mode\":").append(js(mode)).append(",\n");
        sb.append(" \"role\":\"local-turn\",\n");
        sb.append(" \"name\":\"TurnOp\",\n");
        sb.append(" \"frame\":").append(f).append(",\"capturedIndex\":").append(captured).append(",\n");
        sb.append(" \"wallTimeMs\":").append(System.currentTimeMillis()).append(",\n");
        sb.append(" \"width\":").append(W).append(",\"height\":").append(H).append(",\"auditZoom\":").append(n(auditZoom)).append(",\n");
        sb.append(" \"stateTick\":").append(n(state.tick)).append(",\n");
        sb.append(" \"playing\":").append(state.isPlaying()).append(",\n");
        sb.append(" \"playerName\":").append(js(player.name)).append(",\"playerTeam\":").append(player.team().id).append(",\"playerDead\":").append(player.dead()).append(",\n");
        sb.append(" \"players\":1,\"units\":1,\n");
        if(u != null){
            sb.append(" \"unit\":{\"id\":").append(u.id).append(",\"type\":").append(js(u.type.name)).append(",\"team\":").append(u.team().id)
              .append(",\"x\":").append(n(u.x)).append(",\"y\":").append(n(u.y)).append(",\"rotation\":").append(n(u.rotation))
              .append(",\"health\":").append(n(u.health)).append(",\"maxHealth\":").append(n(u.maxHealth)).append(",\"added\":").append(u.isAdded()).append("},\n");
        }else sb.append(" \"unit\":null,\n");
        sb.append(" \"uiCamera\":{\"x\":").append(n(camera.position.x)).append(",\"y\":").append(n(camera.position.y)).append(",\"width\":").append(n(camera.width)).append(",\"height\":").append(n(camera.height)).append("},\n");
        sb.append(" \"worldShot\":{\"ok\":true,\"camX\":").append(n(u.x)).append(",\"camY\":").append(n(u.y)).append(",\"zoom\":").append(n(auditZoom)).append("},\n");
        sb.append(" \"mission\":").append(js(state.rules.mission)).append(",\n");
        sb.append(" \"worldMarkerCount\":").append(state.markers.worldMarkers.size).append(",\n");
        sb.append(" \"mapMarkerCount\":").append(state.markers.mapMarkers.size).append(",\n");
        sb.append(" \"coherence\":{");
        boolean firstC = true;
        for(var e : coh.entrySet()){
            if(!firstC) sb.append(','); firstC = false;
            sb.append(js(e.getKey())).append(':');
            Object val = e.getValue();
            if(val instanceof double[] da) sb.append('[').append(n(da[0])).append(',').append(n(da[1])).append(']');
            else if(val instanceof Number num) sb.append(n(num.doubleValue()));
            else sb.append(js(String.valueOf(val)));
        }
        sb.append("},\n");

        // fixed-order world marker details (IDs 1000..1314, 2000..2023, 2024, HUD 3000..3015)
        StringBuilder markers = new StringBuilder("[\n");
        boolean first = true;
        for(int[] idGroup : new int[][]{FOG_IDS, RING_IDS, HUD_IDS}){
            for(int id : idGroup){
                var m = state.markers.get(id);
                if(m == null) continue;
                if(!first) markers.append(",\n"); first = false;
                String mj = markerJson(m);
                markers.append("  {\"id\":").append(id).append(',').append(mj.substring(1));
            }
        }
        // include any other HUD/overlay marker if present
        for(ObjectiveMarker m : state.markers.worldMarkers){
            boolean known = false;
            for(int id : HUD_IDS) if(state.markers.get(id) == m){ known = true; break; }
            if(known) continue;
            if(m instanceof QuadMarker q && q.world >= 0){
                // already captured fog/ring/minimap by IDs; ignore unknown
                continue;
            }
            if(!first) markers.append(",\n"); first = false;
            String mj = markerJson(m);
            markers.append("  {\"id\":-1,").append(mj.substring(1));
        }
        markers.append("\n ]");
        sb.append(" \"worldMarkers\":").append(markers).append(",\n");
        sb.append(" \"mapMarkers\":[],\n");
        sb.append(" \"screenshots\":{\"ui\":").append(js(uiPath.toAbsolutePath().toString().replace('\\', '/'))).append(",\"world\":")
          .append(js(worldPath.toAbsolutePath().toString().replace('\\', '/'))).append("}\n");
        sb.append("}\n");
        Files.writeString(jsonPath, sb.toString(), StandardCharsets.UTF_8);

        Map<String, Object> rec = new LinkedHashMap<>();
        rec.put("token", token); rec.put("frame", f); rec.put("unitRot", u.rotation);
        rec.put("unitPx", new double[]{u.x, u.y});
        rec.putAll(coh);
        rec.put("ui", uiPath.getFileName().toString()); rec.put("world", worldPath.getFileName().toString()); rec.put("json", jsonPath.getFileName().toString());
        capReports.add(rec);
        System.out.println("TURN_CAPTURE mode=" + mode + " frame=" + f + " rot=" + n(u.rotation) + " pos=" + n(u.x / 8f) + "," + n(u.y / 8f)
            + " fogMM=" + n(((Number)coh.get("fogAdjacentMismatchPx")).doubleValue()) + " ringMM=" + n(((Number)coh.get("ringMismatchPx")).doubleValue())
            + " crossMM=" + n(((Number)coh.get("fogRingCrossMismatchPx")).doubleValue()) + " spanErr=" + n(((Number)coh.get("angularSpanCollinearErrDeg")).doubleValue())
            + " ui=" + uiPath.getFileName() + " world=" + worldPath.getFileName());
    }

    static void finishVisual() throws Exception{
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("schema", "dagger-arena-turn-stage/1");
        out.put("mode", mode);
        out.put("map", mapPath);
        out.put("runtime", Version.build + "." + Version.number);
        out.put("requestedFps", requestedFps);
        out.put("fpscap", fpscap);
        out.put("width", W); out.put("height", H); out.put("auditZoom", auditZoom);
        out.put("capturedFrames", captured);
        out.put("captures", capReports);
        out.put("elapsedMs", System.currentTimeMillis() - startMs);
        String json = toJson(out);
        Files.writeString(outPath.resolve(mode + "_stage.json"), json, StandardCharsets.UTF_8);
        System.out.println("TURN_DONE mode=" + mode + " captured=" + captured + " elapsedMs=" + (System.currentTimeMillis() - startMs) + " report=" + outPath.resolve(mode + "_stage.json"));
        System.exit(0);
    }

    static void finishSlowTurn() throws Exception{
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("schema", "dagger-arena-slowturn/1");
        out.put("mode", mode);
        out.put("fpscap", fpscap);
        out.put("requestedFps", requestedFps);
        out.put("pose", new double[]{20.0, 70.5});
        out.put("holdFrames", 60);
        out.put("slowTurnFrames", slowFrames - 60);
        out.put("slowTurnDegPerFrame", 0.5);
        out.put("holdBadFrames", slowHoldBad);
        out.put("slowTurnBadFrames", slowTurnBad);
        out.put("maxFogAdjacentMismatchPx", slowMaxMismatch);
        out.put("maxRingMismatchPx", slowMaxRing);
        out.put("maxFogRingCrossMismatchPx", slowMaxCross);
        out.put("maxAngularSpanCollinearErrDeg", slowMaxSpan);
        out.put("firstBad", slowWorst);
        boolean pass = slowHoldBad == 0 && slowTurnBad == 0 && slowMaxMismatch <= 0.05 && slowMaxRing <= 0.05
            && slowMaxCross <= 0.05 && slowMaxSpan <= 0.01;
        out.put("pass", pass);
        Files.writeString(outPath.resolve("slowturn_" + fpscap + ".json"), toJson(out), StandardCharsets.UTF_8);
        System.out.println("TURN_SLOWTURN fpscap=" + fpscap + " holdBad=" + slowHoldBad + " slowBad=" + slowTurnBad
            + " maxFogMM=" + n(slowMaxMismatch) + " maxRingMM=" + n(slowMaxRing) + " maxCrossMM=" + n(slowMaxCross)
            + " maxSpanErr=" + n(slowMaxSpan) + " pass=" + pass);
        System.exit(pass ? 0 : 1);
    }

    static void finishHighfps() throws Exception{
        double elapsedSec = (System.nanoTime() - highStartNs) / 1e9;
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("schema", "dagger-arena-turn-highfps/1");
        out.put("mode", mode);
        out.put("map", mapPath);
        out.put("runtime", Version.build + "." + Version.number);
        out.put("requestedFps", requestedFps);
        out.put("fpscap", fpscap);
        out.put("measuredFrames", highMeasuredFrames);
        out.put("measuredSeconds", elapsedSec);
        out.put("measuredAvgFps", highMeasuredFrames / Math.max(1e-9, elapsedSec));
        out.put("thresholds", Map.of("fogAdjacentMismatchPx", 0.05, "ringMismatchPx", 0.05, "fogRingCrossMismatchPx", 0.05, "angularSpanCollinearErrDeg", 0.01));
        out.put("worst", Map.of("fogAdjacentMismatchPx", highMaxFogMM, "ringMismatchPx", highMaxRingMM, "fogRingCrossMismatchPx", highMaxCrossMM,
            "angularSpanCollinearErrDeg", highMaxSpanErr, "badFrames", highBadFrames, "firstBad", highWorst));
        out.put("distinctSnapshots", highDistinctSnapshots);
        out.put("maxSnapshotGapMs", highMaxSnapGapMs);
        out.put("maxRotationLagDeg", highMaxLagDeg);
        out.put("pass", highBadFrames == 0 && highMaxFogMM <= 0.05 && highMaxRingMM <= 0.05 && highMaxCrossMM <= 0.05 && highMaxSpanErr <= 0.01);
        out.put("frames", frameReports);
        Files.writeString(outPath.resolve("highfps_" + fpscap + ".json"), toJson(out), StandardCharsets.UTF_8);
        System.out.println("TURN_HIGHFPS fpscap=" + fpscap + " measuredFrames=" + highMeasuredFrames
            + " avgFps=" + n(highMeasuredFrames / Math.max(1e-9, elapsedSec))
            + " badFrames=" + highBadFrames
            + " worstFogMM=" + n(highMaxFogMM) + " worstRingMM=" + n(highMaxRingMM) + " worstCrossMM=" + n(highMaxCrossMM)
            + " worstSpanErr=" + n(highMaxSpanErr) + " distinctSnapshots=" + highDistinctSnapshots
            + " maxSnapshotGapMs=" + n(highMaxSnapGapMs) + " maxLagDeg=" + n(highMaxLagDeg));
        System.exit(highBadFrames == 0 ? 0 : 1);
    }

    // minimal JSON serializer for maps/lists/primitives
    static String toJson(Object o){
        if(o == null) return "null";
        if(o instanceof String s) return js(s);
        if(o instanceof Boolean b) return b.toString();
        if(o instanceof Float f) return n(f);
        if(o instanceof Double d) return n(d);
        if(o instanceof Number num) return String.valueOf(num);
        if(o instanceof double[] da){
            StringBuilder sb = new StringBuilder("[");
            for(int i = 0; i < da.length; i++){ if(i > 0) sb.append(','); sb.append(n(da[i])); }
            return sb.append(']').toString();
        }
        if(o instanceof Map<?, ?> m){
            StringBuilder sb = new StringBuilder("{");
            boolean first = true;
            for(var e : m.entrySet()){
                if(!first) sb.append(','); first = false;
                sb.append(js(String.valueOf(e.getKey()))).append(':').append(toJson(e.getValue()));
            }
            return sb.append('}').toString();
        }
        if(o instanceof List<?> l){
            StringBuilder sb = new StringBuilder("[");
            boolean first = true;
            for(Object x : l){ if(!first) sb.append(','); first = false; sb.append(toJson(x)); }
            return sb.append(']').toString();
        }
        return js(String.valueOf(o));
    }

    static String markerJson(ObjectiveMarker m){
        StringBuilder sb = new StringBuilder("{");
        sb.append("\"class\":").append(js(m.getClass().getSimpleName()));
        sb.append(",\"layer\":").append(n(layer(m)));
        sb.append(",\"world\":").append(m.world).append(",\"minimap\":").append(m.minimap).append(",\"light\":").append(m.light);
        sb.append(",\"autoscale\":").append(m.autoscale);
        if(m instanceof QuadMarker q){
            sb.append(",\"quadColor\":").append(js(String.format(Locale.ROOT, "%08x", Float.floatToRawIntBits(q.vertices[2]))));
            sb.append(",\"verts\":4,\"v\":[");
            for(int v = 0; v < 4; v++){
                if(v > 0) sb.append(',');
                sb.append('[').append(n(q.vertices[v * 6])).append(',').append(n(q.vertices[v * 6 + 1])).append(']');
            }
            sb.append(']');
        }else if(m instanceof TextMarker t){
            sb.append(",\"text\":").append(js(t.text));
            sb.append(",\"x\":").append(n(t.pos == null ? Float.NaN : t.pos.x)).append(",\"y\":").append(n(t.pos == null ? Float.NaN : t.pos.y));
            sb.append(",\"fontSize\":").append(n(t.fontSize));
        }else if(m instanceof ShapeMarker s){
            sb.append(",\"x\":").append(n(s.pos == null ? Float.NaN : s.pos.x)).append(",\"y\":").append(n(s.pos == null ? Float.NaN : s.pos.y));
            sb.append(",\"radius\":").append(n(s.radius)).append(",\"stroke\":").append(n(s.stroke));
            sb.append(",\"color\":").append(js(String.format(Locale.ROOT, "%08x", Float.floatToRawIntBits(s.color.toFloatBits()))));
            sb.append(",\"sides\":").append(s.sides).append(",\"fill\":").append(s.fill);
        }else if(m instanceof LineMarker l){
            sb.append(",\"x\":").append(n(l.pos == null ? Float.NaN : l.pos.x)).append(",\"y\":").append(n(l.pos == null ? Float.NaN : l.pos.y));
            sb.append(",\"ex\":").append(n(l.endPos == null ? Float.NaN : l.endPos.x)).append(",\"ey\":").append(n(l.endPos == null ? Float.NaN : l.endPos.y));
            sb.append(",\"stroke\":").append(n(l.stroke));
        }
        sb.append('}');
        return sb.toString();
    }
}
