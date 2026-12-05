import java.awt.*;
import java.awt.image.BufferedImage;
import java.io.File;
import javax.imageio.ImageIO;
import javax.swing.*;

/**
 * Checks on the real screen that a menu line's hover goes away when the pointer leaves it (not shipped).
 * Opens a launcher menu and a drop-down, moves the pointer over a line, then off, and looks at the pixels.
 * java -cp build/classes:build/test MenuHover <outDir> <dark|light> [edge]   (exit 1 when a line stays lit)
 */
public class MenuHover {
    public static void main(String[] args) throws Exception {
        File out = new File(args[0]);
        out.mkdirs();
        boolean light = args.length > 1 && args[1].equals("light");
        Theme.loadFonts();
        Theme.palette(light);
        JFrame[] f = new JFrame[1];
        JComboBox<String>[] combo = new JComboBox[1];
        SwingUtilities.invokeAndWait(() -> {
            Theme.install();
            f[0] = new JFrame("menu hover");
            JPanel p = new JPanel(new FlowLayout(FlowLayout.LEFT, 20, 20));
            combo[0] = new JComboBox<>(new String[] { "Name", "Date added", "Recently updated", "Popular" });
            p.add(combo[0]);
            f[0].setContentPane(p);
            f[0].setBounds(200, 200, 520, 420);
            f[0].setVisible(true);
        });
        Robot r = new Robot();
        r.setAutoDelay(30);
        Thread.sleep(800);
        JPopupMenu[] menu = new JPopupMenu[1];
        SwingUtilities.invokeAndWait(() -> {
            menu[0] = Theme.menu();
            for (String s : new String[] { "Open the project page", "Copy the link", "Show in Finder", "Uninstall" })
                menu[0].add(Theme.item(s, null, true, () -> { }));
            menu[0].show(f[0].getContentPane(), 40, args.length > 2 ? f[0].getContentPane().getHeight() - 40 : 90); // a 3rd argument: past the window's edge, a window of its own
        });
        Thread.sleep(500);
        Point o = menu[0].getLocationOnScreen();
        Rectangle area = new Rectangle(o.x, o.y, menu[0].getWidth(), menu[0].getHeight());
        // over line 1, then line 2, then off the menu to its right
        for (int line = 0; line < 2; line++) { r.mouseMove(o.x + 40, o.y + 4 + 12 + line * 24); Thread.sleep(250); }
        Point at = MouseInfo.getPointerInfo().getLocation();
        BufferedImage mid = r.createScreenCapture(new Rectangle(o.x, o.y + 4, menu[0].getWidth(), 24));
        ImageIO.write(r.createScreenCapture(area), "png", new File(out, (light ? "light" : "dark") + (args.length > 2 ? "-edge" : "") + "-menu-on-line-2.png"));
        int stale = accentPixels(mid);
        System.out.println("menu: accent pixels on line 1 while the pointer is on line 2: " + stale);
        System.out.println("pointer moved to " + at + " (menu at " + o + ")");
        r.mouseMove(o.x + menu[0].getWidth() + 60, o.y + 200);
        Thread.sleep(400);
        BufferedImage shot = r.createScreenCapture(area);
        ImageIO.write(shot, "png", new File(out, (light ? "light" : "dark") + (args.length > 2 ? "-edge" : "") + "-menu-after-hover.png"));
        int lit = accentPixels(shot) + stale;
        // a line that was lit must look like one never touched (line 4): same background
        int touched = shot.getRGB(menu[0].getWidth() - 10, 4 + 12), never = shot.getRGB(menu[0].getWidth() - 10, 4 + 3 * 24 + 12);
        System.out.println("menu: accent pixels after the pointer left: " + accentPixels(shot) + String.format(", background of line 1 %06X, of line 4 %06X", touched & 0xFFFFFF, never & 0xFFFFFF));
        if (!near(new Color(touched), new Color(never))) lit++;
        SwingUtilities.invokeAndWait(() -> menu[0].setVisible(false));

        // the drop-down: open, hover the last line, leave; the chosen value must be marked again
        SwingUtilities.invokeAndWait(() -> combo[0].showPopup());
        Thread.sleep(400);
        JList<?> list = ((javax.swing.plaf.basic.ComboPopup) combo[0].getUI().getAccessibleChild(combo[0], 0)).getList();
        Point lo = list.getLocationOnScreen();
        Rectangle cell = list.getCellBounds(3, 3);
        r.mouseMove(lo.x + cell.x + cell.width / 2, lo.y + cell.y + cell.height / 2);
        Thread.sleep(300);
        int hovered = list.getSelectedIndex();
        r.mouseMove(lo.x + list.getWidth() + 80, lo.y + 250);
        Thread.sleep(300);
        int after = list.getSelectedIndex();
        ImageIO.write(r.createScreenCapture(new Rectangle(lo.x - 4, lo.y - 4, list.getWidth() + 8, list.getHeight() + 8)), "png",
            new File(out, (light ? "light" : "dark") + "-combo-after-hover.png"));
        System.out.println("combo: selected while hovered " + hovered + ", after leaving " + after + " (chosen " + combo[0].getSelectedIndex() + ")");
        SwingUtilities.invokeAndWait(() -> { combo[0].hidePopup(); f[0].dispose(); });
        boolean ok = lit == 0 && after == combo[0].getSelectedIndex() && at.distance(o.x + 40, o.y + 40) < 3;
        System.out.println(ok ? "ok    menu and drop-down hover cleared" : "FAIL  hover stuck (or the pointer did not move)");
        System.exit(ok ? 0 : 1);
    }

    static boolean near(Color a, Color b) {
        return Math.abs(a.getRed() - b.getRed()) < 6 && Math.abs(a.getGreen() - b.getGreen()) < 6 && Math.abs(a.getBlue() - b.getBlue()) < 6;
    }

    /** Pixels close to the accent orange. */
    static int accentPixels(BufferedImage img) {
        int n = 0;
        for (int y = 0; y < img.getHeight(); y++)
            for (int x = 0; x < img.getWidth(); x++) {
                Color c = new Color(img.getRGB(x, y));
                if (Math.abs(c.getRed() - Theme.ACCENT.getRed()) < 30 && Math.abs(c.getGreen() - Theme.ACCENT.getGreen()) < 30 && Math.abs(c.getBlue() - Theme.ACCENT.getBlue()) < 30) n++;
            }
        return n;
    }
}
