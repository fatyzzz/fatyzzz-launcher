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
        Path bitwigExe = Platform.WINDOWS ? Platform.windowsBitwigExe() : null;
        if (Platform.WINDOWS && bitwigExe == null) throw new IOException(PatchbayLauncher.t("Bitwig Studio.exe wasn't found."));
        clearOldChecks();
        Path tmp = Files.createTempDirectory("fatyzzz-check");
        try {
            Path loader = tmp.resolve("loader");
            Files.createDirectories(loader);
            try (Stream<Path> s = Files.list(root.resolve("loader"))) {
                for (Path p : s.toList()) if (!p.getFileName().toString().equals("mod-runtime")) copyTree(p, loader.resolve(p.getFileName().toString()));
            }
            cloneMaps(root.resolve("maps"), tmp.resolve("maps"));
            Files.createDirectories(tmp.resolve("state"));
            for (String f : List.of("BUILD-INFO.json", "RELEASE-MANIFEST.json"))
                if (Files.isRegularFile(root.resolve(f))) Files.copy(root.resolve(f), tmp.resolve(f));
            List<String> mods = withRequirements(root.resolve("mods"), ids);
            Path list = tmp.resolve("state").resolve("check-mods.txt");
            Files.writeString(list, String.join("\n", mods) + "\n");
            Path chosen = Platform.chosenBitwig();
            // Windows: BML's prepare-mod.cmd/.ps1 only find a Java and run its JavaPreparer; run that straight, no cmd quoting.
            // macOS and Linux: BML's own shell helpers find Bitwig's jar folder, as launch-bitwig does.
            ProcessBuilder pb = Platform.WINDOWS
                ? new ProcessBuilder(preparerCommand(Platform.windowsPreparerJava(bitwigExe), loader, Platform.windowsBitwigBin(bitwigExe), root.resolve("mods")))
                : new ProcessBuilder("/bin/sh", "-c",
                    ". \"$1/platform.sh\"; B=$(bml_bitwig_bin \"$(bml_real_path \"$(bml_bitwig_exe \"$3\")\")\"); exec sh \"$1/prepare-mod.sh\" \"$B\" \"$2\"",
                    "check", loader.toString(), root.resolve("mods").toString(), chosen == null ? "" : chosen.toString());
            pb.directory(tmp.toFile());
            Map<String, String> env = pb.environment();
            env.put("BML_MOD_SELECTION_ACTIVE", "1");
            Platform.ownJava(env);
            env.put("BML_ENABLED_MODS_FILE", list.toString());
            env.put("BML_ENABLED_MOD_IDS", String.join(",", mods));
            env.put("BML_TRACE_ENABLED", "0");
            env.remove("BML_SESSION_ROOT");
            env.remove("BML_SESSION_ID");
            Process p = pb.redirectErrorStream(true).start();
            // read on another thread so a hung preparer can be stopped, with whatever it started
            java.util.concurrent.CompletableFuture<String> read = java.util.concurrent.CompletableFuture.supplyAsync(() -> {
                try { return new String(p.getInputStream().readAllBytes(), StandardCharsets.UTF_8); }
                catch (IOException e) { return ""; }
            });
            if (!p.waitFor(CHECK_MINUTES, java.util.concurrent.TimeUnit.MINUTES)) {
                p.descendants().forEach(ProcessHandle::destroyForcibly);
                p.destroyForcibly().waitFor(10, java.util.concurrent.TimeUnit.SECONDS);
                throw new IOException(PatchbayLauncher.t("Checking the mods took over {n} minutes and was stopped.").replace("{n}", String.valueOf(CHECK_MINUTES)));
            }
            String out;
            try { out = read.get(10, java.util.concurrent.TimeUnit.SECONDS); } catch (Exception e) { out = ""; }
            int rc = p.exitValue();
            if (rc == 0) return new Check(Map.of(), null);
            Map<String, String> failing = failures(out);
            return new Check(failing, failing.isEmpty() ? out.strip() : null);
        } finally {
            deleteTemp(tmp);
        }
    }

    /** A preparation takes half a minute; one still going after this is hung. */
    static final int CHECK_MINUTES = 5;

    /**
     * BML's preparer for Windows: what prepare-mod.cmd and prepare-mod.ps1 run once they found a Java. Its output is
     * asked for in UTF-8, not the console's code page, so mod names read right; each path is one argument (spaces fine).
     */
    static List<String> preparerCommand(Path java, Path loader, Path bitwigBin, Path mods) {
        return List.of(java.toString(), "-Dstdout.encoding=UTF-8", "-Dstderr.encoding=UTF-8",
            "-cp", loader.resolve("app").resolve("bml-control.jar").toString(), "dev.bitwigre.bml.JavaPreparer",
            "--loader-root", loader.toString(), "--bitwig-bin", bitwigBin.toString(), "--mods-root", mods.toString());
    }

    /**
     * BML wants a real maps folder (it refuses a link to one). macOS and Linux: a copy-on-write clone, which costs no
     * space (APFS, Btrfs, XFS). Windows, or when that fails: a hard link per file (same disk; the preparer only reads
     * the maps), else a copy.
     */
    static void cloneMaps(Path from, Path to) throws IOException, InterruptedException {
        if (!Platform.WINDOWS) {
            try {
                Process cp = new ProcessBuilder(Platform.MAC ? List.of("cp", "-cR", from.toString(), to.toString())
                    : List.of("cp", "-R", "--reflink=auto", from.toString(), to.toString())).redirectErrorStream(true).redirectOutput(ProcessBuilder.Redirect.DISCARD).start();
                if (cp.waitFor() == 0) return;
            } catch (IOException noCp) { /* linked below */ }
            if (Files.exists(to)) deleteTree(to);
        }
        linkTree(from, to);
    }

    static void linkTree(Path from, Path to) throws IOException {
        try (Stream<Path> s = Files.walk(from)) {
            for (Path p : s.toList()) {
                Path t = to.resolve(from.relativize(p).toString());
                if (Files.isDirectory(p)) { Files.createDirectories(t); continue; }
                try { Files.createLink(t, p); }
                catch (IOException | UnsupportedOperationException other) { Files.copy(p, t, StandardCopyOption.COPY_ATTRIBUTES); } // another disk
            }
        }
    }

    /** Deletes the throwaway check folder (only ever one made by Files.createTempDirectory), trying again while Windows holds a file. */
    private static void deleteTemp(Path tmp) {
        if (!tmp.getFileName().toString().startsWith("fatyzzz-check")) return;
        for (int i = 0; i < 3; i++) {
            try { deleteTree(tmp); return; }
            catch (IOException held) { try { Thread.sleep(300); } catch (InterruptedException e) { Thread.currentThread().interrupt(); return; } }
        }
        // still held: clearOldChecks takes it next time
    }

    private static void deleteTree(Path dir) throws IOException {
        if (!Files.exists(dir, LinkOption.NOFOLLOW_LINKS)) return;
        try (Stream<Path> s = Files.walk(dir)) {
            for (Path p : s.sorted(Comparator.reverseOrder()).toList()) Files.deleteIfExists(p);
        }
    }

    /** Check folders an earlier check couldn't delete (a file held on Windows, the launcher quit midway), an hour old or more. */
    private static void clearOldChecks() {
        Path tmpDir = Path.of(System.getProperty("java.io.tmpdir"));
        long hourAgo = System.currentTimeMillis() - 3_600_000;
        try (Stream<Path> s = Files.list(tmpDir)) {
            for (Path p : s.toList())
                if (p.getFileName().toString().startsWith("fatyzzz-check") && Files.isDirectory(p, LinkOption.NOFOLLOW_LINKS)
                    && Files.getLastModifiedTime(p).toMillis() < hourAgo) deleteTemp(p);
        } catch (IOException ignored) { /* nothing to clear */ }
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

    /** Why Bitwig closed, from its log: one short line, and the log from there on for a bug report. */
    record Crash(String line, String details) { }

    private static final Pattern LOG_PREFIX = Pattern.compile("^\\[[^\\]]*\\]\\s*");

    /**
     * The line of Bitwig's log that says why it closed: "crashing" first, then "fatal", then the first exception; null
     * when none. A line ending in ":" takes the next one along (Bitwig puts the message there).
     */
    /** True when Bitwig's log ends with its normal shutdown line (the user quit it), so earlier errors didn't close it. */
    static boolean cleanExit(String log) {
        String t = log.strip();
        int last = t.lastIndexOf('\n');
        return t.substring(last + 1).contains("Application event loop has finished");
    }

    static Crash crash(String log) {
        String[] lines = log.split("\\R");
        int at = -1;
        for (String word : List.of("crashing", "fatal")) {
            for (int i = 0; i < lines.length && at < 0; i++) if (lines[i].toLowerCase(Locale.ROOT).contains(word)) at = i;
            if (at >= 0) break;
        }
        for (int i = 0; i < lines.length && at < 0; i++)
            if (lines[i].strip().matches("^(Caused by: )?[\\w$.]+(Exception|Error)(: .*)?$")) at = i;
        if (at < 0) return null;
        String line = LOG_PREFIX.matcher(lines[at].strip()).replaceFirst("");
        if (line.endsWith(":") && at + 1 < lines.length) line += " " + lines[at + 1].strip();
        if (line.length() > 200) line = line.substring(0, 200) + "…";
        String details = String.join("\n", Arrays.asList(lines).subList(at, Math.min(lines.length, at + 40)));
        return new Crash(line, details);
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
        Crash cr = crash("[2026-12-05 14:12:38.487 ramona-server error] Connection broken with client:\n\tjava.io.EOFException\n"
            + "[2026-12-05 14:12:39.001 gui-toolkit-core error] Application crashing due to exception:\n\tjava.nio.file.AccessDeniedException: /Users/u/.activation-12\n\tat x.Y.z(Y.java:1)\n");
        if (cr == null || !cr.line().equals("Application crashing due to exception: java.nio.file.AccessDeniedException: /Users/u/.activation-12") || !cr.details().contains("at x.Y.z"))
            throw new AssertionError("Doctor.crash: " + cr);
        Crash ex = crash("[t info] started\njava.lang.IllegalStateException: boom\n\tat a.B.c(B.java:2)\n");
        if (ex == null || !ex.line().equals("java.lang.IllegalStateException: boom")) throw new AssertionError("Doctor.crash exception: " + ex);
        if (crash("[t info] started\n[t info] Application event loop has finished\n") != null) throw new AssertionError("Doctor.crash on a clean log");
        if (!cleanExit("x\njava.lang.NoClassDefFoundError: pnB\n[t info] Application event loop has finished\n") || cleanExit("[t info] Application event loop has finished\njava.lang.Error: x\n"))
            throw new AssertionError("Doctor.cleanExit");
        // Windows output: CRLF line ends, and a closing line after the list
        Map<String, String> w = failures("Preparing 2 mods for Bitwig 6.1.10\r\nPREPARE_FAILED: Selected mods can't load:\r\n"
            + "  Flügel Tool (fluegel-tool) needs a newer map.\r\nRun Patchbay for details.\r\n  Not (a-mod) in the list.\r\n");
        if (!w.equals(Map.of("fluegel-tool", "Flügel Tool needs a newer map.")))
            throw new AssertionError("Doctor.failures on Windows output: " + w);
        List<String> cmd = preparerCommand(Path.of("C:\\Program Files\\Bitwig Studio\\jre\\bin\\java.exe"), Path.of("C:\\Temp\\fatyzzz-check1\\loader"),
            Path.of("C:\\Program Files\\Bitwig Studio\\bin"), Path.of("C:\\Users\\A B\\mods"));
        if (!cmd.get(0).endsWith("java.exe") || !cmd.contains("dev.bitwigre.bml.JavaPreparer") || !cmd.contains("-Dstdout.encoding=UTF-8")
            || !cmd.get(cmd.indexOf("--bitwig-bin") + 1).equals(Path.of("C:\\Program Files\\Bitwig Studio\\bin").toString())
            || !cmd.get(cmd.indexOf("--mods-root") + 1).equals(Path.of("C:\\Users\\A B\\mods").toString())
            || !cmd.get(cmd.indexOf("-cp") + 1).endsWith("bml-control.jar"))
            throw new AssertionError("Doctor.preparerCommand: " + cmd);
        try {
            Path from = Files.createTempDirectory("fatyzzz-check-maps");
            Files.createDirectories(from.resolve("maps").resolve("windows-6.1.10-auto1"));
            Files.writeString(from.resolve("maps").resolve("windows-6.1.10-auto1").resolve("pack.json"), "{}");
            cloneMaps(from.resolve("maps"), from.resolve("copy"));
            linkTree(from.resolve("maps"), from.resolve("linked")); // the Windows way
            for (String c : List.of("copy", "linked")) {
                Path got = from.resolve(c).resolve("windows-6.1.10-auto1").resolve("pack.json");
                if (!Files.isRegularFile(got, LinkOption.NOFOLLOW_LINKS) || Files.isSymbolicLink(from.resolve(c)) || !Files.readString(got).equals("{}"))
                    throw new AssertionError("Doctor.cloneMaps: " + c);
            }
            deleteTemp(from);
            if (Files.exists(from)) throw new AssertionError("Doctor.deleteTemp left " + from);
        } catch (IOException | InterruptedException e) { throw new AssertionError("Doctor.cloneMaps: " + e); }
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
