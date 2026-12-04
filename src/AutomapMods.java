import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.function.Consumer;
import java.util.stream.Stream;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;

/**
 * The Bitwig names installed mods use, and the verifying resolver that accepts one counterpart per name or leaves the
 * name out with a reason (a port of automap's mods.py, modres.py and chain.check_mods). Never a guess: a name that is
 * not clearly the same in the new build gets no row, so Patchbay reports it missing instead of loading a wrong one.
 */
final class AutomapMods {
    /** ("C", class) or (kind, owner, name, desc) in some build's names. */
    record R(String kind, String owner, String name, String desc) implements Comparable<R> {
        static R c(String cls) { return new R("C", cls, null, null); }
        boolean isClass() { return kind.equals("C"); }
        public int compareTo(R o) {
            int c = kind.compareTo(o.kind);
            if (c == 0) c = owner.compareTo(o.owner);
            if (c == 0) c = name == null ? (o.name == null ? 0 : -1) : o.name == null ? 1 : name.compareTo(o.name);
            if (c == 0 && desc != null && o.desc != null) c = desc.compareTo(o.desc);
            return c;
        }
        @Override public String toString() { return isClass() ? "C " + owner : kind + " " + owner + " " + name + " " + desc; }
    }

    record Decision(String status, R pred, double conf, String how, String reason, Double bodySim) {
        static Decision accept(R pred, double conf, String how) { return new Decision("accept", pred, conf, how, "", null); }
        static Decision flag(String reason) { return new Decision("flag", null, 0, "", reason, null); }
        boolean accepted() { return status.equals("accept"); }
    }

    record Mod(String id, Path dir, Map<String, Object> json) { }

    // ---- mods -------------------------------------------------------------------------------------------------------
    static String buildKey(Map<String, Object> ba) {
        return String.valueOf(ba.get("platform")).toLowerCase() + "-" + ba.get("bitwig_version");
    }

    /** Mods in the given folders by ID, sorted; the first folder wins for a duplicate ID. */
    static Map<String, Mod> findMods(List<Path> dirs) throws IOException {
        Map<String, Mod> seen = new TreeMap<>();
        for (Path d : dirs) {
            if (!Files.isDirectory(d)) continue;
            List<Path> jsons = new ArrayList<>();
            try (Stream<Path> s = Files.list(d)) { for (Path p : s.toList()) if (Files.isRegularFile(p.resolve("mod.json"))) jsons.add(p.resolve("mod.json")); }
            jsons.sort(Comparator.comparing(Path::toString));
            for (Path p : jsons) {
                Map<String, Object> mod = Mods.Json.object(Mods.Json.parse(Files.readString(p)));
                Object meta = mod.get("mod");
                String mid = meta instanceof Map<?, ?> m && m.get("id") instanceof String s && !s.isEmpty() ? s : p.getParent().getFileName().toString();
                seen.putIfAbsent(mid, new Mod(mid, p.getParent(), mod));
            }
        }
        return seen;
    }

    @SuppressWarnings("unchecked")
    static Map<String, Object> map(Object o) { return o instanceof Map<?, ?> m ? (Map<String, Object>) m : Map.of(); }
    private static String str(Map<String, Object> m, String k) { return m.get(k) instanceof String s ? s : null; }

    /** Names a mod needs, in its source build's names: mod.json targets, uses.tsv, and its helper.jar's references. */
    static Set<R> modRefs(Mod mod, Set<String> classes) throws IOException {
        Set<R> refs = new LinkedHashSet<>();
        Consumer<String> cls = n -> { if (n != null && classes.contains(n)) refs.add(R.c(n)); };
        class Mem { void add(String kind, String owner, String name, String desc) {
            if (classes.contains(owner)) { refs.add(new R(kind, owner, name, desc)); cls.accept(owner); }
            for (String t : AutomapModel.descTypes(desc)) cls.accept(t);
        } }
        Mem mem = new Mem();
        for (Object o : map(mod.json.get("targets")).values()) {
            Map<String, Object> t = map(o);
            String kind = str(t, "kind");
            if ("class".equals(kind)) cls.accept(str(t, "class") != null ? str(t, "class") : str(t, "owner"));
            else if ("field".equals(kind) || "method".equals(kind)) mem.add(kind.equals("field") ? "F" : "M", str(t, "owner"), str(t, "name"), str(t, "descriptor"));
        }
        Path uses = mod.dir.resolve("uses.tsv");
        if (Files.isRegularFile(uses)) for (String line : Files.readAllLines(uses, StandardCharsets.UTF_8)) {
            String[] r = line.split("\t", -1);
            if (r[0].equals("C") && r.length > 1) cls.accept(r[1]);
            else if ((r[0].equals("F") || r[0].equals("M")) && r.length >= 4) mem.add(r[0], r[1], r[2], r[3]);
        }
        Path helper = mod.dir.resolve("helper.jar");
        if (Files.isRegularFile(helper)) try (ZipFile z = new ZipFile(helper.toFile())) {
            for (ZipEntry e : Collections.list(z.entries())) {
                if (!e.getName().endsWith(".class")) continue;
                AutomapModel.ClassInfo c;
                try (InputStream s = z.getInputStream(e)) { c = AutomapModel.parseClass(s.readAllBytes(), true); }
                cls.accept(c.superName);
                for (String i : c.interfaces) cls.accept(i);
                for (Object[] f : c.fields) for (String t : AutomapModel.descTypes((String) f[1])) cls.accept(t);
                for (AutomapModel.Method m : c.methods) {
                    for (String t : AutomapModel.descTypes(m.desc)) cls.accept(t);
                    for (AutomapModel.Site s : m.calls) mem.add("M", s.owner(), s.name(), s.desc());
                    for (AutomapModel.Site s : m.fields) mem.add("F", s.owner(), s.name(), s.desc());
                    for (String t : m.types) if (t != null) {
                        String u = t.replaceFirst("^\\[+", "");
                        if (u.startsWith("L")) u = u.substring(1);
                        if (u.endsWith(";")) u = u.substring(0, u.length() - 1);
                        cls.accept(u);
                    }
                }
            }
        }
        return refs;
    }

    /** (hooked method, matched call or field) pairs from REPLACE_INVOKE hooks. */
    static List<R[]> modConstraints(Map<String, Object> mod) {
        Map<String, Object> tg = map(mod.get("targets"));
        List<R[]> out = new ArrayList<>();
        Object hooks = mod.get("hooks");
        if (!(hooks instanceof List<?> hl)) return out;
        for (Object ho : hl) {
            Map<String, Object> h = map(ho);
            if (!(h.get("match") instanceof Map<?, ?>)) continue;
            Map<String, Object> mt = map(h.get("match"));
            R outer = targetRef(tg.get(h.get("target")));
            R inner = null;
            if (mt.containsKey("target")) inner = targetRef(tg.get(mt.get("target")));
            else if (mt.containsKey("owner")) {
                String op = mt.get("opcode") instanceof String s ? s : "";
                inner = new R(op.contains("FIELD") || op.startsWith("GET") || op.startsWith("PUT") ? "F" : "M", str(mt, "owner"), str(mt, "name"), str(mt, "descriptor"));
            }
            if (outer != null && inner != null) out.add(new R[] {outer, inner});
        }
        return out;
    }

    private static R targetRef(Object o) {
        Map<String, Object> t = map(o);
        String kind = str(t, "kind");
        if (!"field".equals(kind) && !"method".equals(kind)) return null;
        return new R(kind.equals("field") ? "F" : "M", str(t, "owner"), str(t, "name"), str(t, "descriptor"));
    }

    // ---- resolver ---------------------------------------------------------------------------------------------------
    static final int ACC_STATIC = 0x0008;
    record T3(String owner, String name, String desc) { }

    static String skeleton(String desc) { return AutomapModel.mapDesc(desc, t -> ""); }

    static final class Resolver {
        final AutomapMatcher m;
        final Map<AutomapModel.Ref, Set<T3>> ca, cb;
        private List<Map<String, AutomapModel.Member>> decls;
        private Map<String, AutomapModel.Member> declB;

        Resolver(AutomapMatcher m) {
            this.m = m;
            ca = m.code ? index(m.a) : Map.of();
            cb = m.code ? index(m.b) : Map.of();
        }

        private static Map<AutomapModel.Ref, Set<T3>> index(AutomapModel mdl) {
            Map<AutomapModel.Ref, Set<T3>> idx = new HashMap<>();
            Consumer<Map.Entry<String, AutomapModel.Member>> scan = e -> {
                AutomapModel.Member x = e.getValue();
                T3 t = new T3(e.getKey(), x.name, x.desc);
                for (AutomapModel.Site s : x.calls) for (AutomapModel.Ref r : mdl.resolveAll(s.owner(), new AutomapModel.Key('M', s.name(), s.desc())))
                    idx.computeIfAbsent(r, k -> new LinkedHashSet<>()).add(t);
                for (AutomapModel.Site s : x.fields) for (AutomapModel.Ref r : mdl.resolveAll(s.owner(), new AutomapModel.Key('F', s.name(), s.desc())))
                    idx.computeIfAbsent(r, k -> new LinkedHashSet<>()).add(t);
            };
            for (AutomapModel.Cls c : mdl.classes.values()) for (AutomapModel.Member x : c.members.values()) if (x.hasCode) scan.accept(Map.entry(c.name, x));
            for (List<Map.Entry<String, AutomapModel.Member>> l : mdl.overrides.values()) for (Map.Entry<String, AutomapModel.Member> e : l) scan.accept(e);
            return idx;
        }

        private static String key(String o, AutomapModel.Key k) { return o + "\n" + k.kind() + "\n" + k.name() + "\n" + k.desc(); }

        T3 aTok(T3 t) {
            AutomapMatcher.CM bo = m.cm.get(t.owner);
            AutomapModel.Ref r = m.a.resolve(t.owner, 'M', t.name, t.desc);
            AutomapMatcher.MM p = r != null ? m.mm.get(r) : null;
            return bo != null && p != null ? new T3(bo.b(), p.b().key().name(), p.b().key().desc()) : null;
        }

        boolean bKnown(T3 t) {
            AutomapModel.Ref r = m.b.resolve(t.owner, 'M', t.name, t.desc);
            return m.rcm.containsKey(t.owner) && r != null && m.rmm.containsKey(r);
        }

        Double callerSim(AutomapModel.Ref ra, AutomapModel.Ref rb) {
            Set<T3> A = new HashSet<>(), B = new HashSet<>();
            for (T3 t : ca.getOrDefault(ra, Set.of())) { T3 x = aTok(t); if (x != null) A.add(x); }
            for (T3 t : cb.getOrDefault(rb, Set.of())) if (bKnown(t)) B.add(t);
            if (A.isEmpty() && B.isEmpty()) return null;
            int inter = 0;
            for (T3 t : A) if (B.contains(t)) inter++;
            return (double) inter / (A.size() + B.size() - inter);
        }

        AutomapModel.Member codeOf(int side, T3 t) {
            AutomapModel mdl = m.model(side);
            AutomapModel.Ref r = mdl.resolve(t.owner, 'M', t.name, t.desc);
            if (r == null) return null;
            if (r.owner().equals(t.owner)) return mdl.member(r);
            if (decls == null) {
                decls = new ArrayList<>();
                for (AutomapModel md : List.of(m.a, m.b)) {
                    Map<String, AutomapModel.Member> d = new HashMap<>();
                    md.overrides.forEach((rr, lst) -> { for (Map.Entry<String, AutomapModel.Member> e : lst) d.put(key(e.getKey(), rr.key()), e.getValue()); });
                    decls.add(d);
                }
            }
            return decls.get(side).get(key(t.owner, r.key()));
        }

        private List<AutomapModel.Key> seq(int side, AutomapModel.Member x, char kind, String owner, String d) {
            AutomapModel mdl = m.model(side);
            List<AutomapModel.Key> out = new ArrayList<>();
            for (AutomapModel.Site s : kind == 'M' ? x.calls : x.fields) {
                if (s.desc().equals(d) && mdl.classes.containsKey(s.owner())) {
                    AutomapModel.Ref r = mdl.resolve(s.owner(), kind, s.name(), s.desc());
                    if (r != null && r.owner().equals(owner)) out.add(r.key());
                }
            }
            return out;
        }

        /** In each matched caller, the k-th reference to a same-signature member of the owner votes for the k-th in B. */
        Map<AutomapModel.Key, Integer> siteVotes(AutomapModel.Ref ra, String bo, String wantD) {
            Map<AutomapModel.Key, Integer> votes = new LinkedHashMap<>();
            char kind = ra.key().kind();
            for (T3 t : ca.getOrDefault(ra, Set.of())) {
                T3 tb = aTok(t);
                AutomapModel.Member xa = codeOf(0, t), xb = tb != null ? codeOf(1, tb) : null;
                if (xa == null || xb == null) continue;
                List<AutomapModel.Key> sa = seq(0, xa, kind, ra.owner(), ra.key().desc()), sb = seq(1, xb, kind, bo, wantD);
                if (sa.size() == sb.size()) for (int i = 0; i < sa.size(); i++) if (sa.get(i).equals(ra.key())) votes.merge(sb.get(i), 1, Integer::sum);
            }
            return votes;
        }

        Double fieldSim(AutomapModel.Member xa, AutomapModel.Member xb) {
            Set<String> A = new HashSet<>(), B = new HashSet<>();
            for (AutomapModel.Site s : xa.fields) {
                AutomapModel.Ref r = m.a.classes.containsKey(s.owner()) ? m.a.resolve(s.owner(), 'F', s.name(), s.desc()) : null;
                AutomapMatcher.MM p = r != null ? m.mm.get(r) : null;
                if (p != null) A.add(s.op() + "\n" + key(p.b().owner(), p.b().key()));
            }
            for (AutomapModel.Site s : xb.fields) {
                AutomapModel.Ref r = m.b.classes.containsKey(s.owner()) ? m.b.resolve(s.owner(), 'F', s.name(), s.desc()) : null;
                if (r != null && m.rmm.containsKey(r)) B.add(s.op() + "\n" + key(r.owner(), r.key()));
            }
            if (A.isEmpty() && B.isEmpty()) return null;
            Set<String> u = new HashSet<>(A);
            u.addAll(B);
            int inter = 0;
            for (String t : A) if (B.contains(t)) inter++;
            return (double) inter / u.size();
        }

        Double overrideSim(String ao, AutomapModel.Key ka, String bo, AutomapModel.Key kb) {
            Map<String, AutomapModel.Member> ovb = new HashMap<>();
            for (Map.Entry<String, AutomapModel.Member> e : m.b.overrides.getOrDefault(new AutomapModel.Ref(bo, kb), List.of())) ovb.put(e.getKey(), e.getValue());
            double sum = 0; int n = 0;
            for (Map.Entry<String, AutomapModel.Member> e : m.a.overrides.getOrDefault(new AutomapModel.Ref(ao, ka), List.of())) {
                AutomapMatcher.CM c = m.cm.get(e.getKey());
                if (c != null && ovb.containsKey(c.b())) { sum += m.codeSim(e.getValue(), ovb.get(c.b())); n++; }
            }
            return n != 0 ? sum / n : null;
        }

        /** {score, body similarity or NaN}: weighted mean of the evidence that exists for this pair. */
        double[] score(String ao, AutomapModel.Key ka, String bo, AutomapModel.Key kb, Map<AutomapModel.Key, Integer> votes) {
            AutomapModel.Member xa = m.a.classes.get(ao).members.get(ka), xb = m.b.classes.get(bo).members.get(kb);
            List<double[]> parts = new ArrayList<>();
            double body = Double.NaN;
            if (ka.kind() == 'M' && m.code) {
                Double ov = overrideSim(ao, ka, bo, kb);
                if (xa.ninsn != 0 || xb.ninsn != 0 || ov != null) {
                    body = m.rootSim(ao, ka, bo, kb);
                    parts.add(new double[] {0.6, body});
                }
                if (xa.ninsn != 0 && xb.ninsn != 0) {
                    Double f = fieldSim(xa, xb);
                    if (f != null) parts.add(new double[] {0.2, f});
                    if (ov != null) parts.add(new double[] {0.3, ov});
                }
            }
            Double c = callerSim(new AutomapModel.Ref(ao, ka), new AutomapModel.Ref(bo, kb));
            if (c != null) parts.add(new double[] {0.4, c});
            if (votes != null) {
                int tot = 0;
                for (int v : votes.values()) tot += v;
                if (tot >= 2) parts.add(new double[] {0.4, (double) votes.getOrDefault(kb, 0) / tot});
            }
            if (parts.isEmpty()) return new double[] {0.0, body};
            double num = 0, den = 0;
            for (double[] p : parts) num += p[0] * p[1];
            for (double[] p : parts) den += p[0];
            return new double[] {num / den, body};
        }

        String hardOk(AutomapModel.Member xa, AutomapModel.Member xb, String wantD) {
            if (wantD != null) { if (!xb.desc.equals(wantD)) return "descriptor"; }
            else if (!skeleton(xb.desc).equals(skeleton(xa.desc))) return "descriptor";
            if (xa.access != null && xb.access != null && ((xa.access ^ xb.access) & ACC_STATIC) != 0) return "static";
            return null;
        }

        static boolean bodyHas(AutomapModel.Member xb, R inner, AutomapModel mdl) {
            char kind = inner.kind.charAt(0);
            AutomapModel.Ref r = mdl.classes.containsKey(inner.owner) ? mdl.resolve(inner.owner, kind, inner.name, inner.desc) : null;
            for (AutomapModel.Site s : kind == 'M' ? xb.calls : xb.fields) {
                if (s.owner() != null && s.owner().equals(inner.owner) && s.name().equals(inner.name) && s.desc().equals(inner.desc)) return true;
                if (r != null && mdl.classes.containsKey(s.owner()) && r.equals(mdl.resolve(s.owner(), kind, s.name(), s.desc()))) return true;
            }
            return false;
        }

        /** The code of member k as declared in owner (an override when owner is not the root). */
        AutomapModel.Member body(String root, AutomapModel.Key k, String owner) {
            if (owner.equals(root)) return m.b.classes.get(root).members.get(k);
            if (declB == null) {
                declB = new HashMap<>();
                m.b.overrides.forEach((rr, lst) -> { for (Map.Entry<String, AutomapModel.Member> e : lst) declB.put(key(e.getKey(), rr.key()), e.getValue()); });
            }
            AutomapModel.Member x = declB.get(key(owner, k));
            return x != null ? x : m.b.classes.get(root).members.get(k);
        }

        /** refs in A names; constraints: (hooked method, inner ref) pairs. */
        Map<R, Decision> resolve(Collection<R> refs, List<R[]> constraints) {
            Map<R, List<R>> need = new HashMap<>();
            for (R[] c : constraints) need.computeIfAbsent(c[0], k -> new ArrayList<>()).add(c[1]);
            Set<R> innerRefs = new HashSet<>();
            for (List<R> v : need.values()) innerRefs.addAll(v);
            List<R> order = new ArrayList<>(refs);
            order.sort(Comparator.comparing((R r) -> !innerRefs.contains(r)).thenComparing(r -> !r.isClass()).thenComparing(r -> r));
            Map<R, Decision> out = new HashMap<>();
            for (R ref : order) {
                List<Map.Entry<R, Decision>> inners = new ArrayList<>();
                for (R i : need.getOrDefault(ref, List.of())) inners.add(new java.util.AbstractMap.SimpleEntry<>(i, out.get(i)));
                out.put(ref, resolveOne(ref, inners));
            }
            for (R[] c : constraints) {
                Decision dout = out.get(c[0]), din = out.get(c[1]);
                if (dout == null || din == null || !dout.accepted() || din.accepted() || !m.a.classes.containsKey(c[1].owner)) continue;
                List<R> hits = inBody(dout.pred(), c[1]);
                if (hits.size() == 1) out.put(c[1], Decision.accept(hits.get(0), 0.9, "hook body"));
                else if (hits.isEmpty()) out.put(c[0], new Decision("flag", dout.pred(), dout.conf(), "", "hook pattern gone (hooked body has no candidate for " + c[1].name + ")", null));
            }
            return out;
        }

        List<R> inBody(R outer, R inner) {
            AutomapModel.Ref r = m.b.resolve(outer.owner, 'M', outer.name, outer.desc);
            AutomapModel.Ref ra = m.a.resolve(inner.owner, inner.kind.charAt(0), inner.name, inner.desc);
            if (r == null || ra == null || !m.cm.containsKey(ra.owner())) return List.of();
            AutomapModel.Member x = body(r.owner(), r.key(), outer.owner);
            String wantOwner = m.cm.get(ra.owner()).b(), wantD = m.bDesc(inner.desc);
            char kind = inner.kind.charAt(0);
            List<R> hits = new ArrayList<>();
            for (AutomapModel.Site s : kind == 'M' ? x.calls : x.fields) {
                AutomapModel.Ref rb = m.b.classes.containsKey(s.owner()) ? m.b.resolve(s.owner(), kind, s.name(), s.desc()) : null;
                if (rb != null && rb.owner().equals(wantOwner) && (wantD != null ? s.desc().equals(wantD) : skeleton(s.desc()).equals(skeleton(inner.desc)))) {
                    AutomapMatcher.CM co = m.cm.get(inner.owner);
                    R p = new R(inner.kind, co != null ? co.b() : s.owner(), s.name(), s.desc());
                    if (!hits.contains(p)) hits.add(p);
                }
            }
            return hits;
        }

        Decision resolveClass(String name) {
            AutomapMatcher.CM p = m.cm.get(name);
            if (p == null) return Decision.flag("class removed (no counterpart)");
            if (p.conf() >= 0.5) return Decision.accept(R.c(p.b()), p.conf(), p.how());
            Map<AutomapModel.Key, AutomapModel.Member> ka = m.a.classes.get(name).members;
            int agree = 0;
            for (AutomapModel.Key k : ka.keySet()) {
                AutomapMatcher.MM x = m.mm.get(new AutomapModel.Ref(name, k));
                if (x != null && x.b().owner().equals(p.b())) agree++;
            }
            if (!ka.isEmpty() && (double) agree / ka.size() >= 0.5) return Decision.accept(R.c(p.b()), 0.9, "members");
            return new Decision("flag", R.c(p.b()), p.conf(), p.how(), "class changed (weak match)", null);
        }

        private record SK(double s, double body, AutomapModel.Key k) { }

        Decision resolveOne(R ref, List<Map.Entry<R, Decision>> inners) {
            if (ref.isClass()) return resolveClass(ref.owner);
            char kind = ref.kind.charAt(0);
            if (!m.a.classes.containsKey(ref.owner)) return Decision.accept(ref, 1.0, "outside bitwig.jar");
            Decision po = resolveClass(ref.owner);
            if (!po.accepted()) return Decision.flag("owner " + po.reason());
            String bowner = po.pred().owner;
            AutomapModel.Ref r = m.a.resolve(ref.owner, kind, ref.name, ref.desc);
            String wantD = m.bDesc(ref.desc);
            if (r == null) {
                if (wantD == null) return Decision.flag("descriptor class removed");
                return Decision.accept(new R(ref.kind, bowner, ref.name, wantD), 1.0, "kept-name");
            }
            String ao = r.owner();
            AutomapModel.Key ka = r.key();
            AutomapModel.Member xa = m.a.member(r);
            AutomapMatcher.CM bc = m.cm.get(ao);
            if (bc == null) return Decision.flag("declaring class removed");
            String bo = bc.b();
            AutomapModel.Cls cbc = m.b.classes.get(bo);
            List<AutomapModel.Key> cands = new ArrayList<>();
            for (AutomapModel.Key k : cbc.members.keySet())
                if (ka.name().startsWith("<") ? k.name().equals(ka.name()) && k.kind() == kind : k.kind() == kind && !k.name().startsWith("<")) cands.add(k);
            if (cands.isEmpty()) return Decision.flag("member removed (class has no " + (kind == 'F' ? "fields" : "methods") + " left)");
            Map<AutomapModel.Key, String> why = new HashMap<>();
            List<AutomapModel.Key> passing = new ArrayList<>();
            for (AutomapModel.Key k : cands) {
                String w = hardOk(xa, cbc.members.get(k), wantD);
                if (w == null && kind == 'M') for (Map.Entry<R, Decision> in : inners) {
                    Decision dec = in.getValue();
                    if (dec == null || !dec.accepted()) continue;
                    if (!bodyHas(body(bo, k, bowner), dec.pred(), m.b)) { w = "hook pattern"; break; }
                }
                if (w != null) why.put(k, w);
                else passing.add(k);
            }
            AutomapMatcher.MM p = m.mm.get(r);
            Map<AutomapModel.Key, Integer> votes = passing.size() > 1 && wantD != null ? siteVotes(r, bo, wantD) : null;
            List<SK> scored = new ArrayList<>();
            for (AutomapModel.Key k : passing) { double[] s = score(ao, ka, bo, k, votes); scored.add(new SK(s[0], s[1], k)); }
            scored.sort((x, y) -> Double.compare(y.s, x.s)); // stable: ties keep the class's member order
            if (p != null && p.b().owner().equals(bo) && passing.contains(p.b().key()) && p.conf() >= 0.5) {
                AutomapModel.Key pk = p.b().key();
                SK s = null;
                double maxOthers = 0;
                for (SK x : scored) { if (x.k.equals(pk)) s = x; else maxOthers = Math.max(maxOthers, x.s); }
                if (passing.size() == 1 || s.s >= 0.5 || s.s >= maxOthers + 0.1)
                    return new Decision("accept", pred(kind, bowner, pk), Math.max(p.conf(), 0.9), p.how() + "+checked", String.format(java.util.Locale.ROOT, "%.2f vs %.2f", s.s, maxOthers), nan(s.body));
                // bodiless (abstract or interface) methods: body evidence is weak, callers decide
                Double c0 = callerSim(r, new AutomapModel.Ref(bo, pk));
                double c = c0 != null ? c0 : 0, co = 0;
                for (AutomapModel.Key k : passing) if (!k.equals(pk)) { Double v = callerSim(r, new AutomapModel.Ref(bo, k)); co = Math.max(co, v != null ? v : 0); }
                if (c >= 0.5 && c >= co + 0.3) return new Decision("accept", pred(kind, bowner, pk), Math.max(p.conf(), 0.9), p.how() + "+callers", "", nan(s.body));
            }
            if (!scored.isEmpty()) {
                SK top = scored.get(0);
                double second = scored.size() > 1 ? scored.get(1).s : 0.0;
                if ((top.s >= 0.5 && top.s - second >= 0.15) || (scored.size() == 1 && top.s >= 0.35))
                    return new Decision("accept", pred(kind, bowner, top.k), 0.9, "verified", String.format(java.util.Locale.ROOT, "%.2f vs %.2f", top.s, second), nan(top.body));
                if (scored.size() == 1)
                    return new Decision("flag", pred(kind, bowner, top.k), top.s, "", String.format(java.util.Locale.ROOT, "body changed (only candidate, similarity %.2f)", top.s), nan(top.body));
                return new Decision("flag", pred(kind, bowner, top.k), top.s, "", String.format(java.util.Locale.ROOT, "ambiguous (%d candidates, best %.2f vs %.2f)", scored.size(), top.s, second), nan(top.body));
            }
            // nothing passes: say which check fails for the most similar candidate
            AutomapModel.Key best = null;
            double bs = 0;
            for (AutomapModel.Key k : cands) { double v = score(ao, ka, bo, k, null)[0]; if (best == null || v > bs) { best = k; bs = v; } }
            String w = why.get(best);
            if ("descriptor".equals(w) && bs >= 0.5)
                return new Decision("flag", pred(kind, bowner, best), bs, "", "descriptor changed (likely " + best.name() + best.desc() + ")", null);
            if ("hook pattern".equals(w)) return new Decision("flag", pred(kind, bowner, best), bs, "", "hook pattern gone (hooked call/field not in body)", null);
            if ("static".equals(w)) return new Decision("flag", pred(kind, bowner, best), bs, "", "static/instance changed", null);
            return Decision.flag("member removed (no candidate with the same descriptor)");
        }

        private static R pred(char kind, String bowner, AutomapModel.Key k) { return new R(String.valueOf(kind), bowner, k.name(), k.desc()); }
        private static Double nan(double d) { return Double.isNaN(d) ? null : d; }
    }

    // ---- one chain step: re-decide the rows installed mods use ---------------------------------------------------------
    record Row(String[] r, double c) { }
    record Remap(Map<String, String> cls, Map<List<String>, String[]> mem, List<String[]> h) { }

    /** A ref in source names to X names through remap S__X, or null. A member named through a subclass is looked up on its ancestors. */
    static R toX(R ref, Remap x, Map<String, List<String>> parents, boolean fallback) {
        if (ref.isClass()) return x.cls.containsKey(ref.owner) ? R.c(x.cls.get(ref.owner)) : null;
        List<String> todo = new ArrayList<>(List.of(ref.owner));
        Set<String> seen = new HashSet<>();
        while (!todo.isEmpty()) {
            String o = todo.remove(0);
            if (!seen.add(o)) continue;
            String[] t = x.mem.get(List.of(o, ref.kind, ref.name, ref.desc));
            if (t != null) return new R(ref.kind, x.cls.getOrDefault(ref.owner, t[0]), t[2], t[3]);
            todo.addAll(parents.getOrDefault(o, List.of()));
        }
        if (fallback && x.cls.containsKey(ref.owner)) { // no row anywhere: a JDK or libs member keeps its name
            String d = Automap.translateDesc(ref.desc, x.cls, x.cls.keySet());
            if (d != null) return new R(ref.kind, x.cls.get(ref.owner), ref.name, d);
        }
        return null;
    }

    /** Resolves every installed mod built against a source of pack X; patches rowsBySrc in place. Returns per-mod counts. */
    static List<String> checkMods(AutomapMatcher m, String xKey, String yKey, Map<String, Path> xRemaps, Map<String, List<Row>> rowsBySrc,
                                  Map<String, Mod> mods, Consumer<String> log) throws IOException {
        return checkMods(m, null, xKey, yKey, xRemaps, rowsBySrc, mods, log);
    }

    /** The same with a resolver made once for the match (it indexes both builds' code), for checking one source at a time. */
    static List<String> checkMods(AutomapMatcher m, Resolver res, String xKey, String yKey, Map<String, Path> xRemaps, Map<String, List<Row>> rowsBySrc,
                                  Map<String, Mod> mods, Consumer<String> log) throws IOException {
        List<String> report = new ArrayList<>();
        for (Mod mod : mods.values()) {
            Map<String, Object> ba = map(mod.json.get("built_against"));
            String s = ba.isEmpty() ? null : buildKey(ba);
            if (s == null || s.equals(yKey) || (!s.equals(xKey) && !xRemaps.containsKey(s))) continue;
            if (res == null) res = new Resolver(m);
            Remap rx = null;
            Map<String, List<String>> parents = new HashMap<>();
            Set<String> names;
            if (s.equals(xKey)) names = m.a.classes.keySet();
            else {
                rx = Automap.readRemap(xRemaps.get(s));
                for (String[] h : rx.h) parents.computeIfAbsent(h[0], k -> new ArrayList<>()).add(h[1]);
                names = rx.cls.keySet();
            }
            List<R[]> cons = modConstraints(mod.json);
            Set<R> refs = new LinkedHashSet<>(modRefs(mod, names));
            for (R[] c : cons) if (names.contains(c[1].owner)) refs.add(c[1]);
            Map<R, R> kept = new HashMap<>(), tx = new HashMap<>();
            if (rx == null) for (R r : refs) tx.put(r, r);
            else {
                for (R r : refs) tx.put(r, toX(r, rx, parents, true));
                for (R r : refs) {
                    R v = tx.get(r);
                    // no row anywhere in the owner's hierarchy: a libs or JDK member that keeps its name, as BML does
                    if (v != null && !r.isClass() && toX(r, rx, parents, false) == null) kept.put(r, v);
                }
                for (R r : kept.keySet()) tx.put(r, null);
            }
            Set<R> xrefs = new LinkedHashSet<>();
            for (R v : tx.values()) if (v != null) xrefs.add(v);
            xrefs.addAll(kept.values());
            List<R[]> xcons = new ArrayList<>();
            for (R[] c : cons) if (tx.get(c[0]) != null && tx.get(c[1]) != null) xcons.add(new R[] {tx.get(c[0]), tx.get(c[1])});
            Map<R, Decision> dec = res.resolve(xrefs, xcons);
            Map<List<String>, Row> rows = new LinkedHashMap<>();
            for (Row row : rowsBySrc.getOrDefault(s, List.of())) rows.put(rowKey(row.r), row);
            int accepted = 0, flagged = 0;
            List<String> flags = new ArrayList<>();
            for (R r : new TreeSet<>(refs)) {
                R v = tx.get(r);
                Decision d;
                if (kept.containsKey(r)) { // a kept name must still be there in Y, if X declares it in bitwig.jar
                    R k = kept.get(r);
                    char kind = k.kind.charAt(0);
                    AutomapMatcher.CM bc = m.cm.get(k.owner);
                    String bo = bc != null ? bc.b() : null, bd = m.bDesc(k.desc);
                    if (bo != null && bd != null && m.b.resolve(bo, kind, k.name, bd) != null) continue;
                    if (m.a.resolve(k.owner, kind, k.name, k.desc) == null) {
                        if (!m.a.classes.containsKey(k.owner) || AutomapModel.realMemberName(k.name)) continue; // libs or JDK member
                        // the mod's source build has it and X does not (a newer member): take the one new member of Y with that
                        // descriptor named like the owner's other same-named members (overloads share one name); else flag it
                        List<AutomapModel.Key> fresh = new ArrayList<>();
                        if (bo != null && m.b.classes.containsKey(bo))
                            for (AutomapModel.Key kk : m.b.classes.get(bo).members.keySet())
                                if (kk.kind() == kind && kk.desc().equals(bd) && !m.rmm.containsKey(new AutomapModel.Ref(bo, kk))) fresh.add(kk);
                        Set<String> sib = new HashSet<>();
                        for (Row row : rows.values()) if (row.r[0].equals(k.kind) && row.r[1].equals(r.owner) && row.r[2].equals(k.name)) sib.add(row.r[5]);
                        List<AutomapModel.Key> hit = fresh.stream().filter(kk -> sib.contains(kk.name())).toList();
                        if (hit.size() == 1) d = Decision.accept(new R(k.kind, bo, hit.get(0).name(), bd), 0.9, "new member");
                        else {
                            flagged++;
                            flags.add(r + ": not in " + xKey + " (member newer than the source pack)");
                            continue;
                        }
                    } else {
                        // X declares it under that name but Y renamed it: carry the X member like any other ref
                        d = dec.get(k);
                        if (d == null || !d.accepted() || d.how().equals("kept-name") || d.how().equals("outside bitwig.jar")) {
                            flagged++;
                            flags.add(r + ": kept-name member gone in target");
                            continue;
                        }
                    }
                } else d = v != null ? dec.get(v) : null;
                if (d != null && !r.isClass() && (d.how().equals("kept-name") || d.how().equals("outside bitwig.jar"))) continue;
                List<String> key = r.isClass() ? List.of("C", r.owner) : List.of(r.owner, r.name, r.desc);
                if (d == null) { flagged++; flags.add(r + ": not in source map"); rows.remove(key); continue; }
                if (d.accepted()) {
                    accepted++;
                    String[] row = r.isClass() ? new String[] {"C", r.owner, d.pred().owner}
                        : new String[] {r.kind, r.owner, r.name, r.desc, d.pred().owner, d.pred().name, d.pred().desc};
                    rows.put(key, new Row(row, Math.max(d.conf(), 0.9)));
                } else {
                    flagged++;
                    flags.add(r + ": " + d.reason());
                    rows.remove(key);
                }
            }
            rowsBySrc.put(s, new ArrayList<>(rows.values()));
            String line = String.format(java.util.Locale.ROOT, "  mod %-38s [%s] accepted %4d flagged %3d", mod.id, s, accepted, flagged);
            report.add(line);
            log.accept(line);
            for (String f : flags.subList(0, Math.min(6, flags.size()))) log.accept("      " + f);
        }
        return report;
    }

    /** The key Python's check_mods gives a row: ("C", class), (child, parent) for H, (owner, name, desc) for members. */
    static List<String> rowKey(String[] r) {
        if (r[0].equals("C")) return List.of("C", r[1]);
        List<String> k = new ArrayList<>();
        for (int i = 1; i < Math.min(4, r.length); i++) k.add(r[i]);
        return k;
    }
}
