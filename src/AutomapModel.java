import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.function.Function;
import java.util.zip.GZIPInputStream;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;

/**
 * One Bitwig build's structure for the map generator (a port of fatyzzz-tools automap's classfile.py and model.py).
 * Per class: its parents (superclass and interfaces as one set) and its root members, the declared members that no
 * Bitwig ancestor also declares. Classes are read in memory only: obfuscated names like aB and Ab collide on
 * case-insensitive disks.
 */
final class AutomapModel {
    /** kind is 'F' or 'M'. */
    record Key(char kind, String name, String desc) implements Comparable<Key> {
        public int compareTo(Key o) {
            int c = Character.compare(kind, o.kind);
            if (c == 0) c = name.compareTo(o.name);
            return c != 0 ? c : desc.compareTo(o.desc);
        }
    }
    /** A member as it lands: its root owner and key. */
    record Ref(String owner, Key key) { }
    /** A call or field reference in code: owner, name, descriptor (op is the opcode for fields, 0 for calls). */
    record Site(int op, String owner, String name, String desc) { }

    static final class Method {
        final String name, desc; final int access;
        List<String> strings = new ArrayList<>(), types = new ArrayList<>();
        List<Site> calls = new ArrayList<>(), fields = new ArrayList<>();
        int ninsn; int ops;
        Method(String name, String desc, int access) { this.name = name; this.desc = desc; this.access = access; }
    }

    static final class ClassInfo {
        String name, superName; int access;
        List<String> interfaces = new ArrayList<>();
        List<Object[]> fields = new ArrayList<>(); // {name, desc, access}
        List<Method> methods = new ArrayList<>();
    }

    static final class Member {
        final char kind; final String name, desc; final Integer access;
        boolean hasCode;
        List<String> strings = List.of(), types = List.of();
        List<Site> calls = List.of(), fields = List.of();
        int ninsn, ops;
        Member(char kind, String name, String desc, Integer access) { this.kind = kind; this.name = name; this.desc = desc; this.access = access; }
        Key key() { return new Key(kind, name, desc); }
    }

    static final class Cls {
        final String name;
        final Set<String> parents = new LinkedHashSet<>();
        final Map<Key, Member> members = new LinkedHashMap<>();
        final Set<String> strings = new LinkedHashSet<>();
        Cls(String name) { this.name = name; }
    }

    final String label;
    final Map<String, Cls> classes = new LinkedHashMap<>();
    boolean hasCode;
    /** root member -> classes other than the root that name it (overrides, calls through a subclass). */
    final Map<Ref, Set<String>> mentions = new LinkedHashMap<>();
    /** root member -> declared overrides with their code. */
    final Map<Ref, List<Map.Entry<String, Member>>> overrides = new LinkedHashMap<>();
    private final Map<String, List<String>> anc = new HashMap<>();

    AutomapModel(String label) { this.label = label; }

    // ---- names ----------------------------------------------------------------------------------------------------
    static String simple(String n) { int i = n.lastIndexOf('/'); return i < 0 ? n : n.substring(i + 1); }
    static String pkg(String n) { int i = n.lastIndexOf('/'); return i < 0 ? "" : n.substring(0, i); }

    /** Not obfuscated: outer simple name longer than 3. Escaped Windows device names (auXX, cOnn) are obfuscated. */
    static boolean realClassName(String name) {
        String s = simple(name);
        int d = s.indexOf('$');
        if (d >= 0) s = s.substring(0, d);
        if (s.codePointCount(0, s.length()) == 4 && Character.isLowerCase(s.charAt(0))) {
            String low = s.substring(0, 3).toLowerCase();
            if (List.of("aux", "con", "nul", "prn").contains(low) && Character.toLowerCase(s.charAt(3)) == Character.toLowerCase(s.charAt(2))) return false;
        }
        return s.codePointCount(0, s.length()) > 3;
    }

    static boolean realMemberName(String name) { return name.codePointCount(0, name.length()) > 3; }

    /** Classes named in a descriptor, in order (the regex L([^;]+); left to right). */
    static List<String> descTypes(String desc) {
        List<String> out = new ArrayList<>();
        int i = 0, n = desc.length();
        while (i < n) {
            if (desc.charAt(i) == 'L') {
                int j = desc.indexOf(';', i + 1);
                if (j < 0) break;
                if (j == i + 1) { i++; continue; }
                out.add(desc.substring(i + 1, j));
                i = j + 1;
            } else i++;
        }
        return out;
    }

    /** Replace each class of a descriptor; f returns null to keep it. */
    static String mapDesc(String desc, Function<String, String> f) {
        StringBuilder b = new StringBuilder(desc.length() + 8);
        int i = 0, n = desc.length();
        while (i < n) {
            char c = desc.charAt(i);
            if (c == 'L') {
                int j = desc.indexOf(';', i + 1);
                if (j < 0) { b.append(desc, i, n); break; }
                if (j == i + 1) { b.append(c); i++; continue; }
                String t = desc.substring(i + 1, j), r = f.apply(t);
                b.append('L').append(r != null ? r : t).append(';');
                i = j + 1;
            } else { b.append(c); i++; }
        }
        return b.toString();
    }

    // ---- class files ----------------------------------------------------------------------------------------------
    private static final int[] LEN = new int[256];
    static {
        int[][] fixed = {{0x10, 1}, {0x11, 2}, {0x12, 1}, {0x13, 2}, {0x14, 2}, {0x15, 1}, {0x16, 1}, {0x17, 1}, {0x18, 1}, {0x19, 1},
            {0x36, 1}, {0x37, 1}, {0x38, 1}, {0x39, 1}, {0x3a, 1}, {0x84, 2}, {0xa9, 1}, {0xb2, 2}, {0xb3, 2}, {0xb4, 2}, {0xb5, 2},
            {0xb6, 2}, {0xb7, 2}, {0xb8, 2}, {0xb9, 4}, {0xba, 4}, {0xbb, 2}, {0xbc, 1}, {0xbd, 2}, {0xc0, 2}, {0xc1, 2}, {0xc5, 3},
            {0xc6, 2}, {0xc7, 2}, {0xc8, 4}, {0xc9, 4}};
        for (int[] f : fixed) LEN[f[0]] = f[1];
        for (int op = 0x99; op < 0xa9; op++) LEN[op] = 2;
        LEN[0xaa] = LEN[0xab] = LEN[0xc4] = -1;
    }

    static String in(String s) { return s == null ? null : s.intern(); }

    static ClassInfo parseClass(byte[] data, boolean withCode) {
        ByteBuffer bb = ByteBuffer.wrap(data);
        int pos = 8;
        int n = bb.getShort(pos) & 0xffff; pos += 2;
        int[] tag = new int[n], a = new int[n], b = new int[n];
        String[] utf = new String[n];
        for (int i = 1; i < n; i++) {
            int t = data[pos] & 0xff;
            tag[i] = t;
            switch (t) {
                case 1 -> { int ln = bb.getShort(pos + 1) & 0xffff; utf[i] = modifiedUtf8(data, pos + 3, ln); pos += 3 + ln; }
                case 3, 4 -> pos += 5;
                case 5, 6 -> { pos += 9; i++; }
                case 7, 8, 16, 19, 20 -> { a[i] = bb.getShort(pos + 1) & 0xffff; pos += 3; }
                case 9, 10, 11, 12, 17, 18 -> { a[i] = bb.getShort(pos + 1) & 0xffff; b[i] = bb.getShort(pos + 3) & 0xffff; pos += 5; }
                case 15 -> { a[i] = data[pos + 1] & 0xff; b[i] = bb.getShort(pos + 2) & 0xffff; pos += 4; }
                default -> throw new IllegalArgumentException("bad cp tag " + t);
            }
        }
        Pool cp = new Pool(tag, a, b, utf);
        ClassInfo c = new ClassInfo();
        c.access = bb.getShort(pos) & 0xffff;
        c.name = cp.cls(bb.getShort(pos + 2) & 0xffff);
        c.superName = cp.cls(bb.getShort(pos + 4) & 0xffff);
        pos += 6;
        int ni = bb.getShort(pos) & 0xffff; pos += 2;
        for (int j = 0; j < ni; j++) c.interfaces.add(cp.cls(bb.getShort(pos + 2 * j) & 0xffff));
        pos += 2 * ni;
        int nf = bb.getShort(pos) & 0xffff; pos += 2;
        for (int j = 0; j < nf; j++) {
            int acc = bb.getShort(pos) & 0xffff, nm = bb.getShort(pos + 2) & 0xffff, ds = bb.getShort(pos + 4) & 0xffff;
            c.fields.add(new Object[] {in(cp.utf[nm]), in(cp.utf[ds]), acc});
            pos = skipAttrs(bb, pos + 6);
        }
        int nm = bb.getShort(pos) & 0xffff; pos += 2;
        for (int j = 0; j < nm; j++) {
            int acc = bb.getShort(pos) & 0xffff, mn = bb.getShort(pos + 2) & 0xffff, ds = bb.getShort(pos + 4) & 0xffff;
            Method m = new Method(in(cp.utf[mn]), in(cp.utf[ds]), acc);
            pos += 6;
            int na = bb.getShort(pos) & 0xffff; pos += 2;
            for (int k = 0; k < na; k++) {
                int an = bb.getShort(pos) & 0xffff, alen = bb.getInt(pos + 2);
                if (withCode && "Code".equals(cp.utf[an])) walk(data, bb, pos + 14, bb.getInt(pos + 10), cp, m);
                pos += 6 + alen;
            }
            c.methods.add(m);
        }
        if (withCode) linkIndy(bb, pos, c, cp);
        return c;
    }

    private static String modifiedUtf8(byte[] d, int off, int len) {
        // ASCII fast path; else Java's modified UTF-8 (what class files use), read as plain UTF-8 like the Python tool
        for (int i = 0; i < len; i++) if (d[off + i] < 0 || d[off + i] == 0) return new String(d, off, len, StandardCharsets.UTF_8);
        return new String(d, off, len, StandardCharsets.ISO_8859_1);
    }

    private static int skipAttrs(ByteBuffer bb, int p) {
        int na = bb.getShort(p) & 0xffff; p += 2;
        for (int i = 0; i < na; i++) p += 6 + bb.getInt(p + 2);
        return p;
    }

    private record Pool(int[] tag, int[] a, int[] b, String[] utf) {
        String cls(int k) { return k == 0 ? null : in(utf[a[k]]); }
        Site ref(int op, int k) { int nt = b[k]; return new Site(op, cls(a[k]), in(utf[a[nt]]), in(utf[b[nt]])); }
    }

    /** Each invokedynamic placeholder becomes the methods its bootstrap arguments point at (lambda body, method ref). */
    private static void linkIndy(ByteBuffer bb, int pos, ClassInfo c, Pool cp) {
        List<List<Site>> bsm = new ArrayList<>();
        int na = bb.getShort(pos) & 0xffff; pos += 2;
        for (int i = 0; i < na; i++) {
            int an = bb.getShort(pos) & 0xffff, alen = bb.getInt(pos + 2);
            if ("BootstrapMethods".equals(cp.utf[an])) {
                int q = pos + 8, count = bb.getShort(pos + 6) & 0xffff;
                for (int j = 0; j < count; j++) {
                    int nargs = bb.getShort(q + 2) & 0xffff;
                    List<Site> l = new ArrayList<>();
                    for (int k = 0; k < nargs; k++) {
                        int arg = bb.getShort(q + 4 + 2 * k) & 0xffff;
                        if (cp.tag[arg] == 15 && (cp.tag[cp.b[arg]] == 10 || cp.tag[cp.b[arg]] == 11)) l.add(cp.ref(0, cp.b[arg]));
                    }
                    bsm.add(l);
                    q += 4 + 2 * nargs;
                }
            }
            pos += 6 + alen;
        }
        for (Method m : c.methods) {
            if (m.calls.stream().noneMatch(s -> s.op() == -1)) continue;
            List<Site> out = new ArrayList<>();
            for (Site s : m.calls) {
                if (s.op() == -1) {
                    int boot = cp.a[Integer.parseInt(s.name())];
                    if (boot < bsm.size()) out.addAll(bsm.get(boot));
                } else out.add(s);
            }
            m.calls = out;
        }
    }

    private static void walk(byte[] data, ByteBuffer bb, int start, int length, Pool cp, Method m) {
        int end = start + length, p = start, h = 0, n = 0;
        while (p < end) {
            int op = data[p] & 0xff;
            n++;
            h = h * 31 + op;
            if (op == 0x12 || op == 0x13) {
                int k = op == 0x12 ? data[p + 1] & 0xff : bb.getShort(p + 1) & 0xffff;
                if (cp.tag[k] == 8) m.strings.add(in(cp.utf[cp.a[k]]));
                else if (cp.tag[k] == 7) m.types.add(cp.cls(k));
            } else if (op >= 0xb2 && op <= 0xb5) m.fields.add(cp.ref(op, bb.getShort(p + 1) & 0xffff));
            else if (op >= 0xb6 && op <= 0xb9) m.calls.add(cp.ref(0, bb.getShort(p + 1) & 0xffff));
            else if (op == 0xba) m.calls.add(new Site(-1, null, Integer.toString(bb.getShort(p + 1) & 0xffff), null));
            else if (op == 0xbb || op == 0xbd || op == 0xc0 || op == 0xc1 || op == 0xc5) m.types.add(cp.cls(bb.getShort(p + 1) & 0xffff));
            int ln = LEN[op];
            if (ln >= 0) p += 1 + ln;
            else if (op == 0xc4) p += (data[p + 1] & 0xff) == 0x84 ? 6 : 4;
            else {
                int q = p + 1;
                q += Math.floorMod(-(q - start), 4);
                if (op == 0xaa) { int lo = bb.getInt(q + 4), hi = bb.getInt(q + 8); p = q + 12 + 4 * (hi - lo + 1); }
                else p = q + 8 + 8 * bb.getInt(q + 4);
            }
        }
        m.ninsn = n;
        m.ops = h;
    }

    /** Every class of a jar, read in memory, in the jar's order. */
    static Map<String, ClassInfo> readJar(Path jar, boolean withCode) throws IOException {
        Map<String, ClassInfo> out = new LinkedHashMap<>();
        try (ZipFile z = new ZipFile(jar.toFile())) {
            for (ZipEntry e : Collections.list(z.entries())) {
                String n = e.getName();
                if (!n.endsWith(".class") || n.startsWith("META-INF/")) continue;
                try (InputStream s = z.getInputStream(e)) {
                    ClassInfo c = parseClass(s.readAllBytes(), withCode);
                    out.put(c.name, c);
                }
            }
        }
        return out;
    }

    // ---- index: the parsed classes of a jar, so a build can be matched without its jar -----------------------------
    static final int INDEX_MAGIC = 0x464d4931; // "FMI1"

    /** Writes classes as a string table plus records; header holds free text fields (key, sha256, revision). */
    static void writeIndex(Map<String, ClassInfo> raw, Map<String, String> header, OutputStream os) throws IOException {
        Map<String, Integer> ids = new LinkedHashMap<>();
        Function<String, Integer> id = s -> s == null ? 0 : ids.computeIfAbsent(s, k -> ids.size() + 1);
        java.io.ByteArrayOutputStream body = new java.io.ByteArrayOutputStream(1 << 24);
        DataOutputStream d = new DataOutputStream(body);
        d.writeInt(raw.size());
        for (ClassInfo c : raw.values()) {
            d.writeInt(id.apply(c.name)); d.writeInt(id.apply(c.superName)); d.writeShort(c.access);
            d.writeShort(c.interfaces.size());
            for (String i : c.interfaces) d.writeInt(id.apply(i));
            d.writeShort(c.fields.size());
            for (Object[] f : c.fields) { d.writeInt(id.apply((String) f[0])); d.writeInt(id.apply((String) f[1])); d.writeShort((Integer) f[2]); }
            d.writeShort(c.methods.size());
            for (Method m : c.methods) {
                d.writeInt(id.apply(m.name)); d.writeInt(id.apply(m.desc)); d.writeShort(m.access);
                d.writeInt(m.ninsn); d.writeInt(m.ops);
                writeStrings(d, m.strings, id); writeStrings(d, m.types, id);
                writeSites(d, m.calls, id); writeSites(d, m.fields, id);
            }
        }
        d.flush();
        DataOutputStream o = new DataOutputStream(os);
        o.writeInt(INDEX_MAGIC);
        o.writeShort(header.size());
        for (Map.Entry<String, String> e : header.entrySet()) { o.writeUTF(e.getKey()); o.writeUTF(e.getValue()); }
        o.writeInt(ids.size());
        for (String s : ids.keySet()) { byte[] u = s.getBytes(StandardCharsets.UTF_8); o.writeInt(u.length); o.write(u); }
        body.writeTo(o);
        o.flush();
    }

    private static void writeStrings(DataOutputStream d, List<String> l, Function<String, Integer> id) throws IOException {
        d.writeInt(l.size());
        for (String s : l) d.writeInt(id.apply(s));
    }

    private static void writeSites(DataOutputStream d, List<Site> l, Function<String, Integer> id) throws IOException {
        d.writeInt(l.size());
        for (Site s : l) { d.writeByte(s.op()); d.writeInt(id.apply(s.owner())); d.writeInt(id.apply(s.name())); d.writeInt(id.apply(s.desc())); }
    }

    /** Reads an index (gzip or plain); header entries go into header. */
    /** Reads an index's header (build key, jar SHA-256, revision) into header; returns the stream positioned at its body. */
    static DataInputStream readIndexHeader(InputStream raw, Map<String, String> header) throws IOException {
        java.io.BufferedInputStream bin = new java.io.BufferedInputStream(raw, 1 << 16);
        bin.mark(2);
        boolean gz = bin.read() == 0x1f && bin.read() == 0x8b;
        bin.reset();
        DataInputStream d = new DataInputStream(new java.io.BufferedInputStream(gz ? new GZIPInputStream(bin, 1 << 16) : bin, 1 << 16));
        if (d.readInt() != INDEX_MAGIC) throw new IOException("not a map index");
        int nh = d.readUnsignedShort();
        for (int i = 0; i < nh; i++) header.put(d.readUTF(), d.readUTF());
        return d;
    }

    static Map<String, ClassInfo> readIndex(InputStream raw, Map<String, String> header) throws IOException {
        DataInputStream d = readIndexHeader(raw, header);
        int ns = d.readInt();
        String[] s = new String[ns + 1];
        for (int i = 1; i <= ns; i++) { byte[] u = new byte[d.readInt()]; d.readFully(u); s[i] = new String(u, StandardCharsets.UTF_8).intern(); }
        Map<String, ClassInfo> out = new LinkedHashMap<>();
        int nc = d.readInt();
        for (int i = 0; i < nc; i++) {
            ClassInfo c = new ClassInfo();
            c.name = s[d.readInt()]; c.superName = s[d.readInt()]; c.access = d.readUnsignedShort();
            int ni = d.readUnsignedShort();
            for (int j = 0; j < ni; j++) c.interfaces.add(s[d.readInt()]);
            int nf = d.readUnsignedShort();
            for (int j = 0; j < nf; j++) c.fields.add(new Object[] {s[d.readInt()], s[d.readInt()], d.readUnsignedShort()});
            int nm = d.readUnsignedShort();
            for (int j = 0; j < nm; j++) {
                Method m = new Method(s[d.readInt()], s[d.readInt()], d.readUnsignedShort());
                m.ninsn = d.readInt(); m.ops = d.readInt();
                m.strings = readStrings(d, s); m.types = readStrings(d, s);
                m.calls = readSites(d, s); m.fields = readSites(d, s);
                c.methods.add(m);
            }
            out.put(c.name, c);
        }
        return out;
    }

    private static List<String> readStrings(DataInputStream d, String[] s) throws IOException {
        int n = d.readInt();
        List<String> l = new ArrayList<>(n);
        for (int i = 0; i < n; i++) l.add(s[d.readInt()]);
        return l;
    }

    private static List<Site> readSites(DataInputStream d, String[] s) throws IOException {
        int n = d.readInt();
        List<Site> l = new ArrayList<>(n);
        for (int i = 0; i < n; i++) { int op = d.readUnsignedByte(); l.add(new Site(op, s[d.readInt()], s[d.readInt()], s[d.readInt()])); }
        return l;
    }

    // ---- construction ---------------------------------------------------------------------------------------------
    static AutomapModel fromClasses(Map<String, ClassInfo> raw, String label, boolean code) {
        AutomapModel m = new AutomapModel(label);
        m.hasCode = code;
        Map<String, List<Member>> decl = new LinkedHashMap<>();
        for (ClassInfo ci : raw.values()) {
            Cls c = new Cls(ci.name);
            m.classes.put(ci.name, c);
            if (ci.superName != null) c.parents.add(ci.superName);
            c.parents.addAll(ci.interfaces);
            List<Member> ms = new ArrayList<>();
            decl.put(ci.name, ms);
            for (Object[] f : ci.fields) ms.add(new Member('F', (String) f[0], (String) f[1], (Integer) f[2]));
            for (Method mi : ci.methods) {
                Member x = new Member('M', mi.name, mi.desc, mi.access);
                if (code) {
                    x.hasCode = true;
                    x.strings = mi.strings; x.calls = mi.calls; x.fields = mi.fields; x.types = mi.types;
                    x.ninsn = mi.ninsn; x.ops = mi.ops;
                    c.strings.addAll(mi.strings);
                }
                ms.add(x);
            }
        }
        m.setRoots(decl);
        if (code) for (ClassInfo ci : raw.values()) for (Method mi : ci.methods) {
            for (Site s : mi.calls) m.mention(s.owner(), new Key('M', s.name(), s.desc()));
            for (Site s : mi.fields) m.mention(s.owner(), new Key('F', s.name(), s.desc()));
        }
        return m;
    }

    static AutomapModel fromJar(Path jar, String label) throws IOException { return fromClasses(readJar(jar, true), label, true); }

    private Cls cls(String name) { return classes.computeIfAbsent(name, Cls::new); }

    private void mention(String owner, Key key) {
        Cls c = owner == null ? null : classes.get(owner);
        if (c != null && !c.members.containsKey(key)) {
            Ref r = resolve(owner, key);
            if (r != null) mentions.computeIfAbsent(r, k -> new LinkedHashSet<>()).add(owner);
        }
    }

    List<String> ancestors(String name) {
        List<String> got = anc.get(name);
        if (got != null) return got;
        List<String> seen = new ArrayList<>();
        Set<String> s = new java.util.HashSet<>();
        List<String> todo = new ArrayList<>();
        Cls c0 = classes.get(name);
        if (c0 != null) todo.addAll(new TreeSet<>(c0.parents).descendingSet());
        while (!todo.isEmpty()) {
            String p = todo.remove(todo.size() - 1);
            if (s.contains(p) || !classes.containsKey(p)) continue;
            s.add(p);
            seen.add(p);
            todo.addAll(new TreeSet<>(classes.get(p).parents).descendingSet());
        }
        anc.put(name, seen);
        return seen;
    }

    private void setRoots(Map<String, List<Member>> decl) {
        Map<String, Set<Key>> keys = new HashMap<>();
        decl.forEach((o, ms) -> { Set<Key> k = new java.util.HashSet<>(); for (Member x : ms) k.add(x.key()); keys.put(o, k); });
        decl.forEach((o, ms) -> {
            Set<Key> ancKeys = new java.util.HashSet<>();
            for (String a : ancestors(o)) ancKeys.addAll(keys.getOrDefault(a, Set.of()));
            Cls c = classes.get(o);
            for (Member x : ms) { Key k = x.key(); if (!ancKeys.contains(k)) c.members.put(k, x); }
        });
        decl.forEach((o, ms) -> {
            for (Member x : ms) {
                Key k = x.key();
                mention(o, k);
                if (x.hasCode && !classes.get(o).members.containsKey(k)) {
                    Ref r = resolve(o, k);
                    if (r != null) overrides.computeIfAbsent(r, z -> new ArrayList<>()).add(Map.entry(o, x));
                }
            }
        });
    }

    // ---- lookups --------------------------------------------------------------------------------------------------
    /** Root a reference through owner lands on, or null. */
    Ref resolve(String owner, Key k) {
        Cls c = classes.get(owner);
        if (c == null) return null;
        if (c.members.containsKey(k)) return new Ref(owner, k);
        for (String o : ancestors(owner)) if (classes.get(o).members.containsKey(k)) return new Ref(o, k);
        return null;
    }

    Ref resolve(String owner, char kind, String name, String desc) { return resolve(owner, new Key(kind, name, desc)); }

    /** Every root a reference through owner can land on (diamonds: class and interface). */
    List<Ref> resolveAll(String owner, Key k) {
        Cls c = classes.get(owner);
        if (c == null) return List.of();
        List<Ref> out = new ArrayList<>();
        if (c.members.containsKey(k)) out.add(new Ref(owner, k));
        for (String o : ancestors(owner)) if (classes.get(o).members.containsKey(k)) out.add(new Ref(o, k));
        return out;
    }

    Member member(Ref r) { return classes.get(r.owner()).members.get(r.key()); }
}
