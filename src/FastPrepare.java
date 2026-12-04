import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.util.ArrayList;
import java.util.List;

/**
 * Our faster build of BML's preparation (the tools run in one process and in parallel: ~7 s instead of ~37 s for 64
 * mods, same prepared runtime), put over a Patchbay install whose files are exactly the ones it was built from.
 * Lives in res/bml-fast/<Patchbay version>/: the jars plus files.txt ("stock-sha256 ours-sha256 loader/path" per line).
 * BML_TOOLS_IN_PROCESS=0 in the environment switches it back to one process per tool.
 */
final class FastPrepare {
    private FastPrepare() { }

    /**
     * Puts our jars over this Patchbay's when we have them for its version and its jars are the stock ones; the stock
     * jars stay beside them as *.stock. True when the install now has our build.
     * shortcut: one prebuilt set per Patchbay version, a newer Patchbay stays stock until we add its set.
     */
    static boolean apply(Path root, String version) {
        String base = "/bml-fast/" + version + "/";
        List<String[]> files = new ArrayList<>();
        try (InputStream in = FastPrepare.class.getResourceAsStream(base + "files.txt")) {
            if (in == null) return false;
            for (String line : new String(in.readAllBytes(), StandardCharsets.UTF_8).split("\\R"))
                if (!line.isBlank()) files.add(line.trim().split("\\s+"));
        } catch (IOException e) { return false; }
        try {
            // all or nothing: every file must be stock or already ours
            for (String[] f : files) {
                String have = Mods.sha256(root.resolve(f[2]));
                if (!have.equals(f[0]) && !have.equals(f[1])) return false;
            }
            for (String[] f : files) {
                Path target = root.resolve(f[2]);
                if (Mods.sha256(target).equals(f[1])) continue;
                Path stock = target.resolveSibling(target.getFileName() + ".stock");
                Files.copy(target, stock, StandardCopyOption.REPLACE_EXISTING);
                Path part = target.resolveSibling(target.getFileName() + ".part");
                try (InputStream in = FastPrepare.class.getResourceAsStream(base + target.getFileName())) {
                    if (in == null) throw new IOException("missing resource " + f[2]);
                    Files.copy(in, part, StandardCopyOption.REPLACE_EXISTING);
                }
                if (!Mods.sha256(part).equals(f[1])) { Files.deleteIfExists(part); throw new IOException("damaged resource " + f[2]); }
                Files.move(part, target, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
            }
            return true;
        } catch (IOException e) {
            // back to stock for every file, so the install is never half ours
            for (String[] f : files) {
                Path target = root.resolve(f[2]), stock = target.resolveSibling(target.getFileName() + ".stock");
                try { if (Files.isRegularFile(stock) && !Mods.sha256(target).equals(f[0])) Files.copy(stock, target, StandardCopyOption.REPLACE_EXISTING); }
                catch (IOException ignored) { }
            }
            return false;
        }
    }
}
