import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.function.Consumer;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;
import java.util.zip.GZIPInputStream;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;

/**
 * Maps for Bitwig builds Patchbay has none for, made by fatyzzz-tools automap (its Rust build, shipped next to
 * launcher.jar as automap / automap.exe). It matches the build of a pack Patchbay has with the user's bitwig.jar,
 * then checks every name the installed mods use; what is not clearly the same is left out, so Patchbay reports
 * that mod's piece missing instead of loading wrong code.
 */
final class Automap {
    private Automap() { }

    /** Our maps release: ready packs <key>-auto1_map.zip and SHA256SUMS. */
    static final String RELEASE = "https://github.com/fatyzzz/fatyzzz-tools/releases/download/maps/";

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

    // ---- source pack ------------------------------------------------------------------------------------------------
    /**
     * The pack a map for this jar is built from: an official one only (building from our own packs would stack their
     * errors step by step), on its platform, the newest build at or below it, else the oldest above it; a pack whose own
     * jar is kept (sha256 in keptShas) wins over any without, since automap then reads both builds' code instead of the
     * pack's names only. Null when there is no official pack.
     */
    static Path sourcePack(Path root, Compat.JarId jar, Set<String> keptShas) {
        Path best = null;
        Compat.Target bt = null;
        try (Stream<Path> s = Files.list(root.resolve("maps"))) {
            for (Path dir : s.filter(Files::isDirectory).sorted().toList()) {
                Compat.Target t = Compat.readPack(dir);
                if (t == null || ours(t) || !t.platform().equalsIgnoreCase(jar.platform()) || jar.sha256().equalsIgnoreCase(t.jarSha())
                        || t.build().key().equals(jar.key())) continue;
                boolean kept = t.jarSha() != null && keptShas.contains(t.jarSha().toLowerCase(java.util.Locale.ROOT));
                boolean btKept = bt != null && bt.jarSha() != null && keptShas.contains(bt.jarSha().toLowerCase(java.util.Locale.ROOT));
                if (bt == null || (kept && !btKept) || (kept == btKept && better(t, bt, jar.version()))) { best = dir; bt = t; }
            }
        } catch (IOException e) {
            return null;
        }
        return best;
    }

    /** {lowercase sha256: path} of the kept jars (Platform.keepBitwigJar). */
    static Map<String, Path> keptJars() {
        Map<String, Path> out = new LinkedHashMap<>();
        try (Stream<Path> s = Files.list(Platform.keptJars())) {
            for (Path dir : s.toList()) {
                Path jar = dir.resolve("bitwig.jar");
                if (Files.isRegularFile(jar)) out.put(Mods.sha256(jar).toLowerCase(java.util.Locale.ROOT), jar);
            }
        } catch (IOException ignored) { } // none kept
        return out;
    }

    private static boolean better(Compat.Target t, Compat.Target than, String version) {
        boolean below = PatchbayLauncher.compareVersions(t.bitwig(), version) <= 0, thanBelow = PatchbayLauncher.compareVersions(than.bitwig(), version) <= 0;
        if (below != thanBelow) return below;
        int c = PatchbayLauncher.compareVersions(t.bitwig(), than.bitwig());
        return below ? c > 0 : c < 0;
    }

    /** A pack automap made (…-auto1), not an official one. */
    static boolean ours(Compat.Target t) {
        return t.packId() != null && t.packId().matches(".*-auto\\d+");
    }

    /**
     * Removes our packs (…-autoN) for a build that also has an official pack in root/maps: the same target jar, or the
     * same platform and version with a patch number. Patchbay refuses two packs for one jar, and the official one is
     * the better map (a re-packed jar gets a copy of it, see alias). Also (jar not null) ours naming the installed jar
     * when an official pack is made for its build (Compat.byBuild), once the copy of that pack naming the jar is in
     * maps/: until then ours stays, so a failed copy leaves the jar a map. Returns the ids.
     */
    static List<String> dropSuperseded(Path root, Compat.JarId jar) {
        List<String> gone = new ArrayList<>();
        Map<Path, Compat.Target> all = new LinkedHashMap<>();
        if (root == null) return gone;
        try (Stream<Path> s = Files.list(root.resolve("maps"))) {
            for (Path dir : s.filter(Files::isDirectory).sorted().toList()) {
                Compat.Target t = Compat.readPack(dir);
                if (t != null) all.put(dir, t);
            }
        } catch (IOException | RuntimeException e) {
            return gone; // no maps folder
        }
        Compat.Target build = Compat.byBuild(root, jar);
        boolean officialBuild = build != null && !ours(build)
            && all.values().stream().anyMatch(o -> alias(o) && jar.sha256().equalsIgnoreCase(o.jarSha()));
        for (Map.Entry<Path, Compat.Target> e : all.entrySet()) {
            Compat.Target t = e.getValue();
            if (!ours(t)) continue;
            boolean official = all.values().stream().anyMatch(o -> !ours(o) && !alias(o) && o.platform().equalsIgnoreCase(t.platform())
                && ((o.jarSha() != null && o.jarSha().equalsIgnoreCase(t.jarSha()))
                    || (t.bitwig() != null && t.bitwig().equals(o.bitwig()) && t.bitwig().matches("\\d+\\.\\d+\\.\\d+"))));
            if (!official && !(officialBuild && jar.sha256().equalsIgnoreCase(t.jarSha()))) continue;
            try { PatchbayLauncher.deleteTree(e.getKey()); gone.add(t.packId()); }
            catch (IOException ignored) { } // in use or read-only: Patchbay reports the conflict itself
        }
        return gone;
    }

    /** chosen is ours (naming the jar) while an official pack is made for the jar's build: the copy of that (alias) is the better map. */
    static boolean superseded(Path root, Compat.JarId jar, Compat.Selected chosen) {
        if (chosen == null || !ours(chosen.target())) return false;
        Compat.Target b = Compat.byBuild(root, jar);
        return b != null && !ours(b);
    }

    // ---- revision alias ---------------------------------------------------------------------------------------------

    /** A pack the launcher made of another for a re-packed jar of the same build: id "&lt;original id&gt;-local". */
    static boolean alias(Compat.Target t) {
        return t.packId() != null && t.packId().endsWith("-local");
    }

    /**
     * Removes aliases that no longer fit: their original pack is gone or targets another build, another pack also names
     * their jar (Patchbay stops on two; ours doesn't count, dropSuperseded removes it), or (jar not null) they name
     * another jar than the installed one. Returns the ids.
     */
    static List<String> dropStaleAliases(Path root, Compat.JarId jar) {
        List<String> gone = new ArrayList<>();
        if (root == null) return gone;
        List<Compat.Target> all = Compat.packs(root);
        for (Compat.Target t : all) {
            if (!alias(t)) continue;
            String orig = t.packId().substring(0, t.packId().length() - "-local".length());
            boolean stale = all.stream().noneMatch(o -> o.packId().equals(orig) && o.build().key().equals(t.build().key()))
                || all.stream().anyMatch(o -> !o.packId().equals(t.packId()) && !ours(o) && o.jarSha() != null && o.jarSha().equalsIgnoreCase(t.jarSha()))
                || (jar != null && !jar.sha256().equalsIgnoreCase(t.jarSha()));
            if (!stale) continue;
            try { PatchbayLauncher.deleteTree(root.resolve("maps").resolve(t.packId())); gone.add(t.packId()); }
            catch (IOException ignored) { } // in use or read-only: Patchbay reports the conflict itself
        }
        return gone;
    }

    /**
     * Patchbay picks a pack by the jar's SHA-256 only, so a re-packed or patched bitwig.jar of a mapped build finds none.
     * This copies the build's pack (original, see Compat.byBuild) to maps/&lt;id&gt;-local naming this jar: the target jar
     * hash in map.json, and in builds.json the target build's entry (replaced, never added), with file_sha256 updated and
     * only the listed files, when the build's kept jar proves the classes alike (sameClasses). Else automap lays the pack
     * over the jar (overlay), checking every member the pack names; a plain copy only when automap can't run here and
     * the jar has every class the pack maps to. Checked as Patchbay checks a pack before it goes in; on any failure
     * maps/ is left as it was and this throws. Null only when original is no pack to copy.
     */
    static Path alias(Path root, Path original, Path jarPath, Compat.JarId jar) throws IOException, InterruptedException {
        Compat.Target t = Compat.readPack(original);
        if (t == null || alias(t)) return null;
        boolean fits = sameClasses(jarPath, original, t), kept = t.jarSha() != null && keptJars().containsKey(t.jarSha().toLowerCase(Locale.ROOT));
        if (!fits || !kept) {
            Path prog;
            try { prog = program(); } catch (IOException e) { if (!fits) throw e; prog = null; } // shortcut: names-only check without automap (Linux on Arm)
            if (prog != null) return overlay(root, t, prog, jarPath, jar, s -> { });
        }
        String id = t.packId() + "-local", sha = jar.sha256().toLowerCase(Locale.ROOT);
        Path maps = root.resolve("maps"), tmp = Files.createTempDirectory(maps, ".alias-"), dir = tmp.resolve(id);
        try {
            Map<String, Object> map = Mods.Json.object(Mods.Json.parse(Files.readString(original.resolve("map.json"))));
            Map<String, Object> builds = Mods.Json.object(Mods.Json.parse(Files.readString(original.resolve("builds.json"))));
            Map<String, Object> hashes = new LinkedHashMap<>(Mods.Json.object(map.get("file_sha256")));
            int targets = 0;
            for (Object o : Mods.Json.array(builds.get("builds"))) {
                Map<String, Object> b = Mods.Json.object(o);
                if (sha.equalsIgnoreCase(Mods.Json.text(b, "bitwig_jar_sha256"))) throw new IOException(id + ": builds.json already names this jar");
                if (t.build().key().equals(Mods.Json.text(b, "build_key"))) { b.put("bitwig_jar_sha256", sha); targets++; }
            }
            if (targets != 1) throw new IOException(id + ": builds.json has " + targets + " entries for " + t.build().key());
            Files.createDirectories(dir.resolve("remap"));
            for (String rel : hashes.keySet()) { // only the listed files: Patchbay refuses a remap without a checksum
                if (rel.equals("builds.json")) continue;
                Path from = original.resolve(rel).normalize(), to = dir.resolve(rel).normalize();
                if (!from.startsWith(original) || !to.startsWith(dir)) throw new IOException(id + ": unsafe path " + rel);
                Files.createDirectories(to.getParent());
                Files.copy(from, to);
            }
            Files.writeString(dir.resolve("builds.json"), Mods.Json.write(builds));
            hashes.put("builds.json", Mods.sha256(dir.resolve("builds.json")).toLowerCase(Locale.ROOT));
            map.put("id", id);
            map.put("target_jar_sha256", sha);
            map.put("file_sha256", hashes);
            Files.writeString(dir.resolve("map.json"), Mods.Json.write(map));
            String bad = invalidPack(dir);
            if (bad != null) throw new IOException(id + ": " + bad);
            Path dest = maps.resolve(id);
            PatchbayLauncher.deleteTree(dest);
            Files.move(dir, dest, StandardCopyOption.ATOMIC_MOVE);
            return dest;
        } catch (RuntimeException e) {
            throw new IOException(id + ": " + e.getMessage(), e);
        } finally {
            PatchbayLauncher.deleteTree(tmp);
        }
    }

    /**
     * The pack t laid over a re-packed jar of its build whose classes differ a little (automap build --source K --target K
     * --id &lt;id&gt;-local): every remap row whose target class or member is in the jar as it is (same name and
     * descriptor) is kept verbatim; only rows into the patched classes are matched again, and a row that can't be is
     * dropped alone, so only the mods using it can't load (Patchbay says which). No data beyond the pack and the jar;
     * a patched method body with the same signature goes unseen. Installed as maps/&lt;id&gt;-local like a copy.
     */
    static Path overlay(Path root, Compat.Target t, Path prog, Path jarPath, Compat.JarId jar, Consumer<String> log) throws IOException, InterruptedException {
        String id = t.packId() + "-local";
        Path kept = t.jarSha() == null ? null : keptJars().get(t.jarSha().toLowerCase(Locale.ROOT));
        Path out = Files.createTempDirectory(root.resolve("maps"), ".alias-");
        try {
            List<String> cmd = new ArrayList<>(List.of(prog.toString(), "build", "--maps", root.resolve("maps").toString(), "--jar", jarPath.toString(),
                "--target", t.build().key(), "--source", t.build().key(), "--id", id, "--out", out.toString()));
            if (Files.isDirectory(root.resolve("mods"))) cmd.addAll(List.of("--mods", root.resolve("mods").toString()));
            if (kept != null) cmd.addAll(List.of("--source-jar", kept.toString()));
            run(cmd, log);
            Path made = out.resolve(id), dest = root.resolve("maps").resolve(id);
            Compat.Target m = Compat.readPack(made);
            String bad = m == null || !jar.sha256().equalsIgnoreCase(m.jarSha()) ? "no pack for this jar" : invalidPack(made);
            if (bad != null) throw new IOException(PatchbayLauncher.t("Building the map failed: ") + id + ": " + bad);
            PatchbayLauncher.deleteTree(dest);
            PatchbayLauncher.moveFolder(made, dest);
            return dest;
        } finally {
            PatchbayLauncher.deleteTree(out);
        }
    }

    /**
     * Whether a jar has the classes of a pack's target build, so the pack's names fit it (the same revision alone doesn't
     * prove it: a patched jar names it too). With that build's kept jar: every class file's name, size and CRC-32 alike.
     * Without it: every class the pack maps to (the target side of a remap's class rows) is in the jar.
     */
    static boolean sameClasses(Path jarPath, Path pack, Compat.Target t) throws IOException {
        Path kept = t.jarSha() == null ? null : keptJars().get(t.jarSha().toLowerCase(Locale.ROOT));
        Map<String, Long> mine = classes(jarPath);
        if (kept != null) return mine.equals(classes(kept));
        Path remap;
        try (Stream<Path> s = Files.list(pack.resolve("remap"))) {
            remap = s.filter(p -> p.getFileName().toString().endsWith("__" + t.build().key() + ".tsv.gz")).sorted().findFirst().orElse(null);
        }
        if (remap == null) return false;
        int n = 0;
        try (BufferedReader r = new BufferedReader(new InputStreamReader(new GZIPInputStream(Files.newInputStream(remap)), StandardCharsets.UTF_8))) {
            for (String line; (line = r.readLine()) != null; ) {
                if (!line.startsWith("C\t")) continue;
                String[] f = line.split("\t");
                if (f.length < 3 || !mine.containsKey(f[2])) return false;
                n++;
            }
        }
        return n > 0;
    }

    /** {class name: size &lt;&lt; 32 | CRC-32} of a jar's class files, from its directory (nothing unpacked). */
    private static Map<String, Long> classes(Path jar) throws IOException {
        Map<String, Long> out = new HashMap<>();
        try (ZipFile z = new ZipFile(jar.toFile())) {
            z.stream().filter(e -> e.getName().endsWith(".class"))
                .forEach(e -> out.put(e.getName().substring(0, e.getName().length() - 6), e.getSize() << 32 | e.getCrc()));
        }
        return out;
    }

    /**
     * Why Patchbay would refuse this pack folder (stock MapPackCatalog.select, and JavaPreparer: one build in builds.json
     * names the target jar, and it is the target build), or null when it takes it. One refused pack stops every launch.
     */
    static String invalidPack(Path dir) {
        try {
            Path meta = dir.resolve("map.json");
            if (!regular(meta)) return "no map.json";
            if (Files.size(meta) > 65536) return "map.json over 64 KiB";
            Map<String, Object> m = Mods.Json.object(Mods.Json.parse(Files.readString(meta)));
            String format = String.valueOf(m.getOrDefault("format", "")), id = String.valueOf(m.getOrDefault("id", "")),
                version = String.valueOf(m.getOrDefault("version", "")), build = String.valueOf(m.getOrDefault("target_build_key", "")),
                sha = String.valueOf(m.getOrDefault("target_jar_sha256", ""));
            boolean v2 = "bml-map-pack-v2".equals(format);
            if (!(v2 || "bml-map-pack-v1".equals(format)) || !id.matches("[A-Za-z][A-Za-z0-9_.-]*") || !version.matches("[A-Za-z0-9][A-Za-z0-9_.-]*")
                    || !build.matches("[A-Za-z0-9][A-Za-z0-9_.-]*") || !sha.matches("[a-fA-F0-9]{64}") || !dir.getFileName().toString().equals(id))
                return "map.json format or identity";
            for (String name : v2 ? List.of("builds.json") : List.of("builds.json", "compatibility-v2.json"))
                if (!regular(dir.resolve(name))) return "no " + name;
            Path remap = dir.resolve("remap");
            if (!Files.isDirectory(remap, LinkOption.NOFOLLOW_LINKS)) return "no remap folder";
            if (!(m.get("file_sha256") instanceof Map<?, ?> hashes) || hashes.size() < (v2 ? 2 : 3)) return "no file checksums";
            for (Map.Entry<?, ?> e : hashes.entrySet()) {
                if (!(e.getKey() instanceof String rel) || !(e.getValue() instanceof String want) || !want.matches("[a-fA-F0-9]{64}")
                        || !rel.matches("(?:builds\\.json|compatibility-v2\\.json|remap/[A-Za-z0-9_.-]+__[A-Za-z0-9_.-]+\\.tsv\\.gz)"))
                    return "bad checksum entry " + e.getKey();
                Path f = dir.resolve(rel).normalize();
                if (!f.startsWith(dir) || !regular(f)) return "missing " + rel;
                if (!Mods.sha256(f).equalsIgnoreCase(want)) return "checksum of " + rel;
            }
            if (!hashes.containsKey("builds.json") || v2 == hashes.containsKey("compatibility-v2.json")) return "essential checksums";
            try (Stream<Path> s = Files.list(remap)) {
                for (Path f : s.toList()) {
                    String n = f.getFileName().toString();
                    boolean junk = n.startsWith(".") || n.equalsIgnoreCase("Thumbs.db") || n.equalsIgnoreCase("desktop.ini");
                    if (!(junk && regular(f)) && !hashes.containsKey("remap/" + n)) return "remap/" + n + " has no checksum";
                }
            }
            if (v2 && hashes.keySet().stream().noneMatch(k -> k.toString().startsWith("remap/"))) return "no remap listed";
            int named = 0;
            String key = null;
            for (Object o : Mods.Json.array(Mods.Json.object(Mods.Json.parse(Files.readString(dir.resolve("builds.json")))).get("builds"))) {
                Map<String, Object> b = Mods.Json.object(o);
                if (sha.equalsIgnoreCase(Mods.Json.text(b, "bitwig_jar_sha256"))) { named++; key = Mods.Json.text(b, "build_key"); }
            }
            if (named != 1) return "builds.json names the target jar " + named + " times";
            if (!build.equals(key)) return "builds.json names the target jar as " + key + ", not " + build;
            return null;
        } catch (IOException | RuntimeException e) {
            return "unreadable: " + e.getMessage();
        }
    }

    private static boolean regular(Path p) {
        return Files.isRegularFile(p, LinkOption.NOFOLLOW_LINKS);
    }


    /** The SHA-256 a SHA256SUMS file lists for a name, or null. */
    static String sumOf(Path sums, String name) throws IOException {
        for (String line : Files.readAllLines(sums)) {
            String[] f = line.trim().split("\\s+\\*?");
            if (f.length == 2 && f[1].equals(name)) return f[0];
        }
        return null;
    }

    // ---- the automap program ----------------------------------------------------------------------------------------
    static String exeName() { return Platform.WINDOWS ? "automap.exe" : "automap"; }

    /** The packages ship automap universal on macOS, x86-64 on Windows (Windows on Arm runs it emulated) and x86-64 only on Linux. */
    static boolean shippedRuns(String platform, String arch) {
        return !platform.equals("linux") || arch.equals("amd64") || arch.equals("x86_64");
    }

    /**
     * The automap program, copied out of the app into the launcher's data: a downloaded Mac app may run from a
     * read-only place with its files quarantined. -Dlauncher.automap names another one (for testing).
     */
    static Path program() throws IOException {
        String override = System.getProperty("launcher.automap");
        if (override != null) return Path.of(override);
        if (!shippedRuns(Platform.suffix(), System.getProperty("os.arch", "")))
            throw new IOException(PatchbayLauncher.t("The launcher can't build maps on this computer (its automap program is for x86-64 Linux), and no published map for your Bitwig could be downloaded."));
        Path shipped = null;
        for (String cp : System.getProperty("java.class.path", "").split(java.io.File.pathSeparator)) {
            Path p = Path.of(cp).toAbsolutePath().getParent();
            if (p != null && Files.isRegularFile(p.resolve(exeName()))) { shipped = p.resolve(exeName()); break; }
        }
        if (shipped == null) throw new IOException(PatchbayLauncher.t("The automap program is missing from the launcher. Please reinstall the launcher."));
        Path dir = Platform.data().resolve("automap"), copy = dir.resolve(exeName());
        if (!Files.isRegularFile(copy) || Files.size(copy) != Files.size(shipped) || Files.getLastModifiedTime(copy).compareTo(Files.getLastModifiedTime(shipped)) != 0) {
            Files.createDirectories(dir);
            Path part = dir.resolve(exeName() + ".part");
            Files.copy(shipped, part, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.COPY_ATTRIBUTES);
            Files.move(part, copy, StandardCopyOption.REPLACE_EXISTING);
        }
        copy.toFile().setExecutable(true);
        if (Platform.MAC) try { new ProcessBuilder("xattr", "-d", "com.apple.quarantine", copy.toString()).redirectErrorStream(true).start().waitFor(); }
        catch (InterruptedException e) { Thread.currentThread().interrupt(); }
        return copy;
    }

    /**
     * Builds the map for the installed jar into root/maps/&lt;key&gt;-auto1 with automap build, reporting its progress
     * lines ("60 % matched …") to log. Returns the pack folder and the build it came from (keptJar: from that build's code).
     */
    record Built(Path pack, String source, boolean keptJar) { }

    static Built buildFor(Path root, Path jarPath, Compat.JarId jar, Consumer<String> log) throws IOException, InterruptedException {
        Map<String, Path> keptJars = keptJars();
        Path src = sourcePack(root, jar, keptJars.keySet());
        if (src == null) throw new IOException(PatchbayLauncher.t("Patchbay has no map for ") + Compat.platformName(jar.platform()) + PatchbayLauncher.t(" to build from."));
        Compat.Target t = Compat.readPack(src);
        Path kept = t.jarSha() == null ? null : keptJars.get(t.jarSha().toLowerCase(java.util.Locale.ROOT));
        Path out = Files.createTempDirectory(root.resolve("maps"), ".build-");
        try {
            List<String> cmd = new ArrayList<>(List.of(program().toString(), "build", "--maps", root.resolve("maps").toString(),
                "--jar", jarPath.toString(), "--target", jar.key(), "--source", t.build().key(), "--out", out.toString()));
            if (Files.isDirectory(root.resolve("mods"))) cmd.addAll(List.of("--mods", root.resolve("mods").toString()));
            if (kept != null) cmd.addAll(List.of("--source-jar", kept.toString()));
            run(cmd, log);
            Path made = out.resolve(jar.key() + "-auto1"), dest = root.resolve("maps").resolve(made.getFileName().toString());
            Compat.Target m = Compat.readPack(made);
            if (m == null || !jar.sha256().equalsIgnoreCase(m.jarSha())) throw new IOException(PatchbayLauncher.t("Building the map failed: ") + "no pack for " + jar.key());
            PatchbayLauncher.deleteTree(dest);
            PatchbayLauncher.moveFolder(made, dest);
            return new Built(dest, t.bitwig(), kept != null);
        } finally {
            PatchbayLauncher.deleteTree(out);
        }
    }

    /** Runs automap, passing its progress lines ("60 % matched …") to log; throws with its error line when it fails. */
    private static void run(List<String> cmd, Consumer<String> log) throws IOException, InterruptedException {
        Path errors = Platform.data().resolve("logs").resolve("automap.log"); // a crash's own words, named in the error
        Files.createDirectories(errors.getParent());
        Process p = new ProcessBuilder(cmd).redirectError(errors.toFile()).start();
        String error = null;
        try (BufferedReader r = new BufferedReader(new InputStreamReader(p.getInputStream(), StandardCharsets.UTF_8))) {
            for (String line; (line = r.readLine()) != null; ) {
                Map<String, Object> m;
                try { m = Mods.Json.object(Mods.Json.parse(line)); } catch (RuntimeException e) { continue; } // not a progress line
                String msg = String.valueOf(m.get("msg"));
                if ("error".equals(m.get("stage"))) error = msg;
                else if (m.get("pct") instanceof Number n) log.accept(n.intValue() + " % " + msg);
            }
        } finally {
            if (p.isAlive()) p.destroy();
        }
        int code = p.waitFor();
        if (code != 0) throw new IOException(PatchbayLauncher.t("Building the map failed: ") + (error != null ? error : "automap exit code " + code + " (" + errors + ")"));
    }

    /** --automap-get ROOT JAR [build]: what "Get a map" does, without the mod check and the window. --automap-identify JAR. */
    static void cli(String[] a) throws IOException, InterruptedException {
        switch (a[0]) {
            case "--automap-get" -> {
                Path root = Path.of(a[1]), jarPath = Path.of(a[2]);
                Compat.JarId jar = Compat.identify(jarPath);
                if (jar == null) throw new IOException("not a Bitwig jar: " + a[2]);
                long t0 = System.nanoTime();
                System.out.println("superseded removed: " + dropSuperseded(root, jar));
                System.out.println("stale copies removed: " + dropStaleAliases(root, jar));
                Compat.Selected had = Compat.select(root, jar);
                Compat.Target same = had == null || superseded(root, jar, had) ? Compat.byBuild(root, jar) : null;
                Path pack = same == null ? null : alias(root, root.resolve("maps").resolve(same.packId()), jarPath, jar);
                if (pack != null) System.out.println("copied " + same.packId() + ", superseded removed: " + dropSuperseded(root, jar));
                else if (a.length <= 3) pack = PatchbayLauncher.downloadMap(root, jarPath, jar, System.out::println);
                System.out.println(pack != null ? "got " + pack.getFileName() : "building");
                if (pack == null) {
                    Built b = buildFor(root, jarPath, jar, System.out::println);
                    pack = b.pack();
                    System.out.println("built from " + b.source() + (b.keptJar() ? " with its kept jar" : " without its jar"));
                }
                Compat.Selected s = Compat.select(root, jar);
                System.out.printf(java.util.Locale.ROOT, "%s, chosen by %s, %.1f s%n", Compat.describe(jar, s), s == null ? "-" : s.chosenBy(), (System.nanoTime() - t0) / 1e9);
                if (s == null || !s.target().packId().equals(pack.getFileName().toString())) throw new IOException("Patchbay would not pick " + pack.getFileName());
            }
            case "--automap-identify" -> {
                Map<String, String> id = identify(Path.of(a[1]));
                if (id == null || !id.containsKey("platform")) throw new IOException("not a Bitwig jar: " + a[1]);
                System.out.println("key=" + id.get("platform") + "-" + id.get("version") + "\nrevision=" + id.get("revision"));
            }
            default -> throw new IllegalArgumentException("unknown " + a[0]);
        }
    }
}
