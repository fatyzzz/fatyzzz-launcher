import javax.imageio.ImageIO;
import javax.swing.*;
import javax.swing.border.EmptyBorder;
import javax.swing.table.AbstractTableModel;
import java.awt.*;
import java.awt.image.BufferedImage;
import java.io.*;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.security.MessageDigest;
import java.util.*;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * The devices section: native Bitwig devices kept as files in GitHub repositories (Polarity's
 * github.com/polarity/bitwig-devices built in, others from Sources). A repository's files are
 * listed with GitHub's tree API, downloaded as raw files and checked against the git blob hash
 * from that list. They are kept in the launcher's folder, one subfolder per repository and build,
 * and those subfolders are put on Patchbay's Device Folders list.
 */
final class Devices {
    private Devices() { }

    static final Pattern DEVICE_FILE = Pattern.compile("(?:(.+)/)?([^/]+)\\.(bwdevice|bwmodulator|bwmodule)");
    static final Pattern BUILD = Pattern.compile("Bitwig-[^/]+");
    /** Patchbay's framework that loads the files, and the per-user file holding its folder list. */
    static final String FRAMEWORK_ID = "custom-device-registrar";

    /** build: the "Bitwig-…" folder the file is in, or "" for a file that serves every version. */
    record Item(String repo, String build, String name, String kind, String path, String sha, long size, String type, String description) {
        String fileName() { return name + "." + kind; }
        String previewPath() { return "previews/" + name.toLowerCase(Locale.ROOT).replace(' ', '-') + ".png"; }
    }

    // ---------- catalogue ----------

    /**
     * The device files in one repository's tree (tree API JSON). folder, when given, keeps only
     * files under it. A repository with Bitwig-<version> folders is read as builds: files outside
     * them are left out, so one device never shows twice.
     */
    static List<Item> parseTree(String json, Map<String, String[]> about, String repo, String folder) {
        String prefix = folder == null || folder.isBlank() ? "" : folder.strip().replaceAll("^/+|/+$", "") + "/";
        List<String[]> found = new ArrayList<>();
        boolean hasBuilds = false;
        Map<String, Object> root = Mods.Json.object(Mods.Json.parse(json));
        for (Object e : Mods.Json.array(root.get("tree"))) {
            Map<String, Object> entry = Mods.Json.object(e);
            String path = Mods.Json.text(entry, "path"), sha = Mods.Json.text(entry, "sha");
            if (path == null || sha == null || !"blob".equals(entry.get("type")) || !path.startsWith(prefix)) continue;
            Matcher m = DEVICE_FILE.matcher(path);
            if (!m.matches()) continue;
            String first = path.contains("/") ? path.substring(0, path.indexOf('/')) : "";
            String build = BUILD.matcher(first).matches() ? first : "";
            if (!build.isEmpty()) hasBuilds = true;
            long size = entry.get("size") instanceof Double d ? d.longValue() : 0;
            found.add(new String[] { build, m.group(2), m.group(3), path, sha, String.valueOf(size) });
        }
        List<Item> out = new ArrayList<>();
        for (String[] f : found) {
            if (hasBuilds && f[0].isEmpty()) continue;
            String[] info = about.get(f[1]);
            String kind = f[2];
            String type = info != null ? info[0] : kind.equals("bwmodulator") ? "Modulator" : kind.equals("bwmodule") ? "Grid module" : "Device";
            out.add(new Item(repo, f[0], f[1], kind, f[3], f[4], Long.parseLong(f[5]), type, info == null ? "" : info[1]));
        }
        out.sort(Comparator.comparing(Item::name, String.CASE_INSENSITIVE_ORDER));
        return out;
    }

    static final Pattern README_ROW = Pattern.compile("^\\|\\s*\\[([^\\]]+)\\]\\([^)]*\\)\\s*\\|\\s*([^|]+?)\\s*\\|\\s*([^|]+?)\\s*\\|.*$");

    /** Device name to {type, what it does}, from a table in the repository's README. */
    static Map<String, String[]> parseReadme(String markdown) {
        Map<String, String[]> out = new HashMap<>();
        for (String line : markdown.split("\n")) {
            Matcher m = README_ROW.matcher(line.strip());
            if (m.matches()) out.put(m.group(1), new String[] { m.group(2), m.group(3) });
        }
        return out;
    }

    /** Who made each device, by its file's hash: read from the file's first bytes and kept between starts. */
    private static final Map<String, String> CREATORS = new java.util.concurrent.ConcurrentHashMap<>();
    private static boolean creatorsRead;

    /**
     * The device's maker as its file says it ("device_creator", else "creator", in the metadata at the start
     * of a .bwdevice / .bwmodulator / .bwmodule): a key with its length, the type 8 (text), the text's length
     * and the text. null when the bytes don't hold it.
     */
    static String creator(byte[] head) {
        for (String key : new String[] { "device_creator", "creator" }) {
            byte[] k = key.getBytes(StandardCharsets.US_ASCII);
            for (int i = 4; i + k.length + 5 <= head.length; i++) {
                if (head[i - 1] != k.length || !Arrays.equals(head, i, i + k.length, k, 0, k.length)) continue;
                int at = i + k.length;
                if (head[at] != 8) continue;
                int len = ((head[at + 1] & 0xff) << 24) | ((head[at + 2] & 0xff) << 16) | ((head[at + 3] & 0xff) << 8) | (head[at + 4] & 0xff);
                if (len <= 0 || len > 200 || at + 5 + len > head.length) continue;
                String text = new String(head, at + 5, len, StandardCharsets.UTF_8).strip();
                if (!text.isEmpty()) return text;
            }
        }
        return null;
    }

    private static Path creatorsFile() { return PatchbayLauncher.data().resolve("cache").resolve("device-creators.properties"); }

    private static synchronized void readCreators() {
        if (creatorsRead) return;
        creatorsRead = true;
        Properties p = new Properties();
        try (Reader r = Files.newBufferedReader(creatorsFile(), StandardCharsets.UTF_8)) { p.load(r); } catch (IOException none) { return; }
        for (String sha : p.stringPropertyNames()) CREATORS.put(sha, p.getProperty(sha));
    }

    private static synchronized void keepCreators() {
        Properties p = new Properties();
        p.putAll(CREATORS);
        try {
            Files.createDirectories(creatorsFile().getParent());
            try (Writer w = Files.newBufferedWriter(creatorsFile(), StandardCharsets.UTF_8)) { p.store(w, "Device makers by file hash"); }
        } catch (IOException ignored) { } // only a cache: asked again next time
    }

    /** The device's author: its maker from the file once known, else the account its source belongs to. */
    static String authorOf(Item i) {
        String c = i.sha() == null ? null : CREATORS.get(i.sha());
        if (c == null || c.isEmpty()) return Theme.owner(i.repo());
        Sources.authorSeen(i.repo(), "device:" + i.path(), c); // so the source's card names its author too
        return c;
    }

    /** Reads the maker from the file's first kilobyte (raw files don't count against GitHub's limit); "" when it has none. */
    private static String fetchCreator(Item i) throws IOException {
        java.net.HttpURLConnection c = (java.net.HttpURLConnection) java.net.URI.create(rawUrl(i.repo(), i.path())).toURL().openConnection();
        c.setRequestProperty("Range", "bytes=0-1023");
        c.setRequestProperty("User-Agent", "PatchbayLauncher");
        c.setConnectTimeout(10000);
        c.setReadTimeout(15000);
        try (InputStream in = c.getInputStream()) {
            String found = creator(in.readNBytes(1024));
            return found == null ? "" : found;
        } finally {
            c.disconnect();
        }
    }

    static String rawUrl(String repo, String path) {
        StringBuilder b = new StringBuilder("https://raw.githubusercontent.com/" + repo + "/HEAD");
        for (String part : path.split("/")) b.append('/').append(URLEncoder.encode(part, StandardCharsets.UTF_8).replace("+", "%20"));
        return b.toString();
    }

    private static Path fixtures() {
        String f = System.getProperty("launcher.fixtures"); // offline test
        return f == null ? null : Path.of(f);
    }

    /** One repository's device files; folder as in parseTree. */
    static List<Item> fetchRepo(String repo, String folder) throws IOException {
        String readme, tree;
        Path fx = fixtures();
        if (fx != null) {
            String stem = repo.replace('/', '_');
            Path t = fx.resolve(stem + ".tree.json"), r = fx.resolve(stem + ".readme.md");
            if (!Files.isRegularFile(t) && repo.equals("polarity/bitwig-devices")) { t = fx.resolve("devices-tree.json"); r = fx.resolve("devices-readme.md"); }
            tree = Files.readString(t);
            readme = Files.isRegularFile(r) ? Files.readString(r) : "";
        } else {
            tree = PatchbayLauncher.httpText("https://api.github.com/repos/" + repo + "/git/trees/HEAD?recursive=1");
            try {
                readme = PatchbayLauncher.httpText(rawUrl(repo, "README.md"));
            } catch (IOException noDescriptions) {
                readme = "";
            }
        }
        return parseTree(tree, parseReadme(readme), repo, folder);
    }

    /** Every enabled device source's files; a source that fails is skipped unless all fail, and noted in failed ("owner/name: why"). */
    static List<Item> fetch(List<String> failed) throws IOException {
        List<Item> all = new ArrayList<>();
        IOException failure = null;
        for (Sources.Source s : Sources.enabled(Sources.DEVICES)) {
            try {
                all.addAll(fetchRepo(s.repo(), s.filter()));
                Sources.answered(Sources.DEVICES, s.repo(), null);
            } catch (IOException | RuntimeException ex) {
                failure = ex instanceof IOException io ? io : new IOException(s.repo() + ": " + ex.getMessage());
                Sources.answered(Sources.DEVICES, s.repo(), failure);
                failed.add(s.repo() + ": " + ex.getMessage());
            }
        }
        if (all.isEmpty() && failure != null) throw failure;
        return all;
    }

    /**
     * Device files on disk, in the folders of the enabled sources, that their repository doesn't list: kept as
     * items (no hash) so they can be switched off or uninstalled. Path "removed:…" when the repository answered
     * without them; "unread:…" when its list couldn't be had (no network, rate limit), so they still show as downloaded.
     */
    static List<Item> leftovers(List<Item> listed) {
        Set<String> known = new HashSet<>(), answered = new HashSet<>();
        for (Item i : listed) { known.add(i.repo() + " " + i.build() + " " + i.fileName()); answered.add(i.repo()); }
        answered.addAll(Sources.missingRepos(Sources.DEVICES)); // a repository that is gone holds none of them any more
        List<Item> out = new ArrayList<>();
        for (Sources.Source s : Sources.enabled(Sources.DEVICES)) {
            String mark = answered.contains(s.repo()) ? "removed:" : "unread:"; // a list not had: nothing can be called removed
            Path folder = root().resolve(s.repo().replace('/', '_'));
            if (!Files.isDirectory(folder)) continue;
            try (var builds = Files.list(folder)) {
                for (Path b : builds.filter(Files::isDirectory).toList()) {
                    String build = b.getFileName().toString().equals("files") ? "" : b.getFileName().toString();
                    try (var files = Files.list(b)) {
                        for (Path f : files.filter(Files::isRegularFile).toList()) {
                            String file = f.getFileName().toString();
                            if (file.endsWith(OFF)) file = file.substring(0, file.length() - OFF.length());
                            int dot = file.lastIndexOf('.');
                            if (dot <= 0) continue;
                            String kind = file.substring(dot + 1), name = file.substring(0, dot);
                            if (!kind.equals("bwdevice") && !kind.equals("bwmodulator") && !kind.equals("bwmodule")) continue;
                            if (!known.add(s.repo() + " " + build + " " + file)) continue;
                            String type = kind.equals("bwmodulator") ? "Modulator" : kind.equals("bwmodule") ? "Grid module" : "Device";
                            out.add(new Item(s.repo(), build, name, kind, mark + build + "/" + file, "", Files.size(f), type, ""));
                        }
                    }
                }
            } catch (IOException unreadable) {
                // a folder that can't be read: nothing to show from it
            }
        }
        return out;
    }

    /** What the enabled sources' authors withdrew (withdrawn.json), "repo file" to the reason. */
    static Map<String, String> withdrawn() {
        Map<String, String> out = new HashMap<>();
        for (Sources.Source s : Sources.enabled(Sources.DEVICES))
            for (Map.Entry<String, String> e : Sources.withdrawn(s.repo(), "devices").entrySet()) out.put(s.repo() + " " + e.getKey(), e.getValue());
        return out;
    }

    static boolean isLeftover(Item i) { return i.path().startsWith("removed:"); }
    /** A downloaded file whose repository's list couldn't be read: shown as downloaded, nothing to compare with. */
    static boolean isUnread(Item i) { return i.path().startsWith("unread:"); }

    // ---------- which build ----------

    /** The first version in a build folder's name: "Bitwig-6.1.3-6.1.4" starts at 6.1.3. */
    static String firstVersion(String build) {
        Matcher m = Pattern.compile("\\d+(?:\\.\\d+)+").matcher(build);
        return m.find() ? m.group() : "0";
    }

    /** The build for a Bitwig version: the newest build that starts at or before it; the newest of all when the version is unknown. */
    static String pickBuild(Collection<String> builds, String bitwigVersion) {
        List<String> sorted = new ArrayList<>(builds);
        sorted.sort((a, b) -> PatchbayLauncher.compareVersions(firstVersion(a), firstVersion(b)));
        if (sorted.isEmpty()) return null;
        if (bitwigVersion == null) return sorted.get(sorted.size() - 1);
        String pick = sorted.get(0);
        for (String b : sorted) if (PatchbayLauncher.compareVersions(firstVersion(b), bitwigVersion) <= 0) pick = b;
        return pick;
    }

    /** Items for the chosen build: those in it and those that serve every version. */
    static List<Item> visible(List<Item> all, String build) {
        return all.stream().filter(i -> i.build().isEmpty() || i.build().equals(build)).toList();
    }

    /** The installed Bitwig Studio's version, or null when it can't be read. */
    static String bitwigVersion() { return Platform.bitwigVersion(); }

    // ---------- files ----------

    static Path root() { return PatchbayLauncher.data().resolve("devices"); }
    static Path folderOf(Item item) {
        return root().resolve(item.repo().replace('/', '_')).resolve(item.build().isEmpty() ? "files" : item.build());
    }

    /** The hash git gives a file's content (SHA-1 over "blob <length>\0" and the bytes), as the tree API lists it. */
    static String gitBlobSha(Path file) throws IOException {
        try (InputStream in = Files.newInputStream(file)) {
            MessageDigest d = MessageDigest.getInstance("SHA-1");
            d.update(("blob " + Files.size(file) + "\0").getBytes(StandardCharsets.US_ASCII));
            byte[] buf = new byte[1 << 16];
            for (int n; (n = in.read(buf)) >= 0; ) d.update(buf, 0, n);
            return HexFormat.of().formatHex(d.digest());
        } catch (java.security.NoSuchAlgorithmException e) {
            throw new IOException(e);
        }
    }

    /** A switched-off device keeps its file under this extra ending, so Bitwig doesn't take it for a device. */
    static final String OFF = ".off";

    /** 2 = not downloaded, 0 = downloaded but the repository has another version, 1 = up to date, 3 = switched off. */
    static int rank(Item item) {
        Path file = folderOf(item).resolve(item.fileName());
        if (!Files.isRegularFile(file)) return Files.isRegularFile(offFile(item)) ? 3 : 2;
        if (isLeftover(item) || isUnread(item)) return 1; // not in its repository's list: nothing to compare with
        try {
            return gitBlobSha(file).equals(item.sha()) ? 1 : 0;
        } catch (IOException e) {
            return 0;
        }
    }

    static Path offFile(Item item) { return folderOf(item).resolve(item.fileName() + OFF); }

    /** Switches a downloaded device off (its file renamed, so Bitwig skips it) or back on. */
    static void setOn(Item item, boolean on) throws IOException {
        Path file = folderOf(item).resolve(item.fileName()), off = offFile(item);
        if (on) Files.move(off, file, StandardCopyOption.REPLACE_EXISTING);
        else Files.move(file, off, StandardCopyOption.REPLACE_EXISTING);
    }

    /** Deletes a device's file (switched on or off); an emptied folder goes too. */
    static void remove(Item item) throws IOException {
        Files.deleteIfExists(folderOf(item).resolve(item.fileName()));
        Files.deleteIfExists(offFile(item));
        try (var left = Files.list(folderOf(item))) {
            if (left.findAny().isEmpty()) Files.delete(folderOf(item));
        } catch (NoSuchFileException gone) {
            // nothing left to tidy
        }
    }

    interface Fetcher { void fetch(Item item, Path target) throws IOException; }

    /** Downloads one file into its folder; a file whose hash isn't the listed one is refused. */
    static void download(Item item, Fetcher fetcher) throws IOException {
        Path folder = folderOf(item);
        Files.createDirectories(folder);
        Path temp = folder.resolve("." + item.fileName() + ".download");
        try {
            fetcher.fetch(item, temp);
            if (!gitBlobSha(temp).equals(item.sha()))
                throw new IOException(item.name() + ": " + PatchbayLauncher.t("the file differs from the listed version. Click Refresh and try again."));
            Files.move(temp, folder.resolve(item.fileName()), StandardCopyOption.REPLACE_EXISTING);
            Files.deleteIfExists(offFile(item));
        } finally {
            Files.deleteIfExists(temp);
        }
    }

    /** The launcher's folders that hold files for the items shown: the ones Patchbay should scan. */
    static List<Path> foldersFor(List<Item> shown) {
        LinkedHashSet<Path> out = new LinkedHashSet<>();
        for (Item i : shown) if (Files.isDirectory(folderOf(i))) out.add(folderOf(i));
        return new ArrayList<>(out);
    }

    // ---------- Patchbay's Device Folders list ----------

    /** Patchbay's per-user settings folder (macOS or Windows); the framework's folder list is a file in it. */
    static Path patchbaySettings() {
        String override = System.getProperty("launcher.bmlsettings");
        return override != null ? Path.of(override) : Platform.patchbaySettings();
    }
    static Path folderListFile() { return patchbaySettings().resolve("mods").resolve(FRAMEWORK_ID).resolve("config.json"); }

    /**
     * Makes the launcher's entries on Patchbay's Device Folders list exactly these folders (two
     * builds of a device share an ID, so only the chosen build may be listed). Folders the user
     * listed themselves and every other key in the file stay as they are. Returns true when the
     * file was changed.
     */
    static boolean register(List<Path> wanted) throws IOException {
        Path file = folderListFile();
        Map<String, Object> config;
        if (Files.isRegularFile(file)) {
            try {
                config = Mods.Json.object(Mods.Json.parse(Files.readString(file)));
            } catch (RuntimeException bad) {
                throw new IOException(PatchbayLauncher.t("Patchbay's folder list can't be read: ") + file);
            }
        } else {
            config = new LinkedHashMap<>();
            config.put("schema_version", 1.0);
        }
        Path ours = root().toAbsolutePath().normalize();
        List<Object> before = Mods.Json.array(config.get("folders")), after = new ArrayList<>();
        for (Object f : before) {
            if (f instanceof String s && Path.of(s).toAbsolutePath().normalize().startsWith(ours)) continue;
            after.add(f);
        }
        for (Path p : wanted) after.add(p.toAbsolutePath().normalize().toString());
        if (after.equals(before)) return false;
        config.put("folders", after);
        Files.createDirectories(file.getParent());
        Path temp = file.resolveSibling(file.getFileName() + ".tmp");
        try {
            Files.writeString(temp, Mods.Json.write(config) + "\n");
            Files.move(temp, file, StandardCopyOption.REPLACE_EXISTING);
        } finally {
            Files.deleteIfExists(temp);
        }
        return true;
    }

    // ---------- the section ----------

    static final class Panel extends JPanel {
        private record Row(Item item, int rank) { }
        /** Something that needs the user's attention; kind orders and groups the reasons in the banner. */
        private record Problem(int kind, String text) { }
        private static final int FAILED = 0, WITHDRAWN = 1, REMOVED = 2;

        /** Every device of the chosen build; rows holds the ones the side panel's choice, Author and Search let through, in display order. */
        private final List<Row> allRows = new ArrayList<>();
        private final List<Row> rows = new ArrayList<>();
        private final Theme.TypeColours categories = new Theme.TypeColours();
        /** Keys of the devices marked with a star. */
        private final Set<String> favourites = SidePanel.favourites("favouriteDevices");
        private final SidePanel side = new SidePanel("devicesSide", key -> refilter());
        /** Downloads that failed this session: the device's key to why. */
        private final Map<String, String> failed = new HashMap<>();
        private final AbstractTableModel model = new AbstractTableModel() {
            private final String[] columns = { "", PatchbayLauncher.t("Device"), PatchbayLauncher.t("Version"), "" };
            @Override public int getRowCount() { return rows.size(); }
            @Override public int getColumnCount() { return columns.length; }
            @Override public String getColumnName(int c) { return columns[c]; }
            @Override public boolean isCellEditable(int r, int c) { return false; }
            @Override public Object getValueAt(int r, int c) { return c == 0 ? (Object) favourites.contains(key(rows.get(r).item())) : rows.get(r).item().name(); }
        };
        private final JTable table = new JTable(model);
        /** Browse: the list's rows as cards. */
        private final Store store;
        private final JComboBox<String> buildBox = new JComboBox<>();
        /** Sort: 0 by status (updates, downloaded, switched off, new), 1 by type then name, 2 by name; a click on the Device column's head changes it. */
        private int sort;
        /** Author: the device's maker from its file, else the account its source belongs to. */
        private final Theme.AuthorBox authorBox = new Theme.AuthorBox("devicesAuthor", this::refilter);
        private final Theme.HintField searchField = new Theme.HintField(PatchbayLauncher.t("Search"));
        /** "N devices need attention" above the list; a click shows the Problems list. */
        private final Theme.UpdateBar problemBar = new Theme.UpdateBar(() -> side.choose(Rows.PROBLEMS));
        private final JLabel subtitle = Theme.label(" ", Theme.text(14f), Theme.MUTED);
        private final Theme.Card details = new Theme.Card(new BorderLayout(), Theme.FRAME);
        /** Shown over the list while two or more rows are selected. */
        private final JPanel batchBar = new Theme.Card(new FlowLayout(FlowLayout.LEFT, 8, 6), Theme.FRAME);
        private final JComponent batchRow = Rows.spaced(batchBar), problemRow = Rows.spaced(problemBar);
        private final JButton updateAllButton = Theme.button(" ", "secondary");
        private final JButton selectAllButton = Rows.selectAll(table);
        private final JButton refreshButton = Theme.button(PatchbayLauncher.t("Refresh"), "secondary");
        private final JLabel status = Theme.label(" ", Theme.text(14f), Theme.MUTED);
        /** The progress meter under the list. */
        private final Theme.Leds leds = new Theme.Leds();
        private final Map<String, BufferedImage> previews = new HashMap<>();
        private List<Item> items = List.of();
        /** Devices their author withdrew because of problems: "repo file" to the reason. */
        private Map<String, String> withdrawn = Map.of();
        private String bitwig;
        private boolean busy, loaded, filling;
        /** GitHub is asked behind a list kept from the last run (controls stay usable); keepScroll: the fresh list leaves the scroll alone. */
        private boolean refreshing, keepScroll;
        /** For -Dlauncher.timing: what the next list shown is. */
        private String timed;
        /** My gear (false): only what is installed; Browse (true): everything the sources offer. */
        private boolean browse;

        void browseMode(boolean on) {
            store.browse(on);
            if (on == browse) return;
            browse = on;
            refilter();
        }
        private String shownPreview;

        private static String key(Item i) { return i.repo() + "/" + i.path(); }

        /** The reason its author withdrew the device, or null when it isn't withdrawn. */
        private String pulledReason(Item i) { return withdrawn.get(i.repo() + " " + i.fileName()); }

        /** What needs attention about a device, or null. */
        private Problem problemOf(Row r) {
            String why = failed.get(key(r.item()));
            if (why != null) return new Problem(FAILED, PatchbayLauncher.t("Install failed: ") + why);
            if (r.rank() == 2) return null;
            String pulled = pulledReason(r.item());
            if (pulled != null) return new Problem(WITHDRAWN, PatchbayLauncher.t("Withdrawn by its author") + (pulled.isEmpty() ? "" : ": " + pulled));
            if (isLeftover(r.item())) return new Problem(REMOVED, PatchbayLauncher.t("Removed from its repository"));
            return null;
        }

        /** The build the file is for ("6.1.7" for Bitwig-6.1.7), or the note that the repository has another version of it. */
        private static String versionLine(Row r) {
            if (r.rank() == 0) return PatchbayLauncher.t("new version");
            return r.item().build().startsWith("Bitwig-") ? r.item().build().substring(7) : r.item().build();
        }

        private static String stateOf(Row r) {
            return r.rank() == 2 ? PatchbayLauncher.t("Not installed")
                : r.rank() == 3 ? PatchbayLauncher.t("Switched off") : PatchbayLauncher.t("Switched on");
        }

        private Rows.Look look(int r) {
            Row row = rows.get(r);
            Item i = row.item();
            Problem p = problemOf(row);
            return new Rows.Look(i.name(), i.type(), categories.colour(i.type()), Categories.deviceIcon(i.type()),
                p != null ? p.text() : i.description(), authorOf(i), p != null, false, versionLine(row), row.rank() == 0,
                row.rank() == 2 ? Rows.INSTALL : row.rank() == 3 ? Rows.OFF : Rows.ON, row.rank() == 2 ? null : stateOf(row));
        }

        Panel() {
            super(new BorderLayout());
            Rows.style(table, new Rows.Cells(this::look, r -> favourites.contains(key(rows.get(r).item())), () -> busy), true);
            SidePanel.starClicks(table, 0, r -> key(rows.get(r).item()), favourites, "favouriteDevices", this::refilter);
            Rows.menuOn(table, this::rowMenu);
            table.getSelectionModel().addListSelectionListener(e -> { if (!e.getValueIsAdjusting()) { showSelected(); refreshButtons(); } });
            // the switch, Install and Update sit in the row: a click on them acts on that device
            table.addMouseListener(new java.awt.event.MouseAdapter() {
                @Override public void mouseClicked(java.awt.event.MouseEvent e) {
                    int r = table.rowAtPoint(e.getPoint()), c = table.columnAtPoint(e.getPoint());
                    if (r < 0 || busy || !SwingUtilities.isLeftMouseButton(e)) return;
                    Row row = rows.get(r);
                    if (c == 3 && row.rank() != 2) switchDevices(List.of(row.item()), row.rank() == 3);
                    else if (c == 3) installItems(List.of(row.item()));
                    else if (c == 2 && row.rank() == 0 && Rows.onUpdateKey(table, e, r, c)) installItems(List.of(row.item()));
                }
            });
            // Space flips the selected devices' switch, as it does a switch that has the focus
            table.getInputMap(JComponent.WHEN_FOCUSED).put(KeyStroke.getKeyStroke(java.awt.event.KeyEvent.VK_SPACE, 0), "switchDevice");
            table.getActionMap().put("switchDevice", new AbstractAction() {
                @Override public void actionPerformed(java.awt.event.ActionEvent e) {
                    List<Row> mine = selectedRows().stream().filter(r -> r.rank() != 2).toList();
                    if (!busy) switchDevices(mine.stream().map(Row::item).toList(), mine.stream().allMatch(r -> r.rank() == 3));
                }
            });
            // a click on the Device column's head goes through the orders: by status, by category, by name
            table.getTableHeader().addMouseListener(new java.awt.event.MouseAdapter() {
                @Override public void mouseClicked(java.awt.event.MouseEvent e) {
                    if (table.getTableHeader().columnAtPoint(e.getPoint()) != 1) return;
                    sort = (sort + 1) % 3;
                    I18n.remember("devicesSort", String.valueOf(sort));
                    sortHead();
                    refilter();
                }
            });
            table.getTableHeader().setToolTipText(PatchbayLauncher.t("Click a column's head to sort"));
            try { sort = Math.floorMod(Integer.parseInt(String.valueOf(I18n.setting("devicesSort"))), 3); } catch (RuntimeException none) { sort = 0; }
            sortHead();
            Theme.focusSearch(this, searchField);

            details.setBorder(new EmptyBorder(18, 18, 18, 18));
            batchBar.setBorder(new EmptyBorder(0, 6, 0, 6));
            problemBar.head = n -> n == 1 ? PatchbayLauncher.t("1 device needs attention")
                : PatchbayLauncher.t("{n} devices need attention").replace("{n}", String.valueOf(n));

            buildBox.setPreferredSize(new Dimension(140, 32));
            buildBox.setFont(Theme.mono(13f));
            buildBox.getAccessibleContext().setAccessibleName(PatchbayLauncher.t("Build"));
            buildBox.setToolTipText(PatchbayLauncher.t("Build"));
            searchField.setPreferredSize(new Dimension(220, 32));
            Rows.onTyping(searchField, this::refilter);
            JPanel tools = Theme.toolbar(8, buildBox, authorBox, searchField); // after every part has its size
            store = new Store("devices", table, this::card, r -> { if (!busy) installItems(List.of(rows.get(r).item())); }, this::rowMenu, this::refilter);
            store.filters(authorBox, false);
            Store.askRecommended(this::refilter);
            JComponent body = Rows.page(store.tools(tools), Theme.row(8, updateAllButton, selectAllButton), SidePanel.beside(side, Rows.listWith(table, store, problemRow, batchRow)),
                refreshButton, details, status, leds);
            add(Theme.listPage(PatchbayLauncher.t("Devices"), subtitle, null, body, null, null), BorderLayout.CENTER);

            buildBox.addActionListener(e -> { if (!filling) rebuild(); });
            updateAllButton.addActionListener(e -> installItems(allRows.stream().filter(r -> r.rank() == 0).map(Row::item).toList()));
            updateAllButton.setVisible(false);
            refreshButton.addActionListener(e -> { PatchbayLauncher.refreshNow(); reload(); });
            showSelected();
            refreshButtons();
        }

        private String build() { return (String) buildBox.getSelectedItem(); }

        /** The selected rows, in the list's order. */
        private List<Row> selectedRows() {
            List<Row> out = new ArrayList<>();
            for (int r : table.getSelectedRows()) if (r < rows.size()) out.add(rows.get(r));
            return out;
        }


        /** Loads the list the first time the section is shown. */
        void shown() {
            if (!loaded) reload();
        }

        /** Loads again after the sources changed (only when it was loaded before). */
        void sourcesChanged() {
            if (loaded) reload();
        }

        void reload() {
            if (busy || refreshing) return;
            // the first time, the list kept from the last run shows at once and GitHub is asked behind it
            ListCache.Kept<Item> kept = loaded ? null : ListCache.read("devices", Sources.DEVICES, Item.class);
            loaded = true;
            if (kept != null) {
                refreshing = true;
                status.setText(PatchbayLauncher.t("Updating…"));
                leds.run();
            } else setBusy(true, PatchbayLauncher.t("Loading the device list…"));
            new Thread(() -> {
                if (kept != null) {
                    List<Item> found = new ArrayList<>(kept.items());
                    found.addAll(leftovers(kept.items()));
                    Map<String, String> pulled = ListCache.texts(kept.extra().get("withdrawn"));
                    String detected = bitwigVersion();
                    SwingUtilities.invokeLater(() -> { timed = "devices from the kept list"; listed(found, pulled, detected, null); });
                }
                try {
                    List<String> failed = new ArrayList<>();
                    List<Item> listed = fetch(failed);
                    List<Item> found = new ArrayList<>(listed);
                    found.addAll(leftovers(listed));
                    Map<String, String> pulled = withdrawn();
                    String detected = bitwigVersion();
                    boolean stale = ListCache.cutOff();
                    if (!stale && failed.isEmpty()) ListCache.save("devices", Sources.DEVICES, listed, Map.of("withdrawn", pulled));
                    ListCache.Kept<Item> saved = kept != null || !stale ? kept : ListCache.read("devices", Sources.DEVICES, Item.class); // a refresh keeps no list in hand
                    String note = stale && saved != null ? ListCache.offlineNote(saved.saved()) : Themes.failedNote(failed);
                    SwingUtilities.invokeLater(() -> { timed = "devices from GitHub"; listed(found, pulled, detected, note); });
                } catch (IOException | RuntimeException ex) {
                    if (kept != null) { SwingUtilities.invokeLater(() -> settle(ListCache.offlineNote(kept.saved()))); return; } // the kept list stays
                    // GitHub couldn't be read: the downloaded files are still listed, so they can be switched off or uninstalled
                    List<Item> found = leftovers(List.of());
                    String detected = bitwigVersion();
                    SwingUtilities.invokeLater(() -> listed(found, Map.of(), detected, PatchbayLauncher.t("Can't reach GitHub. Showing what's installed.")));
                }
            }, "devices-list").start();
        }

        /** The load is over: the line under the list says how it went; an install running meanwhile keeps its own. */
        private void settle(String message) {
            if (!refreshing) { setBusy(false, message); return; }
            refreshing = false;
            keepScroll = true;
            if (!busy) setBusy(false, message);
        }

        /** A list read (or, offline, only the files on disk): the builds in the picker, then the rows. message null: a fresher list is on its way. */
        private void listed(List<Item> found, Map<String, String> pulled, String detected, String message) {
            items = found;
            withdrawn = pulled;
            bitwig = detected;
            TreeSet<String> builds = new TreeSet<>();
            for (Item i : found) if (!i.build().isEmpty()) builds.add(i.build());
            String keep = build();
            filling = true;
            buildBox.removeAllItems();
            for (String b : builds) buildBox.addItem(b);
            if (!builds.isEmpty()) buildBox.setSelectedItem(keep != null && builds.contains(keep) ? keep : pickBuild(builds, detected));
            buildBox.setVisible(!builds.isEmpty());
            filling = false;
            if (message != null) settle(message);
            else refreshButtons();
            rebuild();
        }

        /** The Device head says how the list is sorted (by state, the default, says nothing). */
        private void sortHead() {
            String head = PatchbayLauncher.t("Device") + (sort == 1 ? "  · " + PatchbayLauncher.t("by type") : sort == 2 ? "  ↑" : "");
            table.getColumnModel().getColumn(1).setHeaderValue(head);
            table.getTableHeader().repaint();
        }

        /** The list's order for a Sort choice. */
        private static Comparator<Row> order(int sort) {
            Comparator<Row> byName = Comparator.comparing(r -> r.item().name(), String.CASE_INSENSITIVE_ORDER);
            return switch (sort) {
                case 1 -> Comparator.comparing((Row r) -> r.item().type(), String.CASE_INSENSITIVE_ORDER).thenComparing(byName);
                case 2 -> byName;
                default -> Comparator.comparingInt(Row::rank).thenComparing(byName);
            };
        }

        private int rebuildGen; // event thread only
        private final Set<String> askedCreators = java.util.concurrent.ConcurrentHashMap.newKeySet();
        private final javax.swing.Timer refilterSoon = new javax.swing.Timer(400, e -> refilter());

        /** In the background, reads the makers not known yet of these devices, then lists again once. */
        private void askCreators(List<Item> some) {
            List<Item> todo = some.stream().filter(i -> i.sha() != null && !i.sha().isEmpty() && !i.path().isEmpty()
                && !CREATORS.containsKey(i.sha()) && askedCreators.add(i.sha())).toList();
            if (todo.isEmpty()) return;
            new Thread(() -> {
                int got = 0;
                for (Item i : todo) {
                    try {
                        CREATORS.put(i.sha(), fetchCreator(i));
                        got++;
                    } catch (IOException | RuntimeException offline) {
                        askedCreators.remove(i.sha()); // asked again next time
                    }
                }
                if (got == 0) return;
                keepCreators();
                SwingUtilities.invokeLater(() -> { refilterSoon.setRepeats(false); refilterSoon.restart(); });
            }, "device-creators").start();
        }

        /** Reads the state of the chosen build's devices again (hashing the downloaded files, off the event thread), then shows them. */
        private void rebuild() {
            int gen = ++rebuildGen;
            List<Item> inBuild = visible(items, build());
            readCreators();
            askCreators(inBuild);
            categories.reset(items.stream().map(Item::type));
            new Thread(() -> {
                List<Row> every = new ArrayList<>();
                for (Item i : inBuild) {
                    int rank = rank(i);
                    boolean pulled = withdrawn.containsKey(i.repo() + " " + i.fileName());
                    if (pulled && rank == 2) continue; // withdrawn by its author: not offered
                    every.add(new Row(i, pulled && rank == 0 ? 1 : rank));
                }
                SwingUtilities.invokeLater(() -> {
                    if (gen != rebuildGen) return; // a newer rebuild is on its way
                    allRows.clear();
                    allRows.addAll(every);
                    refilter();
                    if (timed != null) ListCache.timing(timed, allRows.size());
                    timed = null;
                    SwingUtilities.invokeLater(this::askAboutGone);
                });
            }, "devices-rows").start();
        }

        /** True when the side panel's list holds the row. */
        private boolean inList(String list, Row r) {
            return switch (list) {
                case SidePanel.ALL -> true;
                case Rows.INSTALLED -> r.rank() != 2;
                case Rows.UPDATES -> r.rank() == 0;
                case Rows.PROBLEMS -> problemOf(r) != null;
                case Rows.NEW -> r.rank() == 2;
                case SidePanel.FAVOURITES -> favourites.contains(key(r.item()));
                default -> list.equals(SidePanel.categoryKey(r.item().type()));
            };
        }

        /** The rows the side panel's list, Author and Search let through; the counts, the banner and the selection. */
        private void refilter() {
            Set<String> keep = new HashSet<>();
            for (Row r : selectedRows()) keep.add(key(r.item()));
            String typed = searchField.getText();
            authorBox.refill(allRows.stream().map(r -> authorOf(r.item())).toList());
            List<Row> found = allRows.stream().filter(r -> (browse || r.rank() != 2) && authorBox.accepts(authorOf(r.item()))
                && Mods.matches(typed, r.item().name(), r.item().type(), authorOf(r.item()), Theme.owner(r.item().repo()), r.item().description())).toList();
            showSide(found);
            String list = side.selected();
            rows.clear();
            if (browse) store.tags(found.stream().filter(r -> inList(list, r)).map(r -> r.item().type()).filter(t -> t != null && !t.isBlank())
                .distinct().sorted(String.CASE_INSENSITIVE_ORDER).toList());
            for (Row r : found) if (inList(list, r) && (!browse || store.accepts(r.item().type()) && store.accepts(storeState(r), true))) rows.add(r);
            // the sources give devices no download counts or dates: every order but name falls back to it
            rows.sort(browse ? Store.order(store.sortBox.chosen(), r -> -1, r -> "", r -> "", r -> r.item().name()) : order(sort));
            model.fireTableDataChanged();
            store.recommend(browse ? recommended(list) : List.of());
            int updates = (int) allRows.stream().filter(r -> r.rank() == 0).count();
            Rows.versionWidth(table, rows.stream().anyMatch(r -> r.rank() == 0));
            long have = allRows.stream().filter(r -> r.rank() != 2).count();
            subtitle.setText(!loaded ? " " : PatchbayLauncher.t("Listed: ") + allRows.size()
                + " · " + PatchbayLauncher.t("downloaded: ") + have
                + " · " + PatchbayLauncher.t("updates: ") + updates
                + " · " + (bitwig == null ? PatchbayLauncher.t("Bitwig not detected")
                    : PatchbayLauncher.t("detected Bitwig ") + bitwig));

            String select = System.getProperty("launcher.select"); // offline test: show this device's details
            table.clearSelection();
            int first = -1;
            for (int r = 0; r < rows.size(); r++)
                if (select != null ? rows.get(r).item().name().equals(select) : keep.contains(key(rows.get(r).item()))) {
                    table.addRowSelectionInterval(r, r);
                    if (first < 0) first = r;
                }
            if (first < 0 && !rows.isEmpty()) { first = 0; table.setRowSelectionInterval(0, 0); }
            if (first >= 0 && !keepScroll) table.scrollRectToVisible(table.getCellRect(first, 0, true));
            keepScroll = false;
            updateAllButton.setText(PatchbayLauncher.t("Update all (") + updates + ")");
            updateAllButton.setVisible(updates > 0);

            // what is wrong, by reason; the banner goes once its list is the one shown
            int[] kinds = new int[3];
            int problems = 0;
            // the rows this panel shows, so the banner's list isn't empty
            for (Row r : found) { Problem p = problemOf(r); if (p != null) { kinds[p.kind()]++; problems++; } }
            String[] reasons = { PatchbayLauncher.t("failed install"), PatchbayLauncher.t("withdrawn by the author"),
                PatchbayLauncher.t("removed from the repository") };
            List<String> why = new ArrayList<>();
            for (int k = 0; k < kinds.length; k++) if (kinds[k] > 0) why.add(kinds[k] + " " + reasons[k]);
            problemBar.show(problems, String.join(" · ", why));
            problemRow.setVisible(!browse && problems > 0 && !list.equals(Rows.PROBLEMS)); // Browse has no Problems list
            showSelected();
            refreshButtons();
        }

        /** The Recommended strip: devices not downloaded yet from the sources on the author's list; only over the whole list. */
        private List<Integer> recommended(String list) {
            if (!list.equals(SidePanel.ALL) || !searchField.getText().isBlank() || store.filtered()) return List.of();
            List<Integer> out = new ArrayList<>();
            for (int i = 0; i < rows.size() && out.size() < 8; i++)
                if (rows.get(i).rank() == 2 && Store.recommended(Sources.DEVICES, rows.get(i).item().repo())) out.add(i);
            return out;
        }

        /** A device as a card in Browse: its panel's picture when the source has one. */
        private static int storeState(Row r) { return r.rank() == 0 ? Store.UPDATE : r.rank() == 2 ? Store.INSTALL : Store.INSTALLED; }

        private Store.Card card(int index) {
            Row r = rows.get(index);
            Item it = r.item();
            String type = it.type() == null ? "" : it.type();
            Problem problem = problemOf(r);
            int state = storeState(r);
            return new Store.Card(it.name(), type, type.isEmpty() ? null : categories.colour(type), Categories.deviceIcon(type), authorOf(it),
                problem != null ? problem.text() : it.description(), -1, state, it.repo() + "/" + it.previewPath(), () -> loadPreview(it), null,
                (type.isEmpty() ? PatchbayLauncher.t("Device") : type) + " \u00b7 " + PatchbayLauncher.t("Built for") + " "
                    + (it.build().isEmpty() ? PatchbayLauncher.t("all") : it.build().replace("Bitwig-", "Bitwig ")), "");
        }

        /** The side panel: the smart lists with their counts for the rows Author and Search let through, then the device types (by name). */
        private void showSide(List<Row> found) {
            Map<String, Integer> count = new TreeMap<>(String.CASE_INSENSITIVE_ORDER);
            for (Row r : found) count.merge(r.item().type(), 1, Integer::sum);
            List<SidePanel.Entry> parts = new ArrayList<>();
            for (Map.Entry<String, Integer> e : count.entrySet())
                parts.add(new SidePanel.Entry(SidePanel.categoryKey(e.getKey()), e.getKey(), Categories.icon(Categories.deviceIcon(e.getKey()), categories.colour(e.getKey()), 20), e.getValue()));
            side.show(Rows.smartLists(browse ? List.of(SidePanel.ALL, Rows.INSTALLED, Rows.NEW, SidePanel.FAVOURITES)
                    : List.of(SidePanel.ALL, Rows.UPDATES, Rows.PROBLEMS, SidePanel.FAVOURITES),
                list -> (int) found.stream().filter(r -> inList(list, r)).count()), parts);
        }

        /** Right-click on a device: what can be done with the selected devices. */
        private JPopupMenu rowMenu() {
            JPopupMenu menu = Theme.menu();
            List<Row> chosen = selectedRows();
            if (chosen.isEmpty()) return menu;
            int n = chosen.size();
            List<Item> toInstall = chosen.stream().filter(r -> r.rank() == 2).map(Row::item).toList();
            List<Item> toUpdate = chosen.stream().filter(r -> r.rank() == 0).map(Row::item).toList();
            List<Item> mine = chosen.stream().filter(r -> r.rank() != 2).map(Row::item).toList();
            List<Item> off = chosen.stream().filter(r -> r.rank() == 3).map(Row::item).toList();
            List<Item> on = chosen.stream().filter(r -> r.rank() == 0 || r.rank() == 1).map(Row::item).toList();
            if (!off.isEmpty()) menu.add(Theme.item(Rows.counted(PatchbayLauncher.t("Switch on"), off.size()), null, !busy, () -> switchDevices(off, true)));
            if (!on.isEmpty()) menu.add(Theme.item(Rows.counted(PatchbayLauncher.t("Switch off"), on.size()), null, !busy, () -> switchDevices(on, false)));
            if (!toUpdate.isEmpty()) menu.add(Theme.item(Rows.counted(Rows.updateWord(), toUpdate.size()), null, !busy, () -> installItems(toUpdate)));
            if (!toInstall.isEmpty()) menu.add(Theme.item(Rows.counted(Rows.installWord(), toInstall.size()), null, !busy, () -> installItems(toInstall)));
            if (!mine.isEmpty()) menu.add(Theme.item(Rows.counted(PatchbayLauncher.t("Uninstall"), mine.size()), null, !busy, () -> removeDevices(mine)));
            menu.addSeparator();
            boolean starred = chosen.stream().allMatch(r -> favourites.contains(key(r.item())));
            menu.add(Theme.item(starred ? PatchbayLauncher.t("Remove from favourites") : PatchbayLauncher.t("Add to favourites"), null, true, () -> {
                for (Row r : chosen) { if (starred) favourites.remove(key(r.item())); else favourites.add(key(r.item())); }
                I18n.remember("favouriteDevices", String.join(",", new java.util.TreeSet<>(favourites)));
                refilter();
            }));
            if (n == 1) {
                Row row = chosen.get(0);
                menu.addSeparator();
                menu.add(Theme.item(PatchbayLauncher.t("Project page"), null, true, () -> Platform.open("https://github.com/" + row.item().repo())));
                if (row.rank() != 2) menu.add(Theme.item(PatchbayLauncher.t("Show folder"), null, true, () -> Platform.open(folderOf(row.item()).toString())));
            }
            menu.addSeparator();
            menu.add(Theme.item(n == 1 ? PatchbayLauncher.t("Copy name") : PatchbayLauncher.t("Copy names"), null, true,
                () -> Rows.copy(String.join("\n", chosen.stream().map(r -> r.item().name()).toList()))));
            return menu;
        }

        /** The bar over the list while two or more devices are selected: what can be done with all of them at once. */
        private void refreshButtons() {
            List<Row> chosen = selectedRows();
            batchBar.removeAll();
            if (chosen.size() >= 2) {
                List<Item> toInstall = chosen.stream().filter(r -> r.rank() == 2).map(Row::item).toList();
                List<Item> toUpdate = chosen.stream().filter(r -> r.rank() == 0).map(Row::item).toList();
                List<Item> mine = chosen.stream().filter(r -> r.rank() != 2).map(Row::item).toList();
                List<Item> off = chosen.stream().filter(r -> r.rank() == 3).map(Row::item).toList();
                List<Item> on = chosen.stream().filter(r -> r.rank() == 0 || r.rank() == 1).map(Row::item).toList();
                batchBar.add(Theme.label(PatchbayLauncher.t("{n} selected").replace("{n}", String.valueOf(chosen.size())), Theme.medium(13f), Theme.TEXT));
                if (!toInstall.isEmpty()) batchBar.add(Rows.small(Rows.installWord() + " (" + toInstall.size() + ")", "primary", !busy, () -> installItems(toInstall)));
                if (!toUpdate.isEmpty()) batchBar.add(Rows.small(Rows.updateWord() + " (" + toUpdate.size() + ")", "primary", !busy, () -> installItems(toUpdate)));
                if (!off.isEmpty()) batchBar.add(Rows.small(PatchbayLauncher.t("Switch on"), "secondary", !busy, () -> switchDevices(off, true)));
                if (!on.isEmpty()) batchBar.add(Rows.small(PatchbayLauncher.t("Switch off"), "secondary", !busy, () -> switchDevices(on, false)));
                if (!mine.isEmpty()) batchBar.add(Rows.small(PatchbayLauncher.t("Uninstall"), "danger", !busy, () -> removeDevices(mine)));
            }
            batchRow.setVisible(chosen.size() >= 2);
            batchBar.revalidate();
            batchBar.repaint();
            updateAllButton.setEnabled(!busy);
            selectAllButton.setEnabled(!rows.isEmpty());
            refreshButton.setEnabled(!busy && !refreshing);
            buildBox.setEnabled(!busy && buildBox.getItemCount() > 0);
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

        /** The side card: the device's panel, what it is, its switch and keys, what it does and where it comes from. */
        private void showSelected() {
            details.removeAll();
            int r = table.getSelectionModel().getLeadSelectionIndex();
            if (r < 0 || !table.isRowSelected(r)) r = table.getSelectedRow();
            details.fadeInFor(r < 0 || r >= rows.size() ? "" : rows.get(r).item().repo() + "/" + rows.get(r).item().name()); // a new pick fades in, a refresh does not
            JPanel col = new JPanel();
            col.setOpaque(false);
            col.setLayout(new BoxLayout(col, BoxLayout.Y_AXIS));
            if (r < 0 || r >= rows.size()) {
                col.add(Theme.wrapped(PatchbayLauncher.t("Click a device in the list to see its panel and description."), 226, Theme.MUTED, 13f));
                details.add(col, BorderLayout.NORTH);
                details.revalidate();
                details.repaint();
                return;
            }
            Row row = rows.get(r);
            Item item = row.item();
            Theme.Picture preview = new Theme.Picture(282, 280);
            preview.setAlignmentX(LEFT_ALIGNMENT);
            preview.getAccessibleContext().setAccessibleName(PatchbayLauncher.t("Panel preview: ") + item.name());
            col.add(preview);
            col.add(Box.createVerticalStrut(14));
            JLabel type = Theme.label(item.type(), Theme.text(13f), categories.colour(item.type()));
            type.setIcon(Categories.icon(Categories.deviceIcon(item.type()), categories.colour(item.type()), 16));
            type.setIconTextGap(6);
            col.add(Rows.left(type));
            col.add(Box.createVerticalStrut(4));
            col.add(Rows.left(Theme.label(item.name(), Theme.bold(20f), Theme.TEXT)));
            col.add(Box.createVerticalStrut(2));
            col.add(Rows.left(Theme.label(authorOf(item), Theme.text(13f), Theme.MUTED)));
            col.add(Box.createVerticalStrut(12));

            // the state, with the switch at the card's edge
            Theme.Switch sw = null;
            if (row.rank() != 2) {
                sw = new Theme.Switch(row.rank() != 3, PatchbayLauncher.t("Switch this device on or off"),
                    on -> switchDevices(List.of(item), on)); // rebuild redraws the card
                sw.setEnabled(!busy);
            }
            col.add(Rows.stateLine(versionLine(row), stateOf(row), sw));
            col.add(Box.createVerticalStrut(10));
            List<JButton> keys = new ArrayList<>();
            if (row.rank() == 0) keys.add(Rows.small(Rows.updateWord(), "primary", !busy, () -> installItems(List.of(item))));
            if (row.rank() == 2) keys.add(Rows.small(Rows.installWord(), "primary", !busy, () -> installItems(List.of(item))));
            if (row.rank() != 2) keys.add(Rows.small(PatchbayLauncher.t("Uninstall"), "danger", !busy, () -> removeDevices(List.of(item))));
            col.add(Rows.line(Rows.keys(keys)));
            col.add(Box.createVerticalStrut(14));

            Problem problem = problemOf(row);
            if (problem != null && problem.kind() == FAILED) {
                col.add(Rows.left(Theme.wrapped(problem.text(), 226, Theme.FAULT_TEXT, 13f)));
                col.add(Box.createVerticalStrut(12));
            }
            String why = pulledReason(item);
            if (why != null || isLeftover(item)) {
                col.add(Theme.goneNote(why != null, why, PatchbayLauncher.t("This device"), 210));
                col.add(Box.createVerticalStrut(12));
            }
            if (!item.description().isEmpty()) {
                col.add(Rows.left(Theme.wrapped(item.description(), 226, Theme.SOFT, 14f)));
                col.add(Box.createVerticalStrut(10));
            }
            List<JButton> links = new ArrayList<>();
            links.add(Rows.small(PatchbayLauncher.t("Project page"), "secondary", true, () -> Platform.open("https://github.com/" + item.repo())));
            links.add(Rows.small(PatchbayLauncher.t("Show folder"), "secondary", true, () -> {
                Path folder = row.rank() == 2 ? root() : folderOf(item);
                try { Files.createDirectories(folder); } catch (Exception ignored) { }
                Platform.open(folder.toString());
            }));
            col.add(Rows.line(Rows.keys(links)));
            col.add(Box.createVerticalStrut(14));

            // compatibility: the build this file belongs to against the Bitwig found on this computer
            List<String[]> facts = new ArrayList<>();
            facts.add(new String[] { PatchbayLauncher.t("Built for"),
                item.build().isEmpty() ? PatchbayLauncher.t("all") : item.build().replace("Bitwig-", "Bitwig "), "mono" });
            if (bitwig != null) facts.add(new String[] { PatchbayLauncher.t("Your Bitwig"), bitwig, "mono" });
            facts.add(new String[] { PatchbayLauncher.t("Size"), Math.max(1, item.size() / 1024) + " KB" });
            facts.add(new String[] { PatchbayLauncher.t("Source"), item.repo() });
            col.add(Rows.line(Theme.facts(facts.toArray(new String[0][]))));
            if (bitwig != null && !item.build().isEmpty()) {
                Set<String> builds = new TreeSet<>();
                for (Item i : items) if (!i.build().isEmpty()) builds.add(i.build());
                if (!item.build().equals(pickBuild(builds, bitwig))) {
                    col.add(Box.createVerticalStrut(10));
                    col.add(Rows.left(Theme.wrapped(PatchbayLauncher.t("This build is for another Bitwig than yours."), 226, Theme.FAULT_TEXT, 13f)));
                }
            }
            details.add(Theme.scrolling(col), BorderLayout.CENTER);
            details.revalidate();
            details.repaint();

            String key = item.repo() + "/" + item.previewPath();
            shownPreview = key;
            BufferedImage have = previews.get(key);
            if (have != null) { preview.setImage(have); return; }
            new Thread(() -> {
                BufferedImage icon = loadPreview(item);
                SwingUtilities.invokeLater(() -> {
                    if (icon != null) previews.put(key, icon);
                    if (key.equals(shownPreview)) { preview.setImage(icon); details.revalidate(); }
                });
            }, "devices-preview").start();
        }

        private BufferedImage loadPreview(Item item) {
            try {
                BufferedImage img;
                if (fixtures() != null) {
                    Path f = fixtures().resolve(item.previewPath());
                    if (!Files.isRegularFile(f)) return null;
                    img = ImageIO.read(f.toFile());
                } else {
                    Path temp = Files.createTempFile("patchbay-preview", ".png");
                    try {
                        PatchbayLauncher.download(rawUrl(item.repo(), item.previewPath()), temp, null);
                        img = ImageIO.read(temp.toFile());
                    } finally {
                        Files.deleteIfExists(temp);
                    }
                }
                if (img == null) return null;
                return Theme.shrink(img, 640);
            } catch (IOException | RuntimeException e) {
                return null;
            }
        }

        /** True when Bitwig is closed; says so otherwise, since Bitwig holds the device files while it runs. */
        private boolean bitwigClosed() {
            if (!PatchbayLauncher.bitwigRunning()) return true;
            JOptionPane.showMessageDialog(this,
                PatchbayLauncher.t("Quit Bitwig Studio, then try again."),
                "fatyzzz Launcher", JOptionPane.WARNING_MESSAGE);
            return false;
        }

        /** "Name" for one device, "N devices: a, b, c" for several. */
        private static String named(List<Item> chosen) {
            if (chosen.size() == 1) return chosen.get(0).name();
            List<String> names = chosen.stream().map(Item::name).limit(8).toList();
            return chosen.size() + PatchbayLauncher.t(" devices: ") + String.join(", ", names) + (chosen.size() > 8 ? ", …" : "");
        }

        /**
         * Once per device: downloaded, switched-on devices their author withdrew are offered to be switched
         * off (with the reason); devices removed from their repository get one notice.
         */
        private void askAboutGone() {
            Set<String> asked = new HashSet<>(List.of(String.valueOf(I18n.setting("devicesGoneSeen")).split(",")));
            List<Item> pulled = allRows.stream().filter(r -> (r.rank() == 0 || r.rank() == 1) && pulledReason(r.item()) != null && !asked.contains(key(r.item()))).map(Row::item).toList();
            List<Item> fresh = allRows.stream().filter(r -> isLeftover(r.item()) && pulledReason(r.item()) == null && !asked.contains(key(r.item()))).map(Row::item).toList();
            if (pulled.isEmpty() && fresh.isEmpty()) return;
            for (Item i : pulled) asked.add(key(i));
            for (Item i : fresh) asked.add(key(i));
            asked.remove("null");
            I18n.remember("devicesGoneSeen", String.join(",", asked));
            if (!fresh.isEmpty()) {
                String text = PatchbayLauncher.t("Removed from their repository (still work, no updates): ") + named(fresh);
                status.setText(text);
                PatchbayLauncher.notifyUser(text);
            }
            if (pulled.isEmpty()) return;
            StringBuilder why = new StringBuilder();
            for (Item i : pulled) why.append("\n• ").append(i.name()).append(pulledReason(i).isEmpty() ? "" : ": " + pulledReason(i));
            Object[] choice = { PatchbayLauncher.t("Switch off"), PatchbayLauncher.t("Keep") };
            int pick = JOptionPane.showOptionDialog(this, Theme.message(PatchbayLauncher.t("The author withdrew because of problems:") + why
                    + "\n\n" + PatchbayLauncher.t("Switch off now? The files stay on disk; you can switch them on or uninstall them later.")),
                "fatyzzz Launcher", JOptionPane.YES_NO_OPTION, JOptionPane.WARNING_MESSAGE, null, choice, choice[0]);
            if (pick == 0) switchDevices(pulled, false);
        }

        /** Switches devices on or off; one already in that state is left as it is. */
        private void switchDevices(List<Item> chosen, boolean on) {
            if (chosen.isEmpty()) return;
            if (!bitwigClosed()) { SwingUtilities.invokeLater(this::showSelected); return; } // the card's switch goes back
            try {
                for (Item item : chosen) if ((rank(item) == 3) == on) setOn(item, on);
                status.setText((on ? PatchbayLauncher.t("Switched on: ") : PatchbayLauncher.t("Switched off: ")) + named(chosen));
            } catch (IOException ex) {
                JOptionPane.showMessageDialog(this, String.valueOf(ex.getMessage()), "fatyzzz Launcher", JOptionPane.ERROR_MESSAGE);
            }
            rebuild();
        }

        private void removeDevices(List<Item> chosen) {
            if (chosen.isEmpty() || !bitwigClosed()) return;
            String question = PatchbayLauncher.t("Uninstall ") + named(chosen) + "?\n\n"
                + PatchbayLauncher.t("The files are deleted from disk. To bring a device back, download it again. To only hide it, choose Switch off.");
            String remove = PatchbayLauncher.t("Uninstall"), cancel = PatchbayLauncher.t("Cancel");
            if (JOptionPane.showOptionDialog(this, Theme.message(question), "fatyzzz Launcher", JOptionPane.DEFAULT_OPTION, JOptionPane.WARNING_MESSAGE,
                    null, new String[] { remove, cancel }, cancel) != 0) return;
            try {
                for (Item item : chosen) { Devices.remove(item); failed.remove(key(item)); }
                register(foldersFor(visible(items, build())));
                status.setText(PatchbayLauncher.t("Uninstalled: ") + named(chosen));
            } catch (IOException ex) {
                JOptionPane.showMessageDialog(this, String.valueOf(ex.getMessage()), "fatyzzz Launcher", JOptionPane.ERROR_MESSAGE);
            }
            rebuild();
        }

        /** Downloads these devices (new ones, or ones whose repository has another version) and puts their folders on Patchbay's list. */
        private void installItems(List<Item> picks) {
            if (picks.isEmpty() || busy) return;
            if (!bitwigClosed()) return;
            List<Item> shown = visible(items, build());
            setBusy(true, "");
            java.util.concurrent.atomic.AtomicReference<Item> current = new java.util.concurrent.atomic.AtomicReference<>(); // the one being downloaded, for Problems when it fails
            new Thread(() -> {
                try {
                    for (int n = 1; n <= picks.size(); n++) {
                        Item item = picks.get(n - 1);
                        int at = n;
                        current.set(item);
                        SwingUtilities.invokeLater(() -> {
                            status.setText(PatchbayLauncher.t("Downloading: ") + item.name());
                            leds.count(at, picks.size());
                        });
                        download(item, (i, target) -> PatchbayLauncher.download(rawUrl(i.repo(), i.path()), target, null));
                    }
                    register(foldersFor(shown));
                    SwingUtilities.invokeLater(() -> {
                        for (Item i : picks) failed.remove(key(i));
                        setBusy(false, PatchbayLauncher.t("Done. In My gear switch on \"Framework: Nitro Devices\" and click Start Bitwig."));
                        rebuild();
                    });
                } catch (Exception ex) {
                    try { register(foldersFor(shown)); } catch (IOException | RuntimeException ignored) { } // the ones that did download
                    SwingUtilities.invokeLater(() -> {
                        if (current.get() != null) failed.put(key(current.get()), String.valueOf(ex.getMessage()));
                        setBusy(false, "");
                        rebuild();
                        JOptionPane.showMessageDialog(this, String.valueOf(ex.getMessage()), "fatyzzz Launcher", JOptionPane.ERROR_MESSAGE);
                    });
                }
            }, "devices-install").start();
        }
    }
}
