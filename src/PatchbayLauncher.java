import javax.swing.*;
import javax.swing.border.EmptyBorder;
import java.awt.*;
import java.io.*;
import java.net.HttpURLConnection;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.util.*;
import java.util.List;
import java.util.function.BiConsumer;
import java.util.function.Consumer;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;
import java.util.zip.ZipEntry;

/**
 * fatyzzz Launcher: installs, updates and starts Patchbay Mod Loader (BML) on macOS without a
 * Terminal window. Everything it manages lives in ~/Library/Application Support/PatchbayLauncher.
 * Runs on the Java inside Bitwig Studio.app (java.base + java.desktop only).
 * Not affiliated with Patchbay's author or with Bitwig GmbH.
 */
public final class PatchbayLauncher {
    static final String VERSION = "1.0.22";
    static final String APP_NAME = "fatyzzz Launcher";
    /** The release list of the Patchbay source in use (the built-in one unless the user picked another). */
    static String t(String en) { return I18n.t(en); }

    /** notes: the release's description on GitHub (Markdown), or null. */
    record Release(String tag, String version, String url, String notes) { }

    // ---------- paths ----------

    static Path data() {
        String override = System.getProperty("launcher.data");
        return override != null ? Path.of(override) : Platform.data();
    }
    static Path installs() { return data().resolve("installs"); }
    static Path folderOf(String version) { return installs().resolve("BML-" + version + "-" + Platform.suffix()); }
    static Path currentFile() { return data().resolve("current.txt"); }
    static Path logFile() { return data().resolve("logs").resolve("patchbay.log"); }

    static final Pattern INSTALL_DIR = Pattern.compile("BML-(.+)-" + Platform.suffix());

    static List<String> installedVersions() {
        List<String> out = new ArrayList<>();
        if (!Files.isDirectory(installs())) return out;
        try (Stream<Path> s = Files.list(installs())) {
            for (Path p : s.toList()) {
                Matcher m = INSTALL_DIR.matcher(p.getFileName().toString());
                if (m.matches() && Files.isRegularFile(p.resolve(Platform.startScript()))) out.add(m.group(1));
            }
        } catch (IOException ignored) { }
        out.sort((a, b) -> compareVersions(b, a));
        return out;
    }

    /** The version Patchbay starts with: the one named in current.txt, else the newest installed. */
    static String currentVersion() {
        List<String> installed = installedVersions();
        try {
            if (Files.isRegularFile(currentFile())) {
                String v = Files.readString(currentFile()).strip();
                if (installed.contains(v)) return v;
            }
        } catch (IOException ignored) { }
        return installed.isEmpty() ? null : installed.get(0);
    }

    static void setCurrent(String version) throws IOException {
        Files.createDirectories(data());
        Files.writeString(currentFile(), version + "\n");
    }

    // ---------- versions ----------

    /** Orders versions such as 0.36.0-dev.9, 0.36.0-dev.14, 1.0.0; build metadata (+...) is ignored. */
    static int compareVersions(String a, String b) {
        String[] x = split(a), y = split(b);
        int c = compareNumbers(x[0], y[0]);
        if (c != 0) return c;
        boolean xp = !x[1].isEmpty(), yp = !y[1].isEmpty();
        if (xp != yp) return xp ? -1 : 1; // a pre-release is older than its release
        return compareNumbers(x[1], y[1]);
    }
    private static String[] split(String v) {
        int plus = v.indexOf('+');
        if (plus >= 0) v = v.substring(0, plus);
        int dash = v.indexOf('-');
        return dash < 0 ? new String[] { v, "" } : new String[] { v.substring(0, dash), v.substring(dash + 1) };
    }
    private static int compareNumbers(String a, String b) {
        List<Long> x = numbers(a), y = numbers(b);
        for (int i = 0; i < Math.max(x.size(), y.size()); i++) {
            long p = i < x.size() ? x.get(i) : 0, q = i < y.size() ? y.get(i) : 0;
            if (p != q) return p < q ? -1 : 1;
        }
        return 0;
    }
    private static List<Long> numbers(String s) {
        List<Long> out = new ArrayList<>();
        Matcher m = Pattern.compile("\\d+").matcher(s);
        while (m.find()) out.add(Long.parseLong(m.group()));
        return out;
    }

    // ---------- releases ----------

    /** The macOS downloads in GitHub's release list, newest version first. */
    static List<Release> parseReleases(String json) {
        return parseReleases(json, Sources.glob(Platform.releasePattern()));
    }

    /** Assets whose name matches the pattern; the pattern's first * is the version (the tag when it has none). */
    static List<Release> parseReleases(String json, Pattern file) {
        List<Release> out = new ArrayList<>();
        if (file == null) return out;
        for (Object r : Mods.Json.array(Mods.Json.parse(json))) {
            Map<String, Object> release = Mods.Json.object(r);
            if (Boolean.TRUE.equals(release.get("draft"))) continue;
            String tag = Mods.Json.text(release, "tag_name"), notes = Mods.Json.text(release, "body");
            for (Object a : Mods.Json.array(release.get("assets"))) {
                Map<String, Object> asset = Mods.Json.object(a);
                String url = Mods.Json.text(asset, "browser_download_url");
                if (url == null || !url.startsWith("https://")) continue;
                String name = Mods.Json.text(asset, "name");
                if (name == null) name = java.net.URLDecoder.decode(url.substring(url.lastIndexOf('/') + 1), StandardCharsets.UTF_8);
                Matcher m = file.matcher(name);
                if (!m.matches()) continue;
                String version = m.groupCount() > 0 ? m.group(1) : tag;
                if (version == null) continue;
                out.add(new Release(tag, version, url, notes));
            }
        }
        out.sort((a, b) -> compareVersions(b.version(), a.version()));
        return out;
    }

    // ---------- release lists without GitHub's API (which allows 60 requests an hour) ----------

    /** Eight requests at a time: the sources, and each one's releases, are asked together rather than one by one. */
    private static final java.util.concurrent.ForkJoinPool POOL = new java.util.concurrent.ForkJoinPool(8);

    /** f for every item, eight at a time, in the items' order. Safe to nest: a waiting task works on the others. */
    static <T, R> List<R> each(Collection<T> items, java.util.function.Function<T, R> f) {
        if (java.util.concurrent.ForkJoinTask.inForkJoinPool()) return items.parallelStream().map(f).toList();
        try {
            return POOL.submit(() -> items.parallelStream().map(f).toList()).get();
        } catch (InterruptedException stop) {
            Thread.currentThread().interrupt();
            throw new UncheckedIOException(new IOException("interrupted"));
        } catch (java.util.concurrent.ExecutionException ex) {
            if (ex.getCause() instanceof RuntimeException run) throw run;
            throw new IllegalStateException(ex.getCause());
        }
    }

    /**
     * A repository's releases in the shape of GitHub's API answer (tag_name, html_url, published_at, assets with
     * name, browser_download_url, digest, created_at), read from its pages instead: they are not counted
     * against the API's hourly limit. The API is asked only when the pages can't be read.
     */
    static String releasesJson(String repo) throws IOException {
        try {
            return webReleases(repo);
        } catch (Gone gone) {
            throw gone;
        } catch (IOException | RuntimeException ex) {
            return httpText("https://api.github.com/repos/" + repo + "/releases?per_page=100");
        }
    }

    /** Releases in the feed per page, and how many pages at most (as many releases as the API route reads). */
    private static final int FEED_PAGE = 10, FEED_PAGES = 50;

    /** The feed (releases.atom, ten a page) names the releases; each one's files come from its expanded_assets page. */
    static String webReleases(String repo) throws IOException {
        String indexed = Index.releases(repo);
        if (indexed != null) return indexed;
        List<String[]> releases = new ArrayList<>();
        String after = "";
        for (int page = 0; page < FEED_PAGES; page++) {
            List<String[]> found = parseFeed(httpText("https://github.com/" + repo + "/releases.atom" + after));
            releases.addAll(found);
            if (found.size() < FEED_PAGE) break;
            after = "?after=" + found.get(found.size() - 1)[0];
        }
        try {
            return Mods.Json.write(each(releases, r -> {
                try {
                    Map<String, Object> release = new LinkedHashMap<>();
                    release.put("tag_name", java.net.URLDecoder.decode(r[0], StandardCharsets.UTF_8));
                    release.put("html_url", "https://github.com/" + repo + "/releases/tag/" + r[0]);
                    release.put("published_at", r[1]);
                    release.put("assets", parseAssets(httpText("https://github.com/" + repo + "/releases/expanded_assets/" + r[0])));
                    return release;
                } catch (IOException ex) {
                    throw new UncheckedIOException(ex);
                }
            }));
        } catch (UncheckedIOException ex) {
            throw ex.getCause();
        }
    }

    private static final Pattern FEED_TAG = Pattern.compile("<link[^>]*href=\"[^\"]*/releases/tag/([^\"]+)\""),
        FEED_DATE = Pattern.compile("<updated>([^<]+)</updated>"),
        ASSET_LINK = Pattern.compile("href=\"(/[^\"]+/releases/download/[^\"]+)\""),
        ASSET_DIGEST = Pattern.compile("(sha256:[0-9a-f]{64})"), ASSET_DATE = Pattern.compile("datetime=\"([^\"]+)\"");

    /** The releases in one page of a releases.atom feed: the tag as it stands in the address, and the date. */
    static List<String[]> parseFeed(String xml) throws IOException {
        if (!xml.contains("<feed")) throw new IOException("not a release feed");
        List<String[]> out = new ArrayList<>();
        String[] entries = xml.split("<entry>");
        for (int i = 1; i < entries.length; i++) {
            Matcher tag = FEED_TAG.matcher(entries[i]), date = FEED_DATE.matcher(entries[i]);
            if (!tag.find()) throw new IOException("a release without a tag in the feed");
            out.add(new String[] { tag.group(1), date.find() ? date.group(1) : "" });
        }
        return out;
    }

    /** The files of one release, from its expanded_assets page: one list item per file, with its digest and date. */
    static List<Object> parseAssets(String html) {
        List<Object> out = new ArrayList<>();
        for (String item : html.split("<li ")) {
            Matcher link = ASSET_LINK.matcher(item);
            if (!link.find()) continue;
            String href = link.group(1).replace("&amp;", "&");
            Map<String, Object> asset = new LinkedHashMap<>();
            asset.put("name", java.net.URLDecoder.decode(href.substring(href.lastIndexOf('/') + 1).replace("+", "%2B"), StandardCharsets.UTF_8));
            asset.put("browser_download_url", "https://github.com" + href);
            Matcher digest = ASSET_DIGEST.matcher(item), date = ASSET_DATE.matcher(item);
            if (digest.find()) asset.put("digest", digest.group(1));
            if (date.find()) asset.put("created_at", date.group(1));
            out.add(asset);
        }
        return out;
    }

    /** --compare-releases owner/repo...: the release list read from the pages against the API's, per repository. */
    private static void compareReleases(String[] args) throws IOException {
        for (int i = 1; i < args.length; i++) {
            String repo = args[i];
            List<String> pages = new ArrayList<>();
            for (int page = 1; page <= Mods.MAX_PAGES; page++) {
                String json = httpText("https://api.github.com/repos/" + repo + "/releases?per_page=100&page=" + page);
                pages.add(json);
                if (Mods.Json.array(Mods.Json.parse(json)).size() < 100) break;
            }
            Map<String, Mods.Available> api = new TreeMap<>();
            List<Release> apiZips = new ArrayList<>();
            for (String json : pages) {
                Mods.parseCatalog(json, repo).values().forEach(a -> { Mods.Available h = api.get(a.id()); if (h == null || compareVersions(a.version(), h.version()) > 0) api.put(a.id(), a); });
                apiZips.addAll(parseReleases(json, Sources.glob("*")));
            }
            String web = webReleases(repo);
            Map<String, Mods.Available> fromWeb = Mods.parseCatalog(web, repo);
            List<Release> webZips = parseReleases(web, Sources.glob("*"));
            apiZips.sort(Comparator.comparing(Release::url));
            webZips.sort(Comparator.comparing(Release::url));
            boolean same = api.equals(fromWeb) && apiZips.equals(webZips);
            System.out.println(repo + ": " + (same ? "same" : "DIFFERENT") + " (" + apiZips.size() + " files, " + api.size() + " mods)");
            if (!same) {
                for (String id : new TreeSet<>(api.keySet())) if (!api.get(id).equals(fromWeb.get(id))) System.out.println("  api " + api.get(id) + "\n  web " + fromWeb.get(id));
                for (String id : fromWeb.keySet()) if (!api.containsKey(id)) System.out.println("  web only " + fromWeb.get(id));
                for (Release r : apiZips) if (!webZips.contains(r)) System.out.println("  api only " + r);
                for (Release r : webZips) if (!apiZips.contains(r)) System.out.println("  web only " + r);
            }
        }
    }

    static List<Release> fetchReleases() throws IOException {
        Sources.Source src = Sources.patchbay();
        String offline = System.getProperty("launcher.fixtures"); // offline test: <owner>_<repo>.json in this folder
        Path kept = offline == null ? null : Path.of(offline, src.repo().replace('/', '_') + ".json");
        String json = kept != null && Files.isRegularFile(kept) ? Files.readString(kept) : releasesJson(src.repo());
        List<Release> list = parseReleases(json, Sources.glob(src.filter()));
        if (list.isEmpty()) throw new IOException(t("No macOS download in the release list."));
        return list;
    }

    /** GitHub said no because of its request limit; retrying now will not help. */
    static final class RateLimited extends IOException {
        RateLimited() {
            super(Connection.token() != null
                ? t("GitHub is rate-limiting requests. Try again in an hour.")
                : t("GitHub allows 60 requests an hour without a token, and they are used up. Add a GitHub token in Settings (5000 an hour), or try again in an hour."));
        }
    }

    /** GitHub says the file or repository isn't there (HTTP 404): a kept copy must not stand in for it. */
    static final class Gone extends IOException {
        Gone(String url) { super("GitHub: HTTP 404 (" + url + ")"); }
    }

    /**
     * The body of a GitHub answer as text. Each answer is kept in the cache with its ETag: the next
     * request asks only whether it changed (a "not modified" answer does not count against GitHub's
     * hourly limit), and when GitHub can't be reached or is rate-limiting, the last good answer is used.
     * A failed request is tried once more before that, since a first failure often clears.
     */
    static final long FRESH_MS = 5 * 60_000;
    static volatile long freshSince;

    /** Refresh was pressed: answers kept before now are asked for again, however fresh. */
    static void refreshNow() { freshSince = System.currentTimeMillis(); }

    static String httpText(String url) throws IOException {
        String indexed = Index.answer(url);
        if (indexed != null) return indexed;
        Path dir = data().resolve("cache").resolve("http");
        String key = cacheKey(url);
        Path body = dir.resolve(key + ".txt"), tag = dir.resolve(key + ".etag"), modified = dir.resolve(key + ".modified");
        // asked less than five minutes ago, and not since Refresh was pressed: the kept answer will do
        try {
            long kept = Files.isRegularFile(body) ? Files.getLastModifiedTime(body).toMillis() : 0;
            if (kept > Math.max(System.currentTimeMillis() - FRESH_MS, freshSince)) return Files.readString(body);
        } catch (IOException none) { /* ask GitHub */ }
        IOException last = null;
        for (int attempt = 0; attempt < 2; attempt++) {
            try {
                return fetchText(url, body, tag, modified);
            } catch (RateLimited limited) {
                last = limited;
                break;
            } catch (Gone gone) {
                // GitHub says it's not there (any more): the kept copy is out of date, never shown again
                try { Files.deleteIfExists(body); Files.deleteIfExists(tag); Files.deleteIfExists(modified); } catch (IOException ignored) { }
                throw gone;
            } catch (IOException ex) {
                last = ex;
                try { Thread.sleep(1500); } catch (InterruptedException stop) { Thread.currentThread().interrupt(); break; }
            }
        }
        if (Files.isRegularFile(body)) return Files.readString(body);
        throw last;
    }

    private static String cacheKey(String url) {
        try {
            byte[] d = java.security.MessageDigest.getInstance("SHA-256").digest(url.getBytes(StandardCharsets.UTF_8));
            return java.util.HexFormat.of().formatHex(d, 0, 12);
        } catch (java.security.NoSuchAlgorithmException never) {
            return Integer.toHexString(url.hashCode());
        }
    }

    private static String fetchText(String url, Path body, Path tag, Path modified) throws IOException {
        HttpURLConnection c = open(url);
        c.setRequestProperty("Accept", "application/vnd.github+json");
        if (Files.isRegularFile(body) && Files.isRegularFile(tag)) c.setRequestProperty("If-None-Match", Files.readString(tag).trim());
        if (Files.isRegularFile(body) && Files.isRegularFile(modified)) c.setRequestProperty("If-Modified-Since", Files.readString(modified).trim());
        try {
            int status;
            Connection.waiting(true);
            try { status = c.getResponseCode(); } catch (IOException none) { Connection.unreachable(); throw none; } finally { Connection.waiting(false); }
            Connection.answered(c, status);
            if (System.getProperty("launcher.timing") != null) System.out.println("request: " + status + " " + url); // for measuring
            if (status == 304) {
                try { Files.setLastModifiedTime(body, java.nio.file.attribute.FileTime.fromMillis(System.currentTimeMillis())); } catch (IOException ignored) { }
                return Files.readString(body);
            }
            if (status == 401 && url.startsWith("https://api.github.com/") && Connection.token() != null)
                throw new IOException(t("GitHub refused the token (HTTP 401). Check it in Settings."));
            if (status == 403 || status == 429) throw new RateLimited();
            if (status == 404) throw new Gone(url);
            if (status != 200) throw new IOException("GitHub: HTTP " + status + " (" + url + ")");
            String text;
            try (InputStream in = c.getInputStream()) {
                text = new String(in.readAllBytes(), StandardCharsets.UTF_8);
            }
            try {
                Files.createDirectories(body.getParent());
                Files.writeString(body, text);
                String etag = c.getHeaderField("ETag");
                if (etag != null) Files.writeString(tag, etag);
                else Files.deleteIfExists(tag);
                String lastModified = c.getHeaderField("Last-Modified");
                if (lastModified != null) Files.writeString(modified, lastModified);
                else Files.deleteIfExists(modified);
            } catch (IOException cacheFull) { /* the answer is still good without the cache */ }
            return text;
        } finally { c.disconnect(); }
    }

    static HttpURLConnection open(String url) throws IOException {
        if (!url.startsWith("https://") && !url.startsWith("http://127.0.0.1:")) throw new IOException("only https: " + url); // 127.0.0.1: the self-test's server
        HttpURLConnection c = (HttpURLConnection) URI.create(url).toURL().openConnection();
        c.setInstanceFollowRedirects(true);
        c.setConnectTimeout(20_000);
        c.setReadTimeout(60_000);
        c.setRequestProperty("User-Agent", "PatchbayLauncher/" + VERSION);
        if (url.startsWith("https://api.github.com/")) { // the token goes to GitHub's API only, never to a download or a raw file
            String token = Connection.token();
            if (token != null) c.setRequestProperty("Authorization", "Bearer " + token);
        }
        return c;
    }

    /** Downloads url to target through target.part; progress gets (bytes so far, total or -1). */
    static void download(String url, Path target, BiConsumer<Long, Long> progress) throws IOException {
        Files.createDirectories(target.getParent());
        Path part = target.resolveSibling(target.getFileName() + ".part");
        HttpURLConnection c = open(url);
        try {
            int status;
            Connection.waiting(true);
            try { status = c.getResponseCode(); } catch (IOException none) { Connection.unreachable(); throw none; } finally { Connection.waiting(false); }
            Connection.answered(c, status);
            if (status != 200) throw new IOException(t("Download failed: HTTP ") + status);
            long total = c.getContentLengthLong(), done = 0;
            try (InputStream in = c.getInputStream(); OutputStream out = Files.newOutputStream(part)) {
                byte[] buf = new byte[1 << 16];
                for (int n; (n = in.read(buf)) >= 0; ) {
                    out.write(buf, 0, n);
                    done += n;
                    if (progress != null) progress.accept(done, total);
                }
            }
            if (total > 0 && done != total)
                throw new IOException(t("The download is incomplete."));
            Files.move(part, target, StandardCopyOption.REPLACE_EXISTING);
        } finally {
            c.disconnect();
            Files.deleteIfExists(part);
        }
    }

    // ---------- install ----------

    /**
     * Unpacks a Patchbay ZIP into installs/BML-<version>-<system>, copies the user's mods and themes
     * from the version in use, and makes the new one current. The old folder is kept.
     */
    static void installZip(Path zip, String version, Consumer<String> status) throws IOException, InterruptedException {
        Path target = folderOf(version);
        String previous = currentVersion();
        Files.createDirectories(installs());
        if (!Files.isRegularFile(target.resolve(Platform.startScript()))) {
            status.accept(t("Unpacking…"));
            Path tmp = Files.createTempDirectory(installs(), ".unpack-");
            try {
                Platform.unzip(zip, tmp);
                Path unpacked = null;
                try (Stream<Path> s = Files.list(tmp)) {
                    for (Path p : s.toList()) if (Files.isRegularFile(p.resolve(Platform.startScript()))) unpacked = p;
                }
                if (unpacked == null) throw new IOException(t("No Patchbay for this system in the archive (")
                    + Platform.startScript() + t(" missing)."));
                if (Files.exists(target)) deleteTree(target);
                Files.move(unpacked, target);
            } finally {
                deleteTree(tmp);
            }
        }
        if (previous != null && !previous.equals(version)) {
            status.accept(t("Carrying over mods and themes…"));
            carryOver(folderOf(previous), target);
        }
        setCurrent(version);
    }

    /** The mods an install came with (its BUILD-INFO.json) whose folders are no longer in its mods folder. */
    static List<String> missingBundled(Path install) {
        return Mods.bundled(install).stream().filter(id -> !Files.isDirectory(install.resolve("mods").resolve(id))).sorted().toList();
    }

    /** Copies the missing mods of an install from a fresh copy of the same version; nothing there is replaced. */
    static List<String> copyMissingBundled(Path fresh, Path install) throws IOException {
        List<String> copied = new ArrayList<>();
        for (String id : missingBundled(install)) {
            Path from = fresh.resolve("mods").resolve(id);
            if (!Files.isDirectory(from)) continue;
            copyTree(from, install.resolve("mods").resolve(id));
            copied.add(id);
        }
        return copied;
    }

    /** Copies mods and themes the new install doesn't have yet; nothing in the new install is replaced. */
    static int carryOver(Path from, Path to) throws IOException {
        int copied = 0;
        for (String folder : new String[] { "mods", "components" }) {
            Path src = from.resolve(folder);
            if (!Files.isDirectory(src)) continue;
            Files.createDirectories(to.resolve(folder));
            try (Stream<Path> s = Files.list(src)) {
                for (Path item : s.toList()) {
                    String name = item.getFileName().toString();
                    if (name.startsWith(".")) continue;
                    Path dest = to.resolve(folder).resolve(name);
                    if (Files.exists(dest)) continue;
                    copyTree(item, dest);
                    copied++;
                }
            }
        }
        return copied;
    }

    static void copyTree(Path from, Path to) throws IOException {
        try (Stream<Path> s = Files.walk(from)) {
            for (Path p : s.toList()) {
                Path d = to.resolve(from.relativize(p).toString());
                if (Files.isDirectory(p)) Files.createDirectories(d);
                else Files.copy(p, d, StandardCopyOption.COPY_ATTRIBUTES);
            }
        }
    }

    static void deleteTree(Path root) throws IOException {
        if (!Files.exists(root, LinkOption.NOFOLLOW_LINKS)) return;
        if (!root.toAbsolutePath().normalize().startsWith(data().toAbsolutePath().normalize()))
            throw new IOException("refusing to delete outside the launcher's folder: " + root);
        try (Stream<Path> s = Files.walk(root)) {
            for (Path p : s.sorted(Comparator.reverseOrder()).toList()) Files.delete(p);
        }
    }

    // ---------- system (details in Platform) ----------

    static boolean bitwigRunning() { return Platform.bitwigRunning(); }
    static boolean patchbayRunning() { return Platform.patchbayRunning(); }
    static void notifyUser(String text) { Platform.notifyUser(text); }

    static void startPatchbay() throws IOException {
        String v = currentVersion();
        if (v == null) throw new IOException(t("Patchbay isn't installed."));
        Files.createDirectories(logFile().getParent());
        Platform.startPatchbay(folderOf(v), logFile());
    }

    // ---------- window ----------

    private final JFrame frame = new JFrame("fatyzzz Launcher");
    private final JLabel installedLabel = Theme.label(" ", Theme.text(14f), Theme.MUTED);
    private final JLabel mapLabel = Theme.label(" ", Theme.text(13f), Theme.MUTED);
    private final JButton mapButton = Theme.button(t("Build a map for this Bitwig"), "secondary");
    private String mapNote = "";
    private final JLabel latestLabel = Theme.label(" ", Theme.bold(16f), Theme.TEXT);
    private final JLabel activeLabel = Theme.label(" ", Theme.mono(12f), Theme.MUTED);
    private String activeText = "", bitwigText = "";

    /** The Mods tab knows the user's Bitwig: it stands beside the active Patchbay, left of Start. */
    private void bitwigShown(String text) {
        bitwigText = text;
        showActive();
    }

    private void showActive() {
        String both = bitwigText.isEmpty() || activeText.isEmpty() ? bitwigText + activeText : bitwigText + "   " + activeText;
        if (patchbayUpdate) both += "  ·  " + t("update available");
        activeLabel.setText(both.isEmpty() ? " " : both);
        activeLabel.setForeground(patchbayUpdate ? Theme.ACCENT : Theme.MUTED);
        // the versions live in Settings now; the gear says them and carries a dot when Patchbay has an update
        settingsButton.setToolTipText(t("Settings") + (both.isBlank() ? "" : " · " + both.strip()));
        settingsButton.putClientProperty("badge", patchbayUpdate ? 1 : 0);
        settingsButton.repaint();
    }
    private final JComboBox<String> versionBox = new JComboBox<>();
    private final JButton installButton = Theme.button(" ", "primary");
    private final JButton restoreButton = Theme.button(t("Restore Patchbay's mods"), "secondary");
    private final JButton startButton = Theme.button(t("Start Bitwig"), "start");
    /** Beside Start Bitwig: Patchbay's own window, and Bitwig without mods. */
    private final JButton startMore = Theme.button("", "secondary"); // grey beside the orange key: a white chevron on orange looked loud
    { // a drawn chevron: Lato has no \u25BE, it showed as an empty box
        startMore.setIcon(new Icon() {
            @Override public int getIconWidth() { return 10; }
            @Override public int getIconHeight() { return 6; }
            @Override public void paintIcon(Component c, Graphics g, int x, int y) {
                Graphics2D g2 = (Graphics2D) g.create();
                g2.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
                g2.setColor(((AbstractButton) c).getModel().isRollover() ? Theme.TEXT : Theme.MUTED);
                g2.setStroke(new BasicStroke(1.6f, BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND));
                g2.drawPolyline(new int[] { x + 1, x + 5, x + 9 }, new int[] { y + 1, y + 5, y + 1 }, 3);
                g2.dispose();
            }
        });
    }
    private final JProgressBar bar = new JProgressBar(0, 1000);
    private final JLabel statusLabel = Theme.label(" ", Theme.text(13f), Theme.MUTED);
    private final JComboBox<String> languageBox = new JComboBox<>();
    private final JButton dockButton = Theme.button(Platform.pinLabel(), "secondary");
    /** Opens the launcher's settings; the gear at the right of the title bar. */
    private final JButton settingsButton = Theme.button(t("Settings"), "nav");
    private final JButton guideButton = Theme.button(t("Guide"), "nav");
    private final CardLayout cards = new CardLayout();
    private final Theme.Fade content = new Theme.Fade(cards);
    private final Map<String, JButton> nav = new LinkedHashMap<>();
    private final Mods.Panel modsPanel = new Mods.Panel(this::modUpdatesFound, this::modsChanged, this::bitwigShown);
    private final Devices.Panel devicesPanel = new Devices.Panel();
    private final Themes.Panel themesPanel = new Themes.Panel();
    private final Sources.Panel sourcesPanel = new Sources.Panel(this::sourcesChanged, this::newSourcesFound);
    private final Map<String, JButton> kindKeys = new LinkedHashMap<>();
    private final CardLayout kinds = new CardLayout();
    private final Theme.Fade kindCards = new Theme.Fade(kinds);
    private List<Release> releases = List.of();
    private boolean busy;
    /** The Patchbay release list is being fetched: only the bar spins, Start and the settings stay usable. */
    private boolean checking;

    /** Mods switched, installed, updated or removed in this window: Bitwig takes them up when it next starts. */
    private int pendingChanges;
    /** Bitwig was found running the last time the launcher looked (after a change, and when the window comes to the front). */
    private boolean bitwigSeen;

    private void modsChanged(int count) {
        pendingChanges += count;
        showPending();
        lookForBitwig();
        prepareSoon();
    }

    // ---------- preparing ahead ----------

    /** Held while a background preparation runs; a start takes it first, so two preparations never share the runtime. */
    private static final Object prepLock = new Object(); // static: a window rebuilt for a new look shares it with the old one
    /** From the moment Start is pressed until BML's start script is done: no background preparation then. */
    private volatile boolean launching;
    private javax.swing.Timer prepTimer;

    /**
     * BML's first preparation after the mods or Bitwig change takes half a minute; done in the background a few seconds
     * after the last change, Start then finds it ready. Not while Bitwig runs: it uses the prepared runtime.
     */
    /** LAUNCHER_DEMO=stock|fast: for recording a cold start, no preparing ahead; stock also keeps Patchbay's own jars. */
    static final String DEMO = System.getenv("LAUNCHER_DEMO");

    void prepareSoon() {
        if (DEMO != null) return; // a recorded start must prepare from cold
        if (prepTimer == null) {
            prepTimer = new javax.swing.Timer(3000, e -> prepareNow());
            prepTimer.setRepeats(false);
        }
        prepTimer.restart();
    }

    private void prepareNow() {
        String cur = currentVersion();
        if (cur == null) return;
        Path root = folderOf(cur);
        new Thread(() -> {
            synchronized (prepLock) {
                if (launching || bitwigRunning() || patchbayRunning()) return;
                try {
                    FastPrepare.apply(root, cur);
                    Files.createDirectories(launchLog().getParent());
                    Platform.prepareMods(root, switchedOnMods(root), launchLog().resolveSibling("prepare.log")).waitFor();
                } catch (IOException | InterruptedException ignored) { /* Start prepares again and reports any problem */ }
            }
        }, "mods-prepare").start();
    }

    /** "Start Bitwig"; "Restart Bitwig" while it runs, with the changes it hasn't taken up yet. */
    private void showPending() {
        String changes = pendingChanges == 1 ? t("1 change") : t("{n} changes").replace("{n}", String.valueOf(pendingChanges));
        startButton.setText((bitwigSeen ? t("Restart Bitwig") : t("Start Bitwig"))
            + (pendingChanges == 0 ? "" : " · " + changes));
        String tip = bitwigSeen
            ? t("Quits Bitwig (it asks to save), then starts it with the mods switched on.")
            : t("Starts Bitwig with the mods switched on, without Patchbay's window.");
        startButton.setToolTipText(mapNote.isEmpty() ? tip : "<html>" + esc(tip) + "<br>" + esc(mapNote) + "</html>");
    }

    private void lookForBitwig() {
        new Thread(() -> {
            boolean running = bitwigRunning();
            SwingUtilities.invokeLater(() -> { bitwigSeen = running; showPending(); });
        }, "bitwig-look").start();
    }

    private void modUpdatesFound(int updates) {
        JButton b = nav.get("gear"); // updates are for what is installed
        if (b == null) return;
        b.putClientProperty("badge", updates);
        b.getAccessibleContext().setAccessibleDescription(updates > 0 ? t("Updates: ") + updates : null);
        b.revalidate();
        b.repaint();
    }

    /** The red count on the Sources tab: recommended sources the user hasn't looked at in Recommended. */
    private void newSourcesFound(int count) {
        JButton b = nav.get("sources");
        if (b == null) return;
        b.putClientProperty("badge", count);
        b.getAccessibleContext().setAccessibleDescription(count > 0 ? t("New recommended sources: ") + count : null);
        b.revalidate();
        b.repaint();
    }

    /** After the user changed the sources: every section loads again from the new set. */
    private void sourcesChanged() {
        checkReleases();
        modsPanel.reload();
        devicesPanel.sourcesChanged();
        themesPanel.sourcesChanged();
    }

    private void select(String asked) {
        String kind = null;
        if (asked.contains(":")) { kind = asked.substring(asked.indexOf(':') + 1); asked = asked.substring(0, asked.indexOf(':')); } // e.g. browse:devices
        if (asked.equals("mods") || asked.equals("devices") || asked.equals("themes")) { kind = asked; asked = "gear"; } // the tabs before My gear and Browse
        // Patchbay's page is the first part of Settings now
        String key = asked.equals("patchbay") ? "settings" : asked;
        if (asked.equals("patchbay")) showPart("patchbay");
        if (shownTab != null && !shownTab.equals(key)) content.fadeIn();
        shownTab = key;
        boolean library = key.equals("gear") || key.equals("browse");
        cards.show(content, library ? "library" : key);
        for (Map.Entry<String, JButton> e : nav.entrySet()) {
            e.getValue().putClientProperty("current", e.getKey().equals(key));
            e.getValue().repaint();
        }
        settingsButton.putClientProperty("current", key.equals("settings"));
        guideButton.putClientProperty("current", key.equals("guide"));
        guideButton.repaint();
        settingsButton.repaint();
        if (key.equals("settings")) showPart(settingsPart);
        if (key.equals("sources")) sourcesPanel.shown();
        if (library) {
            boolean browse = key.equals("browse");
            modsPanel.browseMode(browse);
            devicesPanel.browseMode(browse);
            themesPanel.browseMode(browse);
            if (kind == null) kind = String.valueOf(I18n.setting(key + "Kind"));
            showLibraryKind(kindKeys.containsKey(kind) ? kind : "mods");
        }
    }

    /** The My gear / Browse page: sub-tabs for Mods / Devices / Themes over the three panels. */
    private JPanel libraryPage() {
        JPanel strip = Theme.tabStrip(t("Kind"));
        String[][] items = { { "mods", t("Mods") }, { "devices", t("Devices") }, { "themes", t("Themes") } };
        for (String[] it : items) {
            JButton b = Theme.button(it[1], "nav");
            final String kind = it[0];
            b.addActionListener(e -> showLibraryKind(kind));
            kindKeys.put(it[0], b);
            strip.add(b);
        }
        kindCards.setOpaque(false);
        kindCards.add(modsPanel, "mods");
        modsPanel.getMap = () -> autoMap(true);
        kindCards.add(devicesPanel, "devices");
        kindCards.add(themesPanel, "themes");
        JPanel head = new JPanel(new FlowLayout(FlowLayout.LEFT, 0, 0));
        head.setOpaque(false);
        head.setBorder(new javax.swing.border.EmptyBorder(14, 18, 0, 18));
        head.add(strip);
        JPanel page = new JPanel(new BorderLayout());
        page.setOpaque(false);
        page.add(head, BorderLayout.NORTH);
        page.add(kindCards, BorderLayout.CENTER);
        return page;
    }

    private void showLibraryKind(String kind) {
        if (kindKeys.containsKey(kind) && !Boolean.TRUE.equals(kindKeys.get(kind).getClientProperty("current"))) kindCards.fadeIn();
        kinds.show(kindCards, kind);
        for (Map.Entry<String, JButton> e : kindKeys.entrySet()) {
            e.getValue().putClientProperty("current", e.getKey().equals(kind));
            e.getValue().repaint();
        }
        if (shownTab.equals("gear") || shownTab.equals("browse")) I18n.remember(shownTab + "Kind", kind);
        if (kind.equals("devices")) devicesPanel.shown();
        if (kind.equals("themes")) themesPanel.shown();
    }

    /** The mark beside the name: a socket with two jacks and a cable, drawn in the accent. */
    private static final class Logo extends JComponent {
        Logo() { setPreferredSize(new Dimension(28, 28)); }
        @Override protected void paintComponent(Graphics g) {
            Graphics2D g2 = (Graphics2D) g.create();
            g2.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
            g2.setColor(Theme.ACCENT);
            g2.setStroke(new BasicStroke(2f));
            g2.drawRoundRect(2, 2, 24, 24, 12, 12);
            g2.fillOval(8, 8, 5, 5);
            g2.fillOval(16, 16, 5, 5);
            g2.setStroke(new BasicStroke(1.8f, BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND));
            java.awt.geom.Path2D cable = new java.awt.geom.Path2D.Float();
            cable.moveTo(10.5, 13);
            cable.curveTo(10.5, 19, 18.5, 12, 18.5, 18);
            g2.draw(cable);
            g2.dispose();
        }
    }

    /** The picture at size x size, halved step by step so it stays smooth (the source is already loaded by ImageIcon). */
    private static java.awt.image.BufferedImage scaled(Image raw, int size) {
        Image cur = raw;
        int w = raw.getWidth(null);
        do {
            w = Math.max(size, w / 2);
            java.awt.image.BufferedImage next = new java.awt.image.BufferedImage(w, w, java.awt.image.BufferedImage.TYPE_INT_ARGB);
            Graphics2D g2 = next.createGraphics();
            g2.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BICUBIC);
            g2.setRenderingHint(RenderingHints.KEY_RENDERING, RenderingHints.VALUE_RENDER_QUALITY);
            g2.drawImage(cur, 0, 0, w, w, null);
            g2.dispose();
            cur = next;
        } while (w > size);
        return (java.awt.image.BufferedImage) cur;
    }

    /** The app's picture (the Patchbay character) at the given size; the drawn mark when the picture is missing. */
    static JComponent appIcon(int size) {
        java.net.URL url = PatchbayLauncher.class.getResource("/icon-128.png");
        if (url == null) return new Logo();
        Image raw = new ImageIcon(url).getImage();
        // a sharp picture on Retina screens too: the 2x version is picked there
        Image sharp = new java.awt.image.BaseMultiResolutionImage(scaled(raw, size), scaled(raw, size * 2));
        JLabel l = new JLabel(new ImageIcon(sharp));
        l.setPreferredSize(new Dimension(size, size));
        l.getAccessibleContext().setAccessibleName("fatyzzz Launcher");
        return l;
    }

    /** A side of the top bar, as wide as the other side, so the tabs stay in the window's middle whatever the sides hold. */
    private static final class Side extends JPanel {
        Side other;
        Side() { super(new GridBagLayout()); }
        private Dimension own() { return super.getPreferredSize(); }
        @Override public Dimension getPreferredSize() {
            Dimension d = own();
            if (other != null) d.width = Math.max(d.width, other.own().width);
            return d;
        }
    }

    /** The bar across the top: the name, the sections as tabs, the active Patchbay and the button that starts it. */
    private JComponent topBar() {
        JPanel bar = new JPanel(new BorderLayout(16, 0));
        bar.setBackground(Theme.TITLE);
        // on a Mac the bar is as tall as the system's title bar (52 pt with the toolbar), so its keys sit level with the three window buttons (their middle 26 pt down)
        bar.setBorder(BorderFactory.createCompoundBorder(BorderFactory.createMatteBorder(0, 0, 1, 0, Theme.HAIR), TALL_TITLE ? new EmptyBorder(9, SHOW_MARK ? 14 : 88, 8, 14) : new EmptyBorder(Platform.MAC ? 0 : 8, SHOW_MARK ? 10 : 84, Platform.MAC ? 1 : 8, 10)));
        if (Platform.MAC) { // the bar is the window's title bar: the system's three buttons sit at its left, and it moves the window
            java.awt.event.MouseAdapter move = new java.awt.event.MouseAdapter() {
                private Point from;
                @Override public void mousePressed(java.awt.event.MouseEvent e) { from = e.getLocationOnScreen(); }
                @Override public void mouseDragged(java.awt.event.MouseEvent e) {
                    if (from == null || frame.getExtendedState() != Frame.NORMAL) return;
                    Point at = e.getLocationOnScreen(), w = frame.getLocation();
                    frame.setLocation(w.x + at.x - from.x, w.y + at.y - from.y);
                    from = at;
                }
                @Override public void mouseClicked(java.awt.event.MouseEvent e) {
                    if (e.getClickCount() == 2) frame.setExtendedState(frame.getExtendedState() == Frame.NORMAL ? Frame.MAXIMIZED_BOTH : Frame.NORMAL);
                }
            };
            bar.addMouseListener(move);
            bar.addMouseMotionListener(move);
        }

        // on a Mac no logo or name here (the three window buttons sit there, the Dock says it); elsewhere the app's mark;
        // and "New version" while a newer launcher is out
        Side brand = new Side();
        brand.setOpaque(false);
        if (SHOW_MARK) {
            JComponent mark = appIcon(TALL_TITLE ? 24 : 22);
            mark.setToolTipText("fatyzzz Launcher " + VERSION);
            brand.add(mark, gap(10));
            brand.add(launcherLink);
            GridBagConstraints rest = new GridBagConstraints(); // takes the room kept level with the right side, so the mark sits at the far left
            rest.weightx = 1;
            brand.add(Box.createHorizontalGlue(), rest);
        } else brand.add(launcherLink);
        bar.add(brand, BorderLayout.WEST);

        JPanel tabs = Theme.tabStrip(t("Sections"));
        tabs.setBorder(new EmptyBorder(2, 2, 2, 2));
        String[][] items = { { "gear", t("My gear") }, { "browse", t("Browse") }, { "sources", t("Sources") } };
        for (String[] it : items) {
            JButton b = Theme.button(it[1], "nav");
            b.putClientProperty("compact", !TALL_TITLE);
            b.addActionListener(e -> select(it[0]));
            nav.put(it[0], b);
            tabs.add(b);
        }
        JPanel middle = new JPanel(new GridBagLayout());
        middle.setOpaque(false);
        middle.add(tabs);
        bar.add(middle, BorderLayout.CENTER);

        startButton.putClientProperty("compact", !TALL_TITLE);
        Side right = new Side();
        right.setOpaque(false);
        brand.other = right;
        right.other = brand;
        for (JButton b : toolKeys()) right.add(b, gap(2));
        right.add(new JSeparator(SwingConstants.VERTICAL) {
            @Override public Dimension getPreferredSize() { return new Dimension(1, 16); }
            @Override protected void paintComponent(Graphics g) { g.setColor(Theme.HAIR); g.fillRect(0, 0, 1, getHeight()); }
        }, gap(10));
        right.add(startButton);
        startMore.putClientProperty("compact", !TALL_TITLE);
        startMore.setBorder(new EmptyBorder(0, 7, 0, 7));
        startMore.setToolTipText(t("Other ways to start"));
        startMore.getAccessibleContext().setAccessibleName(startMore.getToolTipText());
        startMore.addActionListener(e -> {
            JPopupMenu m = startMenu();
            showBitwigChoices(m);
            Path where = Platform.currentBitwig(); // the path as a tip: Bitwig may have moved since the menu was made
            bitwigItem.setToolTipText(where != null ? where.toString() : t("Bitwig Studio wasn't found."));
            m.show(startMore, startMore.getWidth() - m.getPreferredSize().width, startMore.getHeight() + 4);
        });
        right.add(startMore, gapLeft(2));
        bar.add(right, BorderLayout.EAST);
        return bar;
    }

    /**
     * On a Mac with Java 22 or newer the title bar is a toolbar's height (see MacTitleBar), with the window buttons
     * centred in it; else it is the system's thin one and the keys in it are smaller to stay level with those buttons.
     */
    static final boolean TALL_TITLE = Platform.MAC && Runtime.version().feature() >= 22
        && PatchbayLauncher.class.getResource("/MacTitleBar.class") != null && System.getProperty("launcher.thinTitle") == null;

    /** The app's mark at the left of the top bar: where the system draws no window buttons there (not on a Mac), and in screenshots (-Dlauncher.logo). */
    static final boolean SHOW_MARK = !Platform.MAC || Boolean.getBoolean("launcher.logo");

    private static GridBagConstraints gapLeft(int left) {
        GridBagConstraints g = new GridBagConstraints();
        g.insets = new Insets(0, left, 0, 0);
        return g;
    }

    private JPopupMenu startMenu;
    private JPopupMenu startMenu() {
        if (startMenu != null) return startMenu;
        startMenu = Theme.menu();
        startMenu.add(Theme.item(t("Open Patchbay"), null, true, this::openPatchbay));
        startMenu.add(Theme.item(t("Start Bitwig without mods"), null, true, () -> {
            try { Platform.startPlainBitwig(); } catch (IOException ex) { error(ex.getMessage()); }
        }));
        startMenu.addSeparator();
        startMenu.add(Theme.item(t("Check mods with this Bitwig"), null, true, this::checkMods));
        startMenu.add(Theme.item(t("Find the faulty mod…"), null, true, this::bisect));
        startMenu.addSeparator();
        bitwigItem = Theme.item(t("Change Bitwig location…"), null, true, this::selectBitwig);
        startMenu.add(bitwigItem);
        return startMenu;
    }
    private JMenuItem bitwigItem;
    private final List<JComponent> bitwigChoices = new ArrayList<>();

    /** With more than one Bitwig installed, a line per Bitwig above "Change Bitwig location…", ticked on the one the mods run with. */
    private void showBitwigChoices(JPopupMenu m) {
        for (JComponent c : bitwigChoices) m.remove(c);
        bitwigChoices.clear();
        List<Platform.Installed> all = Platform.installedBitwigs();
        if (all.size() < 2) { m.pack(); return; }
        Path now = Platform.currentBitwig();
        int at = m.getComponentIndex(bitwigItem);
        for (Platform.Installed b : all) {
            String name = "Bitwig Studio " + (b.version() != null ? b.version() : b.exe().toString());
            JMenuItem line = Theme.tick(name, b.exe().equals(now), on -> useBitwig(b.exe()));
            line.setToolTipText(b.exe().toString());
            m.insert(line, at++);
            bitwigChoices.add(line);
        }
        m.pack();
    }

    /** Runs the mods with this Bitwig from now on: Patchbay's and the launcher's choice, the map and the mod list follow. */
    private void useBitwig(Path exe) {
        if (exe.equals(Platform.currentBitwig())) return;
        try {
            Platform.chooseBitwig(exe);
        } catch (IOException ex) {
            error(ex.getMessage());
            return;
        }
        if (bitwigPath != null) bitwigPath.setText(exe.toString());
        new Thread(Platform::keepBitwigJar, "keep-bitwig-jar").start();
        showMap();
        modsPanel.reload(); // which mods run on this Bitwig
    }

    private void error(String text) {
        if (t("Bitwig Studio.exe wasn't found.").equals(text)) { askForBitwig(); return; } // a choice, not a dead end
        JOptionPane.showMessageDialog(frame, String.valueOf(text), APP_NAME, JOptionPane.ERROR_MESSAGE);
    }

    /** "Bitwig Studio wasn't found" with a way to pick it; true when one was picked. */
    private boolean askForBitwig() {
        Object[] keys = { t("Select Bitwig Studio…"), t("Not now") };
        return JOptionPane.showOptionDialog(frame, t("Bitwig Studio wasn't found. Select Bitwig Studio to use with the mods."), APP_NAME,
            JOptionPane.DEFAULT_OPTION, JOptionPane.WARNING_MESSAGE, null, keys, keys[0]) == 0 && selectBitwig();
    }

    /** A file chooser for the user's Bitwig: checked (its bitwig.jar must be there) and remembered for Patchbay too. */
    private boolean selectBitwig() {
        JFileChooser chooser = new JFileChooser();
        chooser.setDialogTitle(t("Select Bitwig Studio"));
        Path now = Platform.currentBitwig();
        if (Platform.WINDOWS) {
            chooser.setFileFilter(new javax.swing.filechooser.FileNameExtensionFilter("Bitwig Studio.exe", "exe"));
            if (now != null) chooser.setSelectedFile(now.toFile());
        } else {
            chooser.setFileSelectionMode(JFileChooser.FILES_AND_DIRECTORIES); // macOS: the .app; Linux: the folder or bitwig-studio
            chooser.setCurrentDirectory(new java.io.File(Platform.MAC ? "/Applications" : now != null ? now.getParent().toString() : "/opt"));
        }
        if (chooser.showOpenDialog(frame) != JFileChooser.APPROVE_OPTION || chooser.getSelectedFile() == null) return false;
        Path exe = Platform.bitwigOfChoice(Platform.suffix(), chooser.getSelectedFile().toPath());
        if (exe == null) {
            JOptionPane.showMessageDialog(frame, t("That isn't Bitwig Studio: its bitwig.jar wasn't found there."), APP_NAME, JOptionPane.ERROR_MESSAGE);
            return false;
        }
        try {
            Platform.chooseBitwig(exe);
        } catch (IOException ex) {
            JOptionPane.showMessageDialog(frame, String.valueOf(ex.getMessage()), APP_NAME, JOptionPane.ERROR_MESSAGE);
            return false;
        }
        if (bitwigPath != null) bitwigPath.setText(exe.toString());
        new Thread(Platform::keepBitwigJar, "keep-bitwig-jar").start();
        showMap(); // the map for this Bitwig
        modsPanel.reload(); // which mods run on this Bitwig
        return true;
    }
    /** The current Bitwig's path in Settings. */
    private JLabel bitwigPath;

    private static GridBagConstraints gap(int right) {
        GridBagConstraints g = new GridBagConstraints();
        g.insets = new Insets(0, 0, 0, right);
        return g;
    }

    /** Guide, Help (report, project page, Discord) and Settings: quiet icon keys at the right of the title bar. */
    private JButton[] toolKeys() {
        JButton discord = Theme.button("Discord", "secondary");
        discord.putClientProperty("small", true);
        discord.setFont(Theme.text(12f));
        discord.setIcon(discordIcon());
        discord.setIconTextGap(6);
        discord.setToolTipText(t("The launcher's channel on the Bitwig Discord"));
        discord.getAccessibleContext().setAccessibleName(t("Open the launcher's Discord channel"));
        discord.addActionListener(e -> browse(DISCORD));
        JButton help = Theme.button("", "nav");
        JPopupMenu helpMenu = Theme.menu();
        JComponent[] about = aboutButtons();
        for (JComponent c : about) {
            JButton b = (JButton) c;
            JMenuItem line = Theme.item(b.getText(), null, true, b::doClick);
            line.setToolTipText(b.getToolTipText()); // whose project it is
            helpMenu.add(line);
        }
        helpMenu.add(Theme.item("Discord", null, true, discord::doClick));
        helpMenu.addSeparator();
        helpMenu.add(Theme.item(t("About fatyzzz Launcher ") + VERSION, null, true, this::showLauncherPage));
        help.addActionListener(e -> helpMenu.show(help, help.getWidth() - helpMenu.getPreferredSize().width, help.getHeight() + 4));
        help.setIcon(new HelpIcon());
        help.setToolTipText(t("Help: report a problem, project page, Discord"));
        settingsButton.setText("");
        settingsButton.setIcon(new GearIcon());
        settingsButton.setToolTipText(t("Settings"));
        settingsButton.addActionListener(e -> select("settings"));
        guideButton.setText("");
        guideButton.setIcon(new BookIcon());
        guideButton.setToolTipText(t("Guide: how to use the launcher"));
        guideButton.addActionListener(e -> select("guide"));
        JButton[] keys = { guideButton, help, settingsButton };
        for (JButton b : keys) {
            b.putClientProperty("compact", !TALL_TITLE);
            b.putClientProperty("iconOnly", true);
            b.setBorder(new EmptyBorder(0, 6, 0, 6));
            b.getAccessibleContext().setAccessibleName(b.getToolTipText());
        }
        return keys;
    }

    /** A question mark in a ring, for Help (drawn). */
    private static final class HelpIcon implements Icon {
        @Override public int getIconWidth() { return 16; }
        @Override public int getIconHeight() { return 16; }
        @Override public void paintIcon(Component c, Graphics g, int x, int y) {
            Graphics2D g2 = (Graphics2D) g.create();
            g2.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
            g2.setRenderingHint(RenderingHints.KEY_TEXT_ANTIALIASING, RenderingHints.VALUE_TEXT_ANTIALIAS_ON);
            g2.setColor(Theme.SOFT);
            g2.setStroke(new BasicStroke(1.4f));
            g2.drawOval(x + 1, y + 1, 14, 14);
            g2.setFont(Theme.bold(10.5f));
            FontMetrics fm = g2.getFontMetrics();
            g2.drawString("?", x + 8 - fm.stringWidth("?") / 2f, y + 8 + (fm.getAscent() - fm.getDescent()) / 2f);
            g2.dispose();
        }
    }

    /** The tab on screen, so a rebuilt window opens on the same one. */
    private String shownTab = "patchbay";
    /** The first size of the window: most of the screen's free space (without the menu bar and Dock), 1200×760 at least and 1600×1000 at most, never beyond the screen. */
    static Dimension startSize() {
        Rectangle free = GraphicsEnvironment.getLocalGraphicsEnvironment().getMaximumWindowBounds();
        int w = Math.max(1200, Math.min(1600, free.width * 8 / 10));
        int h = Math.max(760, Math.min(1000, free.height * 85 / 100));
        return new Dimension(Math.min(w, free.width), Math.min(h, free.height));
    }

    /** The window's place and size from the last time, if its top still lies on a screen; else null (the start size). */
    static Rectangle savedWindow() {
        String kept = I18n.setting("window");
        if (kept == null) return null;
        try {
            String[] n = kept.split(",");
            Rectangle r = new Rectangle(Integer.parseInt(n[0].strip()), Integer.parseInt(n[1].strip()), Integer.parseInt(n[2].strip()), Integer.parseInt(n[3].strip()));
            for (GraphicsDevice screen : GraphicsEnvironment.getLocalGraphicsEnvironment().getScreenDevices()) {
                Rectangle on = screen.getDefaultConfiguration().getBounds();
                if (on.contains(r.x + Math.min(r.width, 200) / 2, r.y + 10)) {
                    Insets dock = Toolkit.getDefaultToolkit().getScreenInsets(screen.getDefaultConfiguration()); // the Dock, the taskbar
                    r.width = Math.max(980, Math.min(r.width, on.width - dock.left - dock.right));
                    r.height = Math.max(640, Math.min(r.height, on.height - dock.top - dock.bottom));
                    return r;
                }
            }
        } catch (RuntimeException unreadable) { }
        return null;
    }

    /** The window's last place and size while not maximized. */
    private Rectangle normalBounds;

    /** Keeps the window's place and size (as it is when not maximized) for the next start. */
    private void saveWindow() {
        boolean max = (frame.getExtendedState() & Frame.MAXIMIZED_BOTH) == Frame.MAXIMIZED_BOTH;
        Rectangle r = max && normalBounds != null ? normalBounds : frame.getBounds();
        I18n.remember("window", r.x + "," + r.y + "," + r.width + "," + r.height);
        I18n.remember("windowState", max ? "max" : "normal");
    }

    private Theme.Switch lightSwitch;

    /** Where the previous window was, for a window rebuilt after a language or appearance change; null on start. */
    private Rectangle keptBounds;
    private int keptState = Frame.NORMAL;
    private String keptTab;

    /** Builds the window again (new language or colours) at the same place, size and tab as the old one. */
    private void rebuild() {
        PatchbayLauncher next = new PatchbayLauncher();
        int state = frame.getExtendedState();
        // the size before maximizing, so un-maximizing still works (read, not un-zoomed: that played the animation)
        next.keptBounds = (state & Frame.MAXIMIZED_BOTH) != 0 && normalBounds != null ? normalBounds : frame.getBounds();
        next.keptState = state & ~Frame.ICONIFIED;
        next.keptTab = shownTab;
        carryTo(next);
        if (prepTimer != null) prepTimer.stop(); // the new window prepares a few seconds after it shows
        frame.dispose();
        next.show();
    }

    /** What a rebuilt window keeps from the old one: the changes Bitwig hasn't taken up, and what was already fetched. */
    void carryTo(PatchbayLauncher next) {
        next.pendingChanges = pendingChanges;
        next.bitwigSeen = bitwigSeen;
        next.releases = releases;
        next.launcherLatest = launcherLatest;
    }

    /** Dark or light: kept in the settings; the window is built again in the new colours, like after a language change. */
    private void appearanceChosen(boolean light) {
        if (busy) {
            JOptionPane.showMessageDialog(frame, t("Wait until the launcher finishes what it is doing."),
                "fatyzzz Launcher", JOptionPane.INFORMATION_MESSAGE);
            return;
        }
        I18n.remember("appearance", light ? "light" : "dark");
        Theme.palette(light);
        Theme.install();
        rebuild();
    }

    /** A speech bubble, for the Discord link (drawn, not Discord's own logo). */
    /**
     * The Discord button's picture: res/discord.png when that file is in the build (an image Mario supplies),
     * otherwise the drawn speech bubble.
     */
    private static Icon discordIcon() {
        return suppliedIcon("discord.png", new ChatIcon());
    }

    /** An image from the build's resources (res/<name>, supplied by Mario) at 18 px high; the drawn icon when it isn't there. */
    private static Icon suppliedIcon(String name, Icon drawn) {
        java.net.URL url = PatchbayLauncher.class.getResource("/" + name);
        if (url == null) return drawn;
        Image raw = new ImageIcon(url).getImage();
        int h = 18, w = Math.max(1, Math.round(raw.getWidth(null) * h / (float) raw.getHeight(null)));
        return new ImageIcon(new java.awt.image.BaseMultiResolutionImage(fit(raw, w, h), fit(raw, w * 2, h * 2)));
    }

    private static java.awt.image.BufferedImage fit(Image raw, int w, int h) {
        java.awt.image.BufferedImage out = new java.awt.image.BufferedImage(w, h, java.awt.image.BufferedImage.TYPE_INT_ARGB);
        Graphics2D g2 = out.createGraphics();
        g2.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BICUBIC);
        g2.drawImage(raw, 0, 0, w, h, null);
        g2.dispose();
        return out;
    }

    /** An arrow into a tray, for "New version" in the top bar. */
    private static final class DownloadIcon implements Icon {
        @Override public int getIconWidth() { return 12; }
        @Override public int getIconHeight() { return 12; }
        @Override public void paintIcon(Component c, Graphics g, int x, int y) {
            Graphics2D g2 = (Graphics2D) g.create();
            g2.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
            g2.translate(x, y);
            g2.setColor(Theme.ACCENT);
            g2.setStroke(new BasicStroke(1.5f, BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND));
            g2.drawLine(6, 1, 6, 8);
            g2.drawPolyline(new int[] { 3, 6, 9 }, new int[] { 5, 8, 5 }, 3);
            g2.drawPolyline(new int[] { 1, 1, 11, 11 }, new int[] { 8, 11, 11, 8 }, 4);
            g2.dispose();
        }
    }

    /** "</>" for the project's page (drawn; res/github.png replaces it when supplied). */
    private static final class CodeIcon implements Icon {
        @Override public int getIconWidth() { return 16; }
        @Override public int getIconHeight() { return 16; }
        @Override public void paintIcon(Component c, Graphics g, int x, int y) {
            Graphics2D g2 = (Graphics2D) g.create();
            g2.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
            g2.setRenderingHint(RenderingHints.KEY_STROKE_CONTROL, RenderingHints.VALUE_STROKE_PURE);
            g2.translate(x, y);
            g2.setColor(Theme.ACCENT);
            g2.setStroke(new BasicStroke(1.6f, BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND));
            java.awt.geom.Path2D left = new java.awt.geom.Path2D.Float(), right = new java.awt.geom.Path2D.Float();
            left.moveTo(5, 4.5); left.lineTo(1.5, 8); left.lineTo(5, 11.5);
            right.moveTo(11, 4.5); right.lineTo(14.5, 8); right.lineTo(11, 11.5);
            g2.draw(left);
            g2.draw(right);
            g2.draw(new java.awt.geom.Line2D.Float(9.2f, 3.5f, 6.8f, 12.5f));
            g2.dispose();
        }
    }

    /** A cog, for Settings (drawn). */
    private static final class GearIcon implements Icon {
        @Override public int getIconWidth() { return 16; }
        @Override public int getIconHeight() { return 16; }
        @Override public void paintIcon(Component c, Graphics g, int x, int y) {
            Graphics2D g2 = (Graphics2D) g.create();
            g2.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
            g2.setRenderingHint(RenderingHints.KEY_STROKE_CONTROL, RenderingHints.VALUE_STROKE_PURE);
            g2.translate(x + 8, y + 8);
            g2.setColor(Theme.SOFT);
            java.awt.geom.Area cog = new java.awt.geom.Area(new java.awt.geom.Ellipse2D.Float(-5.2f, -5.2f, 10.4f, 10.4f));
            for (int i = 0; i < 8; i++) {
                java.awt.geom.AffineTransform turn = java.awt.geom.AffineTransform.getRotateInstance(Math.PI / 4 * i);
                cog.add(new java.awt.geom.Area(turn.createTransformedShape(new java.awt.geom.RoundRectangle2D.Float(-1.5f, -7.6f, 3f, 3.4f, 1f, 1f))));
            }
            cog.subtract(new java.awt.geom.Area(new java.awt.geom.Ellipse2D.Float(-2.2f, -2.2f, 4.4f, 4.4f)));
            g2.fill(cog);
            g2.dispose();
        }
    }

    /** An open book, for the guide (drawn). */
    private static final class BookIcon implements Icon {
        @Override public int getIconWidth() { return 16; }
        @Override public int getIconHeight() { return 16; }
        @Override public void paintIcon(Component c, Graphics g, int x, int y) {
            Graphics2D g2 = (Graphics2D) g.create();
            g2.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
            g2.setRenderingHint(RenderingHints.KEY_STROKE_CONTROL, RenderingHints.VALUE_STROKE_PURE);
            g2.translate(x, y);
            g2.setColor(Theme.SOFT);
            g2.setStroke(new BasicStroke(1.4f, BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND));
            java.awt.geom.Path2D.Float left = new java.awt.geom.Path2D.Float(), right = new java.awt.geom.Path2D.Float();
            left.moveTo(8f, 4.2f); left.curveTo(6.2f, 2.8f, 3.6f, 2.8f, 1.6f, 3.4f); left.lineTo(1.6f, 13f); left.curveTo(3.6f, 12.4f, 6.2f, 12.4f, 8f, 13.8f);
            right.moveTo(8f, 4.2f); right.curveTo(9.8f, 2.8f, 12.4f, 2.8f, 14.4f, 3.4f); right.lineTo(14.4f, 13f); right.curveTo(12.4f, 12.4f, 9.8f, 12.4f, 8f, 13.8f);
            g2.draw(left);
            g2.draw(right);
            g2.draw(new java.awt.geom.Line2D.Float(8f, 4.2f, 8f, 13.8f));
            g2.dispose();
        }
    }

    /** A small beetle, for "Report a problem" (drawn). */
    private static final class BugIcon implements Icon {
        @Override public int getIconWidth() { return 16; }
        @Override public int getIconHeight() { return 16; }
        @Override public void paintIcon(Component c, Graphics g, int x, int y) {
            Graphics2D g2 = (Graphics2D) g.create();
            g2.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
            g2.setRenderingHint(RenderingHints.KEY_STROKE_CONTROL, RenderingHints.VALUE_STROKE_PURE);
            g2.translate(x, y);
            g2.setColor(Theme.ACCENT);
            g2.setStroke(new BasicStroke(1.4f, BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND));
            // legs: three on each side
            for (float ly : new float[] { 7.5f, 10f, 12.5f }) {
                float reach = ly == 10f ? 3.6f : 3f, tilt = ly == 7.5f ? -1.2f : ly == 12.5f ? 1.2f : 0f;
                g2.draw(new java.awt.geom.Line2D.Float(5f, ly, 5f - reach, ly + tilt));
                g2.draw(new java.awt.geom.Line2D.Float(11f, ly, 11f + reach, ly + tilt));
            }
            // antennae
            g2.draw(new java.awt.geom.Line2D.Float(6.6f, 3.6f, 5f, 1.2f));
            g2.draw(new java.awt.geom.Line2D.Float(9.4f, 3.6f, 11f, 1.2f));
            // head and body
            g2.fill(new java.awt.geom.Ellipse2D.Float(5.6f, 2.8f, 4.8f, 3.6f));
            g2.fill(new java.awt.geom.Ellipse2D.Float(4.4f, 5.4f, 7.2f, 9.2f));
            // the line down the back
            g2.setColor(Theme.TITLE);
            g2.setStroke(new BasicStroke(1f));
            g2.draw(new java.awt.geom.Line2D.Float(8f, 7f, 8f, 13.6f));
            g2.dispose();
        }
    }

    private static final class ChatIcon implements Icon {
        @Override public int getIconWidth() { return 16; }
        @Override public int getIconHeight() { return 16; }
        @Override public void paintIcon(Component c, Graphics g, int x, int y) {
            Graphics2D g2 = (Graphics2D) g.create();
            g2.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
            g2.translate(x, y + 1);
            x = 0; y = 0;
            g2.setColor(Theme.ACCENT);
            g2.setStroke(new BasicStroke(1.6f, BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND));
            g2.drawRoundRect(x + 1, y + 1, 14, 9, 5, 5);
            g2.drawPolyline(new int[] { x + 4, x + 4, x + 8 }, new int[] { y + 10, y + 13, y + 10 }, 3);
            g2.fillOval(x + 4, y + 5, 2, 2);
            g2.fillOval(x + 7, y + 5, 2, 2);
            g2.fillOval(x + 10, y + 5, 2, 2);
            g2.dispose();
        }
    }

    /** A framed part of the Patchbay page: an optional header line (title left, extra right) over the body. */
    private static JPanel section(JComponent title, JComponent right, JComponent body) {
        JPanel card = new Theme.Card(new BorderLayout(), Theme.FRAME);
        if (title != null) {
            JPanel head = new JPanel(new BorderLayout(12, 0));
            head.setOpaque(false);
            head.setBorder(BorderFactory.createCompoundBorder(BorderFactory.createMatteBorder(0, 0, 1, 0, Theme.EDGE), new EmptyBorder(10, 14, 10, 14)));
            head.add(title, BorderLayout.CENTER);
            if (right != null) head.add(right, BorderLayout.EAST);
            card.add(head, BorderLayout.NORTH);
        }
        body.setBorder(new EmptyBorder(12, 14, 12, 14));
        card.add(body, BorderLayout.CENTER);
        card.setAlignmentX(Component.LEFT_ALIGNMENT);
        return card;
    }

    /** Saving what the user set up into one file, and bringing it back. */
    private JPanel backupSection() {
        JButton save = Theme.button(t("Save a backup…"), "secondary");
        save.addActionListener(e -> saveBackup());
        JButton restore = Theme.button(t("Restore from a backup…"), "secondary");
        restore.addActionListener(e -> restoreBackup());
        JPanel row = new JPanel(new BorderLayout(12, 0));
        row.setOpaque(false);
        row.add(Theme.wrapped(t("A backup of your settings: the mods switched on, the chosen theme with the theme files, and the sources in one file, for example to move to another computer."),
            420, Theme.MUTED, 13f), BorderLayout.CENTER);
        row.add(Theme.row(8, save, restore), BorderLayout.EAST);
        return section(null, null, row);
    }

    private void saveBackup() {
        FileDialog pick = new FileDialog(frame, t("Save the settings backup"), FileDialog.SAVE);
        pick.setFile(Backup.defaultName());
        pick.setVisible(true);
        if (pick.getFile() == null) return;
        String name = pick.getFile().toLowerCase(java.util.Locale.ROOT).endsWith(".zip") ? pick.getFile() : pick.getFile() + ".zip";
        try {
            int files = Backup.save(Path.of(pick.getDirectory(), name), Devices.patchbaySettings(), Themes.components(), Sources.file());
            statusLabel.setText(files == 0 ? t("There is nothing to save yet: Patchbay hasn't been started and there are no sources of your own.")
                : t("Backup saved: ") + name);
        } catch (Exception ex) {
            JOptionPane.showMessageDialog(frame, t("Couldn't save the backup: ") + ex.getMessage(), "fatyzzz Launcher", JOptionPane.WARNING_MESSAGE);
        }
    }

    private void restoreBackup() {
        if (busy) { // the lists read again under an install would lose track of it
            JOptionPane.showMessageDialog(frame, t("Wait until the launcher finishes what it is doing."), "fatyzzz Launcher", JOptionPane.INFORMATION_MESSAGE);
            return;
        }
        if (bitwigRunning() || patchbayRunning()) {
            JOptionPane.showMessageDialog(frame, t("Close Patchbay and Bitwig, then restore the backup."),
                "fatyzzz Launcher", JOptionPane.INFORMATION_MESSAGE);
            return;
        }
        FileDialog pick = new FileDialog(frame, t("Choose a settings backup"), FileDialog.LOAD);
        pick.setFilenameFilter((dir, n) -> n.toLowerCase(java.util.Locale.ROOT).endsWith(".zip"));
        if (Platform.WINDOWS) pick.setFile("*.zip");
        pick.setVisible(true);
        if (pick.getFile() == null) return;
        int answer = JOptionPane.showConfirmDialog(frame,
            t("Restoring replaces the current list of mods switched on, the chosen theme and the sources. Continue?"),
            "fatyzzz Launcher", JOptionPane.OK_CANCEL_OPTION, JOptionPane.QUESTION_MESSAGE);
        if (answer != JOptionPane.OK_OPTION) return;
        try {
            Backup.restore(Path.of(pick.getDirectory(), pick.getFile()), Devices.patchbaySettings(), Themes.components(), Sources.file());
            rebuild(); // the lists and sources are read again
            JOptionPane.showMessageDialog(frame, t("Backup restored."), "fatyzzz Launcher", JOptionPane.INFORMATION_MESSAGE);
        } catch (Exception ex) {
            JOptionPane.showMessageDialog(frame, t("Couldn't restore the backup: ") + ex.getMessage(), "fatyzzz Launcher", JOptionPane.WARNING_MESSAGE);
        }
    }

    /** A red count, as macOS marks updates. */
    private static final class Count extends JLabel {
        int value;
        Count() { setPreferredSize(new Dimension(24, 20)); setVisible(false); }
        void set(int n) {
            value = n;
            setVisible(n > 0);
            getAccessibleContext().setAccessibleName(n > 0 ? t("Updates: ") + n : null);
            repaint();
        }
        @Override protected void paintComponent(Graphics g) {
            Graphics2D g2 = (Graphics2D) g.create();
            g2.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
            g2.setRenderingHint(RenderingHints.KEY_TEXT_ANTIALIASING, RenderingHints.VALUE_TEXT_ANTIALIAS_ON);
            String n = String.valueOf(value);
            g2.setFont(Theme.bold(12f));
            FontMetrics fm = g2.getFontMetrics();
            int w = Math.max(20, fm.stringWidth(n) + 12), x = getWidth() - w, y = (getHeight() - 20) / 2;
            g2.setColor(Theme.BADGE);
            g2.fillRoundRect(x, y, w, 20, 20, 20);
            g2.setColor(Color.WHITE);
            g2.drawString(n, x + (w - fm.stringWidth(n)) / 2, y + (20 + fm.getAscent() - fm.getDescent()) / 2);
            g2.dispose();
        }
    }

    private final Count patchbayCount = new Count();
    /** "What's new" of the picked Patchbay version, from its release on GitHub, in its own card under the picker (the Settings part scrolls). */
    private final JPanel releaseNotes = new Theme.Column();
    private final JLabel notesHead = Theme.label(" ", Theme.bold(13f), Theme.TEXT);
    private final JPanel notesCard = section(notesHead, null, releaseNotes);
    private String notesShown;
    private final Map<String, String> notesByTag = new HashMap<>(); // a release's description by tag, fetched once (null: none)
    private final JLabel carryLabel = Theme.label(" ", Theme.text(13f), Theme.MUTED);

    /** Settings, first part: the Patchbay (BML) version to use, with its install and restore keys. */
    private JComponent patchbayPage() {
        JPanel col = new JPanel();
        col.setOpaque(false);
        col.setLayout(new BoxLayout(col, BoxLayout.Y_AXIS));

        // 1. versions: "Update available · 0.36.0-dev.14 → 0.36.0-dev.16" with a red count, then the picker
        JPanel v = new JPanel();
        v.setOpaque(false);
        v.setLayout(new BoxLayout(v, BoxLayout.Y_AXIS));
        versionBox.setPreferredSize(new Dimension(240, 32));
        versionBox.setFont(Theme.mono(12f));
        versionBox.getAccessibleContext().setAccessibleName(t("Patchbay version"));
        JPanel pick = Theme.row(10, Theme.label(t("Version"), Theme.text(13f), Theme.MUTED), versionBox, installButton, restoreButton, carryLabel);
        restoreButton.setToolTipText(t("Mods that came with this Patchbay version are missing. The button gets it again and adds only the missing ones; nothing is overwritten."));
        pick.setAlignmentX(Component.LEFT_ALIGNMENT);
        v.add(pick);
        bar.setPreferredSize(new Dimension(10, 4));
        bar.setMaximumSize(new Dimension(Integer.MAX_VALUE, 4));
        bar.setAlignmentX(Component.LEFT_ALIGNMENT);
        bar.setVisible(false);
        v.add(Box.createVerticalStrut(10));
        v.add(bar);
        v.add(Box.createVerticalStrut(4));
        statusLabel.setAlignmentX(Component.LEFT_ALIGNMENT);
        // the line under the picker takes room only while it says something
        statusLabel.setVisible(false);
        statusLabel.addPropertyChangeListener("text", e -> statusLabel.setVisible(!statusLabel.getText().isBlank()));
        v.add(statusLabel);
        // the mods that came with Patchbay (its frameworks) are kept out of the Mods list unless this is on
        Theme.Switch showBundled = new Theme.Switch("true".equals(String.valueOf(I18n.setting("showPatchbayMods"))),
            t("Show Patchbay's mods in My gear"), on -> {
                I18n.remember("showPatchbayMods", String.valueOf(on));
                modsPanel.patchbayChanged();
            });
        JPanel bundledRow = Theme.row(10, showBundled, Theme.label(t("Show Patchbay's mods in My gear"), Theme.text(13f), Theme.TEXT),
            Theme.label(t("frameworks that came with Patchbay; other mods need them"), Theme.text(12f), Theme.MUTED));
        bundledRow.setAlignmentX(Component.LEFT_ALIGNMENT);
        v.add(Box.createVerticalStrut(12));
        v.add(bundledRow);
        // which map Patchbay loads for the installed Bitwig, and a way to build one here from its jar
        mapButton.setToolTipText(t("Builds a Patchbay map from your Bitwig's own bitwig.jar, checks the mods with it and keeps it in Patchbay's maps folder. Takes about half a minute."));
        mapButton.setVisible(false);
        mapButton.addActionListener(e -> {
            String cur = currentVersion();
            if (cur != null && !busy && !mapping) getMap(folderOf(cur), true, null);
        });
        JPanel mapRow = Theme.row(10, Theme.label(t("Map"), Theme.text(13f), Theme.MUTED), mapLabel, mapButton);
        mapRow.setAlignmentX(Component.LEFT_ALIGNMENT);
        v.add(Box.createVerticalStrut(12));
        v.add(mapRow);
        latestLabel.setFont(Theme.text(13f));
        col.add(section(latestLabel, patchbayCount, v));

        installedLabel.setAlignmentX(Component.LEFT_ALIGNMENT);
        col.add(Box.createVerticalStrut(10));
        col.add(installedLabel);
        notesCard.setVisible(false);
        notesCard.setAlignmentX(Component.LEFT_ALIGNMENT);
        col.add(Box.createVerticalStrut(12));
        col.add(notesCard);
        return col;
    }

    /** The launcher's own settings, opened from the gear in the title bar: language, the settings backup, the data folder, and whose project this is. */
    private JComponent settingsPage() {
        Map<String, JPanel> parts = new LinkedHashMap<>();
        String[][] names = { { "patchbay", "Patchbay (BML)" }, { "general", t("General") }, { "appearance", t("Appearance") },
            { "github", t("Sources and GitHub") }, { "backup", t("Backup") }, { "advanced", t("Advanced") } };
        for (String[] n : names) {
            JPanel part = new JPanel();
            part.setOpaque(false);
            part.setLayout(new BoxLayout(part, BoxLayout.Y_AXIS));
            parts.put(n[0], part);
        }
        put(parts.get("patchbay"), patchbayPage());

        lightSwitch = new Theme.Switch(Theme.light(), t("Light appearance"), this::appearanceChosen);
        JPanel look = new JPanel(new BorderLayout(12, 0));
        look.setOpaque(false);
        look.add(Theme.wrapped(t("Light appearance. Off: the dark look in the style of Minimal Dark."), 420, Theme.MUTED, 13f), BorderLayout.CENTER);
        look.add(Theme.row(8, lightSwitch), BorderLayout.EAST);
        put(parts.get("appearance"), section(null, null, look));

        languageBox.addItem(t("System language"));
        for (String name : new String[] { "English", "Deutsch", "Français" }) languageBox.addItem(name);
        languageBox.setSelectedIndex(I18n.CODES.indexOf(I18n.choice()) + 1);
        languageBox.addActionListener(e -> languageChosen()); // only after the list is filled: filling it fires events
        languageBox.setPreferredSize(new Dimension(190, 32));
        languageBox.getAccessibleContext().setAccessibleName(t("Language"));
        JPanel language = Theme.row(10, Theme.label(t("Language"), Theme.text(13f), Theme.MUTED), languageBox);
        put(parts.get("general"), section(null, null, language));

        Path where = Platform.currentBitwig();
        bitwigPath = Theme.label(where != null ? where.toString() : t("Bitwig Studio wasn't found."), Theme.mono(12f), Theme.MUTED);
        JButton changeBitwig = Theme.button(t("Change Bitwig…"), "secondary");
        changeBitwig.addActionListener(e -> selectBitwig());
        JPanel bitwigRow = new JPanel(new BorderLayout(12, 0));
        bitwigRow.setOpaque(false);
        bitwigRow.add(Theme.row(10, Theme.label("Bitwig Studio", Theme.text(13f), Theme.MUTED), bitwigPath), BorderLayout.CENTER);
        bitwigRow.add(changeBitwig, BorderLayout.EAST);
        put(parts.get("general"), section(null, null, bitwigRow));

        put(parts.get("backup"), backupSection());

        JButton folder = Theme.button(t("Show the data folder"), "secondary");
        folder.addActionListener(e -> {
            try { Files.createDirectories(data()); } catch (Exception ignored) { }
            Platform.open(data().toString());
        });
        JPanel files = new JPanel(new BorderLayout(12, 0));
        files.setOpaque(false);
        files.add(Theme.wrapped(t("The launcher's data folder: the installed Patchbay versions, settings and logs."), 420, Theme.MUTED, 13f), BorderLayout.CENTER);
        JButton logs = Theme.button(t("Show the logs"), "secondary");
        logs.addActionListener(e -> {
            try { Files.createDirectories(data().resolve("logs")); } catch (Exception ignored) { }
            Platform.open(data().resolve("logs").toString());
        });
        files.add(Theme.row(8, dockButton, folder, logs), BorderLayout.EAST);
        put(parts.get("advanced"), section(null, null, files));

        JButton clear = Theme.button(t("Clear the GitHub memory"), "secondary");
        clear.addActionListener(e -> clearGitHubMemory(clear));
        JPanel memory = new JPanel(new BorderLayout(12, 0));
        memory.setOpaque(false);
        memory.add(Theme.wrapped(t("The launcher keeps the lists it got from GitHub to save requests. If it shows something its repository no longer has, clear this memory: everything is fetched again. Installed mods, devices and themes stay."),
            420, Theme.MUTED, 13f), BorderLayout.CENTER);
        memory.add(Theme.row(8, clear), BorderLayout.EAST);
        put(parts.get("github"), section(null, null, memory));

        JPasswordField tokenField = new JPasswordField(I18n.setting("githubToken") == null ? "" : I18n.setting("githubToken"));
        tokenField.setPreferredSize(new Dimension(260, 32));
        tokenField.getAccessibleContext().setAccessibleName(t("GitHub token (optional)"));
        JLabel tokenState = Theme.label(" ", Theme.text(12f), Theme.MUTED);
        Runnable tokenFrom = () -> new Thread(() -> {
            String from = Connection.tokenSource();
            String text = from == null ? t("No token: 60 requests an hour.")
                : (from.equals("settings") ? t("Using the token from this field")
                    : from.equals("environment") ? t("Using the token from GITHUB_TOKEN / GH_TOKEN")
                    : t("Using the token from the gh tool")) + t(": 5000 requests an hour.");
            SwingUtilities.invokeLater(() -> tokenState.setText(text));
        }, "token-source").start();
        JButton saveToken = Theme.button(t("Save"), "secondary");
        saveToken.addActionListener(e -> {
            I18n.remember("githubToken", new String(tokenField.getPassword()).strip());
            refreshNow();
            tokenFrom.run();
        });
        tokenField.addActionListener(e -> saveToken.doClick());
        tokenFrom.run();
        JPanel tokenText = new JPanel(new BorderLayout(0, 4));
        tokenText.setOpaque(false);
        tokenText.add(Theme.wrapped(t("GitHub token (optional). The lists of releases are read from GitHub's pages, which have no hourly limit; the few questions left for GitHub's API are limited to 60 an hour without a token. A token with no permissions at all is enough (github.com → Settings → Developer settings → Personal access tokens). Kept in the launcher's settings, sent only to api.github.com."),
            420, Theme.MUTED, 13f), BorderLayout.CENTER);
        tokenText.add(tokenState, BorderLayout.SOUTH);
        JPanel tokenRow = new JPanel(new BorderLayout(12, 0));
        tokenRow.setOpaque(false);
        tokenRow.add(tokenText, BorderLayout.CENTER);
        tokenRow.add(Theme.row(8, tokenField, saveToken), BorderLayout.EAST);
        put(parts.get("github"), section(null, null, tokenRow));

        JPanel about = new JPanel(new BorderLayout());
        about.setOpaque(false);
        about.add(Theme.wrapped(aboutText(), 620, Theme.MUTED, 13f), BorderLayout.CENTER);
        put(parts.get("advanced"), section(null, null, about));

        // the parts at the left, the chosen part's options beside them
        CardLayout shown = new CardLayout();
        JPanel right = new JPanel(shown);
        right.setOpaque(false);
        JPanel list = new JPanel();
        list.setOpaque(false);
        list.setLayout(new BoxLayout(list, BoxLayout.Y_AXIS));
        list.setBorder(new EmptyBorder(0, 0, 0, 18));
        settingsParts.clear();
        for (String[] n : names) {
            JPanel top = new Theme.Column();
            parts.get(n[0]).setAlignmentX(Component.LEFT_ALIGNMENT);
            top.add(parts.get(n[0]));
            JScrollPane scroll = new JScrollPane(top, ScrollPaneConstants.VERTICAL_SCROLLBAR_AS_NEEDED, ScrollPaneConstants.HORIZONTAL_SCROLLBAR_NEVER);
            scroll.setBorder(BorderFactory.createEmptyBorder());
            scroll.getViewport().setOpaque(false);
            scroll.setOpaque(false);
            scroll.getVerticalScrollBar().setUnitIncrement(16);
            right.add(scroll, n[0]);
            JButton b = Theme.button(n[1], "nav");
            b.setHorizontalAlignment(SwingConstants.LEFT);
            b.setAlignmentX(Component.LEFT_ALIGNMENT);
            b.setMaximumSize(new Dimension(200, 34));
            b.setPreferredSize(new Dimension(200, 34));
            b.addActionListener(e -> showPart(n[0]));
            settingsParts.put(n[0], b);
            list.add(b);
            list.add(Box.createVerticalStrut(4));
        }
        settingsCards = () -> shown.show(right, settingsPart);
        showPart(settingsParts.containsKey(settingsPart) ? settingsPart : "patchbay");
        JPanel both = new JPanel(new BorderLayout());
        both.setOpaque(false);
        both.add(list, BorderLayout.WEST);
        both.add(right, BorderLayout.CENTER);
        return Theme.page(t("Settings"), Theme.label("fatyzzz Launcher " + VERSION, Theme.mono(12f), Theme.MUTED), null, both, null, null);
    }

    /** The part of Settings shown now; kept while the window is rebuilt (language, appearance). */
    private static String settingsPart = System.getProperty("launcher.part", "patchbay");
    private final Map<String, JButton> settingsParts = new LinkedHashMap<>();
    private Runnable settingsCards = () -> { };

    private void showPart(String key) {
        settingsPart = key;
        settingsCards.run();
        for (Map.Entry<String, JButton> e : settingsParts.entrySet()) {
            e.getValue().putClientProperty("current", e.getKey().equals(key));
            e.getValue().repaint();
        }
        if (key.equals("patchbay")) refreshButtons(); // Restore Patchbay's mods shows when one was uninstalled in Mods
    }

    /** One more card in a part of Settings, a little under the one before. */
    private static void put(JPanel part, JComponent card) {
        if (part.getComponentCount() > 0) part.add(Box.createVerticalStrut(12));
        card.setAlignmentX(Component.LEFT_ALIGNMENT);
        part.add(card);
    }

    /** Deletes what the launcher kept from GitHub (lists, ETags, mod details) and fetches everything again. */
    private void clearGitHubMemory(JButton button) {
        if (!button.isEnabled()) return;
        try {
            Path cache = data().resolve("cache");
            if (Files.exists(cache)) deleteTree(cache);
        } catch (IOException ex) {
            JOptionPane.showMessageDialog(frame, String.valueOf(ex.getMessage()), "fatyzzz Launcher", JOptionPane.ERROR_MESSAGE);
            return;
        }
        sourcesPanel.refreshOnline(); // reads the sources again, then Patchbay, Mods, Devices and Themes
        String words = button.getText();
        button.setText(t("Cleared"));
        button.setEnabled(false); // a second click would only start the same refresh again
        javax.swing.Timer back = new javax.swing.Timer(2000, e -> { button.setText(words); button.setEnabled(true); });
        back.setRepeats(false);
        back.start();
    }

    /** The launcher's own GitHub page, where its problems are reported (not Patchbay's). */
    static final String PROJECT = "https://github.com/fatyzzz/fatyzzz-launcher";
    /** The launcher's channel on the Bitwig Discord server. */
    static final String DISCORD = "https://discord.com/channels/121395249003233280/1571878415781466153";

    /** Who makes the launcher and where to report problems with it, so they don't go to Patchbay's authors. */
    /** Who makes the launcher and where to report its problems: shown on hovering them in the Help menu. */
    static String aboutText() {
        return t("fatyzzz Launcher is fatyzzz's fork of Patchbay Launcher, an unofficial project by Marius R. It is not part of Patchbay: report problems on its GitHub page (fatyzzz/fatyzzz-launcher), not to the authors of Patchbay.");
    }

    /** "Report a problem" and "Project page", for the Help menu; hovering either explains whose project this is. */
    private JComponent[] aboutButtons() {
        String tip = "<html><div style='width:300px'>" + aboutText() + "</div></html>";
        JButton report = Theme.button(t("Report a problem"), "secondary");
        report.addActionListener(e -> reportProblem());
        JButton page = Theme.button(t("Project page"), "secondary");
        page.addActionListener(e -> browse(PROJECT));
        for (JButton b : new JButton[] { report, page }) {
            b.putClientProperty("small", true);
            b.setFont(Theme.text(12f));
            b.setToolTipText(tip);
        }
        report.setIcon(new BugIcon());
        report.setIconTextGap(6);
        page.setIcon(suppliedIcon("github.png", new CodeIcon()));
        page.setIconTextGap(6);
        report.getAccessibleContext().setAccessibleDescription(aboutText());
        return new JComponent[] { report, page };
    }

    /**
     * Opens a new issue on GitHub with the system information already in it, so the user only writes what
     * happened; they see all of it before sending. Worked out off the window, since finding Bitwig can take a moment.
     */
    private static void reportProblem() {
        new Thread(() -> {
            String body = "**What happened**\n\n\n**What should have happened**\n\n\n**System information**\n```\n" + SystemInfo.text() + "\n```\n";
            browse(PROJECT + "/issues/new?body=" + java.net.URLEncoder.encode(body, StandardCharsets.UTF_8).replace("+", "%20"));
        }, "report").start();
    }

    private static void browse(String url) {
        Platform.open(url);
    }

    private void show() {
        dockButton.addActionListener(e -> addToDockClicked());
        dockButton.setVisible(false);
        new Thread(() -> {
            Platform.refreshIcon(VERSION);
            boolean offer = (Platform.pinBlocked() == null || (Platform.MAC && Platform.appBundle() != null)) && !Platform.pinned();
            SwingUtilities.invokeLater(() -> dockButton.setVisible(offer));
        }, "dock-check").start();
        installButton.addActionListener(e -> installSelected());
        restoreButton.addActionListener(e -> restoreBundled());
        startButton.addActionListener(e -> start());
        versionBox.addActionListener(e -> refreshButtons());

        content.setBackground(Theme.WELL);
        content.add(libraryPage(), "library");
        content.add(sourcesPanel, "sources");
        content.add(settingsPage(), "settings");
        content.add(Guide.page(), "guide");
        content.add(launcherPage, "launcher");
        fillLauncherPage();
        JPanel root = Theme.rack() ? new Theme.Faceplate(new BorderLayout()) : new JPanel(new BorderLayout());
        root.setBackground(Theme.WELL);
        JComponent top = topBar();
        JPanel head = new JPanel(new BorderLayout());
        head.setOpaque(false);
        head.add(top, BorderLayout.CENTER);
        topLine.setIndeterminate(true);
        topLine.setPreferredSize(new Dimension(10, 3));
        topLine.setVisible(false);
        JPanel lineRoom = new JPanel(new BorderLayout()); // its room stays when it goes, so the pages don't jump
        lineRoom.setOpaque(false);
        lineRoom.setPreferredSize(new Dimension(10, 3));
        lineRoom.add(topLine);
        head.add(lineRoom, BorderLayout.SOUTH);
        root.add(head, BorderLayout.NORTH);
        root.add(content, BorderLayout.CENTER);
        if (Theme.rack()) { // the window as a rack unit: an ear down each side
            JPanel unit = new JPanel(new BorderLayout());
            unit.add(new Theme.Ear(true), BorderLayout.WEST);
            unit.add(root, BorderLayout.CENTER);
            unit.add(new Theme.Ear(false), BorderLayout.EAST);
            root = unit;
            top.setOpaque(false); // the top bar on the faceplate too
            Theme.seeThrough(root);
        }
        frame.setContentPane(root);
        if (Platform.MAC) { // our top bar instead of the system's grey title strip
            frame.getRootPane().putClientProperty("apple.awt.fullWindowContent", true);
            frame.getRootPane().putClientProperty("apple.awt.transparentTitleBar", true);
            frame.getRootPane().putClientProperty("apple.awt.windowTitleVisible", false);
        }
        if (!Platform.MAC) { // Windows and Linux pick the size they need; a Mac's Dock shows the app's own icon
            List<Image> icons = new ArrayList<>();
            for (int s : new int[] {16, 32, 64, 128, 256}) {
                java.net.URL iconUrl = PatchbayLauncher.class.getResource("/icon-" + s + ".png");
                if (iconUrl != null) icons.add(new ImageIcon(iconUrl).getImage());
            }
            frame.setIconImages(icons);
        }
        frame.setDefaultCloseOperation(WindowConstants.EXIT_ON_CLOSE);
        frame.setMinimumSize(new Dimension(980, 640));
        if (keptBounds != null) {
            frame.setBounds(keptBounds);
            normalBounds = keptBounds; // the listener below comes later: a window shown maximized would keep no normal size
            if (keptState != Frame.NORMAL) frame.setExtendedState(keptState);
        } else if (savedWindow() != null) {
            frame.setBounds(savedWindow());
            normalBounds = frame.getBounds();
            if ("max".equals(I18n.setting("windowState"))) frame.setExtendedState(Frame.MAXIMIZED_BOTH);
        } else {
            frame.setSize(startSize());
            frame.setLocationRelativeTo(null);
        }
        frame.addWindowListener(new java.awt.event.WindowAdapter() {
            @Override public void windowClosing(java.awt.event.WindowEvent e) { saveWindow(); }
            @Override public void windowActivated(java.awt.event.WindowEvent e) { lookForBitwig(); if (!busy) showMap(); } // showMap: a Bitwig updated meanwhile may need a map
        });
        if (Desktop.isDesktopSupported() && Desktop.getDesktop().isSupported(Desktop.Action.APP_QUIT_HANDLER)) // Cmd+Q closes no window
            Desktop.getDesktop().setQuitHandler((e, quit) -> { saveWindow(); quit.performQuit(); });
        frame.addComponentListener(new java.awt.event.ComponentAdapter() {
            private void note() { if (frame.getExtendedState() == Frame.NORMAL) normalBounds = frame.getBounds(); }
            @Override public void componentMoved(java.awt.event.ComponentEvent e) { note(); }
            @Override public void componentResized(java.awt.event.ComponentEvent e) { note(); }
        });
        refreshLocal();
        String tab = keptTab != null ? keptTab : System.getProperty("launcher.tab", currentVersion() == null ? "patchbay" : "gear");
        String base = tab.split(":")[0]; // browse:devices opens Browse on Devices
        select(nav.containsKey(base) || List.of("settings", "guide", "mods", "devices", "themes").contains(base) ? tab : "patchbay");
        frame.setVisible(true);
        WindowsTitleBar.paint(frame, !Theme.lightChosen(), Theme.TITLE, Theme.TEXT, Theme.LINE); // Windows: no white frame around the launcher
        prepareSoon(); // Bitwig may have been updated since the last preparation
        new Thread(() -> {
            Platform.keepBitwigJar();
            if (Platform.currentBitwig() == null && System.getProperty("launcher.bitwig") == null) SwingUtilities.invokeLater(this::askForBitwig);
        }, "keep-bitwig-jar").start();
        if (TALL_TITLE) {
            try { Class.forName("MacTitleBar").getDeclaredMethod("apply", String.class).invoke(null, frame.getTitle()); }
            catch (ReflectiveOperationException | LinkageError none) { /* the window buttons stay at the top */ }
        }
        // the first tab would take the keyboard focus and look selected; the page takes it instead
        content.setFocusable(true);
        content.requestFocusInWindow();
        if (releases.isEmpty()) checkReleases(); // a rebuilt window has the list already: no new questions to GitHub
        else showReleases();
        SwingUtilities.invokeLater(this::reportFailedUpdate);
        if (launcherLatest == null) checkLauncher();
        else { launcherChecked(launcherLatest); sourcesPanel.loadOnline(); }
        modsPanel.reload();
        showPending();
    }

    private void addToDockClicked() {
        String blocked = Platform.pinBlocked();
        if (blocked != null) {
            if (!blocked.isEmpty())
                JOptionPane.showMessageDialog(frame, blocked, "fatyzzz Launcher", JOptionPane.INFORMATION_MESSAGE);
            return;
        }
        try {
            if (!Platform.pinned()) Platform.pin();
            dockButton.setVisible(false);
            statusLabel.setText(Platform.pinnedMessage());
        } catch (IOException | InterruptedException ex) {
            JOptionPane.showMessageDialog(frame, Platform.pinFailedMessage(), "fatyzzz Launcher", JOptionPane.WARNING_MESSAGE);
        }
    }

    /** After the first install: asks once whether the launcher should go in the Dock (macOS) or the Start menu (Windows). */
    private void offerDock() {
        if (Platform.pinBlocked() != null || "true".equals(I18n.setting("dockAsked")) || Platform.pinned()) return;
        I18n.remember("dockAsked", "true");
        int answer = JOptionPane.showConfirmDialog(frame, Platform.pinQuestion(),
            "fatyzzz Launcher", JOptionPane.YES_NO_OPTION, JOptionPane.QUESTION_MESSAGE);
        if (answer == JOptionPane.YES_OPTION) addToDockClicked();
    }

    /** Saves the pick and rebuilds the window in the new language. */
    private void languageChosen() {
        int i = languageBox.getSelectedIndex();
        String code = i <= 0 ? I18n.AUTO : I18n.CODES.get(i - 1);
        if (busy || code.equals(I18n.choice())) return;
        try {
            I18n.choose(code);
        } catch (IOException ex) {
            JOptionPane.showMessageDialog(frame, String.valueOf(ex.getMessage()), "fatyzzz Launcher", JOptionPane.ERROR_MESSAGE);
            return;
        }
        rebuild();
    }

    private void refreshLocal() {
        String cur = currentVersion();
        installedLabel.setText((cur == null
            ? t("Patchbay isn't installed yet.")
            : t("Installed version: ") + cur)
            + " · " + t("Source: ") + Sources.patchbay().repo());
        activeText = cur == null ? "" : "BML " + cur;
        showActive();
        refreshButtons();
        showMap();
    }

    private void refreshButtons() {
        topLine.setVisible(mapping || mapCheck);
        String cur = currentVersion();
        String sel = (String) versionBox.getSelectedItem();
        startButton.setEnabled(!busy && !mapping && cur != null); // Start needs the map being got
        mapButton.setEnabled(!busy && !mapping && cur != null);
        startMore.setEnabled(!busy && !mapping && cur != null);
        if (lightSwitch != null) lightSwitch.setEnabled(!busy); // a refused switch would slide over and disagree with the colours
        installButton.setEnabled(!busy && sel != null && !sel.equals(cur));
        restoreButton.setVisible(cur != null && !missingBundled(folderOf(cur)).isEmpty());
        restoreButton.setEnabled(!busy);
        versionBox.setEnabled(!busy && versionBox.getItemCount() > 0);
        languageBox.setEnabled(!busy);
        if (sel == null || cur == null) installButton.setText(t("Install"));
        else if (sel.equals(cur)) installButton.setText(t("Installed"));
        else if (compareVersions(sel, cur) > 0) installButton.setText(t("Update"));
        else installButton.setText(t("Switch to this version"));
        showReleaseNotes(sel);
    }

    /** The picked version's "What's new" under the picker; nothing when its release says nothing. */
    private void showReleaseNotes(String version) {
        if (java.util.Objects.equals(version, notesShown)) return;
        notesShown = version;
        releaseNotes.removeAll();
        Release r = releases.stream().filter(x -> x.version().equals(version)).findFirst().orElse(null);
        String body = r == null ? null : r.notes() != null ? r.notes() : notesByTag.get(r.tag());
        if (r != null && body == null && !notesByTag.containsKey(r.tag())) { // the release pages have no description: one API question for it
            String repo = Sources.patchbay().repo(), tag = r.tag();
            new Thread(() -> {
                String got = null;
                try { got = Mods.Json.text(Mods.Json.object(Mods.Json.parse(httpText("https://api.github.com/repos/" + repo + "/releases/tags/" + tag))), "body"); }
                catch (IOException | RuntimeException none) { /* no notes this time */ }
                String text = got;
                SwingUtilities.invokeLater(() -> {
                    notesByTag.put(tag, text);
                    if (java.util.Objects.equals(version, notesShown)) { notesShown = null; showReleaseNotes(version); }
                });
            }, "patchbay-notes").start();
        }
        JComponent notes = body == null ? null : Theme.releaseNotes(body);
        if (notes != null) {
            notesHead.setText(t("What's new in ") + version);
            releaseNotes.add(notes);
        }
        notesCard.setVisible(notes != null);
        notesCard.revalidate();
        notesCard.repaint();
    }

    private void setBusy(boolean b, String status) {
        busy = b;
        statusLabel.setText(status == null || status.isEmpty() ? " " : status);
        bar.setIndeterminate(!b && (checking || mapping));
        bar.setVisible(b || checking || mapping);
        if (!b) bar.setValue(0);
        refreshButtons();
    }

    /** The release check is over; its words go in the status line unless other work holds it. */
    private void checkDone(String status) {
        checking = false;
        if (!busy) setBusy(false, status);
    }

    private void checkReleases() {
        checking = true;
        if (!busy) setBusy(false, t("Checking for updates…"));
        new Thread(() -> {
            try {
                List<Release> list = fetchReleases();
                SwingUtilities.invokeLater(() -> releasesLoaded(list));
            } catch (IOException ex) {
                SwingUtilities.invokeLater(() -> {
                    latestLabel.setText(t("Couldn't check for updates."));
                    versionBox.removeAllItems();
                    for (String v : installedVersions()) versionBox.addItem(v);
                    checkDone(ex.getMessage());
                });
            }
        }, "releases").start();
    }

    private void releasesLoaded(List<Release> list) {
        releases = list;
        showReleases();
        String newest = list.get(0).version(), cur = currentVersion();
        if (showUpdate() && cur != null)
            notifyUser(t("A new Patchbay version is available: ") + newest);
        checkDone("");
        String ours = bmlToOffer(list, cur, I18n.setting("bmlDeclined"));
        if (ours != null && DEMO == null) SwingUtilities.invokeLater(() -> askOurBml(ours));
    }

    /** The fetched releases in the picker, the newest chosen. */
    private void showReleases() {
        refreshLocal();
        versionBox.removeAllItems();
        for (Release r : releases) versionBox.addItem(r.version());
        versionBox.setSelectedItem(releases.get(0).version());
        refreshButtons();
    }

    /** Our Patchbay builds carry -fz.N in their version, as 0.36.0-dev.17-fz.1. */
    static boolean ourBuild(String version) { return version != null && version.matches(".*-fz\\.\\d+.*"); }

    /** Our newest build when none of ours is active or a newer one is out, unless Not now was said to that one; else null. */
    static String bmlToOffer(List<Release> list, String cur, String declined) {
        String fz = list.stream().map(Release::version).filter(PatchbayLauncher::ourBuild).findFirst().orElse(null);
        if (fz == null || fz.equals(cur) || fz.equals(declined)) return null;
        return cur == null || !ourBuild(cur) || compareVersions(fz, cur) > 0 ? fz : null;
    }

    /** Install our build (made active) or Not now, which is remembered for this version only. */
    void askOurBml(String version) {
        if (busy) return;
        Object[] keys = { t("Install"), t("Not now") };
        int pick = JOptionPane.showOptionDialog(frame, Theme.message(t("Install fatyzzz BML %s?").replace("%s", version) + "\n\n"
            + t("Faster mod preparation, our fixes.")), APP_NAME, JOptionPane.DEFAULT_OPTION, JOptionPane.PLAIN_MESSAGE, null, keys, keys[0]);
        if (pick != 0) { I18n.remember("bmlDeclined", version); return; }
        versionBox.setSelectedItem(version);
        installSelected();
    }

    /** Gets the Patchbay in use again and puts back the mods it came with that were uninstalled, switched on. */
    private void restoreBundled() {
        String cur = currentVersion();
        if (cur == null) return;
        if (bitwigRunning() || patchbayRunning()) {
            JOptionPane.showMessageDialog(frame,
                t("Quit Bitwig Studio and the Patchbay window, then try again."),
                "fatyzzz Launcher", JOptionPane.WARNING_MESSAGE);
            return;
        }
        Release release = releases.stream().filter(r -> r.version().equals(cur)).findFirst().orElse(null);
        if (release == null) {
            JOptionPane.showMessageDialog(frame, t("Couldn't find version ") + cur
                + t(" on GitHub. Check the connection and click Refresh."),
                "fatyzzz Launcher", JOptionPane.WARNING_MESSAGE);
            return;
        }
        setBusy(true, "");
        new Thread(() -> {
            Path zip = data().resolve("downloads").resolve("BML-" + cur + "-" + Platform.suffix() + ".zip");
            Path tmp = null;
            try {
                download(release.url(), zip, (done, total) -> SwingUtilities.invokeLater(() -> {
                    if (total > 0) bar.setValue((int) (done * 1000 / total));
                    else bar.setIndeterminate(true);
                    statusLabel.setText(t("Downloading ") + cur + ": " + done / 1_000_000 + " MB"
                        + (total > 0 ? " / " + total / 1_000_000 + " MB" : ""));
                }));
                SwingUtilities.invokeLater(() -> bar.setIndeterminate(true));
                tmp = Files.createTempDirectory(installs(), ".restore-");
                Platform.unzip(zip, tmp);
                Path fresh = null;
                try (Stream<Path> s = Files.list(tmp)) {
                    for (Path p : s.toList()) if (Files.isDirectory(p.resolve("mods"))) fresh = p;
                }
                if (fresh == null) throw new IOException(t("The archive has no mods folder."));
                List<String> copied = copyMissingBundled(fresh, folderOf(cur));
                for (String id : copied) Mods.setEnabled(id, true);
                SwingUtilities.invokeLater(() -> {
                    setBusy(false, t("Patchbay's mods restored: ") + copied.size());
                    modsPanel.patchbayChanged();
                    themesPanel.patchbayChanged();
                });
            } catch (Exception ex) {
                SwingUtilities.invokeLater(() -> {
                    setBusy(false, "");
                    JOptionPane.showMessageDialog(frame, String.valueOf(ex.getMessage()), "fatyzzz Launcher", JOptionPane.ERROR_MESSAGE);
                });
            } finally {
                try {
                    if (tmp != null) deleteTree(tmp);
                    Files.deleteIfExists(zip);
                } catch (IOException ignored) {
                    // left in the launcher's folder; the next install or restore replaces it
                }
            }
        }, "restore").start();
    }

    private void installSelected() {
        String sel = (String) versionBox.getSelectedItem();
        if (sel == null) return;
        if (bitwigRunning() || patchbayRunning()) {
            JOptionPane.showMessageDialog(frame,
                t("Quit Bitwig Studio and the Patchbay window, then try again."),
                "fatyzzz Launcher", JOptionPane.WARNING_MESSAGE);
            return;
        }
        Release release = releases.stream().filter(r -> r.version().equals(sel)).findFirst().orElse(null);
        boolean alreadyUnpacked = Files.isRegularFile(folderOf(sel).resolve(Platform.startScript()));
        if (release == null && !alreadyUnpacked) return;
        setBusy(true, "");
        new Thread(() -> {
            try {
                Path zip = data().resolve("downloads").resolve("BML-" + sel + "-" + Platform.suffix() + ".zip");
                if (!alreadyUnpacked) {
                    download(release.url(), zip, (done, total) -> SwingUtilities.invokeLater(() -> {
                        if (total > 0) bar.setValue((int) (done * 1000 / total));
                        else bar.setIndeterminate(true);
                        statusLabel.setText(t("Downloading ") + sel + ": " + done / 1_000_000 + " MB"
                            + (total > 0 ? " / " + total / 1_000_000 + " MB" : ""));
                    }));
                }
                SwingUtilities.invokeLater(() -> bar.setIndeterminate(true));
                installZip(zip, sel, s -> SwingUtilities.invokeLater(() -> statusLabel.setText(s)));
                Files.deleteIfExists(zip);
                SwingUtilities.invokeLater(() -> {
                    setBusy(false, t("Done. Active version: ") + sel);
                    refreshLocal();
                    releasesLoadedKeepStatus();
                    modsPanel.patchbayChanged();
                    themesPanel.patchbayChanged();
                    offerDock();
                });
            } catch (Exception ex) {
                SwingUtilities.invokeLater(() -> {
                    setBusy(false, "");
                    refreshLocal();
                    JOptionPane.showMessageDialog(frame, String.valueOf(ex.getMessage()), "fatyzzz Launcher", JOptionPane.ERROR_MESSAGE);
                });
            }
        }, "install").start();
    }

    /** After an install: the head again and, when a newer version still waits, the picker on it, so its Update key is there. */
    private void releasesLoadedKeepStatus() {
        if (!releases.isEmpty() && showUpdate()) versionBox.setSelectedItem(releases.get(0).version());
    }

    /** The head of the versions part, the red count beside it and on Settings → Patchbay (BML); true when an update is waiting. */
    private boolean showUpdate() {
        String newest = releases.get(0).version(), cur = currentVersion();
        boolean update = cur != null && compareVersions(newest, cur) > 0;
        if (cur == null) latestLabel.setText(t("Latest version: ") + newest);
        else if (update) latestLabel.setText("<html>" + Theme.UpdateBar.title(1) + " <font color='" + Theme.hex(Theme.MUTED) + "'>· " + cur + " → " + newest + "</font></html>");
        else latestLabel.setText(t("You have the latest version."));
        patchbayCount.set(update ? 1 : 0);
        carryLabel.setText(update ? t("Mods and themes move to the new version.") : " ");
        patchbayUpdate = update;
        patchbayTabBadge();
        return update;
    }

    private boolean patchbayUpdate;

    /** A new Patchbay shows as a red count on Settings and in the active version at the top right, which opens Settings at Patchbay. */
    private void patchbayTabBadge() {
        settingsButton.putClientProperty("badge", patchbayUpdate ? 1 : 0);
        settingsButton.revalidate();
        settingsButton.repaint();
        showActive();
    }

    // ---------- the launcher's own window: version and updates, what's new, system information ----------

    /** The newest launcher release on GitHub (this version or a newer one); null until checked or when GitHub can't be reached. */
    private SelfUpdate.Release launcherLatest;
    /** "New version 0.9.6" beside the launcher's version in the top bar: shown only while a newer launcher is out; a click opens the launcher's window. */
    private final JLabel launcherLink = new JLabel();
    {
        launcherLink.setIcon(new DownloadIcon());
        launcherLink.setIconTextGap(5);
        launcherLink.setFont(Theme.text(11f));
        launcherLink.setForeground(Theme.ACCENT);
        launcherLink.setCursor(Cursor.getPredefinedCursor(Cursor.HAND_CURSOR));
        launcherLink.setToolTipText(t("What's new, and updating the launcher"));
        Theme.onClick(launcherLink, e -> showLauncherPage());
        launcherLink.setVisible(false);
    }

    private void checkLauncher() {
        new Thread(() -> {
            try {
                SelfUpdate.Release r = SelfUpdate.latest();
                SwingUtilities.invokeLater(() -> launcherChecked(r));
            } catch (IOException | RuntimeException ignored) {
                // no network or GitHub busy: no launcher update shown, nothing else changes
            }
        }, "launcher-update").start();
        sourcesPanel.loadOnline();
    }

    private void launcherChecked(SelfUpdate.Release r) {
        launcherLatest = r;
        fillLauncherPage();
        if (!SelfUpdate.newer(r)) return;
        launcherLink.setText(t("New version ") + r.version());
        launcherLink.getAccessibleContext().setAccessibleName(t("New fatyzzz Launcher version: ") + r.version());
        launcherLink.setVisible(true);
        launcherLink.getParent().revalidate();
        if (!r.version().equals(I18n.setting("launcherNotified"))) {
            I18n.remember("launcherNotified", r.version());
            notifyUser(t("A new fatyzzz Launcher version is available: ") + r.version());
        }
    }

    /** The launcher's own page, opened from its name and version in the top bar (and from "New version"). */
    private final JPanel launcherPage = new JPanel(new BorderLayout());
    /** The update under way: the page is not rebuilt while it runs, so its progress stays on screen. */
    private boolean launcherUpdating;

    private void showLauncherPage() {
        select("launcher");
        fillLauncherPage();
    }

    /**
     * This version and whether a newer one is out, with Update and the release page; what's new; the
     * system information for a report, with Copy. Rebuilt when the release arrives and each time it is
     * opened (the system information).
     */
    private void fillLauncherPage() {
        if (launcherUpdating) return;
        SelfUpdate.Release r = launcherLatest;
        boolean newer = SelfUpdate.newer(r);
        JLabel state = newer ? Theme.label(VERSION + " · " + t("a new version is available: ") + r.version(), Theme.mono(12f), Theme.ACCENT)
            : Theme.label(VERSION + " · " + (r != null ? t("you have the newest version")
                : t("couldn't check for a new version")), Theme.mono(12f), Theme.MUTED);

        JButton page = Theme.button(t("Release page"), "secondary");
        page.addActionListener(e -> browse(r != null && r.page() != null ? r.page() : PROJECT + "/releases"));
        JComponent actions = Theme.row(8, page);
        JLabel status = Theme.label(" ", Theme.text(12f), Theme.MUTED);
        if (newer) {
            JButton update = Theme.button(t("Update"), "primary");
            update.addActionListener(e -> updateLauncher(r, status, update));
            actions = Theme.row(8, page, update);
            status.setText(t("The launcher closes for a moment and starts again. Patchbay, mods and settings stay as they are."));
        }

        JPanel notes = new JPanel(new BorderLayout());
        notes.setOpaque(false);
        notes.add(whatsNew(r != null && (newer || r.version().equals(VERSION)) ? r.notes() : null), BorderLayout.CENTER);
        JPanel left = section(Theme.label(t("What's new in ") + (newer ? r.version() : VERSION), Theme.bold(13f), Theme.TEXT), null, notes);

        JTextArea info = new JTextArea("…");
        info.setFont(Theme.mono(11f));
        info.setEditable(false);
        info.setOpaque(false);
        info.setForeground(Theme.TEXT);
        info.setLineWrap(true);
        info.setWrapStyleWord(true);
        JButton copy = Theme.button(t("Copy"), "secondary");
        copy.setEnabled(false);
        copy.addActionListener(e -> {
            Toolkit.getDefaultToolkit().getSystemClipboard().setContents(new java.awt.datatransfer.StringSelection(info.getText()), null);
            copy.setText(t("Copied"));
        });
        new Thread(() -> {
            String text = SystemInfo.text();
            SwingUtilities.invokeLater(() -> { info.setText(text); copy.setEnabled(true); });
        }, "system-info").start();
        JPanel infoBody = new JPanel(new BorderLayout(0, 8));
        infoBody.setOpaque(false);
        infoBody.add(info, BorderLayout.CENTER);
        infoBody.add(Theme.wrapped(t("Paste this into a problem report. Versions and names only, nothing personal."), 380, Theme.MUTED, 12f), BorderLayout.SOUTH);

        JPanel right = new JPanel();
        right.setOpaque(false);
        right.setLayout(new BoxLayout(right, BoxLayout.Y_AXIS));
        right.add(section(Theme.label(t("System information"), Theme.bold(13f), Theme.TEXT), copy, infoBody));
        JPanel rightTop = new JPanel(new BorderLayout());
        rightTop.setOpaque(false);
        rightTop.add(right, BorderLayout.NORTH);

        JPanel body = new JPanel(new GridLayout(1, 2, 12, 0));
        body.setOpaque(false);
        body.add(left);
        body.add(rightTop);
        launcherPage.removeAll();
        launcherPage.add(Theme.page("fatyzzz Launcher", state, actions, body, status, null), BorderLayout.CENTER);
        launcherPage.revalidate();
        launcherPage.repaint();
    }

    /** Says once, after a restart, that the last self-update could not put the new copy in place, and where to get it by hand. */
    private void reportFailedUpdate() {
        String why = SelfUpdate.takeFailure();
        if (why == null) return;
        Object[] choice = { t("Release page"), "OK" };
        int pick = JOptionPane.showOptionDialog(frame, Theme.message(
            t("The new launcher version couldn't be put in place, so this one is still running (")
            + VERSION + t("). Get the new version from the release page and replace the launcher's folder with it; settings, Patchbay and mods stay.")
            + "\n\n" + t("Details: ") + why),
            "fatyzzz Launcher", JOptionPane.DEFAULT_OPTION, JOptionPane.WARNING_MESSAGE, null, choice, choice[0]);
        if (pick == 0) Platform.open(PROJECT + "/releases/latest");
    }

    /** This version's part of the CHANGELOG built into the launcher, or null: what's new before the release is out or without internet. */
    private static String bundledNotes() {
        try (InputStream in = PatchbayLauncher.class.getResourceAsStream("/CHANGELOG.md")) {
            if (in == null) return null;
            String text = new String(in.readAllBytes(), StandardCharsets.UTF_8);
            int from = text.indexOf("\n## " + VERSION + "\n");
            if (from < 0) return null;
            from = text.indexOf('\n', from + 1) + 1;
            int to = text.indexOf("\n## ", from);
            return text.substring(from, to < 0 ? text.length() : to);
        } catch (IOException e) {
            return null;
        }
    }

    /** The release's "What's new" section, the built-in CHANGELOG's when there is no release, or a line pointing to the release page. */
    private static JComponent whatsNew(String releaseNotes) {
        String notes = SelfUpdate.whatsNewHtml(releaseNotes != null ? releaseNotes : bundledNotes());
        JEditorPane text = new JEditorPane("text/html", "<html><body style='font-family:" + Theme.text(13f).getFamily() + "; font-size:13pt; color:"
            + Theme.hex(Theme.TEXT) + ";'>" + (notes != null ? notes : "<p>" + t("The changes are described on the release page.") + "</p>")
            + "</body></html>");
        text.putClientProperty(JEditorPane.HONOR_DISPLAY_PROPERTIES, Boolean.TRUE);
        text.setFont(Theme.text(13f));
        text.setEditable(false);
        text.setOpaque(false);
        text.setCaretPosition(0);
        JScrollPane scroll = new JScrollPane(text, ScrollPaneConstants.VERTICAL_SCROLLBAR_AS_NEEDED, ScrollPaneConstants.HORIZONTAL_SCROLLBAR_NEVER);
        scroll.setBorder(BorderFactory.createEmptyBorder());
        scroll.setOpaque(false);
        scroll.getViewport().setOpaque(false);
        scroll.getVerticalScrollBar().setUnitIncrement(16);
        return scroll;
    }

    /** Downloads the new launcher, then quits; a script swaps it in and starts it again. A copy that can't update itself opens the release page. */
    private void updateLauncher(SelfUpdate.Release r, JLabel status, JButton update) {
        if (busy) { status.setText(t("Wait until the launcher finishes what it is doing.")); return; } // the restart would cut it off
        Path root = SelfUpdate.installRoot();
        if (root == null) {
            status.setText(t("This copy can't update itself: get the new version from the release page."));
            browse(r.page() != null ? r.page() : PROJECT + "/releases");
            return;
        }
        launcherUpdating = true;
        update.setEnabled(false);
        new Thread(() -> {
            try {
                SelfUpdate.prepare(r, root, line -> SwingUtilities.invokeLater(() -> status.setText(line)));
                SwingUtilities.invokeLater(() -> {
                    status.setText(t("Starting the new version…"));
                    javax.swing.Timer quit = new javax.swing.Timer(600, e -> System.exit(0));
                    quit.setRepeats(false);
                    quit.start();
                });
            } catch (Exception ex) {
                SwingUtilities.invokeLater(() -> {
                    launcherUpdating = false;
                    update.setEnabled(true);
                    status.setText(" ");
                    JOptionPane.showMessageDialog(frame, String.valueOf(ex.getMessage()), "fatyzzz Launcher", JOptionPane.ERROR_MESSAGE);
                });
            }
        }, "launcher-self-update").start();
    }

    private void start() {
        if (patchbayRunning()) {
            error(t("Patchbay is open: close it first, it holds the mod list."));
            return;
        }
        setBusy(true, t("Checking the Bitwig version…"));
        new Thread(() -> {
            if (Platform.currentBitwig() == null) {
                SwingUtilities.invokeLater(() -> { setBusy(false, ""); if (askForBitwig()) start(); });
                return;
            }
            String bitwig = Platform.bitwigVersion(), cur = currentVersion();
            Path root = cur == null ? null : folderOf(cur);
            List<String> covered = Compat.versions(root, Platform.suffix());
            Compat.JarId jar = Compat.installed();
            boolean unsupported = bitwig != null && !covered.isEmpty() && Compat.forInstalled(root, bitwig) == null;
            boolean running = bitwigRunning();
            SwingUtilities.invokeLater(() -> {
                setBusy(false, "");
                showMap();
                if (unsupported) {
                    int pick = startAnyway(jar != null ? jar.version() : bitwig, cur, covered, jar != null);
                    if (pick == 0 && jar != null) { getMap(root, false, this::start); return; }
                    if (pick != 1) return;
                }
                if (running && JOptionPane.showConfirmDialog(frame,
                        t("Bitwig is running. Quit it (it asks to save) and start it again with the mods?"),
                        APP_NAME, JOptionPane.OK_CANCEL_OPTION) != JOptionPane.OK_OPTION) return;
                launch(root, running);
            });
        }, "bitwig-check").start();
    }

    /**
     * Patchbay has no map for the installed Bitwig, so it would stop with "exit code 1": says so in words,
     * with the Bitwig versions this Patchbay covers. 0: get a map (ours, else built here), 1: start all the same, else cancel.
     */
    private int startAnyway(String bitwig, String patchbay, List<String> covered, boolean canMap) {
        String list = covered.size() <= 6 ? String.join(", ", covered) : String.join(", ", covered.subList(0, 5)) + " … " + covered.get(covered.size() - 1);
        String message = "<html><body style='width:420px'><p><b>Patchbay " + patchbay + t(" doesn't support your Bitwig ") + bitwig + ".</b></p><br>"
            + "<p>" + t("Supported Bitwig versions (") + Compat.platformName(Platform.suffix()) + "): " + list + "</p><br><p>"
            + t("Without a map Patchbay won't start (it stops with \"exit code 1\"). The launcher can get a map made by automap: ours if we have one for your Bitwig, else it builds one here from your Bitwig in about half a minute. Every name a mod uses is checked and unsure ones are left out, so such a mod shows as unavailable instead of loading the wrong code.")
            + "</p></body></html>";
        String cancel = t("Cancel"), anyway = t("Start anyway"), map = t("Get a map");
        String[] options = canMap ? new String[] { map, anyway, cancel } : new String[] { anyway, cancel };
        int pick = JOptionPane.showOptionDialog(frame, message, APP_NAME, JOptionPane.DEFAULT_OPTION, JOptionPane.WARNING_MESSAGE,
            null, options, options[0]);
        return canMap || pick < 0 ? pick : pick + 1;
    }

    /** Our automap packs: one ZIP per Bitwig build, named like the pack folder, plus SHA256SUMS. */
    static final String MAPS_URL = Automap.RELEASE;
    /** "_map.zip", not ".zip": a name ending in "-6.1.8-auto1.zip" reads as a mod's file in the mod lists of 1.0.2 and earlier. */
    static final String MAP_SUFFIX = "_map.zip";

    /**
     * Gets a map for the installed Bitwig: ours from the maps release (unless build), else one built here from its jar.
     * Patchbay then prepares the switched-on mods with it in a throwaway folder; a map it can't use is removed. then runs after.
     */
    private void getMap(Path root, boolean build, Runnable then) {
        Path jarPath = Platform.bitwigJar();
        Compat.JarId jar = Compat.installed();
        if (root == null || jarPath == null || jar == null) { error(t("Couldn't read Bitwig's bitwig.jar.")); return; }
        setBusy(true, t("Getting a map for your Bitwig…"));
        bar.setIndeterminate(true);
        new Thread(() -> {
            String problem = null, note = null;
            try {
                note = fetchMap(root, jarPath, jar, build, line -> SwingUtilities.invokeLater(() -> statusLabel.setText(line)));
            } catch (Exception e) { // any failure must give the window back
                problem = String.valueOf(e.getMessage());
            }
            if (problem == null) {
                // the map stays whatever this says: a prepare failure here may be a mod's, not the map's
                SwingUtilities.invokeLater(() -> statusLabel.setText(t("Checking the mods with your Bitwig…")));
                try {
                    Doctor.Check c = Doctor.check(root, switchedOnMods(root));
                    if (!c.failing().isEmpty()) note = (note == null ? "" : note + " ") + t("These mods can't load with your Bitwig:") + " " + String.join(", ", c.failing().keySet());
                    else if (c.otherError() != null) note = (note == null ? "" : note + "\n\n") + tail(c.otherError(), 1500);
                } catch (Exception e) {
                    note = (note == null ? "" : note + "\n\n") + e.getMessage();
                }
            }
            String failed = problem, said = note;
            SwingUtilities.invokeLater(() -> {
                setBusy(false, "");
                showMap();
                modsPanel.patchbayChanged();
                if (failed != null) { error(failed); return; }
                if (said != null) JOptionPane.showMessageDialog(frame, said, APP_NAME, JOptionPane.INFORMATION_MESSAGE);
                if (then != null) then.run();
            });
        }, "map-get").start();
    }

    /**
     * Puts a map for this jar in Patchbay's maps folder: ours from the maps release (unless build), else one built here.
     * Returns a note on a built map (null when downloaded); throws, leaving no map behind, when Patchbay wouldn't pick it.
     */
    static String fetchMap(Path root, Path jarPath, Compat.JarId jar, boolean build, Consumer<String> status) throws IOException, InterruptedException {
        Path pack = null;
        String note = null;
        Automap.dropSuperseded(root, jar);
        Automap.dropStaleAliases(root, jar);
        Compat.Selected had = Compat.select(root, jar);
        if (had != null && !Automap.ours(had.target())) return null; // an official map (or a copy of one): never one of ours beside it
        Compat.Target same = had == null || Automap.superseded(root, jar, had) ? Compat.byBuild(root, jar) : null; // a re-packed jar of a mapped build: a copy naming it
        if (same != null && Automap.alias(root, root.resolve("maps").resolve(same.packId()), jarPath, jar) != null) { // throws rather than build a worse map beside it
            Automap.dropSuperseded(root, jar); // ours for the jar goes only now that the copy is in place
            return null;
        }
        try {
            if (!build) pack = downloadMap(root, jarPath, jar, status);
            if (pack == null) {
                long t0 = System.nanoTime();
                Automap.Built b = Automap.buildFor(root, jarPath, jar, line -> status.accept(t("Building the map: ") + line));
                pack = b.pack();
                note = t("The map was built in {n} s.").replace("{n}", String.valueOf((System.nanoTime() - t0) / 1_000_000_000));
                if (!b.keptJar()) note += " " + t("It was built without the code of Bitwig {v} (the launcher keeps a version's bitwig.jar only once you have run it), so fewer mods may work.").replace("{v}", b.source());
            }
            Compat.Selected chosen = Compat.select(root, jar);
            if (chosen == null || !chosen.target().packId().equals(pack.getFileName().toString()))
                throw new IOException(t("Patchbay wouldn't pick the new map for your Bitwig."));
            return note;
        } catch (IOException | InterruptedException | RuntimeException e) {
            if (pack != null) try { deleteTree(pack); } catch (IOException ignored) { }
            throw e;
        }
    }

    /** Renames a folder just written, trying again for a second: on Windows a virus scanner may hold a new file for a moment. */
    static void moveFolder(Path from, Path to) throws IOException {
        for (int i = 0; ; i++) {
            try { Files.move(from, to); return; }
            catch (java.nio.file.FileAlreadyExistsException | java.nio.file.NoSuchFileException e) { throw e; }
            catch (IOException e) {
                if (i >= 5) throw e;
                try { Thread.sleep(200); } catch (InterruptedException ie) { Thread.currentThread().interrupt(); throw e; }
            }
        }
    }

    /** Getting a map in the background (see autoMap); mapFailedFor: the jar it last failed for, not tried again by itself. */
    private volatile boolean mapping, mapCheck;
    /** A thin running line under the top bar while a map is got or checked, seen from every page (the Settings bar is on one). */
    private final JProgressBar topLine = new JProgressBar();
    private static String mapFailedFor;

    /** A map is worth getting by itself: a readable jar, a Patchbay that uses maps, none of them picked for the jar, not failed for it already. */
    static boolean needsMap(Compat.JarId jar, List<String> covered, Compat.Selected chosen, String failedFor) {
        return jar != null && !covered.isEmpty() && chosen == null && !jar.sha256().equals(failedFor);
    }

    /**
     * Patchbay has no map for the installed Bitwig: gets one quietly in the background (the thin bar and the status line),
     * then rebuilds the mod list so the mods show their real standing. Not while the launcher is busy, starting Bitwig
     * or preparing (it holds prepLock); a failure shows in the mod details with a key to try again.
     */
    private void autoMap(boolean asked) {
        String cur = currentVersion();
        if (cur == null || busy || mapping || launching || DEMO != null) return;
        Path root = folderOf(cur);
        mapping = true;
        refreshButtons(); // no Start (or another map) while this one waits for prepLock
        new Thread(() -> {
            Path jarPath = Platform.bitwigJar();
            Compat.JarId jar = Compat.installed();
            String problem = null;
            boolean tried = false;
            synchronized (prepLock) {
                Automap.dropSuperseded(root, jar);
                Automap.dropStaleAliases(root, jar);
                Compat.Selected had = Compat.select(root, jar);
                if (!launching && jarPath != null && needsMap(jar, asked ? List.of("asked") : Compat.versions(root, Platform.suffix()), Automap.superseded(root, jar, had) ? null : had, asked ? null : mapFailedFor)) {
                    tried = true;
                    String getting = t("Getting a map for Bitwig {v}…").replace("{v}", jar.version());
                    SwingUtilities.invokeLater(() -> { modsPanel.mapState(true, null); refreshButtons(); quiet(getting); });
                    try {
                        fetchMap(root, jarPath, jar, false, line -> SwingUtilities.invokeLater(() -> quiet(line)));
                    } catch (Exception e) {
                        // a refused folder's exception says only its path
                        problem = (e instanceof java.nio.file.AccessDeniedException ? t("No permission to write:") + " " : "") + e.getMessage();
                        mapFailedFor = jar.sha256();
                    }
                }
            }
            String failed = problem;
            boolean done = tried;
            SwingUtilities.invokeLater(() -> {
                mapping = false;
                if (!done) { if (!busy) setBusy(false, ""); else refreshButtons(); return; }
                if (!busy) setBusy(false, failed == null ? "" : t("Couldn't get a map for your Bitwig:") + " " + shortPaths(failed));
                modsPanel.mapState(false, failed);
                if (failed == null) { mapFailedFor = null; showMap(); prepareSoon(); checkWithMap(root); }
            });
        }, "map-auto").start();
    }

    /**
     * After a map came by itself, BML prepares the switched-on mods with it in a throwaway folder, as Get a map does,
     * so the mods it refuses show as such. Start doesn't wait for it; the mod list takes the answer when it comes.
     */
    private void checkWithMap(Path root) {
        List<String> on = switchedOnMods(root);
        if (on.isEmpty() || mapCheck) return;
        mapCheck = true;
        refreshButtons();
        quiet(t("Checking the mods with your Bitwig…"));
        new Thread(() -> {
            Doctor.Check c;
            try { c = Doctor.check(root, on); }
            catch (IOException | InterruptedException e) { c = new Doctor.Check(Map.of(), String.valueOf(e.getMessage())); }
            Doctor.Check r = c;
            SwingUtilities.invokeLater(() -> {
                mapCheck = false;
                refreshButtons();
                if (r.ok() || !r.failing().isEmpty()) modsPanel.cantLoad(r.failing(), true); // another failure says nothing about the mods
                quiet(r.failing().isEmpty() ? "" : t("These mods can't load with your Bitwig:") + " " + String.join(", ", r.failing().keySet()));
            });
        }, "map-check").start();
    }

    /**
     * Long paths in an error cut to their start and their last two parts ("/Users/…/maps/x.zip"), so the words around
     * them stay readable in a narrow box; the full text goes in a tooltip.
     */
    static String shortPaths(String text) {
        if (text == null) return null;
        java.util.regex.Matcher m = LONG_PATH.matcher(text);
        StringBuilder out = new StringBuilder();
        while (m.find()) {
            String p = m.group(), sep = p.contains("\\") ? "\\" : "/";
            String[] parts = p.split(java.util.regex.Pattern.quote(sep), -1);
            // parts[0] is "" ("/a/b") or a drive ("C:"), parts[1] the first folder
            String cut = parts.length > 4 && p.length() > 40 ? parts[0] + sep + parts[1] + sep + "…" + sep + parts[parts.length - 2] + sep + parts[parts.length - 1] : p;
            m.appendReplacement(out, java.util.regex.Matcher.quoteReplacement(cut));
        }
        return m.appendTail(out).toString();
    }

    private static final java.util.regex.Pattern LONG_PATH = java.util.regex.Pattern.compile("(?:[A-Za-z]:)?[/\\\\](?:[^/\\\\:\\n\"']+[/\\\\])+[^/\\\\\\s:\"',;)]*");

    /** Background words in the status line, unless other work holds it. */
    private void quiet(String line) {
        if (!busy) setBusy(false, line);
    }

    /**
     * Downloads, checks and unpacks our automap pack for this jar's build into maps/. Null when the release has none
     * that Patchbay would pick for this jar (an early-access build with a release's version, say).
     */
    /** Our pack's name for a jar's build: "6.2 Beta 1" on macOS is macos-6.2-Beta-1-auto1, as the packs are released. */
    static String mapName(Compat.JarId jar) {
        return jar.platform() + "-" + jar.version().replaceAll("[^A-Za-z0-9_.-]", "-") + "-auto1";
    }

    static Path downloadMap(Path root, Path jarPath, Compat.JarId jar, Consumer<String> status) throws IOException, InterruptedException {
        String name = mapName(jar), file = name + MAP_SUFFIX;
        Path tmp = Files.createTempDirectory(root.resolve("maps"), ".download-");
        try {
            Path zip = tmp.resolve(file);
            Path sums = tmp.resolve("SHA256SUMS");
            try { download(MAPS_URL + "SHA256SUMS", sums, null); }
            catch (IOException e) { return null; } // offline or no release: build it here
            String want = Automap.sumOf(sums, file);
            if (want == null) return null;
            status.accept(t("Downloading the map…"));
            try {
                download(MAPS_URL + file, zip, (done, total) ->
                    status.accept(t("Downloading the map… ") + (total > 0 ? done * 100 / total + " %" : done / 1_000_000 + " MB")));
            } catch (IOException e) { return null; } // the pack didn't come: build it here
            if (!want.equalsIgnoreCase(Mods.sha256(zip))) return null; // damaged on the way: build it here
            Path unpacked = tmp.resolve("pack");
            Files.createDirectories(unpacked);
            Platform.unzip(zip, unpacked);
            Path pack = Files.isRegularFile(unpacked.resolve("map.json")) ? unpacked : unpacked.resolve(name);
            Compat.Target t = Compat.readPack(pack);
            // the pack must name this jar: its hash, or its revision on this platform (then a copy names the jar)
            if (t == null || !t.platform().equalsIgnoreCase(jar.platform())
                    || !(jar.sha256().equalsIgnoreCase(t.jarSha()) || jar.revision().equalsIgnoreCase(t.build().revision()))) return null;
            Path dest = root.resolve("maps").resolve(name);
            deleteTree(dest);
            moveFolder(pack, dest);
            if (jar.sha256().equalsIgnoreCase(t.jarSha())) return dest;
            Path copy = null;
            try { copy = Automap.alias(root, dest, jarPath, jar); }
            finally { if (copy == null) deleteTree(dest); } // other classes than the build's: built here instead
            return copy;
        } finally {
            try { deleteTree(tmp); } catch (IOException ignored) { }
        }
    }

    /** What Patchbay will load for the installed Bitwig, in words, under the Patchbay version and on the start button. */
    private void showMap() {
        String cur = currentVersion();
        Path root = cur == null ? null : folderOf(cur);
        new Thread(() -> {
            Compat.JarId jar = Compat.installed();
            if (root != null) { Automap.dropSuperseded(root, jar); Automap.dropStaleAliases(root, jar); } // an official map imported meanwhile replaces ours
            Compat.Selected chosen = jar == null || root == null ? null : Compat.select(root, jar);
            String text = jar == null || root == null ? "" : Compat.describe(jar, chosen);
            boolean want = root != null && needsMap(jar, Compat.versions(root, Platform.suffix()), Automap.superseded(root, jar, chosen) ? null : chosen, mapFailedFor);
            SwingUtilities.invokeLater(() -> {
                mapLabel.setText(text.isEmpty() ? " " : text);
                mapButton.setVisible(jar != null && root != null);
                mapNote = text;
                showPending();
                if (want) autoMap(false);
            });
        }, "map-look").start();
    }

    /** Quits Bitwig if it runs, then starts it through BML with the mods switched on in the launcher. */
    private void launch(Path root, boolean quitFirst) { launch(root, quitFirst, switchedOnMods(root), null); }

    /**
     * Quits Bitwig if it runs, then starts it through BML with these mods; then watches the start: mods BML refuses,
     * or Bitwig closing within a minute, end in a dialog naming the mod. started (if any) gets the result instead:
     * true when Bitwig stayed up a minute, false when it closed right after starting (the faulty-mod search counts that
     * as "the problem is there" rather than offering a new search).
     */
    private void launch(Path root, boolean quitFirst, List<String> ids, java.util.function.Consumer<Boolean> started) {
        setBusy(true, quitFirst ? t("Quitting Bitwig…") : t("Starting Bitwig…"));
        if (prepTimer != null) prepTimer.stop();
        int taken = pendingChanges; // changes made while this start prepares wait for the next one
        new Thread(() -> {
            synchronized (prepLock) { launching = true; } // waits for a background preparation to finish
            String problem = null;
            Process prep = null;
            try {
                if (quitFirst && !Platform.quitBitwig(120)) problem = t("Bitwig is still running (a save dialog?). Quit it and try again.");
                else {
                    SwingUtilities.invokeLater(() -> setBusy(true, t("Preparing the mods and starting Bitwig…")));
                    Files.createDirectories(logFile().getParent());
                    if (!patchbayRunning() && !"stock".equals(DEMO)) FastPrepare.apply(root, currentVersion());
                    prep = Platform.startBitwig(root, ids, launchLog());
                }
            } catch (Exception ex) { problem = String.valueOf(ex.getMessage()); } // any failure must give the window back
            if (problem != null) { launching = false; String failed = problem; SwingUtilities.invokeLater(() -> { setBusy(false, ""); error(failed); }); return; }
            watchStart(root, ids, prep, started, taken);
        }, "bitwig-start").start();
    }

    /** After a start, on its own thread: what BML refused, or which mod's exception closed Bitwig right away. */
    private void watchStart(Path root, List<String> ids, Process prep, java.util.function.Consumer<Boolean> started, int taken) {
        try {
            try { prep.waitFor(); } finally { launching = false; }
            String out = Files.exists(launchLog()) ? Files.readString(launchLog()) : "";
            Map<String, String> refused = Doctor.failures(out);
            if (prep.exitValue() != 0) {
                SwingUtilities.invokeLater(() -> {
                    setBusy(false, "");
                    modsPanel.cantLoad(refused, !refused.isEmpty());
                    if (!refused.isEmpty()) offerSwitchOff(root, refused, t("These mods can't load with your Bitwig:"));
                    else error(t("Bitwig didn't start. Details: ") + launchLog() + "\n\n" + tail(out, 1500));
                });
                return;
            }
            SwingUtilities.invokeLater(() -> {
                pendingChanges = Math.max(0, pendingChanges - taken);
                bitwigSeen = true;
                showPending();
                setBusy(true, t("Bitwig is starting…"));
            });
            // Bitwig up within 30 s, then still there a minute later: a good start
            boolean up = false;
            for (int i = 0; i < 60 && !up; i++) { up = bitwigRunning(); if (!up) Thread.sleep(500); }
            // a plain start gives the window back once Bitwig is up and watches the next minute quietly;
            // the faulty-mod search waits the minute, its next step needs it
            boolean quiet = up && started == null;
            if (quiet) SwingUtilities.invokeLater(() -> setBusy(false, ""));
            boolean stayed = up;
            for (int i = 0; i < 60 && stayed; i++) { Thread.sleep(1000); stayed = bitwigRunning(); }
            boolean ok = stayed;
            String blog = ok || !Files.exists(Doctor.bitwigLog()) ? "" : Files.readString(Doctor.bitwigLog());
            // quit from Bitwig's menu: its log ends with the clean-exit line, and errors a mod logged earlier didn't close it
            Map<String, String> suspects = ok || Doctor.cleanExit(blog) ? Map.of() : Doctor.suspects(blog, root.resolve("mods"), ids);
            SwingUtilities.invokeLater(() -> {
                if (quiet) {
                    // quit by hand, or a new start under way: only a mod named in Bitwig's log is worth a word
                    if (!ok && !suspects.isEmpty() && !busy) { modsPanel.cantLoad(suspects, false); offerSwitchOff(root, suspects, t("Bitwig closed right after starting. The error comes from:")); }
                    return;
                }
                setBusy(false, "");
                if (started != null) { started.accept(ok); return; }
                if (ok) return;
                modsPanel.cantLoad(suspects, false);
                if (!suspects.isEmpty()) offerSwitchOff(root, suspects, t("Bitwig closed right after starting. The error comes from:"));
                else if (JOptionPane.showConfirmDialog(frame, t("Bitwig closed right after starting and its log names no mod. Find the faulty mod (a few starts)?"), APP_NAME, JOptionPane.YES_NO_OPTION) == JOptionPane.YES_OPTION)
                    bisect();
            });
        } catch (Exception ex) {
            launching = false;
            SwingUtilities.invokeLater(() -> { setBusy(false, ""); if (!(ex instanceof InterruptedException)) error(String.valueOf(ex.getMessage())); });
        }
    }

    private static String tail(String text, int chars) { return text.length() <= chars ? text : "…" + text.substring(text.length() - chars); }

    private static final Pattern NOT_HERE = Pattern.compile("isn't available on Bitwig (.+?) \\("), NEEDS = Pattern.compile("^needs .+? \\(([a-z0-9][a-z0-9._-]*)\\), which");

    /** BML's "… isn't available on Bitwig V (reason). Untick …": {V, reason}, both verbatim; null for other words. */
    static String[] cantLoadWhy(String why) {
        Matcher m = NOT_HERE.matcher(why);
        if (!m.find()) return null;
        int depth = 1, i = m.end();
        for (; i < why.length() && depth > 0; i++) { char c = why.charAt(i); if (c == '(') depth++; else if (c == ')') depth--; }
        return depth != 0 ? null : new String[] { m.group(1), why.substring(m.end(), i - 1) };
    }

    /** The mods as listed: those failing by themselves first, each followed (one step in) by those failing only because they need it. ID to depth. */
    static Map<String, Integer> cantLoadOrder(Map<String, String> mods) {
        Map<String, List<String>> under = new HashMap<>();
        List<String> roots = new ArrayList<>(), needing = new ArrayList<>();
        for (Map.Entry<String, String> e : mods.entrySet()) {
            String[] w = cantLoadWhy(e.getValue());
            Matcher n = w == null ? null : NEEDS.matcher(w[1]);
            boolean needs = n != null && n.find();
            if (needs && mods.containsKey(n.group(1)) && !n.group(1).equals(e.getKey())) under.computeIfAbsent(n.group(1), k -> new ArrayList<>()).add(e.getKey());
            else (needs ? needing : roots).add(e.getKey());
        }
        roots.addAll(needing);
        Map<String, Integer> out = new LinkedHashMap<>();
        Deque<Map.Entry<String, Integer>> todo = new ArrayDeque<>();
        for (String id : roots) todo.add(Map.entry(id, 0));
        for (String id : mods.keySet()) todo.add(Map.entry(id, 0)); // helpers needing each other in a ring
        while (!todo.isEmpty()) {
            Map.Entry<String, Integer> e = todo.pollFirst();
            if (out.putIfAbsent(e.getKey(), e.getValue()) != null) continue;
            List<String> kids = under.getOrDefault(e.getKey(), List.of());
            for (int i = kids.size() - 1; i >= 0; i--) todo.addFirst(Map.entry(kids.get(i), e.getValue() + 1));
        }
        return out;
    }

    /**
     * Names the mods and why, one line each: BML's reason in its words, cut to the line (the whole text on hover, or on
     * a click on the row), a mod failing only for a helper it needs under that helper. Offers to switch them off, with
     * or without starting Bitwig again.
     */
    private void offerSwitchOff(Path root, Map<String, String> mods, String intro) {
        Map<String, Mods.Installed> have = Mods.installed(root.resolve("mods"));
        JPanel list = new JPanel();
        list.setLayout(new BoxLayout(list, BoxLayout.Y_AXIS));
        list.setOpaque(false);
        Set<String> versions = new HashSet<>();
        for (Map.Entry<String, Integer> o : cantLoadOrder(mods).entrySet()) {
            Mods.Installed m = have.get(o.getKey());
            String name = m == null ? o.getKey() : m.name(), why = mods.get(o.getKey()), full = why.startsWith(name + " ") ? why.substring(name.length() + 1) : why;
            String[] w = cantLoadWhy(why);
            versions.add(w == null ? null : w[0]);
            String brief = w == null ? full : w[1];
            JPanel row = new JPanel(new BorderLayout(0, 2));
            row.setOpaque(false);
            row.setBorder(new EmptyBorder(4, 18 * Math.min(o.getValue(), 3), 4, 0));
            row.setAlignmentX(Component.LEFT_ALIGNMENT);
            row.add(Theme.label(name, Theme.bold(13f), Theme.TEXT), BorderLayout.NORTH);
            JLabel reason = Theme.label(brief, Theme.text(12f), Theme.SOFT);
            reason.setPreferredSize(new Dimension(1, reason.getPreferredSize().height)); // one line, cut with "..." at the list's width
            row.add(reason, BorderLayout.CENTER);
            String tip = "<html><body style='width:420px'>" + esc(full) + "</body></html>";
            row.setToolTipText(tip);
            reason.setToolTipText(tip);
            row.setCursor(Cursor.getPredefinedCursor(Cursor.HAND_CURSOR));
            java.awt.event.MouseAdapter expand = new java.awt.event.MouseAdapter() {
                boolean open;
                @Override public void mouseClicked(java.awt.event.MouseEvent ev) {
                    open = !open;
                    row.remove(1);
                    row.add(open ? Theme.wrapped(full, 420, Theme.SOFT, 12f) : reason, BorderLayout.CENTER);
                    row.getComponent(1).addMouseListener(this);
                    ((JComponent) row.getComponent(1)).setToolTipText(tip);
                    list.revalidate();
                    list.repaint();
                }
            };
            row.addMouseListener(expand);
            reason.addMouseListener(expand);
            list.add(row);
        }
        String v = versions.size() == 1 ? versions.iterator().next() : null;
        if (v != null && intro.equals(t("These mods can't load with your Bitwig:"))) intro = t("These mods can't load with your Bitwig {v}:").replace("{v}", v);
        JPanel p = new JPanel(new BorderLayout(0, 8));
        p.setOpaque(false);
        p.add(Theme.wrapped(intro, 440, Theme.TEXT, 13f), BorderLayout.NORTH);
        JScrollPane scroll = Theme.scrolling(list);
        scroll.setPreferredSize(new Dimension(460, Math.min(320, list.getPreferredSize().height + 8)));
        p.add(scroll, BorderLayout.CENTER);
        Object[] keys = { t("Switch off and start"), t("Switch off"), t("Leave them") };
        int choice = JOptionPane.showOptionDialog(frame, p, APP_NAME, JOptionPane.DEFAULT_OPTION, JOptionPane.WARNING_MESSAGE, null, keys, keys[0]);
        if (choice != 0 && choice != 1) return;
        try {
            for (String id : mods.keySet()) Mods.setEnabled(id, false);
        } catch (IOException ex) { error(ex.getMessage()); return; }
        modsPanel.reload();
        if (choice == 0) launch(root, bitwigRunning());
    }

    private static String esc(String s) { return s.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;"); }

    /** Checks every switched-on mod against the installed Bitwig with BML's own preparation, without starting it. */
    private void checkMods() {
        String cur = currentVersion();
        if (cur == null || busy) return;
        Path root = folderOf(cur);
        setBusy(true, t("Checking the mods with your Bitwig…"));
        new Thread(() -> {
            Doctor.Check c;
            try { c = Doctor.check(root, switchedOnMods(root)); }
            catch (IOException | InterruptedException ex) { c = new Doctor.Check(Map.of(), String.valueOf(ex.getMessage())); }
            Doctor.Check result = c;
            SwingUtilities.invokeLater(() -> {
                setBusy(false, "");
                modsPanel.cantLoad(result.failing(), result.ok() || !result.failing().isEmpty());
                if (result.ok()) JOptionPane.showMessageDialog(frame, t("Every switched-on mod loads with your Bitwig."), APP_NAME, JOptionPane.INFORMATION_MESSAGE);
                else if (!result.failing().isEmpty()) offerSwitchOff(root, result.failing(), t("These mods can't load with your Bitwig:"));
                else error(tail(result.otherError(), 1500));
            });
        }, "mods-check").start();
    }

    /**
     * Finds the mod behind a problem by halving: Bitwig starts with half of the suspects (and what they need), the user
     * says whether the problem is there, and the half that has it goes on. Patchbay's list of switched-on mods stays as it was.
     */
    private void bisect() {
        String cur = currentVersion();
        if (cur == null || busy) return;
        Path root = folderOf(cur);
        List<String> on = switchedOnMods(root);
        // the suspects: mods no other switched-on mod needs (frameworks come in with the mods that need them)
        Set<String> needed = new HashSet<>();
        for (String id : on) {
            Map<String, Object> m = Mods.readManifest(root.resolve("mods").resolve(id).resolve("mod.json"));
            if (m != null) for (Mods.Requirement r : Mods.requirements(m)) needed.add(r.id());
        }
        List<String> suspects = new ArrayList<>(on.stream().filter(id -> !needed.contains(id)).toList());
        if (suspects.size() < 2) { error(t("Too few mods to search.")); return; }
        int steps = 1 + 32 - Integer.numberOfLeadingZeros(suspects.size() - 1); // the start without mods, then the halvings
        if (JOptionPane.showConfirmDialog(frame, "<html><body style='width:440px'>"
                + t("Bitwig starts a few times (about {n}), each time with half of the suspected mods. After each start you say whether the problem is there. Your mod list stays as it is.").replace("{n}", String.valueOf(steps))
                + " " + t("The first start is without mods, to see whether a mod is the cause at all.")
                + "</body></html>", APP_NAME, JOptionPane.OK_CANCEL_OPTION) != JOptionPane.OK_OPTION) return;
        // step 1: no mods. Bitwig closing even then is not a mod's doing, and halving would only blame an innocent one
        launch(root, bitwigRunning(), List.of(), stayed -> {
            if (stayed) bisectStep(root, suspects, 2, steps);
            else notTheMods(t("Bitwig closes even without mods, so a mod isn't the cause."));
        });
        statusLabel.setText(t("Step ") + "1 / " + steps + ": " + t("without mods"));
    }

    /** Ends the faulty-mod search: what Bitwig's log says made it close, with the whole passage to copy and the log to open. */
    private void notTheMods(String headline) {
        Path log = Doctor.bitwigLog();
        Doctor.Crash c;
        try { c = Files.isRegularFile(log) ? Doctor.crash(Files.readString(log)) : null; } catch (IOException e) { c = null; }
        JPanel p = new JPanel(new BorderLayout(0, 8));
        p.setOpaque(false);
        String why = c == null ? t("Bitwig's log names no reason.") : t("Bitwig's log says:") + " " + c.line();
        p.add(Theme.wrapped(headline, 440, Theme.TEXT, 13f), BorderLayout.NORTH);
        p.add(Theme.wrapped(why, 440, Theme.SOFT, 12f), BorderLayout.CENTER);
        JPanel keys = new JPanel(new FlowLayout(FlowLayout.LEFT, 0, 0));
        keys.setOpaque(false);
        if (c != null) {
            String details = c.details();
            JButton copy = Theme.button(t("Copy details"), "link");
            copy.addActionListener(e -> Toolkit.getDefaultToolkit().getSystemClipboard().setContents(new java.awt.datatransfer.StringSelection(details), null));
            keys.add(copy);
            keys.add(Box.createHorizontalStrut(12));
        }
        JButton open = Theme.button(t("Open the log"), "link");
        open.addActionListener(e -> Platform.open(log.toString()));
        keys.add(open);
        p.add(keys, BorderLayout.SOUTH);
        JOptionPane.showMessageDialog(frame, p, APP_NAME, JOptionPane.WARNING_MESSAGE);
    }

    private void bisectStep(Path root, List<String> suspects, int step, int steps) {
        Map<String, Mods.Installed> have = Mods.installed(root.resolve("mods"));
        if (suspects.size() == 1) {
            String id = suspects.get(0);
            Mods.Installed m = have.get(id);
            String name = m == null ? id : m.name();
            Object[] keys = { t("Switch it off"), t("Leave it") };
            int choice = JOptionPane.showOptionDialog(frame, "<html><body style='width:440px'><p>" + t("The problem is in: ") + "<b>" + esc(name) + "</b></p><br><p>"
                + t("(Or in a mod it needs.)") + "</p></body></html>", APP_NAME, JOptionPane.DEFAULT_OPTION, JOptionPane.INFORMATION_MESSAGE, null, keys, keys[0]);
            boolean off = false;
            try { if (choice == 0) { Mods.setEnabled(id, false); modsPanel.reload(); off = true; } } catch (IOException ex) { error(ex.getMessage()); }
            boolean switchedOff = off;
            // still closing without it: no new search (it would go round), it's more than this mod
            launch(root, bitwigRunning(), switchedOnMods(root), stayed -> {
                if (!stayed && switchedOff) notTheMods(t("Bitwig still closes with {mod} switched off: the problem may be in more than one mod, or outside the mods.").replace("{mod}", name));
            });
            return;
        }
        List<String> half = suspects.subList(0, suspects.size() / 2), rest = suspects.subList(suspects.size() / 2, suspects.size());
        List<String> ids = Doctor.withRequirements(root.resolve("mods"), half);
        launch(root, bitwigRunning(), ids, stayed -> {
            // Bitwig closing right after this start is the problem showing itself: go on with this half
            if (!stayed) {
                statusLabel.setText(t("Bitwig closed right after starting: the problem is in this half."));
                bisectStep(root, new ArrayList<>(half), step + 1, steps);
                return;
            }
            Object[] keys = { t("The problem is there"), t("The problem is gone"), t("Stop") };
            int a = JOptionPane.showOptionDialog(frame, "<html><body style='width:440px'><p><b>" + t("Step ") + step + " / " + steps + "</b></p><br><p>"
                + t("Bitwig runs with {n} of the suspected mods. See whether the problem is there, then come back here.")
                    .replace("{n}", String.valueOf(half.size())) + "</p></body></html>", APP_NAME, JOptionPane.DEFAULT_OPTION, JOptionPane.QUESTION_MESSAGE, null, keys, keys[0]);
            if (a == 0) bisectStep(root, new ArrayList<>(half), step + 1, steps);
            else if (a == 1) bisectStep(root, new ArrayList<>(rest), step + 1, steps);
            else launch(root, true);
        });
    }

    /** The mods to start with: switched on in the launcher (Patchbay's list) and present in this Patchbay's mods folder. */
    static List<String> switchedOnMods(Path root) {
        return Mods.installed(root.resolve("mods")).keySet().stream().filter(Mods::enabled).sorted().toList();
    }

    /** What launch-bitwig prints: preparing the mods, then Bitwig's start. */
    static Path launchLog() { return data().resolve("logs").resolve("bitwig-launch.log"); }

    /** Patchbay's own window, for those who want it. */
    private void openPatchbay() {
        if (busy) return;
        if (patchbayRunning()) { statusLabel.setText(t("Patchbay is already running.")); return; }
        try {
            startPatchbay();
            setBusy(true, t("Starting Patchbay…"));
            javax.swing.Timer off = new javax.swing.Timer(2500, e -> setBusy(false, ""));
            off.setRepeats(false);
            off.start();
        } catch (IOException ex) {
            error(ex.getMessage());
        }
    }

    public static void main(String[] args) throws Exception {
        if (args.length > 0 && args[0].equals("--selftest")) { SelfTest.run(args); return; }
        if (args.length > 0 && args[0].startsWith("--automap-")) { Automap.cli(args); return; }
        if (args.length > 1 && args[0].equals("--compare-releases")) { compareReleases(args); return; }
        if (Platform.MAC) {
            System.setProperty("apple.awt.application.name", "fatyzzz Launcher");
            System.setProperty("apple.awt.application.appearance", Theme.lightChosen() ? "NSAppearanceNameAqua" : "NSAppearanceNameDarkAqua");
        }
        try {
            Theme.loadFonts();
            Theme.palette(Theme.lightChosen());
        } catch (Throwable t) {
            startFailed(t);
            return;
        }
        SwingUtilities.invokeLater(() -> {
            try {
                Theme.install();
                new PatchbayLauncher().show();
            } catch (Throwable t) {
                startFailed(t);
            }
        });
    }

    /** What went wrong at start, for the window and for a report: the versions first, then Java's own account. */
    static String failureText(Throwable t) {
        java.io.StringWriter trace = new java.io.StringWriter();
        t.printStackTrace(new java.io.PrintWriter(trace));
        String info;
        try {
            info = SystemInfo.text();
        } catch (Throwable unknown) {
            info = "fatyzzz Launcher " + VERSION + "\nSystem: " + System.getProperty("os.name") + " " + System.getProperty("os.version")
                + " (" + System.getProperty("os.arch") + ")\nJava: " + System.getProperty("java.version");
        }
        return info + "\nJava home: " + System.getProperty("java.home") + "\n\n" + trace;
    }

    /**
     * The launcher couldn't open its window: says so instead of closing without a word, keeps the details in
     * logs/start-error.log, and offers to copy them or to show the folder. Plain Swing, since the look may be the thing that failed.
     */
    private static void startFailed(Throwable t) {
        String text = failureText(t);
        System.err.println(text);
        Path log = data().resolve("logs").resolve("start-error.log");
        try {
            Files.createDirectories(log.getParent());
            Files.writeString(log, text);
        } catch (Exception ignored) {
            // the window below still shows the details
        }
        if (GraphicsEnvironment.isHeadless()) { System.exit(1); return; }
        String copy = t("Copy the details"), folder = t("Show the log folder"), close = t("Close");
        String first = t.toString();
        String message = t("fatyzzz Launcher couldn't start.") + "\n\n"
            + (first.length() > 300 ? first.substring(0, 300) + "…" : first) + "\n\n"
            + t("The details are in the file: ") + log;
        while (true) {
            int pick = JOptionPane.showOptionDialog(null, message, "fatyzzz Launcher", JOptionPane.DEFAULT_OPTION, JOptionPane.ERROR_MESSAGE,
                null, new String[] { copy, folder, close }, close);
            if (pick == 0) Toolkit.getDefaultToolkit().getSystemClipboard().setContents(new java.awt.datatransfer.StringSelection(text), null);
            else if (pick == 1) Platform.open(log.getParent().toString());
            else break;
        }
        System.exit(1);
    }

    /** Offline checks (the 4th argument is a folder of fixtures: two release lists and two mod ZIPs): java -Dlauncher.data=<empty temp folder> -jar launcher.jar --selftest <BML zip> <its version>. */
    static final class SelfTest {
        /** The lists kept between runs, in a temporary data folder (the real one is left alone). */
        /** A pack in maps/ with just what Compat and Patchbay's selection read. */
        static void fakePack(Path maps, String id, String key, String sha, String revision) throws IOException {
            Path d = Files.createDirectories(maps.resolve(id));
            Files.writeString(d.resolve("map.json"), "{\"id\":\"" + id + "\",\"target_build_key\":\"" + key + "\",\"target_jar_sha256\":\"" + sha + "\"}");
            String[] k = key.split("-", 2);
            Files.writeString(d.resolve("builds.json"), "{\"builds\":[{\"build_key\":\"" + key + "\",\"bitwig_version\":\"" + k[1] + "\",\"platform\":\"" + k[0] + "\""
                + (revision == null ? "" : ",\"bitwig_revision\":\"" + revision + "\"") + "}]}");
        }

        static void rmTree(Path p) throws IOException {
            if (!Files.exists(p)) return;
            try (Stream<Path> w = Files.walk(p)) { for (Path f : w.sorted(Comparator.reverseOrder()).toList()) Files.delete(f); }
        }

        /** A jar of empty-bodied class files: {name: content}. */
        static Path fakeJar(Path file, Map<String, String> classes, String extra) throws IOException {
            try (java.util.zip.ZipOutputStream z = new java.util.zip.ZipOutputStream(Files.newOutputStream(file))) {
                for (Map.Entry<String, String> e : classes.entrySet()) {
                    z.putNextEntry(new ZipEntry(e.getKey() + ".class"));
                    z.write(e.getValue().getBytes(StandardCharsets.UTF_8));
                }
                if (extra != null) { z.putNextEntry(new ZipEntry(extra)); z.write(1); }
            }
            return file;
        }

        /** A complete v2 pack as Patchbay checks it: map.json with checksums, builds.json, one remap naming these target classes. */
        static Path realPack(Path maps, String id, String key, String sha, List<String> classes) throws IOException {
            Path d = Files.createDirectories(maps.resolve(id).resolve("remap")).getParent();
            String[] k = key.split("-", 2);
            String remap = "remap/macos-6.1.3__" + key + ".tsv.gz";
            Files.writeString(d.resolve("builds.json"), "{\"builds\":[{\"build_key\":\"macos-6.1.3\",\"bitwig_version\":\"6.1.3\",\"platform\":\"macos\",\"bitwig_jar_sha256\":\"" + "03".repeat(32)
                + "\"},{\"build_key\":\"" + key + "\",\"bitwig_version\":\"" + k[1] + "\",\"platform\":\"" + k[0] + "\",\"bitwig_jar_sha256\":\"" + sha + "\"}]}");
            try (Writer w = new OutputStreamWriter(new java.util.zip.GZIPOutputStream(Files.newOutputStream(d.resolve(remap))), StandardCharsets.UTF_8)) {
                for (String c : classes) w.write("C\tsrc" + c + "\t" + c + "\n");
            }
            Files.writeString(d.resolve("map.json"), "{\"format\":\"bml-map-pack-v2\",\"id\":\"" + id + "\",\"version\":\"2.0.0\",\"target_build_key\":\"" + key
                + "\",\"target_jar_sha256\":\"" + sha + "\",\"file_sha256\":{\"builds.json\":\"" + Mods.sha256(d.resolve("builds.json")) + "\",\"" + remap + "\":\"" + Mods.sha256(d.resolve(remap)) + "\"}}");
            return d;
        }

        /** A re-packed jar of a mapped build gets a copy of the build's pack naming it, checked as stock Patchbay checks packs. */
        static void aliasTest() throws Exception {
            Path root = Files.createTempDirectory("alias"), maps = root.resolve("maps");
            String before = System.getProperty("launcher.data");
            System.setProperty("launcher.data", root.toString()); // deleteTree stays inside the launcher's folder; kept jars in root/bitwig-jars
            String cp = System.getProperty("java.class.path");
            System.setProperty("java.class.path", root.resolve("launcher.jar").toString()); // no shipped automap beside it (the app has one): plain copies unless a test names a stand-in
            try {
                Map<String, String> cls = new LinkedHashMap<>(Map.of("a", "1", "com/x/b", "22"));
                Path orig = fakeJar(root.resolve("orig.jar"), cls, null), mine = fakeJar(root.resolve("mine.jar"), cls, "dummy.txt");
                String osha = Mods.sha256(orig).toLowerCase(Locale.ROOT), msha = Mods.sha256(mine).toLowerCase(Locale.ROOT);
                Path pack = realPack(maps, "macos-6.1.7-map1", "macos-6.1.7", osha, List.of("a", "com/x/b"));
                check(Automap.invalidPack(pack) == null, "a complete pack is valid: " + Automap.invalidPack(pack));
                Compat.JarId jar = new Compat.JarId("6.1.7", "7".repeat(40), "macos", msha);
                check(Compat.select(root, jar) == null && Compat.byBuild(root, jar) != null, "a re-packed jar: no pack names it, its build has one");
                Path a = Automap.alias(root, pack, mine, jar);
                String bad = a == null ? "none" : Automap.invalidPack(a);
                check(a != null && a.getFileName().toString().equals("macos-6.1.7-map1-local") && bad == null, "a copy named <id>-local, valid as Patchbay checks it: " + bad);
                Compat.Selected s = Compat.select(root, jar);
                check(s != null && s.target().packId().equals("macos-6.1.7-map1-local"), "then Patchbay picks the copy for this jar");
                String builds = Files.readString(a.resolve("builds.json"));
                check(!builds.contains(osha) && builds.contains(msha) && builds.contains("03".repeat(32)), "builds.json: the target build's jar replaced, the others kept");
                check(Compat.select(root, new Compat.JarId("6.1.7", "7".repeat(40), "macos", osha)).target().packId().equals("macos-6.1.7-map1"), "the original still the one for its own jar");
                try (Stream<Path> l = Files.list(maps)) { check(l.noneMatch(p -> p.getFileName().toString().startsWith(".")), "no temporary folder left in maps/"); }
                // a pack Patchbay would refuse never goes in, and maps/ stays as it was
                Files.writeString(pack.resolve("remap").resolve("stray.tsv.gz"), "x");
                check(Automap.invalidPack(pack) != null, "an unlisted remap makes a pack invalid");
                Files.delete(pack.resolve("remap").resolve("stray.tsv.gz"));
                Path remap = pack.resolve("remap").resolve("macos-6.1.3__macos-6.1.7.tsv.gz");
                byte[] good = Files.readAllBytes(remap);
                Files.write(remap, new byte[] {1}, StandardOpenOption.APPEND); // copied as is: its checksum no longer fits
                Compat.JarId other = new Compat.JarId("6.1.7", "7".repeat(40), "macos", "9e".repeat(32));
                List<String> was;
                try (Stream<Path> l = Files.list(maps)) { was = l.map(p -> p.getFileName().toString()).sorted().toList(); }
                boolean refused = false;
                try { Automap.alias(root, pack, mine, other); } catch (IOException e) { refused = true; }
                List<String> now;
                try (Stream<Path> l = Files.list(maps)) { now = l.map(p -> p.getFileName().toString()).sorted().toList(); }
                check(refused && was.equals(now) && Files.readString(a.resolve("builds.json")).contains(msha), "a copy failing the checks: refused, maps/ untouched: " + now);
                Files.write(remap, good);
                // stale copies go: another jar installed, or the original gone; two packs never name one jar
                check(Automap.dropStaleAliases(root, jar).isEmpty(), "the copy for the installed jar stays");
                check(Automap.dropStaleAliases(root, other).equals(List.of("macos-6.1.7-map1-local")) && !Files.exists(a), "a copy for a jar no longer installed goes");
                Automap.alias(root, pack, mine, jar);
                realPack(maps, "macos-6.1.7-fix", "macos-6.1.7", msha, List.of("a"));
                check(Automap.dropStaleAliases(root, null).equals(List.of("macos-6.1.7-map1-local")) && Compat.select(root, jar).target().packId().equals("macos-6.1.7-fix"),
                    "a pack naming the jar arrives: the copy goes, so one pack names it");
                rmTree(maps.resolve("macos-6.1.7-fix"));
                Automap.alias(root, pack, mine, jar);
                rmTree(pack);
                check(Automap.dropStaleAliases(root, jar).equals(List.of("macos-6.1.7-map1-local")), "the original removed: its copy goes");
                // other classes than the build's: no copy (automap builds a map from the jar instead)
                pack = realPack(maps, "macos-6.1.7-map1", "macos-6.1.7", osha, List.of("a", "com/x/b", "gone"));
                // the stand-in automap (overlayTried) is a shell script
                if (!Platform.WINDOWS) check(overlayTried(root, pack, mine, jar).contains("build --maps " + maps + " --jar " + mine + " --target macos-6.1.7 --source macos-6.1.7 --id macos-6.1.7-map1-local --out ")
                    && !Files.exists(maps.resolve("macos-6.1.7-map1-local")), "a class the map names differs in the jar: automap lays the pack over the jar, no plain copy");
                // a map automap built for the jar earlier stays until the copy is in place: a failed overlay leaves the jar that map
                Path old = realPack(maps, "macos-6.1.7-7777777-auto1", "macos-6.1.7-7777777", msha, List.of("a"));
                check(Automap.superseded(root, jar, Compat.select(root, jar)) && Automap.dropSuperseded(root, jar).isEmpty(), "ours for the jar beside its build's official pack: to be replaced, kept until then");
                if (!Platform.WINDOWS) {
                    boolean failed = false;
                    String prog = System.getProperty("launcher.automap");
                    System.setProperty("launcher.automap", root.resolve("fake-automap.sh").toString());
                    try { fetchMap(root, mine, jar, true, line -> { }); } catch (IOException e) { failed = true; }
                    finally { if (prog == null) System.clearProperty("launcher.automap"); else System.setProperty("launcher.automap", prog); }
                    check(failed && Files.isDirectory(old) && Compat.select(root, jar).target().packId().equals("macos-6.1.7-7777777-auto1"), "the overlay failing: the jar keeps the map built before");
                }
                rmTree(old);
                pack = realPack(maps, "macos-6.1.7-map1", "macos-6.1.7", osha, List.of("a"));
                Path kept = Files.createDirectories(root.resolve("bitwig-jars").resolve("6.1.7"));
                Map<String, String> patched = new LinkedHashMap<>(cls);
                patched.put("com/x/b", "23");
                Path patchedJar = fakeJar(root.resolve("patched.jar"), patched, null);
                Files.copy(orig, kept.resolve("bitwig.jar"));
                if (!Platform.WINDOWS) check(overlayTried(root, pack, patchedJar, jar).contains("--source-jar " + kept.resolve("bitwig.jar")), "the build's jar kept and a class differs: the overlay, matched with that jar");
                check(Automap.alias(root, pack, mine, jar) != null, "the build's jar kept and every class alike: a copy");
                rmTree(maps.resolve("macos-6.1.7-map1-local"));
                old = realPack(maps, "macos-6.1.7-7777777-auto1", "macos-6.1.7-7777777", msha, List.of("a"));
                check(fetchMap(root, mine, jar, true, line -> { }) == null && !Files.exists(old) && Compat.select(root, jar).target().packId().equals("macos-6.1.7-map1-local"),
                    "the copy in place: the map built before for the jar goes, Patchbay picks the copy");
            } finally {
                System.setProperty("java.class.path", cp);
                if (before == null) System.clearProperty("launcher.data"); else System.setProperty("launcher.data", before);
                rmTree(root);
            }
        }

        /**
         * alias with a stand-in automap that records its arguments and fails: what it was asked, after checking the
         * failure came through (no plain copy, nothing left in maps/). "" when it didn't fail.
         */
        static String overlayTried(Path root, Path pack, Path jarPath, Compat.JarId jar) throws Exception {
            Path args = root.resolve("automap-args.txt"), fake = root.resolve("fake-automap.sh");
            Files.writeString(fake, "#!/bin/sh\necho \"$@\" > '" + args + "'\necho '{\"stage\":\"error\",\"msg\":\"stand-in\"}'\nexit 3\n");
            fake.toFile().setExecutable(true);
            Files.deleteIfExists(args);
            String before = System.getProperty("launcher.automap");
            System.setProperty("launcher.automap", fake.toString());
            try { Automap.alias(root, pack, jarPath, jar); return ""; }
            catch (IOException e) {
                try (Stream<Path> l = Files.list(root.resolve("maps"))) { check(l.noneMatch(p -> p.getFileName().toString().startsWith(".")), "no temporary folder left after a failed overlay"); }
                return e.getMessage().endsWith("stand-in") && Files.exists(args) ? Files.readString(args).strip() : "";
            } finally {
                if (before == null) System.clearProperty("launcher.automap"); else System.setProperty("launcher.automap", before);
            }
        }

        /** A jar of version 6.1 (no patch number): the released build by its revision gets the official pack, early access keeps automap; ours for it goes. */
        static void releaseRevisionTest() throws IOException {
            Path root = Files.createTempDirectory("release-rev"), maps = root.resolve("maps");
            String before = System.getProperty("launcher.data");
            System.setProperty("launcher.data", root.toString()); // deleteTree stays inside the launcher's folder
            try {
                fakePack(maps, "windows-6.1-map1", "windows-6.1", "aa".repeat(32), null); // official packs name no revision
                Compat.JarId release = new Compat.JarId("6.1", Compat.RELEASE_REV.get("6.1"), "windows", "51".repeat(32));
                Compat.Target b = Compat.byBuild(root, release);
                check(b != null && b.packId().equals("windows-6.1-map1"), "a re-packed 6.1 with the release revision: the official 6.1 pack, though it names no revision");
                Compat.JarId early = new Compat.JarId("6.1", "e".repeat(40), "windows", "52".repeat(32));
                check(Compat.byBuild(root, early) == null, "an early-access 6.1 (another revision): no official pack, automap builds one");
                check(Compat.byBuild(root, new Compat.JarId("6.1", Compat.RELEASE_REV.get("6.1"), "macos", "53".repeat(32))) == null, "the release revision on another platform: not this pack");
                fakePack(maps, "windows-6.1-94a90411-auto1", "windows-6.1-94a90411", "51".repeat(32), Compat.RELEASE_REV.get("6.1"));
                fakePack(maps, "windows-6.1-eeeeeeee-auto1", "windows-6.1-eeeeeeee", "52".repeat(32), "e".repeat(40));
                check(Automap.dropSuperseded(root, early).isEmpty(), "the early-access build's own map stays");
                check(Automap.superseded(root, release, Compat.select(root, release)) && !Automap.superseded(root, early, Compat.select(root, early)),
                    "a map automap built for the re-packed release jar is to be replaced by the official pack's copy, early access's isn't");
                check(Automap.dropSuperseded(root, release).isEmpty(), "it stays while no copy names the jar");
                fakePack(maps, "windows-6.1-map1-local", "windows-6.1", "51".repeat(32), null);
                check(Automap.dropStaleAliases(root, release).isEmpty(), "the copy stays beside ours for the same jar");
                check(Automap.dropSuperseded(root, release).equals(List.of("windows-6.1-94a90411-auto1")) && Files.isDirectory(maps.resolve("windows-6.1-eeeeeeee-auto1")),
                    "once the copy is in place ours goes");
                check(Compat.select(root, release).target().packId().equals("windows-6.1-map1-local"), "then Patchbay picks the official pack's copy");
            } finally {
                if (before == null) System.clearProperty("launcher.data"); else System.setProperty("launcher.data", before);
                rmTree(root);
            }
        }

        /** The short line under a mod that can't load is BML's reason as it says it; a mod failing for a helper sits under it. */
        static void cantLoadTest() {
            String log = """
                PREPARE_FAILED: Selected mods can't load:
                  Audio Clip: Detect Key (detect-key) isn't available on Bitwig 6.1-94a90411 (needs Framework: Menus (menus), which isn't available on this version). Untick Audio Clip: Detect Key.
                  Pin Track (pin-track) isn't available on Bitwig 6.1-94a90411 (made for Bitwig 6.1.7 on Windows, and it uses buZ.beI(ILjava/util/List;)V and 3 more, which the map can't translate to Bitwig 6.1-94a90411 for Windows). Untick Pin Track.
                  Stems (stems) isn't available on Bitwig 6.1-94a90411 (needs Audio Clip: Detect Key (detect-key), which isn't available on this version). Untick Stems.
                  Framework: Menus (menus) isn't available on Bitwig 6.1-94a90411 (made for Bitwig 6.1.4 on Windows, and it uses GJD and 45 more, which the map can't translate to Bitwig 6.1-94a90411 for Windows). Untick Framework: Menus.
                  Other (other) isn't available on Bitwig 6.1-94a90411 (needs Gone (gone), which isn't available on this version). Untick Other.
                """;
            Map<String, String> f = Doctor.failures(log);
            String[] w = cantLoadWhy(f.get("pin-track"));
            check(w != null && w[0].equals("6.1-94a90411") && w[1].equals("made for Bitwig 6.1.7 on Windows, and it uses buZ.beI(ILjava/util/List;)V and 3 more, which the map can't translate to Bitwig 6.1-94a90411 for Windows"),
                "the reason inside BML's brackets, word for word: " + (w == null ? null : w[1]));
            check(cantLoadWhy("Bitwig closed: some crash") == null, "other words: no reason taken out");
            check(cantLoadOrder(f).toString().equals("{pin-track=0, menus=0, detect-key=1, stems=2, other=0}"), "failing by themselves first, the rest under the helper they need: " + cantLoadOrder(f));
        }

        /** Finding Bitwig on Windows (list of installed programs) and checking a Bitwig the user picks. */
        static void bitwigFindTest() throws IOException {
            String reg = """

                HKEY_LOCAL_MACHINE\\SOFTWARE\\Microsoft\\Windows\\CurrentVersion\\Uninstall\\{AAA}
                    DisplayName    REG_SZ    Bitwig Studio
                    DisplayVersion    REG_SZ    5.3.13
                    InstallLocation    REG_SZ    C:\\Program Files\\Bitwig Studio\\
                    UninstallString    REG_EXPAND_SZ    MsiExec.exe /X{AAA}

                HKEY_LOCAL_MACHINE\\SOFTWARE\\Microsoft\\Windows\\CurrentVersion\\Uninstall\\Other
                    DisplayName    REG_SZ    Not Bitwig
                    InstallLocation    REG_SZ    E:\\Other

                HKEY_LOCAL_MACHINE\\SOFTWARE\\WOW6432Node\\Microsoft\\Windows\\CurrentVersion\\Uninstall\\{BBB}
                    DisplayIcon    REG_SZ    "D:\\Bitwig Studio\\Bitwig Studio.exe",0
                    DisplayName    REG_SZ    Bitwig Studio 6
                    DisplayVersion    REG_SZ    6.1.10
                    InstallLocation    REG_SZ\s\s\s\s
                    UninstallString    REG_EXPAND_SZ    MsiExec.exe /X{BBB}

                HKEY_CURRENT_USER\\SOFTWARE\\Microsoft\\Windows\\CurrentVersion\\Uninstall\\Old
                    DisplayName    REG_SZ    Bitwig Studio
                    DisplayVersion    REG_SZ    4.4
                    UninstallString    REG_SZ    "F:\\Apps\\BWS\\uninstall.exe" /S
                    InstallLocation    REG_SZ    """;
            List<Path> found = Platform.registryBitwigs(reg);
            check(found.equals(List.of(Path.of("D:/Bitwig Studio/Bitwig Studio.exe"), Path.of("C:/Program Files/Bitwig Studio/Bitwig Studio.exe"), Path.of("F:/Apps/BWS/Bitwig Studio.exe"))),
                "registry: newest first; InstallLocation, else DisplayIcon's folder (WOW6432Node), else the uninstaller's; others and MsiExec skipped: " + found);
            check(List.copyOf(Platform.registryBitwigVersions(reg).values()).equals(List.of("6.1.10", "5.3.13", "4.4")), "registry: each Bitwig with its version, for the pick between installed ones");
            check(Platform.registryBitwigs("ERROR: The system was unable to find the specified registry key or value.").isEmpty(), "registry: a missing key, nothing");
            Path root = Files.createTempDirectory("bitwig-pick");
            String data = System.getProperty("launcher.data"), bmls = System.getProperty("launcher.bmlsettings");
            try {
                Path win = Files.createDirectories(root.resolve("D/Bitwig Studio/bin")).getParent();
                Files.writeString(win.resolve("Bitwig Studio.exe"), "");
                check(Platform.bitwigOfChoice("windows", win.resolve("Bitwig Studio.exe")) == null, "windows: an exe without bin/bitwig.jar is refused");
                Files.writeString(win.resolve("bin/bitwig.jar"), "");
                check(win.resolve("Bitwig Studio.exe").equals(Platform.bitwigOfChoice("windows", win.resolve("Bitwig Studio.exe")))
                    && win.resolve("Bitwig Studio.exe").equals(Platform.bitwigOfChoice("windows", win)), "windows: the exe, or its folder");
                Path app = Files.createDirectories(root.resolve("X/Bitwig Studio.app/Contents/Java")).getParent().getParent();
                check(Platform.bitwigOfChoice("macos", app) == null, "macos: an app without Contents/Java/bitwig.jar is refused");
                Files.writeString(app.resolve("Contents/Java/bitwig.jar"), "");
                check(app.resolve("Contents/MacOS/BitwigStudio").equals(Platform.bitwigOfChoice("macos", app)), "macos: the .app, kept as its executable (Patchbay's form)");
                Path lin = Files.createDirectories(root.resolve("bw/bin")).getParent();
                Files.writeString(lin.resolve("bin/bitwig.jar"), "");
                check(Platform.bitwigOfChoice("linux", lin) == null, "linux: a folder without bitwig-studio is refused");
                Files.writeString(lin.resolve("bitwig-studio"), "");
                check(lin.resolve("bitwig-studio").equals(Platform.bitwigOfChoice("linux", lin)) && lin.resolve("bitwig-studio").equals(Platform.bitwigOfChoice("linux", lin.resolve("bitwig-studio"))),
                    "linux: the folder or its bitwig-studio");
                System.setProperty("launcher.data", root.resolve("data").toString());
                System.setProperty("launcher.bmlsettings", root.resolve("bml").toString());
                Files.createDirectories(root.resolve("bml"));
                Files.writeString(root.resolve("bml/bml.properties"), "mods.disabled=a-mod\nbitwig.executable=/nowhere/Bitwig\n");
                check(Platform.chosenBitwig() == null, "a chosen Bitwig that is gone counts as none");
                Platform.chooseBitwig(lin.resolve("bitwig-studio"));
                Properties p = new Properties();
                try (InputStream in = Files.newInputStream(root.resolve("bml/bml.properties"))) { p.load(in); }
                check(lin.resolve("bitwig-studio").toString().equals(p.getProperty("bitwig.executable")) && "a-mod".equals(p.getProperty("mods.disabled"))
                    && lin.resolve("bitwig-studio").toString().equals(I18n.setting("bitwig")) && lin.resolve("bitwig-studio").equals(Platform.chosenBitwig()),
                    "the pick goes into Patchbay's bml.properties (its other settings kept) and the launcher's own");
                Files.delete(root.resolve("bml/bml.properties"));
                check(lin.resolve("bitwig-studio").equals(Platform.chosenBitwig()), "Patchbay's settings gone: the launcher's own pick");
            } finally {
                if (data == null) System.clearProperty("launcher.data"); else System.setProperty("launcher.data", data);
                if (bmls == null) System.clearProperty("launcher.bmlsettings"); else System.setProperty("launcher.bmlsettings", bmls);
                rmTree(root);
            }
        }

        /** Patchbay's map choice (stock MapPackCatalog): the one pack for the jar's hash. A re-packed jar's build pack (byBuild): revision, then a unique patch version. */
        /** A mod made for 6.1.7 with a 6.2 variant: native on 6.2 through the variant, translated on 6.2 without it. */
        static void variantTest() throws IOException {
            Path dir = Files.createTempDirectory("variant");
            try {
                String m = "{\"mod\":{\"id\":\"x\",\"name\":\"X\",\"version\":\"1\"},\"built_against\":{\"bitwig_version\":\"%s\",\"platform\":\"macos\",\"architecture\":\"universal\"}}";
                Files.writeString(dir.resolve("mod.json"), m.formatted("6.1.7"));
                Files.createDirectories(dir.resolve("variants/macos-6.2-Beta-1"));
                Files.writeString(dir.resolve("variants/macos-6.2-Beta-1/mod.json"), m.formatted("6.2-Beta-1"));
                Mods.Info info = Mods.localInfo(dir);
                check(info != null && info.variants().size() == 1 && "6.2-Beta-1".equals(info.variants().get(0).builtFor()), "the variant's manifest is read: " + info);
                Compat.Build b617 = new Compat.Build("macos-6.1.7", "6.1.7", "macos", null, null), b62 = new Compat.Build("macos-6.2-Beta-1", "6.2-Beta-1", "macos", null, null);
                Compat.Target t = new Compat.Target("6.2-Beta-1", "macos", "p", b62, List.of(b617, b62), Set.of("macos-6.1.7"), null);
                check(Mods.verdict(t, "6.2-Beta-1", "macos", info).state() == Compat.State.NATIVE, "the variant wins on 6.2");
                check(mapName(new Compat.JarId("6.2 Beta 1", "f".repeat(40), "macos", "")).equals("macos-6.2-Beta-1-auto1")
                    && mapName(new Compat.JarId("6.1.10", "f".repeat(40), "windows", "")).equals("windows-6.1.10-auto1"), "the released pack's name for a beta and a release");
                Mods.Info root = new Mods.Info("X", "", "", List.of(), "6.1.7", "macos", "universal", List.of());
                check(Mods.verdict(t, "6.2-Beta-1", "macos", root).state() == Compat.State.TRANSLATED, "the root alone is translated");
            } finally {
                try (var walk = Files.walk(dir)) { walk.sorted(Comparator.reverseOrder()).forEach(p -> p.toFile().delete()); }
            }
        }

        static void compatSelectTest() throws IOException {
            Path root = Files.createTempDirectory("compat-select"), maps = root.resolve("maps");
            String r1 = "1".repeat(40), r2 = "2".repeat(40), r3 = "3".repeat(40);
            try {
                fakePack(maps, "macos-6.1.7-map1", "macos-6.1.7", "aa".repeat(32), null);
                fakePack(maps, "macos-6.1.8-auto1", "macos-6.1.8", "bb".repeat(32), r1);
                fakePack(maps, "macos-6.1-map1", "macos-6.1", "cc".repeat(32), null);
                fakePack(maps, "windows-6.1.9-auto1", "windows-6.1.9", "dd".repeat(32), r2);
                Compat.Selected s = Compat.select(root, new Compat.JarId("6.1.7", r3, "macos", "aa".repeat(32)));
                check(s != null && s.target().packId().equals("macos-6.1.7-map1") && s.chosenBy().equals("SHA-256"), "1. the pack for the jar's exact hash");
                s = Compat.select(root, new Compat.JarId("6.1.8", r1, "macos", "ee".repeat(32)));
                check(s == null, "2. a re-packed jar: no pack names its hash, so Patchbay picks none (as stock BML)");
                Compat.Target b = Compat.byBuild(root, new Compat.JarId("6.1.8", r1, "macos", "ee".repeat(32)));
                check(b != null && b.packId().equals("macos-6.1.8-auto1"), "2. its build's pack: the one naming its revision");
                check(Compat.byBuild(root, new Compat.JarId("6.1.9", r2, "macos", "ee".repeat(32))) == null, "2. a revision on another platform doesn't count");
                b = Compat.byBuild(root, new Compat.JarId("6.1.7", r3, "macos", "ee".repeat(32)));
                check(b != null && b.packId().equals("macos-6.1.7-map1"), "3. no revision anywhere: the one pack for exact version 6.1.7");
                check(Compat.byBuild(root, new Compat.JarId("6.1", r3, "macos", "ee".repeat(32))) == null, "3. version 6.1 (early access too) alone picks nothing: fail-closed");
                check(Compat.byBuild(root, new Compat.JarId("6.1.8", r3, "macos", "ee".repeat(32))) == null, "3. a pack naming another revision isn't picked by version");
                fakePack(maps, "macos-6.1.7-other", "macos-6.1.7", "ff".repeat(32), null);
                check(Compat.byBuild(root, new Compat.JarId("6.1.7", r3, "macos", "ee".repeat(32))) == null, "3. two official packs for version 6.1.7: none");
                fakePack(maps, "macos-6.1.8-auto2", "macos-6.1.8", "ab".repeat(32), r1);
                check(Compat.byBuild(root, new Compat.JarId("6.1.8", r1, "macos", "ee".repeat(32))) == null, "2. two of ours for one revision: none");
                fakePack(maps, "macos-6.1.8-map1", "macos-6.1.8", "ac".repeat(32), null);
                b = Compat.byBuild(root, new Compat.JarId("6.1.8", r1, "macos", "ee".repeat(32)));
                check(b != null && b.packId().equals("macos-6.1.8-map1"), "an official pack of the version before ours naming the revision");
                rmTree(maps.resolve("macos-6.1.8-map1"));
                s = Compat.select(root, new Compat.JarId("6.1.7", r3, "macos", "aa".repeat(32)));
                Compat.JarId j610 = new Compat.JarId("6.1.10", r2, "macos", "ab".repeat(32));
                Compat.Verdict none = Compat.check(null, "6.1.10", "macos", "6.1.7", "macos", "universal");
                check(none.state() == Compat.State.NO_MAP && !none.reason().isEmpty(), "no map for the Bitwig yet: no verdict on the mod (not \"not compatible\"): " + none.reason());
                check(Compat.check(null, null, "macos", "6.1.7", "macos", "universal").state() == Compat.State.UNKNOWN, "Bitwig unknown: still no verdict");
                check(needsMap(j610, List.of("6.1.7"), null, null), "no map picked for the jar: the launcher gets one by itself");
                check(!needsMap(j610, List.of("6.1.7"), s, null), "a map picked: nothing to get");
                check(!needsMap(j610, List.of(), null, null), "a Patchbay without maps: nothing to get");
                check(!needsMap(null, List.of("6.1.7"), null, null), "no readable jar: nothing to get");
                check(!needsMap(j610, List.of("6.1.7"), null, "ab".repeat(32)) && needsMap(j610, List.of("6.1.7"), null, "cd".repeat(32)),
                    "failed for this jar: not tried again by itself (a new jar is)");
                check(new Compat.JarId("6.1.8", r1, "linux", "").key().equals("linux-6.1.8") && new Compat.JarId("6.1", r1, "macos", "").key().equals("macos-6.1-11111111"),
                    "a generated map is named after the jar: the revision joins a version without a patch number");
                // Windows and Linux, checked on any computer: where the jar is, which automap runs, which pack a map comes from
                Path winExe = Path.of("/C/Program Files/Bitwig Studio/Bitwig Studio.exe"), linExe = Path.of("/opt/bitwig-studio/bitwig-studio");
                check(Platform.jarTries("windows", null, winExe, "/home/u").equals(List.of(Path.of("/C/Program Files/Bitwig Studio/bin/bitwig.jar"))), "windows: bitwig.jar in bin beside Bitwig Studio.exe");
                check(Platform.jarTries("windows", null, null, "/home/u").isEmpty(), "windows without a Bitwig: no jar to try");
                check(Platform.windowsBitwigBin(winExe).equals(Path.of("/C/Program Files/Bitwig Studio/bin")), "windows: the preparer is given the bin folder launch-bitwig.cmd gives it");
                check(Platform.jarTries("linux", Path.of("/home/u/bw/bitwig-studio"), null, "/home/u").equals(List.of(Path.of("/home/u/bw/bin/bitwig.jar"), linExe.resolveSibling("bin").resolve("bitwig.jar"))),
                    "linux: the chosen Bitwig's bin, then /opt/bitwig-studio/bin");
                check(Platform.jarTries("macos", Path.of("/X/Bitwig Studio.app/Contents/MacOS/BitwigStudio"), null, "/Users/u").get(0).equals(Path.of("/X/Bitwig Studio.app/Contents/Java/bitwig.jar")),
                    "macos: the chosen app's Contents/Java first");
                check(Automap.shippedRuns("linux", "amd64") && !Automap.shippedRuns("linux", "aarch64") && Automap.shippedRuns("windows", "aarch64") && Automap.shippedRuns("macos", "aarch64"),
                    "automap ships for macOS, Windows (Arm runs the x86-64 one) and x86-64 Linux; not Arm Linux");
                check(Automap.sourcePack(root, new Compat.JarId("6.1.10", r3, "windows", "ee".repeat(32)), Set.of()) == null, "only our windows-6.1.9-auto1: no official pack to build a Windows map from");
                fakePack(maps, "windows-6.1.7-map1", "windows-6.1.7", "a7".repeat(32), null);
                Path winSrc = Automap.sourcePack(root, new Compat.JarId("6.1.10", r3, "windows", "ee".repeat(32)), Set.of());
                check(winSrc != null && winSrc.getFileName().toString().equals("windows-6.1.7-map1"), "a Windows map is built from an official Windows pack, not our newer one: " + winSrc);
                check(Automap.sourcePack(root, new Compat.JarId("6.1.10", r3, "linux", "ee".repeat(32)), Set.of()) == null, "no Linux pack: nothing to build a Linux map from");
                Path from = Files.createDirectories(root.resolve("moving").resolve("a")), to = root.resolve("moving").resolve("b");
                Files.writeString(from.resolve("f"), "x");
                moveFolder(from, to);
                check(Files.isRegularFile(to.resolve("f")) && !Files.exists(from), "a new folder is renamed (tried again while Windows holds it)");
                String err = "Couldn't write /Users/someone/Library/Application Support/PatchbayLauncher/installs/BML-0.36/maps/.download-123/macos-6.1.10-auto1_map.zip: denied";
                check(shortPaths(err).equals("Couldn't write /Users/…/.download-123/macos-6.1.10-auto1_map.zip: denied"), "a long path is cut in the middle: " + shortPaths(err));
                check(shortPaths("C:\\Users\\someone\\AppData\\Roaming\\PatchbayLauncher\\installs\\maps\\x.zip is busy").equals("C:\\Users\\…\\maps\\x.zip is busy"), "a Windows path too");
                check(shortPaths("see /tmp/a.zip and/or this").equals("see /tmp/a.zip and/or this"), "short paths and words with a slash stay");
                // a map is built from the newest official pack at or below the jar's version, never from ours
                Path src = Automap.sourcePack(root, new Compat.JarId("6.1.9", r3, "macos", "ee".repeat(32)), Set.of());
                check(src != null && src.getFileName().toString().equals("macos-6.1.7-map1"), "built from the newest official pack below, not our 6.1.8: " + src);
                fakePack(maps, "macos-6.1.8-map1", "macos-6.1.8", "ac".repeat(32), null);
                src = Automap.sourcePack(root, new Compat.JarId("6.1.9", r3, "macos", "ee".repeat(32)), Set.of());
                check(src != null && src.getFileName().toString().equals("macos-6.1.8-map1"), "the newest official pack below: " + src);
                // ours beside an official pack for the same build (same jar, or same patch version) is removed; others stay
                fakePack(maps, "macos-6.1.10-auto1", "macos-6.1.10", "10".repeat(32), r1);
                fakePack(maps, "macos-6.1.10-map1", "macos-6.1.10", "10".repeat(32), null);
                fakePack(maps, "windows-6.1.7-auto1", "windows-6.1.7", "b7".repeat(32), null);
                String before = System.getProperty("launcher.data");
                System.setProperty("launcher.data", root.toString()); // deleteTree stays inside the launcher's folder
                List<String> gone;
                try { gone = Automap.dropSuperseded(root, null); }
                finally { if (before == null) System.clearProperty("launcher.data"); else System.setProperty("launcher.data", before); }
                check(gone.containsAll(List.of("macos-6.1.10-auto1", "macos-6.1.8-auto1", "macos-6.1.8-auto2", "windows-6.1.7-auto1")) && gone.size() == 4
                    && Files.isDirectory(maps.resolve("windows-6.1.9-auto1")) && Files.isDirectory(maps.resolve("macos-6.1.10-map1")), "ours dropped where an official map exists: " + gone);
                s = Compat.select(root, new Compat.JarId("6.1.10", r1, "macos", "10".repeat(32)));
                check(s != null && s.target().packId().equals("macos-6.1.10-map1"), "then Patchbay picks the official map (two for one jar would stop it)");
                src = Automap.sourcePack(root, new Compat.JarId("6.0.5", r3, "macos", "ee".repeat(32)), Set.of());
                check(src != null && src.getFileName().toString().equals("macos-6.1-map1"), "a jar older than every pack: the oldest above: " + src);
                src = Automap.sourcePack(root, new Compat.JarId("6.1.9", r3, "macos", "ee".repeat(32)), Set.of("cc".repeat(32)));
                check(src != null && src.getFileName().toString().equals("macos-6.1-map1"), "a pack whose jar is kept wins over a nearer one without: " + src);
                Path sums = root.resolve("SHA256SUMS");
                Files.writeString(sums, "ab".repeat(32) + "  linux-6.1.8-auto1_map.zip\n" + "cd".repeat(32) + " *linux-6.1.7-auto1_map.zip\n");
                check(("cd".repeat(32)).equals(Automap.sumOf(sums, "linux-6.1.7-auto1_map.zip")) && Automap.sumOf(sums, "linux-6.1.9-auto1_map.zip") == null, "SHA256SUMS lines read");
            } finally {
                try (Stream<Path> w = Files.walk(root)) { for (Path f : w.sorted(Comparator.reverseOrder()).toList()) Files.delete(f); }
            }
        }

        /** httpText against a local server: an answer is kept with its ETag, a 304 reuses it, a new ETag replaces it; then the index answers API questions. */
        static void httpCacheAndIndexTest() throws IOException {
            String before = System.getProperty("launcher.data"), beforeIndex = System.getProperty("launcher.index");
            Path tmp = Files.createTempDirectory("launcher-http-test");
            System.setProperty("launcher.data", tmp.toString());
            String[] served = { "\"v1\"", "one" }, index = { "" };
            List<String> seen = Collections.synchronizedList(new ArrayList<>());
            com.sun.net.httpserver.HttpServer server = com.sun.net.httpserver.HttpServer.create(new java.net.InetSocketAddress("127.0.0.1", 0), 0);
            server.createContext("/a", x -> {
                String match = x.getRequestHeaders().getFirst("If-None-Match");
                boolean same = served[0].equals(match);
                seen.add((same ? "304 " : "200 ") + match + " " + x.getRequestHeaders().getFirst("If-Modified-Since"));
                x.getResponseHeaders().set("ETag", served[0]);
                x.getResponseHeaders().set("Last-Modified", "Sat, 05 Dec 2026 10:00:00 GMT");
                byte[] b = served[1].getBytes(StandardCharsets.UTF_8);
                x.sendResponseHeaders(same ? 304 : 200, same ? -1 : b.length);
                if (!same) x.getResponseBody().write(b);
                x.close();
            });
            server.createContext("/index.json", x -> {
                byte[] b = index[0].getBytes(StandardCharsets.UTF_8);
                x.sendResponseHeaders(200, b.length);
                x.getResponseBody().write(b);
                x.close();
            });
            server.start();
            String base = "http://127.0.0.1:" + server.getAddress().getPort();
            try {
                check(httpText(base + "/a").equals("one") && seen.equals(List.of("200 null null")), "the first answer is fetched: " + seen);
                check(httpText(base + "/a").equals("one") && seen.size() == 1, "asked again within five minutes, the kept answer is used");
                pause(); refreshNow();
                check(httpText(base + "/a").equals("one") && seen.get(1).equals("304 \"v1\" Sat, 05 Dec 2026 10:00:00 GMT"), "then GitHub is asked with the ETag and date, and 304 reuses the kept answer: " + seen);
                served[0] = "\"v2\""; served[1] = "two";
                pause(); refreshNow();
                check(httpText(base + "/a").equals("two") && seen.get(2).startsWith("200 \"v1\""), "a changed ETag brings the new answer");
                pause(); refreshNow();
                check(httpText(base + "/a").equals("two") && seen.get(3).startsWith("304 \"v2\""), "and the new ETag is kept");

                String rel = "{\"tag_name\":\"%s\",\"html_url\":\"https://x\",\"published_at\":\"2026-01-0%s\",\"prerelease\":%s,\"body\":\"notes %s\",\"assets\":[{\"name\":\"m-1.0.%s.zip\",\"browser_download_url\":\"https://x/m.zip\",\"download_count\":4}]}";
                java.util.function.Function<java.time.Instant, String> made = at -> "{\"format\":1,\"generated_at\":\"" + at.truncatedTo(java.time.temporal.ChronoUnit.SECONDS) + "\","
                    + "\"list\":{\"sources\":[{\"group\":\"mods\",\"repo\":\"o/r\"}]},\"topics\":{\"patchbay-mod\":{\"items\":[{\"full_name\":\"o/r\",\"archived\":false,\"fork\":false}]}},"
                    + "\"repos\":{\"O/R\":{\"info\":{\"owner\":{\"login\":\"O\"},\"description\":\"What it is\",\"pushed_at\":\"2026-11-30T00:00:00Z\",\"stargazers_count\":5,\"license\":null},"
                    + "\"releases\":[" + String.format(rel, "v3", 3, true, 3, 3) + "," + String.format(rel, "v2", 2, false, 2, 2) + "," + String.format(rel, "v1", 1, false, 1, 1) + "],"
                    + "\"tree\":{\"truncated\":false,\"tree\":[{\"path\":\"m/mod.json\",\"type\":\"blob\",\"sha\":\"s\",\"size\":1}]}},"
                    + "\"d/e\":{\"info\":{\"owner\":{\"login\":\"d\"}},\"tree\":{\"truncated\":false,\"tree\":[]}}}}";
                index[0] = made.apply(java.time.Instant.now());
                System.setProperty("launcher.index", base + "/index.json");
                pause(); refreshNow();
                String api = "https://api.github.com/";
                check(Index.parse(index[0]) != null && "What it is".equals(Sources.repoInfo("o/r").description()) && Sources.repoInfo("o/r").stars() == 5,
                    "a repository's card comes from the index (its name in any case), without asking GitHub");
                List<Object> page2 = Mods.Json.array(Mods.Json.parse(httpText(api + "repos/o/r/releases?per_page=2&page=2")));
                check(page2.size() == 1 && "v1".equals(Mods.Json.text(Mods.Json.object(page2.get(0)), "tag_name")), "the index's releases are paged as the API pages them");
                check(Mods.parseCatalog(webReleases("o/r"), "o/r").get("m").added().startsWith("2026-01-01"), "the release list comes from the index, first release date included");
                check(httpText(api + "repos/o/r/releases/latest").contains("\"v2\"") && httpText(api + "repos/o/r/releases/tags/v1").contains("notes 1"),
                    "latest skips prereleases; a release by tag has its notes");
                check(Mods.modFolders("o/r", null).equals(Set.of("m")) && httpText(api + "search/repositories?q=topic:patchbay-mod&sort=updated&per_page=100").contains("o/r")
                    && httpText("https://raw.githubusercontent.com/" + Sources.LIST_REPO + "/HEAD/sources.json").contains("o/r"), "trees, the topic search and the author's list come from the index");
                check(Index.answer(api + "repos/someone/else") == null && Index.answer(api + "repos/d/e/releases?per_page=100") == null && Index.releases("d/e") == null
                    && Index.answer(api + "search/repositories?q=topic:other") == null, "what the index doesn't hold is asked of GitHub as before");
                check(Index.answer(api + "repos/" + SelfUpdate.REPO + "/releases/latest") == null && Index.releases(SelfUpdate.REPO) == null
                    && Index.releases(Sources.patchbay().repo()) == null && Index.answer(api + "repos/" + Sources.patchbay().repo() + "/releases?per_page=100") == null,
                    "the launcher's and Patchbay's releases are always read from GitHub, never from the index");
                index[0] = made.apply(java.time.Instant.now().minusSeconds(7 * 3600));
                pause(); refreshNow();
                check(Index.answer(api + "repos/o/r") == null, "an index older than six hours isn't used");
                System.setProperty("launcher.index", "http://127.0.0.1:1/index.json");
                index[0] = made.apply(java.time.Instant.now());
                pause(); refreshNow();
                check(Index.answer(api + "repos/o/r") == null, "nor is an index that can't be had (the last one kept was stale)");
                boolean refused = false;
                try { Index.parse(index[0].replace("\"format\":1", "\"format\":2")); } catch (RuntimeException e) { refused = true; }
                check(refused, "an index in a format this launcher doesn't know is refused");
            } finally {
                server.stop(0);
                if (before == null) System.clearProperty("launcher.data"); else System.setProperty("launcher.data", before);
                if (beforeIndex == null) System.clearProperty("launcher.index"); else System.setProperty("launcher.index", beforeIndex);
                refreshNow(); // the test's index is not used after it
            }
        }

        private static void pause() { try { Thread.sleep(5); } catch (InterruptedException e) { Thread.currentThread().interrupt(); } }

        static void listCacheTest() throws IOException {
            String before = System.getProperty("launcher.data");
            Path tmp = Files.createTempDirectory("launcher-cache-test");
            System.setProperty("launcher.data", tmp.toString());
            try {
                List<Mods.Available> mods = List.of(new Mods.Available("m", "1.2.0", "https://x/m.zip", null, "o/r", "https://x", "2026-01-02", "notes", 7, "2025-01-01"));
                ListCache.save("mods", Sources.MODS, mods, Map.of("removed", List.of("gone"), "withdrawn", Map.of("bad", "broken")));
                ListCache.Kept<Mods.Available> k = ListCache.read("mods", Sources.MODS, Mods.Available.class);
                check(k != null && k.items().equals(mods) && ListCache.set(k.extra().get("removed")).equals(Set.of("gone"))
                    && ListCache.texts(k.extra().get("withdrawn")).equals(Map.of("bad", "broken")) && System.currentTimeMillis() - k.saved() < 60_000,
                    "the mod catalogue is kept between runs and read back as it was");
                Themes.File bte = new Themes.File("t/a.bte", "abc", 12);
                List<Themes.Item> themes = List.of(new Themes.Item("o/t", "A", "t", bte, List.of(bte, new Themes.File("t/a.png", "def", 34)), null));
                ListCache.save("themes", Sources.THEMES, themes, Map.of());
                ListCache.Kept<Themes.Item> kt = ListCache.read("themes", Sources.THEMES, Themes.Item.class);
                check(kt != null && kt.items().equals(themes), "the theme list is kept with its files");
                Path f = ListCache.file("mods");
                Map<String, Object> root = Mods.Json.object(Mods.Json.parse(Files.readString(f)));
                root.put("sources", List.of("someone/else *.zip"));
                Files.writeString(f, Mods.Json.write(root));
                check(ListCache.read("mods", Sources.MODS, Mods.Available.class) == null, "a list kept for other sources is not used");
                Files.writeString(f, "{broken");
                check(ListCache.read("mods", Sources.MODS, Mods.Available.class) == null && ListCache.read("devices", Sources.DEVICES, Devices.Item.class) == null,
                    "a broken or missing kept list means fetching as before");
                long at = System.currentTimeMillis();
                String hhmm = java.time.format.DateTimeFormatter.ofPattern("HH:mm").format(java.time.Instant.ofEpochMilli(at).atZone(java.time.ZoneId.systemDefault()));
                check(ListCache.offlineNote(at).contains(hhmm), "offline, the kept list says when it is from");
                // the Sources cards: kept by repository, read back, fresh for a day or until Refresh
                Sources.RepoInfo info = new Sources.RepoInfo("o", "What it is", "2026-11-30", 12, "MIT");
                Map<String, Sources.KeptRepo> cards = Map.of("mods o/r", new Sources.KeptRepo(info, new Sources.Holds(3, false), at),
                    "themes o/list", new Sources.KeptRepo(null, new Sources.Holds(5, true), 0));
                ListCache.saveMap("repos", cards);
                check(ListCache.readMap("repos", Sources.KeptRepo.class).equals(cards), "the repositories' cards are kept and read back, without info too");
                Files.writeString(ListCache.file("repos"), "{broken");
                check(ListCache.readMap("repos", Sources.KeptRepo.class).isEmpty(), "broken kept cards are asked about again");
                long day = Sources.REPO_FRESH_MS;
                check(Sources.stale(null, at, 0) && !Sources.stale(cards.get("mods o/r"), at + day - 1, 0) && Sources.stale(cards.get("mods o/r"), at + day, 0)
                    && Sources.stale(cards.get("mods o/r"), at + 1, at + 1) && Sources.stale(cards.get("themes o/list"), at, 0),
                    "a kept card is fresh for a day, until Refresh, and a half one is asked about again");
                Sources.KeptRepo had = cards.get("mods o/r");
                check(Sources.merged(had, null, new Sources.Holds(-1, false), at) == null
                    && Sources.merged(had, null, new Sources.Holds(4, false), at + 5).equals(new Sources.KeptRepo(info, new Sources.Holds(4, false), 0))
                    && Sources.merged(had, info, new Sources.Holds(-1, false), at + 5).equals(new Sources.KeptRepo(info, new Sources.Holds(3, false), 0))
                    && Sources.merged(null, info, new Sources.Holds(2, false), at + 5).equals(new Sources.KeptRepo(info, new Sources.Holds(2, false), at + 5)),
                    "a failed answer keeps the kept card; a half one keeps the other half");
            } finally {
                if (before == null) System.clearProperty("launcher.data"); else System.setProperty("launcher.data", before);
                try (var walk = Files.walk(tmp)) { walk.sorted(Comparator.reverseOrder()).forEach(p -> p.toFile().delete()); }
            }
        }

        /** ⌘V and friends paste in text fields on macOS (Swing's own look only knows Ctrl). */
        static void editKeysTest() {
            Doctor.selfTest();
            UIDefaults d = new UIDefaults();
            InputMap im = new InputMap();
            d.put("TextField.focusInputMap", im);
            Theme.macEditKeys(d);
            int cmd = java.awt.event.InputEvent.META_DOWN_MASK;
            check(javax.swing.text.DefaultEditorKit.pasteAction.equals(im.get(KeyStroke.getKeyStroke('V', cmd))), "Cmd+V pastes");
            check(javax.swing.text.DefaultEditorKit.copyAction.equals(im.get(KeyStroke.getKeyStroke('C', cmd))), "Cmd+C copies");
            check(javax.swing.text.DefaultEditorKit.selectAllAction.equals(im.get(KeyStroke.getKeyStroke('A', cmd))), "Cmd+A selects all");
            check("polarity/bitwig-mods".equals(Sources.normalizeRepo("https://github.com/polarity/bitwig-mods")), "a pasted github.com link becomes owner/name");
            check("<table cellpadding='2'><tr><td><b>A</b></td><td><b>B</b></td></tr><tr><td>1</td><td>2</td></tr></table>".equals(SelfUpdate.whatsNewHtml("| A | B |\n|---|---|\n| 1 | 2 |")), "a Markdown table in release notes becomes a table");
            check("polarity/bitwig-mods".equals(Sources.normalizeRepo("github.com/polarity/bitwig-mods/")), "a link without https:// too");
            check(Themes.failedNote(List.of()).isEmpty() && Themes.failedNote(List.of("a/b: x")).contains("a/b: x"), "a theme source that can't be read is named");
        }

        /** A window rebuilt for a new look keeps the pending changes and what was fetched; the release check never holds Start. */
        static void windowStateTest() {
            PatchbayLauncher a = new PatchbayLauncher(), b = new PatchbayLauncher();
            a.pendingChanges = 3;
            a.bitwigSeen = true;
            a.releases = List.of(new Release("v1.0", "1.0", "https://x/a.zip", null));
            a.carryTo(b);
            check(b.pendingChanges == 3 && b.bitwigSeen && b.releases == a.releases, "a rebuilt window keeps the pending changes and the release list");
            a.checking = true;
            a.setBusy(false, "");
            check(!a.busy && a.bar.isVisible() && a.bar.isIndeterminate(), "the release check spins the bar without making the launcher busy");
            a.setBusy(true, "x");
            a.checkDone("");
            check(a.busy && a.bar.isVisible() && !a.checking, "the end of the release check leaves other work busy");
            a.frame.dispose();
            b.frame.dispose();
        }

        /** Menu lines, drop-down lists and rows drop their hover when the pointer leaves or the rows move under it. */
        static void hoverTest() throws Exception {
            check(!Theme.item("x", null, true, () -> { }).isOpaque() && !Theme.tick("x", true, on -> { }).isOpaque(),
                "a menu line is see-through: no box of its last hover stays behind");
            JComboBox<String> combo = new JComboBox<>(new String[] { "a", "b", "c" });
            combo.setUI(new Theme.FlatComboUI());
            combo.setSelectedIndex(1);
            JList<?> list = ((javax.swing.plaf.basic.ComboPopup) combo.getUI().getAccessibleChild(combo, 0)).getList();
            list.setSelectedIndex(2); // the pointer on the last line
            java.awt.event.MouseEvent out = new java.awt.event.MouseEvent(list, java.awt.event.MouseEvent.MOUSE_EXITED, 0, 0, 0, 0, 0, false);
            for (java.awt.event.MouseListener l : list.getMouseListeners()) l.mouseExited(out);
            check(list.getSelectedIndex() == 1, "a drop-down's list marks the chosen value again when the pointer leaves it");
            JTable table = new JTable(new javax.swing.table.DefaultTableModel(3, 1));
            int[] heard = { 0 };
            Theme.rehover(table, new java.awt.event.MouseAdapter() {
                @Override public void mouseExited(java.awt.event.MouseEvent e) { heard[0]++; }
            });
            ((javax.swing.table.DefaultTableModel) table.getModel()).removeRow(0);
            SwingUtilities.invokeAndWait(() -> { });
            check(heard[0] == 1, "rows changing under the pointer work the hover out again");
        }

        static void check(boolean ok, String what) {
            System.out.println((ok ? "ok    " : "FAIL  ") + what);
            if (!ok) System.exit(1);
        }
        static void run(String[] args) throws Exception {
            check(compareVersions("0.36.0-dev.14", "0.36.0-dev.9") > 0, "dev.14 > dev.9");
            check(compareVersions("0.36.0-dev.9+bitwig-6.1.7", "0.36.0-dev.13") < 0, "dev.9+meta < dev.13");
            check(compareVersions("1.0.0", "1.0.0-dev.3") > 0, "1.0.0 > 1.0.0-dev.3");
            check(compareVersions("0.37.0-dev.1", "0.36.0-dev.16") > 0, "0.37.0-dev.1 > 0.36.0-dev.16");
            check(compareVersions("0.36.0-dev.14", "0.36.0-dev.14") == 0, "equal versions");
            check(compareVersions("1.0.10", "1.0.9") > 0, "1.0.10 > 1.0.9 (a self-update offer from 1.0.9)");
            check(compareVersions("1.0.11", "1.0.10") > 0, "1.0.11 > 1.0.10");
            check(compareVersions("1.0.12", "1.0.11") > 0, "1.0.12 > 1.0.11");
            check(compareVersions("1.0.16", "1.0.15") > 0, "1.0.16 > 1.0.15");
            check(compareVersions("0.36.0-dev.17-fz.1", "0.36.0-dev.17") > 0 && compareVersions("0.36.0-dev.17-fz.2", "0.36.0-dev.17-fz.1") > 0
                && compareVersions("0.36.0-dev.18", "0.36.0-dev.17-fz.1") > 0, "fz builds sort above their stock version");
            check(compareVersions("1.0.0", "0.9.11") > 0 && compareVersions("0.9.11", "1.0.0") < 0, "1.0.0 > 0.9.11");
            List<Release> bml = List.of(new Release("0.36.0-dev.18", "0.36.0-dev.18", "https://x", null),
                new Release("0.36.0-dev.17-fz.1", "0.36.0-dev.17-fz.1", "https://x", null), new Release("0.36.0-dev.17", "0.36.0-dev.17", "https://x", null));
            check("0.36.0-dev.17-fz.1".equals(bmlToOffer(bml, null, null)) && "0.36.0-dev.17-fz.1".equals(bmlToOffer(bml, "0.36.0-dev.17", null)),
                "our BML is offered when none or a stock one is active");
            check(bmlToOffer(bml, "0.36.0-dev.17-fz.1", null) == null && bmlToOffer(bml, "0.36.0-dev.17", "0.36.0-dev.17-fz.1") == null
                && "0.36.0-dev.17-fz.1".equals(bmlToOffer(bml, "0.36.0-dev.16-fz.3", "0.36.0-dev.16-fz.4")), "our BML: not again when active or put off; a newer one asks again");
            check(Sources.BUILTIN.get(0).repo().equals("fatyzzz/Patchbay") && Sources.upstreamPatchbay("patchbay", "shaboogen-dev/Patchbay", null)
                && Sources.upstreamPatchbay("patchbay", "https://github.com/shaboogen-dev/Patchbay", Platform.releasePattern())
                && !Sources.upstreamPatchbay("patchbay", "shaboogen-dev/Patchbay", "BML-*-custom.zip") && !Sources.upstreamPatchbay("patchbay", "someone/Patchbay", null),
                "the old upstream Patchbay source moves to our fork");
            List<Sources.Source> pair = List.of(new Sources.Source("patchbay", Sources.PATCHBAY, "fatyzzz/Patchbay", "*", true, true),
                new Sources.Source("own", Sources.PATCHBAY, "o/Patchbay", "*", false, false), new Sources.Source("m", Sources.MODS, "o/m", "*.zip", false, true));
            List<Sources.Source> flipped = Sources.toggled(pair, "own", true);
            check(flipped != null && !flipped.get(0).enabled() && flipped.get(1).enabled() && flipped.get(2).enabled(), "a Patchbay source on turns the other one off");
            check(Sources.toggled(pair, "patchbay", false) == null && Sources.toggled(pair, "nothing", true) == null, "the only Patchbay source on can't go off");
            List<Sources.Source> modOff = Sources.toggled(pair, "m", false);
            check(modOff != null && !modOff.get(2).enabled() && modOff.get(0).enabled() && Sources.toggled(modOff, "m", true).equals(pair), "a mod source goes off and back on, the rest as it was");
            String json = "[{\"tag_name\": \"0.36.0-dev.9+bitwig-6.1.7\", \"assets\": [{\"browser_download_url\": "
                + "\"https://github.com/o/r/releases/download/0.36.0-dev.9%2Bbitwig-6.1.7/BML-0.36.0-dev.9-linux.zip\"},"
                + "{\"browser_download_url\": \"https://github.com/o/r/releases/download/0.36.0-dev.9%2Bbitwig-6.1.7/BML-0.36.0-dev.9-macos.zip\"}]},"
                + "{\"tag_name\":\"0.36.0-dev.16\",\"assets\":[{\"browser_download_url\":\"https://github.com/o/r/releases/download/0.36.0-dev.16/BML-0.36.0-dev.16-macos.zip\"},"
                + "{\"browser_download_url\":\"https://github.com/o/r/releases/download/0.36.0-dev.16/BML-0.36.0-dev.16-windows.zip\"}]},"
                + "{\"tag_name\":\"no-mac\",\"assets\":[]}]";
            List<Release> list = parseReleases(json, Sources.glob("BML-*-macos.zip"));
            check(list.size() == 2, "two macOS releases parsed");
            check(list.get(0).version().equals("0.36.0-dev.16") && list.get(0).url().endsWith("BML-0.36.0-dev.16-macos.zip"), "newest first, right URL");
            check(list.get(1).version().equals("0.36.0-dev.9"), "version comes from the file name");
            Object parsed = Mods.Json.parse("{\"a\":[1,2,{\"b\":\"x\\n\\u0041\\\"\"}],\"t\":true,\"n\":null,\"e\":{},\"l\":[]}");
            check("x\nA\"".equals(Mods.Json.text(Mods.Json.object(Mods.Json.array(Mods.Json.object(parsed).get("a")).get(2)), "b")), "JSON parser reads nesting and escapes");
            check(Mods.ASSET.matcher("pre-5-style-side-browser-0.2.0-dev.1.zip").matches(), "asset pattern: id with a digit");
            String one = "[{\"body\":\"- fixed\",\"assets\":[{\"name\":\"scale-fold-0.1.0.zip\",\"browser_download_url\":\"https://x/scale-fold-0.1.0.zip\"}]}]";
            String two = one.replace("}]}]", "},{\"name\":\"step-sequencer-0.1.0.zip\",\"browser_download_url\":\"https://x/step-sequencer-0.1.0.zip\"}]}]");
            check("- fixed".equals(Mods.parseCatalog(one, "t").get("scale-fold").notes()) && Mods.parseCatalog(two, "t").get("scale-fold").notes() == null,
                "a release's notes go to its mod only when it holds that mod alone");
            check(!Mods.ASSET.matcher("all-mods-2026-11-15.zip").matches() && !Mods.ASSET.matcher("SHA256SUMS.txt").matches(), "asset pattern: bundles and sums skipped");
            check(Platform.dockEntry(Path.of("/Applications/fatyzzz Launcher.app")).contains("<string>/Applications/fatyzzz Launcher.app</string>"), "Dock entry holds the app's path");
            check(Platform.inApplications(Path.of("/Applications/fatyzzz Launcher.app")) && !Platform.inApplications(Path.of("/Volumes/External/x/fatyzzz Launcher.app")), "Dock offered only from Applications");
            check("6.1.4".equals(Platform.cleanVersion("6.1.4.0")) && "6.1.7".equals(Platform.cleanVersion(" 6.1.7 (Build 123)")) && Platform.cleanVersion("n/a") == null, "Bitwig version read from Windows and macOS forms");
            check(Platform.releasePattern().equals("BML-*-" + (Platform.WINDOWS ? "windows" : Platform.LINUX ? "linux" : "macos") + ".zip"), "release file for this system: " + Platform.releasePattern());
            if (Platform.LINUX) {
                check(Platform.patchbaySettings().toString().endsWith("bml") && !Platform.patchbaySettings().toString().contains("Library"),
                    "Linux: Patchbay settings in the XDG config folder: " + Platform.patchbaySettings());
                String entry = Platform.desktopEntry(Path.of("/home/a b/x$y/fatyzzz-launcher"), Path.of("/i/p.png"));
                check(entry.contains("Exec=\"/home/a b/x\\\\$y/fatyzzz-launcher\"") && entry.contains("StartupWMClass=PatchbayLauncher"),
                    "Linux: menu entry quotes the script's path");
            }
            Sources.authorSeen("t/a", "mod:x", "MariusR");
            Sources.authorSeen("t/a", "mod:y", "MariusR");
            Sources.authorSeen("t/a", "device:z", "Someone");
            Sources.authorSeen("t/a", "mod:x", "MariusR"); // the same mod read again counts once
            check("MariusR".equals(Sources.authorOf("t/a")) && Sources.authorOf("t/none") == null,
                "a source's author: the one most of its mods and devices name; none until one is read");
            check(I18n.CODES.equals(java.util.List.of("en", "de", "fr")) && I18n.needs("A", "b", "1.0", null).contains("b"), "three languages, requirement note built");
            Path trees = Files.createTempDirectory("trees");
            Files.writeString(trees.resolve("a_folders.tree.json"), "{\"tree\":[{\"path\":\"one/mod.json\"},{\"path\":\"src/two/mod.json\"}]}");
            Files.writeString(trees.resolve("a_elsewhere.tree.json"), "{\"tree\":[{\"path\":\"src/two/mod.json\"},{\"path\":\"README.md\"}]}");
            check(Set.of("one").equals(Mods.modFolders("a/folders", trees.toString())) && Mods.modFolders("a/elsewhere", trees.toString()) == null,
                "a repository with no <id>/mod.json folders doesn't make its mods removed");
            Path inst = Files.createTempDirectory("inst"), fresh = Files.createTempDirectory("fresh");
            Files.writeString(inst.resolve("BUILD-INFO.json"), "{\"mods\":[{\"id\":\"kept\"},{\"id\":\"gone\"}]}");
            Files.createDirectories(inst.resolve("mods/kept"));
            Files.writeString(inst.resolve("mods/kept/mod.json"), "mine");
            for (String id : new String[] { "kept", "gone" }) {
                Files.createDirectories(fresh.resolve("mods").resolve(id));
                Files.writeString(fresh.resolve("mods").resolve(id).resolve("mod.json"), "fresh");
            }
            check(Mods.bundled(inst).equals(Set.of("kept", "gone")) && missingBundled(inst).equals(List.of("gone")),
                "the mods a Patchbay install came with are read from BUILD-INFO.json, missing ones found");
            check(copyMissingBundled(fresh, inst).equals(List.of("gone")) && "mine".equals(Files.readString(inst.resolve("mods/kept/mod.json")))
                && missingBundled(inst).isEmpty(), "restoring Patchbay's mods adds only the missing ones, nothing overwritten");
            {
                Map<String, Object> sound = Mods.Json.object(Mods.Json.parse("{\"mod\":{\"id\":\"a-mod\",\"version\":\"1.0.0\"},\"built_against\":{\"bitwig_version\":\"6.0\"},\"targets\":{}}"));
                Map<String, Object> noTargets = Mods.Json.object(Mods.Json.parse("{\"mod\":{\"id\":\"a-mod\",\"version\":\"1.0.0\"},\"built_against\":{\"bitwig_version\":\"6.0\"}}"));
                List<String[]> feed = parseFeed("<feed><entry><link rel=\"alternate\" href=\"https://github.com/o/r/releases/tag/v1%2B2\"/><updated>2026-01-02T03:04:05Z</updated></entry></feed>");
                List<Object> files = parseAssets("<ul><li class=\"Box-row\"><a href=\"/o/r/releases/download/v1/a-mod-0.1.0.zip\">x</a> sha256:" + "ab".repeat(32)
                    + " <relative-time datetime=\"2026-01-02T03:04:05Z\"></li><li class=\"Box-row\"><a href=\"/o/r/archive/refs/tags/v1.zip\">Source code</a></li></ul>");
                check(feed.size() == 1 && feed.get(0)[0].equals("v1%2B2") && feed.get(0)[1].startsWith("2026-01-02") && files.size() == 1
                    && Mods.parseCatalog(Mods.Json.write(List.of(Map.of("html_url", "p", "assets", files))), "o/r").get("a-mod").sha256().equals("ab".repeat(32)),
                    "release pages: the feed's tag and date, a file with its digest, no source archives");
                boolean notFeed = false;
                try { parseFeed("<html>sign in</html>"); } catch (IOException expected) { notFeed = true; }
                check(notFeed, "release pages: a page that is no feed is refused (the API is asked instead)");
                check(Mods.manifestFault(sound, "a-mod") == null && Mods.manifestFault(noTargets, "a-mod") != null && Mods.manifestFault(sound, "b-mod") != null
                    && Mods.manifestFault(null, "a-mod") != null, "manifest check: sound, no targets, wrong folder, unreadable");
                Map<String, Mods.Installed> have = Map.of("lib", new Mods.Installed("lib", "Lib", "1.2.0"));
                check(Mods.met(new Mods.Requirement("lib", "1.0.0"), have) && Mods.met(new Mods.Requirement("lib", null), have)
                    && !Mods.met(new Mods.Requirement("lib", "1.3.0"), have) && !Mods.met(new Mods.Requirement("gone", null), have), "requirement met: version, any, too old, absent");
            }
            {
                List<SidePanel.Entry> lists = Rows.smartLists(List.of(SidePanel.ALL, Rows.INSTALLED, Rows.UPDATES, Rows.PROBLEMS, Rows.NEW, SidePanel.FAVOURITES), key -> key.length());
                check(lists.stream().map(SidePanel.Entry::key).toList().equals(List.of(SidePanel.ALL, Rows.INSTALLED, Rows.UPDATES, Rows.PROBLEMS, Rows.NEW, SidePanel.FAVOURITES))
                    && lists.get(1).count() == Rows.INSTALLED.length(), "Devices and Themes: the smart lists in order, each with its count");
            }
            Map<String, Mods.Available> counted = Mods.parseCatalog("[{\"assets\":[{\"name\":\"a-mod-1.1.0.zip\",\"browser_download_url\":\"https://x/a\",\"download_count\":40}]},"
                + "{\"assets\":[{\"name\":\"a-mod-1.0.0.zip\",\"browser_download_url\":\"https://x/a0\",\"download_count\":2}]},"
                + "{\"assets\":[{\"name\":\"b-mod-1.0.0.zip\",\"browser_download_url\":\"https://x/b\"}]}]", "o/r");
            check(counted.get("a-mod").downloads() == 42 && counted.get("a-mod").version().equals("1.1.0") && counted.get("b-mod").downloads() == -1,
                "download counts add up over a mod's versions; none given means unknown, not 0");
            check(Store.shortCount(-1).isEmpty() && Store.shortCount(873).equals("873") && Store.shortCount(1200).equals("1.2k") && Store.shortCount(1000).equals("1k")
                && Store.shortCount(25_400).equals("25k") && Store.shortCount(3_400_000).equals("3.4M"), "download counts written short, unknown ones not at all");
            check(Store.columns(0) == 1 && Store.columns(Store.MIN_W) == 1 && Store.columns(2 * Store.MIN_W + Store.GAP) == 2
                && Store.columns(2 * Store.MIN_W + Store.GAP - 1) == 1 && Store.columns(1000) == 4, "the store grid has as many columns as cards fit");
            check(Categories.of("Piano Roll: Strum").equals("Piano Roll") && Categories.of("Browser: Hide").equals("Browser") && Categories.of("No Colon").equals("Other"),
                "a store card's category tag is what stands before the colon in the name");
            check(Store.aboutShown("Does a thing", "Notes", "Long Name", true, "Made").equals("Does a thing") && Store.aboutShown(" ", "\n## Fixes a bug\nmore", "Long Name", true, "Made").equals("Fixes a bug")
                && Store.aboutShown(null, null, "Long Name", true, "Made").equals("Long Name") && Store.aboutShown("", "", "Short", false, "Made").equals("Made"),
                "a card's text: description, else notes, else the full name when cut, else the made line");
            java.time.Instant now = java.time.Instant.parse("2026-12-04T12:00:00Z");
            check(Store.ago("2026-12-04T08:00:00Z", now).equals(t("today")) && Store.ago("2026-12-01T12:00:00Z", now).equals(t("{n} d").replace("{n}", "3"))
                && Store.ago("2026-11-13T00:00:00Z", now).equals(t("{n} w").replace("{n}", "3")) && Store.ago("2026-06-04T00:00:00Z", now).equals(t("{n} mo").replace("{n}", "6"))
                && Store.ago("2024-11-01T00:00:00Z", now).equals(t("{n} y").replace("{n}", "2")) && Store.ago("", now).isEmpty() && Store.ago("not a date", now).isEmpty(),
                "a card's last release written short, unknown ones not at all");
            check(Store.firstLine("\n# Title\n\nMore").equals("Title") && Store.firstLine(null).isEmpty() && Store.initials("Piano Roll").equals("PR"),
                "a card's description is the first line with something in it");
            // name, downloads, added, updated
            List<String[]> items = new ArrayList<>(List.of(new String[] { "b", "5", "2025-06-01", "2026-01-02" }, new String[] { "a", "-1", "", "" },
                new String[] { "c", "9", "2024-01-01", "2025-01-01" }, new String[] { "d", "5", "2026-02-01", "2026-03-01" }));
            java.util.function.Function<String, String> sorted = how -> {
                items.sort(Store.order(how, s -> Long.parseLong(s[1]), s -> s[2], s -> s[3], s -> s[0]));
                return items.stream().map(s -> s[0]).collect(java.util.stream.Collectors.joining());
            };
            check(sorted.apply("popular").equals("cbda") && sorted.apply("added").equals("dbca") && sorted.apply("updated").equals("dbca")
                && sorted.apply("name").equals("abcd"), "Browse's orders: date added, updated, popular, name, unknowns last");
            I18n.remember("selftestOrder", "");
            Store.SortBox orderBox = new Store.SortBox("selftestOrder", () -> { });
            check(orderBox.chosen().equals("added"), "Browse sorts by date added at first");
            orderBox.setSelectedIndex(3);
            check(orderBox.chosen().equals("name") && "name".equals(I18n.setting("selftestOrder")), "the chosen order is remembered");
            I18n.remember("selftestOrder", "");
            check(Mods.parseCatalog("[{\"published_at\":\"2026-02-01T00:00:00Z\",\"assets\":[{\"name\":\"e-mod-1.1.0.zip\",\"browser_download_url\":\"https://x/e-mod-1.1.0.zip\"}]},"
                + "{\"published_at\":\"2025-01-01T00:00:00Z\",\"assets\":[{\"name\":\"e-mod-1.0.0.zip\",\"browser_download_url\":\"https://x/e-mod-1.0.0.zip\"}]}]", "o/r")
                .get("e-mod").added().startsWith("2025-01-01"), "a mod's date added is its first release's");
            check(Sources.BUILTIN.stream().filter(x -> x.group().equals(Sources.MODS)).findFirst().orElseThrow().equals(
                new Sources.Source("mods-fatyzzz", Sources.MODS, "fatyzzz/fatyzzz-tools", "*.zip", true, true)), "fatyzzz tools built in, first of the mod sources");
            // fatyzzz tools ships only the mods that changed in each release, next to SHA256SUMS-<version>.txt
            Map<String, Mods.Available> fz = Mods.parseCatalog("[{\"tag_name\":\"v0.1.10\",\"assets\":[{\"name\":\"fatyzzz-tempo-0.1.10.zip\",\"browser_download_url\":\"https://x/fatyzzz-tempo-0.1.10.zip\"},"
                + "{\"name\":\"SHA256SUMS-0.1.10.txt\",\"browser_download_url\":\"https://x/SHA256SUMS-0.1.10.txt\"}]},"
                + "{\"tag_name\":\"v0.1.9\",\"assets\":[{\"name\":\"fatyzzz-tempo-0.1.9.zip\",\"browser_download_url\":\"https://x/fatyzzz-tempo-0.1.9.zip\"},"
                + "{\"name\":\"fatyzzz-trim-0.1.9.zip\",\"browser_download_url\":\"https://x/fatyzzz-trim-0.1.9.zip\",\"digest\":\"sha256:" + "cd".repeat(32) + "\"}]},"
                + "{\"tag_name\":\"v0.1.2\",\"assets\":[{\"name\":\"fatyzzz-default-track-0.1.2.zip\",\"browser_download_url\":\"https://x/fatyzzz-default-track-0.1.2.zip\"}]}]",
                "fatyzzz/fatyzzz-tools", Sources.glob("*.zip"));
            check(fz.keySet().equals(Set.of("fatyzzz-tempo", "fatyzzz-trim", "fatyzzz-default-track")) && fz.get("fatyzzz-tempo").version().equals("0.1.10")
                && fz.get("fatyzzz-trim").version().equals("0.1.9") && fz.get("fatyzzz-trim").sha256().equals("cd".repeat(32))
                && fz.get("fatyzzz-default-track").version().equals("0.1.2"), "each mod at its newest version across all releases, sums files skipped");
            Map<String, Mods.Available> withMaps = Mods.parseCatalog("[{\"tag_name\":\"maps\",\"prerelease\":true,\"assets\":["
                + "{\"name\":\"linux-6.1.8-auto1.zip\",\"browser_download_url\":\"https://x/linux-6.1.8-auto1.zip\"},"
                + "{\"name\":\"macos-6.1.8-auto1" + MAP_SUFFIX + "\",\"browser_download_url\":\"https://x/m\"},{\"name\":\"SHA256SUMS\",\"browser_download_url\":\"https://x/s\"}]},"
                + "{\"tag_name\":\"v0.1.10\",\"assets\":[{\"name\":\"fatyzzz-tempo-0.1.10.zip\",\"browser_download_url\":\"https://x/fatyzzz-tempo-0.1.10.zip\"}]}]",
                "fatyzzz/fatyzzz-tools", Sources.glob("*.zip"));
            check(withMaps.keySet().equals(Set.of("fatyzzz-tempo")), "the maps release adds no mods: " + withMaps.keySet());
            check(!Mods.ASSET.matcher("macos-6.1.8-auto1" + MAP_SUFFIX).matches() && !Mods.ASSET.matcher("linux-6.1.10-auto1" + MAP_SUFFIX).matches(),
                "map pack names don't read as mod files in older launchers either");
            listCacheTest();
            httpCacheAndIndexTest();
            compatSelectTest();
            variantTest();
            aliasTest();
            releaseRevisionTest();
            cantLoadTest();
            bitwigFindTest();
            hoverTest();
            check(Platform.patchbayWindow("\"C:\\BW\\jre\\bin\\javaw.exe\" --enable-native-access=ALL-UNNAMED -Dbml.root=\"C:\\a b\" -jar \"C:\\a b\\loader\\app\\bml-control.jar\"")
                && !Platform.patchbayWindow("C:\\BW\\jre\\bin\\java.exe -Dstdout.encoding=UTF-8 -cp C:\\T\\loader\\app\\bml-control.jar dev.bitwigre.bml.JavaPreparer"),
                "windows: Patchbay's window (bml-ui.cmd) counts, the launcher's own preparer doesn't");
            check(Platform.patchbayWindow("/x/java -Xdock:name=Patchbay -Dbml.root=/a b -jar /a b/loader/app/bml-control.jar")
                && !Platform.patchbayWindow("/x/java -cp /a b/loader/app/bml-control.jar dev.bitwigre.bml.JavaPreparer --loader-root /a"),
                "Patchbay's window counts as open, BML's preparer (same jar) doesn't");
            if (!GraphicsEnvironment.isHeadless()) SwingUtilities.invokeAndWait(SelfTest::windowStateTest);
            if (args.length < 3) { System.out.println("SELFTEST_OK (logic only)"); return; }

            Path zip = Path.of(args[1]);
            String version = args[2];
            check(System.getProperty("launcher.data") != null, "launcher.data is set for the test");
            check(currentVersion() == null, "nothing installed at first");
            installZip(zip, version, s -> { });
            check(version.equals(currentVersion()), "installed version is current");
            Path ui = folderOf(version).resolve(Platform.startScript());
            // compatibility with the user's Bitwig, from the map packs this Patchbay ships
            Path installed = folderOf(version);
            String sys = Platform.suffix();
            Compat.Target t614 = Compat.target(installed, "6.1.4", sys);
            check(t614 != null && t614.build().version().equals("6.1.4"), "map pack for Bitwig 6.1.4 on " + sys + ": " + (t614 == null ? null : t614.packId()));
            check(Compat.versions(installed, sys).contains("6.1.4"), "Bitwig versions with a map: " + Compat.versions(installed, sys));
            String other = sys.equals("windows") ? "macos" : "windows";
            check(Compat.check(t614, "6.1.4", sys, "6.1.3", other, other.equals("macos") ? "universal" : "x64").state() == Compat.State.TRANSLATED,
                "mod built on " + other + " 6.1.3: translated");
            check(Compat.check(t614, "6.1.4", sys, "6.1.4", sys, t614 == null ? null : t614.build().arch()).state() == Compat.State.NATIVE, "mod built on this Bitwig: native");
            check(Compat.check(t614, "6.1.4", sys, "5.3.13", "windows", "x64").state() == Compat.State.UNAVAILABLE, "mod built on a Bitwig the map doesn't know: not available");
            check(Compat.target(installed, "6.1.5", sys) == null
                && Compat.check(null, "6.1.5", sys, "6.1.3", "windows", "x64").state() == Compat.State.NO_MAP, "no map for Bitwig 6.1.5 yet: no verdict on the mod, not \"not compatible\"");
            check(Compat.check(t614, null, sys, "6.1.3", "windows", "x64").state() == Compat.State.UNKNOWN, "Bitwig unknown: no verdict");
            check("6.1".equals(Compat.norm("6.1.0")) && "6.1.4".equals(Compat.norm("6.1.4")), "6.1.0 counts as 6.1");
            check(Files.isRegularFile(ui) && (Platform.WINDOWS || Files.isExecutable(ui)), Platform.startScript() + " in place" + (Platform.WINDOWS ? "" : " and runnable"));
            check(Files.isRegularFile(folderOf(version).resolve("loader/app/bml-control.jar")), "control jar present");

            // a fake older install with a user mod and a theme
            String old = "0.0.1-dev.1";
            Path oldDir = folderOf(old);
            Files.createDirectories(oldDir.resolve("mods/my-mod"));
            Files.writeString(oldDir.resolve("mods/my-mod/mod.json"), "{}");
            Files.createDirectories(oldDir.resolve("mods/browser-framework"));
            Files.writeString(oldDir.resolve("mods/browser-framework/OLD"), "old");
            Files.createDirectories(oldDir.resolve("components"));
            Files.writeString(oldDir.resolve("components/theme.bte"), "t");
            Files.writeString(oldDir.resolve(Platform.startScript()), "#!/bin/sh\n");
            setCurrent(old);
            check(old.equals(currentVersion()), "switched to the older install");
            installZip(zip, version, s -> { });
            check(version.equals(currentVersion()), "update makes the new version current");
            check(Files.isRegularFile(folderOf(version).resolve("mods/my-mod/mod.json")), "user mod carried over");
            check(Files.isRegularFile(folderOf(version).resolve("components/theme.bte")), "theme carried over");
            check(!Files.exists(folderOf(version).resolve("mods/browser-framework/OLD")), "shipped framework not replaced by the old copy");
            check(Files.isDirectory(oldDir), "old install kept");
            check(installedVersions().get(0).equals(version), "newest listed first");
            if (args.length >= 4) modsTest(Path.of(args[3]), folderOf(version).resolve("mods"));
            if (args.length >= 4) devicesTest(Path.of(args[3]));
            switchOffTest(folderOf(version).resolve("mods"));
            if (args.length >= 4 && Files.isRegularFile(Path.of(args[3], "csabacsaba_bw6themes.tree.json"))) themesTest(Path.of(args[3]));
            sourcesTest();
            selfUpdateTest();
            editKeysTest();
            System.out.println("SELFTEST_OK");
        }

        static void devicesTest(Path fixtures) throws Exception {
            Map<String, String[]> about = Devices.parseReadme(Files.readString(fixtures.resolve("devices-readme.md")));
            check(about.size() == 12 && about.get("OTT")[0].equals("Audio FX") && about.get("FILAR")[1].startsWith("An additive"), "README table: 12 devices with type and text");
            String repo = "polarity/bitwig-devices";
            List<Devices.Item> all = Devices.parseTree(Files.readString(fixtures.resolve("devices-tree.json")), about, repo, "");
            Set<String> builds = new TreeSet<>();
            for (Devices.Item i : all) builds.add(i.build());
            check(builds.equals(Set.of("Bitwig-6.1.3-6.1.4", "Bitwig-6.1.7")), "two builds found, files outside them left out: " + builds);
            check(Devices.visible(all, "Bitwig-6.1.7").size() == 13 && Devices.visible(all, "Bitwig-6.1.3-6.1.4").size() == 12, "13 files for 6.1.7, 12 for 6.1.3-6.1.4");
            check(Devices.parseTree(Files.readString(fixtures.resolve("devices-tree.json")), about, repo, "Bitwig-6.1.7").size() == 13, "folder filter keeps one build");
            check(Devices.pickBuild(builds, "6.1.4").equals("Bitwig-6.1.3-6.1.4"), "Bitwig 6.1.4 gets the 6.1.3-6.1.4 build");
            check(Devices.pickBuild(builds, "6.1.5").equals("Bitwig-6.1.3-6.1.4"), "Bitwig 6.1.5 gets the 6.1.3-6.1.4 build");
            check(Devices.pickBuild(builds, "6.1.7").equals("Bitwig-6.1.7"), "Bitwig 6.1.7 gets the 6.1.7 build");
            check(Devices.pickBuild(builds, "6.2").equals("Bitwig-6.1.7"), "Bitwig 6.2 gets the 6.1.7 build");
            check(Devices.pickBuild(builds, null).equals("Bitwig-6.1.7"), "unknown Bitwig gets the newest build");
            check(Devices.rawUrl(repo, "Bitwig-6.1.7/Multiband FX-4.bwdevice").endsWith("/bitwig-devices/HEAD/Bitwig-6.1.7/Multiband%20FX-4.bwdevice"), "raw URL encodes spaces");
            String flat = "{\"tree\":[{\"path\":\"Cool Comp.bwdevice\",\"type\":\"blob\",\"sha\":\"aa\",\"size\":10},{\"path\":\"mods/x/Wobble.bwmodulator\",\"type\":\"blob\",\"sha\":\"bb\",\"size\":10},{\"path\":\"README.md\",\"type\":\"blob\",\"sha\":\"cc\"}]}";
            List<Devices.Item> other = Devices.parseTree(flat, Map.of(), "someone/devs", "");
            check(other.size() == 2 && other.stream().allMatch(i -> i.build().isEmpty()), "a repository without builds: every device file, for every version");
            check(Devices.visible(other, "Bitwig-6.1.7").size() == 2 && Devices.folderOf(other.get(0)).endsWith(Path.of("someone_devs", "files")), "build-less files show for any build, in their own folder");

            Devices.Item normalizer = Devices.visible(all, "Bitwig-6.1.7").stream().filter(i -> i.name().equals("Normalizer")).findFirst().orElseThrow();
            check(normalizer.previewPath().equals("previews/normalizer.png") && normalizer.type().equals("Audio FX"), "item carries type and preview path");
            Path sample = fixtures.resolve("Normalizer-617.bwdevice");
            check(Devices.gitBlobSha(sample).equals(normalizer.sha()), "git blob hash of the real file matches the list");
            check(Devices.folderOf(normalizer).endsWith(Path.of("polarity_bitwig-devices", "Bitwig-6.1.7")), "files kept per repository and build");

            check(Devices.rank(normalizer) == 2, "not downloaded yet");
            Devices.download(normalizer, (i, target) -> Files.copy(sample, target));
            check(Devices.rank(normalizer) == 1, "downloaded and up to date");
            Files.writeString(Devices.folderOf(normalizer).resolve("Normalizer.bwdevice"), "older content");
            check(Devices.rank(normalizer) == 0, "changed file shows as update");
            boolean refused = false;
            try { Devices.download(normalizer, (i, target) -> Files.writeString(target, "tampered")); } catch (IOException e) { refused = true; }
            check(refused && Files.readString(Devices.folderOf(normalizer).resolve("Normalizer.bwdevice")).equals("older content"), "wrong hash refused, existing file kept");

            check(System.getProperty("launcher.bmlsettings") != null, "launcher.bmlsettings is set for the test");
            Path list = Devices.folderListFile();
            Files.createDirectories(list.getParent());
            Path oldBuild = Devices.root().resolve("polarity_bitwig-devices").resolve("Bitwig-6.1.3-6.1.4");
            Files.writeString(list, "{\n  \"schema_version\": 1,\n  \"folders\": [\"/Users/x/My devices\", \"" + oldBuild + "\"],\n  \"registrations\": [{\"uuid\": \"u\", \"keywords\": [\"a\"]}]\n}\n");
            List<Path> wanted = Devices.foldersFor(Devices.visible(all, "Bitwig-6.1.7"));
            check(wanted.equals(List.of(Devices.folderOf(normalizer))), "Patchbay gets the folder that holds files: " + wanted);
            check(Devices.register(wanted), "folder list changed");
            Map<String, Object> written = Mods.Json.object(Mods.Json.parse(Files.readString(list)));
            List<Object> folders = Mods.Json.array(written.get("folders"));
            check(folders.equals(List.of("/Users/x/My devices", Devices.folderOf(normalizer).toAbsolutePath().normalize().toString())), "user's folder kept, other build replaced by the chosen one");
            check(written.containsKey("registrations") && Files.readString(list).contains("\"schema_version\": 1,"), "other keys kept, whole numbers stay whole");
            check(!Devices.register(wanted), "registering again changes nothing");

            Devices.setOn(normalizer, false);
            check(Devices.rank(normalizer) == 3 && !Files.exists(Devices.folderOf(normalizer).resolve("Normalizer.bwdevice")), "switched off: file renamed, shown as off");
            Devices.setOn(normalizer, true);
            check(Devices.rank(normalizer) == 0, "switched on again: the same file back");
            Devices.download(normalizer, (i, target) -> Files.copy(sample, target));
            Devices.setOn(normalizer, false);
            Devices.download(normalizer, (i, target) -> Files.copy(sample, target));
            check(Devices.rank(normalizer) == 1 && !Files.exists(Devices.offFile(normalizer)), "downloading a switched-off device switches it on");
            Devices.remove(normalizer);
            check(Devices.rank(normalizer) == 2 && !Files.exists(Devices.folderOf(normalizer)), "uninstalled: file and empty folder gone");
        }

        static void themesTest(Path fixtures) throws Exception {
            List<Themes.Item> bw6 = Themes.parseTree(Files.readString(fixtures.resolve("csabacsaba_bw6themes.tree.json")), "csabacsaba/bw6themes", "");
            check(bw6.stream().map(Themes.Item::name).toList().equals(List.of("black", "blackfire", "live12", "s1")), "four theme folders in bw6themes: " + bw6.stream().map(Themes.Item::name).toList());
            Themes.Item live = bw6.get(2);
            check(live.isFolder() && live.files().size() == 1 && live.files().get(0).path().equals("bw6b4/live12/theme.bte")
                && "bw6b4/live12/live_screenshot.png".equals(live.preview()), "a theme folder brings its .bte; the screenshot is only a preview");
            List<Themes.Item> mixed = Themes.parseTree(Files.readString(fixtures.resolve("test_lone-themes.tree.json")), "test/lone-themes", "");
            check(mixed.stream().map(Themes.Item::name).toList().equals(List.of("Midnight", "Neon Glow", "Sand", "Sea")), "lone .bte files and folders: " + mixed.stream().map(Themes.Item::name).toList());
            Themes.Item midnight = mixed.get(0), neon = mixed.get(1);
            check(!midnight.isFolder() && "Midnight.png".equals(midnight.preview()), "lone file with a picture of the same name");
            check(neon.files().stream().map(Themes.File::path).sorted().toList().equals(List.of("Neon Glow/mod.json", "Neon Glow/overlays/knob.svg", "Neon Glow/theme.bte"))
                && "Neon Glow/preview.png".equals(neon.preview()), "folder theme keeps overlays and mod.json, not its preview");
            check(Themes.parseTree(Files.readString(fixtures.resolve("test_lone-themes.tree.json")), "test/lone-themes", "pair").size() == 2, "folder filter");
            check(Themes.derivedId("Neon Glow").equals("neon-glow") && Themes.derivedId("Café  Noir!").equals("cafe-noir")
                && Themes.derivedId("2024 dark").equals("c-2024-dark") && Themes.derivedId("--live12--").equals("live12"), "theme IDs as Patchbay makes them");

            String tree = "{\"tree\":[{\"path\":\"nord.json\",\"type\":\"blob\",\"sha\":\"a\",\"size\":1},{\"path\":\"Frost.bte\",\"type\":\"blob\",\"sha\":\"c\",\"size\":1}]}";
            check(Themes.parseTree(tree, "o/r", "").stream().map(Themes.Item::name).toList().equals(List.of("Frost")), "only .bte files are themes (.json files are not listed)");
            String six = "// x\nGradient: true\nGrey 0: #101010\nAccent (default): #ff6a1a\n" + java.util.stream.IntStream.range(0, 12).mapToObj(n -> "Colour " + n + ": #10203" + (n % 10)).collect(java.util.stream.Collectors.joining("\n"));
            check(Themes.refusal(six) == null && Themes.refusal(six.replace("Grey 0", "Panel body")) != null && Themes.refusal("hello") != null, "a .bte file is added only when it has Bitwig 6's main colours");
            Path comps = Files.createTempDirectory("themes-local");
            Path picked = Files.createTempDirectory("themes-pick").resolve("My Theme.bte");
            Files.writeString(picked, six);
            Themes.addFile(comps, picked);
            Path old = picked.resolveSibling("Old.bte");
            Files.writeString(old, six.replace("Grey 0", "Panel body"));
            boolean oldRefused = false;
            try { Themes.addFile(comps, old); } catch (IOException e) { oldRefused = true; }
            boolean wrongType = false;
            try { Themes.addFile(comps, Files.writeString(picked.resolveSibling("x.json"), six)); } catch (IOException e) { wrongType = true; }
            List<Themes.Item> mine = Themes.localThemes(comps, List.of());
            check(oldRefused && wrongType && mine.size() == 1 && mine.get(0).name().equals("My Theme") && mine.get(0).isLocal()
                && Themes.rank(comps, mine.get(0)) == 1 && Themes.idOf(comps, mine.get(0)).equals("my-theme"), "a theme added from a file is listed as a local one; old and non-.bte files are refused");
            check(Categories.of("Arranger: Add Automation Points").equals("Arranger") && Categories.of("piano roll: Strum").equals("Piano Roll")
                && Categories.of("Browser (side): Hide Parts").equals("Browser") && Categories.of("Helper: X").equals("Framework")
                && Categories.of("Superpowers: Y").equals("Other") && Categories.of("Scale Fold").equals("Other"),
                "categories: the fixed list first, earlier names put in their place, anything else Other");
            check(Categories.ALL.size() == 15 && Categories.class.getResource("/icons/favorites.png") != null
                && Categories.class.getResource("/icons/favorites-filled.png") != null, "fifteen categories; the favourites star in the jar");
            check(Mods.category("Arranger: Add Automation Points").equals("Arranger") && Mods.category("Scale Fold").isEmpty() && Mods.category(null).isEmpty(), "a mod's category is what stands before the colon in its name");
            Mods.Available dated = Mods.parseCatalog("[{\"html_url\":\"https://x\",\"published_at\":\"2026-01-02T00:00:00Z\",\"assets\":[{\"name\":\"a-mod-1.0.0.zip\",\"browser_download_url\":\"https://x/a-mod-1.0.0.zip\",\"created_at\":\"2026-03-04T05:06:07Z\"},"
                + "{\"name\":\"b-mod-1.0.0.zip\",\"browser_download_url\":\"https://x/b-mod-1.0.0.zip\"}]}]", "o/r").get("a-mod");
            check(dated.published().startsWith("2026-03-04") && Mods.parseCatalog("[{\"published_at\":\"2026-01-02T00:00:00Z\",\"assets\":[{\"name\":\"b-mod-1.0.0.zip\",\"browser_download_url\":\"https://x/b-mod-1.0.0.zip\"}]}]", "o/r").get("b-mod").published().startsWith("2026-01-02"),
                "a mod version's date: its file's, else its release's");
            check(Mods.matches("", "Arranger: Add Automation Points", "add-automation-points") && Mods.matches("  ARR  points ", "Arranger: Add Automation Points", "x")
                && Mods.matches("automation-points", "Arranger", "add-automation-points") && !Mods.matches("piano", "Arranger: Add Automation Points", "add-automation-points")
                && Mods.matches("shaboo", "Arranger: Add Automation Points", "add-automation-points", "shaboogen"), "Search finds mods by every typed word, in the name, the id or the author");
            check(failureText(new IllegalStateException("boom")).startsWith("fatyzzz Launcher " + VERSION) && failureText(new IllegalStateException("boom")).contains("IllegalStateException: boom"), "a start failure is described with the versions and Java's account");
            Map<String, Color> parsed = Themes.colours("// c\nGrey 0: #101010\nAccent (default): #ff6a1a80\nShort: #abc\nBad: #12\nNot a colour\n");
            check(parsed.size() == 3 && parsed.get("Grey 0").equals(new Color(0x101010)) && parsed.get("Accent (default)").getAlpha() == 0x80 && parsed.get("Short").equals(new Color(0xAABBCC)), "a theme's colours are read by name");
            check(Themes.drawnPreview(six) != null && Themes.drawnPreview(six).getWidth() == 560 && Themes.drawnPreview("hello") == null
                && comps.resolve("My Theme.bte").equals(Themes.bteOnDisk(comps, mine.get(0))), "a theme without a screenshot gets a picture of its own colours");
            Path bset = Files.createTempDirectory("backup-settings"), bsrc = Files.createTempDirectory("backup-src").resolve("sources.json"), bzip = Files.createTempDirectory("backup-zip").resolve("b.zip");
            Files.writeString(bset.resolve("enabled-mods.properties"), "mod.a=true\n");
            Files.writeString(bset.resolve("selected-components.properties"), "component.x=my-theme\n");
            Files.writeString(bset.resolve("bml.properties"), "bitwig=/Applications/Bitwig Studio.app\n");
            Files.writeString(bsrc, "{\"sources\":[]}");
            check(Backup.save(bzip, bset, comps, bsrc) == 4, "a backup holds the two Patchbay settings files, the sources and the theme files");
            Path rset = Files.createTempDirectory("restore-settings"), rcomp = Files.createTempDirectory("restore-comp"), rsrc = Files.createTempDirectory("restore-src").resolve("sources.json");
            check(Backup.restore(bzip, rset, rcomp, rsrc) == 4 && Files.readString(rset.resolve("enabled-mods.properties")).equals("mod.a=true\n")
                && Files.exists(rcomp.resolve("My Theme.bte")) && Files.exists(rsrc) && !Files.exists(rset.resolve("bml.properties")), "restoring puts them back, and nothing else");
            check(Backup.restore(bzip, rset, null, rsrc) == 3 && Backup.target("components/../../x", rset, rcomp, rsrc) == null && Backup.target("patchbay/bml.properties", rset, rcomp, rsrc) == null, "without Patchbay the theme files are left out; unsafe or unknown entries are skipped");
            boolean notBackup = false;
            try { Backup.restore(picked, rset, rcomp, rsrc); } catch (IOException e) { notBackup = true; }
            check(notBackup, "a file that isn't a backup is refused");
            Path oldZip = bzip.resolveSibling("old.zip");
            try (java.util.zip.ZipOutputStream out = new java.util.zip.ZipOutputStream(Files.newOutputStream(oldZip))) {
                out.putNextEntry(new ZipEntry(Backup.OLD_MARK)); out.closeEntry();
                out.putNextEntry(new ZipEntry("launcher/sources.json")); out.write("{}".getBytes(StandardCharsets.UTF_8)); out.closeEntry();
            }
            check(Backup.restore(oldZip, rset, null, rsrc) == 1, "a backup saved under the old name Patchbay Launcher still restores");
            check(Themes.linkedRepos("[a](https://github.com/lenninst/Macchiato_BitwigTheme.git) [b](https://github.com/o/r) https://github.com/Berikai/awesome-bitwig-themes https://github.com/o/r", "Berikai/awesome-bitwig-themes")
                .equals(List.of("lenninst/Macchiato_BitwigTheme", "o/r")), "a list repository's links: each once, without itself");

            if (System.getProperty("launcher.bmlsettings") == null) System.setProperty("launcher.bmlsettings", data().resolve("bml-settings").toString());
            Path components = Themes.components();
            check(components != null && components.startsWith(folderOf(currentVersion())), "themes go into the active Patchbay's components/");
            Themes.Fetcher local = (repo, path, target) -> Files.copy(fixtures.resolve(repo.replace('/', '_')).resolve(path), target, StandardCopyOption.REPLACE_EXISTING);
            check(Themes.rank(components, live) == 2, "not installed yet");
            Themes.install(components, live, local);
            check(Files.isRegularFile(components.resolve("live12/theme.bte")) && !Files.exists(components.resolve("live12/live_screenshot.png")), "installed as components/live12/theme.bte");
            check(Themes.rank(components, live) == 1, "installed and up to date");
            Themes.install(components, midnight, local);
            Themes.install(components, neon, local);
            check(Files.isRegularFile(components.resolve("Midnight.bte")) && Files.isRegularFile(components.resolve("Neon Glow/overlays/knob.svg")), "lone file and folder with overlays installed");
            Files.writeString(components.resolve("live12/theme.bte"), "older");
            check(Themes.rank(components, live) == 0, "changed theme shows as update");
            boolean refused = false;
            try { Themes.install(components, live, (repo, path, target) -> Files.writeString(target, "tampered")); } catch (IOException e) { refused = true; }
            check(refused && Files.readString(components.resolve("live12/theme.bte")).equals("older"), "wrong hash refused, installed theme kept");
            try (Stream<Path> st = Files.list(components)) { check(st.noneMatch(x -> x.getFileName().toString().startsWith(".theme-")), "no staging folder left"); }

            check(Themes.idOf(components, neon).equals("neon-glow-theme") && Themes.idOf(components, live).equals("live12") && Themes.idOf(components, midnight).equals("midnight"), "ID from mod.json, else from the name");
            Path settings = Devices.patchbaySettings();
            Files.createDirectories(settings);
            Files.writeString(settings.resolve("enabled-mods.properties"), "mod.other-mod=true\n");
            Files.writeString(settings.resolve("selected-components.properties"), "component.x.group.y.ids=z\n");
            check(Themes.activeId() == null, "no theme chosen yet");
            Themes.choose("live12");
            check("live12".equals(Themes.activeId()), "theme chosen");
            String enabled = Files.readString(settings.resolve("enabled-mods.properties")), selected = Files.readString(settings.resolve("selected-components.properties"));
            check(enabled.contains("mod.other-mod=true") && enabled.contains("mod.bte-theme-loader=true") && selected.contains("component.x.group.y.ids=z")
                && selected.contains("component.bte-theme-loader.group.themes.ids=live12"), "Patchbay's other settings kept");
            Themes.choose(null);
            check(Themes.activeId() == null && Files.readString(settings.resolve("enabled-mods.properties")).contains("mod.bte-theme-loader=false"), "themes turned off");
            Files.writeString(settings.resolve("bml.properties"), "bitwig.executable=x\nmods.disabled=a-mod,bte-theme-loader,z-mod\n");
            check(Themes.frameworkDisabled(), "Framework: Themes set aside in Patchbay is seen");
            Themes.choose("live12");
            String bml = Files.readString(settings.resolve("bml.properties"));
            check(!Themes.frameworkDisabled() && bml.contains("mods.disabled=a-mod,z-mod") && bml.contains("bitwig.executable=x") && "live12".equals(Themes.activeId()),
                "choosing a theme enables a disabled Framework: Themes, the other disabled mods and settings stay (issue #4)");
            check(Themes.reportLine().startsWith("live12 (Framework: Themes ticked: true"), "the report names the chosen theme");
            Themes.choose(null);
            java.util.function.Function<Map<String, String>, HttpURLConnection> answer = headers -> new HttpURLConnection(null) {
                @Override public String getHeaderField(String name) { return headers.get(name); }
                @Override public void connect() { }
                @Override public void disconnect() { }
                @Override public boolean usingProxy() { return false; }
            };
            Connection.answered(answer.apply(Map.of("X-RateLimit-Remaining", "57", "X-RateLimit-Limit", "60", "X-RateLimit-Reset", "1800000000")), 200);
            check(Connection.state() == Connection.State.ONLINE && Connection.remaining() == 57 && Connection.limit() == 60, "an answer: online, requests left");
            Connection.answered(answer.apply(Map.of("X-RateLimit-Remaining", "0")), 403);
            check(Connection.state() == Connection.State.LIMIT, "403 with nothing left: GitHub's limit");
            Connection.answered(answer.apply(Map.of("X-RateLimit-Remaining", "12")), 403);
            check(Connection.state() == Connection.State.ONLINE, "a 403 with requests left is an answer, not the limit");
            Connection.answered(answer.apply(Map.of("X-RateLimit-Remaining", "0", "X-RateLimit-Reset", "4000000000")), 200);
            check(Connection.state() == Connection.State.LIMIT, "an answer with nothing left (rate_limit): GitHub's limit");
            Connection.answered(answer.apply(Map.of()), 200);
            check(Connection.state() == Connection.State.LIMIT, "a raw file arriving doesn't end the limit before its reset");
            Connection.answered(answer.apply(Map.of("X-RateLimit-Remaining", "60", "X-RateLimit-Reset", "4000000000")), 200);
            check(Connection.state() == Connection.State.ONLINE, "requests counted again: online");
            Connection.unreachable();
            check(Connection.state() == Connection.State.OFFLINE, "no answer: offline");
            Theme.AuthorBox authors = new Theme.AuthorBox("selftestAuthor", () -> { });
            authors.refill(List.of("polarity", "", "Bo3k", "polarity", "cimmmusic"));
            check(authors.getItemCount() == 4 && "Bo3k".equals(authors.getItemAt(1)) && authors.accepts("anyone"), "authors listed once, sorted, all shown at first");
            authors.setSelectedItem("polarity");
            check(authors.accepts("polarity") && !authors.accepts("cimmmusic") && !authors.accepts("") && "polarity".equals(I18n.setting("selftestAuthor")), "one author chosen and remembered");
            authors.refill(List.of("cimmmusic"));
            check(authors.getSelectedIndex() == 0 && authors.accepts("cimmmusic"), "an author no longer listed falls back to all");
            I18n.remember("selftestAuthor", "");
            check("polarity".equals(Theme.owner("polarity/bitwig-devices")) && Theme.owner(null).isEmpty(), "the owner of a repository");
            byte[] head = new byte[64];
            byte[] entry = { 0, 0, 0, 14, 'd', 'e', 'v', 'i', 'c', 'e', '_', 'c', 'r', 'e', 'a', 't', 'o', 'r', 8, 0, 0, 0, 8, 'P', 'o', 'l', 'a', 'r', 'i', 't', 'y' };
            System.arraycopy(entry, 0, head, 10, entry.length);
            check("Polarity".equals(Devices.creator(head)) && Devices.creator(new byte[64]) == null, "a device's maker from its file's first bytes");
            I18n.remember("selftestOnOff", "off");
            Theme.OnOff onOff = new Theme.OnOff("selftestOnOff", () -> { });
            check(onOff.accepts(true, false) && !onOff.accepts(true, true) && !onOff.accepts(false, false), "OFF kept: only the switched-off installed ones");
            onOff.set(true, true);
            check(onOff.accepts(true, true) && onOff.accepts(true, false) && !onOff.accepts(false, false) && "both".equals(I18n.setting("selftestOnOff")), "ON and OFF: every installed one");
            onOff.set(true, false);
            check(onOff.accepts(true, true) && !onOff.accepts(true, false), "ON: only the switched-on ones");
            onOff.set(false, false);
            check(onOff.accepts(false, false) && onOff.accepts(true, false), "neither: everything");
            I18n.remember("selftestOnOff", "");
            Themes.remove(Themes.target(components, neon));
            check(!Files.exists(components.resolve("Neon Glow")) && Themes.rank(components, neon) == 2, "theme removed");
        }

        static void selfUpdateTest() throws Exception {
            String json = "{\"tag_name\":\"v9.9.9\",\"html_url\":\"https://github.com/fatyzzz/fatyzzz-launcher/releases/tag/v9.9.9\",\"assets\":["
                + "{\"name\":\"fatyzzz-Launcher-9.9.9-macos.dmg\",\"browser_download_url\":\"https://x/fatyzzz-Launcher-9.9.9-macos.dmg\"},"
                + "{\"name\":\"fatyzzz-Launcher-9.9.9-macos.zip\",\"browser_download_url\":\"https://x/fatyzzz-Launcher-9.9.9-macos.zip\",\"digest\":\"sha256:AB12\"},"
                + "{\"name\":\"fatyzzz-Launcher-9.9.9-windows.zip\",\"browser_download_url\":\"https://x/fatyzzz-Launcher-9.9.9-windows.zip\"},"
                + "{\"name\":\"fatyzzz-Launcher-9.9.9-linux.tar.gz\",\"browser_download_url\":\"https://x/fatyzzz-Launcher-9.9.9-linux.tar.gz\"},"
                + "{\"name\":\"SHA256SUMS.txt\",\"browser_download_url\":\"https://x/SHA256SUMS.txt\"}]}";
            SelfUpdate.Release r = SelfUpdate.parse(json);
            check(r != null && r.version().equals("9.9.9") && r.url().endsWith(SelfUpdate.assetSuffix()), "launcher release: this system's package " + (r == null ? null : r.url()));
            check(!Platform.MAC || "ab12".equals(r.sha256()), "launcher release: SHA-256 from GitHub's digest");
            check(SelfUpdate.newer(r) && !SelfUpdate.newer(new SelfUpdate.Release(VERSION, null, "x", null, null)), "a newer launcher is offered, the same one is not");
            Path tmp = Files.createTempDirectory("su");
            Path root;
            if (Platform.MAC) {
                root = tmp.resolve("fatyzzz Launcher.app");
                Files.createDirectories(root.resolve("Contents/Resources"));
            } else {
                root = tmp.resolve(SelfUpdate.packageRoot());
                Files.createDirectories(root.resolve("app"));
                Files.writeString(root.resolve(Platform.WINDOWS ? "fatyzzz Launcher.exe" : "fatyzzz-launcher"), "");
            }
            Path jar = SelfUpdate.jarIn(root);
            Files.writeString(jar, "");
            check(root.equals(SelfUpdate.rootFor(jar)), "install found from launcher.jar: " + SelfUpdate.rootFor(jar));
            check(SelfUpdate.rootFor(tmp.resolve("build").resolve("launcher.jar")) == null, "a jar outside an install can't update itself");
            Path note = tmp.resolve("failed.txt");
            String unix = SelfUpdate.unixScript(4242, root, tmp.resolve("new"), tmp.resolve("stage"), note);
            String win = SelfUpdate.windowsScript(4242, root, tmp.resolve("new"), tmp.resolve("stage"), note);
            check(unix.contains("kill -0 4242") && unix.contains(".old-update") && unix.contains(Platform.MAC ? "/usr/bin/open" : "nohup")
                && unix.contains("cd '" + tmp), "swap script for macOS and Linux, run from the folder that holds the install");
            check(win.contains("Wait-Process -Id 4242") && win.contains("Start-Process") && win.contains("Rename-Item")
                && win.contains("Set-Location -LiteralPath '" + tmp + "'") && win.contains("$i -lt 10") && win.contains(note.toString()),
                "swap script for Windows: run outside the install, rename retried, a failure noted for the next start");
            check(SelfUpdate.parse(json.replace("fatyzzz-Launcher-", "Patchbay-Launcher-")) == null, "Patchbay Launcher's own packages are never offered");
            if (Platform.MAC) {
                Path before = Files.createTempDirectory("su-old"), renamed = before.resolve("fatyzzz Launcher.app");
                String moved = SelfUpdate.unixScript(1, before.resolve("Patchbay Launcher.app"), before.resolve("new"), before.resolve("stage"), note);
                check(moved.contains("mv '" + before.resolve("new") + "' '" + renamed + "'") && moved.contains("/usr/bin/open '" + renamed + "'"),
                    "an app still called Patchbay Launcher.app takes the new name when it updates");
            }
            check(SelfUpdate.unixScript(1, Path.of("/tmp/it's/X.app"), Path.of("/n"), Path.of("/s"), Path.of("/f")).contains("'/tmp/it'\\''s/X.app'"), "quotes in folder names are escaped");
        }

        static void sourcesTest() throws Exception {
            check(Sources.all().size() == 6 && Sources.patchbay().repo().equals("fatyzzz/Patchbay"), "six built-in sources, Patchbay from our fork");
            check(Sources.patchbay().filter().equals(Platform.releasePattern()), "built-in Patchbay source takes this system's file");
            check("o/r".equals(Sources.normalizeRepo(" https://github.com/o/r.git ")) && "o/r".equals(Sources.normalizeRepo("o/r/tree/main")), "repository from a pasted link");
            check(Sources.normalizeRepo("not a repo") == null && Sources.normalizeRepo("../x") == null, "bad repository refused");
            Matcher m = Sources.glob("BML-*-macos.zip").matcher("BML-0.36.0-dev.16-macos.zip");
            check(m.matches() && m.group(1).equals("0.36.0-dev.16"), "pattern takes the version from the file name");
            check(!Sources.glob("BML-*-macos.zip").matcher("BML-0.36.0-dev.16-windows.zip").matches(), "pattern skips other platforms");
            check(Sources.glob("*.zip").matcher("scale-fold-0.1.0-dev.4.zip").matches() && !Sources.glob("*.zip").matcher("SHA256SUMS.txt").matches(), "*.zip keeps only ZIPs");
            List<Sources.Source> next = new ArrayList<>(Sources.all());
            next.set(3, next.get(3).withEnabled(false));
            next.add(new Sources.Source("own-1", Sources.MODS, "me/my-mods", "*.zip", false, true));
            next.add(new Sources.Source("own-2", Sources.PATCHBAY, "me/patchbay-fork", "BML-*-macos.zip", false, false));
            Sources.save(next);
            List<Sources.Source> back = Sources.all();
            check(back.size() == 8 && !back.get(3).enabled() && back.get(6).repo().equals("me/my-mods"), "sources saved and read back");
            check(Sources.enabled(Sources.MODS).stream().map(Sources.Source::repo).toList().equals(List.of("fatyzzz/fatyzzz-tools", "shaboogen-dev/Mods", "me/my-mods")), "a switched-off source is left out");
            check(Sources.patchbay().repo().equals("fatyzzz/Patchbay"), "Patchbay keeps the source that's on");
            String json = "[{\"tag_name\":\"v2\",\"assets\":[{\"name\":\"BML-2.0.0-macos.zip\",\"browser_download_url\":\"https://x/BML-2.0.0-macos.zip\"},{\"name\":\"BML-2.0.0-linux.zip\",\"browser_download_url\":\"https://x/BML-2.0.0-linux.zip\"}]}]";
            List<Release> r = parseReleases(json, Sources.glob("BML-*-macos.zip"));
            check(r.size() == 1 && r.get(0).version().equals("2.0.0"), "Patchbay releases read with the source's pattern");
            List<Sources.Source> edited = new ArrayList<>(Sources.BUILTIN);
            edited.set(3, new Sources.Source("mods-polarity", Sources.MODS, "me/bitwig-mods-fork", "*.zip", true, true));
            edited.removeIf(x -> x.id().equals("devices-polarity"));
            Sources.save(edited);
            List<Sources.Source> got = Sources.all();
            Sources.Source fork = got.stream().filter(x -> x.id().equals("mods-polarity")).findFirst().orElseThrow();
            check(fork.builtin() && fork.repo().equals("me/bitwig-mods-fork") && Sources.changed(fork), "a built-in source can be changed and stays built-in");
            check(got.stream().noneMatch(x -> x.id().equals("devices-polarity")) && Sources.removedBuiltins().equals(Set.of("devices-polarity")), "a built-in source can be removed");
            check(Sources.enabled(Sources.DEVICES).isEmpty() && Sources.enabled(Sources.MODS).stream().anyMatch(x -> x.repo().equals("me/bitwig-mods-fork")), "sections follow the changes");
            Sources.save(Sources.BUILTIN);
            check(Sources.all().equals(Sources.BUILTIN) && Sources.removedBuiltins().isEmpty(), "back to the built-in sources");
            List<Sources.Source> withOwn = new ArrayList<>(Sources.BUILTIN);
            withOwn.add(new Sources.Source("own-9", Sources.MODS, "Fatyzzz/fatyzzz-tools", "*.zip", false, true));
            Sources.save(withOwn);
            check(Sources.all().equals(Sources.BUILTIN), "an own source for fatyzzz-tools gives way to the built-in one");
            Sources.save(Sources.BUILTIN);
        }

        /** Switching mods off and on in Patchbay's list, the warning for mods others need, and uninstalling. */
        static void switchOffTest(Path mods) throws Exception {
            check(System.getProperty("launcher.bmlsettings") != null, "launcher.bmlsettings is set for the test");
            Files.createDirectories(mods.resolve("needed-lib"));
            Files.writeString(mods.resolve("needed-lib/mod.json"), "{\"mod\":{\"id\":\"needed-lib\",\"name\":\"Framework: Lib\",\"version\":\"1.0.0\"}}");
            Files.createDirectories(mods.resolve("user-mod"));
            Files.writeString(mods.resolve("user-mod/mod.json"), "{\"mod\":{\"id\":\"user-mod\",\"name\":\"Arranger: User\",\"version\":\"1.0.0\"},\"requires\":[{\"id\":\"needed-lib\"}]}");
            Mods.setEnabled("needed-lib", true);
            Mods.setEnabled("user-mod", true);
            check(Mods.enabled("needed-lib") && Mods.enabled("user-mod"), "mods switched on in Patchbay's list");
            check(Mods.neededBy("needed-lib", mods).equals(List.of("Arranger: User")), "a switched-on mod that needs it is named");
            Mods.setEnabled("user-mod", false);
            check(!Mods.enabled("user-mod") && Files.isRegularFile(mods.resolve("user-mod/mod.json")), "switched off: unticked, files kept");
            check(Mods.neededBy("needed-lib", mods).isEmpty(), "a switched-off mod doesn't count as needing it");
            Mods.uninstall("needed-lib", mods);
            check(!Files.exists(mods.resolve("needed-lib")) && !Files.readString(Mods.enabledFile()).contains("needed-lib"), "uninstalled: folder and tick gone");
            boolean refused = false;
            try { Mods.uninstall("../x", mods); } catch (IOException e) { refused = true; }
            check(refused, "an ID outside mods is refused");
            Mods.uninstall("user-mod", mods);
        }

        static void modsTest(Path fixtures, Path mods) throws Exception {
            Map<String, Mods.Available> a = Mods.parseCatalog(Files.readString(fixtures.resolve("mods-shaboogen.json")), "shaboogen-dev/Mods");
            Map<String, Mods.Available> b = Mods.parseCatalog(Files.readString(fixtures.resolve("mods-polarity.json")), "polarity/bitwig-mods");
            check(a.size() >= 50 && a.containsKey("hibernate-tracks") && a.containsKey("pre-5-style-side-browser"), "shaboogen catalogue: " + a.size() + " mods");
            check(!a.containsKey("all-mods") && !a.containsKey("SHA256SUMS"), "no bundle rows in the catalogue");
            check(b.size() == 2 && b.get("scale-fold").version().equals("0.1.0-dev.4"), "polarity catalogue: 2 mods");
            check("Track: Hibernate Tracks".equals(Mods.NAMES.get("hibernate-tracks")) && Mods.NAMES.size() >= 50, "display names read from the release notes: " + Mods.NAMES.size());
            Mods.Info info = Mods.infoOf(Mods.readManifest(mods.resolve("piano-roll-framework/mod.json")));
            check(info != null && info.name().startsWith("Framework") && !info.description().isEmpty(), "manifest details read: " + info.name());
            Mods.Info built = Mods.infoOf(Mods.Json.object(Mods.Json.parse("{\"mod\":{\"id\":\"x\",\"name\":\"X\"},\"built_against\":{\"bitwig_version\":\"6.1.3\",\"platform\":\"windows\"}}")));
            check(built != null && "6.1.3".equals(built.builtFor()), "built_against read: Bitwig " + (built == null ? null : built.builtFor()));
            check(a.get("show-chord-name").sha256() != null && a.get("show-chord-name").sha256().length() == 64, "catalogue carries SHA-256");
            Map<String, Mods.Available> catalog = new TreeMap<>(a);
            catalog.putAll(b);

            Map<String, Mods.Installed> before = Mods.installed(mods);
            check(before.containsKey("piano-roll-framework") && !before.containsKey("scale-fold"), "frameworks installed, scale-fold not yet");
            Mods.Fetcher local = (av, target) -> Files.copy(fixtures.resolve(av.id() + "-" + av.version() + ".zip"), target, StandardCopyOption.REPLACE_EXISTING);
            Path downloads = data().resolve("downloads");
            List<String> notes = Mods.installAll(List.of(catalog.get("scale-fold"), catalog.get("show-chord-name")), catalog, mods, downloads, local, s -> { });
            Map<String, Mods.Installed> after = Mods.installed(mods);
            check(after.containsKey("scale-fold") && after.get("scale-fold").version().equals("0.1.0-dev.4"), "scale-fold installed with its version");
            check(after.containsKey("show-chord-name"), "show-chord-name installed");
            check(Files.isRegularFile(mods.resolve("scale-fold/helper.jar")), "helper.jar unpacked");
            System.out.println("      notes: " + notes);
            try (Stream<Path> s = Files.list(mods)) {
                check(s.noneMatch(p -> p.getFileName().toString().startsWith(Mods.STAGING_PREFIX)), "no staging folder left");
            }
            try (Stream<Path> s = Files.list(downloads)) { check(s.findAny().isEmpty(), "downloaded ZIPs removed"); }

            Files.writeString(mods.resolve("scale-fold/MARK"), "old copy");
            Mods.installAll(List.of(catalog.get("scale-fold")), catalog, mods, downloads, local, s -> { });
            check(!Files.exists(mods.resolve("scale-fold/MARK")), "reinstall replaces the old copy");

            Mods.Available wrong = new Mods.Available("scale-fold", "0.1.0-dev.4", "https://x", "0".repeat(64), "t", null, "", null);
            boolean refused = false;
            try { Mods.installAll(List.of(wrong), catalog, mods, downloads, local, s -> { }); } catch (IOException e) { refused = true; }
            check(refused && Files.isRegularFile(mods.resolve("scale-fold/mod.json")), "wrong SHA-256 refused, installed copy untouched");

            Path bad = data().resolve("bad.zip");
            try (java.util.zip.ZipOutputStream z = new java.util.zip.ZipOutputStream(Files.newOutputStream(bad))) {
                z.putNextEntry(new ZipEntry("evil/../../escape.txt")); z.write(1); z.closeEntry();
            }
            boolean unsafe = false;
            try { Mods.check(bad, mods); } catch (IOException e) { unsafe = true; }
            check(unsafe, "ZIP with .. in a path refused");
        }
    }
}
