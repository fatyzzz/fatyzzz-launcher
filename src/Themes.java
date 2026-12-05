import java.awt.*;
import java.awt.image.BufferedImage;
import java.io.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.text.Normalizer;
import java.util.*;
import java.util.List;
import javax.imageio.ImageIO;
import javax.swing.*;
import javax.swing.border.EmptyBorder;
import javax.swing.table.AbstractTableModel;

/**
 * Bitwig themes for Patchbay's "Framework: Themes" (bte-theme-loader): .bte colour files from
 * GitHub repositories, put into the components/ folder of the active Patchbay, as its README says.
 * A folder holding one .bte file is one theme (with its overlays/ and mod.json, if any) named after
 * the folder; a .bte file elsewhere is a theme on its own, named after the file. The theme chosen in
 * Patchbay lives in selected-components.properties in Patchbay's settings folder.
 */
final class Themes {
    private Themes() { }

    static final String FRAMEWORK_ID = "bte-theme-loader";
    static final String SELECTION_KEY = "component." + FRAMEWORK_ID + ".group.themes.ids";

    /** One file of a theme: its path in the repository, its git blob hash and size. */
    record File(String path, String sha, long size) { }

    /**
     * A theme in a repository: folder "" for a lone file; files holds what gets installed. bte is the theme file.
     */
    record Item(String repo, String name, String folder, File bte, List<File> files, String preview) {
        boolean isFolder() { return !folder.isEmpty(); }
        /** Added from a file on this computer, not from a repository: repo is empty. */
        boolean isLocal() { return repo.isEmpty(); }
        String source() { return isLocal() ? PatchbayLauncher.t("local file") : repo; }
        long size() { return files.stream().mapToLong(File::size).sum(); }
    }

    private static boolean image(String path) {
        String p = path.toLowerCase(Locale.ROOT);
        return p.endsWith(".png") || p.endsWith(".jpg") || p.endsWith(".jpeg") || p.endsWith(".gif");
    }

    private static String parent(String path) { return path.contains("/") ? path.substring(0, path.lastIndexOf('/')) : ""; }
    private static String leaf(String path) { return path.substring(path.lastIndexOf('/') + 1); }
    private static String stem(String file) { return file.contains(".") ? file.substring(0, file.lastIndexOf('.')) : file; }

    /** The themes in one repository's tree (tree API JSON); folder, when given, keeps only what is under it. */
    static List<Item> parseTree(String json, String repo, String folder) {
        String prefix = folder == null || folder.isBlank() ? "" : folder.strip().replaceAll("^/+|/+$", "") + "/";
        List<File> blobs = new ArrayList<>();
        Map<String, Object> root = Mods.Json.object(Mods.Json.parse(json));
        for (Object e : Mods.Json.array(root.get("tree"))) {
            Map<String, Object> entry = Mods.Json.object(e);
            String path = Mods.Json.text(entry, "path"), sha = Mods.Json.text(entry, "sha");
            if (path == null || sha == null || !"blob".equals(entry.get("type")) || !path.startsWith(prefix)) continue;
            long size = entry.get("size") instanceof Double d ? d.longValue() : 0;
            blobs.add(new File(path, sha, size));
        }
        Map<String, List<File>> btesByDir = new LinkedHashMap<>();
        for (File f : blobs) if (f.path().toLowerCase(Locale.ROOT).endsWith(".bte")) btesByDir.computeIfAbsent(parent(f.path()), k -> new ArrayList<>()).add(f);
        List<Item> out = new ArrayList<>();
        for (Map.Entry<String, List<File>> dir : btesByDir.entrySet()) {
            String d = dir.getKey();
            if (!d.isEmpty() && dir.getValue().size() == 1) {
                // a theme folder: the .bte, overlays/, mod.json, resources/ and README go into components/<folder>/
                File bte = dir.getValue().get(0);
                List<File> files = new ArrayList<>();
                String preview = null;
                for (File f : blobs) {
                    if (!f.path().startsWith(d + "/")) continue;
                    String rel = f.path().substring(d.length() + 1);
                    boolean topImage = !rel.contains("/") && image(rel);
                    if (topImage) {
                        if (preview == null || rel.toLowerCase(Locale.ROOT).matches(".*(screenshot|preview).*")) preview = f.path();
                        continue; // screenshots stay in the repository
                    }
                    files.add(f);
                }
                out.add(new Item(repo, leaf(d), d, bte, List.copyOf(files), preview));
            } else {
                // lone .bte files: each one a theme named after the file, with a picture of the same name if there is one
                for (File bte : dir.getValue()) {
                    String name = stem(leaf(bte.path()));
                    String preview = null;
                    for (File f : blobs)
                        if (parent(f.path()).equals(d) && image(f.path()) && stem(leaf(f.path())).equalsIgnoreCase(name)) preview = f.path();
                    out.add(new Item(repo, name, "", bte, List.of(bte), preview));
                }
            }
        }
        out.sort(Comparator.comparing(Item::name, String.CASE_INSENSITIVE_ORDER));
        return out;
    }

    private static Path fixtures() {
        String f = System.getProperty("launcher.fixtures"); // offline test
        return f == null ? null : Path.of(f);
    }

    static List<Item> fetchRepo(String repo, String folder) throws IOException {
        return fetchRepo(repo, folder, true);
    }

    /** At most this many repositories are followed from a list repository's README. */
    static final int LIST_LINKS = 40;

    /**
     * The themes in a repository. A repository with no themes of its own whose README links to other
     * repositories (a list like awesome-bitwig-themes) brings in the themes of the repositories it links to.
     */
    static List<Item> fetchRepo(String repo, String folder, boolean followList) throws IOException {
        Path fx = fixtures();
        String tree = fx != null
            ? Files.readString(fx.resolve(repo.replace('/', '_') + ".tree.json"))
            : PatchbayLauncher.httpText("https://api.github.com/repos/" + repo + "/git/trees/HEAD?recursive=1");
        List<Item> items = parseTree(tree, repo, folder);
        if (!items.isEmpty() || !followList || (folder != null && !folder.isBlank())) return items;
        String readme = readmePath(tree);
        if (readme == null) return items;
        String text = fx != null ? Files.readString(fx.resolve(repo.replace('/', '_')).resolve(readme))
            : PatchbayLauncher.httpText(Devices.rawUrl(repo, readme));
        List<Item> all = new ArrayList<>();
        for (String linked : linkedRepos(text, repo)) {
            try { all.addAll(fetchRepo(linked, "", false)); } catch (IOException | RuntimeException skip) { /* a moved or private repository */ }
        }
        all.sort(Comparator.comparing(Item::name, String.CASE_INSENSITIVE_ORDER));
        return all;
    }

    /**
     * For a list repository (no themes of its own, a README linking to other repositories): how many
     * repositories it links to, found with two requests instead of opening each one. 0 when it isn't a list.
     */
    static int listLinks(String repo) throws IOException {
        Path fx = fixtures();
        String tree = fx != null
            ? Files.readString(fx.resolve(repo.replace('/', '_') + ".tree.json"))
            : PatchbayLauncher.httpText("https://api.github.com/repos/" + repo + "/git/trees/HEAD?recursive=1");
        if (!parseTree(tree, repo, "").isEmpty()) return 0;
        String readme = readmePath(tree);
        if (readme == null) return 0;
        String text = fx != null ? Files.readString(fx.resolve(repo.replace('/', '_')).resolve(readme))
            : PatchbayLauncher.httpText(Devices.rawUrl(repo, readme));
        return linkedRepos(text, repo).size();
    }

    private static String readmePath(String tree) {
        for (Object e : Mods.Json.array(Mods.Json.object(Mods.Json.parse(tree)).get("tree"))) {
            String path = Mods.Json.text(Mods.Json.object(e), "path");
            if (path != null && !path.contains("/") && path.toLowerCase(Locale.ROOT).matches("readme(\\.md|\\.markdown|\\.txt)?")) return path;
        }
        return null;
    }

    /** The GitHub repositories a README links to, each once, in order, without the list itself. */
    static List<String> linkedRepos(String readme, String self) {
        Set<String> out = new LinkedHashSet<>();
        java.util.regex.Matcher m = java.util.regex.Pattern.compile("github\\.com/([A-Za-z0-9-]{1,39})/([A-Za-z0-9._-]{1,100})").matcher(readme);
        while (m.find() && out.size() < LIST_LINKS) {
            String name = m.group(2).replaceAll("\\.git$", "").replaceAll("[.]+$", "");
            String r = m.group(1) + "/" + name;
            if (!r.equalsIgnoreCase(self) && !name.isEmpty()) out.add(r);
        }
        return List.copyOf(out);
    }

    /** Every enabled theme source's themes; a source that fails is skipped unless all fail. */
    static List<Item> fetch() throws IOException {
        return fetch(new ArrayList<>());
    }

    /** As fetch(), noting each source that could not be read ("owner/name: why") in failed. */
    static List<Item> fetch(List<String> failed) throws IOException {
        List<Item> all = new ArrayList<>();
        IOException failure = null;
        for (Sources.Source s : Sources.enabled(Sources.THEMES)) {
            try {
                all.addAll(fetchRepo(s.repo(), s.filter()));
                Sources.answered(Sources.THEMES, s.repo(), null);
            } catch (IOException | RuntimeException ex) {
                failure = ex instanceof IOException io ? io : new IOException(s.repo() + ": " + ex.getMessage());
                Sources.answered(Sources.THEMES, s.repo(), failure);
                failed.add(s.repo() + ": " + ex.getMessage());
            }
        }
        if (all.isEmpty() && failure != null) throw failure;
        return all;
    }

    /** The line under the list when some sources could not be read; empty when all were. */
    static String failedNote(List<String> failed) {
        if (failed.isEmpty()) return "";
        return (failed.size() == 1 ? PatchbayLauncher.t("Couldn't read the source ")
            : PatchbayLauncher.t("Couldn't read these sources: ")) + String.join(" · ", failed);
    }

    // ---------- themes added from a file ----------

    private static final java.util.regex.Pattern COLOUR_LINE = java.util.regex.Pattern.compile("^\\s*([^/:][^:]*?)\\s*:\\s*#[0-9A-Fa-f]{3,8}\\s*(//.*)?$");

    /**
     * Why a .bte file's text can't be added, or null when it is a theme for Bitwig 6. Bitwig 6 paints most of
     * its window from "Grey 0"… and "Accent…": a theme without them (one made for Bitwig 5) changes very little.
     */
    static String refusal(String text) {
        Set<String> names = new HashSet<>();
        for (String line : text.split("\\R")) {
            java.util.regex.Matcher m = COLOUR_LINE.matcher(line);
            if (m.matches()) names.add(m.group(1));
        }
        if (names.size() < 10) return PatchbayLauncher.t("This isn't a theme: the file holds no colours in the .bte format.");
        boolean six = names.contains("Grey 0") && names.stream().anyMatch(n -> n.startsWith("Accent"));
        return six ? null : PatchbayLauncher.t("This theme is for an older Bitwig: it lacks Bitwig 6's main colours, so it would change very little. It wasn't added.");
    }

    /** The colours of a .bte file's text by name, in the file's order; lines that aren't "Name: #colour" are skipped. */
    static Map<String, Color> colours(String text) {
        Map<String, Color> out = new LinkedHashMap<>();
        for (String line : text.split("\\R")) {
            java.util.regex.Matcher m = COLOUR_LINE.matcher(line);
            if (!m.matches()) continue;
            String hex = line.substring(line.indexOf('#') + 1).replaceAll("[^0-9A-Fa-f].*", "");
            if (hex.length() == 3) hex = "" + hex.charAt(0) + hex.charAt(0) + hex.charAt(1) + hex.charAt(1) + hex.charAt(2) + hex.charAt(2);
            if (hex.length() != 6 && hex.length() != 8) continue;
            int rgb = Integer.parseInt(hex.substring(0, 6), 16);
            int alpha = hex.length() == 8 ? Integer.parseInt(hex.substring(6), 16) : 255;
            out.put(m.group(1), new Color((rgb >> 16) & 255, (rgb >> 8) & 255, rgb & 255, alpha));
        }
        return out;
    }

    /**
     * A picture of a theme made from its own colours, for a theme that brings no screenshot: the greys Bitwig 6
     * builds its window from, the accents, then the other colours. Null when the file has too few colours.
     */
    static BufferedImage drawnPreview(String text) {
        Map<String, Color> all = colours(text);
        if (all.size() < 10) return null;
        List<Color> greys = new ArrayList<>(), accents = new ArrayList<>(), rest = new ArrayList<>();
        for (Map.Entry<String, Color> e : all.entrySet()) {
            Color c = new Color(e.getValue().getRGB()); // opaque: a swatch shows the colour itself
            if (e.getKey().matches("Grey \\d+")) greys.add(c);
            else if (e.getKey().startsWith("Accent")) { if (!accents.contains(c)) accents.add(c); }
            else if (!rest.contains(c) && !greys.contains(c)) rest.add(c);
        }
        int w = 560, pad = 14, gap = 6;
        Color ground = Theme.WELL; // the launcher's own ground, so the theme's darkest grey still shows as a swatch
        BufferedImage img = new BufferedImage(w, 300, BufferedImage.TYPE_INT_RGB);
        Graphics2D g = img.createGraphics();
        g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
        g.setColor(ground);
        g.fillRect(0, 0, w, 300);
        int y = pad;
        y = band(g, greys, pad, y, w - 2 * pad, 84, 0) + gap;
        y = band(g, accents.subList(0, Math.min(accents.size(), 8)), pad, y, w - 2 * pad, 40, 0) + gap;
        List<Color> shown = rest.subList(0, Math.min(rest.size(), 48));
        int perRow = 16, rowsOf = (shown.size() + perRow - 1) / perRow;
        for (int r = 0; r < rowsOf; r++)
            y = band(g, shown.subList(r * perRow, Math.min(shown.size(), (r + 1) * perRow)), pad, y, w - 2 * pad, 30, perRow) + gap;
        g.dispose();
        return img.getSubimage(0, 0, w, Math.min(300, y + pad - gap));
    }

    /** One row of swatches across width; slots > 0 keeps every swatch as wide as in a full row. Returns the row's bottom. */
    private static int band(Graphics2D g, List<Color> colours, int x, int y, int width, int height, int slots) {
        if (colours.isEmpty()) return y - 6;
        int n = slots > 0 ? slots : colours.size();
        double each = (width + 2.0) / n;
        for (int i = 0; i < colours.size(); i++) {
            java.awt.geom.RoundRectangle2D swatch = new java.awt.geom.RoundRectangle2D.Double(x + i * each, y, each - 2, height, 6, 6);
            g.setColor(colours.get(i));
            g.fill(swatch);
            g.setColor(Theme.EDGE);
            g.draw(swatch);
        }
        return y + height;
    }

    /** The .bte file of a theme that is on this computer, or null when it isn't. */
    static Path bteOnDisk(Path components, Item item) {
        if (components == null) return null;
        Path file = item.isLocal() ? components.resolve(item.bte().path()) : installedBte(components, item);
        return Files.isRegularFile(file) ? file : null;
    }

    /** Where a .bte file picked on this computer would go in components/. */
    static Path localTarget(Path components, Path file) {
        return components.resolve(stem(file.getFileName().toString()) + ".bte");
    }

    /** Copies a .bte file picked on this computer into components/ after checking it; an IOException says why not. */
    static Path addFile(Path components, Path file) throws IOException {
        String name = file.getFileName().toString();
        if (!name.toLowerCase(Locale.ROOT).endsWith(".bte") || stem(name).isBlank())
            throw new IOException(PatchbayLauncher.t("A theme must be a .bte file."));
        if (!Files.isRegularFile(file) || Files.size(file) > 1024 * 1024)
            throw new IOException(PatchbayLauncher.t("This isn't a theme: the file holds no colours in the .bte format."));
        String text;
        try { text = Files.readString(file, StandardCharsets.UTF_8); }
        catch (java.nio.charset.CharacterCodingException e) { text = Files.readString(file, StandardCharsets.ISO_8859_1); }
        String why = refusal(text);
        if (why != null) throw new IOException(why);
        Files.createDirectories(components);
        Path target = localTarget(components, file);
        Path staging = Files.createTempFile(components, ".theme-", ".bte");
        try {
            Files.copy(file, staging, StandardCopyOption.REPLACE_EXISTING);
            remove(target);
            Files.move(staging, target, StandardCopyOption.ATOMIC_MOVE);
        } finally {
            Files.deleteIfExists(staging);
        }
        return target;
    }

    /** Themes in components/ that no listed repository theme accounts for: added from a file, or put there by hand. */
    static List<Item> localThemes(Path components, List<Item> listed) {
        if (components == null || !Files.isDirectory(components)) return List.of();
        Set<Path> known = new HashSet<>();
        for (Item i : listed) known.add(target(components, i));
        List<Item> out = new ArrayList<>();
        try (var entries = Files.list(components)) {
            for (Path p : entries.sorted().toList()) {
                String name = p.getFileName().toString();
                if (name.startsWith(".") || known.contains(p)) continue;
                if (Files.isRegularFile(p) && name.toLowerCase(Locale.ROOT).endsWith(".bte")) {
                    File f = new File(name, "", Files.size(p));
                    out.add(new Item("", stem(name), "", f, List.of(f), null));
                } else if (Files.isDirectory(p)) {
                    List<Path> btes;
                    try (var inside = Files.list(p)) { btes = inside.filter(q -> q.getFileName().toString().toLowerCase(Locale.ROOT).endsWith(".bte")).toList(); }
                    if (btes.size() != 1) continue;
                    File f = new File(name + "/" + btes.get(0).getFileName(), "", Files.size(btes.get(0)));
                    out.add(new Item("", name, name, f, List.of(f), null));
                }
            }
        } catch (IOException ignored) {
            // an unreadable folder: only the repository themes are listed
        }
        return out;
    }

    // ---------- where they go ----------

    /** components/ of the active Patchbay, or null before Patchbay is installed. */
    static Path components() {
        String v = PatchbayLauncher.currentVersion();
        return v == null ? null : PatchbayLauncher.folderOf(v).resolve("components");
    }

    /** Where a theme sits in components/: its folder, or its .bte file for a lone file. */
    static Path target(Path components, Item item) {
        return item.isFolder() ? components.resolve(item.name()) : components.resolve(stem(leaf(item.bte().path())) + ".bte");
    }

    private static Path installedBte(Path components, Item item) {
        Path t = target(components, item);
        return item.isFolder() ? t.resolve(leaf(item.bte().path())) : t;
    }

    /** 2 = not installed, 0 = installed but the repository has another version, 1 = up to date. */
    static int rank(Path components, Item item) {
        if (components == null) return 2;
        if (item.isLocal()) return 1; // only ever listed because it is there
        Path bte = installedBte(components, item);
        if (!Files.isRegularFile(bte)) return 2;
        try {
            return Devices.gitBlobSha(bte).equals(item.bte().sha()) ? 1 : 0;
        } catch (IOException | RuntimeException e) {
            return 0;
        }
    }

    interface Fetcher { void fetch(String repo, String path, Path target) throws IOException; }

    /** Installs one theme: every file is checked against its listed hash before the old copy is replaced. */
    static void install(Path components, Item item, Fetcher fetcher) throws IOException {
        Files.createDirectories(components);
        Path staging = Files.createTempDirectory(components, ".theme-");
        try {
            for (File f : item.files()) {
                String rel = item.isFolder() ? f.path().substring(item.folder().length() + 1) : leaf(f.path());
                Path out = staging.resolve(rel).normalize();
                if (!out.startsWith(staging)) throw new IOException(item.name() + ": " + rel);
                Files.createDirectories(out.getParent());
                fetcher.fetch(item.repo(), f.path(), out);
                if (!Devices.gitBlobSha(out).equals(f.sha()))
                    throw new IOException(item.name() + ": " + PatchbayLauncher.t("the file differs from the listed version. Click Refresh and try again."));
            }
            Path target = target(components, item);
            remove(target);
            Path made = item.isFolder() ? staging : staging.resolve(stem(leaf(item.bte().path())) + ".bte");
            Files.move(made, target, StandardCopyOption.ATOMIC_MOVE);
        } finally {
            remove(staging);
        }
    }

    static void remove(Path p) throws IOException {
        if (!Files.exists(p, LinkOption.NOFOLLOW_LINKS)) return;
        try (var walk = Files.walk(p)) {
            for (Path q : walk.sorted(Comparator.reverseOrder()).toList()) Files.deleteIfExists(q);
        }
    }

    // ---------- which theme Patchbay uses ----------

    /** Patchbay's ID for a theme named only by its folder or file (its ComponentCatalog.derivedId). */
    static String derivedId(String name) {
        String plain = Normalizer.normalize(name, Normalizer.Form.NFKD).replaceAll("\\p{M}+", "").toLowerCase(Locale.ROOT);
        String id = plain.replaceAll("[^a-z0-9_.-]+", "-").replaceAll("-{2,}", "-").replaceAll("^[-_.]+|[-_.]+$", "");
        if (id.isEmpty()) {
            try {
                id = HexFormat.of().formatHex(java.security.MessageDigest.getInstance("SHA-256").digest(name.getBytes(StandardCharsets.UTF_8))).substring(0, 8);
            } catch (java.security.NoSuchAlgorithmException never) {
                id = "theme";
            }
        }
        return Character.isLetter(id.charAt(0)) ? id : "c-" + id;
    }

    /** The ID Patchbay gives an installed theme: its mod.json's component.id, else the derived one. */
    static String idOf(Path components, Item item) {
        if (components != null && item.isFolder()) {
            Path manifest = target(components, item).resolve("mod.json");
            try {
                if (Files.isRegularFile(manifest)) {
                    Object c = Mods.Json.object(Mods.Json.parse(Files.readString(manifest))).get("component");
                    String id = c instanceof Map ? Mods.Json.text(Mods.Json.object(c), "id") : null;
                    if (id != null && !id.isBlank()) return id;
                }
            } catch (IOException | RuntimeException ignored) { }
        }
        return derivedId(item.isFolder() ? item.name() : stem(leaf(item.bte().path())));
    }

    private static Path selectionFile() { return Devices.patchbaySettings().resolve("selected-components.properties"); }

    static Properties load(Path file) {
        Properties p = new Properties();
        if (Files.isRegularFile(file)) {
            try (Reader r = Files.newBufferedReader(file, StandardCharsets.UTF_8)) { p.load(r); } catch (IOException ignored) { }
        }
        return p;
    }

    static void store(Path file, Properties p, String comment) throws IOException {
        Files.createDirectories(file.getParent());
        try (Writer w = Files.newBufferedWriter(file, StandardCharsets.UTF_8)) { p.store(w, comment); }
    }

    /** The theme ID chosen in Patchbay, when Framework: Themes is ticked; else null. */
    static String activeId() {
        if (!"true".equals(load(Mods.enabledFile()).getProperty("mod." + FRAMEWORK_ID))) return null;
        String ids = load(selectionFile()).getProperty(SELECTION_KEY, "").trim();
        return ids.isEmpty() ? null : ids.split(",")[0];
    }

    /**
     * Chooses a theme in Patchbay's settings and ticks Framework: Themes; id null unticks it. Patchbay must be closed.
     * A Framework: Themes set aside with Patchbay's "Disable Mod" is enabled again, as Patchbay's own Enable Mod
     * does: Patchbay clears the tick of a disabled mod when it opens, so the theme would never load (issue #4).
     */
    static void choose(String id) throws IOException {
        Properties enabled = load(Mods.enabledFile());
        enabled.setProperty("mod." + FRAMEWORK_ID, Boolean.toString(id != null));
        if (id != null) {
            Properties selection = load(selectionFile());
            selection.setProperty(SELECTION_KEY, id);
            store(selectionFile(), selection, "BML v3 requested component selections; never auto-substitute unavailable IDs.");
            if (frameworkDisabled()) {
                Properties settings = load(settingsFile());
                List<String> rest = new ArrayList<>();
                for (String part : settings.getProperty(DISABLED_KEY, "").split(","))
                    if (!part.isBlank() && !part.strip().equals(FRAMEWORK_ID)) rest.add(part.strip());
                settings.setProperty(DISABLED_KEY, String.join(",", rest));
                store(settingsFile(), settings, "BML settings");
            }
        }
        store(Mods.enabledFile(), enabled, "BML enabled mods");
    }

    /** Patchbay's settings, where its "Disable Mod" list is kept (mods.disabled, comma-separated IDs). */
    private static Path settingsFile() { return Devices.patchbaySettings().resolve("bml.properties"); }
    private static final String DISABLED_KEY = "mods.disabled";

    /** Whether Framework: Themes is set aside with Patchbay's "Disable Mod". */
    static boolean frameworkDisabled() {
        for (String part : load(settingsFile()).getProperty(DISABLED_KEY, "").split(","))
            if (part.strip().equals(FRAMEWORK_ID)) return true;
        return false;
    }

    /** For reports: the chosen theme and the state of Framework: Themes in Patchbay's settings. */
    static String reportLine() {
        String ids = load(selectionFile()).getProperty(SELECTION_KEY, "").trim();
        String tick = load(Mods.enabledFile()).getProperty("mod." + FRAMEWORK_ID, "not set");
        return (ids.isEmpty() ? "none chosen" : ids) + " (Framework: Themes ticked: " + tick + (frameworkDisabled() ? ", disabled in Patchbay" : "") + ")";
    }

    // ---------- the section ----------

    static final class Panel extends JPanel {
        /** fault: why the installed theme file is no theme for Bitwig 6, or null. */
        private record Row(Item item, int rank, boolean active, String fault) { }

        /** Every theme; rows holds the ones the side panel's choice, Author and Search let through. */
        private final List<Row> allRows = new ArrayList<>();
        private final List<Row> rows = new ArrayList<>();
        private final SidePanel side = new SidePanel("themesSide", key -> refilter());
        private final AbstractTableModel model = new AbstractTableModel() {
            private final String[] columns = { PatchbayLauncher.t("Theme"), PatchbayLauncher.t("Version"), "" };
            @Override public int getRowCount() { return rows.size(); }
            @Override public int getColumnCount() { return columns.length; }
            @Override public String getColumnName(int c) { return columns[c]; }
            @Override public boolean isCellEditable(int r, int c) { return false; }
            @Override public Object getValueAt(int r, int c) { return rows.get(r).item().name(); }
        };
        private final JTable table = new JTable(model);
        /** Author: the account the theme's repository belongs to. */
        private final Theme.AuthorBox authorBox = new Theme.AuthorBox("themesAuthor", this::refilter);
        private final Theme.HintField searchField = new Theme.HintField(PatchbayLauncher.t("Search"));
        /** "N themes need attention" above the list; a click shows the Problems list. */
        private final Theme.UpdateBar problemBar = new Theme.UpdateBar(() -> side.choose(Rows.PROBLEMS));
        private final JLabel subtitle = Theme.label(" ", Theme.text(14f), Theme.MUTED);
        private final Theme.Card details = new Theme.Card(new BorderLayout(), Theme.FRAME);
        /** Shown over the list while two or more rows are selected. */
        private final JPanel batchBar = new Theme.Card(new FlowLayout(FlowLayout.LEFT, 8, 6), Theme.FRAME);
        private final JComponent batchRow = Rows.spaced(batchBar), problemRow = Rows.spaced(problemBar);
        private final JButton updateAllButton = Theme.button(" ", "secondary");
        private final JButton selectAllButton = Rows.selectAll(table);
        private final JButton refreshButton = Theme.button(PatchbayLauncher.t("Refresh"), "secondary");
        private final JButton addFileButton = Theme.button(PatchbayLauncher.t("Add a file…"), "secondary");
        private final JLabel status = Theme.label(" ", Theme.text(14f), Theme.MUTED);
        /** The progress meter under the list. */
        private final Theme.Leds leds = new Theme.Leds();
        private final Map<String, BufferedImage> previews = new HashMap<>();
        /** Browse: the list's rows as cards. */
        private final Store store;
        private List<Item> items = List.of();
        private boolean busy, loaded;
        private int rebuildGen; // event thread only
        /** GitHub is asked behind a list kept from the last run (controls stay usable); keepScroll: the fresh list leaves the scroll alone. */
        private boolean refreshing, keepScroll;
        /** For -Dlauncher.timing: what the next list shown is. */
        private String timed;
        /** My gear (false): only what is installed, with Add from file; Browse (true): everything the sources offer. */
        private boolean browse;

        void browseMode(boolean on) {
            addFileButton.setVisible(!on);
            store.browse(on);
            if (on == browse) return;
            browse = on;
            refilter();
        }
        private String shownPreview;
        /** A theme to select at the next rebuild (the one just added from a file). */
        private String selectNext;

        private static String key(Item i) { return i.repo() + "/" + i.bte().path(); }
        private static String authorOf(Item i) { return i.isLocal() ? "" : Theme.owner(i.repo()); }

        /** Where the theme lies in its source: its folder or file in the repository, "local file" for one added here. */
        private static String placeOf(Item i) {
            return i.isLocal() ? i.source() : i.repo().substring(i.repo().indexOf('/') + 1) + (i.isFolder() ? "/" + i.folder() : "");
        }

        private static String versionLine(Row r) {
            return r.rank() == 0 ? PatchbayLauncher.t("new version")
                : r.rank() == 1 ? PatchbayLauncher.t("installed") : "";
        }

        private static String stateOf(Row r) {
            return r.active() ? PatchbayLauncher.t("Active in Patchbay")
                : r.rank() == 2 ? PatchbayLauncher.t("Not installed") : PatchbayLauncher.t("Installed, not active");
        }

        private Rows.Look look(int r) {
            Row row = rows.get(r);
            Item i = row.item();
            String chip = row.active() ? PatchbayLauncher.t("active") : i.isLocal() ? PatchbayLauncher.t("local") : null;
            return new Rows.Look(i.name(), chip, row.active() ? Theme.ACCENT : Theme.MUTED, null,
                row.fault() != null ? row.fault() : placeOf(i), authorOf(i), row.fault() != null, false, versionLine(row), row.rank() == 0,
                row.rank() == 2 ? Rows.INSTALL : row.active() ? Rows.ON : Rows.OFF,
                row.rank() == 2 ? null : row.active() ? PatchbayLauncher.t("Turn themes off") : PatchbayLauncher.t("Use this theme"));
        }

        Panel() {
            super(new BorderLayout());
            Rows.style(table, new Rows.Cells(this::look, null, () -> busy), false);
            Rows.menuOn(table, this::rowMenu);
            table.getSelectionModel().addListSelectionListener(e -> { if (!e.getValueIsAdjusting()) { showSelected(); refreshButtons(); } });
            // the switch, Install and Update sit in the row: a click on them acts on that theme
            table.addMouseListener(new java.awt.event.MouseAdapter() {
                @Override public void mouseClicked(java.awt.event.MouseEvent e) {
                    int r = table.rowAtPoint(e.getPoint()), c = table.columnAtPoint(e.getPoint());
                    if (r < 0 || busy || !SwingUtilities.isLeftMouseButton(e)) return;
                    Row row = rows.get(r);
                    if (c == 2 && row.rank() != 2) flip(row);
                    else if (c == 2) installItems(List.of(row.item()));
                    else if (c == 1 && row.rank() == 0 && Rows.onUpdateKey(table, e, r, c)) installItems(List.of(row.item()));
                }
            });
            // Space flips the theme's switch, as it does a switch that has the focus (one theme is active at a time)
            table.getInputMap(JComponent.WHEN_FOCUSED).put(KeyStroke.getKeyStroke(java.awt.event.KeyEvent.VK_SPACE, 0), "switchTheme");
            table.getActionMap().put("switchTheme", new AbstractAction() {
                @Override public void actionPerformed(java.awt.event.ActionEvent e) {
                    List<Row> chosen = selectedRows();
                    if (!busy && chosen.size() == 1 && chosen.get(0).rank() != 2) flip(chosen.get(0));
                }
            });
            Theme.focusSearch(this, searchField);

            details.setBorder(new EmptyBorder(18, 18, 18, 18));
            batchBar.setBorder(new EmptyBorder(0, 6, 0, 6));
            problemBar.head = n -> n == 1 ? PatchbayLauncher.t("1 theme needs attention")
                : PatchbayLauncher.t("{n} themes need attention").replace("{n}", String.valueOf(n));

            searchField.setPreferredSize(new Dimension(220, 32));
            Rows.onTyping(searchField, this::refilter);
            JPanel tools = Theme.toolbar(8, authorBox, searchField, addFileButton); // after every part has its size
            store = new Store("themes", table, this::card, r -> { if (!busy) installItems(List.of(rows.get(r).item())); }, this::rowMenu, this::refilter);
            store.filters(authorBox, false);
            Store.askRecommended(this::refilter);
            JComponent body = Rows.page(store.tools(tools), Theme.row(8, updateAllButton, selectAllButton), SidePanel.beside(side, Rows.listWith(table, store, problemRow, batchRow)),
                refreshButton, details, status, leds);
            add(Theme.listPage(PatchbayLauncher.t("Themes"), subtitle, null, body, null, null), BorderLayout.CENTER);

            updateAllButton.addActionListener(e -> installItems(allRows.stream().filter(r -> r.rank() == 0).map(Row::item).toList()));
            updateAllButton.setVisible(false);
            refreshButton.addActionListener(e -> { PatchbayLauncher.refreshNow(); reload(); });
            addFileButton.setToolTipText(PatchbayLauncher.t("Add a theme from a .bte file on this computer (themes for Bitwig 6 only)"));
            addFileButton.addActionListener(e -> addFile());
            showSelected();
            refreshButtons();
        }

        void shown() { if (!loaded) reload(); }
        void sourcesChanged() { if (loaded) reload(); }
        /** Patchbay was installed or updated: its components/ folder changed. */
        void patchbayChanged() { if (loaded) rebuild(); }

        /** The selected rows, in the list's order. */
        private List<Row> selectedRows() {
            List<Row> out = new ArrayList<>();
            for (int r : table.getSelectedRows()) if (r < rows.size()) out.add(rows.get(r));
            return out;
        }

        /** The switch of an installed theme: on makes it the theme, off turns themes off. */
        private void flip(Row row) {
            Path components = components();
            if (components == null) return;
            if (row.active()) turnOff(); else choose(row.item(), components);
        }

        void reload() {
            if (busy || refreshing) return;
            // the first time, the list kept from the last run shows at once and GitHub is asked behind it
            ListCache.Kept<Item> kept = loaded ? null : ListCache.read("themes", Sources.THEMES, Item.class);
            loaded = true;
            if (kept != null) {
                refreshing = true;
                items = kept.items();
                status.setText(PatchbayLauncher.t("Updating…"));
                leds.run();
                timed = "themes from the kept list";
                refreshButtons();
                rebuild();
            } else setBusy(true, PatchbayLauncher.t("Loading the theme list…"));
            new Thread(() -> {
                try {
                    List<String> failed = new ArrayList<>();
                    List<Item> found = fetch(failed);
                    boolean stale = ListCache.cutOff();
                    if (!stale && failed.isEmpty()) ListCache.save("themes", Sources.THEMES, found, Map.of());
                    ListCache.Kept<Item> saved = kept != null || !stale ? kept : ListCache.read("themes", Sources.THEMES, Item.class); // a refresh keeps no list in hand
                    String note = stale && saved != null ? ListCache.offlineNote(saved.saved()) : failedNote(failed);
                    SwingUtilities.invokeLater(() -> { items = found; timed = timed == null ? "themes from GitHub" : timed; settle(note); rebuild(); });
                } catch (IOException | RuntimeException ex) {
                    if (kept != null) { SwingUtilities.invokeLater(() -> settle(ListCache.offlineNote(kept.saved()))); return; } // the kept list stays
                    // GitHub couldn't be read: the installed themes are still listed (rebuild adds the ones on disk)
                    // items kept as they are: on a refresh the last list still names the GitHub themes, on the first load it is empty
                    SwingUtilities.invokeLater(() -> { setBusy(false, PatchbayLauncher.t("Can't reach GitHub. Showing what's installed.")); rebuild(); });
                }
            }, "themes-list").start();
        }

        /** The load is over: the line under the list says how it went; an install running meanwhile keeps its own. */
        private void settle(String message) {
            if (!refreshing) { setBusy(false, message); return; }
            refreshing = false;
            keepScroll = true;
            if (!busy) setBusy(false, message);
        }

        /** Why an installed theme's file is no theme for Bitwig 6, or null (also when it can't be read). */
        private static String faultOf(Path components, Item item) {
            Path file = bteOnDisk(components, item);
            if (file == null) return null;
            try {
                return refusal(Files.readString(file, StandardCharsets.ISO_8859_1)) == null ? null
                    : PatchbayLauncher.t("For an older Bitwig: lacks Bitwig 6's main colours, changes very little");
            } catch (IOException | RuntimeException unread) {
                return null;
            }
        }

        /** Installed state, the active theme and the check of the files are read off the event thread. */
        private void rebuild() {
            int gen = ++rebuildGen;
            List<Item> shown = items;
            Path components = components();
            new Thread(() -> {
                String active = activeId();
                List<Row> fresh = new ArrayList<>();
                List<Item> every = new ArrayList<>(shown);
                every.addAll(localThemes(components, shown));
                for (Item i : every) {
                    int rank = rank(components, i);
                    fresh.add(new Row(i, rank, rank != 2 && active != null && active.equals(idOf(components, i)), rank == 2 ? null : faultOf(components, i)));
                }
                fresh.sort(Comparator.comparing((Row r) -> !r.active()).thenComparingInt(Row::rank)
                    .thenComparing(r -> r.item().name(), String.CASE_INSENSITIVE_ORDER));
                SwingUtilities.invokeLater(() -> {
                    if (gen != rebuildGen) return; // a newer rebuild is on its way
                    allRows.clear();
                    allRows.addAll(fresh);
                    refilter();
                    if (timed != null) ListCache.timing(timed, allRows.size());
                    timed = null;
                });
            }, "themes-rows").start();
        }

        /** True when the side panel's list holds the row. */
        private static boolean inList(String list, Row r) {
            return switch (list) {
                case Rows.INSTALLED -> r.rank() != 2;
                case Rows.UPDATES -> r.rank() == 0;
                case Rows.PROBLEMS -> r.fault() != null;
                case Rows.NEW -> r.rank() == 2;
                default -> true;
            };
        }

        /** The rows the side panel's list, Author and Search let through; the counts, the banner and the selection. */
        private void refilter() {
            Set<String> keep = new HashSet<>();
            for (Row r : selectedRows()) keep.add(key(r.item()));
            Path components = components();
            String typed = searchField.getText();
            authorBox.refill(allRows.stream().map(r -> authorOf(r.item())).toList());
            List<Row> found = allRows.stream().filter(r -> (browse || r.rank() != 2) && authorBox.accepts(authorOf(r.item()))
                && Mods.matches(typed, r.item().name(), authorOf(r.item()), r.item().source(), r.item().folder())).toList();
            side.show(Rows.smartLists(browse ? List.of(SidePanel.ALL, Rows.INSTALLED, Rows.NEW) : List.of(SidePanel.ALL, Rows.UPDATES, Rows.PROBLEMS),
                list -> (int) found.stream().filter(r -> inList(list, r)).count()), List.of());
            String list = side.selected();
            rows.clear();
            for (Row r : found) if (inList(list, r) && (!browse || store.accepts(storeState(r), true))) rows.add(r);
            // the sources give themes no download counts or dates: every order but name falls back to it
            if (browse) rows.sort(Store.order(store.sortBox.chosen(), r -> -1, r -> "", r -> "", r -> r.item().name()));
            model.fireTableDataChanged();
            store.recommend(browse ? recommended(list) : List.of());
            int updates = (int) allRows.stream().filter(r -> r.rank() == 0).count();
            Rows.versionWidth(table, rows.stream().anyMatch(r -> r.rank() == 0));
            long have = allRows.stream().filter(r -> r.rank() != 2).count();
            String activeName = allRows.stream().filter(Row::active).map(r -> r.item().name()).findFirst().orElse(null);
            subtitle.setText(components == null ? PatchbayLauncher.t("Install Patchbay first.")
                : !loaded ? " " : PatchbayLauncher.t("Listed: ") + allRows.size()
                    + " · " + PatchbayLauncher.t("installed: ") + have
                    + " · " + (activeName == null ? PatchbayLauncher.t("no active theme")
                        : PatchbayLauncher.t("active: ") + activeName));

            String select = System.getProperty("launcher.select"); // offline test: show this theme's details
            if (select == null) select = selectNext;
            selectNext = null;
            table.clearSelection();
            int first = -1;
            for (int r = 0; r < rows.size(); r++) {
                Item i = rows.get(r).item();
                if (select != null ? key(i).equals(select) || i.name().equals(select) : keep.contains(key(i))) {
                    table.addRowSelectionInterval(r, r);
                    if (first < 0) first = r;
                }
            }
            if (first < 0 && !rows.isEmpty()) { first = 0; table.setRowSelectionInterval(0, 0); }
            if (first >= 0 && !keepScroll) table.scrollRectToVisible(table.getCellRect(first, 0, true));
            keepScroll = false;
            updateAllButton.setText(PatchbayLauncher.t("Update all (") + updates + ")");
            updateAllButton.setVisible(updates > 0);
            int problems = (int) found.stream().filter(r -> r.fault() != null).count(); // the rows this panel shows
            problemBar.show(problems, PatchbayLauncher.t("for an older Bitwig"));
            problemRow.setVisible(!browse && problems > 0 && !list.equals(Rows.PROBLEMS)); // Browse has no Problems list
            showSelected();
            refreshButtons();
        }

        /** Right-click on a theme: what can be done with the selected themes. */
        private JPopupMenu rowMenu() {
            JPopupMenu menu = Theme.menu();
            List<Row> chosen = selectedRows();
            if (chosen.isEmpty()) return menu;
            boolean ready = !busy && components() != null;
            int n = chosen.size();
            List<Item> toInstall = chosen.stream().filter(r -> r.rank() == 2).map(Row::item).toList();
            List<Item> toUpdate = chosen.stream().filter(r -> r.rank() == 0).map(Row::item).toList();
            List<Row> mine = chosen.stream().filter(r -> r.rank() != 2).toList();
            Row row = chosen.get(0);
            if (n == 1 && row.rank() != 2)
                menu.add(Theme.item(row.active() ? PatchbayLauncher.t("Turn themes off") : PatchbayLauncher.t("Use this theme"), null, ready, () -> flip(row)));
            if (!toUpdate.isEmpty()) menu.add(Theme.item(Rows.counted(Rows.updateWord(), toUpdate.size()), null, ready, () -> installItems(toUpdate)));
            if (!toInstall.isEmpty()) menu.add(Theme.item(Rows.counted(Rows.installWord(), toInstall.size()), null, ready, () -> installItems(toInstall)));
            if (!mine.isEmpty()) menu.add(Theme.item(Rows.counted(PatchbayLauncher.t("Uninstall"), mine.size()), null, ready, () -> removeThemes(mine)));
            if (n == 1 && !row.item().isLocal()) {
                menu.addSeparator();
                menu.add(Theme.item(PatchbayLauncher.t("Project page"), null, true,
                    () -> Platform.open("https://github.com/" + row.item().repo() + (row.item().isFolder() ? "/tree/HEAD/" + row.item().folder().replace(" ", "%20") : ""))));
            }
            menu.addSeparator();
            menu.add(Theme.item(n == 1 ? PatchbayLauncher.t("Copy name") : PatchbayLauncher.t("Copy names"), null, true,
                () -> Rows.copy(String.join("\n", chosen.stream().map(r -> r.item().name()).toList()))));
            return menu;
        }

        /** The bar over the list while two or more themes are selected: what can be done with all of them at once. */
        private void refreshButtons() {
            boolean ready = !busy && components() != null;
            List<Row> chosen = selectedRows();
            batchBar.removeAll();
            if (chosen.size() >= 2) {
                List<Item> toInstall = chosen.stream().filter(r -> r.rank() == 2).map(Row::item).toList();
                List<Item> toUpdate = chosen.stream().filter(r -> r.rank() == 0).map(Row::item).toList();
                List<Row> mine = chosen.stream().filter(r -> r.rank() != 2).toList();
                batchBar.add(Theme.label(PatchbayLauncher.t("{n} selected").replace("{n}", String.valueOf(chosen.size())), Theme.medium(13f), Theme.TEXT));
                if (!toInstall.isEmpty()) batchBar.add(Rows.small(Rows.installWord() + " (" + toInstall.size() + ")", "primary", ready, () -> installItems(toInstall)));
                if (!toUpdate.isEmpty()) batchBar.add(Rows.small(Rows.updateWord() + " (" + toUpdate.size() + ")", "primary", ready, () -> installItems(toUpdate)));
                if (!mine.isEmpty()) batchBar.add(Rows.small(PatchbayLauncher.t("Uninstall"), "danger", ready, () -> removeThemes(mine)));
            }
            batchRow.setVisible(chosen.size() >= 2);
            batchBar.revalidate();
            batchBar.repaint();
            updateAllButton.setEnabled(ready);
            selectAllButton.setEnabled(!rows.isEmpty());
            addFileButton.setEnabled(ready);
            refreshButton.setEnabled(!busy && !refreshing);
            table.repaint();
        }

        private void setBusy(boolean b, String text) {
            busy = b;
            table.putClientProperty("launcher.busy", b); // no "Nothing here" line while the list loads
            if (store != null) store.busy(b);
            status.setText(text == null || text.isEmpty() ? " " : text);
            if (b) leds.run(); else leds.stop();
            refreshButtons();
        }

        /** The side card: the theme's picture, its switch and keys, how it takes effect and where it comes from. */
        private void showSelected() {
            details.removeAll();
            int r = table.getSelectionModel().getLeadSelectionIndex();
            if (r < 0 || !table.isRowSelected(r)) r = table.getSelectedRow();
            details.fadeInFor(r < 0 || r >= rows.size() ? "" : rows.get(r).item().repo() + "/" + rows.get(r).item().name()); // a new pick fades in, a refresh does not
            JPanel col = new JPanel();
            col.setOpaque(false);
            col.setLayout(new BoxLayout(col, BoxLayout.Y_AXIS));
            if (r < 0 || r >= rows.size()) {
                col.add(Theme.wrapped(PatchbayLauncher.t("A theme changes Bitwig's colours. Click a theme in the list to see a preview."), 226, Theme.MUTED, 13f));
                details.add(col, BorderLayout.NORTH);
                details.revalidate();
                details.repaint();
                return;
            }
            Row row = rows.get(r);
            Item item = row.item();
            Path components = components();
            boolean ready = !busy && components != null;
            Theme.Picture preview = new Theme.Picture(282, 280);
            preview.setAlignmentX(LEFT_ALIGNMENT);
            preview.getAccessibleContext().setAccessibleName(PatchbayLauncher.t("Theme preview: ") + item.name());
            col.add(preview);
            col.add(Box.createVerticalStrut(14));
            col.add(Rows.left(Theme.label(item.name(), Theme.bold(20f), Theme.TEXT)));
            col.add(Box.createVerticalStrut(2));
            col.add(Rows.left(Theme.label(item.isLocal() ? item.source() : authorOf(item), Theme.text(13f), Theme.MUTED)));
            col.add(Box.createVerticalStrut(12));

            // the state, with the switch at the card's edge: on makes it the theme
            Theme.Switch sw = null;
            if (row.rank() != 2 && components != null) {
                sw = new Theme.Switch(row.active(), PatchbayLauncher.t("Use this theme, or turn themes off"),
                    on -> flip(row)); // rebuild redraws the card
                sw.setEnabled(!busy);
            }
            col.add(Rows.stateLine(row.rank() == 0 ? versionLine(row) : null, stateOf(row), sw));
            col.add(Box.createVerticalStrut(10));
            List<JButton> keys = new ArrayList<>();
            if (row.rank() == 0) keys.add(Rows.small(Rows.updateWord(), "primary", ready, () -> installItems(List.of(item))));
            if (row.rank() == 2) keys.add(Rows.small(Rows.installWord(), "primary", ready, () -> installItems(List.of(item))));
            if (row.rank() != 2) keys.add(Rows.small(PatchbayLauncher.t("Uninstall"), "danger", ready, () -> removeThemes(List.of(row))));
            col.add(Rows.line(Rows.keys(keys)));
            col.add(Box.createVerticalStrut(14));

            if (row.fault() != null) {
                col.add(Rows.left(Theme.wrapped(row.fault() + ".", 226, Theme.FAULT_TEXT, 13f)));
                col.add(Box.createVerticalStrut(12));
            }
            col.add(Rows.left(Theme.wrapped(PatchbayLauncher.t("After changing the theme, click Restart Bitwig."), 226, Theme.SOFT, 13f)));
            col.add(Box.createVerticalStrut(10));
            List<JButton> links = new ArrayList<>();
            if (!item.isLocal()) links.add(Rows.small(PatchbayLauncher.t("Project page"), "secondary", true,
                () -> Platform.open("https://github.com/" + item.repo() + (item.isFolder() ? "/tree/HEAD/" + item.folder().replace(" ", "%20") : ""))));
            links.add(Rows.small(PatchbayLauncher.t("Show folder"), "secondary", components != null, () -> {
                try { Files.createDirectories(components); } catch (IOException ignored) { }
                Platform.open(components.toString());
            }));
            col.add(Rows.line(Rows.keys(links)));
            col.add(Box.createVerticalStrut(14));

            // compatibility is known once the theme's file is on this computer: Bitwig 6's main colours are in it or not
            List<String[]> facts = new ArrayList<>();
            if (row.rank() != 2) facts.add(new String[] { PatchbayLauncher.t("Compatibility"),
                row.fault() == null ? "Bitwig 6" : PatchbayLauncher.t("an older Bitwig") });
            facts.add(new String[] { PatchbayLauncher.t("Files"), String.valueOf(item.files().size()) });
            facts.add(new String[] { PatchbayLauncher.t("Size"), Math.max(1, item.size() / 1024) + " KB" });
            facts.add(new String[] { PatchbayLauncher.t("Source"), item.source() });
            col.add(Rows.line(Theme.facts(facts.toArray(new String[0][]))));
            details.add(Theme.scrolling(col), BorderLayout.CENTER);
            details.revalidate();
            details.repaint();

            if (item.preview() == null) {
                // no screenshot with the theme: a picture of its own colours, when the theme is on this computer
                Path file = bteOnDisk(components, item);
                if (file != null) {
                    try { preview.setImage(drawnPreview(Files.readString(file, StandardCharsets.ISO_8859_1))); }
                    catch (IOException | RuntimeException ignored) { /* no picture then */ }
                }
                return;
            }
            String k = item.repo() + "/" + item.preview();
            shownPreview = k;
            BufferedImage have = previews.get(k);
            if (have != null) { preview.setImage(have); return; }
            new Thread(() -> {
                BufferedImage got;
                try { got = loadPreview(item); } catch (java.io.UncheckedIOException offline) { got = null; } // the card just has no picture
                BufferedImage icon = got;
                SwingUtilities.invokeLater(() -> {
                    if (icon != null) previews.put(k, icon);
                    if (k.equals(shownPreview)) { preview.setImage(icon); details.revalidate(); }
                });
            }, "themes-preview").start();
        }

        /** The Recommended strip: themes not installed yet from the sources on the author's list; only over the whole list. */
        private List<Integer> recommended(String list) {
            if (!list.equals(SidePanel.ALL) || !searchField.getText().isBlank() || store.filtered()) return List.of();
            List<Integer> out = new ArrayList<>();
            for (int i = 0; i < rows.size() && out.size() < 8; i++)
                if (rows.get(i).rank() == 2 && Store.recommended(Sources.THEMES, rows.get(i).item().repo())) out.add(i);
            return out;
        }

        /** A theme as a card in Browse: its screenshot, or a picture of its own colours when it is on this computer. */
        private static int storeState(Row r) { return r.rank() == 0 ? Store.UPDATE : r.rank() == 2 ? Store.INSTALL : Store.INSTALLED; }

        private Store.Card card(int index) {
            Row r = rows.get(index);
            Item it = r.item();
            Path file = it.preview() == null ? bteOnDisk(components(), it) : null;
            java.util.function.Supplier<BufferedImage> picture = it.preview() != null ? () -> loadPreview(it) : file == null ? null : () -> {
                try { return drawnPreview(Files.readString(file, StandardCharsets.ISO_8859_1)); }
                catch (IOException e) { return null; }
            };
            int state = storeState(r);
            String about = r.fault() != null ? r.fault() : r.active() ? PatchbayLauncher.t("In use") : ""; // its folder says nothing here: the made line instead
            return new Store.Card(it.name(), "", null, "interface", it.isLocal() ? it.source() : authorOf(it), about, -1, state,
                picture == null ? null : key(it) + "|" + it.preview(), picture, null, PatchbayLauncher.t("Colour theme for Bitwig"), "");
        }

        private BufferedImage loadPreview(Item item) {
            try {
                BufferedImage img;
                if (fixtures() != null) {
                    Path f = fixtures().resolve(item.repo().replace('/', '_')).resolve(item.preview());
                    if (!Files.isRegularFile(f)) return null;
                    img = ImageIO.read(f.toFile());
                } else {
                    Path temp = Files.createTempFile("patchbay-theme", ".img");
                    try {
                        PatchbayLauncher.download(Devices.rawUrl(item.repo(), item.preview()), temp, null);
                        img = ImageIO.read(temp.toFile());
                    } finally {
                        Files.deleteIfExists(temp);
                    }
                }
                if (img == null) return null;
                return Theme.shrink(img, 640);
            } catch (IOException e) {
                throw new java.io.UncheckedIOException(e); // no network now: the store asks again later
            } catch (RuntimeException e) {
                return null;
            }
        }

        /** Patchbay reads its settings when it starts and writes them when it closes, so it must be closed here. */
        private boolean patchbayClosed() {
            if (!Platform.patchbayRunning()) return true;
            JOptionPane.showMessageDialog(this, PatchbayLauncher.t("Close the Patchbay window, then try again."),
                "fatyzzz Launcher", JOptionPane.WARNING_MESSAGE);
            return false;
        }

        private void choose(Item item, Path components) {
            if (!patchbayClosed()) { SwingUtilities.invokeLater(this::showSelected); return; } // the card's switch goes back
            try {
                Themes.choose(idOf(components, item));
                status.setText(PatchbayLauncher.t("Theme set: \"") + item.name()
                    + PatchbayLauncher.t("\". It shows at the next start of Bitwig."));
            } catch (IOException ex) {
                JOptionPane.showMessageDialog(this, String.valueOf(ex.getMessage()), "fatyzzz Launcher", JOptionPane.ERROR_MESSAGE);
            }
            rebuild();
        }

        private void turnOff() {
            if (!patchbayClosed()) { SwingUtilities.invokeLater(this::showSelected); return; } // the card's switch goes back
            try {
                Themes.choose(null);
                status.setText(PatchbayLauncher.t("Themes are off. Bitwig gets its own colours back at the next start."));
            } catch (IOException ex) {
                JOptionPane.showMessageDialog(this, String.valueOf(ex.getMessage()), "fatyzzz Launcher", JOptionPane.ERROR_MESSAGE);
            }
            rebuild();
        }

        /** Deletes installed themes from Patchbay; when the active one goes, themes are turned off. */
        private void removeThemes(List<Row> chosen) {
            Path components = components();
            List<Row> mine = chosen.stream().filter(r -> r.rank() != 2).toList();
            if (mine.isEmpty() || components == null) return;
            List<String> names = mine.stream().map(r -> r.item().name()).limit(8).toList();
            String named = mine.size() == 1 ? names.get(0)
                : mine.size() + PatchbayLauncher.t(" themes: ") + String.join(", ", names) + (mine.size() > 8 ? ", …" : "");
            String question = PatchbayLauncher.t("Uninstall ") + named + "?\n\n"
                + PatchbayLauncher.t("The files are deleted from Patchbay. To bring a theme back, install it again.");
            String remove = PatchbayLauncher.t("Uninstall"), cancel = PatchbayLauncher.t("Cancel");
            if (JOptionPane.showOptionDialog(this, Theme.message(question), "fatyzzz Launcher", JOptionPane.DEFAULT_OPTION, JOptionPane.WARNING_MESSAGE,
                    null, new String[] { remove, cancel }, cancel) != 0) return;
            boolean active = mine.stream().anyMatch(Row::active);
            if (active && !patchbayClosed()) return;
            try {
                for (Row r : mine) Themes.remove(target(components, r.item()));
                if (active) Themes.choose(null);
                status.setText(PatchbayLauncher.t("Uninstalled: ") + named);
            } catch (IOException ex) {
                JOptionPane.showMessageDialog(this, String.valueOf(ex.getMessage()), "fatyzzz Launcher", JOptionPane.ERROR_MESSAGE);
            }
            rebuild();
        }

        /** Picks a .bte file on this computer and adds it, if it is a theme for Bitwig 6. */
        private void addFile() {
            Path components = components();
            if (busy || components == null) return;
            FileDialog pick = new FileDialog((Frame) SwingUtilities.getWindowAncestor(this),
                PatchbayLauncher.t("Choose a theme file (.bte)"), FileDialog.LOAD);
            pick.setFilenameFilter((dir, name) -> name.toLowerCase(Locale.ROOT).endsWith(".bte"));
            if (Platform.WINDOWS) pick.setFile("*.bte");
            pick.setVisible(true);
            // when the system's file window closes, the keyboard focus would land on the first tab; it stays in this list
            SwingUtilities.invokeLater(table::requestFocusInWindow);
            if (pick.getFile() == null) return;
            Path file = Path.of(pick.getDirectory(), pick.getFile());
            try {
                Path target = localTarget(components, file);
                if (Files.exists(target)) {
                    int answer = JOptionPane.showConfirmDialog(this,
                        PatchbayLauncher.t("A theme with this name is already in Patchbay. Replace it?"),
                        "fatyzzz Launcher", JOptionPane.OK_CANCEL_OPTION, JOptionPane.QUESTION_MESSAGE);
                    if (answer != JOptionPane.OK_OPTION) return;
                }
                Themes.addFile(components, file);
                status.setText(PatchbayLauncher.t("Added. Turn it on with the switch in its row."));
                selectNext = stem(file.getFileName().toString());
            } catch (IOException | RuntimeException ex) {
                JOptionPane.showMessageDialog(this, String.valueOf(ex.getMessage()), "fatyzzz Launcher", JOptionPane.WARNING_MESSAGE);
            }
            rebuild();
        }

        /** Installs these themes (new ones, or ones whose repository has another version). */
        private void installItems(List<Item> picks) {
            Path components = components();
            if (picks.isEmpty() || busy || components == null) return;
            setBusy(true, "");
            new Thread(() -> {
                try {
                    for (int n = 1; n <= picks.size(); n++) {
                        Item item = picks.get(n - 1);
                        int at = n;
                        SwingUtilities.invokeLater(() -> {
                            status.setText(PatchbayLauncher.t("Installing: ") + item.name());
                            leds.count(at, picks.size());
                        });
                        install(components, item, (repo, path, target) -> {
                            Path fx = fixtures();
                            if (fx != null) Files.copy(fx.resolve(repo.replace('/', '_')).resolve(path), target, StandardCopyOption.REPLACE_EXISTING);
                            else PatchbayLauncher.download(Devices.rawUrl(repo, path), target, null);
                        });
                    }
                    SwingUtilities.invokeLater(() -> {
                        setBusy(false, PatchbayLauncher.t("Installed. Turn a theme on with the switch in its row."));
                        rebuild();
                    });
                } catch (Exception ex) {
                    SwingUtilities.invokeLater(() -> {
                        setBusy(false, "");
                        rebuild();
                        JOptionPane.showMessageDialog(this, String.valueOf(ex.getMessage()), "fatyzzz Launcher", JOptionPane.ERROR_MESSAGE);
                    });
                }
            }, "themes-install").start();
        }
    }
}
