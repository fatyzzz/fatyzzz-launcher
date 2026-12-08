import java.awt.*;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.util.*;
import java.util.List;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;

/**
 * Everything that differs between macOS, Windows and Linux: where files live, how Patchbay starts,
 * how to tell whether Bitwig runs, notifications, and pinning the launcher (Dock, Start menu or the
 * applications menu). -Dlauncher.os=mac|windows|linux overrides the system's own name (the offline
 * tests run every system's code paths that way).
 */
final class Platform {
    private Platform() { }

    private static final String OS = System.getProperty("launcher.os", System.getProperty("os.name", "")).toLowerCase(Locale.ROOT);
    static final boolean WINDOWS = OS.startsWith("windows");
    static final boolean MAC = OS.startsWith("mac") || OS.startsWith("darwin");
    /** Linux and other Unix-likes, which Patchbay's Linux build serves. */
    static final boolean LINUX = !WINDOWS && !MAC;

    /** The word in Patchbay's release and folder names: BML-<version>-<suffix>. */
    static String suffix() { return WINDOWS ? "windows" : LINUX ? "linux" : "macos"; }
    static String releasePattern() { return "BML-*-" + suffix() + ".zip"; }
    /** The file that marks a complete Patchbay folder. */
    static String startScript() { return WINDOWS ? "bml-ui.cmd" : "bml-ui.sh"; }

    private static Path localAppData() {
        String v = System.getenv("LOCALAPPDATA");
        return v != null && !v.isBlank() ? Path.of(v) : Path.of(System.getProperty("user.home"), "AppData", "Local");
    }

    /** An XDG base folder ($XDG_DATA_HOME, $XDG_CONFIG_HOME), else its default under the home folder. */
    private static Path xdg(String variable, String fallback) {
        String v = System.getenv(variable);
        return v != null && v.startsWith("/") ? Path.of(v) : Path.of(System.getProperty("user.home"), fallback);
    }

    /** The launcher's own folder. */
    // Still named PatchbayLauncher after the rename to fatyzzz Launcher, so existing installs keep their Patchbay versions, mods and settings.
    static Path data() {
        if (WINDOWS) return localAppData().resolve("PatchbayLauncher");
        if (LINUX) return xdg("XDG_DATA_HOME", ".local/share").resolve("PatchbayLauncher");
        return Path.of(System.getProperty("user.home"), "Library", "Application Support", "PatchbayLauncher");
    }

    /** Patchbay's per-user settings folder (its BmlPaths; on Linux $XDG_CONFIG_HOME/bml, as in its platform.sh). */
    static Path patchbaySettings() {
        if (WINDOWS) return localAppData().resolve("BML");
        if (LINUX) return xdg("XDG_CONFIG_HOME", ".config").resolve("bml");
        return Path.of(System.getProperty("user.home"), "Library", "Application Support", "BML");
    }

    // ---------- unpacking ----------

    /**
     * Unpacks a ZIP into an empty folder: the system's unzip on macOS and Linux (keeps the scripts
     * runnable), Java elsewhere (on macOS and Linux it then marks the .sh scripts runnable itself).
     */
    static void unzip(Path zip, Path into) throws IOException, InterruptedException {
        Path unzip = Files.isExecutable(Path.of("/usr/bin/unzip")) ? Path.of("/usr/bin/unzip") : Path.of("/bin/unzip");
        if (!WINDOWS && Files.isExecutable(unzip)) {
            int code = new ProcessBuilder(unzip.toString(), "-q", "-o", zip.toString(), "-d", into.toString())
                .redirectErrorStream(true).redirectOutput(ProcessBuilder.Redirect.DISCARD).start().waitFor();
            if (code != 0) throw new IOException(PatchbayLauncher.t("The archive is damaged (unzip: ") + code + ")");
            return;
        }
        Path root = into.toAbsolutePath().normalize();
        try (ZipFile z = new ZipFile(zip.toFile(), StandardCharsets.UTF_8)) {
            byte[] buf = new byte[1 << 16];
            for (Enumeration<? extends ZipEntry> all = z.entries(); all.hasMoreElements(); ) {
                ZipEntry e = all.nextElement();
                Path out = root.resolve(e.getName()).normalize();
                if (!out.startsWith(root)) throw new IOException("unsafe path in the ZIP (" + e.getName() + ")");
                if (e.isDirectory()) { Files.createDirectories(out); continue; }
                Files.createDirectories(out.getParent());
                try (InputStream in = z.getInputStream(e); var o = Files.newOutputStream(out)) {
                    for (int n; (n = in.read(buf)) != -1; ) o.write(buf, 0, n);
                }
                if (!WINDOWS && out.getFileName().toString().endsWith(".sh")) out.toFile().setExecutable(true, false);
            }
        } catch (java.util.zip.ZipException bad) {
            throw new IOException(PatchbayLauncher.t("The archive is damaged (unzip: ") + bad.getMessage() + ")");
        }
    }

    // ---------- starting Patchbay ----------

    /** Starts the Patchbay window of the install in root, its output appended to log. */
    static void startPatchbay(Path root, Path log) throws IOException {
        ProcessBuilder pb;
        if (WINDOWS) {
            // what bml-ui.cmd does, without a console window: the window's jar on a Java without a console
            Path java = windowsJava();
            if (java == null) throw new IOException(PatchbayLauncher.t("Bitwig Studio's Java wasn't found."));
            pb = new ProcessBuilder(java.toString(), "--enable-native-access=ALL-UNNAMED", "-Dbml.root=" + root,
                "-jar", root.resolve("loader").resolve("app").resolve("bml-control.jar").toString());
        } else {
            pb = new ProcessBuilder("/bin/sh", root.resolve("bml-ui.sh").toString());
        }
        pb.directory(root.toFile()).redirectErrorStream(true).redirectOutput(ProcessBuilder.Redirect.appendTo(log.toFile())).start();
    }

    /** Bitwig 6.2's bundled Java has no java.desktop, so BML's own search finds none; hand it the Java this launcher runs on. */
    static void ownJava(Map<String, String> env) {
        if (!WINDOWS && env.get("BML_JAVA") == null) env.put("BML_JAVA", Path.of(System.getProperty("java.home"), "bin", "java").toString());
    }

    /**
     * Starts Bitwig with the given mods the way Patchbay's own Start does, without Patchbay's window: the list goes to
     * state/launch-enabled-mods.txt and the BML_* variables, then launch-bitwig prepares the mods and starts Bitwig.
     */
    static Process startBitwig(Path root, List<String> modIds, Path log) throws IOException {
        Path list = root.resolve("state").resolve("launch-enabled-mods.txt");
        Files.createDirectories(list.getParent());
        Files.writeString(list, String.join("\n", modIds) + (modIds.isEmpty() ? "" : "\n"), StandardCharsets.UTF_8);
        List<String> cmd = new ArrayList<>(WINDOWS
            ? List.of("cmd.exe", "/c", root.resolve("launch-bitwig.cmd").toString())
            : List.of("/bin/sh", root.resolve("launch-bitwig.sh").toString()));
        Path bitwig = WINDOWS ? windowsBitwigExe() : chosenBitwig(); // Windows: also one from the installed programs list
        if (bitwig != null) cmd.add(bitwig.toString());
        ProcessBuilder pb = new ProcessBuilder(cmd);
        Map<String, String> env = pb.environment();
        env.put("BML_MOD_SELECTION_ACTIVE", "1");
        ownJava(env);
        env.put("BML_ENABLED_MODS_FILE", list.toString());
        env.put("BML_ENABLED_MOD_IDS", String.join(",", modIds));
        env.put("BML_TRACE_ENABLED", "0");
        env.put("BML_DEBUG_VERBOSE", "0");
        return pb.directory(root.toFile()).redirectErrorStream(true).redirectOutput(ProcessBuilder.Redirect.to(log.toFile())).start();
    }

    /**
     * Only BML's preparation of these mods for the chosen Bitwig, as launch-bitwig runs it before starting Bitwig, so that
     * the next start finds the prepared runtime up to date and reuses it.
     */
    static Process prepareMods(Path root, List<String> modIds, Path log) throws IOException {
        Path list = root.resolve("state").resolve("launch-enabled-mods.txt");
        Files.createDirectories(list.getParent());
        Files.writeString(list, String.join("\n", modIds) + (modIds.isEmpty() ? "" : "\n"), StandardCharsets.UTF_8);
        Path bitwig = chosenBitwig();
        Path exe = WINDOWS ? windowsBitwigExe() : null;
        if (WINDOWS && exe == null) throw new IOException(PatchbayLauncher.t("Bitwig Studio.exe wasn't found."));
        // launch-bitwig's own way to Bitwig's jar folder, so the cache key is the one the start computes
        ProcessBuilder pb = WINDOWS
            ? new ProcessBuilder(Doctor.preparerCommand(windowsPreparerJava(exe), root.resolve("loader"), windowsBitwigBin(exe), root.resolve("mods")))
            : new ProcessBuilder("/bin/sh", "-c",
            "ROOT=$(CDPATH= cd -- \"$1\" && pwd); . \"$ROOT/loader/platform.sh\"; E=$(bml_real_path \"$(bml_bitwig_exe \"$2\")\"); "
                + "exec sh \"$ROOT/loader/prepare-mod.sh\" \"$(bml_bitwig_bin \"$E\")\" \"$ROOT/mods\"",
            "prepare", root.toString(), bitwig == null ? "" : bitwig.toString());
        Map<String, String> env = pb.environment();
        env.put("BML_MOD_SELECTION_ACTIVE", "1");
        ownJava(env);
        env.put("BML_ENABLED_MODS_FILE", list.toString());
        env.put("BML_ENABLED_MOD_IDS", String.join(",", modIds));
        env.put("BML_TRACE_ENABLED", "0");
        env.put("BML_DEBUG_VERBOSE", "0");
        return pb.directory(root.toFile()).redirectErrorStream(true).redirectOutput(ProcessBuilder.Redirect.to(log.toFile())).start();
    }

    /** Bitwig on its own, no mods: the app itself. */
    static void startPlainBitwig() throws IOException {
        Path chosen = chosenBitwig();
        if (MAC) new ProcessBuilder("open", "-a", chosen != null && chosen.toString().contains(".app/")
            ? chosen.toString().substring(0, chosen.toString().indexOf(".app/") + 4) : "Bitwig Studio").start();
        else if (WINDOWS) { Path exe = windowsBitwigExe(); if (exe == null) throw new IOException(PatchbayLauncher.t("Bitwig Studio.exe wasn't found.")); new ProcessBuilder(exe.toString()).start(); }
        else new ProcessBuilder(chosen != null ? chosen.toString() : "bitwig-studio").start();
    }

    /** Asks Bitwig to quit (it asks to save what is unsaved); true once it has gone, false after timeoutSeconds. */
    static boolean quitBitwig(int timeoutSeconds) throws InterruptedException {
        if (!bitwigRunning()) return true;
        try {
            if (MAC) {
                Process ask = new ProcessBuilder("osascript", "-e", "tell application \"Bitwig Studio\" to quit").redirectErrorStream(true).start();
                String said = new String(ask.getInputStream().readAllBytes(), java.nio.charset.StandardCharsets.UTF_8);
                if (ask.waitFor() != 0 && said.contains("-128")) return false; // Cancel in Bitwig's save dialog
            }
            else if (WINDOWS) new ProcessBuilder("taskkill", "/IM", "Bitwig Studio.exe").start().waitFor(); // no /F: a polite close
            else ProcessHandle.allProcesses().filter(ph -> ph.info().commandLine().orElse("").contains("com.bitwig.flt.app.BitwigStudioMain"))
                .forEach(ProcessHandle::destroy);
        } catch (IOException e) { return false; }
        for (int i = 0; i < timeoutSeconds * 2; i++) {
            if (!bitwigRunning()) return true;
            Thread.sleep(500);
        }
        return false;
    }

    /** javaw.exe: the one running the launcher (Bitwig's), else Bitwig's in its usual place, else JAVA_HOME's. */
    static Path windowsJava() {
        List<Path> tries = new ArrayList<>();
        tries.add(Path.of(System.getProperty("java.home"), "bin", "javaw.exe"));
        Path bitwig = windowsBitwigExe();
        if (bitwig != null) tries.add(bitwig.getParent().resolve("jre").resolve("bin").resolve("javaw.exe"));
        String home = System.getenv("JAVA_HOME");
        if (home != null) tries.add(Path.of(home, "bin", "javaw.exe"));
        for (Path p : tries) if (Files.isRegularFile(p)) return p;
        return null;
    }

    /** Bitwig's jar folder beside Bitwig Studio.exe, as launch-bitwig.cmd works it out (the preparer's cache knows it by it). */
    static Path windowsBitwigBin(Path bitwigExe) { return bitwigExe.toAbsolutePath().getParent().resolve("bin"); }

    /**
     * The Java BML's Windows preparer runs on, in find-java.cmd's order: BML_JAVA, the runtime of the Bitwig prepared for
     * (when its release file lists java.desktop), JAVA_HOME; then the launcher's own.
     */
    static Path windowsPreparerJava(Path bitwigExe) throws IOException {
        String set = System.getenv("BML_JAVA");
        if (set != null && Files.isRegularFile(Path.of(set))) return Path.of(set);
        Path jre = bitwigExe.toAbsolutePath().getParent().resolve("jre");
        try {
            if (Files.isRegularFile(jre.resolve("bin").resolve("java.exe")) && Files.readString(jre.resolve("release")).contains("java.desktop"))
                return jre.resolve("bin").resolve("java.exe");
        } catch (IOException noRelease) { /* the next one */ }
        String home = System.getenv("JAVA_HOME");
        if (home != null && Files.isRegularFile(Path.of(home, "bin", "java.exe"))) return Path.of(home, "bin", "java.exe");
        Path own = Path.of(System.getProperty("java.home"), "bin", "java.exe");
        if (Files.isRegularFile(own)) return own;
        throw new IOException(PatchbayLauncher.t("Bitwig Studio's Java wasn't found."));
    }

    /**
     * The Bitwig executable chosen in Patchbay's settings (bitwig.executable in bml.properties), else the one chosen in
     * the launcher (settings.properties, bitwig); null when neither exists.
     */
    static Path chosenBitwig() {
        Properties p = new Properties();
        try (InputStream in = Files.newInputStream(Devices.patchbaySettings().resolve("bml.properties"))) {
            p.load(in);
        } catch (IOException | RuntimeException e) { /* none chosen in Patchbay */ }
        for (String chosen : new String[] { p.getProperty("bitwig.executable"), I18n.setting("bitwig") }) {
            try {
                if (chosen != null && !chosen.isBlank() && Files.exists(Path.of(chosen.strip()))) return Path.of(chosen.strip());
            } catch (RuntimeException badPath) { /* the next one */ }
        }
        return null;
    }

    /** Bitwig Studio.exe found the last time, so the registry isn't asked on every look. */
    private static volatile Path foundExe;

    /**
     * Bitwig Studio.exe: the one chosen (Patchbay's settings, the launcher's), else the newest in Windows' list of
     * installed programs, else %ProgramFiles%\Bitwig Studio; null when none (the user is then asked to select it).
     */
    static Path windowsBitwigExe() {
        Path chosen = chosenBitwig();
        if (chosen != null && Files.isRegularFile(chosen)) return chosen;
        Path found = foundExe;
        if (found != null && Files.isRegularFile(found)) return found;
        List<Path> tries = new ArrayList<>();
        for (String key : UNINSTALL_KEYS) {
            try { tries.addAll(registryBitwigs(run("reg", "query", key, "/s"))); } catch (IOException | InterruptedException | RuntimeException absent) { /* the next one */ }
        }
        String pf = System.getenv("ProgramFiles");
        if (pf != null && !pf.isBlank()) tries.add(Path.of(pf, "Bitwig Studio", "Bitwig Studio.exe"));
        for (Path p : tries) {
            try { if (Files.isRegularFile(p)) return foundExe = p; } catch (RuntimeException badPath) { /* the next one */ }
        }
        return null;
    }

    /** Windows' lists of installed programs: the machine's and the user's, 64-bit and 32-bit views. */
    static final List<String> UNINSTALL_KEYS = List.of(
        "HKLM\\SOFTWARE\\Microsoft\\Windows\\CurrentVersion\\Uninstall",
        "HKLM\\SOFTWARE\\WOW6432Node\\Microsoft\\Windows\\CurrentVersion\\Uninstall",
        "HKCU\\SOFTWARE\\Microsoft\\Windows\\CurrentVersion\\Uninstall",
        "HKCU\\SOFTWARE\\WOW6432Node\\Microsoft\\Windows\\CurrentVersion\\Uninstall");

    /**
     * The Bitwig Studio.exe of every entry in `reg query <Uninstall key> /s` output whose DisplayName starts with
     * "Bitwig Studio", newest DisplayVersion first: InstallLocation's, else the folder of DisplayIcon, else of
     * UninstallString (when it names a file there, not MsiExec).
     */
    static List<Path> registryBitwigs(String regOutput) { return new ArrayList<>(registryBitwigVersions(regOutput).keySet()); }

    /** registryBitwigs with each one's DisplayVersion ("" when none), in the same order. */
    static LinkedHashMap<Path, String> registryBitwigVersions(String regOutput) {
        record Entry(String version, Path exe) { }
        List<Entry> found = new ArrayList<>();
        Map<String, String> values = new HashMap<>();
        List<String> lines = new ArrayList<>(regOutput.lines().toList());
        lines.add("HKEY_END");
        for (String line : lines) {
            if (line.startsWith("HKEY_")) {
                String name = values.getOrDefault("DisplayName", "");
                if (name.regionMatches(true, 0, "Bitwig Studio", 0, 13)) {
                    Path exe = null;
                    String loc = unquote(values.getOrDefault("InstallLocation", ""));
                    if (!loc.isBlank()) exe = winPath(loc).resolve("Bitwig Studio.exe");
                    for (String from : new String[] { "DisplayIcon", "UninstallString" }) {
                        String v = unquote(values.getOrDefault(from, "").replaceAll(",\\s*-?\\d+\\s*$", ""));
                        if (exe != null || !v.matches("(?i)^[a-z]:\\\\.*\\.exe$") || v.toLowerCase(Locale.ROOT).contains("msiexec")) continue;
                        exe = winPath(v).resolveSibling("Bitwig Studio.exe");
                    }
                    if (exe != null) found.add(new Entry(values.getOrDefault("DisplayVersion", ""), exe));
                }
                values.clear();
                continue;
            }
            java.util.regex.Matcher m = java.util.regex.Pattern.compile("^\\s+(\\S.*?)\\s{2,}REG_(?:SZ|EXPAND_SZ)\\s{2,}(.*)$").matcher(line);
            if (m.matches()) values.put(m.group(1), m.group(2).strip());
        }
        found.sort((a, b) -> PatchbayLauncher.compareVersions(b.version(), a.version()));
        LinkedHashMap<Path, String> out = new LinkedHashMap<>();
        for (Entry e : found) out.putIfAbsent(e.exe(), e.version());
        return out;
    }

    /** A Bitwig found on this computer: its executable (the form chooseBitwig keeps) and its version as Bitwig names it. */
    record Installed(Path exe, String version) { }

    /**
     * Every Bitwig Studio on this computer, newest first, so the user can pick which one the mods run with. macOS: the
     * "Bitwig Studio*.app" in /Applications, ~/Applications and one folder down (a beta is often kept beside the release
     * that way); Windows: the installed programs list; Linux: /opt/bitwig-studio*. The chosen one is always in.
     */
    static List<Installed> installedBitwigs() {
        List<Installed> out = new ArrayList<>();
        if (WINDOWS) {
            Map<Path, String> found = new LinkedHashMap<>();
            for (String key : UNINSTALL_KEYS) {
                try { registryBitwigVersions(run("reg", "query", key, "/s")).forEach(found::putIfAbsent); } catch (IOException | InterruptedException | RuntimeException absent) { /* the next one */ }
            }
            found.forEach((exe, v) -> { if (Files.isRegularFile(exe)) out.add(new Installed(exe, v)); });
        } else if (MAC) {
            for (String top : new String[] { "/Applications", System.getProperty("user.home") + "/Applications" }) {
                List<Path> apps = new ArrayList<>();
                try (var s = Files.list(Path.of(top))) {
                    for (Path p : (Iterable<Path>) s::iterator) {
                        String n = p.getFileName().toString();
                        if (n.startsWith("Bitwig Studio") && n.endsWith(".app")) apps.add(p);
                        else if (!n.endsWith(".app") && Files.isDirectory(p)) try (var in = Files.list(p)) {
                            in.filter(q -> q.getFileName().toString().startsWith("Bitwig Studio") && q.getFileName().toString().endsWith(".app")).forEach(apps::add);
                        } catch (IOException | RuntimeException unreadable) { /* the next one */ }
                    }
                } catch (IOException | RuntimeException none) { continue; }
                for (Path app : apps) {
                    Path exe = bitwigOfChoice("macos", app);
                    if (exe != null) out.add(new Installed(exe, macVersion(app)));
                }
            }
        } else {
            try (var s = Files.newDirectoryStream(Path.of("/opt"), "bitwig-studio*")) {
                for (Path dir : s) { Path exe = bitwigOfChoice("linux", dir); if (exe != null) out.add(new Installed(exe, dir.getFileName().toString())); }
            } catch (IOException | RuntimeException none) { /* none there */ }
        }
        Path chosen = chosenBitwig();
        if (chosen != null && out.stream().noneMatch(i -> i.exe().equals(chosen)))
            out.add(0, new Installed(chosen, MAC ? macVersion(appOf(chosen)) : chosen.getParent().getFileName().toString()));
        out.sort((a, b) -> PatchbayLauncher.compareVersions(String.valueOf(b.version()), String.valueOf(a.version())));
        return out;
    }

    /** The .app a macOS Bitwig executable is in, or null. */
    private static Path appOf(Path exe) {
        for (Path p = exe; p != null; p = p.getParent()) if (p.getFileName() != null && p.getFileName().toString().endsWith(".app")) return p;
        return null;
    }

    /** A Bitwig .app's own version ("6.1.10", "6.2 Beta 1"), or null. */
    private static String macVersion(Path app) {
        if (app == null) return null;
        try { return run("/usr/bin/plutil", "-extract", "CFBundleShortVersionString", "raw", app.resolve("Contents/Info.plist").toString()).strip(); }
        catch (IOException | InterruptedException e) { return null; }
    }

    private static String unquote(String s) {
        s = s.strip();
        return s.startsWith("\"") ? s.substring(1, Math.max(1, s.indexOf('"', 1))) : s;
    }

    /** A Windows path as a Path on any system (the tests run on macOS too). */
    private static Path winPath(String s) { return WINDOWS ? Path.of(s) : Path.of(s.replace('\\', '/')); }

    /**
     * The executable for a Bitwig the user picked (platform "windows": Bitwig Studio.exe or its folder; "macos": the
     * .app; "linux": the bitwig-studio folder or binary), in the form Patchbay keeps; null when its bitwig.jar isn't there.
     */
    static Path bitwigOfChoice(String platform, Path picked) {
        if (picked == null) return null;
        Path exe = picked.toAbsolutePath().normalize();
        if (platform.equals("macos")) {
            for (Path p = exe; p != null; p = p.getParent())
                if (p.getFileName() != null && p.getFileName().toString().endsWith(".app")) { exe = p.resolve("Contents/MacOS/BitwigStudio"); break; }
            return exe.getParent() != null && Files.isRegularFile(exe.getParent().resolveSibling("Java").resolve("bitwig.jar")) ? exe : null;
        }
        if (Files.isDirectory(exe)) exe = exe.resolve(platform.equals("windows") ? "Bitwig Studio.exe" : "bitwig-studio");
        return Files.isRegularFile(exe) && Files.isRegularFile(exe.resolveSibling("bin").resolve("bitwig.jar")) ? exe : null;
    }

    /**
     * Remembers the user's Bitwig: bitwig.executable in Patchbay's bml.properties (as Patchbay's own Browse does, so
     * Patchbay starts the same one) and the launcher's own setting.
     */
    static void chooseBitwig(Path exe) throws IOException {
        Path file = Devices.patchbaySettings().resolve("bml.properties");
        Properties p = new Properties();
        if (Files.isRegularFile(file)) try (java.io.Reader r = Files.newBufferedReader(file, StandardCharsets.UTF_8)) { p.load(r); }
        p.setProperty("bitwig.executable", exe.toAbsolutePath().normalize().toString());
        Files.createDirectories(file.getParent());
        try (java.io.Writer w = Files.newBufferedWriter(file, StandardCharsets.UTF_8)) { p.store(w, "BML configuration"); }
        I18n.remember("bitwig", exe.toAbsolutePath().normalize().toString());
        foundExe = null;
    }

    /** The Bitwig the launcher uses now (its executable), or null when none was found. */
    static Path currentBitwig() {
        if (WINDOWS) return windowsBitwigExe();
        Path chosen = chosenBitwig();
        if (chosen != null) return chosen;
        Path jar = bitwigJar();
        if (jar == null) return null;
        return MAC ? jar.getParent().resolveSibling("MacOS").resolve("BitwigStudio") : jar.getParent().resolveSibling("bitwig-studio");
    }

    // ---------- processes ----------

    private static String run(String... cmd) throws IOException, InterruptedException {
        Process p = new ProcessBuilder(cmd).redirectErrorStream(true).start();
        String out = new String(p.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
        if (p.waitFor() != 0) throw new IOException(out.strip());
        return out;
    }

    private static boolean pgrep(String... args) {
        try {
            List<String> cmd = new ArrayList<>(List.of(Files.isExecutable(Path.of("/usr/bin/pgrep")) ? "/usr/bin/pgrep" : "pgrep"));
            cmd.addAll(List.of(args));
            return new ProcessBuilder(cmd).redirectErrorStream(true).redirectOutput(ProcessBuilder.Redirect.DISCARD).start().waitFor() == 0;
        } catch (IOException | InterruptedException e) { return false; }
    }

    /** Windows: the processes Patchbay itself looks for (BitwigStudioApp.exe, Bitwig Studio.exe). */
    static boolean bitwigRunning() {
        if (MAC) return pgrep("-x", "BitwigStudio");
        if (LINUX) {
            // as Patchbay's platform.sh: this user's JVM whose command line names Bitwig's main class
            String me = System.getProperty("user.name");
            return ProcessHandle.allProcesses().anyMatch(ph -> me.equals(ph.info().user().orElse(""))
                && ph.info().commandLine().orElse("").contains("com.bitwig.flt.app.BitwigStudioMain"));
        }
        return ProcessHandle.allProcesses().anyMatch(ph -> {
            String cmd = ph.info().command().orElse("").replace('\\', '/').toLowerCase(Locale.ROOT);
            return cmd.endsWith("/bitwigstudioapp.exe") || cmd.endsWith("/bitwig studio.exe");
        });
    }

    static final String PATCHBAY_WINDOW = "-jar .*bml-control\\.jar";

    static boolean patchbayWindow(String commandLine) { return java.util.regex.Pattern.compile(PATCHBAY_WINDOW).matcher(commandLine).find(); }

    /** Windows hides other processes' arguments from Java, so the Java processes are asked through PowerShell. */
    static boolean patchbayRunning() {
        // the window runs as "-jar …/bml-control.jar" (bml-ui.sh); BML's preparer uses the same jar with -cp: not a window
        if (MAC) return pgrep("-u", System.getProperty("user.name"), "-f", "--", PATCHBAY_WINDOW);
        if (LINUX) {
            String me = System.getProperty("user.name");
            return ProcessHandle.allProcesses().anyMatch(ph -> me.equals(ph.info().user().orElse(""))
                && patchbayWindow(ph.info().commandLine().orElse("")));
        }
        try {
            String out = run("powershell.exe", "-NoProfile", "-NonInteractive", "-Command",
                "@(Get-CimInstance Win32_Process -Filter \"Name='javaw.exe' OR Name='java.exe'\" | "
                    + "Where-Object { $_.CommandLine -like '*bml-control.jar*' }).CommandLine");
            // the launcher's own check runs the preparer from the same jar: only the window counts
            return out.lines().anyMatch(Platform::patchbayWindow);
        } catch (IOException | InterruptedException e) {
            return false;
        }
    }

    // ---------- Bitwig's version ----------

    static String bitwigVersion() {
        String preview = System.getProperty("launcher.bitwig"); // offline preview: pretend this Bitwig version
        if (preview != null) return preview;
        if (WINDOWS) {
            Path exe = windowsBitwigExe();
            if (exe == null) return null;
            try {
                ProcessBuilder pb = new ProcessBuilder("powershell.exe", "-NoProfile", "-NonInteractive", "-Command",
                    "$v = (Get-Item -LiteralPath $env:PL_BITWIG).VersionInfo; if ($v.ProductVersion) { $v.ProductVersion } else { $v.FileVersion }");
                pb.environment().put("PL_BITWIG", exe.toString());
                Process p = pb.redirectErrorStream(true).start();
                String out = new String(p.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
                return p.waitFor() == 0 ? cleanVersion(out) : null;
            } catch (IOException | InterruptedException e) {
                return null;
            }
        }
        if (LINUX) return linuxBitwigVersion();
        // macOS: the Bitwig chosen in Patchbay first (…/Bitwig Studio.app/Contents/MacOS/BitwigStudio), so both look at the same one
        List<String> apps = new ArrayList<>();
        for (Path p = chosenBitwig(); p != null; p = p.getParent()) {
            if (p.getFileName() != null && p.getFileName().toString().endsWith(".app")) { apps.add(p.toString()); break; }
        }
        apps.add("/Applications/Bitwig Studio.app");
        apps.add(System.getProperty("user.home") + "/Applications/Bitwig Studio.app");
        for (String app : apps) {
            Path plist = Path.of(app, "Contents", "Info.plist");
            if (!Files.isRegularFile(plist)) continue;
            try {
                String v = cleanVersion(run("/usr/bin/plutil", "-extract", "CFBundleShortVersionString", "raw", plist.toString()));
                if (v != null) return v;
            } catch (IOException | InterruptedException ignored) { }
        }
        return null;
    }

    /** The installed Bitwig's bitwig.jar (the one chosen in Patchbay first), or null. */
    static Path bitwigJar() {
        for (Path p : jarTries(suffix(), chosenBitwig(), WINDOWS ? windowsBitwigExe() : null, System.getProperty("user.home"))) if (Files.isRegularFile(p)) return p;
        return null;
    }

    /** Where a bitwig.jar may be on the platform ("macos", "windows", "linux"), best first: chosen, Patchbay's Bitwig; exe, the Windows Bitwig Studio.exe. */
    static List<Path> jarTries(String platform, Path chosen, Path exe, String home) {
        List<Path> tries = new ArrayList<>();
        if (platform.equals("macos")) {
            for (Path p = chosen; p != null; p = p.getParent())
                if (p.getFileName() != null && p.getFileName().toString().endsWith(".app")) { tries.add(p.resolve("Contents/Java/bitwig.jar")); break; }
            tries.add(Path.of("/Applications/Bitwig Studio.app/Contents/Java/bitwig.jar"));
            tries.add(Path.of(home, "Applications/Bitwig Studio.app/Contents/Java/bitwig.jar"));
        } else if (platform.equals("windows")) {
            if (exe != null) tries.add(exe.resolveSibling("bin").resolve("bitwig.jar"));
        } else {
            if (chosen != null) tries.add(chosen.resolveSibling("bin").resolve("bitwig.jar"));
            tries.add(Path.of("/opt/bitwig-studio/bin/bitwig.jar"));
        }
        return tries;
    }

    /** Where the kept jars of earlier Bitwig versions are: <version>/bitwig.jar. */
    static Path keptJars() { return PatchbayLauncher.data().resolve("bitwig-jars"); }

    /**
     * Keeps a copy of the installed Bitwig's jar under its version. After Bitwig updates, automap matches the old
     * build against the new one with the old bytecode, which it needs for a full map. The newest 3 are kept.
     */
    static void keepBitwigJar() {
        String version = bitwigVersion();
        Path jar = bitwigJar();
        if (version == null || jar == null) return;
        Path dir = keptJars(), target = dir.resolve(version).resolve("bitwig.jar");
        try {
            if (Files.isRegularFile(target) && Files.size(target) == Files.size(jar)) return;
            Files.createDirectories(target.getParent());
            Path part = target.resolveSibling("bitwig.jar.part");
            Files.copy(jar, part, StandardCopyOption.REPLACE_EXISTING);
            Files.move(part, target, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
            List<Path> kept = new ArrayList<>();
            try (var s = Files.list(dir)) { s.filter(p -> Files.isRegularFile(p.resolve("bitwig.jar"))).forEach(kept::add); }
            kept.sort(Comparator.comparing((Path p) -> {
                try { return Files.getLastModifiedTime(p.resolve("bitwig.jar")); } catch (IOException e) { return java.nio.file.attribute.FileTime.fromMillis(0); }
            }).reversed());
            for (Path old : kept.subList(Math.min(3, kept.size()), kept.size())) PatchbayLauncher.deleteTree(old);
        } catch (IOException ignored) { /* no copy this time; the next start tries again */ }
    }

    /** Linux: what the package manager installed (.deb, .rpm, or the Flathub app); null when none says. */
    private static String linuxBitwigVersion() {
        String[][] asks = {
            { "dpkg-query", "-W", "-f=${Version}", "bitwig-studio" },
            { "rpm", "-q", "--qf", "%{VERSION}", "bitwig-studio" },
            { "flatpak", "info", "com.bitwig.BitwigStudio" },
        };
        for (String[] ask : asks) {
            try {
                String out = run(ask);
                if (ask[0].equals("flatpak")) {
                    java.util.regex.Matcher m = java.util.regex.Pattern.compile("(?m)^\\s*Version:\\s*(\\S+)").matcher(out);
                    out = m.find() ? m.group(1) : "";
                }
                String v = cleanVersion(out);
                if (v != null) return v;
            } catch (IOException | InterruptedException ignored) { } // that package manager isn't there, or has no Bitwig
        }
        return null;
    }

    /** "6.1.4", "6.1.4.123" or "6.1.4 (build)" to the leading dotted number; null when there is none. */
    static String cleanVersion(String raw) {
        if (raw == null) return null;
        java.util.regex.Matcher m = java.util.regex.Pattern.compile("\\d+(?:\\.\\d+)+").matcher(raw.strip());
        if (!m.find()) return null;
        String v = m.group();
        String[] parts = v.split("\\.");
        return parts.length > 3 && parts[3].equals("0") ? parts[0] + "." + parts[1] + "." + parts[2] : v;
    }

    // ---------- notifications ----------

    static void notifyUser(String text) {
        if (WINDOWS) {
            try {
                if (!SystemTray.isSupported()) return;
                int size = SystemTray.getSystemTray().getTrayIconSize().width; // 16 at 100 %, more on scaled screens
                java.net.URL url = Platform.class.getResource(size <= 16 ? "/icon-16.png" : size <= 32 ? "/icon-32.png" : "/icon-64.png");
                Image img = url != null ? Toolkit.getDefaultToolkit().getImage(url) : new java.awt.image.BufferedImage(16, 16, java.awt.image.BufferedImage.TYPE_INT_ARGB);
                TrayIcon icon = new TrayIcon(img, "fatyzzz Launcher");
                icon.setImageAutoSize(true);
                SystemTray.getSystemTray().add(icon);
                icon.displayMessage("fatyzzz Launcher", text, TrayIcon.MessageType.INFO);
                Thread t = new Thread(() -> {
                    try { Thread.sleep(12_000); } catch (InterruptedException ignored) { }
                    SystemTray.getSystemTray().remove(icon);
                }, "tray-cleanup");
                t.setDaemon(true);
                t.start();
            } catch (Exception ignored) { }
            return;
        }
        if (LINUX) {
            try {
                new ProcessBuilder("notify-send", "--app-name=fatyzzz Launcher", "fatyzzz Launcher", text)
                    .redirectErrorStream(true).redirectOutput(ProcessBuilder.Redirect.DISCARD).start();
            } catch (IOException ignored) { } // no notification daemon tool installed
            return;
        }
        try {
            String safe = text.replace("\\", "").replace("\"", "'");
            new ProcessBuilder("/usr/bin/osascript", "-e",
                "display notification \"" + safe + "\" with title \"fatyzzz Launcher\"")
                .redirectErrorStream(true).redirectOutput(ProcessBuilder.Redirect.DISCARD).start();
        } catch (IOException ignored) { }
    }

    // ---------- opening folders and web pages ----------

    /** Opens a folder or a web address in the system's own app; on Linux xdg-open when Java's Desktop can't. */
    static void open(String target) {
        try {
            java.net.URI uri = target.startsWith("http") ? java.net.URI.create(target) : null;
            if (Desktop.isDesktopSupported()) {
                Desktop d = Desktop.getDesktop();
                if (uri != null && d.isSupported(Desktop.Action.BROWSE)) { d.browse(uri); return; }
                if (uri == null && d.isSupported(Desktop.Action.OPEN)) { d.open(Path.of(target).toFile()); return; }
            }
        } catch (Exception tryTheSystem) { /* below */ }
        if (LINUX) {
            try { new ProcessBuilder("xdg-open", target).redirectErrorStream(true).redirectOutput(ProcessBuilder.Redirect.DISCARD).start(); }
            catch (IOException ignored) { }
        }
    }

    // ---------- pinning: Dock on macOS, Start menu and desktop on Windows, applications menu on Linux ----------

    /** The .app this jar runs from (…/fatyzzz Launcher.app/Contents/Resources/launcher.jar), or null. */
    static Path appBundle() {
        try {
            Path jar = Path.of(Platform.class.getProtectionDomain().getCodeSource().getLocation().toURI());
            Path app = jar.getParent() == null || jar.getParent().getParent() == null ? null : jar.getParent().getParent().getParent();
            return app != null && app.getFileName().toString().endsWith(".app") ? app : null;
        } catch (Exception e) {
            return null;
        }
    }

    /** Windows: fatyzzz Launcher.exe; Linux: the fatyzzz-launcher script. Each passes its own path when it starts the launcher. */
    static Path launcherExe() {
        String p = System.getProperty("launcher.exe");
        return p != null && Files.isRegularFile(Path.of(p)) ? Path.of(p) : null;
    }

    /** The Dock keeps a path; only an app in an Applications folder stays put, so only that is offered. */
    static boolean inApplications(Path app) {
        if (app == null) return false;
        Path parent = app.toAbsolutePath().normalize().getParent();
        return parent != null && (parent.equals(Path.of("/Applications"))
            || parent.equals(Path.of(System.getProperty("user.home"), "Applications")));
    }

    static String pinLabel() {
        if (LINUX) return PatchbayLauncher.t("Add to the applications menu");
        return WINDOWS ? PatchbayLauncher.t("Add to the Start menu") : PatchbayLauncher.t("Add to Dock");
    }

    static String pinQuestion() {
        if (LINUX) return PatchbayLauncher.t("Add fatyzzz Launcher to the applications menu?");
        return WINDOWS
            ? PatchbayLauncher.t("Add fatyzzz Launcher to the Start menu and the desktop?")
            : PatchbayLauncher.t("Add fatyzzz Launcher to the Dock, so it's one click away?");
    }

    static String pinnedMessage() {
        if (LINUX) return PatchbayLauncher.t("fatyzzz Launcher is in the applications menu now.");
        return WINDOWS ? PatchbayLauncher.t("The shortcut is in the Start menu and on the desktop.")
            : PatchbayLauncher.t("fatyzzz Launcher is in the Dock now.");
    }

    static String pinFailedMessage() {
        if (LINUX) return PatchbayLauncher.t("Couldn't add it to the applications menu.");
        return WINDOWS ? PatchbayLauncher.t("Couldn't create the shortcut. Right-click fatyzzz Launcher.exe and choose \"Pin to Start\".")
            : PatchbayLauncher.t("Couldn't add it to the Dock. Drag fatyzzz Launcher from Applications onto the Dock instead.");
    }

    /** null when pinning can go ahead, else why not (macOS: the app must be in Applications). */
    static String pinBlocked() {
        if (!MAC) return launcherExe() == null ? "" : null;
        Path app = appBundle();
        if (app == null) return "";
        return inApplications(app) ? null : PatchbayLauncher.t("Move fatyzzz Launcher to the Applications folder first, then add it to the Dock.");
    }

    static Path startMenuShortcut() {
        String appdata = System.getenv("APPDATA");
        Path base = appdata != null ? Path.of(appdata) : Path.of(System.getProperty("user.home"), "AppData", "Roaming");
        return base.resolve("Microsoft").resolve("Windows").resolve("Start Menu").resolve("Programs").resolve("fatyzzz Launcher.lnk");
    }

    /** Linux: the launcher's entry in the applications menu (XDG desktop entry) and its icon. */
    static Path desktopFile() { return xdg("XDG_DATA_HOME", ".local/share").resolve("applications").resolve("fatyzzz-launcher.desktop"); }
    static Path desktopIcon() { return xdg("XDG_DATA_HOME", ".local/share").resolve("icons/hicolor/256x256/apps/fatyzzz-launcher.png"); }

    /** The desktop entry for the script at script; the path is quoted as the Desktop Entry spec asks. */
    static String desktopEntry(Path script, Path icon) {
        String quoted = "\"" + script.toAbsolutePath().normalize().toString().replace("%", "%%")
            .replace("\\", "\\\\").replace("\"", "\\\"").replace("`", "\\`").replace("$", "\\$") + "\"";
        return "[Desktop Entry]\nType=Application\nName=fatyzzz Launcher\n"
            + "Comment=Install, update and start Patchbay for Bitwig Studio\n"
            + "Exec=" + quoted.replace("\\", "\\\\") + "\nIcon=" + icon.toAbsolutePath() + "\nTerminal=false\n"
            + "Categories=AudioVideo;Audio;\nStartupWMClass=PatchbayLauncher\n";
    }

    static boolean pinned() {
        if (WINDOWS) return Files.isRegularFile(startMenuShortcut());
        if (LINUX) return Files.isRegularFile(desktopFile());
        Path app = appBundle();
        if (app == null) return false;
        try {
            String apps = run("/usr/bin/defaults", "read", "com.apple.dock", "persistent-apps");
            String name = app.getFileName().toString();
            return apps.contains(name.replace(" ", "%20")) || apps.contains(name);
        } catch (IOException | InterruptedException e) {
            return false;
        }
    }

    /** The entry appended to the Dock's list of apps; the Dock must be restarted to show it. */
    static String dockEntry(Path app) {
        String path = app.toAbsolutePath().normalize().toString()
            .replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;");
        return "<dict><key>tile-data</key><dict><key>file-data</key><dict><key>_CFURLString</key><string>" + path
            + "</string><key>_CFURLStringType</key><integer>0</integer></dict></dict></dict>";
    }

    /** The PowerShell that writes both shortcuts; the exe's path comes in PL_EXE, so no quoting is needed. */
    static final String SHORTCUT_SCRIPT = "$s = New-Object -ComObject WScript.Shell; "
        + "foreach ($p in @($env:PL_START, (Join-Path ([Environment]::GetFolderPath('Desktop')) 'fatyzzz Launcher.lnk'))) { "
        + "$l = $s.CreateShortcut($p); $l.TargetPath = $env:PL_EXE; $l.WorkingDirectory = (Split-Path -Parent $env:PL_EXE); "
        + "$l.IconLocation = $env:PL_EXE + ',0'; $l.Description = 'fatyzzz Launcher'; $l.Save() }";

    static void pin() throws IOException, InterruptedException {
        if (WINDOWS) {
            Path exe = launcherExe();
            if (exe == null) throw new IOException("launcher.exe");
            Files.createDirectories(startMenuShortcut().getParent());
            ProcessBuilder pb = new ProcessBuilder("powershell.exe", "-NoProfile", "-NonInteractive", "-Command", SHORTCUT_SCRIPT);
            pb.environment().put("PL_EXE", exe.toAbsolutePath().toString());
            pb.environment().put("PL_START", startMenuShortcut().toString());
            Process p = pb.redirectErrorStream(true).start();
            String out = new String(p.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
            if (p.waitFor() != 0 || !Files.isRegularFile(startMenuShortcut())) throw new IOException(out.strip());
            return;
        }
        if (LINUX) {
            Path script = launcherExe();
            if (script == null) throw new IOException("fatyzzz-launcher");
            Files.createDirectories(desktopIcon().getParent());
            try (InputStream in = Platform.class.getResourceAsStream("/icon-256.png")) {
                if (in != null) Files.copy(in, desktopIcon(), StandardCopyOption.REPLACE_EXISTING);
            }
            Files.createDirectories(desktopFile().getParent());
            Files.writeString(desktopFile(), desktopEntry(script, desktopIcon()));
            desktopFile().toFile().setExecutable(true, false);
            try { run("update-desktop-database", desktopFile().getParent().toString()); }
            catch (IOException | InterruptedException ignored) { } // most menus notice the new file on their own
            return;
        }
        Path app = appBundle();
        run("/usr/bin/defaults", "write", "com.apple.dock", "persistent-apps", "-array-add", dockEntry(app));
        run("/usr/bin/killall", "Dock");
    }

    /** macOS, once per launcher version and copy of the app: tells Finder to read the app's icon again (it keeps old icons of a replaced app). */
    static void refreshIcon(String version) {
        if (!MAC) return;
        Path app = appBundle();
        if (app == null) return;
        String stamp = version + "@" + app.toAbsolutePath().normalize(); // each copy of the app, once per version
        if (stamp.equals(I18n.setting("iconRefreshed"))) return;
        try {
            run("/usr/bin/touch", app.toString());
            String ls = "/System/Library/Frameworks/CoreServices.framework/Frameworks/LaunchServices.framework/Support/lsregister";
            if (Files.isExecutable(Path.of(ls))) run(ls, "-f", app.toString());
            I18n.remember("iconRefreshed", stamp);
        } catch (IOException | InterruptedException ignored) {
            // the icon then refreshes the next time macOS rescans the app
        }
    }
}
