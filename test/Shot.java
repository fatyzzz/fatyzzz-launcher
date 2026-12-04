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
        Thread.sleep(6000); // the offline lists load
        Dimension[] sizes = { PatchbayLauncher.startSize(), frame.getMinimumSize() };
        String[] names = { "default", "small" };
        for (int a = 2; a < args.length; a++) {
            String tab = args[a];
            SwingUtilities.invokeAndWait(() -> {
                try {
                    String[] p = tab.split("/");
                    call(app[0], "select", p[0]);
                    if (p.length > 1) call(app[0], "showPart", p[1]);
                } catch (Exception e) { throw new RuntimeException(e); }
            });
            for (int s = 0; s < sizes.length; s++) {
                Dimension d = sizes[s];
                SwingUtilities.invokeAndWait(() -> { frame.setBounds(OFF, 0, d.width, d.height); frame.validate(); });
                Thread.sleep(1200);
                File f = new File(out, args[1] + "-" + tab.replace(':', '-').replace('/', '-') + "-" + names[s] + ".png");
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
