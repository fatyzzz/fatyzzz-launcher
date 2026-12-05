import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Consumer;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;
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
     * the better map. Returns the removed pack ids.
     */
    static List<String> dropSuperseded(Path root) {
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
        for (Map.Entry<Path, Compat.Target> e : all.entrySet()) {
            Compat.Target t = e.getValue();
            if (!ours(t)) continue;
            boolean official = all.values().stream().anyMatch(o -> !ours(o) && o.platform().equalsIgnoreCase(t.platform())
                && ((o.jarSha() != null && o.jarSha().equalsIgnoreCase(t.jarSha()))
                    || (t.bitwig() != null && t.bitwig().equals(o.bitwig()) && t.bitwig().matches("\\d+\\.\\d+\\.\\d+"))));
            if (!official) continue;
            try { PatchbayLauncher.deleteTree(e.getKey()); gone.add(t.packId()); }
            catch (IOException ignored) { } // in use or read-only: Patchbay reports the conflict itself
        }
        return gone;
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

    /** --automap-get ROOT JAR [build]: what "Get a map" does, without the mod check and the window. --automap-identify JAR. */
    static void cli(String[] a) throws IOException, InterruptedException {
        switch (a[0]) {
            case "--automap-get" -> {
                Path root = Path.of(a[1]), jarPath = Path.of(a[2]);
                Compat.JarId jar = Compat.identify(jarPath);
                if (jar == null) throw new IOException("not a Bitwig jar: " + a[2]);
                long t0 = System.nanoTime();
                Path pack = a.length > 3 ? null : PatchbayLauncher.downloadMap(root, jar, System.out::println);
                System.out.println(pack != null ? "downloaded " + pack.getFileName() : "building");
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
