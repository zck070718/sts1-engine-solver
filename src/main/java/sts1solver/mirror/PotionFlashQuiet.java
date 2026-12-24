package sts1solver.mirror;

import com.evacipated.cardcrawl.modthespire.lib.SpireInstrumentPatch;
import com.evacipated.cardcrawl.modthespire.lib.SpirePatch;
import com.megacrit.cardcrawl.characters.AbstractPlayer;
import com.megacrit.cardcrawl.potions.AbstractPotion;
import javassist.CannotCompileException;
import javassist.expr.ExprEditor;
import javassist.expr.MethodCall;

/**
 * A sandboxed potion that overflows the live belt must not play the live red-flash feedback.
 *
 * <p>{@code AbstractPlayer.obtainPotion(AbstractPotion)} calls
 * {@code AbstractDungeon.topPanel.flashRed()} when all potion slots are full.  The top panel is
 * not in the sampled live roots and {@code flashRedTimer} is not restored, so a simulated
 * {@code Venomology}/{@code Alchemize} could start the live one-second red overlay after the
 * search returned.  The timer is advanced only by the live {@code TopPanel.update}; the sandbox
 * pump never runs that update, so its value stayed at 1.0f until the next rendered frame.
 *
 * <p>Only this one feedback call is gated; the potion overflow and its return value are unchanged.
 * This follows {@link PresentationQuiet}: the method remains untouched, so the live game still
 * flashes, and only a call made while a sandbox world is installed skips the presentation call.
 */
public final class PotionFlashQuiet {

    /** Call sites of flashRed() in AbstractPlayer.obtainPotion(AbstractPotion). */
    public static final int EXPECTED_SITES = 1;

    /** Same cross-copy counter bridge as PresentationQuiet (the patch class may be a second copy). */
    private static final String SITES_PROPERTY = "sts1solver.potionFlashQuiet.patchedSites";
    private static int patchedSites;

    private PotionFlashQuiet() {
    }

    public static boolean quiet() {
        return World.anyInstalled();
    }

    public static int patchedSites() {
        int local = patchedSites;
        if (local > 0) {
            return local;
        }
        try {
            String value = System.getProperty(SITES_PROPERTY);
            return value == null ? 0 : Integer.parseInt(value.trim());
        } catch (Throwable t) {
            return 0;
        }
    }

    /** {@code AbstractPlayer.obtainPotion(AbstractPotion)} */
    @SpirePatch(clz = AbstractPlayer.class, method = "obtainPotion",
            paramtypez = { AbstractPotion.class })
    public static final class Site01 {
        @SpireInstrumentPatch
        public static ExprEditor instrument() {
            return new ExprEditor() {
                @Override
                public void edit(MethodCall call) throws CannotCompileException {
                    if (!"flashRed".equals(call.getMethodName())) {
                        return;
                    }
                    // $0 is the TopPanel receiver; the call is void.
                    call.replace("{ if (!sts1solver.mirror.PotionFlashQuiet.quiet())"
                            + " { $0.flashRed(); } }");
                    ++patchedSites;
                    try {
                        System.setProperty(SITES_PROPERTY, String.valueOf(patchedSites));
                    } catch (Throwable ignored) {
                        // a SecurityManager would be the only way this fails
                    }
                }
            };
        }
    }
}
