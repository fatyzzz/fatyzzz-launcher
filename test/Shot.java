import java.awt.*;
import java.awt.image.BufferedImage;
import java.io.File;
import java.lang.reflect.*;
import javax.imageio.ImageIO;
import javax.swing.*;

/**
 * Renders the launcher's window to PNGs, offline, for checking the layout by eye (not shipped).
 * java -cp build/classes:build/test -Dlauncher.data=... -Dlauncher.fixtures=test/fixtures Shot <outDir> <dark|light> <tab[:part]>...
 * Each tab is shot at the start size and at the smallest window size. The macOS window buttons are
 * drawn by the system and are not in the picture. Run it on Java 22+ (shots.sh does) for the tall Mac title bar.
 * A tab ending in "+filtered" ticks the first category and Not installed in Browse first.
 * A "+q=text" ending types the text into the showing search field first. The tab "stress"
 * switches the tabs fast many times and fails (exit 1) on any exception on the event thread. The tab
 * "mods-dialog=<Patchbay folder>,<BML preparer log>" shoots the dialog naming the mods that log says can't load.
 */
public class Shot {
    static final int OFF = -6000;

    public static void main(String[] args) throws Exception {
        File out = new File(args[0]);
        out.mkdirs();
        boolean light = args[1].equals("light");
        I18n.remember("appearance", light ? "light" : "dark");
        Theme.loadFonts();
        Theme.palette(light);
        // off the screen: the window still opens (the Mac title bar needs a shown window) but out of sight
        Toolkit.getDefaultToolkit().addAWTEventListener(e -> {
            if (e.getID() == java.awt.event.WindowEvent.WINDOW_OPENED && e.getSource() instanceof JFrame f) {
                f.setLocation(OFF, 0);
                f.setExtendedState(Frame.ICONIFIED); // macOS keeps a strip of an off-screen window in sight: into the Dock
            }
        }, AWTEvent.WINDOW_EVENT_MASK);
        Object[] app = new Object[1];
        SwingUtilities.invokeAndWait(() -> {
            try {
                Theme.install();
                Constructor<PatchbayLauncher> c = PatchbayLauncher.class.getDeclaredConstructor();
                c.setAccessible(true);
                app[0] = c.newInstance();
                call(app[0], "show");
            } catch (Exception e) { throw new RuntimeException(e); }
        });
        JFrame frame = (JFrame) field(app[0], "frame");
        Thread.sleep(Long.parseLong(System.getenv().getOrDefault("SHOT_WAIT", "6000"))); // the lists load (longer from the network: SHOT_WAIT=ms)
        Dimension[] sizes = { PatchbayLauncher.startSize(), frame.getMinimumSize() };
        String[] names = { "default", "small" };
        for (int a = 2; a < args.length; a++) {
            String tab = args[a];
            if (tab.equals("stress")) { stress(app[0], frame); continue; }
            if (tab.equals("bml-prompt")) { prompt(app[0], new File(out, args[1] + "-bml-prompt.png"), "askOurBml", "0.36.0-dev.17-fz.1"); continue; }
            if (tab.startsWith("mods-dialog=")) { // mods-dialog=<Patchbay folder>,<BML preparer log>: the mods that can't load
                String[] r = tab.substring(12).split(",", 2);
                java.util.Map<String, String> failing = Doctor.failures(java.nio.file.Files.readString(java.nio.file.Path.of(r[1])));
                prompt(app[0], new File(out, args[1] + "-mods-dialog-" + failing.size() + ".png"), "offerSwitchOff", java.nio.file.Path.of(r[0]), failing, I18n.t("These mods can't load with your Bitwig:"));
                continue;
            }
            SwingUtilities.invokeAndWait(() -> {
                try {
                    String[] q = tab.split("\\+q=", 2);
                    String[] p = q[0].replace("+filtered", "").split("/");
                    call(app[0], "select", p[0]);
                    if (p.length > 1) call(app[0], "showPart", p[1]);
                    if (q[0].endsWith("+filtered")) filter(frame.getContentPane());
                    if (q.length > 1) search(frame.getContentPane(), q[1]);
                } catch (Exception e) { throw new RuntimeException(e); }
            });
            for (int s = 0; s < sizes.length; s++) {
                Dimension d = sizes[s];
                SwingUtilities.invokeAndWait(() -> { frame.setBounds(OFF, 0, d.width, d.height); frame.validate(); });
                Thread.sleep(Long.parseLong(System.getenv().getOrDefault("SHOT_SETTLE", "1200"))); // pictures from the network need longer
                File f = new File(out, args[1] + "-" + tab.replace(':', '-').replace('/', '-').replace("+q=", "-") + "-" + names[s] + ".png");
                SwingUtilities.invokeAndWait(() -> {
                    JRootPane root = frame.getRootPane();
                    BufferedImage img = new BufferedImage(root.getWidth() * 2, root.getHeight() * 2, BufferedImage.TYPE_INT_RGB);
                    Graphics2D g = img.createGraphics();
                    g.scale(2, 2);
                    root.paint(g);
                    g.dispose();
                    try { ImageIO.write(img, "png", f); } catch (Exception e) { throw new RuntimeException(e); }
                });
                System.out.println(f);
            }
        }
        System.exit(0);
    }

    /** Opens the "Install our BML" question and paints it (the dialog is left open). */
    static void prompt(Object app, File f, String method, Object... args) throws Exception {
        SwingUtilities.invokeLater(() -> {
            try { call(app, method, args); } catch (Exception e) { throw new RuntimeException(e); }
        });
        JDialog d = null;
        for (int i = 0; i < 50 && d == null; i++) {
            Thread.sleep(200);
            for (Window w : Window.getWindows()) if (w instanceof JDialog j && j.isShowing()) d = j;
        }
        if (d == null) throw new IllegalStateException("no dialog");
        Thread.sleep(800);
        JRootPane root = d.getRootPane();
        SwingUtilities.invokeAndWait(() -> {
            BufferedImage img = new BufferedImage(root.getWidth() * 2, root.getHeight() * 2, BufferedImage.TYPE_INT_RGB);
            Graphics2D g = img.createGraphics();
            g.scale(2, 2);
            root.paint(g);
            g.dispose();
            try { ImageIO.write(img, "png", f); } catch (Exception e) { throw new RuntimeException(e); }
        });
        System.out.println(f);
    }

    /** Ticks the first category and Not installed in the Browse store that is showing. */
    static void filter(Container c) throws Exception {
        for (Component k : c.getComponents()) {
            if (k instanceof Store s && s.isShowing()) {
                @SuppressWarnings("unchecked") java.util.List<String> tags = (java.util.List<String>) field(s, "tags");
                if (!tags.isEmpty()) call(s, "pick", tags.get(0), true);
                ((JComboBox<?>) field(s, "statusBox")).setSelectedIndex(1);
                return;
            }
            if (k instanceof Container in) filter(in);
        }
    }

    /** Types text into the search field that is showing. */
    static boolean search(Container c, String text) {
        for (Component k : c.getComponents()) {
            if (k instanceof Theme.HintField f && f.isShowing()) { f.setText(text); return true; }
            if (k instanceof Container in && search(in, text)) return true;
        }
        return false;
    }

    /** Clicks through every tab and sub-tab many times, fast, and fails on any exception on the event thread. */
    static void stress(Object app, JFrame frame) throws Exception {
        java.util.List<Throwable> thrown = java.util.Collections.synchronizedList(new java.util.ArrayList<>());
        Thread.setDefaultUncaughtExceptionHandler((t, e) -> thrown.add(e));
        SwingUtilities.invokeAndWait(() -> Thread.currentThread().setUncaughtExceptionHandler((t, e) -> thrown.add(e)));
        String[] tabs = { "gear:mods", "browse:mods", "gear:devices", "browse:devices", "browse:themes", "gear:themes", "sources", "browse:mods" };
        for (int i = 0; i < 400; i++) {
            String tab = tabs[i % tabs.length];
            SwingUtilities.invokeLater(() -> {
                try { call(app, "select", tab); }
                catch (Exception e) { thrown.add(e); }
            });
            if (i % 7 == 0) Thread.sleep(i % 3 == 0 ? 40 : 5); // some at once, some mid-animation
        }
        Thread.sleep(2500); // the refreshes and animations it set off
        SwingUtilities.invokeAndWait(() -> { });
        if (!thrown.isEmpty()) {
            thrown.get(0).printStackTrace();
            System.out.println("STRESS_FAILED " + thrown.size());
            System.exit(1);
        }
        System.out.println("STRESS_OK");
    }

    static Object field(Object o, String name) throws Exception {
        Field f = o.getClass().getDeclaredField(name);
        f.setAccessible(true);
        return f.get(o);
    }

    static void call(Object o, String name, Object... args) throws Exception {
        for (Method m : o.getClass().getDeclaredMethods())
            if (m.getName().equals(name) && m.getParameterCount() == args.length) {
                m.setAccessible(true);
                m.invoke(o, args);
                return;
            }
        throw new NoSuchMethodException(name);
    }
}
