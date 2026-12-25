package mindustrydevkit;

import arc.files.Fi;
import arc.struct.ObjectMap;
import arc.struct.Seq;
import mindustry.Vars;
import mindustry.core.GameState;
import mindustry.core.Version;
import mindustry.game.Team;
import mindustry.io.SaveIO;
import mindustry.mod.data.PatchAsset;
import mindustry.world.Tile;
import mindustry.world.blocks.logic.LogicBlock.LogicBuild;
import mindustry.world.blocks.logic.LogicBlock.LogicLink;
import mindustry.world.blocks.logic.MemoryBlock.MemoryBuild;
import mindustry.world.blocks.storage.CoreBlock.CoreBuild;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Generic fresh-JVM map inspector.
 *
 * Usage:
 *   java ... mindustrydevkit.MapInspector --map <file.msav> [--out report.json]
 *
 * Loads the map through official SaveIO (applying embedded DataPatch assets), then reports
 * dimensions, rules, embedded patches, block histogram, core bays and world processors (tag, IPT,
 * static instruction count, links).
 */
public final class MapInspector{
    static Map<String, Object> kv(Object... pairs){
        Map<String, Object> m = new LinkedHashMap<>();
        for(int i = 0; i + 1 < pairs.length; i += 2) m.put(String.valueOf(pairs[i]), pairs[i + 1]);
        return m;
    }

    public static void main(String[] argv) throws Exception{
        Args a = new Args(argv);
        Path map = Path.of(a.require("map")).toAbsolutePath();
        String outArg = a.str("out", null);

        GameBootstrap.bootstrap();
        SaveIO.load(new Fi(map.toFile()));
        Vars.state.set(GameState.State.playing);

        Map<String, Object> root = new LinkedHashMap<>();
        root.put("schema", "mindustry-devkit.map-inspect/1");
        root.put("map", map.toString().replace('\\', '/'));
        root.put("runtime", kv("build", Version.build, "number", Version.number, "modifier", Version.modifier,
            "headless", Vars.headless));
        root.put("dimensions", kv("width", Vars.world.width(), "height", Vars.world.height()));

        var rules = Vars.state.rules;
        root.put("rules", kv("pvp", rules.pvp, "waves", rules.waves, "canGameOver", rules.canGameOver,
            "editor", rules.editor, "fog", rules.fog, "lighting", rules.lighting,
            "infiniteResources", rules.infiniteResources,
            "defaultTeam", rules.defaultTeam == null ? null : rules.defaultTeam.id,
            "disableWorldProcessors", rules.disableWorldProcessors,
            "allowEditWorldProcessors", rules.allowEditWorldProcessors,
            "mission", rules.mission));

        List<Object> patches = new ArrayList<>();
        for(PatchAsset pa : Vars.state.data.getPatches()){
            patches.add(kv("path", pa.path, "name", pa.name, "error", pa.error,
                "warnings", pa.warnings == null ? 0 : pa.warnings.size,
                "patchBytes", pa.patch == null ? 0 : pa.patch.getBytes(StandardCharsets.UTF_8).length));
        }
        root.put("patches", kv("count", patches.size(), "assets", patches,
            "allAssets", Vars.state.data.getAllAssets().size));

        ObjectMap<String, Integer> blockCounts = new ObjectMap<>();       // tile coverage (all tiles)
        ObjectMap<String, Integer> buildingCounts = new ObjectMap<>();    // blocks/buildings (center tiles)
        List<Object> cores = new ArrayList<>();
        List<Object> processors = new ArrayList<>();
        List<Object> memoryCells = new ArrayList<>();
        Set<CoreBuild> seenCores = new HashSet<>();
        int tileCount = 0;
        for(Tile t : Vars.world.tiles){
            tileCount++;
            String bn = t.block().name;
            blockCounts.put(bn, blockCounts.get(bn, 0) + 1);
            // Multi-tile buildings share one Building instance across all footprint tiles; only
            // process the center tile so cores/processors/memory cells are counted once.
            boolean center = t.build != null && t.build.tile == t;
            if(center){
                String bbn = t.build.block.name;
                buildingCounts.put(bbn, buildingCounts.get(bbn, 0) + 1);
            }
            if(center && t.build instanceof CoreBuild cb && seenCores.add(cb)){
                // core bbox from block footprint (one CoreBuild covers size*size tiles)
                int size = cb.block.size;
                int off = -(size - 1) / 2;
                int x0 = cb.tile.x + off;
                int y0 = cb.tile.y + off;
                int x1 = x0 + size - 1;
                int y1 = y0 + size - 1;
                cores.add(kv("team", cb.team.id, "teamName", cb.team.name, "block", cb.block.name,
                    "centerTile", List.of(cb.tile.x, cb.tile.y),
                    "centerWorldPx", List.of(cb.x, cb.y),
                    "bbox", List.of(x0, y0, x1, y1), "tiles", size * size));
            }
            if(center && t.build instanceof LogicBuild lb){
                lb.checkReadCode();
                List<Object> links = new ArrayList<>();
                if(lb.links != null){
                    for(LogicLink l : lb.links){
                        links.add(kv("name", l.name, "x", l.x, "y", l.y, "valid", l.valid));
                    }
                }
                processors.add(kv("tag", lb.tag, "x", t.x, "y", t.y, "team", lb.team == null ? -1 : lb.team.id,
                    "block", lb.block.name, "ipt", lb.ipt, "enabled", lb.enabled,
                    "instructions", lb.executor.instructions == null ? 0 : lb.executor.instructions.length,
                    "links", links, "privileged", lb.block.privileged));
            }
            if(center && t.build instanceof MemoryBuild mb){
                int cap = mb.block instanceof mindustry.world.blocks.logic.MemoryBlock memBlock ? memBlock.memoryCapacity : -1;
                memoryCells.add(kv("x", t.x, "y", t.y, "team", mb.team == null ? -1 : mb.team.id,
                    "block", mb.block.name, "capacity", cap));
            }
        }
        Map<String, Object> hist = new LinkedHashMap<>();
        for(var e : blockCounts.entries()) hist.put(e.key, e.value);
        Map<String, Object> bhist = new LinkedHashMap<>();
        for(var e : buildingCounts.entries()) bhist.put(e.key, e.value);
        root.put("tiles", kv("total", tileCount, "blockCounts", hist, "buildingCounts", bhist));
        root.put("cores", cores);
        root.put("processors", kv("count", processors.size(), "items", processors));
        root.put("memoryCells", memoryCells);

        String json = Json.pretty(root);
        if(outArg != null){
            Path out = Path.of(outArg).toAbsolutePath();
            if(out.getParent() != null) Files.createDirectories(out.getParent());
            Files.writeString(out, json, StandardCharsets.UTF_8);
        }
        System.out.println("INSPECT dims=" + Vars.world.width() + "x" + Vars.world.height()
            + " processors=" + processors.size() + " cores=" + cores.size()
            + " patches=" + patches.size() + " tiles=" + tileCount);
        if(outArg == null) System.out.println(json);
    }
}
