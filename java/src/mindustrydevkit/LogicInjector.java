package mindustrydevkit;

import arc.files.Fi;
import arc.struct.Seq;
import arc.struct.StringMap;
import arc.util.serialization.JsonReader;
import arc.util.serialization.JsonValue;
import mindustry.Vars;
import mindustry.core.GameState;
import mindustry.io.SaveIO;
import mindustry.io.SaveOptions;
import mindustry.mod.data.PatchAsset;
import mindustry.world.Tile;
import mindustry.world.blocks.logic.LogicBlock.LogicBuild;
import mindustry.world.blocks.logic.LogicBlock.LogicLink;
import mindustry.world.blocks.logic.MemoryBlock.MemoryBuild;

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
 * Generic SaveIO logic injector.
 *
 * Usage:
 *   java ... mindustrydevkit.LogicInjector \
 *     --base base.msav --manifest manifest.json --mlog-dir mlog --out candidate.msav \
 *     [--report build.json] [--processors-key vault.processors] [--tag-key tag] \
 *     [--link-x X --link-y Y --link-name cell1] [--ipt 1000] \
 *     [--patch patch.json] [--patch-name data_patch.json] \
 *     [--memory-cell-key vault.memoryCell] [--allow-empty]
 *
 * For each processor entry in the manifest it injects `<mlog-dir>/<tag>.mlog`, optionally links
 * the processor to a shared memory cell (located via `--memory-cell-key` or `--link-x/--link-y`)
 * under the given link name, and sets instructions/tick. If a DataPatch text file is supplied, it
 * is embedded as the single PatchAsset. The candidate is written with real SaveIO and reloaded
 * once for an immediate count/code sanity check.
 */
public final class LogicInjector{
    static JsonValue navigate(JsonValue root, String dotted){
        JsonValue cur = root;
        for(String part : dotted.split("\\.")){
            if(cur == null) return null;
            cur = cur.get(part);
        }
        return cur;
    }

    static Map<String, Object> kv(Object... pairs){
        Map<String, Object> m = new LinkedHashMap<>();
        for(int i = 0; i + 1 < pairs.length; i += 2) m.put(String.valueOf(pairs[i]), pairs[i + 1]);
        return m;
    }

    static final Set<String> WINDOWS_RESERVED = Set.of(
        "CON", "PRN", "AUX", "NUL",
        "COM1", "COM2", "COM3", "COM4", "COM5", "COM6", "COM7", "COM8", "COM9",
        "LPT1", "LPT2", "LPT3", "LPT4", "LPT5", "LPT6", "LPT7", "LPT8", "LPT9");

    /** Reject names that could escape the mlog directory or patch namespace. */
    static void requireSimpleName(String label, String value){
        if(value == null || !value.matches("[A-Za-z0-9._-]+") || value.equals(".") || value.equals("..")
            || value.endsWith(".") || value.endsWith(" ")
            || WINDOWS_RESERVED.contains(value.split("\\.", 2)[0].toUpperCase(java.util.Locale.ROOT)))
            throw new IllegalStateException("invalid " + label + ": " + value);
    }

    public static void main(String[] argv) throws Exception{
        Args a = new Args(argv);
        Path base = Path.of(a.require("base")).toAbsolutePath();
        Path manifest = Path.of(a.require("manifest")).toAbsolutePath();
        Path mlogDir = Path.of(a.require("mlog-dir")).toAbsolutePath().normalize();
        Path out = Path.of(a.require("out")).toAbsolutePath();
        String reportPath = a.str("report", null);
        String processorsKey = a.str("processors-key", "vault.processors");
        String tagKey = a.str("tag-key", "tag");
        String memoryCellKey = a.str("memory-cell-key", "vault.memoryCell");
        int defaultIpt = a.intArg("ipt", 1000);
        String linkName = a.str("link-name", "cell1");
        boolean noLink = a.has("no-link");
        int linkX = a.intArg("link-x", Integer.MIN_VALUE);
        int linkY = a.intArg("link-y", Integer.MIN_VALUE);

        GameBootstrap.bootstrap();
        JsonValue root = new JsonReader().parse(Files.readString(manifest, StandardCharsets.UTF_8));
        JsonValue procs = navigate(root, processorsKey);
        if(procs == null || !procs.isArray()) throw new IllegalStateException("manifest processor list missing: " + processorsKey);
        int declaredProcessors = 0;
        for(JsonValue e = procs.child; e != null; e = e.next) declaredProcessors++;
        if(declaredProcessors == 0 && !a.has("allow-empty"))
            throw new IllegalStateException("manifest contains no processors under " + processorsKey + "; pass --allow-empty to permit");
        if(!noLink && (linkX == Integer.MIN_VALUE || linkY == Integer.MIN_VALUE)){
            JsonValue mem = navigate(root, memoryCellKey);
            if(mem != null){ linkX = mem.getInt("x", Integer.MIN_VALUE); linkY = mem.getInt("y", Integer.MIN_VALUE); }
        }
        if(!noLink && (linkX == Integer.MIN_VALUE || linkY == Integer.MIN_VALUE))
            throw new IllegalStateException("no link target: set " + memoryCellKey + " or --link-x/--link-y, or pass --no-link");
        boolean doLink = !noLink;

        SaveIO.load(new Fi(base.toFile()));
        Vars.state.set(GameState.State.playing);
        int w = Vars.world.width(), h = Vars.world.height();
        if(doLink){
            Tile mt = Vars.world.tile(linkX, linkY);
            if(mt == null || !(mt.build instanceof MemoryBuild))
                throw new IllegalStateException("link target is not a memory-cell at " + linkX + "," + linkY);
        }

        List<Object> procReports = new ArrayList<>();
        Set<String> seenTags = new HashSet<>();
        int count = 0, injectionErrors = 0;
        for(JsonValue e = procs.child; e != null; e = e.next){
            String tag = e.getString(tagKey);
            requireSimpleName("processor " + tagKey, tag);
            if(!seenTags.add(tag)) throw new IllegalStateException("duplicate processor " + tagKey + ": " + tag);
            int x = e.getInt("x"), y = e.getInt("y");
            count++;
            Tile t = Vars.world.tile(x, y);
            if(t == null || !(t.build instanceof LogicBuild lb)){
                System.out.println("inject.missing " + tag + " at " + x + "," + y);
                injectionErrors++;
                continue;
            }
            lb.checkReadCode();
            if(lb.tag == null || !lb.tag.equals(tag)){
                System.out.println("inject.tagMismatch " + tag + " at " + x + "," + y + " got=" + lb.tag);
                injectionErrors++;
                continue;
            }
            Path codePath = mlogDir.resolve(tag + ".mlog").normalize();
            if(!codePath.startsWith(mlogDir)) throw new IllegalStateException("invalid processor path for " + tag);
            if(!Files.isRegularFile(codePath)){
                System.out.println("inject.missingMlog " + codePath);
                injectionErrors++;
                continue;
            }
            String code = Files.readString(codePath, StandardCharsets.UTF_8);
            if(doLink){
                lb.links.clear();
                lb.links.add(new LogicLink(linkX, linkY, linkName, true));
            }
            lb.updateCode(code);
            if(!lb.executor.initialized()){
                System.out.println("inject.assembleFailed " + tag);
                injectionErrors++;
                continue;
            }
            lb.ipt = e.getInt("ipt", defaultIpt);
            procReports.add(kv("tag", tag, "x", x, "y", y, "ipt", lb.ipt,
                "instructions", lb.executor.instructions.length, "codeBytes", code.getBytes(StandardCharsets.UTF_8).length,
                "linkedTo", doLink ? List.of(linkName, linkX, linkY) : null));
            System.out.println("inject " + tag + " (" + x + "," + y + ") instr=" + lb.executor.instructions.length + " ipt=" + lb.ipt);
        }
        if(injectionErrors > 0) throw new IllegalStateException("logic injection errors: " + injectionErrors);

        String patchArg = a.str("patch", null);
        String patchInfo = null;
        if(patchArg != null){
            Path patchPath = Path.of(patchArg).toAbsolutePath();
            String patchText = Files.readString(patchPath, StandardCharsets.UTF_8);
            PatchAsset pa = new PatchAsset(patchText);
            String pname = a.str("patch-name", patchPath.getFileName().toString());
            requireSimpleName("patch name", pname);
            pa.setPath("patches/" + pname);
            Vars.state.data.load(Seq.with(pa));
            if(pa.error) throw new IllegalStateException("DataPatch parse error");
            if(pa.warnings != null && !pa.warnings.isEmpty()) throw new IllegalStateException("DataPatch warnings: " + pa.warnings);
            patchInfo = pa.path;
        }

        Files.createDirectories(out.getParent());
        SaveOptions options = new SaveOptions();
        options.embedAssets = true;
        StringMap extra = new StringMap();
        if(Vars.state.map != null && Vars.state.map.tags != null) extra.putAll(Vars.state.map.tags);
        extra.remove("width"); extra.remove("height");
        for(String k : new String[]{"name", "author", "description"}){
            String v = root.getString(k, null);
            if(v != null) extra.put(k, v);
        }
        options.extraTags = extra;
        SaveIO.write(new Fi(out.toFile()), options);

        SaveIO.load(new Fi(out.toFile()));
        int reloaded = 0;
        List<Integer> instrs = new ArrayList<>();
        for(JsonValue e = procs.child; e != null; e = e.next){
            String tag = e.getString(tagKey);
            requireSimpleName("processor " + tagKey, tag);
            Tile t = Vars.world.tile(e.getInt("x"), e.getInt("y"));
            if(t != null && t.build instanceof LogicBuild lb){
                reloaded++;
                instrs.add(lb.executor.instructions.length);
                String disk = Files.readString(mlogDir.resolve(tag + ".mlog"), StandardCharsets.UTF_8);
                if(lb.code == null || !lb.code.equals(disk))
                    throw new IllegalStateException("reload code mismatch for " + tag);
                if(doLink){
                    boolean found = false;
                    if(lb.links != null){
                        for(LogicLink l : lb.links){
                            if(l.valid && l.x == linkX && l.y == linkY && linkName.equals(l.name)){ found = true; break; }
                        }
                    }
                    if(!found) throw new IllegalStateException("reload link mismatch for " + tag);
                }
            }
        }
        Map<String, Object> report = kv("schema", "mindustry-devkit.logic-inject/1",
            "base", base.toString().replace('\\', '/'), "out", out.toString().replace('\\', '/'),
            "outBytes", Files.size(out), "processorsExpected", count, "processorsReloaded", reloaded,
            "instructionCounts", instrs, "linkedTo", doLink ? List.of(linkName, linkX, linkY) : null,
            "patch", patchInfo, "world", List.of(w, h));
        if(reportPath != null){
            Path rp = Path.of(reportPath).toAbsolutePath();
            if(rp.getParent() != null) Files.createDirectories(rp.getParent());
            Files.writeString(rp, Json.pretty(report), StandardCharsets.UTF_8);
        }
        System.out.println("INJECT ok processors=" + reloaded + " out=" + out + " bytes=" + Files.size(out));
        if(reportPath == null) System.out.println(Json.pretty(report));
        if(reloaded != count) throw new IllegalStateException("reloaded " + reloaded + " != expected " + count);
    }
}
