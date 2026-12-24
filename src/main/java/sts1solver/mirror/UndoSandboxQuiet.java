package sts1solver.mirror;

import com.evacipated.cardcrawl.modthespire.lib.SpirePatch;
import com.evacipated.cardcrawl.modthespire.lib.SpirePrefixPatch;
import com.evacipated.cardcrawl.modthespire.lib.SpireReturn;

/**
 * Undo the Spire snapshots the whole fight in {@code UndoButtonController.addState}.
 *
 * <p>The sandbox calls the same mod hooks as the live game.  While a World is installed they
 * therefore reached the mod's live controller: every simulated potion/card/turn appended a
 * full {@code GameState} save snapshot and cut the live undo history at 50 states.  The field
 * was reported by StaticWatch, but the controller object's identity never changed and its
 * private final deque fields were not restored (StaticWatch skips final fields), so the cost
 * and the mutation both leaked into the real game.
 *
 * <p>The controller's own entry point is gated instead of any one caller, which covers potion
 * use, card use, end turn and selection-screen snapshots together.  Outside an installed
 * window the prefix returns Continue, so real undo history still works normally.  This is an
 * optional patch: the class is looked up by name and is absent when the mod is not installed.
 */
public final class UndoSandboxQuiet {

    private UndoSandboxQuiet() {
    }

    /** {@code undobutton.UndoButtonController.addState(undobutton.GameState$Action)} */
    @SpirePatch(cls = "undobutton.UndoButtonController", method = "addState",
            paramtypes = { "undobutton.GameState$Action" },
            requiredModId = "undothespire", optional = true)
    public static final class Gate {
        @SpirePrefixPatch
        public static SpireReturn<Void> before() {
            return World.anyInstalled() ? SpireReturn.Return(null) : SpireReturn.Continue();
        }
    }
}
