package sts1solver.mirror;

import com.badlogic.gdx.graphics.Color;
import com.badlogic.gdx.graphics.Texture;
import com.badlogic.gdx.graphics.g2d.TextureAtlas;
import com.esotericsoftware.spine.AnimationState;
import com.esotericsoftware.spine.AnimationStateData;
import com.esotericsoftware.spine.Skeleton;
import com.esotericsoftware.spine.SkeletonData;
import com.evacipated.cardcrawl.modthespire.lib.SpirePatch;
import com.evacipated.cardcrawl.modthespire.lib.SpirePostfixPatch;
import com.evacipated.cardcrawl.modthespire.lib.SpirePrefixPatch;
import com.evacipated.cardcrawl.modthespire.lib.SpireReturn;
import com.megacrit.cardcrawl.core.AbstractCreature;
import com.megacrit.cardcrawl.core.CardCrawlGame;
import com.megacrit.cardcrawl.core.Settings;
import com.megacrit.cardcrawl.dungeons.AbstractDungeon;
import com.megacrit.cardcrawl.helpers.ModHelper;
import java.lang.reflect.Field;
import java.util.HashMap;
import java.util.Map;
import sts1solver.reflect.Reflect;
import sts1solver.util.Log;

/**
 * A sandbox state change must not re-read the same Spine atlas and skeleton JSON on every node.
 *
 * <p>{@code ChangeStateAction} is gameplay: it changes the monster's move, intent and hitbox.
 * Its call into {@code AbstractCreature.changeState} also calls {@code loadAnimation}, which
 * builds a fresh TextureAtlas (decoding PNG/GL upload), parses the Spine JSON and creates a new
 * SkeletonData and state. The parsed data and atlas are read-only after the call, so a sandbox
 * window can keep them by (atlas URL, JSON URL, effective scale) and give each creature the
 * SkeletonData instead. Every hit still makes its own Skeleton, AnimationStateData and
 * AnimationState: pose, animation and state remain per creature.
 *
 * <p>The cache is browser-lifetime like {@link SandboxImage}, not per-window: a window is
 * installed for every expansion expansion step, so per-window reuse would pay the decode again
 * for every step. Live calls (no window installed) never hit or fill it. The first sandbox
 * atlas is handed to {@link SandboxArt#retain} so its window's cleanup cannot dispose it.
 * Entries are capped by count and pixel bytes; past the cap the original loader runs unchanged.
 */
public final class SandboxSpineData {

    private static final int MAX_ENTRIES = 256;
    private static final long MAX_BYTES = 128L * 1024L * 1024L;

    private static final Map<String, Entry> CACHE = new HashMap<String, Entry>();

    private static long reused;
    private static long created;
    private static long refused;
    private static long failed;
    private static long bytes;
    private static boolean capLogged;

    private static Field atlasField;
    private static Field skeletonField;
    private static Field stateDataField;
    private static Field stateField;
    private static boolean fieldsTried;

    private SandboxSpineData() {
    }

    private static final class Entry {
        TextureAtlas atlas;
        SkeletonData data;
        long bytes;
    }

    /**
     * Mirrors the effective-scale block at the top of {@code AbstractCreature.loadAnimation}.
     * The result is part of the key: the same atlas at another scale is another SkeletonData.
     */
    private static float effectiveScale(AbstractCreature c, float scale) {
        if (CardCrawlGame.dungeon != null && AbstractDungeon.player != null
                && AbstractDungeon.player.hasRelic("PreservedInsect")
                && !c.isPlayer && AbstractDungeon.getCurrRoom().eliteTrigger) {
            scale += 0.3f;
        }
        if (ModHelper.isModEnabled("MonsterHunter") && !c.isPlayer) {
            scale -= 0.3f;
        }
        return scale;
    }

    private static String key(AbstractCreature c, String atlasUrl, String jsonUrl, float scale) {
        float jsonScale = Settings.renderScale / effectiveScale(c, scale);
        return atlasUrl + '\n' + jsonUrl + '\n' + Integer.toHexString(Float.floatToIntBits(jsonScale));
    }

    private static void resolveFields() {
        if (fieldsTried) {
            return;
        }
        fieldsTried = true;
        atlasField = Reflect.find(AbstractCreature.class, "atlas");
        skeletonField = Reflect.find(AbstractCreature.class, "skeleton");
        stateDataField = Reflect.find(AbstractCreature.class, "stateData");
        stateField = Reflect.find(AbstractCreature.class, "state");
    }

    /** Gives the window a fresh creature the cached read-only data without parsing it again. */
    private static boolean hit(AbstractCreature c, String atlasUrl, String jsonUrl, float scale) {
        resolveFields();
        if (atlasField == null || skeletonField == null
                || stateDataField == null || stateField == null) {
            return false;
        }
        Entry e = CACHE.get(key(c, atlasUrl, jsonUrl, scale));
        if (e == null) {
            return false;
        }
        Skeleton s = new Skeleton(e.data);
        s.setColor(Color.WHITE);
        AnimationStateData data = new AnimationStateData(e.data);
        AnimationState state = new AnimationState(data);
        Reflect.set(atlasField, c, e.atlas);
        Reflect.set(skeletonField, c, s);
        Reflect.set(stateDataField, c, data);
        Reflect.set(stateField, c, state);
        reused++;
        if (reused == 1 || reused % 20000 == 0) {
            Log.info("sandbox spine: " + describe());
        }
        return true;
    }

    private static long sizeOf(TextureAtlas atlas) {
        long total = 0L;
        for (Texture t : atlas.getTextures()) {
            total += (long) t.getWidth() * (long) t.getHeight() * 4L;
        }
        return total;
    }

    /** Remembers the parse the original loader just did, then keeps its atlas alive for reuse. */
    private static void record(AbstractCreature c, String atlasUrl, String jsonUrl, float scale) {
        if (!World.anyInstalled() || c == null) {
            return;
        }
        resolveFields();
        if (atlasField == null || skeletonField == null) {
            return;
        }
        Object a = Reflect.get(atlasField, c);
        Object s = Reflect.get(skeletonField, c);
        if (!(a instanceof TextureAtlas) || !(s instanceof Skeleton)) {
            return;
        }
        TextureAtlas atlas = (TextureAtlas) a;
        SkeletonData data = ((Skeleton) s).getData();
        if (data == null) {
            return;
        }
        String k = key(c, atlasUrl, jsonUrl, scale);
        if (CACHE.containsKey(k)) {
            // This is the postfix after a cache hit (a window may still run it): the atlas is
            // already retained, and a freshly loaded replacement must stay owned by this window.
            return;
        }
        if (CACHE.size() >= MAX_ENTRIES) {
            refuse("entry cap " + MAX_ENTRIES);
            return;
        }
        long b = sizeOf(atlas);
        if (bytes + b > MAX_BYTES) {
            refuse("byte budget " + (MAX_BYTES / (1024L * 1024L)) + "MB");
            return;
        }
        Entry e = new Entry();
        e.atlas = atlas;
        e.data = data;
        e.bytes = b;
        CACHE.put(k, e);
        bytes += b;
        created++;
        SandboxArt.retain(atlas);
        if (created == 1 || created % 200 == 0) {
            Log.info("sandbox spine: " + describe());
        }
    }

    private static void refuse(String why) {
        refused++;
        if (!capLogged) {
            capLogged = true;
            Log.warn("sandbox spine: not caching past " + why
                    + "; further loads run without reuse (this is a bound, not a fix)");
        }
    }

    private static void fail(Throwable t) {
        if (failed++ < 4) {
            Log.warn("sandbox spine: cache operation failed: " + t);
        }
    }

    public static String describe() {
        return "reused=" + reused + " distinct=" + CACHE.size() + " kept="
                + (bytes / (1024L * 1024L)) + "MB created=" + created
                + " refused=" + refused + " failed=" + failed;
    }

    public static long reused() {
        return reused;
    }

    public static long created() {
        return created;
    }

    public static int cached() {
        return CACHE.size();
    }

    public static void resetForTest() {
        CACHE.clear();
        bytes = 0L;
        reused = 0L;
        created = 0L;
        refused = 0L;
        failed = 0L;
        capLogged = false;
    }

    @SpirePatch(clz = AbstractCreature.class, method = "loadAnimation",
            paramtypez = {String.class, String.class, float.class})
    public static final class LoadPatch {
        @SpirePrefixPatch
        public static SpireReturn<Void> prefix(AbstractCreature __instance,
                String atlasUrl, String jsonUrl, float scale) {
            if (!World.anyInstalled() || __instance == null) {
                return SpireReturn.Continue();
            }
            try {
                if (hit(__instance, atlasUrl, jsonUrl, scale)) {
                    return SpireReturn.Return(null);
                }
            } catch (Throwable t) {
                fail(t);
            }
            return SpireReturn.Continue();
        }

        @SpirePostfixPatch
        public static void postfix(AbstractCreature __instance,
                String atlasUrl, String jsonUrl, float scale) {
            try {
                record(__instance, atlasUrl, jsonUrl, scale);
            } catch (Throwable t) {
                fail(t);
            }
        }
    }
}
