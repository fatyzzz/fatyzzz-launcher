import javax.swing.*;
import javax.swing.border.EmptyBorder;
import javax.swing.table.AbstractTableModel;
import java.awt.*;
import java.io.*;
import java.net.HttpURLConnection;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.security.MessageDigest;
import java.util.*;
import java.util.List;
import java.util.function.Consumer;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;
import java.util.zip.ZipEntry;
import java.util.zip.ZipException;
import java.util.zip.ZipFile;

/**
 * The mods section: a catalogue built from the GitHub releases of the mod repositories, compared
 * with the mods in the active Patchbay install, and an installer that does what Patchbay's own
 * Add Mod does (check the ZIP whole, unpack to a staging folder in mods/, swap it in).
 */
final class Mods {
    private Mods() { }

    /** Repositories whose releases hold one ZIP per mod, named <mod-id>-<version>.zip. */
    static final Pattern ASSET = Pattern.compile("(.+?)-(\\d+\\.\\d+\\.\\d+(?:-[0-9A-Za-z.]+)?)\\.zip");
    static final String STAGING_PREFIX = ".patchbay-add-";
    private static final long MAX_UNPACKED = 2_000_000_000L;

    /** published: when this version's file was put in the release (GitHub's ISO time), or "" when unknown. */
    /** notes: the release's description when that release holds only this mod (a shared release's notes are about many). */
    /** downloads: of every version of the mod in the release list read, below 0 when the source doesn't say (GitHub's release pages don't). */
    /** added: when the mod's first file in the release list read was put there (Browse's Date added), "" when unknown. */
    record Available(String id, String version, String url, String sha256, String repo, String page, String published, String notes, long downloads, String added) {
        Available(String id, String version, String url, String sha256, String repo, String page, String published, String notes) {
            this(id, version, url, sha256, repo, page, published, notes, -1, "");
        }
    }

    /** A release file's download count from GitHub's releases JSON; -1 when it isn't there. */
    static long downloadCount(Map<String, Object> asset) {
        return asset.get("download_count") instanceof Number n && n.doubleValue() >= 0 ? n.longValue() : -1;
    }

    /** True when every word typed in Search is somewhere in the given fields (name, id or type, author; case ignored); an empty search finds all. */
    static boolean matches(String typed, String... fields) {
        String where = String.join(" ", fields).toLowerCase(Locale.ROOT);
        for (String word : typed.toLowerCase(Locale.ROOT).trim().split("\\s+"))
            if (!word.isEmpty() && !where.contains(word)) return false;
        return true;
    }

    /** A mod's category: what stands before the colon in its name ("Arranger: Add Automation Points"), or "" without one. */
    static String category(String name) {
        int colon = name == null ? -1 : name.indexOf(": ");
        return colon > 0 ? name.substring(0, colon).strip() : "";
    }
    /** A mod's name without its category ("Add Automation Points"). */
    static String withoutCategory(String name) {
        String category = category(name);
        return category.isEmpty() ? name : name.substring(name.indexOf(": ") + 2).strip();
    }
    /** What a mod's manifest says about it. */
    record Info(String name, String author, String description, List<Requirement> requires, String builtFor, String builtPlatform, String builtArch, List<Info> variants) { }

    /** Mod ID to its display name, from the table in a release's notes ("| Name | `file.zip` | notes |"). */
    static final Map<String, String> NAMES = new java.util.concurrent.ConcurrentHashMap<>();
    static final Pattern NOTES_ROW = Pattern.compile("^\\|\\s*([^|]+?)\\s*\\|\\s*`([^`|]+\\.zip)`\\s*\\|.*$");

    static void readNames(String releaseNotes) {
        if (releaseNotes == null) return;
        for (String line : releaseNotes.split("\n")) {
            Matcher row = NOTES_ROW.matcher(line.strip());
            if (!row.matches()) continue;
            Matcher file = ASSET.matcher(row.group(2));
            if (file.matches()) NAMES.put(file.group(1), row.group(1));
        }
    }

    static Info infoOf(Map<String, Object> manifest) {
        if (manifest == null || !(manifest.get("mod") instanceof Map)) return null;
        Map<String, Object> mod = Json.object(manifest.get("mod"));
        String name = Json.text(mod, "name"), author = Json.text(mod, "author"), description = Json.text(mod, "description");
        Map<String, Object> built = manifest.get("built_against") instanceof Map ? Json.object(manifest.get("built_against")) : Map.of();
        return new Info(name, author == null ? "" : author, description == null ? "" : description, requirements(manifest),
            Json.text(built, "bitwig_version"), Json.text(built, "platform"), Json.text(built, "architecture"), List.of());
    }

    /** The best of a mod's root build and its variants on this Bitwig: NATIVE, TRANSLATED, then the root's verdict. */
    static Compat.Verdict verdict(Compat.Target target, String version, String platform, Info info) {
        Compat.Verdict best = Compat.check(target, version, platform, info.builtFor(), info.builtPlatform(), info.builtArch());
        for (Info v : info.variants()) {
            Compat.Verdict c = Compat.check(target, version, platform, v.builtFor(), v.builtPlatform(), v.builtArch());
            if (c.state() == Compat.State.NATIVE || c.state() == Compat.State.TRANSLATED && best.state() != Compat.State.NATIVE) best = c;
        }
        return best;
    }

    /** An installed mod's info with the builds in its variants/<build-key>/mod.json (they can make it available where the root build isn't). */
    static Info localInfo(Path dir) {
        Info root = infoOf(readManifest(dir.resolve("mod.json")));
        if (root == null || !Files.isDirectory(dir.resolve("variants"))) return root;
        List<Info> vs = new ArrayList<>();
        try (var keys = Files.newDirectoryStream(dir.resolve("variants"), Files::isDirectory)) {
            for (Path k : keys) { Info v = infoOf(readManifest(k.resolve("mod.json"))); if (v != null) vs.add(v); }
        } catch (IOException | RuntimeException none) { /* no variants readable: the root alone */ }
        return new Info(root.name(), root.author(), root.description(), root.requires(), root.builtFor(), root.builtPlatform(), root.builtArch(), vs);
    }

    /**
     * A mod's manifest from its source repository (the release list has file names only), kept in
     * the launcher's cache per version. Null when it can't be had; the list works without it.
     */
    static Info fetchInfo(Available a, String buildKey) {
        Info root = fetchInfo(a, null, null);
        if (root == null || buildKey == null) return root;
        // only the variant for the installed build matters, so ask for just that one (a 404 means the mod has none)
        Info v = fetchInfo(a, "variants/" + buildKey + "/", buildKey);
        return v == null ? root : new Info(root.name(), root.author(), root.description(), root.requires(), root.builtFor(), root.builtPlatform(), root.builtArch(), List.of(v));
    }

    private static Info fetchInfo(Available a, String sub, String key) {
        String dir = sub == null ? "" : sub;
        try {
            Path cached = PatchbayLauncher.data().resolve("cache").resolve("modinfo").resolve(a.id() + "-" + a.version() + (key == null ? "" : "-" + key) + ".json");
            if (!Files.isRegularFile(cached)) {
                String offline = System.getProperty("launcher.fixtures");
                if (offline != null) {
                    Path local = Path.of(offline, "modinfo", a.id() + (key == null ? "" : "-" + key) + ".json");
                    return Files.isRegularFile(local) ? infoOf(readManifest(local)) : null;
                }
                PatchbayLauncher.download("https://raw.githubusercontent.com/" + a.repo() + "/HEAD/" + a.id() + "/" + dir + "mod.json", cached, null);
            }
            return infoOf(readManifest(cached));
        } catch (IOException | RuntimeException e) {
            return null;
        }
    }
    record Installed(String id, String name, String version) { }
    record Checked(Path zip, String id, String name, String version, Map<String, Object> manifest) { }

    // ---------- JSON (objects as Map, arrays as List, numbers as Double) ----------

    /** The mods a Patchbay install came with, from its BUILD-INFO.json (kept even when their folders were deleted). */
    static Set<String> bundled(Path install) {
        Set<String> out = new HashSet<>();
        try {
            Path info = install.resolve("BUILD-INFO.json");
            if (!Files.isRegularFile(info)) return out;
            for (Object m : Json.array(Json.object(Json.parse(Files.readString(info))).get("mods")))
                if (m instanceof Map<?, ?> map && map.get("id") instanceof String id) out.add(id);
        } catch (IOException | RuntimeException unreadable) {
            // an older or changed file: nothing is marked as part of Patchbay
        }
        return out;
    }

    static final class Json {
        private final String s;
        private int i;
        private Json(String s) { this.s = s; }

        static Object parse(String text) {
            Json j = new Json(text);
            Object v = j.value();
            j.space();
            if (j.i != j.s.length()) throw new IllegalArgumentException("unexpected text after JSON at " + j.i);
            return v;
        }
        @SuppressWarnings("unchecked")
        static Map<String, Object> object(Object o) {
            if (o instanceof Map<?, ?> m) return (Map<String, Object>) m;
            throw new IllegalArgumentException("not a JSON object");
        }
        @SuppressWarnings("unchecked")
        static List<Object> array(Object o) {
            if (o instanceof List<?> l) return (List<Object>) l;
            return List.of();
        }
        static String text(Map<String, Object> m, String key) {
            return m.get(key) instanceof String v ? v : null;
        }

        /** JSON text for maps, lists, strings, numbers, booleans and null; whole numbers are written without a fraction. */
        static String write(Object value) {
            StringBuilder b = new StringBuilder();
            write(b, value, "");
            return b.toString();
        }
        private static void write(StringBuilder b, Object v, String indent) {
            if (v instanceof Map<?, ?> m) {
                if (m.isEmpty()) { b.append("{}"); return; }
                b.append("{\n");
                int n = 0;
                for (Map.Entry<?, ?> e : m.entrySet()) {
                    b.append(indent).append("  ");
                    quote(b, String.valueOf(e.getKey()));
                    b.append(": ");
                    write(b, e.getValue(), indent + "  ");
                    b.append(++n < m.size() ? ",\n" : "\n");
                }
                b.append(indent).append('}');
            } else if (v instanceof List<?> l) {
                if (l.isEmpty()) { b.append("[]"); return; }
                b.append("[\n");
                for (int k = 0; k < l.size(); k++) {
                    b.append(indent).append("  ");
                    write(b, l.get(k), indent + "  ");
                    b.append(k + 1 < l.size() ? ",\n" : "\n");
                }
                b.append(indent).append(']');
            } else if (v instanceof String str) {
                quote(b, str);
            } else if (v instanceof Double d && d == Math.rint(d) && Math.abs(d) < 1e15) {
                b.append(d.longValue());
            } else {
                b.append(v);
            }
        }
        private static void quote(StringBuilder b, String str) {
            b.append('"');
            for (int k = 0; k < str.length(); k++) {
                char c = str.charAt(k);
                switch (c) {
                    case '"' -> b.append("\\\"");
                    case '\\' -> b.append("\\\\");
                    case '\n' -> b.append("\\n");
                    case '\r' -> b.append("\\r");
                    case '\t' -> b.append("\\t");
                    default -> { if (c < 0x20) b.append(String.format("\\u%04x", (int) c)); else b.append(c); }
                }
            }
            b.append('"');
        }

        private void space() { while (i < s.length() && Character.isWhitespace(s.charAt(i))) i++; }
        private char peek() {
            if (i >= s.length()) throw new IllegalArgumentException("unexpected end of JSON");
            return s.charAt(i);
        }
        private void expect(char c) {
            if (peek() != c) throw new IllegalArgumentException("expected " + c + " at " + i);
            i++;
        }
        private Object value() {
            space();
            char c = peek();
            if (c == '{') {
                i++;
                Map<String, Object> m = new LinkedHashMap<>();
                space();
                if (peek() == '}') { i++; return m; }
                while (true) {
                    space();
                    String k = string();
                    space();
                    expect(':');
                    m.put(k, value());
                    space();
                    if (peek() == ',') { i++; continue; }
                    expect('}');
                    return m;
                }
            }
            if (c == '[') {
                i++;
                List<Object> l = new ArrayList<>();
                space();
                if (peek() == ']') { i++; return l; }
                while (true) {
                    l.add(value());
                    space();
                    if (peek() == ',') { i++; continue; }
                    expect(']');
                    return l;
                }
            }
            if (c == '"') return string();
            if (s.startsWith("true", i)) { i += 4; return Boolean.TRUE; }
            if (s.startsWith("false", i)) { i += 5; return Boolean.FALSE; }
            if (s.startsWith("null", i)) { i += 4; return null; }
            int start = i;
            while (i < s.length() && "+-0123456789.eE".indexOf(s.charAt(i)) >= 0) i++;
            if (start == i) throw new IllegalArgumentException("unexpected character at " + i);
            return Double.valueOf(s.substring(start, i));
        }
        private String string() {
            expect('"');
            StringBuilder b = new StringBuilder();
            while (true) {
                char c = peek();
                i++;
                if (c == '"') return b.toString();
                if (c != '\\') { b.append(c); continue; }
                char e = peek();
                i++;
                switch (e) {
                    case 'n' -> b.append('\n');
                    case 't' -> b.append('\t');
                    case 'r' -> b.append('\r');
                    case 'b' -> b.append('\b');
                    case 'f' -> b.append('\f');
                    case 'u' -> { b.append((char) Integer.parseInt(s.substring(i, i + 4), 16)); i += 4; }
                    default -> b.append(e);
                }
            }
        }
    }

    // ---------- catalogue ----------

    /** The newest version of every mod in one repository's release list (GitHub API JSON). */
    static Map<String, Available> parseCatalog(String json, String repo) {
        return parseCatalog(json, repo, null);
    }

    /** As above, keeping only the release files that match the source's pattern (null: all). */
    static Map<String, Available> parseCatalog(String json, String repo, Pattern files) {
        Map<String, Available> out = new TreeMap<>();
        // shortcut: counts add up within one page of releases only (100 on the API), enough for a store's "popular"
        Map<String, Long> downloads = new HashMap<>();
        Map<String, String> first = new HashMap<>(); // the oldest file's time of each mod
        for (Object r : Json.array(Json.parse(json))) {
            Map<String, Object> release = Json.object(r);
            if (Boolean.TRUE.equals(release.get("draft"))) continue;
            if ("maps".equals(Json.text(release, "tag_name"))) continue; // fatyzzz tools' map packs, not mods
            String page = Json.text(release, "html_url"), released = Json.text(release, "published_at");
            String body = Json.text(release, "body");
            readNames(body);
            java.util.Set<String> ids = new java.util.HashSet<>(); // one mod in the release: its notes are about that mod
            for (Object a : Json.array(release.get("assets"))) {
                Matcher m = ASSET.matcher(String.valueOf(Json.text(Json.object(a), "name")));
                if (m.matches()) ids.add(m.group(1));
            }
            for (Object a : Json.array(release.get("assets"))) {
                Map<String, Object> asset = Json.object(a);
                String name = Json.text(asset, "name"), url = Json.text(asset, "browser_download_url");
                if (name == null || url == null || !url.startsWith("https://")) continue;
                if (files != null && !files.matcher(name).matches()) continue;
                Matcher m = ASSET.matcher(name);
                if (!m.matches()) continue;
                String digest = Json.text(asset, "digest");
                String sha = digest != null && digest.startsWith("sha256:") ? digest.substring(7).toLowerCase(Locale.ROOT) : null;
                String at = Json.text(asset, "created_at");
                if (at == null) at = released;
                Available found = new Available(m.group(1), m.group(2), url, sha, repo, page, at == null ? "" : at, ids.size() == 1 ? body : null);
                downloads.merge(found.id(), downloadCount(asset), (x, y) -> x < 0 || y < 0 ? -1 : x + y);
                if (!found.published().isEmpty()) first.merge(found.id(), found.published(), (x, y) -> x.compareTo(y) <= 0 ? x : y);
                merge(out, found);
            }
        }
        out.replaceAll((id, a) -> new Available(a.id(), a.version(), a.url(), a.sha256(), a.repo(), a.page(), a.published(), a.notes(), downloads.getOrDefault(id, -1L),
            first.getOrDefault(id, a.published())));
        return out;
    }

    private static void merge(Map<String, Available> into, Available a) {
        Available have = into.get(a.id());
        if (have == null || PatchbayLauncher.compareVersions(a.version(), have.version()) > 0) into.put(a.id(), a);
    }

    /** Releases fetched per page, and how many pages at most (older mods stay in the catalogue). */
    static final int PAGE = 100, MAX_PAGES = 5;

    /** A repository's releases, page by page, until a page comes back less than full. */
    static List<String> releasePages(String repo, String offline) throws IOException {
        if (offline != null) {
            if (Files.exists(Path.of(offline, repo.replace('/', '_') + ".gone"))) throw new PatchbayLauncher.Gone(repo); // offline test: a deleted repository
            return List.of(Files.readString(Path.of(offline, repo.replace('/', '_') + ".json")));
        }
        try {
            return List.of(PatchbayLauncher.webReleases(repo)); // GitHub's pages, not counted against the API's hourly limit
        } catch (PatchbayLauncher.Gone gone) {
            throw gone;
        } catch (IOException | RuntimeException unreadable) { /* the API, as before */ }
        List<String> pages = new ArrayList<>();
        for (int page = 1; page <= MAX_PAGES; page++) {
            String json;
            try {
                json = PatchbayLauncher.httpText("https://api.github.com/repos/" + repo + "/releases?per_page=" + PAGE + "&page=" + page);
            } catch (IOException later) {
                if (page == 1) throw later;
                break; // the newest releases are in hand; the older pages can wait for the next refresh
            }
            pages.add(json);
            if (!(Json.parse(json) instanceof List<?> list) || list.size() < PAGE) break;
        }
        return pages;
    }

    /**
     * The mods a repository still holds: the ids with an <id>/mod.json on its default branch (PUBLISHING
     * rule 3). Null when the repository's files can't be had, or it has no such folder at all: then every mod in its releases counts.
     */
    static Set<String> modFolders(String repo, String offline) {
        try {
            String json;
            if (offline != null) {
                Path fx = Path.of(offline, repo.replace('/', '_') + ".tree.json");
                if (!Files.isRegularFile(fx)) return null;
                json = Files.readString(fx);
            } else {
                json = PatchbayLauncher.httpText("https://api.github.com/repos/" + repo + "/git/trees/HEAD?recursive=1");
            }
            Map<String, Object> root = Json.object(Json.parse(json));
            if (Boolean.TRUE.equals(root.get("truncated"))) return null; // too big to know for sure
            Set<String> out = new HashSet<>();
            for (Object o : Json.array(root.get("tree"))) {
                String path = Json.text(Json.object(o), "path");
                if (path != null && path.endsWith("/mod.json") && path.indexOf('/') == path.length() - "/mod.json".length())
                    out.add(path.substring(0, path.indexOf('/')));
            }
            return out.isEmpty() ? null : out; // keeps its mods' files elsewhere (src/, say): its folders say nothing about what was removed
        } catch (IOException | RuntimeException unknown) {
            return null;
        }
    }

    /**
     * Every mod in the enabled sources' releases; removed gets the ones whose folder is gone from their
     * repository, withdrawn the ones their author withdrew (withdrawn.json) with the reason.
     */
    static Map<String, Available> fetchCatalog(Set<String> removed, Map<String, String> withdrawn) throws IOException {
        return fetchCatalog(removed, withdrawn, null);
    }

    /** As above; the sources are asked together, and soFar (may be null) gets the catalogue each time one of them has answered. */
    static Map<String, Available> fetchCatalog(Set<String> removed, Map<String, String> withdrawn, java.util.function.Consumer<Map<String, Available>> soFar) throws IOException {
        Map<String, Available> all = new TreeMap<>();
        IOException[] failure = { null };
        String offline = System.getProperty("launcher.fixtures"); // offline test: <repo name>.json files in this folder
        PatchbayLauncher.each(Sources.enabled(Sources.MODS), src -> {
            String repo = src.repo();
            try {
                Set<String> inRepo = modFolders(repo, offline);
                Map<String, String> pulled = Sources.withdrawn(repo, "mods");
                List<Available> found = new ArrayList<>();
                for (String json : releasePages(repo, offline)) found.addAll(parseCatalog(json, repo, Sources.glob(src.filter())).values());
                synchronized (all) {
                    withdrawn.putAll(pulled);
                    for (Available a : found) {
                        if (inRepo != null && !inRepo.contains(a.id())) removed.add(a.id());
                        merge(all, a);
                    }
                    if (soFar != null) soFar.accept(new TreeMap<>(all));
                }
                Sources.answered(Sources.MODS, repo, null);
            } catch (IOException | RuntimeException ex) {
                IOException io = ex instanceof IOException i ? i : new IOException(repo + ": " + ex.getMessage());
                synchronized (all) { failure[0] = io; }
                Sources.answered(Sources.MODS, repo, io);
            }
            return repo;
        });
        if (all.isEmpty() && failure[0] != null) throw failure[0];
        return all;
    }

    // ---------- installed mods ----------

    static Map<String, Object> readManifest(Path modJson) {
        try {
            return Json.object(Json.parse(Files.readString(modJson)));
        } catch (IOException | RuntimeException bad) {
            return null;
        }
    }

    static Map<String, Installed> installed(Path modsDir) {
        Map<String, Installed> out = new TreeMap<>();
        if (modsDir == null || !Files.isDirectory(modsDir)) return out;
        try (Stream<Path> s = Files.list(modsDir)) {
            for (Path dir : s.filter(Files::isDirectory).toList()) {
                if (dir.getFileName().toString().startsWith(".")) continue;
                Map<String, Object> manifest = readManifest(dir.resolve("mod.json"));
                if (manifest == null || !(manifest.get("mod") instanceof Map)) continue;
                Map<String, Object> mod = Json.object(manifest.get("mod"));
                String id = Json.text(mod, "id");
                if (id == null) continue;
                String name = Json.text(mod, "name"), version = Json.text(mod, "version");
                out.put(id, new Installed(id, name == null ? id : name, version == null ? "" : version));
            }
        } catch (IOException ignored) { }
        return out;
    }

    // ---------- install ----------

    static String sha256(Path file) throws IOException {
        try (InputStream in = Files.newInputStream(file)) {
            MessageDigest d = MessageDigest.getInstance("SHA-256");
            byte[] buf = new byte[1 << 16];
            for (int n; (n = in.read(buf)) >= 0; ) d.update(buf, 0, n);
            return HexFormat.of().formatHex(d.digest());
        } catch (java.security.NoSuchAlgorithmException e) {
            throw new IOException(e);
        }
    }

    /** Checks a mod ZIP whole before anything is written; the exception's message is the reason it is refused. */
    static Checked check(Path zip, Path modsDir) throws IOException {
        String top = null;
        Set<String> seen = new HashSet<>();
        Map<String, Object> manifest = null;
        try (ZipFile z = new ZipFile(zip.toFile(), StandardCharsets.UTF_8)) {
            for (Enumeration<? extends ZipEntry> all = z.entries(); all.hasMoreElements(); ) {
                ZipEntry entry = all.nextElement();
                String name = entry.getName();
                if (name.isEmpty() || name.startsWith("/") || name.indexOf('\\') >= 0 || name.indexOf(':') >= 0)
                    throw new IOException("unsafe path in the ZIP (" + name + ")");
                String[] parts = name.split("/");
                for (String p : parts)
                    if (p.isEmpty() || p.equals(".") || p.equals("..")) throw new IOException("unsafe path in the ZIP (" + name + ")");
                if (top == null) top = parts[0];
                else if (!top.equals(parts[0])) throw new IOException("the ZIP has more than one top folder (" + top + ", " + parts[0] + ")");
                if (parts.length == 1 && !entry.isDirectory()) throw new IOException("the ZIP has a file outside the mod's folder (" + name + ")");
                if (!seen.add(name.toLowerCase(Locale.ROOT))) throw new IOException("the ZIP has two entries named " + name);
                if (name.equals(top + "/mod.json")) {
                    try (InputStream in = z.getInputStream(entry)) {
                        manifest = Json.object(Json.parse(new String(in.readNBytes(4_000_000), StandardCharsets.UTF_8)));
                    } catch (RuntimeException bad) {
                        throw new IOException("mod.json can't be read (" + bad.getMessage() + ")");
                    }
                }
            }
        } catch (ZipException notZip) {
            throw new IOException("the file isn't a readable ZIP");
        }
        if (top == null) throw new IOException("the ZIP is empty");
        if (top.startsWith(".")) throw new IOException("the mod's folder name starts with a dot");
        if (manifest == null) throw new IOException("there's no mod.json in " + top + "/");
        if (!(manifest.get("mod") instanceof Map)) throw new IOException("mod.json has no mod section");
        Map<String, Object> mod = Json.object(manifest.get("mod"));
        String id = Json.text(mod, "id"), name = Json.text(mod, "name"), version = Json.text(mod, "version");
        if (id == null) throw new IOException("mod.json has no mod.id");
        if (!id.equals(top)) throw new IOException("the folder " + top + " doesn't match the mod ID " + id);
        for (Installed other : installed(modsDir).values()) {
            if (other.id().equals(id) && !Files.isDirectory(modsDir.resolve(id)))
                throw new IOException(id + " is already installed in a folder with another name; remove that folder first");
        }
        return new Checked(zip, id, name == null ? id : name, version == null ? "" : version, manifest);
    }

    /** Unpacks a checked ZIP into a staging folder in mods/ and swaps it in; the old copy returns if the swap fails. */
    static void install(Checked c, Path modsDir) throws IOException {
        Files.createDirectories(modsDir);
        Path staging = Files.createTempDirectory(modsDir, STAGING_PREFIX);
        try {
            long total = 0;
            try (ZipFile z = new ZipFile(c.zip().toFile(), StandardCharsets.UTF_8)) {
                byte[] buf = new byte[1 << 16];
                for (Enumeration<? extends ZipEntry> all = z.entries(); all.hasMoreElements(); ) {
                    ZipEntry entry = all.nextElement();
                    Path out = staging.resolve(entry.getName()).normalize();
                    if (!out.startsWith(staging.resolve(c.id()))) throw new IOException("unsafe path in the ZIP (" + entry.getName() + ")");
                    if (entry.isDirectory()) { Files.createDirectories(out); continue; }
                    Files.createDirectories(out.getParent());
                    try (InputStream in = z.getInputStream(entry); OutputStream o = Files.newOutputStream(out, StandardOpenOption.CREATE_NEW)) {
                        for (int n; (n = in.read(buf)) != -1; ) {
                            total += n;
                            if (total > MAX_UNPACKED) throw new IOException("the ZIP unpacks to more than 2 GB");
                            o.write(buf, 0, n);
                        }
                    }
                }
            }
            Path fresh = staging.resolve(c.id()), target = modsDir.resolve(c.id()), old = staging.resolve("previous");
            if (!Files.isRegularFile(fresh.resolve("mod.json"))) throw new IOException("there's no mod.json in " + c.id() + "/");
            boolean replacing = Files.exists(target, LinkOption.NOFOLLOW_LINKS);
            if (replacing) Files.move(target, old);
            try {
                Files.move(fresh, target);
            } catch (IOException ex) {
                if (replacing) Files.move(old, target);
                throw new IOException(c.name() + " can't be moved into mods (" + ex.getMessage() + ")");
            }
        } finally {
            PatchbayLauncher.deleteTree(staging);
        }
    }

    // ---------- switching off and removing ----------

    /** Patchbay's list of the mods ticked in its window: mod.<id>=true. */
    static Path enabledFile() { return Devices.patchbaySettings().resolve("enabled-mods.properties"); }

    static boolean enabled(String id) {
        return "true".equals(Themes.load(enabledFile()).getProperty("mod." + id));
    }

    /** Ticks or unticks a mod the way Patchbay's own window does; the files stay. Patchbay must be closed. */
    static void setEnabled(String id, boolean on) throws IOException {
        Properties p = Themes.load(enabledFile());
        p.setProperty("mod." + id, Boolean.toString(on));
        Themes.store(enabledFile(), p, "BML enabled mods");
    }

    /** Deletes a mod's folder from mods/ and its tick from Patchbay's list. Patchbay must be closed. */
    static void uninstall(String id, Path modsDir) throws IOException {
        Path folder = modsDir.resolve(id).normalize();
        if (!folder.startsWith(modsDir.normalize()) || folder.equals(modsDir.normalize())) throw new IOException("unsafe mod ID: " + id);
        PatchbayLauncher.deleteTree(folder);
        Properties p = Themes.load(enabledFile());
        if (p.remove("mod." + id) != null) Themes.store(enabledFile(), p, "BML enabled mods");
    }

    /** The switched-on mods on disk that need this one: they stop working without it. */
    static List<String> neededBy(String id, Path modsDir) {
        List<String> out = new ArrayList<>();
        Properties on = Themes.load(enabledFile());
        for (Installed other : installed(modsDir).values()) {
            if (other.id().equals(id) || !"true".equals(on.getProperty("mod." + other.id()))) continue;
            Map<String, Object> manifest = readManifest(modsDir.resolve(other.id()).resolve("mod.json"));
            if (manifest != null && requirements(manifest).stream().anyMatch(q -> q.id().equals(id))) out.add(other.name());
        }
        return out;
    }

    record Requirement(String id, String minVersion) { }

    static List<Requirement> requirements(Map<String, Object> manifest) {
        List<Requirement> out = new ArrayList<>();
        for (Object r : Json.array(manifest.get("requires"))) {
            if (!(r instanceof Map)) continue;
            Map<String, Object> req = Json.object(r);
            String id = Json.text(req, "id");
            if (id != null) out.add(new Requirement(id, Json.text(req, "min_version")));
        }
        return out;
    }

    /** Where a mod ZIP comes from: the network in the app, a local folder in the offline test. */
    interface Fetcher { void fetch(Available a, Path target) throws IOException; }

    /**
     * Installs the picked mods and the mods they need that the catalogue has. Returns notes for
     * the user: needed mods that are neither installed nor in the catalogue.
     */
    static List<String> installAll(List<Available> picks, Map<String, Available> catalog, Path modsDir,
                                   Path downloads, Fetcher fetcher, Consumer<String> status) throws IOException {
        Deque<Available> queue = new ArrayDeque<>(picks);
        Set<String> done = new HashSet<>();
        List<String> notes = new ArrayList<>();
        Files.createDirectories(downloads);
        while (!queue.isEmpty()) {
            Available a = queue.poll();
            if (!done.add(a.id())) continue;
            status.accept(a.id() + " " + a.version());
            Path zip = downloads.resolve(a.id() + "-" + a.version() + ".zip");
            try {
                fetcher.fetch(a, zip);
                if (a.sha256() != null) {
                    String actual = sha256(zip);
                    if (!actual.equals(a.sha256()))
                        throw new IOException(a.id() + ": " + PatchbayLauncher.t("the SHA-256 doesn't match, the file was refused."));
                }
                Checked c = check(zip, modsDir);
                if (!c.id().equals(a.id())) throw new IOException(a.id() + ": the ZIP holds another mod (" + c.id() + ")");
                install(c, modsDir);
                Map<String, Installed> have = installed(modsDir);
                for (Requirement r : requirements(c.manifest())) {
                    Installed got = have.get(r.id());
                    boolean enough = got != null && (r.minVersion() == null || got.version().isEmpty()
                        || PatchbayLauncher.compareVersions(got.version(), r.minVersion()) >= 0);
                    if (enough || done.contains(r.id())) continue;
                    Available dep = catalog.get(r.id());
                    if (dep != null) queue.add(dep);
                    else notes.add(I18n.needs(c.name(), r.id(), r.minVersion(), got == null ? null : got.version()));
                }
            } finally {
                Files.deleteIfExists(zip);
            }
        }
        return notes;
    }

    /**
     * What is wrong with a mod folder's mod.json, or null when it is sound: unreadable, no mod section, no ID, an ID unlike
     * its folder, no version, or a built mod (built_against) without its targets.
     */
    static String manifestFault(Map<String, Object> manifest, String folder) {
        if (manifest == null) return PatchbayLauncher.t("mod.json can't be read");
        if (!(manifest.get("mod") instanceof Map)) return PatchbayLauncher.t("mod.json has no mod section");
        Map<String, Object> mod = Json.object(manifest.get("mod"));
        String id = Json.text(mod, "id");
        if (id == null) return PatchbayLauncher.t("mod.json has no mod.id");
        if (!id.equals(folder)) return PatchbayLauncher.t("the folder doesn't match the mod ID") + " (" + id + ")";
        if (Json.text(mod, "version") == null) return PatchbayLauncher.t("mod.json has no version");
        if (manifest.get("built_against") instanceof Map && !(manifest.get("targets") instanceof Map))
            return PatchbayLauncher.t("a built mod without its targets");
        return null;
    }

    /** True when the mods on disk hold this requirement in a new enough version. */
    static boolean met(Requirement q, Map<String, Installed> have) {
        Installed got = have.get(q.id());
        return got != null && (q.minVersion() == null || got.version().isEmpty()
            || PatchbayLauncher.compareVersions(got.version(), q.minVersion()) >= 0);
    }

    // ---------- the section ----------

    static final class Panel extends JPanel {
        private record Row(String id, String name, String installed, Available available, int rank) { }
        /** Something that needs the user's attention; kind orders and groups the reasons in the banner. */
        private record Problem(int kind, String text) { }
        private static final int FAILED = 0, MANIFEST = 1, INCOMPATIBLE = 2, MISSING = 3, WITHDRAWN = 4, CANT_LOAD = 5;
        /** Each kind of problem in a word or two, for the Problems column. */
        private static final String[] SHORT = { "Install failed", "Invalid manifest", "Not compatible", "Missing mod", "Withdrawn", "Can't load" };
        /** The smart lists at the top of the side panel, beside SidePanel.ALL and FAVOURITES. */
        private static final String INSTALLED = "installed", UPDATES = "updates", PROBLEMS = "problems", NEW = "new", LOCAL = "local";
        /** My gear (false): only what is installed, with Add mods; Browse (true): everything the sources offer. */
        private boolean browse;
        private final JButton addZipButton = Theme.button(PatchbayLauncher.t("Add mods…"), "secondary");

        /** Every catalogue row; rows holds the ones the side panel's choice, Author and Search let through, in display order. */
        private final List<Row> all = new ArrayList<>();
        private final List<Row> rows = new ArrayList<>();
        /** IDs of the mods marked with a star. */
        private final Set<String> favourites = SidePanel.favourites("favouriteMods");
        private final SidePanel side = new SidePanel("modsSide", key -> refilter());
        /** The list's columns by model index; the star, the mod and the switch are always shown, the rest by choice (right-click on the head). */
        private static final String[] COLS = { "star", "mod", "category", "author", "version", "released", "updated", "source", "compat", "switch", "problem", "needs" };
        private static final int STAR = 0, MOD = 1, CATEGORY = 2, AUTHOR = 3, VERSION = 4, RELEASED = 5, UPDATED = 6, SOURCE = 7, COMPAT = 8, SWITCH = 9, PROBLEM = 10, NEEDS = 11;
        private final String[] titles = { "", "Mod", PatchbayLauncher.t("Category"), PatchbayLauncher.t("Author"), PatchbayLauncher.t("Version"),
            PatchbayLauncher.t("Released"), PatchbayLauncher.t("Updated"), PatchbayLauncher.t("Source"), PatchbayLauncher.t("Compatibility"), "",
            PatchbayLauncher.t("Problems"), PatchbayLauncher.t("Requirements") };
        /** Mods Bitwig's mod loader refused, or whose error closed Bitwig (id to why): from the last start or mod check. */
        private final Map<String, String> cantLoad = new HashMap<>();
        private final javax.swing.table.TableColumn[] cols = new javax.swing.table.TableColumn[COLS.length];
        /** The column the list is sorted by ("" for the order by status: updates, installed, new) and whether downwards; a click on a column's head changes it. */
        private String sortBy = "";
        private boolean sortDown;
        /** True while the sources are being asked: what they offer for an installed mod isn't known yet. */
        private boolean loading;
        /** When each installed mod was last installed or updated: its mod.json's file time. */
        private final Map<String, Long> installedAt = new HashMap<>();
        private final Consumer<String> bitwigShown;
        /** Author: the account a mod's source belongs to (issue #6). */
        private final Theme.AuthorBox authorBox = new Theme.AuthorBox("modsAuthor", this::refilter);
        private final Theme.HintField searchField = new Theme.HintField(PatchbayLauncher.t("Search"));
        /** "N mods need attention" above the list; a click shows the Problems list. */
        private final Theme.UpdateBar problemBar = new Theme.UpdateBar(() -> side.choose(PROBLEMS));
        /** The Bitwig version when it can't be read from the system: chosen from the versions Patchbay has maps for. */
        private final JComboBox<String> bitwigBox = new JComboBox<>();
        private final JLabel bitwigLabel = Theme.label(PatchbayLauncher.t("Your Bitwig:"), Theme.text(13f), Theme.MUTED);
        private String detectedBitwig;
        private boolean detecting = true, filling;
        private Compat.Target target;
        /** The launcher is getting a map for the installed Bitwig; mapProblem: why the last try failed; getMap: try again (set by the launcher). */
        private boolean mapGetting, noMapSaid;
        private String mapProblem;
        Runnable getMap;
        private final javax.swing.Timer refilterSoon = new javax.swing.Timer(250, e -> refilter());
        private final AbstractTableModel model = new AbstractTableModel() {
            @Override public int getRowCount() { return rows.size(); }
            @Override public int getColumnCount() { return COLS.length; }
            @Override public String getColumnName(int c) { return titles[c]; }
            @Override public boolean isCellEditable(int r, int c) { return false; }
            @Override public Object getValueAt(int r, int c) { return c == 0 ? (Object) favourites.contains(rows.get(r).id()) : rows.get(r); }
        };
        /** IDs of the mods ticked in Patchbay's window, read again with the mods on disk. */
        private final Set<String> switchedOn = new HashSet<>();
        /** Mod folders whose mod.json is unsound (id to what is wrong), switched-on mods missing a mod they need (id to its name), installs that failed this session. */
        private final Map<String, String> broken = new HashMap<>(), missing = new HashMap<>(), failed = new HashMap<>();
        private final JTable table = new JTable(model);
        /** Browse: the list's rows as cards. */
        private final Store store;
        private final Theme.Card details = new Theme.Card(new BorderLayout(), Theme.FRAME);
        /** Shown over the list while two or more rows are selected. */
        private final JPanel batchBar = new Theme.Card(new FlowLayout(FlowLayout.LEFT, 8, 6), Theme.FRAME);
        private final JComponent batchRow = spaced(batchBar), problemRow = spaced(problemBar);
        private final JButton updateAllButton = Theme.button(" ", "secondary");
        private final JButton selectLink = Theme.button(" ", "link");
        private int hoverRow = -1;
        private final JButton refreshButton = Theme.button(PatchbayLauncher.t("Refresh"), "secondary");
        private final JLabel status = Theme.label(" ", Theme.text(14f), Theme.MUTED);
        /** The progress meter under the list. */
        private final Theme.Leds leds = new Theme.Leds();
        private final Consumer<Integer> updatesFound, changesMade;
        /** Manifest details by mod ID, filled in the background after the list is shown. */
        private final Map<String, Info> infos = new java.util.concurrent.ConcurrentHashMap<>();
        /** Name and version of the mods on disk, frameworks included, for the "Needs" list. */
        private final Map<String, Installed> onDisk = new HashMap<>();
        private Map<String, Available> catalog = Map.of();
        /**
         * Mods whose folder is gone from their repository, and mods their author withdrew (id to reason): not
         * offered any more, even if an old release still has the ZIP; one that is installed stays in the list,
         * marked, with no update.
         */
        private Set<String> removed = Set.of();
        private Map<String, String> withdrawn = Map.of();
        private boolean busy, notified, reloadAgain;
        /** GitHub is asked behind the catalogue kept from the last run (controls stay usable); keepScroll: the fresh list leaves the scroll alone. */
        private boolean refreshing, keepScroll;
        /** refilter's selection: what it kept last time (it scrolls only when that moves); userCleared: Esc or Clear left nothing selected, so no row is picked for the user. */
        private Set<String> lastKeep = Set.of();
        private int lastFirst = -1;
        private boolean refiltering, userCleared;
        private int infoRun;

        /** A bar over the list with the gap under it; hidden with its bar. */
        private static JComponent spaced(JComponent bar) {
            JPanel p = new JPanel(new BorderLayout());
            p.setOpaque(false);
            p.setBorder(new EmptyBorder(0, 0, 8, 0));
            p.add(bar, BorderLayout.CENTER);
            p.setVisible(false);
            return p;
        }

        private String nameOf(Row row) {
            Info info = infos.get(row.id());
            if (info != null && info.name() != null) return info.name();
            String listed = NAMES.get(row.id());
            return listed != null ? listed : row.name();
        }

        /** The account the mod's source belongs to; "" for a mod no source offers. */
        private static String ownerOf(Row row) { return row.available() == null ? "" : Theme.owner(row.available().repo()); }

        /** The author for the Author filter: from the mod's manifest, else (until it is read, or without one) the source's account. */
        private String authorOrOwner(Row row) {
            String a = authorOf(row);
            return a.isBlank() ? ownerOf(row) : a.strip();
        }

        /** The author from the mod's manifest, or "" until it has been read. */
        private String authorOf(Row row) {
            Info info = infos.get(row.id());
            return info == null || info.author() == null ? "" : info.author();
        }

        /** "0.1.9", or "0.1.9 → 0.1.10" when a newer one waits; the offered version for a mod that isn't installed. */
        private String versionLine(Row row) {
            if (row.installed() == null) return row.available() == null ? "" : row.available().version();
            return row.rank() == 0 ? row.installed() + " → " + row.available().version() : row.installed();
        }

        /** What needs attention about a mod, or null. */
        private Problem problemOf(Row r) {
            if (failed.containsKey(r.id())) return new Problem(FAILED, PatchbayLauncher.t("Install failed: ") + failed.get(r.id()));
            if (broken.containsKey(r.id())) return new Problem(MANIFEST, PatchbayLauncher.t("Invalid manifest: ") + broken.get(r.id()));
            if (r.installed() == null) return null;
            if (cantLoad.containsKey(r.id())) return new Problem(CANT_LOAD, PatchbayLauncher.t("Can't load with your Bitwig: ") + cantLoad.get(r.id()));
            if (unavailable(r)) return new Problem(INCOMPATIBLE, PatchbayLauncher.t("Not compatible with your Bitwig"));
            if (missing.containsKey(r.id())) return new Problem(MISSING, PatchbayLauncher.t("Missing required mod: ") + missing.get(r.id()));
            if (withdrawn.containsKey(r.id())) return new Problem(WITHDRAWN, PatchbayLauncher.t("Withdrawn by its author")
                + (withdrawn.get(r.id()).isEmpty() ? "" : ": " + withdrawn.get(r.id())));
            return null;
        }

        /** The short note for the second line of a row whose mod no source offers or whose repository dropped it; "" otherwise. */
        private String noteOf(Row r) {
            if (r.installed() == null) return "";
            if (r.available() == null && loading && !partOfPatchbay(r)) return ""; // its source hasn't answered yet
            if (r.available() == null) return partOfPatchbay(r) ? PatchbayLauncher.t("from Patchbay") : PatchbayLauncher.t("not in sources");
            return removed.contains(r.id()) ? PatchbayLauncher.t("removed") : "";
        }

        /** The date a mod's newest file was released (yyyy-mm-dd), or "". */
        private static String releasedOf(Row r) {
            return r.available() == null || r.available().published().length() < 10 ? "" : r.available().published().substring(0, 10);
        }

        /** What a plain text column says about a mod. */
        private String textOf(Row r, int column) {
            return switch (column) {
                case CATEGORY -> Categories.of(nameOf(r));
                case AUTHOR -> authorOrOwner(r);
                case RELEASED -> releasedOf(r);
                case UPDATED -> installedAt.containsKey(r.id()) ? java.time.Instant.ofEpochMilli(installedAt.get(r.id())).atZone(java.time.ZoneId.systemDefault()).toLocalDate().toString() : "";
                case SOURCE -> r.available() == null ? noteOf(r) : ownerOf(r) + (noteOf(r).isEmpty() ? "" : " · " + noteOf(r)); // the full repository in its tooltip
                case PROBLEM -> { Problem p = problemOf(r); yield p == null ? "" : PatchbayLauncher.t(SHORT[p.kind()]); }
                case NEEDS -> needsLine(r);
                case COMPAT -> switch (verdict(r).state()) {
                    case NATIVE -> PatchbayLauncher.t("Native");
                    case TRANSLATED -> PatchbayLauncher.t("Translated");
                    case UNAVAILABLE -> PatchbayLauncher.t("Not compatible");
                    default -> "";
                };
                default -> "";
            };
        }

        /** "needs X, Y" and "needed by Z" for an installed mod, from the manifests read; "" when neither. */
        private String needsLine(Row r) {
            Info info = infos.get(r.id());
            if (r.installed() == null || info == null) return "";
            List<String> needs = new ArrayList<>(), by = new ArrayList<>();
            for (Requirement q : info.requires()) needs.add(onDisk.containsKey(q.id()) ? withoutCategory(onDisk.get(q.id()).name()) : q.id());
            for (Row other : all) {
                Info o = infos.get(other.id());
                if (other.installed() != null && o != null && switchedOn.contains(other.id()) && o.requires().stream().anyMatch(q -> q.id().equals(r.id())))
                    by.add(withoutCategory(nameOf(other)));
            }
            String a = needs.isEmpty() ? "" : PatchbayLauncher.t("needs {x}").replace("{x}", String.join(", ", needs));
            String b = by.isEmpty() ? "" : PatchbayLauncher.t("needed by {x}").replace("{x}", String.join(", ", by));
            return a.isEmpty() ? b : b.isEmpty() ? a : a + " · " + b;
        }

        /** What Bitwig's mod loader said about mods (id to why); all: every switched-on mod was checked, so the others are fine. */
        void cantLoad(Map<String, String> failing, boolean all) {
            if (all) cantLoad.clear();
            cantLoad.putAll(failing);
            refilter();
        }

        /** The columns shown, in their order, with the widths of those that can be dragged wider: "star,mod:320,version,switch". */
        private void saveColumns() {
            StringBuilder b = new StringBuilder();
            for (var e = table.getColumnModel().getColumns(); e.hasMoreElements();) {
                javax.swing.table.TableColumn c = e.nextElement();
                int m = c.getModelIndex();
                b.append(b.length() == 0 ? "" : ",").append(COLS[m]);
                // the mod's column takes what the others leave: no width kept for it
                if (m != STAR && m != SWITCH && m != VERSION && m != MOD) b.append(':').append(c.getWidth() > 0 ? c.getWidth() : c.getPreferredWidth());
            }
            I18n.remember("gearColumns", b.toString());
        }

        /** Puts the remembered columns in the list (the star, the mod, the version and the switch when nothing is remembered). */
        private void loadColumns() {
            String kept = I18n.setting("gearColumns"); // not modsColumns: the compact table starts from its own columns
            List<String> want = new ArrayList<>(List.of((kept == null || kept.isBlank() ? "star,switch,mod,category,version,source,problem,needs" : kept).split(",")));
            javax.swing.table.TableColumnModel shown = table.getColumnModel();
            for (javax.swing.table.TableColumn c : cols) shown.removeColumn(c);
            Set<Integer> placed = new HashSet<>();
            for (String part : want) {
                String[] idWidth = part.strip().split(":");
                int m = List.of(COLS).indexOf(idWidth[0]);
                if (m < 0 || !placed.add(m)) continue;
                try { if (idWidth.length > 1 && m != MOD) cols[m].setPreferredWidth(Math.max(cols[m].getMinWidth(), Math.min(900, Integer.parseInt(idWidth[1])))); } catch (NumberFormatException none) { /* its usual width */ }
                shown.addColumn(cols[m]);
            }
            // never without these three
            if (placed.add(STAR)) { shown.addColumn(cols[STAR]); shown.moveColumn(shown.getColumnCount() - 1, 0); }
            if (placed.add(MOD)) { shown.addColumn(cols[MOD]); shown.moveColumn(shown.getColumnCount() - 1, 1); }
            if (placed.add(SWITCH)) { shown.addColumn(cols[SWITCH]); shown.moveColumn(shown.getColumnCount() - 1, 1); }
        }

        private boolean shown(int column) {
            for (var e = table.getColumnModel().getColumns(); e.hasMoreElements();) if (e.nextElement().getModelIndex() == column) return true;
            return false;
        }

        /** Right-click on a mod: what can be done with the selected mods, as in the bar and the card. */
        private JPopupMenu rowMenu() {
            JPopupMenu menu = Theme.menu();
            List<Row> chosen = selectedRows();
            if (chosen.isEmpty()) return menu;
            boolean ready = !busy && modsDir() != null;
            int n = chosen.size();
            List<Row> toInstall = chosen.stream().filter(r -> r.rank() == 2 && installable(r)).toList();
            List<Row> toUpdate = chosen.stream().filter(this::hasUpdate).toList();
            List<Row> mine = chosen.stream().filter(r -> r.installed() != null).toList();
            List<Row> on = mine.stream().filter(r -> switchedOn.contains(r.id())).toList(), off = mine.stream().filter(r -> !switchedOn.contains(r.id())).toList();
            if (!off.isEmpty()) menu.add(Theme.item(Rows.counted(PatchbayLauncher.t("Switch on"), off.size()), n == 1 ? PatchbayLauncher.t("Space") : null, ready, () -> switchMods(off, true)));
            if (!on.isEmpty()) menu.add(Theme.item(Rows.counted(PatchbayLauncher.t("Switch off"), on.size()), n == 1 ? PatchbayLauncher.t("Space") : null, ready, () -> switchMods(on, false)));
            if (!toUpdate.isEmpty()) menu.add(Theme.item(Rows.counted(PatchbayLauncher.t("Update"), toUpdate.size()), null, ready, () -> installRows(toUpdate)));
            if (!toInstall.isEmpty()) menu.add(Theme.item(Rows.counted(PatchbayLauncher.t("Install"), toInstall.size()), null, ready, () -> installRows(toInstall)));
            if (!mine.isEmpty()) menu.add(Theme.item(Rows.counted(PatchbayLauncher.t("Uninstall"), mine.size()), null, ready, () -> uninstallMods(mine)));
            if (menu.getComponentCount() > 0) menu.addSeparator();
            boolean starred = chosen.stream().allMatch(r -> favourites.contains(r.id()));
            menu.add(Theme.item(starred ? PatchbayLauncher.t("Remove from favourites") : PatchbayLauncher.t("Add to favourites"), null, true, () -> {
                for (Row r : chosen) { if (starred) favourites.remove(r.id()); else favourites.add(r.id()); }
                I18n.remember("favouriteMods", String.join(",", new TreeSet<>(favourites)));
                refilter();
            }));
            Row one = chosen.get(0);
            if (n == 1) {
                menu.addSeparator();
                if (one.available() != null) {
                    menu.add(Theme.item("Readme", null, true, () -> Platform.open("https://github.com/" + one.available().repo() + "/tree/HEAD/" + one.id() + "#readme")));
                    if (one.available().page() != null) menu.add(Theme.item(PatchbayLauncher.t("Release page"), null, true, () -> Platform.open(one.available().page())));
                }
                if (one.installed() != null && modsDir() != null)
                    menu.add(Theme.item(PatchbayLauncher.t("Show folder"), null, true, () -> Platform.open(modsDir().resolve(one.id()).toString())));
            }
            menu.addSeparator();
            menu.add(Theme.item(n == 1 ? PatchbayLauncher.t("Copy name") : PatchbayLauncher.t("Copy names"), null, true,
                () -> Rows.copy(String.join("\n", chosen.stream().map(r -> withoutCategory(nameOf(r))).toList()))));
            menu.add(Theme.item(n == 1 ? PatchbayLauncher.t("Copy ID") : PatchbayLauncher.t("Copy IDs"), null, true,
                () -> Rows.copy(String.join("\n", chosen.stream().map(Row::id).toList()))));
            return menu;
        }

        /** Right-click on the list's head: which columns to show. */
        private void chooseColumns(java.awt.event.MouseEvent e) {
            JPopupMenu menu = Theme.menu();
            for (int m : new int[] { CATEGORY, AUTHOR, VERSION, RELEASED, UPDATED, SOURCE, COMPAT, PROBLEM, NEEDS })
                menu.add(Theme.tick(titles[m], shown(m), on -> {
                    if (on) table.getColumnModel().addColumn(cols[m]);
                    else table.getColumnModel().removeColumn(cols[m]);
                    saveColumns();
                    if (!on && sortBy.equals(COLS[m])) { sortBy = ""; I18n.remember("modsOrder", ""); refilter(); } // no head left to show the sort
                }));
            menu.show(e.getComponent(), e.getX(), e.getY());
        }

        /** A click on a column's head: sorted by it, then the other way, then back to the order by status. Dates start with the newest. */
        private void sortBy(int column) {
            if (column == STAR || column == SWITCH) return;
            boolean startDown = column == RELEASED || column == UPDATED;
            if (!sortBy.equals(COLS[column])) { sortBy = COLS[column]; sortDown = startDown; }
            else if (sortDown == startDown) sortDown = !startDown;
            else sortBy = "";
            I18n.remember("modsOrder", sortBy.isEmpty() ? "" : sortBy + (sortDown ? ":desc" : ":asc"));
            refilter();
        }

        /** The heads say which column the list is sorted by, and which way. */
        private void showSort() {
            for (int m = 0; m < cols.length; m++) cols[m].setHeaderValue(titles[m] + (sortBy.equals(COLS[m]) ? (sortDown ? "  ↓" : "  ↑") : ""));
            table.getTableHeader().repaint();
        }

        /** One cell painter for the whole list: the star, the two lines, the version with its Update key, the switch or Install. */
        private final class Cells extends JComponent implements javax.swing.table.TableCellRenderer {
            static final int KEY_H = 24;
            private Row row;
            private int column, viewRow;
            private boolean selected, starred;

            @Override public Component getTableCellRendererComponent(JTable t, Object v, boolean s, boolean f, int r, int c) {
                row = rows.get(r);
                viewRow = r;
                column = c = t.convertColumnIndexToModel(c);
                selected = s;
                starred = favourites.contains(row.id());
                String tip = switch (c) {
                    case STAR -> starred ? PatchbayLauncher.t("Remove from favourites") : PatchbayLauncher.t("Add to favourites");
                    case MOD -> { Info i = infos.get(row.id()); yield i == null || i.description().isBlank() ? nameOf(row) : nameOf(row) + " — " + i.description(); }
                    case PROBLEM -> { Problem p = problemOf(row); yield p == null ? null : p.text(); }
                    case SOURCE -> row.available() == null ? null : row.available().repo();
                    case NEEDS, CATEGORY -> textOf(row, c).isEmpty() ? null : textOf(row, c);
                    case COMPAT -> verdict(row).reason().isEmpty() ? null : verdict(row).reason();
                    case SWITCH -> row.installed() == null ? null : switchedOn.contains(row.id()) ? PatchbayLauncher.t("Switched on") : PatchbayLauncher.t("Switched off");
                    default -> null;
                };
                setToolTipText(tip);
                return this;
            }

            /** The width of a key with this word, for painting it and for finding clicks on it. */
            static int keyWidth(Component c, String word) { return c.getFontMetrics(Theme.medium(12f)).stringWidth(word) + 24; }

            private void key(Graphics2D g2, String word, int x, boolean accent) {
                int w = keyWidth(this, word), y = (getHeight() - KEY_H) / 2, arc = KEY_H;
                g2.setColor(busy ? Theme.DISABLED : accent ? Theme.ACCENT : Theme.CONTROL_HOVER);
                g2.fillRoundRect(x, y, w, KEY_H, arc, arc);
                g2.setFont(Theme.medium(12f));
                FontMetrics fm = g2.getFontMetrics();
                g2.setColor(busy ? Theme.DIM : accent ? Theme.ACCENT_INK : Theme.TEXT);
                g2.drawString(word, x + 12, y + (KEY_H + fm.getAscent() - fm.getDescent()) / 2);
            }

            private static String fit(String s, FontMetrics fm, int room) {
                if (fm.stringWidth(s) <= room) return s;
                int end = s.length();
                while (end > 1 && fm.stringWidth(s.substring(0, end).stripTrailing() + "…") > room) end--;
                return s.substring(0, end).stripTrailing() + "…";
            }

            @Override protected void paintComponent(Graphics g) {
                Graphics2D g2 = (Graphics2D) g.create();
                g2.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
                g2.setRenderingHint(RenderingHints.KEY_TEXT_ANTIALIASING, RenderingHints.VALUE_TEXT_ANTIALIAS_ON);
                int w = getWidth(), h = getHeight();
                g2.setColor(Theme.rowFill(table, viewRow, selected));
                g2.fillRect(0, 0, w, h);
                boolean dim = unavailable(row);
                switch (column) {
                    case STAR -> {
                        if (selected) { g2.setColor(Theme.ACCENT); g2.fillRect(0, 0, 2, h); } // the selected row's accent edge
                        if (starred || viewRow == hoverRow)
                            Categories.icon(starred ? "favorites-filled" : "favorites", starred ? Theme.ACCENT : Theme.MUTED, 18).paintIcon(this, g2, (w - 18) / 2 + 1, (h - 18) / 2);
                    }
                    case MOD -> { // one line: the name, its category's pill when that column is hidden, the description muted after it
                        String part = shown(CATEGORY) ? "" : Categories.of(nameOf(row)), name = withoutCategory(nameOf(row));
                        Color colour = dim ? Theme.DIM : Categories.colour(part);
                        g2.setFont(Theme.text(11f));
                        FontMetrics cm = g2.getFontMetrics();
                        int chipW = part.isEmpty() ? 0 : cm.stringWidth(part) + 16 + 16, x = 8;
                        g2.setFont(Theme.medium(13f));
                        FontMetrics fm = g2.getFontMetrics();
                        int base = (h + fm.getAscent() - fm.getDescent()) / 2;
                        String shown = fit(name, fm, Math.max(40, w - x - chipW - 16));
                        g2.setColor(dim ? Theme.MUTED : Theme.STRONG);
                        g2.drawString(shown, x, base);
                        int end = x + fm.stringWidth(shown);
                        if (chipW > 0) { // the category: a small pill in its colour, with its icon
                            int cx = end + 8, cy = (h - 18) / 2;
                            g2.setColor(new Color(colour.getRed(), colour.getGreen(), colour.getBlue(), Theme.light() ? 30 : 44));
                            g2.fillRoundRect(cx, cy, chipW, 18, 18, 18);
                            Categories.icon(Categories.find(part).icon(), colour, 12).paintIcon(this, g2, cx + 7, cy + 3);
                            g2.setFont(Theme.text(11f));
                            g2.setColor(colour);
                            g2.drawString(part, cx + 23, cy + (18 + cm.getAscent() - cm.getDescent()) / 2);
                            end = cx + chipW;
                        }
                        Info info = infos.get(row.id());
                        String about = info == null ? "" : info.description().strip().split("\\R", 2)[0];
                        g2.setFont(Theme.text(12f));
                        FontMetrics sm = g2.getFontMetrics();
                        if (!about.isEmpty() && w - end - 22 > 140) { // only where it says something, not "Keeps…"
                            g2.setColor(dim ? Theme.DIM : Theme.MUTED);
                            g2.drawString(fit(about, sm, w - end - 22), end + 12, base);
                        }
                    }
                    case PROBLEM -> {
                        Problem p = problemOf(row);
                        if (p != null) {
                            Theme.glyph("problem", Theme.FAULT_TEXT).paintIcon(this, g2, 4, (h - 20) / 2);
                            g2.setFont(Theme.text(12f));
                            FontMetrics fm = g2.getFontMetrics();
                            g2.setColor(Theme.FAULT_TEXT);
                            g2.drawString(fit(PatchbayLauncher.t(SHORT[p.kind()]), fm, w - 32), 28, (h + fm.getAscent() - fm.getDescent()) / 2);
                        }
                    }
                    case VERSION -> {
                        boolean update = row.rank() == 0 && !dim;
                        String word = PatchbayLauncher.t("Update");
                        int keyW = update ? keyWidth(this, word) + 8 : 0;
                        g2.setFont(Theme.mono(12f));
                        FontMetrics fm = g2.getFontMetrics();
                        g2.setColor(dim ? Theme.DIM : update ? Theme.TEXT : row.installed() == null ? Theme.MUTED : Theme.SOFT);
                        // is there a newer one? not known until its source answers: the version, then "checking…" dimmed
                        boolean checking = loading && row.installed() != null && row.available() == null && !partOfPatchbay(row);
                        int base = (h + fm.getAscent() - fm.getDescent()) / 2;
                        String version = fit(versionLine(row), fm, w - 10 - keyW - 4);
                        g2.drawString(version, 10, base);
                        if (update) key(g2, word, w - keyW, true);
                        else if (checking) {
                            g2.setFont(Theme.text(11f));
                            g2.setColor(Theme.DIM);
                            int x = 10 + fm.stringWidth(version) + 6;
                            if (w - x - 4 > 20) g2.drawString(fit(PatchbayLauncher.t("checking…"), g2.getFontMetrics(), w - x - 4), x, base);
                        }
                    }
                    case CATEGORY, AUTHOR, RELEASED, UPDATED, SOURCE, COMPAT, NEEDS -> {
                        boolean mono = column == RELEASED || column == UPDATED;
                        g2.setFont(mono ? Theme.mono(12f) : Theme.text(12f));
                        FontMetrics fm = g2.getFontMetrics();
                        g2.setColor(dim ? Theme.DIM : column == CATEGORY ? Categories.colour(Categories.of(nameOf(row))) : Theme.MUTED);
                        g2.drawString(fit(textOf(row, column), fm, w - 14), 10, (h + fm.getAscent() - fm.getDescent()) / 2);
                    }
                    default -> {
                        // on or off comes from the disk, so it shows while the sources load
                        if (row.installed() != null) Theme.paintSwitch(g2, (w - 36) / 2, (h - 20) / 2, switchedOn.contains(row.id()), !busy);
                        else if (installable(row)) {
                            String word = PatchbayLauncher.t("Install");
                            key(g2, word, w - keyWidth(this, word) - 14, false);
                        }
                    }
                }
                g2.dispose();
            }
        }

        /** updatesFound gets the number of installed mods with a newer version each time the list is rebuilt; changesMade the number of mods just switched, installed, updated or removed. */
        Panel(Consumer<Integer> updatesFound, Consumer<Integer> changesMade, Consumer<String> bitwigShown) {
            super(new BorderLayout());
            this.bitwigShown = bitwigShown;
            this.updatesFound = updatesFound;
            this.changesMade = changesMade;
            Theme.styleTable(table);
            table.setRowHeight(36); // compact: one line a mod
            table.setSelectionMode(ListSelectionModel.MULTIPLE_INTERVAL_SELECTION);
            Cells cells = new Cells();
            int[] widths = { 34, 300, 104, 120, 120, 96, 96, 120, 110, 0, 124, 160 }, mins = { 34, 110, 50, 60, 120, 92, 92, 50, 108, 0, 36, 50 }; // all fit a small window
            for (int c = 0; c < COLS.length; c++) {
                cols[c] = table.getColumnModel().getColumn(c);
                cols[c].setCellRenderer(cells);
                cols[c].setPreferredWidth(widths[c]);
                cols[c].setMinWidth(mins[c]); // a narrow list squeezes the mod's column, not a date into "2026-…"
            }
            fix(STAR, 34);
            fix(VERSION, 120);
            fix(SWITCH, 56); // My gear lists installed mods only: a switch, no Install key
            loadColumns();
            table.getTableHeader().setReorderingAllowed(true); // drag a head to move its column
            SidePanel.starClicks(table, STAR, r -> rows.get(r).id(), favourites, "favouriteMods", this::refilter);
            Rows.menuOn(table, this::rowMenu);
            table.getSelectionModel().addListSelectionListener(e -> {
                if (e.getValueIsAdjusting()) return;
                if (!refiltering) userCleared = table.getSelectedRowCount() == 0;
                showSelected();
                refreshButtons();
            });
            // the switch, Install and Update sit in the row: a click on them acts on that mod
            Theme.onClick(table, e -> {
                int r = table.rowAtPoint(e.getPoint()), at = table.columnAtPoint(e.getPoint());
                if (r < 0 || at < 0 || busy || !SwingUtilities.isLeftMouseButton(e)) return;
                Row row = rows.get(r);
                Rectangle cell = table.getCellRect(r, at, false);
                int c = table.convertColumnIndexToModel(at);
                if (c == SWITCH && row.installed() != null) switchMods(List.of(row), !switchedOn.contains(row.id()));
                else if (c == SWITCH && installable(row)) installRows(List.of(row));
                else if (c == VERSION && row.rank() == 0 && !unavailable(row)
                    && e.getX() >= cell.x + cell.width - Cells.keyWidth(table, PatchbayLauncher.t("Update")) - 8) installRows(List.of(row));
            });
            // Space flips the selected mods' switch, as it does a switch that has the focus
            table.getInputMap(JComponent.WHEN_FOCUSED).put(KeyStroke.getKeyStroke(java.awt.event.KeyEvent.VK_SPACE, 0), "switchMod");
            table.getActionMap().put("switchMod", new AbstractAction() {
                @Override public void actionPerformed(java.awt.event.ActionEvent e) {
                    List<Row> mine = selectedRows().stream().filter(r -> r.installed() != null).toList();
                    if (!busy) switchMods(mine, mine.stream().noneMatch(r -> switchedOn.contains(r.id())));
                }
            });
            table.getInputMap(JComponent.WHEN_FOCUSED).put(KeyStroke.getKeyStroke(java.awt.event.KeyEvent.VK_A, Toolkit.getDefaultToolkit().getMenuShortcutKeyMaskEx()), "selectAll");
            // Esc lets go of the selection
            table.getInputMap(JComponent.WHEN_FOCUSED).put(KeyStroke.getKeyStroke(java.awt.event.KeyEvent.VK_ESCAPE, 0), "clearSelection");
            // a click on a column's head sorts by it; a right-click chooses the columns; a drag moves or widens one (remembered)
            table.getTableHeader().addMouseListener(new java.awt.event.MouseAdapter() {
                @Override public void mouseClicked(java.awt.event.MouseEvent e) {
                    int c = table.getTableHeader().columnAtPoint(e.getPoint());
                    if (c < 0 || !SwingUtilities.isLeftMouseButton(e) || table.getTableHeader().getCursor().getType() == Cursor.E_RESIZE_CURSOR) return;
                    if (table.convertColumnIndexToModel(c) != STAR) sortBy(table.convertColumnIndexToModel(c));
                }
                @Override public void mousePressed(java.awt.event.MouseEvent e) { if (e.isPopupTrigger()) chooseColumns(e); }
                @Override public void mouseReleased(java.awt.event.MouseEvent e) { if (e.isPopupTrigger()) chooseColumns(e); else saveColumns(); }
            });
            table.getTableHeader().setToolTipText(PatchbayLauncher.t("Click a column's head to sort; right-click to choose the columns"));
            Theme.focusSearch(this, searchField);

            details.setBorder(new EmptyBorder(18, 18, 18, 18));
            batchBar.setBorder(new EmptyBorder(0, 6, 0, 6));
            problemBar.head = n -> n == 1 ? PatchbayLauncher.t("1 mod needs attention")
                : PatchbayLauncher.t("{n} mods need attention").replace("{n}", String.valueOf(n));

            refilterSoon.setRepeats(false);
            String order = I18n.setting("modsOrder");
            if (order == null) order = switch (String.valueOf(I18n.setting("modsSort"))) { case "1" -> "category:asc"; case "2" -> "released:desc"; default -> ""; }; // the choice kept before the columns could be chosen
            sortBy = List.of(COLS).contains(order.split(":")[0]) ? order.split(":")[0] : "";
            sortDown = order.endsWith(":desc");
            bitwigBox.setPreferredSize(new Dimension(120, 32));
            bitwigBox.getAccessibleContext().setAccessibleName(PatchbayLauncher.t("Your Bitwig"));
            bitwigBox.addActionListener(e -> {
                if (filling || bitwigBox.getSelectedIndex() < 0) return;
                I18n.remember("modsBitwig", bitwigBox.getSelectedIndex() == 0 ? "" : String.valueOf(bitwigBox.getSelectedItem()));
                rebuild();
            });
            bitwigLabel.setVisible(false);
            bitwigBox.setVisible(false);
            searchField.setPreferredSize(new Dimension(220, 32));
            searchField.getDocument().addDocumentListener(new javax.swing.event.DocumentListener() {
                @Override public void insertUpdate(javax.swing.event.DocumentEvent e) { refilter(); }
                @Override public void removeUpdate(javax.swing.event.DocumentEvent e) { refilter(); }
                @Override public void changedUpdate(javax.swing.event.DocumentEvent e) { refilter(); }
            });
            JPanel tools = Theme.toolbar(8, authorBox, searchField, addZipButton);
            addZipButton.setToolTipText(PatchbayLauncher.t("Install mods from ZIP files on this computer, like Add Mod in Patchbay"));
            addZipButton.addActionListener(e -> addZips());
            store = new Store("mods", table, this::card, r -> { if (!busy && modsDir() != null) installRows(List.of(rows.get(r))); }, this::rowMenu, this::refilter);
            store.filters(authorBox, true);
            Store.askRecommended(this::refilter);
            JComponent list = Rows.listWith(table, store, problemRow, batchRow);
            JComponent body = Theme.split(store.tools(tools), Theme.row(8, selectLink, updateAllButton), SidePanel.beside(side, list), Theme.row(8, bitwigLabel, bitwigBox), refreshButton, details,
                status, null, null, leds);
            add(Theme.listPage(PatchbayLauncher.t("Mods"), null, null, body, null, null), BorderLayout.CENTER);

            updateAllButton.addActionListener(e -> installRows(all.stream().filter(r -> r.rank() == 0 && !unavailable(r)).toList()));
            refreshButton.addActionListener(e -> { PatchbayLauncher.refreshNow(); reload(); });
            updateAllButton.setVisible(false);
            selectLink.setCursor(Cursor.getPredefinedCursor(Cursor.HAND_CURSOR));
            selectLink.setToolTipText(PatchbayLauncher.t("Select every mod in this list, or clear the selection (Cmd/Ctrl+A, Esc)"));
            selectLink.addActionListener(e -> {
                if (table.getSelectedRowCount() > 1) table.clearSelection();
                else { table.requestFocusInWindow(); table.selectAll(); }
            });
            // the star of a mod that is not a favourite shows only under the pointer
            java.awt.event.MouseAdapter hover = new java.awt.event.MouseAdapter() {
                @Override public void mouseMoved(java.awt.event.MouseEvent e) {
                    int r = table.rowAtPoint(e.getPoint()), c = table.columnAtPoint(e.getPoint());
                    table.setCursor(Cursor.getPredefinedCursor(r >= 0 && c >= 0 && table.convertColumnIndexToModel(c) == STAR ? Cursor.HAND_CURSOR : Cursor.DEFAULT_CURSOR));
                    if (r != hoverRow) { hoverRow = r; table.repaint(); }
                }
                @Override public void mouseExited(java.awt.event.MouseEvent e) { if (hoverRow != -1) { hoverRow = -1; table.repaint(); } }
            };
            table.addMouseMotionListener(hover);
            table.addMouseListener(hover);
            Theme.rehover(table, hover);
            showSelected();
            refreshButtons();
        }

        private void fix(int column, int width) {
            cols[column].setMinWidth(width);
            cols[column].setMaxWidth(width);
        }

        /** The selected rows, in the list's order. */
        private List<Row> selectedRows() {
            List<Row> out = new ArrayList<>();
            for (int r : table.getSelectedRows()) if (r < rows.size()) out.add(rows.get(r));
            return out;
        }

        private Path modsDir() {
            String v = PatchbayLauncher.currentVersion();
            return v == null ? null : PatchbayLauncher.folderOf(v).resolve("mods");
        }

        private String bundledFor;
        private Set<String> bundledIds = Set.of();

        /** The mod came with the Patchbay in use: other mods, devices and themes need it. */
        private boolean partOfPatchbay(Row row) {
            String v = PatchbayLauncher.currentVersion();
            if (v == null) return false;
            if (!v.equals(bundledFor)) {
                bundledIds = bundled(PatchbayLauncher.folderOf(v));
                bundledFor = v;
            }
            return bundledIds.contains(row.id());
        }

        /** A warning that some of the chosen mods are part of Patchbay, or "". */
        private String patchbayWarning(List<Row> chosen) {
            List<String> parts = chosen.stream().filter(this::partOfPatchbay).map(this::nameOf).toList();
            if (parts.isEmpty()) return "";
            return PatchbayLauncher.t("Careful, part of Patchbay: ") + shortList(parts) + "\n"
                + PatchbayLauncher.t("They came with Patchbay and other mods, devices and themes need them. Without them those may stop working. You can bring them back in Settings → Patchbay (BML) (Restore Patchbay's mods).") + "\n\n";
        }

        private boolean installable(Row r) { return r.rank() != 1 && r.available() != null && !unavailable(r); }

        // ---------- compatibility with the user's Bitwig ----------

        /** The Bitwig the list is checked against: read from the system, else the one chosen in the list. */
        private String bitwig() {
            if (detectedBitwig != null) return detectedBitwig;
            Object chosen = I18n.setting("modsBitwig");
            return chosen == null || String.valueOf(chosen).isBlank() ? null : String.valueOf(chosen);
        }

        private Compat.Verdict verdict(Row row) {
            Info info = infos.get(row.id());
            String version = bitwig();
            if (version != null && target == null) return Compat.check(null, version, Platform.suffix(), null, null, null);
            if (info == null) return new Compat.Verdict(Compat.State.UNKNOWN, "");
            return Mods.verdict(target, version, Platform.suffix(), info);
        }

        /** Gone from its repository: removed, or withdrawn by its author. */
        private boolean gone(Row row) {
            return removed.contains(row.id()) || withdrawn.containsKey(row.id());
        }

        /**
         * Once per mod: installed and switched-on mods their author withdrew are offered to be switched off
         * (with the reason); installed mods removed from their repository get one notice.
         */
        private void askAboutGone() {
            Set<String> asked = new HashSet<>(List.of(String.valueOf(I18n.setting("modsGoneSeen")).split(",")));
            List<Row> pulled = all.stream().filter(r -> r.installed() != null && withdrawn.containsKey(r.id()) && switchedOn.contains(r.id()) && !asked.contains(r.id())).toList();
            List<Row> fresh = all.stream().filter(r -> r.installed() != null && removed.contains(r.id()) && !withdrawn.containsKey(r.id()) && !asked.contains(r.id())).toList();
            if (pulled.isEmpty() && fresh.isEmpty()) return;
            for (Row r : pulled) asked.add(r.id());
            for (Row r : fresh) asked.add(r.id());
            asked.remove("null");
            I18n.remember("modsGoneSeen", String.join(",", asked));
            if (!fresh.isEmpty()) {
                String text = PatchbayLauncher.t("Removed from their repository (still work, no updates): ") + named(fresh);
                status.setText(text);
                PatchbayLauncher.notifyUser(text);
            }
            if (pulled.isEmpty()) return;
            StringBuilder why = new StringBuilder();
            for (Row r : pulled) why.append("\n• ").append(withoutCategory(nameOf(r))).append(withdrawn.get(r.id()).isEmpty() ? "" : ": " + withdrawn.get(r.id()));
            Object[] choice = { PatchbayLauncher.t("Switch off"), PatchbayLauncher.t("Keep") };
            int pick = JOptionPane.showOptionDialog(this, Theme.message(PatchbayLauncher.t("The author withdrew because of problems:") + why
                    + "\n\n" + PatchbayLauncher.t("Switch off now? The files stay on disk; you can switch them on or uninstall them later.")),
                "fatyzzz Launcher", JOptionPane.YES_NO_OPTION, JOptionPane.WARNING_MESSAGE, null, choice, choice[0]);
            if (pick == 0) switchMods(pulled, false);
        }

        /** The launcher started or ended getting a map for the installed Bitwig (problem: why it failed, else null). */
        void mapState(boolean getting, String problem) {
            mapGetting = getting;
            mapProblem = problem;
            rebuild();
        }

        /** No map for the Bitwig in hand yet, in words: being got, failed (and why), or just missing. */
        private String noMapText(Compat.Verdict v) {
            String mine = bitwig() + " · " + Compat.platformName(Platform.suffix());
            if (detectedBitwig == null) return v.reason(); // a Bitwig chosen by hand: the launcher gets maps only for the installed one
            if (mapGetting) return PatchbayLauncher.t("No map for Bitwig {mine} yet: getting one…").replace("{mine}", mine);
            if (mapProblem != null) return v.reason() + " " + PatchbayLauncher.t("Getting one failed:") + " " + PatchbayLauncher.shortPaths(mapProblem);
            return v.reason();
        }

        private boolean unavailable(Row row) {
            return verdict(row).state() == Compat.State.UNAVAILABLE;
        }

        private static <T extends JComponent> T left(T l) {
            l.setAlignmentX(LEFT_ALIGNMENT);
            return l;
        }

        /** A line of the card as wide as the card and as tall as it asks. */
        private static <T extends JComponent> T line(T c) {
            c.setAlignmentX(LEFT_ALIGNMENT);
            c.setMaximumSize(new Dimension(Integer.MAX_VALUE, c.getPreferredSize().height));
            return c;
        }

        private JButton small(String text, String kind, Runnable action) {
            JButton b = Theme.button(text, kind);
            b.putClientProperty("small", true);
            b.setEnabled(!busy && modsDir() != null);
            b.addActionListener(e -> action.run());
            return b;
        }

        private void installAnyway(Row row) {
            int answer = JOptionPane.showConfirmDialog(this, PatchbayLauncher.t("This mod won't run on your Bitwig, and Patchbay will show it as not available. Install it anyway?"),
                "fatyzzz Launcher", JOptionPane.OK_CANCEL_OPTION, JOptionPane.WARNING_MESSAGE);
            if (answer == JOptionPane.OK_OPTION) installRows(List.of(row));
        }

        /** The side card: what the selected mod is, its version and switch, what it does and needs. */
        private void showSelected() {
            details.removeAll();
            JPanel col = new Theme.Column();
            int r = table.getSelectionModel().getLeadSelectionIndex();
            if (r < 0 || !table.isRowSelected(r)) r = table.getSelectedRow();
            details.fadeInFor(r < 0 || r >= rows.size() ? "" : rows.get(r).id()); // a new pick fades in, a refresh does not
            if (r < 0 || r >= rows.size()) {
                col.add(left(Theme.wrapped(PatchbayLauncher.t("Click a mod in the list to see what it does and needs."), 190, Theme.MUTED, 13f)));
                details.add(col, BorderLayout.NORTH);
                details.revalidate();
                details.repaint();
                return;
            }
            Row row = rows.get(r);
            Info info = infos.get(row.id());
            String name = withoutCategory(nameOf(row));
            String part = Categories.of(nameOf(row));
            if (!part.isEmpty()) {
                JLabel heading = Theme.label(part, Theme.text(13f), Categories.colour(part));
                heading.setIcon(Categories.icon(Categories.find(part).icon(), Categories.colour(part), 16));
                heading.setIconTextGap(6);
                col.add(left(heading));
                col.add(Box.createVerticalStrut(4));
            }
            JLabel title = Theme.wrapped(name, 190, Theme.TEXT, 20f);
            title.setFont(Theme.bold(20f));
            col.add(left(title));
            String by = authorOrOwner(row);
            if (!by.isEmpty()) {
                col.add(Box.createVerticalStrut(2));
                col.add(left(Theme.label(by, Theme.text(13f), Theme.MUTED)));
            }
            col.add(Box.createVerticalStrut(12));

            // the version, with the switch at the card's edge
            JPanel versionRow = new JPanel(new BorderLayout(8, 0));
            versionRow.setOpaque(false);
            String state = row.installed() == null ? PatchbayLauncher.t("Not installed")
                : switchedOn.contains(row.id()) ? PatchbayLauncher.t("Switched on") : PatchbayLauncher.t("Switched off");
            JPanel versionText = new JPanel(new GridLayout(0, 1, 0, 2));
            versionText.setOpaque(false);
            versionText.add(Theme.label(versionLine(row).isEmpty() ? " " : versionLine(row), Theme.mono(13f), Theme.TEXT));
            versionText.add(Theme.label(state, Theme.text(12f), Theme.MUTED));
            versionRow.add(versionText, BorderLayout.CENTER);
            if (row.installed() != null) {
                Theme.Switch sw = new Theme.Switch(switchedOn.contains(row.id()), PatchbayLauncher.t("Switch this mod on or off"),
                    on -> { switchMods(List.of(row), on); SwingUtilities.invokeLater(this::showSelected); });
                sw.setEnabled(!busy && modsDir() != null);
                JPanel hold = new JPanel(new GridBagLayout());
                hold.setOpaque(false);
                hold.add(sw);
                versionRow.add(hold, BorderLayout.EAST);
            }
            col.add(line(versionRow));
            col.add(Box.createVerticalStrut(10));

            Compat.Verdict v = verdict(row);
            JPanel actions = new JPanel(new FlowLayout(FlowLayout.LEFT, 0, 0));
            actions.setOpaque(false);
            List<JButton> keys = new ArrayList<>();
            if (row.rank() == 0 && !unavailable(row)) keys.add(small(PatchbayLauncher.t("Update"), "primary", () -> installRows(List.of(row))));
            if (row.rank() == 2 && installable(row)) keys.add(small(PatchbayLauncher.t("Install"), "primary", () -> installRows(List.of(row))));
            if (v.state() == Compat.State.UNAVAILABLE && row.rank() != 1 && row.available() != null)
                keys.add(small(PatchbayLauncher.t("Install anyway"), "secondary", () -> installAnyway(row)));
            if (row.installed() != null) keys.add(small(PatchbayLauncher.t("Uninstall"), "danger", () -> uninstallMods(List.of(row))));
            for (JButton k : keys) {
                if (actions.getComponentCount() > 0) actions.add(Box.createHorizontalStrut(8));
                actions.add(k);
            }
            if (!keys.isEmpty()) {
                col.add(line(actions));
                col.add(Box.createVerticalStrut(14));
            }

            Problem problem = problemOf(row);
            if (problem != null && problem.kind() != INCOMPATIBLE && problem.kind() != WITHDRAWN) { // those two have their own boxes below
                col.add(left(Theme.wrapped(problem.text(), 180, Theme.FAULT_TEXT, 13f)));
                col.add(Box.createVerticalStrut(12));
            }
            if (row.installed() != null && row.available() == null && partOfPatchbay(row)) {
                col.add(Theme.bundledNote(166));
                col.add(Box.createVerticalStrut(12));
            } else if (row.installed() != null && row.available() == null && loading) { // its source hasn't answered yet
                col.add(left(Theme.label(PatchbayLauncher.t("checking…"), Theme.text(13f), Theme.MUTED)));
                col.add(Box.createVerticalStrut(12));
            } else if (row.installed() != null && row.available() == null && !broken.containsKey(row.id())) {
                col.add(Theme.outsideNote(166));
                col.add(Box.createVerticalStrut(12));
            } else if (row.installed() != null && gone(row)) {
                col.add(Theme.goneNote(withdrawn.containsKey(row.id()), withdrawn.get(row.id()), PatchbayLauncher.t("This mod"), 166));
                col.add(Box.createVerticalStrut(12));
            }
            if (info != null && !info.description().isEmpty()) {
                col.add(left(Theme.wrapped(info.description(), 180, Theme.SOFT, 14f)));
                col.add(Box.createVerticalStrut(10));
            }
            // the launcher reads only a mod's manifest, so its readme opens in the browser
            if (row.available() != null) {
                JPanel links = new JPanel(new FlowLayout(FlowLayout.LEFT, 0, 0));
                links.setOpaque(false);
                String readme = "https://github.com/" + row.available().repo() + "/tree/HEAD/" + row.id() + "#readme", page = row.available().page();
                JButton open = small("Readme", "secondary", () -> Platform.open(readme));
                open.setEnabled(true);
                links.add(open);
                if (page != null) {
                    JButton release = small(PatchbayLauncher.t("Release page"), "secondary", () -> Platform.open(page));
                    release.setEnabled(true);
                    links.add(Box.createHorizontalStrut(8));
                    links.add(release);
                }
                col.add(line(links));
                col.add(Box.createVerticalStrut(14));
            }
            if (info != null && !info.requires().isEmpty()) {
                col.add(left(Theme.label(PatchbayLauncher.t("Needs"), Theme.bold(13f), Theme.TEXT)));
                col.add(Box.createVerticalStrut(6));
                for (Requirement q : info.requires()) {
                    Installed got = onDisk.get(q.id());
                    boolean ok = met(q, onDisk);
                    String label = NAMES.getOrDefault(q.id(), got != null ? got.name() : q.id());
                    JLabel mark = ok && !switchedOn.contains(q.id()) ? Theme.label(PatchbayLauncher.t("switched off"), Theme.text(12f), Theme.MUTED)
                        : ok ? new JLabel(Theme.glyph("installed", Theme.ACCENT))
                        : got != null ? Theme.label(PatchbayLauncher.t("too old"), Theme.text(12f), Theme.FAULT_TEXT)
                        : catalog.containsKey(q.id()) ? Theme.label(PatchbayLauncher.t("will be added"), Theme.text(12f), Theme.MUTED)
                        : Theme.label(PatchbayLauncher.t("missing"), Theme.text(12f), Theme.FAULT_TEXT);
                    JPanel need = new JPanel(new BorderLayout(8, 0));
                    need.setOpaque(false);
                    JLabel n = new JLabel(Theme.twoTone(label) + (q.minVersion() == null ? "" : "  " + q.minVersion() + "+"));
                    n.setFont(Theme.text(13f));
                    n.setForeground(Theme.TEXT);
                    need.add(n, BorderLayout.CENTER);
                    need.add(mark, BorderLayout.EAST);
                    need.setAlignmentX(LEFT_ALIGNMENT);
                    need.setMaximumSize(new Dimension(Integer.MAX_VALUE, 24));
                    col.add(need);
                    col.add(Box.createVerticalStrut(4));
                }
                col.add(Box.createVerticalStrut(10));
            }
            if (v.state() == Compat.State.NO_MAP) {
                // not the mod's fault: a neutral box, with a way to get the map when the launcher isn't already at it
                JPanel box = new Theme.Card(new BorderLayout(0, 6), Theme.WELL);
                box.setBorder(new EmptyBorder(10, 12, 10, 12));
                box.add(Theme.label(PatchbayLauncher.t("No map for your Bitwig yet"), Theme.bold(13f), Theme.TEXT), BorderLayout.NORTH);
                JLabel words = Theme.wrapped(noMapText(v), 166, Theme.SOFT, 13f);
                box.add(words, BorderLayout.CENTER);
                String mapError = mapGetting || detectedBitwig == null ? null : mapProblem;
                boolean getKey = !mapGetting && detectedBitwig != null && getMap != null && PatchbayLauncher.currentVersion() != null;
                if (mapError != null) words.setToolTipText("<html><body style='width:420px'>" + mapError.replace("&", "&amp;").replace("<", "&lt;") + "</body></html>");
                if (getKey || mapError != null) {
                    JPanel keyRow = new JPanel(new FlowLayout(FlowLayout.LEFT, 0, 0));
                    keyRow.setOpaque(false);
                    if (getKey) keyRow.add(small(PatchbayLauncher.t("Get a map"), "secondary", getMap));
                    if (mapError != null) { // the full words, paths and all, for a bug report
                        JButton copy = Theme.button(PatchbayLauncher.t("Copy details"), "link");
                        copy.addActionListener(e -> Toolkit.getDefaultToolkit().getSystemClipboard().setContents(new java.awt.datatransfer.StringSelection(mapError), null));
                        keyRow.add(Box.createHorizontalStrut(12));
                        keyRow.add(copy);
                    }
                    box.add(keyRow, BorderLayout.SOUTH);
                }
                col.add(line(box));
                col.add(Box.createVerticalStrut(12));
            } else if (v.state() != Compat.State.UNKNOWN) {
                boolean ok = v.state() != Compat.State.UNAVAILABLE;
                JPanel box = new Theme.Card(new BorderLayout(0, 6), Theme.WELL);
                box.setBorder(ok ? new EmptyBorder(10, 12, 10, 12)
                    : BorderFactory.createCompoundBorder(BorderFactory.createLineBorder(Theme.FAULT_TEXT, 1, true), new EmptyBorder(10, 12, 10, 12)));
                String verdictText = ok ? PatchbayLauncher.t("Compatible with your Bitwig")
                    : PatchbayLauncher.t("Not compatible with your Bitwig");
                JLabel head = Theme.label(verdictText, Theme.bold(13f), ok ? Theme.TEXT : Theme.FAULT_TEXT);
                head.setIcon(ok ? Theme.glyph("installed", Theme.ACCENT) : Theme.glyph("problem", Theme.FAULT_TEXT));
                box.add(head, BorderLayout.NORTH);
                String why = v.state() == Compat.State.NATIVE ? PatchbayLauncher.t("Built for exactly your Bitwig.") : v.reason();
                box.add(Theme.wrapped(why, 166, Theme.SOFT, 13f), BorderLayout.CENTER);
                col.add(line(box));
                col.add(Box.createVerticalStrut(12));
            }
            List<String[]> facts = new ArrayList<>();
            if (info != null && info.builtFor() != null && !info.builtFor().isBlank())
                facts.add(new String[] { PatchbayLauncher.t("Built for"), "Bitwig " + info.builtFor()
                    + (info.builtPlatform() == null ? "" : " · " + Compat.platformName(info.builtPlatform())) });
            if (bitwig() != null) facts.add(new String[] { PatchbayLauncher.t("Your Bitwig"), bitwig() + " · " + Compat.platformName(Platform.suffix()) });
            if (row.available() != null) {
                if (row.available().published().length() >= 10)
                    facts.add(new String[] { PatchbayLauncher.t("Released"), row.available().published().substring(0, 10), "mono" });
                facts.add(new String[] { PatchbayLauncher.t("Source"), row.available().repo() });
            }
            if (!facts.isEmpty()) col.add(line(Theme.facts(facts.toArray(new String[0][]))));
            JScrollPane scroll = new JScrollPane(col);
            scroll.setBorder(BorderFactory.createEmptyBorder());
            scroll.setOpaque(false);
            scroll.getViewport().setOpaque(false);
            scroll.setHorizontalScrollBarPolicy(ScrollPaneConstants.HORIZONTAL_SCROLLBAR_NEVER);
            details.add(scroll, BorderLayout.CENTER);
            details.revalidate();
            details.repaint();
        }

        /** Fills in names, descriptions and needs: from the mod on disk when installed, else from its repository. */
        private void loadInfos() {
            int run = ++infoRun;
            List<Available> todo = new ArrayList<>(catalog.values());
            Path mods = modsDir();
            new Thread(() -> PatchbayLauncher.each(todo, a -> {
                    if (run != infoRun || infos.containsKey(a.id())) return a;
                    Info local = mods == null ? null : localInfo(mods.resolve(a.id()));
                    Info info = local != null ? local : fetchInfo(a, target == null ? null : target.build().key());
                    if (info == null) return a;
                    infos.put(a.id(), info);
                    Sources.authorSeen(a.repo(), "mod:" + a.id(), info.author());
                    SwingUtilities.invokeLater(() -> {
                        for (int r = 0; r < rows.size(); r++) {
                            if (!rows.get(r).id().equals(a.id())) continue;
                            model.fireTableRowsUpdated(r, r);
                            if (table.getSelectedRow() == r) showSelected();
                        }
                        refilterSoon.restart();
                    });
                    return a;
            }), "mods-info").start();
        }

        /** Fetches the catalogue again and rebuilds the list. */
        void reload() {
            if (busy || refreshing) { reloadAgain = true; return; }
            reloadAgain = false;
            if (modsDir() == null) {
                rows.clear();
                model.fireTableDataChanged();
                setBusy(false, PatchbayLauncher.t("Install Patchbay in Settings → Patchbay (BML) first."));
                return;
            }
            loading = true;
            // the first time, the catalogue kept from the last run shows at once and GitHub is asked behind it
            ListCache.Kept<Available> kept = catalog.isEmpty() ? ListCache.read("mods", Sources.MODS, Available.class) : null;
            boolean first = catalog.isEmpty() && kept == null; // nothing shown yet: each source's mods appear as it answers
            if (kept != null) {
                Map<String, Available> c = new TreeMap<>();
                for (Available a : kept.items()) c.put(a.id(), a);
                catalog = c;
                removed = ListCache.set(kept.extra().get("removed"));
                withdrawn = ListCache.texts(kept.extra().get("withdrawn"));
                refreshing = true;
                status.setText(PatchbayLauncher.t("Updating…"));
                leds.run();
                rebuild();
                ListCache.timing("mods from the kept list", all.size());
            } else {
                setBusy(true, PatchbayLauncher.t("Loading the mod list…"));
                if (first) rebuild(); // the installed mods at once, from the disk
            }
            new Thread(() -> {
                try {
                    String version = Compat.norm(Platform.bitwigVersion());
                    Compat.installed(); // reads the jar once here, off the UI thread
                    Set<String> gone = new HashSet<>();
                    Map<String, String> pulled = new HashMap<>();
                    Map<String, Available> found = fetchCatalog(gone, pulled, part -> {
                        Set<String> goneNow = new HashSet<>(gone);
                        Map<String, String> pulledNow = new HashMap<>(pulled);
                        SwingUtilities.invokeLater(() -> { if (busy && first) { catalog = part; removed = goneNow; withdrawn = pulledNow; rebuild(); } });
                    });
                    boolean stale = ListCache.cutOff();
                    if (!stale) ListCache.save("mods", Sources.MODS, List.copyOf(found.values()), Map.of("removed", List.copyOf(gone), "withdrawn", pulled));
                    String note = stale && kept != null ? ListCache.offlineNote(kept.saved()) : Connection.trouble();
                    SwingUtilities.invokeLater(() -> {
                        detectedBitwig = version; detecting = false; loading = false; catalog = found; removed = gone; withdrawn = pulled;
                        keepScroll = refreshing;
                        rebuild();
                        if (kept == null) ListCache.timing("mods from GitHub", all.size());
                        settle(note); loadInfos(); reloadIfAsked(); SwingUtilities.invokeLater(this::askAboutGone);
                    });
                } catch (IOException ex) {
                    // with a kept catalogue it stays, with a quiet note
                    String note = kept != null ? ListCache.offlineNote(kept.saved()) : ex.getMessage();
                    SwingUtilities.invokeLater(() -> { loading = false; rebuild(); settle(note); reloadIfAsked(); });
                }
            }, "mods-catalog").start();
        }

        /** A reload asked for while one was running (sources changed, say) runs once that one ends. */
        /** The load is over: the line under the list says how it went; an install running meanwhile keeps its own. */
        private void settle(String message) {
            boolean wasRefreshing = refreshing;
            refreshing = false;
            if (!wasRefreshing || !busy) setBusy(false, message);
        }

        private void reloadIfAsked() {
            if (reloadAgain) reload();
        }

        /**
         * Patchbay was installed or updated: the list is rebuilt against the new mods folder, and the
         * catalogue is fetched if there is none yet (it can't be fetched before Patchbay is installed).
         */
        void patchbayChanged() {
            if (catalog.isEmpty()) reload();
            else rebuild();
        }

        /** Rebuilds the list from the catalogue in hand and the mods on disk (after a Patchbay update, say). */
        /** Installed, but no enabled source offers it; not said while the sources couldn't be read (GitHub offline or at its limit). */
        private boolean outside(Row row) {
            return row.available() == null && !catalog.isEmpty() && !partOfPatchbay(row);
        }

        void rebuild() {
            Map<String, Installed> have = installed(modsDir());
            onDisk.clear();
            onDisk.putAll(have);
            switchedOn.clear();
            for (String id : have.keySet()) if (enabled(id)) switchedOn.add(id);
            installedAt.clear();
            for (String id : have.keySet()) {
                try { installedAt.put(id, Files.getLastModifiedTime(modsDir().resolve(id).resolve("mod.json")).toMillis()); } catch (IOException | RuntimeException none) { /* no date for it */ }
                infos.computeIfAbsent(id, k -> localInfo(modsDir().resolve(k))); // its description at once, before the sources answer
            }
            all.clear();
            for (Available a : catalog.values()) {
                Installed i = have.get(a.id());
                boolean gone = removed.contains(a.id()) || withdrawn.containsKey(a.id());
                if (gone && i == null) continue;
                int rank = i == null ? 2 : !gone && PatchbayLauncher.compareVersions(a.version(), i.version()) > 0 ? 0 : 1;
                all.add(new Row(a.id(), i == null ? a.id() : i.name(), i == null ? null : i.version(), a, rank));
            }
            // installed mods no enabled source offers (added by hand in Patchbay, or their repository is gone): kept so they can be switched off or uninstalled
            if (!catalog.isEmpty() || loading)
                for (Installed i : have.values()) if (!catalog.containsKey(i.id())) all.add(new Row(i.id(), i.name(), i.version(), null, 1));
            checkFolders(have);
            String v = PatchbayLauncher.currentVersion();
            Path root = v == null ? null : PatchbayLauncher.folderOf(v);
            target = detectedBitwig != null ? Compat.forInstalled(root, detectedBitwig) : Compat.target(root, bitwig(), Platform.suffix());
            fillBitwigBox(root);
            refilter();
        }

        /**
         * What only shows up when Patchbay starts, found now: mod folders with an unsound mod.json (a folder the list
         * didn't have gets a row, so it can be removed) and switched-on mods whose required mod is absent or too old.
         */
        private void checkFolders(Map<String, Installed> have) {
            broken.clear();
            missing.clear();
            Path mods = modsDir();
            if (mods == null || !Files.isDirectory(mods)) return;
            try (Stream<Path> s = Files.list(mods)) {
                for (Path dir : s.filter(Files::isDirectory).sorted().toList()) {
                    String folder = dir.getFileName().toString();
                    if (folder.startsWith(".") || !Files.exists(dir.resolve("mod.json"))) continue;
                    Map<String, Object> manifest = readManifest(dir.resolve("mod.json"));
                    String fault = manifestFault(manifest, folder);
                    if (fault != null) {
                        broken.put(folder, fault);
                        if (all.stream().noneMatch(r -> r.id().equals(folder))) all.add(new Row(folder, folder, "", null, 1));
                        continue;
                    }
                    if (!switchedOn.contains(folder)) continue;
                    for (Requirement q : requirements(manifest))
                        if (!met(q, have)) missing.merge(folder, NAMES.getOrDefault(q.id(), q.id()), (x, y) -> x + ", " + y);
                }
            } catch (IOException ignored) { }
        }

        /** Shown only when the system doesn't say which Bitwig is installed: the versions Patchbay has maps for. */
        private void fillBitwigBox(Path root) {
            boolean ask = !detecting && detectedBitwig == null && root != null;
            filling = true;
            bitwigBox.removeAllItems();
            if (ask) {
                bitwigBox.addItem(PatchbayLauncher.t("don't know"));
                for (String version : Compat.versions(root, Platform.suffix())) bitwigBox.addItem(version);
                String chosen = bitwig();
                bitwigBox.setSelectedIndex(0);
                for (int i = 1; chosen != null && i < bitwigBox.getItemCount(); i++) if (chosen.equals(bitwigBox.getItemAt(i))) bitwigBox.setSelectedIndex(i);
            }
            filling = false;
            bitwigLabel.setVisible(ask);
            bitwigBox.setVisible(ask);
        }

        /** The list's order; mods that can't run on this Bitwig always come last, and so do the ones with nothing in the sorted column. */
        private Comparator<Row> order() {
            Comparator<Row> usable = Comparator.comparing(this::unavailable);
            Comparator<Row> byName = Comparator.comparing((Row r) -> withoutCategory(nameOf(r)), String.CASE_INSENSITIVE_ORDER); // as the cell shows it
            if (sortBy.isEmpty()) return usable.thenComparingInt(Row::rank).thenComparing(byName);
            int column = List.of(COLS).indexOf(sortBy);
            Comparator<Row> by = switch (column) {
                // a mod without a category goes after the named ones
                case CATEGORY -> Comparator.comparingInt((Row r) -> Categories.ALL.indexOf(Categories.find(Categories.of(nameOf(r)))));
                case VERSION -> (a, b) -> PatchbayLauncher.compareVersions(a.installed() != null ? a.installed() : a.available().version(), b.installed() != null ? b.installed() : b.available().version());
                case UPDATED -> Comparator.comparingLong((Row r) -> installedAt.getOrDefault(r.id(), 0L));
                case COMPAT -> Comparator.comparing((Row r) -> verdict(r).state());
                case MOD -> byName;
                default -> Comparator.comparing((Row r) -> textOf(r, column), String.CASE_INSENSITIVE_ORDER);
            };
            return usable.thenComparing((Row r) -> column != MOD && column != VERSION && column != COMPAT && textOf(r, column).isEmpty())
                .thenComparing(sortDown ? by.reversed() : by).thenComparing(byName);
        }

        private boolean hasUpdate(Row r) { return r.rank() == 0 && !unavailable(r); }

        /** True when the side panel's list holds the row. */
        private boolean inList(String list, Row r) {
            return switch (list) {
                case SidePanel.ALL -> true;
                case INSTALLED -> r.rank() != 2;
                case UPDATES -> hasUpdate(r);
                case PROBLEMS -> problemOf(r) != null;
                case NEW -> r.rank() == 2;
                case LOCAL -> r.installed() != null && r.available() == null && !partOfPatchbay(r);
                case SidePanel.FAVOURITES -> favourites.contains(r.id());
                default -> list.equals(SidePanel.categoryKey(Categories.of(nameOf(r))));
            };
        }

        /** The rows the side panel's list, Author and Search let through, mods that can run first; the counts, the banner and the selection. */
        private void refilter() {
            Set<String> keep = new HashSet<>();
            for (Row r : selectedRows()) keep.add(r.id());
            int leadRow = table.getSelectionModel().getLeadSelectionIndex();
            String leadId = leadRow >= 0 && leadRow < rows.size() && table.isRowSelected(leadRow) ? rows.get(leadRow).id() : null;
            boolean bundledShown = "true".equals(String.valueOf(I18n.setting("showPatchbayMods")));
            rows.clear();
            List<Row> shown = new ArrayList<>();
            authorBox.refill(all.stream().map(this::authorOrOwner).toList());
            for (Row r : all) {
                // Patchbay's own: hidden unless Settings → Patchbay (BML) says otherwise, or something is wrong with one
                if (!bundledShown && r.available() == null && partOfPatchbay(r) && problemOf(r) == null) continue;
                if (!browse && r.rank() == 2) continue; // My gear: only what is installed
                if (!authorBox.accepts(authorOrOwner(r))) continue;
                Info info = infos.get(r.id());
                if (matches(searchField.getText(), nameOf(r), r.id(), authorOf(r), info == null ? "" : info.description())) shown.add(r);
            }
            showSide(shown);
            String list = side.selected();
            if (browse) {
                Set<String> present = new HashSet<>();
                for (Row r : shown) if (inList(list, r)) present.add(Categories.of(nameOf(r)));
                store.tags(Categories.ALL.stream().map(Categories.Category::name).filter(present::contains).toList());
            }
            for (Row r : shown)
                if (inList(list, r) && (!browse || store.accepts(Categories.of(nameOf(r))) && store.accepts(storeState(r), verdict(r).state() != Compat.State.UNAVAILABLE))) rows.add(r);
            rows.sort(browse ? Comparator.comparing(this::unavailable).thenComparing(Store.order(store.sortBox.chosen(),
                r -> r.available() == null ? -1 : r.available().downloads(), r -> r.available() == null ? "" : r.available().added(),
                r -> r.available() == null ? "" : r.available().published(), r -> withoutCategory(nameOf(r)))) : order());
            store.emptyText(loading && rows.isEmpty() ? PatchbayLauncher.t("Loading the mod list…") : null);
            refiltering = true; // the table drops its selection on the new data; that is not the user clearing it
            model.fireTableDataChanged();
            store.recommend(browse ? recommended(list) : List.of());
            showSort();
            fix(VERSION, rows.stream().anyMatch(this::hasUpdate) ? 250 : 130); // room for "0.1.9 → 0.1.10" and its Update key

            int updates = (int) all.stream().filter(this::hasUpdate).count();
            bitwigShown.accept(bitwig() == null ? "" : "Bitwig " + bitwig() + " · " + Compat.platformName(Platform.suffix()));
            boolean noMap = !busy && bitwig() != null && target == null && !catalog.isEmpty();
            if (noMap) status.setText(noMapText(Compat.check(null, bitwig(), Platform.suffix(), null, null, null)));
            else if (noMapSaid && !busy) status.setText(" "); // the map came: the words about it go
            noMapSaid = noMap;

            String select = System.getProperty("launcher.select"); // offline test: show this mod's details
            if (select != null) keep = Set.of(select);
            // one selection event for the lot, and the lead (the mod on the card) added last so it stays the lead
            ListSelectionModel sm = table.getSelectionModel();
            sm.setValueIsAdjusting(true);
            table.clearSelection();
            int first = -1, lead = -1;
            for (int r = 0; r < rows.size(); r++)
                if (keep.contains(rows.get(r).id())) {
                    if (rows.get(r).id().equals(leadId)) lead = r; else table.addRowSelectionInterval(r, r);
                    if (first < 0) first = r;
                }
            if (lead >= 0) table.addRowSelectionInterval(lead, lead);
            // nothing kept: the row where the gone one was (an uninstall), or the first, unless the user cleared the selection
            Set<String> kept = keep;
            boolean vanished = !kept.isEmpty() && all.stream().noneMatch(r -> kept.contains(r.id()));
            if (first < 0 && !rows.isEmpty() && vanished) first = Math.min(Math.max(lastFirst, 0), rows.size() - 1);
            else if (first < 0 && !rows.isEmpty() && !userCleared) first = 0;
            if (first >= 0 && table.getSelectedRowCount() == 0) table.setRowSelectionInterval(first, first);
            sm.setValueIsAdjusting(false);
            refiltering = false;
            // a refilter that didn't move the selection (a manifest arriving, a star) leaves the scroll alone
            if (first >= 0 && !keepScroll && (first != lastFirst || !keep.equals(lastKeep))) table.scrollRectToVisible(table.getCellRect(first, 0, true));
            keepScroll = false;
            lastFirst = first;
            lastKeep = keep;
            updateAllButton.setText(PatchbayLauncher.t("Update all (") + updates + ")");
            updateAllButton.setVisible(updates > 0);

            // what is wrong, by reason; the banner goes once its list is the one shown
            int[] kinds = new int[SHORT.length];
            int problems = 0;
            for (Row r : all) {
                if (!browse && r.rank() == 2) continue; // My gear doesn't list it, so its Problems list wouldn't either
                Problem p = problemOf(r);
                if (p != null) { kinds[p.kind()]++; problems++; }
            }
            String[] reasons = {
                PatchbayLauncher.t("failed install"), PatchbayLauncher.t("invalid manifest"),
                PatchbayLauncher.t("incompatible with your Bitwig"), PatchbayLauncher.t("missing required mod"),
                PatchbayLauncher.t("withdrawn by the author"), PatchbayLauncher.t("can't load") };
            List<String> why = new ArrayList<>();
            for (int k = 0; k < kinds.length; k++) if (kinds[k] > 0) why.add(kinds[k] + " " + reasons[k]);
            problemBar.show(problems, String.join(" · ", why));
            problemRow.setVisible(problems > 0 && !list.equals(PROBLEMS));

            updatesFound.accept(updates);
            if (updates > 0 && !notified) {
                notified = true;
                PatchbayLauncher.notifyUser(PatchbayLauncher.t("Mod updates: ") + updates);
            }
            showSelected();
            refreshButtons();
        }

        /**
         * The Recommended strip: mods not installed yet from the sources on the author's list, the most
         * downloaded and then the newest first; only over the whole list (no search, chip or other list).
         */
        private List<Integer> recommended(String list) {
            if (!list.equals(SidePanel.ALL) || !searchField.getText().isBlank() || store.filtered()) return List.of();
            List<Integer> out = new ArrayList<>();
            for (int i = 0; i < rows.size(); i++)
                if (rows.get(i).rank() == 2 && installable(rows.get(i)) && Store.recommended(Sources.MODS, rows.get(i).available().repo())) out.add(i);
            out.sort(Comparator.comparingLong((Integer i) -> -rows.get(i).available().downloads()).thenComparing(i -> rows.get(i).available().published(), Comparator.reverseOrder()));
            return out.subList(0, Math.min(8, out.size()));
        }

        /** What a mod's card key does: Update, Installed, Install or nothing. */
        private int storeState(Row r) {
            return hasUpdate(r) ? Store.UPDATE : r.installed() != null ? Store.INSTALLED : installable(r) ? Store.INSTALL : Store.NONE;
        }

        /** A mod as a card in Browse. */
        private Store.Card card(int index) {
            Row r = rows.get(index);
            String part = Categories.of(nameOf(r));
            Categories.Category c = Categories.find(part);
            Info info = infos.get(r.id());
            Problem problem = problemOf(r);
            String about = problem != null ? problem.text() : info == null ? "" : info.description();
            List<String> made = new ArrayList<>(List.of(PatchbayLauncher.t("{c} mod").replace("{c}", part)));
            String version = r.available() != null ? r.available().version() : r.installed();
            if (version != null && !version.isBlank()) made.add("v" + version);
            Compat.Verdict v = verdict(r);
            if (v.state() != Compat.State.UNKNOWN && v.state() != Compat.State.NO_MAP && bitwig() != null)
                made.add(PatchbayLauncher.t(v.state() == Compat.State.UNAVAILABLE ? "not for your Bitwig {v}" : "works on your Bitwig {v}").replace("{v}", bitwig()));
            return new Store.Card(withoutCategory(nameOf(r)), part, Categories.colour(part), c == null ? null : c.icon(), authorOrOwner(r), about,
                r.available() == null ? -1 : r.available().downloads(), storeState(r), null, null, r.available() == null ? null : r.available().notes(),
                String.join(" \u00b7 ", made), r.available() == null ? "" : r.available().published());
        }

        /** The side panel: the smart lists with their counts for the rows Author and Search let through, then the categories. */
        private void showSide(List<Row> shown) {
            Map<String, Integer> count = new HashMap<>();
            for (Row r : shown) count.merge(Categories.of(nameOf(r)), 1, Integer::sum);
            List<SidePanel.Entry> parts = new ArrayList<>();
            for (Categories.Category c : Categories.ALL)
                if (count.containsKey(c.name()))
                    parts.add(new SidePanel.Entry(SidePanel.categoryKey(c.name()), c.name(), Categories.icon(c.icon(), Categories.colour(c.name()), 20), count.get(c.name())));
            List<SidePanel.Entry> top = new ArrayList<>();
            String[][] lists = browse ? new String[][] {
                { SidePanel.ALL, PatchbayLauncher.t("All") }, { INSTALLED, PatchbayLauncher.t("Installed") },
                { NEW, PatchbayLauncher.t("Not installed") }, { SidePanel.FAVOURITES, PatchbayLauncher.t("Favourites") } }
                : new String[][] {
                { SidePanel.ALL, PatchbayLauncher.t("All") }, { UPDATES, PatchbayLauncher.t("Updates") },
                { PROBLEMS, PatchbayLauncher.t("Problems") }, { LOCAL, PatchbayLauncher.t("Local") },
                { SidePanel.FAVOURITES, PatchbayLauncher.t("Favourites") } };
            for (String[] l : lists) {
                int n = (int) shown.stream().filter(r -> inList(l[0], r)).count();
                Icon icon = switch (l[0]) {
                    case SidePanel.ALL -> Categories.icon("all", Theme.TEXT, 20);
                    case INSTALLED, LOCAL -> Theme.glyph("installed", Theme.SOFT);
                    case UPDATES -> Theme.glyph("update", n > 0 ? Theme.ACCENT : Theme.DIM);
                    case PROBLEMS -> Theme.glyph("problem", n > 0 ? Theme.FAULT_TEXT : Theme.DIM);
                    case NEW -> Theme.glyph("new", Theme.SOFT);
                    default -> Categories.icon("favorites", Theme.ACCENT, 20);
                };
                top.add(new SidePanel.Entry(l[0], l[1], icon, n));
            }
            side.show(top, parts);
        }

        /** The bar over the list while two or more mods are selected: what can be done with all of them at once. */
        private void refreshButtons() {
            boolean ready = !busy && modsDir() != null;
            List<Row> chosen = selectedRows();
            batchBar.removeAll();
            if (chosen.size() >= 2) {
                List<Row> toInstall = chosen.stream().filter(r -> r.rank() == 2 && installable(r)).toList();
                List<Row> toUpdate = chosen.stream().filter(this::hasUpdate).toList();
                List<Row> mine = chosen.stream().filter(r -> r.installed() != null).toList();
                List<Row> on = mine.stream().filter(r -> switchedOn.contains(r.id())).toList(), off = mine.stream().filter(r -> !switchedOn.contains(r.id())).toList();
                batchBar.add(Theme.label(PatchbayLauncher.t("{n} selected").replace("{n}", String.valueOf(chosen.size())), Theme.medium(13f), Theme.TEXT));
                JButton clear = Theme.button(PatchbayLauncher.t("Clear"), "secondary");
                clear.putClientProperty("small", true);
                clear.setToolTipText(PatchbayLauncher.t("Clear the selection (Esc)"));
                clear.addActionListener(e -> table.clearSelection());
                batchBar.add(clear);
                if (!toInstall.isEmpty()) batchBar.add(small(PatchbayLauncher.t("Install") + " (" + toInstall.size() + ")", "primary", () -> installRows(toInstall)));
                if (!toUpdate.isEmpty()) batchBar.add(small(PatchbayLauncher.t("Update") + " (" + toUpdate.size() + ")", "primary", () -> installRows(toUpdate)));
                if (!off.isEmpty()) batchBar.add(small(Rows.counted(PatchbayLauncher.t("Switch on"), off.size()), "secondary", () -> switchMods(off, true)));
                if (!on.isEmpty()) batchBar.add(small(Rows.counted(PatchbayLauncher.t("Switch off"), on.size()), "secondary", () -> switchMods(on, false)));
                if (!mine.isEmpty()) batchBar.add(small(Rows.counted(PatchbayLauncher.t("Uninstall"), mine.size()), "danger", () -> uninstallMods(mine)));
            }
            selectLink.setText(chosen.size() >= 2 ? PatchbayLauncher.t("Clear selection ({n})").replace("{n}", String.valueOf(chosen.size())) : PatchbayLauncher.t("Select all"));
            selectLink.setVisible(!rows.isEmpty());
            batchRow.setVisible(chosen.size() >= 2);
            batchBar.revalidate();
            batchBar.repaint();
            updateAllButton.setEnabled(ready);
            refreshButton.setEnabled(!busy && !refreshing);
            table.getTableHeader().repaint(); // its box follows the selection
            table.repaint();
        }

        /** My gear (false) or Browse (true). */
        void browseMode(boolean on) {
            addZipButton.setVisible(!on);
            store.browse(on);
            if (on == browse) return;
            browse = on;
            refilter();
        }

        /** Installs mods from ZIP files picked on this computer, each checked whole first, as Patchbay's Add Mod does. */
        private void addZips() {
            Path mods = modsDir();
            if (busy) return;
            if (mods == null) {
                JOptionPane.showMessageDialog(this, PatchbayLauncher.t("Install Patchbay first."), "fatyzzz Launcher", JOptionPane.WARNING_MESSAGE);
                return;
            }
            if (!patchbayClosed()) return;
            FileDialog pick = new FileDialog((Frame) SwingUtilities.getWindowAncestor(this),
                PatchbayLauncher.t("Choose mod ZIP files"), FileDialog.LOAD);
            pick.setMultipleMode(true);
            pick.setFilenameFilter((dir, name) -> name.toLowerCase(Locale.ROOT).endsWith(".zip"));
            if (Platform.WINDOWS) pick.setFile("*.zip");
            pick.setVisible(true);
            SwingUtilities.invokeLater(table::requestFocusInWindow);
            java.io.File[] files = pick.getFiles();
            if (files.length == 0) return;
            setBusy(true, "");
            new Thread(() -> {
                List<String> added = new ArrayList<>(), refused = new ArrayList<>(), ids = new ArrayList<>();
                for (java.io.File f : files) {
                    try {
                        Checked c = check(f.toPath(), mods);
                        install(c, mods);
                        added.add(c.name() + " " + c.version());
                        ids.add(c.id());
                    } catch (IOException | RuntimeException ex) {
                        refused.add(f.getName() + ": " + ex.getMessage());
                    }
                }
                SwingUtilities.invokeLater(() -> {
                    for (String id : ids) failed.remove(id);
                    if (!ids.isEmpty()) changesMade.accept(ids.size());
                    rebuild();
                    setBusy(false, added.isEmpty() ? "" : PatchbayLauncher.t("Added: ") + String.join(", ", added)
                        + ". " + PatchbayLauncher.t("Switch on new mods in their rows."));
                    if (!refused.isEmpty())
                        JOptionPane.showMessageDialog(this, String.join("\n", refused), "fatyzzz Launcher", JOptionPane.WARNING_MESSAGE);
                });
            }, "mods-add-zip").start();
        }

        private void setBusy(boolean b, String text) {
            busy = b;
            if (store != null) store.busy(b);
            status.setText(text == null || text.isEmpty() ? " " : text);
            if (b) leds.run(); else leds.stop();
            refreshButtons();
            if (!b) showSelected(); // the details' own keys, made while busy, can be used again
        }

        /** True when Bitwig and Patchbay are closed; says so otherwise. Patchbay rewrites its mod list and holds the files while it runs. */
        private boolean patchbayClosed() {
            if (!PatchbayLauncher.bitwigRunning() && !PatchbayLauncher.patchbayRunning()) return true;
            JOptionPane.showMessageDialog(this,
                PatchbayLauncher.t("Quit Bitwig Studio and the Patchbay window, then try again."),
                "fatyzzz Launcher", JOptionPane.WARNING_MESSAGE);
            return false;
        }

        /** The warning for switching off or removing mods that other switched-on mods need; "" when none do. */
        private String neededWarning(List<Row> going) {
            Set<String> ids = new HashSet<>();
            for (Row r : going) ids.add(r.id());
            Set<String> users = new TreeSet<>();
            for (Row r : going) users.addAll(neededBy(r.id(), modsDir()));
            for (Row r : going) users.remove(onDisk.containsKey(r.id()) ? onDisk.get(r.id()).name() : r.name());
            return users.isEmpty() ? "" : "\n\n" + PatchbayLauncher.t("Switched-on mods that need them and will stop working: ") + shortList(new ArrayList<>(users));
        }

        /** "Name" for one mod, "N mods: a, b, c" for several. */
        private String named(List<Row> chosen) {
            if (chosen.size() == 1) return nameOf(chosen.get(0));
            return chosen.size() + PatchbayLauncher.t(" mods: ") + shortList(chosen.stream().map(this::nameOf).toList());
        }

        /** The first eight names, then "and N more". */
        private static String shortList(List<String> names) {
            return String.join(", ", names.subList(0, Math.min(8, names.size())))
                + (names.size() > 8 ? PatchbayLauncher.t(" and ") + (names.size() - 8) + PatchbayLauncher.t(" more") : "");
        }

        private void switchMods(List<Row> chosen, boolean on) {
            if (chosen.isEmpty() || !patchbayClosed()) return;
            if (!on) {
                String warning = neededWarning(chosen), parts = patchbayWarning(chosen);
                if (!(warning + parts).isEmpty() && JOptionPane.showConfirmDialog(this, Theme.message(parts + PatchbayLauncher.t("Switch off ") + named(chosen) + "?" + warning),
                        "fatyzzz Launcher", JOptionPane.OK_CANCEL_OPTION, JOptionPane.WARNING_MESSAGE) != JOptionPane.OK_OPTION) return;
            }
            try {
                for (Row r : chosen) Mods.setEnabled(r.id(), on);
                changesMade.accept(chosen.size());
                rebuild();
                status.setText((on ? PatchbayLauncher.t("Switched on: ") : PatchbayLauncher.t("Switched off: ")) + named(chosen));
            } catch (IOException ex) {
                rebuild();
                JOptionPane.showMessageDialog(this, String.valueOf(ex.getMessage()), "fatyzzz Launcher", JOptionPane.ERROR_MESSAGE);
            }
        }

        private void uninstallMods(List<Row> chosen) {
            if (chosen.isEmpty() || !patchbayClosed()) return;
            String question = patchbayWarning(chosen) + PatchbayLauncher.t("Uninstall ") + named(chosen) + "?\n\n"
                + PatchbayLauncher.t("The files are deleted from disk. To bring a mod back, install it again. To only stop loading it, choose Switch off.")
                + neededWarning(chosen);
            String remove = PatchbayLauncher.t("Uninstall"), cancel = PatchbayLauncher.t("Cancel");
            if (JOptionPane.showOptionDialog(this, Theme.message(question), "fatyzzz Launcher", JOptionPane.DEFAULT_OPTION, JOptionPane.WARNING_MESSAGE,
                    null, new String[] { remove, cancel }, cancel) != 0) return;
            int done = 0;
            try {
                for (Row r : chosen) { uninstall(r.id(), modsDir()); failed.remove(r.id()); done++; }
                changesMade.accept(done);
                rebuild();
                status.setText(PatchbayLauncher.t("Uninstalled: ") + named(chosen));
            } catch (IOException ex) {
                if (done > 0) changesMade.accept(done); // the ones before it are gone
                rebuild();
                JOptionPane.showMessageDialog(this, String.valueOf(ex.getMessage()), "fatyzzz Launcher", JOptionPane.ERROR_MESSAGE);
            }
        }

        private void installRows(List<Row> chosen) {
            List<Available> picks = chosen.stream().filter(r -> r.rank() != 1 && r.available() != null).map(Row::available).toList();
            Path mods = modsDir();
            if (picks.isEmpty() || mods == null) return;
            if (!patchbayClosed()) return;
            setBusy(true, "");
            java.util.concurrent.atomic.AtomicInteger started = new java.util.concurrent.atomic.AtomicInteger();
            java.util.concurrent.atomic.AtomicReference<String> current = new java.util.concurrent.atomic.AtomicReference<>(); // the mod being installed, for Problems when it fails
            new Thread(() -> {
                try {
                    List<String> notes = installAll(picks, catalog, mods, PatchbayLauncher.data().resolve("downloads"),
                        (a, target) -> PatchbayLauncher.download(a.url(), target, null),
                        s -> {
                            int n = started.incrementAndGet(); // the mods they need come on top of the picked ones
                            current.set(s.contains(" ") ? s.substring(0, s.indexOf(' ')) : s);
                            SwingUtilities.invokeLater(() -> {
                                status.setText(PatchbayLauncher.t("Installing: ") + s);
                                leds.count(n, Math.max(n, picks.size()));
                            });
                        });
                    SwingUtilities.invokeLater(() -> {
                        for (Available a : picks) failed.remove(a.id());
                        changesMade.accept(started.get());
                        rebuild();
                        setBusy(false, PatchbayLauncher.t("Done. Switch on new mods in their rows."));
                        if (!notes.isEmpty())
                            JOptionPane.showMessageDialog(this, String.join("\n", notes), "fatyzzz Launcher", JOptionPane.WARNING_MESSAGE);
                    });
                } catch (Exception ex) {
                    SwingUtilities.invokeLater(() -> {
                        if (current.get() != null) failed.put(current.get(), String.valueOf(ex.getMessage()));
                        if (started.get() > 1) changesMade.accept(started.get() - 1); // the ones before it went in
                        rebuild();
                        setBusy(false, "");
                        JOptionPane.showMessageDialog(this, String.valueOf(ex.getMessage()), "fatyzzz Launcher", JOptionPane.ERROR_MESSAGE);
                    });
                }
            }, "mods-install").start();
        }
    }
}
