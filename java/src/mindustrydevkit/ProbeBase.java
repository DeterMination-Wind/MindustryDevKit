package mindustrydevkit;

import arc.files.Fi;
import arc.util.Time;
import mindustry.Vars;
import mindustry.core.GameState;
import mindustry.io.SaveIO;
import mindustry.world.Tile;
import mindustry.world.blocks.logic.LogicBlock.LogicBuild;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * Small assertion/report framework for fresh-JVM headless probes.
 * Extracted from Dagger Arena's EngineVerify check/report pattern.
 */
public class ProbeBase{
    protected final List<Map<String, Object>> checks = new ArrayList<>();
    protected final List<Map<String, Object>> failures = new ArrayList<>();
    protected final Map<String, Object> report = new LinkedHashMap<>();

    public static Map<String, Object> kv(Object... pairs){
        Map<String, Object> m = new LinkedHashMap<>();
        for(int i = 0; i + 1 < pairs.length; i += 2) m.put(String.valueOf(pairs[i]), pairs[i + 1]);
        return m;
    }

    public static List<Object> list(Object... items){
        List<Object> l = new ArrayList<>();
        for(Object o : items) l.add(o);
        return l;
    }

    public static String fmt(float v){ return String.format(Locale.ROOT, "%.4f", v); }

    public boolean check(boolean pass, String name, String detail){
        Map<String, Object> c = kv("name", name, "pass", pass, "detail", detail);
        checks.add(c);
        if(!pass) failures.add(c);
        System.out.println((pass ? "PASS " : "FAIL ") + name + (detail == null || detail.isEmpty() ? "" : " :: " + detail));
        return pass;
    }

    public void put(String key, Object value){ report.put(key, value); }

    /** Standard report envelope: schema, candidate path, checks, failures, ok. */
    public Map<String, Object> envelope(Path candidate){
        Map<String, Object> root = new LinkedHashMap<>();
        root.put("schema", "mindustry-devkit.probe/1");
        root.put("candidate", candidate == null ? null : candidate.toString().replace('\\', '/'));
        root.put("checks", checks);
        root.put("failures", failures);
        root.put("ok", failures.isEmpty());
        root.putAll(report);
        return root;
    }

    public int finish(Path candidate, String outPath) throws Exception{
        String json = Json.pretty(envelope(candidate));
        if(outPath != null){
            Path out = Path.of(outPath).toAbsolutePath();
            if(out.getParent() != null) Files.createDirectories(out.getParent());
            Files.writeString(out, json, StandardCharsets.UTF_8);
        }
        System.out.println("PROBE_SUMMARY checks=" + checks.size() + " failures=" + failures.size() + " ok=" + failures.isEmpty());
        if(outPath == null) System.out.println(json);
        return failures.isEmpty() ? 0 : 1;
    }

    /** Load a map through SaveIO, bootstrapping the headless runtime once if needed. */
    public static void loadMap(Path map){
        if(arc.Core.app == null) GameBootstrap.bootstrap();
        SaveIO.load(new Fi(map.toFile()));
        Vars.state.set(GameState.State.playing);
    }

    /** Tick all LogicBuilds on the map deterministically with delta=1. */
    public static void tickAllLogic(int ticks){
        Time.setDeltaProvider(() -> 1f);
        List<LogicBuild> builds = new ArrayList<>();
        for(Tile t : Vars.world.tiles){
            // Multi-tile processors share one LogicBuild across all footprint tiles.
            if(t.build instanceof LogicBuild lb && t.build.tile == t) builds.add(lb);
        }
        for(int i = 0; i < ticks; i++){
            Vars.state.tick++;
            Time.update();
            Vars.logicVars.update();
            Vars.state.teams.updateTeamStats();
            for(LogicBuild lb : builds) lb.update();
        }
    }

    public static LogicBuild findProcessorByTag(String tag){
        for(Tile t : Vars.world.tiles){
            if(t.build instanceof LogicBuild lb && t.build.tile == t && tag.equals(lb.tag)) return lb;
        }
        return null;
    }
}
