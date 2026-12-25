package sts1solver.probe;

import com.badlogic.gdx.graphics.g2d.TextureAtlas;
import com.esotericsoftware.spine.AnimationState;
import com.esotericsoftware.spine.AnimationStateData;
import com.esotericsoftware.spine.Skeleton;
import com.esotericsoftware.spine.SkeletonData;
import com.megacrit.cardcrawl.core.AbstractCreature;
import com.megacrit.cardcrawl.dungeons.AbstractDungeon;
import com.megacrit.cardcrawl.monsters.AbstractMonster;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import sts1solver.mirror.SandboxArt;
import sts1solver.mirror.SandboxSpineData;
import sts1solver.mirror.World;
import sts1solver.reflect.Reflect;
import sts1solver.scenario.Synthetic;
import sts1solver.util.Log;

/** S261: the Spine cache skips the parse on the real Byrd atlas but leaves the pose its own. */
public final class SpineCacheProbe {

    private static final String ATLAS = "images/monsters/theCity/byrd/flying.atlas";
    private static final String JSON = "images/monsters/theCity/byrd/flying.json";

    private SpineCacheProbe() {
    }

    private static void need(boolean ok, String message) {
        if (!ok) {
            throw new AssertionError(message);
        }
    }

    public static String run() throws Exception {
        Synthetic.Spec spec = new Synthetic.Spec();
        spec.seed = 9261L;
        spec.maxHealth = 80;
        spec.ascension = 0;
        spec.deck = new String[]{"Strike_R", "Defend_R"};
        spec.encounterKey = "3 Byrds";
        Synthetic.build(spec, new Synthetic.SyntheticStep());
        SandboxSpineData.resetForTest();

        World w = World.captureLive();
        w.install();
        TextureAtlas firstAtlas;
        SkeletonData firstData;
        Skeleton firstSkeleton;
        AnimationStateData firstStateData;
        AnimationState firstState;
        AbstractCreature c;
        Field af;
        Field sf;
        Field df;
        Field stf;
        Method load;
        try {
            c = AbstractDungeon.getMonsters().monsters.get(0);
            need(c.getClass().getName().endsWith(".Byrd"), "first monster is not a Byrd: " + c.getClass());
            af = Reflect.find(AbstractCreature.class, "atlas");
            sf = Reflect.find(AbstractCreature.class, "skeleton");
            df = Reflect.find(AbstractCreature.class, "stateData");
            stf = Reflect.find(AbstractCreature.class, "state");
            load = Reflect.findMethod(AbstractCreature.class, "loadAnimation",
                    String.class, String.class, float.class);
            need(af != null && sf != null && df != null && stf != null && load != null,
                    "cannot resolve the animation fields");

            Reflect.invoke(load, c, ATLAS, JSON, 1.0f);
            need(SandboxSpineData.created() == 1L && SandboxSpineData.reused() == 0L,
                    "first load did not parse exactly once: " + SandboxSpineData.describe());
            firstAtlas = (TextureAtlas) Reflect.get(af, c);
            firstSkeleton = (Skeleton) Reflect.get(sf, c);
            firstData = firstSkeleton.getData();
            firstStateData = (AnimationStateData) Reflect.get(df, c);
            firstState = (AnimationState) Reflect.get(stf, c);

            Reflect.invoke(load, c, ATLAS, JSON, 1.0f);
            need(SandboxSpineData.created() == 1L && SandboxSpineData.reused() == 1L,
                    "second load did not hit: " + SandboxSpineData.describe());
            need(Reflect.get(af, c) == firstAtlas,
                    "the hit replaced the cached atlas with another one");
            Skeleton secondSkeleton = (Skeleton) Reflect.get(sf, c);
            need(secondSkeleton != firstSkeleton && secondSkeleton.getData() == firstData,
                    "the hit shared the Skeleton or parsed another SkeletonData");
            need(Reflect.get(df, c) != firstStateData && Reflect.get(stf, c) != firstState,
                    "the hit shared mutable animation state between creatures");

            long reusedBefore = SandboxSpineData.reused();
            ((AbstractMonster) c).changeState("FLYING");
            need(SandboxSpineData.reused() > reusedBefore,
                    "Byrd.changeState did not go through the cached loadAnimation");
            need(Reflect.get(stf, c) != null && Reflect.get(stf, c) != firstState,
                    "changeState left the old AnimationState in place");

            Reflect.invoke(load, c, ATLAS, JSON, 0.9f);
            need(SandboxSpineData.created() == 2L,
                    "a different scale reused the same parsed data: " + SandboxSpineData.describe());
            Reflect.invoke(load, c, ATLAS, JSON, 0.9f);
            need(SandboxSpineData.reused() == reusedBefore + 2L,
                    "the different-scale entry did not get its own hit: " + SandboxSpineData.describe());
            need(SandboxArt.retained() > 0, "the cache did not retain its atlas from the window");
        } finally {
            w.readBack();
            w.uninstall();
        }

        need(!World.anyInstalled(), "Window still installed after S261");
        need(SandboxArt.retained() > 0, "the retained atlas was disposed with the window");
        long createdAfterWindow = SandboxSpineData.created();
        long reusedAfterWindow = SandboxSpineData.reused();
        Reflect.invoke(load, c, ATLAS, JSON, 1.0f);
        need(SandboxSpineData.created() == createdAfterWindow
                && SandboxSpineData.reused() == reusedAfterWindow,
                "a live load entered the sandbox cache: " + SandboxSpineData.describe());
        TextureAtlas leaked = (TextureAtlas) Reflect.get(af, c);
        if (leaked != null && leaked != firstAtlas) {
            leaked.dispose();
        }
        String result = SandboxSpineData.describe() + " retained=" + SandboxArt.retained();
        Log.info("  S261 " + result);
        return result;
    }
}
