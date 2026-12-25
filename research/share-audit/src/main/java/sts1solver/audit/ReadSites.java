package sts1solver.audit;

import com.megacrit.cardcrawl.dungeons.AbstractDungeon;
import javassist.ClassPool;
import javassist.CtClass;
import javassist.LoaderClassPath;
import javassist.bytecode.ClassFile;
import javassist.bytecode.CodeAttribute;
import javassist.bytecode.CodeIterator;
import javassist.bytecode.ConstPool;
import javassist.bytecode.MethodInfo;
import javassist.bytecode.Opcode;

import java.io.ByteArrayInputStream;
import java.io.DataInputStream;
import java.io.File;
import java.io.InputStream;
import java.lang.reflect.Field;
import java.lang.reflect.Modifier;
import java.net.URI;
import java.net.URL;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.Enumeration;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;

/** Layer 3: which bytecode instructions read a candidate field. Heuristic method labels, not proof. */
public final class ReadSites {
    public static final class Hit {
        public final String className, method, descriptor;
        public final boolean write;
        Hit(String className, String method, String descriptor, boolean write) {
            this.className = className; this.method = method; this.descriptor = descriptor; this.write = write;
        }
        public String toString() { return className + "." + method + descriptor + (write ? " [write]" : " [read]"); }
        public boolean presentation() {
            String m = method.toLowerCase(Locale.ROOT);
            return m.contains("render") || m.contains("draw") || m.contains("glow") || m.contains("pulse")
                    || m.contains("animate") || m.contains("tooltip") || m.contains("hover")
                    || m.contains("flash") || m.contains("update");
        }
    }

    public static final class Result {
        public String field;
        public final List<Hit> reads = new ArrayList<Hit>();
        public final List<Hit> writes = new ArrayList<Hit>();
        public final List<String> sources = new ArrayList<String>();
        public int classesScanned, jarClassesSkipped;
        public long nanos;
        public String error;
        public boolean complete() { return error == null && jarClassesSkipped == 0; }
        public boolean allReadsPresentation() {
            if (reads.isEmpty()) return false;
            for (int i = 0; i < reads.size(); i++) if (!reads.get(i).presentation()) return false;
            return true;
        }
        public String summary(int limit) {
            StringBuilder sb = new StringBuilder();
            sb.append(field).append(" reads=").append(reads.size()).append(" writes=").append(writes.size());
            sb.append(" classesScanned=").append(classesScanned).append(" skipped=").append(jarClassesSkipped);
            sb.append(" methodNames=");
            Set<String> names = new LinkedHashSet<String>();
            for (Hit h : reads) names.add(h.className + "." + h.method);
            int n = 0;
            for (String s : names) { if (n >= limit) break; if (n > 0) sb.append(","); sb.append(s); n++; }
            if (names.size() > limit) sb.append(",...").append(names.size() - limit).append(" more");
            return sb.toString();
        }
    }

    private static final Map<String, Result> CACHE = new HashMap<String, Result>();

    public static Result scan(Class<?> type, String fieldName) {
        Field f = findField(type, fieldName);
        if (f == null) throw new IllegalArgumentException("no field " + type.getName() + "." + fieldName);
        Class<?> decl = f.getDeclaringClass();
        String key = decl.getName() + "#" + fieldName;
        Result cached = CACHE.get(key);
        if (cached != null) return cached;
        long t0 = System.nanoTime();
        Result r = new Result();
        r.field = decl.getName().replace('.', '/') + "." + fieldName + " " + descriptor(f.getType());
        String desc = descriptor(f.getType());
        Set<String> roots = new LinkedHashSet<String>();
        addRoot(roots, sourceOf(AbstractDungeon.class));
        addRoot(roots, sourceOf(decl));
        // ModTheSpire's loader can hide/replace CodeSource. Ask for the actual class resource too.
        addRoot(roots, resourceOf(AbstractDungeon.class));
        addRoot(roots, resourceOf(decl));
        ClassPool pool = new ClassPool(true);
        CtClass declCt;
        try {
            for (String root : roots) pool.insertClassPath(root);
            pool.appendSystemPath();
            try { pool.insertClassPath(new LoaderClassPath(type.getClassLoader())); } catch (Throwable ignored) {}
            declCt = pool.get(decl.getName());
            for (String root : roots) {
                File rf = new File(root);
                if (rf.isDirectory()) {
                    scanDirectory(r, pool, declCt, fieldName, desc, rf, roots);
                } else if (rf.getName().toLowerCase(Locale.ROOT).endsWith(".jar")) {
                    r.sources.add(rf.getAbsolutePath());
                    scanJar(r, pool, declCt, fieldName, desc, rf, roots);
                }
            }
        } catch (Throwable t) {
            r.error = String.valueOf(t) + " roots=" + roots;
        }
        r.nanos = System.nanoTime() - t0;
        CACHE.put(key, r);
        return r;
    }

    private static void addRoot(Set<String> roots, String p) { if (p != null && new File(p).exists()) roots.add(p); }

    private static String sourceOf(Class<?> c) {
        try {
            java.security.CodeSource cs = c.getProtectionDomain().getCodeSource();
            if (cs == null) return null;
            URI u = cs.getLocation().toURI();
            return new File(u).getAbsolutePath();
        } catch (Throwable t) { return null; }
    }

    /** The location of the class file actually visible to the mod class loader (jar or directory). */
    private static String resourceOf(Class<?> c) {
        try {
            String name = c.getName().replace('.', '/') + ".class";
            ClassLoader cl = c.getClassLoader();
            URL u = cl == null ? ClassLoader.getSystemResource(name) : cl.getResource(name);
            if (u == null) return null;
            String s = u.toString();
            if (s.startsWith("jar:")) s = s.substring(4);
            int bang = s.indexOf("!/");
            if (bang > 0) s = s.substring(0, bang);
            if (!s.startsWith("file:")) return null;
            return new File(new URI(s)).getAbsolutePath();
        } catch (Throwable t) { return null; }
    }

    private static Field findField(Class<?> k, String name) {
        for (; k != null && k != Object.class; k = k.getSuperclass()) {
            try {
                Field f = k.getDeclaredField(name);
                if (!Modifier.isStatic(f.getModifiers())) return f;
            } catch (NoSuchFieldException ignored) {}
        }
        return null;
    }

    private static String descriptor(Class<?> t) {
        if (t == int.class) return "I"; if (t == float.class) return "F"; if (t == long.class) return "J";
        if (t == double.class) return "D"; if (t == boolean.class) return "Z"; if (t == byte.class) return "B";
        if (t == char.class) return "C"; if (t == short.class) return "S"; if (t.isArray()) return t.getName().replace('.', '/');
        return "L" + t.getName().replace('.', '/') + ";";
    }

    private static void scanJar(Result r, ClassPool pool, CtClass decl, String field, String desc, File jar, Set<String> roots) throws Exception {
        ZipFile z = new ZipFile(jar);
        try {
            Enumeration<? extends ZipEntry> en = z.entries();
            while (en.hasMoreElements()) {
                ZipEntry e = en.nextElement();
                if (!e.getName().endsWith(".class") || e.getName().endsWith("module-info.class")) continue;
                byte[] bytes;
                InputStream in = z.getInputStream(e);
                try {
                    java.io.ByteArrayOutputStream bo = new java.io.ByteArrayOutputStream();
                    byte[] buf = new byte[16384]; int n;
                    while ((n = in.read(buf)) > 0) bo.write(buf, 0, n);
                    bytes = bo.toByteArray();
                } finally { in.close(); }
                String n = e.getName().substring(0, e.getName().length() - 6).replace('/', '.');
                try {
                    ClassFile cf = new ClassFile(new DataInputStream(new ByteArrayInputStream(bytes)));
                    r.classesScanned++;
                    scanClassFile(r, cf, pool, decl, field, desc, n);
                } catch (Throwable t) {
                    r.jarClassesSkipped++;
                }
            }
        } finally { z.close(); }
    }

    private static void scanDirectory(Result r, ClassPool pool, CtClass decl, String field, String desc, File dir, Set<String> roots) {
        List<File> fs = new ArrayList<File>();
        collect(dir, fs);
        for (File f : fs) {
            if (!f.getName().endsWith(".class")) continue;
            try {
                java.io.FileInputStream in = new java.io.FileInputStream(f);
                ClassFile cf;
                try { cf = new ClassFile(new DataInputStream(in)); } finally { in.close(); }
                r.classesScanned++;
                scanClassFile(r, cf, pool, decl, field, desc, cf.getName());
            } catch (Throwable t) { r.jarClassesSkipped++; }
        }
    }

    private static void collect(File d, List<File> out) {
        File[] fs = d.listFiles();
        if (fs == null) return;
        for (File f : fs) { if (f.isDirectory()) collect(f, out); else out.add(f); }
    }

    private static void scanClassFile(Result r, ClassFile cf, ClassPool pool, CtClass decl, String field, String desc, String name) {
        ConstPool cp = cf.getConstPool();
        List<MethodInfo> ms = cf.getMethods();
        for (int mi = 0; mi < ms.size(); mi++) {
            MethodInfo m = ms.get(mi);
            CodeAttribute ca = m.getCodeAttribute();
            if (ca == null) continue;
            CodeIterator it = ca.iterator();
            try {
                while (it.hasNext()) {
                    int pos = it.next();
                    int op = it.byteAt(pos);
                    if (!(op == Opcode.GETFIELD || op == Opcode.GETSTATIC || op == Opcode.PUTFIELD || op == Opcode.PUTSTATIC)) continue;
                    int idx = it.u16bitAt(pos + 1);
                    if (cp.getTag(idx) != ConstPool.CONST_Fieldref) continue;
                    if (!field.equals(cp.getFieldrefName(idx))) continue;
                    if (!desc.equals(cp.getFieldrefType(idx))) continue;
                    String owner = cp.getFieldrefClassName(idx).replace('/', '.');
                    if (!isSameOrSubtype(owner, decl, pool)) continue;
                    Hit h = new Hit(name, m.getName(), m.getDescriptor(), op == Opcode.PUTFIELD || op == Opcode.PUTSTATIC);
                    if (h.write) r.writes.add(h); else r.reads.add(h);
                }
            } catch (Throwable ignored) { r.jarClassesSkipped++; }
        }
    }

    private static boolean isSameOrSubtype(String owner, CtClass decl, ClassPool pool) {
        try {
            if (owner.equals(decl.getName())) return true;
            CtClass c = pool.get(owner);
            return c.subclassOf(decl);
        } catch (Throwable t) { return false; }
    }

    public static String describe(Result r) { return r.summary(14); }
}
