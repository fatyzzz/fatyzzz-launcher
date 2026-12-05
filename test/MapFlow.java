import java.awt.*;
import java.awt.image.BufferedImage;
import java.io.File;
import java.nio.file.*;
import javax.imageio.ImageIO;
import javax.swing.*;

/**
 * End to end: the launcher opened on a Patchbay with no map for the installed Bitwig gets one by itself (not shipped).
 * Shoots My gear with one mod's details each time the status line changes, until a map is picked or 90 s pass.
 * java -cp build/classes:build/test -Dlauncher.data=<scratch copy> -Dlauncher.select=<mod id> MapFlow <outDir> <dark|light>
 * Run without LAUNCHER_DEMO (it turns the map fetch off). Exit 0 when a map got picked for the jar.
 */
public class MapFlow {
    public static void main(String[] args) throws Exception {
        File out = new File(args[0]);
        out.mkdirs();
        boolean light = args[1].equals("light");
        I18n.remember("appearance", light ? "light" : "dark");
        Theme.loadFonts();
        Theme.palette(light);
        Toolkit.getDefaultToolkit().addAWTEventListener(e -> {
            if (e.getID() == java.awt.event.WindowEvent.WINDOW_OPENED && e.getSource() instanceof JFrame f) {
                f.setLocation(Shot.OFF, 0);
                f.setExtendedState(Frame.ICONIFIED);
            }
        }, AWTEvent.WINDOW_EVENT_MASK);
        Object[] app = new Object[1];
        SwingUtilities.invokeAndWait(() -> {
            try {
                Theme.install();
                var c = PatchbayLauncher.class.getDeclaredConstructor();
                c.setAccessible(true);
                app[0] = c.newInstance();
                Shot.call(app[0], "show");
                Shot.call(app[0], "select", "gear:mods");
            } catch (Exception e) { throw new RuntimeException(e); }
        });
        JFrame frame = (JFrame) Shot.field(app[0], "frame");
        JLabel status = (JLabel) Shot.field(app[0], "statusLabel");
        Path root = PatchbayLauncher.folderOf(PatchbayLauncher.currentVersion());
        Compat.JarId jar = Compat.installed();
        System.out.println("jar " + jar + "; picked at open: " + Compat.select(root, jar));
        String last = null;
        int n = 0;
        long end = System.currentTimeMillis() + 90_000;
        boolean picked = false;
        while (System.currentTimeMillis() < end) {
            Thread.sleep(400);
            String now = status.getText();
            picked = Compat.select(root, jar) != null;
            if (!now.equals(last)) {
                System.out.println(String.format("%5.1f s  status: %s", (90_000 - (end - System.currentTimeMillis())) / 1000.0, now));
                shoot(frame, new File(out, args[1] + "-map-" + (n++) + ".png"));
                last = now;
            }
            if (!picked && n > 1 && !(Boolean) Shot.field(app[0], "mapping")) break; // it failed
            if (picked && !(Boolean) Shot.field(app[0], "mapping") && !(Boolean) Shot.field(app[0], "mapCheck")) break;
            if (!(Boolean) Shot.field(app[0], "mapping") && Shot.field(app[0], "mapFailedFor") != null) break; // failed: the box offers to try again
        }
        Thread.sleep(2500); // the list rebuilds with the map
        shoot(frame, new File(out, args[1] + "-map-after.png"));
        System.out.println("picked now: " + Compat.select(root, jar) + "; status: " + status.getText() + "; can't load: " + Shot.field(Shot.field(app[0], "modsPanel"), "cantLoad"));
        System.exit(picked ? 0 : 1);
    }

    static void shoot(JFrame frame, File f) throws Exception {
        SwingUtilities.invokeAndWait(() -> {
            frame.setBounds(Shot.OFF, 0, PatchbayLauncher.startSize().width, PatchbayLauncher.startSize().height);
            frame.validate();
        });
        Thread.sleep(300);
        SwingUtilities.invokeAndWait(() -> {
            JRootPane r = frame.getRootPane();
            BufferedImage img = new BufferedImage(r.getWidth() * 2, r.getHeight() * 2, BufferedImage.TYPE_INT_RGB);
            Graphics2D g = img.createGraphics();
            g.scale(2, 2);
            r.paint(g);
            g.dispose();
            try { ImageIO.write(img, "png", f); } catch (Exception e) { throw new RuntimeException(e); }
        });
        System.out.println("  " + f);
    }
}
