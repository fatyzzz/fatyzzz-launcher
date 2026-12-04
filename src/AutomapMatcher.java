import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.function.Consumer;

/**
 * Matches the classes and root members of two builds (a port of automap's match.py, same rounds and thresholds):
 * exact fingerprints, members of matched classes, propagation through descriptors and code, then IDF-weighted
 * similarity; repeated until nothing new matches. Features naming an unmatched Bitwig class use "?package".
 */
final class AutomapMatcher {
    record CM(String b, double conf, String how) { }
    record MM(AutomapModel.Ref b, double conf, String how) { }
    private record OM(String owner, AutomapModel.Member x) { }

    final AutomapModel a, b;
    final Consumer<String> log;
    final Map<String, CM> cm = new LinkedHashMap<>();
    final Map<String, String> rcm = new HashMap<>();
    final Map<AutomapModel.Ref, MM> mm = new LinkedHashMap<>();
    final Map<AutomapModel.Ref, AutomapModel.Ref> rmm = new HashMap<>();
    final boolean code;
    private final List<Map<String, List<OM>>> used = List.of(new HashMap<>(), new HashMap<>());
    private final List<Map<String, List<OM>>> names = List.of(new HashMap<>(), new HashMap<>());
    private List<Map<String, Map<AutomapModel.Ref, AutomapModel.Member>>> ovd;

    AutomapMatcher(AutomapModel a, AutomapModel b, Consumer<String> log) {
        this.a = a; this.b = b; this.log = log;
        code = a.hasCode && b.hasCode;
        for (int side = 0; side < 2; side++) {
            AutomapModel mdl = model(side);
            for (AutomapModel.Cls c : mdl.classes.values())
                for (AutomapModel.Member x : c.members.values())
                    for (String t : new LinkedHashSet<>(AutomapModel.descTypes(x.desc)))
                        if (mdl.classes.containsKey(t) && !t.equals(c.name)) used.get(side).computeIfAbsent(t, k -> new ArrayList<>()).add(new OM(c.name, x));
            for (Map.Entry<AutomapModel.Ref, Set<String>> e : mdl.mentions.entrySet())
                for (String c : e.getValue())
                    names.get(side).computeIfAbsent(c, k -> new ArrayList<>()).add(new OM(e.getKey().owner(), mdl.member(e.getKey())));
        }
    }

    AutomapModel model(int side) { return side == 0 ? a : b; }

    // ---- tokens ---------------------------------------------------------------------------------------------------
    String tok(int side, String t) {
        if (!model(side).classes.containsKey(t)) return t;
        if (side == 0) return cm.containsKey(t) ? "#" + t : "?" + AutomapModel.pkg(t);
        String x = rcm.get(t);
        return x != null ? "#" + x : "?" + AutomapModel.pkg(t);
    }

    String nd(int side, String desc) { return AutomapModel.mapDesc(desc, t -> tok(side, t)); }

    String sig(int side, AutomapModel.Member x) {
        String s = x.kind + nd(side, x.desc);
        if (x.name.startsWith("<") || AutomapModel.realMemberName(x.name)) s += " " + x.name;
        return s;
    }

    Map<String, Integer> features(int side, AutomapModel.Cls c) {
        Map<String, Integer> f = new LinkedHashMap<>();
        f.merge("P:" + AutomapModel.pkg(c.name), 1, Integer::sum);
        for (String p : c.parents) f.merge("S:" + tok(side, p), 1, Integer::sum);
        for (AutomapModel.Member x : c.members.values()) f.merge(sig(side, x), 1, Integer::sum);
        for (OM u : used.get(side).getOrDefault(c.name, List.of())) {
            String t = tok(side, u.owner);
            if (!t.startsWith("?")) f.merge("U:" + t + "." + sig(side, u.x), 1, Integer::sum);
        }
        for (OM u : names.get(side).getOrDefault(c.name, List.of())) {
            String t = tok(side, u.owner);
            if (!t.startsWith("?")) f.merge("N:" + t + "." + sig(side, u.x), 1, Integer::sum);
        }
        if (code) for (String s : c.strings) f.merge("s:" + s, 1, Integer::sum);
        return f;
    }

    // ---- bookkeeping ----------------------------------------------------------------------------------------------
    boolean addClass(String x, String y, double conf, String how) {
        if (cm.containsKey(x) || rcm.containsKey(y)) return false;
        cm.put(x, new CM(y, conf, how));
        rcm.put(y, x);
        return true;
    }

    boolean addMember(String ao, AutomapModel.Key ak, String bo, AutomapModel.Key bk, double conf, String how) {
        AutomapModel.Ref ra = new AutomapModel.Ref(ao, ak), rb = new AutomapModel.Ref(bo, bk);
        if (mm.containsKey(ra) || rmm.containsKey(rb) || ak.kind() != bk.kind()) return false;
        mm.put(ra, new MM(rb, conf, how));
        rmm.put(rb, ra);
        return true;
    }

    private static int n(boolean added) { return added ? 1 : 0; }

    // ---- passes ---------------------------------------------------------------------------------------------------
    void anchors() {
        int n = 0;
        for (String name : a.classes.keySet())
            if (AutomapModel.realClassName(name) && b.classes.containsKey(name)) n += n(addClass(name, name, 1.0, "same-name"));
        log.accept("anchors: " + n + " classes with unobfuscated names");
    }

    int exactRound(boolean twins) {
        Map<Map<String, Integer>, List<String>> fa = new LinkedHashMap<>(), fb = new HashMap<>();
        for (AutomapModel.Cls c : a.classes.values()) if (!cm.containsKey(c.name)) fa.computeIfAbsent(features(0, c), k -> new ArrayList<>()).add(c.name);
        for (AutomapModel.Cls c : b.classes.values()) if (!rcm.containsKey(c.name)) fb.computeIfAbsent(features(1, c), k -> new ArrayList<>()).add(c.name);
        int n = 0;
        for (Map.Entry<Map<String, Integer>, List<String>> e : fa.entrySet()) {
            List<String> la = e.getValue(), lb = fb.get(e.getKey());
            if (lb != null && la.size() == 1 && lb.size() == 1) n += n(addClass(la.get(0), lb.get(0), 0.95, "exact"));
            else if (twins && lb != null && la.size() * lb.size() <= 64) n += splitTwins(la, lb);
        }
        return n;
    }

    Map<String, Map<AutomapModel.Ref, AutomapModel.Member>> declOverrides(int side) {
        if (ovd == null) {
            ovd = new ArrayList<>();
            for (AutomapModel mdl : List.of(a, b)) {
                Map<String, Map<AutomapModel.Ref, AutomapModel.Member>> d = new HashMap<>();
                mdl.overrides.forEach((r, lst) -> { for (Map.Entry<String, AutomapModel.Member> e : lst) d.computeIfAbsent(e.getKey(), k -> new LinkedHashMap<>()).put(r, e.getValue()); });
                ovd.add(d);
            }
        }
        return ovd.get(side);
    }

    double classCode(String x, String y) {
        AutomapModel.Cls ca = a.classes.get(x), cb = b.classes.get(y);
        Map<String, List<AutomapModel.Member>> gb = new HashMap<>();
        for (AutomapModel.Member m : cb.members.values()) if (m.ninsn != 0) gb.computeIfAbsent(sig(1, m), k -> new ArrayList<>()).add(m);
        double s = 0;
        for (AutomapModel.Member m : ca.members.values()) {
            List<AutomapModel.Member> ys = m.ninsn != 0 ? gb.get(sig(0, m)) : null;
            if (ys != null) { double best = Double.NEGATIVE_INFINITY; for (AutomapModel.Member z : ys) best = Math.max(best, codeSim(m, z)); s += best; }
        }
        Map<AutomapModel.Ref, AutomapModel.Member> ovb = declOverrides(1).getOrDefault(y, Map.of());
        for (Map.Entry<AutomapModel.Ref, AutomapModel.Member> e : declOverrides(0).getOrDefault(x, Map.of()).entrySet()) {
            MM p = mm.get(e.getKey());
            if (p != null && ovb.containsKey(p.b())) s += codeSim(e.getValue(), ovb.get(p.b()));
        }
        return s;
    }

    /** Pairs classes that look the same from outside by their code: best in row and column by a 0.1 margin. */
    int splitTwins(List<String> la, List<String> lb) {
        if (!code) return 0;
        Map<String, Double> S = new HashMap<>();
        for (String x : la) for (String y : lb) S.put(x + "\n" + y, classCode(x, y));
        int n = 0;
        for (String x : la) {
            double s = Double.NEGATIVE_INFINITY; String y = null;
            for (String z : lb) { double v = S.get(x + "\n" + z); if (y == null || v > s || (v == s && z.compareTo(y) > 0)) { s = v; y = z; } }
            double rival = 0; boolean any = false;
            for (String z : lb) if (!z.equals(y)) { double v = S.get(x + "\n" + z); rival = any ? Math.max(rival, v) : v; any = true; }
            for (String w : la) if (!w.equals(x)) { double v = S.get(w + "\n" + y); rival = any ? Math.max(rival, v) : v; any = true; }
            if (!any) rival = 0;
            if (s > 0 && s - rival >= 0.1) n += n(addClass(x, y, 0.8, "twin-code"));
        }
        return n;
    }

    int memberRound(boolean last) {
        int n = 0;
        for (Map.Entry<String, CM> e : new ArrayList<>(cm.entrySet())) {
            String ao = e.getKey(), bo = e.getValue().b();
            double cconf = e.getValue().conf();
            AutomapModel.Cls ca = a.classes.get(ao), cb = b.classes.get(bo);
            List<AutomapModel.Key> ua = new ArrayList<>(), ub = new ArrayList<>();
            for (AutomapModel.Key k : ca.members.keySet()) if (!mm.containsKey(new AutomapModel.Ref(ao, k))) ua.add(k);
            for (AutomapModel.Key k : cb.members.keySet()) if (!rmm.containsKey(new AutomapModel.Ref(bo, k))) ub.add(k);
            if (ua.isEmpty() || ub.isEmpty()) continue;
            Map<String, List<AutomapModel.Key>> ga = new LinkedHashMap<>(), gb = new HashMap<>();
            for (AutomapModel.Key k : ua) ga.computeIfAbsent(sig(0, ca.members.get(k)), z -> new ArrayList<>()).add(k);
            for (AutomapModel.Key k : ub) gb.computeIfAbsent(sig(1, cb.members.get(k)), z -> new ArrayList<>()).add(k);
            for (Map.Entry<String, List<AutomapModel.Key>> g : ga.entrySet()) {
                List<AutomapModel.Key> la = g.getValue(), lb = gb.get(g.getKey());
                if (lb == null) continue;
                boolean exact = !g.getKey().contains("?");
                if (la.size() == 1 && lb.size() == 1) {
                    n += n(addMember(ao, la.get(0), bo, lb.get(0), Math.min(cconf, exact ? 1.0 : 0.9), "sig"));
                    continue;
                }
                int k = byMentions(ao, la, bo, lb, cconf);
                n += k;
                if (k != 0) continue;
                if (code) n += byCode(ao, la, bo, lb, cconf);
                else if (last && la.size() == lb.size()) {
                    // shortcut: no bytecode on one side, same-signature twins are a guess (as in the Python tool)
                    List<AutomapModel.Key> sa = new ArrayList<>(la), sb = new ArrayList<>(lb);
                    sa.sort(null); sb.sort(null);
                    for (int i = 0; i < sa.size(); i++) n += n(addMember(ao, sa.get(i), bo, sb.get(i), cconf / la.size(), "guess"));
                }
            }
            if (last) {
                n += looseMembers(ao, bo, cconf);
                n += keptNames(ao, bo, cconf);
            }
        }
        return n;
    }

    /** A descriptor in B's names, or null while a Bitwig class in it is unmatched. */
    String bDesc(String desc) {
        boolean[] bad = {false};
        String out = AutomapModel.mapDesc(desc, t -> {
            if (!a.classes.containsKey(t)) return null;
            CM c = cm.get(t);
            if (c == null) { bad[0] = true; return null; }
            return c.b();
        });
        return bad[0] ? null : out;
    }

    /** A member B does not declare under any Bitwig ancestor comes from libs or the JDK: it keeps its name. */
    int keptNames(String ao, String bo, double cconf) {
        List<String> chain = new ArrayList<>();
        chain.add(bo);
        chain.addAll(b.ancestors(bo));
        boolean outside = false;
        for (String c : chain) for (String p : b.classes.get(c).parents) if (!b.classes.containsKey(p) && !p.equals("java/lang/Object")) outside = true;
        if (!outside) return 0;
        int n = 0;
        for (AutomapModel.Key k : a.classes.get(ao).members.keySet()) {
            if (mm.containsKey(new AutomapModel.Ref(ao, k)) || k.name().startsWith("<")) continue;
            String d = bDesc(k.desc());
            if (d == null) continue;
            AutomapModel.Key kb = new AutomapModel.Key(k.kind(), k.name(), d);
            if (b.resolve(bo, kb) == null) n += n(addMember(ao, k, bo, kb, cconf * (AutomapModel.realMemberName(k.name()) ? 0.6 : 0.4), "kept-name"));
        }
        return n;
    }

    Set<String> mentionKey(int side, String owner, AutomapModel.Key k) {
        Set<String> out = new HashSet<>();
        for (String o : model(side).mentions.getOrDefault(new AutomapModel.Ref(owner, k), Set.of())) out.add(tok(side, o));
        return out;
    }

    int byMentions(String ao, List<AutomapModel.Key> la, String bo, List<AutomapModel.Key> lb, double cconf) {
        Map<Set<String>, List<AutomapModel.Key>> ga = new LinkedHashMap<>(), gb = new HashMap<>();
        for (AutomapModel.Key k : la) ga.computeIfAbsent(mentionKey(0, ao, k), z -> new ArrayList<>()).add(k);
        for (AutomapModel.Key k : lb) gb.computeIfAbsent(mentionKey(1, bo, k), z -> new ArrayList<>()).add(k);
        int n = 0;
        for (Map.Entry<Set<String>, List<AutomapModel.Key>> e : ga.entrySet()) {
            List<AutomapModel.Key> xa = e.getValue(), xb = gb.get(e.getKey());
            if (!e.getKey().isEmpty() && xb != null && xa.size() == 1 && xb.size() == 1 && e.getKey().stream().anyMatch(t -> t.startsWith("#")))
                n += n(addMember(ao, xa.get(0), bo, xb.get(0), cconf * 0.9, "mentions"));
        }
        return n;
    }

    /** Leftovers whose descriptor changed: unique (kind, return type, arity). */
    int looseMembers(String ao, String bo, double cconf) {
        Map<String, List<AutomapModel.Key>> ga = new LinkedHashMap<>(), gb = new HashMap<>();
        for (AutomapModel.Key k : a.classes.get(ao).members.keySet())
            if (!mm.containsKey(new AutomapModel.Ref(ao, k)) && !k.name().startsWith("<")) ga.computeIfAbsent(shape(0, k), z -> new ArrayList<>()).add(k);
        for (AutomapModel.Key k : b.classes.get(bo).members.keySet())
            if (!rmm.containsKey(new AutomapModel.Ref(bo, k)) && !k.name().startsWith("<")) gb.computeIfAbsent(shape(1, k), z -> new ArrayList<>()).add(k);
        int n = 0;
        for (Map.Entry<String, List<AutomapModel.Key>> e : ga.entrySet()) {
            List<AutomapModel.Key> la = e.getValue(), lb = gb.get(e.getKey());
            if (lb != null && la.size() == 1 && lb.size() == 1) n += n(addMember(ao, la.get(0), bo, lb.get(0), cconf * 0.6, "loose"));
        }
        return n;
    }

    private String shape(int side, AutomapModel.Key k) {
        String d = k.desc();
        if (k.kind() == 'F') return "F\n" + nd(side, d);
        return "M\n" + nd(side, d.substring(d.indexOf(')') + 1)) + "\n" + argCount(d);
    }

    static int argCount(String desc) {
        int n = 0, i = 1, end = desc.indexOf(')');
        while (i < end) {
            int j = i;
            while (desc.charAt(j) == '[') j++;
            j = desc.charAt(j) == 'L' ? desc.indexOf(';', j) + 1 : j + 1;
            n++;
            i = j;
        }
        return n;
    }

    /** A call or field reference as a side-independent token: the matched member when known, else owner token + descriptor. */
    String refTok(int side, char kind, AutomapModel.Site s) {
        String op = kind == 'F' ? Integer.toString(s.op()) : "";
        AutomapModel mdl = model(side);
        boolean known = s.owner() != null && mdl.classes.containsKey(s.owner());
        AutomapModel.Ref r = known ? mdl.resolve(s.owner(), kind, s.name(), s.desc()) : null;
        if (r != null) {
            AutomapModel.Ref x = side == 0 ? r : rmm.get(r);
            if (x != null && (side == 1 || mm.containsKey(x))) return op + "#" + x.owner() + "." + x.key().name() + x.key().desc();
        }
        return op + (s.owner() == null ? "None" : tok(side, s.owner())) + "." + (AutomapModel.realMemberName(s.name()) || !known ? s.name() : "") + nd(side, s.desc());
    }

    double codeSim(AutomapModel.Member x, AutomapModel.Member y) {
        Set<String> sx = new HashSet<>(x.strings), sy = new HashSet<>(y.strings);
        double s;
        if (sx.isEmpty() && sy.isEmpty()) s = 0.5;
        else {
            int inter = 0;
            for (String t : sx) if (sy.contains(t)) inter++;
            s = (double) inter / (sx.size() + sy.size() - inter);
        }
        double size = 1 - (double) Math.abs(x.ninsn - y.ninsn) / Math.max(Math.max(x.ninsn, y.ninsn), 1);
        Map<String, Integer> ca = new HashMap<>(), cb = new HashMap<>();
        for (AutomapModel.Site r : x.calls) ca.merge(refTok(0, 'M', r), 1, Integer::sum);
        for (AutomapModel.Site r : x.fields) ca.merge(refTok(0, 'F', r), 1, Integer::sum);
        for (AutomapModel.Site r : y.calls) cb.merge(refTok(1, 'M', r), 1, Integer::sum);
        for (AutomapModel.Site r : y.fields) cb.merge(refTok(1, 'F', r), 1, Integer::sum);
        int tot = 0, both = 0;
        for (Map.Entry<String, Integer> e : ca.entrySet()) {
            int o = cb.getOrDefault(e.getKey(), 0);
            tot += Math.max(e.getValue(), o);
            both += Math.min(e.getValue(), o);
        }
        for (Map.Entry<String, Integer> e : cb.entrySet()) if (!ca.containsKey(e.getKey())) tot += e.getValue();
        double c = tot != 0 ? (double) both / tot : 0.5;
        return 0.35 * s + 0.25 * size + 0.3 * c + 0.1 * (x.ops == y.ops ? 1 : 0);
    }

    /** Code similarity of two root members; for bodiless ones the mean over their overrides in matched classes. */
    double rootSim(String ao, AutomapModel.Key x, String bo, AutomapModel.Key y) {
        AutomapModel.Member xa = a.classes.get(ao).members.get(x), xb = b.classes.get(bo).members.get(y);
        if (xa.ninsn != 0 && xb.ninsn != 0) return codeSim(xa, xb);
        Map<String, AutomapModel.Member> ovb = new HashMap<>();
        for (Map.Entry<String, AutomapModel.Member> e : b.overrides.getOrDefault(new AutomapModel.Ref(bo, y), List.of())) ovb.put(e.getKey(), e.getValue());
        double sum = 0; int n = 0;
        for (Map.Entry<String, AutomapModel.Member> e : a.overrides.getOrDefault(new AutomapModel.Ref(ao, x), List.of())) {
            CM c = cm.get(e.getKey());
            if (c != null && ovb.containsKey(c.b())) { sum += codeSim(e.getValue(), ovb.get(c.b())); n++; }
        }
        return n != 0 ? sum / n : 0.0;
    }

    private record Scored(double s, AutomapModel.Key x, AutomapModel.Key y) { }
    private static final Comparator<Scored> DESC = Comparator.comparingDouble(Scored::s).thenComparing(Scored::x).thenComparing(Scored::y).reversed();

    int byCode(String ao, List<AutomapModel.Key> la, String bo, List<AutomapModel.Key> lb, double cconf) {
        if (la.size() * lb.size() > 400) return 0; // shortcut: huge same-signature groups are skipped (quadratic), rare
        List<Scored> pairs = new ArrayList<>();
        for (AutomapModel.Key x : la) for (AutomapModel.Key y : lb) pairs.add(new Scored(rootSim(ao, x, bo, y), x, y));
        pairs.sort(DESC);
        Map<AutomapModel.Key, List<Double>> bestA = new HashMap<>(), bestB = new HashMap<>();
        for (Scored p : pairs) {
            bestA.computeIfAbsent(p.x, k -> new ArrayList<>()).add(p.s);
            bestB.computeIfAbsent(p.y, k -> new ArrayList<>()).add(p.s);
        }
        int n = 0;
        for (Scored p : pairs) {
            if (mm.containsKey(new AutomapModel.Ref(ao, p.x)) || rmm.containsKey(new AutomapModel.Ref(bo, p.y))) continue;
            double second = 0;
            List<Double> l1 = bestA.get(p.x), l2 = bestB.get(p.y);
            if (l1.size() > 1) second = Math.max(second, l1.get(1));
            if (l2.size() > 1) second = Math.max(second, l2.get(1));
            if (p.s < 0.5 || p.s - second < 0.02) continue;
            n += n(addMember(ao, p.x, bo, p.y, cconf * Math.min(1.0, 0.5 + p.s - second), "code"));
        }
        return n;
    }

    /** Counter.most_common(1): the highest count, first inserted on a tie. */
    static <K> Map.Entry<K, Integer> top(Map<K, Integer> c) {
        Map.Entry<K, Integer> best = null;
        for (Map.Entry<K, Integer> e : c.entrySet()) if (best == null || e.getValue() > best.getValue()) best = e;
        return best;
    }

    static <K> void vote(Map<K, Map<K, Integer>> votes, K x, K y) { votes.computeIfAbsent(x, k -> new LinkedHashMap<>()).merge(y, 1, Integer::sum); }

    int[] propagate() {
        Map<String, Map<String, Integer>> votes = new LinkedHashMap<>();
        Map<AutomapModel.Ref, Map<AutomapModel.Ref, Integer>> mvotes = new LinkedHashMap<>();
        for (Map.Entry<AutomapModel.Ref, MM> e : mm.entrySet()) {
            AutomapModel.Ref ra = e.getKey(), rb = e.getValue().b();
            List<String> ta = AutomapModel.descTypes(ra.key().desc()), tb = AutomapModel.descTypes(rb.key().desc());
            if (ta.size() == tb.size())
                for (int i = 0; i < ta.size(); i++) classVote(votes, ta.get(i), tb.get(i));
            if (code && ra.key().kind() == 'M') {
                AutomapModel.Member xa = a.member(ra), xb = b.member(rb);
                if (xa.types.size() == xb.types.size())
                    for (int i = 0; i < xa.types.size(); i++) classVote(votes, xa.types.get(i), xb.types.get(i));
                for (int pass = 0; pass < 2; pass++) {
                    List<AutomapModel.Site> l1 = pass == 0 ? xa.calls : xa.fields, l2 = pass == 0 ? xb.calls : xb.fields;
                    if (l1.size() != l2.size()) continue;
                    char k = pass == 0 ? 'M' : 'F';
                    for (int i = 0; i < l1.size(); i++) {
                        AutomapModel.Site s1 = l1.get(i), s2 = l2.get(i);
                        if (s1.owner() == null || s2.owner() == null || !a.classes.containsKey(s1.owner()) || !b.classes.containsKey(s2.owner())) continue;
                        if (!cm.containsKey(s1.owner()) && !rcm.containsKey(s2.owner())) vote(votes, s1.owner(), s2.owner());
                        AutomapModel.Ref r1 = a.resolve(s1.owner(), k, s1.name(), s1.desc()), r2 = b.resolve(s2.owner(), k, s2.name(), s2.desc());
                        if (r1 != null && r2 != null && !mm.containsKey(r1)) vote(mvotes, r1, r2);
                    }
                }
            }
        }
        // hierarchy: a lone unmatched parent (or child) on both sides of a matched pair
        List<Map<String, List<String>>> kids = List.of(new HashMap<>(), new HashMap<>());
        for (int side = 0; side < 2; side++)
            for (AutomapModel.Cls c : model(side).classes.values())
                for (String p : c.parents) kids.get(side).computeIfAbsent(p, k -> new ArrayList<>()).add(c.name);
        for (Map.Entry<String, CM> e : cm.entrySet()) {
            String ao = e.getKey(), bo = e.getValue().b();
            for (int rel = 0; rel < 2; rel++) {
                Iterable<String> relA = rel == 0 ? a.classes.get(ao).parents : kids.get(0).getOrDefault(ao, List.of());
                Iterable<String> relB = rel == 0 ? b.classes.get(bo).parents : kids.get(1).getOrDefault(bo, List.of());
                List<String> ua = new ArrayList<>(), ub = new ArrayList<>();
                for (String x : relA) if (a.classes.containsKey(x) && !cm.containsKey(x)) ua.add(x);
                for (String y : relB) if (b.classes.containsKey(y) && !rcm.containsKey(y)) ub.add(y);
                if (ua.size() == 1 && ub.size() == 1) vote(votes, ua.get(0), ub.get(0));
            }
        }
        Map<String, Map<String, Integer>> back = new LinkedHashMap<>();
        votes.forEach((x, c) -> c.forEach((y, v) -> back.computeIfAbsent(y, k -> new LinkedHashMap<>()).merge(x, v, Integer::sum)));
        int nc = 0;
        for (Map.Entry<String, Map<String, Integer>> e : votes.entrySet()) {
            Map.Entry<String, Integer> t = top(e.getValue());
            int tot = e.getValue().values().stream().mapToInt(Integer::intValue).sum(), v = t.getValue();
            if (top(back.get(t.getKey())).getKey().equals(e.getKey()) && (double) v / tot >= 0.75)
                nc += n(addClass(e.getKey(), t.getKey(), Math.min(0.9, 0.5 + 0.1 * v) * v / tot, "vote"));
        }
        int nm = 0;
        for (Map.Entry<AutomapModel.Ref, Map<AutomapModel.Ref, Integer>> e : mvotes.entrySet()) {
            Map.Entry<AutomapModel.Ref, Integer> t = top(e.getValue());
            int tot = e.getValue().values().stream().mapToInt(Integer::intValue).sum(), v = t.getValue();
            if ((double) v / tot < 0.75) continue;
            CM c = cm.get(e.getKey().owner());
            if (c != null && c.b().equals(t.getKey().owner()))
                nm += n(addMember(e.getKey().owner(), e.getKey().key(), t.getKey().owner(), t.getKey().key(), Math.min(0.95, 0.6 + 0.1 * v), "callvote"));
        }
        return new int[] {nc, nm};
    }

    private void classVote(Map<String, Map<String, Integer>> votes, String x, String y) {
        if (x != null && y != null && a.classes.containsKey(x) && b.classes.containsKey(y) && !cm.containsKey(x) && !rcm.containsKey(y)) vote(votes, x, y);
    }

    private record SB(double s, String n) implements Comparable<SB> {
        public int compareTo(SB o) { int c = Double.compare(s, o.s); return c != 0 ? c : n.compareTo(o.n); }
    }

    int similarityRound(double minScore, int maxDf) {
        Map<String, Map<String, Integer>> fb = new LinkedHashMap<>(), fa = new LinkedHashMap<>();
        for (AutomapModel.Cls c : b.classes.values()) if (!rcm.containsKey(c.name)) fb.put(c.name, features(1, c));
        for (AutomapModel.Cls c : a.classes.values()) if (!cm.containsKey(c.name)) fa.put(c.name, features(0, c));
        if (fa.isEmpty() || fb.isEmpty()) return 0;
        Map<String, Integer> df = new HashMap<>();
        for (Map<String, Integer> f : fb.values()) for (String k : f.keySet()) df.merge(k, 1, Integer::sum);
        Map<String, List<String>> index = new HashMap<>();
        fb.forEach((n, f) -> { for (String k : f.keySet()) if (df.get(k) <= maxDf) index.computeIfAbsent(k, z -> new ArrayList<>()).add(n); });
        int N = fb.size();
        Map<String, Double> idfs = new HashMap<>();
        java.util.function.ToDoubleFunction<String> idf = k -> idfs.computeIfAbsent(k, z -> Math.log(1 + (double) N / (1 + df.getOrDefault(z, 0))));
        Map<String, List<SB>> best = new LinkedHashMap<>();
        Map<String, List<SB>> candOfB = new HashMap<>();
        for (Map.Entry<String, Map<String, Integer>> e : fa.entrySet()) {
            Map<String, Integer> f = e.getValue(), cands = new LinkedHashMap<>();
            for (String k : f.keySet()) for (String bn : index.getOrDefault(k, List.of())) cands.merge(bn, 1, Integer::sum);
            List<Map.Entry<String, Integer>> top = new ArrayList<>(cands.entrySet());
            top.sort((p, q) -> Integer.compare(q.getValue(), p.getValue())); // stable: ties keep insertion order
            List<SB> scored = new ArrayList<>();
            for (Map.Entry<String, Integer> c : top.subList(0, Math.min(20, top.size()))) scored.add(new SB(score(f, fb.get(c.getKey()), idf), c.getKey()));
            scored.sort(java.util.Collections.reverseOrder());
            if (!scored.isEmpty()) {
                best.put(e.getKey(), scored);
                for (SB s : scored) candOfB.computeIfAbsent(s.n, z -> new ArrayList<>()).add(new SB(s.s, e.getKey()));
            }
        }
        int n = 0;
        for (Map.Entry<String, List<SB>> e : best.entrySet()) {
            String x = e.getKey();
            List<SB> scored = e.getValue();
            double s = scored.get(0).s;
            String y = scored.get(0).n;
            double second = scored.size() > 1 ? scored.get(1).s : 0;
            List<SB> cb = new ArrayList<>(candOfB.get(y));
            cb.sort(java.util.Collections.reverseOrder());
            if (!cb.get(0).n.equals(x) || s < minScore) continue;
            double secondB = cb.size() > 1 ? cb.get(1).s : 0;
            double margin = s - Math.max(second, secondB);
            if (margin < 0.05) continue;
            n += n(addClass(x, y, Math.min(0.9, s * (0.5 + margin)), "similar"));
        }
        return n;
    }

    private static double score(Map<String, Integer> f1, Map<String, Integer> f2, java.util.function.ToDoubleFunction<String> idf) {
        double inter = 0, union = 0;
        for (Map.Entry<String, Integer> e : f1.entrySet()) inter += Math.min(e.getValue(), f2.getOrDefault(e.getKey(), 0)) * idf.applyAsDouble(e.getKey());
        for (Map.Entry<String, Integer> e : f1.entrySet()) union += Math.max(e.getValue(), f2.getOrDefault(e.getKey(), 0)) * idf.applyAsDouble(e.getKey());
        for (Map.Entry<String, Integer> e : f2.entrySet()) if (!f1.containsKey(e.getKey())) union += e.getValue() * idf.applyAsDouble(e.getKey());
        return union != 0 ? inter / union : 0;
    }

    AutomapMatcher run(int maxRounds) {
        anchors();
        for (int r = 0; r < maxRounds; r++) {
            int e = 0;
            while (true) { int k = exactRound(false); e += k; if (k == 0) break; }
            if (e == 0) e = exactRound(true);
            int mem = memberRound(false);
            int[] p = propagate();
            int s = e == 0 && p[0] == 0 ? similarityRound(0.5, 64) : 0;
            log.accept(String.format(java.util.Locale.ROOT, "round %d: exact %d, members %d, vote classes %d, vote members %d, similar %d -> %d classes, %d members",
                r, e, mem, p[0], p[1], s, cm.size(), mm.size()));
            if (e == 0 && mem == 0 && p[0] == 0 && p[1] == 0 && s == 0) break;
        }
        log.accept("final members: " + memberRound(true));
        return this;
    }

    /** For tests: classes that differ from another match. */
    static Set<String> sortedKeys(Map<String, ?> m) { return new TreeSet<>(m.keySet()); }
}
