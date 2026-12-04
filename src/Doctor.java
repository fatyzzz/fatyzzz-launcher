import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.util.*;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;

/**
 * Finds the mod behind a problem: BML's own check of the mods for the installed Bitwig (in a throwaway copy of the
 * loader, so the install and a running Bitwig are never touched), BML's "can't load" lines after a start, and the
 * mods whose code shows in the Java exceptions of Bitwig's log.
 */
final class Doctor {
    private Doctor() { }

    /** The given mods plus the mods they need, transitively, as far as they are on disk; sorted. */
    static List<String> withRequirements(Path modsDir, Collection<String> ids) {
        Set<String> have = new TreeSet<>(), onDisk = Mods.installed(modsDir).keySet();
        Deque<String> todo = new ArrayDeque<>(ids);
        while (!todo.isEmpty()) {
            String id = todo.poll();
            if (!onDisk.contains(id) || !have.add(id)) continue;
            Map<String, Object> manifest = Mods.readManifest(modsDir.resolve(id).resolve("mod.json"));
            if (manifest != null) for (Mods.Requirement r : Mods.requirements(manifest)) todo.add(r.id());
        }
        return new ArrayList<>(have);
    }

    // "  Arranger: Pin Track (pin-track) isn't available on Bitwig 6.1 (...). Untick Arranger: Pin Track."
    private static final Pattern CANT_LOAD = Pattern.compile("^\\s+(.+?) \\(([a-z0-9][a-z0-9._-]*)\\) (.+)$");

    /** BML's "Selected mods can't load" list in a preparation's output: mod ID to the reason in BML's words. */
    static Map<String, String> failures(String log) {
        Map<String, String> out = new LinkedHashMap<>();
        boolean inList = false;
        for (String line : log.split("\\R")) {
            if (line.startsWith("PREPARE_FAILED")) { inList = true; continue; }
            if (!inList) continue;
            Matcher m = CANT_LOAD.matcher(line);
            if (m.matches()) out.put(m.group(2), m.group(1) + " " + m.group(3));
            else if (!line.isBlank() && !Character.isWhitespace(line.charAt(0))) inList = false;
        }
        return out;
    }

    /** The result of a check: mods that can't load (ID to reason), or the whole output when BML failed some other way. */
    record Check(Map<String, String> failing, String otherError) {
        boolean ok() { return failing.isEmpty() && otherError == null; }
    }

    /**
     * Runs BML's preparation of the given mods (and what they need) for the installed Bitwig in a throwaway loader root
     * under the system's temp folder; the install, its prepared runtime and a running Bitwig stay as they are.
     */
    static Check check(Path root, Collection<String> ids) throws IOException, InterruptedException {
        if (Platform.WINDOWS) return new Check(Map.of(), PatchbayLauncher.t("Sprawdzanie modów działa na razie na macOS i Linuksie.", "Checking mods works on macOS and Linux for now."));
        Path tmp = Files.createTempDirectory("fatyzzz-check");
        try {
            Path loader = tmp.resolve("loader");
            Files.createDirectories(loader);
            try (Stream<Path> s = Files.list(root.resolve("loader"))) {
                for (Path p : s.toList()) if (!p.getFileName().toString().equals("mod-runtime")) copyTree(p, loader.resolve(p.getFileName().toString()));
            }
            // BML wants a real maps folder; a copy-on-write clone costs no space (APFS, Btrfs, XFS)
            Process cp = new ProcessBuilder(Platform.MAC ? List.of("cp", "-cR", root.resolve("maps").toString(), tmp.resolve("maps").toString())
                : List.of("cp", "-R", "--reflink=auto", root.resolve("maps").toString(), tmp.resolve("maps").toString())).redirectErrorStream(true).start();
            if (cp.waitFor() != 0) copyTree(root.resolve("maps"), tmp.resolve("maps"));
            Files.createDirectories(tmp.resolve("state"));
            for (String f : List.of("BUILD-INFO.json", "RELEASE-MANIFEST.json"))
                if (Files.isRegularFile(root.resolve(f))) Files.copy(root.resolve(f), tmp.resolve(f));
            List<String> mods = withRequirements(root.resolve("mods"), ids);
            Path list = tmp.resolve("state").resolve("check-mods.txt");
            Files.writeString(list, String.join("\n", mods) + "\n");
            Path chosen = Platform.chosenBitwig();
            // BML's own shell helpers find Bitwig's jar folder, as launch-bitwig does
            ProcessBuilder pb = new ProcessBuilder("/bin/sh", "-c",
                ". \"$1/platform.sh\"; B=$(bml_bitwig_bin \"$(bml_real_path \"$(bml_bitwig_exe \"$3\")\")\"); exec sh \"$1/prepare-mod.sh\" \"$B\" \"$2\"",
                "check", loader.toString(), root.resolve("mods").toString(), chosen == null ? "" : chosen.toString());
            Map<String, String> env = pb.environment();
            env.put("BML_MOD_SELECTION_ACTIVE", "1");
            env.put("BML_ENABLED_MODS_FILE", list.toString());
            env.put("BML_ENABLED_MOD_IDS", String.join(",", mods));
            env.put("BML_TRACE_ENABLED", "0");
            env.remove("BML_SESSION_ROOT");
            env.remove("BML_SESSION_ID");
            Process p = pb.redirectErrorStream(true).start();
            String out = new String(p.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
            int rc = p.waitFor();
            if (rc == 0) return new Check(Map.of(), null);
            Map<String, String> failing = failures(out);
            return new Check(failing, failing.isEmpty() ? out.strip() : null);
        } finally {
            deleteTemp(tmp);
        }
    }

    /** Deletes the throwaway check folder; only ever one made by Files.createTempDirectory. */
    private static void deleteTemp(Path tmp) {
        if (!tmp.getFileName().toString().startsWith("fatyzzz-check")) return;
        try (Stream<Path> s = Files.walk(tmp)) {
            for (Path p : s.sorted(Comparator.reverseOrder()).toList()) Files.deleteIfExists(p);
        } catch (IOException ignored) { /* the system clears its temp folder */ }
    }

    private static void copyTree(Path from, Path to) throws IOException {
        try (Stream<Path> s = Files.walk(from)) {
            for (Path p : s.toList()) {
                Path t = to.resolve(from.relativize(p).toString());
                if (Files.isDirectory(p)) Files.createDirectories(t);
                else Files.copy(p, t, StandardCopyOption.COPY_ATTRIBUTES);
            }
        }
    }

    /** Bitwig's own log: what it printed in its last run (exceptions included). */
    static Path bitwigLog() {
        String home = System.getProperty("user.home");
        if (Platform.MAC) return Path.of(home, "Library", "Logs", "Bitwig", "BitwigStudio.log");
        if (Platform.WINDOWS) {
            String local = System.getenv("LOCALAPPDATA");
            return Path.of(local != null ? local : home, "Bitwig Studio", "BitwigStudio.log");
        }
        return Path.of(home, ".BitwigStudio", "log", "BitwigStudio.log");
    }

    private static final Pattern FRAME = Pattern.compile("^\\s*at ([\\w$.]+)\\.[\\w$<>]+\\(");

    /**
     * The mods whose classes show in the Java stack traces of the log: mod ID to the first exception line above its
     * frame. A mod's classes are the ones in its helper.jar.
     */
    static Map<String, String> suspects(String log, Path modsDir, Collection<String> ids) {
        Map<String, String> owner = new HashMap<>();
        for (String id : ids) for (String cls : helperClasses(modsDir.resolve(id).resolve("helper.jar"))) owner.putIfAbsent(cls, id);
        Map<String, String> out = new LinkedHashMap<>();
        String exception = null;
        for (String line : log.split("\\R")) {
            String s = line.strip();
            Matcher m = FRAME.matcher(line);
            if (m.find()) {
                String id = owner.get(m.group(1).replace('.', '/'));
                if (id != null && exception != null) out.putIfAbsent(id, exception);
            } else if (s.matches("^(Caused by: )?[\\w$.]+(Exception|Error)(: .*)?$") || s.contains("Exception in thread")) {
                exception = s.length() > 200 ? s.substring(0, 200) + "…" : s;
            }
        }
        return out;
    }

    /** Class names (a/b/C, inner classes folded to their outer) in a mod's helper.jar. */
    static Set<String> helperClasses(Path jar) {
        Set<String> out = new HashSet<>();
        if (!Files.isRegularFile(jar)) return out;
        try (InputStream in = Files.newInputStream(jar); ZipInputStream z = new ZipInputStream(in)) {
            for (ZipEntry e; (e = z.getNextEntry()) != null; ) {
                String n = e.getName();
                if (!n.endsWith(".class")) continue;
                n = n.substring(0, n.length() - 6);
                out.add(n);
                int inner = n.indexOf('$');
                if (inner > 0) out.add(n.substring(0, inner));
            }
        } catch (IOException ignored) { /* an unreadable jar names no classes */ }
        return out;
    }

    /** Self-check of the parsers (run from --selftest). */
    static void selfTest() {
        Map<String, String> f = failures("PREPARE_FAILED: Selected mods can't load:\n"
            + "  Arranger: Pin Track (pin-track) isn't available on Bitwig 6.1 (made for 6.1.7). Untick Arranger: Pin Track.\n"
            + "  Slice (fatyzzz-slice) needs a newer map.\n");
        if (!f.keySet().equals(new LinkedHashSet<>(List.of("pin-track", "fatyzzz-slice"))) || !f.get("pin-track").startsWith("Arranger: Pin Track isn't available"))
            throw new AssertionError("Doctor.failures: " + f);
        if (!failures("PREPARE_OK mods=3\n").isEmpty()) throw new AssertionError("Doctor.failures on success");
        try {
            Path mods = Files.createTempDirectory("fatyzzz-check-test");
            Path jar = mods.resolve("slice").resolve("helper.jar");
            Files.createDirectories(jar.getParent());
            try (java.util.zip.ZipOutputStream z = new java.util.zip.ZipOutputStream(Files.newOutputStream(jar))) {
                z.putNextEntry(new ZipEntry("io/github/fatyzzz/slice/Slicer$1.class"));
                z.closeEntry();
            }
            String log = "[info] started\njava.lang.NullPointerException: x is null\n\tat com.bitwig.A.b(Unknown Source)\n"
                + "\tat io.github.fatyzzz.slice.Slicer.cut(Slicer.java:10)\n\tat io.github.other.Z.z(Z.java:1)\n";
            Map<String, String> s = suspects(log, mods, List.of("slice", "absent"));
            if (!s.equals(Map.of("slice", "java.lang.NullPointerException: x is null"))) throw new AssertionError("Doctor.suspects: " + s);
            deleteTemp(mods);
        } catch (IOException e) { throw new AssertionError("Doctor.suspects: " + e); }
    }
}
