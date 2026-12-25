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
import mindustry.game.MapObjectives;
import mindustry.game.MapObjectives.LineMarker;
import mindustry.game.MapObjectives.ObjectiveMarker;
import mindustry.game.MapObjectives.QuadMarker;
import mindustry.game.MapObjectives.ShapeMarker;
import mindustry.game.MapObjectives.ShapeTextMarker;
import mindustry.game.MapObjectives.TextMarker;
import mindustry.gen.Groups;
import mindustry.gen.Player;
import mindustry.gen.Unit;

import java.io.File;
import java.lang.reflect.Field;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;

import static arc.Core.*;
import static mindustry.Vars.*;

/**
 * Real Mindustry 160.8 remote client stage (hidden SDL window, isolated data dir).
 *
 * It joins a StageHost over loopback, follows the local Dagger with the native camera,
 * and reacts to phase tokens written by the host into sharedDir/phase.txt. For each
 * token it saves:
 *   - <outDir>/<token>_<name>_ui.png     full native frame (UI + world + local markers)
 *                                        captured right after super.update()
 *   - <outDir>/<token>_<name>_world.png  world-only frame (manual renderer.draw, fixed
 *                                        camera + audit zoom) for pixel audits
 *   - <outDir>/<token>_<name>.json       local player/unit/marker/mission diagnostics
 * and acknowledges via sharedDir/ack/<token>_<name>.ack.
 */
public class StageClient extends ClientLauncher{
    static String outDir, sharedDir, stageDir, playerName, safeName;
    static int port = 6567, W = 1280, H = 720, fpscap = 60;
    static float auditZoom = 3.0f;
    static long maxMs = 240000;
    static Path phaseFile, ackDir;
    static boolean connecting, connected;
    static String lastToken = "";
    static int totalFrames;
    static long startMs;
    static Field drawLayerField;
    static Path pinFile;

    static final class Row{
        String name; int team; float xA, yA, rotA, xB, yB, rotB;
    }
    static final Map<String, Row> rows = new LinkedHashMap<>();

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

    /** Local input pin: remote clients drive their own unit rotation/aim (sent to server in snapshots). */
    static void applyPin(Unit u){
        try{
            if(!Files.exists(pinFile)) return;
            String pin = Files.readString(pinFile, StandardCharsets.UTF_8).trim();
            if(pin.isEmpty() || pin.equals("none")) return;
            String aimSpec = null;
            int at = pin.indexOf('@');
            if(at >= 0){ aimSpec = pin.substring(at + 1); pin = pin.substring(0, at); }
            String which = pin; String skip = null;
            int bang = pin.indexOf('!');
            if(bang >= 0){ which = pin.substring(0, bang); skip = pin.substring(bang + 1); }
            if(playerName.equals(skip)){
                // Respawning/unpinned player: keep own position (core respawn), but aim normally like a
                // moused player so the HUD reticle/aim line are on-screen. Rotation is sent in snapshots.
                if(aimSpec != null && !aimSpec.isEmpty()){
                    String[] parts = aimSpec.split(",");
                    float rot = Float.parseFloat(parts[0]);
                    float distPx = Float.parseFloat(parts[1]) * 8f;
                    u.rotation(rot);
                    u.aim(u.x + (float)Math.cos(Math.toRadians(rot)) * distPx, u.y + (float)Math.sin(Math.toRadians(rot)) * distPx);
                }
                return;
            }
            Row r = rows.get(playerName);
            if(r == null) return;
            float tx = which.equals("B") ? r.xB : r.xA;
            float ty = which.equals("B") ? r.yB : r.yA;
            float rot = which.equals("B") ? r.rotB : r.rotA;
            // clients are authoritative over their own player unit position/rotation: stage locally,
            // snapshot then propagates it to the server so both sides agree.
            u.set(tx * 8f, ty * 8f);
            u.vel.setZero();
            u.rotation(rot);
            u.aim(tx * 8f + (float)Math.cos(Math.toRadians(rot)) * 80f, ty * 8f + (float)Math.sin(Math.toRadians(rot)) * 80f);
        }catch(Exception ignored){}
    }

    public static void main(String[] args){
        outDir = args[0];
        sharedDir = args[1];
        stageDir = args[2];
        playerName = args[3];
        port = Integer.parseInt(args[4]);
        if(args.length > 5) W = Integer.parseInt(args[5]);
        if(args.length > 6) H = Integer.parseInt(args[6]);
        if(args.length > 7) auditZoom = Float.parseFloat(args[7]);
        if(args.length > 8) fpscap = Integer.parseInt(args[8]);
        if(args.length > 9) maxMs = Long.parseLong(args[9]);
        safeName = playerName.replaceAll("[^A-Za-z0-9_-]", "_");
        phaseFile = Path.of(sharedDir, "phase.txt");
        pinFile = Path.of(sharedDir, "pin.txt");
        ackDir = Path.of(sharedDir, "ack");
        try{
            Files.createDirectories(ackDir);
            for(int tries = 0; tries < 100 && !Files.exists(Path.of(sharedDir, "scenario.tsv")); tries++) Thread.sleep(100);
            if(Files.exists(Path.of(sharedDir, "scenario.tsv"))) loadScenario(Path.of(sharedDir, "scenario.tsv"));
        }catch(Exception e){ e.printStackTrace(); }
        try{ drawLayerField = ObjectiveMarker.class.getDeclaredField("drawLayer"); drawLayerField.setAccessible(true); }catch(Exception e){ drawLayerField = null; }

        System.setProperty("mindustry.data.dir", new File(stageDir).getAbsolutePath());
        Version.init();
        new SdlApplication(new StageClient(), new SdlConfig(){{
            width = W; height = H; decorated = false; disableAudio = true; vSyncEnabled = false; initialVisible = false;
            glVersions = new int[][]{{4, 6}, {4, 5}, {3, 3}, {3, 2}, {2, 1}, {2, 0}};
        }});
    }

    @Override
    public void update(){
        // Transient "X has connected" chat toasts never fade in Mindustry; clear them with the
        // engine's own UI API before rendering so full native UI frames show clean Mission/HUD.
        if(clientLoaded && net.client()){
            try{ if(ui != null && ui.chatfrag != null) ui.chatfrag.clearMessages(); }catch(Throwable ignored){}
        }
        if(clientLoaded && net.client() && state.isPlaying() && player.unit() != null){
            Unit u = player.unit();
            applyPin(u);
            camera.position.set(u.x, u.y);
        }
        super.update();
        if(!clientLoaded) return;
        try{
            totalFrames++;
            if(!connecting){
                connecting = true;
                startMs = System.currentTimeMillis();
                new Fi(outDir).mkdirs();
                settings.put("fpscap", fpscap);
                settings.put("name", playerName);
                player.name = playerName;
                disableUI = false;
                System.out.println("CLIENT_BEGIN name=" + playerName + " port=" + port + " W=" + W + " H=" + H + " auditZoom=" + auditZoom + " fpscap=" + fpscap);
                logic.reset();
                net.reset();
                netClient.beginConnecting();
                net.connect("127.0.0.1", port, () -> System.out.println("CLIENT_CONNECT_CB name=" + playerName + " net.client=" + net.client()));
            }
            if(!connected && net.client() && state.isPlaying()){
                connected = true;
                System.out.println("CLIENT_CONNECTED name=" + playerName + " frame=" + totalFrames + " team=" + player.team().id + " unit=" + player.unit());
            }
            if(connected && state.isPlaying()){
                String token = readPhase();
                if(token != null && !token.isEmpty() && !token.equals(lastToken)){
                    lastToken = token;
                    if(token.equals("exit")){
                        System.out.println("CLIENT_EXIT name=" + playerName + " frame=" + totalFrames);
                        System.exit(0);
                    }
                    capture(token);
                }
            }
            if(totalFrames % 300 == 0){
                Unit u = player.unit();
                System.out.println("CLIENT_STATUS name=" + playerName + " frame=" + totalFrames + " net.client=" + net.client() + " playing=" + state.isPlaying()
                    + " team=" + player.team().id + " unit=" + (u == null ? "null" : (u.type.name + "@" + u.x + "," + u.y + " rot=" + u.rotation))
                    + " markers=" + state.markers.worldMarkers.size + " mapMarkers=" + state.markers.mapMarkers.size
                    + " tick=" + state.tick + " ms=" + (System.currentTimeMillis() - startMs));
            }
            if(System.currentTimeMillis() - startMs > maxMs){
                System.out.println("CLIENT_TIMEOUT name=" + playerName + " frame=" + totalFrames + " connected=" + connected + " net.client=" + net.client() + " playing=" + state.isPlaying());
                System.exit(2);
            }
        }catch(Throwable t){
            t.printStackTrace();
            System.exit(1);
        }
    }

    static String readPhase(){
        try{
            if(!Files.exists(phaseFile)) return null;
            return Files.readString(phaseFile, StandardCharsets.UTF_8).trim();
        }catch(Exception e){
            return null;
        }
    }

    static float layer(ObjectiveMarker m){
        if(drawLayerField == null || m == null) return Float.NaN;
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
                default -> {
                    if(c < 0x20) sb.append(String.format("\\u%04x", (int)c));
                    else sb.append(c);
                }
            }
        }
        return sb.append('"').toString();
    }

    static String n(float f){
        if(Float.isNaN(f) || Float.isInfinite(f)) return "null";
        return String.format(Locale.ROOT, "%.4f", f);
    }

    static String n(double d){
        if(Double.isNaN(d) || Double.isInfinite(d)) return "null";
        return String.format(Locale.ROOT, "%.4f", d);
    }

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
                minX = Math.min(minX, x); maxX = Math.max(maxX, x);
                minY = Math.min(minY, y); maxY = Math.max(maxY, y);
                if((Float.floatToRawIntBits(col) & 0x00ffffff) == 0 && ((Float.floatToRawIntBits(col) >>> 24) & 0xff) == 0xff) blackVerts++;
            }
            sb.append(",\"verts\":").append(verts).append(",\"blackVerts\":").append(blackVerts);
            sb.append(",\"bounds\":[").append(n(minX)).append(",").append(n(minY)).append(",").append(n(maxX)).append(",").append(n(maxY)).append("]");
            sb.append(",\"v\":[");
            for(int v = 0; v < 4; v++){
                if(v > 0) sb.append(',');
                sb.append('[').append(n(vx[v])).append(',').append(n(vy[v])).append(']');
            }
            sb.append(']');
        }
        sb.append('}');
        return sb.toString();
    }

    static void capture(String token) throws Exception{
        long wall = System.currentTimeMillis();
        String base = token + "_" + safeName;
        Path uiPath = Path.of(outDir, base + "_ui.png");
        Path worldPath = Path.of(outDir, base + "_world.png");
        Path jsonPath = Path.of(outDir, base + ".json");

        // 1) UI frame MUST be grabbed immediately after super.update(), before any other draw.
        Pixmap pui = ScreenUtils.getFrameBufferPixmap(0, 0, W, H, true);
        PixmapIO.writePng(new Fi(uiPath.toString()), pui);
        pui.dispose();

        Unit u = player.unit();
        boolean haveWorld = false;
        float worldCamX = Float.NaN, worldCamY = Float.NaN;
        if(u != null && state.isPlaying()){
            float ux = u.x, uy = u.y;
            float oldScale = renderer.camerascale;
            float oldW = camera.width, oldH = camera.height;
            try{
                camera.position.set(ux, uy);
                renderer.camerascale = auditZoom;
                camera.width = W / auditZoom;
                camera.height = H / auditZoom;
                camera.update();
                Draw.proj(camera);
                renderer.draw();
                Draw.flush();
                Pixmap pw = ScreenUtils.getFrameBufferPixmap(0, 0, W, H, true);
                PixmapIO.writePng(new Fi(worldPath.toString()), pw);
                pw.dispose();
                haveWorld = true;
                worldCamX = ux; worldCamY = uy;
                System.out.println("CLIENT_WORLDSHOT name=" + playerName + " token=" + token + " unit=" + u.type.name + " at=" + ux + "," + uy + " rot=" + u.rotation + " zoom=" + auditZoom);
            }finally{
                renderer.camerascale = oldScale;
                camera.width = oldW; camera.height = oldH;
                camera.update();
            }
        }

        // 2) Diagnostics (after UI frame was already safely stored)
        StringBuilder sb = new StringBuilder();
        sb.append("{\n");
        sb.append(" \"token\":").append(js(token)).append(",\n");
        sb.append(" \"role\":\"client\",\n");
        sb.append(" \"name\":").append(js(playerName)).append(",\n");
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
        }else{
            sb.append(" \"unit\":null,\n");
        }
        sb.append(" \"uiCamera\":{\"x\":").append(n(camera.position.x)).append(",\"y\":").append(n(camera.position.y)).append(",\"width\":").append(n(camera.width)).append(",\"height\":").append(n(camera.height)).append("},\n");
        sb.append(" \"worldShot\":{\"ok\":").append(haveWorld).append(",\"camX\":").append(n(worldCamX)).append(",\"camY\":").append(n(worldCamY)).append(",\"zoom\":").append(n(auditZoom)).append("},\n");
        sb.append(" \"mission\":").append(js(state.rules.mission)).append(",\n");
        sb.append(" \"worldMarkerCount\":").append(state.markers.worldMarkers.size).append(",\n");
        sb.append(" \"mapMarkerCount\":").append(state.markers.mapMarkers.size).append(",\n");

        // world markers detail: all non-quad markers; quads summarized + full vertices for layer>=156 quads
        StringBuilder markers = new StringBuilder("[\n");
        boolean first = true;
        for(ObjectiveMarker m : state.markers.worldMarkers){
            if(!first) markers.append(",\n");
            first = false;
            markers.append("  ").append(markerJson(m));
        }
        markers.append("\n ]");
        sb.append(" \"worldMarkers\":").append(markers).append(",\n");

        StringBuilder mapMarkers = new StringBuilder("[\n");
        first = true;
        for(ObjectiveMarker m : state.markers.mapMarkers){
            if(!first) mapMarkers.append(",\n");
            first = false;
            mapMarkers.append("  ").append(markerJson(m));
        }
        mapMarkers.append("\n ]");
        sb.append(" \"mapMarkers\":").append(mapMarkers).append(",\n");

        sb.append(" \"screenshots\":{\"ui\":").append(js(uiPath.toAbsolutePath().toString().replace('\\', '/'))).append(",\"world\":")
          .append(haveWorld ? js(worldPath.toAbsolutePath().toString().replace('\\', '/')) : "null").append("}\n");
        sb.append("}\n");
        Files.writeString(jsonPath, sb.toString(), StandardCharsets.UTF_8);

        // 3) Ack
        Path tmp = ackDir.resolve(base + ".ack.tmp");
        Path ack = ackDir.resolve(base + ".ack");
        Files.writeString(tmp, "OK token=" + token + " name=" + playerName + " tick=" + state.tick + " unit=" + (u == null ? "null" : u.type.name) + " ui=" + uiPath.getFileName() + " world=" + (haveWorld ? worldPath.getFileName() : "none"), StandardCharsets.UTF_8);
        Files.move(tmp, ack, StandardCopyOption.REPLACE_EXISTING);

        System.out.println("CLIENT_CAPTURE name=" + playerName + " token=" + token + " tick=" + state.tick + " team=" + player.team().id
            + " unit=" + (u == null ? "null" : (u.type.name + "@" + n(u.x) + "," + n(u.y) + " rot=" + n(u.rotation) + " hp=" + n(u.health)))
            + " players=" + Groups.player.size() + " units=" + Groups.unit.size()
            + " markers=" + state.markers.worldMarkers.size + " mapMarkers=" + state.markers.mapMarkers.size
            + " mission=" + state.rules.mission.replace("\n", " | ")
            + " ui=" + uiPath.getFileName() + " world=" + (haveWorld ? worldPath.getFileName() : "none"));
    }
}
