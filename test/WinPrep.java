import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.util.*;
import java.util.stream.Stream;

/**
 * Runs the Windows way of the mod check on this computer (not shipped): the loader copied to a throwaway folder,
 * the maps hard-linked file by file, BML's JavaPreparer started straight with Doctor.preparerCommand, its output
 * parsed with Doctor.failures; then the same mods through Doctor.check (the shell way) to compare.
 * java -cp build/classes:build/test WinPrep <BML root> <Bitwig jar folder> <java> <mod id>...
 */
public class WinPrep {
    public static void main(String[] a) throws Exception {
        Path root = Path.of(a[0]), bin = Path.of(a[1]), java = Path.of(a[2]);
        List<String> ids = List.of(a).subList(3, a.length);
        Map<Path, Long> before = mtimes(root.resolve("maps"));
        Path tmp = Files.createTempDirectory("fatyzzz-check-win");
        Path loader = Files.createDirectories(tmp.resolve("loader"));
        try (Stream<Path> s = Files.list(root.resolve("loader"))) {
            for (Path p : s.toList()) if (!p.getFileName().toString().equals("mod-runtime")) copy(p, loader.resolve(p.getFileName().toString()));
        }
        long t0 = System.nanoTime();
        Doctor.linkTree(root.resolve("maps"), tmp.resolve("maps"));
        System.out.printf("maps hard-linked in %d ms%n", (System.nanoTime() - t0) / 1_000_000);
        Files.createDirectories(tmp.resolve("state"));
        for (String f : List.of("BUILD-INFO.json", "RELEASE-MANIFEST.json")) if (Files.isRegularFile(root.resolve(f))) Files.copy(root.resolve(f), tmp.resolve(f));
        List<String> mods = Doctor.withRequirements(root.resolve("mods"), ids);
        Path list = tmp.resolve("state").resolve("check-mods.txt");
        Files.writeString(list, String.join("\n", mods) + "\n");
        List<String> cmd = Doctor.preparerCommand(java, loader, bin, root.resolve("mods"));
        System.out.println("command: " + cmd);
        ProcessBuilder pb = new ProcessBuilder(cmd).directory(tmp.toFile()).redirectErrorStream(true);
        pb.environment().put("BML_MOD_SELECTION_ACTIVE", "1");
        pb.environment().put("BML_ENABLED_MODS_FILE", list.toString());
        pb.environment().put("BML_ENABLED_MOD_IDS", String.join(",", mods));
        pb.environment().put("BML_TRACE_ENABLED", "0");
        t0 = System.nanoTime();
        Process p = pb.start();
        String out = new String(p.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
        int rc = p.waitFor();
        System.out.printf("windows way: exit %d in %.1f s, can't load %s%n", rc, (System.nanoTime() - t0) / 1e9, Doctor.failures(out));
        String[] lines = out.strip().split("\\R");
        for (int i = Math.max(0, lines.length - 6); i < lines.length; i++) System.out.println("  | " + lines[i]);
        boolean prepared = Files.isRegularFile(loader.resolve("mod-runtime").resolve("build-info.txt"));
        System.out.println("prepared runtime in the throwaway loader: " + prepared);
        boolean mapsSame = before.equals(mtimes(root.resolve("maps")));
        System.out.println("the install's maps untouched: " + mapsSame);
        try (Stream<Path> s = Files.walk(tmp)) { for (Path q : s.sorted(Comparator.reverseOrder()).toList()) Files.deleteIfExists(q); }
        t0 = System.nanoTime();
        Doctor.Check c = Doctor.check(root, ids);
        System.out.printf("shell way: ok=%b can't load %s other=%s in %.1f s%n", c.ok(), c.failing(), c.otherError() == null ? null : c.otherError().lines().reduce((x, y) -> y).orElse(""), (System.nanoTime() - t0) / 1e9);
        boolean same = (rc == 0) == c.ok() && Doctor.failures(out).keySet().equals(c.failing().keySet());
        System.out.println(same && mapsSame ? "ok    the Windows way agrees with the shell way" : "FAIL  they differ");
        System.exit(same && mapsSame ? 0 : 1);
    }

    static Map<Path, Long> mtimes(Path dir) throws Exception {
        Map<Path, Long> m = new TreeMap<>();
        try (Stream<Path> s = Files.walk(dir)) { for (Path p : s.filter(Files::isRegularFile).toList()) m.put(p, Files.getLastModifiedTime(p).toMillis()); }
        return m;
    }

    static void copy(Path from, Path to) throws Exception {
        try (Stream<Path> s = Files.walk(from)) {
            for (Path p : s.toList()) {
                Path t = to.resolve(from.relativize(p).toString());
                if (Files.isDirectory(p)) Files.createDirectories(t); else Files.copy(p, t, StandardCopyOption.COPY_ATTRIBUTES);
            }
        }
    }
}
