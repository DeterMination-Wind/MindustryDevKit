package mindustrydevkit;

import arc.Core;
import arc.mock.MockApplication;
import arc.mock.MockAudio;
import arc.mock.MockFiles;
import arc.mock.MockGraphics;
import arc.mock.MockSettings;
import arc.util.Time;
import mindustry.Vars;
import mindustry.core.Logic;
import mindustry.game.MapObjectives;
import mindustry.game.Team;
import mindustry.gen.Building;
import mindustry.gen.Unit;
import mindustry.world.Tile;
import mindustry.world.blocks.logic.LogicBlock.LogicBuild;

/**
 * Headless bootstrap against an official Mindustry jar (SaveIO + world + logic runtime without a
 * display). Extracted from Dagger Arena's Headless helper; works on Mindustry 8 build 160.x.
 */
public final class GameBootstrap{
    private GameBootstrap(){}

    public static void bootstrap(){
        Core.app = new MockApplication();
        Core.files = new MockFiles();
        Core.settings = new MockSettings();
        Core.graphics = new MockGraphics();
        Core.audio = new MockAudio();

        Vars.headless = true;
        Vars.platform = new mindustry.core.Platform(){};
        Vars.net = new mindustry.net.Net(null);
        Vars.tree = new mindustry.core.FileTree();
        Vars.init();
        Vars.logic = new Logic();
        Vars.content.createBaseContent();
        Vars.content.createModContent();
        Vars.content.init();
        Vars.logicVars = new mindustry.logic.GlobalVars();
        Vars.logicVars.init();
        try{
            Class<?> uc = Class.forName("sun.misc.Unsafe");
            var uf = uc.getDeclaredField("theUnsafe");
            uf.setAccessible(true);
            Object unsafe = uf.get(null);
            var alloc = uc.getMethod("allocateInstance", Class.class);
            Vars.control = (mindustry.core.Control)alloc.invoke(unsafe, mindustry.core.Control.class);
            Vars.control.sound = (mindustry.audio.SoundControl)alloc.invoke(unsafe, mindustry.audio.SoundControl.class);
        }catch(Throwable t){
            System.out.println("controlStub.failed=" + t);
        }
    }

    /** Read the private ObjectiveMarker drawLayer via reflection (works on 160.x). */
    public static float readDrawLayer(MapObjectives.ObjectiveMarker m){
        try{
            var f = MapObjectives.ObjectiveMarker.class.getDeclaredField("drawLayer");
            f.setAccessible(true);
            return f.getFloat(m);
        }catch(Exception e){
            return Float.NaN;
        }
    }

    public static void setDeltaOne(){ Time.setDeltaProvider(() -> 1f); }

    public static String buildName(Tile t){
        Building b = t == null ? null : t.build;
        return b == null ? null : b.block.name;
    }

    public static String unitBrief(Unit u){
        if(u == null) return "null";
        return u.type.name + "#" + u.id + "@(" + u.x + "," + u.y + ")hp=" + u.health + "/" + u.maxHealth;
    }

    public static boolean isLogicBuild(Tile t){ return t != null && t.build instanceof LogicBuild; }

    public static int teamOf(Building b){ return b == null || b.team == null ? -1 : b.team.id; }
}
