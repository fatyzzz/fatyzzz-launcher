import java.io.IOException;
import java.nio.file.*;
import java.util.*;

/**
 * Whether a mod can run on the user's Bitwig, worked out the way Patchbay does it (its docs/maps.md):
 * Bitwig's internal names change with every release, so Patchbay translates a mod from the build in
 * its manifest's built_against to the installed build with the installed map pack. A mod runs when it
 * was built against the installed build itself, or when the pack for the installed build lists the
 * mod's build in builds.json and holds remap/<its build>__<installed build>.tsv.gz. A remap can still
 * miss something a mod needs, which Patchbay only finds when it prepares; such a mod shows as
 * "translated" here and as not available in Patchbay.
 */
final class Compat {
    private Compat() { }

    /** NO_MAP: Patchbay has no map for this Bitwig yet; the launcher gets one, so it says nothing about the mod. */
    enum State { NATIVE, TRANSLATED, UNAVAILABLE, UNKNOWN, NO_MAP }

    /** One Bitwig build a pack knows: build key, Bitwig version, platform, architecture, the revision its jar names (or null). */
    record Build(String key, String version, String platform, String arch, String revision) {
        String label() { return version + " · " + platformName(platform); }
    }

    /** The pack for the user's Bitwig: its target build, the builds it lists and the source builds it has remaps from. */
    record Target(String bitwig, String platform, String packId, Build build, List<Build> builds, Set<String> remapsFrom, String jarSha) { }

    /** What the installed bitwig.jar is: read from the jar (BitwigStudioMain's start line, the windowing package), plus its hash. */
    record JarId(String version, String revision, String platform, String sha256) {
        /** The build key a map made for this jar gets; a version without a patch number (6.1: early access too) carries the revision. */
        String key() {
            String v = version.replaceAll("[^A-Za-z0-9_.-]", "-");
            return platform + "-" + v + (patch() ? "" : "-" + revision.substring(0, 8));
        }
        boolean patch() { return version.matches("\\d+\\.\\d+\\.\\d+"); }
        String label() { return "Bitwig " + version + " (" + PatchbayLauncher.t("revision") + " " + revision.substring(0, 8) + ")"; }
    }

    /** The pack Patchbay will load for a jar, and how it was chosen ("SHA-256"). */
    record Selected(Target target, String chosenBy) { }

    private static Object[] jarCache; // {path, size, mtime, JarId}

    /** The installed Bitwig's jar identity, read once per jar file (by size and time), or null when there is no readable jar. */
    static synchronized JarId installed() { return identify(Platform.bitwigJar()); }

    static synchronized JarId identify(Path jar) {
        if (jar == null) return null;
        try {
            long size = Files.size(jar), time = Files.getLastModifiedTime(jar).toMillis();
            if (jarCache != null && jarCache[0].equals(jar) && (long) jarCache[1] == size && (long) jarCache[2] == time) return (JarId) jarCache[3];
            Map<String, String> id = Automap.identify(jar);
            JarId out = id == null || id.get("platform") == null ? null
                : new JarId(id.get("version"), id.get("revision"), id.get("platform"), Mods.sha256(jar));
            jarCache = new Object[] {jar, size, time, out};
            return out;
        } catch (IOException e) {
            return null;
        }
    }

    /**
     * The pack Patchbay (stock MapPackCatalog) loads for this jar: the one pack whose target jar has this SHA-256, else
     * none (two or more stop it too). Patchbay also needs every pack in maps/ valid; Automap.invalidPack checks one.
     */
    static Selected select(Path patchbayRoot, JarId jar) {
        if (patchbayRoot == null || jar == null) return null;
        List<Target> bySha = new ArrayList<>();
        for (Target t : packs(patchbayRoot)) if (jar.sha256().equalsIgnoreCase(t.jarSha())) bySha.add(t);
        return bySha.size() == 1 ? new Selected(bySha.get(0), "SHA-256") : null;
    }

    /** Revision of the released build of a version without a patch number: official packs may not name it, early access says the same version. */
    static final Map<String, String> RELEASE_REV = Map.of("6.1", "94a90411037fa337883222813b7372a3ace9dbd7"); // from the released jars, the same on every platform
    /**
     * The pack made for this jar's build when none names the jar itself (a re-packed or patched bitwig.jar): on its
     * platform, the pack whose target build names this revision, else, when the version has a patch number (an
     * early-access 6.1 and the released 6.1 both say "6.1"), the one naming no revision but this exact version. An
     * official pack before ours; aliases (Automap.alias) never count. Null when none, or two of a kind (fail-closed).
     * A version without a patch number counts by version only with the released build's revision (RELEASE_REV).
     */
    static Target byBuild(Path patchbayRoot, JarId jar) {
        if (patchbayRoot == null || jar == null) return null;
        boolean release = jar.patch() || jar.revision().equalsIgnoreCase(RELEASE_REV.get(jar.version()));
        List<Target> byRevision = new ArrayList<>(), byVersion = new ArrayList<>();
        for (Target t : packs(patchbayRoot)) {
            if (Automap.alias(t) || !jar.platform().equalsIgnoreCase(t.build().platform())) continue;
            String rev = t.build().revision() == null ? "" : t.build().revision();
            if (rev.equalsIgnoreCase(jar.revision())) byRevision.add(t);
            else if (rev.isEmpty() && release && jar.version().equals(t.build().version())) byVersion.add(t);
        }
        List<Target> found = new ArrayList<>(byRevision);
        found.addAll(byVersion);
        if (found.stream().anyMatch(t -> !Automap.ours(t))) found.removeIf(Automap::ours);
        if (found.isEmpty()) return null;
        List<Target> first = found.stream().filter(byRevision::contains).toList();
        if (first.isEmpty()) first = found;
        return first.size() == 1 ? first.get(0) : null;
    }

    /** The pack Patchbay loads for the installed Bitwig, chosen from its jar as Patchbay does; by the version string when there is no readable jar. */
    static Target forInstalled(Path patchbayRoot, String bitwig) {
        JarId jar = installed();
        if (jar == null) return target(patchbayRoot, bitwig, Platform.suffix());
        Selected s = select(patchbayRoot, jar);
        return s == null ? null : s.target();
    }

    /** "Bitwig 6.1.7 (revision f60090b5), map macos-6.1.7-map1", or that no map fits. */
    static String describe(JarId jar, Selected s) {
        if (jar == null) return "";
        return jar.label() + ", " + (s == null ? PatchbayLauncher.t("no map in this Patchbay") : PatchbayLauncher.t("map") + " " + s.target().packId());
    }

    /** A mod's standing on the target, and a sentence saying why (empty for NATIVE). */
    record Verdict(State state, String reason) { }

    static String platformName(String p) {
        if (p == null) return "?";
        return switch (p.toLowerCase(Locale.ROOT)) {
            case "macos", "mac", "darwin" -> "macOS";
            case "windows", "win" -> "Windows";
            case "linux" -> "Linux";
            default -> p;
        };
    }

    /** "6.1" and "6.1.0" are the same Bitwig: trailing ".0" parts don't count. */
    static String norm(String v) {
        if (v == null) return null;
        String s = v.strip();
        while (s.matches(".*\\.\\d+") && s.endsWith(".0")) s = s.substring(0, s.length() - 2);
        return s;
    }

    /** The Bitwig versions this platform's packs in a Patchbay install target, newest first (for a manual choice). */
    static List<String> versions(Path patchbayRoot, String platform) {
        List<String> out = new ArrayList<>();
        for (Target t : packs(patchbayRoot)) if (t.platform().equalsIgnoreCase(platform)) out.add(t.bitwig());
        out.sort((a, b) -> PatchbayLauncher.compareVersions(b, a));
        return out;
    }

    /** The pack in patchbayRoot/maps for Bitwig bitwig on platform, or null when Patchbay has none for it. */
    static Target target(Path patchbayRoot, String bitwig, String platform) {
        if (patchbayRoot == null || bitwig == null) return null;
        for (Target t : packs(patchbayRoot))
            if (t.platform().equalsIgnoreCase(platform) && Objects.equals(norm(t.bitwig()), norm(bitwig))) return t;
        return null;
    }

    static List<Target> packs(Path patchbayRoot) {
        List<Target> out = new ArrayList<>();
        Path maps = patchbayRoot == null ? null : patchbayRoot.resolve("maps");
        if (maps == null || !Files.isDirectory(maps)) return out;
        try (DirectoryStream<Path> dirs = Files.newDirectoryStream(maps, Files::isDirectory)) {
            for (Path dir : dirs) {
                Target t = readPack(dir);
                if (t != null) out.add(t);
            }
        } catch (IOException ignored) { }
        return out;
    }

    static Target readPack(Path dir) {
        try {
            Map<String, Object> map = Mods.Json.object(Mods.Json.parse(Files.readString(dir.resolve("map.json"))));
            Map<String, Object> builds = Mods.Json.object(Mods.Json.parse(Files.readString(dir.resolve("builds.json"))));
            String targetKey = Mods.Json.text(map, "target_build_key");
            List<Build> list = new ArrayList<>();
            Build target = null;
            if (builds.get("builds") instanceof List<?> items) {
                for (Object o : items) {
                    Map<String, Object> b = Mods.Json.object(o);
                    Build build = new Build(Mods.Json.text(b, "build_key"), Mods.Json.text(b, "bitwig_version"),
                        Mods.Json.text(b, "platform"), Mods.Json.text(b, "architecture"), Mods.Json.text(b, "bitwig_revision"));
                    list.add(build);
                    if (Objects.equals(build.key(), targetKey)) target = build;
                }
            }
            if (target == null) return null;
            Set<String> from = new HashSet<>();
            Path remap = dir.resolve("remap");
            if (Files.isDirectory(remap)) {
                try (DirectoryStream<Path> files = Files.newDirectoryStream(remap, "*__" + targetKey + ".tsv.gz")) {
                    for (Path f : files) {
                        String name = f.getFileName().toString();
                        from.add(name.substring(0, name.indexOf("__")));
                    }
                }
            }
            return new Target(target.version(), target.platform(), Mods.Json.text(map, "id"), target, List.copyOf(list), Set.copyOf(from), Mods.Json.text(map, "target_jar_sha256"));
        } catch (IOException | RuntimeException bad) {
            return null; // not a pack, or a damaged one: Patchbay reports that itself
        }
    }

    /**
     * Where a mod built against (version, platform, arch) stands on target. target null with a known
     * Bitwig means Patchbay has no map for it yet: NO_MAP, not a verdict on the mod (the launcher gets a map).
     */
    static Verdict check(Target target, String bitwig, String platform, String builtVersion, String builtPlatform, String builtArch) {
        if (bitwig == null) return new Verdict(State.UNKNOWN, "");
        if (target == null) return new Verdict(State.NO_MAP, fill(PatchbayLauncher.t("No map for Bitwig {mine} yet."), "", bitwig + " · " + platformName(platform)));
        if (builtVersion == null || builtPlatform == null) return new Verdict(State.UNKNOWN, "");
        Build source = null;
        for (Build b : target.builds()) {
            if (Objects.equals(b.version(), builtVersion) && b.platform() != null && b.platform().equalsIgnoreCase(builtPlatform)
                && (builtArch == null || b.arch() == null || b.arch().equalsIgnoreCase(builtArch))) { source = b; break; }
        }
        String built = builtVersion + " · " + platformName(builtPlatform);
        String mine = target.build().label();
        if (source == null) return new Verdict(State.UNAVAILABLE, fill(PatchbayLauncher.t("The mod is built for Bitwig {built}. Patchbay's map for your Bitwig ({mine}) doesn't know that build, so it can't run."), built, mine));
        if (source.key().equals(target.build().key())) return new Verdict(State.NATIVE, "");
        if (target.remapsFrom().contains(source.key())) return new Verdict(State.TRANSLATED, fill(PatchbayLauncher.t("Built for Bitwig {built}. Patchbay translates it to your Bitwig {mine}."), built, mine));
        return new Verdict(State.UNAVAILABLE, fill(PatchbayLauncher.t("The mod is built for Bitwig {built}, and Patchbay's map for your Bitwig ({mine}) has no translation from that build."), built, mine));
    }

    private static String fill(String template, String built, String mine) {
        return template.replace("{built}", built).replace("{mine}", mine);
    }
}
