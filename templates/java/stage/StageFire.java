import arc.Core;
import arc.Events;
import arc.files.Fi;
import arc.graphics.Pixmap;
import arc.graphics.PixmapIO;
import arc.graphics.g2d.Draw;
import arc.util.ScreenUtils;
import arc.util.Time;
import arc.backend.sdl.SdlApplication;
import arc.backend.sdl.SdlConfig;
import mindustry.ClientLauncher;
import mindustry.core.GameState;
import mindustry.core.Version;
import mindustry.entities.bullet.BulletType;
import mindustry.game.EventType;
import mindustry.game.Team;
import mindustry.gen.Groups;
import mindustry.gen.Unit;
import mindustry.io.SaveIO;
import mindustry.type.UnitType;
import mindustry.type.Weapon;
import mindustry.world.Tile;
import mindustry.world.blocks.storage.CoreBlock;
import mindustry.world.blocks.storage.CoreBlock.CoreBuild;

import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

import static arc.Core.*;
import static mindustry.Vars.*;

/**
 * Real Mindustry 160.8 engine weapon-firing scenarios in a single hidden ClientLauncher stage.
 *
 * Args: mapPath outDir stageDir prefix mode   (mode: "full" = lethal + wall, "lethal" = lethal only)
 *
 * Everything is real engine simulation: SaveIO-loaded map + embedded DataPatch, real Dagger
 * weapon mounts, real bullets, real unit damage/death, manually stepped via logic.update() with
 * Time.delta=1. Each scenario logs per-tick BulletCreateEvent/UnitDestroyEvent/bullet positions,
 * health transitions, mount shots, and writes raw before/shot/flight/after screenshots via the real
 * renderer (including the map's own local fog/HUD world markers).
 */
public class StageFire extends ClientLauncher{
    static String mapPath, outDir, stageDir, prefix = "default", mode = "full";
    static int W = 1280, H = 720;
    static final List<String> bulletEvents = new ArrayList<>();
    static final List<String> unitEvents = new ArrayList<>();
    static StringBuilder log = new StringBuilder();

    public static void main(String[] args){
        mapPath = args[0]; outDir = args[1]; stageDir = args[2];
        if(args.length > 3) prefix = args[3];
        if(args.length > 4) mode = args[4];
        System.setProperty("mindustry.data.dir", new File(stageDir).getAbsolutePath());
        Version.init();
        new SdlApplication(new StageFire(), new SdlConfig(){{
            width = W; height = H; decorated = false; disableAudio = true; vSyncEnabled = false; initialVisible = false;
            glVersions = new int[][]{{4, 6}, {4, 5}, {3, 3}, {3, 2}, {2, 1}, {2, 0}};
        }});
    }

    @Override
    public void update(){
        super.update();
        if(clientLoaded){
            try{ work(); }catch(Throwable t){ t.printStackTrace(); System.exit(1); }
            System.exit(0);
        }
    }

    static void out(String s){
        System.out.println(s);
        log.append(s).append('\n');
    }

    static String n(float f){ return (Float.isNaN(f) || Float.isInfinite(f)) ? "null" : String.format(Locale.ROOT, "%.3f", f); }

    static void ticks(int count){
        Time.setDeltaProvider(() -> 1f);
        state.rules.canGameOver = false;
        for(int i = 0; i < count; i++){
            asyncCore.begin();
            logic.update();
            asyncCore.end();
        }
    }

    static void shot(String name, float cx, float cy, float z){
        float oldScale = renderer.camerascale, oldW = camera.width, oldH = camera.height;
        try{
            camera.position.set(cx, cy);
            renderer.camerascale = z;
            camera.width = W / z; camera.height = H / z;
            camera.update();
            Draw.proj(camera);
            renderer.draw();
            Draw.flush();
            Pixmap p = ScreenUtils.getFrameBufferPixmap(0, 0, W, H, true);
            PixmapIO.writePng(new Fi(outDir + "/" + prefix + "_" + name + ".png"), p);
            p.dispose();
        }finally{
            renderer.camerascale = oldScale; camera.width = oldW; camera.height = oldH; camera.update();
        }
        String msg = "FIRE_SHOT file=" + prefix + "_" + name + ".png tick=" + n((float)state.tick) + " cam=" + n(cx) + "," + n(cy) + " zoom=" + n(z)
            + " bullets=" + Groups.bullet.size() + " units=" + Groups.unit.size();
        out(msg);
    }

    static boolean air(int x, int y){
        Tile t = world.tile(x, y);
        return t != null && t.block() == mindustry.content.Blocks.air;
    }

    static String blockName(int x, int y){
        Tile t = world.tile(x, y);
        return t == null || t.block() == null ? "null" : t.block().name;
    }

    static boolean wall(int x, int y){
        Tile t = world.tile(x, y);
        return t != null && t.block() instanceof mindustry.world.blocks.environment.StaticWall;
    }

    static void verifyCorridorRow(String tag, int x0, int x1, int yLow, int yHigh){
        boolean ok = true;
        int bad = 0;
        for(int x = x0; x <= x1; x++){
            for(int y = yLow; y <= yHigh; y++){
                if(!air(x, y)){ bad++; ok = false; if(bad <= 6) out("GEOMETRY_BAD tag=" + tag + " tile=" + x + "," + y + " block=" + blockName(x, y)); }
            }
        }
        // side walls directly beside P (20), E1 (26), E2 (29) must be natural wall on both sides
        for(int x : new int[]{20, 26, 29}){
            if(!wall(x, yLow - 1) || !wall(x, yHigh + 1)){
                bad++; ok = false;
                out("GEOMETRY_BAD_WALL tag=" + tag + " x=" + x + " below=" + blockName(x, yLow - 1) + " above=" + blockName(x, yHigh + 1));
            }
        }
        out("GEOMETRY tag=" + tag + " corridorRows=" + yLow + "," + yHigh + " x=" + x0 + ".." + x1 + " ok=" + ok + " bad=" + bad
            + " sampleFloor=" + blockName(26, yLow) + "/" + blockName(26, yHigh)
            + " sampleWallBelow=" + blockName(26, yLow - 1) + " sampleWallAbove=" + blockName(26, yHigh + 1));
    }

    static String bulletList(){
        StringBuilder sb = new StringBuilder("[");
        boolean first = true;
        for(var b : Groups.bullet){
            if(!first) sb.append(';');
            first = false;
            sb.append(b.type == null ? "?" : (b.type.getClass().getSimpleName() + ":dmg=" + n(b.damage) + ":x=" + n(b.x) + ",y=" + n(b.y) + ":v=" + n(b.vel.x) + "," + n(b.vel.y) + ":t=" + n(b.time)));
        }
        return sb.append(']').toString();
    }

    static String unitState(Unit u){
        if(u == null) return "null";
        return "{added=" + u.isAdded() + ",dead=" + u.dead() + ",hp=" + n(u.health) + ",max=" + n(u.maxHealth) + ",team=" + (u.team() == null ? "null" : u.team().id)
            + ",x=" + n(u.x) + ",y=" + n(u.y) + ",id=" + u.id + "}";
    }

    static void logGun(Unit p, String tag){
        StringBuilder sb = new StringBuilder(tag + " mounts=" + p.mounts.length);
        for(int i = 0; i < p.mounts.length; i++){
            var m = p.mounts[i];
            sb.append(" | m").append(i).append("[reload=").append(n(m.reload)).append(",shoot=").append(m.shoot).append(",warmup=").append(n(m.warmup))
              .append(",totalShots=").append(m.totalShots).append(",rot=").append(n(m.rotation)).append("]");
        }
        out(sb.toString());
    }

    static Unit spawnEnemy(Team team, float x, float y, List<Unit> enemies){
        UnitType dt = mindustry.content.UnitTypes.dagger;
        Unit e = dt.create(team);
        e.set(x, y);
        e.add();
        e.team(team);
        // keep targets completely passive: weapons parked on effectively infinite cooldown (and pinned each tick)
        for(var m : e.mounts){ m.reload = 1e9f; m.shoot = false; }
        e.rotation(180f);
        e.vel.setZero();
        e.health = e.maxHealth;
        e.aim(x - 60f, y);
        enemies.add(e);
        return e;
    }

    static void clearEnemies(List<Unit> enemies){
        for(Unit e : enemies){
            try{ if(e != null && e.isAdded()) e.remove(); }catch(Throwable ignored){}
        }
        enemies.clear();
        try{ Groups.bullet.clear(); }catch(Throwable ignored){}
    }

    static class LoopResult{
        int shotTick = -1, shotCount = 0, ticksRun = 0;
        float e1FinalHp = Float.NaN; boolean e1Added = false, e1Dead = true;
        float e2FinalHp = Float.NaN; boolean e2Added = false, e2Dead = true;
        float lastBulletX = Float.NaN, lastBulletY = Float.NaN; float maxBulletX = -Float.MAX_VALUE;
        float lastBulletVx = Float.NaN, lastBulletVy = Float.NaN;
        int lastBulletTick = -1;
        float bulletSpawnX = Float.NaN;
    }

    static LoopResult runFireLoop(String scenario, Unit p, Unit t1, Unit t2, float aimX, float aimY, float camX, float camY, float camZ,
                                   int idleTicks, int maxTicks, int captureAfter) throws Exception{
        // Stage the renderer camera before the logic ticks so the map's own camera-relative HUD
        // TextMarkers are laid out for this exact view (top/bottom bands, not over the action).
        camera.position.set(camX, camY);
        renderer.camerascale = camZ;
        camera.width = W / camZ; camera.height = H / camZ;
        camera.update();
        // idle settle ticks so candidate fog/HUD markers are generated at the staged position
        for(int i = 0; i < idleTicks; i++){
            p.set(p.x, p.y);
            p.vel.setZero();
            p.rotation(0f);
            p.aim(aimX, aimY);
            p.controlWeapons(false, false);
            ticks(1);
        }
        out("FIRE_BEFORE scenario=" + scenario + " tick=" + n((float)state.tick) + " p=" + unitState(p) + " t1=" + unitState(t1) + " t2=" + unitState(t2) + " bullets=" + Groups.bullet.size());
        logGun(p, "FIRE_BEFORE_GUN scenario=" + scenario);
        shot(scenario + "_before", camX, camY, camZ);

        bulletEvents.clear();
        unitEvents.clear();
        LoopResult res = new LoopResult();
        int lastShotK = -1;
        int pTicks = 0;
        boolean shotCaptured = false, flightCaptured = false, afterCaptured = false;
        float px = p.x, py = p.y;
        float t1x = t1 == null ? 0f : t1.x, t1y = t1 == null ? 0f : t1.y;
        float t2x = t2 == null ? 0f : t2.x, t2y = t2 == null ? 0f : t2.y;
        int m0Prev = p.mounts[0].totalShots, m1Prev = p.mounts[1].totalShots;
        for(int k = 1; k <= maxTicks; k++){
            pTicks = k;
            p.set(px, py);
            p.vel.setZero();
            p.rotation(0f);
            p.aim(aimX, aimY);
            // hold fire only until the first shot leaves the barrel; then release so only ONE shot is fired
            p.controlWeapons(lastShotK < 0, lastShotK < 0);
            if(t1 != null && t1.isAdded()){ t1.set(t1x, t1y); t1.vel.setZero(); }
            if(t2 != null && t2.isAdded()){ t2.set(t2x, t2y); t2.vel.setZero(); }
            ticks(1);
            int m0Now = p.mounts[0].totalShots, m1Now = p.mounts[1].totalShots;
            int newShots = (m0Now - m0Prev) + (m1Now - m1Prev);
            if(newShots > 0){
                res.shotCount += newShots;
                out("FIRE_EVENT scenario=" + scenario + " k=" + k + " ShotFired newShots=" + newShots + " m0Delta=" + (m0Now - m0Prev) + " m1Delta=" + (m1Now - m1Prev)
                    + " m0Total=" + m0Now + " m1Total=" + m1Now + " bullets=" + bulletList());
                if(lastShotK < 0){
                    lastShotK = k;
                    res.shotTick = k;
                }
                m0Prev = m0Now; m1Prev = m1Now;
            }
            if(!unitEvents.isEmpty()){
                for(String ev : unitEvents) out("FIRE_EVENT scenario=" + scenario + " k=" + k + " " + ev);
                unitEvents.clear();
            }
            StringBuilder line = new StringBuilder();
            line.append("FIRE_TICK scenario=").append(scenario).append(" k=").append(k).append(" tick=").append(n((float)state.tick))
                .append(" p.hp=").append(n(p.health)).append(" p.rot=").append(n(p.rotation))
                .append(" mount0[shots=").append(p.mounts[0].totalShots).append(",reload=").append(n(p.mounts[0].reload)).append(",shoot=").append(p.mounts[0].shoot).append("]")
                .append(" mount1[shots=").append(p.mounts[1].totalShots).append(",reload=").append(n(p.mounts[1].reload)).append("]")
                .append(" t1=").append(unitState(t1)).append(" t2=").append(unitState(t2))
                .append(" bullets=").append(bulletList());
            out(line.toString());

            // track bullet motion
            boolean anyBullet = false;
            for(var b : Groups.bullet){
                anyBullet = true;
                res.lastBulletX = b.x; res.lastBulletY = b.y; res.lastBulletTick = k;
                res.lastBulletVx = b.vel.x; res.lastBulletVy = b.vel.y;
                res.maxBulletX = Math.max(res.maxBulletX, b.x);
                if(Float.isNaN(res.bulletSpawnX) && lastShotK == k) res.bulletSpawnX = b.x;
            }
            if(lastShotK > 0 && !shotCaptured && anyBullet){
                shotCaptured = true;
                shot(scenario + "_shot", camX, camY, camZ);
            }
            if(lastShotK > 0 && !flightCaptured && k >= lastShotK + 2 && anyBullet){
                flightCaptured = true;
                shot(scenario + "_flight", camX, camY, camZ);
            }
            if(lastShotK > 0 && k >= lastShotK + captureAfter && !anyBullet){
                if(!flightCaptured){ flightCaptured = true; shot(scenario + "_flight", camX, camY, camZ); }
                afterCaptured = true;
                shot(scenario + "_after", camX, camY, camZ);
                break;
            }
            if(lastShotK > 0 && k >= lastShotK + 40){
                // fallback break
                break;
            }
        }
        p.controlWeapons(false, false);
        ticks(2);
        res.e1FinalHp = t1 == null ? Float.NaN : t1.health;
        res.e1Added = t1 != null && t1.isAdded();
        res.e1Dead = t1 == null || t1.dead() || t1.health <= 0f;
        res.e2FinalHp = t2 == null ? Float.NaN : t2.health;
        res.e2Added = t2 != null && t2.isAdded();
        res.e2Dead = t2 == null || t2.dead() || t2.health <= 0f;
        res.ticksRun = pTicks;
        if(!afterCaptured) shot(scenario + "_after", camX, camY, camZ);
        float nextX = Float.isNaN(res.lastBulletX) ? Float.NaN : res.lastBulletX + (Float.isNaN(res.lastBulletVx) ? 0f : res.lastBulletVx);
        float nextY = Float.isNaN(res.lastBulletY) ? Float.NaN : res.lastBulletY + (Float.isNaN(res.lastBulletVy) ? 0f : res.lastBulletVy);
        out("RESULT scenario=" + scenario + " prefix=" + prefix + " shotCount=" + res.shotCount + " shotTick=" + res.shotTick
            + " ticksRun=" + res.ticksRun + " t1=" + unitState(t1) + " t2=" + unitState(t2)
            + " lastBulletX=" + n(res.lastBulletX) + " maxBulletX=" + n(res.maxBulletX) + " lastBulletTick=" + res.lastBulletTick
            + " lastBulletY=" + n(res.lastBulletY) + " lastBulletVx=" + n(res.lastBulletVx) + " lastBulletVy=" + n(res.lastBulletVy)
            + " nextStepX=" + n(nextX) + " nextStepY=" + n(nextY) + " nextStepTile=" + (Float.isNaN(nextX) ? "null" : (Math.round(nextX / 8f) + "," + Math.round(nextY / 8f)))
            + " bulletsRemaining=" + Groups.bullet.size() + " p=" + unitState(p));
        logGun(p, "RESULT_GUN scenario=" + scenario);
        return res;
    }

    static void work() throws Exception{
        new Fi(outDir).mkdirs();
        SaveIO.load(new Fi(mapPath));
        state.set(GameState.State.playing);
        state.rules.fog = false; state.rules.waves = false; state.rules.lighting = false;
        state.rules.canGameOver = false;
        disableUI = true;
        renderer.drawWeather = false; renderer.pixelate = false;
        settings.put("name", "Trigger");
        player.name = "Trigger";
        if(!player.isAdded()) player.add();
        Team t1 = Team.get(1);
        player.team(t1);
        CoreBuild core = state.teams.cores(t1).first();
        if(player.unit() == null) CoreBlock.playerSpawn(core.tile, player);
        Unit p = player.unit();
        if(p == null) throw new IllegalStateException("no player unit after CoreBlock.playerSpawn");

        out("FIRE_STAGE map=" + mapPath + " prefix=" + prefix + " mode=" + mode + " outDir=" + outDir);
        out("FIRE_RUNTIME build=" + Version.build + " number=" + Version.number + " modifier=" + Version.modifier);
        var cb = (CoreBlock) mindustry.content.Blocks.coreShard;
        out("FIRE_PATCH core.unitType=" + (cb.unitType == null ? "null" : cb.unitType.name) + " core.solid=" + cb.solid + " core.teamPassable=" + cb.teamPassable
            + " core.underBullets=" + cb.underBullets + " core.health=" + cb.health + " patches=" + state.data.getPatches().size
            + " patchError=" + (state.data.getPatches().size > 0 && state.data.getPatches().first().error)
            + " patchWarnings=" + (state.data.getPatches().size > 0 ? state.data.getPatches().first().warnings : "none"));
        UnitType dag = mindustry.content.UnitTypes.dagger;
        out("FIRE_DAGGER health=" + dag.health + " speed=" + dag.speed + " hitSize=" + dag.hitSize + " weapons=" + dag.weapons.size);
        for(int i = 0; i < dag.weapons.size; i++){
            Weapon w = dag.weapons.get(i);
            BulletType b = w.bullet;
            out("FIRE_WEAPON[" + i + "] name=" + w.name + " reload=" + w.reload + " rotate=" + w.rotate + " x=" + w.x + " y=" + w.y
                + " bullet=" + b.getClass().getName() + " damage=" + b.damage + " speed=" + b.speed + " lifetime=" + b.lifetime
                + " pierce=" + b.pierce + " pierceCap=" + b.pierceCap + " pierceBuilding=" + b.pierceBuilding
                + " removeAfterPierce=" + b.removeAfterPierce + " buildingDamageMultiplier=" + b.buildingDamageMultiplier
                + " collidesTiles=" + b.collidesTiles + " collideTerrain=" + b.collideTerrain + " hitSize=" + b.hitSize);
        }

        // Event hooks (real engine events)
        Events.on(EventType.BulletCreateEvent.class, e -> {
            var b = e.bullet;
            bulletEvents.add("BulletCreate bullet=" + b + " type=" + (b.type == null ? "null" : b.type.getClass().getName())
                + " damage=" + n(b.damage) + " x=" + n(b.x) + " y=" + n(b.y) + " vel=" + n(b.vel.x) + "," + n(b.vel.y)
                + " team=" + (b.team == null ? "null" : b.team.id) + " owner=" + b.owner);
        });
        Events.on(EventType.UnitDestroyEvent.class, e -> {
            Unit u = e.unit;
            unitEvents.add("UnitDestroy unit=" + (u == null ? "null" : (u.type.name + "#" + u.id + " team=" + (u.team() == null ? "?" : u.team().id) + " hp=" + n(u.health) + " x=" + n(u.x) + "," + n(u.y) + " dead=" + u.dead())));
        });

        List<Unit> enemies = new ArrayList<>();
        Time.setDeltaProvider(() -> 1f);

        // ================= scenario "lethal": P -> E1 -> E2 in a straight 2-wide corridor, no wall between =================
        verifyCorridorRow("lethal", 18, 32, 70, 71);
        Unit e1 = spawnEnemy(Team.get(2), 26f * 8f, 70.5f * 8f, enemies);
        Unit e2 = spawnEnemy(Team.get(2), 29f * 8f, 70.5f * 8f, enemies);
        out("FIRE_SPAWN scenario=lethal e1=" + unitState(e1) + " e2=" + unitState(e2));
        p.set(20f * 8f, 70.5f * 8f);
        p.vel.setZero();
        p.rotation(0f);
        p.aim(e1.x, e1.y);
        p.controlWeapons(false, false);
        LoopResult lethal = runFireLoop("lethal", p, e1, e2, e1.x, e1.y, (20f + 29f) / 2f * 8f, 70.5f * 8f, 8.0f, 4, 80, 10);
        out("CHECK lethal shotCount=" + lethal.shotCount + " e1Dead=" + lethal.e1Dead + " e1Added=" + lethal.e1Added + " e1Hp=" + n(lethal.e1FinalHp)
            + " e2Untouched=" + (!lethal.e2Dead && lethal.e2Added && Math.abs(lethal.e2FinalHp - 150f) < 0.01f) + " e2Hp=" + n(lethal.e2FinalHp)
            + " bulletRemaining=" + Groups.bullet.size());
        clearEnemies(enemies);

        if(mode.equals("full") || mode.equals("wall")){
            // ================= scenario "wall": wall column x=10..19 separates shooter (x=8,9 corridor) from target (x=20,21 corridor) =================
            boolean geoOk = true;
            for(int y = 44; y <= 45; y++){
                for(int x = 8; x <= 9; x++) if(!air(x, y)) geoOk = false;
                for(int x = 10; x <= 19; x++) if(!wall(x, y)) geoOk = false;
                for(int x = 20; x <= 21; x++) if(!air(x, y)) geoOk = false;
            }
            out("GEOMETRY tag=wall centerRow=y44,45 shooterX=8,9 wallX=10..19 targetX=20,21 ok=" + geoOk
                + " sampleFloor=" + blockName(8, 44) + "/" + blockName(9, 45) + " sampleWall=" + blockName(12, 44) + "/" + blockName(15, 45)
                + " sampleTargetFloor=" + blockName(20, 44) + "/" + blockName(21, 45));
            if(!geoOk) throw new IllegalStateException("wall geometry mismatch on candidate map");
            Unit e3 = spawnEnemy(Team.get(2), 20.5f * 8f, 44.5f * 8f, enemies);
            out("FIRE_SPAWN scenario=wall e3=" + unitState(e3));
            p.set(8.5f * 8f, 44.5f * 8f);
            p.vel.setZero();
            p.rotation(0f);
            p.aim(e3.x, e3.y);
            p.controlWeapons(false, false);
            // wait for mount reload after the previous shot while keeping aim at the target behind the wall
            LoopResult wallRes = runFireLoop("wall", p, e3, null, e3.x, e3.y, 14f * 8f, 44.5f * 8f, 8.0f, 34, 90, 8);
            out("CHECK wall shotCount=" + wallRes.shotCount + " targetUntouched=" + (!wallRes.e1Dead && wallRes.e1Added && Math.abs(wallRes.e1FinalHp - 150f) < 0.01f)
                + " targetHp=" + n(wallRes.e1FinalHp) + " maxBulletX=" + n(wallRes.maxBulletX) + " lastBulletX=" + n(wallRes.lastBulletX)
                + " bulletRemaining=" + Groups.bullet.size());
            clearEnemies(enemies);
        }

        out("FIRE_DONE prefix=" + prefix + " mode=" + mode);
        try{ Files.writeString(Path.of(outDir, prefix + "_fire_log.txt"), log.toString(), StandardCharsets.UTF_8); }catch(Exception ignored){}
    }
}
