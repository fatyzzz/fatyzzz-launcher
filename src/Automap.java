import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.io.Writer;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.function.Consumer;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;
import java.util.zip.GZIPInputStream;
import java.util.zip.GZIPOutputStream;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;

/**
 * Builds a Patchbay map pack for a Bitwig build that has none: one step of fatyzzz-tools automap's chain. The
 * source X is a pack Patchbay has (its target build read from an index of that build's jar, made by --automap-index
 * from the jars we have); the target Y is the user's bitwig.jar. Every remap S__X is pushed through the X/Y match,
 * then every name installed mods use is re-decided by the verifying resolver: what is not clearly the same is left
 * out, so Patchbay reports that mod's piece missing instead of loading wrong code.
 */
final class Automap {
    static final String FORMAT = "bml-map-pack-v2";
    static final double MIN_CONF = 0.5;

    private Automap() { }

    // ---- remap files ------------------------------------------------------------------------------------------------
    static List<String[]> readTsvGz(Path p) throws IOException {
        List<String[]> out = new ArrayList<>();
        try (BufferedReader r = new BufferedReader(new InputStreamReader(new GZIPInputStream(Files.newInputStream(p), 1 << 16), StandardCharsets.UTF_8))) {
            for (String line; (line = r.readLine()) != null; ) out.add(line.split("\t", -1));
        }
        return out;
    }

    static AutomapMods.Remap readRemap(Path p) throws IOException {
        Map<String, String> cls = new LinkedHashMap<>();
        Map<List<String>, String[]> mem = new LinkedHashMap<>();
        List<String[]> h = new ArrayList<>();
        for (String[] r : readTsvGz(p)) {
            switch (r[0]) {
                case "C" -> cls.put(r[1], r[2]);
                case "F", "M" -> mem.put(List.of(r[1], r[0], r[2], r[3]), new String[] {r[4], r[0], r[5], r[6]});
                case "H" -> h.add(new String[] {r[1], r[2]});
                default -> { }
            }
        }
        return new AutomapMods.Remap(cls, mem, h);
    }

    /** A descriptor through a class map; null if a known (Bitwig) class in it is unmapped. */
    static String translateDesc(String desc, Map<String, String> cmap, Set<String> known) {
        boolean[] bad = {false};
        String out = AutomapModel.mapDesc(desc, t -> {
            String x = cmap.get(t);
            if (x == null && known.contains(t)) bad[0] = true;
            return x;
        });
        return bad[0] ? null : out;
    }

    // ---- rows -------------------------------------------------------------------------------------------------------
    static Map<String, String> classMap(AutomapMatcher m) {
        Map<String, String> c = new HashMap<>();
        m.cm.forEach((x, v) -> c.put(x, v.b()));
        return c;
    }

    /** The X__Y remap straight from the match (declaring and alias owners). */
    static List<AutomapMods.Row> directRows(AutomapMatcher m) {
        Map<String, String> cmap = classMap(m);
        List<AutomapMods.Row> rows = new ArrayList<>();
        for (String n : new TreeSet<>(m.a.classes.keySet())) {
            for (String p : new TreeSet<>(m.a.classes.get(n).parents)) rows.add(new AutomapMods.Row(new String[] {"H", n, p}, 1.0));
            if (cmap.containsKey(n)) rows.add(new AutomapMods.Row(new String[] {"C", n, cmap.get(n)}, m.cm.get(n).conf()));
        }
        for (Map.Entry<AutomapModel.Ref, AutomapMatcher.MM> e : m.mm.entrySet()) {
            AutomapModel.Ref r = e.getKey();
            AutomapModel.Key k = r.key(), bk = e.getValue().b().key();
            String td = translateDesc(k.desc(), cmap, m.a.classes.keySet());
            if (td == null) continue;
            List<String> owners = new ArrayList<>();
            owners.add(r.owner());
            owners.addAll(new TreeSet<>(m.a.mentions.getOrDefault(r, Set.of())));
            for (String o : owners)
                if (cmap.containsKey(o))
                    rows.add(new AutomapMods.Row(new String[] {String.valueOf(k.kind()), o, k.name(), k.desc(), cmap.get(o), bk.name(), td},
                        Math.min(e.getValue().conf(), m.cm.get(o).conf())));
        }
        return rows;
    }

    /** Rows of remap S__X pushed through the X/Y match: an S__Y remap. H rows are copied (they describe S). */
    static List<AutomapMods.Row> compose(Path remap, AutomapMatcher m) throws IOException {
        AutomapMods.Remap x = readRemap(remap);
        Map<String, String> cmap = classMap(m);
        List<AutomapMods.Row> rows = new ArrayList<>();
        for (String[] h : x.h()) rows.add(new AutomapMods.Row(new String[] {"H", h[0], h[1]}, 1.0));
        x.cls().forEach((s, c) -> { if (cmap.containsKey(c)) rows.add(new AutomapMods.Row(new String[] {"C", s, cmap.get(c)}, m.cm.get(c).conf())); });
        for (Map.Entry<List<String>, String[]> e : x.mem().entrySet()) {
            List<String> k = e.getKey();
            String[] t = e.getValue();
            AutomapModel.Ref r = m.a.resolve(t[0], k.get(1).charAt(0), t[2], t[3]);
            if (r == null || !cmap.containsKey(t[0])) continue;
            AutomapMatcher.MM p = m.mm.get(r);
            if (p == null) continue;
            String td = translateDesc(t[3], cmap, m.a.classes.keySet());
            if (td == null) continue;
            rows.add(new AutomapMods.Row(new String[] {k.get(1), k.get(0), k.get(2), k.get(3), cmap.get(t[0]), p.b().key().name(), td},
                Math.min(p.conf(), m.cm.get(t[0]).conf())));
        }
        return rows;
    }

    // ---- packs ------------------------------------------------------------------------------------------------------
    /** A pack folder: its target, builds.json entries and {source key: remap file}. */
    record Pack(Path dir, String target, String targetSha, List<Map<String, Object>> builds, Map<String, Path> remaps) {
        static Pack read(Path dir) throws IOException {
            Map<String, Object> meta = Mods.Json.object(Mods.Json.parse(Files.readString(dir.resolve("map.json"))));
            Map<String, Object> b = Mods.Json.object(Mods.Json.parse(Files.readString(dir.resolve("builds.json"))));
            List<Map<String, Object>> builds = new ArrayList<>();
            for (Object o : Mods.Json.array(b.get("builds"))) builds.add(Mods.Json.object(o));
            Map<String, Path> remaps = new TreeMap<>();
            Path rd = dir.resolve("remap");
            if (Files.isDirectory(rd)) try (Stream<Path> s = Files.list(rd)) {
                for (Path p : s.toList()) {
                    String n = p.getFileName().toString();
                    if (n.endsWith(".tsv.gz") && n.contains("__")) remaps.put(n.substring(0, n.indexOf("__")), p);
                }
            }
            return new Pack(dir, (String) meta.get("target_build_key"), (String) meta.get("target_jar_sha256"), builds, remaps);
        }
    }

    static void writeGz(Path p, List<String[]> rows) throws IOException {
        try (OutputStream os = new GZIPOutputStream(Files.newOutputStream(p), 1 << 16);
             Writer w = new java.io.BufferedWriter(new java.io.OutputStreamWriter(os, StandardCharsets.UTF_8), 1 << 16)) {
            for (String[] r : rows) { w.write(String.join("\t", r)); w.write('\n'); }
        }
    }

    /** The remap file of one source in the pack folder: the rows at or above MIN_CONF. Returns its path relative to the pack. */
    static String writeRemap(Path dir, String src, String target, List<AutomapMods.Row> rows) throws IOException {
        Files.createDirectories(dir.resolve("remap"));
        String rel = "remap/" + src + "__" + target + ".tsv.gz";
        List<String[]> keep = new ArrayList<>();
        for (AutomapMods.Row r : rows) if (r.c() >= MIN_CONF) keep.add(r.r());
        writeGz(dir.resolve(rel), keep);
        return rel;
    }

    /** Finishes the pack in Patchbay's layout once its remap files are written: builds.json, then map.json with every file's SHA-256. */
    static void writePack(Path dir, String id, String target, String targetSha, List<Map<String, Object>> builds, List<String> remapFiles) throws IOException {
        Map<String, Object> sha = new LinkedHashMap<>();
        Map<String, Object> bj = new LinkedHashMap<>();
        bj.put("format_version", 2);
        bj.put("builds", builds);
        Files.writeString(dir.resolve("builds.json"), Mods.Json.write(bj));
        sha.put("builds.json", Mods.sha256(dir.resolve("builds.json")));
        for (String rel : new TreeSet<>(remapFiles)) sha.put(rel, Mods.sha256(dir.resolve(rel)));
        Map<String, Object> meta = new LinkedHashMap<>();
        meta.put("format", FORMAT);
        meta.put("id", id);
        meta.put("version", "0.0.0-auto");
        meta.put("target_build_key", target);
        meta.put("target_jar_sha256", targetSha);
        meta.put("file_sha256", sha);
        Files.writeString(dir.resolve("map.json"), Mods.Json.write(meta));
    }

    // ---- jar identity -----------------------------------------------------------------------------------------------
    static final String MAIN = "com/bitwig/flt/app/BitwigStudioMain.class";
    private static final Pattern START = Pattern.compile("Starting application version ([^\\x00-\\x1f]+?) revision ([0-9a-f]{40})");

    /** {version, revision, platform} read from a bitwig.jar (BitwigStudioMain's start-up log line), or null. */
    static Map<String, String> identify(Path jar) throws IOException {
        try (ZipFile z = new ZipFile(jar.toFile())) {
            ZipEntry e = z.getEntry(MAIN);
            if (e == null) return null;
            String text;
            try (InputStream s = z.getInputStream(e)) { text = new String(s.readAllBytes(), StandardCharsets.ISO_8859_1); }
            Matcher m = START.matcher(text);
            if (!m.find()) return null;
            String platform = null;
            String[][] prefixes = {{"com/bitwig/mac_windowing_system/", "macos"}, {"com/bitwig/win32_windowing_system/", "windows"}, {"com/bitwig/x11_windowing_system/", "linux"}};
            for (String[] p : prefixes) if (platform == null && z.stream().anyMatch(x -> x.getName().startsWith(p[0]))) platform = p[1];
            Map<String, String> out = new LinkedHashMap<>();
            out.put("version", new String(m.group(1).getBytes(StandardCharsets.ISO_8859_1), StandardCharsets.UTF_8));
            out.put("revision", m.group(2));
            if (platform != null) out.put("platform", platform);
            return out;
        }
    }

    /** The builds.json entry for a build (sha256 and revision of its jar). */
    static Map<String, Object> buildEntry(String key, String sha, String revision) {
        String plat = key.split("-")[0];
        Map<String, Object> e = new LinkedHashMap<>();
        e.put("build_key", key);
        e.put("bitwig_version", key.split("-", 2)[1]);
        e.put("platform", plat);
        e.put("architecture", plat.equals("macos") ? "universal" : "x64"); // macOS builds are universal
        e.put("bitwig_jar_sha256", sha);
        if (revision != null) e.put("bitwig_revision", revision);
        return e;
    }

    // ---- index ------------------------------------------------------------------------------------------------------
    /** Writes the index of a build's jar: what the matcher reads from it, so the build can be a source without its jar. */
    static void writeIndex(Path jar, String key, Path out) throws IOException {
        Map<String, String> header = new LinkedHashMap<>();
        header.put("build_key", key);
        header.put("bitwig_jar_sha256", Mods.sha256(jar));
        Map<String, String> id = identify(jar);
        if (id != null) header.put("bitwig_revision", id.get("revision"));
        Map<String, AutomapModel.ClassInfo> raw = AutomapModel.readJar(jar, true);
        try (OutputStream os = new GZIPOutputStream(Files.newOutputStream(out), 1 << 16)) { AutomapModel.writeIndex(raw, header, os); }
    }

    /** A build's model with its builds.json entry: from its jar, or from an index of it. */
    record Source(AutomapModel model, Map<String, Object> entry) { }

    static Source load(Path jarOrIndex, String key) throws IOException {
        if (jarOrIndex.getFileName().toString().endsWith(".jar")) {
            Map<String, String> id = identify(jarOrIndex);
            return new Source(AutomapModel.fromJar(jarOrIndex, key), buildEntry(key, Mods.sha256(jarOrIndex), id != null ? id.get("revision") : null));
        }
        Map<String, String> header = new LinkedHashMap<>();
        Map<String, AutomapModel.ClassInfo> raw;
        try (InputStream in = Files.newInputStream(jarOrIndex)) { raw = AutomapModel.readIndex(in, header); }
        if (!key.equals(header.get("build_key"))) throw new IOException("index " + jarOrIndex.getFileName() + " is for " + header.get("build_key") + ", not " + key);
        return new Source(AutomapModel.fromClasses(raw, key, true), buildEntry(key, header.get("bitwig_jar_sha256"), header.get("bitwig_revision")));
    }

    // ---- one step ---------------------------------------------------------------------------------------------------
    /**
     * Builds &lt;outRoot&gt;/&lt;yKey&gt;-auto1 from pack xPack (whose target build is x) for the jar yJar, checking every mod in modDirs.
     * x: the source build's model, from its jar or index. Returns the pack folder.
     */
    static Path step(Source x, Path xPack, String yKey, Path yJar, Path outRoot, List<Path> modDirs, Consumer<String> log) throws IOException {
        long t0 = System.nanoTime();
        Pack xp = Pack.read(xPack);
        String xKey = xp.target();
        AutomapModel a = x.model();
        Map<String, Object> xEntry = x.entry();
        log.accept("Reading " + yJar.getFileName() + "…");
        Map<String, String> yid = identify(yJar);
        AutomapModel b = AutomapModel.fromJar(yJar, yKey);
        log.accept("Matching " + xKey + " with " + yKey + "…");
        AutomapMatcher m = new AutomapMatcher(a, b, s -> { }).run(12);
        log.accept(String.format(java.util.Locale.ROOT, "Matched %d/%d classes, %d members", m.cm.size(), a.classes.size(), m.mm.size()));
        String id = yKey + "-auto1";
        Path dir = outRoot.resolve(id);
        Map<String, AutomapMods.Mod> mods = AutomapMods.findMods(modDirs);
        AutomapMods.Resolver res = null;
        List<String> files = new ArrayList<>();
        TreeSet<String> order = new TreeSet<>(xp.remaps().keySet());
        order.add(xKey);
        order.remove(yKey);
        // one source at a time: all sources' rows together take several GB
        for (String s : order) {
            log.accept("Checking the mods built for " + s + "…");
            Map<String, List<AutomapMods.Row>> rows = new LinkedHashMap<>();
            rows.put(s, s.equals(xKey) ? directRows(m) : compose(xp.remaps().get(s), m));
            Map<String, AutomapMods.Mod> forS = new LinkedHashMap<>();
            for (Map.Entry<String, AutomapMods.Mod> e : mods.entrySet()) {
                Map<String, Object> ba = AutomapMods.map(e.getValue().json().get("built_against"));
                if (!ba.isEmpty() && s.equals(AutomapMods.buildKey(ba))) forS.put(e.getKey(), e.getValue());
            }
            if (!forS.isEmpty() && res == null) res = new AutomapMods.Resolver(m);
            AutomapMods.checkMods(m, res, xKey, yKey, xp.remaps(), rows, forS, log);
            files.add(writeRemap(dir, s, yKey, rows.get(s)));
        }
        Map<String, Map<String, Object>> known = new LinkedHashMap<>();
        known.put(xKey, xEntry);
        Map<String, Object> yEntry = buildEntry(yKey, Mods.sha256(yJar), yid != null ? yid.get("revision") : null);
        known.put(yKey, yEntry);
        for (Map<String, Object> bb : xp.builds()) known.putIfAbsent(String.valueOf(bb.get("build_key")), bb);
        List<Map<String, Object>> builds = new ArrayList<>();
        TreeSet<String> srcs = new TreeSet<>(xp.remaps().keySet());
        srcs.add(xKey);
        for (String s : srcs) if (!s.equals(yKey) && known.containsKey(s)) builds.add(known.get(s));
        builds.add(yEntry);
        writePack(dir, id, yKey, String.valueOf(yEntry.get("bitwig_jar_sha256")), builds, files);
        log.accept(String.format(java.util.Locale.ROOT, "Map %s written in %.0f s", id, (System.nanoTime() - t0) / 1e9));
        return dir;
    }

    /**
     * For the map release and tests: --automap-index JAR KEY OUT (index of a build's jar);
     * --automap-step SOURCE(jar|index) SOURCE_PACK TARGET_KEY TARGET_JAR OUT_ROOT [MOD_DIR...] (one step, as the launcher does it).
     */
    // ---- in the launcher --------------------------------------------------------------------------------------------
    /** Our maps release: auto packs <key>-auto1.zip, indexes index-<key>.bin.gz of the builds official packs target, SHA256SUMS. */
    static final String RELEASE = "https://github.com/fatyzzz/fatyzzz-tools/releases/download/maps/";

    /**
     * The pack a map for this jar is built from: on its platform, the newest build at or below it (an official map
     * before ours), else the oldest above it. Null when Patchbay has no pack for that platform.
     */
    static Path sourcePack(Path root, Compat.JarId jar) {
        Path best = null;
        Compat.Target bt = null;
        try (Stream<Path> s = Files.list(root.resolve("maps"))) {
            for (Path dir : s.filter(Files::isDirectory).sorted().toList()) {
                Compat.Target t = Compat.readPack(dir);
                if (t == null || !t.platform().equalsIgnoreCase(jar.platform()) || jar.sha256().equalsIgnoreCase(t.jarSha())) continue;
                if (bt == null || better(t, bt, jar.version())) { best = dir; bt = t; }
            }
        } catch (IOException e) {
            return null;
        }
        return best;
    }

    private static boolean better(Compat.Target t, Compat.Target than, String version) {
        boolean below = PatchbayLauncher.compareVersions(t.bitwig(), version) <= 0, thanBelow = PatchbayLauncher.compareVersions(than.bitwig(), version) <= 0;
        if (below != thanBelow) return below;
        int c = PatchbayLauncher.compareVersions(t.bitwig(), than.bitwig());
        if (c != 0) return below ? c > 0 : c < 0;
        return !t.packId().matches(".*-auto\\d+") && than.packId().matches(".*-auto\\d+");
    }

    /**
     * The source build's code for a pack: the kept jar of that build (Platform.keepBitwigJar), else its index from the
     * cache or the maps release, checked against the pack's target jar hash. Throws when there is none.
     */
    static Path sourceCode(Compat.Target t, Consumer<String> log) throws IOException, InterruptedException {
        Path kept = Platform.keptJars().resolve(t.bitwig()).resolve("bitwig.jar");
        if (Files.isRegularFile(kept) && Mods.sha256(kept).equalsIgnoreCase(t.jarSha())) return kept;
        String name = "index-" + t.build().key() + ".bin.gz";
        Path cache = Platform.data().resolve("automap"), file = cache.resolve(name);
        if (Files.isRegularFile(file) && t.jarSha().equalsIgnoreCase(indexSha(file))) return file;
        Files.createDirectories(cache);
        Path sums = cache.resolve("SHA256SUMS.part"), part = cache.resolve(name + ".part");
        try {
            PatchbayLauncher.download(RELEASE + "SHA256SUMS", sums, null);
            String want = sumOf(sums, name);
            if (want == null) throw new IOException(PatchbayLauncher.t("There is no index of Bitwig ") + t.bitwig() + PatchbayLauncher.t(" to build the map from."));
            log.accept(PatchbayLauncher.t("Downloading the index of Bitwig ") + t.bitwig() + "…");
            PatchbayLauncher.download(RELEASE + name, part, null);
            if (!want.equalsIgnoreCase(Mods.sha256(part))) throw new IOException(PatchbayLauncher.t("The downloaded map is damaged (SHA-256 differs)."));
            if (!t.jarSha().equalsIgnoreCase(indexSha(part))) throw new IOException("index " + name + " is of another bitwig.jar");
            Files.move(part, file, java.nio.file.StandardCopyOption.REPLACE_EXISTING);
            return file;
        } finally {
            Files.deleteIfExists(sums);
            Files.deleteIfExists(part);
        }
    }

    /** The SHA-256 a SHA256SUMS file lists for a name, or null. */
    static String sumOf(Path sums, String name) throws IOException {
        for (String line : Files.readAllLines(sums)) {
            String[] f = line.trim().split("\\s+\\*?");
            if (f.length == 2 && f[1].equals(name)) return f[0];
        }
        return null;
    }

    private static String indexSha(Path index) {
        Map<String, String> header = new LinkedHashMap<>();
        try (InputStream in = Files.newInputStream(index)) { AutomapModel.readIndexHeader(in, header); }
        catch (IOException | RuntimeException e) { return null; }
        return header.get("bitwig_jar_sha256");
    }

    /**
     * Builds the map for the installed jar into root/maps/&lt;key&gt;-auto1, in a separate Java process (it needs up to
     * 3 GB of memory for a few minutes), reporting its lines to log. Returns the pack folder.
     */
    static Path buildFor(Path root, Path jarPath, Compat.JarId jar, Consumer<String> log) throws IOException, InterruptedException {
        Path src = sourcePack(root, jar);
        if (src == null) throw new IOException(PatchbayLauncher.t("Patchbay has no map for ") + Compat.platformName(jar.platform()) + PatchbayLauncher.t(" to build from."));
        Compat.Target t = Compat.readPack(src);
        Path code = sourceCode(t, log);
        Path out = Files.createTempDirectory(root.resolve("maps"), ".build-");
        try {
            String java = Path.of(System.getProperty("java.home"), "bin", Platform.WINDOWS ? "java.exe" : "java").toString();
            List<String> cmd = new ArrayList<>(List.of(java, "-Xmx3g", "-cp", System.getProperty("java.class.path"), "PatchbayLauncher",
                "--automap-step", code.toString(), src.toString(), jar.key(), jarPath.toString(), out.toString(), root.resolve("mods").toString()));
            Process p = new ProcessBuilder(cmd).redirectErrorStream(true).start();
            List<String> tail = new ArrayList<>();
            try (BufferedReader r = new BufferedReader(new InputStreamReader(p.getInputStream(), StandardCharsets.UTF_8))) {
                for (String line; (line = r.readLine()) != null; ) {
                    log.accept(line);
                    tail.add(line);
                    if (tail.size() > 20) tail.remove(0);
                }
            } finally {
                if (p.isAlive()) p.destroy();
            }
            if (p.waitFor() != 0) throw new IOException(PatchbayLauncher.t("Building the map failed: ") + String.join("\n", tail));
            Path made = out.resolve(jar.key() + "-auto1"), dest = root.resolve("maps").resolve(made.getFileName().toString());
            PatchbayLauncher.deleteTree(dest);
            Files.move(made, dest);
            return dest;
        } finally {
            PatchbayLauncher.deleteTree(out);
        }
    }

    static void cli(String[] a) throws IOException, InterruptedException {
        switch (a[0]) {
            case "--automap-get" -> { // ROOT JAR [build]: what "Get a map" does, without the mod check and the window
                Path root = Path.of(a[1]), jarPath = Path.of(a[2]);
                Compat.JarId jar = Compat.identify(jarPath);
                if (jar == null) throw new IOException("not a Bitwig jar: " + a[2]);
                long t0 = System.nanoTime();
                Path pack = a.length > 3 ? null : PatchbayLauncher.downloadMap(root, jar, System.out::println);
                System.out.println(pack != null ? "downloaded " + pack.getFileName() : "building");
                if (pack == null) pack = buildFor(root, jarPath, jar, System.out::println);
                Compat.Selected s = Compat.select(root, jar);
                System.out.printf(java.util.Locale.ROOT, "%s, chosen by %s, %.0f s%n", Compat.describe(jar, s), s == null ? "-" : s.chosenBy(), (System.nanoTime() - t0) / 1e9);
                if (s == null || !s.target().packId().equals(pack.getFileName().toString())) throw new IOException("Patchbay would not pick " + pack.getFileName());
            }
            case "--automap-index" -> writeIndex(Path.of(a[1]), a[2], Path.of(a[3]));
            case "--automap-identify" -> {
                Map<String, String> id = identify(Path.of(a[1]));
                if (id == null || !id.containsKey("platform")) throw new IOException("not a Bitwig jar: " + a[1]);
                System.out.println("key=" + id.get("platform") + "-" + id.get("version") + "\nrevision=" + id.get("revision"));
            }
            case "--automap-step" -> {
                Pack xp = Pack.read(Path.of(a[2]));
                List<Path> mods = new ArrayList<>();
                for (int i = 6; i < a.length; i++) mods.add(Path.of(a[i]));
                step(load(Path.of(a[1]), xp.target()), Path.of(a[2]), a[3], Path.of(a[4]), Path.of(a[5]), mods, System.out::println);
            }
            default -> throw new IllegalArgumentException("unknown " + a[0]);
        }
    }
}
