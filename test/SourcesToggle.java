import java.awt.*;
import java.lang.reflect.*;
import java.nio.file.*;
import java.util.*;
import java.util.List;
import javax.swing.*;

/**
 * Clicks the switches in Sources the way a user does (at a spot on the screen, fast, twice, on different rows, the
 * Patchbay pair) and checks that the saved sources file and the switches agree, that the knob slides and how long the
 * event thread is held (not shipped). Needs ./build.sh first and a temporary data folder:
 * java -cp build/classes:build/test -Dlauncher.data=/tmp/x SourcesToggle [app]
 * "app" runs it in the whole launcher (so the other sections really reload); without it, the Sources section alone.
 * Exit 1 when a check fails.
 */
public class SourcesToggle {
    static final class TimedQueue extends EventQueue {
        volatile long max, total;
        @Override protected void dispatchEvent(AWTEvent e) {
            long t = System.nanoTime();
            super.dispatchEvent(e);
            long d = System.nanoTime() - t;
            total += d;
            if (d > max) max = d;
        }
    }

    static JComponent root;
    static int changes, failures;
    static final TimedQueue queue = new TimedQueue();

    public static void main(String[] args) throws Exception {
        boolean app = args.length > 0 && args[0].equals("app");
        Path data = Path.of(System.getProperty("launcher.data"));
        Files.createDirectories(data);
        // a second Patchbay source, off, so the pair can be switched
        Files.writeString(data.resolve("sources.json"), "{\"sources\":[{\"id\":\"own-1\",\"builtin\":false,\"enabled\":false,"
            + "\"group\":\"patchbay\",\"repo\":\"someone/Patchbay\",\"filter\":\"BML-*.zip\"}]}");
        Theme.loadFonts();
        Theme.palette(false);
        Toolkit.getDefaultToolkit().getSystemEventQueue().push(queue);
        JFrame[] frame = new JFrame[1];
        SwingUtilities.invokeAndWait(() -> {
            try {
                Theme.install();
                if (app) {
                    Constructor<PatchbayLauncher> c = PatchbayLauncher.class.getDeclaredConstructor();
                    c.setAccessible(true);
                    Object a = c.newInstance();
                    call(a, "show");
                    call(a, "select", "sources");
                    frame[0] = (JFrame) field(a, "frame");
                    root = (JComponent) field(a, "sourcesPanel");
                    // count the reloads through the launcher's own sourcesChanged
                    Field f = Sources.Panel.class.getDeclaredField("changed");
                    f.setAccessible(true);
                    Runnable real = (Runnable) f.get(root);
                    f.set(root, (Runnable) () -> { changes++; long t = System.nanoTime(); real.run(); System.out.printf("  sourcesChanged took %.1f ms%n", (System.nanoTime() - t) / 1e6); });
                } else {
                    root = new Sources.Panel(() -> changes++, n -> { });
                    frame[0] = new JFrame("Sources");
                    frame[0].setContentPane(root);
                    frame[0].setSize(1100, 900);
                    frame[0].setLocation(40, 40);
                    frame[0].setVisible(true);
                }
            } catch (Exception e) { throw new RuntimeException(e); }
        });
        Thread.sleep(app ? 5000 : 800);

        shot("1-before");
        step("one click turns a mod source off", List.of("shaboogen-dev/Mods"), 0, Map.of("mods-shaboogen", false));
        step("a double click leaves it as it was", List.of("polarity/bitwig-mods", "polarity/bitwig-mods"), 40, Map.of("mods-polarity", true));
        step("fast clicks on three rows turn all three off", List.of("fatyzzz/fatyzzz-tools", "polarity/bitwig-devices", "csabacsaba/bw6themes"), 25,
            Map.of("mods-fatyzzz", false, "devices-polarity", false, "themes-csabacsaba", false));
        step("three fast clicks flip it once", List.of("shaboogen-dev/Mods", "shaboogen-dev/Mods", "shaboogen-dev/Mods"), 30, Map.of("mods-shaboogen", true));
        step("the other Patchbay source on turns ours off", List.of("someone/Patchbay"), 0, Map.of("own-1", true, "patchbay", false));
        step("the only Patchbay source can't go off", List.of("someone/Patchbay"), 0, Map.of("own-1", true, "patchbay", false));
        shot("2-after-toggles");
        String said = message();
        check(said.contains("Patchbay needs one source"), "the Patchbay rule is said (\"" + said + "\")");
        System.out.println("edit and save a source switched off since its row was built");
        SwingUtilities.invokeAndWait(() -> {
            try {
                List<AbstractButton> edits = new ArrayList<>();
                buttons(root, "Edit fatyzzz/fatyzzz-tools", edits);
                edits.get(0).doClick(0);
                call(root, "saveDraft");
            } catch (Exception e) { throw new RuntimeException(e); }
        });
        Thread.sleep(400);
        boolean stillOff = Sources.all().stream().noneMatch(x -> x.id().equals("mods-fatyzzz") && x.enabled());
        check(stillOff, "Save keeps it off");
        step("everything back on fast", List.of("fatyzzz/Patchbay", "fatyzzz/fatyzzz-tools", "polarity/bitwig-devices", "csabacsaba/bw6themes"), 15,
            Map.of("patchbay", true, "own-1", false, "mods-fatyzzz", true, "devices-polarity", true, "themes-csabacsaba", true));
        shot("3-all-back-on");
        System.out.println(failures == 0 ? "TOGGLE_OK" : "TOGGLE_FAILED " + failures);
        System.exit(failures == 0 ? 0 : 1);
    }

    /** Clicks the spots where these repositories' switches are (gap ms apart), waits, checks the file and the switches. */
    static void step(String what, List<String> repos, int gap, Map<String, Boolean> expect) throws Exception {
        System.out.println(what);
        int before = changes;
        queue.max = 0;
        Map<String, Point> spots = new HashMap<>();
        Map<String, Theme.Switch> first = new HashMap<>();
        SwingUtilities.invokeAndWait(() -> { for (String r : repos) { Theme.Switch s = find(r); first.put(r, s); spots.put(r, SwingUtilities.convertPoint(s, 20, 12, root)); } });
        boolean[] slid = { false };
        for (int i = 0; i < repos.size(); i++) {
            Point p = spots.get(repos.get(i));
            SwingUtilities.invokeAndWait(() -> {
                Component c = SwingUtilities.getDeepestComponentAt(root, p.x, p.y);
                if (c instanceof Theme.Switch s) s.doClick(0);
                else { failures++; System.out.println("  FAIL no switch under the mouse, " + (c == null ? "nothing" : c.getClass().getSimpleName())); }
            });
            if (i == 0) {
                Thread.sleep(60); // the knob part way?
                SwingUtilities.invokeAndWait(() -> {
                    Component c = SwingUtilities.getDeepestComponentAt(root, p.x, p.y);
                    if (c instanceof Theme.Switch s) { double k = knob(s); slid[0] = k > 0.02 && k < 0.98; }
                });
            }
            if (gap > 0 && i < repos.size() - 1) Thread.sleep(Math.max(0, gap - (i == 0 ? 60 : 0)));
        }
        long held = queue.max;
        Thread.sleep(900);
        System.out.printf("  event thread held at most %.1f ms; reloads: %d; knob slid on screen: %s; same switch kept: %s%n",
            held / 1e6, changes - before, slid[0], first.get(repos.get(0)) == find(repos.get(0)));
        check(changes - before <= 1, "the other sections reload at most once (" + (changes - before) + ")");
        check(first.get(repos.get(0)) == find(repos.get(0)), "the clicked switch is kept, not built again");
        check(slid[0], "the knob slides");
        List<Sources.Source> saved = Sources.all();
        SwingUtilities.invokeAndWait(() -> {
            for (Sources.Source s : saved) {
                Theme.Switch sw = find(s.repo());
                if (sw.isSelected() != s.enabled() || Math.abs(knob(sw) - (s.enabled() ? 1 : 0)) > 0.001)
                    check(false, s.repo() + ": switch " + sw.isSelected() + " (knob " + knob(sw) + ") but saved " + s.enabled());
            }
        });
        for (Map.Entry<String, Boolean> e : expect.entrySet()) {
            Sources.Source s = saved.stream().filter(x -> x.id().equals(e.getKey())).findFirst().orElseThrow();
            check(s.enabled() == e.getValue(), s.repo() + " saved " + (s.enabled() ? "on" : "off") + ", expected " + (e.getValue() ? "on" : "off"));
        }
    }

    /** With -Dshots=folder, a picture of the window as it is now. */
    static void shot(String name) throws Exception {
        String dir = System.getProperty("shots");
        if (dir == null) return;
        SwingUtilities.invokeAndWait(() -> {
            JRootPane r = SwingUtilities.getRootPane(root);
            java.awt.image.BufferedImage img = new java.awt.image.BufferedImage(r.getWidth() * 2, r.getHeight() * 2, java.awt.image.BufferedImage.TYPE_INT_RGB);
            Graphics2D g = img.createGraphics();
            g.scale(2, 2);
            r.paint(g);
            g.dispose();
            try { Files.createDirectories(Path.of(dir)); javax.imageio.ImageIO.write(img, "png", Path.of(dir, name + ".png").toFile()); } catch (java.io.IOException e) { throw new RuntimeException(e); }
        });
    }

    static void check(boolean ok, String what) {
        if (!ok) failures++;
        System.out.println("  " + (ok ? "ok   " : "FAIL ") + what);
    }

    static Theme.Switch find(String repo) {
        List<Theme.Switch> out = new ArrayList<>();
        collect(root, repo, out);
        return out.isEmpty() ? null : out.get(0);
    }

    static void collect(Container c, String repo, List<Theme.Switch> out) {
        for (Component k : c.getComponents()) {
            if (k instanceof Theme.Switch s && s.isShowing() && String.valueOf(s.getAccessibleContext().getAccessibleName()).endsWith(" " + repo)) out.add(s);
            if (k instanceof Container in) collect(in, repo, out);
        }
    }

    static void buttons(Container c, String name, List<AbstractButton> out) {
        for (Component k : c.getComponents()) {
            if (k instanceof AbstractButton b && name.equals(b.getAccessibleContext().getAccessibleName())) out.add(b);
            if (k instanceof Container in) buttons(in, name, out);
        }
    }

    static String message() throws Exception {
        String[] t = { "" };
        SwingUtilities.invokeAndWait(() -> { try { t[0] = ((JLabel) field(Sources.Panel.class, root, "message")).getText(); } catch (Exception e) { throw new RuntimeException(e); } });
        return t[0];
    }

    static double knob(Theme.Switch s) {
        try { return (double) field(Theme.Switch.class, s, "knob"); } catch (Exception e) { throw new RuntimeException(e); }
    }

    static Object field(Object o, String name) throws Exception { return field(o.getClass(), o, name); }

    static Object field(Class<?> c, Object o, String name) throws Exception {
        Field f = c.getDeclaredField(name);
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
