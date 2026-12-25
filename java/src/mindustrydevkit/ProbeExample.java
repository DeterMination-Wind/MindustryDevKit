package mindustrydevkit;

import arc.files.Fi;
import mindustry.Vars;
import mindustry.core.Version;
import mindustry.io.SaveIO;
import mindustry.world.Tile;
import mindustry.world.blocks.logic.LogicBlock.LogicBuild;
import mindustry.world.blocks.logic.MemoryBlock.MemoryBuild;
import mindustry.world.blocks.storage.CoreBlock.CoreBuild;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/**
 * Minimal runnable headless probe example.
 *
 * Usage:
 *   java ... mindustrydevkit.ProbeExample --map <file.msav> [--out probe.json] \
 *       [--expect-processors N] [--expect-min-cores N] [--expect-mission-clean]
 */
public final class ProbeExample extends ProbeBase{
    public static void main(String[] argv) throws Exception{
        Args a = new Args(argv);
        Path map = Path.of(a.require("map")).toAbsolutePath();

        GameBootstrap.bootstrap();
        SaveIO.load(new Fi(map.toFile()));
        Vars.state.set(mindustry.core.GameState.State.playing);

        ProbeExample p = new ProbeExample();
        p.put("runtime", kv("build", Version.build, "number", Version.number, "modifier", Version.modifier));
        int w = Vars.world.width(), h = Vars.world.height();
        p.check(w > 0 && h > 0, "map.dimensions_positive", w + "x" + h);

        int processors = 0, memoryCells = 0, linked = 0;
        Set<CoreBuild> seenCores = new HashSet<>();
        List<String> tags = new ArrayList<>();
        for(Tile t : Vars.world.tiles){
            // Count each multi-tile building once via its center tile.
            boolean center = t.build != null && t.build.tile == t;
            if(center && t.build instanceof CoreBuild cb) seenCores.add(cb);
            if(center && t.build instanceof LogicBuild lb){
                lb.checkReadCode();
                processors++;
                if(lb.tag != null) tags.add(lb.tag);
                if(lb.links != null && lb.links.size > 0) linked++;
            }
            if(center && t.build instanceof MemoryBuild) memoryCells++;
        }
        int cores = seenCores.size();
        p.put("summary", kv("width", w, "height", h, "cores", cores, "processors", processors,
            "memoryCells", memoryCells, "processorsWithLinks", linked));
        p.check(true, "map.loads_via_official_saveio", map.getFileName().toString());

        if(a.has("expect-processors")){
            int exp = a.intArg("expect-processors", -1);
            p.check(processors == exp, "processors.expected_count", "count=" + processors + " expected=" + exp);
        }
        if(a.has("expect-min-cores")){
            int min = a.intArg("expect-min-cores", 1);
            p.check(cores >= min, "cores.at_least", "count=" + cores + " min=" + min);
        }
        if(a.has("expect-mission-clean")){
            String mission = Vars.state.rules.mission == null ? "" : Vars.state.rules.mission;
            p.check(!mission.contains("//"), "rules.mission_no_slash_separator", mission);
        }
        if(a.has("tick")){
            int ticks = a.intArg("tick", 1);
            tickAllLogic(ticks);
            p.check(true, "logic.ticked", "ticks=" + ticks);
        }
        int rc = p.finish(map, a.str("out", null));
        System.exit(rc);
    }
}
