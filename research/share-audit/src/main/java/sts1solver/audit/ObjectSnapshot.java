package sts1solver.audit;

import java.lang.reflect.Array;
import java.lang.reflect.Field;
import java.lang.reflect.Modifier;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.IdentityHashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** A bounded, read-only snapshot of one candidate object graph, used as write evidence. */
public final class ObjectSnapshot {
    public final Map<String, String> leaves;
    public final boolean truncated;
    public final int objects;

    private ObjectSnapshot(Map<String, String> leaves, boolean truncated, int objects) {
        this.leaves = leaves;
        this.truncated = truncated;
        this.objects = objects;
    }

    public static ObjectSnapshot capture(Object root, int maxDepth, int maxObjects) {
        Map<String, String> out = new LinkedHashMap<String, String>();
        IdentityHashMap<Object, Boolean> seen = new IdentityHashMap<Object, Boolean>();
        int[] count = new int[]{0};
        boolean[] cut = new boolean[]{false};
        walk(root, "$", 0, maxDepth, maxObjects, seen, out, count, cut);
        return new ObjectSnapshot(out, cut[0], count[0]);
    }

    private static void put(Map<String, String> out, String path, String value) {
        out.put(path, value);
    }

    private static void walk(Object v, String path, int depth, int maxDepth, int maxObjects,
                             IdentityHashMap<Object, Boolean> seen, Map<String, String> out,
                             int[] count, boolean[] cut) {
        if (v == null) { put(out, path, "null"); return; }
        Class<?> c = v.getClass();
        if (c == String.class || c == Boolean.class || c == Character.class || c == Byte.class
                || c == Short.class || c == Integer.class || c == Long.class || c == Float.class
                || c == Double.class || c.isEnum()) {
            put(out, path, show(v));
            return;
        }
        if (seen.containsKey(v)) { put(out, path, "<cycle " + c.getName() + ">"); return; }
        if (count[0]++ >= maxObjects) { cut[0] = true; return; }
        seen.put(v, Boolean.TRUE);
        if (c.isArray()) {
            int n = Array.getLength(v);
            put(out, path + ".length", Integer.toString(n));
            for (int i = 0; i < n && i < 128; i++) {
                walk(Array.get(v, i), path + "[" + i + "]", depth + 1, maxDepth, maxObjects,
                        seen, out, count, cut);
            }
            if (n > 128) cut[0] = true;
            return;
        }
        if (v instanceof Map) {
            Map<?, ?> m = (Map<?, ?>) v;
            put(out, path + ".size", Integer.toString(m.size()));
            List<String> keys = new ArrayList<String>();
            for (Object k : m.keySet()) keys.add(String.valueOf(k));
            Collections.sort(keys);
            for (String k : keys) {
                walk(m.get(k), path + "[" + k + "]", depth + 1, maxDepth, maxObjects,
                        seen, out, count, cut);
            }
            return;
        }
        if (v instanceof Iterable) {
            int i = 0, n = 0;
            for (Object e : (Iterable<?>) v) n++;
            put(out, path + ".size", Integer.toString(n));
            for (Object e : (Iterable<?>) v) {
                if (i >= 128) { cut[0] = true; break; }
                walk(e, path + "[" + i++ + "]", depth + 1, maxDepth, maxObjects, seen, out, count, cut);
            }
            return;
        }
        // Arrays/collections are always expanded; ordinary referenced objects only up to maxDepth.
        if (depth >= maxDepth) { put(out, path, "<ref " + c.getName() + ">"); return; }
        put(out, path + ".@class", c.getName());
        for (Class<?> k = c; k != null && k != Object.class; k = k.getSuperclass()) {
            Field[] fs = k.getDeclaredFields();
            for (int i = 0; i < fs.length; i++) {
                Field f = fs[i];
                int mod = f.getModifiers();
                if (Modifier.isStatic(mod) || f.isSynthetic()) continue;
                try {
                    f.setAccessible(true);
                    walk(f.get(v), path + "." + k.getSimpleName() + "." + f.getName(), depth + 1,
                            maxDepth, maxObjects, seen, out, count, cut);
                } catch (Throwable t) {
                    put(out, path + "." + k.getSimpleName() + "." + f.getName(), "<unreadable " + t.getClass().getSimpleName() + ">");
                }
            }
        }
    }

    private static String show(Object v) {
        if (v instanceof Float) return Float.toString((Float) v);
        if (v instanceof Double) return Double.toString((Double) v);
        return String.valueOf(v);
    }

    /** Changed leaf paths, sorted; empty means no observed write in the represented graph. */
    public List<String> changed(ObjectSnapshot after) {
        List<String> keys = new ArrayList<String>();
        keys.addAll(leaves.keySet());
        keys.addAll(after.leaves.keySet());
        Collections.sort(keys);
        List<String> diff = new ArrayList<String>();
        String last = null;
        for (String k : keys) {
            if (k.equals(last)) continue;
            last = k;
            String a = leaves.get(k), b = after.leaves.get(k);
            if (a == null ? b != null : !a.equals(b)) diff.add(k + ": " + a + " -> " + b);
        }
        return diff;
    }
}
