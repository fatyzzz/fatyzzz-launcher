import java.io.IOException;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.*;

/**
 * The index fatyzzz tools publishes every hour (tools/index/build_index.py in fatyzzz/fatyzzz-tools): the author's
 * source list, the topic search, and per repository its info, releases and file tree, in the shape of GitHub's API
 * answers. It is one release download, which GitHub doesn't count against the API's hourly limit, so the launcher
 * answers its API questions from it first; a repository the index doesn't hold, an index that can't be had or one
 * older than six hours sends the question on to GitHub as before.
 */
final class Index {
    private Index() { }

    static final String URL = "https://github.com/fatyzzz/fatyzzz-tools/releases/download/index/index.json";
    static final int FORMAT = 1;
    static final long MAX_AGE_MS = 6 * 3600_000L;
    private static final String API = "https://api.github.com/", LIST = "https://raw.githubusercontent.com/" + Sources.LIST_REPO + "/HEAD/sources.json";

    /** The index in use (null: none), its repositories by lower-case name, and when it was last asked for. */
    private static Map<String, Object> index;
    private static Map<String, Map<String, Object>> repos = Map.of();
    private static long asked;

    /** Where the index comes from: launcher.index (a test's server, or "off"); none in the offline tests. */
    private static String url() {
        if (System.getProperty("launcher.fixtures") != null) return null;
        String u = System.getProperty("launcher.index", URL);
        return u.equals("off") ? null : u;
    }

    /** The index, asked for again (with its ETag, see httpText) when it was last asked five minutes ago or before Refresh. */
    private static synchronized Map<String, Object> get() {
        String u = url();
        if (u == null) return null;
        long now = System.currentTimeMillis();
        if (asked > Math.max(now - PatchbayLauncher.FRESH_MS, PatchbayLauncher.freshSince)) return fresh(index);
        asked = now; // also after a failure: GitHub is not asked again for every repository
        try {
            Map<String, Object> got = parse(PatchbayLauncher.httpText(u));
            index = got;
            repos = byName(got);
        } catch (IOException | RuntimeException unusable) {
            // shortcut: keeps the last good index (its age still applies); a broken one just isn't used
        }
        return fresh(index);
    }

    /** The index from its text; throws when it isn't one this launcher reads. */
    static Map<String, Object> parse(String text) {
        Map<String, Object> m = Mods.Json.object(Mods.Json.parse(text));
        if (!(m.get("format") instanceof Number n) || n.intValue() != FORMAT) throw new IllegalArgumentException("index format " + m.get("format"));
        Instant.parse(Mods.Json.text(m, "generated_at"));
        Mods.Json.object(m.get("repos"));
        return m;
    }

    private static Map<String, Map<String, Object>> byName(Map<String, Object> index) {
        Map<String, Map<String, Object>> out = new HashMap<>();
        Mods.Json.object(index.get("repos")).forEach((k, v) -> out.put(k.toLowerCase(Locale.ROOT), Mods.Json.object(v)));
        return out;
    }

    private static Map<String, Object> fresh(Map<String, Object> index) {
        return index != null && System.currentTimeMillis() - Instant.parse(Mods.Json.text(index, "generated_at")).toEpochMilli() < MAX_AGE_MS ? index : null;
    }

    /** All of a repository's releases from the index as the API would list them; null when the index doesn't hold them. */
    static String releases(String repo) {
        if (live(repo)) return null;
        Object r = repo(repo, "releases");
        return r instanceof List<?> ? Mods.Json.write(r) : null;
    }

    /**
     * The launcher's own releases and Patchbay's: a new version must show at once, not when the index is next
     * built (up to an hour later), so these are always read from GitHub.
     */
    static boolean live(String repo) {
        if (repo.equalsIgnoreCase(SelfUpdate.REPO)) return true;
        try { return repo.equalsIgnoreCase(Sources.patchbay().repo()); } catch (RuntimeException none) { return false; }
    }

    private static Object repo(String repo, String key) {
        if (get() == null) return null;
        Map<String, Object> r;
        synchronized (Index.class) { r = repos.get(repo.toLowerCase(Locale.ROOT)); }
        return r == null ? null : r.get(key);
    }

    /** GitHub's answer to url as the index holds it, or null: then GitHub is asked. */
    static String answer(String url) {
        if (url.equals(LIST)) {
            Map<String, Object> i = url() == null ? null : get();
            return i != null && i.get("list") instanceof Map<?, ?> list ? Mods.Json.write(list) : null;
        }
        if (!url.startsWith(API) || url() == null) return null;
        String path = url.substring(API.length()), query = "";
        int q = path.indexOf('?');
        if (q >= 0) { query = path.substring(q + 1); path = path.substring(0, q); }
        Map<String, String> args = new HashMap<>();
        for (String kv : query.split("&")) { int e = kv.indexOf('='); if (e > 0) args.put(kv.substring(0, e), URLDecoder.decode(kv.substring(e + 1), StandardCharsets.UTF_8)); }
        if (path.equals("search/repositories")) {
            String topic = args.getOrDefault("q", "");
            Map<String, Object> i = topic.startsWith("topic:") ? get() : null;
            Object found = i == null || !(i.get("topics") instanceof Map<?, ?> t) ? null : t.get(topic.substring(6));
            return found instanceof Map<?, ?> ? Mods.Json.write(found) : null;
        }
        String[] p = path.split("/", 5); // repos, owner, name, then what is asked about it
        if (p.length < 3 || !p[0].equals("repos")) return null;
        String repo = p[1] + "/" + p[2], rest = p.length > 3 ? path.substring(p[0].length() + repo.length() + 2) : "";
        if (rest.startsWith("releases") && live(repo)) return null;
        Object got = switch (rest) {
            case "" -> repo(repo, "info");
            case "git/trees/HEAD" -> "1".equals(args.get("recursive")) ? repo(repo, "tree") : null;
            case "releases" -> page(repo(repo, "releases"), args);
            case "releases/latest" -> Mods.Json.array(repo(repo, "releases")).stream()
                .filter(r -> !Boolean.TRUE.equals(Mods.Json.object(r).get("prerelease"))).findFirst().orElse(null);
            default -> rest.startsWith("releases/tags/") ? Mods.Json.array(repo(repo, "releases")).stream()
                .filter(r -> URLDecoder.decode(rest.substring(14), StandardCharsets.UTF_8).equals(Mods.Json.text(Mods.Json.object(r), "tag_name"))).findFirst().orElse(null) : null;
        };
        return got == null ? null : Mods.Json.write(got);
    }

    /** One page of a release list, as the API pages it (per_page, default 30; page from 1). */
    private static List<Object> page(Object releases, Map<String, String> args) {
        if (!(releases instanceof List<?>)) return null;
        List<Object> all = Mods.Json.array(releases);
        try {
            int per = Integer.parseInt(args.getOrDefault("per_page", "30")), page = Integer.parseInt(args.getOrDefault("page", "1"));
            int from = Math.min(all.size(), per * (page - 1));
            return all.subList(from, Math.min(all.size(), from + per));
        } catch (RuntimeException odd) {
            return null;
        }
    }
}
