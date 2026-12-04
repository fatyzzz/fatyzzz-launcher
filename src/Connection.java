import java.io.IOException;
import java.net.HttpURLConnection;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;

/**
 * What the launcher last heard from GitHub: it answers, it can't be reached, or it is rate-limiting until a
 * time. Every request reports here (no request of its own), and the status line says so when it can't be asked.
 */
final class Connection {
    enum State { UNKNOWN, ONLINE, OFFLINE, LIMIT }

    private static volatile State state = State.UNKNOWN;
    /** From GitHub's last answer: requests left this hour, of how many, and when the count starts again (epoch seconds); -1 unknown. */
    private static volatile long remaining = -1, limit = -1, reset = -1;
    private static final List<Runnable> LISTENERS = new CopyOnWriteArrayList<>();
    /** Requests waiting for GitHub's answer right now. */
    private static final java.util.concurrent.atomic.AtomicInteger WAITING = new java.util.concurrent.atomic.AtomicInteger();

    private Connection() { }

    static State state() { return state; }
    static long remaining() { return remaining; }
    static long limit() { return limit; }
    static long reset() { return reset; }

    /** Whether a request is waiting for GitHub's answer (the bottom bar shows a running line beside the key). */
    static boolean connecting() { return WAITING.get() > 0; }

    /** A request starts (true) or stops (false) waiting for GitHub's answer. */
    static void waiting(boolean start) {
        if (start) WAITING.incrementAndGet(); else WAITING.updateAndGet(n -> Math.max(0, n - 1));
        for (Runnable r : LISTENERS) r.run();
    }

    /** Runs on every change, on any thread. */
    static void onChange(Runnable r) { LISTENERS.add(r); }

    /**
     * GitHub answered with this status. 429, or no requests left, is its hourly limit; any other answer, an
     * error included, means it can be reached. The limit holds until its reset time: an answer that doesn't
     * count requests (raw files, which aren't limited) doesn't end it, or the lamp would flicker between the two.
     */
    static void answered(HttpURLConnection c, int status) {
        long left = header(c, "X-RateLimit-Remaining"), of = header(c, "X-RateLimit-Limit"), at = header(c, "X-RateLimit-Reset");
        if (left >= 0) remaining = left;
        if (of >= 0) limit = of;
        if (at >= 0) reset = at;
        boolean limited = status == 429 || left == 0;
        boolean stillLimited = state == State.LIMIT && left < 0 && reset * 1000 > System.currentTimeMillis();
        set(limited || stillLimited ? State.LIMIT : State.ONLINE);
    }

    /** No answer at all: no network, no name lookup, a timeout. */
    static void unreachable() { set(State.OFFLINE); }

    /**
     * Asks GitHub how many requests are left (the rate_limit address doesn't count against the limit) and
     * reports the answer like any other. Blocks: call it off the event thread.
     */
    static void check() {
        try {
            HttpURLConnection c = PatchbayLauncher.open("https://api.github.com/rate_limit");
            try {
                int status;
                waiting(true);
                try { status = c.getResponseCode(); } catch (IOException none) { unreachable(); return; } finally { waiting(false); }
                answered(c, status);
            } finally { c.disconnect(); }
        } catch (IOException none) {
            unreachable();
        }
    }

    /** A sentence for the status line when GitHub can't be asked (the kept lists are shown), else "". */
    static String trouble() {
        return switch (state) {
            case OFFLINE -> PatchbayLauncher.t("GitHub can't be reached: the launcher shows the lists it kept.");
            case LIMIT -> new PatchbayLauncher.RateLimited().getMessage();
            default -> "";
        };
    }

    private static volatile String ghToken;
    private static boolean ghAsked;

    /**
     * The GitHub token for api.github.com requests, or null: the one typed in Settings, else GITHUB_TOKEN or GH_TOKEN
     * from the environment, else what the gh command line tool holds (asked once, at most 3 seconds). With a token
     * GitHub allows 5000 requests an hour instead of 60. It is never written to the log.
     */
    static String token() {
        String typed = I18n.setting("githubToken");
        if (typed != null && !typed.isBlank()) return typed.strip();
        for (String name : new String[] { "GITHUB_TOKEN", "GH_TOKEN" }) {
            String env = System.getenv(name);
            if (env != null && !env.isBlank()) return env.strip();
        }
        return fromGh();
    }

    /** Where token() gets it from, for Settings: "settings", "environment", "gh" or null. */
    static String tokenSource() {
        String typed = I18n.setting("githubToken");
        if (typed != null && !typed.isBlank()) return "settings";
        for (String name : new String[] { "GITHUB_TOKEN", "GH_TOKEN" }) if (System.getenv(name) != null && !System.getenv(name).isBlank()) return "environment";
        return fromGh() != null ? "gh" : null;
    }

    private static synchronized String fromGh() {
        if (ghAsked || System.getProperty("launcher.fixtures") != null) return ghToken;
        ghAsked = true;
        // an app started from the Dock doesn't have the shell's PATH
        for (String gh : new String[] { "gh", "/opt/homebrew/bin/gh", "/usr/local/bin/gh", "/usr/bin/gh" }) {
            try {
                Process p = new ProcessBuilder(gh, "auth", "token").redirectErrorStream(false).redirectError(ProcessBuilder.Redirect.DISCARD).start();
                p.getOutputStream().close();
                if (!p.waitFor(3, java.util.concurrent.TimeUnit.SECONDS)) { p.destroyForcibly(); continue; }
                String out = new String(p.getInputStream().readAllBytes(), java.nio.charset.StandardCharsets.UTF_8).strip();
                if (p.exitValue() == 0 && out.matches("[A-Za-z0-9_]{20,255}")) return ghToken = out;
            } catch (IOException | InterruptedException | RuntimeException none) { /* not installed here, or not signed in */ }
        }
        return null;
    }

    private static long header(HttpURLConnection c, String name) {
        try { return Long.parseLong(c.getHeaderField(name).trim()); } catch (RuntimeException none) { return -1; }
    }

    private static void set(State s) {
        state = s;
        for (Runnable r : LISTENERS) r.run();
    }
}
