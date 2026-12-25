import arc.Core;
import arc.files.Fi;
import arc.graphics.Pixmap;
import arc.graphics.PixmapIO;
import arc.graphics.g2d.Draw;
import arc.util.ScreenUtils;
import arc.backend.sdl.SdlApplication;
import arc.backend.sdl.SdlConfig;
import mindustry.ClientLauncher;
import mindustry.core.Version;
import mindustry.core.GameState;
import mindustry.game.MapObjectives;
import mindustry.game.MapObjectives.LineMarker;
import mindustry.game.MapObjectives.ObjectiveMarker;
import mindustry.game.MapObjectives.QuadMarker;
import mindustry.game.MapObjectives.ShapeMarker;
import mindustry.game.MapObjectives.ShapeTextMarker;
import mindustry.game.MapObjectives.TextMarker;
import mindustry.game.Team;
import mindustry.gen.Groups;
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
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

import static arc.Core.*;
import static mindustry.Vars.*;

/**
 * Real Mindustry 160.8 integrated host (hidden SDL window, isolated data dir, loopback net.host).
 *
 * Args: mapPath sharedDir outDir stageDir scenarioTsv port mode expectedPlayers W H auditZoom fpscap victimName maxMs
 *
 * scenarioTsv: one row per player: name team xA yA rotA xB yB rotB   (tile coordinates, centered convention)
 *
 * Modes:
 *   los     : wait for all players -> pin stage A -> capture "losA" -> pin stage B -> capture "losB" -> exit
 *   respawn : wait -> pin A -> capture "spawn" -> kill victim -> capture "eliminated" -> wait respawn ->
 *             capture "respawned" -> kill all non-host -> capture "lastdagger" -> exit
 *
 * Host overrides netServer.assigner to assign deterministic teams from the scenario file.
 * Server-side state.markers is logged at every capture: markers are never broadcast by the engine
 * (each process builds its own local marker set from @clientUnit).
 */
public class StageHost extends ClientLauncher{
    static String mapPath, sharedDir, outDir, stageDir, scenarioPath, mode = "los", victimName = "";
    static int port = 6567, expectedPlayers = 3, W = 1280, H = 720, fpscap = 60;
    static float auditZoom = 3.0f;
    static long maxMs = 240000;
    static boolean started;
    static int totalFrames, framesAfterReady = 0, stage = 0; // 0 waiting, 1 phase A, 2 phase B
    static long startMs, lastLogMs;
    static Path phaseFile, ackDir;
    static Field drawLayerField;

    static final class Row{
        String name; int team; float xA, yA, rotA, xB, yB, rotB;
    }
    static final Map<String, Row> rows = new LinkedHashMap<>();

    // capture protocol state
    static String pendingToken = null;
    static boolean hostShotDone = false;
    static String waitingToken = null;
    static long waitStartMs;
    static boolean phaseBroadcast = false;
    static int waitStep = 0;
    static long waitUntilMs = 0;

    public static void main(String[] args){
        mapPath = args[0]; sharedDir = args[1]; outDir = args[2]; stageDir = args[3]; scenarioPath = args[4];
        port = Integer.parseInt(args[5]); mode = args[6]; expectedPlayers = Integer.parseInt(args[7]);
        if(args.length > 8) W = Integer.parseInt(args[8]);
        if(args.length > 9) H = Integer.parseInt(args[9]);
        if(args.length > 10) auditZoom = Float.parseFloat(args[10]);
        if(args.length > 11) fpscap = Integer.parseInt(args[11]);
        if(args.length > 12) victimName = args[12];
        if(args.length > 13) maxMs = Long.parseLong(args[13]);
        phaseFile = Path.of(sharedDir, "phase.txt");
        ackDir = Path.of(sharedDir, "ack");
        try{
            Files.createDirectories(ackDir);
            Files.deleteIfExists(phaseFile);
            Files.copy(Path.of(scenarioPath), Path.of(sharedDir, "scenario.tsv"), StandardCopyOption.REPLACE_EXISTING);
            writePin("none", null, null);
            loadScenario(Path.of(scenarioPath));
            drawLayerField = ObjectiveMarker.class.getDeclaredField("drawLayer");
            drawLayerField.setAccessible(true);
        }catch(Exception e){ e.printStackTrace(); System.exit(1); }

        System.setProperty("mindustry.data.dir", new File(stageDir).getAbsolutePath());
        Version.init();
        new SdlApplication(new StageHost(), new SdlConfig(){{
            width = W; height = H; decorated = false; disableAudio = true; vSyncEnabled = false; initialVisible = false;
            glVersions = new int[][]{{4, 6}, {4, 5}, {3, 3}, {3, 2}, {2, 1}, {2, 0}};
        }});
    }

    static void loadScenario(Path p) throws Exception{
        for(String line : Files.readAllLines(p, StandardCharsets.UTF_8)){
            String s = line.trim();
            if(s.isEmpty() || s.startsWith("#")) continue;
            String[] f = s.split("\\s+");
            Row r = new Row();
            r.name = f[0]; r.team = Integer.parseInt(f[1]);
            r.xA = Float.parseFloat(f[2]); r.yA = Float.parseFloat(f[3]); r.rotA = Float.parseFloat(f[4]);
            r.xB = f.length > 5 ? Float.parseFloat(f[5]) : r.xA;
            r.yB = f.length > 6 ? Float.parseFloat(f[6]) : r.yA;
            r.rotB = f.length > 7 ? Float.parseFloat(f[7]) : r.rotA;
            rows.put(r.name, r);
        }
    }

    @Override
    public void update(){
        if(clientLoaded && started){
            try{ if(ui != null && ui.chatfrag != null) ui.chatfrag.clearMessages(); }catch(Throwable ignored){}
        }
        // keep host camera on its own Dagger before super.update() renders the native frame
        if(clientLoaded && state.isPlaying() && player.unit() != null){
            camera.position.set(player.unit().x, player.unit().y);
        }
        if(clientLoaded && started && stage >= 1 && stage <= 2){
            pinAll(stage == 1 ? "A" : "B", unpinned);
        }
        super.update();
        if(!clientLoaded) return;
        try{
            totalFrames++;
            if(!started){
                setupHost();
                return;
            }
            long now = System.currentTimeMillis();
            if(now - startMs > maxMs){
                System.out.println("HOST_TIMEOUT mode=" + mode + " frames=" + totalFrames + " players=" + Groups.player.size());
                System.exit(2);
            }
            // host capture right after super.update (UI frame untouched), then publish the phase token
            if(pendingToken != null && !hostShotDone){
                String token = pendingToken;
                doHostCapture(token);
                hostShotDone = true;
                writePhase(token);
                pendingToken = null;
            }
            // state machine
            switch(mode + ":" + waitStep){
                case "los:0", "los1:0", "vis:0", "respawn:0" -> {
                    if(stage == 0 && allReady()){
                        framesAfterReady++;
                        if(framesAfterReady >= 40){
                            stage = 1;
                            waitStep = 1;
                            waitUntilMs = now + 600;
                            writePin("A", null, null);
                        }
                    }else if(stage == 0 && !allReady() && now - startMs > 80000){
                        System.out.println("HOST_JOIN_TIMEOUT players=" + Groups.player.size() + " expected=" + expectedPlayers);
                        // proceed with whoever is here if at least host exists
                        stage = 1; waitStep = 1; waitUntilMs = now + 600;
                        writePin("A", null, null);
                    }
                }
                case "los:1", "los1:1" -> {
                    if(now >= waitUntilMs){
                        broadcast("losA");
                        if(waitStep == 1) waitStep = 2;
                    }
                }
                case "los1:2" -> {
                    if(acksDone("losA")){ logAcks("losA"); finishHost(); }
                    else if(ackTimeout()){ logAckTimeout("losA"); finishHost(); }
                }
                case "vis:1" -> {
                    if(now >= waitUntilMs){
                        broadcast("visible");
                        waitStep = 2;
                    }
                }
                case "vis:2" -> {
                    if(acksDone("visible")){ logAcks("visible"); finishHost(); }
                    else if(ackTimeout()){ logAckTimeout("visible"); finishHost(); }
                }
                case "los:2" -> {
                    if(acksDone("losA")){
                        logAcks("losA");
                        stage = 2;
                        waitStep = 3;
                        waitUntilMs = now + 500;
                        writePin("B", null, null);
                    }else if(ackTimeout()){ logAckTimeout("losA"); stage = 2; waitStep = 3; waitUntilMs = now + 500; writePin("B", null, null); }
                }
                case "los:3" -> {
                    if(now >= waitUntilMs){
                        broadcast("losB");
                        waitStep = 4;
                    }
                }
                case "los:4" -> {
                    if(acksDone("losB")){ logAcks("losB"); finishHost(); }
                    else if(ackTimeout()){ logAckTimeout("losB"); finishHost(); }
                }
                case "respawn:1" -> {
                    if(now >= waitUntilMs){ broadcast("spawn"); waitStep = 2; }
                }
                case "respawn:2" -> {
                    if(acksDone("spawn")){ logAcks("spawn"); killVictim(); writePin("A", victimName, "180,6"); waitStep = 3; framesAfterReady = 0; }
                    else if(ackTimeout()){ logAckTimeout("spawn"); killVictim(); writePin("A", victimName, "180,6"); waitStep = 3; framesAfterReady = 0; }
                }
                case "respawn:3" -> {
                    // wait a few frames so ELIMINATED HUD / no-unit state is observable, but before 60-delta respawn
                    Player vp = findPlayer(victimName);
                    framesAfterReady++;
                    if(vp == null || vp.unit() == null || vp.dead()){
                        if(framesAfterReady >= 10){
                            broadcast("eliminated");
                            waitStep = 4;
                            waitUntilMs = System.currentTimeMillis();
                        }
                    }
                }
                case "respawn:4" -> {
                    if(acksDone("eliminated")){ logAcks("eliminated"); waitStep = 5; }
                    else if(ackTimeout()){ logAckTimeout("eliminated"); waitStep = 5; }
                }
                case "respawn:5" -> {
                    // wait for victim to respawn as a Dagger at its core
                    Player vp = findPlayer(victimName);
                    if(vp != null && vp.unit() != null && !vp.dead()){
                        System.out.println("HOST_RESPAWN_OBSERVED victim=" + victimName + " unit=" + vp.unit().type.name + " team=" + vp.unit().team().id
                            + " pos=" + vp.unit().x + "," + vp.unit().y + " hp=" + vp.unit().health + " tick=" + state.tick + " ms=" + now);
                        unpinned.add(victimName); // keep victim at core, do not teleport back
                        // Give the respawned victim a normal on-screen aim target (west, 6 tiles from core,
                        // through the team-2 bay mouth into the outer ring corridor) so reticle/aim line render normally.
                        vp.unit().rotation(180f);
                        vp.unit().aim(vp.unit().x - 48f, vp.unit().y);
                        writePin("A", victimName, "180,6");
                        waitStep = 6;
                        waitUntilMs = now + 600;
                    }else if(now - waitStartMs > 15000){
                        System.out.println("HOST_RESPAWN_TIMEOUT victim=" + victimName + " unit=" + (vp == null ? "noplayer" : vp.unit()) + " deathTimer=" + (vp == null ? -1 : vp.deathTimer) + " tick=" + state.tick);
                        waitStep = 6; waitUntilMs = now + 300;
                    }
                }
                case "respawn:6" -> {
                    if(now >= waitUntilMs){ broadcast("respawned"); waitStep = 7; }
                }
                case "respawn:7" -> {
                    if(acksDone("respawned")){ logAcks("respawned"); killAllNonHost(); waitStep = 8; framesAfterReady = 0; }
                    else if(ackTimeout()){ logAckTimeout("respawned"); killAllNonHost(); waitStep = 8; framesAfterReady = 0; }
                }
                case "respawn:8" -> {
                    framesAfterReady++;
                    if(framesAfterReady >= 10 && pendingToken == null){ broadcast("lastdagger"); waitStep = 9; }
                }
                case "respawn:9" -> {
                    if(acksDone("lastdagger")){ logAcks("lastdagger"); finishHost(); }
                    else if(ackTimeout()){ logAckTimeout("lastdagger"); finishHost(); }
                }
                default -> {}
            }
            if(now - lastLogMs > 3000){
                lastLogMs = now;
                logStatus();
            }
        }catch(Throwable t){
            t.printStackTrace();
            System.exit(1);
        }
    }

    static final Set<String> unpinned = new HashSet<>();

    static void setupHost() throws Exception{
        started = true;
        startMs = System.currentTimeMillis();
        lastLogMs = startMs;
        new Fi(outDir).mkdirs();
        SaveIO.load(new Fi(mapPath));
        state.set(GameState.State.playing);
        state.rules.fog = false; state.rules.waves = false; state.rules.lighting = false;
        settings.put("fpscap", fpscap);
        renderer.drawWeather = false; renderer.pixelate = false;
        disableUI = false;
        settings.put("name", "HostOp");
        player.name = "HostOp";
        if(!player.isAdded()) player.add();
        Team t1 = Team.get(1);
        player.team(t1);
        CoreBuild core = state.teams.cores(t1).first();
        if(player.unit() == null) CoreBlock.playerSpawn(core.tile, player);
        System.out.println("HOST_SETUP map=" + mapPath + " mode=" + mode + " W=" + W + " H=" + H + " fpscap=" + fpscap
            + " unit=" + player.unit() + " tick=" + state.tick + " net.client=" + net.client() + " net.active=" + net.active());
        net.host(port);
        // deterministic team assignment by player name from scenario file
        netServer.assigner = (pl, existing) -> {
            Row r = rows.get(pl.name);
            if(r != null) return Team.get(r.team);
            Set<Integer> used = new HashSet<>();
            for(Player p : existing) used.add(p.team().id);
            used.add(1);
            for(int t = 1; t <= 8; t++) if(!used.contains(t)) return Team.get(t);
            return Team.get(8);
        };
        System.out.println("HOST_LISTENING port=" + port + " server=" + net.server() + " active=" + net.active() + " expected=" + expectedPlayers);
    }

    static boolean allReady(){
        if(Groups.player.size() < expectedPlayers) return false;
        for(Player p : Groups.player){
            if(p.unit() == null || p.dead()) return false;
        }
        return true;
    }

    static Player findPlayer(String name){
        for(Player p : Groups.player) if(p.name.equals(name)) return p;
        return null;
    }

    static Row rowFor(Player p){
        Row r = rows.get(p.name);
        return r != null ? r : rows.get("HostOp");
    }

    static void pinAll(String which, Set<String> skip){
        for(Player p : Groups.player){
            Unit u = p.unit();
            if(u == null || p.dead() || skip.contains(p.name)) continue;
            Row r = rowFor(p);
            float tx = which.equals("A") ? r.xA : r.xB;
            float ty = which.equals("A") ? r.yA : r.yB;
            float rot = which.equals("A") ? r.rotA : r.rotB;
            float wx = tx * 8f, wy = ty * 8f;
            u.set(wx, wy);
            u.rotation(rot);
            u.aim(wx + (float)Math.cos(Math.toRadians(rot)) * 80f, wy + (float)Math.sin(Math.toRadians(rot)) * 80f);
            u.vel.setZero();
        }
    }

    static String safe(String s){ return s.replaceAll("[^A-Za-z0-9_-]", "_"); }

    static void writePhase(String token) throws Exception{
        Path tmp = Path.of(sharedDir, "phase.tmp");
        Files.writeString(tmp, token, StandardCharsets.UTF_8);
        Files.move(tmp, phaseFile, StandardCopyOption.REPLACE_EXISTING);
    }

    static void writePin(String which, String skipName){
        writePin(which, skipName, null);
    }

    /** pin.txt format: <none|A|B>[!<skipName>[@<rotDeg>,<distTiles>]]
     *  The optional @rot,dist directive applies only to the skipped player locally: keep its own
     *  position (e.g. respawn at core) but aim normally so reticle/aim line are on-screen. */
    static void writePin(String which, String skipName, String aimSpec){
        try{
            Path tmp = Path.of(sharedDir, "pin.tmp");
            String txt = which + (skipName == null ? "" : "!" + skipName) + (aimSpec == null ? "" : "@" + aimSpec);
            Files.writeString(tmp, txt, StandardCharsets.UTF_8);
            Files.move(tmp, Path.of(sharedDir, "pin.txt"), StandardCopyOption.REPLACE_EXISTING);
        }catch(Exception e){ e.printStackTrace(); }
    }

    static void broadcast(String token) throws Exception{
        pendingToken = token;
        hostShotDone = false;
        waitingToken = token;
        waitStartMs = System.currentTimeMillis();
        long serverMarkers = state.markers.worldMarkers.size;
        System.out.println("HOST_PHASE_BEGIN token=" + token + " tick=" + state.tick + " players=" + Groups.player.size() + " units=" + Groups.unit.size()
            + " serverWorldMarkers=" + serverMarkers + " serverMapMarkers=" + state.markers.mapMarkers.size);
    }

    static int countAcks(String token){
        int n = 0;
        for(Player p : Groups.player){
            if(p.name.equals("HostOp")) continue;
            if(Files.exists(ackDir.resolve(token + "_" + safe(p.name) + ".ack"))) n++;
        }
        return n;
    }

    static int remoteCount(){
        int n = 0;
        for(Player p : Groups.player) if(!p.name.equals("HostOp")) n++;
        return n;
    }

    static boolean acksDone(String token){
        if(waitingToken == null || !waitingToken.equals(token)) return false;
        return countAcks(token) >= remoteCount();
    }

    static boolean ackTimeout(){
        return System.currentTimeMillis() - waitStartMs > 15000;
    }

    static void logAcks(String token) throws Exception{
        int got = countAcks(token);
        System.out.println("HOST_ACK token=" + token + " acks=" + got + "/" + remoteCount() + " tick=" + state.tick);
        logSnapshot("HOST_SNAPSHOT_" + token);
        waitingToken = null;
    }

    static void logAckTimeout(String token){
        System.out.println("HOST_ACK_TIMEOUT token=" + token + " acks=" + countAcks(token) + "/" + remoteCount() + " tick=" + state.tick);
        waitingToken = null;
    }

    static void logSnapshot(String tag){
        System.out.println(tag + " tick=" + state.tick + " players=" + Groups.player.size() + " units=" + Groups.unit.size()
            + " serverWorldMarkers=" + state.markers.worldMarkers.size + " serverMapMarkers=" + state.markers.mapMarkers.size
            + " mission=" + (state.rules.mission == null ? "null" : state.rules.mission.replace("\n", " | ")));
        for(Player p : Groups.player){
            Unit u = p.unit();
            System.out.println("  " + tag + ".player name=" + p.name + " team=" + p.team().id + " dead=" + p.dead()
                + " unit=" + (u == null ? "null" : (u.type.name + "#" + u.id + "@" + n(u.x) + "," + n(u.y) + " rot=" + n(u.rotation) + " hp=" + n(u.health)))
                + " deathTimer=" + n(p.deathTimer));
        }
    }

    static void logStatus(){
        System.out.println("HOST_STATUS frame=" + totalFrames + " tick=" + state.tick + " stage=" + stage + " step=" + waitStep
            + " players=" + Groups.player.size() + " units=" + Groups.unit.size()
            + " serverWorldMarkers=" + state.markers.worldMarkers.size + " serverMapMarkers=" + state.markers.mapMarkers.size
            + " mission=" + (state.rules.mission == null ? "null" : state.rules.mission.replace("\n", " | ")));
    }

    static void killVictim(){
        Player vp = findPlayer(victimName);
        if(vp == null || vp.unit() == null){
            System.out.println("HOST_KILL_SKIP victim=" + victimName + " not found or no unit");
            return;
        }
        Unit u = vp.unit();
        System.out.println("HOST_KILL victim=" + victimName + " unit=" + u.type.name + "#" + u.id + " at=" + n(u.x) + "," + n(u.y) + " hp=" + n(u.health) + " tick=" + state.tick);
        u.kill();
        waitStartMs = System.currentTimeMillis();
        framesAfterReady = 0;
    }

    static void killAllNonHost(){
        writePin("none", null, null);
        for(Player p : Groups.player){
            if(p.name.equals("HostOp")) continue;
            Unit u = p.unit();
            if(u != null && !p.dead()){
                System.out.println("HOST_KILL victim=" + p.name + " unit=" + u.type.name + "#" + u.id + " at=" + n(u.x) + "," + n(u.y) + " hp=" + n(u.health) + " tick=" + state.tick);
                u.kill();
            }
        }
        // stage remains 1 so live non-host units are pinned; dead players have no unit and are skipped
    }

    static void finishHost(){
        System.out.println("HOST_FINISH mode=" + mode + " tick=" + state.tick + " ms=" + (System.currentTimeMillis() - startMs));
        logSnapshot("HOST_FINAL");
        writePin("none", null, null);
        try{ writePhase("exit"); }catch(Exception ignored){}
        waitUntilMs = System.currentTimeMillis() + 1500;
        waitStep = 999;
        // exit after short grace period using a timer thread so update() keeps rendering/network alive
        new Thread(() -> {
            try{ Thread.sleep(1500); }catch(Exception ignored){}
            System.out.println("HOST_DONE");
            System.exit(0);
        }).start();
    }

    // ---------------- host local capture (same format as StageClient) ----------------
    static float layer(ObjectiveMarker m){
        try{ return drawLayerField.getFloat(m); }catch(Exception e){ return Float.NaN; }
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
                default -> { if(c < 0x20) sb.append(String.format("\\u%04x", (int)c)); else sb.append(c); }
            }
        }
        return sb.append('"').toString();
    }
    static String n(float f){ return (Float.isNaN(f) || Float.isInfinite(f)) ? "null" : String.format(Locale.ROOT, "%.4f", f); }
    static String n(double d){ return (Double.isNaN(d) || Double.isInfinite(d)) ? "null" : String.format(Locale.ROOT, "%.4f", d); }

    static String markerJson(ObjectiveMarker m){
        StringBuilder sb = new StringBuilder("{");
        sb.append("\"class\":").append(js(m.getClass().getSimpleName()));
        sb.append(",\"layer\":").append(n(layer(m)));
        sb.append(",\"world\":").append(m.world).append(",\"minimap\":").append(m.minimap).append(",\"light\":").append(m.light);
        sb.append(",\"autoscale\":").append(m.autoscale);
        if(m instanceof TextMarker t){
            sb.append(",\"text\":").append(js(t.text));
            sb.append(",\"x\":").append(n(t.pos == null ? Float.NaN : t.pos.x)).append(",\"y\":").append(n(t.pos == null ? Float.NaN : t.pos.y));
            sb.append(",\"fontSize\":").append(n(t.fontSize)).append(",\"flags\":").append(t.flags);
        }else if(m instanceof ShapeTextMarker t){
            sb.append(",\"text\":").append(js(t.text));
            sb.append(",\"x\":").append(n(t.pos == null ? Float.NaN : t.pos.x)).append(",\"y\":").append(n(t.pos == null ? Float.NaN : t.pos.y));
            sb.append(",\"radius\":").append(n(t.radius)).append(",\"fontSize\":").append(n(t.fontSize));
        }else if(m instanceof LineMarker l){
            sb.append(",\"x\":").append(n(l.pos == null ? Float.NaN : l.pos.x)).append(",\"y\":").append(n(l.pos == null ? Float.NaN : l.pos.y));
            sb.append(",\"ex\":").append(n(l.endPos == null ? Float.NaN : l.endPos.x)).append(",\"ey\":").append(n(l.endPos == null ? Float.NaN : l.endPos.y));
            sb.append(",\"stroke\":").append(n(l.stroke)).append(",\"outline\":").append(l.outline);
        }else if(m instanceof ShapeMarker s){
            sb.append(",\"x\":").append(n(s.pos == null ? Float.NaN : s.pos.x)).append(",\"y\":").append(n(s.pos == null ? Float.NaN : s.pos.y));
            sb.append(",\"radius\":").append(n(s.radius)).append(",\"stroke\":").append(n(s.stroke)).append(",\"fill\":").append(s.fill);
        }else if(m instanceof QuadMarker q){
            float minX = Float.MAX_VALUE, minY = Float.MAX_VALUE, maxX = -Float.MAX_VALUE, maxY = -Float.MAX_VALUE;
            int blackVerts = 0, verts = q.vertices == null ? 0 : q.vertices.length / 6;
            double[] vx = new double[4], vy = new double[4];
            for(int v = 0; v < 4; v++){
                float x = v < verts ? q.vertices[v * 6] : 0f, y = v < verts ? q.vertices[v * 6 + 1] : 0f, col = v < verts ? q.vertices[v * 6 + 2] : 0f;
                vx[v] = x; vy[v] = y;
                minX = Math.min(minX, x); maxX = Math.max(maxX, x); minY = Math.min(minY, y); maxY = Math.max(maxY, y);
                if(v < verts && (Float.floatToRawIntBits(col) & 0x00ffffff) == 0 && ((Float.floatToRawIntBits(col) >>> 24) & 0xff) == 0xff) blackVerts++;
            }
            sb.append(",\"verts\":").append(verts).append(",\"blackVerts\":").append(blackVerts);
            sb.append(",\"bounds\":[").append(n(minX)).append(",").append(n(minY)).append(",").append(n(maxX)).append(",").append(n(maxY)).append("]");
            sb.append(",\"v\":[");
            for(int v = 0; v < 4; v++){ if(v > 0) sb.append(','); sb.append('[').append(n(vx[v])).append(',').append(n(vy[v])).append(']'); }
            sb.append(']');
        }
        sb.append('}');
        return sb.toString();
    }

    static void doHostCapture(String token) throws Exception{
        long wall = System.currentTimeMillis();
        String base = token + "_HostOp";
        Path uiPath = Path.of(outDir, base + "_ui.png");
        Path worldPath = Path.of(outDir, base + "_world.png");
        Path jsonPath = Path.of(outDir, base + ".json");

        // UI frame immediately after super.update()
        Pixmap pui = ScreenUtils.getFrameBufferPixmap(0, 0, W, H, true);
        PixmapIO.writePng(new Fi(uiPath.toString()), pui);
        pui.dispose();

        Unit u = player.unit();
        boolean haveWorld = false;
        float wcx = Float.NaN, wcy = Float.NaN;
        if(u != null && state.isPlaying()){
            float ux = u.x, uy = u.y;
            float oldScale = renderer.camerascale, oldW = camera.width, oldH = camera.height;
            try{
                camera.position.set(ux, uy);
                renderer.camerascale = auditZoom;
                camera.width = W / auditZoom; camera.height = H / auditZoom;
                camera.update();
                Draw.proj(camera);
                renderer.draw();
                Draw.flush();
                Pixmap pw = ScreenUtils.getFrameBufferPixmap(0, 0, W, H, true);
                PixmapIO.writePng(new Fi(worldPath.toString()), pw);
                pw.dispose();
                haveWorld = true; wcx = ux; wcy = uy;
            }finally{
                renderer.camerascale = oldScale; camera.width = oldW; camera.height = oldH; camera.update();
            }
        }

        StringBuilder sb = new StringBuilder();
        sb.append("{\n");
        sb.append(" \"token\":").append(js(token)).append(",\n");
        sb.append(" \"role\":\"host\",\n");
        sb.append(" \"name\":\"HostOp\",\n");
        sb.append(" \"stageDir\":").append(js(stageDir)).append(",\n");
        sb.append(" \"wallTimeMs\":").append(wall).append(",\n");
        sb.append(" \"width\":").append(W).append(",\"height\":").append(H).append(",\"auditZoom\":").append(n(auditZoom)).append(",\n");
        sb.append(" \"stateTick\":").append(n(state.tick)).append(",\n");
        sb.append(" \"netClient\":").append(net.client()).append(",\"netServer\":").append(net.server()).append(",\"netActive\":").append(net.active()).append(",\n");
        sb.append(" \"playing\":").append(state.isPlaying()).append(",\n");
        sb.append(" \"playerName\":").append(js(player.name)).append(",\"playerTeam\":").append(player.team().id).append(",\"playerDead\":").append(player.dead()).append(",\n");
        sb.append(" \"deathTimer\":").append(n(player.deathTimer)).append(",\n");
        sb.append(" \"players\":").append(Groups.player.size()).append(",\"units\":").append(Groups.unit.size()).append(",\"buildings\":").append(Groups.build.size()).append(",\n");
        if(u != null){
            sb.append(" \"unit\":{\"id\":").append(u.id).append(",\"type\":").append(js(u.type.name)).append(",\"team\":").append(u.team().id)
              .append(",\"x\":").append(n(u.x)).append(",\"y\":").append(n(u.y)).append(",\"rotation\":").append(n(u.rotation))
              .append(",\"health\":").append(n(u.health)).append(",\"maxHealth\":").append(n(u.maxHealth)).append(",\"added\":").append(u.isAdded()).append("},\n");
        }else sb.append(" \"unit\":null,\n");
        sb.append(" \"uiCamera\":{\"x\":").append(n(camera.position.x)).append(",\"y\":").append(n(camera.position.y)).append(",\"width\":").append(n(camera.width)).append(",\"height\":").append(n(camera.height)).append("},\n");
        sb.append(" \"worldShot\":{\"ok\":").append(haveWorld).append(",\"camX\":").append(n(wcx)).append(",\"camY\":").append(n(wcy)).append(",\"zoom\":").append(n(auditZoom)).append("},\n");
        sb.append(" \"mission\":").append(js(state.rules.mission)).append(",\n");
        sb.append(" \"worldMarkerCount\":").append(state.markers.worldMarkers.size).append(",\n");
        sb.append(" \"mapMarkerCount\":").append(state.markers.mapMarkers.size).append(",\n");
        sb.append(" \"serverRoleNote\":\"HostOp local integrated-server player; markers in this process are host-local only and are never broadcast by the engine.\",\n");

        StringBuilder playersJson = new StringBuilder("[\n");
        boolean first = true;
        for(Player p : Groups.player){
            if(!first) playersJson.append(",\n");
            first = false;
            Unit pu = p.unit();
            playersJson.append("  {\"name\":").append(js(p.name)).append(",\"team\":").append(p.team().id).append(",\"dead\":").append(p.dead())
                .append(",\"deathTimer\":").append(n(p.deathTimer)).append(",\"unit\":");
            if(pu == null) playersJson.append("null");
            else playersJson.append("{\"id\":").append(pu.id).append(",\"type\":").append(js(pu.type.name)).append(",\"team\":").append(pu.team().id)
                .append(",\"x\":").append(n(pu.x)).append(",\"y\":").append(n(pu.y)).append(",\"rotation\":").append(n(pu.rotation)).append(",\"health\":").append(n(pu.health)).append("}");
            playersJson.append("}");
        }
        playersJson.append("\n ]");
        sb.append(" \"serverPlayers\":").append(playersJson).append(",\n");

        StringBuilder markers = new StringBuilder("[\n");
        first = true;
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
        sb.append(" \"screenshots\":{\"ui\":").append(js(uiPath.toAbsolutePath().toString().replace('\\', '/'))).append(",\"world\":")
          .append(haveWorld ? js(worldPath.toAbsolutePath().toString().replace('\\', '/')) : "null").append("}\n");
        sb.append("}\n");
        Files.writeString(jsonPath, sb.toString(), StandardCharsets.UTF_8);

        System.out.println("HOST_CAPTURE token=" + token + " tick=" + state.tick + " team=" + player.team().id
            + " unit=" + (u == null ? "null" : (u.type.name + "@" + n(u.x) + "," + n(u.y) + " rot=" + n(u.rotation) + " hp=" + n(u.health)))
            + " players=" + Groups.player.size() + " units=" + Groups.unit.size()
            + " markers=" + state.markers.worldMarkers.size + " mapMarkers=" + state.markers.mapMarkers.size
            + " mission=" + (state.rules.mission == null ? "null" : state.rules.mission.replace("\n", " | "))
            + " ui=" + uiPath.getFileName() + " world=" + (haveWorld ? worldPath.getFileName() : "none"));
    }
}
