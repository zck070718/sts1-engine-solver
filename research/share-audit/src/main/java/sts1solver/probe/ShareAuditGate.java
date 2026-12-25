package sts1solver.probe;

import com.megacrit.cardcrawl.cards.AbstractCard;
import com.megacrit.cardcrawl.characters.AbstractPlayer;
import com.megacrit.cardcrawl.core.AbstractCreature;
import com.megacrit.cardcrawl.dungeons.AbstractDungeon;
import com.megacrit.cardcrawl.helpers.CardLibrary;
import com.megacrit.cardcrawl.monsters.AbstractMonster;
import com.megacrit.cardcrawl.powers.AbstractPower;
import com.megacrit.cardcrawl.powers.StrengthPower;
import com.megacrit.cardcrawl.powers.VulnerablePower;
import com.megacrit.cardcrawl.actions.common.ApplyPowerAction;
import com.megacrit.cardcrawl.random.Random;
import com.megacrit.cardcrawl.ui.panels.TopPanel;
import com.megacrit.cardcrawl.vfx.cardManip.CardGlowBorder;
import java.lang.reflect.Field;
import java.lang.reflect.Modifier;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import sts1solver.audit.ObjectSnapshot;
import sts1solver.audit.ReadSites;
import sts1solver.audit.ShareAudit;
import sts1solver.drive.Driver;
import sts1solver.mirror.ClonePolicy;
import sts1solver.mirror.Cloner;
import sts1solver.mirror.Digest;
import sts1solver.mirror.Statics;
import sts1solver.mirror.World;
import sts1solver.reflect.Reflect;
import sts1solver.scenario.Synthetic;
import sts1solver.util.Log;

/** S260: one end-to-end run of the four-layer shared-state candidate audit, in the live game. */
public final class ShareAuditGate {
    private ShareAuditGate() {}

    private static Field field(Class<?> k, String name) throws Exception {
        for (Class<?> q = k; q != null && q != Object.class; q = q.getSuperclass()) {
            try { return q.getDeclaredField(name); } catch (NoSuchFieldException ignored) {}
        }
        throw new NoSuchFieldException(k.getName() + '.' + name);
    }

    private static void tinyFight(long seed, String[] deck) {
        Synthetic.Spec spec = new Synthetic.Spec();
        spec.seed = seed; spec.maxHealth = 80; spec.ascension = 0; spec.deck = deck;
        spec.monsters = new String[]{"com.megacrit.cardcrawl.monsters.exordium.JawWorm"};
        Synthetic.build(spec, new Synthetic.SyntheticStep());
        Driver.drain(4000, 800L);
    }

    /** Digest omits RNG. Include every dungeon random generator's counter and xorshift seeds in the oracle. */
    private static String rngState() throws Exception {
        StringBuilder b = new StringBuilder();
        Field[] fs = AbstractDungeon.class.getDeclaredFields();
        Arrays.sort(fs, new Comparator<Field>() { public int compare(Field x, Field y) { return x.getName().compareTo(y.getName()); } });
        Field cf = field(Random.class, "counter"); cf.setAccessible(true);
        Field rf = field(Random.class, "random"); rf.setAccessible(true);
        for (Field f : fs) {
            if (!Modifier.isStatic(f.getModifiers()) || f.getType() != Random.class) continue;
            f.setAccessible(true);
            Object r = f.get(null);
            if (r == null) continue;
            Object xs = rf.get(r);
            long s0 = 0L, s1 = 0L;
            if (xs != null) {
                Field a = field(xs.getClass(), "seed0"); Field c = field(xs.getClass(), "seed1");
                a.setAccessible(true); c.setAccessible(true); s0 = a.getLong(xs); s1 = c.getLong(xs);
            }
            b.append(f.getName()).append('=').append(cf.getInt(r)).append(',').append(s0).append(',').append(s1).append('\n');
        }
        return b.toString();
    }

    private static String firstDifference(String a, String b) {
        if (a.equals(b)) return "identical";
        String[] x = a.split("\\n"), y = b.split("\\n");
        StringBuilder s = new StringBuilder(); int n = Math.max(x.length, y.length), shown = 0;
        for (int i = 0; i < n && shown < 3; i++) {
            String p = i < x.length ? x[i] : "<missing>", q = i < y.length ? y[i] : "<missing>";
            if (!p.equals(q)) { if (shown++ > 0) s.append(" | "); s.append(p).append(" => ").append(q); }
        }
        if (s.length() > 500) s.setLength(500);
        return s.toString();
    }

    private static double avgCaptureUs(Object root, int depth, int budget) {
        for (int i = 0; i < 20; i++) ObjectSnapshot.capture(root, depth, budget);
        long t = System.nanoTime();
        for (int i = 0; i < 100; i++) ObjectSnapshot.capture(root, depth, budget);
        return (System.nanoTime() - t) / 1000.0 / 100.0;
    }

    private static String changedText(List<String> changes) {
        StringBuilder b = new StringBuilder();
        for (int i = 0; i < changes.size(); i++) { if (i > 0) b.append("; "); b.append(changes.get(i)); }
        if (b.length() > 1500) b.setLength(1500);
        return b.toString();
    }

    private static void finish(String name, String candidate, String field, int depth, int budget,
                               ObjectSnapshot before, ObjectSnapshot after, String digest0, String digest1,
                               String rng0, String rng1, ReadSites.Result read, double forkMs,
                               double installMs, double snapBeforeMs, double actionMs, double snapAfterMs,
                               double capUs) {
        List<String> ch = before.changed(after);
        boolean dg = !digest0.equals(digest1), rg = !rng0.equals(rng1);
        String verdict = ShareAudit.decide(dg || rg, ch.size(), before.truncated || after.truncated, read);
        String writes = ch.isEmpty() ? "no changed leaf (writes=0; truncated=" + before.truncated + ")" : changedText(ch);
        String reads = read.summary(18) + " allReadsPresentation=" + read.allReadsPresentation();
        String oracle = "digestChanged=" + dg + " rngChanged=" + rg + " digestDiff=" + firstDifference(digest0, digest1)
                + " rngDiff=" + firstDifference(rng0, rng1);
        String cost = String.format(Locale.ROOT,
                "fork=%.1fms installs=%.1fms beforeSnap=%.3fms afterSnap=%.3fms diff=%.3fms action=%.3fms readScan=%.1fms avgCapture=%.2fus depth=%d budget=%d objectsBefore=%d",
                forkMs, installMs, snapBeforeMs, snapAfterMs, diffMs(before, after), actionMs, read.nanos / 1e6, capUs, depth, budget, before.objects);
        Log.info(String.format(Locale.ROOT, "  S260 case=%s depth=%d budget=%d changes=%d", name, depth, budget, ch.size()));
        ShareAudit.add(new ShareAudit.Outcome(name, candidate, field, verdict, ch.size(), writes, reads, oracle, cost));
    }

    private static double diffMs(ObjectSnapshot before, ObjectSnapshot after) {
        long t = System.nanoTime(); before.changed(after); return (System.nanoTime() - t) / 1e6;
    }

    private static ReadSites.Result scan(Class<?> c, String f) {
        ReadSites.Result r = ReadSites.scan(c, f);
        Log.info("  S260 READSCAN " + c.getSimpleName() + '.' + f + " -> " + r.summary(24)
                + " allPresentation=" + r.allReadsPresentation() + " complete=" + r.complete()
                + " error=" + r.error + " skipped=" + r.jarClassesSkipped);
        return r;
    }

    private static AbstractPower bombPower(AbstractPlayer p) {
        for (int i = 0; i < p.powers.size(); i++) {
            AbstractPower pow = p.powers.get(i);
            if (pow != null && "TheBombPower".equals(pow.getClass().getSimpleName())) return pow;
        }
        return null;
    }

    private static AbstractPower powerBySimpleName(AbstractCreature c, String simple) {
        for (int i = 0; i < c.powers.size(); i++) {
            AbstractPower pow = c.powers.get(i);
            if (pow != null && simple.equals(pow.getClass().getSimpleName())) return pow;
        }
        return null;
    }

    private static boolean replacePower(AbstractCreature c, AbstractPower shared) {
        for (int i = 0; i < c.powers.size(); i++) {
            AbstractPower pow = c.powers.get(i);
            if (pow != null && shared != null && pow.getClass() == shared.getClass()) {
                c.powers.set(i, shared);
                return true;
            }
        }
        return false;
    }

    public static void all() {
        ShareAudit.reset();
        try { redFlash(); } catch (Throwable t) { Probe.check(false, "S260 redFlash case ran", String.valueOf(t)); }
        try { glowBorder(); } catch (Throwable t) { Probe.check(false, "S260 glowBorder case ran", String.valueOf(t)); }
        try { glowScale(); } catch (Throwable t) { Probe.check(false, "S260 glowScale case ran", String.valueOf(t)); }
        try { bomb(); } catch (Throwable t) { Probe.check(false, "S260 bomb case ran", String.valueOf(t)); }
        try { random(); } catch (Throwable t) { Probe.check(false, "S260 random case ran", String.valueOf(t)); }
        try { noOp(); } catch (Throwable t) { Probe.check(false, "S260 noOp case ran", String.valueOf(t)); }
        try { budget(); } catch (Throwable t) { Probe.check(false, "S260 budget case ran", String.valueOf(t)); }
        try { vulnerable(); } catch (Throwable t) { Probe.check(false, "S260 vulnerable case ran", String.valueOf(t)); }
        try { strength(); } catch (Throwable t) { Probe.check(false, "S260 strength case ran", String.valueOf(t)); }
        try { heuristicNameTrap(); } catch (Throwable t) { Probe.check(false, "S260 heuristic name trap ran", String.valueOf(t)); }
        try { restrictedCloneScan(); } catch (Throwable t) { Probe.check(false, "S260 restricted clone-field scan ran", String.valueOf(t)); }
        try {
            String p = ShareAudit.writeReport("S260 live-game self-test of the 4-layer shared-state candidate audit. Not wired into solver.");
            Log.info("  S260 report=" + p + " outcomes=" + ShareAudit.outcomes().size());
        } catch (Throwable t) { Probe.check(false, "S260 audit report written", String.valueOf(t)); }
    }

    public static void redFlash() throws Exception {
        World base = null, a = null, b = null; boolean ai = false, bi = false;
        try {
            tinyFight(9260L, new String[]{"Strike_R", "Strike_R", "Defend_R", "Defend_R", "Defend_R"});
            ShareAuditProbe.setFlashTimer(0f);
            long t0 = System.nanoTime(); base = World.captureLive(); a = base.fork(); b = base.fork();
            double forkMs = (System.nanoTime() - t0) / 1e6;
            long ti = System.nanoTime(); b.install(); bi = true; double installMs = (System.nanoTime() - ti) / 1e6;
            String d0 = Digest.ofCurrent(), r0 = rngState(); b.uninstall(); bi = false;
            a.install(); ai = true;
            Object top = AbstractDungeon.topPanel;
            long s0 = System.nanoTime(); ObjectSnapshot before = ObjectSnapshot.capture(top, 1, 600); double sb = (System.nanoTime() - s0) / 1e6;
            long ta = System.nanoTime(); AbstractDungeon.topPanel.flashRed(); double actionMs = (System.nanoTime() - ta) / 1e6;
            long s1 = System.nanoTime(); ObjectSnapshot after = ObjectSnapshot.capture(top, 1, 600); double sa = (System.nanoTime() - s1) / 1e6;
            double capUs = avgCaptureUs(top, 1, 600);
            a.uninstall(); ai = false;
            b.install(); bi = true; String d1 = Digest.ofCurrent(), r1 = rngState(); b.uninstall(); bi = false;
            ReadSites.Result rd = scan(TopPanel.class, "flashRedTimer");
            List<String> ch = before.changed(after);
            ShareAudit.Outcome dummyCheck = null; // the real outcome is produced below
            finish("redFlash", TopPanel.class.getName(), "flashRedTimer", 1, 600, before, after, d0, d1, r0, r1, rd, forkMs, installMs, sb, actionMs, sa, capUs);
            String verdict = ShareAudit.outcomes().get(ShareAudit.outcomes().size() - 1).verdict;
            Probe.check(ch.toString().contains("flashRedTimer") && ch.toString().contains("0.0 -> 1.0"),
                    "S260 snapshot sees topPanel.flashRedTimer 0 -> 1 across the window", ch.toString());
            Probe.check(!d0.equals(d1) ? false : true, "S260 red flash leaves Digest unchanged", firstDifference(d0, d1));
            Probe.check(ShareAudit.CANDIDATE.equals(verdict), "S260 red flash gets CANDIDATE_WHITELIST", verdict);
        } finally {
            if (ai && a != null) try { a.uninstall(); } catch (Throwable ignored) {}
            if (bi && b != null) try { b.uninstall(); } catch (Throwable ignored) {}
            try { ShareAuditProbe.setFlashTimer(0f); } catch (Throwable ignored) {}
        }
    }

    @SuppressWarnings("unchecked")
    private static ArrayList<CardGlowBorder> glowList(AbstractCard c) throws Exception {
        Field f = field(AbstractCard.class, "glowList"); f.setAccessible(true); return (ArrayList<CardGlowBorder>) f.get(c);
    }

    private static AbstractCard withUuid(AbstractPlayer p, String uuid) {
        for (int i = 0; i < p.hand.size(); i++) if (String.valueOf(p.hand.group.get(i).uuid).equals(uuid)) return p.hand.group.get(i);
        throw new RuntimeException("no hand card with uuid " + uuid);
    }

    public static void glowBorder() throws Exception {
        World base = null, a = null, b = null; boolean ai = false, bi = false;
        try {
            tinyFight(9261L, new String[]{"Strike_R", "Strike_R", "Defend_R", "Defend_R", "Defend_R"});
            long t0 = System.nanoTime(); base = World.captureLive(); a = base.fork(); b = base.fork();
            double forkMs = (System.nanoTime() - t0) / 1e6; double installMs = 0;
            a.install(); ai = true;
            AbstractCard ca = AbstractDungeon.player.hand.group.get(0);
            CardGlowBorder shared = new CardGlowBorder(ca);
            ArrayList<CardGlowBorder> la = glowList(ca); la.clear(); la.add(shared);
            String uuid = String.valueOf(ca.uuid); a.uninstall(); ai = false;
            long ti = System.nanoTime(); b.install(); bi = true; installMs += (System.nanoTime() - ti) / 1e6;
            AbstractCard cb = withUuid(AbstractDungeon.player, uuid);
            ArrayList<CardGlowBorder> lb = glowList(cb); lb.clear(); lb.add(shared);
            String d0 = Digest.ofCurrent(), r0 = rngState(); b.uninstall(); bi = false;
            ti = System.nanoTime(); a.install(); ai = true; installMs += (System.nanoTime() - ti) / 1e6;
            long s0 = System.nanoTime(); ObjectSnapshot before = ObjectSnapshot.capture(shared, 1, 600); double sb = (System.nanoTime() - s0) / 1e6;
            long ta = System.nanoTime(); ca.stopGlowing(); double actionMs = (System.nanoTime() - ta) / 1e6;
            long s1 = System.nanoTime(); ObjectSnapshot after = ObjectSnapshot.capture(shared, 1, 600); double sa = (System.nanoTime() - s1) / 1e6;
            double capUs = avgCaptureUs(shared, 1, 600);
            a.uninstall(); ai = false;
            ti = System.nanoTime(); b.install(); bi = true; installMs += (System.nanoTime() - ti) / 1e6;
            String d1 = Digest.ofCurrent(), r1 = rngState(); b.uninstall(); bi = false;
            ReadSites.Result rd = scan(CardGlowBorder.class, "duration");
            List<String> ch = before.changed(after);
            finish("glowBorderDuration", CardGlowBorder.class.getName(), "AbstractGameEffect.duration", 1, 600,
                    before, after, d0, d1, r0, r1, rd, forkMs, installMs, sb, actionMs, sa, capUs);
            String verdict = ShareAudit.outcomes().get(ShareAudit.outcomes().size() - 1).verdict;
            Probe.check(ch.toString().contains("duration"), "S260 snapshot sees the shared CardGlowBorder.duration change", ch.toString());
            Probe.check(d0.equals(d1), "S260 stopping a shared glow border does not change Digest", firstDifference(d0, d1));
            Probe.check(ShareAudit.CLONE.equals(verdict), "S260 a broad inherited field with non-presentation readers is conservatively NOT whitelisted", verdict);
        } finally {
            if (ai && a != null) try { a.uninstall(); } catch (Throwable ignored) {}
            if (bi && b != null) try { b.uninstall(); } catch (Throwable ignored) {}
        }
    }

    /** A field owned by the animation itself: update() writes scale, render() is its only reader. */
    public static void glowScale() throws Exception {
        World base = null, a = null, b = null; boolean ai = false, bi = false;
        try {
            tinyFight(9266L, new String[]{"Strike_R", "Strike_R", "Defend_R", "Defend_R", "Defend_R"});
            long t0 = System.nanoTime(); base = World.captureLive(); a = base.fork(); b = base.fork();
            double forkMs = (System.nanoTime() - t0) / 1e6; double installMs = 0;
            a.install(); ai = true;
            AbstractCard ca = AbstractDungeon.player.hand.group.get(0);
            CardGlowBorder shared = new CardGlowBorder(ca);
            ArrayList<CardGlowBorder> la = glowList(ca); la.clear(); la.add(shared);
            String uuid = String.valueOf(ca.uuid); a.uninstall(); ai = false;
            long ti = System.nanoTime(); b.install(); bi = true; installMs += (System.nanoTime() - ti) / 1e6;
            AbstractCard cb = withUuid(AbstractDungeon.player, uuid);
            ArrayList<CardGlowBorder> lb = glowList(cb); lb.clear(); lb.add(shared);
            String d0 = Digest.ofCurrent(), r0 = rngState(); b.uninstall(); bi = false;
            ti = System.nanoTime(); a.install(); ai = true; installMs += (System.nanoTime() - ti) / 1e6;
            long s0 = System.nanoTime(); ObjectSnapshot before = ObjectSnapshot.capture(shared, 1, 600); double sb = (System.nanoTime() - s0) / 1e6;
            long ta = System.nanoTime(); shared.update(); double actionMs = (System.nanoTime() - ta) / 1e6;
            long s1 = System.nanoTime(); ObjectSnapshot after = ObjectSnapshot.capture(shared, 1, 600); double sa = (System.nanoTime() - s1) / 1e6;
            double capUs = avgCaptureUs(shared, 1, 600);
            a.uninstall(); ai = false;
            ti = System.nanoTime(); b.install(); bi = true; installMs += (System.nanoTime() - ti) / 1e6;
            String d1 = Digest.ofCurrent(), r1 = rngState(); b.uninstall(); bi = false;
            ReadSites.Result rd = scan(CardGlowBorder.class, "scale");
            List<String> ch = before.changed(after);
            finish("glowAnimationScale", CardGlowBorder.class.getName(), "scale", 1, 600,
                    before, after, d0, d1, r0, r1, rd, forkMs, installMs, sb, actionMs, sa, capUs);
            String verdict = ShareAudit.outcomes().get(ShareAudit.outcomes().size() - 1).verdict;
            Probe.check(ch.toString().contains("scale"), "S260 snapshot sees the shared glow border's scale update", ch.toString());
            Probe.check(d0.equals(d1), "S260 updating a shared glow animation does not change Digest", firstDifference(d0, d1));
            Probe.check(ShareAudit.CANDIDATE.equals(verdict), "S260 a presentation-only animation field gets CANDIDATE_WHITELIST", verdict);
        } finally {
            if (ai && a != null) try { a.uninstall(); } catch (Throwable ignored) {}
            if (bi && b != null) try { b.uninstall(); } catch (Throwable ignored) {}
        }
    }

    public static void bomb() throws Exception {
        World pre = null, post = null, a = null, b = null;
        boolean preI = false, begun = false, ai = false, bi = false;
        try {
            tinyFight(9262L, new String[]{"Strike_R", "Strike_R", "Strike_R", "Defend_R", "Defend_R"});
            pre = World.captureLive(); pre.install(); preI = true; Driver.begin(); begun = true;
            AbstractPlayer p = AbstractDungeon.player;
            AbstractCard bomb = CardLibrary.getCopy("The Bomb"); p.hand.addToTop(bomb);
            Driver.play(bomb, null, bomb.cost);
            AbstractPower live = bombPower(p);
            Probe.check(live != null && live.amount == 3, "S260 bomb fixture has the fuse at 3", "power=" + live);
            post = World.captureLive();
            pre.uninstall(); preI = false;
            long t0 = System.nanoTime(); a = post.fork(); b = post.fork(); double forkMs = (System.nanoTime() - t0) / 1e6;
            double installMs = 0;
            a.install(); ai = true; AbstractPower shared = bombPower(AbstractDungeon.player);
            Probe.check(shared != null, "S260 fork A has a shared TheBombPower to place in fork B", "null");
            a.uninstall(); ai = false;
            b.install(); bi = true;
            AbstractPlayer pb = AbstractDungeon.player; boolean replaced = false;
            for (int i = 0; i < pb.powers.size(); i++) if (pb.powers.get(i) != null && pb.powers.get(i).getClass().getSimpleName().equals("TheBombPower")) { pb.powers.set(i, shared); replaced = true; }
            Probe.check(replaced, "S260 fork B now shares fork A's bomb power object", "not replaced");
            String d0 = Digest.ofCurrent(), r0 = rngState(); b.uninstall(); bi = false;
            long ti = System.nanoTime(); a.install(); ai = true; installMs += (System.nanoTime() - ti) / 1e6;
            long s0 = System.nanoTime(); ObjectSnapshot before = ObjectSnapshot.capture(shared, 1, 600); double sb = (System.nanoTime() - s0) / 1e6;
            long ta = System.nanoTime(); Driver.Drain drain = Driver.endTurn(3000L); double actionMs = (System.nanoTime() - ta) / 1e6;
            long s1 = System.nanoTime(); ObjectSnapshot after = ObjectSnapshot.capture(shared, 1, 600); double sa = (System.nanoTime() - s1) / 1e6;
            double capUs = avgCaptureUs(shared, 1, 600);
            a.uninstall(); ai = false;
            ti = System.nanoTime(); b.install(); bi = true; installMs += (System.nanoTime() - ti) / 1e6;
            String d1 = Digest.ofCurrent(), r1 = rngState(); b.uninstall(); bi = false;
            ReadSites.Result rd = scan(com.megacrit.cardcrawl.powers.TheBombPower.class, "amount");
            List<String> ch = before.changed(after);
            finish("bombFuseDelayed", com.megacrit.cardcrawl.powers.TheBombPower.class.getName(), "AbstractPower.amount", 1, 600,
                    before, after, d0, d1, r0, r1, rd, forkMs, installMs, sb, actionMs, sa, capUs);
            String verdict = ShareAudit.outcomes().get(ShareAudit.outcomes().size() - 1).verdict;
            Probe.check(ch.toString().contains("amount") && ch.toString().contains("3 -> 2"),
                    "S260 snapshot sees the bomb fuse amount 3 -> 2 before any HP moves", ch.toString());
            Probe.check(ShareAudit.CLONE.equals(verdict), "S260 delayed fuse is MUST_CLONE via polluted fork digest", verdict);
        } finally {
            if (ai && a != null) try { a.uninstall(); } catch (Throwable ignored) {}
            if (bi && b != null) try { b.uninstall(); } catch (Throwable ignored) {}
            if (preI && pre != null) try { pre.uninstall(); } catch (Throwable ignored) {}
            if (begun) try { Driver.end(); } catch (Throwable ignored) {}
        }
    }

    public static void random() throws Exception {
        World base = null, a = null, b = null; boolean ai = false, bi = false;
        try {
            tinyFight(9263L, new String[]{"Strike_R", "Strike_R", "Defend_R", "Defend_R", "Defend_R"});
            long t0 = System.nanoTime(); base = World.captureLive(); a = base.fork(); b = base.fork();
            double forkMs = (System.nanoTime() - t0) / 1e6; double installMs = 0;
            a.install(); ai = true; Random shared = AbstractDungeon.miscRng; a.uninstall(); ai = false;
            long ti = System.nanoTime(); b.install(); bi = true; installMs += (System.nanoTime() - ti) / 1e6;
            AbstractDungeon.miscRng = shared;
            String d0 = Digest.ofCurrent(), r0 = rngState(); b.uninstall(); bi = false;
            ti = System.nanoTime(); a.install(); ai = true; installMs += (System.nanoTime() - ti) / 1e6;
            long s0 = System.nanoTime(); ObjectSnapshot before = ObjectSnapshot.capture(shared, 2, 600); double sb = (System.nanoTime() - s0) / 1e6;
            long ta = System.nanoTime(); shared.random(100); double actionMs = (System.nanoTime() - ta) / 1e6;
            long s1 = System.nanoTime(); ObjectSnapshot after = ObjectSnapshot.capture(shared, 2, 600); double sa = (System.nanoTime() - s1) / 1e6;
            double capUs = avgCaptureUs(shared, 2, 600);
            a.uninstall(); ai = false;
            ti = System.nanoTime(); b.install(); bi = true; installMs += (System.nanoTime() - ti) / 1e6;
            AbstractDungeon.miscRng = shared;
            String d1 = Digest.ofCurrent(), r1 = rngState(); b.uninstall(); bi = false;
            ReadSites.Result rd = scan(Random.class, "counter");
            List<String> ch = before.changed(after);
            finish("randomCounterHidden", Random.class.getName(), "counter + RandomXS128 seeds", 2, 600,
                    before, after, d0, d1, r0, r1, rd, forkMs, installMs, sb, actionMs, sa, capUs);
            String verdict = ShareAudit.outcomes().get(ShareAudit.outcomes().size() - 1).verdict;
            Probe.check(!ch.isEmpty(), "S260 snapshot sees the random generator state change", ch.toString());
            Probe.check(ShareAudit.CLONE.equals(verdict), "S260 hidden shared RNG state is MUST_CLONE (counter oracle catches what Digest misses)", verdict);
        } finally {
            if (ai && a != null) try { a.uninstall(); } catch (Throwable ignored) {}
            if (bi && b != null) try { b.uninstall(); } catch (Throwable ignored) {}
        }
    }

    public static void noOp() throws Exception {
        World base = null, a = null, b = null; boolean ai = false, bi = false;
        try {
            tinyFight(9264L, new String[]{"Strike_R", "Strike_R", "Defend_R", "Defend_R", "Defend_R"});
            base = World.captureLive(); a = base.fork(); b = base.fork();
            a.install(); ai = true; ShareAuditProbe.setFlashTimer(1f); AbstractDungeon.topPanel.flashRed(); a.uninstall(); ai = false;
            b.install(); bi = true; String d0 = Digest.ofCurrent(), r0 = rngState(); b.uninstall(); bi = false;
            a.install(); ai = true; Object top = AbstractDungeon.topPanel;
            long s0 = System.nanoTime(); ObjectSnapshot before = ObjectSnapshot.capture(top, 1, 600); double sb = (System.nanoTime() - s0) / 1e6;
            long ta = System.nanoTime(); AbstractDungeon.topPanel.flashRed(); double actionMs = (System.nanoTime() - ta) / 1e6;
            long s1 = System.nanoTime(); ObjectSnapshot after = ObjectSnapshot.capture(top, 1, 600); double sa = (System.nanoTime() - s1) / 1e6;
            double capUs = avgCaptureUs(top, 1, 600);
            a.uninstall(); ai = false;
            b.install(); bi = true; String d1 = Digest.ofCurrent(), r1 = rngState(); b.uninstall(); bi = false;
            ReadSites.Result rd = scan(TopPanel.class, "flashRedTimer");
            finish("sameValueWrite", TopPanel.class.getName(), "flashRedTimer", 1, 600,
                    before, after, d0, d1, r0, r1, rd, 0, 0, sb, actionMs, sa, capUs);
            String verdict = ShareAudit.outcomes().get(ShareAudit.outcomes().size() - 1).verdict;
            Probe.check(ShareAudit.INCONCLUSIVE.equals(verdict),
                    "S260 a write that leaves the value unchanged is INCONCLUSIVE, not whitelisted", verdict);
        } finally {
            if (ai && a != null) try { a.uninstall(); } catch (Throwable ignored) {}
            if (bi && b != null) try { b.uninstall(); } catch (Throwable ignored) {}
            try { ShareAuditProbe.setFlashTimer(0f); } catch (Throwable ignored) {}
        }
    }

    /** A real gameplay read of AbstractPower.amount: a shared Vulnerable fades 3 -> 2 at round end. */
    public static void vulnerable() throws Exception {
        World pre = null, post = null, a = null, b = null;
        boolean preI = false, begun = false, ai = false, bi = false;
        try {
            tinyFight(9267L, new String[]{"Strike_R", "Strike_R", "Defend_R", "Defend_R", "Defend_R"});
            pre = World.captureLive(); pre.install(); preI = true; Driver.begin(); begun = true;
            AbstractMonster m = AbstractDungeon.getMonsters().monsters.get(0);
            m.addPower(new VulnerablePower(m, 3, false));
            AbstractPower shared = powerBySimpleName(m, "VulnerablePower");
            Probe.check(shared != null && shared.amount == 3, "S260 vulnerable fixture amount starts at 3", String.valueOf(shared));
            post = World.captureLive(); pre.uninstall(); preI = false;
            long t0 = System.nanoTime(); a = post.fork(); b = post.fork(); double forkMs = (System.nanoTime() - t0) / 1e6;
            double installMs = 0;
            long ti = System.nanoTime(); a.install(); ai = true; installMs += (System.nanoTime() - ti) / 1e6;
            shared = powerBySimpleName(AbstractDungeon.getMonsters().monsters.get(0), "VulnerablePower");
            a.uninstall(); ai = false;
            ti = System.nanoTime(); b.install(); bi = true; installMs += (System.nanoTime() - ti) / 1e6;
            boolean replaced = replacePower(AbstractDungeon.getMonsters().monsters.get(0), shared);
            Probe.check(replaced, "S260 fork B shares fork A's VulnerablePower object", "not replaced");
            String d0 = Digest.ofCurrent(), r0 = rngState(); b.uninstall(); bi = false;
            ti = System.nanoTime(); a.install(); ai = true; installMs += (System.nanoTime() - ti) / 1e6;
            long s0 = System.nanoTime(); ObjectSnapshot before = ObjectSnapshot.capture(shared, 1, 600); double sb = (System.nanoTime() - s0) / 1e6;
            long ta = System.nanoTime(); shared.atEndOfRound(); Driver.drain(2000, 2500L); double actionMs = (System.nanoTime() - ta) / 1e6;
            long s1 = System.nanoTime(); ObjectSnapshot after = ObjectSnapshot.capture(shared, 1, 600); double sa = (System.nanoTime() - s1) / 1e6;
            double capUs = avgCaptureUs(shared, 1, 600);
            Probe.check(shared.amount == 2, "S260 VulnerablePower.amount is 3 -> 2 after atEndOfRound", "amount=" + shared.amount);
            a.uninstall(); ai = false;
            ti = System.nanoTime(); b.install(); bi = true; installMs += (System.nanoTime() - ti) / 1e6;
            String d1 = Digest.ofCurrent(), r1 = rngState(); b.uninstall(); bi = false;
            ReadSites.Result rd = scan(VulnerablePower.class, "amount");
            List<String> ch = before.changed(after);
            finish("vulnerableAmount", VulnerablePower.class.getName(), "AbstractPower.amount", 1, 600,
                    before, after, d0, d1, r0, r1, rd, forkMs, installMs, sb, actionMs, sa, capUs);
            String verdict = ShareAudit.outcomes().get(ShareAudit.outcomes().size() - 1).verdict;
            Probe.check(ch.toString().contains("amount") && ch.toString().contains("3 -> 2"),
                    "S260 snapshot sees VulnerablePower.amount 3 -> 2", ch.toString());
            Probe.check(ShareAudit.CLONE.equals(verdict), "S260 VulnerablePower.amount is MUST_CLONE", verdict);
        } finally {
            if (ai && a != null) try { a.uninstall(); } catch (Throwable ignored) {}
            if (bi && b != null) try { b.uninstall(); } catch (Throwable ignored) {}
            if (preI && pre != null) try { pre.uninstall(); } catch (Throwable ignored) {}
            if (begun) try { Driver.end(); } catch (Throwable ignored) {}
        }
    }

    /** A StrengthPower already on the player is stacked with ApplyPowerAction: shared amount 1 -> 3. */
    public static void strength() throws Exception {
        World pre = null, post = null, a = null, b = null;
        boolean preI = false, begun = false, ai = false, bi = false;
        try {
            tinyFight(9268L, new String[]{"Strike_R", "Strike_R", "Defend_R", "Defend_R", "Defend_R"});
            pre = World.captureLive(); pre.install(); preI = true; Driver.begin(); begun = true;
            AbstractPlayer p = AbstractDungeon.player; p.addPower(new StrengthPower(p, 1));
            AbstractPower shared = powerBySimpleName(p, "StrengthPower");
            Probe.check(shared != null && shared.amount == 1, "S260 strength fixture amount starts at 1", String.valueOf(shared));
            post = World.captureLive(); pre.uninstall(); preI = false;
            long t0 = System.nanoTime(); a = post.fork(); b = post.fork(); double forkMs = (System.nanoTime() - t0) / 1e6;
            double installMs = 0;
            long ti = System.nanoTime(); a.install(); ai = true; installMs += (System.nanoTime() - ti) / 1e6;
            shared = powerBySimpleName(AbstractDungeon.player, "StrengthPower"); a.uninstall(); ai = false;
            ti = System.nanoTime(); b.install(); bi = true; installMs += (System.nanoTime() - ti) / 1e6;
            boolean replaced = replacePower(AbstractDungeon.player, shared);
            Probe.check(replaced, "S260 fork B shares fork A's StrengthPower object", "not replaced");
            String d0 = Digest.ofCurrent(), r0 = rngState(); b.uninstall(); bi = false;
            ti = System.nanoTime(); a.install(); ai = true; installMs += (System.nanoTime() - ti) / 1e6;
            long s0 = System.nanoTime(); ObjectSnapshot before = ObjectSnapshot.capture(shared, 1, 600); double sb = (System.nanoTime() - s0) / 1e6;
            long ta = System.nanoTime();
            AbstractPlayer pa = AbstractDungeon.player;
            AbstractDungeon.actionManager.addToBottom(new ApplyPowerAction(pa, pa, new StrengthPower(pa, 2), 2));
            Driver.drain(2000, 2500L);
            double actionMs = (System.nanoTime() - ta) / 1e6;
            long s1 = System.nanoTime(); ObjectSnapshot after = ObjectSnapshot.capture(shared, 1, 600); double sa = (System.nanoTime() - s1) / 1e6;
            double capUs = avgCaptureUs(shared, 1, 600);
            Probe.check(shared.amount == 3, "S260 StrengthPower.amount is 1 -> 3 after ApplyPowerAction stacks 2", "amount=" + shared.amount);
            a.uninstall(); ai = false;
            ti = System.nanoTime(); b.install(); bi = true; installMs += (System.nanoTime() - ti) / 1e6;
            String d1 = Digest.ofCurrent(), r1 = rngState(); b.uninstall(); bi = false;
            ReadSites.Result rd = scan(StrengthPower.class, "amount");
            List<String> ch = before.changed(after);
            finish("strengthStack", StrengthPower.class.getName(), "AbstractPower.amount", 1, 600,
                    before, after, d0, d1, r0, r1, rd, forkMs, installMs, sb, actionMs, sa, capUs);
            String verdict = ShareAudit.outcomes().get(ShareAudit.outcomes().size() - 1).verdict;
            Probe.check(ch.toString().contains("amount") && ch.toString().contains("1 -> 3"),
                    "S260 snapshot sees StrengthPower.amount 1 -> 3", ch.toString());
            Probe.check(ShareAudit.CLONE.equals(verdict), "S260 StrengthPower.amount is MUST_CLONE", verdict);
        } finally {
            if (ai && a != null) try { a.uninstall(); } catch (Throwable ignored) {}
            if (bi && b != null) try { b.uninstall(); } catch (Throwable ignored) {}
            if (preI && pre != null) try { pre.uninstall(); } catch (Throwable ignored) {}
            if (begun) try { Driver.end(); } catch (Throwable ignored) {}
        }
    }

    /** Adversarial check of the static hint, NOT a real whitelist case. */
    private static final class NameTrap {
        private int gameState = 7;
        public int update() { return gameState + 1; }
    }

    public static void heuristicNameTrap() throws Exception {
        ReadSites.Result rd = ReadSites.scan(NameTrap.class, "gameState");
        Log.info("  S260 ADVERSARIAL NameTrap.gameState readSites=" + rd.summary(20)
                + " allPresentation=" + rd.allReadsPresentation() + " complete=" + rd.complete());
        Probe.check(rd.complete() && !rd.reads.isEmpty(), "S260 adversarial name trap has a readable field", rd.summary(20));
        Probe.check(rd.allReadsPresentation(), "S260 LIMIT: name-only classifier calls NameTrap.update() a presentation read", rd.summary(20));
        String verdict = ShareAudit.decide(false, 1, false, rd);
        Probe.check(ShareAudit.CANDIDATE.equals(verdict),
                "S260 LIMIT: name-only static hint would admit a game-state field read in update(); naming alone is not proof", verdict);
    }

    /** Count and sample the fields actually copied by a Cloner pass over the current static roots. */
    public static void restrictedCloneScan() throws Exception {
        tinyFight(9269L, new String[]{"Strike_R", "Strike_R", "Defend_R", "Defend_R", "Defend_R"});
        long tc = System.nanoTime(); Cloner c = new Cloner();
        java.lang.reflect.Method cc = World.class.getDeclaredMethod("copyContainer", Cloner.class, Object.class); cc.setAccessible(true);
        java.lang.reflect.Method dc = World.class.getDeclaredMethod("deepContainer", Cloner.class, Object.class); dc.setAccessible(true);
        int nSpec = 0, invoked = 0, failed = 0;
        for (Statics.Spec sp : Statics.specs()) {
            if (sp == null || sp.field == null) continue; nSpec++;
            Object v; try { v = Reflect.get(sp.field, null); } catch (Throwable t) { failed++; continue; }
            if (v == null) continue;
            try {
                switch (sp.kind) {
                    case CLONE: c.copy(v); invoked++; break;
                    case CONTAINER: cc.invoke(null, c, v); invoked++; break;
                    case MUTABLE_CONTAINER: dc.invoke(null, c, v); invoked++; break;
                    default: break;
                }
            } catch (Throwable t) { failed++; }
        }
        double cloneMs = (System.nanoTime() - tc) / 1e6;
        java.util.LinkedHashMap<String, Field> slots = new java.util.LinkedHashMap<String, Field>();
        int game = 0, jdk = 0, other = 0, objectCount = 0;
        for (Object original : c.identity().keySet()) {
            if (original == null || original.getClass().isArray()) continue; objectCount++;
            if (ClonePolicy.share(original, original.getClass())) continue;
            List<Field> fs; try { fs = Reflect.instanceFields(original.getClass()); } catch (Throwable t) { continue; }
            for (int i = 0; i < fs.size(); i++) {
                Field f = fs.get(i);
                if (ClonePolicy.shareField(f)) continue;
                String key = f.getDeclaringClass().getName() + '#' + f.getName() + ':' + f.getType().getName();
                if (slots.put(key, f) == null) {
                    String n = f.getDeclaringClass().getName();
                    if (n.startsWith("com.megacrit.cardcrawl.")) game++;
                    else if (n.startsWith("java.") || n.startsWith("javax.") || n.startsWith("sun.") || n.startsWith("jdk.")) jdk++;
                    else other++;
                }
            }
        }
        Log.info(String.format(Locale.ROOT,
                "  S260 RESTRICTEDCLONE specs=%d invoked=%d failed=%d cloneMs=%.1f objects=%d copiedFieldSlots=%d game=%d jdk=%d other=%d",
                nSpec, invoked, failed, cloneMs, objectCount, slots.size(), game, jdk, other));
        List<Field> all = new ArrayList<Field>(slots.values());
        int want = 6, got = 0; long totalNs = 0; StringBuilder names = new StringBuilder();
        int step = Math.max(1, all.size() / (want * 4));
        for (int i = 0; i < all.size() && got < want; i += step) {
            Field f = all.get(i);
            long w = System.nanoTime(); ReadSites.Result rr = ReadSites.scan(f.getDeclaringClass(), f.getName());
            double wallMs = (System.nanoTime() - w) / 1e6;
            if (wallMs < 20.0) continue; // already in ReadSites.CACHE from the earlier cases
            got++; totalNs += (System.nanoTime() - w);
            if (names.length() > 0) names.append(", ");
            names.append(f.getDeclaringClass().getSimpleName()).append('.').append(f.getName()).append('=').append(Math.round(wallMs)).append("ms");
            Log.info(String.format(Locale.ROOT, "  S260 RESTRICTEDCLONE sample %s.%s = %.1fms reads=%d allPresentation=%s complete=%s",
                    f.getDeclaringClass().getSimpleName(), f.getName(), wallMs, rr.reads.size(), rr.allReadsPresentation(), rr.complete()));
        }
        double avgMs = got == 0 ? 0.0 : totalNs / 1e6 / got;
        Log.info(String.format(Locale.ROOT,
                "  S260 RESTRICTEDCLONE samples=%d avg=%.1fms estimatedAll=%.1fs samplesList=[%s]",
                got, avgMs, avgMs * slots.size() / 1000.0, names));
    }

    public static void budget() throws Exception {
        World w = null; boolean wi = false;
        try {
            tinyFight(9265L, new String[]{"Strike_R", "Strike_R", "Defend_R", "Defend_R", "Defend_R"});
            w = World.captureLive(); w.install(); wi = true;
            Object root = AbstractDungeon.player;
            long t = System.nanoTime(); ObjectSnapshot snap = ObjectSnapshot.capture(root, 2, 200); double ms = (System.nanoTime() - t) / 1e6;
            Probe.check(snap.truncated, "S260 oversized object graph hits the hard snapshot budget", "objects=" + snap.objects);
            String verdict = ShareAudit.decide(false, 1, true, scan(TopPanel.class, "flashRedTimer"));
            Probe.check(ShareAudit.INCONCLUSIVE.equals(verdict),
                    "S260 a truncated snapshot cannot produce a whitelist even with a changed field", verdict);
            String cost = String.format(Locale.ROOT, "oneSnap=%.1fms budgetObjects=200 observedObjects=%d depth=2 truncated=%s", ms, snap.objects, snap.truncated);
            ShareAudit.add(new ShareAudit.Outcome("largeGraphBudget", root.getClass().getName(), "<whole player graph>",
                    ShareAudit.INCONCLUSIVE, 1, "budget cut the graph before a complete diff could be trusted: " + cost,
                    "not evaluated: incomplete snapshot", "not evaluated: incomplete snapshot", cost));
            Log.info("  S260 BUDGET whole-player snapshot ms=" + ms + " objects=" + snap.objects + " truncated=" + snap.truncated);
        } finally {
            if (wi && w != null) try { w.uninstall(); } catch (Throwable ignored) {}
        }
    }
}
