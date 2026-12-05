import java.awt.*;
import java.awt.event.MouseEvent;
import java.lang.reflect.*;
import java.nio.file.*;
import java.util.*;
import java.util.List;
import javax.swing.*;

/**
 * Clicks through the rows of Source list and Recommended in Sources, one after another, and measures how long each
 * click takes until it is painted; checks that only the clicked row is marked and the card shows it (not shipped).
 * java -cp build/classes:build/test -Dlauncher.data=/tmp/x -Dlauncher.fixtures=/tmp/empty SourcesPick
 * Exit 1 when a check fails or a click takes longer than 50 ms.
 */
public class SourcesPick {
    static Sources.Panel panel;
    static int failures;

    public static void main(String[] args) throws Exception {
        Files.createDirectories(Path.of(System.getProperty("launcher.data")));
        Theme.loadFonts();
        Theme.palette(false);
        List<Sources.Suggestion> listed = new ArrayList<>(), found = new ArrayList<>();
        String[] groups = { "mods", "devices", "themes" };
        for (int i = 0; i < 40; i++) listed.add(new Sources.Suggestion(groups[i % 3], "author" + i + "/repo" + i, "What repository " + i + " holds, in a sentence."));
        for (int i = 0; i < 60; i++) found.add(new Sources.Suggestion(groups[i % 3], "topic" + i + "/thing" + i, i % 2 == 0 ? "Found by topic " + i : null));
        boolean app = args.length > 0 && args[0].equals("app");
        JFrame[] frame = new JFrame[1];
        if (app) { // the whole launcher, with the lists from GitHub
            SwingUtilities.invokeAndWait(() -> {
                try {
                    Theme.install();
                    Constructor<PatchbayLauncher> c = PatchbayLauncher.class.getDeclaredConstructor();
                    c.setAccessible(true);
                    Object a = c.newInstance();
                    call(a, "show");
                    call(a, "select", "sources");
                    panel = (Sources.Panel) field(a, "sourcesPanel");
                } catch (Exception e) { throw new RuntimeException(e); }
            });
            for (int i = 0; i < 60 && field(panel, "discovered") == null; i++) Thread.sleep(500);
            Thread.sleep(1500);
        } else SwingUtilities.invokeAndWait(() -> {
            Theme.install();
            panel = new Sources.Panel(() -> { }, n -> { });
            frame[0] = new JFrame("Sources");
            frame[0].setContentPane(panel);
            frame[0].setSize(1100, 900);
            frame[0].setLocation(40, 40);
            frame[0].setVisible(true);
            try {
                call(panel, "onlineLoaded", listed, found);
                call(panel, "showView", "found");
            } catch (Exception e) { throw new RuntimeException(e); }
        });
        Thread.sleep(800);
        for (String view : List.of("found", "recommended")) {
            SwingUtilities.invokeAndWait(() -> { try { call(panel, "showView", view); } catch (Exception e) { throw new RuntimeException(e); } });
            Thread.sleep(400);
            List<String> repos = new ArrayList<>();
            if (app) SwingUtilities.invokeAndWait(() -> { for (JComponent r : rows(view.equals("found") ? "foundList" : "recommended")) if (repos.size() < 30) repos.add(r.getAccessibleContext().getAccessibleName()); });
            else for (int i = 0; i < 30; i++) repos.add(view.equals("found") ? (i % 2 == 0 ? listed.get(i).repo() : found.get(i).repo()) : listed.get(i).repo());
            if (repos.isEmpty()) { System.out.println(view + ": no rows"); continue; }
            long worst = 0, sum = 0;
            int waiting = 0;
            for (String repo : repos) {
                long t = System.nanoTime();
                SwingUtilities.invokeAndWait(() -> {
                    JComponent row = row(repo);
                    MouseEvent e = new MouseEvent(row, MouseEvent.MOUSE_CLICKED, System.currentTimeMillis(), 0, 10, 10, 1, false, MouseEvent.BUTTON1);
                    for (var l : row.getMouseListeners()) l.mouseClicked(e);
                });
                SwingUtilities.invokeAndWait(() -> { }); // the repaint queued by the click has run
                long d = System.nanoTime() - t;
                String[] shown = { "" };
                SwingUtilities.invokeAndWait(() -> shown[0] = text(card(view)));
                if (shown[0].contains("checking…")) waiting++;
                worst = Math.max(worst, d);
                sum += d;
                Thread.sleep(15);
            }
            long asking = Thread.getAllStackTraces().keySet().stream().filter(th -> th.getName().equals("repo-info")).count();
            System.out.println("  repo-info threads right after the clicks: " + asking);
            Thread.sleep(app ? 3000 : 500); // the repository info comes back
            System.out.printf("%s: %d clicks, %.1f ms on average, %.1f ms the slowest%n", view, repos.size(), sum / repos.size() / 1e6, worst / 1e6);
            check(worst < 50_000_000L, view + ": every click under 50 ms");
            System.out.println("  cards waiting on GitHub right after the click: " + waiting);
            if (Boolean.getBoolean("expect.cached")) check(waiting == 0, view + ": every card is filled from the cache at once");
            String last = repos.get(repos.size() - 1);
            SwingUtilities.invokeAndWait(() -> {
                int marked = 0;
                for (JComponent r : rows(view.equals("found") ? "foundList" : "recommended")) if (Theme.ACCENT_SEL.equals(r.getBackground())) marked++;
                check(marked == 1 && Theme.ACCENT_SEL.equals(row(last).getBackground()), view + ": only the last clicked row is marked (" + marked + ")");
                check(text(card(view)).contains(last.replace("/", "/\u200B")), view + ": the card shows " + last);
            });
        }
        if (app) { // the prefetch finishes and the cards are written down
            for (int i = 0; i < 120 && !((Set<?>) field(panel, "asking")).isEmpty(); i++) Thread.sleep(500);
            Thread.sleep(1500);
            Path kept = Path.of(System.getProperty("launcher.data"), "cache", "lists", "repos.json");
            System.out.println("  repository cards kept: " + (Files.exists(kept) ? Mods.Json.object(Mods.Json.parse(Files.readString(kept))).size() : 0));
        }
        System.out.println(failures == 0 ? "PICK_OK" : "PICK_FAILED " + failures);
        System.exit(failures == 0 ? 0 : 1);
    }

    static JPanel card(String view) {
        try { return (JPanel) field(panel, view.equals("found") ? "foundCard" : "recommendedCard"); } catch (Exception e) { throw new RuntimeException(e); }
    }

    static String text(Container c) {
        StringBuilder b = new StringBuilder();
        for (Component k : c.getComponents()) {
            if (k instanceof JLabel l) b.append(l.getText()).append('\n');
            if (k instanceof Container in) b.append(text(in));
        }
        return b.toString();
    }

    /** The rows (with a repository's name as their accessible name) in one of the two columns. */
    static List<JComponent> rows(String column) {
        List<JComponent> out = new ArrayList<>();
        try { collect((Container) field(panel, column), out); } catch (Exception e) { throw new RuntimeException(e); }
        return out;
    }

    static void collect(Container c, List<JComponent> out) {
        for (Component k : c.getComponents()) {
            if (k instanceof JPanel p && p.isShowing() && p.getMouseListeners().length > 0 && p.getAccessibleContext().getAccessibleName() != null) out.add(p);
            else if (k instanceof Container in) collect(in, out);
        }
    }

    static JComponent row(String repo) {
        for (String col : List.of("foundList", "recommended"))
            for (JComponent r : rows(col)) if (repo.equals(r.getAccessibleContext().getAccessibleName())) return r;
        throw new IllegalStateException("no row " + repo);
    }

    static void check(boolean ok, String what) {
        if (!ok) failures++;
        System.out.println("  " + (ok ? "ok   " : "FAIL ") + what);
    }

    static Object field(Object o, String name) throws Exception {
        Field f = o.getClass().getDeclaredField(name);
        f.setAccessible(true);
        return f.get(o);
    }

    static Object call(Object o, String name, Object... args) throws Exception {
        for (Method m : o.getClass().getDeclaredMethods()) {
            if (m.getName().equals(name) && m.getParameterCount() == args.length) { m.setAccessible(true); return m.invoke(o, args); }
        }
        throw new NoSuchMethodException(name);
    }
}
