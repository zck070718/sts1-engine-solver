package sts1solver.probe;

import com.megacrit.cardcrawl.actions.GameActionManager;
import com.megacrit.cardcrawl.cards.AbstractCard;
import com.megacrit.cardcrawl.characters.AbstractPlayer;
import com.megacrit.cardcrawl.dungeons.AbstractDungeon;
import com.megacrit.cardcrawl.helpers.CardLibrary;
import com.megacrit.cardcrawl.monsters.AbstractMonster;
import com.megacrit.cardcrawl.potions.AbstractPotion;
import com.megacrit.cardcrawl.potions.FirePotion;
import com.megacrit.cardcrawl.powers.AbstractPower;
import java.lang.reflect.Field;
import java.lang.reflect.Modifier;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import sts1solver.drive.Driver;
import sts1solver.scenario.Synthetic;
import sts1solver.mirror.World;
import sts1solver.util.Log;

/** S258/S259 only: a deliberately narrow, read-only experiment for the proposed shared-state audit. */
public final class ShareAuditProbe {
    private ShareAuditProbe() {
    }

    /** Instance primitive fields of one object only. It is NOT a whole-world snapshot. */
    public static Map<String, Object> shallowPrimitiveState(Object root) {
        Map<String, Object> out = new LinkedHashMap<String, Object>();
        for (Class<?> k = root.getClass(); k != null && k != Object.class; k = k.getSuperclass()) {
            Field[] fs = k.getDeclaredFields();
            for (int i = 0; i < fs.length; i++) {
                Field f = fs[i];
                int m = f.getModifiers();
                if (Modifier.isStatic(m)) continue;
                Class<?> t = f.getType();
                if (!t.isPrimitive()) continue;
                try {
                    f.setAccessible(true);
                    out.put(k.getSimpleName() + "." + f.getName(), f.get(root));
                } catch (Throwable ignored) {
                }
            }
        }
        return out;
    }

    /** The keys whose captured primitive value differs. */
    public static List<String> changed(Map<String, Object> before, Map<String, Object> after) {
        List<String> out = new ArrayList<String>();
        for (String key : after.keySet()) {
            if (!Objects.equals(before.get(key), after.get(key))) {
                out.add(key + ": " + before.get(key) + " -> " + after.get(key));
            }
        }
        return out;
    }

    public static void setFlashTimer(float value) {
        try {
            Field f = findField(AbstractDungeon.topPanel.getClass(), "flashRedTimer");
            f.setAccessible(true);
            f.setFloat(AbstractDungeon.topPanel, value);
        } catch (Throwable t) {
            throw new RuntimeException("flashRedTimer reflection failed", t);
        }
    }

    public static float flashTimer() {
        try {
            Field f = findField(AbstractDungeon.topPanel.getClass(), "flashRedTimer");
            f.setAccessible(true);
            return f.getFloat(AbstractDungeon.topPanel);
        } catch (Throwable t) {
            throw new RuntimeException("flashRedTimer reflection failed", t);
        }
    }

    private static Field findField(Class<?> k, String name) throws Exception {
        for (; k != null && k != Object.class; k = k.getSuperclass()) {
            try { return k.getDeclaredField(name); } catch (NoSuchFieldException ignored) {}
        }
        throw new NoSuchFieldException(name);
    }

    private static void fillAllPotionSlots(AbstractPlayer p) {
        for (int i = 0; i < p.potions.size(); i++) {
            p.potions.set(i, new FirePotion());
        }
    }

    private static AbstractPower bombPower(AbstractPlayer p) {
        for (int i = 0; i < p.powers.size(); i++) {
            AbstractPower pow = p.powers.get(i);
            if (pow != null && "TheBombPower".equals(pow.getClass().getSimpleName())) return pow;
        }
        return null;
    }

    private static int enemiesHp() {
        int hp = 0;
        for (int i = 0; i < AbstractDungeon.getMonsters().monsters.size(); i++) {
            AbstractMonster m = AbstractDungeon.getMonsters().monsters.get(i);
            if (m != null && !m.isDeadOrEscaped()) hp += m.currentHealth;
        }
        return hp;
    }

    private static void tinyFight(long seed, String[] deck) {
        Synthetic.Spec spec = new Synthetic.Spec();
        spec.seed = seed;
        spec.maxHealth = 80;
        spec.ascension = 0;
        spec.deck = deck;
        spec.monsters = new String[]{"com.megacrit.cardcrawl.monsters.exordium.JawWorm"};
        Synthetic.build(spec, new Synthetic.SyntheticStep());
        Driver.drain(4000, 800L);
    }

    /** S258's work. Call from a Probe.step. */
    public static void redFlashGate() {
        World w = null;
        boolean installed = false;
        try {
            tinyFight(9258L, new String[]{"Strike_R", "Strike_R", "Defend_R", "Defend_R", "Defend_R"});
            AbstractPlayer p = AbstractDungeon.player;
            fillAllPotionSlots(p);
            setFlashTimer(0f);
            Map<String, Object> before = shallowPrimitiveState(AbstractDungeon.topPanel);
            boolean addedOutside = p.obtainPotion(new FirePotion());
            Map<String, Object> after = shallowPrimitiveState(AbstractDungeon.topPanel);
            List<String> changes = changed(before, after);
            Log.info("  S258 A real obtainPotion overflow outside a sandbox: added=" + addedOutside
                    + " timer=" + flashTimer() + " observed=" + changes);
            Probe.check(!addedOutside, "overflow reports no potion was added", "added=" + addedOutside);
            Probe.check(changes.toString().contains("flashRedTimer") && flashTimer() > 0f,
                    "the primitive-field snapshot sees obtainPotion's live red-flash write", changes.toString());
            setFlashTimer(0f);

            w = World.captureLive();
            w.install();
            installed = true;
            boolean addedInside = p.obtainPotion(new FirePotion());
            float insideTimer = flashTimer();
            w.uninstall();
            installed = false;
            float afterUninstall = flashTimer();
            Log.info("  S258 B overflow inside installed world: added=" + addedInside
                    + " timerInside=" + insideTimer + " timerAfterUninstall=" + afterUninstall);
            Probe.check(!addedInside && insideTimer == 0f && afterUninstall == 0f,
                    "the PotionFlashQuiet gate leaves the live TopPanel timer at zero",
                    "timer inside=" + insideTimer + " after=" + afterUninstall);

            w = World.captureLive();
            w.install();
            installed = true;
            Map<String, Object> leakBefore = shallowPrimitiveState(AbstractDungeon.topPanel);
            AbstractDungeon.topPanel.flashRed();
            Map<String, Object> leakAfter = shallowPrimitiveState(AbstractDungeon.topPanel);
            List<String> leakChanges = changed(leakBefore, leakAfter);
            w.uninstall();
            installed = false;
            Log.info("  S258 C the old leaked write replayed as topPanel.flashRed() inside a window: "
                    + leakChanges + " liveTimer=" + flashTimer());
            Probe.check(leakChanges.toString().contains("flashRedTimer") && flashTimer() > 0f,
                    "the snapshot detects the red-flash write across a sandbox window", leakChanges.toString());
            setFlashTimer(0f);

            Map<String, Object> sample = shallowPrimitiveState(AbstractDungeon.topPanel);
            for (int i = 0; i < 200; i++) { sample = shallowPrimitiveState(AbstractDungeon.topPanel); changed(sample, sample); }
            long t0 = System.nanoTime();
            for (int i = 0; i < 2000; i++) sample = shallowPrimitiveState(AbstractDungeon.topPanel);
            long t1 = System.nanoTime();
            for (int i = 0; i < 2000; i++) changed(sample, sample);
            long t2 = System.nanoTime();
            double captureUs = (t1 - t0) / 1000.0 / 2000.0;
            double diffUs = (t2 - t1) / 1000.0 / 2000.0;
            Log.info(String.format(Locale.ROOT,
                    "  S258 COST shallow topPanel primitive fields=%d capture=%.3f us diff=%.3f us per window(before+after+diff)=%.3f us",
                    sample.size(), captureUs, diffUs, captureUs * 2 + diffUs));
        } catch (Throwable t) {
            Probe.check(false, "S258 red-flash audit gate ran", String.valueOf(t));
        } finally {
            if (installed && w != null) {
                try { w.uninstall(); } catch (Throwable ignored) {}
            }
            try { setFlashTimer(0f); } catch (Throwable ignored) {}
        }
    }

    /** S259's work: does the state audit see a three-turn fuse, not just today's HP? */
    public static void bombGate() {
        World w = null;
        boolean installed = false;
        boolean begun = false;
        try {
            tinyFight(9259L, new String[]{"Strike_R", "Strike_R", "Strike_R", "Defend_R", "Defend_R"});
            w = World.captureLive();
            w.install();
            installed = true;
            Driver.begin();
            begun = true;
            AbstractPlayer p = AbstractDungeon.player;
            AbstractCard bomb = CardLibrary.getCopy("The Bomb");
            p.hand.addToTop(bomb);
            int hp0 = enemiesHp();
            Driver.Drain played = Driver.play(bomb, null, bomb.cost);
            AbstractPower pow = bombPower(p);
            int amount0 = pow == null ? -1 : pow.amount;
            Log.info("  S259 after playing The Bomb: enemyHp=" + hp0 + "->" + enemiesHp()
                    + " amount=" + amount0 + " settled=" + played.settled + " timedOut=" + played.timedOut);
            Probe.check(pow != null && amount0 == 3,
                    "The Bomb starts a three-turn fuse with no immediate damage",
                    "amount=" + amount0 + " hp=" + hp0 + "->" + enemiesHp());
            Probe.check(enemiesHp() == hp0, "the play itself does no damage",
                    "hp=" + hp0 + "->" + enemiesHp());

            for (int turn = 1; turn <= 3; turn++) {
                int hpBefore = enemiesHp();
                Driver.Drain d = Driver.endTurn(3000L);
                AbstractPower after = bombPower(p);
                int amount = after == null ? 0 : after.amount;
                Log.info("  S259 end turn " + turn + ": enemyHp=" + hpBefore + "->" + enemiesHp()
                        + " amount=" + amount + " turnAdvanced=" + d.turnAdvanced
                        + " settled=" + d.settled + " timedOut=" + d.timedOut);
                if (turn == 1) {
                    Probe.check(amount == 2 && enemiesHp() == hpBefore,
                            "after turn one the fuse reads 2 while HP is unchanged",
                            "amount=" + amount + " hp=" + hpBefore + "->" + enemiesHp());
                } else if (turn == 2) {
                    Probe.check(amount == 1 && enemiesHp() == hpBefore,
                            "after turn two the fuse reads 1 while HP is unchanged",
                            "amount=" + amount + " hp=" + hpBefore + "->" + enemiesHp());
                } else {
                    Probe.check(enemiesHp() < hpBefore && after == null,
                            "on turn three the 50 damage lands and the fuse is removed",
                            "amount=" + amount + " hp=" + hpBefore + "->" + enemiesHp());
                }
            }
            Log.info("  S259 the game itself changed state on every turn, but HP did not move until turn 3.");
        } catch (Throwable t) {
            Probe.check(false, "S259 bomb audit gate ran", String.valueOf(t));
        } finally {
            if (begun) { try { Driver.end(); } catch (Throwable ignored) {} }
            if (installed && w != null) { try { w.uninstall(); } catch (Throwable ignored) {} }
        }
    }
}
