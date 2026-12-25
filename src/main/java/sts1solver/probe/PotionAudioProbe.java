package sts1solver.probe;

import com.megacrit.cardcrawl.actions.unique.BouncingFlaskAction;
import com.megacrit.cardcrawl.core.CardCrawlGame;
import com.megacrit.cardcrawl.dungeons.AbstractDungeon;
import com.megacrit.cardcrawl.helpers.PotionHelper;
import com.megacrit.cardcrawl.potions.AbstractPotion;
import sts1solver.drive.Driver;
import sts1solver.mirror.SfxMute;
import sts1solver.mirror.World;
import sts1solver.scenario.Synthetic;
import sts1solver.util.Log;

/** S262 (m02799): find and pin down any potion sound that escapes a sandbox window. */
public final class PotionAudioProbe {

    private PotionAudioProbe() {
    }

    private static void need(boolean ok, String message) {
        if (!ok) {
            throw new AssertionError(message);
        }
    }

    private static int count(String simple) {
        int n = 0;
        for (Object o : AbstractDungeon.effectList) {
            if (o != null && simple.equals(o.getClass().getSimpleName())) {
                n++;
            }
        }
        for (Object o : AbstractDungeon.effectsQueue) {
            if (o != null && simple.equals(o.getClass().getSimpleName())) {
                n++;
            }
        }
        return n;
    }

    public static String run() throws Exception {
        Synthetic.Spec spec = new Synthetic.Spec();
        spec.seed = 9262L;
        spec.maxHealth = 200;
        spec.ascension = 0;
        spec.deck = new String[]{"Strike_R", "Defend_R"};
        Synthetic.build(spec, new Synthetic.SyntheticStep());

        World base = World.captureLive();
        int liveEffectsBefore = AbstractDungeon.effectList.size();
        int liveQueueBefore = AbstractDungeon.effectsQueue.size();
        int playedBefore = SfxMute.lastPlayed();

        String first = drinkAndGain(base);
        String second = bouncingFlask(base);

        int liveEffectsAfter = AbstractDungeon.effectList.size();
        int liveQueueAfter = AbstractDungeon.effectsQueue.size();
        int bouncedAfter = count("PotionBounceEffect");
        need(!World.anyInstalled(), "window still installed after S262");
        need(liveEffectsAfter == liveEffectsBefore && liveQueueAfter == liveQueueBefore
                && bouncedAfter == 0, "a sandbox effect survived in the live lists");
        String result = first + " | " + second + " | afterUninstall effects="
                + liveEffectsAfter + " bounce=" + bouncedAfter
                + " playedDelta=" + (SfxMute.lastPlayed() - playedBefore);
        Log.info("  S262 " + result);
        return result;
    }

    private static String drinkAndGain(World base) throws Exception {
        World w = base.fork();
        int beforeEffects = 0;
        int beforeFades = SfxMute.lastPlayed();
        boolean opened = false;
        try {
            w.install();
            Driver.begin();
            try {
                need(SfxMute.active(), "SfxMute is not active inside install");
                AbstractPotion p = PotionHelper.getPotion("Fire Potion");
                need(p != null, "Fire Potion missing");
                AbstractDungeon.player.potions.set(0, p);
                Driver.Drain d = Driver.usePotion(0, 0);
                opened = Driver.isAwaitingSelection();
                if (opened) {
                    Driver.resolveSelectionHeuristically();
                }
                AbstractPotion.playPotionSound();
                int bounce = count("PotionBounceEffect");
                beforeEffects = bounce;
                w.trimPresentation();
                need(count("PotionBounceEffect") == 0, "trim left a PotionBounceEffect");
            } finally {
                Driver.end();
                w.readBack();
            }
        } finally {
            if (w.isInstalled()) {
                w.uninstall();
            }
        }
        need(!SfxMute.active(), "SfxMute stayed active after uninstall");
        return "drink opened=" + opened + " bounceBeforeTrim=" + beforeEffects
                + " sfxAfter=" + SfxMute.lastPlayed()
                + " sfxDelta=" + (SfxMute.lastPlayed() - beforeFades);
    }

    private static String bouncingFlask(World base) throws Exception {
        World w = base.fork();
        int bounce = 0;
        int left = 0;
        try {
            w.install();
            Driver.begin();
            try {
                AbstractDungeon.actionManager.addToBottom(new BouncingFlaskAction(
                        AbstractDungeon.getMonsters().monsters.get(0), 3, 3));
                Driver.Drain d = Driver.drain(1000, 5000L);
                bounce = count("PotionBounceEffect");
                w.trimPresentation();
                left = count("PotionBounceEffect");
                need(left == 0, "trimPresentation left PotionBounceEffect after BouncingFlask");
            } finally {
                Driver.end();
                w.readBack();
            }
        } finally {
            if (w.isInstalled()) {
                w.uninstall();
            }
        }
        return "flaskBounceBeforeTrim=" + bounce + " after=" + left;
    }

    /** S263: a whole-search hold survives World install/uninstall and only the last release restores. */
    public static String sessionHold(World base) throws Exception {
        need(SfxMute.sessionDepth() == 0 && !SfxMute.active(), "SfxMute was held before S263");
        SfxMute.beginSession();
        try {
            SfxMute.beginSession();
            try {
                World w = base.fork();
                try {
                    w.install();
                    Driver.begin();
                    try {
                        need(SfxMute.active(), "session hold is not active inside install");
                        need(SfxMute.sessionDepth() == 2, "nested session depth lost");
                        CardCrawlGame.sound.play("ATTACK_HEAVY");
                    } finally {
                        Driver.end();
                        w.readBack();
                    }
                } finally {
                    if (w.isInstalled()) {
                        w.uninstall();
                    }
                }
                need(SfxMute.active(), "World.uninstall released the whole-session hold");
                CardCrawlGame.sound.play("ATTACK_HEAVY");
            } finally {
                SfxMute.endSession();
            }
            need(SfxMute.active() && SfxMute.sessionDepth() == 1,
                    "inner session release restored the live audio table too early");
        } finally {
            SfxMute.endSession();
        }
        need(!SfxMute.active() && SfxMute.sessionDepth() == 0,
                "SfxMute stayed held after the last session release");
        int closed = SfxMute.lastPlayed();
        need(closed == 2, "expected two swallowed plays across the window, got " + closed);
        return "session hold depth=2 -> 1 -> 0 activeAcrossUninstall=true swallowed=" + closed;
    }
}
