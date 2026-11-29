package sts1solver.search;

import sts1solver.util.Log;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * In-memory plan cache, modelled on the reference solver's {@code SolvedRouteCache}.
 *
 * <p>The reference keys its cache on the FULL state plus everything that can change the answer: the
 * game and mod versions, the seed, act, floor, <b>ascension</b>, encounter, modifiers, and its whole
 * policy object (theft policy, beam portfolio switches, ...). The point is that "the same position
 * under the same settings" must produce the same plan, so it can be answered instantly the second
 * time -- pressing F8 twice, replanning after a no-op drift, or reopening the same fight.
 *
 * <p>Ours is deliberately simpler but keeps the same guarantees: the key is the live combat digest
 * (which already covers hand/draw/discard/exhaust, HP/block/energy, powers, relics, monsters and
 * turn/phase) plus ascension, the escape policy, and the content certification. A state that differs
 * in any of those gets a different key and is searched for real.
 */
public final class PlanCache {

    private static final int MAX_ENTRIES = 64;

    private static final class Entry {
        final Solver.Result result;
        final long createdAt;

        Entry(Solver.Result result) {
            this.result = result;
            this.createdAt = System.currentTimeMillis();
        }
    }

    /** Insertion-ordered LRU (oldest first). */
    private static final LinkedHashMap<String, Entry> CACHE =
            new LinkedHashMap<String, Entry>(16, 0.75f, false);

    private static int hits;
    private static int misses;

    private PlanCache() {
    }

    /**
     * Key for "this exact position under these exact settings".
     *
     * @param stateDigest live combat digest
     * @param ascension   ascension level (A0 vs A20 are different games)
     * @param policy      escape policy label
     * @param content     content certification line (vanilla vs mod/trusted)
     */
    public static String key(String stateDigest, int ascension, String policy, String content) {
        // B167 (user m18895): the digest carries the action manager's mid-flight fields (ph=/q=/use=/
        // end=), which are not part of the position -- the same board reloaded one frame later
        // differs only there. Keying on the raw digest made the reload a miss and searched the whole
        // plan again. Key on the stable projection instead (Digest.stable is idempotent).
        String stable = stateDigest == null ? "" : sts1solver.mirror.Digest.stable(stateDigest);
        return "s1|" + stable + "|a" + ascension + "|" + policy + "|" + content;
    }

    public static synchronized Solver.Result get(String key) {
        Entry e = CACHE.get(key);
        if (e == null || e.result == null || e.result.plan.isEmpty()) {
            misses++;
            return null;
        }
        hits++;
        Log.info("plan cache: hit (" + key.hashCode() + ") entries=" + CACHE.size()
                + " hits=" + hits + " misses=" + misses);
        return e.result;
    }

    /** B223: the entry for a key without counting a hit/miss (used to inspect an already-shown answer). */
    public static synchronized Solver.Result peek(String key) {
        Entry e = key == null ? null : CACHE.get(key);
        return e == null || e.result == null || e.result.plan.isEmpty() ? null : e.result;
    }

    /** B223: drop one entry (a snapshot answer that was already shown once is consumed). */
    public static synchronized boolean remove(String key) {
        return key != null && CACHE.remove(key) != null;
    }

    public static synchronized void put(String key, Solver.Result result) {
        if (result == null || result.plan.isEmpty()) {
            return;
        }
        CACHE.put(key, new Entry(result));
        while (CACHE.size() > MAX_ENTRIES) {
            String oldest = CACHE.keySet().iterator().next();
            CACHE.remove(oldest);
        }
    }

    /**
     * m00448 (user m00796): drop every entry that belongs to a DIFFERENT position.
     *
     * <p>The cache is already bounded (64 FIFO), so this is not about unbounded growth; it is about
     * not keeping answers for boards that are gone. Once the position changed, an old plan can never
     * be asked for again -- except after a save-scum or an undo, and both restore the SAME digest,
     * which is exactly what this method keeps (user m00796: "sl 不算").
     *
     * @return how many entries were dropped
     */
    public static synchronized int retain(String stateDigest) {
        String stable = stateDigest == null ? "" : sts1solver.mirror.Digest.stable(stateDigest);
        String marker = "|" + stable + "|";
        int dropped = 0;
        java.util.Iterator<String> it = CACHE.keySet().iterator();
        while (it.hasNext()) {
            String k = it.next();
            if (!k.contains(marker)) {
                it.remove();
                ++dropped;
            }
        }
        if (dropped > 0) {
            Log.info("plan cache (m00448): dropped " + dropped
                    + " entries of other positions, kept=" + CACHE.size());
        }
        return dropped;
    }

    public static synchronized void clear() {
        CACHE.clear();
    }

    public static synchronized int size() {
        return CACHE.size();
    }

    public static synchronized int hits() {
        return hits;
    }

    public static synchronized int misses() {
        return misses;
    }

    public static synchronized void resetStats() {
        hits = 0;
        misses = 0;
    }
}
